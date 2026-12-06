package com.polyethene.polyhouse.trend;

import com.polyethene.polyhouse.config.TrendBriefingProperties;
import com.polyethene.polyhouse.config.TrendJobProperties;
import com.polyethene.polyhouse.config.TrendProperties;
import com.polyethene.polyhouse.model.entity.TrendCollection;
import com.polyethene.polyhouse.model.entity.TrendJobRecord;
import com.polyethene.polyhouse.service.TrendAiService;
import com.polyethene.polyhouse.service.TrendBriefingService;
import com.polyethene.polyhouse.service.TrendJobRunner;
import com.polyethene.polyhouse.service.TrendJobStore;
import com.polyethene.polyhouse.service.TrendReportService;
import com.polyethene.polyhouse.service.trend.GithubTrendClient;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 验证星潮后台执行器在日报发布与自动简报串联之间的租约边界与急停联动：
 * 1) 日报发布释放数据库单槽后，心跳唤醒不得误杀同线程正在执行的 7 日自动简报；
 * 2) 屋主在日报执行期间开启急停开关时，发布完成后必须跳过付费自动简报。
 */
class TrendJobRunnerTest {

    @Test
    void scheduledBriefingAfterPublishIsNotInterruptedByHeartbeatPump() throws Exception {
        var store = mock(TrendJobStore.class);
        var source = mock(GithubTrendClient.class);
        var ai = mock(TrendAiService.class);
        var reports = mock(TrendReportService.class);
        var briefings = mock(TrendBriefingService.class);

        var job = scheduledJob();
        var collection = new TrendCollection(Instant.parse("2026-12-04T00:30:00Z"), List.of());
        var published = TrendFixture.report();
        LocalDate periodKey = published.periodKey();

        when(store.claim()).thenReturn(job, (TrendJobRecord) null);
        when(reports.missingInsightIds()).thenReturn(Set.of());
        when(source.collect(any(), any())).thenReturn(collection);
        when(ai.enrich(eq(job.id()), eq(collection), any())).thenReturn(collection);
        when(store.publish(job, collection)).thenReturn(published);
        when(store.isSchedulePaused()).thenReturn(false);

        var briefingEntered = new CountDownLatch(1);
        var releaseBriefing = new CountDownLatch(1);
        var briefingDone = new CountDownLatch(1);
        var interruptedDuringBriefing = new AtomicBoolean(false);
        when(briefings.generateForScheduled(periodKey)).thenAnswer(invocation -> {
            briefingEntered.countDown();
            try {
                assertThat(releaseBriefing.await(5, TimeUnit.SECONDS)).isTrue();
            } catch (InterruptedException interrupted) {
                interruptedDuringBriefing.set(true);
                Thread.currentThread().interrupt();
                throw new RuntimeException("interrupted", interrupted);
            } finally {
                briefingDone.countDown();
            }
            return "GENERATED";
        });

        var runner = new TrendJobRunner(store, source, ai, reports, briefings,
                new TrendProperties(true, null), new TrendJobProperties(true), new TrendBriefingProperties(true));
        try {
            runner.wake();
            assertThat(briefingEntered.await(5, TimeUnit.SECONDS)).isTrue();

            // 模拟 30 秒心跳线程或外部唤醒在自动简报等待 DeepSeek 期间触发 pump()：
            // 此时日报单槽已随 publish 释放，若错误调用 store.heartbeat() 会直接中断 worker 线程。
            runner.wake();
            // 再触发一次确保定时线程已完整跑完 pump() 回调。
            Thread.sleep(60);

            releaseBriefing.countDown();
            assertThat(briefingDone.await(5, TimeUnit.SECONDS)).isTrue();

            assertThat(interruptedDuringBriefing.get()).isFalse();
            verify(store, never()).heartbeat(any());
            verify(store, never()).fail(any(), anyBoolean());
            verify(briefings, times(1)).generateForScheduled(periodKey);
        } finally {
            runner.close();
        }
    }

