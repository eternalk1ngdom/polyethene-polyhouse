package com.polyethene.polyhouse.model.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

/**
 * 屋主手动立即采编当期官方周榜或月榜的入参 DTO。
 *
 * @param boardType 目标周期类型，严格限定 WEEKLY 或 MONTHLY
 */
public record TrendPeriodBoardSyncDTO(
        @NotBlank(message = "榜单周期类型不能为空")
        @Pattern(regexp = "WEEKLY|MONTHLY", message = "榜单周期类型仅支持 WEEKLY 或 MONTHLY")
        String boardType) {
}
