# 星潮 `v1.3.0` 规划：GitHub 官方周/月榜低耗采编与自有年度风向（年榜）

> **当前基线**：本地 `dev` 已合入本计划（`547e20d`，前序 `origin/dev` 为 `c6c6656`：星潮 `v1.2.0` + W1/W2 线上体验加固收口）；`main` 仍停留在 `358d520`（`v1.1.1`）。
> **文档状态**：**P1～P3 全闭环已完成并验完合回本地 `dev`**（补解读上限 `5` 仓、开启每周一/每月 1 日自动调度；暂未推远端、未碰 `main`、未操作云端环境）。本方案严格守住既有 10 元共享月 AI 预算、Render 512MB 内存、TiDB 3 连接与星潮 5 条前端排版铁律。

---

## 一、背景核实与核心产品定位

### 1. GitHub 官方榜单支持事实（已核实）
- **GitHub Trending 官方只提供 3 种周期榜**：
  - **日榜**：`https://github.com/trending?since=daily`（`stars today`）—— 本项目每日已稳定采集；
  - **周榜**：`https://github.com/trending?since=weekly`（`stars this week`）—— 适合发现连续 7 天细水长流、累计涨星高但单日未冲进前 25 的慢热项目；
  - **月榜**：`https://github.com/trending?since=monthly`（`stars this month`）—— 适合发现整月稳步走强的中长线标杆仓库。
- **GitHub 官方没有「年榜（`since=yearly`）」**：GitHub 官方年度产出是每年秋天的宏观行业报告 *Octoverse*（语言/生态大盘统计），并不存在可爬取的年度仓库 Top 25 榜。

### 2. 「官方周/月榜 + 自有年度榜」双轨互补定位
结合现有 `v1.2.0` 的 `005` 派生双表与全站 AI 解读缓存表 `tool_trend_ai_repository`，将星潮升级为覆盖 **日 / 周 / 月 / 年** 完整时间纵深的开源情报台：

| 维度 | 数据来源 | 采集频次 | AI 费用策略 | 核心阅读价值 |
| --- | --- | --- | --- | --- |
| **日榜（既有）** | GitHub 官方 `?since=daily` | 每日 1 次 | 全员中文 AI 精读（共享 10 元月预算） | 每日第一时间捕捉热点爆发仓 |
| **官方周榜（新增）** | GitHub 官方 `?since=weekly` | **每周 1 次**（周一早间，全月 4 次） | **100% 优先复用站内解读**；仅极少数未上日榜的慢热新面孔限量补解读（默认封顶 5 仓，可设 0）+ 其余简略展示 | 补齐“单日没爆但整周稳涨”的 20%～30% 慢热好项目 |
| **官方月榜（新增）** | GitHub 官方 `?since=monthly` | **每月 1 次**（每月 1 日，全年 12 次） | 同上：先全量复用站内缓存，仅前排未收录新面孔限量补解读（默认封顶 5 仓，可设 0）+ 其余简略展示 | 沉淀每月最具持续生命力的开源标杆 |
| **年度风向 / 年榜（新增）** | **站内 `005` 派生轻表聚合**（零爬取） | 随日报实时/热缓存更新 | **严格 0 元**（纯确定性聚合，不调 AI） | 填补 GitHub 官方无年榜空白：年度霸榜王、年度赛道变迁、语言结构与年度峰值黑马 |

---

## 二、极低耗工程设计（不炸预算、不炸限流、不碰既有核心表）

### 1. 数据表设计：新增 `006_trend_period_boards.sql`（纯增量、零改旧表、可无损回退）
- **绝不修改既有不可变核心表** `tool_trend_daily` / `tool_trend_report_version`（保护日刊、004、005、7/30 日风向与 RSS 零回归风险）。
- 新增单张轻量快照表 **`tool_trend_period_board`**（严格兼容 MySQL 8.0 与 TiDB Cloud Serverless，无触发器/存储过程）：
  - 联合主键 `(board_type, period_key)`：
    - `board_type`：`WEEKLY` / `MONTHLY`（`CHECK` 约束白名单）；
    - `period_key`：周榜用 ISO 周格式 `YYYY-Www`（如 `2026-W50`），月榜用 `YYYY-MM`（如 `2026-12`）；
  - 核心元数据列：`captured_at`、`published_at`、`source_url`、`item_count`、`reused_insight_count`（站内复用了几条中文解读）、`fresh_insight_count`（本次限量补解读了几条）、`new_face_count`（相比站内目录首次现身的慢热新面孔数）、`payload JSON`（不可变当期榜单与解读快照，不含 README 正文）；
  - 辅助索引：`idx_period_board_latest (board_type, period_key DESC)`；
  - **旧库优雅降级**：未执行 `006` 迁移时，日刊/风向/资料库 100% 正常，周/月榜查询接口安全返回 `BOARD_UNAVAILABLE`（`no-store`，零 500 报错）；回退只需 `DROP TABLE IF EXISTS tool_trend_period_board;`。

