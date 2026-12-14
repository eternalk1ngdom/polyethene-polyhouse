# 数据库初始化与回退

本机 MySQL 8.0 和 TiDB Cloud MySQL Compatible 共用 [001_schema.sql](../../polyhouse/sql/001_schema.sql)。先创建并明确选中一个空库，再执行脚本。脚本建立 13 张业务表、一个空屋主槽和起始发号记录。首次执行后用户表为空，应用启动时也不会自动建表或开户。

## 个人空间卡面追加迁移

卡面版本表与星潮全套增量表已统一整合至 [002_schema_upgrade.sql](../../polyhouse/sql/002_schema_upgrade.sql)（含原 `016_profile_covers.sql`），适用于已有 `001` 账号库的一次性升级；若仅需单独追加卡面表，可截取其中 `sys_profile_cover_purchase` 与 `sys_profile_cover_preference` 建表段。先核对目标库名，执行后用 SHOW CREATE TABLE 分别核对 sys_profile_cover_purchase 的联合主键、正支出约束与外键，及 sys_profile_cover_preference 的账号主键与外键。应用回退时保留两表与用户余额，避免丢失真实支出的凭证。旧版前端会显示默认窗景。迁移不发币、不购买，也无需为旧账号补行。

## 自定义登录账号先审后发增量迁移

已有 `001+002` 库上线自定义登录账号改名审核前，先备份目标库并确认 `tidb_enable_check_constraint` 开启，再按序执行 [003_username_moderation.sql](../../polyhouse/sql/003_username_moderation.sql)：采用 TiDB 兼容的“先加新 `CHECK` 约束再删旧 `CHECK` 约束”顺序，将 `sys_profile_field.kind` 与 `sys_profile_submission.kind` 放开至 `('NICKNAME','AVATAR','USERNAME')`，并补充抢注查询索引 `idx_profile_kind_value`。回退前须停写并确认两表无 `kind='USERNAME'` 行，再按脚本注释中的“先加旧约束再删新约束与索引”顺序恢复。

## 星潮日历轻量榜单指纹增量迁移（004）

已有 `001+002` 库上线星潮 v1.1.2 选日期变动标识前，先备份目标库并执行 [004_trend_period_digest.sql](../../polyhouse/sql/004_trend_period_digest.sql)：仅在 `tool_trend_daily` 追加 1 个可空列 `board_fingerprint CHAR(64) NULL`。旧库未执行该迁移时应用会自动降级为纯日期模式且零报错。

迁移完成后，新发布的日报会自动写入指纹；如需补齐此前历史旧行，可在 `polyhouse/` 下以私有环境变量提供 `DB_URL`、`DB_USERNAME`、`DB_PASSWORD` 幂等运行（先 `--dry-run` 盘点再 `--apply`）：

```powershell
java -cp $ownerClassPath com.polyethene.polyhouse.ops.TrendFingerprintBackfillCommand --dry-run
java -cp $ownerClassPath com.polyethene.polyhouse.ops.TrendFingerprintBackfillCommand --apply
# 仅在指纹算法口径变更时追加 --force 重算已有行（仍仅更新 board_fingerprint 列，不动其他业务数据）
java -cp $ownerClassPath com.polyethene.polyhouse.ops.TrendFingerprintBackfillCommand --force --apply
```

需要回退时，直接执行 `ALTER TABLE tool_trend_daily DROP COLUMN board_fingerprint;` 即可无损恢复，不影响历史不可变日报 `payload`。

## 星潮全历史项目目录与逐期上榜派生双表迁移（005）

已有 `001+002` 库上线星潮 `v1.2.0` 全历史检索、单项目轨迹与 30 日轻聚合前，先备份目标库并执行 [005_trend_repo_index.sql](../../polyhouse/sql/005_trend_repo_index.sql)：新增两张纯派生索引表 `tool_trend_repo_catalog`（去重项目目录）与 `tool_trend_repo_appearance`（逐期上榜流水），100% 兼容 MySQL 8.0 与 TiDB Cloud Serverless（无存储过程、触发器或 ngram 专有插件）。旧库未执行 `005` 时，既有日报发布与 7 日风向 100% 正常，发布后同步自动优雅降级。

迁移完成后，新发布的日报会自动同步两张派生表；历史期号可在 `polyhouse/` 下以私有环境变量提供 `DB_URL`、`DB_USERNAME`、`DB_PASSWORD` 幂等回填（先 `--dry-run` 盘点再 `--apply`）：

