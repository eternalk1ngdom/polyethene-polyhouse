/**
 * 关键词安全切片高亮片段，交由视图层使用原生文本节点与 <mark> 渲染，彻底杜绝 HTML 字符串注入风险。
 */
export interface HighlightSegment {
  /** 当前片段对应的原始文本。 */
  text: string
  /** 是否命中搜索关键词。 */
  hit: boolean
}

const MAX_QUERY_TOKENS = 8

function escapeRegExp(source: string): string {
  return source.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')
}

/**
 * 将正文按搜索关键词拆分为“普通文本 / 命中片段”交替数组（不区分大小写，支持空格分隔多词）。
 * 当正文为空返回空数组；当搜索词为空或未命中时原样返回单段非命中文本。
 */
export function splitHighlightSegments(text: string, query: string): HighlightSegment[] {
  if (!text) return []
  const tokens = Array.from(
    new Set(
      query
        .trim()
        .split(/\s+/)
        .map((item) => item.trim())
        .filter((item) => item.length > 0),
    ),
  )
    .slice(0, MAX_QUERY_TOKENS)
    .sort((a, b) => b.length - a.length)

  if (!tokens.length) {
    return [{ text, hit: false }]
  }

  const pattern = new RegExp(`(${tokens.map(escapeRegExp).join('|')})`, 'gi')
  const segments: HighlightSegment[] = []
  let lastIndex = 0

  for (const match of text.matchAll(pattern)) {
    const start = match.index ?? 0
    const matched = match[0]
    if (!matched) continue
    if (start > lastIndex) {
      segments.push({ text: text.slice(lastIndex, start), hit: false })
    }
    segments.push({ text: matched, hit: true })
    lastIndex = start + matched.length
  }

  if (lastIndex === 0) {
    return [{ text, hit: false }]
  }
  if (lastIndex < text.length) {
    segments.push({ text: text.slice(lastIndex), hit: false })
  }
  return segments
}
