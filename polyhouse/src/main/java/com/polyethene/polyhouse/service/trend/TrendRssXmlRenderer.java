package com.polyethene.polyhouse.service.trend;

import com.polyethene.polyhouse.model.vo.TrendProjectVO;
import com.polyethene.polyhouse.model.vo.TrendReportVO;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.NumberFormat;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * 星潮 RSS 2.0 XML 纯渲染器：无状态纯函数，自动跳过 UNCHANGED 冻榜日、最多输出最近 3 个独立有效日与 60 条条目。
 * 所有输出文本经严格 XML 1.0 非法控制字符剔除与实体转义，链接严格基于受控公网基准地址拼接。
 */
public final class TrendRssXmlRenderer {
    /** 固定最多输出最近 3 个独立有效更新日，避免冻榜刷屏且保持 Feed 体积轻量。 */
    public static final int MAX_EFFECTIVE_DAYS = 3;
    /** 单份 RSS Feed 最大条目硬上限。 */
    public static final int MAX_ITEMS = 60;

    private static final DateTimeFormatter RFC_1123 = DateTimeFormatter.RFC_1123_DATE_TIME.withZone(ZoneOffset.UTC);
    private static final Map<String, String> CATEGORY_LABELS = Map.of(
            "AI_AGENT", "AI 智能体",
            "AI_INFRA", "AI 基础设施",
            "DEVTOOLS", "开发工具",
            "FRONTEND", "前端开发",
            "BACKEND", "后端服务",
            "SYSTEMS", "系统底层",
            "DATA_DB", "数据与数据库",
            "SECURITY", "安全工具"
    );

    private TrendRssXmlRenderer() { }

    /**
     * 从候选历史日报中自动识别并跳过 UNCHANGED 冻榜日，按日期降序返回最近最多 3 份独立有效更新日报。
     * @param ascReports 已按日期升序排列的已发布日报快照列表
     * @return 按日期降序排列的独立有效更新日报列表（最多 3 份）
     */
    public static List<TrendReportVO> selectEffectiveReports(List<TrendReportVO> ascReports) {
        if (ascReports == null || ascReports.isEmpty()) {
            return List.of();
        }
        Map<String, Set<String>> idsByName = TrendWindowIdentity.indexRepositoryIds(ascReports);
        var analysis = TrendSnapshotDiffer.resolveSequence(ascReports, idsByName);
        List<TrendReportVO> effectiveDesc = new ArrayList<>(MAX_EFFECTIVE_DAYS);
        for (int i = ascReports.size() - 1; i >= 0 && effectiveDesc.size() < MAX_EFFECTIVE_DAYS; i--) {
            TrendReportVO report = ascReports.get(i);
            var cls = analysis.of(report.periodKey());
            if (cls != null && !cls.isUnchanged()) {
                effectiveDesc.add(cls.report());
            }
        }
        // 极端连续冻榜兜底：确保至少输出最新一份有效源日榜。
        if (effectiveDesc.isEmpty()) {
            effectiveDesc.add(ascReports.getLast());
        }
        return List.copyOf(effectiveDesc);
    }

