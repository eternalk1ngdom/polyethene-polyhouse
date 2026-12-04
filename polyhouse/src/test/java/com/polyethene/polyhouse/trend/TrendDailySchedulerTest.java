package com.polyethene.polyhouse.trend;

import com.polyethene.polyhouse.config.*;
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
import java.util.Map;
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
        when(store.scheduleDue()).thenThrow(new IllegalStateException("private diagnostic"));
        var scheduler = new TrendDailyScheduler(store, runner, new TrendProperties(true, null), new TrendJobProperties(true), new TrendScheduleProperties(true, null, null));
        try {
            scheduler.tick();
            verifyNoInteractions(runner);
            assertThat(output.getOut()).contains("type=IllegalStateException").doesNotContain("private diagnostic");
        } finally { scheduler.close(); }
    }
}
