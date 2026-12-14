import assert from 'node:assert/strict'
import test from 'node:test'
import { nextTick, ref } from 'vue'
import {
  collectText,
  compileSfcComponent,
  dataUrl,
  findAll,
  mountHeadless,
  patchGlobal,
  typeScriptModuleUrl,
} from '../helpers/test-runtime.mjs'

async function flushMicrotasks() {
  for (let i = 0; i < 8; i += 1) {
    await Promise.resolve()
  }
}

async function loadTrendReportApi(t, apiRequestImpl) {
  const state = { calls: [], impl: apiRequestImpl }
  patchGlobal(t, '__periodBoardApi', state)
  const fakeIndexUrl = dataUrl(`
    export function isRecord(value) {
      return typeof value === 'object' && value !== null && !Array.isArray(value)
    }
    export class ApiError extends Error {
      constructor(message, status = 0, retryAfterSeconds = undefined) {
        super(message)
        this.status = status
        this.retryAfterSeconds = retryAfterSeconds
      }
    }
    export async function apiRequest(config, decode, token) {
      globalThis.__periodBoardApi.calls.push({ config, token })
      const raw = await globalThis.__periodBoardApi.impl(config, token)
      return decode(raw)
    }
  `)
  const codecUrl = await typeScriptModuleUrl(
    new URL('../../src/api/trendCodec.ts', import.meta.url),
    {
      "'./index'": `'${fakeIndexUrl}'`,
    },
  )
  const reportUrl = await typeScriptModuleUrl(
    new URL('../../src/api/trendReport.ts', import.meta.url),
    {
      "'./index'": `'${fakeIndexUrl}'`,
      "'./trendCodec'": `'${codecUrl}'`,
    },
  )
  const mod = await import(reportUrl)
  return { mod, state }
}

function makeSampleInsight(definition = '用于快速排查网络流量的轻量命令行工具。') {
  return {
    category: 'DEVTOOLS',
    definition,
    painPoint: '解决跨环境抓包配置繁琐问题。',
    comparison: '比传统抓包工具更轻。',
    highlights: ['单文件零依赖'],
    documentedLimitations: ['暂不支持 Windows 内核驱动'],
    inferredRisks: ['社区版本迭代快'],
    trendSignal: '终端效率工具持续升温',
    descriptionZh: '轻量网络排查命令行工具。',
    analyzedAt: '2026-12-14T00:05:00Z',
    readmeVersion: 'a'.repeat(40),
    model: 'deepseek-flash',
    ruleVersion: 'radar-4',
  }
}

function makeReadyWeeklyPayload() {
  return {
    status: 'READY',
    boardType: 'WEEKLY',
    periodKey: '2026-W51',
    capturedAt: '2026-12-14T00:00:00Z',
    publishedAt: '2026-12-14T00:02:00Z',
    sourceUrl: 'https://github.com/trending?since=weekly',
    itemCount: 3,
    reusedInsightCount: 1,
    freshInsightCount: 1,
    newFaceCount: 2,
    availablePeriods: ['2026-W51', '2026-W50'],
    items: [
      {
        rankNum: 1,
        repositoryId: '1001',
        fullName: 'acme/reused-daily',
        repoUrl: 'https://github.com/acme/reused-daily',
        description: 'reused desc',
        primaryLanguage: 'Go',
        totalStars: 5200,
        starsAdded: 1800,
        forksCount: 210,
        seenInDailyArchive: true,
        latestDailyPeriod: '2026-12-12',
        insightStatus: 'REUSED',
        insight: makeSampleInsight('用于加速后端构建的轻量工具。'),
      },
      {
        rankNum: 2,
        repositoryId: '1002',
        fullName: 'acme/slow-burn-fresh',
        repoUrl: 'https://github.com/acme/slow-burn-fresh',
        description: 'slow burn desc',
        primaryLanguage: 'Rust',
        totalStars: 2400,
        starsAdded: 1250,
        forksCount: 95,
        seenInDailyArchive: false,
        latestDailyPeriod: null,
        insightStatus: 'ANALYZED',
        insight: makeSampleInsight('用于本地排查网络流量的命令行工具。'),
      },
      {
        rankNum: 3,
        repositoryId: '1003',
        fullName: 'acme/brief-only-item',
        repoUrl: 'https://github.com/acme/brief-only-item',
        description: 'Pure brief fallback description from GitHub.',
        primaryLanguage: 'Python',
        totalStars: 980,
        starsAdded: 640,
        forksCount: 32,
        seenInDailyArchive: false,
        latestDailyPeriod: null,
        insightStatus: 'BRIEF_ONLY',
        insight: null,
      },
    ],
  }
}

