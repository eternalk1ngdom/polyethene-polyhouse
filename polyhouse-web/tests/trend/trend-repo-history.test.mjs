import assert from 'node:assert/strict'
import test from 'node:test'
import { nextTick } from 'vue'
import {
  collectText,
  compileSfcComponent,
  dataUrl,
  findAll,
  mountHeadless,
  patchGlobal,
  typeScriptModuleUrl,
} from '../helpers/test-runtime.mjs'

const trajectoryUrl = await typeScriptModuleUrl(
  new URL('../../src/core/trendTrajectory.ts', import.meta.url),
)
const presentationUrl = await typeScriptModuleUrl(
  new URL('../../src/features/trend/presentation.ts', import.meta.url),
)

test('buildRankTrajectory 纯算法按有效日绘图、自动适配纵轴刻度并在单点时返回 null', async (t) => {
  const { buildRankTrajectory } = await import(trajectoryUrl)

  await t.test('有效上榜不足 2 天（含多次冻榜）时不绘制孤立折线', () => {
    const single = buildRankTrajectory(
      [
        {
          periodDate: '2026-12-01',
          rankNum: 3,
          starsAdded: 240,
          boardStatus: 'UPDATED',
          duplicateOfDate: null,
        },
        {
          periodDate: '2026-12-02',
          rankNum: 3,
          starsAdded: 250,
          boardStatus: 'UNCHANGED',
          duplicateOfDate: '2026-12-01',
        },
      ],
      '2026-12-02',
    )
    assert.equal(single, null)
  })

  await t.test('多日有效轨迹过滤冻榜干扰、顶高底低投影并在冻榜当前日高亮首发有效节点', () => {
    const chart = buildRankTrajectory(
      [
        {
          periodDate: '2026-12-01',
          rankNum: 9,
          starsAdded: 200,
          boardStatus: 'UPDATED',
          duplicateOfDate: null,
        },
        {
          periodDate: '2026-12-05',
          rankNum: 1,
          starsAdded: 620,
          boardStatus: 'UPDATED',
          duplicateOfDate: null,
        },
        {
          periodDate: '2026-12-06',
          rankNum: 1,
          starsAdded: 640,
          boardStatus: 'UNCHANGED',
          duplicateOfDate: '2026-12-05',
        },
        {
          periodDate: '2026-12-08',
          rankNum: 4,
          starsAdded: 410,
          boardStatus: 'UPDATED',
          duplicateOfDate: null,
        },
      ],
      '2026-12-06',
    )
    assert.ok(chart)
    assert.equal(chart.maxRank, 10)
    assert.equal(chart.points.length, 3)
    assert.equal(chart.points[0].date, '2026-12-01')
    assert.equal(chart.points[1].date, '2026-12-05')
    assert.equal(chart.points[1].isCurrent, true)
    assert.equal(chart.points[1].isBest, true)
    // 第 1 名纵坐标严格高于第 9 名纵坐标
    assert.ok(chart.points[1].y < chart.points[0].y)
    assert.equal(chart.firstLabel, '12-01')
    assert.equal(chart.lastLabel, '12-08')
    assert.match(chart.ariaLabel, /共 3 个有效上榜日.*最高第 1 名.*最近第 4 名/)
  })

  await t.test('名次落入 16～25 时纵轴底刻度自动扩展至 25', () => {
    const deep = buildRankTrajectory(
      [
        { periodDate: '2026-12-01', rankNum: 22, starsAdded: 90, boardStatus: 'UPDATED', duplicateOfDate: null },
        { periodDate: '2026-12-02', rankNum: 12, starsAdded: 180, boardStatus: 'UPDATED', duplicateOfDate: null },
      ],
      '2026-12-02',
    )
    assert.ok(deep)
    assert.equal(deep.maxRank, 25)
  })
})

