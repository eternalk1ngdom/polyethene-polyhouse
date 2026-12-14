package com.polyethene.polyhouse.service;

import com.polyethene.polyhouse.common.constant.ErrorCode;
import com.polyethene.polyhouse.common.exception.BusinessException;
import com.polyethene.polyhouse.mapper.TrendModerationMapper;
import com.polyethene.polyhouse.mapper.TrendRepoIndexMapper;
import com.polyethene.polyhouse.model.dto.TrendModerationDecisionDTO;
import com.polyethene.polyhouse.model.dto.TrendModerationQueryDTO;
import com.polyethene.polyhouse.model.entity.TrendModerationStatusCount;
import com.polyethene.polyhouse.model.entity.TrendRepoCatalogRecord;
import com.polyethene.polyhouse.model.entity.TrendRepoModerationRecord;
import com.polyethene.polyhouse.model.vo.TrendModerationDecisionVO;
import com.polyethene.polyhouse.model.vo.TrendModerationItemVO;
import com.polyethene.polyhouse.model.vo.TrendModerationListVO;
import com.polyethene.polyhouse.model.vo.TrendModerationScanVO;
import com.polyethene.polyhouse.model.vo.TrendPeriodBoardItemVO;
import com.polyethene.polyhouse.model.vo.TrendProjectVO;
import com.polyethene.polyhouse.model.vo.TrendReportVO;
import com.polyethene.polyhouse.service.trend.TrendModerationDetector;
import com.polyethene.polyhouse.service.trend.TrendOwnerAuthorization;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 星潮内容治理核心服务（0 元标旗待核查队列 + 全站屏蔽黑名单热缓存 + 存量目录一键扫描）。
 * 严守「自动规则只标旗不自动隐藏、屋主拍板后生效、绝不破坏不可变历史快照、旧库未迁 007 零 500 优雅降级」。
 */
@Service
public class TrendModerationService {
    /** 待核查状态：仅在屋主后台举手提醒，前台仍正常公开展示。 */
    public static final String STATUS_PENDING_REVIEW = "PENDING_REVIEW";
    /** 已屏蔽状态：全站公开读取自动过滤、未来重上榜自动跳过不拉 README 不调 AI。 */
    public static final String STATUS_BLOCKED = "BLOCKED";
    /** 已放行状态：屋主确认保留，未来不再重复标旗打扰。 */
    public static final String STATUS_APPROVED = "APPROVED";

    /** 自动规则标旗来源。 */
    public static final String SOURCE_AUTO_RULE = "AUTO_RULE";
    /** 屋主手动操作来源。 */
    public static final String SOURCE_MANUAL = "MANUAL";

    private static final Logger LOGGER = LoggerFactory.getLogger(TrendModerationService.class);
    private static final Duration BLOCKED_CACHE_TTL = Duration.ofSeconds(60);
    private static final int SCAN_BATCH_SIZE = 200;
    private static final int SCAN_MAX_BATCHES = 50;

    private final TrendModerationMapper moderationMapper;
    private final TrendRepoIndexMapper repoIndexMapper;
    private final TrendOwnerAuthorization ownerAuth;
    private final TransactionTemplate transaction;
    private final Clock clock;
    private final ObjectProvider<TrendReportService> reportServiceProvider;
    private final ObjectProvider<TrendPeriodBoardService> periodBoardServiceProvider;
    private final ObjectProvider<TrendAnnualService> annualServiceProvider;

    private volatile CachedBlocked blockedCache;

    /** 供纯单测使用的轻构造（不依赖 Spring 容器、事务管理器与关联缓存清理）。 */
    public TrendModerationService(TrendModerationMapper moderationMapper,
                                  TrendRepoIndexMapper repoIndexMapper,
                                  TrendOwnerAuthorization ownerAuth,
                                  Clock clock) {
        this(moderationMapper, repoIndexMapper, ownerAuth, null, clock, null, null, null);
    }

