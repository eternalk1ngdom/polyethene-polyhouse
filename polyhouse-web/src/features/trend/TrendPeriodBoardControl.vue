<script setup lang="ts">
import { computed } from 'vue'
import { ElButton } from 'element-plus'
import {
  formatPeriodBoardLabel,
  type TrendPeriodBoardAdminStatus,
  type TrendPeriodBoardType,
} from '../../api/trend'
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
  if (!current) return { text: props.busy ? '读取中' : '暂未读取', tone: 'idle' }
  if (!current.tableAvailable) return { text: '待迁移 006', tone: 'warn' }
  if (!current.moduleEnabled) return { text: '星潮未开启', tone: 'idle' }
  if (current.autoEnabled) return { text: '自动采编运行中', tone: 'ready' }
  if (current.autoConfigured && current.schedulePaused) return { text: '已随急停暂停', tone: 'warn' }
  return { text: '本地仅手动', tone: 'idle' }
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
</script>

<template>
  <section class="period-control" aria-labelledby="period-control-heading">
    <header class="panel-head">
      <div>
        <div class="title-row">
          <h2 id="period-control-heading">官方周/月榜同步</h2>
          <span class="status-pill" :class="pillMeta.tone">{{ pillMeta.text }}</span>
        </div>
        <p class="subtitle">
          先全量零费用复用站内解读，再按上限限量补读前排慢热新面孔，共用 10 元共享月预算。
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
    <p v-if="!status && !error" class="empty" role="status">正在读取官方周/月榜状态…</p>

    <template v-if="status">
      <div class="summary-bar">
        <span>
          单次补解读上限：
          <strong>{{
            status.maxNewInsightsPerRun === 0
              ? '0 仓（严格 0 额外费用）'
              : `最多 ${status.maxNewInsightsPerRun} 仓`
          }}</strong>
        </span>
        <span>
          自动排期：
          <strong>{{
            status.autoConfigured
              ? '每周一 07:00 周榜 · 每月 1 日 07:15 月榜'
              : '当前环境仅手动（生产周一 07:00 / 1 日 07:15 自动）'
          }}</strong>
        </span>
      </div>

      <p v-if="!status.tableAvailable" class="warn-tip" role="status">
        当前数据库尚未执行 <code>006_trend_period_boards.sql</code> 迁移脚本，请先建表后再执行采编。
      </p>

      <div class="board-grid">
        <div class="board-card">
          <div class="board-card-head">
            <div>
              <h3>GitHub 官方周榜</h3>
              <p class="period-hint">
                本周：{{ formatPeriodBoardLabel('WEEKLY', status.currentWeeklyPeriod) }}
              </p>
            </div>
            <ElButton
              size="small"
              type="primary"
              plain
              :loading="syncingType === 'WEEKLY'"
              :disabled="!canManualSync || Boolean(syncingType) || weeklyCurrentDone"
              @click="emit('sync', 'WEEKLY')"
            >
              {{ weeklyCurrentDone ? '本周已归档' : '立即采编本周榜' }}
            </ElButton>
          </div>
          <p v-if="status.latestWeekly" class="board-meta">
            最近归档：<strong>{{
              formatPeriodBoardLabel('WEEKLY', status.latestWeekly.periodKey)
            }}</strong>
            · 收录 {{ status.latestWeekly.itemCount }} 仓（复用
            {{ status.latestWeekly.reusedInsightCount }} / 新补
            {{ status.latestWeekly.freshInsightCount }} / 新面孔
            {{ status.latestWeekly.newFaceCount }}）·
            {{ trendTime(status.latestWeekly.publishedAt) }}
          </p>
          <p v-else class="board-meta board-meta--empty">暂无已归档周榜快照</p>
        </div>

        <div class="board-card">
          <div class="board-card-head">
            <div>
              <h3>GitHub 官方月榜</h3>
              <p class="period-hint">
                本月：{{ formatPeriodBoardLabel('MONTHLY', status.currentMonthlyPeriod) }}
              </p>
            </div>
            <ElButton
              size="small"
              type="primary"
              plain
              :loading="syncingType === 'MONTHLY'"
              :disabled="!canManualSync || Boolean(syncingType) || monthlyCurrentDone"
              @click="emit('sync', 'MONTHLY')"
            >
              {{ monthlyCurrentDone ? '本月已归档' : '立即采编本月榜' }}
            </ElButton>
          </div>
          <p v-if="status.latestMonthly" class="board-meta">
            最近归档：<strong>{{
              formatPeriodBoardLabel('MONTHLY', status.latestMonthly.periodKey)
            }}</strong>
            · 收录 {{ status.latestMonthly.itemCount }} 仓（复用
            {{ status.latestMonthly.reusedInsightCount }} / 新补
            {{ status.latestMonthly.freshInsightCount }} / 新面孔
            {{ status.latestMonthly.newFaceCount }}）·
            {{ trendTime(status.latestMonthly.publishedAt) }}
          </p>
          <p v-else class="board-meta board-meta--empty">暂无已归档月榜快照</p>
        </div>
      </div>
    </template>
  </section>
