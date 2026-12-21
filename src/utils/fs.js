/**
 * 文件能力封装：统一失败降级，页面不直接碰 @system.file。
 *
 * 手环 9（Vela 4）：真机 @system.file 对 internal://files/bandbox/ 存在写失败/目录异常/
 * 退出丢失或回滚现象，而 @system.storage 可稳定跨重启保留。故仅 PROFILE === 'band9'
 * 时，对 internal://files/bandbox/ 下的数据（排除 qa/ 测试钩子与 store.json.bak）透明
 * 启用 @system.storage 双写与读取/列表/存在性/重命名/删除兜底；其它机型保持纯文件单路径零改动。
 */
import file from '@system.file'
import storage from '@system.storage'
import { PROFILE } from '../common/layout.js'

const USE_BAND9_PERSIST = PROFILE === 'band9'
const BAND9_DIR = 'internal://files/bandbox'
const BAND9_ROOT = BAND9_DIR + '/'
const FS_IDX_KEY = 'bb_fs_idx'
const KV_STORE_KEY = 'bb_kv_store'
const KV_META_KEY = 'bb_kv_meta'
const CHUNK_CHARS = 4096

// 串行队列：单个 job 无响应的放行时间；超时按「未确认」处理，写操作会重新核对落盘内容
let jobTimeoutMs = 6000
let confirmTimeoutMs = 1500
const JOB_TIMEOUT_CODE = 308

// 仅 PROFILE === 'band9' 使用的状态
let idxReady = false
let idxLoadFailed = false
let fsIdx = { v: 1, n: 0, e: {} }
let opQueue = []
let opBusy = false
let realDirs = Object.create(null)

function normDir(uri) {
  const s = String(uri || '')
  // 保留 internal://<area>/ 根前缀；其余目录去掉尾斜杠，
  // 避免 Vela 4 的 file.mkdir({ recursive: true }) 对尾斜杠报 errno -17 (EEXIST)
  const m = /^([a-z]+:\/\/[^/]+\/)(.+)$/i.exec(s)
  if (!m) return s
  return m[1] + m[2].replace(/\/+$/, '')
}

function managedRel(uri) {
  if (!USE_BAND9_PERSIST || typeof uri !== 'string') return null
  if (uri === BAND9_DIR) return ''
  if (uri.indexOf(BAND9_ROOT) !== 0) return null
  let rel = uri.slice(BAND9_ROOT.length).replace(/\/+/g, '/').replace(/^\/+|\/+$/g, '')
  if (rel) {
    const parts = rel.split('/')
    for (let i = 0; i < parts.length; i++) {
      if (!parts[i] || parts[i] === '.' || parts[i] === '..') return null
    }
  }
  if (rel === 'qa' || rel.indexOf('qa/') === 0) return null
  if (rel === 'store.json.bak') return null
  return rel
}

function parentDirUri(uri) {
  const s = normDir(uri)
  const idx = s.lastIndexOf('/')
  if (idx <= 'internal://files'.length) return BAND9_DIR
  return s.slice(0, idx)
}

function sigOf(str) {
  let h = 2166136261
  const s = String(str == null ? '' : str)
  for (let i = 0; i < s.length; i++) {
    h ^= s.charCodeAt(i)
    h = (h + (h << 1) + (h << 4) + (h << 7) + (h << 8) + (h << 24)) >>> 0
  }
  return s.length + ':' + ('00000000' + h.toString(16)).slice(-8)
}

