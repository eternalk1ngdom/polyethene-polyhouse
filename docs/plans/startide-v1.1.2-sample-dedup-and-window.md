# 星潮（StarTide）v1.1.2 演进计划书（定稿）：样本去重、变动标识与七日风向深化

> **计划状态**：已完成全链路深度对齐并正式落盘定稿（2026-12-08，归属阶段 [dev.37](../dev-log/v1.0-dev.37.md)）。  
> **基准与交付边界**：基于 `dev` `025451c` / `main` `358d520`（`v1.0-dev.36` 与 `v1.1.1` 收口）；本计划全部实施闭环（M1～M4）**仅合入与集成至 `dev`，暂不合入或推送 `main`**。

---

## 一、已拍板核心决议总览（10 项全量定案）

| 序号 | 决策维度 | 最终拍板口径 |
| --- | --- | --- |
| 1 | **版本与日志节奏** | 先在 `M0` 干净收口 `v1.1.1`（补齐 `CHANGELOG.md` 与 `v1.1.md`）并冻结 `v1.0-dev.36.md`、切分 `v1.0-dev.37.md`；本次包含第一、二、三层全部改动，定号 **`v1.1.2`**，仅推进 `dev` 暂不推 `main` |
| 2 | **冻榜未更新判定** | **严格同榜才去重（2026-12-08 真实数据修订）**：按稳定 `repoKey` 对比，条目数相同且每个名次 `rankNum` 对应的稳定 `repoKey` 顺序 100% 一致即判 `UNCHANGED`；成员、条目数或名次任一变动即算有效更新日 `UPDATED`。刻意排除会随滚动 24 小时实时微调的 `starsAdded`（实测 GitHub 真实冻榜期成员与排名纹丝不动但 `starsAdded` 仍在波动） |
| 3 | **七日窗口口径** | **有界弹性有效窗口**：从 `anchorDate` 往回跳过冻榜日与缺采日，**收齐 7 份独立有效日榜即停止，最多回溯 10 个自然日硬刹车**（正常情况精准 7 天，偶发 1～3 天冻榜/缺采自动补足，超 10 天硬停保时效）；样本档位与简报门槛按有效份数（`<3` / `3~4` / `≥5`）判定 |
| 4 | **单日日报异动** | **同榜日页面静默去虚增**：页头同行胶囊标「与 MM-DD 同榜」并附一键「跳至 MM-DD 更新日」入口（严格 `Δy = 0px` 零跳动），元数据行显示「较 MM-DD 榜单无变动」，当期条目不虚增连榜也不重挂「新上榜」标；次日恢复更新时自动跳过同榜日按有效更新序列衔接 |
| 5 | **AI 简报省费与沿用** | **样本未变时自动无缝沿用**：今日冻榜且按 10 日弹性窗去重后实际纳入的有效榜单集合与上一有效日完全一致时，自动串联任务零费用跳过；读者查看今日七日风向直接展示上期简报并温和标明「与 MM-DD 样本一致 · 沿用」 |
| 6 | **月历底层数据层** | **新增极轻增量迁移 `004_trend_period_digest.sql`**：在 `tool_trend_daily` 仅追加 1 个可空列 `board_fingerprint CHAR(64) NULL`（单期自身不可变、永不脏数据，单月查 32 行 < 3 KB 毫秒级），旧库未迁移时优雅降级，提供历史旧行幂等回填脚本 |
| 7 | **选日期日历视觉** | **策略 1 · 极简双形态**：更新日用实心蓝点 `●`、同榜日用空心细环 `○`（日号略柔化仍可点）；当月有同榜日时底栏自动出现精简统计与 `● 更新 ○ 同榜` 图例，无同榜日时零噪音；`ArchiveDatePicker` 保持零星潮业务耦合 |
| 8 | **左右翻期交互** | `[ ‹ ]` `[ › ]` **仍逐期切换**（不隐藏任何真实归档），翻到同榜日时借助页头「跳至 MM-DD 更新日」入口一键跳转 |
| 9 | **第三层功能菜单** | 纳入 **5 项核心深化**（全历史站内中文 AI 精读直达、窗口样本脉搏条 + 多日仓库轨迹点阵、本周爆发黑马榜、编程语言风向 + 换血率、周环比趋势 + AI 简报跨周视野）；“一键复制 Markdown 摘要”暂不纳入，转入远期储备 |
| 10 | **爆发黑马口径与版面** | **严格互补 + 独立分节**：作为独立精简板块（默认展示前 5）扫读免点击；与「多日上榜仓库」零重复（优先收窗口内仅上榜 1 天的单日爆发奇兵，不足 5 项时补录未出现在多日展示前排的 2 日爆发仓） |

