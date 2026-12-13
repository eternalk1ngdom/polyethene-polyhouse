const dateFormatter = new Intl.DateTimeFormat('zh-CN', {
  timeZone: 'Asia/Shanghai',
  month: 'long',
  day: 'numeric',
  hour: '2-digit',
  minute: '2-digit',
  hourCycle: 'h23',
})
const numberFormatter = new Intl.NumberFormat('zh-CN')

/** 发布、采集和解读统一按北京时区显示，避免跨时区读者误解期号。 */
export function trendTime(instant: string): string {
  return dateFormatter.format(new Date(instant))
}

/** 缺失和实际为零的来源数据采用不同文案。 */
export function trendNumber(value: number | null): string {
  return value === null ? '未知' : numberFormatter.format(value)
}

/** 为「早期潜力仓 / 潜力新星」微胶囊生成通俗易懂的悬停与读屏说明。 */
export function risingStarDetail(totalStars: number | null, starsAdded: number | null): string {
  if (totalStars === null || starsAdded === null) {
    return '早期潜力新星：小体量高爆发项目'
  }
  const rateText =
    totalStars > 0 ? ` · 单日增速 ${Math.round((starsAdded / totalStars) * 100)}%` : ''
  return `早期潜力新星：总星 ${numberFormatter.format(totalStars)} · 本期 +${numberFormatter.format(starsAdded)}${rateText}`
}

const insightLabels: Record<string, string> = {
  ANALYZED: '本期解读',
  REUSED: '复用已有解读',
  STALE: '沿用旧解读',
  NOT_REQUIRED: '该项目无需解读',
  NOT_ANALYZED: '本期暂无解读',
  BUDGET_LIMIT: '本期解读受预算限制',
  PENDING: '解读结果待核对',
  INVALID_OUTPUT: '本次生成的解读未通过校验',
  BUSY: '本次生成通道正忙',
  MATERIAL_UNAVAILABLE: '本次缺少可用于解读的仓库资料',
  RECHECK: '本次分析时仓库记录已有更新',
  REPLAY: '本次请求已处理',
}

/** 只有任务明确记录未启用生成时，才把未分析解释为基础采集。 */
export function insightReasonLabel(reason: string): string {
  return reason === 'NOT_ANALYZED' ? '本次仅采集资料' : insightLabel(reason)
}

/** 当期日报页头解读完整度提示标签。 */
export interface TrendInsightStatusTag {
  /** 视觉语气：缺稿用警告色，仅沿用旧版用柔和中性色。 */
  tone: 'missing' | 'stale'
  /** 胶囊短文案。 */
  label: string
  /** 悬停详细说明。 */
  title: string
}

/**
 * 按本期项目实际解读状态推导页头提示胶囊：
 * 仅在真有项目缺解读时提示「部分解读暂缺」；若全员都有解读、仅部分沿用旧版（STALE），
 * 则改示中性提示「部分沿用旧解读」，避免读者看到全员有解读却挂着「暂缺」产生误会。
 */
export function reportInsightStatusTag(report: {
  insightComplete: boolean
  items: readonly { insight: unknown; insightStatus: string }[]
}): TrendInsightStatusTag | null {
  if (report.insightComplete) return null
  let missingCount = 0
  let staleCount = 0
  for (const item of report.items) {
    if (item.insightStatus === 'NOT_REQUIRED') continue
    if (item.insight === null || item.insight === undefined) {
      missingCount += 1
    } else if (item.insightStatus === 'STALE') {
      staleCount += 1
    }
  }
  if (missingCount > 0) {
    return {
      tone: 'missing',
      label: '部分解读暂缺',
      title:
        staleCount > 0
          ? `本期有 ${missingCount} 项暂缺 AI 解读、${staleCount} 项沿用旧版解读，榜单资料仍可阅读。`
          : `本期有 ${missingCount} 项暂缺 AI 解读，榜单资料仍可阅读。`,
    }
  }
  if (staleCount > 0) {
    return {
      tone: 'stale',
      label: '部分沿用旧解读',
      title: `本期全部项目均有 AI 解读，其中 ${staleCount} 项沿用旧版解读（最新资料未重新生成）。`,
    }
  }
  return {
    tone: 'missing',
    label: '部分解读暂缺',
    title: '部分解读暂缺或沿用旧版，榜单资料仍可阅读。',
  }
}

