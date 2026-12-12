/**
 * 冷启动恢复用的最小协议子集（纯函数、零依赖）。
 * app.ux 启动路径只引这一份（restoreBoot 用它），整份 backupProtocol（~20KB，含
 * 消息/分片/会话）不进 app.jsc。backupProtocol 从此处 re-export；UTF-8 与 CRC32 手写。
 */
export const SCHEMA = 'bandbox-backup'
export const SCHEMA_VERSION = 1
export const MAX_SCHEMA_VERSION = 1
export const PENDING_FILE = 'restore_pending.json'
export const READY_FLAG_FILE = 'restore_ready.flag'

/** 字符串 → UTF-8 字节数组；合法代理对合并，孤立代理按 U+FFFD 计。 */
export function utf8Bytes(s) {
  s = String(s == null ? '' : s); const o = []
  for (let i = 0; i < s.length; ) {
    let c = s.charCodeAt(i), w = 1
    if (c >= 0xd800 && c <= 0xdbff) {
      const l = i + 1 < s.length ? s.charCodeAt(i + 1) : 0
      if (l >= 0xdc00 && l <= 0xdfff) c = ((c - 0xd800) << 10) + (l - 0xdc00) + 0x10000, w = 2
      else c = 0xfffd
    } else if (c >= 0xdc00 && c <= 0xdfff) c = 0xfffd
    if (c < 0x80) o.push(c)
    else if (c < 0x800) o.push(0xc0 | c >> 6, 0x80 | c & 0x3f)
    else if (c < 0x10000) o.push(0xe0 | c >> 12, 0x80 | c >> 6 & 0x3f, 0x80 | c & 0x3f)
    else o.push(0xf0 | c >> 18, 0x80 | c >> 12 & 0x3f, 0x80 | c >> 6 & 0x3f, 0x80 | c & 0x3f)
    i += w
  }
  return o
}

const T = (() => {
  const t = new Array(256)
  for (let n = 0; n < 256; n++) { let c = n; for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ c >>> 1 : c >>> 1; t[n] = c }
  return t
})()

export function crc32(s) {
  const b = utf8Bytes(s); let c = 0xffffffff
  for (let i = 0; i < b.length; i++) c = T[(c ^ b[i]) & 0xff] ^ c >>> 8
  return (c ^ 0xffffffff) >>> 0
}

export function crcHex(s) {
  return ('00000000' + crc32(s).toString(16)).slice(-8)
}
