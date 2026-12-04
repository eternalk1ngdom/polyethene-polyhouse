import type { CoverKey } from '../api/profileCovers'
import windowPanorama from '../assets/profile-window-panorama.webp'
import windowCloseup from '../assets/profile-window-closeup.webp'
import astrolabePanorama from '../assets/profile-astrolabe-panorama.webp'
import astrolabeCloseup from '../assets/profile-astrolabe-closeup.webp'
import koiPanorama from '../assets/profile-koi-panorama.webp'
import koiCloseup from '../assets/profile-koi-closeup.webp'

/** 单款官方卡面在桌面全景与手机近景下的静态图片地址。 */
export interface OfficialCoverAsset {
  /** 宽屏全景图（> 560px）。 */
  desktop: string
  /** 窄屏近景图（<= 560px）。 */
  mobile: string
}

/** 官方卡面静态资源映射；由 Vite 构建时打包为带哈希的静态地址。 */
export const officialCoverAssets: Readonly<Record<CoverKey, OfficialCoverAsset>> = {
  window: { desktop: windowPanorama, mobile: windowCloseup },
  astrolabe: { desktop: astrolabePanorama, mobile: astrolabeCloseup },
  koi: { desktop: koiPanorama, mobile: koiCloseup },
}

const MAX_DECODED_CACHE = 16
const decodedUrls = new Set<string>()
const inFlightPreloads = new Map<string, Promise<boolean>>()

/** 判断当前视口是否命中个人卡面窄屏近景断点（与 CSS @media (max-width: 560px) 保持一致）。 */
export function isMobileCoverViewport(): boolean {
  try {
    return (
      typeof globalThis.window !== 'undefined' &&
      typeof globalThis.window.matchMedia === 'function' &&
      globalThis.window.matchMedia('(max-width: 560px)').matches
    )
  } catch {
    return false
  }
}

/** 按当前视口断点解析对应官方卡面应加载的图片地址，避免桌面与手机互相多下多余尺寸。 */
export function resolveCoverImageUrl(key: CoverKey, mobile = isMobileCoverViewport()): string {
  const asset = officialCoverAssets[key]
  return mobile ? asset.mobile : asset.desktop
}

/** 查询指定图片地址在当前会话中是否已完成加载与解码，供回访首帧同步秒出。 */
export function isCoverUrlDecoded(url: string): boolean {
  return decodedUrls.has(url)
}

function rememberDecodedUrl(url: string): void {
  // 一次性本地 blob: URL 随时可能被 revoke，不写入全局静态图缓存以免挤出官方卡面。
  if (url.startsWith('blob:') || decodedUrls.has(url)) return
  if (decodedUrls.size >= MAX_DECODED_CACHE) {
    const oldest = decodedUrls.values().next().value
    if (oldest !== undefined) decodedUrls.delete(oldest)
  }
  decodedUrls.add(url)
}

/**
 * 预加载并解码目标卡面图片；同 URL 并发复用在途任务，解码成功后才通知界面淡入，消除半截绘制与闪烁。
 */
export function preloadCoverUrl(url: string): Promise<boolean> {
  if (!url) return Promise.resolve(false)
  if (decodedUrls.has(url)) return Promise.resolve(true)
  const existing = inFlightPreloads.get(url)
  if (existing) return existing
  const ImageCtor = globalThis.Image
  if (typeof ImageCtor !== 'function') return Promise.resolve(false)

  const promise = new Promise<boolean>((resolve) => {
    const image = new ImageCtor()
    let settled = false
    const finish = (ok: boolean): void => {
      if (settled) return
      settled = true
      image.onload = null
      image.onerror = null
      if (ok) rememberDecodedUrl(url)
      resolve(ok)
    }
    const decodeAndFinish = (): void => {
      if (typeof image.decode === 'function') {
        image
          .decode()
          .then(() => finish(true))
          .catch(() => {
            // 部分浏览器对刚完成的 blob/缓存图偶发 decode 拒绝，但图像像素已可读时仍允许展示。
            finish(image.complete && image.naturalWidth > 0)
          })
      } else {
        finish(true)
      }
    }
    image.decoding = 'async'
    image.onload = decodeAndFinish
    image.onerror = () => finish(false)
    image.src = url
    if (image.complete && image.naturalWidth > 0) {
      decodeAndFinish()
    }
  }).finally(() => {
    if (inFlightPreloads.get(url) === promise) {
      inFlightPreloads.delete(url)
    }
  })

  inFlightPreloads.set(url, promise)
  return promise
}

/** 预加载并解码指定官方卡面在当前视口断点下的静态图片。 */
export function preloadOfficialCover(key: CoverKey, mobile = isMobileCoverViewport()): Promise<boolean> {
  return preloadCoverUrl(resolveCoverImageUrl(key, mobile))
}

/** 清理内存解码缓存与在途记录，供测试后零污染复位。 */
export function clearDecodedCoverCache(): void {
  decodedUrls.clear()
  inFlightPreloads.clear()
}
