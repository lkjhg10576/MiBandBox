#!/usr/bin/env node
/**
 * 首页翻页合并与渲染修复专项单测。
 *
 * 覆盖：
 *   - pager.js / homePaging.js：每页 8（三栏 9）项、页码夹紧、当前页切片
 *   - 150ms 合并窗口：同向累计、反向抵消、夹紧合法范围、只留一个待提交目标页
 *   - 待处理翻页取消：pagingCancel 清 timer + pending
 *   - 点击目标同步：视图行只带必要字段，open/onLong 需要的 route/cat/id/name/icon 仍在
 *   - 未变化配置不重建：buildPrefsSignature 对布局 / pin / fav / hide 敏感
 *   - home.ux 静态接线：取消点齐备、低性能「先备重建路径再卸载」、grid 分支一次赋值
 *
 * 运行：node tests/home-paging.mjs
 */
import fs from 'node:fs'
import path from 'node:path'
import { fileURLToPath, pathToFileURL } from 'node:url'
import { register } from 'node:module'
import assert from 'node:assert/strict'

import pager from '../src/utils/pager.js'
import paging, {
  PAGE_COALESCE_MS,
  SWIPE_MIN_DIST,
  SWIPE_CLICK_GUARD_MS,
  SWIPE_BACK_DEDUPE_MS,
  SWIPE_BACK_REGION_MS,
  HEAD_EXIT_DOUBLE_TAP_MS,
  HOME_PAGER_HEIGHT,
  HOME_PAGER_TODAY_OFFSET,
  buildPrefsSignature,
  buildGridPlan,
  pageItems,
  pagingStep,
  pagingCancel,
  horizontalSwipeStep,
  pagerBottom,
  inSwipeRegion,
  touchPoint,
  swipePagingEnabled,
  trimToolItems,
  trimCatItems
} from '../src/utils/homePaging.js'

const __dirname = path.dirname(fileURLToPath(import.meta.url))
const ROOT = path.resolve(__dirname, '..')
const homeSrc = fs.readFileSync(path.join(ROOT, 'src/pages/home/home.ux'), 'utf8')

// 行为测试：把 home.ux 的 <script> 抽成 data URL 模块直接驱动 syncToolList，
// 用桩替代 g / pageLife / @system.prompt，用假定时器控制低性能重建的成败。
register(new URL(pathToFileURL(path.join(ROOT, 'tools/vela-loader.mjs')).href))

const realSetTimeout = globalThis.setTimeout
const realClearTimeout = globalThis.clearTimeout

globalThis.__bbPageLife = {
  life: (opts) => opts,
  rebalance() {},
  restore() {}
}
const hapticCalls = []
globalThis.__bb = {
  kv: { init(cb) { if (cb) cb() }, get(k, d) { return d }, set() {}, flush() {}, rev() { return 0 } },
  lowPerf: { peek() { return false }, read(cb) { cb(false) }, toggle() {}, sub() {}, unsub() {} },
  clock: { sub() {}, unsub() {} },
  haptic: {
    short() { hapticCalls.push('short') },
    shortNow() { hapticCalls.push('shortNow') }
  },
  router: { push() {}, back() {} },
  time: { weekdayName() { return '' }, formatClock() { return '' } },
  fs: { readText(uri, cb) { cb(null) } }
}

globalThis.__bbTestTerminateCount = 0
function loadHomeOpts() {
  const m = homeSrc.match(/<script>([\s\S]*?)<\/script>/)
  assert.ok(m, 'home.ux 缺少 <script>')
  const script = m[1].replace(/from\s+'([^']+)'/g, (all, spec) => {
    if (spec === '@system.prompt') return "from 'data:text/javascript,export default { showToast(){} }'"
    if (spec === '@system.app') return "from 'data:text/javascript,export default { terminate(){ globalThis.__bbTestTerminateCount++ } }'"
    if (spec.charAt(0) !== '.') return all
    let abs = path.resolve(path.join(ROOT, 'src/pages/home'), spec)
    if (!path.extname(abs)) abs += '.js'
    return "from '" + pathToFileURL(abs).href + "'"
  })
  return import('data:text/javascript,' + encodeURIComponent(script))
}

const homeOpts = (await loadHomeOpts()).default

function makeHomePage() {
  const page = Object.create(homeOpts)
  Object.assign(page, homeOpts.data)
  page.$valid = true
  page._visible = true
  page._ck = null
  page._prefsReady = true
  page._keepFromLong = false
  page._allItems = []
  page._builtLayout = ''
  page._lastSig = ''
  page._prefsSig = ''
  page._remountTimer = null
  page._pageState = { timer: null, pending: null }
  page._swipeSx = null
  page._swipeSy = null
  page._swipeGuardAt = 0
  page._lastRightSwipeAt = 0
  page._swipeStartY = null
  page._swipeStartAt = 0
  page._swipeCanceling = false
  page._headTapAt = 0
  return page
}

function resetSwipe(page) {
  page._swipeSx = null
  page._swipeSy = null
  page._swipeGuardAt = 0
  page._lastRightSwipeAt = 0
  page._swipeStartY = null
  page._swipeStartAt = 0
  page._swipeCanceling = false
  page._headTapAt = 0
}

