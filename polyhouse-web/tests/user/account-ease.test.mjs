import assert from 'node:assert/strict'
import test from 'node:test'
import { createPinia, setActivePinia } from 'pinia'
import { patchGlobal, typeScriptModuleUrl } from '../helpers/test-runtime.mjs'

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

const rememberedUrl = await compile('../../src/utils/rememberedAccount.ts')
const coverHintUrl = await compile('../../src/utils/profileCoverHint.ts')
const validationUrl = await compile('../../src/utils/authValidation.ts')
const apiUrl = await compile('../../src/api/index.ts')
const authUrl = await compile('../../src/api/auth.ts', { './index': apiUrl })
const moderationUrl = await compile('../../src/api/profileModeration.ts', { './index': apiUrl })
const storeUrl = await compile('../../src/stores/useUserStore.ts', {
  '../api/auth': authUrl,
  '../api/index': apiUrl,
  '../utils/localProfileCover': await compile('../../src/utils/localProfileCover.ts'),
  '../utils/profileCoverHint': coverHintUrl,
  '../utils/rememberedAccount': rememberedUrl,
})

const {
  isRememberAccountEnabled,
  setRememberAccountPreference,
  readRememberedUsername,
  saveRememberedUsername,
  syncRememberedUsername,
  clearRememberedUsername,
} = await import(rememberedUrl)
const { customUsernameError, formatCooldownCountdown } = await import(validationUrl)
const { ApiError, apiClient } = await import(apiUrl)
const { getProfileStatus, getPublished } = await import(moderationUrl)
const { useUserStore } = await import(storeUrl)

function installStorage(t, throwing = false) {
  const map = new Map()
  patchGlobal(
    t,
    'localStorage',
    throwing
      ? {
          getItem() {
            throw new Error('blocked')
          },
          setItem() {
            throw new Error('blocked')
          },
          removeItem() {
            throw new Error('blocked')
          },
        }
      : {
          getItem: (k) => map.get(k) ?? null,
          setItem: (k, v) => map.set(k, String(v)),
          removeItem: (k) => map.delete(k),
        },
  )
  return map
}

test('记住上次登录账号：默认开启、仅存规范化账号名、关闭即清、异常存储安全降级', async (t) => {
  await t.test('默认开启且规范化为小写，绝不写入密码字段', (st) => {
    const map = installStorage(st)
    assert.equal(isRememberAccountEnabled(), true)
    saveRememberedUsername('Alice_2026')
    assert.equal(readRememberedUsername(), 'alice_2026')
    assert.deepEqual([...map.keys()], ['polyhouse_last_username'])
  })

  await t.test('取消勾选立即清理已保存账号，重新勾选不会复活旧值', (st) => {
    installStorage(st)
    saveRememberedUsername('alice_2026')
    setRememberAccountPreference(false)
    assert.equal(isRememberAccountEnabled(), false)
    assert.equal(readRememberedUsername(), '')
    syncRememberedUsername('bob_2026')
    assert.equal(readRememberedUsername(), '')
    setRememberAccountPreference(true)
    assert.equal(readRememberedUsername(), '')
  })

  await t.test('本地存储内容损坏或被禁用时安全降级为空', (st) => {
    const map = installStorage(st)
    map.set('polyhouse_last_username', 'bad name with spaces!')
    assert.equal(readRememberedUsername(), '')
    clearRememberedUsername()
    assert.equal(map.has('polyhouse_last_username'), false)

    installStorage(st, true)
    assert.equal(isRememberAccountEnabled(), true)
    assert.equal(readRememberedUsername(), '')
    saveRememberedUsername('alice_2026')
    setRememberAccountPreference(false)
    clearRememberedUsername()
  })
})

test('自定义登录账号前端校验与 30 天冷却倒计时表驱动检查', async (t) => {
  for (const [label, candidate, current, valid] of [
    ['合法小写自定义账号', 'alice_2026', 'ph000008', true],
    ['合法大写输入自动允许待转小写', 'Alice_2026', 'ph000008', true],
    ['不足 4 位拒绝', 'abc', 'ph000008', false],
    ['含非法连字符拒绝', 'alice-2026', 'ph000008', false],
    ['系统保留号段小写拒绝', 'ph000001', 'alice_old', false],
    ['系统保留号段大写拒绝', 'PH12345678', 'alice_old', false],
    ['与当前账号相同（忽略大小写）拒绝', 'PH000008', 'ph000008', false],
  ]) {
    await t.test(label, () => {
      const err = customUsernameError(candidate, current)
      assert.equal(err === null, valid)
    })
  }

  const baseNow = Date.parse('2026-12-03T12:00:00+08:00')
  for (const [label, until, pattern] of [
    ['跨天冷却显示天与小时', '2027-01-02T15:30:00', /30 天 3 小时.*2027-01-02 15:30/],
    ['不足一天显示小时与分钟', '2026-12-03T17:20:00', /5 小时 20 分钟/],
    ['不足一小时显示分钟', '2026-12-03T12:08:00', /8 分钟/],
    ['已过期返回空串', '2026-12-03T11:59:59', /^$/],
    ['空值返回空串', null, /^$/],
  ]) {
    await t.test(label, () => {
      assert.match(formatCooldownCountdown(until, baseNow), pattern)
    })
  }
})

