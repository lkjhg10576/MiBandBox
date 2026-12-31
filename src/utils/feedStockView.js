/**
 * 信息流股指页面纯展示逻辑：分组名、涨跌配色、时间片段、持仓盈亏详情。
 *
 * 约束：无 @system.*、无 g、无跨 bundle 状态 —— 页面只 bind 结果，
 * Node 单测可直接 import（tools/test-feed-bridge.mjs 覆盖）。
 * 所有格式化口径与 feedStockProtocol / feedBase 保持一致（pct 带符号）。
 * 汇率相关展示在 feedFxView.js，本模块不携带 fx 代码。
 */
import {
  pctSign, STOCK_GROUPS, normalizeBuy, normalizeShares,
  normalizePrice, normalizeChange, updatedHm
} from './feedStockProtocol.js'
import { pad2, isNumericText } from './feedBase.js'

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

const UP_COLOR = '#FF4D4F'
const DOWN_COLOR = '#2ECC71'
const FLAT_COLOR = 'rgba(255,255,255,0.72)'
const UP_BG = 'rgba(255,77,79,0.16)'
const DOWN_BG = 'rgba(46,204,113,0.16)'
const FLAT_BG = '#262626'

/** 分组中文名（非法值回落 A股）。 */
export function groupName(group) {
  return GROUP_NAMES[group] || GROUP_NAMES.cn
}

/** 分组左右切换（循环），delta 只取 ±1。 */
export function shiftGroup(group, delta) {
  const list = STOCK_GROUPS
  let i = list.indexOf(group)
  if (i < 0) i = 0
  const n = list.length
  const step = delta < 0 ? -1 : 1
  const j = (i + step + n) % n
  return list[j]
}

