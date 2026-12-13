/** 星潮 RSS 订阅链接可选筛选参数。 */
export interface TrendRssUrlOptions {
  /** 可选 8 大技术赛道代号（空串或未传表示订阅全站）。 */
  cat?: string
  /** 可选主编程语言（空串或未传表示不限语言）。 */
  lang?: string
}

/**
 * 依据接口基准地址与页面源地址拼接可供外部 RSS 阅读器直接订阅的绝对 URL。
 * 保持纯函数零 DOM 依赖：若 apiBaseUrl 已为 http(s) 绝对地址则直接使用，否则结合页面 origin 解析。
 */
export function buildTrendRssUrl(
  apiBaseUrl: string,
  pageOrigin: string,
  options: TrendRssUrlOptions = {},
): string {
  const rawBase = apiBaseUrl.trim() || '/api'
  const strippedBase = rawBase.replace(/\/+$/, '')
  let endpoint: string

  if (/^https?:\/\//i.test(strippedBase)) {
    endpoint = `${strippedBase}/trend/rss.xml`
  } else {
    const cleanOrigin = pageOrigin.trim().replace(/\/+$/, '')
    const pathPrefix = strippedBase.startsWith('/') ? strippedBase : `/${strippedBase}`
    endpoint = cleanOrigin ? `${cleanOrigin}${pathPrefix}/trend/rss.xml` : `${pathPrefix}/trend/rss.xml`
  }

  const params = new URLSearchParams()
  const cat = options.cat?.trim()
  const lang = options.lang?.trim()
  if (cat) params.set('cat', cat)
  if (lang) params.set('lang', lang)
  const query = params.toString()
  return query ? `${endpoint}?${query}` : endpoint
}