function stubTimers() {
  const state = { pending: null, clear() {} }
  globalThis.setTimeout = (fn) => { state.pending = fn; return 1 }
  globalThis.clearTimeout = () => {}
  return state
}

function failTimers() {
  globalThis.setTimeout = () => 0
  globalThis.clearTimeout = () => {}
}

let passed = 0
let failed = 0
function test(name, fn) {
  try {
    fn()
    passed++
    console.log(`  ✓ ${name}`)
  } catch (e) {
    failed++
    console.log(`  ✗ ${name}`)
    console.log(`      ${e.stack || e.message}`)
  }
}

function makeItems(n) {
  const arr = []
  for (let i = 0; i < n; i++) {
    arr.push({
      id: i === n - 1 ? '__settings__' : `tool_${i}`,
      name: `工具${i}`,
      route: `/pages/tool_${i}`,
      icon: `/common/icons/${i}.png`,
      desc: `说明${i}`
    })
  }
  return arr
}

function methodBody(src, signature) {
  const i = src.indexOf(signature)
  assert.ok(i >= 0, `找不到方法 ${signature}`)
  const end = src.indexOf('\n  }', i)
  assert.ok(end > i, `找不到方法结束 ${signature}`)
  return src.slice(i, end)
}

console.log('首页翻页合并与渲染修复专项单测')

test('分页口径：单栏/双栏每页 8 项，三栏每页 9 项', () => {
  assert.equal(pager.HOME_SIZE, 8)
  assert.equal(pager.HOME_3COL_SIZE, 9)
  assert.equal(pager.homeSize(1), 8)
  assert.equal(pager.homeSize(2), 8)
  assert.equal(pager.homeSize(3), 9)
  assert.equal(pager.count(45, 8), 6)
  assert.equal(pager.count(45, 9), 5)
  assert.equal(pager.count(0, 8), 1)
  assert.equal(pager.start(6, 8), 40)
  assert.equal(pager.start(5, 9), 36)
  assert.equal(pager.clamp(0, 6), 1)
  assert.equal(pager.clamp(9, 6), 6)
})

test('左右滑判定：仅单栏/双栏启用，左滑下一页、右滑上一页，横向位移与占优比例达标才翻页', () => {
  assert.equal(swipePagingEnabled('list', 2), true)
  assert.equal(swipePagingEnabled('grid2', 3), true)
  assert.equal(swipePagingEnabled('grid', 2), true)
  assert.equal(swipePagingEnabled('grid', 3), false)
  assert.equal(swipePagingEnabled('cat', 2), false)
  assert.equal(SWIPE_MIN_DIST, 60)
  // 左滑 → 下一页 (+1)，右滑 → 上一页 (-1)
  assert.equal(horizontalSwipeStep(90, 200, 180, 205), -1)
  assert.equal(horizontalSwipeStep(180, 200, 90, 205), 1)
  // 距离硬边界：刚好达标生效，差 1px 忽略
  assert.equal(horizontalSwipeStep(0, 200, 60, 200), -1)
  assert.equal(horizontalSwipeStep(1, 200, 60, 200), 0)
  assert.equal(horizontalSwipeStep(60, 200, 0, 200), 1)
  assert.equal(horizontalSwipeStep(60, 200, 1, 200), 0)
  // 纵横比不足 / 非法坐标都忽略
  assert.equal(horizontalSwipeStep(90, 200, 180, 300), 0)
  assert.equal(horizontalSwipeStep(90, 200, 180, 320), 0)
  assert.equal(horizontalSwipeStep(null, 200, 90, 200), 0)
  assert.equal(horizontalSwipeStep(180, 200, undefined, 200), 0)
  assert.equal(horizontalSwipeStep(90, 200, 180, 200), -1)
})

test('翻页键区域：翻页键底边以下为翻页区，以上放行系统返回（随 profile contentTop 与目标日显隐变化）', () => {
  assert.equal(HOME_PAGER_HEIGHT, 40)
  assert.equal(HOME_PAGER_TODAY_OFFSET, 90)
  assert.equal(SWIPE_BACK_REGION_MS >= 500, true)
  // band10：contentTop 92 → 目标日显示时翻页条 182..222，收起时 92..132
  assert.equal(pagerBottom(92, true), 222)
  assert.equal(pagerBottom(92, false), 132)
  // 41mm 圆屏：contentTop 96 → 226 / 136
  assert.equal(pagerBottom(96, true), 226)
  assert.equal(pagerBottom(96, false), 136)
  assert.equal(inSwipeRegion(221, 92, true), false)
  assert.equal(inSwipeRegion(222, 92, true), true)
  assert.equal(inSwipeRegion(225, 96, true), false)
  assert.equal(inSwipeRegion(226, 96, true), true)
  assert.equal(inSwipeRegion(131, 92, false), false)
  assert.equal(inSwipeRegion(132, 92, false), true)
  assert.equal(inSwipeRegion(null, 92, true), false)
  assert.equal(inSwipeRegion(undefined, 92, true), false)
  assert.equal(inSwipeRegion(300, undefined, true), false)
})