test('官方周/月榜期号校验、格式化与严格解码器边界（表驱动）', async (t) => {
  const { mod, state } = await loadTrendReportApi(t, async () => makeReadyWeeklyPayload())

  const labelCases = [
    { name: '周榜标准期号', type: 'WEEKLY', key: '2026-W05', expected: '2026 第 5 周', valid: true },
    { name: '周榜 51 周', type: 'WEEKLY', key: '2026-W51', expected: '2026 第 51 周', valid: true },
    { name: '月榜标准期号', type: 'MONTHLY', key: '2026-12', expected: '2026 年 12 月', valid: true },
    { name: '空期号默认文案', type: 'WEEKLY', key: null, expected: '最新一周', valid: false },
    { name: '跨周期期号拒绝', type: 'WEEKLY', key: '2026-12', expected: '2026-12', valid: false },
    { name: '非法 13 月拒绝', type: 'MONTHLY', key: '2026-13', expected: '2026-13', valid: false },
  ]
  for (const item of labelCases) {
    await t.test(item.name, () => {
      assert.equal(mod.isTrendPeriodBoardKey(item.type, item.key), item.valid)
      assert.equal(mod.formatPeriodBoardLabel(item.type, item.key), item.expected)
    })
  }

  await t.test('合法周榜响应完整解码，非法来源 URL 被解码器直接拒绝', async () => {
    const decoded = await mod.getTrendPeriodBoard('WEEKLY', '2026-W51')
    assert.equal(decoded.status, 'READY')
    assert.equal(decoded.reusedInsightCount, 1)
    assert.equal(decoded.freshInsightCount, 1)
    assert.equal(decoded.items[2].insightStatus, 'BRIEF_ONLY')
    assert.equal(state.calls[0].config.url, '/trend/period-board')

    state.impl = async () => ({
      ...makeReadyWeeklyPayload(),
      sourceUrl: 'https://evil.example/trending?since=weekly',
    })
    await assert.rejects(() => mod.getTrendPeriodBoard('WEEKLY'), /来源地址不受支持/)
  })

  await t.test('syncTrendPeriodBoard 显式配置 180 秒长超时，避免补齐多篇解读时被 12 秒默认超时误断', async () => {
    const adminCalls = []
    patchGlobal(t, '__periodBoardAdminApi', {
      calls: adminCalls,
      impl: async () => ({
        outcome: 'PUBLISHED',
        message: '已原位补齐',
        summary: {
          boardType: 'WEEKLY',
          periodKey: '2026-W51',
          capturedAt: '2026-12-14T00:00:00Z',
          publishedAt: '2026-12-14T00:05:00Z',
          itemCount: 18,
          reusedInsightCount: 11,
          freshInsightCount: 7,
          newFaceCount: 7,
        },
      }),
    })
    const fakeIdx = dataUrl(`
      export function isRecord(v) { return typeof v === 'object' && v !== null && !Array.isArray(v) }
      export class ApiError extends Error {}
      export async function apiRequest(config, decode, token) {
        globalThis.__periodBoardAdminApi.calls.push({ config, token })
        return decode(await globalThis.__periodBoardAdminApi.impl(config, token))
      }
    `)
    const codecUrl = await typeScriptModuleUrl(
      new URL('../../src/api/trendCodec.ts', import.meta.url),
      { "'./index'": `'${fakeIdx}'` },
    )
    const adminUrl = await typeScriptModuleUrl(
      new URL('../../src/api/trendAdmin.ts', import.meta.url),
      { "'./index'": `'${fakeIdx}'`, "'./trendCodec'": `'${codecUrl}'` },
    )
    const { syncTrendPeriodBoard } = await import(adminUrl)
    const res = await syncTrendPeriodBoard('owner-token', 'WEEKLY')
    assert.equal(res.outcome, 'PUBLISHED')
    assert.equal(adminCalls[0].config.timeout, 180_000)
    assert.equal(adminCalls[0].config.method, 'POST')
  })
})

