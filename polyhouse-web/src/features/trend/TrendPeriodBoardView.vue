<script setup lang="ts">
import { computed, onScopeDispose, ref, watch } from 'vue'
import { ElButton, ElIcon } from 'element-plus'
import { ArrowDown, ArrowUp, StarFilled, TopRight } from '@element-plus/icons-vue'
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
import { categoryLabel, categoryPillStyle, trendNumber, trendTime } from './presentation'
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
const wakeEpoch = useServiceWakeReadyEpoch()
let controller: AbortController | null = null
let requestSeq = 0
let lastFailedWasRateLimit = false

const boardTitle = computed(() =>
  props.boardType === 'WEEKLY' ? 'GitHub 官方周榜' : 'GitHub 官方月榜',
)
const unitText = computed(() => (props.boardType === 'WEEKLY' ? '本周新增' : '本月新增'))
const defaultSourceUrl = computed(() =>
  props.boardType === 'WEEKLY'
    ? 'https://github.com/trending?since=weekly'
    : 'https://github.com/trending?since=monthly',
)
const periodReadable = computed(() =>
  formatPeriodBoardLabel(props.boardType, board.value?.periodKey ?? (props.periodKey || null)),
)

const sourceSummaryText = computed(() => {
  const current = board.value
  if (!current || current.status !== 'READY') return ''
  const parts: string[] = [boardTitle.value]
  parts.push(`复用站内解读 ${current.reusedInsightCount} 篇`)
  if (current.freshInsightCount > 0) {
    parts.push(`新补解读 ${current.freshInsightCount} 篇`)
  }
  parts.push(`慢热新面孔 ${current.newFaceCount} 个`)
  return parts.join(' · ')
})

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
      errorMessage.value = '暂时无法读取官方周期榜，请稍后重试。'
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
        <span v-if="board?.status === 'READY'" class="period-badge">{{ periodReadable }}</span>
      </div>
      <p v-if="board?.status === 'READY'" class="meta">
        <span>{{ sourceSummaryText }}</span>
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
      <h3>官方{{ boardType === 'WEEKLY' ? '周榜' : '月榜' }}尚未启用</h3>
      <p>当前环境尚未完成官方周期榜数据表初始化，开源日刊与趋势风向不受影响。</p>
    </div>

    <div v-else-if="board?.status === 'EMPTY'" class="state" role="status">
      <h3>暂无已归档的官方{{ boardType === 'WEEKLY' ? '周榜' : '月榜' }}</h3>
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
      <div class="columns">
        <span>排名 ／ 项目（共 {{ board.items.length }} 项）</span>
        <span>{{ unitText }}</span>
      </div>

      <article
        v-for="item in board.items"
        :key="`${item.rankNum}-${item.fullName}`"
        class="entry"
        :class="{ 'entry--brief': item.insightStatus === 'BRIEF_ONLY' }"
      >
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
                <ElIcon class="ext-icon" aria-hidden="true"><TopRight /></ElIcon>
              </a>
            </h3>

            <span v-if="!item.seenInDailyArchive" class="tag tag--slowburn">慢热新面孔</span>
            <span v-if="item.insightStatus === 'BRIEF_ONLY'" class="tag tag--brief">原榜简览</span>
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

            <button
              v-if="item.insight"
              type="button"
              class="inline-expand-btn"
              :aria-expanded="isExpanded(item.fullName)"
              @click="toggleInlineInsight(item.fullName)"
            >
              <span>{{ isExpanded(item.fullName) ? '收起精读' : '展开中文精读' }}</span>
              <ElIcon aria-hidden="true">
                <ArrowUp v-if="isExpanded(item.fullName)" />
                <ArrowDown v-else />
              </ElIcon>
            </button>

            <a
              v-if="item.insight && item.latestDailyPeriod"
              class="daily-jump-link"
              :href="resolveDailyHref(item.fullName, item.latestDailyPeriod)"
              @click="emit('openDailyProject', $event, item.fullName, item.latestDailyPeriod)"
            >
              站内精读页
            </a>

            <a
              class="github-inline-link"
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
          </div>
        </div>

        <div class="metrics">
          <span
            class="stars"
            role="img"
            :aria-label="`${unitText}星标：${trendNumber(item.starsAdded)}`"
          >
            <ElIcon aria-hidden="true"><StarFilled /></ElIcon>
            {{ item.starsAdded === null ? '—' : '+' + trendNumber(item.starsAdded) }}
          </span>
          <span class="stars-unit">{{ boardType === 'WEEKLY' ? '本周' : '本月' }}</span>
        </div>
      </article>
    </template>
  </section>
</template>

