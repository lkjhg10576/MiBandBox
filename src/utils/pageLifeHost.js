/**
 * 页面小睡（Nap）+ 生命周期身份/代次 + 导航调用方归属。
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
 * 身份与代次：每次 onShow 给页面对象发一个稳定 id（__bbPageId）与一个递增的
 * 显示代次（__bbGen）。旧页 onHide 延迟或缺失时，它的代次已过期，router 层
 * 依此拒绝它的导航请求。life() 包装页面方法，把「当前正在执行的页面 VM」记到
 * activePage，导航请求因此能归属到发起页；过期页的迟到点击会被 beginNavigation
 * 直接挡下（不依赖 1500ms 时间窗）。
 *
 * 自动时钟：页面状态（data/private）声明了 clock 字段且未传 clockAuto: false 时，
 * onShow 后由本页统一订阅 g.clock 并按分钟刷新 clock，onHide/onDestroy/被覆盖时
 * 统一退订；页面不再各自写 g.clock.sub/unsub。自行管理 clock 字段的页面
 * （倒计时页、把 _ck 当会话令牌的页、带附加逻辑的自定义回调页）传 clockAuto: false。
 *
 * app.jsc 经 router 引入本模块，所有页面只通过 pageLife.js 调用这一份实现。
 * 全局只登记当前可见页，onHide 就摘掉引用，草稿与 UI 仍由原生页面栈管理。
 */
import { PROFILE } from '../common/layout.js'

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
// 时间窗只是兜底；调用方归属（activePage）与代次才是主判据。
const NAV_TIMEOUT = 1500
let navigatingAt = null
let pageSeq = 0
let genSeq = 0
// 当前正在执行页面方法的会话 token（life() 包装方法时写入）：{page, gen}。
// gen 在执行瞬间捕获，只用于把导航请求归属到发起页：非当前页/过期代次的请求
// 由 beginNavigation 拒绝。旧闭包若带着上一轮 show 的 gen 调用，同样被拒。
let activePage = null

const WRAPPED = '__bbNavWrapped'

function isKnownPage(page) {
  try {
    return !!page && !!page.__bbPageId
  } catch (e) {
    return false
  }
}

function isCurrent(page, gen) {
  const e = store.stack[0]
  if (!e || !page || e.page !== page) return false
  return gen == null || e.gen === gen
}

function tokenOf(page) {
  return { page: page, gen: page && page.__bbGen }
}

function current() {
  const e = store.stack[0]
  if (!e) return null
  return { page: e.page, id: e.id, gen: e.gen, route: e.route, params: e.params || {} }
}

// 调用方归属判定：
//   {page, gen} token —— 校验页面身份 + 捕获代次；
//   页面 VM（__bbPageId）—— 校验身份 + 其当前 __bbGen；
//   组件 $page / {path} 描述 —— 比对当前页路由（组件拿不到页面 VM，只能给路由）。
function callerAllowed(caller, entry) {
  if (!entry) return true
  if (caller.page) return isCurrent(caller.page, caller.gen)
  if (isKnownPage(caller)) return isCurrent(caller, caller.__bbGen)
  let route = null
  try {
    route = caller.path || (caller.$page && caller.$page.path)
  } catch (e) {}
  if (route) return entry.route === route
  return true
}

