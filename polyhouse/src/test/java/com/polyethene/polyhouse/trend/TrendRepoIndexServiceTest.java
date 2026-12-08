package com.polyethene.polyhouse.trend;

import com.polyethene.polyhouse.config.TrendProperties;
import com.polyethene.polyhouse.mapper.TrendMapper;
import com.polyethene.polyhouse.mapper.TrendRepoIndexMapper;
import com.polyethene.polyhouse.model.entity.TrendRepoAppearanceRecord;
import com.polyethene.polyhouse.model.entity.TrendRepoCatalogRecord;
import com.polyethene.polyhouse.model.entity.TrendReportRecord;
import com.polyethene.polyhouse.model.vo.TrendReportVO;
import com.polyethene.polyhouse.service.TrendRepoIndexService;
import com.polyethene.polyhouse.service.TrendReportService;
import com.polyethene.polyhouse.service.trend.TrendSnapshotDiffer;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** 验证 005 派生索引同步服务：未迁移优雅降级、同榜溯源首发日、同日重发清理孤儿目录行。 */
class TrendRepoIndexServiceTest {
    private static final Clock FIXED_CLOCK = Clock.fixed(Instant.parse("2026-12-08T10:00:00Z"), ZoneOffset.UTC);

    @Test
    void degradesGracefullyWhenTable005IsNotMigrated() {
        TrendMapper trendMapper = mock(TrendMapper.class);
        TrendRepoIndexMapper indexMapper = mock(TrendRepoIndexMapper.class);
        var reports = new TrendReportService(trendMapper, TrendFixture.json(), new TrendProperties(true, null));
        var service = new TrendRepoIndexService(trendMapper, indexMapper, reports, noOpTx(), FIXED_CLOCK);

        when(trendMapper.latestBefore(any())).thenReturn(null);
        when(indexMapper.findAppearanceKeysByDate(any()))
                .thenThrow(new BadSqlGrammarException("sync", "SELECT ...", new SQLException("Table doesn't exist")));

        TrendReportVO report = sampleReport(LocalDate.of(2026, 12, 8), 0);
        assertThat(service.syncPublishedReportSafely(report)).isFalse();
    }

    @Test
    void inheritsOriginalFreezeDateAndDeletesOrphanCatalogOnSameDayRepublish() throws Exception {
        TrendMapper trendMapper = mock(TrendMapper.class);
        TrendRepoIndexMapper indexMapper = mock(TrendRepoIndexMapper.class);
        var json = TrendFixture.json();
        var reports = new TrendReportService(trendMapper, json, new TrendProperties(true, null));
        var service = new TrendRepoIndexService(trendMapper, indexMapper, reports, noOpTx(), FIXED_CLOCK);

        LocalDate day1 = LocalDate.of(2026, 12, 6);
        LocalDate day2 = LocalDate.of(2026, 12, 7);
        LocalDate day3 = LocalDate.of(2026, 12, 8);
        TrendReportVO prevReport = sampleReport(day2, 0);
        TrendReportVO currentFrozen = sampleReport(day3, 15);
        when(trendMapper.latestBefore(day3)).thenReturn(new TrendReportRecord(
                prevReport.reportId(), day2, LocalDateTime.of(2026, 12, 7, 2, 0), json.writeValueAsString(prevReport)));
        when(indexMapper.findFirstAppearanceByDate(day2)).thenReturn(new TrendRepoAppearanceRecord(
                "id:101", day2, "acme/one", 1, 800L, 200L, "Java", null, "ANALYZED",
                TrendSnapshotDiffer.STATUS_UNCHANGED, day1, true));

        // 模拟同日重发前存在一个已消失的孤儿键 id:999，以及样本仓库 sample/engine 与 sample/awesome-books 的既有流水。
        when(indexMapper.findAppearanceKeysByDate(day3)).thenReturn(List.of("id:999"));
        when(indexMapper.findAppearancesByRepoKey("id:999")).thenReturn(List.of());
        when(indexMapper.findAppearancesByRepoKey("name:sample/engine")).thenReturn(List.of(
                new TrendRepoAppearanceRecord("name:sample/engine", day1, "sample/engine", 1, 1234L, 123L, "Java", null,
                        "NOT_ANALYZED", TrendSnapshotDiffer.STATUS_UPDATED, null, false),
                new TrendRepoAppearanceRecord("name:sample/engine", day3, "sample/engine", 1, 1234L, 138L, "Java", null,
                        "NOT_ANALYZED", TrendSnapshotDiffer.STATUS_UNCHANGED, day1, false)
        ));
        when(indexMapper.findAppearancesByRepoKey("name:sample/awesome-books")).thenReturn(List.of(
                new TrendRepoAppearanceRecord("name:sample/awesome-books", day1, "sample/awesome-books", 2, 2500L, null,
                        null, null, "NOT_ANALYZED", TrendSnapshotDiffer.STATUS_UPDATED, null, false)
        ));

        assertThat(service.syncPublishedReportSafely(currentFrozen)).isTrue();
        verify(indexMapper).deleteCatalog("id:999");
        verify(indexMapper).upsertAppearance(argThat(a ->
                a.repoKey().equals("name:sample/engine")
                        && a.periodDate().equals(day3)
                        && TrendSnapshotDiffer.STATUS_UNCHANGED.equals(a.boardStatus())
                        && day1.equals(a.duplicateOfDate())));
        verify(indexMapper).upsertCatalog(argThat((TrendRepoCatalogRecord c) ->
                c.repoKey().equals("name:sample/engine") && c.effectiveDays() == 1 && c.latestPeriodDate().equals(day1)));
    }

    private static TrendReportVO sampleReport(LocalDate date, long starsOffset) {
        var col = TrendFixture.collectionWithStarsOffset(date + "T02:00:00Z", starsOffset);
        return new TrendReportVO("10000000-0000-4000-8000-000000000001", "DAILY", date,
                col.capturedAt(), col.capturedAt(), "https://github.com/trending?since=daily", true,
                col.projects().stream().map(p -> p.snapshot()).toList());
    }

    private static PlatformTransactionManager noOpTx() {
        return new PlatformTransactionManager() {
            @Override public TransactionStatus getTransaction(TransactionDefinition definition) { return new SimpleTransactionStatus(); }
            @Override public void commit(TransactionStatus status) { }
            @Override public void rollback(TransactionStatus status) { }
        };
    }
}
