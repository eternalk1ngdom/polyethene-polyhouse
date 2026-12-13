# 线上冷启动无感唤醒、全站联动刷新与浏览器密码自动保存专项计划

> **当前基线**：本地 `dev` 与 `origin/dev` 对齐于 `21abbd8`（星潮 `v1.2.0` M0～M5 及两轮前端体验精修已收口）；`main` 仍停留在 `358d520`（`v1.1.1`）。
> **文档状态**：已于 `2026-12-14` 经用户批准立项（采纳选项 A，随 `v1.2.0` 发版前合入本地 `dev`），所属阶段日志为 [v1.0-dev.39.md](../dev-log/v1.0-dev.39.md)。本方案为**纯前端治理方案**，零后端代码改动、零数据库迁移、零新增第三方依赖。

---

## 一、背景与全站整体排查结论

聚妙屋线上采用「GitHub Pages（纯静态前端）+ Render 免费容器（后端）」跨源部署，Render 在约 15 分钟无流量后自动休眠，冷启动唤醒通常需要 **30～60 秒**。结合手工验收反馈，对全站所有依赖后端的模块逐一排查后，确认存在三大相互关联的体验痛点：

### 1. 全站读后端模块盘点（冷启动表现现状）

| 模块 / 页面 | 关键文件 | 当前冷启动行为 | 存在的问题 |
| --- | --- | --- | --- |
| **启动恢复 & 顶栏重试** | [main.ts](../../polyhouse-web/src/main.ts)、[useUserStore.ts](../../polyhouse-web/src/stores/useUserStore.ts)、[TopNavBar.vue](../../polyhouse-web/src/components/TopNavBar.vue) | 启动与点击「重试连接」均只发单次 `GET /auth/me`（全局默认超时 **12 秒**） | Render 唤醒要 30～60 秒，12 秒必然超时失败；用户被迫反复点「重试连接」三四次，且恢复成功后不会通知页面内其他报错板块刷新 |
| **登录弹窗** | [AuthDialog.vue](../../polyhouse-web/src/components/AuthDialog.vue)、[loginReadiness.ts](../../polyhouse-web/src/api/loginReadiness.ts) | 唯一接入了 90 秒唤醒等待的入口，但探活请求的是 `GET /auth/me` 并把 `401` 当成就绪信号 | ① 提交瞬间发 `401` + 长等待误导浏览器密码管理器；② 提交时整块表单 `:disabled="submitting"`；③ 成功后弹窗关闭动画未播完即清空账号/密码输入框，导致线上 Chrome/Edge 不弹「保存密码」 |
| **星潮：日刊 / 日历 / 风向 / 简报** | [useTrendEdition.ts](../../polyhouse-web/src/features/trend/useTrendEdition.ts)、[TrendView.vue](../../polyhouse-web/src/views/TrendView.vue) | 各子接口独立发请求，12 秒超时即落入 `reportError` / `dateError` / `monthError` / `windowError` | 即使顶栏已连上并登录成功，下方星潮仍停留在报错/待刷新态，必须再手动点刷新 |
| **星潮：全站开源资料库** | [TrendArchiveCatalog.vue](../../polyhouse-web/src/features/trend/TrendArchiveCatalog.vue) | 独立发 `searchTrendArchive`，超时后停留在 `error` 态 | 后端唤醒后不会自动重查，需手动刷新 |
| **星潮：详情页历史轨迹卡** | [TrendRepoHistoryCard.vue](../../polyhouse-web/src/features/trend/TrendRepoHistoryCard.vue) | 独立发 `getTrendRepoHistory`，超时后落入 `loadFailed` | 后端唤醒后不会自动重查 |
| **个人中心与成长/卡面/申请** | [AccountView.vue](../../polyhouse-web/src/views/AccountView.vue)、[useUserGrowthStore.ts](../../polyhouse-web/src/stores/useUserGrowthStore.ts)、[ProfileCoverPicker.vue](../../polyhouse-web/src/components/ProfileCoverPicker.vue) | 依赖 `restoreSession()`（12 秒超时）；子面板断连失败后停在各自重试按钮 | 「重试连接」需反复点击；子面板在后端唤醒后不会统一自动补刷 |
| **管理台 / 发布台** | [AccountManagementView.vue](../../polyhouse-web/src/views/AccountManagementView.vue)、[AccountProvisioningView.vue](../../polyhouse-web/src/views/AccountProvisioningView.vue)、[ProfileReviewView.vue](../../polyhouse-web/src/views/ProfileReviewView.vue)、[TrendOwnerView.vue](../../polyhouse-web/src/views/TrendOwnerView.vue) | 会话一旦从 `unavailable` 恢复为 `authenticated`，受 `allowed` 门禁驱动会自动拉数据 | 但 `restoreSession()` 本身只撑 12 秒，仍需反复点「重试连接」 |
| **离线纯前端工具** | 首页静态卡面、妙替（`PolyReplaceView`）、妙压（`TargetKbView`） | 完全离线运行，不请求后端 | **不受影响**，冷启动期间应保证照常顺畅使用 |

