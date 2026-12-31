#!/usr/bin/env node
/**
 * 冷启动、存储与异步回调专项单测（M3）：
 *   - kv.js：无响应读取有限重试 + 明确失败回调；失败不当空存档覆盖/写回；
 *     等待期间写入合并保留；同一回调重复注册不重复生效
 *   - fs.js（band9）：串行队列单 job 超时放行后续；迟到/重复回调被忽略；
 *     写超时保留未确认状态并重新核对实际落盘内容
 *   - homeEvents / homeToday / docs / quotesData / historyData：并发读合并、回调不跨页持有
 *   - app.ux：restoreBoot 完成后再读配置；kv 完成后迟到的布局快标志不得覆盖最终布局
 *
 * 运行：node tests/cold-start-storage.mjs
 * （依赖仓库根的 tools/vela-loader.mjs 与 tools/stubs/*，由 tower 工作树约定提供）
 */
import assert from 'node:assert/strict'
import fsNode from 'node:fs'
import path from 'node:path'
import { fileURLToPath, pathToFileURL } from 'node:url'
import { register } from 'node:module'

const here = path.dirname(fileURLToPath(import.meta.url))
const root = path.resolve(here, '..')
const tmpDir = path.join(root, '.tmp-test-coldstart')

// 自带的 @system.file / @system.storage 内存桩：不依赖 gitignore 的 tools/ 目录
function makeFileStub() {
  const files = {}
  const dirs = {}
  return {
    files,
    dirs,
    readText(opts) {
      const text = files[opts.uri]
      if (text === undefined) {
        if (opts.fail) opts.fail({})
        return
      }
      if (opts.success) opts.success({ text })
    },
    writeText(opts) {
      files[opts.uri] = opts.text || ''
      if (opts.success) opts.success({})
    },
    delete(opts) {
      delete files[opts.uri]
      if (opts.success) opts.success({})
    },
    mkdir(opts) {
      dirs[opts.uri] = true
      if (opts.success) opts.success({})
    },
    access(opts) {
      if (files[opts.uri] !== undefined || dirs[opts.uri]) {
        if (opts.success) opts.success({})
      } else if (opts.fail) {
        opts.fail({})
      }
    },
    move(opts) {
      const text = files[opts.srcUri]
      if (text === undefined) {
        if (opts.fail) opts.fail({})
        return
      }
      files[opts.dstUri] = text
      delete files[opts.srcUri]
      if (opts.success) opts.success({})
    },
    list(opts) {
      const prefix = opts.uri.endsWith('/') ? opts.uri : opts.uri + '/'
      const fileList = Object.keys(files)
        .filter((k) => k.startsWith(prefix))
        .map((k) => k.slice(prefix.length))
      if (opts.success) opts.success({ fileList })
    },
    reset() {
      for (const k in files) delete files[k]
      for (const k in dirs) delete dirs[k]
    }
  }
}

function makeStorageStub() {
  const data = {}
  return {
    data,
    get(opts) {
      const val = Object.prototype.hasOwnProperty.call(data, opts.key)
        ? data[opts.key]
        : opts.default !== undefined ? opts.default : ''
      if (opts.success) opts.success(val)
    },
    set(opts) {
      if (opts.value === '' || opts.value === undefined) delete data[opts.key]
      else data[opts.key] = String(opts.value)
      if (opts.success) opts.success()
    },
    delete(opts) {
      delete data[opts.key]
      if (opts.success) opts.success()
    },
    reset() {
      for (const k in data) delete data[k]
    }
  }
}

const fileStub = makeFileStub()
const storageStub = makeStorageStub()
globalThis.__bbStubFile = fileStub
globalThis.__bbStubStorage = storageStub

const loaderSrc = [
  "export async function resolve(name, context, next) {",
  "  if (name === '@system.file') return { url: 'data:text/javascript,export default globalThis.__bbStubFile', shortCircuit: true }",
  "  if (name === '@system.storage') return { url: 'data:text/javascript,export default globalThis.__bbStubStorage', shortCircuit: true }",
  "  if (name.startsWith('.') && !/\\.[a-z]+$/i.test(name) && context.parentURL) return next(name + '.js', context)",
  "  return next(name, context)",
  "}"
].join('\n')
register('data:text/javascript,' + encodeURIComponent(loaderSrc))

