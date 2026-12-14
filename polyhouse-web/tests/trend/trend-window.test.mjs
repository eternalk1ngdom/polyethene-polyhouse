import assert from 'node:assert/strict'
import test from 'node:test'
import { nextTick, reactive } from 'vue'
import {
  collectText,
  compileSfcComponent,
  dataUrl,
  findAll,
  mountHeadless,
  patchGlobal,
  typeScriptModuleUrl,
} from '../helpers/test-runtime.mjs'

const presentationUrl = await typeScriptModuleUrl(
  new URL('../../src/features/trend/presentation.ts', import.meta.url),
)
const languageColorsUrl = await typeScriptModuleUrl(
  new URL('../../src/features/trend/languageColors.ts', import.meta.url),
)

function makeWindowPayload(patch = {}) {
  return {
    periodType: 'DAILY',
    anchorDate: '2026-11-22',
    windowStart: '2026-11-16',
    windowEnd: '2026-11-22',
    windowDays: 7,
    coveredDays: 5,
    coveredDates: ['2026-11-22', '2026-11-21', '2026-11-19', '2026-11-18', '2026-11-17'],
    missingDates: ['2026-11-20', '2026-11-16'],
    sampleStatus: 'SUFFICIENT',
    anchorSummary: {
      totalItems: 4,
      classifiedItems: 2,
      unclassifiedItems: 2,
      docListItems: 1,
      missingInsightItems: 1,
    },
    windowSummary: {
      uniqueRepoCount: 7,
      totalAppearances: 10,
      classifiedRepoCount: 5,
      unclassifiedRepoCount: 2,
      docListRepoCount: 1,
      missingInsightRepoCount: 1,
      starsKnownRepoCount: 6,
      staleClassifiedRepoCount: 1,
      oldestStaleAnalyzedAt: '2026-11-15T08:00:00Z',
      unverifiedIdentityCount: 1,
      radar3ReadyCount: 3,
    },
    categories: [
      {
        category: 'DEVTOOLS',
        anchorDayCount: 1,
        anchorDayShare: 0.5,
        windowUniqueCount: 2,
        windowAppearances: 4,
        windowShare: 0.4,
        shareDelta: 0.25,
        starsSampleCount: 2,
        medianStarsAdded: 200.5,
        maxRepoStarsAdded: 300,
        staleClassifiedCount: 0,
        oldestStaleAnalyzedAt: null,
        sampleRepos: [
          {
            repositoryId: '101',
            identityVerified: true,
            fullName: 'acme/agent-new',
            repoUrl: 'https://github.com/acme/agent-new',
            inAnchorDay: true,
            appearanceDays: 3,
            latestRank: 1,
            latestStarsAdded: 300,
          },
          {
            repositoryId: '103',
            identityVerified: true,
            fullName: 'acme/cli',
            repoUrl: 'https://github.com/acme/cli',
            inAnchorDay: false,
            appearanceDays: 1,
            latestRank: 2,
            latestStarsAdded: 100,
          },
          {
            repositoryId: '104',
            identityVerified: true,
            fullName: 'acme/lint',
            repoUrl: 'https://github.com/acme/lint',
            inAnchorDay: true,
            appearanceDays: 1,
            latestRank: 3,
            latestStarsAdded: 90,
          },
          {
            repositoryId: '109',
            identityVerified: true,
            fullName: 'acme/fourth-tool',
            repoUrl: 'https://github.com/acme/fourth-tool',
            inAnchorDay: false,
            appearanceDays: 1,
            latestRank: 4,
            latestStarsAdded: 80,
          },
        ],
      },
    ],
    recurringRepos: [
      {
        repositoryId: '101',
        identityVerified: true,
        fullName: 'acme/agent-new',
        repoUrl: 'https://github.com/acme/agent-new',
        inAnchorDay: true,
        category: 'DEVTOOLS',
        definition: '用于整理代理插件目录。',
        appearanceDays: 3,
        consecutiveDays: 2,
        anchorStreakDays: 2,
        latestRank: 1,
        bestRank: 1,
        latestStarsAdded: 300,
        medianStarsAdded: 200,
        appearedDates: ['2026-11-22', '2026-11-21', '2026-11-19'],
        insightStatus: 'ANALYZED',
        insightAnalyzedAt: '2026-11-22T02:00:00Z',
        latestAppearedDate: '2026-11-22',
        appearedHistory: [
          { date: '2026-11-19', rankNum: 4, starsAdded: 180 },
          { date: '2026-11-21', rankNum: 2, starsAdded: 200 },
          { date: '2026-11-22', rankNum: 1, starsAdded: 300 },
        ],
      },
      {
        repositoryId: '105',
        identityVerified: true,
        fullName: 'acme/ui',
        repoUrl: 'https://github.com/acme/ui',
        inAnchorDay: false,
        category: 'FRONTEND',
        definition: '轻量前端组件集。',
        appearanceDays: 2,
        consecutiveDays: 2,
        anchorStreakDays: 0,
        latestRank: 2,
        bestRank: 1,
        latestStarsAdded: 400,
        medianStarsAdded: 375.5,
        appearedDates: ['2026-11-19', '2026-11-18'],
        insightStatus: 'ANALYZED',
        insightAnalyzedAt: '2026-11-19T02:00:00Z',
        latestAppearedDate: '2026-11-19',
        appearedHistory: [
          { date: '2026-11-18', rankNum: 1, starsAdded: 351 },
          { date: '2026-11-19', rankNum: 2, starsAdded: 400 },
        ],
      },
    ],
    effectiveDays: 5,
    naturalSpanDays: 7,
    effectiveDates: ['2026-11-22', '2026-11-21', '2026-11-19', '2026-11-18', '2026-11-17'],
    duplicateDates: [],
    dailyPulse: [
      { date: '2026-11-16', status: 'MISSING', duplicateOfDate: null, itemCount: 0, newFaceCount: null },
      { date: '2026-11-17', status: 'UPDATED', duplicateOfDate: null, itemCount: 4, newFaceCount: null },
      { date: '2026-11-18', status: 'UPDATED', duplicateOfDate: null, itemCount: 4, newFaceCount: 2 },
      { date: '2026-11-19', status: 'UPDATED', duplicateOfDate: null, itemCount: 4, newFaceCount: 1 },
      { date: '2026-11-20', status: 'MISSING', duplicateOfDate: null, itemCount: 0, newFaceCount: null },
      { date: '2026-11-21', status: 'UPDATED', duplicateOfDate: null, itemCount: 4, newFaceCount: 2 },
      { date: '2026-11-22', status: 'UPDATED', duplicateOfDate: null, itemCount: 4, newFaceCount: 2 },
    ],
    breakoutRepos: [
      {
        repositoryId: '201',
        identityVerified: true,
        fullName: 'acme/rocket',
        repoUrl: 'https://github.com/acme/rocket',
        inAnchorDay: false,
        primaryLanguage: 'Rust',
        category: 'AI_INFRA',
        definition: '单日冲榜的轻量推理工具。',
        appearanceDays: 1,
        bestRank: 2,
        peakDate: '2026-11-19',
        peakStarsAdded: 2480,
        latestAppearedDate: '2026-11-19',
      },
    ],
    languages: [
      { language: 'TypeScript', windowUniqueCount: 3, windowAppearances: 5, windowShare: 0.4286 },
      { language: 'Rust', windowUniqueCount: 2, windowAppearances: 3, windowShare: 0.2857 },
      { language: 'Python', windowUniqueCount: 1, windowAppearances: 1, windowShare: 0.1429 },
      { language: null, windowUniqueCount: 1, windowAppearances: 1, windowShare: 0.1429 },
    ],
    turnoverRate: 0.4375,
    previousComparison: null,
    ...patch,
  }
}

