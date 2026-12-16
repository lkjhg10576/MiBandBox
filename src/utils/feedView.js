/**
 * 信息流页面纯展示逻辑：分组名、涨跌配色、时间片段、汇率行与离线换算。
 *
 * 约束：无 @system.*、无 g、无跨 bundle 状态 —— 页面只 bind 结果，
 * Node 单测可直接 import（tools/test-feed-bridge.mjs 覆盖）。
 * 所有格式化口径与 feedProtocol 保持一致（pct 带符号、inv×u 小数位规则）。
 */
import feed from './feedProtocol'

const GROUP_NAMES = {
  cn: 'A股',
  hk: '港股',
  us: '美股',
  custom: '自选'
}

const STOCK_SRC = {
  tencent: '腾讯',
  eastmoney: '东方财富',
  sina: '新浪'
}

const FX_SRC = {
  frankfurter: 'Frankfurter',
  'frankfurter-cfets': 'Frankfurter 中间价',
  'frankfurter-ecb': 'Frankfurter ECB',
  'er-api': 'ER-API'
}

const CURRENCY_NAMES = {
  CNY: '元',
  USD: '美元',
  EUR: '欧元',
  HKD: '港币',
  JPY: '日元',
  GBP: '英镑',
  KRW: '韩元',
  AUD: '澳元',
  CAD: '加元',
  SGD: '新加坡元',
  TWD: '新台币'
}

const UP_COLOR = '#FF4D4F'
const DOWN_COLOR = '#2ECC71'
const FLAT_COLOR = 'rgba(255,255,255,0.72)'
const UP_BG = 'rgba(255,77,79,0.16)'
const DOWN_BG = 'rgba(46,204,113,0.16)'
const FLAT_BG = '#262626'

function pad2(n) {
  return n < 10 ? '0' + n : String(n)
}

/** 分组中文名（非法值回落 A股）。 */
export function groupName(group) {
  return GROUP_NAMES[group] || GROUP_NAMES.cn
}

/** 分组左右切换（循环），delta 只取 ±1。 */
export function shiftGroup(group, delta) {
  const list = feed.STOCK_GROUPS
  let i = list.indexOf(group)
  if (i < 0) i = 0
  const n = list.length
  const step = delta < 0 ? -1 : 1
  const j = (i + step + n) % n
  return list[j]
}

/** 涨跌配色：cn = 红涨绿跌（默认），intl = 绿涨红跌；平盘中性。 */
export function pctTone(mode, pct) {
  const sign = feed.pctSign(pct)
  if (sign === 0) return { color: FLAT_COLOR, bg: FLAT_BG }
  const redUp = mode !== 'intl'
  const upColor = redUp ? UP_COLOR : DOWN_COLOR
  const downColor = redUp ? DOWN_COLOR : UP_COLOR
  const upBg = redUp ? UP_BG : DOWN_BG
  const downBg = redUp ? DOWN_BG : UP_BG
  return sign > 0
    ? { color: upColor, bg: upBg }
    : { color: downColor, bg: downBg }
}

/** 现价长度分档：长数字/窄屏降一档字号（14）避免溢出，短数字 16。 */
export function priceFontSize(price, narrow) {
  if (narrow === true) return 14
  const s = String(price == null ? '' : price)
  return s.length >= 8 ? 14 : 16
}

/** 「最后更新 hh:mm」：优先 fetchedAt 的 HH:mm，无则 savedAt 本地时间。 */
export function hmText(res, savedAt) {
  if (res) {
    const hm = feed.updatedHm(res)
    if (hm) return hm
  }
  const ms = typeof savedAt === 'number' && savedAt > 0 ? savedAt : 0
  if (!ms) return ''
  const d = new Date(ms)
  return pad2(d.getHours()) + ':' + pad2(d.getMinutes())
}

/** 股指数据源短名。 */
export function stockSrcLabel(src) {
  return STOCK_SRC[src] || (typeof src === 'string' && src ? src : '手机伴侣')
}

/** 汇率数据源短名；er-api 的署名单列一行（见 footerSrc）。 */
export function fxSrcLabel(src) {
  return FX_SRC[src] || (typeof src === 'string' && src ? src : '手机伴侣')
}

/** er-api 必须显示官方署名，其它源显示短名。 */
export function fxFooterSrc(src) {
  return src === 'er-api' ? 'Rates By Exchange Rate API' : fxSrcLabel(src)
}

/** 基准币中文名（未知币种回落代码本身）。 */
export function baseLabel(base) {
  const code = typeof base === 'string' && base ? base : feed.DEFAULT_FX_BASE
  return CURRENCY_NAMES[code] || code
}

/** 基准币视角提示：in = 1 外币 = x 元；out = 1 元 = x 外币。 */
export function viewHint(view, base) {
  const label = baseLabel(base)
  return view === 'out'
    ? '1 ' + label + ' = x 外币'
    : '1 外币 = x ' + label
}

/** 反向视角显示值（1 base = rate quote）：≥100 两位小数，否则四位。 */
export function formatRate(rate) {
  const n = Number(rate)
  if (!Number.isFinite(n) || n <= 0) return ''
  const decimals = n >= 100 ? 2 : 4
  return n.toFixed(decimals)
}