</template>

<style scoped>
.period-control {
  margin-top: 22px;
  padding: 20px 22px;
  border-radius: 14px;
  border: 1px solid var(--st-line);
  background: var(--st-card);
}
.panel-head {
  display: flex;
  flex-wrap: wrap;
  justify-content: space-between;
  align-items: flex-start;
  gap: 12px 18px;
}
.title-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px 10px;
}
.title-row h2 {
  margin: 0;
  color: var(--st-ink-deep);
  font-size: 18px;
  font-weight: 700;
}
.subtitle {
  margin: 6px 0 0;
  color: var(--st-muted);
  font-size: 13.5px;
  line-height: 1.5;
}
.status-pill {
  display: inline-flex;
  align-items: center;
  padding: 2px 9px;
  border-radius: 999px;
  font-size: 12px;
  font-weight: 600;
  border: 1px solid var(--st-line);
  background: var(--st-card-soft);
  color: var(--st-muted);
}
.status-pill.ready {
  color: var(--ph-success-ink, #1f7a4c);
  border-color: color-mix(in srgb, var(--ph-success-ink, #1f7a4c) 35%, transparent);
}
.status-pill.warn {
  color: var(--ph-warning-ink, #a05b00);
  border-color: color-mix(in srgb, var(--ph-warning-ink, #a05b00) 35%, transparent);
}
.actions {
  display: flex;
  gap: 8px;
}
.summary-bar {
  margin-top: 14px;
  padding: 10px 14px;
  border-radius: 10px;
  border: 1px solid var(--st-line);
  background: var(--st-card-soft);
  display: flex;
  flex-wrap: wrap;
  gap: 8px 24px;
  font-size: 13px;
  color: var(--st-muted);
}
.summary-bar strong {
  color: var(--st-ink-deep);
}
.warn-tip {
  margin: 12px 0 0;
  padding: 10px 12px;
  border-radius: 8px;
  border: 1px solid var(--st-line-strong);
  background: var(--st-card-soft);
  color: var(--ph-warning-ink, #a05b00);
  font-size: 13px;
}
.board-grid {
  margin-top: 14px;
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 14px;
}
.board-card {
  padding: 14px 16px;
  border-radius: 10px;
  border: 1px solid var(--st-line);
  background: var(--st-surface);
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.board-card-head {
  display: flex;
  flex-wrap: wrap;
  justify-content: space-between;
  align-items: center;
  gap: 10px;
}
.board-card-head h3 {
  margin: 0;
  color: var(--st-ink-deep);
  font-size: 15px;
  font-weight: 700;
}
.period-hint {
  margin: 3px 0 0;
  color: var(--st-muted);
  font-size: 12.5px;
}
.board-meta {
  margin: 0;
  color: var(--st-ink);
  font-size: 13px;
  line-height: 1.55;
}
.board-meta--empty {
  color: var(--st-muted);
}
.error {
  margin: 12px 0 0;
  color: var(--ph-danger-ink);
  font-size: 13.5px;
}
.note {
  margin: 12px 0 0;
  color: var(--st-link);
  font-size: 13.5px;
}
.empty {
  margin: 14px 0 0;
  color: var(--st-muted);
  font-size: 13.5px;
}
@media (max-width: 760px) {
  .board-grid {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
