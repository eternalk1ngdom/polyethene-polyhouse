<script setup lang="ts">
import { computed, ref } from 'vue'
import { ElButton, ElDialog, ElIcon } from 'element-plus'
import { Plus, Refresh, Search, TopRight } from '@element-plus/icons-vue'
import type {
  TrendModerationDecisionRequest,
  TrendModerationItem,
  TrendModerationList,
  TrendModerationStatus,
} from '../../api/trend'
import { trendTime } from './presentation'

interface Props {
  list: TrendModerationList | null
  activeStatus: TrendModerationStatus
  busy: boolean
  scanning: boolean
  actingKey: string | null
  error: string
  note: string
}
interface Emits {
  switchStatus: [status: TrendModerationStatus]
  changePage: [page: number]
  refresh: []
  scanExisting: []
  decide: [payload: TrendModerationDecisionRequest]
}
const props = defineProps<Props>()
const emit = defineEmits<Emits>()

const manualDialogVisible = ref(false)
const manualRepoInput = ref('')
const manualNoteInput = ref('')
const manualInputError = ref('')

const segments = computed<Array<{ status: TrendModerationStatus; label: string; count: number }>>(
  () => [
    { status: 'PENDING_REVIEW', label: '待核查', count: props.list?.pendingCount ?? 0 },
    { status: 'BLOCKED', label: '已屏蔽', count: props.list?.blockedCount ?? 0 },
    { status: 'APPROVED', label: '已放行', count: props.list?.approvedCount ?? 0 },
  ],
)

const totalPages = computed(() => {
  if (!props.list || props.list.size <= 0) return 1
  return Math.max(1, Math.ceil(props.list.total / props.list.size))
})

function splitSignals(raw: string | null): string[] {
  if (!raw) return []
  return raw
    .split('、')
    .map((s) => s.trim())
    .filter(Boolean)
}

function openManualDialog(): void {
  manualRepoInput.value = ''
  manualNoteInput.value = ''
  manualInputError.value = ''
  manualDialogVisible.value = true
}

function onManualRepoInput(event: Event): void {
  manualRepoInput.value = (event.target as HTMLInputElement | null)?.value ?? ''
}

function onManualNoteInput(event: Event): void {
  manualNoteInput.value = (event.target as HTMLInputElement | null)?.value ?? ''
}

function submitManualBlock(): void {
  const raw = manualRepoInput.value.trim()
  if (!raw) {
    manualInputError.value = '请输入 GitHub 仓库全名（如 owner/repo）或完整仓库链接。'
    return
  }
  manualInputError.value = ''
  const note = manualNoteInput.value.trim()
  manualDialogVisible.value = false
  emit('decide', {
    fullName: raw,
    action: 'BLOCK',
    note: note || undefined,
  })
}

function actOnItem(item: TrendModerationItem, action: 'BLOCK' | 'APPROVE' | 'UNBLOCK'): void {
  emit('decide', {
    repoKey: item.repoKey,
    repositoryId: item.repositoryId,
    fullName: item.fullName,
    action,
    note: item.note ?? undefined,
  })
}
</script>

