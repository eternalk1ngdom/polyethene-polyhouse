package com.polyethene.polyhouse.trend;

import com.polyethene.polyhouse.common.constant.ErrorCode;
import com.polyethene.polyhouse.common.exception.BusinessException;
import com.polyethene.polyhouse.config.TrendProperties;
import com.polyethene.polyhouse.mapper.TrendMapper;
import com.polyethene.polyhouse.model.dto.TrendBriefingGenerateDTO;
import com.polyethene.polyhouse.model.dto.TrendBriefingQueryDTO;
import com.polyethene.polyhouse.model.dto.TrendPeriodsQueryDTO;
import com.polyethene.polyhouse.model.dto.TrendReportQueryDTO;
import com.polyethene.polyhouse.model.dto.TrendWindowQueryDTO;
import com.polyethene.polyhouse.model.entity.TrendBriefingRecord;
import com.polyethene.polyhouse.model.entity.TrendBriefingRequest;
import com.polyethene.polyhouse.model.entity.TrendCollection;
import com.polyethene.polyhouse.model.entity.TrendPeriodBounds;
import com.polyethene.polyhouse.model.entity.TrendReportRecord;
import com.polyethene.polyhouse.model.vo.TrendInsightVO;
import com.polyethene.polyhouse.model.vo.TrendProjectVO;
import com.polyethene.polyhouse.model.vo.TrendReportVO;
import com.polyethene.polyhouse.service.TrendArchiveService;
import com.polyethene.polyhouse.service.TrendBriefingLedger;
import com.polyethene.polyhouse.service.TrendBriefingService;
import com.polyethene.polyhouse.service.TrendReportService;
import com.polyethene.polyhouse.service.trend.DeepSeekGateway;
import com.polyethene.polyhouse.service.trend.GithubTrendingParser;
import com.polyethene.polyhouse.service.trend.TrendBriefingCodec;
import com.polyethene.polyhouse.service.trend.TrendBriefingInputBuilder;
import com.polyethene.polyhouse.service.trend.TrendInsightCodec;
import com.polyethene.polyhouse.service.trend.TrendMemoryCache;
import com.polyethene.polyhouse.service.trend.TrendOwnerAuthorization;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 验证星潮进程内有界热点缓存：LRU 容量上限、分级 TTL 差一边界、
 * 异常/降级绝不入缓存，以及发布新日报/新简报后的主动失效闭环。
 */
class TrendHotCacheTest {
    private static final Instant START = Instant.parse("2026-11-23T02:00:00Z");

    @Test
    void boundedMemoryCacheEnforcesLruEvictionTtlBoundaryAndEpochInvalidation() {
        var now = new AtomicReference<>(START);
        var cache = new TrendMemoryCache<String, String>(2, mutableClock(now));

        cache.put("a", "A", Duration.ofSeconds(60), 0);
        cache.put("b", "B", Duration.ofSeconds(60), 0);
        // 访问 a 刷新 LRU 顺位，此时写入 c 应淘汰最久未读的 b。
        assertThat(cache.get("a", 0)).isEqualTo("A");
        cache.put("c", "C", Duration.ofSeconds(60), 0);
        assertThat(cache.size()).isEqualTo(2);
        assertThat(cache.get("b", 0)).isNull();
        assertThat(cache.get("a", 0)).isEqualTo("A");
        assertThat(cache.get("c", 0)).isEqualTo("C");

        // 59 秒仍命中，满 60 秒精确过期。
        now.set(START.plusSeconds(59));
        assertThat(cache.get("a", 0)).isEqualTo("A");
        now.set(START.plusSeconds(60));
        assertThat(cache.get("a", 0)).isNull();

        // epoch 变化立刻逻辑失效。
        cache.put("d", "D", Duration.ofSeconds(60), 1);
        assertThat(cache.get("d", 1)).isEqualTo("D");
        assertThat(cache.get("d", 2)).isNull();
    }

