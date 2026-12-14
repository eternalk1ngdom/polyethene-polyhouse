import { createRouter, createWebHashHistory } from 'vue-router'
import HomeView from '../views/HomeView.vue'
import { toolRegistry } from '../config/toolRegistry'
import { starTide } from '../config/starTide'
import { needsAccountSectionRedirect, resolveAccountSection } from '../utils/accountSections'
import { routeLoaders } from '../utils/routePrefetch'
import { beginRouteProgress, endRouteProgress } from '../utils/routeProgress'

// 页面按需加载，并与意向预取共用同一组加载器；导航与卡片只读取注册表，不维护第二份入口列表。
const toolViews = {
  'poly-replace': routeLoaders['/replace'],
  'target-kb': routeLoaders['/targetkb'],
}

const router = createRouter({
  history: createWebHashHistory(import.meta.env.BASE_URL),
  routes: [
    { path: '/', name: 'home', component: HomeView, meta: { title: '日常小事，顺手一点' } },
    {
      path: starTide.route,
      name: starTide.name,
      component: routeLoaders['/trend'],
      meta: { title: `${starTide.title} · ${starTide.subtitle}` },
      children: [
        {
          path: ':date/:owner/:repo',
          name: 'star-tide-project',
          component: routeLoaders['/trend-detail'],
          meta: { title: '项目详情 · 星潮' },
        },
      ],
    },
    {
      path: starTide.ownerRoute,
      name: 'star-tide-owner',
      component: () => import('../views/TrendOwnerView.vue'),
      meta: { title: '星潮发布台' },
    },
    {
      path: '/account',
      name: 'account',
      component: routeLoaders['/account'],
      meta: { title: '个人中心' },
    },
    {
      path: '/manage',
      name: 'account-management',
      component: () => import('../views/AccountManagementView.vue'),
      meta: { title: '账号管理' },
    },
    {
      path: '/manage/reviews',
      name: 'profile-review',
      component: () => import('../views/ProfileReviewView.vue'),
      meta: { title: '资料审核' },
    },
    {
      path: '/manage/accounts',
      name: 'account-provisioning',
      component: () => import('../views/AccountProvisioningView.vue'),
      meta: { title: '屋主工作台' },
    },
    ...toolRegistry.map((tool) => {
      // 遗漏页面映射时及早报错，避免发布一个能点击却空白的工具入口。
      if (!(tool.code in toolViews)) throw new Error(`工具缺少页面映射：${tool.code}`)
      return {
        path: tool.route,
        name: tool.code,
        component: toolViews[tool.code as keyof typeof toolViews],
        meta: { title: `${tool.title} · ${tool.tag}` },
      }
    }),
    {
      path: '/:pathMatch(.*)*',
      name: 'not-found',
      component: () => import('../views/NotFoundView.vue'),
      meta: { title: '页面未找到' },
    },
  ],
  scrollBehavior(to, _from, savedPosition) {
    // 日报列表可能还在读取，交给页面在条目挂载后恢复滚动和键盘焦点。
    if (to.name === starTide.name && typeof to.query.at === 'string') return false
    // 浏览器后退优先恢复原位置，锚点等待已挂载的页面，普通切页回到顶部。
    if (savedPosition) return savedPosition
    // 分享片段的载入/清理属于同页来源选择，保留正在阅读的规则与按钮位置。
    if (to.name === 'poly-replace' && _from.name === 'poly-replace' && to.path === _from.path)
      return false
    // 个人分类只替换头部下方内容，不像跨页导航那样把用户送回页面顶端。
    if (to.name === 'account' && _from.name === 'account') return false
    // 审核分区也是同页只读切换，保留当前位置；跨工作区仍正常回顶。
    if (to.name === 'profile-review' && _from.name === 'profile-review') return false
    if (to.name === starTide.name && _from.name === starTide.name) return false
    // 星潮发布台 3 分区为同页 Tab 切换，保留滚动位置不硬跳页顶。
    if (to.name === 'star-tide-owner' && _from.name === 'star-tide-owner') return false
    if (to.path === '/' && (to.hash === '#tools' || to.hash === '#about')) {
      // 原生平滑滚动随距离自然缓入缓出；系统要求减少动态时立即定位，不强制播放动画。
      const behavior = window.matchMedia('(prefers-reduced-motion: reduce)').matches
        ? 'auto'
        : 'smooth'
      // 首页撤下独立说明区后，旧书签仍可直达工具列表之后的页脚。
      return { el: to.hash === '#about' ? '.site-footer' : to.hash, top: 24, behavior }
    }
    return { top: 0 }
  },
})

router.beforeEach((to, from) => {
  if (to.path !== from.path) beginRouteProgress()
  if (to.name === 'account' && needsAccountSectionRedirect(to.query.section, to.hash)) {
    return {
      name: 'account',
      query: { ...to.query, section: resolveAccountSection(to.query.section, to.hash) },
      hash: '',
      replace: true,
    }
  }
})

router.afterEach((to) => {
  endRouteProgress()
  const title = typeof to.meta.title === 'string' ? to.meta.title : '日常工具箱'
  document.title = `${title} · 聚妙屋 Polyhouse`
})

router.onError(() => {
  endRouteProgress()
})

export default router
