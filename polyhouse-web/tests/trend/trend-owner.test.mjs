import assert from 'node:assert/strict'
import test from 'node:test'
import { effectScope, nextTick, reactive } from 'vue'
import {
  collectText,
  compileSfcComponent,
  dataUrl,
  findAll,
  mountHeadless,
  patchGlobal,
  typeScriptModuleUrl,
} from '../helpers/test-runtime.mjs'

function deferred() {
  let resolve
  let reject
  const promise = new Promise((res, rej) => {
    resolve = res
    reject = rej
  })
  return { promise, resolve, reject }
}

function flushMicrotasks(rounds = 4) {
  let chain = Promise.resolve()
  for (let i = 0; i < rounds; i += 1) {
    chain = chain.then(() => new Promise((resolve) => queueMicrotask(resolve)))
  }
  return chain
}

function makeJob(patch = {}) {
  return {
    jobId: '11111111-2222-4333-8444-555555555555',
    state: 'SUCCEEDED',
    phase: 'DONE',
    aiRequested: true,
    createdAt: '2026-11-26T00:00:00Z',
    startedAt: '2026-11-26T00:00:02Z',
    completedAt: '2026-11-26T00:01:00Z',
    deadline: '2026-11-26T00:30:00Z',
    reportId: 'aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee',
    reason: null,
    trigger: 'MANUAL',
    summary: null,
    ...patch,
  }
}

function makeSchedule(patch = {}) {
  return {
    moduleEnabled: true,
    jobsEnabled: true,
    scheduleEnabled: true,
    schedulePaused: false,
    catchUpToday: false,
    briefingAutoEnabled: true,
    aiReady: true,
    dailyTime: '06:30',
    retryDelayMinutes: 45,
    todayDate: '2026-11-26',
    todayStatus: 'PUBLISHED_MANUAL',
    todayPublished: true,
    recentJobs: [],
    ...patch,
  }
}

function makeBriefing(patch = {}) {
  return {
    status: 'READY',
    anchorDate: '2026-11-26',
    windowStart: '2026-11-20',
    windowEnd: '2026-11-26',
    coveredDays: 5,
    sampleStatus: 'SUFFICIENT',
    currentCoveredDays: 5,
    radar3ReadyCount: 8,
    eligible: true,
    ineligibleReason: null,
    stale: false,
    generatedAt: '2026-11-26T01:00:00Z',
    model: 'deepseek-flash',
    ruleVersion: 'briefing-1',
    headline: '示例简报',
    overview: '示例概述',
    themes: [],
    watchouts: [],
    ...patch,
  }
}

function createMemoryStorage() {
  const data = new Map()
  return {
    getItem(key) {
      return data.has(key) ? data.get(key) : null
    },
    setItem(key, value) {
      data.set(key, String(value))
    },
    removeItem(key) {
      data.delete(key)
    },
    clear() {
      data.clear()
    },
  }
}

