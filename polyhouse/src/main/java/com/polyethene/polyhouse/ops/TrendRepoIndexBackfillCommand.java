package com.polyethene.polyhouse.ops;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.polyethene.polyhouse.model.entity.TrendRepoAppearanceRecord;
import com.polyethene.polyhouse.model.entity.TrendRepoCatalogRecord;
import com.polyethene.polyhouse.model.vo.TrendReportVO;
import com.polyethene.polyhouse.service.trend.TrendRepoIndexBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.sql.Date;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 星潮 005 派生双表（项目目录 + 逐期上榜流水）独立运维回填命令：不启动 Web 容器，也不暴露公开 HTTP 接口。
 * 通过环境变量 DB_URL / DB_USERNAME / DB_PASSWORD 连接目标库，支持 --dry-run（默认只读盘点）、
 * --apply（检测缺失期号时幂等补齐，全量已覆齐则零写入返回）与 --force（单事务清空并全量重算派生双表）。
 */
public final class TrendRepoIndexBackfillCommand {
    private static final Logger LOGGER = LoggerFactory.getLogger(TrendRepoIndexBackfillCommand.class);

    private static final String SELECT_ALL_PUBLISHED_SQL = """
            SELECT d.period_date, v.payload
            FROM tool_trend_daily d
            JOIN tool_trend_report_version v ON v.id = d.report_id
            WHERE d.report_id IS NOT NULL
            ORDER BY d.period_date ASC
            """;

    private static final String SELECT_INDEXED_DATES_SQL = """
            SELECT DISTINCT period_date
            FROM tool_trend_repo_appearance
            """;

    private static final String UPSERT_APPEARANCE_SQL = """
            INSERT INTO tool_trend_repo_appearance (
                repo_key, period_date, full_name, rank_num,
                total_stars, stars_added, primary_language, category,
                insight_status, board_status, duplicate_of_date, is_rising_star
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON DUPLICATE KEY UPDATE
                full_name = VALUES(full_name),
                rank_num = VALUES(rank_num),
                total_stars = VALUES(total_stars),
                stars_added = VALUES(stars_added),
                primary_language = VALUES(primary_language),
                category = VALUES(category),
                insight_status = VALUES(insight_status),
                board_status = VALUES(board_status),
                duplicate_of_date = VALUES(duplicate_of_date),
                is_rising_star = VALUES(is_rising_star)
            """;

    private static final String UPSERT_CATALOG_SQL = """
            INSERT INTO tool_trend_repo_catalog (
                repo_key, repository_id, full_name, repo_url,
                first_period_date, latest_period_date, effective_days,
                best_rank, latest_rank, latest_total_stars, peak_stars_added, latest_stars_added,
                primary_language, latest_category, has_insight, is_rising_star,
                latest_definition, description, updated_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON DUPLICATE KEY UPDATE
                repository_id = VALUES(repository_id),
                full_name = VALUES(full_name),
                repo_url = VALUES(repo_url),
                first_period_date = VALUES(first_period_date),
                latest_period_date = VALUES(latest_period_date),
                effective_days = VALUES(effective_days),
                best_rank = VALUES(best_rank),
                latest_rank = VALUES(latest_rank),
                latest_total_stars = VALUES(latest_total_stars),
                peak_stars_added = VALUES(peak_stars_added),
                latest_stars_added = VALUES(latest_stars_added),
                primary_language = VALUES(primary_language),
                latest_category = VALUES(latest_category),
                has_insight = VALUES(has_insight),
                is_rising_star = VALUES(is_rising_star),
                latest_definition = VALUES(latest_definition),
                description = VALUES(description),
                updated_at = VALUES(updated_at)
            """;

    private TrendRepoIndexBackfillCommand() { }

    /** 命令行入口：成功返回 0，参数非法或数据库异常返回非 0。 */
    public static void main(String[] args) {
        System.exit(execute(args));
    }