test('合并窗口：同向累计、反向抵消、夹紧合法范围', () => {
  assert.equal(PAGE_COALESCE_MS, 150)
  // 首次点击：以已提交页为基准
  assert.equal(pagingStep(1, null, 1, 6), 2)
  assert.equal(pagingStep(1, null, -1, 6), 1)
  // 窗口内：以待提交页为基准累计
  assert.equal(pagingStep(1, 2, 1, 6), 3)
  assert.equal(pagingStep(1, 3, 1, 6), 4)
  // 反向点击抵消
  assert.equal(pagingStep(1, 4, -1, 6), 3)
  assert.equal(pagingStep(1, 2, -1, 6), 1)
  // 始终夹紧在 [1, pageCount]
  assert.equal(pagingStep(6, null, 1, 6), 6)
  assert.equal(pagingStep(6, 6, 1, 6), 6)
  assert.equal(pagingStep(1, 1, -1, 6), 1)
  assert.equal(pagingStep(1, null, 1, 0), 1)
})

test('pagingCancel：清掉唯一待提交目标页与窗口定时器', () => {
  const state = { timer: 1234, pending: 4 }
  assert.equal(pagingCancel(state), true)
  assert.equal(state.timer, null)
  assert.equal(state.pending, null)
  assert.equal(pagingCancel(state), false)
  assert.equal(pagingCancel(null), false)
})

test('视图行只带必要字段，点击目标字段齐全', () => {
  const trimmed = trimToolItems(makeItems(3))
  assert.deepEqual(Object.keys(trimmed[0]).sort(), ['icon', 'id', 'name', 'route'])
  assert.equal(trimmed[0].desc, undefined)
  assert.equal(trimmed[0].route, '/pages/tool_0')

  const catRow = { id: 'calc', cat: 'calc', name: '计算换算', icon: '/c.png', desc: '3 个工具', route: undefined }
  const catCells = trimCatItems([catRow])
  assert.equal(catCells[0].desc, '3 个工具')
  assert.equal(catCells[0].cat, 'calc')
  assert.equal(catCells[0].route, undefined)
})

test('点击目标同步：当前页切片 + 网格整行/尾行用裁剪后的数据', () => {
  const view = trimToolItems(makeItems(20))
  const slice = pageItems(view, 2, 8)
  assert.equal(slice.length, 8)
  assert.equal(slice[0].id, 'tool_8')
  assert.equal(slice[7].id, 'tool_15')

  const plan = buildGridPlan(slice, 2)
  assert.equal(plan.rows.length, 4)
  assert.equal(plan.rows[0].rowKey, 'r2_tool_8_tool_9')
  for (const row of plan.rows) {
    assert.ok(row.a.route && row.a.name && row.a.icon && row.a.id)
    assert.ok(row.b.route && row.b.name && row.b.icon && row.b.id)
  }
  assert.equal(plan.tail1, null)
  assert.equal(plan.tail2, null)

  const lastSlice = pageItems(view, 3, 8) // 20 项：末页 4 项
  const lastPlan = buildGridPlan(lastSlice, 2)
  assert.equal(lastPlan.rows.length, 2)
  assert.equal(lastPlan.tail1, null)
  assert.equal(lastPlan.tail2, null)
})

test('未变化配置不重建：偏好签名对布局与 pin/fav/hide 敏感', () => {
  const base = { pin: ['a'], fav: ['b'], hide: ['c'] }
  assert.equal(buildPrefsSignature('grid', base), buildPrefsSignature('grid', { pin: ['a'], fav: ['b'], hide: ['c'] }))
  assert.notEqual(buildPrefsSignature('grid', base), buildPrefsSignature('list', base))
  assert.notEqual(buildPrefsSignature('grid', base), buildPrefsSignature('grid', { pin: ['a', 'x'], fav: ['b'], hide: ['c'] }))
  assert.notEqual(buildPrefsSignature('grid', base), buildPrefsSignature('grid', { pin: ['a'], fav: [], hide: ['c'] }))
  assert.notEqual(buildPrefsSignature('grid', base), buildPrefsSignature('grid', { pin: ['a'], fav: ['b'], hide: [] }))
  // 顺序也参与签名（置顶顺序影响列表顺序）
  assert.notEqual(
    buildPrefsSignature('grid', { pin: ['a', 'b'], fav: [], hide: [] }),
    buildPrefsSignature('grid', { pin: ['b', 'a'], fav: [], hide: [] })
  )
})

test('home.ux：待处理翻页在隐藏/销毁/导航/布局切换/低性能重建处取消', () => {
  const calls = homeSrc.match(/this\.clearPendingPage\(\)/g) || []
  assert.ok(calls.length >= 7, `clearPendingPage 调用点过少：${calls.length}`)
  for (const sig of ['onHide() {', 'onDestroy() {', 'applyLayout(mode) {', 'open(item) {', 'onLong(item) {', 'openDays() {']) {
    assert.ok(methodBody(homeSrc, sig).includes('this.clearPendingPage()'), `${sig} 未取消待处理翻页`)
  }
  assert.ok(methodBody(homeSrc, 'syncToolList(targetLayout, prefs, lowChanged, nextLow) {').includes('this.clearPendingPage()'))
})

