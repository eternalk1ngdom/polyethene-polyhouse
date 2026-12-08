<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { getTrendRepoHistory, type TrendRepoHistory, type TrendRepoHistoryPoint } from '../../api/trend'
import { buildRankTrajectory } from '../../core/trendTrajectory'
import { shortTrendDate, trendNumber } from './presentation'

interface Props {
  /** 当前正在阅读的仓库全名 owner/repo。 */
  fullName: string
  /** 可选 GitHub 数字稳定编号，便于改名仓库精准串联全历史轨迹。 */
  repositoryId?: string | null
  /** 当前详情页所处期号（YYYY-MM-DD），用于在折线与列表中高亮定位。 */
  currentDate: string
  /** 生成历史某期站内精读链接，保持新标签页与键盘无障碍访问自然工作。 */
  resolveDateHref?: (targetDate: string, targetFullName: string) => string
}

interface Emits {
  openDate: [event: MouseEvent, targetDate: string, targetFullName: string]
}

interface TimelineRow {
  key: string
  date: string
  dateLabel: string
  fullName: string
  rankNum: number
  starsAdded: number | null
  isCurrent: boolean
  isFreezeCurrent: boolean
  freezeOriginShort: string | null
}

const DEFAULT_VISIBLE_ROWS = 4

const props = defineProps<Props>()
const emit = defineEmits<Emits>()

const history = ref<TrendRepoHistory | null>(null)
const loading = ref(false)
const loadFailed = ref(false)
const expanded = ref(false)

let activeController: AbortController | null = null
let requestSeq = 0

async function loadHistory() {
  activeController?.abort()
  const controller = new AbortController()
  activeController = controller
  const seq = ++requestSeq

  loading.value = true
  loadFailed.value = false
  expanded.value = false

  try {
    const data = await getTrendRepoHistory(props.fullName, props.repositoryId, controller.signal)
    if (seq !== requestSeq) return
    history.value = data
  } catch (error) {
    if (controller.signal.aborted || seq !== requestSeq) return
    history.value = null
    loadFailed.value = Boolean(error)
  } finally {
    if (seq === requestSeq) {
      loading.value = false
    }
  }
}

watch(
  [() => props.fullName, () => props.repositoryId],
  () => {
    void loadHistory()
  },
  { immediate: true },
)

onBeforeUnmount(() => {
  activeController?.abort()
})

const chart = computed(() => {
  if (!history.value || history.value.status !== 'READY') return null
  return buildRankTrajectory(history.value.appearances, props.currentDate)
})

const effectiveAppearances = computed<TrendRepoHistoryPoint[]>(() => {
  if (!history.value || history.value.status !== 'READY') return []
  const updated = history.value.appearances.filter((item) => item.boardStatus === 'UPDATED')
  return updated.length > 0 ? updated : history.value.appearances
})

const singleEffectiveRecord = computed<TrendRepoHistoryPoint | null>(() => {
  if (!history.value || history.value.status !== 'READY') return null
  if (history.value.effectiveDays > 1 || effectiveAppearances.value.length > 1) return null
  return effectiveAppearances.value[0] ?? null
})

/** 按日期倒序构造时间轴行；若当前页为冻榜同榜日，也在顶部附 1 行轻量当前标注且不刷屏展开全部冻榜日。 */
const timelineRows = computed<TimelineRow[]>(() => {
  if (!history.value || history.value.status !== 'READY') return []
  const all = history.value.appearances
  const effectiveDesc = [...effectiveAppearances.value].reverse()
  const years = new Set(effectiveDesc.map((item) => item.periodDate.slice(0, 4)))
  const multiYear = years.size > 1
  const formatDate = (iso: string) => (multiYear ? iso : shortTrendDate(iso))

  const rows: TimelineRow[] = effectiveDesc.map((item) => ({
    key: item.periodDate,
    date: item.periodDate,
    dateLabel: formatDate(item.periodDate),
    fullName: item.fullName,
    rankNum: item.rankNum,
    starsAdded: item.starsAdded,
    isCurrent: item.periodDate === props.currentDate,
    isFreezeCurrent: false,
    freezeOriginShort: null,
  }))

  const currentFrozen = all.find(
    (item) => item.periodDate === props.currentDate && item.boardStatus === 'UNCHANGED',
  )
  if (currentFrozen && !rows.some((r) => r.date === currentFrozen.periodDate)) {
    rows.unshift({
      key: `freeze-${currentFrozen.periodDate}`,
      date: currentFrozen.periodDate,
      dateLabel: formatDate(currentFrozen.periodDate),
      fullName: currentFrozen.fullName,
      rankNum: currentFrozen.rankNum,
      starsAdded: currentFrozen.starsAdded,
      isCurrent: true,
      isFreezeCurrent: true,
      freezeOriginShort: currentFrozen.duplicateOfDate
        ? shortTrendDate(currentFrozen.duplicateOfDate)
        : null,
    })
  }
  return rows
})

