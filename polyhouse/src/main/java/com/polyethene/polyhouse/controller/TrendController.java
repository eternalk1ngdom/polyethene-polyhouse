package com.polyethene.polyhouse.controller;

import com.polyethene.polyhouse.common.annotation.SkipBearerAuth;
import com.polyethene.polyhouse.common.result.Result;
import com.polyethene.polyhouse.model.dto.TrendAnnualQueryDTO;
import com.polyethene.polyhouse.model.dto.TrendArchiveSearchDTO;
import com.polyethene.polyhouse.model.dto.TrendBriefingQueryDTO;
import com.polyethene.polyhouse.model.dto.TrendPeriodBoardQueryDTO;
import com.polyethene.polyhouse.model.dto.TrendPeriodsQueryDTO;
import com.polyethene.polyhouse.model.dto.TrendRepoHistoryQueryDTO;
import com.polyethene.polyhouse.model.dto.TrendReportQueryDTO;
import com.polyethene.polyhouse.model.dto.TrendRssQueryDTO;
import com.polyethene.polyhouse.model.dto.TrendWindowQueryDTO;
import com.polyethene.polyhouse.model.vo.TrendAnnualVO;
import com.polyethene.polyhouse.model.vo.TrendArchiveSearchVO;
import com.polyethene.polyhouse.model.vo.TrendBriefingVO;
import com.polyethene.polyhouse.model.vo.TrendPeriodBoardVO;
import com.polyethene.polyhouse.model.vo.TrendPeriodsVO;
import com.polyethene.polyhouse.model.vo.TrendRepoHistoryVO;
import com.polyethene.polyhouse.model.vo.TrendReportVO;
import com.polyethene.polyhouse.model.vo.TrendWindowStatsVO;
import com.polyethene.polyhouse.service.TrendAnnualService;
import com.polyethene.polyhouse.service.TrendArchiveSearchService;
import com.polyethene.polyhouse.service.TrendBriefingService;
import com.polyethene.polyhouse.service.TrendPeriodBoardService;
import com.polyethene.polyhouse.service.TrendRepoHistoryService;
import com.polyethene.polyhouse.service.TrendReportService;
import com.polyethene.polyhouse.service.TrendRssService;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.concurrent.TimeUnit;

/**
 * 匿名只读入口逐方法显式声明，未来管理接口不会因类级跳过鉴权被意外公开。
 * 公开只读成功响应在服务查询成功后覆盖为合理的公共 Cache-Control；任何异常、404/400/429 及私密/管理接口仍由拦截器严守 no-store。
 */
@RestController
@RequestMapping("/api/trend")
public class TrendController {
    private static final String PUBLIC_SHORT = CacheControl.maxAge(60, TimeUnit.SECONDS).cachePublic().getHeaderValue();
    private static final String PUBLIC_HISTORY = CacheControl.maxAge(300, TimeUnit.SECONDS).cachePublic().getHeaderValue();
    private static final MediaType RSS_MEDIA_TYPE = MediaType.parseMediaType("application/rss+xml;charset=UTF-8");

    private final TrendReportService reports;
    private final TrendBriefingService briefings;
    private final TrendRepoHistoryService repoHistories;
    private final TrendArchiveSearchService archiveSearch;
    private final TrendRssService rss;
    private final TrendPeriodBoardService periodBoards;
    private final TrendAnnualService annualService;

    /** 兼容既有控制器测试的 2 参构造。 */
    public TrendController(TrendReportService reports, TrendBriefingService briefings) {
        this(reports, briefings, null, null, null, null, null);
    }

    /** 兼容既有控制器测试的 4 参构造。 */
    public TrendController(TrendReportService reports, TrendBriefingService briefings,
                           TrendRepoHistoryService repoHistories,
                           TrendArchiveSearchService archiveSearch) {
        this(reports, briefings, repoHistories, archiveSearch, null, null, null);
    }

    /** 兼容既有控制器测试的 5 参构造。 */
    public TrendController(TrendReportService reports, TrendBriefingService briefings,
                           TrendRepoHistoryService repoHistories,
                           TrendArchiveSearchService archiveSearch,
                           TrendRssService rss) {
        this(reports, briefings, repoHistories, archiveSearch, rss, null, null);
    }

