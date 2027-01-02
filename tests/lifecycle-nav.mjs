// node tests/lifecycle-nav.mjs
//
// 生命周期身份/代次 + 导航失败回滚 + 时钟订阅收口：
//   - 每次 onShow 发唯一 id 与递增代次；旧页 onHide 延迟/缺失时不得再导航
//   - 路由层拒绝非当前页/过期代次的导航（调用方归属 + 显式 owner）
//   - 原生 push/replace/back throw 或 fail 回调时回滚帧栈/胶囊/pending
//   - 保留 1.5s 异常重试窗口
//   - 重复 onShow（无 onHide）时钟订阅去重；onHide/onDestroy 清理
import { register } from 'node:module'
import assert from 'node:assert/strict'
import { test } from 'node:test'

register(new URL('./fixtures/vela-loader.mjs', import.meta.url))

const native = (await import('@system.router')).default
const host = await import('../src/utils/pageLifeHost.js')
const pageLife = await import('../src/utils/pageLife.js')
const life = pageLife.default
const router = (await import('../src/utils/router.js')).default
const nav = (await import('../src/utils/navStore.js')).default
const clock = (await import('../src/utils/clock.js')).default

globalThis.__bb = {
  kv: { get: (k, d) => d },
  router,
  clock
}

function makePage(path, hooks = {}) {
  const page = life(Object.assign({ data: { awake: true } }, hooks))
  page.$page = { path }
  page.$valid = true
  return page
}

function reset() {
  router.dispose()
  clock.dispose()
  native.getLength = () => 1
  native.push = () => {}
  native.replace = () => {}
  native.back = () => {}
}

test('每次 onShow 发唯一身份与递增代次，旧页代次过期', () => {
  reset()
  const a = makePage('/pages/a')
  const b = makePage('/pages/b')
  a.onShow()
  const ca = host.current()
  assert.equal(ca.page, a)
  assert.ok(ca.id, '页面有唯一 id')
  const ga = ca.gen
  b.onShow()
  const cb = host.current()
  assert.equal(cb.page, b)
  assert.notEqual(cb.id, ca.id, '不同页 id 不同')
  assert.ok(cb.gen > ga, '代次递增')
  assert.equal(host.isCurrent(a), false, '旧页已非当前')
  assert.equal(host.isCurrent(a, ga), false, '旧页旧代次被拒')
  assert.equal(host.isCurrent(b, cb.gen), true)
  // 同一页再次显示：新代次，旧代次失效
  a.onShow()
  assert.ok(host.current().gen > cb.gen)
  assert.equal(host.isCurrent(a, ga), false)
  assert.equal(pageLife.isCurrent(host.current().page, host.current().gen), true)
  assert.equal(typeof pageLife.current().id, 'string')
})

test('旧页 onHide 延迟/缺失时，迟到点击的导航被路由层拒绝', () => {
  reset()
  const calls = []
  native.getLength = () => 2
  native.push = ({ uri }) => calls.push(uri)
  const a = makePage('/pages/a', { go() { router.push('/pages/b') } })
  const b = makePage('/pages/b')
  a.onShow()
  a.go()
  assert.deepEqual(calls, ['/pages/b'], '当前页可正常跳转')
  // 新页显示后，a 的 onHide 延迟/缺失：a 仍是「已知页」但已非当前
  b.onShow()
  a.go()
  assert.deepEqual(calls, ['/pages/b'], '旧页迟到点击不得再跳转')
  // 延迟到达的 onHide 也不改变结果
  a.onHide()
  a.go()
  assert.deepEqual(calls, ['/pages/b'])
  // 显式 owner 同样按当前页校验
  assert.equal(router.push('/pages/c', {}, a), false, '过期 owner 被拒')
  assert.equal(router.push('/pages/c', {}, b), true, '当前 owner 放行')
  assert.deepEqual(calls, ['/pages/b', '/pages/c'])
})

