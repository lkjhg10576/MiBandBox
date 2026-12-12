/**
 * BandBox 全量备份与恢复协议（bandbox-backup）纯函数模块。
 *
 * 真源之一：本文件是手环端唯一实现；Android 端镜像为
 * `android-companion/app/src/main/java/com/lkjhg/bandbox/feature/backup/备份Protocol.kt`，
 * 两端逐项对齐（见 tools/test-backup-protocol.mjs 的跨端断言）。
 *
 * 硬约束：
 *   - 零 @system.* 依赖（仅从 restoreSnapshot.js 引回恢复子集，无其它 import），Node 可直接跑单测；
 *   - 禁 .find( / .includes( / .startsWith( / .endsWith( / TextEncoder / console；
 *   - UTF-8 字节长度手写计算（QuickJS 没有 TextEncoder）；
 *   - 单帧上限 CHUNK_LIMIT = 12 * 1024，外层预留 ENVELOPE_RESERVE = 256。
 *
 * 公共信封：{ app:'bandbox-backup', v:1, type, ... }，所有消息都是 UTF-8 JSON 字符串。
 *
 * 消息集：
 *   手环→手机 backup_ready { id, kvKeys, notesCount, lyricsCount, estBytes }
 *   手机→手环 backup_ping { id }
 *   手环→手机 backup_meta { id, totalChunks, totalBytes, crc, summary }
 *   双向     chunk      { id, seq, total, crc?, data }
 *   双向     chunk_ack  { id, seq }
 *   手机→手环 backup_done { id, ok, fileName?, reason? }
 *   手机→手环 restore_meta { id, totalChunks, totalBytes, crc, schemaVersion }
 *   手环→手机 restore_accept { id }
 *   手环→手机 restore_staged { id, ok, reason? }
 *   双向     err { id, reason }
 *
 * 快照结构（schemaVersion 1）：
 *   { schema:'bandbox-backup', schemaVersion:1, appVersion, exportedAt,
 *     deviceProfile, kv:{...}, notes:[{name,text}], lyrics:[{name,text}] }
 *
 * 文件契约（写在 notes 里给实现方）：
 *   - 暂存文件 internal://files/bandbox/restore_pending.json；
 *   - 就绪标记 internal://files/bandbox/restore_ready.flag，内容 { id, crc, stagedAt }，
 *     crc 为 8 位小写十六进制字符串；flag 未落盘则下次启动完全不受影响。
 */

// 恢复校验/CRC/暂存文件名等最小快照子集住在 restoreSnapshot.js（app 启动路径只引它，
// 避免把整份协议拖进 app.jsc）；这里 import 回来并原样 re-export，仍是唯一真源。
import {
  SCHEMA, SCHEMA_VERSION, MAX_SCHEMA_VERSION, PENDING_FILE, READY_FLAG_FILE,
  utf8Bytes, crc32, crcHex
} from './restoreSnapshot.js'

export { SCHEMA, SCHEMA_VERSION, MAX_SCHEMA_VERSION, PENDING_FILE, READY_FLAG_FILE, utf8Bytes, crc32, crcHex }

export const APP_ID = 'bandbox-backup'
export const VERSION = 1

/** 单条上线消息的 UTF-8 字节上限。 */
export const CHUNK_LIMIT = 12 * 1024
/** 分片消息外层（app/v/type/id/seq/total/crc）的字节预留。 */
export const ENVELOPE_RESERVE = 256
/** 单片 data 的可用字节预算。 */
export const MAX_PAYLOAD_BYTES = CHUNK_LIMIT - ENVELOPE_RESERVE

export const MESSAGE_TYPES = {
  BACKUP_READY: 'backup_ready',
  BACKUP_PING: 'backup_ping',
  BACKUP_META: 'backup_meta',
  CHUNK: 'chunk',
  CHUNK_ACK: 'chunk_ack',
  BACKUP_DONE: 'backup_done',
  RESTORE_META: 'restore_meta',
  RESTORE_ACCEPT: 'restore_accept',
  RESTORE_STAGED: 'restore_staged',
  ERR: 'err'
}

/** 合法 type 枚举（解析时按此拦截非法枚举）。 */
export const MESSAGE_TYPE_LIST = [
  MESSAGE_TYPES.BACKUP_READY,
  MESSAGE_TYPES.BACKUP_PING,
  MESSAGE_TYPES.BACKUP_META,
  MESSAGE_TYPES.CHUNK,
  MESSAGE_TYPES.CHUNK_ACK,
  MESSAGE_TYPES.BACKUP_DONE,
  MESSAGE_TYPES.RESTORE_META,
  MESSAGE_TYPES.RESTORE_ACCEPT,
  MESSAGE_TYPES.RESTORE_STAGED,
  MESSAGE_TYPES.ERR
]

