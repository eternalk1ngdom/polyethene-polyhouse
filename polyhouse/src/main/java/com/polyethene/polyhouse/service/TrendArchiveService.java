package com.polyethene.polyhouse.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.polyethene.polyhouse.common.constant.ErrorCode;
import com.polyethene.polyhouse.common.exception.BusinessException;
import com.polyethene.polyhouse.mapper.TrendMapper;
import com.polyethene.polyhouse.model.entity.TrendCollection;
import com.polyethene.polyhouse.model.entity.TrendReportRecord;
import com.polyethene.polyhouse.model.vo.TrendReportVO;
import com.polyethene.polyhouse.model.vo.TrendPublicationSummaryVO;
import com.polyethene.polyhouse.service.trend.GithubTrendingParser;
import com.polyethene.polyhouse.service.trend.TrendSnapshotDiffer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.*;
import java.util.*;

/** 供受控任务内部发布不可变日报，公开阅读不触发生成；归档不承担任务身份和网络职责。 */
@Service
public class TrendArchiveService {
    private static final Logger LOGGER = LoggerFactory.getLogger(TrendArchiveService.class);
    /** 单次历史指纹回填硬上限，防止单批占用过多连接或内存。 */
    public static final int MAX_BACKFILL_BATCH = 200;

    private final TrendMapper mapper;
    private final TrendReportService reports;
    private final ObjectMapper json;
    private final TransactionTemplate transaction;
    private final Clock clock;
    private final TrendRepoIndexService repoIndex;

    /** 兼容既有测试构造，未显式传入时钟与派生索引服务时默认使用系统 UTC 时钟且跳过派生同步。 */
    public TrendArchiveService(TrendMapper mapper, TrendReportService reports, ObjectMapper json,
                                PlatformTransactionManager manager) {
        this(mapper, reports, json, manager, Clock.systemUTC(), null);
    }

    /** 兼容仅显式传入时钟的既有测试构造。 */
    public TrendArchiveService(TrendMapper mapper, TrendReportService reports, ObjectMapper json,
                                PlatformTransactionManager manager, Clock clock) {
        this(mapper, reports, json, manager, clock, null);
    }

    /** 发布事务独立于网络调用，缩短锁占用；统一注入时钟与可选 005 派生索引同步服务。 */
    @Autowired
    public TrendArchiveService(TrendMapper mapper, TrendReportService reports, ObjectMapper json,
                                PlatformTransactionManager manager, Clock clock,
                                @Autowired(required = false) TrendRepoIndexService repoIndex) {
        this.mapper = mapper;
        this.reports = reports;
        this.json = json;
        transaction = new TransactionTemplate(manager);
        transaction.setTimeout(5);
        this.clock = clock;
        this.repoIndex = repoIndex;
    }

    /** 屋主查询或重放旧任务时，按归档编号读取，即使同一天已再次发布也可还原本次结果。 */
    TrendPublicationSummaryVO summary(String reportId) {
        var record = mapper.findVersion(reportId);
        if (record == null) return null;
        try {
            return TrendPublicationSummaryVO.from(reports.decode(record));
        } catch (BusinessException failure) {
            // 单个历史快照损坏时，任务的发布状态仍可核对。
            org.slf4j.LoggerFactory.getLogger(TrendArchiveService.class).warn("星潮历史任务摘要不可读：版本={}", reportId);
            return null;
        }
    }

