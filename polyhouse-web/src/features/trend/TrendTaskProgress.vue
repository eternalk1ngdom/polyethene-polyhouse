<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { RouterLink } from 'vue-router'
import { ElButton, ElIcon } from 'element-plus'
import { ArrowDown, ArrowUp, Clock, Collection, MagicStick, Promotion, Right } from '@element-plus/icons-vue'
import type { TrendJob } from '../../api/trend'
import { starTide } from '../../config/starTide'
import { shortTrendDate, trendTime } from './presentation'

interface Props {
  job: TrendJob | null
  tracking: boolean
  busy: boolean
  waiting: boolean
  error: string
  note: string
  /** 开启后在空闲或已完成态收薄为单行摘要条，进行中/失败/异常自动展开。 */
  collapsible?: boolean
  /** 外部请求展开（例如从「自动调度」点选历史任务切回时立即展示详情）。 */
  expandTrigger?: number
  /** 当前北京自然日（YYYY-MM-DD）；当展示的是早于今日的历史任务时，标题自动标注为「最近一次任务（M月D日）」。 */
  todayDate?: string | null
}
interface Emits {
  refresh: []
}
const props = withDefaults(defineProps<Props>(), {
  collapsible: false,
  expandTrigger: 0,
  todayDate: null,
})
defineEmits<Emits>()

const beijingDateFormatter = new Intl.DateTimeFormat('en-CA', {
  timeZone: 'Asia/Shanghai',
  year: 'numeric',
  month: '2-digit',
  day: '2-digit',
})

function jobBeijingDate(instant: string | null | undefined): string | null {
  if (!instant) return null
  const parsed = new Date(instant)
  if (Number.isNaN(parsed.getTime())) return null
  const formatted = beijingDateFormatter.format(parsed)
  return /^\d{4}-\d{2}-\d{2}$/.test(formatted) ? formatted : null
}

const states: Record<TrendJob['state'], string> = {
  QUEUED: '已排队',
  RUNNING: '进行中',
  SUCCEEDED: '已发布',
  PARTIAL: '已发布，部分解读待补充',
  FAILED: '更新失败',
  INTERRUPTED: '任务已中断',
}
const steps = [
  { phase: 'QUEUED', label: '排队', icon: Clock },
  { phase: 'COLLECTING', label: '采集', icon: Collection },
  { phase: 'ANALYZING', label: 'AI 解读', icon: MagicStick },
  { phase: 'PUBLISHING', label: '发布', icon: Promotion },
] as const
const reasons: Record<string, string> = {
  LEASE_EXPIRED: '执行时限已过，到期后任务已停止。',
  EXECUTION_REVOKED: '任务的执行权限已收回。',
  EXECUTION_FAILED: '执行期间出错，本次更新未发布。',
}
const stepOrder = ['QUEUED', 'COLLECTING', 'ANALYZING', 'PUBLISHING'] as const
const activeStepIndex = computed(() => {
  const phase = props.job?.phase
  if (!phase || phase === 'DONE') return -1
  return stepOrder.indexOf(phase)
})
const headline = computed(() => {
  if (props.job) return states[props.job.state]
  if (props.tracking) return props.busy ? '正在核对本次更新' : '本次更新待确认'
  return '暂无任务记录'
})
const published = computed(() => props.job?.state === 'SUCCEEDED' || props.job?.state === 'PARTIAL')
const stopped = computed(() => props.job?.state === 'FAILED' || props.job?.state === 'INTERRUPTED')
const active = computed(() => props.job?.state === 'QUEUED' || props.job?.state === 'RUNNING')
/** 当跨入新自然日且展示的是前序日期的历史任务时，用清晰日期区分「最近一次任务」，消除与顶部今日未发布的视觉冲突。 */
const panelTitle = computed(() => {
  if (!props.job || active.value || !props.todayDate) return '本次任务'
  const jobDate = jobBeijingDate(props.job.createdAt)
  if (jobDate && jobDate < props.todayDate) {
    return `最近一次任务（${shortTrendDate(jobDate)}）`
  }
  return '本次任务'
})
const userExpanded = ref(props.expandTrigger > 0)
watch(
  () => props.expandTrigger,
  (next, prev) => {
    if (next > (prev ?? 0)) userExpanded.value = true
  },
)
/** 任务进行中、异常停止、存在报错或待确认重放时强制展开，避免屋主漏看关键进展。 */
const autoExpanded = computed(
  () =>
    active.value ||
    stopped.value ||
    Boolean(props.error) ||
    Boolean(props.note) ||
    (props.tracking && !props.job),
)
const isCompact = computed(
  () => props.collapsible && !autoExpanded.value && !userExpanded.value,
)
const compactSummary = computed(() => {
  if (published.value && props.job?.summary) {
    const s = props.job.summary
    return `收录 ${s.total} 项 · 新生成 ${s.generated} 篇 · 有效复用 ${s.reused} 篇 · 发起于 ${trendTime(props.job.createdAt)}`
  }
  if (props.job) {
    return `${props.job.trigger === 'MANUAL' ? '手动更新' : '自动更新'} · 发起于 ${trendTime(props.job.createdAt)}（北京时间）`
  }
  return '暂无历史发布任务，点击右上角「更新本期日报」可立即触发'
})
const statusClass = computed(() => {
  const state = props.job?.state
  if (state === 'SUCCEEDED') return 'ready'
  if (state === 'PARTIAL') return 'warn'
  if (state === 'FAILED' || state === 'INTERRUPTED') return 'danger'
  if (state === 'QUEUED' || state === 'RUNNING') return 'active'
  return 'idle'
})