    /**
     * 将已去重筛选的独立有效日报渲染为合法 RSS 2.0 XML 文本。
     * @param effectiveReportsDesc 按日期降序排列的独立有效日报列表（最多 3 份）
     * @param publicBaseUrl 已规范化的公网前端基准地址（无尾斜杠，绝不取自请求头 Host）
     * @param cat 可选赛道筛选代号（null 表示全站）
     * @param lang 可选主编程语言筛选（null 表示全部语言）
     * @param generatedAt 通道构建时间戳（UTC）
     * @return 标准 UTF-8 RSS 2.0 XML 字符串
     */
    public static String render(List<TrendReportVO> effectiveReportsDesc,
                                String publicBaseUrl,
                                String cat,
                                String lang,
                                Instant generatedAt) {
        List<TrendReportVO> reports = effectiveReportsDesc == null ? List.of() : effectiveReportsDesc;
        Map<String, Set<String>> idsByName = TrendWindowIdentity.indexRepositoryIds(reports);

        String channelTitle = buildChannelTitle(cat, lang);
        String channelDesc = buildChannelDescription(cat, lang);
        String channelLink = publicBaseUrl + "/#/trend";
        Instant lastBuild = reports.isEmpty()
                ? (generatedAt == null ? Instant.now() : generatedAt)
                : latestInstant(reports.getFirst(), generatedAt);

        StringBuilder xml = new StringBuilder(4096);
        xml.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        xml.append("<rss version=\"2.0\">\n");
        xml.append("  <channel>\n");
        xml.append("    <title>").append(escapeXml(channelTitle)).append("</title>\n");
        xml.append("    <link>").append(escapeXml(channelLink)).append("</link>\n");
        xml.append("    <description>").append(escapeXml(channelDesc)).append("</description>\n");
        xml.append("    <language>zh-CN</language>\n");
        xml.append("    <ttl>300</ttl>\n");
        xml.append("    <lastBuildDate>").append(escapeXml(RFC_1123.format(lastBuild))).append("</lastBuildDate>\n");

        int emitted = 0;
        for (TrendReportVO report : reports) {
            if (emitted >= MAX_ITEMS) break;
            Instant pubInstant = latestInstant(report, generatedAt);
            String pubDate = RFC_1123.format(pubInstant);
            for (TrendProjectVO item : report.items()) {
                if (emitted >= MAX_ITEMS) break;
                if (!matchesFilter(item, cat, lang)) continue;
                String resolvedId = TrendWindowIdentity.resolveStableId(item, idsByName);
                String repoKey = TrendWindowIdentity.repoKey(item, resolvedId);
                String guid = "startide:" + report.periodKey() + ":" + repoKey;
                String itemLink = buildItemLink(publicBaseUrl, report.periodKey().toString(), item.fullName());
                String itemTitle = buildItemTitle(item);
                String itemDescription = buildItemDescription(item, report.periodKey().toString());

                xml.append("    <item>\n");
                xml.append("      <title>").append(escapeXml(itemTitle)).append("</title>\n");
                xml.append("      <link>").append(escapeXml(itemLink)).append("</link>\n");
                xml.append("      <guid isPermaLink=\"false\">").append(escapeXml(guid)).append("</guid>\n");
                xml.append("      <pubDate>").append(escapeXml(pubDate)).append("</pubDate>\n");
                String itemCat = TrendWindowIdentity.validCategory(item);
                if (itemCat != null) {
                    xml.append("      <category>").append(escapeXml(categoryLabel(itemCat))).append("</category>\n");
                }
                if (item.primaryLanguage() != null && !item.primaryLanguage().isBlank()) {
                    xml.append("      <category>").append(escapeXml(item.primaryLanguage().strip())).append("</category>\n");
                }
                xml.append("      <description>").append(escapeXml(itemDescription)).append("</description>\n");
                xml.append("    </item>\n");
                emitted++;
            }
        }

        xml.append("  </channel>\n");
        xml.append("</rss>\n");
        return xml.toString();
    }