---

## 二、架构总览与核心算法设计

### 1. 数据流全景

```mermaid
flowchart TD
    Raw["已发布不可变日报<br/>tool_trend_daily + tool_trend_report_version<br/>（原始归档绝不删除）"] --> Digest["004 轻量单列<br/>board_fingerprint CHAR(64)"]
    Digest --> Periods["月历状态接口<br/>GET /api/trend/periods?month=YYYY-MM<br/>（32 行指纹 < 3KB，实时邻期比对）"]
    Raw --> Differ["TrendSnapshotDiffer<br/>无状态严格同榜判定<br/>（条目数 + rankNum + 稳定 repoKey）"]
    Differ --> Window2A["2A 有界弹性聚合 TrendWindowAggregator<br/>目标 7 份有效更新 · 最长 10 日硬刹车<br/>（附带无重叠上期有效窗周环比）"]
    Differ --> Presence["单日异动 TrendPresenceCalculator<br/>同榜日静默去虚增 · 次日跳过同榜衔接"]
    Window2A --> Briefing2B["2B 简报输入 TrendBriefingInputBuilder<br/>去锚点内容指纹 · 同样本跨日无缝沿用<br/>注入黑马与周环比线索（单次调用不增费）"]
```

### 2. 严格同榜指纹与比较算法（`TrendSnapshotDiffer`）

- **稳定仓库键**：复用现有 `TrendWindowIdentity`，优先使用 GitHub 稳定 `repositoryId`，缺失时安全回查窗口内唯一映射或退化为小写 `owner/repo`（免疫仓库改名误判）。
- **单期独立指纹 `boardFingerprint(TrendReportVO)`**（供 `004` 迁移落库与月历秒比）：
  - 仅对按 `rankNum` 升序排列的每一条取 `rankNum|repoKey` 拼接后做 `SHA-256`；
  - 刻意排除 `reportId`、`periodKey`、`capturedAt`、`publishedAt`、滚动 24 小时实时微调的 `starsAdded`、`totalStars`、`forksCount`、`insight` 与 `insightStatus`。
- **完整对象严格同榜比对 `isSameBoard(TrendReportVO earlier, TrendReportVO later, idsByName)`**（供 2A、2B、单日异动在内存中进行精细核对）：
  1. 两者非空且条目数必须相等；
  2. 同一排名位置 `i` 的 `rankNum` 与规范稳定 `repoKey` 100% 一致；
  3. 忽略会随滚动 24 小时微调的 `starsAdded` 与元信息，只要成员、条目数或名次顺序出现任一变动，即判为有效更新日 `UPDATED`。
- **修订记录（2026-12-08）**：本机真实历史数据（`2026-11-21～12-04` 连续 13 期与 `2026-12-06`）实测表明，GitHub Trending 真实冻榜期间条目数、名次与成员 100% 纹丝不动，但页面上的滚动 24 小时 `starsAdded` 仍在实时微调；旧口径将 `starsAdded` 纳入指纹与同榜比对导致真实冻榜 0 命中。据此去掉 `starsAdded`，并通过 `TrendFingerprintBackfillCommand --force --apply` 重算历史 `board_fingerprint` 列。

### 3. 「7 份有效更新 · 最长 10 日硬刹车」有界弹性窗口算法

