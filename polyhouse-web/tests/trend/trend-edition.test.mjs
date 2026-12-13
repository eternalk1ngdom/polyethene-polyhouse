import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import test from 'node:test'
import { computed, effectScope, ref } from 'vue'
import ts from 'typescript'

const codeUrl = (code) => `data:text/javascript;base64,${Buffer.from(code).toString('base64')}`

function compile(source, replacements = {}) {
  let output = ts.transpileModule(source, {
    compilerOptions: { module: ts.ModuleKind.ESNext, target: ts.ScriptTarget.ES2022 },
  }).outputText
  for (const [from, to] of Object.entries(replacements)) {
    output = output.replaceAll(`from '${from}'`, `from '${to}'`)
    output = output.replaceAll(`from "${from}"`, `from "${to}"`)
  }
  return codeUrl(output)
}

const apiIndexUrl = compile(
  await readFile(new URL('../../src/api/index.ts', import.meta.url), 'utf8'),
  { axios: import.meta.resolve('axios') },
)

const trendStubUrl = codeUrl(`
  const defaults = {
    getTrendReport: async () => ({
      reportId: 'r-1',
      periodType: 'DAILY',
      periodKey: '2026-11-25',
      capturedAt: '2026-11-25T00:00:00Z',
      publishedAt: '2026-11-25T00:00:00Z',
      sourceUrl: 'https://github.com/trending',
      insightComplete: true,
      items: [],
    }),
    getTrendPeriods: async () => ({
      periodType: 'DAILY',
      items: [],
      nextBefore: null,
      earliestDate: null,
      latestDate: null,
    }),
    getTrendPeriodsByMonth: async () => ({
      periodType: 'DAILY',
      items: [],
      nextBefore: null,
      earliestDate: null,
      latestDate: null,
    }),
    getTrendWindow: async () => null,
    getTrendBriefing: async () => ({ status: 'ABSENT' }),
  }
  export const handlers = { ...defaults }
  export const resetHandlers = () => Object.assign(handlers, defaults)
  export const isTrendDate = (v) => typeof v === 'string' && /^\\d{4}-\\d{2}-\\d{2}$/.test(v)
  export const getTrendReport = (...args) => handlers.getTrendReport(...args)
  export const getTrendPeriods = (...args) => handlers.getTrendPeriods(...args)
  export const getTrendPeriodsByMonth = (...args) => handlers.getTrendPeriodsByMonth(...args)
  export const getTrendWindow = (...args) => handlers.getTrendWindow(...args)
  export const getTrendBriefing = (...args) => handlers.getTrendBriefing(...args)
`)

const calendarUrl = compile(
  await readFile(new URL('../../src/core/calendar.ts', import.meta.url), 'utf8'),
)

const wakeStubUrl = codeUrl(`
  import { ref } from '${import.meta.resolve('vue')}'
  export const useServiceWakeReadyEpoch = () => ref(0)
`)

const { useTrendEdition, clearTrendEditionCache } = await import(
  compile(await readFile(new URL('../../src/features/trend/useTrendEdition.ts', import.meta.url), 'utf8'), {
    vue: import.meta.resolve('vue'),
    '../../api/index': apiIndexUrl,
    '../../api/trend': trendStubUrl,
    '../../core/calendar': calendarUrl,
    '../../stores/useServiceWakeStore': wakeStubUrl,
  })
)
const { ApiError } = await import(apiIndexUrl)
const { handlers, resetHandlers: resetStubHandlers } = await import(trendStubUrl)

function resetHandlers() {
  resetStubHandlers()
  clearTrendEditionCache()
}

// 用微任务冲刷代替真实 setTimeout(0)，确保异步 watch 与 Promise 链确定性收敛。
async function flushMicrotasks() {
  for (let i = 0; i < 6; i += 1) await Promise.resolve()
}

test('首屏历史失败后重试仍拉取第一页，追加分页失败后重试保留游标并继续追加', async (t) => {
  t.after(resetHandlers)
  const cursors = []
  let callIndex = 0
  handlers.getTrendPeriods = async (before) => {
    cursors.push(before ?? null)
    callIndex += 1
    if (callIndex === 1) throw new Error('first page down')
    if (callIndex === 2) {
      return { periodType: 'DAILY', items: ['2026-11-25', '2026-11-24'], nextBefore: '2026-11-24' }
    }
    if (callIndex === 3) throw new Error('second page down')
    return { periodType: 'DAILY', items: ['2026-11-23', '2026-11-22'], nextBefore: null }
  }

  const scope = effectScope()
  t.after(() => scope.stop())
  const edition = ref(undefined)
  const inDirectory = ref(true)
  const windowVisible = ref(false)
  const state = scope.run(() =>
    useTrendEdition(
      computed(() => edition.value),
      computed(() => inDirectory.value),
      computed(() => windowVisible.value),
    ),
  )

  // 1. 首屏历史失败 → 重试历史仍请求无游标首页。
  await flushMicrotasks()
  assert.equal(state.dateError.value, true)
  assert.deepEqual(cursors, [null])

  await state.retryDates()
  assert.equal(state.dateError.value, false)
  assert.deepEqual(state.dates.value, ['2026-11-25', '2026-11-24'])
  assert.equal(state.cursor.value, '2026-11-24')
  assert.deepEqual(cursors, [null, null])

  // 2. 点击更早日期失败 → 重试历史应沿用原游标并保留首页结果。
  await state.loadDates(true)
  assert.equal(state.dateError.value, true)
  assert.deepEqual(state.dates.value, ['2026-11-25', '2026-11-24'])
  assert.equal(state.cursor.value, '2026-11-24')

  await state.retryDates()
  assert.equal(state.dateError.value, false)
  assert.deepEqual(cursors, [null, null, '2026-11-24', '2026-11-24'])
  assert.deepEqual(state.dates.value, ['2026-11-25', '2026-11-24', '2026-11-23', '2026-11-22'])
  assert.equal(state.cursor.value, null)
})

