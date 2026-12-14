package com.polyethene.polyhouse.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.polyethene.polyhouse.common.constant.ErrorCode;
import com.polyethene.polyhouse.common.exception.BusinessException;
import com.polyethene.polyhouse.config.TrendProperties;
import com.polyethene.polyhouse.mapper.TrendMapper;
import com.polyethene.polyhouse.mapper.TrendRepoIndexMapper;
import com.polyethene.polyhouse.model.dto.TrendPeriodsQueryDTO;
import com.polyethene.polyhouse.model.dto.TrendReportQueryDTO;
import com.polyethene.polyhouse.model.dto.TrendWindowQueryDTO;
import com.polyethene.polyhouse.model.entity.TrendPeriodDigest;
import com.polyethene.polyhouse.model.entity.TrendRepoAppearanceRecord;
import com.polyethene.polyhouse.model.entity.TrendRepoCatalogRecord;
import com.polyethene.polyhouse.model.entity.TrendReportRecord;
import com.polyethene.polyhouse.model.vo.TrendPeriodsVO;
import com.polyethene.polyhouse.model.vo.TrendReportVO;
import com.polyethene.polyhouse.model.vo.TrendWindowStatsVO;
import com.polyethene.polyhouse.service.trend.TrendMemoryCache;
import com.polyethene.polyhouse.service.trend.TrendMonthWindowAggregator;
import com.polyethene.polyhouse.service.trend.TrendPresenceCalculator;
import com.polyethene.polyhouse.service.trend.TrendRisingStarRule;
import com.polyethene.polyhouse.service.trend.TrendSnapshotDiffer;
import com.polyethene.polyhouse.service.trend.TrendWindowAggregator;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 公开查询以数据库发布指针为准，并辅以有界进程内热点缓存降压；可选内容 Redis 与身份无关，阅读不会触发生成。 */
@Service
public class TrendReportService {
    private static final Logger LOGGER = LoggerFactory.getLogger(TrendReportService.class);
    private static final String LATEST_KEY = "LATEST";
    private static final int REPORT_CACHE_LIMIT = 24;
    private static final int WINDOW_CACHE_LIMIT = 24;
    private static final int PERIODS_CACHE_LIMIT = 32;
    /** 跨月/跨页及超长连续冻榜溯源首发更新日时向前多读的轻量指纹条数（最多 30 行约 2 KB）。 */
    private static final int DIGEST_PRIOR_LOOKBACK = 30;
    private static final Duration LATEST_TTL = Duration.ofSeconds(60);
    private static final Duration SPECIFIC_TTL = Duration.ofMinutes(5);
    private static final Duration PERIODS_TTL = Duration.ofSeconds(60);

    private final TrendMapper mapper;
    private final ObjectMapper json;
    private final TrendProperties settings;
    private final TrendReportCache cache;
    private final TrendRepoIndexMapper indexMapper;
    private final TrendModerationService moderationService;
    private final AtomicLong cacheEpoch = new AtomicLong();
    private final TrendMemoryCache<String, TrendReportVO> reportHotCache;
    private final TrendMemoryCache<String, TrendWindowStatsVO> windowHotCache;
    private final TrendMemoryCache<String, TrendPeriodsVO> periodsHotCache;

    /** 延迟到实际查询才访问新表，未迁移的既有应用仍可正常启动。 */
    public TrendReportService(TrendMapper mapper, ObjectMapper json, TrendProperties settings) {
        this(mapper, json, settings, null, Clock.systemUTC(), null);
    }

    /** 兼容既有测试构造：使用默认 UTC 时钟初始化进程内热点缓存。 */
    public TrendReportService(TrendMapper mapper, ObjectMapper json, TrendProperties settings, TrendReportCache cache) {
        this(mapper, json, settings, cache, Clock.systemUTC(), null);
    }

    /** 兼容既有 5 参测试构造（不依赖 005 派生双表）。 */
    public TrendReportService(TrendMapper mapper, ObjectMapper json, TrendProperties settings,
                              TrendReportCache cache, Clock clock) {
        this(mapper, json, settings, cache, clock, null);
    }

