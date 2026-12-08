/**
 * 单项目站内上榜名次轨迹纯 TS 几何计算内核（零 DOM/Vue/UI 依赖）。
 * 负责将历史有效上榜序列映射为响应式 SVG viewBox 坐标、折线路径与无障碍读屏摘要。
 */

export interface TrajectoryInputPoint {
  periodDate: string
  rankNum: number
  starsAdded: number | null
  boardStatus: 'UPDATED' | 'UNCHANGED'
  duplicateOfDate: string | null
}

export interface TrajectoryPlotPoint {
  date: string
  shortDate: string
  rankNum: number
  starsAdded: number | null
  x: number
  y: number
  isCurrent: boolean
  isBest: boolean
}

export interface TrajectoryChartData {
  width: number
  height: number
  /** 纵轴底部刻度（10 / 15 / 25 自适应，顶部恒为第 1 名）。 */
  maxRank: number
  /** 顶部 #1 参考线纵坐标。 */
  topY: number
  /** 底部 maxRank 参考线纵坐标。 */
  bottomY: number
  /** 左侧刻度区右边界横坐标。 */
  plotLeft: number
  /** 右侧绘图区边界横坐标。 */
  plotRight: number
  /** SVG <polyline points="..."> 坐标串。 */
  polylinePoints: string
  /** SVG 折线下淡色渐变填充路径。 */
  areaPath: string
  /** 按日期升序排列的全部绘图节点。 */
  points: TrajectoryPlotPoint[]
  firstLabel: string
  lastLabel: string
  ariaLabel: string
}

function round1(value: number): number {
  return Math.round(value * 10) / 10
}

function shortDate(iso: string): string {
  return iso.length >= 10 ? iso.slice(5, 10) : iso
}

function pickMaxRank(worstRank: number): number {
  if (worstRank <= 10) return 10
  if (worstRank <= 15) return 15
  return 25
}

/**
 * 构建响应式名次轨迹折线几何数据；有效上榜点不足 2 个时返回 null，避免绘制孤零零的空折线。
 * @param appearances 按日期升序排列的历史上榜节点
 * @param currentDate 当前详情页正在阅读的期号（YYYY-MM-DD）
 * @param width SVG viewBox 逻辑宽度（默认 260）
 * @param height SVG viewBox 逻辑高度（默认 108）
 */
export function buildRankTrajectory(
  appearances: readonly TrajectoryInputPoint[],
  currentDate: string,
  width = 260,
  height = 108,
): TrajectoryChartData | null {
  if (!appearances.length) return null

  const currentRaw = appearances.find((item) => item.periodDate === currentDate)
  const effectiveCurrentDate =
    currentRaw && currentRaw.boardStatus === 'UNCHANGED' && currentRaw.duplicateOfDate
      ? currentRaw.duplicateOfDate
      : currentDate

  const updatedOnly = appearances.filter((item) => item.boardStatus === 'UPDATED')
  const source = updatedOnly.length > 0 ? updatedOnly : [...appearances]
  if (source.length < 2) return null

  const sorted = [...source].sort((a, b) => a.periodDate.localeCompare(b.periodDate))
  let bestRank = sorted[0]!.rankNum
  let worstRank = sorted[0]!.rankNum
  for (const item of sorted) {
    if (item.rankNum < bestRank) bestRank = item.rankNum
    if (item.rankNum > worstRank) worstRank = item.rankNum
  }

  const maxRank = pickMaxRank(worstRank)
  const plotLeft = 28
  const plotRight = width - 14
  const topY = 14
  const bottomY = height - 24
  const spanX = Math.max(1, plotRight - plotLeft)
  const spanY = Math.max(1, bottomY - topY)
  const rankRange = Math.max(1, maxRank - 1)

  const points: TrajectoryPlotPoint[] = sorted.map((item, idx) => {
    const ratioX = sorted.length === 1 ? 0.5 : idx / (sorted.length - 1)
    const clampedRank = Math.max(1, Math.min(maxRank, item.rankNum))
    const ratioY = (clampedRank - 1) / rankRange
    return {
      date: item.periodDate,
      shortDate: shortDate(item.periodDate),
      rankNum: item.rankNum,
      starsAdded: item.starsAdded,
      x: round1(plotLeft + ratioX * spanX),
      y: round1(topY + ratioY * spanY),
      isCurrent: item.periodDate === effectiveCurrentDate,
      isBest: item.rankNum === bestRank,
    }
  })

  const polylinePoints = points.map((p) => `${p.x},${p.y}`).join(' ')
  const first = points[0]!
  const last = points[points.length - 1]!
  const areaPath =
    `M ${first.x} ${bottomY} ` +
    points.map((p) => `L ${p.x} ${p.y}`).join(' ') +
    ` L ${last.x} ${bottomY} Z`

  const ariaLabel =
    `星潮上榜名次走势：${first.date} 至 ${last.date} 共 ${points.length} 个有效上榜日，` +
    `最高第 ${bestRank} 名，最近第 ${last.rankNum} 名`

  return {
    width,
    height,
    maxRank,
    topY,
    bottomY,
    plotLeft,
    plotRight,
    polylinePoints,
    areaPath,
    points,
    firstLabel: first.shortDate,
    lastLabel: last.shortDate,
    ariaLabel,
  }
}
