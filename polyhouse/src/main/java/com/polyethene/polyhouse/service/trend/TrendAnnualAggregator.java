package com.polyethene.polyhouse.service.trend;

import com.polyethene.polyhouse.model.entity.TrendRepoAppearanceRecord;
import com.polyethene.polyhouse.model.entity.TrendRepoCatalogRecord;
import com.polyethene.polyhouse.model.vo.TrendAnnualVO;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * 星潮自有「年度风向（年榜）」无状态纯聚合器：
 * 严格仅基于 005 派生轻表（tool_trend_repo_appearance + tool_trend_repo_catalog）做确定性聚合，
 * 自动跳过 UNCHANGED 同榜冻榜日，免反序列化大 JSON，零 AI 费用。
 */
public final class TrendAnnualAggregator {
    /** 年度常青霸榜默认展示前 10 名。 */
    public static final int EVERGREEN_LIMIT = 10;
    /** 年度爆发黑马默认展示前 5 名（与常青榜互补去重）。 */
    public static final int BREAKOUT_LIMIT = 5;

    private TrendAnnualAggregator() { }

    /**
     * 聚合目标自然年内的 005 上榜流水，生成年度总览、赛道/语言结构与常青/黑马双榜。
     *
     * @param year           目标自然年
     * @param todayBeijing   当前北京时间日期，用于判定目标年份是否仍在进行中
     * @param availableYears 站内全部有有效更新日的年份列表（倒序）
     * @param appearances    目标自然年 [YYYY-01-01, YYYY-12-31] 内的全部流水行
     * @param catalogByKey   涉及项目的目录元数据映射（可按需补齐 repoUrl、repositoryId 与中文定位）
     * @return 冻结的年度风向只读视图
     */
    public static TrendAnnualVO aggregate(int year,
                                          LocalDate todayBeijing,
                                          List<Integer> availableYears,
                                          List<TrendRepoAppearanceRecord> appearances,
                                          Map<String, TrendRepoCatalogRecord> catalogByKey) {
        LocalDate yearStart = LocalDate.of(year, 1, 1);
        LocalDate yearEnd = LocalDate.of(year, 12, 31);
        boolean inProgress = todayBeijing != null && !todayBeijing.isAfter(yearEnd) && year >= todayBeijing.getYear();
        Map<String, TrendRepoCatalogRecord> safeCatalog = catalogByKey == null ? Map.of() : catalogByKey;

        // 1. 按自然日升序归组，仅保留目标年份区间内流水。
        TreeMap<LocalDate, List<TrendRepoAppearanceRecord>> byDateAsc = new TreeMap<>();
        if (appearances != null) {
            for (TrendRepoAppearanceRecord row : appearances) {
                if (row == null || row.periodDate() == null) continue;
                LocalDate day = row.periodDate();
                if (day.isBefore(yearStart) || day.isAfter(yearEnd)) continue;
                byDateAsc.computeIfAbsent(day, k -> new ArrayList<>()).add(row);
            }
        }

        // 2. 分离 UPDATED 有效更新日与 UNCHANGED 冻榜日，计算日均换血率。
        List<LocalDate> effectiveDatesAsc = new ArrayList<>();
        int skippedFreezeDays = 0;
        Set<String> prevKeys = null;
        double turnoverSum = 0.0;
        int turnoverPairs = 0;

        for (var entry : byDateAsc.entrySet()) {
            List<TrendRepoAppearanceRecord> dayRows = entry.getValue();
            if (dayRows.isEmpty()) continue;
            if (isUnchangedDay(dayRows)) {
                skippedFreezeDays++;
                continue;
            }
            effectiveDatesAsc.add(entry.getKey());
            Set<String> currentKeys = new HashSet<>(dayRows.size() * 2);
            for (TrendRepoAppearanceRecord row : dayRows) {
                currentKeys.add(row.repoKey());
            }
            if (prevKeys != null && !currentKeys.isEmpty()) {
                int newcomers = 0;
                for (String key : currentKeys) {
                    if (!prevKeys.contains(key)) {
                        newcomers++;
                    }
                }
                turnoverSum += (double) newcomers / currentKeys.size();
                turnoverPairs++;
            }
            prevKeys = currentKeys;
        }

        if (effectiveDatesAsc.isEmpty()) {
            return TrendAnnualVO.empty(year, inProgress, availableYears);
        }

        LocalDate firstEffective = effectiveDatesAsc.getFirst();
        LocalDate latestEffective = effectiveDatesAsc.getLast();
        Double avgTurnover = turnoverPairs > 0
                ? BigDecimal.valueOf(turnoverSum / turnoverPairs).setScale(4, RoundingMode.HALF_UP).doubleValue()
                : null;

        // 3. 倒序遍历有效更新日聚合去重项目池（首次见到即为年内最新快照）。
        Map<String, RepoAccumulator> repos = new LinkedHashMap<>();
        for (int i = effectiveDatesAsc.size() - 1; i >= 0; i--) {
            LocalDate day = effectiveDatesAsc.get(i);
            List<TrendRepoAppearanceRecord> dayRows = byDateAsc.get(day);
            dayRows.sort(Comparator.comparingInt(TrendRepoAppearanceRecord::rankNum));
            for (TrendRepoAppearanceRecord row : dayRows) {
                RepoAccumulator acc = repos.computeIfAbsent(row.repoKey(), k -> new RepoAccumulator(row));
                acc.record(day, row);
            }
        }

        // 4. 聚合年度 8 大赛道与语言结构、潜力新星命中数。
        int risingStarCount = 0;
        int classifiedCount = 0;
        Map<String, Integer> catCounts = new HashMap<>();
        Map<String, Integer> langCounts = new HashMap<>();

        for (RepoAccumulator acc : repos.values()) {
            if (acc.risingStar) {
                risingStarCount++;
            }
            if (acc.category != null) {
                classifiedCount++;
                catCounts.merge(acc.category, 1, Integer::sum);
            }
            langCounts.merge(acc.primaryLanguage, 1, Integer::sum);
        }

        final int totalUnique = repos.size();
        final int finalClassified = classifiedCount;
        List<TrendAnnualVO.CategoryStat> categories = catCounts.entrySet().stream()
                .sorted(Comparator.<Map.Entry<String, Integer>>comparingInt(Map.Entry::getValue).reversed()
                        .thenComparing(Map.Entry::getKey))
                .map(e -> new TrendAnnualVO.CategoryStat(
                        e.getKey(),
                        e.getValue(),
                        finalClassified > 0 ? roundShare(e.getValue(), finalClassified) : 0.0))
                .toList();

        List<TrendAnnualVO.LanguageStat> languages = langCounts.entrySet().stream()
                .sorted(Comparator.<Map.Entry<String, Integer>>comparingInt(Map.Entry::getValue).reversed()
                        .thenComparing(e -> e.getKey() == null ? "\uFFFF" : e.getKey()))
                .map(e -> new TrendAnnualVO.LanguageStat(
                        e.getKey(),
                        e.getValue(),
                        totalUnique > 0 ? roundShare(e.getValue(), totalUnique) : 0.0))
                .toList();

        // 5. 生成「年度常青霸榜 Top 10」：有效上榜天数降序 -> 最高排名升序 -> 峰值涨星降序 -> 最近日期降序。
        List<RepoAccumulator> evergreenSorted = new ArrayList<>(repos.values());
        evergreenSorted.sort(Comparator
                .comparingInt((RepoAccumulator a) -> a.effectiveDays).reversed()
                .thenComparingInt(a -> a.bestRank)
                .thenComparing(Comparator.comparingLong((RepoAccumulator a) -> a.peakStarsAdded == null ? -1L : a.peakStarsAdded).reversed())
                .thenComparing(Comparator.comparing((RepoAccumulator a) -> a.latestPeriodDate).reversed())
                .thenComparing(a -> a.fullName));
        List<RepoAccumulator> evergreenTop = evergreenSorted.subList(0, Math.min(EVERGREEN_LIMIT, evergreenSorted.size()));
        Set<String> evergreenKeys = new HashSet<>(evergreenTop.size() * 2);
        List<TrendAnnualVO.AnnualRepoItem> evergreenItems = new ArrayList<>(evergreenTop.size());
        for (int i = 0; i < evergreenTop.size(); i++) {
            RepoAccumulator acc = evergreenTop.get(i);
            evergreenKeys.add(acc.repoKey);
            evergreenItems.add(acc.toItem(i + 1, safeCatalog.get(acc.repoKey)));
        }

        // 6. 生成「年度爆发黑马 Top 5」：严格与常青榜互补去重，按单日峰值涨星降序 -> 潜力新星优先 -> 最高排名升序。
        List<RepoAccumulator> breakoutCandidates = repos.values().stream()
                .filter(acc -> !evergreenKeys.contains(acc.repoKey))
                .sorted(Comparator
                        .comparingLong((RepoAccumulator a) -> a.peakStarsAdded == null ? -1L : a.peakStarsAdded).reversed()
                        .thenComparing((RepoAccumulator a) -> a.risingStar ? 0 : 1)
                        .thenComparingInt(a -> a.bestRank)
                        .thenComparing(Comparator.comparing((RepoAccumulator a) -> a.latestPeriodDate).reversed())
                        .thenComparing(a -> a.fullName))
                .limit(BREAKOUT_LIMIT)
                .toList();
        List<TrendAnnualVO.AnnualRepoItem> breakoutItems = new ArrayList<>(breakoutCandidates.size());
        for (int i = 0; i < breakoutCandidates.size(); i++) {
            RepoAccumulator acc = breakoutCandidates.get(i);
            breakoutItems.add(acc.toItem(i + 1, safeCatalog.get(acc.repoKey)));
        }

        return new TrendAnnualVO(
                TrendAnnualVO.STATUS_READY,
                year,
                inProgress,
                availableYears,
                effectiveDatesAsc.size(),
                skippedFreezeDays,
                firstEffective,
                latestEffective,
                totalUnique,
                risingStarCount,
                avgTurnover,
                categories,
                languages,
                evergreenItems,
                breakoutItems);
    }