test('home.ux：低性能切换先备重建路径再卸载，定时器失败保留当前页', () => {
  const block = methodBody(homeSrc, 'syncToolList(targetLayout, prefs, lowChanged, nextLow) {')
  const lowStart = block.indexOf('if (lowChanged && this.layoutReady) {')
  assert.ok(lowStart >= 0, '缺少低性能切换分支')
  const lowBlock = block.slice(lowStart)
  const unloadAt = lowBlock.indexOf('this.layoutReady = false')
  const scheduleAt = lowBlock.indexOf('setTimeout(')
  const prepareAt = lowBlock.indexOf('const built = (prefsChanged || layoutChanged) ? buildItems() : null')
  assert.ok(prepareAt >= 0 && prepareAt < unloadAt, '重建数据未在卸载前备好')
  assert.ok(scheduleAt >= 0 && scheduleAt < unloadAt, '定时器未在卸载前申请')
  assert.ok(lowBlock.includes('catch (e)'), '缺少定时器申请失败兜底')
  // 偏好签名必须在重建定时器成功提交后才推进，不能早于定时器申请
  const prefsCommitAt = lowBlock.indexOf('page._prefsSig = prefsSig')
  const mountAt = lowBlock.indexOf('page.mountLayout(layout, items, sig, false)')
  assert.ok(prefsCommitAt >= 0, '缺少重建提交后的 _prefsSig 推进')
  assert.ok(prefsCommitAt > scheduleAt, '_prefsSig 不得早于定时器申请')
  assert.ok(mountAt >= 0 && prefsCommitAt > mountAt, '_prefsSig 应在 mountLayout 提交后推进')
  const failBlock = lowBlock.slice(lowBlock.indexOf('if (!timer) {'))
  assert.ok(failBlock.includes('this.lowPerf = nextLow'), '定时器失败未同步外观')
  assert.ok(failBlock.includes('return'), '定时器失败未保留当前页直接返回')
  assert.ok(!failBlock.slice(0, failBlock.indexOf('return')).includes('layoutReady = false'), '定时器失败仍卸载了视图')
})

test('home.ux：翻页只提交一次目标数据，grid 分支不再先清空再赋值', () => {
  const body = methodBody(homeSrc, 'renderPage(targetPage) {')
  const gridAt = body.indexOf('if (this.isGridMode(mode)) {')
  assert.ok(gridAt >= 0, '缺少 grid 分支')
  const gridBlock = body.slice(gridAt)
  // 圆屏 3-4-3 分支（isCircle && grid）走 circleRows 独立渲染，提前 return；非圆屏网格走 plan
  assert.ok(gridBlock.includes('this.circleRows = this.buildCircleRows(slice)'), '缺少圆屏 3-4-3 网格分支')
  const planAt = gridBlock.indexOf('const plan = homePaging.buildGridPlan(slice, cols)')
  assert.ok(planAt >= 0, '缺少 buildGridPlan 分支')
  const planBlock = gridBlock.slice(planAt)
  assert.ok(!planBlock.includes('this.gridRows = []'), 'grid 分支仍先清空 gridRows')
  assert.ok(planBlock.includes('this.gridRows = plan.rows'), 'grid 分支未一次赋值 rows')
  assert.ok(planBlock.includes('this.gridTail1 = plan.tail1'), 'grid 分支未赋值 tail1')
  assert.ok(planBlock.includes('this.gridTail2 = plan.tail2'), 'grid 分支未赋值 tail2')
  // 合并窗口接线
  assert.ok(homeSrc.includes('homePaging.pagingStep(this.page, this._pageState.pending, step, this.pageCount)'))
  assert.ok(homeSrc.includes('homePaging.PAGE_COALESCE_MS'))
  assert.ok(homeSrc.includes('this._pageState.pending = next'))
})

test('home.ux：模板静态契约未破坏', () => {
  const tpl = homeSrc.match(/<template>([\s\S]*?)<\/template>/)[1].replace(/<!--[\s\S]*?-->/g, '')
  const lists = tpl.match(/<list(?=\s|>)[^>]*>/g) || []
  assert.equal(lists.length, 5)
  for (const l of lists) assert.ok(!/@scrollbottom/.test(l))
  const pagers = tpl.match(/<div class="pager [^"]*"[^>]*>/g) || []
  assert.equal(pagers.length, 1)
  assert.ok(pagers[0].includes('pagerTop'))
  assert.ok(!homeSrc.includes('pagerBot'))
  // 非圆屏顶部一条 pagerTop + 圆屏底部一条 pagerC（两键铺满半行、页码在下）
  assert.equal((tpl.match(/<div class="pagerC"[^>]*>/g) || []).length, 1)
  assert.equal((tpl.match(/class="f pgNumC"/g) || []).length, 1)
  assert.equal((tpl.match(/@click="prevPage"/g) || []).length, 2)
  assert.equal((tpl.match(/@click="nextPage"/g) || []).length, 2)
  assert.equal((tpl.match(/\{\{ page \}\}\/\{\{ pageCount \}\}/g) || []).length, 2)
  const forItems = (tpl.match(/<list-item\b[^>]*>/g) || []).filter((t) => /\bfor=/.test(t))
  assert.equal(forItems.length, 5)
  for (const fi of forItems) assert.ok(/\btid="(id|rowKey)"/.test(fi), `缺少 tid: ${fi}`)
  assert.ok(tpl.includes('gridTail1') && tpl.includes('gridTail2'))
  assert.ok(tpl.includes("layout === 'cat'"))
})

