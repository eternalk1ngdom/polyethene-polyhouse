<script setup lang="ts">
/**
 * 通用可复用归档期号选择器（零业务耦合，与 ArchiveDatePicker 共用 --adp-* 语义变量体系）。
 *
 * 适用场景：周榜、月榜、年度风向等离散归档期号切换，彻底替代风格割裂的原生 <select>。
 * 核心能力：
 * 1. 与 ArchiveDatePicker 100% 同源的外壳（标准体 44px 高、10px 圆角、彩色小日历 SVG 图标、左右竖线步进）
 *    及 36px 紧凑体（size="compact"，贴合年度风向分段胶囊高度）；
 * 2. 桌面端（> 640px）自动防溢出 Popover + 手机端（≤ 640px）底部抽屉 Bottom Sheet；
 * 3. 多期支持按年份/分组归类与「最新」微标；仅 1 期或 0 期自动隐藏步进箭头进入无噪安静态，全域禁用采用平静 cursor: default；
 * 4. 完整键盘无障碍（ArrowUp/Down/Home/End 移动选项、Esc 关闭并精准还原焦点至触发按钮），浮层关闭立即解绑全局监听。
 */
import { computed, nextTick, onBeforeUnmount, onMounted, ref, useId, watch } from 'vue'
import { ElIcon } from 'element-plus'
import { ArrowDown, ArrowLeft, ArrowRight, Close } from '@element-plus/icons-vue'

/** 单个可选归档期号项 */
export interface ArchivePeriodOption {
  /** 期号唯一值（如 2026-W51 / 2026-12 / 2026） */
  value: string
  /** 面向读者的可读文案（如 2026 第 51 周 / 2026 年 12 月 / 2026 年） */
  label: string
  /** 可选分组标题（如 2026 年）；仅当列表存在 2 个及以上分组时自动展示分组头 */
  group?: string
  /** 可选克制短标（如「最新」） */
  badge?: string
}

/** 公共归档期号选择器入参契约 */
export interface ArchivePeriodPickerProps {
  /** 当前选中期号值 */
  modelValue: string
  /** 可选期号列表（默认按最新在前降序排列） */
  options: readonly ArchivePeriodOption[]
  /** 尺寸规格：default（44px，与 ArchiveDatePicker 同高）/ compact（36px，贴合年度切换栏） */
  size?: 'default' | 'compact'
  /** 列表排序方向：desc 表示 index 0 为最新一期（默认）；asc 表示 index 0 为最早一期 */
  order?: 'desc' | 'asc'
  /** 是否允许展示左右快速步进按钮（仅 0/1 期时仍自动隐藏进入无噪安静态） */
  showStepButtons?: boolean
  /** 是否禁用整个选择器 */
  disabled?: boolean
  /** 浮层水平对齐方式：auto 根据视口右侧余量自动防溢出 */
  align?: 'auto' | 'left' | 'right'
  /** 无障碍语义名称 */
  ariaLabel?: string
  /** 浮层标题（手机端底部抽屉及桌面浮层顶部提示） */
  panelTitle?: string
  /** 尚无任何归档期号时的占位文案 */
  placeholder?: string
  /** 左侧「更早一期」按钮无障碍文案 */
  olderLabel?: string
  /** 右侧「更新一期」按钮无障碍文案 */
  newerLabel?: string
  /** 浮层底部量词（如「期周榜」「期月榜」「个年度」） */
  unitLabel?: string
}

interface Emits {
  'update:modelValue': [value: string]
}

interface PeriodOptionGroup {
  title: string
  items: ArchivePeriodOption[]
}

const props = withDefaults(defineProps<ArchivePeriodPickerProps>(), {
  size: 'default',
  order: 'desc',
  showStepButtons: true,
  disabled: false,
  align: 'auto',
  ariaLabel: '归档期号选择',
  panelTitle: '选择归档期号',
  placeholder: '暂无期号',
  olderLabel: '查看更早一期',
  newerLabel: '查看更新一期',
  unitLabel: '期归档',
})

