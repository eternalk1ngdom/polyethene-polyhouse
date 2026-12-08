package com.polyethene.polyhouse.service.trend;

import com.polyethene.polyhouse.model.entity.TrendRepoAppearanceRecord;
import com.polyethene.polyhouse.model.entity.TrendRepoCatalogRecord;
import com.polyethene.polyhouse.model.vo.TrendProjectVO;
import com.polyethene.polyhouse.model.vo.TrendReportVO;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.*;

/**
 * 星潮 005 派生双表纯内存构建器（无状态纯算法，不访问数据库、缓存或网络）。
 * 复用 TrendWindowIdentity 稳定仓库归并与 TrendSnapshotDiffer 严格同榜去重，确保全量回填与单期增量发布口径 100% 一致。
 */
public final class TrendRepoIndexBuilder {
    private static final int MAX_FULL_NAME = 160;
    private static final int MAX_REPO_URL = 255;
    private static final int MAX_LANGUAGE = 64;
    private static final int MAX_CATEGORY = 32;
    private static final int MAX_INSIGHT_STATUS = 16;
    private static final int MAX_DEFINITION = 300;
    private static final int MAX_DESCRIPTION = 500;
    private static final Set<String> AVAILABLE_INSIGHT_STATUSES = Set.of("ANALYZED", "REUSED", "STALE");

    private TrendRepoIndexBuilder() { }

    /**
     * 基于全部已发布日报快照一次性构建完整的派生双表视图（供历史回填与全量重建使用）。
     * 同日若传入多份快照，自动仅保留 capturedAt 最新的一份并按 periodKey 升序处理。
     * @param rawReports 已发布历史日报集合
     * @param updatedAt 同步时间戳（UTC）
     * @return 不可变的派生流水列表与去重项目目录列表
     */
    public static IndexSnapshot buildFull(List<TrendReportVO> rawReports, Instant updatedAt) {
        Objects.requireNonNull(rawReports, "rawReports");
        Instant safeNow = updatedAt == null ? Instant.now() : updatedAt;
        if (rawReports.isEmpty()) {
            return new IndexSnapshot(List.of(), List.of());
        }
        Map<LocalDate, TrendReportVO> latestByDate = new TreeMap<>();
        for (var report : rawReports) {
            if (report == null || report.periodKey() == null || report.items() == null) continue;
            var existing = latestByDate.get(report.periodKey());
            if (existing == null || (report.capturedAt() != null && existing.capturedAt() != null
                    && report.capturedAt().isAfter(existing.capturedAt()))) {
                latestByDate.put(report.periodKey(), report);
            }
        }
        List<TrendReportVO> ascReports = List.copyOf(latestByDate.values());
        Map<String, Set<String>> idsByName = TrendWindowIdentity.indexRepositoryIds(ascReports);
        var sequence = TrendSnapshotDiffer.resolveSequence(ascReports, idsByName);

        List<TrendRepoAppearanceRecord> allAppearances = new ArrayList<>();
        Map<String, List<AppearanceWithSource>> groupedByRepo = new LinkedHashMap<>();
        for (var day : sequence.orderedAsc()) {
            var report = day.report();
            List<TrendProjectVO> items = report.items();
            for (var item : items) {
                if (item == null || item.fullName() == null) continue;
                String resolvedId = TrendWindowIdentity.resolveStableId(item, idsByName);
                String repoKey = TrendWindowIdentity.repoKey(item, resolvedId);
                var record = toAppearance(repoKey, report.periodKey(), item, day.status(), day.duplicateOfDate());
                allAppearances.add(record);
                groupedByRepo.computeIfAbsent(repoKey, k -> new ArrayList<>())
                        .add(new AppearanceWithSource(record, item, resolvedId));
            }
        }

        LocalDateTime syncTime = utcMicros(safeNow);
        List<TrendRepoCatalogRecord> catalogs = new ArrayList<>(groupedByRepo.size());
        for (var entry : groupedByRepo.entrySet()) {
            catalogs.add(buildCatalogFromFullHistory(entry.getKey(), entry.getValue(), syncTime));
        }
        return new IndexSnapshot(allAppearances, catalogs);
    }

