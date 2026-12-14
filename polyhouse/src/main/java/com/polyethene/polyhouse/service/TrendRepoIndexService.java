package com.polyethene.polyhouse.service;

import com.polyethene.polyhouse.common.exception.BusinessException;
import com.polyethene.polyhouse.mapper.TrendMapper;
import com.polyethene.polyhouse.mapper.TrendRepoIndexMapper;
import com.polyethene.polyhouse.model.entity.TrendPeriodDigest;
import com.polyethene.polyhouse.model.entity.TrendRepoAppearanceRecord;
import com.polyethene.polyhouse.model.entity.TrendRepoCatalogRecord;
import com.polyethene.polyhouse.model.entity.TrendReportRecord;
import com.polyethene.polyhouse.model.vo.TrendReportVO;
import com.polyethene.polyhouse.service.trend.TrendRepoIndexBuilder;
import com.polyethene.polyhouse.service.trend.TrendSnapshotDiffer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.LocalDate;
import java.util.*;

/**
 * 星潮 005 派生双表（项目目录 + 逐期上榜流水）发布期同步服务。
 * 在不可变日报主发布事务提交后以独立短事务同步刷新派生索引；旧库未迁移 005 时优雅降级零报错，绝不阻断主发布。
 */
@Service
public class TrendRepoIndexService {
    private static final Logger LOGGER = LoggerFactory.getLogger(TrendRepoIndexService.class);
    private static final int DIGEST_TRACE_LIMIT = 30;

    private final TrendMapper trendMapper;
    private final TrendRepoIndexMapper indexMapper;
    private final TrendReportService reports;
    private final TrendAnnualService annualService;
    private final TransactionTemplate transaction;
    private final Clock clock;

    /** 兼容无显式时钟注入的测试构造。 */
    public TrendRepoIndexService(TrendMapper trendMapper,
                                 TrendRepoIndexMapper indexMapper,
                                 TrendReportService reports,
                                 PlatformTransactionManager manager) {
        this(trendMapper, indexMapper, reports, manager, Clock.systemUTC(), null);
    }

    /** 兼容 5 参测试构造。 */
    public TrendRepoIndexService(TrendMapper trendMapper,
                                 TrendRepoIndexMapper indexMapper,
                                 TrendReportService reports,
                                 PlatformTransactionManager manager,
                                 Clock clock) {
        this(trendMapper, indexMapper, reports, manager, clock, null);
    }

    /** 使用独立短事务维护派生双表，不延长 tool_trend_daily 主发布行锁。 */
    @Autowired
    public TrendRepoIndexService(TrendMapper trendMapper,
                                 TrendRepoIndexMapper indexMapper,
                                 TrendReportService reports,
                                 PlatformTransactionManager manager,
                                 Clock clock,
                                 @Autowired(required = false) TrendAnnualService annualService) {
        this.trendMapper = trendMapper;
        this.indexMapper = indexMapper;
        this.reports = reports;
        this.annualService = annualService;
        this.transaction = new TransactionTemplate(manager);
        // 独立新事务：即便被外层事务调用，005 未迁移或同步异常也绝不将外层主发布事务标为 rollback-only。
        this.transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.transaction.setTimeout(5);
        this.clock = clock;
    }

    /**
     * 安全同步刚发布的单期日报至 005 派生双表。
     * @param published 刚完成主发布提交的日报视图
     * @return true 表示成功写入派生索引，false 表示未迁移 005 或跳过
     */
    public boolean syncPublishedReportSafely(TrendReportVO published) {
        if (published == null || published.periodKey() == null || published.items() == null || published.items().isEmpty()) {
            return false;
        }
        try {
            syncPublishedReport(published);
            if (annualService != null) {
                annualService.evictHotCache();
            }
            return true;
        } catch (BadSqlGrammarException unmigrated) {
            // 005 派生双表尚未迁移时静默降级，绝不影响既有日报与 7 日风向主流程。
            LOGGER.debug("005 派生索引双表尚未迁移，跳过发布期同步：periodDate={}", published.periodKey());
            return false;
        } catch (DataAccessException failure) {
            // 派生索引可随时通过 TrendRepoIndexBackfillCommand 无损重建，单次同步故障不阻断已提交主发布。
            LOGGER.warn("星潮 005 派生索引发布同步异常，已跳过待后续回填：periodDate={}", published.periodKey());
            return false;
        }
    }