<style scoped>
.period-board {
  min-width: 0;
}
.section-head {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  justify-content: space-between;
  gap: 8px 18px;
  padding: 16px 0 12px;
  border-bottom: 1px solid var(--st-line);
}
.head-title {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px 10px;
}
.head-title h2 {
  margin: 0;
  color: var(--st-ink-deep);
  font-size: 20px;
  font-weight: 700;
  letter-spacing: -0.02em;
}
.period-badge {
  display: inline-flex;
  align-items: center;
  padding: 2px 9px;
  border-radius: 999px;
  border: 1px solid var(--st-line-strong);
  background: var(--st-card-soft);
  color: var(--st-ink);
  font-size: 12px;
  font-weight: 600;
}
.meta {
  margin: 0;
  display: flex;
  flex-wrap: wrap;
  gap: 6px 14px;
  color: var(--st-muted);
  font-size: 13px;
}
.utility {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  color: var(--st-link);
  font-size: 13.5px;
  font-weight: 600;
  text-decoration: none;
}
.utility:hover {
  text-decoration: underline;
  text-underline-offset: 3px;
}
.columns {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 12px;
  padding: 12px 0 8px;
  border-bottom: 1px solid var(--st-line);
  color: var(--st-muted);
  font-size: 12px;
  letter-spacing: 0.02em;
}
.entry {
  display: grid;
  grid-template-columns: 42px minmax(0, 1fr) auto;
  align-items: start;
  gap: 16px;
  margin-inline: -10px;
  padding: 16px 10px;
  border-radius: 10px;
  border-bottom: 1px solid var(--st-line);
  transition: background-color 0.14s ease;
}
.entry:hover {
  background: var(--st-card-soft);
}
.entry--brief {
  padding-block: 14px;
}
.rank {
  color: var(--st-muted);
  font:
    italic 21px/1.4 Georgia,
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
  font-size: clamp(17px, 2.2vw, 22px);
  line-height: 1.32;
  letter-spacing: -0.03em;
}
.org {
  color: var(--st-muted);
  font-weight: 450;
}
.repo-link,
.repo-toggle-btn {
  display: inline-flex;
  flex-wrap: wrap;
  align-items: baseline;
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
.repo-toggle-btn:hover {
  color: var(--st-link);
}
.repo-link:focus-visible,
.repo-toggle-btn:focus-visible {
  outline: 2px solid var(--st-link);
  outline-offset: 2px;
  border-radius: 4px;
}
.ext-icon {
  margin-left: 4px;
  font-size: 14px;
  color: var(--st-muted);
}
.tag {
  display: inline-flex;
  align-items: center;
  padding: 2px 8px;
  border-radius: 999px;
  font-size: 11.5px;
  font-weight: 600;
  line-height: 1.4;
}
.tag--slowburn {
  border: 1px solid var(--st-line-strong);
  background: var(--st-accent-soft, var(--st-card-soft));
  color: var(--st-link);
}
.tag--brief {
  border: 1px solid var(--st-line);
  background: var(--st-surface);
  color: var(--st-muted);
}
.excerpt {
  margin: 7px 0 0;
  color: var(--st-ink);
  font-size: 14.5px;
  line-height: 1.6;
}
.origin {
  display: inline-block;
  margin-right: 7px;
  padding: 1px 6px;
  border-radius: 4px;
  border: 1px solid var(--st-line);
  background: var(--st-card-soft);
  color: var(--st-muted);
  font-size: 11.5px;
  font-weight: 600;
  vertical-align: 1px;
}
.meta-tags {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px 12px;
  margin-top: 10px;
  font-size: 12.5px;
  color: var(--st-muted);
}
.category {
  display: inline-flex;
  align-items: center;
  padding: 2px 8px;
  border-radius: 999px;
  font-size: 12px;
  font-weight: 600;
}
.language {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  color: var(--st-ink);
}
.language::before {
  content: '';
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: var(--lang-color, var(--st-muted));
}
.total-stars {
  color: var(--st-muted);
  font-variant-numeric: tabular-nums;
}
.inline-expand-btn {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 2px 8px;
  border-radius: 6px;
  border: 1px solid var(--st-line);
  background: var(--st-surface);
  color: var(--st-link);
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
  transition: background-color 0.14s ease, border-color 0.14s ease;
}
.inline-expand-btn:hover {
  background: var(--st-card-soft);
}
.inline-expand-btn:active {
  border-color: var(--st-link);
}
.inline-expand-btn:focus-visible {
  outline: 2px solid var(--st-link);
  outline-offset: 1px;
}
.daily-jump-link,
.github-inline-link {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  color: var(--st-link);
  font-size: 12.5px;
  font-weight: 600;
  text-decoration: none;
}
.daily-jump-link:hover,
.github-inline-link:hover {
  text-decoration: underline;
  text-underline-offset: 2px;
}
.inline-insight {
  margin-top: 12px;
  padding: 14px 16px;
  border-radius: 10px;
  border: 1px solid var(--st-line);
  background: var(--st-card);
  display: grid;
  gap: 10px;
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
  line-height: 1.6;
}
.metrics {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: 2px;
  min-width: 78px;
  padding-top: 3px;
}
.stars {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  color: var(--st-ink-deep);
  font-size: 15px;
  font-weight: 700;
  font-variant-numeric: tabular-nums;
}
.stars-unit {
  color: var(--st-muted);
  font-size: 11.5px;
}
.state {
  margin: 22px 0;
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
@media (max-width: 640px) {
  .entry {
    grid-template-columns: 30px minmax(0, 1fr);
    gap: 8px 10px;
    margin-inline: -4px;
    padding: 14px 4px;
  }
  .rank {
    font-size: 18px;
  }
  .metrics {
    grid-column: 2;
    flex-direction: row;
    align-items: baseline;
    gap: 8px;
    padding-top: 4px;
  }
}
</style>
