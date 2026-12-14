<script setup lang="ts">
import { computed, onScopeDispose, ref, watch } from 'vue'
import { ElButton, ElIcon } from 'element-plus'
import { ArrowLeft, ArrowRight, StarFilled } from '@element-plus/icons-vue'
import { ApiError } from '../../api/index'
import { usesExternalLoginApi } from '../../api/loginReadiness'
import { getTrendAnnual, type TrendAnnualStats } from '../../api/trend'
import { useServiceWakeReadyEpoch, useServiceWakeStore } from '../../stores/useServiceWakeStore'
import { languageColor } from './languageColors'
import {
  categoryAccentColor,
  categoryLabel,
  categoryPillStyle,
  trendNumber,
  trendPercent,
} from './presentation'

interface Props {
  year: number | null
  resolveDetailHref: (fullName: string, targetDate?: string) => string
}

interface Emits {
  updateYear: [year: number]
  loadedYear: [year: number]
  openProject: [event: MouseEvent, fullName: string, targetDate?: string]
}

const props = defineProps<Props>()
const emit = defineEmits<Emits>()

const TOP_LANGUAGE_LIMIT = 6
const stats = ref<TrendAnnualStats | null>(null)
const loading = ref(false)
const errorMessage = ref('')
const wakeEpoch = useServiceWakeReadyEpoch()
let controller: AbortController | null = null
let requestSeq = 0
let lastFailedWasRateLimit = false

const availableYears = computed(() => stats.value?.availableYears ?? [])
const activeYear = computed(() => stats.value?.year ?? props.year ?? new Date().getFullYear())
const activeYearIdx = computed(() => availableYears.value.indexOf(activeYear.value))
const canStepOlderYear = computed(
  () => activeYearIdx.value >= 0 && activeYearIdx.value < availableYears.value.length - 1,
)
const canStepNewerYear = computed(() => activeYearIdx.value > 0)

const categorySegments = computed(() => {
  const list = stats.value?.categories ?? []
  return list
    .map((item) => ({
      category: item.category,
      label: categoryLabel(item.category),
      count: item.count,
      share: item.share,
      shareText: trendPercent(item.share),
      color: categoryAccentColor(item.category),
    }))
    .filter((seg) => seg.share > 0)
})

