import assert from 'node:assert/strict'
import test, { after, afterEach, beforeEach } from 'node:test'
import { AxiosError } from 'axios'
import { createPinia, setActivePinia } from 'pinia'
import { nextTick, reactive } from 'vue'
import {
  collectText,
  compileSfcComponent,
  dataUrl,
  findAll,
  mountHeadless,
  typeScriptModuleUrl,
} from '../helpers/test-runtime.mjs'

// 沿用共享内存编译夹具，只替换导入地址，测试执行真实请求和状态模块。
async function moduleUrl(path, replacements = {}) {
  const mapped = {}
  for (const dependency of ['axios', 'vue', 'pinia']) {
    mapped[`from '${dependency}'`] = `from '${import.meta.resolve(dependency)}'`
  }
  for (const [dependency, url] of Object.entries(replacements)) {
    mapped[`from '${dependency}'`] = `from '${url}'`
  }
  return typeScriptModuleUrl(new URL(path, import.meta.url), mapped)
}

const apiUrl = await moduleUrl('../../src/api/index.ts')
const authUrl = await moduleUrl('../../src/api/auth.ts', { './index': apiUrl })
const userUrl = await moduleUrl('../../src/stores/useUserStore.ts', {
  '../api/auth': authUrl,
  '../api/index': apiUrl,
  '../utils/localProfileCover': await moduleUrl('../../src/utils/localProfileCover.ts'),
  '../utils/profileCoverHint': await moduleUrl('../../src/utils/profileCoverHint.ts'),
  '../utils/rememberedAccount': await moduleUrl('../../src/utils/rememberedAccount.ts'),
})
const growthApiUrl = await moduleUrl('../../src/api/growth.ts', { './index': apiUrl })
const growthStoreUrl = await moduleUrl('../../src/stores/useUserGrowthStore.ts', {
  '../api': apiUrl,
  '../api/growth': growthApiUrl,
  './useUserStore': userUrl,
})
const { apiClient, ApiError, setUnauthorizedHandler } = await import(apiUrl)
const { useUserStore } = await import(userUrl)
const { decodeGrowthSummary } = await import(growthApiUrl)
const { useUserGrowthStore } = await import(growthStoreUrl)
const storage = new Map()
const ownedStores = []
const profile = {
  id: '42',
  username: 'fixture',
  nickname: '成长验收',
  avatar: null,
  role: 'USER',
  passwordChangeRequired: false,
  experience: '10',
  level: 1,
  coins: '1',
}
const summary = {
  userId: '42',
  experience: '10',
  coins: '1',
  level: 1,
  maxLevel: 6,
  maxLevelReached: false,
  levelStartExperience: '0',
  nextLevelExperience: '30',
  experienceToNextLevel: '20',
  progressPercent: 33,
  rewardDate: '2026-10-27',
  rewardTimeZone: 'Asia/Shanghai',
  dailyLoginRewardClaimed: true,
  dailyLoginExperience: 10,
  dailyLoginCoins: 1,
  observedAt: '2026-10-27T15:59:59Z',
  nextRewardAt: '2026-10-27T16:00:00Z',
  ruleVersion: 'LOGIN_365_V1',
}

function response(config, data = summary) {
  return {
    config,
    status: 200,
    statusText: 'OK',
    headers: {},
    data: { code: 0, message: '操作成功', data },
  }
}

function growthStore() {
  const store = useUserGrowthStore()
  ownedStores.push(store)
  return store
}

const hadOwnLocalStorage = Object.prototype.hasOwnProperty.call(globalThis, 'localStorage')
const previousLocalStorage = hadOwnLocalStorage
  ? Object.getOwnPropertyDescriptor(globalThis, 'localStorage')
  : undefined

beforeEach(() => {
  setActivePinia(createPinia())
  storage.clear()
  Object.defineProperty(globalThis, 'localStorage', {
    value: {
      getItem: (key) => storage.get(key) ?? null,
      setItem: (key, value) => storage.set(key, value),
      removeItem: (key) => storage.delete(key),
    },
    configurable: true,
    writable: true,
    enumerable: true,
  })
  apiClient.defaults.adapter = async (config) => response(config)
  setUnauthorizedHandler((token) => useUserStore().expireSession(token))
})

