-- MySQL 8.0 / TiDB Cloud 已有 001+002 库增量升级脚本：放开登录账号（USERNAME）先审后发约束与抢注查询索引。
-- 前提：目标库已完成 001_schema.sql 初始化（含 sys_profile_field / sys_profile_submission 及原 chk_profile_*_kind 约束）。
-- 约定：不执行 USE、不改表内既有数据、不自动在应用启动时执行；TiDB 兼容先加新 CHECK 约束再删旧 CHECK 约束，确保中途不失去字段白名单保护。

-- ============================================================================
-- 1. 升级 sys_profile_field.kind CHECK 约束，新增 USERNAME
-- ============================================================================
ALTER TABLE `sys_profile_field`
    ADD CONSTRAINT `chk_profile_field_kind_v2` CHECK (`kind` IN ('NICKNAME', 'AVATAR', 'USERNAME'));

ALTER TABLE `sys_profile_field`
    DROP CHECK `chk_profile_field_kind`;

-- ============================================================================
-- 2. 升级 sys_profile_submission.kind CHECK 约束，新增 USERNAME，并补充待审值查重索引
-- ============================================================================
ALTER TABLE `sys_profile_submission`
    ADD CONSTRAINT `chk_profile_submission_kind_v2` CHECK (`kind` IN ('NICKNAME', 'AVATAR', 'USERNAME'));

ALTER TABLE `sys_profile_submission`
    DROP CHECK `chk_profile_submission_kind`;

ALTER TABLE `sys_profile_submission`
    ADD KEY `idx_profile_kind_value` (`kind`, `status`, `proposed_value`);

-- ============================================================================
-- 可验证回退步骤（须先停写并确认 sys_profile_field / sys_profile_submission 中无 kind='USERNAME' 行）：
--   1) 核验无残留 USERNAME 记录：
--      SELECT COUNT(*) FROM `sys_profile_field` WHERE `kind` = 'USERNAME';
--      SELECT COUNT(*) FROM `sys_profile_submission` WHERE `kind` = 'USERNAME';
--   2) 先加回旧 CHECK 约束，再删除 v2 CHECK 约束与辅助索引（保持中途始终受约束保护）：
--      ALTER TABLE `sys_profile_submission`
--          ADD CONSTRAINT `chk_profile_submission_kind` CHECK (`kind` IN ('NICKNAME', 'AVATAR'));
--      ALTER TABLE `sys_profile_submission`
--          DROP CHECK `chk_profile_submission_kind_v2`;
--      ALTER TABLE `sys_profile_submission`
--          DROP INDEX `idx_profile_kind_value`;
--      ALTER TABLE `sys_profile_field`
--          ADD CONSTRAINT `chk_profile_field_kind` CHECK (`kind` IN ('NICKNAME', 'AVATAR'));
--      ALTER TABLE `sys_profile_field`
--          DROP CHECK `chk_profile_field_kind_v2`;
-- ============================================================================