/**
 * 汇率行：in 视角显示「100 日元 = 4.1370 元」（u 由 inv 派生），
 * out 视角显示「1 元 = 0.1498 美元」。
 */
export function fxRow(item, view, base) {
  if (!item || typeof item.code !== 'string') return null
  const code = item.code
  const name = typeof item.name === 'string' ? item.name : code
  if (view === 'out') {
    return {
      code: code,
      label: code + ' ' + name,
      value: formatRate(item.rate)
    }
  }
  const u = typeof item.u === 'number' ? item.u : feed.fxDisplayUnit(item.inv)
  const prefix = u > 1 ? String(u) + ' ' : ''
  return {
    code: code,
    label: prefix + code + ' ' + name,
    value: feed.formatFxValue(item.inv, u)
  }
}

/** 全部汇率行（最多 12 条，顺序保持协议数组顺序）。 */
export function fxRows(items, view, base) {
  const out = []
  if (!Array.isArray(items)) return out
  for (let i = 0; i < items.length; i++) {
    const row = fxRow(items[i], view, base)
    if (row) out.push(row)
  }
  return out
}

/**
 * 离线金额换算：amount 目标币金额 × inv = 基准币金额。
 * 不发起任何请求；无有效行/金额返回空串。
 */
export function convertLine(amount, item, base) {
  if (!item || typeof item.code !== 'string') return ''
  const text = String(amount == null ? '' : amount).replace(/^\s+|\s+$/g, '')
  if (!text) return ''
  const n = Number(text)
  const inv = Number(item.inv)
  if (!Number.isFinite(n) || !Number.isFinite(inv) || n <= 0 || inv <= 0) return ''
  const v = n * inv
  const out = v >= 1 ? v.toFixed(2) : v.toFixed(4)
  const code = typeof base === 'string' && base ? base : feed.DEFAULT_FX_BASE
  return text + ' ' + item.code + ' = ' + out + ' ' + code
}

/** 汇率数据超过该时长（毫秒）视为过旧，界面标红提醒。 */
export const FX_OUTDATED_MS = 60 * 60 * 1000

/** 解析协议短时间 `MM-DD HH:mm` 为本地毫秒时间戳；非法返回 0。
 *  年份按 nowMs 当年推断，若解析结果比当前时间超前 1 天以上则按上一年（跨年缓存）。 */
export function parseShortStamp(value, nowMs) {
  if (!feed.isShortTime(value)) return 0
  const now = typeof nowMs === 'number' && Number.isFinite(nowMs) ? nowMs : Date.now()
  const month = Number(value.substring(0, 2))
  const day = Number(value.substring(3, 5))
  const hour = Number(value.substring(6, 8))
  const minute = Number(value.substring(9, 11))
  const year = new Date(now).getFullYear()
  let ts = new Date(year, month - 1, day, hour, minute, 0, 0).getTime()
  if (!Number.isFinite(ts)) return 0
  if (ts > now + 24 * 60 * 60 * 1000) {
    ts = new Date(year - 1, month - 1, day, hour, minute, 0, 0).getTime()
  }
  return Number.isFinite(ts) ? ts : 0
}

/** 最后更新时间文本片段 `MM-DD HH:mm`：优先 fetchedAt，无则 savedAt 本地时间。 */
export function fxUpdatedStamp(rec, nowMs) {
  if (!rec) return ''
  if (feed.isShortTime(rec.fetchedAt)) return rec.fetchedAt
  const ms = typeof rec.savedAt === 'number' && rec.savedAt > 0 ? rec.savedAt : 0
  if (!ms) return ''
  const d = new Date(ms)
  if (!Number.isFinite(d.getTime())) return ''
  return pad2(d.getMonth() + 1) + '-' + pad2(d.getDate()) + ' ' +
    pad2(d.getHours()) + ':' + pad2(d.getMinutes())
}

/** 最后更新的毫秒时间戳：优先 fetchedAt（协议短时间），无则 savedAt；未知返回 0。 */
export function fxUpdatedAt(rec, nowMs) {
  if (!rec) return 0
  if (feed.isShortTime(rec.fetchedAt)) return parseShortStamp(rec.fetchedAt, nowMs)
  const ms = typeof rec.savedAt === 'number' && rec.savedAt > 0 ? rec.savedAt : 0
  return ms
}

/** 最后更新时间距 nowMs 是否超过 maxAgeMs（默认 1 小时）；无记录/无时间戳不标旧。 */
export function isFxOutdated(rec, nowMs, maxAgeMs) {
  if (!rec) return false
  const now = typeof nowMs === 'number' && Number.isFinite(nowMs) ? nowMs : Date.now()
  const at = fxUpdatedAt(rec, now)
  if (!at) return false
  const limit = typeof maxAgeMs === 'number' && maxAgeMs > 0 ? maxAgeMs : FX_OUTDATED_MS
  return now - at > limit
}

