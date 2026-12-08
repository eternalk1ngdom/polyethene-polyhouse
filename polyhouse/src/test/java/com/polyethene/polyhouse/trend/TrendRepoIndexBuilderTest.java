package com.polyethene.polyhouse.trend;

import com.polyethene.polyhouse.model.vo.TrendInsightVO;
import com.polyethene.polyhouse.model.vo.TrendProjectVO;
import com.polyethene.polyhouse.model.vo.TrendReportVO;
import com.polyethene.polyhouse.service.trend.TrendRepoIndexBuilder;
import com.polyethene.polyhouse.service.trend.TrendSnapshotDiffer;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/** 验证 005 派生双表纯构建器：冻榜不虚增有效天数、改名按稳定 ID 合并、潜力新星按最新有效快照判定与文本截断。 */
class TrendRepoIndexBuilderTest {
    private static final Instant SYNC_AT = Instant.parse("2026-12-08T10:00:00.123456789Z");

    @Test
    void buildsDedupCatalogAndAppearancesWithoutFreezeInflationAndMergesRenamedRepoById() {
        var day1 = report("r-1", LocalDate.of(2026, 12, 1), Instant.parse("2026-12-01T02:00:00Z"), List.of(
                project(1, "1001", "acme/alpha-old", 800L, 260L, "Python", "AI_AGENT", "初代智能体工具"),
                project(2, "1002", "acme/giant", 12000L, 900L, "Rust", "AI_INFRA", "大盘推理框架")
        ));
        // 12-02 与 12-01 严格同榜（仅滚动 starsAdded 微调）：必须标记 UNCHANGED 且绝不虚增 effectiveDays！
        var day2Frozen = report("r-2", LocalDate.of(2026, 12, 2), Instant.parse("2026-12-02T02:00:00Z"), List.of(
                project(1, "1001", "acme/alpha-old", 820L, 999L, "Python", "AI_AGENT", "初代智能体工具"),
                project(2, "1002", "acme/giant", 12100L, 950L, "Rust", "AI_INFRA", "大盘推理框架")
        ));
        // 12-03 有效更新：1001 改名 acme/alpha-new 且总星飙升到 6200（不再属早期潜力仓）；1003 为新上榜高速起势潜力新星。
        var day3 = report("r-3", LocalDate.of(2026, 12, 3), Instant.parse("2026-12-03T02:00:00Z"), List.of(
                project(1, "1003", "acme/spark", 2400L, 360L, "TypeScript", "DEVTOOLS", "轻量调试器"),
                project(2, "1001", "acme/alpha-new", 6200L, 480L, "Python", "AI_AGENT", null)
        ));

        var snapshot = TrendRepoIndexBuilder.buildFull(List.of(day3, day1, day2Frozen), SYNC_AT);
        assertThat(snapshot.appearances()).hasSize(6);
        assertThat(snapshot.catalogs()).hasSize(3);

        // 验证 12-02 流水标记为 UNCHANGED 且指向首发日 12-01。
        var day2Rows = snapshot.appearances().stream()
                .filter(a -> a.periodDate().equals(LocalDate.of(2026, 12, 2)))
                .toList();
        assertThat(day2Rows).hasSize(2).allSatisfy(row -> {
            assertThat(row.boardStatus()).isEqualTo(TrendSnapshotDiffer.STATUS_UNCHANGED);
            assertThat(row.duplicateOfDate()).isEqualTo(LocalDate.of(2026, 12, 1));
        });

        Map<String, com.polyethene.polyhouse.model.entity.TrendRepoCatalogRecord> byKey = snapshot.catalogs().stream()
                .collect(Collectors.toMap(c -> c.repoKey(), Function.identity()));

        // 1001：12-01 与 12-03 改名合并为同一条 catalog，跳过 12-02 冻榜故 effectiveDays=2，峰值涨星取有效日 480（非冻榜 999），
        // 且 12-03 缺新解读时保留 12-01 的中文一句定位，最新总星 6200 不再标潜力新星。
        var alpha = byKey.get("id:1001");
        assertThat(alpha).isNotNull();
        assertThat(alpha.fullName()).isEqualTo("acme/alpha-new");
        assertThat(alpha.firstPeriodDate()).isEqualTo(LocalDate.of(2026, 12, 1));
        assertThat(alpha.latestPeriodDate()).isEqualTo(LocalDate.of(2026, 12, 3));
        assertThat(alpha.effectiveDays()).isEqualTo(2);
        assertThat(alpha.bestRank()).isEqualTo(1);
        assertThat(alpha.latestRank()).isEqualTo(2);
        assertThat(alpha.peakStarsAdded()).isEqualTo(480L);
        assertThat(alpha.latestTotalStars()).isEqualTo(6200L);
        assertThat(alpha.hasInsight()).isTrue();
        assertThat(alpha.latestDefinition()).isEqualTo("初代智能体工具");
        assertThat(alpha.isRisingStar()).isFalse();

        // 1003：命中高速起势潜力新星。
        var spark = byKey.get("id:1003");
        assertThat(spark.effectiveDays()).isEqualTo(1);
        assertThat(spark.isRisingStar()).isTrue();

        // 1002：仅在 12-01 有效上榜（12-02 冻榜不计），大盘项目非潜力新星。
        var giant = byKey.get("id:1002");
        assertThat(giant.effectiveDays()).isEqualTo(1);
        assertThat(giant.latestPeriodDate()).isEqualTo(LocalDate.of(2026, 12, 1));
        assertThat(giant.isRisingStar()).isFalse();
    }

