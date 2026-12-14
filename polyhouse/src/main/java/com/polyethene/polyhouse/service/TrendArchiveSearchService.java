package com.polyethene.polyhouse.service;

import com.polyethene.polyhouse.common.constant.ErrorCode;
import com.polyethene.polyhouse.common.exception.BusinessException;
import com.polyethene.polyhouse.config.TrendProperties;
import com.polyethene.polyhouse.mapper.TrendRepoIndexMapper;
import com.polyethene.polyhouse.model.dto.TrendArchiveSearchDTO;
import com.polyethene.polyhouse.model.entity.TrendCatalogFacetCount;
import com.polyethene.polyhouse.model.entity.TrendRepoCatalogRecord;
import com.polyethene.polyhouse.model.vo.TrendArchiveSearchVO;
import com.polyethene.polyhouse.service.trend.TrendMemoryCache;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;

/**
 * 全站「开源资料库」检索与专题筛选服务（基于 005 派生目录表）。
 * 分面清单（全站语言/赛道计数）与无关键词高频检索均走绑定 cacheEpoch() 的进程内有界热缓存；
 * 旧库未迁 005 时优雅返回 INDEX_UNAVAILABLE，绝不抛 500。
 */
@Service
public class TrendArchiveSearchService {
    private static final Logger LOGGER = LoggerFactory.getLogger(TrendArchiveSearchService.class);
    private static final String FACETS_KEY = "FACETS";
    private static final int SEARCH_CACHE_LIMIT = 48;
    private static final Duration FACETS_TTL = Duration.ofMinutes(5);
    private static final Duration SEARCH_TTL = Duration.ofSeconds(60);

    private final TrendRepoIndexMapper indexMapper;
    private final TrendReportService reports;
    private final TrendProperties settings;
    private final TrendModerationService moderationService;
    private final TrendMemoryCache<String, FacetSnapshot> facetsCache;
    private final TrendMemoryCache<String, TrendArchiveSearchVO> searchCache;

    /** 兼容无显式时钟注入的测试构造。 */
    public TrendArchiveSearchService(TrendRepoIndexMapper indexMapper,
                                     TrendReportService reports,
                                     TrendProperties settings) {
        this(indexMapper, reports, settings, Clock.systemUTC(), null);
    }

    /** 兼容既有 4 参测试构造（不依赖内容治理过滤）。 */
    public TrendArchiveSearchService(TrendRepoIndexMapper indexMapper,
                                     TrendReportService reports,
                                     TrendProperties settings,
                                     Clock clock) {
        this(indexMapper, reports, settings, clock, null);
    }

    /** 注入统一时钟与可选内容治理服务，驱动进程内有界缓存过期与发布/治理变更主动失效。 */
    @Autowired
    public TrendArchiveSearchService(TrendRepoIndexMapper indexMapper,
                                     TrendReportService reports,
                                     TrendProperties settings,
                                     Clock clock,
                                     @Autowired(required = false) TrendModerationService moderationService) {
        this.indexMapper = indexMapper;
        this.reports = reports;
        this.settings = settings;
        this.moderationService = moderationService;
        Clock effectiveClock = clock == null ? Clock.systemUTC() : clock;
        this.facetsCache = new TrendMemoryCache<>(2, effectiveClock);
        this.searchCache = new TrendMemoryCache<>(SEARCH_CACHE_LIMIT, effectiveClock);
    }

    /**
     * 执行全站去重开源项目分页检索与筛选。
     * 仅无自由关键词的高频专题浏览写入 searchCache，避免遍历随机关键词把热缓存驱逐失效。
     */
    public TrendArchiveSearchVO search(TrendArchiveSearchDTO request) {
        if (!settings.enabled()) {
            throw new BusinessException(ErrorCode.SERVICE_UNAVAILABLE, "技术雷达暂未开放");
        }
        long epoch = reports.cacheEpoch();
        boolean cacheableQuery = request.q() == null;
        String searchKey = cacheableQuery ? buildSearchKey(request) : null;
        if (searchKey != null) {
            TrendArchiveSearchVO cached = searchCache.get(searchKey, epoch);
            if (cached != null) {
                return cached;
            }
        }

        try {
            TrendModerationService.BlockedSet blocked = currentBlocked();
            FacetSnapshot facets = loadFacets(epoch, blocked);
            String qPattern = escapeLikePattern(request.q());
            boolean risingOnly = Boolean.TRUE.equals(request.risingOnly());
            long matched = blocked.isEmpty()
                    ? indexMapper.countCatalogSearch(qPattern, request.cat(), request.lang(), risingOnly)
                    : indexMapper.countCatalogSearchExcluding(
                            qPattern, request.cat(), request.lang(), risingOnly,
                            blocked.blockedRepoKeysList(), blocked.blockedFullNamesLowerList());
            int offset = (request.page() - 1) * request.size();
            List<TrendArchiveSearchVO.Item> items;
            if (matched == 0L || offset >= matched) {
                items = List.of();
            } else {
                List<TrendRepoCatalogRecord> rows = blocked.isEmpty()
                        ? indexMapper.searchCatalog(
                                qPattern, request.cat(), request.lang(), risingOnly, request.sort(), request.size(), offset)
                        : indexMapper.searchCatalogExcluding(
                                qPattern, request.cat(), request.lang(), risingOnly, request.sort(), request.size(), offset,
                                blocked.blockedRepoKeysList(), blocked.blockedFullNamesLowerList());
                items = rows == null ? List.of() : rows.stream().map(TrendArchiveSearchService::toItem).toList();
            }
            boolean hasMore = offset + items.size() < matched;
            var view = new TrendArchiveSearchVO(
                    TrendArchiveSearchVO.STATUS_READY,
                    facets.catalogTotal(),
                    matched,
                    facets.latestDate(),
                    request.page(),
                    request.size(),
                    hasMore,
                    facets.languages(),
                    facets.categories(),
                    items
            );
            if (searchKey != null && epoch == reports.cacheEpoch()) {
                searchCache.put(searchKey, view, SEARCH_TTL, epoch);
            }
            return view;
        } catch (BadSqlGrammarException unmigrated) {
            LOGGER.debug("005 派生目录表尚未迁移，全站开源资料库优雅降级");
            return TrendArchiveSearchVO.indexUnavailable(request.page(), request.size());
        } catch (DataAccessException failure) {
            throw new BusinessException(ErrorCode.SERVICE_UNAVAILABLE, "开源资料库检索暂时不可用，请稍后重试");
        }
    }

