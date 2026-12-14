import assert from 'node:assert/strict'
import test from 'node:test'
import { nextTick, reactive, ref } from 'vue'
import {
  collectText,
  compileSfcComponent,
  dataUrl,
  findAll,
  mountHeadless,
  patchGlobal,
  typeScriptModuleUrl,
} from '../helpers/test-runtime.mjs'

function makeJob(patch = {}) {
  return {
    jobId: '11111111-2222-4333-8444-555555555555',
    state: 'SUCCEEDED',
    phase: 'DONE',
    aiRequested: true,
    createdAt: '2026-12-14T00:00:00Z',
    startedAt: '2026-12-14T00:00:02Z',
    completedAt: '2026-12-14T00:01:00Z',
    deadline: '2026-12-14T00:30:00Z',
    reportId: 'aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee',
    reason: null,
    trigger: 'SCHEDULED',
    summary: {
      total: 16,
      generated: 10,
      reused: 4,
      stale: 2,
      skipped: 0,
      missing: 0,
      rejected: 0,
      pending: 0,
      readmeAvailable: 16,
      eligible: 16,
      currentEligible: 16,
      missingDescription: 0,
    },
    ...patch,
  }
}

test('ownerConsole 纯函数：解析 ?tab= 分区参数与推导 4 格顶部状态速览带（表驱动）', async (t) => {
  const modUrl = await typeScriptModuleUrl(
    new URL('../../src/features/trend/ownerConsole.ts', import.meta.url),
  )
  const { resolveOwnerConsoleTab, buildOwnerOverviewCards } = await import(modUrl)

  await t.test('resolveOwnerConsoleTab 仅放行白名单分区，异常值回落 publish', () => {
    const cases = [
      [undefined, 'publish'],
      ['', 'publish'],
      ['publish', 'publish'],
      ['schedule', 'schedule'],
      ['moderation', 'moderation'],
      ['unknown', 'publish'],
      [['schedule'], 'publish'],
    ]
    for (const [input, expected] of cases) {
      assert.equal(resolveOwnerConsoleTab(input), expected)
    }
  })

  const overviewCases = [
    {
      name: '全量就绪且存在待核查项：内容治理卡暖色告警并给出「去处理」入口',
      input: {
        job: makeJob(),
        scheduleStatus: {
          moduleEnabled: true,
          jobsEnabled: true,
          scheduleEnabled: true,
          schedulePaused: false,
          catchUpToday: false,
          briefingAutoEnabled: true,
          aiReady: true,
          dailyTime: '06:30',
          retryDelayMinutes: 45,
          todayDate: '2026-12-14',
          todayStatus: 'PUBLISHED_AUTO',
          todayPublished: true,
          recentJobs: [],
        },
        periodBoardStatus: {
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
            itemCount: 18,
            reusedInsightCount: 12,
            freshInsightCount: 6,
            newFaceCount: 7,
          },
          latestMonthly: {
            boardType: 'MONTHLY',
            periodKey: '2026-12',
            capturedAt: '2026-12-14T00:00:00Z',
            publishedAt: '2026-12-14T00:01:00Z',
            itemCount: 16,
            reusedInsightCount: 10,
            freshInsightCount: 6,
            newFaceCount: 9,
          },
        },
        pendingModerationCount: 2,
        moderationAvailable: true,
      },
      expectValues: ['今日已自动发布', '双榜齐全', '运行中', '2 项待核查'],
      expectModerationAlert: true,
    },
    {
      name: '任务进行中 + 周榜缺 2 篇 + 调度急停暂停 + 0 待核查',
      input: {
        job: makeJob({ state: 'RUNNING', phase: 'ANALYZING' }),
        scheduleStatus: {
          moduleEnabled: true,
          jobsEnabled: true,
          scheduleEnabled: true,
          schedulePaused: true,
          catchUpToday: false,
          briefingAutoEnabled: false,
          aiReady: true,
          dailyTime: '06:30',
          retryDelayMinutes: 45,
          todayDate: '2026-12-14',
          todayStatus: 'PAUSED',
          todayPublished: false,
          recentJobs: [],
        },
        periodBoardStatus: {
          tableAvailable: true,
          moduleEnabled: true,
          autoEnabled: false,
          autoConfigured: false,
          schedulePaused: true,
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
            reusedInsightCount: 10,
            freshInsightCount: 6,
            newFaceCount: 9,
          },
        },
        pendingModerationCount: 0,
        moderationAvailable: true,
      },
      expectValues: ['正在更新', '尚缺 2 篇解读', '已暂停', '暂无待核查'],
      expectModerationAlert: false,
    },
    {
      name: '旧库未迁 006/007 时优雅降级显示迁移提示',
      input: {
        job: null,
        scheduleStatus: null,
        periodBoardStatus: {
          tableAvailable: false,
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
        pendingModerationCount: 0,
        moderationAvailable: false,
      },
      expectValues: ['读取中', '待迁 006 表', '读取中', '待迁 007 表'],
      expectModerationAlert: false,
    },
    {
      name: '凌晨跨零点未到每日自动窗口（WAITING_WINDOW）：清晰标明自动时间与可随时手动先发',
      input: {
        job: makeJob(),
        scheduleStatus: {
          moduleEnabled: true,
          jobsEnabled: true,
          scheduleEnabled: true,
          schedulePaused: false,
          catchUpToday: false,
          briefingAutoEnabled: true,
          aiReady: true,
          dailyTime: '06:30',
          retryDelayMinutes: 45,
          todayDate: '2026-12-15',
          todayStatus: 'WAITING_WINDOW',
          todayPublished: false,
          recentJobs: [],
        },
        periodBoardStatus: null,
        pendingModerationCount: 0,
        moderationAvailable: true,
      },
      expectValues: ['待 06:30 自动更新', '读取中', '运行中', '暂无待核查'],
      expectHints: ['2026-12-15 · 可随时手动先发'],
      expectModerationAlert: false,
    },
  ]

  for (const item of overviewCases) {
    await t.test(item.name, () => {
      const cards = buildOwnerOverviewCards(item.input)
      assert.equal(cards.length, 4)
      assert.deepEqual(
        cards.map((c) => c.value),
        item.expectValues,
      )
      if (item.expectHints) {
        assert.equal(cards[0].hint, item.expectHints[0])
      }
      assert.equal(Boolean(cards[3].alert), item.expectModerationAlert)
    })
  }
})

