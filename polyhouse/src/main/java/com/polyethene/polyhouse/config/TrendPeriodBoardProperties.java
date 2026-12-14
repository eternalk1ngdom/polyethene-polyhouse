package com.polyethene.polyhouse.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

/**
 * GitHub 官方周榜/月榜低耗采编配置：
 * 通用默认关闭自动调度，生产默认开启每周一早间周榜与每月 1 日早间月榜自动采编，
 * 单次未收录慢热新面孔补解读上限默认 5 仓（可设为 0 切换严格零额外 AI 费用模式）。
 *
 * @param autoEnabled          是否启用每周一/每月 1 日自动周期采编（生产默认 true，通用默认 false）
 * @param maxNewInsightsPerRun 单次周/月榜补解读慢热新面孔上限（0～25，默认 5；0 表示严格 0 元仅复用站内解读）
 * @param manualCooldownSeconds 屋主手动触发同周期/连续采编冷却秒数（10～3600，默认 60）
 */
@ConfigurationProperties("polyhouse.trend.period-board")
public record TrendPeriodBoardProperties(boolean autoEnabled,
                                         Integer maxNewInsightsPerRun,
                                         Integer manualCooldownSeconds) {
    /** 缺省补齐安全边界值；越界配置不放行失控 AI 费用。 */
    @ConstructorBinding
    public TrendPeriodBoardProperties {
        maxNewInsightsPerRun = maxNewInsightsPerRun == null ? 5 : maxNewInsightsPerRun;
        manualCooldownSeconds = manualCooldownSeconds == null ? 60 : manualCooldownSeconds;
    }

    /** 便捷 2 参构造，沿用默认 60 秒手动触发冷却。 */
    public TrendPeriodBoardProperties(boolean autoEnabled, Integer maxNewInsightsPerRun) {
        this(autoEnabled, maxNewInsightsPerRun, 60);
    }

    /** 返回合法钳位后的单次补解读上限（0～25）；配置非法负数或超 25 时自动钳回安全范围。 */
    public int resolvedMaxNewInsights() {
        return Math.max(0, Math.min(25, maxNewInsightsPerRun));
    }

    /** 返回合法钳位后的手动触发冷却秒数（10～3600）。 */
    public int resolvedManualCooldownSeconds() {
        return Math.max(10, Math.min(3600, manualCooldownSeconds));
    }
}