/**
 * 汇率的币种表（含基准币与全部报价币种），供换算页选择与离线换算。
 * 基准币 inv=1（1 基准币 = 1 基准币）；报价币种 inv = 1 单位该币种折合多少基准币。
 * 无有效数据时返回常见币种占位（inv=0），仅便于先选币种，换算结果为 —。
 */
export function fxCurrencies(rec) {
  const base = rec && feed.normalizeBase(rec.base) ? feed.normalizeBase(rec.base) : feed.DEFAULT_FX_BASE
  const list = [{ code: base, name: baseLabel(base), rate: '1', inv: 1, base: true }]
  const items = rec && Array.isArray(rec.items) ? rec.items : []
  let count = 0
  for (let i = 0; i < items.length; i++) {
    const it = items[i]
    if (!it) continue
    const code = feed.normalizeBase(it.code)
    if (!code || code === base) continue
    let dup = false
    for (let j = 0; j < list.length; j++) {
      if (list[j].code === code) { dup = true; break }
    }
    if (dup) continue
    const inv = Number(it.inv)
    if (!Number.isFinite(inv) || inv <= 0) continue
    const rate = typeof it.rate === 'string' && it.rate ? it.rate : ''
    const name = typeof it.name === 'string' && it.name ? it.name : code
    list.push({ code: code, name: name, rate: rate, inv: inv, base: false })
    count++
  }
  if (count > 0) return list

  const codes = ['CNY', 'USD', 'EUR', 'HKD', 'JPY', 'GBP', 'KRW', 'AUD', 'CAD', 'SGD', 'TWD']
  const out = []
  for (let i = 0; i < codes.length; i++) {
    const c = codes[i]
    out.push({ code: c, name: baseLabel(c), rate: '', inv: c === base ? 1 : 0, base: c === base })
  }
  let hasBase = false
  for (let i = 0; i < out.length; i++) {
    if (out[i].code === base) { hasBase = true; break }
  }
  if (!hasBase) out.unshift({ code: base, name: baseLabel(base), rate: '', inv: 1, base: true })
  return out
}

/** 在币种表里按 code 找项；找不到返回 null。 */
export function fxFind(list, code) {
  if (!Array.isArray(list) || !code) return null
  for (let i = 0; i < list.length; i++) {
    if (list[i] && list[i].code === code) return list[i]
  }
  return null
}

function formatConverted(v) {
  if (v === 0) return '0'
  const abs = Math.abs(v)
  if (abs >= 1e12 || abs < 0.0001) {
    const parts = v.toExponential(4).split('e')
    let mant = parts[0]
    if (mant.indexOf('.') >= 0) mant = mant.replace(/0+$/, '').replace(/\.$/, '')
    return mant + 'e' + parts[1]
  }
  if (abs >= 1) return v.toFixed(2)
  if (abs >= 0.01) return v.toFixed(4)
  return v.toFixed(6)
}

/**
 * 任意两币种间离线换算：amount × (from.inv / to.inv)。
 * 非法输入 / 缺汇率（inv<=0）返回空串；不发起任何请求。
 */
export function fxConvert(amountText, from, to) {
  if (!from || !to) return ''
  const text = String(amountText == null ? '' : amountText).replace(/^\s+|\s+$/g, '')
  if (!text || !feed.isNumericText(text)) return ''
  const n = Number(text)
  if (!Number.isFinite(n) || n < 0) return ''
  const invFrom = Number(from.inv)
  const invTo = Number(to.inv)
  if (!Number.isFinite(invFrom) || invFrom <= 0) return ''
  if (!Number.isFinite(invTo) || invTo <= 0) return ''
  const v = n * invFrom / invTo
  if (!Number.isFinite(v)) return ''
  return formatConverted(v)
}

/** 币种选择行副标题：基准币 / 1 基准币 = x 该币种 / 1 该币种 = x 基准币 / 等待数据。 */
export function fxSubText(cur, base) {
  if (!cur) return ''
  if (cur.base) return '基准货币'
  const b = typeof base === 'string' && base ? base : feed.DEFAULT_FX_BASE
  if (cur.rate) {
    const rate = formatRate(cur.rate)
    if (rate) return '1 ' + b + ' = ' + rate + ' ' + cur.code
  }
  if (cur.inv > 0) return '1 ' + cur.code + ' = ' + formatConverted(cur.inv) + ' ' + b
  return '等待汇率数据'
}

/** 在 items 里按 code 找下标（不用 .find）。 */
export function indexOfCode(items, code) {
  if (!Array.isArray(items) || !code) return -1
  for (let i = 0; i < items.length; i++) {
    if (items[i] && items[i].code === code) return i
  }
  return -1
}

export default {
  groupName,
  shiftGroup,
  pctTone,
  priceFontSize,
  hmText,
  stockSrcLabel,
  fxSrcLabel,
  fxFooterSrc,
  baseLabel,
  viewHint,
  formatRate,
  fxRow,
  fxRows,
  convertLine,
  indexOfCode,
  FX_OUTDATED_MS,
  parseShortStamp,
  fxUpdatedStamp,
  fxUpdatedAt,
  isFxOutdated,
  fxCurrencies,
  fxFind,
  fxConvert,
  fxSubText
}