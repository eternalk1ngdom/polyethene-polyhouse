package com.polyethene.polyhouse.service;

import com.polyethene.polyhouse.common.annotation.RequireRole;
import com.polyethene.polyhouse.common.constant.UserRoleEnum;
import com.polyethene.polyhouse.config.*;
import com.polyethene.polyhouse.model.entity.TrendJobRecord;
import com.polyethene.polyhouse.service.trend.*;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import java.time.Duration;
import java.time.LocalDate;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** 持久队列只有一槽，本机线程也不排队；浏览器断开不撤销已经受理的更新。 */
@Component
public class TrendJobRunner {
    /** 任务运行期的租约心跳续租间隔，保持 30 秒以稳妥续期 2 分钟租约。 */
    public static final Duration HEARTBEAT_INTERVAL = Duration.ofSeconds(30);
    /** 无活动任务时的空闲兜底轮询间隔，降频至 5 分钟以减少空闲行锁查库（提交/调度仍经 wake() 立即执行）。 */
    public static final Duration IDLE_POLL_INTERVAL = Duration.ofMinutes(5);

    private static final Logger LOGGER = LoggerFactory.getLogger(TrendJobRunner.class);
    private final TrendJobStore store;
    private final GithubTrendClient source;
    private final TrendAiService ai;
    private final TrendReportService reports;
    private final TrendBriefingService briefings;
    private final TrendModerationService moderationService;
    private final boolean enabled;
    private final boolean briefingAutoEnabled;
    private final long heartbeatDelayMillis;
    private final long idlePollDelayMillis;
    private final AtomicReference<Execution> active = new AtomicReference<>();
    private final AtomicBoolean wakePending = new AtomicBoolean();
    private final AtomicBoolean started = new AtomicBoolean();
    private final AtomicBoolean closed = new AtomicBoolean();
    private final Object scheduleLock = new Object();
    private ScheduledFuture<?> scheduledPoll;
    // 外层已有 active 与数据库单槽锁防并发；保留 1 格有界队列仅用于无损承接前一任务清 active 到工作线程归队的微秒交接窗口。
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(1), task -> { var thread = new Thread(task, "trend-worker"); thread.setDaemon(true); return thread; },
            new ThreadPoolExecutor.AbortPolicy());
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(task -> {
        var thread = new Thread(task, "trend-lease"); thread.setDaemon(true); return thread;
    });

    /** 兼容既有测试构造：默认不自动串联 7 日风口简报。 */
    public TrendJobRunner(TrendJobStore store, GithubTrendClient source, TrendAiService ai, TrendReportService reports,
                          TrendProperties module, TrendJobProperties jobs) {
        this(store, source, ai, reports, null, null, module, jobs, new TrendBriefingProperties(false),
                HEARTBEAT_INTERVAL, IDLE_POLL_INTERVAL);
    }

    /** 兼容既有 8 参构造（不注入内容治理服务）。 */
    public TrendJobRunner(TrendJobStore store, GithubTrendClient source, TrendAiService ai, TrendReportService reports,
                          TrendBriefingService briefings, TrendProperties module, TrendJobProperties jobs,
                          TrendBriefingProperties briefingProperties) {
        this(store, source, ai, reports, briefings, null, module, jobs, briefingProperties,
                HEARTBEAT_INTERVAL, IDLE_POLL_INTERVAL);
    }

    /** 不读取ThreadLocal或登录Token；后台显式遵守模块、任务开关、账号版本、预算、内容屏蔽与执行权。 */
    @Autowired
    public TrendJobRunner(TrendJobStore store, GithubTrendClient source, TrendAiService ai, TrendReportService reports,
                          TrendBriefingService briefings,
                          @Autowired(required = false) TrendModerationService moderationService,
                          TrendProperties module, TrendJobProperties jobs,
                          TrendBriefingProperties briefingProperties) {
        this(store, source, ai, reports, briefings, moderationService, module, jobs, briefingProperties,
                HEARTBEAT_INTERVAL, IDLE_POLL_INTERVAL);
    }

    /** 供单测注入可控心跳与空闲兜底间隔以验证动态降频与及时续租；生产固定使用 30 秒 / 5 分钟默认值。 */
    public TrendJobRunner(TrendJobStore store, GithubTrendClient source, TrendAiService ai, TrendReportService reports,
                          TrendBriefingService briefings, TrendProperties module, TrendJobProperties jobs,
                          TrendBriefingProperties briefingProperties, Duration heartbeatInterval, Duration idlePollInterval) {
        this(store, source, ai, reports, briefings, null, module, jobs, briefingProperties,
                heartbeatInterval, idlePollInterval);
    }

    /** 完整构造器，支持注入内容治理服务。 */
    public TrendJobRunner(TrendJobStore store, GithubTrendClient source, TrendAiService ai, TrendReportService reports,
                          TrendBriefingService briefings, TrendModerationService moderationService,
                          TrendProperties module, TrendJobProperties jobs,
                          TrendBriefingProperties briefingProperties, Duration heartbeatInterval, Duration idlePollInterval) {
        this.store = store; this.source = source; this.ai = ai; this.reports = reports;
        this.briefings = briefings; this.moderationService = moderationService;
        this.enabled = module.enabled() && jobs.enabled();
        this.briefingAutoEnabled = enabled && briefingProperties != null && briefingProperties.autoEnabled();
        Duration resolvedHeartbeat = heartbeatInterval == null ? HEARTBEAT_INTERVAL : heartbeatInterval;
        Duration resolvedIdle = idlePollInterval == null ? IDLE_POLL_INTERVAL : idlePollInterval;
        if (resolvedHeartbeat.isZero() || resolvedHeartbeat.isNegative() || resolvedIdle.isZero() || resolvedIdle.isNegative()) {
            throw new IllegalArgumentException("Trend runner intervals must be positive");
        }
        this.heartbeatDelayMillis = resolvedHeartbeat.toMillis();
        this.idlePollDelayMillis = resolvedIdle.toMillis();
    }

    /** 仅启用任务时轮询和续租；空闲 5 分钟兜底扫描、有任务 30 秒心跳续租，非每日采集定时器。 */
    @PostConstruct
    public void start() {
        if (enabled && !closed.get() && started.compareAndSet(false, true)) {
            schedulePoll(0L);
        }
    }

    /** 同时最多一个唤醒事件，避免HTTP请求堆积在线程调度器内存队列；提交和调度仍通过本方法立即执行。 */
    public void wake() {
        if (!enabled || closed.get() || !wakePending.compareAndSet(false, true)) return;
        try { timer.execute(() -> { wakePending.set(false); pump(); }); }
        catch (RejectedExecutionException failure) { wakePending.set(false); LOGGER.debug("Trend wake skipped during shutdown"); }
    }

    private synchronized void pump() {
        if (!enabled || closed.get()) return;
        try {
            var execution = active.get();
            if (execution != null) {
                if (execution.published.get()) {
                    // 日报已成功发布并释放持久单槽，仅剩同线程的自动简报善后，不再续租以免误杀在途简报。
                    return;
                }
                try { store.heartbeat(execution.job); }
                catch (RuntimeException failure) { execution.cancel(); }
                return;
            }
            try {
                var job = store.claim();
                if (job == null) return;
                var next = new Execution(job);
                active.set(next);
                try { worker.execute(() -> execute(next)); }
                catch (RejectedExecutionException failure) {
                    active.compareAndSet(next, null);
                    store.fail(job, true);
                }
            } catch (RuntimeException failure) {
                // 防重存储异常不启动新工作，也不记录可能包含配置的底层异常。
                LOGGER.warn("Trend task pump unavailable; no external request started");
            }
        } finally {
            rescheduleNextPoll();
        }
    }

    /** 依据当前是否存在待续租的活动任务动态切换下一拍间隔：运行期 30 秒续租，空闲期回落 5 分钟兜底。 */
    private void rescheduleNextPoll() {
        if (!enabled || closed.get()) return;
        var execution = active.get();
        boolean needsHeartbeat = execution != null && !execution.published.get();
        if (needsHeartbeat) {
            schedulePoll(heartbeatDelayMillis);
        } else if (started.get()) {
            schedulePoll(idlePollDelayMillis);
        }
    }

    /** 仅锁住挂起句柄，不包裹数据库 I/O，确保停机 close() 可立即取消下一次轮询且零死锁风险。 */
    private void schedulePoll(long delayMillis) {
        synchronized (scheduleLock) {
            if (!enabled || closed.get()) return;
            if (scheduledPoll != null && !scheduledPoll.isDone()) {
                scheduledPoll.cancel(false);
            }
            try {
                scheduledPoll = timer.schedule(this::pump, delayMillis, TimeUnit.MILLISECONDS);
            } catch (RejectedExecutionException failure) {
                LOGGER.debug("Trend poll scheduling skipped during shutdown");
            }
        }
    }

    /** 注解声明算力性质，真正后台授权由guard执行；内部调用不依赖MVC拦截器。 */
    @RequireRole(UserRoleEnum.INSIDER)
    private void execute(Execution execution) {
        execution.thread = Thread.currentThread();
        Runnable guard = () -> {
            if (execution.cancelled.get()) throw new TrendExecutionLost();
            store.guard(execution.job);
        };
        try (var context = MDC.putCloseable("trendJob", execution.job.id())) {
            guard.run();
            TrendModerationService.BlockedSet blocked = moderationService == null
                    ? TrendModerationService.BlockedSet.EMPTY
                    : moderationService.currentBlockedSet();
            var collection = blocked.isEmpty()
                    ? source.collect(guard, reports.missingInsightIds())
                    : source.collect(guard, reports.missingInsightIds(),
                            item -> blocked.matches(item.repositoryId(), item.fullName()));
            LOGGER.info("星潮采集完成：任务={}，采集时间={}，收录数={}", execution.job.id(), collection.capturedAt(), collection.projects().size());
            if (execution.job.aiRequested()) {
                store.advance(execution.job, "ANALYZING");
                collection = ai.enrich(execution.job.id(), collection, guard);
            } else {
                collection = ai.reuseOnly(collection, guard);
            }
            store.advance(execution.job, "PUBLISHING");
            var publishedReport = store.publish(execution.job, collection);
            // 单槽已随 publish 释放，立刻关闭心跳续租，避免后续同步自动简报被 30 秒心跳线程误杀为 UNKNOWN。
            execution.published.set(true);
            if (moderationService != null && publishedReport != null) {
                moderationService.flagFromDailyReport(publishedReport);
            }
            for (var project : collection.projects()) {
                if (project.sourceIssue() == null) continue;
                var item = project.snapshot();
                String content = item.insight() != null ? item.insightStatus()
                        : item.description() != null && !item.description().isBlank() ? "SOURCE_DESCRIPTION" : "RANKING_ONLY";
                LOGGER.info("星潮资料降级：任务={}，排名={}，内容来源={}，解读状态={}，资料原因={}",
                        execution.job.id(), item.rankNum(), content, item.insightStatus(), project.sourceIssue());
            }
            triggerScheduledBriefing(execution.job, publishedReport == null ? null : publishedReport.periodKey());
        } catch (RuntimeException failure) {
            boolean interrupted = failure instanceof TrendExecutionLost || execution.cancelled.get() || Thread.currentThread().isInterrupted();
            // 清除中断标记后完成有界数据库清理，避免把JDBC失败误作成功；付费预留不在此退款。
            Thread.interrupted();
            try { store.fail(execution.job, interrupted); }
            catch (RuntimeException cleanup) { LOGGER.warn("Trend task cleanup deferred to persistent lease: job={}", execution.job.id()); }
        } finally {
            active.compareAndSet(execution, null);
        }
    }

    /**
     * 仅在每日自动日报发布成功且独立自动简报开关启用时，以独立异常边界顺路刷新一次 7 日风口简报；
     * 任何异常或预算不足均只记脱敏日志，绝不影响已发布日报的任务成功状态。
     */
    private void triggerScheduledBriefing(TrendJobRecord job, LocalDate periodKey) {
        if (job.actorId() != null || !briefingAutoEnabled || briefings == null || periodKey == null) {
            return;
        }
        if (store.isSchedulePaused()) {
            LOGGER.info("星潮自动简报已跳过（已开启急停或存储不可用）：任务={}，期号={}", job.id(), periodKey);
            return;
        }
        try {
            String outcome = briefings.generateForScheduled(periodKey);
            LOGGER.info("星潮自动简报串联完成：任务={}，期号={}，结果={}", job.id(), periodKey, outcome);
        } catch (RuntimeException failure) {
            LOGGER.warn("星潮自动简报串联失败，不影响已发布日报：任务={}，期号={}，异常={}",
                    job.id(), periodKey, failure.getClass().getSimpleName());
        }
    }

    /** 线程取消不等于远端请求未计费；持久账本及租约决定后续是否能继续。 */
    @PreDestroy
    public void close() {
        closed.set(true);
        synchronized (scheduleLock) {
            if (scheduledPoll != null) scheduledPoll.cancel(false);
        }
        var execution = active.get(); if (execution != null) execution.cancel();
        timer.shutdownNow(); worker.shutdownNow();
    }

    private static final class Execution {
        private final TrendJobRecord job;
        private final AtomicBoolean cancelled = new AtomicBoolean();
        private final AtomicBoolean published = new AtomicBoolean();
        private volatile Thread thread;
        private Execution(TrendJobRecord job) { this.job = job; }
        private void cancel() { cancelled.set(true); var running = thread; if (running != null) running.interrupt(); }
    }
}
