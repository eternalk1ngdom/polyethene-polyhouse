package com.polyethene.polyhouse.model.vo;

/**
 * 屋主执行屏蔽 / 放行 / 取消屏蔽后的操作回执视图。
 */
public record TrendModerationDecisionVO(
        /** 目标库 007 治理表是否可用。 */
        boolean tableAvailable,
        /** 实际落库后的治理状态（BLOCKED / APPROVED）。 */
        String status,
        /** 规范治理主键。 */
        String repoKey,
        /** 仓库全名。 */
        String fullName,
        /** 更新后的待核查总数，方便前端同步刷新徽标。 */
        long pendingCount,
        /** 更新后的已屏蔽总数。 */
        long blockedCount,
        /** 更新后的已放行总数。 */
        long approvedCount,
        /** 面向屋主的简明结果说明。 */
        String message
) {
}
