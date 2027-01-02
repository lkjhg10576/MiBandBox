/**
 * 轻量 KV：整份 JSON 存一个文件，内存缓存 + 防抖落盘。
 *
 * 读盘策略：
 *   - 单例化后一进程只在首次 init() 读盘一次，就绪后直接走内存；
 *     提供 reload(cb) 逃生口供显式强制重读
 *   - 读盘返回时若已有本地未落盘改动（dirty / writing / pending），
 *     只把磁盘值合并进未写过的键，避免启动早期「页面先写、读盘后到」冲掉新值
 *   - 无响应的读盘按有限次数重试；重试耗尽算「读失败」：不把超时当空存档，
 *     不覆盖内存里等待期间写入的值，也不回写磁盘；回调仍会收到通知（带 ok=false）
 *   - rev() 在每次数据变更时递增，供 otpStore 等派生缓存按版本号失效
 *   - flush 只做一次全量序列化；写入进行中再次触发合并到写完后的补写
 *   - 手环 9（Vela 4）：写盘前显式 mkdir（无尾斜杠，避开 errno -17）并失败重试一次；
 *     同时双写 @system.storage 作镜像兜底（以防真机文件目录缺失/写失败/退出丢失），
 *     其它机型保持纯文件单路径零改动
 */
import file from '@system.file'
import storage from '@system.storage'
import { PROFILE } from '../common/layout.js'

const DIR = 'internal://files/bandbox'
const PATH = 'internal://files/bandbox/store.json'
const USE_BAND9_PERSIST = PROFILE === 'band9'
const STORAGE_KEY = 'bb_kv_store'
const STORAGE_META_KEY = 'bb_kv_meta'

// 落盘防抖
const FLUSH_DELAY_MS = 120

let data = {}
let ready = false
let reading = false
let timer = null
let dirty = false
let writing = false
let pending = false
let revision = 0
let unflushedKeys = Object.create(null)
let unflushedReset = false
let mutSeq = 0
let persistedSeq = 0
let lastWriteError = ''
let flushWaiters = []
let lastReadOk = true
let readUnconfirmed = false
let waiters = []
let waiterSet = new Set()

// 无响应读盘：有限重试，耗尽后明确失败（不当空存档）
let readTimeoutMs = 3000
let readRetries = 2

// 仅 PROFILE === 'band9' 使用的状态
let dirReady = false
let lastFileSig = ''
let storBusy = false
let storNext = null
let storInflight = null
let storLastSig = ''

function sigOf(str) {
  let h = 2166136261
  const s = String(str == null ? '' : str)
  for (let i = 0; i < s.length; i++) {
    h ^= s.charCodeAt(i)
    h = (h + (h << 1) + (h << 4) + (h << 7) + (h << 8) + (h << 24)) >>> 0
  }
  return s.length + ':' + ('00000000' + h.toString(16)).slice(-8)
}

function parseObj(text) {
  if (!text || typeof text !== 'string') return null
  try {
    const parsed = JSON.parse(text)
    if (parsed && typeof parsed === 'object' && !Array.isArray(parsed)) return parsed
  } catch (e) {}
  return null
}

function storageVal(res) {
  if (typeof res === 'string') return res
  if (res && typeof res.data === 'string') return res.data
  if (res && typeof res.value === 'string') return res.value
  return ''
}

// 一次丢失的原生回调会让所有等待 init 的页面永久排队。只补读未响应的来源，
// 首次成功即结算；超时按有限次数重试，重试耗尽回失败（ok=false），
// 失败绝不当成空存档 —— 否则会把用户已有数据冲成 {}。
function readSource(request, cb) {
  let done = false
  let attempts = 0
  let timer = null
  const finish = (text, ok) => {
    if (done) return
    done = true
    if (timer != null) {
      clearTimeout(timer)
      timer = null
    }
    cb(text, ok)
  }
  const attempt = () => {
    if (done) return
    attempts++
    try {
      request(
        (text) => finish(text, true),
        // 原生明确失败 = 确定性答复（含文件不存在），按空存档处理，与 main 一致；
        // 只有「无响应」超时耗尽才回 ok=false，避免把超时当空存档覆盖用户数据
        () => finish('', true)
      )
    } catch (e) {
      finish('', false)
      return
    }
    if (done) return
    // 原生未回调（回调丢失 / 挂起）：限时重试，次数耗尽后明确失败
    timer = setTimeout(() => {
      timer = null
      if (done) return
      if (attempts <= readRetries) attempt()
      else finish('', false)
    }, readTimeoutMs)
  }
  attempt()
}