async function setupOwnerHarness(t, initialUser) {
  const store = reactive(
    initialUser ?? {
      isLoggedIn: true,
      token: 'owner-token',
      requiresPasswordChange: false,
      user: { id: 42, role: 'OWNER' },
    },
  )
  const storage = createMemoryStorage()
  patchGlobal(t, 'sessionStorage', storage)

  const state = {
    inFlightManaged: 0,
    maxManaged: 0,
    calls: [],
    handlers: {
      getTrendJob: async () => makeJob(),
      submitTrendJob: async () => ({ accepted: true, replayed: false, job: makeJob() }),
      getTrendScheduleStatus: async () => makeSchedule(),
      setTrendSchedulePaused: async (_t, paused) =>
        makeSchedule({ schedulePaused: paused, todayStatus: paused ? 'PAUSED' : 'WAITING_WINDOW' }),
      getTrendBriefing: async () => makeBriefing(),
      generateTrendBriefing: async () => ({
        outcome: 'REUSED',
        charged: false,
        briefing: makeBriefing(),
      }),
      getTrendPeriodBoardStatus: async () => ({
        tableAvailable: true,
        moduleEnabled: true,
        autoEnabled: true,
        autoConfigured: true,
        schedulePaused: false,
        maxNewInsightsPerRun: 5,
        currentWeeklyPeriod: '2026-W51',
        currentMonthlyPeriod: '2026-12',
        latestWeekly: null,
        latestMonthly: null,
      }),
      syncTrendPeriodBoard: async (_t, boardType) => ({
        outcome: 'PUBLISHED',
        message: '已发布',
        summary: {
          boardType,
          periodKey: boardType === 'WEEKLY' ? '2026-W51' : '2026-12',
          capturedAt: '2026-12-14T00:00:00Z',
          publishedAt: '2026-12-14T00:01:00Z',
          itemCount: 10,
          reusedInsightCount: 6,
          freshInsightCount: 4,
          newFaceCount: 4,
        },
      }),
      getTrendModerationList: async () => ({
        tableAvailable: true,
        pendingCount: 0,
        blockedCount: 0,
        approvedCount: 0,
        status: 'PENDING_REVIEW',
        page: 1,
        size: 20,
        total: 0,
        hasMore: false,
        items: [],
      }),
      submitTrendModerationDecision: async (_t, payload) => ({
        tableAvailable: true,
        status: payload.action === 'BLOCK' ? 'BLOCKED' : 'APPROVED',
        repoKey: payload.repoKey ?? 'name:demo/repo',
        fullName: payload.fullName ?? 'demo/repo',
        pendingCount: 0,
        blockedCount: payload.action === 'BLOCK' ? 1 : 0,
        approvedCount: payload.action === 'BLOCK' ? 0 : 1,
        message: '已更新',
      }),
      scanTrendExistingRepos: async () => ({
        tableAvailable: true,
        catalogAvailable: true,
        scannedCount: 0,
        newlyFlaggedCount: 0,
        alreadyTrackedCount: 0,
        pendingCount: 0,
        message: '扫描完成',
      }),
    },
  }
  patchGlobal(t, '__ownerHarness', state)
  patchGlobal(t, '__ownerUserStore', store)

  const fakeApiIndexUrl = dataUrl(`
    export class ApiError extends Error {
      constructor(message, status = 0, retryAfterSeconds = undefined) {
        super(message)
        this.status = status
        this.retryAfterSeconds = retryAfterSeconds
      }
    }
  `)
  const fakeTrendApiUrl = dataUrl(`
    const h = () => globalThis.__ownerHarness
    async function managed(name, fn) {
      h().calls.push(name)
      h().inFlightManaged += 1
      if (h().inFlightManaged > h().maxManaged) h().maxManaged = h().inFlightManaged
      try {
        return await fn()
      } finally {
        h().inFlightManaged -= 1
      }
    }
    export function isTrendId(v) {
      return typeof v === 'string' && /^[0-9a-f-]{36}$/.test(v)
    }
    export function getTrendJob(token, jobId, signal) {
      return managed('getTrendJob', () => h().handlers.getTrendJob(token, jobId, signal))
    }
    export function submitTrendJob(token, requestId, signal) {
      return managed('submitTrendJob', () => h().handlers.submitTrendJob(token, requestId, signal))
    }
    export function getTrendScheduleStatus(token, signal) {
      return managed('getTrendScheduleStatus', () => h().handlers.getTrendScheduleStatus(token, signal))
    }
    export function setTrendSchedulePaused(token, paused, signal) {
      return managed('setTrendSchedulePaused', () =>
        h().handlers.setTrendSchedulePaused(token, paused, signal),
      )
    }
    export function getTrendBriefing(anchorDate, signal) {
      h().calls.push('getTrendBriefing')
      return h().handlers.getTrendBriefing(anchorDate, signal)
    }
    export function generateTrendBriefing(token, anchorDate, signal) {
      return managed('generateTrendBriefing', () =>
        h().handlers.generateTrendBriefing(token, anchorDate, signal),
      )
    }
    export function getTrendPeriodBoardStatus(token, signal) {
      return managed('getTrendPeriodBoardStatus', () =>
        h().handlers.getTrendPeriodBoardStatus(token, signal),
      )
    }
    export function syncTrendPeriodBoard(token, boardType, signal) {
      return managed('syncTrendPeriodBoard', () =>
        h().handlers.syncTrendPeriodBoard(token, boardType, signal),
      )
    }
    export function getTrendModerationList(token, options, signal) {
      return managed('getTrendModerationList', () =>
        h().handlers.getTrendModerationList(token, options, signal),
      )
    }
    export function submitTrendModerationDecision(token, payload, signal) {
      return managed('submitTrendModerationDecision', () =>
        h().handlers.submitTrendModerationDecision(token, payload, signal),
      )
    }
    export function scanTrendExistingRepos(token, signal) {
      return managed('scanTrendExistingRepos', () =>
        h().handlers.scanTrendExistingRepos(token, signal),
      )
    }
  `)
  const fakeUserStoreUrl = dataUrl(`
    export function useUserStore() {
      return globalThis.__ownerUserStore
    }
  `)
  const fakeTrendEditionUrl = dataUrl(`
    export function clearTrendEditionCache() {
      globalThis.__ownerHarness.cacheClears += 1
    }
  `)
  state.cacheClears = 0

  const apiIndexMod = await import(fakeApiIndexUrl)
  const modUrl = await typeScriptModuleUrl(
    new URL('../../src/features/trend/useTrendOwner.ts', import.meta.url),
    {
      "'vue'": `'${import.meta.resolve('vue')}'`,
      "'../../api/index'": `'${fakeApiIndexUrl}'`,
      "'../../api/trend'": `'${fakeTrendApiUrl}'`,
      "'../../stores/useUserStore'": `'${fakeUserStoreUrl}'`,
      "'./useTrendEdition'": `'${fakeTrendEditionUrl}'`,
    },
  )
  const { useTrendOwner } = await import(modUrl)
  return { useTrendOwner, store, storage, state, ApiError: apiIndexMod.ApiError }
}

test('useTrendOwner 登录初始化严格串行拉取管理接口，零费用请求且避免并发撞穿限流', async (t) => {
  const { useTrendOwner, storage, state } = await setupOwnerHarness(t)
  const knownId = '11111111-2222-4333-8444-555555555555'
  storage.setItem('polyhouse:star-tide:42:job', knownId)

  const jobGate = deferred()
  const scheduleGate = deferred()
  const briefingGate = deferred()

  state.handlers.getTrendJob = () => jobGate.promise
  state.handlers.getTrendScheduleStatus = () => scheduleGate.promise
  state.handlers.getTrendBriefing = () => briefingGate.promise

  const scope = effectScope()
  t.after(() => scope.stop())
  const owner = scope.run(() => useTrendOwner())
  await flushMicrotasks()

  // 公开简报接口可并行，管理接口初始化阶段必须严格一次只发 1 个（先查已知任务）。
  assert.equal(state.inFlightManaged, 1)
  assert.equal(state.maxManaged, 1)
  assert.deepEqual(state.calls, ['getTrendBriefing', 'getTrendJob'])

  jobGate.resolve(makeJob({ jobId: knownId }))
  await flushMicrotasks()
  assert.equal(state.inFlightManaged, 1)
  assert.equal(state.maxManaged, 1)
  assert.deepEqual(state.calls, ['getTrendBriefing', 'getTrendJob', 'getTrendScheduleStatus'])

  scheduleGate.resolve(makeSchedule())
  briefingGate.resolve(makeBriefing())
  await flushMicrotasks()
  assert.equal(state.inFlightManaged, 0)
  assert.equal(state.maxManaged, 1)
  assert.equal(owner.job.value?.jobId, knownId)
  assert.equal(owner.scheduleStatus.value?.todayStatus, 'PUBLISHED_MANUAL')
})