export const ERRORS = {
  BAD_JSON: 'bad-json',
  BAD_APP: 'bad-app',
  VERSION: 'version',
  BAD_TYPE: 'bad-type',
  BAD_SEQ: 'bad-seq',
  CRC_MISMATCH: 'crc-mismatch',
  BAD_SCHEMA: 'bad-schema',
  BAD_SCHEMA_VERSION: 'bad-schema-version',
  BAD_SNAPSHOT: 'bad-snapshot',
  BAD_KV: 'bad-kv',
  BAD_NOTES: 'bad-notes',
  BAD_LYRICS: 'bad-lyrics',
  STORAGE_FULL: 'storage-full',
  WRITE_FAILED: 'write-failed'
}

/* ---------------------------------------------------------------------
 * UTF-8 手写实现（utf8Bytes 已移到 restoreSnapshot.js）
 * ------------------------------------------------------------------- */

/** UTF-8 字节长度（手写，不用 TextEncoder）。 */
export function byteLength(str) {
  return utf8Bytes(str).length
}

/** 单个码点的 UTF-8 字节数。 */
function codePointSize(cp) {
  if (cp < 0x80) return 1
  if (cp < 0x800) return 2
  if (cp < 0x10000) return 3
  return 4
}

/**
 * 单个码点在 JSON 字符串里占的字节数。
 *
 * chunk 的 `data` 会把原文再套一层 JSON 编码：引号 / 反斜杠变 2 字节，控制符变 2~6 字节。
 * 分片预算按「编码后」计，否则正文全是引号的笔记会让 12032B 的片编码成 12.8KB 帧，
 * 越过 12KB 安全线（真机 BLE 缓冲可能丢片）。非 ASCII 与 emoji 照常按 UTF-8 计算。
 */
function codePointJsonSize(cp, loneSurrogate) {
  if (loneSurrogate) return 6
  if (cp === 0x22 || cp === 0x5c) return 2
  if (cp < 0x20) return 6
  return codePointSize(cp)
}

/* ---------------------------------------------------------------------
 * CRC32（IEEE 802.3，反射多项式 0xEDB88320）——实现已移到 restoreSnapshot.js
 * ------------------------------------------------------------------- */

/** 校验 CRC：expected 支持 8 位十六进制字符串或无符号整数。 */
export function verifyCrc(text, expected) {
  const actual = crcHex(text)
  if (typeof expected === 'number' && isFinite(expected)) {
    return actual === ('00000000' + (expected >>> 0).toString(16)).slice(-8)
  }
  return actual === String(expected == null ? '' : expected).toLowerCase()
}

/* ---------------------------------------------------------------------
 * 分片
 * ------------------------------------------------------------------- */

/**
 * 按「JSON 编码后」的字节预算切片，**绝不切断 UTF-16 代理对**：emoji 作为 4 字节整体
 * 要么整块留在当前片、要么整块进入下一片。空串产出 1 片（['']）。
 * 返回 { chunks, total }，chunks.join('') === 原文。
 * limit <= 0 时回落 CHUNK_LIMIT；单片超过 limit 时按完整码点并入（无法再切）。
 * 引号 / 反斜杠 / 控制符按编码后计，保证 chunkMessage 帧不越过 12KB 安全线。
 */
export function splitChunks(text, limit) {
  const max = limit > 0 ? limit : CHUNK_LIMIT
  const s = String(text == null ? '' : text)
  const chunks = []
  let buf = ''
  let size = 0
  for (let i = 0; i < s.length; ) {
    let cp = s.charCodeAt(i)
    let width = 1
    let lone = false
    if (cp >= 0xd800 && cp <= 0xdbff) {
      const lo = i + 1 < s.length ? s.charCodeAt(i + 1) : 0
      if (lo >= 0xdc00 && lo <= 0xdfff) {
        cp = 0x10000 + ((cp - 0xd800) << 10) + (lo - 0xdc00)
        width = 2
      } else {
        cp = 0xfffd
        lone = true
      }
    } else if (cp >= 0xdc00 && cp <= 0xdfff) {
      cp = 0xfffd
      lone = true
    }
    const sz = codePointJsonSize(cp, lone)
    if (buf !== '' && size + sz > max) {
      chunks.push(buf)
      buf = ''
      size = 0
    }
    buf += s.slice(i, i + width)
    size += sz
    i += width
  }
  chunks.push(buf)
  return { chunks, total: chunks.length }
}

