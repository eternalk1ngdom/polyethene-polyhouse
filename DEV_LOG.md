# 聚妙屋：当前状态与日志索引

更新时间：2026-12-04（Asia/Shanghai）。**v1.1 待发布。** 当前阶段：[v1.0-dev.35.md](docs/dev-log/v1.0-dev.35.md)。

## 当前焦点

- **dev.35（v1.1 集成到 dev）**：星潮截断/连接池、门面/Node 24、`username` 审核（`003`）、卡面秒出、90 分钟窗口、详情排版、成长/切页提速及上线前体检排雷（自动简报防误杀、Hash 分享/跳转、限流缓存与前端微瑕）均已合入本地 `dev`；待推 `origin/dev`、云端 `003` 与授权后合 `main`。

## 🔒 永久钉选区（未经用户确认禁止删除）

- **本机正式屋主**：禁清空初始化、禁在开发库跑未隔离 OWNER 夹具；凭据复用忽略的 `polyhouse/.idea/workspace.xml`（先 Inspect，勿输出）。
- **免密隔离验收默认触发**：改及 SQL/Mapper/事务/调度/鉴权或登录态回归，先自动跑 `Invoke-LocalAuth.ps1 -Action Verify` 对应随机隔离专项（`-TrendOnly/-TrendHttpOnly/-TrendBrowserOnly/-Account*Only/-ProfileModerationOnly`，现造临时库与临时屋主，不索要正式密码）；仅验本机真实库或收费 Key 时再请用户配合。
- **版本与范围红线**：后端依赖冻结（仅批 Tomcat `10.1.61`）；T5 换底/PDF/云预设已否决；云模板未接入，3D/社交不在范围；公网与线上部署须具体授权。
- **待授权与未闭环**：次日 06:20～07:55 外部唤醒实测、满 3 天 7 日简报首跑、平台账单对账、独立根站按需同步；动态卡面、架构条件项及维护延后项 `#7/#8/#9/#11/#12/#13` 暂不排期；11-20 断源首故障仍缺现场证据。
- **线上基线与核心能力**：`dev` `5113ad3` → `main` `a128192`（Render/TiDB 27 表/Upstash/Pages，见[上线清单](docs/dev-log/launch-preparation.md)）；已交付认证/多端/唯一 OWNER/受控开户与资料先审后发（ADMIN 仅管 USER，历史资料待核）、深浅色主题与视觉 1.0（[设计](docs/design/frontend-v2.md)/[回滚](docs/operations/frontend-variants.md)）、妙替 R1～R7、妙压 T1～T4（[指南](docs/guides/features.md)）、星潮雷达/7 日简报/个人卡面、[前端技能](docs/operations/ui-ux-skill.md) v2.15.0。
- **常用入口**：[契约](AGENTS.md) / [README](README.md) / [设计](docs/design/blueprint-index.md) / [计划](docs/plans/README.md) / [验证](docs/operations/verification.md) / [审核](docs/operations/profile-moderation.md) / [数据库](docs/operations/database-bootstrap.md)。

## 近期阶段（滚动保留最近 4 期）

| 阶段 | 已完成摘要 |
| --- | --- |
| [dev.34](docs/dev-log/v1.0-dev.34.md) | 全站深浅色与星潮夜读、首入提速、全量体检及 TiDB `002`/Render/`main` `a128192` 云端上线 |
| [dev.33](docs/dev-log/v1.0-dev.33.md) | 星潮四层缓存/限流治理与 `Test-Quiet.ps1` agent 自动挂载（本地 `dev` `808c1c4`） |
| [dev.32](docs/dev-log/v1.0-dev.32.md) | 发布台自动同步任务、历史简报联动、白名单修复与读写限流分离（`ef0266a`） |
| [dev.31](docs/dev-log/v1.0-dev.31.md) | 星潮阅读页晨雾页头、升级开源日刊/七日风向与多日上榜折叠（`32b687c`） |

更早阶段（dev.30 ～ dev.1）及备忘见 [归档](docs/dev-log/ARCHIVE.md)；阶段号与历史测试不等于正式发布。
