// node --test tests/rss-progress.mjs
// 执行阅读页真实 <script> 和 rssCache；仅替换 Vela 页面生命周期、KV / 文件 / 通信与时钟。
import assert from 'node:assert/strict'
import fs from 'node:fs'
import test from 'node:test'
import vm from 'node:vm'
import protocol from '../src/utils/rssProtocol.js'

const readerSrc = fs.readFileSync(new URL('../src/pages/rss/read/read.ux', import.meta.url), 'utf8')
const cacheSrc = fs.readFileSync(new URL('../src/utils/rssCache.js', import.meta.url), 'utf8')
const script = readerSrc.match(/<script>([\s\S]*?)<\/script>/)[1]

function fixture() {
  let time = 0
  let timerId = 0
  let requestId = 0
  const timers = new Map()
  const data = new Map()
  const files = new Map()
  const requests = []
  const link = { online: true }
  const kv = {
    init(cb) { cb() },
    get(k, fallback) { return data.has(k) ? data.get(k) : fallback },
    set(k, value) { data.set(k, value) },
    flush() {}
  }
  const g = { kv, haptic: { short() {} } }
  function advance(to) {
    while (true) {
      const next = [...timers].filter(([, job]) => job.at <= to).sort((a, b) => a[1].at - b[1].at)[0]
      if (!next) break
      const [id, job] = next
      timers.delete(id)
      time = job.at
      job.fn()
    }
    time = to
  }
  const feed = { ...protocol, makeId: () => 'fd-test-' + (++requestId) }
  const feedBridge = {
    cancel() {}, init() {}, subscribe() { return () => {} },
    request(kind, entry) {
      assert.equal(kind, 'rssRead')
      requests.push({ ...entry, sent: link.online })
      return link.online
    }
  }
  const context = vm.createContext({
    g, feed, feedBridge, life: opts => opts,
    rssDict: { isValid: () => false }, textMetrics: {},
    Date: { now: () => time },
    setTimeout(fn, ms) { const id = ++timerId; timers.set(id, { fn, at: time + ms }); return id },
    clearTimeout(id) { timers.delete(id) },
    FEED_DIR: 'test', safeFileKey: aid => aid,
    readJsonFile(uri, cb) { cb(files.get(uri) || null) },
    writeJsonFile(uri, obj, cb) { files.set(uri, obj); cb(true) },
    removeFileQuiet(uri) { files.delete(uri) }
  })
  const feedCache = vm.runInContext(cacheSrc.replace(/^import .*$/gm, '')
    .replace(/^export function /gm, 'function ').replace('export default {', '({') + ')', context)
  context.feedCache = feedCache
  const opts = vm.runInContext(script.replace(/^import .*$/gm, '').replace('export default life(', 'life('), context)
  function makePage({ loaded = true, aid = 'article-1' } = {}) {
    return Object.assign(Object.create(opts), opts.private, opts.protected, {
      aid, rev: '1', title: '测试文章', $valid: true, _active: true,
      _offlinePages: loaded ? [{ page: 1, text: '正文' }] : [],
      _segments: loaded ? [{ page: 1, start: 0, end: 1000 }] : [],
      totalChars: 1000, pageCount: 1,
      maxScroll: () => 1000, offsetForScrollY: y => y,
      activePageForOffset: () => 1, updateProgress() {}, maybePrefetch() {},
      allLoaded: () => true, refreshFooter() {}, updateBodyHeight() {}, scheduleMeasure() {},
      applyMeta() {}, decodeSliceList: () => ({ ok: false }), rebuildView() {}
    })
  }
  const page = makePage()
  const prefs = () => data.get(feedCache.RSS_PREFS_KEY) || { pendingReads: [] }
  const offline = () => files.get('test/rss_body_article-1.json')
  const scroll = y => page.onScroll({ scrollY: y })
  const ack = entry => feedCache.ackPendingRead({ ...entry, ok: true })
  return { page, makePage, advance, scroll, requests, prefs, offline, ack, link, g, kv }
}

for (const ms of [599, 601]) {
  test(`滚动后 ${ms}ms 退出：本地与手机均保存一次`, () => {
    const f = fixture()
    f.scroll(135)
    f.advance(ms)
    if (ms > 600) {
      assert.equal(f.prefs().lastOffset, 135)
      assert.equal(f.offline().resumeOffset, 135)
      assert.equal(f.requests.length, 0, '定时保存不产生手机通信')
    }
    f.page.onHide()
    assert.equal(f.prefs().lastOffset, 135)
    assert.equal(f.offline().resumeOffset, 135)
    assert.equal(f.prefs().pendingReads.length, 1)
    assert.equal(f.requests.length, 1)
    assert.equal(f.requests[0].offset, 135)
    assert.equal(f.requests[0].status, 'progress')
    f.page.onDestroy()
    f.advance(2000)
    assert.equal(f.requests.length, 1, '销毁不重复发包')
  })
}

test('小于 20 码点的滚动不触发定时保存，但退出仍同步', () => {
  const f = fixture()
  f.scroll(15)
  f.advance(1000)
  assert.equal(f.prefs().lastOffset, undefined)
  f.page.onHide()
  assert.equal(f.prefs().lastOffset, 15)
  assert.equal(f.requests[0].offset, 15)
})

