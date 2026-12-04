import assert from 'node:assert/strict'
import test, { after, beforeEach } from 'node:test'
import { AxiosError } from 'axios'
import { createPinia, setActivePinia } from 'pinia'
import { typeScriptModuleUrl } from '../helpers/test-runtime.mjs'

// 复用跨模块共享的内存编译夹具；仅替换导入地址，不新增测试框架或构建配置。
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
const rememberedUrl = await moduleUrl('../../src/utils/rememberedAccount.ts')
const coverHintUrl = await moduleUrl('../../src/utils/profileCoverHint.ts')
const storeUrl = await moduleUrl('../../src/stores/useUserStore.ts', {
  '../api/auth': authUrl,
  '../api/index': apiUrl,
  '../utils/localProfileCover': await moduleUrl('../../src/utils/localProfileCover.ts'),
  '../utils/profileCoverHint': coverHintUrl,
  '../utils/rememberedAccount': rememberedUrl,
})
const { useUserStore } = await import(storeUrl)
const { useAccountUiStore } = await import(
  await moduleUrl('../../src/stores/useAccountUiStore.ts', {
    '../api': apiUrl,
    './useUserStore': storeUrl,
  })
)
const { userDisplayName, userRoleLabel, avatarInitial, formatAccountNumber } = await import(
  await moduleUrl('../../src/utils/userPresentation.ts')
)
const { AuthCommandError, login, getCurrentUser } = await import(authUrl)
const { ApiError, apiClient, apiRequest, setUnauthorizedHandler, setPasswordChangeRequiredHandler } = await import(apiUrl)
const { usesExternalLoginApi, waitForLoginService } = await import(
  await moduleUrl('../../src/api/loginReadiness.ts', { './index': apiUrl })
)
const { usernameError, passwordError, nicknameError } = await import(
  await moduleUrl('../../src/utils/authValidation.ts')
)
const storage = new Map()
const avatarPath = `/api/media/avatars/${'a'.repeat(32)}.jpg`
const profile = {
  id: '42',
  username: 'fixture',
  nickname: '测试',
  avatar: null,
  role: 'USER',
  passwordChangeRequired: false,
  experience: '9223372036854775807',
  level: 1,
  coins: '9223372036854775807',
}

function success(config, data = null) {
  return {
    config,
    data: { code: 0, message: '操作成功', data },
    status: 200,
    statusText: 'OK',
    headers: {},
  }
}

function statusFailure(config, status) {
  return new AxiosError('private-request-details', 'ERR_BAD_REQUEST', config, null, {
    ...success(config),
    status,
    data: { code: status * 100, message: 'private-response-details', data: null },
  })
}

function loginResult(accessToken = 'new-credential', user = profile) {
  return { accessToken, tokenType: 'Bearer', expiresAt: '2027-01-01T00:00:00Z', user }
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
  apiClient.defaults.adapter = async (config) => success(config)
  apiClient.defaults.baseURL = '/api'
  setUnauthorizedHandler((token) => useUserStore().expireSession(token))
  setPasswordChangeRequiredHandler((token) => useUserStore().requirePasswordChange(token))
})

after(() => {
  if (hadOwnLocalStorage && previousLocalStorage) {
    Object.defineProperty(globalThis, 'localStorage', previousLocalStorage)
  } else {
    delete globalThis.localStorage
  }
})

test('仅外部 API 启用登录探测，登录有独立超时且网络结果未知时只提交一次', async () => {
  assert.equal(usesExternalLoginApi(), false)
  apiClient.defaults.baseURL = 'https://api.example.invalid/api'
  assert.equal(usesExternalLoginApi(), true)
  const calls = []
  apiClient.defaults.adapter = async (config) => {
    calls.push([config.method, config.url, config.timeout])
    if (config.url === '/auth/login') throw new AxiosError('fixture-network-error', 'ECONNABORTED', config)
    return success(config, profile)
  }
  await assert.rejects(login({ username: 'fixture', password: 'fixture-password' }), {
    message: '本次登录未收到结果，请稍后重试',
  })
  await getCurrentUser('fixture-token')
  assert.deepEqual(calls, [['post', '/auth/login', 30_000], ['get', '/auth/me', 12_000]])
})

test('启动页和临时错误不会触发密码请求，只有匿名业务 401 表明登录服务已响应', async (t) => {
  t.mock.timers.enable({ apis: ['setTimeout'] })
  const replies = [
    [200, '<html>starting</html>'],
    [503, null],
    [401, { code: 40100 }],
  ]
  const probe = new AbortController()
  apiClient.defaults.adapter = async (config) => {
    assert.equal(config.method, 'get')
    assert.equal(config.url, '/auth/me')
    assert.equal(config.timeout, 6_000)
    assert.equal(config.headers.get('Authorization'), undefined)
    assert.equal(config.data, undefined)
    const [status, data] = replies.shift()
    return { ...success(config), status, data }
  }
  const waiting = waitForLoginService(probe.signal)
  for (const remaining of [2, 1]) {
    await new Promise(setImmediate)
    assert.equal(replies.length, remaining)
    t.mock.timers.tick(3_000)
  }
  await waiting
  assert.equal(replies.length, 0)
})

