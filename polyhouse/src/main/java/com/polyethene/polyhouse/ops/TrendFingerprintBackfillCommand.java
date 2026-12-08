package com.polyethene.polyhouse.ops;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.polyethene.polyhouse.model.vo.TrendReportVO;
import com.polyethene.polyhouse.service.trend.TrendSnapshotDiffer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.sql.Date;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * 星潮 004 轻量榜单指纹独立运维回填命令：不启动 Web 容器，也不暴露公开 HTTP 接口。
 * 通过环境变量 DB_URL / DB_USERNAME / DB_PASSWORD 连接目标库，支持 --dry-run（默认只读盘点）、
 * --apply（幂等补齐 NULL 旧行）与可选 --force（算法口径升级时全量重算 board_fingerprint 列，不动其他业务数据）。
 */
public final class TrendFingerprintBackfillCommand {
    private static final Logger LOGGER = LoggerFactory.getLogger(TrendFingerprintBackfillCommand.class);
    private static final int DEFAULT_BATCH = 200;
    private static final String SELECT_MISSING_SQL = """
            SELECT d.period_date, v.id, v.payload
            FROM tool_trend_daily d
            JOIN tool_trend_report_version v ON v.id = d.report_id
            WHERE d.board_fingerprint IS NULL
            ORDER BY d.period_date DESC
            LIMIT ?
            """;
    private static final String SELECT_ALL_SQL = """
            SELECT d.period_date, v.id, v.payload
            FROM tool_trend_daily d
            JOIN tool_trend_report_version v ON v.id = d.report_id
            WHERE d.report_id IS NOT NULL
            ORDER BY d.period_date DESC
            LIMIT ?
            """;
    private static final String UPDATE_MISSING_SQL = """
            UPDATE tool_trend_daily
            SET board_fingerprint = ?
            WHERE period_date = ? AND report_id = ? AND board_fingerprint IS NULL
            """;
    private static final String UPDATE_FORCE_SQL = """
            UPDATE tool_trend_daily
            SET board_fingerprint = ?
            WHERE period_date = ? AND report_id = ?
            """;

    private TrendFingerprintBackfillCommand() { }

    /** 命令行入口：成功返回 0，参数非法或数据库异常返回非 0。 */
    public static void main(String[] args) {
        System.exit(execute(args));
    }

    static int execute(String[] args) {
        boolean apply = false;
        boolean force = false;
        int limit = DEFAULT_BATCH;
        for (String arg : args) {
            if ("--apply".equals(arg)) {
                apply = true;
            } else if ("--dry-run".equals(arg)) {
                apply = false;
            } else if ("--force".equals(arg)) {
                force = true;
            } else if (arg != null && arg.startsWith("--limit=")) {
                try {
                    limit = Integer.parseInt(arg.substring("--limit=".length()));
                } catch (NumberFormatException bad) {
                    LOGGER.error("非法 --limit 参数，请传入 1～1000 的正整数");
                    return 2;
                }
                if (limit < 1 || limit > 1000) {
                    LOGGER.error("非法 --limit 范围，须在 1～1000 之间");
                    return 2;
                }
            } else {
                LOGGER.error("不支持的参数：{}（仅允许 --dry-run / --apply / --force / --limit=N）", arg);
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
            int count = run(connection, apply, limit, force);
            LOGGER.info("星潮 004 指纹回填完成：模式={}，重算={}，处理行数={}",
                    apply ? "APPLY" : "DRY_RUN", force, count);
            return 0;
        } catch (SQLException failure) {
            LOGGER.error("星潮 004 指纹回填失败：SQLState={}", failure.getSQLState());
            return 1;
        }
    }

    /** 在已有数据库连接上执行只读盘点或幂等补齐（仅处理 board_fingerprint IS NULL 旧行）。 */
    public static int run(Connection connection, boolean apply, int limit) throws SQLException {
        return run(connection, apply, limit, false);
    }

    /**
     * 在已有数据库连接上执行只读盘点、幂等补齐或全量重算。
     * @param connection 目标数据库连接
     * @param apply true 落库更新，false 只读盘点待处理行数
     * @param limit 单批上限（1～1000）
     * @param force true 重算全部已发布行的 board_fingerprint 列，false 仅补齐 NULL 旧行
     * @return 待处理行数（dry-run）或实际更新行数（apply）
     */
    public static int run(Connection connection, boolean apply, int limit, boolean force) throws SQLException {
        int safeLimit = Math.max(1, Math.min(limit, 1000));
        ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
        List<Row> rows = new ArrayList<>();
        try (PreparedStatement query = connection.prepareStatement(force ? SELECT_ALL_SQL : SELECT_MISSING_SQL)) {
            query.setInt(1, safeLimit);
            try (ResultSet rs = query.executeQuery()) {
                while (rs.next()) {
                    Date periodDate = rs.getDate(1);
                    rows.add(new Row(periodDate.toLocalDate(), rs.getString(2), rs.getString(3)));
                }
            }
        }
        if (!apply || rows.isEmpty()) {
            return rows.size();
        }
        int updated = 0;
        try (PreparedStatement update = connection.prepareStatement(force ? UPDATE_FORCE_SQL : UPDATE_MISSING_SQL)) {
            for (Row row : rows) {
                final TrendReportVO view;
                try {
                    view = mapper.readValue(row.payload(), TrendReportVO.class);
                } catch (Exception damaged) {
                    LOGGER.warn("跳过无法解析的历史快照：periodDate={}", row.periodDate());
                    continue;
                }
                String fp = TrendSnapshotDiffer.boardFingerprint(view);
                update.setString(1, fp);
                update.setDate(2, Date.valueOf(row.periodDate()));
                update.setString(3, row.reportId());
                updated += update.executeUpdate();
            }
        }
        return updated;
    }

    private record Row(LocalDate periodDate, String reportId, String payload) { }
}
