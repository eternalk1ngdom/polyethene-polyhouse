package com.polyethene.polyhouse.model.vo;

import java.time.LocalDate;
import java.util.List;

/**
 * 全站「开源资料库」分页检索只读视图（脱敏 VO）。
 * @param status READY（正常就绪）或 INDEX_UNAVAILABLE（旧库未迁 005 优雅降级）
 * @param catalogTotal 全站去重收录的开源项目总数
 * @param matchedTotal 当前检索与筛选条件命中的项目总数
 * @param latestDate 资料库最新收录期号（YYYY-MM-DD），空库为 null
 * @param page 当前页码（从 1 开始）
 * @param size 当前每页条数
 * @param hasMore 是否存在下一页
 * @param languages 全站可选编程语言及项目数清单（按数量降序）
 * @param categories 全站各技术赛道收录数清单（按数量降序）
 * @param items 当前页项目列表
 */
public record TrendArchiveSearchVO(
        String status,
        long catalogTotal,
        long matchedTotal,
        LocalDate latestDate,
        int page,
        int size,
        boolean hasMore,
        List<LanguageOption> languages,
        List<CategoryOption> categories,
        List<Item> items
) {
    /** 005 派生目录表已就绪并完成检索。 */
    public static final String STATUS_READY = "READY";
    /** 旧库尚未执行 005 迁移，前端温和展示初始化提示且不报 500。 */
    public static final String STATUS_INDEX_UNAVAILABLE = "INDEX_UNAVAILABLE";

    /** 冻结集合，防止热缓存结果被调用方修改。 */
    public TrendArchiveSearchVO {
        languages = languages == null ? List.of() : List.copyOf(languages);
        categories = categories == null ? List.of() : List.copyOf(categories);
        items = items == null ? List.of() : List.copyOf(items);
    }

    /** 构造旧库未迁 005 时的优雅降级视图。 */
    public static TrendArchiveSearchVO indexUnavailable(int page, int size) {
        return new TrendArchiveSearchVO(STATUS_INDEX_UNAVAILABLE, 0L, 0L, null, page, size, false,
                List.of(), List.of(), List.of());
    }

    /** 可选编程语言计数项。 */
    public record LanguageOption(String language, long count) { }

    /** 各技术赛道收录计数项。 */
    public record CategoryOption(String category, long count) { }

    /**
     * 资料库单条开源项目卡片视图。
     * @param fullName 仓库全名 owner/repo
     * @param repositoryId GitHub 稳定数字编号，缺失为 null
     * @param repoUrl 已校验的 GitHub HTTPS 链接
     * @param firstPeriodDate 首次有效上榜日期
     * @param latestPeriodDate 最近有效上榜日期（用于点击直达最近一期中文精读）
     * @param effectiveDays 累计有效上榜天数（免疫冻榜虚增）
     * @param bestRank 历史最高排名
     * @param latestRank 最近一次上榜排名
     * @param peakStarsAdded 历史单日峰值新增星标
     * @param latestTotalStars 最近总星标数
     * @param primaryLanguage 主要编程语言
     * @param latestCategory 最近所属 8 大技术赛道代号
     * @param hasInsight 是否已有中文 AI 解读
     * @param risingStar 按最新有效快照判定的早期潜力新星标记
     * @param latestDefinition 中文一句定位摘要
     * @param description GitHub 原始简介截断副本
     */
    public record Item(
            String fullName,
            String repositoryId,
            String repoUrl,
            LocalDate firstPeriodDate,
            LocalDate latestPeriodDate,
            int effectiveDays,
            int bestRank,
            int latestRank,
            Long peakStarsAdded,
            Long latestTotalStars,
            String primaryLanguage,
            String latestCategory,
            boolean hasInsight,
            boolean risingStar,
            String latestDefinition,
            String description
    ) { }
}
