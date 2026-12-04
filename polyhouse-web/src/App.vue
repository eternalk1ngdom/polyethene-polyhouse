<script setup lang="ts">
import { watch } from 'vue'
import { RouterLink, RouterView } from 'vue-router'
import TopNavBar from './components/TopNavBar.vue'
import BrandLogo from './components/BrandLogo.vue'
import { useUserStore } from './stores/useUserStore'
import { readCoverHint } from './utils/profileCoverHint'
import { preloadOfficialCover } from './utils/profileCoverAssets'
import { prefetchRoute } from './utils/routePrefetch'

const userStore = useUserStore()

// 登录或 /api/auth/me 捎带官方卡面后，按当前视口断点静默预热解码，进入个人空间时直接命中缓存秒出。
watch(
  [
    () => userStore.user?.id,
    () => userStore.user?.equippedCover,
    () => userStore.requiresPasswordChange,
  ],
  ([userId, equippedCover, requiresPasswordChange]) => {
    if (!userId || !equippedCover || requiresPasswordChange) return
    if (readCoverHint(userId)?.localCoverEnabled === true) return
    void preloadOfficialCover(equippedCover)
  },
  { immediate: true },
)

/** Hash 路由下避免原生 #main-content 改写路由触发 404，直接将键盘焦点与视口移至主内容区。 */
function skipToMain(): void {
  const main = document.getElementById('main-content')
  main?.focus()
  main?.scrollIntoView({ behavior: 'auto', block: 'start' })
}
</script>

<template>
  <div class="app-shell">
    <a class="skip-link" href="#main-content" @click.prevent="skipToMain">跳到主要内容</a>
    <TopNavBar />
    <main id="main-content" class="main-content" tabindex="-1">
      <RouterView />
    </main>
    <footer class="site-footer">
      <RouterLink class="footer-brand" to="/" aria-label="聚妙屋首页"><BrandLogo /></RouterLink>
      <p>给日常一点灵感，给繁琐一个解法。</p>
      <RouterLink
        class="footer-link"
        to="/account"
        @pointerenter="prefetchRoute('/account')"
        @focus="prefetchRoute('/account')"
        >个人空间</RouterLink
      >
      <span class="version-note">Small tools. More possibilities.</span>
    </footer>
  </div>
</template>

