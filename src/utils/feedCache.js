/**
 * 信息流本地缓存联合视图：股指（feedStockCache）+ 汇率（feedFxCache）的
 * 再导出合集，保持旧 `import feedCache from './feedCache'` 调用点的导出面不变
 * （单测与诊断仍用本联合视图；页面一律改用窄模块）。
 *
 * clear() 一次性清掉信息流全部缓存键（含 hot / rss 的 KV 键），供单测/诊断用。
 */
import g from './g'
import stockCache from './feedStockCache.js'
import fxCache from './feedFxCache.js'

export const STOCK_KEY = stockCache.STOCK_KEY
export const FX_KEY = fxCache.FX_KEY
export const readStock = stockCache.readStock
export const saveStock = stockCache.saveStock
export const readFx = fxCache.readFx
export const saveFx = fxCache.saveFx

/** 清空信息流缓存（仅单测/诊断用）。 */
function clear() {
  const store = g.kv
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