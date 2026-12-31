/**
 * 推送收件箱轻量垫片：完整实现只在应用入口求值一次（pushInbox.js 挂
 * root.__bbPushInboxApi；app.ux 另把同一 API 挂到 root.__bb.pushInbox 兜底）。
 * 桥接层 / 传输层 import 本垫片转发，不再各自打包 pushInbox + 其 interconnect 依赖。
 *
 * 垫片零依赖、不 import @system.*：API 缺席时按安全默认值返回
 * （claim/pendingCount 0、latestStatus 0、init/dispose 空操作），绝不抛错。
 */
const root =
  typeof globalThis !== 'undefined'
    ? globalThis
    : typeof global !== 'undefined'
      ? global
      : {}

function api() {
  return root.__bbPushInboxApi || (root.__bb && root.__bb.pushInbox) || null
}

export default {
  init() {
    const a = api()
    if (a) a.init()
  },
  dispose() {
    const a = api()
    if (a) a.dispose()
  },
  claim(key, handler, release) {
    const a = api()
    return a ? a.claim(key, handler, release) : 0
  },
  latestStatus() {
    const a = api()
    return a ? a.latestStatus() : 0
  },
  pendingCount(key) {
    const a = api()
    return a ? a.pendingCount(key) : 0
  }
}