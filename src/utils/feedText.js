/**
 * 信息流文本码点与整数校验工具（仅 hot / rss 按需加载，不进 stock/fx）。
 */

/** Unicode 码点数（代理对算 1 个码点，不拆开 Emoji）。 */
export function codePointLength(str) {
  const s = String(str == null ? '' : str)
  let count = 0
  let i = 0
  while (i < s.length) {
    const c = s.charCodeAt(i)
    if (c >= 0xd800 && c <= 0xdbff && i + 1 < s.length) {
      const c2 = s.charCodeAt(i + 1)
      if (c2 >= 0xdc00 && c2 <= 0xdfff) {
        i += 2
        count++
        continue
      }
    }
    i++
    count++
  }
  return count
}

/** 按 Unicode 码点截断，不切开代理对。 */
export function truncateCodePoints(text, max) {
  const s = String(text == null ? '' : text)
  const limit = typeof max === 'number' && max > 0 ? Math.floor(max) : 0
  if (limit <= 0) return ''
  let out = ''
  let count = 0
  let i = 0
  while (i < s.length && count < limit) {
    const c = s.charCodeAt(i)
    let step = 1
    if (c >= 0xd800 && c <= 0xdbff && i + 1 < s.length) {
      const c2 = s.charCodeAt(i + 1)
      if (c2 >= 0xdc00 && c2 <= 0xdfff) step = 2
    }
    out += step === 2 ? s.substring(i, i + 2) : s.charAt(i)
    i += step
    count++
  }
  return out
}

export function asNonNegInt(value) {
  if (typeof value !== 'number' || !Number.isFinite(value) || Math.floor(value) !== value || value < 0) return -1
  return value
}

export function asPosInt(value) {
  const n = asNonNegInt(value)
  return n >= 1 ? n : -1
}