test('退出等待会取消后续探测，收到明确限流时也不轮询', async (t) => {
  t.mock.timers.enable({ apis: ['setTimeout'] })
  const probe = new AbortController()
  let count = 0
  apiClient.defaults.adapter = async (config) => {
    count += 1
    return { ...success(config), status: 503 }
  }
  const pending = assert.rejects(waitForLoginService(probe.signal), { name: 'AbortError' })
  await new Promise(setImmediate)
  probe.abort()
  await pending
  t.mock.timers.tick(3_000)
  assert.equal(count, 1)

  apiClient.defaults.adapter = async (config) => ({ ...success(config), status: 429 })
  await assert.rejects(waitForLoginService(new AbortController().signal), { status: 429 })
})

test('等待预算到期后停止，最后一次请求只能使用剩余预算', async (t) => {
  t.mock.timers.enable({ apis: ['setTimeout'] })
  let now = 0
  t.mock.method(performance, 'now', () => now)
  const timeouts = []
  apiClient.defaults.adapter = async (config) => {
    timeouts.push(config.timeout)
    now = timeouts.length === 1 ? 86_000 : 90_000
    return timeouts.length === 1
      ? { ...success(config), status: 503 }
      : { ...success(config), status: 401, data: { code: 40100 } }
  }
  const pending = assert.rejects(waitForLoginService(new AbortController().signal), {
    message: '等待服务启动超时，请稍后重试',
  })
  await new Promise(setImmediate)
  now = 89_000
  t.mock.timers.tick(3_000)
  await pending
  assert.deepEqual(timeouts, [6_000, 1_000])
})

test('网页登录按浏览器环境发送 PC 或 H5，触屏电脑仍使用 PC', async (t) => {
  const clients = [
    ['Mozilla/5.0 (Windows NT 10.0; Win64; x64) Chrome/140.0', 10, 'PC'],
    ['Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) Safari/605.1.15', 0, 'PC'],
    ['Mozilla/5.0 (iPhone; CPU iPhone OS 18_0) Mobile/15E148 Safari/604.1', 5, 'H5'],
    ['Mozilla/5.0 (Linux; Android 15) Chrome/140.0 Mobile Safari/537.36', 5, 'H5'],
    ['Mozilla/5.0 (Linux; Android 15) Chrome/140.0 Safari/537.36', 5, 'H5'],
    ['Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) Safari/605.1.15', 5, 'H5'],
    ['', 0, 'PC'],
  ]
  let navigator
  t.mock.getter(globalThis, 'navigator', () => navigator)
  const request = { username: 'fixture', password: 'fixture-password' }
  for (const [userAgent, maxTouchPoints, clientType] of clients) {
    navigator = { userAgent, maxTouchPoints }
    apiClient.defaults.adapter = async (config) => {
      assert.equal(config.url, '/auth/login')
      assert.deepEqual(JSON.parse(config.data), { ...request, clientType })
      return success(config, loginResult())
    }
    await login(request)
  }
})

test('ADMIN 和首次改密状态来自真实响应，缺少布尔状态的响应拒绝', async () => {
  const store = useUserStore()
  apiClient.defaults.adapter = async (config) => success(config, loginResult('initial-credential', { ...profile, role: 'ADMIN', passwordChangeRequired: true }))
  await store.login({ username: 'fixture', password: 'fixture-old' })
  assert.equal(store.requiresPasswordChange, true)
  assert.equal(userRoleLabel(store.user.role), '管理员')
  const missing = { ...profile }
  delete missing.passwordChangeRequired
  apiClient.defaults.adapter = async (config) => success(config, missing)
  await assert.rejects(getCurrentUser('fixture'), ApiError)
})

test('改密仅提交本人凭据，成功清理缓存和当前身份并提示重新登录', async () => {
  const store = useUserStore()
  store.setSession('fixture-credential', profile)
  let attempts = 0
  apiClient.defaults.adapter = async (config) => {
    attempts += 1
    assert.equal(config.url, '/auth/password/change')
    assert.equal(config.headers.Authorization, 'Bearer fixture-credential')
    assert.deepEqual(JSON.parse(config.data), { currentPassword: 'fixture-old', newPassword: 'fixture-new' })
    return success(config)
  }
  assert.equal(await store.changePassword({ currentPassword: 'fixture-old', newPassword: 'fixture-new' }), true)
  assert.equal(attempts, 1)
  assert.equal(store.token, '')
  assert.equal(store.user, null)
  assert.equal(storage.has('polyhouse_token'), false)
  assert.match(store.sessionMessage, /新密码重新登录/)
})