test('追加分页触发 429 限流时，重试历史按可控时钟严格遵守冷却边界并沿用原游标', async (t) => {
  t.after(resetHandlers)
  // 使用可控时间源代替真实 setTimeout，精准覆盖 2000ms 冷却的差一边界（1999ms 拦截、2000ms 放行）。
  let now = 1_764_000_000_000
  t.mock.method(Date, 'now', () => now)

  const cursors = []
  let callIndex = 0
  handlers.getTrendPeriods = async (before) => {
    cursors.push(before ?? null)
    callIndex += 1
    if (callIndex === 1) {
      return { periodType: 'DAILY', items: ['2026-11-25'], nextBefore: '2026-11-25' }
    }
    if (callIndex === 2) {
      throw new ApiError('请求过于频繁', 429, undefined, 2)
    }
    return { periodType: 'DAILY', items: ['2026-11-24'], nextBefore: null }
  }

  const scope = effectScope()
  t.after(() => scope.stop())
  const state = scope.run(() =>
    useTrendEdition(
      computed(() => undefined),
      computed(() => true),
      computed(() => false),
    ),
  )

  await flushMicrotasks()
  await state.loadDates(true)
  assert.equal(state.dateError.value, true)
  assert.deepEqual(cursors, [null, '2026-11-25'])

  // 冷却期内（含差一边界 1999ms）点击重试均不会提前发请求。
  for (const offsetMs of [0, 1999]) {
    now = 1_764_000_000_000 + offsetMs
    await state.retryDates()
    assert.deepEqual(cursors, [null, '2026-11-25'])
  }

  // 恰好到达 2000ms 冷却结束边界，再次重试携带原游标并成功追加。
  now = 1_764_000_000_000 + 2000
  await state.retryDates()
  assert.equal(state.dateError.value, false)
  assert.deepEqual(cursors, [null, '2026-11-25', '2026-11-25'])
  assert.deepEqual(state.dates.value, ['2026-11-25', '2026-11-24'])
})

test('首屏已完整覆盖当月时免二次按月请求，且同月并发请求自动去重', async (t) => {
  const cases = [
    {
      name: '全站数据少于一页（nextBefore 为 null）时首屏仅请求一次 periods，不发按月查询',
      periodsResponse: {
        periodType: 'DAILY',
        items: ['2026-11-25', '2026-11-24', '2026-11-18'],
        nextBefore: null,
        earliestDate: '2026-11-18',
        latestDate: '2026-11-25',
      },
      expectLoadedMonths: ['2026-11'],
    },
    {
      name: '跨月分页但最旧项不晚于当月 1 日时，同样标记当月已完整覆盖免二次请求',
      periodsResponse: {
        periodType: 'DAILY',
        items: ['2026-11-25', '2026-11-01', '2026-10-28'],
        nextBefore: '2026-10-28',
        earliestDate: '2026-09-15',
        latestDate: '2026-11-25',
      },
      expectLoadedMonths: ['2026-11'],
    },
  ]

  for (const item of cases) {
    await t.test(item.name, async (st) => {
      st.after(resetHandlers)
      let periodsCalls = 0
      const monthCalls = []
      handlers.getTrendPeriods = async () => {
        periodsCalls += 1
        return item.periodsResponse
      }
      handlers.getTrendPeriodsByMonth = async (month) => {
        monthCalls.push(month)
        return {
          periodType: 'DAILY',
          items: [],
          nextBefore: null,
          earliestDate: item.periodsResponse.earliestDate,
          latestDate: item.periodsResponse.latestDate,
        }
      }

      const scope = effectScope()
      st.after(() => scope.stop())
      const state = scope.run(() =>
        useTrendEdition(
          computed(() => undefined),
          computed(() => true),
          computed(() => false),
        ),
      )

      await flushMicrotasks()
      assert.equal(periodsCalls, 1)
      assert.deepEqual(monthCalls, [])
      for (const ym of item.expectLoadedMonths) {
        assert.equal(state.loadedMonths.value.has(ym), true)
      }
    })
  }

  await t.test('同月并发调用 loadMonth 复用在途 Promise，严格只发 1 次网络请求', async (st) => {
    st.after(resetHandlers)
    let resolveMonth
    let monthReqCount = 0
    handlers.getTrendPeriods = async () => ({
      periodType: 'DAILY',
      items: ['2026-11-25'],
      nextBefore: null,
      earliestDate: '2026-10-01',
      latestDate: '2026-11-25',
    })
    handlers.getTrendPeriodsByMonth = () => {
      monthReqCount += 1
      return new Promise((resolve) => {
        resolveMonth = resolve
      })
    }

    const scope = effectScope()
    st.after(() => scope.stop())
    const state = scope.run(() =>
      useTrendEdition(
        computed(() => undefined),
        computed(() => true),
        computed(() => false),
      ),
    )

    await flushMicrotasks()
    const p1 = state.loadMonth('2026-10')
    const p2 = state.loadMonth('2026-10')
    assert.equal(monthReqCount, 1)
    assert.equal(state.loadingMonth.value, true)

    resolveMonth({
      periodType: 'DAILY',
      items: ['2026-10-20', '2026-10-15'],
      nextBefore: null,
      earliestDate: '2026-10-01',
      latestDate: '2026-11-25',
    })
    const [r1, r2] = await Promise.all([p1, p2])
    assert.deepEqual(r1, ['2026-10-20', '2026-10-15'])
    assert.deepEqual(r2, ['2026-10-20', '2026-10-15'])
    assert.equal(state.loadingMonth.value, false)
    assert.equal(state.loadedMonths.value.has('2026-10'), true)
  })
})

