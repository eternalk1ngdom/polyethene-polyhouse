import { apiRequest } from './index'
import { choice, date, id, instant, list, object, optional, text, truth, whole } from './trendCodec'
import { trendPeriodBoardTypes, type TrendPeriodBoardType } from './trendReport'

const jobStates = ['QUEUED', 'RUNNING', 'SUCCEEDED', 'PARTIAL', 'FAILED', 'INTERRUPTED'] as const
const jobPhases = ['QUEUED', 'COLLECTING', 'ANALYZING', 'PUBLISHING', 'DONE'] as const
const scheduleTodayStatuses = [
  'DISABLED',
  'PAUSED',
  'WAITING_WINDOW',
  'CATCH_UP_PENDING',
  'RUNNING',
  'PUBLISHED_AUTO',
  'PUBLISHED_MANUAL',
  'RETRY_PENDING',
  'FAILED',
  'MISSED_WINDOW',
] as const

export type TrendScheduleTodayStatus = (typeof scheduleTodayStatuses)[number]

/** 屋主发布台「每日自动采集状态」只读视图。 */
export interface TrendScheduleStatus {
  moduleEnabled: boolean
  jobsEnabled: boolean
  scheduleEnabled: boolean
  schedulePaused: boolean
  catchUpToday: boolean
  briefingAutoEnabled: boolean
  aiReady: boolean
  dailyTime: string
  retryDelayMinutes: number
  todayDate: string
  todayStatus: TrendScheduleTodayStatus
  todayPublished: boolean
  recentJobs: TrendJob[]
}

export interface TrendJob {
  jobId: string
  state: (typeof jobStates)[number]
  phase: (typeof jobPhases)[number]
  aiRequested: boolean
  createdAt: string
  startedAt: string | null
  completedAt: string | null
  deadline: string
  reportId: string | null
  reason: string | null
  trigger: 'MANUAL' | 'SCHEDULED'
  summary: TrendPublicationSummary | null
}

export interface TrendPublicationSummary {
  total: number
  generated: number
  reused: number
  stale: number
  skipped: number
  missing: number
  rejected: number
  pending: number
  readmeAvailable: number
  eligible: number
  currentEligible: number
  missingDescription: number
}

export interface TrendJobSubmission {
  accepted: boolean
  replayed: boolean
  job: TrendJob
}

function publicationSummary(value: unknown): TrendPublicationSummary {
  const row = object(value)
  return {
    total: whole(row.total),
    generated: whole(row.generated),
    reused: whole(row.reused),
    stale: whole(row.stale),
    skipped: whole(row.skipped),
    missing: whole(row.missing),
    rejected: whole(row.rejected),
    pending: whole(row.pending),
    readmeAvailable: whole(row.readmeAvailable),
    eligible: whole(row.eligible),
    currentEligible: whole(row.currentEligible),
    missingDescription: whole(row.missingDescription),
  }
}

function job(value: unknown): TrendJob {
  const row = object(value)
  return {
    jobId: id(row.jobId),
    state: choice(row.state, jobStates),
    phase: choice(row.phase, jobPhases),
    aiRequested: truth(row.aiRequested),
    createdAt: instant(row.createdAt),
    startedAt: optional(row.startedAt, instant),
    completedAt: optional(row.completedAt, instant),
    deadline: instant(row.deadline),
    reportId: optional(row.reportId, id),
    reason: optional(row.reason, text),
    trigger: choice(row.trigger, ['MANUAL', 'SCHEDULED']),
    summary: optional(row.summary, publicationSummary),
  }
}

function submission(value: unknown): TrendJobSubmission {
  const row = object(value)
  return { accepted: truth(row.accepted), replayed: truth(row.replayed), job: job(row.job) }
}

/** 同一操作使用原编号重试，后台决定是否受理或回送已有任务。 */
export function submitTrendJob(
  token: string,
  requestId: string,
  signal?: AbortSignal,
): Promise<TrendJobSubmission> {
  return apiRequest(
    { url: '/manage/trend/jobs', method: 'POST', data: { requestId }, signal },
    submission,
    token,
  )
}

/** 按已知任务编号读取实际阶段。 */
export function getTrendJob(token: string, jobId: string, signal?: AbortSignal): Promise<TrendJob> {
  return apiRequest({ url: '/manage/trend/jobs', params: { jobId }, signal }, job, token)
}

function scheduleStatus(value: unknown): TrendScheduleStatus {
  const row = object(value)
  return {
    moduleEnabled: truth(row.moduleEnabled),
    jobsEnabled: truth(row.jobsEnabled),
    scheduleEnabled: truth(row.scheduleEnabled),
    schedulePaused:
      row.schedulePaused === undefined || row.schedulePaused === null
        ? false
        : truth(row.schedulePaused),
    catchUpToday:
      row.catchUpToday === undefined || row.catchUpToday === null ? false : truth(row.catchUpToday),
    briefingAutoEnabled: truth(row.briefingAutoEnabled),
    aiReady: truth(row.aiReady),
    dailyTime: text(row.dailyTime),
    retryDelayMinutes: whole(row.retryDelayMinutes),
    todayDate: date(row.todayDate),
    todayStatus: choice(row.todayStatus, scheduleTodayStatuses),
    todayPublished: truth(row.todayPublished),
    recentJobs: list(row.recentJobs, 5, job),
  }
}