1. **扫描区间**：给定 `anchorDate`，后端单次查询 `[anchorDate - 9 .. anchorDate]`（共 10 个自然日）的已发布日报；若计算周环比（M4），单次查询 `[anchorDate - 19 .. anchorDate]`（共 20 个自然日，毫秒级且走现有 5 分钟进程内热点缓存）。
2. **折合与归并**：
   - 将窗口内按日期**升序**扫描（从早到晚）去重识别出每个有效更新日（首发日）与其后续的同榜日；再从 `anchorDate` 向过去**倒序**收录独立有效更新份数；
   - **特例处理**：若 `anchorDate` 本身是冻榜日（例如 `12-06` 与 `12-05` 同榜），则 `12-06` 归并至首发日 `12-05` 共同构成“第 1 份有效更新”，继续往前收齐余下 6 份有效更新；
   - 收齐 **7 份有效更新** 或触达 **`anchorDate - 9`（第 10 个自然日）** 立即停止！
   - 实际窗口边界：`windowEnd = anchorDate`，`windowStart` = 实际纳入的最早有效更新日（若未凑满 7 份且触达 10 日上限，则为 `max(earliestAvailableIn10Days, anchorDate - 9)`；正常 7 天满勤时精确为 `anchorDate - 6`）。
3. **无重叠上期有效窗（供 M4 周环比）**：
   - 锚点定为 `prevAnchor = currentWindowStart.minusDays(1)`，沿用完全相同的「收齐 7 份有效更新 · 最长回溯 10 个自然日」规则；
   - 保证本期与上期**严格零重叠**；仅当上期 `effectiveDays >= 3` 时才输出周环比指标，否则 `previousWindowComparison = null`（前端静默回退，绝不显示残缺空框）。
4. **数据库 `tool_trend_briefing` 兼容核验**：
   - 既有表 CHECK 约束为 `window_start <= window_end` 且 `covered_days BETWEEN 3 AND 7`——将 `covered_days` 语义自然对齐为“实际纳入的有效独立榜单份数（3～7）”，**100% 兼容既有表结构与约束，零 DDL 破坏**！

### 4. 同样本跨日无缝沿用（AI 简报省费闭环）

- 在 `TrendBriefingInputBuilder` 中，将指纹拆清语义：生成 `contentFingerprint`（由实际纳入的有效更新日列表 + 去重聚合统计 + 候选仓库摘要 + 周环比/黑马摘要决定，**剥离纯日历 `anchorDate` 包装**）。
- 当 `anchorDate` 为冻榜日（`duplicateOfDate != null`），且按 10 日弹性窗算出的 `contentFingerprint` 与 `duplicateOfDate`（例如 `12-05`）库中已存有效简报的指纹、模型、规则完全一致时：
  - **读者端 `GET /api/trend/briefing`**：直接返回 `status = "READY"`，附带可选字段 `inheritedFromDate = "2026-12-05"`（旧前端忽略不报错，新前端顶部温和展示 `与 12-05 样本一致 · 直接沿用`）；
  - **自动串联任务 `generateForScheduled`**：零费用返回 `REUSED_UNCHANGED`，不触发任何 DeepSeek 调用；
  - **屋主发布台 `TrendBriefingControl.vue`**：显示状态「已沿用（12-05）」，主按钮置灰防误触重复付费。

---

## 三、视觉与交互规范（第二层 + 第三层）

### 1. 归档日历公共组件 `ArchiveDatePicker.vue`（零业务耦合扩展）

- 在 `polyhouse-web/src/core/calendar.ts` 扩展纯类型与网格构建参数：
  - 新增 `ArchiveDateMarkerTone = 'solid' | 'hollow'`（预留 `'accent'` 扩展位）与 `ArchiveDateMarker { tone: ArchiveDateMarkerTone; label?: string }`；
  - `CalendarDayCell` 新增 `markerTone: ArchiveDateMarkerTone | null` 与 `markerLabel: string | null`；
  - `MonthGridResult` 新增 `hollowCount`（或按形态统计数）辅助底栏智能汇总。
