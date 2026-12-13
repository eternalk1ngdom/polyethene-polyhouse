/** 标准 Credential Management API 密码凭据入参，仅用于通知浏览器密码库，绝不写入本地存储。 */
interface PasswordCredentialInitData {
  /** 登录账号名（作为浏览器密码库主键）。 */
  id: string
  /** 本次刚登录成功的原始密码，由浏览器加密托管。 */
  password: string
  /** 可选展示名（昵称或账号名），便于浏览器保存提示弹窗展示。 */
  name?: string
}

/** 浏览器原生 PasswordCredential 构造器最小类型声明（Safari/Firefox 可能不存在）。 */
interface PasswordCredentialConstructor {
  new (data: PasswordCredentialInitData): Credential
}

/** 运行时特性探测宿主接口，使用 unknown 收窄避免引入 any。 */
interface CredentialStoreHost {
  PasswordCredential?: PasswordCredentialConstructor
  navigator?: {
    credentials?: {
      store?: (credential: Credential) => Promise<Credential | null | undefined>
    }
  }
}

/**
 * 在支持标准 Credential Management API 的浏览器（如 Chrome/Edge 安全上下文）中，
 * 登录成功后礼貌通知浏览器密码管理器触发「保存密码」提示；不支持或被策略拒绝时静默降级。
 */
export async function storeBrowserPasswordCredential(
  username: string,
  password: string,
  displayName?: string | null,
): Promise<boolean> {
  if (!username || !password) return false
  const host = globalThis as unknown as CredentialStoreHost
  const Ctor = host.PasswordCredential
  const store = host.navigator?.credentials?.store
  if (typeof Ctor !== 'function' || typeof store !== 'function') return false
  try {
    const credential = new Ctor({
      id: username,
      password,
      name: displayName?.trim() || username,
    })
    await store.call(host.navigator?.credentials, credential)
    return true
  } catch {
    // 隐私模式、非安全上下文或用户拒绝保存均静默降级，绝不影响已完成的登录流程。
    return false
  }
}
