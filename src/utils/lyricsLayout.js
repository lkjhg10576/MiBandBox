/** 逐字页排版。播放时只切换焦点和亮字前缀，字号切换不改变换行点。 */
import { charWidthEm } from './textMetrics.js'
import { codePoints, lineIndexAt, litCount } from './lyricsTiming.js'

export function lyricMetrics(screen, safe) {
  const circle = screen.shape === 'circle'
  const side = circle ? Math.ceil((screen.w - safe.cardW) / 2) : Math.round(screen.w * 0.068)
  const font = Math.max(20, Math.min(31, Math.round(screen.w / 12)))
  const trFont = Math.max(15, Math.round(font * 0.67))
  const controls = circle ? safe.contentBottom - 44 : screen.h - 100
  const top = 100
  return {
    side, width: screen.w - 2 * side, top, height: controls - top - 10, controls,
    font, dim: Math.round(font * 0.84), pitch: font + 8,
    trFont, trPitch: trFont + 6, gap: Math.round(font * 0.78)
  }
}

function space(ch) {
  return ch === ' ' || ch === '\t' || ch === '　'
}

// 保留码点偏移，跳过折行空格也不改变后续字时。英文先尝试在词界换行。
export function wrapLyric(text, width, font) {
  const chars = codePoints(text)
  const rows = []
  // 短中文句尽量均衡折行，避免手环上一整行之后只剩一个字。
  const columns = Math.max(1, Math.floor((width - 2) / font))
  if (chars.length > columns && chars.length <= columns * 2 && /^[\u4e00-\u9fff]+$/.test(text)) {
    const cut = Math.ceil(chars.length / 2)
    return [{ text: text.slice(0, cut), start: 0, end: cut },
      { text: text.slice(cut), start: cut, end: chars.length }]
  }
  let start = 0
  while (start < chars.length) {
    while (start < chars.length && space(chars[start])) start++
    if (start === chars.length) break
    let end = start
    let boundary = -1
    let used = 0
    while (end < chars.length) {
      const ch = chars[end]
      const em = charWidthEm(ch.codePointAt(0))
      const advance = ch === '\t' ? font * 2 : /[mMWw@]/.test(ch) ? font : font * em
      if (used + advance > width - 2 && end > start) break
      used += advance
      if (space(ch) || em === 1) boundary = end + 1
      end++
    }
    if (end < chars.length && !space(chars[end]) && charWidthEm(chars[end].codePointAt(0)) < 1 && boundary > start) {
      end = boundary
    }
    if (end > start + 1 && end < chars.length && /[。，、！？：；”）]/.test(chars[end])) end--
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
    const center = Math.min(focus, Math.round(h / 2))
    if (i === 0) y -= center
    times.push(line.t)
    starts.push({ first: rows.length, count: main.length, target: y + center - focus })
    for (let k = 0; k < main.length; k++) {
      const r = main[k]
      rows.push({ id: rows.length, line: i, y, tr: false, text: r.text, start: r.start, end: r.end })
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
  return { rows, starts, times, charTimes: lines.map(line => line.ct), duration, height: m.height, focus,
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

/** 到下一个字、句或时钟边界才唤醒。用绝对播放时间查询，延迟回调直接追上真实进度。 */
export function lyricFrame(sheet, ms) {
  const idx = lineIndexAt(sheet.times, ms)
  const next = sheet.times[idx + 1]
  const intro = idx < 0
  const second = intro ? Math.ceil((next - ms) / 1000) : Math.floor(ms / 1000)
  const clock = intro ? next - (second - 1) * 1000 : (second + 1) * 1000
  const wake = Math.min(clock, next == null ? sheet.duration : next)
  const frame = { idx, second, wake, target: 0, brightThrough: -1, inkRow: -1, count: 0 }
  if (intro) return frame
  const block = sheet.starts[idx]
  const ct = sheet.charTimes[idx]
  frame.target = block.target
  if (!ct.length) {
    frame.brightThrough = block.first + block.count - 1
    return frame
  }
  const lit = litCount(ct, ms)
  if (lit < ct.length) frame.wake = Math.min(wake, ct[lit])
  let lo = block.first
  let hi = lo + block.count
  while (lo < hi) {
    const mid = (lo + hi) >> 1
    if (sheet.rows[mid].end <= lit) lo = mid + 1
    else hi = mid
  }
  frame.brightThrough = lo - 1
  const last = block.first + block.count - 1
  if (lo <= last && lit > sheet.rows[lo].start) {
    frame.inkRow = lo
    frame.count = lit - sheet.rows[lo].start
  }
  // 超长逐字句跟随正在唱的折行，普通句和译文始终作为一组移动。
  if (sheet.rows[last].y - block.target > sheet.height * 0.8) {
    const current = Math.min(last, lo)
    frame.target = Math.max(block.target, sheet.rows[current].y - sheet.focus)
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
