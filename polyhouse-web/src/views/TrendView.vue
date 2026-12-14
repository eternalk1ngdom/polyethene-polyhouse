<script setup lang="ts">
import { computed, defineAsyncComponent, nextTick, ref, watch } from 'vue'
import { RouterLink, RouterView, useRoute, useRouter } from 'vue-router'
import { ElButton, ElDialog, ElIcon, ElMessage } from 'element-plus'
import { Back, TopRight } from '@element-plus/icons-vue'
import { ApiError } from '../api/index'
import {
  formatPeriodBoardLabel,
  isTrendDate,
  isTrendMonthlyKey,
  isTrendWeeklyKey,
  submitTrendModerationDecision,
  trendArchiveSorts,
  type TrendArchiveSort,
  type TrendPeriodBoard,
  type TrendPeriodBoardType,
  type TrendProject,
  type TrendWindowCycle,
  type TrendWindowDays,
} from '../api/trend'
import ArchiveDatePicker, {
  type ArchiveDateLegendItem,
  type ArchiveDateMarker,
} from '../components/ArchiveDatePicker.vue'
import ArchivePeriodPicker, {
  type ArchivePeriodOption,
} from '../components/ArchivePeriodPicker.vue'
import { starTide } from '../config/starTide'
import { buildTrailingDateRange } from '../core/calendar'
import { useUserStore } from '../stores/useUserStore'
import {
  loadTrendArchiveCatalog,
  loadTrendPeriodBoardView,
  loadTrendWindowOverview,
  prefetchRoute,
} from '../utils/routePrefetch'
import {
  buildTrendHeaderMeta,
  categoryCounts,
  categoryLabel,
  categoryPillStyle,
  isNewFacePresence,
  isTrendCategoryFilter,
  projectCategory,
  reportInsightStatusTag,
  shortTrendDate,
  siblingProjects,
  trendCategoryKeys,
  trendNumber,
  trendTime,
  UNCATEGORIZED,
  type TrendCategoryFilter,
} from '../features/trend/presentation'
import { clearTrendEditionCache, useTrendEdition } from '../features/trend/useTrendEdition'
import type { ArchiveQueryPatch } from '../features/trend/TrendArchiveCatalog.vue'
import TrendProjectEntry from '../features/trend/TrendProjectEntry.vue'
import TrendRssDialog from '../features/trend/TrendRssDialog.vue'
import TrendSiblingNav from '../features/trend/TrendSiblingNav.vue'
import TrendSkeleton from '../features/trend/TrendSkeleton.vue'

// 「趋势风向」「开源资料库」与「官方周/月榜」非日刊首屏必需，按需拆包加载，显著削减首次进入星潮的 JS/CSS 阻塞体积。
const TrendWindowOverview = defineAsyncComponent(loadTrendWindowOverview)
const TrendArchiveCatalog = defineAsyncComponent(loadTrendArchiveCatalog)
const TrendPeriodBoardView = defineAsyncComponent(loadTrendPeriodBoardView)

type TrendPrimaryView = 'daily' | 'window' | 'archive'
type TrendBoardKind = 'daily' | 'weekly' | 'monthly'

