<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { RouterLink, useRoute, useRouter } from 'vue-router'
import { ElAlert, ElButton, ElIcon } from 'element-plus'
import {
  ArrowLeft,
  ArrowRight,
  Check,
  CopyDocument,
  Crop,
  Document,
  Lock,
  Switch,
  Refresh,
  SwitchButton,
  TrendCharts,
  User,
} from '@element-plus/icons-vue'
import ProfileCoverPicker from '../components/ProfileCoverPicker.vue'
import type { CoverKey } from '../api/profileCovers'
import UserAvatar from '../components/UserAvatar.vue'
import AvatarUploadDialog from '../components/AvatarUploadDialog.vue'
import ProfileSubmissionsPanel from '../components/ProfileSubmissionsPanel.vue'
import UserGrowthPanel from '../components/UserGrowthPanel.vue'
import { starTide } from '../config/starTide'
import { toolRegistry } from '../config/toolRegistry'
import { useAccountUiStore } from '../stores/useAccountUiStore'
import { useUserStore } from '../stores/useUserStore'
import { useUserGrowthStore } from '../stores/useUserGrowthStore'
import { formatAccountNumber, userDisplayName, userRoleLabel } from '../utils/userPresentation'
import { accountSections, resolveAccountSection } from '../utils/accountSections'
import { useProfileSubmissions } from '../composables/useProfileSubmissions'

const userStore = useUserStore()
const accountUi = useAccountUiStore()
const growth = useUserGrowthStore()
const stats = computed(() => growth.summary ?? userStore.user)
const refreshing = ref(false)
const equippedCover = ref<CoverKey>('window')
const localCoverImages = ref<{ desktop: string; mobile: string } | null>(null)
const avatarVisible = ref(false)
const avatarNotice = ref('')
const usernameCopied = ref(false)
const copyFallbackMessage = ref('')
let copyTimer: ReturnType<typeof setTimeout> | undefined
const route = useRoute()
const router = useRouter()
const sectionContainer = ref<HTMLElement>()
const sectionNav = ref<HTMLElement>()
const activeSection = computed(() =>
  userStore.requiresPasswordChange
    ? 'security'
    : resolveAccountSection(route.query.section, route.hash),
)
// 页面内保留非敏感草稿和原重试编号；资料视图卸载时不销毁已发送的申请。
const submissions = useProfileSubmissions(() => activeSection.value === 'profile')
watch(activeSection, (selected) => {
  // 后退时若焦点原在即将卸载的表单中，将其交还当前分类；鼠标点导航不抢焦点。
  if (sectionContainer.value?.contains(document.activeElement)) {
    void nextTick(() => {
      if (activeSection.value === selected)
        sectionNav.value
          ?.querySelector<HTMLElement>('[aria-current="page"]')
          ?.focus({ preventScroll: true })
    })
  }
})
const toolIcons = { Switch, Crop, TrendCharts }
/** 常用入口：星潮是独立阅读模块，放在首位并标“可阅读”，工具仍按注册表状态显示。 */
const toolShortcuts = [
  {
    code: starTide.name,
    route: starTide.route,
    icon: 'TrendCharts',
    title: starTide.title,
    note: `${starTide.tag} · 可阅读`,
  } as const,
  ...toolRegistry.map((tool) => ({
    code: tool.code,
    route: tool.route,
    icon: tool.icon,
    title: tool.title,
    note: `${tool.tag} · ${tool.status === 'planned' ? '开发中' : '可使用'}`,
  })),
]
let refreshSequence = 0

watch(
  [
    () => userStore.token,
    () => userStore.user?.id,
    () => userStore.isLoggedIn,
    () => userStore.requiresPasswordChange,
  ],
  () => {
    refreshSequence++
    refreshing.value = false
    equippedCover.value = 'window'
    localCoverImages.value = null
    avatarVisible.value = false
    avatarNotice.value = ''
    usernameCopied.value = false
    copyFallbackMessage.value = ''
    clearTimeout(copyTimer)
  },
  { flush: 'sync' },
)
watch(
  [() => userStore.requiresPasswordChange, () => route.query.section],
  () => {
    // 首次会话直达任何分类仍落到可操作的改密区域；后端闸门继续独立生效。
    if (userStore.requiresPasswordChange && route.query.section !== 'security')
      void router.replace({ name: 'account', query: { section: 'security' } })
  },
  { immediate: true },
)
onBeforeUnmount(() => {
  refreshSequence++
  clearTimeout(copyTimer)
})