    /**
     * 为单期刚发布的日报构建逐期流水记录与对应的规范 repoKey 映射，供增量同步写入使用。
     * @param report 当期已发布日报
     * @param boardStatus 当期榜单状态（UPDATED / UNCHANGED）
     * @param duplicateOfDate 仅 UNCHANGED 时非空，指向本轮连续同榜首发有效日
     * @param idsByName 邻期及当期稳定仓库 ID 索引
     * @return 当期流水条目列表（按原排名顺序）
     */
    public static List<DayEntry> buildDayEntries(TrendReportVO report,
                                                 String boardStatus,
                                                 LocalDate duplicateOfDate,
                                                 Map<String, Set<String>> idsByName) {
        Objects.requireNonNull(report, "report");
        Map<String, Set<String>> safeIds = idsByName == null
                ? TrendWindowIdentity.indexRepositoryIds(List.of(report)) : idsByName;
        List<DayEntry> entries = new ArrayList<>(report.items().size());
        for (var item : report.items()) {
            if (item == null || item.fullName() == null) continue;
            String resolvedId = TrendWindowIdentity.resolveStableId(item, safeIds);
            String repoKey = TrendWindowIdentity.repoKey(item, resolvedId);
            var appearance = toAppearance(repoKey, report.periodKey(), item, boardStatus, duplicateOfDate);
            entries.add(new DayEntry(repoKey, resolvedId, item, appearance));
        }
        return entries;
    }

    /**
     * 基于单个仓库在流水表中的全量升序记录，结合既有目录行与本次新发布快照，重算最新目录汇总行。
     * 若流水列表为空返回 null，调用方应删除孤儿目录行。
     */
    public static TrendRepoCatalogRecord summarizeCatalog(String repoKey,
                                                          List<TrendRepoAppearanceRecord> ascAppearances,
                                                          TrendRepoCatalogRecord existingCatalog,
                                                          DayEntry newlyPublishedEntry,
                                                          Instant updatedAt) {
        Objects.requireNonNull(repoKey, "repoKey");
        if (ascAppearances == null || ascAppearances.isEmpty()) {
            return null;
        }
        List<TrendRepoAppearanceRecord> sorted = ascAppearances.stream()
                .sorted(Comparator.comparing(TrendRepoAppearanceRecord::periodDate))
                .toList();
        List<TrendRepoAppearanceRecord> effective = effectiveOrFallback(sorted);
        var first = effective.getFirst();
        var latest = effective.getLast();

        Stats stats = aggregateStats(effective);
        String fullName = truncate(latest.fullName(), MAX_FULL_NAME);
        String repoUrl = truncate("https://github.com/" + fullName, MAX_REPO_URL);
        String repositoryId = resolveRepositoryId(repoKey, newlyPublishedEntry != null ? newlyPublishedEntry.resolvedId() : null,
                existingCatalog != null ? existingCatalog.repositoryId() : null);

        boolean hasInsight = sorted.stream().anyMatch(a -> AVAILABLE_INSIGHT_STATUSES.contains(a.insightStatus()))
                || (existingCatalog != null && existingCatalog.hasInsight())
                || (newlyPublishedEntry != null && newlyPublishedEntry.item().insight() != null);

        String definition = existingCatalog != null ? existingCatalog.latestDefinition() : null;
        String description = existingCatalog != null ? existingCatalog.description() : null;
        if (newlyPublishedEntry != null) {
            boolean isLatestOrFillsEmpty = !newlyPublishedEntry.appearance().periodDate().isBefore(latest.periodDate());
            String freshDef = extractDefinition(newlyPublishedEntry.item());
            if (freshDef != null && (isLatestOrFillsEmpty || definition == null)) {
                definition = freshDef;
            }
            String freshDesc = normalizeText(newlyPublishedEntry.item().description(), MAX_DESCRIPTION);
            if (freshDesc != null && (isLatestOrFillsEmpty || description == null)) {
                description = freshDesc;
            }
        }

        return new TrendRepoCatalogRecord(
                repoKey,
                repositoryId,
                fullName,
                repoUrl,
                first.periodDate(),
                latest.periodDate(),
                effective.size(),
                stats.bestRank(),
                latest.rankNum(),
                stats.latestTotalStars(),
                stats.peakStarsAdded(),
                latest.starsAdded(),
                stats.primaryLanguage(),
                stats.latestCategory(),
                hasInsight,
                stats.isRisingStar(),
                definition,
                description,
                utcMicros(updatedAt == null ? Instant.now() : updatedAt)
        );
    }

