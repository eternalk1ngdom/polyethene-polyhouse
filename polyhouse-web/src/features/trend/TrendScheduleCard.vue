<script setup lang="ts">
import { computed, ref } from 'vue'
import { ElButton, ElDialog } from 'element-plus'
import type { TrendJob, TrendScheduleStatus, TrendScheduleTodayStatus } from '../../api/trend'
import { trendTime } from './presentation'

interface Props {
  status: TrendScheduleStatus | null
  busy: boolean
  toggling?: boolean
  error: string
  /** 上方「本次任务」当前正在展示的任务编号，用于高亮对应历史记录。 */
  selectedJobId?: string | null
  /** 当存在未确认的手动提交时，暂停切换历史任务以免冲掉原编号追踪。 */
  selectDisabled?: boolean
}
interface Emits {
  refresh: []
  togglePause: [paused: boolean]
  selectJob: [jobId: string]
}
const props = defineProps<Props>()
const emit = defineEmits<Emits>()

const confirmAction = ref<'pause' | 'resume' | null>(null)
const dialogVisible = computed({
  get: () => confirmAction.value !== null,
  set: (value: boolean) => {
    if (!value) confirmAction.value = null
  },
})

const todayLabels: Record<
  TrendScheduleTodayStatus,
  { text: string; tone: string; pill: 'ready' | 'active' | 'warn' | 'idle' }
> = {
  DISABLED: { text: '自动采集未开启', tone: 'muted', pill: 'idle' },
  PAUSED: { text: '屋主已暂停', tone: 'warn', pill: 'warn' },
  WAITING_WINDOW: { text: '等待今日采集窗口', tone: 'info', pill: 'active' },
  CATCH_UP_PENDING: { text: '等待今日补采', tone: 'info', pill: 'active' },
  RUNNING: { text: '今日自动采集进行中', tone: 'info', pill: 'active' },
  PUBLISHED_AUTO: { text: '今日已自动发布', tone: 'ok', pill: 'ready' },
  PUBLISHED_MANUAL: { text: '今日已有日报，自动跳过', tone: 'ok', pill: 'ready' },
  RETRY_PENDING: { text: '首次采集失败，等待补偿窗口', tone: 'warn', pill: 'warn' },
  FAILED: { text: '今日自动采集未成功', tone: 'warn', pill: 'warn' },
  MISSED_WINDOW: { text: '已过今日采集窗口', tone: 'muted', pill: 'idle' },
}

const jobStateLabels: Record<TrendJob['state'], string> = {
  QUEUED: '排队中',
  RUNNING: '执行中',
  SUCCEEDED: '已发布',
  PARTIAL: '已发布（部分缺稿）',
  FAILED: '失败',
  INTERRUPTED: '已中断',
}

const pillMeta = computed(() => {
  if (!props.status) return { text: props.busy ? '读取中' : '暂未读取', pill: 'idle' as const }
  return todayLabels[props.status.todayStatus]
})

function requestToggle(): void {
  if (!props.status?.scheduleEnabled || props.toggling) return
  confirmAction.value = props.status.schedulePaused ? 'resume' : 'pause'
}

function confirmToggle(): void {
  if (!confirmAction.value) return
  const nextPaused = confirmAction.value === 'pause'
  confirmAction.value = null
  emit('togglePause', nextPaused)
}
</script>

