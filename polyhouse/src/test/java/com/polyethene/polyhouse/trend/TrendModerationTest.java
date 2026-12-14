package com.polyethene.polyhouse.trend;

import com.polyethene.polyhouse.mapper.TrendModerationMapper;
import com.polyethene.polyhouse.mapper.TrendRepoIndexMapper;
import com.polyethene.polyhouse.model.dto.TrendModerationDecisionDTO;
import com.polyethene.polyhouse.model.dto.TrendModerationQueryDTO;
import com.polyethene.polyhouse.model.entity.TrendModerationStatusCount;
import com.polyethene.polyhouse.model.entity.TrendRepoCatalogRecord;
import com.polyethene.polyhouse.model.entity.TrendRepoModerationRecord;
import com.polyethene.polyhouse.model.vo.TrendDroppedProjectVO;
import com.polyethene.polyhouse.model.vo.TrendPresenceSummaryVO;
import com.polyethene.polyhouse.model.vo.TrendPresenceVO;
import com.polyethene.polyhouse.model.vo.TrendProjectVO;
import com.polyethene.polyhouse.model.vo.TrendReportVO;
import com.polyethene.polyhouse.service.TrendModerationService;
import com.polyethene.polyhouse.service.trend.GithubTrendClient;
import com.polyethene.polyhouse.service.trend.GithubTrendingParser;
import com.polyethene.polyhouse.service.trend.TrendModerationDetector;
import com.polyethene.polyhouse.service.trend.TrendOwnerAuthorization;
import com.polyethene.polyhouse.service.trend.TrendSourceTransport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.BadSqlGrammarException;

import java.net.URI;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 星潮 v1.4.0 G2 内容治理离线单测（L1）：
 * 覆盖 0 元高置信标旗规则、旧库未迁 007 优雅降级、幂等入队/放行/屏蔽/取消屏蔽、
 * 日刊主列表与退榜区过滤，以及采编前跳过已屏蔽仓零 GitHub API 消耗。
 */
class TrendModerationTest {
    private static final Instant NOW = Instant.parse("2026-12-14T10:00:00Z");
    private static final Clock FIXED_CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    @ParameterizedTest(name = "{0} -> 预期命中={3}")
    @CsvSource({
            "twobirdsfly/Hentai-Park, Free anime gallery, 二次元浏览工具, true",
            "acme/nsfw-viewer, Viewer app, , true",
            "demo/awesome-tool, A pornhub downloader in Rust, 视频工具, true",
            "demo/reader, 开源阅读器, 支持成人漫画与里番离线缓存, true",
            "cloudflare/security-audit-skill, Automated security vulnerability audit skill, 安全审计与渗透测试辅助, false",
            "BitterSecurity/Decepticon, Offensive security and pentest framework, 红队攻防工具集, false",
            "firecrawl/firecrawl, Turn entire websites into LLM-ready markdown, 网页爬虫与抓取引擎, false",
            "rust-lang/rust, Empowering everyone to build reliable software, 系统编程语言, false"
    })
    void detectorFlagsHighConfidenceNsfwWithoutFalsePositivesOnSecurityOrCrawlerRepos(
            String fullName, String description, String oneLiner, boolean expectedHit) {
        List<String> signals = TrendModerationDetector.detectSignals(fullName, description, oneLiner);
        assertThat(!signals.isEmpty()).isEqualTo(expectedHit);
        if (expectedHit) {
            assertThat(TrendModerationDetector.formatSignals(signals)).isNotBlank();
        }
    }

    @ParameterizedTest
    @CsvSource({
            "twobirdsfly/Hentai-Park, twobirdsfly/Hentai-Park",
            "https://github.com/twobirdsfly/Hentai-Park, twobirdsfly/Hentai-Park",
            "https://github.com/twobirdsfly/Hentai-Park.git/, twobirdsfly/Hentai-Park",
            "github.com/owner/repo?tab=readme, owner/repo",
            "invalid-only-one-segment, ",
            "bad/repo/extra, "
    })
    void normalizeFullNameAcceptsOwnerRepoAndGithubUrlAndRejectsInvalid(String input, String expected) {
        assertThat(TrendModerationDetector.normalizeFullName(input)).isEqualTo(expected);
    }

