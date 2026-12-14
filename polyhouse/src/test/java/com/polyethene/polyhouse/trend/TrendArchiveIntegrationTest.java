package com.polyethene.polyhouse.trend;

import com.polyethene.polyhouse.common.exception.BusinessException;
import com.polyethene.polyhouse.config.TrendProperties;
import com.polyethene.polyhouse.mapper.TrendMapper;
import com.polyethene.polyhouse.mapper.TrendPeriodBoardMapper;
import com.polyethene.polyhouse.mapper.TrendRepoIndexMapper;
import com.polyethene.polyhouse.model.dto.*;
import com.polyethene.polyhouse.model.entity.TrendPeriodBoardRecord;
import com.polyethene.polyhouse.ops.TrendRepoIndexBackfillCommand;
import com.polyethene.polyhouse.service.TrendArchiveService;
import com.polyethene.polyhouse.service.TrendRepoIndexService;
import com.polyethene.polyhouse.service.TrendReportService;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.support.EncodedResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.sql.*;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 只建随机两表隔离库，不加载账号初始化，不向既有开发库写入任何夹具。 */
@EnabledIfSystemProperty(named = "polyhouse.trend.integration", matches = "true")
class TrendArchiveIntegrationTest {
    private static Sandbox sandbox;
    private static TrendMapper mapper;
    private static TrendRepoIndexMapper repoIndexMapper;
    private static TrendPeriodBoardMapper periodBoardMapper;
    private static TrendReportService reports;
    private static TrendRepoIndexService repoIndexService;
    private static TrendArchiveService archive;
    private static JdbcTemplate jdbc;
    private static DataSourceTransactionManager manager;

    @BeforeAll static void open() throws Exception {
        sandbox = new Sandbox();
        var dataSource = new DriverManagerDataSource(sandbox.url, sandbox.user, sandbox.password);
        var configuration = new Configuration();
        configuration.setMapUnderscoreToCamelCase(true);
        configuration.setArgNameBasedConstructorAutoMapping(true);
        configuration.addMapper(TrendMapper.class);
        configuration.addMapper(TrendRepoIndexMapper.class);
        configuration.addMapper(TrendPeriodBoardMapper.class);
        var factory = new SqlSessionFactoryBean();
        factory.setDataSource(dataSource);
        factory.setConfiguration(configuration);
        var template = new SqlSessionTemplate(Objects.requireNonNull(factory.getObject()));
        mapper = template.getMapper(TrendMapper.class);
        repoIndexMapper = template.getMapper(TrendRepoIndexMapper.class);
        periodBoardMapper = template.getMapper(TrendPeriodBoardMapper.class);
        reports = new TrendReportService(mapper, TrendFixture.json(), new TrendProperties(true, null));
        manager = new DataSourceTransactionManager(dataSource);
        repoIndexService = new TrendRepoIndexService(mapper, repoIndexMapper, reports, manager);
        archive = new TrendArchiveService(mapper, reports, TrendFixture.json(), manager, java.time.Clock.systemUTC(), repoIndexService);
        jdbc = new JdbcTemplate(dataSource);
    }

    @BeforeEach void clearOnlyOurTwoTables() {
        jdbc.update("DELETE FROM tool_trend_daily");
        jdbc.update("DELETE FROM tool_trend_report_version");
    }

    @AfterAll static void close() throws Exception { if (sandbox != null) sandbox.close(); }

