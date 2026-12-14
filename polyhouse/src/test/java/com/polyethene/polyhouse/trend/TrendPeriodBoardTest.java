package com.polyethene.polyhouse.trend;

import com.polyethene.polyhouse.common.annotation.RequireRole;
import com.polyethene.polyhouse.common.constant.UserRoleEnum;
import com.polyethene.polyhouse.common.exception.BusinessException;
import com.polyethene.polyhouse.config.TrendAiProperties;
import com.polyethene.polyhouse.config.TrendPeriodBoardProperties;
import com.polyethene.polyhouse.config.TrendProperties;
import com.polyethene.polyhouse.controller.TrendPeriodBoardController;
import com.polyethene.polyhouse.mapper.TrendPeriodBoardMapper;
import com.polyethene.polyhouse.mapper.TrendRepoIndexMapper;
import com.polyethene.polyhouse.model.dto.TrendPeriodBoardQueryDTO;
import com.polyethene.polyhouse.model.dto.TrendPeriodBoardSyncDTO;
import com.polyethene.polyhouse.model.entity.TrendAiRepository;
import com.polyethene.polyhouse.model.entity.TrendCollection;
import com.polyethene.polyhouse.model.entity.TrendPeriodBoardRecord;
import com.polyethene.polyhouse.model.entity.TrendRepoCatalogRecord;
import com.polyethene.polyhouse.model.entity.User;
import com.polyethene.polyhouse.model.vo.TrendInsightVO;
import com.polyethene.polyhouse.model.vo.TrendPeriodBoardItemVO;
import com.polyethene.polyhouse.model.vo.TrendPeriodBoardSyncVO;
import com.polyethene.polyhouse.model.vo.TrendPeriodBoardVO;
import com.polyethene.polyhouse.model.vo.TrendProjectVO;
import com.polyethene.polyhouse.service.TrendAiLedger;
import com.polyethene.polyhouse.service.TrendAiService;
import com.polyethene.polyhouse.service.TrendJobStore;
import com.polyethene.polyhouse.service.TrendPeriodBoardScheduler;
import com.polyethene.polyhouse.service.TrendPeriodBoardService;
import com.polyethene.polyhouse.service.trend.GithubTrendClient;
import com.polyethene.polyhouse.service.trend.GithubTrendingParser;
import com.polyethene.polyhouse.service.trend.TrendInsightCodec;
import com.polyethene.polyhouse.service.trend.TrendOwnerAuthorization;
import com.polyethene.polyhouse.service.trend.TrendPeriodBoardKeys;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** 星潮官方周/月榜期号白名单、解析器、三层瀑布采编、热缓存与低频自动调度离线单测。 */
class TrendPeriodBoardTest {
    private static final Instant MON_0705_BJT = Instant.parse("2026-12-13T23:05:00Z"); // 北京 2026-12-14 周一 07:05 (2026-W51)
    private static final TrendInsightCodec CODEC = new TrendInsightCodec(TrendFixture.json());

