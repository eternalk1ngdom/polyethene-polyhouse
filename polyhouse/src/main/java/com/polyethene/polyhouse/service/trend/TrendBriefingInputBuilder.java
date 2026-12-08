package com.polyethene.polyhouse.service.trend;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.polyethene.polyhouse.common.constant.ErrorCode;
import com.polyethene.polyhouse.common.exception.BusinessException;
import com.polyethene.polyhouse.model.vo.TrendProjectVO;
import com.polyethene.polyhouse.model.vo.TrendReportVO;
import com.polyethene.polyhouse.model.vo.TrendWindowStatsVO;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.*;

/**
 * 7 日风口简报无状态输入组装器：复用 2A 有界弹性去重统计，筛选有界候选仓库池，校验有效样本硬门槛，
 * 并生成剥离纯锚点日历包装的内容指纹（sourceFingerprint / contentFingerprint），支持冻榜日样本未变时跨日零费用无缝沿用。
 */
public final class TrendBriefingInputBuilder {
    /** 触发简报生成的最低有效独立更新份数（3～4 份标为有限样本，5 份及以上标为充分样本）。 */
    public static final int MIN_COVERED_DAYS = 3;
    /** 触发简报生成的最低 radar-3/radar-4 具备风向观察（trendSignal）的独立仓库数。 */
    public static final int MIN_RADAR3_READY_COUNT = 5;
    /** 候选仓库池硬上限，避免提示词膨胀导致费用不可控。 */
    public static final int MAX_CANDIDATE_REPOS = 45;
    /** 用户材料在 JSON 字符串转义后的最大 UTF-8 字节预算，为系统提示词留足空间以确保总请求体严格 <= 24 KiB。 */
    public static final int MAX_ESCAPED_MATERIAL_BYTES = 16_000;
    /** 指纹口径版本；M4 纳入爆发黑马与无重叠周环比线索后升级为 briefing-input-2，自动识别旧简报为待刷新同时保持旧 briefing-1 可读。 */
    public static final String FINGERPRINT_VERSION = "briefing-input-2";

    private static final int MAX_DEFINITION_SNIPPET = 100;
    private static final int MAX_TREND_SIGNAL_SNIPPET = 220;
    private static final ObjectMapper CANONICAL_JSON = new ObjectMapper();

    private TrendBriefingInputBuilder() { }

