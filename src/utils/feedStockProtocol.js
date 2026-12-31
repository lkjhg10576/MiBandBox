/**
 * BandBox 信息流协议 · 股指子集（bandbox-feed stock）：常量 / 校验器 / 构造器。
 *
 * 真源与 feedProtocol.js 联合视图、Android 端 FeedProtocol.kt 一致（两端常量、
 * 字段、reason 枚举与错误语义逐项一致）。股指页面 bundle 只加载本模块 +
 * feedBase 公共信封，不再携带 fx / hot / rss 代码。
 *
 * 公共信封（byteLength / parse / encode / message / isShortTime / trimToLimit /
 * fitFrame / 数值归一化内核等）唯一真源 ./feedBase.js。
 *
 * 单帧 UTF-8 上限 8192 字节；不分片、无 crc。发送前必须裁剪到限内。
 *
 * ok / cached 语义（手环据此决定「最后更新 hh:mm」红字）：
 *   ok=true,  cached=false → 本次成功拉取到最新数据（非 stale）
 *   ok=true,  cached=true  → 可用但非最新（TTL 命中 / force 冷却 / 上游失败回退缓存）
 *   ok=false               → 无可用数据，带 reason 与可选 msg（≤ 40 字）（stale）
 */
import {
  APP_ID, VERSION, MAX_MSG_CHARS, WAITING_TEXT, REASONS, PARSE_ERRORS,
  trimText, asText, truncateText, makeId, isValidId, encode, parse,
  normalizeForce, normalizeSrc, normalizeReason, reasonText, isShortTime,
  isNumericText, normalizePositiveNumber, fitFrame, updatedHm
} from './feedBase.js'

/** 股指子集消息类型（全表见 feedProtocol.js 的 TYPES）。 */
export const TYPES = {
  STOCK_REQ: 'stock_req',
  STOCK_RES: 'stock_res',
  STOCK_PUSH: 'stock_push'
}

export const MAX_STOCK_ITEMS = 12
export const MAX_STOCK_NAME = 12
export const MAX_STOCK_CODE_CHARS = 32

export const DEFAULT_STOCK_GROUP = 'cn'

/** 股指分组（§3.2 冻结；Phase-3.1 早期的 global 已拆为 hk / us）。 */
export const STOCK_GROUPS = ['cn', 'hk', 'us', 'custom']

/** 行情时区枚举。 */
export const TZ_LIST = ['CN', 'HK', 'US']

/** 股指分组归一化（大小写不敏感）；非法返回空串。 */
export function normalizeGroup(value) {
  if (typeof value !== 'string') return ''
  const g = trimText(value).toLowerCase()
  return STOCK_GROUPS.indexOf(g) >= 0 ? g : ''
}

/** 时区归一化；非法返回空串。 */
export function normalizeTz(value) {
  if (typeof value !== 'string') return ''
  const tz = trimText(value).toUpperCase()
  return TZ_LIST.indexOf(tz) >= 0 ? tz : ''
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

/** 现价数字字符串归一化（保留源精度，不重排小数位）。 */
export function normalizePrice(raw) {
  return normalizePositiveNumber(raw, false)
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

/** 是否 stale：ok=false / cached=true / 请求失败超时。 */
export function isStockStale(res, requestFailed) {
  if (requestFailed === true) return true
  if (!res || res.ok !== true) return true
  return res.cached === true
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

/** 手环→手机：请求股指。force 取 1（页面打开/刷新）或 0。 */
export function stockReqMessage(opts) {
  const o = opts && typeof opts === 'object' ? opts : {}
  const group = normalizeGroup(o.group) || DEFAULT_STOCK_GROUP
  const force = normalizeForce(o.force) === 1 ? 1 : 0
  const id = isValidId(o.id) ? o.id : makeId('fd')
  return encode(TYPES.STOCK_REQ, { id: id, group: group, force: force })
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

export { APP_ID, VERSION, WAITING_TEXT, reasonText, updatedHm }

export default {
  APP_ID,
  VERSION,
  WAITING_TEXT,
  TYPES,
  MAX_STOCK_ITEMS,
  MAX_STOCK_NAME,
  MAX_STOCK_CODE_CHARS,
  DEFAULT_STOCK_GROUP,
  STOCK_GROUPS,
  TZ_LIST,
  normalizeGroup,
  normalizeTz,
  formatPct,
  normalizePct,
  pctSign,
  normalizePrice,
  normalizeBuy,
  normalizeShares,
  normalizeChange,
  isStockStale,
  validateStockReq,
  validateStockRes,
  stockReqMessage,
  stockResMessage,
  stockPushMessage,
  reasonText,
  updatedHm
}