    @ParameterizedTest
    @CsvSource({
            "WEEKLY, 2026-W01, true",
            "WEEKLY, 2026-W53, true",
            "WEEKLY, 2025-W53, false",
            "WEEKLY, 2026-W00, false",
            "WEEKLY, 2026-12, false",
            "MONTHLY, 2026-01, true",
            "MONTHLY, 2026-12, true",
            "MONTHLY, 2026-13, false",
            "MONTHLY, 2026-W50, false",
            "YEARLY, 2026-01, false"
    })
    void periodKeyValidationEnforcesCalendarAndBoardTypeBoundaries(String boardType, String periodKey, boolean expected) {
        assertThat(TrendPeriodBoardKeys.isValidPeriodKey(boardType, periodKey)).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource({
            "WEEKLY, 2026-12-13T22:59:59Z, false",
            "WEEKLY, 2026-12-13T23:00:00Z, true",
            "WEEKLY, 2026-12-15T01:00:00Z, true",
            "MONTHLY, 2026-11-30T23:14:59Z, false",
            "MONTHLY, 2026-11-30T23:15:00Z, true",
            "MONTHLY, 2026-12-02T00:00:00Z, true"
    })
    void autoWindowFollowsBeijingMondayAndFirstOfMonthSchedule(String boardType, String utcInstant, boolean expected) {
        assertThat(TrendPeriodBoardKeys.isAutoWindowOpen(boardType, Instant.parse(utcInstant))).isEqualTo(expected);
    }

    @Test void parserRecognizesWeeklyAndMonthlyStarGrowthAndRejectsCrossPeriodLabels() {
        var parser = new GithubTrendingParser();
        String weeklyHtml = """
                <html><body><h1>Trending</h1>
                <article class="Box-row">
                  <h2><a href="/acme/slow-burn">acme / slow-burn</a></h2>
                  <p>Weekly steady project</p>
                  <span itemprop="programmingLanguage">Rust</span>
                  <a href="/acme/slow-burn/stargazers">4,200</a>
                  <a href="/acme/slow-burn/forks">180</a>
                  <span class="float-sm-right">1,250 stars this week</span>
                </article>
                <article class="Box-row">
                  <h2><a href="/acme/wrong-unit">acme / wrong-unit</a></h2>
                  <a href="/acme/wrong-unit/stargazers">900</a>
                  <span class="float-sm-right">88 stars today</span>
                </article>
                </body></html>
                """;
        var weekly = parser.parse(weeklyHtml, GithubTrendingParser.PeriodSince.WEEKLY);
        assertThat(weekly).hasSize(2);
        assertThat(weekly.get(0).starsAdded()).isEqualTo(1250L);
        assertThat(weekly.get(1).starsAdded()).isNull();

        String monthlyHtml = weeklyHtml.replace("1,250 stars this week", "3,890 stars this month");
        var monthly = parser.parse(monthlyHtml, GithubTrendingParser.PeriodSince.MONTHLY);
        assertThat(monthly.get(0).starsAdded()).isEqualTo(3890L);
        assertThat(monthly.get(1).starsAdded()).isNull();
    }

    @Test void threeLayerWaterfallReusesCachedInsightsCapsFreshAiAtFiveAndMarksRemainderBriefOnly() throws Exception {
        var mapper = mock(TrendPeriodBoardMapper.class);
        var repoIndexMapper = mock(TrendRepoIndexMapper.class);
        var aiLedger = mock(TrendAiLedger.class);
        var aiService = mock(TrendAiService.class);
        var source = mock(GithubTrendClient.class);
        var ownerAuth = mock(TrendOwnerAuthorization.class);
        var jobStore = mock(TrendJobStore.class);

        when(ownerAuth.lockSession("owner-token")).thenReturn(ownerUser());
        when(mapper.findSummaryByTypeAndPeriod("WEEKLY", "2026-W51")).thenReturn(null);
        when(mapper.insert(any())).thenReturn(1);

        // 8 个上榜项目：第 1、3 名站内已有解读（其中第 3 名 HTML 缺 ID，靠 005 目录反查 ID 命中缓存）；其余 6 个慢热新面孔仅前 5 个进入第 2 层补解读。
        List<TrendProjectVO> listed = List.of(
                rawProject(1, "101", "acme/reused-one", 2400L),
                rawProject(2, "102", "acme/fresh-1", 1900L),
                rawProject(3, null, "acme/reused-via-catalog", 1600L),
                rawProject(4, "104", "acme/fresh-2", 1400L),
                rawProject(5, "105", "acme/fresh-3", 1200L),
                rawProject(6, "106", "acme/fresh-4", 1000L),
                rawProject(7, "107", "acme/fresh-5", 800L),
                rawProject(8, "108", "acme/overflow-brief", 600L)
        );
        when(source.fetchPeriodListing(eq(GithubTrendingParser.PeriodSince.WEEKLY), any()))
                .thenReturn(new GithubTrendClient.PeriodListing(MON_0705_BJT, GithubTrendingParser.WEEKLY_SOURCE, listed));

        when(repoIndexMapper.findCatalogByRepoKeys(anyList())).thenReturn(List.of(
                catalogRow("id:101", "101", "acme/reused-one", LocalDate.of(2026, 12, 10))));
        when(repoIndexMapper.findCatalogByFullNames(anyList())).thenReturn(List.of(
                catalogRow("id:103", "103", "acme/reused-via-catalog", LocalDate.of(2026, 12, 11))));

        TrendInsightVO cachedInsight = sampleInsight("站内既有解读");
        String cachedPayload = CODEC.encode(cachedInsight);
        when(aiLedger.repositories(anyCollection())).thenReturn(Map.of(
                101L, new TrendAiRepository(101L, null, cachedPayload),
                103L, new TrendAiRepository(103L, null, cachedPayload)));

        when(source.enrichSelectedProjects(anyList(), eq(MON_0705_BJT), any())).thenAnswer(inv -> {
            List<TrendProjectVO> selected = inv.getArgument(0);
            List<TrendCollection.Project> out = new ArrayList<>();
            for (var p : selected) {
                out.add(new TrendCollection.Project(p, "a".repeat(40), "readme body", null));
            }
            return out;
        });

        TrendInsightVO freshInsight = sampleInsight("本次新补慢热解读");
        when(aiService.enrich(anyString(), any(TrendCollection.class), any())).thenAnswer(inv -> {
            TrendCollection in = inv.getArgument(1);
            List<TrendCollection.Project> out = new ArrayList<>();
            for (var p : in.projects()) {
                out.add(new TrendCollection.Project(p.snapshot().withInsight("ANALYZED", freshInsight), p.readmeVersion(), p.readmeText(), null));
            }
            return new TrendCollection(in.capturedAt(), out);
        });

        var service = buildService(mapper, repoIndexMapper, aiLedger, aiService, source, ownerAuth, jobStore,
                new TrendPeriodBoardProperties(true, 5, 60), readyAiProps());

        TrendPeriodBoardSyncVO response = service.manualSync(new TrendPeriodBoardSyncDTO("WEEKLY"), "owner-token");
        assertThat(response.outcome()).isEqualTo(TrendPeriodBoardSyncVO.OUTCOME_PUBLISHED);
        assertThat(response.summary()).isNotNull();
        assertThat(response.summary().periodKey()).isEqualTo("2026-W51");
        assertThat(response.summary().itemCount()).isEqualTo(8);
        assertThat(response.summary().reusedInsightCount()).isEqualTo(2);
        assertThat(response.summary().freshInsightCount()).isEqualTo(5);
        assertThat(response.summary().newFaceCount()).isEqualTo(6);

        // 严验证第 2 层只对前 5 个未命中缓存的慢热新面孔调 GitHub API，绝不碰已复用仓或第 6 个超额仓。
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<TrendProjectVO>> selectedCaptor = ArgumentCaptor.forClass(List.class);
        verify(source, times(1)).enrichSelectedProjects(selectedCaptor.capture(), eq(MON_0705_BJT), any());
        assertThat(selectedCaptor.getValue()).extracting(TrendProjectVO::fullName)
                .containsExactly("acme/fresh-1", "acme/fresh-2", "acme/fresh-3", "acme/fresh-4", "acme/fresh-5");

        ArgumentCaptor<TrendPeriodBoardRecord> recordCaptor = ArgumentCaptor.forClass(TrendPeriodBoardRecord.class);
        verify(mapper).insert(recordCaptor.capture());
        List<TrendPeriodBoardItemVO> saved = TrendFixture.json().readValue(recordCaptor.getValue().payload(),
                new com.fasterxml.jackson.core.type.TypeReference<>() { });
        assertThat(saved).hasSize(8);
        assertThat(saved.get(0).insightStatus()).isEqualTo("REUSED");
        assertThat(saved.get(0).seenInDailyArchive()).isTrue();
        assertThat(saved.get(0).latestDailyPeriod()).isEqualTo(LocalDate.of(2026, 12, 10));
        assertThat(saved.get(2).insightStatus()).isEqualTo("REUSED");
        assertThat(saved.get(2).repositoryId()).isEqualTo("103");
        assertThat(saved.get(1).insightStatus()).isEqualTo("ANALYZED");
        assertThat(saved.get(1).seenInDailyArchive()).isFalse();
        assertThat(saved.get(7).insightStatus()).isEqualTo("BRIEF_ONLY");
        assertThat(saved.get(7).insight()).isNull();
    }

    @Test void zeroCapModeSkipsAllGithubApiEnrichmentAndAiCharges() {
        var mapper = mock(TrendPeriodBoardMapper.class);
        var aiLedger = mock(TrendAiLedger.class);
        var aiService = mock(TrendAiService.class);
        var source = mock(GithubTrendClient.class);
        var ownerAuth = mock(TrendOwnerAuthorization.class);

        when(ownerAuth.lockSession("owner-token")).thenReturn(ownerUser());
        when(mapper.findSummaryByTypeAndPeriod("MONTHLY", "2026-12")).thenReturn(null);
        when(mapper.insert(any())).thenReturn(1);
        when(source.fetchPeriodListing(eq(GithubTrendingParser.PeriodSince.MONTHLY), any()))
                .thenReturn(new GithubTrendClient.PeriodListing(MON_0705_BJT, GithubTrendingParser.MONTHLY_SOURCE,
                        List.of(rawProject(1, "201", "acme/cached", 5000L), rawProject(2, "202", "acme/new-face", 3000L))));
        when(aiLedger.repositories(anyCollection())).thenReturn(Map.of(
                201L, new TrendAiRepository(201L, null, CODEC.encode(sampleInsight("复用月榜")))));

        var service = buildService(mapper, null, aiLedger, aiService, source, ownerAuth, null,
                new TrendPeriodBoardProperties(true, 0, 60), readyAiProps());

        TrendPeriodBoardSyncVO response = service.manualSync(new TrendPeriodBoardSyncDTO("MONTHLY"), "owner-token");
        assertThat(response.outcome()).isEqualTo(TrendPeriodBoardSyncVO.OUTCOME_PUBLISHED);
        assertThat(response.summary().reusedInsightCount()).isEqualTo(1);
        assertThat(response.summary().freshInsightCount()).isZero();
        verify(source, never()).enrichSelectedProjects(anyList(), any(), any());
        verifyNoInteractions(aiService);
    }

    @Test void duplicatePeriodIsIdempotentAndUnmigratedTableDegradesCleanlyWithoutNetworkCalls() {
        var mapper = mock(TrendPeriodBoardMapper.class);
        var aiLedger = mock(TrendAiLedger.class);
        var aiService = mock(TrendAiService.class);
        var source = mock(GithubTrendClient.class);
        var ownerAuth = mock(TrendOwnerAuthorization.class);

        when(ownerAuth.lockSession("owner-token")).thenReturn(ownerUser());
        TrendPeriodBoardRecord existing = new TrendPeriodBoardRecord("WEEKLY", "2026-W51",
                LocalDateTime.ofInstant(MON_0705_BJT, ZoneOffset.UTC),
                LocalDateTime.ofInstant(MON_0705_BJT, ZoneOffset.UTC),
                GithubTrendingParser.WEEKLY_SOURCE, 10, 6, 4, 4, "[]");
        when(mapper.findSummaryByTypeAndPeriod("WEEKLY", "2026-W51")).thenReturn(existing);

        var service = buildService(mapper, null, aiLedger, aiService, source, ownerAuth, null,
                new TrendPeriodBoardProperties(true, 5, 60), readyAiProps());

        TrendPeriodBoardSyncVO dup = service.manualSync(new TrendPeriodBoardSyncDTO("WEEKLY"), "owner-token");
        assertThat(dup.outcome()).isEqualTo(TrendPeriodBoardSyncVO.OUTCOME_ALREADY_EXISTS);
        assertThat(dup.summary().periodKey()).isEqualTo("2026-W51");
        verifyNoInteractions(source, aiService);

        // 旧库未迁 006：只读返回 BOARD_UNAVAILABLE，屋主查询 tableAvailable=false，同步返回 UNAVAILABLE 且零外网。
        var missingTable = new BadSqlGrammarException("select", "SELECT ...", new SQLException("Table doesn't exist"));
        when(mapper.listPeriodKeys("MONTHLY", 52)).thenThrow(missingTable);
        when(mapper.findLatestSummary(anyString())).thenThrow(missingTable);
        when(mapper.findSummaryByTypeAndPeriod("MONTHLY", "2026-12")).thenThrow(missingTable);

        assertThat(service.query(new TrendPeriodBoardQueryDTO("MONTHLY", null)).status())
                .isEqualTo(TrendPeriodBoardVO.STATUS_BOARD_UNAVAILABLE);
        assertThat(service.status("owner-token").tableAvailable()).isFalse();
        assertThat(service.manualSync(new TrendPeriodBoardSyncDTO("MONTHLY"), "owner-token").outcome())
                .isEqualTo(TrendPeriodBoardSyncVO.OUTCOME_UNAVAILABLE);
        verifyNoInteractions(source, aiService);
    }

    @Test void queryCachesReadyResultAndRejectsCrossPeriodKey() throws Exception {
        var mapper = mock(TrendPeriodBoardMapper.class);
        var service = buildService(mapper, null, mock(TrendAiLedger.class), mock(TrendAiService.class),
                mock(GithubTrendClient.class), mock(TrendOwnerAuthorization.class), null,
                new TrendPeriodBoardProperties(true, 5, 60), readyAiProps());

        assertThatThrownBy(() -> service.query(new TrendPeriodBoardQueryDTO("WEEKLY", "2026-12")))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> service.query(new TrendPeriodBoardQueryDTO("WEEKLY", "2025-W53")))
                .isInstanceOf(BusinessException.class);

        String payload = TrendFixture.json().writeValueAsString(List.of(
                new TrendPeriodBoardItemVO(1, "101", "acme/demo", "https://github.com/acme/demo", "desc", "Go",
                        1000L, 300L, 50L, true, LocalDate.of(2026, 12, 12), "REUSED", sampleInsight("演示"))));
        TrendPeriodBoardRecord rec = new TrendPeriodBoardRecord("WEEKLY", "2026-W51",
                LocalDateTime.ofInstant(MON_0705_BJT, ZoneOffset.UTC),
                LocalDateTime.ofInstant(MON_0705_BJT, ZoneOffset.UTC),
                GithubTrendingParser.WEEKLY_SOURCE, 1, 1, 0, 0, payload);
        when(mapper.listPeriodKeys("WEEKLY", 52)).thenReturn(List.of("2026-W51"));
        when(mapper.findLatest("WEEKLY")).thenReturn(rec);

        var first = service.query(new TrendPeriodBoardQueryDTO("WEEKLY", null));
        var second = service.query(new TrendPeriodBoardQueryDTO("WEEKLY", null));
        assertThat(first.status()).isEqualTo(TrendPeriodBoardVO.STATUS_READY);
        assertThat(first.items()).hasSize(1);
        assertThat(second).isEqualTo(first);
        verify(mapper, times(1)).findLatest("WEEKLY");
    }