test('useTrendOwner 并发闸门保证同时点击多个管理动作时在途严格不超过 2', async (t) => {
  const { useTrendOwner, storage, state } = await setupOwnerHarness(t)
  const knownId = '11111111-2222-4333-8444-555555555555'
  storage.setItem('polyhouse:star-tide:42:job', knownId)

  const scope = effectScope()
  t.after(() => scope.stop())
  const owner = scope.run(() => useTrendOwner())
  await flushMicrotasks()

  state.calls.length = 0
  state.maxManaged = 0

  const g1 = deferred()
  const g2 = deferred()
  const g3 = deferred()
  const g4 = deferred()
  state.handlers.getTrendJob = () => g1.promise
  state.handlers.getTrendScheduleStatus = () => g2.promise
  state.handlers.generateTrendBriefing = () => g3.promise
  state.handlers.setTrendSchedulePaused = () => g4.promise

  const p1 = owner.refreshJob({ cascade: false })
  const p2 = owner.refreshScheduleStatus()
  const p3 = owner.generateBriefing()
  const p4 = owner.toggleSchedulePaused(true)
  await flushMicrotasks()

  assert.equal(state.inFlightManaged, 2)
  assert.equal(state.maxManaged, 2)
  assert.deepEqual(state.calls, ['getTrendJob', 'getTrendScheduleStatus'])

  g1.resolve(makeJob({ jobId: knownId }))
  await flushMicrotasks()
  assert.equal(state.inFlightManaged, 2)
  assert.equal(state.maxManaged, 2)
  assert.deepEqual(state.calls, ['getTrendJob', 'getTrendScheduleStatus', 'generateTrendBriefing'])

  g2.resolve(makeSchedule())
  await flushMicrotasks()
  assert.equal(state.inFlightManaged, 2)
  assert.equal(state.maxManaged, 2)
  assert.deepEqual(state.calls, [
    'getTrendJob',
    'getTrendScheduleStatus',
    'generateTrendBriefing',
    'setTrendSchedulePaused',
  ])

  g3.resolve({ outcome: 'REUSED', charged: false, briefing: makeBriefing() })
  g4.resolve(makeSchedule({ schedulePaused: true, todayStatus: 'PAUSED' }))
  await Promise.all([p1, p2, p3, p4])
  assert.equal(state.inFlightManaged, 0)
  assert.equal(state.maxManaged, 2)
})

test('useTrendOwner 提交遇明确拒绝清理新建 intent，遇未知错误与重放 429 保留原 intent', async (t) => {
  const cases = [
    {
      name: '新建提交遇 429 立即清除 intent，不再残留「本次更新待确认」',
      priorIntent: null,
      makeError: (ApiError) => new ApiError('too many requests', 429, 10),
      expectIntentCleared: true,
      expectWaiting: true,
      expectErrorPattern: /冷却|频繁/,
    },
    {
      name: '新建提交遇 403 立即清除 intent 并展示明确提示',
      priorIntent: null,
      makeError: (ApiError) => new ApiError('仅屋主可执行', 403),
      expectIntentCleared: true,
      expectWaiting: false,
      expectErrorPattern: /仅屋主可执行/,
    },
    {
      name: '新建提交遇网络异常保留 intent 以便原编号核对或重放',
      priorIntent: null,
      makeError: () => new Error('network lost'),
      expectIntentCleared: false,
      expectWaiting: false,
      expectErrorPattern: /未收到更新确认/,
    },
    {
      name: '已有旧 intent 重放遇 429 保留原 intent 不丢失幂等追踪号',
      priorIntent: '99999999-2222-4333-8444-555555555555',
      makeError: (ApiError) => new ApiError('rate limited', 429, 10),
      expectIntentCleared: false,
      expectWaiting: true,
      expectErrorPattern: /冷却|频繁/,
    },
  ]

  for (const item of cases) {
    await t.test(item.name, async (st) => {
      const { useTrendOwner, storage, state, ApiError } = await setupOwnerHarness(st)
      if (item.priorIntent) {
        storage.setItem('polyhouse:star-tide:42:intent', item.priorIntent)
        // 初始化查旧 intent 返回 404 时保留 intent，模拟响应丢失后准备重放。
        state.handlers.getTrendJob = async () => {
          throw new ApiError('not found', 404)
        }
      }
      const scope = effectScope()
      st.after(() => scope.stop())
      const owner = scope.run(() => useTrendOwner())
      await flushMicrotasks()

      state.handlers.submitTrendJob = async () => {
        throw item.makeError(ApiError)
      }
      await owner.submit()

      if (item.expectIntentCleared) {
        assert.equal(owner.intent.value, null)
        assert.equal(storage.getItem('polyhouse:star-tide:42:intent'), null)
      } else {
        assert.ok(owner.intent.value, '不确定或重放场景应保留 intent')
        if (item.priorIntent) assert.equal(owner.intent.value, item.priorIntent)
        assert.equal(storage.getItem('polyhouse:star-tide:42:intent'), owner.intent.value)
      }
      assert.equal(owner.waiting.value, item.expectWaiting)
      assert.match(owner.jobError.value, item.expectErrorPattern)
    })
  }
})

test('useTrendOwner 任务从运行中变为结束后自动联动刷新自动采集状态与简报', async (t) => {
  const { useTrendOwner, state } = await setupOwnerHarness(t)
  const scope = effectScope()
  t.after(() => scope.stop())
  const owner = scope.run(() => useTrendOwner())
  await flushMicrotasks()

  const runningJob = makeJob({
    state: 'RUNNING',
    phase: 'ANALYZING',
    completedAt: null,
    reportId: null,
  })
  state.handlers.submitTrendJob = async () => ({ accepted: true, replayed: false, job: runningJob })
  await owner.submit()
  assert.equal(owner.active.value, true)

  state.calls.length = 0
  state.maxManaged = 0
  state.handlers.getTrendJob = async () => makeJob({ state: 'SUCCEEDED', phase: 'DONE' })
  state.handlers.getTrendScheduleStatus = async () =>
    makeSchedule({ todayStatus: 'PUBLISHED_MANUAL', recentJobs: [makeJob()] })
  state.handlers.getTrendBriefing = async () => makeBriefing({ stale: true })

  await owner.refreshJob()
  await flushMicrotasks()
  await flushMicrotasks()

  assert.equal(owner.active.value, false)
  assert.equal(owner.scheduleStatus.value?.recentJobs.length, 1)
  assert.equal(owner.briefing.value?.stale, true)
  assert.ok(state.calls.includes('getTrendScheduleStatus'))
  assert.ok(state.calls.includes('getTrendBriefing'))
  assert.ok(state.maxManaged <= 2)
})

