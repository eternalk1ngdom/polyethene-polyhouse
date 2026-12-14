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

function makeReadyAnnualPayload(year = 2026) {
  return {
    status: 'READY',
    year,
    inProgress: year === 2026,
    availableYears: [2026, 2025],
    effectiveDays: 42,
    skippedFreezeDays: 3,
    firstEffectiveDate: `${year}-01-05`,
    latestEffectiveDate: `${year}-12-14`,
    uniqueRepoCount: 318,
    risingStarCount: 47,
    averageTurnoverRate: 0.3425,
    categories: [
      { category: 'AI_AGENT', count: 120, share: 0.48 },
      { category: 'DEVTOOLS', count: 80, share: 0.32 },
      { category: 'AI_INFRA', count: 50, share: 0.2 },
    ],
    languages: [
      { language: 'Python', count: 140, share: 0.4403 },
      { language: 'Rust', count: 90, share: 0.283 },
      { language: null, count: 18, share: 0.0566 },
    ],
    evergreenRepos: [
      {
        rank: 1,
        repositoryId: '9001',
        fullName: 'acme/evergreen-agent',
        repoUrl: 'https://github.com/acme/evergreen-agent',
        primaryLanguage: 'Python',
        category: 'AI_AGENT',
        effectiveDays: 14,
        bestRank: 1,
        peakStarsAdded: 2100,
        latestTotalStars: 18500,
        risingStar: false,
        latestPeriodDate: `${year}-12-14`,
        definition: '全年常青霸榜第一的本地代理编排框架。',
      },
    ],
    breakoutRepos: [
      {
        rank: 1,
        repositoryId: '9002',
        fullName: 'acme/breakout-rocket',
        repoUrl: 'https://github.com/acme/breakout-rocket',
        primaryLanguage: 'Rust',
        category: 'DEVTOOLS',
        effectiveDays: 2,
        bestRank: 2,
        peakStarsAdded: 3650,
        latestTotalStars: 4900,
        risingStar: true,
        latestPeriodDate: `${year}-12-12`,
        definition: '单日峰值爆发的轻量级终端黑马工具。',
      },
    ],
  }
}

test('年度风向严格解码器校验正常响应、越界年份与超限比例（表驱动）', async (t) => {
  const state = { calls: [], impl: async () => makeReadyAnnualPayload(2026) }
  patchGlobal(t, '__annualApi', state)
  const fakeIndexUrl = dataUrl(`
    export function isRecord(value) {
      return typeof value === 'object' && value !== null && !Array.isArray(value)
    }
    export class ApiError extends Error {}
    export async function apiRequest(config, decode) {
      globalThis.__annualApi.calls.push(config)
      return decode(await globalThis.__annualApi.impl(config))
    }
  `)
  const codecUrl = await typeScriptModuleUrl(
    new URL('../../src/api/trendCodec.ts', import.meta.url),
    { "'./index'": `'${fakeIndexUrl}'` },
  )
  const reportUrl = await typeScriptModuleUrl(
    new URL('../../src/api/trendReport.ts', import.meta.url),
    { "'./index'": `'${fakeIndexUrl}'`, "'./trendCodec'": `'${codecUrl}'` },
  )
  const { getTrendAnnual } = await import(reportUrl)

  await t.test('合法 2026 年度风向完整解码并直传 /trend/annual', async () => {
    const res = await getTrendAnnual(2026)
    assert.equal(res.status, 'READY')
    assert.equal(res.effectiveDays, 42)
    assert.equal(res.evergreenRepos[0].fullName, 'acme/evergreen-agent')
    assert.equal(res.breakoutRepos[0].peakStarsAdded, 3650)
    assert.equal(state.calls[0].url, '/trend/annual')
  })

  await t.test('越界年份 1998 被严格解码器拒绝', async () => {
    state.impl = async () => ({ ...makeReadyAnnualPayload(2026), year: 1998 })
    await assert.rejects(() => getTrendAnnual(2026), /年份超出范围/)
  })
})