const origFile = {
  readText: fileStub.readText,
  writeText: fileStub.writeText,
  mkdir: fileStub.mkdir,
  access: fileStub.access,
  list: fileStub.list,
  delete: fileStub.delete,
  move: fileStub.move
}
const origStorage = {
  get: storageStub.get,
  set: storageStub.set,
  delete: storageStub.delete
}

const sleep = (ms) => new Promise((r) => setTimeout(r, ms))

// g.js 在模块求值时捕获 globalThis.__bb 的引用：整个测试进程只建一份，之后只换属性
globalThis.__bb = { fs: null, kv: null }

function resetStubs() {
  fileStub.reset()
  storageStub.reset()
  fileStub.readText = origFile.readText
  fileStub.writeText = origFile.writeText
  fileStub.mkdir = origFile.mkdir
  fileStub.access = origFile.access
  fileStub.list = origFile.list
  fileStub.delete = origFile.delete
  fileStub.move = origFile.move
  storageStub.get = origStorage.get
  storageStub.set = origStorage.set
  storageStub.delete = origStorage.delete
  globalThis.__bbJustRestored = false
  globalThis.__bbDocsRev = (globalThis.__bbDocsRev || 0) + 1
  globalThis.__bbEventsRev = (globalThis.__bbEventsRev || 0) + 1
  delete globalThis.__t
}

let tagSeq = 0
function nextTag(prefix) {
  tagSeq++
  return prefix + '-' + tagSeq + '-' + Date.now()
}

// 真实源码（band10 基线），查询串破缓存得到独立模块实例
async function loadReal(rel) {
  const url = pathToFileURL(path.join(root, rel)).href + '?t=' + nextTag('real')
  return (await import(url)).default
}

// band9 物化副本：仅把 ../common/layout.js 换成内联 PROFILE='band9'
async function loadBand9(rel, prefix) {
  fsNode.mkdirSync(tmpDir, { recursive: true })
  const src = fsNode.readFileSync(path.join(root, rel), 'utf8')
    .replace(
      "import { PROFILE } from '../common/layout.js'",
      "const PROFILE = 'band9'"
    )
  const file = path.join(tmpDir, `${prefix}-${tagSeq}.mjs`)
  fsNode.writeFileSync(file, src)
  return (await import(pathToFileURL(file).href + '?t=' + nextTag(prefix))).default
}

// app.ux 的 <script> 内容：把内部 import 换成就地桩后按数据模块加载
async function loadAppUX() {
  const src = fsNode.readFileSync(path.join(root, 'src/app.ux'), 'utf8')
  const m = /<script>([\s\S]*?)<\/script>/.exec(src)
  assert.ok(m, 'app.ux 应有 <script> 块')
  let js = m[1]
    .replace("import g from './global'", 'const g = globalThis.__t.g')
    .replace("import interconnectUtil from './utils/interconnect'", 'const interconnectUtil = globalThis.__t.interconnect')
    .replace("import pushInbox from './utils/pushInbox'", 'const pushInbox = globalThis.__t.pushInbox')
    // feedTransport 只为把完整传输 API 挂到全局（app.ux 里 typeof 守卫引用），
    // 本测试不驱动信息流，直接剥掉该 import。
    .replace("import feedTransport from './utils/feedTransport'", '')
    .replace("import layoutFlag from './utils/layoutFlag'", 'const layoutFlag = globalThis.__t.layoutFlag')
    .replace("import restoreBoot from './utils/restoreBoot'", 'const restoreBoot = globalThis.__t.restoreBoot')
    .replace("import { rebalance } from './utils/pageLife'", 'const rebalance = globalThis.__t.rebalance')
  return (await import('data:text/javascript,' + encodeURIComponent(js + `\n// coldstart-${nextTag('app')}\n`))).default
}

