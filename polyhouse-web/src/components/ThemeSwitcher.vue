<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { ElIcon, ElPopover } from 'element-plus'
import { Check, Monitor, Moon, Sunny } from '@element-plus/icons-vue'
import { useThemeStore } from '../stores/useThemeStore'
import {
  THEME_OPTIONS,
  themePreferenceLabel,
  type ThemePreference,
} from '../utils/theme'

const themeStore = useThemeStore()
const route = useRoute()
const visible = ref(false)

const optionIcons = {
  system: Monitor,
  light: Sunny,
  dark: Moon,
} as const

const triggerLabel = computed(() => {
  const prefLabel = themePreferenceLabel(themeStore.preference)
  const activeLabel = themeStore.isDark ? '深色' : '浅色'
  if (themeStore.preference === 'system') {
    return `外观主题，当前：${prefLabel}（${activeLabel}）`
  }
  return `外观主题，当前：${prefLabel}`
})

function choose(value: ThemePreference): void {
  themeStore.setPreference(value)
  visible.value = false
}

watch(
  () => route.fullPath,
  () => {
    visible.value = false
  },
)
</script>

<template>
  <div class="theme-switcher" @keydown.esc="visible = false">
    <ElPopover
      v-model:visible="visible"
      trigger="click"
      width="232"
      placement="bottom-end"
      :teleported="false"
    >
      <template #reference>
        <button
          class="theme-trigger"
          type="button"
          :aria-label="triggerLabel"
          :title="triggerLabel"
          :aria-expanded="visible"
        >
          <ElIcon class="theme-trigger-icon" aria-hidden="true">
            <Moon v-if="themeStore.isDark" />
            <Sunny v-else />
          </ElIcon>
        </button>
      </template>

      <div class="theme-menu" role="group" aria-label="选择外观主题">
        <p class="theme-menu-title">外观主题</p>
        <button
          v-for="option in THEME_OPTIONS"
          :key="option.value"
          type="button"
          class="theme-option"
          :class="{ selected: themeStore.preference === option.value }"
          :aria-pressed="themeStore.preference === option.value"
          @click="choose(option.value)"
        >
          <ElIcon class="theme-option-icon" aria-hidden="true">
            <component :is="optionIcons[option.value]" />
          </ElIcon>
          <span class="theme-option-body">
            <span class="theme-option-label">{{ option.label }}</span>
            <span class="theme-option-desc">{{ option.description }}</span>
          </span>
          <ElIcon
            v-if="themeStore.preference === option.value"
            class="theme-option-check"
            aria-hidden="true"
          >
            <Check />
          </ElIcon>
        </button>
      </div>
    </ElPopover>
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
.theme-menu {
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.theme-menu-title {
  margin: 0 0 4px;
  padding: 2px 8px 6px;
  font-size: 12px;
  font-weight: 600;
  color: var(--ph-muted);
  border-bottom: 1px solid var(--ph-line);
}
.theme-option {
  width: 100%;
  min-height: 44px;
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 9px 10px;
  border: 1px solid transparent;
  border-radius: 12px;
  background: transparent;
  color: var(--ph-ink);
  text-align: left;
  cursor: pointer;
  transition:
    background 0.16s,
    border-color 0.16s;
}
.theme-option:hover {
  background: var(--ph-soft);
}
.theme-option:active {
  border-color: var(--ph-ink);
}
.theme-option.selected {
  background: var(--ph-soft);
  border-color: var(--ph-line);
}
.theme-option-icon {
  font-size: 16px;
  color: var(--ph-muted);
  flex-shrink: 0;
}
.theme-option.selected .theme-option-icon {
  color: var(--ph-ink);
}
.theme-option-body {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
  flex: 1;
}
.theme-option-label {
  font-size: 13px;
  font-weight: 600;
  line-height: 1.3;
}
.theme-option-desc {
  font-size: 11px;
  color: var(--ph-muted);
  line-height: 1.4;
}
.theme-option-check {
  font-size: 14px;
  color: var(--ph-accent-strong);
  flex-shrink: 0;
}
</style>
