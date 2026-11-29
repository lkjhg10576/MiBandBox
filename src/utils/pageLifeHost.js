/**
 * pageLife 宿主侧 API（只有 router.js / app.ux 使用）。
 *
 * 与 pageLife.js 拆开的原因（docs/tall-shore-ibis.md P2.4）：每个页面 bundle
 * 都会内联一份完整 pageLife.js，而 preNap / wakePrevious / markBack /
 * currentFrame / snapshotCurrent / snapshot 只有路由层会调用 —— 拆出去后
 * 92 个页面 bundle 不再携带这批宿主侧代码。
 *
 * 两个模块共享同一个 globalThis.__bbPageLife 状态袋（谁先初始化谁创建，
 * 键名与结构一致），行为与拆分前完全等价；契约不变（R21/R22）。
 */

const globalRoot =
  typeof globalThis !== 'undefined'
    ? globalThis
    : typeof global !== 'undefined'
      ? global
      : {}

function store() {
  if (!globalRoot.__bbPageLife) {
    globalRoot.__bbPageLife = { stack: [], lastBackAt: 0 }
  }
  return globalRoot.__bbPageLife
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

function preNap(len) {
  if (!enabled()) return
  // 浅栈不睡（2026-11-28 真机修复）：栈深 <3 时当前页保持 UI 树，返回免整树重建——
  // 真机整树重建比返回转场慢，表现为先黑屏一下再亮起。首页与一级页（栈深 1/2）
  // 因此常驻 UI 树、返回秒显；栈深 ≥3 才卸当前页，常驻 UI 上限收敛在 3 棵。
  // len 缺省按旧语义必睡（单测与未知栈深兜底走保守路径）。
  if (typeof len === 'number' && len < 3) return
  const st = store()
  const e = st.stack.length ? st.stack[st.stack.length - 1] : null
  if (!e) return
  e.preNapped = true
  sleep(e.page)
  if (e.wakeTimer) clearTimeout(e.wakeTimer)
  e.wakeTimer = setTimeout(() => {
    e.wakeTimer = null
    if (st.stack[st.stack.length - 1] === e) {
      e.preNapped = false
      wake(e.page)
    }
  }, 1500)
}

function wakePrevious() {
  const st = store()
  const e = st.stack.length ? st.stack[st.stack.length - 1] : null
  if (!e) return
  if (e.wakeTimer) {
    clearTimeout(e.wakeTimer)
    e.wakeTimer = null
  }
  e.preNapped = false
  wake(e.page)
}

function markBack() {
  store().lastBackAt = Date.now()
}

function currentFrame() {
  const st = store()
  const e = st.stack.length ? st.stack[st.stack.length - 1] : null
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

export { preNap, wakePrevious, markBack, currentFrame, snapshotCurrent, snapshot }