    /** 兼容既有 6 参构造（不注入内容治理服务）。 */
    public TrendReportService(TrendMapper mapper, ObjectMapper json, TrendProperties settings,
                              TrendReportCache cache, Clock clock, TrendRepoIndexMapper indexMapper) {
        this(mapper, json, settings, cache, clock, indexMapper, null);
    }

    /** 内容缓存独立开关，可选注入 005 派生双表 Mapper 与 007 内容治理过滤服务，统一由时钟驱动有界热点缓存。 */
    @Autowired
    public TrendReportService(TrendMapper mapper, ObjectMapper json, TrendProperties settings,
                              TrendReportCache cache, Clock clock,
                              @Autowired(required = false) TrendRepoIndexMapper indexMapper,
                              @Autowired(required = false) TrendModerationService moderationService) {
        this.mapper = mapper;
        this.json = json;
        this.settings = settings;
        this.cache = cache;
        this.indexMapper = indexMapper;
        this.moderationService = moderationService;
        Clock effectiveClock = clock == null ? Clock.systemUTC() : clock;
        this.reportHotCache = new TrendMemoryCache<>(REPORT_CACHE_LIMIT, effectiveClock);
        this.windowHotCache = new TrendMemoryCache<>(WINDOW_CACHE_LIMIT, effectiveClock);
        this.periodsHotCache = new TrendMemoryCache<>(PERIODS_CACHE_LIMIT, effectiveClock);
    }

    /** 当前发布代数：日报发布主动失效时递增，供简报查询零循环依赖感知底层日榜变更。 */
    public long cacheEpoch() {
        return cacheEpoch.get();
    }

    /** 发布新日报后主动清空全部进程内热点缓存；先递增代数再清空，防止并发回源把旧版写回新代数。 */
    public void evictHotCache() {
        cacheEpoch.incrementAndGet();
        reportHotCache.clear();
        windowHotCache.clear();
        periodsHotCache.clear();
    }

    /** 校验日期与周期，优先命中进程内有界热点缓存，未命中时回源并实时附加前 7 日榜单异动；无报告返回 404。 */
    public TrendReportVO report(TrendReportQueryDTO request) {
        requireEnabled();
        if (!"DAILY".equals(request.periodType())) throw invalid();
        LocalDate date = date(request.periodKey());
        String cacheKey = date == null ? LATEST_KEY : date.toString();
        long epoch = cacheEpoch.get();
        TrendReportVO cached = reportHotCache.get(cacheKey, epoch);
        if (cached != null) {
            return cached;
        }
        EnrichedReport enriched = enrichWithPresence(loadPublishedReport(date));
        TrendReportVO visible = filterBlocked(enriched.view());
        if (enriched.cacheable() && epoch == cacheEpoch.get()) {
            Duration ttl = date == null ? LATEST_TTL : SPECIFIC_TTL;
            reportHotCache.put(cacheKey, visible, ttl, epoch);
            if (date == null) {
                reportHotCache.put(visible.periodKey().toString(), visible, SPECIFIC_TTL, epoch);
            }
        }
        return visible;
    }

    /** 只用最近已发布版本中的稳定 ID 排采集顺序；没有历史或读不到提示时仍可生成首份日报。 */
    public Set<String> missingInsightIds() {
        try {
            requireEnabled();
            var latest = loadPublishedReport(null);
            return latest.items().stream().filter(item -> item.insight() == null)
                    .map(item -> item.repositoryId()).filter(id -> id != null && id.matches("[1-9][0-9]{0,18}"))
                    .collect(Collectors.toUnmodifiableSet());
        } catch (BusinessException failure) {
            if (failure.getErrorCode() != ErrorCode.NOT_FOUND) LOGGER.warn("星潮上期缺稿提示不可用，沿原榜序补全");
            return Set.of();
        }
    }

