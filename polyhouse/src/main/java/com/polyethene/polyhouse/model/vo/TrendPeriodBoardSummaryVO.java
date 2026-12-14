package com.polyethene.polyhouse.model.vo;

import java.time.Instant;

/**
 * 单期官方周榜/月榜轻量摘要视图，供发布台控制卡状态查询与手动触发回执复用。
 *
 * @param boardType          榜单类型（WEEKLY / MONTHLY）
 * @param periodKey          期号键（YYYY-Www / YYYY-MM）
 * @param capturedAt         采集开始时间（UTC）
 * @param publishedAt        发布入库时间（UTC）
 * @param itemCount          收录项目总数
 * @param reusedInsightCount 站内复用中文解读数
 * @param freshInsightCount  限量新补中文解读数
 * @param newFaceCount       慢热新面孔数
 */
public record TrendPeriodBoardSummaryVO(String boardType,
                                        String periodKey,
                                        Instant capturedAt,
                                        Instant publishedAt,
                                        int itemCount,
                                        int reusedInsightCount,
                                        int freshInsightCount,
                                        int newFaceCount) {
}
