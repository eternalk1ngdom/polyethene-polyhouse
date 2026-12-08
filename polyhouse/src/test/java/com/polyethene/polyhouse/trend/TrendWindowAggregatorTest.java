package com.polyethene.polyhouse.trend;

import com.polyethene.polyhouse.model.vo.TrendInsightVO;
import com.polyethene.polyhouse.model.vo.TrendProjectVO;
import com.polyethene.polyhouse.model.vo.TrendReportVO;
import com.polyethene.polyhouse.model.vo.TrendWindowStatsVO;
import com.polyethene.polyhouse.service.trend.GithubTrendingParser;
import com.polyethene.polyhouse.service.trend.TrendInsightCodec;
import com.polyethene.polyhouse.service.trend.TrendSnapshotDiffer;
import com.polyethene.polyhouse.service.trend.TrendWindowAggregator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.*;

/** 逐项手算复核 7 日榜内风向聚合规则，确保去重、缺口、中位数、旧稿时间与小样本护栏准确无误。 */
class TrendWindowAggregatorTest {

    @Test void aggregatesFiveDayWindowWithMissingDaysRenameMergeNullStarsAndStaleDates() {
        LocalDate anchor = LocalDate.of(2026, 11, 22);
        Instant staleOld = Instant.parse("2026-11-15T08:00:00Z");
        Instant fresh = Instant.parse("2026-11-22T02:00:00Z");

        // 11-22（锚点日）：
        // #1 id=101 acme/agent-new（由旧名 acme/agent 改名，DEVTOOLS，radar-3，+300）
        // #2 id=102 acme/model（AI_INFRA，STALE 旧稿，stars=null 缺失不计零）
        // #3 id=null acme/ghost（无稳定 ID，缺解读）
        // #4 id=104 acme/books（DOC_LIST，资料清单）
        var day22 = report(anchor, "2026-11-22T02:10:00Z", List.of(
                project(1, "101", "acme/agent-new", 300L, "CODE_PROJECT", "ANALYZED", insight("DEVTOOLS", fresh, TrendInsightCodec.RULE, "插件生态趋于标准化")),
                project(2, "102", "acme/model", null, "CODE_PROJECT", "STALE", insight("AI_INFRA", staleOld, "radar-2", null)),
                project(3, null, "acme/ghost", 80L, "CODE_PROJECT", "UNAVAILABLE", null),
                project(4, "104", "acme/books", 50L, "DOC_LIST", "NOT_REQUIRED", null)
        ));

        // 11-21：
        // #1 id=101 acme/agent（同 ID 旧名，+200）
        // #2 id=103 acme/cli（DEVTOOLS，radar-3，+100）
        var day21 = report(LocalDate.of(2026, 11, 21), "2026-11-21T02:10:00Z", List.of(
                project(1, "101", "acme/agent", 200L, "CODE_PROJECT", "REUSED", insight("DEVTOOLS", fresh, TrendInsightCodec.RULE, "插件生态趋于标准化")),
                project(2, "103", "acme/cli", 100L, "CODE_PROJECT", "ANALYZED", insight("DEVTOOLS", fresh, TrendInsightCodec.RULE, "命令行工作流简化"))
        ));

        // 11-20 缺采（自然断开 11-19 与 11-21 的连榜）
        // 11-19：
        // #1 id=null acme/agent-new（当天元数据缺失无 ID，但与窗口内唯一 ID=101 同名，自动归并）
        // #2 id=105 acme/ui（FRONTEND，+400）
        var day19 = report(LocalDate.of(2026, 11, 19), "2026-11-19T02:10:00Z", List.of(
                project(1, null, "acme/agent-new", 150L, "CODE_PROJECT", "UNAVAILABLE", null),
                project(2, "105", "acme/ui", 400L, "CODE_PROJECT", "ANALYZED", insight("FRONTEND", fresh, "radar-1", null))
        ));

        // 11-18：
        // #1 id=105 acme/ui（FRONTEND，+350）
        var day18 = report(LocalDate.of(2026, 11, 18), "2026-11-18T02:10:00Z", List.of(
                project(1, "105", "acme/ui", 350L, "CODE_PROJECT", "ANALYZED", insight("FRONTEND", fresh, "radar-1", null))
        ));

        // 11-17：
        // #1 id=106 acme/engine（AI_INFRA，+500）
        var day17 = report(LocalDate.of(2026, 11, 17), "2026-11-17T02:10:00Z", List.of(
                project(1, "106", "acme/engine", 500L, "CODE_PROJECT", "ANALYZED", insight("AI_INFRA", fresh, "radar-3", "推理框架下沉"))
        ));

        // 11-12 超出 10 日弹性硬刹车必须被忽略；同日更早采集版本必须被忽略。
        var outOfWindow = report(LocalDate.of(2026, 11, 12), "2026-11-12T02:10:00Z", List.of(
                project(1, "999", "acme/old", 999L, "CODE_PROJECT", "ANALYZED", insight("OTHER", fresh, "radar-1", null))
        ));
        var earlierSameDay = report(anchor, "2026-11-22T01:00:00Z", List.of(
                project(1, "888", "acme/replaced", 10L, "CODE_PROJECT", "ANALYZED", insight("OTHER", fresh, "radar-1", null))
        ));

        var stats = TrendWindowAggregator.aggregate(anchor,
                List.of(day18, outOfWindow, earlierSameDay, day22, day17, day21, day19));

        assertThat(stats.periodType()).isEqualTo("DAILY");
        assertThat(stats.anchorDate()).isEqualTo(anchor);
        assertThat(stats.windowStart()).isEqualTo(LocalDate.of(2026, 11, 17));
        assertThat(stats.windowEnd()).isEqualTo(anchor);
        assertThat(stats.windowDays()).isEqualTo(7);
        assertThat(stats.coveredDays()).isEqualTo(5);
        assertThat(stats.effectiveDays()).isEqualTo(5);
        assertThat(stats.naturalSpanDays()).isEqualTo(6);
        assertThat(stats.sampleStatus()).isEqualTo("SUFFICIENT");
        assertThat(stats.coveredDates()).containsExactly(
                LocalDate.of(2026, 11, 22), LocalDate.of(2026, 11, 21),
                LocalDate.of(2026, 11, 19), LocalDate.of(2026, 11, 18), LocalDate.of(2026, 11, 17));
        assertThat(stats.effectiveDates()).containsExactlyElementsOf(stats.coveredDates());
        assertThat(stats.duplicateDates()).isEmpty();
        assertThat(stats.missingDates()).containsExactly(LocalDate.of(2026, 11, 20));
        assertThat(stats.dailyPulse()).hasSize(6);

        // 锚点当日分母：4 项 = 2 已分类（DEVTOOLS + AI_INFRA）+ 1 资料清单 + 1 缺解读
        assertThat(stats.anchorSummary().totalItems()).isEqualTo(4);
        assertThat(stats.anchorSummary().classifiedItems()).isEqualTo(2);
        assertThat(stats.anchorSummary().unclassifiedItems()).isEqualTo(2);
        assertThat(stats.anchorSummary().docListItems()).isEqualTo(1);
        assertThat(stats.anchorSummary().missingInsightItems()).isEqualTo(1);

        // 7 日去重分母：独立仓库 7 个（101, 102, ghost, 104, 103, 105, 106），累计 10 人次
        // 已分类 5 个（101, 102, 103, 105, 106），未分类 2 个（104 DOC_LIST + ghost 缺解读）
        // 有涨星 6 个（102 缺失不计零），STALE 旧稿分类 1 个（102），未核实身份 1 个（ghost），radar-3 含 wind signal 3 个（101, 103, 106）
        var ws = stats.windowSummary();
        assertThat(ws.uniqueRepoCount()).isEqualTo(7);
        assertThat(ws.totalAppearances()).isEqualTo(10);
        assertThat(ws.classifiedRepoCount()).isEqualTo(5);
        assertThat(ws.unclassifiedRepoCount()).isEqualTo(2);
        assertThat(ws.docListRepoCount()).isEqualTo(1);
        assertThat(ws.missingInsightRepoCount()).isEqualTo(1);
        assertThat(ws.starsKnownRepoCount()).isEqualTo(6);
        assertThat(ws.staleClassifiedRepoCount()).isEqualTo(1);
        assertThat(ws.oldestStaleAnalyzedAt()).isEqualTo(staleOld);
        assertThat(ws.unverifiedIdentityCount()).isEqualTo(1);
        assertThat(ws.radar3ReadyCount()).isEqualTo(3);

        // 分类手算核对：
        // 前序 4 天（21/19/18/17）去重已分类 4 个：101(DEVTOOLS), 103(DEVTOOLS), 105(FRONTEND), 106(AI_INFRA)
        // DEVTOOLS：锚点 1/2=0.5000，前序 2/4=0.5000，delta=0.0；窗口去重 2/5=0.4000，人次 4（101 三次 + 103 一次）
        //           涨星样本 2 个（300, 100）-> 中位数 200.0，最大 300
        // AI_INFRA：锚点 1/2=0.5000，前序 1/4=0.2500，delta=+0.2500；窗口去重 2/5=0.4000，人次 2
        //           涨星样本仅 1 个（106 的 500；102 为 null 不计零！）-> 中位数 500.0，stale=1，最早时间 staleOld
        // FRONTEND：锚点 0/2=0.0000，前序 1/4=0.2500，delta=-0.2500；窗口去重 1/5=0.2000，人次 2，中位数 400.0
        // DEVTOOLS 与 AI_INFRA 去重仓库数均为 2、锚点均为 1，按窗口累计上榜人次（4 > 2）排序。
        assertThat(stats.categories()).extracting("category").containsExactly("DEVTOOLS", "AI_INFRA", "FRONTEND");
        var devtools = stats.categories().stream().filter(c -> "DEVTOOLS".equals(c.category())).findFirst().orElseThrow();
        assertThat(devtools.anchorDayCount()).isEqualTo(1);
        assertThat(devtools.anchorDayShare()).isEqualTo(0.5);
        assertThat(devtools.windowUniqueCount()).isEqualTo(2);
        assertThat(devtools.windowAppearances()).isEqualTo(4);
        assertThat(devtools.windowShare()).isEqualTo(0.4);
        assertThat(devtools.shareDelta()).isEqualTo(0.0);
        assertThat(devtools.starsSampleCount()).isEqualTo(2);
        assertThat(devtools.medianStarsAdded()).isEqualTo(200.0);
        assertThat(devtools.maxRepoStarsAdded()).isEqualTo(300L);
        assertThat(devtools.staleClassifiedCount()).isZero();

        var infra = stats.categories().stream().filter(c -> "AI_INFRA".equals(c.category())).findFirst().orElseThrow();
        assertThat(infra.shareDelta()).isEqualTo(0.25);
        assertThat(infra.starsSampleCount()).isEqualTo(1);
        assertThat(infra.medianStarsAdded()).isEqualTo(500.0);
        assertThat(infra.staleClassifiedCount()).isEqualTo(1);
        assertThat(infra.oldestStaleAnalyzedAt()).isEqualTo(staleOld);

        var frontend = stats.categories().stream().filter(c -> "FRONTEND".equals(c.category())).findFirst().orElseThrow();
        assertThat(frontend.anchorDayCount()).isZero();
        assertThat(frontend.anchorDayShare()).isEqualTo(0.0);
        assertThat(frontend.shareDelta()).isEqualTo(-0.25);
        assertThat(frontend.medianStarsAdded()).isEqualTo(400.0);

        // 多日上榜仓库：
        // 101（acme/agent-new）：上榜 3 天（22, 21, 19），20 号缺采断开连榜 -> 最长连续 2 天，截至锚点连续 2 天，中位数 median(300,200,150)=200.0
        // 105（acme/ui）：上榜 2 天（19, 18），最长连续 2 天，截至锚点连续 0 天，inAnchorDay=false，中位数 median(400,350)=375.0
        assertThat(stats.recurringRepos()).hasSize(2);
        var firstRecurring = stats.recurringRepos().get(0);
        assertThat(firstRecurring.fullName()).isEqualTo("acme/agent-new");
        assertThat(firstRecurring.identityVerified()).isTrue();
        assertThat(firstRecurring.inAnchorDay()).isTrue();
        assertThat(firstRecurring.appearanceDays()).isEqualTo(3);
        assertThat(firstRecurring.consecutiveDays()).isEqualTo(2);
        assertThat(firstRecurring.anchorStreakDays()).isEqualTo(2);
        assertThat(firstRecurring.medianStarsAdded()).isEqualTo(200.0);
        assertThat(firstRecurring.appearedDates()).containsExactly(
                LocalDate.of(2026, 11, 22), LocalDate.of(2026, 11, 21), LocalDate.of(2026, 11, 19));

        var secondRecurring = stats.recurringRepos().get(1);
        assertThat(secondRecurring.fullName()).isEqualTo("acme/ui");
        assertThat(secondRecurring.inAnchorDay()).isFalse();
        assertThat(secondRecurring.appearanceDays()).isEqualTo(2);
        assertThat(secondRecurring.consecutiveDays()).isEqualTo(2);
        assertThat(secondRecurring.anchorStreakDays()).isZero();
        assertThat(secondRecurring.medianStarsAdded()).isEqualTo(375.0);
    }

