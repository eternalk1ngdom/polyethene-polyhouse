package com.polyethene.polyhouse.service.trend;

import com.polyethene.polyhouse.model.vo.TrendProjectVO;
import com.polyethene.polyhouse.model.vo.TrendReportVO;
import com.polyethene.polyhouse.model.vo.TrendWindowStatsVO;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;

/**
 * 7 日榜内风向确定性聚合器：无状态纯计算，不访问数据库、缓存或网络，所有指标均可逐项手算复核。
 * 采用「收齐 7 份独立有效更新、最长回溯 10 个自然日硬刹车」有界弹性窗，自动剔除严格同榜冻榜日，防止样本虚增。
 */
public final class TrendWindowAggregator {
    /** 目标有效更新份数（正常无冻榜无缺采时精准对应 7 个连续自然日）。 */
    public static final int WINDOW_DAYS = 7;
    /** 有界弹性窗最长回溯自然日数硬刹车（含锚点日，即 [anchorDate - 9, anchorDate]），超限即停保时效。 */
    public static final int MAX_LOOKBACK_DAYS = 10;
    /** 含无重叠上期有效窗周环比对比时的单次最长查询自然日数（当前窗最多 10 日 + 上期窗最多 10 日）。 */
    public static final int MAX_COMPARISON_LOOKBACK_DAYS = MAX_LOOKBACK_DAYS * 2;
    /** 输出周环比对比所需的上期最低有效更新份数，不足时静默隐藏不造假趋势。 */
    public static final int MIN_COMPARISON_EFFECTIVE_DAYS = 3;
    /** 单类去重仓库上限：窗口单类通常仅十余条，返回最多 50 条供前端默认看前 3 并按需展开全部。 */
    private static final int MAX_SAMPLE_REPOS = 50;
    private static final int MAX_RECURRING_REPOS = 15;
    /** 多日上榜前端默认展示前排数：爆发黑马仅在单日新星不足时补录未出现在此前排的 2 日仓，确保同屏零重复。 */
    private static final int RECURRING_DEFAULT_DISPLAY_LIMIT = 5;
    private static final int MAX_BREAKOUT_REPOS = 5;

    private TrendWindowAggregator() { }

    /**
     * 基于有界弹性窗内的已发布日报快照生成确定性风向统计；
     * 若候选列表中包含紧邻且无重叠的上期有效窗（>= 3 份有效更新），同步计算周环比对比。
     * @param anchorDate 观察窗口锚点日期（北京时间）
     * @param reports 最长 20 个自然日内已发布日报候选列表（调用方应已校验完整性）
     * @return 冻结的确定性风向统计结果
     */
    public static TrendWindowStatsVO aggregate(LocalDate anchorDate, List<TrendReportVO> reports) {
        WindowSelection selection = selectWindow(anchorDate, reports);
        return aggregate(selection, reports);
    }

    /**
     * 按已切分并去重的弹性窗口快照执行聚合（无上期对比），兼容既有单窗内部调用。
     */
    static TrendWindowStatsVO aggregate(WindowSelection selection) {
        return aggregateCore(selection, null);
    }

    /**
     * 按已切分的弹性窗口与完整历史候选执行聚合，同步输出无重叠上期有效窗周环比（供 2A 统计与 2B 跨周简报共用）。
     */
    static TrendWindowStatsVO aggregate(WindowSelection selection, List<TrendReportVO> allReports) {
        TrendWindowStatsVO base = aggregateCore(selection, null);
        TrendWindowStatsVO.PreviousComparison comparison = computePreviousComparison(selection, base, allReports);
        if (comparison == null) {
            return base;
        }
        return new TrendWindowStatsVO(
                base.periodType(), base.anchorDate(), base.windowStart(), base.windowEnd(),
                base.windowDays(), base.coveredDays(), base.coveredDates(), base.missingDates(),
                base.sampleStatus(), base.anchorSummary(), base.windowSummary(), base.categories(),
                base.recurringRepos(), base.effectiveDays(), base.naturalSpanDays(),
                base.effectiveDates(), base.duplicateDates(), base.dailyPulse(),
                base.breakoutRepos(), base.languages(), base.turnoverRate(), comparison);
    }

