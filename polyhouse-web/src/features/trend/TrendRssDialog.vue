<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue'
import { ElIcon } from 'element-plus'
import { Close, CopyDocument, Check, TopRight } from '@element-plus/icons-vue'
import { apiClient } from '../../api/index'
import { buildTrendRssUrl } from '../../core/trendRss'
import { categoryLabel, trendCategoryKeys } from './presentation'

interface Props {
  /** 浮层开关状态，由封面触发按钮控制。 */
  open: boolean
}

interface Emits {
  close: []
}

const props = defineProps<Props>()
const emit = defineEmits<Emits>()

const selectedCat = ref('')
const copied = ref(false)
const copyHint = ref('')
const guideOpen = ref(false)
const dialogEl = ref<HTMLElement | null>(null)
const urlInput = ref<HTMLInputElement | null>(null)
const closeButton = ref<HTMLButtonElement | null>(null)
let copiedTimer: ReturnType<typeof setTimeout> | undefined
let previousBodyOverflow: string | null = null

const guideSteps = [
  '点击上方「复制链接」，获取星潮专属更新地址。',
  '打开你常用的 RSS 阅读器（如 Follow、Feedly、Inoreader、NetNewsWire），点击「添加订阅」。',
  '粘贴刚刚复制的链接即可；之后榜单有新变化会自动推送，同榜日不重复打扰。',
] as const

const FOCUSABLE_SELECTOR =
  'a[href], button:not([disabled]), input:not([disabled]), select:not([disabled]), textarea:not([disabled]), [tabindex]:not([tabindex="-1"])'

const categoryOptions = trendCategoryKeys.map((key) => ({
  key,
  label: categoryLabel(key),
}))

const feedUrl = computed(() => {
  const baseUrl = typeof apiClient.defaults.baseURL === 'string' ? apiClient.defaults.baseURL : '/api'
  const origin = typeof window !== 'undefined' && window.location?.origin ? window.location.origin : ''
  return buildTrendRssUrl(baseUrl, origin, { cat: selectedCat.value || undefined })
})

function clearCopiedState() {
  if (copiedTimer !== undefined) {
    clearTimeout(copiedTimer)
    copiedTimer = undefined
  }
  copied.value = false
  copyHint.value = ''
}

function lockBodyScroll() {
  if (typeof document === 'undefined' || !document.body) return
  if (previousBodyOverflow === null) {
    previousBodyOverflow = document.body.style.overflow
  }
  document.body.style.overflow = 'hidden'
}

function unlockBodyScroll() {
  if (typeof document === 'undefined' || !document.body) return
  if (previousBodyOverflow !== null) {
    document.body.style.overflow = previousBodyOverflow
    previousBodyOverflow = null
  }
}

function trapTabFocus(event: KeyboardEvent) {
  const root = dialogEl.value
  if (!root || typeof root.querySelectorAll !== 'function') return
  const focusables = Array.from(root.querySelectorAll<HTMLElement>(FOCUSABLE_SELECTOR)).filter(
    (el) => el.offsetParent !== null || el === document.activeElement,
  )
  if (!focusables.length) return
  const first = focusables[0]!
  const last = focusables[focusables.length - 1]!
  const active = document.activeElement as HTMLElement | null
  if (event.shiftKey) {
    if (!active || active === first || !root.contains(active)) {
      event.preventDefault()
      last.focus()
    }
  } else if (!active || active === last || !root.contains(active)) {
    event.preventDefault()
    first.focus()
  }
}

function handleKeydown(event: KeyboardEvent) {
  if (!props.open) return
  if (event.key === 'Escape') {
    event.preventDefault()
    emit('close')
  } else if (event.key === 'Tab') {
    trapTabFocus(event)
  }
}

