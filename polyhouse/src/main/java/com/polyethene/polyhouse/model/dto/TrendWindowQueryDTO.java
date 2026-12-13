package com.polyethene.polyhouse.model.dto;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Pattern;

/**
 * 多周期榜内风向统计查询入参；仅支持基于已发布日榜的 7 日与 30 日窗口聚合，不接受任意周期或自定义天数。
 * @param periodType 仅接受 DAILY，避免冒充官方周榜/月榜
 * @param periodKey 观察窗口锚点日期（北京时间 YYYY-MM-DD），省略时取最新已发布期号
 * @param days 目标有效更新窗口天数，仅允许 7 或 30，省略时默认 7
 */
public record TrendWindowQueryDTO(@Pattern(regexp = "DAILY") String periodType,
                                  @Pattern(regexp = "[0-9]{4}-[0-9]{2}-[0-9]{2}") String periodKey,
                                  Integer days) {
    /** 缺省周期明确为日榜且默认 7 日窗口，不对非法非空输入作静默回退。 */
    public TrendWindowQueryDTO {
        periodType = periodType == null ? "DAILY" : periodType;
        days = days == null ? 7 : days;
    }

    /** 严格白名单限制窗口天数，防止任意超大数字导致无界扫库。 */
    @AssertTrue(message = "窗口天数仅支持 7 或 30")
    public boolean isValidDays() {
        return days != null && (days == 7 || days == 30);
    }
}
