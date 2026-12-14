package com.polyethene.polyhouse.model.entity;

/**
 * 内容治理三态聚合计数投影（映射 GROUP BY status 查询结果）。
 */
public record TrendModerationStatusCount(String status, long count) {
}
