package com.polyethene.polyhouse.model.vo;

import java.util.List;

/**
 * 屋主「内容治理」队列与三态计数响应视图；旧库未迁 007 时 tableAvailable=false 温和降级。
 */
public record TrendModerationListVO(
        /** 目标库是否已完成 007 内容治理表迁移。 */
        boolean tableAvailable,
        /** 待核查数量（用于导航栏与速览带徽标）。 */
        long pendingCount,
        /** 已屏蔽数量。 */
        long blockedCount,
        /** 已放行数量。 */
        long approvedCount,
        /** 当前查询的状态标签。 */
        String status,
        /** 当前页码。 */
        int page,
        /** 每页条数。 */
        int size,
        /** 当前状态总条目数。 */
        long total,
        /** 是否存在下一页。 */
        boolean hasMore,
        /** 当前页治理记录列表。 */
        List<TrendModerationItemVO> items
) {
    /** 冻结列表确保对外响应不可变。 */
    public TrendModerationListVO {
        items = items == null ? List.of() : List.copyOf(items);
    }

    /** 构造旧库未迁 007 时的安全降级空视图（零 500 错）。 */
    public static TrendModerationListVO unavailable(String status, int page, int size) {
        return new TrendModerationListVO(false, 0, 0, 0, status, page, size, 0, false, List.of());
    }
}