test('useTrendOwner 切换账号或退出登录时中止在途请求并释放排队队列', async (t) => {
  const { useTrendOwner, storage, store, state } = await setupOwnerHarness(t)
  const knownId = '11111111-2222-4333-8444-555555555555'
  storage.setItem('polyhouse:star-tide:42:job', knownId)

  const scope = effectScope()
  t.after(() => scope.stop())
  const owner = scope.run(() => useTrendOwner())
  await flushMicrotasks()

  let capturedSignal
  const slowJob = deferred()
  const slowSchedule = deferred()
  state.handlers.getTrendJob = (_t, _id, signal) => {
    capturedSignal = signal
    return slowJob.promise
  }
  state.handlers.getTrendScheduleStatus = () => slowSchedule.promise
  state.handlers.generateTrendBriefing = async () => {
    throw new Error('退出登录后排队任务绝不应继续发送')
  }

  const p1 = owner.refreshJob({ cascade: false })
  const p2 = owner.refreshScheduleStatus()
  const p3 = owner.generateBriefing()
  await flushMicrotasks()

  store.isLoggedIn = false
  store.token = ''
  await flushMicrotasks()

  assert.equal(capturedSignal?.aborted, true)
  slowJob.resolve(makeJob({ jobId: knownId }))
  slowSchedule.resolve(makeSchedule())
  await Promise.all([p1, p2, p3])
  assert.equal(owner.job.value, null)
  assert.equal(owner.scheduleStatus.value, null)
})

test('useTrendOwner 初始化自动同步最新/进行中任务并严守串行与 intent 保护', async (t) => {
  const autoJobId = '44444444-2222-4333-8444-555555555555'
  const oldManualId = '55555555-2222-4333-8444-555555555555'
  const runningAutoId = '66666666-2222-4333-8444-555555555555'
  const pendingIntentId = '77777777-2222-4333-8444-555555555555'
  const summarySample = {
    total: 16,
    generated: 10,
    reused: 4,
    stale: 2,
    skipped: 0,
    missing: 0,
    rejected: 0,
    pending: 0,
    readmeAvailable: 15,
    eligible: 16,
    currentEligible: 14,
    missingDescription: 0,
  }

  const cases = [
    {
      name: '空 sessionStorage 时自动接管后端最新定时任务并拉取完整摘要',
      storedJob: null,
      storedIntent: null,
      recentJobs: [
        makeJob({
          jobId: autoJobId,
          trigger: 'SCHEDULED',
          createdAt: '2026-11-30T06:30:00Z',
          completedAt: '2026-11-30T06:30:35Z',
          summary: null,
        }),
      ],
      jobById: {
        [autoJobId]: makeJob({
          jobId: autoJobId,
          trigger: 'SCHEDULED',
          createdAt: '2026-11-30T06:30:00Z',
          completedAt: '2026-11-30T06:30:35Z',
          summary: summarySample,
        }),
      },
      expectJobId: autoJobId,
      expectSummaryTotal: 16,
      expectActive: false,
      expectIntent: null,
    },
    {
      name: '本地存有旧手动任务但后端出现更新的定时任务时自动切到最新定时任务',
      storedJob: oldManualId,
      storedIntent: null,
      recentJobs: [
        makeJob({
          jobId: autoJobId,
          trigger: 'SCHEDULED',
          createdAt: '2026-11-30T06:30:00Z',
          summary: null,
        }),
        makeJob({
          jobId: oldManualId,
          trigger: 'MANUAL',
          createdAt: '2026-11-29T14:05:00Z',
          summary: null,
        }),
      ],
      jobById: {
        [oldManualId]: makeJob({
          jobId: oldManualId,
          trigger: 'MANUAL',
          createdAt: '2026-11-29T14:05:00Z',
          summary: summarySample,
        }),
        [autoJobId]: makeJob({
          jobId: autoJobId,
          trigger: 'SCHEDULED',
          createdAt: '2026-11-30T06:30:00Z',
          summary: { ...summarySample, total: 18 },
        }),
      },
      expectJobId: autoJobId,
      expectSummaryTotal: 18,
      expectActive: false,
      expectIntent: null,
    },
    {
      name: '后端存在进行中的定时任务时优先接管并进入活跃态防误触',
      storedJob: oldManualId,
      storedIntent: null,
      recentJobs: [
        makeJob({
          jobId: runningAutoId,
          state: 'RUNNING',
          phase: 'ANALYZING',
          trigger: 'SCHEDULED',
          createdAt: '2026-11-30T06:30:00Z',
          completedAt: null,
          reportId: null,
          summary: null,
        }),
      ],
      jobById: {
        [oldManualId]: makeJob({ jobId: oldManualId, createdAt: '2026-11-29T14:05:00Z' }),
        [runningAutoId]: makeJob({
          jobId: runningAutoId,
          state: 'RUNNING',
          phase: 'ANALYZING',
          trigger: 'SCHEDULED',
          createdAt: '2026-11-30T06:30:00Z',
          completedAt: null,
          reportId: null,
          summary: null,
        }),
      },
      expectJobId: runningAutoId,
      expectSummaryTotal: null,
      expectActive: true,
      expectIntent: null,
    },
    {
      name: '本地存在未确认手动 intent 时绝不被后端定时任务覆盖',
      storedJob: null,
      storedIntent: pendingIntentId,
      recentJobs: [
        makeJob({
          jobId: autoJobId,
          trigger: 'SCHEDULED',
          createdAt: '2026-11-30T06:30:00Z',
        }),
      ],
      jobById: {},
      expectJobId: null,
      expectSummaryTotal: null,
      expectActive: false,
      expectIntent: pendingIntentId,
    },
  ]

  for (const item of cases) {
    await t.test(item.name, async (st) => {
      const { useTrendOwner, storage, state, ApiError } = await setupOwnerHarness(st)
      if (item.storedJob) storage.setItem('polyhouse:star-tide:42:job', item.storedJob)
      if (item.storedIntent) storage.setItem('polyhouse:star-tide:42:intent', item.storedIntent)

      state.handlers.getTrendScheduleStatus = async () =>
        makeSchedule({ todayStatus: 'PUBLISHED_AUTO', recentJobs: item.recentJobs })
      state.handlers.getTrendJob = async (_t, id) => {
        if (id in item.jobById) return item.jobById[id]
        throw new ApiError('not found', 404)
      }

      const scope = effectScope()
      st.after(() => scope.stop())
      const owner = scope.run(() => useTrendOwner())
      await flushMicrotasks(8)

      assert.equal(owner.job.value?.jobId ?? null, item.expectJobId)
      assert.equal(owner.job.value?.summary?.total ?? null, item.expectSummaryTotal)
      assert.equal(owner.active.value, item.expectActive)
      assert.equal(owner.intent.value, item.expectIntent)
      assert.equal(state.maxManaged, 1)
    })
  }
})

