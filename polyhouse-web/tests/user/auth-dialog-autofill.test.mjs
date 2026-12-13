import assert from 'node:assert/strict'
import test from 'node:test'
import { defineComponent, h, nextTick, ref } from 'vue'
import {
  compileSfcComponent,
  dataUrl,
  mountHeadless,
  patchGlobal,
  typeScriptModuleUrl,
} from '../helpers/test-runtime.mjs'

function findNode(node, predicate) {
  if (!node) return null
  if (predicate(node)) return node
  for (const child of node.children ?? []) {
    const hit = findNode(child, predicate)
    if (hit) return hit
  }
  return null
}

async function compileTs(path, replacements = {}) {
  const mapped = {}
  for (const dependency of ['vue', 'pinia', 'axios']) {
    mapped[`from '${dependency}'`] = `from '${import.meta.resolve(dependency)}'`
  }
  for (const [k, v] of Object.entries(replacements)) {
    mapped[`from '${k}'`] = `from '${v}'`
  }
  return typeScriptModuleUrl(new URL(path, import.meta.url), mapped)
}

const credentialUrl = await compileTs('../../src/utils/passwordCredential.ts')
const { storeBrowserPasswordCredential } = await import(credentialUrl)

test('storeBrowserPasswordCredential 表驱动：安全调用浏览器密码管理器并在不支持或拒绝时静默降级', async (t) => {
  const cases = [
    {
      name: 'Chrome/Edge 支持 PasswordCredential 时正确传递 id/password/name 并返回 true',
      setup(st, calls) {
        class FakePasswordCredential {
          constructor(init) {
            this.init = init
          }
        }
        patchGlobal(st, 'PasswordCredential', FakePasswordCredential)
        patchGlobal(st, 'navigator', {
          credentials: {
            async store(cred) {
              calls.push(cred.init)
              return cred
            },
          },
        })
      },
      args: ['poly_owner', 'SecretPass123!', '聚妙屋主'],
      expected: true,
      expectedStored: [{ id: 'poly_owner', password: 'SecretPass123!', name: '聚妙屋主' }],
    },
    {
      name: '昵称为空时自动以账号名作为 name 展示',
      setup(st, calls) {
        class FakePasswordCredential {
          constructor(init) {
            this.init = init
          }
        }
        patchGlobal(st, 'PasswordCredential', FakePasswordCredential)
        patchGlobal(st, 'navigator', {
          credentials: {
            async store(cred) {
              calls.push(cred.init)
              return cred
            },
          },
        })
      },
      args: ['poly_owner', 'SecretPass123!', '   '],
      expected: true,
      expectedStored: [{ id: 'poly_owner', password: 'SecretPass123!', name: 'poly_owner' }],
    },
    {
      name: 'Safari/Firefox 缺失 PasswordCredential 时静默返回 false',
      setup(st) {
        patchGlobal(st, 'PasswordCredential', undefined)
      },
      args: ['poly_owner', 'SecretPass123!', '聚妙屋主'],
      expected: false,
      expectedStored: [],
    },
    {
      name: '浏览器策略拒绝 store() 抛异常时静默返回 false 不阻断登录',
      setup(st) {
        class FakePasswordCredential {
          constructor(init) {
            this.init = init
          }
        }
        patchGlobal(st, 'PasswordCredential', FakePasswordCredential)
        patchGlobal(st, 'navigator', {
          credentials: {
            async store() {
              throw new Error('blocked-by-policy')
            },
          },
        })
      },
      args: ['poly_owner', 'SecretPass123!', '聚妙屋主'],
      expected: false,
      expectedStored: [],
    },
    {
      name: '空账号或空密码不触发存储',
      setup(st, calls) {
        class FakePasswordCredential {
          constructor(init) {
            this.init = init
          }
        }
        patchGlobal(st, 'PasswordCredential', FakePasswordCredential)
        patchGlobal(st, 'navigator', {
          credentials: {
            async store(cred) {
              calls.push(cred.init)
              return cred
            },
          },
        })
      },
      args: ['', 'SecretPass123!', '聚妙屋主'],
      expected: false,
      expectedStored: [],
    },
  ]

  for (const item of cases) {
    await t.test(item.name, async (st) => {
      const stored = []
      item.setup(st, stored)
      const ok = await storeBrowserPasswordCredential(...item.args)
      assert.equal(ok, item.expected)
      assert.deepEqual(stored, item.expectedStored)
    })
  }
})

