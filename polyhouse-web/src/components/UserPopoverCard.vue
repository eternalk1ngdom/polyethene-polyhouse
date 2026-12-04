<script setup lang="ts">
import { RouterLink } from 'vue-router'
import { computed } from 'vue'
import { ElButton, ElIcon } from 'element-plus'
import { ArrowRight, Setting, SwitchButton, User } from '@element-plus/icons-vue'
import type { UserProfile } from '../api/auth'
import { formatAccountNumber, userDisplayName, userRoleLabel } from '../utils/userPresentation'
import UserAvatar from './UserAvatar.vue'
import UserGrowthPanel from './UserGrowthPanel.vue'
import { useUserGrowthStore } from '../stores/useUserGrowthStore'
import { prefetchRoute } from '../utils/routePrefetch'

/** 卡片只展示已验证资料，账号请求由外部共享操作层负责。 */
interface Props {
  /** 同一个资料来源用于菜单和个人中心。 */
  profile: UserProfile
  /** 阻止重复退出及跨入口同时操作。 */
  busy: boolean
  /** 请求失败保留原资料并显示安全错误。 */
  error: string
}
/** 导航时关闭小窗，退出时交给共享账号操作。 */
interface Emits {
  (event: 'navigate'): void
  (event: 'logout'): void
}
const props = defineProps<Props>()
const emit = defineEmits<Emits>()
const growth = useUserGrowthStore()
const stats = computed(() => growth.summary ?? props.profile)
</script>

<template>
  <section class="user-card" aria-label="个人资料卡">
    <div class="card-cover" aria-hidden="true"><span>MY LITTLE SPACE</span></div>
    <div class="card-identity">
      <UserAvatar :name="userDisplayName(profile)" :src="profile.avatar" :size="64" />
      <h2>{{ userDisplayName(profile) }}</h2>
      <div class="identity-meta">
        <span class="role-badge">{{ userRoleLabel(profile.role) }}</span>
        <p class="username">@{{ profile.username }}</p>
      </div>
    </div>
    <dl class="card-stats">
      <div>
        <dt>等级</dt>
        <dd>Lv.{{ stats.level }}</dd>
      </div>
      <div>
        <dt>累计经验</dt>
        <dd>{{ formatAccountNumber(stats.experience) }}</dd>
      </div>
      <div>
        <dt>硬币</dt>
        <dd>{{ formatAccountNumber(stats.coins) }}</dd>
      </div>
    </dl>
    <UserGrowthPanel compact />
    <div class="menu-group">
      <RouterLink
        class="profile-link"
        to="/account"
        @pointerenter="prefetchRoute('/account')"
        @focus="prefetchRoute('/account')"
        @click="emit('navigate')"
        ><span
          ><ElIcon><User /></ElIcon>个人中心</span
        ><ElIcon class="link-arrow"><ArrowRight /></ElIcon
      ></RouterLink>
      <RouterLink
        v-if="
          (profile.role === 'OWNER' || profile.role === 'ADMIN') && !profile.passwordChangeRequired
        "
        class="profile-link"
        to="/manage"
        @click="emit('navigate')"
        ><span
          ><ElIcon aria-hidden="true"><Setting /></ElIcon
          >{{ profile.role === 'OWNER' ? '屋主工作台' : '管理中心' }}</span
        ><ElIcon class="link-arrow"><ArrowRight /></ElIcon
      ></RouterLink>
    </div>
    <p v-if="error" class="action-error" role="alert">{{ error }}</p>
    <div class="logout-wrap">
      <ElButton class="logout-button" text :loading="busy" @click="emit('logout')"
        ><ElIcon><SwitchButton /></ElIcon>退出登录</ElButton
      >
    </div>
  </section>
</template>

