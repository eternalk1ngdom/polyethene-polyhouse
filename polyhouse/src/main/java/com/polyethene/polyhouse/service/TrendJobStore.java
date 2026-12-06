package com.polyethene.polyhouse.service;

import com.polyethene.polyhouse.common.constant.*;
import com.polyethene.polyhouse.common.exception.BusinessException;
import com.polyethene.polyhouse.config.*;
import com.polyethene.polyhouse.mapper.TrendJobMapper;
import com.polyethene.polyhouse.mapper.TrendScheduleMapper;
import com.polyethene.polyhouse.model.entity.*;
import com.polyethene.polyhouse.model.vo.*;
import com.polyethene.polyhouse.service.trend.*;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.time.*;
import java.util.List;
import java.util.Set;

/** 数据库单槽、执行代数及租约形成发布围栏；不在事务内抓取网页或请求AI。 */
@Service
public class TrendJobStore {
    private static final int RECENT_JOBS_LIMIT = 5;
    private final TrendJobMapper mapper;
    private final TrendOwnerAuthorization owners;
    private final TrendArchiveService archive;
    private final TrendProperties module;
    private final TrendJobProperties jobs;
    private final TrendAiProperties ai;
    private final TrendScheduleProperties schedule;
    private final TrendBriefingProperties briefing;
    private final TrendScheduleMapper scheduled;
    private final TransactionTemplate transaction;

    /** 所有短事务使用同一管理器；发布加入当前事务，任务结果和公开版本同步提交。 */
    public TrendJobStore(TrendJobMapper mapper, TrendOwnerAuthorization owners, TrendArchiveService archive,
                         TrendProperties module, TrendJobProperties jobs, TrendAiProperties ai, PlatformTransactionManager manager) {
        this(mapper, owners, archive, module, jobs, ai, manager, new TrendScheduleProperties(false, null, null),
                null, new TrendBriefingProperties(false));
    }

    /** 兼容既有 9 参测试构造：自动简报默认关闭。 */
    public TrendJobStore(TrendJobMapper mapper, TrendOwnerAuthorization owners, TrendArchiveService archive,
                         TrendProperties module, TrendJobProperties jobs, TrendAiProperties ai, PlatformTransactionManager manager,
                         TrendScheduleProperties schedule, TrendScheduleMapper scheduled) {
        this(mapper, owners, archive, module, jobs, ai, manager, schedule, scheduled, new TrendBriefingProperties(false));
    }

    /** 生产追加定时与自动简报配置，旧内部验收构造仍保持默认关闭，无需重放旧迁移。 */
    @Autowired
    public TrendJobStore(TrendJobMapper mapper, TrendOwnerAuthorization owners, TrendArchiveService archive,
                         TrendProperties module, TrendJobProperties jobs, TrendAiProperties ai, PlatformTransactionManager manager,
                         TrendScheduleProperties schedule, TrendScheduleMapper scheduled, TrendBriefingProperties briefing) {
        this.mapper = mapper; this.owners = owners; this.archive = archive;
        this.module = module; this.jobs = jobs; this.ai = ai;
        this.schedule = schedule; this.scheduled = scheduled;
        this.briefing = briefing == null ? new TrendBriefingProperties(false) : briefing;
        transaction = new TransactionTemplate(manager); transaction.setTimeout(5);
    }

    /** 已有请求优先返回；活动期间不排第二批，冷却和容量均由持久槽统一判断。 */
    public TrendJobSubmissionVO submit(String id, User actor) {
        requireReady();
        if (id == null || !id.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
                || actor == null || actor.getRole() != UserRoleEnum.OWNER) throw new BusinessException(ErrorCode.INVALID_PARAMETER);
        return transaction.execute(status -> {
            var slot = slot();
            var now = mapper.now();
            var existing = mapper.lockJob(id);
            var active = recover(slot, now);
            if (existing != null) {
                if (!java.util.Objects.equals(existing.actorId(), actor.getId())) throw new BusinessException(ErrorCode.FORBIDDEN);
                return new TrendJobSubmissionVO(false, true, view(mapper.lockJob(id)));
            }
            if (active != null) return new TrendJobSubmissionVO(false, false, view(active));
            if (slot.lastAcceptedAt() != null && now.isBefore(slot.lastAcceptedAt().plusSeconds(60))) {
                throw new TrendJobThrottle((Duration.between(now, slot.lastAcceptedAt().plusSeconds(60)).toMillis() + 999) / 1000);
            }
            return new TrendJobSubmissionVO(true, false, view(admit(id, actor.getId(), actor.getCredentialVersion(), slot, now)));
        });
    }

