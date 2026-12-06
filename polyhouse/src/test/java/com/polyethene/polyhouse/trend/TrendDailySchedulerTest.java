package com.polyethene.polyhouse.trend;

import com.polyethene.polyhouse.config.*;
import com.polyethene.polyhouse.model.entity.TrendJobRecord;
import com.polyethene.polyhouse.service.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(OutputCaptureExtension.class)
class TrendDailySchedulerTest {
    @ParameterizedTest(name = "忽略停用或非法定时配置：{0}")
    @MethodSource("invalidScheduleSettings")
    void disabledOrInvalidConfigurationDoesNotEvenQueryDatabase(String scenario, TrendScheduleProperties settings) {
        var store = mock(TrendJobStore.class); var runner = mock(TrendJobRunner.class);
        var scheduler = new TrendDailyScheduler(store, runner, new TrendProperties(true, null), new TrendJobProperties(true), settings);
        scheduler.start(); scheduler.tick(); scheduler.close();
        verifyNoInteractions(store, runner);
    }

    private static Stream<Arguments> invalidScheduleSettings() {
        return Stream.of(
                Arguments.of("定时开关关闭", new TrendScheduleProperties(false, null, null)),
                Arguments.of("定时总闸关闭但误开补采", new TrendScheduleProperties(false, "06:30", 45, true)),
                Arguments.of("时间格式非法", new TrendScheduleProperties(true, "bad", 45)),
                Arguments.of("开始时间越界跨日", new TrendScheduleProperties(true, "23:59", 45, true)),
                Arguments.of("补跑间隔低于下限", new TrendScheduleProperties(true, "06:30", 5, true)),
                Arguments.of("首次窗口低于 10 分钟下限", new TrendScheduleProperties(true, "06:30", 45, false, 9)),
                Arguments.of("首次窗口超过 180 分钟上限", new TrendScheduleProperties(true, "06:30", 45, false, 181)),
                Arguments.of("90 分钟宽窗口导致跨日", new TrendScheduleProperties(true, "22:40", 45, false, 90)));
    }

    @Test void defaultBeijingTimeIsSixThirtyWithOneFortyFiveMinuteCompensation() {
        var settings = new TrendScheduleProperties(true, null, null);
        assertThat(settings.ready()).isTrue();
        assertThat(settings.startMinute()).isEqualTo(390);
        assertThat(settings.retryDelayMinutes()).isEqualTo(45);
        assertThat(settings.catchUpToday()).isFalse();
        assertThat(settings.windowMinutes()).isEqualTo(10);
    }

    @Test void springBinderBindsCatchUpTodayDefaultFalseAndExplicitTrue() {
        var defaultBound = new Binder(new MapConfigurationPropertySource(Map.of(
                "polyhouse.trend.schedule.enabled", "true")))
                .bind("polyhouse.trend.schedule", TrendScheduleProperties.class).get();
        assertThat(defaultBound.enabled()).isTrue();
        assertThat(defaultBound.dailyTime()).isEqualTo("06:30");
        assertThat(defaultBound.retryDelayMinutes()).isEqualTo(45);
        assertThat(defaultBound.catchUpToday()).isFalse();
        assertThat(defaultBound.windowMinutes()).isEqualTo(10);

        var wideWindowBound = new Binder(new MapConfigurationPropertySource(Map.of(
                "polyhouse.trend.schedule.enabled", "true",
                "polyhouse.trend.schedule.window-minutes", "90",
                "polyhouse.trend.schedule.catch-up-today", "true")))
                .bind("polyhouse.trend.schedule", TrendScheduleProperties.class).get();
        assertThat(wideWindowBound.ready()).isTrue();
        assertThat(wideWindowBound.catchUpToday()).isTrue();
        assertThat(wideWindowBound.windowMinutes()).isEqualTo(90);
    }

    @Test void admissionFailureCannotWakeWorkerOrEscapeMaintenanceLoop(CapturedOutput output) {
        var store = mock(TrendJobStore.class); var runner = mock(TrendJobRunner.class);
        when(store.checkScheduleDue()).thenThrow(new IllegalStateException("private diagnostic"));
        var scheduler = new TrendDailyScheduler(store, runner, new TrendProperties(true, null), new TrendJobProperties(true), new TrendScheduleProperties(true, null, null, true));
        try {
            scheduler.tick();
            scheduler.tick();
            verifyNoInteractions(runner);
            verify(store, times(2)).checkScheduleDue();
            assertThat(output.getOut()).contains("type=IllegalStateException").doesNotContain("private diagnostic");
        } finally { scheduler.close(); }
    }

