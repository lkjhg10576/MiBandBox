/**
 * BandBox 剪贴板传入协议：纯 JS 实现（协议规格副本）。
 *
 * 本文件在手表端（src/utils/clipProtocol.js）与 Android 伴侣端
 * （android-companion/app/src/main/java/com/lkjhg/bandbox/feature/clipboard/ClipProtocol.kt）各存一份，
 * **常量、reason 枚举、字段键名必须逐项一致**（tools/test-clip-protocol.mjs 读 Kotlin 源文件断言）。
 * 自包含零依赖；不引任何系统能力，也不用平台文本编码器。
 *
 * 与歌词（bandbox-lyrics）/ OTP（bandbox-otp）/ 二维码（bandbox-qr）/ 便签（bandbox-note）协议
 * 共用同一条 @system.interconnect 通道，靠 app 字段分流。
 *
 * 单包直发规范（无需分片，对齐 Phase-0 §2 的 12KB 安全线）：
 *   - 正文字符上限 MAX_CHARS = 1000（UTF-16 代码单元，对齐便签正文安全线）
 *   - 正文字节上限 MAX_BYTES = 3072（整帧 JSON < 4KB，远低于 12KB BLE 阈值）
 *   - 历史容量 HISTORY_MAX = 10（手环本地 clipHistory 淘汰最旧）
 *
 * 消息集：
 *   手机→手表 clip_push { id, text, ts }
 *   手表→手机 clip_ack  { id, ok:true }
 *   手表→手机 clip_err  { id, reason:'empty'|'bad-json'|'too-large' }
 */

export const APP_ID = 'bandbox-clip'
export const VERSION = 1

/** 目标快应用包名（手表端 BandBox）。两端保持一致。 */
export const TARGET_PKG = 'com.lkjhg.bandbox'

export const MAX_CHARS = 1000
export const MAX_BYTES = 3072
export const HISTORY_MAX = 10

/** 消息类型。 */
export const TYPES = {
  PUSH: 'clip_push',
  ACK: 'clip_ack',
  ERR: 'clip_err'
}

/** 回执/解析失败原因枚举（协议只承认这三个值）。 */
export const REASONS = {
  EMPTY: 'empty',
  BAD_JSON: 'bad-json',
  TOO_LARGE: 'too-large'
}

/** 解析层原因（watch 侧内部使用，不写入 clip_err.reason 的合法枚举，
 *  只在「收到的帧本身坏到拿不出 id」时用于本地日志/兜底文案）。 */
export const PARSE_ERRORS = {
  BAD_JSON: 'bad-json',
  BAD_APP: 'bad-app',
  VERSION: 'version',
  BAD_TYPE: 'bad-type'
}

export const REASON_TEXT = {
  'empty': '剪贴板内容为空',
  'bad-json': '消息格式错误',
  'too-large': '剪贴板内容过大'
}

/**
 * UTF-8 字节长度（手写实现，避免依赖平台文本编码器）。
 */
export function byteLength(str) {
  const s = String(str == null ? '' : str)
  let len = 0
  for (let i = 0; i < s.length; i++) {
    const c = s.charCodeAt(i)
    if (c < 0x80) len += 1
    else if (c < 0x800) len += 2
    else if (c >= 0xd800 && c <= 0xdbff) {
      len += 4
      i++
    } else len += 3
  }
  return len
}

/** 换行统一：CRLF / CR → LF（与 noteProtocol.normalizeBody 一致）。 */
export function normalizeText(s) {
  return String(s == null ? '' : s).replace(/\r\n?/g, '\n')
}

/**
 * 校验待收剪贴板文本：先 empty（trim 后为空），再按字符数、UTF-8 字节判 too-large。
 * 返回 { ok, text, chars, bytes } 或 { ok:false, reason, chars, bytes }。
 */
export function validateText(raw) {
  const t = normalizeText(raw)
  if (!t.trim()) {
    return { ok: false, reason: REASONS.EMPTY, chars: t.length, bytes: byteLength(t) }
  }
  const chars = t.length
  const bytes = byteLength(t)
  if (chars > MAX_CHARS) {
    return { ok: false, reason: REASONS.TOO_LARGE, chars: chars, bytes: bytes }
  }
  if (bytes > MAX_BYTES) {
    return { ok: false, reason: REASONS.TOO_LARGE, chars: chars, bytes: bytes }
  }
  return { ok: true, text: t, chars: chars, bytes: bytes }
}

