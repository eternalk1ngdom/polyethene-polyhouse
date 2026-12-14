import type {
  TrendJob,
  TrendPeriodBoardAdminStatus,
  TrendPeriodBoardSummary,
  TrendScheduleStatus,
  TrendScheduleTodayStatus,
} from '../../api/trend'

export type OwnerConsoleTab = 'publish' | 'schedule' | 'moderation'

export interface OwnerTabDefinition {
  id: OwnerConsoleTab
  label: string
}

export const OWNER_CONSOLE_TABS: readonly OwnerTabDefinition[] = [
  { id: 'publish', label: '日常发布' },
  { id: 'schedule', label: '自动调度' },
  { id: 'moderation', label: '内容治理' },
]

export type OverviewCardTone = 'ok' | 'info' | 'warn' | 'muted'

export interface OwnerOverviewCard {
  id: 'daily' | 'period' | 'schedule' | 'moderation'
  label: string
  value: string
  hint: string
  tone: OverviewCardTone
  alert?: boolean
  actionLabel?: string
  targetTab?: OwnerConsoleTab
}

/** 从路由 query 解析发布台当前分区；未知值一律安全回落至日常发布。 */
export function resolveOwnerConsoleTab(raw: unknown): OwnerConsoleTab {
  if (raw === 'schedule') return 'schedule'
  if (raw === 'moderation') return 'moderation'
  return 'publish'
}

const DAILY_STATUS_LABEL: Record<TrendScheduleTodayStatus, { text: string; tone: OverviewCardTone }> = {
  DISABLED: { text: '待手动更新', tone: 'muted' },
  PAUSED: { text: '自动已暂停', tone: 'warn' },
  WAITING_WINDOW: { text: '等待今日更新', tone: 'info' },
  CATCH_UP_PENDING: { text: '待今日补采', tone: 'info' },
  RUNNING: { text: '更新进行中', tone: 'info' },
  PUBLISHED_AUTO: { text: '今日已自动发布', tone: 'ok' },
  PUBLISHED_MANUAL: { text: '今日已发布', tone: 'ok' },
  RETRY_PENDING: { text: '等待重试', tone: 'warn' },
  FAILED: { text: '今日更新失败', tone: 'warn' },
  MISSED_WINDOW: { text: '已过今日时段', tone: 'muted' },
}

function periodMissingCount(summary: TrendPeriodBoardSummary | null): number {
  if (!summary) return 0
  return Math.max(0, summary.itemCount - summary.reusedInsightCount - summary.freshInsightCount)
}

function isPeriodArchivedForCurrent(
  summary: TrendPeriodBoardSummary | null,
  currentPeriod: string,
): boolean {
  return Boolean(summary && summary.periodKey === currentPeriod)
}

export interface BuildOverviewInput {
  job: TrendJob | null
  scheduleStatus: TrendScheduleStatus | null
  periodBoardStatus: TrendPeriodBoardAdminStatus | null
  pendingModerationCount: number
  moderationAvailable: boolean
  moderationLoading?: boolean
}

