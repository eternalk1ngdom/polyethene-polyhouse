<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { ElIcon } from 'element-plus'
import { Search, StarFilled, TopRight } from '@element-plus/icons-vue'
import {
  searchTrendArchive,
  type TrendArchiveSearchResult,
  type TrendArchiveSort,
} from '../../api/trend'
import { splitHighlightSegments, type HighlightSegment } from '../../core/trendHighlight'
import { useServiceWakeReadyEpoch } from '../../stores/useServiceWakeStore'
import { languageColor } from './languageColors'
import {
  categoryLabel,
  categoryPillStyle,
  risingStarDetail,
  shortTrendDate,
  trendCategoryKeys,
  trendNumber,
} from './presentation'

export interface ArchiveQueryPatch {
  q?: string
  cat?: string
  lang?: string
  risingOnly?: boolean
  sort?: TrendArchiveSort
  page?: number
}

interface Props {
  /** 搜索关键词（路由同步）。 */
  q: string
  /** 选中技术赛道代号，空串表示全部。 */
  cat: string
  /** 选中编程语言，空串表示全部。 */
  lang: string
  /** 是否仅看早期潜力新星。 */
  risingOnly: boolean
  /** 排序白名单代号。 */
  sort: TrendArchiveSort
  /** 当前页码（从 1 开始）。 */
  page: number
  /** 为资料库项目生成直达最近一期站内中文精读页的链接。 */
  resolveProjectHref: (fullName: string, latestDate: string) => string
}

interface Emits {
  updateQuery: [patch: ArchiveQueryPatch]
  openProject: [event: MouseEvent, fullName: string, latestDate: string]
}

const PAGE_SIZE = 12
const DEBOUNCE_MS = 280
const skeletonRows = [1, 2, 3, 4, 5] as const
const skeletonBodyBars = ['sk-title', 'sk-desc', 'sk-meta'] as const

const sortLabels: Record<TrendArchiveSort, string> = {
  latest: '最近上榜',
  days: '上榜天数最多',
  peak_stars: '单日峰值涨星',
  total_stars: '总星标最高',
}

const props = defineProps<Props>()
const emit = defineEmits<Emits>()

const searchInputRef = ref<HTMLInputElement | null>(null)
const draftQ = ref(props.q)
const result = ref<TrendArchiveSearchResult | null>(null)
const loading = ref(false)
const error = ref('')

let activeController: AbortController | null = null
let requestSeq = 0
let debounceTimer: ReturnType<typeof setTimeout> | null = null

function clearDebounce() {
  if (debounceTimer !== null) {
    clearTimeout(debounceTimer)
    debounceTimer = null
  }
}

watch(
  () => props.q,
  (nextQ) => {
    if (nextQ !== draftQ.value) draftQ.value = nextQ
  },
)

function handleSearchInput(event: Event) {
  const next = (event.target as HTMLInputElement).value
  draftQ.value = next
  clearDebounce()
  debounceTimer = setTimeout(() => {
    debounceTimer = null
    if (draftQ.value.trim() !== props.q.trim()) {
      emit('updateQuery', { q: draftQ.value.trim(), page: 1 })
    }
  }, DEBOUNCE_MS)
}

function submitSearchNow() {
  clearDebounce()
  const trimmed = draftQ.value.trim()
  if (trimmed !== props.q.trim()) {
    emit('updateQuery', { q: trimmed, page: 1 })
  } else {
    void loadArchive()
  }
}

function clearSearchInput() {
  clearDebounce()
  draftQ.value = ''
  if (props.q) {
    emit('updateQuery', { q: '', page: 1 })
  }
}

function resetAllFilters() {
  clearDebounce()
  draftQ.value = ''
  emit('updateQuery', { q: '', cat: '', lang: '', risingOnly: false, page: 1 })
}

