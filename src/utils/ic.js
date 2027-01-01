/**
 * 互传通道轻量垫片：完整实现只在应用入口求值一次（interconnect.js 挂
 * root.__bbICApi；app.ux 另把同一 API 挂到 root.__bb.ic 兜底）。页面 bundle
 * import 本垫片转发，不再各自打包 interconnectCore + @system.interconnect。
 *
 * 垫片本身零依赖、不 import @system.*：API 缺席时按安全默认值返回
 * （onMessage/onStatus 给空退订、isReady false、getLinkState 0、
 * getLastMessage null、send false、其余 void），绝不抛错。
 */
const root =
  typeof globalThis !== 'undefined'
    ? globalThis
    : typeof global !== 'undefined'
      ? global
      : {}

function api() {
  return root.__bbICApi || (root.__bb && root.__bb.ic) || null
}

function noopUnsubscribe() {}

export default {
  start() {
    const a = api()
    return a ? a.start() : null
  },
  dispose() {
    const a = api()
    if (a) a.dispose()
  },
  init() {
    const a = api()
    return a ? a.init() : null
  },
  onMessage(cb) {
    const a = api()
    return a ? a.onMessage(cb) : noopUnsubscribe
  },
  off(cb) {
    const a = api()
    if (a) a.off(cb)
  },
  send(data, success, fail) {
    const a = api()
    return a ? a.send(data, success, fail) : false
  },
  readyState(cb) {
    const a = api()
    if (a) a.readyState(cb)
    else if (cb) cb(0)
  },
  diagnosis(timeout, cb) {
    const a = api()
    if (a) a.diagnosis(timeout, cb)
    else if (cb) cb(1000, 'not initialized')
  },
  onStatus(cb) {
    const a = api()
    return a ? a.onStatus(cb) : noopUnsubscribe
  },
  getLinkState() {
    const a = api()
    return a ? a.getLinkState() : 0
  },
  getLastMessage() {
    const a = api()
    return a ? a.getLastMessage() : null
  },
  clearLastMessage() {
    const a = api()
    if (a) a.clearLastMessage()
  },
  isReady() {
    const a = api()
    return a ? a.isReady() : false
  }
}