- 在 `ArchiveDatePicker.vue` 新增通用可选 Props：`dateMarkers?: ReadonlyMap<string, ArchiveDateMarker> | null`、`legendItems?: readonly { tone: ArchiveDateMarkerTone; label: string }[]`。
- **双通道视觉样式（深浅色主题无缝跟随 `--adp-*` / `--st-*`）**：
  - `solid`（更新日）：现有实心圆点 `4.5px`（`background: var(--adp-accent)`）；
  - `hollow`（同榜日）：空心细环 `5.5px`（`border: 1.5px solid var(--adp-ink-muted); background: transparent`），日号略微降权（`opacity: 0.78`，仍保持 ≥ 4.5:1 对比度与完整可点击态）；
  - `aria-label` 与 `title` 携带完整语义（如 `2026-12-06，与 12-05 榜单一致（未刷新）`）；
  - **底栏智能降噪**：当月无 `hollow` 日时维持原样 `本月 N 期有日报`；有同榜日时显示 `本月 8 期 · 6 更新 · 2 同榜` 与紧凑图例 `● 更新  ○ 同榜`。
- **高亮带动态跟随**：在星潮切到「七日风向」时，`ArchiveDatePicker` 的 `highlightRange` 优先使用后端返回的真实 `{ start: windowStats.windowStart, end: windowStats.windowEnd }`（加载前先用 7 天默认兜底），直观呈现 7～10 天实际弹性窗口。

### 2. 日报界面 `TrendView.vue`（严守 `Δy = 0px` 零跳动）

- **页头 `.head-title` 同行胶囊**：当 `report.boardStatus === 'UNCHANGED'` 时，在 `开源日刊` 右侧同行展示柔和雾灰胶囊 `与 MM-DD 同榜`，紧随一个同高轻链接 `看更新日`（或点击胶囊弹出简洁无障碍浮层/popover，兼顾手机触屏与键盘操作，说明原因并提供跳至 `duplicateOfDate` 按钮）；不另起一行，确保 `2026-12-05 ↔ 2026-12-06` 切换时 `Δy = 0px`。
- **元数据行与工具栏**：
  - 将 `今日新上榜 0 个` 替换为 `较 MM-DD 榜单无变动`；
  - 工具栏「只看新面孔」保持常驻占位禁用态，提示 `本期榜单与 MM-DD 一致`；
  - 当期项目列表静默隐藏新上榜与连榜徽标（不虚增连榜、不误导新上榜），昨日退榜折叠区同样隐藏。

### 3. 七日风向界面 `TrendWindowOverview.vue`（5 项核心深化版面布局）

整体坚持**紧凑、呼吸感、零重型图表库（纯 CSS / 极简内联 SVG）**，自上而下排布如下：

1. **顶部页头 `window-head`**：
   - 标题右侧胶囊清晰表达有效样本与实际跨度：
     - 满 7 天正常：`覆盖 7/7 有效日`
     - 触发弹性回溯：`7 份有效更新 · 跨 9 日`（悬停/口径区展开可见 `2 天同榜已去重`）
     - 触达 10 日上限仍未满 7 份：`4/7 有效更新 · 已达 10 日上限`（带 `观察中` / `样本偏少` 色调）
2. **「窗口样本脉搏条」（紧贴页头下方，约 64px 紧凑卡片）**：
   - 横排 7～10 个日槽（手机端优雅折行或自适应等宽，零横向溢出），每格显示 `MM-DD` + 状态微符（`● +N` 有效更新与新面孔数、`○ 同榜` 空心环、`· 缺采` 虚线浅灰）；点击任意有归档的日槽直接跳入该期日报！
3. **AI 风口速览 `TrendWindowBriefing.vue`**：
   - 若为跨日沿用，顶部柔和补充 `与 MM-DD 样本一致 · 沿用`；
   - **所有实名证据仓库均直达站内精读页**（基于 `latestAppearedDate`，不再因 `!inAnchorDay` 强制外跳 GitHub；对非锚点日项目附轻量期号提示如 `12-04 期` 并保留右上角小外链图标）。
4. **4 格 KPI 条（维持 4 格经典版型不破版）+ 口径说明折叠条**：
   - 第 1 格「去重独立仓库」副文融入**榜单换血率**（如 `平均每有效日换新 42% · 累计 152 人次`），若 M4 周环比就绪则附温和变化徽标（如 `较上期 +12%`）；
   - 其余 3 格保持「已分类仓库 / 多日上榜仓库 / 有效涨星样本」。