    private static TrendWindowStatsVO aggregateCore(WindowSelection selection,
                                                    TrendWindowStatsVO.PreviousComparison comparison) {
        LocalDate anchorDate = selection.anchorDate();
        List<TrendReportVO> effectiveReports = selection.effectiveReports();
        TrendReportVO latestEffectiveReport = effectiveReports.getFirst();
        LocalDate latestEffectiveDate = latestEffectiveReport.periodKey();
        Map<String, Set<String>> idsByName = selection.idsByName();
        Set<LocalDate> duplicateDateSet = new HashSet<>(selection.duplicateDates());

        // 1. 最新有效日榜（若锚点日为冻榜日，则等价于其同榜首发日）分母与分类计数
        int anchorClassified = 0;
        int anchorDocList = 0;
        int anchorMissingInsight = 0;
        Map<String, Integer> anchorCategoryCounts = new HashMap<>();
        for (var item : latestEffectiveReport.items()) {
            String category = TrendWindowIdentity.validCategory(item);
            if (category != null) {
                anchorClassified++;
                anchorCategoryCounts.merge(category, 1, Integer::sum);
            } else if ("DOC_LIST".equals(item.repoType())) {
                anchorDocList++;
            } else {
                anchorMissingInsight++;
            }
        }
        var anchorSummary = new TrendWindowStatsVO.AnchorSummary(
                latestEffectiveReport.items().size(), anchorClassified, anchorDocList + anchorMissingInsight,
                anchorDocList, anchorMissingInsight);

        // 2. 有效更新去重仓库池聚合（按有效更新日降序遍历，首次出现即窗口内最新有效快照）
        Map<String, RepoAccumulator> repos = new LinkedHashMap<>();
        int totalAppearances = 0;
        for (var report : effectiveReports) {
            LocalDate day = report.periodKey();
            for (var item : report.items()) {
                totalAppearances++;
                String resolvedId = TrendWindowIdentity.resolveStableId(item, idsByName);
                String key = TrendWindowIdentity.repoKey(item, resolvedId);
                var acc = repos.computeIfAbsent(key, k -> new RepoAccumulator(k, resolvedId, item));
                acc.record(day, latestEffectiveDate, item);
            }
        }

        // 3. 除去最新有效日榜之外的前序有效日去重分类基准，用于计算 shareDelta（避免与自身比对）
        Map<String, Integer> previousCategoryCounts = new HashMap<>();
        int previousClassifiedCount = 0;
        if (effectiveReports.size() >= 2) {
            Map<String, String> previousRepoCategory = new LinkedHashMap<>();
            for (int i = 1; i < effectiveReports.size(); i++) {
                for (var item : effectiveReports.get(i).items()) {
                    String resolvedId = TrendWindowIdentity.resolveStableId(item, idsByName);
                    String key = TrendWindowIdentity.repoKey(item, resolvedId);
                    String category = TrendWindowIdentity.validCategory(item);
                    if (category != null) {
                        previousRepoCategory.putIfAbsent(key, category);
                    }
                }
            }
            for (String category : previousRepoCategory.values()) {
                previousClassifiedCount++;
                previousCategoryCounts.merge(category, 1, Integer::sum);
            }
        }

        // 4. 汇总去重分母与分类桶
        int classifiedRepos = 0;
        int docListRepos = 0;
        int missingInsightRepos = 0;
        int starsKnownRepos = 0;
        int staleClassifiedRepos = 0;
        Instant oldestStaleAt = null;
        int unverifiedIdentities = 0;
        int radar3ReadyCount = 0;
        Map<String, List<RepoAccumulator>> byCategory = new HashMap<>();

        for (var repo : repos.values()) {
            if (!repo.identityVerified()) unverifiedIdentities++;
            if (repo.latestStarsAdded != null) starsKnownRepos++;
            if (repo.category != null) {
                classifiedRepos++;
                byCategory.computeIfAbsent(repo.category, k -> new ArrayList<>()).add(repo);
                if (repo.classifiedFromStale) {
                    staleClassifiedRepos++;
                    oldestStaleAt = earlier(oldestStaleAt, repo.classifiedAnalyzedAt);
                }
                if (repo.radar3Ready) radar3ReadyCount++;
            } else if ("DOC_LIST".equals(repo.latestRepoType)) {
                docListRepos++;
            } else {
                missingInsightRepos++;
            }
        }

        var windowSummary = new TrendWindowStatsVO.WindowSummary(
                repos.size(), totalAppearances, classifiedRepos, docListRepos + missingInsightRepos,
                docListRepos, missingInsightRepos, starsKnownRepos, staleClassifiedRepos, oldestStaleAt,
                unverifiedIdentities, radar3ReadyCount);

        // 5. 生成 8 大类统计（仅返回窗口内有上榜仓库的分类，保持结果紧凑）
        List<TrendWindowStatsVO.CategoryStat> categories = new ArrayList<>();
        for (var entry : byCategory.entrySet()) {
            String category = entry.getKey();
            var members = entry.getValue();
            int anchorCount = anchorCategoryCounts.getOrDefault(category, 0);
            Double anchorShare = share(anchorCount, anchorClassified);
            int windowUnique = members.size();
            int windowApps = members.stream().mapToInt(RepoAccumulator::appearanceDays).sum();
            Double windowShare = share(windowUnique, classifiedRepos);
            Double shareDelta = (effectiveReports.size() >= 2 && anchorClassified > 0 && previousClassifiedCount > 0)
                    ? delta(anchorCount, anchorClassified, previousCategoryCounts.getOrDefault(category, 0), previousClassifiedCount)
                    : null;

            // 缺失涨星严格不计零，只将非空最新期涨星纳入去重仓库口径中位数计算。
            List<Long> categoryStars = new ArrayList<>();
            int catStaleCount = 0;
            Instant catOldestStale = null;
            for (var member : members) {
                if (member.latestStarsAdded != null) categoryStars.add(member.latestStarsAdded);
                if (member.classifiedFromStale) {
                    catStaleCount++;
                    catOldestStale = earlier(catOldestStale, member.classifiedAnalyzedAt);
                }
            }
            Long maxStars = categoryStars.isEmpty() ? null : Collections.max(categoryStars);
            Double medianStars = median(categoryStars);

            var samples = members.stream()
                    .sorted(Comparator.comparingInt(RepoAccumulator::appearanceDays).reversed()
                            .thenComparing(Comparator.comparing((RepoAccumulator r) -> r.inAnchorDay).reversed())
                            .thenComparingInt(r -> r.latestRank)
                            .thenComparing(r -> r.fullName, String.CASE_INSENSITIVE_ORDER))
                    .limit(MAX_SAMPLE_REPOS)
                    .map(RepoAccumulator::toSample)
                    .toList();

            categories.add(new TrendWindowStatsVO.CategoryStat(
                    category, anchorCount, anchorShare, windowUnique, windowApps, windowShare,
                    shareDelta, categoryStars.size(), medianStars, maxStars, catStaleCount, catOldestStale, samples));
        }
        categories.sort(Comparator.comparingInt(TrendWindowStatsVO.CategoryStat::windowUniqueCount).reversed()
                .thenComparing(Comparator.comparingInt(TrendWindowStatsVO.CategoryStat::anchorDayCount).reversed())
                .thenComparing(Comparator.comparingInt(TrendWindowStatsVO.CategoryStat::windowAppearances).reversed())
                .thenComparing(TrendWindowStatsVO.CategoryStat::category));

        // 6. 生成多日上榜仓库列表（>= 2 份有效更新日）
        record RecurringWithKey(String repoKey, TrendWindowStatsVO.RecurringRepo view) { }
        List<RecurringWithKey> recurringRanked = repos.values().stream()
                .filter(repo -> repo.appearanceDays() >= 2)
                .map(repo -> new RecurringWithKey(repo.repoKey, repo.toRecurring(latestEffectiveDate, duplicateDateSet)))
                .sorted(Comparator.comparingInt((RecurringWithKey r) -> r.view().appearanceDays()).reversed()
                        .thenComparing(Comparator.comparingInt((RecurringWithKey r) -> r.view().consecutiveDays()).reversed())
                        .thenComparing(Comparator.comparingInt((RecurringWithKey r) -> r.view().anchorStreakDays()).reversed())
                        .thenComparingInt(r -> r.view().latestRank())
                        .thenComparing(r -> r.view().fullName(), String.CASE_INSENSITIVE_ORDER))
                .limit(MAX_RECURRING_REPOS)
                .toList();
        List<TrendWindowStatsVO.RecurringRepo> recurring = recurringRanked.stream()
                .map(RecurringWithKey::view)
                .toList();

        // 7. 生成零重复互补「爆发黑马」Top 5：优先窗口内单日爆发新星，不足 5 项时补录未出现在多日默认前排的 2 日爆发仓。
        Set<String> displayedRecurringKeys = new HashSet<>();
        for (int i = 0; i < Math.min(RECURRING_DEFAULT_DISPLAY_LIMIT, recurringRanked.size()); i++) {
            displayedRecurringKeys.add(recurringRanked.get(i).repoKey());
        }
        Comparator<RepoAccumulator> breakoutOrder = Comparator
                .comparing((RepoAccumulator r) -> r.peakStarsAdded != null).reversed()
                .thenComparing(r -> r.peakStarsAdded, Comparator.nullsLast(Comparator.reverseOrder()))
                .thenComparingInt(r -> r.bestRank)
                .thenComparing(r -> r.peakDate, Comparator.reverseOrder())
                .thenComparing(r -> r.fullName, String.CASE_INSENSITIVE_ORDER);
        List<TrendWindowStatsVO.BreakoutRepo> breakoutRepos = new ArrayList<>(MAX_BREAKOUT_REPOS);
        repos.values().stream()
                .filter(repo -> repo.appearanceDays() == 1)
                .sorted(breakoutOrder)
                .limit(MAX_BREAKOUT_REPOS)
                .map(RepoAccumulator::toBreakout)
                .forEach(breakoutRepos::add);
        if (breakoutRepos.size() < MAX_BREAKOUT_REPOS) {
            int remaining = MAX_BREAKOUT_REPOS - breakoutRepos.size();
            repos.values().stream()
                    .filter(repo -> repo.appearanceDays() == 2 && !displayedRecurringKeys.contains(repo.repoKey))
                    .sorted(breakoutOrder)
                    .limit(remaining)
                    .map(RepoAccumulator::toBreakout)
                    .forEach(breakoutRepos::add);
        }

        // 8. 生成编程语言风向分布（100% 覆盖未解读与资料清单项目；缺失语言统一归入末尾 null 项）
        List<TrendWindowStatsVO.LanguageStat> languages = buildLanguageStats(repos.values(), repos.size());

        // 9. 计算窗口有效换代平均换血率（相邻有效更新日新面孔加权占比；不足 2 份有效更新时为 null）
        Double turnoverRate = computeTurnoverRate(selection.dailyPulse());

        int effectiveDays = selection.effectiveDates().size();
        String sampleStatus = effectiveDays < 3 ? "INSUFFICIENT" : effectiveDays < 5 ? "LIMITED" : "SUFFICIENT";
        return new TrendWindowStatsVO(
                "DAILY", anchorDate, selection.windowStart(), anchorDate, WINDOW_DAYS,
                effectiveDays, selection.effectiveDates(), selection.missingDates(), sampleStatus,
                anchorSummary, windowSummary, categories, recurring,
                effectiveDays, selection.naturalSpanDays(),
                selection.effectiveDates(), selection.duplicateDates(), selection.dailyPulse(),
                breakoutRepos, languages, turnoverRate, comparison);
    }