test('AuthDialog 线上登录密码保存契约：开窗静默预热、提交无 disabled 且无 401、成功延后至 @closed 清密码、失败即清', async (t) => {
  const apiUrl = await compileTs('../../src/api/index.ts')
  const validationUrl = await compileTs('../../src/utils/authValidation.ts')
  const rememberedUrl = await compileTs('../../src/utils/rememberedAccount.ts')

  const stubsUrl = dataUrl(`
    import { defineComponent, h } from '${import.meta.resolve('vue')}'

    export const state = {
      externalApi: true,
      wakePhase: 'idle',
      lastReadyAt: 0,
      ensureWakeCalls: [],
      backendReadyCalls: 0,
      loginResult: true,
      loginError: null,
      loginUser: { username: 'poly_owner', nickname: '聚妙屋主' },
      loginCalls: [],
      storedCredentials: [],
      token: '',
    }

    export const usesExternalLoginApi = () => state.externalApi
    export const waitForBackendReady = async () => {
      state.backendReadyCalls += 1
    }
    export const useServiceWakeStore = () => ({
      get phase() { return state.wakePhase },
      get lastReadyAt() { return state.lastReadyAt },
      async ensureWake(opts) {
        state.ensureWakeCalls.push(opts)
        return true
      },
    })
    export const useUserStore = () => ({
      get token() { return state.token },
      get user() { return state.loginUser },
      async login(payload) {
        state.loginCalls.push(payload)
        if (state.loginError) throw state.loginError
        return state.loginResult
      },
    })
    export const storeBrowserPasswordCredential = async (u, p, n) => {
      state.storedCredentials.push({ username: u, password: p, nickname: n })
      return true
    }

    export const ElDialog = defineComponent({
      name: 'ElDialog',
      props: ['modelValue'],
      emits: ['update:modelValue', 'opened', 'closed'],
      setup(props, { slots, emit }) {
        return () => h('div', {
          class: 'el-dialog-stub',
          'data-open': String(Boolean(props.modelValue)),
          onTriggerClosed: () => emit('closed'),
        }, slots.default?.())
      },
    })

    export const ElForm = defineComponent({
      name: 'ElForm',
      props: ['model', 'rules', 'disabled', 'method'],
      emits: ['submit'],
      setup(props, { slots, expose, emit }) {
        expose({
          validate: async () => true,
          clearValidate: () => {},
        })
        return () => h('form', {
          method: props.method,
          disabled: props.disabled,
          onSubmit: (event) => {
            event?.preventDefault?.()
            emit('submit', event)
          },
        }, slots.default?.())
      },
    })

    export const ElFormItem = defineComponent({
      name: 'ElFormItem',
      setup(_, { slots }) {
        return () => h('div', { class: 'el-form-item-stub' }, slots.default?.())
      },
    })

    export const ElInput = defineComponent({
      name: 'ElInput',
      props: ['modelValue', 'name', 'type', 'autocomplete', 'readonly', 'disabled'],
      emits: ['update:modelValue'],
      setup(props, { expose, emit }) {
        expose({ focus: () => {} })
        return () => h('input', {
          name: props.name,
          type: props.type || 'text',
          autocomplete: props.autocomplete,
          readonly: props.readonly,
          disabled: props.disabled,
          value: props.modelValue,
          onInput: (val) => emit('update:modelValue', val),
        })
      },
    })

    export const ElCheckbox = defineComponent({
      name: 'ElCheckbox',
      props: ['modelValue', 'disabled'],
      emits: ['change'],
      setup(props, { slots }) {
        return () => h('label', { class: 'el-checkbox-stub' }, slots.default?.())
      },
    })

    export const ElButton = defineComponent({
      name: 'ElButton',
      props: ['loading', 'nativeType'],
      setup(props, { slots }) {
        return () => h('button', { type: props.nativeType || 'button', 'data-loading': String(Boolean(props.loading)) }, slots.default?.())
      },
    })

    export const ElAlert = defineComponent({
      name: 'ElAlert',
      props: ['title'],
      setup(props) {
        return () => h('div', { class: 'el-alert-stub' }, props.title)
      },
    })
  `)

  const AuthDialogComp = await compileSfcComponent(
    new URL('../../src/components/AuthDialog.vue', import.meta.url),
    'auth-dialog-autofill-test',
    {
      "from 'element-plus'": `from '${stubsUrl}'`,
      "from '../api'": `from '${apiUrl}'`,
      "from '../api/loginReadiness'": `from '${stubsUrl}'`,
      "from '../stores/useServiceWakeStore'": `from '${stubsUrl}'`,
      "from '../stores/useUserStore'": `from '${stubsUrl}'`,
      "from '../utils/authValidation'": `from '${validationUrl}'`,
      "from '../utils/passwordCredential'": `from '${stubsUrl}'`,
      "from '../utils/rememberedAccount'": `from '${rememberedUrl}'`,
    },
  )

  const { state } = await import(stubsUrl)
  const { ApiError } = await import(apiUrl)
  const storage = new Map()
  patchGlobal(t, 'localStorage', {
    getItem: (k) => storage.get(k) ?? null,
    setItem: (k, v) => storage.set(k, String(v)),
    removeItem: (k) => storage.delete(k),
  })

  const open = ref(false)
  const Host = defineComponent({
    setup() {
      return () =>
        h(AuthDialogComp, {
          modelValue: open.value,
          'onUpdate:modelValue': (next) => {
            open.value = next
          },
        })
    },
  })

  const { root } = mountHeadless(t, Host, {})

  // 1. 打开弹窗：线上模式立刻静默预热后端，绝不预先禁用表单。
  open.value = true
  await nextTick()
  assert.deepEqual(state.ensureWakeCalls, [{ silent: true }])

  const formNode = findNode(root, (n) => n.tag === 'form')
  assert.equal(formNode.props.method, 'post')
  assert.equal(formNode.props.disabled, undefined, '提交表单不得整体 disabled')

  const userInput = findNode(root, (n) => n.tag === 'input' && n.props.name === 'username')
  const passInput = findNode(root, (n) => n.tag === 'input' && n.props.name === 'password')
  assert.equal(userInput.props.autocomplete, 'username')
  assert.equal(passInput.props.autocomplete, 'current-password')

  // 2. 模拟后端刚确认在线，直接提交登录：走零 401 路径，成功后在 @closed 前保留框内值供浏览器读取，且显式通知密码库。
  state.lastReadyAt = Date.now()
  userInput.props.onInput('poly_owner')
  passInput.props.onInput('SecretPass123!')
  await nextTick()

  formNode.props.onSubmit({ preventDefault() {} })
  for (let i = 0; i < 6; i += 1) await Promise.resolve()
  await nextTick()

  assert.equal(state.backendReadyCalls, 0, '30 秒内已就绪时直接登录，不重复探活')
  assert.equal(state.loginCalls.length, 1)
  assert.equal(open.value, false, '登录成功关闭弹窗')
  assert.deepEqual(state.storedCredentials, [
    { username: 'poly_owner', password: 'SecretPass123!', nickname: '聚妙屋主' },
  ])
  assert.equal(passInput.props.value, 'SecretPass123!', '弹窗关闭动画结束（@closed）前不得提前清空密码框')
  assert.equal([...storage.values()].some((v) => v.includes('SecretPass123!')), false, '绝不将密码写入 localStorage')

  // 3. 触发 @closed 动画完成后，彻底清空内存密码与账号。
  const dialogNode = findNode(root, (n) => String(n.props.class || '').includes('el-dialog-stub'))
  dialogNode.props.onTriggerClosed()
  await nextTick()
  assert.equal(passInput.props.value, '')
  assert.equal(userInput.props.value, '')

  // 4. 登录失败时必须立即清空密码框，不得残留内存密码。
  state.loginError = new ApiError('账号或密码错误，请重新输入', 401, 40100)
  open.value = true
  await nextTick()
  const passInput2 = findNode(root, (n) => n.tag === 'input' && n.props.name === 'password')
  passInput2.props.onInput('WrongPass123!')
  await nextTick()
  findNode(root, (n) => n.tag === 'form').props.onSubmit({ preventDefault() {} })
  for (let i = 0; i < 6; i += 1) await Promise.resolve()
  await nextTick()
  assert.equal(passInput2.props.value, '', '登录失败必须立即清空内存密码')
})