function readFile(cb) {
  readSource((ok, fail) => file.readText({
    uri: PATH,
    success(res) { ok(res && typeof res.text === 'string' ? res.text : '') },
    fail
  }), (text, ok) => {
    if (cb) cb(text, ok)
  })
}

function safeStorageGet(key, cb) {
  readSource((ok, fail) => storage.get({
    key,
    success(res) { ok(storageVal(res)) },
    fail
  }), (val, ok) => {
    if (cb) cb(val, ok)
  })
}

function writeStorageMeta(ok, currSig, prevSig, cb) {
  const val = (ok ? '1' : '0') + '|' + (currSig || '') + '|' + (prevSig || '')
  try {
    storage.set({
      key: STORAGE_META_KEY,
      value: val,
      success() { if (cb) cb() },
      fail() { if (cb) cb() }
    })
  } catch (e) {
    if (cb) cb()
  }
}

function clearStorageMirror(cb) {
  storLastSig = ''
  let left = 2
  const fin = () => {
    left--
    if (left === 0 && cb) cb()
  }
  try {
    storage.delete({ key: STORAGE_KEY, success: fin, fail: fin })
  } catch (e) {
    fin()
  }
  try {
    storage.delete({ key: STORAGE_META_KEY, success: fin, fail: fin })
  } catch (e) {
    fin()
  }
}

function settleFlushWaiters(upToSeq, ok, reason) {
  if (!flushWaiters.length) return
  const stay = []
  const run = []
  for (let i = 0; i < flushWaiters.length; i++) {
    const w = flushWaiters[i]
    if (w.seq <= upToSeq) run.push(w)
    else stay.push(w)
  }
  flushWaiters = stay
  for (let i = 0; i < run.length; i++) {
    try {
      run[i].cb(ok === true, ok === true ? '' : (reason || 'write-failed'))
    } catch (e) {}
  }
}

function drainStorage() {
  if (storBusy || !storNext) return
  const job = storNext
  storNext = null
  storBusy = true
  storInflight = job
  const after = (ok) => {
    storInflight = null
    storBusy = false
    if (typeof job.onDone === 'function') {
      try {
        job.onDone(ok === true)
      } catch (e) {}
    }
    if (storNext) drainStorage()
  }
  try {
    storage.set({
      key: STORAGE_KEY,
      value: job.text,
      success() {
        storLastSig = job.sig
        const wroteOk = job.fileOk
        writeStorageMeta(wroteOk, job.sig, job.prevFileSig, () => {
          if (!wroteOk && job.fileOk && !storNext) {
            writeStorageMeta(true, job.sig, job.prevFileSig, () => after(true))
            return
          }
          after(true)
        })
      },
      fail() {
        if (storNext) {
          after(false)
        } else {
          clearStorageMirror(() => after(false))
        }
      }
    })
  } catch (e) {
    if (storNext) {
      after(false)
    } else {
      clearStorageMirror(() => after(false))
    }
  }
}

function mirrorStorage(text, sig, fileOk, prevFileSig, onDone) {
  if (!USE_BAND9_PERSIST) return
  const prev = storNext
  storNext = { text, sig, fileOk: fileOk === true, prevFileSig: prevFileSig || '', onDone: onDone || null }
  if (prev && typeof prev.onDone === 'function') {
    // 已被更新的镜像任务覆盖：标记为被取代（null），交由后续任务按 seq 统一结算回调
    try {
      prev.onDone(null)
    } catch (e) {}
  }
  drainStorage()
}