test('risingStarDetail 生成通俗潜力说明，getTrendRepoHistory 严格解码与拦截异常字段', async (t) => {
  const { risingStarDetail } = await import(presentationUrl)
  assert.match(risingStarDetail(1240, 380), /总星 1,240.*本期 \+380.*单日增速 31%/)
  assert.match(risingStarDetail(null, null), /小体量高爆发项目/)

  const mockIndexUrl = dataUrl(`
    export class ApiError extends Error {
      constructor(message, status) { super(message); this.status = status }
    }
    export function isRecord(value) {
      return typeof value === 'object' && value !== null && !Array.isArray(value)
    }
    export async function apiRequest(_config, decode) {
      return decode(globalThis.__polyhouseHistoryPayload)
    }
  `)
  const trendApiUrl = await typeScriptModuleUrl(
    new URL('../../src/api/trend.ts', import.meta.url),
    { "from './index'": `from '${mockIndexUrl}'` },
  )
  const { getTrendRepoHistory } = await import(trendApiUrl)

  patchGlobal(t, '__polyhouseHistoryPayload', {
    status: 'READY',
    fullName: 'acme/rising-cli',
    effectiveDays: 2,
    firstDate: '2026-12-01',
    latestDate: '2026-12-02',
    bestRank: 1,
    peakStarsAdded: 380,
    latestTotalStars: 1200,
    risingStar: true,
    appearances: [
      {
        periodDate: '2026-12-01',
        fullName: 'acme/rising-cli',
        rankNum: 2,
        starsAdded: 220,
        totalStars: 820,
        boardStatus: 'UPDATED',
        duplicateOfDate: null,
        risingStar: true,
      },
      {
        periodDate: '2026-12-02',
        fullName: 'acme/rising-cli',
        rankNum: 1,
        starsAdded: 380,
        totalStars: 1200,
        boardStatus: 'UPDATED',
        duplicateOfDate: null,
        risingStar: true,
      },
    ],
  })

  const decoded = await getTrendRepoHistory('acme/rising-cli', '9001')
  assert.equal(decoded.status, 'READY')
  assert.equal(decoded.effectiveDays, 2)
  assert.equal(decoded.risingStar, true)
  assert.equal(decoded.appearances.length, 2)

  globalThis.__polyhouseHistoryPayload = {
    status: 'INVALID_STATE',
    fullName: 'acme/rising-cli',
    effectiveDays: 0,
    appearances: [],
  }
  await assert.rejects(() => getTrendRepoHistory('acme/rising-cli'), /数据不完整/)
})

