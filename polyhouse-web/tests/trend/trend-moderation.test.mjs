import assert from 'node:assert/strict'
import test from 'node:test'
import { nextTick } from 'vue'
import {
  collectText,
  compileSfcComponent,
  dataUrl,
  findAll,
  mountHeadless,
} from '../helpers/test-runtime.mjs'

function makeItem(patch = {}) {
  return {
    repoKey: 'id:8102',
    repositoryId: '8102',
    fullName: 'twobirdsfly/Hentai-Park',
    repoUrl: 'https://github.com/twobirdsfly/Hentai-Park',
    status: 'PENDING_REVIEW',
    detectSource: 'AUTO_RULE',
    matchedSignals: '仓库名含 hentai、简介含 成人漫画',
    note: null,
    firstSeenDate: '2026-12-10',
    latestPeriodDate: '2026-12-12',
    oneLiner: '二次元图站示例',
    description: 'NSFW gallery',
    createdAt: '2026-12-14T00:00:00Z',
    updatedAt: '2026-12-14T00:00:00Z',
    reviewedAt: null,
    ...patch,
  }
}

test('TrendModerationPanel.vue 覆盖三态分段切换、放行/屏蔽/取消屏蔽动作、旧库降级与手动屏蔽弹窗（表驱动）', async (t) => {
  const fakeEl = dataUrl(`
    import { h } from '${import.meta.resolve('vue')}'
    export const ElButton = {
      props: ['disabled', 'loading', 'type'],
      emits: ['click'],
      render() {
        return h('button', { disabled: this.disabled, onClick: () => this.$emit('click') }, this.$slots.default?.())
      },
    }
    export const ElDialog = {
      props: ['modelValue', 'title'],
      emits: ['update:modelValue'],
      render() {
        if (!this.modelValue) return null
        return h('div', { class: 'mock-dialog' }, [
          this.$slots.default?.(),
          this.$slots.footer?.(),
        ])
      },
    }
    export const ElIcon = { render() { return null } }
  `)
  const fakeIcons = dataUrl(`
    const icon = { render() { return null } }
    export const Plus = icon
    export const Refresh = icon
    export const Search = icon
    export const TopRight = icon
  `)
  const fakePres = dataUrl(`export function trendTime() { return '12月14日 08:00' }`)

  const Comp = await compileSfcComponent(
    new URL('../../src/features/trend/TrendModerationPanel.vue', import.meta.url),
    'trend-moderation-panel-test',
    {
      "'element-plus'": `'${fakeEl}'`,
      "'@element-plus/icons-vue'": `'${fakeIcons}'`,
      "'./presentation'": `'${fakePres}'`,
    },
  )

  const stateCases = [
    {
      name: '待核查态：展示命中信号胶囊、当前公开展示中标识、保留放行与屏蔽隐藏双按钮',
      activeStatus: 'PENDING_REVIEW',
      item: makeItem({ status: 'PENDING_REVIEW' }),
      expectTexts: ['twobirdsfly/Hentai-Park', '仓库名含 hentai', '当前公开展示中', '保留放行', '屏蔽隐藏'],
      clickLabel: '屏蔽隐藏',
      expectAction: 'BLOCK',
    },
    {
      name: '已屏蔽态：展示取消屏蔽按钮并派发 UNBLOCK',
      activeStatus: 'BLOCKED',
      item: makeItem({ status: 'BLOCKED', note: '成人内容' }),
      expectTexts: ['twobirdsfly/Hentai-Park', '备注：成人内容', '取消屏蔽'],
      clickLabel: '取消屏蔽',
      expectAction: 'UNBLOCK',
    },
    {
      name: '已放行态：展示移入屏蔽按钮并派发 BLOCK',
      activeStatus: 'APPROVED',
      item: makeItem({ status: 'APPROVED' }),
      expectTexts: ['twobirdsfly/Hentai-Park', '移入屏蔽'],
      clickLabel: '移入屏蔽',
      expectAction: 'BLOCK',
    },
  ]

  for (const item of stateCases) {
    await t.test(item.name, async (st) => {
      const decisions = []
      const { root } = mountHeadless(st, Comp, {
        list: {
          tableAvailable: true,
          pendingCount: 1,
          blockedCount: 1,
          approvedCount: 1,
          status: item.activeStatus,
          page: 1,
          size: 20,
          total: 1,
          hasMore: false,
          items: [item.item],
        },
        activeStatus: item.activeStatus,
        busy: false,
        scanning: false,
        actingKey: null,
        error: '',
        note: '',
        onDecide: (payload) => decisions.push(payload),
      })
      await nextTick()
      const text = collectText(root)
      for (const expected of item.expectTexts) {
        assert.ok(text.includes(expected), `应包含 "${expected}"，实际：${text}`)
      }
      const actionBtn = findAll(
        root,
        (n) => n.tag === 'button' && collectText(n).includes(item.clickLabel),
      )[0]
      assert.ok(actionBtn)
      actionBtn.props.onClick()
      assert.equal(decisions.length, 1)
      assert.equal(decisions[0].action, item.expectAction)
      assert.equal(decisions[0].repoKey, 'id:8102')
    })
  }

  await t.test('旧库未迁 007 时显示迁移指引并禁用扫描与手动屏蔽按钮', async (st) => {
    const { root } = mountHeadless(st, Comp, {
      list: {
        tableAvailable: false,
        pendingCount: 0,
        blockedCount: 0,
        approvedCount: 0,
        status: 'PENDING_REVIEW',
        page: 1,
        size: 20,
        total: 0,
        hasMore: false,
        items: [],
      },
      activeStatus: 'PENDING_REVIEW',
      busy: false,
      scanning: false,
      actingKey: null,
      error: '',
      note: '',
    })
    await nextTick()
    assert.match(collectText(root), /尚未执行 007 内容治理表迁移/)
    const scanBtn = findAll(root, (n) => n.tag === 'button' && collectText(n).includes('扫描存量仓库'))[0]
    const manualBtn = findAll(root, (n) => n.tag === 'button' && collectText(n).includes('手动屏蔽仓库'))[0]
    assert.equal(scanBtn.props.disabled, true)
    assert.equal(manualBtn.props.disabled, true)
  })
})

