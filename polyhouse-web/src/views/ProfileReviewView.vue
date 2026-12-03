<script setup lang="ts">
import { computed, nextTick, onMounted, ref, watch } from 'vue'
import { RouterLink, useRoute } from 'vue-router'
import ManagementWorkspace from '../components/ManagementWorkspace.vue'
import {
  ElAlert,
  ElButton,
  ElCheckbox,
  ElDialog,
  ElForm,
  ElFormItem,
  ElInput,
  ElOption,
  ElSelect,
} from 'element-plus'
import PrivateProfileImage from '../components/PrivateProfileImage.vue'
import UserAvatar from '../components/UserAvatar.vue'
import { useProfileReview, type ReviewSection } from '../composables/useProfileReview'
import type { ProfileField } from '../api/profileModeration'
import { useUserStore } from '../stores/useUserStore'
import { useAccountUiStore } from '../stores/useAccountUiStore'
const route = useRoute()
// 可分享/刷新的只读任务参数，不把审核目标、原因或私有内容写进 URL。
const section = computed<ReviewSection>(() =>
  route.query.view === 'published' ? 'published' : 'pending',
)
const sectionNav = ref<HTMLElement | null>(null)
const sectionPanel = ref<HTMLElement | null>(null)
watch(section, (selected) => {
  // 浏览器后退若移除正在聚焦的筛选控件，将焦点交还当前分区；鼠标导航不抢焦点。
  if (sectionPanel.value?.contains(document.activeElement)) {
    void nextTick(() => {
      if (section.value === selected)
        sectionNav.value
          ?.querySelector<HTMLElement>('[aria-current="page"]')
          ?.focus({ preventScroll: true })
    })
  }
})
const store = useUserStore(),
  accountUi = useAccountUiStore()
const {
  allowed,
  kind,
  publicKind,
  unverified,
  page,
  publicPage,
  items,
  published,
  total,
  publicTotal,
  loading,
  busy,
  error,
  notice,
  dialogError,
  reason,
  selection,
  uncertain,
  hasNext,
  publicHasNext,
  load,
  openDecision,
  openPublic,
  close,
  submit,
  next,
} = useProfileReview(() => section.value)
const fieldLabel = (field?: ProfileField) =>
  field === 'AVATAR' ? '头像' : field === 'USERNAME' ? '登录账号' : '昵称'