async function setupPeriodBoardComponents(t, initialResponse) {
  const wakeEpoch = ref(0)
  const state = {
    calls: [],
    handler: async () => initialResponse,
    retryWakeCalls: 0,
  }
  patchGlobal(t, '__pbViewState', state)
  patchGlobal(t, '__pbWakeEpoch', wakeEpoch)

  const fakeApiIndexUrl = dataUrl(`
    export class ApiError extends Error {
      constructor(message, status = 0, retryAfterSeconds = undefined) {
        super(message)
        this.status = status
        this.retryAfterSeconds = retryAfterSeconds
      }
    }
  `)
  const fakeReadinessUrl = dataUrl(`
    export function usesExternalLoginApi() { return false }
  `)
  const fakeWakeStoreUrl = dataUrl(`
    export function useServiceWakeReadyEpoch() { return globalThis.__pbWakeEpoch }
    export function useServiceWakeStore() {
      return { retryWake: async () => { globalThis.__pbViewState.retryWakeCalls += 1; return true } }
    }
  `)
  const fakeTrendUrl = dataUrl(`
    export function formatPeriodBoardLabel(type, key) {
      if (!key) return type === 'WEEKLY' ? '最新一周' : '最新一月'
      return type === 'WEEKLY' ? key.replace('-W', ' 第 ') + ' 周' : key.replace('-', ' 年 ') + ' 月'
    }
    export async function getTrendPeriodBoard(boardType, periodKey) {
      globalThis.__pbViewState.calls.push({ boardType, periodKey })
      return globalThis.__pbViewState.handler(boardType, periodKey)
    }
  `)
  const fakeEpUrl = dataUrl(`
    import { defineComponent, h } from '${import.meta.resolve('vue')}'
    export const ElButton = defineComponent({
      name: 'ElButton',
      props: { loading: Boolean, disabled: Boolean, size: String, type: String, plain: Boolean },
      emits: ['click'],
      setup(props, { slots, emit }) {
        return () => h('button', { disabled: props.disabled, onClick: (e) => emit('click', e) }, slots.default?.())
      },
    })
    export const ElIcon = defineComponent({
      name: 'ElIcon',
      setup(_, { slots }) { return () => h('span', { class: 'el-icon' }, slots.default?.()) },
    })
  `)
  const fakeIconsUrl = dataUrl(`
    import { defineComponent, h } from '${import.meta.resolve('vue')}'
    const Stub = defineComponent({ setup() { return () => h('i') } })
    export const ArrowDown = Stub
    export const ArrowUp = Stub
    export const Right = Stub
    export const StarFilled = Stub
    export const TopRight = Stub
  `)
  const fakeRouterUrl = dataUrl(`
    import { defineComponent, h } from '${import.meta.resolve('vue')}'
    export const RouterLink = defineComponent({
      name: 'RouterLink',
      props: { to: [String, Object] },
      setup(props, { slots }) {
        return () => h('a', { 'data-to': JSON.stringify(props.to) }, slots.default?.())
      },
    })
  `)
  const fakeStarTideUrl = dataUrl(`export const starTide = { route: '/trend', name: 'trend' }`)
  const fakeSkeletonUrl = dataUrl(`
    import { defineComponent, h } from '${import.meta.resolve('vue')}'
    export default defineComponent({ setup() { return () => h('div', { class: 'skeleton' }, 'loading') } })
  `)
  const fakeLangColorsUrl = dataUrl(`export function languageColor() { return '#3178c6' }`)
  const fakePresentationUrl = await typeScriptModuleUrl(
    new URL('../../src/features/trend/presentation.ts', import.meta.url),
  )

  const ViewComp = await compileSfcComponent(
    new URL('../../src/features/trend/TrendPeriodBoardView.vue', import.meta.url),
    'trend-period-board-view',
    {
      "'element-plus'": `'${fakeEpUrl}'`,
      "'@element-plus/icons-vue'": `'${fakeIconsUrl}'`,
      "'../../api/index'": `'${fakeApiIndexUrl}'`,
      "'../../api/loginReadiness'": `'${fakeReadinessUrl}'`,
      "'../../api/trend'": `'${fakeTrendUrl}'`,
      "'../../stores/useServiceWakeStore'": `'${fakeWakeStoreUrl}'`,
      "'./languageColors'": `'${fakeLangColorsUrl}'`,
      "'./presentation'": `'${fakePresentationUrl}'`,
      "'./TrendSkeleton.vue'": `'${fakeSkeletonUrl}'`,
    },
  )
  const ControlComp = await compileSfcComponent(
    new URL('../../src/features/trend/TrendPeriodBoardControl.vue', import.meta.url),
    'trend-period-board-control',
    {
      "'vue-router'": `'${fakeRouterUrl}'`,
      "'element-plus'": `'${fakeEpUrl}'`,
      "'@element-plus/icons-vue'": `'${fakeIconsUrl}'`,
      "'../../api/trend'": `'${fakeTrendUrl}'`,
      "'../../config/starTide'": `'${fakeStarTideUrl}'`,
      "'./presentation'": `'${fakePresentationUrl}'`,
    },
  )
  return { ViewComp, ControlComp, state, wakeEpoch }
}