/** 生成唯一 id（默认前缀 cl）。 */
export function makeId(prefix) {
  const p = prefix || 'cl'
  const now = Date.now().toString(36)
  const rand = Math.random().toString(36).slice(2, 8)
  return p + '-' + now + '-' + rand
}

/** 构造消息对象：公共字段 app/v/type 在前，随后按 payload 插入顺序展开。 */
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
 * 解析一帧 interconnect 文本。
 * 只认本协议（app / v / type）；坏 JSON、错 app、版本不符分别给 bad-json / bad-app / version。
 */
export function parse(raw) {
  let obj
  if (typeof raw === 'string') {
    try {
      obj = JSON.parse(raw)
    } catch (e) {
      return { ok: false, reason: PARSE_ERRORS.BAD_JSON }
    }
  } else if (raw && typeof raw === 'object') {
    obj = raw
  } else {
    return { ok: false, reason: PARSE_ERRORS.BAD_JSON }
  }
  if (!obj || typeof obj !== 'object' || Array.isArray(obj)) {
    return { ok: false, reason: PARSE_ERRORS.BAD_JSON }
  }
  if (obj.app !== APP_ID) return { ok: false, reason: PARSE_ERRORS.BAD_APP }
  if (obj.v !== VERSION) return { ok: false, reason: PARSE_ERRORS.VERSION }
  if (typeof obj.type !== 'string') return { ok: false, reason: PARSE_ERRORS.BAD_TYPE }
  return { ok: true, msg: obj }
}

/**
 * 校验手机→手环的推送帧：parse 通过后要求 type='clip_push'、id 为非空字符串、
 * text 通过 validateText。失败给协议枚举（empty / too-large），坏帧给 bad-json。
 */
export function validatePush(raw) {
  const parsed = parse(raw)
  if (!parsed.ok) return { ok: false, reason: REASONS.BAD_JSON }
  const m = parsed.msg
  if (m.type !== TYPES.PUSH) return { ok: false, reason: REASONS.BAD_JSON }
  if (typeof m.id !== 'string' || !m.id) return { ok: false, reason: REASONS.BAD_JSON }
  const checked = validateText(m.text)
  if (!checked.ok) return Object.assign({ id: m.id }, checked)
  return {
    ok: true,
    id: m.id,
    text: checked.text,
    ts: typeof m.ts === 'number' ? m.ts : Date.now(),
    chars: checked.chars,
    bytes: checked.bytes
  }
}

/** 手机→手表：推送一帧剪贴板（text 先做换行归一）。 */
export function clipPushMessage(textOrOpts, ts, id) {
  let opts
  if (textOrOpts && typeof textOrOpts === 'object') {
    opts = textOrOpts
  } else {
    opts = { text: textOrOpts, ts, id }
  }
  const msgId = opts.id || makeId('cl')
  const normText = normalizeText(opts.text)
  return encode(TYPES.PUSH, {
    id: msgId,
    text: normText,
    ts: typeof opts.ts === 'number' ? opts.ts : Date.now()
  })
}

/** 手表→手机：确认回执。 */
export function ackMessage(id) {
  return encode(TYPES.ACK, {
    id: id || '',
    ok: true
  })
}

/** 手表→手机：错误回执（reason 限定 empty / bad-json / too-large）。 */
export function errMessage(id, reason) {
  const known = reason === REASONS.EMPTY || reason === REASONS.BAD_JSON || reason === REASONS.TOO_LARGE
  return encode(TYPES.ERR, {
    id: id || '',
    reason: known ? reason : REASONS.BAD_JSON
  })
}

/** 历史裁剪：保留最近 HISTORY_MAX 条（新记录在前）。 */
export function trimHistory(list) {
  const arr = Array.isArray(list) ? list : []
  return arr.slice(0, HISTORY_MAX)
}

export default {
  APP_ID,
  VERSION,
  TARGET_PKG,
  MAX_CHARS,
  MAX_BYTES,
  HISTORY_MAX,
  TYPES,
  REASONS,
  PARSE_ERRORS,
  REASON_TEXT,
  byteLength,
  normalizeText,
  validateText,
  makeId,
  message,
  encode,
  parse,
  validatePush,
  clipPushMessage,
  ackMessage,
  errMessage,
  trimHistory
}
