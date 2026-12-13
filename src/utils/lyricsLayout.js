/** 歌词排版。前后句沿用同一字号和断行点，换句只动位置和颜色。 */
import { codePoints, lineIndexAt, litCount } from './lyricsTiming.js'

export { lyricMetrics } from './lyricMetrics.js'

function space(ch) {
  return ch === ' ' || ch === '\t' || ch === '　'
}

// 折行取字体的常见字宽，比 textMetrics 的防低估上限更接近实际字形。
// 中文仍按 1em，因此跑道屏每行稳定为 7 字。英文只在词界换行。
function advanceEm(ch) {
  const code = ch.codePointAt(0)
  if (code === 9) return 2
  if (code === 32 || code === 0x3000) return 0.34
  if (code < 128) {
    if (/[ijlI]/.test(ch)) return 0.3
    if (/[frt]/.test(ch)) return 0.42
    if (/[mwMW@]/.test(ch)) return 0.88
    if (code >= 65 && code <= 90) return 0.72
    if (code >= 48 && code <= 57) return 0.6
    if (code < 65 || code > 122) return 0.36
    return 0.6
  }
  return 1
}

// 保留码点偏移，跳过折行空格也不改变后续字时。英文先尝试在词界换行。
export function wrapLyric(text, width, font) {
  const chars = codePoints(text)
  const rows = []
  let start = 0
  while (start < chars.length) {
    while (start < chars.length && space(chars[start])) start++
    if (start === chars.length) break
    let end = start
    let boundary = -1
    let used = 0
    while (end < chars.length) {
      const ch = chars[end]
      const em = advanceEm(ch)
      const advance = font * em
      if (used + advance > width && end > start) break
      used += advance
      if (space(ch) || em === 1) boundary = end + 1
      end++
    }
    if (end < chars.length && !space(chars[end]) && advanceEm(chars[end]) < 1 && boundary > start) {
      end = boundary
    }
    if (end > start + 1 && end < chars.length && /[。，、！？：；”）,.!?]/.test(chars[end])) end--
    let last = end
    while (last > start && space(chars[last - 1])) last--
    rows.push({ text: chars.slice(start, last).join(''), start, end: last })
    start = end
  }
  if (!rows.length) rows.push({ text: '', start: 0, end: 0 })
  return rows
}

/** 同一套纵坐标供原生滚动与手动浏览共用。首尾留足空间让第一句、末句也能停在焦点。 */
export function layoutLyrics(lines, metrics) {
  const m = metrics
  const rows = []
  const starts = []
  const times = []
  const focus = Math.round(m.height * 0.44)
  let y = focus
  for (let i = 0; i < lines.length; i++) {
    const line = lines[i]
    const main = wrapLyric(line.text, m.width, m.font)
    const tr = line.tr ? wrapLyric(line.tr, m.width, m.trFont) : []
    const h = main.length * m.pitch + (tr.length ? 3 + tr.length * m.trPitch : 0)
    const center = Math.min(focus - 22, Math.round(h / 2))
    if (i === 0) y -= center
    times.push(line.t)
    starts.push({ first: rows.length, count: main.length, target: y + center - focus, bottom: y + h })
    for (let k = 0; k < main.length; k++) {
      const r = main[k]
      rows.push({ id: rows.length, line: i, y, tr: false, text: r.text, start: r.start, end: r.end,
        sweep: line.ct.length > 0 && /^[\u3400-\u9fff\u3000-\u303f\uff01-\uff60 ]+$/.test(r.text) })
      y += m.pitch
    }
    if (tr.length) y += 3
    for (let k = 0; k < tr.length; k++) {
      rows.push({ id: rows.length, line: i, y, tr: true, text: tr[k].text })
      y += m.trPitch
    }
    y += m.gap
  }
  const last = lines[lines.length - 1]
  const lastChar = last && last.ct.length ? last.ct[last.ct.length - 1] : 0
  const duration = last ? Math.max(last.t + Math.max(2000, codePoints(last.text).length * 400), lastChar + 800) : 0
  return { rows, starts, times, charTimes: lines.map(line => line.ct), duration, height: m.height, focus, font: m.font,
    contentH: Math.max(m.height, y - m.gap + m.height - focus) }
}

