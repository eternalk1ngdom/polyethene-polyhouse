package com.polyethene.polyhouse.service.trend;

import com.polyethene.polyhouse.model.entity.TrendRepoAppearanceRecord;
import com.polyethene.polyhouse.model.entity.TrendRepoCatalogRecord;
import com.polyethene.polyhouse.model.vo.TrendWindowStatsVO;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.*;

/**
 * 30 日榜内风向确定性轻表聚合器：无状态纯计算，直接基于 005 派生双表聚合，免反序列化整期大 JSON 且零 AI 费用。
 * 采用「收齐 30 份独立有效更新、最长回溯 45 个自然日硬刹车」有界弹性窗，自动跳过 UNCHANGED 冻榜日；
 * 站内历史不足 30 份有效更新时渐进如实返回已归档份数，首期不计算 90 天跨月环比（previousComparison 恒为 null）。
 */
public final class TrendMonthWindowAggregator {
    /** 30 日窗口目标独立有效更新份数。 */
    public static final int WINDOW_DAYS = 30;
    /** 30 日有界弹性窗最长回溯自然日数硬刹车（含锚点日，即 [anchorDate - 44, anchorDate]）。 */
    public static final int MAX_LOOKBACK_DAYS = 45;
    private static final int MAX_SAMPLE_REPOS = 50;
    private static final int MAX_RECURRING_REPOS = 15;
    private static final int RECURRING_DEFAULT_DISPLAY_LIMIT = 5;
    private static final int MAX_BREAKOUT_REPOS = 5;

    private TrendMonthWindowAggregator() { }

