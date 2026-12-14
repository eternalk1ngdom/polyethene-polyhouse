package com.polyethene.polyhouse.service.trend;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 星潮 0 元本地高置信度 NSFW/成人内容标旗检测器（无状态纯函数）：
 * 只负责把极高置信的露骨成人/NSFW 仓库举手标旗送入「待核查」队列，绝不自动隐藏，
 * 且严格避开安全攻防、渗透、爬虫等正常技术词汇，保持极低误报率。
 */
public final class TrendModerationDetector {
    /** 仓库全名合法格式：owner/repo（允许字母、数字、点、下划线与连字符）。 */
    public static final Pattern FULL_NAME_PATTERN = Pattern.compile("^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$");
    private static final Pattern NUMERIC_ID_PATTERN = Pattern.compile("^[1-9][0-9]{0,18}$");
    private static final Pattern TOKEN_SPLITTER = Pattern.compile("[^a-z0-9]+");

    /** 仓库名整词命中白名单（仅包含高置信成人/NSFW 词，零安全/爬虫误杀）。 */
    private static final Set<String> REPO_NAME_TOKENS = Set.of(
            "hentai", "nhentai", "ehentai", "porn", "pornhub", "xvideos", "xnxx",
            "nsfw", "jav", "erotic", "rule34", "r18", "onlyfans", "avbook", "missav",
            "hanime", "doujin", "ero"
    );

    /** 简介/定位英文整词高置信模式。 */
    private static final Pattern TEXT_ENGLISH_PATTERN = Pattern.compile(
            "(?<![a-z0-9])(hentai|nhentai|e-?hentai|pornhub|xvideos|xnxx|pornography|pornographic|porn|nsfw|rule34|onlyfans|missav|hanime|adult\\s+video|adult\\s+comics?|jav\\s+library)(?![a-z0-9])",
            Pattern.CASE_INSENSITIVE
    );

    /** 简介/定位中文高置信成人/色情词（均需明确语境，避免单字误伤）。 */
    private static final List<String> TEXT_CHINESE_KEYWORDS = List.of(
            "色情", "情色", "成人视频", "成人网站", "成人漫画", "成人内容",
            "里番", "肉番", "绅士漫画", "工口", "涩图", "番号", "无码", "黄网"
    );

    private static final int MAX_SIGNAL_SUMMARY_LENGTH = 250;

    private TrendModerationDetector() {
    }

    /**
     * 规范化治理主键：优先绑定 GitHub 稳定数字 ID（跨仓库改名不失效），缺 ID 时回退小写全名键。
     */
    public static String canonicalRepoKey(String repositoryId, String fullName) {
        if (repositoryId != null && NUMERIC_ID_PATTERN.matcher(repositoryId.trim()).matches()) {
            return "id:" + repositoryId.trim();
        }
        String normalized = normalizeFullName(fullName);
        if (normalized == null) {
            throw new IllegalArgumentException("无效的仓库全名");
        }
        return "name:" + normalized.toLowerCase(Locale.ROOT);
    }

    /** 校验并裁剪仓库全名（owner/repo）；不合法时返回 null。 */
    public static String normalizeFullName(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        // 允许屋主直接粘贴 GitHub 完整链接（https://github.com/owner/repo）并自动提取 owner/repo。
        if (trimmed.startsWith("https://github.com/")) {
            trimmed = trimmed.substring("https://github.com/".length());
        } else if (trimmed.startsWith("http://github.com/")) {
            trimmed = trimmed.substring("http://github.com/".length());
        } else if (trimmed.startsWith("github.com/")) {
            trimmed = trimmed.substring("github.com/".length());
        }
        int queryIdx = trimmed.indexOf('?');
        if (queryIdx >= 0) trimmed = trimmed.substring(0, queryIdx);
        int hashIdx = trimmed.indexOf('#');
        if (hashIdx >= 0) trimmed = trimmed.substring(0, hashIdx);
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        if (trimmed.endsWith(".git")) {
            trimmed = trimmed.substring(0, trimmed.length() - 4);
        }
        if (trimmed.length() > 200 || !FULL_NAME_PATTERN.matcher(trimmed).matches()) {
            return null;
        }
        return trimmed;
    }

    /** 校验稳定数字 ID 合法性；不合法返回 null。 */
    public static String normalizeRepositoryId(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        return NUMERIC_ID_PATTERN.matcher(trimmed).matches() ? trimmed : null;
    }

    /**
     * 执行 0 元确定性高置信规则检测，返回可读中文命中证据列表；空列表表示未命中。
     * @param fullName    仓库全名（owner/repo）
     * @param description 仓库原简介（可空）
     * @param oneLiner    站内中文一句话定位（可空）
     * @return 去重后的可读命中证据列表
     */
    public static List<String> detectSignals(String fullName, String description, String oneLiner) {
        LinkedHashSet<String> signals = new LinkedHashSet<>();

        // 1. 仓库名分级整词匹配（最高置信度）
        if (fullName != null && !fullName.isBlank()) {
            String lowerName = fullName.toLowerCase(Locale.ROOT);
            for (String token : TOKEN_SPLITTER.split(lowerName)) {
                if (!token.isEmpty() && REPO_NAME_TOKENS.contains(token)) {
                    signals.add("仓库名含 " + token);
                }
            }
        }

        // 2. 简介与中文定位匹配
        scanTextField("简介", description, signals);
        scanTextField("定位", oneLiner, signals);

        return new ArrayList<>(signals);
    }

    /** 将命中证据列表拼接为适合落库与前端展示的紧凑摘要（≤ 250 字符）。 */
    public static String formatSignals(List<String> signals) {
        if (signals == null || signals.isEmpty()) {
            return null;
        }
        String joined = String.join("、", signals);
        if (joined.length() <= MAX_SIGNAL_SUMMARY_LENGTH) {
            return joined;
        }
        return joined.substring(0, MAX_SIGNAL_SUMMARY_LENGTH - 1) + "…";
    }

    private static void scanTextField(String fieldLabel, String text, LinkedHashSet<String> signals) {
        if (text == null || text.isBlank()) {
            return;
        }
        Matcher englishMatcher = TEXT_ENGLISH_PATTERN.matcher(text);
        while (englishMatcher.find()) {
            String hit = englishMatcher.group(1).toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
            signals.add(fieldLabel + "含 " + hit);
        }
        for (String kw : TEXT_CHINESE_KEYWORDS) {
            if (text.contains(kw)) {
                signals.add(fieldLabel + "含 " + kw);
            }
        }
    }
}
