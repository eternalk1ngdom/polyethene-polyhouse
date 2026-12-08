package com.polyethene.polyhouse.trend;

import com.polyethene.polyhouse.model.vo.TrendInsightVO;
import com.polyethene.polyhouse.model.vo.TrendProjectVO;
import com.polyethene.polyhouse.model.vo.TrendReportVO;
import com.polyethene.polyhouse.service.trend.GithubTrendingParser;
import com.polyethene.polyhouse.service.trend.TrendInsightCodec;
import com.polyethene.polyhouse.service.trend.TrendSnapshotDiffer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 表驱动验证严格同榜指纹与比对契约：条目数、名次与稳定 repoKey 顺序 100% 一致即判冻榜同榜（UNCHANGED）；
 * 成员、排名或条目数量任一变动均判有效更新（UPDATED）；滚动 24 小时 starsAdded 微调、仓库改名、解读补齐与总星数刷新不误拆冻榜。
 */
class TrendSnapshotDifferTest {
    private static final Instant BASE = Instant.parse("2026-12-05T00:00:00Z");

    @ParameterizedTest(name = "严格同榜比对：{0} -> same={3}")
    @MethodSource("sameBoardCases")
    void evaluatesStrictSameBoardContract(String caseName, TrendReportVO earlier, TrendReportVO later,
                                          boolean expectedSame, Map<String, Set<String>> idsByName) {
        assertThat(TrendSnapshotDiffer.isSameBoard(earlier, later, idsByName)).isEqualTo(expectedSame);
    }

    static Stream<Arguments> sameBoardCases() {
        var baseA = report(LocalDate.of(2026, 12, 5), List.of(
                item(1, "101", "acme/alpha", 320L, 5000L, null),
                item(2, "102", "acme/beta", 180L, 2000L, null)
        ));
        var identical = report(LocalDate.of(2026, 12, 6), List.of(
                item(1, "101", "acme/alpha", 320L, 5000L, null),
                item(2, "102", "acme/beta", 180L, 2000L, null)
        ));
        var onlyMetaAndInsightChanged = report(LocalDate.of(2026, 12, 6), List.of(
                item(1, "101", "acme/alpha", 320L, 9999L, insight("AI_AGENT")),
                item(2, "102", "acme/beta", 180L, 8888L, insight("DEVTOOLS"))
        ));
        var renamedSameId = report(LocalDate.of(2026, 12, 6), List.of(
                item(1, "101", "acme/alpha-renamed", 320L, 5100L, null),
                item(2, "102", "acme/beta", 180L, 2100L, null)
        ));
        var oneSideNullStars = report(LocalDate.of(2026, 12, 6), List.of(
                item(1, "101", "acme/alpha", null, 5000L, null),
                item(2, "102", "acme/beta", 180L, 2000L, null)
        ));
        var missingIdResolvedByIndex = report(LocalDate.of(2026, 12, 6), List.of(
                item(1, null, "ACME/ALPHA", 320L, 5000L, null),
                item(2, "102", "acme/beta", 180L, 2000L, null)
        ));
        var starsRefreshed = report(LocalDate.of(2026, 12, 6), List.of(
                item(1, "101", "acme/alpha", 325L, 5005L, null),
                item(2, "102", "acme/beta", 192L, 2012L, null)
        ));
        var rankSwapped = report(LocalDate.of(2026, 12, 6), List.of(
                item(1, "102", "acme/beta", 180L, 2000L, null),
                item(2, "101", "acme/alpha", 320L, 5000L, null)
        ));
        var memberChanged = report(LocalDate.of(2026, 12, 6), List.of(
                item(1, "101", "acme/alpha", 320L, 5000L, null),
                item(2, "103", "acme/gamma", 180L, 2000L, null)
        ));
        var sizeChanged = report(LocalDate.of(2026, 12, 6), List.of(
                item(1, "101", "acme/alpha", 320L, 5000L, null)
        ));

        return Stream.of(
                Arguments.of("完全一致判同榜", baseA, identical, true, Map.of()),
                Arguments.of("仅总星数与 AI 解读补齐仍判同榜", baseA, onlyMetaAndInsightChanged, true, Map.of()),
                Arguments.of("同稳定 ID 改名仍判同榜", baseA, renamedSameId, true, Map.of()),
                Arguments.of("单侧 starsAdded 缺失仍判同榜", baseA, oneSideNullStars, true, Map.of()),
                Arguments.of("单日缺 ID 经唯一索引归并仍判同榜", baseA, missingIdResolvedByIndex, true,
                        Map.of("acme/alpha", Set.of("101"))),
                Arguments.of("真实冻榜场景：仅滚动 24h starsAdded 微调仍判同榜", baseA, starsRefreshed, true, Map.of()),
                Arguments.of("成员相同但排名互换判有效更新", baseA, rankSwapped, false, Map.of()),
                Arguments.of("条目成员变更判有效更新", baseA, memberChanged, false, Map.of()),
                Arguments.of("条目数量变化判有效更新", baseA, sizeChanged, false, Map.of())
        );
    }

