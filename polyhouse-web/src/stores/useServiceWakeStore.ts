import { computed, onScopeDispose, ref, type Ref } from 'vue'
import { defineStore, getActivePinia } from 'pinia'
import { ApiError } from '../api/index'
import {
  isColdStartError,
  usesExternalLoginApi,
  waitForBackendReady,
} from '../api/loginReadiness'

/** 全局云端唤醒状态：空闲、正在持续唤醒、单轮超时、触发限流。 */
export type ServiceWakePhase = 'idle' | 'waking' | 'timeout' | 'rate-limited'

/** 触发后端唤醒时的可选控制项。 */
export interface EnsureWakeOptions {
  /** 强制中止旧轮询并开启全新一轮 90 秒等待（用于用户主动点击「重试连接」）。 */
  forceRestart?: boolean
  /** 静默预热模式：后端原本在线时不闪横幅，仅首次探测未就绪时自动亮起温和提示。 */
  silent?: boolean
  /** 本次唤醒是否代表有业务请求失败等待就绪后自动补刷。 */
  pendingRecovery?: boolean
  /** 可选自定义总时长预算（毫秒），主要用于单测覆盖。 */
  budgetMs?: number
}

/** 近期确认后端已就绪的免重复静默探测窗口（30 秒），避免反复开关弹窗白发探活。 */
const FRESH_READY_WINDOW_MS = 30_000
/** 非手动重试且探活首次即 READY 时，两次自动广播之间的最短冷却间隔，物理级杜绝瞬断重试死循环。 */
const INSTANT_READY_BROADCAST_COOLDOWN_MS = 8_000

/**
 * 全站共享「服务唤醒管家」：
 * - 仅在线上跨源外部 API（如 GitHub Pages → Render）下启用，本地开发代理零介入；
 * - 合并全站并发超时/503 为单条 90 秒探活队列，杜绝 12 秒一断和请求风暴；
 * - 后端就绪后递增 readyEpoch，联动顶栏会话、星潮全视图及个人中心错误态自动静默补刷。
 */
