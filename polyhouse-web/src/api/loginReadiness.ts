import { ApiError, apiClient, isRecord } from './index'

// Render 的典型冷启动唤醒约 30～60 秒，给平台波动留足余量，单轮最多持续 90 秒。
export const WAKE_BUDGET_MS = 90_000
const PROBE_TIMEOUT_MS = 6_000
const PROBE_INTERVAL_MS = 3_000

/** 外部后端唤醒轮询可选配置，用于驱动静默预热与超时预算。 */
export interface BackendWakeOptions {
  /** 单轮唤醒总时长预算（毫秒），缺省 90 秒。 */
  budgetMs?: number
  /** 首次或后续探测尚未就绪时回调，便于从静默预热切为可见温和提示条。 */
  onPending?: () => void
}

/** 外部 API（如 GitHub Pages 跨域访问 Render）可能休眠，本地相对路径代理不走唤醒流程。 */
export function usesExternalLoginApi(): boolean {
  return /^https?:\/\//i.test(apiClient.defaults.baseURL ?? '')
}

/**
 * 识别是否属于跨源冷启动类异常（真实传输超时、断网、启动页缺 CORS、或网关 502/503/504 非业务 JSON）。
 * 前端本地解码失败抛出的 ApiError(..., 502)、带业务码的异常以及 400/401/403/404/429 绝不视为冷启动。
 */
export function isColdStartError(error: unknown): boolean {
  if (!usesExternalLoginApi() || !(error instanceof ApiError)) return false
  return error.gatewayFailure
}

/**
 * 优先探测后端轻量就绪入口 GET /api/trend/readiness（不查库、不查 Redis、返回干净 200 OK），
 * 避免旧版用 /auth/me 制造 401 误导浏览器密码管理器；若老后端未挂载该路径（404）自动平滑回退 /auth/me。
 */
export async function waitForBackendReady(
  signal: AbortSignal,
  options: BackendWakeOptions = {},
): Promise<void> {
  const budgetMs = options.budgetMs ?? WAKE_BUDGET_MS
  const deadline = performance.now() + budgetMs
  let useLegacyAuthProbe = false

  while (performance.now() < deadline) {
    signal.throwIfAborted()
    const targetPath = useLegacyAuthProbe ? '/auth/me' : '/trend/readiness'
    const response = await apiClient
      .get<unknown>(targetPath, {
        signal,
        timeout: Math.max(1, Math.min(PROBE_TIMEOUT_MS, deadline - performance.now())),
        validateStatus: () => true,
      })
      // 平台启动页可能缺少 CORS 头，浏览器会把它和暂时的网络故障一样报告。
      .catch(() => undefined)
    signal.throwIfAborted()
    if (performance.now() >= deadline) break

    if (!useLegacyAuthProbe) {
      if (
        response?.status === 200 &&
        isRecord(response.data) &&
        response.data.code === 0 &&
        isRecord(response.data.data) &&
        response.data.data.status === 'READY'
      ) {
        return
      }
      if (response?.status === 404) {
        // 兼容未部署 /api/trend/readiness 的老后端，立刻切回匿名 /auth/me 探测，不浪费等待周期。
        useLegacyAuthProbe = true
        continue
      }
      if (response?.status === 429) {
        throw new ApiError('请求过于频繁，请稍后重试', 429)
      }
      if (response && response.status >= 400 && response.status < 500 && response.status !== 408) {
        throw new ApiError('暂时无法连接服务，请稍后重试', response.status)
      }
    } else {
      if (response?.status === 401 && isRecord(response.data) && response.data.code === 40100) {
        return
      }
      if (response?.status === 429) {
        throw new ApiError('请求过于频繁，请稍后重试', 429)
      }
      if (response && response.status >= 400 && response.status < 500 && response.status !== 408) {
        throw new ApiError('暂时无法连接服务，请稍后重试', response.status)
      }
    }

    options.onPending?.()
    const remaining = deadline - performance.now()
    if (remaining > 0) await pause(Math.min(PROBE_INTERVAL_MS, remaining), signal)
  }
  signal.throwIfAborted()
  throw new ApiError('等待服务启动超时，请稍后重试')
}

/** 保留旧入口向后兼容：等待后端返回本人接口的匿名业务 401，期间不发送登录表单或会话令牌。 */
export async function waitForLoginService(signal: AbortSignal): Promise<void> {
  const deadline = performance.now() + WAKE_BUDGET_MS
  while (performance.now() < deadline) {
    signal.throwIfAborted()
    const response = await apiClient
      .get<unknown>('/auth/me', {
        signal,
        timeout: Math.max(1, Math.min(PROBE_TIMEOUT_MS, deadline - performance.now())),
        validateStatus: () => true,
      })
      .catch(() => undefined)
    signal.throwIfAborted()
    if (performance.now() >= deadline) break
    if (response?.status === 401 && isRecord(response.data) && response.data.code === 40100) {
      return
    }
    if (response?.status === 429) {
      throw new ApiError('请求过于频繁，请稍后重试', 429)
    }
    if (response && response.status >= 400 && response.status < 500 && response.status !== 408) {
      throw new ApiError('暂时无法连接登录服务，请稍后重试', response.status)
    }

    const remaining = deadline - performance.now()
    if (remaining > 0) await pause(Math.min(PROBE_INTERVAL_MS, remaining), signal)
  }
  signal.throwIfAborted()
  throw new ApiError('等待服务启动超时，请稍后重试')
}

function pause(milliseconds: number, signal: AbortSignal): Promise<void> {
  return new Promise((resolve) => {
    const done = () => {
      clearTimeout(timer)
      signal.removeEventListener('abort', done)
      resolve()
    }
    const timer = setTimeout(done, milliseconds)
    signal.addEventListener('abort', done, { once: true })
  })
}
