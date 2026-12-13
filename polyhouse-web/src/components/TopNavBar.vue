<script setup lang="ts">
import { RouterLink, useRoute } from 'vue-router'
import { computed, ref, watch } from 'vue'
import { ElIcon, ElPopover } from 'element-plus'
import { ArrowDown, User } from '@element-plus/icons-vue'
import BrandLogo from './BrandLogo.vue'
import { toolRegistry } from '../config/toolRegistry'
import { starTide } from '../config/starTide'
import AuthDialog from './AuthDialog.vue'
import DeregisterDialog from './DeregisterDialog.vue'
import PasswordChangeDialog from './PasswordChangeDialog.vue'
import ThemeSwitcher from './ThemeSwitcher.vue'
import UserAvatar from './UserAvatar.vue'
import UserPopoverCard from './UserPopoverCard.vue'
import { usesExternalLoginApi } from '../api/loginReadiness'
import { useAccountUiStore } from '../stores/useAccountUiStore'
import { useServiceWakeStore } from '../stores/useServiceWakeStore'
import { useUserStore } from '../stores/useUserStore'
import { prefetchRoute } from '../utils/routePrefetch'
import { isRouteProgressVisible } from '../utils/routeProgress'
import { userDisplayName } from '../utils/userPresentation'

// 点击与键盘都能打开；切页或会话变化时收起，避免旧资料留在小窗中。
const accountVisible = ref(false)
const userStore = useUserStore()
const accountUi = useAccountUiStore()
const serviceWake = useServiceWakeStore()
const route = useRoute()
// 全局唤醒条正在展示且当前仅是连接不可用时，折叠重复的会话连接报错条，避免顶部叠双横幅。
const showSessionNotice = computed(() => {
  if (!userStore.sessionMessage && !userStore.storageMessage) return false
  if (serviceWake.showBanner && userStore.status === 'unavailable' && !userStore.storageMessage) {
    return false
  }
  return true
})

async function retryConnection(): Promise<void> {
  if (usesExternalLoginApi()) {
    const ready = await serviceWake.retryWake()
    if (ready && userStore.token && !userStore.isLoggedIn && userStore.status === 'unavailable') {
      await userStore.restoreSession()
    }
    return
  }
  await userStore.restoreSession()
}
// RouterLink 只在完全匹配时标记当前页；星潮详情是子路由，需要单独告诉读屏仍位于星潮。
const inStarTide = computed(
  () => route.path === starTide.route || route.path.startsWith(`${starTide.route}/`),
)

async function logout(): Promise<void> {
  if (await accountUi.logout()) accountVisible.value = false
}

watch(
  () => route.fullPath,
  () => {
    accountVisible.value = false
  },
)
watch(
  () => userStore.isLoggedIn,
  (loggedIn) => {
    if (!loggedIn) accountVisible.value = false
  },
)
</script>