afterEach(() => {
  for (const store of ownedStores.splice(0)) store.$dispose()
  delete globalThis.document
})

after(() => {
  if (hadOwnLocalStorage && previousLocalStorage) {
    Object.defineProperty(globalThis, 'localStorage', previousLocalStorage)
  } else {
    delete globalThis.localStorage
  }
})

test('未确认身份不请求成长数据，也不读取本地伪造的奖励状态', async () => {
  storage.set('polyhouse_growth', JSON.stringify({ dailyLoginRewardClaimed: true }))
  let calls = 0
  apiClient.defaults.adapter = async (config) => {
    calls += 1
    return response(config)
  }
  const store = growthStore()
  await store.refresh()
  assert.equal(store.summary, null)
  assert.equal(calls, 0)
})

test('成长 GET 只发送 Bearer，重复刷新不持久化到账标志', async () => {
  const user = useUserStore()
  user.setSession('fixture-credential', profile)
  let calls = 0
  apiClient.defaults.adapter = async (config) => {
    calls += 1
    assert.equal(config.method, 'get')
    assert.equal(config.url, '/auth/growth')
    assert.equal(config.headers.get('Authorization'), 'Bearer fixture-credential')
    assert.equal(config.data, undefined)
    assert.equal(config.params, undefined)
    return response(config)
  }
  const store = growthStore()
  await store.refresh()
  await store.refresh()
  assert.equal(calls, 2)
  assert.equal(store.summary.dailyLoginRewardClaimed, true)
  assert.equal(store.summary.progressPercent, 33)
  assert.equal(storage.size, 2)
  assert.ok(!storage.get('polyhouse_user').includes('dailyLoginRewardClaimed'))
})

test('并发成长查询复用一次请求', async () => {
  useUserStore().setSession('fixture-credential', profile)
  let finish
  let calls = 0
  apiClient.defaults.adapter = (config) => {
    calls += 1
    return new Promise((resolve) => {
      finish = () => resolve(response(config))
    })
  }
  const store = growthStore()
  const first = store.refresh()
  const second = store.refresh()
  assert.equal(calls, 1)
  finish()
  await Promise.all([first, second])
  assert.equal(store.summary.experience, '10')
})

test('满级及超大余额精度不丢失，满级没有下一级门槛', () => {
  const value = decodeGrowthSummary({
    ...summary,
    experience: '9223372036854775807',
    coins: '9223372036854775807',
    level: 6,
    maxLevelReached: true,
    levelStartExperience: '3650',
    nextLevelExperience: null,
    experienceToNextLevel: '0',
    progressPercent: 100,
  })
  assert.equal(value.experience, '9223372036854775807')
  assert.equal(value.nextLevelExperience, null)
  assert.equal(value.progressPercent, 100)
})

test('门槛由服务端定义，客户端不内置另一份升级曲线', () => {
  const changed = decodeGrowthSummary({
    ...summary,
    nextLevelExperience: '50',
    experienceToNextLevel: '40',
    progressPercent: 20,
    ruleVersion: 'future-rule',
  })
  assert.equal(changed.nextLevelExperience, '50')
  assert.equal(changed.progressPercent, 20)
  assert.equal(
    decodeGrowthSummary({ ...summary, dailyLoginRewardClaimed: false }).dailyLoginRewardClaimed,
    false,
  )
})

test('拒绝不一致的门槛、进度、大整数类型、时间和到账标志，不从缺失数据猜测已领取', () => {
  for (const patch of [
    { experience: 10 },
    { coins: -1 },
    { progressPercent: 100 },
    { experienceToNextLevel: '19' },
    { maxLevelReached: true },
    { nextLevelExperience: null },
    { dailyLoginRewardClaimed: 'true' },
    { dailyLoginRewardClaimed: undefined },
    { observedAt: 'invalid' },
    { nextRewardAt: summary.observedAt },
    { rewardTimeZone: 'not-a-zone' },
    { ruleVersion: '' },
  ]) {
    assert.throws(() => decodeGrowthSummary({ ...summary, ...patch }), ApiError)
  }
  const value = decodeGrowthSummary({ ...summary, passwordHash: 'private-detail', role: 'OWNER' })
  assert.equal(value.passwordHash, undefined)
  assert.equal(value.role, undefined)
})

