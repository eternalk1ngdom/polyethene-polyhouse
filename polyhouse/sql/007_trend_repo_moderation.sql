-- MySQL 8.0 / TiDB Cloud 已有 001+002 库纯增量升级脚本：新增星潮开源仓库内容治理与标旗队列单表。
-- 前提：目标库已完成 001_schema.sql 与 002_schema_upgrade.sql（推荐已迁 005/006；未迁 005 时亦不阻塞建表）。
-- 约定：
--   1. 绝不修改既有不可变日报原件 tool_trend_daily / tool_trend_report_version / tool_trend_period_board 或任何旧表；
--   2. 不执行 USE、不依赖存储过程/触发器，严格兼容 MySQL 8.0 与 TiDB Cloud Serverless；
--   3. 旧库未执行本脚本时，公开阅读与采编 100% 正常工作（零 500 报错），屋主治理接口安全返回 tableAvailable=false 温和提示。

CREATE TABLE `tool_trend_repo_moderation` (
    `repo_key` VARCHAR(220) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '规范仓库主键：优先 id:<repositoryId>，缺失 ID 时回退 name:<小写fullName>',
    `repository_id` VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT 'GitHub 仓库稳定数字 ID（允许为空，用于跨改名识别）',
    `full_name` VARCHAR(200) NOT NULL COMMENT '仓库全名 owner/repo（用于展示、手动屏蔽与无 ID 兜底匹配）',
    `status` VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '治理状态（PENDING_REVIEW 待核查 / BLOCKED 已屏蔽 / APPROVED 已放行）',
    `detect_source` VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '记录来源（AUTO_RULE 规则自动标旗 / MANUAL 屋主手动操作）',
    `matched_signals` VARCHAR(255) NULL COMMENT '命中的确定性规则证据摘要（多条以中文顿号分隔）',
    `note` VARCHAR(255) NULL COMMENT '屋主核查或手动屏蔽备注（可选）',
    `first_seen_date` DATE NULL COMMENT '站内首次现身期号日期（北京时间，可选）',
    `created_at` DATETIME(6) NOT NULL COMMENT '首次入队或创建时间（UTC）',
    `updated_at` DATETIME(6) NOT NULL COMMENT '最近更新时间（UTC）',
    `reviewed_at` DATETIME(6) NULL COMMENT '屋主最后一次人工拍板时间（UTC，待核查时为 NULL）',
    PRIMARY KEY (`repo_key`),
    KEY `idx_repo_mod_status_updated` (`status`, `updated_at` DESC),
    KEY `idx_repo_mod_fullname` (`full_name`),
    CONSTRAINT `chk_trend_repo_moderation` CHECK (
        `status` IN ('PENDING_REVIEW', 'BLOCKED', 'APPROVED')
        AND `detect_source` IN ('AUTO_RULE', 'MANUAL')
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='星潮开源仓库内容治理与标旗核查表（纯增量、可无损回退）';

-- ============================================================================
-- 可验证回退步骤（随时可无损执行，绝不影响不可变历史日报、AI 缓存、005 索引或 006 周期榜）：
--   DROP TABLE IF EXISTS `tool_trend_repo_moderation`;
-- ============================================================================
