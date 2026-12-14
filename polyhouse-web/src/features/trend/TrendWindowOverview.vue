<script setup lang="ts">
import { computed, defineAsyncComponent, ref, watch } from 'vue'
import { ElIcon } from 'element-plus'
import { ArrowLeft, ArrowRight, StarFilled, TopRight } from '@element-plus/icons-vue'
import type { TrendAnnualHeaderMeta } from './TrendAnnualPanel.vue'
import type {
  TrendBriefing,
  TrendWindowAppearancePoint,
  TrendWindowCategoryStat,
  TrendWindowCycle,
  TrendWindowDailyPulse,
  TrendWindowDays,
  TrendWindowRecurringRepo,
  TrendWindowSampleRepo,
  TrendWindowStats,
} from '../../api/trend'
import TrendWindowBriefing from './TrendWindowBriefing.vue'
import { languageColor } from './languageColors'
import {
  categoryAccentColor,
  categoryLabel,
  categoryPillStyle,
  shortTrendDate,
  trendDeltaBadge,
  trendMedianNumber,
  trendNumber,
  trendPercent,
  trendTime,
  trendWowCountBadge,
  trendWowDeltaBadge,
} from './presentation'

const TrendAnnualPanel = defineAsyncComponent(() => import('./TrendAnnualPanel.vue'))

interface Props {
  /** 7/30 日确定性统计数据，加载中或失败时为 null。 */
  stats: TrendWindowStats | null
  /** 可选 7 日 AI 风口简报；30 日模式、未生成（ABSENT）或加载失败时为 null，无缝保持纯净确定性统计。 */
  briefing?: TrendBriefing | null
  /** 当前观察周期天数（7 或 30），缺省默认 7。 */
  windowDays?: TrendWindowDays
  /** 是否处于「年度风向（年榜）」模式。 */
  annualMode?: boolean
  /** 年度风向当前选中年份；缺省由服务端返回最新有效年份。 */
  annualYear?: number | null
  /** 正在请求风向统计。 */
  loading: boolean
  /** 加载失败提示。 */
  error: string
  /** 为窗口内任意有效上榜日的仓库生成站内中文精读链接，保持新标签页与键盘访问自然工作。 */
  resolveDetailHref: (fullName: string, targetDate?: string) => string
}

interface Emits {
  retry: []
  updateWindowDays: [days: TrendWindowDays]
  updateCycle: [cycle: TrendWindowCycle]
  updateAnnualYear: [year: number]
  loadedAnnualYear: [year: number]
  openProject: [event: MouseEvent, fullName: string, targetDate?: string]
  openDate: [date: string]
}

interface LanguageDisplaySegment {
  key: string
  label: string
  count: number
  share: number
  shareText: string
  color: string
}

interface TrajectoryCell {
  date: string
  kind: 'present' | 'freeze-present' | 'absent' | 'missing'
  title: string
}

const props = defineProps<Props>()
const emit = defineEmits<Emits>()

const DEFAULT_SAMPLE_LIMIT = 3
const DEFAULT_RECURRING_LIMIT = 5
const TOP_LANGUAGE_LIMIT = 6
const pulseLegendItems = [
  { dot: 'solid', label: '更新' },
  { dot: 'hollow', label: '同榜' },
  { dot: 'missing', label: '缺采' },
] as const
const skeletonKpis = [1, 2, 3, 4] as const
const skeletonPanels = [
  { id: 'pulse', hasSub: false },
  { id: 'structure', hasSub: true },
] as const
const expandedCategories = ref<Record<string, boolean>>({})
const recurringExpanded = ref(false)
const scopeOpen = ref(false)
const hoveredPulse = ref<TrendWindowDailyPulse | null>(null)

watch(
  [() => props.stats?.anchorDate, () => props.windowDays ?? props.stats?.windowDays ?? 7],
  () => {
    expandedCategories.value = {}
    recurringExpanded.value = false
    scopeOpen.value = false
    hoveredPulse.value = null
  },
)

const activeWindowDays = computed<TrendWindowDays>(() =>
  props.windowDays === 30 || (props.windowDays === undefined && props.stats?.windowDays === 30)
    ? 30
    : 7,
)
const isAnnualMode = computed(() => Boolean(props.annualMode))
const isMonthWindow = computed(() => !isAnnualMode.value && activeWindowDays.value === 30)
const isWeekWindow = computed(() => !isAnnualMode.value && activeWindowDays.value === 7)
const annualMeta = ref<TrendAnnualHeaderMeta | null>(null)
const annualAvailableYears = computed(() => annualMeta.value?.availableYears ?? [])
const annualActiveYear = computed(
  () => annualMeta.value?.year ?? props.annualYear ?? new Date().getFullYear(),
)
const annualYearIdx = computed(() => annualAvailableYears.value.indexOf(annualActiveYear.value))
const canStepOlderAnnualYear = computed(
  () => annualYearIdx.value >= 0 && annualYearIdx.value < annualAvailableYears.value.length - 1,
)
const canStepNewerAnnualYear = computed(() => annualYearIdx.value > 0)
const annualStatusTagText = computed(() => {
  const meta = annualMeta.value
  if (!meta || meta.status !== 'READY') return ''
  return meta.inProgress
    ? `${meta.year} 年度进行中 · 已归档 ${meta.effectiveDays} 个有效更新日`
    : `${meta.year} 年度归档 · 共 ${meta.effectiveDays} 个有效更新日`
})

function onAnnualMetaChange(meta: TrendAnnualHeaderMeta): void {
  annualMeta.value = meta
}

function stepAnnualYear(direction: 'older' | 'newer'): void {
  const idx = annualYearIdx.value
  if (idx < 0) return
  const nextIdx = direction === 'older' ? idx + 1 : idx - 1
  const target = annualAvailableYears.value[nextIdx]
  if (target !== undefined) emit('updateAnnualYear', target)
}

function onSelectAnnualYear(event: Event): void {
  const parsed = Number((event.target as HTMLSelectElement).value)
  if (Number.isInteger(parsed)) emit('updateAnnualYear', parsed)
}

function selectCycle(cycle: TrendWindowCycle): void {
  emit('updateCycle', cycle)
  if (cycle === 7 || cycle === 30) {
    emit('updateWindowDays', cycle)
  }
}
const isCompactPulse = computed(() => (props.stats?.dailyPulse.length ?? 0) > 10)

const hasMoreRecurring = computed(
  () => (props.stats?.recurringRepos.length ?? 0) > DEFAULT_RECURRING_LIMIT,
)

const visibleRecurringRepos = computed(() => {
  const list = props.stats?.recurringRepos ?? []
  return recurringExpanded.value ? list : list.slice(0, DEFAULT_RECURRING_LIMIT)
})

const isSmallSample = computed(() => props.stats?.sampleStatus === 'INSUFFICIENT')

const effectiveDays = computed(() => props.stats?.effectiveDays ?? props.stats?.coveredDays ?? 0)
const naturalSpanDays = computed(
  () => props.stats?.naturalSpanDays ?? props.stats?.windowDays ?? 7,
)

const sampleBadge = computed(() => {
  if (!props.stats) return ''
  if (props.stats.sampleStatus === 'INSUFFICIENT') return '样本偏少'
  if (props.stats.sampleStatus === 'LIMITED') return '观察中'
  return ''
})

const windowCoverageLabel = computed(() => {
  if (!props.stats) return ''
  const eff = effectiveDays.value
  const span = naturalSpanDays.value
  const target = props.stats.windowDays
  if (eff >= target && span <= target) return `覆盖 ${eff}/${target} 有效日`
  if (eff >= target && span > target) return `${eff} 份有效更新 · 跨 ${span} 日`
  const suffix = sampleBadge.value ? ` · ${sampleBadge.value}` : ''
  return span > eff
    ? `${eff}/${target} 有效更新 · 跨 ${span} 日${suffix}`
    : `覆盖 ${eff}/${target} 天${suffix}`
})

const missingDatesText = computed(() =>
  props.stats ? props.stats.missingDates.map(shortTrendDate).join('、') : '',
)

const duplicateDatesText = computed(() =>
  props.stats ? props.stats.duplicateDates.map(shortTrendDate).join('、') : '',
)

const pulseSummaryText = computed(() => {
  if (!props.stats?.dailyPulse.length) return ''
  const updated = props.stats.dailyPulse.filter((d) => d.status === 'UPDATED').length
  const unchanged = props.stats.dailyPulse.filter((d) => d.status === 'UNCHANGED').length
  const missing = props.stats.dailyPulse.filter((d) => d.status === 'MISSING').length
  const parts: string[] = [`${updated} 更新`]
  if (unchanged > 0) parts.push(`${unchanged} 同榜`)
  if (missing > 0) parts.push(`${missing} 缺采`)
  return parts.join(' · ')
})

const scopeSummaryHint = computed(() => {
  if (!props.stats) return ''
  const parts: string[] = [`锚点日 ${props.stats.anchorSummary.totalItems} 项`]
  if (props.stats.duplicateDates.length) {
    parts.push(`去重同榜 ${props.stats.duplicateDates.length} 天`)
  }
  if (props.stats.missingDates.length) parts.push(`缺采 ${props.stats.missingDates.length} 天`)
  if (props.stats.windowSummary.staleClassifiedRepoCount > 0) {
    parts.push(`含 ${props.stats.windowSummary.staleClassifiedRepoCount} 项旧稿归类`)
  }
  return parts.join(' · ')
})

const proportionSegments = computed(() => {
  if (!props.stats || isSmallSample.value) return []
  return props.stats.categories
    .map((cat) => ({
      category: cat.category,
      label: categoryLabel(cat.category),
      share: cat.windowShare ?? 0,
      shareText: trendPercent(cat.windowShare),
      count: cat.windowUniqueCount,
      color: categoryAccentColor(cat.category),
    }))
    .filter((seg) => seg.share > 0)
})