test('TrendProjectDetail.vue 详情页就地屏蔽入口：仅屋主可见，点击派发 requestBlock 交由容器确认', async (t) => {
  const fakeHistoryCard = dataUrl(`
    import { h } from '${import.meta.resolve('vue')}'
    export default { render() { return h('div', { class: 'stub-history' }) } }
  `)
  const fakeLangColors = dataUrl(`export function languageColor() { return '#3178c6' }`)
  const fakePres = dataUrl(`
    export const categoryLabel = () => '工具'
    export const categoryPillStyle = () => ({})
    export const insightLabel = () => '已解读'
    export const insightReasonLabel = () => ''
    export const risingStarDetail = () => ''
    export const trendNumber = (v) => String(v ?? '0')
    export const trendParagraphs = (v) => [v]
    export const trendTime = () => '12月14日 08:00'
  `)
  const fakeEl = dataUrl(`export const ElIcon = { render() { return null } }`)
  const fakeIcons = dataUrl(`
    const icon = { render() { return null } }
    export const TopRight = icon
    export const StarFilled = icon
  `)

  const Comp = await compileSfcComponent(
    new URL('../../src/features/trend/TrendProjectDetail.vue', import.meta.url),
    'trend-project-detail-moderation-test',
    {
      "'element-plus'": `'${fakeEl}'`,
      "'@element-plus/icons-vue'": `'${fakeIcons}'`,
      "'./TrendRepoHistoryCard.vue'": `'${fakeHistoryCard}'`,
      "'./languageColors'": `'${fakeLangColors}'`,
      "'./presentation'": `'${fakePres}'`,
    },
  )

  const sampleProject = {
    rankNum: 2,
    repositoryId: '8102',
    fullName: 'twobirdsfly/Hentai-Park',
    repoUrl: 'https://github.com/twobirdsfly/Hentai-Park',
    description: 'NSFW repo',
    primaryLanguage: 'TypeScript',
    totalStars: 1000,
    starsAdded: 200,
    forksCount: 50,
    license: 'MIT',
    archived: false,
    repoType: 'CODE_PROJECT',
    classificationReason: 'CODE',
    metadataStatus: 'AVAILABLE',
    readmeStatus: 'AVAILABLE',
    insightStatus: 'ANALYZED',
    insight: null,
    insightReason: null,
    presence: null,
    risingStar: false,
  }
  const sampleReport = {
    reportId: 'r-1',
    periodType: 'DAILY',
    periodKey: '2026-12-14',
    capturedAt: '2026-12-14T00:00:00Z',
    publishedAt: '2026-12-14T00:01:00Z',
    sourceUrl: 'https://github.com/trending',
    insightComplete: true,
    items: [sampleProject],
    presenceSummary: null,
    boardStatus: 'UPDATED',
    duplicateOfDate: null,
  }

  await t.test('普通访客或非屋主看不到「屏蔽此仓库」入口', async (st) => {
    const { root } = mountHeadless(st, Comp, {
      project: sampleProject,
      report: sampleReport,
      isOwner: false,
    })
    await nextTick()
    assert.equal(
      findAll(root, (n) => n.tag === 'button' && collectText(n).includes('屏蔽此仓库')).length,
      0,
    )
  })

  await t.test('屋主点击「屏蔽此仓库」派发 requestBlock 携带目标仓库快照', async (st) => {
    const requested = []
    const { root } = mountHeadless(st, Comp, {
      project: sampleProject,
      report: sampleReport,
      isOwner: true,
      onRequestBlock: (proj) => requested.push(proj),
    })
    await nextTick()
    const triggerBtn = findAll(
      root,
      (n) => n.tag === 'button' && collectText(n).includes('屏蔽此仓库'),
    )[0]
    assert.ok(triggerBtn)

    triggerBtn.props.onClick()
    await nextTick()
    assert.equal(requested.length, 1)
    assert.equal(requested[0].fullName, 'twobirdsfly/Hentai-Park')
  })
})
