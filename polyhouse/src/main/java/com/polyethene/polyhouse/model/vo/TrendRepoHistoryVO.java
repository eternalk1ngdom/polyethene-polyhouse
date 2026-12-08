package com.polyethene.polyhouse.model.vo;

import java.time.LocalDate;
import java.util.List;

/**
 * 单项目站内上榜历史轨迹只读视图（脱敏 VO，供详情页右侧 SVG 折线与时间轴展示）。
 * @param status READY（正常命中）/ NOT_FOUND（已迁 005 但暂未收录）/ INDEX_UNAVAILABLE（旧库未迁 005 优雅降级）
 * @param fullName 仓库全名 owner/repo（以最近有效现身时为准）
 * @param effectiveDays 历史累计有效更新上榜天数（仅计 UPDATED 日，免疫冻榜虚增）
 * @param firstDate 首次有效上榜日期
 * @param latestDate 最近一次有效上榜日期
 * @param bestRank 历史有效上榜最高排名（1 最高）
 * @param peakStarsAdded 历史有效上榜期间单日峰值新增星标
 * @param latestTotalStars 最近一次有效上榜总星标
 * @param risingStar 按最新有效快照判定的早期潜力新星标记
 * @param appearances 按日期升序排列的逐期上榜节点列表（硬上限最近 60 条）
 */
public record TrendRepoHistoryVO(
        String status,
        String fullName,
        int effectiveDays,
        LocalDate firstDate,
        LocalDate latestDate,
        Integer bestRank,
        Long peakStarsAdded,
        Long latestTotalStars,
        boolean risingStar,
        List<AppearancePoint> appearances
) {
    /** 正常查到历史轨迹记录。 */
    public static final String STATUS_READY = "READY";
    /** 005 派生双表已就绪，但该仓库尚无收录记录。 */
    public static final String STATUS_NOT_FOUND = "NOT_FOUND";
    /** 目标库尚未迁移 005 派生双表，前端优雅展示「索引待初始化」而不报 500。 */
    public static final String STATUS_INDEX_UNAVAILABLE = "INDEX_UNAVAILABLE";

    /** 冻结节点集合防止外部篡改缓存视图。 */
    public TrendRepoHistoryVO {
        appearances = appearances == null ? List.of() : List.copyOf(appearances);
    }

    /** 构造旧库未迁移 005 时的降级响应视图。 */
    public static TrendRepoHistoryVO indexUnavailable(String fullName) {
        return new TrendRepoHistoryVO(STATUS_INDEX_UNAVAILABLE, fullName, 0, null, null, null, null, null, false, List.of());
    }

    /** 构造未查到该仓库索引记录的空视图。 */
    public static TrendRepoHistoryVO notFound(String fullName) {
        return new TrendRepoHistoryVO(STATUS_NOT_FOUND, fullName, 0, null, null, null, null, null, false, List.of());
    }

    /**
     * 单个日期节点的排名与星标快照。
     * @param periodDate 上榜北京时间日期
     * @param fullName 当期仓库全名（便于改名历史追溯）
     * @param rankNum 当期榜单名次（1～25）
     * @param starsAdded 当期新增星标，未知为 null
     * @param totalStars 当期总星标，未知为 null
     * @param boardStatus UPDATED 或 UNCHANGED
     * @param duplicateOfDate 仅 UNCHANGED 时非空，指向本轮连续同榜首发有效日
     * @param risingStar 当期快照是否命中潜力新星规则
     */
    public record AppearancePoint(
            LocalDate periodDate,
            String fullName,
            int rankNum,
            Long starsAdded,
            Long totalStars,
            String boardStatus,
            LocalDate duplicateOfDate,
            boolean risingStar
    ) { }
}
