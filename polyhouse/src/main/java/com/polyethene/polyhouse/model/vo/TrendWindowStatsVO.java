package com.polyethene.polyhouse.model.vo;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * 7 日榜内风向确定性统计结果，仅基于已发布日报快照计算，零模型费用且逐项可手算复核。
 * 采用「收齐 7 份独立有效更新、最长回溯 10 个自然日硬刹车」有界弹性窗，自动剔除严格同榜冻榜日干扰。
 * @param periodType 固定 DAILY，表明基于日榜归档聚合而非官方周榜
 * @param anchorDate 观察窗口锚点日期（北京时间）
 * @param windowStart 实际纳入窗口的最早有效更新日（含；7 天满勤时精确为 anchorDate - 6，最长回溯至 anchorDate - 9）
 * @param windowEnd 窗口结束自然日（含，即 anchorDate）
 * @param windowDays 目标有效更新份数，固定 7
 * @param coveredDays 窗口内实际纳入的独立有效更新份数（1～7，与 effectiveDays 同口径，兼容既有简报约束）
 * @param coveredDates 窗口内实际纳入的独立有效更新日期（降序，最多 7 项，兼容旧版客户端长度约束）
 * @param missingDates 实际窗口闭区间 [windowStart, windowEnd] 内缺采或未发布的自然日（降序）
 * @param sampleStatus 样本充分度（按有效更新份数判定）：INSUFFICIENT（<3 份）、LIMITED（3～4 份）、SUFFICIENT（>=5 份）
 * @param anchorSummary 锚点对应最新有效日榜的分母与覆盖情况
 * @param windowSummary 窗口去重仓库池的分母、旧稿归类与版本覆盖情况
 * @param categories 8 大类内有项目上榜的分类分布、占比变化与涨星中位数
 * @param recurringRepos 窗口内至少上榜 2 份有效更新日的持续关注仓库列表（最多 15 条）
 * @param effectiveDays 窗口内实际纳入的独立有效更新份数（1～7）
 * @param naturalSpanDays 实际窗口闭区间 [windowStart, windowEnd] 横跨的自然日数（1～10）
 * @param effectiveDates 窗口内实际纳入的独立有效更新日期列表（降序，最多 7 项）
 * @param duplicateDates 实际窗口闭区间内被严格同榜去重折合的冻榜日期列表（降序）
 * @param dailyPulse 实际窗口闭区间内每日样本脉搏节点（按日期升序，供前端脉搏条与轨迹点阵直接对齐）
 * @param breakoutRepos 窗口内单日爆发黑马列表（最多 5 条，与多日上榜前排零重复互补）
 * @param languages 窗口内全部去重仓库的主语言分布（100% 覆盖未解读与资料清单项目）
 * @param turnoverRate 窗口内相邻有效更新日之间的平均榜单换血率（0～1，四位小数；不足 2 份有效更新时为 null）
 * @param previousComparison 紧邻且严格零重叠的上期有效窗周环比对比；上期不足 3 份有效更新时为 null
 */