    @Test
    void scheduledBriefingIsSkippedWhenSchedulePausedDuringExecution() throws Exception {
        var store = mock(TrendJobStore.class);
        var source = mock(GithubTrendClient.class);
        var ai = mock(TrendAiService.class);
        var reports = mock(TrendReportService.class);
        var briefings = mock(TrendBriefingService.class);

        var job = scheduledJob();
        var collection = new TrendCollection(Instant.parse("2026-12-04T00:30:00Z"), List.of());
        var published = TrendFixture.report();
        var pauseChecked = new CountDownLatch(1);

        when(store.claim()).thenReturn(job, (TrendJobRecord) null);
        when(reports.missingInsightIds()).thenReturn(Set.of());
        when(source.collect(any(), any())).thenReturn(collection);
        when(ai.enrich(eq(job.id()), eq(collection), any())).thenReturn(collection);
        when(store.publish(job, collection)).thenReturn(published);
        when(store.isSchedulePaused()).thenAnswer(invocation -> {
            pauseChecked.countDown();
            return true;
        });

        var runner = new TrendJobRunner(store, source, ai, reports, briefings,
                new TrendProperties(true, null), new TrendJobProperties(true), new TrendBriefingProperties(true));
        try {
            runner.wake();
            assertThat(pauseChecked.await(5, TimeUnit.SECONDS)).isTrue();
            verify(briefings, never()).generateForScheduled(any());
            verify(store, never()).fail(any(), anyBoolean());
        } finally {
            runner.close();
        }
    }

