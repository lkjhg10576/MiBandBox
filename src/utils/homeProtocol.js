/**
 * BandBox 首页自定义排序同步协议（bandbox-home v1）纯函数模块。
 *
 * 硬约束：
 *   - 零 @system.* 依赖，Node 单测可直接运行；
 *   - 禁 .find( / .includes( / .startsWith( / .endsWith(，保持全仓引擎兼容；
 *   - 与 Android 端 HomeLayoutProtocol.kt 逐项对齐。
 *
 * 消息集（公共信封 { app: 'bandbox-home', v: 1, type, id, ... }）：
 *   手机→手环 get   { id }
 *   手环→手机 state { id, profile, shape, cols, layout, homeStyle, todayAuto, hasToday,
 *                     showToday, lowPerf, rev, catalog, order, hasCustomOrder,
 *                     pin, favCount, hasFav, hide }
 *   手机→手环 set   { id, profile, baseRev, order, clearOrder?, applyLayout, layout? }
 *   手环→手机 ack   { id, ok: true, rev, state }
 *   手环→手机 err   { id, reason, rev?, state? }
 */
import { normalizeOrder } from './homeTools.js'

export const APP_ID = 'bandbox-home'
export const VERSION = 1
export const MAX_FRAME_BYTES = 16 * 1024
export const ID_RE = /^[A-Za-z0-9_.:-]{1,64}$/

export const TYPES = {
  GET: 'get',
  STATE: 'state',
  SET: 'set',
  ACK: 'ack',
  ERR: 'err'
}

export const ERRORS = {
  BAD_JSON: 'bad-json',
  BAD_APP: 'bad-app',
  VERSION: 'version',
  BAD_TYPE: 'bad-type',
  BAD_REQUEST: 'bad-request',
  PROFILE_MISMATCH: 'profile-mismatch',
  CONFLICT: 'conflict',
  BAD_ORDER: 'bad-order',
  BAD_LAYOUT: 'bad-layout',
  WRITE_FAILED: 'write-failed',
  STORAGE_FAILED: 'storage-failed',
  BUSY: 'busy'
}

/** 轻量确定性哈希（FNV-1a 32 位 + 长度），供配置版本 rev 使用。 */
export function hashRev(text) {
  const s = String(text == null ? '' : text)
  let h = 2166136261
  for (let i = 0; i < s.length; i++) {
    h ^= s.charCodeAt(i)
    h = (h + (h << 1) + (h << 4) + (h << 7) + (h << 8) + (h << 24)) >>> 0
  }
  return s.length.toString(36) + '-' + ('00000000' + h.toString(16)).slice(-8)
}

export function isValidId(id) {
  return typeof id === 'string' && ID_RE.test(id)
}

/** 提取工具目录的稳定 ID 数组（忽略 __ 占位项并去重）。 */
export function extractCatalogIds(appsList) {
  const out = []
  const seen = Object.create(null)
  const list = Array.isArray(appsList) ? appsList : []
  for (let i = 0; i < list.length; i++) {
    const a = list[i]
    const id = typeof a === 'string' ? a : (a && typeof a.id === 'string' ? a.id : '')
    if (!id || id.indexOf('__') === 0 || seen[id]) continue
    seen[id] = true
    out.push(id)
  }
  return out
}

export function normalizeLayoutMode(mode) {
  if (mode === 'list' || mode === 'cat' || mode === 'grid2') return mode
  return 'grid'
}

export function normalizeHomeStyle(mode) {
  if (mode === 'list' || mode === 'grid2') return mode
  return 'grid'
}

/** 目标样式在指定列数下是否可作为自定义排序的预览/应用样式。 */
export function isAllowedApplyLayout(layout, cols) {
  if (layout === 'list') return true
  if (cols === 3) return layout === 'grid2'
  return layout === 'grid'
}

/** 构造完整快照并计算确定性 rev（不含用户目标日文案，只含显隐布尔值）。 */
export function buildStateSnapshot(input) {
  const inp = input || {}
  const profile = String(inp.profile || '')
  const shape = String(inp.shape || '')
  const cols = inp.cols === 3 ? 3 : 2
  const layout = normalizeLayoutMode(inp.layout)
  const homeStyle = normalizeHomeStyle(inp.homeStyle)
  const todayAuto = inp.todayAuto === true
  const hasToday = inp.hasToday === true
  const showToday = !todayAuto || hasToday
  const lowPerf = inp.lowPerf === true
  const catalog = extractCatalogIds(inp.catalog || inp.apps)
  const rawOrder = Array.isArray(inp.order) ? inp.order : []
  const hasCustomOrder = rawOrder.length > 0
  const order = normalizeOrder(rawOrder, catalog.map((id) => ({ id })))
  const pin = sanitizeIdList(inp.pin, catalog, 4)
  const hide = sanitizeIdList(inp.hide, catalog, 0)
  const favCount = typeof inp.favCount === 'number' && isFinite(inp.favCount) && inp.favCount > 0
    ? Math.floor(inp.favCount)
    : (Array.isArray(inp.fav) ? inp.fav.length : 0)
  const hasFav = favCount > 0

  const revSource = [
    profile,
    shape,
    cols,
    layout,
    homeStyle,
    todayAuto ? '1' : '0',
    hasToday ? '1' : '0',
    showToday ? '1' : '0',
    lowPerf ? '1' : '0',
    hasCustomOrder ? '1' : '0',
    catalog.join(','),
    order.join(','),
    pin.join(','),
    favCount,
    hide.join(',')
  ].join('|')
  const rev = hashRev(revSource)

  return {
    profile,
    shape,
    cols,
    layout,
    homeStyle,
    todayAuto,
    hasToday,
    showToday,
    lowPerf,
    rev,
    catalog,
    order,
    hasCustomOrder,
    pin,
    favCount,
    hasFav,
    hide
  }
}

