package com.polyethene.polyhouse.trend;

import com.polyethene.polyhouse.config.TrendAiProperties;
import com.polyethene.polyhouse.config.TrendBriefingProperties;
import com.polyethene.polyhouse.config.TrendJobProperties;
import com.polyethene.polyhouse.config.TrendProperties;
import com.polyethene.polyhouse.config.TrendScheduleProperties;
import com.polyethene.polyhouse.mapper.TrendJobMapper;
import com.polyethene.polyhouse.mapper.TrendScheduleMapper;
import com.polyethene.polyhouse.model.entity.TrendBriefingRecord;
import com.polyethene.polyhouse.model.entity.TrendCollection;
import com.polyethene.polyhouse.model.entity.TrendJobRecord;
import com.polyethene.polyhouse.model.entity.TrendJobSlot;
import com.polyethene.polyhouse.model.entity.TrendScheduleRecord;
import com.polyethene.polyhouse.model.vo.TrendBriefingContentVO;
import com.polyethene.polyhouse.model.vo.TrendReportVO;
import com.polyethene.polyhouse.service.TrendAiService;
import com.polyethene.polyhouse.service.TrendArchiveService;
import com.polyethene.polyhouse.service.TrendBriefingLedger;
import com.polyethene.polyhouse.service.TrendBriefingService;
import com.polyethene.polyhouse.service.TrendJobRunner;
import com.polyethene.polyhouse.service.TrendJobStore;
import com.polyethene.polyhouse.service.TrendReportService;
import com.polyethene.polyhouse.service.trend.DeepSeekGateway;
import com.polyethene.polyhouse.service.trend.GithubTrendClient;
import com.polyethene.polyhouse.service.trend.TrendBriefingCodec;
import com.polyethene.polyhouse.service.trend.TrendBriefingInputBuilder;
import com.polyethene.polyhouse.service.trend.TrendOwnerAuthorization;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 覆盖闭环 2 核心契约：每日自动日报后顺路生成 7 日简报的独立开关与故障隔离、同指纹零费用跳过，以及发布台今日受理状态推导。
 */
class TrendAutomationTest {
    private static final String JOB_ID = "11111111-2222-4333-8444-555555555555";
    private static final LocalDate ANCHOR = LocalDate.of(2026, 11, 26);

    @Test
    void scheduledJobTriggersBriefingOnlyWhenAutoEnabledAndIsolatesBriefingFailure() throws Exception {
        // 1. 自动简报开启 + 系统定时任务：简报抛出异常时，已发布日报绝不被标记失败。
        var store = mock(TrendJobStore.class);
        var source = mock(GithubTrendClient.class);
        var ai = mock(TrendAiService.class);
        var reports = mock(TrendReportService.class);
        var briefings = mock(TrendBriefingService.class);

        var scheduledJob = jobRecord(null, "RUNNING", "COLLECTING", null);
        var report = TrendFixture.report();
        var collection = new TrendCollection(report.capturedAt(), List.of());
        var done = new CountDownLatch(1);

        when(store.claim()).thenReturn(scheduledJob).thenReturn(null);
        when(reports.missingInsightIds()).thenReturn(Set.of());
        when(source.collect(any(), any())).thenReturn(collection);
        when(ai.enrich(eq(JOB_ID), eq(collection), any())).thenReturn(collection);
        when(store.publish(scheduledJob, collection)).thenReturn(report);
        when(briefings.generateForScheduled(report.periodKey())).thenAnswer(invocation -> {
            done.countDown();
            throw new IllegalStateException("briefing upstream boom");
        });

        var runner = new TrendJobRunner(store, source, ai, reports, briefings,
                new TrendProperties(true, null), new TrendJobProperties(true), new TrendBriefingProperties(true));
        try {
            runner.wake();
            assertThat(done.await(5, TimeUnit.SECONDS)).isTrue();
            // 等工作线程走完 finally 清理后验证从未调用 store.fail。
            verify(store).publish(scheduledJob, collection);
            verify(briefings).generateForScheduled(report.periodKey());
            verify(store, never()).fail(any(), any(Boolean.class));
        } finally {
            runner.close();
        }
    }

    @ParameterizedTest(name = "不触发自动简报的场景：{0}")
    @MethodSource("skipBriefingCases")
    void doesNotTriggerBriefingWhenSwitchOffOrManualJob(String scenario, Long actorId, boolean autoEnabled) throws Exception {
        var store = mock(TrendJobStore.class);
        var source = mock(GithubTrendClient.class);
        var ai = mock(TrendAiService.class);
        var reports = mock(TrendReportService.class);
        var briefings = mock(TrendBriefingService.class);

        var job = jobRecord(actorId, "RUNNING", "COLLECTING", null);
        var report = TrendFixture.report();
        var collection = new TrendCollection(report.capturedAt(), List.of());
        var published = new CountDownLatch(1);

        when(store.claim()).thenReturn(job).thenReturn(null);
        when(reports.missingInsightIds()).thenReturn(Set.of());
        when(source.collect(any(), any())).thenReturn(collection);
        when(ai.enrich(eq(JOB_ID), eq(collection), any())).thenReturn(collection);
        when(store.publish(job, collection)).thenAnswer(invocation -> {
            published.countDown();
            return report;
        });

        var runner = new TrendJobRunner(store, source, ai, reports, briefings,
                new TrendProperties(true, null), new TrendJobProperties(true), new TrendBriefingProperties(autoEnabled));
        try {
            runner.wake();
            assertThat(published.await(5, TimeUnit.SECONDS)).isTrue();
            verifyNoInteractions(briefings);
        } finally {
            runner.close();
        }
    }