const title = computed(() =>
  selection.value?.type === 'decision'
    ? `预览${fieldLabel(selection.value.submission?.kind)}申请`
    : selection.value?.action === 'KEEP'
      ? '保留历史资料'
      : '下架公开资料',
)
const selectedImage = computed(() =>
  selection.value?.type === 'decision' && selection.value.submission?.kind === 'AVATAR'
    ? selection.value.submission.id
    : null,
)
const previewReady = ref(false)
const reasonInput = ref<InstanceType<typeof ElInput>>()
async function reviewSubmission(approve: boolean): Promise<void> {
  if (approve && selectedImage.value && !previewReady.value) return
  await submit(approve)
  if (!uncertain.value && dialogError.value) reasonInput.value?.focus()
}
watch(
  selectedImage,
  () => {
    previewReady.value = false
  },
  { flush: 'sync' },
)
onMounted(() => {
  void store.restoreSession()
})
</script>
<template>
  <ManagementWorkspace class="review-page" :owner="allowed" :allowed="allowed" section="reviews">
    <template v-if="allowed">
      <ElAlert v-if="error" :title="error" type="error" :closable="false" role="alert" /><ElAlert
        v-if="notice"
        :title="notice"
        type="success"
        :closable="false"
        role="status"
      />
      <nav ref="sectionNav" class="review-sections" aria-label="资料审核分区">
        <RouterLink
          :to="{ path: '/manage/reviews', query: { view: 'pending' } }"
          :aria-current="section === 'pending' ? 'page' : 'false'"
          >待审申请</RouterLink
        >
        <RouterLink
          :to="{ path: '/manage/reviews', query: { view: 'published' } }"
          :aria-current="section === 'published' ? 'page' : 'false'"
          >已发布与历史核对</RouterLink
        >
      </nav>
      <section
        v-if="section === 'pending'"
        ref="sectionPanel"
        key="pending"
        aria-labelledby="pending-title"
      >
        <div class="section-head">
          <h2 id="pending-title">待审申请</h2>
          <ElButton :loading="loading" :disabled="busy" @click="load">刷新审核列表</ElButton>
        </div>
        <p>待审内容只有本人和屋主可见。新申请替代旧申请，超过七天或账号安全状态变化后失效。</p>
        <ElSelect v-model="kind" aria-label="申请类型" placeholder="全部资料" class="filter"
          ><ElOption label="全部资料" value="ALL" /><ElOption
            label="头像"
            value="AVATAR" /><ElOption label="昵称" value="NICKNAME" /><ElOption
            label="登录账号"
            value="USERNAME"
        /></ElSelect>
        <p v-if="loading" role="status">正在加载…</p>
        <p v-else-if="!items.length">暂无有效待审申请。</p>
        <ul class="review-list">
          <li v-for="item in items" :key="item.id">
            <div class="copy">
              <strong>{{ item.username }} · {{ fieldLabel(item.kind) }}</strong
              ><span v-if="item.kind === 'USERNAME' && item.proposedValue" class="username-diff"
                >原账号 <code>{{ item.username }}</code> → 申请账号
                <code>{{ item.proposedValue }}</code></span
              ><small>版本 {{ item.version }} · {{ item.createdAt.replace('T', ' ') }}</small>
            </div>
            <div class="actions">
              <ElButton
                :aria-label="`预览 ${item.username} ${fieldLabel(item.kind)}`"
                :disabled="busy"
                @click="openDecision(item)"
                >预览</ElButton
              >
            </div>
          </li>
        </ul>
        <nav class="pager" aria-label="待审分页">
          <span>共 {{ total }} 项 · 第 {{ page }} 页</span>
          <div>
            <ElButton :disabled="loading || busy || page === 1" @click="next(-1)">上一页</ElButton
            ><ElButton :disabled="loading || busy || !hasNext" @click="next(1)">下一页</ElButton>
          </div>
        </nav>
      </section>
      <section v-else ref="sectionPanel" key="published" aria-labelledby="published-title">
        <div class="section-head">
          <h2 id="published-title">已发布与历史核对</h2>
          <ElButton :loading="loading" :disabled="busy" @click="load">刷新公开资料</ElButton>
        </div>
        <p>旧内容保留当前展示，尚未自动算作已审。请逐项确认保留或下架；下架只影响所选字段。</p>
        <div class="filters">
          <ElSelect v-model="publicKind" aria-label="公开资料类型"
            ><ElOption label="头像" value="AVATAR" /><ElOption
              label="昵称"
              value="NICKNAME" /></ElSelect
          ><ElCheckbox v-model="unverified">仅看未核对历史</ElCheckbox>
        </div>
        <p v-if="loading" role="status">正在加载…</p>
        <p v-else-if="!published.length">没有符合条件的公开资料。</p>
        <ul class="review-list">
          <li v-for="item in published" :key="`${item.userId}-${item.kind}`">
            <div class="copy">
              <strong>{{ item.username }} · {{ item.verified ? '已核对' : '历史待核对' }}</strong
              ><UserAvatar
                v-if="item.kind === 'AVATAR'"
                :name="item.username"
                :src="item.value"
                :size="60"
              /><span v-else>当前昵称：{{ item.value }}</span
              ><small
                >版本 {{ item.version }} · {{ item.role }} ·
                {{ item.status === 1 ? '正常' : '已封禁' }}</small
              >
            </div>
            <div class="actions">
              <ElButton
                v-if="!item.verified"
                :disabled="busy"
                :aria-label="`保留 ${item.username} ${item.kind}`"
                @click="openPublic(item, 'KEEP')"
                >确认保留</ElButton
              ><ElButton
                v-if="item.value"
                :disabled="busy"
                :aria-label="`下架 ${item.username} ${item.kind}`"
                @click="openPublic(item, 'TAKEDOWN')"
                >下架</ElButton
              >
            </div>
          </li>
        </ul>
        <nav class="pager" aria-label="公开资料分页">
          <span>共 {{ publicTotal }} 项 · 第 {{ publicPage }} 页</span>
          <div>
            <ElButton :disabled="loading || busy || publicPage === 1" @click="next(-1, true)"
              >上一页</ElButton
            ><ElButton :disabled="loading || busy || !publicHasNext" @click="next(1, true)"
              >下一页</ElButton
            >
          </div>
        </nav>
      </section>
    </template>
    <section v-else>
      <h2>需要屋主权限</h2>
      <p>仅完成首次改密的屋主可以审核、保留或下架资料。</p>
      <ElButton v-if="!store.isLoggedIn" @click="accountUi.openLogin()">登录账号</ElButton>
    </section>
    <ElDialog
      :model-value="!!selection"
      :title="title"
      width="min(560px, calc(100vw - 32px))"
      :close-on-click-modal="false"
      :close-on-press-escape="!busy"
      :show-close="!busy"
      @update:model-value="
        (v) => {
          if (!v) close()
        }
      "
    >
      <template v-if="selection"
        ><p>目标账号：{{ selection.submission?.username ?? selection.published?.username }}</p>
        <p>资料类型：{{ fieldLabel(selection.submission?.kind ?? selection.published?.kind) }}</p>
        <PrivateProfileImage
          v-if="selectedImage"
          :submission-id="selectedImage"
          @ready="previewReady = $event"
        />
        <div
          v-if="selection.submission?.kind === 'USERNAME' && selection.submission?.proposedValue"
          class="username-compare"
        >
          <p class="username-compare-row">
            <span>原登录账号</span>
            <code>{{ selection.submission.username }}</code>
            <span class="compare-arrow" aria-hidden="true">→</span>
            <span>申请新账号</span>
            <code>{{ selection.submission.proposedValue }}</code>
          </p>
          <p class="username-compare-note">
            批准后立即替换该用户登录账号，不强制下线，不影响其待审昵称与头像；用户随后进入 30
            天冷却期。
          </p>
        </div>
        <p v-else-if="selection.submission?.proposedValue" class="proposed">
          申请内容：{{ selection.submission.proposedValue }}
        </p>
        <p
          v-if="selection.type === 'public' && selection.published?.kind === 'NICKNAME'"
          class="proposed"
        >
          当前内容：{{ selection.published.value }}
        </p>
        <p v-if="selection.action === 'TAKEDOWN'">
          下架后头像恢复默认、昵称恢复系统默认值；同类旧待审将失效。其他字段不变。
        </p>
        <ElAlert
          v-if="dialogError"
          :title="dialogError"
          type="error"
          :closable="false"
          role="alert"
        />
        <ElForm label-position="top" @submit.prevent="submit()"
          ><ElFormItem
            :label="selection.type === 'decision' ? '处理原因（驳回必填）' : '处理原因（必填）'"
            ><ElInput
              ref="reasonInput"
              v-model="reason"
              type="textarea"
              :rows="2"
              maxlength="200"
              show-word-limit
              :disabled="busy || uncertain"
              placeholder="只填写必要说明，勿填隐私或凭据"
          /></ElFormItem>
          <div class="actions">
            <template v-if="selection.type === 'decision' && !uncertain">
              <ElButton
                type="primary"
                :disabled="busy || (!!selectedImage && !previewReady)"
                @click="reviewSubmission(true)"
                >通过</ElButton
              >
              <ElButton type="danger" plain :disabled="busy" @click="reviewSubmission(false)"
                >驳回</ElButton
              >
            </template>
            <ElButton
              v-else
              :disabled="busy"
              @click="
                () => {
                  close()
                  load()
                }
              "
              >{{ uncertain ? '关闭并刷新核对' : '取消' }}</ElButton
            ><ElButton
              v-if="selection.type === 'public'"
              type="primary"
              native-type="submit"
              :disabled="uncertain"
              :loading="busy"
              >确认{{ title }}</ElButton
            >
          </div></ElForm
        >
      </template>
    </ElDialog>
  </ManagementWorkspace>