    /**
     * 基于最长 45 自然日内的 005 上榜流水与去重目录元数据生成 30 日确定性风向统计。
     * @param anchorDate 观察窗口锚点日期（北京时间）
     * @param appearances 区间 [anchorDate - 44, anchorDate] 内的流水行（可为任意序）
     * @param catalogByKey 涉及仓库的目录元数据映射，用于补齐 repoUrl、repositoryId 与中文一句话定位
     * @return 冻结的 30 日确定性风向统计结果
     */
    public static TrendWindowStatsVO aggregate(LocalDate anchorDate,
                                               List<TrendRepoAppearanceRecord> appearances,
                                               Map<String, TrendRepoCatalogRecord> catalogByKey) {
        Objects.requireNonNull(anchorDate, "anchorDate");
        Objects.requireNonNull(appearances, "appearances");
        Map<String, TrendRepoCatalogRecord> safeCatalog = catalogByKey == null ? Map.of() : catalogByKey;
        LocalDate maxStart = anchorDate.minusDays(MAX_LOOKBACK_DAYS - 1);

        // 1. 按自然日分组并按名次升序整理，仅保留 [maxStart, anchorDate] 闭区间内的流水。
        Map<LocalDate, List<TrendRepoAppearanceRecord>> byDate = new HashMap<>();
        for (var row : appearances) {
            if (row == null || row.periodDate() == null) continue;
            LocalDate day = row.periodDate();
            if (day.isBefore(maxStart) || day.isAfter(anchorDate)) continue;
            byDate.computeIfAbsent(day, k -> new ArrayList<>()).add(row);
        }
        if (!byDate.containsKey(anchorDate)) {
            throw new IllegalArgumentException("锚点日期缺少 005 派生上榜流水: " + anchorDate);
        }
        for (var list : byDate.values()) {
            list.sort(Comparator.comparingInt(TrendRepoAppearanceRecord::rankNum));
        }

        // 2. 从锚点日向过去倒序收集独立 UPDATED 有效更新日，收满 30 份或触达 45 日硬刹车即停。
        List<LocalDate> effectiveDatesDesc = new ArrayList<>(WINDOW_DAYS);
        for (int offset = 0; offset < MAX_LOOKBACK_DAYS && effectiveDatesDesc.size() < WINDOW_DAYS; offset++) {
            LocalDate day = anchorDate.minusDays(offset);
            List<TrendRepoAppearanceRecord> rows = byDate.get(day);
            if (rows != null && !rows.isEmpty() && !isUnchangedDay(rows)) {
                effectiveDatesDesc.add(day);
            }
        }
        // 极端兜底：若连续冻榜横跨整个 45 天硬刹车，选取区间内最早存在的榜单日作为唯一基准快照。
        if (effectiveDatesDesc.isEmpty()) {
            LocalDate earliestAvailable = byDate.keySet().stream().min(LocalDate::compareTo)
                    .orElseThrow(() -> new IllegalStateException("30 日弹性窗未能解析任何有效日: " + anchorDate));
            effectiveDatesDesc.add(earliestAvailable);
        }

        LocalDate latestEffectiveDate = effectiveDatesDesc.getFirst();
        LocalDate windowStart = effectiveDatesDesc.getLast();
        int naturalSpanDays = (int) (anchorDate.toEpochDay() - windowStart.toEpochDay()) + 1;
        Set<LocalDate> effectiveDateSet = new HashSet<>(effectiveDatesDesc);

        // 3. 升序构建实际闭区间 [windowStart, anchorDate] 内的每日样本脉搏、同榜日与缺采日。
        List<TrendWindowStatsVO.DailyPulse> dailyPulse = new ArrayList<>(naturalSpanDays);
        List<LocalDate> duplicateDatesAsc = new ArrayList<>();
        List<LocalDate> missingDatesAsc = new ArrayList<>();
        Set<String> prevEffectiveKeys = null;

        for (LocalDate day = windowStart; !day.isAfter(anchorDate); day = day.plusDays(1)) {
            List<TrendRepoAppearanceRecord> rows = byDate.get(day);
            if (rows == null || rows.isEmpty()) {
                missingDatesAsc.add(day);
                dailyPulse.add(new TrendWindowStatsVO.DailyPulse(day, "MISSING", null, 0, null));
            } else if (!effectiveDateSet.contains(day)) {
                duplicateDatesAsc.add(day);
                LocalDate dupOf = resolveDuplicateOfDate(rows);
                dailyPulse.add(new TrendWindowStatsVO.DailyPulse(
                        day, TrendSnapshotDiffer.STATUS_UNCHANGED, dupOf, rows.size(), null));
            } else {
                Set<String> currentKeys = new HashSet<>(rows.size() * 2);
                for (var row : rows) {
                    currentKeys.add(row.repoKey());
                }
                Integer newFaceCount = null;
                if (prevEffectiveKeys != null) {
                    int fresh = 0;
                    for (String key : currentKeys) {
                        if (!prevEffectiveKeys.contains(key)) {
                            fresh++;
                        }
                    }
                    newFaceCount = fresh;
                }
                prevEffectiveKeys = currentKeys;
                dailyPulse.add(new TrendWindowStatsVO.DailyPulse(
                        day, TrendSnapshotDiffer.STATUS_UPDATED, null, rows.size(), newFaceCount));
            }
        }
        List<LocalDate> duplicateDatesDesc = new ArrayList<>(duplicateDatesAsc);
        Collections.reverse(duplicateDatesDesc);
        List<LocalDate> missingDatesDesc = new ArrayList<>(missingDatesAsc);
        Collections.reverse(missingDatesDesc);
        Set<LocalDate> duplicateDateSet = new HashSet<>(duplicateDatesDesc);

        // 4. 最新有效日榜分母与分类计数。
        List<TrendRepoAppearanceRecord> latestRows = byDate.get(latestEffectiveDate);
        int anchorClassified = 0;
        int anchorMissingInsight = 0;
        Map<String, Integer> anchorCategoryCounts = new HashMap<>();
        for (var row : latestRows) {
            String cat = validCategory(row.category());
            if (cat != null) {
                anchorClassified++;
                anchorCategoryCounts.merge(cat, 1, Integer::sum);
            } else {
                anchorMissingInsight++;
            }
        }
        var anchorSummary = new TrendWindowStatsVO.AnchorSummary(
                latestRows.size(), anchorClassified, anchorMissingInsight, 0, anchorMissingInsight);

        // 5. 有效更新去重仓库池聚合（按有效更新日降序遍历，首次出现即窗口内最新快照）。
        Map<String, MonthRepoAccumulator> repos = new LinkedHashMap<>();
        int totalAppearances = 0;
        for (LocalDate day : effectiveDatesDesc) {
            List<TrendRepoAppearanceRecord> rows = byDate.get(day);
            for (var row : rows) {
                totalAppearances++;
                TrendRepoCatalogRecord catalog = safeCatalog.get(row.repoKey());
                var acc = repos.computeIfAbsent(row.repoKey(), k -> new MonthRepoAccumulator(row, catalog));
                acc.record(day, latestEffectiveDate, row);
            }
        }

        // 6. 除去最新有效日之外的前序有效日去重分类基准，用于计算 shareDelta。
        Map<String, Integer> previousCategoryCounts = new HashMap<>();
        int previousClassifiedCount = 0;
        if (effectiveDatesDesc.size() >= 2) {
            Map<String, String> previousRepoCategory = new LinkedHashMap<>();
            for (int i = 1; i < effectiveDatesDesc.size(); i++) {
                for (var row : byDate.get(effectiveDatesDesc.get(i))) {
                    String cat = validCategory(row.category());
                    if (cat != null) {
                        previousRepoCategory.putIfAbsent(row.repoKey(), cat);
                    }
                }
            }
            for (String cat : previousRepoCategory.values()) {
                previousClassifiedCount++;
                previousCategoryCounts.merge(cat, 1, Integer::sum);
            }
        }

        // 7. 汇总去重分母与分类桶。
        int classifiedRepos = 0;
        int missingInsightRepos = 0;
        int starsKnownRepos = 0;
        int staleClassifiedRepos = 0;
        int unverifiedIdentities = 0;
        Map<String, List<MonthRepoAccumulator>> byCategory = new HashMap<>();

        for (var repo : repos.values()) {
            if (!repo.identityVerified()) unverifiedIdentities++;
            if (repo.latestStarsAdded != null) starsKnownRepos++;
            if (repo.category != null) {
                classifiedRepos++;
                byCategory.computeIfAbsent(repo.category, k -> new ArrayList<>()).add(repo);
                if (repo.classifiedFromStale) staleClassifiedRepos++;
            } else {
                missingInsightRepos++;
            }
        }
        var windowSummary = new TrendWindowStatsVO.WindowSummary(
                repos.size(), totalAppearances, classifiedRepos, missingInsightRepos,
                0, missingInsightRepos, starsKnownRepos, staleClassifiedRepos, null,
                unverifiedIdentities, 0);

        // 8. 8 大类聚合统计（与 7 日版排序与中位数口径完全一致）。
        List<TrendWindowStatsVO.CategoryStat> categories = new ArrayList<>();
        for (var entry : byCategory.entrySet()) {
            String category = entry.getKey();
            var members = entry.getValue();
            int anchorCount = anchorCategoryCounts.getOrDefault(category, 0);
            Double anchorShare = share(anchorCount, anchorClassified);
            int windowUnique = members.size();
            int windowApps = members.stream().mapToInt(MonthRepoAccumulator::appearanceDays).sum();
            Double windowShare = share(windowUnique, classifiedRepos);
            Double shareDelta = (effectiveDatesDesc.size() >= 2 && anchorClassified > 0 && previousClassifiedCount > 0)
                    ? delta(anchorCount, anchorClassified, previousCategoryCounts.getOrDefault(category, 0), previousClassifiedCount)
                    : null;

            List<Long> categoryStars = new ArrayList<>();
            int catStaleCount = 0;
            for (var member : members) {
                if (member.latestStarsAdded != null) categoryStars.add(member.latestStarsAdded);
                if (member.classifiedFromStale) catStaleCount++;
            }
            Long maxStars = categoryStars.isEmpty() ? null : Collections.max(categoryStars);
            Double medianStars = TrendWindowAggregator.median(categoryStars);

            var samples = members.stream()
                    .sorted(Comparator.comparingInt(MonthRepoAccumulator::appearanceDays).reversed()
                            .thenComparing(Comparator.comparing((MonthRepoAccumulator r) -> r.inAnchorDay).reversed())
                            .thenComparingInt(r -> r.latestRank)
                            .thenComparing(r -> r.fullName, String.CASE_INSENSITIVE_ORDER))
                    .limit(MAX_SAMPLE_REPOS)
                    .map(MonthRepoAccumulator::toSample)
                    .toList();

            categories.add(new TrendWindowStatsVO.CategoryStat(
                    category, anchorCount, anchorShare, windowUnique, windowApps, windowShare,
                    shareDelta, categoryStars.size(), medianStars, maxStars, catStaleCount, null, samples));
        }
        categories.sort(Comparator.comparingInt(TrendWindowStatsVO.CategoryStat::windowUniqueCount).reversed()
                .thenComparing(Comparator.comparingInt(TrendWindowStatsVO.CategoryStat::anchorDayCount).reversed())
                .thenComparing(Comparator.comparingInt(TrendWindowStatsVO.CategoryStat::windowAppearances).reversed())
                .thenComparing(TrendWindowStatsVO.CategoryStat::category));

        // 9. 多日上榜常青仓库（>= 2 份有效更新日）。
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

        // 10. 零重复互补「爆发黑马」Top 5。
        Set<String> displayedRecurringKeys = new HashSet<>();
        for (int i = 0; i < Math.min(RECURRING_DEFAULT_DISPLAY_LIMIT, recurringRanked.size()); i++) {
            displayedRecurringKeys.add(recurringRanked.get(i).repoKey());
        }
        Comparator<MonthRepoAccumulator> breakoutOrder = Comparator
                .comparing((MonthRepoAccumulator r) -> r.peakStarsAdded != null).reversed()
                .thenComparing(r -> r.peakStarsAdded, Comparator.nullsLast(Comparator.reverseOrder()))
                .thenComparingInt(r -> r.bestRank)
                .thenComparing(r -> r.peakDate, Comparator.reverseOrder())
                .thenComparing(r -> r.fullName, String.CASE_INSENSITIVE_ORDER);
        List<TrendWindowStatsVO.BreakoutRepo> breakoutRepos = new ArrayList<>(MAX_BREAKOUT_REPOS);
        repos.values().stream()
                .filter(repo -> repo.appearanceDays() == 1)
                .sorted(breakoutOrder)
                .limit(MAX_BREAKOUT_REPOS)
                .map(MonthRepoAccumulator::toBreakout)
                .forEach(breakoutRepos::add);
        if (breakoutRepos.size() < MAX_BREAKOUT_REPOS) {
            int remaining = MAX_BREAKOUT_REPOS - breakoutRepos.size();
            repos.values().stream()
                    .filter(repo -> repo.appearanceDays() == 2 && !displayedRecurringKeys.contains(repo.repoKey))
                    .sorted(breakoutOrder)
                    .limit(remaining)
                    .map(MonthRepoAccumulator::toBreakout)
                    .forEach(breakoutRepos::add);
        }

        // 11. 编程语言分布与有效日均换血率。
        List<TrendWindowStatsVO.LanguageStat> languages = buildLanguageStats(repos.values(), repos.size());
        Double turnoverRate = computeTurnoverRate(dailyPulse);

        int effectiveDays = effectiveDatesDesc.size();
        String sampleStatus = effectiveDays < 3 ? "INSUFFICIENT" : effectiveDays < 5 ? "LIMITED" : "SUFFICIENT";

        return new TrendWindowStatsVO(
                "DAILY", anchorDate, windowStart, anchorDate, WINDOW_DAYS,
                effectiveDays, effectiveDatesDesc, missingDatesDesc, sampleStatus,
                anchorSummary, windowSummary, categories, recurring,
                effectiveDays, naturalSpanDays,
                effectiveDatesDesc, duplicateDatesDesc, dailyPulse,
                breakoutRepos, languages, turnoverRate, null);
    }

