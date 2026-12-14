package com.polyethene.polyhouse.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.polyethene.polyhouse.common.annotation.RequireRole;
import com.polyethene.polyhouse.common.constant.ErrorCode;
import com.polyethene.polyhouse.common.constant.UserRoleEnum;
import com.polyethene.polyhouse.common.exception.BusinessException;
import com.polyethene.polyhouse.config.TrendAiProperties;
import com.polyethene.polyhouse.config.TrendPeriodBoardProperties;
import com.polyethene.polyhouse.config.TrendProperties;
import com.polyethene.polyhouse.mapper.TrendPeriodBoardMapper;
import com.polyethene.polyhouse.mapper.TrendRepoIndexMapper;
import com.polyethene.polyhouse.model.dto.TrendPeriodBoardQueryDTO;
import com.polyethene.polyhouse.model.dto.TrendPeriodBoardSyncDTO;
import com.polyethene.polyhouse.model.entity.TrendAiRepository;
import com.polyethene.polyhouse.model.entity.TrendCollection;
import com.polyethene.polyhouse.model.entity.TrendPeriodBoardRecord;
import com.polyethene.polyhouse.model.entity.TrendRepoCatalogRecord;
import com.polyethene.polyhouse.model.vo.TrendInsightVO;
import com.polyethene.polyhouse.model.vo.TrendPeriodBoardItemVO;
import com.polyethene.polyhouse.model.vo.TrendPeriodBoardStatusVO;
import com.polyethene.polyhouse.model.vo.TrendPeriodBoardSummaryVO;
import com.polyethene.polyhouse.model.vo.TrendPeriodBoardSyncVO;
import com.polyethene.polyhouse.model.vo.TrendPeriodBoardVO;
import com.polyethene.polyhouse.model.vo.TrendProjectVO;
import com.polyethene.polyhouse.service.trend.GithubTrendClient;
import com.polyethene.polyhouse.service.trend.GithubTrendingParser;
import com.polyethene.polyhouse.service.trend.TrendInsightCodec;
import com.polyethene.polyhouse.service.trend.TrendJobThrottle;
import com.polyethene.polyhouse.service.trend.TrendMemoryCache;
import com.polyethene.polyhouse.service.trend.TrendOwnerAuthorization;
import com.polyethene.polyhouse.service.trend.TrendPeriodBoardKeys;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicLong;

/**
 * GitHub 官方周榜/月榜三层瀑布低耗采编与公开只读服务：
 * 第 1 层零 GitHub API 全量复用站内 tool_trend_ai_repository 中文解读；
 * 第 2 层对未命中缓存的仓库按上限（默认 25 仓即全员补齐，可按需调低或设 0）补拉资料并共享 10 元月预算硬锁做 AI 解读；
 * 第 3 层其余未解读条目以 BRIEF_ONLY 原榜简览保留完整事实，绝不阻塞发布。
 */
@Service
public class TrendPeriodBoardService {
    /** 周期榜原榜简览状态代号。 */
    public static final String INSIGHT_BRIEF_ONLY = "BRIEF_ONLY";
    /** 周期榜站内零费用复用状态代号。 */
    public static final String INSIGHT_REUSED = "REUSED";
    /** 周期榜本次限量新补解读状态代号。 */
    public static final String INSIGHT_ANALYZED = "ANALYZED";

    private static final Logger LOGGER = LoggerFactory.getLogger(TrendPeriodBoardService.class);
    private static final int AVAILABLE_PERIOD_LIMIT = 52;
    private static final int HOT_CACHE_MAX_ENTRIES = 32;
    private static final Duration LATEST_TTL = Duration.ofSeconds(60);
    private static final Duration HISTORY_TTL = Duration.ofMinutes(5);
    private static final TypeReference<List<TrendPeriodBoardItemVO>> ITEMS_TYPE = new TypeReference<>() { };

    private final TrendPeriodBoardMapper boardMapper;
    private final TrendRepoIndexMapper repoIndexMapper;
    private final TrendAiLedger aiLedger;
    private final TrendAiService aiService;
    private final TrendInsightCodec insightCodec;
    private final GithubTrendClient source;
    private final TrendOwnerAuthorization ownerAuth;
    private final TrendJobStore jobStore;
    private final TrendProperties moduleProperties;
    private final TrendAiProperties aiProperties;
    private final TrendPeriodBoardProperties periodBoardProperties;
    private final TrendModerationService moderationService;
    private final ObjectMapper json;
    private final TransactionTemplate transaction;
    private final Clock clock;

    private final TrendMemoryCache<String, TrendPeriodBoardVO> hotCache;
    private final AtomicLong cacheEpoch = new AtomicLong(1);
    private final Semaphore syncGate = new Semaphore(1);
    private final Map<String, Instant> manualCooldownUntil = new ConcurrentHashMap<>();

    /** 兼容既有 14 参构造（不注入内容治理服务）。 */
    public TrendPeriodBoardService(TrendPeriodBoardMapper boardMapper,
                                   TrendRepoIndexMapper repoIndexMapper,
                                   TrendAiLedger aiLedger,
                                   TrendAiService aiService,
                                   TrendInsightCodec insightCodec,
                                   GithubTrendClient source,
                                   TrendOwnerAuthorization ownerAuth,
                                   TrendJobStore jobStore,
                                   TrendProperties moduleProperties,
                                   TrendAiProperties aiProperties,
                                   TrendPeriodBoardProperties periodBoardProperties,
                                   ObjectMapper json,
                                   PlatformTransactionManager transactionManager,
                                   Clock clock) {
        this(boardMapper, repoIndexMapper, aiLedger, aiService, insightCodec, source, ownerAuth, jobStore,
                moduleProperties, aiProperties, periodBoardProperties, null, json, transactionManager, clock);
    }