function beginNavigation(owner) {
  const now = Date.now()
  const entry = store.stack[0]
  // 调用方归属：显式 owner 优先，否则取当前正在执行页面方法注册的 activePage。
  // 已知页面但不是当前交互页，或代次已过期（旧闭包）→ 直接拒绝。
  const caller = owner || activePage
  if (caller && !callerAllowed(caller, entry)) return false
  if (navigatingAt != null && now >= navigatingAt && now - navigatingAt < NAV_TIMEOUT) return false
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

function idOf(page) {
  if (!page) return ''
  try {
    if (page.__bbPageId) return page.__bbPageId
    page.__bbPageId = 'p' + ++pageSeq
    return page.__bbPageId
  } catch (e) {
    return ''
  }
}

function nextGen(page) {
  const gen = ++genSeq
  try {
    if (page) page.__bbGen = gen
  } catch (e) {}
  return gen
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
  const victim = e.page
  store.stack.length = 0
  if (e.wakeTimer != null) clearTimeout(e.wakeTimer)
  if (e.backTimer != null) clearTimeout(e.backTimer)
  if (activePage && activePage.page === e.page) activePage = null
  e.page = null
  // 离栈页面不再可见：自动时钟订阅在这里兜底退掉（onHide/onDestroy 已退过时为空操作）。
  releaseAutoClock(victim)
}

function dispose() {
  endNavigation()
  detach()
  store.lastBackAt = 0
  activePage = null
}

function show(page) {
  endNavigation()
  // 旧页隐藏通知可能比新页显示晚，也可能缺失。新页已显示即旧页不再可见：
  // 旧页若漏了 onHide，在这里兜底退掉它的时钟订阅，避免隐藏页继续占用订阅。
  const prev = store.stack[0]
  const prevPage = prev && prev.page
  detach()
  if (prevPage && prevPage !== page) releaseClock(prevPage)
  const entry = {
    page: page,
    wakeTimer: null,
    backTimer: null,
    preNapped: false,
    route: routeOf(page),
    params: paramsOf(page),
    id: idOf(page),
    gen: nextGen(page)
  }
  store.stack.push(entry)
  wake(page)
  try {
    const ns = globalRoot.__bbNav
    if (ns && typeof ns.reconcile === 'function') ns.reconcile(entry.route)
  } catch (err) {}
}

function clockApi() {
  try {
    const bb = globalRoot.__bb
    if (bb && bb.clock && typeof bb.clock.unsub === 'function') return bb.clock
  } catch (e) {}
  return null
}

// 自动时钟订阅：页面声明 clock 字段即由 life() 在 onShow 后挂上，按页面对象去重。
// clock.sub 会立即用当前时间回调一次，页面 clock 字段首帧就有值；
// 重复 onShow 先退旧闭包再订新的，订阅表里同一页面永远只有一份。
function startClock(page) {
  const c = clockApi()
  if (!c) return
  if (typeof page.__bbAutoClock === 'function') c.unsub(page.__bbAutoClock)
  const fn = (s) => {
    if (page.$valid) page.clock = s
  }
  page.__bbAutoClock = fn
  c.sub(fn, page)
}

function releaseAutoClock(page) {
  if (!page) return
  const fn = page.__bbAutoClock
  if (typeof fn !== 'function') return
  page.__bbAutoClock = null
  const c = clockApi()
  if (c) c.unsub(fn)
}

// 重复 onShow（无 onHide）时页面会重建 this._ck，旧闭包仍留在 clock 订阅表里。
// 这里按页面对象收口：同一页只保留最新一份订阅，旧闭包退掉。
function cleanupClock(page) {
  if (!page) return
  const ck = page._ck
  if (typeof ck === 'function') {
    const prev = page.__bbClockFn
    if (prev && prev !== ck) {
      const c = clockApi()
      if (c) c.unsub(prev)
    }
    page.__bbClockFn = ck
    return
  }
  const prev = page.__bbClockFn
  if (prev) {
    const c = clockApi()
    if (c) c.unsub(prev)
    page.__bbClockFn = null
  }
}

// onHide/onDestroy：页面自己的清理可能缺失或延迟，这里兜底退订并清引用。
function releaseClock(page) {
  if (!page) return
  releaseAutoClock(page)
  const c = clockApi()
  const prev = page.__bbClockFn
  if (prev && c) c.unsub(prev)
  page.__bbClockFn = null
  if (typeof page._ck === 'function' && c) c.unsub(page._ck)
  try {
    page._ck = null
  } catch (e) {}
}

// 包装页面自定义方法：执行期把 activePage 指向当前 VM，导航请求因此能归属到
// 发起页。保留 this/参数/返回值；生命周期钩子单独处理，避免重复包装。
function wrapMethods(opts) {
  const keys = Object.keys(opts)
  for (let i = 0; i < keys.length; i++) {
    const k = keys[i]
    if (k === 'onShow' || k === 'onHide' || k === 'onDestroy' || k === 'onBackPress') continue
    const fn = opts[k]
    if (typeof fn !== 'function' || fn[WRAPPED]) continue
    const wrapped = function () {
      const prev = activePage
      if (this && typeof this === 'object') activePage = tokenOf(this)
      try {
        return fn.apply(this, arguments)
      } finally {
        activePage = prev
      }
    }
    try {
      wrapped[WRAPPED] = true
    } catch (e) {}
    opts[k] = wrapped
  }
}

function life(options) {
  const opts = options || {}
  wrapMethods(opts)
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
  // 自动时钟开关：状态声明了 clock 字段、页面没有显式关掉，就由 life() 接管订阅。
  const autoClock = opts.clockAuto !== false &&
    !!stateHolder && typeof stateHolder.clock !== 'undefined'

  const origShow = opts.onShow
  const origHide = opts.onHide
  const origDestroy = opts.onDestroy
  const beforeBack = opts.beforeBack

  opts.onShow = function () {
    const prev = activePage
    try {
      this.__bbParamKeys = paramKeys
      this.__bbStateKeys = stateKeys
      show(this)
      // show() 已把 __bbGen 更新为本轮代次，再捕获 token，避免 onShow 内跳转被误拒
      activePage = tokenOf(this)
      // 先还原冻结帧胶囊，再跑页面 onShow：避免表单页在恢复 loaded=true 前又发起读盘，
      // 异步覆盖刚恢复的草稿或刚从输入页带回的新值。
      try {
        const ns = globalRoot.__bbNav
        const st = ns && typeof ns.takePending === 'function' ? ns.takePending(routeOf(this)) : null
        if (st !== null && st !== undefined) restore(this, st)
      } catch (e) {}
      if (origShow) origShow.call(this)
      rebalance()
      // 页面 onShow 跑完再挂时钟：页面自己的初始化（含 _ck 手工订阅的兼容路径）先完成。
      if (autoClock) startClock(this)
    } finally {
      cleanupClock(this)
      activePage = prev
    }
  }
  opts.onHide = function () {
    const prev = activePage
    activePage = tokenOf(this)
    try {
      if (origHide) origHide.call(this)
    } finally {
      releaseClock(this)
      detach(this)
      activePage = prev
    }
  }
  opts.onDestroy = function () {
    const prev = activePage
    activePage = tokenOf(this)
    try {
      if (origDestroy) origDestroy.call(this)
    } finally {
      releaseClock(this)
      detach(this)
      activePage = prev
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
  // 浅栈小睡策略（2026-12-27 用户定）：
  // 仅手环 9（band9）运存最吃紧，采用 1 页驻留激进策略（len ≥1 即卸下当前页 UI 树）；
  // 其余机型（band10 覆盖 10/11、pro336、rw432、圆屏手表）保持常规 3 页驻留（len <3 不睡，返回免整树重建闪黑）。
  // len 缺省按旧语义必睡（单测与未知栈深兜底走保守路径）。
  const minKeepDepth = PROFILE === 'band9' ? 1 : 3
  if (typeof len === 'number' && len < minKeepDepth) return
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
store.isCurrent = isCurrent
store.current = current

export {
  beginNavigation, endNavigation, preNap, wakePrevious, markBack,
  currentFrame, snapshotCurrent, snapshot, dispose, isCurrent, current
}