const emit = defineEmits<Emits>()

const PANEL_WIDTH_PX = 276
const VIEWPORT_EDGE_GAP_PX = 12
const COMPACT_MEDIA_QUERY = '(max-width: 640px)'

const panelId = `app-panel-${useId()}`
const rootRef = ref<HTMLElement>()
const triggerRef = ref<HTMLButtonElement>()
const panelRef = ref<HTMLElement>()

const open = ref(false)
const alignRight = ref(props.align === 'right')
const isCompactViewport = ref(false)

let compactMediaList: MediaQueryList | null = null
let outsideListenerActive = false

const currentIndex = computed(() => {
  if (!props.options.length) return -1
  const exact = props.options.findIndex((item) => item.value === props.modelValue)
  return exact >= 0 ? exact : 0
})

const activeOption = computed<ArchivePeriodOption | null>(() => {
  if (currentIndex.value < 0) return null
  return props.options[currentIndex.value] ?? null
})

const displayLabel = computed(() => activeOption.value?.label ?? props.placeholder)

/** 仅有 0 或 1 期归档时自动隐藏外层左右翻期按钮，进入无噪安静态。 */
const renderStepButtons = computed(() => props.showStepButtons && props.options.length > 1)

const olderIndex = computed(() => {
  const idx = currentIndex.value
  if (idx < 0) return -1
  return props.order === 'desc' ? idx + 1 : idx - 1
})

const newerIndex = computed(() => {
  const idx = currentIndex.value
  if (idx < 0) return -1
  return props.order === 'desc' ? idx - 1 : idx + 1
})

const canStepOlder = computed(
  () =>
    !props.disabled &&
    olderIndex.value >= 0 &&
    olderIndex.value < props.options.length,
)

const canStepNewer = computed(
  () =>
    !props.disabled &&
    newerIndex.value >= 0 &&
    newerIndex.value < props.options.length,
)

const triggerDisabled = computed(() => props.disabled || props.options.length === 0)

/** 当选项中存在 2 个及以上不同分组时启用分组展示，避免单一年份下出现冗余分组头。 */
const optionGroups = computed<PeriodOptionGroup[]>(() => {
  const list = props.options
  if (!list.length) return []
  const distinctGroups = new Set(list.map((item) => item.group?.trim() ?? '').filter(Boolean))
  if (distinctGroups.size < 2) {
    return [{ title: '', items: [...list] }]
  }
  const map = new Map<string, ArchivePeriodOption[]>()
  for (const item of list) {
    const title = item.group?.trim() || '其他'
    const bucket = map.get(title)
    if (bucket) bucket.push(item)
    else map.set(title, [item])
  }
  return Array.from(map.entries()).map(([title, items]) => ({ title, items }))
})

const footerSummary = computed(() => {
  const count = props.options.length
  if (count <= 0) return '暂无已归档期号'
  if (count === 1) return `当前仅归档 1 ${props.unitLabel}`
  return `共 ${count} ${props.unitLabel}`
})

function updatePanelAlignment(): void {
  if (props.align === 'right') {
    alignRight.value = true
    return
  }
  if (props.align === 'left') {
    alignRight.value = false
    return
  }
  if (typeof window === 'undefined' || !rootRef.value) return
  const rect = rootRef.value.getBoundingClientRect()
  const overflowRight = rect.left + PANEL_WIDTH_PX + VIEWPORT_EDGE_GAP_PX > window.innerWidth
  const roomOnLeft = rect.right >= PANEL_WIDTH_PX + VIEWPORT_EDGE_GAP_PX
  alignRight.value = overflowRight && roomOnLeft
}

function focusOptionByValue(value: string): void {
  void nextTick(() => {
    const panel = panelRef.value
    if (typeof panel?.querySelector !== 'function') return
    const buttons = Array.from(panel.querySelectorAll<HTMLButtonElement>('button[data-period-value]'))
    const target = buttons.find((btn) => btn.dataset.periodValue === value) ?? buttons[0]
    if (typeof target?.focus === 'function') target.focus()
  })
}