    /**
     * 紧贴当前窗起始日前一日（currentWindowStart - 1）往回切分严格零重叠的上期有效窗；
     * 仅当上期实际纳入 >= 3 份有效更新时输出周环比对比，避免不足两期时产生残缺假趋势。
     */
    private static TrendWindowStatsVO.PreviousComparison computePreviousComparison(
            WindowSelection currentSelection, TrendWindowStatsVO currentStats, List<TrendReportVO> allReports) {
        if (allReports == null || allReports.isEmpty()) {
            return null;
        }
        LocalDate prevMaxEnd = currentSelection.windowStart().minusDays(1);
        LocalDate prevMinStart = prevMaxEnd.minusDays(MAX_LOOKBACK_DAYS - 1);
        LocalDate prevAnchor = null;
        List<TrendReportVO> priorPool = new ArrayList<>();
        for (var report : allReports) {
            if (report == null || report.periodKey() == null) continue;
            LocalDate day = report.periodKey();
            if (!day.isAfter(prevMaxEnd)) {
                priorPool.add(report);
                if (!day.isBefore(prevMinStart) && (prevAnchor == null || day.isAfter(prevAnchor))) {
                    prevAnchor = day;
                }
            }
        }
        if (prevAnchor == null) {
            return null;
        }
        WindowSelection prevSelection = selectWindow(prevAnchor, priorPool);
        if (prevSelection.effectiveDates().size() < MIN_COMPARISON_EFFECTIVE_DAYS) {
            return null;
        }
        TrendWindowStatsVO prevStats = aggregateCore(prevSelection, null);

        int curUnique = currentStats.windowSummary().uniqueRepoCount();
        int prevUnique = prevStats.windowSummary().uniqueRepoCount();
        int uniqueDelta = curUnique - prevUnique;
        Double uniqueDeltaRate = prevUnique > 0
                ? BigDecimal.valueOf(uniqueDelta)
                        .divide(BigDecimal.valueOf(prevUnique), 4, RoundingMode.HALF_UP)
                        .doubleValue()
                : null;

        Double turnoverDelta = (currentStats.turnoverRate() != null && prevStats.turnoverRate() != null)
                ? BigDecimal.valueOf(currentStats.turnoverRate())
                        .subtract(BigDecimal.valueOf(prevStats.turnoverRate()))
                        .setScale(4, RoundingMode.HALF_UP)
                        .doubleValue()
                : null;

        Map<String, TrendWindowStatsVO.CategoryStat> prevCatByCode = new HashMap<>();
        for (var cat : prevStats.categories()) {
            prevCatByCode.put(cat.category(), cat);
        }
        int curClassified = currentStats.windowSummary().classifiedRepoCount();
        int prevClassified = prevStats.windowSummary().classifiedRepoCount();
        List<TrendWindowStatsVO.CategoryComparison> categoryComparisons = new ArrayList<>(currentStats.categories().size());
        for (var curCat : currentStats.categories()) {
            var prevCat = prevCatByCode.get(curCat.category());
            int prevCount = prevCat == null ? 0 : prevCat.windowUniqueCount();
            Double prevShare = prevClassified > 0 ? share(prevCount, prevClassified) : null;
            Double shareDelta = (curClassified > 0 && prevClassified > 0)
                    ? delta(curCat.windowUniqueCount(), curClassified, prevCount, prevClassified)
                    : null;
            categoryComparisons.add(new TrendWindowStatsVO.CategoryComparison(
                    curCat.category(), prevCount, prevShare, shareDelta));
        }

        return new TrendWindowStatsVO.PreviousComparison(
                prevStats.windowStart(),
                prevStats.windowEnd(),
                prevStats.effectiveDays(),
                prevUnique,
                uniqueDelta,
                uniqueDeltaRate,
                prevClassified,
                prevStats.turnoverRate(),
                turnoverDelta,
                categoryComparisons);
    }