test('成长查询网络失败不取消已确认登录，支持重试且不传播原始异常', async () => {
  const user = useUserStore()
  user.setSession('fixture-credential', profile)
  apiClient.defaults.adapter = async () => {
    throw new Error('private-network-details')
  }
  const store = growthStore()
  await store.refresh()
  assert.equal(user.isLoggedIn, true)
  assert.equal(store.status, 'error')
  assert.equal(store.summary, null)
  assert.ok(!store.errorMessage.includes('private-network-details'))
  apiClient.defaults.adapter = async (config) => response(config)
  await store.refresh()
  assert.equal(store.status, 'ready')
})

test('成长响应必须属于当前用户', async () => {
  const user = useUserStore()
  user.setSession('fixture-credential', profile)
  apiClient.defaults.adapter = async (config) => response(config, { ...summary, userId: '99' })
  const store = growthStore()
  await store.refresh()
  assert.equal(store.summary, null)
  assert.equal(store.status, 'error')
  assert.equal(user.isLoggedIn, true)
})

test('换号后旧成长响应不能影响新账号', async (t) => {
  for (const [label, failOld] of [
    ['旧成长成功响应', false],
    ['旧成长 401 响应', true],
  ]) {
    await t.test(label, async () => {
      setActivePinia(createPinia())
      storage.clear()
      const user = useUserStore()
      user.setSession('old-credential', profile)
      let finishOld
      apiClient.defaults.adapter = (config) => {
        if (config.headers.get('Authorization') === 'Bearer new-credential')
          return Promise.resolve(response(config, { ...summary, userId: '99' }))
        return new Promise((resolve, reject) => {
          finishOld = () =>
            failOld
              ? reject(
                  new AxiosError('private-failure', 'ERR_BAD_REQUEST', config, null, {
                    ...response(config),
                    status: 401,
                  }),
                )
              : resolve(response(config))
        })
      }
      const store = growthStore()
      const old = store.refresh()
      user.setSession('new-credential', { ...profile, id: '99', username: 'new_user' })
      assert.equal(store.summary, null)
      await nextTick()
      await store.refresh()
      finishOld()
      await old
      assert.equal(user.token, 'new-credential')
      assert.equal(store.summary.userId, '99')
    })
  }
})

test('成长401清理身份；403只展示查询失败', async () => {
  const user = useUserStore()
  user.setSession('fixture-credential', profile)
  let status = 403
  apiClient.defaults.adapter = async (config) => {
    throw new AxiosError('fixture', 'ERR_BAD_REQUEST', config, null, {
      ...response(config),
      status,
    })
  }
  const store = growthStore()
  await store.refresh()
  assert.equal(user.isLoggedIn, true)
  assert.equal(store.status, 'error')
  status = 401
  await store.refresh()
  await nextTick()
  assert.equal(user.isLoggedIn, false)
  assert.equal(store.summary, null)
})

test('服务端时间差驱动跨日刷新，即使浏览器日期错误也不提前或延迟一天', async (context) => {
  context.mock.timers.enable({ apis: ['setTimeout', 'Date'], now: Date.UTC(2040, 0, 1) })
  useUserStore().setSession('fixture-credential', profile)
  let calls = 0
  apiClient.defaults.adapter = async (config) => {
    calls += 1
    return response(
      config,
      calls === 1
        ? summary
        : {
            ...summary,
            rewardDate: '2026-10-28',
            observedAt: '2026-10-27T16:00:00Z',
            nextRewardAt: '2026-10-28T16:00:00Z',
          },
    )
  }
  const store = growthStore()
  await store.refresh()
  context.mock.timers.tick(999)
  assert.equal(calls, 1)
  context.mock.timers.tick(1)
  await store.refresh()
  assert.equal(calls, 2)
  assert.equal(store.summary.rewardDate, '2026-10-28')
})