    /**
     * 单次定时受理检查结果：仅当数据库明确确认当日已有公开日报时才回传 publishedDay，
     * 供调度器在 catchUpToday 模式下安全启用当日内存短路缓存，绝不把暂停、冷却或运行中误当成当日终态。
     *
     * @param job 新受理的定时任务；未受理时为空
     * @param publishedDay 数据库确认当日已有公开日报的北京日期；未发布或未到查日阶段时为空
     */
    public record ScheduleTickResult(TrendJobRecord job, LocalDate publishedDay) {
        /** 无受理任务且未确认当日已发布的公共空结果，避免高频定时检查重复分配对象。 */
        public static final ScheduleTickResult EMPTY = new ScheduleTickResult(null, null);
    }

    /**
     * 数据库北京时间命中受理条件才受理；多实例和重启共用单槽及日期唯一事实。
     * 默认（catchUpToday=false）仅在首次/补偿窗口受理；
     * 开启 catchUpToday 后，只要已达或超过 dailyTime 且当日尚无公开日报与首次尝试记录即可补采当日首次任务，
     * 同日绝不重复受理；若首次任务明确 FAILED/COLLECTING 且无待核对费用，满 retryDelayMinutes 后的同日任意唤醒允许安全执行唯一一次补偿。
     * @return 新受理任务，窗口外、忙、已有报告/尝试、已暂停、冷却中或不安全补偿时为空
     */
    public TrendJobRecord scheduleDue() {
        return checkScheduleDue().job();
    }

    /**
     * 执行单次定时受理检查并返回是否确认当日已有公开日报；
     * 公开日报一旦发布即当日不可逆，先无锁预检以省去白天重启或并发首击时的单槽 FOR UPDATE 行锁，锁内仍保留二次确认确保多实例一致性。
     */
    public ScheduleTickResult checkScheduleDue() {
        if (!module.enabled() || !jobs.enabled() || !schedule.ready() || scheduled == null) return ScheduleTickResult.EMPTY;
        return transaction.execute(status -> {
            var now = mapper.now();
            var local = now.toInstant(ZoneOffset.UTC).atZone(ZoneId.of("Asia/Shanghai"));
            int delta = local.getHour() * 60 + local.getMinute() - schedule.startMinute();
            boolean catchUp = schedule.catchUpToday();
            if (!inFirstWindow(delta, catchUp) && !inRetryWindow(delta)) return ScheduleTickResult.EMPTY;
            var day = local.toLocalDate();
            // 当日公开日报不可撤销：先无锁预检直接回传 publishedDay，避免已发布后仍对 tool_trend_job_slot 加行锁。
            if (scheduled.published(day)) return new ScheduleTickResult(null, day);
            var slot = slot();
            var checkedNow = mapper.now();
            var checkedLocal = checkedNow.toInstant(ZoneOffset.UTC).atZone(ZoneId.of("Asia/Shanghai"));
            int checkedDelta = checkedLocal.getHour() * 60 + checkedLocal.getMinute() - schedule.startMinute();
            if (!day.equals(checkedLocal.toLocalDate())) return ScheduleTickResult.EMPTY;
            if (!inFirstWindow(checkedDelta, catchUp) && !inRetryWindow(checkedDelta)) return ScheduleTickResult.EMPTY;
            now = checkedNow;
            // 单槽所有读取与后续写入使用同一事务，等待超时会安全拒绝而不排外部请求。
            if (isSchedulePausedSafe()) return ScheduleTickResult.EMPTY;
            if (scheduled.published(day)) return new ScheduleTickResult(null, day);
            if (recover(slot, now) != null) return ScheduleTickResult.EMPTY;
            if (slot.lastAcceptedAt() != null && now.isBefore(slot.lastAcceptedAt().plusSeconds(60))) return ScheduleTickResult.EMPTY;
            // 优先检查首次尝试：在宽窗口或补采模式下，即便唤醒时间恰好落在原补偿时段，也先受理首次采集而不误拒。
            var first = scheduled.lockAttempt(day, 0);
            int attempt;
            if (first == null) {
                if (!inFirstWindow(checkedDelta, catchUp)) return ScheduleTickResult.EMPTY;
                attempt = 0;
            } else if (scheduled.lockAttempt(day, 1) == null && canCompensate(first, catchUp, checkedDelta, now)) {
                attempt = 1;
            } else {
                return ScheduleTickResult.EMPTY;
            }
            var job = admit(java.util.UUID.randomUUID().toString(), null, null, slot, now);
            if (scheduled.insert(new TrendScheduleRecord(day, attempt, job.id(), now)) != 1) throw conflict();
            return new ScheduleTickResult(job, null);
        });
    }

