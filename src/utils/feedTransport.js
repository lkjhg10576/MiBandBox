/**
 * 信息流通用传输层（bandbox-feed）：只依赖 ic / pushInboxApi 垫片与 feedBase。
 *
 * 状态挂 globalThis.__bbFeedBridge（跨 bundle 共享）；不在 app.ux 启动路径
 * 加载业务协议。stock/fx、hot、rss 各自通过适配器调用 register() 按需挂载。
 *
 * 完整实现只在应用入口求值一次（app.ux import 本模块）：求值时把 API 挂到
 * root.__bbFeedApi 与 root.__bbFeedBridge.api，各桥接层改经 ./feedTransportShim
 * 轻量垫片转发，避免每个页面 bundle 重复打包本模块。
 */
import interconnectUtil from './ic.js'
import pushInbox from './pushInboxApi.js'
import { REQUEST_TIMEOUT_MS, withinLimit, parse, isValidId, makeId } from './feedBase.js'

const root =
  typeof global !== 'undefined'
    ? global
    : typeof globalThis !== 'undefined'
      ? globalThis
      : {}

const KEY = '__bbFeedBridge'
const SEEN_PUSH_MAX = 32

function makeState() {
  return {
    inited: false,
    pending: {
      stock: null,
      fx: null
    },
    handlers: {},
    subs: [],
    seenPush: [],
    lastPush: null,
    timeoutMs: REQUEST_TIMEOUT_MS
  }
}

if (!root[KEY]) root[KEY] = makeState()
const st = root[KEY]
if (!st.handlers) st.handlers = {}

function ensureInterconnect() {
  if (!interconnectUtil.isReady()) interconnectUtil.init()
}

function clearEntry(entry) {
  if (!entry) return
  if (entry.timer) {
    clearTimeout(entry.timer)
    entry.timer = null
  }
}

function clearAllPending() {
  const keys = Object.keys(st.pending)
  for (let i = 0; i < keys.length; i++) {
    const k = keys[i]
    const entry = st.pending[k]
    if (entry) clearEntry(entry)
    st.pending[k] = null
  }
}

function register(kind, spec) {
  if (!kind || !spec) return
  st.handlers[kind] = spec
  if (!Object.prototype.hasOwnProperty.call(st.pending, kind)) {
    st.pending[kind] = null
  }
}

/** 接受业务短名或协议 type。 */
function kindOf(value) {
  if (!value) return ''
  if (st.handlers[value]) return value
  const keys = Object.keys(st.handlers)
  for (let i = 0; i < keys.length; i++) {
    const k = keys[i]
    const h = st.handlers[k]
    if (h && h.aliases && h.aliases.indexOf(value) >= 0) return k
  }
  return ''
}

function notify(ev) {
  const list = st.subs.slice()
  for (let i = 0; i < list.length; i++) {
    try {
      list[i](ev)
    } catch (e) {}
  }
}

function findSeen(id) {
  for (let i = 0; i < st.seenPush.length; i++) {
    if (st.seenPush[i] === id) return true
  }
  return false
}

function rememberSeen(id) {
  if (!id || findSeen(id)) return
  st.seenPush.push(id)
  while (st.seenPush.length > SEEN_PUSH_MAX) st.seenPush.shift()
}

/** 结束在途请求（只回调一次）。 */
function finish(kind, entry, result) {
  if (!entry || entry.done) return
  entry.done = true
  clearEntry(entry)
  if (st.pending[kind] === entry) st.pending[kind] = null
  if (typeof entry.cb === 'function') {
    try {
      entry.cb(result)
    } catch (e) {}
  }
}

/** 校验并处理 *_push：更新缓存 + 通知页面；不结束任何在途请求。 */
function handlePush(kind, raw, spec) {
  if (!spec || typeof spec.validate !== 'function') return
  const checked = spec.validate(raw)
  if (!checked.ok) return
  const res = checked.res
  if (findSeen(res.id)) return
  rememberSeen(res.id)
  if (typeof spec.onPush === 'function') spec.onPush(res)
  st.lastPush = { kind: kind, res: res, at: Date.now() }
  notify({ kind: kind, res: res, push: true })
}

function handleResFor(slot, raw, parsed, spec) {
  const entry = st.pending[slot]
  if (!entry || entry.id !== parsed.msg.id) return
  const checked = spec.validate(raw)
  if (!checked.ok) {
    finish(slot, entry, {
      ok: false,
      invalid: true,
      requestFailed: true,
      reason: checked.reason
    })
    return
  }
  if (typeof spec.onRes === 'function') spec.onRes(checked.res)
  finish(slot, entry, { ok: true, res: checked.res, requestFailed: false })
}

