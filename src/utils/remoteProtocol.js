/**
 * BandBox 五键翻页器协议：纯 JS 实现（协议规格副本）。
 *
 * 手环端真源；Android 端对齐实现见
 * android-companion/app/src/main/java/com/lkjhg/bandbox/feature/remote/RemoteProtocol.kt。
 * 自包含零依赖：无 @system.*、无 import、无 TextEncoder/console。
 *
 * 与歌词 / OTP / 二维码 / 便签协议共用同一条 @system.interconnect 通道，靠 app 字段分流。
 * 公共信封：{ app:'bandbox-remote', v:1, type, id, ts }。
 *
 * 帧格式（字段顺序固定，便于对账）：
 *   手环 → 手机 cmd { app, v, type:'cmd', id, seq, action, ts }   单包 ≤ MAX_CMD_BYTES(120) 字节
 *   手机 → 手环 ack { app, v, type:'ack', id, ok, reason }       轻量回执，不阻塞下次发送
 *
 * seq 每次发送 +1；id 时间戳 + 随机后缀，二者共同规避 interconnectCore.js 的
 * 80ms 同文本去重（lastDispatchText），连按不丢包。
 */

export const APP_ID = 'bandbox-remote'
export const VERSION = 1

/** 目标快应用包名（手表端 BandBox）。两端保持一致。 */
export const TARGET_PKG = 'com.lkjhg.bandbox'

export const TYPES = {
  CMD: 'cmd',
  ACK: 'ack'
}

/** 五向动作枚举。 */
export const ACTIONS = {
  UP: 'up',
  DOWN: 'down',
  LEFT: 'left',
  RIGHT: 'right',
  TAP: 'tap'
}

export const ACTION_LIST = [
  ACTIONS.UP,
  ACTIONS.DOWN,
  ACTIONS.LEFT,
  ACTIONS.RIGHT,
  ACTIONS.TAP
]

/** 回执原因枚举（空串表示成功）。 */
export const ACK_REASONS = {
  OK: '',
  A11Y_DISABLED: 'a11y-disabled',
  SCREEN_OFF: 'screen-off',
  GESTURE_FAILED: 'gesture-failed'
}

export const ACK_REASON_LIST = [
  ACK_REASONS.OK,
  ACK_REASONS.A11Y_DISABLED,
  ACK_REASONS.SCREEN_OFF,
  ACK_REASONS.GESTURE_FAILED
]

/** cmd 单帧字节上限：极简单包，最小化蓝牙延迟。 */
export const MAX_CMD_BYTES = 120

export const ERRORS = {
  BAD_JSON: 'bad-json',
  BAD_APP: 'bad-app',
  VERSION: 'version',
  BAD_TYPE: 'bad-type',
  MISSING_ID: 'missing-id',
  MISSING_SEQ: 'missing-seq',
  BAD_SEQ: 'bad-seq',
  UNKNOWN_ACTION: 'unknown-action',
  BAD_ACK: 'bad-ack'
}

/** 错误码 / 回执原因 → 中文提示（两端同步）。 */
export const ERROR_TEXT = {
  'bad-json': '消息格式错误',
  'bad-app': '消息来源不匹配',
  'version': '协议版本不匹配，请更新插件或手环应用',
  'bad-type': '消息类型不匹配',
  'missing-id': '指令缺少唯一 id',
  'missing-seq': '指令缺少递增序号 seq',
  'bad-seq': '指令序号 seq 非法',
  'unknown-action': '未知翻页动作',
  'bad-ack': '回执格式错误',
  '': '已执行',
  'a11y-disabled': '请在手机开启无障碍服务',
  'screen-off': '手机已锁屏或息屏，请先解锁',
  'gesture-failed': '系统拒绝注入手势，请重试'
}

/**
 * UTF-8 字节长度（手写实现，不用 TextEncoder：QuickJS 没有）。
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

/** 动作是否合法。 */
export function isValidAction(action) {
  return ACTION_LIST.indexOf(action) >= 0
}

/** 生成唯一 id：`rm-<base36 时间戳>-<随机后缀>`。 */
export function makeId(prefix) {
  const p = prefix || 'rm'
  const now = Date.now().toString(36)
  const rand = Math.random().toString(36).slice(2, 8)
  return p + '-' + now + '-' + rand
}

/**
 * 递增序号：每次发送 +1。非法/缺失入参按 0 起算；负数收敛到 0。
 */
export function nextSeq(prev) {
  const n = typeof prev === 'number' && Number.isFinite(prev) ? Math.floor(prev) : 0
  return Math.max(0, n) + 1
}

/**
 * 编码 cmd 帧。action 非法或 seq 非非负整数时返回 null（编码前拦截）。
 * 编码结果超过 MAX_CMD_BYTES 同样返回 null（调用方应重置会话/缩短 id）。
 *
 * @param {string} action  ACTIONS 之一
 * @param {number} seq     非负整数
 * @param {{id?:string, ts?:number}} [opts]
 * @returns {string|null}
 */