    @Test void boardFingerprintIgnoresMetaInsightAndRollingStarsWhileChangingOnRankOrMember() {
        var base = report(LocalDate.of(2026, 12, 5), List.of(
                item(2, "102", "acme/beta", 180L, 2000L, null),
                item(1, "101", "acme/alpha", 320L, 5000L, null)
        ));
        var differentDateInsightAndRollingStars = report(LocalDate.of(2026, 12, 6), List.of(
                item(1, "101", "acme/alpha-renamed", 388L, 9999L, insight("AI_AGENT")),
                item(2, "102", "acme/beta", null, 8888L, insight("DEVTOOLS"))
        ));
        var rankSwapped = report(LocalDate.of(2026, 12, 6), List.of(
                item(1, "102", "acme/beta", 180L, 2000L, null),
                item(2, "101", "acme/alpha", 320L, 5000L, null)
        ));
        var memberChanged = report(LocalDate.of(2026, 12, 6), List.of(
                item(1, "101", "acme/alpha", 320L, 5000L, null),
                item(2, "103", "acme/gamma", 180L, 2000L, null)
        ));

        String fpBase = TrendSnapshotDiffer.boardFingerprint(base);
        assertThat(fpBase).matches("[a-f0-9]{64}");
        assertThat(TrendSnapshotDiffer.boardFingerprint(differentDateInsightAndRollingStars)).isEqualTo(fpBase);
        assertThat(TrendSnapshotDiffer.boardFingerprint(rankSwapped)).isNotEqualTo(fpBase);
        assertThat(TrendSnapshotDiffer.boardFingerprint(memberChanged)).isNotEqualTo(fpBase);
    }

    @Test void resolveSequenceTracksFirstEffectiveDateAcrossRollingStarsDriftAndBreaksOnRealRankChange() {
        LocalDate d1 = LocalDate.of(2026, 12, 5);
        LocalDate d2 = LocalDate.of(2026, 12, 6);
        LocalDate d3 = LocalDate.of(2026, 12, 7);
        LocalDate d4 = LocalDate.of(2026, 12, 8);

        var r1 = report(d1, List.of(
                item(1, "101", "acme/alpha", 100L, 1000L, null),
                item(2, "102", "acme/beta", 80L, 900L, null)
        ));
        // 第 2 日成员与名次纹丝不动，仅滚动 24h starsAdded 微调 -> 判为 d1 同榜。
        var r2 = report(d2, List.of(
                item(1, "101", "acme/alpha", 125L, 1025L, null),
                item(2, "102", "acme/beta", null, 912L, null)
        ));
        // 第 3 日名次互换 -> 立即判为新一轮有效更新日。
        var r3 = report(d3, List.of(
                item(1, "102", "acme/beta", 200L, 1200L, null),
                item(2, "101", "acme/alpha", 150L, 1150L, null)
        ));
        // 第 4 日同第 3 日名次与成员，仅 starsAdded 微调 -> 归并指向 d3。
        var r4 = report(d4, List.of(
                item(1, "102", "acme/beta", 215L, 1250L, null),
                item(2, "101", "acme/alpha", 162L, 1180L, null)
        ));

        var analysis = TrendSnapshotDiffer.resolveSequence(List.of(r1, r2, r3, r4), null);
        assertThat(analysis.of(d1).status()).isEqualTo(TrendSnapshotDiffer.STATUS_UPDATED);
        assertThat(analysis.of(d2).status()).isEqualTo(TrendSnapshotDiffer.STATUS_UNCHANGED);
        assertThat(analysis.of(d2).duplicateOfDate()).isEqualTo(d1);
        assertThat(analysis.of(d3).status()).isEqualTo(TrendSnapshotDiffer.STATUS_UPDATED);
        assertThat(analysis.of(d3).duplicateOfDate()).isNull();
        assertThat(analysis.of(d4).status()).isEqualTo(TrendSnapshotDiffer.STATUS_UNCHANGED);
        assertThat(analysis.of(d4).duplicateOfDate()).isEqualTo(d3);
    }

    private static TrendReportVO report(LocalDate date, List<TrendProjectVO> items) {
        return new TrendReportVO(UUID.randomUUID().toString(), "DAILY", date, BASE, BASE,
                GithubTrendingParser.SOURCE, true, items);
    }

    private static TrendProjectVO item(int rank, String id, String fullName, Long starsAdded,
                                       Long totalStars, TrendInsightVO insight) {
        return new TrendProjectVO(rank, id, fullName, "https://github.com/" + fullName,
                "desc", "TypeScript", totalStars, starsAdded, 10L, "MIT", false,
                "CODE_PROJECT", "CODE", "AVAILABLE", "AVAILABLE",
                insight != null ? "ANALYZED" : "NOT_ANALYZED", insight);
    }

    private static TrendInsightVO insight(String category) {
        return new TrendInsightVO(category, "导语", "说明", null, List.of("亮点"), List.of(), List.of(),
                "风向信号", "参考说明", BASE, "a".repeat(40), "deepseek-flash", TrendInsightCodec.RULE);
    }
}