    @Test void schedulerRespectsPauseAndShortCircuitsConfirmedPeriods() throws Exception {
        var service = mock(TrendPeriodBoardService.class);
        var jobStore = mock(TrendJobStore.class);
        when(jobStore.isSchedulePaused()).thenReturn(true, false, false);
        when(service.syncIfAbsentForSchedule("WEEKLY")).thenReturn(
                new TrendPeriodBoardSyncVO(TrendPeriodBoardSyncVO.OUTCOME_PUBLISHED, "ok", null));
        when(service.syncIfAbsentForSchedule("MONTHLY")).thenReturn(
                new TrendPeriodBoardSyncVO(TrendPeriodBoardSyncVO.OUTCOME_ALREADY_EXISTS, "exists", null));

        var scheduler = new TrendPeriodBoardScheduler(service, jobStore,
                new TrendProperties(true, null), new TrendPeriodBoardProperties(true, 5, 60),
                Clock.fixed(MON_0705_BJT, ZoneOffset.UTC));
        try {
            // 1. 急停时零触发
            scheduler.tick();
            verifyNoInteractions(service);
            // 2. 解除急停后，周一 07:05（且当月已过 1 日）同时确认周榜和月榜，写入内存短路
            scheduler.tick();
            verify(service, times(1)).syncIfAbsentForSchedule("WEEKLY");
            verify(service, times(1)).syncIfAbsentForSchedule("MONTHLY");
            // 3. 同一周期再次 tick 命中内存短路，零查库
            scheduler.tick();
            verify(service, times(1)).syncIfAbsentForSchedule("WEEKLY");
            verify(service, times(1)).syncIfAbsentForSchedule("MONTHLY");
        } finally {
            scheduler.close();
        }

        // 安全契约校验：管理控制器类级 OWNER + 写触发方法级 INSIDER 算力闸门。
        assertThat(TrendPeriodBoardController.class.getAnnotation(RequireRole.class).value())
                .isEqualTo(UserRoleEnum.OWNER);
        var syncMethod = TrendPeriodBoardController.class.getMethod("sync", TrendPeriodBoardSyncDTO.class,
                com.polyethene.polyhouse.model.dto.SessionTokenDTO.class);
        assertThat(syncMethod.getAnnotation(RequireRole.class).value()).isEqualTo(UserRoleEnum.INSIDER);
    }

