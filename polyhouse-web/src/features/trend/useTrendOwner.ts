import { computed, onScopeDispose, ref, watch } from 'vue'
import { ApiError } from '../../api/index'
import {
  generateTrendBriefing,
  getTrendBriefing,
  getTrendJob,
  getTrendModerationList,
  getTrendPeriodBoardStatus,
  getTrendScheduleStatus,
  isTrendId,
  scanTrendExistingRepos,
  setTrendSchedulePaused,
  submitTrendJob,
  submitTrendModerationDecision,
  syncTrendPeriodBoard,
  type TrendBriefing,
  type TrendBriefingGenerateOutcome,
  type TrendJob,
  type TrendModerationDecisionRequest,
  type TrendModerationList,
  type TrendModerationStatus,
  type TrendPeriodBoardAdminStatus,
  type TrendPeriodBoardType,
  type TrendScheduleStatus,
} from '../../api/trend'
import { useUserStore } from '../../stores/useUserStore'
import { clearTrendEditionCache } from './useTrendEdition'

interface OwnerSession {
  token: string
  storageKey: string
  requests: AbortController
  inFlightManaged: number
  managedQueue: Array<() => void>
}

/** 与后端 /api/manage/trend/* 并发预算（并发=2）对齐，杜绝发布台多卡并发撞穿限流。 */
const MAX_MANAGED_CONCURRENCY = 2
/** 定时日报发布后，后端异步串联生成 7 日简报的公开只读复查间隔（毫秒）与最大次数。 */
const BRIEFING_RECHECK_DELAY_MS = 8000
const BRIEFING_RECHECK_MAX_ATTEMPTS = 3
/** 进页时若最近一次定时任务刚在此时长内结束，也顺带做一次有界简报复查以防撞上收尾窗口。 */
const RECENT_SCHEDULED_WINDOW_MS = 60_000
/** 会话内终态任务详情缓存上限，切换最近 5 条历史任务零重复请求，切账号/退出立即清空。 */
const JOB_CACHE_MAX = 10

const beijingDateFormatter = new Intl.DateTimeFormat('en-CA', {
  timeZone: 'Asia/Shanghai',
  year: 'numeric',
  month: '2-digit',
  day: '2-digit',
})

function isJobActive(state: TrendJob['state'] | undefined): boolean {
  return state === 'QUEUED' || state === 'RUNNING'
}

function isJobPublished(state: TrendJob['state'] | undefined): boolean {
  return state === 'SUCCEEDED' || state === 'PARTIAL'
}

function isJobTerminal(state: TrendJob['state'] | undefined): boolean {
  return (
    state === 'SUCCEEDED' ||
    state === 'PARTIAL' ||
    state === 'FAILED' ||
    state === 'INTERRUPTED'
  )
}

/** 将任务时间换算为北京日期（YYYY-MM-DD），用于联动查询对应历史日期的 7 日风口简报。 */
function trendBeijingDate(instant: string | null | undefined): string | null {
  if (!instant) return null
  const parsed = new Date(instant)
  if (Number.isNaN(parsed.getTime())) return null
  const formatted = beijingDateFormatter.format(parsed)
  return /^\d{4}-\d{2}-\d{2}$/.test(formatted) ? formatted : null
}

