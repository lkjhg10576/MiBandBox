// node tests/runtime-freeze.mjs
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

// 运行 band9 分支，测试时不在工作树物化机型。
function band9(name) {
  const js = readFileSync(new URL('../src/utils/' + name + '.js', import.meta.url), 'utf8')
    .replace("import { PROFILE } from '../common/layout.js'", "const PROFILE = 'band9'")
  return import('data:text/javascript,' + encodeURIComponent(js)).then(m => m.default)
}

test('普通触感让出当前点击，连点只排一次，关掉或过期不再补发', t => {
  const calls = [], timers = []
  let now = 10000
  t.mock.method(Date, 'now', () => now)
  t.mock.method(globalThis, 'setTimeout', fn => timers.push(fn))
  t.mock.method(globalThis, 'clearTimeout', () => {})
  vibrator.vibrate = ({mode}) => calls.push(mode)
  for (let i = 0; i < 100; i++) haptic.short()
  assert.equal(timers.length, 1)
  assert.deepEqual(calls, [])
  timers.shift()()
  haptic.short()
  haptic.rawLong()
  assert.deepEqual(calls, ['short', 'long'])
  assert.equal(timers.length, 0)
  now += 500
  haptic.short()
  haptic.setFeedback(false)
  haptic.setFeedback(true)
  timers.shift()()
  haptic.short()
  now += 500
  timers.shift()()
  assert.equal(calls.length, 2)
  haptic.stop()
})

test('定时器不足不卸载深层页面或吞掉系统返回，校时回拨后允许返回', t => {
  let backs = 0
  globalThis.__bb = { router: { length: () => 3, back() { backs++ } } }
  const page = life({ data: { awake: true } })
  page.$valid = true
  page.$page = {path: '/pages/test'}
  page.onShow()
  const timer = t.mock.method(globalThis, 'setTimeout', () => { throw new Error('no timer') })
  host.preNap(3)
  assert.equal(page.awake, true)
  assert.equal(page.onBackPress(), false)
  globalThis.__bbPageLife.lastBackAt = Date.now() + 60000
  let back
  timer.mock.mockImplementation(fn => { back = fn; return 1 })
  assert.equal(page.onBackPress(), true)
  back()
  assert.equal(backs, 1)
  page.onDestroy()
  host.dispose()
})

test('手环 9 旧页面回调抛错和重复返回不会堵塞文件队列', async () => {
  const fs = await band9('fs')
  const reads = [], seen = []
  storage.get = opts => opts.success('')
  file.readText = opts => reads.push(opts)
  const uri = 'internal://files/bandbox/events.json'
  fs.readText(uri, () => { throw new Error('page gone') })
  fs.readText(uri, text => seen.push(text))
  assert.equal(reads.length, 1)
  try { reads[0].success({text: ''}) } catch (e) { assert.match(e.message, /page gone/) }
  assert.equal(reads.length, 2)
  reads[0].fail({}, 300)
  reads[1].success({text: 'ok'})
  assert.deepEqual(seen, ['ok'])
})

test('KV 首读回调丢失时单次补读，等待期间的写入保留旧数据，迟到回调不重复生效', async t => {
  const kv = (await import('../src/utils/kv.js')).default
  const reads = [], writes = [], timers = new Map()
  let next = 0, ready = 0
  t.mock.method(globalThis, 'setTimeout', fn => { timers.set(++next, fn); return next })
  t.mock.method(globalThis, 'clearTimeout', id => timers.delete(id))
  file.readText = opts => reads.push(opts)
  file.writeText = opts => { writes.push(JSON.parse(opts.text)); opts.success() }
  kv.init(() => ready++)
  kv.init(() => ready++)
  kv.set('home', 'cat')
  kv.flush()
  assert.equal(writes.length, 0)
  for (const fn of [...timers.values()]) fn()
  assert.equal(reads.length, 2)
  reads[1].success({text: '{"home":"list","old":1}'})
  reads[0].success({text: '{"home":"grid","old":2}'})
  assert.equal(ready, 2)
  assert.deepEqual(writes, [{home:'cat', old:1}])
  assert.equal(kv.get('old'), 1)
})

