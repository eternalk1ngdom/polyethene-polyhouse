package com.polyethene.polyhouse.trend;

import com.polyethene.polyhouse.config.WebMvcConfig;
import com.polyethene.polyhouse.controller.TrendController;
import com.polyethene.polyhouse.model.vo.TrendArchiveSearchVO;
import com.polyethene.polyhouse.model.vo.TrendBriefingVO;
import com.polyethene.polyhouse.model.vo.TrendPeriodsVO;
import com.polyethene.polyhouse.model.vo.TrendRepoHistoryVO;
import com.polyethene.polyhouse.service.AuthService;
import com.polyethene.polyhouse.service.TrendArchiveSearchService;
import com.polyethene.polyhouse.service.TrendBriefingService;
import com.polyethene.polyhouse.service.TrendRepoHistoryService;
import com.polyethene.polyhouse.service.TrendReportService;
import com.polyethene.polyhouse.service.TrendRssService;
import com.polyethene.polyhouse.service.trend.TrendWindowAggregator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.*;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(controllers = TrendController.class)
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@Import(WebMvcConfig.class)
class TrendControllerTest {
    @Autowired private MockMvc mvc;
    @MockBean private AuthService auth;
    @MockBean private TrendReportService reports;
    @MockBean private TrendBriefingService briefings;
    @MockBean private TrendRepoHistoryService repoHistories;
    @MockBean private TrendArchiveSearchService archiveSearch;
    @MockBean private TrendRssService rss;

