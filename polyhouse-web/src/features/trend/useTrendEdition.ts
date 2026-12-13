import { onScopeDispose, ref, watch, type ComputedRef } from 'vue'
import { ApiError } from '../../api/index'
import {
  getTrendBriefing,
  getTrendPeriods,
  getTrendPeriodsByMonth,
  getTrendReport,
  getTrendWindow,
  isTrendDate,
  type TrendBriefing,
  type TrendPeriodStatus,
  type TrendPeriods,
  type TrendReport,
  type TrendWindowDays,
  type TrendWindowStats,
} from '../../api/trend'
import {
  extractYearMonth,
  findAdjacentAvailableDate,
  findNearestAvailableDate,
  isMonthOutOfBounds,
  parseIsoDate,
  parseYearMonth,
  shiftMonth,
} from '../../core/calendar'
import { useServiceWakeReadyEpoch } from '../../stores/useServiceWakeStore'

/** 单次跨月邻期探测最多翻阅的空月数量，防止极端稀疏归档连续触发限流。 */
const MAX_STEP_MONTH_PROBES = 12
/** 单类内存缓存上限：覆盖半个月以上来回翻阅，同时严格封顶内存占用。 */
const EDITION_CACHE_LIMIT = 16
/** 日报、7 日统计与已生成简报的内存有效期（5 分钟）。 */
const EDITION_CACHE_TTL_MS = 5 * 60 * 1000
/** 后端正常返回「当日无简报（ABSENT）」的短有效期（60 秒），防重复请求且不耽误补生成展示。 */
const BRIEFING_ABSENT_TTL_MS = 60 * 1000
/** 连续切换未命中缓存日期时的轻量防抖等待，合并快速连点，首屏与缓存命中零延迟。 */
const DATE_SWITCH_DEBOUNCE_MS = 150

interface CacheEntry<T> {
  value: T
  expiresAt: number
}

type CacheLookup<T> = { hit: true; value: T } | { hit: false }

/** 有界 LRU 内存缓存：命中刷新最近使用顺序，超限自动淘汰最久未读项，到期即时失效。 */
function createBoundedCache<T>(maxEntries: number) {
  const store = new Map<string, CacheEntry<T>>()
  return {
    get(key: string): CacheLookup<T> {
      const entry = store.get(key)
      if (!entry) return { hit: false }
      if (Date.now() >= entry.expiresAt) {
        store.delete(key)
        return { hit: false }
      }
      // 命中后重插到 Map 末尾，维持最近使用顺序（LRU）。
      store.delete(key)
      store.set(key, entry)
      return { hit: true, value: entry.value }
    },
    hasFresh(key: string): boolean {
      const entry = store.get(key)
      if (!entry) return false
      if (Date.now() >= entry.expiresAt) {
        store.delete(key)
        return false
      }
      return true
    },
    set(key: string, value: T, ttlMs: number): void {
      if (store.has(key)) store.delete(key)
      store.set(key, { value, expiresAt: Date.now() + ttlMs })
      while (store.size > maxEntries) {
        const oldestKey = store.keys().next().value
        if (oldestKey === undefined) break
        store.delete(oldestKey)
      }
    },
    clear(): void {
      store.clear()
    },
  }
}

/** 最新一期指针与首屏目录分页共用的单键常量。 */
const LATEST_EDITION_KEY = '__latest__'

/**
 * 同标签页模块级共享有界只读缓存：全站公开只读数据，离开星潮再返回 5 分钟内秒开；
 * 严格受 16 条 LRU 上限与 TTL 约束，且由屋主发布台发布新日报/新简报后主动失效。
 */
const sharedReportCache = createBoundedCache<TrendReport>(EDITION_CACHE_LIMIT)
const sharedWindowStatsCache = createBoundedCache<TrendWindowStats>(EDITION_CACHE_LIMIT)
const sharedWindowBriefingCache = createBoundedCache<TrendBriefing | null>(EDITION_CACHE_LIMIT)
const sharedLatestKeyCache = createBoundedCache<string>(1)
const sharedInitialPeriodsCache = createBoundedCache<TrendPeriods>(1)

