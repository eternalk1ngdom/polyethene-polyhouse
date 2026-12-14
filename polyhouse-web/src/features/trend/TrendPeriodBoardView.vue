<script setup lang="ts">
import { computed, onScopeDispose, ref, watch } from 'vue'
import { ElButton, ElIcon } from 'element-plus'
import { StarFilled, TopRight } from '@element-plus/icons-vue'
import { ApiError } from '../../api/index'
import { usesExternalLoginApi } from '../../api/loginReadiness'
import {
  formatPeriodBoardLabel,
  getTrendPeriodBoard,
  type TrendPeriodBoard,
  type TrendPeriodBoardItem,
  type TrendPeriodBoardType,
} from '../../api/trend'
import { useServiceWakeReadyEpoch, useServiceWakeStore } from '../../stores/useServiceWakeStore'
import { languageColor } from './languageColors'
import {
  UNCATEGORIZED,
  categoryCounts,
  categoryLabel,
  categoryPillStyle,
  projectCategory,
  trendCategoryKeys,
  trendNumber,
  trendTime,
  type TrendCategoryFilter,
} from './presentation'
import TrendSkeleton from './TrendSkeleton.vue'

interface Props {
  boardType: TrendPeriodBoardType
  periodKey: string
  /** 为曾在站内日榜现身的项目生成站内精读页地址。 */
  resolveDailyHref: (fullName: string, latestDailyDate: string) => string
}

interface Emits {
  loaded: [board: TrendPeriodBoard | null]
  openDailyProject: [event: MouseEvent, fullName: string, latestDailyDate: string]
  selectLatest: []
}

const props = defineProps<Props>()
const emit = defineEmits<Emits>()

const board = ref<TrendPeriodBoard | null>(null)
const loading = ref(false)
const errorMessage = ref('')
const expandedRepos = ref<Record<string, boolean>>({})
const selectedLanguage = ref('')
const selectedCategory = ref<'' | TrendCategoryFilter>('')
const onlySlowBurn = ref(false)
const onlyInsight = ref(false)
const wakeEpoch = useServiceWakeReadyEpoch()
let controller: AbortController | null = null
let requestSeq = 0
let lastFailedWasRateLimit = false

const boardTitle = computed(() => (props.boardType === 'WEEKLY' ? '开源周刊' : '开源月刊'))
const unitText = computed(() => (props.boardType === 'WEEKLY' ? '本周新增星标' : '本月新增星标'))
const unitShort = computed(() => (props.boardType === 'WEEKLY' ? '本周' : '本月'))
const defaultSourceUrl = computed(() =>
  props.boardType === 'WEEKLY'
    ? 'https://github.com/trending?since=weekly'
    : 'https://github.com/trending?since=monthly',
)
const periodReadable = computed(() =>
  formatPeriodBoardLabel(props.boardType, board.value?.periodKey ?? (props.periodKey || null)),
)

const slowBurnCount = computed(() => {
  const current = board.value
  if (!current || current.status !== 'READY') return 0
  return current.items.filter((item) => !item.seenInDailyArchive).length
})

const insightReadyCount = computed(() => {
  const current = board.value
  if (!current || current.status !== 'READY') return 0
  return current.items.filter((item) => Boolean(item.insight)).length
})

const languages = computed<[string, number][]>(() => {
  const counts = new Map<string, number>()
  for (const item of board.value?.items ?? []) {
    if (item.primaryLanguage) {
      counts.set(item.primaryLanguage, (counts.get(item.primaryLanguage) ?? 0) + 1)
    }
  }
  return Array.from(counts.entries()).sort((a, b) => b[1] - a[1] || a[0].localeCompare(b[0]))
})

const categoryOptions = computed(() => {
  const counts = categoryCounts((board.value?.items ?? []).map((item) => item.insight?.category))
  const list: { key: TrendCategoryFilter; label: string; count: number }[] = trendCategoryKeys.map(
    (key) => ({
      key,
      label: categoryLabel(key),
      count: counts.get(key) ?? 0,
    }),
  )
  const uncategorizedCount = counts.get(UNCATEGORIZED) ?? 0
  if (uncategorizedCount > 0 || selectedCategory.value === UNCATEGORIZED) {
    list.push({
      key: UNCATEGORIZED,
      label: categoryLabel(null),
      count: uncategorizedCount,
    })
  }
  return list
})