    private TrendReportVO loadPublishedReport(LocalDate date) {
        try {
            // Redis 仅维护单槽最新期视图，指定历史期直接单次查库，避免多跑一次头部查询和必未命中的 Redis Lua 往返。
            if (date == null && cache != null && cache.enabled()) {
                var header = mapper.latestHeader();
                if (header == null) throw new BusinessException(ErrorCode.NOT_FOUND);
                String cached = cache.read(header);
                if (cached != null) {
                    try { return decode(new TrendReportRecord(header.id(), header.periodDate(), header.capturedAt(), cached)); }
                    catch (BusinessException damagedCache) { LOGGER.warn("Trend cached content rejected; reading published database version"); }
                }
                var record = mapper.findVersion(header.id());
                if (record == null) throw unavailable();
                var view = decode(record);
                cache.write(record);
                return view;
            }
            var record = date == null ? mapper.latest() : mapper.published(date);
            if (record == null) throw new BusinessException(ErrorCode.NOT_FOUND);
            return decode(record);
        } catch (DataAccessException failure) { throw unavailable(); }
    }

    /**
     * 基于前 7 个自然日已发布快照实时计算异动身份；历史查询或单条归档异常时优雅降级，
     * 仅在未发生数据库降级时标记可缓存，防止短暂连接抖动把降级结果写入热点缓存。
     */
    private EnrichedReport enrichWithPresence(TrendReportVO current) {
        LocalDate anchor = current.periodKey();
        List<TrendReportRecord> priorRecords;
        try {
            priorRecords = mapper.publishedRange(anchor.minusDays(TrendPresenceCalculator.LOOKBACK_DAYS), anchor.minusDays(1));
        } catch (DataAccessException failure) {
            LOGGER.warn("星潮前 7 日历史快照读取失败，降级隐藏当期异动标识");
            return new EnrichedReport(attachRisingStars(current), false);
        }
        if (priorRecords == null || priorRecords.isEmpty()) {
            return new EnrichedReport(attachRisingStars(current), true);
        }
        List<TrendReportVO> priorViews = new ArrayList<>(priorRecords.size());
        for (var record : priorRecords) {
            try {
                priorViews.add(decode(record));
            } catch (BusinessException damaged) {
                LOGGER.warn("星潮历史快照损坏已跳过：periodDate={}", record.periodDate());
            }
        }
        TrendReportVO enriched = TrendPresenceCalculator.enrich(current, priorViews);
        if (TrendSnapshotDiffer.STATUS_UNCHANGED.equals(enriched.boardStatus())
                && enriched.duplicateOfDate() != null) {
            LocalDate trueOrigin = resolveTrueFreezeOrigin(current, enriched.duplicateOfDate());
            if (!trueOrigin.equals(enriched.duplicateOfDate())) {
                enriched = enriched.withUnchangedBoard(trueOrigin);
            }
        }
        return new EnrichedReport(attachRisingStars(enriched), true);
    }

    /** 统一在公开查询返回视图上附加单一权威规则判定的潜力新星标记，不修改不可变归档 JSON。 */
    private static TrendReportVO attachRisingStars(TrendReportVO report) {
        var enrichedItems = report.items().stream()
                .map(item -> item.withRisingStar(TrendRisingStarRule.isRisingStar(item)))
                .toList();
        return new TrendReportVO(
                report.reportId(), report.periodType(), report.periodKey(),
                report.capturedAt(), report.publishedAt(), report.sourceUrl(),
                report.insightComplete(), enrichedItems, report.presenceSummary(),
                report.boardStatus(), report.duplicateOfDate()
        );
    }