test('重复 onShow（无 onHide）时钟订阅只留一份，onHide/onDestroy 清理', () => {
  reset()
  const p = makePage('/pages/p', {
    onShow() {
      this._ck = () => {}
      clock.sub(this._ck)
    },
    onHide() {
      if (this._ck) { clock.unsub(this._ck); this._ck = null }
    }
  })
  p.onShow()
  assert.equal(clock.count(), 1)
  p.onShow()
  assert.equal(clock.count(), 1, '重复 show 不叠加订阅')
  p.onHide()
  assert.equal(clock.count(), 0, 'hide 清理')

  const q = makePage('/pages/q', {
    onShow() {
      this._ck = () => {}
      clock.sub(this._ck)
    }
  })
  q.onShow()
  assert.equal(clock.count(), 1)
  q.onDestroy()
  assert.equal(clock.count(), 0, '漏调 onHide 时 onDestroy 兜底')
  assert.equal(host.current(), null, '销毁后当前页引用解除')
})

test('旧页漏 onHide 被新页覆盖时，时钟订阅随之释放', () => {
  reset()
  const a = makePage('/pages/a', {
    onShow() {
      this._ck = () => {}
      clock.sub(this._ck)
    }
  })
  const b = makePage('/pages/b')
  a.onShow()
  assert.equal(clock.count(), 1)
  b.onShow()
  assert.equal(clock.count(), 0, '覆盖即释放，不等延迟的 onHide')
  // 延迟到达的 onHide 不重复退订、也不复活订阅
  a.onHide()
  assert.equal(clock.count(), 0)
})

test('clock owner 去重与 unsubOwner', () => {
  reset()
  const owner = {}
  const f1 = () => {}
  const f2 = () => {}
  clock.sub(f1, owner)
  clock.sub(f2, owner)
  assert.equal(clock.count(), 1, '同一 owner 只留最新')
  clock.unsubOwner(owner)
  assert.equal(clock.count(), 0)
  clock.sub(f1)
  clock.sub(f1)
  assert.equal(clock.count(), 1, '同函数重复订阅只生效一次')
  clock.unsub(f1)
  assert.equal(clock.count(), 0)
})

test('自动时钟：声明 clock 字段的页面由 pageLifeHost 统一订阅', () => {
  reset()
  const p = makePage('/pages/auto', { data: { awake: true, clock: '--:--' } })
  p.onShow()
  assert.equal(clock.count(), 1, 'onShow 订阅时钟')
  assert.match(String(p.clock), /^\d{2}:\d{2}$/, '显示即拿到当前时间')
  p.onShow()
  assert.equal(clock.count(), 1, '重复 onShow 不叠加订阅')
  p.onHide()
  assert.equal(clock.count(), 0, 'onHide 退订')

  const q = makePage('/pages/auto2', { data: { awake: true, clock: '--:--' } })
  q.onShow()
  q.onDestroy()
  assert.equal(clock.count(), 0, 'onDestroy 退订')
})

test('自动时钟：旧页被新页覆盖即退订，不等延迟的 onHide', () => {
  reset()
  const a = makePage('/pages/a', { data: { awake: true, clock: '--:--' } })
  const b = makePage('/pages/b')
  a.onShow()
  assert.equal(clock.count(), 1)
  b.onShow()
  assert.equal(clock.count(), 0, '覆盖后旧页自动时钟已退订')
})

test('clockAuto:false 关掉自动时钟，页面自有 _ck 订阅照常工作', () => {
  reset()
  const p = makePage('/pages/manual', {
    clockAuto: false,
    data: { awake: true, clock: '--:--', _ck: null },
    onShow() {
      if (this._ck) { clock.unsub(this._ck); this._ck = null }
      this._ck = () => {}
      clock.sub(this._ck)
    },
    onHide() {
      if (this._ck) { clock.unsub(this._ck); this._ck = null }
    }
  })
  p.onShow()
  assert.equal(clock.count(), 1, '页面自有订阅生效')
  assert.equal(p.__bbAutoClock, undefined, '自动时钟未接管该页（页面自行管理 clock 字段）')
  p.onShow()
  assert.equal(clock.count(), 1, '重复 onShow 不叠加')
  p.onHide()
  assert.equal(clock.count(), 0, 'onHide 退订自有订阅')
})

