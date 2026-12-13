<script setup lang="ts">
import { onMounted, ref, watch } from 'vue'
import { RouterLink } from 'vue-router'
import ManagementWorkspace from '../components/ManagementWorkspace.vue'
import AccountCredentialField from '../components/AccountCredentialField.vue'
import { provisionedRoleLabels } from '../api/accountProvisioning'
import { ElAlert, ElButton, ElForm, ElFormItem, ElInput, ElRadio, ElRadioGroup } from 'element-plus'
import { useAccountProvisioning } from '../composables/useAccountProvisioning'
import { usesExternalLoginApi } from '../api/loginReadiness'
import { useServiceWakeStore } from '../stores/useServiceWakeStore'
import { useUserStore } from '../stores/useUserStore'
import { useAccountUiStore } from '../stores/useAccountUiStore'

const store = useUserStore()
const accountUi = useAccountUiStore()
const serviceWake = useServiceWakeStore()

async function retryConnection(): Promise<void> {
  if (usesExternalLoginApi()) {
    const ready = await serviceWake.retryWake()
    if (ready && store.status === 'unavailable') await store.restoreSession()
    return
  }
  await store.restoreSession()
}
const {
  allowed,
  role,
  ownerPassword,
  busy,
  attempted,
  result,
  message,
  error,
  create,
  confirm,
  acknowledge,
} = useAccountProvisioning()
const detailsOpen = ref(false)
watch(
  result,
  () => {
    detailsOpen.value = false
  },
  { flush: 'sync' },
)
// 深链接也核对服务端资料，不按本地缓存角色直接显示屋主表单。
onMounted(() => {
  void store.restoreSession()
})
</script>

<template>
  <ManagementWorkspace
    class="provisioning-page"
    :owner="allowed"
    :allowed="allowed"
    section="accounts"
    creating
  >
    <RouterLink v-if="allowed" class="task-back" to="/manage">← 返回账号列表</RouterLink>
    <section v-if="allowed" class="creation-panel" aria-labelledby="creation-title">
      <h2 id="creation-title">{{ result ? '本次创建结果' : '创建账号' }}</h2>
      <p class="intro">账号和昵称由系统统一生成。新账号首次登录必须修改初始密码。</p>
      <ElAlert v-if="error" :title="error" type="error" show-icon :closable="false" role="alert" />
      <ElAlert
        v-if="message"
        :title="message"
        type="info"
        show-icon
        :closable="false"
        role="status"
      />
      <template v-if="result">
        <div class="actions">
          <ElButton
            :aria-expanded="detailsOpen"
            aria-controls="creation-details"
            @click="detailsOpen = !detailsOpen"
            >{{ detailsOpen ? '收起开户详情' : '查看开户详情' }}</ElButton
          >
        </div>
        <p v-if="result.firstDelivery" class="delivery-note">
          请打开详情保存初始密码，并通过私密渠道交付。离开页面、刷新或确认保存后，原密码无法找回。
        </p>
        <div id="creation-details" v-show="detailsOpen">
          <template v-if="detailsOpen">
            <dl class="credential-summary">
              <div>
                <dt>用户编号</dt>
                <dd>{{ result.id }}</dd>
              </div>
              <div>
                <dt>初始昵称</dt>
                <dd>{{ result.nickname }}</dd>
              </div>
              <div>
                <dt>创建身份</dt>
                <dd>{{ provisionedRoleLabels[result.role] }}</dd>
              </div>
            </dl>
            <AccountCredentialField label="登录账号" :value="result.username" />
            <AccountCredentialField
              v-if="result.initialPassword"
              label="初始密码"
              :value="result.initialPassword"
              secret
            />
          </template>
        </div>
        <div class="actions">
          <ElButton type="primary" @click="acknowledge">{{
            result.firstDelivery ? '已保存，清除本次凭据' : '已核对，结束本次操作'
          }}</ElButton>
        </div>
      </template>
      <ElForm v-else label-position="top" :disabled="busy" @submit.prevent="create">
        <ElFormItem label="账号身份">
          <ElRadioGroup v-model="role" :disabled="attempted" aria-label="账号身份">
            <ElRadio v-for="(label, value) in provisionedRoleLabels" :key="value" :value="value">{{
              label
            }}</ElRadio>
          </ElRadioGroup>
        </ElFormItem>
        <p class="format-note">
          账号示例 ph000001；初始昵称示例 小屋住户000001。实际序号由服务端分配，不保证连续。
        </p>
        <ElFormItem v-if="role === 'ADMIN'" label="屋主当前密码（再次验证）">
          <ElInput
            v-model="ownerPassword"
            type="password"
            show-password
            autocomplete="current-password"
            :maxlength="72"
            placeholder="确认由你本人发放管理权限"
          />
        </ElFormItem>
        <p v-if="attempted" class="delivery-note">
          已保留本次创建请求。重试沿用同一编号，不会因此创建第二个账号；请勿刷新后另起一次创建。
        </p>
        <div class="actions">
          <ElButton type="primary" native-type="submit" :loading="busy">{{
            attempted ? '使用同一请求重试' : '创建并交付账号'
          }}</ElButton>
          <ElButton v-if="attempted" :disabled="busy" @click="confirm">核对本次创建结果</ElButton>
        </div>
      </ElForm>
    </section>
    <section v-else class="creation-panel" role="status">
      <h2>{{ store.status === 'checking' ? '正在核对身份' : '仅屋主可创建账号' }}</h2>
      <p class="intro">公共注册已关闭。请使用已完成首次改密的屋主账号发放账号。</p>
      <ElButton
        v-if="!store.isLoggedIn && store.status !== 'checking'"
        type="primary"
        @click="accountUi.openLogin"
        >登录已有账号</ElButton
      >
      <ElButton
        v-if="store.status === 'unavailable'"
        :loading="serviceWake.isWaking"
        @click="retryConnection()"
        >{{ serviceWake.isWaking ? '正在唤醒服务…' : '重试连接' }}</ElButton
      >
    </section>
  </ManagementWorkspace>
