/**
 * 信息流通传轻量垫片：完整实现只在应用入口求值一次（feedTransport.js 挂
 * root.__bbFeedApi 与 root.__bbFeedBridge.api；app.ux 另把 root.__bb.feed 兜底）。
 * 各桥接层（stock / fx / hot / rss）import 本垫片注册 spec 与发请求，避免每个
 * 页面 bundle 重复打包 feedTransport 及其 interconnect / pushInbox 依赖。
 *
 * 全局状态仍是 globalThis.__bbFeedBridge（pending/handlers/subs/seenPush/...），
 * 垫片只转发、不持有状态。API 缺席时按安全默认值返回（request/cancel/isBusy
 * false、init 0、lastStatus 0、subscribe 空退订、register/handle 空操作），绝不抛错。
 */
const root =
  typeof globalThis !== 'undefined'
    ? globalThis
    : typeof global !== 'undefined'
      ? global
      : {}

function api() {
  return root.__bbFeedApi ||
    (root.__bbFeedBridge && root.__bbFeedBridge.api) ||
    (root.__bb && root.__bb.feed) ||
    null
}

export default {
  register(kind, spec) {
    const a = api()
    if (a) a.register(kind, spec)
  },
  init() {
    const a = api()
    return a ? a.init() : 0
  },
  handle(raw) {
    const a = api()
    if (a) a.handle(raw)
  },
  request(kind, opts, cb) {
    const a = api()
    return a ? a.request(kind, opts, cb) : false
  },
  cancel(kind) {
    const a = api()
    return a ? a.cancel(kind) : false
  },
  isBusy(kind) {
    const a = api()
    return a ? a.isBusy(kind) : false
  },
  subscribe(fn) {
    const a = api()
    return a ? a.subscribe(fn) : function () {}
  },
  lastStatus() {
    const a = api()
    return a ? a.lastStatus() : 0
  },
  __test: {
    setTimeoutMs(ms) {
      const a = api()
      if (a) a.__test.setTimeoutMs(ms)
    },
    reset() {
      const a = api()
      if (a) a.__test.reset()
    }
  }
}