test('presentation 分类与统计格式化函数处理缺失值、.5 中位数与占比变化', async () => {
  const {
    categoryAccentColor,
    categoryLabel,
    categoryPillStyle,
    categoryTone,
    trendCategoryKeys,
    trendPercent,
    trendDeltaPercent,
    trendMedianNumber,
    trendWowDeltaBadge,
    trendWowCountBadge,
    shortTrendDate,
  } = await import(presentationUrl)

  assert.equal(categoryLabel('DEVTOOLS'), '开发工具')
  assert.equal(categoryLabel('AI_AGENT'), 'AI 智能体')
  assert.equal(categoryLabel(null), '未分类')
  assert.equal(categoryLabel('UNKNOWN_NEW'), '其他方向')

  for (const key of trendCategoryKeys) {
    const tone = categoryTone(key)
    assert.match(tone.accent, /^#[0-9a-f]{6}$/i)
    assert.match(tone.bg, /^#[0-9a-f]{6}$/i)
    assert.match(tone.ink, /^#[0-9a-f]{6}$/i)
    const pill = categoryPillStyle(key)
    assert.match(pill.backgroundColor, /^var\(--st-cat-[a-z-]+-bg, #[0-9a-f]{6}\)$/i)
    assert.match(pill.color, /^var\(--st-cat-[a-z-]+-ink, #[0-9a-f]{6}\)$/i)
    assert.match(categoryAccentColor(key), /^var\(--st-cat-[a-z-]+-accent, #[0-9a-f]{6}\)$/i)
  }
  assert.deepEqual(categoryTone('UNKNOWN_NEW'), categoryTone('OTHER'))
  assert.deepEqual(categoryTone(null), categoryTone('OTHER'))
  assert.deepEqual(categoryPillStyle('UNKNOWN_NEW'), categoryPillStyle('OTHER'))
  assert.equal(categoryAccentColor(null), categoryAccentColor('OTHER'))

  assert.equal(trendPercent(0.4), '40%')
  assert.equal(trendPercent(null), '—')
  assert.equal(trendDeltaPercent(0.25), '+25 个百分点')
  assert.equal(trendDeltaPercent(-0.12), '-12 个百分点')
  assert.equal(trendDeltaPercent(0), '持平')
  assert.equal(trendDeltaPercent(null), '—')

  assert.equal(trendMedianNumber(null), '未知')
  assert.equal(trendMedianNumber(1200), '1,200')
  assert.equal(trendMedianNumber(1200.5), '1,200.5')
  assert.equal(shortTrendDate('2026-11-22'), '11-22')

  const wowUp = trendWowDeltaBadge(0.08, '11-09 ～ 11-15，7 份有效更新')
  assert.equal(wowUp.tone, 'up')
  assert.equal(wowUp.label, '较上期 +8%')
  assert.match(wowUp.detail, /11-09 ～ 11-15.*?\+8 个百分点/)
  assert.equal(trendWowDeltaBadge(-0.04).label, '较上期 -4%')
  assert.equal(trendWowDeltaBadge(0).label, '较上期持平')
  assert.equal(trendWowDeltaBadge(null), null)

  const countUp = trendWowCountBadge(6, 1.5, 4, '11-09 ～ 11-15')
  assert.equal(countUp.label, '较上期 +150%')
  assert.match(countUp.detail, /去重 4 个仓库，本期增加 6 个/)
  assert.equal(trendWowCountBadge(0, 0, 4).label, '较上期持平')
})

test('languageColor 返回 GitHub Linguist 官方主色与未知/冷门语言兜底色', async () => {
  const { languageColor } = await import(languageColorsUrl)

  assert.equal(languageColor('Python'), '#3572A5')
  assert.equal(languageColor('typescript'), '#3178C6')
  assert.equal(languageColor('C++'), '#f34b7d')
  assert.equal(languageColor('Shell'), '#89e051')
  assert.equal(languageColor(null), '#b7c3ca')
  assert.equal(languageColor('   '), '#b7c3ca')
  assert.equal(languageColor('ObscureLangXYZ'), '#6e7f8d')
})

test('getTrendWindow 严格解码 7 日统计结构并拒绝越界比例或非法仓库链接', async (t) => {
  const mockIndexUrl = dataUrl(`
    export class ApiError extends Error {
      constructor(message, status) { super(message); this.status = status }
    }
    export function isRecord(value) {
      return typeof value === 'object' && value !== null && !Array.isArray(value)
    }
    export async function apiRequest(_config, decode) {
      return decode(globalThis.__polyhouseWindowTestPayload)
    }
  `)
  const trendApiUrl = await typeScriptModuleUrl(
    new URL('../../src/api/trend.ts', import.meta.url),
    { "from './index'": `from '${mockIndexUrl}'` },
  )
  const { getTrendWindow } = await import(trendApiUrl)
  patchGlobal(t, '__polyhouseWindowTestPayload', makeWindowPayload())

  const ok = await getTrendWindow('2026-11-22')
  assert.equal(ok.coveredDays, 5)
  assert.equal(ok.effectiveDays, 5)
  assert.equal(ok.turnoverRate, 0.4375)
  assert.equal(ok.previousComparison, null)
  assert.equal(ok.breakoutRepos[0].fullName, 'acme/rocket')
  assert.equal(ok.languages.at(-1).language, null)
  assert.equal(ok.categories[0].medianStarsAdded, 200.5)
  assert.equal(ok.recurringRepos[1].medianStarsAdded, 375.5)
  assert.equal(ok.recurringRepos[1].latestAppearedDate, '2026-11-19')
  assert.equal(ok.recurringRepos[1].appearedHistory.length, 2)

  await t.test('支持解码无重叠上期有效窗周环比（含翻倍变化率）', async () => {
    globalThis.__polyhouseWindowTestPayload = makeWindowPayload({
      previousComparison: {
        windowStart: '2026-11-09',
        windowEnd: '2026-11-15',
        effectiveDays: 5,
        uniqueRepoCount: 4,
        uniqueRepoDelta: 6,
        uniqueRepoDeltaRate: 1.5,
        classifiedRepoCount: 4,
        turnoverRate: 0.35,
        turnoverRateDelta: 0.0875,
        categoryComparisons: [
          { category: 'DEVTOOLS', previousUniqueCount: 1, previousShare: 0.25, shareDelta: 0.15 },
        ],
      },
    })
    const decoded = await getTrendWindow('2026-11-22')
    assert.equal(decoded.previousComparison.effectiveDays, 5)
    assert.equal(decoded.previousComparison.uniqueRepoDeltaRate, 1.5)
    assert.equal(decoded.previousComparison.categoryComparisons[0].shareDelta, 0.15)
  })

  await t.test('允许超过旧上限 8 的温和分类扩展而不误报 502', async () => {
    const expanded = makeWindowPayload()
    expanded.categories = Array.from({ length: 9 }, (_, index) => ({
      ...expanded.categories[0],
      category: index === 8 ? 'ROBOTICS' : `CAT_${index}`,
    }))
    globalThis.__polyhouseWindowTestPayload = expanded
    const decoded = await getTrendWindow('2026-11-22')
    assert.equal(decoded.categories.length, 9)
    assert.equal(decoded.categories[8].category, 'ROBOTICS')
  })

  for (const [label, mutate] of [
    [
      '非法比例 > 1',
      (payload) => {
        payload.categories[0].windowShare = 1.5
      },
    ],
    [
      '非白名单 GitHub 链接',
      (payload) => {
        payload.recurringRepos[0].repoUrl = 'https://evil.example/acme/agent-new'
      },
    ],
    [
      '分类数超出安全上界 32',
      (payload) => {
        payload.categories = Array.from({ length: 33 }, (_, index) => ({
          ...payload.categories[0],
          category: `CAT_${index}`,
        }))
      },
    ],
  ]) {
    await t.test(`拒绝${label}`, async () => {
      const bad = makeWindowPayload()
      mutate(bad)
      globalThis.__polyhouseWindowTestPayload = bad
      await assert.rejects(() => getTrendWindow('2026-11-22'), /数据不完整/)
    })
  }
})

test('TrendWindowOverview 整版报刊渲染脉搏条、换血率、语言风向、零重复黑马、轨迹点阵与全历史站内直达', async (t) => {
  const iconsUrl = dataUrl(
    `import { defineComponent, h } from '${import.meta.resolve('vue')}'; const S = defineComponent({ setup() { return () => h('i') } }); export const ElIcon = defineComponent({ setup(_, { slots }) { return () => h('span', slots.default?.()) } }); export const ArrowDown = S, ArrowLeft = S, ArrowRight = S, Close = S, TopRight = S, StarFilled = S;`,
  )
  const PickerComp = await compileSfcComponent(
    new URL('../../src/components/ArchivePeriodPicker.vue', import.meta.url),
    'trend-window-period-picker',
    {
      "'element-plus'": `'${iconsUrl}'`,
      "'@element-plus/icons-vue'": `'${iconsUrl}'`,
    },
  )
  patchGlobal(t, '__windowPeriodPicker', PickerComp)
  const pickerUrl = dataUrl('export default globalThis.__windowPeriodPicker;')
  const briefingStubUrl = dataUrl('export default { render() { return null } };')
  const OverviewComp = await compileSfcComponent(
    new URL('../../src/features/trend/TrendWindowOverview.vue', import.meta.url),
    'trend-window-overview-test',
    {
      "from 'element-plus'": `from '${iconsUrl}'`,
      "from '@element-plus/icons-vue'": `from '${iconsUrl}'`,
      "from '../../components/ArchivePeriodPicker.vue'": `from '${pickerUrl}'`,
      "from './presentation'": `from '${presentationUrl}'`,
      "from './languageColors'": `from '${languageColorsUrl}'`,
      "from './TrendWindowBriefing.vue'": `from '${briefingStubUrl}'`,
    },
  )

  await t.test('充足样本渲染脉搏条、语言风向、黑马、轨迹点阵，且非锚点历史项目全站内直达并保留外链', async (st) => {
    const openedProjects = []
    const openedDates = []
    const { root } = mountHeadless(st, OverviewComp, {
      stats: makeWindowPayload(),
      loading: false,
      error: '',
      resolveDetailHref: (name, targetDate) =>
        `#/tools/star-tide/${targetDate ?? '2026-11-22'}/${name}?view=window`,
      onOpenProject: (_event, name, targetDate) => openedProjects.push({ name, targetDate }),
      onOpenDate: (targetDate) => openedDates.push(targetDate),
    })
    const fullText = collectText(root)
    assert.ok(fullText.includes('七日风向观察'))
    assert.ok(fullText.includes('窗口样本脉搏'))
    assert.ok(fullText.includes('有效日均换新 44%'))
    assert.ok(fullText.includes('结构分布总览'))
    assert.ok(fullText.includes('技术赛道占比'))
    assert.ok(fullText.includes('编程语言风向'))
    assert.ok(fullText.includes('TypeScript'))
    assert.ok(fullText.includes('未标注'))
    // 方案一契约：赛道占比与语言风向融于同一张结构总览卡，且整体置于分类明细双列网格之前。
    const hasClass = (node, className) =>
      typeof node.props?.class === 'string' && node.props.class.split(/\s+/).includes(className)
    const structureCards = findAll(root, (n) => hasClass(n, 'structure-overview-card'))
    assert.equal(structureCards.length, 1)
    const structureLayers = findAll(structureCards[0], (n) => hasClass(n, 'structure-layer'))
    assert.equal(structureLayers.length, 2)
    assert.ok(collectText(structureLayers[0]).includes('技术赛道占比'))
    assert.ok(collectText(structureLayers[1]).includes('编程语言风向'))
    assert.ok(hasClass(structureLayers[1], 'has-divider'))
    const sectionOrderNodes = findAll(
      root,
      (n) => hasClass(n, 'structure-overview-card') || hasClass(n, 'category-grid'),
    )
    assert.equal(sectionOrderNodes.length, 2)
    assert.ok(hasClass(sectionOrderNodes[0], 'structure-overview-card'))
    assert.ok(hasClass(sectionOrderNodes[1], 'category-grid'))
    assert.ok(fullText.includes('本周爆发黑马'))
    assert.ok(fullText.includes('acme/rocket'))
    assert.ok(fullText.includes('11-19 爆发'))
    assert.ok(fullText.includes('+2,480'))
    assert.ok(fullText.includes('开发工具'))
    assert.ok(fullText.includes('今日 1 个'))
    assert.ok(fullText.includes('升温 +25%'))
    assert.ok(!fullText.includes('较前序 +25 个百分点'))
    const deltaBadgeNode = findAll(
      root,
      (n) => typeof n.props?.class === 'string' && n.props.class.includes('delta-badge'),
    )[0]
    assert.ok(deltaBadgeNode)
    assert.equal(deltaBadgeNode.props.title, '较前序窗口占比变化 +25 个百分点')
    assert.ok(fullText.includes('+375.5'))
    // 方案 A 融合底座卡默认折叠文字口径明细，点击按钮原地展开。
    assert.ok(!fullText.includes('旧稿归类提示'))
    const scopeToggleBtn = findAll(
      root,
      (n) => n.tag === 'button' && n.props?.class === 'scope-toggle',
    )[0]
    assert.ok(scopeToggleBtn)
    assert.equal(scopeToggleBtn.props['aria-expanded'], false)
    scopeToggleBtn.props.onClick()
    await nextTick()
    const expandedScopeText = collectText(root)
    assert.equal(scopeToggleBtn.props['aria-expanded'], true)
    assert.ok(expandedScopeText.includes('旧稿归类提示'))
    assert.ok(expandedScopeText.includes('缺采日期：11-20、11-16'))
    assert.ok(findAll(root, (n) => n.props?.class === 'share-track').length > 0)
    assert.ok(fullText.includes('acme/lint'))
    assert.ok(!fullText.includes('acme/fourth-tool'))

    // 样本脉搏条：可点击更新日跳日刊，缺采日为不可点容器。
    const pulseButtons = findAll(
      root,
      (n) => n.tag === 'button' && typeof n.props?.class === 'string' && n.props.class.includes('pulse-slot'),
    )
    assert.equal(pulseButtons.length, 5)
    pulseButtons[0].props.onClick()
    assert.deepEqual(openedDates, ['2026-11-17'])

    // 轨迹点阵：每个多日上榜仓库与 7 格脉搏时间轴严格对齐，实心格携带当日名次与涨星提示。
    const trajectoryStrips = findAll(
      root,
      (n) => typeof n.props?.class === 'string' && n.props.class.includes('trajectory-strip'),
    )
    assert.equal(trajectoryStrips.length, 2)
    const firstCells = findAll(
      trajectoryStrips[0],
      (n) => typeof n.props?.class === 'string' && n.props.class.includes('trajectory-cell'),
    )
    assert.equal(firstCells.length, 7)
    assert.ok(firstCells.some((c) => c.props.title === '11-22 · 第 1 名 · +300★'))

    const expandBtn = findAll(
      root,
      (n) => n.tag === 'button' && n.props?.class === 'more-repos-btn',
    )[0]
    assert.ok(expandBtn)
    assert.equal(collectText(expandBtn).trim(), '展开全部 4 个')
    expandBtn.props.onClick()
    await nextTick()
    assert.ok(collectText(root).includes('acme/fourth-tool'))
    assert.equal(collectText(expandBtn).trim(), '收起')

    const links = findAll(root, (n) => n.tag === 'a')
    const inDayLink = links.find((a) => collectText(a).includes('acme/agent-new'))
    const offDayLink = links.find((a) => collectText(a).includes('acme/ui'))
    const offDayExternal = links.find(
      (a) => a.props.href === 'https://github.com/acme/ui' && a.props.target === '_blank',
    )
    const breakoutLink = links.find((a) => collectText(a).includes('acme/rocket'))
    assert.equal(inDayLink.props.href, '#/tools/star-tide/2026-11-22/acme/agent-new?view=window')
    assert.equal(offDayLink.props.href, '#/tools/star-tide/2026-11-19/acme/ui?view=window')
    assert.ok(offDayExternal, '非锚点日站内直达旁应保留 GitHub 外链图标入口')
    assert.equal(breakoutLink.props.href, '#/tools/star-tide/2026-11-19/acme/rocket?view=window')

    offDayLink.props.onClick({})
    breakoutLink.props.onClick({})
    assert.deepEqual(openedProjects, [
      { name: 'acme/ui', targetDate: '2026-11-19' },
      { name: 'acme/rocket', targetDate: '2026-11-19' },
    ])
  })

  await t.test('多日上榜仓库超过 5 条时默认折叠、展示总数、支持展开收起并在切换锚点日自动重置', async (st) => {
    const makeRecurring = (count) =>
      Array.from({ length: count }, (_, idx) => ({
        fullName: `acme/streak-${idx + 1}`,
        repoUrl: `https://github.com/acme/streak-${idx + 1}`,
        category: 'DEVTOOLS',
        primaryLanguage: 'TypeScript',
        definition: `连榜工具 ${idx + 1}`,
        appearanceDays: 3,
        consecutiveDays: 3,
        anchorStreakDays: 3,
        inAnchorDay: true,
        bestRank: idx + 1,
        medianStarsAdded: 300 - idx * 10,
        latestStarsAdded: 280 - idx * 10,
        appearedDates: ['2026-11-22', '2026-11-21', '2026-11-19'],
        latestAppearedDate: '2026-11-22',
        appearedHistory: [],
      }))

    const state = reactive({
      stats: makeWindowPayload({ recurringRepos: makeRecurring(7) }),
      loading: false,
      error: '',
      resolveDetailHref: (name, targetDate) =>
        `#/tools/star-tide/${targetDate ?? '2026-11-22'}/${name}?view=window`,
    })
    const { root } = mountHeadless(st, OverviewComp, state)

    const initialText = collectText(root)
    assert.ok(initialText.includes('多日上榜仓库（共 7 个）'))
    assert.ok(initialText.includes('acme/streak-5'))
    assert.ok(!initialText.includes('acme/streak-6'))
    assert.ok(!initialText.includes('acme/streak-7'))

    const toggleBtn = findAll(
      root,
      (n) => n.tag === 'button' && n.props?.class === 'recurring-toggle-btn',
    )[0]
    assert.ok(toggleBtn)
    assert.equal(toggleBtn.props['aria-expanded'], false)
    assert.equal(collectText(toggleBtn).trim(), '展开全部 7 个')

    toggleBtn.props.onClick()
    await nextTick()
    assert.equal(toggleBtn.props['aria-expanded'], true)
    assert.equal(collectText(toggleBtn).trim(), '收起，仅看前 5 个')
    assert.ok(collectText(root).includes('acme/streak-6'))
    assert.ok(collectText(root).includes('acme/streak-7'))

    // 切换锚点日期后自动重置为收起态
    state.stats = makeWindowPayload({
      anchorDate: '2026-11-23',
      recurringRepos: makeRecurring(7),
    })
    await nextTick()
    assert.equal(toggleBtn.props['aria-expanded'], false)
    assert.equal(collectText(toggleBtn).trim(), '展开全部 7 个')
    assert.ok(!collectText(root).includes('acme/streak-6'))

    // 不超过 5 条时仅展示总数，不渲染折叠按钮
    state.stats = makeWindowPayload({
      anchorDate: '2026-11-24',
      recurringRepos: makeRecurring(5),
    })
    await nextTick()
    assert.ok(collectText(root).includes('多日上榜仓库（共 5 个）'))
    assert.ok(collectText(root).includes('acme/streak-5'))
    assert.equal(
      findAll(root, (n) => n.tag === 'button' && n.props?.class === 'recurring-toggle-btn').length,
      0,
    )
  })

  await t.test('M4 周环比就绪时优先展示 KPI 与分类周环比徽标并在口径展开区注明上期无重叠区间', async (st) => {
    const { root } = mountHeadless(st, OverviewComp, {
      stats: makeWindowPayload({
        previousComparison: {
          windowStart: '2026-11-09',
          windowEnd: '2026-11-15',
          effectiveDays: 5,
          uniqueRepoCount: 5,
          uniqueRepoDelta: 2,
          uniqueRepoDeltaRate: 0.4,
          classifiedRepoCount: 5,
          turnoverRate: 0.36,
          turnoverRateDelta: 0.0775,
          categoryComparisons: [
            { category: 'DEVTOOLS', previousUniqueCount: 1, previousShare: 0.2, shareDelta: 0.2 },
          ],
        },
      }),
      loading: false,
      error: '',
      resolveDetailHref: (name, targetDate) =>
        `#/tools/star-tide/${targetDate ?? '2026-11-22'}/${name}?view=window`,
    })
    const text = collectText(root)
    assert.ok(text.includes('较上期 +40%'))
    assert.ok(text.includes('较上期 +20%'))
    assert.ok(!text.includes('升温 +25%'))
    const scopeBtn = findAll(root, (n) => n.tag === 'button' && n.props?.class === 'scope-toggle')[0]
    scopeBtn.props.onClick()
    await nextTick()
    assert.ok(collectText(root).includes('周环比对照：紧邻上期有效窗 2026-11-09 ～ 2026-11-15'))
  })

  await t.test('小样本展示温和警告且不显示占比条与涨跌标签', async (st) => {
    const { root } = mountHeadless(st, OverviewComp, {
      stats: makeWindowPayload({
        coveredDays: 2,
        effectiveDays: 2,
        naturalSpanDays: 4,
        coveredDates: ['2026-11-22', '2026-11-21'],
        effectiveDates: ['2026-11-22', '2026-11-21'],
        duplicateDates: ['2026-11-20'],
        missingDates: ['2026-11-19'],
        sampleStatus: 'INSUFFICIENT',
      }),
      loading: false,
      error: '',
      resolveDetailHref: (name, targetDate) =>
        `#/tools/star-tide/${targetDate ?? '2026-11-22'}/${name}?view=window`,
    })
    const smallText = collectText(root)
    assert.ok(smallText.includes('样本偏少'))
    assert.ok(smallText.includes('不足 3 份'))
    assert.ok(!smallText.includes('升温'))
    assert.ok(!smallText.includes('回落'))
    assert.ok(!smallText.includes('热度持平'))
    assert.equal(findAll(root, (n) => n.props?.class === 'share-track').length, 0)
    const scopeBtn = findAll(root, (n) => n.tag === 'button' && n.props?.class === 'scope-toggle')[0]
    scopeBtn.props.onClick()
    await nextTick()
    assert.ok(collectText(root).includes('同榜去重日期：11-20'))
  })

  await t.test('双层结构总览融合卡在边界场景下优雅降级且不留空壳与多余分隔线', async (st) => {
    const cases = [
      {
        name: '小样本模式隐藏赛道占比层，仅保留编程语言单层且无分隔线',
        patch: {
          coveredDays: 2,
          effectiveDays: 2,
          sampleStatus: 'INSUFFICIENT',
        },
        expectCardCount: 1,
        expectProportionLayer: false,
        expectLanguageLayer: true,
        expectDivider: false,
        expectCategoryGrid: true,
        expectEmptyNote: false,
      },
      {
        name: '全员未分类时仅保留编程语言单层并紧随无分类说明',
        patch: {
          categories: [],
          windowSummary: {
            ...makeWindowPayload().windowSummary,
            classifiedRepoCount: 0,
            unclassifiedRepoCount: 7,
          },
        },
        expectCardCount: 1,
        expectProportionLayer: false,
        expectLanguageLayer: true,
        expectDivider: false,
        expectCategoryGrid: false,
        expectEmptyNote: true,
      },
      {
        name: '赛道与语言均为空时不渲染空融合卡壳',
        patch: {
          categories: [],
          languages: [],
          windowSummary: {
            ...makeWindowPayload().windowSummary,
            classifiedRepoCount: 0,
            uniqueRepoCount: 0,
          },
        },
        expectCardCount: 0,
        expectProportionLayer: false,
        expectLanguageLayer: false,
        expectDivider: false,
        expectCategoryGrid: false,
        expectEmptyNote: true,
      },
    ]

    for (const item of cases) {
      await st.test(item.name, async (caseT) => {
        const { root } = mountHeadless(caseT, OverviewComp, {
          stats: makeWindowPayload(item.patch),
          loading: false,
          error: '',
          resolveDetailHref: (name, targetDate) =>
            `#/tools/star-tide/${targetDate ?? '2026-11-22'}/${name}?view=window`,
        })
        const cards = findAll(
          root,
          (n) =>
            typeof n.props?.class === 'string' &&
            n.props.class.includes('structure-overview-card'),
        )
        assert.equal(cards.length, item.expectCardCount)
        const propLayers = findAll(
          root,
          (n) =>
            typeof n.props?.class === 'string' && n.props.class.includes('proportion-overview'),
        )
        const langLayers = findAll(
          root,
          (n) => typeof n.props?.class === 'string' && n.props.class.includes('language-overview'),
        )
        assert.equal(propLayers.length > 0, item.expectProportionLayer)
        assert.equal(langLayers.length > 0, item.expectLanguageLayer)
        if (item.expectLanguageLayer) {
          assert.equal(langLayers[0].props.class.includes('has-divider'), item.expectDivider)
        }
        assert.equal(
          findAll(root, (n) => n.props?.class === 'category-grid').length > 0,
          item.expectCategoryGrid,
        )
        assert.equal(
          collectText(root).includes('当前窗口暂无具备有效分类的解读'),
          item.expectEmptyNote,
        )
      })
    }
  })

  await t.test('近 30 日模式渲染紧凑热力微条阵列、渐进提示、零 AI 简报并触发周期切换事件', async (st) => {
    const pulse30 = Array.from({ length: 30 }, (_, idx) => {
      const dayNum = String(idx + 1).padStart(2, '0')
      const dateStr = `2026-11-${dayNum}`
      if (idx === 10) return { date: dateStr, status: 'MISSING', duplicateOfDate: null, itemCount: 0, newFaceCount: null }
      if (idx === 15) return { date: dateStr, status: 'UNCHANGED', duplicateOfDate: '2026-11-15', itemCount: 15, newFaceCount: null }
      return { date: dateStr, status: 'UPDATED', duplicateOfDate: null, itemCount: 15, newFaceCount: idx === 0 ? null : 5 }
    })
    const switchedDays = []
    const openedDates = []
    const { root } = mountHeadless(st, OverviewComp, {
      stats: makeWindowPayload({
        windowDays: 30,
        coveredDays: 18,
        effectiveDays: 18,
        naturalSpanDays: 30,
        windowStart: '2026-11-01',
        windowEnd: '2026-11-30',
        anchorDate: '2026-11-30',
        dailyPulse: pulse30,
        previousComparison: null,
      }),
      windowDays: 30,
      briefing: null,
      loading: false,
      error: '',
      resolveDetailHref: (name, targetDate) =>
        `#/tools/star-tide/${targetDate ?? '2026-11-30'}/${name}?view=window&wdays=30`,
      onUpdateWindowDays: (days) => switchedDays.push(days),
      onOpenDate: (targetDate) => openedDates.push(targetDate),
    })

    const fullText = collectText(root)
    assert.ok(fullText.includes('近 30 日风向观察'))
    // 30 日与 7 日保持对称骨架：默认不插独立通栏横幅，积累进度收进口径折叠区
    assert.equal(findAll(root, (n) => n.props?.class === 'progressive-banner').length, 0)
    assert.ok(!fullText.includes('当前已归档 18 份有效更新'))
    const scopeBtn = findAll(
      root,
      (n) => typeof n.props?.class === 'string' && n.props.class.split(/\s+/).includes('scope-toggle'),
    )[0]
    assert.ok(scopeBtn)
    scopeBtn.props.onClick()
    await nextTick()
    assert.ok(collectText(root).includes('当前已归档 18 份有效更新，展示近 18 份累计风向'))
    assert.ok(fullText.includes('近 30 日爆发黑马'))

    // 超过 10 格自动切换为紧凑热力阵列，绝不退回宽槽 pulse-rail
    const heatmaps = findAll(root, (n) => n.props?.class === 'pulse-heatmap')
    assert.equal(heatmaps.length, 1)
    assert.equal(findAll(root, (n) => n.props?.class === 'pulse-rail').length, 0)
    const heatCells = findAll(
      heatmaps[0],
      (n) => typeof n.props?.class === 'string' && n.props.class.split(/\s+/).includes('pulse-heat-cell'),
    )
    assert.equal(heatCells.length, 30)
    // 悬停/聚焦热力格时顶栏实时切换为当日详情，移开后恢复区间提示
    const liveSpan = findAll(
      root,
      (n) =>
        typeof n.props?.class === 'string' && n.props.class.split(/\s+/).includes('pulse-heatmap-span'),
    )[0]
    assert.ok(liveSpan)
    assert.ok(collectText(liveSpan).includes('11-01 ～ 11-30'))
    heatCells[1].props.onMouseenter()
    await nextTick()
    assert.ok(collectText(liveSpan).includes('11-02 · 有效更新（15 项，+5 新面孔）'))
    heatCells[1].props.onMouseleave()
    await nextTick()
    assert.ok(collectText(liveSpan).includes('11-01 ～ 11-30'))

    // 点击第一个有效日热力色块直接触发跳转日刊
    heatCells[0].props.onClick()
    assert.deepEqual(openedDates, ['2026-11-01'])

    // 点击「近 7 日」切换按钮回传 7（周期分段已扩展为 近 7 日 | 近 30 日 | 年度 三项）
    const cycleBtns = findAll(
      root,
      (n) => typeof n.props?.class === 'string' && n.props.class.split(/\s+/).includes('cycle-btn'),
    )
    assert.equal(cycleBtns.length, 3)
    assert.equal(collectText(cycleBtns[2]).trim(), '年度')
    cycleBtns[0].props.onClick()
    assert.deepEqual(switchedDays, [7])
  })

  await t.test('初次加载风向时展示几何骨架屏并保留状态可读文案', (st) => {
    const { root } = mountHeadless(st, OverviewComp, {
      stats: null,
      windowDays: 30,
      briefing: null,
      loading: true,
      error: '',
      resolveDetailHref: (name) => `#/tools/star-tide/2026-11-30/${name}`,
    })
    assert.equal(findAll(root, (n) => n.props?.class === 'sk-card').length, 4)
    assert.ok(collectText(root).includes('正在汇总近 30 日风向统计'))
  })

  await t.test('buildTrendHeaderMeta 随 windowDays 动态切换七日与近 30 日副标题', async () => {
    const { buildTrendHeaderMeta } = await import(presentationUrl)
    const meta7 = buildTrendHeaderMeta({
      isWindowView: true,
      date: '2026-12-08',
      windowStart: '2026-12-02',
      windowEnd: '2026-12-08',
      windowDays: 7,
    })
    const meta30 = buildTrendHeaderMeta({
      isWindowView: true,
      date: '2026-12-08',
      windowStart: '2026-11-09',
      windowEnd: '2026-12-08',
      windowDays: 30,
    })
    assert.equal(meta7.subtitle, '七日风向 · 2026-12-02 — 12-08')
    assert.equal(meta30.subtitle, '近 30 日风向 · 2026-11-09 — 12-08')
  })
})