const route = useRoute()
const router = useRouter()
const user = useUserStore()
const owner = computed(
  () => user.isLoggedIn && user.user?.role === 'OWNER' && !user.requiresPasswordChange,
)
const directory = computed(() => route.name === starTide.name)
const activeView = computed<TrendPrimaryView>(() => {
  if (route.query.view === 'window') return 'window'
  if (route.query.view === 'archive') return 'archive'
  return 'daily'
})
const isWindowView = computed(() => directory.value && activeView.value === 'window')
const isArchiveView = computed(() => directory.value && activeView.value === 'archive')
const activeBoardKind = computed<TrendBoardKind>(() => {
  if (activeView.value !== 'daily') return 'daily'
  if (route.query.board === 'weekly') return 'weekly'
  if (route.query.board === 'monthly') return 'monthly'
  return 'daily'
})
const isPeriodBoardView = computed(
  () => directory.value && activeView.value === 'daily' && activeBoardKind.value !== 'daily',
)
const activePeriodBoardType = computed<TrendPeriodBoardType>(() =>
  activeBoardKind.value === 'monthly' ? 'MONTHLY' : 'WEEKLY',
)
const selectedPeriodBoardKey = computed(() => {
  const raw = typeof route.query.p === 'string' ? route.query.p : ''
  if (activeBoardKind.value === 'weekly') return isTrendWeeklyKey(raw) ? raw : ''
  if (activeBoardKind.value === 'monthly') return isTrendMonthlyKey(raw) ? raw : ''
  return ''
})
const loadedPeriodBoard = ref<TrendPeriodBoard | null>(null)
const periodBoardOptions = computed(() => {
  const board = loadedPeriodBoard.value
  if (!board || board.boardType !== activePeriodBoardType.value) return []
  return board.availablePeriods
})
const effectivePeriodBoardKey = computed(() => {
  if (selectedPeriodBoardKey.value) return selectedPeriodBoardKey.value
  const board = loadedPeriodBoard.value
  if (board && board.boardType === activePeriodBoardType.value && board.periodKey) {
    return board.periodKey
  }
  return periodBoardOptions.value[0] ?? ''
})
const periodPickerOptions = computed<ArchivePeriodOption[]>(() =>
  periodBoardOptions.value.map((key, index) => {
    const yearMatch = /^(\d{4})-/.exec(key)
    return {
      value: key,
      label: formatPeriodBoardLabel(activePeriodBoardType.value, key),
      group: yearMatch ? `${yearMatch[1]} 年` : undefined,
      badge: index === 0 && periodBoardOptions.value.length > 1 ? '最新' : undefined,
    }
  }),
)
const windowDays = computed<TrendWindowDays>(() => (route.query.wdays === '30' ? 30 : 7))
const isAnnualWindowView = computed(
  () => isWindowView.value && route.query.wdays === 'annual',
)
const selectedAnnualYear = computed<number | null>(() => {
  const raw = typeof route.query.year === 'string' ? Number(route.query.year) : Number.NaN
  return Number.isInteger(raw) && raw >= 2020 && raw <= 2099 ? raw : null
})
const loadedAnnualYear = ref<number | null>(null)
const isRollingWindowView = computed(() => isWindowView.value && !isAnnualWindowView.value)
const edition = computed(() => (directory.value ? route.query.date : route.params.date))
const {
  report,
  reportError,
  loadingReport,
  noReport,
  loadReport,
  dates,
  periodStatuses,
  earliestDate,
  latestDate,
  loadedMonths,
  loadingMonth,
  monthError,
  loadMonth,
  resolveAdjacentDate,
  ensureDateAvailable,
  windowStats,
  windowBriefing,
  windowError,
  loadingWindow,
  loadWindow,
} = useTrendEdition(edition, directory, isRollingWindowView, windowDays)
const selectedDate = computed(() => (isTrendDate(edition.value) ? edition.value : ''))
const effectiveLatestDate = computed(() => latestDate.value ?? report.value?.periodKey ?? null)
const anchorDate = computed(() => selectedDate.value || effectiveLatestDate.value || '')
// 仅采纳已证实发布的期号，避免地址栏传入 404 缺采日期反向污染日历圆点。
const availableDates = computed(() =>
  [...new Set([report.value?.periodKey ?? '', ...dates.value].filter(Boolean))].sort().reverse(),
)
const calendarLegendItems: readonly ArchiveDateLegendItem[] = [
  { tone: 'solid', label: '更新' },
  { tone: 'hollow', label: '同榜' },
]
/** 按后端逐期变动状态生成日历双形态标记（更新=实心点 / 同榜=空心环），公共日历组件保持零星潮业务耦合。 */
const calendarDateMarkers = computed<ReadonlyMap<string, ArchiveDateMarker>>(() => {
  const markers = new Map<string, ArchiveDateMarker>()
  for (const [dateKey, info] of periodStatuses.value) {
    if (info.status === 'UNCHANGED') {
      markers.set(dateKey, {
        tone: 'hollow',
        label: info.duplicateOfDate
          ? `与 ${shortTrendDate(info.duplicateOfDate)} 榜单一致（未刷新）`
          : '与前一期榜单一致（未刷新）',
      })
    }
  }
  return markers
})
const windowHighlightRange = computed(() => {
  if (!isWindowView.value || !anchorDate.value) return null
  if (
    windowStats.value &&
    windowStats.value.anchorDate === anchorDate.value &&
    windowStats.value.windowDays === windowDays.value
  ) {
    return { start: windowStats.value.windowStart, end: windowStats.value.windowEnd }
  }
  return buildTrailingDateRange(anchorDate.value, windowDays.value)
})
/** 页头实时展示的有效锚点日期：风向视图跟随窗口锚点，日报视图跟随已加载期号。 */
const headerDate = computed(() => {
  const candidate = isWindowView.value
    ? (windowStats.value?.anchorDate ?? anchorDate.value)
    : (report.value?.periodKey ?? anchorDate.value)
  return isTrendDate(candidate) ? candidate : ''
})
/** 页头左侧克制副文与右侧斜体日期水印；资料库视图展示全历史检索副文。 */
const headerMeta = computed(() => {
  if (isArchiveView.value) {
    return {
      subtitle: '开源资料库 · 按项目去重检索全站中文精读',
      watermark: null,
    }
  }
  if (isPeriodBoardView.value) {
    const key = effectivePeriodBoardKey.value
    const label = formatPeriodBoardLabel(activePeriodBoardType.value, key || null)
    const kindName = activeBoardKind.value === 'weekly' ? '开源周刊' : '开源月刊'
    let watermark: { eyebrow: string; dayMark: string }
    if (activeBoardKind.value === 'weekly') {
      const m = /^(\d{4})-W(\d{2})$/.exec(key)
      watermark = m
        ? { eyebrow: `${m[1]} WEEKLY`, dayMark: `W${m[2]}` }
        : { eyebrow: 'WEEKLY', dayMark: 'TOP' }
    } else {
      const m = /^(\d{4})-(\d{2})$/.exec(key)
      watermark = m
        ? { eyebrow: `${m[1]} MONTHLY`, dayMark: m[2]! }
        : { eyebrow: 'MONTHLY', dayMark: 'TOP' }
    }
    return {
      subtitle: `${kindName} · ${label}`,
      watermark,
    }
  }
  if (isAnnualWindowView.value) {
    const yearDisplay = selectedAnnualYear.value ?? loadedAnnualYear.value
    return {
      subtitle: yearDisplay ? `年度风向与年榜 · ${yearDisplay} 年` : '年度风向与年榜',
      watermark: yearDisplay ? { eyebrow: 'ANNUAL', dayMark: String(yearDisplay) } : null,
    }
  }
  return buildTrendHeaderMeta({
    isWindowView: isWindowView.value,
    date: headerDate.value,
    windowStart: windowStats.value?.windowStart ?? windowHighlightRange.value?.start ?? null,
    windowEnd: windowStats.value?.anchorDate ?? windowHighlightRange.value?.end ?? null,
    windowDays: windowDays.value,
  })
})
/** 全站开源资料库 URL 同步查询态，确保进入详情再返回原样还原搜索词、筛选条件与页码。 */
const archiveQ = computed(() => (typeof route.query.aq === 'string' ? route.query.aq : ''))
const archiveCat = computed(() =>
  typeof route.query.acat === 'string' &&
  (trendCategoryKeys as readonly string[]).includes(route.query.acat)
    ? route.query.acat
    : '',
)
const archiveLang = computed(() => (typeof route.query.alang === 'string' ? route.query.alang : ''))
const archiveRising = computed(() => route.query.arising === '1')
const archiveSort = computed<TrendArchiveSort>(() =>
  typeof route.query.asort === 'string' &&
  (trendArchiveSorts as readonly string[]).includes(route.query.asort)
    ? (route.query.asort as TrendArchiveSort)
    : 'latest',
)
const archivePage = computed(() => {
  const raw = typeof route.query.apage === 'string' ? Number(route.query.apage) : 1
  return Number.isInteger(raw) && raw >= 1 && raw <= 50 ? raw : 1
})
const language = computed(() => (typeof route.query.lang === 'string' ? route.query.lang : ''))
const category = computed<TrendCategoryFilter | ''>(() =>
  isTrendCategoryFilter(route.query.cat) ? route.query.cat : '',
)
const onlyNew = computed(() => route.query.fresh === '1')
const onlyRising = computed(() => route.query.rising === '1')
const presenceSummary = computed(() => report.value?.presenceSummary ?? null)
const newFaceCount = computed(() => presenceSummary.value?.newCount ?? 0)
const risingStarCount = computed(
  () => (report.value?.items ?? []).filter((item) => item.risingStar).length,
)
const isUnchangedBoard = computed(() => report.value?.boardStatus === 'UNCHANGED')
const duplicateSourceDate = computed(() => report.value?.duplicateOfDate ?? null)
const insightStatusTag = computed(() =>
  report.value ? reportInsightStatusTag(report.value) : null,
)
const freshToggleTitle = computed(() => {
  if (onlyNew.value) return undefined
  if (isUnchangedBoard.value) {
    return duplicateSourceDate.value
      ? `本期榜单与 ${shortTrendDate(duplicateSourceDate.value)} 一致`
      : '本期榜单与上期一致'
  }
  return !presenceSummary.value ? '暂无上期榜单可供对比' : undefined
})
const languages = computed(() => {
  const counts = new Map<string, number>()
  for (const item of report.value?.items ?? []) {
    if (item.primaryLanguage)
      counts.set(item.primaryLanguage, (counts.get(item.primaryLanguage) ?? 0) + 1)
  }
  return [...counts].sort(([a], [b]) => a.localeCompare(b))
})
const categoryOptions = computed(() => {
  const counts = categoryCounts((report.value?.items ?? []).map((item) => item.insight?.category))
  const list: { key: TrendCategoryFilter; label: string; count: number }[] = trendCategoryKeys.map(
    (key) => ({
      key,
      label: categoryLabel(key),
      count: counts.get(key) ?? 0,
    }),
  )
  const uncategorizedCount = counts.get(UNCATEGORIZED) ?? 0
  // 只有存在无解读项目或网址显式指定未分类时才列出该项，避免常规完整期号多出无用选项。
  if (uncategorizedCount > 0 || category.value === UNCATEGORIZED) {
    list.push({
      key: UNCATEGORIZED,
      label: categoryLabel(null),
      count: uncategorizedCount,
    })
  }
  return list
})
const hasFilter = computed(() =>
  Boolean(language.value || category.value || onlyNew.value || onlyRising.value),
)
const entries = computed(
  () =>
    report.value?.items.filter(
      (item) =>
        (!language.value || item.primaryLanguage === language.value) &&
        (!category.value || projectCategory(item.insight?.category) === category.value) &&
        (!onlyNew.value || isNewFacePresence(item.presence)) &&
        (!onlyRising.value || item.risingStar),
    ) ?? [],
)
const repoName = computed(() => `${route.params.owner}/${route.params.repo}`)
const project = computed(() =>
  report.value?.items.find((item) => item.fullName.toLowerCase() === repoName.value.toLowerCase()),
)
const listHeading = ref<HTMLElement>()
const detailPanel = ref<HTMLElement>()
const rssDialogOpen = ref(false)
const rssTriggerBtn = ref<HTMLButtonElement | null>(null)

function openRssDialog() {
  rssDialogOpen.value = true
}

function closeRssDialog() {
  rssDialogOpen.value = false
  void nextTick(() => {
    rssTriggerBtn.value?.focus({ preventScroll: true })
  })
}

function archiveQueryFields(override?: ArchiveQueryPatch) {
  const q = override?.q !== undefined ? override.q : archiveQ.value
  const cat = override?.cat !== undefined ? override.cat : archiveCat.value
  const lang = override?.lang !== undefined ? override.lang : archiveLang.value
  const rising = override?.risingOnly !== undefined ? override.risingOnly : archiveRising.value
  const sort = override?.sort !== undefined ? override.sort : archiveSort.value
  const page = override?.page !== undefined ? override.page : archivePage.value
  return {
    aq: q || undefined,
    acat: cat || undefined,
    alang: lang || undefined,
    arising: rising ? '1' : undefined,
    asort: sort !== 'latest' ? sort : undefined,
    apage: page > 1 ? String(page) : undefined,
  }
}

