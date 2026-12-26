/**
 * 信息流本地缓存：股指按分组存 feedStock，汇率存 feedFx。
 *
 * 只缓存「可用数据」（res.ok === true）；失败应答/超时不动缓存 —— 页面超时后
 * 仍能显示上一次成功值与「最后更新 hh:mm」。记录里带：
 *   src / quoteAt / date / fetchedAt / cached（最后一次成功帧是否 TTL 命中）/
 *   savedAt（本机落盘时间，用于无 fetchedAt 时的 HH:mm 兜底）。
 *
 * 容量：条目在写入前就按 feedProtocol 的 MAX_*_ITEMS 截断（≤12），
 * 读取时再用 validateStockRes / validateFxRes 归一化一遍，脏缓存直接丢弃。
 * 每次写入只 set 一次再 flush（110ms 防抖期间不重复全量序列化）。
 */
import g from './g'
import feed from './feedProtocol'

const STOCK_KEY = 'feedStock'
const FX_KEY = 'feedFx'

const CACHE_ID = 'fd-cache'

function kv() {
  return g.kv
}

function copyStore(raw) {
  const out = {}
  if (!raw || typeof raw !== 'object' || Array.isArray(raw)) return out
  const keys = Object.keys(raw)
  for (let i = 0; i < keys.length; i++) {
    const k = keys[i]
    const v = raw[k]
    if (v && typeof v === 'object' && !Array.isArray(v)) out[k] = v
  }
  return out
}

/** 用协议校验器把缓存记录还原成归一化结果（不信任磁盘里的旧字段）。 */
function normalizeStockRecord(raw) {
  if (!raw || typeof raw !== 'object' || Array.isArray(raw) || raw.ok !== true) return null
  const synthetic = {
    app: feed.APP_ID,
    v: feed.VERSION,
    type: feed.TYPES.STOCK_RES,
    id: CACHE_ID,
    ok: true,
    group: raw.group,
    src: raw.src,
    tz: raw.tz,
    quoteAt: raw.quoteAt,
    fetchedAt: raw.fetchedAt,
    cached: raw.cached === true,
    items: raw.items
  }
  const checked = feed.validateStockRes(synthetic)
  if (!checked.ok || !checked.res.ok) return null
  const res = checked.res
  res.savedAt = typeof raw.savedAt === 'number' && raw.savedAt > 0 ? raw.savedAt : 0
  return res
}

function normalizeFxRecord(raw) {
  if (!raw || typeof raw !== 'object' || Array.isArray(raw) || raw.ok !== true) return null
  const synthetic = {
    app: feed.APP_ID,
    v: feed.VERSION,
    type: feed.TYPES.FX_RES,
    id: CACHE_ID,
    ok: true,
    base: raw.base,
    src: raw.src,
    date: raw.date,
    fetchedAt: raw.fetchedAt,
    cached: raw.cached === true,
    items: raw.items
  }
  const checked = feed.validateFxRes(synthetic)
  if (!checked.ok || !checked.res.ok) return null
  const res = checked.res
  res.savedAt = typeof raw.savedAt === 'number' && raw.savedAt > 0 ? raw.savedAt : 0
  return res
}

function stockRecord(res) {
  const out = {
    ok: true,
    group: res.group,
    src: res.src,
    tz: res.tz,
    quoteAt: res.quoteAt,
    fetchedAt: res.fetchedAt,
    cached: res.cached === true,
    items: [],
    savedAt: Date.now()
  }
  const items = Array.isArray(res.items) ? res.items : []
  for (let i = 0; i < items.length && out.items.length < feed.MAX_STOCK_ITEMS; i++) {
    const it = items[i]
    if (!it) continue
    out.items.push({
      code: it.code,
      name: it.name,
      price: it.price,
      pct: it.pct,
      buy: it.buy || '',
      shares: it.shares || '',
      change: it.change || ''
    })
  }
  return out
}

function fxRecord(res) {
  const out = {
    ok: true,
    base: res.base,
    src: res.src,
    date: res.date,
    fetchedAt: res.fetchedAt,
    cached: res.cached === true,
    items: [],
    savedAt: Date.now()
  }
  const items = Array.isArray(res.items) ? res.items : []
  for (let i = 0; i < items.length && out.items.length < feed.MAX_FX_ITEMS; i++) {
    const it = items[i]
    if (!it) continue
    out.items.push({
      code: it.code,
      name: it.name,
      rate: it.rate,
      inv: it.inv,
      u: it.u
    })
  }
  return out
}

/** 读取某分组股指缓存（g.kv 未 init 会先 init 再回调）。 */
function readStock(group, cb) {
  const key = feed.normalizeGroup(group) || feed.DEFAULT_STOCK_GROUP
  const store = kv()
  if (!store) {
    if (cb) cb(null)
    return
  }
  store.init(() => {
    let rec = null
    try {
      const all = store.get(STOCK_KEY, null)
      const raw = all && typeof all === 'object' && !Array.isArray(all) ? all[key] : null
      rec = normalizeStockRecord(raw)
    } catch (e) {
      rec = null
    }
    if (cb) cb(rec)
  })
}

/** 保存一次成功应答/推送；ok=false 或空条目直接返回 false（不清旧缓存）。 */
function saveStock(res) {
  if (!res || res.ok !== true || !Array.isArray(res.items) || !res.items.length) return false
  const group = feed.normalizeGroup(res.group)
  if (!group) return false
  const store = kv()
  if (!store) return false
  const rec = stockRecord(res)
  store.init(() => {
    const all = store.get(STOCK_KEY, null)
    const next = copyStore(all)
    next[group] = rec
    store.set(STOCK_KEY, next)
    store.flush()
  })
  return true
}

/** 读取汇率缓存（单条，含 base）。 */
function readFx(cb) {
  const store = kv()
  if (!store) {
    if (cb) cb(null)
    return
  }
  store.init(() => {
    let rec = null
    try {
      rec = normalizeFxRecord(store.get(FX_KEY, null))
    } catch (e) {
      rec = null
    }
    if (cb) cb(rec)
  })
}

/** 保存一次汇率成功应答/推送。 */
function saveFx(res) {
  if (!res || res.ok !== true || !Array.isArray(res.items) || !res.items.length) return false
  if (!feed.normalizeBase(res.base)) return false
  const store = kv()
  if (!store) return false
  const rec = fxRecord(res)
  store.init(() => {
    store.set(FX_KEY, rec)
    store.flush()
  })
  return true
}

/** 清空信息流缓存（仅单测/诊断用）。 */
function clear() {
  const store = kv()
  if (!store) return
  store.init(() => {
    store.remove(STOCK_KEY)
    store.remove(FX_KEY)
    store.remove('feedHotMeta')
    store.remove('feedRssPrefs')
    store.flush()
  })
}

export default {
  STOCK_KEY,
  FX_KEY,
  readStock,
  saveStock,
  readFx,
  saveFx,
  clear
}
