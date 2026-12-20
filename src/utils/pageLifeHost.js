/**
 * 页面小睡（Nap）：离场前卸下当前页的已渲染 UI 树，返回时重建。
 *
 * Vela 的页面栈会保留每一个被覆盖页面的原生 UI 子树（节点、图片、组件实例），
 * 这是页面栈占 RAM 的主要部分。根节点内部的 .napWrap 绑定 if="{{ awake }}" 后，
 * 把 awake 置 false 会销毁整棵子树，但 ViewModel（data/private、定时器句柄、
 * 表单草稿）仍留在内存里；重新显示时置 true 即可重建，不必重建页面 bundle。
 *
 * 约定：
 *   - 页面用 life({...}) 包装导出，自动注入 awake 字段并接管 onShow/onDestroy；
 *   - router.push 在原生 push 前调用 preNap(len)（此时页面仍可见，awake 更新会生效；
 *     栈深 <3 不睡——首页与一级页保持 UI 树，返回免整树重建，真机不再黑屏一瞬）；
 *   - router.js 每次导航后调用 rebalance()，back() 前调用 markBack()；
 *   - App 退后台/息屏不走 preNap，当前页 UI 保持。
 *
 * app.jsc 经 router 引入本模块，所有页面只通过 pageLife.js 调用这一份实现。
 * 全局只登记当前可见页，onHide 就摘掉引用，草稿与 UI 仍由原生页面栈管理。
 */
const globalRoot =
  typeof globalThis !== 'undefined'
    ? globalThis
    : typeof global !== 'undefined'
      ? global
      : {}

const store = globalRoot.__bbPageLife || {
  stack: [],
  lastBackAt: 0
}
globalRoot.__bbPageLife = store

// Vela 在旧页 onHide 后、新页 onShow 前仍可能派发旧控件的第二次点击。
// 只保留时间戳，不跨页持有 VM。跳转被静默丢弃时允许与小睡兜底同时重试。
const NAV_TIMEOUT = 1500
let navigatingAt = null

function beginNavigation() {
  const now = Date.now()
  if (navigatingAt != null && now >= navigatingAt && now - navigatingAt < NAV_TIMEOUT) return false
  const entry = store.stack[0]
  // 原生 push 未切页时，重试前先移除未实际打开的虚拟帧。
  if (navigatingAt != null && entry && globalRoot.__bbNav) globalRoot.__bbNav.reconcile(entry.route)
  navigatingAt = entry ? now : null
  return true
}

function endNavigation() {
  navigatingAt = null
}

function enabled() {
  try {
    const bb = globalRoot.__bb
    if (bb && bb.kv && typeof bb.kv.get === 'function') {
      const v = bb.kv.get('memNap', 1)
      return v !== 0 && v !== false && v !== '0'
    }
  } catch (e) {}
  return true
}

function wake(page) {
  if (!page || page.awake === true) return
  try {
    page.awake = true
  } catch (e) {}
}

function sleep(page) {
  if (!page || page.awake === false) return
  try {
    page.awake = false
  } catch (e) {}
}

function rebalance() {
  const e = store.stack.length ? store.stack[store.stack.length - 1] : null
  if (!e) return
  if (!enabled()) {
    wake(e.page)
    return
  }
  if (e.preNapped) sleep(e.page)
  else wake(e.page)
}

function routeOf(page) {
  try {
    if (page && page.$page && page.$page.path) return String(page.$page.path)
  } catch (e) {}
  return ''
}

function paramsOf(page) {
  const out = {}
  const keys = (page && page.__bbParamKeys) || []
  for (let i = 0; i < keys.length; i++) {
    const k = keys[i]
    const v = page[k]
    if (v === undefined || typeof v === 'function') continue
    out[k] = v
  }
  return out
}

function restore(page, state) {
  if (!page || !state || typeof state !== 'object') return
  try {
    if (typeof page.restore === 'function') {
      page.restore(state)
      return
    }
  } catch (e) {}
  const keys = Object.keys(state)
  for (let i = 0; i < keys.length; i++) {
    const k = keys[i]
    if (k === 'awake' || k.charAt(0) === '_' || /timer/i.test(k)) continue
    try {
      if (page[k] !== undefined) page[k] = state[k]
    } catch (e) {}
  }
}

function detach(page) {
  const e = store.stack[0]
  if (!e || (page && e.page !== page)) return
  store.stack.length = 0
  if (e.wakeTimer != null) clearTimeout(e.wakeTimer)
  if (e.backTimer != null) clearTimeout(e.backTimer)
  e.page = null
}

function dispose() {
  endNavigation()
  detach()
  store.lastBackAt = 0
}

function show(page) {
  endNavigation()
  // 旧页隐藏通知可能比新页显示晚，也可能缺失。
  detach()
  const entry = {
    page: page,
    wakeTimer: null,
    backTimer: null,
    preNapped: false,
    route: routeOf(page),
    params: paramsOf(page)
  }
  store.stack.push(entry)
  wake(page)
  try {
    const ns = globalRoot.__bbNav
    if (ns && typeof ns.reconcile === 'function') ns.reconcile(entry.route)
  } catch (err) {}
}