    /**
     * 当连续冻榜超过 7 天异动窗口时，通过 004 轻量指纹向前继续回溯最多 30 期，
     * 使单日页「跳至更新日」一步直达真正首发更新日并与月历保持一致；未迁移旧库时安全保留窗口内首发日零报错。
     */
    private LocalDate resolveTrueFreezeOrigin(TrendReportVO current, LocalDate windowOrigin) {
        String fingerprint = TrendSnapshotDiffer.boardFingerprint(current);
        final List<TrendPeriodDigest> earlierDigests;
        try {
            earlierDigests = mapper.latestDigestsBefore(windowOrigin, DIGEST_PRIOR_LOOKBACK);
        } catch (DataAccessException unmigratedOrUnavailable) {
            LOGGER.debug("004 轻量指纹超长冻榜溯源不可用，保留 7 日窗内首发日：origin={}", windowOrigin);
            return windowOrigin;
        }
        if (earlierDigests == null || earlierDigests.isEmpty()) {
            return windowOrigin;
        }
        LocalDate origin = windowOrigin;
        for (var digest : earlierDigests) {
            if (fingerprint.equals(digest.boardFingerprint())) {
                origin = digest.periodDate();
            } else {
                break;
            }
        }
        return origin;
    }

    /** 支持游标分页与按月查询两种有界模式（互斥），优先命中 60 秒热点缓存，不计算全表 COUNT。 */
    public TrendPeriodsVO periods(TrendPeriodsQueryDTO request) {
        requireEnabled();
        if (!"DAILY".equals(request.periodType()) || request.limit() < 1 || request.limit() > 30) throw invalid();
        if (request.month() != null && request.before() != null) throw invalid();
        YearMonth month = yearMonth(request.month());
        LocalDate before = date(request.before());
        String cacheKey = month != null
                ? "M:" + month
                : "B:" + (before == null ? "FIRST" : before) + ":" + request.limit();
        long epoch = cacheEpoch.get();
        TrendPeriodsVO cached = periodsHotCache.get(cacheKey, epoch);
        if (cached != null) {
            return cached;
        }
        try {
            var bounds = mapper.periodBounds();
            LocalDate earliest = bounds == null ? null : bounds.earliestDate();
            LocalDate latest = bounds == null ? null : bounds.latestDate();
            final TrendPeriodsVO result = month != null
                    ? loadMonthPeriods(month, earliest, latest)
                    : loadPagedPeriods(before, request.limit(), earliest, latest);
            if (epoch == cacheEpoch.get()) {
                periodsHotCache.put(cacheKey, result, PERIODS_TTL, epoch);
            }
            return result;
        } catch (DataAccessException failure) { throw unavailable(); }
    }

    private TrendPeriodsVO loadMonthPeriods(YearMonth month, LocalDate earliest, LocalDate latest) {
        LocalDate start = month.atDay(1);
        LocalDate end = month.atEndOfMonth();
        try {
            var digests = mapper.periodDigestsInMonth(start, end);
            List<TrendPeriodDigest> safeDigests = digests == null ? List.of() : digests;
            List<LocalDate> dates = safeDigests.stream().map(TrendPeriodDigest::periodDate).toList();
            List<TrendPeriodsVO.PeriodStatus> statuses = buildPeriodStatuses(safeDigests);
            return new TrendPeriodsVO("DAILY", dates, null, earliest, latest, statuses);
        } catch (BadSqlGrammarException unmigrated) {
            // 旧库尚未执行 004_trend_period_digest.sql 时自动退回纯日期查询，零报错降级。
            LOGGER.debug("004 榜单指纹列尚未迁移，按月查询退回纯日期模式：month={}", month);
            var monthDates = mapper.periodsInMonth(start, end);
            return new TrendPeriodsVO("DAILY", monthDates == null ? List.of() : monthDates, null, earliest, latest);
        }
    }

