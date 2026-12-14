package com.polyethene.polyhouse.service.trend;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.polyethene.polyhouse.common.constant.ErrorCode;
import com.polyethene.polyhouse.common.exception.BusinessException;
import com.polyethene.polyhouse.model.vo.TrendProjectVO;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.*;
import java.util.regex.Pattern;

/** 只解析官方日/周/月榜固定结构，不运行脚本；宁可拒绝异常页面，也不发布空榜或重新编号的残缺榜。 */
@Component
public class GithubTrendingParser {
    /** GitHub owner/repo 的受限路径字符，禁止借仓库链接注入绝对 URL 或转义片段。 */
    public static final Pattern REPOSITORY = Pattern.compile("[A-Za-z0-9-]{1,39}/(?!\\.{1,2}$)[A-Za-z0-9_.-]{1,100}");
    /** 固定日榜来源，公开查询和采集都不接受客户端 URL。 */
    public static final String SOURCE = "https://github.com/trending?since=daily";
    /** 固定官方周榜来源（严格白名单）。 */
    public static final String WEEKLY_SOURCE = "https://github.com/trending?since=weekly";
    /** 固定官方月榜来源（严格白名单）。 */
    public static final String MONTHLY_SOURCE = "https://github.com/trending?since=monthly";

    /** GitHub 官方 Trending 支持的三种固定周期白名单。 */
    public enum PeriodSince {
        /** 官方日榜（stars today）。 */
        DAILY(SOURCE, "[0-9,.kKmM]+ stars? today", "日榜"),
        /** 官方周榜（stars this week）。 */
        WEEKLY(WEEKLY_SOURCE, "[0-9,.kKmM]+ stars? this week", "周榜"),
        /** 官方月榜（stars this month）。 */
        MONTHLY(MONTHLY_SOURCE, "[0-9,.kKmM]+ stars? this month", "月榜");

        private final String sourceUrl;
        private final String growthPattern;
        private final String label;

        PeriodSince(String sourceUrl, String growthPattern, String label) {
            this.sourceUrl = sourceUrl;
            this.growthPattern = growthPattern;
            this.label = label;
        }

        /** 返回对应的固定白名单上游来源 URL。 */
        public String sourceUrl() { return sourceUrl; }

        /** 返回对应周期涨星文案的正则模式。 */
        public String growthPattern() { return growthPattern; }