const hasFilter = computed(() =>
  Boolean(selectedLanguage.value || selectedCategory.value || onlySlowBurn.value || onlyInsight.value),
)

const filteredItems = computed(() =>
  (board.value?.items ?? []).filter(
    (item) =>
      (!selectedLanguage.value || item.primaryLanguage === selectedLanguage.value) &&
      (!selectedCategory.value || projectCategory(item.insight?.category) === selectedCategory.value) &&
      (!onlySlowBurn.value || !item.seenInDailyArchive) &&
      (!onlyInsight.value || Boolean(item.insight)),
  ),
)

function clearFilters(): void {
  selectedLanguage.value = ''
  selectedCategory.value = ''
  onlySlowBurn.value = false
  onlyInsight.value = false
}

function onLanguageChange(event: Event): void {
  selectedLanguage.value = (event.target as HTMLSelectElement).value
}

function onCategoryChange(event: Event): void {
  const raw = (event.target as HTMLSelectElement).value
  selectedCategory.value = raw ? (raw as TrendCategoryFilter) : ''
}

function toggleSlowBurn(): void {
  onlySlowBurn.value = !onlySlowBurn.value
}

function toggleInsightOnly(): void {
  onlyInsight.value = !onlyInsight.value
}

function isExpanded(fullName: string): boolean {
  return Boolean(expandedRepos.value[fullName])
}

function toggleInlineInsight(fullName: string): void {
  expandedRepos.value = {
    ...expandedRepos.value,
    [fullName]: !expandedRepos.value[fullName],
  }
}

function insightOriginLabel(item: TrendPeriodBoardItem): string {
  if (item.insightStatus === 'REUSED') return '站内复用解读'
  if (item.insightStatus === 'ANALYZED') return '限量新补解读'
  return 'GitHub 简介'
}

async function fetchBoard(): Promise<void> {
  controller?.abort()
  const nextController = new AbortController()
  controller = nextController
  const seq = ++requestSeq
  loading.value = true
  errorMessage.value = ''
  lastFailedWasRateLimit = false
  try {
    const result = await getTrendPeriodBoard(
      props.boardType,
      props.periodKey || undefined,
      nextController.signal,
    )
    if (seq !== requestSeq) return
    board.value = result
    expandedRepos.value = {}
    clearFilters()
    emit('loaded', result)
  } catch (failure: unknown) {
    if (nextController.signal.aborted || seq !== requestSeq) return
    board.value = null
    emit('loaded', null)
    if (failure instanceof ApiError && failure.status === 429) {
      lastFailedWasRateLimit = true
      errorMessage.value = failure.retryAfterSeconds
        ? `请求过于频繁，请约 ${failure.retryAfterSeconds} 秒后再试。`
        : '请求过于频繁，请稍后再试。'
    } else if (failure instanceof ApiError && failure.message) {
      errorMessage.value = failure.message
    } else {
      errorMessage.value = '暂时无法读取周期榜，请稍后重试。'
    }
  } finally {
    if (seq === requestSeq) {
      loading.value = false
    }
  }
}

async function retryFetch(): Promise<void> {
  if (usesExternalLoginApi()) {
    const serviceWake = useServiceWakeStore()
    const ready = await serviceWake.retryWake()
    if (!ready) return
  }
  await fetchBoard()
}

watch(
  [() => props.boardType, () => props.periodKey],
  () => {
    void fetchBoard()
  },
  { immediate: true },
)

watch(wakeEpoch, () => {
  if (errorMessage.value && !lastFailedWasRateLimit && !loading.value) {
    void fetchBoard()
  }
})

onScopeDispose(() => {
  controller?.abort()
  controller = null
})
</script>