    /** 生产装配构造：通过 ObjectProvider 延迟联动清理全站只读热缓存，零循环依赖。 */
    @Autowired
    public TrendModerationService(TrendModerationMapper moderationMapper,
                                  @Autowired(required = false) TrendRepoIndexMapper repoIndexMapper,
                                  TrendOwnerAuthorization ownerAuth,
                                  @Autowired(required = false) PlatformTransactionManager transactionManager,
                                  Clock clock,
                                  ObjectProvider<TrendReportService> reportServiceProvider,
                                  ObjectProvider<TrendPeriodBoardService> periodBoardServiceProvider,
                                  ObjectProvider<TrendAnnualService> annualServiceProvider) {
        this.moderationMapper = moderationMapper;
        this.repoIndexMapper = repoIndexMapper;
        this.ownerAuth = ownerAuth;
        if (transactionManager != null) {
            TransactionTemplate tpl = new TransactionTemplate(transactionManager);
            tpl.setTimeout(5);
            this.transaction = tpl;
        } else {
            this.transaction = null;
        }
        this.clock = clock == null ? Clock.systemUTC() : clock;
        this.reportServiceProvider = reportServiceProvider;
        this.periodBoardServiceProvider = periodBoardServiceProvider;
        this.annualServiceProvider = annualServiceProvider;
    }

    /** 主动失效黑名单热缓存（供测试隔离或治理变更后立即生效）。 */
    public void evictBlockedCache() {
        this.blockedCache = null;
    }

    /**
     * 读取当前生效的已屏蔽仓库内存快照（带 60 秒热缓存）。
     * 旧库未迁 007 或数据库短时抖动时安全返回空集合，绝不阻断公开阅读与采编。
     */
    public BlockedSet currentBlockedSet() {
        Instant now = clock.instant();
        CachedBlocked cached = this.blockedCache;
        if (cached != null && now.isBefore(cached.expiresAt())) {
            return cached.set();
        }
        try {
            List<TrendRepoModerationRecord> rows = moderationMapper.findAllBlocked();
            BlockedSet next = BlockedSet.fromRecords(rows);
            this.blockedCache = new CachedBlocked(next, now.plus(BLOCKED_CACHE_TTL));
            return next;
        } catch (BadSqlGrammarException unmigrated) {
            LOGGER.debug("007 内容治理表尚未迁移，已屏蔽过滤优雅降级为空集");
            return BlockedSet.EMPTY;
        } catch (DataAccessException failure) {
            LOGGER.warn("读取内容治理屏蔽列表失败，降级为空集放行读取");
            return BlockedSet.EMPTY;
        }
    }

    /** 便捷判断单个仓库当前是否处于已屏蔽状态。 */
    public boolean isBlocked(String repositoryId, String fullName) {
        return currentBlockedSet().matches(repositoryId, fullName);
    }

    /**
     * 日刊发布成功后执行 0 元高置信度规则标旗入队（绝不阻塞发布，绝不自动隐藏）。
     * @return 本次新写入待核查队列的仓库数
     */
    public int flagFromDailyReport(TrendReportVO report) {
        if (report == null || report.items() == null || report.items().isEmpty()) {
            return 0;
        }
        int flagged = 0;
        try {
            for (TrendProjectVO item : report.items()) {
                if (item == null || item.fullName() == null) continue;
                String oneLiner = item.insight() == null ? null : item.insight().definition();
                List<String> signals = TrendModerationDetector.detectSignals(item.fullName(), item.description(), oneLiner);
                if (signals.isEmpty()) continue;
                if (insertPendingIfUntracked(item.repositoryId(), item.fullName(), signals, report.periodKey())) {
                    flagged++;
                }
            }
            if (flagged > 0) {
                LOGGER.info("星潮日刊自动标旗入队完成：period={}，新增待核查={}", report.periodKey(), flagged);
            }
        } catch (BadSqlGrammarException unmigrated) {
            LOGGER.debug("007 内容治理表尚未迁移，跳过日刊自动标旗");
        } catch (RuntimeException failure) {
            LOGGER.warn("星潮日刊自动标旗异常已降级忽略：{}", failure.getClass().getSimpleName());
        }
        return flagged;
    }