    /** 同一 UUID 幂等；较旧采集不能覆盖较新内容，保留旧版本以供追溯。 */
    public TrendReportVO publish(String publicationId, TrendCollection collection) {
        if (publicationId == null || !publicationId.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
                || collection == null || collection.capturedAt() == null || collection.projects().isEmpty()
                || collection.projects().size() > 25) throw new BusinessException(ErrorCode.INVALID_PARAMETER);
        Set<String> names = new HashSet<>();
        int prevRank = 0;
        for (int i = 0; i < collection.projects().size(); i++) {
            var item = collection.projects().get(i).snapshot();
            // 允许因采编期跳过屋主已屏蔽仓库而保留其余项目真实官方排名（严格递增且在 1～25 之间），仍拒绝越界、倒序或重名。
            if (item == null || item.rankNum() < 1 || item.rankNum() > 25 || item.rankNum() <= prevRank
                    || !GithubTrendingParser.REPOSITORY.matcher(item.fullName()).matches()
                    || !item.repoUrl().equals("https://github.com/" + item.fullName())
                    || !names.add(item.fullName().toLowerCase(Locale.ROOT))) throw new BusinessException(ErrorCode.INVALID_PARAMETER);
            prevRank = item.rankNum();
        }
        LocalDate date = collection.capturedAt().atZone(ZoneId.of("Asia/Shanghai")).toLocalDate();
        boolean complete = collection.projects().stream().allMatch(project -> "NOT_REQUIRED".equals(project.snapshot().insightStatus())
                || (project.snapshot().insight() != null && Set.of("ANALYZED", "REUSED").contains(project.snapshot().insightStatus())));
        var view = new TrendReportVO(publicationId, "DAILY", date, collection.capturedAt(), clock.instant(),
                GithubTrendingParser.SOURCE, complete, collection.projects().stream().map(TrendCollection.Project::snapshot).toList());
        final String payload;
        try { payload = json.writeValueAsString(view); }
        catch (JsonProcessingException failure) { throw new BusinessException(ErrorCode.INTERNAL_ERROR); }
        if (payload.length() > 256 * 1024) throw new BusinessException(ErrorCode.PAYLOAD_TOO_LARGE);
        final String fingerprint = TrendSnapshotDiffer.boardFingerprint(view);
        boolean[] evictionRegistered = {false};
        boolean[] newlyPublished = {false};
        TrendReportVO published = transaction.execute(status -> {
            mapper.ensureDay(date);
            var current = mapper.lockDay(date);
            var previous = mapper.findVersion(publicationId);
            if (previous != null) {
                if (!previous.periodDate().equals(date) || !previous.capturedAt().equals(utc(collection.capturedAt()))) {
                    throw new BusinessException(ErrorCode.CONFLICT);
                }
                return reports.decode(previous);
            }
            if (current != null && current.id() != null && !current.capturedAt().isBefore(utc(collection.capturedAt()))) {
                throw new BusinessException(ErrorCode.CONFLICT, "已有更新的日报版本");
            }
            mapper.insertVersion(new TrendReportRecord(publicationId, date, utc(collection.capturedAt()), payload));
            if (mapper.publish(date, publicationId) != 1) throw new BusinessException(ErrorCode.CONFLICT);
            try {
                mapper.updateFingerprint(date, publicationId, fingerprint);
            } catch (BadSqlGrammarException unmigrated) {
                // 004 轻量指纹列尚未迁移时静默跳过，绝不阻断日报主发布。
                LOGGER.debug("004 榜单指纹列尚未迁移，跳过发布期指纹落库：periodDate={}", date);
            }
            newlyPublished[0] = true;
            // 在外层或本层事务真正提交后再清理热点缓存并同步 005 派生双表，避免未迁移异常污染外层事务或并发读到旧数据。
            if (TransactionSynchronizationManager.isSynchronizationActive()) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        reports.evictHotCache();
                        if (repoIndex != null) {
                            repoIndex.syncPublishedReportSafely(view);
                        }
                    }
                });
                evictionRegistered[0] = true;
            }
            return view;
        });
        if (newlyPublished[0] && !evictionRegistered[0]) {
            reports.evictHotCache();
            if (repoIndex != null) {
                repoIndex.syncPublishedReportSafely(published);
            }
        }
        return published;
    }

    /**
     * 幂等回填历史已发布日报缺失的 004 榜单指纹（仅处理 board_fingerprint IS NULL 的旧行，绝不覆盖并发新版本）。
     * 旧库尚未执行 004 迁移时优雅返回 0，损坏的历史快照安全跳过不中断整批。
     * @param batchLimit 单批最多处理的期数（自动钳位到 1～MAX_BACKFILL_BATCH）
     * @return 本批实际成功回填的行数
     */
    public int backfillMissingFingerprints(int batchLimit) {
        int safeLimit = Math.max(1, Math.min(batchLimit, MAX_BACKFILL_BATCH));
        List<TrendReportRecord> missing;
        try {
            missing = mapper.missingFingerprintVersions(safeLimit);
        } catch (BadSqlGrammarException unmigrated) {
            LOGGER.debug("004 榜单指纹列尚未迁移，跳过历史指纹回填");
            return 0;
        }
        if (missing == null || missing.isEmpty()) {
            return 0;
        }
        int updated = 0;
        for (var record : missing) {
            final TrendReportVO decoded;
            try {
                decoded = reports.decode(record);
            } catch (BusinessException damaged) {
                LOGGER.warn("星潮历史快照损坏，跳过指纹回填：periodDate={}", record.periodDate());
                continue;
            }
            String fp = TrendSnapshotDiffer.boardFingerprint(decoded);
            updated += mapper.fillMissingFingerprint(record.periodDate(), record.id(), fp);
        }
        if (updated > 0) {
            reports.evictHotCache();
        }
        return updated;
    }

    private static LocalDateTime utc(Instant instant) {
        // MySQL DATETIME(6) 只有微秒，先统一精度使幂等比较不因纳秒尾数产生冲突。
        return LocalDateTime.ofInstant(instant.truncatedTo(java.time.temporal.ChronoUnit.MICROS), ZoneOffset.UTC);
    }
}