async function loadArchive() {
  activeController?.abort()
  const controller = new AbortController()
  activeController = controller
  const seq = ++requestSeq

  loading.value = true
  error.value = ''
  try {
    const data = await searchTrendArchive(
      {
        q: props.q,
        cat: props.cat,
        lang: props.lang,
        risingOnly: props.risingOnly,
        sort: props.sort,
        page: props.page,
        size: PAGE_SIZE,
      },
      controller.signal,
    )
    if (seq !== requestSeq) return
    result.value = data
  } catch (err) {
    if (controller.signal.aborted || seq !== requestSeq) return
    error.value = err instanceof Error ? err.message : '开源资料库暂时不可用，请稍后重试'
  } finally {
    if (seq === requestSeq) {
      loading.value = false
    }
  }
}

watch(
  [
    () => props.q,
    () => props.cat,
    () => props.lang,
    () => props.risingOnly,
    () => props.sort,
    () => props.page,
  ],
  () => {
    void loadArchive()
  },
  { immediate: true },
)

const wakeReadyEpoch = useServiceWakeReadyEpoch()
// 云端后端冷启动唤醒就绪后，若资料库当前卡在可恢复错误态，自动静默重查一次，无需用户手动点重试。
watch(wakeReadyEpoch, (epoch, previous) => {
  if (!epoch || epoch === previous) return
  if (error.value && !loading.value) {
    void loadArchive()
  }
})

let focusRafId: number | null = null

/** 按 / 快速聚焦资料库搜索框（当焦点不在输入/选择框且无修饰键时生效）；延后一帧聚焦避免当前按键字符穿透写入输入框。 */
function onGlobalKeydown(event: KeyboardEvent) {
  if (event.key !== '/' || event.ctrlKey || event.metaKey || event.altKey) return
  const target = event.target as HTMLElement | null
  const tag = target?.tagName
  if (tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT' || target?.isContentEditable) {
    return
  }
  const input = searchInputRef.value
  if (!input) return
  event.preventDefault()
  const focusInput = () => {
    focusRafId = null
    input.focus()
    if (typeof input.select === 'function') input.select()
  }
  if (typeof requestAnimationFrame === 'function') {
    if (focusRafId !== null) cancelAnimationFrame(focusRafId)
    focusRafId = requestAnimationFrame(focusInput)
  } else {
    focusInput()
  }
}

onMounted(() => {
  if (typeof window !== 'undefined') {
    window.addEventListener('keydown', onGlobalKeydown)
  }
})

onBeforeUnmount(() => {
  clearDebounce()
  activeController?.abort()
  if (focusRafId !== null && typeof cancelAnimationFrame === 'function') {
    cancelAnimationFrame(focusRafId)
    focusRafId = null
  }
  if (typeof window !== 'undefined') {
    window.removeEventListener('keydown', onGlobalKeydown)
  }
})

const hasActiveFilter = computed(() =>
  Boolean(props.q.trim() || props.cat || props.lang || props.risingOnly),
)

const categoryPills = computed(() => {
  const counts = new Map<string, number>()
  for (const c of result.value?.categories ?? []) {
    counts.set(c.category, c.count)
  }
  return trendCategoryKeys
    .map((key) => ({ key, label: categoryLabel(key), count: counts.get(key) ?? 0 }))
    .filter((item) => item.count > 0 || item.key === props.cat)
})

const recommendedCategories = computed(() =>
  (result.value?.categories ?? [])
    .filter((item) => item.count > 0 && item.category !== props.cat)
    .slice(0, 4)
    .map((item) => ({ key: item.category, label: categoryLabel(item.category), count: item.count })),
)

const totalPages = computed(() => {
  if (!result.value || result.value.matchedTotal <= 0) return 1
  return Math.max(1, Math.ceil(result.value.matchedTotal / result.value.size))
})

function itemIndex(idx: number): number {
  const currentPage = result.value?.page ?? props.page
  const size = result.value?.size ?? PAGE_SIZE
  return (currentPage - 1) * size + idx + 1
}

function selectLanguage(event: Event) {
  emit('updateQuery', { lang: (event.target as HTMLSelectElement).value, page: 1 })
}