test('明确的首次改密拒绝保留会话，不允许头像或注销；普通 403 不假装失效', async () => {
  const store = useUserStore()
  store.setSession('fixture-credential', profile)
  apiClient.defaults.adapter = async (config) => {
    const failure = statusFailure(config, 403)
    failure.response.data.code = 40301
    throw failure
  }
  await assert.rejects(apiRequest({ url: '/protected' }, (value) => value, store.token), (error) => error.code === 40301)
  assert.equal(store.isLoggedIn, true)
  assert.equal(store.requiresPasswordChange, true)
  assert.equal(useAccountUiStore().canDeregister, false)
  await assert.rejects(store.uploadAvatar('Zml4dHVyZQ=='), (error) => error.code === 40301)
  store.setSession('new-credential', profile)
  store.requirePasswordChange('fixture-credential')
  assert.equal(store.requiresPasswordChange, false)
})

test('改密的旧成功和旧失败都不能清除新登录，网络故障只发送一次且保留身份', async () => {
  const store = useUserStore()
  for (const rejected of [false, true]) {
    store.setSession('old-credential', profile)
    let finish
    apiClient.defaults.adapter = (config) => new Promise((resolve, reject) => {
      finish = () => rejected ? reject(statusFailure(config, 401)) : resolve(success(config))
    })
    const pending = store.changePassword({ currentPassword: 'fixture-old', newPassword: 'fixture-new' })
    store.setSession('new-credential', { ...profile, id: '99' })
    finish()
    assert.equal(await pending, false)
    assert.equal(store.token, 'new-credential')
  }
  let attempts = 0
  apiClient.defaults.adapter = async () => { attempts += 1; throw new Error('private-network-error') }
  await assert.rejects(store.changePassword({ currentPassword: 'fixture-old', newPassword: 'fixture-new' }), ApiError)
  assert.equal(attempts, 1)
  assert.equal(store.isLoggedIn, true)
  assert.doesNotMatch(JSON.stringify([...storage]), /fixture-old|fixture-new/)
})

test('改密返回前其他标签页换号，不等待 storage 事件也不清除新会话', async () => {
  const store = useUserStore()
  store.setSession('old-credential', profile)
  let finish
  apiClient.defaults.adapter = (config) => config.url === '/auth/password/change'
    ? new Promise((resolve) => { finish = () => resolve(success(config)) })
    : Promise.resolve(success(config, { ...profile, id: '99' }))
  const pending = store.changePassword({ currentPassword: 'fixture-old', newPassword: 'fixture-new' })
  storage.set('polyhouse_token', 'other-tab-credential')
  finish()
  assert.equal(await pending, false)
  assert.equal(store.token, 'other-tab-credential')
  assert.equal(store.user.id, '99')
})

test('上传只发送小图、请求号和当前 Bearer，待审内容不提前发布', async () => {
  const store = useUserStore()
  store.setSession('fixture-credential', profile)
  let finishRestore
  apiClient.defaults.adapter = async (config) => {
    if (config.url === '/auth/me')
      return new Promise((resolve) => {
        finishRestore = () => resolve(success(config, profile))
      })
    assert.equal(config.url, '/auth/avatar/submissions')
    assert.equal(config.headers.Authorization, 'Bearer fixture-credential')
    assert.equal(JSON.parse(config.data).avatarBase64, 'Zml4dHVyZQ==')
    assert.deepEqual(Object.keys(JSON.parse(config.data)), ['avatarBase64', 'requestId'])
    return success(config, { id: '123', kind: 'AVATAR', requestId: JSON.parse(config.data).requestId, status: 'PENDING', remainingToday: 4 })
  }
  const restoring = store.restoreSession()
  await store.uploadAvatar('Zml4dHVyZQ==')
  finishRestore()
  await restoring
  assert.equal(store.user.avatar, null)
  assert.equal(store.user.experience, profile.experience)
})

test('换号后的旧上传结果不能修改新用户，错误或非法图片响应不覆盖原头像', async () => {
  const store = useUserStore()
  store.setSession('old-credential', profile)
  let finish
  apiClient.defaults.adapter = (config) =>
    new Promise((resolve) => {
      finish = () => resolve(success(config, { id: '123', kind: 'AVATAR', requestId: JSON.parse(config.data).requestId, status: 'PENDING', remainingToday: 4 }))
    })
  const pending = store.uploadAvatar('Zml4dHVyZQ==')
  store.setSession('new-credential', { ...profile, id: '99', avatar: null })
  finish()
  assert.equal(await pending, null)
  assert.equal(store.user.id, '99')
  assert.equal(store.user.avatar, null)
  for (const value of [
    { avatar: 'https://example.test/tracker', remainingToday: 4 },
    { avatar: avatarPath, remainingToday: 9 },
  ]) {
    apiClient.defaults.adapter = async (config) => success(config, value)
    await assert.rejects(store.uploadAvatar('Zml4dHVyZQ=='), ApiError)
    assert.equal(store.user.avatar, null)
  }
})

