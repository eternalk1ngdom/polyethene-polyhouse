-- MySQL 8.0 / TiDB Cloud 已有 001+002 库极轻增量升级脚本：新增星潮全历史项目目录与逐期上榜派生双表。
-- 前提：目标库已完成 002_schema_upgrade.sql（含 tool_trend_daily 与 tool_trend_report_version）。
-- 约定：
--   1. 不可变日报原件 tool_trend_daily + tool_trend_report_version 仍是唯一事实源；本脚本两表为纯派生索引，随时可无损重建或 DROP 回退；
--   2. 不执行 USE、不改既有表结构与数据、不依赖存储过程/触发器/ngram 插件，兼容 MySQL 8.0 与 TiDB Cloud Serverless；
--   3. 旧库未执行本脚本时，日报发布与 7 日风向 100% 正常运行，发布同步捕获表不存在异常安全跳过。
-- 历史数据回填：执行本脚本后，使用独立运维命令 TrendRepoIndexBackfillCommand（先 --dry-run 再 --apply）一键幂等补齐历史期号。

-- ============================================================================
-- 1. 去重项目目录表：支撑全站「开源资料库」秒级检索、专题筛选与潜力新星过滤
-- ============================================================================
CREATE TABLE `tool_trend_repo_catalog` (
    `repo_key` VARCHAR(160) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '规范稳定去重键（id:<githubId> 或小写 name:<owner/repo>）',
    `repository_id` VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT 'GitHub 数字稳定编号，缺失为 NULL',
    `full_name` VARCHAR(160) NOT NULL COMMENT '最近一次现身时的仓库全名 owner/repo',
    `repo_url` VARCHAR(255) NOT NULL COMMENT '已校验的 GitHub HTTPS 仓库链接',
    `first_period_date` DATE NOT NULL COMMENT '站内首次有效上榜日期（北京时间）',
    `latest_period_date` DATE NOT NULL COMMENT '站内最近一次有效上榜日期（北京时间）',
    `effective_days` INT NOT NULL COMMENT '累计有效上榜天数（仅统计 UPDATED 有效更新日，免疫冻榜虚增）',
    `best_rank` SMALLINT NOT NULL COMMENT '历史有效上榜最高排名（1 最高）',
    `latest_rank` SMALLINT NOT NULL COMMENT '最近一次有效上榜排名',
    `latest_total_stars` BIGINT NULL COMMENT '最近一次有效上榜时的总星标数，未知为 NULL',
    `peak_stars_added` BIGINT NULL COMMENT '历史有效上榜期间单日峰值新增星标，未知为 NULL',
    `latest_stars_added` BIGINT NULL COMMENT '最近一次有效上榜时的单日新增星标，未知为 NULL',
    `primary_language` VARCHAR(64) NULL COMMENT '主要编程语言，未知为 NULL',
    `latest_category` VARCHAR(32) NULL COMMENT '最近一次有效解读所属 8 大技术赛道代号，未分类为 NULL',
    `has_insight` TINYINT(1) NOT NULL DEFAULT 0 COMMENT '是否至少拥有过一次可用中文 AI 解读（1 是 / 0 否）',
    `is_rising_star` TINYINT(1) NOT NULL DEFAULT 0 COMMENT '按最新有效快照判定的早期潜力仓标记（1 是 / 0 否）',
    `latest_definition` VARCHAR(300) NULL COMMENT '最近一次中文一句定位摘要，供资料库展示与关键词检索',
    `description` VARCHAR(500) NULL COMMENT 'GitHub 原始项目简介截断副本，供资料库关键词检索',
    `updated_at` DATETIME(6) NOT NULL COMMENT '派生索引最近同步时间（UTC）',
    PRIMARY KEY (`repo_key`),
    KEY `idx_catalog_latest` (`latest_period_date` DESC, `best_rank` ASC),
    KEY `idx_catalog_cat_lang` (`latest_category`, `primary_language`, `latest_period_date` DESC),
    KEY `idx_catalog_rising` (`is_rising_star`, `latest_period_date` DESC),
    KEY `idx_catalog_fullname` (`full_name`),
    CONSTRAINT `chk_trend_repo_catalog` CHECK (
        `effective_days` >= 1
        AND `best_rank` BETWEEN 1 AND 25
        AND `latest_rank` BETWEEN 1 AND 25
        AND `first_period_date` <= `latest_period_date`
        AND `has_insight` IN (0, 1)
        AND `is_rising_star` IN (0, 1)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='星潮去重开源项目派生目录表（可由不可变日报原件无损重建）';

-- ============================================================================
-- 2. 逐期上榜流水表：支撑单项目「站内历史轨迹」与 30 日多周期轻聚合（免读大 JSON）
-- ============================================================================
CREATE TABLE `tool_trend_repo_appearance` (
    `repo_key` VARCHAR(160) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '规范稳定去重键（与 catalog 主键一致）',
    `period_date` DATE NOT NULL COMMENT '日报北京时间日期',
    `full_name` VARCHAR(160) NOT NULL COMMENT '当期仓库全名 owner/repo',
    `rank_num` SMALLINT NOT NULL COMMENT '当期榜单名次（1～25）',
    `total_stars` BIGINT NULL COMMENT '当期总星标数，未知为 NULL',
    `stars_added` BIGINT NULL COMMENT '当期新增星标数，未知为 NULL',
    `primary_language` VARCHAR(64) NULL COMMENT '当期主语言，未知为 NULL',
    `category` VARCHAR(32) NULL COMMENT '当期有效解读赛道代号，未分类为 NULL',
    `insight_status` VARCHAR(16) NOT NULL COMMENT '当期解读状态（ANALYZED/REUSED/STALE 等）',
    `board_status` VARCHAR(16) NOT NULL COMMENT '当期榜单变动状态（UPDATED 有效更新 / UNCHANGED 同榜冻榜）',
    `duplicate_of_date` DATE NULL COMMENT '仅 UNCHANGED 时非空，指向本轮连续同榜的首发有效更新日',
    `is_rising_star` TINYINT(1) NOT NULL DEFAULT 0 COMMENT '当期快照是否命中早期潜力新星规则（1 是 / 0 否）',
    PRIMARY KEY (`repo_key`, `period_date`),
    KEY `idx_appearance_date` (`period_date` DESC, `rank_num` ASC),
    KEY `idx_appearance_fullname` (`full_name`, `period_date` DESC),
    CONSTRAINT `chk_trend_repo_appearance` CHECK (
        `rank_num` BETWEEN 1 AND 25
        AND `board_status` IN ('UPDATED', 'UNCHANGED')
        AND ((`board_status` = 'UPDATED' AND `duplicate_of_date` IS NULL)
            OR (`board_status` = 'UNCHANGED' AND `duplicate_of_date` IS NOT NULL))
        AND `is_rising_star` IN (0, 1)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='星潮逐期上榜轻量流水派生表（可由不可变日报原件无损重建）';

-- ============================================================================
-- 可验证回退步骤（随时可无损执行，绝不影响历史不可变日报原件与外键）：
--   DROP TABLE IF EXISTS `tool_trend_repo_appearance`;
--   DROP TABLE IF EXISTS `tool_trend_repo_catalog`;
-- ============================================================================