const languageSegments = computed<LanguageDisplaySegment[]>(() => {
  const raw = props.stats?.languages ?? []
  const total = props.stats?.windowSummary.uniqueRepoCount ?? 0
  if (!raw.length || total <= 0) return []

  const named = raw.filter((item) => item.language !== null)
  const unknown = raw.find((item) => item.language === null) ?? null
  const topNamed = named.slice(0, TOP_LANGUAGE_LIMIT)
  const restNamed = named.slice(TOP_LANGUAGE_LIMIT)

  const segments: LanguageDisplaySegment[] = topNamed.map((item) => {
    const share = item.windowShare ?? item.windowUniqueCount / total
    return {
      key: `lang:${item.language}`,
      label: item.language!,
      count: item.windowUniqueCount,
      share,
      shareText: trendPercent(share),
      color: languageColor(item.language),
    }
  })

  if (restNamed.length > 0) {
    const restCount = restNamed.reduce((sum, item) => sum + item.windowUniqueCount, 0)
    const restShare = restCount / total
    segments.push({
      key: 'lang:__others__',
      label: `其他 ${restNamed.length} 种语言`,
      count: restCount,
      share: restShare,
      shareText: trendPercent(restShare),
      color: '#6e7f8d',
    })
  }

  if (unknown && unknown.windowUniqueCount > 0) {
    const unknownShare = unknown.windowShare ?? unknown.windowUniqueCount / total
    segments.push({
      key: 'lang:__unknown__',
      label: '未标注',
      count: unknown.windowUniqueCount,
      share: unknownShare,
      shareText: trendPercent(unknownShare),
      color: languageColor(null),
    })
  }

  return segments.filter((seg) => seg.count > 0)
})

const prevRangeHint = computed(() => {
  const prev = props.stats?.previousComparison
  if (!prev) return ''
  return `${shortTrendDate(prev.windowStart)} ～ ${shortTrendDate(prev.windowEnd)}，${prev.effectiveDays} 份有效更新`
})

const uniqueWowBadge = computed(() => {
  if (!props.stats || isSmallSample.value || !props.stats.previousComparison) return null
  const prev = props.stats.previousComparison
  return trendWowCountBadge(
    prev.uniqueRepoDelta,
    prev.uniqueRepoDeltaRate,
    prev.uniqueRepoCount,
    prevRangeHint.value,
  )
})

const categoryEntries = computed(() => {
  const prev = props.stats?.previousComparison ?? null
  const prevByCat = new Map(
    (prev?.categoryComparisons ?? []).map((item) => [item.category, item]),
  )
  return (props.stats?.categories ?? []).map((cat) => {
    if (isSmallSample.value) {
      return { cat, delta: null }
    }
    const wow = prevByCat.get(cat.category)
    if (prev && wow && wow.shareDelta !== null) {
      return {
        cat,
        delta: trendWowDeltaBadge(wow.shareDelta, prevRangeHint.value),
      }
    }
    return {
      cat,
      delta: trendDeltaBadge(cat.shareDelta),
    }
  })
})

function barWidth(share: number | null): string {
  if (share === null) return '0%'
  return `${Math.max(4, Math.round(share * 100))}%`
}

function isCategoryExpanded(category: string): boolean {
  return Boolean(expandedCategories.value[category])
}

function toggleCategory(category: string) {
  expandedCategories.value = {
    ...expandedCategories.value,
    [category]: !expandedCategories.value[category],
  }
}

function visibleRepos(cat: TrendWindowCategoryStat): TrendWindowSampleRepo[] {
  return isCategoryExpanded(cat.category)
    ? cat.sampleRepos
    : cat.sampleRepos.slice(0, DEFAULT_SAMPLE_LIMIT)
}

function sampleTargetDate(repo: TrendWindowSampleRepo): string | null {
  if (repo.latestAppearedDate) return repo.latestAppearedDate
  if (repo.inAnchorDay && props.stats?.anchorDate) return props.stats.anchorDate
  return null
}

function recurringTargetDate(repo: TrendWindowRecurringRepo): string | null {
  if (repo.latestAppearedDate) return repo.latestAppearedDate
  if (repo.appearedDates.length) return repo.appearedDates[0]!
  if (repo.inAnchorDay && props.stats?.anchorDate) return props.stats.anchorDate
  return null
}

function pulseHeatTone(day: TrendWindowDailyPulse): string {
  if (day.status === 'MISSING') return 'is-missing'
  if (day.status === 'UNCHANGED') return 'is-unchanged'
  if (day.newFaceCount === null || day.itemCount <= 0) return 'is-updated heat-mid'
  const ratio = day.newFaceCount / day.itemCount
  if (ratio >= 0.45) return 'is-updated heat-high'
  if (ratio >= 0.2) return 'is-updated heat-mid'
  return 'is-updated heat-low'
}

function setHoveredPulse(day: TrendWindowDailyPulse) {
  hoveredPulse.value = day
}

function clearHoveredPulse(date: string) {
  if (hoveredPulse.value?.date === date) hoveredPulse.value = null
}

/** 30 日热力图顶栏即时读数：悬停或键盘聚焦任一日格即零延迟显示当日详情，移开后恢复日期区间说明。 */
const pulseLiveReadout = computed(() => {
  const day = hoveredPulse.value
  if (day) {
    const short = shortTrendDate(day.date)
    if (day.status === 'MISSING') return `${short} · 当日缺采（未收录）`
    if (day.status === 'UNCHANGED') {
      return day.duplicateOfDate
        ? `${short} · 与 ${shortTrendDate(day.duplicateOfDate)} 同榜 · 点击查看日刊`
        : `${short} · 与前一期同榜 · 点击查看日刊`
    }
    const fresh = day.newFaceCount !== null ? `，+${day.newFaceCount} 新面孔` : '，基准有效日'
    return `${short} · 有效更新（${day.itemCount} 项${fresh}）· 点击查看`
  }
  if (!props.stats) return ''
  return `${shortTrendDate(props.stats.windowStart)} ～ ${shortTrendDate(props.stats.windowEnd)} · 点击色块直达当日日刊`
})

function pulseSlotAriaLabel(day: TrendWindowDailyPulse): string {
  if (day.status === 'MISSING') return `${day.date}，当日缺采`
  if (day.status === 'UNCHANGED') {
    return day.duplicateOfDate
      ? `${day.date}，与 ${shortTrendDate(day.duplicateOfDate)} 同榜（未刷新），点击查看该期日刊`
      : `${day.date}，与前一期同榜（未刷新），点击查看该期日刊`
  }
  const freshText =
    day.newFaceCount !== null ? `，较前有效日新增 ${day.newFaceCount} 个新面孔` : '，窗口基准有效日'
  return `${day.date}，有效更新日（收录 ${day.itemCount} 项）${freshText}，点击查看该期日刊`
}

function buildTrajectoryCells(repo: TrendWindowRecurringRepo): TrajectoryCell[] {
  const pulse = props.stats?.dailyPulse ?? []
  if (!pulse.length) return []

  const pointByDate = new Map<string, TrendWindowAppearancePoint>()
  for (const pt of repo.appearedHistory) {
    pointByDate.set(pt.date, pt)
  }
  const appearedSet = new Set(repo.appearedDates)

  return pulse.map((day) => {
    const short = shortTrendDate(day.date)
    if (day.status === 'MISSING') {
      return { date: day.date, kind: 'missing', title: `${short} · 当日缺采` }
    }
    if (day.status === 'UNCHANGED') {
      const presentOnOrigin = day.duplicateOfDate ? appearedSet.has(day.duplicateOfDate) : false
      if (presentOnOrigin) {
        return {
          date: day.date,
          kind: 'freeze-present',
          title: `${short} · 同 ${shortTrendDate(day.duplicateOfDate!)} 榜（冻榜折合，不重复计天）`,
        }
      }
      return { date: day.date, kind: 'absent', title: `${short} · 同榜日未在榜` }
    }
    if (appearedSet.has(day.date)) {
      const pt = pointByDate.get(day.date)
      const rankPart = pt ? ` · 第 ${pt.rankNum} 名` : ''
      const starPart =
        pt && pt.starsAdded !== null ? ` · +${trendNumber(pt.starsAdded)}★` : ''
      return {
        date: day.date,
        kind: 'present',
        title: `${short}${rankPart}${starPart}`,
      }
    }
    return { date: day.date, kind: 'absent', title: `${short} · 未在榜` }
  })
}
</script>

