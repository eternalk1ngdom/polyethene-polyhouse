package com.polyethene.polyhouse.model.vo;

import java.time.LocalDate;
import java.util.List;

/**
 * 星潮自有「年度风向（年榜）」公开只读视图（严格基于 005 派生轻表确定性聚合，零 AI 费用）。
 *
 * @param status              状态码：READY / EMPTY / INDEX_UNAVAILABLE
 * @param year                当前统计的自然年份
 * @param inProgress          该自然年是否仍在进行中（当前年份或覆盖不足全年）
 * @param availableYears      站内拥有有效更新日的年份列表（倒序）
 * @param effectiveDays       该年度累计有效更新天数（已自动剔除 UNCHANGED 同榜冻榜日）
 * @param skippedFreezeDays   该年度自动跳过的同榜冻榜天数
 * @param firstEffectiveDate  该年度首个有效更新日，空态为 null
 * @param latestEffectiveDate 该年度最近有效更新日，空态为 null
 * @param uniqueRepoCount     该年度累计去重开源项目总数
 * @param risingStarCount     该年度累计命中早期潜力新星的去重项目数
 * @param averageTurnoverRate 相邻有效更新日之间的日均换血率（0～1，不足 2 个有效日时为 null）
 * @param categories          年度 8 大技术赛道去重占比分布
 * @param languages           年度编程语言去重占比分布
 * @param evergreenRepos      年度常青霸榜 Top 10（按有效上榜天数与最高名次排序）
 * @param breakoutRepos       年度爆发黑马 Top 5（与常青榜互补去重，按单日峰值涨星排序）
 */
public record TrendAnnualVO(String status,
                            int year,
                            boolean inProgress,
                            List<Integer> availableYears,
                            int effectiveDays,
                            int skippedFreezeDays,
                            LocalDate firstEffectiveDate,
                            LocalDate latestEffectiveDate,
                            int uniqueRepoCount,
                            int risingStarCount,
                            Double averageTurnoverRate,
                            List<CategoryStat> categories,
                            List<LanguageStat> languages,
                            List<AnnualRepoItem> evergreenRepos,
                            List<AnnualRepoItem> breakoutRepos) {
    /** 年度统计就绪。 */
    public static final String STATUS_READY = "READY";
    /** 005 已迁移但目标年份尚无有效更新记录。 */
    public static final String STATUS_EMPTY = "EMPTY";
    /** 旧库尚未迁移 005_trend_repo_index.sql 时的优雅降级态。 */
    public static final String STATUS_INDEX_UNAVAILABLE = "INDEX_UNAVAILABLE";

    /** 冻结全部集合，避免进程内缓存共享实例被外部改写。 */
    public TrendAnnualVO {
        availableYears = availableYears == null ? List.of() : List.copyOf(availableYears);
        categories = categories == null ? List.of() : List.copyOf(categories);
        languages = languages == null ? List.of() : List.copyOf(languages);
        evergreenRepos = evergreenRepos == null ? List.of() : List.copyOf(evergreenRepos);
        breakoutRepos = breakoutRepos == null ? List.of() : List.copyOf(breakoutRepos);
    }

    /** 构造旧库未迁 005 时的降级视图。 */
    public static TrendAnnualVO indexUnavailable(int year) {
        return new TrendAnnualVO(STATUS_INDEX_UNAVAILABLE, year, true, List.of(),
                0, 0, null, null, 0, 0, null, List.of(), List.of(), List.of(), List.of());
    }

    /** 构造目标年份暂无有效数据时的空态视图。 */
    public static TrendAnnualVO empty(int year, boolean inProgress, List<Integer> availableYears) {
        return new TrendAnnualVO(STATUS_EMPTY, year, inProgress, availableYears,
                0, 0, null, null, 0, 0, null, List.of(), List.of(), List.of(), List.of());
    }

    /**
     * 年度赛道分布条目。
     * @param category 技术赛道代号
     * @param count    年度去重项目数
     * @param share    占已分类年度去重项目的比例（0～1）
     */
    public record CategoryStat(String category, int count, double share) { }

    /**
     * 年度编程语言分布条目。
     * @param language 编程语言名称，未标注为 null
     * @param count    年度去重项目数
     * @param share    占全部年度去重项目的比例（0～1）
     */
    public record LanguageStat(String language, int count, double share) { }

    /**
     * 年度常青霸榜 / 爆发黑马项目条目（全量直达站内最近一期中文精读页与历史轨迹卡）。
     *
     * @param rank               榜内名次（1 起）
     * @param repositoryId       GitHub 稳定编号，未知为 null
     * @param fullName           仓库全名 owner/repo
     * @param repoUrl            已校验 GitHub HTTPS 直链
     * @param primaryLanguage    主要编程语言，未知为 null
     * @param category           最近有效解读赛道代号，未分类为 null
     * @param effectiveDays      全年有效上榜天数
     * @param bestRank           全年最高名次（1 最高）
     * @param peakStarsAdded     全年单日峰值新增星标，未知为 null
     * @param latestTotalStars   年度最近一次上榜时的总星标，未知为 null
     * @param risingStar         是否命中早期潜力新星规则
     * @param latestPeriodDate   年度内最近一次有效上榜北京日期（用于直达站内精读页）
     * @param definition         中文一句话定位摘要，缺失时回退原始简介
     */
    public record AnnualRepoItem(int rank,
                                 String repositoryId,
                                 String fullName,
                                 String repoUrl,
                                 String primaryLanguage,
                                 String category,
                                 int effectiveDays,
                                 int bestRank,
                                 Long peakStarsAdded,
                                 Long latestTotalStars,
                                 boolean risingStar,
                                 LocalDate latestPeriodDate,
                                 String definition) { }
}
