package com.polyethene.polyhouse.model.vo;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * 一次已发布版本的完整只读快照，资料随版本冻结，后续解读更新不能改写历史。
 * @param reportId 版本 UUID，与未来前端的数字精度无关
 * @param periodType 固定 DAILY，首批不承诺其他周期
 * @param periodKey 实际采集开始时的北京时间日期
 * @param capturedAt 实际采集开始时间，ISO UTC 时间带时区
 * @param publishedAt 本版本发布时间
 * @param sourceUrl 固定的日榜来源
 * @param insightComplete 所有需分析的项目是否有当前有效解读；陈旧或缺失时为 false
 * @param items 按来源排名排列的当期资料，最大二十五条
 * @param presenceSummary 当期相对前 7 日已发布快照的异动汇总；归档存储、无前序历史或当期同榜时为 null
 * @param boardStatus 当期榜单变动状态（UPDATED / UNCHANGED）；归档存储或无前序基线时为 null
 * @param duplicateOfDate 仅 boardStatus=UNCHANGED 时非空，指向本轮连续同榜的首发有效更新日
 */
public record TrendReportVO(String reportId, String periodType, LocalDate periodKey, Instant capturedAt,
                            Instant publishedAt, String sourceUrl, boolean insightComplete,
                            List<TrendProjectVO> items,
                            @JsonInclude(JsonInclude.Include.NON_NULL) TrendPresenceSummaryVO presenceSummary,
                            @JsonInclude(JsonInclude.Include.NON_NULL) String boardStatus,
                            @JsonInclude(JsonInclude.Include.NON_NULL) LocalDate duplicateOfDate) {
    /** 防止归档后调用方修改列表造成内存视图和保存内容不一致。 */
    public TrendReportVO {
        items = List.copyOf(items);
    }

    /** 保留既有 9 参构造兼容历史测试与调用方。 */
    public TrendReportVO(String reportId, String periodType, LocalDate periodKey, Instant capturedAt,
                         Instant publishedAt, String sourceUrl, boolean insightComplete,
                         List<TrendProjectVO> items, TrendPresenceSummaryVO presenceSummary) {
        this(reportId, periodType, periodKey, capturedAt, publishedAt, sourceUrl, insightComplete,
                items, presenceSummary, null, null);
    }

    /** 保留既有归档与测试构造，异动汇总与变动标识由查询层实时计算而不固化到历史 JSON。 */
    public TrendReportVO(String reportId, String periodType, LocalDate periodKey, Instant capturedAt,
                         Instant publishedAt, String sourceUrl, boolean insightComplete,
                         List<TrendProjectVO> items) {
        this(reportId, periodType, periodKey, capturedAt, publishedAt, sourceUrl, insightComplete,
                items, null, null, null);
    }

    /** 生成附加异动身份与汇总后的公开返回视图，不改变原始归档内容。 */
    public TrendReportVO withPresence(List<TrendProjectVO> enrichedItems, TrendPresenceSummaryVO summary) {
        return new TrendReportVO(reportId, periodType, periodKey, capturedAt, publishedAt,
                sourceUrl, insightComplete, enrichedItems, summary, boardStatus, duplicateOfDate);
    }

    /** 生成同时附加异动身份、汇总与榜单变动状态的公开返回视图，不改变原始归档内容。 */
    public TrendReportVO withPresence(List<TrendProjectVO> enrichedItems, TrendPresenceSummaryVO summary,
                                      String status, LocalDate duplicateOf) {
        return new TrendReportVO(reportId, periodType, periodKey, capturedAt, publishedAt,
                sourceUrl, insightComplete, enrichedItems, summary, status, duplicateOf);
    }

    /** 生成仅标记同榜状态、静默隐藏当期项目异动与退榜区的公开视图，避免同榜日虚增连榜或误挂新上榜。 */
    public TrendReportVO withUnchangedBoard(LocalDate duplicateOf) {
        List<TrendProjectVO> cleanItems = items.stream()
                .map(item -> item.presence() == null ? item : item.withPresence(null))
                .toList();
        return new TrendReportVO(reportId, periodType, periodKey, capturedAt, publishedAt,
                sourceUrl, insightComplete, cleanItems, null, "UNCHANGED", duplicateOf);
    }
}