### 2. 三层瀑布式「先复用、后限量、再简览」采集引擎
复用现有 [GithubTrendClient.java](../../polyhouse/src/main/java/com/polyethene/polyhouse/service/trend/GithubTrendClient.java)、[GithubTrendingParser.java](../../polyhouse/src/main/java/com/polyethene/polyhouse/service/trend/GithubTrendingParser.java) 与 [GithubTrendHttp.java](../../polyhouse/src/main/java/com/polyethene/polyhouse/service/trend/GithubTrendHttp.java)：
1. **解析与白名单最小扩展**：
   - `GithubTrendHttp` 放行固定来源 `https://github.com/trending?since=weekly` 与 `https://github.com/trending?since=monthly`（仍严格白名单，绝不接收客户端 URL）；
   - `GithubTrendingParser` 扩展按周期识别涨星文案：`stars today`（日榜）/ `stars this week`（周榜）/ `stars this month`（月榜）。
2. **第 1 层 · 零 API、零费用全量复用站内解读（省 70% 请求与费用）**：
   - 抓到周/月榜 Top 25 HTML 后，先用已解析出的 `repositoryId`（缺失时按 `tool_trend_repo_catalog.full_name` 反查稳定 ID）批量查询既有永久缓存表 **`tool_trend_ai_repository`**；
   - **已命中有效中文解读的项目**：直接复用缓存解读、分类与一句话定位，**跳过该仓库的 GitHub API 元数据与 README 抓取**，既不花 1 分钱 AI 费，又把 GitHub API 消耗直接砍掉 60%～80%！
   - 同时对照 `tool_trend_repo_catalog` 标记 `seenInDailyArchive: boolean`（便于前端对从未上过日榜的慢热项目打上克制的「慢热新面孔」标签）。
3. **第 2 层 · 严格封顶限量补解读（共享 10 元月预算硬锁）**：
   - 仅对未命中站内缓存的“慢热新面孔”，按榜单名次从高到低挑选最多 **`N` 个**（配置项 `polyhouse.trend.period-board.max-new-insights-per-run`，默认 `5`，屋主可设为 `0` 切换为纯零费用模式）执行标准单仓资料拉取与 DeepSeek 解读；
   - 严格复用既有 `TrendAiLedger` 与 `tool_trend_ai_month` 10 元月预算锁，且补解读结果写回 `tool_trend_ai_repository`（形成正向资产循环：后续它若登上日榜也能零费用直接复用！）。
4. **第 3 层 · 其余慢热新面孔按需简略展示**：
   - 超出单次配额 `N` 或触及预算/GitHub 冷却的其余未收录项目，保留原榜完整基础事实（名次、仓库全名、主语言、总星标、本周/本月涨星、GitHub 原始简介、仓库直链），状态标为 `BRIEF_ONLY`（原榜简览），绝不阻塞整期发布。
- **费用与频次预估**：按默认 `max-new-insights-per-run = 5` 估算，全月 4 次周榜 + 1 次月榜最多新增补解读 ≤ 25 仓，约 **¥0.2～¥0.4 元/月**（完全落在现有 ¥10 月预算安全垫内）；若设为 `0` 则为绝对 **¥0 元/月**。

### 3. 自有「年度风向（年榜）」零费用轻聚合引擎
- 扩展现有 `GET /api/trend/window`（或新增只读 `GET /api/trend/annual?year=2026`，严格 4 位年份白名单校验、自动纳入 `/api/trend/*` L4 公开读限流与 300s 公共缓存）；
- 直接基于 `005` 派生双表（`tool_trend_repo_appearance` + `tool_trend_repo_catalog`）扫描目标自然年内所有 `board_status = 'UPDATED'` 有效更新日（跳过冻榜重复日），**绝不反序列化大 JSON、绝不调 AI**：
  - 年度总览：年度有效更新天数、累计去重开源项目数、潜力新星命中数、日均换血率；
  - 年度结构分布：复用双层结构融合卡展示年度 8 大赛道占比 + 年度编程语言风向；
  - 年度双榜：
    1. **年度常青霸榜 Top 10**（按全年有效上榜天数 + 最高名次排序，展示全年上榜天数与历史峰值）；
    2. **年度爆发黑马 Top 5**（与常青榜互补去重，按全年单日峰值涨星/潜力增速排序）；
  - 全部条目直达站内最近一期中文精读页与历史轨迹卡；当年积累天数不足全年时温和标注「`2026 年度进行中 · 已归档 X 个有效更新日`」。

---

