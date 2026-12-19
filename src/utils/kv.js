/**
 * 轻量 KV：整份 JSON 存一个文件，内存缓存 + 防抖落盘。
 *
 * 读盘策略：
 *   - 单例化后一进程只在首次 init() 读盘一次，就绪后直接走内存；
 *     提供 reload(cb) 逃生口供显式强制重读
 *   - 读盘返回时若已有本地未落盘改动（dirty / writing / pending），
 *     只把磁盘值合并进未写过的键，避免启动早期「页面先写、读盘后到」冲掉新值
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
let queue = []
let dirty = false
let writing = false
let pending = false
let revision = 0
let unflushedKeys = Object.create(null)
let unflushedReset = false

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

function safeStorageGet(key, cb) {
  let done = false
  const fin = (val) => {
    if (done) return
    done = true
    cb(val)
  }
  try {
    storage.get({
      key,
      success(res) { fin(storageVal(res)) },
      fail() { fin('') }
    })
  } catch (e) {
    fin('')
  }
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

function drainStorage() {
  if (storBusy || !storNext) return
  const job = storNext
  storNext = null
  storBusy = true
  storInflight = job
  const after = () => {
    storInflight = null
    storBusy = false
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
            writeStorageMeta(true, job.sig, job.prevFileSig, after)
            return
          }
          after()
        })
      },
      fail() {
        if (storNext) {
          after()
        } else {
          clearStorageMirror(after)
        }
      }
    })
  } catch (e) {
    if (storNext) {
      after()
    } else {
      clearStorageMirror(after)
    }
  }
}

function mirrorStorage(text, sig, fileOk, prevFileSig) {
  if (!USE_BAND9_PERSIST) return
  storNext = { text, sig, fileOk: fileOk === true, prevFileSig: prevFileSig || '' }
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

function writeFileBand9(text, sig, prevFileSig, canRetry) {
  ensureKvDir(() => {
    try {
      file.writeText({
        uri: PATH,
        text: text,
        success() {
          lastFileSig = sig
          markFileSyncedOnStorage(sig, prevFileSig)
          writing = false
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
            writeFileBand9(text, sig, prevFileSig, false)
            return
          }
          writing = false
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
        writeFileBand9(text, sig, prevFileSig, false)
        return
      }
      writing = false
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

function flush() {
  if (timer) {
    clearTimeout(timer)
    timer = null
  }
  if (!dirty) return
  dirty = false
  if (writing) {
    // 正在写：本次改动合并到写完后的补写
    pending = true
    return
  }
  writing = true
  let text = ''
  try {
    // 唯一一次序列化
    text = JSON.stringify(data)
  } catch (e) {
    writing = false
    dirty = true
    return
  }
  if (USE_BAND9_PERSIST) {
    const sig = sigOf(text)
    const prevFileSig = lastFileSig
    mirrorStorage(text, sig, false, prevFileSig)
    writeFileBand9(text, sig, prevFileSig, true)
    return
  }
  try {
    file.writeText({
      uri: PATH,
      text: text,
      success() {
        writing = false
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
      }
    })
  } catch (e) {
    writing = false
    dirty = true
  }
}

function schedule() {
  if (timer) clearTimeout(timer)
  timer = setTimeout(flush, FLUSH_DELAY_MS)
}

function flushQueue() {
  const list = queue
  queue = []
  list.forEach((fn) => {
    try {
      fn(data)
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
    ready = true
    reading = false
    flushQueue()
  }
  try {
    file.readText({
      uri: PATH,
      success(res) {
        fileText = res && typeof res.text === 'string' ? res.text : ''
        finish()
      },
      fail() { finish() }
    })
  } catch (e) {
    finish()
  }
  safeStorageGet(STORAGE_KEY, (val) => {
    storText = val
    finish()
  })
  safeStorageGet(STORAGE_META_KEY, (val) => {
    metaText = val
    finish()
  })
}

function readDisk() {
  reading = true
  if (USE_BAND9_PERSIST) {
    readDiskBand9()
    return
  }
  file.readText({
    uri: PATH,
    success(res) {
      applyParsed(parseObj(res && res.text))
      ready = true
      reading = false
      flushQueue()
    },
    fail() {
      ready = true
      reading = false
      flushQueue()
    }
  })
}

function init(cb) {
  if (cb) queue.push(cb)
  if (reading) return
  if (ready) {
    flushQueue()
    return
  }
  readDisk()
}

function reload(cb) {
  if (cb) queue.push(cb)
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
  revision++
  schedule()
  return value
}

function remove(key) {
  if (data[key] === undefined && ready && !reading) return
  delete data[key]
  unflushedKeys[key] = true
  dirty = true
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
  revision++
  schedule()
}

function rev() {
  return revision
}

export default { init, reload, get, set, remove, all, reset, flush, rev, PATH }
