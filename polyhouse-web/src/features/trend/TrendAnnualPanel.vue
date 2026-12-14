<script setup lang="ts">
import { computed, onScopeDispose, ref, watch } from 'vue'
import { ElButton, ElIcon } from 'element-plus'
import { ArrowLeft, ArrowRight, StarFilled, TopRight } from '@element-plus/icons-vue'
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

export interface TrendAnnualHeaderMeta {
  status: TrendAnnualStats['status'] | 'LOADING' | 'ERROR'
  year: number
  availableYears: number[]
  inProgress: boolean
  effectiveDays: number
  skippedFreezeDays: number
}

interface Props {
  year: number | null
  /** 由外层 TrendWindowOverview 头部承载状态徽章与年份切换器时置为 true，消除多余行实现切换零跳动。 */
  embeddedHead?: boolean
  resolveDetailHref: (fullName: string, targetDate?: string) => string
}

interface Emits {
  updateYear: [year: number]
  loadedYear: [year: number]
  metaChange: [meta: TrendAnnualHeaderMeta]
  openProject: [event: MouseEvent, fullName: string, targetDate?: string]
}

const props = defineProps<Props>()
const emit = defineEmits<Emits>()

const TOP_LANGUAGE_LIMIT = 6
const skeletonKpis = [1, 2, 3, 4] as const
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

function emitHeaderMeta(): void {
  const current = stats.value
  if (loading.value && !current) {
    emit('metaChange', {
      status: 'LOADING',
      year: activeYear.value,
      availableYears: [],
      inProgress: false,
      effectiveDays: 0,
      skippedFreezeDays: 0,
    })
    return
  }
  if (errorMessage.value && !current) {
    emit('metaChange', {
      status: 'ERROR',
      year: activeYear.value,
      availableYears: [],
      inProgress: false,
      effectiveDays: 0,
      skippedFreezeDays: 0,
    })
    return
  }
  if (!current) return
  emit('metaChange', {
    status: current.status,
    year: current.year,
    availableYears: current.availableYears,
    inProgress: current.inProgress,
    effectiveDays: current.effectiveDays,
    skippedFreezeDays: current.skippedFreezeDays,
  })
}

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

/** 左侧暖金峰值牌紧凑格式化（如 3650 → +3.6k，860 → +860），保持窄牌单行不折断。 */
function compactPeakStars(value: number | null): string {
  if (value === null) return '—'
  if (value >= 10000) return `+${(value / 1000).toFixed(0)}k`
  if (value >= 1000) return `+${(value / 1000).toFixed(1).replace(/\.0$/, '')}k`
  return `+${trendNumber(value)}`
}