export const useServiceWakeStore = defineStore('service-wake', () => {
  const phase = ref<ServiceWakePhase>('idle')
  const bannerVisible = ref(false)
  const elapsedSeconds = ref(0)
  const readyEpoch = ref(0)
  const errorMessage = ref('')
  const lastReadyAt = ref(0)

  const isWaking = computed(() => phase.value === 'waking')
  const showBanner = computed(() => bannerVisible.value && phase.value !== 'idle')

  let activeController: AbortController | undefined
  let activePromise: Promise<boolean> | undefined
  let elapsedTimer: ReturnType<typeof setInterval> | undefined
  let startedAt = 0
  let wakeSeq = 0
  let lastBroadcastAt = 0
  let hadPendingRecovery = false
  let sawPendingProbe = false
  let manualRetryRequested = false

  function stopElapsedTimer(): void {
    if (elapsedTimer !== undefined) {
      clearInterval(elapsedTimer)
      elapsedTimer = undefined
    }
  }

  function startElapsedTimer(): void {
    stopElapsedTimer()
    startedAt = Date.now()
    elapsedSeconds.value = 0
    elapsedTimer = setInterval(() => {
      elapsedSeconds.value = Math.max(0, Math.floor((Date.now() - startedAt) / 1000))
    }, 1000)
  }

  /** 确保线上后端已唤醒并可接收请求；全站并发调用复用同一条探活队列。 */
  function ensureWake(options: EnsureWakeOptions = {}): Promise<boolean> {
    if (!usesExternalLoginApi()) return Promise.resolve(true)

    const silent = options.silent === true
    if (options.pendingRecovery) hadPendingRecovery = true

    if (
      silent &&
      !options.forceRestart &&
      phase.value === 'idle' &&
      lastReadyAt.value > 0 &&
      Date.now() - lastReadyAt.value < FRESH_READY_WINDOW_MS
    ) {
      return Promise.resolve(true)
    }

    if (activePromise && phase.value === 'waking' && !options.forceRestart) {
      if (!silent) bannerVisible.value = true
      return activePromise
    }

    if (activeController) {
      activeController.abort()
      activeController = undefined
    }

    const controller = new AbortController()
    activeController = controller
    const seq = ++wakeSeq
    sawPendingProbe = false
    phase.value = 'waking'
    errorMessage.value = ''
    bannerVisible.value = !silent
    startElapsedTimer()

    const promise = (async (): Promise<boolean> => {
      try {
        await waitForBackendReady(controller.signal, {
          budgetMs: options.budgetMs,
          onPending: () => {
            if (seq !== wakeSeq || controller.signal.aborted) return
            sawPendingProbe = true
            bannerVisible.value = true
          },
        })
        if (seq !== wakeSeq || controller.signal.aborted) return false
        stopElapsedTimer()
        phase.value = 'idle'
        bannerVisible.value = false
        elapsedSeconds.value = 0
        errorMessage.value = ''
        lastReadyAt.value = Date.now()
        const now = Date.now()
        const cooledInstantReady =
          !sawPendingProbe &&
          !manualRetryRequested &&
          lastBroadcastAt > 0 &&
          now - lastBroadcastAt < INSTANT_READY_BROADCAST_COOLDOWN_MS
        const shouldBroadcast = (hadPendingRecovery || sawPendingProbe) && !cooledInstantReady
        hadPendingRecovery = false
        sawPendingProbe = false
        manualRetryRequested = false
        if (shouldBroadcast) {
          lastBroadcastAt = now
          readyEpoch.value += 1
        }
        return true
      } catch (error: unknown) {
        if (seq !== wakeSeq || controller.signal.aborted) return false
        stopElapsedTimer()
        if (error instanceof ApiError && error.status === 429) {
          phase.value = 'rate-limited'
          errorMessage.value = '请求过于频繁，请稍后点击重试连接。'
        } else {
          phase.value = 'timeout'
          errorMessage.value =
            '云端服务唤醒耗时较长，请点击右侧按钮重新连接（点击一次即持续等待就绪）。'
        }
        bannerVisible.value = true
        return false
      } finally {
        if (activeController === controller) activeController = undefined
        if (seq === wakeSeq) activePromise = undefined
      }
    })()

    activePromise = promise
    return promise
  }

  /** 由全局请求层上报异常：仅冷启动类失败进入唤醒队列，401/403/404/429 一律忽略。 */
  function reportColdStartFailure(error: unknown): boolean {
    if (!isColdStartError(error)) return false
    void ensureWake({ silent: false, pendingRecovery: true })
    return true
  }

  /** 用户主动点击「重试连接」：若已在唤醒中则继续等完当前轮，否则重启完整 90 秒等待。 */
  function retryWake(): Promise<boolean> {
    manualRetryRequested = true
    if (phase.value === 'waking' && activePromise) {
      bannerVisible.value = true
      hadPendingRecovery = true
      return activePromise
    }
    return ensureWake({ forceRestart: true, silent: false, pendingRecovery: true })
  }

  /** 主动取消在途探活并复位状态（卸载或测试隔离清理）。 */
  function cancelWake(): void {
    wakeSeq += 1
    activeController?.abort()
    activeController = undefined
    activePromise = undefined
    stopElapsedTimer()
    phase.value = 'idle'
    bannerVisible.value = false
    elapsedSeconds.value = 0
    errorMessage.value = ''
    lastBroadcastAt = 0
    hadPendingRecovery = false
    sawPendingProbe = false
    manualRetryRequested = false
  }

  /** 允许用户收起超时或限流提示条，不打断正在进行中的唤醒状态。 */
  function dismissBanner(): void {
    if (phase.value === 'waking') return
    bannerVisible.value = false
  }

  onScopeDispose(() => {
    cancelWake()
  })

  return {
    phase,
    bannerVisible,
    showBanner,
    isWaking,
    elapsedSeconds,
    readyEpoch,
    errorMessage,
    lastReadyAt,
    ensureWake,
    reportColdStartFailure,
    retryWake,
    cancelWake,
    dismissBanner,
  }
})

/**
 * 供任意组件或 composable 订阅全局唤醒就绪版本号；
 * 在未注册 Pinia 的纯组件隔离单测中安全退化为静态 ref(0)，不引入额外测试耦合。
 */
export function useServiceWakeReadyEpoch(): Readonly<Ref<number>> {
  const pinia = getActivePinia()
  if (!pinia) return ref(0)
  const wakeStore = useServiceWakeStore(pinia)
  return computed(() => wakeStore.readyEpoch)
}
