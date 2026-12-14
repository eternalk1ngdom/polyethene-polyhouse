-- MySQL 8.0 / TiDB Cloud 已有 001+002 库纯增量升级脚本：新增星潮 GitHub 官方周榜/月榜轻量快照表。
-- 前提：目标库已完成 002_schema_upgrade.sql（含 tool_trend_ai_repository 与 tool_trend_ai_month）。
-- 约定：
--   1. 绝不修改既有不可变日报原件 tool_trend_daily / tool_trend_report_version 或任何旧表；
--   2. 不执行 USE、不依赖存储过程/触发器，严格兼容 MySQL 8.0 与 TiDB Cloud Serverless；
--   3. 旧库未执行本脚本时，日刊/风向/资料库 100% 正常，周/月榜查询接口安全返回 BOARD_UNAVAILABLE（no-store，零 500 报错）。

CREATE TABLE `tool_trend_period_board` (
    `board_type` VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '榜单周期类型（WEEKLY 官方周榜 / MONTHLY 官方月榜）',
    `period_key` VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '期号键：周榜为 ISO 周 YYYY-Www（如 2026-W50），月榜为 YYYY-MM（如 2026-12）',
    `captured_at` DATETIME(6) NOT NULL COMMENT '上游采集开始时间（UTC）',
    `published_at` DATETIME(6) NOT NULL COMMENT '快照发布入库时间（UTC）',
    `source_url` VARCHAR(255) NOT NULL COMMENT '固定白名单上游来源 URL',
    `item_count` SMALLINT NOT NULL COMMENT '当期收录项目总数（1～25）',
    `reused_insight_count` SMALLINT NOT NULL DEFAULT 0 COMMENT '站内直接复用中文 AI 解读的条目数',
    `fresh_insight_count` SMALLINT NOT NULL DEFAULT 0 COMMENT '本次限量新补中文 AI 解读的条目数',
    `new_face_count` SMALLINT NOT NULL DEFAULT 0 COMMENT '相对站内日榜目录首次现身的慢热新面孔数',
    `payload` JSON NOT NULL COMMENT '不可变当期官方周/月榜与解读快照（不含 README 正文或模型推理过程）',
    PRIMARY KEY (`board_type`, `period_key`),
    KEY `idx_period_board_latest` (`board_type`, `period_key` DESC),
    CONSTRAINT `chk_trend_period_board` CHECK (
        `board_type` IN ('WEEKLY', 'MONTHLY')
        AND `item_count` BETWEEN 1 AND 25
        AND `reused_insight_count` >= 0
        AND `fresh_insight_count` >= 0
        AND `new_face_count` >= 0
        AND `reused_insight_count` + `fresh_insight_count` <= `item_count`
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='星潮 GitHub 官方周榜/月榜轻量快照表（纯增量、可无损回退）';

-- ============================================================================
-- 可验证回退步骤（随时可无损执行，绝不影响历史日报、AI 缓存或 005 派生索引）：
--   DROP TABLE IF EXISTS `tool_trend_period_board`;
-- ============================================================================
