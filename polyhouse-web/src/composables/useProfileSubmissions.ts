import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { ApiError } from '../api'
import { newProfileRequestId } from '../api/auth'
import {
  getProfileStatus,
  submitNickname,
  submitUsername as submitUsernameRequest,
  type ProfileStatus,
} from '../api/profileModeration'
import { useUserStore } from '../stores/useUserStore'
import { customUsernameError, passwordError } from '../utils/authValidation'

/** 同页只读切分类时复用刚拉取申请状态的时间窗口（30 秒）；手动刷新与提交后始终强刷。 */
const PROFILE_STATUS_FRESH_MS = 30_000

/** 申请状态读取选项；默认强制刷新，仅自动切换分类回显时传入 ifStale 避免重复请求。 */
export interface ProfileStatusLoadOptions {
  /** 为 true 时若已有同会话新鲜快照则跳过重复拉取。 */
  ifStale?: boolean
}

/** 本人申请状态与公开资料分离；旧响应、换号和卸载不能回填内容。 */
export function useProfileSubmissions(enabled: () => boolean = () => true) {
  const store = useUserStore(),
    status = ref<ProfileStatus | null>(null),
    nickname = ref(''),
    desiredUsername = ref(''),
    currentPassword = ref('')
  const loading = ref(false),
    saving = ref(false),
    usernameSaving = ref(false),
    error = ref(''),
    notice = ref(''),
    usernameError = ref(''),
    usernameNotice = ref('')
  const allowed = computed(() => store.isLoggedIn && !store.requiresPasswordChange)
  const isOwner = computed(() => store.user?.role === 'OWNER')
  let generation = 0,
    readId = 0,
    lastLoadedAt = 0,
    requestId = '',
    submittedText = '',
    usernameRequestId = '',
    submittedUsername = ''
  async function load(options?: ProfileStatusLoadOptions): Promise<void> {
    const ifStale = options?.ifStale === true
    // 显式强刷（含头像提交后、手动刷新按钮）先标脏，即便此时不在资料分类，切回也会立刻重拉。
    if (!ifStale) lastLoadedAt = 0
    if (!allowed.value || !enabled()) return
    if (
      ifStale &&
      (loading.value ||
        (status.value !== null && !error.value && Date.now() - lastLoadedAt < PROFILE_STATUS_FRESH_MS))
    ) {
      return
    }
    const current = generation,
      request = ++readId
    loading.value = true
    error.value = ''
    try {
      const response = await getProfileStatus(store.token)
      if (current === generation && request === readId) {
        status.value = response
        lastLoadedAt = Date.now()
      }
    } catch (e: unknown) {
      if (current === generation && request === readId) {
        status.value = null
        lastLoadedAt = 0
        error.value = e instanceof ApiError ? e.message : '申请状态加载失败'
      }
    } finally {
      if (current === generation && request === readId) loading.value = false
    }
  }
  async function submit(): Promise<void> {
    if (!allowed.value || !enabled() || saving.value) return
    if (
      !nickname.value.trim() ||
      nickname.value.length > 32 ||
      /[\p{Cc}\p{Cf}\p{Zl}\p{Zp}]/u.test(nickname.value)
    ) {
      error.value = '昵称须为 1～32 字符，不包含换行或隐藏字符'
      return
    }
    if (submittedText !== nickname.value || !requestId) {
      requestId = newProfileRequestId()
      submittedText = nickname.value
    }
    const current = generation,
      expected = requestId
    // 只要发起提交即标脏，无论成功还是网络超时切走，切回资料分类都必须重新向服务端核对。
    lastLoadedAt = 0
    saving.value = true
    error.value = ''
    notice.value = ''
    try {
      const result = await submitNickname(expected, submittedText, store.token)
      if (current !== generation) return
      if (result.requestId !== expected || result.kind !== 'NICKNAME')
        throw new ApiError('响应不属于当前申请，请刷新核对', 502)
      notice.value =
        result.status === 'PENDING'
          ? '昵称已提交，审核通过后才会公开。'
          : '已核对原申请，请查看最新状态。'
      requestId = ''
      nickname.value = ''
      await load()
    } catch (e: unknown) {
      if (current === generation)
        error.value =
          e instanceof ApiError && e.status >= 400 && e.status < 500
            ? e.message
            : '结果暂不确定，请先刷新申请状态；重试原内容会核对同一请求。'
    } finally {
      if (current === generation) saving.value = false
    }
  }
  async function submitUsername(): Promise<void> {
    if (!allowed.value || !enabled() || usernameSaving.value || isOwner.value) return
    const nameProblem = customUsernameError(desiredUsername.value, store.user?.username)
    if (nameProblem) {
      usernameError.value = nameProblem
      return
    }
    const pwdProblem = passwordError(currentPassword.value)
    if (pwdProblem) {
      usernameError.value = `当前密码格式不正确：${pwdProblem}`
      return
    }
    const normalized = desiredUsername.value.toLowerCase()
    if (submittedUsername !== normalized || !usernameRequestId) {
      usernameRequestId = newProfileRequestId()
      submittedUsername = normalized
    }
    const current = generation,
      expected = usernameRequestId,
      passwordToVerify = currentPassword.value
    // 只要发起账号申请即标脏，确保成功或异常切回分类后强刷核对。
    lastLoadedAt = 0
    usernameSaving.value = true
    usernameError.value = ''
    usernameNotice.value = ''
    try {
      const result = await submitUsernameRequest(expected, normalized, passwordToVerify, store.token)
      if (current !== generation) return
      if (result.requestId !== expected || result.kind !== 'USERNAME')
        throw new ApiError('响应不属于当前账号申请，请刷新核对', 502)
      usernameNotice.value =
        result.status === 'PENDING'
          ? `登录账号「${result.proposedValue ?? normalized}」已提交审核，屋主通过后自动生效，不影响当前登录状态。`
          : '已核对原账号修改申请，请查看最新状态。'
      usernameRequestId = ''
      submittedUsername = ''
      desiredUsername.value = ''
      await load()
    } catch (e: unknown) {
      if (current === generation)
        usernameError.value =
          e instanceof ApiError && e.status >= 400 && e.status < 500
            ? e.message
            : '结果暂不确定，请先刷新申请状态；若需重试原账号请重新输入当前密码，系统会核对同一请求。'
    } finally {
      // 无论成功或失败都不在内存中保留明文当前密码。
      currentPassword.value = ''
      if (current === generation) usernameSaving.value = false
    }
  }
  watch(
    [
      () => store.token,
      () => store.user?.id,
      () => store.isLoggedIn,
      () => store.requiresPasswordChange,
    ],
    () => {
      generation++
      readId++
      lastLoadedAt = 0
      status.value = null
      nickname.value = ''
      desiredUsername.value = ''
      currentPassword.value = ''
      requestId = ''
      submittedText = ''
      usernameRequestId = ''
      submittedUsername = ''
      saving.value = false
      usernameSaving.value = false
      loading.value = false
      error.value = ''
      notice.value = ''
      usernameError.value = ''
      usernameNotice.value = ''
    },
    { immediate: true, flush: 'sync' },
  )
  // 状态由个人页持有以保留非敏感草稿/原请求号，只有资料分类可见时才主动读取。
  // 分类切换不取消已发送的写请求，但未在提交中离开资料区时立刻清空内存里的当前密码。
  watch(
    [() => store.token, () => store.user?.id, () => allowed.value, enabled],
    () => {
      if (allowed.value && enabled()) {
        void load({ ifStale: true })
      } else if (!usernameSaving.value) {
        currentPassword.value = ''
      }
    },
    { immediate: true },
  )
  onBeforeUnmount(() => {
    generation++
    readId++
    lastLoadedAt = 0
    status.value = null
    nickname.value = ''
    desiredUsername.value = ''
    currentPassword.value = ''
    submittedText = ''
    requestId = ''
    submittedUsername = ''
    usernameRequestId = ''
  })
  return {
    allowed,
    isOwner,
    status,
    nickname,
    desiredUsername,
    currentPassword,
    loading,
    saving,
    usernameSaving,
    error,
    notice,
    usernameError,
    usernameNotice,
    load,
    submit,
    submitUsername,
  }
}

/** 面板接收已有的页面会话状态，不自行创建第二份申请或重试意图。 */
export type ProfileSubmissionsState = ReturnType<typeof useProfileSubmissions>
