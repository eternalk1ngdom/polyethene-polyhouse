import { apiRequest } from './index'
import {
  choice,
  date,
  id,
  instant,
  list,
  nonNegativeNumber,
  object,
  optional,
  ratio,
  repoIdentity,
  signedInt,
  signedNumber,
  signedRatio,
  text,
  truth,
  whole,
} from './trendCodec'

/** 解读与 GitHub 原始资料分别展示，未知字段保留缺失状态。 */
export interface TrendInsight {
  category: string
  definition: string
  painPoint: string
  comparison: string | null
  highlights: string[]
  documentedLimitations: string[]
  inferredRisks: string[]
  /** 单独标注的 AI 技术风向观察；旧版本归档或材料不足时为 null。 */
  trendSignal: string | null
  /** GitHub 原始简介的简明中文译文；原简介为空、本身为中文或旧版本归档时为 null。 */
  descriptionZh: string | null
  analyzedAt: string
  readmeVersion: string
  model: string
  ruleVersion: string
}

const presenceStatuses = ['NEW', 'NEW_TOP', 'RETURNING', 'STREAK'] as const

export type TrendPresenceStatus = (typeof presenceStatuses)[number]

/** 单个项目相对前 7 日已发布快照实时计算的榜上异动信号。 */
export interface TrendPresence {
  status: TrendPresenceStatus
  streakDays: number
  previousRank: number | null
  rankDelta: number | null
}

/** 上一已发布日在榜、当期退榜的项目速览。 */
export interface TrendDroppedProject {
  previousRank: number
  repositoryId: string | null
  fullName: string
  repoUrl: string
  primaryLanguage: string | null
  category: string | null
  previousStarsAdded: number | null
}

/** 当期日榜相对前 7 日已发布快照的异动汇总；无前序历史时为 null。 */
export interface TrendPresenceSummary {
  previousDate: string
  lookbackDays: number
  newCount: number
  newTopCount: number
  returningCount: number
  streakCount: number
  droppedItems: TrendDroppedProject[]
}

export interface TrendProject {
  rankNum: number
  repositoryId: string | null
  fullName: string
  repoUrl: string
  description: string | null
  primaryLanguage: string | null
  totalStars: number | null
  starsAdded: number | null
  forksCount: number | null
  license: string | null
  archived: boolean | null
  repoType: string
  classificationReason: string
  metadataStatus: string
  readmeStatus: string
  insightStatus: string
  insightReason: string | null
  insight: TrendInsight | null
  presence: TrendPresence | null
  /** 服务端单一权威规则 TrendRisingStarRule 判定的早期潜力仓标记；旧后端缺字段默认 false。 */
  risingStar: boolean
}

const repoHistoryStatuses = ['READY', 'NOT_FOUND', 'INDEX_UNAVAILABLE'] as const

export type TrendRepoHistoryStatus = (typeof repoHistoryStatuses)[number]

/** 单项目站内历史轨迹单个日期节点。 */
export interface TrendRepoHistoryPoint {
  periodDate: string
  fullName: string
  rankNum: number
  starsAdded: number | null
  totalStars: number | null
  boardStatus: TrendBoardStatus
  duplicateOfDate: string | null
  risingStar: boolean
}

/** 单项目站内上榜历史轨迹只读视图。 */
export interface TrendRepoHistory {
  status: TrendRepoHistoryStatus
  fullName: string
  effectiveDays: number
  firstDate: string | null
  latestDate: string | null
  bestRank: number | null
  peakStarsAdded: number | null
  latestTotalStars: number | null
  risingStar: boolean
  appearances: TrendRepoHistoryPoint[]
}

const archiveSearchStatuses = ['READY', 'INDEX_UNAVAILABLE'] as const
export type TrendArchiveSearchStatus = (typeof archiveSearchStatuses)[number]

export const trendArchiveSorts = ['latest', 'days', 'peak_stars', 'total_stars'] as const
export type TrendArchiveSort = (typeof trendArchiveSorts)[number]

/** 全站「开源资料库」查询参数。 */
export interface TrendArchiveSearchParams {
  q?: string
  cat?: string
  lang?: string
  risingOnly?: boolean
  sort?: TrendArchiveSort
  page?: number
  size?: number
}

export interface TrendArchiveLanguageOption {
  language: string
  count: number
}

export interface TrendArchiveCategoryOption {
  category: string
  count: number
}

/** 全站「开源资料库」去重项目卡片。 */
export interface TrendArchiveSearchItem {
  fullName: string
  repositoryId: string | null
  repoUrl: string
  firstPeriodDate: string
  latestPeriodDate: string
  effectiveDays: number
  bestRank: number
  latestRank: number
  peakStarsAdded: number | null
  latestTotalStars: number | null
  primaryLanguage: string | null
  latestCategory: string | null
  hasInsight: boolean
  risingStar: boolean
  latestDefinition: string | null
  description: string | null
}

/** 全站「开源资料库」分页检索结果。 */
export interface TrendArchiveSearchResult {
  status: TrendArchiveSearchStatus
  catalogTotal: number
  matchedTotal: number
  latestDate: string | null
  page: number
  size: number
  hasMore: boolean
  languages: TrendArchiveLanguageOption[]
  categories: TrendArchiveCategoryOption[]
  items: TrendArchiveSearchItem[]
}

const boardStatuses = ['UPDATED', 'UNCHANGED'] as const

export type TrendBoardStatus = (typeof boardStatuses)[number]

/** 单期已发布日报的榜单变动状态，供日历区分更新日与严格同榜日。 */
export interface TrendPeriodStatus {
  date: string
  status: TrendBoardStatus
  duplicateOfDate: string | null
}

