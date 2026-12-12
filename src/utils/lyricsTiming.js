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

  const fmt = typeof obj.fmt === 'string' && VALID_FMTS[obj.fmt] ? obj.fmt : 'line'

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

/** 根据行级时间戳补算单行逐字时间（跳过配对搭档行，末行给 max(2000, 字数*400)）。 */
function synthesizeCharRow(idx, lt, partnerOf, sortedTimes, isMonotonic, charCount) {
  if (charCount === 0) return []
  const startT = lt[idx]
  let nextT = -1
  for (let j = idx + 1; j < lt.length; j++) {
    if (partnerOf[idx] === j) continue
    if (lt[j] > startT) {
      nextT = lt[j]
      break
    }
  }
  if (!isMonotonic) {
    for (let k = 0; k < sortedTimes.length; k++) {
      if (sortedTimes[k] > startT) {
        if (nextT < 0 || sortedTimes[k] < nextT) {
          const pIdx = partnerOf[idx]
          if (pIdx !== undefined && sortedTimes[k] === lt[pIdx]) continue
          nextT = sortedTimes[k]
        }
        break
      }
    }
  }
  const endT = nextT > startT ? nextT : startT + Math.max(2000, charCount * 400)
  const span = Math.max(0, endT - startT)
  const row = []
  for (let k = 0; k < charCount; k++) {
    row.push(startT + Math.floor((k * span) / charCount))
  }
  return row
}

/**
 * 校验并归一侧车时间轴。
 * 任一项与正文不匹配（行数不等、ct 码点数不符、pair 下标越界或全无有效时间戳）→ 判废返回 null。
 *
 * @param {string[]} lines
 * @param {object} timing parseTimingText 的结果
 * @returns {{ lt: number[], ct: number[][], pair: Array<[number, number]> } | null}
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

  const counts = new Array(lines.length)
  for (let i = 0; i < lines.length; i++) {
    counts[i] = codePoints(lines[i]).length
  }

  if (timing.ct != null) {
    if (!Array.isArray(timing.ct) || timing.ct.length !== lines.length) return null
    for (let i = 0; i < lines.length; i++) {
      const row = timing.ct[i]
      if (!Array.isArray(row) || row.length !== counts[i]) return null
      for (let k = 0; k < row.length; k++) {
        if (!isIntAtLeast(row[k], -1)) return null
      }
    }
  }

  // 将混合在有时间轴歌词里的 -1 行归一成非递减时刻
  const lt = new Array(lines.length)
  for (let i = 0; i < lines.length; i++) {
    if (timing.lt[i] >= 0) lt[i] = timing.lt[i]
    else lt[i] = i === 0 ? 0 : lt[i - 1]
  }

  const partnerOf = Object.create(null)
  for (let i = 0; i < pair.length; i++) {
    partnerOf[pair[i][0]] = pair[i][1]
    partnerOf[pair[i][1]] = pair[i][0]
  }

  let isMonotonic = true
  let prev = -1
  const sortedTimes = []
  for (let i = 0; i < lt.length; i++) {
    if (lt[i] < prev) isMonotonic = false
    prev = lt[i]
    sortedTimes.push(lt[i])
  }
  sortedTimes.sort((a, b) => a - b)

  const ct = new Array(lines.length)
  for (let i = 0; i < lines.length; i++) {
    if (timing.ct && timing.lt[i] >= 0) {
      ct[i] = timing.ct[i].slice()
    } else {
      ct[i] = synthesizeCharRow(i, lt, partnerOf, sortedTimes, isMonotonic, counts[i])
    }
  }

  return { lt, ct, pair }
}

/**
 * 无时间轴时的自走节奏兜底（pair 为空）。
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
    const row = new Array(n)
    for (let k = 0; k < n; k++) {
      row[k] = t + Math.floor((k * dur) / n)
    }
    ct[i] = row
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
