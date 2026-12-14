package com.polyethene.polyhouse.model.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;

/**
 * 屋主内容治理队列查询参数（严格白名单状态与有界分页）。
 */
public record TrendModerationQueryDTO(
        /** 治理状态白名单：默认 PENDING_REVIEW，支持 BLOCKED / APPROVED。 */
        @Pattern(regexp = "^(PENDING_REVIEW|BLOCKED|APPROVED)$", message = "治理状态仅支持 PENDING_REVIEW、BLOCKED 或 APPROVED")
        String status,
        /** 页码（从 1 开始，最大 100）。 */
        @Min(value = 1, message = "页码最小为 1")
        @Max(value = 100, message = "页码超出允许范围")
        Integer page,
        /** 每页条数（1～50，默认 20）。 */
        @Min(value = 1, message = "每页条数最小为 1")
        @Max(value = 50, message = "每页最多 50 条")
        Integer size
) {
    /** 返回归一化后的查询状态。 */
    public String resolvedStatus() {
        return status == null || status.isBlank() ? "PENDING_REVIEW" : status;
    }

    /** 返回归一化后的页码。 */
    public int resolvedPage() {
        return page == null ? 1 : page;
    }

    /** 返回归一化后的每页条数。 */
    public int resolvedSize() {
        return size == null ? 20 : size;
    }
}