test('页面隐藏时跨日不主动发出活跃请求，再次可见后可刷新', async (context) => {
  context.mock.timers.enable({ apis: ['setTimeout'] })
  globalThis.document = { visibilityState: 'hidden' }
  useUserStore().setSession('fixture-credential', profile)
  let calls = 0
  apiClient.defaults.adapter = async (config) => {
    calls += 1
    return response(config)
  }
  const store = growthStore()
  await store.refresh()
  context.mock.timers.tick(1000)
  assert.equal(calls, 1)
  assert.equal(store.summary, null)
  globalThis.document.visibilityState = 'visible'
  await store.refresh()
  assert.equal(calls, 2)
})

test('首次改密账号不发送成长请求，明确恢复该状态时立即隐藏旧快照', async () => {
  const user = useUserStore()
  user.setSession('initial-credential', { ...profile, passwordChangeRequired: true })
  let calls = 0
  apiClient.defaults.adapter = async (config) => { calls += 1; return response(config) }
  const store = growthStore()
  await store.refresh()
  assert.equal(calls, 0)
  assert.equal(store.summary, null)
  user.setSession('normal-credential', profile)
  await nextTick()
  await store.refresh()
  assert.equal(calls, 1)
  user.requirePasswordChange('normal-credential')
  assert.equal(store.summary, null)
  await nextTick()
  assert.equal(store.status, 'idle')
})

test('退出后清理成长快照与跨日定时任务', async (context) => {
  context.mock.timers.enable({ apis: ['setTimeout'] })
  const user = useUserStore()
  user.setSession('fixture-credential', profile)
  let calls = 0
  apiClient.defaults.adapter = async (config) => {
    calls += 1
    return response(config)
  }
  const store = growthStore()
  await store.refresh()
  user.clearSession()
  assert.equal(store.summary, null)
  await nextTick()
  context.mock.timers.tick(1000)
  assert.equal(calls, 1)
  assert.equal(store.status, 'idle')
})