    /**
     * 基于有界弹性窗内已发布日报快照组装简报输入、白名单与去锚点内容指纹；即使未达门槛也返回可诊断结果，便于发布台展示原因。
     * @param anchorDate 观察窗口锚点日期（北京时间）
     * @param reports 最长 10 个自然日内的已发布日报列表
     * @return 冻结的简报输入快照与门槛评估结果
     */
    public static BriefingInput build(LocalDate anchorDate, List<TrendReportVO> reports) {
        var selection = TrendWindowAggregator.selectWindow(anchorDate, reports);
        var stats = TrendWindowAggregator.aggregate(selection, reports);
        var effectiveReports = selection.effectiveReports();
        LocalDate latestEffectiveDate = effectiveReports.getFirst().periodKey();
        Map<String, Set<String>> idsByName = selection.idsByName();

        Map<String, CandidateAccumulator> repos = new LinkedHashMap<>();
        for (var report : effectiveReports) {
            LocalDate day = report.periodKey();
            for (var item : report.items()) {
                String resolvedId = TrendWindowIdentity.resolveStableId(item, idsByName);
                String key = TrendWindowIdentity.repoKey(item, resolvedId);
                var acc = repos.computeIfAbsent(key, k -> new CandidateAccumulator(resolvedId, item));
                acc.record(day, latestEffectiveDate, item);
            }
        }

        // 候选池仅收录具备合法分类与一句话导语的代码项目，按「有 trendSignal -> 多日上榜 -> 当期在榜 -> 涨星高 -> 排名靠前 -> 名称字典序」排序。
        List<CandidateRepo> sortedAll = repos.values().stream()
                .filter(CandidateAccumulator::isCandidate)
                .map(CandidateAccumulator::toCandidate)
                .sorted(Comparator.comparing(CandidateRepo::hasTrendSignal).reversed()
                        .thenComparing(Comparator.comparingInt(CandidateRepo::appearanceDays).reversed())
                        .thenComparing(Comparator.comparing(CandidateRepo::inAnchorDay).reversed())
                        .thenComparing(CandidateRepo::latestStarsAdded, Comparator.nullsLast(Comparator.reverseOrder()))
                        .thenComparingInt(CandidateRepo::latestRank)
                        .thenComparing(CandidateRepo::fullName, String.CASE_INSENSITIVE_ORDER))
                .toList();

        // 防御性按小写全名去重（极端仓库易主重名场景保留优先级更高的条目），确保实名引用白名单映射唯一无歧义。
        List<CandidateRepo> uniqueByName = new ArrayList<>();
        Set<String> seenLowerNames = new HashSet<>();
        for (var candidate : sortedAll) {
            if (seenLowerNames.add(TrendWindowIdentity.lowerName(candidate.fullName()))) {
                uniqueByName.add(candidate);
            }
        }

        // 先构造窗口固定摘要（含无重叠周环比），再按优先级逐条装入候选仓库，同时满足「最多 45 条」与「转义后用户材料 <= 16 KiB」双硬界。
        // 发给模型的 recurringRepos 与 breakoutRepos 必须与已入选候选白名单保持严格子集一致，避免模型引用未入白名单仓库被防幻觉校验误拒。
        Map<String, Object> baseMaterial = buildBaseMaterial(stats);
        List<CandidateRepo> selected = new ArrayList<>();
        Set<String> selectedLowerNames = new HashSet<>();
        List<Map<String, Object>> candidatePayload = new ArrayList<>();
        List<Map<String, Object>> finalRecurringPayload = List.of();
        List<Map<String, Object>> finalBreakoutPayload = List.of();
        String materialJson = writeCanonicalMaterial(baseMaterial, finalRecurringPayload, finalBreakoutPayload, candidatePayload);

        for (var candidate : uniqueByName) {
            if (selected.size() >= MAX_CANDIDATE_REPOS) break;
            var entry = candidateToMap(candidate);
            String lower = TrendWindowIdentity.lowerName(candidate.fullName());
            candidatePayload.add(entry);
            selectedLowerNames.add(lower);
            List<Map<String, Object>> recurringAttempt = filterRecurringSummary(stats, selectedLowerNames);
            List<Map<String, Object>> breakoutAttempt = filterBreakoutSummary(stats, selectedLowerNames);
            String attempt = writeCanonicalMaterial(baseMaterial, recurringAttempt, breakoutAttempt, candidatePayload);
            if (escapedJsonStringBytes(attempt) > MAX_ESCAPED_MATERIAL_BYTES) {
                candidatePayload.removeLast();
                selectedLowerNames.remove(lower);
                break;
            }
            selected.add(candidate);
            finalRecurringPayload = recurringAttempt;
            finalBreakoutPayload = breakoutAttempt;
            materialJson = attempt;
        }

        Map<String, String> allowedByLower = new LinkedHashMap<>();
        Map<String, CandidateRepo> candidateByLower = new LinkedHashMap<>();
        for (var candidate : selected) {
            String key = TrendWindowIdentity.lowerName(candidate.fullName());
            allowedByLower.put(key, candidate.fullName());
            candidateByLower.put(key, candidate);
        }

        int effectiveDays = stats.effectiveDays();
        int radar3ReadyCount = stats.windowSummary().radar3ReadyCount();
        String ineligibleReason = null;
        if (effectiveDays < MIN_COVERED_DAYS) {
            ineligibleReason = "INSUFFICIENT_COVERED_DAYS";
        } else if (radar3ReadyCount < MIN_RADAR3_READY_COUNT) {
            ineligibleReason = "INSUFFICIENT_RADAR3_READY";
        } else if (selected.size() < 2) {
            ineligibleReason = "INSUFFICIENT_CANDIDATES";
        }

        // 内容指纹剥离纯日历锚点包装（anchorDate / windowEnd / naturalSpanDays / duplicateDates），
        // 仅由实际纳入的有效更新日集合、周环比与去重聚合内容决定，从而支持冻榜且样本未变时跨日零费用无缝沿用。
        String canonicalContentJson = writeCanonicalMaterial(
                buildFingerprintBaseMaterial(stats), finalRecurringPayload, finalBreakoutPayload, candidatePayload);
        String contentFingerprint = sha256Hex(FINGERPRINT_VERSION + "\n" + canonicalContentJson);
        return new BriefingInput(stats, selected, allowedByLower, candidateByLower, materialJson,
                contentFingerprint, ineligibleReason == null, ineligibleReason, selection.anchorDuplicateOfDate());
    }

