package com.polyethene.polyhouse.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

/**
 * 独立显式启用自动受理；默认 10 分钟窄窗口（生产可配为 90 分钟覆盖晨间 06:30～07:59 唤醒期），
 * 不把进程休眠后的任意时间当成准时执行；仅在显式开启 catchUpToday 时允许当日过点补采一次首次采集。
 * @param enabled 默认关闭，每日受理、补偿与补采都需要此总闸
 * @param dailyTime 北京 HH:mm，默认 06:30
 * @param retryDelayMinutes 首次后至少 45 分钟、至多 120 分钟，默认 45；执行总时限仍为 30 分钟
 * @param catchUpToday 是否允许过点自动补采当日首次采集，默认严格关闭（false）
 * @param windowMinutes 首次受理窗口长度（分钟），范围 10～180，默认 10；生产建议 90 对齐晨间外部唤醒
 */
@ConfigurationProperties("polyhouse.trend.schedule")
public record TrendScheduleProperties(boolean enabled, String dailyTime, Integer retryDelayMinutes,
                                      boolean catchUpToday, Integer windowMinutes) {
    /** 不改变旧配置，缺省只补本模块参数；无效值不会让定时任务偷偷运行。 */
    @ConstructorBinding
    public TrendScheduleProperties {
        dailyTime = dailyTime == null ? "06:30" : dailyTime;
        retryDelayMinutes = retryDelayMinutes == null ? 45 : retryDelayMinutes;
        windowMinutes = windowMinutes == null ? 10 : windowMinutes;
    }

    /** 兼容旧 3 参构造：默认 10 分钟窄窗口且过点自动补采当日严格关闭。 */
    public TrendScheduleProperties(boolean enabled, String dailyTime, Integer retryDelayMinutes) {
        this(enabled, dailyTime, retryDelayMinutes, false, null);
    }

    /** 兼容旧 4 参构造：默认 10 分钟窄窗口。 */
    public TrendScheduleProperties(boolean enabled, String dailyTime, Integer retryDelayMinutes, boolean catchUpToday) {
        this(enabled, dailyTime, retryDelayMinutes, catchUpToday, null);
    }

    /** 首次窗口和补偿窗口都必须位于同一北京日期，避免跨日错用首次失败事实。 */
    public boolean ready() {
        if (!enabled || !dailyTime.matches("(?:[01][0-9]|2[0-3]):[0-5][0-9]")
                || retryDelayMinutes < 45 || retryDelayMinutes > 120
                || windowMinutes < 10 || windowMinutes > 180) return false;
        return startMinute() + Math.max(windowMinutes, retryDelayMinutes + 10) <= 1440;
    }

    /** 只供已验证配置使用，整数分钟与数据库北京时间比较，不接受用户传入执行日期。 */
    public int startMinute() { return Integer.parseInt(dailyTime.substring(0, 2)) * 60 + Integer.parseInt(dailyTime.substring(3, 5)); }
}
