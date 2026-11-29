# 聚妙屋：当前状态与日志索引

更新时间：2026-11-29（Asia/Shanghai）。**v1.0 开发中。** 当前阶段：[v1.0-dev.30.md](docs/dev-log/v1.0-dev.30.md)。

## 当前焦点

- **dev.30 已合 `dev` 并同步 `origin/dev`**：新增默认关闭的星潮过点补采开关（`catch-up-today`）与 `CATCH_UP_PENDING` 展示、修复急停报错清空卡片 Bug 并补齐本机 `018` 列、在永久钉选区登记免密隔离验收默认触发；L1（831/613）、L2 随机真库（`TrendOnly` 64/64）及本机暂停/恢复实测全绿。

## 🔒 永久钉选区（未经用户确认禁止删除）

- **本机正式屋主**：禁清空初始化、禁在开发库跑未隔离 OWNER 夹具；凭据复用忽略的 `polyhouse/.idea/workspace.xml`（先 Inspect，勿输出）。
- **免密隔离验收默认触发**：改及 SQL/Mapper/事务/调度/鉴权或登录态回归，先自动跑 `Invoke-LocalAuth.ps1 -Action Verify` 对应随机隔离专项（`-TrendOnly/-TrendHttpOnly/-TrendBrowserOnly/-Account*Only/-ProfileModerationOnly`，现造临时库与临时屋主，不索要正式密码）；仅验本机真实库或收费 Key 时再请用户配合。
- **版本与范围红线**：后端依赖冻结（仅批 Tomcat `10.1.61`）；T5 换底/PDF/云预设已否决；云模板未接入，3D/社交不在范围；公网与线上部署须具体授权。
- **待授权与未闭环**：`main` 晋级、云端 `015/018` 迁移、平台账单对账、线上部署与 `#16` Pages 双作业首轮验收待确认；动态卡面、架构条件项及维护延后项 `#7/#8/#9/#11/#12/#13` 暂不排期；11-20 断源首故障仍缺现场证据。
- **线上基线与核心能力**：`dev` `7a422e5` → `main` `aaa4ddc`（Render/TiDB/Upstash/Pages，见[上线清单](docs/dev-log/launch-preparation.md)）；已交付认证/多端/唯一 OWNER/受控开户与资料先审后发（ADMIN 仅管 USER，历史资料待核）、视觉 1.0（[设计](docs/design/frontend-v2.md)/[回滚](docs/operations/frontend-variants.md)）、妙替 R1～R7、妙压 T1～T4（[指南](docs/guides/features.md)）、星潮雷达与 7 日简报、[前端技能](docs/operations/ui-ux-skill.md) v2.15.0。
- **常用入口**：[契约](AGENTS.md) / [README](README.md) / [设计](docs/design/blueprint-index.md) / [计划](docs/plans/README.md) / [验证](docs/operations/verification.md) / [审核](docs/operations/profile-moderation.md) / [数据库](docs/operations/database-bootstrap.md)。

## 近期阶段（滚动保留最近 4 期）

| 阶段 | 已完成摘要 |
| --- | --- |
| [dev.29](docs/dev-log/v1.0-dev.29.md) | 星潮发布台纯 CSS 晨雾弥散柔光页头统一与旧位图资产清理（已合 `dev` 并推 `origin/dev` `7a422e5`） |
| [dev.28](docs/dev-log/v1.0-dev.28.md) | 客户端断连异常静默处理与方案 B 移除前端费用卡片（已合 `dev` 并推 `origin/dev` `a912171`） |
| [dev.27](docs/dev-log/v1.0-dev.27.md) | 星潮纯前端晨雾页头、斜体日期水印与彩色日历图标（已合 `dev` 并推 `origin/dev` `a082a9c`） |
| [dev.26](docs/dev-log/v1.0-dev.26.md) | 可复用归档日历组件、星潮接入、范式 A 手输融合与单月静默收口（已合 `dev`） |

更早阶段（dev.25 ～ dev.1）及早期环境备忘完整保留于 [历史阶段总归档](docs/dev-log/ARCHIVE.md)（按需查阅，不删历史）；阶段号/提交/历史测试不等于正式发布。
