<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { ElAlert, ElButton, ElForm, ElFormItem, ElInput } from 'element-plus'
import PrivateProfileImage from './PrivateProfileImage.vue'
import type { ProfileSubmissionsState } from '../composables/useProfileSubmissions'
import type { ProfileField, ReviewStatus } from '../api/profileModeration'
import { formatCooldownCountdown } from '../utils/authValidation'
/** 页面拥有申请生命周期；面板卸载只释放视图和私有预览。 */
interface Props {
  /** 当前本人在个人页内共享的申请状态，不包含公开资料更新权限。 */
  state: ProfileSubmissionsState
}
const props = defineProps<Props>()
const {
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
} = props.state
const labels: Record<ReviewStatus, string> = {
  PENDING: '待审核',
  APPROVED: '已通过',
  REJECTED: '已驳回',
  SUPERSEDED: '已被新申请替代',
  EXPIRED: '已过期',
  INVALIDATED: '已失效',
}
const fieldLabels: Record<ProfileField, string> = {
  AVATAR: '头像',
  NICKNAME: '昵称',
  USERNAME: '登录账号',
}
const pendingAvatar = computed(() =>
  status.value?.submissions.find((s) => s.kind === 'AVATAR' && s.status === 'PENDING'),
)
const pendingUsername = computed(() =>
  status.value?.submissions.find((s) => s.kind === 'USERNAME' && s.status === 'PENDING'),
)
const latestUsernameSubmission = computed(() =>
  status.value?.submissions.find((s) => s.kind === 'USERNAME'),
)
const nowMs = ref(Date.now())
let cooldownTimer: ReturnType<typeof setInterval> | undefined

function stopCooldownTimer(): void {
  if (cooldownTimer !== undefined) {
    clearInterval(cooldownTimer)
    cooldownTimer = undefined
  }
}

const usernameCooldownText = computed(() =>
  formatCooldownCountdown(status.value?.usernameCooldownUntil ?? null, nowMs.value),
)

// 处于冷却期时按 30 秒轻量推进倒计时，期满后自动停表并解锁按钮，无需用户手动刷新。
watch(
  () => status.value?.usernameCooldownUntil ?? null,
  (cooldownUntil) => {
    stopCooldownTimer()
    nowMs.value = Date.now()
    if (!cooldownUntil || !formatCooldownCountdown(cooldownUntil, nowMs.value)) return
    cooldownTimer = setInterval(() => {
      nowMs.value = Date.now()
      if (!formatCooldownCountdown(status.value?.usernameCooldownUntil ?? null, nowMs.value)) {
        stopCooldownTimer()
      }
    }, 30_000)
  },
  { immediate: true },
)