const languageSegments = computed(() => {
  const raw = stats.value?.languages ?? []
  const total = stats.value?.uniqueRepoCount ?? 0
  if (!raw.length || total <= 0) return []
  const named = raw.filter((item) => item.language !== null)
  const unknown = raw.find((item) => item.language === null) ?? null
  const topNamed = named.slice(0, TOP_LANGUAGE_LIMIT)
  const restNamed = named.slice(TOP_LANGUAGE_LIMIT)

  const segments = topNamed.map((item) => ({
    key: `lang:${item.language}`,
    label: item.language!,
    count: item.count,
    share: item.share,
    shareText: trendPercent(item.share),
    color: languageColor(item.language),
  }))
  if (restNamed.length > 0) {
    const restCount = restNamed.reduce((sum, item) => sum + item.count, 0)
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
  if (unknown && unknown.count > 0) {
    segments.push({
      key: 'lang:__unknown__',
      label: '未标注',
      count: unknown.count,
      share: unknown.share,
      shareText: trendPercent(unknown.share),
      color: languageColor(null),
    })
  }
  return segments.filter((seg) => seg.count > 0)
})

async function fetchAnnual(): Promise<void> {
  controller?.abort()
  const nextController = new AbortController()
  controller = nextController
  const seq = ++requestSeq
  loading.value = true
  errorMessage.value = ''
  lastFailedWasRateLimit = false
  try {
    const result = await getTrendAnnual(props.year, nextController.signal)
    if (seq !== requestSeq) return
    stats.value = result
    emit('loadedYear', result.year)
  } catch (failure: unknown) {
    if (nextController.signal.aborted || seq !== requestSeq) return
    stats.value = null
    if (failure instanceof ApiError && failure.status === 429) {
      lastFailedWasRateLimit = true
      errorMessage.value = failure.retryAfterSeconds
        ? `请求过于频繁，请约 ${failure.retryAfterSeconds} 秒后再试。`
        : '请求过于频繁，请稍后再试。'
    } else if (failure instanceof ApiError && failure.message) {
      errorMessage.value = failure.message
    } else {
      errorMessage.value = '暂时无法汇总年度风向，请稍后重试。'
    }
  } finally {
    if (seq === requestSeq) {
      loading.value = false
    }
  }
}

async function retryFetch(): Promise<void> {
  if (usesExternalLoginApi()) {
    const wake = useServiceWakeStore()
    const ready = await wake.retryWake()
    if (!ready) return
  }
  await fetchAnnual()
}

function stepYear(direction: 'older' | 'newer'): void {
  const idx = activeYearIdx.value
  if (idx < 0) return
  const nextIdx = direction === 'older' ? idx + 1 : idx - 1
  const target = availableYears.value[nextIdx]
  if (target !== undefined) emit('updateYear', target)
}

function onSelectYear(event: Event): void {
  const parsed = Number((event.target as HTMLSelectElement).value)
  if (Number.isInteger(parsed)) emit('updateYear', parsed)
}

watch(
  () => props.year,
  () => {
    void fetchAnnual()
  },
  { immediate: true },
)

watch(wakeEpoch, () => {
  if (errorMessage.value && !lastFailedWasRateLimit && !loading.value) {
    void fetchAnnual()
  }
})

onScopeDispose(() => {
  controller?.abort()
  controller = null
})
</script>

<template>
  <div class="annual-panel">
    <div class="annual-bar">
      <div class="annual-status-group">
        <span v-if="stats?.status === 'READY' && stats.inProgress" class="progress-badge">
          {{ stats.year }} 年度进行中 · 已归档 {{ stats.effectiveDays }} 个有效更新日
        </span>
        <span v-else-if="stats?.status === 'READY'" class="progress-badge progress-badge--done">
          {{ stats.year }} 年度归档 · 共 {{ stats.effectiveDays }} 个有效更新日
        </span>
        <span v-if="stats?.status === 'READY' && stats.skippedFreezeDays > 0" class="freeze-note">
          已自动跳过 {{ stats.skippedFreezeDays }} 天同榜冻榜日
        </span>
      </div>

      <div class="year-switcher" role="group" aria-label="年度切换器">
        <button
          type="button"
          class="year-step-btn"
          :disabled="!canStepOlderYear"
          aria-label="查看上一年"
          @click="stepYear('older')"
        >
          <ElIcon aria-hidden="true"><ArrowLeft /></ElIcon>
        </button>
        <select
          v-if="availableYears.length"
          class="year-select"
          aria-label="选择统计年份"
          :value="activeYear"
          @change="onSelectYear"
        >
          <option v-for="y in availableYears" :key="y" :value="y">{{ y }} 年</option>
        </select>
        <span v-else class="year-placeholder">{{ activeYear }} 年</span>
        <button
          type="button"
          class="year-step-btn"
          :disabled="!canStepNewerYear"
          aria-label="查看下一年"
          @click="stepYear('newer')"
        >
          <ElIcon aria-hidden="true"><ArrowRight /></ElIcon>
        </button>
      </div>
    </div>

    <div v-if="loading && !stats" class="state" role="status" aria-busy="true">
      正在基于全站派生轻表汇总 {{ activeYear }} 年度风向…
    </div>

    <div v-else-if="errorMessage && !stats" class="state" role="alert">
      <p>{{ errorMessage }}</p>
      <ElButton @click="retryFetch">重新汇总</ElButton>
    </div>

    <div v-else-if="stats?.status === 'INDEX_UNAVAILABLE'" class="state" role="status">
      <h3>年度风向尚未就绪</h3>
      <p>当前环境尚未完成 005 派生索引表初始化，请完成迁移并回填后查看年度风向。</p>
    </div>

    <div v-else-if="stats?.status === 'EMPTY'" class="state" role="status">
      <h3>{{ stats.year }} 年暂无有效归档日报</h3>
      <p>随每日开源榜单持续入库，站内将自动零费用聚合年度霸榜、赛道结构与爆发黑马。</p>
    </div>

    <template v-else-if="stats?.status === 'READY'">
      <div class="kpi-strip" aria-label="年度核心总览指标">
        <div class="kpi-item">
          <span class="kpi-label">年度有效更新日</span>
          <strong class="kpi-value">{{ stats.effectiveDays }}</strong>
          <span class="kpi-sub">{{
            stats.firstEffectiveDate && stats.latestEffectiveDate
              ? `${stats.firstEffectiveDate} ～ ${stats.latestEffectiveDate}`
              : '仅统计非同榜有效更新'
          }}</span>
        </div>
        <div class="kpi-item">
          <span class="kpi-label">去重开源项目</span>
          <strong class="kpi-value">{{ trendNumber(stats.uniqueRepoCount) }}</strong>
          <span class="kpi-sub">跨全年有效日按稳定仓库去重</span>
        </div>
        <div class="kpi-item">
          <span class="kpi-label">潜力新星命中</span>
          <strong class="kpi-value">{{ trendNumber(stats.risingStarCount) }}</strong>
          <span class="kpi-sub">小体量高爆发早期仓去重数</span>
        </div>
        <div class="kpi-item">
          <span class="kpi-label">日均换血率</span>
          <strong class="kpi-value">{{
            stats.averageTurnoverRate === null ? '—' : trendPercent(stats.averageTurnoverRate)
          }}</strong>
          <span class="kpi-sub">相邻有效更新日的新进项目占比</span>
        </div>
      </div>

      <!-- 双层结构融合卡：复用星潮年度 8 大赛道占比 + 年度编程语言风向结构基因，零重型图表库。 -->
      <section class="structure-card" aria-label="年度结构总览">
        <div class="structure-head">
          <h3>年度赛道与语言结构</h3>
          <span class="structure-sub">零 AI 费用 · 纯 005 派生轻表确定性聚合</span>
        </div>

        <div v-if="categorySegments.length" class="dist-block">
          <div class="dist-label-row">
            <span class="dist-title">年度 8 大赛道分布</span>
            <span class="dist-hint">按去重已分类项目统计</span>
          </div>
          <div class="stacked-bar" role="img" aria-label="年度技术赛道占比条">
            <span
              v-for="seg in categorySegments"
              :key="seg.category"
              class="bar-seg"
              :style="{ flexGrow: seg.share, backgroundColor: seg.color }"
              :title="`${seg.label}：${seg.count} 项（${seg.shareText}）`"
            />
          </div>
          <ul class="legend-list">
            <li v-for="seg in categorySegments" :key="seg.category" class="legend-item">
              <span class="legend-dot" :style="{ backgroundColor: seg.color }" />
              <span class="legend-name">{{ seg.label }}</span>
              <span class="legend-stat">{{ seg.count }} · {{ seg.shareText }}</span>
            </li>
          </ul>
        </div>

        <div v-if="languageSegments.length" class="dist-block">
          <div class="dist-label-row">
            <span class="dist-title">年度编程语言风向</span>
            <span class="dist-hint">覆盖全部 {{ stats.uniqueRepoCount }} 个去重项目</span>
          </div>
          <div class="stacked-bar" role="img" aria-label="年度编程语言占比条">
            <span
              v-for="seg in languageSegments"
              :key="seg.key"
              class="bar-seg"
              :style="{ flexGrow: seg.share, backgroundColor: seg.color }"
              :title="`${seg.label}：${seg.count} 项（${seg.shareText}）`"
            />
          </div>
          <ul class="legend-list">
            <li v-for="seg in languageSegments" :key="seg.key" class="legend-item">
              <span class="legend-dot" :style="{ backgroundColor: seg.color }" />
              <span class="legend-name">{{ seg.label }}</span>
              <span class="legend-stat">{{ seg.count }} · {{ seg.shareText }}</span>
            </li>
          </ul>
        </div>
      </section>

      <!-- 年度双榜：常青霸榜 Top 10 + 爆发黑马 Top 5（互补去重，全量直达站内精读页） -->
      <div class="boards-grid">
        <section class="rank-card" aria-label="年度常青霸榜">
          <div class="rank-head">
            <h3>年度常青霸榜 Top {{ stats.evergreenRepos.length }}</h3>
            <span class="rank-sub">按全年有效上榜天数与历史最高排名</span>
          </div>
          <ol class="rank-list">
            <li v-for="item in stats.evergreenRepos" :key="item.fullName" class="rank-row">
              <span class="rank-num">{{ String(item.rank).padStart(2, '0') }}</span>
              <div class="rank-main">
                <div class="rank-title-line">
                  <a
                    class="repo-link"
                    :href="resolveDetailHref(item.fullName, item.latestPeriodDate)"
                    @click="emit('openProject', $event, item.fullName, item.latestPeriodDate)"
                  >
                    {{ item.fullName }}
                  </a>
                  <span v-if="item.risingStar" class="mini-pill mini-pill--rising">✦ 潜力新星</span>
                </div>
                <p v-if="item.definition" class="repo-def">{{ item.definition }}</p>
                <div class="repo-meta">
                  <span
                    v-if="item.category"
                    class="cat-pill"
                    :style="categoryPillStyle(item.category)"
                    >{{ categoryLabel(item.category) }}</span
                  >
                  <span
                    class="lang-label"
                    :style="{ '--lang-color': languageColor(item.primaryLanguage) }"
                    >{{ item.primaryLanguage ?? '语言未知' }}</span
                  >
                  <span>最高第 {{ item.bestRank }} 名</span>
                  <span v-if="item.peakStarsAdded !== null"
                    >单日峰值 +{{ trendNumber(item.peakStarsAdded) }}</span
                  >
                </div>
              </div>
              <div class="rank-metric">
                <strong>{{ item.effectiveDays }} 天</strong>
                <span>有效上榜</span>
              </div>
            </li>
          </ol>
        </section>

        <section class="rank-card" aria-label="年度爆发黑马">
          <div class="rank-head">
            <h3>年度爆发黑马 Top {{ stats.breakoutRepos.length }}</h3>
            <span class="rank-sub">与常青榜互补去重 · 按全年单日峰值涨星</span>
          </div>
          <p v-if="!stats.breakoutRepos.length" class="rank-empty">
            当前年度项目全部集中于常青霸榜内，随更多有效日归档将自动析出独立爆发黑马。
          </p>
          <ol v-else class="rank-list">
            <li v-for="item in stats.breakoutRepos" :key="item.fullName" class="rank-row">
              <span class="rank-num">{{ String(item.rank).padStart(2, '0') }}</span>
              <div class="rank-main">
                <div class="rank-title-line">
                  <a
                    class="repo-link"
                    :href="resolveDetailHref(item.fullName, item.latestPeriodDate)"
                    @click="emit('openProject', $event, item.fullName, item.latestPeriodDate)"
                  >
                    {{ item.fullName }}
                  </a>
                  <span v-if="item.risingStar" class="mini-pill mini-pill--rising">✦ 潜力新星</span>
                </div>
                <p v-if="item.definition" class="repo-def">{{ item.definition }}</p>
                <div class="repo-meta">
                  <span
                    v-if="item.category"
                    class="cat-pill"
                    :style="categoryPillStyle(item.category)"
                    >{{ categoryLabel(item.category) }}</span
                  >
                  <span
                    class="lang-label"
                    :style="{ '--lang-color': languageColor(item.primaryLanguage) }"
                    >{{ item.primaryLanguage ?? '语言未知' }}</span
                  >
                  <span>最高第 {{ item.bestRank }} 名 · 上榜 {{ item.effectiveDays }} 天</span>
                </div>
              </div>
              <div class="rank-metric">
                <strong class="star-peak">
                  <ElIcon aria-hidden="true"><StarFilled /></ElIcon>
                  {{
                    item.peakStarsAdded === null ? '—' : '+' + trendNumber(item.peakStarsAdded)
                  }}
                </strong>
                <span>单日峰值</span>
              </div>
            </li>
          </ol>
        </section>
      </div>
    </template>
  </div>
</template>

<style scoped>
.annual-panel {
  display: grid;
  gap: 18px;
  min-width: 0;
}
.annual-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 10px 14px;
}
.annual-status-group {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px 12px;
}
.progress-badge {
  display: inline-flex;
  align-items: center;
  padding: 4px 11px;
  border-radius: 999px;
  border: 1px solid var(--st-line-strong);
  background: var(--st-card-soft);
  color: var(--st-ink-deep);
  font-size: 12.5px;
  font-weight: 600;
}
.freeze-note {
  color: var(--st-muted);
  font-size: 12.5px;
}
.year-switcher {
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
  background: transparent;
  color: var(--st-ink-deep);
  font-family: inherit;
  font-size: 13px;
  font-weight: 600;
  cursor: pointer;
}
.year-placeholder {
  padding: 0 10px;
  color: var(--st-muted);
  font-size: 13px;
  font-weight: 600;
}
.kpi-strip {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px;
}
.kpi-item {
  padding: 15px 16px;
  border-radius: 12px;
  border: 1px solid var(--st-line);
  background: var(--st-card);
  display: flex;
  flex-direction: column;
  gap: 5px;
  min-width: 0;
}
.kpi-label {
  color: var(--st-muted);
  font-size: 12.5px;
  font-weight: 600;
}
.kpi-value {
  color: var(--st-ink-deep);
  font-size: 26px;
  font-weight: 750;
  line-height: 1.15;
  font-variant-numeric: tabular-nums;
}
.kpi-sub {
  color: var(--st-muted);
  font-size: 12px;
  line-height: 1.4;
}
.structure-card,
.rank-card {
  padding: 18px 20px;
  border-radius: 14px;
  border: 1px solid var(--st-line);
  background: var(--st-card);
  min-width: 0;
}
.structure-head,
.rank-head {
  display: flex;
  flex-wrap: wrap;
  justify-content: space-between;
  align-items: baseline;
  gap: 6px 14px;
  margin-bottom: 14px;
}
.structure-head h3,
.rank-head h3 {
  margin: 0;
  color: var(--st-ink-deep);
  font-size: 16.5px;
  font-weight: 700;
}
.structure-sub,
.rank-sub {
  color: var(--st-muted);
  font-size: 12.5px;
}
.dist-block + .dist-block {
  margin-top: 16px;
  padding-top: 16px;
  border-top: 1px solid var(--st-line);
}
.dist-label-row {
  display: flex;
  justify-content: space-between;
  align-items: baseline;
  gap: 8px;
  margin-bottom: 8px;
}
.dist-title {
  color: var(--st-ink-deep);
  font-size: 13.5px;
  font-weight: 650;
}
.dist-hint {
  color: var(--st-muted);
  font-size: 12px;
}
.stacked-bar {
  display: flex;
  height: 11px;
  border-radius: 999px;
  overflow: hidden;
  gap: 2px;
  background: var(--st-card-soft);
}
.bar-seg {
  min-width: 3px;
  border-radius: 2px;
}
.legend-list {
  list-style: none;
  margin: 10px 0 0;
  padding: 0;
  display: flex;
  flex-wrap: wrap;
  gap: 8px 16px;
}
.legend-item {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 12.5px;
  color: var(--st-ink);
}
.legend-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  flex: none;
}
.legend-stat {
  color: var(--st-muted);
  font-variant-numeric: tabular-nums;
}
.boards-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 16px;
}
.rank-list {
  list-style: none;
  margin: 0;
  padding: 0;
}
.rank-row {
  display: grid;
  grid-template-columns: 30px minmax(0, 1fr) auto;
  align-items: start;
  gap: 10px 12px;
  padding: 12px 0;
  border-top: 1px solid var(--st-line);
}
.rank-row:first-child {
  border-top: 0;
  padding-top: 4px;
}
.rank-num {
  color: var(--st-muted);
  font:
    italic 17px/1.4 Georgia,
    serif;
}
.rank-main {
  min-width: 0;
  overflow-wrap: anywhere;
}
.rank-title-line {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px 8px;
}
.repo-link {
  color: var(--st-ink-deep);
  font-size: 14.5px;
  font-weight: 700;
  text-decoration: none;
}
.repo-link:hover {
  color: var(--st-link);
  text-decoration: underline;
  text-underline-offset: 2px;
}
.repo-link:focus-visible {
  outline: 2px solid var(--st-link);
  outline-offset: 2px;
  border-radius: 4px;
}
.mini-pill--rising {
  display: inline-flex;
  align-items: center;
  padding: 1px 7px;
  border-radius: 999px;
  border: 1px solid var(--st-line-strong);
  background: var(--st-card-soft);
  color: var(--st-link);
  font-size: 11px;
  font-weight: 650;
}
.repo-def {
  margin: 4px 0 0;
  color: var(--st-ink);
  font-size: 13px;
  line-height: 1.5;
}
.repo-meta {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px 10px;
  margin-top: 6px;
  font-size: 12px;
  color: var(--st-muted);
}
.cat-pill {
  padding: 1px 7px;
  border-radius: 999px;
  font-size: 11.5px;
  font-weight: 600;
}
.lang-label {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  color: var(--st-ink);
}
.lang-label::before {
  content: '';
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: var(--lang-color, var(--st-muted));
}
.rank-metric {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: 2px;
  white-space: nowrap;
  font-variant-numeric: tabular-nums;
}
.rank-metric strong {
  color: var(--st-ink-deep);
  font-size: 14px;
  font-weight: 700;
}
.star-peak {
  display: inline-flex;
  align-items: center;
  gap: 3px;
}
.rank-metric span {
  color: var(--st-muted);
  font-size: 11px;
}
.rank-empty {
  margin: 6px 0 0;
  color: var(--st-muted);
  font-size: 13.5px;
}
.state {
  padding: 24px 18px;
  border-radius: 12px;
  border: 1px solid var(--st-line);
  background: var(--st-card);
  text-align: center;
  color: var(--st-muted);
}
.state h3 {
  margin: 0 0 8px;
  color: var(--st-ink-deep);
  font-size: 17px;
}
.state p {
  margin: 0 0 12px;
  font-size: 14px;
}
@media (max-width: 960px) {
  .kpi-strip {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
  .boards-grid {
    grid-template-columns: minmax(0, 1fr);
  }
}
@media (max-width: 560px) {
  .structure-card,
  .rank-card {
    padding: 14px 14px;
  }
  .rank-row {
    grid-template-columns: 24px minmax(0, 1fr);
  }
  .rank-metric {
    grid-column: 2;
    flex-direction: row;
    align-items: baseline;
    gap: 6px;
  }
}
</style>
