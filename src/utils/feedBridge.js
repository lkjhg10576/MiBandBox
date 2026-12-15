/**
 * 信息流桥接层：bandbox-feed 的唯一入口。
 *
 * 状态挂 globalThis.__bbFeedBridge（跨 bundle 共享）；不在 app.ux 启动路径加载，
 * 由 pages/stock、pages/exchange 首次 onShow 调 init() 认领 pushInbox('feed')。
 *
 * 语义（PROTOCOL_CONTRACT.md J.7/J.8）：
 *   - request(kind, opts, cb)：发 *_req，装 REQUEST_TIMEOUT_MS=8000 定时器；
 *     同 kind 只允许一个在途请求，重复调用返回 false（不叠加发送）。
 *   - 应答只按「同 id」派发；*_push 不按 id 配对、不作为在途请求完成信号，
 *     只更新缓存并通知订阅者（页面可见时刷新界面）。
 *   - 8 秒超时 / 发送失败 / 帧非法 → finish(requestFailed=true)，页面保留缓存并标 stale。
 *   - 页面未开时 pushInbox 先缓冲；进页 claim 回放后照样落缓存。
 */
import interconnectUtil from './interconnect'
import pushInbox from './pushInbox'
import feed from './feedProtocol'
import feedCache from './feedCache'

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
    pending: { stock: null, fx: null },
    subs: [],
    seenPush: [],
    lastPush: null,
    timeoutMs: feed.REQUEST_TIMEOUT_MS
  }
}

if (!root[KEY]) root[KEY] = makeState()
const st = root[KEY]

function ensureInterconnect() {
  if (!interconnectUtil.isReady()) interconnectUtil.init()
}

/** 接受 'stock' / 'fx' 或协议 type（'stock_req' / 'fx_req'）。 */
function kindOf(value) {
  if (value === 'stock' || value === 'stock_req') return 'stock'
  if (value === 'fx' || value === 'fx_req') return 'fx'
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

function clearEntry(entry) {
  if (!entry) return
  if (entry.timer) {
    clearTimeout(entry.timer)
    entry.timer = null
  }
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
function handlePush(kind, raw) {
  const checked = kind === 'stock' ? feed.validateStockRes(raw) : feed.validateFxRes(raw)
  if (!checked.ok) return
  const res = checked.res
  if (findSeen(res.id)) return
  rememberSeen(res.id)
  if (res.ok) {
    if (kind === 'stock') feedCache.saveStock(res)
    else feedCache.saveFx(res)
  }
  st.lastPush = { kind: kind, res: res, at: Date.now() }
  notify({ kind: kind, res: res, push: true })
}

/** 处理一条 interconnect 文本（pushInbox 认领后直通）。 */
function handle(raw) {
  if (!feed.withinLimit(raw)) return
  const parsed = feed.parse(raw)
  if (!parsed.ok) return
  const type = parsed.msg.type
  const kind = feed.typeKind(type)
  if (kind !== 'stock' && kind !== 'fx') return

  if (type === feed.TYPES.STOCK_PUSH || type === feed.TYPES.FX_PUSH) {
    handlePush(kind, raw)
    return
  }
  const isRes = kind === 'stock'
    ? type === feed.TYPES.STOCK_RES
    : type === feed.TYPES.FX_RES
  if (!isRes) return

  const entry = st.pending[kind]
  if (!entry || entry.id !== parsed.msg.id) return
  const checked = kind === 'stock' ? feed.validateStockRes(raw) : feed.validateFxRes(raw)
  if (!checked.ok) {
    finish(kind, entry, {
      ok: false,
      invalid: true,
      requestFailed: true,
      reason: checked.reason
    })
    return
  }
  if (checked.res.ok) {
    if (kind === 'stock') feedCache.saveStock(checked.res)
    else feedCache.saveFx(checked.res)
  }
  finish(kind, entry, { ok: true, res: checked.res, requestFailed: false })
}

/**
 * 发一次请求。opts: { group, base, force }（force 缺省 1）。
 * 返回 true = 已发出并进入等待；false = 同 kind 已有在途 / 编码失败 / 未连通。
 */
function request(kind, opts, cb) {
  const k = kindOf(kind)
  if (!k) return false
  if (st.pending[k]) return false
  const o = opts && typeof opts === 'object' ? opts : {}
  const id = feed.makeId('fd')
  const frame = k === 'stock'
    ? feed.stockReqMessage({ id: id, group: o.group, force: o.force === undefined ? 1 : o.force })
    : feed.fxReqMessage({ id: id, base: o.base, force: o.force === undefined ? 1 : o.force })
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
  // send 的 fail 回调可能同步触发并已结束 entry；只给仍在途的装定时器。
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
    const stockEntry = st.pending.stock
    const fxEntry = st.pending.fx
    if (stockEntry) clearEntry(stockEntry)
    if (fxEntry) clearEntry(fxEntry)
    st.pending.stock = st.pending.fx = null
    st.subs.length = 0
    st.seenPush.length = 0
    st.lastPush = null
    st.inited = false
  })
}

function lastStatus() {
  return pushInbox.latestStatus()
}

/** 单测钩子：缩短超时 / 清空在途与订阅（不影响线上默认 8000ms）。 */
const __test = {
  setTimeoutMs(ms) {
    const n = Number(ms)
    if (n > 0) st.timeoutMs = n
  },
  reset() {
    const stockEntry = st.pending.stock
    const fxEntry = st.pending.fx
    if (stockEntry) clearEntry(stockEntry)
    if (fxEntry) clearEntry(fxEntry)
    st.pending.stock = st.pending.fx = null
    st.subs.length = 0
    st.seenPush.length = 0
    st.lastPush = null
    st.timeoutMs = feed.REQUEST_TIMEOUT_MS
    st.inited = false
  }
}

export default {
  init,
  handle,
  request,
  cancel,
  isBusy,
  subscribe,
  lastStatus,
  __test
}