/**
 * 导航状态存储：纯内存的虚拟帧栈 + 状态胶囊，服务于 MAX_STACK 溢出的 freeze/thaw 路径。
 *
 * 历史版本还有「双槽会话日志 + 崩溃续页」（冷启动恢复到最后页面），2026-11-28 整体移除：
 * 手环上正常退出（表冠/划掉后台）经常不触发 onHide、或进程在异步落盘前被杀，
 * 「已进后台」标记赢不了系统杀进程 → 正常退出被误判成崩溃，重开直接跳回最后页面，
 * 误报远多于真崩溃；且自动续页与「重开恒回首页」的直觉相悖（用户反馈）。
 * 勿再引入基于磁盘日志的续页。胶囊同理只留 RAM 热环：进程死后虚拟帧栈即重置，
 * ROM 胶囊没有任何读者，只制造写放大。
 *
 * 所有状态挂 global（页面 bundle 独立，模块级变量不跨 bundle 共享）。
 */

const globalRoot =
  typeof globalThis !== 'undefined'
    ? globalThis
    : typeof global !== 'undefined'
      ? global
      : {}

const MAX_FRAMES = 8
const CAP_LIMIT = 4096

const store = globalRoot.__bbNavStore || {
  frames: [],
  capsules: {},
  seq: 1,
  pending: null,
  pendingTimer: null
}

globalRoot.__bbNavStore = store

function cloneParams(params) {
  const out = {}
  if (!params || typeof params !== 'object') return out
  for (const k in params) {
    const v = params[k]
    if (v === undefined || typeof v === 'function') continue
    out[k] = typeof v === 'object' ? String(v) : v
  }
  return out
}

function ensureHome() {
  if (!store.frames.length) {
    store.frames.push({ id: 'f0', route: '/pages/home', params: {}, frozen: false })
  }
}

function trim() {
  while (store.frames.length > MAX_FRAMES) {
    const idx = store.frames.length > 1 ? 1 : 0
    const f = store.frames.splice(idx, 1)[0]
    if (f && f.id) dropCapsule(f.id)
  }
}

function pushFrame(route, params, frozen) {
  ensureHome()
  store.frames.push({
    id: 'f' + store.seq++,
    route: route || '',
    params: cloneParams(params),
    frozen: !!frozen
  })
  trim()
}

function replaceFrame(route, params) {
  ensureHome()
  const old = store.frames[store.frames.length - 1]
  if (old && old.id) dropCapsule(old.id)
  store.frames[store.frames.length - 1] = {
    id: 'f' + store.seq++,
    route: route || '',
    params: cloneParams(params),
    frozen: false
  }
}

function normRoute(route) {
  let s = String(route || '').trim()
  if (!s) return ''
  if (s.charAt(0) !== '/') s = '/' + s
  if (s.length > 1 && s.charAt(s.length - 1) === '/') s = s.slice(0, -1)
  return s
}

function findBelowIndex(route, opts) {
  ensureHome()
  const target = normRoute(route)
  if (!target) return -1
  const skipFrozen = !!(opts && opts.skipFrozen)
  for (let i = store.frames.length - 2; i >= 0; i--) {
    const f = store.frames[i]
    if (!f || normRoute(f.route) !== target) continue
    if (skipFrozen && f.frozen) continue
    return i
  }
  return -1
}

function findBelow(route, opts) {
  const idx = findBelowIndex(route, opts)
  return idx >= 0 ? store.frames[idx] : null
}

function popTo(route, opts) {
  const idx = findBelowIndex(route, opts)
  if (idx < 0) return null
  while (store.frames.length - 1 > idx) {
    const old = store.frames.pop()
    if (old && old.id) dropCapsule(old.id)
  }
  return store.frames[idx] || null
}

function popFrame() {
  ensureHome()
  if (store.frames.length <= 1) return store.frames[0] || null
  const old = store.frames.pop()
  if (old && old.id) dropCapsule(old.id)
  return store.frames[store.frames.length - 1] || null
}

function current() {
  ensureHome()
  return store.frames[store.frames.length - 1]
}

function previous() {
  ensureHome()
  return store.frames.length > 1 ? store.frames[store.frames.length - 2] : null
}

function freezeCurrent(state) {
  ensureHome()
  const f = store.frames[store.frames.length - 1]
  if (!f) return null
  f.frozen = true
  let out = null
  try {
    const text = JSON.stringify(state || null)
    // 快照可能含响应式数组、对象。只存纯数据，避免通过代理反向持有整页。
    if (text && text.length <= CAP_LIMIT) out = JSON.parse(text)
  } catch (e) {
    out = null
  }
  store.capsules[f.id] = { id: f.id, route: f.route, params: f.params, state: out }
  return f
}

function thaw(frame) {
  if (!frame) return
  frame.frozen = false
  if (frame.id) dropCapsule(frame.id)
}