test('原生 push throw 时回滚帧栈并唤醒被 preNap 的页面', () => {
  reset()
  nav.reset('/pages/home')
  nav.pushFrame('/pages/a')
  const a = makePage('/pages/a')
  a.onShow()
  native.getLength = () => 3
  native.push = () => {}
  router.push('/pages/b')
  assert.equal(a.awake, false, '深栈跳转先卸当前页 UI')
  const before = JSON.stringify(nav.backup())
  host.endNavigation()
  native.push = () => { throw new Error('busy') }
  assert.equal(router.push('/pages/b'), false)
  assert.equal(JSON.stringify(nav.backup()), before, '帧栈回滚到动作前')
  assert.equal(nav.current().route, '/pages/b', '失败跳转没有再推进帧栈')
  assert.equal(a.awake, true, '失败路径唤醒原页面')
})

test('原生 push fail 回调时异步回滚帧栈', () => {
  reset()
  nav.reset('/pages/home')
  nav.pushFrame('/pages/a')
  const a = makePage('/pages/a')
  a.onShow()
  native.getLength = () => 2
  let fail
  native.push = (opts) => { fail = opts.fail }
  router.push('/pages/b')
  assert.equal(nav.current().route, '/pages/b', '动作后帧栈先推进')
  fail()
  assert.equal(nav.current().route, '/pages/a', 'fail 回调后回滚')
  assert.equal(a.awake, true)
})

test('原生 replace/back throw 时回滚帧栈与胶囊', () => {
  reset()
  nav.reset('/pages/home')
  nav.pushFrame('/pages/a')
  const a = makePage('/pages/a')
  a.onShow()
  native.replace = () => { throw new Error('no replace') }
  assert.equal(router.replace('/pages/b'), false)
  assert.equal(nav.current().route, '/pages/a')

  native.getLength = () => 2
  native.back = () => { throw new Error('no back') }
  assert.equal(router.back(), false)
  assert.equal(nav.current().route, '/pages/a', 'back 失败不提前弹帧')

  // 冻结父页路径：replace 失败保留冻结帧与胶囊，pending 清掉
  const frozen = nav.freezeCurrent({ draft: 'x' })
  nav.pushFrame('/pages/b')
  const b = makePage('/pages/b')
  b.onShow()
  native.replace = () => { throw new Error('no thaw') }
  assert.equal(router.back(), false)
  assert.equal(nav.current().route, '/pages/b')
  assert.equal(nav.previous().frozen, true, '冻结状态恢复')
  assert.equal(nav.takePending('/pages/a'), null, 'pending 回滚清空')
  assert.equal(nav.backup().capsules[frozen.id].state.draft, 'x', '胶囊恢复')
})

test('保留 1.5s 异常重试窗口', t => {
  reset()
  const calls = []
  let now = 10000
  t.mock.method(Date, 'now', () => now)
  nav.reset('/pages/home')
  nav.pushFrame('/pages/a')
  const a = makePage('/pages/a')
  a.onShow()
  native.getLength = () => 2
  native.push = ({ uri }) => calls.push(uri)
  router.push('/pages/b')
  router.push('/pages/c')
  assert.deepEqual(calls, ['/pages/b'], '窗口内重复导航被拦截')
  now += 1500
  router.push('/pages/c')
  assert.deepEqual(calls, ['/pages/b', '/pages/c'], '过期后可重试')
})

test('延迟返回 timer 与页面引用随 onHide/onDestroy 清理', () => {
  reset()
  const p = makePage('/pages/p')
  p.onShow()
  host.preNap(3)
  assert.equal(p.awake, false)
  assert.equal(globalThis.__bbPageLife.stack.length, 1)
  p.onHide()
  assert.equal(globalThis.__bbPageLife.stack.length, 0, 'hide 清栈与唤醒定时器')
  assert.equal(host.currentFrame(), null)

  const q = makePage('/pages/q')
  q.onShow()
  host.preNap(3)
  q.onDestroy()
  assert.equal(globalThis.__bbPageLife.stack.length, 0, 'destroy 清栈与唤醒定时器')
  assert.equal(host.currentFrame(), null)
})

