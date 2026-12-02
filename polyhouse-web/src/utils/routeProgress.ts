import { readonly, ref } from 'vue'

/**
 * 极轻量的全局路由切换进度状态：
 * 仅当异步路由 Chunk 加载超过延迟阈值（120ms）时才显现顶栏 2px 细线，
 * 命中预取或本地缓存的瞬时切换零闪烁，弱网点击则立即给出“正在进入”的视觉反馈。
 * 使用幂等布尔态而非计数累加，避免路由重定向或连点中止造成进度条残留。
 */
const SHOW_DELAY_MS = 120
const active = ref(false)
let navigating = false
let delayTimer: ReturnType<typeof setTimeout> | undefined

/** 标记一次路由导航开始，超过阈值后亮起细进度线。 */
export function beginRouteProgress(delayMs = SHOW_DELAY_MS): void {
  navigating = true
  if (active.value || delayTimer !== undefined) return
  delayTimer = setTimeout(() => {
    delayTimer = undefined
    if (navigating) active.value = true
  }, delayMs)
}

/** 标记路由导航完成、重定向结束或出错，立即清除延迟计时并收起进度线。 */
export function endRouteProgress(): void {
  navigating = false
  if (delayTimer !== undefined) {
    clearTimeout(delayTimer)
    delayTimer = undefined
  }
  active.value = false
}

/** 只读响应式标志，供顶栏渲染 2px 加载细线。 */
export const isRouteProgressVisible = readonly(active)