    @Test
    void reportWindowAndPeriodsHitHotCacheAndEvictImmediatelyWhenArchivePublishes() throws Exception {
        var now = new AtomicReference<>(START);
        Clock clock = mutableClock(now);
        var mapper = mock(TrendMapper.class);
        var service = new TrendReportService(mapper, TrendFixture.json(), new TrendProperties(true, null), null, clock);

        var view = TrendFixture.report();
        LocalDate anchor = view.periodKey();
        var record = new TrendReportRecord(view.reportId(), anchor, null, TrendFixture.json().writeValueAsString(view));
        var header = new TrendReportRecord(view.reportId(), anchor, null, null);
        when(mapper.latest()).thenReturn(record);
        when(mapper.published(anchor)).thenReturn(record);
        when(mapper.latestHeader()).thenReturn(header);
        when(mapper.publishedHeader(anchor)).thenReturn(header);
        when(mapper.publishedRange(anchor.minusDays(7), anchor.minusDays(1))).thenReturn(List.of());
        when(mapper.publishedRange(anchor.minusDays(19), anchor)).thenReturn(List.of(record));
        when(mapper.periodBounds()).thenReturn(new TrendPeriodBounds(anchor.minusDays(3), anchor));
        when(mapper.periodDigests(null, 15))
                .thenReturn(List.of(new com.polyethene.polyhouse.model.entity.TrendPeriodDigest(anchor, null)));
        when(mapper.periodDigestsInMonth(anchor.withDayOfMonth(1), anchor.withDayOfMonth(anchor.lengthOfMonth())))
                .thenReturn(List.of(new com.polyethene.polyhouse.model.entity.TrendPeriodDigest(anchor, null)));

        // 1. report：最新一期命中 60s 热点缓存并顺手预热具体日期槽（5 分钟），零重复回源。
        assertThat(service.report(new TrendReportQueryDTO(null, null)).reportId()).isEqualTo(view.reportId());
        assertThat(service.report(new TrendReportQueryDTO(null, null)).reportId()).isEqualTo(view.reportId());
        assertThat(service.report(new TrendReportQueryDTO(null, anchor.toString())).reportId()).isEqualTo(view.reportId());
        verify(mapper, times(1)).latest();
        verify(mapper, times(0)).published(anchor);

        // 2. window：连续查询最新与指定锚点日均复用热点缓存。
        assertThat(service.window(new TrendWindowQueryDTO("DAILY", null, null)).anchorDate()).isEqualTo(anchor);
        assertThat(service.window(new TrendWindowQueryDTO("DAILY", null, null)).anchorDate()).isEqualTo(anchor);
        assertThat(service.window(new TrendWindowQueryDTO("DAILY", anchor.toString(), null)).anchorDate()).isEqualTo(anchor);
        verify(mapper, times(1)).latestHeader();
        verify(mapper, times(1)).publishedRange(anchor.minusDays(19), anchor);

        // 3. periods：分页与按月查询均命中 60s 热点缓存。
        assertThat(service.periods(new TrendPeriodsQueryDTO("DAILY", null, 14, null)).items()).containsExactly(anchor);
        assertThat(service.periods(new TrendPeriodsQueryDTO("DAILY", null, 14, null)).items()).containsExactly(anchor);
        String ym = anchor.toString().substring(0, 7);
        assertThat(service.periods(new TrendPeriodsQueryDTO("DAILY", null, null, ym)).items()).containsExactly(anchor);
        assertThat(service.periods(new TrendPeriodsQueryDTO("DAILY", null, null, ym)).items()).containsExactly(anchor);
        verify(mapper, times(1)).periodDigests(null, 15);
        verify(mapper, times(1)).periodDigestsInMonth(anchor.withDayOfMonth(1), anchor.withDayOfMonth(anchor.lengthOfMonth()));

        // 4. 59 秒内仍命中最新缓存；满 60 秒最新槽过期重查，而具体日期槽（5 分钟 TTL）依然命中。
        now.set(START.plusSeconds(59));
        service.report(new TrendReportQueryDTO(null, null));
        verify(mapper, times(1)).latest();

        now.set(START.plusSeconds(60));
        service.report(new TrendReportQueryDTO(null, anchor.toString()));
        verify(mapper, times(0)).published(anchor);
        service.report(new TrendReportQueryDTO(null, null));
        verify(mapper, times(2)).latest();

        // 5. TrendArchiveService 发布新日报后，必须立即主动失效全部热点缓存（无需等 TTL）。
        String pubId = UUID.randomUUID().toString();
        when(mapper.lockDay(any())).thenReturn(null);
        when(mapper.findVersion(pubId)).thenReturn(null);
        when(mapper.publish(any(), eq(pubId))).thenReturn(1);
        var archive = new TrendArchiveService(mapper, service, TrendFixture.json(), noOpTxManager(), clock);
        var project = new TrendProjectVO(
                1, "101", "sample/engine", "https://github.com/sample/engine",
                "desc", "Java", 1000L, 120L, 50L, "MIT", false,
                "SOFTWARE", "OK", "OK", "OK", "NOT_REQUIRED", null, null);
        archive.publish(pubId, new TrendCollection(now.get(), List.of(new TrendCollection.Project(project, null, ""))));

        service.report(new TrendReportQueryDTO(null, null));
        service.window(new TrendWindowQueryDTO("DAILY", null, null));
        service.periods(new TrendPeriodsQueryDTO("DAILY", null, 14, null));
        verify(mapper, times(3)).latest();
        verify(mapper, times(2)).latestHeader();
        verify(mapper, times(2)).periodDigests(null, 15);
    }