/** 汇总 4 格顶部紧凑速览卡片数据，使高频操作首屏 1 秒看清全局。 */
export function buildOwnerOverviewCards(input: BuildOverviewInput): readonly OwnerOverviewCard[] {
  const {
    job,
    scheduleStatus,
    periodBoardStatus,
    pendingModerationCount,
    moderationAvailable,
    moderationLoading = false,
  } = input

  // 1. 今日日报
  let dailyCard: OwnerOverviewCard
  if (job && (job.state === 'QUEUED' || job.state === 'RUNNING')) {
    dailyCard = {
      id: 'daily',
      label: '今日日报',
      value: job.state === 'QUEUED' ? '已排队' : '正在更新',
      hint: scheduleStatus?.todayDate ? `${scheduleStatus.todayDate} · 请稍候` : '任务执行中',
      tone: 'info',
    }
  } else if (scheduleStatus) {
    const mapped = DAILY_STATUS_LABEL[scheduleStatus.todayStatus]
    const isWaitingWindow = scheduleStatus.todayStatus === 'WAITING_WINDOW'
    const isCatchUpPending = scheduleStatus.todayStatus === 'CATCH_UP_PENDING'
    const value =
      isWaitingWindow && scheduleStatus.dailyTime
        ? `待 ${scheduleStatus.dailyTime} 自动更新`
        : mapped.text
    const suffix = scheduleStatus.todayPublished
      ? '已落库'
      : isWaitingWindow || isCatchUpPending
        ? '可随时手动先发'
        : '未发布'
    dailyCard = {
      id: 'daily',
      label: '今日日报',
      value,
      hint: scheduleStatus.todayDate ? `${scheduleStatus.todayDate} · ${suffix}` : suffix,
      tone: mapped.tone,
    }
  } else {
    dailyCard = {
      id: 'daily',
      label: '今日日报',
      value: '读取中',
      hint: '正在核对今日发布状态',
      tone: 'muted',
    }
  }

  // 2. 周·月榜归档
  let periodCard: OwnerOverviewCard
  if (!periodBoardStatus) {
    periodCard = {
      id: 'period',
      label: '周·月榜归档',
      value: '读取中',
      hint: '正在核对当期周/月榜',
      tone: 'muted',
    }
  } else if (!periodBoardStatus.tableAvailable) {
    periodCard = {
      id: 'period',
      label: '周·月榜归档',
      value: '待迁 006 表',
      hint: '当前库未启用周期榜快照表',
      tone: 'warn',
    }
  } else {
    const wArchived = isPeriodArchivedForCurrent(
      periodBoardStatus.latestWeekly,
      periodBoardStatus.currentWeeklyPeriod,
    )
    const mArchived = isPeriodArchivedForCurrent(
      periodBoardStatus.latestMonthly,
      periodBoardStatus.currentMonthlyPeriod,
    )
    const wMissing = wArchived ? periodMissingCount(periodBoardStatus.latestWeekly) : 0
    const mMissing = mArchived ? periodMissingCount(periodBoardStatus.latestMonthly) : 0
    const totalMissing = wMissing + mMissing

    let value = '本周/月待同步'
    let tone: OverviewCardTone = 'muted'
    if (wArchived && mArchived && totalMissing === 0) {
      value = '双榜齐全'
      tone = 'ok'
    } else if (wArchived && mArchived) {
      value = `尚缺 ${totalMissing} 篇解读`
      tone = 'warn'
    } else if (wArchived || mArchived) {
      value = wArchived ? '周榜已归档' : '月榜已归档'
      tone = 'info'
    }
    periodCard = {
      id: 'period',
      label: '周·月榜归档',
      value,
      hint: `${periodBoardStatus.currentWeeklyPeriod} · ${periodBoardStatus.currentMonthlyPeriod}`,
      tone,
    }
  }

  // 3. 自动调度
  let scheduleCard: OwnerOverviewCard
  if (!scheduleStatus) {
    scheduleCard = {
      id: 'schedule',
      label: '自动调度',
      value: '读取中',
      hint: '正在读取排期与总闸',
      tone: 'muted',
      actionLabel: '查看排期',
      targetTab: 'schedule',
    }
  } else if (!scheduleStatus.scheduleEnabled) {
    scheduleCard = {
      id: 'schedule',
      label: '自动调度',
      value: '未开启',
      hint: '由服务端开关控制',
      tone: 'muted',
      actionLabel: '查看详情',
      targetTab: 'schedule',
    }
  } else if (scheduleStatus.schedulePaused) {
    scheduleCard = {
      id: 'schedule',
      label: '自动调度',
      value: '已暂停',
      hint: '急停生效 · 不影响手动更新',
      tone: 'warn',
      actionLabel: '去管理',
      targetTab: 'schedule',
    }
  } else {
    scheduleCard = {
      id: 'schedule',
      label: '自动调度',
      value: '运行中',
      hint: `每日 ${scheduleStatus.dailyTime} 自动更新`,
      tone: 'ok',
      actionLabel: '管理排期',
      targetTab: 'schedule',
    }
  }

  // 4. 内容治理
  let moderationCard: OwnerOverviewCard
  if (moderationLoading) {
    moderationCard = {
      id: 'moderation',
      label: '内容治理',
      value: '读取中',
      hint: '正在核查标旗队列',
      tone: 'muted',
      actionLabel: '进入治理',
      targetTab: 'moderation',
    }
  } else if (!moderationAvailable) {
    moderationCard = {
      id: 'moderation',
      label: '内容治理',
      value: '待迁 007 表',
      hint: '自动标旗 · 屋主拍板',
      tone: 'muted',
      actionLabel: '查看说明',
      targetTab: 'moderation',
    }
  } else if (pendingModerationCount > 0) {
    moderationCard = {
      id: 'moderation',
      label: '内容治理',
      value: `${pendingModerationCount} 项待核查`,
      hint: '命中规则 · 仍公开展示待确认',
      tone: 'warn',
      alert: true,
      actionLabel: '去处理',
      targetTab: 'moderation',
    }
  } else {
    moderationCard = {
      id: 'moderation',
      label: '内容治理',
      value: '暂无待核查',
      hint: '自动标旗 · 屋主拍板',
      tone: 'ok',
      actionLabel: '打开治理',
      targetTab: 'moderation',
    }
  }

  return [dailyCard, periodCard, scheduleCard, moderationCard]
}
