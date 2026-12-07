package com.polyethene.polyhouse.model.vo;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.LocalDate;
import java.util.List;

/**
 * 有界的历史期号投影，不泄露被替换的内部版本和执行状态。
 * @param periodType 固定 DAILY
 * @param items 当前可阅读日期，按日期倒序
 * @param nextBefore 有更多记录时继续读取的排他日期游标，无更多记录或按月查询时为 null
 * @param earliestDate 全局最早可阅读日期，无任何发布记录时为 null
 * @param latestDate 全局最新可阅读日期，无任何发布记录时为 null
 * @param periodStatuses 可选的逐期变动状态列表（按日期倒序）；旧库未迁移或无数据时省略/为空，前端优雅按更新日展示
 */
public record TrendPeriodsVO(String periodType, List<LocalDate> items, LocalDate nextBefore,
                             LocalDate earliestDate, LocalDate latestDate,
                             @JsonInclude(JsonInclude.Include.NON_EMPTY) List<PeriodStatus> periodStatuses) {
    /** 保留旧三参构造器，向下兼容未填充全局边界的调用与测试。 */
    public TrendPeriodsVO(String periodType, List<LocalDate> items, LocalDate nextBefore) {
        this(periodType, items, nextBefore, null, null, List.of());
    }

    /** 保留旧五参构造器，向下兼容未填充逐期变动状态的调用与测试。 */
    public TrendPeriodsVO(String periodType, List<LocalDate> items, LocalDate nextBefore,
                          LocalDate earliestDate, LocalDate latestDate) {
        this(periodType, items, nextBefore, earliestDate, latestDate, List.of());
    }

    /** 游标对应不可变列表，避免序列化期间被调用者改动。 */
    public TrendPeriodsVO {
        items = List.copyOf(items);
        periodStatuses = periodStatuses == null ? List.of() : List.copyOf(periodStatuses);
    }

    /**
     * 单期已发布日报的榜单变动状态，供日历区分有效更新日与严格同榜日。
     * @param date 日报期号（北京时间）
     * @param status UPDATED（有效更新或历史未回填默认态）或 UNCHANGED（与更早更新日严格同榜）
     * @param duplicateOfDate 仅 UNCHANGED 时非空，指向本轮连续同榜的首发有效更新日
     */
    public record PeriodStatus(
            LocalDate date,
            String status,
            @JsonInclude(JsonInclude.Include.NON_NULL) LocalDate duplicateOfDate) { }
}
