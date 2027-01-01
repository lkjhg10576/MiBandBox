/**
 * 信息流本地缓存 · 汇率：单条存 feedFx（含 base）。
 *
 * 只缓存「可用数据」（res.ok === true）；失败应答/超时不动缓存 —— 页面超时后
 * 仍能显示上一次成功值与「最后更新 hh:mm」。记录里带：
 *   src / date / fetchedAt / cached（最后一次成功帧是否 TTL 命中）/
 *   savedAt（本机落盘时间，用于无 fetchedAt 时的兜底）。
 *
 * 容量：条目在写入前就按 feedFxProtocol 的 MAX_FX_ITEMS 截断（≤12），
 * 读取时再用 validateFxRes 归一化一遍，脏缓存直接丢弃。
 * 每次写入只 set 一次再 flush（110ms 防抖期间不重复全量序列化）。
 * 股指缓存在 feedStockCache.js，本模块不携带股指代码。
 */
import g from './g'
import feed from './feedFxProtocol.js'

const FX_KEY = 'feedFx'

const CACHE_ID = 'fd-cache'

function kv() {
  return g.kv
}

/** 用协议校验器把缓存记录还原成归一化结果（不信任磁盘里的旧字段）。 */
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

export default {
  FX_KEY,
  readFx,
  saveFx
}