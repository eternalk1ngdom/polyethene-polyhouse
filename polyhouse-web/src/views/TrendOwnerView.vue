<script setup lang="ts">
import { computed, ref } from 'vue'
import { RouterLink, useRoute, useRouter } from 'vue-router'
import { ElButton, ElIcon } from 'element-plus'
import { Back, Refresh, Right } from '@element-plus/icons-vue'
import { starTide } from '../config/starTide'
import TrendTaskProgress from '../features/trend/TrendTaskProgress.vue'
import TrendScheduleCard from '../features/trend/TrendScheduleCard.vue'
import TrendBriefingControl from '../features/trend/TrendBriefingControl.vue'
import TrendPeriodBoardControl from '../features/trend/TrendPeriodBoardControl.vue'
import {
  buildOwnerOverviewCards,
  OWNER_CONSOLE_TABS,
  resolveOwnerConsoleTab,
  type OwnerConsoleTab,
} from '../features/trend/ownerConsole'
import { useTrendOwner } from '../features/trend/useTrendOwner'
import { usesExternalLoginApi } from '../api/loginReadiness'
import { useAccountUiStore } from '../stores/useAccountUiStore'
import { useServiceWakeStore } from '../stores/useServiceWakeStore'
import { useUserStore } from '../stores/useUserStore'

const route = useRoute()
const router = useRouter()
const user = useUserStore()
const accountUi = useAccountUiStore()
const serviceWake = useServiceWakeStore()

async function retryConnection(): Promise<void> {
  if (usesExternalLoginApi()) {
    const ready = await serviceWake.retryWake()
    if (ready && user.status === 'unavailable') await user.restoreSession()
    return
  }
  await user.restoreSession()
}
const {
  allowed,
  job,
  briefing,
  briefingPeriodKey,
  scheduleStatus,
  periodBoardStatus,
  intent,
  knownJobId,
  jobBusy,
  briefingBusy,
  briefingRechecking,
  scheduleBusy,
  scheduleToggling,
  briefingGenerating,
  periodBoardBusy,
  periodBoardSyncingType,
  jobError,
  briefingError,
  scheduleError,
  periodBoardError,
  submissionNote,
  briefingNote,
  periodBoardNote,
  active,
  waiting,
  jobQueryWaiting,
  briefingWaiting,
  refreshJob,
  selectJob,
  submit,
  refreshBriefing,
  refreshScheduleStatus,
  toggleSchedulePaused,
  generateBriefing,
  refreshPeriodBoardStatus,
  syncPeriodBoard,
} = useTrendOwner()

const activeTab = computed<OwnerConsoleTab>(() => resolveOwnerConsoleTab(route.query.tab))
const taskExpandTrigger = ref(0)
const tabButtons = ref<Array<HTMLButtonElement | null>>([])

/** 内容治理队列接入前先返回 0 与未启用占位，G3 接入服务端真实待核查计数后自动点亮徽标。 */
const pendingModerationCount = computed(() => 0)
const moderationAvailable = computed(() => false)

const selectedJobId = computed(() => (intent.value ? null : (job.value?.jobId ?? knownJobId.value)))

const overviewCards = computed(() =>
  buildOwnerOverviewCards({
    job: intent.value ? null : job.value,
    scheduleStatus: scheduleStatus.value,
    periodBoardStatus: periodBoardStatus.value,
    pendingModerationCount: pendingModerationCount.value,
    moderationAvailable: moderationAvailable.value,
  }),
)

/** 仅查看今日且今日自动日报已发布、开启自动串联简报但本期简报暂未落库时，在简报卡给出清晰解释。 */
const autoBriefingMissingHint = computed(
  () =>
    !briefingRechecking.value &&
    (!briefingPeriodKey.value || briefingPeriodKey.value === scheduleStatus.value?.todayDate) &&
    scheduleStatus.value?.todayStatus === 'PUBLISHED_AUTO' &&
    scheduleStatus.value.briefingAutoEnabled &&
    briefing.value?.status === 'ABSENT' &&
    briefing.value.eligible &&
    briefing.value.anchorDate === scheduleStatus.value.todayDate,
)

function switchTab(nextTab: OwnerConsoleTab): void {
  if (activeTab.value === nextTab && (nextTab !== 'publish' || !route.query.tab)) return
  const nextQuery = { ...route.query }
  if (nextTab === 'publish') {
    delete nextQuery.tab
  } else {
    nextQuery.tab = nextTab
  }
  void router.push({ query: nextQuery })
}

