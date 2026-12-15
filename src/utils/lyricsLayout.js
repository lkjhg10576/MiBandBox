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

// 仅用 3 层（低性能模式 2 层）白字叠加出半字过渡，避免多层全行文字重绘把 CPU 拉满。
// 各层右侧缩进固定，播放时仅改变父容器宽度；末层使用纯白实色。
export function lyricFeather(radius, low) {
  const opacity = low ? [0.42, 1] : [0.24, 0.56, 1]
  return opacity.map((a, i) => ({
    inset: Math.round(2 * radius * i / (opacity.length - 1)),
    color: a === 1 ? '#FFFFFF' : 'rgba(255,255,255,' + a + ')'
  }))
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
  let minPitch = m.pitch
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
      rows.push({ id: rows.length, line: i, y, yPx: y + 'px', tr: false, text: r.text, start: r.start, end: r.end,
        sweep: line.ct.length > 0 && /^[\x20-\x7e\u3000-\u30ff\u3400-\u9fff\uac00-\ud7af\uff01-\uff60]+$/.test(r.text) })
      y += m.pitch
    }
    if (tr.length) {
      minPitch = Math.min(minPitch, m.trPitch)
      y += 3
    }
    for (let k = 0; k < tr.length; k++) {
      rows.push({ id: rows.length, line: i, y, yPx: y + 'px', tr: true, text: tr[k].text })
      y += m.trPitch
    }
    y += m.gap
  }
  const last = lines[lines.length - 1]
  const lastChar = last && last.ct.length ? last.ct[last.ct.length - 1] : 0
  const duration = last ? Math.max(last.t + Math.max(2000, codePoints(last.text).length * 400), lastChar + 800) : 0
  // 至少覆盖两屏，另留一行给顶部被截断的文字。整曲只创建一次这些文本节点。
  const windowSize = Math.min(rows.length, Math.ceil(2 * m.height / minPitch) + 2)
  let hasSweep = false
  for (let i = 0; i < rows.length; i++) {
    if (rows[i].sweep || (lines[rows[i].line] && lines[rows[i].line].ct.length > 0)) {
      hasSweep = true
      break
    }
  }
  return { rows, starts, times, charTimes: lines.map(line => line.ct), duration, height: m.height, focus, font: m.font, windowSize,
    featherRadius: m.featherRadius, hasSweep,
    sidePx: m.side + 'px', widthPx: m.width + 'px', pitchPx: m.pitch + 'px', fontPx: m.font + 'px',
    trPitchPx: m.trPitch + 'px', trFontPx: m.trFont + 'px',
    contentH: Math.max(m.height, y - m.gap + m.height - focus) }
}

/** 前后各保留至少半屏，滚动过程中可同时覆盖出发和到达位置。 */
export function lyricWindow(sheet, top, old) {
  const rows = sheet.rows
  const h = sheet.height
  const margin = Math.round(h / 4)
  if (old && (old.first === 0 || old.top <= top - margin) &&
      (old.end === rows.length || old.bottom >= top + h + margin)) return old
  let lo = 0
  let hi = rows.length
  while (lo < hi) {
    const mid = (lo + hi) >> 1
    if (rows[mid].y < top - h / 2) lo = mid + 1
    else hi = mid
  }
  const first = Math.min(rows.length - sheet.windowSize, Math.max(0, lo - 1))
  const end = first + sheet.windowSize
  return { first, end, top: rows[first] ? rows[first].y : 0,
    bottom: rows[end] ? rows[end].y : sheet.contentH, rows: rows.slice(first, end) }
}

export function coversLyrics(sheet, win, top) {
  return win && (win.first === 0 || win.top <= top) &&
    (win.end === sheet.rows.length || win.bottom >= top + sheet.height)
}

function rowStyle(sheet, r, color) {
  const hPx = r.tr ? sheet.trPitchPx : sheet.pitchPx
  return {
    left: sheet.sidePx,
    top: r.yPx || (r.y + 'px'),
    width: sheet.widthPx,
    height: hPx,
    lineHeight: hPx,
    fontSize: r.tr ? sheet.trFontPx : sheet.fontPx,
    color
  }
}