/** 按 seq 顺序拼接分片（下标即 seq）。 */
export function joinChunks(chunks) {
  if (!Array.isArray(chunks)) return ''
  let out = ''
  for (let i = 0; i < chunks.length; i++) {
    out += chunks[i] == null ? '' : String(chunks[i])
  }
  return out
}

/* ---------------------------------------------------------------------
 * 快照
 * ------------------------------------------------------------------- */

function normalizeEntries(list) {
  const out = []
  if (Array.isArray(list)) {
    for (let i = 0; i < list.length; i++) {
      const it = list[i]
      if (!it || typeof it !== 'object' || Array.isArray(it)) continue
      out.push({
        name: String(it.name == null ? '' : it.name),
        text: String(it.text == null ? '' : it.text)
      })
    }
  }
  return out
}

/** kv 的键列表（自有属性，按插入序）。 */
export function kvKeys(kv) {
  const out = []
  if (kv && typeof kv === 'object' && !Array.isArray(kv)) {
    for (const k in kv) {
      if (Object.prototype.hasOwnProperty.call(kv, k)) out.push(k)
    }
  }
  return out
}

/** 构造快照对象（不落盘、不校验）。 */
export function buildSnapshot(opts) {
  const o = opts || {}
  const kv = o.kv && typeof o.kv === 'object' && !Array.isArray(o.kv) ? o.kv : {}
  return {
    schema: SCHEMA,
    schemaVersion: SCHEMA_VERSION,
    appVersion: typeof o.appVersion === 'string' ? o.appVersion : '',
    exportedAt: typeof o.exportedAt === 'number' && isFinite(o.exportedAt) ? o.exportedAt : Date.now(),
    deviceProfile: typeof o.deviceProfile === 'string' ? o.deviceProfile : '',
    kv,
    notes: normalizeEntries(o.notes),
    lyrics: normalizeEntries(o.lyrics)
  }
}

/** 快照序列化文本（CRC 与 totalBytes 都基于它）。 */
export function snapshotJson(opts) {
  return JSON.stringify(buildSnapshot(opts))
}

/** 估算快照字节数（backup_ready.estBytes）。 */
export function estimateBytes(opts) {
  return byteLength(snapshotJson(opts))
}

/** backup_meta.summary：机器可读摘要。 */
export function summarize(snapshot) {
  const s = snapshot || {}
  return {
    schema: typeof s.schema === 'string' ? s.schema : SCHEMA,
    schemaVersion: typeof s.schemaVersion === 'number' ? s.schemaVersion : SCHEMA_VERSION,
    kvKeys: kvKeys(s.kv),
    notesCount: Array.isArray(s.notes) ? s.notes.length : 0,
    lyricsCount: Array.isArray(s.lyrics) ? s.lyrics.length : 0
  }
}

/**
 * 快照校验：schema / schemaVersion ≤ 1 / kv 普通对象 / notes、lyrics 数组 /
 * 每项 { name:string, text:string }。失败返回明确 reason。
 */
export function validateSnapshot(input) {
  if (!input || typeof input !== 'object' || Array.isArray(input)) {
    return { ok: false, reason: ERRORS.BAD_SNAPSHOT }
  }
  if (input.schema !== SCHEMA) return { ok: false, reason: ERRORS.BAD_SCHEMA }
  const sv = input.schemaVersion
  if (typeof sv !== 'number' || !isFinite(sv) || Math.floor(sv) !== sv || sv < 1 || sv > MAX_SCHEMA_VERSION) {
    return { ok: false, reason: ERRORS.BAD_SCHEMA_VERSION }
  }
  if (!input.kv || typeof input.kv !== 'object' || Array.isArray(input.kv)) {
    return { ok: false, reason: ERRORS.BAD_KV }
  }
  if (!Array.isArray(input.notes)) return { ok: false, reason: ERRORS.BAD_NOTES }
  if (!Array.isArray(input.lyrics)) return { ok: false, reason: ERRORS.BAD_LYRICS }
  for (let i = 0; i < input.notes.length; i++) {
    const it = input.notes[i]
    if (!it || typeof it !== 'object' || Array.isArray(it) ||
        typeof it.name !== 'string' || typeof it.text !== 'string') {
      return { ok: false, reason: ERRORS.BAD_NOTES }
    }
  }
  for (let i = 0; i < input.lyrics.length; i++) {
    const it = input.lyrics[i]
    if (!it || typeof it !== 'object' || Array.isArray(it) ||
        typeof it.name !== 'string' || typeof it.text !== 'string') {
      return { ok: false, reason: ERRORS.BAD_LYRICS }
    }
  }
  return { ok: true, snapshot: input }
}