/** 主动清空星潮模块级只读缓存（屋主发布新日报/简报后与单测隔离重置调用）。 */
export function clearTrendEditionCache(): void {
  sharedReportCache.clear()
  sharedWindowStatsCache.clear()
  sharedWindowBriefingCache.clear()
  sharedLatestKeyCache.clear()
  sharedInitialPeriodsCache.clear()
}

/** 手动输入日期异步核验结果（与 ArchiveDatePicker 解耦，供离散归档按月核验） */
export type TrendDateResolveResult =
  | { status: 'available'; date: string }
  | { status: 'missing'; date: string; nearestDate: string | null }
  | { status: 'error'; message: string }

/** 目录和详情共用当前期的快照。切期或切 7/30 日周期取消旧请求、复用共享有界缓存与轻量防抖，离开星潮仅中止在途请求。 */
export function useTrendEdition(
  edition: ComputedRef<unknown>,
  inDirectory: ComputedRef<boolean>,
  windowVisible: ComputedRef<boolean>,
  windowDays?: ComputedRef<TrendWindowDays>,
) {
  const report = ref<TrendReport | null>(null)
  const reportError = ref('')
  const loadingReport = ref(false)
  const noReport = ref(false)
  const dates = ref<string[]>([])
  const periodStatuses = ref<ReadonlyMap<string, TrendPeriodStatus>>(new Map())
  const earliestDate = ref<string | null>(null)
  const latestDate = ref<string | null>(null)
  const cursor = ref<string | null>(null)
  const loadingDates = ref(false)
  const dateError = ref(false)
  const loadingMonth = ref(false)
  const monthError = ref('')
  const dateBlockedUntil = ref(0)
  const windowStats = ref<TrendWindowStats | null>(null)
  const windowBriefing = ref<TrendBriefing | null>(null)
  const windowError = ref('')
  const loadingWindow = ref(false)
  const loadedMonths = ref<ReadonlySet<string>>(new Set())
  const inFlightMonths = new Map<string, { controller: AbortController; promise: Promise<string[]> }>()
  const reportCache = sharedReportCache
  const windowStatsCache = sharedWindowStatsCache
  const windowBriefingCache = sharedWindowBriefingCache
  let initialDatesPromise: Promise<void> | null = null
  let datesInitialized = false
  let reportBlockedUntil = 0
  let windowBlockedUntil = 0
  let lastFailedDateAppend = false
  let reportInitialized = false
  let lastReportFromCache = false
  let reportDebounceTimer: ReturnType<typeof setTimeout> | undefined
  let windowDebounceTimer: ReturnType<typeof setTimeout> | undefined
  let reportRequest: AbortController | undefined
  let datesRequest: AbortController | undefined
  let windowRequest: AbortController | undefined
  let briefingRequest: AbortController | undefined

  function clearReportDebounce() {
    if (reportDebounceTimer !== undefined) {
      clearTimeout(reportDebounceTimer)
      reportDebounceTimer = undefined
    }
  }

  function clearWindowDebounce() {
    if (windowDebounceTimer !== undefined) {
      clearTimeout(windowDebounceTimer)
      windowDebounceTimer = undefined
    }
  }

  function markMonthsLoaded(yearMonths: readonly string[]) {
    let changed = false
    const next = new Set(loadedMonths.value)
    for (const ym of yearMonths) {
      if (parseYearMonth(ym) && !next.has(ym)) {
        next.add(ym)
        changed = true
      }
    }
    if (changed) loadedMonths.value = next
  }

  /**
   * 依据首屏无游标分页结果推导已被完整覆盖的自然月，直接标记入 loadedMonths 以消除首屏二次请求。
   * - nextBefore === null：全站最新至已返回最旧期已无更早数据，当月必然完整覆盖；若最旧项已触达 earliestDate，
   *   则整个 [earliestYm..topYm] 均已完整覆盖；
   * - nextBefore !== null：从最新月往回，凡当月 1 日不早于最旧返回项的整月均已被本页完整覆盖。
   */
  function markCoveredMonthsFromInitialPage(
    items: readonly string[],
    nextBefore: string | null,
    earliest?: string | null,
    latest?: string | null,
  ) {
    const topDate = latest ?? items[0] ?? null
    const topYm = extractYearMonth(topDate)
    if (!topYm) return

    const sortedItems = [...items].filter((d) => Boolean(parseIsoDate(d))).sort()
    const oldestItem = sortedItems[0] ?? null
    const covered: string[] = []

    if (nextBefore === null) {
      covered.push(topYm)
      const earliestYm = extractYearMonth(earliest)
      if (earliestYm && oldestItem && earliest && oldestItem <= earliest) {
        let cursorYm: string | null = topYm
        let guard = 0
        while (cursorYm && cursorYm >= earliestYm && guard < 120) {
          covered.push(cursorYm)
          cursorYm = shiftMonth(cursorYm, -1)
          guard += 1
        }
      }
    } else if (oldestItem) {
      let cursorYm: string | null = topYm
      let guard = 0
      while (cursorYm && `${cursorYm}-01` >= oldestItem && guard < 24) {
        covered.push(cursorYm)
        cursorYm = shiftMonth(cursorYm, -1)
        guard += 1
      }
    }

    if (covered.length) markMonthsLoaded(covered)
  }

  function mergeDates(incoming: readonly string[]) {
    if (!incoming.length) return
    dates.value = [...new Set([...dates.value, ...incoming])].sort().reverse()
  }

  function mergePeriodStatuses(incoming?: readonly TrendPeriodStatus[]) {
    if (!incoming?.length) return
    const next = new Map(periodStatuses.value)
    let changed = false
    for (const item of incoming) {
      const prev = next.get(item.date)
      if (!prev || prev.status !== item.status || prev.duplicateOfDate !== item.duplicateOfDate) {
        next.set(item.date, item)
        changed = true
      }
    }
    if (changed) periodStatuses.value = next
  }

  function syncReportBoardStatus(view: TrendReport) {
    if (!view.boardStatus) return
    mergePeriodStatuses([
      {
        date: view.periodKey,
        status: view.boardStatus,
        duplicateOfDate: view.duplicateOfDate,
      },
    ])
  }

  function applyBounds(earliest?: string | null, latest?: string | null) {
    if (earliest) earliestDate.value = earliest
    if (latest) latestDate.value = latest
  }

  async function loadBriefing(anchorKey: string, bypassCache = false) {
    briefingRequest?.abort()
    if (!bypassCache) {
      const cached = windowBriefingCache.get(anchorKey)
      if (cached.hit) {
        windowBriefing.value = cached.value
        return
      }
    }
    const request = new AbortController()
    briefingRequest = request
    try {
      const result = await getTrendBriefing(anchorKey, request.signal)
      if (!request.signal.aborted) {
        const resolved = result.status === 'READY' ? result : null
        windowBriefing.value = resolved
        windowBriefingCache.set(
          anchorKey,
          resolved,
          result.status === 'READY' ? EDITION_CACHE_TTL_MS : BRIEFING_ABSENT_TTL_MS,
        )
      }
    } catch {
      // 简报读取失败静默降级且不写缓存，绝不阻断或干扰 2A 确定性统计展示。
      if (!request.signal.aborted) windowBriefing.value = null
    }
  }

  function currentWindowDays(): TrendWindowDays {
    return windowDays?.value === 30 ? 30 : 7
  }

  function windowCacheKey(anchorKey: string, days: TrendWindowDays): string {
    return `${days}:${anchorKey}`
  }

  async function fetchWindow(anchorKey?: string, bypassCache = false) {
    const key = anchorKey ?? report.value?.periodKey
    const days = currentWindowDays()
    clearWindowDebounce()
    windowRequest?.abort()
    briefingRequest?.abort()
    windowError.value = ''
    loadingWindow.value = false
    if (!key || !isTrendDate(key)) {
      windowStats.value = null
      windowBriefing.value = null
      return
    }
    const cacheKey = windowCacheKey(key, days)
    if (!bypassCache) {
      const cached = windowStatsCache.get(cacheKey)
      if (cached.hit) {
        windowStats.value = cached.value
        if (days === 7) {
          void loadBriefing(key, false)
        } else {
          windowBriefing.value = null
        }
        return
      }
    }
    if (Date.now() < windowBlockedUntil) {
      windowStats.value = null
      windowBriefing.value = null
      windowError.value = `近 ${days} 日统计请求过于频繁，请稍后重试。`
      return
    }
    const request = new AbortController()
    windowRequest = request
    loadingWindow.value = true
    if (days === 7) {
      void loadBriefing(key, bypassCache)
    } else {
      // 30 日风向严守零 AI 费用原则，不请求 7 日风口简报。
      windowBriefing.value = null
    }
    try {
      const result = await getTrendWindow(key, request.signal, days)
      if (!request.signal.aborted) {
        windowStats.value = result
        windowStatsCache.set(cacheKey, result, EDITION_CACHE_TTL_MS)
      }
    } catch (failure: unknown) {
      if (request.signal.aborted) return
      windowStats.value = null
      if (failure instanceof ApiError && failure.status === 429) {
        windowBlockedUntil = Date.now() + (failure.retryAfterSeconds ?? 2) * 1000
        windowError.value = `近 ${days} 日统计请求过于频繁，请稍后重试。`
      } else if (failure instanceof ApiError && failure.status === 503 && failure.message) {
        windowError.value = failure.message
      } else {
        windowError.value = `近 ${days} 日榜内统计暂时无法读取，不影响当期日报阅读。`
      }
    } finally {
      if (!request.signal.aborted) loadingWindow.value = false
    }
  }

  function scheduleWindowLoad(anchorKey: string, debounce: boolean) {
    const days = currentWindowDays()
    if (!debounce || windowStatsCache.hasFresh(windowCacheKey(anchorKey, days))) {
      void fetchWindow(anchorKey, false)
      return
    }
    clearWindowDebounce()
    windowRequest?.abort()
    briefingRequest?.abort()
    windowStats.value = null
    windowBriefing.value = null
    windowError.value = ''
    loadingWindow.value = true
    windowDebounceTimer = setTimeout(() => {
      windowDebounceTimer = undefined
      void fetchWindow(anchorKey, false)
    }, DATE_SWITCH_DEBOUNCE_MS)
  }

  async function loadWindow(anchorKey?: string) {
    return fetchWindow(anchorKey, false)
  }

  async function fetchReport(useCache: boolean) {
    clearReportDebounce()
    clearWindowDebounce()
    reportRequest?.abort()
    windowRequest?.abort()
    briefingRequest?.abort()
    windowError.value = ''
    loadingWindow.value = false
    noReport.value = false
    reportError.value = ''
    loadingReport.value = false
    const day = edition.value
    if (day !== undefined && !isTrendDate(day)) {
      lastReportFromCache = false
      report.value = null
      windowStats.value = null
      windowBriefing.value = null
      reportError.value = '日期格式无效，请重新选择日报期次。'
      return
    }
    if (useCache) {
      const targetKey =
        typeof day === 'string'
          ? day
          : (() => {
              const latestHit = sharedLatestKeyCache.get(LATEST_EDITION_KEY)
              return latestHit.hit ? latestHit.value : null
            })()
      if (targetKey) {
        const cached = reportCache.get(targetKey)
        if (cached.hit) {
          lastReportFromCache = true
          if (report.value?.periodKey !== cached.value.periodKey) {
            windowStats.value = null
            windowBriefing.value = null
          }
          report.value = cached.value
          mergeDates([cached.value.periodKey])
          syncReportBoardStatus(cached.value)
          if (!day) latestDate.value = cached.value.periodKey
          return
        }
      }
    }
    lastReportFromCache = false
    report.value = null
    windowStats.value = null
    windowBriefing.value = null
    if (Date.now() < reportBlockedUntil) {
      reportError.value = '请求过于频繁，请稍后重试。'
      return
    }
    const request = new AbortController()
    reportRequest = request
    loadingReport.value = true
    try {
      const result = await getTrendReport(day, request.signal)
      if (!request.signal.aborted) {
        report.value = result
        reportCache.set(result.periodKey, result, EDITION_CACHE_TTL_MS)
        mergeDates([result.periodKey])
        syncReportBoardStatus(result)
        if (!day) {
          const previousLatest = sharedLatestKeyCache.get(LATEST_EDITION_KEY)
          sharedLatestKeyCache.set(LATEST_EDITION_KEY, result.periodKey, EDITION_CACHE_TTL_MS)
          latestDate.value = result.periodKey
          // 手动强刷发现最新一期已更新时顺带作废旧首屏目录缓存，确保新日期可立即进入日历。
          if (previousLatest.hit && previousLatest.value !== result.periodKey) {
            sharedInitialPeriodsCache.clear()
          }
        }
      }
    } catch (failure: unknown) {
      if (request.signal.aborted) return
      if (failure instanceof ApiError && failure.status === 404) noReport.value = true
      else if (failure instanceof ApiError && failure.status === 429) {
        reportBlockedUntil = Date.now() + (failure.retryAfterSeconds ?? 2) * 1000
        reportError.value = '请求过于频繁，请稍后重试。'
      } else reportError.value = '暂时无法读取日报，请稍后重试。'
    } finally {
      if (!request.signal.aborted) loadingReport.value = false
    }
  }

  function hasFreshReport(day: unknown): boolean {
    if (typeof day === 'string') return reportCache.hasFresh(day)
    if (day === undefined) {
      const latestHit = sharedLatestKeyCache.get(LATEST_EDITION_KEY)
      return latestHit.hit && reportCache.hasFresh(latestHit.value)
    }
    return false
  }

  function scheduleReportLoad(debounce: boolean) {
    const day = edition.value
    if (!debounce || (day !== undefined && !isTrendDate(day)) || hasFreshReport(day)) {
      void fetchReport(true)
      return
    }
    clearReportDebounce()
    clearWindowDebounce()
    reportRequest?.abort()
    windowRequest?.abort()
    briefingRequest?.abort()
    lastReportFromCache = false
    report.value = null
    windowStats.value = null
    windowBriefing.value = null
    windowError.value = ''
    loadingWindow.value = false
    noReport.value = false
    reportError.value = ''
    loadingReport.value = true
    reportDebounceTimer = setTimeout(() => {
      reportDebounceTimer = undefined
      void fetchReport(true)
    }, DATE_SWITCH_DEBOUNCE_MS)
  }

  /** 显式重新读取当期日报（绕过内存缓存并取消待发防抖），保持无参签名以兼容按钮点击事件。 */
  async function loadReport() {
    return fetchReport(false)
  }

  async function loadDates(append = false): Promise<void> {
    if (loadingDates.value || Date.now() < dateBlockedUntil.value) return
    const before = append ? cursor.value : null
    if (append && !before) return
    if (!append) {
      const cached = sharedInitialPeriodsCache.get(LATEST_EDITION_KEY)
      if (cached.hit) {
        dateError.value = false
        dates.value = [...new Set([...dates.value, ...cached.value.items])].sort().reverse()
        mergePeriodStatuses(cached.value.periodStatuses)
        cursor.value = cached.value.nextBefore
        applyBounds(cached.value.earliestDate, cached.value.latestDate)
        markCoveredMonthsFromInitialPage(
          cached.value.items,
          cached.value.nextBefore,
          cached.value.earliestDate,
          cached.value.latestDate,
        )
        datesInitialized = true
        lastFailedDateAppend = false
        return
      }
    }
    const request = new AbortController()
    datesRequest = request
    loadingDates.value = true
    dateError.value = false
    const task: Promise<void> = (async () => {
      try {
        const result = await getTrendPeriods(before ?? undefined, request.signal)
        if (request.signal.aborted) return
        // 统一按降序去重合并，避免首屏目录晚到或重试成功时擦除已按月加载的历史日期。
        mergeDates(result.items)
        mergePeriodStatuses(result.periodStatuses)
        cursor.value = result.nextBefore
        applyBounds(result.earliestDate, result.latestDate)
        if (!append) {
          datesInitialized = true
          sharedInitialPeriodsCache.set(LATEST_EDITION_KEY, result, EDITION_CACHE_TTL_MS)
          markCoveredMonthsFromInitialPage(
            result.items,
            result.nextBefore,
            result.earliestDate,
            result.latestDate,
          )
        }
        lastFailedDateAppend = false
      } catch (failure: unknown) {
        if (request.signal.aborted) return
        dateError.value = true
        // 记住失败时的分页方向，重试历史时才能接回中断的游标而不是覆盖回首页。
        lastFailedDateAppend = append
        if (failure instanceof ApiError && failure.status === 429)
          dateBlockedUntil.value = Date.now() + (failure.retryAfterSeconds ?? 2) * 1000
      } finally {
        if (!request.signal.aborted) loadingDates.value = false
        if (!append && datesRequest === request) initialDatesPromise = null
      }
    })()
    if (!append) initialDatesPromise = task
    return task
  }

  /** 按自然月（YYYY-MM）拉取并缓存该月全部已发布日期；已缓存或同月在途请求直接复用，零重复请求。 */
  async function loadMonth(yearMonth: string, force = false): Promise<string[]> {
    if (!parseYearMonth(yearMonth)) return []
    if (!force && loadedMonths.value.has(yearMonth)) {
      monthError.value = ''
      return dates.value.filter((item) => item.startsWith(`${yearMonth}-`))
    }
    const existing = inFlightMonths.get(yearMonth)
    if (!force && existing) {
      return existing.promise
    }
    if (force && existing) {
      existing.controller.abort()
      inFlightMonths.delete(yearMonth)
    }
    if (Date.now() < dateBlockedUntil.value) {
      monthError.value = '日期查询过于频繁，请稍后重试。'
      return []
    }
    const controller = new AbortController()
    monthError.value = ''
    const promise = (async (): Promise<string[]> => {
      try {
        const result = await getTrendPeriodsByMonth(yearMonth, controller.signal)
        if (controller.signal.aborted) return []
        markMonthsLoaded([yearMonth])
        mergeDates(result.items)
        mergePeriodStatuses(result.periodStatuses)
        applyBounds(result.earliestDate, result.latestDate)
        return result.items
      } catch (failure: unknown) {
        if (controller.signal.aborted) return []
        if (failure instanceof ApiError && failure.status === 429) {
          dateBlockedUntil.value = Date.now() + (failure.retryAfterSeconds ?? 2) * 1000
          monthError.value = '日期查询过于频繁，请稍后重试。'
        } else {
          monthError.value = '本月归档暂时无法读取，请稍后重试。'
        }
        return []
      } finally {
        if (inFlightMonths.get(yearMonth)?.controller === controller) {
          inFlightMonths.delete(yearMonth)
        }
        loadingMonth.value = inFlightMonths.size > 0
      }
    })()
    inFlightMonths.set(yearMonth, { controller, promise })
    loadingMonth.value = inFlightMonths.size > 0
    return promise
  }

  /**
   * 跨月解析当前日期的上一期或下一期：优先命中内存缓存，未命中时沿边界按月向前/向后探测。
   */
  async function resolveAdjacentDate(
    currentDate: string,
    direction: 'prev' | 'next',
  ): Promise<string | null> {
    const cached = findAdjacentAvailableDate(currentDate, dates.value, direction)
    if (cached) return cached
    let probeYm = extractYearMonth(currentDate)
    if (!probeYm) return null
    const step = direction === 'prev' ? -1 : 1
    for (let i = 0; i < MAX_STEP_MONTH_PROBES; i += 1) {
      probeYm = shiftMonth(probeYm, step)
      if (!probeYm) return null
      if (isMonthOutOfBounds(probeYm, earliestDate.value, latestDate.value)) return null
      const monthItems = await loadMonth(probeYm)
      if (monthError.value) return null
      if (monthItems.length) {
        return findAdjacentAvailableDate(currentDate, dates.value, direction)
      }
    }
    return null
  }

  /**
   * 核验指定自然日是否存在已发布日报：先命中内存，未加载月则按月拉取；
   * 若该日缺采，顺手定位最近一期有内容日期，避免用户盲跳 404。
   */
  async function ensureDateAvailable(isoDate: string): Promise<TrendDateResolveResult> {
    if (!parseIsoDate(isoDate)) {
      return { status: 'missing', date: isoDate, nearestDate: null }
    }
    if (dates.value.includes(isoDate)) {
      return { status: 'available', date: isoDate }
    }
    const ym = extractYearMonth(isoDate)
    if (!ym) {
      return { status: 'missing', date: isoDate, nearestDate: null }
    }
    if (initialDatesPromise && !loadedMonths.value.has(ym)) {
      await initialDatesPromise
      if (dates.value.includes(isoDate)) {
        return { status: 'available', date: isoDate }
      }
    }
    if (!loadedMonths.value.has(ym)) {
      await loadMonth(ym)
      if (!loadedMonths.value.has(ym)) {
        return {
          status: 'error',
          message: monthError.value || '该月归档暂时无法读取，请稍后重试。',
        }
      }
    }
    if (dates.value.includes(isoDate)) {
      return { status: 'available', date: isoDate }
    }
    let nearestDate = findNearestAvailableDate(isoDate, dates.value)
    if (!nearestDate) {
      nearestDate =
        (await resolveAdjacentDate(isoDate, 'prev')) ??
        (await resolveAdjacentDate(isoDate, 'next'))
    }
    return { status: 'missing', date: isoDate, nearestDate }
  }

  /** 按上一次失败的分页方向重试历史日期，保留已加载页和游标位置。 */
  function retryDates(): Promise<void> {
    return loadDates(lastFailedDateAppend)
  }

  watch(
    edition,
    (day) => {
      const isInitial = !reportInitialized
      reportInitialized = true
      if (day === undefined || day !== report.value?.periodKey) {
        scheduleReportLoad(!isInitial)
      }
    },
    { immediate: true },
  )
  watch(
    inDirectory,
    (visible) => {
      if (visible && !datesInitialized) void loadDates()
    },
    { immediate: true },
  )
  // 当目录页当前期号就绪时，先等待首屏分页收敛再按需预热当月日历，避免与 loadDates 并发发重复请求。
  watch(
    [inDirectory, () => report.value?.periodKey],
    async ([visible, periodKey]) => {
      if (!visible || !periodKey) return
      const ym = extractYearMonth(periodKey)
      if (!ym) return
      if (initialDatesPromise) await initialDatesPromise
      if (!inDirectory.value || report.value?.periodKey !== periodKey) return
      if (!loadedMonths.value.has(ym)) void loadMonth(ym)
    },
    { immediate: true },
  )
  // 仅当用户切换到「趋势风向」视图且当期锚点就绪时才按需加载；切期或切换 7/30 日自动复用独立缓存或取消旧请求。
  watch(
    [windowVisible, () => report.value?.periodKey, () => currentWindowDays()],
    ([visible, periodKey, days], previous) => {
      if (!visible) {
        clearWindowDebounce()
        return
      }
      if (!periodKey) return
      if (windowStats.value?.anchorDate === periodKey && windowStats.value?.windowDays === days) {
        return
      }
      const prevVisible = Boolean(previous?.[0])
      const prevDays = previous?.[2]
      const daysChanged = prevDays !== undefined && prevDays !== days
      scheduleWindowLoad(periodKey, !daysChanged && prevVisible && lastReportFromCache)
    },
    { immediate: true },
  )
  const wakeReadyEpoch = useServiceWakeReadyEpoch()
  // 云端后端从休眠唤醒就绪后，自动静默补刷仍停留在可恢复错误态的日报/日历/风向，已成功加载的不打扰。
  watch(wakeReadyEpoch, (epoch, previous) => {
    if (!epoch || epoch === previous) return
    const now = Date.now()
    if (
      reportError.value &&
      reportError.value !== '日期格式无效，请重新选择日报期次。' &&
      !loadingReport.value &&
      now >= reportBlockedUntil
    ) {
      void fetchReport(false)
    }
    if (inDirectory.value && dateError.value && !loadingDates.value && now >= dateBlockedUntil.value) {
      void retryDates()
    }
    if (
      windowVisible.value &&
      windowError.value &&
      !loadingWindow.value &&
      now >= windowBlockedUntil
    ) {
      void fetchWindow(undefined, false)
    }
    if (monthError.value && !loadingMonth.value && now >= dateBlockedUntil.value) {
      monthError.value = ''
      const currentYm = extractYearMonth(report.value?.periodKey)
      if (inDirectory.value && currentYm && !loadedMonths.value.has(currentYm)) {
        void loadMonth(currentYm)
      }
    }
  })
  onScopeDispose(() => {
    clearReportDebounce()
    clearWindowDebounce()
    reportRequest?.abort()
    datesRequest?.abort()
    for (const entry of inFlightMonths.values()) entry.controller.abort()
    inFlightMonths.clear()
    windowRequest?.abort()
    briefingRequest?.abort()
  })
  return {
    report,
    reportError,
    loadingReport,
    noReport,
    loadReport,
    dates,
    periodStatuses,
    earliestDate,
    latestDate,
    loadedMonths,
    cursor,
    dateError,
    loadingDates,
    loadingMonth,
    monthError,
    loadDates,
    loadMonth,
    resolveAdjacentDate,
    ensureDateAvailable,
    retryDates,
    windowStats,
    windowBriefing,
    windowError,
    loadingWindow,
    loadWindow,
  }
}