    @Test void singleDayAndZeroClassifiedWindowStaySafeWithoutDivideByZero() {
        LocalDate anchor = LocalDate.of(2026, 11, 22);
        var onlyDay = report(anchor, "2026-11-22T02:10:00Z", List.of(
                project(1, "201", "acme/raw", null, "CODE_PROJECT", "NOT_ANALYZED", null),
                project(2, "202", "acme/docs", 120L, "DOC_LIST", "NOT_REQUIRED", null)
        ));
        var stats = TrendWindowAggregator.aggregate(anchor, List.of(onlyDay));
        assertThat(stats.coveredDays()).isEqualTo(1);
        assertThat(stats.effectiveDays()).isEqualTo(1);
        assertThat(stats.naturalSpanDays()).isEqualTo(1);
        assertThat(stats.windowStart()).isEqualTo(anchor);
        assertThat(stats.missingDates()).isEmpty();
        assertThat(stats.dailyPulse()).hasSize(1);
        assertThat(stats.sampleStatus()).isEqualTo("INSUFFICIENT");
        assertThat(stats.categories()).isEmpty();
        assertThat(stats.recurringRepos()).isEmpty();
        assertThat(stats.anchorSummary().classifiedItems()).isZero();
        assertThat(stats.windowSummary().starsKnownRepoCount()).isEqualTo(1);
    }

