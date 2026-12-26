/**
 * BandBox 信息流协议：纯 JS 实现（协议规格副本）。
 *
 * 真源：本文件；Android 端对齐实现见
 * android-companion/app/src/main/java/com/lkjhg/bandbox/feature/feeds/FeedProtocol.kt。
 * 两端常量、字段、reason 枚举与错误语义必须逐项一致
 * （tools/test-feed-protocol.mjs 读 Kotlin 源文件与共享 fixtures 断言）。
 *
 * 自包含零依赖：无 @system.*、无 import、无 TextEncoder/console。
 * 与 lyrics / otp / qr / note / clip 协议共用同一条 @system.interconnect 通道，
 * 靠 app 字段分流。
 *
 * 公共信封（字段顺序固定）：
 *   { app:'bandbox-feed', v:1, type, id, ...业务字段 }
 *
 * 消息集（本期冻结 stock / fx，其余类型仅保留常量供后续扩展）：
 *   手环→手机 stock_req { id, group, force }
 *   手机→手环 stock_res / stock_push { id, ok, group, src, tz, quoteAt, fetchedAt, cached, items[] }
 *   （items[] 为 code / name / price / pct / 可选 buy / 可选 shares / 可选 change；为空时不出现在线格式里）
 *   手环→手机 fx_req    { id, base, force }
 *   手机→手环 fx_res / fx_push       { id, ok, base, src, date, fetchedAt, cached, items[] }
 *
 * 单帧 UTF-8 上限 8192 字节；不分片、无 crc。发送前必须裁剪到限内，
 * 手环收到超限帧直接丢弃并记日志。
 *
 * ok / cached 语义（手环据此决定「最后更新 hh:mm」红字）：
 *   ok=true,  cached=false → 本次成功拉取到最新数据（非 stale）
 *   ok=true,  cached=true  → 可用但非最新（TTL 命中 / force 冷却 / 上游失败回退缓存），
 *                            src / fetchedAt 保留最后一次成功值（stale）
 *   ok=false               → 无可用数据，带 reason 与可选 msg（≤ 40 字）（stale）
 * 汇率 stale 与股指同口径（ok=false / cached=true / 请求失败超时）。date 仅作「汇率日」展示，
 * 不参与 stale 判定：Frankfurter date 是 UTC 0 点翻篇的日历起息日，与手环本地日期直接比较
 * 会在北京时间 00:00–08:00 把刚拉到的 cached=false 新鲜帧误判为 stale。
 */

export const APP_ID = 'bandbox-feed'
export const VERSION = 1

/** 目标快应用包名（手表端 BandBox）。两端保持一致。 */
export const TARGET_PKG = 'com.lkjhg.bandbox'

/** 单帧 UTF-8 字节上限（远低于既有 12KB 分片线，信息流不分片）。 */
export const MAX_FRAME_BYTES = 8192

/** 请求等待上限（毫秒）：超时后页面保留本地缓存并标 stale。 */
export const REQUEST_TIMEOUT_MS = 8000

/** 失败 msg 上限（UTF-16 代码单元；中文按 1 字计）。 */
export const MAX_MSG_CHARS = 40

/** id 上限（防御异常长 id 撑爆单帧）。 */
export const MAX_ID_CHARS = 64


export const MAX_SRC_CHARS = 24

/** 刷新期间页面固定提示（股指在屏幕最上方、汇率在最下方）。 */
export const WAITING_TEXT = '刷新中，请确保手机端在线...'

/** 消息类型全表：stock / fx 本期实现，其余为后续工作包预留。 */
export const TYPES = {
  STOCK_REQ: 'stock_req',
  STOCK_RES: 'stock_res',
  STOCK_PUSH: 'stock_push',
  FX_REQ: 'fx_req',
  FX_RES: 'fx_res',
  FX_PUSH: 'fx_push',
  HOT_REQ: 'hot_req',
  HOT_RES: 'hot_res',
  HOT_PUSH: 'hot_push',
  EXP_LIST_REQ: 'exp_list_req',
  EXP_LIST_RES: 'exp_list_res',
  EXP_LIST_PUSH: 'exp_list_push',
  EXP_DETAIL_REQ: 'exp_detail_req',
  EXP_DETAIL_RES: 'exp_detail_res',
  RSS_FEEDS_REQ: 'rss_feeds_req',
  RSS_FEEDS_RES: 'rss_feeds_res',
  RSS_FEEDS_PUSH: 'rss_feeds_push',
  RSS_LIST_REQ: 'rss_list_req',
  RSS_LIST_RES: 'rss_list_res',
  RSS_BODY_REQ: 'rss_body_req',
  RSS_BODY_RES: 'rss_body_res',
  RSS_READ: 'rss_read',
  RSS_READ_ACK: 'rss_read_ack',
  HOT_OPEN: 'hot_open',
  RSS_OPEN: 'rss_open'
}

