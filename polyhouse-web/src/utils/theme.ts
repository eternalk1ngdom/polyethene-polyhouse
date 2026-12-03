/** 用户可选择的外观主题偏好；默认跟随操作系统设置。 */
export type ThemePreference = 'system' | 'light' | 'dark'

/** 经过系统配色解析后实际生效的页面主题。 */
export type ResolvedTheme = 'light' | 'dark'

/** 本地持久化的主题键名，与 index.html 首屏防闪屏脚本保持一致。 */
export const THEME_STORAGE_KEY = 'polyhouse_theme'

/** 系统深色媒体查询条件。 */
export const DARK_MEDIA_QUERY = '(prefers-color-scheme: dark)'

/** 主题选项元数据，供导航栏切换面板与可访问性文案共用。 */
export interface ThemeOption {
  /** 写入存储的稳定枚举值。 */
  value: ThemePreference
  /** 面向用户的中文名称。 */
  label: string
  /** 简短说明该模式的行为。 */
  description: string
}

/** 主题选择菜单的固定顺序。 */
export const THEME_OPTIONS: readonly ThemeOption[] = [
  { value: 'system', label: '跟随系统', description: '自动同步设备的浅色或深色外观' },
  { value: 'light', label: '浅色模式', description: '始终保持经典白底墨色' },
  { value: 'dark', label: '深色模式', description: '柔和夜色与星潮深海夜读' },
]

/** 收窄任意未知输入为合法主题偏好；损坏或未知值一律安全回退为跟随系统。 */
export function parseThemePreference(value: unknown): ThemePreference {
  if (value === 'light' || value === 'dark' || value === 'system') return value
  return 'system'
}

/** 根据用户偏好与系统深色状态计算最终生效主题。 */
export function resolveTheme(preference: ThemePreference, systemDark: boolean): ResolvedTheme {
  if (preference === 'dark') return 'dark'
  if (preference === 'light') return 'light'
  return systemDark ? 'dark' : 'light'
}

/** 读取浏览器保存的主题偏好；存储不可用或被安全策略拦截时回退跟随系统。 */
export function readStoredThemePreference(
  storage?: Pick<Storage, 'getItem'> | null,
): ThemePreference {
  try {
    const target = storage === undefined ? globalThis.localStorage : storage
    if (!target) return 'system'
    return parseThemePreference(target.getItem(THEME_STORAGE_KEY))
  } catch {
    return 'system'
  }
}

/** 将主题偏好写入本地存储；失败时返回 false，调用方保留当前内存状态不中断界面。 */
export function writeStoredThemePreference(
  preference: ThemePreference,
  storage?: Pick<Storage, 'setItem'> | null,
): boolean {
  try {
    const target = storage === undefined ? globalThis.localStorage : storage
    if (!target) return false
    target.setItem(THEME_STORAGE_KEY, preference)
    return true
  } catch {
    return false
  }
}

/** 探测当前宿主环境是否启用系统深色配色；旧环境缺少 matchMedia 时视为浅色。 */
export function detectSystemDark(
  matchMediaFn?: ((query: string) => { matches: boolean }) | null,
): boolean {
  try {
    const fn =
      matchMediaFn === undefined
        ? typeof globalThis.matchMedia === 'function'
          ? globalThis.matchMedia.bind(globalThis)
          : null
        : matchMediaFn
    return Boolean(fn?.(DARK_MEDIA_QUERY).matches)
  } catch {
    return false
  }
}

/** 将最终生效主题同步到根文档节点，同时驱动 Element Plus 暗色变量与原生控件配色。 */
export function applyThemeToDocument(
  resolved: ResolvedTheme,
  root?: HTMLElement | null,
): void {
  const target = root === undefined ? globalThis.document?.documentElement : root
  if (!target) return
  target.classList.toggle('dark', resolved === 'dark')
  target.dataset.theme = resolved
  target.style.colorScheme = resolved
}

/** 按固定顺序循环切换主题偏好：跟随系统 → 浅色模式 → 深色模式 → 跟随系统。 */
export function nextThemePreference(current: ThemePreference): ThemePreference {
  if (current === 'system') return 'light'
  if (current === 'light') return 'dark'
  return 'system'
}

/** 返回面向读屏与提示文案的主题名称。 */
export function themePreferenceLabel(preference: ThemePreference): string {
  return THEME_OPTIONS.find((item) => item.value === preference)?.label ?? '跟随系统'
}

/** 返回悬停 1 秒后展示的当前模式简短概述。 */
export function themeBriefSummary(preference: ThemePreference, resolved: ResolvedTheme): string {
  if (preference === 'light') return '浅色模式：始终保持经典白底墨色'
  if (preference === 'dark') return '深色模式：柔和夜色与星潮深海夜读'
  return `跟随系统（当前${resolved === 'dark' ? '深色' : '浅色'}）：自动同步设备外观`
}