export interface TrendReport {
  reportId: string
  periodType: 'DAILY'
  periodKey: string
  capturedAt: string
  publishedAt: string
  sourceUrl: string
  insightComplete: boolean
  items: TrendProject[]
  presenceSummary: TrendPresenceSummary | null
  /** 当期相对前序已发布日报的榜单变动状态（UPDATED / UNCHANGED），无基线或旧后端为 null。 */
  boardStatus: TrendBoardStatus | null
  /** 仅 boardStatus === 'UNCHANGED' 时非空，指向本轮连续同榜的首发有效更新日。 */
  duplicateOfDate: string | null
}

export interface TrendPeriods {
  periodType: 'DAILY'
  items: string[]
  nextBefore: string | null
  earliestDate: string | null
  latestDate: string | null
  /** 可选的逐期榜单变动状态列表；旧库未迁移或无指纹数据时为空数组。 */
  periodStatuses: TrendPeriodStatus[]
}

const windowSampleStatuses = ['INSUFFICIENT', 'LIMITED', 'SUFFICIENT'] as const

export type TrendWindowSampleStatus = (typeof windowSampleStatuses)[number]

/** 锚点当日的分母与分类覆盖摘要。 */
export interface TrendWindowAnchorSummary {
  totalItems: number
  classifiedItems: number
  unclassifiedItems: number
  docListItems: number
  missingInsightItems: number
}

/** 7 日去重仓库池的分母与资料质量摘要。 */
export interface TrendWindowSummary {
  uniqueRepoCount: number
  totalAppearances: number
  classifiedRepoCount: number
  unclassifiedRepoCount: number
  docListRepoCount: number
  missingInsightRepoCount: number
  starsKnownRepoCount: number
  staleClassifiedRepoCount: number
  oldestStaleAnalyzedAt: string | null
  unverifiedIdentityCount: number
  radar3ReadyCount: number
}

/** 窗口内单个自然日的样本脉搏节点（按时间轴升序）。 */
export interface TrendWindowDailyPulse {
  date: string
  status: 'UPDATED' | 'UNCHANGED' | 'MISSING'
  duplicateOfDate: string | null
  itemCount: number
  newFaceCount: number | null
}

/** 单个仓库在窗口内某一有效更新日的上榜轨迹节点。 */
export interface TrendWindowAppearancePoint {
  date: string
  rankNum: number
  starsAdded: number | null
}

/** 分类下可供核对的代表仓库摘要。 */
export interface TrendWindowSampleRepo {
  repositoryId: string | null
  identityVerified: boolean
  fullName: string
  repoUrl: string
  inAnchorDay: boolean
  appearanceDays: number
  latestRank: number
  latestStarsAdded: number | null
  /** 窗口内最近一次上榜的有效更新日期（YYYY-MM-DD），支持全历史站内中文精读直达。 */
  latestAppearedDate: string | null
}

/** 单个技术分类在 7 日窗口与锚点当日的确定性聚合结果。 */
export interface TrendWindowCategoryStat {
  category: string
  anchorDayCount: number
  anchorDayShare: number | null
  windowUniqueCount: number
  windowAppearances: number
  windowShare: number | null
  shareDelta: number | null
  starsSampleCount: number
  medianStarsAdded: number | null
  maxRepoStarsAdded: number | null
  staleClassifiedCount: number
  oldestStaleAnalyzedAt: string | null
  sampleRepos: TrendWindowSampleRepo[]
}

/** 窗口内多日重复上榜仓库的观察条目。 */
export interface TrendWindowRecurringRepo {
  repositoryId: string | null
  identityVerified: boolean
  fullName: string
  repoUrl: string
  inAnchorDay: boolean
  category: string | null
  definition: string | null
  appearanceDays: number
  consecutiveDays: number
  anchorStreakDays: number
  latestRank: number
  bestRank: number
  latestStarsAdded: number | null
  medianStarsAdded: number | null
  appearedDates: string[]
  insightStatus: string
  insightAnalyzedAt: string | null
  /** 窗口内最近一次上榜的有效更新日期（YYYY-MM-DD），支持全历史站内中文精读直达。 */
  latestAppearedDate: string | null
  /** 按日期升序排列的每日在榜轨迹（含当日名次与涨星），供轨迹点阵悬停读取。 */
  appearedHistory: TrendWindowAppearancePoint[]
}

/** 窗口内爆发黑马仓库条目（与多日上榜前排严格零重复互补）。 */
export interface TrendWindowBreakoutRepo {
  repositoryId: string | null
  identityVerified: boolean
  fullName: string
  repoUrl: string
  inAnchorDay: boolean
  primaryLanguage: string | null
  category: string | null
  definition: string | null
  appearanceDays: number
  bestRank: number
  peakDate: string
  peakStarsAdded: number | null
  latestAppearedDate: string
}

/** 窗口内全部去重仓库的主编程语言分布条目（覆盖未解读与资料清单项目）。 */
export interface TrendWindowLanguageStat {
  language: string | null
  windowUniqueCount: number
  windowAppearances: number
  windowShare: number | null
}

/** 单个技术分类相对无重叠上期有效窗的周环比变化。 */
export interface TrendWindowCategoryComparison {
  category: string
  previousUniqueCount: number
  previousShare: number | null
  shareDelta: number | null
}