```powershell
java -cp $ownerClassPath com.polyethene.polyhouse.ops.TrendRepoIndexBackfillCommand --dry-run
java -cp $ownerClassPath com.polyethene.polyhouse.ops.TrendRepoIndexBackfillCommand --apply
# 如需单事务清空派生双表并按不可变原件全量重算，追加 --force
java -cp $ownerClassPath com.polyethene.polyhouse.ops.TrendRepoIndexBackfillCommand --force --apply
```

需要回退时，按序执行 `DROP TABLE IF EXISTS tool_trend_repo_appearance; DROP TABLE IF EXISTS tool_trend_repo_catalog;` 即可无损回退，绝不影响不可变日报原件与外键。

## 星潮官方周/月榜轻量快照表迁移（006）

已有 `001+002` 库上线星潮 `v1.3.0` 官方周榜/月榜低耗采编前，先备份目标库并核对 `SELECT DATABASE();`，再执行 [006_trend_period_boards.sql](../../polyhouse/sql/006_trend_period_boards.sql)：仅纯增量新增一张轻量快照表 `tool_trend_period_board`，不修改任何既有日报原件、AI 缓存表或 `005` 派生表，兼容 MySQL 8.0 与 TiDB Cloud Serverless（TiDB 需确认 `tidb_enable_check_constraint=ON`）。旧库未执行 `006` 时，日刊/风向/资料库 100% 正常，周/月榜查询接口安全返回 `BOARD_UNAVAILABLE`（`no-store`，零 500 报错）。

执行后用 `SHOW CREATE TABLE tool_trend_period_board;` 核对：
- 联合主键 `PRIMARY KEY (board_type, period_key)` 与降序索引 `idx_period_board_latest`；
- 白名单与统计守恒约束 `chk_trend_period_board`（`board_type IN ('WEEKLY','MONTHLY')`、`item_count BETWEEN 1 AND 25`、`reused_insight_count + fresh_insight_count <= item_count`）。

需要回退时，直接执行 `DROP TABLE IF EXISTS tool_trend_period_board;` 即可随时无损回退，绝不影响既有日报原件、AI 缓存与 `005` 派生索引。

## 星潮内容治理与标旗核查表迁移（007）

已有 `001+002` 库上线星潮 `v1.4.0` 自动标旗待核查与屋主双入口屏蔽前，先备份目标库并核对 `SELECT DATABASE();`，再执行 [007_trend_repo_moderation.sql](../../polyhouse/sql/007_trend_repo_moderation.sql)：仅纯增量新增单表 `tool_trend_repo_moderation`，绝不修改既有不可变日报原件、AI 缓存、`005` 派生表或 `006` 周期榜，兼容 MySQL 8.0 与 TiDB Cloud Serverless（TiDB 需确认 `tidb_enable_check_constraint=ON`）。旧库未执行 `007` 时，公开阅读与采编 100% 正常工作（零 500 错），屋主治理接口安全返回 `tableAvailable: false` 温和提示。

执行后用 `SHOW CREATE TABLE tool_trend_repo_moderation;` 核对：
- 主键 `PRIMARY KEY (repo_key)` 与索引 `idx_repo_mod_status_updated`、`idx_repo_mod_fullname`；
- 白名单约束 `chk_trend_repo_moderation`（`status IN ('PENDING_REVIEW','BLOCKED','APPROVED')` 且 `detect_source IN ('AUTO_RULE','MANUAL')`）。

需要回退时，直接执行 `DROP TABLE IF EXISTS tool_trend_repo_moderation;` 即可随时无损回退，绝不影响历史不可变快照与正式屋主数据。

## 建库与核对