test('行为：低性能切换定时器失败 + 偏好同时变化，不静默丢偏好', () => {
  const oldPrefs = { pin: [], fav: [], hide: [] }
  const newPrefs = { pin: ['notebook'], fav: [], hide: [] }
  const oldSig = buildPrefsSignature('grid', oldPrefs)
  const newSig = buildPrefsSignature('grid', newPrefs)
  try {
    const page = makeHomePage()
    page._builtLayout = 'grid'
    page.layoutReady = true
    page.lowPerf = false
    page._prefsSig = oldSig
    page._allItems = [{ id: 'old_first', name: '旧', route: '/old', icon: '/old.png' }]
    page._lastSig = 'old'

    failTimers()
    page.syncToolList('grid', newPrefs, true, true)
    // 定时器失败：保留旧视图，且不得提前推进偏好签名
    assert.equal(page._prefsSig, oldSig, '定时器失败却推进了 _prefsSig，会静默丢偏好')
    assert.equal(page.layoutReady, true, '定时器失败不应卸载视图')
    assert.equal(page._builtLayout, 'grid', '定时器失败不应清空已建布局')
    assert.equal(page._allItems[0].id, 'old_first', '定时器失败不应替换数据')
    assert.equal(page.lowPerf, true, '定时器失败仍同步外观开关')

    // 下一次同步（定时器可用）必须仍识别出偏好变化并重建
    page.syncToolList('grid', newPrefs, false, true)
    assert.equal(page._prefsSig, newSig, '恢复后未应用新偏好签名')
    assert.equal(page._allItems[0].id, 'notebook', '恢复后未重建新偏好列表')
    assert.equal(page.layoutReady, true, '恢复后页面应可操作')
  } finally {
    globalThis.setTimeout = realSetTimeout
    globalThis.clearTimeout = realClearTimeout
  }
})

test('行为：低性能切换定时器成功，重建提交后才推进偏好签名', () => {
  const oldPrefs = { pin: [], fav: [], hide: [] }
  const newPrefs = { pin: ['notebook'], fav: [], hide: [] }
  const oldSig = buildPrefsSignature('grid', oldPrefs)
  const newSig = buildPrefsSignature('grid', newPrefs)
  try {
    const page = makeHomePage()
    page._builtLayout = 'grid'
    page.layoutReady = true
    page.lowPerf = false
    page._prefsSig = oldSig
    page._allItems = [{ id: 'old_first', name: '旧', route: '/old', icon: '/old.png' }]
    page._lastSig = 'old'

    const timer = stubTimers()
    page.syncToolList('grid', newPrefs, true, true)
    assert.equal(page.layoutReady, false, '定时器成功应先卸载旧视图')
    assert.equal(page._prefsSig, oldSig, '提交前不得推进 _prefsSig')
    assert.equal(typeof timer.pending, 'function', '应申请重建定时器')

    timer.pending()
    assert.equal(page._prefsSig, newSig, '重建提交后应推进 _prefsSig')
    assert.equal(page.layoutReady, true, '重建后应恢复可操作')
    assert.equal(page.lowPerf, true, '重建后应同步低性能外观')
    assert.equal(page._allItems[0].id, 'notebook', '重建后应使用新偏好列表')
  } finally {
    globalThis.setTimeout = realSetTimeout
    globalThis.clearTimeout = realClearTimeout
  }
})

test('行为：低性能切换定时器失败 + 偏好未变，视图与签名保持不变', () => {
  const prefs = { pin: [], fav: [], hide: [] }
  const sig = buildPrefsSignature('grid', prefs)
  try {
    const page = makeHomePage()
    page._builtLayout = 'grid'
    page.layoutReady = true
    page.lowPerf = false
    page._prefsSig = sig
    page._allItems = [{ id: 'old_first', name: '旧', route: '/old', icon: '/old.png' }]
    page._lastSig = 'old'

    failTimers()
    page.syncToolList('grid', prefs, true, true)
    assert.equal(page._prefsSig, sig)
    assert.equal(page.layoutReady, true)
    assert.equal(page._allItems[0].id, 'old_first')
    assert.equal(page.lowPerf, true)
  } finally {
    globalThis.setTimeout = realSetTimeout
    globalThis.clearTimeout = realClearTimeout
  }
})

