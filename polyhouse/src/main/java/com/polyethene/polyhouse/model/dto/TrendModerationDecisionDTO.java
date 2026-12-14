package com.polyethene.polyhouse.model.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 屋主执行内容治理决定（屏蔽隐藏 / 保留放行 / 取消屏蔽）的请求体。
 * 支持从后台队列按 repoKey 精准操作，也支持在详情页或手动弹窗直接传 fullName（或 GitHub 链接）。
 */
public record TrendModerationDecisionDTO(
        /** 规范仓库主键（可选，存在时优先定位已有记录）。 */
        @Size(max = 220, message = "仓库主键过长")
        String repoKey,
        /** GitHub 仓库稳定数字 ID（可选，用于跨改名识别）。 */
        @Pattern(regexp = "^[1-9][0-9]{0,18}$", message = "仓库 ID 格式无效")
        String repositoryId,
        /** 仓库全名 owner/repo 或 GitHub 仓库链接（新建屏蔽时必填）。 */
        @Size(max = 260, message = "仓库名称或链接过长")
        String fullName,
        /** 治理动作白名单：BLOCK（屏蔽隐藏）、APPROVE（保留放行）、UNBLOCK（取消屏蔽恢复展示）。 */
        @NotBlank(message = "治理动作不能为空")
        @Pattern(regexp = "^(BLOCK|APPROVE|UNBLOCK)$", message = "治理动作仅支持 BLOCK、APPROVE 或 UNBLOCK")
        String action,
        /** 屋主备注（可选，最长 200 字符）。 */
        @Size(max = 200, message = "备注最多 200 字符")
        String note
) {
}