function openPanel(): void {
  if (triggerDisabled.value || open.value) return
  updatePanelAlignment()
  open.value = true
  const focusTarget = activeOption.value?.value ?? props.options[0]?.value ?? ''
  if (focusTarget) focusOptionByValue(focusTarget)
}

function closePanel(restoreFocus: boolean): void {
  if (!open.value) return
  open.value = false
  if (restoreFocus) {
    void nextTick(() => {
      if (typeof triggerRef.value?.focus === 'function') {
        triggerRef.value.focus()
      }
    })
  }
}

function togglePanel(): void {
  if (open.value) closePanel(true)
  else openPanel()
}

function selectOption(option: ArchivePeriodOption): void {
  if (props.disabled) return
  if (option.value !== props.modelValue) {
    emit('update:modelValue', option.value)
  }
  closePanel(true)
}

function step(direction: 'older' | 'newer'): void {
  const targetIdx = direction === 'older' ? olderIndex.value : newerIndex.value
  const allowed = direction === 'older' ? canStepOlder.value : canStepNewer.value
  if (!allowed) return
  const target = props.options[targetIdx]
  if (target) emit('update:modelValue', target.value)
}

function onTriggerKeydown(event: KeyboardEvent): void {
  if (triggerDisabled.value) return
  if (event.key === 'ArrowDown' || event.key === 'ArrowUp') {
    event.preventDefault()
    if (!open.value) openPanel()
  } else if (event.key === 'Escape' && open.value) {
    event.preventDefault()
    event.stopPropagation()
    closePanel(true)
  }
}

function onPanelKeydown(event: KeyboardEvent): void {
  if (event.key === 'Escape') {
    event.preventDefault()
    event.stopPropagation()
    closePanel(true)
    return
  }
  const panel = panelRef.value
  if (typeof panel?.querySelectorAll !== 'function') return
  const buttons = Array.from(panel.querySelectorAll<HTMLButtonElement>('button[data-period-value]'))
  if (!buttons.length) return
  const activeEl = typeof document !== 'undefined' ? document.activeElement : null
  const idx = buttons.indexOf(activeEl as HTMLButtonElement)
  if (event.key === 'ArrowDown') {
    event.preventDefault()
    buttons[(idx + 1 + buttons.length) % buttons.length]?.focus()
  } else if (event.key === 'ArrowUp') {
    event.preventDefault()
    buttons[(idx - 1 + buttons.length) % buttons.length]?.focus()
  } else if (event.key === 'Home') {
    event.preventDefault()
    buttons[0]?.focus()
  } else if (event.key === 'End') {
    event.preventDefault()
    buttons[buttons.length - 1]?.focus()
  }
}

function onOutsidePointerDown(event: PointerEvent): void {
  const target = event.target as Node | null
  if (target && typeof rootRef.value?.contains === 'function' && rootRef.value.contains(target)) {
    return
  }
  closePanel(false)
}

function onOutsideFocusIn(event: FocusEvent): void {
  if (!open.value || isCompactViewport.value) return
  const target = event.target as Node | null
  if (target && typeof rootRef.value?.contains === 'function' && rootRef.value.contains(target)) {
    return
  }
  closePanel(false)
}

function onOutsideKeydown(event: KeyboardEvent): void {
  if (!open.value || event.key !== 'Escape') return
  event.preventDefault()
  closePanel(true)
}

function bindOutsideListener(): void {
  if (outsideListenerActive || typeof document === 'undefined') return
  document.addEventListener('pointerdown', onOutsidePointerDown)
  document.addEventListener('focusin', onOutsideFocusIn)
  document.addEventListener('keydown', onOutsideKeydown)
  outsideListenerActive = true
}

