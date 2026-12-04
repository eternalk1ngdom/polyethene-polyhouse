import { computed, onScopeDispose, ref, watch } from 'vue'
import { defineStore } from 'pinia'
import { ApiError } from '../api'
import { getGrowthSummary, type UserGrowthSummary } from '../api/growth'
import { useUserStore } from './useUserStore'

/** 为个人卡片和成长面板共享服务端快照；不缓存领取状态，也不使用浏览器日期发奖。 */
export const useUserGrowthStore = defineStore('user-growth', () => {
  const userStore = useUserStore()
  const data = ref<UserGrowthSummary | null>(null)
  const loadedToken = ref('')
  const status = ref<'idle' | 'loading' | 'ready' | 'error'>('idle')
  /** 后台静默刷新与首次加载统一的在途状态，供刷新按钮展示轻柔加载态。 */
  const refreshing = ref(false)
  const errorMessage = ref('')
  const summary = computed(() =>
    userStore.isLoggedIn &&
    !userStore.requiresPasswordChange &&
    loadedToken.value === userStore.token &&
    data.value?.userId === userStore.user?.id
      ? data.value
      : null,
  )
  let generation = 0
  // 用服务端下发的下一日剩余毫秒数换算本机截止时间戳，跨零点休眠唤醒也严格清零。
  let snapshotExpiresAt = 0
  let timer: ReturnType<typeof setTimeout> | undefined
  let pending:
    { token: string; userId: string; generation: number; promise: Promise<void> } | undefined

  function clearTimer(): void {
    if (timer !== undefined) clearTimeout(timer)
    timer = undefined
  }

  /** 按服务端跨零点边界安排自动清空并刷新；隐藏标签页等待重新可见时由主入口核验。 */
  function scheduleExpiryTimer(delayMs: number, isCurrent: () => boolean): void {
    clearTimer()
    timer = setTimeout(() => {
      if (!isCurrent()) return
      data.value = null
      loadedToken.value = ''
      snapshotExpiresAt = 0
      status.value = 'idle'
      errorMessage.value = ''
      // 隐藏页面不主动制造活跃访问；重新可见时由主入口核验身份并刷新。
      if (typeof document === 'undefined' || document.visibilityState === 'visible') void refresh()
    }, delayMs)
  }

  function reset(): void {
    generation += 1
    clearTimer()
    data.value = null
    loadedToken.value = ''
    snapshotExpiresAt = 0
    status.value = 'idle'
    refreshing.value = false
    errorMessage.value = ''
    pending = undefined
  }

  /** 同一身份的并发刷新去重；同账号同日刷新保留快照静默更新，退出、换号、跨零点和旧响应绝不污染。 */
  function refresh(): Promise<void> {
    if (!userStore.isLoggedIn || !userStore.user || userStore.requiresPasswordChange) {
      reset()
      return Promise.resolve()
    }
    const token = userStore.token
    const userId = userStore.user.id
    if (pending?.token === token && pending.userId === userId) return pending.promise
    const submittedGeneration = ++generation
    clearTimer()
    // 仅在同一 Token、同一用户且尚未跨过服务端零点边界时保留既有快照（SWR），消除反复闪现加载态。
    const keepSnapshot =
      data.value !== null &&
      loadedToken.value === token &&
      data.value.userId === userId &&
      Date.now() < snapshotExpiresAt
    if (!keepSnapshot) {
      data.value = null
      loadedToken.value = ''
      snapshotExpiresAt = 0
      status.value = 'loading'
    }
    refreshing.value = true
    errorMessage.value = ''
    const current = (): boolean =>
      generation === submittedGeneration &&
      userStore.isLoggedIn &&
      !userStore.requiresPasswordChange &&
      userStore.token === token &&
      userStore.user?.id === userId
    const promise = (async () => {
      try {
        const result = await getGrowthSummary(token)
        if (!current()) return
        if (result.userId !== userId)
          throw new ApiError('成长资料与当前账号不一致，请稍后重试', 502)
        // 用两个服务端时刻的差值安排跨日刷新，不依赖本地时间或固定的“24 小时”领取周期。
        const delay = Math.max(
          1000,
          Date.parse(result.nextRewardAt) - Date.parse(result.observedAt),
        )
        data.value = result
        loadedToken.value = token
        snapshotExpiresAt = Date.now() + delay
        status.value = 'ready'
        scheduleExpiryTimer(delay, current)
      } catch (error: unknown) {
        if (!current()) return
        // 权限拒绝（403）或身份不匹配（502）绝不保留旧快照；普通网络抖动且已有同日快照时保留内容并仅给轻提示。
        const remaining = snapshotExpiresAt - Date.now()
        const mustClearSnapshot =
          !keepSnapshot ||
          remaining <= 0 ||
          (error instanceof ApiError && (error.status === 403 || error.status === 502))
        if (mustClearSnapshot) {
          data.value = null
          loadedToken.value = ''
          snapshotExpiresAt = 0
          status.value = 'error'
        } else {
          // 保留旧快照时重建跨零点定时器，避免单次网络抖动后停留过零点永远停在昨日状态。
          scheduleExpiryTimer(Math.max(1000, remaining), current)
        }
        errorMessage.value =
          error instanceof ApiError ? error.message : '暂时无法读取成长数据，请稍后重试'
      } finally {
        if (pending?.generation === submittedGeneration) pending = undefined
        if (generation === submittedGeneration) refreshing.value = false
      }
    })()
    pending = { token, userId, generation: submittedGeneration, promise }
    return promise
  }

  /** 交易前发出的成长读取不可覆盖交易后的余额。 */
  function refreshAfterPurchase(): Promise<void> {
    reset()
    return refresh()
  }

  watch(
    [
      () => userStore.token,
      () => userStore.user?.id,
      () => userStore.isLoggedIn,
      () => userStore.requiresPasswordChange,
    ],
    () => {
      reset()
      if (userStore.isLoggedIn && !userStore.requiresPasswordChange) void refresh()
    },
    { immediate: true },
  )
  onScopeDispose(() => {
    generation += 1
    clearTimer()
  })

  return { summary, status, refreshing, errorMessage, refresh, refreshAfterPurchase }
})