function directoryLocation(
  date: string,
  lang: string,
  cat = '',
  at?: string,
  view?: 'window' | 'archive',
  fresh = false,
  rising = false,
  archivePatch?: ArchiveQueryPatch,
  daysOverride?: TrendWindowDays,
) {
  if (view === 'archive') {
    return {
      name: starTide.name,
      query: {
        view: 'archive',
        ...archiveQueryFields(archivePatch),
        at,
      },
    }
  }
  const targetWindowDays = daysOverride ?? windowDays.value
  return {
    name: starTide.name,
    query: {
      date: date || undefined,
      lang: view === 'window' ? undefined : lang || undefined,
      cat: view === 'window' ? undefined : cat || undefined,
      fresh: view === 'window' ? undefined : fresh ? '1' : undefined,
      rising: view === 'window' ? undefined : rising ? '1' : undefined,
      view: view === 'window' ? 'window' : undefined,
      wdays: view === 'window' && targetWindowDays === 30 ? '30' : undefined,
      at,
    },
  }
}
const returnView = computed<'window' | 'archive' | undefined>(() =>
  route.query.view === 'window'
    ? 'window'
    : route.query.view === 'archive'
      ? 'archive'
      : undefined,
)
const returnBoardKind = computed<'weekly' | 'monthly' | undefined>(() =>
  route.query.board === 'weekly'
    ? 'weekly'
    : route.query.board === 'monthly'
      ? 'monthly'
      : undefined,
)
const returnPeriodBoardKey = computed(() => {
  const raw = typeof route.query.p === 'string' ? route.query.p : ''
  if (returnBoardKind.value === 'weekly') return isTrendWeeklyKey(raw) ? raw : ''
  if (returnBoardKind.value === 'monthly') return isTrendMonthlyKey(raw) ? raw : ''
  return ''
})
/** 从七日风向跳往历史某日站内精读页时，保留原七日风向锚点日以便返回原窗口。 */
const windowReturnDate = computed(() =>
  isTrendDate(route.query.windowDate) ? route.query.windowDate : '',
)
const inWindowContext = computed(() => isWindowView.value || returnView.value === 'window')
const inArchiveContext = computed(() => isArchiveView.value || returnView.value === 'archive')
const returnTo = computed(() => {
  if (returnBoardKind.value) {
    return {
      name: starTide.name,
      query: {
        board: returnBoardKind.value,
        p: returnPeriodBoardKey.value || undefined,
      },
    }
  }
  if (returnView.value === 'window' && route.query.wdays === 'annual') {
    return {
      name: starTide.name,
      query: {
        view: 'window',
        wdays: 'annual',
        year: selectedAnnualYear.value ? String(selectedAnnualYear.value) : undefined,
      },
    }
  }
  return directoryLocation(
    returnView.value === 'window' && windowReturnDate.value
      ? windowReturnDate.value
      : selectedDate.value,
    language.value,
    category.value,
    project.value?.fullName ?? repoName.value,
    returnView.value,
    onlyNew.value,
    onlyRising.value,
  )
})
const neighbors = computed(() => {
  if (!report.value || !project.value) return null
  // 从趋势风向或开源资料库进入时沿整期排名连读；从日刊进入时沿当前筛选结果连读，不在结果内则自动退回整期。
  const list = inWindowContext.value || inArchiveContext.value ? report.value.items : entries.value
  return siblingProjects(list, report.value.items, project.value.fullName)
})
const neighborScope = computed(() => {
  if (!neighbors.value?.filtered) return '按本期排名'
  const parts: string[] = []
  if (onlyNew.value) parts.push('仅看新面孔')
  if (onlyRising.value) parts.push('潜力新星')
  if (language.value) parts.push(language.value)
  if (category.value) {
    parts.push(categoryLabel(category.value === UNCATEGORIZED ? null : category.value))
  }
  return `按 ${parts.join(' · ')} 筛选`
})
function detailLocation(name: string, targetDate?: string) {
  const [owner, repo] = name.split('/')
  const period =
    targetDate && isTrendDate(targetDate) ? targetDate : report.value?.periodKey
  if (inArchiveContext.value) {
    return {
      name: 'star-tide-project',
      params: { date: period, owner, repo },
      query: {
        view: 'archive',
        ...archiveQueryFields(),
      },
    }
  }
  if (isPeriodBoardView.value || returnBoardKind.value) {
    const board = isPeriodBoardView.value ? activeBoardKind.value : returnBoardKind.value
    const periodParam = isPeriodBoardView.value
      ? effectivePeriodBoardKey.value
      : returnPeriodBoardKey.value
    return {
      name: 'star-tide-project',
      params: { date: period, owner, repo },
      query: {
        board: board === 'weekly' || board === 'monthly' ? board : undefined,
        p: periodParam || undefined,
      },
    }
  }
  const windowAnchor = isWindowView.value
    ? (windowStats.value?.anchorDate ?? report.value?.periodKey ?? '')
    : windowReturnDate.value
  return {
    name: 'star-tide-project',
    params: { date: period, owner, repo },
    query: {
      lang: inWindowContext.value ? undefined : language.value || undefined,
      cat: inWindowContext.value ? undefined : category.value || undefined,
      fresh: inWindowContext.value ? undefined : onlyNew.value ? '1' : undefined,
      rising: inWindowContext.value ? undefined : onlyRising.value ? '1' : undefined,
      view: inWindowContext.value ? 'window' : undefined,
      wdays: inWindowContext.value
        ? route.query.wdays === 'annual'
          ? 'annual'
          : windowDays.value === 30
            ? '30'
            : undefined
        : undefined,
      year:
        inWindowContext.value && route.query.wdays === 'annual' && selectedAnnualYear.value
          ? String(selectedAnnualYear.value)
          : undefined,
      windowDate:
        inWindowContext.value &&
        route.query.wdays !== 'annual' &&
        windowAnchor &&
        period &&
        windowAnchor !== period
          ? windowAnchor
          : undefined,
    },
  }
}
/** 随当前期号与筛选条件一次性预计算详情地址，避免模板重渲染时重复调用 25 次 router.resolve。 */
const entryHrefs = computed(() => {
  const map = new Map<string, string>()
  for (const item of entries.value) {
    map.set(item.fullName, router.resolve(detailLocation(item.fullName)).href)
  }
  return map
})
function ordinaryClick(event: MouseEvent) {
  return event.button === 0 && !event.metaKey && !event.ctrlKey && !event.shiftKey && !event.altKey
}
const blockTarget = ref<TrendProject | null>(null)
const blockNote = ref('')
const blockingRepo = ref(false)
const blockRepoError = ref('')
const blockDialogVisible = computed({
  get: () => blockTarget.value !== null,
  set: (visible: boolean) => {
    if (!visible && !blockingRepo.value) blockTarget.value = null
  },
})

function openDetailBlockDialog(target: TrendProject): void {
  if (!owner.value) return
  blockTarget.value = target
  blockNote.value = ''
  blockRepoError.value = ''
}

function onBlockNoteInput(event: Event): void {
  blockNote.value = (event.target as HTMLInputElement | null)?.value ?? ''
}

async function confirmDetailBlock(): Promise<void> {
  const target = blockTarget.value
  if (!target || blockingRepo.value || !user.token) return
  blockingRepo.value = true
  blockRepoError.value = ''
  try {
    const res = await submitTrendModerationDecision(user.token, {
      repositoryId: target.repositoryId ?? undefined,
      fullName: target.fullName,
      action: 'BLOCK',
      note: blockNote.value.trim() || undefined,
    })
    if (!res.tableAvailable) {
      blockRepoError.value = res.message
      return
    }
    clearTrendEditionCache()
    blockTarget.value = null
    ElMessage.success(`已屏蔽 ${target.fullName}，可在星潮发布台「内容治理」随时恢复`)
    await router.replace(directoryLocation(selectedDate.value, ''))
    void loadReport()
  } catch (failure: unknown) {
    blockRepoError.value =
      (failure instanceof ApiError && failure.message) || '屏蔽操作失败，请稍后重试。'
  } finally {
    blockingRepo.value = false
  }
}