5. **「分类分布」+ 紧凑「编程语言风向」**：
   - 保留现有分类堆叠条与 2 列分类卡片；
   - M4 就绪后，分类卡片上的趋势徽标优先展示更有说服力的**周环比**（`较上期 +8%`，悬停显示上期有效窗日期区间与严谨百分点），不足两期时平滑沿用现有口径；
   - 分类代表项目芯片全量支持**站内精读直达**（使用 `latestAppearedDate`）；
   - 在分类区下方新增紧凑的**「编程语言风向」**条（复用 `languageColors.ts`：单条堆叠占比条 + Top 6 语言圆点图例，高度仅 ~90px，100% 覆盖未解读与资料清单项目）。
6. **「本周爆发黑马（Top 5）」（独立精简板块，与多日上榜零重复）**：
   - 紧接其后、扫读免点击，聚焦窗口内只上榜 1 天（不足 5 项时补录未入多日展示前排的 2 日项目）但单日峰值涨星/排名突出的新星；
   - 每行紧凑展示：峰值排名 `#02`、项目名（直达站内精读页）+ 分类/语言标签 + 一句话导语、单日爆发日期（如 `12-04 爆发`）与峰值涨星 `+2,480★`。
7. **「多日上榜仓库」（升级「轨迹点阵」+ 全站内直达）**：
   - 把原 `上榜日 12-06、12-05、12-03` 纯文字升级为**紧凑的 7～10 格微型在榜轨迹点阵**（与顶部脉搏条纵向对齐时间轴：实心高亮格=在榜且悬停/焦点读出 `12-05 · 第 3 名 · +1,120★`，空心格=同榜折合，浅底格=未在榜/缺采），一眼看清“爬坡冲刺”还是“冲高退潮”；
   - 点击项目名一律直达 `latestAppearedDate` 对应的站内中文精读详情页，从详情点「返回七日风向」丝滑返回原窗口锚点！

---

## 四、分闭环实施路线图（M0 → M4，仅集成至 `dev`）

