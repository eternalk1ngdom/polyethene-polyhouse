import assert from 'node:assert/strict'
import test from 'node:test'
import { createPinia, setActivePinia } from 'pinia'
import { patchGlobal, typeScriptModuleUrl } from '../helpers/test-runtime.mjs'

const vueUrl = import.meta.resolve('vue')
const piniaUrl = import.meta.resolve('pinia')
const themeUtilUrl = await typeScriptModuleUrl(new URL('../../src/utils/theme.ts', import.meta.url))
const themeStoreUrl = await typeScriptModuleUrl(
  new URL('../../src/stores/useThemeStore.ts', import.meta.url),
  {
    "'vue'": `'${vueUrl}'`,
    "'pinia'": `'${piniaUrl}'`,
    "'../utils/theme'": `'${themeUtilUrl}'`,
  },
)

const {
  THEME_STORAGE_KEY,
  applyThemeToDocument,
  detectSystemDark,
  nextThemePreference,
  parseThemePreference,
  readStoredThemePreference,
  resolveTheme,
  themeBriefSummary,
  themePreferenceLabel,
  writeStoredThemePreference,
} = await import(themeUtilUrl)

const { useThemeStore } = await import(themeStoreUrl)

test('主题偏好解析与生效主题计算覆盖全部合法及异常输入', async (t) => {
  const parseCases = [
    { name: '合法 system', input: 'system', expected: 'system' },
    { name: '合法 light', input: 'light', expected: 'light' },
    { name: '合法 dark', input: 'dark', expected: 'dark' },
    { name: '空值回退 system', input: null, expected: 'system' },
    { name: '未知字符串回退 system', input: 'sepia', expected: 'system' },
    { name: '非字符串回退 system', input: 42, expected: 'system' },
  ]
  for (const item of parseCases) {
    await t.test(`parseThemePreference: ${item.name}`, () => {
      assert.equal(parseThemePreference(item.input), item.expected)
    })
  }

  const resolveCases = [
    { name: '跟随系统 + 系统浅色', pref: 'system', sysDark: false, expected: 'light' },
    { name: '跟随系统 + 系统深色', pref: 'system', sysDark: true, expected: 'dark' },
    { name: '固定浅色覆盖系统深色', pref: 'light', sysDark: true, expected: 'light' },
    { name: '固定深色覆盖系统浅色', pref: 'dark', sysDark: false, expected: 'dark' },
  ]
  for (const item of resolveCases) {
    await t.test(`resolveTheme: ${item.name}`, () => {
      assert.equal(resolveTheme(item.pref, item.sysDark), item.expected)
    })
  }

  assert.equal(themePreferenceLabel('system'), '跟随系统')
  assert.equal(themePreferenceLabel('light'), '浅色模式')
  assert.equal(themePreferenceLabel('dark'), '深色模式')

  const cycleCases = [
    { name: '跟随系统 → 浅色模式', current: 'system', expected: 'light' },
    { name: '浅色模式 → 深色模式', current: 'light', expected: 'dark' },
    { name: '深色模式 → 跟随系统', current: 'dark', expected: 'system' },
  ]
  for (const item of cycleCases) {
    await t.test(`nextThemePreference: ${item.name}`, () => {
      assert.equal(nextThemePreference(item.current), item.expected)
    })
  }

  assert.match(themeBriefSummary('system', 'light'), /跟随系统.*浅色/)
  assert.match(themeBriefSummary('system', 'dark'), /跟随系统.*深色/)
  assert.match(themeBriefSummary('light', 'light'), /浅色模式/)
  assert.match(themeBriefSummary('dark', 'dark'), /深色模式/)
})

test('本地存储读写异常与缺失宿主能力时安全降级不抛错', () => {
  const map = new Map()
  const storage = {
    getItem: (key) => (map.has(key) ? map.get(key) : null),
    setItem: (key, value) => map.set(key, String(value)),
  }

  assert.equal(readStoredThemePreference(storage), 'system')
  assert.equal(writeStoredThemePreference('dark', storage), true)
  assert.equal(map.get(THEME_STORAGE_KEY), 'dark')
  assert.equal(readStoredThemePreference(storage), 'dark')

  map.set(THEME_STORAGE_KEY, 'corrupted-value')
  assert.equal(readStoredThemePreference(storage), 'system')

  const throwingStorage = {
    getItem() {
      throw new Error('SecurityError')
    },
    setItem() {
      throw new Error('QuotaExceededError')
    },
  }
  assert.equal(readStoredThemePreference(throwingStorage), 'system')
  assert.equal(writeStoredThemePreference('light', throwingStorage), false)

  assert.equal(detectSystemDark(null), false)
  assert.equal(
    detectSystemDark(() => ({ matches: true })),
    true,
  )
  assert.equal(
    detectSystemDark(() => {
      throw new Error('unsupported')
    }),
    false,
  )
})

