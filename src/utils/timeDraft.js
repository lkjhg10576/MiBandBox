/**
 * 时间草稿纯函数（numinput 时间键盘状态机 + 24 小时制解析）。
 *
 * 从 timezone.js 拆出的零数据依赖模块：数字键盘页只需要这里的时间按键/校验
 * 逻辑，不应连带携带 35KB 的全球城市数据（见 docs/tall-shore-ibis.md P2.1）。
 * timezone.js 从这里复用同一份实现，避免两份实现漂移。
 * 遵循全仓 ES 兼容约定：不使用 .find( / .includes( / .startsWith( / .endsWith(。
 */

export function pad2(n) {
  return n < 10 ? '0' + n : '' + n
}

/** 严格解析 24 小时制 H:MM / HH:MM（分钟必须两位 00..59，防止 9:5 歧义） */
export function parseTime24(str) {
  const s = String(str || '').trim()
  // 注：这里用 String.match 做正则匹配（不用 regex.exec，规避静态扫描误报命令注入）
  const m = s.match(/^(\d{1,2}):(\d{2})$/)
  if (!m) return { ok: false, reason: 'format' }
  const hour = parseInt(m[1], 10)
  const minute = parseInt(m[2], 10)
  if (hour < 0 || hour > 23) return { ok: false, reason: 'hour' }
  if (minute < 0 || minute > 59) return { ok: false, reason: 'minute' }
  return {
    ok: true,
    hour: hour,
    minute: minute,
    formatted: pad2(hour) + ':' + pad2(minute)
  }
}

/** numinput 时间键盘按键状态机：保留前导零、限制冒号前后各最多两位 */
export function pushTimeKey(draft, key) {
  const s = String(draft || '')
  if (key === ':') {
    if (s.indexOf(':') >= 0) return { ok: false, draft: s }
    if (s === '') return { ok: true, draft: '0:' }
    return { ok: true, draft: s + ':' }
  }
  if (/^[0-9]$/.test(key)) {
    if (s.length >= 5) return { ok: false, draft: s, toast: '已达最大长度限制' }
    const ci = s.indexOf(':')
    if (ci < 0) {
      if (s.length >= 2) return { ok: false, draft: s, toast: '请按 : 分隔时分' }
      return { ok: true, draft: s + key }
    }
    const minPart = s.slice(ci + 1)
    if (minPart.length >= 2) return { ok: false, draft: s, toast: '分钟只需两位' }
    return { ok: true, draft: s + key }
  }
  return { ok: false, draft: s }
}

/** numinput 点击确定时的时间校验 */
export function validateTimeDraft(draft) {
  const parsed = parseTime24(draft)
  if (parsed.ok) {
    return {
      ok: true,
      value: parsed.formatted,
      hour: parsed.hour,
      minute: parsed.minute
    }
  }
  if (parsed.reason === 'hour') return { ok: false, message: '小时范围 0-23' }
  if (parsed.reason === 'minute') return { ok: false, message: '分钟范围 00-59' }
  return { ok: false, message: '请输入完整时间 (HH:MM)' }
}

export default { pad2, parseTime24, pushTimeKey, validateTimeDraft }
