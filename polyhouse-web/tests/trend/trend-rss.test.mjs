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

const trendRssCoreUrl = await typeScriptModuleUrl(
  new URL('../../src/core/trendRss.ts', import.meta.url),
)
const presentationUrl = await typeScriptModuleUrl(
  new URL('../../src/features/trend/presentation.ts', import.meta.url),
)

test('buildTrendRssUrl 准确拼接绝对与相对接口基准下的 RSS 订阅地址并安全编码筛选参数', async (t) => {
  const { buildTrendRssUrl } = await import(trendRssCoreUrl)

  const cases = [
    {
      name: '绝对 API 地址去尾斜杠',
      args: ['https://api.polyhouse.example/api///', 'https://ignored.example', {}],
      expected: 'https://api.polyhouse.example/api/trend/rss.xml',
    },
    {
      name: '相对 /api 结合页面 origin 拼接',
      args: ['/api', 'http://127.0.0.1:5173/', {}],
      expected: 'http://127.0.0.1:5173/api/trend/rss.xml',
    },
    {
      name: '附带技术赛道与含特殊符号的编程语言参数',
      args: ['https://api.polyhouse.example/api', '', { cat: 'DEVTOOLS', lang: 'C++' }],
      expected: 'https://api.polyhouse.example/api/trend/rss.xml?cat=DEVTOOLS&lang=C%2B%2B',
    },
    {
      name: '忽略纯空白筛选条件',
      args: ['/api/', 'https://poly.example', { cat: '   ', lang: '' }],
      expected: 'https://poly.example/api/trend/rss.xml',
    },
  ]

  for (const item of cases) {
    await t.test(item.name, () => {
      assert.equal(buildTrendRssUrl(...item.args), item.expected)
    })
  }
})

test('TrendRssDialog 展示跳冻榜说明、支持按赛道切换订阅链接、复制反馈与关闭事件', async (t) => {
  const iconsUrl = dataUrl(
    'export const ElIcon = { render() { return null } }, Close = { render() { return null } }, CopyDocument = { render() { return null } }, Check = { render() { return null } }, TopRight = { render() { return null } };',
  )
  const apiIndexUrl = dataUrl(
    "export const apiClient = { defaults: { baseURL: 'https://api.polyhouse.example/api' } };",
  )

  const DialogComp = await compileSfcComponent(
    new URL('../../src/features/trend/TrendRssDialog.vue', import.meta.url),
    'trend-rss-dialog-test',
    {
      "from 'element-plus'": `from '${iconsUrl}'`,
      "from '@element-plus/icons-vue'": `from '${iconsUrl}'`,
      "from '../../api/index'": `from '${apiIndexUrl}'`,
      "from '../../core/trendRss'": `from '${trendRssCoreUrl}'`,
      "from './presentation'": `from '${presentationUrl}'`,
    },
  )

  await t.test('open=false 时不渲染浮层；open=true 时展示默认全站链接、支持切换赛道、复制与关闭', async (st) => {
    let closedCount = 0
    const copiedTexts = []
    const originalNavigator = globalThis.navigator
    const hadNavigator = Object.prototype.hasOwnProperty.call(globalThis, 'navigator')
    Object.defineProperty(globalThis, 'navigator', {
      configurable: true,
      writable: true,
      value: {
        clipboard: {
          writeText: async (text) => {
            copiedTexts.push(text)
          },
        },
      },
    })
    st.after(() => {
      if (hadNavigator) {
        Object.defineProperty(globalThis, 'navigator', {
          configurable: true,
          writable: true,
          value: originalNavigator,
        })
      } else {
        delete globalThis.navigator
      }
    })

    const closedMount = mountHeadless(st, DialogComp, { open: false })
    assert.equal(findAll(closedMount.root, (n) => n.props?.role === 'dialog').length, 0)

    const { root } = mountHeadless(st, DialogComp, {
      open: true,
      onClose: () => {
        closedCount += 1
      },
    })

    const text = collectText(root)
    assert.ok(text.includes('订阅星潮更新（RSS）'))
    assert.ok(text.includes('不用每天手动刷网页'))
    assert.ok(text.includes('第一次用？3 步完成订阅'))
    // 默认不直接外露 XML 原始源链接，展开新手指引后才按需展示
    assert.ok(!text.includes('查看原始源 (XML)'))

    const guideBtn = findAll(
      root,
      (n) => typeof n.props?.class === 'string' && n.props.class.includes('rss-guide-toggle'),
    )[0]
    assert.ok(guideBtn)
    guideBtn.props.onClick()
    await nextTick()
    const expandedText = collectText(root)
    assert.ok(expandedText.includes('添加订阅'))
    assert.ok(expandedText.includes('查看原始源 (XML)'))

    const inputs = findAll(root, (n) => n.tag === 'input')
    assert.equal(inputs.length, 1)
    assert.equal(inputs[0].props.value, 'https://api.polyhouse.example/api/trend/rss.xml')

    // 切换赛道为 AI_AGENT 后地址同步更新
    const selects = findAll(root, (n) => n.tag === 'select')
    assert.equal(selects.length, 1)
    selects[0].props.onChange({ target: { value: 'AI_AGENT' } })
    await nextTick()
    const updatedInput = findAll(root, (n) => n.tag === 'input')[0]
    assert.equal(updatedInput.props.value, 'https://api.polyhouse.example/api/trend/rss.xml?cat=AI_AGENT')

    // 点击复制按钮写入剪贴板并展示温和反馈
    const copyBtn = findAll(
      root,
      (n) => typeof n.props?.class === 'string' && n.props.class.includes('rss-copy-btn'),
    )[0]
    await copyBtn.props.onClick()
    await nextTick()
    assert.deepEqual(copiedTexts, ['https://api.polyhouse.example/api/trend/rss.xml?cat=AI_AGENT'])
    assert.ok(collectText(root).includes('已复制'))

    // 点击关闭按钮发出 close 事件
    const closeBtn = findAll(
      root,
      (n) => typeof n.props?.class === 'string' && n.props.class.includes('rss-close-btn'),
    )[0]
    closeBtn.props.onClick()
    assert.equal(closedCount, 1)
  })

  await t.test('弹窗打开时锁定页面背景滚动并在关闭或卸载时原样恢复', async (st) => {
    const fakeBody = { style: { overflow: 'auto' } }
    patchGlobal(st, 'document', {
      body: fakeBody,
      activeElement: null,
      addEventListener() {},
      removeEventListener() {},
    })
    mountHeadless(st, DialogComp, { open: false })
    assert.equal(fakeBody.style.overflow, 'auto')

    const { unmount } = mountHeadless(st, DialogComp, { open: true })
    await nextTick()
    assert.equal(fakeBody.style.overflow, 'hidden')
    unmount()
    assert.equal(fakeBody.style.overflow, 'auto')
  })
})