    /**
     * 转义 SQL LIKE 通配符（\、% 与 _）并包裹两端模糊匹配符，防止用户输入 % 或 _ 触发全表误匹配。
     * @param keyword 已 trim 的搜索关键词，为空返回 null
     * @return 可直接传入 LIKE #{qPattern} ESCAPE '\\' 的安全模式串
     */
    public static String escapeLikePattern(String keyword) {
        if (keyword == null || keyword.isBlank()) {
            return null;
        }
        String escaped = keyword
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
        return "%" + escaped + "%";
    }

    private TrendModerationService.BlockedSet currentBlocked() {
        return moderationService == null ? TrendModerationService.BlockedSet.EMPTY : moderationService.currentBlockedSet();
    }

    private FacetSnapshot loadFacets(long epoch, TrendModerationService.BlockedSet blocked) {
        FacetSnapshot cached = facetsCache.get(FACETS_KEY, epoch);
        if (cached != null) {
            return cached;
        }
        long total = blocked.isEmpty()
                ? indexMapper.countCatalogTotal()
                : indexMapper.countCatalogTotalExcluding(blocked.blockedRepoKeysList(), blocked.blockedFullNamesLowerList());
        LocalDate latestDate = blocked.isEmpty()
                ? indexMapper.findCatalogLatestDate()
                : indexMapper.findCatalogLatestDateExcluding(blocked.blockedRepoKeysList(), blocked.blockedFullNamesLowerList());
        List<TrendCatalogFacetCount> rawLangs = blocked.isEmpty()
                ? indexMapper.findCatalogLanguageCounts()
                : indexMapper.findCatalogLanguageCountsExcluding(blocked.blockedRepoKeysList(), blocked.blockedFullNamesLowerList());
        List<TrendCatalogFacetCount> rawCats = blocked.isEmpty()
                ? indexMapper.findCatalogCategoryCounts()
                : indexMapper.findCatalogCategoryCountsExcluding(blocked.blockedRepoKeysList(), blocked.blockedFullNamesLowerList());
        List<TrendArchiveSearchVO.LanguageOption> languages = rawLangs == null ? List.of()
                : rawLangs.stream().map(f -> new TrendArchiveSearchVO.LanguageOption(f.name(), f.count())).toList();
        List<TrendArchiveSearchVO.CategoryOption> categories = rawCats == null ? List.of()
                : rawCats.stream().map(f -> new TrendArchiveSearchVO.CategoryOption(f.name(), f.count())).toList();
        FacetSnapshot snapshot = new FacetSnapshot(total, latestDate, languages, categories);
        if (epoch == reports.cacheEpoch()) {
            facetsCache.put(FACETS_KEY, snapshot, FACETS_TTL, epoch);
        }
        return snapshot;
    }

    private static String buildSearchKey(TrendArchiveSearchDTO req) {
        return (req.cat() == null ? "" : req.cat()) + "|"
                + (req.lang() == null ? "" : req.lang().toLowerCase(Locale.ROOT)) + "|"
                + (Boolean.TRUE.equals(req.risingOnly()) ? "1" : "0") + "|"
                + req.sort() + "|" + req.page() + "|" + req.size();
    }

    private static TrendArchiveSearchVO.Item toItem(TrendRepoCatalogRecord c) {
        return new TrendArchiveSearchVO.Item(
                c.fullName(),
                c.repositoryId(),
                c.repoUrl(),
                c.firstPeriodDate(),
                c.latestPeriodDate(),
                c.effectiveDays(),
                c.bestRank(),
                c.latestRank(),
                c.peakStarsAdded(),
                c.latestTotalStars(),
                c.primaryLanguage(),
                c.latestCategory(),
                c.hasInsight(),
                c.isRisingStar(),
                c.latestDefinition(),
                c.description()
        );
    }

    private record FacetSnapshot(long catalogTotal,
                                 LocalDate latestDate,
                                 List<TrendArchiveSearchVO.LanguageOption> languages,
                                 List<TrendArchiveSearchVO.CategoryOption> categories) { }
}