export function encodeCmd(action, seq, opts) {
  if (!isValidAction(action)) return null
  if (typeof seq !== 'number' || !Number.isInteger(seq) || seq < 0) return null
  const o = opts && typeof opts === 'object' ? opts : {}
  const id = typeof o.id === 'string' && o.id.length > 0 ? o.id : makeId()
  const ts = typeof o.ts === 'number' && Number.isFinite(o.ts) ? o.ts : Date.now()
  const json = JSON.stringify({
    app: APP_ID,
    v: VERSION,
    type: TYPES.CMD,
    id: id,
    seq: seq,
    action: action,
    ts: ts
  })
  if (byteLength(json) > MAX_CMD_BYTES) return null
  return json
}

/**
 * 编码 ack 帧。reason 不在 ACK_REASONS 内返回 null。
 */
export function encodeAck(id, ok, reason) {
  const r = reason == null ? ACK_REASONS.OK : String(reason)
  if (ACK_REASON_LIST.indexOf(r) < 0) return null
  return JSON.stringify({
    app: APP_ID,
    v: VERSION,
    type: TYPES.ACK,
    id: String(id == null ? '' : id),
    ok: !!ok,
    reason: r
  })
}

/**
 * 解析协议消息（只校验公共信封 app / v / type）。
 * 接受字符串或已解析对象；返回 { ok:true, msg } 或 { ok:false, reason }。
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
  return { ok: true, msg: obj }
}

/**
 * 校验 cmd 帧。可传原始 JSON 字符串或已解析对象。
 * 缺 id / 缺 seq / 非法 action 一律不接受。
 */
export function validateCmd(obj) {
  let msg = obj
  if (typeof obj === 'string') {
    const p = parse(obj)
    if (!p.ok) return { ok: false, reason: p.reason }
    msg = p.msg
  }
  if (!msg || typeof msg !== 'object' || Array.isArray(msg)) {
    return { ok: false, reason: ERRORS.BAD_JSON }
  }
  if (msg.app !== APP_ID) return { ok: false, reason: ERRORS.BAD_APP }
  if (msg.v !== VERSION) return { ok: false, reason: ERRORS.VERSION }
  if (msg.type !== TYPES.CMD) return { ok: false, reason: ERRORS.BAD_TYPE }
  if (typeof msg.id !== 'string' || msg.id.length === 0) {
    return { ok: false, reason: ERRORS.MISSING_ID }
  }
  if (typeof msg.seq !== 'number') return { ok: false, reason: ERRORS.MISSING_SEQ }
  if (!Number.isInteger(msg.seq) || msg.seq < 0) {
    return { ok: false, reason: ERRORS.BAD_SEQ }
  }
  if (!isValidAction(msg.action)) return { ok: false, reason: ERRORS.UNKNOWN_ACTION }
  return {
    ok: true,
    id: msg.id,
    seq: msg.seq,
    action: msg.action,
    ts: typeof msg.ts === 'number' ? msg.ts : null
  }
}

/**
 * 校验 ack 帧。可传原始 JSON 字符串或已解析对象。
 */
export function validateAck(obj) {
  let msg = obj
  if (typeof obj === 'string') {
    const p = parse(obj)
    if (!p.ok) return { ok: false, reason: p.reason }
    msg = p.msg
  }
  if (!msg || typeof msg !== 'object' || Array.isArray(msg)) {
    return { ok: false, reason: ERRORS.BAD_JSON }
  }
  if (msg.app !== APP_ID) return { ok: false, reason: ERRORS.BAD_APP }
  if (msg.v !== VERSION) return { ok: false, reason: ERRORS.VERSION }
  if (msg.type !== TYPES.ACK) return { ok: false, reason: ERRORS.BAD_TYPE }
  if (typeof msg.id !== 'string' || msg.id.length === 0) {
    return { ok: false, reason: ERRORS.MISSING_ID }
  }
  if (typeof msg.ok !== 'boolean') return { ok: false, reason: ERRORS.BAD_ACK }
  if (typeof msg.reason !== 'string' || ACK_REASON_LIST.indexOf(msg.reason) < 0) {
    return { ok: false, reason: ERRORS.BAD_ACK }
  }
  // ok = 校验通过；passed = 回执帧自身的 ok 布尔，避免同名字段互相覆盖。
  return { ok: true, id: msg.id, passed: msg.ok, reason: msg.reason }
}

export default {
  APP_ID,
  VERSION,
  TARGET_PKG,
  TYPES,
  ACTIONS,
  ACTION_LIST,
  ACK_REASONS,
  ACK_REASON_LIST,
  MAX_CMD_BYTES,
  ERRORS,
  ERROR_TEXT,
  byteLength,
  isValidAction,
  makeId,
  nextSeq,
  encodeCmd,
  encodeAck,
  parse,
  validateCmd,
  validateAck
}
