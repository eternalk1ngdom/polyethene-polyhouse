/** 提前给出账号提示，但最终是否合法仍由后端 DTO 决定。 */
export function usernameError(value: string): string | null {
  // 使用与后端相同的 ASCII 白名单，拒绝空格及不可见字符，不偷偷修改输入。
  return /^[A-Za-z0-9_]{4,32}$/.test(value) ? null : '账号须为 4～32 位字母、数字或下划线'
}

/** 自定义登录账号申请前端预校验：禁止系统保留 ph 号段与重复提交当前账号，最终以服务端为准。 */
export function customUsernameError(value: string, currentUsername?: string): string | null {
  if (!/^[A-Za-z0-9_]{4,32}$/.test(value)) {
    return '账号须为 4～32 位字母、数字或下划线（提交后统一转为小写）'
  }
  const normalized = value.toLowerCase()
  if (/^ph[0-9]{6,18}$/.test(normalized)) {
    return '系统保留号段（ph + 数字）不可申请，请换一个自定义账号'
  }
  if (currentUsername && normalized === currentUsername.toLowerCase()) {
    return '新登录账号不能与当前账号相同'
  }
  return null
}

/** 将服务端返回的上海时间冷却截止点格式化为直观倒计时文本；未在冷却期返回空字符串。 */
export function formatCooldownCountdown(
  cooldownUntil: string | null,
  nowMs: number = Date.now(),
): string {
  if (!cooldownUntil) return ''
  // 服务端固定返回不带偏移的上海本地时间（YYYY-MM-DDTHH:mm:ss），补齐 +08:00 避免按浏览器时区误解析。
  const normalized = cooldownUntil.includes('+') || cooldownUntil.endsWith('Z')
    ? cooldownUntil
    : `${cooldownUntil}+08:00`
  const targetMs = Date.parse(normalized)
  if (!Number.isFinite(targetMs)) return ''
  const diffMs = targetMs - nowMs
  if (diffMs <= 0) return ''
  const totalMinutes = Math.ceil(diffMs / 60_000)
  const days = Math.floor(totalMinutes / (24 * 60))
  const hours = Math.floor((totalMinutes % (24 * 60)) / 60)
  const minutes = totalMinutes % 60
  const displayTime = cooldownUntil.replace('T', ' ').slice(0, 16)
  if (days > 0) {
    return `冷却中：还需等待 ${days} 天 ${hours} 小时（${displayTime} 北京时间后可再次申请）`
  }
  if (hours > 0) {
    return `冷却中：还需等待 ${hours} 小时 ${minutes} 分钟（${displayTime} 北京时间后可再次申请）`
  }
  return `冷却中：还需等待 ${Math.max(1, minutes)} 分钟（${displayTime} 北京时间后可再次申请）`
}

/** BCrypt 限制按 UTF-8 字节计算；中文、emoji 不能只按字符个数判断。 */
export function passwordError(value: string): string | null {
  if (!value.trim() || value.length < 8 || value.length > 72) return '密码须为 8～72 个字符'
  return new TextEncoder().encode(value).length <= 72 ? null : '密码的 UTF-8 长度不能超过 72 字节'
}

/** 昵称只检查长度和非空白，不替用户裁剪或改写展示名称。 */
export function nicknameError(value: string): string | null {
  return value.trim() && value.length <= 32 ? null : '请填写 1～32 个字符的昵称'
}