onBeforeUnmount(() => {
  stopCooldownTimer()
})
const normalizedPreview = computed(() => {
  const raw = desiredUsername.value
  return raw && raw !== raw.toLowerCase() ? raw.toLowerCase() : ''
})
const usernameSubmitDisabled = computed(
  () =>
    usernameSaving.value ||
    Boolean(usernameCooldownText.value) ||
    status.value?.usernameRemainingToday === 0,
)
</script>
<template>
  <div v-if="allowed" class="submissions-panel">
    <h3>资料申请</h3>
    <p v-if="isOwner">
      为保留统一审计留痕，屋主修改头像与昵称同样走先提交、后在审核台显式批准流程；新申请会替代同类待审申请，待审有效期七天。
    </p>
    <p v-else>
      昵称、头像与自定义登录账号均需屋主审核通过后生效；新申请会替代同类待审申请，待审有效期七天。
    </p>
    <ElAlert v-if="error" :title="error" type="error" :closable="false" role="alert" />
    <ElAlert v-if="notice" :title="notice" type="success" :closable="false" role="status" />
    <p v-if="status" class="quota">
      今日剩余：头像 {{ status.avatarRemainingToday }} 次 · 昵称
      {{ status.nicknameRemainingToday }} 次<template v-if="!isOwner">
        · 登录账号 {{ status.usernameRemainingToday }} 次</template
      >
    </p>

    <section class="subsection" aria-labelledby="username-change-heading">
      <div class="subsection-head">
        <h4 id="username-change-heading">自定义好记登录账号</h4>
        <span class="subsection-tag">先审后发 · 通过后 30 天冷却</span>
      </div>
      <p v-if="isOwner" class="owner-note">
        屋主账号受唯一性保护，不支持在线申请修改登录账号。
      </p>
      <template v-else>
        <p>
          可将系统发号更换为 4～32 位小写字母、数字或下划线（禁止
          <code>ph</code>+数字保留号段）。审核通过后立即生效且不影响当前登录状态，通过后 30
          天内不可再次修改。
        </p>
        <ElAlert
          v-if="pendingUsername"
          :title="`待审核申请：${pendingUsername.username} → ${pendingUsername.proposedValue ?? ''}（有效期至 ${pendingUsername.expiresAt.replace('T', ' ').slice(0, 16)} 北京时间）`"
          type="info"
          :closable="false"
          show-icon
          role="status"
        />
        <ElAlert
          v-else-if="latestUsernameSubmission?.status === 'REJECTED'"
          :title="`上次登录账号申请「${latestUsernameSubmission.proposedValue ?? ''}」已被驳回：${latestUsernameSubmission.reason || '请调整后重新提交'}`"
          type="warning"
          :closable="false"
          show-icon
          role="status"
        />
        <ElAlert
          v-if="usernameCooldownText"
          :title="usernameCooldownText"
          type="warning"
          :closable="false"
          show-icon
          role="status"
        />
        <ElAlert
          v-if="usernameError"
          :title="usernameError"
          type="error"
          :closable="false"
          show-icon
          role="alert"
        />
        <ElAlert
          v-if="usernameNotice"
          :title="usernameNotice"
          type="success"
          :closable="false"
          show-icon
          role="status"
        />
        <ElForm label-position="top" @submit.prevent="submitUsername">
          <div class="username-grid">
            <ElFormItem label="期望新登录账号">
              <ElInput
                v-model="desiredUsername"
                name="desiredUsername"
                maxlength="32"
                :disabled="usernameSubmitDisabled"
                placeholder="例如：alice_2026（自动转小写）"
              />
              <small v-if="normalizedPreview" class="field-hint"
                >提交后将自动规范为小写：<strong>{{ normalizedPreview }}</strong></small
              >
            </ElFormItem>
            <ElFormItem label="当前密码确认">
              <ElInput
                v-model="currentPassword"
                name="usernameCurrentPassword"
                type="password"
                autocomplete="current-password"
                maxlength="72"
                show-password
                :disabled="usernameSubmitDisabled"
                placeholder="输入当前登录密码以确认本人操作"
              />
            </ElFormItem>
          </div>
          <div class="actions">
            <ElButton
              type="primary"
              native-type="submit"
              :loading="usernameSaving"
              :disabled="usernameSubmitDisabled"
              >提交账号修改审核</ElButton
            >
          </div>
        </ElForm>
      </template>
    </section>

    <section class="subsection" aria-labelledby="nickname-change-heading">
      <h4 id="nickname-change-heading">申请新昵称</h4>
      <ElForm label-position="top" @submit.prevent="submit"
        ><ElFormItem label="期望新昵称"
          ><ElInput
            v-model="nickname"
            maxlength="32"
            show-word-limit
            :disabled="saving"
            placeholder="通过审核前继续显示原昵称"
        /></ElFormItem>
        <div class="actions">
          <ElButton
            type="primary"
            native-type="submit"
            :loading="saving"
            :disabled="status?.nicknameRemainingToday === 0"
            >提交昵称审核</ElButton
          ><ElButton :loading="loading" :disabled="saving || usernameSaving" @click="load()"
            >刷新申请状态</ElButton
          >
        </div></ElForm
      >
    </section>

    <PrivateProfileImage v-if="pendingAvatar" :submission-id="pendingAvatar.id" />
    <ul v-if="status?.submissions.length" class="history">
      <li v-for="item in status.submissions" :key="item.id">
        <strong>{{ fieldLabels[item.kind] }} · {{ labels[item.status] }}</strong
        ><span v-if="item.proposedValue">申请内容：{{ item.proposedValue }}</span
        ><small>{{ item.createdAt.replace('T', ' ') }} · 北京时间</small
        ><span v-if="item.reason">说明：{{ item.reason }}</span
        ><span v-else-if="item.status === 'INVALIDATED'">账号安全状态已变化，请重新提交。</span>
      </li>
    </ul>
    <p v-else-if="!loading && !error">暂无申请记录。</p>
  </div>
</template>
<style scoped>
.submissions-panel {
  margin-top: 24px;
  padding-top: 20px;
  border-top: 1px solid var(--ph-line);
}
.submissions-panel h3 {
  font-size: 17px;
  margin: 0 0 8px;
}
.submissions-panel h4 {
  font-size: 15px;
  font-weight: 600;
  margin: 0;
  color: var(--ph-ink);
}
.submissions-panel p,
.quota {
  font-size: 13px;
  line-height: 1.8;
  color: var(--ph-muted);
}
.quota {
  font-variant-numeric: tabular-nums;
}
.subsection {
  margin-top: 20px;
  padding: 18px 20px;
  border: 1px solid var(--ph-line);
  border-radius: 14px;
  background: var(--ph-soft);
}
.subsection-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
  margin-bottom: 8px;
}
.subsection-tag {
  font-size: 11px;
  padding: 3px 10px;
  border-radius: 99px;
  color: var(--ph-muted);
  background: var(--ph-elevated);
  border: 1px solid var(--ph-line);
}
.owner-note {
  margin: 8px 0 0;
}
.username-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 0 16px;
}
.field-hint {
  display: block;
  margin-top: 6px;
  font-size: 12px;
  color: var(--ph-muted);
}
.subsection :deep(.el-input__wrapper) {
  min-height: 40px;
  background: var(--ph-elevated);
}
.actions {
  display: flex;
  gap: 10px;
  flex-wrap: wrap;
}
.actions .el-button + .el-button {
  margin-left: 0;
}
.history {
  list-style: none;
  padding: 0;
  margin: 20px 0 0;
}
.history li {
  display: grid;
  gap: 7px;
  padding: 14px 0;
  border-top: 1px solid var(--ph-line);
  font-size: 13px;
  overflow-wrap: anywhere;
}
.history small {
  color: var(--ph-muted);
  font-variant-numeric: tabular-nums;
}
.submissions-panel :deep(.el-alert) {
  margin: 12px 0;
}
@media (max-width: 640px) {
  .subsection {
    padding: 16px;
  }
  .username-grid {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