/** 屋主只读查询每日自动采集开关、今日受理状态与最近 5 条任务记录。 */
export function getTrendScheduleStatus(
  token: string,
  signal?: AbortSignal,
): Promise<TrendScheduleStatus> {
  return apiRequest({ url: '/manage/trend/jobs/schedule', signal }, scheduleStatus, token)
}

/** 屋主人工急停或恢复每日自动采集；仅在服务端总闸开启时生效。 */
export function setTrendSchedulePaused(
  token: string,
  paused: boolean,
  signal?: AbortSignal,
): Promise<TrendScheduleStatus> {
  return apiRequest(
    { url: '/manage/trend/jobs/schedule/pause', method: 'POST', data: { paused }, signal },
    scheduleStatus,
    token,
  )
}

/** 单期官方周/月榜轻量摘要。 */
export interface TrendPeriodBoardSummary {
  boardType: TrendPeriodBoardType
  periodKey: string
  capturedAt: string
  publishedAt: string
  itemCount: number
  reusedInsightCount: number
  freshInsightCount: number
  newFaceCount: number
}

/** 屋主发布台「官方周/月榜同步」只读状态视图。 */
export interface TrendPeriodBoardAdminStatus {
  tableAvailable: boolean
  moduleEnabled: boolean
  autoEnabled: boolean
  autoConfigured: boolean
  schedulePaused: boolean
  maxNewInsightsPerRun: number
  currentWeeklyPeriod: string
  currentMonthlyPeriod: string
  latestWeekly: TrendPeriodBoardSummary | null
  latestMonthly: TrendPeriodBoardSummary | null
}

const periodBoardSyncOutcomes = ['PUBLISHED', 'ALREADY_EXISTS', 'UNAVAILABLE'] as const
export type TrendPeriodBoardSyncOutcome = (typeof periodBoardSyncOutcomes)[number]

/** 屋主手动触发官方周/月榜采编后的回执视图。 */
export interface TrendPeriodBoardSyncResult {
  outcome: TrendPeriodBoardSyncOutcome
  message: string
  summary: TrendPeriodBoardSummary | null
}

function periodBoardSummary(value: unknown): TrendPeriodBoardSummary {
  const row = object(value)
  return {
    boardType: choice(row.boardType, trendPeriodBoardTypes),
    periodKey: text(row.periodKey),
    capturedAt: instant(row.capturedAt),
    publishedAt: instant(row.publishedAt),
    itemCount: whole(row.itemCount),
    reusedInsightCount: whole(row.reusedInsightCount),
    freshInsightCount: whole(row.freshInsightCount),
    newFaceCount: whole(row.newFaceCount),
  }
}

function periodBoardAdminStatus(value: unknown): TrendPeriodBoardAdminStatus {
  const row = object(value)
  return {
    tableAvailable: truth(row.tableAvailable),
    moduleEnabled: truth(row.moduleEnabled),
    autoEnabled: truth(row.autoEnabled),
    autoConfigured: truth(row.autoConfigured),
    schedulePaused: truth(row.schedulePaused),
    maxNewInsightsPerRun: whole(row.maxNewInsightsPerRun),
    currentWeeklyPeriod: text(row.currentWeeklyPeriod),
    currentMonthlyPeriod: text(row.currentMonthlyPeriod),
    latestWeekly: optional(row.latestWeekly, periodBoardSummary),
    latestMonthly: optional(row.latestMonthly, periodBoardSummary),
  }
}

function periodBoardSyncResult(value: unknown): TrendPeriodBoardSyncResult {
  const row = object(value)
  return {
    outcome: choice(row.outcome, periodBoardSyncOutcomes),
    message: text(row.message),
    summary: optional(row.summary, periodBoardSummary),
  }
}

/** 屋主只读查询官方周/月榜同步状态、最近期号与复用统计。 */
export function getTrendPeriodBoardStatus(
  token: string,
  signal?: AbortSignal,
): Promise<TrendPeriodBoardAdminStatus> {
  return apiRequest(
    { url: '/manage/trend/period-boards/status', signal },
    periodBoardAdminStatus,
    token,
  )
}

/** 周/月榜采编与缺稿补读需串行拉取 README 并调用模型（最多 25 仓），独立放宽至 180 秒避免 12 秒全局默认超时误断。 */
const PERIOD_BOARD_SYNC_TIMEOUT_MS = 180_000

/** 屋主手动立即采编或原位补齐当期周榜/月榜（同周期幂等防重，共享 10 元月预算硬锁）。 */
export function syncTrendPeriodBoard(
  token: string,
  boardType: TrendPeriodBoardType,
  signal?: AbortSignal,
): Promise<TrendPeriodBoardSyncResult> {
  return apiRequest(
    {
      url: '/manage/trend/period-boards/sync',
      method: 'POST',
      data: { boardType },
      signal,
      timeout: PERIOD_BOARD_SYNC_TIMEOUT_MS,
    },
    periodBoardSyncResult,
    token,
  )
}