1. 本机停写并备份后，在 MySQL 客户端执行 `CREATE DATABASE polyhouse_db CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;`。使用 `USE polyhouse_db;` 选中目标。TiDB Cloud 使用控制台给出的 TLS 参数连接并明确选中目标空库。
2. TiDB 执行前查看 `SHOW GLOBAL VARIABLES WHERE Variable_name IN ('tidb_enable_check_constraint','tidb_enable_foreign_key');` 和 `SELECT @@foreign_key_checks;`。要求三项均启用。TiDB 的 CHECK 默认关闭，由有权限的运维人员在目标实例按需启用。若实例无法启用，暂停导入并核对该实例的限制。[TiDB CHECK 说明](https://docs.pingcap.com/tidbcloud/constraints/) · [TiDB 外键说明](https://docs.pingcap.com/tidbcloud/foreign-key/)
3. 确认 `SELECT DATABASE();` 返回预期库且 `SHOW TABLES;` 为空。MySQL 客户端连接加 `--default-character-set=utf8mb4`，再用 `source` 执行 SQL 文件；TiDB 可用 SQL Editor 执行同一文件。客户端 GBK 默认值可能改变生成表达式元数据，使首次屋主校验拒绝。失败后核对目标库并修复原因，重新使用空库。DDL 可能分次提交。
4. 检查 13 张表、`sys_owner_bootstrap.slot=1` 的空记录及 `sys_account_sequence.next_value=1`。用 `SHOW CREATE TABLE sys_user;` 核对头像字段、约束和唯一屋主索引，用 `SHOW CREATE TABLE sys_user_growth_reward;` 核对奖励流水外键。云端先在隔离库实测约束和应用连通，再切换后端连接。

## 已有库允许创建内部用户

发布支持内部用户开户的后端前，先备份已有目标库。用 `SELECT DATABASE();` 确认当前库，用 `SHOW CREATE TABLE sys_account_creation;` 核对约束。TiDB 还需确认 `SHOW GLOBAL VARIABLES LIKE 'tidb_enable_check_constraint';` 返回 `ON`。

- 旧库只有 `chk_account_creation_role` 时，从 [001_schema.sql](../../polyhouse/sql/001_schema.sql) 文末的 `EXISTING_DATABASE_INSIDER_MIGRATION` 注释块复制两条 `ALTER TABLE`，按顺序逐条执行。先添加新约束，再移除旧约束。已有库不要重跑整份文件。
- 如果新旧约束同时存在，确认新约束允许 `USER`、`ADMIN` 和 `INSIDER` 后只执行第二条。如果已有正确的新约束且无旧约束，已完成，无需执行。其他结构或报错先核对再继续。
- 完成后再次执行 `SHOW CREATE TABLE sys_account_creation;`，确认开户角色只受新版 `chk_account_creation_role_v2` 约束，且新版约束处于启用状态。
- 需要恢复旧约束时先停写，确认 `SELECT COUNT(*) FROM sys_account_creation WHERE role = 'INSIDER';` 为零，再添加 `chk_account_creation_role`（只允许 `USER`、`ADMIN`），随后删除 `chk_account_creation_role_v2`。如果已有内部用户开户记录，保留新版约束和历史数据。

## 创建首个屋主

通过私有运行环境提供目标库的 `DB_URL`、`DB_USERNAME`、`DB_PASSWORD`。云端 JDBC 使用 TiDB 提供的证书验证配置。以下命令从 `polyhouse/` 运行，示例账号 `root` 是网站账号，和数据库连接账号独立。

```powershell
mvn -q compile dependency:build-classpath '-Dmdep.outputFile=target/owner-classpath.txt' '-DincludeScope=runtime'
$ownerClassPath = 'target/classes;' + (Get-Content -LiteralPath 'target/owner-classpath.txt' -Raw).Trim()
java -cp $ownerClassPath com.polyethene.polyhouse.ops.OwnerBootstrapCommand --create --username=root --apply
```

在交互终端依次响应 `Owner password:` 和 `Confirm owner password:`，两次输入同一个密码，输入内容不回显。空密码或两次不一致会在连接数据库前退出。命令用应用的 BCrypt 随机盐哈希，在同一事务内创建用户并写入首次初始化记录。若已有任意用户或首次初始化记录，命令拒绝创建。已有库需要核对或授予已有账号时，见[已有账号的屋主初始化](owner-bootstrap.md)。

## 备份与回退

- 停写后用 `mysqldump --single-transaction --no-tablespaces --set-gtid-purged=OFF --result-file=<备份文件> polyhouse_db` 备份本机旧库，将文件放在 Git 忽略且受访问权限保护的目录。备份含密码哈希、头像等用户数据。
- 先恢复到独立空库，核对表清单和逐表行数，再重建。若需回退，停写并保留新库快照，把旧备份恢复到独立空库后再切换连接，或者经确认重建原库名并恢复。数据库和应用版本应一起回退到匹配的基线。
- 合并前 001～009 迁移保留在 Git 提交 `50e8b9b`，用于历史库核对。已有库的增量升级应依据实际版本和结构单独安排。
