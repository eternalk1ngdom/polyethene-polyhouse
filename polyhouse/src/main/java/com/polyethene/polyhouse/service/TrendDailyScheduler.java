package com.polyethene.polyhouse.service;

import com.polyethene.polyhouse.config.*;
import com.polyethene.polyhouse.common.annotation.RequireRole;
import com.polyethene.polyhouse.common.constant.UserRoleEnum;
import jakarta.annotation.*;
import org.slf4j.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.concurrent.*;

/** 在运行中的应用内检测受理窗口，进程停止时无法唤醒自己，不提供公网机器触发接口。 */
@Component
public class TrendDailyScheduler {
    private static final Logger LOGGER = LoggerFactory.getLogger(TrendDailyScheduler.class);
    private static final ZoneId BEIJING = ZoneId.of("Asia/Shanghai");
    private final TrendJobStore store;
    private final TrendJobRunner runner;
    private final boolean enabled;
    private final boolean catchUpToday;
    private final Clock clock;
    private volatile LocalDate publishedDay;
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(task -> {
        var thread = new Thread(task, "trend-daily"); thread.setDaemon(true); return thread;
    });

    /** 开关全部显式启用才创建定时线程；付费仍经持久任务、账本和固定外部客户端。 */
    @Autowired
    public TrendDailyScheduler(TrendJobStore store, TrendJobRunner runner, TrendProperties module,
                               TrendJobProperties jobs, TrendScheduleProperties schedule) {
        this(store, runner, module, jobs, schedule, Clock.system(BEIJING));
    }

    /** 供单测注入北京时钟以确定性验证跨零点自动失效；生产默认使用系统北京时钟。 */
    public TrendDailyScheduler(TrendJobStore store, TrendJobRunner runner, TrendProperties module,
                               TrendJobProperties jobs, TrendScheduleProperties schedule, Clock clock) {
        this.store = store;
        this.runner = runner;
        this.enabled = module.enabled() && jobs.enabled() && schedule.ready();
        this.catchUpToday = schedule.catchUpToday();
        this.clock = (clock == null ? Clock.system(BEIJING) : clock).withZone(BEIJING);
    }

    /** 三十秒检查一次受理窗口；catchUpToday 模式下当日确认已有公开日报后走内存短路，跨北京零点自动失效。 */
    @PostConstruct
    public void start() { if (enabled) timer.scheduleWithFixedDelay(this::tick, 0, 30, TimeUnit.SECONDS); }

    /** 注解声明算力性质，后台实际授权由显式开关、系统受理事实和执行围栏落实。 */
    @RequireRole(UserRoleEnum.INSIDER)
    public void tick() {
        if (!enabled || timer.isShutdown()) return;
        // 仅在 catchUpToday 模式下对数据库已确认当日发布公开日报的北京日期做内存短路，彻底免除白天高频查库与行锁。
        LocalDate today = catchUpToday ? LocalDate.now(clock) : null;
        if (today != null && today.equals(publishedDay)) return;
        try {
            var decision = store.checkScheduleDue();
            if (decision == null) return;
            if (decision.job() != null) {
                runner.wake();
            } else if (catchUpToday && decision.publishedDay() != null) {
                publishedDay = decision.publishedDay();
            }
        } catch (RuntimeException failure) {
            // 仅记录脱敏异常类名，不输出 SQL、凭据或原始异常正文，兼顾隐私边界与线上排障。
            LOGGER.warn("Trend daily admission unavailable; no external work started by scheduler (type={})",
                    failure.getClass().getSimpleName());
        }
    }

    /** 停止检测不把已发出的外部请求当成未计费，任务由原执行器/账本管理。 */
    @PreDestroy
    public void close() { timer.shutdownNow(); }
}
