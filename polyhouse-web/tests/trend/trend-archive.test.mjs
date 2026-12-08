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

const presentationUrl = await typeScriptModuleUrl(
  new URL('../../src/features/trend/presentation.ts', import.meta.url),
)
const languageColorsUrl = await typeScriptModuleUrl(
  new URL('../../src/features/trend/languageColors.ts', import.meta.url),
)

function makeArchivePayload(patch = {}) {
  return {
    status: 'READY',
    catalogTotal: 53,
    matchedTotal: 2,
    latestDate: '2026-12-08',
    page: 1,
    size: 12,
    hasMore: false,
    languages: [
      { language: 'Python', count: 18 },
      { language: 'Rust', count: 9 },
    ],
    categories: [
      { category: 'DEVTOOLS', count: 15 },
      { category: 'AI_AGENT', count: 12 },
    ],
    items: [
      {
        fullName: 'acme/rising-cli',
        repositoryId: '9001',
        repoUrl: 'https://github.com/acme/rising-cli',
        firstPeriodDate: '2026-12-01',
        latestPeriodDate: '2026-12-08',
        effectiveDays: 5,
        bestRank: 1,
        latestRank: 2,
        peakStarsAdded: 620,
        latestTotalStars: 1240,
        primaryLanguage: 'Rust',
        latestCategory: 'DEVTOOLS',
        hasInsight: true,
        risingStar: true,
        latestDefinition: '零配置本地终端智能体工作流编排器。',
        description: 'Zero-config CLI runner',
      },
      {
        fullName: 'acme/agent-hub',
        repositoryId: '9002',
        repoUrl: 'https://github.com/acme/agent-hub',
        firstPeriodDate: '2026-11-28',
        latestPeriodDate: '2026-12-05',
        effectiveDays: 3,
        bestRank: 4,
        latestRank: 4,
        peakStarsAdded: 390,
        latestTotalStars: 8200,
        primaryLanguage: 'Python',
        latestCategory: 'AI_AGENT',
        hasInsight: true,
        risingStar: false,
        latestDefinition: '多模型智能体插件目录。',
        description: 'Multi-model agent hub',
      },
    ],
    ...patch,
  }
}

test('searchTrendArchive 严格解码分页目录结果并拒绝非法状态或非 GitHub 链接', async (t) => {
  const mockIndexUrl = dataUrl(`
    export class ApiError extends Error {
      constructor(message, status) { super(message); this.status = status }
    }
    export function isRecord(value) {
      return typeof value === 'object' && value !== null && !Array.isArray(value)
    }
    export async function apiRequest(_config, decode) {
      return decode(globalThis.__polyhouseArchivePayload)
    }
  `)
  const trendApiUrl = await typeScriptModuleUrl(
    new URL('../../src/api/trend.ts', import.meta.url),
    { "from './index'": `from '${mockIndexUrl}'` },
  )
  const { searchTrendArchive } = await import(trendApiUrl)

  patchGlobal(t, '__polyhouseArchivePayload', makeArchivePayload())
  const ok = await searchTrendArchive({ q: 'agent', sort: 'latest', page: 1 })
  assert.equal(ok.status, 'READY')
  assert.equal(ok.catalogTotal, 53)
  assert.equal(ok.items.length, 2)
  assert.equal(ok.items[0].risingStar, true)

  for (const [label, mutate] of [
    ['非法状态码', (p) => { p.status = 'BROKEN' }],
    ['非法仓库外链', (p) => { p.items[0].repoUrl = 'https://evil.example/acme/rising-cli' }],
  ]) {
    await t.test(`拒绝${label}`, async () => {
      const bad = makeArchivePayload()
      mutate(bad)
      globalThis.__polyhouseArchivePayload = bad
      await assert.rejects(() => searchTrendArchive({}), /数据不完整/)
    })
  }
})

