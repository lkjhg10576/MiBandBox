/**
 * 剪贴板传入接收桥接层：bandbox-clip 协议的唯一入口。
 *
 * 与 noteBridge / qrBridge / otpBridge 同一套分层与全局状态模式：
 *   ① 状态挂在 global.__bbClipBridge，跨 page bundle 共享（去重缓存、认领标记、订阅者）；
 *   ② 不在 app.ux 启动路径加载，由 pages/clipboard 进入时 init() 认领 pushInbox('clip')；
 *   ③ 收到的 clip_push 先按 clipProtocol 校验，再回 clip_ack / clip_err
 *      （同一 id 只回一次；重复 id 只回 ack，不重复入库）；
 *   ④ 历史存 g.kv 键 'clipHistory'（新条在前，最多 10 条，单条 ≤3072 字节）；
 *   ⑤ 一键转存严格复用 docs.js + noteProtocol.deriveTitle 与 habitStore。
 *
 * 回执帧只由 clipProtocol 构造，发送只走 interconnectUtil.send。
 */
import g from './g.js'
import interconnectUtil from './interconnect'
import clipProtocol from './clipProtocol'
import noteProtocol from './noteProtocol'
import docs from './docs'
import habitStore from './habitStore'
import pushInbox from './pushInbox'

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
 * 重名顺延：照 noteBridge.resolveUniqueTitle 的口径，
 * docs.exists('notes', name) 命中就追加 (2)..(99)，截断保持 ≤24 字。
 */
function resolveUniqueTitle(baseTitle, cb) {
  const clean = docs.safeName(baseTitle) || '剪贴板便签'
  docs.exists('notes', clean, (exists) => {
    if (!exists) {
      cb(clean)
      return
    }
    pickNext(2)
  })

  function pickNext(n) {
    if (n > 99) {
      const tail = '-' + Date.now().toString(36).slice(-4)
      const headMax = Math.max(1, noteProtocol.MAX_TITLE_LEN - tail.length)
      const head = docs.safeName(clean.slice(0, headMax)) || '剪贴板便签'
      cb(head + tail)
      return
    }
    const suffix = ' (' + n + ')'
    const headMax = Math.max(1, noteProtocol.MAX_TITLE_LEN - suffix.length)
    const head = docs.safeName(clean.slice(0, headMax)) || '剪贴板便签'
    const cand = head + suffix
    docs.exists('notes', cand, (taken) => {
      if (!taken) cb(cand)
      else pickNext(n + 1)
    })
  }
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

/** 一键存入笔记本：标题 = deriveTitle('', text) → safeName；落盘 `标题\n正文`。 */
function saveToNote(id, cb) {
  g.kv.init(() => {
    const list = rawList()
    const idx = indexOfId(list, id)
    if (idx < 0) {
      if (cb) cb({ ok: false, reason: 'not-found' })
      return
    }
    const entry = list[idx]
    const base = docs.safeName(noteProtocol.deriveTitle('', entry.text)) || '剪贴板便签'
    resolveUniqueTitle(base, (finalName) => {
      docs.save('notes', finalName, finalName + '\n' + entry.text, (ok) => {
        if (!ok) {
          if (cb) cb({ ok: false, reason: 'write-failed' })
          return
        }
        entry.savedNote = finalName
        persist(list)
        notify(entry)
        if (cb) cb({ ok: true, name: finalName })
      })
    })
  })
}

/** 一键加到每日打卡：首行清洗；空名 / 同名 / 12 上限分别给 reason。 */
function saveToHabit(id, cb) {
  g.kv.init(() => {
    const list = rawList()
    const idx = indexOfId(list, id)
    if (idx < 0) {
      if (cb) cb({ ok: false, reason: 'not-found' })
      return
    }
    const entry = list[idx]
    const firstLine = String(entry.text).split('\n')[0]
    const name = habitStore.cleanName(firstLine)
    if (!name) {
      if (cb) cb({ ok: false, reason: 'empty' })
      return
    }
    habitStore.load((habitList) => {
      for (let i = 0; i < habitList.length; i++) {
        if (habitList[i].name === name) {
          if (cb) cb({ ok: false, reason: 'duplicate' })
          return
        }
      }
      habitStore.upsert({ name, target: 1 }, (res) => {
        if (!res.ok) {
          if (cb) cb({ ok: false, reason: res.reason === 'max' ? 'max' : 'failed' })
          return
        }
        entry.savedHabit = true
        persist(list)
        notify(entry)
        if (cb) cb({ ok: true, name })
      })
    })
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
  saveToNote,
  saveToHabit,
  subscribe,
  lastStatus,
  getLastEntry
}