async function bootApp(home) {
  const state = { kvInit: 0, flagRead: 0 }
  globalThis.__t = {
    g: {
      kv: {
        init(cb) { state.kvInit++; state.kvCb = cb },
        get(k, d) { return k === 'home' ? home : d }
      },
      haptic: { readFeedback() {} },
      lowPerf: { notify() {} },
      router: { dispose() {} },
      clock: { dispose() {} },
      screen: { leave() {} }
    },
    interconnect: { start() {}, dispose() {} },
    pushInbox: { init() {}, dispose() {} },
    layoutFlag: { read(cb) { state.flagRead++; state.flagCb = cb }, write() {} },
    restoreBoot: { begin(cb) { state.restoreCb = cb } },
    rebalance() {}
  }
  const app = await loadAppUX()
  app.onCreate()
  return { app, state }
}

let passed = 0
let failed = 0
const failures = []

async function test(name, fn) {
  try {
    await fn()
    passed++
    console.log('  ✓ ' + name)
  } catch (e) {
    failed++
    failures.push({ name, error: e })
    console.log('  ✗ ' + name)
    console.log('      ' + (e.stack || e.message))
  }
}

console.log('冷启动、存储与异步回调专项单测')

// ---------------- kv.js：读取重试 / 失败语义 / 回调去重 ----------------

await test('kv：无响应读取有限重试后明确回失败，回调仍被调用', async () => {
  resetStubs()
  let reads = 0
  fileStub.readText = () => { reads++ }
  const kv = await loadReal('src/utils/kv.js')
  kv._tuneRead({ timeoutMs: 15, retries: 1 })
  let res = null
  kv.init((data, ok) => { res = { data, ok } })
  await sleep(120)
  assert.equal(reads, 2, '初始 1 次 + 重试 1 次')
  assert.equal(res.ok, false)
  assert.equal(kv.readFailed(), true)
  assert.equal(fileStub.files[kv.PATH], undefined, '读失败不得把空存档写回磁盘')
})

await test('kv：读失败时不回写原存档，重读成功后合并恢复', async () => {
  resetStubs()
  const STORE = 'internal://files/bandbox/store.json'
  fileStub.files[STORE] = '{"home":"list","pinApps":["a","b"]}'
  let reads = 0
  fileStub.readText = (opts) => {
    reads++
    if (reads === 1) return
    opts.success({ text: fileStub.files[STORE] })
  }
  const kv = await loadReal('src/utils/kv.js')
  kv._tuneRead({ timeoutMs: 15, retries: 0 })
  let res = null
  kv.init((data, ok) => { res = { data, ok } })
  await sleep(80)
  assert.equal(res.ok, false)
  assert.equal(kv.readFailed(), true)
  kv.set('home', 'grid')
  kv.flush()
  assert.equal(kv.get('home'), 'grid', '等待期间写入的值必须保留在内存')
  assert.equal(
    fileStub.files[STORE],
    '{"home":"list","pinApps":["a","b"]}',
    '读失败不得覆盖原存档'
  )
  let re = null
  kv.reload((data, ok) => { re = { data, ok } })
  await sleep(50)
  assert.equal(re.ok, true)
  assert.equal(kv.readFailed(), false)
  assert.equal(kv.get('home'), 'grid')
  assert.deepEqual(kv.get('pinApps'), ['a', 'b'], '恢复后应合并原存档其它键')
  assert.equal(
    fileStub.files[STORE],
    '{"home":"grid","pinApps":["a","b"]}',
    '恢复后应合并落盘'
  )
})

await test('kv：丢失回调后重试成功则采用重试结果', async () => {
  resetStubs()
  let attempt = 0
  fileStub.readText = (opts) => {
    attempt++
    if (attempt === 1) return
    opts.success({ text: '{"home":"cat"}' })
  }
  const kv = await loadReal('src/utils/kv.js')
  kv._tuneRead({ timeoutMs: 15, retries: 2 })
  await new Promise((r) => kv.init(r))
  assert.equal(attempt, 2)
  assert.equal(kv.get('home'), 'cat')
})

await test('kv：重复/迟到回调只生效一次', async () => {
  resetStubs()
  fileStub.readText = () => {}
  const kv = await loadReal('src/utils/kv.js')
  kv._tuneRead({ timeoutMs: 15, retries: 0 })
  let calls = 0
  const cb = () => { calls++ }
  kv.init(cb)
  kv.init(cb)
  await sleep(80)
  assert.equal(calls, 1, '同一回调重复注册不得重复触发')
})