function sanitizeIdList(raw, catalog, maxLen) {
  const valid = Object.create(null)
  for (let i = 0; i < catalog.length; i++) valid[catalog[i]] = true
  const seen = Object.create(null)
  const out = []
  if (!Array.isArray(raw)) return out
  for (let i = 0; i < raw.length; i++) {
    const id = raw[i]
    if (typeof id === 'string' && valid[id] && !seen[id]) {
      seen[id] = true
      out.push(id)
      if (maxLen > 0 && out.length >= maxLen) break
    }
  }
  return out
}

/**
 * 校验客户端提交的 order 完整性：
 * 必须是字符串数组、无重复、无未知 ID、且完整包含当前目录全部工具 ID。
 */
export function validateOrder(rawOrder, appsList) {
  if (!Array.isArray(rawOrder)) return { ok: false, reason: ERRORS.BAD_ORDER }
  const catalog = extractCatalogIds(appsList)
  const valid = Object.create(null)
  for (let i = 0; i < catalog.length; i++) valid[catalog[i]] = true
  const seen = Object.create(null)
  const clean = []
  for (let i = 0; i < rawOrder.length; i++) {
    const id = rawOrder[i]
    if (typeof id !== 'string' || !valid[id] || seen[id]) {
      return { ok: false, reason: ERRORS.BAD_ORDER }
    }
    seen[id] = true
    clean.push(id)
  }
  if (clean.length !== catalog.length) {
    return { ok: false, reason: ERRORS.BAD_ORDER }
  }
  return { ok: true, order: clean }
}

/** 计算 set 请求内容指纹，用于幂等重放判定。 */
export function setFingerprint(msg) {
  const clearOrder = msg && msg.clearOrder === true
  const order = (!clearOrder && msg && Array.isArray(msg.order)) ? msg.order.join(',') : ''
  const applyLayout = msg && msg.applyLayout === true
  const layout = applyLayout && typeof msg.layout === 'string' ? msg.layout : ''
  return [
    msg && typeof msg.profile === 'string' ? msg.profile : '',
    msg && typeof msg.baseRev === 'string' ? msg.baseRev : '',
    clearOrder ? '1' : '0',
    order,
    applyLayout ? '1' : '0',
    layout
  ].join('|')
}

/** 解析来自手机的原始 JSON 文本。 */
export function parse(raw) {
  if (typeof raw === 'string' && raw.length > MAX_FRAME_BYTES) {
    return { ok: false, reason: ERRORS.BAD_REQUEST, id: '' }
  }
  let obj = raw
  if (typeof raw === 'string') {
    if (raw.indexOf('"' + APP_ID + '"') < 0) return { ok: false, reason: ERRORS.BAD_APP, id: '' }
    try {
      obj = JSON.parse(raw)
    } catch (e) {
      return { ok: false, reason: ERRORS.BAD_JSON, id: '' }
    }
  }
  if (!obj || typeof obj !== 'object' || Array.isArray(obj)) {
    return { ok: false, reason: ERRORS.BAD_JSON, id: '' }
  }
  if (obj.app !== APP_ID) {
    return { ok: false, reason: ERRORS.BAD_APP, id: '' }
  }
  const id = typeof obj.id === 'string' ? obj.id : ''
  if (obj.v !== VERSION) {
    return { ok: false, reason: ERRORS.VERSION, id }
  }
  const type = obj.type
  if (type !== TYPES.GET && type !== TYPES.SET) {
    return { ok: false, reason: ERRORS.BAD_TYPE, id }
  }
  if (!isValidId(id)) {
    return { ok: false, reason: ERRORS.BAD_REQUEST, id: '' }
  }
  return { ok: true, msg: obj }
}

export function stateMessage(id, snapshot) {
  const s = snapshot || {}
  return JSON.stringify({
    app: APP_ID,
    v: VERSION,
    type: TYPES.STATE,
    id: String(id || ''),
    profile: s.profile,
    shape: s.shape,
    cols: s.cols,
    layout: s.layout,
    homeStyle: s.homeStyle,
    todayAuto: s.todayAuto === true,
    hasToday: s.hasToday === true,
    showToday: s.showToday === true,
    lowPerf: s.lowPerf === true,
    rev: s.rev,
    catalog: s.catalog || [],
    order: s.order || [],
    hasCustomOrder: s.hasCustomOrder === true,
    pin: s.pin || [],
    favCount: s.favCount || 0,
    hasFav: s.hasFav === true,
    hide: s.hide || []
  })
}

export function ackMessage(id, snapshot) {
  return JSON.stringify({
    app: APP_ID,
    v: VERSION,
    type: TYPES.ACK,
    id: String(id || ''),
    ok: true,
    rev: snapshot ? snapshot.rev : '',
    state: snapshot || null
  })
}

export function errMessage(id, reason, extra) {
  const out = {
    app: APP_ID,
    v: VERSION,
    type: TYPES.ERR,
    id: String(id || ''),
    reason: String(reason || ERRORS.BAD_REQUEST)
  }
  if (extra && typeof extra.rev === 'string') out.rev = extra.rev
  if (extra && extra.state) out.state = extra.state
  return JSON.stringify(out)
}

export default {
  APP_ID,
  VERSION,
  MAX_FRAME_BYTES,
  TYPES,
  ERRORS,
  hashRev,
  isValidId,
  extractCatalogIds,
  normalizeLayoutMode,
  normalizeHomeStyle,
  isAllowedApplyLayout,
  buildStateSnapshot,
  validateOrder,
  setFingerprint,
  parse,
  stateMessage,
  ackMessage,
  errMessage
}