function setTabButtonRef(index: number, el: unknown): void {
  if (el && typeof el === 'object' && 'focus' in el && typeof (el as { focus?: unknown }).focus === 'function') {
    tabButtons.value[index] = el as HTMLButtonElement
    return
  }
  tabButtons.value[index] = null
}

function handleTabKeydown(index: number, event: KeyboardEvent): void {
  let targetIndex: number | null = null
  if (event.key === 'ArrowRight') targetIndex = (index + 1) % OWNER_CONSOLE_TABS.length
  else if (event.key === 'ArrowLeft')
    targetIndex = (index - 1 + OWNER_CONSOLE_TABS.length) % OWNER_CONSOLE_TABS.length
  else if (event.key === 'Home') targetIndex = 0
  else if (event.key === 'End') targetIndex = OWNER_CONSOLE_TABS.length - 1
  if (targetIndex === null) return
  event.preventDefault()
  const target = OWNER_CONSOLE_TABS[targetIndex]
  if (!target) return
  switchTab(target.id)
  tabButtons.value[targetIndex]?.focus()
}

function handleSelectHistoryJob(jobId: string): void {
  void selectJob(jobId)
  taskExpandTrigger.value += 1
  switchTab('publish')
}
</script>

<template>
  <div class="owner-page">
    <div class="sheet">
      <RouterLink :to="starTide.route" class="back">
        <ElIcon aria-hidden="true"><Back /></ElIcon> 返回星潮日刊
      </RouterLink>
      <header class="masthead" :class="{ 'has-actions': allowed }">
        <div class="mast-main">
          <h1>星潮发布台 <em lang="en">StarTide</em></h1>
          <p v-if="allowed" id="update-hint" class="mast-sub">
            更新今天的 GitHub 日报与周/月刊采编 · 启用 AI 解读时可能产生费用
          </p>
          <p v-else class="mast-sub">GitHub 开源日报与近 7 日风口简报 · 屋主控制台</p>
        </div>
        <div v-if="allowed" class="mast-actions">
          <ElButton
            class="publish"
            type="primary"
            :icon="Refresh"
            :loading="jobBusy"
            :disabled="active || waiting"
            aria-describedby="update-hint"
            @click="submit"
          >
            {{
              waiting
                ? '更新冷却中'
                : active
                  ? '任务进行中'
                  : intent
                    ? '继续同一次更新'
                    : '更新本期日报'
            }}
          </ElButton>
        </div>
        <span class="mast-watermark" lang="en" aria-hidden="true">Console</span>
      </header>

      <p v-if="user.status === 'checking'" class="gate" role="status">正在核对登录状态…</p>
      <section v-else-if="!allowed" class="gate" aria-labelledby="owner-gate">
        <h2 id="owner-gate">屋主专用</h2>
        <p v-if="user.status === 'unavailable'">暂时无法核对会话，请重试连接。</p>
        <p v-else-if="user.requiresPasswordChange">请先修改初始密码。</p>
        <p v-else>请使用屋主账号登录。</p>
        <ElButton
          v-if="user.status === 'unavailable'"
          :loading="serviceWake.isWaking"
          @click="retryConnection()"
          >{{ serviceWake.isWaking ? '正在唤醒服务…' : '重试连接' }}</ElButton
        >
        <ElButton v-else-if="!user.isLoggedIn" @click="accountUi.openLogin">登录</ElButton>
      </section>

      <template v-else>
        <!-- 复用星潮阅读页同款一级底线 Tab 栏：高频发布 / 低频排期 / 偶发治理正交分层。 -->
        <nav class="owner-nav-bar" aria-label="星潮发布台分区">
          <div class="owner-nav-tabs" role="tablist" aria-label="星潮发布台分区">
            <button
              v-for="(tab, index) in OWNER_CONSOLE_TABS"
              :id="`owner-tab-${tab.id}`"
              :key="tab.id"
              :ref="(el) => setTabButtonRef(index, el)"
              type="button"
              role="tab"
              class="owner-nav-tab"
              :class="{ active: activeTab === tab.id }"
              :aria-selected="activeTab === tab.id"
              :aria-controls="`owner-panel-${tab.id}`"
              :tabindex="activeTab === tab.id ? 0 : -1"
              @click="switchTab(tab.id)"
              @keydown="handleTabKeydown(index, $event)"
            >
              <span>{{ tab.label }}</span>
              <span
                v-if="tab.id === 'moderation' && pendingModerationCount > 0"
                class="tab-badge"
                :aria-label="`${pendingModerationCount} 项待核查`"
              >
                {{ pendingModerationCount }}
              </span>
            </button>
          </div>
        </nav>

        <!-- Tab 1：日常发布（速览带 + 可折叠任务进度 + 周/月榜同步 + 7 日简报） -->
        <div
          v-if="activeTab === 'publish'"
          id="owner-panel-publish"
          role="tabpanel"
          aria-labelledby="owner-tab-publish"
          class="tab-panel"
        >
          <section class="overview-strip" aria-label="发布台状态速览">
            <article
              v-for="card in overviewCards"
              :key="card.id"
              class="overview-card"
              :class="{ 'is-alert': card.alert }"
            >
              <div class="overview-top">
                <span class="overview-label">{{ card.label }}</span>
                <button
                  v-if="card.targetTab && card.actionLabel"
                  type="button"
                  class="overview-link"
                  @click="switchTab(card.targetTab)"
                >
                  {{ card.actionLabel }}
                  <ElIcon aria-hidden="true"><Right /></ElIcon>
                </button>
              </div>
              <strong class="overview-value" :class="`tone-${card.tone}`">{{ card.value }}</strong>
              <span class="overview-hint">{{ card.hint }}</span>
            </article>
          </section>

          <TrendTaskProgress
            :job="intent ? null : job"
            :tracking="Boolean(intent || knownJobId)"
            :busy="jobBusy"
            :waiting="jobQueryWaiting"
            :error="jobError"
            :note="submissionNote"
            :collapsible="true"
            :expand-trigger="taskExpandTrigger"
            @refresh="refreshJob"
          />

          <TrendPeriodBoardControl
            :status="periodBoardStatus"
            :busy="periodBoardBusy"
            :syncing-type="periodBoardSyncingType"
            :error="periodBoardError"
            :note="periodBoardNote"
            @refresh="refreshPeriodBoardStatus"
            @sync="syncPeriodBoard"
          />

          <TrendBriefingControl
            :briefing="briefing"
            :busy="briefingBusy"
            :generating="briefingGenerating"
            :waiting="briefingWaiting"
            :rechecking="briefingRechecking"
            :auto-publish-missing-hint="autoBriefingMissingHint"
            :target-date="briefingPeriodKey ?? null"
            :error="briefingError"
            :note="briefingNote"
            @refresh="refreshBriefing"
            @generate="generateBriefing"
          />
        </div>

        <!-- Tab 2：自动调度（独立承载自动排期、急停开关与最近 5 次历史记录） -->
        <div
          v-else-if="activeTab === 'schedule'"
          id="owner-panel-schedule"
          role="tabpanel"
          aria-labelledby="owner-tab-schedule"
          class="tab-panel"
        >
          <TrendScheduleCard
            :status="scheduleStatus"
            :busy="scheduleBusy"
            :toggling="scheduleToggling"
            :selected-job-id="selectedJobId"
            :select-disabled="Boolean(intent)"
            :error="scheduleError"
            @refresh="refreshScheduleStatus"
            @toggle-pause="toggleSchedulePaused"
            @select-job="handleSelectHistoryJob"
          />
        </div>

        <!-- Tab 3：内容治理（0 元标旗待核查队列与屋主屏蔽管理） -->
        <div
          v-else
          id="owner-panel-moderation"
          role="tabpanel"
          aria-labelledby="owner-tab-moderation"
          class="tab-panel"
        >
          <section class="moderation-ready-panel" aria-labelledby="moderation-ready-title">
            <header class="moderation-ready-head">
              <div>
                <h2 id="moderation-ready-title">内容治理工作台</h2>
                <p class="moderation-ready-sub">
                  采用 0 元自动标旗入队、绝不默认误杀隐藏、由屋主最终拍板的克制治理策略。
                </p>
              </div>
              <span class="ready-pill">待接入 007 治理表</span>
            </header>
            <p class="moderation-ready-body">
              完成 007 内容治理表与后端治理服务接入后，这里将统一展示「待核查 / 已屏蔽 /
              已放行」队列，并支持一键扫描存量仓库与手动屏蔽恢复。
            </p>
          </section>
        </div>
      </template>
    </div>
  </div>
