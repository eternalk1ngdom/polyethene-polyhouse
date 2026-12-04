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

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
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

    private static TrendJobRecord scheduledJob() {
        LocalDateTime now = LocalDateTime.of(2026, 12, 4, 0, 30, 0);
        return new TrendJobRecord(
                UUID.randomUUID().toString(), null, null, true, 1L,
                "RUNNING", "COLLECTING", now, now, null, now.plusMinutes(2), now.plusMinutes(30), null, null);
    }
}
