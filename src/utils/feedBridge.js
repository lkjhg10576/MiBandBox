/**
 * stock / fx 桥接联合视图：同时挂载股指与汇率两个槽位（供单测与双页共用的
 * 旧调用点）。页面一律改用窄模块（feedStockBridge / feedFxBridge），避免
 * 单页携带另一侧协议 / 视图 / 缓存代码。
 *
 * 传输经 ./feedTransportShim 转发到应用入口注册的完整实现；默认导出与旧
 * feedBridge 一致（register/init/request/cancel/isBusy/subscribe/__test...）。
 */
import './feedStockBridge.js'
import './feedFxBridge.js'
import transport from './feedTransportShim.js'

export default transport