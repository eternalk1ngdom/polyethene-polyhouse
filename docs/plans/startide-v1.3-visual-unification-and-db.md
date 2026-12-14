# 星潮 `v1.3.x` 视觉深度统一与本机数据库落地详案

> **当前基线**：本地 `dev` 已完成星潮 `v1.3.0` P1～P3 功能闭环（`f5b488e`，后端 `006` 采编、前端周/月榜、自有年度风向均已通过全仓与 L2/浏览器功能验收）；本机正式开发库尚未执行 `006`（待一并盘点 `004`/`005`），且实机走查发现 P2/P3 新页面及发布台控制卡存在明显视觉割裂。
> **文档状态**：**已批准实施中（2026-12-14）**。按 **U1 → U2 → U3 → U4** 四个独立闭环依次推进，执行默认推荐口径（本机保持仅手动抓榜；本机 `006` 迁移后仅验证就绪态不发外网），严格遵守 [AGENTS.md](../../AGENTS.md) 与 [星潮 5 条前端排版铁律](startide-v1.2-archive-insights-and-ux.md#22-本版起强制执行的-5-条前端排版铁律)。

---

## 一、割裂根因像素级诊断（逐页对照既有日报与控制台源码）

本次排查将 P2/P3 新增的 3 个组件（`TrendPeriodBoardControl.vue`、`TrendPeriodBoardView.vue`、`TrendAnnualPanel.vue` 及 `TrendView.vue` 新增区）与星潮既有核心标杆组件（`TrendTaskProgress.vue`、`TrendBriefingControl.vue`、`TrendScheduleCard.vue`、`TrendProjectEntry.vue`、`TrendWindowOverview.vue`）逐项对照，定位出 **4 大类、14 处明确割裂点**：

### 1. 屋主发布台控制卡（`TrendPeriodBoardControl.vue` vs 老三卡）
| 维度 | 老三卡统一规范（`Task` / `Briefing` / `Schedule`） | 当前新卡现状（割裂点） |
| --- | --- | --- |
| **外卡尺度与标题** | `margin: 20px 0`、`padding: clamp(18px, 2.4vw, 26px)`、`h2: 22px`、`.subtitle: 14px` | `padding: 20px 22px`、`h2: 18px`、`.subtitle: 13.5px`，放进同页像“缩水外挂卡” |
| **状态胶囊色彩** | **无边框**星潮语义柔底：`--st-good-bg/ink`、`--st-warn-bg/ink`、`--st-pill-bg/ink`、`--st-card-soft/muted` | 混用不存在的 `--ph-warning-ink` 退化为硬编码暗橙 `#a05b00` + `border`，在深色 `#152231` 底上暗沉发脏 |
| **容器嵌套层级** | 严守 ≤ 2 层：外卡（`--st-card`）内仅放一层轻指标格（`--st-card-soft`）+ 虚线分割清单行 | **4 层套娃硬框**：外卡 → `.summary-bar` 横框 → `.warn-tip` 横框 → 两个 `--st-surface` 深坑子卡 |
| **按钮视觉语言** | 主按钮用星潮海蓝实心 `.trigger-btn`（`--st-accent-solid` / `--st-on-accent`），次按钮用默认尺寸 `ElButton` | 用了 `size="small" type="primary" plain`，深色下呈现两个灰暗圆药丸，与老三卡断层 |
| **信息闭环与排期文案** | `Task` / `Briefing` 均有直达阅读页的 `.preview-link`（`→`） | 缺「查看周榜 / 查看月榜」直达链；本机默认显示「未启用自动排期」易让屋主误判生产开关未生效 |

### 2. 阅读页「开源榜单」与官方周/月榜（`TrendView.vue` + `TrendPeriodBoardView.vue` vs `TrendProjectEntry.vue`）
| 维度 | 日刊标杆规范（`TrendView` + `TrendProjectEntry`） | 当前周/月榜现状（割裂点） |
| --- | --- | --- |
| **顶部层级节奏** | 封面 → 3 栏底线 `nav-bar` → 直接进入 `section-head`（紧凑无冗行） | 在 `nav-bar` 下多插了一整条悬浮 `.board-sub-bar`，叠加下方 `section-head` 与表头形成四层堆叠，把列表重心压低 |
| **报头右侧斜体水印** | 日刊与风向均有衬线斜体水印（如 `2026 / 12.14`）平衡封面视觉 | 切周/月榜时水印直接消失（`watermark: null`），封面右侧显得空洞失衡 |
| **涨星核心视觉符号** | 右侧为标志性 **暖金胶囊**（`--st-star-bg` / `--st-star-ink`、`padding: 5px 10px`、`border-radius: 9px`） | 降级成了无底色纯白数字 + 灰字 `本周`，丢掉星潮最具辨识度的视觉锚点 |
| **来源前缀 `.origin`** | 无框星潮青色加粗前导词（`--st-pill-ink`、`11px`、`font-weight: 700`） | 加了灰框底色与边框，显得笨重突兀 |
| **徽章与底栏杂货铺** | 无边框柔和语义微胶囊（`--st-teal-bg/ink` 等）；底栏仅赛道 + 语言 + 潜力新星 | 硬边框微胶囊 + 4～5 个零碎小链接/按钮挤在 `.meta-tags`；手机端未复用 `display: contents` 同行排版 |
| **原生下拉与空态** | 下拉框声明 `color-scheme: light dark` 防深色白底刺眼；空态无外框留白 | 期号 `<select>` 缺 `color-scheme`；空态套了沉重外框卡片 |

### 3. 趋势风向 → 年度风向（`TrendAnnualPanel.vue` vs `TrendWindowOverview.vue`）
| 维度 | 7/30 日风向标杆（`TrendWindowOverview`） | 当前年度视图现状（割裂点） |
| --- | --- | --- |
| **头部骨架一致性** | `.window-head` 一行承载：左 `h2 + .status-tag`，右 `周期胶囊 + 时间范围` | 在 `.window-head` 下又多起一行 `.annual-bar` 放进度徽章与年份切换器，切 `7日↔30日↔年度` 时页面上下跳动 |
| **4 格 KPI 色彩节奏** | 4 色柔和语义卡片：`tone-ocean` / `tone-teal` / `tone-gold` / `tone-dusk`（`28px` 大字、`14px` 圆角） | 4 块纯白/深蓝同色硬框，瞬间失去风向大盘层次感 |
| **常青与黑马双榜排版** | 通栏宽卡列表：常青用 `.recurring-list` + 左侧 `.rec-days` 天数牌；黑马用 `.breakout-row` + 左侧暖金 `.burst-rank` 峰值牌 | 强行塞进 2 列窄栏（每列 ~520px），标题/简介/标签/数据全挤成豆腐块 |

### 4. 数据库与本机环境待落地项
- 本机正式开发库 `polyhouse_db` 尚未执行 `006_trend_period_boards.sql`（同步需只读盘点 `004` / `005` 是否已就位与回填）；
- [database-bootstrap.md](../operations/database-bootstrap.md) 需补充 `006_trend_period_boards.sql` 的升级、校验与 `DROP TABLE` 无损回退运维步骤。

---

## 二、视觉统一设计蓝图（ASCII 线框与统一设计语言）

### 1. 屋主发布台控制卡（对齐 `TrendScheduleCard` + `TrendBriefingControl` 同源骨架）
```text
┌──────────────────────────────────────────────────────────────────────────┐
│ 官方周/月榜同步   [自动采编运行中 / 本地仅手动 / 待迁移 006]       [刷新状态] │  ← h2 22px + 无边框星潮语义胶囊
│ 先全量零费用复用站内解读，再按上限限量补读前排慢热新面孔，共用 10 元月预算。     │  ← subtitle 14px (--st-muted)
│                                                                          │
│ ┌────────────────────┐ ┌────────────────────┐ ┌────────────────────┐     │  ← 与 Schedule 完全一致的 3 列 metric
│ │ 自动周期采编        │ │ 单次补解读上限      │ │ 当前周期归档        │     │     (--st-card-soft + 1px --st-line)
│ │ 生产已开启 / 本地手动│ │ 最多 5 仓 / 期      │ │ 周榜 1/1 · 月榜 0/1 │     │
│ │ 周一 07:00 / 1日07:15│ │ 优先复用 · 设 0 零费 │ │ 2026-W51 · 2026-12 │     │
│ └────────────────────┘ └────────────────────┘ └────────────────────┘     │
│                                                                          │
│ （仅未迁 006 时出现一条 .auto-hint 轻提示条，高对比 --st-warn-ink，无脏暗橙） │
│ ──────────────────────────────────────────────────────────────────────── │  ← 与 Schedule .recent 同款虚线分隔
│ 本期周/月榜采编                                                           │
│ [官方周榜]  2026 第 51 周 · 收录 25 仓（复用 19 / 新补 5）  查看周榜 → [本周已归档] │
│ - - - - - - - - - - - - - - - - - - - - - - - - - - - - - - - - - - - -  │
│ [官方月榜]  2026 年 12 月 · 暂无归档快照                   查看月榜 → [采编本月榜] │  ← 星潮海蓝实心按钮 .trigger-btn
└──────────────────────────────────────────────────────────────────────────┘
```
- **零新增边框嵌套**：从 4 层硬框降为严格的 **2 层**（外卡 `--st-card` + 内层 metric/行），视觉密度与上方 3 张老卡浑然一体。

### 2. 阅读页「开源榜单」（消灭多余子导航行，日/周/月无缝切换）
```text
┌──────────────────────────────────────────────────────────────────────────┐
│ 星潮 StarTide                                         [发布台] 2026 WEEKLY│  ← 补齐周/月斜体衬线水印
│ GitHub 官方周榜 · 2026 第 51 周  [订阅更新]                          W51  │
└──────────────────────────────────────────────────────────────────────────┘

一级底线栏目栏（仍严格仅 3 项，右侧时间坐标按周期自适应）：
  开源榜单      趋势风向      开源资料库                      < 2026 第 51 周 ▾ >
  ────────

栏头一行融合（直接复用风向页同款 .window-cycle-switch 32px 胶囊，消灭多余悬浮栏）：
  开源日刊 / GitHub 官方周榜  [日榜 | 官方周榜 | 官方月榜]          GitHub 周榜 ↗
  2026 第 51 周 · 复用站内解读 19 篇 · 新补解读 5 篇 · 慢热新面孔 6 个 · 采集于 …

榜单条目（100% 复刻 TrendProjectEntry 视觉基因）：
  01  acme/reused-daily                                          [ ★ +1,820 ]  ← 标志性暖金胶囊 (--st-star-bg/ink)
      站内复用解读  高效跨平台命令行网络排查工具。                     本周         ← 无框青色 .origin + 两行截断
      [开发工具]  ● Go  总星 5,200 · 展开精读

  02  acme/slow-burn-rust  [慢热新面孔]                            [ ★ +1,340 ]  ← 无边框 --st-teal-bg/ink 微胶囊
      限量新补解读  本地优先 SQLite 增量同步引擎。                     本周
      [开发工具]  ● Rust  总星 3,100 · 展开中文精读

  03  acme/brief-python-kit  [慢热新面孔] [原榜简览]                [ ★ +860 ]
      GitHub 简介  Lightweight zero-config data validation...        本周
      ● Python  总星 1,450 · GitHub ↗
```
- **交互降噪**：曾上日榜的条目点击标题直接进站内精读页（可点「展开精读」原地速览）；从未上日榜的新补慢热条目点击标题即原地展开完整中文精读（展开卡片复刻 `TrendProjectDetail` 阅读排版）；`BRIEF_ONLY` 点击标题直达 GitHub，底栏绝不堆砌冗余按钮。

### 3. 趋势风向 → 年度风向（零跳动头部 + 四色 KPI + 通栏双榜）
```text
栏头（与 7/30 日严格同位，切换零上下跳动）：
  年度风向与年榜  [2026 年度进行中 · 已归档 42 个有效更新日]   [近 7 日 | 近 30 日 | 年度]  < 2026 年 ▾ >

四色柔和 KPI（100% 复刻 tone-ocean / tone-teal / tone-gold / tone-dusk）：
  [ 42 有效更新日 ]   [ 318 去重开源项目 ]   [ 47 潜力新星命中 ]   [ 34% 日均换血率 ]

双层结构总览融合卡（复用 M0 同款 12px 堆叠占比条 + 图例芯片）：
  年度赛道分布条 + 图例
  ────────────────────────────────────────────────────
  年度编程语言风向条 + 图例

通栏双榜（取消 50/50 挤压，完全复刻 7/30 日常青/黑马排版基因）：
  【年度常青霸榜 Top 10】（复用 .recurring-list）
  ┌──────┐
  │ 14 天│  acme/evergreen-agent  [AI 智能体]  ● Python              [ ★ +2,100 ]
  │ 有效  │  全年常青霸榜第一的本地代理编排框架。                        最高第 1 名
  └──────┘

  【年度爆发黑马 Top 5】（复用 .breakout-row，与常青榜互补去重）
  ┌──────┐
  │ +3.6k│  acme/breakout-rocket  [✦ 潜力新星]  [开发工具] ● Rust       上榜 2 天
  │ 峰值  │  单日峰值爆发的轻量级终端黑马工具。                          最高第 2 名
  └──────┘
```

---

## 三、三断点布局契约（编码前锁定）

| 区域 | 桌面 `≥ 1024px` (`1280×800`) | 平板临界 `768px` (`768×1024`) | 手机 `375px` (`375×812`) |
| --- | --- | --- | --- |
| **发布台控制卡** | 3 列 metric + 2 行横排周/月榜操作行（操作按钮右对齐） | 3 列 metric 紧凑排布，操作行按钮不折断 | metric 叠为 1 列，操作行标题与按钮自然上下对齐、按钮全宽或最小 44px 触控热区 |
| **开源榜单头部** | `h2` + `[日榜 \| 官方周榜 \| 官方月榜]` + `GitHub ↗` 同一行清爽收口 | 周期胶囊自然换行不挤压 `h2`，期号切换器贴右不溢出 | `nav-bar` 上下叠排，周期胶囊 3 项单行完整可读、不裁切文字 |
| **周/月榜条目** | `42px minmax(0,1fr) auto` 三列，右侧暖金星标胶囊对齐 | 同三列网格，摘要两行优雅截断 | 严格复刻 `TrendProjectEntry` `display: contents`：`26px minmax(0,1fr) auto`，星标胶囊与标签同底行零浪费 |
| **年度风向页** | 头部单行 + 4 列四色 KPI + 通栏融合卡 + 通栏常青/黑马列表 | 2×2 四色 KPI + 通栏列表 | 2×2 紧凑 KPI（字号 22px）+ 常青/黑马单列清晰排布、零横向溢出 |

---

## 四、分阶段独立闭环实施计划（批准后依次推进）

| 闭环 | 独立分支建议 | 核心交付与验收门槛 |
| --- | --- | --- |
| **U1 · 本机开发库盘点迁移与排期文案澄清** | `chore/v1.3-local-db-and-docs` | 只读核查本机 `polyhouse_db`（严禁清空正式屋主/历史日报）；按缺口安全执行 `004` / `005`（+ `TrendRepoIndexBackfillCommand --dry-run` → `--apply`）与 `006_trend_period_boards.sql`；补齐 [database-bootstrap.md](../operations/database-bootstrap.md) `006` 迁移与回退记录；优化 `TrendPeriodBoardStatusVO` / 控制卡对「本地默认手动、生产默认自动」的清晰说明 |
| **U2 · 屋主发布台控制卡视觉统一重构** | `style/v1.3-owner-board-card` | 重构 [TrendPeriodBoardControl.vue](../../polyhouse-web/src/features/trend/TrendPeriodBoardControl.vue) 为与老三卡 100% 同源的 2 层结构（`22px` 标题 + 无边框 `--st-*` 状态胶囊 + 3 列 metric + 虚线双行任务清单 + 星潮海蓝 `.trigger-btn` + 直达阅读页链接）；同步单测 + 浅/深双主题 × 三断点真浏览器对照老三卡实测 |
| **U3 · 开源榜单周期切换与周/月榜视觉同源重构** | `style/v1.3-period-board-unification` | 取消多余 `.board-sub-bar`，将周期分段胶囊融入 `section-head` 并补齐周/月报头斜体水印；重构 [TrendPeriodBoardView.vue](../../polyhouse-web/src/features/trend/TrendPeriodBoardView.vue) 100% 复刻 `TrendProjectEntry` 暖金星标胶囊、无框 `.origin`、无边框语义徽章、精简底栏与手机 `display: contents` 网格；补齐 `<select>` 深色 `color-scheme`；单测 + 三断点双主题真浏览器验收 |
| **U4 · 年度风向与 7/30 日风向视觉同源重构** | `style/v1.3-annual-view-unification` | 消除 `.annual-bar` 多余行将进度徽章与年份切换器合并进 `.window-head`；重构 [TrendAnnualPanel.vue](../../polyhouse-web/src/features/trend/TrendAnnualPanel.vue) 启用四色语义 KPI、M0 同款双层融合卡、以及通栏常青（`.rec-days`）与黑马（`.burst-rank`）列表；单测 + 全仓总检 + 三断点双主题真浏览器与本机实库联调验收 |

---

## 五、边界与待确认项

1. **数据库操作边界**：本计划中 **U1 仅针对本机开发库 `polyhouse_db`** 执行增量建表（执行前先核查现有表并保留全部正式屋主与历史数据），**绝不操作云端 TiDB、不推远端、不碰 `main`**。
2. **本机是否启用自动周期抓榜**：默认仍建议**保持本机关闭自动外网抓取**（`application-default.yml` 保持 `auto-enabled: false`，避免本机启动就偷偷爬 GitHub/扣费），仅在控制台清晰标注「本地仅手动（生产周一/1 日自动）」；若你希望本机调试也自动抓，可在批准时顺带指定。
3. **本机 `006` 迁移后是否试跑一次真实周/月榜**：默认 U1 仅建表并验证发布台变为就绪态，**不主动消耗真实 GitHub/DeepSeek 请求**；若你需要我顺便在本地点一次零费用（或真实 Key）周榜试跑，可一并说明。
