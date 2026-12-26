/**
 * 全量备份 / 恢复桥接层（页面侧 IO 编排）。
 *
 * 协议真源 src/utils/backupProtocol.js（纯函数）：本文件只负责快照组装、分片停等发送、
 * 恢复分片聚合（乱序可收）与暂存写盘；不 import @system.*（文件走 g.fs，互传走 interconnect）。
 *
 * 备份方向：kv.flush() → 内存快照（kv.all + 逐篇读 notes/lyrics）→ backup_meta →
 *           逐片 chunk，每片等 chunk_ack（2s 超时重发，最多 3 次）→ 等 backup_done。
 * 恢复方向：restore_meta（校验 schemaVersion 与本地空间）→ restore_accept → 逐片 chunk
 *           （边收边更新进度）→ CRC32 + JSON 合法性 → 先写 pending、回读校验、最后写 flag
 *           → restore_staged。任一步失败删暂存、回错误，绝不写 flag。
 */
import {
  MESSAGE_TYPES, ERRORS, MAX_PAYLOAD_BYTES, MAX_SCHEMA_VERSION, PENDING_FILE, READY_FLAG_FILE,
  byteLength, crcHex, splitChunks, joinChunks, buildSnapshot, summarize,
  validateSnapshot, parse, backupReadyMessage, backupMetaMessage, chunkMessage,
  chunkAckMessage, restoreAcceptMessage, restoreStagedMessage, errMessage, buildReadyFlag
} from './backupProtocol'
import { PROFILE } from '../common/layout.js'

/** 仓库当前版本号：与 src/manifest.json 的 versionName 同步（改版本号时一起改）。 */
export const APP_VERSION = '0.2.1'

const ROOT = 'internal://files/bandbox/'
const PENDING = ROOT + PENDING_FILE
const FLAG = ROOT + READY_FLAG_FILE
const ACK_TIMEOUT_MS = 2000
const ACK_MAX_RETRY = 3

export function newId(prefix) {
  return prefix + '-' + Date.now().toString(36) + '-' + Math.random().toString(36).slice(2, 6)
}