test('栈上限与浅栈不睡契约不变（band10 常规 3 页驻留）', () => {
  reset()
  assert.equal(router.length(), 1)
  nav.reset('/pages/home')
  nav.pushFrame('/pages/a')
  const a = makePage('/pages/a')
  a.onShow()
  host.preNap(1)
  assert.equal(a.awake, true, '浅栈 1 不睡')
  host.preNap(2)
  assert.equal(a.awake, true, '浅栈 2 不睡')
  host.preNap(3)
  assert.equal(a.awake, false, '深栈（>=3）小睡')
  host.wakePrevious()
  assert.equal(a.awake, true)
})

test('显示代次接入路由拒绝：旧代次 token 被拒，新代次放行', () => {
  reset()
  nav.reset('/pages/home')
  nav.pushFrame('/pages/a')
  const a = makePage('/pages/a')
  a.onShow()
  const genA = host.current().gen
  const calls = []
  native.getLength = () => 2
  native.push = ({ uri }) => calls.push(uri)
  assert.equal(router.push('/pages/b', {}, { page: a, gen: genA - 1 }), false, '上一轮代次被拒')
  assert.deepEqual(calls, [])
  assert.equal(router.push('/pages/b', {}, { page: a, gen: genA }), true, '当前代次放行')
  assert.deepEqual(calls, ['/pages/b'])
  // 同一 VM 重复 onShow：旧代次闭包被拒，新代次放行
  host.endNavigation()
  a.onShow()
  const genA2 = host.current().gen
  assert.ok(genA2 > genA, '重复 show 代次递增')
  assert.equal(router.push('/pages/c', {}, { page: a, gen: genA }), false, '旧代次闭包被拒')
  assert.equal(router.push('/pages/c', {}, { page: a, gen: genA2 }), true)
})

test('组件返回带归属：旧页组件被拒，当前页组件放行', () => {
  reset()
  nav.reset('/pages/home')
  nav.pushFrame('/pages/a')
  const a = makePage('/pages/a')
  a.onShow()
  nav.pushFrame('/pages/b')
  const b = makePage('/pages/b')
  b.onShow()
  const calls = []
  native.getLength = () => 2
  native.back = () => calls.push('back')
  assert.equal(router.back({ $page: { path: '/pages/a' } }), false, '旧页组件返回被拒')
  assert.deepEqual(calls, [])
  assert.equal(router.back({ $page: { path: '/pages/b' } }), true, '当前页组件返回放行')
  assert.deepEqual(calls, ['back'])
})

test('runNative 对 router.back 使用无参调用（Vela 官方签名）', () => {
  reset()
  nav.reset('/pages/home')
  nav.pushFrame('/pages/a')
  const a = makePage('/pages/a')
  a.onShow()
  native.getLength = () => 2
  let argCount = -1
  native.back = function () { argCount = arguments.length }
  assert.equal(router.back(), true)
  assert.equal(argCount, 0, 'back 不得携带 success/fail 参数')
})

test('onShow 内发起跳转不被代次校验误拒', () => {
  reset()
  nav.reset('/pages/home')
  nav.pushFrame('/pages/a')
  const calls = []
  native.getLength = () => 2
  native.push = ({ uri }) => calls.push(uri)
  const a = makePage('/pages/a', {
    onShow() { router.push('/pages/b') }
  })
  a.onShow()
  assert.deepEqual(calls, ['/pages/b'])
})