    /** 装配周/月榜采编、复用缓存、内容治理过滤与有界进程内热缓存。 */
    @Autowired
    public TrendPeriodBoardService(TrendPeriodBoardMapper boardMapper,
                                   @Autowired(required = false) TrendRepoIndexMapper repoIndexMapper,
                                   TrendAiLedger aiLedger,
                                   TrendAiService aiService,
                                   TrendInsightCodec insightCodec,
                                   GithubTrendClient source,
                                   TrendOwnerAuthorization ownerAuth,
                                   @Autowired(required = false) TrendJobStore jobStore,
                                   TrendProperties moduleProperties,
                                   TrendAiProperties aiProperties,
                                   TrendPeriodBoardProperties periodBoardProperties,
                                   @Autowired(required = false) TrendModerationService moderationService,
                                   ObjectMapper json,
                                   PlatformTransactionManager transactionManager,
                                   Clock clock) {
        this.boardMapper = boardMapper;
        this.repoIndexMapper = repoIndexMapper;
        this.aiLedger = aiLedger;
        this.aiService = aiService;
        this.insightCodec = insightCodec;
        this.source = source;
        this.ownerAuth = ownerAuth;
        this.jobStore = jobStore;
        this.moduleProperties = moduleProperties;
        this.aiProperties = aiProperties;
        this.periodBoardProperties = periodBoardProperties;
        this.moderationService = moderationService;
        this.json = json;
        this.transaction = new TransactionTemplate(transactionManager);
        this.transaction.setTimeout(5);
        this.clock = clock == null ? Clock.systemUTC() : clock;
        this.hotCache = new TrendMemoryCache<>(HOT_CACHE_MAX_ENTRIES, this.clock);
    }

    /** 主动失效全部进程内周/月榜热缓存，供集成测试隔离或手工刷新使用。 */
    public void evictHotCache() {
        cacheEpoch.incrementAndGet();
        hotCache.clear();
    }

    /**
     * 公开只读查询官方周榜或月榜快照；旧库未迁移 006 时安全返回 BOARD_UNAVAILABLE，绝不返回 500。
     */
    public TrendPeriodBoardVO query(TrendPeriodBoardQueryDTO request) {
        if (request == null || !TrendPeriodBoardKeys.isValidBoardType(request.boardType())) {
            throw new BusinessException(ErrorCode.INVALID_PARAMETER, "榜单周期类型仅支持 WEEKLY 或 MONTHLY");
        }
        String boardType = request.boardType();
        String requestedKey = request.periodKey();
        if (requestedKey != null && !TrendPeriodBoardKeys.isValidPeriodKey(boardType, requestedKey)) {
            throw new BusinessException(ErrorCode.INVALID_PARAMETER, "期号与榜单周期不匹配或日期非法");
        }

        String cacheKey = boardType + ":" + (requestedKey == null ? "LATEST" : requestedKey);
        long epoch = cacheEpoch.get();
        TrendPeriodBoardVO cached = hotCache.get(cacheKey, epoch);
        if (cached != null) {
            return cached;
        }

        try {
            List<String> periods = boardMapper.listPeriodKeys(boardType, AVAILABLE_PERIOD_LIMIT);
            List<String> available = periods == null ? List.of() : List.copyOf(periods);
            if (available.isEmpty()) {
                return TrendPeriodBoardVO.empty(boardType);
            }
            TrendPeriodBoardRecord record = requestedKey == null
                    ? boardMapper.findLatest(boardType)
                    : boardMapper.findByTypeAndPeriod(boardType, requestedKey);
            if (record == null) {
                return requestedKey == null
                        ? TrendPeriodBoardVO.empty(boardType)
                        : TrendPeriodBoardVO.notFound(boardType, requestedKey, available);
            }
            List<TrendPeriodBoardItemVO> items = decodeItems(record.payload());
            TrendModerationService.BlockedSet blocked = currentBlocked();
            int visibleCount = record.itemCount();
            int visibleReused = record.reusedInsightCount();
            int visibleFresh = record.freshInsightCount();
            int visibleNewFaces = record.newFaceCount();
            if (!blocked.isEmpty()) {
                List<TrendPeriodBoardItemVO> filtered = items.stream()
                        .filter(item -> !blocked.matches(item.repositoryId(), item.fullName()))
                        .toList();
                if (filtered.size() != items.size()) {
                    items = filtered;
                    visibleCount = filtered.size();
                    visibleReused = (int) filtered.stream()
                            .filter(i -> INSIGHT_REUSED.equals(i.insightStatus()) && i.insight() != null).count();
                    visibleFresh = (int) filtered.stream()
                            .filter(i -> INSIGHT_ANALYZED.equals(i.insightStatus()) && i.insight() != null).count();
                    visibleNewFaces = (int) filtered.stream().filter(i -> !i.seenInDailyArchive()).count();
                }
            }
            TrendPeriodBoardVO view = new TrendPeriodBoardVO(
                    TrendPeriodBoardVO.STATUS_READY,
                    record.boardType(),
                    record.periodKey(),
                    toInstant(record.capturedAt()),
                    toInstant(record.publishedAt()),
                    record.sourceUrl(),
                    visibleCount,
                    visibleReused,
                    visibleFresh,
                    visibleNewFaces,
                    available,
                    items);
            hotCache.put(cacheKey, view, requestedKey == null ? LATEST_TTL : HISTORY_TTL, epoch);
            return view;
        } catch (BadSqlGrammarException unmigrated) {
            LOGGER.debug("006 官方周/月榜表尚未迁移，只读查询返回 BOARD_UNAVAILABLE：boardType={}", boardType);
            return TrendPeriodBoardVO.unavailable(boardType);
        }
    }