async function openProject(event: MouseEvent, name: string, targetDate?: string) {
  if (!ordinaryClick(event)) return
  if (!isArchiveView.value && !isPeriodBoardView.value && !isAnnualWindowView.value && !report.value)
    return
  event.preventDefault()
  const destination = detailLocation(name, targetDate)
  if (isPeriodBoardView.value || isAnnualWindowView.value) {
    await router.push({ ...destination, state: { tideOrigin: router.currentRoute.value.fullPath } })
    return
  }
  // 先固定实际期号与当前视图，跨午夜或刷新详情后仍可后退到同一期与原位置。
  const originDate = isWindowView.value
    ? (windowStats.value?.anchorDate ?? report.value?.periodKey ?? '')
    : (report.value?.periodKey ?? '')
  const originView = isArchiveView.value
    ? 'archive'
    : isWindowView.value
      ? 'window'
      : undefined
  const origin = directoryLocation(
    originDate,
    language.value,
    category.value,
    name,
    originView,
    onlyNew.value,
    onlyRising.value,
  )
  await router.replace({ ...origin, state: { tideScroll: window.scrollY }, force: true })
  await router.push({ ...destination, state: { tideOrigin: router.currentRoute.value.fullPath } })
}
function selectWindowCycle(cycle: TrendWindowCycle) {
  if (cycle === 'annual') {
    if (isAnnualWindowView.value) return
    void router.replace({
      name: starTide.name,
      query: {
        view: 'window',
        wdays: 'annual',
        year: selectedAnnualYear.value ? String(selectedAnnualYear.value) : undefined,
      },
    })
    return
  }
  if (!isAnnualWindowView.value && cycle === windowDays.value) return
  void router.replace(
    directoryLocation(
      selectedDate.value,
      '',
      '',
      undefined,
      'window',
      false,
      false,
      undefined,
      cycle,
    ),
  )
}
function selectAnnualYear(year: number) {
  void router.replace({
    name: starTide.name,
    query: {
      view: 'window',
      wdays: 'annual',
      year: String(year),
    },
  })
}
function onAnnualYearLoaded(year: number) {
  loadedAnnualYear.value = year
}
/** 开源资料库查询条件变动时同步更新 URL query，确保刷新与详情返回零丢失。 */
function updateArchiveQuery(patch: ArchiveQueryPatch) {
  void router.replace(directoryLocation('', '', '', undefined, 'archive', false, false, patch))
}
/** 一键清空日刊全部筛选条件。 */
function clearDailyFilters() {
  void router.replace(directoryLocation(selectedDate.value, '', '', undefined, undefined, false, false))
}
/** 从七日风向样本脉搏条直接打开某一天的开源日刊。 */
function openDailyDate(targetDate: string) {
  if (!isTrendDate(targetDate)) return
  void router.push(directoryLocation(targetDate, '', '', undefined, undefined, false, false))
}
/** 详情页连续阅读采用 replace，不堆叠多条历史；点“返回当期榜单”会定位到最后读的那一篇。 */
async function openSibling(event: MouseEvent, name: string) {
  if (!ordinaryClick(event) || !report.value) return
  event.preventDefault()
  await router.replace(detailLocation(name))
}
/** 从详情页右侧「星潮上榜轨迹」卡片跳转至该仓库的历史某期精读，保留原来源视图上下文。 */
async function openHistoryDate(event: MouseEvent, targetDate: string, targetFullName: string) {
  if (!ordinaryClick(event) || !isTrendDate(targetDate)) return
  event.preventDefault()
  await router.replace(detailLocation(targetFullName, targetDate))
}
function goBack(event: MouseEvent) {
  if (!ordinaryClick(event)) return
  event.preventDefault()
  const origin = window.history.state?.tideOrigin
  if (
    project.value &&
    origin === router.resolve(returnTo.value).fullPath &&
    origin === window.history.state?.back
  )
    router.back()
  else void router.replace(returnTo.value)
}
function selectView(view: TrendPrimaryView) {
  if (view === activeView.value) return
  void router.replace(
    directoryLocation(
      selectedDate.value,
      language.value,
      category.value,
      undefined,
      view === 'daily' ? undefined : view,
      onlyNew.value,
      onlyRising.value,
    ),
  )
}
function selectBoardKind(kind: TrendBoardKind) {
  if (kind === activeBoardKind.value && activeView.value === 'daily') return
  if (kind === 'daily') {
    void router.replace(
      directoryLocation(
        selectedDate.value,
        language.value,
        category.value,
        undefined,
        undefined,
        onlyNew.value,
        onlyRising.value,
      ),
    )
    return
  }
  loadedPeriodBoard.value = null
  void router.replace({
    name: starTide.name,
    query: {
      board: kind,
    },
  })
}
function selectPeriodBoardKey(nextPeriod: string) {
  if (!isPeriodBoardView.value) return
  void router.replace({
    name: starTide.name,
    query: {
      board: activeBoardKind.value,
      p: nextPeriod || undefined,
    },
  })
}
function onPeriodBoardLoaded(board: TrendPeriodBoard | null) {
  loadedPeriodBoard.value = board
}
function selectDate(nextDate: string) {
  void router.push(
    directoryLocation(
      nextDate,
      '',
      '',
      undefined,
      isWindowView.value ? 'window' : undefined,
      false,
      false,
    ),
  )
}
async function handleStepDate(direction: 'prev' | 'next', resolvedDate: string | null) {
  if (resolvedDate) return
  if (!anchorDate.value) return
  const target = await resolveAdjacentDate(anchorDate.value, direction)
  if (target) selectDate(target)
}
function selectLanguage(event: Event) {
  void router.replace(
    directoryLocation(
      selectedDate.value,
      (event.target as HTMLSelectElement).value,
      category.value,
      undefined,
      undefined,
      onlyNew.value,
      onlyRising.value,
    ),
  )
}
function selectCategory(event: Event) {
  void router.replace(
    directoryLocation(
      selectedDate.value,
      language.value,
      (event.target as HTMLSelectElement).value,
      undefined,
      undefined,
      onlyNew.value,
      onlyRising.value,
    ),
  )
}
function toggleOnlyNew() {
  void router.replace(
    directoryLocation(
      selectedDate.value,
      language.value,
      category.value,
      undefined,
      undefined,
      !onlyNew.value,
      onlyRising.value,
    ),
  )
}
function toggleOnlyRising() {
  void router.replace(
    directoryLocation(
      selectedDate.value,
      language.value,
      category.value,
      undefined,
      undefined,
      onlyNew.value,
      !onlyRising.value,
    ),
  )
}

// 仅在页面或日报就绪时恢复焦点，筛选和更早日期加载不抢占键盘操作。
watch(
  [directory, report, repoName, isArchiveView],
  async () => {
    await nextTick()
    if (!directory.value) {
      if (!report.value) return
      detailPanel.value?.querySelector('h1')?.focus({ preventScroll: true })
      return
    }
    if (!isArchiveView.value && !report.value) return
    if (typeof route.query.at !== 'string') return
    const target = isArchiveView.value
      ? document.getElementById('archive-' + route.query.at)
      : document.getElementById('repo-' + route.query.at)
    const element = target ?? listHeading.value
    element?.focus({ preventScroll: true })
    const offset = window.history.state?.tideScroll
    if (target && typeof offset === 'number') window.scrollTo(0, offset)
    else if (isArchiveView.value && typeof offset === 'number') window.scrollTo(0, offset)
    else element?.scrollIntoView({ block: 'center' })
  },
  { immediate: true, flush: 'post' },
)
</script>

