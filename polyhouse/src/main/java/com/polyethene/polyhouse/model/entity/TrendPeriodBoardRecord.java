package com.polyethene.polyhouse.model.entity;

import java.time.LocalDateTime;

/**
 * tool_trend_period_board 表持久实体，仅供 Mapper 与 Service 内部读写，绝不直接暴露给 Controller。
 *
 * @param boardType          榜单类型（WEEKLY / MONTHLY）
 * @param periodKey          期号键（YYYY-Www / YYYY-MM）
 * @param capturedAt         上游采集开始时间（UTC）
 * @param publishedAt        发布入库时间（UTC）
 * @param sourceUrl          固定白名单上游 URL
 * @param itemCount          收录项目总数
 * @param reusedInsightCount 复用站内解读条目数
 * @param freshInsightCount  本次限量新补解读条目数
 * @param newFaceCount       从未现身站内日榜目录的慢热新面孔数
 * @param payload            不可变当期榜单条目 JSON 数组快照
 */
public record TrendPeriodBoardRecord(String boardType,
                                     String periodKey,
                                     LocalDateTime capturedAt,
                                     LocalDateTime publishedAt,
                                     String sourceUrl,
                                     int itemCount,
                                     int reusedInsightCount,
                                     int freshInsightCount,
                                     int newFaceCount,
                                     String payload) {
}