    /**
     * 屋主只读查询官方周/月榜发布台状态（最新周/月期号、解读复用统计、自动调度状态与补解读上限）。
     */
    public TrendPeriodBoardStatusVO status(String token) {
        requireOwnerSession(token);
        Instant now = clock.instant();
        String currentWeekly = TrendPeriodBoardKeys.currentPeriodKey(TrendPeriodBoardKeys.TYPE_WEEKLY, now);
        String currentMonthly = TrendPeriodBoardKeys.currentPeriodKey(TrendPeriodBoardKeys.TYPE_MONTHLY, now);
        boolean moduleEnabled = moduleProperties.enabled();
        boolean autoConfigured = periodBoardProperties.autoEnabled();
        boolean paused = isSchedulePaused();
        boolean autoActive = moduleEnabled && autoConfigured && !paused;
        int maxNew = periodBoardProperties.resolvedMaxNewInsights();

        try {
            TrendPeriodBoardSummaryVO latestWeekly = toSummary(boardMapper.findLatestSummary(TrendPeriodBoardKeys.TYPE_WEEKLY));
            TrendPeriodBoardSummaryVO latestMonthly = toSummary(boardMapper.findLatestSummary(TrendPeriodBoardKeys.TYPE_MONTHLY));
            return new TrendPeriodBoardStatusVO(true, moduleEnabled, autoActive, autoConfigured, paused,
                    maxNew, currentWeekly, currentMonthly, latestWeekly, latestMonthly);
        } catch (BadSqlGrammarException unmigrated) {
            return new TrendPeriodBoardStatusVO(false, moduleEnabled, false, autoConfigured, paused,
                    maxNew, currentWeekly, currentMonthly, null, null);
        }
    }

    /**
     * 屋主手动触发当期官方周榜或月榜采编（精确 OWNER 会话校验 + INSIDER 算力门槛 + 同周期幂等防重）。
     */
    @RequireRole(UserRoleEnum.INSIDER)
    public TrendPeriodBoardSyncVO manualSync(TrendPeriodBoardSyncDTO request, String token) {
        if (request == null || !TrendPeriodBoardKeys.isValidBoardType(request.boardType())) {
            throw new BusinessException(ErrorCode.INVALID_PARAMETER, "榜单周期类型仅支持 WEEKLY 或 MONTHLY");
        }
        requireOwnerSession(token);
        String boardType = request.boardType();
        if (!moduleProperties.enabled()) {
            return new TrendPeriodBoardSyncVO(TrendPeriodBoardSyncVO.OUTCOME_UNAVAILABLE,
                    "星潮模块当前未开启，无法采编官方周期榜", null);
        }

        Instant now = clock.instant();
        String periodKey = TrendPeriodBoardKeys.currentPeriodKey(boardType, now);
        TrendPeriodBoardSyncVO prechecked = checkExistingOrUnavailable(boardType, periodKey, true);
        if (prechecked != null) {
            return prechecked;
        }

        Instant coolUntil = manualCooldownUntil.get(boardType);
        if (coolUntil != null && now.isBefore(coolUntil)) {
            long wait = Math.max(1L, Duration.between(now, coolUntil).toSeconds());
            throw new TrendJobThrottle(wait);
        }

        if (!syncGate.tryAcquire()) {
            throw new TrendJobThrottle(15);
        }
        try {
            TrendPeriodBoardSyncVO result = executeSyncOrBackfill(boardType, periodKey);
            if (TrendPeriodBoardSyncVO.OUTCOME_PUBLISHED.equals(result.outcome())) {
                manualCooldownUntil.put(boardType,
                        clock.instant().plusSeconds(periodBoardProperties.resolvedManualCooldownSeconds()));
            }
            return result;
        } finally {
            syncGate.release();
        }
    }

    /**
     * 供低频后台自动调度器调用：同周期已存在时零外网请求直接返回 ALREADY_EXISTS，绝不重复抓榜或重复扣费。
     */
    @RequireRole(UserRoleEnum.INSIDER)
    public TrendPeriodBoardSyncVO syncIfAbsentForSchedule(String boardType) {
        if (!TrendPeriodBoardKeys.isValidBoardType(boardType) || !moduleProperties.enabled()) {
            return new TrendPeriodBoardSyncVO(TrendPeriodBoardSyncVO.OUTCOME_UNAVAILABLE, "模块未开启", null);
        }
        String periodKey = TrendPeriodBoardKeys.currentPeriodKey(boardType, clock.instant());
        TrendPeriodBoardSyncVO prechecked = checkExistingOrUnavailable(boardType, periodKey, false);
        if (prechecked != null) {
            return prechecked;
        }
        if (!syncGate.tryAcquire()) {
            return new TrendPeriodBoardSyncVO(TrendPeriodBoardSyncVO.OUTCOME_UNAVAILABLE, "已有周期榜采编任务运行中", null);
        }
        try {
            return executeSync(boardType, periodKey);
        } finally {
            syncGate.release();
        }
    }