<template>
  <div class="reader">
    <div class="sheet">
      <template v-if="directory">
        <header class="cover">
          <div class="cover-main">
            <h1>星潮 <em lang="en">StarTide</em></h1>
            <div class="cover-sub-row">
              <p class="cover-sub">{{ headerMeta.subtitle }}</p>
              <div class="cover-actions">
                <button
                  ref="rssTriggerBtn"
                  type="button"
                  class="cover-action-link cover-rss-btn"
                  title="用阅读器自动追更星潮日报（RSS）"
                  aria-haspopup="dialog"
                  :aria-expanded="rssDialogOpen"
                  @click="openRssDialog"
                >
                  <svg
                    class="rss-icon"
                    viewBox="0 0 16 16"
                    width="13"
                    height="13"
                    fill="currentColor"
                    aria-hidden="true"
                  >
                    <circle cx="3.2" cy="12.8" r="1.7" />
                    <path
                      d="M1.8 6.8a7.4 7.4 0 0 1 7.4 7.4H7.1a5.3 5.3 0 0 0-5.3-5.3V6.8Zm0-4.8a12.2 12.2 0 0 1 12.2 12.2h-2.1A10.1 10.1 0 0 0 1.8 4.1V2Z"
                    />
                  </svg>
                  <span>订阅更新</span>
                </button>
                <RouterLink v-if="owner" :to="starTide.ownerRoute" class="cover-action-link"
                  >星潮发布台</RouterLink
                >
              </div>
            </div>
          </div>
          <div v-if="headerMeta.watermark" class="cover-watermark" aria-hidden="true">
            <span class="cover-watermark-eyebrow">{{ headerMeta.watermark.eyebrow }}</span>
            <span class="cover-watermark-day">{{ headerMeta.watermark.dayMark }}</span>
          </div>
        </header>

        <!-- 方案 A：一级报刊底线栏目栏，左侧仅留 3 个互斥栏目，右侧仅留时间坐标（资料库视图自动隐藏）。 -->
        <nav class="nav-bar" aria-label="星潮主栏目">
          <div class="nav-tabs" role="tablist" aria-label="星潮阅读视图">
            <button
              type="button"
              role="tab"
              class="nav-tab"
              :class="{ active: activeView === 'daily' }"
              :aria-selected="activeView === 'daily'"
              @click="selectView('daily')"
            >
              开源榜单
            </button>
            <button
              type="button"
              role="tab"
              class="nav-tab"
              :class="{ active: activeView === 'window' }"
              :aria-selected="activeView === 'window'"
              @pointerenter="prefetchRoute('/trend-window')"
              @focus="prefetchRoute('/trend-window')"
              @click="selectView('window')"
            >
              趋势风向
            </button>
            <button
              type="button"
              role="tab"
              class="nav-tab"
              :class="{ active: activeView === 'archive' }"
              :aria-selected="activeView === 'archive'"
              @pointerenter="prefetchRoute('/trend-archive')"
              @focus="prefetchRoute('/trend-archive')"
              @click="selectView('archive')"
            >
              开源资料库
            </button>
          </div>
          <div v-if="isPeriodBoardView" class="nav-date">
            <ArchivePeriodPicker
              :model-value="effectivePeriodBoardKey"
              :options="periodPickerOptions"
              align="right"
              :aria-label="activeBoardKind === 'weekly' ? '周榜期号切换' : '月榜期号切换'"
              :panel-title="activeBoardKind === 'weekly' ? '选择周榜期号' : '选择月榜期号'"
              :placeholder="
                formatPeriodBoardLabel(activePeriodBoardType, effectivePeriodBoardKey || null)
              "
              older-label="查看更早一期"
              newer-label="查看更新一期"
              :unit-label="activeBoardKind === 'weekly' ? '期周榜' : '期月榜'"
              @update:model-value="selectPeriodBoardKey"
            />
          </div>
          <div v-else-if="!isArchiveView && !isAnnualWindowView" class="nav-date">
            <ArchiveDatePicker
              :model-value="selectedDate"
              :latest-date="effectiveLatestDate"
              :earliest-date="earliestDate"
              :available-dates="availableDates"
              :loaded-months="loadedMonths"
              :resolve-date="ensureDateAvailable"
              :loading-month="loadingMonth"
              :month-error="monthError"
              :highlight-range="windowHighlightRange"
              :date-markers="calendarDateMarkers"
              :legend-items="calendarLegendItems"
              aria-label="日报日期"
              unit-label="期有日报"
              item-noun="日报"
              empty-month-text="本月暂无日报"
              @update:model-value="selectDate"
              @month-change="loadMonth"
              @retry-month="(ym) => loadMonth(ym, true)"
              @step="handleStepDate"
            />
          </div>
        </nav>
      </template>
      <a v-else class="utility back" :href="router.resolve(returnTo).href" @click="goBack"
        ><ElIcon aria-hidden="true"><Back /></ElIcon>
        {{
          returnBoardKind === 'weekly'
            ? '返回开源周刊'
            : returnBoardKind === 'monthly'
              ? '返回开源月刊'
              : returnView === 'archive'
                ? '返回开源资料库'
                : returnView === 'window'
                  ? '返回趋势风向'
                  : '返回当期榜单'
        }}</a
      >
      <TrendPeriodBoardView
        v-if="isPeriodBoardView"
        :board-type="activePeriodBoardType"
        :period-key="selectedPeriodBoardKey"
        :resolve-daily-href="
          (name, latestDailyDate) => router.resolve(detailLocation(name, latestDailyDate)).href
        "
        @loaded="onPeriodBoardLoaded"
        @open-daily-project="openProject"
        @select-latest="selectPeriodBoardKey('')"
      >
        <template #cycle-switch>
          <div class="board-cycle-switch" role="tablist" aria-label="开源榜单周期">
            <button
              type="button"
              role="tab"
              class="board-cycle-btn"
              :class="{ active: activeBoardKind === 'daily' }"
              :aria-selected="activeBoardKind === 'daily'"
              @click="selectBoardKind('daily')"
            >
              日榜
            </button>
            <button
              type="button"
              role="tab"
              class="board-cycle-btn"
              :class="{ active: activeBoardKind === 'weekly' }"
              :aria-selected="activeBoardKind === 'weekly'"
              @pointerenter="prefetchRoute('/trend-period-board')"
              @focus="prefetchRoute('/trend-period-board')"
              @click="selectBoardKind('weekly')"
            >
              周榜
            </button>
            <button
              type="button"
              role="tab"
              class="board-cycle-btn"
              :class="{ active: activeBoardKind === 'monthly' }"
              :aria-selected="activeBoardKind === 'monthly'"
              @pointerenter="prefetchRoute('/trend-period-board')"
              @focus="prefetchRoute('/trend-period-board')"
              @click="selectBoardKind('monthly')"
            >
              月榜
            </button>
          </div>
        </template>
      </TrendPeriodBoardView>
      <TrendArchiveCatalog
        v-else-if="isArchiveView"
        :q="archiveQ"
        :cat="archiveCat"
        :lang="archiveLang"
        :rising-only="archiveRising"
        :sort="archiveSort"
        :page="archivePage"
        :resolve-project-href="
          (name, latestDate) => router.resolve(detailLocation(name, latestDate)).href
        "
        @update-query="updateArchiveQuery"
        @open-project="openProject"
      />
      <TrendWindowOverview
        v-else-if="isAnnualWindowView"
        :stats="null"
        :briefing="null"
        :window-days="windowDays"
        :annual-mode="true"
        :annual-year="selectedAnnualYear"
        :loading="false"
        error=""
        :resolve-detail-href="
          (name, targetDate) => router.resolve(detailLocation(name, targetDate)).href
        "
        @update-cycle="selectWindowCycle"
        @update-annual-year="selectAnnualYear"
        @loaded-annual-year="onAnnualYearLoaded"
        @open-project="openProject"
        @open-date="openDailyDate"
      />
      <template v-else-if="loadingReport">
        <div v-if="directory && activeView === 'daily'" class="section-head section-head--fallback">
          <div class="head-title">
            <h2>开源日刊</h2>
            <div class="board-cycle-switch" role="tablist" aria-label="开源榜单周期">
              <button
                type="button"
                role="tab"
                class="board-cycle-btn active"
                aria-selected="true"
                @click="selectBoardKind('daily')"
              >
                日榜
              </button>
              <button
                type="button"
                role="tab"
                class="board-cycle-btn"
                aria-selected="false"
                @pointerenter="prefetchRoute('/trend-period-board')"
                @focus="prefetchRoute('/trend-period-board')"
                @click="selectBoardKind('weekly')"
              >
                周榜
              </button>
              <button
                type="button"
                role="tab"
                class="board-cycle-btn"
                aria-selected="false"
                @pointerenter="prefetchRoute('/trend-period-board')"
                @focus="prefetchRoute('/trend-period-board')"
                @click="selectBoardKind('monthly')"
              >
                月榜
              </button>
            </div>
          </div>
        </div>
        <TrendSkeleton :variant="directory ? 'list' : 'detail'" />
      </template>
      <div v-else-if="reportError" class="state" role="alert">
        <div v-if="directory && activeView === 'daily'" class="state-cycle-row">
          <div class="board-cycle-switch" role="tablist" aria-label="开源榜单周期">
            <button
              type="button"
              role="tab"
              class="board-cycle-btn active"
              aria-selected="true"
              @click="selectBoardKind('daily')"
            >
              日榜
            </button>
            <button
              type="button"
              role="tab"
              class="board-cycle-btn"
              aria-selected="false"
              @click="selectBoardKind('weekly')"
            >
              周榜
            </button>
            <button
              type="button"
              role="tab"
              class="board-cycle-btn"
              aria-selected="false"
              @click="selectBoardKind('monthly')"
            >
              月榜
            </button>
          </div>
        </div>
        <p>{{ reportError }}</p>
        <ElButton @click="loadReport">重新读取</ElButton>
        <RouterLink :to="starTide.route">查看最新一期</RouterLink>
      </div>
      <div v-else-if="noReport" class="state" role="status">
        <div v-if="directory && activeView === 'daily'" class="state-cycle-row">
          <div class="board-cycle-switch" role="tablist" aria-label="开源榜单周期">
            <button
              type="button"
              role="tab"
              class="board-cycle-btn active"
              aria-selected="true"
              @click="selectBoardKind('daily')"
            >
              日榜
            </button>
            <button
              type="button"
              role="tab"
              class="board-cycle-btn"
              aria-selected="false"
              @click="selectBoardKind('weekly')"
            >
              周榜
            </button>
            <button
              type="button"
              role="tab"
              class="board-cycle-btn"
              aria-selected="false"
              @click="selectBoardKind('monthly')"
            >
              月榜
            </button>
          </div>
        </div>
        <h2>{{ selectedDate ? '该日没有已发布的日报' : '暂无已发布的日报' }}</h2>
        <RouterLink v-if="selectedDate" :to="starTide.route">返回最新一期</RouterLink>
      </div>
      <template v-else-if="report && directory">
        <TrendWindowOverview
          v-if="isWindowView"
          :stats="windowStats"
          :briefing="windowBriefing"
          :window-days="windowDays"
          :annual-mode="false"
          :annual-year="selectedAnnualYear"
          :loading="loadingWindow"
          :error="windowError"
          :resolve-detail-href="
            (name, targetDate) => router.resolve(detailLocation(name, targetDate)).href
          "
          @retry="loadWindow()"
          @update-cycle="selectWindowCycle"
          @open-project="openProject"
          @open-date="openDailyDate"
        />
        <template v-else>
          <div class="section-head">
            <div class="head-title">
              <h2 ref="listHeading" tabindex="-1">开源日刊</h2>
              <div class="board-cycle-switch" role="tablist" aria-label="开源榜单周期">
                <button
                  type="button"
                  role="tab"
                  class="board-cycle-btn"
                  :class="{ active: activeBoardKind === 'daily' }"
                  :aria-selected="activeBoardKind === 'daily'"
                  @click="selectBoardKind('daily')"
                >
                  日榜
                </button>
                <button
                  type="button"
                  role="tab"
                  class="board-cycle-btn"
                  :class="{ active: activeBoardKind === 'weekly' }"
                  :aria-selected="activeBoardKind === 'weekly'"
                  @pointerenter="prefetchRoute('/trend-period-board')"
                  @focus="prefetchRoute('/trend-period-board')"
                  @click="selectBoardKind('weekly')"
                >
                  周榜
                </button>
                <button
                  type="button"
                  role="tab"
                  class="board-cycle-btn"
                  :class="{ active: activeBoardKind === 'monthly' }"
                  :aria-selected="activeBoardKind === 'monthly'"
                  @pointerenter="prefetchRoute('/trend-period-board')"
                  @focus="prefetchRoute('/trend-period-board')"
                  @click="selectBoardKind('monthly')"
                >
                  月榜
                </button>
              </div>
              <button
                v-if="isUnchangedBoard && duplicateSourceDate"
                type="button"
                class="status-tag status-tag--unchanged"
                :aria-label="`与 ${duplicateSourceDate} 同榜，点击跳至 ${duplicateSourceDate} 更新日`"
                :title="`本期榜单与 ${duplicateSourceDate} 完全一致（未刷新），点击跳至更新日`"
                @click="selectDate(duplicateSourceDate)"
              >
                <span class="jump-label-full"
                  >与 {{ shortTrendDate(duplicateSourceDate) }} 同榜 ·
                  <span class="jump-action">跳至更新日</span></span
                >
                <span class="jump-label-short"
                  >同 {{ shortTrendDate(duplicateSourceDate) }} 榜 ·
                  <span class="jump-action">跳转</span></span
                >
              </button>
              <span
                v-else-if="isUnchangedBoard"
                class="status-tag status-tag--unchanged-static"
                role="status"
                title="本期榜单与上期完全一致，未计入新增上榜或连榜递增。"
                >榜单未刷新</span
              >
              <span
                v-if="insightStatusTag"
                class="status-tag"
                :class="{ 'status-tag--stale': insightStatusTag.tone === 'stale' }"
                role="status"
                :title="insightStatusTag.title"
                >{{ insightStatusTag.label }}</span
              >
            </div>
            <p class="meta">
              <time :datetime="report.periodKey">{{ report.periodKey }}</time>
              <span>本期 {{ report.items.length }} 个项目</span>
              <span v-if="isUnchangedBoard"
                >较 {{ duplicateSourceDate ? shortTrendDate(duplicateSourceDate) : '上期' }}
                榜单无变动</span
              >
              <span v-else-if="presenceSummary"
                >今日新上榜 {{ presenceSummary.newCount }} 个</span
              >
              <span>采集于 {{ trendTime(report.capturedAt) }}（北京时间）</span>
            </p>
            <a class="utility" :href="report.sourceUrl" target="_blank" rel="noopener noreferrer"
              >GitHub 日榜 <ElIcon aria-hidden="true"><TopRight /></ElIcon
            ></a>
          </div>
          <!-- 方案 A 列表内置轻筛选条：去掉外置冗余标签，控件降高至 34px、未选中素净克制。 -->
          <div class="daily-filter-bar" role="region" aria-label="本期榜单筛选">
            <div class="daily-selects">
              <select
                v-if="languages.length || language"
                id="trend-language"
                class="filter-select"
                aria-label="按编程语言筛选"
                :value="language"
                @change="selectLanguage"
              >
                <option value="">全部语言</option>
                <option
                  v-if="language && !languages.some(([name]) => name === language)"
                  :value="language"
                >
                  {{ language }} · 0
                </option>
                <option v-for="[name, count] in languages" :key="name" :value="name">
                  {{ name }} · {{ count }}
                </option>
              </select>
              <select
                v-if="report.items.length || category"
                id="trend-category"
                class="filter-select"
                aria-label="按技术分类筛选"
                :value="category"
                @change="selectCategory"
              >
                <option value="">全部分类</option>
                <option
                  v-for="item in categoryOptions"
                  :key="item.key"
                  :value="item.key"
                  :disabled="item.count === 0 && item.key !== category"
                >
                  {{ item.label }} · {{ item.count }}
                </option>
              </select>
            </div>
            <div class="quick-filters" role="group" aria-label="日刊快捷筛选">
              <button
                type="button"
                class="filter-pill"
                :class="{ active: onlyNew }"
                :aria-pressed="onlyNew"
                :disabled="!onlyNew && (!presenceSummary || newFaceCount === 0)"
                :title="freshToggleTitle"
                @click="toggleOnlyNew"
              >
                {{ presenceSummary || onlyNew ? `新面孔 ${newFaceCount}` : '新面孔' }}
              </button>
              <button
                type="button"
                class="filter-pill rising-toggle"
                :class="{ active: onlyRising }"
                :aria-pressed="onlyRising"
                :disabled="!onlyRising && risingStarCount === 0"
                :title="
                  onlyRising
                    ? undefined
                    : risingStarCount === 0
                      ? '本期暂无符合早期潜力仓标准的项目'
                      : '仅看小体量高爆发的早期潜力新星'
                "
                @click="toggleOnlyRising"
              >
                ✦ 潜力新星 {{ risingStarCount }}
              </button>
              <button
                v-if="hasFilter"
                type="button"
                class="filter-reset"
                @click="clearDailyFilters"
              >
                重置
              </button>
            </div>
          </div>
          <div class="columns">
            <span role="status">{{
              hasFilter
                ? `筛选后 ${entries.length} / ${report.items.length} 条 · 保留来源排名`
                : '排名 ／ 项目'
            }}</span
            ><span>本期新增星标</span>
          </div>
          <TrendProjectEntry
            v-for="item in entries"
            :key="item.fullName"
            :project="item"
            :href="entryHrefs.get(item.fullName) ?? ''"
            @open="openProject"
          />
          <p v-if="!entries.length" class="state">
            本期没有符合条件的项目。
            <RouterLink
              :to="directoryLocation(selectedDate, '', '', undefined, undefined, false, false)"
              >查看全部</RouterLink
            >
          </p>
          <details
            v-if="presenceSummary && presenceSummary.droppedItems.length"
            class="dropped-panel"
          >
            <summary>
              <span>昨日退榜速览</span>
              <span class="dropped-meta"
                >共 {{ presenceSummary.droppedItems.length }} 项 · 较
                {{ shortTrendDate(presenceSummary.previousDate) }}</span
              >
            </summary>
            <ul class="dropped-list">
              <li
                v-for="item in presenceSummary.droppedItems"
                :key="item.fullName"
                class="dropped-item"
              >
                <span class="dropped-rank" :aria-label="`上期排名 ${item.previousRank}`"
                  >#{{ String(item.previousRank).padStart(2, '0') }}</span
                >
                <a
                  class="dropped-repo"
                  :href="item.repoUrl"
                  target="_blank"
                  rel="noopener noreferrer"
                  >{{ item.fullName }}</a
                >
                <span class="dropped-tags">
                  <span
                    v-if="item.category"
                    class="dropped-cat"
                    :style="categoryPillStyle(item.category)"
                    >{{ categoryLabel(item.category) }}</span
                  >
                  <span v-if="item.primaryLanguage" class="dropped-lang">{{
                    item.primaryLanguage
                  }}</span>
                </span>
                <span class="dropped-stars">{{
                  item.previousStarsAdded === null
                    ? '—'
                    : '+' + trendNumber(item.previousStarsAdded)
                }}</span>
              </li>
            </ul>
          </details>
        </template>
      </template>
      <section v-else-if="report" ref="detailPanel" aria-label="当期项目详情">
        <template v-if="project">
          <RouterView
            :project="project"
            :report="report"
            :is-owner="owner"
            :resolve-history-href="
              (targetDate: string, targetName: string) =>
                router.resolve(detailLocation(targetName, targetDate)).href
            "
            @open-history-date="openHistoryDate"
            @request-block="openDetailBlockDialog"
          />
          <TrendSiblingNav
            v-if="neighbors"
            :previous="
              neighbors.previous
                ? {
                    project: neighbors.previous,
                    href: router.resolve(detailLocation(neighbors.previous.fullName)).href,
                  }
                : null
            "
            :next="
              neighbors.next
                ? {
                    project: neighbors.next,
                    href: router.resolve(detailLocation(neighbors.next.fullName)).href,
                  }
                : null
            "
            :position="neighbors.position"
            :total="neighbors.total"
            :scope="neighborScope"
            @open="openSibling"
          />
        </template>
        <div v-else class="state">
          <h1 tabindex="-1">该项目未收录在这期当前版本</h1>
          <p>可返回当期榜单查看已发布的项目。</p>
        </div>
      </section>
      <TrendRssDialog :open="rssDialogOpen" @close="closeRssDialog" />
      <ElDialog
        v-if="owner"
        v-model="blockDialogVisible"
        title="屏蔽此仓库？"
        width="min(440px, calc(100vw - 32px))"
        :close-on-click-modal="false"
      >
        <p v-if="blockTarget" class="block-dialog-copy">
          确认将 <strong>{{ blockTarget.fullName }}</strong> 加入屏蔽列表？屏蔽后将立即从全站日刊、周/月榜、开源资料库、风向与
          RSS 中隐藏，且未来重上榜自动跳过不产生 AI 费用。历史原件不会被删除，随时可在「星潮发布台 → 内容治理」一键恢复。
        </p>
        <label class="block-note-field">
          <span>备注（可选）</span>
          <input
            :value="blockNote"
            type="text"
            class="block-note-input"
            maxlength="200"
            placeholder="记录屏蔽原因，便于后续核对"
            autocomplete="off"
            @input="onBlockNoteInput"
          />
        </label>
        <p v-if="blockRepoError" class="block-error" role="alert">{{ blockRepoError }}</p>
        <template #footer>
          <div class="block-dialog-actions">
            <ElButton :disabled="blockingRepo" @click="blockDialogVisible = false">取消</ElButton>
            <ElButton type="danger" :loading="blockingRepo" @click="confirmDetailBlock">
              确认屏蔽
            </ElButton>
          </div>
        </template>
      </ElDialog>
    </div>
  </div>