function markFileSyncedOnStorage(sig, prevFileSig) {
  if (!USE_BAND9_PERSIST) return
  if (storInflight && storInflight.sig === sig) {
    storInflight.fileOk = true
    return
  }
  if (storNext && storNext.sig === sig) {
    storNext.fileOk = true
    return
  }
  if (!storBusy && storLastSig === sig) {
    writeStorageMeta(true, sig, prevFileSig)
  }
}

function ensureKvDir(cb) {
  if (dirReady) {
    cb()
    return
  }
  try {
    file.mkdir({
      uri: DIR,
      recursive: true,
      success() {
        dirReady = true
        cb()
      },
      fail() {
        try {
          file.access({
            uri: DIR,
            success() {
              dirReady = true
              cb()
            },
            fail() { cb() }
          })
        } catch (e) {
          cb()
        }
      }
    })
  } catch (e) {
    cb()
  }
}

function writeFileBand9(text, sig, prevFileSig, canRetry, onDone) {
  ensureKvDir(() => {
    try {
      file.writeText({
        uri: PATH,
        text: text,
        success() {
          lastFileSig = sig
          markFileSyncedOnStorage(sig, prevFileSig)
          writing = false
          if (typeof onDone === 'function') onDone(true)
          if (pending) {
            pending = false
            dirty = true
            flush()
          } else if (!dirty) {
            unflushedKeys = Object.create(null)
            unflushedReset = false
          }
        },
        fail() {
          dirReady = false
          if (canRetry) {
            writeFileBand9(text, sig, prevFileSig, false, onDone)
            return
          }
          writing = false
          if (typeof onDone === 'function') onDone(false)
          if (pending) {
            pending = false
            dirty = true
            flush()
          } else {
            dirty = true
          }
        }
      })
    } catch (e) {
      dirReady = false
      if (canRetry) {
        writeFileBand9(text, sig, prevFileSig, false, onDone)
        return
      }
      writing = false
      if (typeof onDone === 'function') onDone(false)
      if (pending) {
        pending = false
        dirty = true
        flush()
      } else {
        dirty = true
      }
    }
  })
}

function flush(cb) {
  const hasCb = typeof cb === 'function'
  if (timer) {
    clearTimeout(timer)
    timer = null
  }
  // 读盘未确认（无响应超时耗尽）：保留内存里的写入，绝不回写覆盖可能仍在的原存档；
  // 待重试读盘成功（readUnconfirmed 清零）后再一并落盘。
  if (readUnconfirmed) {
    if (hasCb) {
      try { cb(false, 'read-unconfirmed') } catch (e) {}
    }
    return
  }
  // 首读完成前不能拿局部改动覆盖整份存档。
  if (reading && !ready) {
    if (hasCb) {
      try { cb(false, 'not-ready') } catch (e) {}
    }
    return
  }
  const targetSeq = mutSeq
  if (hasCb) {
    if (!dirty && !writing && !pending && persistedSeq >= targetSeq) {
      try { cb(true, '') } catch (e) {}
      return
    }
    flushWaiters.push({ seq: targetSeq, cb })
  }
  if (!dirty) {
    if (writing) pending = true
    return
  }
  dirty = false
  if (writing) {
    // 正在写：本次改动合并到写完后的补写
    pending = true
    return
  }
  writing = true
  const jobSeq = mutSeq
  let text = ''
  try {
    // 唯一一次序列化
    text = JSON.stringify(data)
  } catch (e) {
    writing = false
    dirty = true
    lastWriteError = 'serialize-failed'
    settleFlushWaiters(jobSeq, false, lastWriteError)
    return
  }
  if (USE_BAND9_PERSIST) {
    const sig = sigOf(text)
    const prevFileSig = lastFileSig
    const tracker = { seq: jobSeq, fileDone: false, fileOk: false, storDone: false, storOk: false, settled: false }
    const maybeSettle = () => {
      if (tracker.settled || !tracker.fileDone || !tracker.storDone) return
      tracker.settled = true
      if (tracker.storOk === null && !tracker.fileOk) {
        // 镜像任务已被更新的写入取代且本次文件写失败：交由后续写入按 seq 结算，不提前误报
        return
      }
      const ok = tracker.fileOk === true || tracker.storOk === true
      if (ok) {
        if (jobSeq > persistedSeq) persistedSeq = jobSeq
        lastWriteError = ''
        settleFlushWaiters(jobSeq, true, '')
      } else {
        lastWriteError = 'write-failed'
        dirty = true
        settleFlushWaiters(jobSeq, false, lastWriteError)
      }
    }
    mirrorStorage(text, sig, false, prevFileSig, (ok) => {
      tracker.storDone = true
      tracker.storOk = ok
      maybeSettle()
    })
    writeFileBand9(text, sig, prevFileSig, true, (ok) => {
      tracker.fileDone = true
      tracker.fileOk = ok === true
      maybeSettle()
    })
    return
  }
  try {
    file.writeText({
      uri: PATH,
      text: text,
      success() {
        writing = false
        if (jobSeq > persistedSeq) persistedSeq = jobSeq
        lastWriteError = ''
        settleFlushWaiters(jobSeq, true, '')
        if (pending) {
          pending = false
          dirty = true
          flush()
        } else if (!dirty) {
          unflushedKeys = Object.create(null)
          unflushedReset = false
        }
      },
      fail() {
        writing = false
        // 写失败：保留脏标记，下次 set 会重新触发落盘
        dirty = true
        lastWriteError = 'write-failed'
        settleFlushWaiters(jobSeq, false, lastWriteError)
        if (pending) {
          pending = false
          flush()
        }
      }
    })
  } catch (e) {
    writing = false
    dirty = true
    lastWriteError = 'write-failed'
    settleFlushWaiters(jobSeq, false, lastWriteError)
    if (pending) {
      pending = false
      flush()
    }
  }
}