    /** 构造用于单期增量同榜判定的邻期仓库 ID 索引（包含前一期与当期）。 */
    public static Map<String, Set<String>> indexIds(List<TrendReportVO> reports) {
        return TrendWindowIdentity.indexRepositoryIds(reports);
    }

    private static TrendRepoCatalogRecord buildCatalogFromFullHistory(String repoKey,
                                                                      List<AppearanceWithSource> history,
                                                                      LocalDateTime syncTime) {
        List<TrendRepoAppearanceRecord> all = history.stream().map(AppearanceWithSource::appearance).toList();
        List<TrendRepoAppearanceRecord> effective = effectiveOrFallback(all);
        var first = effective.getFirst();
        var latest = effective.getLast();
        Stats stats = aggregateStats(effective);

        String fullName = truncate(latest.fullName(), MAX_FULL_NAME);
        String repoUrl = truncate("https://github.com/" + fullName, MAX_REPO_URL);

        // 优先从有效更新日倒序提取最新稳定 ID、中文一句定位与原始简介；若全缺失再退化扫全量历史。
        Set<LocalDate> effectiveDates = new HashSet<>();
        for (var e : effective) effectiveDates.add(e.periodDate());

        String repositoryId = repoKey.startsWith("id:") ? repoKey.substring(3) : null;
        String latestDefinition = null;
        String description = null;
        boolean hasInsight = false;

        for (int i = history.size() - 1; i >= 0; i--) {
            var h = history.get(i);
            if (AVAILABLE_INSIGHT_STATUSES.contains(h.appearance().insightStatus()) || h.item().insight() != null) {
                hasInsight = true;
            }
            if (repositoryId == null && TrendWindowIdentity.validRepositoryId(h.resolvedId())) {
                repositoryId = h.resolvedId();
            }
            if (!effectiveDates.contains(h.appearance().periodDate())) continue;
            if (latestDefinition == null) {
                latestDefinition = extractDefinition(h.item());
            }
            if (description == null) {
                description = normalizeText(h.item().description(), MAX_DESCRIPTION);
            }
        }
        // 兜底：若有效日恰好缺文本而冻榜日补录了文本，补齐不留空白。
        if (latestDefinition == null || description == null) {
            for (int i = history.size() - 1; i >= 0; i--) {
                var item = history.get(i).item();
                if (latestDefinition == null) latestDefinition = extractDefinition(item);
                if (description == null) description = normalizeText(item.description(), MAX_DESCRIPTION);
            }
        }

        return new TrendRepoCatalogRecord(
                repoKey,
                repositoryId,
                fullName,
                repoUrl,
                first.periodDate(),
                latest.periodDate(),
                effective.size(),
                stats.bestRank(),
                latest.rankNum(),
                stats.latestTotalStars(),
                stats.peakStarsAdded(),
                latest.starsAdded(),
                stats.primaryLanguage(),
                stats.latestCategory(),
                hasInsight,
                stats.isRisingStar(),
                latestDefinition,
                description,
                syncTime
        );
    }

    private static TrendRepoAppearanceRecord toAppearance(String repoKey,
                                                          LocalDate periodDate,
                                                          TrendProjectVO item,
                                                          String boardStatus,
                                                          LocalDate duplicateOfDate) {
        String category = TrendWindowIdentity.validCategory(item);
        String language = normalizeText(item.primaryLanguage(), MAX_LANGUAGE);
        String insightStatus = normalizeText(item.insightStatus(), MAX_INSIGHT_STATUS);
        boolean rising = TrendRisingStarRule.isRisingStar(item);
        return new TrendRepoAppearanceRecord(
                repoKey,
                periodDate,
                truncate(item.fullName(), MAX_FULL_NAME),
                item.rankNum(),
                item.totalStars(),
                item.starsAdded(),
                language,
                category == null ? null : truncate(category, MAX_CATEGORY),
                insightStatus == null ? "UNKNOWN" : insightStatus,
                boardStatus,
                TrendSnapshotDiffer.STATUS_UNCHANGED.equals(boardStatus) ? duplicateOfDate : null,
                rising
        );
    }