test('多次本地定时保存后只在退出时提交最终位置', () => {
  const f = fixture()
  f.scroll(135)
  f.advance(700)
  f.scroll(210)
  f.advance(1500)
  assert.equal(f.prefs().lastOffset, 210)
  assert.equal(f.requests.length, 0)
  f.page.onHide()
  assert.equal(f.requests.length, 1)
  assert.equal(f.requests[0].offset, 210)
})

test('断连时仍有待同步记录；重新进入阅读页后重发，收到 ACK 后移除', () => {
  const f = fixture()
  f.link.online = false
  f.scroll(135)
  f.advance(1000)
  f.page.onHide()
  assert.equal(f.requests.length, 1)
  assert.equal(f.requests[0].sent, false)
  const pending = f.prefs().pendingReads[0]
  assert.equal(pending.offset, 135)
  f.link.online = true
  const reopened = f.makePage({ loaded: false })
  reopened.onShow()
  assert.equal(f.requests.length, 2)
  assert.equal(f.requests[1].id, pending.id, '重发保留原 ID')
  assert.equal(f.requests[1].sent, true)
  f.ack(f.requests[1])
  assert.equal(f.prefs().pendingReads.length, 0)
})

test('旧 ACK 不能移除同一文章、同一修订号的新待同步记录', () => {
  const f = fixture()
  f.scroll(135)
  f.advance(100)
  f.page.onHide()
  const previous = f.requests[0]
  f.page.onShow()
  f.scroll(240)
  f.advance(200)
  f.page.onHide()
  const newer = f.requests[1]
  assert.notEqual(previous.id, newer.id)
  f.ack(previous)
  assert.equal(f.prefs().pendingReads.length, 1)
  assert.equal(f.prefs().pendingReads[0].id, newer.id)
  f.ack(newer)
  assert.equal(f.prefs().pendingReads.length, 0)
})

for (const [truncated, status] of [[false, 'read'], [true, 'excerpt']]) {
  test(`已完成阅读 ${status} 后退出不重复提交 progress`, () => {
    const f = fixture()
    f.page.truncated = truncated
    f.scroll(135)
    f.advance(700)
    f.page.finishRead()
    f.page.onHide()
    assert.equal(f.requests.length, 1)
    assert.equal(f.requests[0].status, status)
    assert.equal(f.prefs().pendingReads[0].status, status)
  })
}

test('无用户滚动、程序恢复滚动、已读文章均不提交普通进度', () => {
  const f = fixture()
  f.page.onHide()
  assert.equal(f.requests.length, 0)
  f.page.onShow()
  f.page._ignoreScrollUntil = 2000
  f.scroll(135)
  f.page.onHide()
  assert.equal(f.requests.length, 0)
  f.page.onShow()
  f.advance(2500)
  f.page.readState = 'read'
  f.scroll(240)
  f.advance(3200)
  f.page.onHide()
  assert.equal(f.requests.length, 0)
  assert.equal(f.prefs().lastOffset, 240)
})

test('已本地保存但入队失败不发送；KV 可用后仍能提交', () => {
  const f = fixture()
  f.scroll(135)
  f.advance(700)
  f.g.kv = null
  f.page.onHide()
  assert.equal(f.requests.length, 0)
  f.g.kv = f.kv
  f.page.onHide()
  assert.equal(f.requests.length, 1)
  assert.equal(f.prefs().pendingReads[0].offset, 135)
})

test('缺少 onHide 的直接销毁也提交进度', () => {
  const f = fixture()
  f.scroll(135)
  f.advance(1000)
  f.page.onDestroy()
  assert.equal(f.requests.length, 1)
  assert.equal(f.prefs().pendingReads[0].offset, 135)
})

test('异步入队期间紧接 onDestroy，不重复提交且销毁后仍可发送', () => {
  const f = fixture()
  f.scroll(135)
  f.advance(700)
  const callbacks = []
  f.kv.init = cb => callbacks.push(cb)
  f.page.onHide()
  f.page.onDestroy()
  f.page.$valid = false
  assert.equal(callbacks.length, 1)
  assert.equal(f.requests.length, 0, '必须等入队成功')
  callbacks.shift()()
  assert.equal(f.requests.length, 1)
  assert.equal(f.prefs().pendingReads[0].offset, 135)
})

test('旧异步入队回调不能清除再次进入后滚动的新进度', () => {
  const f = fixture()
  f.scroll(135)
  f.advance(700)
  const callbacks = []
  f.kv.init = cb => callbacks.push(cb)
  f.page.onHide()
  f.page.onShow()
  f.scroll(240)
  // 此时旧入队回调完成，但新进度不能被当作已提交。
  callbacks.shift()()
  f.kv.init = cb => cb()
  f.page.onHide()
  assert.equal(f.requests.length, 1)
  assert.equal(f.requests[0].offset, 240)
  assert.equal(f.prefs().pendingReads[0].offset, 240)
})

test('普通进度的旧 ACK 不能删除随后入队的已读记录', () => {
  const f = fixture()
  f.scroll(135)
  f.advance(100)
  f.page.onHide()
  const previous = f.requests[0]
  f.page.onShow()
  f.page.finishRead()
  const completed = f.requests[1]
  f.ack(previous)
  assert.equal(f.prefs().pendingReads.length, 1)
  assert.equal(f.prefs().pendingReads[0].status, 'read')
  assert.equal(f.prefs().pendingReads[0].id, completed.id)
  f.ack(completed)
  assert.equal(f.prefs().pendingReads.length, 0)
})