test('useTrendOwner 支持点击历史记录切换详情，刷新出现新任务时自动切回最新', async (t) => {
  const { useTrendOwner, state } = await setupOwnerHarness(t)
  const latestId = 'aaaaaaaa-1111-4333-8444-555555555555'
  const olderId = 'bbbbbbbb-1111-4333-8444-555555555555'
  const brandNewId = 'cccccccc-1111-4333-8444-555555555555'

  const jobs = {
    [latestId]: makeJob({ jobId: latestId, trigger: 'SCHEDULED', createdAt: '2026-11-30T06:30:00Z' }),
    [olderId]: makeJob({ jobId: olderId, trigger: 'MANUAL', createdAt: '2026-11-29T14:05:00Z' }),
    [brandNewId]: makeJob({
      jobId: brandNewId,
      trigger: 'SCHEDULED',
      createdAt: '2026-12-01T06:30:00Z',
    }),
  }
  let currentRecent = [jobs[latestId], jobs[olderId]]
  state.handlers.getTrendScheduleStatus = async () =>
    makeSchedule({ todayStatus: 'PUBLISHED_AUTO', recentJobs: currentRecent })
  state.handlers.getTrendJob = async (_t, id) => jobs[id]

  const scope = effectScope()
  t.after(() => scope.stop())
  const owner = scope.run(() => useTrendOwner())
  await flushMicrotasks(8)
  assert.equal(owner.job.value?.jobId, latestId)

  await owner.selectJob(olderId)
  assert.equal(owner.job.value?.jobId, olderId)

  // 刷新状态时后端列表未变，应保留屋主主动查看的历史记录。
  await owner.refreshScheduleStatus()
  assert.equal(owner.job.value?.jobId, olderId)

  // 后端出现比上次更新的新任务后，刷新自动同步到最新任务。
  currentRecent = [jobs[brandNewId], jobs[latestId]]
  await owner.refreshScheduleStatus()
  assert.equal(owner.job.value?.jobId, brandNewId)
})

test('useTrendOwner 切换已终结历史任务命中缓存零重复请求、联动简报日期，且查任务 429 不误锁提交冷却', async (t) => {
  const { useTrendOwner, state, ApiError } = await setupOwnerHarness(t)
  const todayId = 'aaaaaaaa-2222-4333-8444-555555555555'
  const yesterdayId = 'bbbbbbbb-2222-4333-8444-555555555555'
  const jobs = {
    [todayId]: makeJob({
      jobId: todayId,
      trigger: 'SCHEDULED',
      createdAt: '2026-11-29T22:30:00Z',
      completedAt: '2026-11-29T22:30:35Z',
    }),
    [yesterdayId]: makeJob({
      jobId: yesterdayId,
      trigger: 'MANUAL',
      createdAt: '2026-11-29T06:05:00Z',
      completedAt: '2026-11-29T06:06:10Z',
    }),
  }
  const jobCalls = []
  const briefingQueries = []
  state.handlers.getTrendScheduleStatus = async () =>
    makeSchedule({
      todayDate: '2026-11-30',
      todayStatus: 'PUBLISHED_AUTO',
      recentJobs: [jobs[todayId], jobs[yesterdayId]],
    })
  state.handlers.getTrendJob = async (_t, id) => {
    jobCalls.push(id)
    return jobs[id]
  }
  state.handlers.getTrendBriefing = async (periodKey) => {
    briefingQueries.push(periodKey ?? 'LATEST')
    if (periodKey === '2026-11-29') {
      return makeBriefing({ status: 'READY', anchorDate: '2026-11-29', headline: '昨日已生成简报' })
    }
    return makeBriefing({
      status: 'ABSENT',
      anchorDate: '2026-11-30',
      headline: null,
      overview: null,
      generatedAt: null,
    })
  }

  const scope = effectScope()
  t.after(() => scope.stop())
  const owner = scope.run(() => useTrendOwner())
  await flushMicrotasks(8)
  assert.equal(owner.job.value?.jobId, todayId)
  assert.equal(owner.briefing.value?.status, 'ABSENT')
  assert.deepEqual(jobCalls, [todayId])

  // 第 1 次点昨天：查一次昨天任务，并自动联动查 2026-11-29 简报。
  await owner.selectJob(yesterdayId)
  await flushMicrotasks(8)
  assert.equal(owner.job.value?.jobId, yesterdayId)
  assert.equal(owner.briefingPeriodKey.value, '2026-11-29')
  assert.equal(owner.briefing.value?.status, 'READY')
  assert.equal(owner.briefing.value?.headline, '昨日已生成简报')
  assert.deepEqual(jobCalls, [todayId, yesterdayId])

  // 随后连续来回切换 4 次：全部命中终态缓存，零次新增 getTrendJob 请求。
  await owner.selectJob(todayId)
  await owner.selectJob(yesterdayId)
  await owner.selectJob(todayId)
  await owner.selectJob(yesterdayId)
  await flushMicrotasks(8)
  assert.deepEqual(jobCalls, [todayId, yesterdayId])
  assert.equal(owner.briefingPeriodKey.value, '2026-11-29')
  assert.equal(briefingQueries.at(-1), '2026-11-29')

  // 手动点「重查任务」遇 429 只冷却查询，绝不误锁顶部更新按钮的 waiting。
  state.handlers.getTrendJob = async () => {
    throw new ApiError('too many requests', 429, 2)
  }
  await owner.refreshJob({ cascade: false })
  assert.equal(owner.jobQueryWaiting.value, true)
  assert.equal(owner.waiting.value, false)
  assert.match(owner.jobError.value, /查询较频繁/)
})

