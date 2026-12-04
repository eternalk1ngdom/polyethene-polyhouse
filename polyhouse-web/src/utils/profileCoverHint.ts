import type { CoverKey } from '../api/profileCovers'

/** 仅用于首帧视觉展示的按 userId 隔离提示，绝不替代后端购买与佩戴资格校验。 */
export interface ProfileCoverHint {
  /** 最近确认的官方卡面键名（可选）。 */
  officialCover?: CoverKey
  /** 本浏览器最近确认是否启用了 IndexedDB 本地自定义卡面（可选）。 */
  localCoverEnabled?: boolean
}

interface StoredCoverHint extends ProfileCoverHint {
  updatedAt: number
}

const STORAGE_KEY = 'polyhouse_profile_cover_hints_v1'
const MAX_ENTRIES = 8
const VALID_COVERS: ReadonlySet<string> = new Set<CoverKey>(['window', 'astrolabe', 'koi'])

/** 判断给定值是否为受支持的官方卡面键名。 */
export function isValidCoverKey(value: unknown): value is CoverKey {
  return typeof value === 'string' && VALID_COVERS.has(value)
}

function isValidUserId(userId: string | undefined): userId is string {
  return typeof userId === 'string' && userId.length > 0 && userId.length <= 64
}

function readHintMap(): Record<string, StoredCoverHint> {
  try {
    const raw = globalThis.localStorage?.getItem(STORAGE_KEY)
    if (!raw) return {}
    const parsed: unknown = JSON.parse(raw)
    if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) return {}
    const result: Record<string, StoredCoverHint> = {}
    for (const [key, entry] of Object.entries(parsed)) {
      if (!isValidUserId(key) || !entry || typeof entry !== 'object' || Array.isArray(entry)) {
        continue
      }
      const record = entry as Record<string, unknown>
      const normalized: StoredCoverHint = {
        updatedAt:
          typeof record.updatedAt === 'number' && Number.isFinite(record.updatedAt)
            ? record.updatedAt
            : 0,
      }
      if (isValidCoverKey(record.officialCover)) {
        normalized.officialCover = record.officialCover
      }
      if (typeof record.localCoverEnabled === 'boolean') {
        normalized.localCoverEnabled = record.localCoverEnabled
      }
      if (normalized.officialCover !== undefined || normalized.localCoverEnabled !== undefined) {
        result[key] = normalized
      }
    }
    return result
  } catch {
    return {}
  }
}

function writeHintMap(map: Record<string, StoredCoverHint>): void {
  try {
    const entries = Object.entries(map)
    if (entries.length === 0) {
      globalThis.localStorage?.removeItem(STORAGE_KEY)
      return
    }
    // 仅保留最近活跃的少量账号条目，防止多账号切换导致本地存储无限增长。
    const trimmed = entries
      .sort((left, right) => right[1].updatedAt - left[1].updatedAt)
      .slice(0, MAX_ENTRIES)
    globalThis.localStorage?.setItem(STORAGE_KEY, JSON.stringify(Object.fromEntries(trimmed)))
  } catch {
    // 浏览器禁用或配额满时静默退化，不影响认证与页面主流程。
  }
}

/** 读取指定账号的首帧视觉提示；不同 userId 严格隔离，换号不会串图。 */
export function readCoverHint(userId: string | undefined): ProfileCoverHint | null {
  if (!isValidUserId(userId)) return null
  const entry = readHintMap()[userId]
  if (!entry) return null
  const result: ProfileCoverHint = {}
  if (entry.officialCover !== undefined) result.officialCover = entry.officialCover
  if (entry.localCoverEnabled !== undefined) result.localCoverEnabled = entry.localCoverEnabled
  return result
}

/** 更新指定账号最近确认的官方卡面提示，同时保留该账号的本地自定义卡面标记。 */
export function writeOfficialCoverHint(userId: string | undefined, cover: CoverKey): void {
  if (!isValidUserId(userId) || !isValidCoverKey(cover)) return
  const map = readHintMap()
  const existing = map[userId]
  map[userId] = {
    ...existing,
    officialCover: cover,
    updatedAt: Date.now(),
  }
  writeHintMap(map)
}

/** 更新指定账号本浏览器是否启用本地自定义卡面的同步提示，避免首帧先闪底层官方图。 */
export function writeLocalCoverHint(userId: string | undefined, enabled: boolean): void {
  if (!isValidUserId(userId) || typeof enabled !== 'boolean') return
  const map = readHintMap()
  const existing = map[userId]
  map[userId] = {
    ...existing,
    localCoverEnabled: enabled,
    updatedAt: Date.now(),
  }
  writeHintMap(map)
}

/** 清除指定账号的本地视觉提示（注销账号时调用，不影响同设备其他账号）。 */
export function clearCoverHint(userId: string | undefined): void {
  if (!isValidUserId(userId)) return
  const map = readHintMap()
  if (!(userId in map)) return
  delete map[userId]
  writeHintMap(map)
}