async function copyUsername(): Promise<void> {
  const account = userStore.user?.username
  if (!account) return
  copyFallbackMessage.value = ''
  try {
    if (!navigator.clipboard?.writeText) throw new Error('clipboard unavailable')
    await navigator.clipboard.writeText(account)
    usernameCopied.value = true
    clearTimeout(copyTimer)
    copyTimer = setTimeout(() => {
      usernameCopied.value = false
    }, 2000)
  } catch {
    usernameCopied.value = false
    copyFallbackMessage.value = '浏览器暂不支持自动复制，请手动选中上方账号复制'
  }
}

function openAvatar(): void {
  avatarVisible.value = true
  avatarNotice.value = ''
}

async function refreshProfile(refreshSection = true): Promise<void> {
  if (refreshing.value || accountUi.pending) return
  const sequence = ++refreshSequence
  refreshing.value = true
  try {
    await userStore.restoreSession()
    if (sequence === refreshSequence && userStore.isLoggedIn) {
      await growth.refresh()
      if (refreshSection && sequence === refreshSequence) await submissions.load()
    }
  } finally {
    if (sequence === refreshSequence) refreshing.value = false
  }
}

// 直接访问和从菜单进入都再次核对资料；与启动请求并发时复用已有恢复请求。
onMounted(() => {
  // 本人申请由可见分类的 watcher 负责首次读取，避免挂载时重复拉取。
  void refreshProfile(false)
})
</script>

