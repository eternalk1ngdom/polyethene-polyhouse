package com.polyethene.polyhouse.model.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

/**
 * 公开只读查询 GitHub 官方周榜/月榜快照的入参 DTO。
 *
 * @param boardType 榜单类型，严格限定 WEEKLY 或 MONTHLY
 * @param periodKey 可选期号键（周榜 YYYY-Www，月榜 YYYY-MM）；缺省表示查询最新一期
 */
public record TrendPeriodBoardQueryDTO(
        @NotBlank(message = "榜单周期类型不能为空")
        @Pattern(regexp = "WEEKLY|MONTHLY", message = "榜单周期类型仅支持 WEEKLY 或 MONTHLY")
        String boardType,
        @Pattern(regexp = "^20[2-9][0-9]-(?:W(?:0[1-9]|[1-4][0-9]|5[0-3])|(?:0[1-9]|1[0-2]))$",
                message = "期号格式非法，周榜应为 YYYY-Www，月榜应为 YYYY-MM")
        String periodKey) {
}