    private TrendPeriodsVO loadPagedPeriods(LocalDate before, int limit, LocalDate earliest, LocalDate latest) {
        try {
            var digests = mapper.periodDigests(before, limit + 1);
            List<TrendPeriodDigest> safeDigests = digests == null ? List.of() : digests;
            boolean more = safeDigests.size() > limit;
            var pageDigests = safeDigests.subList(0, Math.min(safeDigests.size(), limit));
            List<LocalDate> page = pageDigests.stream().map(TrendPeriodDigest::periodDate).toList();
            List<TrendPeriodsVO.PeriodStatus> statuses = buildPeriodStatuses(pageDigests);
            return new TrendPeriodsVO("DAILY", page, more ? page.getLast() : null, earliest, latest, statuses);
        } catch (BadSqlGrammarException unmigrated) {
            LOGGER.debug("004 榜单指纹列尚未迁移，游标分页退回纯日期模式：before={}", before);
            var dates = mapper.periods(before, limit + 1);
            List<LocalDate> safeDates = dates == null ? List.of() : dates;
            boolean more = safeDates.size() > limit;
            var page = safeDates.subList(0, Math.min(safeDates.size(), limit));
            return new TrendPeriodsVO("DAILY", page, more ? page.getLast() : null, earliest, latest);
        }
    }

    /**
     * 基于轻量 64 位指纹邻期比对推导各期 UPDATED / UNCHANGED 与首发更新日；
     * 未回填（fingerprint=null）的旧行保守记为 UPDATED 并断开同榜链，绝不假阳性误标。
     */
    private List<TrendPeriodsVO.PeriodStatus> buildPeriodStatuses(List<TrendPeriodDigest> descDigests) {
        if (descDigests.isEmpty()) {
            return List.of();
        }
        boolean hasAnyFingerprint = descDigests.stream()
                .anyMatch(d -> d.boardFingerprint() != null && !d.boardFingerprint().isBlank());
        if (!hasAnyFingerprint) {
            return List.of();
        }
        LocalDate oldestInPage = descDigests.getLast().periodDate();
        List<TrendPeriodDigest> priorDesc = mapper.latestDigestsBefore(oldestInPage, DIGEST_PRIOR_LOOKBACK);
        List<TrendPeriodDigest> ascTimeline = new ArrayList<>((priorDesc == null ? 0 : priorDesc.size()) + descDigests.size());
        if (priorDesc != null) {
            for (int i = priorDesc.size() - 1; i >= 0; i--) {
                ascTimeline.add(priorDesc.get(i));
            }
        }
        for (int i = descDigests.size() - 1; i >= 0; i--) {
            ascTimeline.add(descDigests.get(i));
        }

        Map<LocalDate, TrendPeriodsVO.PeriodStatus> statusByDate = new HashMap<>(descDigests.size() * 2);
        String currentEffectiveFp = null;
        LocalDate currentEffectiveDate = null;
        for (var digest : ascTimeline) {
            String fp = digest.boardFingerprint();
            if (fp == null || fp.isBlank()) {
                statusByDate.put(digest.periodDate(),
                        new TrendPeriodsVO.PeriodStatus(digest.periodDate(), TrendSnapshotDiffer.STATUS_UPDATED, null));
                currentEffectiveFp = null;
                currentEffectiveDate = null;
            } else if (fp.equals(currentEffectiveFp)) {
                statusByDate.put(digest.periodDate(),
                        new TrendPeriodsVO.PeriodStatus(digest.periodDate(), TrendSnapshotDiffer.STATUS_UNCHANGED, currentEffectiveDate));
            } else {
                statusByDate.put(digest.periodDate(),
                        new TrendPeriodsVO.PeriodStatus(digest.periodDate(), TrendSnapshotDiffer.STATUS_UPDATED, null));
                currentEffectiveFp = fp;
                currentEffectiveDate = digest.periodDate();
            }
        }

        List<TrendPeriodsVO.PeriodStatus> orderedDesc = new ArrayList<>(descDigests.size());
        for (var digest : descDigests) {
            orderedDesc.add(statusByDate.get(digest.periodDate()));
        }
        return orderedDesc;
    }

