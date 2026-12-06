import assert from 'node:assert/strict'
import test from 'node:test'
import { patchGlobal, typeScriptModuleUrl } from '../helpers/test-runtime.mjs'

const typesUrl = await typeScriptModuleUrl(
  new URL('../../src/core/targetKbTypes.ts', import.meta.url),
)
const compressUrl = await typeScriptModuleUrl(
  new URL('../../src/core/targetKbCompress.ts', import.meta.url),
  {
    "'./targetKbTypes'": `'${typesUrl}'`,
    '"./targetKbTypes"': `"${typesUrl}"`,
  },
)
const jpegUrl = await typeScriptModuleUrl(
  new URL('../../src/core/jpegComInjector.ts', import.meta.url),
)
const protocolUrl = await typeScriptModuleUrl(
  new URL('../../src/core/targetKbProtocol.ts', import.meta.url),
  {
    "'./targetKbTypes'": `'${typesUrl}'`,
    '"./targetKbTypes"': `"${typesUrl}"`,
    "'./targetKbCompress'": `'${compressUrl}'`,
    '"./targetKbCompress"': `"${compressUrl}"`,
  },
)
const avatarCropUrl = await typeScriptModuleUrl(
  new URL('../../src/core/avatarCrop.ts', import.meta.url),
)
const sourceUrl = await typeScriptModuleUrl(
  new URL('../../src/core/targetKbSource.ts', import.meta.url),
  {
    "'./avatarCrop'": `'${avatarCropUrl}'`,
    '"./avatarCrop"': `"${avatarCropUrl}"`,
  },
)
const byteSizeUrl = await typeScriptModuleUrl(
  new URL('../../src/utils/byteSize.ts', import.meta.url),
)
const workerUrl = await typeScriptModuleUrl(
  new URL('../../src/workers/targetkb.worker.ts', import.meta.url),
  {
    "'../core/targetKbCompress'": `'${compressUrl}'`,
    '"../core/targetKbCompress"': `"${compressUrl}"`,
    "'../core/jpegComInjector'": `'${jpegUrl}'`,
    '"../core/jpegComInjector"': `"${jpegUrl}"`,
    "'../core/targetKbProtocol'": `'${protocolUrl}'`,
    '"../core/targetKbProtocol"': `"${protocolUrl}"`,
    "'../core/targetKbSource'": `'${sourceUrl}'`,
    '"../core/targetKbSource"': `"${sourceUrl}"`,
    "'../utils/byteSize'": `'${byteSizeUrl}'`,
    '"../utils/byteSize"': `"${byteSizeUrl}"`,
  },
)

const { readJfifDpi } = await import(jpegUrl)

/** 构造合法最小 JPEG（含 SOI + SOF0 + SOS + EOI），供假编码器输出干净字节。 */
function buildCleanJpeg(width = 640, height = 480, padding = 32) {
  const head = [
    0xff,
    0xd8,
    0xff,
    0xc0,
    0x00,
    0x0b,
    0x08,
    (height >> 8) & 0xff,
    height & 0xff,
    (width >> 8) & 0xff,
    width & 0xff,
    0x01,
    0x01,
    0x11,
    0x00,
    0xff,
    0xda,
    0x00,
    0x08,
    0x01,
    0x01,
    0x00,
    0x00,
    0x3f,
    0x00,
  ]
  const out = new Uint8Array(head.length + padding + 2)
  out.set(head, 0)
  out[out.length - 2] = 0xff
  out[out.length - 1] = 0xd9
  return out
}

/**
 * 构造在 SOF0 之后包含非 0xFF 异常段字节的 JPEG：
 * avatarSourceSize 读完 SOF0 就返回合法尺寸，但 readSegments 会继续扫到异常字节并抛错。
 */
function buildMalformedHeaderJpeg(width = 640, height = 480) {
  return new Uint8Array([
    0xff,
    0xd8,
    0xff,
    0xc0,
    0x00,
    0x0b,
    0x08,
    (height >> 8) & 0xff,
    height & 0xff,
    (width >> 8) & 0xff,
    width & 0xff,
    0x01,
    0x01,
    0x11,
    0x00,
    0x12,
    0x34,
  ])
}

function deferred() {
  let resolve, reject
  const promise = new Promise((ok, fail) => {
    resolve = ok
    reject = fail
  })
  return { promise, resolve, reject }
}