test('TrendPeriodBoardView 完整呈现复用/新补/原榜简览三层条目、原地展开中文精读与未迁移降级', async (t) => {
  const { ViewComp, state, wakeEpoch } = await setupPeriodBoardComponents(
    t,
    makeReadyWeeklyPayload(),
  )
  const loadedEvents = []
  const mounted = mountHeadless(t, ViewComp, {
    boardType: 'WEEKLY',
    periodKey: '',
    resolveDailyHref: (name, d) => `#/trend/${d}/${name}`,
    onLoaded: (payload) => loadedEvents.push(payload),
  })
  await flushMicrotasks()
  await nextTick()

  const text = collectText(mounted.root)
  assert.match(text, /开源周刊/)
  assert.doesNotMatch(text, /GitHub 官方/)
  assert.doesNotMatch(text, /慢热新面孔/)
  assert.doesNotMatch(text, /站内复用解读|限量新补解读/)
  assert.doesNotMatch(text, /已配中文精读/)
  assert.match(text, /2026 第 51 周/)
  assert.match(text, /本期 3 个项目/)
  assert.match(text, /周榜独有 2 个/)
  assert.match(text, /部分解读暂缺/)
  assert.match(text, /排名 ／ 项目/)
  assert.doesNotMatch(text, /排名 ／ 项目（共/)
  assert.match(text, /原榜简览/)
  assert.match(text, /原榜简介/)
  assert.match(text, /Pure brief fallback description from GitHub/)
  assert.equal(loadedEvents.at(-1)?.periodKey, '2026-W51')

  // 不再渲染「中文精读」快捷筛选按钮；保留「周榜独有」快捷胶囊、语言/分类下拉与空态一键重置。
  const insightFilterBtns = findAll(
    mounted.root,
    (node) =>
      node.tag === 'button' &&
      String(node.props?.class || '').includes('filter-pill') &&
      collectText(node).includes('中文精读'),
  )
  assert.equal(insightFilterBtns.length, 0, '全员精读后不应再保留中文精读筛选胶囊')

  const exclusiveBtn = findAll(
    mounted.root,
    (node) => node.tag === 'button' && collectText(node).includes('周榜独有 2'),
  )[0]
  assert.ok(exclusiveBtn)
  exclusiveBtn.props.onClick()
  await nextTick()
  assert.match(collectText(mounted.root), /筛选后 2 \/ 3 条 · 保留来源排名/)
  assert.doesNotMatch(collectText(mounted.root), /acme\/reused-daily/)

  // 叠加编程语言 Rust 精准命中周榜独有新补条目。
  const langSelect = findAll(
    mounted.root,
    (node) => node.tag === 'select' && node.props?.['aria-label'] === '按编程语言筛选',
  )[0]
  assert.ok(langSelect)
  langSelect.props.onChange({ target: { value: 'Rust' } })
  await nextTick()
  assert.match(collectText(mounted.root), /筛选后 1 \/ 3 条 · 保留来源排名/)
  assert.match(collectText(mounted.root), /acme\/slow-burn-fresh/)
  assert.doesNotMatch(collectText(mounted.root), /acme\/brief-only-item/)

  // 叠加不匹配的语言筛选 → 展示「查看全部」零死胡同兜底并一键清空。
  langSelect.props.onChange({ target: { value: 'Go' } })
  await nextTick()
  assert.match(collectText(mounted.root), /本期没有符合条件的项目/)
  const emptyResetBtn = findAll(
    mounted.root,
    (node) => node.tag === 'button' && collectText(node).includes('查看全部'),
  )[0]
  assert.ok(emptyResetBtn)
  emptyResetBtn.props.onClick()
  await nextTick()
  assert.match(collectText(mounted.root), /acme\/reused-daily/)
  assert.doesNotMatch(collectText(mounted.root), /筛选后/)

  // 点击未上日榜但已补解读的慢热新面孔，原地展开完整中文精读内容，再点一次收起。
  assert.doesNotMatch(collectText(mounted.root), /解决跨环境抓包配置繁琐问题/)
  const freshToggleBtns = findAll(
    mounted.root,
    (node) => node.tag === 'button' && String(node.props?.class || '').includes('repo-toggle-btn'),
  )
  assert.equal(freshToggleBtns.length, 1, '未上日榜的新补解读项目应提供原地展开精读按钮')
  freshToggleBtns[0].props.onClick()
  await nextTick()
  assert.match(collectText(mounted.root), /解决跨环境抓包配置繁琐问题/)
  assert.match(collectText(mounted.root), /单文件零依赖/)
  freshToggleBtns[0].props.onClick()
  await nextTick()
  assert.doesNotMatch(collectText(mounted.root), /解决跨环境抓包配置繁琐问题/)

  // 模拟先出错、再唤醒自动联动补刷为 BOARD_UNAVAILABLE 温和提示。
  state.handler = async () => {
    throw new Error('offline')
  }
  const errMounted = mountHeadless(t, ViewComp, {
    boardType: 'MONTHLY',
    periodKey: '',
    resolveDailyHref: () => '#',
  })
  await flushMicrotasks()
  await nextTick()
  assert.match(collectText(errMounted.root), /开源月刊/)
  assert.match(collectText(errMounted.root), /暂时无法读取周期榜/)

  state.handler = async () => ({
    ...makeReadyWeeklyPayload(),
    status: 'BOARD_UNAVAILABLE',
    boardType: 'MONTHLY',
    periodKey: null,
    items: [],
  })
  wakeEpoch.value += 1
  await flushMicrotasks()
  await nextTick()
  assert.match(collectText(errMounted.root), /尚未启用/)
})