## 三、前端信息架构融入方案（严守星潮 5 条排版铁律）

绝不在顶部堆第四、第五个主导航标签，严守 [startide-v1.2-archive-insights-and-ux.md](startide-v1.2-archive-insights-and-ux.md) 确立的 **3 个互斥主栏目**秩序：

```text
一级底线栏目栏（保持不变，仅 3 项）：
  开源榜单（原「开源日刊」）   趋势风向   开源资料库        [右侧时间坐标按视图自适应]
```

1. **「开源榜单」内嵌轻量周期子切换（`日榜 | 官方周榜 | 官方月榜`）**：
   - 默认仍落「日榜」，既有日刊列表、归档日历、`34px` 轻筛选条 100% 原样保留；
   - 切至「官方周榜」或「官方月榜」时：
     - 右侧日期选择器平滑切为极简期号切换器（`< 2026 第 50 周 >` / `< 2026 年 12 月 >`）；
     - 页头轻注来源口径（如「GitHub 官方周榜 · 复用站内解读 19 篇 · 慢热新面孔 6 个」）；
     - 已有中文解读的条目正常展示中文定位并可点进站内精读页；未解读的 `BRIEF_ONLY` 慢热新面孔以紧凑原榜卡展示（带 `慢热新面孔` 微胶囊 + 原始简介 + 直达 GitHub 外链），视觉克制统一。
2. **「趋势风向」周期分段胶囊自然扩展为 `近 7 日 | 近 30 日 | 年度`**：
   - 切至「年度」时展示年份切换器（`< 2026 年 >`），复用既有双层结构总览融合卡、常青霸榜与爆发黑马排版基因，**零新增重型组件、零图表第三方库**；
   - 手机 `375px`、平板 `768px`、桌面 `1280px` 三断点 × 浅/深双主题在编码前先填布局契约。
3. **屋主「星潮发布台」紧凑扩展**：
   - 新增一张独立轻量卡片「官方周/月榜同步」，展示最近一期周榜/月榜期号、解读复用统计、手动立即采编按钮（同周/同月防重）与自动采编开关状态。

---

## 四、分阶段实施闭环规划（批准后依次推进）

按职责、风险与依赖拆为 **3 个独立可验可回退闭环**：

| 闭环 | 范围与核心交付 | 依赖前提 |
| --- | --- | --- |
| **P1 · 数据库 `006` 与后端官方周/月榜采编引擎** | `006_trend_period_boards.sql`；`GithubTrendHttp` / `GithubTrendingParser` 扩展 `weekly`/`monthly`；三层瀑布复用与限量补解读服务；匿名只读接口 `GET /api/trend/period-board` + 屋主手动触发接口与每周一/每月 1 日低频自动调度；旧库降级与完整 L1 + L2 随机隔离库/HTTP 验收 | `v1.2.0` 与 `005` 基线 |
| **P2 · 前端「官方周榜 / 官方月榜」视图与发布台控制卡** | `api/trendReport.ts` 严格解码器；`TrendView.vue` 日/周/月子切换与期号选择器；`BRIEF_ONLY` 慢热新面孔卡片与站内精读跳转；`TrendOwnerView.vue` 周/月榜同步控制卡；红绿单测 + 三断点双主题真浏览器验收 | P1 |
| **P3 · 自有「年度风向（年榜）」前后端全栈闭环（零费用）** | 后端基于 `005` 轻表的年度聚合器与只读接口 `GET /api/trend/annual`；前端 `TrendWindowOverview.vue` 扩展 `近 7 日 \| 近 30 日 \| 年度` 切换与年度霸榜/黑马展示；L1/L2 + 三断点双主题真浏览器验收 | `005` 派生表（与 P1/P2 解耦，可独立先后实施） |

---

## 五、已批准配置口径与排期边界（2026-12-14 用户确认）

1. **单次官方周/月榜补解读上限**：**已选定 `5` 仓**（配置项 `polyhouse.trend.period-board.max-new-insights-per-run=5`，优先 100% 复用站内解读，仅前排未上日榜的慢热新面孔最多补解读 5 仓，约 ¥0.2～¥0.4/月，严格共用 10 元月预算硬锁；支持随时设为 `0` 切换严格零费用模式）。
2. **自动采集开关**：**已选定开启**（生产默认开启每周一早间自动抓周榜、每月 1 日早间自动抓月榜，复用既有外部唤醒兜底与同周期幂等防重，并保留屋主发布台手动触发入口与急停控制）。
3. **推进节奏**：**直接在本地 `dev` 按 P1 → P2 → P3 顺序分独立闭环实施**，每闭环完成红绿单测、L2 随机隔离真库/HTTP 验收与三断点双主题真浏览器验收后合回本地 `dev`；**暂不推送远端、不碰 `main`、不操作云端环境**。