/** 紧邻且与本期严格零重叠的上期有效窗周环比对比视图；上期不足 3 份有效更新时为 null。 */
export interface TrendWindowPreviousComparison {
  windowStart: string
  windowEnd: string
  effectiveDays: number
  uniqueRepoCount: number
  uniqueRepoDelta: number
  uniqueRepoDeltaRate: number | null
  classifiedRepoCount: number
  turnoverRate: number | null
  turnoverRateDelta: number | null
  categoryComparisons: TrendWindowCategoryComparison[]
}

/** 支持的风向统计目标有效更新天数（7 日 / 30 日）。 */
export type TrendWindowDays = 7 | 30

/** 7/30 日榜内风向确定性统计视图，全部指标来自已发布日报快照或 005 派生轻表。 */
export interface TrendWindowStats {
  periodType: 'DAILY'
  anchorDate: string
  windowStart: string
  windowEnd: string
  windowDays: number
  coveredDays: number
  coveredDates: string[]
  missingDates: string[]
  sampleStatus: TrendWindowSampleStatus
  anchorSummary: TrendWindowAnchorSummary
  windowSummary: TrendWindowSummary
  categories: TrendWindowCategoryStat[]
  recurringRepos: TrendWindowRecurringRepo[]
  /** 实际纳入的独立有效更新份数（1～7）。 */
  effectiveDays: number
  /** 实际窗口闭区间 [windowStart, windowEnd] 横跨的自然日数（1～10）。 */
  naturalSpanDays: number
  /** 实际纳入的独立有效更新日期（降序）。 */
  effectiveDates: string[]
  /** 窗口内被严格同榜去重折合的冻榜日期（降序）。 */
  duplicateDates: string[]
  /** 窗口闭区间内每日样本脉搏节点（升序）。 */
  dailyPulse: TrendWindowDailyPulse[]
  /** 零重复互补的爆发黑马 Top 5。 */
  breakoutRepos: TrendWindowBreakoutRepo[]
  /** 全部去重仓库的主编程语言风向分布。 */
  languages: TrendWindowLanguageStat[]
  /** 窗口内相邻有效更新日之间的平均换血率（0～1）；不足 2 份有效更新时为 null。 */
  turnoverRate: number | null
  /** 紧邻且严格零重叠的上期有效窗周环比对比；上期不足 3 份有效更新时为 null。 */
  previousComparison: TrendWindowPreviousComparison | null
}

function insight(value: unknown): TrendInsight {
  const row = object(value)
  return {
    category: text(row.category),
    definition: text(row.definition),
    painPoint: text(row.painPoint),
    comparison: optional(row.comparison, text),
    highlights: list(row.highlights, 3, text),
    documentedLimitations: list(row.documentedLimitations, 3, text),
    inferredRisks: list(row.inferredRisks, 3, text),
    trendSignal: optional(row.trendSignal, text),
    descriptionZh: optional(row.descriptionZh, text),
    analyzedAt: instant(row.analyzedAt),
    readmeVersion: text(row.readmeVersion),
    model: text(row.model),
    ruleVersion: text(row.ruleVersion),
  }
}

function presence(value: unknown): TrendPresence {
  const row = object(value)
  return {
    status: choice(row.status, presenceStatuses),
    streakDays: whole(row.streakDays),
    previousRank: optional(row.previousRank, whole),
    rankDelta: optional(row.rankDelta, signedInt),
  }
}

function droppedProject(value: unknown): TrendDroppedProject {
  const row = object(value)
  const { fullName, repoUrl } = repoIdentity(row)
  return {
    previousRank: whole(row.previousRank),
    repositoryId: optional(row.repositoryId, text),
    fullName,
    repoUrl,
    primaryLanguage: optional(row.primaryLanguage, text),
    category: optional(row.category, text),
    previousStarsAdded: optional(row.previousStarsAdded, whole),
  }
}

function presenceSummary(value: unknown): TrendPresenceSummary {
  const row = object(value)
  return {
    previousDate: date(row.previousDate),
    lookbackDays: whole(row.lookbackDays),
    newCount: whole(row.newCount),
    newTopCount: whole(row.newTopCount),
    returningCount: whole(row.returningCount),
    streakCount: whole(row.streakCount),
    droppedItems: list(row.droppedItems, 25, droppedProject),
  }
}

function project(value: unknown): TrendProject {
  const row = object(value)
  const { fullName, repoUrl } = repoIdentity(row)
  return {
    rankNum: whole(row.rankNum),
    repositoryId: optional(row.repositoryId, text),
    fullName,
    repoUrl,
    description: optional(row.description, text),
    primaryLanguage: optional(row.primaryLanguage, text),
    totalStars: optional(row.totalStars, whole),
    starsAdded: optional(row.starsAdded, whole),
    forksCount: optional(row.forksCount, whole),
    license: optional(row.license, text),
    archived: optional(row.archived, truth),
    repoType: text(row.repoType),
    classificationReason: text(row.classificationReason),
    metadataStatus: text(row.metadataStatus),
    readmeStatus: text(row.readmeStatus),
    insightStatus: text(row.insightStatus),
    insightReason: optional(row.insightReason, text),
    insight: optional(row.insight, insight),
    presence: optional(row.presence, presence),
    risingStar:
      row.risingStar === undefined || row.risingStar === null ? false : truth(row.risingStar),
  }
}

function periodStatus(value: unknown): TrendPeriodStatus {
  const row = object(value)
  return {
    date: date(row.date),
    status: choice(row.status, boardStatuses),
    duplicateOfDate: optional(row.duplicateOfDate, date),
  }
}

