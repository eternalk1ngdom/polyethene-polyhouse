package com.polyethene.polyhouse.mapper;

import com.polyethene.polyhouse.model.entity.TrendPeriodBoardRecord;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/**
 * 星潮 006 官方周/月榜快照持久层（tool_trend_period_board）。
 * 所有 SQL 参数均严格使用 #{} 绑定；旧库未迁移 006 时由上层服务捕获 BadSqlGrammarException 优雅降级。
 */
@Mapper
public interface TrendPeriodBoardMapper {
    /**
     * 插入单期不可变官方周/月榜快照；利用主键 (board_type, period_key) 防止并发重复覆盖，
     * 不使用 INSERT IGNORE 以免静默吞掉 CHECK 约束或字段截断异常，由上层仅对 DuplicateKeyException 做幂等处理。
     * @return 1 表示本次成功写入新期号
     */
    @Insert("""
        INSERT INTO tool_trend_period_board (
            board_type, period_key, captured_at, published_at, source_url,
            item_count, reused_insight_count, fresh_insight_count, new_face_count, payload
        ) VALUES (
            #{boardType}, #{periodKey}, #{capturedAt}, #{publishedAt}, #{sourceUrl},
            #{itemCount}, #{reusedInsightCount}, #{freshInsightCount}, #{newFaceCount}, #{payload}
        )
        """)
    int insert(TrendPeriodBoardRecord record);

    /**
     * 原位补齐当期快照中暂缺的中文精读：仅更新解读正文、复用/新补计数与发布时间，
     * 严格保留原抓榜时间、来源地址、条目总数与独有项目数，绝不重排或覆写原始榜单快照。
     * @return 受影响行数（1 表示原位更新成功）
     */
    @Update("""
        UPDATE tool_trend_period_board
        SET published_at = #{publishedAt},
            reused_insight_count = #{reusedInsightCount},
            fresh_insight_count = #{freshInsightCount},
            payload = #{payload}
        WHERE board_type = #{boardType} AND period_key = #{periodKey}
        """)
    @Options(timeout = 3)
    int updateBackfilledInsights(TrendPeriodBoardRecord record);

    /** 查询指定周期类型与期号的完整快照记录。 */
    @Select("""
        SELECT board_type, period_key, captured_at, published_at, source_url,
               item_count, reused_insight_count, fresh_insight_count, new_face_count, payload
        FROM tool_trend_period_board
        WHERE board_type = #{boardType} AND period_key = #{periodKey}
        """)
    @Options(timeout = 3)
    TrendPeriodBoardRecord findByTypeAndPeriod(@Param("boardType") String boardType,
                                               @Param("periodKey") String periodKey);

    /** 查询指定周期类型最新一期完整快照记录（走 idx_period_board_latest 索引）。 */
    @Select("""
        SELECT board_type, period_key, captured_at, published_at, source_url,
               item_count, reused_insight_count, fresh_insight_count, new_face_count, payload
        FROM tool_trend_period_board
        WHERE board_type = #{boardType}
        ORDER BY period_key DESC
        LIMIT 1
        """)
    @Options(timeout = 3)
    TrendPeriodBoardRecord findLatest(@Param("boardType") String boardType);

    /** 仅查询指定周期类型最新一期轻量元数据（不读取 payload JSON），供发布台与调度探活省内存。 */
    @Select("""
        SELECT board_type, period_key, captured_at, published_at, source_url,
               item_count, reused_insight_count, fresh_insight_count, new_face_count, NULL AS payload
        FROM tool_trend_period_board
        WHERE board_type = #{boardType}
        ORDER BY period_key DESC
        LIMIT 1
        """)
    @Options(timeout = 3)
    TrendPeriodBoardRecord findLatestSummary(@Param("boardType") String boardType);

    /** 仅检查指定周期与期号是否已发布，供自动调度与手动触发防重快速短路。 */
    @Select("""
        SELECT board_type, period_key, captured_at, published_at, source_url,
               item_count, reused_insight_count, fresh_insight_count, new_face_count, NULL AS payload
        FROM tool_trend_period_board
        WHERE board_type = #{boardType} AND period_key = #{periodKey}
        """)
    @Options(timeout = 3)
    TrendPeriodBoardRecord findSummaryByTypeAndPeriod(@Param("boardType") String boardType,
                                                      @Param("periodKey") String periodKey);

    /** 倒序列出某周期最近已发布的期号列表（上限受调用方限制为最多 52 期）。 */
    @Select("""
        SELECT period_key
        FROM tool_trend_period_board
        WHERE board_type = #{boardType}
        ORDER BY period_key DESC
        LIMIT #{limit}
        """)
    @Options(timeout = 3)
    List<String> listPeriodKeys(@Param("boardType") String boardType, @Param("limit") int limit);
}