function installManualTimers(t) {
  let nextId = 1
  const pending = new Map()
  patchGlobal(t, 'setTimeout', (fn, delay) => {
    const id = nextId++
    pending.set(id, { fn, delay })
    return id
  })
  patchGlobal(t, 'clearTimeout', (id) => {
    pending.delete(id)
  })
  return {
    pendingCount: () => pending.size,
    async runNext() {
      const first = pending.entries().next()
      if (first.done) return false
      const [id, entry] = first.value
      pending.delete(id)
      entry.fn()
      await flushMicrotasks(8)
      return true
    },
  }
}

test('useTrendOwner 定时自动任务发布后有界复查 7 日风口简报，拿到最新即停且卸载彻底清理定时器', async (t) => {
  const autoId = 'dddddddd-1111-4333-8444-555555555555'

  await t.test('第 2 次复查拿到当日最新简报后立即停止复查', async (st) => {
    const timers = installManualTimers(st)
    const { useTrendOwner, storage, state } = await setupOwnerHarness(st)
    storage.setItem('polyhouse:star-tide:42:job', autoId)
    let jobDone = false
    let briefingCalls = 0
    state.handlers.getTrendJob = async () =>
      jobDone
        ? makeJob({
            jobId: autoId,
            trigger: 'SCHEDULED',
            state: 'SUCCEEDED',
            phase: 'DONE',
            completedAt: new Date().toISOString(),
          })
        : makeJob({
            jobId: autoId,
            trigger: 'SCHEDULED',
            state: 'RUNNING',
            phase: 'PUBLISHING',
            completedAt: null,
            reportId: null,
          })
    state.handlers.getTrendScheduleStatus = async () =>
      makeSchedule({
        todayDate: '2026-11-30',
        todayStatus: 'PUBLISHED_AUTO',
        briefingAutoEnabled: true,
        recentJobs: [makeJob({ jobId: autoId, trigger: 'SCHEDULED' })],
      })
    state.handlers.getTrendBriefing = async () => {
      briefingCalls += 1
      // 第 1 次初始化 + 第 2 次任务结束初查 + 第 3 次首次复查均为 ABSENT，第 4 次（第 2 次复查）落库 READY。
      if (briefingCalls < 4) {
        return makeBriefing({
          status: 'ABSENT',
          anchorDate: '2026-11-30',
          headline: null,
          overview: null,
          generatedAt: null,
        })
      }
      return makeBriefing({ status: 'READY', stale: false, anchorDate: '2026-11-30' })
    }

    const scope = effectScope()
    st.after(() => scope.stop())
    const owner = scope.run(() => useTrendOwner())
    await flushMicrotasks(8)
    assert.equal(owner.active.value, true)

    jobDone = true
    await owner.refreshJob()
    await flushMicrotasks(8)
    assert.equal(owner.briefingRechecking.value, true)
    assert.equal(timers.pendingCount(), 1)

    await timers.runNext()
    assert.equal(owner.briefingRechecking.value, true)
    assert.equal(briefingCalls, 3)

    await timers.runNext()
    assert.equal(owner.briefing.value?.status, 'READY')
    assert.equal(owner.briefingRechecking.value, false)
    assert.equal(timers.pendingCount(), 0)
    assert.equal(briefingCalls, 4)
  })

  await t.test('连续复查达到上限（3 次）仍为 ABSENT 时自动停止，卸载作用域清空在途定时器', async (st) => {
    const timers = installManualTimers(st)
    const { useTrendOwner, storage, state } = await setupOwnerHarness(st)
    storage.setItem('polyhouse:star-tide:42:job', autoId)
    let jobDone = false
    let briefingCalls = 0
    state.handlers.getTrendJob = async () =>
      jobDone
        ? makeJob({
            jobId: autoId,
            trigger: 'SCHEDULED',
            state: 'SUCCEEDED',
            phase: 'DONE',
            completedAt: new Date().toISOString(),
          })
        : makeJob({
            jobId: autoId,
            trigger: 'SCHEDULED',
            state: 'RUNNING',
            phase: 'PUBLISHING',
            completedAt: null,
            reportId: null,
          })
    state.handlers.getTrendScheduleStatus = async () =>
      makeSchedule({
        todayDate: '2026-11-30',
        todayStatus: 'PUBLISHED_AUTO',
        briefingAutoEnabled: true,
        recentJobs: [makeJob({ jobId: autoId, trigger: 'SCHEDULED' })],
      })
    state.handlers.getTrendBriefing = async () => {
      briefingCalls += 1
      return makeBriefing({
        status: 'ABSENT',
        anchorDate: '2026-11-30',
        headline: null,
        overview: null,
        generatedAt: null,
      })
    }

    const scope = effectScope()
    st.after(() => scope.stop())
    const owner = scope.run(() => useTrendOwner())
    await flushMicrotasks(8)

    jobDone = true
    await owner.refreshJob()
    await flushMicrotasks(8)
    assert.equal(owner.briefingRechecking.value, true)

    await timers.runNext()
    await timers.runNext()
    await timers.runNext()
    assert.equal(owner.briefingRechecking.value, false)
    assert.equal(timers.pendingCount(), 0)
    // 1 次初始化 + 1 次结束初查 + 最多 3 次有界复查 = 5 次。
    assert.equal(briefingCalls, 5)
  })

  await t.test('复查中途卸载作用域时立即取消在途定时器并停止后续请求', async (st) => {
    const timers = installManualTimers(st)
    const { useTrendOwner, storage, state } = await setupOwnerHarness(st)
    storage.setItem('polyhouse:star-tide:42:job', autoId)
    let jobDone = false
    let briefingCalls = 0
    state.handlers.getTrendJob = async () =>
      jobDone
        ? makeJob({
            jobId: autoId,
            trigger: 'SCHEDULED',
            state: 'SUCCEEDED',
            phase: 'DONE',
            completedAt: new Date().toISOString(),
          })
        : makeJob({
            jobId: autoId,
            trigger: 'SCHEDULED',
            state: 'RUNNING',
            phase: 'PUBLISHING',
            completedAt: null,
            reportId: null,
          })
    state.handlers.getTrendScheduleStatus = async () =>
      makeSchedule({
        todayDate: '2026-11-30',
        todayStatus: 'PUBLISHED_AUTO',
        briefingAutoEnabled: true,
        recentJobs: [makeJob({ jobId: autoId, trigger: 'SCHEDULED' })],
      })
    state.handlers.getTrendBriefing = async () => {
      briefingCalls += 1
      return makeBriefing({
        status: 'ABSENT',
        anchorDate: '2026-11-30',
        headline: null,
        overview: null,
        generatedAt: null,
      })
    }

    const scope = effectScope()
    const owner = scope.run(() => useTrendOwner())
    await flushMicrotasks(8)
    jobDone = true
    await owner.refreshJob()
    await flushMicrotasks(8)
    assert.equal(owner.briefingRechecking.value, true)
    assert.equal(timers.pendingCount(), 1)

    scope.stop()
    assert.equal(owner.briefingRechecking.value, false)
    assert.equal(timers.pendingCount(), 0)
    assert.equal(await timers.runNext(), false)
    assert.equal(briefingCalls, 2)
  })
})

