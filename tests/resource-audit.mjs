// node tests/resource-audit.mjs
//
// 资源审计回归：原生服务与全应用页面的资源释放契约。
//   ① 静态扫描 src/pages（首页除外）：定时器成对清理、屏幕/常亮有进有退、
//      时钟订阅可退、@system.file / @system.interconnect 不直接进页面；
//   ② 每日一言 / 每日新知：千条语料挂实例非响应式字段，不进 data/private；
//   ③ 生命周期乱序：重复 onShow 不累积时钟订阅；销毁后迟到的文件回调不再写页面；
//   ④ 触感：全局开关取消已排程的操作反馈节奏，过期点按不补发，raw* 不受影响；
//   ⑤ 互联通道：多 bundle 只绑定一次、dispose 释放、心跳 pong 兼容且不重复订阅。
import assert from 'node:assert/strict'
import { readFileSync, readdirSync, statSync } from 'node:fs'
import { fileURLToPath } from 'node:url'
import { register } from 'node:module'
import { test } from 'node:test'
import { SCREEN, SHAPE, SAFE } from '../src/common/layout.js'

register(new URL('./fixtures/vela-loader.mjs', import.meta.url))

const PAGES = []
;(function walk(dir) {
  for (const name of readdirSync(dir)) {
    const p = dir + '/' + name
    if (statSync(p).isDirectory()) walk(p)
    else if (name.endsWith('.ux')) PAGES.push(p)
  }
})('src/pages')
const NON_HOME = PAGES.filter((p) => p.indexOf('src/pages/home/') !== 0)

const read = (p) => readFileSync(fileURLToPath(new URL('../' + p, import.meta.url)), 'utf8')
const scriptOf = (p) => {
  const s = read(p)
  return s.split('<script>')[1].split('</script>')[0]
}

// 运行真实页面脚本：去掉 import，把 `export default life({...})` 变成 `return life({...})`。
// life 由 deps 注入：旧用例传 (opts) => opts 桩（与直接返回 options 等价）；
// 时钟订阅收口到 pageLifeHost 后，需要真实 life() 的用例注入真实现。
function loadPage(rel, deps) {
  // 圆屏运行期几何页面会 import { SCREEN, SHAPE, SAFE } from common/layout.js（band10 基线
  // SHAPE 非 circle，圆屏分支不生效），脚本去掉 import 后由这里注入构建期令牌。
  const env = { SCREEN, SHAPE, SAFE, ...deps }
  const body = scriptOf(rel)
    .replace(/^import .*$/gm, '')
    .replace('export default life(', 'return life(')
  const def = new Function(...Object.keys(env), body)(...Object.values(env))
  const page = {}
  Object.assign(page, def.data, def.private, def.protected, def, { $valid: true })
  return { def, page }
}

