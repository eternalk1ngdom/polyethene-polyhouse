package com.polyethene.polyhouse.service;

import com.polyethene.polyhouse.common.constant.ErrorCode;
import com.polyethene.polyhouse.common.exception.BusinessException;
import com.polyethene.polyhouse.config.TrendProperties;
import com.polyethene.polyhouse.mapper.TrendRepoIndexMapper;
import com.polyethene.polyhouse.model.dto.TrendRepoHistoryQueryDTO;
import com.polyethene.polyhouse.model.entity.TrendRepoAppearanceRecord;
import com.polyethene.polyhouse.model.entity.TrendRepoCatalogRecord;
import com.polyethene.polyhouse.model.vo.TrendRepoHistoryVO;
import com.polyethene.polyhouse.service.trend.TrendMemoryCache;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Locale;

/**
 * 单项目站内历史轨迹只读查询服务。
 * 绑定 TrendReportService.cacheEpoch() 实现发布期自动失效，并维护进程内有界热缓存；
 * 目标库未迁移 005 时返回 INDEX_UNAVAILABLE 优雅降级，绝不向外抛 500。
 */
@Service
public class TrendRepoHistoryService {
    private static final Logger LOGGER = LoggerFactory.getLogger(TrendRepoHistoryService.class);
    /** 单次轨迹返回硬上限（保留最近 60 期，防止极长生命周期项目响应体膨胀）。 */
    public static final int MAX_HISTORY_POINTS = 60;
    private static final int CACHE_LIMIT = 64;
    private static final Duration CACHE_TTL = Duration.ofMinutes(5);

    private final TrendRepoIndexMapper indexMapper;
    private final TrendReportService reports;
    private final TrendProperties settings;
    private final TrendModerationService moderationService;
    private final TrendMemoryCache<String, TrendRepoHistoryVO> hotCache;

    /** 兼容无显式时钟注入的测试构造。 */
    public TrendRepoHistoryService(TrendRepoIndexMapper indexMapper,
                                   TrendReportService reports,
                                   TrendProperties settings) {
        this(indexMapper, reports, settings, Clock.systemUTC(), null);
    }

    /** 兼容既有 4 参测试构造（不依赖内容治理服务）。 */
    public TrendRepoHistoryService(TrendRepoIndexMapper indexMapper,
                                   TrendReportService reports,
                                   TrendProperties settings,
                                   Clock clock) {
        this(indexMapper, reports, settings, clock, null);
    }

    /** 注入统一时钟与可选内容治理服务，确保已屏蔽仓库不暴露历史轨迹。 */
    @Autowired
    public TrendRepoHistoryService(TrendRepoIndexMapper indexMapper,
                                   TrendReportService reports,
                                   TrendProperties settings,
                                   Clock clock,
                                   @Autowired(required = false) TrendModerationService moderationService) {
        this.indexMapper = indexMapper;
        this.reports = reports;
        this.settings = settings;
        this.moderationService = moderationService;
        this.hotCache = new TrendMemoryCache<>(CACHE_LIMIT, clock == null ? Clock.systemUTC() : clock);
    }