    @Test void defaultPropertiesEnableFullBoardInsightCoverageWithinSafetyClamp() {
        var defaults = new TrendPeriodBoardProperties(false, null, null);
        assertThat(defaults.resolvedMaxNewInsights()).isEqualTo(25);
        assertThat(new TrendPeriodBoardProperties(false, -3, 1).resolvedMaxNewInsights()).isZero();
        assertThat(new TrendPeriodBoardProperties(false, 99, 9999).resolvedMaxNewInsights()).isEqualTo(25);
    }

    @Test void manualSyncBackfillsMissingInsightsInPlaceWithoutRefetchingBoardOrTouchingExisting() throws Exception {
        var mapper = mock(TrendPeriodBoardMapper.class);
        var repoIndexMapper = mock(TrendRepoIndexMapper.class);
        var aiLedger = mock(TrendAiLedger.class);
        var aiService = mock(TrendAiService.class);
        var source = mock(GithubTrendClient.class);
        var ownerAuth = mock(TrendOwnerAuthorization.class);
        var jobStore = mock(TrendJobStore.class);

        when(ownerAuth.lockSession("owner-token")).thenReturn(ownerUser());

        // 构造已归档但含 2 篇缺稿（1 篇站内新沉淀可免费复用、1 篇需 AI 补读）的当周快照。
        TrendInsightVO existingInsight = sampleInsight("原已保存的中文精读");
        List<TrendPeriodBoardItemVO> oldItems = List.of(
                new TrendPeriodBoardItemVO(1, "101", "acme/already-ready", "https://github.com/acme/already-ready",
                        "desc1", "Go", 5000L, 1200L, 100L, true, LocalDate.of(2026, 12, 10), "REUSED", existingInsight),
                new TrendPeriodBoardItemVO(2, "102", "acme/now-cached", "https://github.com/acme/now-cached",
                        "desc2", "Rust", 3000L, 900L, 60L, false, null, "BRIEF_ONLY", null),
                new TrendPeriodBoardItemVO(3, "103", "acme/need-ai", "https://github.com/acme/need-ai",
                        "desc3", "Python", 2000L, 700L, 40L, false, null, "BRIEF_ONLY", null)
        );
        LocalDateTime originalCaptured = LocalDateTime.ofInstant(MON_0705_BJT.minusSeconds(3600), ZoneOffset.UTC);
        TrendPeriodBoardRecord partialRecord = new TrendPeriodBoardRecord(
                "WEEKLY", "2026-W51", originalCaptured, originalCaptured.plusMinutes(1),
                GithubTrendingParser.WEEKLY_SOURCE, 3, 1, 0, 2,
                TrendFixture.json().writeValueAsString(oldItems));

        when(mapper.findSummaryByTypeAndPeriod("WEEKLY", "2026-W51")).thenReturn(partialRecord);
        when(mapper.findByTypeAndPeriod("WEEKLY", "2026-W51")).thenReturn(partialRecord);
        when(mapper.updateBackfilledInsights(any())).thenReturn(1);

        // 102 号现在站内已有缓存（零费用复用），103 号需走 AI 补读。
        TrendInsightVO cachedNow = sampleInsight("站内新沉淀的免费复用解读");
        when(aiLedger.repositories(anyCollection())).thenReturn(Map.of(
                102L, new TrendAiRepository(102L, null, CODEC.encode(cachedNow))));
        when(source.enrichSelectedProjects(anyList(), any(), any())).thenAnswer(inv -> {
            List<TrendProjectVO> selected = inv.getArgument(0);
            List<TrendCollection.Project> out = new ArrayList<>();
            for (var p : selected) {
                out.add(new TrendCollection.Project(p, "b".repeat(40), "readme", null));
            }
            return out;
        });
        TrendInsightVO freshFilled = sampleInsight("原位新补齐的中文精读");
        when(aiService.enrich(anyString(), any(TrendCollection.class), any())).thenAnswer(inv -> {
            TrendCollection in = inv.getArgument(1);
            List<TrendCollection.Project> out = new ArrayList<>();
            for (var p : in.projects()) {
                out.add(new TrendCollection.Project(p.snapshot().withInsight("ANALYZED", freshFilled), p.readmeVersion(), p.readmeText(), null));
            }
            return new TrendCollection(in.capturedAt(), out);
        });

        var service = buildService(mapper, repoIndexMapper, aiLedger, aiService, source, ownerAuth, jobStore,
                new TrendPeriodBoardProperties(true, 25, 60), readyAiProps());

        // 1. 后台自动调度绝不触发原位补齐，避免定时任务反复消耗费用。
        TrendPeriodBoardSyncVO scheduleRes = service.syncIfAbsentForSchedule("WEEKLY");
        assertThat(scheduleRes.outcome()).isEqualTo(TrendPeriodBoardSyncVO.OUTCOME_ALREADY_EXISTS);
        verify(source, never()).fetchPeriodListing(any(), any());
        verify(source, never()).enrichSelectedProjects(anyList(), any(), any());

        // 2. 屋主手动触发原位补齐：绝不重抓榜单，只补 103 号 AI + 免费复用 102 号，保留原 101 号与原抓榜时间。
        TrendPeriodBoardSyncVO backfillRes = service.manualSync(new TrendPeriodBoardSyncDTO("WEEKLY"), "owner-token");
        assertThat(backfillRes.outcome()).isEqualTo(TrendPeriodBoardSyncVO.OUTCOME_PUBLISHED);
        assertThat(backfillRes.message()).contains("原位补齐 2 篇").contains("3/3");
        assertThat(backfillRes.summary().reusedInsightCount()).isEqualTo(2);
        assertThat(backfillRes.summary().freshInsightCount()).isEqualTo(1);
        verify(source, never()).fetchPeriodListing(any(), any());

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<TrendProjectVO>> enrichedCaptor = ArgumentCaptor.forClass(List.class);
        verify(source, times(1)).enrichSelectedProjects(enrichedCaptor.capture(), any(), any());
        assertThat(enrichedCaptor.getValue()).extracting(TrendProjectVO::fullName).containsExactly("acme/need-ai");

        ArgumentCaptor<TrendPeriodBoardRecord> updatedCaptor = ArgumentCaptor.forClass(TrendPeriodBoardRecord.class);
        verify(mapper, times(1)).updateBackfilledInsights(updatedCaptor.capture());
        verify(mapper, never()).insert(any());
        TrendPeriodBoardRecord savedRecord = updatedCaptor.getValue();
        assertThat(savedRecord.capturedAt()).isEqualTo(originalCaptured);
        assertThat(savedRecord.itemCount()).isEqualTo(3);
        assertThat(savedRecord.newFaceCount()).isEqualTo(2);
        List<TrendPeriodBoardItemVO> updatedItems = TrendFixture.json().readValue(savedRecord.payload(),
                new com.fasterxml.jackson.core.type.TypeReference<>() { });
        assertThat(updatedItems.get(0).insight().definition()).isEqualTo("原已保存的中文精读");
        assertThat(updatedItems.get(1).insightStatus()).isEqualTo("REUSED");
        assertThat(updatedItems.get(1).insight().definition()).isEqualTo("站内新沉淀的免费复用解读");
        assertThat(updatedItems.get(2).insightStatus()).isEqualTo("ANALYZED");
        assertThat(updatedItems.get(2).insight().definition()).isEqualTo("原位新补齐的中文精读");

        // 3. 补齐完成后再次手动触发，零外网调用直接短路 ALREADY_EXISTS。
        when(mapper.findSummaryByTypeAndPeriod("WEEKLY", "2026-W51")).thenReturn(savedRecord);
        TrendPeriodBoardSyncVO completeRes = service.manualSync(new TrendPeriodBoardSyncDTO("WEEKLY"), "owner-token");
        assertThat(completeRes.outcome()).isEqualTo(TrendPeriodBoardSyncVO.OUTCOME_ALREADY_EXISTS);
        verify(source, times(1)).enrichSelectedProjects(anyList(), any(), any());
    }