    @Test
    void errorsAndPresenceDegradationAreNeverCached() throws Exception {
        var now = new AtomicReference<>(START);
        var mapper = mock(TrendMapper.class);
        var service = new TrendReportService(mapper, TrendFixture.json(), new TrendProperties(true, null), null, mutableClock(now));

        // 404 不缓存：补齐数据后下次查询立即成功。
        when(mapper.latest()).thenReturn(null);
        assertThatThrownBy(() -> service.report(new TrendReportQueryDTO(null, null)))
                .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.NOT_FOUND));

        var view = TrendFixture.report();
        LocalDate anchor = view.periodKey();
        var record = new TrendReportRecord(view.reportId(), anchor, null, TrendFixture.json().writeValueAsString(view));
        when(mapper.latest()).thenReturn(record);
        // 首次前 7 日历史查询失败降级：返回主日报但不写入热点缓存，恢复后立刻拿到完整异动。
        when(mapper.publishedRange(anchor.minusDays(7), anchor.minusDays(1)))
                .thenThrow(new DataAccessResourceFailureException("temporary glitch"))
                .thenReturn(List.of());

        var degraded = service.report(new TrendReportQueryDTO(null, null));
        assertThat(degraded.presenceSummary()).isNull();
        service.report(new TrendReportQueryDTO(null, null));
        verify(mapper, times(3)).latest();
    }

    @Test
    void briefingQueryCachesAbsentAndReadyAndInvalidatesOnReportPublishOrBriefingGenerate() {
        var now = new AtomicReference<>(START);
        Clock clock = mutableClock(now);
        var mapper = mock(TrendMapper.class);
        var reports = new TrendReportService(mapper, TrendFixture.json(), new TrendProperties(true, null), null, clock);
        var ledger = mock(TrendBriefingLedger.class);
        var codec = new TrendBriefingCodec(TrendFixture.json());
        var gateway = mock(DeepSeekGateway.class);
        var owners = mock(TrendOwnerAuthorization.class);
        when(owners.lockSession("owner-token")).thenReturn(TrendFixture.owner());

        LocalDate anchor = LocalDate.of(2026, 11, 23);
        var snapshotReports = eligibleReports(anchor);
        var records = snapshotReports.stream().map(this::toRecord).toList();
        var header = new TrendReportRecord(snapshotReports.getFirst().reportId(), anchor, null, null);
        when(mapper.latestHeader()).thenReturn(header);
        when(mapper.publishedHeader(anchor)).thenReturn(header);
        when(mapper.publishedRange(anchor.minusDays(19), anchor)).thenReturn(records);

        var briefingService = new TrendBriefingService(reports, ledger, codec, gateway, owners,
                new TrendProperties(true, null), TrendAiFixture.settings(), clock, noOpTxManager());

        // 1. ABSENT 缓存 30 秒：29 秒内命中，满 30 秒过期重查。
        when(ledger.briefing(anchor)).thenReturn(null);
        assertThat(briefingService.query(new TrendBriefingQueryDTO(null)).status()).isEqualTo("ABSENT");
        now.set(START.plusSeconds(29));
        assertThat(briefingService.query(new TrendBriefingQueryDTO(null)).status()).isEqualTo("ABSENT");
        verify(ledger, times(1)).briefing(anchor);

        now.set(START.plusSeconds(30));
        assertThat(briefingService.query(new TrendBriefingQueryDTO(null)).status()).isEqualTo("ABSENT");
        verify(ledger, times(2)).briefing(anchor);

        // 2. 日报发布触发 reports.evictHotCache() 递增代数，简报缓存立刻逻辑失效。
        reports.evictHotCache();
        assertThat(briefingService.query(new TrendBriefingQueryDTO(null)).status()).isEqualTo("ABSENT");
        verify(ledger, times(3)).briefing(anchor);

        // 3. 屋主生成新简报落库后，精准主动失效当前锚点日与 LATEST，立刻读到 READY 无需等 30s。
        var input = TrendBriefingInputBuilder.build(anchor, snapshotReports);
        var readyJson = """
                {"headline":"开源工具与推理引擎成为近期热点","overview":"本期观察覆盖 3 天日榜并缺采 4 天，属于有限样本观察。已分类项目中代理编排与推理基础设施仓库在多日榜单中重复出现，整体仍处于持续演进阶段，需继续关注社区真实落地反馈。","themes":[{"title":"推理与代理工具集中出现","signalType":"CONCENTRATION","summary":"多个大模型辅助与推理框架在近期日榜集中登场，主要关注点偏向本地部署能力、插件化封装以及更低门槛的工程集成体验，不同方案在权限边界与性能表现上仍有明显分化。","evidenceRepos":["org/repo-1","org/repo-2"]},{"title":"多日复榜仓库维持高关注度","signalType":"RECURRING","summary":"核心开发工具连续多日停留在榜单中，反映开发者对离线配置校验、本地构建加速与日常提效工具的稳定需求，但在复杂企业级场景下的长期维护与生态适配仍待观察。","evidenceRepos":["org/repo-3","org/repo-4"]}],"watchouts":["当前样本覆盖天数有限，分类占比仅供阶段性参考。"]}
                """;
        var saved = new TrendBriefingRecord(anchor, anchor.minusDays(2), anchor, 3, "LIMITED",
                input.sourceFingerprint(), TrendAiFixture.settings().model(), TrendBriefingCodec.RULE,
                null, readyJson, LocalDateTime.ofInstant(now.get(), ZoneOffset.UTC));
        when(ledger.reserve(anyString(), eq(anchor), eq(input.sourceFingerprint()), anyInt(), anyInt(), isNull()))
                .thenAnswer(inv -> new TrendBriefingLedger.Decision("GRANTED",
                        new TrendBriefingRequest(inv.getArgument(0), "2026-11", anchor, input.sourceFingerprint(),
                                TrendAiFixture.settings().model(), TrendBriefingCodec.RULE, "RESERVED", 20_000L, null,
                                inv.getArgument(3), inv.getArgument(4), new BigDecimal("2"), new BigDecimal("8")),
                        null));
        doReturn(TrendAiFixture.reply(readyJson, 100, 80)).when(gateway).complete(any());
        when(ledger.briefing(anchor)).thenReturn(null).thenReturn(saved);

        var generated = briefingService.generate(new TrendBriefingGenerateDTO(null), "owner-token");
        assertThat(generated.outcome()).isEqualTo("GENERATED");

        // 立即查询应命中刚生成的 READY（不再返回之前的 ABSENT 缓存），且二次查询命中 READY 热点缓存。
        var afterGenerate = briefingService.query(new TrendBriefingQueryDTO(null));
        assertThat(afterGenerate.status()).isEqualTo("READY");
        assertThat(afterGenerate.headline()).isEqualTo("开源工具与推理引擎成为近期热点");
        var secondRead = briefingService.query(new TrendBriefingQueryDTO(anchor.toString()));
        assertThat(secondRead.status()).isEqualTo("READY");
        verify(ledger, times(6)).briefing(anchor);

        // 4. 并发读竞态保护：旧读在落库期间读到 ABSENT，写操作递增 briefingEpoch 后旧读不得把 ABSENT 回填进热缓存。
        briefingService.evictHotCache();
        when(ledger.briefing(anchor)).thenAnswer(invocation -> {
            // 模拟读取期间有另一次写操作完成了简报失效，日报 epoch 未变但简报代数已推进。
            briefingService.evictHotCache();
            return null;
        }).thenReturn(saved);
        assertThat(briefingService.query(new TrendBriefingQueryDTO(null)).status()).isEqualTo("ABSENT");
        assertThat(briefingService.query(new TrendBriefingQueryDTO(null)).status()).isEqualTo("READY");
    }

    private TrendReportRecord toRecord(TrendReportVO view) {
        try {
            return new TrendReportRecord(view.reportId(), view.periodKey(), null, TrendFixture.json().writeValueAsString(view));
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static List<TrendReportVO> eligibleReports(LocalDate anchor) {
        return List.of(
                dailyReport(anchor, 1, 5, 5),
                dailyReport(anchor.minusDays(1), 1, 5, 6),
                dailyReport(anchor.minusDays(2), 1, 5, 7));
    }

    private static TrendReportVO dailyReport(LocalDate date, int startIdx, int count) {
        return dailyReport(date, startIdx, count, startIdx + count - 1);
    }

    private static TrendReportVO dailyReport(LocalDate date, int startIdx, int count, int lastRepoIdx) {
        Instant captured = date.atStartOfDay().toInstant(ZoneOffset.UTC);
        var items = java.util.stream.IntStream.range(0, count).mapToObj(i -> {
            int n = (i == count - 1) ? lastRepoIdx : (startIdx + i);
            var insight = new TrendInsightVO("AI_AGENT", "定义" + n, "痛点" + n, null,
                    List.of("亮点" + n), List.of(), List.of(), "风向信号" + n, "简明中文说明" + n,
                    captured, "a".repeat(40), TrendAiFixture.settings().model(), TrendInsightCodec.RULE);
            return new TrendProjectVO(i + 1, String.valueOf(100 + n), "org/repo-" + n,
                    "https://github.com/org/repo-" + n, "desc", "Python", 1000L + n, 100L + n + date.getDayOfMonth(),
                    50L, "MIT", false, "CODE_PROJECT", "HAS_LANGUAGE", "AVAILABLE", "AVAILABLE",
                    "ANALYZED", insight);
        }).toList();
        return new TrendReportVO(UUID.randomUUID().toString(), "DAILY", date, captured, captured,
                GithubTrendingParser.SOURCE, true, items);
    }

    private static Clock mutableClock(AtomicReference<Instant> ref) {
        return new Clock() {
            @Override public ZoneId getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(ZoneId zone) { return this; }
            @Override public Instant instant() { return ref.get(); }
        };
    }

    private static PlatformTransactionManager noOpTxManager() {
        return new PlatformTransactionManager() {
            @Override public TransactionStatus getTransaction(TransactionDefinition definition) { return new SimpleTransactionStatus(); }
            @Override public void commit(TransactionStatus status) { }
            @Override public void rollback(TransactionStatus status) { }
        };
    }
}