const hasMoreRows = computed(() => timelineRows.value.length > DEFAULT_VISIBLE_ROWS)
const visibleRows = computed(() =>
  expanded.value ? timelineRows.value : timelineRows.value.slice(0, DEFAULT_VISIBLE_ROWS),
)
</script>

<template>
  <section class="history-section" aria-label="星潮站内上榜轨迹">
    <div class="history-head">
      <h3>星潮上榜轨迹</h3>
      <span v-if="history && history.status === 'READY' && history.effectiveDays > 0" class="days-pill">
        累计 {{ history.effectiveDays }} 天
      </span>
    </div>

    <p v-if="loading && !history" class="history-note" role="status">正在读取站内历史轨迹…</p>

    <div v-else-if="loadFailed" class="history-fallback" role="status">
      <span class="history-note">历史轨迹暂不可用</span>
      <button type="button" class="history-retry" @click="loadHistory">重试</button>
    </div>

    <p v-else-if="history?.status === 'INDEX_UNAVAILABLE'" class="history-note" role="status">
      历史轨迹索引待初始化（不影响当前阅读）。
    </p>

    <p v-else-if="!history || history.status === 'NOT_FOUND'" class="history-note">
      暂无更多站内上榜记录。
    </p>

    <template v-else>
      <p v-if="singleEffectiveRecord" class="single-note">
        首次现身于 <strong>{{ singleEffectiveRecord.periodDate }}</strong> · 第
        <strong>{{ singleEffectiveRecord.rankNum }}</strong> 名（暂无更早历史轨迹）
      </p>

      <template v-else>
        <p class="history-summary">
          <span v-if="history.bestRank !== null">最高第 <strong>{{ history.bestRank }}</strong> 名</span>
          <span v-if="history.peakStarsAdded !== null">
            峰值 <strong>+{{ trendNumber(history.peakStarsAdded) }}</strong>
          </span>
        </p>

        <div v-if="chart" class="chart-wrap">
          <svg
            class="trajectory-svg"
            :viewBox="`0 0 ${chart.width} ${chart.height}`"
            role="img"
            :aria-label="chart.ariaLabel"
          >
            <line
              class="grid-line"
              :x1="chart.plotLeft"
              :y1="chart.topY"
              :x2="chart.plotRight"
              :y2="chart.topY"
            />
            <line
              class="grid-line"
              :x1="chart.plotLeft"
              :y1="chart.bottomY"
              :x2="chart.plotRight"
              :y2="chart.bottomY"
            />
            <text class="axis-label" :x="chart.plotLeft - 5" :y="chart.topY + 3.5" text-anchor="end">
              #1
            </text>
            <text
              class="axis-label"
              :x="chart.plotLeft - 5"
              :y="chart.bottomY + 3.5"
              text-anchor="end"
            >
              #{{ chart.maxRank }}
            </text>
            <path class="rank-area" :d="chart.areaPath" />
            <polyline class="rank-line" :points="chart.polylinePoints" />
            <g v-for="pt in chart.points" :key="pt.date">
              <circle
                v-if="pt.isCurrent"
                class="point-halo"
                :cx="pt.x"
                :cy="pt.y"
                r="6.5"
              />
              <circle
                class="point-dot"
                :class="{ 'is-current': pt.isCurrent, 'is-best': pt.isBest }"
                :cx="pt.x"
                :cy="pt.y"
                :r="pt.isCurrent ? 4 : 3"
              >
                <title>
                  {{ pt.date }} · 第 {{ pt.rankNum }} 名{{
                    pt.starsAdded !== null ? ` · +${trendNumber(pt.starsAdded)}★` : ''
                  }}
                </title>
              </circle>
            </g>
            <text class="axis-date" :x="chart.plotLeft" :y="chart.height - 5" text-anchor="start">
              {{ chart.firstLabel }}
            </text>
            <text class="axis-date" :x="chart.plotRight" :y="chart.height - 5" text-anchor="end">
              {{ chart.lastLabel }}
            </text>
          </svg>
        </div>

        <ul class="timeline-list" aria-label="历史上榜期号列表">
          <li v-for="row in visibleRows" :key="row.key" class="timeline-item">
            <span v-if="row.isCurrent" class="timeline-row is-current">
              <span class="tl-date">{{ row.dateLabel }}</span>
              <span class="tl-rank">
                第 {{ row.rankNum }} 名
                <small v-if="row.isFreezeCurrent && row.freezeOriginShort" class="tl-freeze">
                  同 {{ row.freezeOriginShort }}
                </small>
              </span>
              <span class="tl-stars">
                {{ row.starsAdded === null ? '—' : '+' + trendNumber(row.starsAdded) }}
              </span>
              <span class="tl-current-tag">当前</span>
            </span>
            <a
              v-else-if="resolveDateHref"
              class="timeline-row is-link"
              :href="resolveDateHref(row.date, row.fullName)"
              :aria-label="`查看 ${row.date} 第 ${row.rankNum} 名快照`"
              @click="emit('openDate', $event, row.date, row.fullName)"
            >
              <span class="tl-date">{{ row.dateLabel }}</span>
              <span class="tl-rank">第 {{ row.rankNum }} 名</span>
              <span class="tl-stars">
                {{ row.starsAdded === null ? '—' : '+' + trendNumber(row.starsAdded) }}
              </span>
              <span class="tl-arrow" aria-hidden="true">↗</span>
            </a>
            <span v-else class="timeline-row">
              <span class="tl-date">{{ row.dateLabel }}</span>
              <span class="tl-rank">第 {{ row.rankNum }} 名</span>
              <span class="tl-stars">
                {{ row.starsAdded === null ? '—' : '+' + trendNumber(row.starsAdded) }}
              </span>
            </span>
          </li>
        </ul>

        <button
          v-if="hasMoreRows"
          type="button"
          class="expand-btn"
          :aria-expanded="expanded"
          @click="expanded = !expanded"
        >
          {{ expanded ? '收起记录' : `展开全部 ${timelineRows.length} 次记录` }}
        </button>
      </template>
    </template>
  </section>