    @Test
    void defaultIntervalsUseThirtySecondHeartbeatAndFiveMinuteIdlePoll() {
        assertThat(TrendJobRunner.HEARTBEAT_INTERVAL).isEqualTo(Duration.ofSeconds(30));
        assertThat(TrendJobRunner.IDLE_POLL_INTERVAL).isEqualTo(Duration.ofMinutes(5));
        assertThatThrownBy(() -> new TrendJobRunner(
                mock(TrendJobStore.class), mock(GithubTrendClient.class), mock(TrendAiService.class),
                mock(TrendReportService.class), null, new TrendProperties(true, null),
                new TrendJobProperties(true), new TrendBriefingProperties(false),
                Duration.ZERO, Duration.ofMinutes(5)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TrendJobRunner(
                mock(TrendJobStore.class), mock(GithubTrendClient.class), mock(TrendAiService.class),
                mock(TrendReportService.class), null, new TrendProperties(true, null),
                new TrendJobProperties(true), new TrendBriefingProperties(false),
                Duration.ofSeconds(30), Duration.ofSeconds(-1)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void idlePollingBacksOffToIdleIntervalWhileWakeExecutesImmediatelyAndActiveJobKeepsHeartbeatInterval() throws Exception {
        var store = mock(TrendJobStore.class);
        var source = mock(GithubTrendClient.class);
        var ai = mock(TrendAiService.class);
        var reports = mock(TrendReportService.class);

        var job = scheduledJob();
        var collection = new TrendCollection(Instant.parse("2026-12-04T00:30:00Z"), List.of());
        var published = TrendFixture.report();

        var initialScanDone = new CountDownLatch(1);
        var claimCount = new AtomicInteger();
        var pendingJob = new AtomicReference<TrendJobRecord>();
        when(store.claim()).thenAnswer(invocation -> {
            claimCount.incrementAndGet();
            initialScanDone.countDown();
            return pendingJob.getAndSet(null);
        });

        var collectEntered = new CountDownLatch(1);
        var releaseCollect = new CountDownLatch(1);
        var publishDone = new CountDownLatch(1);
        var heartbeatTicks = new CountDownLatch(2);
        var heartbeatCount = new AtomicInteger();
        when(reports.missingInsightIds()).thenReturn(Set.of());
        when(source.collect(any(), any())).thenAnswer(invocation -> {
            collectEntered.countDown();
            assertThat(releaseCollect.await(5, TimeUnit.SECONDS)).isTrue();
            return collection;
        });
        when(ai.enrich(eq(job.id()), eq(collection), any())).thenReturn(collection);
        when(store.publish(job, collection)).thenAnswer(invocation -> {
            publishDone.countDown();
            return published;
        });
        doAnswer(invocation -> {
            heartbeatCount.incrementAndGet();
            heartbeatTicks.countDown();
            return null;
        }).when(store).heartbeat(job);

        // 心跳 30ms、空闲兜底 1500ms：足以区分两种频次且不受普通调度抖动影响。
        var runner = new TrendJobRunner(store, source, ai, reports, null,
                new TrendProperties(true, null), new TrendJobProperties(true), new TrendBriefingProperties(false),
                Duration.ofMillis(30), Duration.ofMillis(1500));
        try {
            runner.start();
            assertThat(initialScanDone.await(5, TimeUnit.SECONDS)).isTrue();
            // 等待约 5 个心跳周期（远小于 1500ms 空闲间隔）：无活动任务时绝不能按心跳频次反复 claim()。
            Thread.sleep(160);
            assertThat(claimCount.get()).isEqualTo(1);

            // 提交/调度通过 wake() 立即触发领取，无需等满空闲周期；运行期间自动切回高频心跳续租。
            pendingJob.set(job);
            runner.wake();
            assertThat(collectEntered.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(heartbeatTicks.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(heartbeatCount.get()).isGreaterThanOrEqualTo(2);

            // 放行任务发布完成：随后自动回落为空闲频次，不再持续高频打库。
            releaseCollect.countDown();
            assertThat(publishDone.await(5, TimeUnit.SECONDS)).isTrue();
            // 等待最后一拍收尾切换回空闲排期后，记录计数并观察多个心跳周期不再增长。
            Thread.sleep(90);
            int claimsAfterFinish = claimCount.get();
            int heartbeatsAfterFinish = heartbeatCount.get();
            Thread.sleep(160);
            assertThat(claimCount.get()).isEqualTo(claimsAfterFinish);
            assertThat(heartbeatCount.get()).isEqualTo(heartbeatsAfterFinish);
        } finally {
            releaseCollect.countDown();
            runner.close();
        }
    }

    @Test
    void handoffBetweenConsecutiveJobsDoesNotRejectNextTaskWhenPreviousWorkerIsFinishing() throws Exception {
        var store = mock(TrendJobStore.class);
        var source = mock(GithubTrendClient.class);
        var ai = mock(TrendAiService.class);
        var reports = mock(TrendReportService.class);

        var firstJob = scheduledJob();
        var secondJob = scheduledJob();
        var collection = new TrendCollection(Instant.parse("2026-12-04T00:30:00Z"), List.of());
        var published = TrendFixture.report();

        var firstEntered = new CountDownLatch(1);
        var releaseFirst = new CountDownLatch(1);
        var secondClaimed = new CountDownLatch(1);
        var secondPublished = new CountDownLatch(1);
        var callIndex = new AtomicInteger();

        when(store.claim()).thenAnswer(invocation -> {
            int n = callIndex.incrementAndGet();
            if (n == 1) return firstJob;
            if (n == 2) {
                secondClaimed.countDown();
                return secondJob;
            }
            return null;
        });
        when(reports.missingInsightIds()).thenReturn(Set.of());
        when(source.collect(any(), any())).thenAnswer(invocation -> {
            if (firstEntered.getCount() > 0) {
                firstEntered.countDown();
                assertThat(releaseFirst.await(5, TimeUnit.SECONDS)).isTrue();
            }
            return collection;
        });
        when(ai.enrich(any(), eq(collection), any())).thenReturn(collection);
        when(store.publish(any(), eq(collection))).thenAnswer(invocation -> {
            TrendJobRecord job = invocation.getArgument(0);
            if (secondJob.id().equals(job.id())) {
                secondPublished.countDown();
            }
            return published;
        });

        var runner = new TrendJobRunner(store, source, ai, reports, null,
                new TrendProperties(true, null), new TrendJobProperties(true), new TrendBriefingProperties(false));
        try {
            runner.wake();
            assertThat(firstEntered.await(5, TimeUnit.SECONDS)).isTrue();

            // 确定性复现交接微秒窗口：前一任务在 finally 清空 active，但工作线程尚未退出 runWorker() 回到队列等待。
            var activeField = TrendJobRunner.class.getDeclaredField("active");
            activeField.setAccessible(true);
            ((AtomicReference<?>) activeField.get(runner)).set(null);

            runner.wake();
            assertThat(secondClaimed.await(5, TimeUnit.SECONDS)).isTrue();
            // 放行第一笔任务收尾，第二笔任务须经有界单槽无损衔接执行，绝不能被 SynchronousQueue 拒杀。
            releaseFirst.countDown();
            assertThat(secondPublished.await(5, TimeUnit.SECONDS)).isTrue();

            verify(store, never()).fail(any(), anyBoolean());
            verify(store, times(1)).publish(firstJob, collection);
            verify(store, times(1)).publish(secondJob, collection);
        } finally {
            releaseFirst.countDown();
            runner.close();
        }
    }

    private static TrendJobRecord scheduledJob() {
        LocalDateTime now = LocalDateTime.of(2026, 12, 4, 0, 30, 0);
        return new TrendJobRecord(
                UUID.randomUUID().toString(), null, null, true, 1L,
                "RUNNING", "COLLECTING", now, now, null, now.plusMinutes(2), now.plusMinutes(30), null, null);
    }
}