test('TrendTaskProgress.vue 可折叠模式：空闲收薄为摘要条，运行/失败自动展开，支持点开与联动展开', async (t) => {
  const fakeRouter = dataUrl(`
    import { h } from '${import.meta.resolve('vue')}'
    export const RouterLink = {
      props: ['to'],
      render() {
        return h('a', { href: typeof this.to === 'string' ? this.to : '' }, this.$slots.default?.())
      },
    }
  `)
  const fakeEl = dataUrl(`
    import { h } from '${import.meta.resolve('vue')}'
    export const ElButton = {
      props: ['disabled'],
      emits: ['click'],
      render() {
        return h('button', { disabled: this.disabled, onClick: () => this.$emit('click') }, this.$slots.default?.())
      },
    }
    export const ElIcon = { render() { return null } }
  `)
  const fakeIcons = dataUrl(`
    const icon = { render() { return null } }
    export const ArrowDown = icon
    export const ArrowUp = icon
    export const Clock = icon
    export const Collection = icon
    export const MagicStick = icon
    export const Promotion = icon
    export const Right = icon
  `)
  const fakeConfig = dataUrl(`export const starTide = { route: '/star-tide' }`)
  const fakePres = dataUrl(`
    export function trendTime() { return '12月14日 08:00' }
    export function shortTrendDate(v) {
      const [, m, d] = v.split('-')
      return Number(m) + '月' + Number(d) + '日'
    }
  `)

  const Comp = await compileSfcComponent(
    new URL('../../src/features/trend/TrendTaskProgress.vue', import.meta.url),
    'trend-task-progress-collapsible-test',
    {
      "'vue-router'": `'${fakeRouter}'`,
      "'element-plus'": `'${fakeEl}'`,
      "'@element-plus/icons-vue'": `'${fakeIcons}'`,
      "'../../config/starTide'": `'${fakeConfig}'`,
      "'./presentation'": `'${fakePres}'`,
    },
  )

  const cases = [
    {
      name: '已发布空闲态默认收薄为一行摘要，点击「展开详情」展示步骤条后再点「收起详情」收回',
      props: { job: makeJob(), tracking: true, busy: false, waiting: false, error: '', note: '' },
      expectInitialCompact: true,
      testToggle: true,
    },
    {
      name: '无历史任务空闲态默认收薄，提示点击右上角更新',
      props: { job: null, tracking: false, busy: false, waiting: false, error: '', note: '' },
      expectInitialCompact: true,
      testToggle: false,
    },
    {
      name: '任务执行中（RUNNING）自动展开完整步骤条且隐藏收起按钮',
      props: {
        job: makeJob({ state: 'RUNNING', phase: 'ANALYZING' }),
        tracking: true,
        busy: false,
        waiting: false,
        error: '',
        note: '',
      },
      expectInitialCompact: false,
      testToggle: false,
    },
    {
      name: '携带 expandTrigger > 0 重新挂载时自动展开步骤条（覆盖从自动调度点选历史任务切回场景）',
      props: {
        job: makeJob(),
        tracking: true,
        busy: false,
        waiting: false,
        error: '',
        note: '',
        expandTrigger: 1,
      },
      expectInitialCompact: false,
      testToggle: false,
    },
    {
      name: '跨自然日展示前一天已完成任务时，标题自动标注为「最近一次任务（12月14日）」消除与今日未发布冲突',
      props: {
        job: makeJob({ createdAt: '2026-12-13T22:30:00Z' }),
        tracking: true,
        busy: false,
        waiting: false,
        error: '',
        note: '',
        todayDate: '2026-12-15',
      },
      expectInitialCompact: true,
      expectTitle: '最近一次任务（12月14日）',
      testToggle: false,
    },
    {
      name: '任务失败（FAILED）自动展开完整步骤条以便排查原因',
      props: {
        job: makeJob({ state: 'FAILED', phase: 'COLLECTING', reason: 'EXECUTION_FAILED' }),
        tracking: true,
        busy: false,
        waiting: false,
        error: '',
        note: '',
      },
      expectInitialCompact: false,
      testToggle: false,
    },
  ]

  for (const item of cases) {
    await t.test(item.name, async (st) => {
      const { root } = mountHeadless(st, Comp, {
        ...item.props,
        collapsible: true,
      })
      await nextTick()

      const hasStepsInitially = findAll(root, (n) => n.tag === 'ol').length > 0
      assert.equal(hasStepsInitially, !item.expectInitialCompact)
      if (item.expectTitle) {
        const h2 = findAll(root, (n) => n.tag === 'h2')[0]
        assert.equal(collectText(h2).trim(), item.expectTitle)
      }

      if (item.testToggle) {
        const toggleBtn = findAll(
          root,
          (n) => n.tag === 'button' && String(n.props.class ?? '').includes('collapse-toggle'),
        )[0]
        assert.ok(toggleBtn, '收薄态应渲染展开详情按钮')
        assert.match(collectText(toggleBtn), /展开详情/)

        toggleBtn.props.onClick()
        await nextTick()
        assert.equal(findAll(root, (n) => n.tag === 'ol').length, 1)
        assert.match(collectText(toggleBtn), /收起详情/)

        toggleBtn.props.onClick()
        await nextTick()
        assert.equal(findAll(root, (n) => n.tag === 'ol').length, 0)
      }
    })
  }
})