<template>
  <div class="account-page">
    <RouterLink class="back-link" to="/"
      ><ElIcon><ArrowLeft /></ElIcon>返回首页</RouterLink
    >
    <template v-if="userStore.isLoggedIn && userStore.user">
      <section class="profile-hero" aria-labelledby="profile-name">
        <div class="profile-cover" :data-cover="equippedCover" aria-hidden="true">
          <picture v-if="localCoverImages" class="local-cover-image">
            <source media="(max-width: 560px)" :srcset="localCoverImages.mobile" />
            <img :src="localCoverImages.desktop" alt="" @error="localCoverImages = null" />
          </picture>
        </div>
        <div class="profile-overview">
          <button
            class="avatar-edit"
            type="button"
            aria-label="更换头像"
            :disabled="!!accountUi.pending || userStore.requiresPasswordChange"
            @click="openAvatar"
          >
            <UserAvatar
              :name="userDisplayName(userStore.user)"
              :src="userStore.user.avatar"
              :size="92"
            />
            <span class="avatar-edit-label">更换头像</span>
          </button>
          <div class="identity-copy">
            <p class="eyebrow">欢迎回来，今天也有新的可能</p>
            <h1 id="profile-name">
              {{ userDisplayName(userStore.user)
              }}<span class="role-badge">{{ userRoleLabel(userStore.user.role) }}</span>
            </h1>
            <p class="profile-account">
              <span>@{{ userStore.user.username }}</span>
              <ElButton
                class="copy-account-button"
                size="small"
                :aria-label="usernameCopied ? '已复制登录账号' : '复制登录账号'"
                @click="copyUsername"
                ><ElIcon><Check v-if="usernameCopied" /><CopyDocument v-else /></ElIcon
                >{{ usernameCopied ? '已复制' : '复制账号' }}</ElButton
              >
            </p>
            <p v-if="copyFallbackMessage" class="copy-fallback" role="status">
              {{ copyFallbackMessage }}
            </p>
          </div>
          <div class="profile-actions">
            <ProfileCoverPicker
              v-if="!userStore.requiresPasswordChange"
              :key="userStore.token + ':' + userStore.user.id"
              :account-id="userStore.user.id"
              @applied="equippedCover = $event"
              @local="localCoverImages = $event"
            >
              <template #avatar>
                <UserAvatar
                  :name="userDisplayName(userStore.user)"
                  :src="userStore.user.avatar"
                  :size="44"
                />
              </template>
              <template #preview="{ cover }">
                <div class="profile-cover cover-preview" :data-cover="cover">
                  <div class="preview-avatar">
                    <UserAvatar
                      :name="userDisplayName(userStore.user)"
                      :src="userStore.user.avatar"
                      :size="44"
                    />
                  </div>
                </div>
              </template>
            </ProfileCoverPicker>
            <ElButton
              class="refresh-button"
              :loading="refreshing"
              :disabled="!!accountUi.pending"
              @click="refreshProfile()"
              ><ElIcon><Refresh /></ElIcon>刷新资料</ElButton
            >
          </div>
        </div>
        <dl class="profile-stats">
          <div>
            <dt>当前等级</dt>
            <dd>Lv.{{ stats?.level }}</dd>
          </div>
          <div>
            <dt>累计经验</dt>
            <dd>{{ formatAccountNumber(stats?.experience ?? userStore.user.experience) }}</dd>
          </div>
          <div>
            <dt>硬币余额</dt>
            <dd>{{ formatAccountNumber(stats?.coins ?? userStore.user.coins) }}</dd>
          </div>
        </dl>
      </section>

      <nav ref="sectionNav" class="profile-nav" aria-label="个人空间分区">
        <RouterLink
          v-for="section in accountSections"
          :key="section.key"
          :to="{ name: 'account', query: { section: section.key } }"
          :aria-current="activeSection === section.key ? 'page' : 'false'"
          :aria-disabled="userStore.requiresPasswordChange && section.key !== 'security'"
          @click.capture="
            (event: MouseEvent) => {
              if (userStore.requiresPasswordChange && section.key !== 'security')
                event.preventDefault()
            }
          "
          >{{ section.label }}</RouterLink
        >
      </nav>
      <ElAlert
        v-if="avatarNotice"
        class="avatar-notice"
        :title="avatarNotice"
        type="success"
        show-icon
        @close="avatarNotice = ''"
      />
      <AvatarUploadDialog
        v-model="avatarVisible"
        @saved="
          (remaining, status) => {
            avatarNotice =
              status === 'PENDING'
                ? `头像已提交，等待屋主审核；今日还可提交 ${remaining} 次。`
                : '已核对原头像申请，请查看最新状态。'
            submissions.load()
          }
        "
      />

      <RouterLink
        v-if="avatarNotice && activeSection !== 'profile'"
        class="application-link"
        :to="{ name: 'account', query: { section: 'profile' } }"
        >查看申请状态<ElIcon><ArrowRight /></ElIcon
      ></RouterLink>
      <div
        ref="sectionContainer"
        :key="activeSection"
        class="account-section"
        :data-section="activeSection"
      >
        <UserGrowthPanel v-if="activeSection === 'growth'" id="my-growth" />
        <section
          v-else-if="activeSection === 'profile'"
          class="info-panel"
          aria-labelledby="profile-details-title"
        >
          <div class="panel-title">
            <span class="panel-icon"
              ><ElIcon><User /></ElIcon
            ></span>
            <div>
              <p class="eyebrow">PROFILE</p>
              <h2 id="profile-details-title">账号资料</h2>
            </div>
          </div>
          <dl class="profile-details">
            <div>
              <dt>昵称</dt>
              <dd>{{ userDisplayName(userStore.user) }}</dd>
            </div>
            <div>
              <dt>登录账号</dt>
              <dd class="account-value-row">
                <span>{{ userStore.user.username }}</span>
                <ElButton
                  class="copy-account-button"
                  size="small"
                  :aria-label="usernameCopied ? '已复制登录账号' : '复制登录账号'"
                  @click="copyUsername"
                  ><ElIcon><Check v-if="usernameCopied" /><CopyDocument v-else /></ElIcon
                  >{{ usernameCopied ? '已复制' : '复制' }}</ElButton
                >
              </dd>
            </div>
            <div>
              <dt>用户编号</dt>
              <dd class="user-id">{{ userStore.user.id }}</dd>
            </div>
            <div>
              <dt>当前身份</dt>
              <dd>{{ userRoleLabel(userStore.user.role) }}</dd>
            </div>
          </dl>
          <p class="panel-note">点击上方头像提交图片；资料审核通过后展示，未通过时保留原内容。</p>
          <ProfileSubmissionsPanel :state="submissions" />
        </section>
        <section
          v-else-if="activeSection === 'tools'"
          class="info-panel"
          aria-labelledby="my-tools-title"
        >
          <div class="panel-title">
            <span class="panel-icon apricot"
              ><ElIcon><Document /></ElIcon
            ></span>
            <div>
              <p class="eyebrow">TOOLBOX</p>
              <h2 id="my-tools-title">常用工具</h2>
            </div>
          </div>
          <RouterLink
            v-for="tool in toolShortcuts"
            :key="tool.code"
            :to="tool.route"
            class="tool-shortcut"
            ><span class="shortcut-icon"
              ><ElIcon><component :is="toolIcons[tool.icon]" /></ElIcon></span
            ><span class="shortcut-copy"
              ><strong>{{ tool.title }}</strong
              ><small>{{ tool.note }}</small></span
            ><ElIcon><ArrowRight /></ElIcon
          ></RouterLink>
          <p class="panel-note">云端词库模板与压缩预设尚未开放。</p>
        </section>
        <section v-else class="management-panel" aria-labelledby="account-management-title">
          <div class="panel-title">
            <span class="panel-icon neutral"
              ><ElIcon><Lock /></ElIcon
            ></span>
            <div>
              <p class="eyebrow">ACCOUNT</p>
              <h2 id="account-management-title">账号管理</h2>
            </div>
          </div>
          <ElAlert
            v-if="userStore.requiresPasswordChange"
            title="请先修改初始密码，重新登录后即可使用其他分类。"
            type="info"
            :closable="false"
            show-icon
          />
          <ElAlert
            v-if="accountUi.actionError"
            :title="accountUi.actionError"
            type="error"
            :closable="false"
            show-icon
            class="action-error"
          />
          <div class="management-row">
            <div>
              <h3>修改密码</h3>
              <p>验证当前密码后设置新密码，成功后所有终端都需要重新登录。</p>
            </div>
            <ElButton :disabled="!!accountUi.pending" @click="accountUi.passwordVisible = true"
              >修改密码</ElButton
            >
          </div>
          <div class="management-row">
            <div>
              <h3>退出当前登录</h3>
              <p>仅退出当前浏览器终端，其他终端仍可继续使用。</p>
            </div>
            <ElButton
              :loading="accountUi.pending === 'logout'"
              :disabled="!!accountUi.pending"
              @click="accountUi.logout()"
              ><ElIcon><SwitchButton /></ElIcon>退出登录</ElButton
            >
          </div>
          <div class="management-row cancellation-row">
            <div>
              <h3>注销账号</h3>
              <p v-if="userStore.user.role === 'OWNER'">
                屋主账号不能直接注销，需先完成专门的移交或恢复流程。
              </p>
              <p v-else>停用账号并退出所有终端。资料仍会保留，操作前请查看详细说明。</p>
            </div>
            <ElButton
              type="danger"
              plain
              :disabled="!!accountUi.pending || refreshing || !accountUi.canDeregister"
              @click="accountUi.openCancellation()"
              >注销账号</ElButton
            >
          </div>
        </section>
      </div>
    </template>
    <section v-else class="anonymous-panel" aria-labelledby="account-entry-title">
      <span class="anonymous-icon"
        ><ElIcon><User /></ElIcon
      ></span>
      <p class="eyebrow">YOUR LITTLE SPACE</p>
      <h1 id="account-entry-title">这里是你的个人空间</h1>
      <p>
        {{
          userStore.status === 'checking'
            ? '正在确认登录状态，请稍候。'
            : userStore.status === 'unavailable'
              ? '暂时无法确认身份，连接恢复后即可继续。'
              : '登录后，查看自己的账号资料和成长记录。'
        }}
      </p>
      <ElButton v-if="userStore.status === 'unavailable'" type="primary" @click="refreshProfile()"
        >重试连接</ElButton
      ><ElButton
        v-else
        type="primary"
        :loading="userStore.status === 'checking'"
        @click="accountUi.openLogin()"
        >登录个人空间</ElButton
      ><RouterLink to="/" class="anonymous-home"
        >先回首页看看<ElIcon><ArrowRight /></ElIcon
      ></RouterLink>
    </section>
  </div>