### 2. 关键底座发现（零后端改动的依据）
后端其实早就提供了专用的轻量就绪接口 **`GET /api/trend/readiness`**（见 [TrendReadinessController.java](../../polyhouse/src/main/java/com/polyethene/polyhouse/controller/TrendReadinessController.java)）：
- 跳过鉴权（`@SkipBearerAuth`）、**不查数据库、不查 Redis、不触发任何采集或 AI 费用**；
- 仅检查 Spring 容器是否开始接收流量，就绪即返回干净的 **`HTTP 200 OK`** + `{ code: 0, data: { status: "READY", scope: "APPLICATION" } }`；
- 复用该接口做前端统一唤醒探活，既彻底消除此前用 `/auth/me` 故意制造 `401` 误导浏览器的问题，又对 Render 内存和 TiDB 连接池最友好。

---

## 二、参考业内成熟实践的整体设计方案

参考免费/休眠型云应用与成熟 SPA 网站（GitHub、Notion、Vercel 等）的主流做法，整套优化收敛为**两大简单直观的模块**：

### 模块 A：全站统一「服务唤醒管家」与醒后自动联动刷新

> **用户感知**：第一次打开线上网站碰到 Render 休眠时，顶部出现一条温和的「正在唤醒服务（已等待 X 秒）…」提示，**完全不用手动点，也不挡妙替/妙压正常使用**；30～60 秒后端一醒，顶栏账号自动登录回来，下面卡住的星潮日报/风向/资料库等也**同步自动刷出内容**。极端波动超时后，点击一次「重试连接」即可再跑完一整轮 90 秒等待，绝不再 12 秒一断。

```text
任意后端请求遇冷启动（超时 / 断网 / 502 / 503 / 504 / 非 JSON 启动页）
        │
        ▼（仅线上外部 API 启用；本地开发零介入；401/403/404/429 绝不触发）
┌────────────────────────────────────────────────────────────────────┐
│ 全局单例 useServiceWakeStore（「服务唤醒管家」）                      │
│  · 合并全站所有唤醒需求为同一条探活队列（每 3 秒 1 次，单轮 90 秒）   │
│  · 优先轮询 GET /api/trend/readiness（200 READY）；                  │
│    若遇旧后端无此路径（404），自动兜底回退 GET /api/auth/me（401）    │
│  · 顶部轻横幅显示真实等待秒数；90 秒仍未就绪才给单个「重试连接」按钮  │
└───────────────────────────────┬────────────────────────────────────┘
                                │ 收到 READY
                                ▼
                  递增全局 readyEpoch（就绪广播）
        ┌───────────────────────┼───────────────────────┐
        ▼                       ▼                       ▼
  登录态 useUserStore      星潮阅读全视图            个人中心 / 子面板
  · unavailable / 待恢复  · 仅当处于非 404/429      · 仅当处于网络错误态
    → 自动重查 /auth/me     错误态时自动静默重拉      → 跟随自动补刷
  · 已登录不重复打扰      · 已有缓存内容不闪烁      · 离线工具不受打扰
```