| 闭环 | 独立分支名（均基于 `dev`） | 核心改动范围 | 向下兼容与回退策略 | 必需验证（按 `AGENTS.md` 实跑） |
| --- | --- | --- | --- | --- |
| **M0 · 版本收口与立项切分** | `docs/v1.1.1-closeout-and-plan` | 补录 `dev.36` 全栈排雷 13 项进 `CHANGELOG.md` 与 `docs/releases/v1.1.md`，归档 `[1.1.1]`；冻结 `v1.0-dev.36.md` 并新建 `v1.0-dev.37.md`；将本定稿计划落盘至 `docs/plans/startide-v1.1.2-sample-dedup-and-window.md` 并登记 `docs/plans/README.md` | 纯文档改动，零代码影响 | `.\polyhouse\scripts\Test-Quiet.ps1 -Scope Context` + 相对链接与 `git diff` 核查（不跑 Maven/npm） |
| **M1 · 后端冻榜去重与 10 日弹性窗内核** | `feat/v1.1.2-sample-dedup-core` | 新增 `TrendSnapshotDiffer`；升级 `TrendWindowAggregator`（7 份有效更新 / 最长 10 日硬刹车、`effectiveDays`/`naturalSpanDays`/`duplicateDates`/`effectiveDates`/`dailyPulse`）；升级 `TrendPresenceCalculator`（识别 `UNCHANGED`、同榜日静默去虚增、次日跳过同榜衔接）；升级 `TrendBriefingInputBuilder` & `TrendBriefingService`（按 `effectiveDays >= 3`、去锚点 `contentFingerprint`、同样本跨日无缝沿用 `inheritedFromDate` + 自动任务 `REUSED_UNCHANGED` 省费）；全部 VO 保留旧构造器兼容 | 仅追加可选 VO 字段，零 SQL 变更；前端未改前旧版客户端仍可正常解码运行 | `Test-Quiet.ps1 -Scope Backend` + 红绿复核（表驱动覆盖单日冻榜、连冻 3 天、冻榜+缺采混合触达 10 日刹车、仅涨星刷新不误杀、仓库改名、同样本简报零费用沿用）+ L2 `Invoke-LocalAuth.ps1 -Action Verify -TrendOnly` |
| **M2 · `004` 轻量指纹迁移 + 日历与日报变动标识** | `feat/v1.1.2-date-change-markers` | 新增 `polyhouse/sql/004_trend_period_digest.sql`（`tool_trend_daily` 追加可空 `board_fingerprint CHAR(64) NULL`）+ 幂等历史回填工具/说明；更新 `TrendArchiveService` 发布写入指纹、`TrendMapper` 与 `TrendReportService.periods()` 返回每期 `status`（`UPDATED`/`UNCHANGED`）与 `duplicateOfDate`（旧库未迁移捕获 `BadSqlGrammarException` 安全降级）；升级 `core/calendar.ts` & `ArchiveDatePicker.vue`（通用 `dateMarkers` 实心点 `●` / 空心环 `○` + 按需底栏图例）；升级 `TrendView.vue` 日报同行「与 MM-DD 同榜」胶囊 + 一键跳更新日（守住 `Δy = 0px`） | 未跑 `004` 的旧环境零报错优雅降级；回退可直接 `DROP COLUMN board_fingerprint` 或回退分支 | `Test-Quiet.ps1 -Scope All` + L2 随机隔离库验证（含 `004` 正向迁移、幂等回填与逆序回退检查，加旧库未迁移兼容用例）+ 真实浏览器 `1280/768/375px` 深浅双主题实测日历形态、键盘导航与切日 `Δy = 0px` |
| **M3 · 七日风向核心深化（脉搏条 + 轨迹点阵 + 爆发黑马 + 语言风向 + 站内精读直达）** | `feat/v1.1.2-window-insights-ui` | 后端 `TrendWindowAggregator` & `TrendWindowStatsVO` / `TrendBriefingVO` 补齐 `latestAppearedDate`、`dailyPulse`、`breakoutRepos`（零重复互补口径）、`languages`、`turnoverRate`、`appearedHistory`（含每日名次与涨星）；前端更新 `api/trendReport.ts`、`api/trendBriefing.ts`、`TrendView.vue`（支持从七日风向跳任意历史日站内详情并返回七日风向）、`TrendWindowOverview.vue`、`TrendWindowBriefing.vue`、`TrendBriefingControl.vue` | 纯增量扩展现有接口，零新依赖、零额外外部 API | `Test-Quiet.ps1 -Scope All` + 红绿复核（覆盖爆发黑马与多日榜零重复、全历史站内详情返回流、少样本/全冻榜/缺采态）+ 真实浏览器 `1280/768/375px` 深浅双主题端到端验收 |
| **M4 · 周环比对比 + AI 简报跨周视野（收口 `v1.1.2`）** | `feat/v1.1.2-window-wow-briefing` | 后端 `TrendReportService.windowSnapshot()` 扩展单次查 20 天（前 10 日当前窗 + 紧邻不重叠的前 10 日上期窗），上期满 `effectiveDays >= 3` 时输出 `previousComparison`（整体与 8 大分类周环比）；升级 `TrendBriefingInputBuilder` 至 `briefing-input-2`（将爆发黑马 Top 5 与周环比摘要紧凑喂给单次 DeepSeek 调用，完全兼容读取旧 `briefing-1` 归档）；前端接入周环比徽标与完整口径说明，并更新 `CHANGELOG.md` `[Unreleased]`（`v1.1.2`） | 上期有效日不足 3 天自动隐藏周环比不占位；旧 `briefing-1` 历史简报 100% 可读；仍保持 10 元月预算与单次调用 | `Test-Quiet.ps1 -Scope All` + L2 `-TrendOnly` & `-TrendHttpOnly` 全链路验收 + 真浏览器端到端验收；**全部合入 `dev` 收口，等待用户确认是否推送 `origin/dev`（绝不触碰 `main`）** |