    private static List<TrendWindowStatsVO.LanguageStat> buildLanguageStats(
            Collection<RepoAccumulator> allRepos, int totalUniqueRepos) {
        if (allRepos.isEmpty()) return List.of();
        final class LangBucket {
            final String label;
            int uniqueCount;
            int appearances;

            LangBucket(String label) {
                this.label = label;
            }
        }
        Map<String, LangBucket> buckets = new LinkedHashMap<>();
        for (var repo : allRepos) {
            String raw = repo.primaryLanguage;
            String normalized = (raw == null || raw.isBlank()) ? "" : raw.strip().toLowerCase(Locale.ROOT);
            String label = normalized.isEmpty() ? null : raw.strip();
            LangBucket bucket = buckets.computeIfAbsent(normalized, k -> new LangBucket(label));
            bucket.uniqueCount++;
            bucket.appearances += repo.appearanceDays();
        }
        return buckets.values().stream()
                .map(b -> new TrendWindowStatsVO.LanguageStat(
                        b.label, b.uniqueCount, b.appearances, share(b.uniqueCount, totalUniqueRepos)))
                .sorted(Comparator
                        .comparing((TrendWindowStatsVO.LanguageStat s) -> s.language() == null)
                        .thenComparing(Comparator.comparingInt(TrendWindowStatsVO.LanguageStat::windowUniqueCount).reversed())
                        .thenComparing(Comparator.comparingInt(TrendWindowStatsVO.LanguageStat::windowAppearances).reversed())
                        .thenComparing(s -> s.language() == null ? "" : s.language(), String.CASE_INSENSITIVE_ORDER))
                .toList();
    }

