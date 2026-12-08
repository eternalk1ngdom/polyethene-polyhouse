<script setup lang="ts">
import { computed } from 'vue'
import { RouterLink } from 'vue-router'
import { ElButton, ElIcon } from 'element-plus'
import { Right } from '@element-plus/icons-vue'
import type { TrendBriefing } from '../../api/trend'
import { starTide } from '../../config/starTide'
import { shortTrendDate, trendTime } from './presentation'

interface Props {
  /** 最新一期 7 日风口简报状态；尚未有已发布日报或加载失败时为 null。 */
  briefing: TrendBriefing | null
  /** 正在刷新简报状态。 */
  busy: boolean
  /** 正在同步生成风口简报（通常 3～12 秒）。 */
  generating: boolean
  /** 处于 15 秒付费冷却期。 */
  waiting: boolean
  /** 定时自动日报刚发布后，正在后台有界复查自动串联的简报结果。 */
  rechecking?: boolean
  /** 今日自动日报已发布且开启了自动串联简报，但本期简报暂未落库。 */
  autoPublishMissingHint?: boolean
  /** 当屋主在下方历史列表切换日期时，当前查看的目标锚点日（YYYY-MM-DD）；null 表示跟随最新一期。 */
  targetDate?: string | null
  /** 状态读取或触发失败的提示。 */
  error: string
  /** 最近一次生成动作的结果说明。 */
  note: string
}

interface Emits {
  refresh: []
  generate: []
}

const props = defineProps<Props>()
const emit = defineEmits<Emits>()

const inherited = computed(
  () =>
    props.briefing?.status === 'READY' &&
    !props.briefing.stale &&
    Boolean(props.briefing.inheritedFromDate),
)

const statusText = computed(() => {
  if (!props.briefing) return props.targetDate ? '该日暂无日报' : '暂无日报'
  if (props.briefing.status === 'ABSENT') return '未生成'
  if (props.briefing.stale) return '待更新'
  if (props.briefing.inheritedFromDate) {
    return `已沿用（${shortTrendDate(props.briefing.inheritedFromDate)}）`
  }
  return '已是最新'
})

const statusClass = computed(() => {
  if (!props.briefing || props.briefing.status === 'ABSENT') return 'absent'
  return props.briefing.stale ? 'stale' : 'ready'
})

const upToDate = computed(() => props.briefing?.status === 'READY' && !props.briefing.stale)

const canGenerate = computed(
  () =>
    Boolean(props.briefing) &&
    Boolean(props.briefing?.eligible) &&
    !upToDate.value &&
    !props.generating &&
    !props.waiting,
)

const buttonLabel = computed(() => {
  if (props.generating) return '正在生成简报…'
  if (props.waiting) return '请稍候…'
  if (inherited.value) return '已沿用上期简报'
  if (upToDate.value) return '本期已是最新'
  if (props.briefing?.status === 'READY' && props.briefing.stale) return '更新本期简报'
  return '生成本期简报'
})

const thresholdHint = computed(() => {
  if (!props.briefing) return ''
  const { currentCoveredDays, radar3ReadyCount, eligible, ineligibleReason } = props.briefing
  const base = `近 7 日已收录 ${currentCoveredDays}/7 天 · 纳入分析项目 ${radar3ReadyCount} 个`
  if (eligible) {
    const tier = currentCoveredDays >= 5 ? '样本充足' : '样本偏少'
    return `${base}（可生成 · ${tier}）`
  }
  if (ineligibleReason === 'INSUFFICIENT_COVERED_DAYS') {
    return `${base}（暂不可生成：需至少 3 天日报）`
  }
  if (ineligibleReason === 'INSUFFICIENT_RADAR3_READY') {
    return `${base}（暂不可生成：需至少 5 个已解读项目）`
  }
  return `${base}（暂不可生成：当前可用数据不足）`
})
</script>