function selectSort(event: Event) {
  emit('updateQuery', { sort: (event.target as HTMLSelectElement).value as TrendArchiveSort, page: 1 })
}

function repoOwner(fullName: string): string {
  const slash = fullName.indexOf('/')
  return slash >= 0 ? fullName.slice(0, slash + 1) : ''
}

function repoName(fullName: string): string {
  const slash = fullName.indexOf('/')
  return slash >= 0 ? fullName.slice(slash + 1) : fullName
}

function highlightText(text: string): HighlightSegment[] {
  return splitHighlightSegments(text, props.q)
}
</script>

<template>
  <section class="archive-view" aria-label="全站开源资料库">
    <div class="archive-workbench">
      <form class="search-row" role="search" @submit.prevent="submitSearchNow">
        <span class="search-icon" aria-hidden="true">
          <ElIcon><Search /></ElIcon>
        </span>
        <input
          id="archive-search-input"
          ref="searchInputRef"
          class="search-input"
          type="search"
          maxlength="64"
          :value="draftQ"
          placeholder="搜索仓库名、中文简介或关键词"
          aria-label="搜索全站开源资料库"
          @input="handleSearchInput"
        />
        <kbd v-if="!draftQ" class="search-kbd" aria-hidden="true">/</kbd>
        <button
          v-if="draftQ"
          type="button"
          class="clear-input-btn"
          @click="clearSearchInput"
        >
          清空
        </button>
      </form>

      <div class="filter-layer">
        <div class="cat-pills" role="group" aria-label="按技术赛道筛选">
          <button
            type="button"
            class="cat-chip"
            :class="{ active: !cat }"
            :aria-pressed="!cat"
            @click="emit('updateQuery', { cat: '', page: 1 })"
          >
            全部赛道
          </button>
          <button
            v-for="item in categoryPills"
            :key="item.key"
            type="button"
            class="cat-chip"
            :class="{ active: cat === item.key }"
            :aria-pressed="cat === item.key"
            @click="emit('updateQuery', { cat: cat === item.key ? '' : item.key, page: 1 })"
          >
            {{ item.label }}<span class="chip-count">{{ item.count }}</span>
          </button>
        </div>

        <div class="sub-controls">
          <select
            id="archive-language"
            class="compact-select"
            aria-label="按编程语言筛选"
            :value="lang"
            @change="selectLanguage"
          >
            <option value="">全部语言</option>
            <option
              v-if="lang && !(result?.languages ?? []).some((item) => item.language === lang)"
              :value="lang"
            >
              {{ lang }} · 0
            </option>
            <option
              v-for="item in result?.languages ?? []"
              :key="item.language"
              :value="item.language"
            >
              {{ item.language }} · {{ item.count }}
            </option>
          </select>

          <select
            id="archive-sort"
            class="compact-select"
            aria-label="排序方式"
            :value="sort"
            @change="selectSort"
          >
            <option v-for="(label, key) in sortLabels" :key="key" :value="key">
              排序 · {{ label }}
            </option>
          </select>

          <button
            type="button"
            class="rising-filter-btn"
            :class="{ active: risingOnly }"
            :aria-pressed="risingOnly"
            @click="emit('updateQuery', { risingOnly: !risingOnly, page: 1 })"
          >
            ✦ 仅看潜力新星
          </button>

          <button
            v-if="hasActiveFilter"
            type="button"
            class="reset-link-btn"
            @click="resetAllFilters"
          >
            重置筛选
          </button>
        </div>
      </div>
    </div>

    <div v-if="loading && !result" class="archive-skeleton" role="status" aria-busy="true">
      <p class="skeleton-sr">正在检索全站开源资料库…</p>
      <div v-for="idx in skeletonRows" :key="idx" class="sk-row" aria-hidden="true">
        <span class="sk-line sk-idx" />
        <div class="sk-body">
          <span v-for="bar in skeletonBodyBars" :key="bar" class="sk-line" :class="bar" />
        </div>
        <span class="sk-line sk-badge" />
      </div>
    </div>

    <div v-else-if="error && !result" class="state-box" role="alert">
      <p>{{ error }}</p>
      <button type="button" class="action-btn" @click="loadArchive">重新检索</button>
    </div>

    <div v-else-if="result?.status === 'INDEX_UNAVAILABLE'" class="state-box" role="status">
      <p>全站开源资料库索引待初始化，开源日刊与七日风向可正常阅读。</p>
    </div>

    <template v-else-if="result">
      <div class="result-summary" role="status">
        <span>
          共收录 <strong>{{ trendNumber(result.catalogTotal) }}</strong> 个去重开源项目
          <template v-if="hasActiveFilter">
            · 当前命中 <strong>{{ trendNumber(result.matchedTotal) }}</strong> 个
          </template>
          <template v-if="result.latestDate">（数据截至 {{ result.latestDate }}）</template>
        </span>
        <span v-if="loading" class="loading-hint">更新中…</span>
      </div>

      <div v-if="!result.items.length" class="empty-box" role="status">
        <p class="empty-title">没有找到符合当前条件的开源项目。</p>
        <div class="empty-actions">
          <button
            v-if="hasActiveFilter"
            type="button"
            class="action-btn is-primary"
            @click="resetAllFilters"
          >
            清空全部筛选
          </button>
          <div v-if="recommendedCategories.length" class="recommend-group">
            <span class="recommend-label">看看热门赛道：</span>
            <button
              v-for="rec in recommendedCategories"
              :key="rec.key"
              type="button"
              class="cat-chip"
              @click="emit('updateQuery', { q: '', cat: rec.key, lang: '', risingOnly: false, page: 1 })"
            >
              {{ rec.label }}<span class="chip-count">{{ rec.count }}</span>
            </button>
          </div>
        </div>
      </div>

      <template v-else>
        <div class="archive-list">
          <article
            v-for="(item, idx) in result.items"
            :key="item.fullName"
            class="archive-row"
          >
            <span class="row-index" aria-hidden="true">{{
              String(itemIndex(idx)).padStart(2, '0')
            }}</span>
            <div class="row-body">
              <div class="row-title-line">
                <h3>
                  <a
                    :id="'archive-' + item.fullName"
                    class="repo-link"
                    :href="resolveProjectHref(item.fullName, item.latestPeriodDate)"
                    @click="emit('openProject', $event, item.fullName, item.latestPeriodDate)"
                    ><span class="org"
                      ><template
                        v-for="(seg, sIdx) in highlightText(repoOwner(item.fullName))"
                        :key="`o-${sIdx}`"
                        ><mark v-if="seg.hit" class="kw-hit">{{ seg.text }}</mark
                        ><template v-else>{{ seg.text }}</template></template
                      ></span
                    ><wbr /><template
                      v-for="(seg, sIdx) in highlightText(repoName(item.fullName))"
                      :key="`r-${sIdx}`"
                      ><mark v-if="seg.hit" class="kw-hit">{{ seg.text }}</mark
                      ><template v-else>{{ seg.text }}</template></template
                    ></a
                  >
                </h3>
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
                <span
                  v-if="item.latestCategory"
                  class="cat-pill"
                  :style="categoryPillStyle(item.latestCategory)"
                  >{{ categoryLabel(item.latestCategory) }}</span
                >
                <span v-if="item.primaryLanguage" class="lang-inline">
                  <span
                    class="lang-dot"
                    :style="{ backgroundColor: languageColor(item.primaryLanguage) }"
                    aria-hidden="true"
                  />
                  {{ item.primaryLanguage }}
                </span>
                <span
                  v-if="item.risingStar"
                  class="rising-pill"
                  :title="risingStarDetail(item.latestTotalStars, item.peakStarsAdded)"
                  :aria-label="risingStarDetail(item.latestTotalStars, item.peakStarsAdded)"
                  >✦ 潜力新星</span
                >
              </div>

              <p v-if="item.latestDefinition || item.description" class="row-summary">
                <template
                  v-for="(seg, sIdx) in highlightText(
                    item.latestDefinition ?? item.description ?? '',
                  )"
                  :key="`d-${sIdx}`"
                  ><mark v-if="seg.hit" class="kw-hit">{{ seg.text }}</mark
                  ><template v-else>{{ seg.text }}</template></template
                >
              </p>

              <p class="row-meta">
                <span>累计上榜 {{ item.effectiveDays }} 个有效日</span>
                <span>最高第 {{ item.bestRank }} 名</span>
                <span>最近现身 {{ shortTrendDate(item.latestPeriodDate) }}</span>
                <span v-if="item.latestTotalStars !== null">
                  总星 {{ trendNumber(item.latestTotalStars) }}
                </span>
              </p>
            </div>

            <div class="row-metric">
              <span
                class="stars-badge"
                role="img"
                :aria-label="`历史单日峰值新增星标：${trendNumber(item.peakStarsAdded)}`"
              >
                <ElIcon aria-hidden="true"><StarFilled /></ElIcon>
                {{ item.peakStarsAdded === null ? '—' : '+' + trendNumber(item.peakStarsAdded) }}
              </span>
              <span class="metric-caption">单日峰值</span>
            </div>
          </article>
        </div>

        <nav v-if="totalPages > 1" class="pager" aria-label="资料库分页">
          <button
            type="button"
            class="pager-btn"
            :disabled="result.page <= 1"
            @click="emit('updateQuery', { page: result.page - 1 })"
          >
            上一页
          </button>
          <span class="pager-info">第 {{ result.page }} / {{ totalPages }} 页</span>
          <button
            type="button"
            class="pager-btn"
            :disabled="!result.hasMore"
            @click="emit('updateQuery', { page: result.page + 1 })"
          >
            下一页
          </button>
        </nav>
      </template>
    </template>
  </section>