    private static boolean isUnchangedDay(List<TrendRepoAppearanceRecord> rows) {
        return rows.stream().allMatch(row -> TrendSnapshotDiffer.STATUS_UNCHANGED.equals(row.boardStatus()));
    }

    private static LocalDate resolveDuplicateOfDate(List<TrendRepoAppearanceRecord> rows) {
        for (var row : rows) {
            if (row.duplicateOfDate() != null) return row.duplicateOfDate();
        }
        return null;
    }

    private static String validCategory(String raw) {
        if (raw == null || raw.isBlank()) return null;
        return TrendInsightCodec.CATEGORIES.contains(raw) ? raw : null;
    }

    private static List<TrendWindowStatsVO.LanguageStat> buildLanguageStats(
            Collection<MonthRepoAccumulator> allRepos, int totalUniqueRepos) {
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

    private static Double share(int numerator, int denominator) {
        if (denominator <= 0) return null;
        return BigDecimal.valueOf(numerator)
                .divide(BigDecimal.valueOf(denominator), 4, RoundingMode.HALF_UP)
                .doubleValue();
    }

    private static Double delta(int anchorCount, int anchorDenom, int prevCount, int prevDenom) {
        BigDecimal anchor = BigDecimal.valueOf(anchorCount).divide(BigDecimal.valueOf(anchorDenom), 8, RoundingMode.HALF_UP);
        BigDecimal prev = BigDecimal.valueOf(prevCount).divide(BigDecimal.valueOf(prevDenom), 8, RoundingMode.HALF_UP);
        return anchor.subtract(prev).setScale(4, RoundingMode.HALF_UP).doubleValue();
    }

    private static final class MonthRepoAccumulator {
        private final String repoKey;
        private final String repositoryId;
        private final String fullName;
        private final String repoUrl;
        private final int latestRank;
        private final String latestInsightStatus;
        private final String definition;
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
        private String classifiedStatus;
        private boolean classifiedFromStale;

        private MonthRepoAccumulator(TrendRepoAppearanceRecord latestRow, TrendRepoCatalogRecord catalog) {
            this.repoKey = latestRow.repoKey();
            String idFromKey = latestRow.repoKey() != null && latestRow.repoKey().startsWith("id:")
                    ? latestRow.repoKey().substring(3) : null;
            String catalogId = catalog != null && TrendWindowIdentity.validRepositoryId(catalog.repositoryId())
                    ? catalog.repositoryId() : null;
            this.repositoryId = catalogId != null ? catalogId
                    : (TrendWindowIdentity.validRepositoryId(idFromKey) ? idFromKey : null);
            this.fullName = latestRow.fullName();
            this.repoUrl = catalog != null && catalog.repoUrl() != null && catalog.repoUrl().startsWith("https://github.com/")
                    ? catalog.repoUrl()
                    : "https://github.com/" + latestRow.fullName();
            this.latestRank = latestRow.rankNum();
            this.bestRank = latestRow.rankNum();
            this.peakRank = latestRow.rankNum();
            this.latestInsightStatus = latestRow.insightStatus() != null ? latestRow.insightStatus() : "PENDING";
            this.definition = catalog != null && catalog.latestDefinition() != null && !catalog.latestDefinition().isBlank()
                    ? catalog.latestDefinition()
                    : null;
            if (latestRow.primaryLanguage() != null && !latestRow.primaryLanguage().isBlank()) {
                this.primaryLanguage = latestRow.primaryLanguage().strip();
            } else if (catalog != null && catalog.primaryLanguage() != null && !catalog.primaryLanguage().isBlank()) {
                this.primaryLanguage = catalog.primaryLanguage().strip();
            }
        }

        private void record(LocalDate day, LocalDate latestEffectiveDate, TrendRepoAppearanceRecord row) {
            Long validStars = (row.starsAdded() != null && row.starsAdded() >= 0) ? row.starsAdded() : null;
            if (appearedDates.isEmpty() || !appearedDates.getLast().equals(day)) {
                appearedDates.add(day);
                historyDesc.add(new TrendWindowStatsVO.AppearancePoint(day, row.rankNum(), validStars));
            }
            if (day.equals(latestEffectiveDate)) inAnchorDay = true;
            if (row.rankNum() < bestRank) bestRank = row.rankNum();
            if (primaryLanguage == null && row.primaryLanguage() != null && !row.primaryLanguage().isBlank()) {
                primaryLanguage = row.primaryLanguage().strip();
            }
            if (validStars != null) {
                starsHistory.add(validStars);
                if (latestStarsAdded == null) latestStarsAdded = validStars;
            }
            updatePeak(day, row.rankNum(), validStars);
            String validCat = validCategory(row.category());
            if (category == null && validCat != null) {
                category = validCat;
                classifiedStatus = row.insightStatus();
                classifiedFromStale = "STALE".equals(row.insightStatus());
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
                    TrendWindowAggregator.longestConsecutiveDays(appearedDates, duplicateDateSet),
                    TrendWindowAggregator.anchorStreakDays(appearedDates, latestEffectiveDate, duplicateDateSet),
                    latestRank, bestRank, latestStarsAdded, TrendWindowAggregator.median(starsHistory), appearedDates,
                    classifiedStatus != null ? classifiedStatus : latestInsightStatus, null,
                    latestAppearedDate(), historyAsc);
        }

        private TrendWindowStatsVO.BreakoutRepo toBreakout() {
            return new TrendWindowStatsVO.BreakoutRepo(repositoryId, identityVerified(), fullName, repoUrl,
                    inAnchorDay, primaryLanguage, category, definition, appearanceDays(),
                    bestRank, peakDate != null ? peakDate : latestAppearedDate(), peakStarsAdded, latestAppearedDate());
        }
    }
}