    private TrendPeriodBoardSyncVO checkExistingOrUnavailable(String boardType, String periodKey, boolean allowBackfillMissing) {
        try {
            TrendPeriodBoardRecord existing = boardMapper.findSummaryByTypeAndPeriod(boardType, periodKey);
            if (existing != null) {
                if (allowBackfillMissing && hasMissingInsights(existing)) {
                    return null;
                }
                return new TrendPeriodBoardSyncVO(
                        TrendPeriodBoardSyncVO.OUTCOME_ALREADY_EXISTS,
                        "当期 " + periodKey + " 榜单已归档，已自动跳过重复采编",
                        toSummary(existing));
            }
            return null;
        } catch (BadSqlGrammarException unmigrated) {
            LOGGER.warn("006 官方周/月榜表尚未迁移，取消采编：boardType={}, periodKey={}", boardType, periodKey);
            return new TrendPeriodBoardSyncVO(TrendPeriodBoardSyncVO.OUTCOME_UNAVAILABLE,
                    "数据库尚未执行 006 官方周/月榜迁移脚本，请先完成迁移", null);
        }
    }

    private static boolean hasMissingInsights(TrendPeriodBoardRecord summary) {
        if (summary == null || summary.itemCount() <= 0) {
            return false;
        }
        return (summary.reusedInsightCount() + summary.freshInsightCount()) < summary.itemCount();
    }

    private TrendPeriodBoardSyncVO executeSyncOrBackfill(String boardType, String periodKey) {
        TrendPeriodBoardRecord existing;
        try {
            existing = boardMapper.findByTypeAndPeriod(boardType, periodKey);
        } catch (BadSqlGrammarException unmigrated) {
            return new TrendPeriodBoardSyncVO(TrendPeriodBoardSyncVO.OUTCOME_UNAVAILABLE,
                    "数据库尚未执行 006 官方周/月榜迁移脚本，请先完成迁移", null);
        }
        if (existing == null) {
            return executeSync(boardType, periodKey);
        }
        if (!hasMissingInsights(existing)) {
            return new TrendPeriodBoardSyncVO(
                    TrendPeriodBoardSyncVO.OUTCOME_ALREADY_EXISTS,
                    "当期 " + periodKey + " 榜单已归档，已自动跳过重复采编",
                    toSummary(existing));
        }
        return backfillMissingInsights(existing);
    }