    @Test void publishesBeijingDateKeepsHistoryAndReplaysWithoutRepublishingOldVersion() {
        String first = UUID.randomUUID().toString();
        var before = TrendFixture.collection("2026-11-15T23:59:59.123456789Z");
        archive.publish(first, before);
        var initial = reports.report(new TrendReportQueryDTO(null, null));
        assertThat(initial.periodKey()).isEqualTo(LocalDate.of(2026, 11, 16));
        String second = UUID.randomUUID().toString();
        archive.publish(second, TrendFixture.collection("2026-11-16T00:01:00Z"));
        assertThat(archive.publish(first, before).reportId()).isEqualTo(first);
        assertThat(reports.report(new TrendReportQueryDTO(null, "2026-11-16")).reportId()).isEqualTo(second);
        assertThat(mapper.findVersion(first).payload()).doesNotContain("private internal material");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tool_trend_report_version", Integer.class)).isEqualTo(2);
        assertThat(reports.periods(new TrendPeriodsQueryDTO(null, null, null, null)).items()).containsExactly(LocalDate.of(2026, 11, 16));
    }

    @Test void failedOrStaleUpdatesLeavePublishedVersionUntouched() {
        String id = UUID.randomUUID().toString();
        archive.publish(id, TrendFixture.collection("2026-11-16T01:00:00Z"));
        assertThatThrownBy(() -> archive.publish(UUID.randomUUID().toString(), TrendFixture.collection("2026-11-16T00:00:00Z")))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> archive.publish(id, TrendFixture.collection("2026-11-17T01:00:00Z")))
                .isInstanceOf(BusinessException.class);
        assertThat(reports.report(new TrendReportQueryDTO(null, null)).reportId()).isEqualTo(id);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tool_trend_daily", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tool_trend_report_version", Integer.class)).isEqualTo(1);
    }

    @Test void completeEditionWithTwentyFiveLongArticlesSurvivesPublicationAndReadBack() throws Exception {
        var collection = TrendAiFixture.longEdition();
        var article = collection.projects().getFirst().snapshot().insight();
        archive.publish(UUID.randomUUID().toString(), collection);
        var report = reports.report(new TrendReportQueryDTO(null, null));
        assertThat(report.insightComplete()).isTrue();
        assertThat(report.items()).hasSize(25).allSatisfy(item -> assertThat(item.insight()).isEqualTo(article));
    }

    @Test void concurrentReplayCreatesExactlyOneVersion() throws Exception {
        String id = UUID.randomUUID().toString();
        var collection = TrendFixture.collection("2026-11-16T02:00:00Z");
        try (var workers = Executors.newFixedThreadPool(2)) {
            var gate = new CountDownLatch(1);
            List<Future<String>> results = new ArrayList<>();
            for (int i = 0; i < 2; i++) results.add(workers.submit(() -> {
                assertThat(gate.await(5, TimeUnit.SECONDS)).isTrue();
                return archive.publish(id, collection).reportId();
            }));
            gate.countDown();
            for (var result : results) assertThat(result.get(10, TimeUnit.SECONDS)).isEqualTo(id);
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tool_trend_report_version", Integer.class)).isEqualTo(1);
    }

    @Test void olderDateDoesNotBecomeLatestAndCursorIsExclusive() {
        archive.publish(UUID.randomUUID().toString(), TrendFixture.collection("2026-11-16T02:00:00Z"));
        archive.publish(UUID.randomUUID().toString(), TrendFixture.collection("2026-11-14T02:00:00Z"));
        archive.publish(UUID.randomUUID().toString(), TrendFixture.collection("2026-11-15T02:00:00Z"));
        assertThat(reports.report(new TrendReportQueryDTO(null, null)).periodKey()).isEqualTo(LocalDate.of(2026, 11, 16));
        var first = reports.periods(new TrendPeriodsQueryDTO(null, null, 2, null));
        assertThat(first.items()).containsExactly(LocalDate.of(2026, 11, 16), LocalDate.of(2026, 11, 15));
        var next = reports.periods(new TrendPeriodsQueryDTO(null, first.nextBefore().toString(), 2, null));
        assertThat(next.items()).containsExactly(LocalDate.of(2026, 11, 14));
        assertThat(next.nextBefore()).isNull();
        assertThat(first.earliestDate()).isEqualTo(LocalDate.of(2026, 11, 14));
        assertThat(first.latestDate()).isEqualTo(LocalDate.of(2026, 11, 16));
    }

    @Test void monthQueryReturnsOnlyPublishedDaysOfTargetMonthAndGlobalBounds() {
        archive.publish(UUID.randomUUID().toString(), TrendFixture.collection("2026-10-31T02:00:00Z"));
        archive.publish(UUID.randomUUID().toString(), TrendFixture.collection("2026-11-02T02:00:00Z"));
        archive.publish(UUID.randomUUID().toString(), TrendFixture.collection("2026-11-16T02:00:00Z"));
        // 插入一个未发布草稿占位行，确认按月查询与边界聚合均只统计 report_id IS NOT NULL 的已发布期。
        jdbc.update("INSERT INTO tool_trend_daily(period_date, report_id) VALUES (?, NULL)", LocalDate.of(2026, 11, 20));
        jdbc.update("INSERT INTO tool_trend_daily(period_date, report_id) VALUES (?, NULL)", LocalDate.of(2026, 9, 1));

        var nov = reports.periods(new TrendPeriodsQueryDTO("DAILY", null, null, "2026-11"));
        assertThat(nov.items()).containsExactly(LocalDate.of(2026, 11, 16), LocalDate.of(2026, 11, 2));
        assertThat(nov.nextBefore()).isNull();
        assertThat(nov.earliestDate()).isEqualTo(LocalDate.of(2026, 10, 31));
        assertThat(nov.latestDate()).isEqualTo(LocalDate.of(2026, 11, 16));

        var emptyMonth = reports.periods(new TrendPeriodsQueryDTO("DAILY", null, null, "2026-08"));
        assertThat(emptyMonth.items()).isEmpty();
        assertThat(emptyMonth.earliestDate()).isEqualTo(LocalDate.of(2026, 10, 31));
        assertThat(emptyMonth.latestDate()).isEqualTo(LocalDate.of(2026, 11, 16));
    }

    @Test void windowStatsUsesOnlyCurrentPublishedVersionPerDayAndExposesGapsAndFreezeDedup() {
        // 11-16 同日重发两次（名次顺序相对 11-14 发生真实变动，为有效更新），11-14 发布较早基础榜，11-15 缺采；统计只能按最新指针计 2 份有效更新且暴露 11-15 缺采。
        archive.publish(UUID.randomUUID().toString(), TrendFixture.collectionWithStarsOffset("2026-11-16T01:00:00Z", 50));
        archive.publish(UUID.randomUUID().toString(), TrendFixture.collectionWithSwappedRanks("2026-11-16T03:00:00Z"));
        archive.publish(UUID.randomUUID().toString(), TrendFixture.collection("2026-11-14T02:00:00Z"));
        var stats = reports.window(new TrendWindowQueryDTO(null, null, null));
        assertThat(stats.anchorDate()).isEqualTo(LocalDate.of(2026, 11, 16));
        assertThat(stats.coveredDays()).isEqualTo(2);
        assertThat(stats.effectiveDays()).isEqualTo(2);
        assertThat(stats.coveredDates()).containsExactly(LocalDate.of(2026, 11, 16), LocalDate.of(2026, 11, 14));
        assertThat(stats.missingDates()).contains(LocalDate.of(2026, 11, 15));
        assertThat(stats.windowSummary().totalAppearances()).isEqualTo(4);
        assertThat(stats.recurringRepos()).hasSize(2);
        assertThat(stats.recurringRepos().getFirst().appearanceDays()).isEqualTo(2);
        assertThat(stats.recurringRepos().getFirst().consecutiveDays()).isEqualTo(1);

        // 11-17 发布与 11-16 同排名同成员（即使滚动 24h starsAdded 微调）的真实冻榜快照：有效更新仍为 2 份，11-17 归入 duplicateDates 且单日日报标 UNCHANGED。
        archive.publish(UUID.randomUUID().toString(), TrendFixture.collectionWithSwappedRanks("2026-11-17T02:00:00Z", 15));
        var frozenWindow = reports.window(new TrendWindowQueryDTO(null, null, null));
        assertThat(frozenWindow.anchorDate()).isEqualTo(LocalDate.of(2026, 11, 17));
        assertThat(frozenWindow.effectiveDays()).isEqualTo(2);
        assertThat(frozenWindow.duplicateDates()).containsExactly(LocalDate.of(2026, 11, 17));
        assertThat(frozenWindow.naturalSpanDays()).isEqualTo(4);

        var frozenDaily = reports.report(new TrendReportQueryDTO("DAILY", "2026-11-17"));
        assertThat(frozenDaily.boardStatus()).isEqualTo("UNCHANGED");
        assertThat(frozenDaily.duplicateOfDate()).isEqualTo(LocalDate.of(2026, 11, 16));
        assertThat(frozenDaily.presenceSummary()).isNull();
    }

    @Test void migration004SupportsUnmigratedGracefulDegradationIdempotentBackfillCrossMonthMarkersAndCleanRollback() throws Exception {
        // 1. 未执行 004 迁移前：发布、按月查询与回填均零报错优雅降级。
        archive.publish(UUID.randomUUID().toString(), TrendFixture.collection("2026-11-29T02:00:00Z"));
        archive.publish(UUID.randomUUID().toString(), TrendFixture.collectionWithStarsOffset("2026-11-30T02:00:00Z", 12));
        var unmigratedNov = reports.periods(new TrendPeriodsQueryDTO("DAILY", null, null, "2026-11"));
        assertThat(unmigratedNov.items()).containsExactly(LocalDate.of(2026, 11, 30), LocalDate.of(2026, 11, 29));
        assertThat(unmigratedNov.periodStatuses()).isEmpty();
        assertThat(archive.backfillMissingFingerprints(50)).isZero();

        // 2. 执行 004_trend_period_digest.sql 正向迁移，并通过独立运维命令与服务方法验证幂等回填与 --force 重算。
        boolean migrated = false;
        try {
            try (var connection = Objects.requireNonNull(jdbc.getDataSource()).getConnection()) {
                TrendSchemaFixture.applyPeriodDigestUpgrade(connection);
                migrated = true;
                assertThat(com.polyethene.polyhouse.ops.TrendFingerprintBackfillCommand.run(connection, false, 50))
                        .isEqualTo(2);
                assertThat(com.polyethene.polyhouse.ops.TrendFingerprintBackfillCommand.run(connection, true, 50))
                        .isEqualTo(2);
                // 第二次普通运行严格幂等返回 0；--force 模式允许按新算法重算已有指纹列。
                assertThat(com.polyethene.polyhouse.ops.TrendFingerprintBackfillCommand.run(connection, true, 50))
                        .isZero();
                assertThat(com.polyethene.polyhouse.ops.TrendFingerprintBackfillCommand.run(connection, true, 50, true))
                        .isEqualTo(2);
            }
            assertThat(archive.backfillMissingFingerprints(50)).isZero();

            // 3. 迁移后新发布 12-01（与 11-29/11-30 同排名同成员仅 starsAdded 微调）与 12-02（名次互换为有效更新）：自动落指纹且跨月准确溯源首发日 11-29。
            archive.publish(UUID.randomUUID().toString(), TrendFixture.collectionWithStarsOffset("2026-12-01T02:00:00Z", 35));
            archive.publish(UUID.randomUUID().toString(), TrendFixture.collectionWithSwappedRanks("2026-12-02T02:00:00Z"));
            var dec = reports.periods(new TrendPeriodsQueryDTO("DAILY", null, null, "2026-12"));
            assertThat(dec.items()).containsExactly(LocalDate.of(2026, 12, 2), LocalDate.of(2026, 12, 1));
            assertThat(dec.periodStatuses()).hasSize(2);
            assertThat(dec.periodStatuses().get(0).status()).isEqualTo("UPDATED");
            assertThat(dec.periodStatuses().get(1).date()).isEqualTo(LocalDate.of(2026, 12, 1));
            assertThat(dec.periodStatuses().get(1).status()).isEqualTo("UNCHANGED");
            assertThat(dec.periodStatuses().get(1).duplicateOfDate()).isEqualTo(LocalDate.of(2026, 11, 29));
        } finally {
            // 4. 验证逆序回退 SQL 无损删除 board_fingerprint 列，不影响历史不可变日报与后续优雅降级读取。
            if (migrated) {
                jdbc.execute("ALTER TABLE tool_trend_daily DROP COLUMN board_fingerprint");
            }
        }
        reports.evictHotCache();
        var afterRollback = reports.periods(new TrendPeriodsQueryDTO("DAILY", null, null, "2026-12"));
        assertThat(afterRollback.items()).containsExactly(LocalDate.of(2026, 12, 2), LocalDate.of(2026, 12, 1));
        assertThat(afterRollback.periodStatuses()).isEmpty();
        assertThat(reports.report(new TrendReportQueryDTO("DAILY", "2026-12-02")).items()).isNotEmpty();
    }

    @Test void migration005SupportsUnmigratedDegradationBackfillIdempotencyPublishSyncAndCleanRollback() throws Exception {
        // 1. 未执行 005 迁移前：带派生同步服务的发布流程零报错优雅降级。
        archive.publish(UUID.randomUUID().toString(), TrendFixture.collection("2026-11-29T02:00:00Z"));
        archive.publish(UUID.randomUUID().toString(), TrendFixture.collectionWithStarsOffset("2026-11-30T02:00:00Z", 12));
        assertThat(reports.report(new TrendReportQueryDTO("DAILY", "2026-11-30")).items()).hasSize(2);

        // 2. 执行 005_trend_repo_index.sql 正向迁移并验证独立运维命令的 dry-run / apply / 二次幂等 / --force 全量重算。
        boolean migrated = false;
        try {
            try (var connection = Objects.requireNonNull(jdbc.getDataSource()).getConnection()) {
                TrendSchemaFixture.applyRepoIndexUpgrade(connection);
                migrated = true;

                var dryRun = TrendRepoIndexBackfillCommand.run(connection, false, false);
                assertThat(dryRun.publishedPeriods()).isEqualTo(2);
                assertThat(dryRun.missingPeriods()).isEqualTo(2);
                assertThat(dryRun.writtenAppearances()).isEqualTo(4);
                assertThat(dryRun.writtenCatalogs()).isEqualTo(2);
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tool_trend_repo_appearance", Integer.class)).isZero();

                var applied = TrendRepoIndexBackfillCommand.run(connection, true, false);
                assertThat(applied.skippedBecauseUpToDate()).isFalse();
                assertThat(applied.writtenAppearances()).isEqualTo(4);
                assertThat(applied.writtenCatalogs()).isEqualTo(2);
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tool_trend_repo_appearance", Integer.class)).isEqualTo(4);
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tool_trend_repo_catalog", Integer.class)).isEqualTo(2);

                // 验证 11-30 同榜流水正确标注 UNCHANGED 且 catalog.effective_days 不虚增。
                var frozenRow = repoIndexMapper.findFirstAppearanceByDate(LocalDate.of(2026, 11, 30));
                assertThat(frozenRow).isNotNull();
                assertThat(frozenRow.boardStatus()).isEqualTo("UNCHANGED");
                assertThat(frozenRow.duplicateOfDate()).isEqualTo(LocalDate.of(2026, 11, 29));
                var firstCatalog = repoIndexMapper.findCatalog(frozenRow.repoKey());
                assertThat(firstCatalog).isNotNull();
                assertThat(firstCatalog.effectiveDays()).isEqualTo(1);
                assertThat(firstCatalog.latestPeriodDate()).isEqualTo(LocalDate.of(2026, 11, 29));

                // 第二次普通运行严格幂等跳过零写入；--force 模式允许单事务清空并全量重算。
                var secondRun = TrendRepoIndexBackfillCommand.run(connection, true, false);
                assertThat(secondRun.skippedBecauseUpToDate()).isTrue();
                assertThat(secondRun.writtenAppearances()).isZero();
                var forcedRun = TrendRepoIndexBackfillCommand.run(connection, true, true);
                assertThat(forcedRun.skippedBecauseUpToDate()).isFalse();
                assertThat(forcedRun.writtenAppearances()).isEqualTo(4);
                assertThat(forcedRun.writtenCatalogs()).isEqualTo(2);
            }

            // 3. 迁移后新发布自动同步：12-01 连续同榜继续溯源首发日 11-29 且不虚增 effective_days；12-02 有效更新自动累加至 2 天。
            archive.publish(UUID.randomUUID().toString(), TrendFixture.collectionWithStarsOffset("2026-12-01T02:00:00Z", 25));
            var dec1Row = repoIndexMapper.findFirstAppearanceByDate(LocalDate.of(2026, 12, 1));
            assertThat(dec1Row).isNotNull();
            assertThat(dec1Row.boardStatus()).isEqualTo("UNCHANGED");
            assertThat(dec1Row.duplicateOfDate()).isEqualTo(LocalDate.of(2026, 11, 29));
            assertThat(repoIndexMapper.findCatalog(dec1Row.repoKey()).effectiveDays()).isEqualTo(1);

            archive.publish(UUID.randomUUID().toString(), TrendFixture.collectionWithSwappedRanks("2026-12-02T01:00:00Z"));
            // 同日稍晚重发新版本：验证流水按最新版本原子替换，不产生重复行。
            archive.publish(UUID.randomUUID().toString(), TrendFixture.collectionWithSwappedRanks("2026-12-02T03:00:00Z", 40));
            var dec2Row = repoIndexMapper.findFirstAppearanceByDate(LocalDate.of(2026, 12, 2));
            assertThat(dec2Row).isNotNull();
            assertThat(dec2Row.boardStatus()).isEqualTo("UPDATED");
            assertThat(dec2Row.duplicateOfDate()).isNull();
            var updatedCatalog = repoIndexMapper.findCatalog(dec2Row.repoKey());
            assertThat(updatedCatalog.effectiveDays()).isEqualTo(2);
            assertThat(updatedCatalog.bestRank()).isEqualTo(1);
            assertThat(updatedCatalog.latestPeriodDate()).isEqualTo(LocalDate.of(2026, 12, 2));
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tool_trend_repo_appearance WHERE period_date = '2026-12-02'", Integer.class))
                    .isEqualTo(2);
        } finally {
            // 4. 验证可无损 DROP 回退两张派生表，绝不影响不可变日报原件与后续降级发布。
            if (migrated) {
                jdbc.execute("DROP TABLE IF EXISTS tool_trend_repo_appearance");
                jdbc.execute("DROP TABLE IF EXISTS tool_trend_repo_catalog");
            }
        }
        assertThat(jdbc.queryForList("SHOW TABLES LIKE 'tool_trend_repo_catalog'")).isEmpty();
        assertThat(jdbc.queryForList("SHOW TABLES LIKE 'tool_trend_repo_appearance'")).isEmpty();
        archive.publish(UUID.randomUUID().toString(), TrendFixture.collection("2026-12-03T02:00:00Z"));
        assertThat(reports.report(new TrendReportQueryDTO("DAILY", "2026-12-03")).items()).hasSize(2);
    }

    @Test void migration006SupportsInsertIgnoreCheckConstraintsAndCleanRollback() throws Exception {
        boolean migrated = false;
        try {
            try (var connection = Objects.requireNonNull(jdbc.getDataSource()).getConnection()) {
                TrendSchemaFixture.applyPeriodBoardUpgrade(connection);
                migrated = true;
            }
            var now = java.time.LocalDateTime.of(2026, 12, 14, 0, 5, 0);
            var w50 = new TrendPeriodBoardRecord("WEEKLY", "2026-W50", now.minusDays(7), now.minusDays(7),
                    "https://github.com/trending?since=weekly", 10, 6, 4, 4, "[]");
            var w51 = new TrendPeriodBoardRecord("WEEKLY", "2026-W51", now, now,
                    "https://github.com/trending?since=weekly", 12, 7, 5, 5, "[]");
            assertThat(periodBoardMapper.insert(w50)).isEqualTo(1);
            assertThat(periodBoardMapper.insert(w51)).isEqualTo(1);
            // 同周期重复写入触发主键冲突（DuplicateKeyException），绝不静默覆盖原记录。
            assertThatThrownBy(() -> periodBoardMapper.insert(w51))
                    .isInstanceOf(org.springframework.dao.DuplicateKeyException.class);

            assertThat(periodBoardMapper.listPeriodKeys("WEEKLY", 52)).containsExactly("2026-W51", "2026-W50");
            assertThat(periodBoardMapper.findLatest("WEEKLY").periodKey()).isEqualTo("2026-W51");
            assertThat(periodBoardMapper.findLatestSummary("WEEKLY").payload()).isNull();

            // CHECK 约束拦截非法周期类型及超项数统计。
            var badType = new TrendPeriodBoardRecord("YEARLY", "2026", now, now,
                    "https://github.com/trending?since=weekly", 5, 0, 0, 5, "[]");
            assertThatThrownBy(() -> periodBoardMapper.insert(badType))
                    .isInstanceOf(org.springframework.dao.DataAccessException.class);
            var badCounts = new TrendPeriodBoardRecord("MONTHLY", "2026-12", now, now,
                    "https://github.com/trending?since=monthly", 5, 4, 2, 1, "[]");
            assertThatThrownBy(() -> periodBoardMapper.insert(badCounts))
                    .isInstanceOf(org.springframework.dao.DataAccessException.class);
        } finally {
            if (migrated) {
                jdbc.execute("DROP TABLE IF EXISTS tool_trend_period_board");
            }
        }
        assertThat(jdbc.queryForList("SHOW TABLES LIKE 'tool_trend_period_board'")).isEmpty();
        archive.publish(UUID.randomUUID().toString(), TrendFixture.collection("2026-12-04T02:00:00Z"));
        assertThat(reports.report(new TrendReportQueryDTO("DAILY", "2026-12-04")).items()).hasSize(2);
    }

    @Test void publicationFailureRollsBackBothCandidateAndDayPointer() {
        var failing = mock(TrendMapper.class, org.mockito.AdditionalAnswers.delegatesTo(mapper));
        doReturn(0).when(failing).publish(any(), any());
        var failingArchive = new TrendArchiveService(failing, reports, TrendFixture.json(), manager);
        assertThatThrownBy(() -> failingArchive.publish(UUID.randomUUID().toString(), TrendFixture.collection("2026-11-16T02:00:00Z")))
                .isInstanceOf(BusinessException.class);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tool_trend_daily", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tool_trend_report_version", Integer.class)).isZero();
    }

    @Test void migrationForeignKeyCheckAndRollbackOnlyAffectOurModule() throws Exception {
        assertThatThrownBy(() -> jdbc.update("INSERT INTO tool_trend_report_version VALUES(?,?,?,?)",
                UUID.randomUUID().toString(), "2026-11-16", "2026-11-16 00:00:00", "[]")).isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("INSERT INTO tool_trend_daily VALUES(?,?)", "2026-11-16", UUID.randomUUID().toString()))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
        String reportId = UUID.randomUUID().toString();
        archive.publish(reportId, TrendFixture.collection("2026-11-16T02:00:00Z"));
        jdbc.update("UPDATE tool_trend_daily SET report_id=NULL WHERE period_date=?", "2026-11-16");
        assertThatThrownBy(() -> jdbc.update("INSERT INTO tool_trend_daily VALUES(?,?)", "2026-11-17", reportId))
                .isInstanceOfSatisfying(org.springframework.dao.DataAccessException.class, failure ->
                        assertThat(failure.getMostSpecificCause()).isInstanceOfSatisfying(SQLException.class,
                                sql -> assertThat(sql.getErrorCode()).isEqualTo(1452)));
        var tables = List.of("tool_trend_report_version", "tool_trend_daily", "tool_trend_job", "tool_trend_job_slot", "tool_trend_schedule");
        var ddls = TrendSchemaFixture.snapshotDdl(jdbc, tables);
        for (int i = tables.size() - 1; i >= 0; i--) jdbc.execute("DROP TABLE " + tables.get(i));
        assertThat(jdbc.queryForList("SHOW TABLES LIKE 'tool_trend_daily'")).isEmpty();
        assertThat(jdbc.queryForList("SHOW TABLES LIKE 'tool_trend_report_version'")).isEmpty();
        TrendSchemaFixture.restoreDdl(jdbc, ddls);
        jdbc.update("INSERT INTO tool_trend_job_slot(singleton_id) VALUES (1)");
        archive.publish(UUID.randomUUID().toString(), TrendFixture.collection("2026-11-16T02:00:00Z"));
        assertThat(reports.report(new TrendReportQueryDTO(null, null)).items()).hasSize(2);
    }

    private static final class Sandbox implements AutoCloseable {
        private final String name = "polyhouse_trend_" + UUID.randomUUID().toString().replace("-", "");
        private final String user = System.getenv("DB_USERNAME");
        private final String password = System.getenv("DB_PASSWORD");
        private final String direct;
        private final String url;

        private Sandbox() throws Exception {
            String configured = System.getenv().getOrDefault("DB_URL", "jdbc:mysql://localhost:3306/polyhouse_db");
            if (!configured.startsWith("jdbc:mysql://")) throw new IllegalStateException("Only local MySQL is allowed");
            URI parsed = URI.create(configured.substring(5));
            if (!List.of("localhost", "127.0.0.1").contains(parsed.getHost()) || !"/polyhouse_db".equals(parsed.getPath())
                    || parsed.getUserInfo() != null || user == null || password == null) throw new IllegalStateException("Invalid local sandbox configuration");
            direct = "jdbc:mysql://" + parsed.getHost() + ":" + (parsed.getPort() < 0 ? 3306 : parsed.getPort())
                    + "/?useSSL=false&allowPublicKeyRetrieval=true&connectTimeout=3000&socketTimeout=5000&serverTimezone=Asia/Shanghai";
            url = direct.replace("/?", "/" + name + "?");
            try (var connection = DriverManager.getConnection(direct, user, password); var command = connection.createStatement()) {
                // 数据库标识符不能参数绑定；名字完全由固定前缀和随机十六进制构造。
                command.execute("CREATE DATABASE `" + name + "` CHARACTER SET utf8mb4");
                connection.setCatalog(name);
                try { TrendSchemaFixture.applyFullSchema(connection); }
                catch (RuntimeException failure) {
                    try { close(); } catch (Exception cleanup) { failure.addSuppressed(cleanup); }
                    throw failure;
                }
            }
        }

        @Override public void close() throws Exception {
            if (!name.matches("polyhouse_trend_[0-9a-f]{32}")) throw new IllegalStateException("Invalid sandbox name");
            try (var connection = DriverManager.getConnection(direct, user, password); var command = connection.createStatement()) {
                command.execute("DROP DATABASE IF EXISTS `" + name + "`");
            }
        }
    }
}
