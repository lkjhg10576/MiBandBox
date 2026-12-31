/**
 * 剪贴板传入接收桥接层：bandbox-clip 协议的唯一入口。
 *
 * 与 noteBridge / qrBridge / otpBridge 同一套分层与全局状态模式：
 *   ① 状态挂在 global.__bbClipBridge，跨 page bundle 共享（去重缓存、认领标记、订阅者）；
 *   ② 不在 app.ux 启动路径加载，由 pages/clipboard 进入时 init() 认领 pushInbox('clip')；
 *   ③ 收到的 clip_push 先按 clipProtocol 校验，再回 clip_ack / clip_err
 *      （同一 id 只回一次；重复 id 只回 ack，不重复入库）；
 *   ④ 历史存 g.kv 键 'clipHistory'（新条在前，最多 10 条，单条 ≤3072 字节）。
 *
 * 本模块只负责接收 / 列表 / 删除（列表页 bundle 不因此拉进 docs、noteProtocol、
 * habitStore）；「一键存入笔记本 / 每日打卡」的转存实现在 clipActions.js，
 * 通过 get / updateEntry 读写本模块的历史。
 *
 * 回执帧只由 clipProtocol 构造，发送只走 interconnectUtil.send。
 */
import g from './g.js'
import interconnectUtil from './ic'
import clipProtocol from './clipProtocol'
import pushInbox from './pushInboxApi'

const root =
  typeof global !== 'undefined'
    ? global
    : typeof globalThis !== 'undefined'
      ? globalThis
      : {}

const KEY = '__bbClipBridge'
const HISTORY_KEY = 'clipHistory'
const SEEN_MAX = 64

if (!root[KEY]) {
  root[KEY] = {
    inited: false,
    seen: [],
    subs: [],
    lastEntry: null
  }
}

const st = root[KEY]

function send(json) {
  if (!interconnectUtil.isReady()) interconnectUtil.init()
  if (!interconnectUtil.isReady()) return
  interconnectUtil.send(json, () => {}, () => {})
}

function findSeen(id) {
  if (!id) return null
  for (let i = 0; i < st.seen.length; i++) {
    if (st.seen[i] === id) return st.seen[i]
  }
  return null
}

function rememberSeen(id) {
  if (!id || findSeen(id)) return
  st.seen.push(id)
  if (st.seen.length > SEEN_MAX) st.seen.shift()
}

function notify(entry) {
  const list = st.subs.slice()
  for (let i = 0; i < list.length; i++) {
    try {
      list[i](entry)
    } catch (e) {}
  }
}

/** 归一化一条历史记录：脏数据丢弃；text 统一换行并强制 ≤3072 字节。 */
function normalizeEntry(raw) {
  if (!raw || typeof raw !== 'object' || Array.isArray(raw)) return null
  const id = typeof raw.id === 'string' && raw.id ? raw.id : ''
  const text = typeof raw.text === 'string' ? clipProtocol.normalizeText(raw.text) : ''
  if (!id || !text) return null
  if (clipProtocol.byteLength(text) > clipProtocol.MAX_BYTES) return null
  return {
    id,
    text,
    ts: typeof raw.ts === 'number' ? raw.ts : Date.now(),
    savedNote: typeof raw.savedNote === 'string' ? raw.savedNote : '',
    savedHabit: !!raw.savedHabit
  }
}

/** 读历史（调用前需 g.kv 已 init）。 */
function rawList() {
  const arr = g.kv.get(HISTORY_KEY, [])
  if (!Array.isArray(arr)) return []
  const out = []
  for (let i = 0; i < arr.length; i++) {
    const e = normalizeEntry(arr[i])
    if (e) out.push(e)
  }
  return out
}

function indexOfId(list, id) {
  if (!id) return -1
  for (let i = 0; i < list.length; i++) {
    if (list[i].id === id) return i
  }
  return -1
}