test('TrendTaskProgress.vue 去除常驻「按需」副文案，按状态对齐步骤条与空态提示', async (t) => {
  const fakeRouter = dataUrl(`
    import { h } from '${import.meta.resolve('vue')}'
    export const RouterLink = {
      props: ['to'],
      render() {
        return h('a', { href: typeof this.to === 'string' ? this.to : '' }, this.$slots.default?.())
      },
    }
  `)
  const fakeEl = dataUrl(`
    import { h } from '${import.meta.resolve('vue')}'
    export const ElButton = {
      props: ['disabled'],
      emits: ['click'],
      render() {
        return h('button', { disabled: this.disabled, onClick: () => this.$emit('click') }, this.$slots.default?.())
      },
    }
    export const ElIcon = { render() { return null } }
  `)
  const fakeIcons = dataUrl(`
    const icon = { render() { return null } }
    export const ArrowDown = icon
    export const ArrowUp = icon
    export const Clock = icon
    export const Collection = icon
    export const MagicStick = icon
    export const Promotion = icon
    export const Right = icon
  `)
  const fakeConfig = dataUrl(`export const starTide = { route: '/star-tide' }`)
  const fakePres = dataUrl(`
    export function trendTime() { return '11月30日 06:30' }
    export function shortTrendDate(v) { return v.slice(5).replace('-', '月') + '日' }
  `)

  const Comp = await compileSfcComponent(
    new URL('../../src/features/trend/TrendTaskProgress.vue', import.meta.url),
    'trend-task-progress-test',
    {
      "'vue-router'": `'${fakeRouter}'`,
      "'element-plus'": `'${fakeEl}'`,
      "'@element-plus/icons-vue'": `'${fakeIcons}'`,
      "'../../config/starTide'": `'${fakeConfig}'`,
      "'./presentation'": `'${fakePres}'`,
    },
  )

  const cases = [
    {
      name: '空闲无任务时不展示按需并给出温和空态提示',
      job: null,
      expectText: ['暂无任务记录', '暂无历史发布任务'],
      forbidText: ['按需', '本次跳过'],
      expectedCompletedCount: 0,
    },
    {
      name: '定时含 AI 已发布任务不展示按需，4 个步骤全部点亮完成态并展示统计与直达链接',
      job: makeJob({
        trigger: 'SCHEDULED',
        aiRequested: true,
        state: 'SUCCEEDED',
        phase: 'DONE',
        summary: {
          total: 16,
          generated: 12,
          reused: 3,
          stale: 1,
          skipped: 0,
          missing: 0,
          rejected: 0,
          pending: 0,
          readmeAvailable: 16,
          eligible: 16,
          currentEligible: 15,
          missingDescription: 0,
        },
      }),
      expectText: ['收录 16 项', '自动更新', '含 AI 解读', '已发布', '阅读最新日刊'],
      forbidText: ['按需', '本次跳过', '定时自动', '受理于'],
      expectedCompletedCount: 4,
    },
    {
      name: '仅基础资料任务在 AI 解读步骤展示本次跳过且不标完成态',
      job: makeJob({
        trigger: 'MANUAL',
        aiRequested: false,
        state: 'SUCCEEDED',
        phase: 'DONE',
      }),
      expectText: ['手动更新', '仅基础资料', '本次跳过'],
      forbidText: ['按需', '屋主手动', '仅采集资料', '受理于'],
      expectedCompletedCount: 3,
    },
  ]

  for (const item of cases) {
    await t.test(item.name, async (st) => {
      const { root } = mountHeadless(st, Comp, {
        job: item.job,
        tracking: Boolean(item.job),
        busy: false,
        waiting: false,
        error: '',
        note: '',
      })
      await nextTick()
      const text = collectText(root)
      for (const expected of item.expectText) {
        assert.ok(text.includes(expected), `应包含 "${expected}"，实际：${text}`)
      }
      for (const forbidden of item.forbidText) {
        assert.ok(!text.includes(forbidden), `不应包含 "${forbidden}"，实际：${text}`)
      }
      const completedSteps = findAll(
        root,
        (n) => n.tag === 'li' && String(n.props.class ?? '').includes('completed'),
      )
      assert.equal(completedSteps.length, item.expectedCompletedCount)
      // 固定摘要必须完整位于折叠详情区之前，避免两个折叠项夹断固定文本。
      if (item.job?.summary) {
        const metaIndex = text.indexOf('发起于')
        const detailsIndex = text.indexOf('资料与正文覆盖')
        const timeIndex = text.indexOf('执行时间')
        assert.ok(metaIndex >= 0 && detailsIndex > metaIndex, '资料与正文覆盖应位于发起时间等固定文本下方')
        assert.ok(timeIndex > detailsIndex, '执行时间应紧跟资料与正文覆盖统一收纳在下方')
      }
    })
  }
})

