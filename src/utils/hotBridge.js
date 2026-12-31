/**
 * 热搜榜桥接适配器：按需向 feedTransport 注册 hot 槽位（零 stock/fx / rss 依赖）。
 * 传输经 ./feedTransportShim 转发到应用入口注册的完整实现。
 */
import transport from './feedTransportShim.js'
import hot from './hotProtocol.js'
import hotCache from './hotCache.js'

transport.register('hot', {
  aliases: ['hot_req'],
  pushType: hot.TYPES.HOT_PUSH,
  resType: hot.TYPES.HOT_RES,
  validate: hot.validateHotRes,
  onPush: (res) => { hotCache.saveHot(res) },
  onRes: (res) => { hotCache.saveHot(res) },
  buildReq: (id, o) => hot.hotReqMessage({
    id: id,
    platform: o.platform,
    force: o.force === undefined ? 1 : o.force
  })
})

export default transport
