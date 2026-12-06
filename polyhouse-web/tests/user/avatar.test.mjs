import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import test from 'node:test'
import ts from 'typescript'

const source = await readFile(new URL('../../src/core/avatarCrop.ts', import.meta.url), 'utf8')
const compiled = ts.transpileModule(source, {
  compilerOptions: { module: ts.ModuleKind.ESNext, target: ts.ScriptTarget.ES2022 },
}).outputText
const {
  initialCrop,
  cropScale,
  clampCrop,
  zoomCrop,
  avatarSourceSize,
  avatarWebpSourceSize,
  isAnimatedPng,
  bytesToBase64,
} = await import(
  `data:text/javascript;base64,${Buffer.from(compiled).toString('base64')}`
)

test('横图纵图居中覆盖且任意拖动不露出空边', () => {
  for (const [width, height] of [
    [1600, 900],
    [600, 1200],
    [32, 32],
  ]) {
    const crop = initialCrop(width, height)
    const scale = cropScale(crop)
    assert.ok(width * scale >= 256 && height * scale >= 256)
    assert.equal(crop.x, (256 - width * scale) / 2)
    for (const position of [-10000, 10000]) {
      const moved = clampCrop({ ...crop, x: position, y: position })
      assert.ok(moved.x <= 0 && moved.y <= 0)
      assert.ok(moved.x + width * scale >= 256 && moved.y + height * scale >= 256)
    }
  }
})

test('缩放保持视口中心并限制在一至三倍', () => {
  const crop = initialCrop(800, 600)
  const enlarged = zoomCrop(crop, 2)
  assert.equal((128 - enlarged.x) / cropScale(enlarged), (128 - crop.x) / cropScale(crop))
  assert.equal(zoomCrop(crop, 100).zoom, 3)
  assert.equal(zoomCrop(crop, 0).zoom, 1)
})

test('在分配像素前读取 PNG/JPEG 尺寸并拒绝截断或伪造格式', () => {
  const png = new Uint8Array(24)
  png.set([137, 80, 78, 71, 13, 10, 26, 10])
  const view = new DataView(png.buffer)
  view.setUint32(8, 13)
  view.setUint32(12, 0x49484452)
  view.setUint32(16, 65535)
  view.setUint32(20, 256)
  assert.deepEqual(avatarSourceSize(png), { width: 65535, height: 256 })
  assert.deepEqual(
    avatarSourceSize(Uint8Array.from([255, 216, 255, 192, 0, 8, 8, 1, 0, 2, 0, 1])),
    { width: 512, height: 256 },
  )
  assert.equal(avatarSourceSize(png.slice(0, 10)), null)
  assert.equal(avatarSourceSize(new Uint8Array([255, 216, 255, 192, 255, 255])), null)
  assert.equal(avatarSourceSize(new TextEncoder().encode('<svg/>')), null)
})

test('WebP 头像原图先检查尺寸并拒绝动画和截断容器', () => {
  const bytes = new Uint8Array(30)
  const view = new DataView(bytes.buffer)
  view.setUint32(0, 0x52494646)
  view.setUint32(4, bytes.length - 8, true)
  view.setUint32(8, 0x57454250)
  view.setUint32(12, 0x56503858)
  view.setUint32(16, 10, true)
  view.setUint16(24, 479, true)
  view.setUint16(27, 639, true)
  assert.deepEqual(avatarWebpSourceSize(bytes), { width: 480, height: 640 })
  assert.equal(avatarWebpSourceSize(bytes.subarray(0, -1)), null)
  view.setUint8(20, 2)
  assert.equal(avatarWebpSourceSize(bytes), null)
})

test('识别 APNG 动画块并安全处理静态 PNG 与异常块长度', () => {
  // 静态 PNG：签名(8) + IHDR(25) + IEND(12) = 45 字节
  const staticPng = new Uint8Array(45)
  staticPng.set([137, 80, 78, 71, 13, 10, 26, 10])
  const staticView = new DataView(staticPng.buffer)
  staticView.setUint32(8, 13)
  staticView.setUint32(12, 0x49484452)
  staticView.setUint32(33, 0)
  staticView.setUint32(37, 0x49454e44)
  assert.equal(isAnimatedPng(staticPng), false)

  // APNG：签名(8) + IHDR(25) + acTL(20) = 53 字节
  const apng = new Uint8Array(53)
  apng.set(staticPng.subarray(0, 33))
  const apngView = new DataView(apng.buffer)
  apngView.setUint32(33, 8)
  apngView.setUint32(37, 0x6163544c)
  assert.equal(isAnimatedPng(apng), true)

  // 畸形超大块长度必须立即安全退出而不死循环或误判
  const malformed = new Uint8Array(33)
  malformed.set(staticPng.subarray(0, 33))
  new DataView(malformed.buffer).setUint32(8, 0xfffffff0)
  assert.equal(isAnimatedPng(malformed), false)
  assert.equal(isAnimatedPng(new Uint8Array([0xff, 0xd8, 0xff, 0xe0])), false)
})

test('分块 Base64 编码对大字节数组不爆栈且结果与标准编码逐字节一致', () => {
  // 140 KiB 远超单次 Function.prototype.apply / 展开运算符的参数栈上限
  const large = new Uint8Array(140 * 1024)
  for (let index = 0; index < large.length; index++) large[index] = (index * 31) & 0xff
  assert.equal(bytesToBase64(large), Buffer.from(large).toString('base64'))
  assert.equal(bytesToBase64(new Uint8Array(0)), '')
})
