/**
 * 歌词时间轴归一、自走兜底、双语配对展开与播放查询（纯函数，无 @system.* 依赖，可 Node 单测）。
 */

const VALID_FMTS = { plain: 1, line: 1, word: 1, enhanced: 1 }

/** 按 Unicode 码点拆分字符串。 */
export function codePoints(str) {
  return Array.from(String(str == null ? '' : str))
}

function isIntAtLeast(v, min) {
  return typeof v === 'number' && isFinite(v) && Math.floor(v) === v && v >= min
}

/**
 * 解析侧车时间轴文本（JSON）。
 * 返回 `{ ok, fmt, lt, ct, pair }`。
 */
export function parseTimingText(text) {
  const empty = { ok: false, fmt: 'plain', lt: [], ct: null, pair: [] }
  if (text == null) return empty
  let obj
  if (typeof text === 'string') {
    if (!text) return empty
    try {
      obj = JSON.parse(text)
    } catch (e) {
      return empty
    }
  } else if (typeof text === 'object' && !Array.isArray(text)) {
    obj = text
  } else {
    return empty
  }

  if (!obj || typeof obj !== 'object' || Array.isArray(obj)) return empty
  if (!Array.isArray(obj.lt) || obj.lt.length === 0) return empty

  const lt = []
  for (let i = 0; i < obj.lt.length; i++) {
    if (!isIntAtLeast(obj.lt[i], -1)) return empty
    lt.push(obj.lt[i])
  }

  const fmt = typeof obj.fmt === 'string' && VALID_FMTS[obj.fmt] ? obj.fmt : (obj.ct ? 'word' : 'line')

  let ct = null
  if (obj.ct != null) {
    if (!Array.isArray(obj.ct) || obj.ct.length !== lt.length) return empty
    ct = []
    for (let i = 0; i < obj.ct.length; i++) {
      const row = obj.ct[i]
      if (!Array.isArray(row)) return empty
      const outRow = []
      for (let k = 0; k < row.length; k++) {
        if (!isIntAtLeast(row[k], -1)) return empty
        outRow.push(row[k])
      }
      ct.push(outRow)
    }
  }

  const pair = []
  if (obj.pair != null) {
    if (!Array.isArray(obj.pair)) return empty
    for (let i = 0; i < obj.pair.length; i++) {
      const p = obj.pair[i]
      if (!Array.isArray(p) || p.length !== 2) return empty
      if (!isIntAtLeast(p[0], 0) || !isIntAtLeast(p[1], 0)) return empty
      pair.push([p[0], p[1]])
    }
  }

  return { ok: true, fmt, lt, ct, pair }
}

/**
 * 行时间和配对决定播放顺序。仅使用和正文码点一一对应、单调的字时。
 * 混合歌词的空数组、旧数据的 -1 和损坏的字时只让该句整行亮起。
 */
export function normalizeTiming(lines, timing) {
  if (!Array.isArray(lines) || lines.length === 0) return null
  if (!timing || !timing.ok || !Array.isArray(timing.lt)) return null
  if (timing.lt.length !== lines.length) return null

  let hasAnyValid = false
  for (let i = 0; i < timing.lt.length; i++) {
    if (!isIntAtLeast(timing.lt[i], -1)) return null
    if (timing.lt[i] >= 0) hasAnyValid = true
  }
  if (!hasAnyValid) return null

  const pair = []
  const rawPair = Array.isArray(timing.pair) ? timing.pair : []
  for (let i = 0; i < rawPair.length; i++) {
    const p = rawPair[i]
    if (!Array.isArray(p) || p.length !== 2) return null
    const m = p[0]
    const s = p[1]
    if (!isIntAtLeast(m, 0) || !isIntAtLeast(s, 0)) return null
    if (m >= lines.length || s >= lines.length || m === s) return null
    pair.push([m, s])
  }

  const lt = []
  const ct = []
  const useWords = timing.fmt === 'word' || timing.fmt === 'enhanced'
  for (let i = 0; i < lines.length; i++) {
    const t = timing.lt[i]
    lt.push(t < 0 ? (i ? lt[i - 1] : 0) : t)
    const row = useWords && timing.ct && timing.ct[i]
    let valid = t >= 0 && Array.isArray(row) && row.length > 0 && row.length === codePoints(lines[i]).length
    for (let k = 0; valid && k < row.length; k++) {
      if (!isIntAtLeast(row[k], 0) || (k && row[k] < row[k - 1])) valid = false
    }
    ct.push(valid ? row : [])
  }

  return { lt, ct, pair }
}