/** 已发布或推进到后续阶段时，点亮已走完的前序步骤；明确跳过 AI 解读的步骤保持中性。 */
function isStepCompleted(phase: (typeof steps)[number]['phase']): boolean {
  if (!props.job) return false
  if (phase === 'ANALYZING' && !props.job.aiRequested) return false
  if (published.value) return true
  const index = stepOrder.indexOf(phase)
  return activeStepIndex.value > index
}
</script>

<template>
  <section class="task" :class="{ 'is-compact': isCompact }" aria-labelledby="task-title">
    <header class="panel-head">
      <div class="title-block">
        <div class="title-row">
          <h2 id="task-title">{{ panelTitle }}</h2>
          <span class="status-pill" :class="statusClass" aria-live="polite">{{ headline }}</span>
        </div>
        <p v-if="isCompact" class="compact-summary">{{ compactSummary }}</p>
      </div>
      <div class="head-actions">
        <ElButton v-if="tracking" :disabled="busy || waiting" @click="$emit('refresh')"
          >重查任务</ElButton
        >
        <button
          v-if="collapsible && !autoExpanded"
          type="button"
          class="collapse-toggle"
          :aria-expanded="!isCompact"
          @click="userExpanded = !userExpanded"
        >
          <span>{{ isCompact ? '展开详情' : '收起详情' }}</span>
          <ElIcon aria-hidden="true">
            <ArrowDown v-if="isCompact" />
            <ArrowUp v-else />
          </ElIcon>
        </button>
      </div>
    </header>
    <div v-if="!isCompact" class="body">
      <div class="result" aria-live="polite">
        <div class="summary-fixed">
          <template v-if="published && job?.summary">
            <p class="summary-lead">
              收录 {{ job.summary.total }} 项 · 新生成 {{ job.summary.generated }} 篇 · 有效复用
              {{ job.summary.reused }} 篇 · 沿用旧稿 {{ job.summary.stale }} 篇
            </p>
            <p v-if="job.summary.skipped || job.summary.missing">
              无需解读 {{ job.summary.skipped }} 项 · 缺少正文 {{ job.summary.missing }} 项
            </p>
            <p v-if="job.summary.rejected || job.summary.pending">
              本次生成记录：未通过校验 {{ job.summary.rejected }} 项 · 结果待核对
              {{ job.summary.pending }} 项
            </p>
          </template>
          <p v-if="!job && !tracking" class="empty-hint">
            暂无历史发布任务。点击右上角「更新本期日报」或等待每日自动更新后，可在此查看完整收录与解读统计。
          </p>
          <p v-if="note">{{ note }}</p>
          <p v-if="job" class="meta-line">
            {{ job.trigger === 'MANUAL' ? '手动更新' : '自动更新' }} ·
            {{ job.aiRequested ? '含 AI 解读' : '仅基础资料' }} · 发起于
            {{ trendTime(job.createdAt) }}（北京时间）
          </p>
          <p v-if="job?.reason">{{ reasons[job.reason] ?? '任务返回原因码：' + job.reason }}</p>
          <p v-if="stopped">此前发布的日刊仍可阅读。</p>
        </div>

        <div
          v-if="(published && job?.summary) || job?.startedAt || job?.completedAt"
          class="details-group"
        >
          <details v-if="published && job?.summary" class="detail-item">
            <summary>资料与正文覆盖</summary>
            <p>取得 README {{ job.summary.readmeAvailable }} / {{ job.summary.total }} 项</p>
            <p v-if="job.summary.eligible">
              材料齐全且需要分析的 {{ job.summary.eligible }} 项中，{{
                job.summary.currentEligible
              }}
              项有当前有效解读。
            </p>
            <p v-else>本期没有材料齐全且需要分析的项目。</p>
            <p v-if="job.summary.missingDescription">
              缺少正文的项目中，{{ job.summary.missingDescription }} 项也没有仓库简介。
            </p>
          </details>
          <details v-if="job?.startedAt || job?.completedAt" class="detail-item">
            <summary>执行时间</summary>
            <p v-if="job.startedAt">开始于 {{ trendTime(job.startedAt) }}（北京时间）</p>
            <p v-if="job.completedAt">结束于 {{ trendTime(job.completedAt) }}（北京时间）</p>
          </details>
        </div>

        <RouterLink v-if="job?.reportId" :to="starTide.route" class="read-link"
          >阅读最新日刊 <ElIcon aria-hidden="true"><Right /></ElIcon
        ></RouterLink>
      </div>
      <ol aria-label="日报发布阶段">
        <li
          v-for="step in steps"
          :key="step.phase"
          :aria-current="job?.phase === step.phase ? 'step' : undefined"
          :class="{
            completed: isStepCompleted(step.phase),
            published: published && step.phase === 'PUBLISHING',
          }"
        >
          <span class="marker"
            ><ElIcon aria-hidden="true"><component :is="step.icon" /></ElIcon
          ></span>
          <strong>{{ step.label }}</strong>
          <small v-if="step.phase === job?.phase">{{ stopped ? '停止于此' : '当前阶段' }}</small>
          <small v-else-if="step.phase === 'ANALYZING' && job && !job.aiRequested">本次跳过</small>
          <small v-else-if="published && step.phase === 'PUBLISHING'">已发布</small>
        </li>
      </ol>
    </div>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
  </section>
