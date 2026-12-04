const LAST_USERNAME_KEY = 'polyhouse_last_username'
const REMEMBER_PREF_KEY = 'polyhouse_remember_username'
const VALID_USERNAME = /^[A-Za-z0-9_]{4,32}$/

/** 读取“记住上次登录账号”开关状态；默认开启，仅在用户显式关闭时为 false。 */
export function isRememberAccountEnabled(): boolean {
  try {
    return localStorage.getItem(REMEMBER_PREF_KEY) !== '0'
  } catch {
    return true
  }
}

/** 更新“记住上次登录账号”偏好；取消勾选时立即移除已保存的账号名，绝不存储密码。 */
export function setRememberAccountPreference(enabled: boolean): void {
  try {
    localStorage.setItem(REMEMBER_PREF_KEY, enabled ? '1' : '0')
    if (!enabled) localStorage.removeItem(LAST_USERNAME_KEY)
  } catch {
    // 浏览器禁用本地存储时静默降级，不影响登录流程。
  }
}

/** 读取上次记住的合法登录账号；开关关闭或存储值损坏时返回空字符串。 */
export function readRememberedUsername(): string {
  if (!isRememberAccountEnabled()) return ''
  try {
    const raw = localStorage.getItem(LAST_USERNAME_KEY) ?? ''
    return VALID_USERNAME.test(raw) ? raw.toLowerCase() : ''
  } catch {
    return ''
  }
}

/** 在用户开启记住偏好时保存规范化的小写登录账号，绝不保存密码或令牌。 */
export function saveRememberedUsername(username: string): void {
  if (!isRememberAccountEnabled() || !VALID_USERNAME.test(username)) return
  try {
    localStorage.setItem(LAST_USERNAME_KEY, username.toLowerCase())
  } catch {
    // 存储配额不足或隐私模式禁用时安全降级。
  }
}

/** 当 /api/auth/me 返回最新资料（如改名审核通过）时，同步更新本地记住的账号名。 */
export function syncRememberedUsername(username: string): void {
  saveRememberedUsername(username)
}

/** 账号注销或显式取消记住时清除本地账号名，避免再次打开登录框自动填入失效账号。 */
export function clearRememberedUsername(): void {
  try {
    localStorage.removeItem(LAST_USERNAME_KEY)
  } catch {
    // 存储不可用时忽略。
  }
}
