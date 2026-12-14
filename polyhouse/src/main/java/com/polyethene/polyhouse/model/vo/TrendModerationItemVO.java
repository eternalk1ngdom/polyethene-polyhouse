package com.polyethene.polyhouse.model.vo;

import java.time.Instant;
import java.time.LocalDate;

/**
 * 屋主「内容治理」单条仓库脱敏视图。
 */
public record TrendModerationItemVO(
        /** 规范治理主键（id:<repositoryId> 或 name:<小写fullName>）。 */
        String repoKey,
        /** GitHub 稳定数字 ID（可空）。 */
        String repositoryId,
        /** 仓库全名 owner/repo。 */
        String fullName,
        /** GitHub 仓库直达链接。 */
        String repoUrl,
        /** 当前治理状态：PENDING_REVIEW / BLOCKED / APPROVED。 */
        String status,
        /** 来源：AUTO_RULE（规则自动标旗）或 MANUAL（屋主手动）。 */
        String detectSource,
        /** 命中的规则证据摘要（可空）。 */
        String matchedSignals,
        /** 屋主备注（可空）。 */
        String note,
        /** 站内首次现身期号日期（可空）。 */
        LocalDate firstSeenDate,
        /** 站内最近现身期号日期（来自 005 目录表，可空）。 */
        LocalDate latestPeriodDate,
        /** 站内中文一句话定位（来自 005 目录表，可空）。 */
        String oneLiner,
        /** 仓库简介（来自 005 目录表，可空）。 */
        String description,
        /** 首次入队时间（UTC）。 */
        Instant createdAt,
        /** 最近更新时间（UTC）。 */
        Instant updatedAt,
        /** 最后人工拍板时间（UTC，待核查时为 null）。 */
        Instant reviewedAt
) {
}