    static int execute(String[] args) {
        boolean apply = false;
        boolean force = false;
        for (String arg : args) {
            if ("--apply".equals(arg)) {
                apply = true;
            } else if ("--dry-run".equals(arg)) {
                apply = false;
            } else if ("--force".equals(arg)) {
                force = true;
            } else {
                LOGGER.error("不支持的参数：{}（仅允许 --dry-run / --apply / --force）", arg);
                return 2;
            }
        }
        String url = System.getenv("DB_URL");
        String user = System.getenv("DB_USERNAME");
        String pass = System.getenv("DB_PASSWORD");
        if (url == null || url.isBlank() || user == null || user.isBlank() || pass == null) {
            LOGGER.error("缺少必需环境变量 DB_URL / DB_USERNAME / DB_PASSWORD");
            return 2;
        }
        try (Connection connection = DriverManager.getConnection(url, user, pass)) {
            Summary summary = run(connection, apply, force);
            LOGGER.info("星潮 005 派生索引回填完成：模式={}，重算={}，已发布期数={}，待补期数={}，流水行={}，目录仓数={}，已跳过={}",
                    apply ? "APPLY" : "DRY_RUN", force, summary.publishedPeriods(), summary.missingPeriods(),
                    summary.writtenAppearances(), summary.writtenCatalogs(), summary.skippedBecauseUpToDate());
            return 0;
        } catch (SQLException failure) {
            LOGGER.error("星潮 005 派生索引回填失败：SQLState={}", failure.getSQLState());
            return 1;
        }
    }

    /**
     * 在已有数据库连接上执行 005 派生双表只读盘点、幂等补齐或全量重建。
     * @param connection 目标数据库连接
     * @param apply true 执行事务落库，false 仅只读盘点
     * @param force true 清空派生双表并全量重算，false 仅在存在缺失期号时幂等补齐
     * @return 执行汇总统计
     */
    public static Summary run(Connection connection, boolean apply, boolean force) throws SQLException {
        ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
        List<TrendReportVO> reports = new ArrayList<>();
        Set<LocalDate> publishedDates = new HashSet<>();
        try (PreparedStatement query = connection.prepareStatement(SELECT_ALL_PUBLISHED_SQL);
             ResultSet rs = query.executeQuery()) {
            while (rs.next()) {
                LocalDate periodDate = rs.getDate(1).toLocalDate();
                String payload = rs.getString(2);
                try {
                    TrendReportVO report = mapper.readValue(payload, TrendReportVO.class);
                    reports.add(report);
                    publishedDates.add(periodDate);
                } catch (Exception damaged) {
                    LOGGER.warn("跳过无法解析的历史快照：periodDate={}", periodDate);
                }
            }
        }

        Set<LocalDate> indexedDates = new HashSet<>();
        try (PreparedStatement query = connection.prepareStatement(SELECT_INDEXED_DATES_SQL);
             ResultSet rs = query.executeQuery()) {
            while (rs.next()) {
                Date d = rs.getDate(1);
                if (d != null) indexedDates.add(d.toLocalDate());
            }
        }

        int missingPeriods = 0;
        for (LocalDate d : publishedDates) {
            if (!indexedDates.contains(d)) missingPeriods++;
        }

        var snapshot = TrendRepoIndexBuilder.buildFull(reports, Instant.now());
        if (!apply) {
            return new Summary(reports.size(), missingPeriods, snapshot.appearances().size(),
                    snapshot.catalogs().size(), !force && missingPeriods == 0);
        }
        if (reports.isEmpty() || (!force && missingPeriods == 0)) {
            return new Summary(reports.size(), missingPeriods, 0, 0, true);
        }

        boolean originalAutoCommit = connection.getAutoCommit();
        connection.setAutoCommit(false);
        try {
            if (force) {
                try (PreparedStatement clearApp = connection.prepareStatement("DELETE FROM tool_trend_repo_appearance");
                     PreparedStatement clearCat = connection.prepareStatement("DELETE FROM tool_trend_repo_catalog")) {
                    clearApp.executeUpdate();
                    clearCat.executeUpdate();
                }
            }
            writeAppearances(connection, snapshot.appearances());
            writeCatalogs(connection, snapshot.catalogs());
            connection.commit();
            return new Summary(reports.size(), missingPeriods,
                    snapshot.appearances().size(), snapshot.catalogs().size(), false);
        } catch (SQLException failure) {
            try {
                connection.rollback();
            } catch (SQLException suppressed) {
                failure.addSuppressed(suppressed);
            }
            throw failure;
        } finally {
            connection.setAutoCommit(originalAutoCommit);
        }
    }