    private static List<TrendRepoAppearanceRecord> effectiveOrFallback(List<TrendRepoAppearanceRecord> ascAppearances) {
        List<TrendRepoAppearanceRecord> effective = ascAppearances.stream()
                .filter(a -> TrendSnapshotDiffer.STATUS_UPDATED.equals(a.boardStatus()))
                .toList();
        return effective.isEmpty() ? ascAppearances : effective;
    }

    private static Stats aggregateStats(List<TrendRepoAppearanceRecord> effectiveAsc) {
        int bestRank = Integer.MAX_VALUE;
        Long peakStarsAdded = null;
        for (var a : effectiveAsc) {
            if (a.rankNum() < bestRank) bestRank = a.rankNum();
            if (a.starsAdded() != null && (peakStarsAdded == null || a.starsAdded() > peakStarsAdded)) {
                peakStarsAdded = a.starsAdded();
            }
        }
        Long latestTotalStars = null;
        String primaryLanguage = null;
        String latestCategory = null;
        Boolean latestRising = null;
        for (int i = effectiveAsc.size() - 1; i >= 0; i--) {
            var a = effectiveAsc.get(i);
            if (latestTotalStars == null && a.totalStars() != null) {
                latestTotalStars = a.totalStars();
            }
            if (primaryLanguage == null && a.primaryLanguage() != null && !a.primaryLanguage().isBlank()) {
                primaryLanguage = truncate(a.primaryLanguage(), MAX_LANGUAGE);
            }
            if (latestCategory == null && a.category() != null && !a.category().isBlank()) {
                latestCategory = truncate(a.category(), MAX_CATEGORY);
            }
            if (latestRising == null && a.totalStars() != null && a.starsAdded() != null) {
                latestRising = a.isRisingStar();
            }
        }
        return new Stats(bestRank, latestTotalStars, peakStarsAdded, primaryLanguage, latestCategory,
                Boolean.TRUE.equals(latestRising));
    }

    private static String resolveRepositoryId(String repoKey, String freshId, String existingId) {
        if (TrendWindowIdentity.validRepositoryId(freshId)) return freshId;
        if (repoKey.startsWith("id:")) return repoKey.substring(3);
        return TrendWindowIdentity.validRepositoryId(existingId) ? existingId : null;
    }

    private static String extractDefinition(TrendProjectVO item) {
        if (item == null || item.insight() == null) return null;
        return normalizeText(item.insight().definition(), MAX_DEFINITION);
    }

    private static String normalizeText(String value, int maxLen) {
        if (value == null) return null;
        String trimmed = value.trim();
        if (trimmed.isEmpty()) return null;
        return truncate(trimmed, maxLen);
    }

    private static String truncate(String value, int maxLen) {
        if (value == null || value.length() <= maxLen) return value;
        return value.substring(0, maxLen);
    }

    private static LocalDateTime utcMicros(Instant instant) {
        return LocalDateTime.ofInstant(instant.truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC);
    }

    private record AppearanceWithSource(TrendRepoAppearanceRecord appearance, TrendProjectVO item, String resolvedId) { }

    private record Stats(int bestRank, Long latestTotalStars, Long peakStarsAdded,
                         String primaryLanguage, String latestCategory, boolean isRisingStar) { }

    /** 单期增量构建条目：关联规范去重键、原项目快照与待落库的逐期流水行。 */
    public record DayEntry(String repoKey, String resolvedId, TrendProjectVO item,
                           TrendRepoAppearanceRecord appearance) { }

    /** 全量派生双表构建产物快照。 */
    public record IndexSnapshot(List<TrendRepoAppearanceRecord> appearances,
                                List<TrendRepoCatalogRecord> catalogs) {
        /** 冻结列表，防止外部修改构建结果。 */
        public IndexSnapshot {
            appearances = List.copyOf(appearances);
            catalogs = List.copyOf(catalogs);
        }
    }
}