// 每行按原始行号固定映射到一个槽。仅复写被回收的槽和真正变色的行，
// 并将样式聚合成单对象 `st`，避免动态 CSS 串解析及多次触发同一节点的 watcher。
export function syncLyricRows(slots, win, frame, sheet) {
  const focus = frame.idx
  const rows = win.rows
  const n = rows.length
  for (let i = 0; i < n; i++) {
    const r = rows[i]
    const k = r.id % n
    const color = r.line === focus
      ? (r.tr ? '#DCE6F7' : (r.id <= frame.brightThrough ? '#FFFFFF' : '#8E9DB6'))
      : (r.tr || Math.abs(r.line - focus) > 1 ? '#76859F' : '#8998B0')
    const slot = slots[k]
    if (!slot) {
      const s = { slot: k, line: r.line, text: r.text, y: r.y, tr: r.tr, color }
      if (sheet) s.st = rowStyle(sheet, r, color)
      slots[k] = s
      continue
    }
    const moved = slot.y !== r.y || slot.line !== r.line
    const colored = slot.color !== color
    if (moved) {
      slot.y = r.y
      slot.line = r.line
      if (slot.text !== r.text) slot.text = r.text
      if (slot.tr !== r.tr) slot.tr = r.tr
    }
    if (colored) slot.color = color
    if (sheet && (moved || colored || !slot.st)) {
      slot.st = rowStyle(sheet, r, color)
    }
  }
}

// 时间轴只有起点。长音跟到下个字，超长间隔沿用 520ms 唱完后停顿的策略。
const LONG_GAP = 1200
const MIN_SWEEP = 80

// 相邻字共享同一羽化中心。遇到折行、停顿或整字点亮时，让软边走出已完成的笔画。
function sweepAt(frame, sheet, row, lit, stop, ms, stepMs, cursor) {
  const ct = sheet.charTimes[frame.idx]
  const count = lit - row.start
  const start = ct[lit - 1]
  const gap = (lit < ct.length ? Math.min(ct[lit], stop) : stop) - start
  const span = gap > LONG_GAP ? 520 : gap
  if (span < MIN_SWEEP || ms >= start + span || start === ct[lit - 2] || space(row.text[count - 1])) return
  // 只缓存当前折行的字宽进度。连续帧不再反复测量整段英文前缀。
  if (cursor.row !== row || cursor.pos >= count) {
    cursor.row = row
    cursor.pos = 0
    cursor.em = 0
  }
  while (cursor.pos < count - 1) cursor.em += advanceEm(row.text[cursor.pos++])
  const em = cursor.em
  const prevGap = start - ct[lit - 2]
  const restart = count > 1 && (prevGap > LONG_GAP || prevGap < MIN_SWEEP || ct[lit - 2] === ct[lit - 3])
  const from = em * sheet.font + (restart ? sheet.featherRadius : 0)
  const to = (em + advanceEm(row.text[count - 1])) * sheet.font +
    (lit === row.end || span < gap ? sheet.featherRadius : 0)
  frame.clip = Math.max(1, Math.round(from + (to - from) * (ms - start) / span))
  frame.wake = Math.min(frame.wake, ms + stepMs, start + span)
}

/** 用绝对时间追帧。仅在扫亮期间加密刷新，停顿、行时歌词及前奏均按事件唤醒。 */
export function lyricFrame(sheet, ms, stepMs, cursor) {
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
    if (stepMs && row.sweep) sweepAt(frame, sheet, row, lit, stop, ms, stepMs, cursor || {})
    if (!frame.clip && lit === row.end) frame.brightThrough = lo
    else {
      frame.inkRow = lo
      frame.count = lit - row.start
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
      Math.abs(frame.target - previous) >= sheet.height) return ms
  const t = sheet.times[i]
  return sheet.times[i + 1] - t < 550 ? ms : Math.max(ms, t + 120)
}