</template>

<style scoped>
.task-back {
  display: inline-flex;
  align-items: center;
  min-height: 44px;
  font-size: 13px;
  color: var(--ph-muted);
  margin-bottom: 16px;
}
.creation-panel {
  border: 1px solid var(--ph-line);
  border-radius: 20px;
  padding: 28px;
  max-width: 760px;
  background: var(--ph-surface);
}
.creation-panel h2 {
  margin-top: 0;
  font-size: 22px;
}
.intro,
.format-note,
.delivery-note {
  line-height: 1.8;
  color: var(--ph-muted);
  font-size: 14px;
}
.format-note {
  margin: 0 0 24px;
}
.delivery-note {
  padding: 16px;
  background: var(--ph-soft);
  border-radius: 12px;
}
.creation-panel :deep(.el-alert) {
  margin: 18px 0;
  overflow-wrap: anywhere;
}
.creation-panel :deep(.el-input__wrapper) {
  min-height: 44px;
}
.creation-panel :deep(.el-radio) {
  min-height: 44px;
  margin-right: 24px;
}
.credential-summary {
  display: grid;
  gap: 16px;
  margin: 24px 0;
}
.credential-summary > div {
  display: grid;
  grid-template-columns: 100px minmax(0, 1fr);
  gap: 16px;
}
.credential-summary dt {
  color: var(--ph-muted);
}
.credential-summary dd {
  margin: 0;
  overflow-wrap: anywhere;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
}
.credential-field + .credential-field {
  margin-top: 14px;
}
.actions {
  display: flex;
  flex-wrap: wrap;
  gap: 12px;
  margin-top: 24px;
}
.actions :deep(.el-button) {
  min-height: 44px;
  margin: 0;
  white-space: normal;
  height: auto;
}
@media (max-width: 600px) {
  .creation-panel {
    padding: 20px 16px;
  }
  .actions {
    flex-direction: column;
    align-items: stretch;
  }
  .credential-summary > div {
    grid-template-columns: 80px minmax(0, 1fr);
    gap: 8px;
  }
}
</style>