    private static void writeAppearances(Connection connection, List<TrendRepoAppearanceRecord> rows) throws SQLException {
        if (rows.isEmpty()) return;
        try (PreparedStatement stmt = connection.prepareStatement(UPSERT_APPEARANCE_SQL)) {
            for (var r : rows) {
                stmt.setString(1, r.repoKey());
                stmt.setDate(2, Date.valueOf(r.periodDate()));
                stmt.setString(3, r.fullName());
                stmt.setInt(4, r.rankNum());
                setNullableLong(stmt, 5, r.totalStars());
                setNullableLong(stmt, 6, r.starsAdded());
                setNullableString(stmt, 7, r.primaryLanguage());
                setNullableString(stmt, 8, r.category());
                stmt.setString(9, r.insightStatus());
                stmt.setString(10, r.boardStatus());
                if (r.duplicateOfDate() != null) {
                    stmt.setDate(11, Date.valueOf(r.duplicateOfDate()));
                } else {
                    stmt.setNull(11, Types.DATE);
                }
                stmt.setInt(12, r.isRisingStar() ? 1 : 0);
                stmt.addBatch();
            }
            stmt.executeBatch();
        }
    }

    private static void writeCatalogs(Connection connection, List<TrendRepoCatalogRecord> rows) throws SQLException {
        if (rows.isEmpty()) return;
        try (PreparedStatement stmt = connection.prepareStatement(UPSERT_CATALOG_SQL)) {
            for (var c : rows) {
                stmt.setString(1, c.repoKey());
                setNullableString(stmt, 2, c.repositoryId());
                stmt.setString(3, c.fullName());
                stmt.setString(4, c.repoUrl());
                stmt.setDate(5, Date.valueOf(c.firstPeriodDate()));
                stmt.setDate(6, Date.valueOf(c.latestPeriodDate()));
                stmt.setInt(7, c.effectiveDays());
                stmt.setInt(8, c.bestRank());
                stmt.setInt(9, c.latestRank());
                setNullableLong(stmt, 10, c.latestTotalStars());
                setNullableLong(stmt, 11, c.peakStarsAdded());
                setNullableLong(stmt, 12, c.latestStarsAdded());
                setNullableString(stmt, 13, c.primaryLanguage());
                setNullableString(stmt, 14, c.latestCategory());
                stmt.setInt(15, c.hasInsight() ? 1 : 0);
                stmt.setInt(16, c.isRisingStar() ? 1 : 0);
                setNullableString(stmt, 17, c.latestDefinition());
                setNullableString(stmt, 18, c.description());
                stmt.setTimestamp(19, Timestamp.valueOf(c.updatedAt()));
                stmt.addBatch();
            }
            stmt.executeBatch();
        }
    }

    private static void setNullableLong(PreparedStatement stmt, int idx, Long value) throws SQLException {
        if (value != null) stmt.setLong(idx, value);
        else stmt.setNull(idx, Types.BIGINT);
    }

    private static void setNullableString(PreparedStatement stmt, int idx, String value) throws SQLException {
        if (value != null) stmt.setString(idx, value);
        else stmt.setNull(idx, Types.VARCHAR);
    }

    /**
     * 回填执行结果摘要。
     * @param publishedPeriods 数据库中成功解析的已发布期号总数
     * @param missingPeriods 派生流水表中尚缺的期号数
     * @param writtenAppearances dry-run 为预计流水行数，apply 为实际写入流水行数
     * @param writtenCatalogs dry-run 为预计目录仓库数，apply 为实际写入目录仓库数
     * @param skippedBecauseUpToDate 是否因已全部覆齐（非 force）而跳过写入
     */
    public record Summary(int publishedPeriods,
                          int missingPeriods,
                          int writtenAppearances,
                          int writtenCatalogs,
                          boolean skippedBecauseUpToDate) { }
}