test('TrendArchiveCatalog 支持检索展示、空态零死胡同推荐、分页事件与 005 降级提示', async (t) => {
  const iconsUrl = dataUrl(
    'export const ElIcon = { render() { return null } }, Search = { render() { return null } }, StarFilled = { render() { return null } }, TopRight = { render() { return null } };',
  )
  const apiStubUrl = dataUrl(`
    export async function searchTrendArchive(params, signal) {
      return globalThis.__polyhouseArchiveLoader(params, signal)
    }
  `)
  const CatalogComp = await compileSfcComponent(
    new URL('../../src/features/trend/TrendArchiveCatalog.vue', import.meta.url),
    'trend-archive-catalog-test',
    {
      "from 'element-plus'": `from '${iconsUrl}'`,
      "from '@element-plus/icons-vue'": `from '${iconsUrl}'`,
      "from '../../api/trend'": `from '${apiStubUrl}'`,
      "from './languageColors'": `from '${languageColorsUrl}'`,
      "from './presentation'": `from '${presentationUrl}'`,
    },
  )

  await t.test('正常列表展示收录统计、潜力徽标、翻页及点击直达最近一期精读', async (st) => {
    patchGlobal(st, '__polyhouseArchiveLoader', async () =>
      makeArchivePayload({ matchedTotal: 25, hasMore: true }),
    )
    const patches = []
    const opened = []
    const { root } = mountHeadless(st, CatalogComp, {
      q: '',
      cat: '',
      lang: '',
      risingOnly: false,
      sort: 'latest',
      page: 1,
      resolveProjectHref: (name, date) => `#/trend/${date}/${name}?view=archive`,
      onUpdateQuery: (patch) => patches.push(patch),
      onOpenProject: (_ev, name, date) => opened.push({ name, date }),
    })
    for (let i = 0; i < 4; i++) await Promise.resolve()
    await nextTick()

    const text = collectText(root)
    assert.ok(text.includes('共收录 53 个去重开源项目'))
    assert.ok(text.includes('acme/rising-cli'))
    assert.ok(text.includes('✦ 潜力新星'))
    assert.ok(text.includes('累计上榜 5 个有效日'))
    assert.ok(text.includes('第 1 / 3 页'))

    const nextBtn = findAll(
      root,
      (n) => n.tag === 'button' && collectText(n).trim() === '下一页',
    )[0]
    assert.ok(nextBtn)
    nextBtn.props.onClick()
    assert.deepEqual(patches.at(-1), { page: 2 })

    const projectLink = findAll(root, (n) => n.tag === 'a' && collectText(n).includes('acme/rising-cli'))[0]
    assert.equal(projectLink.props.href, '#/trend/2026-12-08/acme/rising-cli?view=archive')
    projectLink.props.onClick({})
    assert.deepEqual(opened, [{ name: 'acme/rising-cli', date: '2026-12-08' }])
  })

  await t.test('搜索无结果时给出清空筛选按钮与热门赛道快捷推荐（零死胡同）', async (st) => {
    patchGlobal(st, '__polyhouseArchiveLoader', async () =>
      makeArchivePayload({ matchedTotal: 0, items: [] }),
    )
    const patches = []
    const { root } = mountHeadless(st, CatalogComp, {
      q: '不存在的关键词',
      cat: '',
      lang: '',
      risingOnly: false,
      sort: 'latest',
      page: 1,
      resolveProjectHref: (name, date) => `#/trend/${date}/${name}?view=archive`,
      onUpdateQuery: (patch) => patches.push(patch),
    })
    for (let i = 0; i < 4; i++) await Promise.resolve()
    await nextTick()

    const text = collectText(root)
    assert.ok(text.includes('没有找到符合当前条件的开源项目'))
    assert.ok(text.includes('清空全部筛选'))
    assert.ok(text.includes('看看热门赛道'))
    assert.ok(text.includes('开发工具'))

    const clearBtn = findAll(
      root,
      (n) => n.tag === 'button' && collectText(n).trim() === '清空全部筛选',
    )[0]
    clearBtn.props.onClick()
    assert.deepEqual(patches.at(-1), { q: '', cat: '', lang: '', risingOnly: false, page: 1 })
  })

  await t.test('旧库未迁 005 返回 INDEX_UNAVAILABLE 时温和展示初始化提示', async (st) => {
    patchGlobal(st, '__polyhouseArchiveLoader', async () =>
      makeArchivePayload({ status: 'INDEX_UNAVAILABLE', catalogTotal: 0, matchedTotal: 0, items: [] }),
    )
    const { root } = mountHeadless(st, CatalogComp, {
      q: '',
      cat: '',
      lang: '',
      risingOnly: false,
      sort: 'latest',
      page: 1,
      resolveProjectHref: (name, date) => `#/trend/${date}/${name}?view=archive`,
    })
    for (let i = 0; i < 4; i++) await Promise.resolve()
    await nextTick()
    assert.ok(collectText(root).includes('全站开源资料库索引待初始化'))
  })
})
