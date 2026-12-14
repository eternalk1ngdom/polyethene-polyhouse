package com.polyethene.polyhouse.trend;

import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.support.EncodedResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ScriptUtils;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;

/** 星潮隔离测试公共建表与删表回退还原助手：统一复用 001_schema.sql 与 002_schema_upgrade.sql。 */
final class TrendSchemaFixture {
    private TrendSchemaFixture() { }

    /** 在新建随机隔离库上按序执行完整 001 基础表与 002 增量整合脚本。 */
    static void applyFullSchema(Connection connection) {
        for (String file : List.of("001_schema.sql", "002_schema_upgrade.sql")) {
            ScriptUtils.executeSqlScript(connection,
                    new EncodedResource(new FileSystemResource("sql/" + file), StandardCharsets.UTF_8));
        }
    }

    /** 在已有 001+002 随机隔离库上追加执行 004 星潮轻量榜单指纹迁移脚本。 */
    static void applyPeriodDigestUpgrade(Connection connection) {
        ScriptUtils.executeSqlScript(connection,
                new EncodedResource(new FileSystemResource("sql/004_trend_period_digest.sql"), StandardCharsets.UTF_8));
    }

    /** 在已有 001+002 随机隔离库上追加执行 005 星潮全历史项目目录与逐期上榜派生双表脚本。 */
    static void applyRepoIndexUpgrade(Connection connection) {
        ScriptUtils.executeSqlScript(connection,
                new EncodedResource(new FileSystemResource("sql/005_trend_repo_index.sql"), StandardCharsets.UTF_8));
    }

    /** 在已有 001+002 随机隔离库上追加执行 006 星潮官方周榜/月榜轻量快照表脚本。 */
    static void applyPeriodBoardUpgrade(Connection connection) {
        ScriptUtils.executeSqlScript(connection,
                new EncodedResource(new FileSystemResource("sql/006_trend_period_boards.sql"), StandardCharsets.UTF_8));
    }

    /** 仅抓取指定表的当前 CREATE TABLE 语句，供单测验证删表回退后原地重建同结构表。 */
    static List<String> snapshotDdl(JdbcTemplate jdbc, List<String> tables) {
        List<String> ddls = new ArrayList<>(tables.size());
        for (String table : tables) {
            String ddl = jdbc.queryForObject("SHOW CREATE TABLE " + table, (rs, rowNum) -> rs.getString(2));
            ddls.add(ddl);
        }
        return ddls;
    }

    /** 按传入顺序执行已抓取的 CREATE TABLE 语句恢复被回退测例删除的表。 */
    static void restoreDdl(JdbcTemplate jdbc, List<String> ddls) {
        for (String ddl : ddls) {
            jdbc.execute(ddl);
        }
    }
}