/**
 * 纯文本仅按字数安排每行停留时间，不生成逐字进度。
 */
export function uniformTiming(lines, charMs, gapMs) {
  if (!Array.isArray(lines) || lines.length === 0) {
    return { lt: [], ct: [], pair: [] }
  }
  const cMs = typeof charMs === 'number' && charMs > 0 ? charMs : 280
  const gMs = typeof gapMs === 'number' && gapMs >= 0 ? gapMs : 400
  const lt = new Array(lines.length)
  const ct = new Array(lines.length)
  let t = 0
  for (let i = 0; i < lines.length; i++) {
    const n = codePoints(lines[i]).length
    const dur = Math.max(1200, n * cMs)
    lt[i] = t
    ct[i] = []
    t += dur + gMs
  }
  return { lt, ct, pair: [] }
}

/**
 * 按配对合并生成显示行数组：`[{ text, t, ct, tr }]`。
 * 被配为翻译的行不单独成行；若某条配对下标非法或冲突，忽略该配对，原行保留不丢失内容。
 */
export function buildDisplayLines(lines, timing) {
  if (!Array.isArray(lines) || lines.length === 0) return []
  const lt = timing && Array.isArray(timing.lt) ? timing.lt : []
  const ct = timing && Array.isArray(timing.ct) ? timing.ct : []
  const rawPair = timing && Array.isArray(timing.pair) ? timing.pair : []

  const trByMain = Object.create(null)
  const isSub = Object.create(null)
  const isMain = Object.create(null)

  for (let i = 0; i < rawPair.length; i++) {
    const p = rawPair[i]
    if (!Array.isArray(p) || p.length !== 2) continue
    const m = p[0]
    const s = p[1]
    if (!isIntAtLeast(m, 0) || !isIntAtLeast(s, 0)) continue
    if (m >= lines.length || s >= lines.length || m === s) continue
    if (isSub[s] || isMain[s] || isSub[m] || isMain[m]) continue
    isMain[m] = true
    isSub[s] = true
    trByMain[m] = lines[s]
  }

  const rows = []
  let sorted = true
  let prevT = -Infinity
  for (let i = 0; i < lines.length; i++) {
    if (isSub[i]) continue
    const t = typeof lt[i] === 'number' ? lt[i] : 0
    if (t < prevT) sorted = false
    prevT = t
    rows.push({
      text: lines[i],
      t,
      ct: Array.isArray(ct[i]) ? ct[i] : [],
      tr: trByMain[i] || '',
      idx: i
    })
  }

  if (!sorted) {
    rows.sort((a, b) => (a.t !== b.t ? a.t - b.t : a.idx - b.idx))
  }

  return rows.map((r) => ({ text: r.text, t: r.t, ct: r.ct, tr: r.tr }))
}

/**
 * 二分查找当前时间点所在的歌词行索引；前奏（elapsed < lt[0]）或空数组返回 -1。
 */
export function lineIndexAt(lt, elapsed) {
  if (!Array.isArray(lt) || lt.length === 0) return -1
  if (elapsed < lt[0]) return -1
  let lo = 0
  let hi = lt.length - 1
  let ans = 0
  while (lo <= hi) {
    const mid = (lo + hi) >> 1
    if (lt[mid] <= elapsed) {
      ans = mid
      lo = mid + 1
    } else {
      hi = mid - 1
    }
  }
  return ans
}

/**
 * 二分计算当前行已点亮的字符数（ct[k] <= elapsed）。
 */
export function litCount(ct, elapsed) {
  if (!Array.isArray(ct) || ct.length === 0) return 0
  let lo = 0
  let hi = ct.length
  while (lo < hi) {
    const mid = (lo + hi) >> 1
    if (ct[mid] <= elapsed) lo = mid + 1
    else hi = mid
  }
  return lo
}

export default {
  codePoints,
  parseTimingText,
  normalizeTiming,
  uniformTiming,
  buildDisplayLines,
  lineIndexAt,
  litCount
}