/** 隔离加载真实 targetkb.worker.ts，并仅替身浏览器宿主边界（self/createImageBitmap/OffscreenCanvas）。 */
async function createWorkerHarness(t, { decode, encodeBlob }) {
  const replies = []
  let onReply = null
  const fakeSelf = {
    onmessage: null,
    postMessage(message) {
      replies.push(message)
      onReply?.(message)
    },
  }
  class FakeOffscreenCanvas {
    constructor(width, height) {
      this.width = width
      this.height = height
    }
    getContext() {
      return {
        fillStyle: '',
        imageSmoothingEnabled: true,
        imageSmoothingQuality: 'high',
        fillRect() {},
        drawImage() {},
      }
    }
    convertToBlob(options) {
      return encodeBlob(this, options)
    }
  }
  patchGlobal(t, 'self', fakeSelf)
  patchGlobal(t, 'createImageBitmap', decode)
  patchGlobal(t, 'OffscreenCanvas', FakeOffscreenCanvas)

  // 用唯一查询串确保每个用例拿到独立模块实例，避免 activeId/串行槽跨用例污染。
  await import(`${workerUrl}#run=${Math.random().toString(36).slice(2)}`)
  assert.equal(typeof fakeSelf.onmessage, 'function')

  const send = (data) => fakeSelf.onmessage({ data })
  const waitFinalReply = (id) =>
    new Promise((resolve) => {
      const existing = replies.find((item) => item.id === id && (!item.ok || item.result))
      if (existing) {
        resolve(existing)
        return
      }
      onReply = (item) => {
        if (item.id === id && (!item.ok || item.result)) {
          onReply = null
          resolve(item)
        }
      }
    })

  return { send, replies, waitFinalReply }
}

test('原图直通写 DPI 遇异常 JPEG 段头时平滑降级重编码，并输出合法目标 DPI', async (t) => {
  const malformed = buildMalformedHeaderJpeg(640, 480)
  const clean = buildCleanJpeg(640, 480, 64)
  let decodedCount = 0

  const harness = await createWorkerHarness(t, {
    decode: async () => {
      decodedCount += 1
      return { width: 640, height: 480, close() {} }
    },
    encodeBlob: async () => new Blob([clean], { type: 'image/jpeg' }),
  })

  harness.send({
    id: 1,
    kind: 'encode',
    bytes: malformed.slice().buffer,
    target: { minBytes: 0, maxBytes: 50 * 1024 },
    allowShrink: true,
    dpi: 300,
  })

  const reply = await harness.waitFinalReply(1)
  assert.equal(reply.ok, true, `异常 JPEG 头部应平滑降级重编码，而不是返回失败：${reply.message ?? ''}`)
  assert.equal(decodedCount, 1)
  assert.equal(reply.result.passthrough, false)
  assert.equal(reply.result.dpi, 300)
  assert.equal(readJfifDpi(new Uint8Array(reply.result.bytes)), 300)
})

test('复用 Worker 取消后立刻重跑严格串行释放旧位图，峰值不叠加双份 ImageBitmap 内存', async (t) => {
  const clean = buildCleanJpeg(800, 600, 64)
  const firstEncodeStarted = deferred()
  const releaseFirstEncode = deferred()
  let encodeCalls = 0
  let aliveBitmaps = 0
  let peakBitmaps = 0

  const harness = await createWorkerHarness(t, {
    decode: async () => {
      aliveBitmaps += 1
      peakBitmaps = Math.max(peakBitmaps, aliveBitmaps)
      let closed = false
      return {
        width: 800,
        height: 600,
        close() {
          if (closed) return
          closed = true
          aliveBitmaps -= 1
        },
      }
    },
    encodeBlob: async () => {
      encodeCalls += 1
      if (encodeCalls === 1) {
        firstEncodeStarted.resolve()
        await releaseFirstEncode.promise
      }
      return new Blob([clean], { type: 'image/jpeg' })
    },
  })

  // 发送任务 1（体积超目标上限，强制进入解码 + 编码流程）
  const oversizeSource = buildCleanJpeg(800, 600, 4096)
  harness.send({
    id: 1,
    kind: 'encode',
    bytes: oversizeSource.slice().buffer,
    target: { minBytes: 0, maxBytes: 512 },
    allowShrink: true,
    dpi: null,
  })
  await firstEncodeStarted.promise
  assert.equal(aliveBitmaps, 1)

  // 取消任务 1 后立刻重发任务 2：新任务必须等待旧任务释放位图后再解码
  harness.send({ id: 1, kind: 'cancel' })
  harness.send({
    id: 2,
    kind: 'encode',
    bytes: oversizeSource.slice().buffer,
    target: { minBytes: 0, maxBytes: 512 },
    allowShrink: true,
    dpi: null,
  })

  // 冲刷微任务，验证任务 1 尚未退出时任务 2 不会并发解码分配第二份位图
  for (let i = 0; i < 6; i += 1) await Promise.resolve()
  assert.equal(peakBitmaps, 1, '取消后立刻重跑不应在旧位图释放前并发解码新图')
  assert.equal(aliveBitmaps, 1)

  // 放行任务 1，验证旧位图释放、任务 2 顺利完成，且不泄露任务 1 的结果或错误
  releaseFirstEncode.resolve()
  const reply = await harness.waitFinalReply(2)
  assert.equal(reply.ok, true)
  assert.equal(reply.id, 2)
  assert.equal(peakBitmaps, 1)
  assert.equal(aliveBitmaps, 0)
  assert.equal(
    harness.replies.some((item) => item.id === 1 && (!item.ok || item.result)),
    false,
  )
})