    private static Double computeTurnoverRate(List<TrendWindowStatsVO.DailyPulse> dailyPulse) {
        int freshTotal = 0;
        int itemTotal = 0;
        for (var pulse : dailyPulse) {
            if (TrendSnapshotDiffer.STATUS_UPDATED.equals(pulse.status())
                    && pulse.newFaceCount() != null
                    && pulse.itemCount() > 0) {
                freshTotal += pulse.newFaceCount();
                itemTotal += pulse.itemCount();
            }
        }
        return itemTotal > 0 ? share(freshTotal, itemTotal) : null;
    }

    /**
     * 执行「收齐 7 份独立有效更新 · 最长回溯 10 个自然日硬刹车」有界弹性窗选择与去重，供 2A 统计与 2B 简报共用。
     */
    static WindowSelection selectWindow(LocalDate anchorDate, List<TrendReportVO> reports) {
        Objects.requireNonNull(anchorDate, "anchorDate");
        Objects.requireNonNull(reports, "reports");
        LocalDate maxStart = anchorDate.minusDays(MAX_LOOKBACK_DAYS - 1);

        // 先在最长 10 个自然日闭区间内按日期保留最新采集快照，绝不越过 10 日硬刹车纳入更早历史。
        Map<LocalDate, TrendReportVO> byDate = TrendWindowIdentity.latestByDateInWindow(anchorDate, maxStart, reports);
        if (!byDate.containsKey(anchorDate)) {
            throw new IllegalArgumentException("锚点日期缺少已发布日报: " + anchorDate);
        }

        List<TrendReportVO> ascAvailable = new ArrayList<>();
        for (int offset = MAX_LOOKBACK_DAYS - 1; offset >= 0; offset--) {
            TrendReportVO report = byDate.get(anchorDate.minusDays(offset));
            if (report != null) {
                ascAvailable.add(report);
            }
        }
        Map<String, Set<String>> scanIdsByName = TrendWindowIdentity.indexRepositoryIds(ascAvailable);
        var analysis = TrendSnapshotDiffer.resolveSequence(ascAvailable, scanIdsByName);

        // 从锚点日向过去倒序收集独立有效更新，收满 7 份或触达 10 日硬刹车即停止。
        // 若锚点日为冻榜日，其首发有效更新日必然在 [maxStart, anchorDate] 之内并归并计为第 1 份有效更新。
        List<TrendReportVO> effectiveReports = new ArrayList<>();
        for (int offset = 0; offset < MAX_LOOKBACK_DAYS && effectiveReports.size() < WINDOW_DAYS; offset++) {
            LocalDate day = anchorDate.minusDays(offset);
            var cls = analysis.of(day);
            if (cls != null && !cls.isUnchanged()) {
                effectiveReports.add(cls.report());
            }
        }
        if (effectiveReports.isEmpty()) {
            throw new IllegalStateException("弹性窗口未能解析出任何有效更新日: " + anchorDate);
        }

        LocalDate windowStart = effectiveReports.getLast().periodKey();
        int naturalSpanDays = (int) (anchorDate.toEpochDay() - windowStart.toEpochDay()) + 1;
        Map<String, Set<String>> windowIdsByName = TrendWindowIdentity.indexRepositoryIds(effectiveReports);

        // 升序构建实际窗口 [windowStart, anchorDate] 内的样本脉搏节点，同时收集降序有效日、同榜日与缺采日。
        List<TrendWindowStatsVO.DailyPulse> dailyPulse = new ArrayList<>(naturalSpanDays);
        List<LocalDate> effectiveDatesDesc = new ArrayList<>(effectiveReports.size());
        List<LocalDate> duplicateDatesAsc = new ArrayList<>();
        List<LocalDate> missingDatesAsc = new ArrayList<>();

        Set<String> prevEffectiveKeys = null;
        for (LocalDate day = windowStart; !day.isAfter(anchorDate); day = day.plusDays(1)) {
            var cls = analysis.of(day);
            if (cls == null) {
                missingDatesAsc.add(day);
                dailyPulse.add(new TrendWindowStatsVO.DailyPulse(day, "MISSING", null, 0, null));
            } else if (cls.isUnchanged()) {
                duplicateDatesAsc.add(day);
                dailyPulse.add(new TrendWindowStatsVO.DailyPulse(
                        day, TrendSnapshotDiffer.STATUS_UNCHANGED, cls.duplicateOfDate(),
                        cls.report().items().size(), null));
            } else {
                Set<String> currentKeys = repoKeySet(cls.report(), windowIdsByName);
                Integer newFaceCount = null;
                if (prevEffectiveKeys != null) {
                    int freshCount = 0;
                    for (String key : currentKeys) {
                        if (!prevEffectiveKeys.contains(key)) {
                            freshCount++;
                        }
                    }
                    newFaceCount = freshCount;
                }
                prevEffectiveKeys = currentKeys;
                dailyPulse.add(new TrendWindowStatsVO.DailyPulse(
                        day, TrendSnapshotDiffer.STATUS_UPDATED, null,
                        cls.report().items().size(), newFaceCount));
            }
        }
        for (var report : effectiveReports) {
            effectiveDatesDesc.add(report.periodKey());
        }
        List<LocalDate> duplicateDatesDesc = new ArrayList<>(duplicateDatesAsc);
        Collections.reverse(duplicateDatesDesc);
        List<LocalDate> missingDatesDesc = new ArrayList<>(missingDatesAsc);
        Collections.reverse(missingDatesDesc);

        var anchorCls = analysis.of(anchorDate);
        LocalDate anchorDuplicateOfDate = anchorCls != null && anchorCls.isUnchanged()
                ? anchorCls.duplicateOfDate() : null;

        return new WindowSelection(
                anchorDate, windowStart, naturalSpanDays, anchorDuplicateOfDate,
                effectiveReports, effectiveDatesDesc, duplicateDatesDesc, missingDatesDesc,
                dailyPulse, windowIdsByName);
    }

