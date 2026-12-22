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

export function encode(type, payload) {
  const msg = { app: APP_ID, v: VERSION, type: type }
  if (payload) {
    for (const key in payload) {
      if (Object.prototype.hasOwnProperty.call(payload, key)) {
        const value = payload[key]
        if (value !== undefined && value !== null) msg[key] = value
      }
    }
  }
  return JSON.stringify(msg)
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