test('头像变更不会取消同一会话已经发出的退出意图', async () => {
  const store = useUserStore()
  store.setSession('fixture-credential', profile)
  let finishUpload
  let finishLogout
  apiClient.defaults.adapter = (config) =>
    new Promise((resolve) => {
      if (config.url === '/auth/avatar/submissions')
        finishUpload = () => resolve(success(config, { id: '123', kind: 'AVATAR', requestId: JSON.parse(config.data).requestId, status: 'PENDING', remainingToday: 4 }))
      else finishLogout = () => resolve(success(config))
    })
  const uploading = store.uploadAvatar('Zml4dHVyZQ==')
  const loggingOut = store.logout()
  finishUpload()
  await uploading
  finishLogout()
  await loggingOut
  assert.equal(store.token, '')
  assert.equal(store.user, null)
})

test('上传返回前另一标签已换号时，不等待存储事件也不能写回旧 Token', async () => {
  const store = useUserStore()
  store.setSession('old-credential', profile)
  let finishUpload
  apiClient.defaults.adapter = (config) => {
    if (config.url === '/auth/avatar/submissions')
      return new Promise((resolve) => {
        finishUpload = () => resolve(success(config, { id: '123', kind: 'AVATAR', requestId: JSON.parse(config.data).requestId, status: 'PENDING', remainingToday: 4 }))
      })
    return Promise.resolve(success(config, { ...profile, id: '99' }))
  }
  const pending = store.uploadAvatar('Zml4dHVyZQ==')
  storage.set('polyhouse_token', 'other-tab-credential')
  finishUpload()
  assert.equal(await pending, null)
  assert.equal(store.token, 'other-tab-credential')
  assert.equal(store.user.id, '99')
  assert.equal(storage.get('polyhouse_token'), 'other-tab-credential')
})

test('退出和账号注销分别调用对应接口，成功后清除内存与两个缓存键', async () => {
  for (const command of ['logout', 'deregister']) {
    const store = useUserStore()
    store.setSession('fixture-credential', profile)
    apiClient.defaults.adapter = async (config) => {
      assert.equal(config.baseURL, '/api')
      assert.equal(config.url, `/auth/${command}`)
      assert.equal(config.method, 'post')
      assert.deepEqual(JSON.parse(config.data), { token: 'fixture-credential' })
      return success(config)
    }
    await store[command]()
    assert.equal(store.token, '')
    assert.equal(store.user, null)
    assert.equal(storage.size, 0)
  }
})

test('网络失败保留账号和会话，不把账号注销显示为成功', async () => {
  const store = useUserStore()
  store.setSession('fixture-credential', profile)
  apiClient.defaults.adapter = async () => {
    throw new Error('private-request-details')
  }
  await assert.rejects(store.deregister(), (error) => {
    assert.ok(error instanceof AuthCommandError)
    assert.equal(error.sessionExpired, false)
    assert.ok(!error.message.includes('private-request-details'))
    return true
  })
  assert.equal(store.token, 'fixture-credential')
  assert.equal(storage.size, 2)
})

test('401 清除失效会话，同时保留失败结果避免冒充注销完成', async () => {
  const store = useUserStore()
  store.setSession('expired-credential', profile)
  apiClient.defaults.adapter = async (config) => {
    throw new AxiosError('fixture', 'ERR_BAD_REQUEST', config, null, {
      ...success(config),
      status: 401,
    })
  }
  await assert.rejects(
    store.deregister(),
    (error) => error instanceof AuthCommandError && error.sessionExpired,
  )
  assert.equal(store.token, '')
  assert.equal(storage.size, 0)
})

test('旧退出请求完成不能清除等待期间建立的新会话', async () => {
  const store = useUserStore()
  store.setSession('old-credential', profile)
  let resolveRequest
  apiClient.defaults.adapter = (config) =>
    new Promise((resolve) => {
      resolveRequest = () => resolve(success(config))
    })
  const pending = store.logout()
  store.setSession('new-credential', profile)
  resolveRequest()
  await pending
  assert.equal(store.token, 'new-credential')
  assert.equal(storage.get('polyhouse_token'), 'new-credential')
})

test('经验与硬币按字符串缓存，保留大整数精度且不改变普通用户身份', () => {
  const store = useUserStore()
  store.setSession('fixture-credential', profile)
  const cached = JSON.parse(storage.get('polyhouse_user'))
  assert.equal(cached.experience, '9223372036854775807')
  assert.equal(cached.coins, '9223372036854775807')
  assert.equal(cached.level, 1)
  assert.equal(cached.role, 'USER')
  assert.equal(store.user.experience, profile.experience)
})

test('缓存用户资料即使被伪造成屋主也不直接恢复登录，必须读取 /me', async () => {
  storage.set('polyhouse_token', 'cached-credential')
  storage.set('polyhouse_user', '{invalid-private-cache')
  const store = useUserStore()
  assert.equal(store.isLoggedIn, false)
  assert.equal(store.user, null)
  assert.equal(store.status, 'checking')
  apiClient.defaults.adapter = async (config) => {
    assert.equal(config.url, '/auth/me')
    assert.equal(config.headers.get('Authorization'), 'Bearer cached-credential')
    assert.equal(config.params, undefined)
    return success(config, { ...profile, privateEntityField: 'should-not-escape' })
  }
  await store.restoreSession()
  assert.equal(store.isLoggedIn, true)
  assert.equal(store.user.role, 'USER')
  assert.equal(store.user.privateEntityField, undefined)
})