    /** 严格转义 XML 1.0 五大特殊字符并剥离非法控制字符，彻底防 XML 注入或解析器异常。 */
    public static String escapeXml(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder(raw.length() + 16);
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            switch (c) {
                case '&' -> out.append("&amp;");
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '"' -> out.append("&quot;");
                case '\'' -> out.append("&apos;");
                default -> {
                    if (isValidXml10Char(c)) {
                        out.append(c);
                    }
                }
            }
        }
        return out.toString();
    }

    private static boolean isValidXml10Char(char c) {
        return c == 0x9 || c == 0xA || c == 0xD || (c >= 0x20 && c <= 0xD7FF) || (c >= 0xE000 && c <= 0xFFFD);
    }

    private static boolean matchesFilter(TrendProjectVO item, String cat, String lang) {
        if (cat != null) {
            String itemCat = TrendWindowIdentity.validCategory(item);
            if (!cat.equals(itemCat)) return false;
        }
        if (lang != null) {
            String itemLang = item.primaryLanguage();
            if (itemLang == null || !lang.equalsIgnoreCase(itemLang.strip())) return false;
        }
        return true;
    }

    private static String buildChannelTitle(String cat, String lang) {
        List<String> tags = new ArrayList<>(2);
        if (cat != null) tags.add(categoryLabel(cat));
        if (lang != null) tags.add(lang);
        return tags.isEmpty()
                ? "星潮 StarTide · 开源日刊"
                : "星潮 StarTide · " + String.join(" / ", tags);
    }

    private static String buildChannelDescription(String cat, String lang) {
        String base = "聚妙屋星潮 GitHub 每日热门开源项目中文结构化精读，自动跳过未刷新冻榜日，仅推送最近 3 个独立有效更新日。";
        if (cat == null && lang == null) return base;
        List<String> filters = new ArrayList<>(2);
        if (cat != null) filters.add("赛道：" + categoryLabel(cat));
        if (lang != null) filters.add("语言：" + lang);
        return base + "当前订阅筛选：" + String.join("，", filters) + "。";
    }

    private static String buildItemLink(String baseUrl, String periodDate, String fullName) {
        String[] parts = fullName.split("/", 2);
        if (parts.length != 2) {
            return baseUrl + "/#/trend?date=" + periodDate;
        }
        return baseUrl + "/#/trend/" + periodDate + "/" + encodeSegment(parts[0]) + "/" + encodeSegment(parts[1]);
    }

    private static String encodeSegment(String segment) {
        return URLEncoder.encode(segment, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static String buildItemTitle(TrendProjectVO item) {
        String rank = String.format("#%02d", item.rankNum());
        StringBuilder sb = new StringBuilder(128);
        sb.append('[').append(rank).append("] ").append(item.fullName());
        if (item.starsAdded() != null && item.starsAdded() > 0) {
            sb.append(" (+").append(formatNumber(item.starsAdded())).append(" ★)");
        }
        String summary = pickShortSummary(item);
        if (summary != null && !summary.isBlank()) {
            sb.append(" — ").append(summary);
        }
        return sb.toString();
    }

    private static String buildItemDescription(TrendProjectVO item, String periodDate) {
        StringBuilder sb = new StringBuilder(320);
        String summary = pickShortSummary(item);
        if (summary != null && !summary.isBlank()) {
            sb.append(summary).append("\n");
        }
        if (item.insight() != null && item.insight().highlights() != null && !item.insight().highlights().isEmpty()) {
            sb.append("\n核心看点：\n");
            for (String h : item.insight().highlights()) {
                if (h != null && !h.isBlank()) {
                    sb.append("- ").append(h.strip()).append("\n");
                }
            }
        }
        List<String> meta = new ArrayList<>(5);
        meta.add("期号：" + periodDate);
        String cat = TrendWindowIdentity.validCategory(item);
        if (cat != null) meta.add("赛道：" + categoryLabel(cat));
        if (item.primaryLanguage() != null && !item.primaryLanguage().isBlank()) {
            meta.add("语言：" + item.primaryLanguage().strip());
        }
        if (item.totalStars() != null) {
            meta.add("总星标：" + formatNumber(item.totalStars()));
        }
        if (item.starsAdded() != null) {
            meta.add("当日新增：+" + formatNumber(item.starsAdded()));
        }
        if (TrendRisingStarRule.isRisingStar(item)) {
            meta.add("✦ 潜力新星");
        }
        sb.append("\n").append(String.join(" | ", meta));
        sb.append("\nGitHub 仓库：").append(item.repoUrl());
        return sb.toString().strip();
    }

    private static String pickShortSummary(TrendProjectVO item) {
        if (item.insight() != null) {
            if (item.insight().definition() != null && !item.insight().definition().isBlank()) {
                return item.insight().definition().strip();
            }
            if (item.insight().descriptionZh() != null && !item.insight().descriptionZh().isBlank()) {
                return item.insight().descriptionZh().strip();
            }
        }
        return item.description() != null && !item.description().isBlank() ? item.description().strip() : null;
    }

    private static Instant latestInstant(TrendReportVO report, Instant fallback) {
        if (report.publishedAt() != null) return report.publishedAt();
        if (report.capturedAt() != null) return report.capturedAt();
        return fallback == null ? Instant.now() : fallback;
    }

    private static String formatNumber(long value) {
        return NumberFormat.getIntegerInstance(Locale.US).format(value);
    }

    private static String categoryLabel(String code) {
        return CATEGORY_LABELS.getOrDefault(code, code);
    }
}