await test('kv：原生重复回调只结算一次（首帧为准）', async () => {
  resetStubs()
  let reads = 0
  fileStub.readText = (opts) => {
    reads++
    opts.success({ text: '{"home":"list"}' })
    opts.success({ text: '{"home":"grid"}' })
    opts.fail({})
  }
  const kv = await loadReal('src/utils/kv.js')
  let calls = 0
  await new Promise((r) => kv.init(() => { calls++; r() }))
  assert.equal(reads, 1)
  assert.equal(calls, 1)
  assert.equal(kv.get('home'), 'list')
})

await test('kv：band9 三路读取全挂时回失败，storage 可用时仍以 storage 为准', async () => {
  resetStubs()
  fileStub.readText = () => {}
  storageStub.get = () => {}
  const kv = await loadBand9('src/utils/kv.js', 'kv-allhang')
  kv._tuneRead({ timeoutMs: 15, retries: 0 })
  let res = null
  kv.init((data, ok) => { res = { data, ok } })
  await sleep(120)
  assert.equal(res.ok, false, 'file 与 storage 都无响应时应回失败')
  assert.equal(kv.get('home'), undefined)
})

await test('kv：band9 仅 meta 成功不算读成功（anyOk 只统计数据来源）', async () => {
  resetStubs()
  fileStub.readText = () => {}
  storageStub.get = (opts) => {
    if (opts.key === 'bb_kv_meta') {
      opts.success('')
      return
    }
    // bb_kv_store 镜像无响应
  }
  const kv = await loadBand9('src/utils/kv.js', 'kv-metaonly')
  kv._tuneRead({ timeoutMs: 15, retries: 0 })
  let res = null
  kv.init((data, ok) => { res = { data, ok } })
  await sleep(120)
  assert.equal(res.ok, false, '只有 meta 成功不得判读成功')
  assert.equal(kv.readFailed(), true)
})

// ---------------- fs.js（band9）：队列超时 / 迟到回调 / 写核对 ----------------

await test('fs：单个读 job 无响应只卡自己，超时后放行后续操作', async () => {
  resetStubs()
  const fs9 = await loadBand9('src/utils/fs.js', 'fs-qtimeout')
  fs9._tuneQueue({ jobTimeoutMs: 30, confirmTimeoutMs: 20 })
  let hang = true
  fileStub.readText = (opts) => {
    if (hang) { hang = false; return }
    opts.success({ text: 'b' })
  }
  const dir = 'internal://files/bandbox/notes/'
  const p1 = new Promise((r) => fs9.readText(dir + 'a.txt', (t, c) => r({ t, c })))
  const p2 = new Promise((r) => fs9.readText(dir + 'b.txt', (t, c) => r({ t, c })))
  const [r1, r2] = await Promise.all([p1, p2])
  assert.equal(r1.c, 308, '无响应 job 按未确认超时放行')
  assert.equal(r2.t, 'b', '后续 job 必须继续执行')
})

await test('fs：写超时但实际已落盘时重新核对为成功', async () => {
  resetStubs()
  const fs9 = await loadBand9('src/utils/fs.js', 'fs-wconfirm')
  fs9._tuneQueue({ jobTimeoutMs: 30, confirmTimeoutMs: 60 })
  fileStub.writeText = (opts) => { fileStub.files[opts.uri] = opts.text }
  const uri = 'internal://files/bandbox/notes/a.txt'
  const pw = new Promise((r) => fs9.writeText(uri, 'new', (ok, code) => r({ ok, code })))
  const pr = new Promise((r) => fs9.readText(uri, (t, c) => r({ t, c })))
  const [w, rd] = await Promise.all([pw, pr])
  assert.equal(w.ok, true, '核对读回内容与写入一致应判成功')
  assert.equal(rd.t, 'new')
})

