/**
 * BandBox 信息流手环端公共信封与基础工具（零依赖，供 feedTransport / hot / rss 共用）。
 */

export const APP_ID = 'bandbox-feed'
export const VERSION = 1
export const MAX_FRAME_BYTES = 8192
export const REQUEST_TIMEOUT_MS = 8000
export const MAX_MSG_CHARS = 40
export const MAX_ID_CHARS = 64
export const MAX_SRC_CHARS = 24

/** 数值字符串上限（UTF-16 代码单元）。 */
export const MAX_NUMBER_CHARS = 24
export const WAITING_TEXT = '刷新中，请确保手机端在线...'

export const TYPES = {
  HOT_REQ: 'hot_req',
  HOT_RES: 'hot_res',
  HOT_PUSH: 'hot_push',
  RSS_FEEDS_REQ: 'rss_feeds_req',
  RSS_FEEDS_RES: 'rss_feeds_res',
  RSS_FEEDS_PUSH: 'rss_feeds_push',
  RSS_LIST_REQ: 'rss_list_req',
  RSS_LIST_RES: 'rss_list_res',
  RSS_BODY_REQ: 'rss_body_req',
  RSS_BODY_RES: 'rss_body_res',
  RSS_READ: 'rss_read',
  RSS_READ_ACK: 'rss_read_ack'
}

export const REASONS = {
  BAD_REQUEST: 'bad-request',
  UNKNOWN_PLATFORM: 'unknown-platform',
  SOURCE_BLOCKED: 'source-blocked',
  SOURCE_TIMEOUT: 'source-timeout',
  SOURCE_ERROR: 'source-error',
  RATE_LIMITED: 'rate-limited',
  NO_KEY: 'no-key',
  KEY_INVALID: 'key-invalid',
  QUOTA_EXHAUSTED: 'quota-exhausted',
  NOT_FOUND: 'not-found',
  PHONE_OFFLINE: 'phone-offline',
  TOO_LARGE: 'too-large',
  INTERNAL: 'internal'
}

export const REASON_TEXT = {
  'bad-request': '请求参数有误',
  'unknown-platform': '暂不支持该平台',
  'source-blocked': '该数据源暂不可用',
  'source-timeout': '数据源响应超时',
  'source-error': '数据源返回异常',
  'rate-limited': '请求太频繁，请稍后再试',
  'no-key': '手机端未配置快递 Key',
  'key-invalid': '快递 Key 无效',
  'quota-exhausted': '快递查询额度已用完',
  'not-found': '没有找到对应内容',
  'phone-offline': '手机当前无网络',
  'too-large': '数据过大，已截断',
  'internal': '手机端内部错误'
}

export const PARSE_ERRORS = {
  BAD_JSON: 'bad-json',
  BAD_APP: 'bad-app',
  VERSION: 'version',
  BAD_TYPE: 'bad-type',
  MISSING_ID: 'missing-id'
}

const ID_DIGITS = '0123456789abcdefghijklmnopqrstuvwxyz'

export function byteLength(str) {
  const s = String(str == null ? '' : str)
  let len = 0
  for (let i = 0; i < s.length; i++) {
    const c = s.charCodeAt(i)
    if (c < 0x80) len += 1
    else if (c < 0x800) len += 2
    else if (c >= 0xd800 && c <= 0xdbff) {
      len += 4
      i++
    } else len += 3
  }
  return len
}

export function trimText(str) {
  return String(str == null ? '' : str).replace(/^\s+|\s+$/g, '')
}

export function asText(value) {
  return typeof value === 'string' ? value : ''
}

export function truncateText(text, max) {
  const s = String(text == null ? '' : text)
  const limit = typeof max === 'number' && max > 0 ? Math.floor(max) : 0
  if (limit <= 0) return ''
  let out = ''
  let units = 0
  let i = 0
  while (i < s.length) {
    const c = s.charCodeAt(i)
    const need = c >= 0xd800 && c <= 0xdbff && i + 1 < s.length ? 2 : 1
    if (units + need > limit) break
    out += need === 2 ? s.substring(i, i + 2) : s.charAt(i)
    units += need
    i += need
  }
  return out
}

export function makeId(prefix) {
  const p = prefix || 'fd'
  const now = Date.now().toString(36)
  let rand = ''
  for (let i = 0; i < 4; i++) {
    rand += ID_DIGITS.charAt(Math.floor(Math.random() * ID_DIGITS.length))
  }
  return p + '-' + now + '-' + rand
}

export function isValidId(id) {
  return typeof id === 'string' && id.length > 0 && id.length <= MAX_ID_CHARS
}