<template>
  <section
    class="window-view"
    :aria-label="isAnnualMode ? '年度风向与年榜' : isMonthWindow ? '近 30 日风向观察' : '七日风向观察'"
  >
    <header class="window-head">
      <div class="head-title">
        <h2>{{ isAnnualMode ? '年度风向与年榜' : isMonthWindow ? '近 30 日风向观察' : '七日风向观察' }}</h2>
        <span v-if="!isAnnualMode && stats" class="status-tag" :class="stats.sampleStatus.toLowerCase()">
          {{ windowCoverageLabel }}
        </span>
        <span v-else-if="isAnnualMode && annualStatusTagText" class="status-tag">
          {{ annualStatusTagText }}
        </span>
      </div>
      <div class="head-controls">
        <div class="window-cycle-switch" role="group" aria-label="观察周期切换">
          <button
            type="button"
            class="cycle-btn"
            :class="{ active: isWeekWindow }"
            :aria-pressed="isWeekWindow"
            @click="selectCycle(7)"
          >
            近 7 日
          </button>
          <button
            type="button"
            class="cycle-btn"
            :class="{ active: isMonthWindow }"
            :aria-pressed="isMonthWindow"
            @click="selectCycle(30)"
          >
            近 30 日
          </button>
          <button
            type="button"
            class="cycle-btn"
            :class="{ active: isAnnualMode }"
            :aria-pressed="isAnnualMode"
            @click="selectCycle('annual')"
          >
            年度
          </button>
        </div>
        <div v-if="isAnnualMode" class="annual-year-switcher" role="group" aria-label="年度切换器">
          <button
            type="button"
            class="year-step-btn"
            :disabled="!canStepOlderAnnualYear"
            aria-label="查看上一年"
            @click="stepAnnualYear('older')"
          >
            <ElIcon aria-hidden="true"><ArrowLeft /></ElIcon>
          </button>
          <select
            v-if="annualAvailableYears.length"
            class="year-select"
            aria-label="选择统计年份"
            :value="annualActiveYear"
            @change="onSelectAnnualYear"
          >
            <option v-for="y in annualAvailableYears" :key="y" :value="y">{{ y }} 年</option>
          </select>
          <span v-else class="year-placeholder">{{ annualActiveYear }} 年</span>
          <button
            type="button"
            class="year-step-btn"
            :disabled="!canStepNewerAnnualYear"
            aria-label="查看下一年"
            @click="stepAnnualYear('newer')"
          >
            <ElIcon aria-hidden="true"><ArrowRight /></ElIcon>
          </button>
        </div>
        <time v-else-if="stats" class="window-range"
          >{{ stats.windowStart }} ～ {{ stats.windowEnd }}</time
        >
      </div>
    </header>

    <TrendAnnualPanel
      v-if="isAnnualMode"
      :year="annualYear ?? null"
      :embedded-head="true"
      :resolve-detail-href="resolveDetailHref"
      @update-year="(y) => emit('updateAnnualYear', y)"
      @loaded-year="(y) => emit('loadedAnnualYear', y)"
      @meta-change="onAnnualMetaChange"
      @open-project="(event, name, targetDate) => emit('openProject', event, name, targetDate)"
    />
    <div v-else-if="loading && !stats" class="window-skeleton" role="status" aria-busy="true">
      <p class="skeleton-sr">正在汇总{{ isMonthWindow ? '近 30 日' : '七日' }}风向统计…</p>
      <div class="kpi-strip" aria-hidden="true">
        <div v-for="idx in skeletonKpis" :key="idx" class="sk-card">
          <span class="sk-line sk-label" />
          <span class="sk-line sk-value" />
          <span class="sk-line sk-sub" />
        </div>
      </div>
      <div v-for="panel in skeletonPanels" :key="panel.id" class="sk-panel" aria-hidden="true">
        <span class="sk-line sk-panel-title" />
        <span class="sk-line sk-bar" />
        <span v-if="panel.hasSub" class="sk-line sk-sub" />
      </div>
    </div>
    <div v-else-if="error && !stats" class="state" role="alert">
      <p>{{ error }}</p>
      <div class="state-actions">
        <button type="button" class="retry-btn" @click="emit('retry')">重试统计</button>
        <button
          v-if="isMonthWindow"
          type="button"
          class="retry-btn secondary"
          @click="emit('updateWindowDays', 7)"
        >
          切回近 7 日
        </button>
      </div>
    </div>
    <template v-else-if="stats">
      <TrendWindowBriefing
        v-if="!isMonthWindow"
        :briefing="briefing ?? null"
        :resolve-detail-href="resolveDetailHref"
        @open-project="(event, name, targetDate) => emit('openProject', event, name, targetDate)"
      />

      <div class="kpi-strip" aria-label="窗口核心覆盖指标">
        <div class="kpi-item tone-ocean">
          <span class="kpi-label">去重独立仓库</span>
          <div class="kpi-value-row">
            <strong class="kpi-value">{{ stats.windowSummary.uniqueRepoCount }}</strong>
            <span
              v-if="uniqueWowBadge"
              class="delta-badge kpi-wow"
              :class="uniqueWowBadge.tone"
              :title="uniqueWowBadge.detail"
            >
              <span v-if="uniqueWowBadge.arrow" aria-hidden="true">{{ uniqueWowBadge.arrow }}</span>
              {{ uniqueWowBadge.label }}
            </span>
          </div>
          <span class="kpi-sub">
            <template v-if="stats.turnoverRate !== null">
              有效日均换新 {{ trendPercent(stats.turnoverRate) }} · 累计
              {{ stats.windowSummary.totalAppearances }} 人次
            </template>
            <template v-else>累计 {{ stats.windowSummary.totalAppearances }} 上榜人次</template>
          </span>
        </div>
        <div class="kpi-item tone-teal">
          <span class="kpi-label">已分类仓库</span>
          <strong class="kpi-value">{{ stats.windowSummary.classifiedRepoCount }}</strong>
          <span class="kpi-sub"
            >占比分母 · 清单 {{ stats.windowSummary.docListRepoCount }} / 待解读
            {{ stats.windowSummary.missingInsightRepoCount }}</span
          >
        </div>
        <div class="kpi-item tone-gold">
          <span class="kpi-label">多日上榜仓库</span>
          <strong class="kpi-value">{{ stats.recurringRepos.length }}</strong>
          <span class="kpi-sub">窗口内至少上榜 2 份有效日</span>
        </div>
        <div class="kpi-item tone-dusk">
          <span class="kpi-label">有效涨星样本</span>
          <strong class="kpi-value"
            >{{ stats.windowSummary.starsKnownRepoCount }}/{{
              stats.windowSummary.uniqueRepoCount
            }}</strong
          >
          <span class="kpi-sub">缺失涨星严格不计零</span>
        </div>
      </div>

      <!-- 样本不足 3 份有效更新时外露温和提醒；30 日积累进度统一收进下方口径折叠区，保持 7/30 日骨架一致。 -->
      <p v-if="isSmallSample" class="small-sample-banner" role="status">
        当前窗口仅含 {{ effectiveDays }} 份有效更新（不足 3
        份），以下仅列举基础覆盖与代表项目，不做分类占比变化或风向排名。
      </p>

      <section class="sample-base-card" aria-label="窗口样本脉搏与统计口径">
        <div class="sample-base-head">
          <div class="pulse-title-group">
            <span class="pulse-title">窗口样本脉搏</span>
            <span v-if="pulseSummaryText" class="pulse-summary">{{ pulseSummaryText }}</span>
          </div>
          <button
            type="button"
            class="scope-toggle"
            :aria-expanded="scopeOpen"
            aria-controls="window-scope-notes"
            @click="scopeOpen = !scopeOpen"
          >
            <span class="scope-toggle-label">统计口径与样本说明</span>
            <span class="scope-hint">{{ scopeSummaryHint }}</span>
            <span class="scope-caret" :class="{ open: scopeOpen }" aria-hidden="true">▸</span>
          </button>
        </div>

        <!-- 30 日多周期（>10 格）：紧凑热力微条阵列（桌面单行、平板 15 列、手机 10 列），绝不撑破窄屏。 -->
        <div
          v-if="stats.dailyPulse.length && isCompactPulse"
          class="pulse-heatmap-wrap"
          role="group"
          aria-label="近 30 日逐日样本热力脉搏"
        >
          <div class="pulse-heatmap-meta">
            <span
              class="pulse-heatmap-span"
              :class="{ 'is-live': Boolean(hoveredPulse) }"
              aria-live="polite"
              >{{ pulseLiveReadout }}</span
            >
            <span class="pulse-heatmap-legend" aria-hidden="true">
              <span v-for="item in pulseLegendItems" :key="item.dot" class="legend-chip">
                <i class="pulse-dot" :class="item.dot" />{{ item.label }}
              </span>
            </span>
          </div>
          <div
            class="pulse-heatmap"
            :style="{ '--pulse-cols': String(stats.dailyPulse.length) }"
          >
            <template v-for="day in stats.dailyPulse" :key="day.date">
              <button
                v-if="day.status !== 'MISSING'"
                type="button"
                class="pulse-heat-cell"
                :class="pulseHeatTone(day)"
                :title="pulseSlotAriaLabel(day)"
                :aria-label="pulseSlotAriaLabel(day)"
                @mouseenter="setHoveredPulse(day)"
                @mouseleave="clearHoveredPulse(day.date)"
                @focus="setHoveredPulse(day)"
                @blur="clearHoveredPulse(day.date)"
                @click="emit('openDate', day.date)"
              />
              <span
                v-else
                class="pulse-heat-cell is-missing"
                role="img"
                :title="pulseSlotAriaLabel(day)"
                :aria-label="pulseSlotAriaLabel(day)"
                @mouseenter="setHoveredPulse(day)"
                @mouseleave="clearHoveredPulse(day.date)"
              />
            </template>
          </div>
        </div>

        <div
          v-else-if="stats.dailyPulse.length"
          class="pulse-rail"
          role="group"
          aria-label="逐日样本状态"
        >
          <template v-for="day in stats.dailyPulse" :key="day.date">
            <button
              v-if="day.status !== 'MISSING'"
              type="button"
              class="pulse-slot"
              :class="day.status === 'UPDATED' ? 'is-updated' : 'is-unchanged'"
              :title="pulseSlotAriaLabel(day)"
              :aria-label="pulseSlotAriaLabel(day)"
              @click="emit('openDate', day.date)"
            >
              <span class="pulse-date">{{ shortTrendDate(day.date) }}</span>
              <span class="pulse-badge">
                <span
                  class="pulse-dot"
                  :class="day.status === 'UPDATED' ? 'solid' : 'hollow'"
                  aria-hidden="true"
                />
                <template v-if="day.status === 'UPDATED'">
                  {{ day.newFaceCount !== null ? `+${day.newFaceCount}` : '基准' }}
                </template>
                <template v-else>同榜</template>
              </span>
            </button>
            <div
              v-else
              class="pulse-slot is-missing"
              role="group"
              :title="pulseSlotAriaLabel(day)"
              :aria-label="pulseSlotAriaLabel(day)"
            >
              <span class="pulse-date">{{ shortTrendDate(day.date) }}</span>
              <span class="pulse-badge">
                <span class="pulse-dot missing" aria-hidden="true" />缺采
              </span>
            </div>
          </template>
        </div>

        <div v-if="scopeOpen" id="window-scope-notes" class="scope-notes">
          <p v-if="isMonthWindow && effectiveDays < 30">
            积累进度：当前已归档 {{ effectiveDays }} 份有效更新，展示近
            {{ effectiveDays }} 份累计风向（满 30 份后自动滚动更新）。
          </p>
          <p v-if="isMonthWindow">
            零模型费用 · 基于 005 派生索引轻聚合 · 收齐 30 份独立有效更新（最长回溯 45 个自然日硬刹车） · 非 GitHub 官方月榜。
          </p>
          <p v-else>
            零模型费用 · 收齐 7 份独立有效更新（最长回溯 10 个自然日硬刹车） · 非 GitHub 官方周榜。
          </p>
          <p v-if="stats.previousComparison">
            周环比对照：紧邻上期有效窗 {{ stats.previousComparison.windowStart }} ～
            {{ stats.previousComparison.windowEnd }}（{{
              stats.previousComparison.effectiveDays
            }}
            份有效更新，去重 {{ stats.previousComparison.uniqueRepoCount }} 个仓库，与本期严格零重叠）。
          </p>
          <p v-if="stats.duplicateDates.length">
            同榜去重日期：{{ duplicateDatesText }}（成员与名次顺序和前有效日完全一致，折合不虚增样本与连榜）。
          </p>
          <p v-if="stats.missingDates.length">
            缺采日期：{{ missingDatesText }}（未采集日期不补猜，连续上榜遇缺口自然断开）。
          </p>
          <p>
            锚点日（{{ shortTrendDate(stats.anchorDate) }}）共
            {{ stats.anchorSummary.totalItems }} 项：已分类
            {{ stats.anchorSummary.classifiedItems }}、资料清单
            {{ stats.anchorSummary.docListItems }}、待解读
            {{ stats.anchorSummary.missingInsightItems }}。
          </p>
          <p v-if="stats.windowSummary.staleClassifiedRepoCount > 0">
            旧稿归类提示：{{
              stats.windowSummary.staleClassifiedRepoCount
            }}
            个仓库的分类来自沿用旧解读<template v-if="stats.windowSummary.oldestStaleAnalyzedAt"
              >（最早原稿生成于
              {{ trendTime(stats.windowSummary.oldestStaleAnalyzedAt) }}，北京时间）</template
            >。
          </p>
          <p v-if="stats.windowSummary.unverifiedIdentityCount > 0">
            身份核对提示：{{ stats.windowSummary.unverifiedIdentityCount }}
            个仓库在窗口内缺少稳定 GitHub 编号，暂按仓库全名去重。
          </p>
        </div>
      </section>

      <section class="editorial-section" aria-labelledby="window-structure-heading">
        <div class="section-bar">
          <h3 id="window-structure-heading">结构分布总览</h3>
          <span class="section-denom"
            >已分类 {{ stats.windowSummary.classifiedRepoCount }} / 去重
            {{ stats.windowSummary.uniqueRepoCount }} 个仓库</span
          >
        </div>

        <!-- 方案一：技术赛道占比与编程语言风向融于同一张双层总览卡，置于分类明细之前形成“总览 → 明细”连贯动线。 -->
        <div
          v-if="proportionSegments.length || languageSegments.length"
          class="structure-overview-card"
          aria-label="技术赛道与编程语言结构总览"
        >
          <div v-if="proportionSegments.length" class="structure-layer proportion-overview">
            <div class="structure-layer-head">
              <span class="structure-layer-title">技术赛道占比</span>
              <span class="structure-layer-denom"
                >已分类去重 {{ stats.windowSummary.classifiedRepoCount }} 个仓库</span
              >
            </div>
            <div class="stacked-bar" aria-hidden="true">
              <span
                v-for="seg in proportionSegments"
                :key="seg.category"
                class="stacked-seg"
                :style="{ flexGrow: seg.share, backgroundColor: seg.color }"
              />
            </div>
            <ul class="proportion-legend" aria-label="技术赛道占比总览">
              <li v-for="seg in proportionSegments" :key="seg.category">
                <span
                  class="legend-dot"
                  :style="{ backgroundColor: seg.color }"
                  aria-hidden="true"
                />
                <span class="legend-name">{{ seg.label }}</span>
                <span class="legend-share">{{ seg.shareText }}</span>
              </li>
            </ul>
          </div>

          <div
            v-if="languageSegments.length"
            class="structure-layer language-overview"
            :class="{ 'has-divider': proportionSegments.length > 0 }"
            aria-label="编程语言风向分布"
          >
            <div class="structure-layer-head">
              <span class="structure-layer-title">编程语言风向</span>
              <span class="structure-layer-denom"
                >覆盖全部 {{ stats.windowSummary.uniqueRepoCount }} 个去重仓库</span
              >
            </div>
            <div class="stacked-bar" aria-hidden="true">
              <span
                v-for="seg in languageSegments"
                :key="seg.key"
                class="stacked-seg"
                :style="{ flexGrow: seg.share, backgroundColor: seg.color }"
              />
            </div>
            <ul class="proportion-legend" aria-label="编程语言占比总览">
              <li v-for="seg in languageSegments" :key="seg.key">
                <span
                  class="legend-dot"
                  :style="{ backgroundColor: seg.color }"
                  aria-hidden="true"
                />
                <span class="legend-name">{{ seg.label }}</span>
                <span class="legend-share">{{ seg.count }} · {{ seg.shareText }}</span>
              </li>
            </ul>
          </div>
        </div>

        <p v-if="!stats.categories.length" class="empty-note">
          当前窗口暂无具备有效分类的解读（资料清单
          {{ stats.windowSummary.docListRepoCount }} 个，待解读
          {{ stats.windowSummary.missingInsightRepoCount }} 个）。
        </p>
        <div v-else class="category-grid">
            <article
              v-for="{ cat, delta } in categoryEntries"
              :key="cat.category"
              class="category-item"
              :style="{ '--cat-accent': categoryAccentColor(cat.category) }"
            >
              <div class="cat-top">
                <div class="cat-title-wrap">
                  <span v-if="!isSmallSample" class="cat-dot" aria-hidden="true" />
                  <strong class="cat-name">{{ categoryLabel(cat.category) }}</strong>
                  <span
                    v-if="cat.staleClassifiedCount > 0"
                    class="stale-dot"
                    :aria-label="`含 ${cat.staleClassifiedCount} 个沿用旧解读归类`"
                    :title="
                      cat.oldestStaleAnalyzedAt
                        ? `含 ${cat.staleClassifiedCount} 个沿用旧解读归类（最早 ${trendTime(cat.oldestStaleAnalyzedAt)}）`
                        : `含 ${cat.staleClassifiedCount} 个沿用旧解读归类`
                    "
                    >含旧稿</span
                  >
                </div>
                <span class="cat-count">
                  {{ cat.windowUniqueCount }} 个仓库
                  <template v-if="!isSmallSample && cat.windowShare !== null">
                    · {{ trendPercent(cat.windowShare) }}
                  </template>
                </span>
              </div>
              <div
                v-if="!isSmallSample && cat.windowShare !== null"
                class="share-track"
                aria-hidden="true"
              >
                <div class="share-fill" :style="{ width: barWidth(cat.windowShare) }" />
              </div>
              <div class="cat-metrics-row">
                <span class="metric-piece">
                  今日 <strong>{{ cat.anchorDayCount }} 个</strong>
                  <span
                    v-if="delta"
                    class="delta-badge"
                    :class="delta.tone"
                    :title="delta.detail"
                  >
                    <span v-if="delta.arrow" aria-hidden="true">{{ delta.arrow }}</span>
                    {{ delta.label }}
                  </span>
                </span>
                <span class="metric-piece">
                  <template v-if="cat.medianStarsAdded !== null">
                    中位
                    <strong class="star-metric">
                      <ElIcon aria-hidden="true"><StarFilled /></ElIcon>+{{
                        trendMedianNumber(cat.medianStarsAdded)
                      }}
                    </strong>
                    <span v-if="cat.maxRepoStarsAdded !== null" class="muted">
                      最高 +{{ trendNumber(cat.maxRepoStarsAdded) }}
                    </span>
                  </template>
                  <template v-else><span class="muted">涨星样本未知</span></template>
                </span>
              </div>
              <div v-if="cat.sampleRepos.length" class="sample-repos">
                <div class="sample-head">
                  <span class="sample-label">代表项目</span>
                  <button
                    v-if="cat.sampleRepos.length > DEFAULT_SAMPLE_LIMIT"
                    type="button"
                    class="more-repos-btn"
                    :aria-expanded="isCategoryExpanded(cat.category)"
                    @click="toggleCategory(cat.category)"
                  >
                    {{
                      isCategoryExpanded(cat.category)
                        ? '收起'
                        : `展开全部 ${cat.sampleRepos.length} 个`
                    }}
                  </button>
                </div>
                <ul class="sample-chips">
                  <li v-for="repo in visibleRepos(cat)" :key="repo.fullName" class="sample-chip">
                    <a
                      v-if="sampleTargetDate(repo)"
                      class="repo-link"
                      :href="resolveDetailHref(repo.fullName, sampleTargetDate(repo) ?? undefined)"
                      @click="
                        emit(
                          'openProject',
                          $event,
                          repo.fullName,
                          sampleTargetDate(repo) ?? undefined,
                        )
                      "
                      >{{ repo.fullName }}</a
                    >
                    <a
                      v-else
                      class="repo-link"
                      :href="repo.repoUrl"
                      target="_blank"
                      rel="noopener noreferrer"
                      >{{ repo.fullName
                      }}<ElIcon class="ext-icon" aria-hidden="true"><TopRight /></ElIcon
                    ></a>
                    <span class="chip-meta">
                      <template v-if="!repo.inAnchorDay && sampleTargetDate(repo)"
                        >{{ shortTrendDate(sampleTargetDate(repo) ?? '') }}期</template
                      >
                      <template
                        v-if="!repo.inAnchorDay && sampleTargetDate(repo) && (repo.appearanceDays >= 2 || repo.latestStarsAdded !== null)"
                      >
                        ·
                      </template>
                      <template v-if="repo.appearanceDays >= 2"
                        >{{ repo.appearanceDays }}天</template
                      >
                      <template v-if="repo.appearanceDays >= 2 && repo.latestStarsAdded !== null">
                        ·
                      </template>
                      <template v-if="repo.latestStarsAdded !== null"
                        >+{{ trendNumber(repo.latestStarsAdded) }}</template
                      >
                    </span>
                    <a
                      v-if="sampleTargetDate(repo)"
                      class="inline-ext-btn"
                      :href="repo.repoUrl"
                      target="_blank"
                      rel="noopener noreferrer"
                      :aria-label="`在 GitHub 打开 ${repo.fullName}`"
                      :title="`在 GitHub 打开 ${repo.fullName}`"
                    >
                      <ElIcon aria-hidden="true"><TopRight /></ElIcon>
                    </a>
                  </li>
                </ul>
              </div>
            </article>
          </div>
      </section>

      <!-- 本周爆发黑马（Top 5）：与多日上榜前排严格零重复，扫读免点击。 -->
      <section
        v-if="stats.breakoutRepos.length"
        class="editorial-section"
        aria-labelledby="window-breakout-heading"
      >
        <div class="section-bar">
          <h3 id="window-breakout-heading">
            {{ isMonthWindow ? '近 30 日爆发黑马' : '本周爆发黑马'
            }}<span class="section-count">（Top {{ stats.breakoutRepos.length }}）</span>
          </h3>
          <span class="section-denom">单日冲榜峰值 · 与多日上榜互补</span>
        </div>
        <div class="breakout-list">
          <article
            v-for="repo in stats.breakoutRepos"
            :key="repo.fullName"
            class="breakout-row"
          >
            <div class="burst-rank" :aria-label="`峰值排名第 ${repo.bestRank} 名`">
              <strong>#{{ String(repo.bestRank).padStart(2, '0') }}</strong>
              <small>{{ shortTrendDate(repo.peakDate) }} 爆发</small>
            </div>
            <div class="rec-body">
              <div class="rec-title-line">
                <h4>
                  <a
                    class="repo-link"
                    :href="resolveDetailHref(repo.fullName, repo.latestAppearedDate)"
                    @click="emit('openProject', $event, repo.fullName, repo.latestAppearedDate)"
                    ><span class="org">{{ repo.fullName.split('/')[0] }}/</span><wbr />{{
                      repo.fullName.split('/')[1]
                    }}</a
                  >
                </h4>
                <a
                  class="inline-ext-btn"
                  :href="repo.repoUrl"
                  target="_blank"
                  rel="noopener noreferrer"
                  :aria-label="`在 GitHub 打开 ${repo.fullName}`"
                  :title="`在 GitHub 打开 ${repo.fullName}`"
                >
                  <ElIcon aria-hidden="true"><TopRight /></ElIcon>
                </a>
                <span
                  v-if="repo.category"
                  class="cat-pill"
                  :style="categoryPillStyle(repo.category)"
                  >{{ categoryLabel(repo.category) }}</span
                >
                <span v-if="repo.primaryLanguage" class="lang-pill">
                  <span
                    class="lang-pill-dot"
                    :style="{ backgroundColor: languageColor(repo.primaryLanguage) }"
                    aria-hidden="true"
                  />
                  {{ repo.primaryLanguage }}
                </span>
                <span v-if="!repo.inAnchorDay" class="off-anchor">
                  {{ shortTrendDate(repo.latestAppearedDate) }} 期
                </span>
                <span v-if="repo.appearanceDays >= 2" class="off-anchor">
                  上榜 {{ repo.appearanceDays }} 天
                </span>
              </div>
              <p v-if="repo.definition" class="rec-definition">{{ repo.definition }}</p>
            </div>
            <span
              class="stars"
              role="img"
              :aria-label="`单日峰值新增星标：${trendNumber(repo.peakStarsAdded)}`"
            >
              <ElIcon aria-hidden="true"><StarFilled /></ElIcon>
              {{ repo.peakStarsAdded === null ? '—' : '+' + trendNumber(repo.peakStarsAdded) }}
            </span>
          </article>
        </div>
      </section>

      <section class="editorial-section" aria-labelledby="window-recurring-heading">
        <div class="section-bar">
          <h3 id="window-recurring-heading">
            多日上榜仓库<span v-if="stats.recurringRepos.length" class="section-count"
              >（共 {{ stats.recurringRepos.length }} 个）</span
            >
          </h3>
          <span class="section-denom">在榜轨迹 · 窗口中位新增星标</span>
        </div>
        <p v-if="!stats.recurringRepos.length" class="empty-note">
          {{
            effectiveDays < 2
              ? '当前窗口仅含 1 份有效更新，尚无法统计多日重复上榜。'
              : '当前窗口内暂无重复上榜的仓库。'
          }}
        </p>
        <div v-else id="window-recurring-list" class="recurring-list">
          <article
            v-for="repo in visibleRecurringRepos"
            :key="repo.fullName"
            class="recurring-row"
          >
            <div class="rec-days" :aria-label="`窗口内上榜 ${repo.appearanceDays} 天`">
              <strong>{{ String(repo.appearanceDays).padStart(2, '0') }}<span>天</span></strong>
              <small>连榜 {{ repo.consecutiveDays }} 天</small>
            </div>
            <div class="rec-body">
              <div class="rec-title-line">
                <h4>
                  <a
                    v-if="recurringTargetDate(repo)"
                    class="repo-link"
                    :href="
                      resolveDetailHref(repo.fullName, recurringTargetDate(repo) ?? undefined)
                    "
                    @click="
                      emit(
                        'openProject',
                        $event,
                        repo.fullName,
                        recurringTargetDate(repo) ?? undefined,
                      )
                    "
                    ><span class="org">{{ repo.fullName.split('/')[0] }}/</span><wbr />{{
                      repo.fullName.split('/')[1]
                    }}</a
                  >
                  <a
                    v-else
                    class="repo-link"
                    :href="repo.repoUrl"
                    target="_blank"
                    rel="noopener noreferrer"
                    ><span class="org">{{ repo.fullName.split('/')[0] }}/</span><wbr />{{
                      repo.fullName.split('/')[1]
                    }}<ElIcon class="ext-icon" aria-hidden="true"><TopRight /></ElIcon
                  ></a>
                </h4>
                <a
                  v-if="recurringTargetDate(repo)"
                  class="inline-ext-btn"
                  :href="repo.repoUrl"
                  target="_blank"
                  rel="noopener noreferrer"
                  :aria-label="`在 GitHub 打开 ${repo.fullName}`"
                  :title="`在 GitHub 打开 ${repo.fullName}`"
                >
                  <ElIcon aria-hidden="true"><TopRight /></ElIcon>
                </a>
                <span
                  v-if="repo.category"
                  class="cat-pill"
                  :style="categoryPillStyle(repo.category)"
                  >{{ categoryLabel(repo.category) }}</span
                >
                <span v-if="!repo.inAnchorDay && recurringTargetDate(repo)" class="off-anchor">
                  {{ shortTrendDate(recurringTargetDate(repo) ?? '') }} 期
                </span>
              </div>
              <p v-if="repo.definition" class="rec-definition">{{ repo.definition }}</p>
              <div class="rec-meta">
                <span v-if="repo.anchorStreakDays > 0"
                  >截至本期连榜 {{ repo.anchorStreakDays }} 天</span
                >
                <span>最高第 {{ repo.bestRank }} 名</span>
                <div
                  v-if="stats.dailyPulse.length"
                  class="trajectory-strip"
                  :class="{ 'is-compact': isCompactPulse }"
                  role="img"
                  :aria-label="`在榜轨迹：${repo.appearedDates.map(shortTrendDate).join('、')}`"
                >
                  <span class="trajectory-label">轨迹</span>
                  <span
                    v-for="cell in buildTrajectoryCells(repo)"
                    :key="cell.date"
                    class="trajectory-cell"
                    :class="`is-${cell.kind}`"
                    :title="cell.title"
                  />
                </div>
                <span v-else>上榜日 {{ repo.appearedDates.map(shortTrendDate).join('、') }}</span>
              </div>
            </div>
            <span
              class="stars"
              role="img"
              :aria-label="`窗口中位新增星标：${trendMedianNumber(repo.medianStarsAdded)}`"
            >
              <ElIcon aria-hidden="true"><StarFilled /></ElIcon>
              {{
                repo.medianStarsAdded === null
                  ? '—'
                  : '+' + trendMedianNumber(repo.medianStarsAdded)
              }}
            </span>
          </article>
          <div v-if="hasMoreRecurring" class="recurring-toggle-wrap">
            <button
              type="button"
              class="recurring-toggle-btn"
              :aria-expanded="recurringExpanded"
              aria-controls="window-recurring-list"
              @click="recurringExpanded = !recurringExpanded"
            >
              {{
                recurringExpanded
                  ? `收起，仅看前 ${DEFAULT_RECURRING_LIMIT} 个`
                  : `展开全部 ${stats.recurringRepos.length} 个`
              }}
            </button>
          </div>
        </div>
      </section>
    </template>
  </section>