</template>

<style scoped>
.owner-page {
  color: var(--st-ink);
  background: var(--st-surface);
  padding: 12px 0 52px;
}
.sheet {
  width: min(1110px, calc(100% - 48px));
  margin: auto;
}
.back {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  min-height: 44px;
  color: var(--st-link);
  font-weight: 650;
}
.back:hover {
  text-decoration: underline;
  text-underline-offset: 3px;
}
.masthead {
  position: relative;
  isolation: isolate;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px 28px;
  width: 100%;
  min-height: clamp(132px, 12.5vw, 146px);
  padding: clamp(22px, 2.6vw, 32px) clamp(22px, 3.6vw, 40px);
  overflow: hidden;
  border-radius: 16px;
  border: 1px solid var(--st-line-strong);
  /* 晨雾弥散柔光（控制台略沉稳版）：暗色下自动切深海微光。 */
  background: var(--st-owner-masthead-bg);
  box-shadow: inset 0 1px 0 rgba(255, 255, 255, 0.18);
}
.mast-main {
  position: relative;
  z-index: 1;
  display: flex;
  flex-direction: column;
  gap: 8px;
  min-width: 0;
}
.masthead h1 {
  margin: 0;
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  gap: 4px 14px;
  color: var(--st-ink-deep);
  font:
    700 clamp(25px, 3.6vw, 44px)/1.12 'Songti SC',
    'STSong',
    'Noto Serif SC',
    Georgia,
    serif;
  letter-spacing: -0.015em;
}
.masthead h1 em {
  color: var(--st-link);
  font:
    italic 400 clamp(15px, 1.8vw, 22px)/1 Georgia,
    serif;
  letter-spacing: 0.01em;
}
.mast-sub {
  margin: 0;
  color: var(--st-muted);
  font-size: 13.5px;
  font-weight: 500;
  line-height: 1.5;
  letter-spacing: 0.015em;
}
.mast-actions {
  position: relative;
  z-index: 1;
  flex-shrink: 0;
  display: flex;
  align-items: center;
}
.mast-watermark {
  position: absolute;
  right: clamp(22px, 3.6vw, 40px);
  top: 50%;
  transform: translateY(-50%);
  z-index: 0;
  pointer-events: none;
  user-select: none;
  color: var(--st-ink-deep);
  opacity: 0.08;
  font:
    italic 400 clamp(40px, 5.2vw, 64px)/0.9 Georgia,
    'Times New Roman',
    serif;
  letter-spacing: -0.02em;
}
/* 屋主已登录态将水印移入主按钮左侧留白带，避免按钮与水印互相压盖。 */
.masthead.has-actions .mast-watermark {
  right: clamp(204px, 21vw, 236px);
  font-size: clamp(34px, 4.6vw, 60px);
  opacity: 0.075;
}
.publish {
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
  min-height: 44px;
  padding-inline: 20px;
  border-radius: 10px;
  white-space: nowrap;
}
/* 与星潮阅读页 .nav-bar / .nav-tab 同源的一级底线 3 分区导航。 */
.owner-nav-bar {
  display: flex;
  align-items: center;
  margin-top: 12px;
  border-bottom: 1px solid var(--st-line);
}
.owner-nav-tabs {
  display: flex;
  align-items: stretch;
  gap: 4px;
}
.owner-nav-tab {
  position: relative;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  min-height: 46px;
  padding: 0 16px;
  border: 0;
  border-radius: 8px 8px 0 0;
  background: transparent;
  color: var(--st-muted);
  font-family: inherit;
  font-size: 14.5px;
  font-weight: 600;
  white-space: nowrap;
  cursor: pointer;
  transition:
    color 0.14s ease,
    background-color 0.14s ease;
}
.owner-nav-tab:hover {
  color: var(--st-ink-deep);
  background: var(--st-card-soft);
}
.owner-nav-tab:active {
  background: var(--st-card-hover);
}
.owner-nav-tab.active {
  color: var(--st-ink-deep);
  font-weight: 700;
}
.owner-nav-tab.active::after {
  content: '';
  position: absolute;
  left: 10px;
  right: 10px;
  bottom: -1px;
  height: 2.5px;
  border-radius: 999px;
  background: var(--st-accent);
}
.owner-nav-tab:focus-visible {
  outline: none;
  box-shadow: inset 0 0 0 1.5px var(--st-accent);
}
.tab-badge {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 20px;
  height: 20px;
  padding: 0 6px;
  border-radius: 999px;
  background: var(--st-warn-bg);
  color: var(--st-warn-ink);
  border: 1px solid var(--st-warn-ink);
  font-size: 11.5px;
  font-weight: 700;
  line-height: 1;
  font-variant-numeric: tabular-nums;
}
.tab-panel {
  margin-top: 16px;
}
/* 4 格紧凑状态速览带：桌面 4 列，平板/手机 2×2。 */
.overview-strip {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px;
  margin-bottom: 16px;
}
.overview-card {
  display: flex;
  flex-direction: column;
  gap: 4px;
  min-width: 0;
  padding: 12px 14px;
  border: 1px solid var(--st-line);
  border-radius: 12px;
  background: var(--st-card);
  transition: border-color 0.14s ease;
}
.overview-card.is-alert {
  border-color: var(--st-warn-ink);
  background: var(--st-warn-bg);
}
.overview-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
}
.overview-label {
  font-size: 12.5px;
  color: var(--st-muted);
  font-weight: 550;
  white-space: nowrap;
}
.overview-link {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  padding: 2px 6px;
  margin: -2px -6px;
  border: 1px solid transparent;
  border-radius: 6px;
  background: transparent;
  color: var(--st-link);
  font-family: inherit;
  font-size: 12px;
  font-weight: 650;
  white-space: nowrap;
  cursor: pointer;
  transition:
    background-color 0.14s ease,
    border-color 0.14s ease;
}
.overview-link:hover {
  background: var(--st-card-hover);
}
.overview-link:active {
  border-color: var(--st-accent);
}
.overview-link:focus-visible {
  outline: none;
  border-color: var(--st-accent);
  box-shadow: inset 0 0 0 1px var(--st-accent);
}
.overview-value {
  font-size: 17px;
  font-weight: 700;
  line-height: 1.3;
  font-variant-numeric: tabular-nums;
  overflow-wrap: anywhere;
}
.overview-hint {
  font-size: 12px;
  line-height: 1.45;
  color: var(--st-muted);
  font-variant-numeric: tabular-nums;
  overflow-wrap: anywhere;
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
.moderation-ready-panel {
  border: 1px solid var(--st-line);
  border-radius: 14px;
  background: var(--st-card);
  padding: clamp(18px, 2.4vw, 26px);
}
.moderation-ready-head {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-start;
  justify-content: space-between;
  gap: 10px 16px;
}
.moderation-ready-head h2 {
  margin: 0;
  font-size: 20px;
  line-height: 1.3;
  color: var(--st-ink-deep);
}
.moderation-ready-sub {
  margin: 6px 0 0;
  font-size: 13.5px;
  color: var(--st-muted);
  line-height: 1.55;
}
.ready-pill {
  display: inline-flex;
  align-items: center;
  padding: 3px 10px;
  border-radius: 999px;
  background: var(--st-card-soft);
  color: var(--st-muted);
  font-size: 12px;
  font-weight: 650;
  white-space: nowrap;
}
.moderation-ready-body {
  margin: 14px 0 0;
  font-size: 14px;
  line-height: 1.65;
  color: var(--st-ink);
}
.gate {
  margin: 24px 0;
  padding: 20px;
  border: 1px solid var(--st-line);
  border-radius: 12px;
  background: var(--st-card);
}
.gate h2 {
  margin: 0;
}
@media (max-width: 960px) {
  .overview-strip {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
@media (max-width: 640px) {
  .sheet {
    width: calc(100% - 28px);
  }
  .masthead {
    flex-direction: column;
    align-items: flex-start;
    gap: 14px;
    min-height: 0;
    padding: 18px 18px 20px;
    border-radius: 14px;
  }
  .mast-main {
    gap: 6px;
  }
  .masthead h1 {
    gap: 2px 10px;
  }
  .mast-sub {
    font-size: 12.5px;
  }
  .mast-actions {
    width: 100%;
  }
  .mast-watermark {
    right: 14px;
    top: auto;
    bottom: 6px;
    transform: none;
    font-size: clamp(24px, 7.6vw, 34px);
    color: rgba(20, 47, 70, 0.05);
  }
  .masthead.has-actions .mast-watermark {
    right: 16px;
    bottom: 22px;
    font-size: clamp(26px, 8vw, 38px);
    color: rgba(20, 47, 70, 0.065);
  }
  .owner-nav-tabs {
    width: 100%;
    gap: 0;
  }
  .owner-nav-tab {
    flex: 1;
    min-height: 44px;
    padding: 0 8px;
    font-size: 14px;
  }
  .overview-strip {
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: 10px;
  }
  .overview-card {
    padding: 10px 12px;
  }
  .overview-value {
    font-size: 16px;
  }
}
</style>