test('TrendRepoHistoryCard 渲染纯 SVG 折线、默认折叠 4 条时间轴、单次上榜与 005 未迁移降级', async (t) => {
  const apiStubUrl = dataUrl(`
    export async function getTrendRepoHistory(fullName, repositoryId, signal) {
      return globalThis.__polyhouseHistoryCardLoader(fullName, repositoryId, signal)
    }
  `)
  const wakeStubUrl = dataUrl(`
    import { ref } from '${import.meta.resolve('vue')}'
    export const useServiceWakeReadyEpoch = () => ref(0)
  `)
  const HistoryCard = await compileSfcComponent(
    new URL('../../src/features/trend/TrendRepoHistoryCard.vue', import.meta.url),
    'trend-repo-history-card-test',
    {
      "from '../../api/trend'": `from '${apiStubUrl}'`,
      "from '../../core/trendTrajectory'": `from '${trajectoryUrl}'`,
      "from '../../stores/useServiceWakeStore'": `from '${wakeStubUrl}'`,
      "from './presentation'": `from '${presentationUrl}'`,
    },
  )

  const cases = [
    {
      name: '多次上榜绘制 SVG 轨迹、默认展示 4 条时间轴并支持展开与历史期号跳转',
      payload: {
        status: 'READY',
        fullName: 'acme/rising-cli',
        effectiveDays: 5,
        firstDate: '2026-12-01',
        latestDate: '2026-12-08',
        bestRank: 1,
        peakStarsAdded: 620,
        latestTotalStars: 1400,
        risingStar: true,
        appearances: [
          { periodDate: '2026-12-01', fullName: 'acme/rising-cli', rankNum: 9, starsAdded: 180, totalStars: 400, boardStatus: 'UPDATED', duplicateOfDate: null, risingStar: true },
          { periodDate: '2026-12-03', fullName: 'acme/rising-cli', rankNum: 6, starsAdded: 260, totalStars: 660, boardStatus: 'UPDATED', duplicateOfDate: null, risingStar: true },
          { periodDate: '2026-12-05', fullName: 'acme/rising-cli', rankNum: 3, starsAdded: 410, totalStars: 1070, boardStatus: 'UPDATED', duplicateOfDate: null, risingStar: true },
          { periodDate: '2026-12-07', fullName: 'acme/rising-cli', rankNum: 1, starsAdded: 620, totalStars: 1200, boardStatus: 'UPDATED', duplicateOfDate: null, risingStar: true },
          { periodDate: '2026-12-08', fullName: 'acme/rising-cli', rankNum: 2, starsAdded: 380, totalStars: 1400, boardStatus: 'UPDATED', duplicateOfDate: null, risingStar: true },
        ],
      },
      expectSvg: true,
      expectText: ['累计 5 天', '最高第 1 名', '峰值 +620', '展开全部 5 次记录'],
      expectRowsBeforeExpand: 4,
      expectRowsAfterExpand: 5,
    },
    {
      name: '仅有 1 次有效上榜展示简洁首次现身提示而不画空折线',
      payload: {
        status: 'READY',
        fullName: 'acme/one-shot',
        effectiveDays: 1,
        firstDate: '2026-12-08',
        latestDate: '2026-12-08',
        bestRank: 5,
        peakStarsAdded: 210,
        latestTotalStars: 800,
        risingStar: true,
        appearances: [
          { periodDate: '2026-12-08', fullName: 'acme/one-shot', rankNum: 5, starsAdded: 210, totalStars: 800, boardStatus: 'UPDATED', duplicateOfDate: null, risingStar: true },
        ],
      },
      expectSvg: false,
      expectText: ['首次现身于 2026-12-08', '暂无更早历史轨迹'],
      expectRowsBeforeExpand: 0,
      expectRowsAfterExpand: 0,
    },
    {
      name: '旧库未迁移 005 返回 INDEX_UNAVAILABLE 时温和展示索引待初始化提示',
      payload: {
        status: 'INDEX_UNAVAILABLE',
        fullName: 'acme/legacy',
        effectiveDays: 0,
        firstDate: null,
        latestDate: null,
        bestRank: null,
        peakStarsAdded: null,
        latestTotalStars: null,
        risingStar: false,
        appearances: [],
      },
      expectSvg: false,
      expectText: ['历史轨迹索引待初始化'],
      expectRowsBeforeExpand: 0,
      expectRowsAfterExpand: 0,
    },
  ]

  for (const item of cases) {
    await t.test(item.name, async (st) => {
      patchGlobal(st, '__polyhouseHistoryCardLoader', async () => item.payload)
      const clicked = []
      const { root } = mountHeadless(st, HistoryCard, {
        fullName: item.payload.fullName,
        repositoryId: '9001',
        currentDate: '2026-12-08',
        resolveDateHref: (date, name) => `#/trend/${date}/${name}`,
        onOpenDate: (_ev, date, name) => clicked.push({ date, name }),
      })
      for (let i = 0; i < 4; i++) await Promise.resolve()
      await nextTick()

      const text = collectText(root)
      for (const expected of item.expectText) {
        assert.ok(text.includes(expected), `应包含文案: ${expected}`)
      }
      assert.equal(findAll(root, (n) => n.tag === 'svg').length > 0, item.expectSvg)
      const rowsBefore = findAll(root, (n) => n.tag === 'li')
      assert.equal(rowsBefore.length, item.expectRowsBeforeExpand)

      if (item.expectRowsAfterExpand > item.expectRowsBeforeExpand) {
        const expandBtn = findAll(root, (n) => n.tag === 'button' && n.props?.class === 'expand-btn')[0]
        assert.ok(expandBtn)
        expandBtn.props.onClick()
        await nextTick()
        assert.equal(findAll(root, (n) => n.tag === 'li').length, item.expectRowsAfterExpand)

        const links = findAll(root, (n) => n.tag === 'a')
        assert.ok(links.length >= 1)
        links[0].props.onClick({})
        assert.deepEqual(clicked, [{ date: '2026-12-07', name: 'acme/rising-cli' }])

        // 悬停 SVG 折线节点实时显示当日读数，点击非当前节点直达该期快照
        const hitCircles = findAll(
          root,
          (n) =>
            n.tag === 'circle' &&
            typeof n.props?.class === 'string' &&
            n.props.class.split(/\s+/).includes('point-hit'),
        )
        assert.ok(hitCircles.length >= 2)
        hitCircles[0].props.onMouseenter()
        await nextTick()
        assert.ok(collectText(root).includes('2026-12-01'))
        hitCircles[0].props.onClick({})
        assert.deepEqual(clicked.at(-1), { date: '2026-12-01', name: 'acme/rising-cli' })
        hitCircles[0].props.onMouseleave()
        await nextTick()
        assert.ok(collectText(root).includes('最高第 1 名'))
      }
    })
  }
})