test('静态审计：非首页页面的原生资源都有配对释放', () => {
  assert.ok(NON_HOME.length >= 90, `应扫描到全部非首页页面，当前 ${NON_HOME.length}`)
  const problems = []
  for (const rel of NON_HOME) {
    const raw = read(rel)
    // 与门禁同口径：先剥 HTML / 块 / 行注释，避免注释里的字样误报。
    const src = raw
      .replace(/<!--[\s\S]*?-->/g, '')
      .replace(/\/\*[\s\S]*?\*\//g, '')
      .replace(/^\s*\/\/.*$/gm, '')
    const norm = rel.replace(/\\/g, '/')
    if (/@system\.file\b/.test(src)) problems.push(`${norm}: 页面直接引入 @system.file`)
    if (/@system\.interconnect\b/.test(src)) problems.push(`${norm}: 页面直接引入 @system.interconnect`)
    if (/\bsetInterval\s*\(/.test(src) && !/\bclearInterval\s*\(/.test(src)) {
      problems.push(`${norm}: setInterval 没有配对 clearInterval`)
    }
    if (/g\.screen\.(enter|hold)\s*\(/.test(src) && !/g\.screen\.(leave|releaseSoon)\s*\(/.test(src)) {
      problems.push(`${norm}: 屏幕接管（enter/hold）没有配 leave/releaseSoon`)
    }
    if (/g\.clock\.sub\s*\(/.test(src) && !/g\.clock\.unsub\s*\(/.test(src)) {
      problems.push(`${norm}: 时钟订阅没有配对退订`)
    }
    if (/keepScreenOn:\s*true/.test(src) && !/keepScreenOn:\s*false/.test(src)) {
      problems.push(`${norm}: 常亮打开后没有恢复`)
    }
  }
  assert.deepEqual(problems, [])
})

test('每日一言：千条语料不进响应式 data，销毁后迟到的语料回调被丢弃', () => {
  const big = Array.from({ length: 1000 }, (_, i) => 'quote-' + i)
  const small = ['late-1', 'late-2', 'late-3']
  let loadCb = null
  const quotesData = { load: (cb) => { loadCb = cb } }
  const { def, page } = loadPage('src/pages/sentence/sentence.ux', {
    g: {
      time: { formatClock: () => '12:00' },
      clock: { sub() {}, unsub() {} },
      haptic: { short() {} },
      kv: { init: (cb) => cb && cb(), get: () => null, set() {}, remove() {} },
      router: { push() {} }
    },
    quotesData,
    shuffledDeck: (n) => Array.from({ length: n }, (_, i) => i),
    prompt: { showToast() {} },
    crypto: {},
    life: (opts) => opts
  })

  assert.equal('quotes' in def.data, false, '语料数组不应声明在 data 里')
  assert.equal(Object.keys(def.data).includes('quotes'), false)

  page.onShow()
  assert.equal(typeof loadCb, 'function', 'onShow 应已发起语料加载')
  loadCb(big)
  assert.equal(page.total, 1000)
  assert.equal(page._quotes.length, 1000, '语料应挂实例非响应式字段')
  assert.equal(page.quote, 'quote-0')

  // 销毁后迟到的语料回调：不再写页面
  page.$valid = false
  loadCb(small)
  assert.equal(page.total, 1000, '销毁后语料回调不得改 total')
  assert.equal(page._quotes.length, 1000, '销毁后语料回调不得替换语料')
})

test('每日新知：知识池不进响应式 data', () => {
  const pool = Array.from({ length: 365 }, (_, i) => 'tip-' + i)
  let loadCb = null
  const historyData = { allTips: (cb) => { loadCb = cb }, hashOf: () => 0 }
  const { def, page } = loadPage('src/pages/dailytip/dailytip.ux', {
    g: {
      time: { formatClock: () => '12:00', weekdayName: () => '周二' },
      clock: { sub() {}, unsub() {} },
      haptic: { short() {} }
    },
    historyData,
    life: (opts) => opts
  })

  assert.equal('pool' in def.data, false, '知识池不应声明在 data 里')
  page.onShow()
  loadCb(pool)
  assert.equal(page.total, 365)
  assert.equal(page._pool.length, 365)
  assert.equal(page.tip, 'tip-0')

  page.$valid = false
  loadCb(['late'])
  assert.equal(page.total, 365, '销毁后知识池回调不得改 total')
  assert.equal(page._pool.length, 365)
})

test('重复 onShow 不累积时钟订阅（生命周期乱序）', async () => {
  // 时钟订阅已收口到 pageLifeHost 自动时钟（页面只声明 clock 字段）：
  // 本例改走真实 life() 包装，验证显示即订阅并拿到值、重复 onShow 不累积、onHide 释放。
  const clock = { count: 0, sub(fn) { this.count++; fn('12:00') }, unsub() { this.count-- } }
  const prevBB = globalThis.__bb
  globalThis.__bb = { kv: { get: (k, d) => d }, clock }
  try {
    await import('../src/utils/pageLifeHost.js')
    const life = (await import('../src/utils/pageLife.js')).default
    const big = ['a', 'b', 'c']
    let loadCb = null
    const { page } = loadPage('src/pages/sentence/sentence.ux', {
      g: {
        time: { formatClock: () => '12:00' },
        clock,
        haptic: { short: () => {} },
        kv: { init: (cb) => cb && cb(), get: () => null, set() {}, remove() {} },
        router: { push() {} }
      },
      quotesData: { load: (cb) => { loadCb = cb } },
      shuffledDeck: (n) => Array.from({ length: n }, (_, i) => i),
      prompt: { showToast() {} },
      crypto: {},
      life
    })
    page.onShow()
    assert.equal(clock.count, 1)
    assert.equal(page.clock, '12:00', '显示即应拿到时钟值')
    loadCb(big)
    page.onShow()
    assert.equal(clock.count, 1, '重复 onShow 应先退订旧闭包，不能累积订阅')
    page.onHide()
    assert.equal(clock.count, 0)
  } finally {
    globalThis.__bb = prevBB
  }
})

test('触感：全局开关取消已排程节奏，过期点按不补发，raw* 不受影响', async () => {
  const vibrator = (await import('@system.vibrator')).default
  const haptic = (await import('../src/utils/haptic.js')).default
  const calls = []
  vibrator.vibrate = ({ mode }) => calls.push(mode)
  const sleep = (ms) => new Promise((r) => setTimeout(r, ms))

  haptic.stop()
  haptic.setFeedback(true)
  calls.length = 0

  // 先排程功能输出节奏再关开关：rawPattern 属功能输出，不得被截断
  haptic.rawPattern(2, 20)
  haptic.setFeedback(false)
  await sleep(90)
  assert.deepEqual(calls, ['short', 'short'], 'setFeedback(false) 不得截断已排程的 rawPattern')

  // 先排程操作反馈节奏再关开关：剩余脉冲全部丢弃
  haptic.setFeedback(true)
  calls.length = 0
  haptic.pattern(3, 20)
  haptic.setFeedback(false)
  await sleep(90)
  assert.deepEqual(calls, [], '开关关闭后已排程的 pattern 不得补发')

  // 关闭时 short/long 静默；重新打开后恢复
  haptic.setFeedback(false)
  calls.length = 0
  haptic.short()
  haptic.long()
  await sleep(60)
  assert.deepEqual(calls, [])
  haptic.setFeedback(true)
  haptic.short()
  await sleep(60)
  assert.deepEqual(calls, ['short'])

  haptic.stop()
  vibrator.vibrate = () => {}
})

test('互联通道：多 bundle 只绑定一次，dispose 释放订阅与消息缓存', async () => {
  const { createInterconnect } = await import('../src/utils/interconnectCore.js')
  const instances = []
  const native = { instance: () => ({ onmessage: null, onopen: null, onclose: null, onerror: null, subscribe(cb) { this.cb = cb; return () => {} }, send() {} }) }
  const root = {}
  const a = createInterconnect(native, root)
  const b = createInterconnect(native, root)
  a.init()
  b.init()
  assert.equal(root.__bbIC.listeners.length + root.__bbIC.statusListeners.length, 0)

  const got = []
  a.onMessage((t) => got.push(t))
  b.onMessage((t) => got.push(t))
  root.__bbIC.connect.cb('m1')
  assert.deepEqual(got, ['m1', 'm1'])

  a.dispose()
  assert.equal(root.__bbIC.closed, true)
  assert.equal(root.__bbIC.listeners.length, 0, 'dispose 清空消息订阅')
  assert.equal(root.__bbIC.statusListeners.length, 0, 'dispose 清空状态订阅')
  assert.equal(root.__bbIC.connect, null, 'dispose 释放原生实例')
  assert.equal(a.send('x'), false, 'dispose 后不得再发消息')
})

test('推送收件箱：桶容量上限、心跳 pong 兼容、dispose 释放且不重复订阅', async () => {
  const native = (await import('@system.interconnect')).default
  const sent = []
  let messageCb = null
  let subscribeCalls = 0
  native.instance = () => ({
    onmessage: null,
    subscribe(cb) { subscribeCalls++; messageCb = cb; return () => { subscribeCalls-- } },
    send(opts) { sent.push(opts.data); if (opts.success) opts.success({}) }
  })
  const interconnectUtil = (await import('../src/utils/interconnect.js')).default
  const pushInbox = (await import('../src/utils/pushInbox.js')).default

  // 与 app.ux onCreate 同序：先开互联通道，再挂收件箱。
  interconnectUtil.start()
  pushInbox.dispose()
  pushInbox.init()
  pushInbox.init()
  assert.equal(subscribeCalls, 1, '重复 init 不得重复订阅')

  for (let i = 0; i < 40; i++) {
    messageCb(JSON.stringify({ app: 'bandbox-feed', v: 1, type: 'fx_push', id: 'f' + i }))
  }
  assert.equal(pushInbox.pendingCount('feed'), 6, 'feed 桶容量上限 6')

  const seen = []
  pushInbox.claim('feed', (t) => seen.push(JSON.parse(t).id))
  assert.equal(seen.length, 6)
  assert.equal(seen[0], 'f34', '桶满丢最旧，只保留最近 6 帧')
  assert.equal(seen[5], 'f39')

  const before = sent.length
  messageCb(JSON.stringify({ app: 'bandbox-hb', v: 1, type: 'ping', id: 'hb-1' }))
  await new Promise((r) => setTimeout(r, 0))
  assert.equal(sent.length, before + 1, '心跳 ping 应回一帧 pong')
  assert.equal(sent[sent.length - 1].type, 'pong')

  pushInbox.dispose()
  assert.equal(pushInbox.pendingCount('feed'), 0)
  interconnectUtil.dispose()
  assert.equal(subscribeCalls, 0, '互联核心 dispose 后退订原生订阅')
  for (const key of Object.keys(globalThis.__bbPushInbox.buckets)) {
    const b = globalThis.__bbPushInbox.buckets[key]
    assert.equal(b.handler, null)
    assert.equal(b.plain.length + b.chunk.length, 0)
  }
})