    @Test void threeDayWindowMarksLimitedAndNullsDeltaWhenPreviousHasNoClassifiedItems() {
        LocalDate anchor = LocalDate.of(2026, 11, 22);
        Instant now = Instant.parse("2026-11-22T02:00:00Z");
        var d22 = report(anchor, "2026-11-22T02:10:00Z", List.of(
                project(1, "301", "acme/one", 100L, "CODE_PROJECT", "ANALYZED", insight("AI_AGENT", now, "radar-3", "代理编排"))));
        var d21 = report(LocalDate.of(2026, 11, 21), "2026-11-21T02:10:00Z", List.of(
                project(1, "302", "acme/two", 200L, "CODE_PROJECT", "NOT_ANALYZED", null)));
        var d20 = report(LocalDate.of(2026, 11, 20), "2026-11-20T02:10:00Z", List.of(
                project(1, "303", "acme/three", 300L, "CODE_PROJECT", "NOT_ANALYZED", null)));

        var stats = TrendWindowAggregator.aggregate(anchor, List.of(d22, d21, d20));
        assertThat(stats.sampleStatus()).isEqualTo("LIMITED");
        assertThat(stats.categories()).hasSize(1);
        assertThat(stats.categories().getFirst().anchorDayShare()).isEqualTo(1.0);
        assertThat(stats.categories().getFirst().shareDelta()).isNull();
    }

