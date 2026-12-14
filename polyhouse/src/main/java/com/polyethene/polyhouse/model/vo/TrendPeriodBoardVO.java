package com.polyethene.polyhouse.model.vo;

import java.time.Instant;
import java.util.List;

/**
 * 公开只读官方周榜/月榜完整返回视图（旧库未迁 006 时安全返回 BOARD_UNAVAILABLE 零 500 报错）。
 *
 * @param status             状态码：READY / EMPTY / NOT_FOUND / BOARD_UNAVAILABLE
 * @param boardType          请求的榜单类型（WEEKLY / MONTHLY）
 * @param periodKey          实际返回的期号键；无数据时为 null
 * @param capturedAt         上游采集时间（UTC），无数据时为 null
 * @param publishedAt        发布时间（UTC），无数据时为 null
 * @param sourceUrl          固定白名单上游来源 URL，无数据时为 null
 * @param itemCount          收录项目总数
 * @param reusedInsightCount 复用站内解读条目数
 * @param freshInsightCount  限量新补解读条目数
 * @param newFaceCount       慢热新面孔数
 * @param availablePeriods   当前周期最近已归档期号列表（倒序，最多 52 期），供前端期号切换器直接渲染
 * @param items              当期榜单条目列表
 */
public record TrendPeriodBoardVO(String status,
                                 String boardType,
                                 String periodKey,
                                 Instant capturedAt,
                                 Instant publishedAt,
                                 String sourceUrl,
                                 int itemCount,
                                 int reusedInsightCount,
                                 int freshInsightCount,
                                 int newFaceCount,
                                 List<String> availablePeriods,
                                 List<TrendPeriodBoardItemVO> items) {
    /** 正常就绪态。 */
    public static final String STATUS_READY = "READY";
    /** 006 表已迁移但尚无该周期归档数据。 */
    public static final String STATUS_EMPTY = "EMPTY";
    /** 指定期号未找到（附带当前可用期号列表便于前端提示）。 */
    public static final String STATUS_NOT_FOUND = "NOT_FOUND";
    /** 旧库尚未迁移 006_trend_period_boards.sql 的优雅降级态。 */
    public static final String STATUS_BOARD_UNAVAILABLE = "BOARD_UNAVAILABLE";

    /** 冻结集合，防止缓存共享实例被外部修改。 */
    public TrendPeriodBoardVO {
        availablePeriods = availablePeriods == null ? List.of() : List.copyOf(availablePeriods);
        items = items == null ? List.of() : List.copyOf(items);
    }

    /** 构造旧库未迁 006 时的优雅降级响应。 */
    public static TrendPeriodBoardVO unavailable(String boardType) {
        return new TrendPeriodBoardVO(STATUS_BOARD_UNAVAILABLE, boardType, null, null, null, null,
                0, 0, 0, 0, List.of(), List.of());
    }

    /** 构造该周期尚无归档期时的空态响应。 */
    public static TrendPeriodBoardVO empty(String boardType) {
        return new TrendPeriodBoardVO(STATUS_EMPTY, boardType, null, null, null, null,
                0, 0, 0, 0, List.of(), List.of());
    }

    /** 构造指定历史期号不存在时的提示响应（保留已有期号列表）。 */
    public static TrendPeriodBoardVO notFound(String boardType, String periodKey, List<String> availablePeriods) {
        return new TrendPeriodBoardVO(STATUS_NOT_FOUND, boardType, periodKey, null, null, null,
                0, 0, 0, 0, availablePeriods, List.of());
    }
}