<template>
  <section class="briefing-panel" aria-labelledby="briefing-control-title">
    <header class="panel-head">
      <div>
        <div class="title-row">
          <h2 id="briefing-control-title">7 日风口简报</h2>
          <span class="status-pill" :class="statusClass">{{ statusText }}</span>
        </div>
        <p class="subtitle">
          <template v-if="briefing">
            {{ targetDate ? '历史期' : '截至' }} {{ briefing.anchorDate }} ·
            内容未变时自动复用，不重复计费
          </template>
          <template v-else-if="targetDate">
            {{ targetDate }} 暂无已发布日报，暂无法生成对应的 7 日简报
          </template>
          <template v-else> 按需汇总近 7 日技术趋势导读（需至少 3 天日报） </template>
        </p>
      </div>
      <div class="actions">
        <ElButton :loading="busy" :disabled="generating" @click="emit('refresh')"
          >刷新状态</ElButton
        >
        <ElButton
          class="trigger-btn"
          type="primary"
          :loading="generating"
          :disabled="!canGenerate"
          @click="emit('generate')"
        >
          {{ buttonLabel }}
        </ElButton>
      </div>
    </header>

    <p v-if="briefing" class="threshold">{{ thresholdHint }}</p>
    <p v-if="rechecking" class="rechecking" role="status">
      今日日报已自动更新，正在确认联动生成的 7 日简报…
    </p>
    <p v-else-if="autoPublishMissingHint && !note && !error" class="auto-hint" role="status">
      今日日报已自动发布，7
      日简报暂未生成（可能仍在收尾，或受模型波动与预算限制影响）。可先点「刷新状态」看看，或点右侧按钮手动补生成。
    </p>
    <p v-if="note" class="note" role="status">{{ note }}</p>
    <p v-if="error" class="error" role="alert">{{ error }}</p>

    <div v-if="briefing?.status === 'READY' && briefing.headline" class="current-preview">
      <div class="preview-main">
        <strong class="preview-headline">{{ briefing.headline }}</strong>
        <span v-if="briefing.generatedAt" class="preview-time">
          生成于 {{ trendTime(briefing.generatedAt) }}（北京时间）
        </span>
      </div>
      <RouterLink
        class="preview-link"
        :to="{ path: starTide.route, query: { view: 'window', date: briefing.anchorDate } }"
      >
        查看七日风向 <ElIcon aria-hidden="true"><Right /></ElIcon>
      </RouterLink>
    </div>
  </section>
</template>

<style scoped>
.briefing-panel {
  margin: 20px 0;
  border: 1px solid var(--st-line);
  border-radius: 14px;
  background: var(--st-card);
  padding: clamp(18px, 2.4vw, 26px);
}

.panel-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px 16px;
  flex-wrap: wrap;
}

.title-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px 10px;
}

h2 {
  margin: 0;
  font-size: 22px;
  line-height: 1.3;
}

.status-pill {
  display: inline-flex;
  align-items: center;
  padding: 3px 10px;
  border-radius: 999px;
  font-size: 12px;
  font-weight: 650;
  line-height: 1.4;
}

.status-pill.absent {
  background: var(--st-card-soft);
  color: var(--st-muted);
}

.status-pill.ready {
  background: var(--st-good-bg);
  color: var(--st-good-ink);
}

.status-pill.stale {
  background: var(--st-warn-bg);
  color: var(--st-warn-ink);
}

.subtitle,
.threshold,
.rechecking,
.auto-hint,
.note,
.error {
  margin: 6px 0 0;
  font-size: 14px;
  line-height: 1.55;
  color: var(--st-muted);
}

.threshold {
  font-variant-numeric: tabular-nums;
}

.rechecking {
  color: var(--st-accent);
  font-weight: 550;
}

.auto-hint {
  margin-top: 10px;
  padding: 9px 13px;
  border-radius: 9px;
  background: var(--st-card-soft);
  border: 1px solid var(--st-line);
  color: var(--st-ink);
  font-size: 13.5px;
}

.note {
  color: var(--st-accent);
  font-weight: 600;
}

.error {
  color: var(--st-bad-ink);
}

.actions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.trigger-btn {
  --el-button-bg-color: var(--st-accent-solid);
  --el-button-border-color: var(--st-accent-solid);
  --el-button-hover-bg-color: var(--st-accent-solid-hover);
  --el-button-hover-border-color: var(--st-accent-solid-hover);
  --el-button-active-bg-color: var(--st-accent-solid-hover);
  --el-button-active-border-color: var(--st-accent-solid-hover);
  --el-button-text-color: var(--st-on-accent);
  --el-button-hover-text-color: var(--st-on-accent);
  --el-button-active-text-color: var(--st-on-accent);
  --el-button-disabled-bg-color: var(--st-muted);
  --el-button-disabled-border-color: var(--st-muted);
}

.current-preview {
  margin-top: 12px;
  padding: 10px 14px;
  border-radius: 9px;
  background: var(--st-card-soft);
  border: 1px solid var(--st-line);
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px 16px;
}

.preview-main {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
  flex: 1 1 240px;
}

.preview-headline {
  font-size: 14.5px;
  color: var(--st-ink-deep);
  overflow-wrap: anywhere;
}

.preview-time {
  font-size: 12.5px;
  color: var(--st-muted);
  font-variant-numeric: tabular-nums;
}

.preview-link {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  min-height: 44px;
  color: var(--st-link);
  font-size: 14px;
  font-weight: 650;
  white-space: nowrap;
}

.preview-link:hover {
  text-decoration: underline;
  text-underline-offset: 3px;
}
</style>