</template>

<style scoped>
.account-page {
  width: min(1160px, calc(100% - 96px));
  margin: 24px auto 0;
}
.back-link {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  color: var(--ph-muted);
  font-size: 13px;
  min-height: 40px;
  margin-bottom: 20px;
}
.profile-hero {
  border: 1px solid var(--ph-line);
  border-radius: 20px;
  overflow: hidden;
  background: var(--ph-elevated);
}
.profile-cover {
  position: relative;
  --cover-art: url('../assets/profile-window-panorama.webp');
  height: 180px;
  padding: 25px 34px;
  background: #f8dfc0 var(--cover-art) 92% center / cover no-repeat;
  color: var(--ph-ink);
  font-size: 13px;
  letter-spacing: 0.08em;
}
.local-cover-image,
.local-cover-image img {
  display: block;
  width: 100%;
  height: 100%;
}
.local-cover-image {
  position: absolute;
  inset: 0;
}
.local-cover-image img {
  object-fit: cover;
}
.cover-preview {
  border-radius: 12px;
}
.preview-avatar {
  position: absolute;
  bottom: -14px;
  left: 15px;
  border: 3px solid var(--ph-elevated);
  border-radius: 50%;
  background: var(--ph-elevated);
}
.profile-cover[data-cover='koi'],
.profile-cover[data-cover='astrolabe'] {
  background: var(--cover-art) 76% center / cover no-repeat #17192e;
}
.profile-cover[data-cover='koi'] {
  --cover-art: url('../assets/profile-koi-panorama.webp');
}
.profile-cover[data-cover='astrolabe'] {
  --cover-art: url('../assets/profile-astrolabe-panorama.webp');
}