</template>

<style scoped>
.task {
  margin: 16px 0;
  border: 1px solid var(--st-line);
  border-radius: 14px;
  background: var(--st-card);
  padding: clamp(18px, 2.4vw, 26px);
}
.task.is-compact {
  padding: 12px clamp(16px, 2.2vw, 22px);
}
.panel-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px 16px;
  flex-wrap: wrap;
}
.title-block {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px 12px;
  min-width: 0;
  flex: 1 1 300px;
}
.title-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px 10px;
}
.task.is-compact h2 {
  font-size: 16px;
}
.compact-summary {
  margin: 0;
  color: var(--st-muted);
  font-size: 13px;
  line-height: 1.45;
  font-variant-numeric: tabular-nums;
  overflow-wrap: anywhere;
}
.head-actions {
  display: inline-flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  flex-shrink: 0;
}
.collapse-toggle {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 4px;
  min-height: 36px;
  padding: 0 12px;
  border: 1px solid var(--st-line-strong);
  border-radius: 9px;
  background: var(--st-card-soft);
  color: var(--st-ink);
  font-family: inherit;
  font-size: 13px;
  font-weight: 600;
  white-space: nowrap;
  cursor: pointer;
  transition:
    background-color 0.14s ease,
    border-color 0.14s ease;
}
.collapse-toggle:hover {
  background: var(--st-card-hover);
}
.collapse-toggle:active {
  border-color: var(--st-accent);
}
.collapse-toggle:focus-visible {
  outline: none;
  border-color: var(--st-accent);
  box-shadow: inset 0 0 0 1px var(--st-accent);
}
.body {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 18px;
  margin-top: 14px;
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
.status-pill.idle {
  background: var(--st-card-soft);
  color: var(--st-muted);
}
.status-pill.active {
  background: var(--st-pill-bg);
  color: var(--st-pill-ink);
}
.status-pill.ready {
  background: var(--st-good-bg);
  color: var(--st-good-ink);
}
.status-pill.warn {
  background: var(--st-warn-bg);
  color: var(--st-warn-ink);
}
.status-pill.danger {
  background: var(--st-bad-bg);
  color: var(--st-bad-ink);
}
.result {
  flex: 1;
  min-width: 0;
  overflow-wrap: anywhere;
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.summary-fixed {
  display: flex;
  flex-direction: column;
  gap: 5px;
}
.result p,
.error {
  margin: 0;
  font-size: 14px;
  line-height: 1.55;
  font-variant-numeric: tabular-nums;
}
.summary-lead {
  color: var(--st-ink-deep);
  font-weight: 550;
}
.result p {
  color: var(--st-muted);
}
.result .meta-line {
  font-size: 13px;
  color: var(--st-muted);
}
.result .empty-hint {
  color: var(--st-muted);
}
.error {
  margin-top: 8px;
  color: var(--st-bad-ink);
}
.details-group {
  display: flex;
  flex-direction: column;
  gap: 0;
}
.detail-item p {
  margin: 0 0 6px;
  font-size: 13px;
}
summary {
  width: fit-content;
  padding-block: 8px;
  min-height: 36px;
  line-height: 20px;
  font-size: 13px;
  font-weight: 400;
  color: var(--st-link);
  cursor: pointer;
}
.read-link {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  width: fit-content;
  min-height: 44px;
  color: var(--st-link);
  font-weight: 650;
}
.read-link:hover {
  text-decoration: underline;
  text-underline-offset: 3px;
}
ol {
  flex: 1.3;
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  margin: 0;
  padding: 0;
  list-style: none;
}
li {
  position: relative;
  text-align: center;
  font-size: 14px;
  color: var(--st-muted);
}
li:not(:last-child)::after {
  content: '';
  position: absolute;
  left: calc(50% + 20px);
  right: calc(-50% + 20px);
  top: 17px;
  border-top: 1px solid var(--st-line-strong);
}
.marker {
  display: grid;
  place-items: center;
  width: 36px;
  height: 36px;
  margin: 0 auto 6px;
  border: 1px solid var(--st-line-strong);
  border-radius: 50%;
  background: var(--st-card-soft);
}
li[aria-current] .marker {
  background: var(--st-accent-solid);
  color: var(--st-on-accent);
  border-color: var(--st-accent-solid);
}
.completed:not(:last-child)::after {
  border-top-color: var(--st-good-ink);
}
.completed .marker {
  background: var(--st-good-bg);
  color: var(--st-good-ink);
  border-color: var(--st-good-ink);
}
.published .marker {
  background: var(--st-good-bg);
  color: var(--st-good-ink);
  border-color: var(--st-good-ink);
}
small {
  display: block;
  font-size: 12px;
}
@media (max-width: 700px) {
  .body {
    display: grid;
    grid-template-columns: minmax(0, 1fr);
  }
  ol {
    padding-top: 12px;
    border-top: 1px solid var(--st-line);
  }
  .head-actions {
    width: 100%;
  }
  .collapse-toggle {
    min-height: 44px;
  }
}
</style>