test('按月查询自动补全未覆盖月份、缓存已读月并支持跨空月解析邻期与手输核验', async (t) => {
  t.after(resetHandlers)
  const monthCalls = []
  handlers.getTrendPeriods = async () => ({
    periodType: 'DAILY',
    items: ['2026-11-25', '2026-11-18'],
    nextBefore: '2026-11-18',
    earliestDate: '2026-09-15',
    latestDate: '2026-11-25',
  })
  handlers.getTrendPeriodsByMonth = async (month) => {
    monthCalls.push(month)
    if (month === '2026-11') {
      return {
        periodType: 'DAILY',
        items: ['2026-11-25', '2026-11-18', '2026-11-02'],
        nextBefore: null,
        earliestDate: '2026-09-15',
        latestDate: '2026-11-25',
      }
    }
    if (month === '2026-10') {
      return {
        periodType: 'DAILY',
        items: [],
        nextBefore: null,
        earliestDate: '2026-09-15',
        latestDate: '2026-11-25',
      }
    }
    if (month === '2026-09') {
      return {
        periodType: 'DAILY',
        items: ['2026-09-28', '2026-09-15'],
        nextBefore: null,
        earliestDate: '2026-09-15',
        latestDate: '2026-11-25',
      }
    }
    return { periodType: 'DAILY', items: [], nextBefore: null, earliestDate: '2026-09-15', latestDate: '2026-11-25' }
  }

  const scope = effectScope()
  t.after(() => scope.stop())
  const state = scope.run(() =>
    useTrendEdition(
      computed(() => undefined),
      computed(() => true),
      computed(() => false),
    ),
  )

  await flushMicrotasks()
  assert.equal(state.earliestDate.value, '2026-09-15')
  assert.equal(state.latestDate.value, '2026-11-25')
  // 首屏最旧项 11-18 晚于 11-01，故自动补发一次 2026-11 按月请求
  assert.deepEqual(monthCalls, ['2026-11'])

  // 重复请求已缓存的 2026-11 不再发网络请求
  const cached = await state.loadMonth('2026-11')
  assert.deepEqual(cached, ['2026-11-25', '2026-11-18', '2026-11-02'])
  assert.deepEqual(monthCalls, ['2026-11'])

  // 手输核验未加载的历史月 2026-09-15：按月拉取后命中 available
  const hit = await state.ensureDateAvailable('2026-09-15')
  assert.deepEqual(hit, { status: 'available', date: '2026-09-15' })
  assert.deepEqual(monthCalls, ['2026-11', '2026-09'])

  // 手输核验 2026-09-20（缺采日）：零二次请求直接返回 missing 并给出最近一期 2026-09-15（距 5 天 < 距 28 日 8 天）
  const miss = await state.ensureDateAvailable('2026-09-20')
  assert.deepEqual(miss, { status: 'missing', date: '2026-09-20', nearestDate: '2026-09-15' })
  assert.deepEqual(monthCalls, ['2026-11', '2026-09'])

  // 从 2026-11-02 向前跨月探测：2026-09 已在内存，直接跳过缺采日到达 2026-09-28
  const prev = await state.resolveAdjacentDate('2026-11-02', 'prev')
  assert.equal(prev, '2026-09-28')

  // 手输核验空的 2026-10-15：拉取 2026-10 为空后返回 missing 并定位最近有值日 2026-09-28
  const missOct = await state.ensureDateAvailable('2026-10-15')
  assert.deepEqual(missOct, { status: 'missing', date: '2026-10-15', nearestDate: '2026-09-28' })
  assert.deepEqual(monthCalls, ['2026-11', '2026-09', '2026-10'])

  // 拉取历史月网络异常时返回 error，不误将未读月判为缺采
  handlers.getTrendPeriodsByMonth = async () => {
    throw new Error('network down')
  }
  const errRes = await state.ensureDateAvailable('2026-08-10')
  assert.equal(errRes.status, 'error')
  assert.equal(state.loadedMonths.value.has('2026-08'), false)
})

test('访问 404 缺采日期时设置 noReport 且不将该日期混入已发布日期列表', async (t) => {
  t.after(resetHandlers)
  handlers.getTrendReport = async () => {
    throw new ApiError('not found', 404)
  }
  handlers.getTrendPeriods = async () => ({
    periodType: 'DAILY',
    items: ['2026-11-27', '2026-11-26'],
    nextBefore: null,
    earliestDate: '2026-11-18',
    latestDate: '2026-11-27',
  })

  const scope = effectScope()
  t.after(() => scope.stop())
  const state = scope.run(() =>
    useTrendEdition(
      computed(() => '2026-11-10'),
      computed(() => true),
      computed(() => false),
    ),
  )

  await flushMicrotasks()
  assert.equal(state.noReport.value, true)
  assert.equal(state.report.value, null)
  assert.equal(state.dates.value.includes('2026-11-10'), false)
})

/** 构造确定性虚拟时钟与定时器，严格控制 Date.now / setTimeout / clearTimeout，禁止依赖墙钟。 */
function installVirtualClock(t, initialNow = 1_764_000_000_000) {
  let now = initialNow
  let nextId = 1
  const timers = new Map()
  t.mock.method(Date, 'now', () => now)
  t.mock.method(globalThis, 'setTimeout', (fn, delay = 0) => {
    const id = nextId
    nextId += 1
    timers.set(id, { fn, runAt: now + Math.max(0, Number(delay) || 0) })
    return id
  })
  t.mock.method(globalThis, 'clearTimeout', (id) => {
    timers.delete(id)
  })
  return {
    advance(ms) {
      now += ms
      const due = [...timers.entries()]
        .filter(([, entry]) => entry.runAt <= now)
        .sort((a, b) => a[1].runAt - b[1].runAt || a[0] - b[0])
      for (const [id, entry] of due) {
        if (!timers.has(id)) continue
        timers.delete(id)
        entry.fn()
      }
    },
    pendingCount() {
      return timers.size
    },
  }
}

function makeReport(periodKey) {
  return {
    reportId: `r-${periodKey}`,
    periodType: 'DAILY',
    periodKey,
    capturedAt: `${periodKey}T00:00:00Z`,
    publishedAt: `${periodKey}T00:00:00Z`,
    sourceUrl: 'https://github.com/trending?since=daily',
    insightComplete: true,
    items: [],
    presenceSummary: null,
  }
}