    @Test void categoryReturnsMoreThanThreeSampleReposInDeterministicOrder() {
        LocalDate anchor = LocalDate.of(2026, 11, 22);
        Instant now = Instant.parse("2026-11-22T02:00:00Z");
        var d22 = report(anchor, "2026-11-22T02:10:00Z", List.of(
                project(1, "401", "acme/alpha", 500L, "CODE_PROJECT", "ANALYZED", insight("DEVTOOLS", now, "radar-3", "信号")),
                project(2, "402", "acme/beta", 300L, "CODE_PROJECT", "ANALYZED", insight("DEVTOOLS", now, "radar-3", "信号")),
                project(3, "403", "acme/gamma", 200L, "CODE_PROJECT", "ANALYZED", insight("DEVTOOLS", now, "radar-3", "信号")),
                project(4, "404", "acme/delta", 100L, "CODE_PROJECT", "ANALYZED", insight("DEVTOOLS", now, "radar-3", "信号"))
        ));
        var d21 = report(LocalDate.of(2026, 11, 21), "2026-11-21T02:10:00Z", List.of(
                project(5, "404", "acme/delta", 90L, "CODE_PROJECT", "ANALYZED", insight("DEVTOOLS", now, "radar-3", "信号"))
        ));
        var stats = TrendWindowAggregator.aggregate(anchor, List.of(d22, d21));
        assertThat(stats.categories()).hasSize(1);
        // acme/delta 上榜 2 天排第一，其余均上榜 1 天按锚点排名升序排列，全部 4 个均完整返回。
        assertThat(stats.categories().getFirst().sampleRepos())
                .extracting("fullName")
                .containsExactly("acme/delta", "acme/alpha", "acme/beta", "acme/gamma");
    }

    @ParameterizedTest(name = "弹性有效窗场景：{0}")
    @MethodSource("elasticWindowCases")
    void enforcesBoundedTenDayElasticWindowAndStrictFreezeDedup(
            String caseName,
            LocalDate anchor,
            List<TrendReportVO> reports,
            LocalDate expectedStart,
            int expectedEffectiveDays,
            int expectedSpanDays,
            int expectedDuplicateCount,
            int expectedMissingCount,
            String expectedSampleStatus) {
        var stats = TrendWindowAggregator.aggregate(anchor, reports);
        assertThat(stats.windowStart()).isEqualTo(expectedStart);
        assertThat(stats.windowEnd()).isEqualTo(anchor);
        assertThat(stats.coveredDays()).isEqualTo(expectedEffectiveDays);
        assertThat(stats.effectiveDays()).isEqualTo(expectedEffectiveDays);
        assertThat(stats.naturalSpanDays()).isEqualTo(expectedSpanDays);
        assertThat(stats.effectiveDates()).hasSize(expectedEffectiveDays);
        assertThat(stats.duplicateDates()).hasSize(expectedDuplicateCount);
        assertThat(stats.missingDates()).hasSize(expectedMissingCount);
        assertThat(stats.dailyPulse()).hasSize(expectedSpanDays);
        assertThat(stats.sampleStatus()).isEqualTo(expectedSampleStatus);
    }

    static Stream<Arguments> elasticWindowCases() {
        LocalDate anchor = LocalDate.of(2026, 12, 10);
        Instant now = Instant.parse("2026-12-10T02:00:00Z");

        // 1. 连续 10 天每日更新：凑满 7 份即在 anchor - 6 停止，绝不多收。
        List<TrendReportVO> tenDistinct = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            tenDistinct.add(distinctReport(anchor.minusDays(i), 100 + i, 200L + i * 10, now));
        }

        // 2. 锚点日单日冻榜（12-10 同 12-09），往前每日更新：弹性回溯至 12-03（跨 8 天）收齐 7 份有效更新。
        List<TrendReportVO> anchorFreeze = new ArrayList<>();
        var d09 = distinctReport(anchor.minusDays(1), 209, 300L, now);
        var d10Same = report(anchor, "2026-12-10T02:10:00Z", d09.items());
        anchorFreeze.add(d10Same);
        anchorFreeze.add(d09);
        for (int i = 2; i <= 9; i++) {
            anchorFreeze.add(distinctReport(anchor.minusDays(i), 200 + i, 300L + i * 10, now));
        }

        // 3. 连续 3 日冻榜（12-10/09/08 全同 12-07），往前每日更新：恰好跨 10 天收齐 7 份有效更新。
        List<TrendReportVO> threeDayFreeze = new ArrayList<>();
        var d07 = distinctReport(anchor.minusDays(3), 307, 400L, now);
        threeDayFreeze.add(report(anchor, "2026-12-10T02:10:00Z", d07.items()));
        threeDayFreeze.add(report(anchor.minusDays(1), "2026-12-09T02:10:00Z", d07.items()));
        threeDayFreeze.add(report(anchor.minusDays(2), "2026-12-08T02:10:00Z", d07.items()));
        threeDayFreeze.add(d07);
        for (int i = 4; i <= 10; i++) {
            threeDayFreeze.add(distinctReport(anchor.minusDays(i), 300 + i, 400L + i * 10, now));
        }