    private boolean inFirstWindow(int delta, boolean catchUp) {
        return catchUp ? delta >= 0 : (delta >= 0 && delta < schedule.windowMinutes());
    }

    private boolean inRetryWindow(int delta) {
        return delta >= schedule.retryDelayMinutes() && delta < schedule.retryDelayMinutes() + 10;
    }

    /**
     * 补偿仅接受首次明确 FAILED 且仍处 COLLECTING、全局无待核对费用，绝不重放已进入 AI 的执行。
     * 窄窗口模式沿用固定 10 分钟补偿窗；过点补采模式改为距首次失败（或创建）满 retryDelayMinutes 后的同日任意时刻允许唯一一次补偿。
     */
    private boolean canCompensate(TrendScheduleRecord first, boolean catchUp, int delta, LocalDateTime now) {
        if (first == null || (!catchUp && !inRetryWindow(delta)) || hasAnyPendingFees()) return false;
        var previous = mapper.lockJob(first.jobId());
        if (previous == null || !"FAILED".equals(previous.state()) || !"COLLECTING".equals(previous.phase())) return false;
        if (!catchUp) return true;
        var anchor = previous.completedAt() != null ? previous.completedAt() : first.createdAt();
        return anchor != null && !now.isBefore(anchor.plusMinutes(schedule.retryDelayMinutes()));
    }

    private TrendJobRecord admit(String id, Long actor, Long version, TrendJobSlot slot, LocalDateTime now) {
        if (ai.enabled() && !ai.ready()) throw new BusinessException(ErrorCode.SERVICE_UNAVAILABLE, "AI配置尚未就绪，未受理任务");
        if (!hasAnyPendingFees()) mapper.clean(now.minusDays(90));
        if (mapper.count() >= 1000 || slot.generation() == Long.MAX_VALUE) throw new BusinessException(ErrorCode.SERVICE_UNAVAILABLE, "任务存储已达容量，需先检查历史及待核对记录");
        long generation = slot.generation() + 1;
        var job = new TrendJobRecord(id, actor, version, ai.enabled(), generation, "QUEUED", "QUEUED", now,
                null, null, null, now.plusMinutes(30), null, null);
        if (mapper.insert(job) != 1 || mapper.occupy(id, generation, now) != 1) throw conflict();
        return job;
    }

    /** 查询也回收已过期任务，停用执行器时不会一直向屋主显示运行中。 */
    public TrendJobVO query(String id) {
        return transaction.execute(status -> {
            var slot = slot(); recover(slot, mapper.now());
            var job = mapper.lockJob(id);
            if (job == null) throw new BusinessException(ErrorCode.NOT_FOUND);
            return view(job);
        });
    }

    /**
     * 屋主只读查询每日自动采集配置、今日受理状态及最近 5 条任务记录；
     * 定时关闭时绝不访问 014 调度表，兼容仅迁移 010～013 的环境。
     */
    public TrendScheduleStatusVO scheduleStatus() {
        return transaction.execute(status -> {
            var now = mapper.now();
            var local = now.toInstant(ZoneOffset.UTC).atZone(ZoneId.of("Asia/Shanghai"));
            var today = local.toLocalDate();
            boolean scheduleEnabled = module.enabled() && jobs.enabled() && schedule.ready() && scheduled != null;
            boolean schedulePaused = scheduleEnabled && isSchedulePausedSafe();
            boolean todayPublished = scheduled != null && scheduled.published(today);
            var recentRecords = mapper.recent(RECENT_JOBS_LIMIT);
            // 最近 5 条任务列表只展示触发来源、状态与时间，避免无谓读取并反序列化 5 份完整日报 JSON。
            List<TrendJobVO> recentJobs = recentRecords == null ? List.of()
                    : recentRecords.stream().map(record -> view(record, false)).toList();

            String todayStatus = resolveTodayStatus(scheduleEnabled, schedulePaused, todayPublished, today, local, recentRecords);
            return new TrendScheduleStatusVO(
                    module.enabled(),
                    jobs.enabled(),
                    scheduleEnabled,
                    scheduleEnabled && briefing.autoEnabled(),
                    ai.ready(),
                    schedule.dailyTime(),
                    schedule.retryDelayMinutes(),
                    today,
                    todayStatus,
                    todayPublished,
                    recentJobs,
                    schedulePaused,
                    scheduleEnabled && schedule.catchUpToday());
        });
    }