    static Stream<Arguments> skipBriefingCases() {
        return Stream.of(
                Arguments.of("自动简报开关关闭（系统任务）", null, false),
                Arguments.of("屋主手动任务（即使自动简报开启）", 42L, true)
        );
    }

    @Test
    void scheduledBriefingReusesSameFingerprintWithZeroCostAndSkipsWhenIneligible() {
        var reports = mock(TrendReportService.class);
        var ledger = mock(TrendBriefingLedger.class);
        var codec = new TrendBriefingCodec(TrendFixture.json());
        var gateway = mock(DeepSeekGateway.class);
        var owners = mock(TrendOwnerAuthorization.class);
        var txManager = mock(PlatformTransactionManager.class);
        var ai = new TrendAiProperties(true, "sk-test-1234567890", "deepseek-flash", BigDecimal.valueOf(2), BigDecimal.valueOf(8), 10_000_000L, false, "low");
        var service = new TrendBriefingService(reports, ledger, codec, gateway, owners,
                new TrendProperties(true, null), ai, Clock.fixed(Instant.parse("2026-11-26T00:10:00Z"), ZoneOffset.UTC), txManager);

        // 1. 样本不足（仅 1 天）直接零费用跳过，不访问账本和模型网关。
        var singleDay = TrendFixture.report();
        when(reports.windowSnapshot(singleDay.periodKey().toString()))
                .thenReturn(new TrendReportService.WindowSnapshot(singleDay.periodKey(), List.of(singleDay)));
        assertThat(service.generateForScheduled(singleDay.periodKey())).isEqualTo("SKIPPED_INELIGIBLE");
        verifyNoInteractions(ledger, gateway);

        // 2. 样本达标且同指纹已有有效简报 -> 零费用 REUSED，绝不调用模型网关。
        var multiDayReports = eligibleThreeDayReports();
        var input = TrendBriefingInputBuilder.build(ANCHOR, multiDayReports);
        assertThat(input.eligible()).isTrue();
        var cachedContent = new TrendBriefingContentVO(
                "本地代理编排与开发工具成为本周集中方向",
                "本期观察覆盖 3 天日榜并缺采 4 天，属于有限样本观察。已分类项目中代理工具与开发辅助占比居前，整体仍偏早期形态，需继续观察团队真实落地反馈。",
                List.of(
                        new TrendBriefingContentVO.Theme("终端编码助手的插件化封装", "CONCENTRATION",
                                "多款上榜仓库把大模型编码能力收进本地 CLI（命令行工具），通过统一配置接入代码搜索与补丁生成。不同项目在权限隔离与上下文裁剪上路径分化，大规模仓库的稳定性尚缺公开压测。",
                                List.of("org/repo-1", "org/repo-2")),
                        new TrendBriefingContentVO.Theme("提交前离线配置校验工具回暖", "RECURRING",
                                "围绕微服务配置与流水线检查的工具连续上榜，共同目标是在提交代码前暴露格式与字段错误，减少等待远程构建的耗时。各方案在规则声明方式上有所差异，但对复杂业务语义覆盖有限。",
                                List.of("org/repo-3", "org/repo-4"))
                ),
                List.of("本期仅覆盖 3 天日榜，属于有限样本，分类占比不宜直接等同全周趋势。"));
        var saved = new TrendBriefingRecord(
                ANCHOR, ANCHOR.minusDays(6), ANCHOR, 3, "LIMITED",
                input.sourceFingerprint(), ai.model(), TrendBriefingCodec.RULE, null,
                codec.encode(cachedContent), LocalDateTime.of(2026, 11, 26, 0, 5));
        when(reports.windowSnapshot(ANCHOR.toString()))
                .thenReturn(new TrendReportService.WindowSnapshot(ANCHOR, multiDayReports));
        when(ledger.briefing(ANCHOR)).thenReturn(saved);

        assertThat(service.generateForScheduled(ANCHOR)).isEqualTo("REUSED");
        verifyNoInteractions(gateway);
    }