test('行为：单栏与双栏翻页在渲染前同步触发 shortNow，边界不振', () => {
  const items = trimToolItems(makeItems(20))
  for (const mode of ['grid', 'grid2', 'list']) {
    const order = []
    hapticCalls.length = 0
    try {
      const timer = stubTimers()
      const page = makeHomePage()
      page.showToday = true
      page.mountLayout(mode, items, mode + '|sig', false)
      assert.equal(page.page, 1)
      assert.equal(page.pageCount, 3)

      const origRender = page.renderPage
      page.renderPage = function (target) {
        order.push('render:' + target)
        return origRender.call(this, target)
      }
      globalThis.__bb.haptic.shortNow = () => {
        hapticCalls.push('shortNow')
        order.push('shortNow')
      }

      // 第 1 页点上一页：边界不翻页、不振动
      page.prevPage()
      assert.equal(page.page, 1)
      assert.deepEqual(hapticCalls, [])

      // 翻到第 2 页：shortNow 必须在 renderPage 前同步执行
      page.nextPage()
      assert.equal(page.page, 2)
      assert.deepEqual(order, ['shortNow', 'render:2'])
      assert.equal(typeof timer.pending, 'function')

      // 窗口内再点上一页并到期提交：同样走 shortNow
      order.length = 0
      hapticCalls.length = 0
      page.prevPage()
      timer.pending()
      assert.equal(page.page, 1)
      assert.deepEqual(order, ['shortNow', 'render:1'])
    } finally {
      globalThis.__bb.haptic.shortNow = () => { hapticCalls.push('shortNow') }
      globalThis.setTimeout = realSetTimeout
      globalThis.clearTimeout = realClearTimeout
    }
  }
})

test('行为：单栏/双栏左滑下一页、右滑上一页，翻页键以下拦系统返回、以上放行', () => {
  const items = trimToolItems(makeItems(24))
  const guards = {}
  for (const [mode, enabled] of [['list', true], ['grid', true], ['grid2', true], ['cat', false]]) {
    try {
      const timer = stubTimers()
      hapticCalls.length = 0
      let backs = 0
      const pushes = []
      globalThis.__bb.router.back = () => { backs++ }
      globalThis.__bb.router.push = (uri) => { pushes.push(uri) }
      const page = makeHomePage()
      page.showToday = true
      page.mountLayout(mode, items, mode + '|sig', false)
      resetSwipe(page)

      const touch = (x, y) => ({ changedTouches: [{ pageX: x, pageY: y }] })
      // 翻页键以上（目标日卡 y<182）：右滑（上一页）不翻页，系统返回放行
      page.onTouchStart(touch(40, 150))
      page.onTouchEnd(touch(190, 154))
      assert.equal(page.page, 1, `${mode} 翻页键以上右滑不应翻页`)
      if (enabled) assert.equal(page.onBackPress(), false, `${mode} 翻页键以上应放行系统返回`)

      if (enabled) {
        resetSwipe(page)
        // 翻页键以上左滑下一页：不涉及系统返回手势，整页可用
        page.onTouchStart(touch(190, 150))
        page.onTouchEnd(touch(40, 154))
        assert.equal(page.page, 2, `${mode} 翻页键以上左滑应翻到第 2 页`)
        timer.pending()

        resetSwipe(page)
        // 翻页键以下（列表区 y>=222）：左滑 → 下一页
        page.onTouchStart(touch(190, 300))
        page.onTouchEnd(touch(40, 304))
        assert.equal(page.page, 3, `${mode} 左滑应翻到第 3 页`)
        assert.equal(page.swipeGuarded(), true, `${mode} 滑后应启用点击守卫`)
        // 滑后立刻补发的 click 不应打开工具
        page.open({ id: 'tool_8', route: '/pages/tool_8' })
        assert.deepEqual(pushes, [], `${mode} 滑后补发 click 不应跳转`)
        timer.pending()
        assert.equal(backs, 0, `${mode} 翻页不应退出应用`)

        // 翻页键以下右滑（上一页）+ 系统返回回调先后到达：只翻一页且拦住系统返回
        resetSwipe(page)
        page.onTouchStart(touch(40, 300))
        page.onTouchEnd(touch(190, 304))
        assert.equal(page.page, 2, `${mode} 右滑应回第 2 页`)
        assert.equal(page.onBackPress(), true, `${mode} 翻页键以下系统返回应被拦截`)
        timer.pending()
        assert.equal(page.page, 2, `${mode} 同一手势不得连翻两页`)

        // 仅系统返回回调（触摸端只收到 touchstart）：翻页键以下仍翻上一页
        resetSwipe(page)
        page.onTouchStart(touch(40, 300))
        assert.equal(page.onBackPress(), true, `${mode} 翻页键以下右滑系统返回应被接管`)
        timer.pending()
        assert.equal(page.page, 1, `${mode} 系统返回右滑应翻到上一页`)

        // 无触摸起手信息的实体返回键：放行系统默认返回（可退出应用）
        resetSwipe(page)
        assert.equal(page.onBackPress(), false, `${mode} 实体返回键应放行`)
        assert.equal(page.page, 1)
      } else {
        assert.equal(page.page, 1, `${mode} 不应翻页`)
        assert.equal(page.onBackPress(), false, `${mode} 系统返回保持默认放行`)
        page.open({ id: 'tool_0', route: '/pages/tool_0' })
        assert.deepEqual(pushes, ['/pages/tool_0'], `${mode} 无滑动守卫时点击照常跳转`)
      }
      guards[mode] = enabled
    } finally {
      globalThis.setTimeout = realSetTimeout
      globalThis.clearTimeout = realClearTimeout
    }
  }
  assert.ok(SWIPE_CLICK_GUARD_MS > 0 && SWIPE_BACK_DEDUPE_MS >= SWIPE_CLICK_GUARD_MS)
})

