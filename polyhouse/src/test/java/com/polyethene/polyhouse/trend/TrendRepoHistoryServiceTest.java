package com.polyethene.polyhouse.trend;

import com.polyethene.polyhouse.config.TrendProperties;
import com.polyethene.polyhouse.mapper.TrendMapper;
import com.polyethene.polyhouse.mapper.TrendRepoIndexMapper;
import com.polyethene.polyhouse.model.dto.TrendRepoHistoryQueryDTO;
import com.polyethene.polyhouse.model.entity.TrendRepoAppearanceRecord;
import com.polyethene.polyhouse.model.entity.TrendRepoCatalogRecord;
import com.polyethene.polyhouse.model.vo.TrendRepoHistoryVO;
import com.polyethene.polyhouse.service.TrendRepoHistoryService;
import com.polyethene.polyhouse.service.TrendReportService;
import com.polyethene.polyhouse.service.trend.TrendSnapshotDiffer;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.BadSqlGrammarException;

import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

/** 验证单项目站内历史轨迹查询服务：旧库优雅降级、改名溯源、60 条硬上限与发布代数热缓存失效。 */
class TrendRepoHistoryServiceTest {
    private static final Clock FIXED_CLOCK = Clock.fixed(Instant.parse("2026-12-08T12:00:00Z"), ZoneOffset.UTC);

    @Test
    void degradesToIndexUnavailableWhen005TablesDoNotExist() {
        var trendMapper = mock(TrendMapper.class);
        var indexMapper = mock(TrendRepoIndexMapper.class);
        var reports = new TrendReportService(trendMapper, TrendFixture.json(), new TrendProperties(true, null), null, FIXED_CLOCK);
        var service = new TrendRepoHistoryService(indexMapper, reports, new TrendProperties(true, null), FIXED_CLOCK);

        when(indexMapper.findCatalog("id:101"))
                .thenThrow(new BadSqlGrammarException("history", "SELECT ...", new SQLException("Table doesn't exist")));

        var result = service.query(new TrendRepoHistoryQueryDTO("acme/spark", "101"));
        assertThat(result.status()).isEqualTo(TrendRepoHistoryVO.STATUS_INDEX_UNAVAILABLE);
        assertThat(result.appearances()).isEmpty();
    }

    @Test
    void tracesRenamedRepositoryByHistoricalAppearanceAndBoundsAtSixtyPointsWithEpochCache() {
        var trendMapper = mock(TrendMapper.class);
        var indexMapper = mock(TrendRepoIndexMapper.class);
        var reports = new TrendReportService(trendMapper, TrendFixture.json(), new TrendProperties(true, null), null, FIXED_CLOCK);
        var service = new TrendRepoHistoryService(indexMapper, reports, new TrendProperties(true, null), FIXED_CLOCK);

        // 模拟仓库曾用名 acme/old-name 改名为 acme/new-name，仅通过流水表历史名反查归并后的 id:1001 目录。
        when(indexMapper.findCatalog("name:acme/old-name")).thenReturn(null);
        when(indexMapper.findLatestCatalogByFullName("acme/old-name")).thenReturn(null);
        when(indexMapper.findLatestRepoKeyByAppearanceFullName("acme/old-name")).thenReturn("id:1001");

        var catalog = new TrendRepoCatalogRecord(
                "id:1001", "1001", "acme/new-name", "https://github.com/acme/new-name",
                LocalDate.of(2026, 9, 1), LocalDate.of(2026, 11, 14), 75,
                1, 3, 1400L, 420L, 280L, "Rust", "AI_INFRA", true, true,
                "轻量推理引擎", "desc", LocalDateTime.of(2026, 11, 14, 2, 0));
        when(indexMapper.findCatalog("id:1001")).thenReturn(catalog);

        List<TrendRepoAppearanceRecord> seventyFive = new ArrayList<>();
        LocalDate start = LocalDate.of(2026, 9, 1);
        for (int i = 0; i < 75; i++) {
            seventyFive.add(new TrendRepoAppearanceRecord(
                    "id:1001", start.plusDays(i), i < 30 ? "acme/old-name" : "acme/new-name",
                    (i % 10) + 1, 1000L + i * 5L, 200L, "Rust", "AI_INFRA",
                    "ANALYZED", TrendSnapshotDiffer.STATUS_UPDATED, null, true));
        }
        when(indexMapper.findAppearancesByRepoKey("id:1001")).thenReturn(seventyFive);

        var first = service.query(new TrendRepoHistoryQueryDTO("acme/old-name", null));
        assertThat(first.status()).isEqualTo(TrendRepoHistoryVO.STATUS_READY);
        assertThat(first.fullName()).isEqualTo("acme/new-name");
        assertThat(first.effectiveDays()).isEqualTo(75);
        assertThat(first.risingStar()).isTrue();
        assertThat(first.appearances()).hasSize(TrendRepoHistoryService.MAX_HISTORY_POINTS);
        assertThat(first.appearances().getFirst().periodDate()).isEqualTo(start.plusDays(15));
        assertThat(first.appearances().getLast().periodDate()).isEqualTo(start.plusDays(74));

        // 第二次同键查询命中热缓存，不再二次访问 Mapper；新日报发布递增 cacheEpoch 后自动失效并重新回源。
        var cached = service.query(new TrendRepoHistoryQueryDTO("acme/old-name", null));
        assertThat(cached).isEqualTo(first);
        verify(indexMapper, times(1)).findAppearancesByRepoKey("id:1001");

        reports.evictHotCache();
        service.query(new TrendRepoHistoryQueryDTO("acme/old-name", null));
        verify(indexMapper, times(2)).findAppearancesByRepoKey("id:1001");
    }

    @Test
    void returnsNotFoundWithoutCachingEmptyResult() {
        var trendMapper = mock(TrendMapper.class);
        var indexMapper = mock(TrendRepoIndexMapper.class);
        var reports = new TrendReportService(trendMapper, TrendFixture.json(), new TrendProperties(true, null), null, FIXED_CLOCK);
        var service = new TrendRepoHistoryService(indexMapper, reports, new TrendProperties(true, null), FIXED_CLOCK);

        var missing = service.query(new TrendRepoHistoryQueryDTO("acme/unknown", null));
        assertThat(missing.status()).isEqualTo(TrendRepoHistoryVO.STATUS_NOT_FOUND);
        service.query(new TrendRepoHistoryQueryDTO("acme/unknown", null));
        verify(indexMapper, times(2)).findLatestCatalogByFullName("acme/unknown");
    }
}