function setPending(frame) {
  if (!frame) return
  const cap = store.capsules[frame.id] || null
  store.pending = {
    id: frame.id,
    route: frame.route,
    state: cap && cap.state !== undefined ? cap.state : null
  }
  if (store.pendingTimer != null) clearTimeout(store.pendingTimer)
  store.pendingTimer = setTimeout(() => {
    store.pending = null
    store.pendingTimer = null
  }, 4000)
}

function takePending(route) {
  const p = store.pending
  if (!p) return null
  if (route && p.route && route !== p.route) return null
  store.pending = null
  if (store.pendingTimer != null) clearTimeout(store.pendingTimer)
  store.pendingTimer = null
  return p.state
}

function dispose() {
  store.frames.length = 0
  store.capsules = {}
  store.pending = null
  if (store.pendingTimer != null) clearTimeout(store.pendingTimer)
  store.pendingTimer = null
}

function reset(route) {
  dispose()
  store.frames.push({ id: 'f' + store.seq++, route: route || '/pages/home', params: {}, frozen: false })
}

function reconcile(route) {
  if (!route) return
  ensureHome()
  let top = current()
  if (top && top.route === route) {
    if (top.frozen) {
      top.frozen = false
      if (top.id) dropCapsule(top.id)
    }
    return
  }
  let guard = MAX_FRAMES + 2
  while (guard-- > 0) {
    top = current()
    if (!top || top.route === route) break
    popFrame()
  }
  if (route === '/pages/home') {
    const old = store.frames
    store.frames = [{ id: 'f' + store.seq++, route: '/pages/home', params: {}, frozen: false }]
    for (let i = 0; i < old.length; i++) {
      if (old[i] && old[i].id) dropCapsule(old[i].id)
    }
  }
}

function dropCapsule(id) {
  if (!id) return
  delete store.capsules[id]
}

// 导航事务快照：原生 push/replace/back 失败（throw 或回调 fail）时整体回滚，
// 避免虚拟帧栈/胶囊先于原生栈变化导致页面与导航状态不一致。
// 改为有界结构拷贝：帧数组 ≤ MAX_FRAMES 且每帧仅 id/route/params/frozen，参数已标量化；
// 胶囊状态在 freezeCurrent 时已是纯 JSON 数据，深浅拷贝即可与页面对象分离，
// 不再每次导航都做整份 JSON.stringify/parse（P5：减少导航热路径分配与 GC 抖动）。
function cloneFrame(f) {
  if (!f || typeof f !== 'object') return null
  const params = {}
  if (f.params && typeof f.params === 'object') {
    for (const k in f.params) {
      const v = f.params[k]
      params[k] = v
    }
  }
  return {
    id: f.id,
    route: f.route,
    params: params,
    frozen: !!f.frozen
  }
}

function cloneState(state) {
  if (state === null || state === undefined) return null
  if (typeof state !== 'object') return state
  if (Array.isArray(state)) {
    const out = []
    for (let i = 0; i < state.length; i++) out.push(cloneState(state[i]))
    return out
  }
  const out = {}
  for (const k in state) {
    if (Object.prototype.hasOwnProperty.call(state, k)) out[k] = cloneState(state[k])
  }
  return out
}

function backup() {
  try {
    const frames = []
    for (let i = 0; i < store.frames.length; i++) {
      const f = cloneFrame(store.frames[i])
      if (f) frames.push(f)
    }
    const capsules = {}
    const ids = Object.keys(store.capsules || {})
    for (let i = 0; i < ids.length; i++) {
      const c = store.capsules[ids[i]]
      if (!c) continue
      capsules[ids[i]] = {
        id: c.id,
        route: c.route,
        params: cloneFrame({ params: c.params }).params,
        state: cloneState(c.state)
      }
    }
    return { frames: frames, capsules: capsules, seq: store.seq }
  } catch (e) {
    return null
  }
}

function restore(snap) {
  if (!snap || typeof snap !== 'object') return
  const frames = []
  if (Array.isArray(snap.frames)) {
    for (let i = 0; i < snap.frames.length; i++) {
      const f = cloneFrame(snap.frames[i])
      if (f) frames.push(f)
    }
  }
  const capsules = {}
  if (snap.capsules && typeof snap.capsules === 'object') {
    const ids = Object.keys(snap.capsules)
    for (let i = 0; i < ids.length; i++) {
      const c = snap.capsules[ids[i]]
      if (!c) continue
      capsules[ids[i]] = {
        id: c.id,
        route: c.route,
        params: cloneFrame({ params: c.params }).params,
        state: cloneState(c.state)
      }
    }
  }
  store.frames = frames
  store.capsules = capsules
  store.seq = typeof snap.seq === 'number' ? snap.seq : 1
  // 回滚后 pending 不再是「已发出」状态：清掉并撤销定时器，交给页面 onShow 重新取。
  store.pending = null
  if (store.pendingTimer != null) {
    clearTimeout(store.pendingTimer)
    store.pendingTimer = null
  }
}

export default {
  ensureHome,
  pushFrame,
  replaceFrame,
  popFrame,
  findBelow,
  popTo,
  current,
  previous,
  freezeCurrent,
  thaw,
  setPending,
  takePending,
  dispose,
  reset,
  reconcile,
  backup,
  restore
}