/** 仅保留视口附近的行。余量足够时沿用同一数组，滚动事件不触发重新排版。 */
export function lyricWindow(sheet, top, old) {
  const rows = sheet.rows
  const h = sheet.height
  const margin = Math.round(h / 3)
  if (old && (old.first === 0 || old.top <= top - margin) &&
      (old.end === rows.length || old.bottom >= top + h + margin)) return old
  let lo = 0
  let hi = rows.length
  while (lo < hi) {
    const mid = (lo + hi) >> 1
    if (rows[mid].y < top - h) lo = mid + 1
    else hi = mid
  }
  const first = Math.max(0, lo - 1)
  let end = first
  while (end < rows.length && rows[end].y < top + 2 * h) end++
  return { first, end, top: rows[first] ? rows[first].y : 0,
    bottom: rows[end] ? rows[end].y : sheet.contentH, rows: rows.slice(first, end) }
}

/** 用绝对时间追帧。仅在全角字扫亮期间加密刷新，停顿、行时歌词及前奏均按事件唤醒。 */
export function lyricFrame(sheet, ms, stepMs) {
  const idx = lineIndexAt(sheet.times, ms)
  const next = sheet.times[idx + 1]
  const intro = idx < 0
  const second = intro ? Math.ceil((next - ms) / 1000) : Math.floor(ms / 1000)
  const clock = intro ? next - (second - 1) * 1000 : (second + 1) * 1000
  const wake = Math.min(clock, next == null ? sheet.duration : next)
  const frame = { idx, second, wake, target: 0, brightThrough: -1, inkRow: -1, count: 0, clip: 0 }
  if (intro) return frame
  const block = sheet.starts[idx]
  const ct = sheet.charTimes[idx]
  frame.target = block.target
  const stop = next == null ? sheet.duration : next
  const overflow = block.bottom + 22 - block.target - sheet.height
  if (!ct.length) {
    frame.brightThrough = block.first + block.count - 1
    // 无字时也要让超长句的尾部进入视口，保留上下文，不臆造字时。
    if (overflow > 0 && stop > sheet.times[idx]) {
      const steps = Math.ceil(overflow / (sheet.height * 0.55))
      const span = (stop - sheet.times[idx]) / (steps + 1)
      const part = Math.min(steps, Math.floor((ms - sheet.times[idx]) / span))
      frame.target += Math.round(overflow * part / steps)
      frame.wake = Math.min(frame.wake, Math.ceil(sheet.times[idx] + (part + 1) * span))
    }
    return frame
  }
  const lit = litCount(ct, ms)
  if (lit < ct.length) frame.wake = Math.min(wake, ct[lit])
  let lo = block.first
  let hi = lo + block.count
  while (lo < hi) {
    const mid = (lo + hi) >> 1
    if (sheet.rows[mid].end < lit) lo = mid + 1
    else hi = mid
  }
  frame.brightThrough = lo - 1
  const last = block.first + block.count - 1
  const row = sheet.rows[lo]
  if (lo <= last && lit > row.start) {
    const count = lit - row.start
    // 同一字时的多个字一起亮。不同宽度的拉丁字母让原生文字前缀精确定位。
    if (stepMs && row.sweep && row.text[count - 1] !== ' ' && ct[lit - 2] !== ct[lit - 1]) {
      const start = ct[lit - 1]
      const span = Math.min(520, (lit < ct.length ? Math.min(ct[lit], stop) : stop) - start)
      if (span >= 110 && ms < start + span) {
        let em = count - 1
        for (let i = 0; i < count - 1; i++) if (row.text[i] === ' ') em -= 0.75
        frame.clip = Math.round((em + 0.12 + 0.88 * (ms - start) / span) * sheet.font)
        frame.wake = Math.min(frame.wake, ms + stepMs, start + span)
      }
    }
    if (!frame.clip && lit === row.end) frame.brightThrough = lo
    else {
      frame.inkRow = lo
      frame.count = count
    }
  }
  // 超长逐字句跟随正在唱的折行，普通句和译文始终作为一组移动。
  if (overflow > 0) {
    const current = Math.min(last, lo)
    frame.target += Math.min(overflow, Math.max(0, sheet.rows[current].y - block.target - sheet.focus))
  }
  return frame
}

// 先点亮新句，再让原生滚动接上。快速连句、跨屏和跳转不等待。
export function followAt(sheet, frame, previous, ms) {
  const i = frame.idx
  if (i <= 0 || previous == null || previous === frame.target ||
      Math.abs(frame.target - previous) > sheet.height / 2) return ms
  const t = sheet.times[i]
  return sheet.times[i + 1] - t < 550 ? ms : Math.max(ms, t + 120)
}