</template>

<style scoped>
.reader {
  background: var(--st-surface);
  color: var(--st-ink);
  min-height: 65vh;
  padding: 24px 0 64px;
}
.block-dialog-copy {
  margin: 0;
  font-size: 14px;
  line-height: 1.65;
  color: var(--st-ink);
  overflow-wrap: anywhere;
}
.block-note-field {
  margin-top: 14px;
  display: flex;
  flex-direction: column;
  gap: 6px;
  font-size: 13px;
  font-weight: 600;
  color: var(--st-ink-deep);
}
.block-note-input {
  width: 100%;
  box-sizing: border-box;
  min-height: 38px;
  padding: 6px 10px;
  border: 1px solid var(--st-line-strong);
  border-radius: 8px;
  background: var(--st-card);
  color: var(--st-ink-deep);
  font-family: inherit;
  font-size: 14px;
}
.block-note-input:focus {
  outline: none;
  border-color: var(--st-accent);
  box-shadow: inset 0 0 0 1px var(--st-accent);
}
.block-error {
  margin: 10px 0 0;
  font-size: 13px;
  color: var(--st-bad-ink);
}
.block-dialog-actions {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
}
.sheet {
  width: min(1110px, calc(100% - 48px));
  margin: auto;
}
.cover {
  position: relative;
  isolation: isolate;
  display: flex;
  align-items: center;
  justify-content: space-between;
  width: 100%;
  min-height: clamp(108px, 14vw, 152px);
  padding: clamp(20px, 2.8vw, 32px) clamp(20px, 3.6vw, 40px);
  overflow: hidden;
  border-radius: 16px;
  border: 1px solid var(--st-line-strong);
  /* 晨雾弥散柔光：纯 CSS 多层过渡，暗色模式下自动切为深海夜读微光。 */
  background: var(--st-masthead-bg);
  box-shadow: inset 0 1px 0 rgba(255, 255, 255, 0.18);
}
.cover-main {
  position: relative;
  z-index: 1;
  display: flex;
  flex-direction: column;
  gap: 8px;
  min-width: 0;
}
.cover h1 {
  margin: 0;
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  gap: 4px 14px;
  color: var(--st-ink-deep);
  font:
    700 clamp(32px, 4.4vw, 52px)/1.08 'Songti SC',
    'STSong',
    'Noto Serif SC',
    Georgia,
    serif;
  letter-spacing: -0.015em;
}
.cover h1 em {
  color: var(--st-link);
  font:
    italic 400 clamp(17px, 2vw, 25px)/1 Georgia,
    serif;
  letter-spacing: 0.01em;
}
.cover-sub-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px 12px;
}
.cover-actions {
  display: inline-flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}