/** reason 枚举（§3.2 冻结，两端同步）。 */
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

export const REASON_LIST = [
  REASONS.BAD_REQUEST,
  REASONS.UNKNOWN_PLATFORM,
  REASONS.SOURCE_BLOCKED,
  REASONS.SOURCE_TIMEOUT,
  REASONS.SOURCE_ERROR,
  REASONS.RATE_LIMITED,
  REASONS.NO_KEY,
  REASONS.KEY_INVALID,
  REASONS.QUOTA_EXHAUSTED,
  REASONS.NOT_FOUND,
  REASONS.PHONE_OFFLINE,
  REASONS.TOO_LARGE,
  REASONS.INTERNAL
]

/** reason → 手环中文文案（§3.2 冻结，≤ 40 字）。 */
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

/** 解析层原因（不属于业务 reason，不写进 res.reason）。 */
export const PARSE_ERRORS = {
  BAD_JSON: 'bad-json',
  BAD_APP: 'bad-app',
  VERSION: 'version',
  BAD_TYPE: 'bad-type',
  MISSING_ID: 'missing-id'
}

const ID_DIGITS = '0123456789abcdefghijklmnopqrstuvwxyz'

/**
 * UTF-8 字节长度（手写实现，不用 TextEncoder：QuickJS 没有）。
 */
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

/** 去首尾空白（不用 trim 以外的新 API）。 */
export function trimText(str) {
  return String(str == null ? '' : str).replace(/^\s+|\s+$/g, '')
}

/** 只接受字符串（线格式里所有文本字段都是 JSON string）。 */
export function asText(value) {
  return typeof value === 'string' ? value : ''
}

/**
 * 按 UTF-16 代码单元截断，但不切开代理对（Emoji 不会被切成半个）。
 */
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

/** 生成唯一 id：`fd-<base36 时间戳>-<4 位随机>`（push 传 `fd-push`）。 */
export function makeId(prefix) {
  const p = prefix || 'fd'
  const now = Date.now().toString(36)
  let rand = ''
  for (let i = 0; i < 4; i++) {
    rand += ID_DIGITS.charAt(Math.floor(Math.random() * ID_DIGITS.length))
  }
  return p + '-' + now + '-' + rand
}

/** id 是否可用（非空字符串且不超过 MAX_ID_CHARS）。 */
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

/**
 * 解析一帧 interconnect 文本（只校验公共信封 app / v / type）。
 * 未知 type 返回 ok:true（调用方用 isKnownType/typeKind 判断后静默忽略）。
 */