test('router.backTo：直邻无参 back、跨层 {path} back、缺失/冻结兜底 replace 与 throw 回滚', () => {
  reset()
  const calls = []
  nav.reset('/pages/home')
  nav.pushFrame('/pages/notebook/list')
  nav.pushFrame('/pages/notebook/show', { name: 'A' })
  nav.pushFrame('/pages/notebook/edit', { name: 'A' })
  const edit = makePage('/pages/notebook/edit')
  edit.onShow()
  native.getPages = () => [
    { name: 'home', path: '/pages/home' },
    { name: 'list', path: '/pages/notebook/list' },
    { name: 'show', path: '/pages/notebook/show' },
    { name: 'edit', path: '/pages/notebook/edit' }
  ]
  native.back = function (opts) { calls.push(opts === undefined ? 'back()' : ['back', opts.path]) }
  native.replace = (opts) => calls.push(['replace', opts.uri])

  assert.equal(router.backTo('/pages/notebook/list', edit), true)
  assert.deepEqual(calls, [['back', '/pages/notebook/list']])
  assert.equal(nav.current().route, '/pages/notebook/list')
  assert.equal(globalThis.__bbNavStore.frames.length, 2, '跨层回退后中间 show/edit 已弹出')

  // 直邻目标（如 show 删除笔记）走无参 back()
  calls.length = 0
  nav.pushFrame('/pages/notebook/show', { name: 'B' })
  const show = makePage('/pages/notebook/show')
  show.onShow()
  native.getPages = () => [
    { name: 'home', path: '/pages/home' },
    { name: 'list', path: '/pages/notebook/list' },
    { name: 'show', path: '/pages/notebook/show' }
  ]
  assert.equal(router.backTo('/pages/notebook/list', show), true)
  assert.deepEqual(calls, ['back()'])
  assert.equal(globalThis.__bbNavStore.frames.length, 2)

  // 原生栈无目标页但虚拟栈有冻结目标页 → pending + thaw + replace
  calls.length = 0
  const listFrame = nav.freezeCurrent({ page: 2 })
  nav.pushFrame('/pages/notebook/edit', { name: 'C' })
  const edit2 = makePage('/pages/notebook/edit')
  edit2.onShow()
  native.getPages = () => [
    { name: 'home', path: '/pages/home' },
    { name: 'edit', path: '/pages/notebook/edit' }
  ]
  assert.equal(router.backTo('/pages/notebook/list', edit2), true)
  assert.deepEqual(calls, [['replace', '/pages/notebook/list']])
  assert.equal(listFrame.frozen, false)
  assert.deepEqual(nav.takePending('/pages/notebook/list'), { page: 2 })

  // back throw 时回滚虚拟帧栈
  nav.pushFrame('/pages/notebook/show', { name: 'D' })
  nav.pushFrame('/pages/notebook/edit', { name: 'D' })
  const edit3 = makePage('/pages/notebook/edit')
  edit3.onShow()
  native.getPages = () => [
    { name: 'home', path: '/pages/home' },
    { name: 'list', path: '/pages/notebook/list' },
    { name: 'show', path: '/pages/notebook/show' },
    { name: 'edit', path: '/pages/notebook/edit' }
  ]
  const before = JSON.stringify(nav.backup())
  native.back = () => { throw new Error('back fail') }
  assert.equal(router.backTo('/pages/notebook/list', edit3), false)
  assert.equal(JSON.stringify(nav.backup()), before)
  delete native.getPages
})

test('pageLifeHost：冻结帧恢复先于页面 onShow 执行，避免 loaded=false 误重读盘', () => {
  reset()
  nav.reset('/pages/home')
  nav.pushFrame('/pages/notebook/edit', { name: 'A' })
  const f = nav.freezeCurrent({ title: 'draft', body: 'unsaved', loaded: true })
  nav.pushFrame('/pages/input')
  nav.setPending(f)
  nav.popFrame()
  nav.thaw(f)

  let loadedAtShow = null
  let titleAtShow = null
  let bodyAtShow = null
  const edit = makePage('/pages/notebook/edit', {
    data: { awake: true, title: '', body: '', loaded: false },
    onShow() {
      loadedAtShow = this.loaded
      titleAtShow = this.title
      bodyAtShow = this.body
    }
  })
  edit.title = ''
  edit.body = ''
  edit.loaded = false
  edit.onShow()
  assert.equal(loadedAtShow, true, 'onShow 时 loaded 应已从胶囊恢复')
  assert.equal(titleAtShow, 'draft')
  assert.equal(bodyAtShow, 'unsaved')
})