    @Test
    void unmigratedTable007DegradesGracefullyWithout500() {
        TrendModerationMapper mapper = mock(TrendModerationMapper.class);
        TrendRepoIndexMapper indexMapper = mock(TrendRepoIndexMapper.class);
        TrendOwnerAuthorization auth = mock(TrendOwnerAuthorization.class);
        BadSqlGrammarException missingTable = new BadSqlGrammarException("select", "SELECT ...", new SQLException("Table doesn't exist"));
        when(mapper.findAllBlocked()).thenThrow(missingTable);
        when(mapper.countByStatus()).thenThrow(missingTable);
        when(mapper.findByRepoKey(any())).thenThrow(missingTable);
        when(mapper.findLatestByFullName(any())).thenThrow(missingTable);

        TrendModerationService service = new TrendModerationService(mapper, indexMapper, auth, FIXED_CLOCK);

        assertThat(service.currentBlockedSet().isEmpty()).isTrue();
        assertThat(service.isBlocked("123", "twobirdsfly/Hentai-Park")).isFalse();

        var list = service.list(new TrendModerationQueryDTO("PENDING_REVIEW", 1, 20), "owner-token");
        assertThat(list.tableAvailable()).isFalse();
        assertThat(list.items()).isEmpty();

        var scan = service.scanExisting("owner-token");
        assertThat(scan.tableAvailable()).isFalse();

        var decision = service.decide(new TrendModerationDecisionDTO(
                null, null, "twobirdsfly/Hentai-Park", "BLOCK", "NSFW"), "owner-token");
        assertThat(decision.tableAvailable()).isFalse();
    }

    @Test
    void scanExistingFlagsOnlyUntrackedMatchesAndRespectsApprovedOrBlockedHistory() {
        TrendModerationMapper mapper = mock(TrendModerationMapper.class);
        TrendRepoIndexMapper indexMapper = mock(TrendRepoIndexMapper.class);
        TrendOwnerAuthorization auth = mock(TrendOwnerAuthorization.class);

        when(mapper.countByStatus()).thenReturn(List.of(
                new TrendModerationStatusCount(TrendModerationService.STATUS_PENDING_REVIEW, 1)
        ));
        var nsfwNew = new TrendRepoCatalogRecord(
                "id:9001", "9001", "twobirdsfly/Hentai-Park", "https://github.com/twobirdsfly/Hentai-Park",
                LocalDate.of(2026, 12, 10), LocalDate.of(2026, 12, 12), 2, 5, 5,
                1200L, 400L, 400L, "TypeScript", "OTHER", true, false, "动漫图片站", "Hentai gallery",
                LocalDateTime.ofInstant(NOW, ZoneOffset.UTC));
        var nsfwAlreadyApproved = new TrendRepoCatalogRecord(
                "id:9002", "9002", "demo/nsfw-classifier", "https://github.com/demo/nsfw-classifier",
                LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 2), 1, 8, 8,
                800L, 200L, 200L, "Python", "AI", true, false, "图片合规检测器", "NSFW classifier",
                LocalDateTime.ofInstant(NOW, ZoneOffset.UTC));
        var normalSecurity = new TrendRepoCatalogRecord(
                "id:9003", "9003", "cloudflare/security-audit-skill", "https://github.com/cloudflare/security-audit-skill",
                LocalDate.of(2026, 12, 11), LocalDate.of(2026, 12, 14), 3, 2, 2,
                5000L, 900L, 900L, "TypeScript", "DEVTOOLS", true, false, "安全审计技能", "Security audit skill",
                LocalDateTime.ofInstant(NOW, ZoneOffset.UTC));

        when(indexMapper.findCatalogBatch(200, 0)).thenReturn(List.of(nsfwNew, nsfwAlreadyApproved, normalSecurity));
        when(mapper.findByRepoKey("id:9001")).thenReturn(null);
        when(mapper.findLatestByFullName("twobirdsfly/Hentai-Park")).thenReturn(null);
        when(mapper.findByRepoKey("id:9002")).thenReturn(new TrendRepoModerationRecord(
                "id:9002", "9002", "demo/nsfw-classifier", TrendModerationService.STATUS_APPROVED,
                TrendModerationService.SOURCE_AUTO_RULE, "仓库名含 nsfw", "正常检测器",
                LocalDate.of(2026, 12, 1), LocalDateTime.ofInstant(NOW, ZoneOffset.UTC),
                LocalDateTime.ofInstant(NOW, ZoneOffset.UTC), LocalDateTime.ofInstant(NOW, ZoneOffset.UTC)));
        when(mapper.insertPendingIfAbsent(any())).thenReturn(1);