function makeWindowStats(anchorDate) {
  return {
    periodType: 'DAILY',
    anchorDate,
    windowStart: anchorDate,
    windowEnd: anchorDate,
    windowDays: 7,
    coveredDays: 7,
    coveredDates: [anchorDate],
    missingDates: [],
    sampleStatus: 'SUFFICIENT',
    anchorSummary: {
      totalItems: 10,
      classifiedItems: 10,
      unclassifiedItems: 0,
      docListItems: 0,
      missingInsightItems: 0,
    },
    windowSummary: {
      uniqueRepoCount: 20,
      totalAppearances: 30,
      classifiedRepoCount: 20,
      unclassifiedRepoCount: 0,
      docListRepoCount: 0,
      missingInsightRepoCount: 0,
      starsKnownRepoCount: 20,
      staleClassifiedRepoCount: 0,
      oldestStaleAnalyzedAt: null,
      unverifiedIdentityCount: 0,
      radar3ReadyCount: 10,
    },
    categories: [],
    recurringRepos: [],
  }
}

function makeBriefing(anchorDate, status = 'READY') {
  return {
    status,
    anchorDate,
    windowStart: anchorDate,
    windowEnd: anchorDate,
    coveredDays: 7,
    sampleStatus: 'SUFFICIENT',
    currentCoveredDays: 7,
    radar3ReadyCount: 10,
    eligible: true,
    ineligibleReason: null,
    stale: false,
    generatedAt: status === 'READY' ? `${anchorDate}T01:00:00Z` : null,
    model: status === 'READY' ? 'deepseek-chat' : null,
    ruleVersion: status === 'READY' ? 'briefing-1' : null,
    headline: status === 'READY' ? `${anchorDate} 简报` : null,
    overview: status === 'READY' ? `${anchorDate} 概述` : null,
    themes: [],
    watchouts: [],
  }
}

test('report、windowStats 与 windowBriefing 复用有界内存缓存，遵守分级 TTL 与 16 条 LRU 淘汰', async (t) => {
  await t.test('来回切换已读日期零重复请求，且 ABSENT 60 秒与正文 5 分钟 TTL 边界精确生效', async (st) => {
    st.after(resetHandlers)
    const clock = installVirtualClock(st)
    const reportCalls = []
    const windowCalls = []
    const briefingCalls = []
    const briefingStatuses = new Map([
      ['2026-11-25', 'READY'],
      ['2026-11-24', 'ABSENT'],
    ])

    handlers.getTrendReport = async (day) => {
      const key = day ?? '2026-11-25'
      reportCalls.push(key)
      return makeReport(key)
    }
    handlers.getTrendWindow = async (day) => {
      windowCalls.push(day)
      return makeWindowStats(day)
    }
    handlers.getTrendBriefing = async (day) => {
      briefingCalls.push(day)
      return makeBriefing(day, briefingStatuses.get(day) ?? 'ABSENT')
    }

    const scope = effectScope()
    st.after(() => scope.stop())
    const edition = ref('2026-11-25')
    const inDirectory = ref(false)
    const windowVisible = ref(true)
    const state = scope.run(() =>
      useTrendEdition(
        computed(() => edition.value),
        computed(() => inDirectory.value),
        computed(() => windowVisible.value),
      ),
    )

    // 首次加载 2026-11-25（零防抖立即发起）
    await flushMicrotasks()
    assert.deepEqual(reportCalls, ['2026-11-25'])
    assert.deepEqual(windowCalls, ['2026-11-25'])
    assert.deepEqual(briefingCalls, ['2026-11-25'])
    assert.equal(state.windowBriefing.value?.headline, '2026-11-25 简报')

    // 切到 2026-11-24（未缓存，防抖 150ms 后加载，其简报为 ABSENT）
    edition.value = '2026-11-24'
    await flushMicrotasks()
    clock.advance(150)
    await flushMicrotasks()
    assert.deepEqual(reportCalls, ['2026-11-25', '2026-11-24'])
    assert.deepEqual(windowCalls, ['2026-11-25', '2026-11-24'])
    assert.deepEqual(briefingCalls, ['2026-11-25', '2026-11-24'])
    assert.equal(state.windowBriefing.value, null)

    // 59_999ms 边界内来回切 25 → 24 → 25：三块缓存全命中，零新增网络请求、零防抖延迟
    clock.advance(59_999)
    edition.value = '2026-11-25'
    await flushMicrotasks()
    assert.equal(state.report.value?.periodKey, '2026-11-25')
    assert.equal(state.windowStats.value?.anchorDate, '2026-11-25')
    assert.equal(state.windowBriefing.value?.headline, '2026-11-25 简报')

    edition.value = '2026-11-24'
    await flushMicrotasks()
    assert.equal(state.report.value?.periodKey, '2026-11-24')
    assert.equal(state.windowStats.value?.anchorDate, '2026-11-24')
    assert.equal(state.windowBriefing.value, null)
    assert.deepEqual(reportCalls, ['2026-11-25', '2026-11-24'])
    assert.deepEqual(windowCalls, ['2026-11-25', '2026-11-24'])
    assert.deepEqual(briefingCalls, ['2026-11-25', '2026-11-24'])

    // 再前进 1ms（满 60_000ms）：11-24 的 ABSENT 简报过期重拉并拿到新生成 READY，但日报与 7 日统计仍命中缓存
    briefingStatuses.set('2026-11-24', 'READY')
    clock.advance(1)
    edition.value = '2026-11-25'
    await flushMicrotasks()
    edition.value = '2026-11-24'
    await flushMicrotasks()
    assert.deepEqual(reportCalls, ['2026-11-25', '2026-11-24'])
    assert.deepEqual(windowCalls, ['2026-11-25', '2026-11-24'])
    assert.deepEqual(briefingCalls, ['2026-11-25', '2026-11-24', '2026-11-24'])
    assert.equal(state.windowBriefing.value?.headline, '2026-11-24 简报')

    // 前进到 300_000ms（满 5 分钟）：11-25 日报、7 日统计与 READY 简报全部到期重新拉取
    clock.advance(240_000)
    edition.value = '2026-11-25'
    await flushMicrotasks()
    clock.advance(150)
    await flushMicrotasks()
    assert.deepEqual(reportCalls, ['2026-11-25', '2026-11-24', '2026-11-25'])
    assert.deepEqual(windowCalls, ['2026-11-25', '2026-11-24', '2026-11-25'])
    assert.deepEqual(briefingCalls, ['2026-11-25', '2026-11-24', '2026-11-24', '2026-11-25'])
  })

  await t.test('缓存达到 16 条上限时淘汰最久未读项，最近重读过的早期项保留命中', async (st) => {
    st.after(resetHandlers)
    const clock = installVirtualClock(st)
    const reportCalls = []
    handlers.getTrendReport = async (day) => {
      reportCalls.push(day)
      return makeReport(day)
    }

    const scope = effectScope()
    st.after(() => scope.stop())
    const edition = ref('2026-11-01')
    const state = scope.run(() =>
      useTrendEdition(
        computed(() => edition.value),
        computed(() => false),
        computed(() => false),
      ),
    )

    // 先加载 11-01 ~ 11-16 共 16 期填满缓存
    await flushMicrotasks()
    for (let day = 2; day <= 16; day += 1) {
      edition.value = `2026-11-${String(day).padStart(2, '0')}`
      await flushMicrotasks()
      clock.advance(150)
      await flushMicrotasks()
    }
    assert.equal(reportCalls.length, 16)

    // 回看 11-01 刷新其 LRU 顺位（0 请求），此时 11-02 成为最久未用项
    edition.value = '2026-11-01'
    await flushMicrotasks()
    assert.equal(reportCalls.length, 16)
    assert.equal(state.report.value?.periodKey, '2026-11-01')

    // 再加载第 17 期 11-17：应淘汰 11-02，保留 11-01
    edition.value = '2026-11-17'
    await flushMicrotasks()
    clock.advance(150)
    await flushMicrotasks()
    assert.equal(reportCalls.length, 17)

    edition.value = '2026-11-01'
    await flushMicrotasks()
    assert.equal(reportCalls.length, 17)

    edition.value = '2026-11-02'
    await flushMicrotasks()
    clock.advance(150)
    await flushMicrotasks()
    assert.equal(reportCalls.length, 18)
    assert.equal(reportCalls.at(-1), '2026-11-02')
  })
})