    /**
     * 屋主人工急停或恢复每日自动采集；仅允许在服务端总闸已开启时操作，绝不越权开启总闸。
     * 与 scheduleDue 共用单槽行锁互斥，未迁移 018 时返回明确 503 提示而非破坏主流程。
     */
    public TrendScheduleStatusVO setSchedulePaused(boolean paused) {
        boolean scheduleEnabled = module.enabled() && jobs.enabled() && schedule.ready() && scheduled != null;
        if (!scheduleEnabled) {
            throw new BusinessException(ErrorCode.CONFLICT, "服务端未开启每日自动采集，无需暂停或恢复");
        }
        return transaction.execute(status -> {
            slot();
            try {
                if (mapper.setSchedulePaused(paused) != 1) throw conflict();
            } catch (BadSqlGrammarException unmigrated) {
                throw new BusinessException(ErrorCode.SERVICE_UNAVAILABLE, "请先执行 018 数据库迁移以启用急停开关");
            }
            return scheduleStatus();
        });
    }

    /**
     * 供自动日报发布后顺路触发 7 日简报前核对屋主急停状态；
     * 未迁移急停列时向后兼容视为未暂停，数据库连接异常时保守视为已暂停以防误触发付费。
     */
    public boolean isSchedulePaused() {
        try {
            return Boolean.TRUE.equals(mapper.isSchedulePaused());
        } catch (BadSqlGrammarException unmigrated) {
            return false;
        } catch (DataAccessException unavailable) {
            return true;
        }
    }

    /** 未迁移 018 时安全回退为未暂停，保证仅迁移 010～014 的环境零报错兼容。 */
    private boolean isSchedulePausedSafe() {
        try {
            return Boolean.TRUE.equals(mapper.isSchedulePaused());
        } catch (BadSqlGrammarException unmigrated) {
            return false;
        }
    }

    /** 同时检查单仓 AI 与 7 日简报两张账本是否存在待核对费用；尚未迁移简报表时仅对简报查询安全回退为 false。 */
    private boolean hasAnyPendingFees() {
        if (mapper.hasPendingFees()) {
            return true;
        }
        try {
            return mapper.hasPendingBriefingFees();
        } catch (BadSqlGrammarException unmigrated) {
            return false;
        }
    }

    private String resolveTodayStatus(boolean scheduleEnabled, boolean schedulePaused, boolean todayPublished, LocalDate today,
                                      ZonedDateTime local, List<TrendJobRecord> recentRecords) {
        if (!scheduleEnabled) return "DISABLED";
        var attempts = scheduled.byDay(today);
        List<TrendJobRecord> todayScheduledJobs = new java.util.ArrayList<>();
        if (attempts != null) {
            for (var attempt : attempts) {
                var matched = findJob(recentRecords, attempt.jobId());
                if (matched == null) matched = mapper.lockJob(attempt.jobId());
                if (matched != null) todayScheduledJobs.add(matched);
            }
        }
        if (todayScheduledJobs.stream().anyMatch(j -> "QUEUED".equals(j.state()) || "RUNNING".equals(j.state()))) {
            return "RUNNING";
        }
        if (schedulePaused) {
            return "PAUSED";
        }
        if (todayPublished) {
            boolean publishedByAuto = todayScheduledJobs.stream().anyMatch(j -> j.reportId() != null);
            return publishedByAuto ? "PUBLISHED_AUTO" : "PUBLISHED_MANUAL";
        }
        int nowMinute = local.getHour() * 60 + local.getMinute();
        int startMinute = schedule.startMinute();
        int retryEndMinute = startMinute + schedule.retryDelayMinutes() + 10;
        if (attempts != null && attempts.size() == 1 && attempts.getFirst().attempt() == 0 && !todayScheduledJobs.isEmpty()) {
            var firstAttempt = attempts.getFirst();
            var firstJob = todayScheduledJobs.getFirst();
            if ("FAILED".equals(firstJob.state()) && "COLLECTING".equals(firstJob.phase())) {
                if (!schedule.catchUpToday()) {
                    if (nowMinute < retryEndMinute && !hasAnyPendingFees()) {
                        return "RETRY_PENDING";
                    }
                } else {
                    var anchor = firstJob.completedAt() != null ? firstJob.completedAt() : firstAttempt.createdAt();
                    if (anchor != null && anchor.plusMinutes(schedule.retryDelayMinutes())
                            .toInstant(ZoneOffset.UTC).atZone(ZoneId.of("Asia/Shanghai")).toLocalDate().equals(today)
                            && !hasAnyPendingFees()) {
                        return "RETRY_PENDING";
                    }
                }
            }
        }
        if (!todayScheduledJobs.isEmpty()) {
            return "FAILED";
        }
        if (nowMinute < startMinute + schedule.windowMinutes()) {
            return "WAITING_WINDOW";
        }
        return schedule.catchUpToday() ? "CATCH_UP_PENDING" : "MISSED_WINDOW";
    }

