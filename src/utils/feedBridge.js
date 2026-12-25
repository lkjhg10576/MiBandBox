/**
 * stock / fx 桥接适配器：注册到 feedTransport（零 hot / rss 依赖）。
 */
import transport from './feedTransport.js'
import feed from './feedProtocol.js'
import feedCache from './feedCache.js'

transport.register('stock', {
  aliases: ['stock_req'],
  pushType: feed.TYPES.STOCK_PUSH,
  resType: feed.TYPES.STOCK_RES,
  validate: feed.validateStockRes,
  onPush: (res) => { if (res.ok) feedCache.saveStock(res) },
  onRes: (res) => { if (res.ok) feedCache.saveStock(res) },
  buildReq: (id, o) => feed.stockReqMessage({ id: id, group: o.group, force: o.force === undefined ? 1 : o.force })
})

transport.register('fx', {
  aliases: ['fx_req'],
  pushType: feed.TYPES.FX_PUSH,
  resType: feed.TYPES.FX_RES,
  validate: feed.validateFxRes,
  onPush: (res) => { if (res.ok) feedCache.saveFx(res) },
  onRes: (res) => { if (res.ok) feedCache.saveFx(res) },
  buildReq: (id, o) => feed.fxReqMessage({ id: id, base: o.base, force: o.force === undefined ? 1 : o.force })
})

export default transport
