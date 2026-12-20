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
import { fileURLToPath } from 'node:url'
import assert from 'node:assert/strict'

import pager from '../src/utils/pager.js'
import paging, {
  PAGE_COALESCE_MS,
  buildPrefsSignature,
  buildGridPlan,
  pageItems,
  pagingStep,
  pagingCancel,
  trimToolItems,
  trimCatItems
} from '../src/utils/homePaging.js'

const __dirname = path.dirname(fileURLToPath(import.meta.url))
const ROOT = path.resolve(__dirname, '..')
const homeSrc = fs.readFileSync(path.join(ROOT, 'src/pages/home/home.ux'), 'utf8')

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
  assert.ok(!gridBlock.includes('this.gridRows = []'), 'grid 分支仍先清空 gridRows')
  assert.ok(gridBlock.includes('this.gridRows = plan.rows'), 'grid 分支未一次赋值 rows')
  assert.ok(gridBlock.includes('this.gridTail1 = plan.tail1'), 'grid 分支未赋值 tail1')
  assert.ok(gridBlock.includes('this.gridTail2 = plan.tail2'), 'grid 分支未赋值 tail2')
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
  assert.equal((tpl.match(/@click="prevPage"/g) || []).length, 1)
  assert.equal((tpl.match(/@click="nextPage"/g) || []).length, 1)
  const forItems = (tpl.match(/<list-item\b[^>]*>/g) || []).filter((t) => /\bfor=/.test(t))
  assert.equal(forItems.length, 5)
  for (const fi of forItems) assert.ok(/\btid="(id|rowKey)"/.test(fi), `缺少 tid: ${fi}`)
  assert.ok(tpl.includes('gridTail1') && tpl.includes('gridTail2'))
  assert.ok(tpl.includes("layout === 'cat'"))
})

console.log(`\n${passed} passed, ${failed} failed`)
if (failed > 0) process.exit(1)