function report(value: unknown): TrendReport {
  const row = object(value)
  return {
    reportId: id(row.reportId),
    periodType: choice(row.periodType, ['DAILY']),
    periodKey: date(row.periodKey),
    capturedAt: instant(row.capturedAt),
    publishedAt: instant(row.publishedAt),
    sourceUrl: choice(row.sourceUrl, ['https://github.com/trending?since=daily']),
    insightComplete: truth(row.insightComplete),
    items: list(row.items, 25, project),
    presenceSummary: optional(row.presenceSummary, presenceSummary),
    boardStatus: optional(row.boardStatus, (v) => choice(v, boardStatuses)),
    duplicateOfDate: optional(row.duplicateOfDate, date),
  }
}

function periods(value: unknown): TrendPeriods {
  const row = object(value)
  return {
    periodType: choice(row.periodType, ['DAILY']),
    // 按月查询最多返回 31 天，必须放宽单次解码上限至 31，避免满勤大月被误判为 502。
    items: list(row.items, 31, date),
    nextBefore: optional(row.nextBefore, date),
    earliestDate: optional(row.earliestDate, date),
    latestDate: optional(row.latestDate, date),
    periodStatuses:
      row.periodStatuses === undefined || row.periodStatuses === null
        ? []
        : list(row.periodStatuses, 31, periodStatus),
  }
}

function windowAnchorSummary(value: unknown): TrendWindowAnchorSummary {
  const row = object(value)
  return {
    totalItems: whole(row.totalItems),
    classifiedItems: whole(row.classifiedItems),
    unclassifiedItems: whole(row.unclassifiedItems),
    docListItems: whole(row.docListItems),
    missingInsightItems: whole(row.missingInsightItems),
  }
}

function windowSummary(value: unknown): TrendWindowSummary {
  const row = object(value)
  return {
    uniqueRepoCount: whole(row.uniqueRepoCount),
    totalAppearances: whole(row.totalAppearances),
    classifiedRepoCount: whole(row.classifiedRepoCount),
    unclassifiedRepoCount: whole(row.unclassifiedRepoCount),
    docListRepoCount: whole(row.docListRepoCount),
    missingInsightRepoCount: whole(row.missingInsightRepoCount),
    starsKnownRepoCount: whole(row.starsKnownRepoCount),
    staleClassifiedRepoCount: whole(row.staleClassifiedRepoCount),
    oldestStaleAnalyzedAt: optional(row.oldestStaleAnalyzedAt, instant),
    unverifiedIdentityCount: whole(row.unverifiedIdentityCount),
    radar3ReadyCount: whole(row.radar3ReadyCount),
  }
}

const pulseStatuses = ['UPDATED', 'UNCHANGED', 'MISSING'] as const

function windowDailyPulse(value: unknown): TrendWindowDailyPulse {
  const row = object(value)
  return {
    date: date(row.date),
    status: choice(row.status, pulseStatuses),
    duplicateOfDate: optional(row.duplicateOfDate, date),
    itemCount: whole(row.itemCount),
    newFaceCount: optional(row.newFaceCount, whole),
  }
}

function windowAppearancePoint(value: unknown): TrendWindowAppearancePoint {
  const row = object(value)
  return {
    date: date(row.date),
    rankNum: whole(row.rankNum),
    starsAdded: optional(row.starsAdded, whole),
  }
}

function windowSampleRepo(value: unknown): TrendWindowSampleRepo {
  const row = object(value)
  const { fullName, repoUrl } = repoIdentity(row)
  return {
    repositoryId: optional(row.repositoryId, text),
    identityVerified: truth(row.identityVerified),
    fullName,
    repoUrl,
    inAnchorDay: truth(row.inAnchorDay),
    appearanceDays: whole(row.appearanceDays),
    latestRank: whole(row.latestRank),
    latestStarsAdded: optional(row.latestStarsAdded, whole),
    latestAppearedDate: optional(row.latestAppearedDate, date),
  }
}

function windowCategoryStat(value: unknown): TrendWindowCategoryStat {
  const row = object(value)
  return {
    category: text(row.category),
    anchorDayCount: whole(row.anchorDayCount),
    anchorDayShare: optional(row.anchorDayShare, ratio),
    windowUniqueCount: whole(row.windowUniqueCount),
    windowAppearances: whole(row.windowAppearances),
    windowShare: optional(row.windowShare, ratio),
    shareDelta: optional(row.shareDelta, signedRatio),
    starsSampleCount: whole(row.starsSampleCount),
    medianStarsAdded: optional(row.medianStarsAdded, nonNegativeNumber),
    maxRepoStarsAdded: optional(row.maxRepoStarsAdded, whole),
    staleClassifiedCount: whole(row.staleClassifiedCount),
    oldestStaleAnalyzedAt: optional(row.oldestStaleAnalyzedAt, instant),
    sampleRepos: list(row.sampleRepos, 50, windowSampleRepo),
  }
}

function windowRecurringRepo(value: unknown): TrendWindowRecurringRepo {
  const row = object(value)
  const { fullName, repoUrl } = repoIdentity(row)
  const appearedDates = list(row.appearedDates, MAX_WINDOW_EFFECTIVE_DAYS, date)
  return {
    repositoryId: optional(row.repositoryId, text),
    identityVerified: truth(row.identityVerified),
    fullName,
    repoUrl,
    inAnchorDay: truth(row.inAnchorDay),
    category: optional(row.category, text),
    definition: optional(row.definition, text),
    appearanceDays: whole(row.appearanceDays),
    consecutiveDays: whole(row.consecutiveDays),
    anchorStreakDays: whole(row.anchorStreakDays),
    latestRank: whole(row.latestRank),
    bestRank: whole(row.bestRank),
    latestStarsAdded: optional(row.latestStarsAdded, whole),
    medianStarsAdded: optional(row.medianStarsAdded, nonNegativeNumber),
    appearedDates,
    insightStatus: text(row.insightStatus),
    insightAnalyzedAt: optional(row.insightAnalyzedAt, instant),
    latestAppearedDate: optional(row.latestAppearedDate, date) ?? appearedDates[0] ?? null,
    appearedHistory:
      row.appearedHistory === undefined || row.appearedHistory === null
        ? []
        : list(row.appearedHistory, MAX_WINDOW_EFFECTIVE_DAYS, windowAppearancePoint),
  }
}

