package com.polyethene.polyhouse.service;

import com.polyethene.polyhouse.common.constant.ErrorCode;
import com.polyethene.polyhouse.common.exception.BusinessException;
import com.polyethene.polyhouse.mapper.TrendRepoIndexMapper;
import com.polyethene.polyhouse.model.dto.TrendAnnualQueryDTO;
import com.polyethene.polyhouse.model.entity.TrendRepoAppearanceRecord;
import com.polyethene.polyhouse.model.entity.TrendRepoCatalogRecord;
import com.polyethene.polyhouse.model.vo.TrendAnnualVO;
import com.polyethene.polyhouse.service.trend.TrendAnnualAggregator;
import com.polyethene.polyhouse.service.trend.TrendMemoryCache;
import com.polyethene.polyhouse.service.trend.TrendPeriodBoardKeys;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 星潮自有「年度风向（年榜）」只读查询服务：
 * 直接基于 005 派生双表聚合全年有效更新日，严格零 AI 费用、免反序列化大 JSON；
 * 旧库未迁移 005 时返回 INDEX_UNAVAILABLE 优雅降级零 500 报错。
 */
@Service
public class TrendAnnualService {
    private static final Logger LOGGER = LoggerFactory.getLogger(TrendAnnualService.class);
    private static final int HOT_CACHE_MAX_ENTRIES = 16;
    private static final Duration CACHE_TTL = Duration.ofMinutes(5);

    private final TrendRepoIndexMapper repoIndexMapper;
    private final TrendModerationService moderationService;
    private final Clock clock;
    private final TrendMemoryCache<Integer, TrendAnnualVO> hotCache;
    private final AtomicLong cacheEpoch = new AtomicLong(1);

    /** 兼容既有 2 参构造（不注入内容治理服务）。 */
    public TrendAnnualService(TrendRepoIndexMapper repoIndexMapper, Clock clock) {
        this(repoIndexMapper, clock, null);
    }

    /** 默认使用服务端统一时钟，兼容未迁移 005/007 环境。 */
    @Autowired
    public TrendAnnualService(@Autowired(required = false) TrendRepoIndexMapper repoIndexMapper,
                              Clock clock,
                              @Autowired(required = false) TrendModerationService moderationService) {
        this.repoIndexMapper = repoIndexMapper;
        this.moderationService = moderationService;
        this.clock = clock == null ? Clock.systemUTC() : clock;
        this.hotCache = new TrendMemoryCache<>(HOT_CACHE_MAX_ENTRIES, this.clock);
    }

    /** 主动失效年度风向进程内热缓存（发布日报同步 005 后或测试清理时调用）。 */
    public void evictHotCache() {
        cacheEpoch.incrementAndGet();
        hotCache.clear();
    }

    /**
     * 公开只读查询指定自然年的自有年度风向统计；不传年份时默认选中站内最新有数据的年份。
     */
    public TrendAnnualVO query(TrendAnnualQueryDTO request) {
        LocalDate todayBeijing = LocalDate.now(clock.withZone(TrendPeriodBoardKeys.BEIJING));
        int currentYear = todayBeijing.getYear();
        Integer requestedYear = request == null ? null : request.year();
        if (requestedYear != null && (requestedYear < 2020 || requestedYear > currentYear)) {
            throw new BusinessException(ErrorCode.INVALID_PARAMETER, "查询年份超出允许范围");
        }
        if (repoIndexMapper == null) {
            return TrendAnnualVO.indexUnavailable(requestedYear == null ? currentYear : requestedYear);
        }

        try {
            List<Integer> rawYears = repoIndexMapper.findAvailableYears();
            List<Integer> availableYears = rawYears == null ? List.of() : List.copyOf(rawYears);
            int targetYear = requestedYear != null
                    ? requestedYear
                    : (availableYears.isEmpty() ? currentYear : availableYears.getFirst());

            long epoch = cacheEpoch.get();
            TrendAnnualVO cached = hotCache.get(targetYear, epoch);
            if (cached != null) {
                return cached;
            }

            if (availableYears.isEmpty() || !availableYears.contains(targetYear)) {
                boolean inProgress = targetYear >= currentYear;
                return TrendAnnualVO.empty(targetYear, inProgress, availableYears);
            }

            LocalDate start = LocalDate.of(targetYear, 1, 1);
            LocalDate end = LocalDate.of(targetYear, 12, 31);
            List<TrendRepoAppearanceRecord> appearances = repoIndexMapper.findAppearancesInDateRange(start, end);
            if (appearances != null && moderationService != null) {
                TrendModerationService.BlockedSet blocked = moderationService.currentBlockedSet();
                if (!blocked.isEmpty()) {
                    appearances = appearances.stream()
                            .filter(row -> !blocked.matchesRepoKey(row.repoKey(), row.fullName()))
                            .toList();
                }
            }
            if (appearances == null || appearances.isEmpty()) {
                return TrendAnnualVO.empty(targetYear, targetYear >= currentYear, availableYears);
            }

            // 第一遍轻算确定 Top 10 常青 + Top 5 黑马，仅批量回查入选项目的目录元数据，省数据库传输与内存。
            List<String> allKeys = appearances.stream()
                    .map(TrendRepoAppearanceRecord::repoKey)
                    .distinct()
                    .toList();
            Map<String, TrendRepoCatalogRecord> catalogMap = loadCatalogMap(allKeys);
            TrendAnnualVO view = TrendAnnualAggregator.aggregate(
                    targetYear, todayBeijing, availableYears, appearances, catalogMap);
            if (TrendAnnualVO.STATUS_READY.equals(view.status())) {
                hotCache.put(targetYear, view, CACHE_TTL, epoch);
            }
            return view;
        } catch (BadSqlGrammarException unmigrated) {
            LOGGER.debug("005 派生表尚未迁移，年度风向降级返回 INDEX_UNAVAILABLE");
            return TrendAnnualVO.indexUnavailable(requestedYear == null ? currentYear : requestedYear);
        }
    }

    private Map<String, TrendRepoCatalogRecord> loadCatalogMap(List<String> repoKeys) {
        if (repoKeys == null || repoKeys.isEmpty()) {
            return Map.of();
        }
        // 分批 200 条查询，避免大型自然年 IN 子句过长。
        Map<String, TrendRepoCatalogRecord> result = new LinkedHashMap<>();
        int batchSize = 200;
        for (int offset = 0; offset < repoKeys.size(); offset += batchSize) {
            List<String> batch = repoKeys.subList(offset, Math.min(offset + batchSize, repoKeys.size()));
            List<TrendRepoCatalogRecord> rows = repoIndexMapper.findCatalogByRepoKeys(batch);
            if (rows != null) {
                for (TrendRepoCatalogRecord row : rows) {
                    if (row != null && row.repoKey() != null) {
                        result.put(row.repoKey(), row);
                    }
                }
            }
        }
        return result;
    }
}
