import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import test from 'node:test'
import { createRenderer, h, nextTick, reactive } from 'vue'
import { compileScript, parse } from 'vue/compiler-sfc'
import { createPinia, setActivePinia } from 'pinia'
import ts from 'typescript'
import { dataUrl, patchGlobal, typeScriptModuleUrl } from '../helpers/test-runtime.mjs'

async function compileTs(path, replacements = {}) {
  const mapped = {}
  for (const dep of ['axios', 'vue', 'pinia']) {
    mapped[`from '${dep}'`] = `from '${import.meta.resolve(dep)}'`
  }
  for (const [from, to] of Object.entries(replacements)) {
    mapped[`from '${from}'`] = `from '${to}'`
  }
  return typeScriptModuleUrl(new URL(path, import.meta.url), mapped)
}

function deferred() {
  let resolve
  let reject
  const promise = new Promise((yes, no) => {
    resolve = yes
    reject = no
  })
  return { promise, resolve, reject }
}

async function flushMicrotasks() {
  for (let i = 0; i < 6; i += 1) {
    await nextTick()
    await Promise.resolve()
  }
}

function installLocalStorage(t, throwing = false) {
  const store = new Map()
  patchGlobal(t, 'localStorage', {
    getItem(key) {
      if (throwing) throw new Error('storage blocked')
      return store.get(key) ?? null
    },
    setItem(key, value) {
      if (throwing) throw new Error('quota exceeded')
      store.set(key, String(value))
    },
    removeItem(key) {
      if (throwing) throw new Error('storage blocked')
      store.delete(key)
    },
  })
  return store
}

function installFakeImage(t) {
  const requests = []
  const gates = new Map()
  class FakeImage {
    constructor() {
      this.decoding = ''
      this.complete = false
      this.naturalWidth = 0
      this.onload = null
      this.onerror = null
      this._src = ''
    }
    set src(url) {
      this._src = url
      requests.push(url)
      const gate = gates.get(url)
      if (!gate) {
        this.complete = true
        this.naturalWidth = 1200
        queueMicrotask(() => this.onload?.())
        return
      }
      gate.promise.then(
        (ok) => {
          if (ok) {
            this.complete = true
            this.naturalWidth = 1200
            this.onload?.()
          } else {
            this.onerror?.()
          }
        },
        () => this.onerror?.(),
      )
    }
    get src() {
      return this._src
    }
    decode() {
      return this.naturalWidth > 0 ? Promise.resolve() : Promise.reject(new Error('decode failed'))
    }
  }
  patchGlobal(t, 'Image', FakeImage)
  return {
    requests,
    hold(url) {
      const gate = deferred()
      gates.set(url, gate)
      return gate
    },
  }
}

const hintUrl = await compileTs('../../src/utils/profileCoverHint.ts')
const {
  readCoverHint,
  writeOfficialCoverHint,
  writeLocalCoverHint,
  clearCoverHint,
  isValidCoverKey,
} = await import(hintUrl)

const assetStubs = {
  '../assets/profile-window-panorama.webp': dataUrl("export default '/assets/window-panorama.webp'"),
  '../assets/profile-window-closeup.webp': dataUrl("export default '/assets/window-closeup.webp'"),
  '../assets/profile-astrolabe-panorama.webp': dataUrl("export default '/assets/astrolabe-panorama.webp'"),
  '../assets/profile-astrolabe-closeup.webp': dataUrl("export default '/assets/astrolabe-closeup.webp'"),
  '../assets/profile-koi-panorama.webp': dataUrl("export default '/assets/koi-panorama.webp'"),
  '../assets/profile-koi-closeup.webp': dataUrl("export default '/assets/koi-closeup.webp'"),
}
const assetsUrl = await compileTs('../../src/utils/profileCoverAssets.ts', assetStubs)
const {
  clearDecodedCoverCache,
  isCoverUrlDecoded,
  preloadCoverUrl,
  preloadOfficialCover,
  resolveCoverImageUrl,
} = await import(assetsUrl)