/** 构造消息对象：公共字段 app/v/type 在前，随后按 payload 插入顺序展开；null/undefined 不输出。 */
export function message(type, payload) {
  const msg = { app: APP_ID, v: VERSION, type: type }
  if (payload) {
    for (const key in payload) {
      if (Object.prototype.hasOwnProperty.call(payload, key)) {
        const value = payload[key]
        if (value !== undefined && value !== null) msg[key] = value
      }
    }
  }
  return msg
}

/** 序列化消息。 */
export function encode(type, payload) {
  return JSON.stringify(message(type, payload))
}

export function parse(raw) {
  let obj
  if (typeof raw === 'string') {
    try { obj = JSON.parse(raw) } catch (e) { return { ok: false, reason: PARSE_ERRORS.BAD_JSON } }
  } else if (raw && typeof raw === 'object') {
    obj = raw
  } else {
    return { ok: false, reason: PARSE_ERRORS.BAD_JSON }
  }
  if (!obj || typeof obj !== 'object' || Array.isArray(obj)) {
    return { ok: false, reason: PARSE_ERRORS.BAD_JSON }
  }
  if (obj.app !== APP_ID) return { ok: false, reason: PARSE_ERRORS.BAD_APP }
  if (obj.v !== VERSION) return { ok: false, reason: PARSE_ERRORS.VERSION }
  if (typeof obj.type !== 'string') return { ok: false, reason: PARSE_ERRORS.BAD_TYPE }
  return { ok: true, msg: obj }
}

export function normalizeForce(value) {
  if (value === true) return 1
  if (value === false) return 0
  if (typeof value === 'number' && Number.isFinite(value) && Math.floor(value) === value) {
    if (value === 0) return 0
    if (value === 1) return 1
  }
  return -1
}

export function normalizeSrc(value) {
  if (typeof value !== 'string') return ''
  return truncateText(trimText(value), MAX_SRC_CHARS)
}

export function normalizeReason(value) {
  if (typeof value === 'string' && Object.prototype.hasOwnProperty.call(REASON_TEXT, value)) return value
  return REASONS.INTERNAL
}

export function reasonText(reason) {
  return REASON_TEXT[normalizeReason(reason)]
}

function isDigits(s, from, to) {
  for (let i = from; i < to; i++) {
    const c = s.charAt(i)
    if (c < '0' || c > '9') return false
  }
  return true
}

function daysInMonth(year, month) {
  if (month === 2) {
    return ((year % 4 === 0 && year % 100 !== 0) || year % 400 === 0) ? 29 : 28
  }
  if (month === 4 || month === 6 || month === 9 || month === 11) return 30
  return 31
}

export function isShortTime(value) {
  if (typeof value !== 'string' || value.length !== 11) return false
  if (value.charAt(2) !== '-' || value.charAt(5) !== ' ' || value.charAt(8) !== ':') return false
  if (!isDigits(value, 0, 2) || !isDigits(value, 3, 5) ||
    !isDigits(value, 6, 8) || !isDigits(value, 9, 11)) return false
  const month = Number(value.substring(0, 2))
  const day = Number(value.substring(3, 5))
  const hour = Number(value.substring(6, 8))
  const minute = Number(value.substring(9, 11))
  if (month < 1 || month > 12) return false
  if (day < 1 || day > daysInMonth(2024, month)) return false
  return hour <= 23 && minute <= 59
}

export function withinLimit(raw, maxBytes) {
  const limit = typeof maxBytes === 'number' && maxBytes > 0 ? Math.floor(maxBytes) : MAX_FRAME_BYTES
  return byteLength(raw) <= limit
}

export function pad2(n) {
  return n < 10 ? '0' + n : String(n)
}

/** 数字字符串（可选正负号 + 至多一个小数点，至少一位数字）。 */
export function isNumericText(value) {
  if (typeof value !== 'string') return false
  const s = trimText(value)
  if (!s) return false
  let i = 0
  if (s.charAt(0) === '+' || s.charAt(0) === '-') i = 1
  let digits = 0
  let dot = false
  while (i < s.length) {
    const c = s.charAt(i)
    if (c >= '0' && c <= '9') {
      digits++
      i++
      continue
    }
    if (c === '.' && !dot) {
      dot = true
      i++
      continue
    }
    return false
  }
  return digits > 0
}

/** 正数/普通数字字符串归一化内核（保留源精度；positiveOnly 时 ≤0 视为非法）。 */
export function normalizePositiveNumber(raw, positiveOnly) {
  if (typeof raw !== 'string') return ''
  const s = trimText(raw)
  if (!s) return ''
  if (s.length > MAX_NUMBER_CHARS) return ''
  if (!isNumericText(s)) return ''
  const n = Number(s)
  if (!Number.isFinite(n)) return ''
  if (positiveOnly && n <= 0) return ''
  return s
}