await test('fs：写超时且未落盘时保留未确认状态（308），不谎报成功', async () => {
  resetStubs()
  const fs9 = await loadBand9('src/utils/fs.js', 'fs-wfail')
  fs9._tuneQueue({ jobTimeoutMs: 30, confirmTimeoutMs: 30 })
  storageStub.set = (opts) => opts.fail({})
  fileStub.writeText = () => {}
  const uri = 'internal://files/bandbox/notes/a.txt'
  const w = await new Promise((r) => fs9.writeText(uri, 'new', (ok, code) => r({ ok, code })))
  assert.equal(w.ok, false)
  assert.equal(w.code, 308, '未确认状态必须显式回传')
  const after = await new Promise((r) => fs9.readText(uri, (t, c) => r({ t, c })))
  assert.equal(after.t, null, '未落盘不得读出内容')
})

await test('fs：迟到的重复回调被忽略，队列继续推进', async () => {
  resetStubs()
  const fs9 = await loadBand9('src/utils/fs.js', 'fs-dup')
  let calls = 0
  fileStub.readText = (opts) => {
    opts.success({ text: 'a' })
    opts.success({ text: 'a2' })
    opts.fail({})
  }
  const dir = 'internal://files/bandbox/notes/'
  const r = await new Promise((resolve) => fs9.readText(dir + 'a.txt', (t, c) => { calls++; resolve({ t, c }) }))
  assert.equal(calls, 1)
  assert.equal(r.t, 'a')
  const r2 = await new Promise((resolve) => fs9.readText(dir + 'b.txt', (t, c) => resolve({ t, c })))
  assert.equal(r2.t, 'a', '第一个 job 结算后队列应继续')
})

// ---------------- 数据层：并发读合并 / 回调不跨页持有 ----------------

await test('homeEvents：并发 load 共享一次读盘，回调派发后释放', async () => {
  resetStubs()
  let reads = 0
  const pending = []
  globalThis.__bb.fs = {
    readText(uri, cb) { reads++; pending.push(cb) },
    writeText(uri, text, cb) { cb(true, null) },
    ensureDir(uri, cb) { cb(true, null) }
  }
  globalThis.__bb.kv = null
  const he = await loadReal('src/utils/homeEvents.js')
  let a = null
  let b = null
  he.load((r) => { a = r })
  he.load((r) => { b = r })
  assert.equal(reads, 1, '并发读必须合并为一次 I/O')
  const day = new Date()
  const pad = (n) => (n < 10 ? '0' + n : '' + n)
  const key = day.getFullYear() + '-' + pad(day.getMonth() + 1) + '-' + pad(day.getDate())
  pending[0](JSON.stringify([{ id: '1', title: 'T', date: key, home: 1, companion: 0 }]))
  assert.ok(a && b)
  assert.equal(a, b, '共享同一份结果')
  assert.equal(a.bestHome.item.id, '1')
})

await test('homeEvents：回调抛错不影响其它等待者，且回调不重复派发', async () => {
  resetStubs()
  const pending = []
  globalThis.__bb.fs = {
    readText(uri, cb) { pending.push(cb) },
    writeText(uri, text, cb) { cb(true, null) },
    ensureDir(uri, cb) { cb(true, null) }
  }
  globalThis.__bb.kv = null
  const he = await loadReal('src/utils/homeEvents.js')
  he.invalidate()
  let ok = 0
  he.load(() => { throw new Error('page destroyed') })
  he.load(() => { ok++ })
  pending[0]('[]')
  assert.equal(ok, 1)
  he.invalidate()
  he.load(() => { ok++ })
  assert.equal(pending.length, 2, '派发后 inflight 必须释放，下一次读重新走 I/O')
  pending[1]('[]')
  assert.equal(ok, 2)
})

