import assert from 'node:assert/strict'
import test from 'node:test'
import { computed, effectScope, nextTick, ref } from 'vue'
import { AxiosError } from 'axios'
import { createPinia, setActivePinia } from 'pinia'
import { typeScriptModuleUrl } from '../helpers/test-runtime.mjs'

async function compile(path, replacements = {}) {
  const mapped = {}
  for (const dependency of ['axios', 'vue', 'pinia']) {
    mapped[`from '${dependency}'`] = `from '${import.meta.resolve(dependency)}'`
  }
  for (const [k, v] of Object.entries(replacements)) {
    mapped[`from '${k}'`] = `from '${v}'`
  }
  return typeScriptModuleUrl(new URL(path, import.meta.url), mapped)
}

const apiUrl = await compile('../../src/api/index.ts')
const readinessUrl = await compile('../../src/api/loginReadiness.ts', {
  './index': apiUrl,
})
const wakeStoreUrl = await compile('../../src/stores/useServiceWakeStore.ts', {
  '../api/index': apiUrl,
  '../api/loginReadiness': readinessUrl,
})
const calendarUrl = await compile('../../src/core/calendar.ts')
const trendCodecUrl = await compile('../../src/api/trendCodec.ts', { './index': apiUrl })
const trendReportUrl = await compile('../../src/api/trendReport.ts', {
  './index': apiUrl,
  './trendCodec': trendCodecUrl,
})
const trendBriefingUrl = await compile('../../src/api/trendBriefing.ts', {
  './index': apiUrl,
  './trendCodec': trendCodecUrl,
})
const trendAdminUrl = await compile('../../src/api/trendAdmin.ts', {
  './index': apiUrl,
  './trendCodec': trendCodecUrl,
})
const trendUrl = await compile('../../src/api/trend.ts', {
  './trendCodec': trendCodecUrl,
  './trendReport': trendReportUrl,
  './trendBriefing': trendBriefingUrl,
  './trendAdmin': trendAdminUrl,
})
const editionUrl = await compile('../../src/features/trend/useTrendEdition.ts', {
  '../../api/index': apiUrl,
  '../../api/trend': trendUrl,
  '../../core/calendar': calendarUrl,
  '../../stores/useServiceWakeStore': wakeStoreUrl,
})

const { ApiError, apiClient, apiRequest, setColdStartHandler } = await import(apiUrl)
const { isColdStartError, waitForBackendReady, WAKE_BUDGET_MS } = await import(readinessUrl)
const { useServiceWakeStore } = await import(wakeStoreUrl)
const { clearTrendEditionCache, useTrendEdition } = await import(editionUrl)

function okResponse(config, data = null) {
  return {
    config,
    status: 200,
    statusText: 'OK',
    headers: {},
    data: { code: 0, message: '操作成功', data },
  }
}

function setupCleanEnv(t) {
  const previousAdapter = apiClient.defaults.adapter
  const previousBaseURL = apiClient.defaults.baseURL
  setActivePinia(createPinia())
  clearTrendEditionCache()
  setColdStartHandler(undefined)
  t.after(() => {
    setColdStartHandler(undefined)
    clearTrendEditionCache()
    apiClient.defaults.adapter = previousAdapter
    apiClient.defaults.baseURL = previousBaseURL
  })
}

test('isColdStartError 表驱动：仅外部 API 的网络/网关非业务故障触发，绝不误伤 401/404/429、业务 503 与主动取消', async (t) => {
  setupCleanEnv(t)

  const cases = [
    { name: '本地代理超时不触发', baseURL: '/api', error: new ApiError('timeout', 0, null, null, true), expected: false },
    { name: '本地代理 503 不触发', baseURL: '/api', error: new ApiError('gw', 503, null, null, true), expected: false },
    { name: '外部 API 超时/断网触发', baseURL: 'https://api.example.invalid/api', error: new ApiError('net', 0, null, null, true), expected: true },
    { name: '外部 API 网关 502 触发', baseURL: 'https://api.example.invalid/api', error: new ApiError('gw', 502, null, null, true), expected: true },
    { name: '外部 API 网关 503 HTML 触发', baseURL: 'https://api.example.invalid/api', error: new ApiError('gw', 503, null, null, true), expected: true },
    { name: '外部 API 网关 504 触发', baseURL: 'https://api.example.invalid/api', error: new ApiError('gw', 504, null, null, true), expected: true },
    { name: '外部 API 前端本地解码失败 502 绝不触发（防死循环）', baseURL: 'https://api.example.invalid/api', error: new ApiError('星潮返回的数据不完整', 502, null), expected: false },
    { name: '外部 API 业务 503（带业务码 50300）不触发', baseURL: 'https://api.example.invalid/api', error: new ApiError('biz', 503, 50300), expected: false },
    { name: '外部 API 401 未登录不触发', baseURL: 'https://api.example.invalid/api', error: new ApiError('unauth', 401, 40100), expected: false },
    { name: '外部 API 403 无权限不触发', baseURL: 'https://api.example.invalid/api', error: new ApiError('forbid', 403, 40300), expected: false },
    { name: '外部 API 404 不存在不触发', baseURL: 'https://api.example.invalid/api', error: new ApiError('missing', 404, 40400), expected: false },
    { name: '外部 API 429 限流不触发', baseURL: 'https://api.example.invalid/api', error: new ApiError('limit', 429, null, 5), expected: false },
  ]

  for (const item of cases) {
    await t.test(item.name, () => {
      apiClient.defaults.baseURL = item.baseURL
      assert.equal(isColdStartError(item.error), item.expected)
    })
  }

  await t.test('客户端主动 AbortController 取消请求绝不触发 coldStartHandler', async () => {
    apiClient.defaults.baseURL = 'https://api.example.invalid/api'
    let notified = 0
    setColdStartHandler(() => {
      notified += 1
    })
    const controller = new AbortController()
    controller.abort()
    apiClient.defaults.adapter = async (config) => {
      throw new AxiosError('canceled', 'ERR_CANCELED', config)
    }
    await assert.rejects(
      apiRequest({ method: 'GET', url: '/trend/report', signal: controller.signal }, (v) => v),
      ApiError,
    )
    assert.equal(notified, 0)
  })
})