    /**
     * 原位补齐当期已归档快照中暂缺的中文精读：
     * 绝不重抓 GitHub Trending 榜单、绝不动原排名与已有解读，仅对缺稿项走站内免费复用 + 按上限补读。
     */
    private TrendPeriodBoardSyncVO backfillMissingInsights(TrendPeriodBoardRecord existing) {
        String boardType = existing.boardType();
        String periodKey = existing.periodKey();
        List<TrendPeriodBoardItemVO> mutableItems = new ArrayList<>(decodeItems(existing.payload()));
        List<Integer> missingIndices = new ArrayList<>();
        List<TrendProjectVO> missingRawProjects = new ArrayList<>();
        TrendModerationService.BlockedSet blocked = currentBlocked();
        for (int i = 0; i < mutableItems.size(); i++) {
            TrendPeriodBoardItemVO item = mutableItems.get(i);
            if (item.insight() == null && !blocked.matches(item.repositoryId(), item.fullName())) {
                missingIndices.add(i);
                missingRawProjects.add(toProjectForEnrichment(item));
            }
        }
        if (missingIndices.isEmpty()) {
            return new TrendPeriodBoardSyncVO(
                    TrendPeriodBoardSyncVO.OUTCOME_ALREADY_EXISTS,
                    "当期 " + periodKey + " 榜单解读已齐全，无需补齐",
                    toSummary(existing));
        }

        CatalogIndex catalogIndex = loadCatalogIndexSafely(missingRawProjects);
        List<WorkingSlot> slots = new ArrayList<>(missingIndices.size());
        Set<Long> lookupRepoIds = new LinkedHashSet<>();
        for (int idx = 0; idx < missingIndices.size(); idx++) {
            TrendPeriodBoardItemVO item = mutableItems.get(missingIndices.get(idx));
            TrendProjectVO raw = missingRawProjects.get(idx);
            TrendRepoCatalogRecord catalogRow = catalogIndex.match(raw);
            String effectiveRepoId = raw.repositoryId() != null ? raw.repositoryId()
                    : (catalogRow == null ? null : catalogRow.repositoryId());
            Long parsedId = parsePositiveLong(effectiveRepoId);
            if (parsedId != null) {
                lookupRepoIds.add(parsedId);
            }
            slots.add(new WorkingSlot(raw.withRepositoryId(effectiveRepoId), parsedId,
                    item.seenInDailyArchive(), item.latestDailyPeriod()));
        }

        // 第 1 层：优先零 API、零费用复用站内已沉淀解读。
        Map<Long, TrendAiRepository> cachedRepos = aiLedger.repositories(lookupRepoIds);
        List<WorkingSlot> cacheMisses = new ArrayList<>();
        for (WorkingSlot slot : slots) {
            TrendInsightVO reused = decodeCachedInsight(slot.parsedRepoId, cachedRepos);
            if (reused != null) {
                slot.insightStatus = INSIGHT_REUSED;
                slot.insight = reused;
            } else {
                cacheMisses.add(slot);
            }
        }

        // 第 2 层：仅对仍缺解读的条目按配置上限补读，严格共用 10 元共享月预算硬锁。
        int maxNew = periodBoardProperties.resolvedMaxNewInsights();
        Instant capturedAt = toInstant(existing.capturedAt());
        Instant enrichAnchor = capturedAt != null ? capturedAt : clock.instant();
        if (maxNew > 0 && !cacheMisses.isEmpty() && aiProperties.enabled() && aiProperties.ready()) {
            List<WorkingSlot> selectedSlots = cacheMisses.subList(0, Math.min(maxNew, cacheMisses.size()));
            List<TrendProjectVO> selectedProjects = selectedSlots.stream().map(slot -> slot.project).toList();
            List<TrendCollection.Project> enrichedMaterials = source.enrichSelectedProjects(
                    selectedProjects, enrichAnchor, () -> { });
            if (!enrichedMaterials.isEmpty()) {
                String executionId = UUID.randomUUID().toString();
                TrendCollection enrichedCollection = aiService.enrich(
                        executionId,
                        new TrendCollection(enrichAnchor, enrichedMaterials),
                        () -> { });
                List<TrendCollection.Project> aiResults = enrichedCollection.projects();
                for (int i = 0; i < Math.min(selectedSlots.size(), aiResults.size()); i++) {
                    WorkingSlot slot = selectedSlots.get(i);
                    TrendProjectVO snap = aiResults.get(i).snapshot();
                    if (snap.repositoryId() != null) {
                        slot.project = slot.project.withRepositoryId(snap.repositoryId());
                    }
                    if (snap.insight() != null) {
                        slot.insight = snap.insight();
                        slot.insightStatus = INSIGHT_ANALYZED.equals(snap.insightStatus())
                                ? INSIGHT_ANALYZED : INSIGHT_REUSED;
                    }
                }
            }
        }

        int newlyFilled = 0;
        for (int idx = 0; idx < missingIndices.size(); idx++) {
            WorkingSlot slot = slots.get(idx);
            if (slot.insight == null) {
                continue;
            }
            int pos = missingIndices.get(idx);
            TrendPeriodBoardItemVO old = mutableItems.get(pos);
            String finalRepoId = slot.project.repositoryId() != null ? slot.project.repositoryId() : old.repositoryId();
            mutableItems.set(pos, new TrendPeriodBoardItemVO(
                    old.rankNum(),
                    finalRepoId,
                    old.fullName(),
                    old.repoUrl(),
                    old.description(),
                    old.primaryLanguage(),
                    old.totalStars(),
                    old.starsAdded(),
                    old.forksCount(),
                    old.seenInDailyArchive(),
                    old.latestDailyPeriod(),
                    slot.insightStatus,
                    slot.insight));
            newlyFilled++;
        }

        if (newlyFilled == 0) {
            return new TrendPeriodBoardSyncVO(
                    TrendPeriodBoardSyncVO.OUTCOME_UNAVAILABLE,
                    String.format("当期 %s 尚缺 %d 篇解读，因未开启 AI、预算或冷却限制暂未补齐",
                            periodKey, missingIndices.size()),
                    toSummary(existing));
        }

        int reusedCount = 0;
        int freshCount = 0;
        for (TrendPeriodBoardItemVO item : mutableItems) {
            if (INSIGHT_REUSED.equals(item.insightStatus()) && item.insight() != null) {
                reusedCount++;
            } else if (INSIGHT_ANALYZED.equals(item.insightStatus()) && item.insight() != null) {
                freshCount++;
            }
        }
        int remainingMissing = Math.max(0, mutableItems.size() - reusedCount - freshCount);
        Instant publishedAt = clock.instant();
        TrendPeriodBoardRecord updated = new TrendPeriodBoardRecord(
                existing.boardType(),
                existing.periodKey(),
                existing.capturedAt(),
                LocalDateTime.ofInstant(publishedAt, ZoneOffset.UTC),
                existing.sourceUrl(),
                existing.itemCount(),
                reusedCount,
                freshCount,
                existing.newFaceCount(),
                encodeItems(mutableItems));
        transaction.executeWithoutResult(status -> boardMapper.updateBackfilledInsights(updated));
        cacheEpoch.incrementAndGet();

        TrendPeriodBoardSummaryVO summary = toSummary(updated);
        LOGGER.info("星潮周期榜缺稿原位补齐完成：type={}，period={}，本次补齐={}，复用总计={}，新补总计={}，剩余缺稿={}",
                boardType, periodKey, newlyFilled, reusedCount, freshCount, remainingMissing);
        String msg = remainingMissing == 0
                ? String.format("已为 %s 原位补齐 %d 篇中文精读（全期 %d/%d 篇已齐全）",
                        periodKey, newlyFilled, mutableItems.size(), mutableItems.size())
                : String.format("已为 %s 原位补齐 %d 篇中文精读（尚缺 %d 篇待补）",
                        periodKey, newlyFilled, remainingMissing);
        return new TrendPeriodBoardSyncVO(TrendPeriodBoardSyncVO.OUTCOME_PUBLISHED, msg, summary);
    }