test('行为：左滑连翻两页，右滑（上一页）与系统返回先后到达只翻一页', () => {
  const items = trimToolItems(makeItems(24))
  try {
    const timer = stubTimers()
    const page = makeHomePage()
    page.mountLayout('list', items, 'list|sig', false)
    resetSwipe(page)
    const touch = (x, y) => ({ changedTouches: [{ pageX: x, pageY: y }] })
    // 第 1 → 2 页（左滑下一页）
    page.onTouchStart(touch(190, 300))
    page.onTouchEnd(touch(40, 304))
    timer.pending()
    assert.equal(page.page, 2)
    // 第 2 → 3 页（左滑下一页）
    resetSwipe(page)
    page.onTouchStart(touch(190, 300))
    page.onTouchEnd(touch(40, 304))
    timer.pending()
    assert.equal(page.page, 3)
    // 右滑上一页手势：触摸事件先翻到第 2 页，紧接着系统 onBackPress 重复回调
    resetSwipe(page)
    page.onTouchStart(touch(40, 300))
    page.onTouchEnd(touch(190, 304))
    assert.equal(page.page, 2)
    assert.equal(page.onBackPress(), true, '系统返回被拦住')
    timer.pending()
    assert.equal(page.page, 2, '同一手势不得被扣成两页')
  } finally {
    globalThis.setTimeout = realSetTimeout
    globalThis.clearTimeout = realClearTimeout
  }
})

test('行为：翻页键以下右滑被 touchcancel 打断时，仍保留起手坐标供系统返回判区', () => {
  const items = trimToolItems(makeItems(24))
  try {
    const timer = stubTimers()
    const page = makeHomePage()
    page.showToday = true
    page.mountLayout('list', items, 'list|sig', false)
    resetSwipe(page)
    // 先翻到第 2 页，便于验证右滑回上一页
    page.nextPage()
    timer.pending()
    assert.equal(page.page, 2)
    page.onTouchStart({ changedTouches: [{ pageX: 40, pageY: 300 }] })
    // touchcancel 无 changedTouches：位移判定为 0，但起手 y 保留
    page.onTouchCancel({})
    assert.equal(page.page, 2)
    assert.equal(page._swipeStartY, 300, 'touchcancel 后应保留起手 y')
    assert.equal(page.onBackPress(), true, '翻页键以下系统返回仍被接管')
    timer.pending()
    assert.equal(page.page, 1, '取消手势后系统返回右滑应翻上一页')
    // 翻页键以上 touchcancel 同样保留起手 y，但 onBackPress 放行
    resetSwipe(page)
    page.onTouchStart({ changedTouches: [{ pageX: 40, pageY: 150 }] })
    page.onTouchCancel({})
    assert.equal(page.onBackPress(), false, '翻页键以上 touchcancel 应放行系统返回')
  } finally {
    globalThis.setTimeout = realSetTimeout
    globalThis.clearTimeout = realClearTimeout
  }
})

test('home.ux：根节点与单双栏列表均挂触摸事件，覆写 onBackPress 且支持双击页头退出', () => {
  const tpl = homeSrc.match(/<template>([\s\S]*?)<\/template>/)[1]
  assert.ok(/<div class="page"[^>]*@touchstart="onTouchStart"[^>]*@touchend="onTouchEnd"[^>]*@touchcancel="onTouchCancel"/.test(tpl))
  assert.ok(/<pagehead[^>]*@headtap="onHeadTap"/.test(tpl))
  // 单栏、双栏（grid 两列 & grid2）<list> 均须直接绑定触摸事件（Vela <list> 不冒泡）
  for (const pat of [
    /<list class="apps appsPg gridList[^"]*" if="\{\{ layoutReady && layout === 'grid' && !isThreeCol(?: && !isCircle)? \}\}"[^>]*@touchstart="onTouchStart"[^>]*@touchend="onTouchEnd"[^>]*@touchcancel="onTouchCancel"/,
    /<list class="apps appsPg gridList[^"]*" if="\{\{ layoutReady && layout === 'grid2' \}\}"[^>]*@touchstart="onTouchStart"[^>]*@touchend="onTouchEnd"[^>]*@touchcancel="onTouchCancel"/,
    /<list class="apps appsPg listApps[^"]*" if="\{\{ layoutReady && layout === 'list' \}\}"[^>]*@touchstart="onTouchStart"[^>]*@touchend="onTouchEnd"[^>]*@touchcancel="onTouchCancel"/
  ]) {
    assert.ok(pat.test(tpl), `缺少列表触摸绑定: ${pat}`)
  }
  assert.ok(homeSrc.includes('onBackPress() {'))
  assert.ok(homeSrc.includes('onHeadTap() {'))
  assert.ok(homeSrc.includes('homePaging.touchPoint('))
  assert.ok(homeSrc.includes('horizontalSwipeStep('))
  assert.ok(homeSrc.includes('homePaging.inSwipeRegion('))
  assert.ok(homeSrc.includes('SAFE.contentTop'))
  assert.ok(!homeSrc.includes('onSwipeBack'))
  const phSrc = fs.readFileSync(path.join(ROOT, 'src/components/PageHead.ux'), 'utf8')
  assert.ok(phSrc.includes("this.$emit('headtap')"))
})

