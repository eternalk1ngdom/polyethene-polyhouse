package com.polyethene.polyhouse.service.trend;

import com.polyethene.polyhouse.model.vo.TrendProjectVO;
import com.polyethene.polyhouse.model.vo.TrendReportVO;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.*;

/**
 * 星潮日榜严格同榜判定与指纹计算器（无状态纯算法，不访问数据库、缓存或网络）。
 * 仅当两期日报的条目数、每个名次对应的稳定仓库身份以及双方均非空的 starsAdded 全部一致时，才判定为冻榜未更新（UNCHANGED）；
 * 只要成员、排名或可比涨星出现任一变动，即视为有效更新日（UPDATED）。
 */
public final class TrendSnapshotDiffer {
    /** 榜单相对前一有效更新日发生实质变动的公开状态码。 */
    public static final String STATUS_UPDATED = "UPDATED";
    /** 榜单与前一有效更新日严格一致（未刷新/冻榜）的公开状态码。 */
    public static final String STATUS_UNCHANGED = "UNCHANGED";

    private TrendSnapshotDiffer() { }

    /**
     * 计算单期日报自身的独立榜单指纹（64 位小写 SHA-256），供持久化轻量摘要与月历邻期秒比共用。
     * 仅纳入按 rankNum 升序排列的 rankNum、稳定仓库键与 starsAdded，刻意排除 reportId、采集/发布时间、总星数与解读字段。
     * @param report 单期已发布日报
     * @return 64 位小写十六进制 SHA-256 指纹
     */
    public static String boardFingerprint(TrendReportVO report) {
        Objects.requireNonNull(report, "report");
        List<TrendProjectVO> sorted = sortedByRank(report.items());
        StringBuilder canonical = new StringBuilder(sorted.size() * 48);
        for (var item : sorted) {
            String resolvedId = TrendWindowIdentity.validRepositoryId(item.repositoryId())
                    ? item.repositoryId() : null;
            String key = TrendWindowIdentity.repoKey(item, resolvedId);
            canonical.append(item.rankNum()).append('|').append(key).append('|')
                    .append(item.starsAdded() == null ? "-" : item.starsAdded()).append('\n');
        }
        return sha256Hex(canonical.toString());
    }

    /**
     * 在内存中严格比对两期日榜是否属于同一张未刷新的榜单快照。
     * 允许因单次抓取抖动导致的单侧 starsAdded 缺失；只要双方均非空则必须严格相等。
     * @param earlier 较早日期的日报快照
     * @param later 较晚日期的日报快照
     * @param idsByName 窗口内「小写仓库全名 -> 稳定仓库 ID 集合」索引，用于安全归并改名与缺 ID 条目
     * @return true 表示严格同榜（UNCHANGED），false 表示有效更新（UPDATED）
     */
    public static boolean isSameBoard(TrendReportVO earlier, TrendReportVO later,
                                      Map<String, Set<String>> idsByName) {
        if (earlier == null || later == null) return false;
        if (earlier.items().isEmpty() || earlier.items().size() != later.items().size()) return false;

        Map<String, Set<String>> safeIndex = idsByName == null ? Map.of() : idsByName;
        List<TrendProjectVO> left = sortedByRank(earlier.items());
        List<TrendProjectVO> right = sortedByRank(later.items());
        for (int i = 0; i < left.size(); i++) {
            TrendProjectVO a = left.get(i);
            TrendProjectVO b = right.get(i);
            if (a.rankNum() != b.rankNum()) return false;
            String keyA = resolveRepoKey(a, safeIndex);
            String keyB = resolveRepoKey(b, safeIndex);
            if (!keyA.equals(keyB)) return false;
            if (a.starsAdded() != null && b.starsAdded() != null && !a.starsAdded().equals(b.starsAdded())) {
                return false;
            }
        }
        return true;
    }

