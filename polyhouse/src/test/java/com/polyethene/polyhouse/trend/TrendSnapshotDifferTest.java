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
 * 表驱动验证严格同榜指纹与比对契约：成员、顺序、可比 starsAdded 任一变动均判有效更新；
 * 仓库改名、解读补齐、总星数刷新与单侧 starsAdded 缺失不误拆冻榜，且连续多日不发生传递漂移。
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
                item(2, "102", "acme/beta", 180L, 2000L, null)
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
                Arguments.of("单侧 starsAdded 缺失容忍为同榜", baseA, oneSideNullStars, true, Map.of()),
                Arguments.of("单日缺 ID 经唯一索引归并仍判同榜", baseA, missingIdResolvedByIndex, true,
                        Map.of("acme/alpha", Set.of("101"))),
                Arguments.of("仅 starsAdded 刷新判有效更新", baseA, starsRefreshed, false, Map.of()),
                Arguments.of("成员相同但排名互换判有效更新", baseA, rankSwapped, false, Map.of()),
                Arguments.of("条目成员变更判有效更新", baseA, memberChanged, false, Map.of()),
                Arguments.of("条目数量变化判有效更新", baseA, sizeChanged, false, Map.of())
        );
    }

    @Test void boardFingerprintIgnoresMetaAndInsightWhileChangingOnRankMemberOrStars() {
        var base = report(LocalDate.of(2026, 12, 5), List.of(
                item(2, "102", "acme/beta", 180L, 2000L, null),
                item(1, "101", "acme/alpha", 320L, 5000L, null)
        ));
        var differentDateAndInsight = report(LocalDate.of(2026, 12, 6), List.of(
                item(1, "101", "acme/alpha-renamed", 320L, 9999L, insight("AI_AGENT")),
                item(2, "102", "acme/beta", 180L, 8888L, insight("DEVTOOLS"))
        ));
        var starsChanged = report(LocalDate.of(2026, 12, 6), List.of(
                item(1, "101", "acme/alpha", 321L, 5000L, null),
                item(2, "102", "acme/beta", 180L, 2000L, null)
        ));

        String fpBase = TrendSnapshotDiffer.boardFingerprint(base);
        assertThat(fpBase).matches("[a-f0-9]{64}");
        assertThat(TrendSnapshotDiffer.boardFingerprint(differentDateAndInsight)).isEqualTo(fpBase);
        assertThat(TrendSnapshotDiffer.boardFingerprint(starsChanged)).isNotEqualTo(fpBase);
    }

    @Test void resolveSequenceTracksFirstEffectiveDateAndPreventsNullStarsTransitiveDrift() {
        LocalDate d1 = LocalDate.of(2026, 12, 5);
        LocalDate d2 = LocalDate.of(2026, 12, 6);
        LocalDate d3 = LocalDate.of(2026, 12, 7);
        LocalDate d4 = LocalDate.of(2026, 12, 8);

        var r1 = report(d1, List.of(item(1, "101", "acme/alpha", 100L, 1000L, null)));
        var r2 = report(d2, List.of(item(1, "101", "acme/alpha", null, 1000L, null)));
        // 第 3 日 stars=200 与第 1 日 stars=100 冲突，绝不能经第 2 日 null 传递误判为同榜。
        var r3 = report(d3, List.of(item(1, "101", "acme/alpha", 200L, 1200L, null)));
        var r4 = report(d4, List.of(item(1, "101", "acme/alpha", 200L, 1250L, null)));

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