/** 丢失提交响应时保留原编号，只有屋主再次点击才发送同一请求。 */
export function useTrendOwner() {
  const user = useUserStore()
  const allowed = computed(
    () => user.isLoggedIn && user.user?.role === 'OWNER' && !user.requiresPasswordChange,
  )
  const job = ref<TrendJob | null>(null)
  const briefing = ref<TrendBriefing | null>(null)
  const briefingPeriodKey = ref<string | undefined>(undefined)
  const scheduleStatus = ref<TrendScheduleStatus | null>(null)
  const periodBoardStatus = ref<TrendPeriodBoardAdminStatus | null>(null)
  const moderationList = ref<TrendModerationList | null>(null)
  const moderationStatus = ref<TrendModerationStatus>('PENDING_REVIEW')
  const moderationPage = ref(1)
  const intent = ref<string | null>(null)
  const knownJobId = ref<string | null>(null)
  const jobBusy = ref(false)
  const briefingBusy = ref(false)
  const briefingRechecking = ref(false)
  const scheduleBusy = ref(false)
  const scheduleToggling = ref(false)
  const briefingGenerating = ref(false)
  const periodBoardBusy = ref(false)
  const periodBoardSyncingType = ref<TrendPeriodBoardType | null>(null)
  const moderationBusy = ref(false)
  const moderationScanning = ref(false)
  const moderationActingKey = ref<string | null>(null)
  const jobError = ref('')
  const briefingError = ref('')
  const scheduleError = ref('')
  const periodBoardError = ref('')
  const moderationError = ref('')
  const submissionNote = ref('')
  const briefingNote = ref('')
  const periodBoardNote = ref('')
  const moderationNote = ref('')
  const submitWaitUntil = ref(0)
  const jobQueryWaitUntil = ref(0)
  const briefingWaitUntil = ref(0)
  const scheduleWaitUntil = ref(0)
  const waiting = ref(false)
  const jobQueryWaiting = ref(false)
  const briefingWaiting = ref(false)
  const active = computed(() => isJobActive(job.value?.state))
  const jobCache = new Map<string, TrendJob>()
  let session: OwnerSession | undefined
  let poll: ReturnType<typeof setTimeout> | undefined
  let unblockSubmit: ReturnType<typeof setTimeout> | undefined
  let unblockJobQuery: ReturnType<typeof setTimeout> | undefined
  let briefingUnblock: ReturnType<typeof setTimeout> | undefined
  let briefingRecheckTimer: ReturnType<typeof setTimeout> | undefined
  let briefingRecheckRemaining = 0
  let jobRequestSeq = 0
  let briefingRequestSeq = 0
  let pinnedHistoryJobId: string | null = null
  let lastLatestRecentJobId: string | null = null

  function cacheTerminalJob(record: TrendJob): void {
    if (!isJobTerminal(record.state)) return
    jobCache.delete(record.jobId)
    jobCache.set(record.jobId, record)
    if (jobCache.size > JOB_CACHE_MAX) {
      const oldest = jobCache.keys().next().value
      if (oldest) jobCache.delete(oldest)
    }
  }

  function cancelBriefingRecheck(): void {
    clearTimeout(briefingRecheckTimer)
    briefingRecheckTimer = undefined
    briefingRecheckRemaining = 0
    briefingRechecking.value = false
  }

  function reset(): void {
    const previous = session
    session = undefined
    previous?.requests.abort()
    if (previous) {
      // 立刻唤醒排队中的管理调用，使其感知会话已失效并安静退出，避免挂起微任务。
      const waiters = previous.managedQueue.splice(0)
      for (const wake of waiters) wake()
    }
    clearTimeout(poll)
    clearTimeout(unblockSubmit)
    clearTimeout(unblockJobQuery)
    clearTimeout(briefingUnblock)
    cancelBriefingRecheck()
    jobCache.clear()
    jobRequestSeq += 1
    briefingRequestSeq += 1
    pinnedHistoryJobId = null
    lastLatestRecentJobId = null
    job.value = null
    briefing.value = null
    briefingPeriodKey.value = undefined
    scheduleStatus.value = null
    periodBoardStatus.value = null
    moderationList.value = null
    moderationStatus.value = 'PENDING_REVIEW'
    moderationPage.value = 1
    intent.value = null
    knownJobId.value = null
    jobBusy.value = false
    briefingBusy.value = false
    scheduleBusy.value = false
    scheduleToggling.value = false
    briefingGenerating.value = false
    periodBoardBusy.value = false
    periodBoardSyncingType.value = null
    moderationBusy.value = false
    moderationScanning.value = false
    moderationActingKey.value = null
    periodBoardError.value = ''
    periodBoardNote.value = ''
    moderationError.value = ''
    moderationNote.value = ''
    jobError.value = ''
    briefingError.value = ''
    scheduleError.value = ''
    submissionNote.value = ''
    briefingNote.value = ''
    submitWaitUntil.value = 0
    jobQueryWaitUntil.value = 0
    briefingWaitUntil.value = 0
    scheduleWaitUntil.value = 0
    waiting.value = false
    jobQueryWaiting.value = false
    briefingWaiting.value = false
  }

  /**
   * 统一排程所有走 /api/manage/trend/* 的请求，保证同一会话内同时在途严格 ≤ 2，
   * 不放宽后端安全限流预算而从源头根治并发 429。
   */
  async function runManaged<T>(current: OwnerSession, task: () => Promise<T>): Promise<T | undefined> {
    if (session !== current) return undefined
    if (current.inFlightManaged >= MAX_MANAGED_CONCURRENCY) {
      await new Promise<void>((resolve) => {
        current.managedQueue.push(resolve)
      })
    }
    if (session !== current) return undefined
    current.inFlightManaged += 1
    try {
      return await task()
    } finally {
      current.inFlightManaged -= 1
      const next = current.managedQueue.shift()
      next?.()
    }
  }

  function remember(current: OwnerSession): void {
    // 页面关闭后无需保留这些编号。浏览器禁用存储时仍可在本页内继续核对。
    try {
      const key = current.storageKey
      if (knownJobId.value) sessionStorage.setItem(`${key}:job`, knownJobId.value)
      else sessionStorage.removeItem(`${key}:job`)
      if (intent.value) sessionStorage.setItem(`${key}:intent`, intent.value)
      else sessionStorage.removeItem(`${key}:intent`)
    } catch {
      return
    }
  }

  function restore(current: OwnerSession): void {
    try {
      const storedJob = sessionStorage.getItem(`${current.storageKey}:job`)
      const storedIntent = sessionStorage.getItem(`${current.storageKey}:intent`)
      knownJobId.value = isTrendId(storedJob) ? storedJob : null
      intent.value = isTrendId(storedIntent) ? storedIntent : null
    } catch {
      return
    }
  }

  function schedulePoll(delay = 5000): void {
    clearTimeout(poll)
    poll = setTimeout(() => {
      void refreshJob()
    }, delay)
  }

  function onSubmitRateLimit(failure: ApiError): void {
    const delay = (failure.retryAfterSeconds ?? 5) * 1000
    submitWaitUntil.value = Date.now() + delay
    waiting.value = true
    clearTimeout(unblockSubmit)
    unblockSubmit = setTimeout(() => {
      waiting.value = false
    }, delay)
    jobError.value = '请求较频繁或更新正在冷却，请稍后重试。'
  }

  function onJobQueryRateLimit(failure: ApiError): void {
    const delay = (failure.retryAfterSeconds ?? 3) * 1000
    jobQueryWaitUntil.value = Date.now() + delay
    jobQueryWaiting.value = true
    clearTimeout(unblockJobQuery)
    unblockJobQuery = setTimeout(() => {
      jobQueryWaiting.value = false
    }, delay)
    jobError.value = '任务查询较频繁，请稍后再试。'
  }

  function isBriefingCaughtUp(): boolean {
    const currentBriefing = briefing.value
    if (!currentBriefing || currentBriefing.status !== 'READY' || currentBriefing.stale) {
      return false
    }
    const todayDate = scheduleStatus.value?.todayDate
    return !todayDate || currentBriefing.anchorDate === todayDate
  }

  function startAutoBriefingRecheck(current: OwnerSession): void {
    if (session !== current || isBriefingCaughtUp()) {
      cancelBriefingRecheck()
      return
    }
    clearTimeout(briefingRecheckTimer)
    briefingRecheckRemaining = BRIEFING_RECHECK_MAX_ATTEMPTS
    briefingRechecking.value = true
    const scheduleNext = () => {
      if (session !== current || briefingRecheckRemaining <= 0 || isBriefingCaughtUp()) {
        cancelBriefingRecheck()
        return
      }
      briefingRecheckTimer = setTimeout(async () => {
        if (session !== current) return
        briefingRecheckRemaining -= 1
        await refreshBriefing({ keepRecheck: true })
        if (session !== current) return
        if (isBriefingCaughtUp() || briefingRecheckRemaining <= 0) {
          cancelBriefingRecheck()
          return
        }
        scheduleNext()
      }, BRIEFING_RECHECK_DELAY_MS)
    }
    scheduleNext()
  }

  function shouldRecheckScheduledBriefing(
    finishedJob: TrendJob,
    schedule: TrendScheduleStatus | null,
    requireRecentWindow: boolean,
  ): boolean {
    if (
      finishedJob.trigger !== 'SCHEDULED' ||
      !isJobPublished(finishedJob.state) ||
      !schedule?.briefingAutoEnabled ||
      isBriefingCaughtUp()
    ) {
      return false
    }
    if (!requireRecentWindow) return true
    if (!finishedJob.completedAt) return false
    const elapsed = Date.now() - Date.parse(finishedJob.completedAt)
    return Number.isFinite(elapsed) && elapsed >= 0 && elapsed <= RECENT_SCHEDULED_WINDOW_MS
  }

  /** 任务结束后联动刷新自动采集状态与公开 7 日简报；定时任务发布后额外做有界简报复查以消解异步收尾竞态。 */
  async function refreshAfterJobFinished(
    current: OwnerSession,
    finishedJob: TrendJob,
  ): Promise<void> {
    if (isJobPublished(finishedJob.state)) {
      // 日报发布成功后主动清空同标签页星潮只读缓存，避免屋主切回阅读页仍看到旧缓存。
      clearTrendEditionCache()
    }
    const briefingPromise = refreshBriefing()
    if (session !== current) return
    await refreshScheduleStatus({ syncLatest: false })
    await briefingPromise
    if (session !== current) return
    if (shouldRecheckScheduledBriefing(finishedJob, scheduleStatus.value, false)) {
      startAutoBriefingRecheck(current)
    }
  }

  /** 从后端最近任务中挑出应自动同步到上方任务卡的候选：优先进行中任务，其次最新一条，绝不覆盖未确认手动提交。 */
  function pickAutoSyncCandidate(
    recentJobs: readonly TrendJob[],
    previousLatestJobId: string | null,
  ): TrendJob | null {
    if (intent.value || !recentJobs.length) return null
    const running = recentJobs.find((item) => isJobActive(item.state))
    const latest = running ?? recentJobs[0] ?? null
    if (!latest) return null
    if (running && running.jobId !== knownJobId.value) return running
    if (!knownJobId.value && !job.value) return latest
    // 若屋主主动点击查看某条历史任务，只有服务端出现了比上次所知更新的新任务时才切回最新。
    if (pinnedHistoryJobId && latest.jobId === previousLatestJobId) return null
    if (latest.jobId === knownJobId.value) return null
    if (!job.value) return latest
    const latestTs = Date.parse(latest.createdAt)
    const currentTs = Date.parse(job.value.createdAt)
    if (Number.isFinite(latestTs) && Number.isFinite(currentTs) && latestTs > currentTs) {
      return latest
    }
    return null
  }

  async function refreshJob(options?: {
    cascade?: boolean
    targetId?: string
    allowWhileBusy?: boolean
  }): Promise<void> {
    const cascade = options?.cascade ?? true
    const current = session
    const target = options?.targetId ?? intent.value ?? knownJobId.value
    if (
      !current ||
      !target ||
      (!options?.allowWhileBusy && jobBusy.value) ||
      Date.now() < jobQueryWaitUntil.value
    ) {
      return
    }
    clearTimeout(poll)
    const seq = ++jobRequestSeq
    jobBusy.value = true
    jobError.value = ''
    try {
      const result = await runManaged(current, () =>
        getTrendJob(current.token, target, current.requests.signal),
      )
      if (!result || session !== current || seq !== jobRequestSeq) return
      const wasActive = active.value
      job.value = result
      cacheTerminalJob(result)
      knownJobId.value = result.jobId
      if (intent.value === target) intent.value = null
      remember(current)
      if (active.value) schedulePoll()
      else if (cascade && (wasActive || !scheduleStatus.value)) {
        void refreshAfterJobFinished(current, result)
      }
    } catch (failure: unknown) {
      if (session !== current || seq !== jobRequestSeq) return
      if (failure instanceof ApiError && failure.status === 429) {
        onJobQueryRateLimit(failure)
        if (active.value) schedulePoll(Math.max(5000, jobQueryWaitUntil.value - Date.now() + 100))
      } else if (failure instanceof ApiError && failure.status === 404) {
        job.value = null
        knownJobId.value = null
        remember(current)
        jobError.value = intent.value
          ? '暂未查到这笔更新，可以用原编号继续。'
          : '该任务记录已不可用。'
      } else jobError.value = '暂时无法读取任务状态，可以手动重查。'
    } finally {
      if (session === current && seq === jobRequestSeq) jobBusy.value = false
    }
  }

  /** 屋主在「最近 5 条任务记录」中点选任意历史/定时任务，终态命中缓存 0 请求秒切，并同步联动对应日期的 7 日风口简报。 */
  async function selectJob(jobId: string): Promise<void> {
    const current = session
    if (!current || !isTrendId(jobId) || intent.value) return
    const recentList = scheduleStatus.value?.recentJobs ?? []
    const latestId = recentList[0]?.jobId ?? null
    const isLatest = Boolean(latestId && jobId === latestId)
    pinnedHistoryJobId = isLatest ? null : jobId
    submissionNote.value = ''
    jobError.value = ''
    knownJobId.value = jobId
    remember(current)

    const cached = jobCache.get(jobId)
    const listed = recentList.find((item) => item.jobId === jobId)
    const targetBriefingDate = isLatest
      ? undefined
      : (trendBeijingDate(cached?.completedAt ?? cached?.createdAt ?? listed?.completedAt ?? listed?.createdAt) ??
        undefined)
    const briefingDateChanged = targetBriefingDate !== briefingPeriodKey.value
    briefingPeriodKey.value = targetBriefingDate
    if (briefingDateChanged) {
      briefingNote.value = ''
      void refreshBriefing({ periodKey: targetBriefingDate })
    }

    if (cached && isJobTerminal(cached.state)) {
      clearTimeout(poll)
      jobRequestSeq += 1
      jobBusy.value = false
      job.value = cached
      return
    }
    await refreshJob({ cascade: false, targetId: jobId, allowWhileBusy: true })
  }

  async function submit(): Promise<void> {
    const current = session
    if (!current || jobBusy.value || active.value || Date.now() < submitWaitUntil.value) return
    if (!intent.value && !globalThis.crypto?.randomUUID) {
      jobError.value = '请在安全连接下提交更新。'
      return
    }
    const hadPriorIntent = intent.value !== null
    const requestId = intent.value ?? globalThis.crypto.randomUUID()
    pinnedHistoryJobId = null
    briefingPeriodKey.value = undefined
    intent.value = requestId
    remember(current)
    const seq = ++jobRequestSeq
    jobBusy.value = true
    jobError.value = ''
    submissionNote.value = ''
    try {
      const result = await runManaged(current, () =>
        submitTrendJob(current.token, requestId, current.requests.signal),
      )
      if (!result || session !== current || seq !== jobRequestSeq) return
      job.value = result.job
      cacheTerminalJob(result.job)
      knownJobId.value = result.job.jobId
      intent.value = null
      remember(current)
      submissionNote.value = result.accepted
        ? '已受理本次更新。'
        : result.replayed
          ? '已查到同一次更新。'
          : '已有任务在执行，正在查看该任务。'
      if (active.value) schedulePoll()
      else void refreshAfterJobFinished(current, result.job)
    } catch (failure: unknown) {
      if (session !== current || seq !== jobRequestSeq) return
      // 明确被限流/参数/权限拒绝的新请求必然未被服务端受理，须立即清理 intent 避免残留「本次更新待确认」。
      const definiteRejection =
        failure instanceof ApiError &&
        (failure.status === 429 ||
          failure.status === 400 ||
          failure.status === 401 ||
          failure.status === 403)
      if (!hadPriorIntent && definiteRejection) {
        intent.value = null
        remember(current)
      }
      if (failure instanceof ApiError && failure.status === 429) {
        onSubmitRateLimit(failure)
      } else if (definiteRejection && failure instanceof ApiError) {
        jobError.value = failure.message || '当前无法发起本次更新，请刷新后重试。'
      } else {
        jobError.value = '未收到更新确认。可以先重查任务，也可以用原编号继续。'
      }
    } finally {
      if (session === current && seq === jobRequestSeq) jobBusy.value = false
    }
  }

  function onBriefingRateLimit(failure: ApiError): void {
    const delay = (failure.retryAfterSeconds ?? 15) * 1000
    briefingWaitUntil.value = Date.now() + delay
    briefingWaiting.value = true
    clearTimeout(briefingUnblock)
    briefingUnblock = setTimeout(() => {
      briefingWaiting.value = false
    }, delay)
    briefingError.value = '风口简报触发正在冷却，请稍后重试。'
  }

  function briefingOutcomeNote(outcome: TrendBriefingGenerateOutcome): string {
    if (outcome === 'GENERATED') return '已生成并发布本期 7 日风口简报。'
    if (outcome === 'REUSED') return '当期快照未变化，已零费用复用现有简报。'
    if (outcome === 'REUSED_UNCHANGED') return '本期榜单未变动且有效样本一致，已零费用沿用上期简报。'
    if (outcome === 'PENDING') return '当期已有在途或待核对的简报请求，请稍后刷新状态核对。'
    if (outcome === 'BUDGET_LIMIT') return '本月 AI 预算已达上限或已暂停，未发起新生成。'
    if (outcome === 'INVALID_OUTPUT')
      return '模型输出未通过实名引用或格式校验，已按实际用量结算并保留旧稿。'
    return '当前无法连接模型或请求未发出，未产生费用。'
  }

  async function refreshBriefing(options?: {
    keepRecheck?: boolean
    periodKey?: string
  }): Promise<void> {
    const current = session
    if (!current || briefingGenerating.value) return
    const targetPeriodKey = options && 'periodKey' in options ? options.periodKey : briefingPeriodKey.value
    if (!options?.keepRecheck) cancelBriefingRecheck()
    const seq = ++briefingRequestSeq
    briefingBusy.value = true
    briefingError.value = ''
    try {
      const result = await getTrendBriefing(targetPeriodKey, current.requests.signal)
      if (session !== current || seq !== briefingRequestSeq) return
      briefing.value = result
      if (isBriefingCaughtUp()) cancelBriefingRecheck()
    } catch (failure: unknown) {
      if (session !== current || seq !== briefingRequestSeq) return
      if (failure instanceof ApiError && failure.status === 404) {
        briefing.value = null
      } else {
        briefingError.value = '暂时无法读取风口简报状态，请稍后重试。'
      }
    } finally {
      if (session === current && seq === briefingRequestSeq) briefingBusy.value = false
    }
  }

  async function generateBriefing(): Promise<void> {
    const current = session
    if (!current || briefingGenerating.value || Date.now() < briefingWaitUntil.value) return
    cancelBriefingRecheck()
    const seq = ++briefingRequestSeq
    briefingGenerating.value = true
    briefingError.value = ''
    briefingNote.value = ''
    try {
      const result = await runManaged(current, () =>
        generateTrendBriefing(
          current.token,
          briefing.value?.anchorDate ?? briefingPeriodKey.value,
          current.requests.signal,
        ),
      )
      if (!result || session !== current || seq !== briefingRequestSeq) return
      briefing.value = result.briefing
      if (result.outcome === 'GENERATED') {
        clearTrendEditionCache()
      }
      briefingNote.value = briefingOutcomeNote(result.outcome)
    } catch (failure: unknown) {
      if (session !== current || seq !== briefingRequestSeq) return
      if (failure instanceof ApiError && failure.status === 429) {
        onBriefingRateLimit(failure)
      } else if (failure instanceof ApiError && failure.message) {
        briefingError.value = failure.message
      } else {
        briefingError.value = '风口简报生成未收到完整确认，请先刷新状态确认结果。'
      }
    } finally {
      if (session === current && seq === briefingRequestSeq) briefingGenerating.value = false
    }
  }

  async function refreshScheduleStatus(options?: { syncLatest?: boolean }): Promise<void> {
    const syncLatest = options?.syncLatest ?? true
    const current = session
    if (!current || scheduleBusy.value || Date.now() < scheduleWaitUntil.value) return
    scheduleBusy.value = true
    scheduleError.value = ''
    let nextSyncCandidate: TrendJob | null = null
    let result: TrendScheduleStatus | undefined
    const previousLatestJobId = lastLatestRecentJobId
    try {
      result = await runManaged(current, () =>
        getTrendScheduleStatus(current.token, current.requests.signal),
      )
      if (!result || session !== current) return
      scheduleStatus.value = result
      lastLatestRecentJobId = result.recentJobs[0]?.jobId ?? null
      if (syncLatest) {
        nextSyncCandidate = pickAutoSyncCandidate(result.recentJobs, previousLatestJobId)
      }
    } catch (failure: unknown) {
      if (session !== current) return
      if (failure instanceof ApiError && failure.status === 429) {
        scheduleWaitUntil.value = Date.now() + (failure.retryAfterSeconds ?? 5) * 1000
      }
      scheduleError.value = '暂时无法读取自动采集状态，请稍后重试。'
    } finally {
      if (session === current) scheduleBusy.value = false
    }
    if (!result || session !== current) return
    // 管理槽已释放后再串行拉取最新任务完整摘要，保证初始化在途并发严格 ≤ 1。
    if (nextSyncCandidate) {
      pinnedHistoryJobId = null
      briefingPeriodKey.value = undefined
      submissionNote.value = ''
      knownJobId.value = nextSyncCandidate.jobId
      remember(current)
      await refreshJob({ cascade: false, targetId: nextSyncCandidate.jobId })
      if (session !== current) return
      if (previousLatestJobId && previousLatestJobId !== nextSyncCandidate.jobId) {
        void refreshBriefing({ periodKey: undefined })
      }
      const synced = job.value
      if (synced && shouldRecheckScheduledBriefing(synced, result, true)) {
        startAutoBriefingRecheck(current)
      }
    }
  }

  async function toggleSchedulePaused(paused: boolean): Promise<boolean> {
    const current = session
    if (!current || scheduleToggling.value || Date.now() < scheduleWaitUntil.value) return false
    scheduleToggling.value = true
    scheduleError.value = ''
    try {
      const result = await runManaged(current, () =>
        setTrendSchedulePaused(current.token, paused, current.requests.signal),
      )
      if (!result || session !== current) return false
      scheduleStatus.value = result
      if (periodBoardStatus.value) {
        void refreshPeriodBoardStatus()
      }
      return true
    } catch (failure: unknown) {
      if (session !== current) return false
      if (failure instanceof ApiError && failure.status === 429) {
        scheduleWaitUntil.value = Date.now() + (failure.retryAfterSeconds ?? 5) * 1000
      }
      scheduleError.value =
        (failure instanceof ApiError && failure.message) ||
        (paused ? '暂时无法暂停自动采集，请稍后重试。' : '暂时无法恢复自动采集，请稍后重试。')
      return false
    } finally {
      if (session === current) scheduleToggling.value = false
    }
  }

  async function refreshPeriodBoardStatus(): Promise<void> {
    const current = session
    if (!current || periodBoardBusy.value) return
    periodBoardBusy.value = true
    periodBoardError.value = ''
    try {
      const result = await runManaged(current, () =>
        getTrendPeriodBoardStatus(current.token, current.requests.signal),
      )
      if (!result || session !== current) return
      periodBoardStatus.value = result
    } catch (failure: unknown) {
      if (session !== current) return
      periodBoardError.value =
        (failure instanceof ApiError && failure.message) ||
        '暂时无法读取周/月榜同步状态，请稍后重试。'
    } finally {
      if (session === current) periodBoardBusy.value = false
    }
  }

  function isTransientSyncDisconnect(failure: unknown): boolean {
    if (!(failure instanceof ApiError)) return false
    return (
      failure.status === 0 ||
      failure.status === 502 ||
      failure.status === 503 ||
      failure.status === 504
    )
  }

  function hasPeriodSummaryProgressed(
    before: TrendPeriodBoardAdminStatus['latestWeekly'],
    after: TrendPeriodBoardAdminStatus['latestWeekly'],
  ): boolean {
    if (!after) return false
    if (!before) return true
    if (after.periodKey !== before.periodKey) return true
    if (after.publishedAt !== before.publishedAt) return true
    const beforeFilled = before.reusedInsightCount + before.freshInsightCount
    const afterFilled = after.reusedInsightCount + after.freshInsightCount
    return afterFilled > beforeFilled
  }

  async function syncPeriodBoard(boardType: TrendPeriodBoardType): Promise<void> {
    const current = session
    if (!current || periodBoardSyncingType.value) return
    periodBoardSyncingType.value = boardType
    periodBoardError.value = ''
    periodBoardNote.value = ''
    const beforeSummary =
      boardType === 'WEEKLY'
        ? (periodBoardStatus.value?.latestWeekly ?? null)
        : (periodBoardStatus.value?.latestMonthly ?? null)
    try {
      const result = await runManaged(current, () =>
        syncTrendPeriodBoard(current.token, boardType, current.requests.signal),
      )
      if (!result || session !== current) return
      periodBoardNote.value = result.message
      if (result.outcome === 'PUBLISHED') {
        clearTrendEditionCache()
      }
      if (result.summary && periodBoardStatus.value) {
        periodBoardStatus.value = {
          ...periodBoardStatus.value,
          latestWeekly:
            boardType === 'WEEKLY' ? result.summary : periodBoardStatus.value.latestWeekly,
          latestMonthly:
            boardType === 'MONTHLY' ? result.summary : periodBoardStatus.value.latestMonthly,
        }
      }
    } catch (failure: unknown) {
      if (session !== current) return
      if (failure instanceof ApiError && failure.status === 429) {
        periodBoardError.value = failure.retryAfterSeconds
          ? `操作冷却中，请约 ${failure.retryAfterSeconds} 秒后再试。`
          : '操作过于频繁，请稍后再试。'
      } else if (isTransientSyncDisconnect(failure)) {
        // 长耗时补读在客户端或网关断连后，服务端可能已在后台落库；立即静默回刷一次服务端状态对账。
        try {
          const reconciled = await runManaged(current, () =>
            getTrendPeriodBoardStatus(current.token, current.requests.signal),
          )
          if (session !== current) return
          if (reconciled) {
            periodBoardStatus.value = reconciled
            const afterSummary =
              boardType === 'WEEKLY' ? reconciled.latestWeekly : reconciled.latestMonthly
            if (hasPeriodSummaryProgressed(beforeSummary, afterSummary)) {
              clearTrendEditionCache()
              periodBoardError.value = ''
              periodBoardNote.value = '连接虽曾超时，但服务端已完成归档并自动同步最新状态。'
              return
            }
            periodBoardError.value =
              '请求等待超时，服务端可能仍在后台补读中，请稍候点击「刷新状态」确认。'
            return
          }
        } catch {
          if (session !== current) return
        }
        periodBoardError.value =
          '连接中断或等待超时，服务端可能仍在后台处理，请稍候点击「刷新状态」确认。'
      } else {
        periodBoardError.value =
          (failure instanceof ApiError && failure.message) || '周期榜同步失败，请稍后重试。'
      }
    } finally {
      if (session === current) periodBoardSyncingType.value = null
    }
  }

  async function refreshModerationList(options?: {
    status?: TrendModerationStatus
    page?: number
    keepNote?: boolean
  }): Promise<void> {
    const current = session
    if (!current || moderationBusy.value) return
    const nextStatus = options?.status ?? moderationStatus.value
    const nextPage = options?.page ?? moderationPage.value
    moderationStatus.value = nextStatus
    moderationPage.value = nextPage
    moderationBusy.value = true
    moderationError.value = ''
    if (!options?.keepNote) moderationNote.value = ''
    try {
      const result = await runManaged(current, () =>
        getTrendModerationList(
          current.token,
          { status: nextStatus, page: nextPage, size: 20 },
          current.requests.signal,
        ),
      )
      if (!result || session !== current) return
      moderationList.value = result
    } catch (failure: unknown) {
      if (session !== current) return
      moderationError.value =
        (failure instanceof ApiError && failure.message) ||
        '暂时无法读取内容治理队列，请稍后重试。'
    } finally {
      if (session === current) moderationBusy.value = false
    }
  }

  async function decideModerationRepo(
    payload: TrendModerationDecisionRequest,
  ): Promise<boolean> {
    const current = session
    if (!current || moderationActingKey.value) return false
    const key = payload.repoKey ?? payload.fullName ?? 'manual'
    moderationActingKey.value = key
    moderationError.value = ''
    moderationNote.value = ''
    try {
      const result = await runManaged(current, () =>
        submitTrendModerationDecision(current.token, payload, current.requests.signal),
      )
      if (!result || session !== current) return false
      if (!result.tableAvailable) {
        moderationError.value = result.message
        return false
      }
      moderationNote.value = result.message
      clearTrendEditionCache()
      // 同步回刷当前状态队列，若当前页已空且页码 > 1 自动回退一页。
      const nextPage =
        moderationPage.value > 1 && (moderationList.value?.items.length ?? 0) <= 1
          ? moderationPage.value - 1
          : moderationPage.value
      await refreshModerationList({ status: moderationStatus.value, page: nextPage, keepNote: true })
      return true
    } catch (failure: unknown) {
      if (session !== current) return false
      moderationError.value =
        (failure instanceof ApiError && failure.message) || '治理操作失败，请稍后重试。'
      return false
    } finally {
      if (session === current) moderationActingKey.value = null
    }
  }

  async function scanExistingModerationRepos(): Promise<void> {
    const current = session
    if (!current || moderationScanning.value) return
    moderationScanning.value = true
    moderationError.value = ''
    moderationNote.value = ''
    try {
      const result = await runManaged(current, () =>
        scanTrendExistingRepos(current.token, current.requests.signal),
      )
      if (!result || session !== current) return
      if (!result.tableAvailable || !result.catalogAvailable) {
        moderationError.value = result.message
        return
      }
      moderationNote.value = result.message
      await refreshModerationList({
        status: result.newlyFlaggedCount > 0 ? 'PENDING_REVIEW' : moderationStatus.value,
        page: 1,
        keepNote: true,
      })
    } catch (failure: unknown) {
      if (session !== current) return
      moderationError.value =
        (failure instanceof ApiError && failure.message) || '存量仓库扫描失败，请稍后重试。'
    } finally {
      if (session === current) moderationScanning.value = false
    }
  }

  /**
   * 登录初始化编排：公开只读简报可并行加载，管理读接口严格串行（并发=1），
   * 为屋主在进页瞬间点击「更新本期日报」或「生成简报」预留 1 个实时并发槽位。
   */
  async function hydrate(current: OwnerSession): Promise<void> {
    void refreshBriefing()
    if (intent.value || knownJobId.value) {
      await refreshJob({ cascade: false })
    }
    if (session !== current) return
    await refreshScheduleStatus()
    if (session !== current) return
    await refreshPeriodBoardStatus()
    if (session !== current) return
    await refreshModerationList()
  }

  watch(
    [allowed, () => user.token, () => user.user?.id],
    ([canRead, token, ownerId]) => {
      reset()
      if (!canRead || !token || !ownerId) return
      session = {
        token,
        storageKey: `polyhouse:star-tide:${ownerId}`,
        requests: new AbortController(),
        inFlightManaged: 0,
        managedQueue: [],
      }
      restore(session)
      void hydrate(session)
    },
    { immediate: true },
  )
  onScopeDispose(reset)

  return {
    allowed,
    job,
    briefing,
    briefingPeriodKey,
    scheduleStatus,
    periodBoardStatus,
    moderationList,
    moderationStatus,
    moderationPage,
    intent,
    knownJobId,
    jobBusy,
    briefingBusy,
    briefingRechecking,
    scheduleBusy,
    scheduleToggling,
    briefingGenerating,
    periodBoardBusy,
    periodBoardSyncingType,
    moderationBusy,
    moderationScanning,
    moderationActingKey,
    jobError,
    briefingError,
    scheduleError,
    periodBoardError,
    moderationError,
    submissionNote,
    briefingNote,
    periodBoardNote,
    moderationNote,
    active,
    waiting,
    jobQueryWaiting,
    briefingWaiting,
    refreshJob,
    selectJob,
    submit,
    refreshBriefing,
    refreshScheduleStatus,
    toggleSchedulePaused,
    generateBriefing,
    refreshPeriodBoardStatus,
    syncPeriodBoard,
    refreshModerationList,
    decideModerationRepo,
    scanExistingModerationRepos,
  }
}