<template>
  <section class="period-board" :aria-label="boardTitle">
    <div class="section-head">
      <div class="head-title">
        <h2>{{ boardTitle }}</h2>
        <slot name="cycle-switch" />
      </div>
      <p v-if="board?.status === 'READY'" class="meta">
        <time :datetime="board.periodKey ?? undefined">{{ periodReadable }}</time>
        <span>本期 {{ board.items.length }} 个项目</span>
        <span>慢热新面孔 {{ slowBurnCount }} 个</span>
        <span>已配中文精读 {{ insightReadyCount }} 篇</span>
        <span v-if="board.capturedAt">采集于 {{ trendTime(board.capturedAt) }}（北京时间）</span>
      </p>
      <a
        class="utility"
        :href="board?.sourceUrl ?? defaultSourceUrl"
        target="_blank"
        rel="noopener noreferrer"
      >
        GitHub {{ boardType === 'WEEKLY' ? '周榜' : '月榜' }}
        <ElIcon aria-hidden="true"><TopRight /></ElIcon>
      </a>
    </div>

    <TrendSkeleton v-if="loading" variant="list" />

    <div v-else-if="errorMessage" class="state" role="alert">
      <p>{{ errorMessage }}</p>
      <ElButton @click="retryFetch">重新读取</ElButton>
    </div>

    <div v-else-if="board?.status === 'BOARD_UNAVAILABLE'" class="state" role="status">
      <h3>{{ boardTitle }}尚未启用</h3>
      <p>当前环境尚未完成周期榜数据表初始化，开源日刊与趋势风向不受影响。</p>
    </div>

    <div v-else-if="board?.status === 'EMPTY'" class="state" role="status">
      <h3>暂无已归档的{{ boardTitle }}</h3>
      <p>
        {{
          boardType === 'WEEKLY'
            ? '每周一早间自动采编一次当周榜，也可由屋主在发布台手动同步。'
            : '每月 1 日早间自动采编一次当月榜，也可由屋主在发布台手动同步。'
        }}
      </p>
    </div>

    <div v-else-if="board?.status === 'NOT_FOUND'" class="state" role="status">
      <h3>未找到 {{ periodReadable }} 的归档记录</h3>
      <ElButton @click="emit('selectLatest')">查看最新一期</ElButton>
    </div>

    <template v-else-if="board?.status === 'READY'">
      <div class="daily-filter-bar" role="region" aria-label="本期榜单筛选">
        <div class="daily-selects">
          <select
            v-if="languages.length || selectedLanguage"
            id="period-language"
            class="filter-select"
            aria-label="按编程语言筛选"
            :value="selectedLanguage"
            @change="onLanguageChange"
          >
            <option value="">全部语言</option>
            <option
              v-if="selectedLanguage && !languages.some(([name]) => name === selectedLanguage)"
              :value="selectedLanguage"
            >
              {{ selectedLanguage }} · 0
            </option>
            <option v-for="[name, count] in languages" :key="name" :value="name">
              {{ name }} · {{ count }}
            </option>
          </select>
          <select
            v-if="board.items.length || selectedCategory"
            id="period-category"
            class="filter-select"
            aria-label="按技术分类筛选"
            :value="selectedCategory"
            @change="onCategoryChange"
          >
            <option value="">全部分类</option>
            <option
              v-for="item in categoryOptions"
              :key="item.key"
              :value="item.key"
              :disabled="item.count === 0 && item.key !== selectedCategory"
            >
              {{ item.label }} · {{ item.count }}
            </option>
          </select>
        </div>
        <div class="quick-filters" role="group" :aria-label="`${boardTitle}快捷筛选`">
          <button
            type="button"
            class="filter-pill"
            :class="{ active: onlySlowBurn }"
            :aria-pressed="onlySlowBurn"
            :disabled="!onlySlowBurn && slowBurnCount === 0"
            title="仅看未在站内日刊上榜的慢热新面孔"
            @click="toggleSlowBurn"
          >
            慢热新面孔 {{ slowBurnCount }}
          </button>
          <button
            type="button"
            class="filter-pill insight-toggle"
            :class="{ active: onlyInsight }"
            :aria-pressed="onlyInsight"
            :disabled="!onlyInsight && insightReadyCount === 0"
            title="仅看已配备站内中文精读的项目"
            @click="toggleInsightOnly"
          >
            中文精读 {{ insightReadyCount }}
          </button>
          <button
            v-if="hasFilter"
            type="button"
            class="filter-reset"
            @click="clearFilters"
          >
            重置
          </button>
        </div>
      </div>

      <div class="columns">
        <span role="status">{{
          hasFilter
            ? `筛选后 ${filteredItems.length} / ${board.items.length} 条 · 保留来源排名`
            : '排名 ／ 项目'
        }}</span>
        <span>{{ unitText }}</span>
      </div>

      <article v-for="item in filteredItems" :key="`${item.rankNum}-${item.fullName}`" class="entry">
        <span class="rank" :aria-label="`来源排名 ${item.rankNum}`">{{
          String(item.rankNum).padStart(2, '0')
        }}</span>

        <div class="summary">
          <div class="title-line">
            <h3>
              <a
                v-if="item.insight && item.latestDailyPeriod"
                class="repo-link"
                :href="resolveDailyHref(item.fullName, item.latestDailyPeriod)"
                @click="emit('openDailyProject', $event, item.fullName, item.latestDailyPeriod)"
              >
                <span class="org">{{ item.fullName.split('/')[0] }}/</span><wbr />{{
                  item.fullName.split('/')[1]
                }}
              </a>
              <button
                v-else-if="item.insight"
                type="button"
                class="repo-toggle-btn"
                :aria-expanded="isExpanded(item.fullName)"
                @click="toggleInlineInsight(item.fullName)"
              >
                <span class="org">{{ item.fullName.split('/')[0] }}/</span><wbr />{{
                  item.fullName.split('/')[1]
                }}
              </button>
              <a
                v-else
                class="repo-link repo-link--external"
                :href="item.repoUrl"
                target="_blank"
                rel="noopener noreferrer"
              >
                <span class="org">{{ item.fullName.split('/')[0] }}/</span><wbr />{{
                  item.fullName.split('/')[1]
                }}
              </a>
            </h3>

            <span v-if="!item.seenInDailyArchive" class="presence-badge presence-slowburn"
              >慢热新面孔</span
            >
            <span v-if="item.insightStatus === 'BRIEF_ONLY'" class="presence-badge presence-brief"
              >原榜简览</span
            >
          </div>

          <p v-if="item.insight || item.description" class="excerpt">
            <span class="origin">{{ insightOriginLabel(item) }}</span>
            {{ item.insight?.definition ?? item.description }}
          </p>

          <div class="meta-tags">
            <span
              v-if="item.insight"
              class="category"
              :style="categoryPillStyle(item.insight.category)"
              >{{ categoryLabel(item.insight.category) }}</span
            >
            <span
              class="language"
              :style="{ '--lang-color': languageColor(item.primaryLanguage) }"
              >{{ item.primaryLanguage ?? '语言未知' }}</span
            >
            <span v-if="item.totalStars !== null" class="total-stars"
              >总星 {{ trendNumber(item.totalStars) }}</span
            >
            <span class="meta-dot" aria-hidden="true">·</span>
            <button
              v-if="item.insight"
              type="button"
              class="inline-action"
              :aria-expanded="isExpanded(item.fullName)"
              @click="toggleInlineInsight(item.fullName)"
            >
              {{
                isExpanded(item.fullName)
                  ? '收起精读'
                  : item.latestDailyPeriod
                    ? '展开精读'
                    : '展开中文精读'
              }}
            </button>
            <a
              v-else
              class="inline-action"
              :href="item.repoUrl"
              target="_blank"
              rel="noopener noreferrer"
            >
              GitHub <ElIcon aria-hidden="true"><TopRight /></ElIcon>
            </a>
          </div>

          <div v-if="item.insight && isExpanded(item.fullName)" class="inline-insight">
            <div class="insight-block">
              <h4>解决什么问题</h4>
              <p>{{ item.insight.painPoint }}</p>
            </div>
            <div v-if="item.insight.comparison" class="insight-block">
              <h4>同类差异</h4>
              <p>{{ item.insight.comparison }}</p>
            </div>
            <div v-if="item.insight.highlights.length" class="insight-block">
              <h4>核心机制与亮点</h4>
              <ul>
                <li v-for="(h, idx) in item.insight.highlights" :key="idx">{{ h }}</li>
              </ul>
            </div>
            <div v-if="item.insight.documentedLimitations.length" class="insight-block">
              <h4>项目文档明确限制</h4>
              <ul>
                <li v-for="(l, idx) in item.insight.documentedLimitations" :key="idx">{{ l }}</li>
              </ul>
            </div>
            <div v-if="item.insight.inferredRisks.length" class="insight-block">
              <h4>AI 推断风险提示</h4>
              <ul>
                <li v-for="(r, idx) in item.insight.inferredRisks" :key="idx">{{ r }}</li>
              </ul>
            </div>
            <p v-if="item.insight.trendSignal" class="insight-signal">
              <strong>风向观察：</strong>{{ item.insight.trendSignal }}
            </p>
            <div class="insight-footer">
              <a
                v-if="item.latestDailyPeriod"
                class="insight-link"
                :href="resolveDailyHref(item.fullName, item.latestDailyPeriod)"
                @click="emit('openDailyProject', $event, item.fullName, item.latestDailyPeriod)"
              >
                前往完整站内精读页
              </a>
              <a
                class="insight-link"
                :href="item.repoUrl"
                target="_blank"
                rel="noopener noreferrer"
              >
                查看 GitHub 仓库 <ElIcon aria-hidden="true"><TopRight /></ElIcon>
              </a>
            </div>
          </div>
        </div>

        <div class="metrics">
          <span
            class="stars"
            role="img"
            :aria-label="`${unitText}：${trendNumber(item.starsAdded)}`"
          >
            <ElIcon aria-hidden="true"><StarFilled /></ElIcon>
            {{ item.starsAdded === null ? '—' : '+' + trendNumber(item.starsAdded) }}
          </span>
          <span class="stars-unit">{{ unitShort }}</span>
        </div>
      </article>

      <p v-if="!filteredItems.length" class="state filter-empty" role="status">
        本期没有符合条件的项目。
        <button type="button" class="empty-reset-btn" @click="clearFilters">查看全部</button>
      </p>
    </template>
  </section>
