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
  indexOfCode
}