    @Test void manualBackfillReturnsUnavailableAndDoesNotWriteWhenZeroInsightsFilled() throws Exception {
        var mapper = mock(TrendPeriodBoardMapper.class);
        var repoIndexMapper = mock(TrendRepoIndexMapper.class);
        var aiLedger = mock(TrendAiLedger.class);
        var aiService = mock(TrendAiService.class);
        var source = mock(GithubTrendClient.class);
        var ownerAuth = mock(TrendOwnerAuthorization.class);
        var jobStore = mock(TrendJobStore.class);

        when(ownerAuth.lockSession("owner-token")).thenReturn(ownerUser());
        List<TrendPeriodBoardItemVO> oldItems = List.of(
                new TrendPeriodBoardItemVO(1, "103", "acme/need-ai", "https://github.com/acme/need-ai",
                        "desc", "Python", 2000L, 700L, 40L, false, null, "BRIEF_ONLY", null));
        TrendPeriodBoardRecord partial = new TrendPeriodBoardRecord(
                "WEEKLY", "2026-W51", LocalDateTime.ofInstant(MON_0705_BJT, ZoneOffset.UTC),
                LocalDateTime.ofInstant(MON_0705_BJT, ZoneOffset.UTC),
                GithubTrendingParser.WEEKLY_SOURCE, 1, 0, 0, 1,
                TrendFixture.json().writeValueAsString(oldItems));
        when(mapper.findSummaryByTypeAndPeriod("WEEKLY", "2026-W51")).thenReturn(partial);
        when(mapper.findByTypeAndPeriod("WEEKLY", "2026-W51")).thenReturn(partial);
        when(aiLedger.repositories(anyCollection())).thenReturn(Map.of());

        var aiDisabled = new TrendAiProperties(false, "", "deepseek-flash",
                BigDecimal.valueOf(2), BigDecimal.valueOf(8), 10_000_000L, false, "low");
        var service = buildService(mapper, repoIndexMapper, aiLedger, aiService, source, ownerAuth, jobStore,
                new TrendPeriodBoardProperties(true, 25, 60), aiDisabled);

        TrendPeriodBoardSyncVO res = service.manualSync(new TrendPeriodBoardSyncDTO("WEEKLY"), "owner-token");
        assertThat(res.outcome()).isEqualTo(TrendPeriodBoardSyncVO.OUTCOME_UNAVAILABLE);
        assertThat(res.message()).contains("尚缺 1 篇解读");
        verify(mapper, never()).updateBackfilledInsights(any());
    }