        TrendModerationService service = new TrendModerationService(mapper, indexMapper, auth, FIXED_CLOCK);
        var result = service.scanExisting("owner-token");

        assertThat(result.tableAvailable()).isTrue();
        assertThat(result.catalogAvailable()).isTrue();
        assertThat(result.scannedCount()).isEqualTo(3);
        assertThat(result.newlyFlaggedCount()).isEqualTo(1);
        assertThat(result.alreadyTrackedCount()).isEqualTo(1);

        ArgumentCaptor<TrendRepoModerationRecord> captor = ArgumentCaptor.forClass(TrendRepoModerationRecord.class);
        verify(mapper, times(1)).insertPendingIfAbsent(captor.capture());
        assertThat(captor.getValue().repoKey()).isEqualTo("id:9001");
        assertThat(captor.getValue().status()).isEqualTo(TrendModerationService.STATUS_PENDING_REVIEW);
        assertThat(captor.getValue().matchedSignals()).contains("hentai");
    }

    @Test
    void blockedSetFiltersDailyReportItemsAndDroppedSectionWithoutMutatingOriginal() {
        var blockedRecord = new TrendRepoModerationRecord(
                "id:9001", "9001", "twobirdsfly/Hentai-Park", TrendModerationService.STATUS_BLOCKED,
                TrendModerationService.SOURCE_AUTO_RULE, "仓库名含 hentai", null,
                LocalDate.of(2026, 12, 10), LocalDateTime.ofInstant(NOW, ZoneOffset.UTC),
                LocalDateTime.ofInstant(NOW, ZoneOffset.UTC), LocalDateTime.ofInstant(NOW, ZoneOffset.UTC));
        var blockedSet = TrendModerationService.BlockedSet.fromRecords(List.of(blockedRecord));

        TrendProjectVO okItem = new TrendProjectVO(1, "1001", "acme/clean", "https://github.com/acme/clean",
                "desc", "Go", 2000L, 500L, 80L, "MIT", false, "CODE_PROJECT", "CODE",
                "AVAILABLE", "AVAILABLE", "ANALYZED", null, null, new TrendPresenceVO("NEW", 1, null, null), false);
        TrendProjectVO badItem = new TrendProjectVO(2, "9001", "twobirdsfly/Hentai-Park", "https://github.com/twobirdsfly/Hentai-Park",
                "desc", "TS", 1000L, 300L, 20L, "MIT", false, "CODE_PROJECT", "CODE",
                "AVAILABLE", "AVAILABLE", "ANALYZED", null, null, new TrendPresenceVO("NEW_TOP", 1, null, null), false);
        var summary = new TrendPresenceSummaryVO(LocalDate.of(2026, 12, 13), 5, 2, 1, 0, 0, List.of(
                new TrendDroppedProjectVO(3, "9001", "twobirdsfly/Hentai-Park", "https://github.com/twobirdsfly/Hentai-Park", "TS", "OTHER", 200L),
                new TrendDroppedProjectVO(4, "1002", "acme/other", "https://github.com/acme/other", "Rust", "DEVTOOLS", 100L)
        ));
        TrendReportVO original = new TrendReportVO("rep-1", "DAILY", LocalDate.of(2026, 12, 14),
                NOW, NOW, GithubTrendingParser.SOURCE, true, List.of(okItem, badItem), summary, "UPDATED", null);

        TrendReportVO filtered = blockedSet.filterDailyReport(original);
        assertThat(filtered.items()).extracting(TrendProjectVO::fullName).containsExactly("acme/clean");
        assertThat(filtered.presenceSummary().newCount()).isEqualTo(1);
        assertThat(filtered.presenceSummary().newTopCount()).isEqualTo(0);
        assertThat(filtered.presenceSummary().droppedItems()).extracting(TrendDroppedProjectVO::fullName)
                .containsExactly("acme/other");
        // 原不可变对象未被改动
        assertThat(original.items()).hasSize(2);
    }

    @Test
    void githubTrendClientSkipsBlockedRepoBeforeAnyApiOrReadmeRequest() {
        List<URI> requestedUris = new ArrayList<>();
        TrendSourceTransport transport = (uri, token) -> {
            requestedUris.add(uri);
            if ("github.com".equals(uri.getHost())) {
                return new TrendSourceTransport.Reply(200, TrendFixture.html(), null);
            }
            if (uri.getPath().equals("/repos/sample/awesome-books")) {
                return new TrendSourceTransport.Reply(200,
                        "{\"id\":8888,\"full_name\":\"sample/awesome-books\",\"private\":false,\"description\":\"Books\",\"language\":\"Go\",\"stargazers_count\":2500,\"forks_count\":220,\"archived\":false}",
                        null);
            }
            if (uri.getPath().endsWith("/readme")) {
                return new TrendSourceTransport.Reply(404, "{}", null);
            }
            return new TrendSourceTransport.Reply(200, "[]", null);
        };

        var client = new GithubTrendClient(transport, new GithubTrendingParser(),
                TrendFixture.json(), new com.polyethene.polyhouse.config.TrendProperties(true, null), FIXED_CLOCK);

        var collection = client.collect(() -> { }, Set.of(),
                item -> "sample/engine".equalsIgnoreCase(item.fullName()));

        assertThat(collection.projects()).hasSize(1);
        assertThat(collection.projects().getFirst().snapshot().fullName()).isEqualTo("sample/awesome-books");
        assertThat(collection.projects().getFirst().snapshot().rankNum()).isEqualTo(2);
        // 严守零外网请求：绝不向 GitHub API 请求被屏蔽仓库的元数据、README 或目录。
        assertThat(requestedUris).noneMatch(u -> u.toString().toLowerCase().contains("sample/engine"));
    }

    @Test
    void archivePublishAllowsSkippedBlockedRankNumbersAndRejectsInvalidOrder() {
        var trendMapper = mock(com.polyethene.polyhouse.mapper.TrendMapper.class);
        var reportService = mock(com.polyethene.polyhouse.service.TrendReportService.class);
        var txManager = mock(org.springframework.transaction.PlatformTransactionManager.class);
        when(txManager.getTransaction(any())).thenReturn(new org.springframework.transaction.support.SimpleTransactionStatus());
        when(trendMapper.publish(any(), any())).thenReturn(1);

        var archiveService = new com.polyethene.polyhouse.service.TrendArchiveService(
                trendMapper, reportService, TrendFixture.json(), txManager, FIXED_CLOCK, null);

        var rank2 = new TrendProjectVO(2, "1002", "acme/second", "https://github.com/acme/second",
                "desc", "Go", 2000L, 400L, 50L, "MIT", false, "CODE_PROJECT", "CODE",
                "AVAILABLE", "AVAILABLE", "ANALYZED");
        var rank4 = new TrendProjectVO(4, "1004", "acme/fourth", "https://github.com/acme/fourth",
                "desc", "Rust", 1500L, 300L, 30L, "MIT", false, "CODE_PROJECT", "CODE",
                "AVAILABLE", "AVAILABLE", "ANALYZED");
        String pubId = java.util.UUID.randomUUID().toString();
        var published = archiveService.publish(pubId, new com.polyethene.polyhouse.model.entity.TrendCollection(
                NOW, List.of(
                        new com.polyethene.polyhouse.model.entity.TrendCollection.Project(rank2, null, ""),
                        new com.polyethene.polyhouse.model.entity.TrendCollection.Project(rank4, null, "")
                )));
        assertThat(published.items()).extracting(TrendProjectVO::rankNum).containsExactly(2, 4);

        // 倒序、重复与越界排名仍必须被拒绝。
        var reversed = new com.polyethene.polyhouse.model.entity.TrendCollection(NOW, List.of(
                new com.polyethene.polyhouse.model.entity.TrendCollection.Project(rank4, null, ""),
                new com.polyethene.polyhouse.model.entity.TrendCollection.Project(rank2, null, "")
        ));
        assertThatThrownBy(() -> archiveService.publish(java.util.UUID.randomUUID().toString(), reversed))
                .isInstanceOf(com.polyethene.polyhouse.common.exception.BusinessException.class);

        var outOfRange = new TrendProjectVO(26, "1026", "acme/overflow", "https://github.com/acme/overflow",
                "desc", "Go", 100L, 10L, 1L, "MIT", false, "CODE_PROJECT", "CODE",
                "AVAILABLE", "AVAILABLE", "ANALYZED");
        assertThatThrownBy(() -> archiveService.publish(java.util.UUID.randomUUID().toString(),
                new com.polyethene.polyhouse.model.entity.TrendCollection(NOW, List.of(
                        new com.polyethene.polyhouse.model.entity.TrendCollection.Project(outOfRange, null, "")
                ))))
                .isInstanceOf(com.polyethene.polyhouse.common.exception.BusinessException.class);
    }
}
