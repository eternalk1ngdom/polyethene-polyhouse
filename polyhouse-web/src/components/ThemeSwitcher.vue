<script setup lang="ts">
import { computed } from 'vue'
import { ElIcon, ElTooltip } from 'element-plus'
import { Monitor, Moon, Sunny } from '@element-plus/icons-vue'
import { useThemeStore } from '../stores/useThemeStore'
import {
  nextThemePreference,
  themeBriefSummary,
  themePreferenceLabel,
} from '../utils/theme'

const themeStore = useThemeStore()

const modeIcons = {
  system: Monitor,
  light: Sunny,
  dark: Moon,
} as const

const currentIcon = computed(() => modeIcons[themeStore.preference])

/** 鼠标停留 1 秒后展示当前模式的简短概述。 */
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
      :show-after="1000"
      :hide-after="0"
      :effect="themeStore.isDark ? 'light' : 'dark'"
    >
      <button
        class="theme-trigger"
        type="button"
        :aria-label="ariaLabel"
        @click="cycleTheme"
      >
        <ElIcon class="theme-trigger-icon" aria-hidden="true">
          <component :is="currentIcon" />
        </ElIcon>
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
.theme-trigger:hover {
  background: var(--ph-soft);
}
.theme-trigger:active {
  border-color: var(--ph-ink);
}
.theme-trigger-icon {
  font-size: 18px;
}
</style>
