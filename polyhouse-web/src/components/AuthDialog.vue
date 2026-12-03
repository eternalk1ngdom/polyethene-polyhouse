<script setup lang="ts">
import { computed, onBeforeUnmount, reactive, ref, watch } from 'vue'
import {
  ElAlert,
  ElButton,
  ElCheckbox,
  ElDialog,
  ElForm,
  ElFormItem,
  ElInput,
  type FormInstance,
  type FormItemRule,
  type FormRules,
  type InputInstance,
} from 'element-plus'
import { ApiError } from '../api'
import { usesExternalLoginApi, waitForLoginService } from '../api/loginReadiness'
import { useUserStore } from '../stores/useUserStore'
import { passwordError, usernameError } from '../utils/authValidation'
import {
  clearRememberedUsername,
  isRememberAccountEnabled,
  readRememberedUsername,
  saveRememberedUsername,
  setRememberAccountPreference,
} from '../utils/rememberedAccount'

/** 弹窗仅接收显示状态，不接收或向父组件传递密码。 */
interface Props {
  /** 由导航决定是否打开，切换路由不强制跳走当前页面。 */
  modelValue: boolean
}

/** 关闭只更新显示状态，身份变化由全局会话管理负责。 */
interface Emits {
  (event: 'update:modelValue', value: boolean): void
}

/** 表单字段只存在组件内存；关闭、切换及提交结束时清除密码。 */
interface AuthFormValues {
  /** 原始账号，不自动裁剪。 */
  username: string
  /** 原始密码，不做归一化。 */
  password: string
}

const props = defineProps<Props>()
const emit = defineEmits<Emits>()
const userStore = useUserStore()
const submitting = ref(false)
const waitingForService = ref(false)
const canClose = computed(() => !submitting.value || waitingForService.value)
let activeProbe: AbortController | undefined
const errorMessage = ref('')
const formRef = ref<FormInstance>()
const usernameInput = ref<InputInstance>()
const passwordInput = ref<InputInstance>()
const rememberAccount = ref(isRememberAccountEnabled())
const form = reactive<AuthFormValues>({
  username: '',
  password: '',
})

function fieldRule(validate: (value: string) => string | null): FormItemRule {
  return {
    trigger: 'blur',
    validator: (_rule, value: unknown, callback) => {
      const message = typeof value === 'string' ? validate(value) : '请填写此项'
      callback(message ? new Error(message) : undefined)
    },
  }
}

const rules = computed<FormRules<AuthFormValues>>(() => ({
  username: [fieldRule(usernameError)],
  password: [fieldRule(passwordError)],
}))

function clearPasswords(): void {
  form.password = ''
}

function onRememberChange(checked: string | number | boolean): void {
  const enabled = Boolean(checked)
  rememberAccount.value = enabled
  setRememberAccountPreference(enabled)
}

function focusInitialField(): void {
  // 自动填充上次登录账号后直接聚焦密码框，减少一次点击或 Tab 切换。
  if (form.username) {
    passwordInput.value?.focus()
  } else {
    usernameInput.value?.focus()
  }
}

function closeDialog(): void {
  if (!canClose.value) return
  activeProbe?.abort()
  emit('update:modelValue', false)
}

async function submit(): Promise<void> {
  if (submitting.value || !formRef.value) return
  const valid = await formRef.value.validate().catch(() => false)
  if (!valid || submitting.value || !props.modelValue) return
  submitting.value = true
  errorMessage.value = ''
  let probe: AbortController | undefined
  try {
    if (usesExternalLoginApi()) {
      probe = activeProbe = new AbortController()
      waitingForService.value = true
      await waitForLoginService(probe.signal)
      if (probe.signal.aborted || !props.modelValue) return
      activeProbe = undefined
      waitingForService.value = false
    }
    if (await userStore.login({ username: form.username, password: form.password })) {
      if (rememberAccount.value) {
        saveRememberedUsername(userStore.user?.username ?? form.username)
      } else {
        clearRememberedUsername()
      }
      emit('update:modelValue', false)
    } else {
      errorMessage.value = '登录状态已变化，请重新操作'
    }
  } catch (error: unknown) {
    if (!probe?.signal.aborted && props.modelValue) {
      errorMessage.value = error instanceof ApiError ? error.message : '暂时无法完成操作，请稍后重试'
    }
  } finally {
    activeProbe = undefined
    clearPasswords()
    waitingForService.value = false
    submitting.value = false
  }
}

watch(
  () => props.modelValue,
  (open) => {
    clearPasswords()
    errorMessage.value = ''
    formRef.value?.clearValidate()
    if (open) {
      rememberAccount.value = isRememberAccountEnabled()
      form.username = rememberAccount.value ? readRememberedUsername() : ''
    } else {
      activeProbe?.abort()
      form.username = ''
    }
  },
)

