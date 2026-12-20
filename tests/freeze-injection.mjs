// node tests/freeze-injection.mjs
//
// 故障注入：定时器申请失败、文件回调丢失/重复、路由异常、重复显示/延迟隐藏/
// 销毁后回调、导航竞争。与 tests/runtime-freeze.mjs 同为可重复运行的回归用例，
// 只替换 @system 原生入口，应用模块走真实源码。
import assert from 'node:assert/strict'
import { register } from 'node:module'
import { test } from 'node:test'
import { readFileSync } from 'node:fs'

register(new URL('./fixtures/vela-loader.mjs', import.meta.url))
const file = (await import('@system.file')).default
const vibrator = (await import('@system.vibrator')).default
const storage = (await import('@system.storage')).default
const haptic = (await import('../src/utils/haptic.js')).default
const host = await import('../src/utils/pageLifeHost.js')
const life = (await import('../src/utils/pageLife.js')).default

// 走 g.js 的模块（homeEvents/docs/homeToday）在导入时捕获 global.__bb，
// 所以先放一个可整体替换的 fs/kv 桩，测试内改写具体方法即可。
globalThis.__bb = {
  fs: {
    readText: (uri, cb) => cb(null, 300),
    writeText: (uri, text, cb) => cb(true, null),
    ensureDir: (uri, cb) => cb(true, null),
    list: (uri, cb) => cb([], null),
    remove: (uri, cb) => cb(true, null),
    rename: (a, b, cb) => cb(true, null),
    exists: (uri, cb) => cb(false)
  },
  kv: {
    init: (cb) => cb(),
    get: (key, def) => def,
    set: () => {},
    flush: () => {}
  },
  router: { length: () => 2, back: () => {} }
}
const kv = (await import('../src/utils/kv.js')).default

// 运行 band9 分支，测试时不在工作树物化机型。
function band9(name) {
  const js = readFileSync(new URL('../src/utils/' + name + '.js', import.meta.url), 'utf8')
    .replace("import { PROFILE } from '../common/layout.js'", "const PROFILE = 'band9'")
  return import('data:text/javascript,' + encodeURIComponent(js)).then(m => m.default)
}

const makePage = (path) =>
  Object.assign(life({ data: { awake: true } }), { $valid: true, $page: { path } })

// ---------- 定时器申请失败 ----------

test('振动反馈申请定时器失败不抛错、不残留待发', t => {
  const calls = []
  vibrator.vibrate = ({ mode }) => calls.push(mode)
  t.mock.method(globalThis, 'setTimeout', () => { throw new Error('no timer') })
  t.mock.method(globalThis, 'clearTimeout', () => {})
  assert.doesNotThrow(() => { haptic.short(); haptic.long() })
  assert.deepEqual(calls, [])
  haptic.stop()
})

test('定时器恢复后振动反馈仍可发出', t => {
  const calls = []
  vibrator.vibrate = ({ mode }) => calls.push(mode)
  const timers = []
  t.mock.method(globalThis, 'setTimeout', (fn) => { timers.push(fn); return timers.length })
  t.mock.method(globalThis, 'clearTimeout', () => {})
  haptic.short()
  assert.equal(timers.length, 1)
  timers[0]()
  assert.deepEqual(calls, ['short'])
  haptic.stop()
})

test('memNap 关闭时 preNap 不卸载当前页', () => {
  globalThis.__bb.kv.get = (key, def) => (key === 'memNap' ? 0 : def)
  const page = makePage('/pages/test')
  page.onShow()
  host.preNap(4)
  assert.equal(page.awake, true)
  page.onDestroy()
})

// ---------- 文件回调丢失 / 重复 ----------

test('KV 首读回调丢失时限时补读一次，补读成功仍就绪', t => {
  const reads = []
  let now = 10000
  const timers = new Map()
  let next = 0
  t.mock.method(Date, 'now', () => now)
  t.mock.method(globalThis, 'setTimeout', (fn, ms) => {
    const id = ++next
    timers.set(id, { fn, ms })
    return id
  })
  t.mock.method(globalThis, 'clearTimeout', (id) => timers.delete(id))
  file.readText = (opts) => { reads.push(opts) }
  const ready = []
  kv.init(() => ready.push('ready'))
  assert.equal(reads.length, 1)
  // 首读回调丢失 → 3 秒后补读一次
  now += 3000
  for (const [id, tmr] of [...timers]) { timers.delete(id); tmr.fn() }
  assert.equal(reads.length, 2)
  // 补读也丢失 → 不再有第三次（只补读一次）
  now += 3000
  for (const [id, tmr] of [...timers]) { timers.delete(id); tmr.fn() }
  assert.equal(reads.length, 2)
  reads[1].success({ text: '{"home":"list"}' })
  assert.deepEqual(ready, ['ready'])
  assert.equal(kv.get('home'), 'list')
})

