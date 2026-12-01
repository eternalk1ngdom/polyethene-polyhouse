import { computed, ref } from 'vue'
import { defineStore } from 'pinia'
import {
  applyThemeToDocument,
  DARK_MEDIA_QUERY,
  detectSystemDark,
  parseThemePreference,
  readStoredThemePreference,
  resolveTheme,
  THEME_STORAGE_KEY,
  writeStoredThemePreference,
  type ResolvedTheme,
  type ThemePreference,
} from '../utils/theme'

/** 全站外观主题状态：负责三态偏好持久化、系统配色跟随与跨标签页同步。 */
export const useThemeStore = defineStore('theme', () => {
  const preference = ref<ThemePreference>(readStoredThemePreference())
  const systemDark = ref<boolean>(detectSystemDark())
  const resolved = computed<ResolvedTheme>(() => resolveTheme(preference.value, systemDark.value))
  const isDark = computed<boolean>(() => resolved.value === 'dark')

  let initialized = false
  let cleanupListeners: (() => void) | null = null

  function applyCurrent(): void {
    applyThemeToDocument(resolved.value)
  }

  /** 切换并保存用户选择的主题偏好，立即同步到页面根节点。 */
  function setPreference(next: ThemePreference): void {
    const normalized = parseThemePreference(next)
    preference.value = normalized
    writeStoredThemePreference(normalized)
    applyCurrent()
  }

  /** 当其他标签页修改本地主题设置时，重新读取并刷新当前页外观。 */
  function syncFromStorage(): void {
    preference.value = readStoredThemePreference()
    applyCurrent()
  }

  /** 启动系统深色监听与跨标签页存储监听；重复调用保持幂等，不叠加监听器。 */
  function init(): () => void {
    preference.value = readStoredThemePreference()
    systemDark.value = detectSystemDark()
    applyCurrent()

    if (initialized && cleanupListeners) return cleanupListeners
    initialized = true

    const removers: (() => void)[] = []

    if (typeof window !== 'undefined') {
      const hostWindow = window
      if (typeof hostWindow.matchMedia === 'function') {
        const media = hostWindow.matchMedia(DARK_MEDIA_QUERY)
        const handleMediaChange = (event: MediaQueryListEvent): void => {
          systemDark.value = Boolean(event.matches)
          applyCurrent()
        }
        if (typeof media.addEventListener === 'function') {
          media.addEventListener('change', handleMediaChange)
          removers.push(() => media.removeEventListener('change', handleMediaChange))
        }
      }

      const handleStorage = (event: StorageEvent): void => {
        if (event.key === THEME_STORAGE_KEY || event.key === null) {
          syncFromStorage()
        }
      }
      hostWindow.addEventListener('storage', handleStorage)
      removers.push(() => hostWindow.removeEventListener('storage', handleStorage))
    }

    let cleaned = false
    cleanupListeners = () => {
      if (cleaned) return
      cleaned = true
      for (const remove of removers) remove()
      initialized = false
      cleanupListeners = null
    }
    return cleanupListeners
  }

  return {
    preference,
    systemDark,
    resolved,
    isDark,
    setPreference,
    syncFromStorage,
    init,
  }
})