function unbindOutsideListener(): void {
  if (!outsideListenerActive || typeof document === 'undefined') return
  document.removeEventListener('pointerdown', onOutsidePointerDown)
  document.removeEventListener('focusin', onOutsideFocusIn)
  document.removeEventListener('keydown', onOutsideKeydown)
  outsideListenerActive = false
}

watch(open, (isOpen) => {
  if (isOpen) bindOutsideListener()
  else unbindOutsideListener()
})

watch(
  () => props.options.length,
  (count) => {
    if (count === 0 && open.value) closePanel(false)
  },
)

function syncCompactViewport(event?: MediaQueryListEvent): void {
  isCompactViewport.value = event ? event.matches : Boolean(compactMediaList?.matches)
}

onMounted(() => {
  if (typeof window !== 'undefined' && typeof window.matchMedia === 'function') {
    compactMediaList = window.matchMedia(COMPACT_MEDIA_QUERY)
    syncCompactViewport()
    compactMediaList.addEventListener?.('change', syncCompactViewport)
  }
})

onBeforeUnmount(() => {
  unbindOutsideListener()
  compactMediaList?.removeEventListener?.('change', syncCompactViewport)
  compactMediaList = null
})
</script>

<template>
  <div
    ref="rootRef"
    class="app-root"
    :class="{
      'is-compact': size === 'compact',
      'is-open': open,
      'is-disabled': triggerDisabled,
    }"
  >
    <div
      class="app-trigger-group"
      :class="{ 'is-solo': !renderStepButtons }"
      role="group"
      :aria-label="ariaLabel"
    >
      <button
        v-if="renderStepButtons"
        type="button"
        class="app-step-btn app-step-prev"
        :aria-label="olderLabel"
        :title="canStepOlder ? olderLabel : '已是归档最早一期'"
        :disabled="!canStepOlder"
        @click="step('older')"
      >
        <ElIcon aria-hidden="true"><ArrowLeft /></ElIcon>
      </button>

      <button
        ref="triggerRef"
        type="button"
        class="app-main-btn"
        :class="{ 'is-open': open }"
        :disabled="triggerDisabled"
        :aria-expanded="open"
        aria-haspopup="dialog"
        :aria-controls="open ? panelId : undefined"
        :aria-label="`${ariaLabel}：当前 ${displayLabel}`"
        :title="
          triggerDisabled
            ? displayLabel
            : open
              ? `收起${panelTitle}`
              : `${panelTitle}（当前 ${displayLabel}）`
        "
        @click="togglePanel"
        @keydown="onTriggerKeydown"
      >
        <!-- 与 ArchiveDatePicker 100% 同源的 16px 彩色撕页日历矢量图标，确保三榜顶栏高度与视觉基因完全一致 -->
        <span class="app-cal-icon" aria-hidden="true">
          <svg viewBox="0 0 20 20" width="16" height="16" fill="none" focusable="false">
            <rect
              x="2.25"
              y="4"
              width="15.5"
              height="13.75"
              rx="3"
              fill="#ffffff"
              stroke="#b4c6d4"
              stroke-width="1.25"
            />
            <path d="M2.25 7a3 3 0 0 1 3-3h9.5a3 3 0 0 1 3 3v1.6H2.25V7Z" fill="#e2574c" />
            <rect x="5.75" y="2" width="2" height="3.6" rx="1" fill="#4f677a" />
            <rect x="12.25" y="2" width="2" height="3.6" rx="1" fill="#4f677a" />
            <rect x="4.8" y="10.3" width="2.3" height="2" rx="0.6" fill="#7d95a8" />
            <rect x="8.85" y="10.3" width="2.3" height="2" rx="0.6" fill="#7d95a8" />
            <rect x="12.9" y="10.3" width="2.3" height="2" rx="0.6" fill="#e2574c" />
            <rect x="4.8" y="13.6" width="2.3" height="2" rx="0.6" fill="#7d95a8" />
            <rect x="8.85" y="13.6" width="2.3" height="2" rx="0.6" fill="#7d95a8" />
            <rect x="12.9" y="13.6" width="2.3" height="2" rx="0.6" fill="#b7c8d6" />
          </svg>
        </span>
        <span class="app-main-label">{{ displayLabel }}</span>
        <ElIcon
          v-if="options.length > 1"
          class="app-caret"
          :class="{ rotated: open }"
          aria-hidden="true"
        >
          <ArrowDown />
        </ElIcon>
      </button>

      <button
        v-if="renderStepButtons"
        type="button"
        class="app-step-btn app-step-next"
        :aria-label="newerLabel"
        :title="canStepNewer ? newerLabel : '已是最新一期'"
        :disabled="!canStepNewer"
        @click="step('newer')"
      >
        <ElIcon aria-hidden="true"><ArrowRight /></ElIcon>
      </button>
    </div>

    <div v-if="open" class="app-backdrop" aria-hidden="true" @click="closePanel(true)" />

    <div
      v-if="open"
      :id="panelId"
      ref="panelRef"
      class="app-panel"
      :class="{ 'is-align-right': alignRight }"
      role="dialog"
      aria-modal="true"
      :aria-label="panelTitle"
      @keydown="onPanelKeydown"
    >
      <div class="app-sheet-handle" aria-hidden="true" />

      <div class="app-panel-head">
        <span class="app-panel-title">{{ panelTitle }}</span>
        <button
          type="button"
          class="app-close-btn"
          aria-label="关闭期号选择面板"
          @click="closePanel(true)"
        >
          <ElIcon aria-hidden="true"><Close /></ElIcon>
        </button>
      </div>

      <div class="app-option-scroll" role="listbox" :aria-label="panelTitle">
        <div v-for="group in optionGroups" :key="group.title || '__flat__'" class="app-option-group">
          <div v-if="group.title" class="app-group-title">{{ group.title }}</div>
          <div class="app-option-list">
            <button
              v-for="item in group.items"
              :key="item.value"
              type="button"
              role="option"
              class="app-option-btn"
              :class="{ 'is-selected': item.value === activeOption?.value }"
              :data-period-value="item.value"
              :aria-selected="item.value === activeOption?.value"
              @click="selectOption(item)"
            >
              <span class="app-option-label">{{ item.label }}</span>
              <span v-if="item.badge" class="app-option-badge">{{ item.badge }}</span>
            </button>
          </div>
        </div>
      </div>

      <footer class="app-footer" role="status" aria-live="polite">
        <span class="app-footer-text">{{ footerSummary }}</span>
      </footer>
    </div>
  </div>