    private static TrendProjectVO toProjectForEnrichment(TrendPeriodBoardItemVO item) {
        return new TrendProjectVO(
                item.rankNum(),
                item.repositoryId(),
                item.fullName(),
                item.repoUrl(),
                item.description(),
                item.primaryLanguage(),
                item.totalStars(),
                item.starsAdded(),
                item.forksCount(),
                null,
                null,
                "UNKNOWN",
                "INSUFFICIENT_EVIDENCE",
                "UNAVAILABLE",
                "UNAVAILABLE",
                "NOT_ANALYZED");
    }

    private TrendPeriodBoardSyncVO executeSync(String boardType, String periodKey) {
        // 进锁后二次核对，消除并发窗口下的重复外网请求。
        TrendPeriodBoardSyncVO again = checkExistingOrUnavailable(boardType, periodKey, false);
        if (again != null) {
            return again;
        }

        GithubTrendingParser.PeriodSince since = TrendPeriodBoardKeys.toPeriodSince(boardType);
        GithubTrendClient.PeriodListing listing = source.fetchPeriodListing(since, () -> { });
        List<TrendProjectVO> rawItems = listing.items();
        if (rawItems == null || rawItems.isEmpty()) {
            throw new BusinessException(ErrorCode.SERVICE_UNAVAILABLE, "GitHub 官方周期榜为空，已放弃本次发布");
        }
        TrendModerationService.BlockedSet blocked = currentBlocked();
        if (!blocked.isEmpty()) {
            int beforeCount = rawItems.size();
            rawItems = rawItems.stream()
                    .filter(item -> !blocked.matches(item.repositoryId(), item.fullName()))
                    .toList();
            if (rawItems.size() < beforeCount) {
                LOGGER.info("星潮周期榜采编已自动跳过已屏蔽仓库：type={}，period={}，跳过数={}",
                        boardType, periodKey, beforeCount - rawItems.size());
            }
            if (rawItems.isEmpty()) {
                throw new BusinessException(ErrorCode.SERVICE_UNAVAILABLE, "当期榜单条目均处于已屏蔽状态，已跳过归档");
            }
        }

        // 读取 005 目录表用于反查缺失的稳定 repositoryId 并标注是否曾在站内日榜出现；旧库未迁 005 时优雅降级。
        CatalogIndex catalogIndex = loadCatalogIndexSafely(rawItems);
        List<WorkingSlot> slots = new ArrayList<>(rawItems.size());
        Set<Long> lookupRepoIds = new LinkedHashSet<>();

        for (TrendProjectVO raw : rawItems) {
            TrendRepoCatalogRecord catalog = catalogIndex.match(raw);
            String effectiveRepoId = raw.repositoryId() != null ? raw.repositoryId()
                    : (catalog != null ? catalog.repositoryId() : null);
            boolean seenInDaily = catalog != null;
            LocalDate latestDailyPeriod = catalog == null ? null : catalog.latestPeriodDate();
            Long parsedId = parsePositiveLong(effectiveRepoId);
            if (parsedId != null) {
                lookupRepoIds.add(parsedId);
            }
            slots.add(new WorkingSlot(raw.withRepositoryId(effectiveRepoId), parsedId, seenInDaily, latestDailyPeriod));
        }

        // 第 1 层：零 GitHub API、零费用全量复用站内 tool_trend_ai_repository 中文解读。
        Map<Long, TrendAiRepository> cachedRepos = aiLedger.repositories(lookupRepoIds);
        List<WorkingSlot> cacheMisses = new ArrayList<>();
        for (WorkingSlot slot : slots) {
            TrendInsightVO reused = decodeCachedInsight(slot.parsedRepoId, cachedRepos);
            if (reused != null) {
                slot.insightStatus = INSIGHT_REUSED;
                slot.insight = reused;
            } else {
                cacheMisses.add(slot);
            }
        }

        // 第 2 层：按配置上限补解读（默认 25 仓全员补齐，设 0 时直接跳过，严格共用 10 元共享月预算硬锁）。
        int maxNew = periodBoardProperties.resolvedMaxNewInsights();
        if (maxNew > 0 && !cacheMisses.isEmpty() && aiProperties.enabled() && aiProperties.ready()) {
            List<WorkingSlot> selectedSlots = cacheMisses.subList(0, Math.min(maxNew, cacheMisses.size()));
            List<TrendProjectVO> selectedProjects = selectedSlots.stream().map(slot -> slot.project).toList();
            List<TrendCollection.Project> enrichedMaterials = source.enrichSelectedProjects(
                    selectedProjects, listing.capturedAt(), () -> { });
            if (!enrichedMaterials.isEmpty()) {
                String executionId = UUID.randomUUID().toString();
                TrendCollection enrichedCollection = aiService.enrich(
                        executionId,
                        new TrendCollection(listing.capturedAt(), enrichedMaterials),
                        () -> { });
                List<TrendCollection.Project> aiResults = enrichedCollection.projects();
                for (int i = 0; i < Math.min(selectedSlots.size(), aiResults.size()); i++) {
                    WorkingSlot slot = selectedSlots.get(i);
                    TrendProjectVO snap = aiResults.get(i).snapshot();
                    if (snap.repositoryId() != null) {
                        slot.project = slot.project.withRepositoryId(snap.repositoryId());
                    }
                    if (snap.insight() != null) {
                        slot.insight = snap.insight();
                        slot.insightStatus = INSIGHT_ANALYZED.equals(snap.insightStatus())
                                ? INSIGHT_ANALYZED : INSIGHT_REUSED;
                    }
                }
            }
        }

        // 第 3 层：整理完整不可变条目，未获解读的项目统一标为 BRIEF_ONLY 原榜简览。
        List<TrendPeriodBoardItemVO> finalItems = new ArrayList<>(slots.size());
        int reusedCount = 0;
        int freshCount = 0;
        int newFaceCount = 0;
        for (WorkingSlot slot : slots) {
            if (INSIGHT_REUSED.equals(slot.insightStatus)) {
                reusedCount++;
            } else if (INSIGHT_ANALYZED.equals(slot.insightStatus)) {
                freshCount++;
            } else {
                slot.insightStatus = INSIGHT_BRIEF_ONLY;
                slot.insight = null;
            }
            if (!slot.seenInDaily) {
                newFaceCount++;
            }
            TrendProjectVO p = slot.project;
            finalItems.add(new TrendPeriodBoardItemVO(
                    p.rankNum(),
                    p.repositoryId(),
                    p.fullName(),
                    p.repoUrl(),
                    p.description(),
                    p.primaryLanguage(),
                    p.totalStars(),
                    p.starsAdded(),
                    p.forksCount(),
                    slot.seenInDaily,
                    slot.latestDailyPeriod,
                    slot.insightStatus,
                    slot.insight));
        }

        Instant publishedAt = clock.instant();
        String payload = encodeItems(finalItems);
        TrendPeriodBoardRecord record = new TrendPeriodBoardRecord(
                boardType,
                periodKey,
                LocalDateTime.ofInstant(listing.capturedAt(), ZoneOffset.UTC),
                LocalDateTime.ofInstant(publishedAt, ZoneOffset.UTC),
                listing.sourceUrl(),
                finalItems.size(),
                reusedCount,
                freshCount,
                newFaceCount,
                payload);

        int inserted = persistIgnore(record);
        cacheEpoch.incrementAndGet();
        if (inserted == 0) {
            TrendPeriodBoardRecord winner = boardMapper.findSummaryByTypeAndPeriod(boardType, periodKey);
            return new TrendPeriodBoardSyncVO(
                    TrendPeriodBoardSyncVO.OUTCOME_ALREADY_EXISTS,
                    "当期 " + periodKey + " 榜单已由并发任务归档",
                    toSummary(winner != null ? winner : record));
        }

        TrendPeriodBoardSummaryVO summary = toSummary(record);
        if (moderationService != null) {
            LocalDate todayBeijing = LocalDate.now(clock.withZone(TrendPeriodBoardKeys.BEIJING));
            moderationService.flagFromPeriodBoard(finalItems, todayBeijing);
        }
        String exclusiveLabel = TrendPeriodBoardKeys.TYPE_WEEKLY.equals(boardType) ? "周榜独有" : "月榜独有";
        LOGGER.info("星潮周期榜发布完成：type={}，period={}，收录={}，复用解读={}，新补解读={}，{}={}",
                boardType, periodKey, finalItems.size(), reusedCount, freshCount, exclusiveLabel, newFaceCount);
        return new TrendPeriodBoardSyncVO(
                TrendPeriodBoardSyncVO.OUTCOME_PUBLISHED,
                String.format("已发布 %s（收录 %d 仓：复用解读 %d 篇、新补 %d 篇、%s %d 个）",
                        periodKey, finalItems.size(), reusedCount, freshCount, exclusiveLabel, newFaceCount),
                summary);
    }