    /** 兼容 6 参构造。 */
    public TrendController(TrendReportService reports, TrendBriefingService briefings,
                           TrendRepoHistoryService repoHistories,
                           TrendArchiveSearchService archiveSearch,
                           TrendRssService rss,
                           TrendPeriodBoardService periodBoards) {
        this(reports, briefings, repoHistories, archiveSearch, rss, periodBoards, null);
    }

    /** 只访问查询服务，不注入采集和发布组件，确保阅读没有外部调用副作用。 */
    @Autowired
    public TrendController(TrendReportService reports, TrendBriefingService briefings,
                           @Autowired(required = false) TrendRepoHistoryService repoHistories,
                           @Autowired(required = false) TrendArchiveSearchService archiveSearch,
                           @Autowired(required = false) TrendRssService rss,
                           @Autowired(required = false) TrendPeriodBoardService periodBoards,
                           @Autowired(required = false) TrendAnnualService annualService) {
        this.reports = reports;
        this.briefings = briefings;
        this.repoHistories = repoHistories;
        this.archiveSearch = archiveSearch;
        this.rss = rss;
        this.periodBoards = periodBoards;
        this.annualService = annualService;
    }

    /** 只返回已发布日期，无报告时是空列表；日历日期及分页边界必须校验。 */
    @SkipBearerAuth
    @GetMapping("/periods")
    public Result<TrendPeriodsVO> periods(@Valid @ModelAttribute TrendPeriodsQueryDTO request,
                                          HttpServletResponse response) {
        TrendPeriodsVO data = reports.periods(request);
        response.setHeader(HttpHeaders.CACHE_CONTROL, PUBLIC_SHORT);
        return Result.success(data);
    }

    /** 未传期号读取最新日报（短缓存 60s），指定历史日期使用 300s 公共缓存；无已发布版本返回 404（no-store）。 */
    @SkipBearerAuth
    @GetMapping("/report")
    public Result<TrendReportVO> report(@Valid @ModelAttribute TrendReportQueryDTO request,
                                        HttpServletResponse response) {
        TrendReportVO data = reports.report(request);
        response.setHeader(HttpHeaders.CACHE_CONTROL, request.periodKey() == null ? PUBLIC_SHORT : PUBLIC_HISTORY);
        return Result.success(data);
    }

    /** 基于已入库的近 7 日或近 30 日已发布日报做确定性风向统计，零模型费用且绝不自动生成。 */
    @SkipBearerAuth
    @GetMapping("/window")
    public Result<TrendWindowStatsVO> window(@Valid @ModelAttribute TrendWindowQueryDTO request,
                                             HttpServletResponse response) {
        TrendWindowStatsVO data = reports.window(request);
        response.setHeader(HttpHeaders.CACHE_CONTROL, request.periodKey() == null ? PUBLIC_SHORT : PUBLIC_HISTORY);
        return Result.success(data);
    }

    /**
     * 只读查询 7 日风口简报；当期未生成时返回 200 且 status=ABSENT，绝不触发模型调用。
     * ABSENT 维持拦截器设置的 no-store 以保证发布台定时发布后的 8 秒自动复查不被浏览器缓存拦住；READY 覆盖为公共缓存。
     */
    @SkipBearerAuth
    @GetMapping("/briefing")
    public Result<TrendBriefingVO> briefing(@Valid @ModelAttribute TrendBriefingQueryDTO request,
                                            HttpServletResponse response) {
        TrendBriefingVO view = briefings.query(request);
        if ("READY".equals(view.status())) {
            response.setHeader(HttpHeaders.CACHE_CONTROL, request.periodKey() == null ? PUBLIC_SHORT : PUBLIC_HISTORY);
        }
        return Result.success(view);
    }

    /**
     * 只读查询单项目站内上榜历史轨迹（基于 005 派生双表，免反序列化大 JSON）。
     * 仅 READY 命中结果附 300 秒公共缓存；未迁移 005（INDEX_UNAVAILABLE）或未命中（NOT_FOUND）保持默认 no-store。
     */
    @SkipBearerAuth
    @GetMapping("/repo/history")
    public Result<TrendRepoHistoryVO> repoHistory(@Valid @ModelAttribute TrendRepoHistoryQueryDTO request,
                                                  HttpServletResponse response) {
        if (repoHistories == null) {
            return Result.success(TrendRepoHistoryVO.indexUnavailable(request.fullName()));
        }
        TrendRepoHistoryVO view = repoHistories.query(request);
        if (TrendRepoHistoryVO.STATUS_READY.equals(view.status())) {
            response.setHeader(HttpHeaders.CACHE_CONTROL, PUBLIC_HISTORY);
        }
        return Result.success(view);
    }