    /**
     * 查询指定开源项目的站内上榜历史轨迹。
     * 优先按稳定 repositoryId 定位，其次按最新 fullName 与历史曾用名反查，兼容改名仓库老期详情直达。
     */
    public TrendRepoHistoryVO query(TrendRepoHistoryQueryDTO request) {
        if (!settings.enabled()) {
            throw new BusinessException(ErrorCode.SERVICE_UNAVAILABLE, "技术雷达暂未开放");
        }
        String normalizedName = request.fullName();
        String repoId = request.repositoryId();
        if (moderationService != null && moderationService.isBlocked(repoId, normalizedName)) {
            return TrendRepoHistoryVO.notFound(normalizedName);
        }
        String cacheKey = (repoId != null ? "id:" + repoId : "name:" + normalizedName.toLowerCase(Locale.ROOT));
        long epoch = reports.cacheEpoch();
        TrendRepoHistoryVO cached = hotCache.get(cacheKey, epoch);
        if (cached != null) {
            return cached;
        }
        try {
            TrendRepoHistoryVO result = loadFromIndex(normalizedName, repoId);
            // 仅缓存已就绪命中结果，避免旧库刚迁移完 005 或刚补齐回填时被旧空态缓存拖住。
            if (TrendRepoHistoryVO.STATUS_READY.equals(result.status()) && epoch == reports.cacheEpoch()) {
                hotCache.put(cacheKey, result, CACHE_TTL, epoch);
            }
            return result;
        } catch (BadSqlGrammarException unmigrated) {
            LOGGER.debug("005 派生双表尚未迁移，单项目历史轨迹优雅降级：fullName={}", normalizedName);
            return TrendRepoHistoryVO.indexUnavailable(normalizedName);
        } catch (DataAccessException failure) {
            throw new BusinessException(ErrorCode.SERVICE_UNAVAILABLE, "历史轨迹服务暂时不可用，请稍后重试");
        }
    }

    private TrendRepoHistoryVO loadFromIndex(String fullName, String repoId) {
        TrendRepoCatalogRecord catalog = resolveCatalog(fullName, repoId);
        if (catalog == null) {
            return TrendRepoHistoryVO.notFound(fullName);
        }
        if (moderationService != null
                && moderationService.currentBlockedSet().matchesRepoKey(catalog.repoKey(), catalog.fullName())) {
            return TrendRepoHistoryVO.notFound(fullName);
        }
        List<TrendRepoAppearanceRecord> allAppearances = indexMapper.findAppearancesByRepoKey(catalog.repoKey());
        if (allAppearances == null || allAppearances.isEmpty()) {
            return TrendRepoHistoryVO.notFound(fullName);
        }
        List<TrendRepoAppearanceRecord> bounded = allAppearances.size() > MAX_HISTORY_POINTS
                ? allAppearances.subList(allAppearances.size() - MAX_HISTORY_POINTS, allAppearances.size())
                : allAppearances;
        List<TrendRepoHistoryVO.AppearancePoint> points = bounded.stream()
                .map(a -> new TrendRepoHistoryVO.AppearancePoint(
                        a.periodDate(),
                        a.fullName(),
                        a.rankNum(),
                        a.starsAdded(),
                        a.totalStars(),
                        a.boardStatus(),
                        a.duplicateOfDate(),
                        a.isRisingStar()))
                .toList();
        return new TrendRepoHistoryVO(
                TrendRepoHistoryVO.STATUS_READY,
                catalog.fullName(),
                catalog.effectiveDays(),
                catalog.firstPeriodDate(),
                catalog.latestPeriodDate(),
                catalog.bestRank(),
                catalog.peakStarsAdded(),
                catalog.latestTotalStars(),
                catalog.isRisingStar(),
                points
        );
    }

    private TrendRepoCatalogRecord resolveCatalog(String fullName, String repoId) {
        if (repoId != null) {
            TrendRepoCatalogRecord byId = indexMapper.findCatalog("id:" + repoId);
            if (byId != null) return byId;
        }
        TrendRepoCatalogRecord byNameKey = indexMapper.findCatalog("name:" + fullName.toLowerCase(Locale.ROOT));
        if (byNameKey != null) return byNameKey;
        TrendRepoCatalogRecord byFullName = indexMapper.findLatestCatalogByFullName(fullName);
        if (byFullName != null) return byFullName;
        // 兜底：仓库改名后读者打开旧期链接，通过流水表曾用名反查合并后的最新目录记录。
        String historicalKey = indexMapper.findLatestRepoKeyByAppearanceFullName(fullName);
        return historicalKey == null ? null : indexMapper.findCatalog(historicalKey);
    }
}