.cover-sub {
  margin: 0;
  color: var(--st-muted);
  font-size: 13px;
  font-weight: 500;
  letter-spacing: 0.02em;
  font-variant-numeric: tabular-nums;
}
.cover-action-link {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  min-height: 28px;
  padding: 0 11px;
  border: 1px solid var(--st-line-strong);
  border-radius: 999px;
  background: var(--st-card);
  color: var(--st-link);
  font-family: inherit;
  font-size: 12px;
  font-weight: 600;
  text-decoration: none;
  white-space: nowrap;
  cursor: pointer;
  transition:
    background-color 0.14s ease,
    border-color 0.14s ease;
}
.cover-action-link:hover {
  background: var(--st-card-hover);
  border-color: var(--st-accent);
}
.cover-action-link:active {
  border-color: var(--st-accent);
  background: var(--st-card-hover);
}
.cover-action-link:focus-visible {
  outline: none;
  border-color: var(--st-accent);
  box-shadow: inset 0 0 0 1px var(--st-accent);
}
.rss-icon {
  flex: none;
}
.cover-watermark {
  position: absolute;
  right: clamp(18px, 3.6vw, 40px);
  top: 50%;
  transform: translateY(-50%);
  z-index: 0;
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: 4px;
  pointer-events: none;
  user-select: none;
  font-variant-numeric: tabular-nums;
}
.cover-watermark-eyebrow {
  color: var(--st-ink-deep);
  opacity: 0.22;
  font:
    italic 500 clamp(10px, 1vw, 12px)/1 Georgia,
    serif;
  letter-spacing: 0.22em;
}
.cover-watermark-day {
  color: var(--st-ink-deep);
  opacity: 0.09;
  font:
    italic 400 clamp(48px, 7.2vw, 88px)/0.86 Georgia,
    'Times New Roman',
    serif;
  letter-spacing: -0.03em;
}
.utility,
.columns {
  display: flex;
  align-items: center;
}
/* 方案 A 一级底线栏目栏：极简无大外框，右侧仅承载时间坐标，彻底消除导航拥挤与掉行。 */
.nav-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 10px 16px;
  min-height: 58px;
  margin-top: 10px;
  padding-bottom: 0;
  border-bottom: 1px solid var(--st-line);
}
.nav-tabs {
  display: flex;
  align-items: stretch;
  gap: 4px;
}
.nav-tab {
  position: relative;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-height: 46px;
  padding: 0 14px;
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
.nav-tab:hover {
  color: var(--st-ink-deep);
  background: var(--st-card-soft);
}
.nav-tab:active {
  background: var(--st-card-hover);
}
.nav-tab.active {
  color: var(--st-ink-deep);
  font-weight: 700;
}
.nav-tab.active::after {
  content: '';
  position: absolute;
  left: 10px;
  right: 10px;
  bottom: -1px;
  height: 2.5px;
  border-radius: 999px;
  background: var(--st-accent);
}
.nav-tab:focus-visible {
  outline: none;
  box-shadow: inset 0 0 0 1.5px var(--st-accent);
}
.nav-date {
  padding: 6px 0;
}
/* 复刻趋势风向 .window-cycle-switch 32px 胶囊，直接融入 section-head 消灭多余子导航行。 */
.board-cycle-switch {
  display: inline-flex;
  align-items: center;
  padding: 3px;
  border-radius: 10px;
  border: 1px solid var(--st-line-strong);
  background: var(--st-card-soft);
  gap: 4px;
  flex-shrink: 0;
}
.board-cycle-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  height: 30px;
  padding: 0 11px;
  border: 1px solid transparent;
  border-radius: 7px;
  background: transparent;
  color: var(--st-muted);
  font-family: inherit;
  font-size: 12.5px;
  font-weight: 600;
  white-space: nowrap;
  cursor: pointer;
  transition:
    background-color 0.16s ease,
    border-color 0.16s ease,
    color 0.16s ease;
}
.board-cycle-btn:hover {
  background: var(--st-card-hover);
  color: var(--st-ink);
}
.board-cycle-btn:active {
  border-color: var(--st-accent);
}
.board-cycle-btn.active {
  background: var(--st-card);
  border-color: var(--st-line-strong);
  color: var(--st-ink-deep);
  font-weight: 700;
}
.board-cycle-btn:focus-visible {
  outline: none;
  border-color: var(--st-accent);
  box-shadow: inset 0 0 0 1px var(--st-accent);
}
.state-cycle-row {
  margin-bottom: 16px;
}
/* 方案 A 列表内置轻筛选条：控件收轻至 34px，未激活素净克制，激活时点亮语义色。 */
.daily-filter-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px 10px;
  margin: 12px 0 8px;
}
.daily-selects {
  display: inline-flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}
.filter-select {
  min-height: 34px;
  min-width: 0;
  max-width: 100%;
  padding: 4px 10px;
  border: 1px solid var(--st-line-strong);
  border-radius: 9px;
  background-color: var(--st-card);
  color: var(--st-ink);
  color-scheme: light dark;
  font-family: inherit;
  font-size: 12.5px;
  font-weight: 550;
  cursor: pointer;
  transition:
    background-color 0.14s ease,
    border-color 0.14s ease;
}
.filter-select:hover {
  background-color: var(--st-card-hover);
}
.filter-select:focus-visible {
  outline: none;
  border-color: var(--st-accent);
  box-shadow: inset 0 0 0 1px var(--st-accent);
}
.quick-filters {
  display: inline-flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}