function schedule() {
  if (timer) clearTimeout(timer)
  timer = setTimeout(flush, FLUSH_DELAY_MS)
}

function flushQueue() {
  const list = waiters
  waiters = []
  waiterSet = new Set()
  list.forEach((fn) => {
    try {
      fn(data, lastReadOk)
    } catch (e) {}
  })
}

function applyParsed(parsed) {
  if (!parsed) return
  if (dirty || writing || pending) {
    if (!unflushedReset) {
      const keys = Object.keys(parsed)
      for (let i = 0; i < keys.length; i++) {
        const k = keys[i]
        if (!unflushedKeys[k]) data[k] = parsed[k]
      }
    }
  } else {
    data = parsed
  }
  revision++
}

function chooseBand9Record(fileText, storText, metaText, restoredAtStart) {
  const fileObj = parseObj(fileText)
  const storObj = parseObj(storText)
  const fileSig = fileObj ? sigOf(fileText) : ''
  const storSig = storObj ? sigOf(storText) : ''
  const parts = metaText ? String(metaText).split('|') : []
  const metaOk = parts.length >= 2 ? parts[0] : ''
  const metaCurr = parts.length >= 2 ? parts[1] : ''
  const metaPrev = parts.length >= 3 ? parts[2] : ''

  if (restoredAtStart && fileObj && !(metaOk === '0' && storSig === metaCurr)) {
    return { obj: fileObj, text: fileText, sig: fileSig, fromFile: true, syncStorage: true }
  }
  if (fileObj && !storObj) {
    return { obj: fileObj, text: fileText, sig: fileSig, fromFile: true, syncStorage: false }
  }
  if (!fileObj && storObj) {
    return { obj: storObj, text: storText, sig: storSig, fromFile: false, syncStorage: false }
  }
  if (!fileObj && !storObj) {
    return { obj: null, text: '', sig: '', fromFile: false, syncStorage: false }
  }
  if (fileSig === storSig) {
    return { obj: fileObj, text: fileText, sig: fileSig, fromFile: true, syncStorage: false }
  }
  // 两者都合法且内容不同：优先识别「写文件未落盘 / 失败 / 退出回滚」
  if (metaOk === '1' && metaCurr === fileSig && storSig !== metaCurr) {
    return { obj: storObj, text: storText, sig: storSig, fromFile: false, syncStorage: false }
  }
  if (metaOk === '0' && storSig === metaCurr) {
    return { obj: storObj, text: storText, sig: storSig, fromFile: false, syncStorage: false }
  }
  if (metaOk === '1' && storSig === metaCurr && fileSig === metaPrev) {
    return { obj: storObj, text: storText, sig: storSig, fromFile: false, syncStorage: false }
  }
  if (metaOk === '1' && storSig === metaCurr && fileSig !== metaPrev && fileSig !== metaCurr) {
    return { obj: fileObj, text: fileText, sig: fileSig, fromFile: true, syncStorage: false }
  }
  return { obj: storObj, text: storText, sig: storSig, fromFile: false, syncStorage: false }
}