test('同账号同日刷新保留快照静默更新，异常分类处理且跨零点滞后唤醒仍严格清零', async (t) => {
  await t.test('同账号同日再次刷新在途保留 summary、refreshing 为 true，完成后无缝替换', async () => {
    setActivePinia(createPinia())
    storage.clear()
    const user = useUserStore()
    user.setSession('fixture-credential', profile)
    let calls = 0
    let resolveSecond
    apiClient.defaults.adapter = (config) => {
      calls += 1
      if (calls === 1) return Promise.resolve(response(config, { ...summary, experience: '10' }))
      return new Promise((resolve) => {
        resolveSecond = () =>
          resolve(
            response(config, {
              ...summary,
              experience: '20',
              experienceToNextLevel: '10',
              progressPercent: 66,
            }),
          )
      })
    }
    const store = growthStore()
    await store.refresh()
    assert.equal(store.summary?.experience, '10')
    assert.equal(store.refreshing, false)

    const second = store.refresh()
    assert.equal(calls, 2)
    assert.equal(store.refreshing, true)
    assert.equal(store.status, 'ready')
    assert.equal(store.summary?.experience, '10', '同账号同日刷新在途绝不能清空现有快照')

    resolveSecond()
    await second
    assert.equal(store.refreshing, false)
    assert.equal(store.summary?.experience, '20')
    assert.equal(store.summary?.progressPercent, 66)
  })

  await t.test('已有同日快照时后台刷新：网络抖动保留快照给轻提示，403/502/401 严格清零', async (st) => {
    const cases = [
      {
        name: '临时网络故障保留同日快照并提示，重试成功后清除错误',
        fail: (config) => new AxiosError('transient-down', 'ERR_NETWORK', config),
        expectKeepSnapshot: true,
        expectLoggedIn: true,
      },
      {
        name: '403 拒绝访问立即清零旧快照并置 error',
        fail: (config) =>
          new AxiosError('forbidden', 'ERR_BAD_REQUEST', config, null, {
            ...response(config),
            status: 403,
          }),
        expectKeepSnapshot: false,
        expectLoggedIn: true,
      },
      {
        name: '502 身份不匹配立即清零旧快照并置 error',
        fail: null,
        mismatchResponse: true,
        expectKeepSnapshot: false,
        expectLoggedIn: true,
      },
      {
        name: '401 会话失效立即退出并清零快照',
        fail: (config) =>
          new AxiosError('expired', 'ERR_BAD_REQUEST', config, null, {
            ...response(config),
            status: 401,
          }),
        expectKeepSnapshot: false,
        expectLoggedIn: false,
      },
    ]

    for (const item of cases) {
      await st.test(item.name, async () => {
        setActivePinia(createPinia())
        storage.clear()
        const user = useUserStore()
        user.setSession('fixture-credential', profile)
        let phase = 1
        apiClient.defaults.adapter = async (config) => {
          if (phase === 1) return response(config)
          if (phase === 2) {
            if (item.mismatchResponse) return response(config, { ...summary, userId: '999' })
            throw item.fail(config)
          }
          return response(config, {
            ...summary,
            experience: '25',
            experienceToNextLevel: '5',
            progressPercent: 83,
          })
        }
        const store = growthStore()
        await store.refresh()
        assert.equal(store.summary?.experience, '10')

        phase = 2
        await store.refresh()
        await nextTick()
        assert.equal(store.refreshing, false)
        assert.equal(user.isLoggedIn, item.expectLoggedIn)
        if (item.expectKeepSnapshot) {
          assert.equal(store.summary?.experience, '10')
          assert.equal(store.status, 'ready')
          assert.ok(store.errorMessage.length > 0)
          phase = 3
          await store.refresh()
          assert.equal(store.errorMessage, '')
          assert.equal(store.summary?.experience, '25')
        } else {
          assert.equal(store.summary, null)
          if (item.expectLoggedIn) assert.equal(store.status, 'error')
        }
      })
    }
  })

  await t.test('跨零点休眠唤醒（定时器未先触发）直接刷新仍严格清零昨日快照', async (st) => {
    let now = 1_764_000_000_000
    st.mock.method(Date, 'now', () => now)
    setActivePinia(createPinia())
    storage.clear()
    const user = useUserStore()
    user.setSession('fixture-credential', profile)
    let calls = 0
    let resolveNextDay
    apiClient.defaults.adapter = (config) => {
      calls += 1
      if (calls === 1) {
        return Promise.resolve(
          response(config, {
            ...summary,
            observedAt: '2026-10-27T15:59:59Z',
            nextRewardAt: '2026-10-27T16:00:00Z',
          }),
        )
      }
      return new Promise((resolve) => {
        resolveNextDay = () =>
          resolve(
            response(config, {
              ...summary,
              rewardDate: '2026-10-28',
              observedAt: '2026-10-27T16:00:01Z',
              nextRewardAt: '2026-10-28T16:00:00Z',
            }),
          )
      })
    }
    const store = growthStore()
    await store.refresh()
    assert.equal(store.summary?.rewardDate, '2026-10-27')

    // 模拟设备休眠跨越服务端 1000ms 零点边界，setTimeout 尚未回调前触发 refresh。
    now += 1000
    const nextRefresh = store.refresh()
    assert.equal(store.summary, null, '跨过服务端零点边界后绝不可继续显示昨日快照')
    assert.equal(store.status, 'loading')

    resolveNextDay()
    await nextRefresh
    assert.equal(store.summary?.rewardDate, '2026-10-28')
    assert.equal(store.status, 'ready')
  })

  await t.test('同日静默刷新遇网络抖动保留快照后，仍重建跨零点定时器并在到期后自动清零刷新', async (st) => {
    let now = Date.parse('2026-10-27T15:59:55Z')
    st.mock.method(Date, 'now', () => now)
    let scheduledFn = null
    let scheduledDelay = -1
    const origSetTimeout = globalThis.setTimeout
    const origClearTimeout = globalThis.clearTimeout
    st.after(() => {
      globalThis.setTimeout = origSetTimeout
      globalThis.clearTimeout = origClearTimeout
    })
    globalThis.setTimeout = (fn, delay) => {
      scheduledFn = fn
      scheduledDelay = delay
      return 999
    }
    globalThis.clearTimeout = () => {
      scheduledFn = null
    }

    setActivePinia(createPinia())
    storage.clear()
    const user = useUserStore()
    user.setSession('fixture-credential', profile)
    let calls = 0
    apiClient.defaults.adapter = async (config) => {
      calls += 1
      if (calls === 1) {
        return response(config, {
          ...summary,
          observedAt: '2026-10-27T15:59:55Z',
          nextRewardAt: '2026-10-27T16:00:00Z',
        })
      }
      if (calls === 2) {
        throw new AxiosError('transient-down', 'ERR_NETWORK', config)
      }
      return response(config, {
        ...summary,
        rewardDate: '2026-10-28',
        observedAt: '2026-10-27T16:00:01Z',
        nextRewardAt: '2026-10-28T16:00:00Z',
      })
    }
    const store = growthStore()
    await store.refresh()
    assert.equal(store.summary?.rewardDate, '2026-10-27')
    assert.equal(scheduledDelay, 5000)

    // 2 秒后发生一次网络抖动，保留同日旧快照的同时必须重建剩余 3000ms 的跨零点定时器。
    now += 2000
    await store.refresh()
    assert.equal(store.summary?.rewardDate, '2026-10-27')
    assert.ok(typeof scheduledFn === 'function', '网络失败保留旧快照时不得丢失跨零点定时器')
    assert.equal(scheduledDelay, 3000)

    // 跨过零点触发定时器后，旧快照被清零并自动拉取次日状态。
    now += 3000
    const trigger = scheduledFn
    scheduledFn = null
    trigger()
    // 复用定时器已发起的在途 refresh() Promise，避免靠微任务计数赌时序。
    await store.refresh()
    assert.equal(calls, 3)
    assert.equal(store.summary?.rewardDate, '2026-10-28')
  })
})