    /** 提取常青榜与黑马榜入选的 repoKey 集合，便于服务层仅对入选 Top 15 批量补查目录元数据。 */
    public static List<String> topRepoKeys(TrendAnnualVO preliminary) {
        if (preliminary == null) return List.of();
        List<String> keys = new ArrayList<>();
        for (var item : preliminary.evergreenRepos()) {
            keys.add(item.repositoryId() != null ? "id:" + item.repositoryId() : "name:" + item.fullName().toLowerCase());
        }
        return keys;
    }

    private static boolean isUnchangedDay(List<TrendRepoAppearanceRecord> rows) {
        return rows.stream().allMatch(row -> TrendSnapshotDiffer.STATUS_UNCHANGED.equals(row.boardStatus()));
    }

    private static double roundShare(int part, int total) {
        return BigDecimal.valueOf((double) part / total).setScale(4, RoundingMode.HALF_UP).doubleValue();
    }

    private static String validCategory(String raw) {
        if (raw == null || raw.isBlank()) return null;
        return TrendInsightCodec.CATEGORIES.contains(raw) ? raw : null;
    }

    private static final class RepoAccumulator {
        final String repoKey;
        final String fullName;
        String primaryLanguage;
        String category;
        int effectiveDays;
        int bestRank;
        Long peakStarsAdded;
        Long latestTotalStars;
        boolean risingStar;
        LocalDate latestPeriodDate;

