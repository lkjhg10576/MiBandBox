// node tests/exit-memory.mjs
import { register } from 'node:module'
import { readFileSync } from 'node:fs'
import { test } from 'node:test'
import assert from 'node:assert/strict'

register(new URL('./fixtures/vela-loader.mjs', import.meta.url))
const load = async name => (await import('../src/utils/' + name + '.js')).default
const g = globalThis.__bb = {
  kv: await load('kv'), router: await load('router'), clock: await load('clock'),
  lowPerf: await load('lowPerf'), haptic: await load('haptic'), screen: { leave() {} }
}
const life = await load('pageLife')
const host = await import('../src/utils/pageLifeHost.js')
const nav = await load('navStore')
const inbox = await load('pushInbox')
const link = await load('interconnect')
const native = (await import('@system.interconnect')).default
const connection = {}
native.instance = () => connection
const { createDictionaryLoader } = await import('../src/components/InputMethod/assets/dictionaryLoader.js')

// 在 Node 上运行真实 app 生命周期，平台 API 由仓库测试桩提供。
const script = readFileSync(new URL('../src/app.ux', import.meta.url), 'utf8')
  .split('<script>')[1].split('</script>')[0]
  .replace(/^import .*$/gm, '').replace('export default', 'return')
let boot, readFlag, readKv
const app = Function('g', 'interconnectUtil', 'pushInbox', 'restoreBoot', 'layoutFlag', script)(
  g, link, inbox, { begin(cb) { boot = cb } }, { read(cb) { readFlag = cb } }
)
function makePage(hooks = {}) {
  const page = life({ data: { awake: true }, ...hooks })
  page.$page = { path: '/pages/about' }
  page.$valid = true
  return page
}

test('隐藏、销毁和快速切页均能解除页面引用及滞后返回，即使原钩子抛错', async () => {
  const bad = () => { throw new Error('test cleanup failure') }
  for (const hook of ['onHide', 'onDestroy']) {
    const page = makePage({ [hook]: bad })
    page.onShow()
    host.preNap(3)
    const entry = globalThis.__bbPageLife.stack[0]
    assert.throws(() => page[hook](), /cleanup failure/)
    assert.equal(entry.page, null)
    assert.equal(host.currentFrame(), null)
  }
  const old = makePage(), next = makePage()
  const original = g.router
  let backs = 0
  g.router = { length: () => 2, back() { backs++ } }
  try {
    old.onShow()
    assert.equal(old.onBackPress(), true)
    next.onShow()
    old.onHide()
    old.onDestroy()
    await new Promise(resolve => setTimeout(resolve, 10))
    assert.equal(backs, 0)
    assert.equal(host.currentFrame().page, next)
    next.onDestroy()
  } finally { g.router = original }
})

test('退出后启动读盘才完成，不得回写下一次启动的布局', () => {
  const kv = g.kv
  g.kv = { init(cb) { readKv = cb }, get() { return 'cat' } }
  try {
    app.onCreate()
    const oldBoot = boot
    app.onDestroy()
    app.onCreate()
    oldBoot()
    assert.equal(readFlag, undefined)
    boot()
    app.onDestroy()
    app.onCreate()
    readFlag('list')
    readKv()
    assert.equal(app.getHomeLayout(), 'grid')
    assert.equal(app.isHomeLayoutReady(), false)
    boot()
    readFlag('list')
    assert.equal(app.getHomeLayout(), 'list')
    readKv()
    assert.equal(app.getHomeLayout(), 'cat')
  } finally {
    app.onDestroy()
    g.kv = kv
  }
})

test('栈溢出时胶囊与原页面数据完全分离', () => {
  nav.pushFrame('/pages/about')
  const rows = [{ text: 'a' }]
  const frame = nav.freezeCurrent({ rows })
  rows[0].text = 'b'
  nav.setPending(frame)
  assert.equal(nav.takePending(frame.route).rows[0].text, 'a')
  nav.dispose()
})

