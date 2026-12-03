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
    requestId = '',
    submittedText = '',
    usernameRequestId = '',
    submittedUsername = ''
  async function load(): Promise<void> {
    if (!allowed.value || !enabled()) return
    const current = generation,
      request = ++readId
    loading.value = true
    error.value = ''
    try {
      const response = await getProfileStatus(store.token)
      if (current === generation && request === readId) status.value = response
    } catch (e: unknown) {
      if (current === generation && request === readId) {
        status.value = null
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
  // 分类切换不取消已发送的写请求，也不把结果未知的操作当作新申请重发。
  watch(
    [() => store.token, () => store.user?.id, () => allowed.value, enabled],
    () => {
      if (allowed.value && enabled()) void load()
    },
    { immediate: true },
  )
  onBeforeUnmount(() => {
    generation++
    readId++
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