    private static TrendPeriodBoardService buildService(TrendPeriodBoardMapper mapper,
                                                        TrendRepoIndexMapper repoIndexMapper,
                                                        TrendAiLedger aiLedger,
                                                        TrendAiService aiService,
                                                        GithubTrendClient source,
                                                        TrendOwnerAuthorization ownerAuth,
                                                        TrendJobStore jobStore,
                                                        TrendPeriodBoardProperties props,
                                                        TrendAiProperties aiProps) {
        return new TrendPeriodBoardService(mapper, repoIndexMapper, aiLedger, aiService, CODEC, source,
                ownerAuth, jobStore, new TrendProperties(true, null), aiProps, props,
                TrendFixture.json(), noOpTxManager(), Clock.fixed(MON_0705_BJT, ZoneOffset.UTC));
    }

    private static PlatformTransactionManager noOpTxManager() {
        return new PlatformTransactionManager() {
            @Override public TransactionStatus getTransaction(TransactionDefinition definition) { return new SimpleTransactionStatus(); }
            @Override public void commit(TransactionStatus status) { }
            @Override public void rollback(TransactionStatus status) { }
        };
    }

    private static TrendAiProperties readyAiProps() {
        return new TrendAiProperties(true, "fake-key-for-unit-test", "deepseek-flash",
                BigDecimal.valueOf(2), BigDecimal.valueOf(8), 10_000_000L, false, "low");
    }