function life(options) {
  const opts = options || {}
  const stateHolder = opts.data && typeof opts.data === 'object' && !Array.isArray(opts.data)
    ? opts.data
    : opts.private && typeof opts.private === 'object' && !Array.isArray(opts.private)
      ? opts.private
      : null
  if (stateHolder) {
    if (stateHolder.awake === undefined) stateHolder.awake = true
  } else {
    opts.private = { awake: true }
  }
  const paramKeys = Object.keys(opts.protected || {})
  const stateKeys = stateHolder ? Object.keys(stateHolder) : ['awake']

  const origShow = opts.onShow
  const origHide = opts.onHide
  const origDestroy = opts.onDestroy
  const beforeBack = opts.beforeBack

  opts.onShow = function () {
    this.__bbParamKeys = paramKeys
    this.__bbStateKeys = stateKeys
    show(this)
    if (origShow) origShow.call(this)
    try {
      const ns = globalRoot.__bbNav
      const st = ns && typeof ns.takePending === 'function' ? ns.takePending(routeOf(this)) : null
      if (st !== null && st !== undefined) restore(this, st)
    } catch (e) {}
    rebalance()
  }
  opts.onHide = function () {
    try {
      if (origHide) origHide.call(this)
    } finally {
      detach(this)
    }
  }
  opts.onDestroy = function () {
    try {
      if (origDestroy) origDestroy.call(this)
    } finally {
      detach(this)
    }
  }

  if (!opts.onBackPress) {
    opts.onBackPress = function () {
      try {
        // beforeBack：页面级硬件返回拦截（如合并二级视图的页：先关视图再考虑退页）。
        // 返回 true 表示已处理；false 走下面的默认返回逻辑（navBackPress 门 + 防双弹不变）。
        if (typeof beforeBack === 'function' && beforeBack.call(this) === true) return true
        const path = routeOf(this)
        if (path === '/pages/home') return false
        const bb = globalRoot.__bb
        if (!bb || !bb.router || typeof bb.router.back !== 'function') return false
        const lenBefore = typeof bb.router.length === 'function' ? bb.router.length() : 0
        if (lenBefore <= 1) return false
        if (bb.kv && typeof bb.kv.get === 'function' && bb.kv.get('navBackPress', 1) === 0) return false
        const now = Date.now()
        const entry = store.stack[0]
        if (!entry || entry.page !== this) return false
        const elapsed = now - store.lastBackAt
        if (elapsed >= 0 && elapsed < 400) return true
        // 返回 true 后系统不应再执行默认返回；但不同 Vela 版本对返回值语义不完全一致。
        // 延后一拍再真正 back：若系统仍把页面弹掉了（$valid=false / 栈深变小），就跳过，
        // 避免「自定义 back + 系统默认 back」双弹。
        entry.backTimer = setTimeout(() => {
          entry.backTimer = null
          try {
            if (store.stack[0] !== entry || entry.page.$valid === false) return
            if (typeof bb.router.length === 'function' && bb.router.length() < lenBefore) return
            bb.router.back()
          } catch (e) {}
        }, 0)
        if (entry.backTimer == null) return false
        store.lastBackAt = now
        return true
      } catch (e) {
        return false
      }
    }
  }
  return opts
}

function preNap(len) {
  if (!enabled()) return
  // 浅栈不睡（2026-11-28 真机修复）：栈深 <3 时当前页保持 UI 树，返回免整树重建——
  // 真机整树重建比返回转场慢，表现为先黑屏一下再亮起。首页与一级页（栈深 1/2）
  // 因此常驻 UI 树、返回秒显；栈深 ≥3 才卸当前页，常驻 UI 上限收敛在 3 棵。
  // len 缺省按旧语义必睡（单测与未知栈深兜底走保守路径）。
  if (typeof len === 'number' && len < 3) return
  const e = store.stack[0]
  if (!e || e.preNapped) return
  // 先确保跳转被系统丢弃时能够唤醒。定时器耗尽时保留可操作的原页面。
  try {
    e.wakeTimer = setTimeout(() => {
      e.wakeTimer = null
      if (store.stack[0] === e) {
        e.preNapped = false
        wake(e.page)
      }
    }, NAV_TIMEOUT)
  } catch (err) { return }
  if (e.wakeTimer == null) return
  e.preNapped = true
  sleep(e.page)
}

function wakePrevious() {
  const e = store.stack[0]
  if (!e) return
  if (e.wakeTimer != null) {
    clearTimeout(e.wakeTimer)
    e.wakeTimer = null
  }
  e.preNapped = false
  wake(e.page)
}

function markBack() {
  store.lastBackAt = Date.now()
}

function currentFrame() {
  const e = store.stack[0]
  if (!e) return null
  return { page: e.page, route: e.route, params: e.params || {} }
}

function snapshot(page) {
  if (!page) return null
  try {
    if (typeof page.snapshot === 'function') {
      const s = page.snapshot()
      return s && typeof s === 'object' ? s : null
    }
  } catch (e) {}
  const out = {}
  const keys = (page && page.__bbStateKeys) || []
  for (let i = 0; i < keys.length; i++) {
    const k = keys[i]
    if (k === 'awake' || k.charAt(0) === '_' || /timer/i.test(k)) continue
    const v = page[k]
    if (v === undefined || v === null || typeof v === 'function') continue
    try {
      const text = JSON.stringify(v)
      if (!text || text.length > 1024) continue
      out[k] = v
    } catch (e) {}
  }
  return out
}

function snapshotCurrent() {
  const f = currentFrame()
  return f ? snapshot(f.page) : null
}

store.life = life
store.rebalance = rebalance
store.restore = restore

export { beginNavigation, endNavigation, preNap, wakePrevious, markBack, currentFrame, snapshotCurrent, snapshot, dispose }