    /**
     * 基于已发布日榜做 7 日或 30 日窗口确定性统计；优先命中进程内热点缓存，锚点无日报返回 404，绝不触发采集或模型调用。
     * 30 日窗口直读 005 派生双表免反序列化大 JSON；旧库未迁移 005 时返回明确服务提示且不影响 7 日风向。
     */
    public TrendWindowStatsVO window(TrendWindowQueryDTO request) {
        if (request == null || !"DAILY".equals(request.periodType()) || !request.isValidDays()) throw invalid();
        requireEnabled();
        int days = request.days();
        LocalDate requested = date(request.periodKey());
        String cacheKey = days + ":" + (requested == null ? LATEST_KEY : requested);
        long epoch = cacheEpoch.get();
        TrendWindowStatsVO cached = windowHotCache.get(cacheKey, epoch);
        if (cached != null) {
            return cached;
        }
        TrendWindowStatsVO stats = days == TrendMonthWindowAggregator.WINDOW_DAYS
                ? computeMonthWindow(requested)
                : computeWeekWindow(request.periodKey());
        if (epoch == cacheEpoch.get()) {
            Duration ttl = requested == null ? LATEST_TTL : SPECIFIC_TTL;
            windowHotCache.put(cacheKey, stats, ttl, epoch);
            if (requested == null) {
                windowHotCache.put(days + ":" + stats.anchorDate(), stats, SPECIFIC_TTL, epoch);
            }
        }
        return stats;
    }

    private TrendWindowStatsVO computeWeekWindow(String periodKey) {
        var snapshot = windowSnapshot(periodKey);
        return TrendWindowAggregator.aggregate(snapshot.anchorDate(), snapshot.reports());
    }

    private TrendWindowStatsVO computeMonthWindow(LocalDate requested) {
        LocalDate anchor;
        try {
            var header = requested == null ? mapper.latestHeader() : mapper.publishedHeader(requested);
            if (header == null) throw new BusinessException(ErrorCode.NOT_FOUND);
            anchor = header.periodDate();
        } catch (DataAccessException failure) {
            throw unavailable();
        }
        if (indexMapper == null) {
            throw new BusinessException(ErrorCode.SERVICE_UNAVAILABLE, "30 日风向需先完成 005 索引迁移，请暂先查看近 7 日风向");
        }
        LocalDate start = anchor.minusDays(TrendMonthWindowAggregator.MAX_LOOKBACK_DAYS - 1);
        List<TrendRepoAppearanceRecord> appearances;
        try {
            appearances = indexMapper.findAppearancesInDateRange(start, anchor);
        } catch (BadSqlGrammarException unmigrated) {
            LOGGER.warn("30 日风向查询遇到未迁移的 005 派生表，优雅提示用户切换 7 日风向");
            throw new BusinessException(ErrorCode.SERVICE_UNAVAILABLE, "30 日风向需先完成 005 索引迁移，请暂先查看近 7 日风向");
        } catch (DataAccessException failure) {
            throw unavailable();
        }
        if (appearances == null || appearances.isEmpty()
                || appearances.stream().noneMatch(row -> anchor.equals(row.periodDate()))) {
            throw new BusinessException(ErrorCode.SERVICE_UNAVAILABLE, "30 日风向索引正在补齐，请稍后重试或先查看近 7 日风向");
        }
        TrendModerationService.BlockedSet blocked = currentBlocked();
        if (!blocked.isEmpty()) {
            appearances = appearances.stream()
                    .filter(row -> !blocked.matchesRepoKey(row.repoKey(), row.fullName()))
                    .toList();
        }
        List<String> repoKeys = appearances.stream()
                .map(TrendRepoAppearanceRecord::repoKey)
                .filter(k -> k != null && !k.isBlank())
                .distinct()
                .toList();
        Map<String, TrendRepoCatalogRecord> catalogByKey = new HashMap<>(repoKeys.size() * 2);
        if (!repoKeys.isEmpty()) {
            try {
                List<TrendRepoCatalogRecord> catalogRows = indexMapper.findCatalogByRepoKeys(repoKeys);
                if (catalogRows != null) {
                    for (var row : catalogRows) {
                        catalogByKey.put(row.repoKey(), row);
                    }
                }
            } catch (DataAccessException failure) {
                LOGGER.warn("30 日风向目录元数据补充失败，降级仅用流水表聚合");
            }
        }
        return TrendMonthWindowAggregator.aggregate(anchor, appearances, catalogByKey);
    }