test('/api/auth/me 同步改名后新账号，退出保留记住账号，注销自动清除', async (t) => {
  installStorage(t)
  setActivePinia(createPinia())
  const previousAdapter = apiClient.defaults.adapter
  t.after(() => {
    apiClient.defaults.adapter = previousAdapter
  })
  const renamedProfile = {
    id: '42',
    username: 'alice_2026',
    nickname: '小爱',
    avatar: null,
    role: 'USER',
    passwordChangeRequired: false,
    experience: '10',
    level: 1,
    coins: '5',
  }
  apiClient.defaults.adapter = async (config) => ({
    config,
    status: 200,
    statusText: 'OK',
    headers: {},
    data: {
      code: 0,
      message: 'ok',
      data: config.url === '/auth/me' ? renamedProfile : null,
    },
  })

  saveRememberedUsername('ph000008')
  const store = useUserStore()
  store.setSession('tok-1', { ...renamedProfile, username: 'ph000008' })
  await store.restoreSession()
  assert.equal(readRememberedUsername(), 'alice_2026')

  await store.logout()
  assert.equal(readRememberedUsername(), 'alice_2026', '普通退出应保留记住的账号名')

  store.setSession('tok-2', renamedProfile)
  await store.deregister()
  assert.equal(readRememberedUsername(), '', '账号注销必须自动清除记住的账号名')

  // 并发换号保护：注销请求在途期间切到新账号后，旧注销响应返回不得误删新账号的记住名。
  saveRememberedUsername('alice_2026')
  store.setSession('tok-old', renamedProfile)
  let resolveOldDeregister
  apiClient.defaults.adapter = (config) => {
    if (config.url === '/auth/deregister') {
      return new Promise((resolve) => {
        resolveOldDeregister = () =>
          resolve({ config, status: 200, statusText: 'OK', headers: {}, data: { code: 0, message: 'ok', data: null } })
      })
    }
    return Promise.resolve({
      config,
      status: 200,
      statusText: 'OK',
      headers: {},
      data: { code: 0, message: 'ok', data: renamedProfile },
    })
  }
  const deregistering = store.deregister()
  store.setSession('tok-new', { ...renamedProfile, id: '99', username: 'bob_new' })
  saveRememberedUsername('bob_new')
  resolveOldDeregister()
  await deregistering
  assert.equal(readRememberedUsername(), 'bob_new', '注销请求返回时若已换号，不得误清当前新账号的记住名')
})

test('资料申请状态解码支持改名额度与冷却截止时间，且公开清点列表拒绝 USERNAME', async (t) => {
  const previousAdapter = apiClient.defaults.adapter
  t.after(() => {
    apiClient.defaults.adapter = previousAdapter
  })
  apiClient.defaults.adapter = async (config) => ({
    config,
    status: 200,
    statusText: 'OK',
    headers: {},
    data: {
      code: 0,
      message: 'ok',
      data:
        config.url === '/auth/profile-submissions'
          ? {
              submissions: [],
              avatarRemainingToday: 5,
              nicknameRemainingToday: 2,
              usernameRemainingToday: 1,
              usernameCooldownUntil: '2027-01-02T12:00:00',
            }
          : {
              items: [
                {
                  userId: '2',
                  username: 'alice_2026',
                  kind: 'USERNAME',
                  value: 'alice_2026',
                  version: '1',
                  verified: true,
                  status: 1,
                  role: 'USER',
                },
              ],
              total: '1',
              page: 1,
              pageSize: 20,
            },
    },
  })

  const status = await getProfileStatus('fixture-token')
  assert.equal(status.usernameRemainingToday, 1)
  assert.equal(status.usernameCooldownUntil, '2027-01-02T12:00:00')

  await assert.rejects(getPublished(1, 'AVATAR', true, 'fixture-token'), ApiError)
})

test('getProfileStatus 向后兼容老后端缺省 username 字段，并拒绝非法值', async (t) => {
  const previousAdapter = apiClient.defaults.adapter
  t.after(() => {
    apiClient.defaults.adapter = previousAdapter
  })
  const cases = [
    {
      name: '老后端未返回 usernameRemainingToday 与 usernameCooldownUntil 时安全回退',
      payload: { submissions: [], avatarRemainingToday: 5, nicknameRemainingToday: 2 },
      expectError: false,
      expectedQuota: 0,
      expectedCooldown: null,
    },
    {
      name: '新后端返回非法负数 usernameRemainingToday 仍严格报 502',
      payload: {
        submissions: [],
        avatarRemainingToday: 5,
        nicknameRemainingToday: 2,
        usernameRemainingToday: -1,
        usernameCooldownUntil: null,
      },
      expectError: true,
    },
    {
      name: '新后端返回非法类型 usernameCooldownUntil 仍严格报 502',
      payload: {
        submissions: [],
        avatarRemainingToday: 5,
        nicknameRemainingToday: 2,
        usernameRemainingToday: 2,
        usernameCooldownUntil: 12345,
      },
      expectError: true,
    },
  ]

  for (const item of cases) {
    await t.test(item.name, async () => {
      apiClient.defaults.adapter = async (config) => ({
        config,
        status: 200,
        statusText: 'OK',
        headers: {},
        data: { code: 0, message: 'ok', data: item.payload },
      })
      if (item.expectError) {
        await assert.rejects(getProfileStatus('fixture-token'), ApiError)
      } else {
        const result = await getProfileStatus('fixture-token')
        assert.equal(result.usernameRemainingToday, item.expectedQuota)
        assert.equal(result.usernameCooldownUntil, item.expectedCooldown)
      }
    })
  }
})
