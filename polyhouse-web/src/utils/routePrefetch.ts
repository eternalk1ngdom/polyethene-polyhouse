/**
 * 路由组件意向预加载与跨源 API 预连接工具。
 * 仅在浏览器交互空闲或用户表现出明确点击意向（悬停/聚焦）时提前拉取静态 Chunk，
 * 不主动发业务接口请求，避免浪费后端唤醒额度或限流配额。
 */

/** 统一的路由模块加载器签名。 */
export type RouteModuleLoader = () => Promise<unknown>

/** 可由路由表与页面入口共用的预加载键集合。 */
export type PrefetchKey =
  | '/account'
  | '/trend'
  | '/trend-detail'
  | '/trend-window'
  | '/trend-archive'
  | '/trend-period-board'
  | '/replace'
  | '/targetkb'

interface IdleWindowLike {
  requestIdleCallback?: (callback: () => void, options?: { timeout?: number }) => number
  cancelIdleCallback?: (handle: number) => void
}

interface NetworkInformationLike {
  saveData?: boolean
}

/** 精确类型的七日风向异步加载器，供 TrendView 按需拆包与悬停预取共用。 */
export const loadTrendWindowOverview = () => import('../features/trend/TrendWindowOverview.vue')

/** 精确类型的全站开源资料库异步加载器，供 TrendView 按需拆包与悬停预取共用。 */
export const loadTrendArchiveCatalog = () => import('../features/trend/TrendArchiveCatalog.vue')

/** 精确类型的官方周/月榜异步加载器，仅在用户切至周榜或月榜时按需加载。 */
export const loadTrendPeriodBoardView = () => import('../features/trend/TrendPeriodBoardView.vue')

/** 共享单实例模块加载表：路由表与意向预取复用同一份动态导入，避免重复触发。 */
export const routeLoaders: Readonly<Record<PrefetchKey, RouteModuleLoader>> = {
  '/account': () => import('../views/AccountView.vue'),
  '/trend': () => import('../views/TrendView.vue'),
  '/trend-detail': () => import('../features/trend/TrendProjectDetail.vue'),
  '/trend-window': loadTrendWindowOverview,
  '/trend-archive': loadTrendArchiveCatalog,
  '/trend-period-board': loadTrendPeriodBoardView,
  '/replace': () => import('../views/PolyReplaceView.vue'),
  '/targetkb': () => import('../views/TargetKbView.vue'),
}

const inflight = new Map<string, Promise<unknown>>()

/** 规范化路由路径或预取键，忽略查询参数与哈希，仅放行已知静态白名单键。 */
export function resolvePrefetchKey(target: string): PrefetchKey | null {
  const clean = target.split(/[?#]/, 1)[0] ?? ''
  if (clean in routeLoaders) return clean as PrefetchKey
  return null
}

/**
 * 幂等预加载指定路由或子视图 Chunk；同一目标在途或已加载直接复用。
 * 偶发弱网失败时移除记录并静默回退，后续真实点击仍可正常重试加载。
 */
export function prefetchRoute(
  target: string,
  loaders: Readonly<Record<string, RouteModuleLoader>> = routeLoaders,
): Promise<unknown> | null {
  const clean = target.split(/[?#]/, 1)[0] ?? ''
  const loader = loaders[clean]
  if (!loader) return null
  const existing = inflight.get(clean)
  if (existing) return existing
  const task = Promise.resolve()
    .then(() => loader())
    .catch((_error: unknown) => {
      // 弱网或离线预取失败仅清除在途标记，交由后续真实导航重新加载，不向控制台抛未处理拒绝。
      void _error
      inflight.delete(clean)
      return undefined
    })
  inflight.set(clean, task)
  return task
}

/** 仅供单元测试在用例间重置共享预取状态。 */
export function resetPrefetchCacheForTests(): void {
  inflight.clear()
}

/** 判断用户是否开启浏览器省流模式（Data Saver），省流时不执行空闲自动预取。 */
export function isSaveDataEnabled(nav: { connection?: NetworkInformationLike } | undefined = globalThis.navigator as { connection?: NetworkInformationLike } | undefined): boolean {
  return nav?.connection?.saveData === true
}

/**
 * 在浏览器空闲时段执行温和预热；省流模式下自动跳过。
 * 返回取消函数，供组件卸载时安全回收定时/空闲回调。
 */
export function scheduleIdlePrefetch(
  task: () => void,
  options?: {
    timeoutMs?: number
    fallbackDelayMs?: number
    win?: IdleWindowLike
    nav?: { connection?: NetworkInformationLike }
  },
): () => void {
  const nav = options?.nav ?? (globalThis.navigator as { connection?: NetworkInformationLike } | undefined)
  if (isSaveDataEnabled(nav)) return () => undefined
  const win = options?.win ?? (globalThis.window as IdleWindowLike | undefined)
  if (win && typeof win.requestIdleCallback === 'function') {
    const id = win.requestIdleCallback(task, { timeout: options?.timeoutMs ?? 2000 })
    return () => {
      if (typeof win.cancelIdleCallback === 'function') win.cancelIdleCallback(id)
    }
  }
  const timer = setTimeout(task, options?.fallbackDelayMs ?? 900)
  return () => clearTimeout(timer)
}

/**
 * 若 API 基址为跨源绝对地址（如 GitHub Pages 对接 Render），提前注入 `<link rel="preconnect">`，
 * 在首页停留阶段完成 DNS + TCP + TLS 握手；同源相对路径（如 `/api`）或非法地址直接跳过。
 */
export function preconnectApiOrigin(
  apiBaseUrl: string | undefined,
  doc: Document | undefined = globalThis.document,
  currentOrigin: string | undefined = globalThis.location?.origin,
): string | null {
  if (!apiBaseUrl || !doc?.head) return null
  const trimmed = apiBaseUrl.trim()
  if (!/^https?:\/\//i.test(trimmed)) return null
  let parsed: URL
  try {
    parsed = new URL(trimmed)
  } catch (error: unknown) {
    // 非法环境变量配置直接跳过预连接，不影响主业务请求兜底逻辑。
    void error
    return null
  }
  if (parsed.protocol !== 'http:' && parsed.protocol !== 'https:') return null
  const origin = parsed.origin
  if (currentOrigin && origin === currentOrigin) return null
  const selector = `link[rel="preconnect"][href="${origin}"]`
  if (doc.head.querySelector(selector)) return origin
  const link = doc.createElement('link')
  link.rel = 'preconnect'
  link.href = origin
  link.crossOrigin = ''
  doc.head.appendChild(link)
  return origin
}
