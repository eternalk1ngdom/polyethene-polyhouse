<script setup lang="ts">
import { computed } from 'vue'
import { RouterLink } from 'vue-router'
import { ElButton, ElIcon } from 'element-plus'
import { Right } from '@element-plus/icons-vue'
import {
  formatPeriodBoardLabel,
  type TrendPeriodBoardAdminStatus,
  type TrendPeriodBoardType,
} from '../../api/trend'
import { starTide } from '../../config/starTide'
import { trendTime } from './presentation'

interface Props {
  status: TrendPeriodBoardAdminStatus | null
  busy: boolean
  syncingType: TrendPeriodBoardType | null
  error: string
  note: string
}

interface Emits {
  refresh: []
  sync: [boardType: TrendPeriodBoardType]
}

const props = defineProps<Props>()
const emit = defineEmits<Emits>()

const pillMeta = computed(() => {
  const current = props.status
  if (!current) return { text: props.busy ? '读取中' : '暂未读取', tone: 'idle' as const }
  if (!current.tableAvailable) return { text: '待迁移 006', tone: 'warn' as const }
  if (!current.moduleEnabled) return { text: '星潮未开启', tone: 'idle' as const }
  if (current.autoEnabled) return { text: '自动采编运行中', tone: 'ready' as const }
  if (current.autoConfigured && current.schedulePaused) {
    return { text: '已随急停暂停', tone: 'warn' as const }
  }
  return { text: '本地仅手动', tone: 'idle' as const }
})

const weeklyCurrentDone = computed(
  () =>
    Boolean(props.status?.latestWeekly) &&
    props.status?.latestWeekly?.periodKey === props.status?.currentWeeklyPeriod,
)

const monthlyCurrentDone = computed(
  () =>
    Boolean(props.status?.latestMonthly) &&
    props.status?.latestMonthly?.periodKey === props.status?.currentMonthlyPeriod,
)

const canManualSync = computed(() =>
  Boolean(props.status?.tableAvailable && props.status?.moduleEnabled),
)

const autoMetric = computed(() => {
  const current = props.status
  if (!current || !current.moduleEnabled) {
    return {
      value: '未开启',
      tone: 'tone-muted',
      hint: '星潮模块未启用 · 无法执行周/月榜采编',
    }
  }
  if (current.autoEnabled) {
    return {
      value: '生产已开启',
      tone: 'tone-ok',
      hint: '每周一 07:00 周榜 · 每月 1 日 07:15 月榜',
    }
  }
  if (current.autoConfigured && current.schedulePaused) {
    return {
      value: '已随急停暂停',
      tone: 'tone-warn',
      hint: '已随上方自动采集急停暂停 · 不影响手动采编',
    }
  }
  return {
    value: '本地仅手动',
    tone: 'tone-muted',
    hint: '生产周一 07:00 / 1 日 07:15 自动 · 避免本地误抓外网',
  }
})

const archiveMetricTone = computed(() => {
  if (weeklyCurrentDone.value && monthlyCurrentDone.value) return 'tone-ok'
  if (weeklyCurrentDone.value || monthlyCurrentDone.value) return 'tone-info'
  return 'tone-muted'
})

function missingInsightCount(
  done: boolean,
  latest: TrendPeriodBoardAdminStatus['latestWeekly'],
): number {
  if (!done || !latest) return 0
  return Math.max(0, latest.itemCount - latest.reusedInsightCount - latest.freshInsightCount)
}

const boardRows = computed(() => {
  const current = props.status
  if (!current) return []
  const weeklyMissing = missingInsightCount(weeklyCurrentDone.value, current.latestWeekly)
  const monthlyMissing = missingInsightCount(monthlyCurrentDone.value, current.latestMonthly)
  const weeklyComplete = weeklyCurrentDone.value && weeklyMissing === 0
  const monthlyComplete = monthlyCurrentDone.value && monthlyMissing === 0
  return [
    {
      boardType: 'WEEKLY' as const,
      badge: '周榜',
      exclusiveLabel: '周榜独有',
      badgeClass: 'board-badge--weekly',
      currentPeriod: current.currentWeeklyPeriod,
      currentLabel: formatPeriodBoardLabel('WEEKLY', current.currentWeeklyPeriod),
      latest: current.latestWeekly,
      done: weeklyCurrentDone.value,
      missingCount: weeklyMissing,
      complete: weeklyComplete,
      viewText: '查看周榜',
      viewTo: { path: starTide.route, query: { board: 'weekly' } },
      actionLabel: weeklyComplete
        ? '本周已归档'
        : weeklyCurrentDone.value
          ? `补齐缺稿（${weeklyMissing} 篇）`
          : '立即采编本周榜',
    },
    {
      boardType: 'MONTHLY' as const,
      badge: '月榜',
      exclusiveLabel: '月榜独有',
      badgeClass: 'board-badge--monthly',
      currentPeriod: current.currentMonthlyPeriod,
      currentLabel: formatPeriodBoardLabel('MONTHLY', current.currentMonthlyPeriod),
      latest: current.latestMonthly,
      done: monthlyCurrentDone.value,
      missingCount: monthlyMissing,
      complete: monthlyComplete,
      viewText: '查看月榜',
      viewTo: { path: starTide.route, query: { board: 'monthly' } },
      actionLabel: monthlyComplete
        ? '本月已归档'
        : monthlyCurrentDone.value
          ? `补齐缺稿（${monthlyMissing} 篇）`
          : '立即采编本月榜',
    },
  ]
})
</script>