/** 涨跌配色：cn = 红涨绿跌（默认），intl = 绿涨红跌；平盘中性。 */
export function pctTone(mode, pct) {
  const sign = pctSign(pct)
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

/** 买入价显示文本：未设置（空串）显示占位 --。 */
export function buyText(buy) {
  return typeof buy === 'string' && buy ? buy : '--'
}

/** 已买入股数显示文本：未设置（空串）显示占位 --。 */
export function sharesText(shares) {
  return typeof shares === 'string' && shares ? shares : '--'
}

function parseDecimal(raw) {
  const s = String(raw == null ? '' : raw).replace(/^\s+|\s+$/g, '')
  if (!s || !isNumericText(s)) return null
  let i = 0
  let sign = 1
  if (s.charAt(0) === '-') { sign = -1; i = 1 }
  else if (s.charAt(0) === '+') { i = 1 }
  const body = s.substring(i)
  const dot = body.indexOf('.')
  const intPart = dot >= 0 ? body.substring(0, dot) : body
  const fracPart = dot >= 0 ? body.substring(dot + 1) : ''
  const rawDigits = (intPart + fracPart).replace(/^0+/, '')
  if (!rawDigits) return { sign: 0, digits: '0', scale: 0 }
  return { sign: sign, digits: rawDigits, scale: fracPart.length }
}

function mulDigits(a, b) {
  if (a === '0' || b === '0') return '0'
  const m = a.length
  const n = b.length
  const res = []
  for (let i = 0; i < m + n; i++) res.push(0)
  for (let i = m - 1; i >= 0; i--) {
    const da = a.charCodeAt(i) - 48
    for (let j = n - 1; j >= 0; j--) {
      const p = da * (b.charCodeAt(j) - 48) + res[i + j + 1]
      res[i + j + 1] = p % 10
      res[i + j] += Math.floor(p / 10)
    }
  }
  let out = ''
  for (let k = 0; k < res.length; k++) {
    if (!out && res[k] === 0) continue
    out += String(res[k])
  }
  return out || '0'
}

function addOne(digits) {
  const arr = []
  for (let i = 0; i < digits.length; i++) arr.push(digits.charCodeAt(i) - 48)
  let carry = 1
  for (let i = arr.length - 1; i >= 0 && carry; i--) {
    const s = arr[i] + carry
    arr[i] = s % 10
    carry = Math.floor(s / 10)
  }
  if (carry) arr.unshift(carry)
  let out = ''
  for (let i = 0; i < arr.length; i++) out += String(arr[i])
  return out
}

function mulToCents(aRaw, bRaw) {
  const a = parseDecimal(aRaw)
  const b = parseDecimal(bRaw)
  if (!a || !b) return null
  if (a.sign === 0 || b.sign === 0) return { sign: 0, abs: '0' }
  const prod = mulDigits(a.digits, b.digits)
  const scale = a.scale + b.scale
  let abs
  if (scale <= 2) {
    abs = prod
    for (let i = 0; i < 2 - scale; i++) abs += '0'
  } else {
    const drop = scale - 2
    let padded = prod
    while (padded.length <= drop) padded = '0' + padded
    const split = padded.length - drop
    let head = padded.substring(0, split).replace(/^0+/, '') || '0'
    if (padded.charAt(split) >= '5') head = addOne(head)
    abs = head
  }
  abs = abs.replace(/^0+/, '') || '0'
  if (abs === '0') return { sign: 0, abs: '0' }
  return { sign: a.sign * b.sign, abs: abs }
}

function cmpAbs(a, b) {
  if (a.length !== b.length) return a.length < b.length ? -1 : 1
  if (a === b) return 0
  return a < b ? -1 : 1
}

function addAbs(a, b) {
  let i = a.length - 1
  let j = b.length - 1
  let carry = 0
  let out = ''
  while (i >= 0 || j >= 0 || carry > 0) {
    const da = i >= 0 ? a.charCodeAt(i--) - 48 : 0
    const db = j >= 0 ? b.charCodeAt(j--) - 48 : 0
    const s = da + db + carry
    out = String(s % 10) + out
    carry = Math.floor(s / 10)
  }
  return out.replace(/^0+/, '') || '0'
}

function subAbs(a, b) {
  let i = a.length - 1
  let j = b.length - 1
  let borrow = 0
  let out = ''
  while (i >= 0) {
    const da = a.charCodeAt(i--) - 48 - borrow
    const db = j >= 0 ? b.charCodeAt(j--) - 48 : 0
    if (da < db) {
      out = String(da + 10 - db) + out
      borrow = 1
    } else {
      out = String(da - db) + out
      borrow = 0
    }
  }
  return out.replace(/^0+/, '') || '0'
}

function subCents(cur, buy) {
  const sA = cur.sign
  const sB = -buy.sign
  if (sA === 0 && sB === 0) return { sign: 0, abs: '0' }
  if (sA === 0) return { sign: sB, abs: buy.abs }
  if (sB === 0) return { sign: sA, abs: cur.abs }
  if (sA === sB) return { sign: sA, abs: addAbs(cur.abs, buy.abs) }
  const c = cmpAbs(cur.abs, buy.abs)
  if (c === 0) return { sign: 0, abs: '0' }
  if (c > 0) return { sign: sA, abs: subAbs(cur.abs, buy.abs) }
  return { sign: sB, abs: subAbs(buy.abs, cur.abs) }
}

function formatCents(cents) {
  if (!cents || cents.sign === 0 || cents.abs === '0') return '0.00'
  let d = cents.abs
  while (d.length < 3) d = '0' + d
  const head = d.substring(0, d.length - 2)
  const tail = d.substring(d.length - 2)
  return (cents.sign < 0 ? '-' : '') + head + '.' + tail
}

function formatPnl(cents) {
  if (!cents) return { text: '--', sign: 0, color: FLAT_COLOR }
  if (cents.sign > 0) {
    return {
      text: '赚 +' + formatCents({ sign: 1, abs: cents.abs }),
      sign: 1,
      color: UP_COLOR
    }
  }
  if (cents.sign < 0) {
    return {
      text: '亏 -' + formatCents({ sign: 1, abs: cents.abs }),
      sign: -1,
      color: DOWN_COLOR
    }
  }
  return { text: '持平 0.00', sign: 0, color: FLAT_COLOR }
}

/**
 * 股票详情页展示模型（含持仓总额、总盈亏状态与今日盈亏，红涨绿跌）：
 *   - 买入时总额 = buy × shares
 *   - 当前总额   = price × shares
 *   - 盈亏状态   = 当前总额 − 买入时总额（正数：赚 +…，负数：亏 -…）
 *   - 今日盈亏   = change × shares（今日涨跌额 × 已买入股数）
 */
export function stockDetail(item) {
  if (!item || typeof item !== 'object') {
    return {
      name: '--',
      code: '--',
      price: '--',
      pct: '--',
      pctColor: FLAT_COLOR,
      pctBg: FLAT_BG,
      buy: '--',
      shares: '--',
      buyTotal: '--',
      curTotal: '--',
      pnlText: '--',
      pnlSign: 0,
      pnlColor: FLAT_COLOR,
      todayPnlText: '--',
      todayPnlSign: 0,
      todayPnlColor: FLAT_COLOR
    }
  }
  const tone = pctTone('cn', item.pct)
  const pct = typeof item.pct === 'string' && item.pct
    ? (item.pct.charAt(item.pct.length - 1) === '%' ? item.pct : item.pct + '%')
    : '--'
  const buyRaw = normalizeBuy(item.buy)
  const sharesRaw = normalizeShares(item.shares)
  const priceRaw = normalizePrice(item.price)
  const changeRaw = normalizeChange(item.change)

  const buyCents = buyRaw && sharesRaw ? mulToCents(buyRaw, sharesRaw) : null
  const curCents = priceRaw && sharesRaw ? mulToCents(priceRaw, sharesRaw) : null
  const todayCents = changeRaw && sharesRaw ? mulToCents(changeRaw, sharesRaw) : null
  const buyTotal = buyCents ? formatCents(buyCents) : '--'
  const curTotal = curCents ? formatCents(curCents) : '--'

  const pnl = buyCents && curCents ? formatPnl(subCents(curCents, buyCents)) : formatPnl(null)
  const todayPnl = formatPnl(todayCents)

  return {
    name: typeof item.name === 'string' && item.name ? item.name : '--',
    code: typeof item.code === 'string' && item.code ? item.code : '--',
    price: priceRaw || '--',
    pct: pct,
    pctColor: tone.color,
    pctBg: tone.bg,
    buy: buyRaw || '--',
    shares: sharesRaw || '--',
    buyTotal: buyTotal,
    curTotal: curTotal,
    pnlText: pnl.text,
    pnlSign: pnl.sign,
    pnlColor: pnl.color,
    todayPnlText: todayPnl.text,
    todayPnlSign: todayPnl.sign,
    todayPnlColor: todayPnl.color
  }
}

/** 「最后更新 hh:mm」：优先 fetchedAt 的 HH:mm，无则 savedAt 本地时间。 */
export function hmText(res, savedAt) {
  if (res) {
    const hm = updatedHm(res)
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
  buyText,
  sharesText,
  stockDetail,
  hmText,
  stockSrcLabel,
  indexOfCode
}