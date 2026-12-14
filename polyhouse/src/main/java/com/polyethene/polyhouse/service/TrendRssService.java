package com.polyethene.polyhouse.service;

import com.polyethene.polyhouse.common.constant.ErrorCode;
import com.polyethene.polyhouse.common.exception.BusinessException;
import com.polyethene.polyhouse.config.TrendProperties;
import com.polyethene.polyhouse.config.TrendRssProperties;
import com.polyethene.polyhouse.mapper.TrendMapper;
import com.polyethene.polyhouse.model.dto.TrendRssQueryDTO;
import com.polyethene.polyhouse.model.entity.TrendReportRecord;
import com.polyethene.polyhouse.model.vo.TrendReportVO;
import com.polyethene.polyhouse.service.trend.TrendMemoryCache;
import com.polyethene.polyhouse.service.trend.TrendRssXmlRenderer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * 星潮跳冻榜 RSS 2.0 订阅源服务：自动跳过 UNCHANGED 冻榜日输出最近 3 个独立有效更新日，
 * 绑定 TrendReportService.cacheEpoch() 提供 5 分钟进程内热缓存，发布新日报后自动即时失效。
 */
@Service
public class TrendRssService {
    private static final Logger LOGGER = LoggerFactory.getLogger(TrendRssService.class);
    /** 为覆盖连续多日冻榜并收齐最近 3 个独立有效更新日，向前最多回看 21 个自然日。 */
    private static final int LOOKBACK_NATURAL_DAYS = 21;
    private static final int RSS_CACHE_LIMIT = 32;
    private static final Duration RSS_CACHE_TTL = Duration.ofMinutes(5);

    private final TrendMapper mapper;
    private final TrendReportService reports;
    private final TrendProperties settings;
    private final TrendRssProperties rssSettings;
    private final TrendModerationService moderationService;
    private final Clock clock;
    private final TrendMemoryCache<String, String> hotCache;

    /** 兼容既有 5 参测试构造（不依赖内容治理服务）。 */
    public TrendRssService(TrendMapper mapper, TrendReportService reports, TrendProperties settings,
                           TrendRssProperties rssSettings, Clock clock) {
        this(mapper, reports, settings, rssSettings, clock, null);
    }

    /** 生产与测试统一构造入口，时钟用于可预测缓存过期与空通道时间戳。 */
    @Autowired
    public TrendRssService(TrendMapper mapper, TrendReportService reports, TrendProperties settings,
                           TrendRssProperties rssSettings, Clock clock,
                           @Autowired(required = false) TrendModerationService moderationService) {
        this.mapper = mapper;
        this.reports = reports;
        this.settings = settings;
        this.rssSettings = rssSettings == null
                ? new TrendRssProperties(TrendRssProperties.DEFAULT_PUBLIC_BASE_URL)
                : rssSettings;
        this.moderationService = moderationService;
        this.clock = clock == null ? Clock.systemUTC() : clock;
        this.hotCache = new TrendMemoryCache<>(RSS_CACHE_LIMIT, this.clock);
    }

    /**
     * 渲染跳冻榜 RSS 2.0 XML；优先命中 5 分钟热点缓存，全站无日报时返回合法空通道。
     * @param query 已通过白名单校验的可选分类/语言筛选条件
     * @return 标准 UTF-8 RSS 2.0 XML 文本
     */
    public String renderFeed(TrendRssQueryDTO query) {
        if (!settings.enabled()) {
            throw new BusinessException(ErrorCode.SERVICE_UNAVAILABLE);
        }
        String cat = query == null ? null : query.cat();
        String lang = query == null ? null : query.lang();
        String cacheKey = (cat == null ? "" : cat) + "|" + (lang == null ? "" : lang.toLowerCase(Locale.ROOT));
        long epoch = reports.cacheEpoch();
        String cached = hotCache.get(cacheKey, epoch);
        if (cached != null) {
            return cached;
        }

        List<TrendReportVO> effectiveReports = loadRecentEffectiveReports();
        String xml = TrendRssXmlRenderer.render(
                effectiveReports,
                rssSettings.publicBaseUrl(),
                cat,
                lang,
                Instant.now(clock));
        if (epoch == reports.cacheEpoch()) {
            hotCache.put(cacheKey, xml, RSS_CACHE_TTL, epoch);
        }
        return xml;
    }

    private List<TrendReportVO> loadRecentEffectiveReports() {
        List<TrendReportRecord> records;
        try {
            var latestHeader = mapper.latestHeader();
            if (latestHeader == null || latestHeader.periodDate() == null) {
                return List.of();
            }
            LocalDate latestDate = latestHeader.periodDate();
            LocalDate startDate = latestDate.minusDays(LOOKBACK_NATURAL_DAYS - 1);
            records = mapper.publishedRange(startDate, latestDate);
        } catch (DataAccessException failure) {
            throw new BusinessException(ErrorCode.SERVICE_UNAVAILABLE);
        }
        if (records == null || records.isEmpty()) {
            return List.of();
        }
        List<TrendReportVO> decodedAsc = new ArrayList<>(records.size());
        TrendModerationService.BlockedSet blocked = moderationService == null
                ? TrendModerationService.BlockedSet.EMPTY
                : moderationService.currentBlockedSet();
        for (TrendReportRecord record : records) {
            try {
                decodedAsc.add(blocked.filterDailyReport(reports.decode(record)));
            } catch (BusinessException damaged) {
                LOGGER.warn("星潮 RSS 跳过损坏的历史快照：periodDate={}", record.periodDate());
            }
        }
        decodedAsc.sort(Comparator.comparing(TrendReportVO::periodKey));
        return TrendRssXmlRenderer.selectEffectiveReports(decodedAsc);
    }
}