test('UserGrowthPanel 在后台刷新期间零闪烁保持完整卡片并展示刷新按钮 loading，异常时显示轻提示', async (t) => {
  const uiStubUrl = dataUrl(`
    import { h } from '${import.meta.resolve('vue')}'
    export const ElButton = {
      name: 'ElButton',
      props: ['loading', 'disabled', 'text', 'size'],
      setup(props, { slots, attrs }) {
        return () =>
          h('button', {
            ...attrs,
            'data-loading': String(Boolean(props.loading)),
            disabled: Boolean(props.disabled),
          }, slots.default?.())
      },
    }
    export const ElIcon = {
      name: 'ElIcon',
      setup(_props, { slots }) {
        return () => h('i', { class: 'el-icon' }, slots.default?.())
      },
    }
    export const ElProgress = {
      name: 'ElProgress',
      props: ['percentage'],
      setup(props) {
        return () => h('div', { class: 'el-progress', 'data-pct': String(props.percentage) })
      },
    }
    export const Check = { setup: () => () => h('span', 'check') }
    export const Refresh = { setup: () => () => h('span', { class: 'refresh-icon' }, 'refresh') }
    export const Trophy = { setup: () => () => h('span', 'trophy') }
  `)
  const presentationUrl = await moduleUrl('../../src/utils/userPresentation.ts')
  const panelComp = await compileSfcComponent(
    new URL('../../src/components/UserGrowthPanel.vue', import.meta.url),
    'user-growth-panel-swr-test',
    {
      "from 'element-plus'": `from '${uiStubUrl}'`,
      "from '@element-plus/icons-vue'": `from '${uiStubUrl}'`,
      "from '../stores/useUserGrowthStore'": `from '${growthStoreUrl}'`,
      "from '../utils/userPresentation'": `from '${presentationUrl}'`,
    },
  )

  setActivePinia(createPinia())
  storage.clear()
  const user = useUserStore()
  user.setSession('fixture-credential', profile)
  let calls = 0
  let resolveSecond
  let failThird = false
  apiClient.defaults.adapter = (config) => {
    calls += 1
    if (calls === 1) return Promise.resolve(response(config))
    if (calls === 2) {
      return new Promise((resolve) => {
        resolveSecond = () =>
          resolve(
            response(config, {
              ...summary,
              experience: '20',
              experienceToNextLevel: '10',
              progressPercent: 66,
            }),
          )
      })
    }
    if (failThird) return Promise.reject(new AxiosError('network blip', 'ERR_NETWORK', config))
    return Promise.resolve(
      response(config, {
        ...summary,
        experience: '20',
        experienceToNextLevel: '10',
        progressPercent: 66,
      }),
    )
  }

  const store = growthStore()
  const { root } = mountHeadless(t, panelComp, {})
  await store.refresh()
  await nextTick()
  assert.ok(collectText(root).includes('每一天，都有一点新成长'))
  assert.ok(!collectText(root).includes('正在确认成长与奖励状态'))

  // 触发后台静默刷新：在途期间不回退到加载占位文案，刷新按钮显示 loading 且隐藏静态刷新图标避免双图标。
  const refreshPromise = store.refresh()
  await nextTick()
  const loadingText = collectText(root)
  assert.ok(loadingText.includes('每一天，都有一点新成长'))
  assert.ok(!loadingText.includes('正在确认成长与奖励状态'))
  const refreshButtons = findAll(
    root,
    (node) => node.tag === 'button' && String(node.props.class ?? '').includes('refresh-growth'),
  )
  assert.equal(refreshButtons.length, 1)
  assert.equal(refreshButtons[0].props['data-loading'], 'true')
  assert.equal(
    findAll(refreshButtons[0], (node) => String(node.props.class ?? '').includes('refresh-icon')).length,
    0,
  )

  resolveSecond()
  await refreshPromise
  await nextTick()
  assert.equal(refreshButtons[0].props['data-loading'], 'false')

  // 后台刷新偶发网络失败：保留成长卡片同时展示轻提示，不坍塌为错误空态。
  failThird = true
  await store.refresh()
  await nextTick()
  const errorText = collectText(root)
  assert.ok(errorText.includes('每一天，都有一点新成长'))
  assert.ok(errorText.includes('暂时无法连接服务'))
})