**护栏与边界约定**：
1. **严格区分「冷启动」与「业务拒绝」**：只有 `status === 0`（超时/断网/跨域启动页）、`502`/`503`/`504` 才触发唤醒；`400`/`401`/`403`/`404`/`429` 绝不触发唤醒或自动重试，绝不与后端限流或鉴权语义冲突。
2. **绝不引发请求风暴**：全站无论多少组件同时失败，同一时刻只发 **1 条**探活请求；醒来广播 `readyEpoch` 时，仅**当前挂载且确实处于可恢复错误态、且不在 429 冷却期**的组件各补发 1 次请求，且离开页面自动 `AbortController` 取消。
3. **按钮语义彻底统一**：顶栏、个人中心、星潮发布台、开户页等所有「重试连接」按钮，在线上跨源模式下统一先走「唤醒管家」整轮等待（点一次即持续等到后端醒来并自动触发恢复），不再只发一次 12 秒短请求。

---

### 模块 B：线上登录「浏览器自动保存与填充密码」（大厂 SPA 通用三步法）

先明确安全边界：网站自己的「记住上次登录账号」继续**只存账号名、绝不把密码写入 `localStorage`**；密码的加密保存与自动填充完全交给浏览器自带密码管理器（Chrome / Edge / Safari / 系统钥匙串）。

之所以之前线上版做不到浏览器自动保存，是因为线上弹窗同时踩了 Chrome/Edge 密码管理器的 3 个识别雷区。按业内主流 SPA 做法，只需做好 **3 件朴素小事**：

1. **探活与登录解耦，消除提交瞬间的 `401` 干扰**
   - 打开 `AuthDialog` 登录弹窗时（线上模式），立即在后台静默通知「服务唤醒管家」用 `200 OK` 的 `/api/trend/readiness` 提前热身；
   - 用户输入账号密码点「登录」时，如果后端已就绪则直接发出干净的 `POST /api/auth/login`；如果还在唤醒中，复用的是 `200` 就绪探活，不再出现“刚提交登录先撞上一个 `401`”误导浏览器判断。
2. **提交时不禁用输入框，成功后等弹窗动画播完再清内存密码**
   - 点击登录提交期间，不再给整个 `<ElForm>` 加 `:disabled="submitting"`，改为仅禁用提交按钮（loading 防重）并把输入框设为 `readonly`，保证浏览器在提交瞬间仍能正常读取输入框的值；
   - 登录成功后，保留输入框内的值直到 `<ElDialog>` 的关闭过渡动画完全结束（`@closed` 事件、DOM 销毁）再清空组件内存中的 `form.password` / `form.username`（登录失败或用户手动关闭取消时，仍立即清空内存密码）。
3. **登录成功显式通知浏览器密码库，且打开弹窗时不覆盖浏览器自动填充**
   - 登录成功后，对支持标准 Credential Management API 的浏览器（Chrome / Edge 等）安全调用：
     `navigator.credentials.store(new PasswordCredential({ id, password, name }))`（严格特性检测 + `catch` 静默降级，不报错、不影响 Safari/Firefox，绝不把密码写入任何本地存储）；
   - 打开弹窗预填「记住上次登录账号」时，若浏览器已自动填充或用户已有输入，则不粗暴覆盖，仅在账号框为空时填入上次记住的账号名，并保持合理焦点。

---

## 三、分阶段实施闭环规划（批准后推进）

严格遵循「最小独立可验可回退闭环」原则，拆为 **2 个纯前端闭环**：