/** 新增后台状态时仍给读者有意义的提示，不直接展示内部状态码。 */
export function insightLabel(state: string): string {
  return Object.hasOwn(insightLabels, state) ? insightLabels[state]! : '本期解读暂不可用'
}

/** 将解读正文按换行拆分为纯文本段落，兼顾旧单段稿与新多段稿的阅读层次。 */
export function trendParagraphs(value: string): string[] {
  const parts = value
    .split(/\r?\n+/)
    .map((part) => part.trim())
    .filter((part) => part.length > 0)
  return parts.length ? parts : [value]
}

const categoryLabels: Record<string, string> = {
  AI_AGENT: 'AI 智能体',
  AI_INFRA: 'AI 基础设施',
  FRONTEND: '前端开发',
  BACKEND: '后端服务',
  DEVTOOLS: '开发工具',
  DESKTOP: '桌面应用',
  GRAPHICS: '图形与视觉',
  OTHER: '其他方向',
}

/** 分类固定语义配色：贯穿 7 日堆叠总览条、分类卡、多日连榜、日榜与项目详情。 */
export interface TrendCategoryTone {
  /** 占比进度条与图例圆点主色。 */
  accent: string
  /** 分类胶囊柔和浅底色。 */
  bg: string
  /** 分类胶囊深色文字（与浅底满足 WCAG AA 对比度）。 */
  ink: string
}

const categoryTones: Record<string, TrendCategoryTone> = {
  DEVTOOLS: { accent: '#1e5575', bg: '#e8f1f6', ink: '#16435e' },
  AI_AGENT: { accent: '#257e8c', bg: '#e5f3f5', ink: '#175762' },
  AI_INFRA: { accent: '#c98a2b', bg: '#fbf2de', ink: '#7d5312' },
  FRONTEND: { accent: '#74589c', bg: '#f1ebf8', ink: '#513874' },
  BACKEND: { accent: '#3d5a99', bg: '#ebf0fa', ink: '#2b4273' },
  DESKTOP: { accent: '#c26551', bg: '#faedea', ink: '#843d2e' },
  GRAPHICS: { accent: '#2e7d62', bg: '#e7f4ef', ink: '#1f5c47' },
  OTHER: { accent: '#738896', bg: '#eef2f5', ink: '#495d6b' },
}

/** 返回固定八大类对应的柔和语义色；未知或空分类安全回退到海雾灰。 */
export function categoryTone(category: string | null | undefined): TrendCategoryTone {
  if (!category) return categoryTones.OTHER!
  return Object.hasOwn(categoryTones, category) ? categoryTones[category]! : categoryTones.OTHER!
}

const categoryVarSlugs: Record<string, string> = {
  DEVTOOLS: 'devtools',
  AI_AGENT: 'ai-agent',
  AI_INFRA: 'ai-infra',
  FRONTEND: 'frontend',
  BACKEND: 'backend',
  DESKTOP: 'desktop',
  GRAPHICS: 'graphics',
  OTHER: 'other',
}

/** 返回随深浅色主题切换的分类胶囊样式变量，同时保留浅色默认值兼容。 */
export function categoryPillStyle(category: string | null | undefined): {
  backgroundColor: string
  color: string
} {
  const tone = categoryTone(category)
  const slug =
    category && Object.hasOwn(categoryVarSlugs, category) ? categoryVarSlugs[category]! : 'other'
  return {
    backgroundColor: `var(--st-cat-${slug}-bg, ${tone.bg})`,
    color: `var(--st-cat-${slug}-ink, ${tone.ink})`,
  }
}

/** 返回随深浅色主题切换的分类主色变量，供堆叠总览条、圆点与分类进度条复用。 */
export function categoryAccentColor(category: string | null | undefined): string {
  const tone = categoryTone(category)
  const slug =
    category && Object.hasOwn(categoryVarSlugs, category) ? categoryVarSlugs[category]! : 'other'
  return `var(--st-cat-${slug}-accent, ${tone.accent})`
}