test('TrendPeriodBoardControl 按当前期归档与 006 迁移状态正确控制按钮并派发同步事件', async (t) => {
  const { ControlComp } = await setupPeriodBoardComponents(t, makeReadyWeeklyPayload())
  const synced = []
  const mounted = mountHeadless(t, ControlComp, {
    status: {
      tableAvailable: true,
      moduleEnabled: true,
      autoEnabled: true,
      autoConfigured: true,
      schedulePaused: false,
      maxNewInsightsPerRun: 25,
      currentWeeklyPeriod: '2026-W51',
      currentMonthlyPeriod: '2026-12',
      latestWeekly: {
        boardType: 'WEEKLY',
        periodKey: '2026-W51',
        capturedAt: '2026-12-14T00:00:00Z',
        publishedAt: '2026-12-14T00:01:00Z',
        itemCount: 24,
        reusedInsightCount: 19,
        freshInsightCount: 5,
        newFaceCount: 6,
      },
      latestMonthly: null,
    },
    busy: false,
    syncingType: null,
    error: '',
    note: '',
    onSync: (boardType) => synced.push(boardType),
  })
  await nextTick()

  const text = collectText(mounted.root)
  assert.match(text, /周\/月榜同步/)
  assert.match(text, /GitHub Trending 周\/月榜/)
  assert.doesNotMatch(text, /官方周榜|官方月榜/)
  assert.match(text, /自动采编运行中/)
  assert.match(text, /全员补齐（≤ 25 仓）/)
  assert.match(text, /周榜独有 6/)
  assert.match(text, /周榜 1\/1 · 月榜 0\/1/)
  const links = findAll(mounted.root, (node) => node.tag === 'a')
  assert.equal(links.length, 2, '应提供查看周榜与查看月榜两个直达阅读页链接')
  assert.match(String(links[0].props?.['data-to']), /"board":"weekly"/)
  assert.match(String(links[1].props?.['data-to']), /"board":"monthly"/)
  const buttons = findAll(mounted.root, (node) => node.tag === 'button')
  const weeklyBtn = buttons.find((b) => collectText(b).includes('本周已归档'))
  const monthlyBtn = buttons.find((b) => collectText(b).includes('立即采编本月榜'))
  assert.equal(Boolean(weeklyBtn?.props?.disabled), true, '本周已归档且全员齐全时按钮必须禁用防重复操作')
  assert.equal(Boolean(monthlyBtn?.props?.disabled), false, '本月未归档时按钮可点击')
  monthlyBtn.props.onClick()
  assert.deepEqual(synced, ['MONTHLY'])

  // 验证当期已归档但存在缺稿时，按钮自动解锁为「补齐缺稿（N 篇）」并可触发原位补齐。
  const backfillSynced = []
  const partialMounted = mountHeadless(t, ControlComp, {
    status: {
      tableAvailable: true,
      moduleEnabled: true,
      autoEnabled: false,
      autoConfigured: false,
      schedulePaused: false,
      maxNewInsightsPerRun: 25,
      currentWeeklyPeriod: '2026-W51',
      currentMonthlyPeriod: '2026-12',
      latestWeekly: {
        boardType: 'WEEKLY',
        periodKey: '2026-W51',
        capturedAt: '2026-12-14T00:00:00Z',
        publishedAt: '2026-12-14T00:01:00Z',
        itemCount: 18,
        reusedInsightCount: 11,
        freshInsightCount: 5,
        newFaceCount: 7,
      },
      latestMonthly: {
        boardType: 'MONTHLY',
        periodKey: '2026-12',
        capturedAt: '2026-12-14T00:00:00Z',
        publishedAt: '2026-12-14T00:01:00Z',
        itemCount: 16,
        reusedInsightCount: 8,
        freshInsightCount: 5,
        newFaceCount: 9,
      },
    },
    busy: false,
    syncingType: null,
    error: '',
    note: '',
    onSync: (boardType) => backfillSynced.push(boardType),
  })
  await nextTick()
  const partialText = collectText(partialMounted.root)
  assert.match(partialText, /尚缺 2 篇解读/)
  assert.match(partialText, /尚缺 3 篇解读/)
  const partialBtns = findAll(partialMounted.root, (node) => node.tag === 'button')
  const backfillWeeklyBtn = partialBtns.find((b) => collectText(b).includes('补齐缺稿（2 篇）'))
  const backfillMonthlyBtn = partialBtns.find((b) => collectText(b).includes('补齐缺稿（3 篇）'))
  assert.ok(backfillWeeklyBtn && !backfillWeeklyBtn.props?.disabled, '周榜有缺稿时应允许点击补齐缺稿')
  assert.ok(backfillMonthlyBtn && !backfillMonthlyBtn.props?.disabled, '月榜有缺稿时应允许点击补齐缺稿')
  backfillWeeklyBtn.props.onClick()
  backfillMonthlyBtn.props.onClick()
  assert.deepEqual(backfillSynced, ['WEEKLY', 'MONTHLY'])

  // 验证未迁移 006 时禁用同步按钮并给出清晰迁移提示。
  const unmigrated = mountHeadless(t, ControlComp, {
    status: {
      tableAvailable: false,
      moduleEnabled: true,
      autoEnabled: false,
      autoConfigured: true,
      schedulePaused: false,
      maxNewInsightsPerRun: 0,
      currentWeeklyPeriod: '2026-W51',
      currentMonthlyPeriod: '2026-12',
      latestWeekly: null,
      latestMonthly: null,
    },
    busy: false,
    syncingType: null,
    error: '',
    note: '',
  })
  await nextTick()
  assert.match(collectText(unmigrated.root), /待迁移 006/)
  assert.match(collectText(unmigrated.root), /006_trend_period_boards\.sql/)
  const syncBtns = findAll(
    unmigrated.root,
    (node) => node.tag === 'button' && collectText(node).includes('采编'),
  )
  assert.equal(syncBtns.length, 2)
  assert.ok(syncBtns.every((b) => Boolean(b.props?.disabled)))

  // 验证本地仅手动环境（autoConfigured=false）清晰提示生产自动排期，避免误判。
  const localManual = mountHeadless(t, ControlComp, {
    status: {
      tableAvailable: true,
      moduleEnabled: true,
      autoEnabled: false,
      autoConfigured: false,
      schedulePaused: false,
      maxNewInsightsPerRun: 25,
      currentWeeklyPeriod: '2026-W51',
      currentMonthlyPeriod: '2026-12',
      latestWeekly: null,
      latestMonthly: null,
    },
    busy: false,
    syncingType: null,
    error: '',
    note: '',
  })
  await nextTick()
  const localText = collectText(localManual.root)
  assert.match(localText, /本地仅手动/)
  assert.match(localText, /生产周一 07:00 \/ 1 日 07:15 自动/)
})