<template>
  <section class="schedule-panel" aria-labelledby="schedule-heading">
    <header class="panel-head">
      <div>
        <div class="title-row">
          <h2 id="schedule-heading">每日自动采集状态</h2>
          <span class="status-pill" :class="pillMeta.pill">{{ pillMeta.text }}</span>
        </div>
        <p class="subtitle">
          后端定时受理与 GitHub Actions 唤醒共用单槽与 10
          元月预算红线；服务端总闸开启时支持屋主紧急暂停。
        </p>
      </div>
      <div class="actions">
        <ElButton :loading="busy" :disabled="toggling" @click="emit('refresh')">刷新状态</ElButton>
        <ElButton
          v-if="status?.scheduleEnabled"
          :type="status.schedulePaused ? 'primary' : 'warning'"
          :plain="!status.schedulePaused"
          :loading="toggling"
          @click="requestToggle"
        >
          {{ status.schedulePaused ? '恢复自动采集' : '暂停自动采集' }}
        </ElButton>
      </div>
    </header>

    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <p v-if="!status && !error" class="empty" role="status">正在读取自动采集状态…</p>

    <template v-if="status">
      <div class="grid">
        <div class="metric">
          <span class="label">每日自动日报</span>
          <strong
            class="value"
            :class="
              !status.scheduleEnabled
                ? 'tone-muted'
                : status.schedulePaused
                  ? 'tone-warn'
                  : 'tone-ok'
            "
          >
            {{
              !status.scheduleEnabled ? '未开启' : status.schedulePaused ? '屋主已暂停' : '已开启'
            }}
          </strong>
          <span class="hint">
            <template v-if="!status.scheduleEnabled"> 由服务端配置控制，防本地调试误扣费 </template>
            <template v-else-if="status.schedulePaused">
              已人工急停，随时可恢复；不影响手动更新
            </template>
            <template v-else-if="status.catchUpToday">
              北京时间 {{ status.dailyTime }} 起过点自动补采当日（补偿 +{{
                status.retryDelayMinutes
              }}
              分钟）
            </template>
            <template v-else>
              北京时间 {{ status.dailyTime }}（补偿 +{{ status.retryDelayMinutes }} 分钟）
            </template>
          </span>
        </div>

        <div class="metric">
          <span class="label">顺路自动生成 7 日简报</span>
          <strong class="value" :class="status.briefingAutoEnabled ? 'tone-ok' : 'tone-muted'">
            {{ status.briefingAutoEnabled ? '已开启' : '未开启' }}
          </strong>
          <span class="hint">
            {{ status.aiReady ? 'AI 配置就绪，失败不影响日报' : 'AI 未启用或未就绪' }}
          </span>
        </div>

        <div class="metric">
          <span class="label">今日受理状态（{{ status.todayDate }}）</span>
          <strong class="value" :class="`tone-${todayLabels[status.todayStatus].tone}`">
            {{ todayLabels[status.todayStatus].text }}
          </strong>
          <span class="hint">
            {{ status.todayPublished ? '今日已有公开日报' : '今日尚未发布公开日报' }}
          </span>
        </div>
      </div>

      <div class="recent">
        <div class="recent-head">
          <h3>最近 5 条任务记录</h3>
          <span v-if="status.recentJobs.length" class="recent-tip">点击条目可在上方查看完整统计</span>
        </div>
        <p v-if="!status.recentJobs.length" class="empty">暂无历史任务记录。</p>
        <ul v-else class="job-list">
          <li v-for="item in status.recentJobs" :key="item.jobId" class="job-row-item">
            <button
              type="button"
              class="job-row"
              :class="{ 'is-selected': selectedJobId === item.jobId }"
              :aria-pressed="selectedJobId === item.jobId"
              :disabled="selectDisabled"
              @click="emit('selectJob', item.jobId)"
            >
              <span
                class="trigger"
                :class="item.trigger === 'SCHEDULED' ? 'trigger-auto' : 'trigger-manual'"
              >
                {{ item.trigger === 'SCHEDULED' ? '定时自动' : '屋主手动' }}
              </span>
              <span class="state">{{ jobStateLabels[item.state] }}</span>
              <span v-if="selectedJobId === item.jobId" class="current-tag">当前查看</span>
              <span class="ai-flag">{{ item.aiRequested ? '含 AI 解读' : '仅基础资料' }}</span>
              <time class="time" :datetime="item.createdAt">{{ trendTime(item.createdAt) }}</time>
            </button>
          </li>
        </ul>
      </div>
    </template>

    <ElDialog
      v-model="dialogVisible"
      :title="confirmAction === 'pause' ? '确认暂停每日自动采集？' : '确认恢复每日自动采集？'"
      width="min(440px, calc(100vw - 32px))"
      :close-on-click-modal="false"
    >
      <p v-if="confirmAction === 'pause'" class="confirm-copy">
        暂停后，系统将不再自动触发每日 GitHub 日报采集与 7
        日风口简报生成；正在执行中的任务不受影响，已发布的日报仍可正常阅读，你也可以随时手动点「更新本期日报」或在此恢复自动采集。
      </p>
      <p v-else-if="confirmAction === 'resume'" class="confirm-copy">
        <template v-if="status?.catchUpToday">
          恢复后，系统将按过点补采模式运行：若今日尚无公开日报且无自动尝试记录，将在 30
          秒内自动补采一次今日日报。
        </template>
        <template v-else>
          恢复后，系统将在后续北京时间
          {{ status?.dailyTime ?? '06:30' }} 采集窗口自动恢复运行，不会补跑今天已经错过的采集窗口。
        </template>
      </p>
      <template #footer>
        <div class="dialog-actions">
          <ElButton @click="dialogVisible = false">取消</ElButton>
          <ElButton
            :type="confirmAction === 'pause' ? 'warning' : 'primary'"
            :loading="toggling"
            @click="confirmToggle"
          >
            {{ confirmAction === 'pause' ? '确认暂停' : '确认恢复' }}
          </ElButton>
        </div>
      </template>
    </ElDialog>
  </section>
