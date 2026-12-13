package com.polyethene.polyhouse.trend;

import com.polyethene.polyhouse.common.constant.ErrorCode;
import com.polyethene.polyhouse.common.exception.BusinessException;
import com.polyethene.polyhouse.config.TrendProperties;
import com.polyethene.polyhouse.mapper.TrendMapper;
import com.polyethene.polyhouse.model.dto.*;
import com.polyethene.polyhouse.model.entity.TrendPeriodBounds;
import com.polyethene.polyhouse.model.entity.TrendPeriodDigest;
import com.polyethene.polyhouse.model.entity.TrendReportRecord;
import com.polyethene.polyhouse.model.vo.TrendReportVO;
import com.polyethene.polyhouse.service.TrendReportService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.BadSqlGrammarException;

import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class TrendReportServiceTest {
    private final TrendMapper mapper = mock(TrendMapper.class);
    private final TrendReportService service = new TrendReportService(mapper, TrendFixture.json(), new TrendProperties(true, null));

    @Test void latestMissingIs404WhileHistoryCanBeEmpty() {
        assertCode(() -> service.report(new TrendReportQueryDTO(null, null)), ErrorCode.NOT_FOUND);
        when(mapper.periodDigests(null, 15)).thenReturn(List.of());
        assertThat(service.periods(new TrendPeriodsQueryDTO(null, null, null, null)).items()).isEmpty();
    }

    @ParameterizedTest(name = "拒绝非法日报日期参数：{0}")
    @ValueSource(strings = {"2026-02-30", "2026-13-01", "0000-01-01", "2026-1-01", "2026-01-01' OR 1=1"})
    void calendarValidationDoesNotFallThroughToDatabase(String date) {
        assertCode(() -> service.report(new TrendReportQueryDTO("DAILY", date)), ErrorCode.INVALID_PARAMETER);
        verifyNoInteractions(mapper);
    }

    @Test void keysetPageHasExclusiveCursorAndNoUnboundedCount() {
        LocalDate today = LocalDate.of(2026, 11, 16);
        when(mapper.periodDigests(today, 3)).thenReturn(List.of(
                new TrendPeriodDigest(today.minusDays(1), null),
                new TrendPeriodDigest(today.minusDays(2), null),
                new TrendPeriodDigest(today.minusDays(3), null)));
        when(mapper.periodBounds()).thenReturn(new TrendPeriodBounds(LocalDate.of(2026, 10, 1), today));
        var result = service.periods(new TrendPeriodsQueryDTO(null, today.toString(), 2, null));
        assertThat(result.items()).containsExactly(today.minusDays(1), today.minusDays(2));
        assertThat(result.nextBefore()).isEqualTo(today.minusDays(2));
        assertThat(result.earliestDate()).isEqualTo(LocalDate.of(2026, 10, 1));
        assertThat(result.latestDate()).isEqualTo(today);
        assertThat(result.periodStatuses()).isEmpty();
        verify(mapper).periodDigests(today, 3);
    }

    @Test void monthQueryReturnsAllPublishedDaysInMonthWithBoundsAndNullCursor() {
        var bounds = new TrendPeriodBounds(LocalDate.of(2026, 1, 15), LocalDate.of(2026, 11, 27));
        when(mapper.periodBounds()).thenReturn(bounds);
        when(mapper.periodDigestsInMonth(LocalDate.of(2024, 2, 1), LocalDate.of(2024, 2, 29)))
                .thenReturn(List.of(
                        new TrendPeriodDigest(LocalDate.of(2024, 2, 29), "b".repeat(64)),
                        new TrendPeriodDigest(LocalDate.of(2024, 2, 14), "a".repeat(64))));
        when(mapper.latestDigestsBefore(LocalDate.of(2024, 2, 14), 30)).thenReturn(List.of());
        var result = service.periods(new TrendPeriodsQueryDTO("DAILY", null, null, "2024-02"));
        assertThat(result.items()).containsExactly(LocalDate.of(2024, 2, 29), LocalDate.of(2024, 2, 14));
        assertThat(result.nextBefore()).isNull();
        assertThat(result.earliestDate()).isEqualTo(LocalDate.of(2026, 1, 15));
        assertThat(result.latestDate()).isEqualTo(LocalDate.of(2026, 11, 27));
        assertThat(result.periodStatuses()).hasSize(2);
        assertThat(result.periodStatuses()).allSatisfy(s -> assertThat(s.status()).isEqualTo("UPDATED"));
        verify(mapper).periodDigestsInMonth(LocalDate.of(2024, 2, 1), LocalDate.of(2024, 2, 29));
        verify(mapper, never()).periodDigests(any(), anyInt());
    }

    @Test void monthQueryResolvesCrossMonthFreezeChainAndFallsBackCleanlyWhen004Unmigrated() {
        String fpA = "a".repeat(64);
        String fpB = "b".repeat(64);
        LocalDate dec01 = LocalDate.of(2026, 12, 1);
        LocalDate dec02 = LocalDate.of(2026, 12, 2);
        LocalDate dec03 = LocalDate.of(2026, 12, 3);
        LocalDate nov30 = LocalDate.of(2026, 11, 30);
        LocalDate nov29 = LocalDate.of(2026, 11, 29);

        when(mapper.periodBounds()).thenReturn(new TrendPeriodBounds(nov29, dec03));
        // 12-01 与上月 11-30/11-29 连续同榜，12-02 为有效更新，12-03 为历史未回填（null，必须保守判 UPDATED）。
        when(mapper.periodDigestsInMonth(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31)))
                .thenReturn(List.of(
                        new TrendPeriodDigest(dec03, null),
                        new TrendPeriodDigest(dec02, fpB),
                        new TrendPeriodDigest(dec01, fpA)));
        when(mapper.latestDigestsBefore(dec01, 30)).thenReturn(List.of(
                new TrendPeriodDigest(nov30, fpA),
                new TrendPeriodDigest(nov29, fpA)));

        var result = service.periods(new TrendPeriodsQueryDTO("DAILY", null, null, "2026-12"));
        assertThat(result.periodStatuses()).hasSize(3);
        assertThat(result.periodStatuses().get(0).status()).isEqualTo("UPDATED");
        assertThat(result.periodStatuses().get(1).status()).isEqualTo("UPDATED");
        assertThat(result.periodStatuses().get(2).date()).isEqualTo(dec01);
        assertThat(result.periodStatuses().get(2).status()).isEqualTo("UNCHANGED");
        assertThat(result.periodStatuses().get(2).duplicateOfDate()).isEqualTo(nov29);

        // 旧库尚未执行 004 迁移：捕获 BadSqlGrammarException 自动回退纯日期查询，零报错降级。
        service.evictHotCache();
        when(mapper.periodDigestsInMonth(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31)))
                .thenThrow(new BadSqlGrammarException("digest", "SELECT ...", new SQLException("Unknown column 'board_fingerprint'")));
        when(mapper.periodsInMonth(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31)))
                .thenReturn(List.of(dec03, dec02, dec01));
        var fallback = service.periods(new TrendPeriodsQueryDTO("DAILY", null, null, "2026-12"));
        assertThat(fallback.items()).containsExactly(dec03, dec02, dec01);
        assertThat(fallback.periodStatuses()).isEmpty();
    }

    @Test void longFreezeDailyReportTracesTrueOriginBeyondSevenDayLookbackAndDegradesSafelyWhenUnmigrated() throws Exception {
        LocalDate dec04 = LocalDate.of(2026, 12, 4);
        LocalDate nov27 = LocalDate.of(2026, 11, 27);
        LocalDate nov20 = LocalDate.of(2026, 11, 20);
        LocalDate nov19 = LocalDate.of(2026, 11, 19);
        var base = TrendFixture.report();
        var dec04View = new TrendReportVO(UUID.randomUUID().toString(), "DAILY", dec04, base.capturedAt(),
                base.publishedAt(), base.sourceUrl(), base.insightComplete(), base.items());
        var nov27View = new TrendReportVO(UUID.randomUUID().toString(), "DAILY", nov27, base.capturedAt(),
                base.publishedAt(), base.sourceUrl(), base.insightComplete(), base.items());
        String fp = com.polyethene.polyhouse.service.trend.TrendSnapshotDiffer.boardFingerprint(dec04View);

        when(mapper.published(dec04)).thenReturn(new TrendReportRecord(
                dec04View.reportId(), dec04, null, TrendFixture.json().writeValueAsString(dec04View)));
        when(mapper.publishedRange(nov27, LocalDate.of(2026, 12, 3))).thenReturn(List.of(
                new TrendReportRecord(nov27View.reportId(), nov27, null, TrendFixture.json().writeValueAsString(nov27View))));
        when(mapper.latestDigestsBefore(nov27, 30)).thenReturn(List.of(
                new TrendPeriodDigest(LocalDate.of(2026, 11, 26), fp),
                new TrendPeriodDigest(nov20, fp),
                new TrendPeriodDigest(nov19, "f".repeat(64))));

        // 1. 已迁移 004：连续冻榜超过 7 天时，单日页沿轻指纹一步溯源到真正首发更新日 11-20（与日历完全一致）。
        var enriched = service.report(new TrendReportQueryDTO("DAILY", "2026-12-04"));
        assertThat(enriched.boardStatus()).isEqualTo("UNCHANGED");
        assertThat(enriched.duplicateOfDate()).isEqualTo(nov20);
        assertThat(enriched.presenceSummary()).isNull();

        // 2. 未迁移 004 旧库：捕获 BadSqlGrammarException 安全降级保留 7 天窗内最早同榜日 11-27，零报错。
        service.evictHotCache();
        when(mapper.latestDigestsBefore(nov27, 30))
                .thenThrow(new BadSqlGrammarException("digest", "SELECT ...", new SQLException("Unknown column 'board_fingerprint'")));
        var degraded = service.report(new TrendReportQueryDTO("DAILY", "2026-12-04"));
        assertThat(degraded.boardStatus()).isEqualTo("UNCHANGED");
        assertThat(degraded.duplicateOfDate()).isEqualTo(nov27);
    }

    @ParameterizedTest(name = "拒绝非法或互斥的按月查询参数：before={0}, month={1}")
    @CsvSource(value = {
            "2026-11-16, 2026-11",
            "null, 2026-13",
            "null, 2026-00",
            "null, 0000-01",
            "null, 2026-1",
            "null, bad"
    }, nullValues = "null")
    void rejectsMutuallyExclusiveOrMalformedMonthQueryBeforeDatabase(String before, String month) {
        assertCode(() -> service.periods(new TrendPeriodsQueryDTO("DAILY", before, 14, month)), ErrorCode.INVALID_PARAMETER);
        verifyNoInteractions(mapper);
    }

    @Test void disabledOrUnavailableStorageReturnsSafe503() {
        var disabled = new TrendReportService(mapper, TrendFixture.json(), new TrendProperties(false, null));
        assertCode(() -> disabled.report(new TrendReportQueryDTO(null, null)), ErrorCode.SERVICE_UNAVAILABLE);
        verifyNoInteractions(mapper);
        when(mapper.latest()).thenThrow(new DataAccessResourceFailureException("private connection information"));
        assertCode(() -> service.report(new TrendReportQueryDTO(null, null)), ErrorCode.SERVICE_UNAVAILABLE);
    }

    @Test void refusesDamagedOrMismatchedSavedVersions() throws Exception {
        var view = TrendFixture.report();
        when(mapper.latest()).thenReturn(new TrendReportRecord("wrong-id", view.periodKey(), null, TrendFixture.json().writeValueAsString(view)));
        assertCode(() -> service.report(new TrendReportQueryDTO(null, null)), ErrorCode.SERVICE_UNAVAILABLE);
        when(mapper.latest()).thenReturn(new TrendReportRecord(view.reportId(), view.periodKey(), null, "{}"));
        assertCode(() -> service.report(new TrendReportQueryDTO(null, null)), ErrorCode.SERVICE_UNAVAILABLE);
    }

    @Test void oldReportsWithoutInsightFieldRemainReadable() throws Exception {
        var view = TrendFixture.report();
        var tree = TrendFixture.json().valueToTree(view);
        for (var item : tree.path("items")) ((com.fasterxml.jackson.databind.node.ObjectNode)item).remove("insight");
        when(mapper.latest()).thenReturn(new TrendReportRecord(view.reportId(), view.periodKey(), null, tree.toString()));
        var result = service.report(new TrendReportQueryDTO(null, null));
        assertThat(result.items()).hasSize(2);
        assertThat(result.items().getFirst().insight()).isNull();
        assertThat(result.insightComplete()).isFalse();
    }

    @Test void onlyTrustedMissingArticleIdsFromLatestPublicationAffectPriority() throws Exception {
        assertThat(service.missingInsightIds()).isEmpty();
        var report = TrendFixture.report();
        var tree = TrendFixture.json().valueToTree(report);
        var items = (com.fasterxml.jackson.databind.node.ArrayNode) tree.path("items");
        var first = (com.fasterxml.jackson.databind.node.ObjectNode) items.get(0);
        first.put("repositoryId", "42");
        var docs = (com.fasterxml.jackson.databind.node.ObjectNode) items.get(1);
        docs.put("repositoryId", "7").put("repoType", "DOC_LIST");
        items.add(first.deepCopy().put("repositoryId", "bad"));
        items.add(first.deepCopy().put("repositoryId", "43").set("insight", TrendFixture.json().valueToTree(TrendAiFixture.insight(TrendAiFixture.NOW))));
        when(mapper.latest()).thenReturn(new TrendReportRecord(report.reportId(), report.periodKey(), null, tree.toString()));
        // 放开资料清单参与 AI 解读后，上期尚无解读的 DOC_LIST 也应纳入缺稿优先补全列表。
        assertThat(service.missingInsightIds()).containsExactlyInAnyOrder("42", "7");
        when(mapper.latest()).thenThrow(new DataAccessResourceFailureException("private"));
        assertThat(service.missingInsightIds()).isEmpty();
    }

    @ParameterizedTest(name = "拒绝非法窗口查询：periodType={0}, periodKey={1}")
    @CsvSource(value = {"WEEKLY, null", "DAILY, 2026-02-30"}, nullValues = "null")
    void rejectsInvalidWindowQueryBeforeDatabase(String periodType, String periodKey) {
        assertCode(() -> service.window(new TrendWindowQueryDTO(periodType, periodKey, null)), ErrorCode.INVALID_PARAMETER);
        verifyNoInteractions(mapper);
    }

    @Test void windowStatsReadsBoundedSevenDayRangeAndRejectsDamagedArchive() throws Exception {
        assertCode(() -> service.window(new TrendWindowQueryDTO("DAILY", null, null)), ErrorCode.NOT_FOUND);

        var view = TrendFixture.report();
        LocalDate anchor = view.periodKey();
        var header = new TrendReportRecord(view.reportId(), anchor, null, null);
        var full = new TrendReportRecord(view.reportId(), anchor, null, TrendFixture.json().writeValueAsString(view));
        when(mapper.latestHeader()).thenReturn(header);
        when(mapper.publishedRange(anchor.minusDays(19), anchor)).thenReturn(List.of(full));
        var stats = service.window(new TrendWindowQueryDTO(null, null, null));
        assertThat(stats.anchorDate()).isEqualTo(anchor);
        assertThat(stats.coveredDays()).isEqualTo(1);
        assertThat(stats.effectiveDays()).isEqualTo(1);
        assertThat(stats.naturalSpanDays()).isEqualTo(1);
        assertThat(stats.missingDates()).isEmpty();

        // 清空进程内热点缓存后模拟区间内快照损坏，确认回源拒绝伪装为完整窗口统计。
        service.evictHotCache();
        when(mapper.publishedRange(anchor.minusDays(19), anchor))
                .thenReturn(List.of(full, new TrendReportRecord("bad-id", anchor.minusDays(1), null, "{}")));
        assertCode(() -> service.window(new TrendWindowQueryDTO("DAILY", null, null)), ErrorCode.SERVICE_UNAVAILABLE);
    }

    @Test void reportEnrichesPresenceFromPriorSevenDaysAndDegradesGracefullyOnHistoryFailure() throws Exception {
        var current = TrendFixture.report();
        LocalDate anchor = current.periodKey();
        var currentRecord = new TrendReportRecord(current.reportId(), anchor, null, TrendFixture.json().writeValueAsString(current));
        when(mapper.latest()).thenReturn(currentRecord);

        // 构造昨日快照：仅保留当前第 1 项，模拟第 2 项为新上榜、另有一条昨日退榜项。
        var yesterdayDate = anchor.minusDays(1);
        var kept = current.items().getFirst();
        var dropped = new com.polyethene.polyhouse.model.vo.TrendProjectVO(
                3, "999", "org/yesterday-gone", "https://github.com/org/yesterday-gone",
                "gone", "Go", 500L, 80L, 10L, "MIT", false, "CODE_PROJECT",
                "HAS_LANGUAGE", "AVAILABLE", "AVAILABLE", "NOT_ANALYZED");
        var yesterday = new com.polyethene.polyhouse.model.vo.TrendReportVO(
                "22222222-2222-2222-2222-222222222222", "DAILY", yesterdayDate,
                current.capturedAt().minusSeconds(86400), current.publishedAt().minusSeconds(86400),
                current.sourceUrl(), false, List.of(kept, dropped));
        var yesterdayRecord = new TrendReportRecord(yesterday.reportId(), yesterdayDate, null,
                TrendFixture.json().writeValueAsString(yesterday));

        when(mapper.publishedRange(anchor.minusDays(7), anchor.minusDays(1))).thenReturn(List.of(yesterdayRecord));
        var enriched = service.report(new TrendReportQueryDTO(null, null));
        assertThat(enriched.presenceSummary()).isNotNull();
        assertThat(enriched.presenceSummary().previousDate()).isEqualTo(yesterdayDate);
        assertThat(enriched.presenceSummary().newCount()).isEqualTo(1);
        assertThat(enriched.presenceSummary().streakCount()).isEqualTo(1);
        assertThat(enriched.presenceSummary().droppedItems()).hasSize(1);
        assertThat(enriched.presenceSummary().droppedItems().getFirst().fullName()).isEqualTo("org/yesterday-gone");

        // 清空进程内热点缓存后模拟历史查询异常，验证优雅降级隐藏异动标识，绝不阻断当期日报主阅读。
        service.evictHotCache();
        when(mapper.publishedRange(anchor.minusDays(7), anchor.minusDays(1)))
                .thenThrow(new DataAccessResourceFailureException("history timeout"));
        var degraded = service.report(new TrendReportQueryDTO(null, null));
        assertThat(degraded.reportId()).isEqualTo(current.reportId());
        assertThat(degraded.presenceSummary()).isNull();
    }

    private static void assertCode(Runnable action, ErrorCode expected) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(BusinessException.class,
                failure -> assertThat(failure.getErrorCode()).isEqualTo(expected));
    }
}
