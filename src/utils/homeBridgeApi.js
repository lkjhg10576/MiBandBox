/**
 * 首页排序同步桥轻量垫片：完整实现在首页（entry page）求值时注册到
 * globalThis.__bbHomeBridgeApi；统一接收页（set/transfer）只 import 本垫片，
 * 避免把 apps / homeTools / homeEvents / homeProtocol 再打包进 transfer.jsc。
 */
const root =
  typeof globalThis !== 'undefined'
    ? globalThis
    : typeof global !== 'undefined'
      ? global
      : {}

function api() {
  return root.__bbHomeBridgeApi || null
}

export default {
  init(opts) {
    const a = api()
    return a ? a.init(opts) : function () {}
  },
  disarm(onSaved, layoutGetter) {
    const a = api()
    if (a) a.disarm(onSaved, layoutGetter)
  }
}