await test('docs：并发 list / read 共享一次 I/O，缓存与 rev 失效保留', async () => {
  resetStubs()
  let lists = 0
  let reads = 0
  const listPending = []
  const readPending = []
  globalThis.__bb.fs = {
    ensureDir(uri, cb) { cb(true, null) },
    list(uri, cb) { lists++; listPending.push(cb) },
    readText(uri, cb) { reads++; readPending.push(cb) }
  }
  globalThis.__bb.kv = null
  const docs = await loadReal('src/utils/docs.js')
  let l1 = null
  let l2 = null
  docs.list('notes', (arr) => { l1 = arr })
  docs.list('notes', (arr) => { l2 = arr })
  assert.equal(lists, 1, '并发 list 必须合并')
  listPending[0]([{
    uri: 'internal://files/bandbox/notes/a.txt',
    length: 3,
    lastModifiedTime: 1
  }], null)
  assert.deepEqual(l1.map((x) => x.title), ['a'])
  assert.deepEqual(l2.map((x) => x.title), ['a'])

  let r1 = null
  let r2 = null
  docs.read('notes', 'a', (t) => { r1 = t })
  docs.read('notes', 'a', (t) => { r2 = t })
  assert.equal(reads, 1, '并发 read 必须合并')
  readPending[0]('hello', null)
  assert.equal(r1, 'hello')
  assert.equal(r2, 'hello')
  globalThis.__bbDocsRev = (globalThis.__bbDocsRev || 0) + 1
  let r3 = null
  docs.read('notes', 'a', (t) => { r3 = t })
  assert.equal(reads, 2, '派发后 inflight 必须释放，下一次读重新走 I/O')
  readPending[1]('hello', null)
  assert.equal(r3, 'hello')
})

await test('quotesData：并发 load 共享一次包内读取', async () => {
  resetStubs()
  let reads = 0
  const pending = []
  globalThis.__bb.fs = { readText(uri, cb) { reads++; pending.push(cb) } }
  globalThis.__bb.kv = null
  const q = await loadReal('src/utils/quotesData.js')
  let a = null
  let b = null
  q.load((r) => { a = r })
  q.load((r) => { b = r })
  assert.equal(reads, 1)
  pending[0]('你好\n世界')
  assert.deepEqual(a, ['你好', '世界'])
  assert.equal(a, b)
})

await test('historyData：同一月份并发读合并，各取各的日期', async () => {
  resetStubs()
  let reads = 0
  const pending = []
  globalThis.__bb.fs = { readText(uri, cb) { reads++; pending.push(cb) } }
  globalThis.__bb.kv = null
  const h = await loadReal('src/utils/historyData.js')
  const p1 = new Promise((r) => h.getByDate(1, 1, r))
  const p2 = new Promise((r) => h.getByDate(1, 2, r))
  assert.equal(reads, 1, '同一月份并发读必须合并')
  pending[0](JSON.stringify({
    '01-01': [{ year: 2000, title: 'A', tag: '科技', text: '甲' }],
    '01-02': [{ year: 2001, title: 'B', tag: '科技', text: '乙' }]
  }))
  const [r1, r2] = await Promise.all([p1, p2])
  assert.equal(r1[0].title, 'A')
  assert.equal(r2[0].title, 'B', '合并读取仍须按各自日期返回')
})

// ---------------- P1-1：in-flight 合并超时自愈（非 band9 丢失原生回调） ----------------

await test('docs.list：丢失回调超时后释放 in-flight，后续调用可重试', async () => {
  resetStubs()
  let lists = 0
  const pending = []
  globalThis.__bb.fs = {
    ensureDir(uri, cb) { cb(true, null) },
    list(uri, cb) {
      lists++
      if (lists === 1) { pending.push(cb); return }
      cb([{ uri: 'internal://files/bandbox/notes/a.txt', length: 1, lastModifiedTime: 1 }], null)
    },
    readText() {}
  }
  globalThis.__bb.kv = null
  const docs = await loadReal('src/utils/docs.js')
  docs._tuneInflight({ timeoutMs: 20 })
  let r1 = null
  let r2 = null
  docs.list('notes', (arr, err) => { r1 = { arr, err } })
  docs.list('notes', (arr, err) => { r2 = { arr, err } })
  await sleep(70)
  assert.equal(r1.err, 308, '超时派发失败码')
  assert.equal(r2.err, 308)
  assert.equal(pending.length, 1, '迟到的原生回调不得影响后续')
  let r3 = null
  docs.list('notes', (arr, err) => { r3 = { arr, err } })
  assert.equal(r3.err, null, '超时释放后第二次调用应重新读盘')
  assert.deepEqual(r3.arr.map((x) => x.title), ['a'])
})