public record TrendWindowStatsVO(String periodType, LocalDate anchorDate, LocalDate windowStart, LocalDate windowEnd,
                                 int windowDays, int coveredDays, List<LocalDate> coveredDates,
                                 List<LocalDate> missingDates, String sampleStatus,
                                 AnchorSummary anchorSummary, WindowSummary windowSummary,
                                 List<CategoryStat> categories, List<RecurringRepo> recurringRepos,
                                 int effectiveDays, int naturalSpanDays,
                                 List<LocalDate> effectiveDates, List<LocalDate> duplicateDates,
                                 List<DailyPulse> dailyPulse,
                                 List<BreakoutRepo> breakoutRepos,
                                 List<LanguageStat> languages,
                                 @JsonInclude(JsonInclude.Include.NON_NULL) Double turnoverRate,
                                 @JsonInclude(JsonInclude.Include.NON_NULL) PreviousComparison previousComparison) {
    /** 冻结所有集合字段，防止返回后被外部修改导致统计视图不一致。 */
    public TrendWindowStatsVO {
        coveredDates = List.copyOf(coveredDates);
        missingDates = List.copyOf(missingDates);
        categories = List.copyOf(categories);
        recurringRepos = List.copyOf(recurringRepos);
        effectiveDates = effectiveDates == null ? coveredDates : List.copyOf(effectiveDates);
        duplicateDates = duplicateDates == null ? List.of() : List.copyOf(duplicateDates);
        dailyPulse = dailyPulse == null ? List.of() : List.copyOf(dailyPulse);
        breakoutRepos = breakoutRepos == null ? List.of() : List.copyOf(breakoutRepos);
        languages = languages == null ? List.of() : List.copyOf(languages);
    }

    /** 保留既有 21 参构造兼容 M3 测试与历史序列化夹具。 */
    public TrendWindowStatsVO(String periodType, LocalDate anchorDate, LocalDate windowStart, LocalDate windowEnd,
                              int windowDays, int coveredDays, List<LocalDate> coveredDates,
                              List<LocalDate> missingDates, String sampleStatus,
                              AnchorSummary anchorSummary, WindowSummary windowSummary,
                              List<CategoryStat> categories, List<RecurringRepo> recurringRepos,
                              int effectiveDays, int naturalSpanDays,
                              List<LocalDate> effectiveDates, List<LocalDate> duplicateDates,
                              List<DailyPulse> dailyPulse,
                              List<BreakoutRepo> breakoutRepos,
                              List<LanguageStat> languages,
                              Double turnoverRate) {
        this(periodType, anchorDate, windowStart, windowEnd, windowDays, coveredDays, coveredDates,
                missingDates, sampleStatus, anchorSummary, windowSummary, categories, recurringRepos,
                effectiveDays, naturalSpanDays, effectiveDates, duplicateDates, dailyPulse,
                breakoutRepos, languages, turnoverRate, null);
    }

    /** 保留既有 18 参构造兼容 M1/M2 测试与历史序列化夹具。 */
    public TrendWindowStatsVO(String periodType, LocalDate anchorDate, LocalDate windowStart, LocalDate windowEnd,
                              int windowDays, int coveredDays, List<LocalDate> coveredDates,
                              List<LocalDate> missingDates, String sampleStatus,
                              AnchorSummary anchorSummary, WindowSummary windowSummary,
                              List<CategoryStat> categories, List<RecurringRepo> recurringRepos,
                              int effectiveDays, int naturalSpanDays,
                              List<LocalDate> effectiveDates, List<LocalDate> duplicateDates,
                              List<DailyPulse> dailyPulse) {
        this(periodType, anchorDate, windowStart, windowEnd, windowDays, coveredDays, coveredDates,
                missingDates, sampleStatus, anchorSummary, windowSummary, categories, recurringRepos,
                effectiveDays, naturalSpanDays, effectiveDates, duplicateDates, dailyPulse,
                List.of(), List.of(), null, null);
    }

    /** 保留既有 13 参构造兼容历史测试与序列化夹具。 */
    public TrendWindowStatsVO(String periodType, LocalDate anchorDate, LocalDate windowStart, LocalDate windowEnd,
                              int windowDays, int coveredDays, List<LocalDate> coveredDates,
                              List<LocalDate> missingDates, String sampleStatus,
                              AnchorSummary anchorSummary, WindowSummary windowSummary,
                              List<CategoryStat> categories, List<RecurringRepo> recurringRepos) {
        this(periodType, anchorDate, windowStart, windowEnd, windowDays, coveredDays, coveredDates,
                missingDates, sampleStatus, anchorSummary, windowSummary, categories, recurringRepos,
                coveredDays,
                windowStart != null && windowEnd != null ? (int) (windowEnd.toEpochDay() - windowStart.toEpochDay() + 1) : windowDays,
                coveredDates, List.of(), List.of(), List.of(), List.of(), null, null);
    }

    /**
     * 窗口内单个自然日的样本脉搏节点，按时间轴升序呈现每日更新、同榜或缺采状态。
     * @param date 自然日（北京时间）
     * @param status 日状态：UPDATED（有效更新日）、UNCHANGED（与更早更新日严格同榜）、MISSING（当日缺采）
     * @param duplicateOfDate 仅 UNCHANGED 时非空，指向所属的首发有效更新日
     * @param itemCount 当日已发布榜单条目数；MISSING 时为 0
     * @param newFaceCount 当日相对窗内前一有效更新日的新面孔仓库数；无窗内前序有效日或非 UPDATED 时为 null
     */
    public record DailyPulse(
            LocalDate date,
            String status,
            @JsonInclude(JsonInclude.Include.NON_NULL) LocalDate duplicateOfDate,
            int itemCount,
            @JsonInclude(JsonInclude.Include.NON_NULL) Integer newFaceCount) { }

    /**
     * 锚点当日榜单分母摘要，便于核对当日分类占比分母与缺文来源。
     * @param totalItems 锚点当日收录项目总数
     * @param classifiedItems 锚点当日具备合法分类的项目数（当日分类占比分母）
     * @param unclassifiedItems 锚点当日无分类项目数
     * @param docListItems 锚点当日确认为资料清单（DOC_LIST）的项目数
     * @param missingInsightItems 锚点当日非资料清单但缺少解读的项目数
     */
    public record AnchorSummary(int totalItems, int classifiedItems, int unclassifiedItems,
                                int docListItems, int missingInsightItems) { }

    /**
     * 7 日去重仓库池的分母与资料质量摘要。
     * @param uniqueRepoCount 7 日窗口去重后独立仓库总数
     * @param totalAppearances 7 日窗口累计上榜人次
     * @param classifiedRepoCount 具备合法分类的独立仓库数（7 日分类占比分母）
     * @param unclassifiedRepoCount 无合法分类的独立仓库数
     * @param docListRepoCount 无分类中属于资料清单（DOC_LIST）的独立仓库数
     * @param missingInsightRepoCount 无分类中非资料清单但缺解读的独立仓库数
     * @param starsKnownRepoCount 窗口内具备明确新增星标数据的独立仓库数（缺失不计零）
     * @param staleClassifiedRepoCount 分类依据来自 STALE 旧解读的独立仓库数
     * @param oldestStaleAnalyzedAt 旧解读归类中最老的原稿生成时间（UTC），无旧稿归类时为 null
     * @param unverifiedIdentityCount 窗口内缺失稳定 repositoryId、退化按仓库名去重的独立仓库数
     * @param radar3ReadyCount 窗口内含 radar-3 及以上规则且具备非空 trendSignal 的独立仓库数，供后续风口简报门槛参考
     */
    public record WindowSummary(int uniqueRepoCount, int totalAppearances, int classifiedRepoCount,
                                int unclassifiedRepoCount, int docListRepoCount, int missingInsightRepoCount,
                                int starsKnownRepoCount, int staleClassifiedRepoCount, Instant oldestStaleAnalyzedAt,
                                int unverifiedIdentityCount, int radar3ReadyCount) { }

    /**
     * 单个技术分类在 7 日窗口与锚点当日的聚合统计。
     * @param category 固定 8 大类枚举代号
     * @param anchorDayCount 锚点当日该类上榜仓库数
     * @param anchorDayShare 锚点当日占当日已分类数的比例（0～1，四位小数；分母为 0 时为 null）
     * @param windowUniqueCount 7 日窗口内该类去重独立仓库数
     * @param windowAppearances 7 日窗口内该类累计上榜人次
     * @param windowShare 7 日去重占窗口已分类仓库数的比例（0～1，四位小数；分母为 0 时为 null）
     * @param shareDelta 锚点日占比减去窗口内前序已采日期去重占比（四位小数；对比期不足或分母为 0 时为 null）
     * @param starsSampleCount 该类具备非空新增星标的去重仓库数（中位数分母）
     * @param medianStarsAdded 该类去重仓库最新期有效新增星标的中位数（缺失不计零；无样本为 null）
     * @param maxRepoStarsAdded 该类去重仓库最新期有效新增星标的最大值（便于识别单明星项目影响；无样本为 null）
     * @param staleClassifiedCount 该类依赖 STALE 旧解读分类的去重仓库数
     * @param oldestStaleAnalyzedAt 该类旧解读归类中最老的原稿时间（UTC），无则为 null
     * @param sampleRepos 该类按上榜天数与排名排序的代表仓库列表（最多 50 个），前端默认展示前 3 个并支持展开全部
     */
    public record CategoryStat(String category, int anchorDayCount, Double anchorDayShare,
                               int windowUniqueCount, int windowAppearances, Double windowShare,
                               Double shareDelta, int starsSampleCount, Double medianStarsAdded,
                               Long maxRepoStarsAdded, int staleClassifiedCount, Instant oldestStaleAnalyzedAt,
                               List<SampleRepo> sampleRepos) {
        /** 冻结代表仓库列表。 */
        public CategoryStat {
            sampleRepos = List.copyOf(sampleRepos);
        }
    }

    /**
     * 分类下的代表仓库摘要，支持前端基于 latestAppearedDate 全历史直达站内中文精读页。
     * @param repositoryId GitHub 稳定数字编号，身份未核实时为 null
     * @param identityVerified 是否在窗口内取得过稳定仓库 ID
     * @param fullName 窗口内最近一期记录的仓库全名
     * @param repoUrl 对应 GitHub HTTPS 地址
     * @param inAnchorDay 是否同时收录于锚点当日榜单
     * @param appearanceDays 窗口内累计上榜天数
     * @param latestRank 窗口内最近一次上榜名次
     * @param latestStarsAdded 窗口内最近一期明确的新增星标数，未知为 null
     * @param latestAppearedDate 窗口内最近一次上榜的有效更新日期（北京时间），供站内精读直达
     */
    public record SampleRepo(String repositoryId, boolean identityVerified, String fullName, String repoUrl,
                             boolean inAnchorDay, int appearanceDays, int latestRank, Long latestStarsAdded,
                             @JsonInclude(JsonInclude.Include.NON_NULL) LocalDate latestAppearedDate) {
        /** 保留既有 8 参构造兼容历史测试与序列化夹具。 */
        public SampleRepo(String repositoryId, boolean identityVerified, String fullName, String repoUrl,
                          boolean inAnchorDay, int appearanceDays, int latestRank, Long latestStarsAdded) {
            this(repositoryId, identityVerified, fullName, repoUrl, inAnchorDay, appearanceDays,
                    latestRank, latestStarsAdded, null);
        }
    }

    /**
     * 单个仓库在窗口内某一有效更新日的上榜轨迹节点，用于前端轨迹点阵对齐与悬停明细。
     * @param date 有效更新日期（北京时间）
     * @param rankNum 当日排名（1 起）
     * @param starsAdded 当日明确的新增星标数，未知为 null
     */
    public record AppearancePoint(
            LocalDate date,
            int rankNum,
            @JsonInclude(JsonInclude.Include.NON_NULL) Long starsAdded) { }

    /**
     * 窗口内多日重复上榜的仓库观察条目。
     * @param repositoryId GitHub 稳定数字编号，身份未核实时为 null
     * @param identityVerified 是否在窗口内取得过稳定仓库 ID
     * @param fullName 窗口内最近一期记录的仓库全名
     * @param repoUrl 对应 GitHub HTTPS 地址
     * @param inAnchorDay 是否同时收录于锚点当日榜单
     * @param category 最近一期有效解读的分类，无有效分类时为 null
     * @param definition 最近一期有效解读的一句话导语，无解读时为 null
     * @param appearanceDays 窗口内累计上榜天数（>= 2）
     * @param consecutiveDays 窗口内最长连续有效上榜期数（跨冻榜不断开，遇缺采日断开）
     * @param anchorStreakDays 截至最新有效更新日的连续上榜期数（未上榜为 0）
     * @param latestRank 窗口内最近一次上榜名次
     * @param bestRank 窗口内最高名次
     * @param latestStarsAdded 窗口内最近一期明确的新增星标数，未知为 null
     * @param medianStarsAdded 该仓库窗口内各期有效新增星标的中位数，全未知为 null
     * @param appearedDates 上榜日期列表（北京时间，按降序排列）
     * @param insightStatus 最近一次有效解读或最近一期快照的解读状态
     * @param insightAnalyzedAt 对应解读的原稿生成时间（UTC），无解读时为 null
     * @param latestAppearedDate 窗口内最近一次上榜的有效更新日期（北京时间），供站内精读直达
     * @param appearedHistory 窗口内每日在榜轨迹明细（按日期升序，含当日名次与涨星）
     */
    public record RecurringRepo(String repositoryId, boolean identityVerified, String fullName, String repoUrl,
                                boolean inAnchorDay, String category, String definition,
                                int appearanceDays, int consecutiveDays, int anchorStreakDays,
                                int latestRank, int bestRank, Long latestStarsAdded, Double medianStarsAdded,
                                List<LocalDate> appearedDates, String insightStatus, Instant insightAnalyzedAt,
                                @JsonInclude(JsonInclude.Include.NON_NULL) LocalDate latestAppearedDate,
                                List<AppearancePoint> appearedHistory) {
        /** 冻结上榜日期与轨迹列表。 */
        public RecurringRepo {
            appearedDates = List.copyOf(appearedDates);
            appearedHistory = appearedHistory == null ? List.of() : List.copyOf(appearedHistory);
        }

        /** 保留既有 17 参构造兼容历史测试与序列化夹具。 */
        public RecurringRepo(String repositoryId, boolean identityVerified, String fullName, String repoUrl,
                             boolean inAnchorDay, String category, String definition,
                             int appearanceDays, int consecutiveDays, int anchorStreakDays,
                             int latestRank, int bestRank, Long latestStarsAdded, Double medianStarsAdded,
                             List<LocalDate> appearedDates, String insightStatus, Instant insightAnalyzedAt) {
            this(repositoryId, identityVerified, fullName, repoUrl, inAnchorDay, category, definition,
                    appearanceDays, consecutiveDays, anchorStreakDays, latestRank, bestRank, latestStarsAdded,
                    medianStarsAdded, appearedDates, insightStatus, insightAnalyzedAt,
                    appearedDates != null && !appearedDates.isEmpty() ? appearedDates.getFirst() : null,
                    List.of());
        }
    }

    /**
     * 窗口内单日爆发黑马仓库条目（与「多日上榜仓库」前排严格零重复互补）。
     * @param repositoryId GitHub 稳定数字编号，身份未核实时为 null
     * @param identityVerified 是否在窗口内取得过稳定仓库 ID
     * @param fullName 窗口内最近一期记录的仓库全名
     * @param repoUrl 对应 GitHub HTTPS 地址
     * @param inAnchorDay 是否同时收录于锚点当日榜单
     * @param primaryLanguage 仓库主编程语言，未标注时为 null
     * @param category 最近一期有效解读分类，无有效分类时为 null
     * @param definition 最近一期有效解读的一句话导语，无解读时为 null
     * @param appearanceDays 窗口内有效上榜份数（优先 1 天单日爆发，不足时补录未入多日前排的 2 天仓）
     * @param bestRank 窗口内最高排名（1 起）
     * @param peakDate 峰值爆发对应的有效更新日期（北京时间）
     * @param peakStarsAdded 峰值爆发日明确的新增星标数，未知为 null
     * @param latestAppearedDate 窗口内最近一次上榜的有效更新日期（北京时间），供站内精读直达
     */
    public record BreakoutRepo(String repositoryId, boolean identityVerified, String fullName, String repoUrl,
                               boolean inAnchorDay,
                               @JsonInclude(JsonInclude.Include.NON_NULL) String primaryLanguage,
                               @JsonInclude(JsonInclude.Include.NON_NULL) String category,
                               @JsonInclude(JsonInclude.Include.NON_NULL) String definition,
                               int appearanceDays, int bestRank, LocalDate peakDate,
                               @JsonInclude(JsonInclude.Include.NON_NULL) Long peakStarsAdded,
                               LocalDate latestAppearedDate) { }

    /**
     * 窗口内全部去重仓库的主编程语言分布条目（覆盖未解读与资料清单项目）。
     * @param language 主编程语言名称；未标注主语言的仓库统一归并至 null 项并排在末尾
     * @param windowUniqueCount 窗口内该语言的去重独立仓库数
     * @param windowAppearances 窗口内该语言累计上榜人次
     * @param windowShare 占窗口全部去重仓库数的比例（0～1，四位小数；分母为 0 时为 null）
     */
    public record LanguageStat(
            @JsonInclude(JsonInclude.Include.NON_NULL) String language,
            int windowUniqueCount,
            int windowAppearances,
            Double windowShare) { }

    /**
     * 单个技术分类相对紧邻无重叠上期有效窗的占比周环比变化。
     * @param category 固定 8 大类代号
     * @param previousUniqueCount 上期有效窗内该类去重仓库数
     * @param previousShare 上期该类占上期已分类数的比例（0～1，四位小数；上期已分类分母为 0 时为 null）
     * @param shareDelta 本期占比减去上期占比（四位小数，如 +0.0800 表示 +8 个百分点；任一侧分母为 0 时为 null）
     */
    public record CategoryComparison(
            String category,
            int previousUniqueCount,
            @JsonInclude(JsonInclude.Include.NON_NULL) Double previousShare,
            @JsonInclude(JsonInclude.Include.NON_NULL) Double shareDelta) { }

    /**
     * 紧邻且与本期严格零重叠的上期有效窗周环比对比视图；仅当上期有效更新 >= 3 份时输出。
     * @param windowStart 上期有效窗起始自然日（含）
     * @param windowEnd 上期有效窗结束自然日（含，严格早于本期 windowStart）
     * @param effectiveDays 上期有效窗实际纳入的独立有效更新份数（3～7）
     * @param uniqueRepoCount 上期去重独立仓库总数
     * @param uniqueRepoDelta 本期较上期去重独立仓库数增减（可为负）
     * @param uniqueRepoDeltaRate 本期较上期去重独立仓库数相对变化率（四位小数；上期为 0 时为 null）
     * @param classifiedRepoCount 上期已分类仓库总数
     * @param turnoverRate 上期有效日均换血率，不可计算时为 null
     * @param turnoverRateDelta 本期较上期换血率百分点差值（四位小数；任一侧缺失时为 null）
     * @param categoryComparisons 本期各上榜分类相对上期的占比周环比列表
     */
    public record PreviousComparison(
            LocalDate windowStart,
            LocalDate windowEnd,
            int effectiveDays,
            int uniqueRepoCount,
            int uniqueRepoDelta,
            @JsonInclude(JsonInclude.Include.NON_NULL) Double uniqueRepoDeltaRate,
            int classifiedRepoCount,
            @JsonInclude(JsonInclude.Include.NON_NULL) Double turnoverRate,
            @JsonInclude(JsonInclude.Include.NON_NULL) Double turnoverRateDelta,
            List<CategoryComparison> categoryComparisons) {
        /** 冻结分类周环比列表。 */
        public PreviousComparison {
            categoryComparisons = categoryComparisons == null ? List.of() : List.copyOf(categoryComparisons);
        }
    }
}