    /**
     * 官方周/月榜发布成功后执行 0 元高置信度规则标旗入队（绝不阻塞发布，绝不自动隐藏）。
     */
    public int flagFromPeriodBoard(List<TrendPeriodBoardItemVO> items, LocalDate seenDate) {
        if (items == null || items.isEmpty()) {
            return 0;
        }
        int flagged = 0;
        try {
            for (TrendPeriodBoardItemVO item : items) {
                if (item == null || item.fullName() == null) continue;
                String oneLiner = item.insight() == null ? null : item.insight().definition();
                List<String> signals = TrendModerationDetector.detectSignals(item.fullName(), item.description(), oneLiner);
                if (signals.isEmpty()) continue;
                if (insertPendingIfUntracked(item.repositoryId(), item.fullName(), signals, seenDate)) {
                    flagged++;
                }
            }
            if (flagged > 0) {
                LOGGER.info("星潮周期榜自动标旗入队完成：seenDate={}，新增待核查={}", seenDate, flagged);
            }
        } catch (BadSqlGrammarException unmigrated) {
            LOGGER.debug("007 内容治理表尚未迁移，跳过周期榜自动标旗");
        } catch (RuntimeException failure) {
            LOGGER.warn("星潮周期榜自动标旗异常已降级忽略：{}", failure.getClass().getSimpleName());
        }
        return flagged;
    }

    /** 屋主分页查询内容治理队列与三态汇总计数；旧库未迁 007 时温和返回 tableAvailable=false。 */
    public TrendModerationListVO list(TrendModerationQueryDTO request, String token) {
        requireOwnerSession(token);
        String status = request == null ? STATUS_PENDING_REVIEW : request.resolvedStatus();
        int page = request == null ? 1 : request.resolvedPage();
        int size = request == null ? 20 : request.resolvedSize();
        int offset = (page - 1) * size;

        try {
            StatusCounts counts = loadStatusCounts();
            long total = counts.forStatus(status);
            List<TrendRepoModerationRecord> records = total == 0L || offset >= total
                    ? List.of()
                    : moderationMapper.findByStatus(status, size, offset);
            Map<String, TrendRepoCatalogRecord> catalogMap = loadCatalogMetadataSafely(records);
            List<TrendModerationItemVO> items = records.stream()
                    .map(r -> toItemVO(r, matchCatalog(r, catalogMap)))
                    .toList();
            boolean hasMore = offset + items.size() < total;
            return new TrendModerationListVO(
                    true,
                    counts.pending(),
                    counts.blocked(),
                    counts.approved(),
                    status,
                    page,
                    size,
                    total,
                    hasMore,
                    items
            );
        } catch (BadSqlGrammarException unmigrated) {
            LOGGER.debug("007 内容治理表尚未迁移，治理列表查询返回 tableAvailable=false");
            return TrendModerationListVO.unavailable(status, page, size);
        }
    }