test('失败与限流绝不写入缓存，429 冷却不影响已缓存日期秒开，且手动重试绕过缓存', async (t) => {
  const failureCases = [
    {
      name: '404 缺采不写入缓存，后续重切或手动重试仍发请求',
      error: () => new ApiError('not found', 404),
      expectState: (state) => assert.equal(state.noReport.value, true),
    },
    {
      name: '500/网络异常不写入缓存，重试后可恢复加载',
      error: () => new Error('upstream down'),
      expectState: (state) => assert.match(state.reportError.value, /暂时无法读取日报/),
    },
  ]

  for (const item of failureCases) {
    await t.test(item.name, async (st) => {
      st.after(resetHandlers)
      const clock = installVirtualClock(st)
      let failOnce = true
      const reportCalls = []
      handlers.getTrendReport = async (day) => {
        reportCalls.push(day)
        if (day === '2026-11-24' && failOnce) {
          failOnce = false
          throw item.error()
        }
        return makeReport(day)
      }

      const scope = effectScope()
      st.after(() => scope.stop())
      const edition = ref('2026-11-25')
      const state = scope.run(() =>
        useTrendEdition(
          computed(() => edition.value),
          computed(() => false),
          computed(() => false),
        ),
      )

      await flushMicrotasks()
      edition.value = '2026-11-24'
      await flushMicrotasks()
      clock.advance(150)
      await flushMicrotasks()
      item.expectState(state)
      assert.deepEqual(reportCalls, ['2026-11-25', '2026-11-24'])

      // 手动重新读取应直接绕过缓存重拉并恢复成功
      await state.loadReport()
      assert.equal(state.noReport.value, false)
      assert.equal(state.reportError.value, '')
      assert.equal(state.report.value?.periodKey, '2026-11-24')
      assert.deepEqual(reportCalls, ['2026-11-25', '2026-11-24', '2026-11-24'])
    })
  }

  await t.test('429 冷却期内切回已缓存日期直接秒开，未缓存日期仍受冷却保护；简报失败不缓存', async (st) => {
    st.after(resetHandlers)
    const clock = installVirtualClock(st)
    const reportCalls = []
    const briefingCalls = []
    let briefingDown = true

    handlers.getTrendReport = async (day) => {
      reportCalls.push(day)
      if (day === '2026-11-24') throw new ApiError('too many requests', 429, undefined, 5)
      return makeReport(day)
    }
    handlers.getTrendWindow = async (day) => makeWindowStats(day)
    handlers.getTrendBriefing = async (day) => {
      briefingCalls.push(day)
      if (briefingDown) {
        briefingDown = false
        throw new Error('briefing timeout')
      }
      return makeBriefing(day, 'READY')
    }

    const scope = effectScope()
    st.after(() => scope.stop())
    const edition = ref('2026-11-25')
    const windowVisible = ref(true)
    const state = scope.run(() =>
      useTrendEdition(
        computed(() => edition.value),
        computed(() => false),
        computed(() => windowVisible.value),
      ),
    )

    // 首屏加载 11-25：日报与统计成功进缓存，简报异常降级为 null 且不入缓存
    await flushMicrotasks()
    assert.equal(state.report.value?.periodKey, '2026-11-25')
    assert.equal(state.windowStats.value?.anchorDate, '2026-11-25')
    assert.equal(state.windowBriefing.value, null)
    assert.deepEqual(briefingCalls, ['2026-11-25'])

    // 切到未缓存 11-24 触发 429，进入 5 秒冷却
    edition.value = '2026-11-24'
    await flushMicrotasks()
    clock.advance(150)
    await flushMicrotasks()
    assert.match(state.reportError.value, /过于频繁/)
    assert.deepEqual(reportCalls, ['2026-11-25', '2026-11-24'])

    // 冷却期内（1 秒后）切回已缓存 11-25：不受 429 冷却阻塞且 0 次日报请求；简报因上次失败未缓存会自动补拉成功
    clock.advance(1000)
    edition.value = '2026-11-25'
    await flushMicrotasks()
    assert.equal(state.reportError.value, '')
    assert.equal(state.report.value?.periodKey, '2026-11-25')
    assert.equal(state.windowBriefing.value?.headline, '2026-11-25 简报')
    assert.deepEqual(reportCalls, ['2026-11-25', '2026-11-24'])
    assert.deepEqual(briefingCalls, ['2026-11-25', '2026-11-25'])

    // 仍在冷却期内切到未缓存 11-23：按防抖触发后被冷却拦截，不发网络请求
    edition.value = '2026-11-23'
    await flushMicrotasks()
    clock.advance(150)
    await flushMicrotasks()
    assert.match(state.reportError.value, /过于频繁/)
    assert.deepEqual(reportCalls, ['2026-11-25', '2026-11-24'])

    // 冷却满 5 秒后显式重试 loadReport() 绕过缓存重新发起网络请求
    clock.advance(4000)
    await state.loadReport()
    assert.equal(state.report.value?.periodKey, '2026-11-23')
    assert.deepEqual(reportCalls, ['2026-11-25', '2026-11-24', '2026-11-23'])
  })
})