test('AccountView 已确认身份进页并发核对 /me 与成长刷新，未确认态不提前拉成长', async (t) => {
  const fixturesUrl = dataUrl(`
    let userStore
    let accountUiStore
    let growthStore
    let submissionsApi
    export const installStores = (u, ui, g, s) => {
      userStore = u
      accountUiStore = ui
      growthStore = g
      submissionsApi = s
    }
    export const useUserStore = () => userStore
    export const useAccountUiStore = () => accountUiStore
    export const useUserGrowthStore = () => growthStore
    export const useRoute = () => ({ query: {}, hash: '' })
    export const useRouter = () => ({ replace: async () => {} })
    const stub = { render: () => null }
    export const RouterLink = stub
    export const ElAlert = stub, ElButton = stub, ElIcon = stub
    export const ArrowLeft = stub, ArrowRight = stub, Check = stub, CopyDocument = stub, Crop = stub
    export const Document = stub, Lock = stub, Switch = stub, Refresh = stub, SwitchButton = stub
    export const TrendCharts = stub, User = stub
    export const starTide = { name: 'starTide', route: '/trend', title: '星潮', tag: '阅读' }
    export const toolRegistry = []
    export const formatAccountNumber = (v) => String(v ?? '0')
    export const userDisplayName = (u) => u?.nickname ?? u?.username ?? ''
    export const userRoleLabel = (r) => r
    export const accountSections = [{ key: 'growth', label: '成长' }]
    export const resolveAccountSection = () => 'growth'
    export const useProfileSubmissions = () => submissionsApi
    export const isCoverUrlDecoded = () => false
    export const isMobileCoverViewport = () => false
    export const officialCoverAssets = { window: { desktop: '', mobile: '' } }
    export const preloadCoverUrl = async () => true
    export const preloadOfficialCover = async () => true
    export const resolveCoverImageUrl = () => ''
    export const readCoverHint = () => null
    export const writeOfficialCoverHint = () => {}
    export const usesExternalLoginApi = () => false
    export const useServiceWakeStore = () => ({ isWaking: false, retryWake: async () => true })
    export const useServiceWakeReadyEpoch = () => ({ value: 0 })
    export default stub
  `)
  const accountComp = await compileSfcComponent(
    new URL('../../src/views/AccountView.vue', import.meta.url),
    'account-view-concurrent-test',
    {
      "from 'vue-router'": `from '${fixturesUrl}'`,
      "from 'element-plus'": `from '${fixturesUrl}'`,
      "from '@element-plus/icons-vue'": `from '${fixturesUrl}'`,
      "from '../components/ProfileCoverPicker.vue'": `from '${fixturesUrl}'`,
      "from '../components/UserAvatar.vue'": `from '${fixturesUrl}'`,
      "from '../components/AvatarUploadDialog.vue'": `from '${fixturesUrl}'`,
      "from '../components/ProfileSubmissionsPanel.vue'": `from '${fixturesUrl}'`,
      "from '../components/UserGrowthPanel.vue'": `from '${fixturesUrl}'`,
      "from '../config/starTide'": `from '${fixturesUrl}'`,
      "from '../config/toolRegistry'": `from '${fixturesUrl}'`,
      "from '../api/loginReadiness'": `from '${fixturesUrl}'`,
      "from '../stores/useAccountUiStore'": `from '${fixturesUrl}'`,
      "from '../stores/useServiceWakeStore'": `from '${fixturesUrl}'`,
      "from '../stores/useUserStore'": `from '${fixturesUrl}'`,
      "from '../stores/useUserGrowthStore'": `from '${fixturesUrl}'`,
      "from '../utils/userPresentation'": `from '${fixturesUrl}'`,
      "from '../utils/accountSections'": `from '${fixturesUrl}'`,
      "from '../utils/profileCoverAssets'": `from '${fixturesUrl}'`,
      "from '../utils/profileCoverHint'": `from '${fixturesUrl}'`,
      "from '../composables/useProfileSubmissions'": `from '${fixturesUrl}'`,
    },
  )
  const { installStores } = await import(fixturesUrl)

  await t.test('已登录普通会话进页时 /me 尚未返回即并发触发 growth.refresh()', async (st) => {
    let resolveMe
    let meCalls = 0
    let growthCalls = 0
    const userStore = reactive({
      token: 'tok-1',
      isLoggedIn: true,
      requiresPasswordChange: false,
      status: 'authenticated',
      user: { ...profile },
      restoreSession() {
        meCalls += 1
        return new Promise((resolve) => {
          resolveMe = resolve
        })
      },
    })
    const accountUi = reactive({ pending: '', openLogin() {}, logout() {}, openCancellation() {} })
    const growth = reactive({
      summary: { ...summary },
      refreshing: false,
      refresh: async () => {
        growthCalls += 1
      },
    })
    installStores(userStore, accountUi, growth, { load: async () => {} })
    mountHeadless(st, accountComp, {})
    await nextTick()
    assert.equal(meCalls, 1)
    assert.equal(growthCalls, 1, '已登录进页应与 /me 并发触发成长刷新，而非串行等待 /me 返回')
    resolveMe()
    await nextTick()
  })

  await t.test('尚未确认身份（checking）进页时不提前发成长请求，会话恢复交由成长 store 自动接管', async (st) => {
    let resolveMe
    let growthCalls = 0
    const userStore = reactive({
      token: 'tok-1',
      isLoggedIn: false,
      requiresPasswordChange: false,
      status: 'checking',
      user: null,
      restoreSession() {
        return new Promise((resolve) => {
          resolveMe = () => {
            userStore.user = { ...profile }
            userStore.status = 'authenticated'
            userStore.isLoggedIn = true
            resolve()
          }
        })
      },
    })
    const accountUi = reactive({ pending: '', openLogin() {}, logout() {}, openCancellation() {} })
    const growth = reactive({
      summary: null,
      refreshing: false,
      refresh: async () => {
        growthCalls += 1
      },
    })
    installStores(userStore, accountUi, growth, { load: async () => {} })
    mountHeadless(st, accountComp, {})
    await nextTick()
    assert.equal(growthCalls, 0, '身份未确认前绝不可提前发成长请求')
    resolveMe()
    await nextTick()
    await Promise.resolve()
    // checking -> authenticated 会推进 refreshSequence，避免与 useUserGrowthStore 自身 watch 重复发两次请求。
    assert.equal(growthCalls, 0)
  })
})