test('登录明确使用 PC，不发送旧 Token，密码不进入缓存', async () => {
  const store = useUserStore()
  store.setSession('old-credential', profile)
  apiClient.defaults.adapter = async (config) => {
    assert.equal(config.headers.get('Authorization'), undefined)
    const request = JSON.parse(config.data)
    assert.equal(request.password, ' Fixture password ')
    assert.equal(config.url, '/auth/login')
    assert.equal(request.clientType, 'PC')
    return success(config, loginResult())
  }
  assert.equal(store.token, 'old-credential')
  assert.equal(await store.login({ username: 'fixture', password: ' Fixture password ' }), true)
  assert.equal(store.token, 'new-credential')
  assert.equal(
    [...storage.values()].some((value) => value.includes('Fixture password')),
    false,
  )
})

test('错误密码的 401 不清理另一有效会话，失败后允许立即重试', async () => {
  const store = useUserStore()
  store.setSession('valid-credential', profile)
  apiClient.defaults.adapter = async (config) => {
    throw statusFailure(config, 401)
  }
  for (let count = 0; count < 6; count += 1) {
    await assert.rejects(login({ username: 'fixture', password: 'wrong-password' }), (error) => {
      assert.ok(error instanceof ApiError)
      assert.match(error.message, /账号或密码错误/)
      assert.equal(error.config, undefined)
      assert.equal(error.response, undefined)
      assert.equal(error.cause, undefined)
      assert.ok(!JSON.stringify(error).includes('private-'))
      return true
    })
  }
  assert.equal(store.token, 'valid-credential')
  apiClient.defaults.adapter = async (config) => success(config, loginResult())
  await store.login({ username: 'fixture', password: 'correct-password' })
  assert.equal(store.isLoggedIn, true)
})

test('会话恢复遇到网络失败保留 Token，隐藏未经确认的资料并支持重试', async () => {
  storage.set('polyhouse_token', 'cached-credential')
  const store = useUserStore()
  apiClient.defaults.adapter = async () => {
    throw new Error('private-network-details')
  }
  await store.restoreSession()
  assert.equal(store.status, 'unavailable')
  assert.equal(store.isLoggedIn, false)
  assert.equal(storage.get('polyhouse_token'), 'cached-credential')
  assert.ok(!store.sessionMessage.includes('private-'))
  apiClient.defaults.adapter = async (config) => success(config, profile)
  await store.restoreSession()
  assert.equal(store.status, 'authenticated')
  assert.equal(store.sessionMessage, '')
})

test('403 不清理会话凭据，受保护请求的 401 才清理当前身份', async () => {
  const store = useUserStore()
  store.setSession('valid-credential', profile)
  apiClient.defaults.adapter = async (config) => {
    throw statusFailure(config, 403)
  }
  await assert.rejects(
    getCurrentUser(store.token),
    (error) => error.status === 403 && !error.sessionExpired,
  )
  assert.equal(store.isLoggedIn, true)
  await store.restoreSession()
  assert.equal(store.status, 'unavailable')
  assert.equal(store.token, 'valid-credential')
  apiClient.defaults.adapter = async (config) => {
    throw statusFailure(config, 401)
  }
  await store.restoreSession()
  assert.equal(store.token, '')
  assert.equal(store.status, 'anonymous')
  assert.equal(storage.size, 0)
  assert.match(store.sessionMessage, /失效/)
})

test('相同版本的并发恢复只发送一个请求', async () => {
  storage.set('polyhouse_token', 'cached-credential')
  const store = useUserStore()
  let finish
  let requests = 0
  apiClient.defaults.adapter = (config) => {
    requests += 1
    return new Promise((resolve) => {
      finish = () => resolve(success(config, profile))
    })
  }
  const first = store.restoreSession()
  const second = store.restoreSession()
  assert.equal(requests, 1)
  finish()
  await Promise.all([first, second])
  assert.equal(store.isLoggedIn, true)
})

test('旧恢复响应不能覆盖新登录', async (t) => {
  for (const [label, failure] of [
    ['旧恢复成功响应', false],
    ['旧恢复 401 响应', true],
  ]) {
    await t.test(label, async () => {
      setActivePinia(createPinia())
      storage.clear()
      storage.set('polyhouse_token', 'old-credential')
      const store = useUserStore()
      let finish
      apiClient.defaults.adapter = (config) =>
        new Promise((resolve, reject) => {
          finish = () =>
            failure ? reject(statusFailure(config, 401)) : resolve(success(config, profile))
        })
      const pending = store.restoreSession()
      store.setSession('new-credential', { ...profile, nickname: '新资料' })
      finish()
      await pending
      assert.equal(store.token, 'new-credential')
      assert.equal(store.user.nickname, '新资料')
      assert.equal(store.isLoggedIn, true)
    })
  }
})

