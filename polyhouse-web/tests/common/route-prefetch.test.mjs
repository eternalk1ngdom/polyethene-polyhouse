import assert from 'node:assert/strict'
import test from 'node:test'
import { typeScriptModuleUrl } from '../helpers/test-runtime.mjs'

const vueUrl = import.meta.resolve('vue')
const prefetchUrl = await typeScriptModuleUrl(
  new URL('../../src/utils/routePrefetch.ts', import.meta.url),
)
const progressUrl = await typeScriptModuleUrl(
  new URL('../../src/utils/routeProgress.ts', import.meta.url),
  { "'vue'": `'${vueUrl}'` },
)

const {
  isSaveDataEnabled,
  preconnectApiOrigin,
  prefetchRoute,
  resetPrefetchCacheForTests,
  resolvePrefetchKey,
  scheduleIdlePrefetch,
} = await import(prefetchUrl)

const { beginRouteProgress, endRouteProgress, isRouteProgressVisible } = await import(progressUrl)

test('路由预取键解析仅放行已知白名单并剥离查询参数与哈希', async (t) => {
  const cases = [
    { name: '个人空间主路由', input: '/account', expected: '/account' },
    { name: '个人空间带分类参数', input: '/account?section=profile', expected: '/account' },
    { name: '星潮主路由', input: '/trend', expected: '/trend' },
    { name: '星潮带查询参数', input: '/trend?date=2026-11-29&view=window', expected: '/trend' },
    { name: '妙替带哈希', input: '/replace#rules', expected: '/replace' },
    { name: '妙压主路由', input: '/targetkb', expected: '/targetkb' },
    { name: '七日风向子块', input: '/trend-window', expected: '/trend-window' },
    { name: '未知路径拒绝', input: '/unknown-route', expected: null },
    { name: '空串拒绝', input: '', expected: null },
  ]
  for (const item of cases) {
    await t.test(item.name, () => {
      assert.equal(resolvePrefetchKey(item.input), item.expected)
    })
  }
})

test('prefetchRoute 具备幂等去重、弱网失败自动清理可重试与未知路径静默忽略', async (t) => {
  t.after(() => resetPrefetchCacheForTests())

  let calls = 0
  let shouldFail = true
  const loaders = {
    '/trend': async () => {
      calls += 1
      if (shouldFail) throw new Error('offline')
      return { ok: true }
    },
  }

  // 1. 未知路由直接返回 null，不触发加载
  assert.equal(prefetchRoute('/not-exists', loaders), null)
  assert.equal(calls, 0)

  // 2. 首次预取弱网失败：静默吞错且清掉在途缓存，允许后续重试
  const first = prefetchRoute('/trend?date=2026-11-29', loaders)
  assert.notEqual(first, null)
  assert.equal(await first, undefined)
  assert.equal(calls, 1)

  // 3. 网络恢复后重试：重新加载并缓存成功 Promise，连续触发幂等复用
  shouldFail = false
  const second = prefetchRoute('/trend', loaders)
  const third = prefetchRoute('/trend?view=window', loaders)
  assert.equal(second, third)
  assert.deepEqual(await second, { ok: true })
  assert.equal(calls, 2)
})

test('scheduleIdlePrefetch 尊重省流开关并在空闲回调中执行或支持卸载取消', async (t) => {
  // 1. 省流模式（saveData: true）完全跳过空闲预取
  assert.equal(isSaveDataEnabled({ connection: { saveData: true } }), true)
  let ran = 0
  const cancelSaveData = scheduleIdlePrefetch(
    () => {
      ran += 1
    },
    { nav: { connection: { saveData: true } } },
  )
  cancelSaveData()
  assert.equal(ran, 0)

  // 2. 正常模式优先走 requestIdleCallback，卸载取消会调用 cancelIdleCallback
  let scheduledCb = null
  let cancelledId = null
  const fakeWin = {
    requestIdleCallback(cb) {
      scheduledCb = cb
      return 77
    },
    cancelIdleCallback(id) {
      cancelledId = id
    },
  }
  const cancelIdle = scheduleIdlePrefetch(
    () => {
      ran += 1
    },
    { win: fakeWin, nav: { connection: { saveData: false } } },
  )
  assert.equal(typeof scheduledCb, 'function')
  scheduledCb()
  assert.equal(ran, 1)
  cancelIdle()
  assert.equal(cancelledId, 77)

  // 3. 无 requestIdleCallback 时使用可控定时回退并可取消
  t.mock.timers.enable({ apis: ['setTimeout'] })
  let fallbackRan = 0
  const cancelFallback = scheduleIdlePrefetch(
    () => {
      fallbackRan += 1
    },
    { fallbackDelayMs: 500, win: {}, nav: {} },
  )
  cancelFallback()
  t.mock.timers.tick(600)
  assert.equal(fallbackRan, 0)
})

test('preconnectApiOrigin 仅对合法跨源 HTTP(S) API 基址幂等注入 preconnect', async (t) => {
  function createFakeDocument() {
    const links = []
    return {
      links,
      head: {
        querySelector(selector) {
          return links.find((item) => `link[rel="preconnect"][href="${item.href}"]` === selector) ?? null
        },
        appendChild(el) {
          links.push(el)
        },
      },
      createElement(tag) {
        return { tag, rel: '', href: '', crossOrigin: '' }
      },
    }
  }

  const cases = [
    { name: '跨源 HTTPS 注入 origin', api: 'https://api.example.com/api', origin: 'https://eternalk1ngdom.github.io', expected: 'https://api.example.com', count: 1 },
    { name: '同源相对路径跳过', api: '/api', origin: 'http://localhost:5173', expected: null, count: 0 },
    { name: '同源绝对地址跳过', api: 'https://eternalk1ngdom.github.io/api', origin: 'https://eternalk1ngdom.github.io', expected: null, count: 0 },
    { name: '空值跳过', api: '', origin: 'https://eternalk1ngdom.github.io', expected: null, count: 0 },
    { name: '非法协议跳过', api: 'javascript:alert(1)', origin: 'https://eternalk1ngdom.github.io', expected: null, count: 0 },
  ]
  for (const item of cases) {
    await t.test(item.name, () => {
      const doc = createFakeDocument()
      assert.equal(preconnectApiOrigin(item.api, doc, item.origin), item.expected)
      assert.equal(doc.links.length, item.count)
      if (item.count === 1) {
        assert.equal(doc.links[0].rel, 'preconnect')
        assert.equal(doc.links[0].crossOrigin, '')
        // 二次调用幂等不重复插入
        assert.equal(preconnectApiOrigin(item.api, doc, item.origin), item.expected)
        assert.equal(doc.links.length, 1)
      }
    })
  }
})

test('路由延迟加载细线快切零闪烁、慢切延迟显现且重定向后可靠收起', (t) => {
  t.mock.timers.enable({ apis: ['setTimeout'] })
  t.after(() => endRouteProgress())

  // 1. 快切（小于 120ms）：全程不显现
  beginRouteProgress(120)
  t.mock.timers.tick(80)
  assert.equal(isRouteProgressVisible.value, false)
  endRouteProgress()
  t.mock.timers.tick(200)
  assert.equal(isRouteProgressVisible.value, false)

  // 2. 慢切叠加重定向（多次 begin 后单次 end）：超 120ms 显现，单次 end 彻底收起不残留
  beginRouteProgress(120)
  beginRouteProgress(120)
  t.mock.timers.tick(125)
  assert.equal(isRouteProgressVisible.value, true)
  endRouteProgress()
  assert.equal(isRouteProgressVisible.value, false)
})