</template>

<style scoped>
.archive-view {
  margin-top: 20px;
  color: var(--st-ink);
}
.archive-workbench {
  border: 1px solid var(--st-line);
  border-radius: 14px;
  background: var(--st-card-soft);
  padding: 14px 16px;
}
.search-row {
  display: flex;
  align-items: center;
  gap: 8px;
  min-height: 42px;
  padding: 0 12px;
  border: 1px solid var(--st-line-strong);
  border-radius: 10px;
  background: var(--st-card);
  transition: border-color 0.14s ease;
}
.search-row:focus-within {
  border-color: var(--st-accent);
  box-shadow: inset 0 0 0 1px var(--st-accent);
}
.search-icon {
  display: inline-flex;
  color: var(--st-muted);
  flex: none;
}
.search-input {
  flex: 1 1 auto;
  min-width: 0;
  height: 38px;
  border: 0;
  background: transparent;
  color: var(--st-ink-deep);
  font-family: inherit;
  font-size: 14px;
}
/* 隐藏浏览器原生搜索清除叉，避免与右侧语义化「清空」按钮叠出双叉。 */
.search-input::-webkit-search-cancel-button {
  -webkit-appearance: none;
  appearance: none;
}
.search-input::placeholder {
  color: var(--st-muted);
}
.search-input:focus {
  outline: none;
}
.search-kbd {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 22px;
  height: 22px;
  padding: 0 5px;
  border: 1px solid var(--st-line-strong);
  border-radius: 5px;
  background: var(--st-card-soft);
  color: var(--st-muted);
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  font-size: 11px;
  font-weight: 600;
  line-height: 1;
  flex: none;
  pointer-events: none;
}
.clear-input-btn {
  min-height: 28px;
  padding: 0 10px;
  border: 1px solid var(--st-line);
  border-radius: 7px;
  background: var(--st-card-soft);
  color: var(--st-muted);
  font-family: inherit;
  font-size: 12px;
  font-weight: 600;
  white-space: nowrap;
  flex: none;
  cursor: pointer;
}
.clear-input-btn:hover {
  background: var(--st-card-hover);
  color: var(--st-ink);
}
.clear-input-btn:active,
.clear-input-btn:focus-visible {
  outline: none;
  border-color: var(--st-accent);
}
.filter-layer {
  margin-top: 12px;
  padding-top: 12px;
  border-top: 1px dashed var(--st-line);
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.cat-pills {
  display: flex;
  flex-wrap: wrap;
  gap: 7px 8px;
}
.cat-chip {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  min-height: 32px;
  padding: 0 11px;
  border: 1px solid var(--st-line);
  border-radius: 999px;
  background: var(--st-card);
  color: var(--st-ink);
  font-family: inherit;
  font-size: 12.5px;
  font-weight: 600;
  white-space: nowrap;
  flex: none;
  cursor: pointer;
  transition:
    background-color 0.14s ease,
    border-color 0.14s ease;
}
.cat-chip:hover {
  background: var(--st-card-hover);
  border-color: var(--st-line-strong);
}
.cat-chip:active {
  border-color: var(--st-accent);
}
.cat-chip:focus-visible {
  outline: none;
  border-color: var(--st-accent);
  box-shadow: inset 0 0 0 1px var(--st-accent);
}
.cat-chip.active {
  background: var(--st-accent-solid);
  border-color: var(--st-accent-solid);
  color: var(--st-on-accent);
}
.cat-chip.active:hover {
  background: var(--st-accent-solid-hover);
  border-color: var(--st-accent-solid-hover);
  color: var(--st-on-accent);
}
.cat-chip.active .chip-count {
  color: var(--st-on-accent);
  opacity: 0.85;
}
.chip-count {
  font-size: 11px;
  color: var(--st-muted);
  font-variant-numeric: tabular-nums;
}
.sub-controls {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px 10px;
}
.compact-select {
  min-height: 36px;
  min-width: 0;
  max-width: 100%;
  padding: 4px 10px;
  border: 1px solid var(--st-line-strong);
  border-radius: 9px;
  background-color: var(--st-card);
  color: var(--st-ink);
  color-scheme: light dark;
  font-family: inherit;
  font-size: 13px;
  font-weight: 550;
  cursor: pointer;
  transition:
    background-color 0.14s ease,
    border-color 0.14s ease;
}
.compact-select:hover {
  background-color: var(--st-card-hover);
}
.compact-select:focus-visible {
  outline: none;
  border-color: var(--st-accent);
  box-shadow: inset 0 0 0 1px var(--st-accent);
}
.rising-filter-btn {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  min-height: 36px;
  padding: 0 12px;
  border: 1px solid var(--st-line-strong);
  border-radius: 9px;
  background: var(--st-card);
  color: var(--st-ink);
  font-family: inherit;
  font-size: 13px;
  font-weight: 600;
  white-space: nowrap;
  flex: none;
  cursor: pointer;
  transition:
    background-color 0.14s ease,
    border-color 0.14s ease;
}
.rising-filter-btn:hover {
  background: var(--st-card-hover);
}
.rising-filter-btn:active {
  border-color: var(--st-accent);
}
.rising-filter-btn:focus-visible {
  outline: none;
  border-color: var(--st-accent);
  box-shadow: inset 0 0 0 1px var(--st-accent);
}
.rising-filter-btn.active {
  background: var(--st-warn-bg);
  border-color: var(--st-warn-ink);
  color: var(--st-warn-ink);
}
.reset-link-btn {
  min-height: 34px;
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
.reset-link-btn:hover {
  background: var(--st-card-hover);
}
.reset-link-btn:focus-visible {
  outline: none;
  border-color: var(--st-accent);
}
.result-summary {
  margin: 16px 2px 10px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  font-size: 12.5px;
  color: var(--st-muted);
  font-variant-numeric: tabular-nums;
}
.result-summary strong {
  color: var(--st-ink-deep);
  font-weight: 650;
}
.loading-hint {
  color: var(--st-link);
}
.state-box,
.empty-box {
  margin-top: 18px;
  padding: 28px 20px;
  border: 1px solid var(--st-line);
  border-radius: 14px;
  background: var(--st-card);
  color: var(--st-muted);
  font-size: 14px;
}
.archive-skeleton {
  margin-top: 18px;
  border: 1px solid var(--st-line);
  border-radius: 14px;
  background: var(--st-card);
  padding: 4px 20px;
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
.sk-row {
  display: grid;
  grid-template-columns: 34px minmax(0, 1fr) auto;
  align-items: start;
  gap: 14px;
  padding: 16px 0;
  border-bottom: 1px solid var(--st-line);
}
.sk-row:last-child {
  border-bottom: 0;
}
.sk-body {
  display: flex;
  flex-direction: column;
  gap: 8px;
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
  animation: archive-shimmer 1.35s ease-in-out infinite;
}
.sk-idx {
  width: 24px;
  height: 22px;
}
.sk-title {
  width: 44%;
  height: 20px;
}
.sk-desc {
  width: 86%;
  height: 14px;
}
.sk-meta {
  width: 58%;
  height: 12px;
}
.sk-badge {
  width: 68px;
  height: 28px;
  border-radius: 8px;
}
@keyframes archive-shimmer {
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
.empty-title {
  margin: 0 0 14px;
  color: var(--st-ink);
  font-weight: 600;
}
.empty-actions {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 12px;
}
.recommend-group {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}
.recommend-label {
  font-size: 12.5px;
  color: var(--st-muted);
}
.action-btn {
  min-height: 38px;
  padding: 0 16px;
  border: 1px solid var(--st-line-strong);
  border-radius: 9px;
  background: var(--st-card-soft);
  color: var(--st-ink);
  font-family: inherit;
  font-size: 13px;
  font-weight: 600;
  cursor: pointer;
}
.action-btn.is-primary {
  background: var(--st-accent-solid);
  border-color: var(--st-accent-solid);
  color: var(--st-on-accent);
}
.action-btn:hover {
  filter: brightness(0.95);
}
.archive-list {
  border: 1px solid var(--st-line);
  border-radius: 14px;
  background: var(--st-card);
  padding: 2px 20px;
}
.archive-row {
  position: relative;
  display: grid;
  grid-template-columns: 34px minmax(0, 1fr) auto;
  align-items: start;
  gap: 14px;
  margin-inline: -12px;
  padding: 16px 12px;
  border-radius: 10px;
  border-bottom: 1px solid var(--st-line);
  transition: background-color 0.14s ease;
}
.archive-row:hover {
  background: var(--st-card-soft);
}
.archive-row:last-child {
  border-bottom: 0;
}
.row-index {
  color: var(--st-muted);
  font:
    italic 18px/1.5 Georgia,
    serif;
  font-variant-numeric: tabular-nums;
}
.row-body {
  min-width: 0;
  overflow-wrap: anywhere;
}
.row-title-line {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px 9px;
}
.row-title-line h3 {
  margin: 0;
  font-size: clamp(16.5px, 2vw, 19.5px);
  font-weight: 650;
  line-height: 1.35;
  letter-spacing: -0.02em;
}
.repo-link {
  color: var(--st-ink-deep);
  text-decoration: none;
}
/* Stretched-link 扩展点击热区至整行，GitHub 外链图标单独置顶（z-index: 2）互不干扰。 */
.repo-link::after {
  content: '';
  position: absolute;
  inset: 0;
  border-radius: 10px;
}
.repo-link:hover,
.repo-link:focus-visible {
  text-decoration: underline;
  text-underline-offset: 4px;
  color: var(--st-accent);
}
.repo-link:focus-visible {
  outline: none;
}
.repo-link:focus-visible::after {
  box-shadow: inset 0 0 0 2px var(--st-accent);
}
.kw-hit {
  background: var(--st-star-bg);
  color: var(--st-star-ink);
  padding: 0 2px;
  border-radius: 3px;
  font-weight: 650;
}
.org {
  color: var(--st-muted);
  font-weight: 450;
}
.inline-ext-btn {
  position: relative;
  z-index: 2;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 30px;
  height: 30px;
  border-radius: 7px;
  color: var(--st-muted);
  flex: none;
  transition:
    background-color 0.14s ease,
    color 0.14s ease;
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
.cat-pill,
.rising-pill {
  display: inline-flex;
  align-items: center;
  font-size: 11.5px;
  font-weight: 600;
  padding: 2px 8px;
  border-radius: 999px;
  white-space: nowrap;
  flex: none;
}
.rising-pill {
  background: var(--st-warn-bg);
  color: var(--st-warn-ink);
  border: 1px solid var(--st-line);
}
.lang-inline {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: 12px;
  color: var(--st-muted);
  white-space: nowrap;
}
.lang-dot {
  width: 7.5px;
  height: 7.5px;
  border-radius: 50%;
  flex: none;
}
.row-summary {
  margin: 6px 0 0;
  font-size: 13.5px;
  line-height: 1.58;
  color: var(--st-muted);
  display: -webkit-box;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 2;
  overflow: hidden;
}
.row-meta {
  margin: 7px 0 0;
  display: flex;
  flex-wrap: wrap;
  gap: 4px 12px;
  font-size: 12px;
  color: var(--st-muted);
  font-variant-numeric: tabular-nums;
}
.row-metric {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: 3px;
  flex: none;
}
.stars-badge {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 4px 9px;
  border-radius: 8px;
  background: var(--st-star-bg);
  color: var(--st-star-ink);
  font-size: 13.5px;
  font-weight: 700;
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}
.metric-caption {
  font-size: 11px;
  color: var(--st-muted);
}
.pager {
  margin-top: 18px;
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 14px;
}
.pager-btn {
  min-height: 40px;
  padding: 0 16px;
  border: 1px solid var(--st-line-strong);
  border-radius: 10px;
  background: var(--st-card);
  color: var(--st-ink);
  font-family: inherit;
  font-size: 13px;
  font-weight: 600;
  cursor: pointer;
}
.pager-btn:hover:not(:disabled) {
  background: var(--st-card-hover);
}
.pager-btn:active:not(:disabled) {
  border-color: var(--st-accent);
}
.pager-btn:focus-visible {
  outline: none;
  border-color: var(--st-accent);
  box-shadow: inset 0 0 0 1px var(--st-accent);
}
.pager-btn:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}
.pager-info {
  font-size: 13px;
  color: var(--st-muted);
  font-variant-numeric: tabular-nums;
}
@media (max-width: 620px) {
  .archive-workbench {
    padding: 12px;
  }
  .search-kbd {
    display: none;
  }
  .cat-chip {
    min-height: 36px;
  }
  .sub-controls {
    display: grid;
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: 8px;
  }
  .compact-select {
    width: 100%;
  }
  .rising-filter-btn {
    grid-column: 1 / -1;
    justify-content: center;
  }
  .archive-list {
    padding: 2px 14px;
  }
  .archive-row {
    grid-template-columns: 24px minmax(0, 1fr) auto;
    gap: 8px;
    margin-inline: -8px;
    padding: 14px 8px;
  }
  .inline-ext-btn {
    width: 36px;
    height: 36px;
  }
  .row-body {
    display: contents;
  }
  .row-title-line {
    grid-column: 2 / -1;
  }
  .row-summary {
    grid-column: 2 / -1;
    margin: 0;
  }
  .row-meta {
    grid-column: 2;
    margin: 0;
    align-self: center;
  }
  .row-metric {
    grid-column: 3;
    align-self: center;
  }
  .stars-badge {
    font-size: 12px;
    padding: 3px 7px;
  }
}
</style>