/** 将后端固定八大类枚举转为通俗中文标签，未知代号安全回退而不暴露内部字段。 */
export function categoryLabel(category: string | null): string {
  if (!category) return '未分类'
  return Object.hasOwn(categoryLabels, category) ? categoryLabels[category]! : '其他方向'
}

/** 后端固定八大类的展示顺序；日榜筛选按此顺序列出，避免选项随每期数据跳动。 */
export const trendCategoryKeys = [
  'AI_AGENT',
  'AI_INFRA',
  'FRONTEND',
  'BACKEND',
  'DEVTOOLS',
  'DESKTOP',
  'GRAPHICS',
  'OTHER',
] as const
/** 无解读的项目没有分类，用独立筛选值表示，避免与“其他方向”混在一起。 */
export const UNCATEGORIZED = 'NONE'
/** 网址 `cat` 参数允许的全部取值。 */
export type TrendCategoryFilter = (typeof trendCategoryKeys)[number] | typeof UNCATEGORIZED

/** 网址参数只接受白名单值，手改或过期链接按“全部分类”处理。 */
export function isTrendCategoryFilter(value: unknown): value is TrendCategoryFilter {
  return (
    value === UNCATEGORIZED ||
    (typeof value === 'string' && (trendCategoryKeys as readonly string[]).includes(value))
  )
}

/** 把条目的解读分类归入筛选值：缺失为未分类，后端新增的未知代号与标签一致归入其他方向。 */
export function projectCategory(category: string | null | undefined): TrendCategoryFilter {
  if (!category) return UNCATEGORIZED
  return isTrendCategoryFilter(category) ? category : 'OTHER'
}

/** 统计一期内各分类条数；所有分类都有键，便于把 0 条的选项保留并禁用。 */
export function categoryCounts(
  categories: readonly (string | null | undefined)[],
): Map<TrendCategoryFilter, number> {
  const counts = new Map<TrendCategoryFilter, number>()
  for (const key of trendCategoryKeys) counts.set(key, 0)
  counts.set(UNCATEGORIZED, 0)
  for (const category of categories) {
    const key = projectCategory(category)
    counts.set(key, (counts.get(key) ?? 0) + 1)
  }
  return counts
}

/** 连续阅读时当前篇的前后位置；`filtered` 表示是否沿用了列表筛选顺序。 */
export interface TrendNeighbors<T> {
  /** 排在当前篇之前的一篇，首篇为 null。 */
  previous: T | null
  /** 排在当前篇之后的一篇，末篇为 null。 */
  next: T | null
  /** 当前篇在序列中的序号，从 1 开始。 */
  position: number
  /** 序列总篇数。 */
  total: number
  /** 当前篇不在筛选结果中时退回整期顺序，此时为 false。 */
  filtered: boolean
}

/**
 * 按读者看到的列表顺序找前后篇。仓库名按不区分大小写比较，与详情页查找规则一致；
 * 手改网址导致当前篇不在筛选结果中时，退回整期顺序，仍能继续阅读。
 */
export function siblingProjects<T extends { fullName: string }>(
  filteredItems: readonly T[],
  allItems: readonly T[],
  fullName: string,
): TrendNeighbors<T> | null {
  const target = fullName.toLowerCase()
  const find = (list: readonly T[]) =>
    list.findIndex((item) => item.fullName.toLowerCase() === target)
  let list = filteredItems
  let index = find(list)
  // 筛选后条数与整期相同等同于未筛选，说明文字不必提示筛选条件。
  const filtered = index >= 0 && filteredItems.length < allItems.length
  if (index < 0) {
    list = allItems
    index = find(list)
  }
  if (index < 0) return null
  return {
    previous: list[index - 1] ?? null,
    next: list[index + 1] ?? null,
    position: index + 1,
    total: list.length,
    filtered,
  }
}

/** 将 0～1 比例格式化为整数百分比；分母为空时显式返回横线而非 0%。 */
export function trendPercent(value: number | null): string {
  if (value === null) return '—'
  return `${Math.round(value * 100)}%`
}

/** 将占比变化格式化为带符号百分点；仅在存在有效对比基准时使用。 */
export function trendDeltaPercent(value: number | null): string {
  if (value === null) return '—'
  const points = Math.round(value * 100)
  if (points === 0) return '持平'
  return points > 0 ? `+${points} 个百分点` : `${points} 个百分点`
}