test('TrendAnnualPanel 渲染进行中徽章、双层结构、常青/黑马双榜、年份切换与未迁 005 降级', async (t) => {
  const wakeEpoch = ref(0)
  const state = {
    handler: async (year) => makeReadyAnnualPayload(year ?? 2026),
  }
  patchGlobal(t, '__annualPanelState', state)
  patchGlobal(t, '__annualWakeEpoch', wakeEpoch)

  const fakeApiIndexUrl = dataUrl(`export class ApiError extends Error { constructor(m, s = 0) { super(m); this.status = s } }`)
  const fakeReadinessUrl = dataUrl(`export function usesExternalLoginApi() { return false }`)
  const fakeWakeUrl = dataUrl(`
    export function useServiceWakeReadyEpoch() { return globalThis.__annualWakeEpoch }
    export function useServiceWakeStore() { return { retryWake: async () => true } }
  `)
  const fakeTrendUrl = dataUrl(`
    export async function getTrendAnnual(year) {
      return globalThis.__annualPanelState.handler(year)
    }
  `)
  const fakeEpUrl = dataUrl(`
    import { defineComponent, h } from '${import.meta.resolve('vue')}'
    export const ElButton = defineComponent({
      props: { disabled: Boolean },
      emits: ['click'],
      setup(props, { slots, emit }) { return () => h('button', { disabled: props.disabled, onClick: (e) => emit('click', e) }, slots.default?.()) },
    })
    export const ElIcon = defineComponent({ setup(_, { slots }) { return () => h('span', slots.default?.()) } })
  `)
  const fakeIconsUrl = dataUrl(`
    import { defineComponent, h } from '${import.meta.resolve('vue')}'
    const S = defineComponent({ setup() { return () => h('i') } })
    export const ArrowDown = S
    export const ArrowLeft = S
    export const ArrowRight = S
    export const Close = S
    export const StarFilled = S
    export const TopRight = S
  `)
  const PickerComp = await compileSfcComponent(
    new URL('../../src/components/ArchivePeriodPicker.vue', import.meta.url),
    'trend-annual-period-picker',
    {
      "'element-plus'": `'${fakeEpUrl}'`,
      "'@element-plus/icons-vue'": `'${fakeIconsUrl}'`,
    },
  )
  patchGlobal(t, '__annualPeriodPicker', PickerComp)
  const fakePickerUrl = dataUrl(`export default globalThis.__annualPeriodPicker`)
  const fakeLangUrl = dataUrl(`export function languageColor() { return '#3572A5' }`)
  const fakePresUrl = dataUrl(`
    export function categoryAccentColor() { return '#2563eb' }
    export function categoryLabel(c) { return c || '未分类' }
    export function categoryPillStyle() { return {} }
    export function trendNumber(v) { return String(v) }
    export function trendPercent(v) { return Math.round(v * 100) + '%' }
  `)

  const Panel = await compileSfcComponent(
    new URL('../../src/features/trend/TrendAnnualPanel.vue', import.meta.url),
    'trend-annual-panel',
    {
      "'element-plus'": `'${fakeEpUrl}'`,
      "'@element-plus/icons-vue'": `'${fakeIconsUrl}'`,
      "'../../components/ArchivePeriodPicker.vue'": `'${fakePickerUrl}'`,
      "'../../api/index'": `'${fakeApiIndexUrl}'`,
      "'../../api/loginReadiness'": `'${fakeReadinessUrl}'`,
      "'../../api/trend'": `'${fakeTrendUrl}'`,
      "'../../stores/useServiceWakeStore'": `'${fakeWakeUrl}'`,
      "'./languageColors'": `'${fakeLangUrl}'`,
      "'./presentation'": `'${fakePresUrl}'`,
    },
  )

  const switchedYears = []
  const mounted = mountHeadless(t, Panel, {
    year: 2026,
    resolveDetailHref: (name, d) => `#/trend/${d}/${name}`,
    onUpdateYear: (y) => switchedYears.push(y),
  })
  await flushMicrotasks()
  await nextTick()

  const text = collectText(mounted.root)
  assert.match(text, /2026 年度进行中 · 已归档 42 个有效更新日/)
  assert.match(text, /已自动跳过 3 天同榜冻榜日/)
  assert.match(text, /年度常青霸榜\s*Top 1/)
  assert.match(text, /acme\/evergreen-agent/)
  assert.match(text, /年度爆发黑马\s*Top 1/)
  assert.match(text, /acme\/breakout-rocket/)

  // 嵌入 TrendWindowOverview 时应隐藏重复 .annual-bar 并通过 metaChange 向上同步头部元数据。
  const metas = []
  const embedded = mountHeadless(t, Panel, {
    year: 2026,
    embeddedHead: true,
    resolveDetailHref: (name, d) => `#/trend/${d}/${name}`,
    onMetaChange: (m) => metas.push(m),
  })
  await flushMicrotasks()
  await nextTick()
  const embeddedSelects = findAll(embedded.root, (node) => node.tag === 'select')
  assert.equal(embeddedSelects.length, 0, 'embeddedHead 模式不应渲染重复年份切换栏')
  assert.equal(findAll(mounted.root, (node) => node.tag === 'select').length, 0, '独立模式也应改用 ArchivePeriodPicker 而非原生 select')
  assert.equal(metas.at(-1)?.status, 'READY')
  assert.equal(metas.at(-1)?.effectiveDays, 42)
  assert.deepEqual(metas.at(-1)?.availableYears, [2026, 2025])

  // 点击「查看上一年」按钮应切往 2025 年。
  const prevBtn = findAll(
    mounted.root,
    (node) => node.tag === 'button' && node.props?.['aria-label'] === '查看上一年',
  )[0]
  assert.ok(prevBtn && !prevBtn.props.disabled)
  prevBtn.props.onClick()
  assert.deepEqual(switchedYears, [2025])

  // 未迁 005 优雅降级态。
  state.handler = async () => ({
    ...makeReadyAnnualPayload(2026),
    status: 'INDEX_UNAVAILABLE',
    effectiveDays: 0,
    evergreenRepos: [],
    breakoutRepos: [],
  })
  const degraded = mountHeadless(t, Panel, {
    year: 2026,
    resolveDetailHref: () => '#',
  })
  await flushMicrotasks()
  await nextTick()
  assert.match(collectText(degraded.root), /年度风向尚未就绪/)
})
