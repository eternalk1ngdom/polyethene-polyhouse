package com.polyethene.polyhouse.trend;

import com.polyethene.polyhouse.config.TrendProperties;
import com.polyethene.polyhouse.mapper.TrendMapper;
import com.polyethene.polyhouse.mapper.TrendRepoIndexMapper;
import com.polyethene.polyhouse.model.dto.TrendArchiveSearchDTO;
import com.polyethene.polyhouse.model.entity.TrendCatalogFacetCount;
import com.polyethene.polyhouse.model.entity.TrendRepoCatalogRecord;
import com.polyethene.polyhouse.model.vo.TrendArchiveSearchVO;
import com.polyethene.polyhouse.service.TrendArchiveSearchService;
import com.polyethene.polyhouse.service.TrendReportService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.BadSqlGrammarException;

import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 验证全站开源资料库检索服务：LIKE 通配符安全转义、旧库降级、热缓存与发布代数失效。 */
class TrendArchiveSearchServiceTest {
    private static final Clock FIXED_CLOCK = Clock.fixed(Instant.parse("2026-12-08T12:00:00Z"), ZoneOffset.UTC);

    @ParameterizedTest(name = "{0}")
    @CsvSource(nullValues = "NULL", value = {
            "普通关键词, Agent, %Agent%",
            "百分号通配符严格转义, 100%, %100\\%%",
            "下划线通配符严格转义, foo_bar, %foo\\_bar%",
            "反斜杠与混合通配符转义, a\\b%c_d, %a\\\\b\\%c\\_d%",
            "空串归一为 null, '   ', NULL"
    })
    void escapesSqlLikeWildcardsSafely(String caseName, String raw, String expected) {
        assertThat(TrendArchiveSearchService.escapeLikePattern(raw)).isEqualTo(expected);
    }

    @Test
    void degradesGracefullyWhen005TablesDoNotExist() {
        var trendMapper = mock(TrendMapper.class);
        var indexMapper = mock(TrendRepoIndexMapper.class);
        var reports = new TrendReportService(trendMapper, TrendFixture.json(), new TrendProperties(true, null), null, FIXED_CLOCK);
        var service = new TrendArchiveSearchService(indexMapper, reports, new TrendProperties(true, null), FIXED_CLOCK);

        when(indexMapper.countCatalogTotal())
                .thenThrow(new BadSqlGrammarException("search", "SELECT ...", new SQLException("Table doesn't exist")));

        var view = service.search(new TrendArchiveSearchDTO(null, null, null, null, null, 1, 12));
        assertThat(view.status()).isEqualTo(TrendArchiveSearchVO.STATUS_INDEX_UNAVAILABLE);
        assertThat(view.items()).isEmpty();
    }

    @Test
    void cachesFacetAndTopicQueriesByEpochWhileSkippingCacheForFreeTextKeyword() {
        var trendMapper = mock(TrendMapper.class);
        var indexMapper = mock(TrendRepoIndexMapper.class);
        var reports = new TrendReportService(trendMapper, TrendFixture.json(), new TrendProperties(true, null), null, FIXED_CLOCK);
        var service = new TrendArchiveSearchService(indexMapper, reports, new TrendProperties(true, null), FIXED_CLOCK);

        when(indexMapper.countCatalogTotal()).thenReturn(53L);
        when(indexMapper.findCatalogLatestDate()).thenReturn(LocalDate.of(2026, 12, 8));
        when(indexMapper.findCatalogLanguageCounts()).thenReturn(List.of(new TrendCatalogFacetCount("Python", 18L)));
        when(indexMapper.findCatalogCategoryCounts()).thenReturn(List.of(new TrendCatalogFacetCount("DEVTOOLS", 15L)));
        when(indexMapper.countCatalogSearch(isNull(), eq("DEVTOOLS"), isNull(), eq(false))).thenReturn(1L);
        when(indexMapper.searchCatalog(isNull(), eq("DEVTOOLS"), isNull(), eq(false), eq("latest"), eq(12), eq(0)))
                .thenReturn(List.of(sampleCatalog("id:101", "acme/cli-kit")));

        var topicReq = new TrendArchiveSearchDTO(null, "DEVTOOLS", null, false, "latest", 1, 12);
        var first = service.search(topicReq);
        assertThat(first.status()).isEqualTo(TrendArchiveSearchVO.STATUS_READY);
        assertThat(first.catalogTotal()).isEqualTo(53L);
        assertThat(first.matchedTotal()).isEqualTo(1L);
        assertThat(first.hasMore()).isFalse();
        assertThat(first.items()).hasSize(1);

        // 二次无关键词专题查询命中热缓存，不重复查库。
        service.search(topicReq);
        verify(indexMapper, times(1)).searchCatalog(isNull(), eq("DEVTOOLS"), isNull(), eq(false), eq("latest"), eq(12), eq(0));

        // 自由关键词查询不进入 searchCache（防止随机词驱逐缓存），但仍复用 facetsCache。
        when(indexMapper.countCatalogSearch(eq("%100\\%%"), isNull(), isNull(), eq(false))).thenReturn(0L);
        var kwReq = new TrendArchiveSearchDTO("100%", null, null, false, "latest", 1, 12);
        service.search(kwReq);
        service.search(kwReq);
        verify(indexMapper, times(2)).countCatalogSearch(eq("%100\\%%"), isNull(), isNull(), eq(false));
        verify(indexMapper, times(1)).countCatalogTotal();

        // 发布新日报刷新 cacheEpoch 后，分面与专题缓存同步失效并重新回源。
        reports.evictHotCache();
        service.search(topicReq);
        verify(indexMapper, times(2)).countCatalogTotal();
        verify(indexMapper, times(2)).searchCatalog(isNull(), eq("DEVTOOLS"), isNull(), eq(false), eq("latest"), eq(12), eq(0));
    }

    private static TrendRepoCatalogRecord sampleCatalog(String key, String fullName) {
        return new TrendRepoCatalogRecord(
                key, "101", fullName, "https://github.com/" + fullName,
                LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 8), 3,
                1, 2, 1200L, 480L, 320L, "Rust", "DEVTOOLS", true, true,
                "轻量本地 CLI 编排器", "Fast CLI", LocalDateTime.of(2026, 12, 8, 2, 0));
    }
}
