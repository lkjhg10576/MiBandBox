/**
 * 汇率桥接适配器：只向信息流通传注册 fx 槽位（零股指持仓 / hot / rss 依赖）。
 * 传输经 ./feedTransportShim 转发到应用入口注册的完整实现；状态全局唯一
 * （globalThis.__bbFeedBridge）。
 */
import transport from './feedTransportShim.js'
import feed from './feedFxProtocol.js'
import feedCache from './feedFxCache.js'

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