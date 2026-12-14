import { apiRequest } from './index'
import { choice, date, instant, list, object, optional, text, truth, whole } from './trendCodec'

export const trendModerationStatuses = ['PENDING_REVIEW', 'BLOCKED', 'APPROVED'] as const
export type TrendModerationStatus = (typeof trendModerationStatuses)[number]

export const trendModerationSources = ['AUTO_RULE', 'MANUAL'] as const
export type TrendModerationSource = (typeof trendModerationSources)[number]

export type TrendModerationAction = 'BLOCK' | 'APPROVE' | 'UNBLOCK'

export interface TrendModerationItem {
  repoKey: string
  repositoryId: string | null
  fullName: string
  repoUrl: string
  status: TrendModerationStatus
  detectSource: TrendModerationSource
  matchedSignals: string | null
  note: string | null
  firstSeenDate: string | null
  latestPeriodDate: string | null
  oneLiner: string | null
  description: string | null
  createdAt: string
  updatedAt: string
  reviewedAt: string | null
}

export interface TrendModerationList {
  tableAvailable: boolean
  pendingCount: number
  blockedCount: number
  approvedCount: number
  status: TrendModerationStatus
  page: number
  size: number
  total: number
  hasMore: boolean
  items: TrendModerationItem[]
}

export interface TrendModerationDecisionRequest {
  repoKey?: string
  repositoryId?: string | null
  fullName?: string
  action: TrendModerationAction
  note?: string
}

export interface TrendModerationDecisionResult {
  tableAvailable: boolean
  status: TrendModerationStatus
  repoKey: string
  fullName: string
  pendingCount: number
  blockedCount: number
  approvedCount: number
  message: string
}

export interface TrendModerationScanResult {
  tableAvailable: boolean
  catalogAvailable: boolean
  scannedCount: number
  newlyFlaggedCount: number
  alreadyTrackedCount: number
  pendingCount: number
  message: string
}

function moderationItem(value: unknown): TrendModerationItem {
  const row = object(value)
  return {
    repoKey: text(row.repoKey),
    repositoryId: optional(row.repositoryId, text),
    fullName: text(row.fullName),
    repoUrl: text(row.repoUrl),
    status: choice(row.status, trendModerationStatuses),
    detectSource: choice(row.detectSource, trendModerationSources),
    matchedSignals: optional(row.matchedSignals, text),
    note: optional(row.note, text),
    firstSeenDate: optional(row.firstSeenDate, date),
    latestPeriodDate: optional(row.latestPeriodDate, date),
    oneLiner: optional(row.oneLiner, text),
    description: optional(row.description, text),
    createdAt: instant(row.createdAt),
    updatedAt: instant(row.updatedAt),
    reviewedAt: optional(row.reviewedAt, instant),
  }
}

function moderationList(value: unknown): TrendModerationList {
  const row = object(value)
  return {
    tableAvailable: truth(row.tableAvailable),
    pendingCount: whole(row.pendingCount),
    blockedCount: whole(row.blockedCount),
    approvedCount: whole(row.approvedCount),
    status: choice(row.status, trendModerationStatuses),
    page: whole(row.page),
    size: whole(row.size),
    total: whole(row.total),
    hasMore: truth(row.hasMore),
    items: list(row.items, 50, moderationItem),
  }
}

function moderationDecisionResult(value: unknown): TrendModerationDecisionResult {
  const row = object(value)
  return {
    tableAvailable: truth(row.tableAvailable),
    status: choice(row.status, trendModerationStatuses),
    repoKey: text(row.repoKey),
    fullName: text(row.fullName),
    pendingCount: whole(row.pendingCount),
    blockedCount: whole(row.blockedCount),
    approvedCount: whole(row.approvedCount),
    message: text(row.message),
  }
}

function moderationScanResult(value: unknown): TrendModerationScanResult {
  const row = object(value)
  return {
    tableAvailable: truth(row.tableAvailable),
    catalogAvailable: truth(row.catalogAvailable),
    scannedCount: whole(row.scannedCount),
    newlyFlaggedCount: whole(row.newlyFlaggedCount),
    alreadyTrackedCount: whole(row.alreadyTrackedCount),
    pendingCount: whole(row.pendingCount),
    message: text(row.message),
  }
}

/** 屋主分页查询内容治理队列与三态计数（旧库未迁 007 时安全返回 tableAvailable=false）。 */
export function getTrendModerationList(
  token: string,
  options?: { status?: TrendModerationStatus; page?: number; size?: number },
  signal?: AbortSignal,
): Promise<TrendModerationList> {
  const params: Record<string, string | number> = {}
  if (options?.status) params.status = options.status
  if (options?.page) params.page = options.page
  if (options?.size) params.size = options.size
  return apiRequest({ url: '/manage/trend/moderation', params, signal }, moderationList, token)
}

/** 屋主执行屏蔽隐藏、保留放行或取消屏蔽决定（同步刷新全站公开只读热缓存）。 */
export function submitTrendModerationDecision(
  token: string,
  payload: TrendModerationDecisionRequest,
  signal?: AbortSignal,
): Promise<TrendModerationDecisionResult> {
  return apiRequest(
    {
      url: '/manage/trend/moderation/decision',
      method: 'POST',
      data: payload,
      signal,
    },
    moderationDecisionResult,
    token,
  )
}

/** 屋主一键扫描存量项目目录，仅将命中的未处理仓送入待核查队列（0 元、零删数据）。 */
export function scanTrendExistingRepos(
  token: string,
  signal?: AbortSignal,
): Promise<TrendModerationScanResult> {
  return apiRequest(
    {
      url: '/manage/trend/moderation/scan-existing',
      method: 'POST',
      data: {},
      signal,
    },
    moderationScanResult,
    token,
  )
}