/* ---------------------------------------------------------------------
 * 消息构造与解析
 * ------------------------------------------------------------------- */

export function message(type, payload) {
  const msg = { app: APP_ID, v: VERSION, type }
  if (payload) {
    for (const key in payload) {
      if (Object.prototype.hasOwnProperty.call(payload, key)) {
        msg[key] = payload[key]
      }
    }
  }
  return msg
}

export function encode(type, payload) {
  return JSON.stringify(message(type, payload))
}

/**
 * 解析一条 interconnect 消息：先 JSON 反序列化，再校验对象形态 / app / v / type 枚举。
 * 返回 { ok:true, msg } 或 { ok:false, reason }。
 */
export function parse(raw) {
  let obj
  if (typeof raw === 'string') {
    try {
      obj = JSON.parse(raw)
    } catch (e) {
      return { ok: false, reason: ERRORS.BAD_JSON }
    }
  } else if (raw && typeof raw === 'object') {
    obj = raw
  } else {
    return { ok: false, reason: ERRORS.BAD_JSON }
  }
  if (!obj || typeof obj !== 'object' || Array.isArray(obj)) {
    return { ok: false, reason: ERRORS.BAD_JSON }
  }
  if (obj.app !== APP_ID) return { ok: false, reason: ERRORS.BAD_APP }
  if (obj.v !== VERSION) return { ok: false, reason: ERRORS.VERSION }
  if (typeof obj.type !== 'string') return { ok: false, reason: ERRORS.BAD_TYPE }
  for (let i = 0; i < MESSAGE_TYPE_LIST.length; i++) {
    if (MESSAGE_TYPE_LIST[i] === obj.type) return { ok: true, msg: obj }
  }
  return { ok: false, reason: ERRORS.BAD_TYPE }
}

export function backupReadyMessage(id, info) {
  const o = info || {}
  return encode(MESSAGE_TYPES.BACKUP_READY, {
    id,
    kvKeys: Array.isArray(o.kvKeys) ? o.kvKeys : [],
    notesCount: typeof o.notesCount === 'number' ? o.notesCount : 0,
    lyricsCount: typeof o.lyricsCount === 'number' ? o.lyricsCount : 0,
    estBytes: typeof o.estBytes === 'number' ? o.estBytes : 0
  })
}

export function backupPingMessage(id) {
  return encode(MESSAGE_TYPES.BACKUP_PING, { id })
}

/** backup_meta：crc 为整份快照 JSON 的 8 位十六进制 CRC32。 */
export function backupMetaMessage(id, json, summary) {
  const text = String(json == null ? '' : json)
  const split = splitChunks(text, MAX_PAYLOAD_BYTES)
  return encode(MESSAGE_TYPES.BACKUP_META, {
    id,
    totalChunks: split.total,
    totalBytes: byteLength(text),
    crc: crcHex(text),
    summary: summary || {}
  })
}

export function chunkMessage(id, seq, total, data, crc) {
  const payload = { id, seq, total, data: String(data == null ? '' : data) }
  if (crc != null) payload.crc = String(crc)
  return encode(MESSAGE_TYPES.CHUNK, payload)
}

export function chunkAckMessage(id, seq) {
  return encode(MESSAGE_TYPES.CHUNK_ACK, { id, seq })
}

export function backupDoneMessage(id, ok, fileName, reason) {
  const payload = { id, ok: !!ok }
  if (fileName != null && fileName !== '') payload.fileName = String(fileName)
  if (reason != null && reason !== '') payload.reason = String(reason)
  return encode(MESSAGE_TYPES.BACKUP_DONE, payload)
}

export function restoreMetaMessage(id, json, schemaVersion) {
  const text = String(json == null ? '' : json)
  const split = splitChunks(text, MAX_PAYLOAD_BYTES)
  return encode(MESSAGE_TYPES.RESTORE_META, {
    id,
    totalChunks: split.total,
    totalBytes: byteLength(text),
    crc: crcHex(text),
    schemaVersion: typeof schemaVersion === 'number' ? schemaVersion : SCHEMA_VERSION
  })
}

export function restoreAcceptMessage(id) {
  return encode(MESSAGE_TYPES.RESTORE_ACCEPT, { id })
}

export function restoreStagedMessage(id, ok, reason) {
  const payload = { id, ok: !!ok }
  if (reason != null && reason !== '') payload.reason = String(reason)
  return encode(MESSAGE_TYPES.RESTORE_STAGED, payload)
}