test('切日期轻量防抖合并快速连点、命中缓存零延迟，且卸载时彻底清理待发定时器', async (t) => {
  await t.test('连续快速切换未缓存日期只请求最后停住的一天；等待期切回缓存立即取消定时器', async (st) => {
    st.after(resetHandlers)
    const clock = installVirtualClock(st)
    const reportCalls = []
    handlers.getTrendReport = async (day) => {
      reportCalls.push(day)
      return makeReport(day)
    }

    const scope = effectScope()
    st.after(() => scope.stop())
    const edition = ref('2026-11-30')
    const state = scope.run(() =>
      useTrendEdition(
        computed(() => edition.value),
        computed(() => false),
        computed(() => false),
      ),
    )

    // 首次进页零防抖
    await flushMicrotasks()
    assert.deepEqual(reportCalls, ['2026-11-30'])
    assert.equal(clock.pendingCount(), 0)

    // 150ms 内连切 29 → 28 → 27，前两天绝不发请求
    edition.value = '2026-11-29'
    await flushMicrotasks()
    clock.advance(50)
    edition.value = '2026-11-28'
    await flushMicrotasks()
    clock.advance(50)
    edition.value = '2026-11-27'
    await flushMicrotasks()
    assert.equal(state.loadingReport.value, true)
    assert.deepEqual(reportCalls, ['2026-11-30'])

    clock.advance(149)
    await flushMicrotasks()
    assert.deepEqual(reportCalls, ['2026-11-30'])

    clock.advance(1)
    await flushMicrotasks()
    assert.deepEqual(reportCalls, ['2026-11-30', '2026-11-27'])
    assert.equal(state.report.value?.periodKey, '2026-11-27')

    // 切到未缓存 26，等待 80ms 内切回已缓存 30：立即取消定时器并秒切 30，26 从未发起请求
    edition.value = '2026-11-26'
    await flushMicrotasks()
    assert.equal(clock.pendingCount(), 1)
    clock.advance(80)
    edition.value = '2026-11-30'
    await flushMicrotasks()
    assert.equal(clock.pendingCount(), 0)
    assert.equal(state.report.value?.periodKey, '2026-11-30')
    clock.advance(200)
    await flushMicrotasks()
    assert.deepEqual(reportCalls, ['2026-11-30', '2026-11-27'])
  })

  await t.test('风向视图快翻「日报已缓存、窗口未缓存」日期时窗口请求同样防抖合并，卸载无残余请求', async (st) => {
    st.after(resetHandlers)
    const clock = installVirtualClock(st)
    const reportCalls = []
    const windowCalls = []
    const briefingCalls = []
    handlers.getTrendReport = async (day) => {
      reportCalls.push(day)
      return makeReport(day)
    }
    handlers.getTrendWindow = async (day) => {
      windowCalls.push(day)
      return makeWindowStats(day)
    }
    handlers.getTrendBriefing = async (day) => {
      briefingCalls.push(day)
      return makeBriefing(day, 'READY')
    }

    const scope = effectScope()
    const edition = ref('2026-11-30')
    const windowVisible = ref(false)
    const state = scope.run(() =>
      useTrendEdition(
        computed(() => edition.value),
        computed(() => false),
        computed(() => windowVisible.value),
      ),
    )

    // 先在日报视图缓存 30、29、28 三天日报（此时未打开风向视图，windowStatsCache 全空）
    await flushMicrotasks()
    for (const day of ['2026-11-29', '2026-11-28']) {
      edition.value = day
      await flushMicrotasks()
      clock.advance(150)
      await flushMicrotasks()
    }
    assert.deepEqual(reportCalls, ['2026-11-30', '2026-11-29', '2026-11-28'])
    assert.deepEqual(windowCalls, [])

    // 首次切入风向视图：零防抖立即加载当前期 28
    windowVisible.value = true
    await flushMicrotasks()
    assert.deepEqual(windowCalls, ['2026-11-28'])
    assert.deepEqual(briefingCalls, ['2026-11-28'])

    // 在风向视图下连续快切 29 → 30（日报命中缓存秒切，窗口未缓存）：只对最终停住的 30 发 1 次窗口与简报请求
    edition.value = '2026-11-29'
    await flushMicrotasks()
    clock.advance(60)
    edition.value = '2026-11-30'
    await flushMicrotasks()
    assert.deepEqual(windowCalls, ['2026-11-28'])

    clock.advance(150)
    await flushMicrotasks()
    assert.deepEqual(windowCalls, ['2026-11-28', '2026-11-30'])
    assert.deepEqual(briefingCalls, ['2026-11-28', '2026-11-30'])
    assert.equal(state.windowStats.value?.anchorDate, '2026-11-30')

    // 切到未缓存日期触发防抖后立刻离开页面卸载：定时器被彻底清理，推进时间后零残余请求
    edition.value = '2026-11-25'
    await flushMicrotasks()
    assert.equal(clock.pendingCount(), 1)
    scope.stop()
    assert.equal(clock.pendingCount(), 0)
    clock.advance(500)
    await flushMicrotasks()
    assert.deepEqual(reportCalls, ['2026-11-30', '2026-11-29', '2026-11-28'])
    assert.deepEqual(windowCalls, ['2026-11-28', '2026-11-30'])
  })
})