const apiUrl = await compileTs('../../src/api/index.ts')
const authUrl = await compileTs('../../src/api/auth.ts', { './index': apiUrl })
const rememberedUrl = await compileTs('../../src/utils/rememberedAccount.ts')
const localCoverUrl = await compileTs('../../src/utils/localProfileCover.ts')
const storeUrl = await compileTs('../../src/stores/useUserStore.ts', {
  '../api/auth': authUrl,
  '../api/index': apiUrl,
  '../utils/localProfileCover': localCoverUrl,
  '../utils/profileCoverHint': hintUrl,
  '../utils/rememberedAccount': rememberedUrl,
})
const { apiClient } = await import(apiUrl)
const { decodeUserProfile } = await import(authUrl)
const { useUserStore } = await import(storeUrl)

test('profileCoverHint 按 userId 严格隔离、白名单过滤、容量淘汰且异常时安全降级', async (t) => {
  await t.test('不同账号提示严格隔离，更新官方与本地标记互不覆盖，注销只清目标账号', () => {
    installLocalStorage(t)
    writeOfficialCoverHint('1001', 'koi')
    writeLocalCoverHint('1001', true)
    writeOfficialCoverHint('2002', 'astrolabe')

    assert.deepEqual(readCoverHint('1001'), { officialCover: 'koi', localCoverEnabled: true })
    assert.deepEqual(readCoverHint('2002'), { officialCover: 'astrolabe' })
    assert.equal(readCoverHint('3003'), null)

    clearCoverHint('1001')
    assert.equal(readCoverHint('1001'), null)
    assert.deepEqual(readCoverHint('2002'), { officialCover: 'astrolabe' })
  })

  await t.test('多账号轮换自动淘汰超过上限 8 条的最旧记录', () => {
    installLocalStorage(t)
    let now = 1_700_000_000_000
    t.mock.method(Date, 'now', () => (now += 100))
    for (let i = 1; i <= 10; i += 1) {
      writeOfficialCoverHint(String(i), i % 2 === 0 ? 'koi' : 'astrolabe')
    }
    assert.equal(readCoverHint('1'), null)
    assert.equal(readCoverHint('2'), null)
    assert.deepEqual(readCoverHint('3'), { officialCover: 'astrolabe' })
    assert.deepEqual(readCoverHint('10'), { officialCover: 'koi' })
  })

  for (const [label, rawValue, expected] of [
    ['损坏 JSON', '{not-json', null],
    ['非白名单官方卡面被篡改', JSON.stringify({ '1001': { officialCover: 'hacked', updatedAt: 1 } }), null],
    [
      '混合非法字段仅保留合法布尔项',
      JSON.stringify({ '1001': { officialCover: 'unknown', localCoverEnabled: true, updatedAt: 1 } }),
      { localCoverEnabled: true },
    ],
  ]) {
    await t.test(`异常存储容错：${label}`, () => {
      const store = installLocalStorage(t)
      store.set('polyhouse_profile_cover_hints_v1', rawValue)
      assert.deepEqual(readCoverHint('1001'), expected)
    })
  }

  await t.test('localStorage 不可用或抛错时静默退化，不中断页面流程', () => {
    installLocalStorage(t, true)
    assert.doesNotThrow(() => writeOfficialCoverHint('1001', 'koi'))
    assert.doesNotThrow(() => writeLocalCoverHint('1001', true))
    assert.doesNotThrow(() => clearCoverHint('1001'))
    assert.equal(readCoverHint('1001'), null)
    assert.equal(isValidCoverKey('astrolabe'), true)
    assert.equal(isValidCoverKey('invalid'), false)
  })
})