<template>
  <header class="site-header" @keydown.esc="accountVisible = false">
    <div class="header-inner">
      <RouterLink to="/" class="brand" aria-label="聚妙屋首页">
        <BrandLogo />
      </RouterLink>
      <nav class="primary-nav" aria-label="主导航">
        <RouterLink to="/" exact-active-class="is-active">首页</RouterLink>
        <RouterLink
          :to="starTide.route"
          active-class="is-active"
          :aria-current="inStarTide ? 'page' : undefined"
          @pointerenter="prefetchRoute(starTide.route)"
          @focus="prefetchRoute(starTide.route)"
        >
          {{ starTide.title }}<span class="nav-description">{{ starTide.tag }}</span>
        </RouterLink>
        <RouterLink
          v-for="tool in toolRegistry"
          :key="tool.code"
          :to="tool.route"
          active-class="is-active"
          @pointerenter="prefetchRoute(tool.route)"
          @focus="prefetchRoute(tool.route)"
        >
          {{ tool.title }}<span class="nav-description">{{ tool.tag }}</span>
        </RouterLink>
      </nav>
      <div class="header-actions">
        <ThemeSwitcher />
        <button
          v-if="!userStore.isLoggedIn"
          class="account-trigger login-trigger"
          type="button"
          :disabled="userStore.status === 'checking'"
          :aria-busy="userStore.status === 'checking'"
          @click="accountUi.openLogin"
        >
          <span class="account-avatar"
            ><ElIcon><User /></ElIcon
          ></span>
          <span class="account-label">{{
            userStore.status === 'checking' ? '正在恢复' : '登录'
          }}</span>
        </button>
        <!-- 只有 /me 或登录响应确认的资料才显示为已登录，缓存用户资料不会进入此分支。 -->
        <ElPopover
          v-else
          v-model:visible="accountVisible"
          popper-class="account-popover"
          trigger="click"
          width="min(288px, calc(100vw - 48px))"
          placement="bottom-end"
          :teleported="false"
        >
          <template #reference>
            <button
              class="account-trigger"
              type="button"
              aria-label="打开账号菜单"
              :aria-expanded="accountVisible"
              @pointerenter="prefetchRoute('/account')"
              @focus="prefetchRoute('/account')"
            >
              <UserAvatar
                v-if="userStore.user"
                :name="userDisplayName(userStore.user)"
                :src="userStore.user.avatar"
                :size="36"
              />
              <span class="account-label">{{
                userStore.user?.nickname || userStore.user?.username
              }}</span>
              <ElIcon class="account-chevron"><ArrowDown /></ElIcon>
            </button>
          </template>
          <UserPopoverCard
            v-if="userStore.user"
            :profile="userStore.user"
            :busy="!!accountUi.pending"
            :error="accountUi.actionError"
            @navigate="accountVisible = false"
            @logout="logout"
          />
        </ElPopover>
      </div>
    </div>
    <div
      v-if="serviceWake.showBanner"
      class="wake-notice"
      :class="{ 'is-waking': serviceWake.isWaking }"
      role="status"
      aria-live="polite"
    >
      <span v-if="serviceWake.isWaking" class="wake-dot" aria-hidden="true"></span>
      <span>
        {{
          serviceWake.isWaking
            ? `云端服务正在唤醒中（已等待 ${serviceWake.elapsedSeconds} 秒，通常约 30～60 秒），就绪后页面会自动刷新。妙替、妙压等本地工具可照常使用。`
            : serviceWake.errorMessage
        }}
      </span>
      <button
        v-if="!serviceWake.isWaking"
        type="button"
        @click="retryConnection"
      >
        重试连接
      </button>
      <button
        v-if="!serviceWake.isWaking && !userStore.isLoggedIn && userStore.status !== 'checking'"
        type="button"
        @click="accountUi.openLogin"
      >
        重新登录
      </button>
      <button
        v-if="!serviceWake.isWaking"
        type="button"
        aria-label="收起服务连接提示"
        @click="serviceWake.dismissBanner"
      >
        收起
      </button>
    </div>
    <div v-if="showSessionNotice" class="session-notice" role="status">
      <span>{{ userStore.sessionMessage || userStore.storageMessage }}</span>
      <button
        v-if="userStore.status === 'unavailable'"
        type="button"
        @click="retryConnection"
      >
        重试连接
      </button>
      <button
        v-if="!userStore.isLoggedIn && userStore.status !== 'checking'"
        type="button"
        @click="accountUi.openLogin"
      >
        重新登录
      </button>
    </div>
    <div v-if="accountUi.notice" class="account-notice" role="status">
      <span>{{ accountUi.notice }}</span
      ><button type="button" aria-label="收起账号操作提示" @click="accountUi.dismissNotice">
        收起
      </button>
    </div>
    <AuthDialog v-model="accountUi.authVisible" />
    <DeregisterDialog />
    <PasswordChangeDialog v-model="accountUi.passwordVisible" />
    <div v-if="isRouteProgressVisible" class="route-progress" aria-hidden="true"></div>
  </header>
</template>