/** 落盘历史：裁到 HISTORY_MAX 条 + flush。 */
function persist(list) {
  const trimmed = clipProtocol.trimHistory(list)
  g.kv.set(HISTORY_KEY, trimmed)
  g.kv.flush()
  return trimmed
}

/**
 * 处理一条原始 interconnect 文本。
 * parse 层的 bad-app / version / bad-type 不写 clip_err（协议约定）；
 * 只有通过 parse 的 clip_push 才校验并回执。
 */
function handle(raw) {
  const parsed = clipProtocol.parse(raw)
  if (!parsed.ok) return
  const m = parsed.msg
  if (m.type !== clipProtocol.TYPES.PUSH) return

  const id = typeof m.id === 'string' ? m.id : ''
  if (!id) {
    send(clipProtocol.errMessage('', clipProtocol.REASONS.BAD_JSON))
    return
  }
  // 重复 id（含手机侧重发）只回 ack，不再校验/入库，保证同一 id 只回一次
  if (findSeen(id)) {
    send(clipProtocol.ackMessage(id))
    return
  }
  const checked = clipProtocol.validateText(m.text)
  if (!checked.ok) {
    send(clipProtocol.errMessage(id, checked.reason))
    return
  }
  rememberSeen(id)

  g.kv.init(() => {
    const list = rawList()
    const entry = {
      id,
      text: checked.text,
      ts: typeof m.ts === 'number' ? m.ts : Date.now(),
      savedNote: '',
      savedHabit: false
    }
    list.unshift(entry)
    st.lastEntry = entry
    persist(list)
    send(clipProtocol.ackMessage(id))
    notify(entry)
  })
}

function init() {
  if (st.inited) return
  st.inited = true
  pushInbox.claim('clip', handle, () => {
    st.seen.length = st.subs.length = 0
    st.lastEntry = null
    st.inited = false
  })
}

function list(cb) {
  g.kv.init(() => {
    const arr = rawList()
    if (cb) cb(arr)
  })
}

function get(id, cb) {
  list((arr) => {
    const idx = indexOfId(arr, id)
    if (cb) cb(idx >= 0 ? arr[idx] : null)
  })
}

function remove(id, cb) {
  g.kv.init(() => {
    const list = rawList()
    const next = []
    let found = false
    for (let i = 0; i < list.length; i++) {
      if (list[i].id === id) found = true
      else next.push(list[i])
    }
    if (found) {
      persist(next)
      notify(null)
    }
    if (cb) cb({ ok: found })
  })
}

/**
 * 更新某条历史的标记字段并落盘 + 通知订阅者（clipActions 转存成功后回写用）。
 * 重读历史再按 id 定位：转存是异步的，期间列表可能有新条目进来。
 */
function updateEntry(id, patch, cb) {
  g.kv.init(() => {
    const list = rawList()
    const idx = indexOfId(list, id)
    if (idx < 0) {
      if (cb) cb({ ok: false, reason: 'not-found' })
      return
    }
    const entry = list[idx]
    if (patch && typeof patch === 'object') {
      const keys = Object.keys(patch)
      for (let i = 0; i < keys.length; i++) entry[keys[i]] = patch[keys[i]]
    }
    persist(list)
    notify(entry)
    if (cb) cb({ ok: true, entry })
  })
}

function subscribe(fn) {
  if (typeof fn !== 'function') return () => {}
  if (st.subs.indexOf(fn) < 0) st.subs.push(fn)
  return () => {
    const idx = st.subs.indexOf(fn)
    if (idx >= 0) st.subs.splice(idx, 1)
  }
}

/** 最近一次连接状态（0 未知 / 1 已连通 / 2 已断开），供列表页状态行。 */
function lastStatus() {
  return pushInbox.latestStatus()
}

function getLastEntry() {
  return st.lastEntry
}

export default {
  init,
  handle,
  list,
  get,
  remove,
  updateEntry,
  subscribe,
  lastStatus,
  getLastEntry
}