watch(
  () => props.open,
  async (visible) => {
    clearCopiedState()
    guideOpen.value = false
    if (visible) {
      lockBodyScroll()
      if (typeof window !== 'undefined') {
        window.addEventListener('keydown', handleKeydown)
      }
      await nextTick()
      if (typeof closeButton.value?.focus === 'function') {
        closeButton.value.focus({ preventScroll: true })
      }
    } else {
      unlockBodyScroll()
      if (typeof window !== 'undefined') {
        window.removeEventListener('keydown', handleKeydown)
      }
    }
  },
  { immediate: true },
)

watch(selectedCat, () => {
  clearCopiedState()
})

onBeforeUnmount(() => {
  clearCopiedState()
  unlockBodyScroll()
  if (typeof window !== 'undefined') {
    window.removeEventListener('keydown', handleKeydown)
  }
})

function selectCategory(event: Event) {
  const target = event.target as { value?: string } | null
  selectedCat.value = typeof target?.value === 'string' ? target.value : ''
}

function selectInput(event: FocusEvent) {
  const target = event.target
  if (target instanceof HTMLInputElement) {
    target.select()
  }
}

async function copyFeedUrl() {
  clearCopiedState()
  try {
    if (typeof navigator !== 'undefined' && navigator.clipboard?.writeText) {
      await navigator.clipboard.writeText(feedUrl.value)
      copied.value = true
      copyHint.value = '已复制！打开阅读器点「添加订阅」粘贴即可自动追更。'
      copiedTimer = setTimeout(() => {
        copied.value = false
      }, 2400)
      return
    }
  } catch {
    // 浏览器限制剪贴板权限时平滑回落至选中输入框，引导用户 Ctrl+C 复制。
  }
  urlInput.value?.focus()
  urlInput.value?.select()
  copyHint.value = '已全选订阅地址，请按 Ctrl+C（或长按）复制。'
}
</script>

<template>
  <Transition name="rss-fade">
    <div
      v-if="open"
      class="rss-backdrop"
      role="presentation"
      @click.self="emit('close')"
    >
      <div
        ref="dialogEl"
        class="rss-dialog"
        role="dialog"
        aria-modal="true"
        aria-labelledby="rss-dialog-title"
        aria-describedby="rss-dialog-desc"
      >
      <header class="rss-head">
        <div>
          <h2 id="rss-dialog-title">订阅星潮更新（RSS）</h2>
          <p id="rss-dialog-desc" class="rss-desc">
            把下方链接贴进常用阅读器，有新榜单会自动推送，不用每天手动刷网页（同榜日不重复打扰）。
          </p>
        </div>
        <button
          ref="closeButton"
          type="button"
          class="rss-close-btn"
          aria-label="关闭订阅更新浮层"
          @click="emit('close')"
        >
          <ElIcon aria-hidden="true"><Close /></ElIcon>
        </button>
      </header>

      <div class="rss-step-block">
        <label for="rss-category-select" class="rss-label">1. 选择想追更的内容</label>
        <select
          id="rss-category-select"
          :value="selectedCat"
          class="rss-select"
          aria-label="选择订阅技术赛道"
          @change="selectCategory"
        >
          <option value="">全站每日精选（全部赛道）</option>
          <option v-for="item in categoryOptions" :key="item.key" :value="item.key">
            仅订阅 · {{ item.label }}
          </option>
        </select>
      </div>

      <div class="rss-step-block">
        <label for="rss-url-field" class="rss-label">2. 复制专属链接，粘贴到阅读器</label>
        <div class="rss-url-row">
          <input
            id="rss-url-field"
            ref="urlInput"
            type="text"
            class="rss-url-input"
            :value="feedUrl"
            readonly
            aria-label="星潮 RSS 专属订阅地址"
            @focus="selectInput"
          />
          <button
            type="button"
            class="rss-copy-btn"
            :class="{ copied }"
            @click="copyFeedUrl"
          >
            <ElIcon aria-hidden="true">
              <Check v-if="copied" />
              <CopyDocument v-else />
            </ElIcon>
            <span>{{ copied ? '已复制' : '复制链接' }}</span>
          </button>
        </div>
      </div>

      <p v-if="copyHint" class="rss-hint" role="status">{{ copyHint }}</p>

      <footer class="rss-foot">
        <button
          type="button"
          class="rss-guide-toggle"
          :aria-expanded="guideOpen"
          aria-controls="rss-beginner-guide"
          @click="guideOpen = !guideOpen"
        >
          <span>第一次用？3 步完成订阅</span>
          <span class="rss-guide-caret" :class="{ open: guideOpen }" aria-hidden="true">▸</span>
        </button>

        <div v-if="guideOpen" id="rss-beginner-guide" class="rss-guide-panel">
          <ol class="rss-guide-list">
            <li v-for="(step, idx) in guideSteps" :key="idx">{{ step }}</li>
          </ol>
          <div class="rss-guide-extra">
            <span>含中文精读与直达链接 · 标准 RSS 2.0</span>
            <a
              class="rss-preview-link"
              :href="feedUrl"
              target="_blank"
              rel="noopener noreferrer"
            >
              查看原始源 (XML)
              <ElIcon aria-hidden="true"><TopRight /></ElIcon>
            </a>
          </div>
        </div>
      </footer>
    </div>
  </div>
  </Transition>