    @Test void anonymousReadsPublishedDataWithoutRestoringIdentity() throws Exception {
        var sampleReport = TrendFixture.report();
        when(reports.report(any())).thenReturn(sampleReport);
        when(reports.periods(any())).thenReturn(new TrendPeriodsVO("DAILY", List.of(), null));
        when(reports.window(any())).thenReturn(TrendWindowAggregator.aggregate(sampleReport.periodKey(), List.of(sampleReport)));
        var readyBriefing = new TrendBriefingVO("READY", sampleReport.periodKey(),
                sampleReport.periodKey().minusDays(6), sampleReport.periodKey(), 7, "SUFFICIENT", 7, 10,
                true, null, false, sampleReport.publishedAt(), "deepseek-flash", "briefing-1",
                "标题", "概述", List.of(), List.of());
        when(briefings.query(any())).thenReturn(new TrendBriefingVO("ABSENT", sampleReport.periodKey(),
                sampleReport.periodKey().minusDays(6), sampleReport.periodKey(), 1, "INSUFFICIENT", 1, 0,
                false, "INSUFFICIENT_COVERED_DAYS", false, null, null, null, null, null, List.of(), List.of()));
        // 未传日期（最新一期）返回 60s 公共缓存，指定历史日期返回 300s 公共缓存。
        mvc.perform(get("/api/trend/report")).andExpect(status().isOk()).andExpect(jsonPath("$.code").value(0))
                .andExpect(header().string("Cache-Control", "max-age=60, public"))
                .andExpect(jsonPath("$.data.items[0].insightStatus").value("NOT_ANALYZED"))
                .andExpect(jsonPath("$.data.items[0].readmeText").doesNotExist());
        mvc.perform(get("/api/trend/report?periodKey=2026-11-16")).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "max-age=300, public"));
        mvc.perform(get("/api/trend/periods")).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "max-age=60, public"))
                .andExpect(jsonPath("$.data.items").isEmpty());
        mvc.perform(get("/api/trend/periods?month=2026-11")).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "max-age=60, public"))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.items").isEmpty());
        mvc.perform(get("/api/trend/window")).andExpect(status().isOk()).andExpect(jsonPath("$.code").value(0))
                .andExpect(header().string("Cache-Control", "max-age=60, public"))
                .andExpect(jsonPath("$.data.windowDays").value(7))
                .andExpect(jsonPath("$.data.coveredDays").value(1));
        mvc.perform(get("/api/trend/window?periodKey=2026-11-16")).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "max-age=300, public"));
        // 简报 ABSENT 维持 no-store 以防发布台 8 秒复查读旧缓存；READY 返回公共缓存。
        mvc.perform(get("/api/trend/briefing")).andExpect(status().isOk()).andExpect(jsonPath("$.code").value(0))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data.status").value("ABSENT"));
        when(briefings.query(any())).thenReturn(readyBriefing);
        mvc.perform(get("/api/trend/briefing")).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "max-age=60, public"))
                .andExpect(jsonPath("$.data.status").value("READY"));
        mvc.perform(get("/api/trend/briefing?periodKey=2026-11-16")).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "max-age=300, public"))
                .andExpect(jsonPath("$.data.status").value("READY"));
        // 单项目历史轨迹：INDEX_UNAVAILABLE 维持 no-store，READY 返回 300s 公共缓存。
        when(repoHistories.query(any())).thenReturn(TrendRepoHistoryVO.indexUnavailable("acme/spark"));
        mvc.perform(get("/api/trend/repo/history?fullName=acme/spark")).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data.status").value("INDEX_UNAVAILABLE"));
        when(repoHistories.query(any())).thenReturn(new TrendRepoHistoryVO(
                TrendRepoHistoryVO.STATUS_READY, "acme/spark", 2, sampleReport.periodKey().minusDays(1),
                sampleReport.periodKey(), 1, 450L, 1200L, true, List.of()));
        mvc.perform(get("/api/trend/repo/history?fullName=acme/spark&repositoryId=101")).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "max-age=300, public"))
                .andExpect(jsonPath("$.data.status").value("READY"))
                .andExpect(jsonPath("$.data.risingStar").value(true));
        // 全站开源资料库检索：INDEX_UNAVAILABLE 严守 no-store，READY 返回 60s 公共缓存。
        when(archiveSearch.search(any())).thenReturn(TrendArchiveSearchVO.indexUnavailable(1, 12));
        mvc.perform(get("/api/trend/archive/search")).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data.status").value("INDEX_UNAVAILABLE"));
        when(archiveSearch.search(any())).thenReturn(new TrendArchiveSearchVO(
                TrendArchiveSearchVO.STATUS_READY, 53L, 12L, sampleReport.periodKey(),
                1, 12, false, List.of(), List.of(), List.of()));
        mvc.perform(get("/api/trend/archive/search")
                        .param("cat", "DEVTOOLS")
                        .param("lang", "C++")
                        .param("sort", "peak_stars")
                        .param("risingOnly", "true")
                        .param("page", "1")
                        .param("size", "12"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "max-age=60, public"))
                .andExpect(jsonPath("$.data.status").value("READY"))
                .andExpect(jsonPath("$.data.catalogTotal").value(53));
        // 公开 RSS 2.0 订阅源：返回 application/rss+xml;charset=UTF-8 与 300s 公共缓存，不恢复身份。
        when(rss.renderFeed(any())).thenReturn("<?xml version=\"1.0\" encoding=\"UTF-8\"?><rss version=\"2.0\"><channel></channel></rss>");
        mvc.perform(get("/api/trend/rss.xml").param("cat", "DEVTOOLS").param("lang", "C++"))
                .andExpect(status().isOk())
                .andExpect(content().contentType("application/rss+xml;charset=UTF-8"))
                .andExpect(header().string("Cache-Control", "max-age=300, public"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("<rss version=\"2.0\">")));
        verifyNoInteractions(auth);
    }

    @ParameterizedTest(name = "参数校验拦截非法公开查询：{0}")
    @ValueSource(strings = {
            "/api/trend/report?periodType=WEEKLY",
            "/api/trend/report?periodKey=bad",
            "/api/trend/window?periodType=WEEKLY",
            "/api/trend/window?periodKey=bad",
            "/api/trend/window?days=14",
            "/api/trend/window?days=0",
            "/api/trend/window?days=90",
            "/api/trend/briefing?periodKey=bad",
            "/api/trend/periods?limit=31",
            "/api/trend/periods?limit=0",
            "/api/trend/periods?before=bad",
            "/api/trend/periods?month=2026-13",
            "/api/trend/periods?month=2026-00",
            "/api/trend/periods?month=2026-1",
            "/api/trend/periods?month=bad",
            "/api/trend/repo/history",
            "/api/trend/repo/history?fullName=invalid-no-slash",
            "/api/trend/repo/history?fullName=acme/repo%20bad",
            "/api/trend/repo/history?fullName=acme/repo&repositoryId=abc",
            "/api/trend/archive/search?cat=UNKNOWN_SQL",
            "/api/trend/archive/search?sort=latest;DROP",
            "/api/trend/archive/search?lang=Rust;1=1",
            "/api/trend/archive/search?page=0",
            "/api/trend/archive/search?page=51",
            "/api/trend/archive/search?size=0",
            "/api/trend/archive/search?size=21",
            "/api/trend/archive/search?q=12345678901234567890123456789012345678901234567890123456789012345",
            "/api/trend/rss.xml?cat=INVALID_CAT",
            "/api/trend/rss.xml?lang=Rust;DROP"
    })
    void rejectsUnsupportedCycleMalformedDateAndUnboundedPageBeforeService(String path) throws Exception {
        mvc.perform(get(path)).andExpect(status().isBadRequest())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value(40000));
        verifyNoInteractions(reports, briefings, repoHistories, archiveSearch, rss, auth);
    }
}
