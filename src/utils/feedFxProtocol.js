/**
 * BandBox 信息流协议 · 汇率子集（bandbox-feed fx）：常量 / 校验器 / 构造器。
 *
 * 真源与 feedProtocol.js 联合视图、Android 端 FeedProtocol.kt 一致（两端常量、
 * 字段、reason 枚举与错误语义逐项一致）。汇率页面 bundle 只加载本模块 +
 * feedBase 公共信封，不再携带股指持仓 / hot / rss 代码。
 *
 * 公共信封（byteLength / parse / encode / isShortTime / isIsoDate / trimToLimit /
 * fitFrame / 数值归一化内核等）唯一真源 ./feedBase.js。
 *
 * 消息集：
 *   手环→手机 fx_req    { id, base, force }
 *   手机→手环 fx_res / fx_push { id, ok, base, src, date, fetchedAt, cached, items[] }
 *
 * 汇率 stale 与股指同口径（ok=false / cached=true / 请求失败超时）。date 仅作
 * 「汇率日」展示，不参与 stale 判定：Frankfurter date 是 UTC 0 点翻篇的日历起息日，
 * 与手环本地日期直接比较会在北京时间 00:00–08:00 把刚拉到的 cached=false 新鲜帧
 * 误判为 stale。
 */
import {
  APP_ID, VERSION, MAX_MSG_CHARS, WAITING_TEXT, REASONS, PARSE_ERRORS,
  trimText, asText, truncateText, makeId, isValidId, encode, parse,
  normalizeForce, normalizeSrc, normalizeReason, reasonText, isShortTime,
  isIsoDate, isNumericText, normalizePositiveNumber, fitFrame
} from './feedBase.js'

/** 汇率子集消息类型（全表见 feedProtocol.js 的 TYPES）。 */
export const TYPES = {
  FX_REQ: 'fx_req',
  FX_RES: 'fx_res',
  FX_PUSH: 'fx_push'
}

export const MAX_FX_ITEMS = 12
export const MAX_FX_NAME = 12

export const DEFAULT_FX_BASE = 'CNY'

/** 汇率显示单位枚举（u 由 inv 派生，见 fxDisplayUnit）。 */
export const FX_UNITS = [1, 100, 1000]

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

function toNumber(value) {
  if (typeof value === 'number') return Number.isFinite(value) ? value : null
  if (typeof value !== 'string') return null
  if (!isNumericText(value)) return null
  const n = Number(trimText(value))
  return Number.isFinite(n) ? n : null
}

/** 汇率数字字符串归一化（保留源精度，不重排小数位）。 */
export function normalizeRate(raw) {
  return normalizePositiveNumber(raw, true)
}

export function normalizeInv(raw) {
  return normalizePositiveNumber(raw, true)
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

/**
 * 汇率 stale 判据：与股指完全一致（ok=false / cached=true / 请求失败超时）。
 * today 参数仅为兼容既有调用点保留，**不参与判定**。
 */
export function isFxStale(res, today, requestFailed) {
  if (requestFailed === true) return true
  if (!res || res.ok !== true) return true
  return res.cached === true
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

/** 手环→手机：请求汇率。 */
export function fxReqMessage(opts) {
  const o = opts && typeof opts === 'object' ? opts : {}
  const base = normalizeBase(o.base) || DEFAULT_FX_BASE
  const force = normalizeForce(o.force) === 1 ? 1 : 0
  const id = isValidId(o.id) ? o.id : makeId('fd')
  return encode(TYPES.FX_REQ, { id: id, base: base, force: force })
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

export { APP_ID, VERSION, WAITING_TEXT, reasonText, isIsoDate }

export default {
  APP_ID,
  VERSION,
  WAITING_TEXT,
  TYPES,
  MAX_FX_ITEMS,
  MAX_FX_NAME,
  DEFAULT_FX_BASE,
  FX_UNITS,
  normalizeBase,
  normalizeRate,
  normalizeInv,
  fxDisplayUnit,
  formatFxValue,
  isFxStale,
  validateFxReq,
  validateFxRes,
  fxReqMessage,
  fxResMessage,
  fxPushMessage,
  reasonText,
  isIsoDate
}