test('waitForBackendReady 优先使用 200 OK 的 /trend/readiness，老后端 404 时平滑回退 /auth/me，遇到 429 立即停止', async (t) => {
  setupCleanEnv(t)
  t.mock.timers.enable({ apis: ['setTimeout'] })
  apiClient.defaults.baseURL = 'https://api.example.invalid/api'

  await t.test('正常新后端走 /trend/readiness，零 401 请求并在首次未就绪时触发 onPending', async () => {
    const urls = []
    let pendingCallbacks = 0
    const replies = [
      [503, '<html>starting</html>'],
      [200, { code: 0, data: { status: 'READY', scope: 'APPLICATION' } }],
    ]
    apiClient.defaults.adapter = async (config) => {
      urls.push(config.url)
      const [status, data] = replies.shift()
      return { config, status, statusText: 'OK', headers: {}, data }
    }
    const waiting = waitForBackendReady(new AbortController().signal, {
      onPending: () => {
        pendingCallbacks += 1
      },
    })
    await new Promise(setImmediate)
    assert.equal(pendingCallbacks, 1)
    t.mock.timers.tick(3_000)
    await waiting
    assert.deepEqual(urls, ['/trend/readiness', '/trend/readiness'])
  })

  await t.test('老后端 /trend/readiness 返回 404 时立即切到 /auth/me 检测 40100', async () => {
    const urls = []
    apiClient.defaults.adapter = async (config) => {
      urls.push(config.url)
      if (config.url === '/trend/readiness') {
        return { config, status: 404, statusText: 'Not Found', headers: {}, data: { code: 40400 } }
      }
      return { config, status: 401, statusText: 'Unauthorized', headers: {}, data: { code: 40100 } }
    }
    await waitForBackendReady(new AbortController().signal)
    assert.deepEqual(urls, ['/trend/readiness', '/auth/me'])
  })

  await t.test('收到 429 限流立即中断，不继续轮询', async () => {
    let calls = 0
    apiClient.defaults.adapter = async (config) => {
      calls += 1
      return { config, status: 429, statusText: 'Too Many Requests', headers: {}, data: null }
    }
    await assert.rejects(waitForBackendReady(new AbortController().signal), { status: 429 })
    assert.equal(calls, 1)
  })
})