</template>

<style scoped>
.window-view,
.window-view * {
  box-sizing: border-box;
}
.window-view {
  color: var(--st-ink);
}
.state {
  padding: 32px 0;
  font-size: 14px;
  color: var(--st-muted);
}
.window-skeleton {
  display: flex;
  flex-direction: column;
  gap: 14px;
}
.skeleton-sr {
  position: absolute;
  width: 1px;
  height: 1px;
  padding: 0;
  margin: -1px;
  overflow: hidden;
  clip: rect(0, 0, 0, 0);
  white-space: nowrap;
  border: 0;
}
.sk-card,
.sk-panel {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding: 16px 18px;
  border-radius: 14px;
  border: 1px solid var(--st-line);
  background: var(--st-card-soft);
}
.sk-line {
  display: block;
  border-radius: 6px;
  background: linear-gradient(
    90deg,
    var(--st-skeleton-a) 25%,
    var(--st-skeleton-b) 50%,
    var(--st-skeleton-a) 75%
  );
  background-size: 200% 100%;
  animation: st-shimmer 1.35s ease-in-out infinite;
}
.sk-label {
  width: 46%;
  height: 12px;
}
.sk-value {
  width: 38%;
  height: 28px;
}
.sk-sub {
  width: 78%;
  height: 12px;
}
.sk-panel-title {
  width: 28%;
  height: 14px;
}
.sk-bar {
  width: 100%;
  height: 22px;
  border-radius: 8px;
}
@keyframes st-shimmer {
  0% {
    background-position: 200% 0;
  }
  100% {
    background-position: -200% 0;
  }
}
@media (prefers-reduced-motion: reduce) {
  .sk-line {
    animation: none;
  }
}
.state p {
  margin: 0 0 12px;
}
.state-actions {
  display: inline-flex;
  flex-wrap: wrap;
  justify-content: center;
  gap: 10px;
}
.retry-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-height: 44px;
  padding: 0 16px;
  border: 1px solid var(--st-line-strong);
  border-radius: 9px;
  background: var(--st-card);
  color: var(--st-ink);
  font-size: 13px;
  font-weight: 650;
  cursor: pointer;
}
.retry-btn.secondary {
  background: var(--st-card-soft);
}
.retry-btn:hover {
  background: var(--st-card-hover);
}
.retry-btn:active {
  border-color: var(--st-accent);
  background: var(--st-card-hover);
}
.retry-btn:focus-visible {
  outline: none;
  border-color: var(--st-accent);
  box-shadow: inset 0 0 0 1px var(--st-accent);
}
.window-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 10px 16px;
  margin: 26px 0 20px;
}
.head-title {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px 12px;
}
.head-controls {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px 14px;
}
.window-cycle-switch {
  display: inline-flex;
  align-items: center;
  padding: 3px;
  border-radius: 10px;
  border: 1px solid var(--st-line-strong);
  background: var(--st-card-soft);
  gap: 4px;
}
.cycle-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  height: 32px;
  padding: 0 12px;
  border: 1px solid transparent;
  border-radius: 7px;
  background: transparent;
  color: var(--st-muted);
  font-family: inherit;
  font-size: 12.5px;
  font-weight: 600;
  white-space: nowrap;
  cursor: pointer;
  transition:
    background-color 0.16s ease,
    border-color 0.16s ease,
    color 0.16s ease;
}
.cycle-btn:hover {
  background: var(--st-card-hover);
  color: var(--st-ink);
}
.cycle-btn:active {
  border-color: var(--st-accent);
}
.cycle-btn:focus-visible {
  outline: none;
  border-color: var(--st-accent);
  box-shadow: inset 0 0 0 1px var(--st-accent);
}
.cycle-btn.active {
  background: var(--st-card);
  border-color: var(--st-line-strong);
  color: var(--st-ink-deep);
}
.window-head h2 {
  margin: 0;
  font-size: 23px;
  font-weight: 650;
  letter-spacing: -0.02em;
  color: var(--st-ink-deep);
}
.status-tag {
  font-size: 12px;
  font-weight: 600;
  padding: 3px 10px;
  border-radius: 999px;
  background: var(--st-pill-bg);
  color: var(--st-pill-ink);
  font-variant-numeric: tabular-nums;
}
.status-tag.insufficient {
  background: var(--st-warn-bg);
  color: var(--st-warn-ink);
}
.status-tag.limited {
  background: var(--st-card-soft);
  color: var(--st-ink);
}
.window-range {
  font-size: 13px;
  font-weight: 600;
  color: var(--st-muted);
  font-variant-numeric: tabular-nums;
}
.annual-year-switcher {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  min-height: 36px;
  padding: 2px;
  border: 1px solid var(--st-line-strong);
  border-radius: 9px;
  background: var(--st-card);
}
.year-step-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 30px;
  height: 30px;
  border: 0;
  border-radius: 7px;
  background: transparent;
  color: var(--st-ink);
  cursor: pointer;
  transition: background-color 0.14s ease;
}
.year-step-btn:hover:not(:disabled) {
  background: var(--st-card-hover);
}
.year-step-btn:disabled {
  opacity: 0.35;
  cursor: not-allowed;
}
.year-step-btn:focus-visible,
.year-select:focus-visible {
  outline: none;
  box-shadow: inset 0 0 0 1.5px var(--st-accent);
}
.year-select {
  min-height: 30px;
  padding: 0 8px;
  border: 0;
  border-radius: 6px;
  background-color: transparent;
  color: var(--st-ink-deep);
  color-scheme: light dark;
  font-family: inherit;
  font-size: 13px;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
  cursor: pointer;
}
.year-select option {
  background: var(--st-card);
  color: var(--st-ink-deep);
}
.year-placeholder {
  padding: 0 10px;
  color: var(--st-muted);
  font-size: 13px;
  font-weight: 600;
  white-space: nowrap;
}
.kpi-strip {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 14px;
}
.kpi-item {
  display: flex;
  flex-direction: column;
  gap: 4px;
  min-width: 0;
  padding: 16px 18px;
  border-radius: 14px;
  border: 1px solid var(--st-line);
  background: var(--st-card-soft);
}
.kpi-value-row {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  gap: 6px 8px;
}
.kpi-wow {
  font-size: 11px;
  padding: 1px 7px;
  line-height: 1.45;
  white-space: nowrap;
}
.kpi-item.tone-ocean {
  background: var(--st-card-soft);
}
.kpi-item.tone-ocean .kpi-value {
  color: var(--st-accent);
}
.kpi-item.tone-teal {
  background: var(--st-teal-bg);
}
.kpi-item.tone-teal .kpi-value {
  color: var(--st-teal-ink);
}
.kpi-item.tone-gold {
  background: var(--st-warn-bg);
}
.kpi-item.tone-gold .kpi-value {
  color: var(--st-warn-ink);
}
.kpi-item.tone-dusk {
  background: var(--st-violet-bg);
}
.kpi-item.tone-dusk .kpi-value {
  color: var(--st-violet-ink);
}
.kpi-label {
  font-size: 12px;
  color: var(--st-muted);
  font-weight: 600;
}
.kpi-value {
  font-size: 28px;
  font-weight: 700;
  line-height: 1.18;
  letter-spacing: -0.02em;
  color: var(--st-ink-deep);
  font-variant-numeric: lining-nums tabular-nums;
}
.kpi-sub {
  font-size: 12px;
  color: var(--st-muted);
  line-height: 1.45;
  font-variant-numeric: tabular-nums;
}
.small-sample-banner {
  margin: 14px 0 0;
  padding: 10px 14px;
  border-radius: 10px;
  background: var(--st-warn-bg);
  border: 1px solid var(--st-line);
  color: var(--st-warn-ink);
  font-size: 13px;
  font-weight: 600;
  line-height: 1.55;
}
/* 方案 A：紧承 KPI 下方的一体化轻薄「样本脉搏与口径」底座卡，少一层割裂边框且直达跳日刊。 */
.sample-base-card {
  margin-top: 14px;
  padding: 10px 14px 12px;
  border-radius: 13px;
  background: var(--st-card-soft);
  border: 1px solid var(--st-line);
}
.sample-base-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 6px 14px;
}
.pulse-title-group {
  display: inline-flex;
  flex-wrap: wrap;
  align-items: baseline;
  gap: 6px 10px;
}
.pulse-title {
  font-size: 12.5px;
  font-weight: 650;
  color: var(--st-ink);
}
.pulse-summary {
  font-size: 12px;
  color: var(--st-muted);
  font-variant-numeric: tabular-nums;
}
.scope-toggle {
  display: inline-flex;
  flex-wrap: nowrap;
  align-items: center;
  gap: 8px;
  max-width: 100%;
  min-height: 32px;
  padding: 4px 10px;
  border-radius: 8px;
  border: 1px solid transparent;
  background: transparent;
  color: var(--st-ink);
  font-family: inherit;
  font-size: 12px;
  text-align: left;
  cursor: pointer;
  transition:
    background-color 0.16s ease,
    border-color 0.16s ease;
}
.scope-toggle:hover {
  background: var(--st-card-hover);
}
.scope-toggle:active {
  border-color: var(--st-accent);
  background: var(--st-card-hover);
}
.scope-toggle:focus-visible {
  outline: none;
  border-color: var(--st-accent);
  box-shadow: inset 0 0 0 1px var(--st-accent);
}
.scope-toggle-label {
  font-weight: 650;
  color: var(--st-ink);
  white-space: nowrap;
  flex: none;
}
.scope-hint {
  font-weight: 500;
  color: var(--st-muted);
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.scope-caret {
  display: inline-block;
  color: var(--st-muted);
  flex: none;
  transition: transform 0.16s ease;
}
.scope-caret.open {
  transform: rotate(90deg);
}
.pulse-rail {
  margin-top: 9px;
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(72px, 1fr));
  gap: 6px;
}
/* 30 日多周期紧凑脉搏热力微条：桌面单行阵列、平板 15 列、手机 10 列，悬停浮现详情，点击直达日刊。 */
.pulse-heatmap-wrap {
  margin-top: 9px;
  display: flex;
  flex-direction: column;
  gap: 7px;
}
.pulse-heatmap-meta {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 4px 12px;
  font-size: 11.5px;
  color: var(--st-muted);
  font-variant-numeric: tabular-nums;
}
.pulse-heatmap-span {
  transition: color 0.14s ease;
}
.pulse-heatmap-span.is-live {
  color: var(--st-ink-deep);
  font-weight: 600;
}
.pulse-heatmap-legend {
  display: inline-flex;
  align-items: center;
  gap: 10px;
}
.legend-chip {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}
.pulse-heatmap {
  display: grid;
  grid-template-columns: repeat(var(--pulse-cols, 30), minmax(0, 1fr));
  gap: 4px;
}
.pulse-heat-cell {
  display: block;
  width: 100%;
  height: 22px;
  padding: 0;
  border-radius: 5px;
  border: 1px solid transparent;
  background: var(--st-card);
  transition:
    background-color 0.14s ease,
    border-color 0.14s ease,
    opacity 0.14s ease;
}
button.pulse-heat-cell {
  cursor: pointer;
}
.pulse-heat-cell.is-updated {
  background: var(--st-accent);
}
.pulse-heat-cell.is-updated.heat-low {
  opacity: 0.55;
}
.pulse-heat-cell.is-updated.heat-mid {
  opacity: 0.78;
}
.pulse-heat-cell.is-updated.heat-high {
  opacity: 1;
}
button.pulse-heat-cell.is-updated:hover {
  opacity: 1;
  border-color: var(--st-ink-deep);
}
.pulse-heat-cell.is-unchanged {
  background: transparent;
  border: 1.5px solid var(--st-line-strong);
}
button.pulse-heat-cell.is-unchanged:hover {
  background: var(--st-card-hover);
  border-color: var(--st-accent);
}
.pulse-heat-cell.is-missing {
  background-color: var(--st-card);
  background-image: repeating-linear-gradient(
    -45deg,
    transparent 0 3px,
    var(--st-line-strong) 3px 4px
  );
  border: 1px dashed var(--st-line-strong);
  opacity: 0.9;
}
button.pulse-heat-cell:active {
  border-color: var(--st-accent);
}
button.pulse-heat-cell:focus-visible {
  outline: none;
  border-color: var(--st-ink-deep);
  box-shadow: inset 0 0 0 1px var(--st-ink-deep);
}
.pulse-slot {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 2px;
  min-height: 38px;
  padding: 4px 6px;
  border-radius: 8px;
  border: 1px solid transparent;
  background: var(--st-card);
  color: var(--st-ink);
  font-family: inherit;
  font-variant-numeric: tabular-nums;
  transition:
    background-color 0.16s ease,
    border-color 0.16s ease;
}
button.pulse-slot {
  cursor: pointer;
}
button.pulse-slot:hover {
  background: var(--st-card-hover);
  border-color: var(--st-line-strong);
}
button.pulse-slot:active {
  border-color: var(--st-accent);
  background: var(--st-card-hover);
}
button.pulse-slot:focus-visible {
  outline: none;
  border-color: var(--st-accent);
  box-shadow: inset 0 0 0 1px var(--st-accent);
}
.pulse-slot.is-unchanged {
  background: transparent;
  border-color: var(--st-line);
  color: var(--st-muted);
}
.pulse-slot.is-missing {
  border: 1px dashed var(--st-line);
  background: transparent;
  color: var(--st-muted);
  opacity: 0.72;
}
.pulse-date {
  font-size: 11.5px;
  font-weight: 650;
  line-height: 1.2;
}
.pulse-badge {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 10.5px;
  font-weight: 600;
  line-height: 1.2;
  color: var(--st-muted);
}
.pulse-slot.is-updated .pulse-badge {
  color: var(--st-link);
}
.pulse-dot {
  width: 5.5px;
  height: 5.5px;
  border-radius: 50%;
  flex: none;
}
.pulse-dot.solid {
  background: var(--st-accent);
}
.pulse-dot.hollow {
  width: 6px;
  height: 6px;
  border: 1.5px solid var(--st-muted);
  background: transparent;
}
.pulse-dot.missing {
  width: 4px;
  height: 4px;
  background: var(--st-muted);
  opacity: 0.65;
}
.scope-notes {
  margin-top: 10px;
  padding: 10px 0 2px;
  border-top: 1px solid var(--st-line);
  display: flex;
  flex-direction: column;
  gap: 5px;
  font-size: 12.5px;
  line-height: 1.62;
  color: var(--st-muted);
  font-variant-numeric: tabular-nums;
}
.scope-notes p {
  margin: 0;
}
.editorial-section {
  margin-top: 40px;
}
.section-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  justify-content: space-between;
  gap: 6px 14px;
  padding-bottom: 10px;
  border-bottom: 1px solid var(--st-line);
}
.section-bar h3 {
  margin: 0;
  font-size: 18px;
  font-weight: 650;
  letter-spacing: -0.015em;
  color: var(--st-ink-deep);
}
.section-count {
  font-size: 13px;
  font-weight: 500;
  color: var(--st-muted);
  font-variant-numeric: tabular-nums;
}
.section-denom {
  font-size: 12px;
  font-weight: 600;
  color: var(--st-muted);
  font-variant-numeric: tabular-nums;
}
.empty-note {
  margin: 16px 0 0;
  font-size: 13.5px;
  color: var(--st-muted);
}
/* 方案一双层结构总览融合卡：赛道占比与语言风向同卡上下分层，以轻虚线分隔不再起双框。 */
.structure-overview-card {
  margin-top: 18px;
  padding: 14px 18px;
  border-radius: 14px;
  background: var(--st-card-soft);
  border: 1px solid var(--st-line);
}
.structure-layer.has-divider {
  margin-top: 14px;
  padding-top: 14px;
  border-top: 1px dashed var(--st-line);
}
.structure-layer-head {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  justify-content: space-between;
  gap: 4px 12px;
  margin-bottom: 10px;
}
.structure-layer-title {
  font-size: 13.5px;
  font-weight: 650;
  color: var(--st-ink-deep);
  white-space: nowrap;
}
.structure-layer-denom {
  font-size: 12px;
  color: var(--st-muted);
  font-variant-numeric: tabular-nums;
}
.stacked-bar {
  display: flex;
  gap: 2px;
  height: 10px;
  border-radius: 999px;
  overflow: hidden;
  background: var(--st-card-hover);
}
.stacked-seg {
  min-width: 4px;
  border-radius: 2px;
}
.proportion-legend {
  list-style: none;
  margin: 11px 0 0;
  padding: 0;
  display: flex;
  flex-wrap: wrap;
  gap: 8px 18px;
  font-size: 12.5px;
  color: var(--st-muted);
  font-variant-numeric: tabular-nums;
}
.proportion-legend li {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
}
.legend-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  flex: none;
}
.legend-name {
  font-weight: 600;
  color: var(--st-ink);
  overflow-wrap: anywhere;
}
.legend-share {
  color: var(--st-muted);
  white-space: nowrap;
  flex: none;
}
.category-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 16px 20px;
  margin-top: 16px;
}
.category-item {
  display: flex;
  flex-direction: column;
  padding: 18px 20px;
  border: 1px solid var(--st-line);
  border-radius: 14px;
  background: var(--st-card);
  box-shadow: 0 2px 12px rgba(0, 0, 0, 0.05);
  min-width: 0;
}
.cat-top {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 6px 10px;
}
.cat-title-wrap {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}
.cat-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: var(--cat-accent, var(--st-accent));
  flex: none;
}
.cat-name {
  font-size: 15.5px;
  font-weight: 650;
  color: var(--st-ink-deep);
}
.stale-dot {
  font-size: 11px;
  font-weight: 600;
  padding: 1px 7px;
  border-radius: 999px;
  background: var(--st-warn-bg);
  color: var(--st-warn-ink);
}
.cat-count {
  font-size: 13px;
  font-weight: 700;
  color: var(--st-link);
  font-variant-numeric: tabular-nums;
}
.share-track {
  margin-top: 10px;
  height: 6px;
  border-radius: 999px;
  background: var(--st-card-hover);
  overflow: hidden;
}
.share-fill {
  height: 100%;
  border-radius: 999px;
  background: var(--cat-accent, var(--st-accent));
}
.cat-metrics-row {
  margin: 12px 0;
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px 14px;
  font-size: 13px;
  color: var(--st-muted);
  font-variant-numeric: tabular-nums;
}
.metric-piece {
  display: inline-flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
}
.metric-piece strong {
  color: var(--st-ink-deep);
  font-weight: 650;
}
.star-metric {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  color: var(--st-star-ink);
}
.star-metric .el-icon {
  color: var(--st-star-ink);
  font-size: 12px;
}
.delta-badge {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  padding: 1px 8px;
  border-radius: 999px;
  font-size: 11.5px;
  font-weight: 600;
}
.delta-badge.up {
  background: var(--st-good-bg);
  color: var(--st-good-ink);
}
.delta-badge.down {
  background: var(--st-bad-bg);
  color: var(--st-bad-ink);
}
.delta-badge.flat {
  background: var(--st-card-soft);
  color: var(--st-muted);
}
.muted {
  color: var(--st-muted);
  font-size: 12px;
}
.sample-repos {
  margin-top: auto;
  padding-top: 12px;
  border-top: 1px dashed var(--st-line);
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.sample-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 6px 10px;
}
.sample-label {
  font-size: 12px;
  font-weight: 600;
  color: var(--st-muted);
}
.more-repos-btn {
  display: inline-flex;
  align-items: center;
  min-height: 32px;
  padding: 0 11px;
  border: 1px solid var(--st-line);
  border-radius: 999px;
  background: var(--st-card-soft);
  color: var(--st-link);
  font-size: 12px;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
  cursor: pointer;
  transition:
    background-color 0.16s ease,
    border-color 0.16s ease;
}
.more-repos-btn:hover {
  background: var(--st-card-hover);
  border-color: var(--st-line-strong);
}
.more-repos-btn:active {
  border-color: var(--st-accent);
  background: var(--st-card-hover);
}
.sample-chips {
  list-style: none;
  margin: 0;
  padding: 0;
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}
.sample-chip {
  display: inline-flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
  max-width: 100%;
  padding: 5px 11px;
  border: 1px solid transparent;
  border-radius: 8px;
  background: var(--st-card-soft);
  font-size: 12.5px;
  line-height: 1.4;
  transition:
    background-color 0.16s ease,
    border-color 0.16s ease;
}
.sample-chip:hover {
  background: var(--st-card-hover);
  border-color: var(--st-line-strong);
}
.chip-meta {
  color: var(--st-muted);
  font-size: 11.5px;
  font-variant-numeric: lining-nums tabular-nums;
}
.repo-link {
  color: var(--st-ink);
  text-decoration: none;
  overflow-wrap: anywhere;
}
.sample-repos .repo-link {
  color: var(--st-link);
  font-weight: 600;
}
.repo-link:hover,
.repo-link:focus-visible {
  text-decoration: underline;
  text-underline-offset: 4px;
  color: var(--st-accent);
}
.ext-icon {
  margin-left: 3px;
  vertical-align: -2px;
}
.inline-ext-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 22px;
  height: 22px;
  border-radius: 6px;
  color: var(--st-muted);
  text-decoration: none;
  flex: none;
  transition:
    background-color 0.16s ease,
    color 0.16s ease;
}
.inline-ext-btn:hover {
  background: var(--st-card-hover);
  color: var(--st-ink-deep);
}
.inline-ext-btn:focus-visible {
  outline: none;
  box-shadow: inset 0 0 0 1.5px var(--st-accent);
  color: var(--st-ink-deep);
}
/* 本周爆发黑马独立板块与多日上榜共享圆角卡片节奏。 */
.breakout-list {
  margin-top: 18px;
  padding: 4px 22px;
  border: 1px solid var(--st-line);
  border-radius: 14px;
  background: var(--st-card);
  box-shadow: 0 4px 18px rgba(0, 0, 0, 0.06);
}
.breakout-row {
  display: grid;
  grid-template-columns: 78px minmax(0, 1fr) auto;
  align-items: start;
  gap: 18px;
  padding: 16px 0;
  border-bottom: 1px solid var(--st-line);
}
.breakout-row:last-of-type {
  border-bottom: 0;
}
.burst-rank {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 2px;
  padding: 8px 6px;
  border-radius: 10px;
  background: var(--st-warn-bg);
  color: var(--st-warn-ink);
  font-variant-numeric: tabular-nums;
}
.burst-rank strong {
  font-size: 19px;
  font-weight: 700;
  line-height: 1.2;
}
.burst-rank small {
  font-size: 11px;
  font-weight: 600;
  color: var(--st-warn-ink);
  white-space: nowrap;
}
.lang-pill {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: 11.5px;
  font-weight: 600;
  padding: 2px 9px;
  border-radius: 999px;
  background: var(--st-card-soft);
  color: var(--st-ink);
}
.lang-pill-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  flex: none;
}
/* 多日上榜微型轨迹点阵：纵向对齐顶部脉搏时间轴，一眼看清爬坡/冲高退潮。 */
.trajectory-strip {
  display: inline-flex;
  flex-wrap: nowrap;
  align-items: center;
  gap: 4px;
  flex: none;
  max-width: 100%;
}
.trajectory-strip.is-compact {
  flex-wrap: wrap;
  gap: 2px;
}
.trajectory-strip.is-compact .trajectory-cell {
  width: 6px;
  height: 10px;
  border-radius: 2px;
}
.trajectory-label {
  margin-right: 2px;
  color: var(--st-muted);
  white-space: nowrap;
  flex: none;
}
.trajectory-cell {
  width: 10px;
  height: 10px;
  border-radius: 3px;
  display: inline-block;
  flex: none;
}
.trajectory-cell.is-present {
  background: var(--st-accent);
}
.trajectory-cell.is-freeze-present {
  background: transparent;
  border: 1.5px solid var(--st-accent);
}
.trajectory-cell.is-absent {
  background: var(--st-card-hover);
}
.trajectory-cell.is-missing {
  background: transparent;
  border: 1px dashed var(--st-line-strong);
}
/* 多日上榜仓库收进同款圆角卡片，与上方简报卡、分类卡保持一致的收口节奏。 */
.recurring-list {
  margin-top: 18px;
  padding: 4px 22px;
  border: 1px solid var(--st-line);
  border-radius: 14px;
  background: var(--st-card);
  box-shadow: 0 4px 18px rgba(0, 0, 0, 0.06);
}
.recurring-row {
  display: grid;
  grid-template-columns: 78px minmax(0, 1fr) auto;
  align-items: start;
  gap: 18px;
  padding: 18px 0;
  border-bottom: 1px solid var(--st-line);
}
.recurring-row:last-of-type {
  border-bottom: 0;
}
.recurring-toggle-wrap {
  display: flex;
  justify-content: center;
  padding: 14px 0 12px;
  border-top: 1px solid var(--st-line);
}
.recurring-toggle-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-height: 44px;
  padding: 0 18px;
  border: 1px solid var(--st-line-strong);
  border-radius: 999px;
  background: var(--st-card-soft);
  color: var(--st-link);
  font-size: 13px;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
  cursor: pointer;
  transition:
    background-color 0.16s ease,
    border-color 0.16s ease;
}
.recurring-toggle-btn:hover {
  background: var(--st-card-hover);
}
.recurring-toggle-btn:active {
  border-color: var(--st-accent);
  background: var(--st-card-hover);
}
.recurring-toggle-btn:focus-visible {
  outline: none;
  border-color: var(--st-accent);
  box-shadow: inset 0 0 0 1px var(--st-accent);
}
.rec-days {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 2px;
  padding: 8px 6px;
  border-radius: 10px;
  background: var(--st-card-soft);
  color: var(--st-muted);
  font-variant-numeric: tabular-nums;
}
.rec-days strong {
  font-size: 20px;
  font-weight: 700;
  font-style: normal;
  line-height: 1.2;
  color: var(--st-accent);
  font-variant-numeric: lining-nums tabular-nums;
}
.rec-days strong span {
  font-style: normal;
  font-size: 12px;
  margin-left: 2px;
}
.rec-days small {
  font-size: 11px;
  color: var(--st-muted);
}
.rec-body {
  min-width: 0;
  overflow-wrap: anywhere;
}
.rec-title-line {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px 10px;
}
.rec-title-line h4 {
  margin: 0;
  font-size: clamp(17px, 2.2vw, 20px);
  font-weight: 650;
  line-height: 1.35;
  letter-spacing: -0.015em;
}
.org {
  color: var(--st-muted);
  font-weight: 450;
}
.cat-pill,
.off-anchor {
  font-size: 11.5px;
  font-weight: 600;
  padding: 2px 9px;
  border-radius: 999px;
}
.cat-pill {
  background: var(--st-pill-bg);
  color: var(--st-pill-ink);
}
.off-anchor {
  background: var(--st-card-soft);
  color: var(--st-muted);
}
.rec-definition {
  margin: 7px 0 0;
  font-size: 14px;
  line-height: 1.62;
  color: var(--st-muted);
}
.rec-meta {
  margin: 7px 0 0;
  display: flex;
  flex-wrap: wrap;
  gap: 4px 14px;
  font-size: 12px;
  color: var(--st-muted);
  font-variant-numeric: tabular-nums;
}
.stars {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  color: var(--st-star-ink);
  background: var(--st-star-bg);
  border: 1px solid transparent;
  font-weight: 700;
  font-variant-numeric: tabular-nums;
  font-size: 14px;
  padding: 5px 10px;
  border-radius: 9px;
}
.stars .el-icon {
  color: var(--st-star-ink);
}
@media (max-width: 1023px) {
  .pulse-heatmap {
    grid-template-columns: repeat(15, minmax(0, 1fr));
    gap: 5px;
  }
}
@media (max-width: 820px) {
  .kpi-strip {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
@media (max-width: 680px) {
  .category-grid {
    grid-template-columns: 1fr;
  }
}
@media (max-width: 620px) {
  .window-head {
    margin: 18px 0 16px;
  }
  .kpi-strip {
    gap: 10px;
  }
  .kpi-item {
    padding: 14px;
  }
  .kpi-value {
    font-size: 24px;
  }
  .editorial-section {
    margin-top: 30px;
  }
  .structure-overview-card {
    padding: 12px 14px;
  }
  .structure-layer.has-divider {
    margin-top: 12px;
    padding-top: 12px;
  }
  .proportion-legend {
    display: grid;
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: 7px 12px;
    font-size: 12px;
  }
  .sample-base-card {
    padding: 10px 12px;
  }
  .scope-toggle {
    padding: 4px 6px;
  }
  .scope-hint {
    display: none;
  }
  .pulse-rail {
    grid-template-columns: repeat(auto-fit, minmax(60px, 1fr));
    gap: 5px;
  }
  .pulse-heatmap {
    grid-template-columns: repeat(10, minmax(0, 1fr));
    gap: 5px;
  }
  .pulse-heat-cell {
    height: 24px;
  }
  .cycle-btn {
    height: 36px;
    padding: 0 13px;
  }
  .category-item {
    padding: 16px;
  }
  .breakout-list,
  .recurring-list {
    padding: 2px 14px;
  }
  .breakout-row,
  .recurring-row {
    grid-template-columns: 64px minmax(0, 1fr) auto;
    gap: 10px;
    padding-block: 16px;
  }
  .rec-body {
    display: contents;
  }
  .rec-title-line {
    grid-column: 2 / -1;
  }
  .rec-definition {
    grid-column: 2 / -1;
    margin: 0;
  }
  .rec-meta {
    grid-column: 2;
    margin: 0;
    align-self: center;
  }
  .stars {
    grid-column: 3;
    font-size: 12.5px;
  }
}
</style>
