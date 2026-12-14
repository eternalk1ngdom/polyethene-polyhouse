package com.polyethene.polyhouse.trend;

import com.polyethene.polyhouse.common.constant.ErrorCode;
import com.polyethene.polyhouse.common.constant.UserRoleEnum;
import com.polyethene.polyhouse.common.exception.BusinessException;
import com.polyethene.polyhouse.model.entity.TrendCollection;
import com.polyethene.polyhouse.service.TrendJobRunner;
import com.polyethene.polyhouse.service.TrendAnnualService;
import com.polyethene.polyhouse.service.TrendArchiveService;
import com.polyethene.polyhouse.service.TrendBriefingService;
import com.polyethene.polyhouse.service.TrendModerationService;
import com.polyethene.polyhouse.service.TrendPeriodBoardService;
import com.polyethene.polyhouse.service.TrendReportService;
import com.polyethene.polyhouse.service.trend.DeepSeekGateway;
import com.polyethene.polyhouse.service.trend.GithubTrendClient;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** 真实Controller/JWT/Redis/MySQL/执行线程闭环，仅GitHub和AI边界使用假响应，不产生外部费用。 */
@EnabledIfSystemProperty(named = "polyhouse.trend.http", matches = "true")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class TrendHttpAcceptanceTest extends TrendHttpAcceptanceSupport {
    private static TrendAcceptanceSandbox sandbox;
    @Autowired private TrendJobRunner runner;
    @Autowired private TrendArchiveService archive;
    @Autowired private TrendReportService reportService;
    @Autowired private TrendBriefingService briefingService;
    @Autowired private TrendPeriodBoardService periodBoardService;
    @Autowired private TrendAnnualService annualService;
    @Autowired private TrendModerationService moderationService;
    @MockBean private GithubTrendClient source;
    @MockBean private DeepSeekGateway gateway;
    private final AtomicInteger collected = new AtomicInteger();
    private final AtomicBoolean fail = new AtomicBoolean();
    private CountDownLatch entered;
    private CountDownLatch release;

    @DynamicPropertySource static void properties(DynamicPropertyRegistry registry) throws Exception {
        sandbox = new TrendAcceptanceSandbox(false); sandbox.configure(registry);
    }

    @BeforeEach void prepareExternalFixtures() {
        reset(source, gateway);
        collected.set(0); fail.set(false); entered = new CountDownLatch(1); release = new CountDownLatch(0);
        when(source.collect(any(Runnable.class), anySet())).thenAnswer(invocation -> {
            Runnable guard = invocation.getArgument(0);
            guard.run(); collected.incrementAndGet(); entered.countDown();
            if (!release.await(15, TimeUnit.SECONDS)) throw new IllegalStateException("隔离来源等待超时");
            guard.run();
            if (fail.get()) throw new BusinessException(ErrorCode.SERVICE_UNAVAILABLE);
            // 使用随采集次数递增的固定基准时间，避免跨 UTC 零点导致同测例两次发布落到不同日期。
            return new TrendCollection(TrendAiFixture.NOW.plusSeconds(collected.get() * 60L),
                    List.of(TrendAiFixture.project(1, TrendAiFixture.SHA)));
        });
        when(gateway.complete(any())).thenReturn(TrendAiFixture.reply(TrendAiFixture.content(), 1000, 300));
    }

    @AfterEach void clearOnlyOurDatabaseAndRedis() throws Exception {
        release.countDown();
        long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        while (jdbc.queryForObject("SELECT COUNT(*) FROM tool_trend_job WHERE state IN ('QUEUED','RUNNING')", Integer.class) > 0
                && System.nanoTime() < deadline) Thread.sleep(100);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tool_trend_job WHERE state IN ('QUEUED','RUNNING')", Integer.class)).isZero();
        clearOwnedRedisKeys();
        jdbc.update("UPDATE tool_trend_job_slot SET active_id=NULL,last_accepted_at=NULL");
        // 仅清理本次随机库的固定表白名单，先删除外键引用；真实费用库不使用此夹具。
        for (String table : List.of("tool_trend_briefing_resolution", "tool_trend_briefing_request", "tool_trend_briefing",
                "tool_trend_schedule", "tool_trend_ai_resolution", "tool_trend_job", "tool_trend_daily",
                "tool_trend_report_version", "tool_trend_ai_request", "tool_trend_ai_repository", "tool_trend_ai_month",
                "sys_user_growth_reward", "sys_user")) jdbc.update("DELETE FROM " + table);
        // 清理进程内热点缓存，避免同容器前序测例残留的已发布日报/简报污染后序空库测例。
        reportService.evictHotCache();
        briefingService.evictHotCache();
        periodBoardService.evictHotCache();
        annualService.evictHotCache();
        moderationService.evictBlockedCache();
    }

    @AfterAll void dropRandomDatabase() throws Exception {
        if (runner != null) runner.close();
        if (sandbox != null) sandbox.close();
    }

    @Test void anonymousReadsAndAllNonOwnerRolesCannotTriggerOrInspectPaidWork() throws Exception {
        assertThat(call("GET", "/api/trend/periods", null, null).statusCode()).isEqualTo(200);
        assertThat(call("GET", "/api/trend/report", null, null).statusCode()).isEqualTo(404);
        assertThat(call("GET", "/api/trend/window", null, null).statusCode()).isEqualTo(404);
        assertThat(call("GET", "/api/trend/briefing", null, null).statusCode()).isEqualTo(404);
        assertThat(call("POST", "/api/manage/trend/jobs", null, Map.of("requestId", UUID.randomUUID().toString())).statusCode()).isEqualTo(401);
        assertThat(call("POST", "/api/manage/trend/briefings", null, Map.of()).statusCode()).isEqualTo(401);
        for (var role : List.of(UserRoleEnum.USER, UserRoleEnum.ADMIN, UserRoleEnum.INSIDER)) {
            String token = login(actor(role, false));
            assertThat(call("POST", "/api/manage/trend/jobs", token, Map.of("requestId", UUID.randomUUID().toString())).statusCode()).isEqualTo(403);
            assertThat(call("POST", "/api/manage/trend/briefings", token, Map.of()).statusCode()).isEqualTo(403);
            assertThat(call("GET", "/api/manage/trend/fees", token, null).statusCode()).isEqualTo(403);
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tool_trend_job", Integer.class)).isZero();
        verifyNoInteractions(source, gateway);
    }

    @Test void acceptedReplayBusyPublishFeesAndRealContentCacheFormOneHttpFlow() throws Exception {
        String token = login(actor(UserRoleEnum.OWNER, false));
        release = new CountDownLatch(1);
        String id = submit(token);
        assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
        var replay = call("POST", "/api/manage/trend/jobs", token, Map.of("requestId", id));
        assertThat(data(replay).path("replayed").asBoolean()).isTrue();
        var busy = call("POST", "/api/manage/trend/jobs", token, Map.of("requestId", UUID.randomUUID().toString()));
        assertThat(data(busy).path("accepted").asBoolean()).isFalse();
        assertThat(data(busy).path("job").path("jobId").asText()).isEqualTo(id);
        release.countDown();
        assertThat(awaitTerminal(id)).isEqualTo("SUCCEEDED");
        var progress = call("GET", "/api/manage/trend/jobs?jobId=" + id, token, null);
        assertThat(progress.statusCode()).isEqualTo(200);
        assertThat(data(progress).path("state").asText()).isEqualTo("SUCCEEDED");
        assertThat(progress.headers().firstValue("Cache-Control")).contains("no-store");
        var report = call("GET", "/api/trend/report", null, null);
        assertThat(report.statusCode()).isEqualTo(200);
        assertThat(data(report).path("insightComplete").asBoolean()).isTrue();
        assertThat(data(report).path("items").get(0).path("insightStatus").asText()).isEqualTo("ANALYZED");
        assertThat(data(report).path("items").get(0).has("risingStar")).isTrue();
        assertThat(report.body()).doesNotContain(TrendAiFixture.KEY, "readmeText", "credentialVersion", "passwordHash");
        // 未迁移 005 时历史轨迹接口优雅降级为 INDEX_UNAVAILABLE 且严守 no-store，不报 500。
        var unmigratedHistory = call("GET", "/api/trend/repo/history?fullName=sample/engine", null, null);
        assertThat(unmigratedHistory.statusCode()).isEqualTo(200);
        assertThat(unmigratedHistory.headers().firstValue("Cache-Control")).contains("no-store");
        assertThat(data(unmigratedHistory).path("status").asText()).isEqualTo("INDEX_UNAVAILABLE");
        var badHistory = call("GET", "/api/trend/repo/history?fullName=bad", null, null);
        assertThat(badHistory.statusCode()).isEqualTo(400);
        assertThat(badHistory.headers().firstValue("Cache-Control")).contains("no-store");
        var window = call("GET", "/api/trend/window", null, null);
        assertThat(window.statusCode()).isEqualTo(200);
        assertThat(window.headers().firstValue("Cache-Control")).contains("max-age=60, public");
        assertThat(data(window).path("windowDays").asInt()).isEqualTo(7);
        assertThat(data(window).path("coveredDays").asInt()).isEqualTo(1);
        assertThat(data(window).path("windowSummary").path("radar3ReadyCount").asInt()).isEqualTo(1);
        assertThat(redis.opsForHash().get(CACHE_KEY, "id")).isEqualTo(data(report).path("reportId").asText());
        assertThat(redis.getExpire(CACHE_KEY)).isBetween(1L, 900L);
        var fees = call("GET", "/api/manage/trend/fees", token, null);
        assertThat(fees.statusCode()).isEqualTo(200);
        assertThat(data(fees).path("accountedMicros").asLong()).isPositive();
        assertThat(data(fees).path("heldMicros").asLong()).isZero();
        assertThat(data(fees).path("pending").isEmpty()).isTrue();
        assertThat(collected.get()).isEqualTo(1); verify(gateway, times(1)).complete(any());
    }

    @Test void longEditionSurvivesRealRedisCorruptionAndAnonymousReadBack() throws Exception {
        String id = UUID.randomUUID().toString();
        archive.publish(id, TrendAiFixture.longEdition());
        var first = data(call("GET", "/api/trend/report", null, null));
        assertThat(first.path("items").size()).isEqualTo(25);
        assertThat(redis.opsForHash().get(CACHE_KEY, "id")).isEqualTo(id);
        redis.opsForHash().put(CACHE_KEY, "payload", "{");
        // 清空进程内热点缓存，确保本次请求穿透至被污染的 Redis 以验证回源修复防线。
        reportService.evictHotCache();
        assertThat(data(call("GET", "/api/trend/report", null, null))).isEqualTo(first);
        assertThat(redis.opsForHash().get(CACHE_KEY, "payload").toString()).contains(id);
        verifyNoInteractions(source, gateway);
    }

    @Test void sameReadmeReusesInsightNewVersionPublishesAndFailedUpdateKeepsOldReport() throws Exception {
        String token = login(actor(UserRoleEnum.OWNER, false));
        assertThat(awaitTerminal(submit(token))).isEqualTo("SUCCEEDED");
        String first = data(call("GET", "/api/trend/report", null, null)).path("reportId").asText();
        expireCooldown(); assertThat(awaitTerminal(submit(token))).isEqualTo("SUCCEEDED");
        var latest = data(call("GET", "/api/trend/report", null, null));
        assertThat(latest.path("reportId").asText()).isNotEqualTo(first);
        assertThat(latest.path("items").get(0).path("insightStatus").asText()).isEqualTo("REUSED");
        var older = data(call("GET", "/api/manage/trend/jobs?jobId=" + first, token, null)).path("summary");
        var newer = data(call("GET", "/api/manage/trend/jobs?jobId=" + latest.path("reportId").asText(), token, null)).path("summary");
        assertThat(older.path("generated").intValue()).isOne();
        assertThat(older.path("reused").intValue()).isZero();
        assertThat(newer.path("reused").intValue()).isOne();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tool_trend_report_version", Integer.class)).isEqualTo(2);
        fail.set(true); expireCooldown(); assertThat(awaitTerminal(submit(token))).isEqualTo("FAILED");
        assertThat(data(call("GET", "/api/trend/report", null, null)).path("reportId").asText()).isEqualTo(latest.path("reportId").asText());
        verify(gateway, times(1)).complete(any());
    }

    @Test void credentialRevocationDuringCollectionPreventsAiAndPublishing() throws Exception {
        long owner = actor(UserRoleEnum.OWNER, false);
        String token = login(owner);
        release = new CountDownLatch(1); String id = submit(token);
        assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
        jdbc.update("UPDATE sys_user SET credential_version=credential_version+1 WHERE id=?", owner);
        release.countDown(); assertThat(awaitTerminal(id)).isEqualTo("INTERRUPTED");
        assertThat(call("GET", "/api/manage/trend/jobs?jobId=" + id, token, null).statusCode()).isEqualTo(401);
        assertThat(call("GET", "/api/trend/report", null, null).statusCode()).isEqualTo(404);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tool_trend_ai_request", Integer.class)).isZero();
        verifyNoInteractions(gateway);
    }

    @Test void initialPasswordLogoutAndLatestRoleAreCheckedWithRealSessions() throws Exception {
        long owner = actor(UserRoleEnum.OWNER, true);
        String temporary = login(owner);
        assertThat(call("POST", "/api/manage/trend/jobs", temporary, Map.of("requestId", UUID.randomUUID().toString())).statusCode()).isEqualTo(403);
        jdbc.update("UPDATE sys_user SET password_change_required=0 WHERE id=?", owner);
        String token = login(owner);
        jdbc.update("UPDATE sys_user SET role=? WHERE id=?", UserRoleEnum.ADMIN.getCode(), owner);
        assertThat(call("POST", "/api/manage/trend/jobs", token, Map.of("requestId", UUID.randomUUID().toString())).statusCode()).isEqualTo(403);
        jdbc.update("UPDATE sys_user SET role=? WHERE id=?", UserRoleEnum.OWNER.getCode(), owner);
        assertThat(call("POST", "/api/auth/logout", token, Map.of("token", token)).statusCode()).isEqualTo(200);
        assertThat(call("GET", "/api/manage/trend/fees", token, null).statusCode()).isEqualTo(401);
        verifyNoInteractions(source, gateway);
    }

    @Test void unknownAiChargeStaysHeldAndPublicBaseReportDoesNotClaimAnalysis() throws Exception {
        when(gateway.complete(any())).thenThrow(new BusinessException(ErrorCode.SERVICE_UNAVAILABLE));
        String token = login(actor(UserRoleEnum.OWNER, false));
        assertThat(awaitTerminal(submit(token))).isEqualTo("PARTIAL");
        var report = data(call("GET", "/api/trend/report", null, null));
        assertThat(report.path("insightComplete").asBoolean()).isFalse();
        assertThat(report.path("items").get(0).path("insight").isNull()).isTrue();
        var fees = data(call("GET", "/api/manage/trend/fees", token, null));
        assertThat(fees.path("heldMicros").asLong()).isPositive();
        assertThat(fees.path("pending").size()).isEqualTo(1);
        assertThat(fees.path("pending").get(0).path("state").asText()).isEqualTo("UNKNOWN");
        verify(gateway, times(1)).complete(any());
    }

    @Test void windowBriefingHttpFlowCoversAbsentGenerateReuseAndFees() throws Exception {
        var now = Instant.parse("2026-11-23T02:00:00Z");
        archive.publish(UUID.randomUUID().toString(), new TrendCollection(now.minusSeconds(2 * 86400L), List.of(
                briefingProject(1, "301", "acme/alpha", "AI_AGENT", 320L, "本地代理编排趋于插件化", now),
                briefingProject(2, "302", "acme/beta", "AI_AGENT", 260L, "终端编码助手接入统一协议", now))));
        archive.publish(UUID.randomUUID().toString(), new TrendCollection(now.minusSeconds(86400L), List.of(
                briefingProject(1, "303", "acme/gamma", "DEVTOOLS", 220L, "配置校验前移到提交前", now),
                briefingProject(2, "304", "acme/delta", "DEVTOOLS", 190L, "声明式规则校验普及", now))));
        archive.publish(UUID.randomUUID().toString(), new TrendCollection(now, List.of(
                briefingProject(1, "305", "acme/epsilon", "AI_INFRA", 280L, "本地推理服务向单文件收敛", now),
                briefingProject(2, "301", "acme/alpha", "AI_AGENT", 350L, "本地代理编排趋于插件化", now))));

        // 匿名只读：有日报无简报返回 200 + status=ABSENT，绝不触发模型。
        var absent = call("GET", "/api/trend/briefing", null, null);
        assertThat(absent.statusCode()).isEqualTo(200);
        assertThat(data(absent).path("status").asText()).isEqualTo("ABSENT");
        assertThat(data(absent).path("eligible").asBoolean()).isTrue();
        assertThat(data(absent).path("currentCoveredDays").asInt()).isEqualTo(3);
        assertThat(data(absent).path("radar3ReadyCount").asInt()).isEqualTo(5);
        verifyNoInteractions(gateway);

        String briefingJson = """
                {"headline":"本地代理编排与离线配置校验成为本周集中方向","overview":"本期观察覆盖 3 天日榜并缺采 4 天，属于有限样本观察。已分类项目中代理工具与开发辅助占比居前，整体仍偏早期形态，需继续观察团队真实落地反馈。","themes":[{"title":"终端编码助手的插件化封装","signalType":"CONCENTRATION","summary":"多款上榜仓库把大模型编码能力收进本地 CLI（命令行工具），通过统一配置接入代码搜索与补丁生成。不同项目在权限隔离与上下文裁剪上路径分化，大规模仓库的稳定性尚缺公开压测。","evidenceRepos":["acme/alpha","acme/beta"]},{"title":"提交前离线配置校验工具回暖","signalType":"RECURRING","summary":"围绕微服务配置与流水线检查的工具连续上榜，共同目标是在提交代码前暴露格式与字段错误，减少等待远程构建的耗时。各方案在规则声明方式上有所差异，但对复杂业务语义覆盖有限。","evidenceRepos":["acme/gamma","acme/delta"]}],"watchouts":["本期仅覆盖 3 天日榜，属于有限样本，分类占比不宜直接等同全周趋势。"]}
                """.strip();
        when(gateway.complete(any())).thenReturn(TrendAiFixture.reply(briefingJson, 1200, 400));

        // 屋主首次触发生成成功并扣费；再次触发同指纹零费用复用。
        String ownerToken = login(actor(UserRoleEnum.OWNER, false));
        var generated = call("POST", "/api/manage/trend/briefings", ownerToken, Map.of());
        assertThat(generated.statusCode()).isEqualTo(200);
        assertThat(generated.headers().firstValue("Cache-Control")).contains("no-store");
        assertThat(data(generated).path("outcome").asText()).isEqualTo("GENERATED");
        assertThat(data(generated).path("charged").asBoolean()).isTrue();
        assertThat(data(generated).path("briefing").path("status").asText()).isEqualTo("READY");
        assertThat(data(generated).path("briefing").path("stale").asBoolean()).isFalse();

        var reused = call("POST", "/api/manage/trend/briefings", ownerToken, Map.of());
        assertThat(reused.statusCode()).isEqualTo(200);
        assertThat(data(reused).path("outcome").asText()).isEqualTo("REUSED");
        assertThat(data(reused).path("charged").asBoolean()).isFalse();
        verify(gateway, times(1)).complete(any());

        // 匿名读者可读到 READY 简报与可点击证据仓，费用面板同步反映已结算金额。
        var ready = call("GET", "/api/trend/briefing", null, null);
        assertThat(ready.statusCode()).isEqualTo(200);
        assertThat(data(ready).path("status").asText()).isEqualTo("READY");
        assertThat(data(ready).path("themes").get(0).path("evidenceRepos").get(0).path("inAnchorDay").asBoolean()).isTrue();
        var feeView = data(call("GET", "/api/manage/trend/fees", ownerToken, null));
        assertThat(feeView.path("accountedMicros").asLong()).isEqualTo(1200L * 2 + 400L * 8);
    }

    @Test void repoHistoryServesReadyTrajectoryAndRisingStarOverHttpAfter005Migration() throws Exception {
        boolean migrated = false;
        try {
            try (var connection = java.util.Objects.requireNonNull(jdbc.getDataSource()).getConnection()) {
                TrendSchemaFixture.applyRepoIndexUpgrade(connection);
                migrated = true;
            }
            Instant day1 = Instant.parse("2026-12-01T02:00:00Z");
            Instant day2 = Instant.parse("2026-12-02T02:00:00Z");
            archive.publish(UUID.randomUUID().toString(), new TrendCollection(day1, List.of(
                    briefingProject(1, "9000", "acme/anchor-lib", "AI_INFRA", 100L, "稳健基座", day1),
                    briefingProject(2, "9001", "acme/rising-cli", "DEVTOOLS", 220L, "早期起势", day1))));
            archive.publish(UUID.randomUUID().toString(), new TrendCollection(day2, List.of(
                    briefingProject(1, "9001", "acme/rising-cli", "DEVTOOLS", 380L, "持续飙升", day2))));

            var daily = call("GET", "/api/trend/report?periodKey=2026-12-02", null, null);
            assertThat(daily.statusCode()).isEqualTo(200);
            assertThat(data(daily).path("items").get(0).path("risingStar").asBoolean()).isTrue();

            var history = call("GET", "/api/trend/repo/history?fullName=acme/rising-cli&repositoryId=9001", null, null);
            assertThat(history.statusCode()).isEqualTo(200);
            assertThat(history.headers().firstValue("Cache-Control")).contains("max-age=300, public");
            var body = data(history);
            assertThat(body.path("status").asText()).isEqualTo("READY");
            assertThat(body.path("effectiveDays").asInt()).isEqualTo(2);
            assertThat(body.path("bestRank").asInt()).isEqualTo(1);
            assertThat(body.path("peakStarsAdded").asLong()).isEqualTo(380L);
            assertThat(body.path("risingStar").asBoolean()).isTrue();
            assertThat(body.path("appearances").size()).isEqualTo(2);
            assertThat(body.path("appearances").get(0).path("periodDate").asText()).isEqualTo("2026-12-01");
            assertThat(body.path("appearances").get(1).path("rankNum").asInt()).isEqualTo(1);

            // 验证全站开源资料库检索：关键词命中、SQL 通配符 % 转义防误匹配、专题+潜力+白名单排序筛选与非法排序 400 拦截。
            var searchAll = call("GET", "/api/trend/archive/search?sort=days", null, null);
            assertThat(searchAll.statusCode()).isEqualTo(200);
            assertThat(searchAll.headers().firstValue("Cache-Control")).contains("max-age=60, public");
            assertThat(data(searchAll).path("catalogTotal").asLong()).isEqualTo(2L);
            assertThat(data(searchAll).path("items").get(0).path("fullName").asText()).isEqualTo("acme/rising-cli");

            var searchWildcard = call("GET", "/api/trend/archive/search?q=%25", null, null);
            assertThat(searchWildcard.statusCode()).isEqualTo(200);
            assertThat(data(searchWildcard).path("matchedTotal").asLong()).isZero();

            var searchFiltered = call("GET", "/api/trend/archive/search?q=rising&cat=DEVTOOLS&risingOnly=true&sort=peak_stars", null, null);
            assertThat(searchFiltered.statusCode()).isEqualTo(200);
            assertThat(data(searchFiltered).path("matchedTotal").asLong()).isEqualTo(1L);
            assertThat(data(searchFiltered).path("items").get(0).path("risingStar").asBoolean()).isTrue();

            var badSort = call("GET", "/api/trend/archive/search?sort=hacked", null, null);
            assertThat(badSort.statusCode()).isEqualTo(400);
            assertThat(badSort.headers().firstValue("Cache-Control")).contains("no-store");

            // 验证 30 日多周期风向直读 005 派生轻表：返回 windowDays=30、渐进有效天数、零跨月环比与公共缓存，非法 days 返 400 + no-store。
            var monthWindow = call("GET", "/api/trend/window?days=30", null, null);
            assertThat(monthWindow.statusCode()).isEqualTo(200);
            assertThat(monthWindow.headers().firstValue("Cache-Control")).contains("max-age=60, public");
            var monthBody = data(monthWindow);
            assertThat(monthBody.path("windowDays").asInt()).isEqualTo(30);
            assertThat(monthBody.path("effectiveDays").asInt()).isEqualTo(2);
            assertThat(monthBody.has("previousComparison")).isFalse();
            assertThat(monthBody.path("windowSummary").path("uniqueRepoCount").asInt()).isEqualTo(2);

            var badDays = call("GET", "/api/trend/window?days=14", null, null);
            assertThat(badDays.statusCode()).isEqualTo(400);
            assertThat(badDays.headers().firstValue("Cache-Control")).contains("no-store");

            // 验证跳冻榜 RSS 2.0 订阅源：Content-Type、300s 公共缓存、条目指向配置公网基准地址且非法 cat 返 400 + no-store。
            var rssResp = call("GET", "/api/trend/rss.xml", null, null);
            assertThat(rssResp.statusCode()).isEqualTo(200);
            assertThat(rssResp.headers().firstValue("Content-Type").orElse("")).contains("application/rss+xml");
            assertThat(rssResp.headers().firstValue("Cache-Control")).contains("max-age=300, public");
            assertThat(rssResp.body()).contains("<rss version=\"2.0\">");
            assertThat(rssResp.body()).contains("https://eternalk1ngdom.github.io/polyethene-polyhouse/#/trend/2026-12-02/acme/rising-cli");
            assertThat(rssResp.body()).doesNotContain("127.0.0.1");

            var badRss = call("GET", "/api/trend/rss.xml?cat=HACKED", null, null);
            assertThat(badRss.statusCode()).isEqualTo(400);
            assertThat(badRss.headers().firstValue("Cache-Control")).contains("no-store");

            // 验证自有「年度风向（年榜）」基于 005 派生轻表零费用聚合：READY + 300s 公共缓存 + 常青/黑马榜，非法年份返 400 + no-store。
            var annualResp = call("GET", "/api/trend/annual?year=2026", null, null);
            assertThat(annualResp.statusCode()).isEqualTo(200);
            assertThat(annualResp.headers().firstValue("Cache-Control")).contains("max-age=300, public");
            var annualBody = data(annualResp);
            assertThat(annualBody.path("status").asText()).isEqualTo("READY");
            assertThat(annualBody.path("year").asInt()).isEqualTo(2026);
            assertThat(annualBody.path("effectiveDays").asInt()).isEqualTo(2);
            assertThat(annualBody.path("uniqueRepoCount").asInt()).isEqualTo(2);
            assertThat(annualBody.path("evergreenRepos").get(0).path("fullName").asText()).isEqualTo("acme/rising-cli");

            var badAnnualYear = call("GET", "/api/trend/annual?year=1999", null, null);
            assertThat(badAnnualYear.statusCode()).isEqualTo(400);
            assertThat(badAnnualYear.headers().firstValue("Cache-Control")).contains("no-store");
        } finally {
            if (migrated) {
                jdbc.execute("DROP TABLE IF EXISTS tool_trend_repo_appearance");
                jdbc.execute("DROP TABLE IF EXISTS tool_trend_repo_catalog");
            }
        }
    }

    @Test void periodBoardHttpFlowCoversUnmigratedDegradationSyncReuseCacheAndAuth() throws Exception {
        // 1. 未迁 006 时公开接口返回 200 + BOARD_UNAVAILABLE + no-store，绝不返回 500。
        var unmigratedResp = call("GET", "/api/trend/period-board?boardType=WEEKLY", null, null);
        assertThat(unmigratedResp.statusCode()).isEqualTo(200);
        assertThat(unmigratedResp.headers().firstValue("Cache-Control")).contains("no-store");
        assertThat(data(unmigratedResp).path("status").asText()).isEqualTo("BOARD_UNAVAILABLE");

        // 非法周期类型和混传期号一律 400 + no-store。
        var badType = call("GET", "/api/trend/period-board?boardType=YEARLY", null, null);
        assertThat(badType.statusCode()).isEqualTo(400);
        assertThat(badType.headers().firstValue("Cache-Control")).contains("no-store");
        var badCross = call("GET", "/api/trend/period-board?boardType=WEEKLY&periodKey=2026-12", null, null);
        assertThat(badCross.statusCode()).isEqualTo(400);
        assertThat(badCross.headers().firstValue("Cache-Control")).contains("no-store");

        boolean migrated = false;
        try {
            try (var connection = java.util.Objects.requireNonNull(jdbc.getDataSource()).getConnection()) {
                TrendSchemaFixture.applyPeriodBoardUpgrade(connection);
                migrated = true;
            }
            // 2. 迁移后空表返回 200 + EMPTY + no-store。
            var emptyResp = call("GET", "/api/trend/period-board?boardType=WEEKLY", null, null);
            assertThat(emptyResp.statusCode()).isEqualTo(200);
            assertThat(emptyResp.headers().firstValue("Cache-Control")).contains("no-store");
            assertThat(data(emptyResp).path("status").asText()).isEqualTo("EMPTY");

            // 3. 权限隔离：未登录 401、非 OWNER 403。
            assertThat(call("GET", "/api/manage/trend/period-boards/status", null, null).statusCode()).isEqualTo(401);
            String adminToken = login(actor(UserRoleEnum.ADMIN, false));
            assertThat(call("POST", "/api/manage/trend/period-boards/sync", adminToken, Map.of("boardType", "WEEKLY"))
                    .statusCode()).isEqualTo(403);

            // 4. 准备站内缓存（repo 7001 已有中文解读）与 1 个慢热新面孔（repo 7002），验证第 1 层 0 API 复用 + 第 2 层新补并入库 10 元账本。
            var insightCodec = new com.polyethene.polyhouse.service.trend.TrendInsightCodec(new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules());
            var existingInsight = new com.polyethene.polyhouse.model.vo.TrendInsightVO(
                    "DEVTOOLS", "已有站内复用解读。", "痛点说明。", null,
                    List.of("零依赖"), List.of(), List.of(), "开发工具风向", "英文简介译文",
                    Instant.now().minusSeconds(3600), TrendAiFixture.SHA, "deepseek-flash",
                    com.polyethene.polyhouse.service.trend.TrendInsightCodec.RULE);
            jdbc.update("INSERT INTO tool_trend_ai_repository(repository_id, active_request, payload) VALUES (?, NULL, ?)",
                    7001L, insightCodec.encode(existingInsight));

            var cachedRaw = new com.polyethene.polyhouse.model.vo.TrendProjectVO(1, "7001", "acme/reused-weekly",
                    "https://github.com/acme/reused-weekly", "cached desc", "Go", 3200L, 1200L, 140L,
                    null, null, "UNKNOWN", "INSUFFICIENT_EVIDENCE", "UNAVAILABLE", "UNAVAILABLE", "NOT_ANALYZED");
            var freshRaw = new com.polyethene.polyhouse.model.vo.TrendProjectVO(2, "7002", "acme/slow-burn-weekly",
                    "https://github.com/acme/slow-burn-weekly", "slow burn desc", "Rust", 1800L, 950L, 60L,
                    null, null, "UNKNOWN", "INSUFFICIENT_EVIDENCE", "UNAVAILABLE", "UNAVAILABLE", "NOT_ANALYZED");
            when(source.fetchPeriodListing(eq(com.polyethene.polyhouse.service.trend.GithubTrendingParser.PeriodSince.WEEKLY), any()))
                    .thenReturn(new GithubTrendClient.PeriodListing(Instant.now(),
                            com.polyethene.polyhouse.service.trend.GithubTrendingParser.WEEKLY_SOURCE,
                            List.of(cachedRaw, freshRaw)));
            when(source.enrichSelectedProjects(anyList(), any(), any())).thenReturn(List.of(
                    new TrendCollection.Project(freshRaw, TrendAiFixture.SHA, "slow burn readme")));

            String ownerToken = login(actor(UserRoleEnum.OWNER, false));
            var statusBefore = call("GET", "/api/manage/trend/period-boards/status", ownerToken, null);
            assertThat(statusBefore.statusCode()).isEqualTo(200);
            assertThat(statusBefore.headers().firstValue("Cache-Control")).contains("no-store");
            assertThat(data(statusBefore).path("tableAvailable").asBoolean()).isTrue();
            assertThat(data(statusBefore).path("maxNewInsightsPerRun").asInt()).isEqualTo(25);

            var synced = call("POST", "/api/manage/trend/period-boards/sync", ownerToken, Map.of("boardType", "WEEKLY"));
            assertThat(synced.statusCode()).isEqualTo(200);
            assertThat(synced.headers().firstValue("Cache-Control")).contains("no-store");
            assertThat(data(synced).path("outcome").asText()).isEqualTo("PUBLISHED");
            assertThat(data(synced).path("summary").path("reusedInsightCount").asInt()).isEqualTo(1);
            assertThat(data(synced).path("summary").path("freshInsightCount").asInt()).isEqualTo(1);
            String periodKey = data(synced).path("summary").path("periodKey").asText();

            // 同周二次触发走幂等 ALREADY_EXISTS，零外网调用与零额外费用。
            var secondSync = call("POST", "/api/manage/trend/period-boards/sync", ownerToken, Map.of("boardType", "WEEKLY"));
            assertThat(secondSync.statusCode()).isEqualTo(200);
            assertThat(data(secondSync).path("outcome").asText()).isEqualTo("ALREADY_EXISTS");
            verify(source, times(1)).fetchPeriodListing(any(), any());
            verify(gateway, times(1)).complete(any());

            // 5. 匿名读最新周榜返 200 + READY + max-age=60, public；指定期号返 max-age=300, public。
            var latestResp = call("GET", "/api/trend/period-board?boardType=WEEKLY", null, null);
            assertThat(latestResp.statusCode()).isEqualTo(200);
            assertThat(latestResp.headers().firstValue("Cache-Control")).contains("max-age=60, public");
            var latestBody = data(latestResp);
            assertThat(latestBody.path("status").asText()).isEqualTo("READY");
            assertThat(latestBody.path("periodKey").asText()).isEqualTo(periodKey);
            assertThat(latestBody.path("availablePeriods").get(0).asText()).isEqualTo(periodKey);
            assertThat(latestBody.path("items").size()).isEqualTo(2);
            assertThat(latestBody.path("items").get(0).path("insightStatus").asText()).isEqualTo("REUSED");
            assertThat(latestBody.path("items").get(1).path("insightStatus").asText()).isEqualTo("ANALYZED");

            var specificResp = call("GET", "/api/trend/period-board?boardType=WEEKLY&periodKey=" + periodKey, null, null);
            assertThat(specificResp.statusCode()).isEqualTo(200);
            assertThat(specificResp.headers().firstValue("Cache-Control")).contains("max-age=300, public");

            // 6. 原位补齐缺稿真库闭环：向月榜预置 1 条缺解读快照（BRIEF_ONLY），调用同一 sync 接口走真实 UPDATE 补齐。
            String monthlyKey = com.polyethene.polyhouse.service.trend.TrendPeriodBoardKeys
                    .currentPeriodKey("MONTHLY", Instant.now());
            var missingMonthlyRaw = new com.polyethene.polyhouse.model.vo.TrendProjectVO(1, "7003", "acme/monthly-missing",
                    "https://github.com/acme/monthly-missing", "monthly missing desc", "Go", 3200L, 1400L, 90L,
                    null, null, "UNKNOWN", "INSUFFICIENT_EVIDENCE", "UNAVAILABLE", "UNAVAILABLE", "NOT_ANALYZED");
            String missingPayload = TrendFixture.json().writeValueAsString(List.of(
                    new com.polyethene.polyhouse.model.vo.TrendPeriodBoardItemVO(
                            1, "7003", "acme/monthly-missing", "https://github.com/acme/monthly-missing",
                            "monthly missing desc", "Go", 3200L, 1400L, 90L, false, null, "BRIEF_ONLY", null)));
            jdbc.update("""
                    INSERT INTO tool_trend_period_board (
                        board_type, period_key, captured_at, published_at, source_url,
                        item_count, reused_insight_count, fresh_insight_count, new_face_count, payload
                    ) VALUES ('MONTHLY', ?, UTC_TIMESTAMP(), UTC_TIMESTAMP(), 'https://github.com/trending?since=monthly',
                              1, 0, 0, 1, ?)
                    """, monthlyKey, missingPayload);
            when(source.enrichSelectedProjects(anyList(), any(), any())).thenReturn(List.of(
                    new TrendCollection.Project(missingMonthlyRaw, TrendAiFixture.SHA, "monthly missing readme")));

            var backfillResp = call("POST", "/api/manage/trend/period-boards/sync", ownerToken, Map.of("boardType", "MONTHLY"));
            assertThat(backfillResp.statusCode()).isEqualTo(200);
            assertThat(data(backfillResp).path("outcome").asText()).isEqualTo("PUBLISHED");
            assertThat(data(backfillResp).path("summary").path("freshInsightCount").asInt()).isEqualTo(1);
            var monthlyAfter = call("GET", "/api/trend/period-board?boardType=MONTHLY", null, null);
            assertThat(monthlyAfter.statusCode()).isEqualTo(200);
            assertThat(data(monthlyAfter).path("items").get(0).path("insightStatus").asText()).isEqualTo("ANALYZED");
            assertThat(data(monthlyAfter).path("items").get(0).path("insight").path("definition").asText()).isNotBlank();
        } finally {
            periodBoardService.evictHotCache();
            if (migrated) {
                jdbc.execute("DROP TABLE IF EXISTS tool_trend_period_board");
            }
        }
    }

    @Test void moderationLifecycleCoversUnmigratedDegradeScanBlockFilterAndUnblockRecovery() throws Exception {
        String ownerToken = login(actor(UserRoleEnum.OWNER, false));
        String adminToken = login(actor(UserRoleEnum.ADMIN, false));

        // 1. 权限与安全负向：匿名 401、非 OWNER 403，且响应严守 no-store。
        assertThat(call("GET", "/api/manage/trend/moderation", null, null).statusCode()).isEqualTo(401);
        assertThat(call("GET", "/api/manage/trend/moderation", adminToken, null).statusCode()).isEqualTo(403);
        assertThat(call("POST", "/api/manage/trend/moderation/scan-existing", adminToken, Map.of()).statusCode()).isEqualTo(403);

        // 2. 旧库未迁 007 优雅降级：返回 200 + tableAvailable=false + no-store，零 500。
        var unmigratedList = call("GET", "/api/manage/trend/moderation", ownerToken, null);
        assertThat(unmigratedList.statusCode()).isEqualTo(200);
        assertThat(unmigratedList.headers().firstValue("Cache-Control")).contains("no-store");
        assertThat(data(unmigratedList).path("tableAvailable").asBoolean()).isFalse();

        boolean migrated005 = false;
        boolean migrated007 = false;
        try {
            // 3. 在随机隔离库上执行真实 005 + 007 纯增量迁移脚本。
            String sql005 = java.nio.file.Files.readString(java.nio.file.Path.of("sql/005_trend_repo_index.sql"));
            for (String stmt : sql005.split(";")) {
                String cleaned = stmt.replaceAll("(?m)^\\s*--.*$", "").trim();
                if (!cleaned.isEmpty()) jdbc.execute(cleaned);
            }
            migrated005 = true;
            String sql007 = java.nio.file.Files.readString(java.nio.file.Path.of("sql/007_trend_repo_moderation.sql"));
            for (String stmt : sql007.split(";")) {
                String cleaned = stmt.replaceAll("(?m)^\\s*--.*$", "").trim();
                if (!cleaned.isEmpty()) jdbc.execute(cleaned);
            }
            migrated007 = true;

            // 4. 构造含 1 个正常安全仓与 1 个 NSFW 仓的日刊并同步入 005 目录。
            var safeProj = briefingProject(1, "8101", "cloudflare/security-audit-skill", "DEVTOOLS", 900L, "安全审计", TrendAiFixture.NOW);
            var nsfwProj = briefingProject(2, "8102", "twobirdsfly/Hentai-Park", "OTHER", 450L, "成人漫站", TrendAiFixture.NOW);
            var published = archive.publish(UUID.randomUUID().toString(),
                    new TrendCollection(TrendAiFixture.NOW, List.of(safeProj, nsfwProj)));
            assertThat(published.items()).hasSize(2);

            // 5. 一键存量扫描：仅将 Hentai-Park 标旗送入待核查队列，正常安全仓零误报，且公开视图此时仍可见（绝不自动隐藏）。
            var scanResp = call("POST", "/api/manage/trend/moderation/scan-existing", ownerToken, Map.of());
            assertThat(scanResp.statusCode()).isEqualTo(200);
            assertThat(scanResp.headers().firstValue("Cache-Control")).contains("no-store");
            assertThat(data(scanResp).path("tableAvailable").asBoolean()).isTrue();
            assertThat(data(scanResp).path("newlyFlaggedCount").asInt()).isEqualTo(1);
            assertThat(data(scanResp).path("pendingCount").asInt()).isEqualTo(1);

            var pendingResp = call("GET", "/api/manage/trend/moderation?status=PENDING_REVIEW", ownerToken, null);
            assertThat(pendingResp.statusCode()).isEqualTo(200);
            assertThat(data(pendingResp).path("items").size()).isEqualTo(1);
            assertThat(data(pendingResp).path("items").get(0).path("fullName").asText()).isEqualTo("twobirdsfly/Hentai-Park");

            var reportBeforeBlock = call("GET", "/api/trend/report", null, null);
            assertThat(data(reportBeforeBlock).path("items").size()).isEqualTo(2);

            // 6. 屋主点击屏蔽隐藏：日刊、资料库、历史轨迹、7 日风向、RSS 瞬间全部隐藏，而不可变历史快照原件一字未删。
            var blockResp = call("POST", "/api/manage/trend/moderation/decision", ownerToken, Map.of(
                    "repoKey", "id:8102",
                    "fullName", "twobirdsfly/Hentai-Park",
                    "action", "BLOCK",
                    "note", "NSFW 屏蔽"));
            assertThat(blockResp.statusCode()).isEqualTo(200);
            assertThat(data(blockResp).path("status").asText()).isEqualTo("BLOCKED");
            assertThat(data(blockResp).path("pendingCount").asInt()).isZero();
            assertThat(data(blockResp).path("blockedCount").asInt()).isEqualTo(1);

            var reportAfterBlock = call("GET", "/api/trend/report", null, null);
            assertThat(data(reportAfterBlock).path("items").size()).isEqualTo(1);
            assertThat(data(reportAfterBlock).path("items").get(0).path("fullName").asText())
                    .isEqualTo("cloudflare/security-audit-skill");

            var archiveAfterBlock = call("GET", "/api/trend/archive/search", null, null);
            assertThat(data(archiveAfterBlock).path("catalogTotal").asInt()).isEqualTo(1);
            assertThat(data(archiveAfterBlock).path("matchedTotal").asInt()).isEqualTo(1);
            assertThat(data(archiveAfterBlock).path("items").get(0).path("fullName").asText())
                    .isEqualTo("cloudflare/security-audit-skill");

            var historyAfterBlock = call("GET", "/api/trend/repo/history?fullName=twobirdsfly/Hentai-Park", null, null);
            assertThat(data(historyAfterBlock).path("status").asText()).isEqualTo("NOT_FOUND");

            var rssAfterBlock = call("GET", "/api/trend/rss.xml", null, null);
            assertThat(rssAfterBlock.statusCode()).isEqualTo(200);
            assertThat(rssAfterBlock.body()).doesNotContain("Hentai-Park").contains("security-audit-skill");

            // 7. 屋主取消屏蔽：转为已放行并瞬间恢复公开展示，二次存量扫描绝不重复标旗。
            var unblockResp = call("POST", "/api/manage/trend/moderation/decision", ownerToken, Map.of(
                    "repoKey", "id:8102",
                    "action", "UNBLOCK"));
            assertThat(unblockResp.statusCode()).isEqualTo(200);
            assertThat(data(unblockResp).path("status").asText()).isEqualTo("APPROVED");
            assertThat(data(unblockResp).path("blockedCount").asInt()).isZero();
            assertThat(data(unblockResp).path("approvedCount").asInt()).isEqualTo(1);

            var reportAfterUnblock = call("GET", "/api/trend/report", null, null);
            assertThat(data(reportAfterUnblock).path("items").size()).isEqualTo(2);

            var rescanResp = call("POST", "/api/manage/trend/moderation/scan-existing", ownerToken, Map.of());
            assertThat(data(rescanResp).path("newlyFlaggedCount").asInt()).isZero();
            assertThat(data(rescanResp).path("pendingCount").asInt()).isZero();
        } finally {
            moderationService.evictBlockedCache();
            reportService.evictHotCache();
            periodBoardService.evictHotCache();
            annualService.evictHotCache();
            if (migrated007) {
                jdbc.execute("DROP TABLE IF EXISTS tool_trend_repo_moderation");
            }
            if (migrated005) {
                jdbc.execute("DROP TABLE IF EXISTS tool_trend_repo_appearance");
                jdbc.execute("DROP TABLE IF EXISTS tool_trend_repo_catalog");
            }
        }
    }

    private static TrendCollection.Project briefingProject(int rank, String id, String fullName, String category,
                                                           long stars, String signal, Instant now) {
        var insight = new com.polyethene.polyhouse.model.vo.TrendInsightVO(category, fullName + " 本地开发效率工具。",
                "第一段痛点。\n\n第二段交付。", null, List.of("轻量"), List.of(), List.of(),
                signal, "用于提升开发效率的开源项目。", now, TrendAiFixture.SHA, "deepseek-flash",
                com.polyethene.polyhouse.service.trend.TrendInsightCodec.RULE);
        var vo = new com.polyethene.polyhouse.model.vo.TrendProjectVO(rank, id, fullName, "https://github.com/" + fullName,
                "desc", "TypeScript", 1000L, stars, 20L, "MIT", false, "CODE_PROJECT", "CODE",
                "AVAILABLE", "AVAILABLE", "ANALYZED", insight);
        return new TrendCollection.Project(vo, TrendAiFixture.SHA, "readme excerpt");
    }
}
