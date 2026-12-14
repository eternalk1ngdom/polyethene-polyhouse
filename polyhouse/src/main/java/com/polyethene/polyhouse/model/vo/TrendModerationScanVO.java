package com.polyethene.polyhouse.model.vo;

/**
 * 屋主一键「扫描存量仓库」后的统计回执视图（零 AI 费用、绝不自动删除或隐藏）。
 */
public record TrendModerationScanVO(
        /** 007 内容治理表是否可用。 */
        boolean tableAvailable,
        /** 005 存量项目目录表是否可用。 */
        boolean catalogAvailable,
        /** 本次扫描的存量去重仓库总数。 */
        int scannedCount,
        /** 本次新命中并写入待核查队列的仓库数。 */
        int newlyFlaggedCount,
        /** 命中规则但此前已入队列/已处理的仓库数。 */
        int alreadyTrackedCount,
        /** 扫描后的待核查队列总数。 */
        long pendingCount,
        /** 面向屋主的清晰结果摘要。 */
        String message
) {
}