test('applyThemeToDocument 同步 dark 类、data-theme 与 colorScheme', () => {
  const classes = new Set()
  const fakeRoot = {
    classList: {
      toggle(name, force) {
        if (force) classes.add(name)
        else classes.delete(name)
      },
    },
    dataset: {},
    style: { colorScheme: '' },
  }

  applyThemeToDocument('dark', fakeRoot)
  assert.equal(classes.has('dark'), true)
  assert.equal(fakeRoot.dataset.theme, 'dark')
  assert.equal(fakeRoot.style.colorScheme, 'dark')

  applyThemeToDocument('light', fakeRoot)
  assert.equal(classes.has('dark'), false)
  assert.equal(fakeRoot.dataset.theme, 'light')
  assert.equal(fakeRoot.style.colorScheme, 'light')
})

test('useThemeStore 支持默认跟随系统、手动切换、系统配色变化、跨标签同步与监听清理', (t) => {
  const stored = new Map()
  const classes = new Set()
  const fakeRoot = {
    classList: {
      toggle(name, force) {
        if (force) classes.add(name)
        else classes.delete(name)
      },
    },
    dataset: {},
    style: { colorScheme: '' },
  }

  let mediaMatches = false
  const mediaListeners = new Set()
  const windowListeners = new Map()

  const fakeWindow = {
    matchMedia() {
      return {
        get matches() {
          return mediaMatches
        },
        addEventListener(type, fn) {
          if (type === 'change') mediaListeners.add(fn)
        },
        removeEventListener(type, fn) {
          if (type === 'change') mediaListeners.delete(fn)
        },
      }
    },
    addEventListener(type, fn) {
      if (!windowListeners.has(type)) windowListeners.set(type, new Set())
      windowListeners.get(type).add(fn)
    },
    removeEventListener(type, fn) {
      windowListeners.get(type)?.delete(fn)
    },
  }

  const fakeStorage = {
    getItem: (key) => (stored.has(key) ? stored.get(key) : null),
    setItem: (key, value) => stored.set(key, String(value)),
  }

  patchGlobal(t, 'localStorage', fakeStorage)
  patchGlobal(t, 'window', fakeWindow)
  patchGlobal(t, 'matchMedia', fakeWindow.matchMedia)
  patchGlobal(t, 'document', { documentElement: fakeRoot })

  setActivePinia(createPinia())
  const store = useThemeStore()
  const cleanup = store.init()
  const cleanupAgain = store.init()
  t.after(() => cleanup())

  assert.equal(cleanup, cleanupAgain, '重复 init 应保持幂等不叠加监听')
  assert.equal(mediaListeners.size, 1)
  assert.equal(windowListeners.get('storage')?.size, 1)

  // 初始默认跟随系统浅色
  assert.equal(store.preference, 'system')
  assert.equal(store.resolved, 'light')
  assert.equal(classes.has('dark'), false)

  // 系统切到深色后，跟随系统自动同步为深色
  mediaMatches = true
  for (const fn of mediaListeners) fn({ matches: true })
  assert.equal(store.resolved, 'dark')
  assert.equal(store.isDark, true)
  assert.equal(classes.has('dark'), true)

  // 手动切换为浅色并落盘，不受系统深色影响
  store.setPreference('light')
  assert.equal(stored.get(THEME_STORAGE_KEY), 'light')
  assert.equal(store.resolved, 'light')
  assert.equal(classes.has('dark'), false)

  // 模拟其他标签页切换为深色并触发 storage 事件
  stored.set(THEME_STORAGE_KEY, 'dark')
  for (const fn of windowListeners.get('storage')) fn({ key: THEME_STORAGE_KEY })
  assert.equal(store.preference, 'dark')
  assert.equal(store.resolved, 'dark')
  assert.equal(classes.has('dark'), true)

  // 清理后移除全部监听器
  cleanup()
  assert.equal(mediaListeners.size, 0)
  assert.equal(windowListeners.get('storage')?.size, 0)
})