test('同标签页离开星潮再返回共享 5 分钟有界只读缓存，仅中止在途请求，主动清理后立即重拉', async (t) => {
  t.after(resetHandlers)
  const clock = installVirtualClock(t)
  const reportCalls = []
  const periodsCalls = []
  const windowCalls = []
  const briefingCalls = []
  let abortedSignals = 0

  handlers.getTrendReport = async (day, signal) => {
    const key = day ?? '2026-12-04'
    reportCalls.push(key)
    if (day === '2026-12-01') {
      return new Promise((_resolve, reject) => {
        signal?.addEventListener('abort', () => {
          abortedSignals += 1
          reject(new Error('aborted'))
        })
      })
    }
    return makeReport(key)
  }
  handlers.getTrendPeriods = async () => {
    periodsCalls.push('periods')
    return {
      periodType: 'DAILY',
      items: ['2026-12-04', '2026-12-03'],
      nextBefore: null,
      earliestDate: '2026-12-03',
      latestDate: '2026-12-04',
    }
  }
  handlers.getTrendWindow = async (day) => {
    windowCalls.push(day)
    return makeWindowStats(day)
  }
  handlers.getTrendBriefing = async (day) => {
    briefingCalls.push(day)
    return makeBriefing(day, 'READY')
  }

  // 1. 首次进入星潮（默认最新一期 + 7 日风向）：加载并写入模块级共享缓存
  const firstScope = effectScope()
  const firstEdition = ref(undefined)
  const firstState = firstScope.run(() =>
    useTrendEdition(
      computed(() => firstEdition.value),
      computed(() => true),
      computed(() => true),
    ),
  )
  await flushMicrotasks()
  assert.equal(firstState.report.value?.periodKey, '2026-12-04')
  assert.deepEqual(firstState.dates.value, ['2026-12-04', '2026-12-03'])
  assert.equal(firstState.windowStats.value?.anchorDate, '2026-12-04')
  assert.equal(firstState.windowBriefing.value?.headline, '2026-12-04 简报')
  assert.deepEqual(reportCalls, ['2026-12-04'])
  assert.equal(periodsCalls.length, 1)

  // 触发一个尚未返回的在途请求后立即离开星潮：在途请求被 abort，已写入的共享缓存完好保留
  firstEdition.value = '2026-12-01'
  await flushMicrotasks()
  clock.advance(150)
  await flushMicrotasks()
  firstScope.stop()
  assert.equal(abortedSignals, 1, '离开星潮时必须中止尚未返回的在途请求')

  // 2. 60 秒后再次进入星潮（新组件实例）：最新日报、期次目录、7 日统计与简报全部命中模块级缓存，0 网络请求
  clock.advance(60_000)
  const secondScope = effectScope()
  t.after(() => secondScope.stop())
  const secondState = secondScope.run(() =>
    useTrendEdition(
      computed(() => undefined),
      computed(() => true),
      computed(() => true),
    ),
  )
  await flushMicrotasks()
  assert.equal(secondState.report.value?.periodKey, '2026-12-04')
  assert.deepEqual(secondState.dates.value, ['2026-12-04', '2026-12-03'])
  assert.equal(secondState.windowStats.value?.anchorDate, '2026-12-04')
  assert.equal(secondState.windowBriefing.value?.headline, '2026-12-04 简报')
  assert.deepEqual(reportCalls, ['2026-12-04', '2026-12-01'])
  assert.equal(periodsCalls.length, 1)
  assert.deepEqual(windowCalls, ['2026-12-04'])
  assert.deepEqual(briefingCalls, ['2026-12-04'])
  secondScope.stop()

  // 3. 屋主发布新日报主动调用 clearTrendEditionCache() 后再进星潮：所有模块级缓存失效并立即重拉
  clearTrendEditionCache()
  const thirdScope = effectScope()
  t.after(() => thirdScope.stop())
  thirdScope.run(() =>
    useTrendEdition(
      computed(() => undefined),
      computed(() => true),
      computed(() => true),
    ),
  )
  await flushMicrotasks()
  assert.deepEqual(reportCalls, ['2026-12-04', '2026-12-01', '2026-12-04'])
  assert.equal(periodsCalls.length, 2)
  assert.deepEqual(windowCalls, ['2026-12-04', '2026-12-04'])
  assert.deepEqual(briefingCalls, ['2026-12-04', '2026-12-04'])
})

