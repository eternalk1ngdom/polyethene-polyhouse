package com.polyethene.polyhouse.model.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

/**
 * 公开只读查询自有「年度风向（年榜）」入参 DTO。
 *
 * @param year 可选 4 位自然年份（2020～2099）；缺省时默认取站内最新有有效更新数据的年份
 */
public record TrendAnnualQueryDTO(
        @Min(value = 2020, message = "年份不能早于 2020")
        @Max(value = 2099, message = "年份不能晚于 2099")
        Integer year) {
}