</template>

<style scoped>
.app-root {
  --adp-accent: var(--st-accent, #154e78);
  --adp-accent-hover: var(--st-accent-solid-hover, #103e61);
  --adp-on-accent: var(--st-on-accent, #ffffff);
  --adp-accent-soft: var(--st-pill-bg, #e6f0f7);
  --adp-surface: var(--st-card, #ffffff);
  --adp-surface-muted: var(--st-card-soft, #f0f5f7);
  --adp-surface-hover: var(--st-card-hover, #e4eef1);
  --adp-border: var(--st-line-strong, #cad8de);
  --adp-border-strong: var(--st-accent, #154e78);
  --adp-ink: var(--st-ink-deep, #142f46);
  --adp-ink-muted: var(--st-muted, #5a7082);
  --adp-ink-disabled: var(--st-line-strong, #9db0be);
  --adp-shadow: var(--ph-shadow-pop, 0 14px 34px rgba(20, 47, 70, 0.14));

  position: relative;
  display: inline-flex;
  align-items: center;
  max-width: 100%;
  font-variant-numeric: tabular-nums;
}

.app-trigger-group {
  display: inline-flex;
  align-items: stretch;
  max-width: 100%;
  border: 1px solid var(--adp-border);
  border-radius: 10px;
  background: var(--adp-surface);
  overflow: hidden;
  transition:
    border-color 0.14s ease,
    box-shadow 0.14s ease;
}

/* 复合控件由外框承担单一连续焦点轮廓，不叠加多余外圈。 */
.app-trigger-group:focus-within {
  border-color: var(--adp-border-strong);
  box-shadow: inset 0 0 0 1px var(--adp-border-strong);
}

.app-step-btn,
.app-main-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-height: 44px;
  box-sizing: border-box;
  border: 1px solid transparent;
  background: transparent;
  font-family: inherit;
  font-size: 13px;
  font-weight: 650;
  font-variant-numeric: tabular-nums;
  cursor: pointer;
  touch-action: manipulation;
  transition:
    background-color 0.14s ease,
    border-color 0.14s ease,
    color 0.14s ease;
}

.app-root.is-compact .app-step-btn,
.app-root.is-compact .app-main-btn {
  min-height: 36px;
}

.app-step-btn {
  width: 34px;
  flex: 0 0 auto;
  color: var(--adp-ink-muted);
}

.app-root.is-compact .app-step-btn {
  width: 30px;
}

.app-step-prev {
  border-right: 1px solid var(--adp-border);
  border-radius: 9px 0 0 9px;
}

.app-step-next {
  border-left: 1px solid var(--adp-border);
  border-radius: 0 9px 9px 0;
}

.app-main-btn {
  gap: 7px;
  padding: 0 11px 0 10px;
  color: var(--adp-ink);
  white-space: nowrap;
  letter-spacing: -0.01em;
}

.app-root.is-compact .app-main-btn {
  gap: 6px;
  padding: 0 9px 0 8px;
}

.app-main-btn.is-open {
  background: var(--adp-accent-soft);
}

.app-step-btn:hover:not(:disabled),
.app-main-btn:hover:not(:disabled) {
  background: var(--adp-surface-hover);
  color: var(--adp-ink);
}

.app-step-btn:active:not(:disabled),
.app-main-btn:active:not(:disabled) {
  border-color: var(--adp-border-strong);
}

/* 到达正常数据边界或无归档时的禁用态采用平静 cursor: default，绝不出现刺眼禁止光标。 */
.app-step-btn:disabled {
  color: var(--adp-ink-disabled);
  opacity: 0.65;
  cursor: default;
}

.app-main-btn:disabled {
  color: var(--adp-ink-muted);
  cursor: default;
}

.app-step-btn:focus-visible,
.app-main-btn:focus-visible,
.app-close-btn:focus-visible,
.app-option-btn:focus-visible {
  outline: none;
  border-color: var(--adp-border-strong);
  box-shadow: inset 0 0 0 1px var(--adp-border-strong);
}

.app-cal-icon {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 16px;
  height: 16px;
  flex-shrink: 0;
}

.app-main-btn:disabled .app-cal-icon {
  filter: grayscale(0.45);
  opacity: 0.78;
}

.app-main-label {
  white-space: nowrap;
}

.app-caret {
  font-size: 12px;
  color: var(--adp-ink-muted);
  transition: transform 0.16s ease;
}

.app-caret.rotated {
  transform: rotate(180deg);
}

.app-backdrop {
  display: none;
}

.app-panel {
  position: absolute;
  top: calc(100% + 8px);
  left: 0;
  z-index: 40;
  width: 276px;
  max-width: calc(100vw - 24px);
  padding: 12px;
  border: 1px solid var(--adp-border);
  border-radius: 12px;
  background: var(--adp-surface);
  box-shadow: var(--adp-shadow);
  overscroll-behavior: contain;
}

.app-panel.is-align-right {
  left: auto;
  right: 0;
}

.app-sheet-handle {
  display: none;
}

.app-panel-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 8px;
}

.app-panel-title {
  font-size: 12.5px;
  font-weight: 700;
  color: var(--adp-ink-muted);
}

.app-close-btn {
  display: none;
  align-items: center;
  justify-content: center;
  width: 36px;
  height: 36px;
  border: 1px solid transparent;
  border-radius: 9px;
  background: var(--adp-surface-muted);
  color: var(--adp-ink);
  cursor: pointer;
  touch-action: manipulation;
}

.app-close-btn:hover {
  background: var(--adp-surface-hover);
}

.app-option-scroll {
  max-height: 272px;
  overflow-y: auto;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.app-option-group {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.app-group-title {
  font-size: 11.5px;
  font-weight: 700;
  color: var(--adp-ink-muted);
  padding: 0 4px;
}

.app-option-list {
  display: flex;
  flex-direction: column;
  gap: 5px;
}

.app-option-btn {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  width: 100%;
  min-height: 38px;
  padding: 6px 11px;
  box-sizing: border-box;
  border: 1px solid transparent;
  border-radius: 9px;
  background: var(--adp-surface-muted);
  color: var(--adp-ink);
  font-family: inherit;
  font-size: 13px;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
  text-align: left;
  cursor: pointer;
  touch-action: manipulation;
  transition:
    background-color 0.14s ease,
    border-color 0.14s ease,
    color 0.14s ease;
}

.app-option-btn:hover {
  background: var(--adp-surface-hover);
}

.app-option-btn:active {
  border-color: var(--adp-border-strong);
}

.app-option-btn.is-selected {
  background: var(--adp-accent);
  border-color: var(--adp-accent);
  color: var(--adp-on-accent);
}

.app-option-btn.is-selected:hover {
  background: var(--adp-accent-hover);
  color: var(--adp-on-accent);
}

.app-option-label {
  min-width: 0;
  overflow-wrap: anywhere;
}

.app-option-badge {
  flex: 0 0 auto;
  padding: 1px 7px;
  border-radius: 999px;
  background: var(--adp-accent-soft);
  color: var(--adp-accent);
  font-size: 11px;
  font-weight: 700;
  white-space: nowrap;
}

.app-option-btn.is-selected .app-option-badge {
  background: rgba(255, 255, 255, 0.2);
  color: var(--adp-on-accent);
}

.app-footer {
  margin-top: 10px;
  padding-top: 8px;
  border-top: 1px solid var(--adp-border);
  font-size: 12px;
}

.app-footer-text {
  color: var(--adp-ink-muted);
}

@media (max-width: 640px) {
  .app-step-btn {
    width: 44px;
  }

  .app-root.is-compact .app-step-btn {
    width: 38px;
    min-height: 40px;
  }

  .app-root.is-compact .app-main-btn {
    min-height: 40px;
  }

  .app-backdrop {
    display: block;
    position: fixed;
    inset: 0;
    z-index: 90;
    background: rgba(15, 34, 51, 0.36);
  }

  .app-panel,
  .app-panel.is-align-right {
    position: fixed;
    left: 0;
    right: 0;
    bottom: 0;
    top: auto;
    z-index: 95;
    width: auto;
    max-width: none;
    border-left: none;
    border-right: none;
    border-bottom: none;
    border-radius: 18px 18px 0 0;
    padding: 10px 16px calc(16px + env(safe-area-inset-bottom, 0px));
    box-shadow: 0 -10px 30px rgba(15, 34, 51, 0.18);
  }

  .app-sheet-handle {
    display: block;
    width: 38px;
    height: 4px;
    margin: 0 auto 10px;
    border-radius: 999px;
    background: var(--adp-border);
  }

  .app-panel-title {
    font-size: 14px;
    color: var(--adp-ink);
  }

  .app-close-btn {
    display: inline-flex;
    width: 44px;
    height: 44px;
  }

  .app-option-scroll {
    max-height: min(52vh, 360px);
  }

  .app-option-btn {
    min-height: 44px;
    padding: 8px 14px;
    font-size: 14px;
  }
}

@media (prefers-reduced-motion: reduce) {
  .app-trigger-group,
  .app-step-btn,
  .app-main-btn,
  .app-caret,
  .app-option-btn {
    transition: none;
  }
}
</style>