.profile-overview {
  display: flex;
  gap: 24px;
  align-items: center;
  padding: 0 34px;
  margin-top: -36px;
  position: relative;
}
.avatar-edit {
  position: relative;
  align-self: flex-start;
  padding: 0;
  border: 0;
  border-radius: 50%;
  background: transparent;
  cursor: pointer;
  flex-shrink: 0;
}
.profile-overview :deep(.user-avatar) {
  border-width: 5px;
  font-size: 34px;
}
.avatar-edit-label {
  position: absolute;
  bottom: 2px;
  left: 7px;
  right: 7px;
  padding: 5px 0;
  background: #0d0c22db;
  color: white;
  font-size: 10px;
  border-radius: 0 0 28px 28px;
}
.avatar-edit:disabled {
  opacity: 0.6;
  cursor: wait;
}
.avatar-edit:not(:disabled):hover .avatar-edit-label,
.avatar-edit:not(:disabled):active .avatar-edit-label {
  background: #0d0c22;
}
.identity-copy {
  min-width: 0;
  padding-top: 48px;
}
.eyebrow {
  font-size: 10px;
  letter-spacing: 1px;
  color: var(--ph-muted);
  margin: 0 0 8px;
}
h1 {
  font-size: 30px;
  line-height: 1.5;
  overflow-wrap: anywhere;
  margin: 0;
}
.role-badge {
  display: inline-block;
  margin-left: 14px;
  font-size: 11px;
  font-weight: 500;
  padding: 4px 10px;
  border-radius: 99px;
  color: var(--ph-ink);
  background: var(--ph-cream);
  vertical-align: middle;
}
.profile-account {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  margin: 6px 0 0;
  font-size: 13px;
  color: var(--ph-muted);
  overflow-wrap: anywhere;
}
.account-value-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
}
.copy-account-button {
  min-height: 28px;
  padding: 4px 10px;
  font-size: 12px;
}
.copy-account-button .el-icon {
  margin-right: 4px;
}
.copy-fallback {
  margin: 4px 0 0;
  font-size: 12px;
  color: var(--ph-muted);
}
.profile-actions {
  display: flex;
  gap: 8px;
  margin-left: auto;
  margin-top: 40px;
  flex-shrink: 0;
}
.profile-actions :deep(.el-button + .el-button) {
  margin-left: 0;
}
.refresh-button .el-icon,
.management-row .el-icon {
  margin-right: 7px;
}
.profile-stats {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 28px;
  padding: 28px 34px 30px 150px;
  margin: 0;
}
.profile-stats > div {
  min-width: 0;
  display: flex;
  flex-direction: column-reverse;
  gap: 8px;
}
.profile-stats dt {
  color: var(--ph-muted);
  font-size: 12px;
}
.profile-stats dd {
  margin: 0;
  font-size: 28px;
  font-weight: 650;
  font-variant-numeric: tabular-nums;
  overflow-wrap: anywhere;
}
.profile-nav {
  display: flex;
  flex-wrap: wrap;
  gap: 24px;
  margin-top: 24px;
  padding: 0 6px;
  border-bottom: 1px solid var(--ph-line);
}
.profile-nav a {
  display: block;
  padding: 17px 4px;
  font-size: 14px;
  white-space: nowrap;
}
.profile-nav a:hover {
  color: var(--ph-accent-strong);
}
.profile-nav a[aria-current='page'] {
  box-shadow: inset 0 -2px var(--ph-ink);
  font-weight: 600;
}
.profile-nav a[aria-disabled='true'] {
  color: var(--ph-muted);
  cursor: not-allowed;
}
.account-section {
  margin-top: 24px;
  animation: section-enter 160ms ease-out;
}
.account-section > :deep(.growth-panel) {
  margin-top: 0;
}
@keyframes section-enter {
  from {
    opacity: 0;
  }
  to {
    opacity: 1;
  }
}
.info-panel,
.management-panel {
  min-width: 0;
  padding: 30px;
  border: 1px solid var(--ph-line);
  border-radius: 18px;
  background: var(--ph-elevated);
}
.panel-title {
  display: flex;
  align-items: center;
  gap: 14px;
  margin-bottom: 26px;
}
.panel-title .eyebrow {
  font-size: 9px;
  margin-bottom: 5px;
}
.panel-title h2 {
  font-size: 20px;
  margin: 0;
  font-weight: 600;
}
.panel-icon {
  width: 44px;
  height: 44px;
  display: grid;
  place-items: center;
  border-radius: 12px;
  font-size: 21px;
  background: var(--ph-pink-soft);
  color: var(--ph-ink);
}
.panel-icon.apricot {
  background: var(--ph-lilac);
}
.panel-icon.neutral {
  background: var(--ph-soft);
}
.profile-details {
  display: grid;
  gap: 20px;
  margin: 0;
}
.profile-details > div {
  display: grid;
  grid-template-columns: 80px minmax(0, 1fr);
  gap: 12px;
  font-size: 14px;
  line-height: 1.6;
}
.profile-details dt {
  color: var(--ph-muted);
}
.profile-details dd {
  margin: 0;
  overflow-wrap: anywhere;
}
.user-id {
  font-variant-numeric: tabular-nums;
}
.panel-note {
  color: var(--ph-muted);
  font-size: 12px;
  line-height: 1.8;
  margin: 24px 0 0;
}
.tool-shortcut {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 16px 0;
  border-bottom: 1px solid var(--ph-line);
}
.tool-shortcut:hover {
  color: var(--ph-accent-strong);
}
.shortcut-icon {
  font-size: 21px;
}
.shortcut-copy {
  flex: 1;
}
.shortcut-copy strong {
  display: block;
  font-size: 14px;
  font-weight: 500;
}
.shortcut-copy small {
  display: block;
  margin-top: 5px;
  color: var(--ph-muted);
  font-size: 12px;
}
.management-panel {
  margin-top: 0;
}
.management-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 28px;
  padding: 20px 0 4px;
}
.management-row h3 {
  font-size: 15px;
  font-weight: 550;
  margin: 0 0 8px;
}
.management-row p {
  font-size: 13px;
  color: var(--ph-muted);
  line-height: 1.8;
  margin: 0;
}
.management-row .el-button {
  flex-shrink: 0;
}
.cancellation-row {
  margin-top: 22px;
  padding-top: 24px;
  border-top: 1px solid var(--ph-line);
}
.cancellation-row h3 {
  color: #b42335;
}
.action-error {
  margin-bottom: 12px;
}
.avatar-notice {
  margin-top: 18px;
}
.application-link {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  min-height: 44px;
  font-size: 13px;
}
.anonymous-panel {
  text-align: center;
  padding: 70px 24px;
  border-radius: 22px;
  background: var(--ph-cream);
}
.anonymous-icon {
  width: 70px;
  height: 70px;
  display: grid;
  place-items: center;
  background: var(--ph-lilac);
  color: var(--ph-ink);
  font-size: 32px;
  border-radius: 50%;
  margin: 0 auto 24px;
}
.anonymous-panel > p:not(.eyebrow) {
  color: var(--ph-muted);
  line-height: 1.9;
  font-size: 14px;
  margin: 18px 0 28px;
}
.anonymous-home {
  display: inline-flex;
  gap: 8px;
  align-items: center;
  margin-left: 24px;
  font-size: 13px;
}
@media (max-width: 760px) {
  .account-page {
    width: calc(100% - 40px);
    margin-top: 14px;
  }
  .profile-cover {
    height: 145px;
    padding: 20px;
  }
  .profile-overview {
    /* 固定头像列和资料列，两个资料按钮排在下一行，避免中间宽度把昵称挤成竖排。 */
    display: grid;
    grid-template-columns: 92px minmax(0, 1fr);
    padding: 0 20px;
    gap: 14px;
  }
  .identity-copy {
    padding-top: 45px;
  }
  h1 {
    font-size: 23px;
  }
  .role-badge {
    display: table;
    margin: 7px 0 0;
  }
  .profile-actions {
    grid-column: 2;
    justify-self: start;
    margin: 0;
  }
  .profile-stats {
    padding: 24px 20px;
    gap: 16px;
  }
  .profile-stats dd {
    font-size: 22px;
  }
  .profile-nav {
    gap: 8px;
  }
  .profile-nav a {
    font-size: 13px;
  }
  .info-panel,
  .management-panel {
    padding: 24px 20px;
  }
  .management-row {
    flex-wrap: wrap;
    gap: 16px;
  }
  .management-row .el-button {
    width: 100%;
  }
  .anonymous-home {
    display: flex;
    justify-content: center;
    margin: 22px 0 0;
  }
}
@media (max-width: 560px) {
  .profile-cover {
    --cover-art: url('../assets/profile-window-closeup.webp');
    background-position: 67% center;
  }
  .profile-cover[data-cover='koi'] {
    --cover-art: url('../assets/profile-koi-closeup.webp');
  }
  .profile-cover[data-cover='astrolabe'] {
    --cover-art: url('../assets/profile-astrolabe-closeup.webp');
  }
}
@media (max-width: 480px) {
  .profile-actions {
    grid-column: 1 / -1;
  }
  .profile-nav {
    /* 窄屏保持单行横向滚动，避免标签折两行导致激活底线悬浮在行间。 */
    flex-wrap: nowrap;
    overflow-x: auto;
    scrollbar-width: none;
  }
  .profile-nav::-webkit-scrollbar {
    display: none;
  }
  .profile-nav a {
    flex-shrink: 0;
  }
}
@media (max-width: 420px) {
  .profile-stats {
    gap: 10px;
  }
  .profile-stats dd {
    /* 极窄屏收敛三列大数字字号，避免 5～6 位含千分位数字在中间折断。 */
    font-size: clamp(16px, 5vw, 20px);
  }
}
</style>