    @ParameterizedTest(name = "发布台今日自动受理状态推导：{0}")
    @MethodSource("scheduleStatusCases")
    void derivesTodayScheduleStatusDeterministically(
            String scenario,
            boolean scheduleEnabled,
            boolean catchUpToday,
            LocalDateTime utcNow,
            boolean todayPublished,
            List<TrendScheduleRecord> attempts,
            List<TrendJobRecord> recentJobs,
            String expectedStatus) {
        var jobMapper = mock(TrendJobMapper.class);
        var scheduleMapper = mock(TrendScheduleMapper.class);
        var owners = mock(TrendOwnerAuthorization.class);
        var archive = mock(TrendArchiveService.class);
        var txManager = mock(PlatformTransactionManager.class);
        when(txManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        when(jobMapper.now()).thenReturn(utcNow);
        when(jobMapper.recent(5)).thenReturn(recentJobs);
        when(scheduleMapper.published(ANCHOR)).thenReturn(todayPublished);
        when(scheduleMapper.byDay(ANCHOR)).thenReturn(attempts);

        var store = new TrendJobStore(
                jobMapper, owners, archive,
                new TrendProperties(true, null),
                new TrendJobProperties(true),
                new TrendAiProperties(false, "", "deepseek-flash", BigDecimal.valueOf(2), BigDecimal.valueOf(8), 10_000_000L, false, "low"),
                txManager,
                new TrendScheduleProperties(scheduleEnabled, "06:30", 45, catchUpToday),
                scheduleMapper,
                new TrendBriefingProperties(true));

        var status = store.scheduleStatus();
        assertThat(status.todayDate()).isEqualTo(ANCHOR);
        assertThat(status.todayStatus()).isEqualTo(expectedStatus);
        assertThat(status.catchUpToday()).isEqualTo(scheduleEnabled && catchUpToday);
        assertThat(status.briefingAutoEnabled()).isEqualTo(scheduleEnabled);
        assertThat(status.recentJobs()).hasSize(recentJobs.size());
        assertThat(status.recentJobs()).allSatisfy(item -> assertThat(item.summary()).isNull());
        verifyNoInteractions(archive);
        if (!scheduleEnabled) {
            verify(scheduleMapper, never()).byDay(any());
        }
    }

    static Stream<Arguments> scheduleStatusCases() {
        // 北京时间 06:00 = UTC 前一日 22:00；北京时间 06:35 = UTC 前一日 22:35；北京时间 07:00 = UTC 前一日 23:00；北京时间 08:00 = UTC 当日 00:00；北京时间 14:30 = UTC 当日 06:30
        var bj0600 = LocalDateTime.of(2026, 11, 25, 22, 0);
        var bj0635 = LocalDateTime.of(2026, 11, 25, 22, 35);
        var bj0700 = LocalDateTime.of(2026, 11, 25, 23, 0);
        var bj0800 = LocalDateTime.of(2026, 11, 26, 0, 0);
        var bj1430 = LocalDateTime.of(2026, 11, 26, 6, 30);
        var bj2330 = LocalDateTime.of(2026, 11, 26, 15, 30);
        var attempt0 = new TrendScheduleRecord(ANCHOR, 0, JOB_ID, bj0600);
        var attempt0Late = new TrendScheduleRecord(ANCHOR, 0, JOB_ID, bj2330);
        var attempt1 = new TrendScheduleRecord(ANCHOR, 1, "22222222-2222-4333-8444-555555555555", bj1430);
        var publishedAutoJob = jobRecord(null, "SUCCEEDED", "DONE", "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee");
        var failedCollectingJob = jobRecord(null, "FAILED", "COLLECTING", null);
        var lateFailedCollectingJob = failedCollectingJobAt(bj2330, bj2330.plusMinutes(1));
        var runningAutoJob = jobRecord(null, "RUNNING", "ANALYZING", null);

        return Stream.of(
                Arguments.of("定时开关关闭时返回 DISABLED 且不读 014 表", false, false, bj0600, false, List.of(), List.of(), "DISABLED"),
                Arguments.of("定时总闸关闭但误开补采仍返回 DISABLED 且 catchUpToday 为 false", false, true, bj1430, false, List.of(), List.of(), "DISABLED"),
                Arguments.of("窄窗口模式下窗口前无尝试返回 WAITING_WINDOW", true, false, bj0600, false, List.of(), List.of(), "WAITING_WINDOW"),
                Arguments.of("今日自动任务运行中返回 RUNNING", true, false, bj0600, false, List.of(attempt0), List.of(runningAutoJob), "RUNNING"),
                Arguments.of("今日自动发布成功返回 PUBLISHED_AUTO", true, true, bj0700, true, List.of(attempt0), List.of(publishedAutoJob), "PUBLISHED_AUTO"),
                Arguments.of("今日已由屋主手动发布返回 PUBLISHED_MANUAL", true, true, bj1430, true, List.of(), List.of(), "PUBLISHED_MANUAL"),
                Arguments.of("窄窗口模式下首次采集失败且未过补偿窗口返回 RETRY_PENDING", true, false, bj0700, false, List.of(attempt0), List.of(failedCollectingJob), "RETRY_PENDING"),
                Arguments.of("窄窗口模式下已过今日采集窗口且无尝试返回 MISSED_WINDOW", true, false, bj0800, false, List.of(), List.of(), "MISSED_WINDOW"),
                Arguments.of("补采模式下未达 dailyTime 返回 WAITING_WINDOW", true, true, bj0600, false, List.of(), List.of(), "WAITING_WINDOW"),
                Arguments.of("补采模式下命中首次窗口内返回 WAITING_WINDOW", true, true, bj0635, false, List.of(), List.of(), "WAITING_WINDOW"),
                Arguments.of("补采模式下过窄窗口无尝试无日报返回 CATCH_UP_PENDING（绝不误显 MISSED_WINDOW）", true, true, bj1430, false, List.of(), List.of(), "CATCH_UP_PENDING"),
                Arguments.of("补采模式下首次抓取失败且同日可延迟补偿返回 RETRY_PENDING", true, true, bj1430, false, List.of(attempt0), List.of(failedCollectingJob), "RETRY_PENDING"),
                Arguments.of("补采模式下深夜首次失败加延迟将跨次日无法补偿返回 FAILED", true, true, bj2330.plusMinutes(5), false, List.of(attempt0Late), List.of(lateFailedCollectingJob), "FAILED"),
                Arguments.of("补采模式下两次尝试均已失败不再等待补偿返回 FAILED", true, true, bj1430.plusMinutes(10), false, List.of(attempt0, attempt1), List.of(failedCollectingJob), "FAILED")
        );
    }

    @ParameterizedTest(name = "过点自动补采开关与防重/急停/补偿契约：{0}")
    @MethodSource("catchUpScheduleDueCases")
    void admitsScheduleDueAccordingToCatchUpSwitchAndSafetyGuards(
            String scenario,
            boolean catchUpToday,
            LocalDateTime utcNow,
            boolean paused,
            boolean published,
            boolean activeTaskRunning,
            boolean withinCooldown,
            TrendScheduleRecord firstAttempt,
            TrendJobRecord firstJob,
            TrendScheduleRecord retryAttempt,
            boolean hasPendingFees,
            Integer expectedAttempt) {
        var jobMapper = mock(TrendJobMapper.class);
        var scheduleMapper = mock(TrendScheduleMapper.class);
        var owners = mock(TrendOwnerAuthorization.class);
        var archive = mock(TrendArchiveService.class);
        var txManager = mock(PlatformTransactionManager.class);
        when(txManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        when(jobMapper.now()).thenReturn(utcNow);
        var activeId = activeTaskRunning ? "99999999-2222-4333-8444-555555555555" : null;
        var lastAcceptedAt = withinCooldown ? utcNow.minusSeconds(30) : utcNow.minusSeconds(120);
        when(jobMapper.lockSlot()).thenReturn(new TrendJobSlot(activeId, 5L, lastAcceptedAt));
        if (activeTaskRunning) {
            when(jobMapper.lockJob(activeId)).thenReturn(new TrendJobRecord(
                    activeId, null, null, false, 5L, "RUNNING", "COLLECTING",
                    utcNow.minusMinutes(1), utcNow.minusMinutes(1), null,
                    utcNow.plusMinutes(2), utcNow.plusMinutes(29), null, null));
        }
        when(jobMapper.isSchedulePaused()).thenReturn(paused);
        when(jobMapper.hasPendingFees()).thenReturn(hasPendingFees);
        when(jobMapper.count()).thenReturn(10L);
        when(jobMapper.insert(any())).thenReturn(1);
        when(jobMapper.occupy(any(), eq(6L), eq(utcNow))).thenReturn(1);

        when(scheduleMapper.published(ANCHOR)).thenReturn(published);
        when(scheduleMapper.lockAttempt(ANCHOR, 0)).thenReturn(firstAttempt);
        when(scheduleMapper.lockAttempt(ANCHOR, 1)).thenReturn(retryAttempt);
        if (firstAttempt != null && firstJob != null) {
            when(jobMapper.lockJob(firstAttempt.jobId())).thenReturn(firstJob);
        }
        when(scheduleMapper.insert(any())).thenReturn(1);

        var store = new TrendJobStore(
                jobMapper, owners, archive,
                new TrendProperties(true, null),
                new TrendJobProperties(true),
                new TrendAiProperties(false, "", "deepseek-flash", BigDecimal.valueOf(2), BigDecimal.valueOf(8), 10_000_000L, false, "low"),
                txManager,
                new TrendScheduleProperties(true, "06:30", 45, catchUpToday),
                scheduleMapper,
                new TrendBriefingProperties(true));

        var admitted = store.scheduleDue();
        if (expectedAttempt == null) {
            assertThat(admitted).isNull();
            verify(jobMapper, never()).insert(any());
            verify(scheduleMapper, never()).insert(any());
        } else {
            assertThat(admitted).isNotNull();
            assertThat(admitted.actorId()).isNull();
            assertThat(admitted.credentialVersion()).isNull();
            var captor = ArgumentCaptor.forClass(TrendScheduleRecord.class);
            verify(scheduleMapper).insert(captor.capture());
            assertThat(captor.getValue().periodDate()).isEqualTo(ANCHOR);
            assertThat(captor.getValue().attempt()).isEqualTo(expectedAttempt);
            assertThat(captor.getValue().jobId()).isEqualTo(admitted.id());
        }
    }

    static Stream<Arguments> catchUpScheduleDueCases() {
        // ANCHOR = 2026-11-26（北京时间）
        var bj0629 = LocalDateTime.of(2026, 11, 25, 22, 29);
        var bj0630 = LocalDateTime.of(2026, 11, 25, 22, 30);
        var bj0640 = LocalDateTime.of(2026, 11, 25, 22, 40);
        var bj0710 = LocalDateTime.of(2026, 11, 25, 23, 10);
        var bj0718 = LocalDateTime.of(2026, 11, 25, 23, 18);
        var bj0730 = LocalDateTime.of(2026, 11, 25, 23, 30);
        var bj1015 = LocalDateTime.of(2026, 11, 26, 2, 15);
        var bj1045 = LocalDateTime.of(2026, 11, 26, 2, 45);
        var bj1101 = LocalDateTime.of(2026, 11, 26, 3, 1);
        var bj1430 = LocalDateTime.of(2026, 11, 26, 6, 30);
        var bj2359 = LocalDateTime.of(2026, 11, 26, 15, 59);

        var attempt0 = new TrendScheduleRecord(ANCHOR, 0, JOB_ID, bj0630);
        var attempt0Late = new TrendScheduleRecord(ANCHOR, 0, JOB_ID, bj1015);
        var attempt1 = new TrendScheduleRecord(ANCHOR, 1, "22222222-2222-4333-8444-555555555555", bj0718);
        var failedCollecting = failedCollectingJobAt(bj0630, bj0630.plusMinutes(2));
        var failedCollectingLate = failedCollectingJobAt(bj1015, bj1015.plusMinutes(1));
        var failedAnalyzing = jobRecord(null, "FAILED", "ANALYZING", null);
        var succeededJob = jobRecord(null, "SUCCEEDED", "DONE", "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee");

        return Stream.of(
                // 1. 默认关闭（catchUpToday=false）：100% 保持原 10 分钟窄窗口与补偿行为不变
                Arguments.of("关闭补采-06:29 窗口前不受理", false, bj0629, false, false, false, false, null, null, null, false, null),
                Arguments.of("关闭补采-06:30 首次窗口受理 attempt=0", false, bj0630, false, false, false, false, null, null, null, false, 0),
                Arguments.of("关闭补采-06:40 错过窄窗口绝不补采", false, bj0640, false, false, false, false, null, null, null, false, null),
                Arguments.of("关闭补采-07:18 补偿窗口但无首次尝试绝不补采", false, bj0718, false, false, false, false, null, null, null, false, null),
                Arguments.of("关闭补采-07:18 首次 FAILED/COLLECTING 且无待核对费用允许补偿 attempt=1", false, bj0718, false, false, false, false, attempt0, failedCollecting, null, false, 1),
                Arguments.of("关闭补采-07:30 首次失败但已过固定 10 分钟补偿窗不再补跑", false, bj0730, false, false, false, false, attempt0, failedCollecting, null, false, null),
                Arguments.of("关闭补采-14:30 下午窗口外绝不补采", false, bj1430, false, false, false, false, null, null, null, false, null),

                // 2. 开启补采（catchUpToday=true）：达 dailyTime 后无日报无尝试可补采首次，同日绝不重采；首次 COLLECTING 失败满 retryDelayMinutes 允许唯一一次延迟补偿
                Arguments.of("开启补采-06:29 未达 dailyTime 绝不提前受理", true, bj0629, false, false, false, false, null, null, null, false, null),
                Arguments.of("开启补采-06:30 准点受理 attempt=0", true, bj0630, false, false, false, false, null, null, null, false, 0),
                Arguments.of("开启补采-06:40 刚过窄窗口可补采 attempt=0", true, bj0640, false, false, false, false, null, null, null, false, 0),
                Arguments.of("开启补采-07:18 恰逢补偿时段但无首次尝试应补采 attempt=0（不误拒）", true, bj0718, false, false, false, false, null, null, null, false, 0),
                Arguments.of("开启补采-14:30 下午开机补采当日 attempt=0", true, bj1430, false, false, false, false, null, null, null, false, 0),
                Arguments.of("开启补采-23:59 深夜开机补采当日 attempt=0", true, bj2359, false, false, false, false, null, null, null, false, 0),
                Arguments.of("开启补采-14:30 当日已有首次成功记录绝不重复受理", true, bj1430, false, false, false, false, attempt0, succeededJob, null, false, null),
                Arguments.of("开启补采-14:30 当日已有公开日报自动跳过", true, bj1430, false, true, false, false, null, null, null, false, null),
                Arguments.of("开启补采-14:30 屋主已按急停开关拦截补采", true, bj1430, true, false, false, false, null, null, null, false, null),
                Arguments.of("开启补采-14:30 存在未过期活动任务拦截补采", true, bj1430, false, false, true, false, null, null, null, false, null),
                Arguments.of("开启补采-14:30 处于 60 秒冷却期内拦截补采", true, bj1430, false, false, false, true, null, null, null, false, null),
                Arguments.of("开启补采-07:10 首次失败未满 45 分钟不提前重试", true, bj0710, false, false, false, false, attempt0, failedCollecting, null, false, null),
                Arguments.of("开启补采-07:18 首次 FAILED/COLLECTING 且满 45 分钟允许唯一补偿 attempt=1", true, bj0718, false, false, false, false, attempt0, failedCollecting, null, false, 1),
                Arguments.of("开启补采-10:45 日间补采首次失败未满 45 分钟暂不重试", true, bj1045, false, false, false, false, attempt0Late, failedCollectingLate, null, false, null),
                Arguments.of("开启补采-11:01 日间补采首次失败满 45 分钟允许唯一补偿 attempt=1", true, bj1101, false, false, false, false, attempt0Late, failedCollectingLate, null, false, 1),
                Arguments.of("开启补采-14:30 首次已进入 ANALYZING 即使满 45 分钟也绝不补偿", true, bj1430, false, false, false, false, attempt0, failedAnalyzing, null, false, null),
                Arguments.of("开启补采-14:30 存在待核对费用拒绝自动补偿", true, bj1430, false, false, false, false, attempt0, failedCollecting, null, true, null),
                Arguments.of("开启补采-14:30 已完成补偿 attempt=1 绝不产生第三次", true, bj1430, false, false, false, false, attempt0, failedCollecting, attempt1, false, null)
        );
    }

    @ParameterizedTest(name = "90 分钟晨间宽窗口契约（06:30~07:59）：{0}")
    @MethodSource("wideMorningWindowCases")
    void admitsFirstAndRetryWithinNinetyMinuteMorningWindowAndClosesAtEight(
            String scenario,
            LocalDateTime utcNow,
            TrendScheduleRecord firstAttempt,
            TrendJobRecord firstJob,
            Integer expectedAttempt,
            String expectedBeforeStatus) {
        var jobMapper = mock(TrendJobMapper.class);
        var scheduleMapper = mock(TrendScheduleMapper.class);
        var txManager = mock(PlatformTransactionManager.class);
        when(txManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        when(jobMapper.now()).thenReturn(utcNow);
        when(jobMapper.lockSlot()).thenReturn(new TrendJobSlot(null, 5L, utcNow.minusMinutes(5)));
        when(jobMapper.isSchedulePaused()).thenReturn(false);
        when(jobMapper.hasPendingFees()).thenReturn(false);
        when(jobMapper.count()).thenReturn(10L);
        when(jobMapper.insert(any())).thenReturn(1);
        when(jobMapper.occupy(any(), eq(6L), eq(utcNow))).thenReturn(1);
        when(jobMapper.recent(5)).thenReturn(firstJob == null ? List.of() : List.of(firstJob));

        when(scheduleMapper.published(ANCHOR)).thenReturn(false);
        when(scheduleMapper.byDay(ANCHOR)).thenReturn(firstAttempt == null ? List.of() : List.of(firstAttempt));
        when(scheduleMapper.lockAttempt(ANCHOR, 0)).thenReturn(firstAttempt);
        when(scheduleMapper.lockAttempt(ANCHOR, 1)).thenReturn(null);
        if (firstAttempt != null && firstJob != null) {
            when(jobMapper.lockJob(firstAttempt.jobId())).thenReturn(firstJob);
        }
        when(scheduleMapper.insert(any())).thenReturn(1);

        var store = new TrendJobStore(
                jobMapper, mock(TrendOwnerAuthorization.class), mock(TrendArchiveService.class),
                new TrendProperties(true, null), new TrendJobProperties(true),
                new TrendAiProperties(false, "", "deepseek-flash", BigDecimal.valueOf(2), BigDecimal.valueOf(8), 10_000_000L, false, "low"),
                txManager,
                new TrendScheduleProperties(true, "06:30", 45, false, 90),
                scheduleMapper, new TrendBriefingProperties(true));

        assertThat(store.scheduleStatus().todayStatus()).isEqualTo(expectedBeforeStatus);
        var admitted = store.scheduleDue();
        if (expectedAttempt == null) {
            assertThat(admitted).isNull();
            verify(scheduleMapper, never()).insert(any());
        } else {
            assertThat(admitted).isNotNull();
            var captor = ArgumentCaptor.forClass(TrendScheduleRecord.class);
            verify(scheduleMapper).insert(captor.capture());
            assertThat(captor.getValue().attempt()).isEqualTo(expectedAttempt);
        }
    }

    static Stream<Arguments> wideMorningWindowCases() {
        var bj0629 = LocalDateTime.of(2026, 11, 25, 22, 29);
        var bj0645 = LocalDateTime.of(2026, 11, 25, 22, 45);
        var bj0718 = LocalDateTime.of(2026, 11, 25, 23, 18);
        var bj0759 = LocalDateTime.of(2026, 11, 25, 23, 59);
        var bj0800 = LocalDateTime.of(2026, 11, 26, 0, 0);
        var attempt0 = new TrendScheduleRecord(ANCHOR, 0, JOB_ID, LocalDateTime.of(2026, 11, 25, 22, 30));
        var failedCollecting = jobRecord(null, "FAILED", "COLLECTING", null);
        return Stream.of(
                Arguments.of("06:29 窗口前等待且不提前受理", bj0629, null, null, null, "WAITING_WINDOW"),
                Arguments.of("06:45 抵御 GitHub Cron 延迟仍受理首次 attempt=0", bj0645, null, null, 0, "WAITING_WINDOW"),
                Arguments.of("07:18 落入补偿时段但无首次尝试，仍优先受理首次 attempt=0", bj0718, null, null, 0, "WAITING_WINDOW"),
                Arguments.of("07:18 已有首次抓取失败尝试，正常受理唯一补偿 attempt=1", bj0718, attempt0, failedCollecting, 1, "RETRY_PENDING"),
                Arguments.of("07:59 晨间窗口最后一分钟仍受理首次 attempt=0", bj0759, null, null, 0, "WAITING_WINDOW"),
                Arguments.of("07:59 已有首次失败尝试且已过补偿窗口，不再无限重试", bj0759, attempt0, failedCollecting, null, "FAILED"),
                Arguments.of("08:00 满 90 分钟立即收口拒采并转为 MISSED_WINDOW", bj0800, null, null, null, "MISSED_WINDOW")
        );
    }

    @Test
    void catchUpRejectsAdmissionWhenClockCrossesMidnightWhileWaitingForSlot() {
        var jobMapper = mock(TrendJobMapper.class);
        var scheduleMapper = mock(TrendScheduleMapper.class);
        var owners = mock(TrendOwnerAuthorization.class);
        var archive = mock(TrendArchiveService.class);
        var txManager = mock(PlatformTransactionManager.class);
        when(txManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        // 锁槽前北京时间 23:59:59，拿到槽锁后已跨入次日 00:00:01（未达次日 06:30）
        when(jobMapper.now()).thenReturn(
                LocalDateTime.of(2026, 11, 26, 15, 59, 59),
                LocalDateTime.of(2026, 11, 26, 16, 0, 1));
        when(jobMapper.lockSlot()).thenReturn(new TrendJobSlot(null, 5L, null));

        var store = new TrendJobStore(
                jobMapper, owners, archive,
                new TrendProperties(true, null),
                new TrendJobProperties(true),
                new TrendAiProperties(false, "", "deepseek-flash", BigDecimal.valueOf(2), BigDecimal.valueOf(8), 10_000_000L, false, "low"),
                txManager,
                new TrendScheduleProperties(true, "06:30", 45, true),
                scheduleMapper,
                new TrendBriefingProperties(true));

        assertThat(store.scheduleDue()).isNull();
        verify(jobMapper, never()).insert(any());
        verify(scheduleMapper, never()).insert(any());
    }

    @Test
    void scheduleKillSwitchReportsPausedAndRefusesToggleWhenServerScheduleDisabled() {
        var jobMapper = mock(TrendJobMapper.class);
        var scheduleMapper = mock(TrendScheduleMapper.class);
        var owners = mock(TrendOwnerAuthorization.class);
        var archive = mock(TrendArchiveService.class);
        var txManager = mock(PlatformTransactionManager.class);
        when(txManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        when(jobMapper.now()).thenReturn(LocalDateTime.of(2026, 11, 25, 22, 0));
        when(jobMapper.recent(5)).thenReturn(List.of());
        when(jobMapper.isSchedulePaused()).thenReturn(true);
        when(scheduleMapper.published(ANCHOR)).thenReturn(false);
        when(scheduleMapper.byDay(ANCHOR)).thenReturn(List.of());

        var enabledStore = new TrendJobStore(
                jobMapper, owners, archive,
                new TrendProperties(true, null), new TrendJobProperties(true),
                new TrendAiProperties(false, "", "deepseek-flash", BigDecimal.valueOf(2), BigDecimal.valueOf(8), 10_000_000L, false, "low"),
                txManager, new TrendScheduleProperties(true, "06:30", 45), scheduleMapper, new TrendBriefingProperties(true));
        var pausedView = enabledStore.scheduleStatus();
        assertThat(pausedView.schedulePaused()).isTrue();
        assertThat(pausedView.todayStatus()).isEqualTo("PAUSED");

        // 服务端总闸关闭时绝不允许通过急停接口越权操作。
        var disabledStore = new TrendJobStore(
                jobMapper, owners, archive,
                new TrendProperties(true, null), new TrendJobProperties(true),
                new TrendAiProperties(false, "", "deepseek-flash", BigDecimal.valueOf(2), BigDecimal.valueOf(8), 10_000_000L, false, "low"),
                txManager, new TrendScheduleProperties(false, "06:30", 45), scheduleMapper, new TrendBriefingProperties(true));
        assertThatThrownBy(() -> disabledStore.setSchedulePaused(true))
                .isInstanceOfSatisfying(com.polyethene.polyhouse.common.exception.BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(com.polyethene.polyhouse.common.constant.ErrorCode.CONFLICT));
    }

    @Test
    void checkScheduleDueSkipsSlotForUpdateLockWhenTodayAlreadyPublished() {
        var jobMapper = mock(TrendJobMapper.class);
        var scheduleMapper = mock(TrendScheduleMapper.class);
        var owners = mock(TrendOwnerAuthorization.class);
        var archive = mock(TrendArchiveService.class);
        var txManager = mock(PlatformTransactionManager.class);
        when(txManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        // 北京时间 2026-11-26 10:30（UTC 02:30），位于补采模式全天有效时段内。
        when(jobMapper.now()).thenReturn(LocalDateTime.of(2026, 11, 26, 2, 30));
        when(scheduleMapper.published(ANCHOR)).thenReturn(true);

        var store = new TrendJobStore(
                jobMapper, owners, archive,
                new TrendProperties(true, null), new TrendJobProperties(true),
                new TrendAiProperties(false, "", "deepseek-flash", BigDecimal.valueOf(2), BigDecimal.valueOf(8), 10_000_000L, false, "low"),
                txManager, new TrendScheduleProperties(true, "06:30", 45, true), scheduleMapper, new TrendBriefingProperties(true));

        var result = store.checkScheduleDue();
        assertThat(result.job()).isNull();
        assertThat(result.publishedDay()).isEqualTo(ANCHOR);
        // 确认当日已有公开日报后直接无锁返回，绝不对 tool_trend_job_slot 加 FOR UPDATE 行锁。
        verify(jobMapper, never()).lockSlot();
    }

    @Test
    void briefingPendingFeesBlockCompensationCleanupAndRetryPendingStatusWithUnmigratedFallback() {
        var utcNow = LocalDateTime.of(2026, 11, 26, 6, 30); // 北京 14:30
        var attempt0 = new TrendScheduleRecord(ANCHOR, 0, JOB_ID, LocalDateTime.of(2026, 11, 25, 22, 30));
        var failedCollecting = failedCollectingJobAt(LocalDateTime.of(2026, 11, 25, 22, 30), LocalDateTime.of(2026, 11, 25, 22, 32));

        // 1. 仅 7 日简报表存在 UNKNOWN/RESERVED 待核对费用：阻断自动补偿、阻断 90 天清理，且今日状态不误报 RETRY_PENDING。
        var jobMapper = mock(TrendJobMapper.class);
        var scheduleMapper = mock(TrendScheduleMapper.class);
        var txManager = mock(PlatformTransactionManager.class);
        when(txManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        when(jobMapper.now()).thenReturn(utcNow);
        when(jobMapper.lockSlot()).thenReturn(new TrendJobSlot(null, 5L, utcNow.minusMinutes(5)));
        when(jobMapper.isSchedulePaused()).thenReturn(false);
        when(jobMapper.hasPendingFees()).thenReturn(false);
        when(jobMapper.hasPendingBriefingFees()).thenReturn(true);
        when(jobMapper.recent(5)).thenReturn(List.of(failedCollecting));
        when(jobMapper.lockJob(JOB_ID)).thenReturn(failedCollecting);
        when(jobMapper.count()).thenReturn(10L);
        when(jobMapper.insert(any())).thenReturn(1);
        when(jobMapper.occupy(any(), eq(6L), eq(utcNow))).thenReturn(1);
        when(scheduleMapper.published(ANCHOR)).thenReturn(false);
        when(scheduleMapper.byDay(ANCHOR)).thenReturn(List.of(attempt0));
        when(scheduleMapper.lockAttempt(ANCHOR, 0)).thenReturn(attempt0);
        when(scheduleMapper.lockAttempt(ANCHOR, 1)).thenReturn(null);
        when(scheduleMapper.insert(any())).thenReturn(1);

        var store = new TrendJobStore(
                jobMapper, mock(TrendOwnerAuthorization.class), mock(TrendArchiveService.class),
                new TrendProperties(true, null), new TrendJobProperties(true),
                new TrendAiProperties(false, "", "deepseek-flash", BigDecimal.valueOf(2), BigDecimal.valueOf(8), 10_000_000L, false, "low"),
                txManager, new TrendScheduleProperties(true, "06:30", 45, true), scheduleMapper, new TrendBriefingProperties(true));

        assertThat(store.scheduleDue()).isNull();
        assertThat(store.scheduleStatus().todayStatus()).isEqualTo("FAILED");

        // 新受理首跑任务时，存在简报待核对费用也绝不能触发 90 天旧任务清理。
        when(scheduleMapper.lockAttempt(ANCHOR, 0)).thenReturn(null);
        assertThat(store.scheduleDue()).isNotNull();
        verify(jobMapper, never()).clean(any());

        // 2. 旧环境尚未迁移 tool_trend_briefing_request 表（抛 BadSqlGrammarException）：安全回退为 false，不破坏自动补偿与状态推导。
        when(jobMapper.hasPendingBriefingFees()).thenThrow(new org.springframework.jdbc.BadSqlGrammarException("briefing", "SELECT ...", new java.sql.SQLException("Table doesn't exist")));
        when(scheduleMapper.lockAttempt(ANCHOR, 0)).thenReturn(attempt0);
        assertThat(store.scheduleStatus().todayStatus()).isEqualTo("RETRY_PENDING");
        assertThat(store.scheduleDue()).isNotNull();
    }

    private static TrendJobRecord jobRecord(Long actorId, String state, String phase, String reportId) {
        var now = LocalDateTime.of(2026, 11, 25, 22, 30);
        return new TrendJobRecord(JOB_ID, actorId, actorId == null ? null : 1L, true, 1L,
                state, phase, now, now, reportId == null ? null : now.plusMinutes(1),
                now.plusMinutes(2), now.plusMinutes(30), reportId, null);
    }

    private static TrendJobRecord failedCollectingJobAt(LocalDateTime createdAt, LocalDateTime completedAt) {
        return new TrendJobRecord(JOB_ID, null, null, true, 1L,
                "FAILED", "COLLECTING", createdAt, createdAt, completedAt,
                createdAt.plusMinutes(2), createdAt.plusMinutes(30), null, "EXECUTION_FAILED");
    }

    private static List<TrendReportVO> eligibleThreeDayReports() {
        var now = Instant.parse("2026-11-26T00:00:00Z");
        var insight = new com.polyethene.polyhouse.model.vo.TrendInsightVO(
                "AI_AGENT", "定义", "痛点", null, List.of("亮点"), List.of("限制"), List.of("风险"),
                "风向信号", null, now, "sha", "deepseek-flash",
                com.polyethene.polyhouse.service.trend.TrendInsightCodec.RULE);
        return List.of(
                new TrendReportVO("00000000-0000-0000-0000-000000000026", "DAILY", ANCHOR, now, now,
                        "https://github.com/trending?since=daily", true, itemsForDay(insight, 220L, 5)),
                new TrendReportVO("00000000-0000-0000-0000-000000000025", "DAILY", ANCHOR.minusDays(1), now.minusSeconds(86400), now,
                        "https://github.com/trending?since=daily", true, itemsForDay(insight, 210L, 6)),
                new TrendReportVO("00000000-0000-0000-0000-000000000024", "DAILY", ANCHOR.minusDays(2), now.minusSeconds(172800), now,
                        "https://github.com/trending?since=daily", true, itemsForDay(insight, 200L, 7))
        );
    }

    private static List<com.polyethene.polyhouse.model.vo.TrendProjectVO> itemsForDay(
            com.polyethene.polyhouse.model.vo.TrendInsightVO insight, long starsAdded, int fifthRepoIndex) {
        return java.util.stream.IntStream.rangeClosed(1, 5)
                .mapToObj(rank -> {
                    int idx = rank == 5 ? fifthRepoIndex : rank;
                    return new com.polyethene.polyhouse.model.vo.TrendProjectVO(
                            rank, String.valueOf(100 + idx), "org/repo-" + idx, "https://github.com/org/repo-" + idx,
                            "desc", "Python", 1000L, starsAdded, 50L, "MIT", false, "CODE_PROJECT",
                            "HAS_LANGUAGE", "AVAILABLE", "AVAILABLE", "ANALYZED", insight);
                })
                .toList();
    }
}