test('decodeUserProfile 与 useUserStore 向后兼容 equippedCover，注销同步清除本地提示', async (t) => {
  const base = {
    id: '42',
    username: 'alice',
    nickname: '小聚',
    avatar: null,
    role: 'USER',
    passwordChangeRequired: false,
    experience: '200',
    level: 3,
    coins: '10',
  }

  for (const [label, rawCover, expected] of [
    ['新后端返回 window', 'window', 'window'],
    ['新后端返回 astrolabe', 'astrolabe', 'astrolabe'],
    ['新后端返回 koi', 'koi', 'koi'],
    ['旧后端未返回字段', undefined, undefined],
    ['后端返回 null', null, undefined],
    ['未来未知卡面名安全忽略不报 502', 'future_cover', undefined],
  ]) {
    await t.test(`资料解码兼容：${label}`, () => {
      const input = rawCover === undefined ? base : { ...base, equippedCover: rawCover }
      const decoded = decodeUserProfile(input)
      assert.equal(decoded.equippedCover, expected)
    })
  }

  await t.test('登录与 /me 写入对应 userId 提示，退出保留但换号不串图，注销立即清除提示', async () => {
    installLocalStorage(t)
    setActivePinia(createPinia())
    const store = useUserStore()
    apiClient.defaults.adapter = async (config) => {
      if (config.url === '/auth/login') {
        return {
          config,
          status: 200,
          statusText: 'OK',
          headers: {},
          data: {
            code: 0,
            message: 'ok',
            data: {
              accessToken: 'tok-a',
              tokenType: 'Bearer',
              expiresAt: '2027-01-01T00:00:00Z',
              user: { ...base, id: '42', equippedCover: 'koi' },
            },
          },
        }
      }
      if (config.url === '/auth/me') {
        return {
          config,
          status: 200,
          statusText: 'OK',
          headers: {},
          data: {
            code: 0,
            message: 'ok',
            data: { ...base, id: '42', equippedCover: 'astrolabe' },
          },
        }
      }
      return {
        config,
        status: 200,
        statusText: 'OK',
        headers: {},
        data: { code: 0, message: 'ok', data: null },
      }
    }

    await store.login({ username: 'alice', password: 'password-123' })
    assert.deepEqual(readCoverHint('42'), { officialCover: 'koi' })

    // /api/auth/me 纠正为 astrolabe 后同步刷新本地视觉提示。
    await store.restoreSession()
    assert.deepEqual(readCoverHint('42'), { officialCover: 'astrolabe' })

    // 退出登录保留 42 的提示供回访，但新账号 99 绝不会读到 42 的提示。
    await store.logout()
    assert.deepEqual(readCoverHint('42'), { officialCover: 'astrolabe' })
    assert.equal(readCoverHint('99'), null)

    // 注销账号必须彻底清理该账号的本地提示。
    await store.login({ username: 'alice', password: 'password-123' })
    await store.deregister()
    assert.equal(readCoverHint('42'), null)
  })
})

test('profileCoverAssets 按视口断点精准选图、并发预加载去重且失败不误缓存', async (t) => {
  t.after(clearDecodedCoverCache)
  const fake = installFakeImage(t)

  assert.equal(resolveCoverImageUrl('koi', false), '/assets/koi-panorama.webp')
  assert.equal(resolveCoverImageUrl('koi', true), '/assets/koi-closeup.webp')

  const slow = fake.hold('/assets/koi-panorama.webp')
  const p1 = preloadOfficialCover('koi', false)
  const p2 = preloadOfficialCover('koi', false)
  assert.equal(fake.requests.length, 1)
  assert.equal(isCoverUrlDecoded('/assets/koi-panorama.webp'), false)

  slow.resolve(true)
  assert.deepEqual(await Promise.all([p1, p2]), [true, true])
  assert.equal(isCoverUrlDecoded('/assets/koi-panorama.webp'), true)

  // 失败图片不得进入已解码缓存。
  const broken = fake.hold('/assets/astrolabe-closeup.webp')
  const failPromise = preloadOfficialCover('astrolabe', true)
  broken.resolve(false)
  assert.equal(await failPromise, false)
  assert.equal(isCoverUrlDecoded('/assets/astrolabe-closeup.webp'), false)
})