    private static Set<String> repoKeySet(TrendReportVO report, Map<String, Set<String>> idsByName) {
        Set<String> keys = new HashSet<>(report.items().size() * 2);
        for (var item : report.items()) {
            String resolvedId = TrendWindowIdentity.resolveStableId(item, idsByName);
            keys.add(TrendWindowIdentity.repoKey(item, resolvedId));
        }
        return keys;
    }

    private static Instant earlier(Instant current, Instant candidate) {
        if (candidate == null) return current;
        return current == null || candidate.isBefore(current) ? candidate : current;
    }

    private static Double share(int numerator, int denominator) {
        if (denominator <= 0) return null;
        return BigDecimal.valueOf(numerator)
                .divide(BigDecimal.valueOf(denominator), 4, RoundingMode.HALF_UP)
                .doubleValue();
    }

    private static Double delta(int anchorCount, int anchorDenom, int prevCount, int prevDenom) {
        // 先以高精度计算占比差值再四舍五入，避免两侧各自舍入叠加误差或浮点尾数噪声。
        BigDecimal anchor = BigDecimal.valueOf(anchorCount).divide(BigDecimal.valueOf(anchorDenom), 8, RoundingMode.HALF_UP);
        BigDecimal prev = BigDecimal.valueOf(prevCount).divide(BigDecimal.valueOf(prevDenom), 8, RoundingMode.HALF_UP);
        return anchor.subtract(prev).setScale(4, RoundingMode.HALF_UP).doubleValue();
    }

