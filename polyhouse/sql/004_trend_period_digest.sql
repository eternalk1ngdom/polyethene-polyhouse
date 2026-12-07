-- MySQL 8.0 / TiDB Cloud 已有 001+002 库极轻增量升级脚本：为星潮公开日报指针补充单期榜单指纹列。
-- 前提：目标库已完成 002_schema_upgrade.sql（含 tool_trend_daily 表）。
-- 约定：不执行 USE、不改表内既有数据、不自动在应用启动时执行；旧库未执行本脚本时应用自动优雅降级。
-- 历史旧行回填：执行完本脚本后，新发布日报自动写入 board_fingerprint；历史旧行（board_fingerprint IS NULL）
--               未回填前默认按普通更新日展示，可通过应用运维入口调用 TrendArchiveService.backfillMissingFingerprints 幂等补齐。

-- ============================================================================
-- 1. tool_trend_daily 追加 1 个可空指纹列（仅 64 字节，单月 32 行查询 < 3 KB）
-- ============================================================================
ALTER TABLE `tool_trend_daily`
    ADD COLUMN `board_fingerprint` CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL
        COMMENT '当期已发布榜单的 64 位 SHA-256 严格内容指纹（rankNum+repoKey+starsAdded），供月历秒级识别同榜日';

-- ============================================================================
-- 可验证回退步骤（随时可无损执行，不影响历史不可变日报 payload 与外键）：
--   ALTER TABLE `tool_trend_daily`
--       DROP COLUMN `board_fingerprint`;
-- ============================================================================