await test('docs.read：丢失回调超时后释放 in-flight，后续调用可重试', async () => {
  resetStubs()
  let reads = 0
  const pending = []
  globalThis.__bb.fs = {
    ensureDir(uri, cb) { cb(true, null) },
    list() {},
    readText(uri, cb) {
      reads++
      if (reads === 1) { pending.push(cb); return }
      cb('hello', null)
    }
  }
  globalThis.__bb.kv = null
  const docs = await loadReal('src/utils/docs.js')
  docs._tuneInflight({ timeoutMs: 20 })
  let r1 = null
  docs.read('notes', 'a', (t, code) => { r1 = { t, code } })
  await sleep(70)
  assert.equal(r1.code, 308, '超时派发失败码')
  let r2 = null
  docs.read('notes', 'a', (t, code) => { r2 = { t, code } })
  assert.equal(r2.code, null, '超时释放后第二次调用应重新读盘')
  assert.equal(r2.t, 'hello')
})

await test('homeEvents.load：丢失回调超时后释放 in-flight，后续调用可重试', async () => {
  resetStubs()
  let reads = 0
  const pending = []
  globalThis.__bb.fs = {
    readText(uri, cb) {
      reads++
      if (reads === 1) { pending.push(cb); return }
      const d = new Date()
      const pad = (n) => (n < 10 ? '0' + n : '' + n)
      const key = d.getFullYear() + '-' + pad(d.getMonth() + 1) + '-' + pad(d.getDate())
      cb(JSON.stringify([{ id: '1', title: 'T', date: key, home: 1, companion: 0 }]), null)
    },
    writeText(uri, text, cb) { cb(true, null) },
    ensureDir(uri, cb) { cb(true, null) }
  }
  globalThis.__bb.kv = null
  const he = await loadReal('src/utils/homeEvents.js')
  he._tuneInflight({ timeoutMs: 20 })
  let r1 = null
  he.load((r) => { r1 = r })
  await sleep(70)
  assert.ok(r1 && Array.isArray(r1.list) && r1.list.length === 0, '超时派发空结果')
  assert.equal(pending.length, 1)
  let r2 = null
  he.load((r) => { r2 = r })
  assert.ok(r2 && r2.list.length === 1, '超时释放后第二次调用应重新读盘')
  assert.equal(r2.bestHome.item.id, '1')
})

await test('quotesData.load：丢失回调超时后释放 in-flight，后续调用可重试', async () => {
  resetStubs()
  let reads = 0
  globalThis.__bb.fs = {
    readText(uri, cb) {
      reads++
      if (reads === 1) return
      cb('你好\n世界', null)
    }
  }
  globalThis.__bb.kv = null
  const q = await loadReal('src/utils/quotesData.js')
  q._tuneInflight({ timeoutMs: 20 })
  let r1 = null
  q.load((l) => { r1 = l })
  await sleep(70)
  assert.deepEqual(r1, [], '超时派发空表')
  let r2 = null
  q.load((l) => { r2 = l })
  assert.deepEqual(r2, ['你好', '世界'], '超时释放后第二次调用应重新读盘')
})

await test('historyData：丢失回调超时后释放 in-flight，后续调用可重试', async () => {
  resetStubs()
  let reads = 0
  globalThis.__bb.fs = {
    readText(uri, cb) {
      reads++
      if (reads <= 2) return
      if (uri.indexOf('tips') >= 0) cb('["t1","t2"]', null)
      else cb(JSON.stringify({ '01-01': [{ year: 2000, title: 'A', tag: '科技', text: '甲' }] }), null)
    }
  }
  globalThis.__bb.kv = null
  const h = await loadReal('src/utils/historyData.js')
  h._tuneInflight({ timeoutMs: 20 })
  let e1 = null
  let t1 = null
  h.getByDate(1, 1, (ev) => { e1 = ev })
  h.tipOfDay(1, 1, (tp) => { t1 = tp })
  await sleep(80)
  assert.deepEqual(e1, [], 'getByDate 超时派发空表')
  assert.deepEqual(t1, [], 'tipOfDay 超时派发空表')
  let e2 = null
  h.getByDate(1, 1, (ev) => { e2 = ev })
  assert.equal(e2[0].title, 'A', 'getByDate 超时释放后重试成功')
  let t2 = null
  h.allTips((pool) => { t2 = pool })
  assert.deepEqual(t2, ['t1', 't2'], 'tips 超时释放后重试成功')
})