    @Test void catchUpTodayShortCircuitsSameBeijingDayAfterPublishedAndResetsAtMidnight() {
        var store = mock(TrendJobStore.class);
        var runner = mock(TrendJobRunner.class);
        var beijing = ZoneId.of("Asia/Shanghai");
        var day1 = LocalDate.of(2026, 12, 6);
        var day2 = LocalDate.of(2026, 12, 7);
        var instant = new AtomicReference<>(Instant.parse("2026-12-06T01:00:00Z")); // 北京 09:00
        var clock = mutableClock(instant, beijing);
        var nextDayJob = new TrendJobRecord("11111111-2222-4333-8444-555555555555", null, null, true, 1L,
                "QUEUED", "QUEUED", LocalDateTime.of(2026, 12, 6, 22, 31), null, null, null, null, null, null);
        when(store.checkScheduleDue())
                .thenReturn(new TrendJobStore.ScheduleTickResult(null, day1))
                .thenReturn(new TrendJobStore.ScheduleTickResult(nextDayJob, null))
                .thenReturn(new TrendJobStore.ScheduleTickResult(null, day2));

        var scheduler = new TrendDailyScheduler(store, runner, new TrendProperties(true, null),
                new TrendJobProperties(true), new TrendScheduleProperties(true, "06:30", 45, true), clock);
        try {
            // 首次确认当日已发布公开日报后写入当日内存短路缓存；同日直到 23:59:59 后续 tick 均零查库。
            scheduler.tick();
            scheduler.tick();
            instant.set(Instant.parse("2026-12-06T15:59:59Z")); // 北京 2026-12-06 23:59:59
            scheduler.tick();
            verify(store, times(1)).checkScheduleDue();
            verifyNoInteractions(runner);

            // 跨北京零点进入次日 00:00:00：缓存自动失效，恢复正常查库并在受理新任务时唤醒执行器。
            instant.set(Instant.parse("2026-12-06T16:00:00Z")); // 北京 2026-12-07 00:00:00
            scheduler.tick();
            verify(store, times(2)).checkScheduleDue();
            verify(runner, times(1)).wake();

            // 受理新任务本身不写发布缓存，次日继续 tick 直到再次确认发布后才对次日短路。
            scheduler.tick();
            scheduler.tick();
            verify(store, times(3)).checkScheduleDue();
        } finally {
            scheduler.close();
        }
    }

    @ParameterizedTest(name = "不触发内存短路的场景：{0}")
    @MethodSource("nonShortCircuitCases")
    void doesNotShortCircuitWhenNotCatchUpOrDayNotPublished(String scenario, boolean catchUpToday,
                                                            TrendJobStore.ScheduleTickResult firstResult, boolean expectWake) {
        var store = mock(TrendJobStore.class);
        var runner = mock(TrendJobRunner.class);
        when(store.checkScheduleDue()).thenReturn(firstResult, TrendJobStore.ScheduleTickResult.EMPTY);
        var clock = Clock.fixed(Instant.parse("2026-12-06T02:00:00Z"), ZoneId.of("Asia/Shanghai"));
        var scheduler = new TrendDailyScheduler(store, runner, new TrendProperties(true, null),
                new TrendJobProperties(true), new TrendScheduleProperties(true, "06:30", 45, catchUpToday), clock);
        try {
            scheduler.tick();
            scheduler.tick();
            verify(store, times(2)).checkScheduleDue();
            if (expectWake) {
                verify(runner, times(1)).wake();
            } else {
                verifyNoInteractions(runner);
            }
        } finally {
            scheduler.close();
        }
    }

    private static Stream<Arguments> nonShortCircuitCases() {
        var accepted = new TrendJobRecord("22222222-2222-4333-8444-555555555555", null, null, true, 1L,
                "QUEUED", "QUEUED", LocalDateTime.of(2026, 12, 6, 2, 0), null, null, null, null, null, null);
        return Stream.of(
                Arguments.of("补采开启但未发布/暂停/窗口外返回空结果", true, TrendJobStore.ScheduleTickResult.EMPTY, false),
                Arguments.of("补采开启且刚受理新任务尚未发布", true, new TrendJobStore.ScheduleTickResult(accepted, null), true),
                Arguments.of("窄窗口模式关闭补采即使当日已发布也不启用短路", false,
                        new TrendJobStore.ScheduleTickResult(null, LocalDate.of(2026, 12, 6)), false));
    }

    private static Clock mutableClock(AtomicReference<Instant> instant, ZoneId zone) {
        return new Clock() {
            @Override public ZoneId getZone() { return zone; }
            @Override public Clock withZone(ZoneId target) { return mutableClock(instant, target); }
            @Override public Instant instant() { return instant.get(); }
        };
    }
}