    /** 缺失值不参与计算；奇数取中位值，偶数取中间两数平均值。 */
    static Double median(List<Long> values) {
        if (values == null || values.isEmpty()) return null;
        List<Long> sorted = new ArrayList<>(values);
        Collections.sort(sorted);
        int size = sorted.size();
        int mid = size / 2;
        if (size % 2 == 1) return (double) sorted.get(mid);
        return (sorted.get(mid - 1) + sorted.get(mid)) / 2.0;
    }

    /** 计算降序不重复日期序列中的最长连续自然日跨度（无冻榜兼容入口）。 */
    static int longestConsecutiveDays(List<LocalDate> descDates) {
        return longestConsecutiveDays(descDates, Set.of());
    }

    /** 计算降序有效更新日期序列中的最长连续期数：中间若仅隔冻榜同榜日仍视为连续，遇缺采日自然断开。 */
    static int longestConsecutiveDays(List<LocalDate> descDates, Set<LocalDate> duplicateDateSet) {
        if (descDates.isEmpty()) return 0;
        int best = 1;
        int current = 1;
        for (int i = 1; i < descDates.size(); i++) {
            if (isAdjacentEffective(descDates.get(i), descDates.get(i - 1), duplicateDateSet)) {
                current++;
                if (current > best) best = current;
            } else {
                current = 1;
            }
        }
        return best;
    }

    /** 计算截至目标日的连续自然日上榜天数（无冻榜兼容入口）。 */
    static int anchorStreakDays(List<LocalDate> descDates, LocalDate anchorDate) {
        return anchorStreakDays(descDates, anchorDate, Set.of());
    }

    /** 计算截至最新有效更新日的连续上榜有效期数：中间跳过冻榜同榜日而不虚增天数，遇缺采或未上榜即停。 */
    static int anchorStreakDays(List<LocalDate> descDates, LocalDate latestEffectiveDate,
                                Set<LocalDate> duplicateDateSet) {
        if (descDates.isEmpty() || !descDates.getFirst().equals(latestEffectiveDate)) {
            return 0;
        }
        int streak = 1;
        for (int i = 1; i < descDates.size(); i++) {
            if (isAdjacentEffective(descDates.get(i), descDates.get(i - 1), duplicateDateSet)) {
                streak++;
            } else {
                break;
            }
        }
        return streak;
    }

    /** 判断两个有效更新日之间是否仅间隔冻榜同榜日（无缺采日），从而不因冻榜误断连榜也不虚增天数。 */
    private static boolean isAdjacentEffective(LocalDate earlier, LocalDate later, Set<LocalDate> duplicateDateSet) {
        LocalDate cursor = later.minusDays(1);
        while (duplicateDateSet.contains(cursor)) {
            cursor = cursor.minusDays(1);
        }
        return cursor.equals(earlier);
    }

    /**
     * 冻结的弹性窗口选择结果，供 2A 确定性统计与 2B 简报输入组装共用同一套去重切片。
     */
    record WindowSelection(
            LocalDate anchorDate,
            LocalDate windowStart,
            int naturalSpanDays,
            LocalDate anchorDuplicateOfDate,
            List<TrendReportVO> effectiveReports,
            List<LocalDate> effectiveDates,
            List<LocalDate> duplicateDates,
            List<LocalDate> missingDates,
            List<TrendWindowStatsVO.DailyPulse> dailyPulse,
            Map<String, Set<String>> idsByName) {
        WindowSelection {
            effectiveReports = List.copyOf(effectiveReports);
            effectiveDates = List.copyOf(effectiveDates);
            duplicateDates = List.copyOf(duplicateDates);
            missingDates = List.copyOf(missingDates);
            dailyPulse = List.copyOf(dailyPulse);
        }
    }

    private static final class RepoAccumulator {
        private final String repoKey;
        private final String repositoryId;
        private final String fullName;
        private final String repoUrl;
        private final int latestRank;
        private final String latestRepoType;
        private final String latestInsightStatus;
        private final List<LocalDate> appearedDates = new ArrayList<>();
        private final List<TrendWindowStatsVO.AppearancePoint> historyDesc = new ArrayList<>();
        private final List<Long> starsHistory = new ArrayList<>();
        private boolean inAnchorDay;
        private int bestRank;
        private Long latestStarsAdded;
        private String primaryLanguage;
        private LocalDate peakDate;
        private Long peakStarsAdded;
        private int peakRank;
        private String category;
        private String definition;
        private String classifiedStatus;
        private Instant classifiedAnalyzedAt;
        private boolean classifiedFromStale;
        private boolean radar3Ready;

