import { createApp, watch } from 'vue'
import { createPinia } from 'pinia'
import 'element-plus/dist/index.css'
import 'element-plus/theme-chalk/dark/css-vars.css'

import App from './App.vue'
import router from './router'
import {
  setColdStartHandler,
  setPasswordChangeRequiredHandler,
  setUnauthorizedHandler,
} from './api'
import { useServiceWakeStore } from './stores/useServiceWakeStore'
import { useThemeStore } from './stores/useThemeStore'
import { useUserStore } from './stores/useUserStore'
import { useUserGrowthStore } from './stores/useUserGrowthStore'
import { preconnectApiOrigin } from './utils/routePrefetch'

// 跨源生产部署（如 GitHub Pages 对接 Render）提前完成 API 域名 DNS/TCP/TLS 握手，不发业务请求。
preconnectApiOrigin(import.meta.env?.VITE_API_BASE_URL)

const app = createApp(App)

const pinia = createPinia()
app.use(pinia)
app.use(router)

useThemeStore(pinia).init()
const userStore = useUserStore(pinia)
const growthStore = useUserGrowthStore(pinia)
const serviceWakeStore = useServiceWakeStore(pinia)
setUnauthorizedHandler(userStore.expireSession)
setPasswordChangeRequiredHandler(userStore.requirePasswordChange)
setColdStartHandler((error) => {
  serviceWakeStore.reportColdStartFailure(error)
})

// 云端后端从休眠唤醒就绪后，自动静默恢复挂起中的登录态与成长快照，不再要求用户二次手动刷新。
watch(
  () => serviceWakeStore.readyEpoch,
  async (epoch, previous) => {
    if (!epoch || epoch === previous) return
    if (userStore.token && !userStore.isLoggedIn) {
      await userStore.restoreSession()
      if (userStore.isLoggedIn && !userStore.requiresPasswordChange) {
        void growthStore.refresh()
      }
    } else if (
      userStore.isLoggedIn &&
      !userStore.requiresPasswordChange &&
      growthStore.status === 'error'
    ) {
      void growthStore.refresh()
    }
  },
)

app.mount('#app')

// 不阻塞首页渲染；恢复失败由状态栏提供重试，公开页面仍然可以浏览。
void userStore.restoreSession()
window.addEventListener('storage', (event: StorageEvent) => {
  if (event.key === 'polyhouse_token' || event.key === null) void userStore.syncStoredSession()
  // 其他页修改头像后重新读取服务端，不把 localStorage 中的头像或角色当作可信响应。
  else if (event.key === 'polyhouse_user' && userStore.isLoggedIn) void userStore.restoreSession()
})
document.addEventListener('visibilitychange', async () => {
  // 回到页面时核对最新身份，也让有效 Token 的跨日活跃奖励在服务端正常结算。
  if (document.visibilityState === 'visible') {
    const canConcurrentGrowth = userStore.isLoggedIn && !userStore.requiresPasswordChange
    const sessionTask = userStore.restoreSession()
    const growthTask = canConcurrentGrowth ? growthStore.refresh() : null
    await sessionTask
    if (userStore.isLoggedIn && !userStore.requiresPasswordChange) {
      await (growthTask ?? growthStore.refresh())
    } else if (growthTask) {
      await Promise.allSettled([growthTask])
    }
  }
})