| 闭环 | 范围与核心改动文件 | 独立交付价值 |
| --- | --- | --- |
| **W1：全站唤醒管家与联动刷新** | 新增 `src/stores/useServiceWakeStore.ts`（并整合/升级 `src/api/loginReadiness.ts`）；更新 `src/api/index.ts`、`src/stores/useUserStore.ts`、`src/components/TopNavBar.vue`、`src/features/trend/useTrendEdition.ts`、`src/features/trend/TrendArchiveCatalog.vue`、`src/features/trend/TrendRepoHistoryCard.vue`、`src/views/AccountView.vue`、`src/views/TrendOwnerView.vue`、`src/views/AccountProvisioningView.vue` | 彻底解决“12 秒反复点重试连接”和“顶栏连上后星潮/子面板仍需手动刷新”两大痛点；未登录访客首次看星潮也同样自动唤醒并刷出日报 |
| **W2：线上登录浏览器自动保存密码** | 更新 `src/components/AuthDialog.vue`（及配套类型守卫） | 彻底解决“线上版浏览器不弹保存密码 / 每次重登都要手输密码”，保持安全底线不变 |

### 拟定分支与合入节奏（待用户二选一）
- **节奏选项 1（推荐，一并随 `v1.2.0` 上线）**：批准后从当前 `dev`（`21abbd8`）依次开 `fix/online-cold-start-wake`（W1）与 `fix/online-login-autofill`（W2）闭环验完合回本地 `dev` → 在最终待发基线上一次性补跑全仓静默全检与 L2 隔离库/HTTP 回归 → 执行云端 TiDB `004`/`005` 迁移回填 → 合入 `main` 推送发布与线上冒烟。
- **节奏选项 2（先发 `v1.2.0`，本专项作 `v1.2.1` 跟进）**：保持 `21abbd8` 先发 `v1.2.0`，发版完成后紧接着实施 W1 + W2 并快速发布。

---

## 四、测试与验收口径

严守 [AGENTS.md](../../AGENTS.md) 与 [verification.md](../operations/verification.md) 测试红线：
1. **L1 契约单测与红绿复核**：
   - 使用表驱动 + 假时钟 / `deferred`（禁用墙钟和固定 `setTimeout` 赌时序），验证：
     - 仅外部 API 启用唤醒、本地 `/api` 代理零触发；
     - 401/403/404/429 绝不触发唤醒；
     - 并发 5 个请求同时超时只合并发出 1 条 `/api/trend/readiness` 探活，单轮撑满 90 秒；
     - 收到 `READY` 后递增 `readyEpoch`，准确触发 `useUserStore` 恢复与星潮（日刊/日历/风向/资料库/轨迹）错误态自动补刷，且已加载成功模块不重复请求；
     - 登录弹窗打开即预热、提交期间输入框不被 `disabled`、成功前不提前清空内存密码、支持环境调用 `PasswordCredential` 存储且不支持环境静默降级；
   - 每个闭环均执行红绿复核（临时破坏目标防线 → 必红 → 恢复全绿）。
2. **全量前端与三断点双主题真浏览器验收**：
   - 运行 `.\polyhouse\scripts\Test-Quiet.ps1 -Scope Frontend` 与 `-Scope Context` 全绿；
   - 在托管生产包 `polyhouse-web/dist/` 中用受控拦截模拟「先 503/超时 6 秒 → 再返回 `/api/trend/readiness` 200 READY」，在 `1280×800` / `768×1024` / `375×812` × 浅/深双主题实测：顶部温和唤醒条无遮挡无溢出 → 后端就绪后自动消失、账号自动恢复且星潮日报自动刷出（全程 0 手动刷新、0 console error）。
3. **上线后公网真机验证**：
   - Render 休眠后冷访问 GitHub Pages 验证一轮自动唤醒与星潮自动刷出；
   - 在真实 Chrome/Edge 登录验证弹出「保存密码」提示与再次登录自动填充。