<template>
  <section class="moderation-panel" aria-labelledby="moderation-heading">
    <header class="panel-head">
      <div class="head-copy">
        <div class="title-row">
          <h2 id="moderation-heading">内容治理</h2>
          <span
            v-if="list?.tableAvailable && list.pendingCount > 0"
            class="status-pill warn"
            role="status"
          >
            {{ list.pendingCount }} 项待核查
          </span>
          <span v-else-if="list?.tableAvailable" class="status-pill ready">队列清爽</span>
          <span v-else-if="list && !list.tableAvailable" class="status-pill idle">未启用 007 表</span>
        </div>
        <p class="subtitle">
          0 元规则仅标旗入队、绝不自动误杀隐藏；屏蔽后全站公开页即刻隐藏且未来重上榜自动跳过省 AI 费，历史快照随时可恢复。
        </p>
      </div>
      <div class="head-actions">
        <ElButton :icon="Refresh" :loading="busy" :disabled="scanning" @click="emit('refresh')">
          刷新
        </ElButton>
        <ElButton
          :icon="Search"
          :loading="scanning"
          :disabled="busy || Boolean(list && !list.tableAvailable)"
          @click="emit('scanExisting')"
        >
          扫描存量仓库
        </ElButton>
        <ElButton
          type="primary"
          :icon="Plus"
          :disabled="busy || scanning || Boolean(list && !list.tableAvailable)"
          @click="openManualDialog"
        >
          手动屏蔽仓库
        </ElButton>
      </div>
    </header>

    <div class="toolbar">
      <!-- 复用星潮阅读页同款 32px 分段胶囊，在三态间无跳动切换。 -->
      <div class="segment-switch" role="tablist" aria-label="治理队列状态筛选">
        <button
          v-for="seg in segments"
          :key="seg.status"
          type="button"
          role="tab"
          class="segment-btn"
          :class="{ active: activeStatus === seg.status }"
          :aria-selected="activeStatus === seg.status"
          @click="emit('switchStatus', seg.status)"
        >
          <span>{{ seg.label }}</span>
          <span class="seg-count" :class="{ 'is-warn': seg.status === 'PENDING_REVIEW' && seg.count > 0 }">
            {{ seg.count }}
          </span>
        </button>
      </div>
    </div>

    <p v-if="error" class="feedback error" role="alert">{{ error }}</p>
    <p v-if="note" class="feedback note" role="status">{{ note }}</p>

    <div v-if="list && !list.tableAvailable" class="empty-box" role="status">
      <strong>当前数据库尚未执行 007 内容治理表迁移</strong>
      <p>
        既有日刊、周/月榜、资料库与采编任务完全不受影响；执行
        <code>polyhouse/sql/007_trend_repo_moderation.sql</code> 后刷新本页即可启用自动标旗与屏蔽治理。
      </p>
    </div>

    <p v-else-if="!list && busy" class="loading-box" role="status">正在读取内容治理队列…</p>

    <div v-else-if="list && !list.items.length" class="empty-box" role="status">
      <template v-if="activeStatus === 'PENDING_REVIEW'">
        <strong>当前没有待核查的仓库</strong>
        <p>
          新发布榜单命中高置信规则时会自动出现在这里；也可点击右上角「扫描存量仓库」对历史收录做一次 0 元体检。
        </p>
      </template>
      <template v-else-if="activeStatus === 'BLOCKED'">
        <strong>暂无已屏蔽仓库</strong>
        <p>可在「待核查」队列、手动弹窗或项目详情页右下角就地屏蔽不适宜公开展示的仓库。</p>
      </template>
      <template v-else>
        <strong>暂无已放行记录</strong>
        <p>经你人工确认保留的仓库会记录在此，避免未来榜单重复标旗打扰。</p>
      </template>
    </div>

    <ul v-else-if="list" class="mod-list">
      <li v-for="item in list.items" :key="item.repoKey" class="mod-item">
        <div class="item-main">
          <div class="item-head">
            <a
              class="repo-name"
              :href="item.repoUrl"
              target="_blank"
              rel="noopener noreferrer"
            >
              <span>{{ item.fullName }}</span>
              <ElIcon aria-hidden="true"><TopRight /></ElIcon>
            </a>
            <span
              class="meta-badge"
              :class="item.detectSource === 'AUTO_RULE' ? 'badge-auto' : 'badge-manual'"
            >
              {{ item.detectSource === 'AUTO_RULE' ? '规则标旗' : '手动操作' }}
            </span>
            <span v-if="item.status === 'PENDING_REVIEW'" class="meta-badge badge-live">
              当前公开展示中
            </span>
          </div>

          <div v-if="splitSignals(item.matchedSignals).length" class="signal-row">
            <span
              v-for="sig in splitSignals(item.matchedSignals)"
              :key="sig"
              class="signal-pill"
            >
              {{ sig }}
            </span>
          </div>

          <p v-if="item.oneLiner" class="item-summary">{{ item.oneLiner }}</p>
          <p v-else-if="item.description" class="item-summary">{{ item.description }}</p>

          <p class="item-meta">
            <span v-if="item.firstSeenDate">首次现身 {{ item.firstSeenDate }}</span>
            <span v-if="item.latestPeriodDate">最近上榜 {{ item.latestPeriodDate }}</span>
            <span v-if="item.reviewedAt">
              拍板于 {{ trendTime(item.reviewedAt) }}（北京时间）
            </span>
            <span v-else>入队于 {{ trendTime(item.createdAt) }}（北京时间）</span>
          </p>
          <p v-if="item.note" class="item-note">备注：{{ item.note }}</p>
        </div>

        <div class="item-actions">
          <template v-if="item.status === 'PENDING_REVIEW'">
            <button
              type="button"
              class="action-btn btn-approve"
              :disabled="Boolean(actingKey)"
              @click="actOnItem(item, 'APPROVE')"
            >
              {{ actingKey === item.repoKey ? '处理中…' : '保留放行' }}
            </button>
            <button
              type="button"
              class="action-btn btn-block"
              :disabled="Boolean(actingKey)"
              @click="actOnItem(item, 'BLOCK')"
            >
              {{ actingKey === item.repoKey ? '处理中…' : '屏蔽隐藏' }}
            </button>
          </template>
          <template v-else-if="item.status === 'BLOCKED'">
            <button
              type="button"
              class="action-btn btn-restore"
              :disabled="Boolean(actingKey)"
              @click="actOnItem(item, 'UNBLOCK')"
            >
              {{ actingKey === item.repoKey ? '处理中…' : '取消屏蔽' }}
            </button>
          </template>
          <template v-else>
            <button
              type="button"
              class="action-btn btn-block"
              :disabled="Boolean(actingKey)"
              @click="actOnItem(item, 'BLOCK')"
            >
              {{ actingKey === item.repoKey ? '处理中…' : '移入屏蔽' }}
            </button>
          </template>
        </div>
      </li>
    </ul>

    <nav
      v-if="list && list.tableAvailable && (list.total > list.size || list.page > 1)"
      class="pager"
      aria-label="内容治理分页"
    >
      <ElButton :disabled="busy || list.page <= 1" @click="emit('changePage', list.page - 1)">
        上一页
      </ElButton>
      <span class="pager-info">第 {{ list.page }} / {{ totalPages }} 页（共 {{ list.total }} 条）</span>
      <ElButton :disabled="busy || !list.hasMore" @click="emit('changePage', list.page + 1)">
        下一页
      </ElButton>
    </nav>

    <ElDialog
      v-model="manualDialogVisible"
      title="手动屏蔽仓库"
      width="min(460px, calc(100vw - 32px))"
      :close-on-click-modal="false"
    >
      <form class="manual-form" @submit.prevent="submitManualBlock">
        <p class="dialog-hint">
          屏蔽后立即从全站日刊、周/月榜、开源资料库、风向与 RSS 中隐藏，未来重上榜自动跳过不产生 AI
          费用；绝不删除历史原件，随时可取消恢复。
        </p>
        <label class="field">
          <span class="field-label">GitHub 仓库名或链接</span>
          <input
            :value="manualRepoInput"
            type="text"
            class="field-input"
            placeholder="例如 owner/repo 或 https://github.com/owner/repo"
            autocomplete="off"
            @input="onManualRepoInput"
          />
        </label>
        <label class="field">
          <span class="field-label">备注（可选）</span>
          <input
            :value="manualNoteInput"
            type="text"
            class="field-input"
            maxlength="200"
            placeholder="记录屏蔽原因，方便日后核对"
            autocomplete="off"
            @input="onManualNoteInput"
          />
        </label>
        <p v-if="manualInputError" class="field-error" role="alert">{{ manualInputError }}</p>
      </form>
      <template #footer>
        <div class="dialog-actions">
          <ElButton @click="manualDialogVisible = false">取消</ElButton>
          <ElButton type="danger" :loading="Boolean(actingKey)" @click="submitManualBlock">
            确认屏蔽
          </ElButton>
        </div>
      </template>
    </ElDialog>
  </section>