    /**
     * 屋主执行治理决定（BLOCK 屏蔽隐藏 / APPROVE 保留放行 / UNBLOCK 取消屏蔽恢复展示）。
     * 决定落库后立即清空黑名单缓存与全站星潮公开读缓存，秒级生效。
     */
    public TrendModerationDecisionVO decide(TrendModerationDecisionDTO request, String token) {
        requireOwnerSession(token);
        if (request == null || request.action() == null) {
            throw new BusinessException(ErrorCode.INVALID_PARAMETER, "治理请求参数不完整");
        }
        String action = request.action();
        String targetStatus = "BLOCK".equals(action) ? STATUS_BLOCKED : STATUS_APPROVED;
        String cleanNote = sanitizeNote(request.note());

        try {
            TrendRepoModerationRecord existing = findExistingRecord(request);
            String resolvedFullName = TrendModerationDetector.normalizeFullName(request.fullName());
            if (resolvedFullName == null && existing != null) {
                resolvedFullName = existing.fullName();
            }
            if (resolvedFullName == null) {
                throw new BusinessException(ErrorCode.INVALID_PARAMETER, "请输入合法的 GitHub 仓库名称（如 owner/repo）");
            }

            String resolvedRepoId = TrendModerationDetector.normalizeRepositoryId(request.repositoryId());
            if (resolvedRepoId == null && existing != null) {
                resolvedRepoId = existing.repositoryId();
            }
            LocalDate firstSeenDate = existing != null ? existing.firstSeenDate() : null;

            // 若缺少稳定 ID 或首次现身期号，尝试从 005 目录表补全（旧库未迁 005 优雅跳过）。
            TrendRepoCatalogRecord catalog = findSingleCatalogSafely(resolvedRepoId, resolvedFullName);
            if (catalog != null) {
                if (resolvedRepoId == null && catalog.repositoryId() != null) {
                    resolvedRepoId = TrendModerationDetector.normalizeRepositoryId(catalog.repositoryId());
                }
                if (firstSeenDate == null) {
                    firstSeenDate = catalog.firstPeriodDate();
                }
            }

            String repoKey = existing != null
                    ? existing.repoKey()
                    : TrendModerationDetector.canonicalRepoKey(resolvedRepoId, resolvedFullName);
            String detectSource = existing != null ? existing.detectSource() : SOURCE_MANUAL;
            String matchedSignals = existing != null ? existing.matchedSignals() : null;
            LocalDateTime nowUtc = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);

            TrendRepoModerationRecord toSave = new TrendRepoModerationRecord(
                    repoKey,
                    resolvedRepoId,
                    resolvedFullName,
                    targetStatus,
                    detectSource,
                    matchedSignals,
                    cleanNote,
                    firstSeenDate,
                    existing != null ? existing.createdAt() : nowUtc,
                    nowUtc,
                    nowUtc
            );
            moderationMapper.upsertDecision(toSave);
            evictAllTrendCaches();

            StatusCounts counts = loadStatusCounts();
            String message = switch (action) {
                case "BLOCK" -> "已屏蔽 " + resolvedFullName + "，全站公开视图已立即隐藏，未来重上榜也将自动跳过。";
                case "UNBLOCK" -> "已取消屏蔽 " + resolvedFullName + "，该仓库已恢复展示且不会重复标旗打扰。";
                default -> "已保留放行 " + resolvedFullName + "，后续榜单不会再重复标旗提醒。";
            };
            LOGGER.info("屋主完成内容治理决定：action={}，repoKey={}，fullName={}，status={}",
                    action, repoKey, resolvedFullName, targetStatus);
            return new TrendModerationDecisionVO(
                    true, targetStatus, repoKey, resolvedFullName,
                    counts.pending(), counts.blocked(), counts.approved(), message
            );
        } catch (BadSqlGrammarException unmigrated) {
            LOGGER.warn("007 内容治理表尚未迁移，无法写入治理决定");
            return new TrendModerationDecisionVO(
                    false, targetStatus,
                    request.repoKey() != null ? request.repoKey() : "",
                    request.fullName() != null ? request.fullName() : "",
                    0, 0, 0,
                    "数据库尚未执行 007 内容治理迁移脚本，请先完成迁移后再操作。"
            );
        }
    }

    /**
     * 屋主一键扫描存量 005 项目目录（0 元确定性规则扫描，仅将命中的未处理仓送入待核查队列，零删数据、绝不自动隐藏）。
     */
    public TrendModerationScanVO scanExisting(String token) {
        requireOwnerSession(token);
        try {
            // 先确认 007 表可用
            loadStatusCounts();
        } catch (BadSqlGrammarException unmigrated) {
            return new TrendModerationScanVO(false, false, 0, 0, 0, 0,
                    "数据库尚未执行 007 内容治理迁移脚本，请先完成迁移后再扫描。");
        }
        if (repoIndexMapper == null) {
            StatusCounts counts = loadStatusCounts();
            return new TrendModerationScanVO(true, false, 0, 0, 0, counts.pending(),
                    "当前环境未启用 005 存量项目目录，无法扫描历史仓库。");
        }

        int scanned = 0;
        int newlyFlagged = 0;
        int alreadyTracked = 0;
        try {
            for (int batch = 0; batch < SCAN_MAX_BATCHES; batch++) {
                List<TrendRepoCatalogRecord> rows = repoIndexMapper.findCatalogBatch(SCAN_BATCH_SIZE, batch * SCAN_BATCH_SIZE);
                if (rows == null || rows.isEmpty()) {
                    break;
                }
                for (TrendRepoCatalogRecord row : rows) {
                    scanned++;
                    List<String> signals = TrendModerationDetector.detectSignals(
                            row.fullName(), row.description(), row.latestDefinition());
                    if (signals.isEmpty()) {
                        continue;
                    }
                    if (insertPendingIfUntracked(row.repositoryId(), row.fullName(), signals, row.firstPeriodDate())) {
                        newlyFlagged++;
                    } else {
                        alreadyTracked++;
                    }
                }
                if (rows.size() < SCAN_BATCH_SIZE) {
                    break;
                }
            }
        } catch (BadSqlGrammarException unmigratedCatalog) {
            StatusCounts counts = loadStatusCounts();
            return new TrendModerationScanVO(true, false, 0, 0, 0, counts.pending(),
                    "数据库尚未执行 005 项目目录迁移脚本，暂无法扫描存量历史仓库。");
        }

        StatusCounts counts = loadStatusCounts();
        String msg = newlyFlagged > 0
                ? String.format("已扫描 %d 个存量仓库，新发现 %d 个命中项已送入「待核查」队列（绝未自动隐藏）。", scanned, newlyFlagged)
                : String.format("已扫描 %d 个存量仓库，未发现新的待核查项目%s。",
                        scanned, alreadyTracked > 0 ? "（" + alreadyTracked + " 个命中仓已在治理记录中）" : "");
        LOGGER.info("屋主完成存量仓库内容扫描：scanned={}，newlyFlagged={}，alreadyTracked={}，pendingTotal={}",
                scanned, newlyFlagged, alreadyTracked, counts.pending());
        return new TrendModerationScanVO(true, true, scanned, newlyFlagged, alreadyTracked, counts.pending(), msg);
    }

    private boolean insertPendingIfUntracked(String repositoryId, String fullName, List<String> signals, LocalDate firstSeenDate) {
        String cleanName = TrendModerationDetector.normalizeFullName(fullName);
        if (cleanName == null) {
            return false;
        }
        String cleanId = TrendModerationDetector.normalizeRepositoryId(repositoryId);
        String repoKey = TrendModerationDetector.canonicalRepoKey(cleanId, cleanName);

        // 先按规范主键与小写全名双重防重，确保已放行/已屏蔽的仓不会被不同键形式重复打扰。
        if (moderationMapper.findByRepoKey(repoKey) != null) {
            return false;
        }
        if (moderationMapper.findLatestByFullName(cleanName) != null) {
            return false;
        }
        LocalDateTime nowUtc = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        TrendRepoModerationRecord record = new TrendRepoModerationRecord(
                repoKey,
                cleanId,
                cleanName,
                STATUS_PENDING_REVIEW,
                SOURCE_AUTO_RULE,
                TrendModerationDetector.formatSignals(signals),
                null,
                firstSeenDate,
                nowUtc,
                nowUtc,
                null
        );
        return moderationMapper.insertPendingIfAbsent(record) > 0;
    }

    private TrendRepoModerationRecord findExistingRecord(TrendModerationDecisionDTO request) {
        if (request.repoKey() != null && !request.repoKey().isBlank()) {
            TrendRepoModerationRecord byKey = moderationMapper.findByRepoKey(request.repoKey().trim());
            if (byKey != null) return byKey;
        }
        String cleanId = TrendModerationDetector.normalizeRepositoryId(request.repositoryId());
        if (cleanId != null) {
            TrendRepoModerationRecord byIdKey = moderationMapper.findByRepoKey("id:" + cleanId);
            if (byIdKey != null) return byIdKey;
        }
        String cleanName = TrendModerationDetector.normalizeFullName(request.fullName());
        if (cleanName != null) {
            return moderationMapper.findLatestByFullName(cleanName);
        }
        return null;
    }

    private TrendRepoCatalogRecord findSingleCatalogSafely(String repositoryId, String fullName) {
        if (repoIndexMapper == null) {
            return null;
        }
        try {
            if (repositoryId != null) {
                TrendRepoCatalogRecord byId = repoIndexMapper.findCatalog("id:" + repositoryId);
                if (byId != null) return byId;
            }
            if (fullName != null) {
                TrendRepoCatalogRecord byName = repoIndexMapper.findLatestCatalogByFullName(fullName);
                if (byName != null) return byName;
            }
        } catch (DataAccessException ignored) {
            LOGGER.debug("005 目录表不可用，跳过治理元信息补全");
        }
        return null;
    }

    private Map<String, TrendRepoCatalogRecord> loadCatalogMetadataSafely(List<TrendRepoModerationRecord> records) {
        if (repoIndexMapper == null || records == null || records.isEmpty()) {
            return Map.of();
        }
        Map<String, TrendRepoCatalogRecord> result = new HashMap<>();
        try {
            List<String> keys = records.stream().map(TrendRepoModerationRecord::repoKey).distinct().toList();
            List<TrendRepoCatalogRecord> byKey = repoIndexMapper.findCatalogByRepoKeys(keys);
            if (byKey != null) {
                for (TrendRepoCatalogRecord row : byKey) {
                    result.put(row.repoKey(), row);
                    if (row.fullName() != null) {
                        result.put("name:" + row.fullName().toLowerCase(Locale.ROOT), row);
                    }
                }
            }
            List<String> names = records.stream().map(TrendRepoModerationRecord::fullName).distinct().toList();
            List<TrendRepoCatalogRecord> byName = repoIndexMapper.findCatalogByFullNames(names);
            if (byName != null) {
                for (TrendRepoCatalogRecord row : byName) {
                    result.putIfAbsent(row.repoKey(), row);
                    if (row.fullName() != null) {
                        result.putIfAbsent("name:" + row.fullName().toLowerCase(Locale.ROOT), row);
                    }
                }
            }
        } catch (DataAccessException ignored) {
            LOGGER.debug("005 目录表不可用，治理列表跳过站内摘要补充");
        }
        return result;
    }

    private static TrendRepoCatalogRecord matchCatalog(TrendRepoModerationRecord record,
                                                       Map<String, TrendRepoCatalogRecord> catalogMap) {
        TrendRepoCatalogRecord exact = catalogMap.get(record.repoKey());
        if (exact != null) return exact;
        if (record.fullName() != null) {
            return catalogMap.get("name:" + record.fullName().toLowerCase(Locale.ROOT));
        }
        return null;
    }

    private static TrendModerationItemVO toItemVO(TrendRepoModerationRecord record, TrendRepoCatalogRecord catalog) {
        String repoUrl = catalog != null && catalog.repoUrl() != null && !catalog.repoUrl().isBlank()
                ? catalog.repoUrl()
                : "https://github.com/" + record.fullName();
        return new TrendModerationItemVO(
                record.repoKey(),
                record.repositoryId(),
                record.fullName(),
                repoUrl,
                record.status(),
                record.detectSource(),
                record.matchedSignals(),
                record.note(),
                record.firstSeenDate() != null ? record.firstSeenDate() : (catalog != null ? catalog.firstPeriodDate() : null),
                catalog != null ? catalog.latestPeriodDate() : null,
                catalog != null ? catalog.latestDefinition() : null,
                catalog != null ? catalog.description() : null,
                toInstant(record.createdAt()),
                toInstant(record.updatedAt()),
                toInstant(record.reviewedAt())
        );
    }

    private StatusCounts loadStatusCounts() {
        List<TrendModerationStatusCount> rows = moderationMapper.countByStatus();
        long pending = 0;
        long blocked = 0;
        long approved = 0;
        if (rows != null) {
            for (TrendModerationStatusCount row : rows) {
                if (STATUS_PENDING_REVIEW.equals(row.status())) pending = row.count();
                else if (STATUS_BLOCKED.equals(row.status())) blocked = row.count();
                else if (STATUS_APPROVED.equals(row.status())) approved = row.count();
            }
        }
        return new StatusCounts(pending, blocked, approved);
    }

    private void evictAllTrendCaches() {
        evictBlockedCache();
        if (reportServiceProvider != null) {
            TrendReportService reports = reportServiceProvider.getIfAvailable();
            if (reports != null) reports.evictHotCache();
        }
        if (periodBoardServiceProvider != null) {
            TrendPeriodBoardService periodBoards = periodBoardServiceProvider.getIfAvailable();
            if (periodBoards != null) periodBoards.evictHotCache();
        }
        if (annualServiceProvider != null) {
            TrendAnnualService annual = annualServiceProvider.getIfAvailable();
            if (annual != null) annual.evictHotCache();
        }
    }

    private void requireOwnerSession(String token) {
        if (ownerAuth == null) {
            return;
        }
        if (transaction != null) {
            transaction.executeWithoutResult(status -> ownerAuth.lockSession(token));
        } else {
            ownerAuth.lockSession(token);
        }
    }

    private static String sanitizeNote(String raw) {
        if (raw == null) return null;
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return null;
        return trimmed.length() <= 200 ? trimmed : trimmed.substring(0, 200);
    }

    private static Instant toInstant(LocalDateTime utc) {
        return utc == null ? null : utc.toInstant(ZoneOffset.UTC);
    }

    private record StatusCounts(long pending, long blocked, long approved) {
        long forStatus(String status) {
            if (STATUS_BLOCKED.equals(status)) return blocked;
            if (STATUS_APPROVED.equals(status)) return approved;
            return pending;
        }
    }

    private record CachedBlocked(BlockedSet set, Instant expiresAt) {
    }

    /**
     * 不可变已屏蔽仓库匹配快照，支持按 repositoryId、repoKey 与忽略大小写的 fullName 毫秒级 O(1) 匹配。
     */
    public static final class BlockedSet {
        /** 空黑名单单例，零分配开销。 */
        public static final BlockedSet EMPTY = new BlockedSet(Set.of(), Set.of(), Set.of());

        private final Set<String> repoKeys;
        private final Set<String> repositoryIds;
        private final Set<String> fullNamesLower;

        private BlockedSet(Set<String> repoKeys, Set<String> repositoryIds, Set<String> fullNamesLower) {
            this.repoKeys = Set.copyOf(repoKeys);
            this.repositoryIds = Set.copyOf(repositoryIds);
            this.fullNamesLower = Set.copyOf(fullNamesLower);
        }

        /** 由持久层 BLOCKED 记录构建不可变过滤快照。 */
        public static BlockedSet fromRecords(List<TrendRepoModerationRecord> records) {
            if (records == null || records.isEmpty()) {
                return EMPTY;
            }
            Set<String> keys = new LinkedHashSet<>();
            Set<String> ids = new LinkedHashSet<>();
            Set<String> names = new LinkedHashSet<>();
            for (TrendRepoModerationRecord record : records) {
                if (record == null) continue;
                if (record.repoKey() != null && !record.repoKey().isBlank()) {
                    keys.add(record.repoKey());
                }
                if (record.repositoryId() != null && !record.repositoryId().isBlank()) {
                    ids.add(record.repositoryId());
                    keys.add("id:" + record.repositoryId());
                }
                if (record.fullName() != null && !record.fullName().isBlank()) {
                    String lower = record.fullName().trim().toLowerCase(Locale.ROOT);
                    names.add(lower);
                    keys.add("name:" + lower);
                }
            }
            return keys.isEmpty() && ids.isEmpty() && names.isEmpty()
                    ? EMPTY
                    : new BlockedSet(keys, ids, names);
        }

        /** 当前是否没有任何已屏蔽仓库。 */
        public boolean isEmpty() {
            return repoKeys.isEmpty() && repositoryIds.isEmpty() && fullNamesLower.isEmpty();
        }

        /** 判断指定仓库是否命中屏蔽列表（兼容缺失 repositoryId 或大小写差异）。 */
        public boolean matches(String repositoryId, String fullName) {
            if (isEmpty()) return false;
            if (repositoryId != null && !repositoryId.isBlank() && repositoryIds.contains(repositoryId.trim())) {
                return true;
            }
            if (fullName != null && !fullName.isBlank()) {
                String lower = fullName.trim().toLowerCase(Locale.ROOT);
                return fullNamesLower.contains(lower);
            }
            return false;
        }

        /** 判断 005 派生表行（repoKey + fullName）是否命中屏蔽列表。 */
        public boolean matchesRepoKey(String repoKey, String fullName) {
            if (isEmpty()) return false;
            if (repoKey != null && repoKeys.contains(repoKey)) {
                return true;
            }
            if (repoKey != null && repoKey.startsWith("id:") && repositoryIds.contains(repoKey.substring(3))) {
                return true;
            }
            return fullName != null && !fullName.isBlank() && fullNamesLower.contains(fullName.trim().toLowerCase(Locale.ROOT));
        }

        /** 导出给 SQL NOT IN 参数绑定的不可变主键列表。 */
        public List<String> blockedRepoKeysList() {
            return List.copyOf(repoKeys);
        }

        /** 导出给 SQL NOT IN 参数绑定的小写仓库名列表。 */
        public List<String> blockedFullNamesLowerList() {
            return List.copyOf(fullNamesLower);
        }

        /**
         * 过滤单期日刊公开视图中的已屏蔽仓库（含主条目与退榜区），并同步修正异动计数；
         * 绝不修改底层不可变历史快照。
         */
        public TrendReportVO filterDailyReport(TrendReportVO report) {
            if (report == null || isEmpty()) {
                return report;
            }
            List<TrendProjectVO> visibleItems = report.items().stream()
                    .filter(item -> !matches(item.repositoryId(), item.fullName()))
                    .toList();
            com.polyethene.polyhouse.model.vo.TrendPresenceSummaryVO summary = report.presenceSummary();
            boolean summaryChanged = false;
            if (summary != null) {
                var visibleDropped = summary.droppedItems().stream()
                        .filter(d -> !matches(d.repositoryId(), d.fullName()))
                        .toList();
                int newCount = 0;
                int newTopCount = 0;
                int returningCount = 0;
                int streakCount = 0;
                for (TrendProjectVO item : visibleItems) {
                    if (item.presence() == null) continue;
                    String status = item.presence().status();
                    if ("NEW".equals(status)) newCount++;
                    else if ("NEW_TOP".equals(status)) {
                        newCount++;
                        newTopCount++;
                    } else if ("RETURNING".equals(status)) returningCount++;
                    else if ("STREAK".equals(status)) streakCount++;
                }
                if (visibleItems.size() != report.items().size()
                        || visibleDropped.size() != summary.droppedItems().size()) {
                    summary = new com.polyethene.polyhouse.model.vo.TrendPresenceSummaryVO(
                            summary.previousDate(),
                            summary.lookbackDays(),
                            newCount,
                            newTopCount,
                            returningCount,
                            streakCount,
                            visibleDropped
                    );
                    summaryChanged = true;
                }
            }
            if (visibleItems.size() == report.items().size() && !summaryChanged) {
                return report;
            }
            return new TrendReportVO(
                    report.reportId(),
                    report.periodType(),
                    report.periodKey(),
                    report.capturedAt(),
                    report.publishedAt(),
                    report.sourceUrl(),
                    report.insightComplete(),
                    visibleItems,
                    summary,
                    report.boardStatus(),
                    report.duplicateOfDate()
            );
        }
    }
}