/** 风向分类占比涨跌通俗标签与悬停严谨口径说明。 */
export interface TrendDeltaBadge {
  /** 视觉语义方向：升温/回落/持平。 */
  tone: 'up' | 'down' | 'flat'
  /** 方向箭头，持平时为空字符串。 */
  arrow: '↑' | '↓' | ''
  /** 屏幕通俗短标签（如「升温 +6%」「回落 -6%」「热度持平」）。 */
  label: string
  /** 悬停 title 保留严谨百分点统计口径说明。 */
  detail: string
}

/** 将占比变化转换为通俗短标签，同时在 detail 中保留严谨百分点口径。 */
export function trendDeltaBadge(value: number | null): TrendDeltaBadge | null {
  if (value === null) return null
  const points = Math.round(value * 100)
  if (points > 0) {
    return {
      tone: 'up',
      arrow: '↑',
      label: `升温 +${points}%`,
      detail: `较前序窗口占比变化 +${points} 个百分点`,
    }
  }
  if (points < 0) {
    return {
      tone: 'down',
      arrow: '↓',
      label: `回落 ${points}%`,
      detail: `较前序窗口占比变化 ${points} 个百分点`,
    }
  }
  return {
    tone: 'flat',
    arrow: '',
    label: '热度持平',
    detail: '较前序窗口占比持平（0 个百分点）',
  }
}

/** 将分类周环比占比差值转换为通俗短标签，悬停保留上期有效窗区间与严谨百分点口径。 */
export function trendWowDeltaBadge(
  value: number | null,
  prevRangeHint?: string,
): TrendDeltaBadge | null {
  if (value === null) return null
  const points = Math.round(value * 100)
  const scopePrefix = prevRangeHint ? `较上期有效窗（${prevRangeHint}）` : '较上期有效窗'
  if (points > 0) {
    return {
      tone: 'up',
      arrow: '↑',
      label: `较上期 +${points}%`,
      detail: `${scopePrefix}占比变化 +${points} 个百分点`,
    }
  }
  if (points < 0) {
    return {
      tone: 'down',
      arrow: '↓',
      label: `较上期 ${points}%`,
      detail: `${scopePrefix}占比变化 ${points} 个百分点`,
    }
  }
  return {
    tone: 'flat',
    arrow: '',
    label: '较上期持平',
    detail: `${scopePrefix}占比持平（0 个百分点）`,
  }
}

/** 将去重仓库总数周环比增减转换为温和 KPI 徽标，悬停展示上期基准数量与对比区间。 */
export function trendWowCountBadge(
  delta: number,
  deltaRate: number | null,
  previousCount: number,
  prevRangeHint?: string,
): TrendDeltaBadge {
  const scopePrefix = prevRangeHint ? `上期有效窗（${prevRangeHint}）` : '上期有效窗'
  const pct = deltaRate !== null ? Math.round(deltaRate * 100) : null
  if (delta > 0) {
    return {
      tone: 'up',
      arrow: '↑',
      label: pct !== null && pct !== 0 ? `较上期 +${pct}%` : `较上期 +${delta}`,
      detail: `${scopePrefix}去重 ${previousCount} 个仓库，本期增加 ${delta} 个`,
    }
  }
  if (delta < 0) {
    return {
      tone: 'down',
      arrow: '↓',
      label: pct !== null && pct !== 0 ? `较上期 ${pct}%` : `较上期 ${delta}`,
      detail: `${scopePrefix}去重 ${previousCount} 个仓库，本期减少 ${Math.abs(delta)} 个`,
    }
  }
  return {
    tone: 'flat',
    arrow: '',
    label: '较上期持平',
    detail: `${scopePrefix}去重 ${previousCount} 个仓库，本期数量持平`,
  }
}

/** 中位数可能因偶数样本出现 .5，整数保留千分位，小数保留一位；缺失不显示为 0。 */
export function trendMedianNumber(value: number | null): string {
  if (value === null) return '未知'
  if (Number.isInteger(value)) return numberFormatter.format(value)
  return numberFormatter.format(Math.floor(value)) + '.5'
}