<template>
  <section class="period-panel" aria-labelledby="period-control-heading">
    <header class="panel-head">
      <div>
        <div class="title-row">
          <h2 id="period-control-heading">周/月榜同步</h2>
          <span class="status-pill" :class="pillMeta.tone">{{ pillMeta.text }}</span>
        </div>
        <p class="subtitle">
          抓取 GitHub Trending 周/月榜，先全量零费用复用站内解读，其余全员补齐中文精读，共用 10
          元共享月预算。
        </p>
      </div>
      <div class="actions">
        <ElButton :loading="busy" :disabled="Boolean(syncingType)" @click="emit('refresh')"
          >刷新状态</ElButton
        >
      </div>
    </header>

    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <p v-if="note" class="note" role="status">{{ note }}</p>
    <p v-if="!status && !error" class="empty" role="status">正在读取周/月榜状态…</p>

    <template v-if="status">
      <div class="grid">
        <div class="metric">
          <span class="label">自动周期采编</span>
          <strong class="value" :class="autoMetric.tone">{{ autoMetric.value }}</strong>
          <span class="hint">{{ autoMetric.hint }}</span>
        </div>

        <div class="metric">
          <span class="label">单次补解读策略</span>
          <strong
            class="value"
            :class="
              status.maxNewInsightsPerRun === 0 || status.maxNewInsightsPerRun >= 25
                ? 'tone-ok'
                : 'tone-info'
            "
          >
            {{
              status.maxNewInsightsPerRun === 0
                ? '0 仓（严格零费用）'
                : status.maxNewInsightsPerRun >= 25
                  ? '全员补齐（≤ 25 仓）'
                  : `最多 ${status.maxNewInsightsPerRun} 仓 / 期`
            }}
          </strong>
          <span class="hint">
            {{
              status.maxNewInsightsPerRun >= 25
                ? '优先复用站内解读 · 其余全员补齐中文精读'
                : '优先复用站内解读 · 设 0 切换纯零费用模式'
            }}
          </span>
        </div>

        <div class="metric">
          <span class="label">当前周期归档</span>
          <strong class="value" :class="archiveMetricTone">
            周榜 {{ weeklyCurrentDone ? 1 : 0 }}/1 · 月榜 {{ monthlyCurrentDone ? 1 : 0 }}/1
          </strong>
          <span class="hint">
            {{ status.currentWeeklyPeriod }} · {{ status.currentMonthlyPeriod }}
          </span>
        </div>
      </div>

      <p v-if="!status.tableAvailable" class="auto-hint" role="status">
        当前数据库尚未执行 <code>006_trend_period_boards.sql</code> 迁移脚本，请先建表后再执行采编。
      </p>

      <div class="board-section">
        <div class="section-head">
          <h3>本期周/月榜采编</h3>
          <span class="section-tip">每期同周期幂等防重 · 采编后阅读页自动生效</span>
        </div>
        <ul class="board-list">
          <li v-for="row in boardRows" :key="row.boardType" class="board-row">
            <div class="row-main">
              <span class="board-badge" :class="row.badgeClass">{{ row.badge }}</span>
              <div class="row-copy">
                <strong class="row-period">{{ row.currentLabel }}</strong>
                <p v-if="row.latest && row.done" class="row-meta">
                  已收录 {{ row.latest.itemCount }} 仓（复用 {{ row.latest.reusedInsightCount }} /
                  新补 {{ row.latest.freshInsightCount }} / {{ row.exclusiveLabel }}
                  {{ row.latest.newFaceCount }}）<template v-if="row.missingCount > 0"
                    >· 尚缺 {{ row.missingCount }} 篇解读</template
                  >
                  · {{ trendTime(row.latest.publishedAt) }}
                </p>
                <p v-else-if="row.latest" class="row-meta">
                  本期尚待采编 · 最近归档
                  {{ formatPeriodBoardLabel(row.boardType, row.latest.periodKey) }}（收录
                  {{ row.latest.itemCount }} 仓 · {{ trendTime(row.latest.publishedAt) }}）
                </p>
                <p v-else class="row-meta row-meta--empty">暂无已归档快照</p>
              </div>
            </div>

            <div class="row-actions">
              <RouterLink class="preview-link" :to="row.viewTo">
                {{ row.viewText }} <ElIcon aria-hidden="true"><Right /></ElIcon>
              </RouterLink>
              <ElButton
                class="trigger-btn"
                type="primary"
                :loading="syncingType === row.boardType"
                :disabled="!canManualSync || Boolean(syncingType) || row.complete"
                @click="emit('sync', row.boardType)"
              >
                {{ row.actionLabel }}
              </ElButton>
            </div>
          </li>
        </ul>
      </div>
    </template>
  </section>