test('TrendProjectEntry 按服务端 risingStar 标记展示或隐藏潜力新星微胶囊', async (t) => {
  const iconsUrl = dataUrl(
    'export const ElIcon = { render() { return null } }, StarFilled = { render() { return null } };',
  )
  const prefetchStubUrl = dataUrl('export function prefetchRoute() {}')
  const languageColorsUrl = await typeScriptModuleUrl(
    new URL('../../src/features/trend/languageColors.ts', import.meta.url),
  )
  const EntryComp = await compileSfcComponent(
    new URL('../../src/features/trend/TrendProjectEntry.vue', import.meta.url),
    'trend-project-entry-rising-test',
    {
      "from 'element-plus'": `from '${iconsUrl}'`,
      "from '@element-plus/icons-vue'": `from '${iconsUrl}'`,
      "from '../../utils/routePrefetch'": `from '${prefetchStubUrl}'`,
      "from './languageColors'": `from '${languageColorsUrl}'`,
      "from './presentation'": `from '${presentationUrl}'`,
    },
  )

  const baseProject = {
    rankNum: 1,
    repositoryId: '9001',
    fullName: 'acme/rising-cli',
    repoUrl: 'https://github.com/acme/rising-cli',
    description: 'Fast CLI',
    primaryLanguage: 'Rust',
    totalStars: 1200,
    starsAdded: 360,
    forksCount: 40,
    license: 'MIT',
    archived: false,
    repoType: 'CODE_PROJECT',
    classificationReason: 'CODE',
    metadataStatus: 'AVAILABLE',
    readmeStatus: 'AVAILABLE',
    insightStatus: 'ANALYZED',
    insightReason: null,
    insight: {
      category: 'DEVTOOLS',
      definition: '轻量命令行工具。',
      painPoint: '痛点',
      comparison: null,
      highlights: [],
      documentedLimitations: [],
      inferredRisks: [],
      trendSignal: null,
      descriptionZh: null,
      analyzedAt: '2026-12-08T02:00:00Z',
      readmeVersion: 'sha',
      model: 'deepseek-chat',
      ruleVersion: 'radar-4',
    },
    presence: null,
  }

  for (const [label, risingStar, expectPill] of [
    ['命中潜力新星展示微胶囊并带增速提示', true, true],
    ['非潜力新星不展示微胶囊', false, false],
  ]) {
    await t.test(label, (st) => {
      const { root } = mountHeadless(st, EntryComp, {
        project: { ...baseProject, risingStar },
        href: '#/trend/2026-12-08/acme/rising-cli',
      })
      const pills = findAll(
        root,
        (n) => typeof n.props?.class === 'string' && n.props.class.split(/\s+/).includes('rising-pill'),
      )
      assert.equal(pills.length > 0, expectPill)
      if (expectPill) {
        assert.ok(collectText(pills[0]).includes('潜力新星'))
        assert.match(pills[0].props.title, /总星 1,200.*本期 \+360.*30%/)
      }
    })
  }
})