/** 将 YYYY-MM-DD 北京期号简写为 MM-DD，直接截取避免跨时区偏移。 */
export function shortTrendDate(isoDate: string): string {
  return /^\d{4}-\d{2}-\d{2}$/.test(isoDate) ? isoDate.slice(5) : isoDate
}

/** 星潮页头日期水印结构。 */
export interface TrendHeaderWatermark {
  /** 右侧水印上方极淡眉标（纯年份，如 2026）。 */
  eyebrow: string
  /** 右侧大号斜体月日数字（MM.DD）。 */
  dayMark: string
}

/** 星潮页头纯前端元数据展示模型。 */
export interface TrendHeaderMeta {
  /** 左侧克制副文（适配开源日刊与七日风向两视图及实时期号/区间）。 */
  subtitle: string
  /** 右侧极淡大号斜体日期水印；尚无有效日期时为 null。 */
  watermark: TrendHeaderWatermark | null
}

/**
 * 推导星潮阅读页纯前端页头的副文与右侧斜体日期水印。
 * 仅解析标准 YYYY-MM-DD 文本，避免受浏览器本地时区偏移。
 */
export function buildTrendHeaderMeta(options: {
  isWindowView: boolean
  date: string
  windowStart?: string | null
  windowEnd?: string | null
  windowDays?: 7 | 30
}): TrendHeaderMeta {
  const isoMatch = /^(\d{4})-(\d{2})-(\d{2})$/.exec(options.date)
  const watermark: TrendHeaderWatermark | null = isoMatch
    ? {
        eyebrow: isoMatch[1]!,
        dayMark: `${isoMatch[2]}.${isoMatch[3]}`,
      }
    : null

  if (options.isWindowView) {
    const label = options.windowDays === 30 ? '近 30 日风向' : '七日风向'
    const start = options.windowStart ?? ''
    const end = options.windowEnd ?? ''
    if (/^\d{4}-\d{2}-\d{2}$/.test(start) && /^\d{4}-\d{2}-\d{2}$/.test(end)) {
      const sameYear = start.slice(0, 4) === end.slice(0, 4)
      const rangeText = sameYear ? `${start} — ${shortTrendDate(end)}` : `${start} — ${end}`
      return { subtitle: `${label} · ${rangeText}`, watermark }
    }
    return { subtitle: label, watermark }
  }

  return {
    subtitle: isoMatch ? `开源日刊 · ${options.date}` : '开源日刊',
    watermark,
  }
}

/** 榜上异动身份徽标展示模型。 */
export interface TrendPresenceBadge {
  label: string
  tone: 'new-top' | 'new' | 'returning' | 'streak'
  rankRise: string | null
}

/** 判断项目是否属于当期突发新面孔（含普通新上榜与空降前 5）。 */
export function isNewFacePresence(
  presence: { status: string } | null | undefined,
): boolean {
  return presence?.status === 'NEW' || presence?.status === 'NEW_TOP'
}

/**
 * 将后端榜上异动信号映射为通俗中文徽标；无基线或连榜不足 2 天时返回 null，避免视觉噪音。
 */
export function presenceBadge(
  presence: { status: string; streakDays: number; rankDelta: number | null } | null | undefined,
): TrendPresenceBadge | null {
  if (!presence) return null
  if (presence.status === 'NEW_TOP') {
    return { label: '空降前 5', tone: 'new-top', rankRise: null }
  }
  if (presence.status === 'NEW') {
    return { label: '新上榜', tone: 'new', rankRise: null }
  }
  if (presence.status === 'RETURNING') {
    return { label: '重回榜单', tone: 'returning', rankRise: null }
  }
  if (presence.status === 'STREAK' && presence.streakDays >= 2) {
    const rankRise =
      presence.rankDelta !== null && presence.rankDelta >= 3 ? `↑${presence.rankDelta}` : null
    // 前 7 日全勤加上今日算出 8 天时统一写「连榜 7+ 天」，避免与近 7 日观察窗口认知冲突。
    const label = presence.streakDays > 7 ? '连榜 7+ 天' : `连榜 ${presence.streakDays} 天`
    return { label, tone: 'streak', rankRise }
  }
  return null
}