test('应用退出释放加速度计和振动，延迟的订阅失败回调不能重启传感器', async () => {
  const sensor = (await import('@system.sensor')).default
  const vibrator = (await import('@system.vibrator')).default
  const hub = await load('accelHub')
  const attempts = [], stopped = []
  let unsubscribed = 0, frames = 0
  sensor.subscribeAccelerometer = opts => attempts.push(opts)
  sensor.unsubscribeAccelerometer = () => { unsubscribed++ }
  vibrator.getSystemDefaultMode = () => 1
  vibrator.start = ({ success }) => success({ id: 8 })
  vibrator.stop = id => stopped.push(id)
  app.onCreate()
  hub.setConsumer(() => { frames++ })
  hub.ensureSubscribed()
  attempts[0].callback({})
  g.haptic.ready()
  app.onDestroy()
  app.onDestroy()
  attempts[0].fail()
  attempts[0].callback({})
  assert.equal(attempts.length, 1)
  assert.equal(unsubscribed, 1)
  assert.equal(frames, 1)
  assert.deepEqual(stopped, [8])
})

test('反复启动、使用和直接退出，漏调页面销毁也不会留下全局订阅或重新连手机', async () => {
  const bridges = await Promise.all(['otpBridge', 'qrBridge', 'noteBridge', 'clipBridge'].map(load))
  let subscriptions = 0
  connection.subscribe = () => {
    subscriptions++
    return () => { subscriptions-- }
  }
  let lateMessage, lateOpen, lateSend
  for (let i = 0; i < 10; i++) {
    app.onCreate()
    assert.equal(subscriptions, 1)
    const conn = native.instance()
    if (lateMessage) {
      lateMessage('stale')
      lateOpen()
      lateSend.fail({}, 1006)
      assert.equal(link.isReady(), true)
      assert.equal(link.getLinkState(), 0)
      assert.equal(link.getLastMessage(), null)
    }
    const page = makePage()
    page.onShow()
    const tick = () => { page.ticks = (page.ticks || 0) + 1 }
    app.watchHomeLayout(tick)
    g.clock.sub(tick)
    g.lowPerf.sub(tick)
    bridges.forEach(bridge => {
      bridge.init()
      const subscribe = bridge.subscribe || bridge.onSync
      subscribe(tick)
    })
    globalThis.__bbOtpBridge.session.parts.push('partial')
    link.onMessage(tick)
    link.onStatus(tick)
    lateMessage = conn.onmessage
    lateOpen = conn.onopen
    conn.send = opts => { lateSend = opts }
    link.send('pending')
    nav.pushFrame('/pages/about')
    nav.setPending(nav.freezeCurrent({ draft: 'temp' }))
    host.preNap(3)
    app.onDestroy()
    app.onDestroy()
    assert.equal(subscriptions, 0)
    const ticks = page.ticks
    g.lowPerf.notify()
    app.setHomeLayout('cat')
    lateMessage('late')
    assert.equal(page.ticks, ticks)
    assert.equal(link.init(), null)
    assert.equal(link.send('late'), false)
    assert.equal(link.getLastMessage(), null)
    assert.equal(g.clock.count(), 0)
    assert.equal(host.currentFrame(), null)
    assert.equal(globalThis.__bbNavStore.pendingTimer, null)
    assert.deepEqual(globalThis.__bbNavStore.frames, [])
    assert.deepEqual(globalThis.__bbNavStore.capsules, {})
    assert.equal(globalThis.__bbIC.listeners.length, 0)
    assert.equal(globalThis.__bbIC.statusListeners.length, 0)
    assert.equal(globalThis.__bbOtpBridge.session.parts.length, 0)
    for (const b of Object.values(globalThis.__bbPushInbox.buckets)) {
      assert.equal(b.handler, null)
      assert.equal(b.release, null)
      assert.equal(b.plain.length + b.chunk.length, 0)
    }
    for (const name of ['Otp', 'Qr', 'Note', 'Clip']) {
      const bridge = globalThis['__bb' + name + 'Bridge']
      assert.equal((bridge.subs || bridge.syncListeners).length, 0)
      assert.equal(bridge.inited, false)
    }
  }
})

test('键盘收起时保留末次选字，释放后可重读，销毁后迟到的词库读取无效', () => {
  const requests = []
  const loader = createDictionaryLoader('', options => requests.push(options))
  const complete = () => {
    const req = requests.shift()
    const file = new URL('../src/components/InputMethod/assets/dictionary/' + req.uri, import.meta.url)
    req.success({ text: readFileSync(file, 'utf8') })
  }
  let hits = 0
  const search = () => loader.search('ni', 'cn', data => {
    assert.ok(data.chars.includes('你'))
    hits++
  })
  search()
  loader.trim()
  while (requests.length) complete()
  assert.equal(hits, 1)
  loader.trim()
  search()
  assert.equal(requests[0].uri, 'cn.txt')
  loader.destroy()
  complete()
  assert.equal(hits, 1)
  assert.equal(requests.length, 0)
})