/** 文件名编码：仅 % 与 # 转义（与 docs.js encodeDocName 一致）。 */
export function encodeDocName(name) {
  return String(name || '').replace(/[%#]/g, (c) => encodeURIComponent(c))
}

/** 组装备份快照：返回 { json, crc, totalBytes, totalChunks, chunks, summary }。 */
export function buildBackup(opts) {
  const o = opts || {}
  const snap = buildSnapshot({
    kv: o.kv || {},
    notes: Array.isArray(o.notes) ? o.notes : [],
    lyrics: Array.isArray(o.lyrics) ? o.lyrics : [],
    appVersion: APP_VERSION,
    // 来源机型（构建期 profile id）：伴侣端据此显示来源机型与外观图；调用方可显式覆盖。
    deviceProfile: o.deviceProfile || PROFILE
  })
  const json = JSON.stringify(snap)
  const split = splitChunks(json, MAX_PAYLOAD_BYTES)
  return {
    json,
    crc: crcHex(json),
    totalBytes: byteLength(json),
    totalChunks: split.total,
    chunks: split.chunks,
    summary: summarize(snap)
  }
}

/** 分片切分：单片 ≤ MAX_PAYLOAD_BYTES，绝不切断 UTF-16 代理对。 */
export function planChunks(json) {
  return splitChunks(String(json == null ? '' : json), MAX_PAYLOAD_BYTES).chunks
}

/** 恢复接收会话：按 seq 聚合，乱序也接受，重复 seq 只计一次。 */
export function createRestoreSession(maxBytes) {
  return {
    id: '', total: 0, map: {}, received: 0, bytes: 0,
    maxBytes: typeof maxBytes === 'number' && isFinite(maxBytes) && maxBytes > 0 ? maxBytes : 0
  }
}

export function acceptRestoreChunk(session, msg) {
  const seq = msg && msg.seq, total = msg && msg.total
  if (typeof seq !== 'number' || typeof total !== 'number' || !isFinite(seq) || !isFinite(total)) {
    return { ok: false, reason: ERRORS.BAD_SEQ }
  }
  if (total <= 0 || seq < 0 || seq >= total) return { ok: false, reason: ERRORS.BAD_SEQ }
  // total 不得超过 meta 声明大小换算出的片数上界，防止恶意/异常对端无限发送分片撑大 map
  const maxBytes = session.maxBytes || 0
  if (maxBytes > 0 && total > Math.ceil(maxBytes / MAX_PAYLOAD_BYTES) + 2) {
    return { ok: false, reason: ERRORS.BAD_SEQ }
  }
  const id = msg.id == null ? '' : String(msg.id)
  if (session.id !== id) { session.id = id; session.total = total; session.map = {}; session.received = 0; session.bytes = 0 }
  if (session.total !== total) return { ok: false, reason: ERRORS.BAD_SEQ }
  if (session.map[seq] === undefined) {
    const piece = typeof msg.data === 'string' ? msg.data : ''
    if (maxBytes > 0 && session.bytes + piece.length > (maxBytes + MAX_PAYLOAD_BYTES) * 2) {
      return { ok: false, reason: ERRORS.BAD_SEQ }
    }
    session.map[seq] = piece
    session.bytes += piece.length
    session.received++
  }
  const out = { ok: true, done: session.received >= total, received: session.received, total: session.total }
  if (out.done) {
    const arr = []
    for (let i = 0; i < total; i++) arr.push(session.map[i] == null ? '' : session.map[i])
    out.text = joinChunks(arr)
  }
  return out
}

/** 恢复空间判据：可用空间需容纳快照的 2 倍 + 4KB 余量；探测不到（<0/非数值）放行。 */
export function spaceEnough(free, bytes) {
  if (typeof free !== 'number' || !isFinite(free) || free < 0) return true
  return free >= (Number(bytes) || 0) * 2 + 4096
}

function removeBoth(fs, cb) {
  try { fs.remove(PENDING, () => {}) } catch (e) {}
  try { fs.remove(FLAG, () => { if (cb) cb() }) } catch (e) { if (cb) cb() }
}

/** 清空暂存（pending + flag）。 */
export function clearStaging(fs, cb) { removeBoth(fs, cb) }

/**
 * 暂存写盘：先写 pending → 回读校验 → 最后写 flag。
 * 任一步失败删暂存且绝不写 flag（flag 未落盘则下次启动完全不受影响）。
 */
export function stageRestore(opts, cb) {
  const fs = opts.fs, id = opts.id, json = opts.json, crc = opts.crc
  const flagText = buildReadyFlag(id, crc, opts.stagedAt || Date.now())
  try {
    fs.writeText(PENDING, json, (wok) => {
      if (!wok) return removeBoth(fs, () => cb(false, ERRORS.WRITE_FAILED))
      fs.readText(PENDING, (back) => {
        if (back !== json) return removeBoth(fs, () => cb(false, ERRORS.WRITE_FAILED))
        fs.writeText(FLAG, flagText, (fok) => {
          if (!fok) return removeBoth(fs, () => cb(false, ERRORS.WRITE_FAILED))
          cb(true, null)
        })
      })
    })
  } catch (e) { removeBoth(fs, () => cb(false, ERRORS.WRITE_FAILED)) }
}

/**
 * 停等发送：每片等 chunk_ack，超时 2s 重发，最多 3 次。
 * io: { id, chunks, send, setTimeout, clearTimeout, onProgress(seq,total), onDone(ok, reason) }
 * 返回 { onAck(msg), cancel(silent) }。
 */
export function sendChunks(io) {
  const chunks = io.chunks || [], total = chunks.length, id = io.id
  const setTimeoutFn = io.setTimeout || setTimeout, clearTimeoutFn = io.clearTimeout || clearTimeout
  let seq = 0, retries = 0, timer = null, finished = false
  function done(ok, reason) {
    if (finished) return
    finished = true
    if (timer) { clearTimeoutFn(timer); timer = null }
    if (io.onDone) io.onDone(ok, reason)
  }
  function transmit() {
    if (finished) return
    if (io.onProgress) io.onProgress(seq, total)
    io.send(chunkMessage(id, seq, total, chunks[seq]), () => {}, () => {})
    if (timer) clearTimeoutFn(timer)
    timer = setTimeoutFn(() => {
      timer = null
      if (finished) return
      retries++
      if (retries > ACK_MAX_RETRY) return done(false, ERRORS.BAD_SEQ)
      transmit()
    }, ACK_TIMEOUT_MS)
  }
  function onAck(msg) {
    if (finished || !msg || msg.seq !== seq) return
    if (timer) { clearTimeoutFn(timer); timer = null }
    seq++
    retries = 0
    if (seq >= total) return done(true)
    transmit()
  }
  transmit()
  return { onAck, cancel: (silent) => { if (silent) { finished = true; if (timer) { clearTimeoutFn(timer); timer = null } } else done(false, 'cancelled') } }
}

/**
 * 页面桥：把 interconnect 消息与页面状态连接起来。
 * deps: { g, interconnect, docs, notify(ev, data), now, setTimeout, clearTimeout }
 * 返回 { sendReady, startBackup, handle, arm, disarm }。
 */
export function createBackupBridge(deps) {
  const g = deps.g, ic = deps.interconnect, docs = deps.docs
  const notify = deps.notify || function () {}
  const now = deps.now || function () { return Date.now() }
  const setTimeoutFn = deps.setTimeout || setTimeout
  const clearTimeoutFn = deps.clearTimeout || clearTimeout
  let sender = null, restore = null, unsub = null

  function sendRaw(text) { try { ic.send(text, () => {}, () => {}) } catch (e) {} }

  function readDocs(dir, cb) {
    try {
      docs.list(dir, (list) => {
        const items = (list || []).slice(), out = []
        const next = (i) => {
          if (i >= items.length) return cb(out)
          const it = items[i]
          docs.read(dir, it.name, (text) => {
            out.push({ name: it.name, text: text == null ? '' : text })
            next(i + 1)
          })
        }
        next(0)
      })
    } catch (e) { cb([]) }
  }

  /** 打开页面即发 backup_ready（含 KV 键数 / 笔记数 / 歌词数 / 估算字节）。 */
  function sendReady() {
    try { if (!ic.isReady()) ic.init() } catch (e) {}
    const kv = (g.kv && g.kv.all) ? g.kv.all() : {}
    const keys = Object.keys(kv)
    let kvBytes = 0
    try { kvBytes = byteLength(JSON.stringify(kv)) } catch (e) {}
    try {
      docs.list('notes', (notes) => {
        docs.list('lyrics', (lyrics) => {
          const n = notes || [], l = lyrics || []
          const info = { kvKeys: keys, notesCount: n.length, lyricsCount: l.length, estBytes: kvBytes + n.length * 128 + l.length * 256 }
          notify('ready', info)
          sendRaw(backupReadyMessage(newId('bb'), info))
        })
      })
    } catch (e) {
      notify('ready', { kvKeys: keys, notesCount: 0, lyricsCount: 0, estBytes: kvBytes })
    }
  }

  /** 开始备份：flush → 读全部数据 → meta → 停等分片 → 等 backup_done。 */
  function startBackup() {
    if (sender) return
    notify('backup-start', {})
    try { g.kv.flush() } catch (e) {}
    const kv = (g.kv && g.kv.all) ? g.kv.all() : {}
    readDocs('notes', (notes) => {
      readDocs('lyrics', (lyrics) => {
        const id = newId('bk')
        const plan = buildBackup({ kv, notes, lyrics })
        notify('meta', { totalChunks: plan.totalChunks, totalBytes: plan.totalBytes, crc: plan.crc, summary: plan.summary })
        sendRaw(backupMetaMessage(id, plan.json, plan.summary))
        sender = sendChunks({
          id, chunks: plan.chunks, send: sendRaw, setTimeout: setTimeoutFn, clearTimeout: clearTimeoutFn,
          onProgress: (seq, total) => notify('progress', { percent: Math.round((seq / total) * 100) }),
          onDone: (ok, reason) => {
            if (!ok) { sender = null; notify('backup-error', { reason }) }
            else notify('transferred', {})
          }
        })
      })
    })
  }

  /**
   * 恢复前空间校验。freeBytes 由页面注入（@system.device.getAvailableStorage，
   * @system.file 无 getUsage 能力）；探测不到（<0 / 非数值）时放行，绝不因查询失败阻塞恢复。
   */
  function spaceOk(bytes, cb) {
    const probe = typeof deps.freeBytes === 'function' ? deps.freeBytes : null
    if (!probe) return cb(true)
    try {
      probe((free) => cb(spaceEnough(free, bytes)))
    } catch (e) { cb(true) }
  }

  function onRestoreMeta(msg) {
    const sv = msg.schemaVersion
    if (typeof sv !== 'number' || sv < 1 || sv > MAX_SCHEMA_VERSION) {
      sendRaw(restoreStagedMessage(msg.id, false, ERRORS.BAD_SCHEMA_VERSION))
      return
    }
    const maxB = typeof msg.totalBytes === 'number' && msg.totalBytes > 0 ? msg.totalBytes : 0
    restore = { session: createRestoreSession(maxB), id: msg.id, crc: msg.crc, totalBytes: msg.totalBytes }
    spaceOk(msg.totalBytes, (ok) => {
      if (!ok) {
        sendRaw(restoreStagedMessage(msg.id, false, ERRORS.STORAGE_FULL))
        restore = null
        return
      }
      sendRaw(restoreAcceptMessage(msg.id))
      notify('restore-start', {})
    })
  }

  function onChunk(msg) {
    if (!restore) return
    const res = acceptRestoreChunk(restore.session, msg)
    if (!res.ok) { sendRaw(errMessage(msg.id, res.reason)); return }
    sendRaw(chunkAckMessage(msg.id, msg.seq))
    notify('progress', { percent: Math.round((res.received / res.total) * 100) })
    if (!res.done) return
    const text = res.text, id = restore.id, crc = restore.crc
    let snap = null
    try { snap = JSON.parse(text) } catch (e) {}
    const v = validateSnapshot(snap)
    if (crcHex(text) !== String(crc).toLowerCase() || !v.ok) {
      const reason = v.ok ? ERRORS.CRC_MISMATCH : v.reason
      restore = null
      clearStaging(g.fs, () => {
        sendRaw(restoreStagedMessage(id, false, reason))
        notify('restore-failed', { reason })
      })
      return
    }
    stageRestore({ fs: g.fs, id, json: text, crc, stagedAt: now() }, (ok, reason) => {
      restore = null
      if (!ok) {
        sendRaw(restoreStagedMessage(id, false, reason))
        notify('restore-failed', { reason })
        return
      }
      sendRaw(restoreStagedMessage(id, true))
      notify('restore-staged', {})
    })
  }

  function handle(raw) {
    const parsed = parse(raw)
    if (!parsed.ok) return
    const msg = parsed.msg, t = msg.type
    if (t === MESSAGE_TYPES.BACKUP_PING) { sendReady(); return }
    if (t === MESSAGE_TYPES.CHUNK_ACK) { if (sender) sender.onAck(msg); return }
    if (t === MESSAGE_TYPES.BACKUP_DONE) {
      if (sender) { sender.cancel(true); sender = null }
      notify('backup-done', { ok: !!msg.ok, fileName: msg.fileName || '', reason: msg.reason || '' })
      return
    }
    if (t === MESSAGE_TYPES.RESTORE_META) { onRestoreMeta(msg); return }
    if (t === MESSAGE_TYPES.CHUNK) { onChunk(msg); return }
    if (t === MESSAGE_TYPES.ERR) { notify('peer-err', { reason: msg.reason || '' }); return }
  }

  function arm() {
    if (unsub) return
    try { unsub = ic.onMessage((raw) => handle(raw)) } catch (e) { unsub = null }
  }

  function disarm() {
    if (unsub) { try { unsub() } catch (e) {} unsub = null }
    try { ic.clearLastMessage() } catch (e) {}
    if (sender) { sender.cancel(true); sender = null }
    restore = null
  }

  return { sendReady, startBackup, handle, arm, disarm }
}