        /** 返回面向读者的周期中文标签。 */
        public String label() { return label; }
    }
    private static final ObjectReader STAR_EVENT = new ObjectMapper()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).reader();

    /** 只取来源前二十五项，关键行结构错误或全部指标消失则判整体解析失效（默认解析日榜）。 */
    public List<TrendProjectVO> parse(String html) {
        return parse(html, PeriodSince.DAILY);
    }

    /** 按指定官方周期白名单解析前二十五项；涨星文案严格匹配该周期（today / this week / this month）。 */
    public List<TrendProjectVO> parse(String html, PeriodSince since) {
        PeriodSince mode = since == null ? PeriodSince.DAILY : since;
        if (html == null || html.length() > 1024 * 1024) throw invalidPage(mode);
        var document = Jsoup.parse(html);
        var rows = document.select("article.Box-row");
        var title = document.selectFirst("h1");
        if (rows.isEmpty() || rows.size() > 100 || title == null || !title.text().equals("Trending")) throw invalidPage(mode);
        List<TrendProjectVO> items = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        Map<String, Integer> identityCounts = new HashMap<>();
        for (Element row : rows.stream().limit(25).toList()) {
            var heading = row.selectFirst("h2 a[href]");
            String name = heading == null ? "" : heading.attr("href").replaceFirst("^/", "");
            if (!REPOSITORY.matcher(name).matches() || !seen.add(name.toLowerCase(Locale.ROOT))) throw invalidPage(mode);
            String repositoryId = starRepositoryId(row, name);
            if (repositoryId != null) identityCounts.merge(repositoryId, 1, Integer::sum);
            var growth = row.selectFirst("span.float-sm-right");
            String added = growth == null ? "" : growth.text().strip();
            Long starsAdded = added.matches(mode.growthPattern())
                    ? number(added.substring(0, added.indexOf(' '))) : null;
            // 依据仓库全名精确匹配指标链接，不把赞助或开发者链接当作 Star。
            items.add(new TrendProjectVO(items.size() + 1, repositoryId, name, "https://github.com/" + name,
                    text(row.selectFirst("p"), 2000), text(row.selectFirst("[itemprop=programmingLanguage]"), 100),
                    number(text(row.selectFirst("a[href='/" + name + "/stargazers']"), 32)),
                    starsAdded, number(text(row.selectFirst("a[href='/" + name + "/forks']"), 32)),
                    null, null, "UNKNOWN", "INSUFFICIENT_EVIDENCE", "UNAVAILABLE", "UNAVAILABLE", "NOT_ANALYZED"));
        }
        if (items.stream().allMatch(item -> item.totalStars() == null && item.forksCount() == null)) throw invalidPage(mode);
        // 同一编号指向多个项目时，丢弃冲突的身份线索，保留榜单及其他项目。
        return items.stream().map(item -> identityCounts.getOrDefault(item.repositoryId(), 0) > 1
                ? item.withRepositoryId(null) : item).toList();
    }

    private static String starRepositoryId(Element row, String name) {
        // 只认 GitHub 同一榜单行绑定到该项目的 Star 登录入口。标记缺失或变化时可继续读取基础榜单。
        String loginHref = "/login?return_to=%2F" + name.replace("/", "%2F");
        var links = row.select("a[data-hydro-click]").stream()
                .filter(link -> loginHref.equals(link.attr("href"))).toList();
        if (links.size() != 1) return null;
        String raw = links.getFirst().attr("data-hydro-click");
        if (raw.isBlank() || raw.length() > 2048) return null;
        try {
            JsonNode event = STAR_EVENT.readTree(raw);
            if (event == null || !"authentication.click".equals(event.path("event_type").asText())) return null;
            var payload = event.path("payload");
            var id = payload.path("repository_id");
            if (!"star button".equals(payload.path("location_in_page").asText())
                    || !"LOG_IN".equals(payload.path("auth_type").asText())
                    || !id.isIntegralNumber() || !id.canConvertToLong() || id.asLong() <= 0) return null;
            return id.asText();
        } catch (IOException failure) {
            return null; // 可选标记解析失败不影响排行，也不记录上游原文。
        }
    }

    /** 展示文本只截断不解释为 HTML；来源缺失与空值一致为 null。 */
    public static String text(Element element, int limit) {
        return element == null || element.text().isBlank() ? null
                : element.text().substring(0, Math.min(limit, element.text().length()));
    }

    private static Long number(String raw) {
        if (raw == null) return null;
        String value = raw.strip().toLowerCase(Locale.ROOT);
        // 接受标准千位分隔与 k/m 紧凑显示，畸形分组不通过删除逗号伪装成合法数。
        if (!value.matches("(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:\\.[0-9]+)?[km]?")) return null;
        BigDecimal multiplier = value.endsWith("k") ? BigDecimal.valueOf(1000)
                : value.endsWith("m") ? BigDecimal.valueOf(1000000) : BigDecimal.ONE;
        String numeric = value.replace(",", "").replaceFirst("[km]$", "");
        try {
            long result = new BigDecimal(numeric).multiply(multiplier).longValueExact();
            return result <= 9_007_199_254_740_991L ? result : null;
        } catch (ArithmeticException failure) {
            return null; // 非整数和超范围指标是未知，不伪造为零。
        }
    }

    private static BusinessException invalidPage(PeriodSince since) {
        return new BusinessException(ErrorCode.SERVICE_UNAVAILABLE, "GitHub " + since.label() + "结构暂时无法识别");
    }
}