/** 处理一条 interconnect 文本（pushInbox 认领后直通）。 */
function handle(raw) {
  if (!withinLimit(raw)) return
  const parsed = parse(raw)
  if (!parsed.ok) return
  const type = parsed.msg.type
  const keys = Object.keys(st.handlers)
  for (let i = 0; i < keys.length; i++) {
    const k = keys[i]
    const h = st.handlers[k]
    if (!h) continue
    if (h.pushType && type === h.pushType) {
      handlePush(k, raw, h)
      return
    }
    if (h.resType && type === h.resType) {
      if (typeof h.handleRaw === 'function') {
        h.handleRaw({ kind: k, raw: raw, parsed: parsed, st: st, finish: finish, notify: notify })
      } else {
        handleResFor(k, raw, parsed, h)
      }
      return
    }
  }
}

/**
 * 发一次请求。返回 true = 已发出并进入等待；false = 同 kind 已有在途 / 编码失败 / 未连通。
 */
function request(kind, opts, cb) {
  const k = kindOf(kind)
  if (!k) return false
  const spec = st.handlers[k]
  if (!spec || typeof spec.buildReq !== 'function') return false
  if (st.pending[k]) return false
  const o = opts && typeof opts === 'object' ? opts : {}
  const id = o.id && isValidId(o.id) ? o.id : makeId('fd')
  const frame = spec.buildReq(id, o)
  if (!frame) return false

  const entry = { id: id, kind: k, cb: cb, timer: null, done: false }
  st.pending[k] = entry
  ensureInterconnect()
  let sent = false
  try {
    sent = interconnectUtil.send(
      frame,
      () => {},
      () => {
        finish(k, entry, { ok: false, sendFailed: true, requestFailed: true })
      }
    )
  } catch (e) {
    sent = false
  }
  if (!sent) {
    finish(k, entry, { ok: false, sendFailed: true, requestFailed: true })
    return false
  }
  if (st.pending[k] === entry && !entry.done) {
    entry.timer = setTimeout(() => {
      finish(k, entry, {
        ok: false,
        timeout: true,
        requestFailed: true,
        reason: 'timeout'
      })
    }, st.timeoutMs)
  }
  return true
}

/** 取消某 kind 的在途请求（切分组/离开页面用）；回调收到 canceled=true。 */
function cancel(kind) {
  const k = kindOf(kind)
  if (!k) return false
  const entry = st.pending[k]
  if (!entry) return false
  finish(k, entry, { ok: false, canceled: true, requestFailed: true })
  return true
}

function isBusy(kind) {
  const k = kindOf(kind)
  return k ? !!st.pending[k] : false
}

/** 订阅推送（页面 onShow 挂、onHide/onDestroy 摘）。返回退订函数。 */
function subscribe(fn) {
  if (typeof fn !== 'function') return () => {}
  if (st.subs.indexOf(fn) < 0) st.subs.push(fn)
  return () => {
    const idx = st.subs.indexOf(fn)
    if (idx >= 0) st.subs.splice(idx, 1)
  }
}

/** 认领 pushInbox feed 桶并回放积压；幂等。 */
function init() {
  if (st.inited) return 0
  st.inited = true
  ensureInterconnect()
  return pushInbox.claim('feed', handle, () => {
    clearAllPending()
    st.subs.length = 0
    st.seenPush.length = 0
    st.lastPush = null
    st.inited = false
  })
}

function lastStatus() {
  return pushInbox.latestStatus()
}

const __test = {
  setTimeoutMs(ms) {
    const n = Number(ms)
    if (n > 0) st.timeoutMs = n
  },
  reset() {
    clearAllPending()
    st.subs.length = 0
    st.seenPush.length = 0
    st.lastPush = null
    st.timeoutMs = REQUEST_TIMEOUT_MS
    st.inited = false
  }
}

const api = {
  register,
  init,
  handle,
  request,
  cancel,
  isBusy,
  subscribe,
  lastStatus,
  __test
}

// 注册全局 API：页面 bundle 的桥接层经 ./feedTransportShim 转发到这里；
// 状态对象形状保持 globalThis.__bbFeedBridge（pending/handlers/subs/...）不变。
root.__bbFeedApi = api
st.api = api

export default api