function readDiskBand9() {
  const restoredAtStart = typeof globalThis !== 'undefined' && !!globalThis.__bbJustRestored
  let left = 3
  let fileText = ''
  let storText = ''
  let metaText = ''
  let anyOk = false
  const finish = () => {
    left--
    if (left > 0) return
    const chosen = chooseBand9Record(fileText, storText, metaText, restoredAtStart)
    if (chosen.obj) {
      if (chosen.fromFile) lastFileSig = chosen.sig
      else storLastSig = chosen.sig
      applyParsed(chosen.obj)
      if (chosen.syncStorage && !dirty && !writing && !pending) {
        mirrorStorage(chosen.text, chosen.sig, true, '')
      }
    }
    finishRead(anyOk)
  }
  readFile((text, ok) => {
    fileText = text
    // 只统计能产出数据的来源：文件与 storage 镜像；meta 仅作仲裁，单独成功不代表有数据
    if (ok) anyOk = true
    finish()
  })
  safeStorageGet(STORAGE_KEY, (val, ok) => {
    storText = val
    if (ok) anyOk = true
    finish()
  })
  safeStorageGet(STORAGE_META_KEY, (val) => {
    metaText = val
    finish()
  })
}

function finishRead(ok) {
  ready = true
  reading = false
  lastReadOk = ok !== false
  readUnconfirmed = !lastReadOk
  if (dirty && timer == null) flush()
  flushQueue()
}

function readDisk() {
  reading = true
  ready = false
  if (USE_BAND9_PERSIST) {
    readDiskBand9()
    return
  }
  readFile((text, ok) => {
    if (ok) applyParsed(parseObj(text))
    finishRead(ok)
  })
}

function init(cb) {
  if (typeof cb === 'function') {
    if (ready) {
      try {
        cb(data, lastReadOk)
      } catch (e) {}
      return
    }
    // 同一回调在等待期间重复注册只保留一份，避免页面反复 show 把回调堆满队列
    if (!waiterSet.has(cb)) {
      waiterSet.add(cb)
      waiters.push(cb)
    }
  }
  if (reading) return
  readDisk()
}

function reload(cb) {
  if (typeof cb === 'function' && !waiterSet.has(cb)) {
    waiterSet.add(cb)
    waiters.push(cb)
  }
  if (reading) return
  readDisk()
}

function get(key, def) {
  if (data[key] === undefined) return def
  return data[key]
}

function set(key, value) {
  if (data[key] === value) return value
  data[key] = value
  unflushedKeys[key] = true
  dirty = true
  mutSeq++
  revision++
  schedule()
  return value
}

function remove(key) {
  if (data[key] === undefined && ready && !reading) return
  delete data[key]
  unflushedKeys[key] = true
  dirty = true
  mutSeq++
  revision++
  schedule()
}

function all() {
  return data
}

function reset() {
  data = {}
  unflushedReset = true
  unflushedKeys = Object.create(null)
  dirty = true
  mutSeq++
  revision++
  schedule()
}

function rev() {
  return revision
}

/** 最近一次读盘是否成功；失败时数据为内存现状（可能含等待期间写入），调用方可据此降级 */
function readFailed() {
  return !lastReadOk
}

/** 测试专用：收紧/放宽无响应读盘的重试节奏 */
function _tuneRead(opts) {
  if (opts && typeof opts.timeoutMs === 'number' && opts.timeoutMs >= 0) readTimeoutMs = opts.timeoutMs
  if (opts && typeof opts.retries === 'number' && opts.retries >= 0) readRetries = opts.retries
}

export default { init, reload, get, set, remove, all, reset, flush, rev, readFailed, _tuneRead, PATH }