</template>

<style scoped>
.rss-backdrop {
  position: fixed;
  inset: 0;
  z-index: 1200;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 12px;
  background: rgba(15, 23, 36, 0.56);
  backdrop-filter: blur(3px);
}
.rss-dialog {
  width: min(460px, calc(100vw - 24px));
  max-width: 100%;
  padding: 20px 22px;
  border-radius: 16px;
  border: 1px solid var(--st-line-strong);
  background: var(--st-card);
  color: var(--st-ink);
  box-shadow: 0 20px 48px rgba(0, 0, 0, 0.28);
  display: flex;
  flex-direction: column;
  gap: 14px;
}
.rss-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
}
.rss-head h2 {
  margin: 0;
  font-size: 18px;
  font-weight: 650;
  color: var(--st-ink-deep);
  line-height: 1.3;
}
.rss-desc {
  margin: 6px 0 0;
  font-size: 13px;
  line-height: 1.55;
  color: var(--st-muted);
}
.rss-fade-enter-active {
  transition: opacity 0.16s ease;
}
.rss-fade-leave-active {
  transition: opacity 0.12s ease;
}
.rss-fade-enter-from,
.rss-fade-leave-to {
  opacity: 0;
}
.rss-fade-enter-active .rss-dialog {
  transition: transform 0.16s cubic-bezier(0.2, 0.8, 0.2, 1);
}
.rss-fade-leave-active .rss-dialog {
  transition: transform 0.12s ease;
}
.rss-fade-enter-from .rss-dialog,
.rss-fade-leave-to .rss-dialog {
  transform: scale(0.97) translateY(4px);
}
.rss-close-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 36px;
  height: 36px;
  flex: none;
  border-radius: 9px;
  border: 1px solid transparent;
  background: transparent;
  color: var(--st-muted);
  cursor: pointer;
  transition:
    background-color 0.14s ease,
    border-color 0.14s ease,
    color 0.14s ease;
}
.rss-close-btn:hover {
  background: var(--st-card-hover);
  color: var(--st-ink-deep);
}
.rss-close-btn:active {
  border-color: var(--st-accent);
}
.rss-close-btn:focus-visible {
  outline: none;
  border-color: var(--st-accent);
  box-shadow: inset 0 0 0 1px var(--st-accent);
}
.rss-step-block {
  display: flex;
  flex-direction: column;
  gap: 6px;
}
.rss-label {
  font-size: 12.5px;
  font-weight: 650;
  color: var(--st-ink);
}
.rss-select {
  height: 38px;
  padding: 0 10px;
  border-radius: 9px;
  border: 1px solid var(--st-line-strong);
  background-color: var(--st-card-soft);
  color: var(--st-ink);
  color-scheme: light dark;
  font-family: inherit;
  font-size: 13px;
  cursor: pointer;
  transition:
    background-color 0.14s ease,
    border-color 0.14s ease;
}
.rss-select:hover {
  background-color: var(--st-card-hover);
}
.rss-select:focus-visible {
  outline: none;
  border-color: var(--st-accent);
}
.rss-url-row {
  display: flex;
  align-items: stretch;
  gap: 8px;
}
.rss-url-input {
  flex: 1 1 auto;
  min-width: 0;
  height: 38px;
  padding: 0 11px;
  border-radius: 9px;
  border: 1px solid var(--st-line-strong);
  background: var(--st-card-soft);
  color: var(--st-ink);
  font-family: ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace;
  font-size: 12.5px;
}
.rss-url-input:focus-visible {
  outline: none;
  border-color: var(--st-accent);
}
.rss-copy-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 5px;
  height: 38px;
  padding: 0 15px;
  flex: none;
  white-space: nowrap;
  border-radius: 9px;
  border: 1px solid var(--st-accent-solid);
  background: var(--st-accent-solid);
  color: var(--st-on-accent);
  font-family: inherit;
  font-size: 13px;
  font-weight: 650;
  cursor: pointer;
  transition:
    background-color 0.14s ease,
    border-color 0.14s ease,
    color 0.14s ease;
}
.rss-copy-btn:hover {
  background: var(--st-accent-solid-hover);
  border-color: var(--st-accent-solid-hover);
}
.rss-copy-btn:active {
  border-color: var(--st-ink-deep);
}
.rss-copy-btn:focus-visible {
  outline: none;
  box-shadow:
    0 0 0 2px var(--st-card),
    0 0 0 4px var(--st-accent);
}
.rss-copy-btn.copied,
.rss-copy-btn.copied:hover {
  background: var(--st-good-bg);
  border-color: var(--st-good-ink);
  color: var(--st-good-ink);
}
.rss-hint {
  margin: 0;
  font-size: 12.5px;
  line-height: 1.5;
  color: var(--st-good-ink);
  font-weight: 550;
}
.rss-foot {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding-top: 10px;
  border-top: 1px solid var(--st-line);
  font-size: 12px;
  color: var(--st-muted);
}
.rss-guide-toggle {
  display: inline-flex;
  align-items: center;
  justify-content: space-between;
  width: 100%;
  min-height: 32px;
  padding: 2px 4px;
  border: 1px solid transparent;
  border-radius: 8px;
  background: transparent;
  color: var(--st-link);
  font-family: inherit;
  font-size: 12.5px;
  font-weight: 600;
  cursor: pointer;
  transition:
    background-color 0.14s ease,
    border-color 0.14s ease;
}
.rss-guide-toggle:hover {
  background: var(--st-card-soft);
}
.rss-guide-toggle:focus-visible {
  outline: none;
  border-color: var(--st-accent);
}
.rss-guide-caret {
  display: inline-block;
  transition: transform 0.14s ease;
}
.rss-guide-caret.open {
  transform: rotate(90deg);
}
.rss-guide-panel {
  padding: 10px 12px;
  border-radius: 10px;
  background: var(--st-card-soft);
  border: 1px solid var(--st-line);
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.rss-guide-list {
  margin: 0;
  padding-left: 18px;
  display: flex;
  flex-direction: column;
  gap: 5px;
  font-size: 12.5px;
  line-height: 1.55;
  color: var(--st-ink);
}
.rss-guide-extra {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 6px 10px;
  padding-top: 8px;
  border-top: 1px dashed var(--st-line);
  font-size: 11.5px;
  color: var(--st-muted);
}
.rss-preview-link {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  min-height: 28px;
  padding: 0 4px;
  color: var(--st-muted);
  font-weight: 600;
  text-decoration: none;
  white-space: nowrap;
}
.rss-preview-link:hover {
  color: var(--st-link);
  text-decoration: underline;
}
.rss-preview-link:focus-visible {
  outline: 2px solid var(--st-accent);
  outline-offset: 2px;
  border-radius: 4px;
}
</style>
