<script setup lang="ts">
import { computed } from 'vue'
import { ElTooltip } from 'element-plus'
import { useThemeStore } from '../stores/useThemeStore'
import {
  nextThemePreference,
  themeBriefSummary,
  themePreferenceLabel,
} from '../utils/theme'

const themeStore = useThemeStore()

/** 鼠标停留 0.5 秒后展示当前模式的简短概述。 */
const tooltipContent = computed(() =>
  themeBriefSummary(themeStore.preference, themeStore.resolved),
)

/** 屏幕阅读器文案交代当前模式与下一次点击将切换到的模式。 */
const ariaLabel = computed(() => {
  const next = nextThemePreference(themeStore.preference)
  return `${tooltipContent.value}，点击切换至${themePreferenceLabel(next)}`
})

function cycleTheme(): void {
  themeStore.setPreference(nextThemePreference(themeStore.preference))
}
</script>

<template>
  <div class="theme-switcher">
    <ElTooltip
      :content="tooltipContent"
      placement="bottom"
      :show-after="500"
      :hide-after="0"
      :effect="themeStore.isDark ? 'light' : 'dark'"
    >
      <button
        class="theme-trigger"
        :class="`is-${themeStore.preference}`"
        type="button"
        :aria-label="ariaLabel"
        @click="cycleTheme"
      >
        <!-- 跟随系统：左右对半明暗圆环，一眼表达随设备自动切换。 -->
        <svg
          v-if="themeStore.preference === 'system'"
          class="theme-glyph"
          viewBox="0 0 24 24"
          width="19"
          height="19"
          fill="none"
          stroke="currentColor"
          stroke-width="1.8"
          stroke-linecap="round"
          stroke-linejoin="round"
          aria-hidden="true"
        >
          <circle cx="12" cy="12" r="8.5" />
          <path d="M12 3.5a8.5 8.5 0 0 1 0 17z" fill="currentColor" stroke="none" />
        </svg>
        <!-- 浅色模式：细线暖阳。 -->
        <svg
          v-else-if="themeStore.preference === 'light'"
          class="theme-glyph"
          viewBox="0 0 24 24"
          width="19"
          height="19"
          fill="none"
          stroke="currentColor"
          stroke-width="1.8"
          stroke-linecap="round"
          stroke-linejoin="round"
          aria-hidden="true"
        >
          <circle cx="12" cy="12" r="4" />
          <path
            d="M12 2.5v2.2M12 19.3v2.2M4.9 4.9l1.6 1.6M17.5 17.5l1.6 1.6M2.5 12h2.2M19.3 12h2.2M4.9 19.1l1.6-1.6M17.5 6.5l1.6-1.6"
          />
        </svg>
        <!-- 深色模式：弯月配微星。 -->
        <svg
          v-else
          class="theme-glyph"
          viewBox="0 0 24 24"
          width="19"
          height="19"
          fill="none"
          stroke="currentColor"
          stroke-width="1.8"
          stroke-linecap="round"
          stroke-linejoin="round"
          aria-hidden="true"
        >
          <path d="M19.5 14.5A7.5 7.5 0 0 1 9.5 4.5a7.5 7.5 0 1 0 10 10Z" />
          <path d="M17.2 5.2v2.6M15.9 6.5h2.6" stroke-width="1.6" />
        </svg>
      </button>
    </ElTooltip>
  </div>
</template>

<style scoped>
.theme-switcher {
  display: inline-flex;
  align-items: center;
  flex-shrink: 0;
}
.theme-trigger {
  width: 44px;
  height: 44px;
  display: inline-grid;
  place-items: center;
  border-radius: 50%;
  border: 1px solid var(--ph-line);
  background: var(--ph-surface);
  color: var(--ph-ink);
  cursor: pointer;
  transition:
    background 0.2s,
    border-color 0.2s,
    color 0.2s;
}
.theme-trigger.is-system {
  color: var(--ph-theme-system);
}
.theme-trigger.is-light {
  color: var(--ph-theme-light);
}
.theme-trigger.is-dark {
  color: var(--ph-theme-dark);
}
.theme-trigger:hover {
  background: var(--ph-soft);
}
.theme-trigger:active {
  border-color: var(--ph-ink);
}
.theme-glyph {
  display: block;
}
</style>