</template>

<style scoped>
.moderation-panel {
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
.head-copy {
  flex: 1 1 320px;
  min-width: 0;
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
  color: var(--st-ink-deep);
}
.subtitle {
  margin: 6px 0 0;
  font-size: 13.5px;
  line-height: 1.55;
  color: var(--st-muted);
}
.head-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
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
.status-pill.ready {
  background: var(--st-good-bg);
  color: var(--st-good-ink);
}
.status-pill.warn {
  background: var(--st-warn-bg);
  color: var(--st-warn-ink);
}
.status-pill.idle {
  background: var(--st-card-soft);
  color: var(--st-muted);
}
.toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  margin-top: 16px;
}
.segment-switch {
  display: inline-flex;
  align-items: center;
  padding: 3px;
  border-radius: 10px;
  border: 1px solid var(--st-line-strong);
  background: var(--st-card-soft);
  gap: 4px;
}
.segment-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  height: 32px;
  padding: 0 12px;
  border: 1px solid transparent;
  border-radius: 7px;
  background: transparent;
  color: var(--st-muted);
  font-family: inherit;
  font-size: 13px;
  font-weight: 600;
  white-space: nowrap;
  cursor: pointer;
  transition:
    background-color 0.14s ease,
    border-color 0.14s ease,
    color 0.14s ease;
}
.segment-btn:hover {
  background: var(--st-card-hover);
  color: var(--st-ink);
}
.segment-btn:active {
  border-color: var(--st-accent);
}
.segment-btn.active {
  background: var(--st-card);
  border-color: var(--st-line-strong);
  color: var(--st-ink-deep);
  font-weight: 700;
}
.segment-btn:focus-visible {
  outline: none;
  border-color: var(--st-accent);
  box-shadow: inset 0 0 0 1px var(--st-accent);
}
.seg-count {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 18px;
  height: 18px;
  padding: 0 5px;
  border-radius: 999px;
  background: var(--st-card-hover);
  color: var(--st-muted);
  font-size: 11.5px;
  font-weight: 700;
  font-variant-numeric: tabular-nums;
}
.seg-count.is-warn {
  background: var(--st-warn-bg);
  color: var(--st-warn-ink);
}
.feedback {
  margin: 12px 0 0;
  padding: 9px 12px;
  border-radius: 10px;
  font-size: 13.5px;
  line-height: 1.5;
}
.feedback.error {
  background: var(--st-bad-bg);
  color: var(--st-bad-ink);
}
.feedback.note {
  background: var(--st-good-bg);
  color: var(--st-good-ink);
}
.loading-box,
.empty-box {
  margin-top: 16px;
  padding: 20px 18px;
  border: 1px dashed var(--st-line-strong);
  border-radius: 12px;
  background: var(--st-card-soft);
  color: var(--st-muted);
  font-size: 13.5px;
  line-height: 1.6;
}
.empty-box strong {
  display: block;
  color: var(--st-ink-deep);
  font-size: 14.5px;
  margin-bottom: 4px;
}
.empty-box p {
  margin: 0;
}
.mod-list {
  list-style: none;
  margin: 16px 0 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.mod-item {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 14px 18px;
  padding: 14px 16px;
  border: 1px solid var(--st-line);
  border-radius: 12px;
  background: var(--st-card-soft);
}
.item-main {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 6px;
}
.item-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px 8px;
}
.repo-name {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  color: var(--st-ink-deep);
  font-size: 15px;
  font-weight: 700;
  text-decoration: none;
  overflow-wrap: anywhere;
}
.repo-name:hover {
  color: var(--st-link);
  text-decoration: underline;
  text-underline-offset: 3px;
}
.meta-badge {
  display: inline-flex;
  align-items: center;
  padding: 2px 8px;
  border-radius: 999px;
  font-size: 11.5px;
  font-weight: 650;
  white-space: nowrap;
}
.badge-auto {
  background: var(--st-pill-bg);
  color: var(--st-pill-ink);
}
.badge-manual {
  background: var(--st-card-hover);
  color: var(--st-muted);
}
.badge-live {
  background: var(--st-warn-bg);
  color: var(--st-warn-ink);
}
.signal-row {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}
.signal-pill {
  display: inline-flex;
  align-items: center;
  padding: 2px 8px;
  border-radius: 6px;
  background: var(--st-bad-bg);
  color: var(--st-bad-ink);
  font-size: 12px;
  font-weight: 600;
}
.item-summary {
  margin: 0;
  font-size: 13.5px;
  line-height: 1.55;
  color: var(--st-ink);
  overflow-wrap: anywhere;
}
.item-meta {
  margin: 0;
  display: flex;
  flex-wrap: wrap;
  gap: 4px 12px;
  font-size: 12px;
  color: var(--st-muted);
  font-variant-numeric: tabular-nums;
}
.item-note {
  margin: 0;
  font-size: 12.5px;
  color: var(--st-muted);
  overflow-wrap: anywhere;
}
.item-actions {
  flex-shrink: 0;
  display: flex;
  align-items: center;
  gap: 8px;
}
.action-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-height: 36px;
  padding: 0 14px;
  border-radius: 9px;
  border: 1px solid var(--st-line-strong);
  background: var(--st-card);
  color: var(--st-ink);
  font-family: inherit;
  font-size: 13px;
  font-weight: 650;
  white-space: nowrap;
  cursor: pointer;
  transition:
    background-color 0.14s ease,
    border-color 0.14s ease;
}
.action-btn:hover:not(:disabled) {
  background: var(--st-card-hover);
}
.action-btn:active:not(:disabled) {
  border-color: var(--st-accent);
}
.action-btn:focus-visible {
  outline: none;
  border-color: var(--st-accent);
  box-shadow: inset 0 0 0 1px var(--st-accent);
}
.action-btn:disabled {
  opacity: 0.6;
  cursor: not-allowed;
}
.btn-block {
  border-color: var(--st-bad-ink);
  background: var(--st-bad-bg);
  color: var(--st-bad-ink);
}
.btn-block:hover:not(:disabled) {
  filter: brightness(0.96);
}
.btn-approve,
.btn-restore {
  border-color: var(--st-good-ink);
  background: var(--st-good-bg);
  color: var(--st-good-ink);
}
.pager {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 12px;
  margin-top: 16px;
}
.pager-info {
  font-size: 13px;
  color: var(--st-muted);
  font-variant-numeric: tabular-nums;
}
.manual-form {
  display: flex;
  flex-direction: column;
  gap: 14px;
}
.dialog-hint {
  margin: 0;
  font-size: 13.5px;
  line-height: 1.6;
  color: var(--st-muted);
}
.field {
  display: flex;
  flex-direction: column;
  gap: 6px;
}
.field-label {
  font-size: 13px;
  font-weight: 600;
  color: var(--st-ink-deep);
}
.field-input {
  width: 100%;
  box-sizing: border-box;
  min-height: 40px;
  padding: 8px 12px;
  border: 1px solid var(--st-line-strong);
  border-radius: 9px;
  background: var(--st-card);
  color: var(--st-ink-deep);
  font-family: inherit;
  font-size: 14px;
  transition: border-color 0.14s ease;
}
.field-input:focus {
  outline: none;
  border-color: var(--st-accent);
  box-shadow: inset 0 0 0 1px var(--st-accent);
}
.field-error {
  margin: 0;
  font-size: 13px;
  color: var(--st-bad-ink);
}
.dialog-actions {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
}
@media (max-width: 640px) {
  .head-actions {
    width: 100%;
  }
  .segment-switch {
    width: 100%;
  }
  .segment-btn {
    flex: 1;
    min-height: 40px;
    padding: 0 6px;
    font-size: 12.5px;
  }
  .mod-item {
    flex-direction: column;
    padding: 12px 14px;
  }
  .item-actions {
    width: 100%;
  }
  .action-btn {
    flex: 1;
    min-height: 44px;
  }
}
</style>