/** 本地短时间 `MM-DD HH:mm`（手机端组帧用；手环端不做时区换算）。 */
export function formatShortTime(date) {
  const d = date instanceof Date ? date : new Date()
  return pad2(d.getMonth() + 1) + '-' + pad2(d.getDate()) + ' ' +
    pad2(d.getHours()) + ':' + pad2(d.getMinutes())
}

/** 本地日期 `YYYY-MM-DD`（汇率日/通用本地日期；不参与 stale 判定）。 */
export function formatIsoDate(date) {
  const d = date instanceof Date ? date : new Date()
  const y = d.getFullYear()
  const s = y < 1000 ? '0' + y : String(y)
  return s + '-' + pad2(d.getMonth() + 1) + '-' + pad2(d.getDate())
}

/** `YYYY-MM-DD` 严格校验（真实日历日）。 */
export function isIsoDate(value) {
  if (typeof value !== 'string' || value.length !== 10) return false
  if (value.charAt(4) !== '-' || value.charAt(7) !== '-') return false
  if (!isDigits(value, 0, 4) || !isDigits(value, 5, 7) || !isDigits(value, 8, 10)) return false
  const year = Number(value.substring(0, 4))
  const month = Number(value.substring(5, 7))
  const day = Number(value.substring(8, 10))
  if (month < 1 || month > 12) return false
  return day >= 1 && day <= daysInMonth(year, month)
}

/** fetchedAt 的 `HH:mm` 片段（「最后更新 hh:mm」红字用）；非法返回空串。 */
export function updatedHm(res) {
  if (!res || typeof res.fetchedAt !== 'string') return ''
  if (!isShortTime(res.fetchedAt)) return ''
  return res.fetchedAt.substring(6, 11)
}

/**
 * 裁剪一帧到字节上限内：先丢 items 尾部，再压缩 msg，再截 src。
 * 返回 { ok:true, json, dropped, bytes } 或 { ok:false, reason, dropped, bytes }。
 * 无法解析成 JSON 对象的输入返回 bad-json。
 */
export function trimToLimit(raw, maxBytes) {
  const limit = typeof maxBytes === 'number' && maxBytes > 0 ? Math.floor(maxBytes) : MAX_FRAME_BYTES
  let s = typeof raw === 'string' ? raw : ''
  if (!s && raw && typeof raw === 'object') {
    try {
      s = JSON.stringify(raw)
    } catch (e) {
      return { ok: false, reason: PARSE_ERRORS.BAD_JSON, dropped: 0, bytes: 0 }
    }
  }
  if (!s) return { ok: false, reason: PARSE_ERRORS.BAD_JSON, dropped: 0, bytes: 0 }
  const bytes = byteLength(s)

  let obj
  try {
    obj = JSON.parse(s)
  } catch (e) {
    return { ok: false, reason: PARSE_ERRORS.BAD_JSON, dropped: 0, bytes: bytes }
  }
  if (!obj || typeof obj !== 'object' || Array.isArray(obj)) {
    return { ok: false, reason: PARSE_ERRORS.BAD_JSON, dropped: 0, bytes: bytes }
  }
  if (bytes <= limit) return { ok: true, json: s, dropped: 0, bytes: bytes }

  let dropped = 0
  while (Array.isArray(obj.items) && obj.items.length > 0 && byteLength(JSON.stringify(obj)) > limit) {
    obj.items.pop()
    dropped++
  }
  while (Array.isArray(obj.feeds) && obj.feeds.length > 0 && byteLength(JSON.stringify(obj)) > limit) {
    obj.feeds.pop()
    dropped++
  }
  while (Array.isArray(obj.pages) && obj.pages.length > 1 && byteLength(JSON.stringify(obj)) > limit) {
    obj.pages.pop()
    dropped++
  }
  let out = JSON.stringify(obj)

  if (byteLength(out) > limit && typeof obj.msg === 'string') {
    const full = obj.msg
    let max = full.length > MAX_MSG_CHARS ? MAX_MSG_CHARS : full.length
    obj.msg = truncateText(full, max)
    out = JSON.stringify(obj)
    while (max > 0 && byteLength(out) > limit) {
      max--
      obj.msg = truncateText(full, max)
      out = JSON.stringify(obj)
    }
    if (!obj.msg) delete obj.msg
    out = JSON.stringify(obj)
  }

  if (byteLength(out) > limit && typeof obj.src === 'string') {
    obj.src = truncateText(obj.src, MAX_SRC_CHARS)
    out = JSON.stringify(obj)
  }

  if (byteLength(out) > limit) {
    return { ok: false, reason: REASONS.TOO_LARGE, dropped: dropped, bytes: byteLength(out) }
  }
  return { ok: true, json: out, dropped: dropped, bytes: byteLength(out) }
}

export function fitFrame(json) {
  const t = trimToLimit(json)
  return t.ok ? t.json : null
}