    private void syncPublishedReport(TrendReportVO published) {
        LocalDate date = published.periodKey();
        TrendReportVO previous = loadPreviousReport(date);

        String boardStatus = TrendSnapshotDiffer.STATUS_UPDATED;
        LocalDate duplicateOfDate = null;
        Map<String, Set<String>> idsByName;
        if (previous != null) {
            idsByName = TrendRepoIndexBuilder.indexIds(List.of(previous, published));
            if (TrendSnapshotDiffer.isSameBoard(previous, published, idsByName)) {
                boardStatus = TrendSnapshotDiffer.STATUS_UNCHANGED;
                duplicateOfDate = resolveFreezeOrigin(date, previous, published);
            }
        } else {
            idsByName = TrendRepoIndexBuilder.indexIds(List.of(published));
        }

        List<TrendRepoIndexBuilder.DayEntry> entries = TrendRepoIndexBuilder.buildDayEntries(
                published, boardStatus, duplicateOfDate, idsByName);
        Map<String, TrendRepoIndexBuilder.DayEntry> entryByKey = new LinkedHashMap<>(entries.size());
        for (var entry : entries) {
            entryByKey.put(entry.repoKey(), entry);
        }

        transaction.executeWithoutResult(status -> {
            List<String> previousKeys = indexMapper.findAppearanceKeysByDate(date);
            indexMapper.deleteAppearancesByDate(date);
            for (var entry : entries) {
                indexMapper.upsertAppearance(entry.appearance());
            }

            Set<String> affectedKeys = new LinkedHashSet<>();
            if (previousKeys != null) {
                affectedKeys.addAll(previousKeys);
            }
            affectedKeys.addAll(entryByKey.keySet());

            for (String repoKey : affectedKeys) {
                List<TrendRepoAppearanceRecord> history = indexMapper.findAppearancesByRepoKey(repoKey);
                if (history == null || history.isEmpty()) {
                    indexMapper.deleteCatalog(repoKey);
                    continue;
                }
                TrendRepoCatalogRecord existing = indexMapper.findCatalog(repoKey);
                TrendRepoCatalogRecord rebuilt = TrendRepoIndexBuilder.summarizeCatalog(
                        repoKey, history, existing, entryByKey.get(repoKey), clock.instant());
                if (rebuilt != null) {
                    indexMapper.upsertCatalog(rebuilt);
                }
            }
        });
    }

    private TrendReportVO loadPreviousReport(LocalDate date) {
        TrendReportRecord prevRecord = trendMapper.latestBefore(date);
        if (prevRecord == null) {
            return null;
        }
        try {
            return reports.decode(prevRecord);
        } catch (BusinessException damaged) {
            LOGGER.warn("星潮前一期快照不可读，当期按有效更新日入索引：periodDate={}", date);
            return null;
        }
    }

    private LocalDate resolveFreezeOrigin(LocalDate currentDate, TrendReportVO previous, TrendReportVO current) {
        TrendRepoAppearanceRecord prevAppearance = indexMapper.findFirstAppearanceByDate(previous.periodKey());
        if (prevAppearance != null) {
            if (TrendSnapshotDiffer.STATUS_UNCHANGED.equals(prevAppearance.boardStatus())
                    && prevAppearance.duplicateOfDate() != null) {
                return prevAppearance.duplicateOfDate();
            }
            return previous.periodKey();
        }
        // 前一期尚未入 005 流水时，借助 004 轻量指纹向前溯源连续冻榜首发日；未迁移 004 时安全退回前一期日期。
        try {
            String currentFp = TrendSnapshotDiffer.boardFingerprint(current);
            List<TrendPeriodDigest> priorDigests = trendMapper.latestDigestsBefore(currentDate, DIGEST_TRACE_LIMIT);
            if (priorDigests != null && !priorDigests.isEmpty()) {
                LocalDate origin = previous.periodKey();
                for (var digest : priorDigests) {
                    if (digest.boardFingerprint() != null && digest.boardFingerprint().equals(currentFp)) {
                        origin = digest.periodDate();
                    } else {
                        break;
                    }
                }
                return origin;
            }
        } catch (DataAccessException unmigrated004) {
            LOGGER.debug("004 轻量指纹列不可用，冻榜首发日回退为紧邻前一期：periodDate={}", currentDate);
        }
        return previous.periodKey();
    }
}
