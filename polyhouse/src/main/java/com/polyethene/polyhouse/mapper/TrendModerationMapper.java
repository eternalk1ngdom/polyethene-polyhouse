package com.polyethene.polyhouse.mapper;

import com.polyethene.polyhouse.model.entity.TrendModerationStatusCount;
import com.polyethene.polyhouse.model.entity.TrendRepoModerationRecord;
import org.apache.ibatis.annotations.*;

import java.util.List;

/**
 * 星潮 007 内容治理单表持久层（tool_trend_repo_moderation）。
 * 全程严格参数绑定与 3 秒读超时保护；旧库未迁 007 时由上层服务捕获 BadSqlGrammarException 优雅降级。
 */
@Mapper
public interface TrendModerationMapper {

    /** 仅查询当前已屏蔽仓库的轻量身份字段，供进程内黑名单热缓存构建。 */
    @Select("""
        SELECT repo_key, repository_id, full_name, status, detect_source,
               matched_signals, note, first_seen_date, created_at, updated_at, reviewed_at
        FROM tool_trend_repo_moderation
        WHERE status = 'BLOCKED'
        """)
    @Options(timeout = 3)
    List<TrendRepoModerationRecord> findAllBlocked();

    /** 统计三态（PENDING_REVIEW / BLOCKED / APPROVED）各自条目数，供发布台徽标与分段胶囊展示。 */
    @Select("""
        SELECT status, COUNT(*) AS count
        FROM tool_trend_repo_moderation
        GROUP BY status
        """)
    @Options(timeout = 3)
    List<TrendModerationStatusCount> countByStatus();

    /** 按指定状态倒序分页读取治理队列。 */
    @Select("""
        SELECT repo_key, repository_id, full_name, status, detect_source,
               matched_signals, note, first_seen_date, created_at, updated_at, reviewed_at
        FROM tool_trend_repo_moderation
        WHERE status = #{status}
        ORDER BY updated_at DESC, created_at DESC
        LIMIT #{limit} OFFSET #{offset}
        """)
    @Options(timeout = 3)
    List<TrendRepoModerationRecord> findByStatus(@Param("status") String status,
                                                 @Param("limit") int limit,
                                                 @Param("offset") int offset);

    /** 统计指定状态总数。 */
    @Select("SELECT COUNT(*) FROM tool_trend_repo_moderation WHERE status = #{status}")
    @Options(timeout = 3)
    long countBySingleStatus(@Param("status") String status);

    /** 按规范主键查询单条治理记录。 */
    @Select("""
        SELECT repo_key, repository_id, full_name, status, detect_source,
               matched_signals, note, first_seen_date, created_at, updated_at, reviewed_at
        FROM tool_trend_repo_moderation
        WHERE repo_key = #{repoKey}
        """)
    @Options(timeout = 3)
    TrendRepoModerationRecord findByRepoKey(@Param("repoKey") String repoKey);

    /** 按仓库全名不区分大小写反查最近记录，防止同仓因有无 repositoryId 产生重复行。 */
    @Select("""
        SELECT repo_key, repository_id, full_name, status, detect_source,
               matched_signals, note, first_seen_date, created_at, updated_at, reviewed_at
        FROM tool_trend_repo_moderation
        WHERE LOWER(full_name) = LOWER(#{fullName})
        ORDER BY updated_at DESC
        LIMIT 1
        """)
    @Options(timeout = 3)
    TrendRepoModerationRecord findLatestByFullName(@Param("fullName") String fullName);

    /**
     * 幂等写入待核查标旗记录：若该 repo_key 已存在（无论处于待核查、已屏蔽或已放行），绝不覆盖屋主既有决定。
     */
    @Insert("""
        INSERT IGNORE INTO tool_trend_repo_moderation (
            repo_key, repository_id, full_name, status, detect_source,
            matched_signals, note, first_seen_date, created_at, updated_at, reviewed_at
        ) VALUES (
            #{repoKey}, #{repositoryId}, #{fullName}, #{status}, #{detectSource},
            #{matchedSignals}, #{note}, #{firstSeenDate}, #{createdAt}, #{updatedAt}, #{reviewedAt}
        )
        """)
    int insertPendingIfAbsent(TrendRepoModerationRecord record);

    /**
     * 屋主执行拍板决定（屏蔽/放行/取消屏蔽）时幂等落库，保留既有 matched_signals 与 first_seen_date 审计线索。
     */
    @Insert("""
        INSERT INTO tool_trend_repo_moderation (
            repo_key, repository_id, full_name, status, detect_source,
            matched_signals, note, first_seen_date, created_at, updated_at, reviewed_at
        ) VALUES (
            #{repoKey}, #{repositoryId}, #{fullName}, #{status}, #{detectSource},
            #{matchedSignals}, #{note}, #{firstSeenDate}, #{createdAt}, #{updatedAt}, #{reviewedAt}
        )
        ON DUPLICATE KEY UPDATE
            repository_id = COALESCE(#{repositoryId}, repository_id),
            full_name = #{fullName},
            status = #{status},
            note = #{note},
            first_seen_date = COALESCE(first_seen_date, #{firstSeenDate}),
            updated_at = #{updatedAt},
            reviewed_at = #{reviewedAt}
        """)
    int upsertDecision(TrendRepoModerationRecord record);
}