    private int persistIgnore(TrendPeriodBoardRecord record) {
        try {
            Integer affected = transaction.execute(status -> boardMapper.insert(record));
            return affected == null ? 0 : affected;
        } catch (DuplicateKeyException concurrentDuplicate) {
            return 0;
        }
    }

    private TrendModerationService.BlockedSet currentBlocked() {
        return moderationService == null ? TrendModerationService.BlockedSet.EMPTY : moderationService.currentBlockedSet();
    }

    private void requireOwnerSession(String token) {
        transaction.executeWithoutResult(status -> ownerAuth.lockSession(token));
    }

    private boolean isSchedulePaused() {
        return jobStore != null && jobStore.isSchedulePaused();
    }

    private CatalogIndex loadCatalogIndexSafely(List<TrendProjectVO> items) {
        if (repoIndexMapper == null || items == null || items.isEmpty()) {
            return CatalogIndex.EMPTY;
        }
        try {
            List<String> repoKeys = new ArrayList<>();
            List<String> fullNames = new ArrayList<>();
            for (TrendProjectVO item : items) {
                if (item.repositoryId() != null && !item.repositoryId().isBlank()) {
                    repoKeys.add("id:" + item.repositoryId());
                }
                if (item.fullName() != null && !item.fullName().isBlank()) {
                    fullNames.add(item.fullName());
                    repoKeys.add("name:" + item.fullName().toLowerCase(Locale.ROOT));
                }
            }
            Map<String, TrendRepoCatalogRecord> byId = new LinkedHashMap<>();
            Map<String, TrendRepoCatalogRecord> byName = new LinkedHashMap<>();
            if (!repoKeys.isEmpty()) {
                List<TrendRepoCatalogRecord> byKeyRows = repoIndexMapper.findCatalogByRepoKeys(
                        repoKeys.stream().distinct().toList());
                indexCatalogRows(byKeyRows, byId, byName);
            }
            if (!fullNames.isEmpty()) {
                List<TrendRepoCatalogRecord> byNameRows = repoIndexMapper.findCatalogByFullNames(
                        fullNames.stream().distinct().toList());
                indexCatalogRows(byNameRows, byId, byName);
            }
            return new CatalogIndex(byId, byName);
        } catch (BadSqlGrammarException unmigrated) {
            LOGGER.debug("005 派生目录表尚未迁移，周期榜降级跳过站内日榜标记");
            return CatalogIndex.EMPTY;
        } catch (DataAccessException failure) {
            LOGGER.warn("读取 005 派生目录失败，周期榜降级跳过站内日榜标记：type={}", failure.getClass().getSimpleName());
            return CatalogIndex.EMPTY;
        }
    }