    /**
     * 按日期升序扫描一组已去重（每日最多 1 份）的已发布日报，逐日标注 UPDATED / UNCHANGED 与所属首发有效更新日。
     * 连续同榜同时校验“与首发日同榜”和“与紧邻前一日同榜”，防止单侧 starsAdded 缺失引发跨日传递漂移。
     * @param ascReports 按 periodKey 升序排列的已发布日报列表
     * @param idsByName 窗口内稳定仓库 ID 索引
     * @return 不可变的序列去重分析结果
     */
    public static SequenceAnalysis resolveSequence(List<TrendReportVO> ascReports,
                                                   Map<String, Set<String>> idsByName) {
        Objects.requireNonNull(ascReports, "ascReports");
        if (ascReports.isEmpty()) {
            return new SequenceAnalysis(Map.of(), List.of());
        }
        Map<String, Set<String>> safeIndex = idsByName == null
                ? TrendWindowIdentity.indexRepositoryIds(ascReports) : idsByName;
        Map<LocalDate, DayClassification> byDate = new LinkedHashMap<>();
        List<DayClassification> orderedAsc = new ArrayList<>(ascReports.size());

        TrendReportVO currentEffective = null;
        TrendReportVO previousInGroup = null;
        for (var report : ascReports) {
            if (report == null || report.periodKey() == null) continue;
            DayClassification classification;
            if (currentEffective != null
                    && isSameBoard(currentEffective, report, safeIndex)
                    && isSameBoard(previousInGroup, report, safeIndex)) {
                classification = new DayClassification(report, STATUS_UNCHANGED, currentEffective.periodKey());
                previousInGroup = report;
            } else {
                classification = new DayClassification(report, STATUS_UPDATED, null);
                currentEffective = report;
                previousInGroup = report;
            }
            byDate.put(report.periodKey(), classification);
            orderedAsc.add(classification);
        }
        return new SequenceAnalysis(byDate, orderedAsc);
    }

    private static List<TrendProjectVO> sortedByRank(List<TrendProjectVO> items) {
        if (items.size() <= 1) return items;
        boolean alreadySorted = true;
        for (int i = 1; i < items.size(); i++) {
            if (items.get(i).rankNum() < items.get(i - 1).rankNum()) {
                alreadySorted = false;
                break;
            }
        }
        if (alreadySorted) return items;
        List<TrendProjectVO> copy = new ArrayList<>(items);
        copy.sort(Comparator.comparingInt(TrendProjectVO::rankNum)
                .thenComparing(TrendProjectVO::fullName, String.CASE_INSENSITIVE_ORDER));
        return copy;
    }

    private static String resolveRepoKey(TrendProjectVO item, Map<String, Set<String>> idsByName) {
        String resolvedId = TrendWindowIdentity.resolveStableId(item, idsByName);
        return TrendWindowIdentity.repoKey(item, resolvedId);
    }

    private static String sha256Hex(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(64);
            for (byte b : digest) {
                hex.append(Character.forDigit((b >>> 4) & 0xf, 16));
                hex.append(Character.forDigit(b & 0xf, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("JVM 缺少 SHA-256 算法", failure);
        }
    }

    /**
     * 单期日报在序列中的去重归属结果。
     * @param report 该日对应的已发布日报快照
     * @param status UPDATED（有效更新日）或 UNCHANGED（与更早更新日严格同榜）
     * @param duplicateOfDate 仅 UNCHANGED 时非空，指向本轮连续同榜的首发有效更新日
     */
    public record DayClassification(TrendReportVO report, String status, LocalDate duplicateOfDate) {
        /** 判断当日是否属于未刷新同榜日。 */
        public boolean isUnchanged() {
            return STATUS_UNCHANGED.equals(status);
        }
    }

    /**
     * 有序日榜序列的不可变去重分析视图。
     * @param byDate 按日期索引的单日分类结果
     * @param orderedAsc 按日期升序排列的分类结果列表
     */
    public record SequenceAnalysis(Map<LocalDate, DayClassification> byDate, List<DayClassification> orderedAsc) {
        /** 冻结集合，防止外部误改分析结果。 */
        public SequenceAnalysis {
            byDate = Collections.unmodifiableMap(new LinkedHashMap<>(byDate));
            orderedAsc = List.copyOf(orderedAsc);
        }

        /** 按日期查询分类结果，无该日记录时返回 null。 */
        public DayClassification of(LocalDate date) {
            return byDate.get(date);
        }
    }
}
