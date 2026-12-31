/**
 * 股指桥接适配器：只向信息流通传注册 stock 槽位（零 fx / hot / rss 依赖）。
 * 传输经 ./feedTransportShim 转发到应用入口注册的完整实现；状态全局唯一
 * （globalThis.__bbFeedBridge）。
 */
import transport from './feedTransportShim.js'
import feed from './feedStockProtocol.js'
import feedCache from './feedStockCache.js'

transport.register('stock', {
  aliases: ['stock_req'],
  pushType: feed.TYPES.STOCK_PUSH,
  resType: feed.TYPES.STOCK_RES,
  validate: feed.validateStockRes,
  onPush: (res) => { if (res.ok) feedCache.saveStock(res) },
  onRes: (res) => { if (res.ok) feedCache.saveStock(res) },
  buildReq: (id, o) => feed.stockReqMessage({ id: id, group: o.group, force: o.force === undefined ? 1 : o.force })
})

export default transport