</template>
<style scoped>
section > p,
.copy small {
  color: var(--ph-muted);
}
.review-sections {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
  margin: 24px 0;
}
.review-sections a {
  display: inline-flex;
  align-items: center;
  min-height: 44px;
  padding: 10px 16px;
  border-radius: 24px;
  border: 1px solid var(--ph-line);
  font-size: 14px;
}
.review-sections a:hover {
  background: var(--ph-soft);
}
.review-sections a[aria-current='page'] {
  background: var(--ph-ink);
  color: var(--ph-surface);
}
section {
  padding: 28px;
  border: 1px solid var(--ph-line);
  border-radius: 20px;
  background: var(--ph-elevated);
  margin: 24px 0;
}
h2 {
  font-size: 22px;
  margin: 0;
}
section > p {
  font-size: 14px;
  line-height: 1.8;
}
.section-head,
.pager,
.filters {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
}
.filter {
  max-width: 240px;
}
.filters {
  justify-content: flex-start;
  margin: 20px 0;
}
.filters .el-select {
  width: 200px;
}
.review-list {
  list-style: none;
  padding: 0;
  margin: 20px 0;
}
.review-list li {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 20px;
  padding: 20px 0;
  border-bottom: 1px solid var(--ph-line);
}
.copy {
  display: grid;
  gap: 10px;
  min-width: 0;
  overflow-wrap: anywhere;
}
.copy span,
.copy small {
  font-size: 13px;
  font-variant-numeric: tabular-nums;
}
.empty {
  padding: 28px 20px;
  margin: 16px 0;
  border-radius: 14px;
  background: var(--ph-soft);
  color: var(--ph-muted);
  text-align: center;
  font-size: 14px;
}
.actions {
  display: flex;
  gap: 10px;
  flex-wrap: wrap;
}
.actions .el-button + .el-button {
  margin-left: 0;
}
.pager {
  font-size: 13px;
  font-variant-numeric: tabular-nums;
}
.proposed {
  overflow-wrap: anywhere;
}
.username-diff {
  color: var(--ph-ink);
}
.username-diff code,
.username-compare code {
  padding: 2px 7px;
  border-radius: 6px;
  background: var(--ph-soft);
  border: 1px solid var(--ph-line);
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: 13px;
}
.username-compare {
  margin: 12px 0;
  padding: 14px 16px;
  border-radius: 12px;
  border: 1px solid var(--ph-line);
  background: var(--ph-soft);
}
.username-compare-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  margin: 0;
  font-size: 13px;
  color: var(--ph-ink);
}
.compare-arrow {
  color: var(--ph-muted);
  font-weight: 600;
}
.username-compare-note {
  margin: 10px 0 0;
  font-size: 12px;
  line-height: 1.7;
  color: var(--ph-muted);
}
.review-page :deep(.el-button),
.review-page :deep(.el-select__wrapper) {
  min-height: 44px;
}
.review-page :deep(.el-alert) {
  margin: 14px 0;
}
@media (max-width: 600px) {
  section {
    padding: 20px 16px;
  }
  .filter,
  .filters .el-select {
    width: 100%;
    max-width: none;
  }
  .review-list li {
    align-items: flex-start;
    flex-direction: column;
  }
  .actions {
    width: 100%;
  }
}
</style>