export function errMessage(id, reason) {
  return encode(MESSAGE_TYPES.ERR, { id, reason: reason || ERRORS.BAD_JSON })
}

/* ---------------------------------------------------------------------
 * 分片接收会话（停等/按 seq 累积）
 * ------------------------------------------------------------------- */

export function createSession() {
  return { id: '', total: 0, seq: -1, parts: [] }
}

/**
 * 处理一条已解析的 chunk 消息。
 * 返回 { ok:true, done:false, received, total } / { ok:true, done:true, ..., text } /
 *       { ok:false, reason:'bad-seq' }。data 缺失按空串处理。
 */
export function acceptChunk(session, msg) {
  const seq = msg && msg.seq
  const total = msg && msg.total
  if (typeof seq !== 'number' || typeof total !== 'number' || !isFinite(seq) || !isFinite(total)) {
    return { ok: false, reason: ERRORS.BAD_SEQ }
  }
  if (total <= 0 || seq < 0 || seq >= total) return { ok: false, reason: ERRORS.BAD_SEQ }
  const id = msg.id == null ? '' : String(msg.id)
  if (session.id !== id) {
    session.id = id
    session.total = total
    session.seq = -1
    session.parts = []
  }
  if (session.total !== total) return { ok: false, reason: ERRORS.BAD_SEQ }
  if (seq !== session.seq + 1) return { ok: false, reason: ERRORS.BAD_SEQ }
  session.seq = seq
  session.parts.push(typeof msg.data === 'string' ? msg.data : '')
  if (session.parts.length < total) {
    return { ok: true, done: false, received: session.parts.length, total: session.total }
  }
  return {
    ok: true,
    done: true,
    received: session.parts.length,
    total: session.total,
    text: joinChunks(session.parts)
  }
}

/* ---------------------------------------------------------------------
 * 冷启动暂存文件契约
 * ------------------------------------------------------------------- */

/** restore_ready.flag 内容：{ id, crc, stagedAt }（crc 为 8 位十六进制字符串）。 */
export function buildReadyFlag(id, crc, stagedAt) {
  return JSON.stringify({
    id: String(id == null ? '' : id),
    crc: String(crc == null ? '' : crc),
    stagedAt: typeof stagedAt === 'number' && isFinite(stagedAt) ? stagedAt : Date.now()
  })
}

export function parseReadyFlag(raw) {
  let obj
  if (typeof raw === 'string') {
    try {
      obj = JSON.parse(raw)
    } catch (e) {
      return { ok: false, reason: ERRORS.BAD_JSON }
    }
  } else if (raw && typeof raw === 'object') {
    obj = raw
  } else {
    return { ok: false, reason: ERRORS.BAD_JSON }
  }
  if (!obj || typeof obj !== 'object' || Array.isArray(obj)) {
    return { ok: false, reason: ERRORS.BAD_JSON }
  }
  if (typeof obj.id !== 'string' || !obj.id) return { ok: false, reason: ERRORS.BAD_JSON }
  if (typeof obj.crc !== 'string') return { ok: false, reason: ERRORS.BAD_JSON }
  if (typeof obj.stagedAt !== 'number' || !isFinite(obj.stagedAt)) {
    return { ok: false, reason: ERRORS.BAD_JSON }
  }
  return { ok: true, flag: { id: obj.id, crc: obj.crc, stagedAt: obj.stagedAt } }
}

export default {
  APP_ID,
  VERSION,
  SCHEMA,
  SCHEMA_VERSION,
  MAX_SCHEMA_VERSION,
  CHUNK_LIMIT,
  ENVELOPE_RESERVE,
  MAX_PAYLOAD_BYTES,
  PENDING_FILE,
  READY_FLAG_FILE,
  MESSAGE_TYPES,
  MESSAGE_TYPE_LIST,
  ERRORS,
  utf8Bytes,
  byteLength,
  crc32,
  crcHex,
  verifyCrc,
  splitChunks,
  joinChunks,
  kvKeys,
  buildSnapshot,
  snapshotJson,
  estimateBytes,
  summarize,
  validateSnapshot,
  message,
  encode,
  parse,
  backupReadyMessage,
  backupPingMessage,
  backupMetaMessage,
  chunkMessage,
  chunkAckMessage,
  backupDoneMessage,
  restoreMetaMessage,
  restoreAcceptMessage,
  restoreStagedMessage,
  errMessage,
  createSession,
  acceptChunk,
  buildReadyFlag,
  parseReadyFlag
}