test('两个登录乱序返回时只保留最后一次意图', async () => {
  const store = useUserStore()
  const completions = []
  apiClient.defaults.adapter = (config) =>
    new Promise((resolve) => {
      completions.push((token) => resolve(success(config, loginResult(token))))
    })
  const first = store.login({ username: 'first', password: 'fixture-password' })
  const second = store.login({ username: 'second', password: 'fixture-password' })
  completions[1]('second-credential')
  assert.equal(await second, true)
  completions[0]('first-credential')
  assert.equal(await first, false)
  assert.equal(store.token, 'second-credential')
})

test('相同 Token 重新建立资料时，旧退出响应也不能清除新版本', async () => {
  const store = useUserStore()
  store.setSession('shared-credential', profile)
  let finish
  apiClient.defaults.adapter = (config) =>
    new Promise((resolve) => {
      finish = () => resolve(success(config))
    })
  const pending = store.logout()
  store.setSession('shared-credential', { ...profile, nickname: '新版本' })
  finish()
  await pending
  assert.equal(store.user.nickname, '新版本')
})

test('另一标签页更新 Token 或退出时同步身份，忽略伪造的缓存资料', async () => {
  const store = useUserStore()
  store.setSession('old-credential', profile)
  storage.set('polyhouse_token', 'other-tab-credential')
  storage.set('polyhouse_user', JSON.stringify({ role: 'OWNER' }))
  apiClient.defaults.adapter = async (config) =>
    success(config, { ...profile, nickname: '最新资料' })
  await store.syncStoredSession()
  assert.equal(store.token, 'other-tab-credential')
  assert.equal(store.user.role, 'USER')
  storage.delete('polyhouse_token')
  await store.syncStoredSession()
  assert.equal(store.isLoggedIn, false)
  assert.equal(store.user, null)
})

test('旧退出响应到达时即使存储事件尚未处理，也不删除另一标签页新 Token', async () => {
  const store = useUserStore()
  store.setSession('old-credential', profile)
  let finish
  apiClient.defaults.adapter = (config) =>
    new Promise((resolve) => {
      finish = () => resolve(success(config))
    })
  const pending = store.logout()
  storage.set('polyhouse_token', 'other-tab-credential')
  finish()
  await pending
  assert.equal(storage.get('polyhouse_token'), 'other-tab-credential')
})

test('恢复响应到达前共享缓存已变化时，重新确认新 Token，不能写回旧资料', async () => {
  storage.set('polyhouse_token', 'old-credential')
  const store = useUserStore()
  let finish
  apiClient.defaults.adapter = (config) => {
    if (config.headers.get('Authorization') === 'Bearer other-tab-credential')
      return Promise.resolve(success(config, { ...profile, nickname: '另一页' }))
    return new Promise((resolve) => {
      finish = () => resolve(success(config, profile))
    })
  }
  const pending = store.restoreSession()
  storage.set('polyhouse_token', 'other-tab-credential')
  finish()
  await pending
  assert.equal(store.token, 'other-tab-credential')
  assert.equal(store.user.nickname, '另一页')
})

test('拒绝丢失精度的资料与畸形响应，不清除仍待确认的 Token', async () => {
  storage.set('polyhouse_token', 'cached-credential')
  const store = useUserStore()
  for (const invalid of [
    // 有意构造超出安全整数范围的经验值，验证客户端拒绝丢失精度的响应。
    { ...profile, experience: Number('9223372036854775807') },
    { ...profile, role: 'UNKNOWN_ROLE' },
    { ...profile, coins: '-1' },
    null,
  ]) {
    apiClient.defaults.adapter = async (config) => success(config, invalid)
    await store.restoreSession()
    assert.equal(store.isLoggedIn, false)
    assert.equal(store.status, 'unavailable')
    assert.equal(store.token, 'cached-credential')
  }
  apiClient.defaults.adapter = async (config) => ({
    ...success(config),
    data: '<html>private-response-details</html>',
  })
  await assert.rejects(
    apiRequest({ url: '/auth/me' }, (value) => value, store.token),
    (error) => error.status === 502 && !error.message.includes('private-'),
  )
})

test('HTTP 200 的业务失败也不能建立身份或被视为成功', async () => {
  const store = useUserStore()
  apiClient.defaults.adapter = async (config) => ({
    ...success(config),
    data: { code: 40900, message: 'private-details', data: null },
  })
  await assert.rejects(
    login({ username: 'fixture', password: 'fixture-password' }),
    (error) => error.status === 409,
  )
  assert.equal(store.isLoggedIn, false)
})

test('浏览器禁用存储时仍能在内存登录，且提供明确提示', async () => {
  globalThis.localStorage = {
    getItem() {
      throw new Error('private-storage-details')
    },
    setItem() {
      throw new Error('private-storage-details')
    },
    removeItem() {
      throw new Error('private-storage-details')
    },
  }
  const store = useUserStore()
  apiClient.defaults.adapter = async (config) => success(config, loginResult())
  await store.login({ username: 'fixture', password: 'fixture-password' })
  assert.equal(store.isLoggedIn, true)
  assert.match(store.storageMessage, /刷新/)
  assert.ok(!store.storageMessage.includes('private-'))
  store.clearSession()
  assert.equal(store.isLoggedIn, false)
})

