package com.polyethene.polyhouse.model.entity;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 星潮内容治理记录实体（映射 tool_trend_repo_moderation 表，仅限持久层与服务内部流转）。
 */
public record TrendRepoModerationRecord(
        String repoKey,
        String repositoryId,
        String fullName,
        String status,
        String detectSource,
        String matchedSignals,
        String note,
        LocalDate firstSeenDate,
        LocalDateTime createdAt,
        LocalDateTime updatedAt,
        LocalDateTime reviewedAt
) {
}