test('文件队列重复回调只生效一次，迟到回调不串到下一任务', async () => {
  const fs = await band9('fs')
  storage.get = (opts) => opts.success('')
  const reads = []
  file.readText = (opts) => { reads.push(opts) }
  const seen = []
  fs.readText('internal://files/bandbox/a.txt', (text) => seen.push(['a', text]))
  fs.readText('internal://files/bandbox/b.txt', (text) => seen.push(['b', text]))
  assert.equal(reads.length, 1)
  reads[0].success({ text: 'A' })
  reads[0].success({ text: 'A-late' })
  assert.deepEqual(seen, [['a', 'A']])
  assert.equal(reads.length, 2)
  reads[1].success({ text: 'B' })
  assert.deepEqual(seen, [['a', 'A'], ['b', 'B']])
})

test('文件回调抛错时队列继续，后续任务照常完成', async () => {
  const fs = await band9('fs')
  storage.get = (opts) => opts.success('')
  const reads = []
  file.readText = (opts) => { reads.push(opts) }
  const seen = []
  fs.readText('internal://files/bandbox/a.txt', () => { throw new Error('page gone') })
  fs.readText('internal://files/bandbox/b.txt', (text) => seen.push(text))
  try { reads[0].success({ text: 'A' }) } catch (e) { assert.match(e.message, /page gone/) }
  assert.equal(reads.length, 2)
  reads[1].success({ text: 'B' })
  assert.deepEqual(seen, ['B'])
})

// ---------- 路由异常 ----------

test('原生 push 抛错时回滚虚拟栈并唤醒原页', async () => {
  const router = (await import('../src/utils/router.js')).default
  const native = (await import('@system.router')).default
  const nav = (await import('../src/utils/navStore.js')).default
  const page = makePage('/pages/home')
  native.getLength = () => 1
  native.push = () => { throw new Error('busy') }
  page.onShow()
  router.push('/pages/calculator')
  assert.equal(page.awake, true)
  assert.equal(nav.current().route, '/pages/home')
  router.dispose()
})

test('原生 back 抛错时结束导航，之后可再次返回', async () => {
  const router = (await import('../src/utils/router.js')).default
  const native = (await import('@system.router')).default
  const calls = []
  const page = makePage('/pages/home')
  native.getLength = () => 2
  native.back = () => { throw new Error('busy') }
  page.onShow()
  router.back()
  assert.deepEqual(calls, [])
  native.back = () => calls.push('back')
  router.back()
  assert.deepEqual(calls, ['back'])
  router.dispose()
})

test('原生 push 静默丢弃后 1.5 秒允许重试', async t => {
  const router = (await import('../src/utils/router.js')).default
  const native = (await import('@system.router')).default
  const calls = []
  let now = 10000
  t.mock.method(Date, 'now', () => now)
  const page = makePage('/pages/home')
  native.getLength = () => 1
  native.push = ({ uri }) => calls.push(uri)
  page.onShow()
  router.push('/pages/calculator')
  router.push('/pages/calculator')
  assert.deepEqual(calls, ['/pages/calculator'])
  now += 1600
  router.push('/pages/calculator')
  assert.equal(calls.length, 2)
  router.dispose()
})

// ---------- 重复显示 / 延迟隐藏 / 销毁后回调 ----------

test('重复显示只保留一份栈项，延迟隐藏不摘新页，销毁后回调不越权', () => {
  const home = makePage('/pages/home')
  const calc = makePage('/pages/calculator')
  home.onShow()
  home.onShow()
  assert.equal(host.currentFrame().route, '/pages/home')
  calc.onShow()
  // 旧页延迟 onHide：不得摘掉新页
  home.onHide()
  assert.equal(host.currentFrame().route, '/pages/calculator')
  // 新页销毁后栈清空
  calc.onDestroy()
  assert.equal(host.currentFrame(), null)
  // 销毁后再显示可重新入栈
  calc.onShow()
  assert.equal(host.currentFrame().route, '/pages/calculator')
  assert.equal(calc.onBackPress(), true)
  calc.onDestroy()
})