</template>

<style scoped>
.period-panel {
  margin: 20px 0;
  border: 1px solid var(--st-line);
  border-radius: 14px;
  background: var(--st-card);
  padding: clamp(18px, 2.4vw, 26px);
}
.panel-head {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px 16px;
}
.title-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px 10px;
}
h2 {
  margin: 0;
  color: var(--st-ink-deep);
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
  white-space: nowrap;
}
.status-pill.idle {
  background: var(--st-card-soft);
  color: var(--st-muted);
}
.status-pill.ready {
  background: var(--st-good-bg);
  color: var(--st-good-ink);
}
.status-pill.warn {
  background: var(--st-warn-bg);
  color: var(--st-warn-ink);
}
.subtitle,
.empty,
.error,
.note {
  margin: 6px 0 0;
  font-size: 14px;
  line-height: 1.55;
  color: var(--st-muted);
}
.error {
  color: var(--st-bad-ink);
}
.note {
  color: var(--st-accent);
  font-weight: 600;
}
.actions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}
.grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 12px;
  margin-top: 15px;
}
.metric {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 12px 14px;
  border: 1px solid var(--st-line);
  border-radius: 10px;
  background: var(--st-card-soft);
}
.label {
  font-size: 12.5px;
  color: var(--st-muted);
}
.value {
  font-size: 16px;
  font-weight: 700;
  font-variant-numeric: tabular-nums;
}
.hint {
  font-size: 12px;
  line-height: 1.45;
  color: var(--st-muted);
  font-variant-numeric: tabular-nums;
}
.tone-ok {
  color: var(--st-good-ink);
}
.tone-info {
  color: var(--st-accent);
}
.tone-warn {
  color: var(--st-warn-ink);
}
.tone-muted {
  color: var(--st-muted);
}
.auto-hint {
  margin: 12px 0 0;
  padding: 9px 13px;
  border-radius: 9px;
  background: var(--st-warn-bg);
  border: 1px solid var(--st-line);
  color: var(--st-warn-ink);
  font-size: 13.5px;
  line-height: 1.55;
}
.board-section {
  margin-top: 16px;
  padding-top: 14px;
  border-top: 1px solid var(--st-line);
}
.section-head {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  justify-content: space-between;
  gap: 4px 12px;
  margin-bottom: 8px;
}
.board-section h3 {
  margin: 0;
  font-size: 14px;
  color: var(--st-ink-deep);
}
.section-tip {
  font-size: 12px;
  color: var(--st-muted);
}
.board-list {
  list-style: none;
  margin: 0;
  padding: 0;
  display: flex;
  flex-direction: column;
}
.board-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 10px 16px;
  padding: 12px 0;
  border-bottom: 1px dashed var(--st-line);
}
.board-row:last-child {
  border-bottom: none;
  padding-bottom: 0;
}
.row-main {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  min-width: 0;
  flex: 1 1 320px;
}
.board-badge {
  flex-shrink: 0;
  margin-top: 1px;
  padding: 2px 9px;
  border-radius: 999px;
  font-size: 11.5px;
  font-weight: 650;
  line-height: 1.5;
  white-space: nowrap;
}
.board-badge--weekly {
  background: var(--st-pill-bg);
  color: var(--st-pill-ink);
}
.board-badge--monthly {
  background: var(--st-teal-bg);
  color: var(--st-teal-ink);
}
.row-copy {
  display: flex;
  flex-direction: column;
  gap: 3px;
  min-width: 0;
}
.row-period {
  font-size: 14.5px;
  font-weight: 650;
  color: var(--st-ink-deep);
  font-variant-numeric: tabular-nums;
}
.row-meta {
  margin: 0;
  font-size: 13px;
  line-height: 1.5;
  color: var(--st-ink);
  font-variant-numeric: tabular-nums;
  overflow-wrap: anywhere;
}
.row-meta--empty {
  color: var(--st-muted);
}
.row-actions {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px 14px;
  flex-shrink: 0;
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
  text-decoration: none;
}
.preview-link:hover {
  text-decoration: underline;
  text-underline-offset: 3px;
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
  white-space: nowrap;
}
@media (max-width: 720px) {
  .grid {
    grid-template-columns: 1fr;
  }
  .row-main {
    flex-basis: 100%;
  }
  .row-actions {
    width: 100%;
    justify-content: space-between;
  }
  .trigger-btn {
    min-height: 44px;
  }
}
</style>