test('缓存写入一半失败时清除当前会话片段，不留下刷新幽灵登录', () => {
  globalThis.localStorage.setItem = (key, value) => {
    if (key === 'polyhouse_user') throw new Error('quota')
    storage.set(key, value)
  }
  const store = useUserStore()
  store.setSession('fixture-credential', profile)
  assert.equal(store.isLoggedIn, true)
  assert.equal(storage.size, 0)
  assert.match(store.storageMessage, /保存登录状态/)
})

test('前端校验对齐账号白名单、昵称长度及 BCrypt 多字节边界，不裁剪密码', () => {
  assert.equal(usernameError('user_1'), null)
  for (const value of ['abc', 'a'.repeat(33), ' user', '用户账号', 'user\n'])
    assert.ok(usernameError(value))
  assert.equal(passwordError(' password '), null)
  assert.equal(passwordError('密'.repeat(24)), null)
  assert.ok(passwordError('密'.repeat(25)))
  assert.equal(passwordError('😀'.repeat(18)), null)
  assert.ok(passwordError('😀'.repeat(19)))
  assert.ok(passwordError(' '.repeat(8)))
  assert.ok(passwordError('short'))
  assert.equal(nicknameError('屋'.repeat(32)), null)
  assert.ok(nicknameError('屋'.repeat(33)))
  assert.ok(nicknameError('   '))
})

test('个人资料展示保留大整数和 emoji，并将角色与成长等级分开展示', () => {
  assert.equal(userDisplayName({ ...profile, nickname: '   ' }), 'fixture')
  assert.equal(userDisplayName(profile), '测试')
  assert.equal(avatarInitial('😀小屋'), '😀')
  assert.equal(avatarInitial(''), '屋')
  assert.equal(formatAccountNumber(profile.coins), '9,223,372,036,854,775,807')
  assert.equal(formatAccountNumber('0'), '0')
  assert.equal(userRoleLabel('USER'), '普通居民')
  assert.equal(userRoleLabel('INSIDER'), '特邀熟人')
  assert.equal(userRoleLabel('OWNER'), '聚妙屋屋主')
})

test('屋主不能普通注销，同一账号确认期间升权使旧确认失效，退出仍可用', async () => {
  const store = useUserStore()
  const ui = useAccountUiStore()
  store.setSession('fixture-credential', profile)
  ui.openCancellation()
  assert.equal(ui.cancellationVisible, true)
  store.setSession('fixture-credential', { ...profile, role: 'OWNER' })
  assert.equal(ui.cancellationVisible, false)
  assert.equal(ui.canDeregister, false)
  let calls = 0
  apiClient.defaults.adapter = async (config) => {
    calls += 1
    assert.equal(config.url, '/auth/logout')
    return success(config)
  }
  ui.openCancellation()
  assert.equal(ui.cancellationVisible, false)
  assert.match(ui.actionError, /屋主账号不能直接注销/)
  assert.equal(await ui.deregister('注销账号', true), false)
  assert.equal(calls, 0)
  assert.equal(await ui.logout(), true)
  assert.equal(calls, 1)
})

test('未确认身份不能打开注销确认，也不会发出注销请求', async () => {
  storage.set('polyhouse_token', 'cached-credential')
  const store = useUserStore()
  const ui = useAccountUiStore()
  let calls = 0
  apiClient.defaults.adapter = async (config) => {
    calls += 1
    return success(config)
  }
  ui.openCancellation()
  assert.equal(ui.authVisible, true)
  assert.equal(ui.cancellationVisible, false)
  assert.equal(await ui.deregister('注销账号', true), false)
  assert.equal(await ui.logout(), false)
  assert.equal(calls, 0)
  assert.equal(store.token, 'cached-credential')
})

test('注销必须打开确认、同意影响且输入完全一致的确认词，取消后旧确认作废', async () => {
  const store = useUserStore()
  store.setSession('fixture-credential', profile)
  const ui = useAccountUiStore()
  let calls = 0
  apiClient.defaults.adapter = async (config) => {
    calls += 1
    return success(config)
  }
  assert.equal(await ui.deregister('注销账号', true), false)
  ui.openCancellation()
  assert.equal(ui.cancellationUsername, profile.username)
  for (const [text, agreed] of [
    ['', true],
    ['注销', true],
    ['注销账号 ', true],
    ['注销账号', false],
  ]) {
    assert.equal(await ui.deregister(text, agreed), false)
  }
  ui.closeCancellation()
  assert.equal(ui.cancellationUsername, '')
  assert.equal(await ui.deregister('注销账号', true), false)
  assert.equal(calls, 0)
  assert.equal(store.isLoggedIn, true)
})