function windowBreakoutRepo(value: unknown): TrendWindowBreakoutRepo {
  const row = object(value)
  const { fullName, repoUrl } = repoIdentity(row)
  return {
    repositoryId: optional(row.repositoryId, text),
    identityVerified: truth(row.identityVerified),
    fullName,
    repoUrl,
    inAnchorDay: truth(row.inAnchorDay),
    primaryLanguage: optional(row.primaryLanguage, text),
    category: optional(row.category, text),
    definition: optional(row.definition, text),
    appearanceDays: whole(row.appearanceDays),
    bestRank: whole(row.bestRank),
    peakDate: date(row.peakDate),
    peakStarsAdded: optional(row.peakStarsAdded, whole),
    latestAppearedDate: date(row.latestAppearedDate),
  }
}

function windowLanguageStat(value: unknown): TrendWindowLanguageStat {
  const row = object(value)
  return {
    language: optional(row.language, text),
    windowUniqueCount: whole(row.windowUniqueCount),
    windowAppearances: whole(row.windowAppearances),
    windowShare: optional(row.windowShare, ratio),
  }
}

function windowCategoryComparison(value: unknown): TrendWindowCategoryComparison {
  const row = object(value)
  return {
    category: text(row.category),
    previousUniqueCount: whole(row.previousUniqueCount),
    previousShare: optional(row.previousShare, ratio),
    shareDelta: optional(row.shareDelta, signedRatio),
  }
}

function windowPreviousComparison(value: unknown): TrendWindowPreviousComparison {
  const row = object(value)
  return {
    windowStart: date(row.windowStart),
    windowEnd: date(row.windowEnd),
    effectiveDays: whole(row.effectiveDays),
    uniqueRepoCount: whole(row.uniqueRepoCount),
    uniqueRepoDelta: signedInt(row.uniqueRepoDelta),
    uniqueRepoDeltaRate: optional(row.uniqueRepoDeltaRate, signedNumber),
    classifiedRepoCount: whole(row.classifiedRepoCount),
    turnoverRate: optional(row.turnoverRate, ratio),
    turnoverRateDelta: optional(row.turnoverRateDelta, signedRatio),
    categoryComparisons:
      row.categoryComparisons === undefined || row.categoryComparisons === null
        ? []
        : list(row.categoryComparisons, MAX_WINDOW_CATEGORIES, windowCategoryComparison),
  }
}

/** 7/30 日窗口统计列表有界上限，兼顾 30 日弹性窗（最多 45 自然日）与防畸形大包护栏。 */
const MAX_WINDOW_CATEGORIES = 32
const MAX_WINDOW_LANGUAGES = 64
const MAX_WINDOW_EFFECTIVE_DAYS = 30
const MAX_WINDOW_NATURAL_SPAN = 45

function windowStats(value: unknown): TrendWindowStats {
  const row = object(value)
  const coveredDays = whole(row.coveredDays)
  const coveredDates = list(row.coveredDates, MAX_WINDOW_EFFECTIVE_DAYS, date)
  const windowDays = whole(row.windowDays)
  return {
    periodType: choice(row.periodType, ['DAILY']),
    anchorDate: date(row.anchorDate),
    windowStart: date(row.windowStart),
    windowEnd: date(row.windowEnd),
    windowDays,
    coveredDays,
    coveredDates,
    missingDates: list(row.missingDates, MAX_WINDOW_NATURAL_SPAN, date),
    sampleStatus: choice(row.sampleStatus, windowSampleStatuses),
    anchorSummary: windowAnchorSummary(row.anchorSummary),
    windowSummary: windowSummary(row.windowSummary),
    categories: list(row.categories, MAX_WINDOW_CATEGORIES, windowCategoryStat),
    recurringRepos: list(row.recurringRepos, 15, windowRecurringRepo),
    effectiveDays:
      row.effectiveDays === undefined || row.effectiveDays === null
        ? coveredDays
        : whole(row.effectiveDays),
    naturalSpanDays:
      row.naturalSpanDays === undefined || row.naturalSpanDays === null
        ? windowDays
        : whole(row.naturalSpanDays),
    effectiveDates:
      row.effectiveDates === undefined || row.effectiveDates === null
        ? coveredDates
        : list(row.effectiveDates, MAX_WINDOW_EFFECTIVE_DAYS, date),
    duplicateDates:
      row.duplicateDates === undefined || row.duplicateDates === null
        ? []
        : list(row.duplicateDates, MAX_WINDOW_NATURAL_SPAN, date),
    dailyPulse:
      row.dailyPulse === undefined || row.dailyPulse === null
        ? []
        : list(row.dailyPulse, MAX_WINDOW_NATURAL_SPAN, windowDailyPulse),
    breakoutRepos:
      row.breakoutRepos === undefined || row.breakoutRepos === null
        ? []
        : list(row.breakoutRepos, 5, windowBreakoutRepo),
    languages:
      row.languages === undefined || row.languages === null
        ? []
        : list(row.languages, MAX_WINDOW_LANGUAGES, windowLanguageStat),
    turnoverRate: optional(row.turnoverRate, ratio),
    previousComparison: optional(row.previousComparison, windowPreviousComparison),
  }
}

