# 聚妙屋：当前状态与日志索引

更新时间：2026-12-14（Asia/Shanghai）。**v1.1.1 已上线。** 当前阶段：[v1.0-dev.41.md](docs/dev-log/v1.0-dev.41.md)。

## 当前焦点

- **dev.41（星潮 `v1.3.x` 视觉深度统一与本机数据库落地）**：U1～U4、本机 `006` 迁移、双主题真浏览器与全仓总检全绿合本地 `dev`，待确认推送与发版（[计划](docs/plans/startide-v1.3-visual-unification-and-db.md)）。

## 🔒 永久钉选区（未经用户确认禁止删除）

- **本机正式屋主**：禁清空初始化、禁在开发库跑未隔离 OWNER 夹具；凭据复用忽略的 `polyhouse/.idea/workspace.xml`（先 Inspect，勿输出）。
- **免密隔离验收默认触发**：改及 SQL/Mapper/事务/调度/鉴权或登录态回归，先自动跑 `Invoke-LocalAuth.ps1 -Action Verify` 对应随机隔离专项（`-TrendOnly/-TrendHttpOnly/-TrendBrowserOnly/-Account*Only/-ProfileModerationOnly`，现造临时库与临时屋主，不索要正式密码）；仅验本机真实库或收费 Key 时再请用户配合。
- **版本与范围红线**：后端依赖冻结（仅批 Tomcat `10.1.61`）；T5 换底/PDF/云预设已否决；云模板未接入，3D/社交不在范围；公网与线上部署须具体授权。
- **待授权与未闭环**：平台账单对账；动态卡面、架构条件项及维护延后项 `#7/#8/#9/#11/#12/#13` 暂不排期；11-20 断源首故障仍缺现场证据。
- **线上基线与核心能力**：`dev` `5113ad3` → `main` `a128192`（Render/TiDB 27 表/Upstash/Pages，见[上线清单](docs/dev-log/launch-preparation.md)）；已交付认证/多端/唯一 OWNER/受控开户与资料先审后发（ADMIN 仅管 USER，历史资料待核）、深浅色主题与视觉 1.0（[设计](docs/design/frontend-v2.md)/[回滚](docs/operations/frontend-variants.md)）、妙替 R1～R7、妙压 T1～T4（[指南](docs/guides/features.md)）、星潮雷达/7 日简报/个人卡面、[前端技能](docs/operations/ui-ux-skill.md) v2.15.0。
- **常用入口**：[契约](AGENTS.md) / [README](README.md) / [设计](docs/design/blueprint-index.md) / [计划](docs/plans/README.md) / [验证](docs/operations/verification.md) / [审核](docs/operations/profile-moderation.md) / [数据库](docs/operations/database-bootstrap.md)。

## 近期阶段（滚动保留最近 4 期）

| 阶段 | 已完成摘要 |
| --- | --- |
| [dev.40](docs/dev-log/v1.0-dev.40.md) | `v1.3.0` 官方周/月榜低耗采编（`006`）与自有年度风向（年榜）全闭环合本地 `dev`（`f5b488e`） |
| [dev.39](docs/dev-log/v1.0-dev.39.md) | 线上冷启动唤醒、全站联动刷新、登录零 401 预热与密码保存及待发总验（`dev` `c6c6656`） |
| [dev.38](docs/dev-log/v1.0-dev.38.md) | `v1.2.0` 融合卡/`005`/轨迹/资料库/30日/RSS 与两轮前端精修（`origin/dev` `21abbd8`） |
| [dev.37](docs/dev-log/v1.0-dev.37.md) | `v1.1.2` 冻榜去重、`004` 指纹、双形态日历、M3 深化、方案 A 底座与周环比（`origin/dev` `84bf4a1`） |

更早阶段（dev.36 ～ dev.1）及备忘见 [归档](docs/dev-log/ARCHIVE.md)；阶段号与历史测试不等于正式发布。