</template>

<style scoped>
.schedule-panel {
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
.actions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}
.confirm-copy {
  margin: 0;
  font-size: 14px;
  line-height: 1.65;
  color: var(--st-ink);
}
.dialog-actions {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
}
.title-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px 10px;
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
  white-space: nowrap;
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
.subtitle,
.empty,
.error {
  margin: 6px 0 0;
  font-size: 14px;
  line-height: 1.55;
  color: var(--st-muted);
}
.error {
  color: var(--st-bad-ink);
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
.recent {
  margin-top: 16px;
  padding-top: 14px;
  border-top: 1px solid var(--st-line);
}
.recent-head {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  justify-content: space-between;
  gap: 4px 12px;
  margin-bottom: 8px;
}
.recent h3 {
  margin: 0;
  font-size: 14px;
  color: var(--st-ink-deep);
}
.recent-tip {
  font-size: 12px;
  color: var(--st-muted);
}
.job-list {
  list-style: none;
  margin: 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.job-row-item {
  border-bottom: 1px dashed var(--st-line);
  padding-bottom: 4px;
}
.job-row-item:last-child {
  border-bottom: none;
  padding-bottom: 0;
}
.job-row {
  width: 100%;
  min-height: 44px;
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px 12px;
  padding: 8px 10px;
  border: 1px solid transparent;
  border-radius: 10px;
  background: transparent;
  color: var(--st-ink);
  text-align: left;
  font-size: 13.5px;
  cursor: pointer;
  transition:
    background-color 0.16s ease,
    border-color 0.16s ease;
}
.job-row:hover:not(:disabled) {
  background: var(--st-card-soft);
}
.job-row:active:not(:disabled) {
  border-color: var(--st-accent);
}
.job-row.is-selected {
  background: var(--st-card-soft);
  border-color: var(--st-line-strong);
}
.job-row.is-selected:hover:not(:disabled) {
  background: var(--st-card-hover);
}
.job-row:disabled {
  opacity: 0.62;
  cursor: not-allowed;
}
.trigger {
  font-size: 11.5px;
  font-weight: 650;
  padding: 2px 9px;
  border-radius: 999px;
  white-space: nowrap;
}
.trigger-auto {
  background: var(--st-teal-bg);
  color: var(--st-teal-ink);
}
.trigger-manual {
  background: var(--st-card-hover);
  color: var(--st-muted);
}
.state {
  font-weight: 600;
  color: var(--st-ink);
  margin-right: auto;
}
.current-tag {
  font-size: 11.5px;
  font-weight: 650;
  padding: 2px 8px;
  border-radius: 999px;
  background: var(--st-pill-bg);
  color: var(--st-pill-ink);
  white-space: nowrap;
}
.ai-flag,
.time {
  font-size: 12.5px;
  color: var(--st-muted);
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}
@media (max-width: 768px) {
  .grid {
    grid-template-columns: 1fr;
  }
  .job-row {
    padding: 10px;
  }
  .state {
    flex: 1 1 auto;
  }
}
</style>