async function fetchAnnual(): Promise<void> {
  controller?.abort()
  const nextController = new AbortController()
  controller = nextController
  const seq = ++requestSeq
  loading.value = true
  errorMessage.value = ''
  lastFailedWasRateLimit = false
  emitHeaderMeta()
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
      emitHeaderMeta()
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
    <!-- 独立挂载模式保留自带进度条与年份切换；嵌入 TrendWindowOverview 时已合入 .window-head 实现零跳动。 -->
    <div v-if="!embeddedHead" class="annual-bar">
      <div class="annual-status-group">
        <span v-if="stats?.status === 'READY' && stats.inProgress" class="progress-badge">
          {{ stats.year }} 年度进行中 · 已归档 {{ stats.effectiveDays }} 个有效更新日
        </span>
        <span v-else-if="stats?.status === 'READY'" class="progress-badge">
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

    <div v-if="loading && !stats" class="window-skeleton" role="status" aria-busy="true">
      <p class="skeleton-sr">正在基于全站派生轻表汇总 {{ activeYear }} 年度风向…</p>
      <div class="kpi-strip" aria-hidden="true">
        <div v-for="idx in skeletonKpis" :key="idx" class="sk-card">
          <span class="sk-line sk-label" />
          <span class="sk-line sk-value" />
          <span class="sk-line sk-sub" />
        </div>
      </div>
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
      <!-- 四色柔和语义 KPI：100% 复刻 7/30 日风向 tone-ocean / tone-teal / tone-gold / tone-dusk。 -->
      <div class="kpi-strip" aria-label="年度核心总览指标">
        <div class="kpi-item tone-ocean">
          <span class="kpi-label">年度有效更新日</span>
          <strong class="kpi-value">{{ stats.effectiveDays }}</strong>
          <span class="kpi-sub">
            <template v-if="stats.firstEffectiveDate && stats.latestEffectiveDate">
              {{ stats.firstEffectiveDate }} ～ {{ stats.latestEffectiveDate }}
            </template>
            <template v-else>仅统计非同榜有效更新</template>
            <template v-if="stats.skippedFreezeDays > 0">
              · 跳过 {{ stats.skippedFreezeDays }} 天同榜
            </template>
          </span>
        </div>
        <div class="kpi-item tone-teal">
          <span class="kpi-label">去重开源项目</span>
          <strong class="kpi-value">{{ trendNumber(stats.uniqueRepoCount) }}</strong>
          <span class="kpi-sub">跨全年有效日按稳定仓库去重</span>
        </div>
        <div class="kpi-item tone-gold">
          <span class="kpi-label">潜力新星命中</span>
          <strong class="kpi-value">{{ trendNumber(stats.risingStarCount) }}</strong>
          <span class="kpi-sub">小体量高爆发早期仓去重数</span>
        </div>
        <div class="kpi-item tone-dusk">
          <span class="kpi-label">日均换血率</span>
          <strong class="kpi-value">{{
            stats.averageTurnoverRate === null ? '—' : trendPercent(stats.averageTurnoverRate)
          }}</strong>
          <span class="kpi-sub">相邻有效更新日的新进项目占比</span>
        </div>
      </div>

      <!-- 双层结构总览融合卡：复用 7/30 日 M0 同款 12px 堆叠占比条 + 图例芯片。 -->
      <section
        v-if="categorySegments.length || languageSegments.length"
        class="editorial-section"
        aria-labelledby="annual-structure-heading"
      >
        <div class="section-bar">
          <h3 id="annual-structure-heading">年度结构总览</h3>
          <span class="section-denom">
            零 AI 费用 · 纯 005 派生轻表确定性聚合
            <template v-if="stats.skippedFreezeDays > 0">
              · 已自动跳过 {{ stats.skippedFreezeDays }} 天同榜冻榜日
            </template>
          </span>
        </div>

        <div class="structure-overview-card" aria-label="年度赛道与编程语言结构总览">
          <div v-if="categorySegments.length" class="structure-layer">
            <div class="structure-layer-head">
              <span class="structure-layer-title">年度 8 大赛道分布</span>
              <span class="structure-layer-denom">按全年去重已分类项目统计</span>
            </div>
            <div class="stacked-bar" role="img" aria-label="年度技术赛道占比条">
              <span
                v-for="seg in categorySegments"
                :key="seg.category"
                class="stacked-seg"
                :style="{ flexGrow: seg.share, backgroundColor: seg.color }"
                :title="`${seg.label}：${seg.count} 项（${seg.shareText}）`"
              />
            </div>
            <ul class="proportion-legend" aria-label="年度赛道占比图例">
              <li v-for="seg in categorySegments" :key="seg.category">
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

          <div
            v-if="languageSegments.length"
            class="structure-layer"
            :class="{ 'has-divider': categorySegments.length > 0 }"
          >
            <div class="structure-layer-head">
              <span class="structure-layer-title">年度编程语言风向</span>
              <span class="structure-layer-denom"
                >覆盖全部 {{ trendNumber(stats.uniqueRepoCount) }} 个去重项目</span
              >
            </div>
            <div class="stacked-bar" role="img" aria-label="年度编程语言占比条">
              <span
                v-for="seg in languageSegments"
                :key="seg.key"
                class="stacked-seg"
                :style="{ flexGrow: seg.share, backgroundColor: seg.color }"
                :title="`${seg.label}：${seg.count} 项（${seg.shareText}）`"
              />
            </div>
            <ul class="proportion-legend" aria-label="年度编程语言图例">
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
      </section>

      <!-- 通栏年度常青霸榜 Top 10：100% 复刻 7/30 日 .recurring-list + 左侧 .rec-days 天数牌。 -->
      <section class="editorial-section" aria-labelledby="annual-evergreen-heading">
        <div class="section-bar">
          <h3 id="annual-evergreen-heading">
            年度常青霸榜<span class="section-count">
              Top {{ stats.evergreenRepos.length }}</span
            >
          </h3>
          <span class="section-denom">按全年有效上榜天数与历史最高排名 · 点击直达站内精读</span>
        </div>

        <p v-if="!stats.evergreenRepos.length" class="empty-note">当前年度暂无常青上榜记录。</p>
        <div v-else class="recurring-list">
          <article
            v-for="item in stats.evergreenRepos"
            :key="item.fullName"
            class="recurring-row"
          >
            <div class="rec-days" :aria-label="`全年有效上榜 ${item.effectiveDays} 天`">
              <strong>{{ String(item.effectiveDays).padStart(2, '0') }}<span>天</span></strong>
              <small>有效上榜</small>
            </div>

            <div class="rec-body">
              <div class="rec-title-line">
                <h4>
                  <a
                    class="repo-link"
                    :href="resolveDetailHref(item.fullName, item.latestPeriodDate)"
                    @click="emit('openProject', $event, item.fullName, item.latestPeriodDate)"
                  >
                    <span class="org">{{ item.fullName.split('/')[0] }}/</span><wbr />{{
                      item.fullName.split('/')[1]
                    }}
                  </a>
                </h4>
                <a
                  class="inline-ext-btn"
                  :href="item.repoUrl"
                  target="_blank"
                  rel="noopener noreferrer"
                  :aria-label="`在 GitHub 打开 ${item.fullName}`"
                  :title="`在 GitHub 打开 ${item.fullName}`"
                >
                  <ElIcon aria-hidden="true"><TopRight /></ElIcon>
                </a>
                <span v-if="item.risingStar" class="rising-pill">✦ 潜力新星</span>
                <span
                  v-if="item.category"
                  class="cat-pill"
                  :style="categoryPillStyle(item.category)"
                  >{{ categoryLabel(item.category) }}</span
                >
                <span v-if="item.primaryLanguage" class="lang-pill">
                  <span
                    class="lang-pill-dot"
                    :style="{ backgroundColor: languageColor(item.primaryLanguage) }"
                    aria-hidden="true"
                  />
                  {{ item.primaryLanguage }}
                </span>
              </div>
              <p v-if="item.definition" class="rec-definition">{{ item.definition }}</p>
              <div class="rec-meta">
                <span>常青第 {{ item.rank }} 名</span>
                <span>最高第 {{ item.bestRank }} 名</span>
                <span v-if="item.latestTotalStars !== null"
                  >总星 {{ trendNumber(item.latestTotalStars) }}</span
                >
              </div>
            </div>

            <div class="row-right">
              <span
                class="stars"
                role="img"
                :aria-label="`单日峰值新增星标：${trendNumber(item.peakStarsAdded)}`"
              >
                <ElIcon aria-hidden="true"><StarFilled /></ElIcon>
                {{
                  item.peakStarsAdded === null ? '—' : '+' + trendNumber(item.peakStarsAdded)
                }}
              </span>
              <span class="right-sub">最高第 {{ item.bestRank }} 名</span>
            </div>
          </article>
        </div>
      </section>

      <!-- 通栏年度爆发黑马 Top 5：100% 复刻 7/30 日 .breakout-list + 左侧暖金 .burst-rank 峰值牌。 -->
      <section class="editorial-section" aria-labelledby="annual-breakout-heading">
        <div class="section-bar">
          <h3 id="annual-breakout-heading">
            年度爆发黑马<span class="section-count">
              Top {{ stats.breakoutRepos.length }}</span
            >
          </h3>
          <span class="section-denom">与常青榜互补去重 · 按全年单日峰值涨星</span>
        </div>

        <p v-if="!stats.breakoutRepos.length" class="empty-note">
          当前年度项目全部集中于常青霸榜内，随更多有效日归档将自动析出独立爆发黑马。
        </p>
        <div v-else class="breakout-list">
          <article
            v-for="item in stats.breakoutRepos"
            :key="item.fullName"
            class="breakout-row"
          >
            <div
              class="burst-rank"
              :aria-label="`单日峰值新增星标 ${trendNumber(item.peakStarsAdded)}`"
            >
              <strong>{{ compactPeakStars(item.peakStarsAdded) }}</strong>
              <small>单日峰值</small>
            </div>

            <div class="rec-body">
              <div class="rec-title-line">
                <h4>
                  <a
                    class="repo-link"
                    :href="resolveDetailHref(item.fullName, item.latestPeriodDate)"
                    @click="emit('openProject', $event, item.fullName, item.latestPeriodDate)"
                  >
                    <span class="org">{{ item.fullName.split('/')[0] }}/</span><wbr />{{
                      item.fullName.split('/')[1]
                    }}
                  </a>
                </h4>
                <a
                  class="inline-ext-btn"
                  :href="item.repoUrl"
                  target="_blank"
                  rel="noopener noreferrer"
                  :aria-label="`在 GitHub 打开 ${item.fullName}`"
                  :title="`在 GitHub 打开 ${item.fullName}`"
                >
                  <ElIcon aria-hidden="true"><TopRight /></ElIcon>
                </a>
                <span v-if="item.risingStar" class="rising-pill">✦ 潜力新星</span>
                <span
                  v-if="item.category"
                  class="cat-pill"
                  :style="categoryPillStyle(item.category)"
                  >{{ categoryLabel(item.category) }}</span
                >
                <span v-if="item.primaryLanguage" class="lang-pill">
                  <span
                    class="lang-pill-dot"
                    :style="{ backgroundColor: languageColor(item.primaryLanguage) }"
                    aria-hidden="true"
                  />
                  {{ item.primaryLanguage }}
                </span>
              </div>
              <p v-if="item.definition" class="rec-definition">{{ item.definition }}</p>
              <div class="rec-meta">
                <span>黑马第 {{ item.rank }} 名</span>
                <span v-if="item.peakStarsAdded !== null"
                  >精确峰值 +{{ trendNumber(item.peakStarsAdded) }}</span
                >
                <span v-if="item.latestTotalStars !== null"
                  >总星 {{ trendNumber(item.latestTotalStars) }}</span
                >
              </div>
            </div>

            <div class="row-right row-right--plain">
              <strong class="right-main">上榜 {{ item.effectiveDays }} 天</strong>
              <span class="right-sub">最高第 {{ item.bestRank }} 名</span>
            </div>
          </article>
        </div>
      </section>
    </template>
  </div>
</template>

<style scoped>
.annual-panel {
  min-width: 0;
}
.annual-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 10px 14px;
  margin-bottom: 18px;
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
  padding: 3px 10px;
  border-radius: 999px;
  background: var(--st-pill-bg);
  color: var(--st-pill-ink);
  font-size: 12px;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
}
.freeze-note {
  color: var(--st-muted);
  font-size: 12px;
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
  background-color: transparent;
  color: var(--st-ink-deep);
  color-scheme: light dark;
  font-family: inherit;
  font-size: 13px;
  font-weight: 600;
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
.sk-card {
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
  height: 12px;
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
.recurring-list,
.breakout-list {
  margin-top: 18px;
  padding: 4px 22px;
  border: 1px solid var(--st-line);
  border-radius: 14px;
  background: var(--st-card);
  box-shadow: 0 4px 18px rgba(0, 0, 0, 0.06);
}
.recurring-row,
.breakout-row {
  display: grid;
  grid-template-columns: 78px minmax(0, 1fr) auto;
  align-items: start;
  gap: 18px;
  padding: 18px 0;
  border-bottom: 1px solid var(--st-line);
}
.recurring-row:last-of-type,
.breakout-row:last-of-type {
  border-bottom: 0;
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
  line-height: 1.2;
  color: var(--st-accent);
  font-variant-numeric: lining-nums tabular-nums;
}
.rec-days strong span {
  font-size: 12px;
  margin-left: 2px;
}
.rec-days small {
  font-size: 11px;
  color: var(--st-muted);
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
  font-size: 18px;
  font-weight: 700;
  line-height: 1.2;
  white-space: nowrap;
}
.burst-rank small {
  font-size: 11px;
  font-weight: 600;
  color: var(--st-warn-ink);
  white-space: nowrap;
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
.repo-link {
  color: var(--st-ink);
  text-decoration: none;
  overflow-wrap: anywhere;
}
.repo-link:hover,
.repo-link:focus-visible {
  text-decoration: underline;
  text-underline-offset: 4px;
  color: var(--st-accent);
}
.repo-link:focus-visible {
  outline: 2px solid var(--st-accent);
  outline-offset: 2px;
  border-radius: 4px;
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
.rising-pill {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  font-size: 11.5px;
  font-weight: 650;
  padding: 2px 8px;
  border-radius: 999px;
  background: var(--st-warn-bg);
  color: var(--st-warn-ink);
  white-space: nowrap;
}
.cat-pill {
  font-size: 11.5px;
  font-weight: 600;
  padding: 2px 9px;
  border-radius: 999px;
  background: var(--st-pill-bg);
  color: var(--st-pill-ink);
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
  white-space: nowrap;
}
.lang-pill-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  flex: none;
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
.row-right {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: 5px;
  flex-shrink: 0;
  white-space: nowrap;
  font-variant-numeric: tabular-nums;
}
.row-right--plain {
  padding-top: 3px;
  gap: 3px;
}
.right-main {
  font-size: 14px;
  font-weight: 700;
  color: var(--st-ink-deep);
}
.right-sub {
  font-size: 11.5px;
  color: var(--st-muted);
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
  white-space: nowrap;
}
.stars .el-icon {
  color: var(--st-star-ink);
}
.state {
  padding: 32px 0;
  font-size: 14px;
  color: var(--st-muted);
}
.state h3 {
  margin: 0 0 8px;
  color: var(--st-ink-deep);
  font-size: 20px;
}
.state p {
  margin: 0 0 12px;
  font-size: 14px;
  line-height: 1.6;
}
@media (max-width: 820px) {
  .kpi-strip {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
@media (max-width: 620px) {
  .kpi-strip {
    gap: 10px;
  }
  .kpi-item {
    padding: 14px;
  }
  .kpi-value {
    font-size: 22px;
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
  .recurring-list,
  .breakout-list {
    padding: 2px 14px;
  }
  .recurring-row,
  .breakout-row {
    grid-template-columns: 64px minmax(0, 1fr) auto;
    gap: 10px;
    padding-block: 16px;
  }
  .burst-rank strong {
    font-size: 15px;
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
  .row-right {
    grid-column: 3;
    align-self: center;
  }
  .stars {
    font-size: 12.5px;
    padding: 4px 8px;
  }
}
</style>
