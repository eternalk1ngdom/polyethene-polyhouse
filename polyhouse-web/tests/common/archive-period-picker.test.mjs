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
} from '../helpers/test-runtime.mjs'

async function compilePicker() {
  const iconsUrl = dataUrl(`
    import { defineComponent, h } from '${import.meta.resolve('vue')}'
    const IconStub = defineComponent({ setup() { return () => h('i') } })
    export const ElIcon = defineComponent({
      setup(_, { slots }) { return () => h('span', { class: 'el-icon' }, slots.default?.()) },
    })
    export const ArrowDown = IconStub
    export const ArrowLeft = IconStub
    export const ArrowRight = IconStub
    export const Close = IconStub
  `)
  return compileSfcComponent(
    new URL('../../src/components/ArchivePeriodPicker.vue', import.meta.url),
    'archive-period-picker',
    {
      "'element-plus'": `'${iconsUrl}'`,
      "'@element-plus/icons-vue'": `'${iconsUrl}'`,
    },
  )
}

function hasClass(node, className) {
  return typeof node.props?.class === 'string' && node.props.class.split(/\s+/).includes(className)
}

test('ArchivePeriodPicker 覆盖多期步进、单期/零期无噪安静态、自动分组与键盘 Esc 焦点还原（表驱动）', async (t) => {
  const Picker = await compilePicker()

  const boundaryCases = [
    {
      name: '零期归档：隐藏左右步进按钮且主触发器静音禁用，展示占位文案',
      props: {
        modelValue: '',
        options: [],
        placeholder: '最新一周',
      },
      expectStepButtons: 0,
      expectTriggerDisabled: true,
      expectLabel: '最新一周',
    },
    {
      name: '仅 1 期归档：自动隐藏左右步进按钮，主触发器可展开且展示唯一期号',
      props: {
        modelValue: '2026-W51',
        options: [{ value: '2026-W51', label: '2026 第 51 周', group: '2026 年' }],
      },
      expectStepButtons: 0,
      expectTriggerDisabled: false,
      expectLabel: '2026 第 51 周',
    },
    {
      name: '多期归档（位于最新一期）：显示双步进按钮，左侧更早可点、右侧更新禁用',
      props: {
        modelValue: '2026-W51',
        options: [
          { value: '2026-W51', label: '2026 第 51 周', group: '2026 年', badge: '最新' },
          { value: '2026-W50', label: '2026 第 50 周', group: '2026 年' },
        ],
      },
      expectStepButtons: 2,
      expectTriggerDisabled: false,
      expectLabel: '2026 第 51 周',
      expectOlderDisabled: false,
      expectNewerDisabled: true,
    },
    {
      name: '多期归档（位于最早一期）：左侧更早禁用、右侧更新可点',
      props: {
        modelValue: '2026-W50',
        options: [
          { value: '2026-W51', label: '2026 第 51 周', group: '2026 年', badge: '最新' },
          { value: '2026-W50', label: '2026 第 50 周', group: '2026 年' },
        ],
      },
      expectStepButtons: 2,
      expectTriggerDisabled: false,
      expectLabel: '2026 第 50 周',
      expectOlderDisabled: true,
      expectNewerDisabled: false,
    },
    {
      name: '紧凑变体（年度切换）：保持 0 个原生 select 且支持自定义步进语义标签',
      props: {
        modelValue: '2026',
        size: 'compact',
        olderLabel: '查看上一年',
        newerLabel: '查看下一年',
        options: [
          { value: '2026', label: '2026 年', badge: '最新' },
          { value: '2025', label: '2025 年' },
        ],
      },
      expectStepButtons: 2,
      expectTriggerDisabled: false,
      expectLabel: '2026 年',
      expectOlderDisabled: false,
      expectNewerDisabled: true,
    },
  ]

  for (const item of boundaryCases) {
    await t.test(item.name, async (st) => {
      const { root } = mountHeadless(st, Picker, item.props)
      await nextTick()
      assert.equal(findAll(root, (n) => n.tag === 'select').length, 0, '不应渲染原生 select')
      const stepBtns = findAll(root, (n) => n.tag === 'button' && hasClass(n, 'app-step-btn'))
      assert.equal(stepBtns.length, item.expectStepButtons)
      const mainBtn = findAll(root, (n) => n.tag === 'button' && hasClass(n, 'app-main-btn'))[0]
      assert.ok(mainBtn)
      assert.equal(Boolean(mainBtn.props?.disabled), item.expectTriggerDisabled)
      assert.ok(collectText(mainBtn).includes(item.expectLabel))
      if (item.expectStepButtons === 2) {
        assert.equal(Boolean(stepBtns[0].props?.disabled), item.expectOlderDisabled)
        assert.equal(Boolean(stepBtns[1].props?.disabled), item.expectNewerDisabled)
      }
    })
  }

  await t.test('跨年份期号自动分组、点击选择派发 update:modelValue 并收起浮层', async (st) => {
    const picked = []
    const { root } = mountHeadless(st, Picker, {
      modelValue: '2026-01',
      unitLabel: '期月榜',
      options: [
        { value: '2026-01', label: '2026 年 1 月', group: '2026 年', badge: '最新' },
        { value: '2025-12', label: '2025 年 12 月', group: '2025 年' },
      ],
      'onUpdate:modelValue': (val) => picked.push(val),
    })
    await nextTick()

    // 点左侧步进直接跳至更早一期。
    const prevBtn = findAll(root, (n) => n.tag === 'button' && hasClass(n, 'app-step-prev'))[0]
    prevBtn.props.onClick()
    assert.deepEqual(picked, ['2025-12'])

    // 点主触发按钮展开浮层，确认跨年自动分组且选中目标期号后关闭浮层。
    const mainBtn = findAll(root, (n) => n.tag === 'button' && hasClass(n, 'app-main-btn'))[0]
    mainBtn.props.onClick()
    await nextTick()
    const groupTitles = findAll(root, (n) => hasClass(n, 'app-group-title')).map((n) =>
      collectText(n),
    )
    assert.deepEqual(groupTitles, ['2026 年', '2025 年'])
    assert.ok(collectText(root).includes('共 2 期月榜'))

    const optionBtns = findAll(root, (n) => n.tag === 'button' && hasClass(n, 'app-option-btn'))
    assert.equal(optionBtns.length, 2)
    optionBtns[1].props.onClick()
    await nextTick()
    assert.deepEqual(picked, ['2025-12', '2025-12'])
    assert.equal(findAll(root, (n) => hasClass(n, 'app-panel')).length, 0)
  })

  await t.test('展开后按 Esc 关闭并将焦点精准还原至主触发按钮，同时清理全局监听', async (st) => {
    const listeners = new Map()
    patchGlobal(st, 'document', {
      addEventListener(type, fn) {
        if (!listeners.has(type)) listeners.set(type, new Set())
        listeners.get(type).add(fn)
      },
      removeEventListener(type, fn) {
        listeners.get(type)?.delete(fn)
      },
    })

    const { root } = mountHeadless(st, Picker, {
      modelValue: '2026-W51',
      options: [
        { value: '2026-W51', label: '2026 第 51 周' },
        { value: '2026-W50', label: '2026 第 50 周' },
      ],
    })
    await nextTick()

    const mainBtn = findAll(root, (n) => n.tag === 'button' && hasClass(n, 'app-main-btn'))[0]
    let focusCalls = 0
    mainBtn.focus = () => {
      focusCalls += 1
    }

    mainBtn.props.onClick()
    await nextTick()
    assert.equal(findAll(root, (n) => hasClass(n, 'app-panel')).length, 1)
    assert.equal(listeners.get('pointerdown')?.size, 1)
    assert.equal(listeners.get('keydown')?.size, 1)

    const panel = findAll(root, (n) => hasClass(n, 'app-panel'))[0]
    let prevented = false
    let stopped = false
    panel.props.onKeydown({
      key: 'Escape',
      preventDefault: () => {
        prevented = true
      },
      stopPropagation: () => {
        stopped = true
      },
    })
    await nextTick()
    await nextTick()

    assert.equal(prevented, true)
    assert.equal(stopped, true)
    assert.equal(findAll(root, (n) => hasClass(n, 'app-panel')).length, 0)
    assert.equal(focusCalls, 1, 'Esc 关闭后应将焦点精准还原到主触发按钮')
    assert.equal(listeners.get('pointerdown')?.size, 0, '浮层关闭后应解绑全局 pointerdown 监听')
    assert.equal(listeners.get('keydown')?.size, 0, '浮层关闭后应解绑全局 keydown 监听')
  })
})