        private RepoAccumulator(String repoKey, String repositoryId, TrendProjectVO latestSnapshot) {
            this.repoKey = repoKey;
            this.repositoryId = repositoryId;
            this.fullName = latestSnapshot.fullName();
            this.repoUrl = latestSnapshot.repoUrl();
            this.latestRank = latestSnapshot.rankNum();
            this.bestRank = latestSnapshot.rankNum();
            this.peakRank = latestSnapshot.rankNum();
            this.latestRepoType = latestSnapshot.repoType();
            this.latestInsightStatus = latestSnapshot.insightStatus();
            if (latestSnapshot.primaryLanguage() != null && !latestSnapshot.primaryLanguage().isBlank()) {
                this.primaryLanguage = latestSnapshot.primaryLanguage().strip();
            }
        }

        private void record(LocalDate day, LocalDate latestEffectiveDate, TrendProjectVO item) {
            Long validStars = (item.starsAdded() != null && item.starsAdded() >= 0) ? item.starsAdded() : null;
            if (appearedDates.isEmpty() || !appearedDates.getLast().equals(day)) {
                appearedDates.add(day);
                historyDesc.add(new TrendWindowStatsVO.AppearancePoint(day, item.rankNum(), validStars));
            }
            if (day.equals(latestEffectiveDate)) inAnchorDay = true;
            if (item.rankNum() < bestRank) bestRank = item.rankNum();
            if (primaryLanguage == null && item.primaryLanguage() != null && !item.primaryLanguage().isBlank()) {
                primaryLanguage = item.primaryLanguage().strip();
            }
            if (validStars != null) {
                starsHistory.add(validStars);
                if (latestStarsAdded == null) latestStarsAdded = validStars;
            }
            updatePeak(day, item.rankNum(), validStars);
            String validCat = TrendWindowIdentity.validCategory(item);
            if (category == null && validCat != null) {
                category = validCat;
                definition = item.insight().definition();
                classifiedStatus = item.insightStatus();
                classifiedAnalyzedAt = item.insight().analyzedAt();
                classifiedFromStale = "STALE".equals(item.insightStatus());
                radar3Ready = TrendInsightCodec.TREND_SIGNAL_RULES.contains(item.insight().ruleVersion())
                        && item.insight().trendSignal() != null && !item.insight().trendSignal().isBlank();
            }
        }

        private void updatePeak(LocalDate day, int rank, Long validStars) {
            if (peakDate == null) {
                peakDate = day;
                peakRank = rank;
                peakStarsAdded = validStars;
                return;
            }
            if (validStars != null) {
                if (peakStarsAdded == null || validStars > peakStarsAdded
                        || (validStars.equals(peakStarsAdded) && rank < peakRank)) {
                    peakStarsAdded = validStars;
                    peakDate = day;
                    peakRank = rank;
                }
            } else if (peakStarsAdded == null && rank < peakRank) {
                peakDate = day;
                peakRank = rank;
            }
        }

        private boolean identityVerified() { return repositoryId != null; }
        private int appearanceDays() { return appearedDates.size(); }
        private LocalDate latestAppearedDate() { return appearedDates.isEmpty() ? null : appearedDates.getFirst(); }

        private TrendWindowStatsVO.SampleRepo toSample() {
            return new TrendWindowStatsVO.SampleRepo(repositoryId, identityVerified(), fullName, repoUrl,
                    inAnchorDay, appearanceDays(), latestRank, latestStarsAdded, latestAppearedDate());
        }

        private TrendWindowStatsVO.RecurringRepo toRecurring(LocalDate latestEffectiveDate,
                                                             Set<LocalDate> duplicateDateSet) {
            List<TrendWindowStatsVO.AppearancePoint> historyAsc = new ArrayList<>(historyDesc);
            Collections.reverse(historyAsc);
            return new TrendWindowStatsVO.RecurringRepo(repositoryId, identityVerified(), fullName, repoUrl,
                    inAnchorDay, category, definition, appearanceDays(),
                    longestConsecutiveDays(appearedDates, duplicateDateSet),
                    anchorStreakDays(appearedDates, latestEffectiveDate, duplicateDateSet),
                    latestRank, bestRank, latestStarsAdded, median(starsHistory), appearedDates,
                    classifiedStatus != null ? classifiedStatus : latestInsightStatus, classifiedAnalyzedAt,
                    latestAppearedDate(), historyAsc);
        }

        private TrendWindowStatsVO.BreakoutRepo toBreakout() {
            return new TrendWindowStatsVO.BreakoutRepo(repositoryId, identityVerified(), fullName, repoUrl,
                    inAnchorDay, primaryLanguage, category, definition, appearanceDays(),
                    bestRank, peakDate != null ? peakDate : latestAppearedDate(), peakStarsAdded, latestAppearedDate());
        }
    }
}