test('TrendOwnerView.vue 3 分区底线导航、?tab= 深链与历史任务联动切回展开', async (t) => {
  const route = reactive({ query: {} })
  const pushedQueries = []
  const selectedJobs = []
  const mockRouter = {
    push(location) {
      pushedQueries.push(location.query)
      route.query = { ...location.query }
      return Promise.resolve()
    },
  }
  const ownerState = {
    allowed: ref(true),
    job: ref(makeJob()),
    briefing: ref(null),
    briefingPeriodKey: ref(undefined),
    scheduleStatus: ref({
      moduleEnabled: true,
      jobsEnabled: true,
      scheduleEnabled: true,
      schedulePaused: false,
      catchUpToday: false,
      briefingAutoEnabled: true,
      aiReady: true,
      dailyTime: '06:30',
      retryDelayMinutes: 45,
      todayDate: '2026-12-14',
      todayStatus: 'PUBLISHED_AUTO',
      todayPublished: true,
      recentJobs: [makeJob()],
    }),
    periodBoardStatus: ref({
      tableAvailable: true,
      moduleEnabled: true,
      autoEnabled: true,
      autoConfigured: true,
      schedulePaused: false,
      maxNewInsightsPerRun: 25,
      currentWeeklyPeriod: '2026-W51',
      currentMonthlyPeriod: '2026-12',
      latestWeekly: null,
      latestMonthly: null,
    }),
    moderationList: ref({
      tableAvailable: true,
      pendingCount: 1,
      blockedCount: 0,
      approvedCount: 0,
      status: 'PENDING_REVIEW',
      page: 1,
      size: 20,
      total: 1,
      hasMore: false,
      items: [],
    }),
    moderationStatus: ref('PENDING_REVIEW'),
    intent: ref(null),
    knownJobId: ref('11111111-2222-4333-8444-555555555555'),
    jobBusy: ref(false),
    briefingBusy: ref(false),
    briefingRechecking: ref(false),
    scheduleBusy: ref(false),
    scheduleToggling: ref(false),
    briefingGenerating: ref(false),
    periodBoardBusy: ref(false),
    periodBoardSyncingType: ref(null),
    moderationBusy: ref(false),
    moderationScanning: ref(false),
    moderationActingKey: ref(null),
    jobError: ref(''),
    briefingError: ref(''),
    scheduleError: ref(''),
    periodBoardError: ref(''),
    moderationError: ref(''),
    submissionNote: ref(''),
    briefingNote: ref(''),
    periodBoardNote: ref(''),
    moderationNote: ref(''),
    active: ref(false),
    waiting: ref(false),
    jobQueryWaiting: ref(false),
    briefingWaiting: ref(false),
    refreshJob: () => {},
    selectJob: (id) => {
      selectedJobs.push(id)
    },
    submit: () => {},
    refreshBriefing: () => {},
    refreshScheduleStatus: () => {},
    toggleSchedulePaused: () => Promise.resolve(true),
    generateBriefing: () => {},
    refreshPeriodBoardStatus: () => {},
    syncPeriodBoard: () => {},
    refreshModerationList: () => {},
    decideModerationRepo: () => Promise.resolve(true),
    scanExistingModerationRepos: () => {},
  }
  patchGlobal(t, '__ownerViewRoute', route)
  patchGlobal(t, '__ownerViewRouter', mockRouter)
  patchGlobal(t, '__ownerViewUseTrendOwner', ownerState)

  const fakeRouter = dataUrl(`
    import { h } from '${import.meta.resolve('vue')}'
    export const RouterLink = {
      props: ['to'],
      render() {
        return h('a', { href: typeof this.to === 'string' ? this.to : '' }, this.$slots.default?.())
      },
    }
    export function useRoute() { return globalThis.__ownerViewRoute }
    export function useRouter() { return globalThis.__ownerViewRouter }
  `)
  const fakeEl = dataUrl(`
    import { h } from '${import.meta.resolve('vue')}'
    export const ElButton = {
      props: ['disabled', 'loading'],
      emits: ['click'],
      render() {
        return h('button', { disabled: this.disabled, onClick: () => this.$emit('click') }, this.$slots.default?.())
      },
    }
    export const ElIcon = { render() { return null } }
  `)
  const fakeIcons = dataUrl(`
    const icon = { render() { return null } }
    export const Back = icon
    export const Refresh = icon
    export const Right = icon
  `)
  const fakeConfig = dataUrl(`export const starTide = { route: '/star-tide' }`)
  const fakeTaskStub = dataUrl(`
    import { h } from '${import.meta.resolve('vue')}'
    export default {
      name: 'TrendTaskProgress',
      props: ['collapsible', 'expandTrigger'],
      render() {
        return h('div', {
          class: 'stub-task-progress',
          'data-collapsible': String(this.collapsible),
          'data-expand-trigger': String(this.expandTrigger),
        }, 'stub-task')
      },
    }
  `)
  const fakeScheduleStub = dataUrl(`
    import { h } from '${import.meta.resolve('vue')}'
    export default {
      name: 'TrendScheduleCard',
      emits: ['selectJob'],
      render() {
        return h('div', { class: 'stub-schedule-card' }, [
          h('button', {
            class: 'pick-history-btn',
            onClick: () => this.$emit('selectJob', '22222222-2222-4333-8444-555555555555'),
          }, '选历史任务'),
        ])
      },
    }
  `)
  const fakeBriefingStub = dataUrl(`
    import { h } from '${import.meta.resolve('vue')}'
    export default { render() { return h('div', { class: 'stub-briefing' }, 'stub-briefing') } }
  `)
  const fakePeriodStub = dataUrl(`
    import { h } from '${import.meta.resolve('vue')}'
    export default { render() { return h('div', { class: 'stub-period' }, 'stub-period') } }
  `)
  const fakeModerationStub = dataUrl(`
    import { h } from '${import.meta.resolve('vue')}'
    export default { render() { return h('div', { class: 'stub-moderation' }, '内容治理工作台') } }
  `)
  const ownerConsoleUrl = await typeScriptModuleUrl(
    new URL('../../src/features/trend/ownerConsole.ts', import.meta.url),
  )
  const fakeUseOwner = dataUrl(`export function useTrendOwner() { return globalThis.__ownerViewUseTrendOwner }`)
  const fakeLoginReadiness = dataUrl(`export function usesExternalLoginApi() { return false }`)
  const fakeAccountUi = dataUrl(`export function useAccountUiStore() { return { openLogin() {} } }`)
  const fakeServiceWake = dataUrl(`export function useServiceWakeStore() { return { isWaking: false, retryWake: async () => true } }`)
  const fakeUserStore = dataUrl(`export function useUserStore() { return { status: 'authenticated', isLoggedIn: true, requiresPasswordChange: false, user: { role: 'OWNER' } } }`)

  const Comp = await compileSfcComponent(
    new URL('../../src/views/TrendOwnerView.vue', import.meta.url),
    'trend-owner-view-tabs-test',
    {
      "'vue-router'": `'${fakeRouter}'`,
      "'element-plus'": `'${fakeEl}'`,
      "'@element-plus/icons-vue'": `'${fakeIcons}'`,
      "'../config/starTide'": `'${fakeConfig}'`,
      "'../features/trend/TrendTaskProgress.vue'": `'${fakeTaskStub}'`,
      "'../features/trend/TrendScheduleCard.vue'": `'${fakeScheduleStub}'`,
      "'../features/trend/TrendBriefingControl.vue'": `'${fakeBriefingStub}'`,
      "'../features/trend/TrendPeriodBoardControl.vue'": `'${fakePeriodStub}'`,
      "'../features/trend/TrendModerationPanel.vue'": `'${fakeModerationStub}'`,
      "'../features/trend/ownerConsole'": `'${ownerConsoleUrl}'`,
      "'../features/trend/useTrendOwner'": `'${fakeUseOwner}'`,
      "'../api/loginReadiness'": `'${fakeLoginReadiness}'`,
      "'../stores/useAccountUiStore'": `'${fakeAccountUi}'`,
      "'../stores/useServiceWakeStore'": `'${fakeServiceWake}'`,
      "'../stores/useUserStore'": `'${fakeUserStore}'`,
    },
  )

  const { root } = mountHeadless(t, Comp)
  await nextTick()

  // 1. 默认落在「日常发布」Tab：展示 3 个底线标签（内容治理带 1 项待核查徽标）、4 格速览、可折叠任务卡。
  const tabs = findAll(root, (n) => n.tag === 'button' && n.props.role === 'tab')
  assert.deepEqual(
    tabs.map((b) => collectText(b).replace(/\s+/g, '')),
    ['日常发布', '自动调度', '内容治理1'],
  )
  assert.equal(tabs[0].props['aria-selected'], true)
  assert.equal(findAll(root, (n) => String(n.props.class ?? '').includes('overview-card')).length, 4)
  assert.equal(findAll(root, (n) => String(n.props.class ?? '').includes('stub-task-progress')).length, 1)
  assert.equal(findAll(root, (n) => String(n.props.class ?? '').includes('stub-schedule-card')).length, 0)

  // 2. 点击「自动调度」Tab 切入 Tab 2 并同步写入 ?tab=schedule。
  tabs[1].props.onClick()
  await nextTick()
  assert.equal(route.query.tab, 'schedule')
  assert.equal(findAll(root, (n) => String(n.props.class ?? '').includes('stub-schedule-card')).length, 1)
  assert.equal(findAll(root, (n) => String(n.props.class ?? '').includes('stub-task-progress')).length, 0)

  // 3. 在自动调度中点击历史任务记录：调用 selectJob、自动切回「日常发布」并递增 expandTrigger。
  const pickHistoryBtn = findAll(
    root,
    (n) => n.tag === 'button' && String(n.props.class ?? '').includes('pick-history-btn'),
  )[0]
  assert.ok(pickHistoryBtn)
  pickHistoryBtn.props.onClick()
  await nextTick()
  assert.deepEqual(selectedJobs, ['22222222-2222-4333-8444-555555555555'])
  assert.equal(route.query.tab, undefined)
  const taskStub = findAll(root, (n) => String(n.props.class ?? '').includes('stub-task-progress'))[0]
  assert.ok(taskStub)
  assert.equal(taskStub.props['data-collapsible'], 'true')
  assert.equal(taskStub.props['data-expand-trigger'], '1')

  // 4. 键盘方向键 End 直达「内容治理」Tab。
  let prevented = false
  tabs[0].props.onKeydown({ key: 'End', preventDefault: () => { prevented = true } })
  await nextTick()
  assert.equal(prevented, true)
  assert.equal(route.query.tab, 'moderation')
  assert.match(collectText(root), /内容治理工作台/)
  assert.ok(pushedQueries.length >= 3)
})