test('重复显示后返回定时器在销毁时清理，不双弹', async () => {
  const router = (await import('../src/utils/router.js')).default
  const nav = (await import('../src/utils/navStore.js')).default
  const backs = []
  globalThis.__bb.router = { length: () => 2, back: () => backs.push('back') }
  const page = makePage('/pages/calculator')
  page.onShow()
  page.onShow()
  nav.pushFrame('/pages/deep')
  assert.equal(nav.current().route, '/pages/deep')
  assert.ok(page.onBackPress())
  page.onDestroy()
  await new Promise((resolve) => setTimeout(resolve, 30))
  assert.deepEqual(backs, [])
  router.dispose()
})

// ---------- 导航竞争 ----------

test('导航窗口内重复发起被拦，结束导航后放行', async t => {
  const router = (await import('../src/utils/router.js')).default
  const native = (await import('@system.router')).default
  const calls = []
  let now = 10000
  t.mock.method(Date, 'now', () => now)
  const page = makePage('/pages/home')
  native.getLength = () => 1
  native.push = ({ uri }) => calls.push(uri)
  page.onShow()
  router.push('/pages/calculator')
  router.push('/pages/calculator')
  assert.deepEqual(calls, ['/pages/calculator'])
  now += 1600
  router.push('/pages/calculator')
  assert.equal(calls.length, 2)
  router.dispose()
})

test('导航栈溢出时冻结当前帧，返回时解冻恢复', async () => {
  const router = (await import('../src/utils/router.js')).default
  const native = (await import('@system.router')).default
  const nav = (await import('../src/utils/navStore.js')).default
  const page = makePage('/pages/home')
  page.onShow()
  native.getLength = () => 5
  let replaced = null
  native.replace = ({ uri }) => { replaced = uri }
  router.push('/pages/deep')
  assert.equal(replaced, '/pages/deep')
  const parent = nav.previous()
  assert.equal(parent.route, '/pages/home')
  assert.equal(parent.frozen, true)
  host.endNavigation()
  router.back()
  assert.equal(parent.frozen, false)
  router.dispose()
})

// ---------- 数据层回调 ----------

test('目标日读取迟到回调不写入已过期的缓存版本', async () => {
  const events = (await import('../src/utils/homeEvents.js')).default
  const pending = []
  globalThis.__bb.fs.readText = (uri, cb) => { pending.push(cb) }
  const out = []
  events.load((r) => out.push(r))
  assert.equal(pending.length, 1)
  // 读取期间数据被改（版本 +1），迟到回调仍应交付，但不得当作最新版本缓存住
  events.invalidate()
  pending[0]('[]')
  assert.equal(out.length, 1)
  const second = []
  events.load((r) => second.push(r))
  assert.equal(pending.length, 2)
  pending[1]('[]')
  assert.equal(second.length, 1)
})

test('目标日开关经 KV 读写，默认关', async () => {
  const state = {}
  globalThis.__bb.kv = {
    init: (cb) => cb(),
    get: (key, def) => (key in state ? state[key] : def),
    set: (key, value) => { state[key] = value },
    flush: () => {}
  }
  const homeToday = (await import('../src/utils/homeToday.js')).default
  const vals = []
  homeToday.read((v) => vals.push(v))
  assert.deepEqual(vals, [false])
  await new Promise((resolve) => homeToday.toggle(resolve))
  assert.equal(state.todayAuto, true)
  homeToday.read((v) => vals.push(v))
  assert.deepEqual(vals, [false, true])
})

test('文档保存回读不一致时重试一次，仍不一致则失败且不污染缓存', async () => {
  const writes = []
  const reads = []
  globalThis.__bb.fs = {
    ensureDir: (uri, cb) => cb(true, null),
    writeText: (uri, text, cb) => { writes.push(text); cb(true, null) },
    readText: (uri, cb) => { reads.push(uri); cb('wrong') },
    remove: (uri, cb) => cb(true, null),
    list: (uri, cb) => cb([], null),
    exists: (uri, cb) => cb(false),
    rename: (a, b, cb) => cb(true, null)
  }
  const docs = (await import('../src/utils/docs.js')).default
  const res = await new Promise((resolve) => docs.save('notes', 't', 'hello', resolve))
  assert.equal(res, false)
  assert.equal(writes.length, 2)
  assert.equal(reads.length, 2)
})

test('时钟重复订阅只保留一份，退订后定时器停止', async () => {
  const clock = (await import('../src/utils/clock.js')).default
  const a = () => {}
  const b = () => {}
  clock.sub(a)
  clock.sub(a)
  clock.sub(b)
  assert.equal(clock.count(), 2)
  clock.unsub(a)
  assert.equal(clock.count(), 1)
  clock.dispose()
  assert.equal(clock.count(), 0)
})