test('touchPoint：优先使用 clientX/clientY 避开 Vela pageX/pageY 偏移，缺失时回退 pageX/pageY 与 touches', () => {
  // 模拟 Vela .today 卡片实测：clientY=130（翻页键以上），pageY=246（错误叠加了偏移）
  assert.deepEqual(touchPoint({ changedTouches: [{ clientX: 190, clientY: 130, pageX: 193, pageY: 246 }] }), { x: 190, y: 130 })
  // 模拟 Vela 右侧网格单元实测：clientX=190, pageX=296
  assert.deepEqual(touchPoint({ changedTouches: [{ clientX: 190, clientY: 300, pageX: 296, pageY: 303 }] }), { x: 190, y: 300 })
  // 缺少 clientX/clientY 时回退 pageX/pageY
  assert.deepEqual(touchPoint({ changedTouches: [{ pageX: 40, pageY: 300 }] }), { x: 40, y: 300 })
  // changedTouches 为空时回退 touches
  assert.deepEqual(touchPoint({ changedTouches: [], touches: [{ clientX: 50, clientY: 280 }] }), { x: 50, y: 280 })
  assert.equal(touchPoint({}), null)
  assert.equal(touchPoint(null), null)
})

test('行为：正常 touchend 后不再遗留 _swipeStartY 污染后续无坐标 onBackPress；500ms 内去重仍拦', () => {
  const items = trimToolItems(makeItems(24))
  const origNow = Date.now
  try {
    let now = 10000
    Date.now = () => now
    const timer = stubTimers()
    const page = makeHomePage()
    page.mountLayout('list', items, 'list|sig', false)
    resetSwipe(page)
    // 先左滑两次到第 3 页（clientX/clientY 路径），再验证右滑（上一页）
    page.onTouchStart({ changedTouches: [{ clientX: 190, clientY: 300 }] })
    page.onTouchEnd({ changedTouches: [{ clientX: 40, clientY: 304 }] })
    timer.pending()
    page.onTouchStart({ changedTouches: [{ clientX: 190, clientY: 300 }] })
    page.onTouchEnd({ changedTouches: [{ clientX: 40, clientY: 304 }] })
    timer.pending()
    assert.equal(page.page, 3)
    resetSwipe(page)
    page.onTouchStart({ changedTouches: [{ clientX: 40, clientY: 300 }] })
    page.onTouchEnd({ changedTouches: [{ clientX: 190, clientY: 304 }] })
    assert.equal(page.page, 2)
    assert.equal(page._swipeStartY, null, '正常 touchend 后应清空 _swipeStartY')
    // 同手势 100ms 后补发 onBackPress：500ms 去重窗内应拦截且不连翻
    now += 100
    assert.equal(page.onBackPress(), true, '500ms 去重窗内补发 onBackPress 应拦截')
    timer.pending()
    assert.equal(page.page, 2)
    // 超过 500ms 后的无坐标 onBackPress（方案 C）：放行系统退出
    now += 500
    assert.equal(page.onBackPress(), false, '超过去重窗的无坐标 onBackPress 应放行退出')
    // 若页面同时收到 <list> 和 <div class="page"> 冒泡的两次 touchend，只翻一次
    now += 500
    page.onTouchStart({ changedTouches: [{ clientX: 40, clientY: 300 }] })
    page.onTouchEnd({ changedTouches: [{ clientX: 190, clientY: 304 }] })
    page.onTouchEnd({ changedTouches: [{ clientX: 190, clientY: 304 }] })
    assert.equal(page.page, 1, '重复 touchend 不得连翻')
  } finally {
    Date.now = origNow
    globalThis.setTimeout = realSetTimeout
    globalThis.clearTimeout = realClearTimeout
  }
})

test('行为：顶部时间区域双击退出，单击不退出、超时重新计次、滑后守卫期间忽略', () => {
  const origNow = Date.now
  try {
    let now = 20000
    Date.now = () => now
    globalThis.__bbTestTerminateCount = 0
    const page = makeHomePage()
    page.mountLayout('grid', trimToolItems(makeItems(16)), 'grid|sig', false)
    resetSwipe(page)
    assert.ok(HEAD_EXIT_DOUBLE_TAP_MS >= 300 && HEAD_EXIT_DOUBLE_TAP_MS <= 600)
    // 单击不退出
    page.onHeadTap()
    assert.equal(globalThis.__bbTestTerminateCount, 0)
    // 超过窗口再点只算新一次单击，不退出
    now += HEAD_EXIT_DOUBLE_TAP_MS + 10
    page.onHeadTap()
    assert.equal(globalThis.__bbTestTerminateCount, 0)
    // 窗口内再点：触发退出
    now += 200
    page.onHeadTap()
    assert.equal(globalThis.__bbTestTerminateCount, 1)
    assert.equal(page._headTapAt, 0)
    // 滑后守卫期间的点按不计入双击退出
    page._swipeGuardAt = now
    now += 100
    page.onHeadTap()
    now += 100
    page.onHeadTap()
    assert.equal(globalThis.__bbTestTerminateCount, 1, '滑后守卫期间不应触发退出')
  } finally {
    Date.now = origNow
  }
})

console.log(`\n${passed} passed, ${failed} failed`)
if (failed > 0) process.exit(1)