</template>

<style scoped>
.period-board {
  min-width: 0;
}
.section-head {
  display: grid;
  grid-template-columns: 1fr auto;
  align-items: center;
  column-gap: 12px;
  margin: 22px 0 9px;
}
.head-title {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px 10px;
  min-width: 0;
}
.section-head h2 {
  margin: 0;
  color: var(--st-ink-deep);
  font-size: 25px;
  letter-spacing: -0.04em;
}
.meta {
  grid-column: 1 / -1;
  display: flex;
  flex-wrap: wrap;
  gap: 3px 14px;
  margin: 0;
  color: var(--st-muted);
  font-size: 12px;
  font-variant-numeric: tabular-nums;
}
.meta time {
  font-weight: 650;
}
.daily-filter-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px 10px;
  margin: 12px 0 8px;
}
.daily-selects {
  display: inline-flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}
.filter-select {
  min-height: 34px;
  min-width: 0;
  max-width: 100%;
  padding: 4px 10px;
  border: 1px solid var(--st-line-strong);
  border-radius: 9px;
  background-color: var(--st-card);
  color: var(--st-ink);
  color-scheme: light dark;
  font-family: inherit;
  font-size: 12.5px;
  font-weight: 550;
  cursor: pointer;
  transition:
    background-color 0.14s ease,
    border-color 0.14s ease;
}
.filter-select:hover {
  background-color: var(--st-card-hover);
}
.filter-select:focus-visible {
  outline: none;
  border-color: var(--st-accent);
  box-shadow: inset 0 0 0 1px var(--st-accent);
}
.quick-filters {
  display: inline-flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}