    private static void indexCatalogRows(List<TrendRepoCatalogRecord> rows,
                                         Map<String, TrendRepoCatalogRecord> byId,
                                         Map<String, TrendRepoCatalogRecord> byName) {
        if (rows == null) {
            return;
        }
        for (TrendRepoCatalogRecord row : rows) {
            if (row == null) {
                continue;
            }
            if (row.repositoryId() != null && !row.repositoryId().isBlank()) {
                byId.putIfAbsent(row.repositoryId(), row);
            }
            if (row.fullName() != null && !row.fullName().isBlank()) {
                byName.putIfAbsent(row.fullName().toLowerCase(Locale.ROOT), row);
            }
        }
    }

    private TrendInsightVO decodeCachedInsight(Long repoId, Map<Long, TrendAiRepository> cachedRepos) {
        if (repoId == null || cachedRepos == null) {
            return null;
        }
        TrendAiRepository row = cachedRepos.get(repoId);
        if (row == null || row.payload() == null || row.payload().isBlank()) {
            return null;
        }
        try {
            return insightCodec.cached(row.payload());
        } catch (BusinessException invalid) {
            LOGGER.warn("官方周期榜跳过损坏的站内解读缓存：repoId={}", repoId);
            return null;
        }
    }

    private String encodeItems(List<TrendPeriodBoardItemVO> items) {
        try {
            return json.writeValueAsString(items);
        } catch (IOException failure) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "官方周期榜序列化失败");
        }
    }

    private List<TrendPeriodBoardItemVO> decodeItems(String payload) {
        if (payload == null || payload.isBlank()) {
            return List.of();
        }
        try {
            List<TrendPeriodBoardItemVO> items = json.readValue(payload, ITEMS_TYPE);
            return items == null ? List.of() : List.copyOf(items);
        } catch (IOException failure) {
            LOGGER.warn("官方周期榜快照反序列化失败：type={}", failure.getClass().getSimpleName());
            throw new BusinessException(ErrorCode.SERVICE_UNAVAILABLE, "官方周期榜快照暂时不可读取");
        }
    }

    private static Long parsePositiveLong(String raw) {
        if (raw == null || !raw.matches("[1-9][0-9]{0,18}")) {
            return null;
        }
        try {
            return Long.parseLong(raw);
        } catch (NumberFormatException failure) {
            return null;
        }
    }

    private static Instant toInstant(LocalDateTime utcDateTime) {
        return utcDateTime == null ? null : utcDateTime.toInstant(ZoneOffset.UTC);
    }

    private static TrendPeriodBoardSummaryVO toSummary(TrendPeriodBoardRecord record) {
        if (record == null) {
            return null;
        }
        return new TrendPeriodBoardSummaryVO(
                record.boardType(),
                record.periodKey(),
                toInstant(record.capturedAt()),
                toInstant(record.publishedAt()),
                record.itemCount(),
                record.reusedInsightCount(),
                record.freshInsightCount(),
                record.newFaceCount());
    }

    private static final class WorkingSlot {
        TrendProjectVO project;
        final Long parsedRepoId;
        final boolean seenInDaily;
        final LocalDate latestDailyPeriod;
        String insightStatus = INSIGHT_BRIEF_ONLY;
        TrendInsightVO insight;

        WorkingSlot(TrendProjectVO project, Long parsedRepoId, boolean seenInDaily, LocalDate latestDailyPeriod) {
            this.project = project;
            this.parsedRepoId = parsedRepoId;
            this.seenInDaily = seenInDaily;
            this.latestDailyPeriod = latestDailyPeriod;
        }
    }

    private record CatalogIndex(Map<String, TrendRepoCatalogRecord> byId,
                                Map<String, TrendRepoCatalogRecord> byName) {
        static final CatalogIndex EMPTY = new CatalogIndex(Map.of(), Map.of());

        TrendRepoCatalogRecord match(TrendProjectVO item) {
            if (item == null) {
                return null;
            }
            if (item.repositoryId() != null) {
                TrendRepoCatalogRecord hit = byId.get(item.repositoryId());
                if (hit != null) {
                    return hit;
                }
            }
            if (item.fullName() != null) {
                return byName.get(item.fullName().toLowerCase(Locale.ROOT));
            }
            return null;
        }
    }
}
