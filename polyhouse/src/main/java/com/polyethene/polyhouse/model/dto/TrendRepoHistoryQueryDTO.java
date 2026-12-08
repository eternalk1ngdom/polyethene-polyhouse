package com.polyethene.polyhouse.model.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 单项目站内历史轨迹公开只读查询入参。
 * 严格约束仓库全名与可选 GitHub 数字编号格式，拒绝自由拼接或异常超长输入。
 * @param fullName GitHub 仓库全名 owner/repo（必填）
 * @param repositoryId 可选 GitHub 数字稳定编号，便于改名仓库精准定位合并后的历史轨迹
 */
public record TrendRepoHistoryQueryDTO(
        @NotBlank(message = "仓库全名不能为空")
        @Size(max = 160, message = "仓库全名长度超出限制")
        @Pattern(regexp = "^[A-Za-z0-9._-]+/[A-Za-z0-9._-]+$", message = "仓库全名格式不正确")
        String fullName,
        @Size(max = 32, message = "仓库编号长度超出限制")
        @Pattern(regexp = "^[1-9][0-9]{0,18}$", message = "仓库编号格式不正确")
        String repositoryId
) {
    /** 将空白的可选 repositoryId 归一为 null，便于 Bean Validation 允许缺省或空串查询参数。 */
    public TrendRepoHistoryQueryDTO {
        fullName = fullName == null ? null : fullName.trim();
        repositoryId = (repositoryId == null || repositoryId.isBlank()) ? null : repositoryId.trim();
    }
}