test('首屏目录失败后先按月加载历史月，再重试首页目录时不擦除已加载的历史月日期', async (t) => {
  t.after(resetHandlers)
  let periodsCalls = 0
  handlers.getTrendPeriods = async () => {
    periodsCalls += 1
    if (periodsCalls === 1) throw new Error('initial periods failed')
    return {
      periodType: 'DAILY',
      items: ['2026-11-25', '2026-11-24'],
      nextBefore: '2026-11-24',
      earliestDate: '2026-08-01',
      latestDate: '2026-11-25',
    }
  }
  handlers.getTrendPeriodsByMonth = async (month) => {
    assert.equal(month, '2026-08')
    return {
      periodType: 'DAILY',
      items: ['2026-08-18', '2026-08-05'],
      nextBefore: null,
      earliestDate: '2026-08-01',
      latestDate: '2026-11-25',
    }
  }

  const scope = effectScope()
  t.after(() => scope.stop())
  const state = scope.run(() =>
    useTrendEdition(
      computed(() => undefined),
      computed(() => true),
      computed(() => false),
    ),
  )

  await flushMicrotasks()
  assert.equal(state.dateError.value, true)

  // 期间用户切到 2026-08 并加载成功（默认首屏 report 已合并 2026-11-25）
  await state.loadMonth('2026-08')
  assert.equal(state.loadedMonths.value.has('2026-08'), true)
  assert.deepEqual(state.dates.value, ['2026-11-25', '2026-08-18', '2026-08-05'])

  // 重试首屏目录成功后，应合并降序保留已缓存的历史月日期
  await state.retryDates()
  assert.equal(state.dateError.value, false)
  assert.equal(state.loadedMonths.value.has('2026-08'), true)
  assert.deepEqual(state.dates.value, ['2026-11-25', '2026-11-24', '2026-08-18', '2026-08-05'])
})

test('useTrendEdition 合并首屏、按月与单日日报中的逐期变动状态 periodStatuses', async (t) => {
  t.after(resetHandlers)
  handlers.getTrendReport = async (day) => ({
    reportId: '11111111-1111-1111-1111-111111111111',
    periodType: 'DAILY',
    periodKey: day ?? '2026-12-06',
    capturedAt: '2026-12-06T00:05:00Z',
    publishedAt: '2026-12-06T00:06:00Z',
    sourceUrl: 'https://github.com/trending?since=daily',
    insightComplete: true,
    items: [],
    presenceSummary: null,
    boardStatus: 'UNCHANGED',
    duplicateOfDate: '2026-12-05',
  })
  handlers.getTrendPeriods = async () => ({
    periodType: 'DAILY',
    items: ['2026-12-06', '2026-12-05'],
    nextBefore: null,
    earliestDate: '2026-11-29',
    latestDate: '2026-12-06',
    periodStatuses: [
      { date: '2026-12-06', status: 'UNCHANGED', duplicateOfDate: '2026-12-05' },
      { date: '2026-12-05', status: 'UPDATED', duplicateOfDate: null },
    ],
  })
  handlers.getTrendPeriodsByMonth = async (month) => {
    assert.equal(month, '2026-11')
    return {
      periodType: 'DAILY',
      items: ['2026-11-30', '2026-11-29'],
      nextBefore: null,
      earliestDate: '2026-11-29',
      latestDate: '2026-12-06',
      periodStatuses: [
        { date: '2026-11-30', status: 'UNCHANGED', duplicateOfDate: '2026-11-29' },
        { date: '2026-11-29', status: 'UPDATED', duplicateOfDate: null },
      ],
    }
  }

  const scope = effectScope()
  t.after(() => scope.stop())
  const state = scope.run(() =>
    useTrendEdition(
      computed(() => undefined),
      computed(() => true),
      computed(() => false),
    ),
  )

  await flushMicrotasks()
  assert.deepEqual(state.periodStatuses.value.get('2026-12-06'), {
    date: '2026-12-06',
    status: 'UNCHANGED',
    duplicateOfDate: '2026-12-05',
  })
  assert.deepEqual(state.periodStatuses.value.get('2026-12-05'), {
    date: '2026-12-05',
    status: 'UPDATED',
    duplicateOfDate: null,
  })

  await state.loadMonth('2026-11')
  assert.deepEqual(state.periodStatuses.value.get('2026-11-30'), {
    date: '2026-11-30',
    status: 'UNCHANGED',
    duplicateOfDate: '2026-11-29',
  })
})

test('多周期风向在 7 日与 30 日间独立缓存，且 30 日模式绝不触发 AI 简报请求', async (t) => {
  t.after(resetHandlers)
  const windowRequests = []
  const briefingRequests = []
  handlers.getTrendReport = async (day) => makeReport(day ?? '2026-12-08')
  handlers.getTrendPeriods = async () => ({
    periodType: 'DAILY',
    items: ['2026-12-08'],
    nextBefore: null,
    earliestDate: '2026-12-08',
    latestDate: '2026-12-08',
  })
  handlers.getTrendWindow = async (day, _signal, days = 7) => {
    windowRequests.push({ day, days })
    return { ...makeWindowStats(day), windowDays: days }
  }
  handlers.getTrendBriefing = async (day) => {
    briefingRequests.push(day)
    return makeBriefing(day, 'READY')
  }

  const scope = effectScope()
  t.after(() => scope.stop())
  const daysRef = ref(7)
  const state = scope.run(() =>
    useTrendEdition(
      computed(() => '2026-12-08'),
      computed(() => true),
      computed(() => true),
      computed(() => daysRef.value),
    ),
  )

  await flushMicrotasks()
  assert.equal(state.windowStats.value?.windowDays, 7)
  assert.equal(state.windowBriefing.value?.headline, '2026-12-08 简报')
  assert.deepEqual(windowRequests, [{ day: '2026-12-08', days: 7 }])
  assert.deepEqual(briefingRequests, ['2026-12-08'])

  // 切至 30 日：发起 days=30 请求，清空简报且不额外请求 /api/trend/briefing
  daysRef.value = 30
  await flushMicrotasks()
  assert.equal(state.windowStats.value?.windowDays, 30)
  assert.equal(state.windowBriefing.value, null)
  assert.deepEqual(windowRequests, [
    { day: '2026-12-08', days: 7 },
    { day: '2026-12-08', days: 30 },
  ])
  assert.deepEqual(briefingRequests, ['2026-12-08'])

  // 切回 7 日：直接命中独立缓存，不再重发窗口请求，且恢复 7 日简报
  daysRef.value = 7
  await flushMicrotasks()
  assert.equal(state.windowStats.value?.windowDays, 7)
  assert.equal(state.windowBriefing.value?.headline, '2026-12-08 简报')
  assert.equal(windowRequests.length, 2)
  assert.equal(briefingRequests.length, 1)
})