/** 公共日报不携带会话，取消旧期请求不会触发账号清理。 */
export function getTrendReport(periodKey?: string, signal?: AbortSignal): Promise<TrendReport> {
  return apiRequest({ url: '/trend/report', params: { periodKey }, signal }, report)
}

/** 传入后端提供的排他游标分页，空列表与无服务分别处理。 */
export function getTrendPeriods(before?: string, signal?: AbortSignal): Promise<TrendPeriods> {
  return apiRequest({ url: '/trend/periods', params: { before }, signal }, periods)
}

/** 按指定自然月（YYYY-MM）查询该月全部已发布期号，并附带全局最早/最晚日期边界。 */
export function getTrendPeriodsByMonth(
  month: string,
  signal?: AbortSignal,
): Promise<TrendPeriods> {
  return apiRequest({ url: '/trend/periods', params: { month }, signal }, periods)
}

/** 公共 7/30 日榜内风向统计不携带会话，零模型调用；默认 7 日不传 days 保持向后兼容。 */
export function getTrendWindow(
  periodKey?: string,
  signal?: AbortSignal,
  days: TrendWindowDays = 7,
): Promise<TrendWindowStats> {
  const params = days === 30 ? { periodKey, days: 30 } : { periodKey }
  return apiRequest({ url: '/trend/window', params, signal }, windowStats)
}

function repoHistoryPoint(value: unknown): TrendRepoHistoryPoint {
  const row = object(value)
  return {
    periodDate: date(row.periodDate),
    fullName: text(row.fullName),
    rankNum: whole(row.rankNum),
    starsAdded: optional(row.starsAdded, whole),
    totalStars: optional(row.totalStars, whole),
    boardStatus: choice(row.boardStatus, boardStatuses),
    duplicateOfDate: optional(row.duplicateOfDate, date),
    risingStar:
      row.risingStar === undefined || row.risingStar === null ? false : truth(row.risingStar),
  }
}

function repoHistory(value: unknown): TrendRepoHistory {
  const row = object(value)
  return {
    status: choice(row.status, repoHistoryStatuses),
    fullName: text(row.fullName),
    effectiveDays: whole(row.effectiveDays),
    firstDate: optional(row.firstDate, date),
    latestDate: optional(row.latestDate, date),
    bestRank: optional(row.bestRank, whole),
    peakStarsAdded: optional(row.peakStarsAdded, whole),
    latestTotalStars: optional(row.latestTotalStars, whole),
    risingStar:
      row.risingStar === undefined || row.risingStar === null ? false : truth(row.risingStar),
    appearances: list(row.appearances, 60, repoHistoryPoint),
  }
}

/** 公开查询单项目站内上榜历史轨迹（基于 005 派生双表，旧库未迁移时优雅返回 INDEX_UNAVAILABLE）。 */
export function getTrendRepoHistory(
  fullName: string,
  repositoryId?: string | null,
  signal?: AbortSignal,
): Promise<TrendRepoHistory> {
  return apiRequest(
    {
      url: '/trend/repo/history',
      params: { fullName, repositoryId: repositoryId || undefined },
      signal,
    },
    repoHistory,
  )
}

function archiveLanguageOption(value: unknown): TrendArchiveLanguageOption {
  const row = object(value)
  return {
    language: text(row.language),
    count: whole(row.count),
  }
}

function archiveCategoryOption(value: unknown): TrendArchiveCategoryOption {
  const row = object(value)
  return {
    category: text(row.category),
    count: whole(row.count),
  }
}

function archiveSearchItem(value: unknown): TrendArchiveSearchItem {
  const row = object(value)
  const { fullName, repoUrl } = repoIdentity(row)
  return {
    fullName,
    repositoryId: optional(row.repositoryId, text),
    repoUrl,
    firstPeriodDate: date(row.firstPeriodDate),
    latestPeriodDate: date(row.latestPeriodDate),
    effectiveDays: whole(row.effectiveDays),
    bestRank: whole(row.bestRank),
    latestRank: whole(row.latestRank),
    peakStarsAdded: optional(row.peakStarsAdded, whole),
    latestTotalStars: optional(row.latestTotalStars, whole),
    primaryLanguage: optional(row.primaryLanguage, text),
    latestCategory: optional(row.latestCategory, text),
    hasInsight: truth(row.hasInsight),
    risingStar:
      row.risingStar === undefined || row.risingStar === null ? false : truth(row.risingStar),
    latestDefinition: optional(row.latestDefinition, text),
    description: optional(row.description, text),
  }
}

function archiveSearchResult(value: unknown): TrendArchiveSearchResult {
  const row = object(value)
  return {
    status: choice(row.status, archiveSearchStatuses),
    catalogTotal: whole(row.catalogTotal),
    matchedTotal: whole(row.matchedTotal),
    latestDate: optional(row.latestDate, date),
    page: whole(row.page),
    size: whole(row.size),
    hasMore: truth(row.hasMore),
    languages: list(row.languages, 60, archiveLanguageOption),
    categories: list(row.categories, 16, archiveCategoryOption),
    items: list(row.items, 20, archiveSearchItem),
  }
}