.filter-pill {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  min-height: 34px;
  padding: 0 12px;
  border: 1px solid var(--st-line-strong);
  border-radius: 999px;
  background: transparent;
  color: var(--st-ink);
  font-family: inherit;
  font-size: 12.5px;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
  flex: none;
  cursor: pointer;
  transition:
    background-color 0.14s ease,
    border-color 0.14s ease,
    color 0.14s ease;
}
.filter-pill:hover:not(:disabled) {
  background: var(--st-card-hover);
}
.filter-pill:active:not(:disabled) {
  border-color: var(--st-accent);
}
/* 显式覆写激活悬停态，避免 :hover:not(:disabled) 的更高特异性冲掉选中底色造成低对比度。 */
.filter-pill.active,
.filter-pill.active:hover:not(:disabled) {
  background: var(--st-accent-solid);
  border-color: var(--st-accent-solid);
  color: var(--st-on-accent);
}
.filter-pill.active:hover:not(:disabled) {
  background: var(--st-accent-solid-hover);
  border-color: var(--st-accent-solid-hover);
}
.filter-pill.rising-toggle.active,
.filter-pill.rising-toggle.active:hover:not(:disabled) {
  background: var(--st-warn-bg);
  border-color: var(--st-warn-ink);
  color: var(--st-warn-ink);
}
.filter-pill:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}
.filter-pill:focus-visible {
  outline: none;
  border-color: var(--st-accent);
  box-shadow: inset 0 0 0 1px var(--st-accent);
}
.filter-reset {
  min-height: 32px;
  padding: 0 8px;
  border: 1px solid transparent;
  border-radius: 8px;
  background: transparent;
  color: var(--st-link);
  font-family: inherit;
  font-size: 12.5px;
  font-weight: 600;
  white-space: nowrap;
  cursor: pointer;
}
.filter-reset:hover {
  background: var(--st-card-hover);
}
.filter-reset:focus-visible {
  outline: none;
  border-color: var(--st-accent);
}
.utility {
  width: fit-content;
  gap: 5px;
  min-height: 44px;
  color: var(--st-link);
  font-size: 13px;
  font-weight: 650;
}
.utility:hover,
.state a {
  text-decoration: underline;
  text-underline-offset: 4px;
}
.columns {
  justify-content: space-between;
  gap: 14px;
}
.section-head {
  display: grid;
  grid-template-columns: 1fr auto;
  align-items: center;
  column-gap: 12px;
  margin: 22px 0 9px;
}
.head-title {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px 10px;
  min-width: 0;
}
.section-head h2 {
  margin: 0;
  font-size: 25px;
  letter-spacing: -0.04em;
}
/* 与七日风向状态标签保持同一报刊语汇，同行展示缺稿或同榜状态以消除切日时的纵向版面跳动。 */
.status-tag {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: 12px;
  font-weight: 600;
  line-height: 1.4;
  padding: 3px 10px;
  border: 1px solid transparent;
  border-radius: 999px;
  background: var(--st-warn-bg);
  color: var(--st-warn-ink);
  white-space: nowrap;
}
.status-tag--unchanged,
.status-tag--unchanged-static,
.status-tag--stale {
  background: var(--st-card-soft);
  border-color: var(--st-line-strong);
  color: var(--st-muted);
}
.status-tag--unchanged {
  min-height: 28px;
  cursor: pointer;
  font-family: inherit;
  transition: background-color 0.14s ease, border-color 0.14s ease, color 0.14s ease;
}
.status-tag--unchanged .jump-action {
  color: var(--st-link);
}
.status-tag--unchanged .jump-label-short {
  display: none;
}
.status-tag--unchanged:hover {
  background: var(--st-card-hover);
}
.status-tag--unchanged:active {
  border-color: var(--st-accent);
}
.status-tag--unchanged:focus-visible {
  outline: none;
  border-color: var(--st-accent);
  box-shadow: inset 0 0 0 1px var(--st-accent);
}
.meta,
.columns {
  font-size: 12px;
  color: var(--st-muted);
}
.meta {
  grid-column: 1 / -1;
  display: flex;
  flex-wrap: wrap;
  gap: 3px 14px;
  margin: 0;
  font-variant-numeric: tabular-nums;
}
.meta time {
  font-weight: 650;
}
.section-head > .utility {
  grid-area: 1 / 2;
}
.columns {
  border-bottom: 1px solid var(--st-line-strong);
  padding: 8px 0;
  font-weight: 650;
}
.state {
  padding: 28px 0;
}
.state h1 {
  font-size: 24px;
}
.dropped-panel {
  margin-top: 24px;
  border: 1px solid var(--st-line);
  border-radius: 12px;
  background: var(--st-card-soft);
}
.dropped-panel summary {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 6px 12px;
  min-height: 44px;
  padding: 10px 16px;
  cursor: pointer;
  color: var(--st-ink);
  font-size: 14px;
  font-weight: 650;
  list-style: none;
  border-radius: 11px;
}
.dropped-panel summary::-webkit-details-marker {
  display: none;
}
.dropped-panel summary:hover {
  background: var(--st-card-hover);
}
.dropped-panel summary:focus-visible {
  outline: none;
  box-shadow: inset 0 0 0 2px var(--st-accent);
}
.dropped-meta {
  font-size: 12px;
  font-weight: 500;
  color: var(--st-muted);
  font-variant-numeric: tabular-nums;
}
.dropped-list {
  list-style: none;
  margin: 0;
  padding: 0 16px 12px;
  border-top: 1px solid var(--st-line);
}
.dropped-item {
  display: grid;
  grid-template-columns: 38px minmax(0, 1fr) auto auto;
  align-items: center;
  gap: 8px 12px;
  padding: 9px 0;
  border-bottom: 1px dashed var(--st-line);
  font-size: 13px;
}
.dropped-item:last-child {
  border-bottom: none;
}
.dropped-rank {
  color: var(--st-muted);
  font-variant-numeric: tabular-nums;
  font-weight: 600;
}
.dropped-repo {
  color: var(--st-link);
  font-weight: 600;
  overflow-wrap: anywhere;
}
.dropped-repo:hover,
.dropped-repo:focus-visible {
  text-decoration: underline;
  text-underline-offset: 3px;
}
.dropped-tags {
  display: inline-flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
}
.dropped-lang {
  font-size: 12px;
  color: var(--st-muted);
}
.dropped-cat {
  font-size: 11px;
  font-weight: 600;
  padding: 1px 8px;
  border-radius: 999px;
}
.dropped-stars {
  font-size: 12px;
  color: var(--st-star-ink);
  font-variant-numeric: tabular-nums;
  font-weight: 600;
}
@media (max-width: 640px) {
  .cover {
    min-height: 98px;
    padding: 18px 18px;
    border-radius: 14px;
  }
  .cover-main {
    gap: 6px;
  }
  .cover h1 {
    gap: 2px 10px;
  }
  .cover-sub {
    font-size: 12px;
  }
  .cover-action-link {
    min-height: 32px;
    padding: 0 12px;
  }
  .cover-watermark {
    right: 14px;
    top: 14px;
    bottom: auto;
    transform: none;
    gap: 2px;
  }
  .cover-watermark-day {
    font-size: clamp(34px, 10.5vw, 46px);
    opacity: 0.07;
  }
}
@media (max-width: 620px) {
  .reader {
    padding-top: 12px;
  }
  .sheet {
    width: calc(100% - 28px);
  }
  .nav-bar {
    flex-direction: column;
    align-items: stretch;
    gap: 0;
    min-height: 0;
  }
  .nav-tabs {
    width: 100%;
    border-bottom: 1px solid var(--st-line);
  }
  .nav-tab {
    flex: 1 1 0;
    padding: 0 6px;
    font-size: 13.5px;
    min-height: 44px;
  }
  .nav-date {
    padding: 10px 0;
  }
  .daily-filter-bar {
    flex-direction: column;
    align-items: stretch;
    gap: 8px;
  }
  .daily-selects {
    display: grid;
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: 8px;
    width: 100%;
  }
  .filter-select {
    width: 100%;
    min-height: 38px;
  }
  .quick-filters {
    width: 100%;
  }
  .filter-pill {
    min-height: 36px;
    padding: 0 11px;
    font-size: 12px;
  }
  .section-head {
    margin-top: 16px;
  }
  .head-title {
    gap: 6px 8px;
  }
  .board-cycle-switch {
    max-width: 100%;
  }
  .board-cycle-btn {
    padding: 0 9px;
    font-size: 12px;
  }
  .status-tag--unchanged {
    font-size: 11px;
    padding: 2px 8px;
  }
  .status-tag--unchanged .jump-label-full {
    display: none;
  }
  .status-tag--unchanged .jump-label-short {
    display: inline;
  }
  .dropped-item {
    grid-template-columns: 34px minmax(0, 1fr) auto;
    align-items: start;
  }
  .dropped-stars {
    grid-column: 3;
    grid-row: 1;
    justify-self: end;
    white-space: nowrap;
  }
  .dropped-tags {
    grid-column: 2 / -1;
    grid-row: 2;
  }
}
</style>