test('离场旧页重复点击不会叠加路由，新页显示即解锁，原生异常及丢弃可重试', async t => {
  const router = (await import('../src/utils/router.js')).default
  const native = (await import('@system.router')).default
  const nav = (await import('../src/utils/navStore.js')).default
  const calls = []
  let now = 10000
  t.mock.method(Date, 'now', () => now)
  const make = path => Object.assign(life({data:{awake:true}}), {$valid:true, $page:{path}})
  const home = make('/pages/home')
  const calc = make('/pages/calculator')
  native.getLength = () => 2
  native.push = ({uri}) => calls.push(uri)
  native.back = () => calls.push('back')
  home.onShow()
  router.push('/pages/calculator')
  home.onHide()
  router.push('/pages/calculator')
  router.back()
  assert.deepEqual(calls, ['/pages/calculator'])
  assert.equal(nav.previous().route, '/pages/home')
  calc.onShow()
  router.back()
  calc.onHide()
  router.back()
  assert.deepEqual(calls, ['/pages/calculator', 'back'])
  home.onShow()
  native.push = () => { throw new Error('busy') }
  router.push('/pages/calculator')
  native.push = ({uri}) => calls.push(uri)
  router.push('/pages/calculator')
  assert.equal(calls.length, 3)
  now += 1600
  router.push('/pages/calculator')
  assert.equal(calls.length, 4)
  assert.equal(nav.previous().route, '/pages/home')
  router.dispose()
})

test('深层页小睡后唤醒定时器到期自动恢复显示', t => {
  globalThis.__bb = { router: { length: () => 3, back() {} } }
  const page = life({ data: { awake: true } })
  page.$valid = true
  page.$page = { path: '/pages/test' }
  page.onShow()
  const timers = []
  t.mock.method(globalThis, 'setTimeout', (fn) => { timers.push(fn); return timers.length })
  t.mock.method(globalThis, 'clearTimeout', () => {})
  host.preNap(3)
  assert.equal(page.awake, false)
  assert.equal(timers.length, 1)
  timers[0]()
  assert.equal(page.awake, true)
  page.onDestroy()
  host.dispose()
})

test('导航栈溢出冻结帧保存状态胶囊，返回时恢复', async () => {
  const nav = (await import('../src/utils/navStore.js')).default
  nav.reset('/pages/home')
  nav.pushFrame('/pages/calc')
  const calc = nav.current()
  nav.freezeCurrent({ a: 1 })
  assert.equal(calc.frozen, true)
  nav.pushFrame('/pages/deep')
  const parent = nav.previous()
  assert.equal(parent.route, '/pages/calc')
  nav.setPending(parent)
  assert.deepEqual(nav.takePending('/pages/calc'), { a: 1 })
  nav.thaw(parent)
  assert.equal(parent.frozen, false)
  assert.equal(nav.takePending('/pages/calc'), null)
  nav.dispose()
})

test('文档列表缓存在保存后失效，重新列目录', async () => {
  let readback = ''
  const lists = []
  globalThis.__bb = {
    fs: {
      ensureDir: (uri, cb) => cb(true, null),
      list: (uri, cb) => {
        lists.push(uri)
        cb([{ uri: 'internal://files/bandbox/notes/a.txt', length: 1, lastModifiedTime: 1 }], null)
      },
      writeText: (uri, text, cb) => { readback = text; cb(true, null) },
      readText: (uri, cb) => cb(readback, null),
      remove: (uri, cb) => cb(true, null),
      exists: (uri, cb) => cb(false),
      rename: (a, b, cb) => cb(true, null)
    }
  }
  const docs = (await import('../src/utils/docs.js')).default
  const first = await new Promise((resolve) => docs.list('notes', resolve))
  assert.equal(first.length, 1)
  await new Promise((resolve) => docs.save('notes', 'b', 'hello', resolve))
  const second = await new Promise((resolve) => docs.list('notes', resolve))
  assert.equal(lists.length, 2)
  assert.equal(second.length, 1)
})