    private static TrendJobRecord findJob(List<TrendJobRecord> recent, String jobId) {
        if (recent == null || jobId == null) return null;
        for (var item : recent) {
            if (jobId.equals(item.id())) return item;
        }
        return null;
    }

    /**
     * 人工费用处理必须与新任务受理/运行互斥；调用方先锁屋主，持有本槽直到审计和账本一起提交。
     * 不单独开启后立即提交事务，避免释放槽后才修改计费状态；过期任务只标中断不重放。
     * @return 同一数据库的UTC时间，供人工处理的五分钟窗口判断
     */
    public LocalDateTime lockIdleForFeeResolution() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) throw new IllegalStateException("Fee resolution requires an outer transaction");
        var slot = slot(); var now = mapper.now();
        if (recover(slot, now) != null) throw new BusinessException(ErrorCode.CONFLICT, "请等待当前采集任务结束后再处理费用");
        return now;
    }

    /** 单工作线程领取持久QUEUED；过期RUNNING只标中断，绝不重放可能已经计费的执行。 */
    public TrendJobRecord claim() {
        requireReady();
        return transaction.execute(status -> {
            var slot = slot(); var now = mapper.now();
            var job = recover(slot, now);
            if (job == null || !"QUEUED".equals(job.state())) return null;
            // 多实例可能只在部分节点启用定时；无资格的节点不能先抢走系统任务再将其误标中断。
            if (job.actorId() == null && (!schedule.ready() || scheduled == null)) return null;
            if (mapper.start(job.id(), now, earlier(now.plusMinutes(2), job.deadline())) != 1) throw conflict();
            return mapper.lockJob(job.id());
        });
    }

    /** 每个外部请求前在短事务中核对最新角色及执行权；不依赖只在MVC生效的注解。 */
    public void guard(TrendJobRecord job) { checked(job, null, false); }

    /** 心跳只能延续尚未过期的同代执行，不能复活已被新实例回收的任务。 */
    public void heartbeat(TrendJobRecord job) { checked(job, null, true); }

    /** 可观察阶段在启动对应工作前写入；阶段不能由用户任意指定。 */
    public void advance(TrendJobRecord job, String phase) {
        if (!Set.of("ANALYZING", "PUBLISHING").contains(phase)) throw new IllegalArgumentException("Unsupported job phase");
        checked(job, phase, false);
    }

    /** 单槽检查、不可变版本、公开指针、终结和释放同事务，旧任务无法抢在新版本之后发布。 */
    public TrendReportVO publish(TrendJobRecord job, TrendCollection collection) {
        requireReady();
        return transaction.execute(status -> {
            authorize(job);
            var slot = slot(); var now = mapper.now();
            current(job, slot, now);
            var report = archive.publish(job.id(), collection);
            finish(job, report.insightComplete() ? "SUCCEEDED" : "PARTIAL", report.reportId(), null, now);
            return report;
        });
    }

    /** 失败清理只匹配槽和代数；不因旧线程晚退出而伤及新任务，原因只允许固定白名单。 */
    public void fail(TrendJobRecord job, boolean interrupted) {
        transaction.executeWithoutResult(status -> {
            var slot = slot();
            if (!job.id().equals(slot.activeId()) || job.generation() != slot.generation()) return;
            finish(job, interrupted ? "INTERRUPTED" : "FAILED", null,
                    interrupted ? "EXECUTION_REVOKED" : "EXECUTION_FAILED", mapper.now());
        });
    }

    private void checked(TrendJobRecord job, String phase, boolean heartbeat) {
        if (Thread.currentThread().isInterrupted()) throw new TrendExecutionLost();
        try {
            requireReady();
            transaction.executeWithoutResult(status -> {
                authorize(job);
                var slot = slot(); var now = mapper.now();
                var current = current(job, slot, now);
                if (phase != null && mapper.phase(job.id(), job.generation(), phase) != 1) throw conflict();
                if (heartbeat && mapper.heartbeat(job.id(), job.generation(), earlier(now.plusMinutes(2), current.deadline())) != 1) throw conflict();
            });
        } catch (RuntimeException failure) { throw new TrendExecutionLost(); }
    }

    private TrendJobRecord current(TrendJobRecord expected, TrendJobSlot slot, LocalDateTime now) {
        if (!expected.id().equals(slot.activeId()) || expected.generation() != slot.generation()) throw new TrendExecutionLost();
        var current = mapper.lockJob(expected.id());
        if (current == null || current.generation() != expected.generation() || !"RUNNING".equals(current.state())
                || current.leaseUntil() == null || !now.isBefore(current.leaseUntil()) || !now.isBefore(current.deadline())) throw new TrendExecutionLost();
        return current;
    }

    private void authorize(TrendJobRecord job) {
        if (job.actorId() != null && job.credentialVersion() != null) {
            owners.lockActor(job.actorId(), job.credentialVersion());
            return;
        }
        if (job.actorId() != null || job.credentialVersion() != null || !schedule.ready() || scheduled == null) throw new TrendExecutionLost();
        var intent = scheduled.byJob(job.id());
        if (intent == null || !intent.createdAt().equals(job.createdAt()) || !intent.periodDate().equals(
                job.createdAt().toInstant(ZoneOffset.UTC).atZone(ZoneId.of("Asia/Shanghai")).toLocalDate())) throw new TrendExecutionLost();
    }

    private TrendJobRecord recover(TrendJobSlot slot, LocalDateTime now) {
        if (slot.activeId() == null) return null;
        var job = mapper.lockJob(slot.activeId());
        if (job == null || job.generation() != slot.generation()) throw conflict();
        if (!now.isBefore(job.deadline()) || "RUNNING".equals(job.state())
                && (job.leaseUntil() == null || !now.isBefore(job.leaseUntil()))) {
            finish(job, "INTERRUPTED", null, "LEASE_EXPIRED", now);
            return null;
        }
        if (!Set.of("QUEUED", "RUNNING").contains(job.state())) throw conflict();
        return job;
    }
    private TrendJobSlot slot() {
        var slot = mapper.lockSlot(); if (slot == null) throw new BusinessException(ErrorCode.SERVICE_UNAVAILABLE); return slot;
    }
    private void finish(TrendJobRecord job, String state, String report, String reason, LocalDateTime now) {
        if (mapper.finish(job.id(), job.generation(), state, report, reason, now) != 1
                || mapper.release(job.id(), job.generation()) != 1) throw conflict();
    }
    private void requireReady() {
        if (!module.enabled() || !jobs.enabled()) throw new BusinessException(ErrorCode.SERVICE_UNAVAILABLE, "技术雷达任务尚未启用");
    }
    private TrendJobVO view(TrendJobRecord job) {
        return view(job, true);
    }
    private TrendJobVO view(TrendJobRecord job, boolean includeSummary) {
        return new TrendJobVO(job.id(), job.state(), job.phase(), job.aiRequested(), instant(job.createdAt()), instant(job.startedAt()),
                instant(job.completedAt()), instant(job.deadline()), job.reportId(), job.reason(), job.actorId() == null ? "SCHEDULED" : "MANUAL",
                includeSummary && job.reportId() != null ? archive.summary(job.reportId()) : null);
    }
    private static Instant instant(LocalDateTime value) { return value == null ? null : value.toInstant(ZoneOffset.UTC); }
    private static LocalDateTime earlier(LocalDateTime a, LocalDateTime b) { return a.isBefore(b) ? a : b; }
    private static BusinessException conflict() { return new BusinessException(ErrorCode.CONFLICT, "任务执行状态已变化"); }
}