    /**
     * 公开只读检索全站去重「开源资料库」（基于 005 派生目录表）。
     * READY 附 60 秒公共缓存；旧库未迁 005（INDEX_UNAVAILABLE）或非法参数 400 保持默认 no-store。
     */
    @SkipBearerAuth
    @GetMapping("/archive/search")
    public Result<TrendArchiveSearchVO> archiveSearch(@Valid @ModelAttribute TrendArchiveSearchDTO request,
                                                      HttpServletResponse response) {
        if (archiveSearch == null) {
            return Result.success(TrendArchiveSearchVO.indexUnavailable(request.page(), request.size()));
        }
        TrendArchiveSearchVO view = archiveSearch.search(request);
        if (TrendArchiveSearchVO.STATUS_READY.equals(view.status())) {
            response.setHeader(HttpHeaders.CACHE_CONTROL, PUBLIC_SHORT);
        }
        return Result.success(view);
    }

    /**
     * 公开只读跳冻榜 RSS 2.0 订阅源（输出最近 3 个独立有效更新日，最多 60 条，不信任 Host 头）。
     * 正常响应返回 application/rss+xml;charset=UTF-8 与 300 秒公共缓存；非法参数或异常自动回落默认 no-store。
     */
    @SkipBearerAuth
    @GetMapping(value = "/rss.xml", produces = "application/rss+xml;charset=UTF-8")
    public ResponseEntity<String> rss(@Valid @ModelAttribute TrendRssQueryDTO request,
                                      HttpServletResponse response) {
        if (rss == null) {
            throw new com.polyethene.polyhouse.common.exception.BusinessException(
                    com.polyethene.polyhouse.common.constant.ErrorCode.SERVICE_UNAVAILABLE);
        }
        String xml = rss.renderFeed(request);
        response.setHeader(HttpHeaders.CACHE_CONTROL, PUBLIC_HISTORY);
        return ResponseEntity.ok()
                .contentType(RSS_MEDIA_TYPE)
                .header(HttpHeaders.CACHE_CONTROL, PUBLIC_HISTORY)
                .body(xml);
    }

    /**
     * 公开只读查询 GitHub 官方周榜或月榜快照（严格只读，绝不触发外网抓取或 AI 调用）。
     * READY 附 60s（最新期）或 300s（指定历史期）公共缓存；EMPTY / NOT_FOUND / BOARD_UNAVAILABLE 保持默认 no-store。
     */
    @SkipBearerAuth
    @GetMapping("/period-board")
    public Result<TrendPeriodBoardVO> periodBoard(@Valid @ModelAttribute TrendPeriodBoardQueryDTO request,
                                                  HttpServletResponse response) {
        if (periodBoards == null) {
            return Result.success(TrendPeriodBoardVO.unavailable(request.boardType()));
        }
        TrendPeriodBoardVO view = periodBoards.query(request);
        if (TrendPeriodBoardVO.STATUS_READY.equals(view.status())) {
            response.setHeader(HttpHeaders.CACHE_CONTROL, request.periodKey() == null ? PUBLIC_SHORT : PUBLIC_HISTORY);
        }
        return Result.success(view);
    }

    /**
     * 公开只读查询自有「年度风向（年榜）」（基于 005 派生轻表确定性聚合，严格 0 元 AI 费用）。
     * READY 附 300s 公共缓存；EMPTY / INDEX_UNAVAILABLE 或非法年份 400 保持默认 no-store。
     */
    @SkipBearerAuth
    @GetMapping("/annual")
    public Result<TrendAnnualVO> annual(@Valid @ModelAttribute TrendAnnualQueryDTO request,
                                        HttpServletResponse response) {
        if (annualService == null) {
            int fallbackYear = request.year() != null ? request.year() : java.time.Year.now().getValue();
            return Result.success(TrendAnnualVO.indexUnavailable(fallbackYear));
        }
        TrendAnnualVO view = annualService.query(request);
        if (TrendAnnualVO.STATUS_READY.equals(view.status())) {
            response.setHeader(HttpHeaders.CACHE_CONTROL, PUBLIC_HISTORY);
        }
        return Result.success(view);
    }
}