        RepoAccumulator(TrendRepoAppearanceRecord latest) {
            this.repoKey = latest.repoKey();
            this.fullName = latest.fullName();
            this.primaryLanguage = latest.primaryLanguage();
            this.category = validCategory(latest.category());
            this.bestRank = latest.rankNum();
            this.latestTotalStars = latest.totalStars();
            this.latestPeriodDate = latest.periodDate();
        }

        void record(LocalDate day, TrendRepoAppearanceRecord row) {
            effectiveDays++;
            if (row.rankNum() < bestRank) {
                bestRank = row.rankNum();
            }
            if (row.starsAdded() != null && (peakStarsAdded == null || row.starsAdded() > peakStarsAdded)) {
                peakStarsAdded = row.starsAdded();
            }
            if (latestTotalStars == null && row.totalStars() != null) {
                latestTotalStars = row.totalStars();
            }
            if (primaryLanguage == null && row.primaryLanguage() != null) {
                primaryLanguage = row.primaryLanguage();
            }
            if (category == null) {
                category = validCategory(row.category());
            }
            if (row.isRisingStar()) {
                risingStar = true;
            }
            if (latestPeriodDate == null || day.isAfter(latestPeriodDate)) {
                latestPeriodDate = day;
            }
        }

        TrendAnnualVO.AnnualRepoItem toItem(int rank, TrendRepoCatalogRecord catalog) {
            String repoId = catalog != null ? catalog.repositoryId()
                    : (repoKey.startsWith("id:") ? repoKey.substring(3) : null);
            String url = catalog != null && catalog.repoUrl() != null
                    ? catalog.repoUrl()
                    : "https://github.com/" + fullName;
            String def = null;
            if (catalog != null) {
                def = catalog.latestDefinition() != null && !catalog.latestDefinition().isBlank()
                        ? catalog.latestDefinition()
                        : catalog.description();
            }
            return new TrendAnnualVO.AnnualRepoItem(
                    rank,
                    repoId,
                    fullName,
                    url,
                    primaryLanguage,
                    category,
                    effectiveDays,
                    bestRank,
                    peakStarsAdded,
                    latestTotalStars,
                    risingStar,
                    latestPeriodDate,
                    def);
        }
    }
}