export function parse(raw) {
  let obj
  if (typeof raw === 'string') {
    try {
      obj = JSON.parse(raw)
    } catch (e) {
      return { ok: false, reason: PARSE_ERRORS.BAD_JSON }
    }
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

/** type 所属业务（未知返回空串；供桥接层静默分流）。 */
export function typeKind(type) {
  if (typeof type !== 'string') return ''
  switch (type) {
    case TYPES.STOCK_REQ:
    case TYPES.STOCK_RES:
    case TYPES.STOCK_PUSH:
      return 'stock'
    case TYPES.FX_REQ:
    case TYPES.FX_RES:
    case TYPES.FX_PUSH:
      return 'fx'
    case TYPES.HOT_REQ:
    case TYPES.HOT_RES:
    case TYPES.HOT_PUSH:
    case TYPES.HOT_OPEN:
      return 'hot'
    case TYPES.EXP_LIST_REQ:
    case TYPES.EXP_LIST_RES:
    case TYPES.EXP_LIST_PUSH:
    case TYPES.EXP_DETAIL_REQ:
    case TYPES.EXP_DETAIL_RES:
      return 'exp'
    case TYPES.RSS_FEEDS_REQ:
    case TYPES.RSS_FEEDS_RES:
    case TYPES.RSS_FEEDS_PUSH:
    case TYPES.RSS_LIST_REQ:
    case TYPES.RSS_LIST_RES:
    case TYPES.RSS_BODY_REQ:
    case TYPES.RSS_BODY_RES:
    case TYPES.RSS_READ:
    case TYPES.RSS_READ_ACK:
    case TYPES.RSS_OPEN:
      return 'rss'
    default:
      return ''
  }
}

export function isKnownType(type) {
  return typeKind(type) !== ''
}

/** type 是否为请求 / 应答 / 推送。 */
export function isRequestType(type) {
  return type === TYPES.STOCK_REQ || type === TYPES.FX_REQ ||
    type === TYPES.HOT_REQ || type === TYPES.EXP_LIST_REQ ||
    type === TYPES.EXP_DETAIL_REQ || type === TYPES.RSS_FEEDS_REQ ||
    type === TYPES.RSS_LIST_REQ || type === TYPES.RSS_BODY_REQ
}

export function isResType(type) {
  return type === TYPES.STOCK_RES || type === TYPES.FX_RES ||
    type === TYPES.HOT_RES || type === TYPES.EXP_LIST_RES ||
    type === TYPES.EXP_DETAIL_RES || type === TYPES.RSS_FEEDS_RES ||
    type === TYPES.RSS_LIST_RES || type === TYPES.RSS_BODY_RES ||
    type === TYPES.RSS_READ_ACK
}

export function isPushType(type) {
  return type === TYPES.STOCK_PUSH || type === TYPES.FX_PUSH ||
    type === TYPES.HOT_PUSH || type === TYPES.EXP_LIST_PUSH ||
    type === TYPES.RSS_FEEDS_PUSH
}

/**
 * force 归一化：true/1 → 1，false/0/缺省 → 0，其余 → -1（请求校验用）。
 */
export function normalizeForce(value) {
  if (value === true) return 1
  if (value === false) return 0
  if (typeof value === 'number' && Number.isFinite(value) && Math.floor(value) === value) {
    if (value === 0) return 0
    if (value === 1) return 1
  }
  return -1
}

/** 数据源标识归一化（截到 MAX_SRC_CHARS；空串表示缺失）。 */
export function normalizeSrc(value) {
  if (typeof value !== 'string') return ''
  return truncateText(trimText(value), MAX_SRC_CHARS)
}

/** reason 归一化：未知值一律落 internal（前向兼容）。 */
export function normalizeReason(value) {
  if (typeof value === 'string' && REASON_LIST.indexOf(value) >= 0) return value
  return REASONS.INTERNAL
}

/** reason → 中文文案（未知回落 internal 文案）。 */
export function reasonText(reason) {
  return REASON_TEXT[normalizeReason(reason)]
}

export function pad2(n) {
  return n < 10 ? '0' + n : String(n)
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
    const leap = (year % 4 === 0 && year % 100 !== 0) || year % 400 === 0
    return leap ? 29 : 28
  }
  if (month === 4 || month === 6 || month === 9 || month === 11) return 30
  return 31
}

/** `MM-DD HH:mm` 严格校验（月 1-12、日按闰年上限、时 0-23、分 0-59）。 */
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

/** 单帧是否在字节上限内（手环收到超限帧应丢弃并记日志）。 */
export function withinLimit(raw, maxBytes) {
  const limit = typeof maxBytes === 'number' && maxBytes > 0 ? Math.floor(maxBytes) : MAX_FRAME_BYTES
  return byteLength(raw) <= limit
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

export const MAX_STOCK_ITEMS = 12
export const MAX_FX_ITEMS = 12
export const MAX_STOCK_NAME = 12
export const MAX_FX_NAME = 12
export const MAX_STOCK_CODE_CHARS = 32
export const MAX_NUMBER_CHARS = 24

export const DEFAULT_STOCK_GROUP = 'cn'
export const DEFAULT_FX_BASE = 'CNY'

/** 股指分组（§3.2 冻结；Phase-3.1 早期的 global 已拆为 hk / us）。 */
export const STOCK_GROUPS = ['cn', 'hk', 'us', 'custom']

/** 行情时区枚举。 */
export const TZ_LIST = ['CN', 'HK', 'US']

/** 汇率显示单位枚举（u 由 inv 派生，见 fxDisplayUnit）。 */
export const FX_UNITS = [1, 100, 1000]

/** 股指分组归一化（大小写不敏感）；非法返回空串。 */
export function normalizeGroup(value) {
  if (typeof value !== 'string') return ''
  const g = trimText(value).toLowerCase()
  return STOCK_GROUPS.indexOf(g) >= 0 ? g : ''
}

/** 汇率基准币归一化（大写 ISO 三字母）；非法返回空串。 */
export function normalizeBase(value) {
  if (typeof value !== 'string') return ''
  const b = trimText(value).toUpperCase()
  if (b.length !== 3) return ''
  for (let i = 0; i < 3; i++) {
    const c = b.charAt(i)
    if (c < 'A' || c > 'Z') return ''
  }
  return b
}

/** 时区归一化；非法返回空串。 */
export function normalizeTz(value) {
  if (typeof value !== 'string') return ''
  const tz = trimText(value).toUpperCase()
  return TZ_LIST.indexOf(tz) >= 0 ? tz : ''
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

function toNumber(value) {
  if (typeof value === 'number') return Number.isFinite(value) ? value : null
  if (typeof value !== 'string') return null
  if (!isNumericText(value)) return null
  const n = Number(trimText(value))
  return Number.isFinite(n) ? n : null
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

/** 涨跌幅格式化：两位小数、正数带 +、负数带 -、零 `0.00`、不带 %。 */
export function formatPct(value) {
  const n = typeof value === 'number' ? value : Number(value)
  const safe = Number.isFinite(n) ? n : 0
  const rounded = Math.round(Math.abs(safe) * 100) / 100
  if (rounded === 0) return '0.00'
  const s = rounded.toFixed(2)
  return safe > 0 ? '+' + s : '-' + s
}

/** pct 原文归一化：去空白与 `%`、校验数字、统一两位小数与符号。 */
export function normalizePct(raw) {
  if (typeof raw !== 'string') return ''
  let s = trimText(raw)
  if (!s) return ''
  if (s.charAt(s.length - 1) === '%') s = s.substring(0, s.length - 1)
  if (!isNumericText(s)) return ''
  return formatPct(Number(s))
}

/** 涨跌方向：1 涨 / -1 跌 / 0 平（或无法解析）。 */
export function pctSign(pct) {
  if (typeof pct !== 'string') return 0
  let s = trimText(pct)
  if (s && s.charAt(s.length - 1) === '%') s = s.substring(0, s.length - 1)
  if (!isNumericText(s)) return 0
  const n = Number(s)
  if (n > 0) return 1
  if (n < 0) return -1
  return 0
}

/** 现价 / 汇率数字字符串归一化（保留源精度，不重排小数位）。 */
export function normalizePrice(raw) {
  return normalizePositiveNumber(raw, false)
}

export function normalizeRate(raw) {
  return normalizePositiveNumber(raw, true)
}

export function normalizeInv(raw) {
  return normalizePositiveNumber(raw, true)
}

/** 买入价（可选）：正数数字字符串（保留源精度）；空/非法返回空串，不丢弃条目。 */
export function normalizeBuy(raw) {
  if (typeof raw !== 'string') return ''
  return normalizePositiveNumber(raw, true)
}

/** 已买入股数（可选）：正数数字字符串（保留源精度）；空/非法返回空串，不丢弃条目。 */
export function normalizeShares(raw) {
  if (typeof raw !== 'string') return ''
  return normalizePositiveNumber(raw, true)
}

/** 今日涨跌额（可选）：数字字符串（允许正负与 0，保留源精度）；空/非法返回空串，不丢弃条目。 */
export function normalizeChange(raw) {
  if (typeof raw !== 'string') return ''
  return normalizePositiveNumber(raw, false)
}

function normalizePositiveNumber(raw, positiveOnly) {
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

/** 汇率显示单位：inv≥1 → 1；0.01≤inv<1 → 100；inv<0.01 → 1000。 */
export function fxDisplayUnit(inv) {
  const n = typeof inv === 'number' ? inv : toNumber(inv)
  if (n == null || n <= 0) return 1
  if (n >= 1) return 1
  if (n >= 0.01) return 100
  return 1000
}

/**
 * 显示值 `v = inv × u` 的格式化：v≥100 保留 2 位小数，否则 4 位（四舍五入）。
 */
export function formatFxValue(inv, u) {
  const invNum = typeof inv === 'number' ? inv : toNumber(inv)
  const unit = typeof u === 'number' ? u : toNumber(u)
  if (invNum == null || unit == null) return ''
  const v = invNum * unit
  if (!Number.isFinite(v)) return ''
  const decimals = v >= 100 ? 2 : 4
  const factor = decimals === 2 ? 100 : 10000
  const rounded = Math.round(v * factor) / factor
  return rounded.toFixed(decimals)
}

/** fetchedAt 的 `HH:mm` 片段（「最后更新 hh:mm」红字用）；非法返回空串。 */
export function updatedHm(res) {
  if (!res || typeof res.fetchedAt !== 'string') return ''
  if (!isShortTime(res.fetchedAt)) return ''
  return res.fetchedAt.substring(6, 11)
}

/** 校验手环→手机 stock_req。 */
export function validateStockReq(raw) {
  const p = parse(raw)
  if (!p.ok) return { ok: false, reason: p.reason }
  const m = p.msg
  if (m.type !== TYPES.STOCK_REQ) return { ok: false, reason: PARSE_ERRORS.BAD_TYPE }
  if (!isValidId(m.id)) return { ok: false, reason: PARSE_ERRORS.MISSING_ID }
  const group = m.group === undefined || m.group === null ? DEFAULT_STOCK_GROUP : normalizeGroup(m.group)
  if (!group) return { ok: false, reason: REASONS.BAD_REQUEST }
  const force = m.force === undefined || m.force === null ? 0 : normalizeForce(m.force)
  if (force < 0) return { ok: false, reason: REASONS.BAD_REQUEST }
  return { ok: true, type: m.type, id: m.id, group: group, force: force }
}

/** 校验手环→手机 fx_req。 */
export function validateFxReq(raw) {
  const p = parse(raw)
  if (!p.ok) return { ok: false, reason: p.reason }
  const m = p.msg
  if (m.type !== TYPES.FX_REQ) return { ok: false, reason: PARSE_ERRORS.BAD_TYPE }
  if (!isValidId(m.id)) return { ok: false, reason: PARSE_ERRORS.MISSING_ID }
  const base = m.base === undefined || m.base === null ? DEFAULT_FX_BASE : normalizeBase(m.base)
  if (!base) return { ok: false, reason: REASONS.BAD_REQUEST }
  const force = m.force === undefined || m.force === null ? 0 : normalizeForce(m.force)
  if (force < 0) return { ok: false, reason: REASONS.BAD_REQUEST }
  return { ok: true, type: m.type, id: m.id, base: base, force: force }
}

function normalizeStockItem(item) {
  if (!item || typeof item !== 'object' || Array.isArray(item)) return null
  const code = trimText(asText(item.code))
  if (!code || code.length > MAX_STOCK_CODE_CHARS) return null
  const name = trimText(asText(item.name))
  if (!name) return null
  const price = normalizePrice(item.price)
  if (!price) return null
  const pct = normalizePct(item.pct)
  if (!pct) return null
  return {
    code: code,
    name: truncateText(name, MAX_STOCK_NAME),
    price: price,
    pct: pct,
    buy: normalizeBuy(item.buy),
    shares: normalizeShares(item.shares),
    change: normalizeChange(item.change)
  }
}

function normalizeStockItems(items) {
  const out = []
  if (!Array.isArray(items)) return out
  for (let i = 0; i < items.length; i++) {
    if (out.length >= MAX_STOCK_ITEMS) break
    const item = normalizeStockItem(items[i])
    if (item) out.push(item)
  }
  return out
}

function normalizeFxItem(item) {
  if (!item || typeof item !== 'object' || Array.isArray(item)) return null
  const code = normalizeBase(item.code)
  if (!code) return null
  const name = trimText(asText(item.name))
  if (!name) return null
  const rate = normalizeRate(item.rate)
  if (!rate) return null
  const inv = normalizeInv(item.inv)
  if (!inv) return null
  return {
    code: code,
    name: truncateText(name, MAX_FX_NAME),
    rate: rate,
    inv: inv,
    u: fxDisplayUnit(Number(inv))
  }
}

function normalizeFxItems(items) {
  const out = []
  if (!Array.isArray(items)) return out
  for (let i = 0; i < items.length; i++) {
    if (out.length >= MAX_FX_ITEMS) break
    const item = normalizeFxItem(items[i])
    if (item) out.push(item)
  }
  return out
}

/**
 * 校验 stock_res / stock_push 并归一化。
 * 返回 { ok:true, res } 表示帧本身可解析（res.ok 才是业务成功与否），
 * 或 { ok:false, reason } 表示帧格式非法（调用方丢弃 / 记日志）。
 */
export function validateStockRes(raw) {
  const p = parse(raw)
  if (!p.ok) return { ok: false, reason: p.reason }
  const m = p.msg
  if (m.type !== TYPES.STOCK_RES && m.type !== TYPES.STOCK_PUSH) {
    return { ok: false, reason: PARSE_ERRORS.BAD_TYPE }
  }
  if (!isValidId(m.id)) return { ok: false, reason: PARSE_ERRORS.MISSING_ID }
  if (typeof m.ok !== 'boolean') return { ok: false, reason: REASONS.BAD_REQUEST }

  const cached = m.cached === true
  const group = normalizeGroup(m.group) || DEFAULT_STOCK_GROUP
  const src = normalizeSrc(m.src)
  const tz = normalizeTz(m.tz)
  const quoteAt = isShortTime(m.quoteAt) ? m.quoteAt : ''
  const fetchedAt = isShortTime(m.fetchedAt) ? m.fetchedAt : ''

  if (!m.ok) {
    if (typeof m.reason !== 'string') return { ok: false, reason: REASONS.BAD_REQUEST }
    return {
      ok: true,
      res: {
        type: m.type,
        id: m.id,
        ok: false,
        group: group,
        src: src,
        tz: tz,
        quoteAt: quoteAt,
        fetchedAt: fetchedAt,
        cached: cached,
        items: [],
        reason: normalizeReason(m.reason),
        msg: truncateText(trimText(asText(m.msg)), MAX_MSG_CHARS)
      }
    }
  }

  if (!normalizeGroup(m.group)) return { ok: false, reason: REASONS.BAD_REQUEST }
  if (!src) return { ok: false, reason: REASONS.BAD_REQUEST }
  if (!tz) return { ok: false, reason: REASONS.BAD_REQUEST }
  if (!quoteAt || !fetchedAt) return { ok: false, reason: REASONS.BAD_REQUEST }

  const items = normalizeStockItems(m.items)
  if (!items.length) {
    return {
      ok: true,
      res: {
        type: m.type,
        id: m.id,
        ok: false,
        group: group,
        src: src,
        tz: tz,
        quoteAt: quoteAt,
        fetchedAt: fetchedAt,
        cached: cached,
        items: [],
        reason: REASONS.SOURCE_ERROR,
        msg: '暂无行情数据'
      }
    }
  }
  return {
    ok: true,
    res: {
      type: m.type,
      id: m.id,
      ok: true,
      group: group,
      src: src,
      tz: tz,
      quoteAt: quoteAt,
      fetchedAt: fetchedAt,
      cached: cached,
      items: items,
      reason: null,
      msg: null
    }
  }
}

/**
 * 校验 fx_res / fx_push 并归一化。语义同 validateStockRes。
 */
export function validateFxRes(raw) {
  const p = parse(raw)
  if (!p.ok) return { ok: false, reason: p.reason }
  const m = p.msg
  if (m.type !== TYPES.FX_RES && m.type !== TYPES.FX_PUSH) {
    return { ok: false, reason: PARSE_ERRORS.BAD_TYPE }
  }
  if (!isValidId(m.id)) return { ok: false, reason: PARSE_ERRORS.MISSING_ID }
  if (typeof m.ok !== 'boolean') return { ok: false, reason: REASONS.BAD_REQUEST }

  const cached = m.cached === true
  const base = normalizeBase(m.base) || DEFAULT_FX_BASE
  const src = normalizeSrc(m.src)
  const date = isIsoDate(m.date) ? m.date : ''
  const fetchedAt = isShortTime(m.fetchedAt) ? m.fetchedAt : ''

  if (!m.ok) {
    if (typeof m.reason !== 'string') return { ok: false, reason: REASONS.BAD_REQUEST }
    return {
      ok: true,
      res: {
        type: m.type,
        id: m.id,
        ok: false,
        base: base,
        src: src,
        date: date,
        fetchedAt: fetchedAt,
        cached: cached,
        items: [],
        reason: normalizeReason(m.reason),
        msg: truncateText(trimText(asText(m.msg)), MAX_MSG_CHARS)
      }
    }
  }

  if (!normalizeBase(m.base)) return { ok: false, reason: REASONS.BAD_REQUEST }
  if (!src) return { ok: false, reason: REASONS.BAD_REQUEST }
  if (!date) return { ok: false, reason: REASONS.BAD_REQUEST }
  if (!fetchedAt) return { ok: false, reason: REASONS.BAD_REQUEST }

  const items = normalizeFxItems(m.items)
  if (!items.length) {
    return {
      ok: true,
      res: {
        type: m.type,
        id: m.id,
        ok: false,
        base: base,
        src: src,
        date: date,
        fetchedAt: fetchedAt,
        cached: cached,
        items: [],
        reason: REASONS.SOURCE_ERROR,
        msg: '暂无汇率数据'
      }
    }
  }
  return {
    ok: true,
    res: {
      type: m.type,
      id: m.id,
      ok: true,
      base: base,
      src: src,
      date: date,
      fetchedAt: fetchedAt,
      cached: cached,
      items: items,
      reason: null,
      msg: null
    }
  }
}

/** 是否 stale：ok=false / cached=true / 请求失败超时。 */
export function isStockStale(res, requestFailed) {
  if (requestFailed === true) return true
  if (!res || res.ok !== true) return true
  return res.cached === true
}

/**
 * 汇率 stale 判据：与股指完全一致（ok=false / cached=true / 请求失败超时）。
 * today 参数仅为兼容既有调用点保留，**不参与判定**：fx date 是 UTC 0 点翻篇的日历起息日，
 * 与手环本地日期直接比较会在北京时间 00:00–08:00 把新鲜帧误判为 stale。
 */
export function isFxStale(res, today, requestFailed) {
  if (requestFailed === true) return true
  if (!res || res.ok !== true) return true
  return res.cached === true
}

/** 通用 stale 入口（kind: 'stock' | 'fx'）。 */
export function isStale(kind, res, today, requestFailed) {
  return kind === 'fx' ? isFxStale(res, today, requestFailed) : isStockStale(res, requestFailed)
}

/** 手环→手机：请求股指。force 取 1（页面打开/刷新）或 0。 */
export function stockReqMessage(opts) {
  const o = opts && typeof opts === 'object' ? opts : {}
  const group = normalizeGroup(o.group) || DEFAULT_STOCK_GROUP
  const force = normalizeForce(o.force) === 1 ? 1 : 0
  const id = isValidId(o.id) ? o.id : makeId('fd')
  return encode(TYPES.STOCK_REQ, { id: id, group: group, force: force })
}

/** 手环→手机：请求汇率。 */
export function fxReqMessage(opts) {
  const o = opts && typeof opts === 'object' ? opts : {}
  const base = normalizeBase(o.base) || DEFAULT_FX_BASE
  const force = normalizeForce(o.force) === 1 ? 1 : 0
  const id = isValidId(o.id) ? o.id : makeId('fd')
  return encode(TYPES.FX_REQ, { id: id, base: base, force: force })
}

/** 线格式条目：buy / shares / change 为空（未设置或缺失）时不输出该字段，保持旧帧字节不变。 */
function stockWireItem(item) {
  const out = { code: item.code, name: item.name, price: item.price, pct: item.pct }
  if (item.buy) out.buy = item.buy
  if (item.shares) out.shares = item.shares
  if (item.change) out.change = item.change
  return out
}

function buildStock(type, id, opts) {
  const o = opts && typeof opts === 'object' ? opts : {}
  const cached = o.cached === true
  const ok = o.ok !== false
  const group = normalizeGroup(o.group) || DEFAULT_STOCK_GROUP

  if (!ok) {
    const payload = {
      id: id,
      ok: false,
      group: group,
      reason: normalizeReason(o.reason),
      cached: cached
    }
    const msg = truncateText(trimText(asText(o.msg)), MAX_MSG_CHARS)
    if (msg) payload.msg = msg
    return fitFrame(encode(type, payload))
  }

  if (!normalizeGroup(o.group)) return null
  const src = normalizeSrc(o.src)
  const tz = normalizeTz(o.tz)
  if (!src || !tz) return null
  if (!isShortTime(o.quoteAt) || !isShortTime(o.fetchedAt)) return null
  const items = normalizeStockItems(o.items)
  if (!items.length) return null
  return fitFrame(encode(type, {
    id: id,
    ok: true,
    group: group,
    src: src,
    tz: tz,
    quoteAt: o.quoteAt,
    fetchedAt: o.fetchedAt,
    cached: cached,
    items: items.map(stockWireItem)
  }))
}

function buildFx(type, id, opts) {
  const o = opts && typeof opts === 'object' ? opts : {}
  const cached = o.cached === true
  const ok = o.ok !== false
  const base = normalizeBase(o.base) || DEFAULT_FX_BASE

  if (!ok) {
    const payload = {
      id: id,
      ok: false,
      base: base,
      reason: normalizeReason(o.reason),
      cached: cached
    }
    const msg = truncateText(trimText(asText(o.msg)), MAX_MSG_CHARS)
    if (msg) payload.msg = msg
    return fitFrame(encode(type, payload))
  }

  if (!normalizeBase(o.base)) return null
  const src = normalizeSrc(o.src)
  if (!src) return null
  if (!isIsoDate(o.date) || !isShortTime(o.fetchedAt)) return null
  const items = normalizeFxItems(o.items)
  if (!items.length) return null
  return fitFrame(encode(type, {
    id: id,
    ok: true,
    base: base,
    src: src,
    date: o.date,
    fetchedAt: o.fetchedAt,
    cached: cached,
    items: items
  }))
}

/** 手机→手环：应答股指（id 必须与请求一致；缺失返回 null）。 */
export function stockResMessage(opts) {
  const o = opts && typeof opts === 'object' ? opts : {}
  if (!isValidId(o.id)) return null
  return buildStock(TYPES.STOCK_RES, o.id, o)
}

/** 手机→手环：主动推送股指；无 id 时自动生成 `fd-push-...`（不按 id 配对）。 */
export function stockPushMessage(opts) {
  const o = opts && typeof opts === 'object' ? opts : {}
  const id = isValidId(o.id) ? o.id : makeId('fd-push')
  return buildStock(TYPES.STOCK_PUSH, id, o)
}

/** 手机→手环：应答汇率（id 必须与请求一致；缺失返回 null）。 */
export function fxResMessage(opts) {
  const o = opts && typeof opts === 'object' ? opts : {}
  if (!isValidId(o.id)) return null
  return buildFx(TYPES.FX_RES, o.id, o)
}

/** 手机→手环：主动推送汇率；无 id 时自动生成 `fd-push-...`。 */
export function fxPushMessage(opts) {
  const o = opts && typeof opts === 'object' ? opts : {}
  const id = isValidId(o.id) ? o.id : makeId('fd-push')
  return buildFx(TYPES.FX_PUSH, id, o)
}

// =====================================================================
// 热搜榜（hot）与 RSS 阅读（rss）协议扩展（bandbox-feed v1）

export default {
  APP_ID,
  VERSION,
  TARGET_PKG,
  MAX_FRAME_BYTES,
  REQUEST_TIMEOUT_MS,
  MAX_MSG_CHARS,
  MAX_ID_CHARS,
  MAX_STOCK_ITEMS,
  MAX_FX_ITEMS,
  MAX_STOCK_NAME,
  MAX_FX_NAME,
  MAX_STOCK_CODE_CHARS,
  MAX_SRC_CHARS,
  MAX_NUMBER_CHARS,
  DEFAULT_STOCK_GROUP,
  DEFAULT_FX_BASE,
  WAITING_TEXT,
  STOCK_GROUPS,
  TZ_LIST,
  FX_UNITS,
  TYPES,
  REASONS,
  REASON_LIST,
  REASON_TEXT,
  PARSE_ERRORS,
  byteLength,
  truncateText,
  makeId,
  isValidId,
  message,
  encode,
  parse,
  typeKind,
  isKnownType,
  isRequestType,
  isResType,
  isPushType,
  normalizeForce,
  normalizeGroup,
  normalizeBase,
  normalizeTz,
  normalizeSrc,
  normalizeReason,
  reasonText,
  isNumericText,
  formatShortTime,
  formatIsoDate,
  isShortTime,
  isIsoDate,
  formatPct,
  normalizePct,
  pctSign,
  normalizePrice,
  normalizeRate,
  normalizeInv,
  normalizeBuy,
  normalizeShares,
  normalizeChange,
  fxDisplayUnit,
  formatFxValue,
  updatedHm,
  withinLimit,
  trimToLimit,
  validateStockReq,
  validateFxReq,
  validateStockRes,
  validateFxRes,
  isStockStale,
  isFxStale,
  isStale,
  stockReqMessage,
  fxReqMessage,
  stockResMessage,
  stockPushMessage,
  fxResMessage,
  fxPushMessage
}