<style scoped>
.user-card {
  /* 浮层头像描边与外框背景对齐，深色下避免出现刺眼纯白环，同时不波及个人中心大头像。 */
  --ph-avatar-ring: var(--ph-popover-avatar-ring);
  color: var(--ph-ink);
  max-height: calc(100dvh - 130px);
  overflow-y: auto;
  overflow-x: hidden;
}
.card-cover {
  height: 62px;
  background: var(--ph-popover-cover-bg);
  border-radius: 11px;
  overflow: hidden;
  position: relative;
  padding: 11px 13px;
  text-align: right;
}
.card-cover::after {
  content: '';
  position: absolute;
  width: 104px;
  height: 104px;
  border: 1px solid var(--ph-popover-cover-ring);
  border-radius: 50%;
  right: -22px;
  top: -44px;
}
.card-cover span {
  font-size: 9px;
  letter-spacing: 1.3px;
  color: var(--ph-muted);
}
.card-identity {
  padding: 0 10px;
  text-align: center;
  margin-top: -32px;
  position: relative;
}
.card-identity h2 {
  font-size: 17px;
  font-weight: 600;
  margin: 6px 0 4px;
  overflow-wrap: anywhere;
}
.identity-meta {
  display: inline-flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: center;
  gap: 6px;
  max-width: 100%;
  margin: 0 0 12px;
}
.role-badge {
  display: inline-block;
  background: var(--ph-popover-badge-bg);
  color: var(--ph-ink);
  padding: 2px 7px;
  border-radius: 5px;
  font-size: 11px;
  font-weight: 500;
  flex-shrink: 0;
}
.username {
  color: var(--ph-muted);
  font-size: 11px;
  margin: 0;
  overflow-wrap: anywhere;
}
.card-stats {
  display: grid;
  grid-template-columns: 0.9fr 1.25fr 1.15fr;
  gap: 6px;
  margin: 0 4px 12px;
  text-align: center;
}
.card-stats > div {
  min-width: 0;
  display: flex;
  flex-direction: column-reverse;
  gap: 3px;
}
dt {
  color: var(--ph-muted);
  font-size: 11px;
}
dd {
  margin: 0;
  font-size: 15px;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
  overflow-wrap: anywhere;
}
.menu-group {
  margin: 0 4px;
  padding: 2px 0 6px;
  display: flex;
  flex-direction: column;
  gap: 2px;
}
.profile-link {
  min-height: 44px;
  padding: 10px;
  border-radius: 9px;
  border: 1px solid transparent;
  display: flex;
  align-items: center;
  justify-content: space-between;
  color: var(--ph-ink);
  font-size: 13px;
  font-weight: 500;
  transition:
    background-color 0.16s ease,
    border-color 0.16s ease;
}
.profile-link > span {
  display: inline-flex;
  align-items: center;
  gap: 9px;
}
.link-arrow {
  color: var(--ph-muted);
}
.profile-link:hover {
  background: var(--ph-popover-item-hover);
}
.profile-link:active {
  border-color: var(--ph-popover-border);
}
.profile-link:focus-visible,
.logout-button:focus-visible {
  outline-offset: 1px;
}
.action-error {
  font-size: 12px;
  color: var(--ph-danger-ink);
  line-height: 1.8;
  margin: 4px 0 8px;
  padding: 0 10px;
}
.logout-wrap {
  border-top: 1px solid var(--ph-popover-divider);
  margin: 0 4px;
  padding: 6px 0 2px;
}
.logout-button {
  width: 100%;
  margin: 0;
  min-height: 42px;
  padding: 0 10px;
  border-radius: 9px;
  justify-content: flex-start;
  color: var(--ph-muted);
  --el-fill-color-light: var(--ph-popover-logout-hover);
  --el-fill-color: var(--ph-popover-logout-hover);
  transition:
    background-color 0.16s ease,
    color 0.16s ease;
}
.logout-button:not(.is-disabled):hover {
  background: var(--ph-popover-logout-hover);
  color: var(--ph-danger-ink);
}
.logout-button .el-icon {
  margin-right: 9px;
}
</style>