test('useTrendOwner 发布新日报或生成新简报后主动清空星潮只读缓存，失败与复用不误清', async (t) => {
  const cases = [
    {
      name: '日报任务从运行中发布成功（SUCCEEDED）后清空星潮缓存',
      finalJobState: 'SUCCEEDED',
      briefingOutcome: 'REUSED',
      expectClearsAfterJob: 1,
      expectClearsAfterBriefing: 1,
    },
    {
      name: '日报任务失败（FAILED）不误清缓存，但生成新简报（GENERATED）后清空缓存',
      finalJobState: 'FAILED',
      briefingOutcome: 'GENERATED',
      expectClearsAfterJob: 0,
      expectClearsAfterBriefing: 1,
    },
  ]

  for (const item of cases) {
    await t.test(item.name, async (st) => {
      const { useTrendOwner, state } = await setupOwnerHarness(st)
      const jobId = 'aaaaaaaa-1111-4222-8333-444444444444'
      let pollCount = 0
      state.handlers.submitTrendJob = async () => ({
        accepted: true,
        replayed: false,
        job: makeJob({ jobId, state: 'RUNNING', phase: 'ANALYZE' }),
      })
      state.handlers.getTrendJob = async () => {
        pollCount += 1
        return makeJob({
          jobId,
          state: pollCount === 1 ? item.finalJobState : 'RUNNING',
          phase: item.finalJobState === 'FAILED' ? 'FETCH' : 'DONE',
        })
      }
      state.handlers.generateTrendBriefing = async () => ({
        outcome: item.briefingOutcome,
        briefing: makeBriefing({ status: 'READY' }),
      })

      const scope = effectScope()
      st.after(() => scope.stop())
      const owner = scope.run(() => useTrendOwner())
      await flushMicrotasks()
      assert.equal(state.cacheClears, 0)

      await owner.submit()
      await flushMicrotasks()
      assert.equal(state.cacheClears, 0)

      await owner.refreshJob()
      await flushMicrotasks()
      assert.equal(state.cacheClears, item.expectClearsAfterJob)

      await owner.generateBriefing()
      await flushMicrotasks()
      assert.equal(state.cacheClears, item.expectClearsAfterBriefing)
    })
  }
})

test('useTrendOwner 周/月榜同步超时后自动静默对账，区分已完成与后台仍在进行（表驱动）', async (t) => {
  const initialWeekly = {
    boardType: 'WEEKLY',
    periodKey: '2026-W51',
    capturedAt: '2026-12-14T12:56:00Z',
    publishedAt: '2026-12-14T12:58:00Z',
    itemCount: 18,
    reusedInsightCount: 11,
    freshInsightCount: 5,
    newFaceCount: 7,
  }
  const completedWeekly = {
    ...initialWeekly,
    publishedAt: '2026-12-14T14:19:00Z',
    freshInsightCount: 7,
  }

  const cases = [
    {
      name: '超时但服务端其实已补齐：自动刷新为齐全态、清零报错、提示已同步并清空只读缓存',
      reconcileImpl: async () => ({
        tableAvailable: true,
        moduleEnabled: true,
        autoEnabled: false,
        autoConfigured: false,
        schedulePaused: false,
        maxNewInsightsPerRun: 25,
        currentWeeklyPeriod: '2026-W51',
        currentMonthlyPeriod: '2026-12',
        latestWeekly: completedWeekly,
        latestMonthly: null,
      }),
      expectFreshCount: 7,
      expectError: /^$/,
      expectNote: /自动同步最新状态/,
      expectCacheClears: 1,
    },
    {
      name: '超时且服务端尚未落库：不误报网络不可用，温和提示稍候点击刷新状态确认',
      reconcileImpl: async () => ({
        tableAvailable: true,
        moduleEnabled: true,
        autoEnabled: false,
        autoConfigured: false,
        schedulePaused: false,
        maxNewInsightsPerRun: 25,
        currentWeeklyPeriod: '2026-W51',
        currentMonthlyPeriod: '2026-12',
        latestWeekly: initialWeekly,
        latestMonthly: null,
      }),
      expectFreshCount: 5,
      expectError: /后台补读中.*刷新状态/,
      expectNote: /^$/,
      expectCacheClears: 0,
    },
    {
      name: '超时且对账请求亦中断：安全兜底提示并解除按钮加载态',
      reconcileImpl: async () => {
        throw new Error('still-offline')
      },
      expectFreshCount: 5,
      expectError: /连接中断或等待超时.*刷新状态/,
      expectNote: /^$/,
      expectCacheClears: 0,
    },
  ]

  for (const item of cases) {
    await t.test(item.name, async (st) => {
      const { useTrendOwner, state, ApiError } = await setupOwnerHarness(st)
      let statusCalls = 0
      state.handlers.getTrendPeriodBoardStatus = async () => {
        statusCalls += 1
        if (statusCalls === 1) {
          return {
            tableAvailable: true,
            moduleEnabled: true,
            autoEnabled: false,
            autoConfigured: false,
            schedulePaused: false,
            maxNewInsightsPerRun: 25,
            currentWeeklyPeriod: '2026-W51',
            currentMonthlyPeriod: '2026-12',
            latestWeekly: initialWeekly,
            latestMonthly: null,
          }
        }
        return item.reconcileImpl()
      }
      state.handlers.syncTrendPeriodBoard = async () => {
        throw new ApiError('暂时无法连接服务，请检查网络后重试', 0)
      }

      const scope = effectScope()
      st.after(() => scope.stop())
      const owner = scope.run(() => useTrendOwner())
      await flushMicrotasks()
      assert.equal(owner.periodBoardStatus.value?.latestWeekly?.freshInsightCount, 5)

      await owner.syncPeriodBoard('WEEKLY')
      await flushMicrotasks()

      assert.equal(owner.periodBoardSyncingType.value, null)
      assert.equal(owner.periodBoardStatus.value?.latestWeekly?.freshInsightCount, item.expectFreshCount)
      assert.match(owner.periodBoardError.value, item.expectError)
      assert.match(owner.periodBoardNote.value, item.expectNote)
      assert.equal(state.cacheClears, item.expectCacheClears)
    })
  }
})