    @Test
    void truncatesOverlongTextsAndSupportsIncrementalSummarizeCatalog() {
        String longDef = "中".repeat(340);
        String longDesc = "d".repeat(560);
        var p = new TrendProjectVO(1, null, "Acme/MixedCase", "https://github.com/Acme/MixedCase",
                longDesc, "Go", 900L, 200L, 12L, "MIT", false, "CODE_PROJECT", "DEFAULT",
                "AVAILABLE", "AVAILABLE", "ANALYZED",
                new TrendInsightVO("DEVTOOLS", longDef, "痛点", null, List.of("亮点"), List.of(), List.of(),
                        null, null, Instant.parse("2026-12-05T02:00:00Z"), "sha", "deepseek-chat", "radar-4"));
        var day = report("r-5", LocalDate.of(2026, 12, 5), Instant.parse("2026-12-05T02:00:00Z"), List.of(p));

        var entries = TrendRepoIndexBuilder.buildDayEntries(day, TrendSnapshotDiffer.STATUS_UPDATED, null, null);
        assertThat(entries).hasSize(1);
        var entry = entries.getFirst();
        assertThat(entry.repoKey()).isEqualTo("name:acme/mixedcase");
        assertThat(entry.appearance().isRisingStar()).isTrue();

        var catalog = TrendRepoIndexBuilder.summarizeCatalog(
                entry.repoKey(), List.of(entry.appearance()), null, entry, SYNC_AT);
        assertThat(catalog.latestDefinition()).hasSize(300);
        assertThat(catalog.description()).hasSize(500);
        assertThat(catalog.repositoryId()).isNull();
        assertThat(catalog.isRisingStar()).isTrue();
    }

    private static TrendReportVO report(String id, LocalDate date, Instant capturedAt, List<TrendProjectVO> items) {
        return new TrendReportVO(id, "DAILY", date, capturedAt, capturedAt,
                "https://github.com/trending?since=daily", true, items);
    }

    private static TrendProjectVO project(int rank, String repoId, String fullName, Long totalStars, Long starsAdded,
                                          String lang, String category, String definition) {
        TrendInsightVO insight = definition == null ? null : new TrendInsightVO(
                category, definition, "痛点", null, List.of("亮点"), List.of(), List.of(),
                null, null, Instant.parse("2026-12-01T02:00:00Z"), "sha", "deepseek-chat", "radar-4");
        return new TrendProjectVO(rank, repoId, fullName, "https://github.com/" + fullName,
                "Public repo description", lang, totalStars, starsAdded, 10L, "MIT", false,
                "CODE_PROJECT", "DEFAULT", "AVAILABLE", "AVAILABLE",
                insight == null ? "NOT_ANALYZED" : "ANALYZED", insight);
    }
}