    private static User ownerUser() {
        User user = new User();
        user.setId(1L);
        user.setUsername("owner");
        user.setRole(UserRoleEnum.OWNER);
        return user;
    }

    private static TrendProjectVO rawProject(int rank, String id, String fullName, long starsAdded) {
        return new TrendProjectVO(rank, id, fullName, "https://github.com/" + fullName,
                "Description for " + fullName, "Rust", 5000L, starsAdded, 200L,
                null, null, "UNKNOWN", "INSUFFICIENT_EVIDENCE", "UNAVAILABLE", "UNAVAILABLE", "NOT_ANALYZED");
    }

    private static TrendRepoCatalogRecord catalogRow(String key, String repoId, String fullName, LocalDate latestDate) {
        return new TrendRepoCatalogRecord(key, repoId, fullName, "https://github.com/" + fullName,
                latestDate.minusDays(1), latestDate, 2, 1, 1, 5000L, 600L, 400L, "Rust", "DEVTOOLS",
                true, false, "测试定位", "desc", LocalDateTime.ofInstant(MON_0705_BJT, ZoneOffset.UTC));
    }

    private static TrendInsightVO sampleInsight(String definition) {
        return new TrendInsightVO("DEVTOOLS", definition, "解决开发流程效率痛点。", "对比同类更轻量。",
                List.of("零依赖单文件"), List.of("仅支持 Linux"), List.of("生态较早期"),
                "终端效率工具持续活跃", "英文简介译文", MON_0705_BJT, "a".repeat(40), "deepseek-flash", TrendInsightCodec.RULE);
    }
}