// 等待期间其他标签页可能已建立新会话，旧表单不再继续提交。
watch(
  () => userStore.token,
  () => {
    if (!activeProbe) return
    activeProbe.abort()
    errorMessage.value = '登录状态已变化，请重新操作'
  },
  { flush: 'sync' },
)
onBeforeUnmount(() => activeProbe?.abort())
</script>

<template>
  <!-- 弹层的实际根节点由 Element Plus 创建，通过本组件宿主限定 deep 样式，避免污染其他弹窗。 -->
  <div class="auth-host">
    <ElDialog
      :model-value="modelValue"
      title="欢迎回到聚妙屋"
      width="440px"
      class="auth-dialog"
      align-center
      destroy-on-close
      :close-on-click-modal="canClose"
      :close-on-press-escape="canClose"
      :show-close="canClose"
      :before-close="closeDialog"
      @opened="focusInitialField"
      @update:model-value="emit('update:modelValue', $event)"
    >
      <div class="auth-content">
        <p class="auth-eyebrow">POLYHOUSE / 聚妙屋</p>
        <p class="auth-intro" role="status">
          {{
            waitingForService
              ? '正在连接服务，连接后会继续登录。'
              : submitting
                ? '正在验证账号，请稍候。'
                : '登录屋主发放的账号，继续探索日常里的新可能。'
          }}
        </p>
        <ElAlert
          v-if="errorMessage"
          :title="errorMessage"
          type="error"
          :closable="false"
          show-icon
          class="form-notice"
        />
        <ElForm
          ref="formRef"
          :model="form"
          :rules="rules"
          :disabled="submitting"
          :validate-on-rule-change="false"
          label-position="top"
          @submit.prevent="submit"
        >
          <ElFormItem label="账号" prop="username"
            ><ElInput
              ref="usernameInput"
              v-model="form.username"
              name="username"
              autocomplete="username"
              placeholder="4～32 位字母、数字或下划线"
              :maxlength="32"
          /></ElFormItem>
          <ElFormItem label="密码" prop="password"
            ><ElInput
              ref="passwordInput"
              v-model="form.password"
              name="password"
              type="password"
              autocomplete="current-password"
              placeholder="至少 8 个字符"
              :maxlength="72"
              show-password
          /></ElFormItem>
          <div class="remember-row">
            <ElCheckbox
              :model-value="rememberAccount"
              :disabled="submitting"
              @change="onRememberChange"
              >记住上次登录账号</ElCheckbox
            >
            <span class="remember-hint">仅保存账号名，绝不保存密码</span>
          </div>
          <ElButton class="submit-button" type="primary" native-type="submit" :loading="submitting"
            >登录，回到小屋</ElButton
          >
        </ElForm>
        <p class="auth-footnote">当前为受控内测，账号由屋主创建。密码输错可以直接重试。</p>
      </div>
    </ElDialog>
  </div>
</template>

<style scoped>
.auth-host :deep(.auth-dialog) {
  display: flex;
  flex-direction: column;
  max-width: calc(100vw - 32px);
  max-height: calc(100dvh - 64px);
  overflow: visible;
  border-radius: 18px;
  padding: 28px;
  background: var(--ph-elevated);
}
.auth-host :deep(.el-dialog__title) {
  font-size: 23px;
  font-weight: 650;
  color: var(--ph-ink);
}
.auth-host :deep(.el-dialog__header) {
  flex-shrink: 0;
  padding-bottom: 0;
}
/* 短屏只滚动表单；焦点循环回关闭按钮时，它不能随整窗滚出可视区域。 */
.auth-host :deep(.el-dialog__body) {
  min-height: 0;
  overflow-y: auto;
}
.auth-host :deep(.el-input__wrapper) {
  min-height: 44px;
  background: var(--ph-elevated);
}
.auth-host :deep(.el-form-item__label) {
  color: var(--ph-ink);
  font-size: 13px;
}
.auth-eyebrow {
  font-size: 9px;
  letter-spacing: 1.5px;
  color: var(--ph-muted);
  margin: 8px 0 14px;
}
.auth-intro {
  color: var(--ph-muted);
  font-size: 13px;
  line-height: 1.8;
  margin: 0 0 24px;
}
.form-notice {
  margin-bottom: 20px;
}
.remember-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
  margin: -4px 0 14px;
}
.remember-hint {
  font-size: 11px;
  color: var(--ph-muted);
}
.submit-button {
  width: 100%;
  min-height: 46px;
  margin-top: 6px;
}
.auth-footnote {
  font-size: 11px;
  text-align: center;
  color: var(--ph-muted);
  margin: 18px 0 0;
}
@media (max-width: 480px) {
  .auth-host :deep(.auth-dialog) {
    padding: 24px 20px;
  }
  .auth-host :deep(.el-dialog__title) {
    font-size: 21px;
  }
}
</style>