<style scoped>
/* 方案二的全站语义色由外壳统一定义，弹窗和业务页共享，不改变账号或算法状态。 */
:global(:root) {
  --ph-font: 'Inter', 'Segoe UI', 'PingFang SC', 'Microsoft YaHei', sans-serif;
  font-family: var(--ph-font);
  color: var(--ph-ink);
  background: var(--ph-surface);
  font-synthesis: none;
  text-rendering: optimizeLegibility;
  -webkit-font-smoothing: antialiased;
  --ph-ink: #0d0c22;
  --ph-muted: #626274;
  --ph-line: #e6e6eb;
  --ph-brand: #0d0c22;
  --ph-on-brand: #ffffff;
  --ph-brand-hover: #25243b;
  --ph-accent: #ea4c89;
  --ph-accent-strong: #b52b62;
  --ph-surface: #ffffff;
  --ph-elevated: #ffffff;
  --ph-soft: #f7f7f9;
  --ph-cream: #f8f7f4;
  --ph-lilac: #e7e1f7;
  --ph-peach: #f5dfce;
  --ph-pink-soft: #fff0f6;
  --ph-selection-bg: #f8cde0;
  --ph-selection-ink: #0d0c22;
  --ph-shadow-pop: 0 12px 45px #0d0c2214;
  --ph-hit-bg: #fff0ba;
  --ph-hit-active: #fbd680;
  --ph-del-bg: #f3e8ef;
  --ph-success-ink: #1f7a45;
  --ph-danger-ink: #b42335;
  --ph-trend-cover: #deebf2;
  --ph-trend-cover-fade: none;
  --ph-trend-icon-bg: #deebf2;
  --ph-lilac-cover: #e7e1f7;
  --ph-peach-cover: #f5dfce;
  --ph-cover-placeholder-base: linear-gradient(118deg, #f3f1ee 0%, #ebe9f2 52%, #f5efe9 100%);
  --ph-cover-placeholder-shimmer: linear-gradient(
    110deg,
    transparent 20%,
    rgba(255, 255, 255, 0.52) 50%,
    transparent 80%
  );
  --ph-cta-hover-bg: #b52b62;
  --ph-art-filter: none;
  --ph-trend-art-filter: none;
  --ph-peach-art-filter: none;
  --ph-theme-system: #154e78;
  --ph-theme-light: #d98218;
  --ph-theme-dark: #4b5fa8;
  /* 右上角个人浮层卡语义色（浅色默认值）：淡紫柔粉氛围卡头 + 温润内嵌凹槽 + 微浮奖励牌。 */
  --ph-popover-bg: #ffffff;
  --ph-popover-border: #e5e5ec;
  --ph-popover-cover-bg:
    radial-gradient(ellipse 80% 110% at 88% 12%, rgba(234, 76, 137, 0.14) 0%, transparent 70%),
    linear-gradient(135deg, #f3effb 0%, #fbf5f8 100%);
  --ph-popover-cover-ring: rgba(234, 76, 137, 0.18);
  --ph-popover-avatar-ring: #ffffff;
  --ph-popover-badge-bg: #eceaf4;
  --ph-popover-well-bg: #f5f4f8;
  --ph-popover-well-border: #e8e7ef;
  --ph-popover-well-shadow: inset 0 1px 2px rgba(13, 12, 34, 0.04);
  --ph-popover-track-bg: #e4e3ec;
  --ph-popover-progress-fill: linear-gradient(90deg, #ea4c89 0%, #c8356f 100%);
  --ph-popover-progress-ink: #b52b62;
  --ph-popover-reward-bg: #ffffff;
  --ph-popover-reward-border: #e8e7ef;
  --ph-popover-reward-claimed-bg: #ffffff;
  --ph-popover-reward-claimed-border: #cce8d7;
  --ph-popover-divider: #ececf1;
  --ph-popover-item-hover: #f5f5f8;
  --ph-popover-logout-hover: #fef2f3;
  /* 星潮阅读模块与主站共享白底，同时用海蓝语义色维持独立报刊气质。 */
  --st-surface: #ffffff;
  --st-card: #ffffff;
  --st-card-soft: #f6f9fa;
  --st-card-hover: #edf5f7;
  --st-ink: #192743;
  --st-ink-deep: #142f46;
  --st-muted: #475c6b;
  --st-line: #d5dedf;
  --st-line-strong: #c8d5db;
  --st-accent: #154e78;
  --st-accent-solid: #173e55;
  --st-accent-solid-hover: #102d40;
  --st-on-accent: #ffffff;
  --st-link: #28566f;
  --st-pill-bg: #e4f0ee;
  --st-pill-ink: #1d4e5a;
  --st-star-bg: #ffe7a2;
  --st-star-ink: #473215;
  --st-sky: #cadbe8;
  --st-masthead-bg:
    radial-gradient(ellipse 68% 92% at 14% 26%, rgba(164, 211, 240, 0.34) 0%, transparent 72%),
    radial-gradient(ellipse 52% 84% at 88% 72%, rgba(250, 219, 174, 0.28) 0%, transparent 70%),
    linear-gradient(118deg, #ecf4fa 0%, #f5f8fb 52%, #fbf7ef 100%);
  --st-owner-masthead-bg:
    radial-gradient(ellipse 66% 90% at 12% 24%, rgba(132, 189, 226, 0.34) 0%, transparent 72%),
    radial-gradient(ellipse 52% 82% at 88% 74%, rgba(246, 206, 152, 0.24) 0%, transparent 70%),
    linear-gradient(118deg, #e5f0f8 0%, #f1f6fa 54%, #f9f5ec 100%);
  --st-warn-bg: #fff9e4;
  --st-warn-ink: #7d5312;
  --st-good-bg: #e3f4ed;
  --st-good-ink: #1c6042;
  --st-bad-bg: #fdece7;
  --st-bad-ink: #9c3b29;
  --st-signal-bg: linear-gradient(135deg, #eef1fc 0%, #f3ecfb 100%);
  --st-violet-bg: #efeaf8;
  --st-violet-ink: #513874;
  --st-teal-bg: #e2f5f4;
  --st-teal-ink: #13555e;
  --st-skeleton-a: #e8eff3;
  --st-skeleton-b: #f3f7f9;
  /* 星潮八大类语义色（浅色默认值），供暗色模式无闪烁覆盖。 */
  --st-cat-devtools-accent: #1e5575;
  --st-cat-devtools-bg: #e8f1f6;
  --st-cat-devtools-ink: #16435e;
  --st-cat-ai-agent-accent: #257e8c;
  --st-cat-ai-agent-bg: #e5f3f5;
  --st-cat-ai-agent-ink: #175762;
  --st-cat-ai-infra-accent: #c98a2b;
  --st-cat-ai-infra-bg: #fbf2de;
  --st-cat-ai-infra-ink: #7d5312;
  --st-cat-frontend-accent: #74589c;
  --st-cat-frontend-bg: #f1ebf8;
  --st-cat-frontend-ink: #513874;
  --st-cat-backend-accent: #3d5a99;
  --st-cat-backend-bg: #ebf0fa;
  --st-cat-backend-ink: #2b4273;
  --st-cat-desktop-accent: #c26551;
  --st-cat-desktop-bg: #faedea;
  --st-cat-desktop-ink: #843d2e;
  --st-cat-graphics-accent: #2e7d62;
  --st-cat-graphics-bg: #e7f4ef;
  --st-cat-graphics-ink: #1f5c47;
  --st-cat-other-accent: #738896;
  --st-cat-other-bg: #eef2f5;
  --st-cat-other-ink: #495d6b;
  --el-color-primary: #0d0c22;
  --el-color-primary-light-3: #555466;
  --el-color-primary-light-5: #8b8a98;
  --el-color-primary-light-7: #c2c1ca;
  --el-color-primary-light-8: #e2e1e7;
  --el-color-primary-light-9: #f7f7f9;
  --el-color-primary-dark-2: #25243b;
  --el-text-color-primary: #0d0c22;
  --el-text-color-regular: #515162;
  --el-border-color: #dddde5;
  --el-border-radius-base: 12px;
  --el-border-radius-small: 8px;
}
/* 深色模式：主站采用柔和深墨炭蓝，星潮切换为低蓝光深海夜读配色。 */
:global(html.dark) {
  --ph-ink: #eef0f6;
  --ph-muted: #a4a8bc;
  --ph-line: #2c3142;
  --ph-brand: #eef0f6;
  --ph-on-brand: #11131b;
  --ph-brand-hover: #d8dce8;
  --ph-accent: #f472a6;
  --ph-accent-strong: #ff8fbe;
  --ph-surface: #12141c;
  --ph-elevated: #191c27;
  --ph-soft: #222634;
  --ph-cream: #232531;
  --ph-lilac: #27223a;
  --ph-peach: #1c2438;
  --ph-pink-soft: rgba(244, 114, 166, 0.16);
  --ph-selection-bg: rgba(244, 114, 166, 0.34);
  --ph-selection-ink: #ffffff;
  --ph-shadow-pop: 0 16px 48px rgba(0, 0, 0, 0.55);
  --ph-hit-bg: rgba(245, 194, 76, 0.28);
  --ph-hit-active: rgba(245, 194, 76, 0.52);
  --ph-del-bg: rgba(236, 122, 166, 0.24);
  --ph-success-ink: #6ee7a8;
  --ph-danger-ink: #f87171;
  --ph-trend-cover: linear-gradient(
    180deg,
    #131f30 0%,
    #1a2b42 48%,
    #1f2c64 68%,
    #182252 80%,
    #11183c 100%
  );
  --ph-trend-cover-fade: linear-gradient(
    180deg,
    rgba(24, 34, 82, 0) 0%,
    rgba(22, 31, 76, 0.42) 34%,
    rgba(17, 24, 60, 0.92) 72%,
    #11183c 100%
  );
  --ph-trend-icon-bg: #1d3044;
  --ph-lilac-cover: linear-gradient(160deg, #211d36 0%, #161529 100%);
  --ph-peach-cover: linear-gradient(160deg, #1b2338 0%, #141a2b 100%);
  --ph-cover-placeholder-base: linear-gradient(118deg, #1d2130 0%, #242a3d 52%, #1f2435 100%);
  --ph-cover-placeholder-shimmer: linear-gradient(
    110deg,
    transparent 20%,
    rgba(255, 255, 255, 0.06) 50%,
    transparent 80%
  );
  --ph-cta-hover-bg: #d85a8f;
  --ph-art-filter: brightness(0.92) drop-shadow(0 10px 14px rgba(10, 8, 22, 0.4));
  --ph-trend-art-filter: brightness(0.86) saturate(0.86) contrast(1.04);
  --ph-peach-art-filter: hue-rotate(195deg) brightness(0.84) saturate(0.62) contrast(1.06)
    drop-shadow(0 12px 18px rgba(6, 8, 18, 0.55));
  --ph-theme-system: #7ec2eb;
  --ph-theme-light: #f5b942;
  --ph-theme-dark: #9ec5ff;
  --ph-popover-bg: #1d2130;
  --ph-popover-border: #32384d;
  --ph-popover-cover-bg:
    radial-gradient(ellipse 80% 110% at 88% 12%, rgba(244, 114, 166, 0.16) 0%, transparent 70%),
    linear-gradient(135deg, #2a243d 0%, #222638 100%);
  --ph-popover-cover-ring: rgba(244, 114, 166, 0.22);
  --ph-popover-avatar-ring: #1d2130;
  --ph-popover-badge-bg: #262b3d;
  --ph-popover-well-bg: #161924;
  --ph-popover-well-border: rgba(238, 240, 246, 0.06);
  --ph-popover-well-shadow: inset 0 1px 3px rgba(0, 0, 0, 0.28);
  --ph-popover-track-bg: #272c3e;
  --ph-popover-progress-fill: linear-gradient(90deg, #f472a6 0%, #ff8fbe 100%);
  --ph-popover-progress-ink: #f472a6;
  --ph-popover-reward-bg: #202536;
  --ph-popover-reward-border: #2e344a;
  --ph-popover-reward-claimed-bg: #1e2733;
  --ph-popover-reward-claimed-border: rgba(110, 231, 168, 0.22);
  --ph-popover-divider: rgba(238, 240, 246, 0.08);
  --ph-popover-item-hover: rgba(238, 240, 246, 0.065);
  --ph-popover-logout-hover: rgba(248, 113, 113, 0.11);
  --st-surface: #101924;
  --st-card: #152231;
  --st-card-soft: #1a2a3c;
  --st-card-hover: #21354b;
  --st-ink: #e6eef7;
  --st-ink-deep: #f2f7fc;
  --st-muted: #9bb0c2;
  --st-line: #24394e;
  --st-line-strong: #324d67;
  --st-accent: #6ab7e6;
  --st-accent-solid: #3b8ec2;
  --st-accent-solid-hover: #52a3d6;
  --st-on-accent: #0b1622;
  --st-link: #7ec2eb;
  --st-pill-bg: #1c3540;
  --st-pill-ink: #8ad5df;
  --st-star-bg: rgba(245, 200, 86, 0.2);
  --st-star-ink: #ffd978;
  --st-sky: #1d3044;
  --st-masthead-bg:
    radial-gradient(ellipse 68% 92% at 14% 26%, rgba(74, 152, 206, 0.22) 0%, transparent 72%),
    radial-gradient(ellipse 52% 84% at 88% 72%, rgba(214, 165, 96, 0.14) 0%, transparent 70%),
    linear-gradient(118deg, #132234 0%, #152536 52%, #192635 100%);
  --st-owner-masthead-bg:
    radial-gradient(ellipse 66% 90% at 12% 24%, rgba(66, 146, 202, 0.24) 0%, transparent 72%),
    radial-gradient(ellipse 52% 82% at 88% 74%, rgba(214, 165, 96, 0.14) 0%, transparent 70%),
    linear-gradient(118deg, #122132 0%, #152436 54%, #1a2634 100%);
  --st-warn-bg: rgba(245, 190, 72, 0.15);
  --st-warn-ink: #f5ca6d;
  --st-good-bg: rgba(74, 210, 148, 0.16);
  --st-good-ink: #7ee3b4;
  --st-bad-bg: rgba(242, 118, 96, 0.18);
  --st-bad-ink: #f9a292;
  --st-signal-bg: linear-gradient(
    135deg,
    rgba(84, 108, 198, 0.2) 0%,
    rgba(138, 98, 196, 0.2) 100%
  );
  --st-violet-bg: rgba(155, 126, 224, 0.22);
  --st-violet-ink: #cbb8f7;
  --st-teal-bg: rgba(72, 192, 198, 0.18);
  --st-teal-ink: #84dce0;
  --st-skeleton-a: #1a2a3c;
  --st-skeleton-b: #24384e;
  --st-cat-devtools-accent: #5ba9d4;
  --st-cat-devtools-bg: rgba(91, 169, 212, 0.18);
  --st-cat-devtools-ink: #9fd4f2;
  --st-cat-ai-agent-accent: #4ec0cf;
  --st-cat-ai-agent-bg: rgba(78, 192, 207, 0.18);
  --st-cat-ai-agent-ink: #8ee5ef;
  --st-cat-ai-infra-accent: #e5ad4c;
  --st-cat-ai-infra-bg: rgba(229, 173, 76, 0.18);
  --st-cat-ai-infra-ink: #f8cf7d;
  --st-cat-frontend-accent: #a68ad4;
  --st-cat-frontend-bg: rgba(166, 138, 212, 0.2);
  --st-cat-frontend-ink: #d4c1f5;
  --st-cat-backend-accent: #7396de;
  --st-cat-backend-bg: rgba(115, 150, 222, 0.2);
  --st-cat-backend-ink: #b2caf8;
  --st-cat-desktop-accent: #e48c78;
  --st-cat-desktop-bg: rgba(228, 140, 120, 0.2);
  --st-cat-desktop-ink: #fabdb0;
  --st-cat-graphics-accent: #57bc98;
  --st-cat-graphics-bg: rgba(87, 188, 152, 0.18);
  --st-cat-graphics-ink: #97e6c9;
  --st-cat-other-accent: #8fa6b5;
  --st-cat-other-bg: rgba(143, 166, 181, 0.18);
  --st-cat-other-ink: #c1d3df;
  --el-bg-color: #191c27;
  --el-bg-color-page: #12141c;
  --el-bg-color-overlay: #1d2130;
  --el-fill-color: #222634;
  --el-fill-color-light: #1e2230;
  --el-fill-color-lighter: #191c27;
  --el-fill-color-blank: #191c27;
  --el-color-primary: #eef0f6;
  --el-color-primary-light-3: #c7cbd8;
  --el-color-primary-light-5: #9da2b4;
  --el-color-primary-light-7: #4e546b;
  --el-color-primary-light-8: #363b4e;
  --el-color-primary-light-9: #232736;
  --el-color-primary-dark-2: #ffffff;
  --el-text-color-primary: #eef0f6;
  --el-text-color-regular: #c5c9d8;
  --el-text-color-secondary: #a4a8bc;
  --el-text-color-placeholder: #787d94;
  --el-border-color: #32374a;
  --el-border-color-light: #2a2f40;
  --el-border-color-lighter: #232736;
  --el-mask-color: rgba(8, 10, 16, 0.72);
}
:global(*) {
  box-sizing: border-box;
}
:global(body) {
  margin: 0;
  min-width: 280px;
}
:global(a) {
  color: inherit;
  text-decoration: none;
}
:global(button),
:global(input),
:global(select),
:global(textarea) {
  font: inherit;
}
:global(button:not(:disabled)),
:global(a) {
  -webkit-tap-highlight-color: transparent;
}
:global(a:focus-visible),
:global(button:focus-visible),
:global(summary:focus-visible),
:global([tabindex]:not(.el-input__inner, .el-select__input, .el-textarea__inner):focus-visible),
:global(select:focus-visible),
:global(textarea:not(.el-textarea__inner):focus-visible) {
  /* Element Plus 的内部输入由圆角外框/文本域自身 box-shadow 标示聚焦，避免再叠直角框。
     仅排除已核对的三类内部元素；原生控件、按钮、链接、折叠摘要和其他 tabindex 入口仍保留轮廓。 */
  outline: 3px solid var(--ph-accent-strong);
  outline-offset: 4px;
}
:global(::selection) {
  background: var(--ph-selection-bg);
  color: var(--ph-selection-ink);
}
:global(.el-button) {
  min-height: 44px;
  border-radius: 99px;
  font-weight: 500;
}
:global(.el-button.is-text) {
  border-radius: 10px;
}
/* 业务按钮保留原类型/禁用语义和独立键盘焦点，只统一鼠标反馈，避免改动首页特色搜索。 */
:global(.el-button--primary) {
  --el-button-text-color: var(--ph-on-brand);
  --el-button-hover-text-color: var(--ph-on-brand);
  --el-button-active-text-color: var(--ph-on-brand);
  --el-button-disabled-text-color: var(--ph-on-brand);
}
:global(.el-button--primary:not(.is-disabled):hover) {
  --el-button-hover-bg-color: var(--ph-brand-hover);
  --el-button-hover-border-color: var(--ph-brand-hover);
  --el-button-active-bg-color: var(--ph-brand-hover);
}
:global(.el-button:not(.is-disabled):active) {
  border-color: var(--ph-ink);
}
:global(.el-button--danger:not(.is-disabled):hover) {
  --el-button-hover-bg-color: var(--el-color-danger-dark-2);
  --el-button-hover-border-color: var(--el-color-danger-dark-2);
}
:global(.el-dialog) {
  border-radius: 22px;
}
:global(.el-popover.el-popper) {
  border-radius: 18px;
  border-color: var(--ph-line);
  box-shadow: var(--ph-shadow-pop);
}
:global(.el-popover.el-popper.account-popover) {
  padding: 10px;
  background: var(--ph-popover-bg);
  border-color: var(--ph-popover-border);
}
:global(.el-popover.el-popper.account-popover .el-popper__arrow::before) {
  background: var(--ph-popover-bg);
  border-color: var(--ph-popover-border);
}
:global(.el-input__wrapper) {
  transition: box-shadow 0.18s;
}
:global([id]) {
  scroll-margin-top: 24px;
}
@media (prefers-reduced-motion: reduce) {
  :global(*),
  :global(*::before),
  :global(*::after) {
    scroll-behavior: auto !important;
    animation-duration: 0.01ms !important;
    transition-duration: 0.01ms !important;
  }
}
.app-shell {
  min-height: 100dvh;
  display: flex;
  flex-direction: column;
}
.main-content {
  flex: 1;
  outline: none;
}
.skip-link {
  position: fixed;
  z-index: 3000;
  top: 12px;
  left: 20px;
  padding: 12px 20px;
  background: var(--ph-elevated);
  color: var(--ph-ink);
  border: 1px solid var(--ph-brand);
  border-radius: 99px;
  transform: translateY(-160%);
}
.skip-link:focus {
  transform: translateY(0);
}
.site-footer {
  width: min(1320px, calc(100% - 96px));
  margin: 72px auto 0;
  padding: 32px 0;
  border-top: 1px solid var(--ph-line);
  display: flex;
  align-items: center;
  gap: 28px;
  color: var(--ph-muted);
  font-size: 12px;
}
.footer-brand {
  display: inline-flex;
  min-height: 44px;
  align-items: center;
}
.site-footer p {
  margin: 0;
}
.footer-link {
  margin-left: auto;
  padding: 10px 0;
}
.version-note {
  font-size: 10px;
}
@media (max-width: 760px) {
  .site-footer {
    width: calc(100% - 40px);
    gap: 16px;
    flex-wrap: wrap;
    margin-top: 44px;
  }
  .site-footer p {
    order: 3;
    flex-basis: 100%;
  }
  .version-note {
    display: none;
  }
}
</style>