.filter-pill {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  min-height: 34px;
  padding: 0 12px;
  border: 1px solid var(--st-line-strong);
  border-radius: 999px;
  background: transparent;
  color: var(--st-ink);
  font-family: inherit;
  font-size: 12.5px;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
  flex: none;
  cursor: pointer;
  transition:
    background-color 0.14s ease,
    border-color 0.14s ease,
    color 0.14s ease;
}
.filter-pill:hover:not(:disabled) {
  background: var(--st-card-hover);
}
.filter-pill:active:not(:disabled) {
  border-color: var(--st-accent);
}
.filter-pill.active,
.filter-pill.active:hover:not(:disabled) {
  background: var(--st-accent-solid);
  border-color: var(--st-accent-solid);
  color: var(--st-on-accent);
}
.filter-pill.active:hover:not(:disabled) {
  background: var(--st-accent-solid-hover);
  border-color: var(--st-accent-solid-hover);
}
.filter-pill:disabled {
  opacity: 0.45;
  cursor: default;
}
.filter-pill:focus-visible {
  outline: none;
  border-color: var(--st-accent);
  box-shadow: inset 0 0 0 1px var(--st-accent);
}
.filter-reset {
  min-height: 32px;
  padding: 0 8px;
  border: 1px solid transparent;
  border-radius: 8px;
  background: transparent;
  color: var(--st-link);
  font-family: inherit;
  font-size: 12.5px;
  font-weight: 600;
  white-space: nowrap;
  cursor: pointer;
}
.filter-reset:hover {
  background: var(--st-card-hover);
}
.filter-reset:focus-visible {
  outline: none;
  border-color: var(--st-accent);
}
.empty-reset-btn {
  padding: 0 4px;
  border: 0;
  background: transparent;
  color: var(--st-link);
  font: inherit;
  font-weight: 650;
  text-decoration: underline;
  text-underline-offset: 4px;
  cursor: pointer;
}
.empty-reset-btn:focus-visible {
  outline: 2px solid var(--st-accent);
  outline-offset: 2px;
  border-radius: 4px;
}
.utility {
  grid-area: 1 / 2;
  display: inline-flex;
  align-items: center;
  width: fit-content;
  gap: 5px;
  min-height: 44px;
  color: var(--st-link);
  font-size: 13px;
  font-weight: 650;
  text-decoration: none;
  white-space: nowrap;
}
.utility:hover {
  text-decoration: underline;
  text-underline-offset: 4px;
}
.columns {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 14px;
  padding: 8px 0;
  border-bottom: 1px solid var(--st-line-strong);
  color: var(--st-muted);
  font-size: 12px;
  font-weight: 650;
}
.entry {
  position: relative;
  display: grid;
  grid-template-columns: 42px minmax(0, 1fr) auto;
  align-items: start;
  gap: 16px;
  margin-inline: -10px;
  padding: 17px 10px;
  border-radius: 10px;
  border-bottom: 1px solid var(--st-line);
  transition: background-color 0.14s ease;
}
.entry:hover {
  background: var(--st-card-soft);
}
.rank {
  color: var(--st-muted);
  font:
    italic 21px/1.5 Georgia,
    serif;
}
.summary {
  min-width: 0;
  overflow-wrap: anywhere;
}
.title-line {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px 10px;
}
.title-line h3 {
  margin: 0;
  font-size: clamp(18px, 2.4vw, 24px);
  line-height: 1.32;
  letter-spacing: -0.035em;
}
.org {
  color: var(--st-muted);
  font-weight: 450;
}
.repo-link,
.repo-toggle-btn {
  display: inline;
  color: var(--st-ink-deep);
  text-decoration: none;
  font: inherit;
  font-weight: 700;
  background: transparent;
  border: 0;
  padding: 0;
  text-align: left;
  cursor: pointer;
}
.repo-link:hover,
.repo-link:focus-visible,
.repo-toggle-btn:hover,
.repo-toggle-btn:focus-visible {
  text-decoration: underline;
  text-underline-offset: 4px;
  color: var(--st-accent);
}
.repo-link:focus-visible,
.repo-toggle-btn:focus-visible {
  outline: 2px solid var(--st-accent);
  outline-offset: 2px;
  border-radius: 4px;
}
.presence-badge {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 11.5px;
  font-weight: 650;
  line-height: 1.3;
  padding: 2px 8px;
  border-radius: 999px;
  border: 1px solid transparent;
  white-space: nowrap;
  flex-shrink: 0;
}
.presence-slowburn {
  background: var(--st-teal-bg);
  color: var(--st-teal-ink);
}
.presence-brief {
  background: var(--st-card-soft);
  color: var(--st-muted);
}
.excerpt {
  display: -webkit-box;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 2;
  overflow: hidden;
  color: var(--st-muted);
  margin: 6px 0 0;
  line-height: 1.55;
  font-size: 14px;
}
.origin {
  color: var(--st-pill-ink);
  font-size: 11px;
  font-weight: 700;
  margin-right: 4px;
}
.meta-tags {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px 10px;
  margin-top: 7px;
}
.category {
  font-size: 11.5px;
  font-weight: 600;
  padding: 2px 9px;
  border-radius: 999px;
  background: var(--st-pill-bg);
  color: var(--st-pill-ink);
  white-space: nowrap;
  flex-shrink: 0;
}
.language {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  color: var(--st-muted);
  white-space: nowrap;
}
.language::before {
  content: '';
  width: 8px;
  height: 8px;
  background: var(--lang-color, #6e7f8d);
  box-shadow: inset 0 0 0 1px rgba(20, 47, 70, 0.16);
  border-radius: 50%;
}
.total-stars,
.meta-dot {
  font-size: 12px;
  color: var(--st-muted);
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}
.inline-action {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  padding: 0;
  border: 0;
  background: transparent;
  color: var(--st-link);
  font-family: inherit;
  font-size: 12px;
  font-weight: 650;
  text-decoration: none;
  white-space: nowrap;
  cursor: pointer;
}
.inline-action:hover {
  text-decoration: underline;
  text-underline-offset: 3px;
}
.inline-action:focus-visible {
  outline: 2px solid var(--st-accent);
  outline-offset: 2px;
  border-radius: 4px;
}
.inline-insight {
  margin-top: 12px;
  padding: 16px 18px;
  border-radius: 12px;
  border: 1px solid var(--st-line);
  background: var(--st-card);
  display: grid;
  gap: 12px;
}
.insight-block h4 {
  margin: 0 0 4px;
  font-size: 12.5px;
  font-weight: 700;
  color: var(--st-muted);
}
.insight-block p,
.insight-signal {
  margin: 0;
  color: var(--st-ink);
  font-size: 13.5px;
  line-height: 1.65;
  white-space: pre-line;
}
.insight-block ul {
  margin: 0;
  padding-left: 18px;
  color: var(--st-ink);
  font-size: 13.5px;
  line-height: 1.65;
}
.insight-footer {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px 16px;
  padding-top: 10px;
  border-top: 1px solid var(--st-line);
}
.insight-link {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  color: var(--st-link);
  font-size: 13px;
  font-weight: 650;
  text-decoration: none;
}
.insight-link:hover {
  text-decoration: underline;
  text-underline-offset: 3px;
}
.metrics {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: 5px;
  flex-shrink: 0;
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
.stars-unit {
  color: var(--st-muted);
  font-size: 11.5px;
  line-height: 1.3;
  white-space: nowrap;
}
.state {
  padding: 28px 0;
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
@media (max-width: 620px) {
  .section-head {
    margin-top: 16px;
  }
  .head-title {
    gap: 6px 8px;
  }
  .daily-filter-bar {
    flex-direction: column;
    align-items: stretch;
    gap: 8px;
  }
  .daily-selects {
    display: grid;
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: 8px;
    width: 100%;
  }
  .filter-select {
    width: 100%;
    min-height: 38px;
  }
  .quick-filters {
    width: 100%;
  }
  .filter-pill {
    min-height: 36px;
    padding: 0 11px;
    font-size: 12px;
  }
  .entry {
    grid-template-columns: 26px minmax(0, 1fr) auto;
    gap: 8px;
    margin-inline: -6px;
    padding: 14px 6px;
  }
  .rank {
    font-size: 17px;
  }
  .summary {
    display: contents;
  }
  .title-line {
    grid-column: 2 / -1;
    gap: 5px 8px;
  }
  .excerpt {
    grid-column: 2 / -1;
    margin: 0;
  }
  .meta-tags {
    grid-column: 2;
    align-self: center;
    margin: 0;
  }
  .inline-insight {
    grid-column: 2 / -1;
  }
  .metrics {
    grid-column: 3;
    align-self: center;
    gap: 3px;
  }
  .stars {
    font-size: 12px;
    padding: 4px 8px;
  }
  .stars-unit {
    font-size: 11px;
  }
}
</style>