test('确认期间换号会关闭弹窗，不能用旧确认注销新身份', async () => {
  const store = useUserStore()
  store.setSession('old-credential', profile)
  const ui = useAccountUiStore()
  ui.openCancellation()
  store.setSession('new-credential', { ...profile, id: '99', username: 'another' })
  assert.equal(ui.cancellationVisible, false)
  assert.equal(ui.cancellationUsername, '')
  assert.equal(await ui.deregister('注销账号', true), false)
  assert.equal(store.user.id, '99')
})

test('注销提交期间跨入口阻止重复命令和关闭，成功后再显示确认反馈', async () => {
  const store = useUserStore()
  store.setSession('fixture-credential', profile)
  const ui = useAccountUiStore()
  ui.openCancellation()
  let finish
  let calls = 0
  apiClient.defaults.adapter = (config) => {
    calls += 1
    assert.equal(config.url, '/auth/deregister')
    assert.deepEqual(JSON.parse(config.data), { token: 'fixture-credential' })
    return new Promise((resolve) => {
      finish = () => resolve(success(config))
    })
  }
  const pending = ui.deregister('注销账号', true)
  assert.equal(ui.pending, 'deregister')
  assert.equal(await ui.deregister('注销账号', true), false)
  assert.equal(await ui.logout(), false)
  ui.closeCancellation()
  assert.equal(ui.cancellationVisible, true)
  assert.equal(ui.notice, '')
  finish()
  assert.equal(await pending, true)
  assert.equal(calls, 1)
  assert.equal(store.isLoggedIn, false)
  assert.equal(ui.cancellationVisible, false)
  assert.match(ui.notice, /账号已注销/)
})

test('注销网络失败保留身份与确认，不把未确认结果显示成成功', async () => {
  const store = useUserStore()
  store.setSession('fixture-credential', profile)
  const ui = useAccountUiStore()
  ui.openCancellation()
  apiClient.defaults.adapter = async () => {
    throw new Error('private-failure')
  }
  assert.equal(await ui.deregister('注销账号', true), false)
  assert.equal(store.isLoggedIn, true)
  assert.equal(ui.cancellationVisible, true)
  assert.equal(ui.notice, '')
  assert.ok(ui.actionError)
  assert.ok(!ui.actionError.includes('private-failure'))
  apiClient.defaults.adapter = async (config) => success(config)
  assert.equal(await ui.deregister('注销账号', true), true)
})

test('注销返回401只显示身份失效，不把注销命令冒充成功', async () => {
  const store = useUserStore()
  store.setSession('expired-credential', profile)
  const ui = useAccountUiStore()
  ui.openCancellation()
  apiClient.defaults.adapter = async (config) => {
    throw statusFailure(config, 401)
  }
  assert.equal(await ui.deregister('注销账号', true), false)
  assert.equal(store.isLoggedIn, false)
  assert.equal(ui.notice, '')
  assert.equal(ui.cancellationVisible, false)
  assert.match(store.sessionMessage, /失效/)
})

test('注销旧响应不影响等待期间建立的新身份', async (t) => {
  for (const [label, failure] of [
    ['注销成功旧响应', false],
    ['注销失败旧响应', true],
  ]) {
    await t.test(label, async () => {
      setActivePinia(createPinia())
      storage.clear()
      const store = useUserStore()
      store.setSession('old-credential', profile)
      const ui = useAccountUiStore()
      ui.openCancellation()
      let finish
      apiClient.defaults.adapter = (config) =>
        new Promise((resolve, reject) => {
          finish = () => (failure ? reject(statusFailure(config, 401)) : resolve(success(config)))
        })
      const pending = ui.deregister('注销账号', true)
      store.setSession('new-credential', { ...profile, id: '99', username: 'another' })
      finish()
      assert.equal(await pending, false)
      assert.equal(store.user.id, '99')
      assert.equal(store.isLoggedIn, true)
      assert.equal(ui.notice, '')
      assert.equal(ui.actionError, '')
      assert.equal(ui.cancellationVisible, false)
    })
  }
})

test('退出成功反馈可收起，新登录自动清除旧反馈', async () => {
  const store = useUserStore()
  store.setSession('fixture-credential', profile)
  const ui = useAccountUiStore()
  assert.equal(await ui.logout(), true)
  assert.match(ui.notice, /已退出登录/)
  ui.dismissNotice()
  assert.equal(ui.notice, '')
  store.setSession('another-credential', profile)
  await ui.logout()
  store.setSession('new-credential', profile)
  assert.equal(ui.notice, '')
})

test('退出网络失败保留资料并提供错误，不发成功反馈', async () => {
  const store = useUserStore()
  store.setSession('fixture-credential', profile)
  const ui = useAccountUiStore()
  apiClient.defaults.adapter = async () => {
    throw new Error('private-failure')
  }
  assert.equal(await ui.logout(), false)
  assert.equal(store.isLoggedIn, true)
  assert.equal(ui.notice, '')
  assert.ok(ui.actionError)
  assert.equal(ui.pending, null)
})