/** 公开检索全站去重「开源资料库」（基于 005 派生目录表，旧库未迁时优雅返回 INDEX_UNAVAILABLE）。 */
export function searchTrendArchive(
  params: TrendArchiveSearchParams,
  signal?: AbortSignal,
): Promise<TrendArchiveSearchResult> {
  return apiRequest(
    {
      url: '/trend/archive/search',
      params: {
        q: params.q?.trim() || undefined,
        cat: params.cat || undefined,
        lang: params.lang || undefined,
        risingOnly: params.risingOnly ? true : undefined,
        sort: params.sort || undefined,
        page: params.page && params.page > 1 ? params.page : undefined,
        size: params.size || undefined,
      },
      signal,
    },
    archiveSearchResult,
  )
}

export const trendPeriodBoardTypes = ['WEEKLY', 'MONTHLY'] as const
export type TrendPeriodBoardType = (typeof trendPeriodBoardTypes)[number]

const periodBoardStatuses = ['READY', 'EMPTY', 'NOT_FOUND', 'BOARD_UNAVAILABLE'] as const
export type TrendPeriodBoardStatus = (typeof periodBoardStatuses)[number]

const periodBoardInsightStatuses = ['REUSED', 'ANALYZED', 'BRIEF_ONLY'] as const
export type TrendPeriodBoardInsightStatus = (typeof periodBoardInsightStatuses)[number]

/** GitHub 官方周榜/月榜单条展示数据。 */
export interface TrendPeriodBoardItem {
  rankNum: number
  repositoryId: string | null
  fullName: string
  repoUrl: string
  description: string | null
  primaryLanguage: string | null
  totalStars: number | null
  starsAdded: number | null
  forksCount: number | null
  seenInDailyArchive: boolean
  latestDailyPeriod: string | null
  insightStatus: TrendPeriodBoardInsightStatus
  insight: TrendInsight | null
}

/** GitHub 官方周榜/月榜只读返回视图。 */
export interface TrendPeriodBoard {
  status: TrendPeriodBoardStatus
  boardType: TrendPeriodBoardType
  periodKey: string | null
  capturedAt: string | null
  publishedAt: string | null
  sourceUrl: string | null
  itemCount: number
  reusedInsightCount: number
  freshInsightCount: number
  newFaceCount: number
  availablePeriods: string[]
  items: TrendPeriodBoardItem[]
}

const WEEKLY_PERIOD_RE = /^20[2-9]\d-W(?:0[1-9]|[1-4]\d|5[0-3])$/
const MONTHLY_PERIOD_RE = /^20[2-9]\d-(?:0[1-9]|1[0-2])$/

/** 判断字符串是否为合法的官方周榜期号（YYYY-Www）。 */
export function isTrendWeeklyKey(value: unknown): value is string {
  return typeof value === 'string' && WEEKLY_PERIOD_RE.test(value)
}

/** 判断字符串是否为合法的官方月榜期号（YYYY-MM）。 */
export function isTrendMonthlyKey(value: unknown): value is string {
  return typeof value === 'string' && MONTHLY_PERIOD_RE.test(value)
}

/** 按榜单类型校验期号格式是否合法。 */
export function isTrendPeriodBoardKey(boardType: TrendPeriodBoardType, value: unknown): value is string {
  return boardType === 'WEEKLY' ? isTrendWeeklyKey(value) : isTrendMonthlyKey(value)
}

/** 将官方周/月榜期号格式化为中文可读标签（如 2026 第 50 周 / 2026 年 12 月）。 */
export function formatPeriodBoardLabel(boardType: TrendPeriodBoardType, periodKey: string | null): string {
  if (!periodKey) return boardType === 'WEEKLY' ? '最新一周' : '最新一月'
  if (boardType === 'WEEKLY' && isTrendWeeklyKey(periodKey)) {
    const [year, weekPart] = periodKey.split('-W')
    return `${year} 第 ${Number(weekPart)} 周`
  }
  if (boardType === 'MONTHLY' && isTrendMonthlyKey(periodKey)) {
    const [year, monthPart] = periodKey.split('-')
    return `${year} 年 ${Number(monthPart)} 月`
  }
  return periodKey
}

function periodKeyString(boardType: TrendPeriodBoardType, value: unknown): string {
  const raw = text(value)
  if (!isTrendPeriodBoardKey(boardType, raw)) {
    throw new Error('官方周期榜期号格式异常')
  }
  return raw
}

function periodBoardItem(value: unknown): TrendPeriodBoardItem {
  const row = object(value)
  const { fullName, repoUrl } = repoIdentity(row)
  return {
    rankNum: whole(row.rankNum),
    repositoryId: optional(row.repositoryId, text),
    fullName,
    repoUrl,
    description: optional(row.description, text),
    primaryLanguage: optional(row.primaryLanguage, text),
    totalStars: optional(row.totalStars, whole),
    starsAdded: optional(row.starsAdded, whole),
    forksCount: optional(row.forksCount, whole),
    seenInDailyArchive: truth(row.seenInDailyArchive),
    latestDailyPeriod: optional(row.latestDailyPeriod, date),
    insightStatus: choice(row.insightStatus, periodBoardInsightStatuses),
    insight: optional(row.insight, insight),
  }
}

function periodBoardSourceUrl(value: unknown): string {
  const url = text(value)
  if (
    url !== 'https://github.com/trending?since=weekly' &&
    url !== 'https://github.com/trending?since=monthly'
  ) {
    throw new Error('官方周期榜来源地址不受支持')
  }
  return url
}