        // 4. 冻榜 3 天 + 缺采 2 天混合触发 10 日硬刹车：10 天内仅 5 份有效更新，anchor-10（第 11 天）必须被拦截。
        List<TrendReportVO> mixedHardBrake = new ArrayList<>();
        mixedHardBrake.add(report(anchor, "2026-12-10T02:10:00Z", d07.items()));
        mixedHardBrake.add(report(anchor.minusDays(1), "2026-12-09T02:10:00Z", d07.items()));
        mixedHardBrake.add(report(anchor.minusDays(2), "2026-12-08T02:10:00Z", d07.items()));
        mixedHardBrake.add(d07);
        // 12-06、12-05 缺采；12-04/03/02/01 为有效更新（共 5 份）；11-30（anchor-10）超界必须忽略。
        mixedHardBrake.add(distinctReport(anchor.minusDays(6), 406, 510L, now));
        mixedHardBrake.add(distinctReport(anchor.minusDays(7), 407, 520L, now));
        mixedHardBrake.add(distinctReport(anchor.minusDays(8), 408, 530L, now));
        mixedHardBrake.add(distinctReport(anchor.minusDays(9), 409, 540L, now));
        mixedHardBrake.add(distinctReport(anchor.minusDays(10), 410, 550L, now));

        // 5. 真实冻榜场景：成员与名次纹丝不动、仅每日滚动 24h starsAdded 微调，全部归并为 1 份有效更新并触达 10 日内仅 1 份。
        List<TrendReportVO> rollingStarsFreeze = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            rollingStarsFreeze.add(report(anchor.minusDays(i), "2026-12-10T02:10:00Z", List.of(
                    project(1, "701", "acme/steady", 500L - i * 10, "CODE_PROJECT", "ANALYZED",
                            insight("DEVTOOLS", now, "radar-3", "稳定增长"))
            )));
        }

        // 6. 成员相同但每日名次顺序互换：属于真实榜单刷新，精准 7 天收满 7 份有效更新。
        List<TrendReportVO> rankOrderRefresh = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            boolean flip = (i % 2 == 0);
            rankOrderRefresh.add(report(anchor.minusDays(i), "2026-12-10T02:10:00Z", List.of(
                    project(1, flip ? "701" : "702", flip ? "acme/steady-a" : "acme/steady-b", 300L,
                            "CODE_PROJECT", "ANALYZED", insight("DEVTOOLS", now, "radar-3", "轮流领跑")),
                    project(2, flip ? "702" : "701", flip ? "acme/steady-b" : "acme/steady-a", 280L,
                            "CODE_PROJECT", "ANALYZED", insight("DEVTOOLS", now, "radar-3", "轮流领跑"))
            )));
        }

        return Stream.of(
                Arguments.of("正常 7 天满勤精准停在 anchor-6", anchor, tenDistinct,
                        anchor.minusDays(6), 7, 7, 0, 0, "SUFFICIENT"),
                Arguments.of("单日锚点冻榜弹性回溯至 8 天收齐 7 份", anchor, anchorFreeze,
                        anchor.minusDays(7), 7, 8, 1, 0, "SUFFICIENT"),
                Arguments.of("连冻 3 天跨 10 天收齐 7 份有效更新", anchor, threeDayFreeze,
                        anchor.minusDays(9), 7, 10, 3, 0, "SUFFICIENT"),
                Arguments.of("冻榜加缺采触发 10 日硬刹车不越界", anchor, mixedHardBrake,
                        anchor.minusDays(9), 5, 10, 3, 2, "SUFFICIENT"),
                Arguments.of("连续多日仅滚动 starsAdded 微调归并为 1 份有效更新", anchor, rollingStarsFreeze,
                        anchor.minusDays(7), 1, 8, 7, 0, "INSUFFICIENT"),
                Arguments.of("成员相同但每日名次互换不误杀为冻榜", anchor, rankOrderRefresh,
                        anchor.minusDays(6), 7, 7, 0, 0, "SUFFICIENT")
        );
    }

    @Test void freezeDaysDoNotInflateAppearanceOrBreakEffectiveStreakWhileMissingDayBreaksIt() {
        LocalDate d1 = LocalDate.of(2026, 12, 5);
        LocalDate d2 = LocalDate.of(2026, 12, 6);
        LocalDate d3 = LocalDate.of(2026, 12, 7);
        Instant now = Instant.parse("2026-12-07T02:00:00Z");

        // 12-05 与 12-06 仅仓库改名（同稳定 ID=901、同排名与涨星），严格同榜归并为 1 份有效更新；12-07 涨星刷新为第 2 份有效更新。
        var r1 = report(d1, "2026-12-05T02:00:00Z", List.of(
                project(1, "901", "acme/rename-old", 200L, "CODE_PROJECT", "ANALYZED", insight("AI_AGENT", now, "radar-3", "信号"))
        ));
        var r2 = report(d2, "2026-12-06T02:00:00Z", List.of(
                project(1, "901", "acme/rename-new", 200L, "CODE_PROJECT", "ANALYZED", insight("AI_AGENT", now, "radar-3", "信号"))
        ));
        var r3 = report(d3, "2026-12-07T02:00:00Z", List.of(
                project(1, "901", "acme/rename-new", 350L, "CODE_PROJECT", "ANALYZED", insight("AI_AGENT", now, "radar-3", "信号")),
                project(2, "902", "acme/fresh-entry", 120L, "CODE_PROJECT", "ANALYZED", insight("DEVTOOLS", now, "radar-3", "新工具"))
        ));

        var stats = TrendWindowAggregator.aggregate(d3, List.of(r1, r2, r3));
        assertThat(stats.effectiveDays()).isEqualTo(2);
        assertThat(stats.duplicateDates()).containsExactly(d2);
        assertThat(stats.recurringRepos()).hasSize(1);
        var recurring = stats.recurringRepos().getFirst();
        assertThat(recurring.appearanceDays()).isEqualTo(2);
        assertThat(recurring.consecutiveDays()).isEqualTo(2);
        assertThat(recurring.anchorStreakDays()).isEqualTo(2);
        assertThat(recurring.appearedDates()).containsExactly(d3, d1);

        // 脉搏条按升序对齐 3 个自然日：12-05 UPDATED(null) -> 12-06 UNCHANGED(dup=12-05) -> 12-07 UPDATED(+1 新面孔)
        assertThat(stats.dailyPulse()).hasSize(3);
        assertThat(stats.dailyPulse().get(0).status()).isEqualTo(TrendSnapshotDiffer.STATUS_UPDATED);
        assertThat(stats.dailyPulse().get(0).newFaceCount()).isNull();
        assertThat(stats.dailyPulse().get(1).status()).isEqualTo(TrendSnapshotDiffer.STATUS_UNCHANGED);
        assertThat(stats.dailyPulse().get(1).duplicateOfDate()).isEqualTo(d1);
        assertThat(stats.dailyPulse().get(2).status()).isEqualTo(TrendSnapshotDiffer.STATUS_UPDATED);
        assertThat(stats.dailyPulse().get(2).newFaceCount()).isEqualTo(1);
        // 换血率 = 12-07 新面孔 1 / 12-07 总数 2 = 0.5000；多日轨迹按升序记录每日名次与涨星。
        assertThat(stats.turnoverRate()).isEqualTo(0.5);
        assertThat(recurring.latestAppearedDate()).isEqualTo(d3);
        assertThat(recurring.appearedHistory()).containsExactly(
                new TrendWindowStatsVO.AppearancePoint(d1, 1, 200L),
                new TrendWindowStatsVO.AppearancePoint(d3, 1, 350L));
    }

    @Test void computesZeroOverlapBreakoutsLanguageDistributionAndTurnoverRate() {
        LocalDate d1 = LocalDate.of(2026, 12, 4);
        LocalDate d2 = LocalDate.of(2026, 12, 5);
        LocalDate d3 = LocalDate.of(2026, 12, 6);
        Instant now = Instant.parse("2026-12-06T02:00:00Z");

        // 构造 6 个多日上榜仓库（rec-1..4 为 3 日仓，rec-5 为高涨星 2 日仓且排入多日前 5，rec-sixth 为排第 6 的 2 日仓）+ 3 个单日爆发仓。
        List<TrendProjectVO> day1Items = List.of(
                projectWithLang(1, "1", "acme/rec-1", "Python", 400L, "CODE_PROJECT", "ANALYZED", insight("AI_AGENT", now, "radar-3", "s")),
                projectWithLang(2, "2", "acme/rec-2", "TypeScript", 350L, "CODE_PROJECT", "ANALYZED", insight("DEVTOOLS", now, "radar-3", "s")),
                projectWithLang(3, "3", "acme/rec-3", "Rust", 300L, "CODE_PROJECT", "ANALYZED", insight("BACKEND", now, "radar-3", "s")),
                projectWithLang(4, "4", "acme/rec-4", "Go", 280L, "CODE_PROJECT", "ANALYZED", insight("BACKEND", now, "radar-3", "s")),
                projectWithLang(5, "11", "acme/burst-old-day", "Rust", 1800L, "CODE_PROJECT", "ANALYZED", insight("AI_INFRA", now, "radar-3", "s"))
        );
        List<TrendProjectVO> day2Items = List.of(
                projectWithLang(1, "1", "acme/rec-1", "Python", 420L, "CODE_PROJECT", "ANALYZED", insight("AI_AGENT", now, "radar-3", "s")),
                projectWithLang(2, "2", "acme/rec-2", "TypeScript", 360L, "CODE_PROJECT", "ANALYZED", insight("DEVTOOLS", now, "radar-3", "s")),
                projectWithLang(3, "3", "acme/rec-3", "Rust", 310L, "CODE_PROJECT", "ANALYZED", insight("BACKEND", now, "radar-3", "s")),
                projectWithLang(4, "4", "acme/rec-4", "Go", 290L, "CODE_PROJECT", "ANALYZED", insight("BACKEND", now, "radar-3", "s")),
                projectWithLang(5, "5", "acme/rec-5", "typescript", 3200L, "CODE_PROJECT", "ANALYZED", insight("FRONTEND", now, "radar-3", "s")),
                projectWithLang(6, "6", "acme/rec-sixth", "Python", 950L, "CODE_PROJECT", "ANALYZED", insight("AI_AGENT", now, "radar-3", "s")),
                projectWithLang(7, "12", "acme/burst-doc-list", null, 620L, "DOC_LIST", "NOT_REQUIRED", null)
        );
        List<TrendProjectVO> day3Items = List.of(
                projectWithLang(1, "1", "acme/rec-1", "Python", 450L, "CODE_PROJECT", "ANALYZED", insight("AI_AGENT", now, "radar-3", "s")),
                projectWithLang(2, "2", "acme/rec-2", "TypeScript", 380L, "CODE_PROJECT", "ANALYZED", insight("DEVTOOLS", now, "radar-3", "s")),
                projectWithLang(3, "3", "acme/rec-3", "Rust", 320L, "CODE_PROJECT", "ANALYZED", insight("BACKEND", now, "radar-3", "s")),
                projectWithLang(4, "4", "acme/rec-4", "Go", 300L, "CODE_PROJECT", "ANALYZED", insight("BACKEND", now, "radar-3", "s")),
                projectWithLang(5, "5", "acme/rec-5", "TypeScript", 275L, "CODE_PROJECT", "ANALYZED", insight("FRONTEND", now, "radar-3", "s")),
                projectWithLang(6, "6", "acme/rec-sixth", "Python", 400L, "CODE_PROJECT", "ANALYZED", insight("AI_AGENT", now, "radar-3", "s")),
                projectWithLang(7, "13", "acme/burst-anchor", "Go", 2400L, "CODE_PROJECT", "NOT_ANALYZED", null)
        );

        var stats = TrendWindowAggregator.aggregate(d3, List.of(
                report(d3, "2026-12-06T02:00:00Z", day3Items),
                report(d2, "2026-12-05T02:00:00Z", day2Items),
                report(d1, "2026-12-04T02:00:00Z", day1Items)
        ));

        // 1. 爆发黑马：先收全部 3 个单日爆发仓（按 peakStarsAdded 降序：burst-anchor 2400 > burst-old-day 1800 > burst-doc-list 620），
        //    不足 5 项时补录未出现在多日展示前 5 的 2 日仓 rec-sixth（峰值日 d2=+950，非多日前 5），绝不重复收录 rec-1..rec-5。
        assertThat(stats.breakoutRepos()).extracting(TrendWindowStatsVO.BreakoutRepo::fullName)
                .containsExactly("acme/burst-anchor", "acme/burst-old-day", "acme/burst-doc-list", "acme/rec-sixth");
        var oldDayBurst = stats.breakoutRepos().get(1);
        assertThat(oldDayBurst.inAnchorDay()).isFalse();
        assertThat(oldDayBurst.peakDate()).isEqualTo(d1);
        assertThat(oldDayBurst.latestAppearedDate()).isEqualTo(d1);
        var recSixthBurst = stats.breakoutRepos().get(3);
        assertThat(recSixthBurst.appearanceDays()).isEqualTo(2);
        assertThat(recSixthBurst.peakDate()).isEqualTo(d2);
        assertThat(recSixthBurst.peakStarsAdded()).isEqualTo(950L);
        assertThat(recSixthBurst.latestAppearedDate()).isEqualTo(d3);

        // 2. 分类代表仓带 latestAppearedDate，支持非锚点日历史仓库全站内精读直达。
        var aiInfra = stats.categories().stream().filter(c -> "AI_INFRA".equals(c.category())).findFirst().orElseThrow();
        assertThat(aiInfra.sampleRepos().getFirst().latestAppearedDate()).isEqualTo(d1);
        assertThat(aiInfra.sampleRepos().getFirst().inAnchorDay()).isFalse();

        // 3. 编程语言风向：覆盖全部 9 个去重仓库（含 DOC_LIST 与未解读），大小写归一且未标注语言沉底至 null。
        assertThat(stats.windowSummary().uniqueRepoCount()).isEqualTo(9);
        assertThat(stats.languages()).hasSize(5);
        assertThat(stats.languages().getLast().language()).isNull();
        assertThat(stats.languages().getLast().windowUniqueCount()).isEqualTo(1);
        int sumUnique = stats.languages().stream().mapToInt(TrendWindowStatsVO.LanguageStat::windowUniqueCount).sum();
        assertThat(sumUnique).isEqualTo(9);
        var tsStat = stats.languages().stream().filter(l -> "TypeScript".equalsIgnoreCase(l.language())).findFirst().orElseThrow();
        assertThat(tsStat.windowUniqueCount()).isEqualTo(2);

        // 4. 换血率：d2 新面孔 3/7（rec-5、rec-sixth、burst-doc-list）+ d3 新面孔 1/7（burst-anchor）=> 4/14 = 0.2857。
        assertThat(stats.turnoverRate()).isEqualTo(0.2857);

        // 5. 单日窗口无相邻换代，换血率返回 null。
        var singleStats = TrendWindowAggregator.aggregate(d1, List.of(report(d1, "2026-12-04T02:00:00Z", day1Items)));
        assertThat(singleStats.turnoverRate()).isNull();
    }

    @Test void computesNonOverlappingPreviousWindowComparisonAndHidesWhenPriorInsufficient() {
        LocalDate anchor = LocalDate.of(2026, 12, 14);
        Instant now = Instant.parse("2026-12-14T02:00:00Z");

        // 本期 7 天（12-08..12-14）：每日 1 个 AI_AGENT 独立仓库 -> 共 7 个 AI_AGENT（100%）。
        List<TrendReportVO> currentWeek = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            LocalDate day = anchor.minusDays(i);
            currentWeek.add(report(day, day + "T02:00:00Z", List.of(
                    projectWithLang(1, String.valueOf(100 + i), "acme/cur-" + i, "Python", 300L + i * 10,
                            "CODE_PROJECT", "ANALYZED", insight("AI_AGENT", now, "radar-3", "s"))
            )));
        }

        // 上期仅 2 份有效更新（12-07、12-06）：不足 3 份，previousComparison 必须为 null（静默隐藏不造假趋势）。
        List<TrendReportVO> twoPrior = new ArrayList<>(currentWeek);
        twoPrior.add(report(LocalDate.of(2026, 12, 7), "2026-12-07T02:00:00Z", List.of(
                projectWithLang(1, "201", "acme/prev-1", "Go", 200L, "CODE_PROJECT", "ANALYZED", insight("DEVTOOLS", now, "radar-3", "s"))
        )));
        twoPrior.add(report(LocalDate.of(2026, 12, 6), "2026-12-06T02:00:00Z", List.of(
                projectWithLang(1, "202", "acme/prev-2", "Go", 210L, "CODE_PROJECT", "ANALYZED", insight("DEVTOOLS", now, "radar-3", "s"))
        )));
        var insufficientPrev = TrendWindowAggregator.aggregate(anchor, twoPrior);
        assertThat(insufficientPrev.previousComparison()).isNull();

        // 补足第 3 份上期有效更新（12-05，加上 12-04 的冻榜同 12-05 不虚增）：上期窗 12-05..12-07 与本期 12-08..12-14 严格零重叠！
        // 上期共 4 个独立仓：1 个 AI_AGENT（25%）+ 3 个 DEVTOOLS（75%）。
        List<TrendReportVO> threePrior = new ArrayList<>(twoPrior);
        threePrior.add(report(LocalDate.of(2026, 12, 5), "2026-12-05T02:00:00Z", List.of(
                projectWithLang(1, "203", "acme/prev-3", "Rust", 220L, "CODE_PROJECT", "ANALYZED", insight("AI_AGENT", now, "radar-3", "s")),
                projectWithLang(2, "204", "acme/prev-4", "Go", 180L, "CODE_PROJECT", "ANALYZED", insight("DEVTOOLS", now, "radar-3", "s"))
        )));
        var withPrev = TrendWindowAggregator.aggregate(anchor, threePrior);
        var prev = withPrev.previousComparison();
        assertThat(prev).isNotNull();
        assertThat(prev.windowStart()).isEqualTo(LocalDate.of(2026, 12, 5));
        assertThat(prev.windowEnd()).isEqualTo(LocalDate.of(2026, 12, 7));
        assertThat(prev.windowEnd()).isBefore(withPrev.windowStart());
        assertThat(prev.effectiveDays()).isEqualTo(3);
        assertThat(prev.uniqueRepoCount()).isEqualTo(4);
        assertThat(prev.uniqueRepoDelta()).isEqualTo(3);
        assertThat(prev.uniqueRepoDeltaRate()).isEqualTo(0.75);
        // 本期 AI_AGENT 占比 100%，上期 AI_AGENT 占比 25% -> 周环比 +0.7500（+75 个百分点）。
        var aiComp = prev.categoryComparisons().stream()
                .filter(c -> "AI_AGENT".equals(c.category())).findFirst().orElseThrow();
        assertThat(aiComp.previousUniqueCount()).isEqualTo(1);
        assertThat(aiComp.previousShare()).isEqualTo(0.25);
        assertThat(aiComp.shareDelta()).isEqualTo(0.75);
    }

    private static TrendProjectVO projectWithLang(int rank, String repoId, String fullName, String language,
                                                  Long starsAdded, String repoType, String insightStatus,
                                                  TrendInsightVO insight) {
        return new TrendProjectVO(rank, repoId, fullName, "https://github.com/" + fullName,
                "Example project", language, 1000L, starsAdded, 50L, "MIT", false,
                repoType, "HAS_LANGUAGE", "AVAILABLE", "AVAILABLE", insightStatus, insight);
    }

    private static TrendReportVO distinctReport(LocalDate date, int idSeed, long stars, Instant now) {
        return report(date, date + "T02:10:00Z", List.of(
                project(1, String.valueOf(idSeed), "acme/repo-" + idSeed, stars,
                        "CODE_PROJECT", "ANALYZED", insight("DEVTOOLS", now, "radar-3", "信号"))
        ));
    }

    private static TrendReportVO report(LocalDate date, String capturedAt, List<TrendProjectVO> items) {
        return new TrendReportVO(UUID.randomUUID().toString(), "DAILY", date, Instant.parse(capturedAt),
                Instant.parse(capturedAt).plusSeconds(30), GithubTrendingParser.SOURCE, false, items);
    }

    private static TrendProjectVO project(int rank, String repoId, String fullName, Long starsAdded,
                                          String repoType, String insightStatus, TrendInsightVO insight) {
        return new TrendProjectVO(rank, repoId, fullName, "https://github.com/" + fullName,
                "Example project", "TypeScript", 1000L, starsAdded, 50L, "MIT", false,
                repoType, "MANIFEST", repoId != null ? "AVAILABLE" : "UNAVAILABLE",
                insight != null ? "AVAILABLE" : "UNAVAILABLE", insightStatus, insight);
    }

    private static TrendInsightVO insight(String category, Instant analyzedAt, String rule, String signal) {
        return new TrendInsightVO(category, "用于测试的中文导语", "用于测试的具体场景说明。", null,
                List.of("测试机制亮点"), List.of(), List.of(), signal, analyzedAt, "a".repeat(40), "deepseek-flash", rule);
    }
}