<style scoped>
.site-header {
  position: relative;
  background: var(--ph-surface);
}
/* 仅慢网异步路由切换超过 120ms 时浮现 2px 极细提示线，不改变顶栏高度。 */
.route-progress {
  position: absolute;
  left: 0;
  right: 0;
  bottom: 0;
  height: 2px;
  overflow: hidden;
  pointer-events: none;
  background: var(--ph-line);
}
.route-progress::after {
  content: '';
  position: absolute;
  inset: 0 auto 0 0;
  width: 38%;
  background: var(--ph-accent);
  animation: route-progress-slide 1.1s ease-in-out infinite;
}
@keyframes route-progress-slide {
  0% {
    transform: translateX(-100%);
  }
  100% {
    transform: translateX(360%);
  }
}
@media (prefers-reduced-motion: reduce) {
  .route-progress::after {
    width: 100%;
    animation: none;
    opacity: 0.7;
  }
}
.header-inner {
  width: min(1440px, calc(100% - 80px));
  /* 顶栏让出首屏高度给首页卡面，品牌与链接仍保持 44px 触控高度。 */
  min-height: 80px;
  margin: auto;
  display: flex;
  align-items: center;
  gap: 42px;
}
.brand {
  display: inline-flex;
  min-height: 44px;
  align-items: center;
  gap: 9px;
  flex-shrink: 0;
}
.primary-nav {
  display: flex;
  align-items: center;
  gap: 6px;
}
.primary-nav a {
  min-height: 44px;
  display: inline-flex;
  align-items: center;
  padding: 12px 15px;
  color: var(--ph-ink);
  font-size: 14px;
  font-weight: 550;
  white-space: nowrap;
  border-radius: 99px;
  border: 1px solid transparent;
  transition: background 0.2s;
}
/* 悬停只给浅灰底；当前页再加原框与字重，和首页分类选中一致，二者不再混淆。 */
.primary-nav a:hover,
.primary-nav a.is-active {
  background: var(--ph-soft);
}
.primary-nav a.is-active {
  border-color: var(--ph-line);
  font-weight: 650;
}
.nav-description {
  margin-left: 7px;
  color: var(--ph-muted);
  font-size: 12px;
  font-weight: 400;
}
.header-actions {
  margin-left: auto;
  display: flex;
  align-items: center;
  gap: 10px;
  flex-shrink: 0;
}
.account-trigger {
  display: flex;
  align-items: center;
  gap: 9px;
  min-height: 46px;
  cursor: pointer;
  border: 0;
  background: transparent;
  padding: 5px 8px;
  color: var(--ph-ink);
  border-radius: 99px;
}
.account-trigger:disabled {
  cursor: wait;
  opacity: 0.65;
}
.account-label {
  max-width: 150px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 13px;
}
.login-trigger {
  background: var(--ph-brand);
  color: var(--ph-on-brand);
  padding: 8px 20px;
}
.login-trigger:hover:not(:disabled) {
  background: var(--ph-brand-hover);
}
.account-avatar {
  display: none;
}
.account-chevron {
  font-size: 11px;
  color: var(--ph-muted);
}
.wake-notice,
.session-notice,
.account-notice {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 14px;
  padding: 12px 24px;
  background: var(--ph-cream);
  color: var(--ph-ink);
  font-size: 12px;
  line-height: 1.8;
}
.wake-notice.is-waking {
  background: var(--st-card-soft);
  border-bottom: 1px solid var(--st-line);
}
.wake-dot {
  width: 8px;
  height: 8px;
  border-radius: 99px;
  flex-shrink: 0;
  background: var(--st-accent);
  animation: wake-pulse 1.5s ease-in-out infinite;
}
@keyframes wake-pulse {
  0%,
  100% {
    opacity: 0.38;
    transform: scale(0.9);
  }
  50% {
    opacity: 1;
    transform: scale(1.15);
  }
}
@media (prefers-reduced-motion: reduce) {
  .wake-dot {
    animation: none;
    opacity: 1;
  }
}
.account-notice {
  background: var(--ph-pink-soft);
}
.wake-notice button,
.session-notice button,
.account-notice button {
  border: 0;
  background: none;
  color: var(--ph-accent-strong);
  cursor: pointer;
  text-decoration: underline;
  text-underline-offset: 4px;
  flex-shrink: 0;
  min-height: 32px;
}
@media (max-width: 1000px) {
  .header-inner {
    gap: 24px;
  }
  .nav-description {
    display: none;
  }
  .primary-nav a {
    padding: 12px;
  }
}
@media (max-width: 640px) {
  .header-inner {
    width: calc(100% - 40px);
    min-height: 72px;
    gap: 12px;
    flex-wrap: wrap;
    padding-top: 10px;
    padding-bottom: 6px;
  }
  .primary-nav {
    order: 3;
    flex-basis: 100%;
    justify-content: center;
    gap: 8px;
  }
  .primary-nav a {
    flex: 1;
    justify-content: center;
    padding: 10px;
    font-size: 13px;
  }
  .account-label {
    max-width: 95px;
    font-size: 12px;
  }
  .login-trigger {
    padding: 10px 16px;
  }
  .wake-notice,
  .session-notice,
  .account-notice {
    justify-content: flex-start;
    flex-wrap: wrap;
    gap: 8px;
    padding: 10px 20px;
  }
}
/* 320px 超窄屏收紧左右留白与按钮内边距，确保品牌、主题切换与登录同排显示不折行。 */
@media (max-width: 380px) {
  .header-inner {
    width: calc(100% - 28px);
    gap: 8px;
  }
  .header-actions {
    gap: 6px;
  }
  .login-trigger {
    padding: 8px 12px;
  }
}
</style>
