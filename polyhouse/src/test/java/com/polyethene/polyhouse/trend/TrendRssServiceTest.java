package com.polyethene.polyhouse.trend;

import com.polyethene.polyhouse.config.TrendProperties;
import com.polyethene.polyhouse.config.TrendRssProperties;
import com.polyethene.polyhouse.mapper.TrendMapper;
import com.polyethene.polyhouse.model.dto.TrendRssQueryDTO;
import com.polyethene.polyhouse.model.entity.TrendReportRecord;
import com.polyethene.polyhouse.model.vo.TrendInsightVO;
import com.polyethene.polyhouse.model.vo.TrendProjectVO;
import com.polyethene.polyhouse.model.vo.TrendReportVO;
import com.polyethene.polyhouse.service.TrendReportService;
import com.polyethene.polyhouse.service.TrendRssService;
import com.polyethene.polyhouse.service.trend.TrendRssXmlRenderer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.StringReader;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@DisplayName("星潮跳冻榜 RSS 2.0 订阅源渲染、安全转义与缓存失效")
class TrendRssServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-08T03:00:00Z");
    private static final Clock FIXED_CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    @Test
    @DisplayName("自动跳过冻榜日仅输出最近 3 个独立有效日，且严格转义 XML 特殊字符与非法控制字符")
    void skipsFreezeDaysEscapesXmlAndProducesValidRssDocument() throws Exception {
        LocalDate d1 = LocalDate.of(2026, 12, 4);
        LocalDate d2 = LocalDate.of(2026, 12, 5);
        LocalDate d3 = LocalDate.of(2026, 12, 6); // 有效更新日 2
        LocalDate d4 = LocalDate.of(2026, 12, 7); // 与 d3 严格同榜（冻榜日，必须跳过！）
        LocalDate d5 = LocalDate.of(2026, 12, 8); // 有效更新日 3

        TrendReportVO r1 = makeReport(d1, List.of(makeProject(1, "101", "acme/day-one", "Python", "AI_AGENT", 150L, "首日工具")));
        TrendReportVO r2 = makeReport(d2, List.of(makeProject(1, "102", "acme/day-two", "Go", "BACKEND", 220L, "次日框架")));
        TrendReportVO r3 = makeReport(d3, List.of(makeProject(1, "103", "acme/day-three", "Rust", "DEVTOOLS", 380L, "含 <script>&\"' 与非法控制符\u0007的精读")));
        // d4 与 d3 仓库身份与顺序完全一致（仅涨星变化） -> 判定 UNCHANGED 冻榜日
        TrendReportVO r4Freeze = makeReport(d4, List.of(makeProject(1, "103", "acme/day-three", "Rust", "DEVTOOLS", 395L, "含 <script>&\"' 与非法控制符\u0007的精读")));
        TrendReportVO r5 = makeReport(d5, List.of(makeProject(1, "105", "acme/day-five", "TypeScript", "FRONTEND", 620L, "最新前端组件")));

        List<TrendReportVO> selected = TrendRssXmlRenderer.selectEffectiveReports(List.of(r1, r2, r3, r4Freeze, r5));
        assertThat(selected).extracting(TrendReportVO::periodKey).containsExactly(d5, d3, d2);

        String xml = TrendRssXmlRenderer.render(
                selected,
                "https://polyhouse.example/app",
                null,
                null,
                NOW);

        // 1. 必须能被标准 XML DOM 解析器严格无错解析（非法控制符与未转义实体都会立刻抛异常）。
        Document doc = parseXmlStrict(xml);
        NodeList items = doc.getElementsByTagName("item");
        assertThat(items.getLength()).isEqualTo(3);

        // 2. 冻榜日 2026-12-07 与超出 3 有效日的 2026-12-04 绝不出现。
        assertThat(xml).doesNotContain("2026-12-07");
        assertThat(xml).doesNotContain("2026-12-04");
        assertThat(xml).contains("https://polyhouse.example/app/#/trend/2026-12-08/acme/day-five");
        assertThat(xml).contains("startide:2026-12-06:id:103");
        // 3. XML 实体已严格转义且控制字符已剥离。
        assertThat(xml).contains("&lt;script&gt;&amp;&quot;&apos;");
        assertThat(xml).doesNotContain("\u0007");
    }

    @Test
    @DisplayName("单份 Feed 严格执行 60 条硬上限，且支持赛道与编程语言组合筛选")
    void enforcesMaxSixtyItemsAndAppliesCategoryLanguageFilters() throws Exception {
        List<TrendProjectVO> twentyFive = new ArrayList<>();
        for (int i = 1; i <= 25; i++) {
            twentyFive.add(makeProject(i, String.valueOf(1000 + i), "acme/repo-" + i,
                    i % 2 == 0 ? "Rust" : "Python",
                    i % 3 == 0 ? "DEVTOOLS" : "AI_AGENT",
                    100L + i, "工具 #" + i));
        }
        TrendReportVO r1 = makeReport(LocalDate.of(2026, 12, 8), twentyFive);
        TrendReportVO r2 = makeReport(LocalDate.of(2026, 12, 7), twentyFive);
        TrendReportVO r3 = makeReport(LocalDate.of(2026, 12, 6), twentyFive);

        // 3 * 25 = 75 条，必须截断在 60 条硬上限。
        String fullXml = TrendRssXmlRenderer.render(List.of(r1, r2, r3), TrendRssProperties.DEFAULT_PUBLIC_BASE_URL, null, null, NOW);
        assertThat(parseXmlStrict(fullXml).getElementsByTagName("item").getLength()).isEqualTo(60);

        // 筛选 cat=DEVTOOLS 且 lang=rust（大小写不敏感）：每期 25 项中能同时被 2 和 3 整除的有 6, 12, 18, 24 共 4 项，3 期合计 12 项。
        String filteredXml = TrendRssXmlRenderer.render(List.of(r1, r2, r3), TrendRssProperties.DEFAULT_PUBLIC_BASE_URL, "DEVTOOLS", "rust", NOW);
        assertThat(parseXmlStrict(filteredXml).getElementsByTagName("item").getLength()).isEqualTo(12);
        assertThat(filteredXml).contains("开发工具 / rust");
    }

    @Test
    @DisplayName("RSS 服务绑定 cacheEpoch 5 分钟热缓存，发布失效后自动重算，空库返回合法空通道")
    void cachesFeedByEpochEvictsOnPublishAndSanitizesBaseUrl() throws Exception {
        assertThat(TrendRssProperties.sanitizeBaseUrl("javascript:alert(1)")).isEqualTo(TrendRssProperties.DEFAULT_PUBLIC_BASE_URL);
        assertThat(TrendRssProperties.sanitizeBaseUrl("https://cdn.example.com/site///")).isEqualTo("https://cdn.example.com/site");

        TrendMapper mapper = mock(TrendMapper.class);
        var json = TrendFixture.json();
        var props = new TrendProperties(true, null);
        TrendReportService reports = new TrendReportService(mapper, json, props, null, FIXED_CLOCK);
        TrendRssService rss = new TrendRssService(mapper, reports, props, new TrendRssProperties("https://poly.example/"), FIXED_CLOCK);

        // 1. 全站尚无已发布日报 -> 返回合法空 RSS 通道（0 items），且第二次命中缓存。
        when(mapper.latestHeader()).thenReturn(null);
        String empty1 = rss.renderFeed(new TrendRssQueryDTO(null, null));
        String empty2 = rss.renderFeed(new TrendRssQueryDTO(null, null));
        assertThat(empty1).isEqualTo(empty2);
        assertThat(parseXmlStrict(empty1).getElementsByTagName("item").getLength()).isZero();
        verify(mapper, times(1)).latestHeader();

        // 2. 模拟新日报发布触发 evictHotCache() -> 缓存立即失效并重查数据库。
        LocalDate d = LocalDate.of(2026, 12, 8);
        TrendReportVO report = makeReport(d, List.of(makeProject(1, "501", "acme/fresh-rss", "Rust", "DEVTOOLS", 500L, "全新发布")));
        TrendReportRecord record = new TrendReportRecord(
                report.reportId(), d, LocalDateTime.ofInstant(report.capturedAt(), ZoneOffset.UTC), json.writeValueAsString(report));
        when(mapper.latestHeader()).thenReturn(new TrendReportRecord(report.reportId(), d, record.capturedAt(), null));
        when(mapper.publishedRange(d.minusDays(20), d)).thenReturn(List.of(record));
        reports.evictHotCache();

        String updatedXml = rss.renderFeed(new TrendRssQueryDTO(null, null));
        assertThat(parseXmlStrict(updatedXml).getElementsByTagName("item").getLength()).isEqualTo(1);
        assertThat(updatedXml).contains("https://poly.example/#/trend/2026-12-08/acme/fresh-rss");
        verify(mapper, times(2)).latestHeader();
    }

    private static Document parseXmlStrict(String xml) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        return factory.newDocumentBuilder().parse(new InputSource(new StringReader(xml)));
    }

    private static TrendReportVO makeReport(LocalDate date, List<TrendProjectVO> items) {
        Instant captured = date.atTime(1, 50).toInstant(ZoneOffset.UTC);
        return new TrendReportVO(
                UUID.randomUUID().toString(),
                "DAILY",
                date,
                captured,
                captured.plusSeconds(300),
                "https://github.com/trending?since=daily",
                true,
                items);
    }

    private static TrendProjectVO makeProject(int rank, String repoId, String fullName, String lang,
                                              String cat, Long starsAdded, String definition) {
        return new TrendProjectVO(
                rank, repoId, fullName, "https://github.com/" + fullName,
                "Raw description for " + fullName, lang, 1200L, starsAdded, 80L, "MIT", false,
                "CODE_PROJECT", "CODE", "AVAILABLE", "AVAILABLE", "ANALYZED",
                new TrendInsightVO(cat, definition, "痛点说明", null, List.of("亮点 A", "亮点 B"),
                        List.of(), List.of(), "趋势信号", "中文简介", NOW, "sha-1", "deepseek-chat", "radar-4"));
    }
}