    private record EnrichedReport(TrendReportVO view, boolean cacheable) { }

    /** 读取指定锚点日（默认最新已发布日）最长 20 个自然日的已发布日报快照（前 10 日当前弹性窗 + 紧邻不重叠上期窗），供 2A 统计与 2B 跨周简报共用。 */
    public WindowSnapshot windowSnapshot(String periodKey) {
        requireEnabled();
        LocalDate requested = date(periodKey);
        try {
            var header = requested == null ? mapper.latestHeader() : mapper.publishedHeader(requested);
            if (header == null) throw new BusinessException(ErrorCode.NOT_FOUND);
            LocalDate anchor = header.periodDate();
            LocalDate start = anchor.minusDays(TrendWindowAggregator.MAX_COMPARISON_LOOKBACK_DAYS - 1);
            var records = mapper.publishedRange(start, anchor);
            if (records == null || records.isEmpty()) throw new BusinessException(ErrorCode.NOT_FOUND);
            var decoded = records.stream().map(this::decode).map(this::filterBlocked).toList();
            if (decoded.stream().noneMatch(item -> anchor.equals(item.periodKey()))) throw unavailable();
            return new WindowSnapshot(anchor, decoded);
        } catch (DataAccessException failure) { throw unavailable(); }
    }

    private TrendModerationService.BlockedSet currentBlocked() {
        return moderationService == null ? TrendModerationService.BlockedSet.EMPTY : moderationService.currentBlockedSet();
    }

    private TrendReportVO filterBlocked(TrendReportVO view) {
        return currentBlocked().filterDailyReport(view);
    }

    /**
     * 冻结的 7 日已发布日报窗口快照。
     * @param anchorDate 观察窗口锚点日期（北京时间）
     * @param reports 窗口内已通过结构校验的已发布日报列表
     */
    public record WindowSnapshot(LocalDate anchorDate, java.util.List<TrendReportVO> reports) {
        /** 冻结列表，防止跨服务共享时被意外修改。 */
        public WindowSnapshot {
            reports = java.util.List.copyOf(reports);
        }
    }

    /** 读取归档时检查结构和版本身份，损坏数据不以成功报告公开。 */
    public TrendReportVO decode(TrendReportRecord record) {
        try {
            if (record.payload() == null || record.payload().length() > 256 * 1024) throw unavailable();
            var view = json.readValue(record.payload(), TrendReportVO.class);
            // JSON保留纳秒而DATETIME(6)仅有微秒，以相同精度验证身份，不能误拒合法历史快照。
            if (!record.id().equals(view.reportId()) || !record.periodDate().equals(view.periodKey())
                    || !"DAILY".equals(view.periodType()) || view.items().isEmpty() || view.items().size() > 25
                    || view.capturedAt() == null || record.capturedAt() != null && !record.capturedAt().equals(
                    LocalDateTime.ofInstant(view.capturedAt().truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC))) throw unavailable();
            return view;
        } catch (JsonProcessingException | IllegalArgumentException failure) { throw unavailable(); }
    }

    private void requireEnabled() { if (!settings.enabled()) throw unavailable(); }

    private static LocalDate date(String value) {
        if (value == null) return null;
        if (!value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) throw invalid();
        try {
            var parsed = LocalDate.parse(value);
            if (parsed.getYear() < 1000) throw invalid();
            return parsed;
        }
        catch (DateTimeParseException failure) { throw invalid(); }
    }

    private static YearMonth yearMonth(String value) {
        if (value == null) return null;
        if (!value.matches("[0-9]{4}-(0[1-9]|1[0-2])")) throw invalid();
        try {
            var parsed = YearMonth.parse(value);
            if (parsed.getYear() < 1000) throw invalid();
            return parsed;
        } catch (DateTimeParseException failure) { throw invalid(); }
    }

    private static BusinessException invalid() { return new BusinessException(ErrorCode.INVALID_PARAMETER); }
    private static BusinessException unavailable() { return new BusinessException(ErrorCode.SERVICE_UNAVAILABLE); }
}