    private static Map<String, Object> buildBaseMaterial(TrendWindowStatsVO stats) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("anchorDate", stats.anchorDate().toString());
        root.put("windowStart", stats.windowStart().toString());
        root.put("windowEnd", stats.windowEnd().toString());
        root.put("coveredDays", stats.coveredDays());
        root.put("effectiveDays", stats.effectiveDays());
        root.put("naturalSpanDays", stats.naturalSpanDays());
        root.put("effectiveDates", stats.effectiveDates().stream().map(LocalDate::toString).toList());
        root.put("duplicateDates", stats.duplicateDates().stream().map(LocalDate::toString).toList());
        root.put("missingDates", stats.missingDates().stream().map(LocalDate::toString).toList());
        appendSampleSummary(root, stats);
        return root;
    }

    /** 构造去锚点日历包装的规范指纹基础结构：只依赖实际纳入的有效样本集合，不随冻榜跨日漂移。 */
    private static Map<String, Object> buildFingerprintBaseMaterial(TrendWindowStatsVO stats) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("windowStart", stats.windowStart().toString());
        root.put("effectiveDays", stats.effectiveDays());
        root.put("effectiveDates", stats.effectiveDates().stream().map(LocalDate::toString).toList());
        root.put("missingDates", stats.missingDates().stream().map(LocalDate::toString).toList());
        appendSampleSummary(root, stats);
        return root;
    }

    private static void appendSampleSummary(Map<String, Object> root, TrendWindowStatsVO stats) {
        root.put("sampleStatus", stats.sampleStatus());
        root.put("uniqueRepoCount", stats.windowSummary().uniqueRepoCount());
        root.put("classifiedRepoCount", stats.windowSummary().classifiedRepoCount());
        root.put("radar3ReadyCount", stats.windowSummary().radar3ReadyCount());
        if (stats.turnoverRate() != null) {
            root.put("turnoverRate", stats.turnoverRate());
        }

        List<Map<String, Object>> categorySummary = new ArrayList<>();
        for (var cat : stats.categories()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("category", cat.category());
            item.put("windowUniqueCount", cat.windowUniqueCount());
            item.put("windowShare", cat.windowShare());
            item.put("anchorDayCount", cat.anchorDayCount());
            item.put("shareDelta", cat.shareDelta());
            item.put("medianStarsAdded", cat.medianStarsAdded());
            categorySummary.add(item);
        }
        root.put("categorySummary", categorySummary);

        if (stats.previousComparison() != null) {
            var prev = stats.previousComparison();
            Map<String, Object> comp = new LinkedHashMap<>();
            comp.put("windowStart", prev.windowStart().toString());
            comp.put("windowEnd", prev.windowEnd().toString());
            comp.put("effectiveDays", prev.effectiveDays());
            comp.put("uniqueRepoCount", prev.uniqueRepoCount());
            comp.put("uniqueRepoDelta", prev.uniqueRepoDelta());
            comp.put("uniqueRepoDeltaRate", prev.uniqueRepoDeltaRate());
            comp.put("turnoverRateDelta", prev.turnoverRateDelta());
            List<Map<String, Object>> catComps = new ArrayList<>(prev.categoryComparisons().size());
            for (var c : prev.categoryComparisons()) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("category", c.category());
                row.put("previousUniqueCount", c.previousUniqueCount());
                row.put("shareDelta", c.shareDelta());
                catComps.add(row);
            }
            comp.put("categoryComparisons", catComps);
            root.put("previousComparison", comp);
        }
    }

    /** 仅向模型提供已入选候选池（白名单）的多日上榜仓库，防止模型引用未入白名单仓库触发 UNLISTED_EVIDENCE_REPO。 */
    private static List<Map<String, Object>> filterRecurringSummary(
            TrendWindowStatsVO stats, Set<String> selectedLowerNames) {
        List<Map<String, Object>> recurringSummary = new ArrayList<>();
        for (var rec : stats.recurringRepos()) {
            if (!selectedLowerNames.contains(TrendWindowIdentity.lowerName(rec.fullName()))) {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("fullName", rec.fullName());
            item.put("category", rec.category());
            item.put("appearanceDays", rec.appearanceDays());
            item.put("consecutiveDays", rec.consecutiveDays());
            item.put("anchorStreakDays", rec.anchorStreakDays());
            recurringSummary.add(item);
        }
        return recurringSummary;
    }

    /** 仅向模型提供已入选候选池（白名单）的爆发黑马 Top 5，保持严格实名引用边界与单次调用零增费。 */
    private static List<Map<String, Object>> filterBreakoutSummary(
            TrendWindowStatsVO stats, Set<String> selectedLowerNames) {
        List<Map<String, Object>> breakoutSummary = new ArrayList<>();
        for (var brk : stats.breakoutRepos()) {
            if (!selectedLowerNames.contains(TrendWindowIdentity.lowerName(brk.fullName()))) {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("fullName", brk.fullName());
            item.put("category", brk.category());
            item.put("bestRank", brk.bestRank());
            item.put("peakStarsAdded", brk.peakStarsAdded());
            item.put("appearanceDays", brk.appearanceDays());
            breakoutSummary.add(item);
        }
        return breakoutSummary;
    }

    private static Map<String, Object> candidateToMap(CandidateRepo candidate) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("fullName", candidate.fullName());
        item.put("category", candidate.category());
        item.put("appearanceDays", candidate.appearanceDays());
        item.put("latestStarsAdded", candidate.latestStarsAdded());
        item.put("definition", truncate(candidate.definition(), MAX_DEFINITION_SNIPPET));
        item.put("trendSignal", truncate(candidate.trendSignal(), MAX_TREND_SIGNAL_SNIPPET));
        return item;
    }

    private static String writeCanonicalMaterial(
            Map<String, Object> baseMaterial,
            List<Map<String, Object>> recurringSummary,
            List<Map<String, Object>> breakoutSummary,
            List<Map<String, Object>> candidates) {
        Map<String, Object> full = new LinkedHashMap<>(baseMaterial);
        full.put("recurringRepos", recurringSummary);
        if (!breakoutSummary.isEmpty()) {
            full.put("breakoutRepos", breakoutSummary);
        }
        full.put("candidates", candidates);
        try {
            return CANONICAL_JSON.writeValueAsString(full);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("无法序列化简报候选材料", failure);
        }
    }

    private static int escapedJsonStringBytes(String raw) {
        try {
            return CANONICAL_JSON.writeValueAsBytes(raw).length;
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("无法计算简报材料字节数", failure);
        }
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

    private static String truncate(String text, int maxChars) {
        if (text == null) return null;
        String clean = text.strip();
        if (clean.isEmpty()) return null;
        return clean.length() <= maxChars ? clean : clean.substring(0, maxChars);
    }

    private static final class CandidateAccumulator {
        private final String repositoryId;
        private final String fullName;
        private final String repoUrl;
        private final int latestRank;
        private final List<LocalDate> appearedDates = new ArrayList<>();
        private boolean inAnchorDay;
        private Long latestStarsAdded;
        private String category;
        private String definition;
        private String trendSignal;

        private CandidateAccumulator(String repositoryId, TrendProjectVO latestSnapshot) {
            this.repositoryId = repositoryId;
            this.fullName = latestSnapshot.fullName();
            this.repoUrl = latestSnapshot.repoUrl();
            this.latestRank = latestSnapshot.rankNum();
        }

        private void record(LocalDate day, LocalDate latestEffectiveDate, TrendProjectVO item) {
            if (appearedDates.isEmpty() || !appearedDates.getLast().equals(day)) {
                appearedDates.add(day);
            }
            if (day.equals(latestEffectiveDate)) inAnchorDay = true;
            if (item.starsAdded() != null && item.starsAdded() >= 0 && latestStarsAdded == null) {
                latestStarsAdded = item.starsAdded();
            }
            String validCat = TrendWindowIdentity.validCategory(item);
            if (category == null && validCat != null) {
                category = validCat;
                definition = item.insight().definition();
                if (TrendInsightCodec.TREND_SIGNAL_RULES.contains(item.insight().ruleVersion())
                        && item.insight().trendSignal() != null && !item.insight().trendSignal().isBlank()) {
                    trendSignal = item.insight().trendSignal().strip();
                }
            }
        }

        private boolean isCandidate() {
            return category != null && definition != null && !definition.isBlank();
        }

        private CandidateRepo toCandidate() {
            LocalDate latestDate = appearedDates.isEmpty() ? null : appearedDates.getFirst();
            return new CandidateRepo(repositoryId, fullName, repoUrl, inAnchorDay, category,
                    appearedDates.size(), latestRank, latestStarsAdded, definition.strip(), trendSignal, latestDate);
        }
    }

    /**
     * 筛选进入模型上下文的单个候选仓库摘要（不含 README 原文）。
     * @param repositoryId GitHub 稳定编号，未核实时为 null
     * @param fullName 窗口内最近一期记录的规范仓库全名（owner/repo）
     * @param repoUrl GitHub HTTPS 地址
     * @param inAnchorDay 是否收录于锚点当日榜单（兼容旧前端）
     * @param category 8 大类代号
     * @param appearanceDays 窗口内累计有效上榜份数
     * @param latestRank 最近一次上榜排名
     * @param latestStarsAdded 最近一期有效新增星标数，缺失为 null
     * @param definition 一句话导语
     * @param trendSignal radar-3/radar-4 技术风向观察，旧版本可为 null
     * @param latestAppearedDate 窗口内最近一次上榜的有效更新日期（北京时间），供站内中文精读直达
     */
    public record CandidateRepo(String repositoryId, String fullName, String repoUrl, boolean inAnchorDay,
                                String category, int appearanceDays, int latestRank, Long latestStarsAdded,
                                String definition, String trendSignal, LocalDate latestAppearedDate) {
        /** 保留既有 10 参构造兼容历史测试夹具。 */
        public CandidateRepo(String repositoryId, String fullName, String repoUrl, boolean inAnchorDay,
                             String category, int appearanceDays, int latestRank, Long latestStarsAdded,
                             String definition, String trendSignal) {
            this(repositoryId, fullName, repoUrl, inAnchorDay, category, appearanceDays, latestRank,
                    latestStarsAdded, definition, trendSignal, null);
        }

        /** 判断该候选仓库是否具备 radar-3 及以上的有效技术风向观察。 */
        public boolean hasTrendSignal() {
            return trendSignal != null && !trendSignal.isBlank();
        }
    }

    /**
     * 冻结的简报输入快照与门槛评估结果。
     * @param stats 复用 2A 计算得到的弹性窗确定性统计
     * @param candidates 按优先级截断后的有界候选仓库列表（最多 45 条）
     * @param allowedReposByLowerName 小写仓库名到规范 fullName 的只读白名单映射
     * @param candidatesByLowerName 小写仓库名到候选摘要的只读映射，供服务层补齐前端跳转元数据
     * @param materialJson 发送给模型的确定性 JSON 用户材料（严格受字节预算控制）
     * @param sourceFingerprint 64 位小写 SHA-256 去锚点内容指纹（跨同榜日样本未变时保持一致）
     * @param eligible 是否同时满足 effectiveDays >= 3 且 radar3ReadyCount >= 5（且候选池 >= 2）
     * @param ineligibleReason 未达门槛时的固定诊断码，达标时为 null
     * @param anchorDuplicateOfDate 仅当锚点日为冻榜日时非空，指向其所属首发有效更新日
     */
    public record BriefingInput(TrendWindowStatsVO stats, List<CandidateRepo> candidates,
                                Map<String, String> allowedReposByLowerName,
                                Map<String, CandidateRepo> candidatesByLowerName,
                                String materialJson, String sourceFingerprint,
                                boolean eligible, String ineligibleReason,
                                LocalDate anchorDuplicateOfDate) {
        /** 冻结集合，防止后续环节改写白名单或候选列表。 */
        public BriefingInput {
            candidates = List.copyOf(candidates);
            allowedReposByLowerName = Collections.unmodifiableMap(new LinkedHashMap<>(allowedReposByLowerName));
            candidatesByLowerName = Collections.unmodifiableMap(new LinkedHashMap<>(candidatesByLowerName));
        }

        /** 保留既有 8 参构造兼容历史测试夹具。 */
        public BriefingInput(TrendWindowStatsVO stats, List<CandidateRepo> candidates,
                             Map<String, String> allowedReposByLowerName,
                             Map<String, CandidateRepo> candidatesByLowerName,
                             String materialJson, String sourceFingerprint,
                             boolean eligible, String ineligibleReason) {
            this(stats, candidates, allowedReposByLowerName, candidatesByLowerName, materialJson,
                    sourceFingerprint, eligible, ineligibleReason, null);
        }

        /** 内容指纹语义别名，与 sourceFingerprint 同值。 */
        public String contentFingerprint() {
            return sourceFingerprint;
        }

        /** 在发起付费生成前强制校验硬样本门槛，不足时直接抛出业务冲突异常，绝不为凑数调用模型。 */
        public void requireEligible() {
            if (!eligible) {
                if ("INSUFFICIENT_COVERED_DAYS".equals(ineligibleReason)) {
                    throw new BusinessException(ErrorCode.CONFLICT,
                            "当前窗口仅含 " + stats.effectiveDays() + " 天有效更新，至少需要 " + MIN_COVERED_DAYS + " 天有效已发布日报才可生成风口简报");
                }
                if ("INSUFFICIENT_RADAR3_READY".equals(ineligibleReason)) {
                    throw new BusinessException(ErrorCode.CONFLICT,
                            "当前窗口仅包含 " + stats.windowSummary().radar3ReadyCount() + " 个含风向观察的解读仓库，至少需要 "
                                    + MIN_RADAR3_READY_COUNT + " 个才可生成风口简报");
                }
                throw new BusinessException(ErrorCode.CONFLICT, "当前窗口候选样本不足，暂不可生成风口简报");
            }
        }
    }
}
