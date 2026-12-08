package com.polyethene.polyhouse.service.trend;

import com.polyethene.polyhouse.model.vo.TrendProjectVO;

/**
 * 星潮「早期潜力仓 / 新星起势」单一权威确定性判定规则（无状态纯函数）。
 * 供派生双表写入、历史回填、日刊视图及资料库筛选共同复用，严禁在多处硬编码第二套阈值。
 */
public final class TrendRisingStarRule {
    /** 规则一（初露锋芒）总星标上限（含）。 */
    public static final long EARLY_SPARK_MAX_TOTAL_STARS = 1_500L;
    /** 规则一（初露锋芒）单日新增星标下限（含）。 */
    public static final long EARLY_SPARK_MIN_STARS_ADDED = 150L;
    /** 规则二（高速起势）总星标上限（含）。 */
    public static final long RAPID_SURGE_MAX_TOTAL_STARS = 5_000L;
    /** 规则二（高速起势）单日新增星标下限（含）。 */
    public static final long RAPID_SURGE_MIN_STARS_ADDED = 300L;

    /** 命中初露锋芒分支的稳定原因代号。 */
    public static final String REASON_EARLY_SPARK = "EARLY_SPARK";
    /** 命中高速起势分支的稳定原因代号。 */
    public static final String REASON_RAPID_SURGE = "RAPID_SURGE";

    private TrendRisingStarRule() { }

    /**
     * 判断给定星标与归档状态是否满足早期潜力仓标准。
     * 前置条件：总星与新增星均非空且非负，且仓库未被明确标记为已归档。
     * @param totalStars 仓库总星标数，未知为 null
     * @param starsAdded 当期新增星标数，未知为 null
     * @param archived GitHub 归档标记，明确为 true 时排除，null 表示未知不误杀
     * @return true 表示命中早期潜力仓规则
     */
    public static boolean isRisingStar(Long totalStars, Long starsAdded, Boolean archived) {
        return matchReason(totalStars, starsAdded, archived) != null;
    }

    /** 基于单条日报项目快照直接判定是否为早期潜力仓。 */
    public static boolean isRisingStar(TrendProjectVO project) {
        if (project == null) {
            return false;
        }
        return isRisingStar(project.totalStars(), project.starsAdded(), project.archived());
    }

    /**
     * 返回命中的潜力仓判定分支代号，未命中返回 null。
     * 规则一（初露锋芒）：totalStars <= 1500 且 starsAdded >= 150；
     * 规则二（高速起势）：totalStars <= 5000 且 starsAdded >= 300 且单日涨星占比 >= 10%（starsAdded * 10 >= totalStars）。
     */
    public static String matchReason(Long totalStars, Long starsAdded, Boolean archived) {
        if (totalStars == null || starsAdded == null || totalStars < 0L || starsAdded < 0L) {
            return null;
        }
        if (Boolean.TRUE.equals(archived)) {
            return null;
        }
        if (totalStars <= EARLY_SPARK_MAX_TOTAL_STARS && starsAdded >= EARLY_SPARK_MIN_STARS_ADDED) {
            return REASON_EARLY_SPARK;
        }
        // 使用向上取整除 10 判定 starsAdded * 10 >= totalStars，既避免浮点误差又杜绝长整型乘法溢出。
        long tenPercentThreshold = (totalStars + 9L) / 10L;
        if (totalStars <= RAPID_SURGE_MAX_TOTAL_STARS
                && starsAdded >= RAPID_SURGE_MIN_STARS_ADDED
                && starsAdded >= tenPercentThreshold) {
            return REASON_RAPID_SURGE;
        }
        return null;
    }
}