function periodBoard(value: unknown): TrendPeriodBoard {
  const row = object(value)
  const boardType = choice(row.boardType, trendPeriodBoardTypes)
  return {
    status: choice(row.status, periodBoardStatuses),
    boardType,
    periodKey: optional(row.periodKey, (v) => periodKeyString(boardType, v)),
    capturedAt: optional(row.capturedAt, instant),
    publishedAt: optional(row.publishedAt, instant),
    sourceUrl: optional(row.sourceUrl, periodBoardSourceUrl),
    itemCount: whole(row.itemCount),
    reusedInsightCount: whole(row.reusedInsightCount),
    freshInsightCount: whole(row.freshInsightCount),
    newFaceCount: whole(row.newFaceCount),
    availablePeriods: list(row.availablePeriods, 52, (v) => periodKeyString(boardType, v)),
    items: list(row.items, 25, periodBoardItem),
  }
}

/** 公开只读查询 GitHub 官方周榜或月榜快照（旧库未迁 006 时安全返回 BOARD_UNAVAILABLE）。 */
export function getTrendPeriodBoard(
  boardType: TrendPeriodBoardType,
  periodKey?: string,
  signal?: AbortSignal,
): Promise<TrendPeriodBoard> {
  return apiRequest(
    {
      url: '/trend/period-board',
      params: {
        boardType,
        periodKey: periodKey || undefined,
      },
      signal,
    },
    periodBoard,
  )
}

/** 趋势风向三周期切换键（7 日 / 30 日 / 年度）。 */
export type TrendWindowCycle = 7 | 30 | 'annual'

const annualStatuses = ['READY', 'EMPTY', 'INDEX_UNAVAILABLE'] as const
export type TrendAnnualStatus = (typeof annualStatuses)[number]

/** 年度技术赛道去重占比条目。 */
export interface TrendAnnualCategory {
  category: string
  count: number
  share: number
}

/** 年度编程语言去重占比条目。 */
export interface TrendAnnualLanguage {
  language: string | null
  count: number
  share: number
}

/** 年度常青霸榜 / 爆发黑马项目条目。 */
export interface TrendAnnualRepoItem {
  rank: number
  repositoryId: string | null
  fullName: string
  repoUrl: string
  primaryLanguage: string | null
  category: string | null
  effectiveDays: number
  bestRank: number
  peakStarsAdded: number | null
  latestTotalStars: number | null
  risingStar: boolean
  latestPeriodDate: string
  definition: string | null
}

/** 自有「年度风向（年榜）」只读视图（严格基于 005 轻表确定性聚合，零费用）。 */
export interface TrendAnnualStats {
  status: TrendAnnualStatus
  year: number
  inProgress: boolean
  availableYears: number[]
  effectiveDays: number
  skippedFreezeDays: number
  firstEffectiveDate: string | null
  latestEffectiveDate: string | null
  uniqueRepoCount: number
  risingStarCount: number
  averageTurnoverRate: number | null
  categories: TrendAnnualCategory[]
  languages: TrendAnnualLanguage[]
  evergreenRepos: TrendAnnualRepoItem[]
  breakoutRepos: TrendAnnualRepoItem[]
}

function annualYearNumber(value: unknown): number {
  const num = whole(value)
  if (num < 2020 || num > 2099) {
    throw new Error('年度风向年份超出范围')
  }
  return num
}

function annualCategory(value: unknown): TrendAnnualCategory {
  const row = object(value)
  return {
    category: text(row.category),
    count: whole(row.count),
    share: ratio(row.share),
  }
}

function annualLanguage(value: unknown): TrendAnnualLanguage {
  const row = object(value)
  return {
    language: optional(row.language, text),
    count: whole(row.count),
    share: ratio(row.share),
  }
}

function annualRepoItem(value: unknown): TrendAnnualRepoItem {
  const row = object(value)
  const { fullName, repoUrl } = repoIdentity(row)
  return {
    rank: whole(row.rank),
    repositoryId: optional(row.repositoryId, text),
    fullName,
    repoUrl,
    primaryLanguage: optional(row.primaryLanguage, text),
    category: optional(row.category, text),
    effectiveDays: whole(row.effectiveDays),
    bestRank: whole(row.bestRank),
    peakStarsAdded: optional(row.peakStarsAdded, whole),
    latestTotalStars: optional(row.latestTotalStars, whole),
    risingStar: truth(row.risingStar),
    latestPeriodDate: date(row.latestPeriodDate),
    definition: optional(row.definition, text),
  }
}

function annualStats(value: unknown): TrendAnnualStats {
  const row = object(value)
  return {
    status: choice(row.status, annualStatuses),
    year: annualYearNumber(row.year),
    inProgress: truth(row.inProgress),
    availableYears: list(row.availableYears, 30, annualYearNumber),
    effectiveDays: whole(row.effectiveDays),
    skippedFreezeDays: whole(row.skippedFreezeDays),
    firstEffectiveDate: optional(row.firstEffectiveDate, date),
    latestEffectiveDate: optional(row.latestEffectiveDate, date),
    uniqueRepoCount: whole(row.uniqueRepoCount),
    risingStarCount: whole(row.risingStarCount),
    averageTurnoverRate: optional(row.averageTurnoverRate, ratio),
    categories: list(row.categories, 16, annualCategory),
    languages: list(row.languages, 120, annualLanguage),
    evergreenRepos: list(row.evergreenRepos, 10, annualRepoItem),
    breakoutRepos: list(row.breakoutRepos, 5, annualRepoItem),
  }
}

/** 公开只读查询自有「年度风向（年榜）」（零 AI 费用，旧库未迁 005 返回 INDEX_UNAVAILABLE）。 */
export function getTrendAnnual(year?: number | null, signal?: AbortSignal): Promise<TrendAnnualStats> {
  return apiRequest(
    {
      url: '/trend/annual',
      params: { year: year ?? undefined },
      signal,
    },
    annualStats,
  )
}