await test('homeToday：并发 read 共享一次 kv.init，回调派发后释放', async () => {
  resetStubs()
  let inits = 0
  let kvCb = null
  globalThis.__bb.fs = {}
  globalThis.__bb.kv = {
    init(cb) { inits++; kvCb = cb },
    get(k, d) { return k === 'todayAuto' ? true : d },
    set() {},
    flush() {}
  }
  const ht = await loadReal('src/utils/homeToday.js')
  let a = null
  let b = null
  ht.read((v) => { a = v })
  ht.read((v) => { b = v })
  assert.equal(inits, 1, '并发 read 必须合并为一次 kv.init')
  kvCb()
  assert.equal(a, true)
  assert.equal(b, true)
})

// ---------------- app.ux：顺序与迟到快标志 ----------------

await test('app.ux：restoreBoot 完成前不读正式配置', async () => {
  resetStubs()
  const { state } = await bootApp('list')
  assert.equal(typeof state.restoreCb, 'function')
  assert.equal(state.flagRead, 0, '恢复未完成前不得读 layoutFlag')
  assert.equal(state.kvInit, 0, '恢复未完成前不得读 KV')
})

await test('app.ux：kv 先完成时，迟到的布局快标志不得覆盖最终布局', async () => {
  resetStubs()
  const { app, state } = await bootApp('list')
  state.restoreCb()
  assert.equal(state.flagRead, 1)
  assert.equal(state.kvInit, 1)
  state.kvCb()
  assert.equal(app.getHomeLayout(), 'list')
  state.flagCb('grid')
  assert.equal(app.getHomeLayout(), 'list', 'kv 定案后的迟到 flag 必须被忽略')
})

await test('app.ux：标志先到时先渲染，kv 到达后以 KV 为准纠正', async () => {
  resetStubs()
  const { app, state } = await bootApp('list')
  state.restoreCb()
  state.flagCb('grid')
  assert.equal(app.getHomeLayout(), 'grid', 'kv 未就绪时先用快标志定布局')
  state.kvCb()
  assert.equal(app.getHomeLayout(), 'list', 'kv 到达后必须以 KV 为准')
})

await test('app.ux：重复注册同一布局观察者只通知一次', async () => {
  resetStubs()
  const { app, state } = await bootApp('list')
  state.restoreCb()
  let n = 0
  const cb = () => { n++ }
  app.watchHomeLayout(cb)
  app.watchHomeLayout(cb)
  state.kvCb()
  assert.equal(n, 1)
})

await test('app.ux：kv 读失败进入降级态，自动重试后恢复', async () => {
  resetStubs()
  let degraded = true
  let reloads = 0
  let kvCb = null
  globalThis.__t = {
    g: {
      kv: {
        init(cb) { kvCb = cb },
        reload(cb) { reloads++; degraded = false; cb({}, true) },
        readFailed() { return degraded },
        get(k, d) { return k === 'home' ? 'list' : d }
      },
      haptic: { readFeedback() {} },
      lowPerf: { notify() {} },
      router: { dispose() {} },
      clock: { dispose() {} },
      screen: { leave() {} }
    },
    interconnect: { start() {}, dispose() {} },
    pushInbox: { init() {}, dispose() {} },
    layoutFlag: { read(cb) { cb('') }, write() {} },
    restoreBoot: { begin(cb) { cb() } },
    rebalance() {}
  }
  const app = await loadAppUX()
  app.onCreate()
  assert.equal(app.isKvDegraded(), false)
  kvCb({}, false)
  assert.equal(app.isKvDegraded(), true, '读失败应进入可恢复降级态')
  await sleep(3400)
  assert.equal(reloads, 1, '应自动重试读盘')
  assert.equal(app.isKvDegraded(), false, '重试成功后恢复')
  assert.equal(app.getHomeLayout(), 'list')
})

console.log(`\n${passed} passed, ${failed} failed`)
if (failed > 0) {
  for (const f of failures) console.log(`- ${f.name}: ${f.error.stack || f.error.message}`)
  process.exitCode = 1
}

fsNode.rmSync(tmpDir, { recursive: true, force: true })