test('useServiceWakeStore 合并全站并发失败为单条探活、支持静默预热与超时后一键重启完整周期', async (t) => {
  setupCleanEnv(t)
  t.mock.timers.enable({ apis: ['setTimeout', 'setInterval'] })
  apiClient.defaults.baseURL = 'https://api.example.invalid/api'
  const store = useServiceWakeStore()
  t.after(() => store.cancelWake())

  let probeCount = 0
  let releaseFirstProbe
  apiClient.defaults.adapter = (config) => {
    probeCount += 1
    if (probeCount === 1) {
      return new Promise((resolve) => {
        releaseFirstProbe = (ready) =>
          resolve({
            config,
            status: ready ? 200 : 503,
            statusText: ready ? 'OK' : 'Service Unavailable',
            headers: {},
            data: ready ? { code: 0, data: { status: 'READY', scope: 'APPLICATION' } } : 'booting',
          })
      })
    }
    return Promise.resolve({
      config,
      status: 200,
      statusText: 'OK',
      headers: {},
      data: { code: 0, data: { status: 'READY', scope: 'APPLICATION' } },
    })
  }

  // 同时上报 4 个模块的冷启动失败，全站仅发起 1 条探活并展示横幅。
  for (let i = 0; i < 4; i += 1) {
    assert.equal(store.reportColdStartFailure(new ApiError('timeout', 0, null, null, true)), true)
  }
  assert.equal(probeCount, 1)
  assert.equal(store.isWaking, true)
  assert.equal(store.showBanner, true)
  assert.equal(store.readyEpoch, 0)

  // 第一次探活 503 后等 3 秒第二次 READY，自动收起横幅并递增 readyEpoch。
  releaseFirstProbe(false)
  await new Promise(setImmediate)
  t.mock.timers.tick(3_000)
  await new Promise(setImmediate)
  await new Promise(setImmediate)
  assert.equal(probeCount, 2)
  assert.equal(store.phase, 'idle')
  assert.equal(store.showBanner, false)
  assert.equal(store.readyEpoch, 1)

  // 30 秒新鲜窗口内静默预热不再发多余请求，也不闪横幅。
  assert.equal(await store.ensureWake({ silent: true }), true)
  assert.equal(probeCount, 2)
  assert.equal(store.showBanner, false)

  // 模拟单轮预算超时后，点击一次 retryWake 重启完整唤醒并成功恢复。
  let now = 0
  t.mock.method(performance, 'now', () => now)
  apiClient.defaults.adapter = async (config) => {
    now += WAKE_BUDGET_MS + 100
    return { config, status: 503, statusText: 'Service Unavailable', headers: {}, data: null }
  }
  assert.equal(await store.ensureWake({ forceRestart: true, silent: false, pendingRecovery: true }), false)
  assert.equal(store.phase, 'timeout')
  assert.equal(store.showBanner, true)

  apiClient.defaults.adapter = async (config) => ({
    config,
    status: 200,
    statusText: 'OK',
    headers: {},
    data: { code: 0, data: { status: 'READY', scope: 'APPLICATION' } },
  })
  assert.equal(await store.retryWake(), true)
  assert.equal(store.phase, 'idle')
  assert.equal(store.showBanner, false)
  assert.equal(store.readyEpoch, 2)
})

test('全站联动：后端冷启动唤醒就绪后，报错中的星潮日报与日历自动静默补刷，已加载数据不重复请求', async (t) => {
  setupCleanEnv(t)
  apiClient.defaults.baseURL = 'https://api.example.invalid/api'
  const wakeStore = useServiceWakeStore()
  t.after(() => wakeStore.cancelWake())

  let backendAlive = false
  let reportCalls = 0
  let periodCalls = 0
  const sampleReport = {
    reportId: '11111111-1111-1111-1111-111111111111',
    periodType: 'DAILY',
    periodKey: '2026-12-13',
    capturedAt: '2026-12-13T07:00:00Z',
    publishedAt: '2026-12-13T07:00:00Z',
    sourceUrl: 'https://github.com/trending?since=daily',
    insightComplete: true,
    boardStatus: 'UPDATED',
    duplicateOfDate: null,
    presenceSummary: null,
    items: [],
  }

  apiClient.defaults.adapter = async (config) => {
    if (config.url === '/trend/readiness') {
      return {
        config,
        status: 200,
        statusText: 'OK',
        headers: {},
        data: { code: 0, data: { status: 'READY', scope: 'APPLICATION' } },
      }
    }
    if (config.url === '/trend/report') {
      reportCalls += 1
      if (!backendAlive) throw new AxiosError('timeout', 'ECONNABORTED', config)
      return okResponse(config, sampleReport)
    }
    if (config.url === '/trend/periods') {
      periodCalls += 1
      if (!backendAlive) throw new AxiosError('timeout', 'ECONNABORTED', config)
      return okResponse(config, {
        periodType: 'DAILY',
        items: ['2026-12-13'],
        periodStatuses: [{ date: '2026-12-13', status: 'UPDATED', duplicateOfDate: null }],
        nextBefore: null,
        earliestDate: '2026-12-13',
        latestDate: '2026-12-13',
      })
    }
    return okResponse(config, null)
  }

  const scope = effectScope()
  t.after(() => scope.stop())
  let state
  scope.run(() => {
    state = useTrendEdition(
      computed(() => undefined),
      ref(true),
      ref(false),
    )
  })

  await new Promise(setImmediate)
  await nextTick()
  assert.ok(state.reportError.value, '冷启动失败时日报应处于错误态')
  assert.equal(state.dateError.value, true, '冷启动失败时日历目录应处于错误态')
  assert.equal(reportCalls, 1)
  assert.equal(periodCalls, 1)

  // 模拟后端醒来并由唤醒管家发出就绪广播，星潮无需手动刷新即自动补拉成功。
  backendAlive = true
  assert.equal(await wakeStore.retryWake(), true)
  await new Promise(setImmediate)
  await new Promise(setImmediate)
  await nextTick()
  assert.equal(state.reportError.value, '')
  assert.equal(state.dateError.value, false)
  assert.equal(state.report.value?.periodKey, '2026-12-13')
  assert.equal(reportCalls, 2)
  assert.equal(periodCalls, 2)

  // 已加载成功后若再次收到就绪广播，不重复拉取已有数据。
  assert.equal(await wakeStore.retryWake(), true)
  await new Promise(setImmediate)
  assert.equal(reportCalls, 2)
  assert.equal(periodCalls, 2)
})
