package com.polyethene.polyhouse.service;

import com.polyethene.polyhouse.common.annotation.RequireRole;
import com.polyethene.polyhouse.common.constant.UserRoleEnum;
import com.polyethene.polyhouse.config.TrendPeriodBoardProperties;
import com.polyethene.polyhouse.config.TrendProperties;
import com.polyethene.polyhouse.model.vo.TrendPeriodBoardSyncVO;
import com.polyethene.polyhouse.service.trend.TrendPeriodBoardKeys;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * GitHub 官方周榜/月榜低频自动采编调度器：
 * 每周一早间（北京 07:00 起）自动采编一次当周榜，每月 1 日早间（北京 07:15 起）自动采编一次当月榜；
 * 同周期严格幂等防重并走内存短路免查库，同时尊重星潮自动采集急停开关。
 */
@Component
public class TrendPeriodBoardScheduler {
    private static final Logger LOGGER = LoggerFactory.getLogger(TrendPeriodBoardScheduler.class);

    private final TrendPeriodBoardService service;
    private final TrendJobStore jobStore;
    private final boolean enabled;
    private final Clock clock;
    private volatile String confirmedWeeklyPeriod;
    private volatile String confirmedMonthlyPeriod;

    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "trend-period-board");
        thread.setDaemon(true);
        return thread;
    });

    /** 生产默认装配：仅当星潮总闸与周期榜自动开关同时启用时生效。 */
    @Autowired
    public TrendPeriodBoardScheduler(TrendPeriodBoardService service,
                                     @Autowired(required = false) TrendJobStore jobStore,
                                     TrendProperties module,
                                     TrendPeriodBoardProperties properties,
                                     Clock clock) {
        this.service = service;
        this.jobStore = jobStore;
        this.enabled = module != null && module.enabled() && properties != null && properties.autoEnabled();
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    /** 延迟 20 秒首检、之后每 5 分钟低频巡检一次；当期确认已入库后走内存短路零查库。 */
    @PostConstruct
    public void start() {
        if (enabled) {
            timer.scheduleWithFixedDelay(this::tick, 20, 300, TimeUnit.SECONDS);
        }
    }

    /** 注解声明算力性质；单测可直接注入可控时钟验证周一/每月 1 日触发、内存短路与急停跳过。 */
    @RequireRole(UserRoleEnum.INSIDER)
    public void tick() {
        if (!enabled || timer.isShutdown()) {
            return;
        }
        if (jobStore != null && jobStore.isSchedulePaused()) {
            return;
        }
        Instant now = clock.instant();
        checkOne(TrendPeriodBoardKeys.TYPE_WEEKLY, now, confirmedWeeklyPeriod, true);
        checkOne(TrendPeriodBoardKeys.TYPE_MONTHLY, now, confirmedMonthlyPeriod, false);
    }

    private void checkOne(String boardType, Instant now, String confirmed, boolean weekly) {
        String currentKey = TrendPeriodBoardKeys.currentPeriodKey(boardType, now);
        if (currentKey.equals(confirmed)) {
            return;
        }
        if (!TrendPeriodBoardKeys.isAutoWindowOpen(boardType, now)) {
            return;
        }
        try {
            TrendPeriodBoardSyncVO result = service.syncIfAbsentForSchedule(boardType);
            if (result != null && (TrendPeriodBoardSyncVO.OUTCOME_PUBLISHED.equals(result.outcome())
                    || TrendPeriodBoardSyncVO.OUTCOME_ALREADY_EXISTS.equals(result.outcome()))) {
                if (weekly) {
                    confirmedWeeklyPeriod = currentKey;
                } else {
                    confirmedMonthlyPeriod = currentKey;
                }
            }
        } catch (RuntimeException failure) {
            LOGGER.warn("Trend period board auto-sync skipped (boardType={}, type={})",
                    boardType, failure.getClass().getSimpleName());
        }
    }

    /** 应用关闭时立即释放守护线程。 */
    @PreDestroy
    public void close() {
        timer.shutdownNow();
    }
}