function utf8Len(str) {
  let n = 0
  for (let i = 0; i < str.length; i++) {
    const c = str.charCodeAt(i)
    if (c < 0x80) n += 1
    else if (c < 0x800) n += 2
    else if (c >= 0xd800 && c <= 0xdbff && i + 1 < str.length) {
      const c2 = str.charCodeAt(i + 1)
      if (c2 >= 0xdc00 && c2 <= 0xdfff) {
        n += 4
        i++
      } else {
        n += 3
      }
    } else {
      n += 3
    }
  }
  return n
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

function storGet(key, cb) {
  let done = false
  const fin = (val, ok) => {
    if (done) return
    done = true
    cb(val, ok)
  }
  try {
    storage.get({
      key,
      success(res) { fin(storageVal(res), true) },
      fail() { fin('', false) }
    })
  } catch (e) {
    fin('', false)
  }
}

function storSet(key, value, cb) {
  let done = false
  const fin = (ok) => {
    if (done) return
    done = true
    if (cb) cb(ok)
  }
  try {
    storage.set({
      key,
      value,
      success() { fin(true) },
      fail() { fin(false) }
    })
  } catch (e) {
    fin(false)
  }
}

function storDel(key, cb) {
  let done = false
  const fin = () => {
    if (done) return
    done = true
    if (cb) cb()
  }
  try {
    storage.delete({ key, success: fin, fail: fin })
  } catch (e) {
    fin()
  }
}

function enqueue(cb, task, opts) {
  opts = opts || {}
  opQueue.push({
    cb,
    task,
    timeoutMs: typeof opts.timeoutMs === 'number' ? opts.timeoutMs : jobTimeoutMs,
    confirm: opts.confirm || null
  })
  drainQueue()
}

function drainQueue() {
  if (opBusy || opQueue.length === 0) return
  opBusy = true
  const job = opQueue.shift()
  let done = false
  let opTimer = null
  let confirmTimer = null
  // 原生回调通常在 task 返回后才执行。先封住重复/迟到回调，再通知页面；
  // 即使页面已销毁、更新视图抛错，后续读写也必须继续按入队顺序执行。
  function finish() {
    if (done) return
    done = true
    if (opTimer != null) {
      clearTimeout(opTimer)
      opTimer = null
    }
    if (confirmTimer != null) {
      clearTimeout(confirmTimer)
      confirmTimer = null
    }
    try {
      if (job.cb) job.cb.apply(null, arguments)
    } finally {
      opBusy = false
      drainQueue()
    }
  }
  try {
    job.task(finish)
  } catch (e) {
    if (!done) finish(null, 300)
    return
  }
  if (done) return
  // 单个 job 无响应只卡自己：超时后放行后续操作，写超时再重新核对实际落盘内容
  opTimer = setTimeout(() => {
    opTimer = null
    if (done) return
    if (!job.confirm) {
      finish(null, JOB_TIMEOUT_CODE)
      return
    }
    let confirmed = false
    const onConfirm = (ok, code) => {
      if (confirmed || done) return
      confirmed = true
      if (confirmTimer != null) {
        clearTimeout(confirmTimer)
        confirmTimer = null
      }
      finish(!!ok, ok ? null : (code || JOB_TIMEOUT_CODE))
    }
    try {
      job.confirm(onConfirm)
    } catch (e) {
      onConfirm(false, JOB_TIMEOUT_CODE)
      return
    }
    confirmTimer = setTimeout(() => onConfirm(false, JOB_TIMEOUT_CODE), confirmTimeoutMs)
  }, job.timeoutMs)
}

function ensureIdx(cb) {
  if (idxReady && !idxLoadFailed) {
    cb(true)
    return
  }
  storGet(FS_IDX_KEY, (val, ok) => {
    if (!ok) {
      idxLoadFailed = true
      cb(false)
      return
    }
    const parsed = parseObj(val)
    if (parsed && parsed.v === 1 && parsed.e && typeof parsed.e === 'object' && !Array.isArray(parsed.e)) {
      const n = Number(parsed.n)
      fsIdx = { v: 1, n: isFinite(n) && n >= 0 ? Math.floor(n) : 0, e: parsed.e }
    } else {
      fsIdx = { v: 1, n: 0, e: {} }
    }
    idxReady = true
    idxLoadFailed = false
    cb(true)
  })
}

function saveIdx(nextIdx, cb) {
  let text = ''
  try {
    text = JSON.stringify(nextIdx)
  } catch (e) {
    cb(false)
    return
  }
  storSet(FS_IDX_KEY, text, (ok) => {
    if (ok) fsIdx = nextIdx
    cb(ok)
  })
}

function splitChunks(str) {
  if (str.length === 0) return ['=']
  const out = []
  let i = 0
  while (i < str.length) {
    let end = Math.min(str.length, i + CHUNK_CHARS)
    if (end < str.length) {
      const c = str.charCodeAt(end - 1)
      if (c >= 0xd800 && c <= 0xdbff && end > i + 1) end--
    }
    out.push('=' + str.slice(i, end))
    i = end
  }
  return out
}

function chunkKey(prefix, count, idx) {
  return count === 1 ? prefix : prefix + '_' + idx
}

function writeChunks(prefix, chunks, cb) {
  const count = chunks.length
  const rollback = (upto, done) => {
    if (upto <= 0) {
      done()
      return
    }
    let left = upto
    const fin = () => {
      left--
      if (left === 0) done()
    }
    for (let i = 0; i < upto; i++) {
      storDel(chunkKey(prefix, count, i), fin)
    }
  }
  const step = (i) => {
    if (i >= count) {
      cb(true)
      return
    }
    storSet(chunkKey(prefix, count, i), chunks[i], (ok) => {
      if (!ok) {
        rollback(i, () => cb(false))
        return
      }
      step(i + 1)
    })
  }
  step(0)
}

function readChunks(entry, cb) {
  if (!entry || typeof entry.k !== 'string' || !entry.k || !(entry.c >= 1)) {
    cb(null)
    return
  }
  const count = Math.floor(entry.c)
  const parts = []
  const step = (i) => {
    if (i >= count) {
      cb(parts.join(''))
      return
    }
    storGet(chunkKey(entry.k, count, i), (val, ok) => {
      if (!ok || !val || val.charAt(0) !== '=') {
        cb(null)
        return
      }
      parts.push(val.slice(1))
      step(i + 1)
    })
  }
  step(0)
}

function deleteChunks(entry, cb) {
  if (!entry || entry.d || typeof entry.k !== 'string' || !(entry.c >= 1)) {
    if (cb) cb()
    return
  }
  const count = Math.floor(entry.c)
  let left = count
  const fin = () => {
    left--
    if (left === 0 && cb) cb()
  }
  for (let i = 0; i < count; i++) {
    storDel(chunkKey(entry.k, count, i), fin)
  }
}

function rawReadText(uri, cb) {
  try {
    file.readText({
      uri,
      success(res) {
        if (cb) cb(res && res.text !== undefined ? res.text : '', null)
      },
      fail(res, code) {
        if (cb) cb(null, code || 300)
      }
    })
  } catch (e) {
    if (cb) cb(null, 300)
  }
}

function rawWriteText(uri, text, cb) {
  try {
    file.writeText({
      uri,
      text,
      success() {
        if (cb) cb(true, null)
      },
      fail(res, code) {
        if (cb) cb(false, code || 300)
      }
    })
  } catch (e) {
    if (cb) cb(false, 300)
  }
}

function rawList(uri, cb) {
  try {
    file.list({
      uri,
      success(res) {
        const arr = (res && res.fileList) || []
        if (cb) cb(arr, null)
      },
      fail(res, code) {
        if (cb) cb([], code || 300)
      }
    })
  } catch (e) {
    if (cb) cb([], 300)
  }
}

function rawMkdir(uri, cb) {
  try {
    file.mkdir({
      uri: normDir(uri),
      recursive: true,
      success() {
        if (cb) cb(true, null)
      },
      fail(res, code) {
        if (cb) cb(false, code || 300)
      }
    })
  } catch (e) {
    if (cb) cb(false, 300)
  }
}

function rawRemove(uri, cb) {
  try {
    file.delete({
      uri,
      success() {
        if (cb) cb(true, null)
      },
      fail(res, code) {
        if (cb) cb(false, code || 300)
      }
    })
  } catch (e) {
    if (cb) cb(false, 300)
  }
}

function rawExists(uri, cb) {
  try {
    file.access({
      uri,
      success() {
        if (cb) cb(true)
      },
      fail() {
        if (cb) cb(false)
      }
    })
  } catch (e) {
    if (cb) cb(false)
  }
}

function rawRename(srcUri, dstUri, cb) {
  try {
    file.move({
      srcUri,
      dstUri,
      success() {
        if (cb) cb(true, null)
      },
      fail(res, code) {
        if (cb) cb(false, code || 300)
      }
    })
  } catch (e) {
    if (cb) cb(false, 300)
  }
}

function ensureRealDir(uri, cb) {
  const dir = normDir(uri)
  if (realDirs[dir]) {
    cb(true, null)
    return
  }
  rawMkdir(dir, (ok, code) => {
    if (ok) {
      realDirs[dir] = true
      cb(true, null)
      return
    }
    rawExists(dir, (alreadyExists) => {
      if (alreadyExists) {
        realDirs[dir] = true
        cb(true, null)
      } else {
        cb(false, code || 300)
      }
    })
  })
}

function writeFileWithDir(uri, text, cb) {
  const parent = parentDirUri(uri)
  ensureRealDir(parent, () => {
    rawWriteText(uri, text, (ok, code) => {
      if (!ok) delete realDirs[parent]
      cb(ok, code)
    })
  })
}

function clearKvMirror(cb) {
  storDel(KV_STORE_KEY, () => storDel(KV_META_KEY, cb))
}

function readKvStoreBand9(uri, cb) {
  rawReadText(uri, (fileText, fileCode) => {
    storGet(KV_STORE_KEY, (storText, storOk) => {
      storGet(KV_META_KEY, (metaText) => {
        const fileObj = parseObj(fileText)
        const storObj = storOk ? parseObj(storText) : null
        const fileSig = fileObj ? sigOf(fileText) : ''
        const storSig = storObj ? sigOf(storText) : ''
        const parts = metaText ? String(metaText).split('|') : []
        const metaOk = parts.length >= 2 ? parts[0] : ''
        const metaCurr = parts.length >= 2 ? parts[1] : ''
        const metaPrev = parts.length >= 3 ? parts[2] : ''
        if (storObj && (
          !fileObj ||
          (metaOk === '0' && storSig === metaCurr) ||
          (metaOk === '1' && metaCurr === fileSig && storSig !== metaCurr) ||
          (metaOk === '1' && storSig === metaCurr && fileSig === metaPrev)
        )) {
          cb(storText, null)
          return
        }
        if (fileText !== null) {
          cb(fileText, null)
          return
        }
        if (storObj) {
          cb(storText, null)
          return
        }
        cb(null, fileCode || 300)
      })
    })
  })
}

function writeKvStoreBand9(uri, text, cb) {
  const sig = sigOf(text)
  storSet(KV_STORE_KEY, text, (storOk) => {
    const afterMeta = () => {
      writeFileWithDir(uri, text, (fileOk, fileCode) => {
        if (storOk && fileOk) {
          storSet(KV_META_KEY, '1|' + sig + '|', () => cb(true, null))
          return
        }
        if (!storOk && fileOk) {
          clearKvMirror(() => cb(true, null))
          return
        }
        if (storOk) {
          cb(true, null)
          return
        }
        cb(false, fileCode || 300)
      })
    }
    if (storOk) {
      storSet(KV_META_KEY, '0|' + sig + '|', afterMeta)
    } else {
      afterMeta()
    }
  })
}

function putStorageEntry(rel, text, fileFlag, cb) {
  const chunks = splitChunks(text)
  const nextN = fsIdx.n + 1
  const prefix = 'bb_f_' + nextN
  const prevEntry = fsIdx.e[rel]
  writeChunks(prefix, chunks, (chunksOk) => {
    if (!chunksOk) {
      cb(false, null)
      return
    }
    const nextMap = Object.assign({}, fsIdx.e)
    const nextEntry = {
      k: prefix,
      c: chunks.length,
      m: Date.now(),
      l: utf8Len(text),
      f: fileFlag ? 1 : 0
    }
    nextMap[rel] = nextEntry
    const nextIdx = { v: 1, n: nextN, e: nextMap }
    saveIdx(nextIdx, (idxSaved) => {
      if (!idxSaved) {
        deleteChunks(nextEntry, () => cb(false, null))
        return
      }
      if (prevEntry && !prevEntry.d) {
        deleteChunks(prevEntry, () => cb(true, nextEntry))
      } else {
        cb(true, nextEntry)
      }
    })
  })
}

function dropStorageEntry(rel, cb) {
  const prevEntry = fsIdx.e[rel]
  if (!prevEntry) {
    cb()
    return
  }
  const nextMap = Object.assign({}, fsIdx.e)
  delete nextMap[rel]
  const nextIdx = { v: 1, n: fsIdx.n, e: nextMap }
  saveIdx(nextIdx, (ok) => {
    if (ok && !prevEntry.d) deleteChunks(prevEntry, cb)
    else cb()
  })
}

function readManagedText(uri, rel, cb) {
  ensureIdx((idxOk) => {
    const entry = idxOk ? fsIdx.e[rel] : null
    if (entry) {
      if (entry.d) {
        cb(null, 301)
        return
      }
      readChunks(entry, (text) => {
        if (text !== null) {
          cb(text, null)
          return
        }
        rawReadText(uri, cb)
      })
      return
    }
    rawReadText(uri, cb)
  })
}

function writeManagedText(uri, rel, str, cb) {
  ensureIdx((idxOk) => {
    const afterStorage = (storOk, savedEntry) => {
      writeFileWithDir(uri, str, (fileOk, fileCode) => {
        if (storOk && fileOk) {
          const nextMap = Object.assign({}, fsIdx.e)
          nextMap[rel] = Object.assign({}, savedEntry, { f: 1 })
          saveIdx({ v: 1, n: fsIdx.n, e: nextMap }, () => cb(true, null))
          return
        }
        if (!storOk && fileOk) {
          if (idxOk) {
            dropStorageEntry(rel, () => cb(true, null))
          } else {
            cb(true, null)
          }
          return
        }
        if (storOk) {
          cb(true, null)
          return
        }
        cb(false, fileCode || 300)
      })
    }
    if (!idxOk) {
      afterStorage(false, null)
      return
    }
    putStorageEntry(rel, str, false, afterStorage)
  })
}

function removeManagedFile(uri, rel, cb) {
  ensureIdx((idxOk) => {
    const prevEntry = idxOk ? fsIdx.e[rel] : null
    rawRemove(uri, (fileOk, fileCode) => {
      if (!idxOk) {
        cb(fileOk, fileOk ? null : (fileCode || 300))
        return
      }
      const hadLive = !!(prevEntry && !prevEntry.d)
      if (!hadLive && !fileOk) {
        cb(false, fileCode || 300)
        return
      }
      const nextMap = Object.assign({}, fsIdx.e)
      nextMap[rel] = { d: 1 }
      saveIdx({ v: 1, n: fsIdx.n, e: nextMap }, (idxSaved) => {
        const fin = () => {
          const ok = fileOk || (hadLive && idxSaved)
          cb(ok, ok ? null : (fileCode || 300))
        }
        if (idxSaved && hadLive) {
          deleteChunks(prevEntry, fin)
        } else {
          fin()
        }
      })
    })
  })
}

function existsManaged(uri, rel, cb) {
  ensureIdx((idxOk) => {
    if (!idxOk) {
      rawExists(uri, cb)
      return
    }
    const entry = fsIdx.e[rel]
    if (entry) {
      cb(!entry.d)
      return
    }
    rawExists(uri, cb)
  })
}

function listManaged(uri, dirRel, cb) {
  const dirWithSlash = uri.endsWith('/') ? uri : uri + '/'
  ensureIdx((idxOk) => {
    const out = Object.create(null)
    if (idxOk) {
      const prefix = dirRel ? dirRel + '/' : ''
      const keys = Object.keys(fsIdx.e)
      for (let i = 0; i < keys.length; i++) {
        const rel = keys[i]
        const rec = fsIdx.e[rel]
        if (!rec || rec.d) continue
        if (prefix) {
          if (rel.indexOf(prefix) !== 0) continue
          const rest = rel.slice(prefix.length)
          if (!rest || rest.indexOf('/') >= 0) continue
          out[rest] = { uri: dirWithSlash + rest, length: rec.l || 0, lastModifiedTime: rec.m || 0 }
        } else {
          if (!rel || rel.indexOf('/') >= 0) continue
          out[rel] = { uri: dirWithSlash + rel, length: rec.l || 0, lastModifiedTime: rec.m || 0 }
        }
      }
    }
    rawList(dirWithSlash, (fileArr, fileErr) => {
      const arr = fileArr || []
      for (let i = 0; i < arr.length; i++) {
        const it = arr[i]
        const raw = typeof it === 'string' ? it : (it && it.uri ? String(it.uri) : '')
        const base = raw.split('/').pop() || ''
        if (!base || base === '.' || base === '..') continue
        const childRel = dirRel ? dirRel + '/' + base : base
        if (idxOk && fsIdx.e[childRel]) continue
        out[base] = {
          uri: dirWithSlash + base,
          length: (it && it.length) || 0,
          lastModifiedTime: (it && it.lastModifiedTime) || 0
        }
      }
      const listRes = []
      const names = Object.keys(out)
      for (let i = 0; i < names.length; i++) listRes.push(out[names[i]])
      cb(listRes, idxOk || !fileErr ? null : fileErr)
    })
  })
}

function renameManaged(srcUri, srcRel, dstUri, dstRel, cb) {
  ensureIdx((idxOk) => {
    if (!idxOk) {
      rawRename(srcUri, dstUri, cb)
      return
    }
    const readSrc = (done) => {
      const entry = fsIdx.e[srcRel]
      if (entry) {
        if (entry.d) {
          done(null, 301)
          return
        }
        readChunks(entry, (text) => {
          if (text !== null) done(text, null)
          else rawReadText(srcUri, done)
        })
        return
      }
      rawReadText(srcUri, done)
    }
    readSrc((text, readCode) => {
      if (text === null) {
        cb(false, readCode || 301)
        return
      }
      if (srcRel === dstRel) {
        cb(true, null)
        return
      }
      const prevSrc = fsIdx.e[srcRel]
      putStorageEntry(dstRel, text, false, (storOk, dstEntry) => {
        if (!storOk) {
          rawRename(srcUri, dstUri, (fileOk, fileCode) => {
            if (fileOk) {
              const nextMap = Object.assign({}, fsIdx.e)
              delete nextMap[dstRel]
              nextMap[srcRel] = { d: 1 }
              saveIdx({ v: 1, n: fsIdx.n, e: nextMap }, () => {
                if (prevSrc && !prevSrc.d) deleteChunks(prevSrc, () => cb(true, null))
                else cb(true, null)
              })
            } else {
              cb(false, fileCode || 300)
            }
          })
          return
        }
        const finishFile = () => {
          rawRename(srcUri, dstUri, (moveOk) => {
            const afterFile = (fileSynced) => {
              if (!fileSynced) {
                cb(true, null)
                return
              }
              const nextMap = Object.assign({}, fsIdx.e)
              nextMap[dstRel] = Object.assign({}, dstEntry, { f: 1 })
              saveIdx({ v: 1, n: fsIdx.n, e: nextMap }, () => cb(true, null))
            }
            if (moveOk) {
              afterFile(true)
              return
            }
            writeFileWithDir(dstUri, text, (wOk) => {
              rawRemove(srcUri, () => afterFile(wOk))
            })
          })
        }
        const nextMap = Object.assign({}, fsIdx.e)
        nextMap[srcRel] = { d: 1 }
        saveIdx({ v: 1, n: fsIdx.n, e: nextMap }, (tombOk) => {
          if (tombOk && prevSrc && !prevSrc.d) deleteChunks(prevSrc, finishFile)
          else finishFile()
        })
      })
    })
  })
}

export function readText(uri, cb) {
  const rel = managedRel(uri)
  if (rel === null) {
    rawReadText(uri, cb)
    return
  }
  enqueue(cb, (fin) => {
    if (rel === 'store.json') readKvStoreBand9(uri, fin)
    else readManagedText(uri, rel, fin)
  })
}

export function writeText(uri, text, cb) {
  const rel = managedRel(uri)
  if (rel === null) {
    rawWriteText(uri, text, cb)
    return
  }
  const str = text === undefined || text === null ? '' : String(text)
  const sig = sigOf(str)
  enqueue(cb, (fin) => {
    if (rel === 'store.json') writeKvStoreBand9(uri, str, fin)
    else writeManagedText(uri, rel, str, fin)
  }, {
    timeoutMs: jobTimeoutMs,
    // 写超时不代表落盘失败：重新读回实际内容比对，避免把未确认状态当成成功/失败
    confirm: (fin) => {
      if (rel === 'store.json') {
        readKvStoreBand9(uri, (actual) => {
          fin(actual != null && sigOf(actual) === sig, null)
        })
      } else {
        readManagedText(uri, rel, (actual) => {
          fin(actual === str, null)
        })
      }
    }
  })
}

export function list(uri, cb) {
  const rel = managedRel(uri)
  if (rel === null) {
    rawList(uri, cb)
    return
  }
  enqueue(cb, (fin) => listManaged(uri, rel, fin))
}

export function mkdir(uri, cb) {
  rawMkdir(uri, cb)
}

export function remove(uri, cb) {
  const rel = managedRel(uri)
  if (rel === null) {
    rawRemove(uri, cb)
    return
  }
  enqueue(cb, (fin) => {
    if (rel === 'store.json') {
      rawRemove(uri, (fileOk, fileCode) => {
        clearKvMirror(() => fin(fileOk, fileOk ? null : (fileCode || 300)))
      })
    } else {
      removeManagedFile(uri, rel, fin)
    }
  })
}

export function exists(uri, cb) {
  const rel = managedRel(uri)
  if (rel === null) {
    rawExists(uri, cb)
    return
  }
  enqueue(cb, (fin) => {
    if (rel === 'store.json') {
      rawExists(uri, (yes) => {
        if (yes) fin(true)
        else storGet(KV_STORE_KEY, (val, ok) => fin(!!(ok && parseObj(val))))
      })
    } else {
      existsManaged(uri, rel, fin)
    }
  })
}

export function rename(srcUri, dstUri, cb) {
  const srcRel = managedRel(srcUri)
  const dstRel = managedRel(dstUri)
  if (srcRel === null || dstRel === null || srcRel === 'store.json' || dstRel === 'store.json') {
    rawRename(srcUri, dstUri, cb)
    return
  }
  enqueue(cb, (fin) => renameManaged(srcUri, srcRel, dstUri, dstRel, fin))
}

/*
 * 注意：Vela SDK 的 @system.file 没有 getUsage（不在 API 表里），故不提供 usage()。
 * 需要可用空间时走 @system.device.getAvailableStorage（见 backup.ux 的 probeFreeBytes）。
 */

/** 测试专用：收紧/放宽串行队列的超时节奏 */
export function _tuneQueue(opts) {
  if (opts && typeof opts.jobTimeoutMs === 'number' && opts.jobTimeoutMs >= 0) jobTimeoutMs = opts.jobTimeoutMs
  if (opts && typeof opts.confirmTimeoutMs === 'number' && opts.confirmTimeoutMs >= 0) confirmTimeoutMs = opts.confirmTimeoutMs
}

export function ensureDir(uri, cb) {
  const dir = normDir(uri)
  const rel = managedRel(uri)
  if (rel === null) {
    mkdir(dir, (ok, code) => {
      if (ok) {
        if (cb) cb(true, null)
        return
      }
      exists(dir, (alreadyExists) => {
        if (alreadyExists) {
          if (cb) cb(true, null)
        } else {
          if (cb) cb(false, code || 300)
        }
      })
    })
    return
  }
  enqueue(cb, (fin) => {
    ensureRealDir(dir, () => {
      // 手环 9 受管目录在 @system.storage 兜底可用，即使真实 mkdir/access 失败也放行，
      // 防止 docs.save 等流程在 ensureDir 阶段提前中断。
      ensureIdx((idxOk) => {
        fin(!!(realDirs[dir] || idxOk), realDirs[dir] || idxOk ? null : 300)
      })
    })
  })
}

export default { readText, writeText, list, mkdir, remove, exists, rename, ensureDir, _tuneQueue }