test('AccountView 首帧与切换状态机：无默认图抢跑、回访秒出、本地图不闪底图、跨设备静默纠正与换号隔离', async (t) => {
  const accountFixturesUrl = dataUrl(`
    let userStore
    let accountUiStore
    let growthStore
    export const installAccountStores = (u, ui, g) => {
      userStore = u
      accountUiStore = ui
      growthStore = g
    }
    export const useUserStore = () => userStore
    export const useAccountUiStore = () => accountUiStore
    export const useUserGrowthStore = () => growthStore
    export const useRoute = () => ({ query: {}, hash: '' })
    export const useRouter = () => ({ replace: async () => {} })
    export const RouterLink = {}
    export const ElAlert = {}, ElButton = {}, ElIcon = {}
    export const ArrowLeft = {}, ArrowRight = {}, Check = {}, CopyDocument = {}, Crop = {}
    export const Document = {}, Lock = {}, Switch = {}, Refresh = {}, SwitchButton = {}
    export const TrendCharts = {}, User = {}
    export const starTide = { name: 'starTide', route: '/trend', title: '星潮', tag: '阅读' }
    export const toolRegistry = []
    export const formatAccountNumber = (v) => String(v ?? '0')
    export const userDisplayName = (u) => u?.nickname ?? u?.username ?? ''
    export const userRoleLabel = (r) => r
    export const accountSections = [{ key: 'growth', label: '成长' }]
    export const resolveAccountSection = () => 'growth'
    export const useProfileSubmissions = () => ({ load: async () => {}, error: { value: '' } })
    export const usesExternalLoginApi = () => false
    export const useServiceWakeStore = () => ({ isWaking: false, retryWake: async () => true })
    export const useServiceWakeReadyEpoch = () => ({ value: 0 })
    export default {}
  `)

  const { descriptor } = parse(
    await readFile(new URL('../../src/views/AccountView.vue', import.meta.url), 'utf8'),
  )
  const script = compileScript(descriptor, { id: 'account-view-instant-paint-test' }).content
  let transpiled = ts.transpileModule(script, {
    compilerOptions: { module: ts.ModuleKind.ESNext, target: ts.ScriptTarget.ES2022 },
  }).outputText
  for (const [from, to] of Object.entries({
    "from 'vue'": `from '${import.meta.resolve('vue')}'`,
    "from 'vue-router'": `from '${accountFixturesUrl}'`,
    "from 'element-plus'": `from '${accountFixturesUrl}'`,
    "from '@element-plus/icons-vue'": `from '${accountFixturesUrl}'`,
    "from '../components/ProfileCoverPicker.vue'": `from '${accountFixturesUrl}'`,
    "from '../components/UserAvatar.vue'": `from '${accountFixturesUrl}'`,
    "from '../components/AvatarUploadDialog.vue'": `from '${accountFixturesUrl}'`,
    "from '../components/ProfileSubmissionsPanel.vue'": `from '${accountFixturesUrl}'`,
    "from '../components/UserGrowthPanel.vue'": `from '${accountFixturesUrl}'`,
    "from '../config/starTide'": `from '${accountFixturesUrl}'`,
    "from '../config/toolRegistry'": `from '${accountFixturesUrl}'`,
    "from '../api/loginReadiness'": `from '${accountFixturesUrl}'`,
    "from '../stores/useAccountUiStore'": `from '${accountFixturesUrl}'`,
    "from '../stores/useServiceWakeStore'": `from '${accountFixturesUrl}'`,
    "from '../stores/useUserStore'": `from '${accountFixturesUrl}'`,
    "from '../stores/useUserGrowthStore'": `from '${accountFixturesUrl}'`,
    "from '../utils/userPresentation'": `from '${accountFixturesUrl}'`,
    "from '../utils/accountSections'": `from '${accountFixturesUrl}'`,
    "from '../composables/useProfileSubmissions'": `from '${accountFixturesUrl}'`,
    "from '../utils/profileCoverAssets'": `from '${assetsUrl}'`,
    "from '../utils/profileCoverHint'": `from '${hintUrl}'`,
  })) {
    transpiled = transpiled.replaceAll(from, to)
  }
  const { default: accountComponent } = await import(dataUrl(transpiled))
  const { installAccountStores } = await import(accountFixturesUrl)
  const renderer = createRenderer({
    createElement: () => ({}),
    createText: () => ({}),
    createComment: () => ({}),
    insert() {},
    remove() {},
    setText() {},
    setElementText() {},
    patchProp() {},
    parentNode: () => null,
    nextSibling: () => null,
  })

  function mountAccount(initialUser) {
    const userStore = reactive({
      token: 'tok-1',
      isLoggedIn: true,
      requiresPasswordChange: false,
      status: 'authenticated',
      user: initialUser,
      restoreSession: async () => {},
    })
    const accountUi = reactive({ pending: '', openLogin() {}, logout() {}, openCancellation() {} })
    const growth = reactive({ summary: null, refresh: async () => {} })
    installAccountStores(userStore, accountUi, growth)
    let exposed
    const wrapper = {
      ...accountComponent,
      setup(props, ctx) {
        exposed = accountComponent.setup(props, ctx)
        return () => null
      },
    }
    const app = renderer.createApp({ setup: () => () => h(wrapper) })
    app.mount({})
    return { userStore, exposed, unmount: () => app.unmount() }
  }

  await t.test('全新无缓存首访（兼容老后端）与弱网等待：绝不抢跑默认 window 图，解码就绪后直接淡入目标卡面', async (sub) => {
    installLocalStorage(sub)
    clearDecodedCoverCache()
    sub.after(clearDecodedCoverCache)
    const fake = installFakeImage(sub)
    const koiGate = fake.hold('/assets/koi-panorama.webp')

    const m = mountAccount({ id: '101', username: 'newcomer', role: 'USER', level: 3, coins: '0', experience: '200' })
    sub.after(m.unmount)

    // 初始无缓存且老后端未带 equippedCover：绝不加载 window 图，停留在过渡底板。
    assert.equal(m.exposed.renderedOfficialCover.value, null)
    assert.equal(m.exposed.coverLoading.value, true)
    assert.deepEqual(fake.requests, [])

    // ProfileCoverPicker 返回 koi，在弱网尚未解码完成前仍停在过渡底板，不闪默认图。
    m.exposed.applyOfficialCoverTarget('koi')
    await flushMicrotasks()
    assert.deepEqual(fake.requests, ['/assets/koi-panorama.webp'])
    assert.equal(m.exposed.renderedOfficialCover.value, null)
    assert.equal(m.exposed.coverLoading.value, true)

    // 目标卡面解码完成后直接呈现 koi。
    koiGate.resolve(true)
    await flushMicrotasks()
    assert.equal(m.exposed.renderedOfficialCover.value, 'koi')
    assert.equal(m.exposed.officialCoverReady.value, true)
    assert.equal(m.exposed.coverLoading.value, false)
  })

  await t.test('官方卡面回访命中已解码缓存时同步 0ms 秒出', async (sub) => {
    installLocalStorage(sub)
    clearDecodedCoverCache()
    sub.after(clearDecodedCoverCache)
    installFakeImage(sub)
    await preloadOfficialCover('astrolabe', false)

    const m = mountAccount({
      id: '102',
      username: 'returner',
      role: 'USER',
      level: 2,
      coins: '0',
      experience: '50',
      equippedCover: 'astrolabe',
    })
    sub.after(m.unmount)

    assert.equal(m.exposed.renderedOfficialCover.value, 'astrolabe')
    assert.equal(m.exposed.officialCoverReady.value, true)
    assert.equal(m.exposed.officialCoverInstant.value, true)
    assert.equal(m.exposed.coverLoading.value, false)
  })

  await t.test('本地自定义卡面（IndexedDB）首帧不先闪底层官方图，删除后自动恢复官方卡面', async (sub) => {
    installLocalStorage(sub)
    clearDecodedCoverCache()
    sub.after(clearDecodedCoverCache)
    const fake = installFakeImage(sub)
    writeOfficialCoverHint('103', 'astrolabe')
    writeLocalCoverHint('103', true)

    const localGate = fake.hold('blob:local-desktop')
    const m = mountAccount({
      id: '103',
      username: 'custom',
      role: 'OWNER',
      level: 1,
      coins: '0',
      experience: '0',
      equippedCover: 'astrolabe',
    })
    sub.after(m.unmount)

    // 等待 IndexedDB 确认期间，绝不加载或显示底层官方图。
    assert.equal(m.exposed.awaitingLocalCover.value, true)
    assert.equal(m.exposed.renderedOfficialCover.value, null)
    assert.deepEqual(fake.requests, [])

    m.exposed.handleLocalCoverChange({ desktop: 'blob:local-desktop', mobile: 'blob:local-mobile' })
    await flushMicrotasks()
    assert.deepEqual(fake.requests, ['blob:local-desktop'])
    assert.equal(m.exposed.renderedOfficialCover.value, null)

    localGate.resolve(true)
    await flushMicrotasks()
    assert.equal(m.exposed.localCoverReady.value, true)
    assert.equal(m.exposed.activeCoverAttr.value, 'local')

    // 若用户关闭或删除了本地图，则平滑恢复显示账号官方卡面 astrolabe。
    m.exposed.handleLocalCoverChange(null)
    await flushMicrotasks()
    assert.equal(m.exposed.renderedOfficialCover.value, 'astrolabe')
    assert.equal(m.exposed.officialCoverReady.value, true)
  })

  await t.test('跨设备换卡面或降级静默纠正：新图解码完成前保原图不闪底板，就绪后无缝切换', async (sub) => {
    installLocalStorage(sub)
    clearDecodedCoverCache()
    sub.after(clearDecodedCoverCache)
    const fake = installFakeImage(sub)
    await preloadOfficialCover('astrolabe', false)
    const windowGate = fake.hold('/assets/window-panorama.webp')

    const m = mountAccount({
      id: '104',
      username: 'demoted',
      role: 'INSIDER',
      level: 1,
      coins: '0',
      experience: '0',
      equippedCover: 'astrolabe',
    })
    sub.after(m.unmount)
    assert.equal(m.exposed.renderedOfficialCover.value, 'astrolabe')

    // 服务端 /me 返回降级后的 window：解码完成前保持原图不退回空白底板。
    m.userStore.user = { ...m.userStore.user, role: 'USER', equippedCover: 'window' }
    await flushMicrotasks()
    assert.equal(m.exposed.renderedOfficialCover.value, 'astrolabe')

    windowGate.resolve(true)
    await flushMicrotasks()
    assert.equal(m.exposed.renderedOfficialCover.value, 'window')
    assert.deepEqual(readCoverHint('104'), { officialCover: 'window' })
  })

  await t.test('换号切换时旧账号在途解码被作废，绝不串图到新账号', async (sub) => {
    installLocalStorage(sub)
    clearDecodedCoverCache()
    sub.after(clearDecodedCoverCache)
    const fake = installFakeImage(sub)
    const staleKoi = fake.hold('/assets/koi-panorama.webp')
    const nextAstrolabe = fake.hold('/assets/astrolabe-panorama.webp')

    const m = mountAccount({
      id: '201',
      username: 'user_a',
      role: 'OWNER',
      level: 1,
      coins: '0',
      experience: '0',
      equippedCover: 'koi',
    })
    sub.after(m.unmount)

    // A 号的 koi 尚未解码完成就切换成 B 号（astrolabe）。
    m.userStore.token = 'tok-2'
    m.userStore.user = {
      id: '202',
      username: 'user_b',
      role: 'OWNER',
      level: 1,
      coins: '0',
      experience: '0',
      equippedCover: 'astrolabe',
    }
    await flushMicrotasks()

    // 旧账号 A 的 koi 迟到完成，不得污染 B 号卡面。
    staleKoi.resolve(true)
    await flushMicrotasks()
    assert.equal(m.exposed.renderedOfficialCover.value, null)

    nextAstrolabe.resolve(true)
    await flushMicrotasks()
    assert.equal(m.exposed.renderedOfficialCover.value, 'astrolabe')
  })

  await t.test('本地 blob: URL 预热不写入全局静态图 decodedUrls 缓存，不挤出官方卡面', async (sub) => {
    installFakeImage(sub)
    clearDecodedCoverCache()
    sub.after(clearDecodedCoverCache)
    assert.equal(await preloadCoverUrl('/assets/koi-panorama.webp'), true)
    assert.equal(isCoverUrlDecoded('/assets/koi-panorama.webp'), true)
    assert.equal(await preloadCoverUrl('blob:https://example.test/local-1'), true)
    assert.equal(isCoverUrlDecoded('blob:https://example.test/local-1'), false)
  })
})
