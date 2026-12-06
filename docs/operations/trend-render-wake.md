# 技术雷达：Render 外部唤醒与全天保底采集

对应[阶段方案](../plans/github-tech-radar.md#63-定时与部署边界)及[模块运维](github-tech-radar.md)。本说明用于配置无密钥只读唤醒，不构成部署授权；严禁在任何外部唤醒器中存放屋主 JWT、DeepSeek API Key 或 GitHub Token。

## 架构设计：三层防线保证「每日至少触发一次」

Render 免费 Web 服务空闲约 15 分钟会自动休眠，应用内定时线程无法唤醒已停止的容器；同时 GitHub Actions 免费公共队列的 `on.schedule` 存在数小时延迟或丢单现象。

因此系统采用**「状态驱动（后端全天过点自动补采）+ 双外部闹钟 + 自然访问兜底」**三层防线：

1. **后端状态驱动（生产默认开启 `catch-up-today=true`）**：
   - 每天北京时间 `06:30～23:59:59`，只要 Render 在任意时刻醒来、且当日尚无公开日报、未被屋主急停、且尚无首次尝试记录，后端 30 秒内自动受理并采集今日日报（成功后顺路生成 7 日风口简报）。
   - 若首次任务明确在 `COLLECTING` 阶段失败（零 AI 扣费）且全局无待核对费用，满 `retryDelayMinutes`（默认 45 分钟）后的同日任意唤醒允许安全执行唯一一次补偿（`attempt = 1`），绝不重放已进入 AI 阶段的任务。
   - 一旦当日已有公开日报（自动或屋主手动），调度器在 `catch-up-today=true` 下启用当日北京日期内存短路（白天剩余时间零查库、零单槽行锁，跨北京零点自动失效），执行器无活动任务时亦自动降频至 5 分钟空闲兜底，后续所有唤醒均 0 费用安全跳过。
2. **第一防线（主力闹钟）：Cloudflare Workers Cron Triggers（永久免费、分钟级精度）**：
   - 仅配置 2 条轻量 Cron（全部避开整点拥堵，全天共 4 次）：
     - `31,34 22 * * *` → 北京时间 **06:31、06:34**（晨间双敲：首敲触发冷启动，3 分钟后二次确认就绪并顺延 15 分钟休眠计时，给完整采集 + AI 解读 + 7 日简报留足安全时长）；
     - `17 4,11 * * *` → 北京时间 **12:17、19:17**（午后与傍晚双兜底：覆盖晨间异常补采及 45 分钟后的失败补偿）。
   - Cloudflare 免费额度 10 万次/天仅用 4 次，配合下方 GitHub Actions 午后 1 次兜底，日耗 Render 约 1 小时（月耗约 30 小时，远低于 750 小时免费配额）。
3. **第二防线（仓库内置异构兜底）：GitHub Actions `Trend Render wake`**：
   - [.github/workflows/trend-wake.yml](../../.github/workflows/trend-wake.yml) 精简为每日 1 次午后错峰兜底（UTC `43 6 * * *`，对应北京时间 `14:43`），作为 Cloudflare 平台异常时的跨平台保险。
   - [TrendWake.java](../../polyhouse/scripts/com/polyethene/polyhouse/ops/trend/TrendWake.java) 探测窗口放宽为北京时间 **06:20～23:55**（仅避开凌晨 00:00～06:20 无效时段与 23:55～00:00 跨日边界），即便 GitHub 队列延迟数小时仍真实发起探测，不再静默空跑假绿。
4. **第三防线（天然兜底）**：
   - 06:30 之后只要当天有任何访客或屋主打开网站，Render 醒来 30 秒内也会自动补采今日日报。

---

## 主力方案部署指南：Cloudflare Workers Cron（零费用，约 3 分钟完成）

> **零成本说明**：使用 Cloudflare 免费账号自带的 `*.workers.dev` 即可，**无需购买域名、无需绑卡**。

### 方式一：浏览器网页直接创建（无需装命令行工具，推荐）

1. 登录 [Cloudflare Dashboard](https://dash.cloudflare.com/) → 左侧进入 **Compute (Workers) → Workers & Pages** → 点击 **Create → Create Worker**。
2. 名称填 `polyhouse-trend-wake`，先点 **Deploy** 创建占位 Worker，再点 **Edit code**，将默认代码完整替换为下方脚本并点击 **Deploy**：

```javascript
const RENDER_ORIGIN = /^https:\/\/[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.onrender\.com$/i;
const RETRY_STATUS = new Set([408, 425, 500, 502, 503, 504, 522, 523, 524]);
const MAX_ATTEMPTS = 2;
const REQUEST_TIMEOUT_MS = 25000;
const RETRY_BACKOFF_MS = 12000;
const MAX_BODY_BYTES = 4096;

function resolveProbeUrl(raw) {
  if (typeof raw !== 'string') return null;
  const trimmed = raw.trim().replace(/\/+$/, '');
  if (!RENDER_ORIGIN.test(trimmed)) return null;
  return `${trimmed}/api/trend/readiness`;
}

function isApplicationReady(text) {
  if (typeof text !== 'string' || text.length > MAX_BODY_BYTES) return false;
  try {
    const body = JSON.parse(text);
    return (
      body !== null &&
      typeof body === 'object' &&
      body.code === 0 &&
      body.data !== null &&
      typeof body.data === 'object' &&
      body.data.status === 'READY' &&
      body.data.scope === 'APPLICATION'
    );
  } catch {
    return false;
  }
}

async function probeOnce(url) {
  try {
    const response = await fetch(url, {
      method: 'GET',
      redirect: 'manual',
      headers: {
        Accept: 'application/json',
        'User-Agent': 'Polyhouse-CF-Wake/1',
      },
      signal: AbortSignal.timeout(REQUEST_TIMEOUT_MS),
    });
    if (response.status !== 200) {
      return { ready: false, retry: RETRY_STATUS.has(response.status), category: `http-${response.status}` };
    }
    const text = await response.text();
    if (text.length > MAX_BODY_BYTES) {
      return { ready: false, retry: false, category: 'body-limit' };
    }
    const ready = isApplicationReady(text);
    return { ready, retry: !ready, category: ready ? 'ready' : 'not-ready' };
  } catch (error) {
    const category = error?.name === 'TimeoutError' ? 'timeout' : 'transport';
    return { ready: false, retry: true, category };
  }
}

export default {
  async scheduled(controller, env, ctx) {
    if (env.TREND_WAKE_ENABLED !== 'true') {
      console.log('cf-trend-wake: disabled');
      return;
    }
    const url = resolveProbeUrl(env.TREND_WAKE_BASE_URL);
    if (!url) {
      console.error('cf-trend-wake: configuration-error');
      return;
    }
    for (let attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
      const reply = await probeOnce(url);
      console.log(`cf-trend-wake: cron="${controller.cron}" attempt=${attempt} result=${reply.category}`);
      if (reply.ready || !reply.retry || attempt === MAX_ATTEMPTS) {
        return;
      }
      await new Promise((resolve) => setTimeout(resolve, RETRY_BACKOFF_MS));
    }
  },
};
```

3. 回到该 Worker 的 **Settings → Variables and Secrets**，新增 2 个普通文本环境变量（Plaintext，**不要放任何密钥**）：
   - `TREND_WAKE_ENABLED` = `true`
   - `TREND_WAKE_BASE_URL` = `https://<你的服务名>.onrender.com`（例如线上实际 Render 根地址，不带尾部斜杠或路径）
4. 进入该 Worker 的 **Settings → Trigger Events → Cron Triggers**，添加以下 **2 条** UTC Cron（均已换算好北京时间）：
   - `31,34 22 * * *`（北京时间 `06:31`、`06:34`）
   - `17 4,11 * * *`（北京时间 `12:17`、`19:17`）
5. 验证：在 **Trigger Events → Cron Triggers** 列表里直接点一次 **Test**（或在 Observability / Logs 中查看实跑日志），预期看到 `result=ready`（冷启动首次可能是 `attempt=1 result=timeout` 或 `http-503` 后 `attempt=2 result=ready`）。

### 方式二：Wrangler CLI 部署（可选）

如果本机偏好用命令行管理，可在临时目录保存上面的 `worker.js` 并配好 `wrangler.toml` 后执行 `npx wrangler deploy`：

```toml
name = "polyhouse-trend-wake"
main = "worker.js"
compatibility_date = "2026-01-01"

[triggers]
crons = ["31,34 22 * * *", "17 4,11 * * *"]
```

---

## 就绪接口与安全边界

- 接口 `GET /api/trend/readiness` 只查询 Spring Boot 应用生命周期，未接收流量或正在关闭时返回 `503` 及 `Retry-After: 5`。正常启动后，即使模块关闭也返回 `200`；固定 `code=0`、`data.status=READY`、`data.scope=APPLICATION`，响应均带 `Cache-Control: no-store`，不暴露内部配置。
- 无数据库、Redis、GitHub 或 AI 调用，无身份恢复；复用星潮公开读分级限流，不信任伪造转发头。
- 外部脚本（无论是 Cloudflare Worker 还是 `TrendWake.java`）均只接受 `https://单个服务名.onrender.com` 原点，禁止凭据、路径、查询、片段及非 443 端口，不跟随重定向、不发认证头或 Cookie、不把远端响应原文或完整 URL 打印进日志。
- `TrendWake.java` 仅需 JDK 21 标准库，不进后端 JAR、不引入第三方依赖；连接最多 5 秒、单次完整请求含正文最多 45 秒、响应最多 4096 字节、失败间隔 30 秒、最多三轮、总探测预算 195 秒，允许窗口为北京时间 `06:20～23:55`。

---

## 仓库内置 GitHub Actions 兜底变量核对

在 GitHub 仓库 **Settings → Secrets and variables → Actions → Variables** 核对（均为非秘密变量）：

- `TREND_WAKE_BASE_URL`：实际 Render HTTPS 原点
- `TREND_WAKE_ENABLED`：小写 `true`（停用时改为 `false`）

---

## 上线后首次端到端验收清单

1. 后端新版本合入 `main` 并经 Render 部署显示 `Live` 后，打开屋主星潮发布台，确认「每日自动更新」卡片下方提示为：**`06:30 起自动补采 · 失败 45 分钟后重试`**。
2. 若当日尚未有公开日报且已过 06:30，在 Cloudflare Worker 点一次测试触发（或在 GitHub Actions 手动点一次 `Run workflow`），等待约 2～4 分钟刷新发布台：
   - 今日进度变为 **「今日已自动发布」**；
   - 最近 5 次更新记录首条出现 **`自动更新`** 标签（不再全是 `手动更新`）；
   - 7 日风口简报（满足 ≥ 3 天日榜门槛且 AI 就绪时）同步完成顺路刷新。
3. 次日无需手动干预，直接查看发布台确认次日 `自动更新` 记录已自动落地，且同日后续唤醒未产生重复任务。

---

## 本地验证与停用回退

默认安全检查（未设 `TREND_WAKE_ENABLED=true` 时不会联网）：

```powershell
java --source 21 polyhouse/scripts/com/polyethene/polyhouse/ops/trend/TrendWake.java
Set-Location polyhouse
mvn -q "-Dtest=TrendWakeTest" test
```

- **紧急暂停自动更新（最快）**：直接在屋主发布台点击 **「暂停自动更新」**（数据库级急停，立即阻断所有自动受理与顺路简报，不影响手动更新）。
- **关闭过点补采退回 90 分钟晨间窄窗口**：在 Render 环境变量设置 `POLYHOUSE_TREND_SCHEDULE_CATCH_UP_TODAY=false` 即可，无需改代码或回退 SQL。
- **停用外部唤醒**：将 Cloudflare Worker 的 `TREND_WAKE_ENABLED` 改为 `false`（或移除 Cron Triggers），并将 GitHub 仓库变量 `TREND_WAKE_ENABLED` 改为 `false`。

资料核对：[Render 休眠与免费时长](https://render.com/docs/free#spinning-down-on-idle)、[Cloudflare Workers Cron Triggers](https://developers.cloudflare.com/workers/configuration/cron-triggers/)、[GitHub schedule 限制](https://docs.github.com/en/actions/reference/workflows-and-actions/events-that-trigger-workflows#schedule)。