</template>

<style scoped>
.history-section {
  margin-top: 18px;
  padding-top: 16px;
  border-top: 1px solid var(--st-line);
}
.history-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 6px 10px;
}
.history-head h3 {
  margin: 0;
  font-size: 15.5px;
  font-weight: 650;
  color: var(--st-ink-deep);
}
.days-pill {
  font-size: 11.5px;
  font-weight: 600;
  padding: 2px 8px;
  border-radius: 999px;
  background: var(--st-card-soft);
  border: 1px solid var(--st-line);
  color: var(--st-link);
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
  flex: none;
}
.history-note,
.single-note {
  margin: 10px 0 0;
  font-size: 12.5px;
  line-height: 1.55;
  color: var(--st-muted);
}
.single-note strong {
  color: var(--st-ink-deep);
  font-weight: 650;
}
.history-fallback {
  margin-top: 10px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}
.history-fallback .history-note {
  margin: 0;
}
.history-retry {
  min-height: 30px;
  padding: 0 10px;
  border: 1px solid var(--st-line-strong);
  border-radius: 8px;
  background: var(--st-card-soft);
  color: var(--st-link);
  font-family: inherit;
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
}
.history-retry:hover {
  background: var(--st-card-hover);
}
.history-retry:active,
.history-retry:focus-visible {
  outline: none;
  border-color: var(--st-accent);
  box-shadow: inset 0 0 0 1px var(--st-accent);
}
.history-summary {
  margin: 7px 0 0;
  display: flex;
  flex-wrap: wrap;
  gap: 4px 12px;
  font-size: 12.5px;
  color: var(--st-muted);
  font-variant-numeric: tabular-nums;
}
.history-summary strong {
  color: var(--st-ink-deep);
  font-weight: 650;
}
.chart-wrap {
  margin-top: 10px;
  padding: 8px 6px 4px;
  border-radius: 10px;
  background: var(--st-card-soft);
  border: 1px solid var(--st-line);
}
.trajectory-svg {
  display: block;
  width: 100%;
  height: auto;
  overflow: visible;
}
.grid-line {
  stroke: var(--st-line);
  stroke-width: 1;
  stroke-dasharray: 2 3;
}
.axis-label,
.axis-date {
  fill: var(--st-muted);
  font-size: 10px;
  font-variant-numeric: tabular-nums;
}
.rank-area {
  fill: var(--st-accent);
  opacity: 0.1;
}
.rank-line {
  fill: none;
  stroke: var(--st-accent);
  stroke-width: 2;
  stroke-linecap: round;
  stroke-linejoin: round;
}
.point-halo {
  fill: var(--st-accent);
  opacity: 0.22;
}
.point-dot {
  fill: var(--st-card);
  stroke: var(--st-accent);
  stroke-width: 1.8;
}
.point-dot.is-current {
  fill: var(--st-accent);
  stroke: var(--st-card);
  stroke-width: 1.5;
}
.timeline-list {
  list-style: none;
  margin: 10px 0 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.timeline-item {
  margin: 0;
}
.timeline-row {
  display: grid;
  grid-template-columns: auto minmax(0, 1fr) auto auto;
  align-items: center;
  gap: 6px 8px;
  min-height: 32px;
  padding: 4px 8px;
  border-radius: 8px;
  border: 1px solid transparent;
  font-size: 12.5px;
  font-variant-numeric: tabular-nums;
  color: var(--st-ink);
  text-decoration: none;
  transition:
    background-color 0.14s ease,
    border-color 0.14s ease;
}
.timeline-row.is-current {
  background: var(--st-card-soft);
  border-color: var(--st-line);
}
.timeline-row.is-link:hover {
  background: var(--st-card-hover);
}
.timeline-row.is-link:active {
  border-color: var(--st-accent);
  background: var(--st-card-hover);
}
.timeline-row.is-link:focus-visible {
  outline: none;
  border-color: var(--st-accent);
  box-shadow: inset 0 0 0 1px var(--st-accent);
}
.tl-date {
  font-weight: 600;
  color: var(--st-ink-deep);
  white-space: nowrap;
}
.tl-rank {
  color: var(--st-muted);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.tl-freeze {
  margin-left: 4px;
  font-size: 11px;
  color: var(--st-muted);
}
.tl-stars {
  color: var(--st-star-ink);
  font-weight: 650;
  white-space: nowrap;
}
.tl-current-tag {
  font-size: 10.5px;
  font-weight: 650;
  padding: 1px 6px;
  border-radius: 999px;
  background: var(--st-pill-bg);
  color: var(--st-pill-ink);
  white-space: nowrap;
  flex: none;
}
.tl-arrow {
  color: var(--st-muted);
  font-size: 11px;
  white-space: nowrap;
}
.expand-btn {
  margin-top: 8px;
  width: 100%;
  min-height: 36px;
  padding: 0 12px;
  border: 1px solid var(--st-line);
  border-radius: 9px;
  background: var(--st-card-soft);
  color: var(--st-link);
  font-family: inherit;
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
  transition:
    background-color 0.14s ease,
    border-color 0.14s ease;
}
.expand-btn:hover {
  background: var(--st-card-hover);
  border-color: var(--st-line-strong);
}
.expand-btn:active {
  border-color: var(--st-accent);
  background: var(--st-card-hover);
}
.expand-btn:focus-visible {
  outline: none;
  border-color: var(--st-accent);
  box-shadow: inset 0 0 0 1px var(--st-accent);
}
</style>
