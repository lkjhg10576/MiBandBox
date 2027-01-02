/**
 * BandBox 手机遥控协议（v1 五键翻页器 + v2 触屏器/快捷控制/组合手势）：纯 JS 实现。
 *
 * 手环端真源；Android 端对齐实现见
 * android-companion/app/src/main/java/com/lkjhg/bandbox/feature/remote/RemoteProtocol.kt。
 * 自包含零依赖：无 @system.*、无 import、无 TextEncoder/console，兼容 QuickJS。
 *
 * 与歌词 / OTP / 二维码 / 便签协议共用同一条 @system.interconnect 通道，靠 app 字段分流。
 *
 * v1 帧（100% 保持原字段顺序与 120 字节上限）：
 *   手环 → 手机 cmd  { app, v:1, type:'cmd', id, seq, action, ts }
 *   手机 → 手环 ack  { app, v:1, type:'ack', id, ok, reason }
 *
 * v2 帧（app:'bandbox-remote', v:2）：
 *   手环 → 手机 hello  { app, v:2, type:'hello', id, client, maxV, feats, ts? }
 *   手机 → 手环 caps   { app, v:2, type:'caps', id, pv, feats, w, h, rot, lv, cv, a11y, screenAllowed, rec, torch, activeRunId, quickCount, ts? }
 *   手环 → 手机 touch  { app, v:2, type:'touch', id, seq, op, lv, rot?, x, y, path?, dur?, hold?, scale?, ts? }
 *   手环 → 手机 qlist  { app, v:2, type:'qlist', id, group, page, size, cv?, ts? }
 *   手机 → 手环 qpage  { app, v:2, type:'qpage', id, group, page, pages, total, cv, items, ts? }
 *   手环 → 手机 qexec  { app, v:2, type:'qexec', id, seq, actionId, cv?, confirmed?, token?, runId?, ts? }
 *   手环 → 手机 stop   { app, v:2, type:'stop', id, target, runId?, ts? }
 *   手机 → 手环 ack2   { app, v:2, type:'ack2', id, state, reason, runId?, step?, steps?, token?, note?, ts? }
 *   手机 → 手环 status { app, v:2, type:'status', id, w?, h?, rot?, lv?, cv?, a11y?, screenAllowed?, rec?, torch?, activeRunId?, ring?, quickCount?, ts? }
 */

export const APP_ID = 'bandbox-remote'
export const VERSION = 1
export const VERSION_V2 = 2

/** 目标快应用包名（手表端 BandBox）。两端保持一致。 */
export const TARGET_PKG = 'com.lkjhg.bandbox'

export const TYPES = {
  CMD: 'cmd',
  ACK: 'ack',
  HELLO: 'hello',
  CAPS: 'caps',
  TOUCH: 'touch',
  QLIST: 'qlist',
  QPAGE: 'qpage',
  QEXEC: 'qexec',
  STOP: 'stop',
  ACK2: 'ack2',
  STATUS: 'status'
}

export const V1_TYPE_LIST = [TYPES.CMD, TYPES.ACK]
export const V2_TYPE_LIST = [
  TYPES.HELLO,
  TYPES.CAPS,
  TYPES.TOUCH,
  TYPES.QLIST,
  TYPES.QPAGE,
  TYPES.QEXEC,
  TYPES.STOP,
  TYPES.ACK2,
  TYPES.STATUS
]

/** 五向动作枚举（v1 cmd）。 */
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

/** v1 回执原因枚举（空串表示成功；老手环只认这四项）。 */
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

/** v2 能力标识。 */
export const FEATURES = {
  KEYS: 'keys',
  TOUCH: 'touch',
  QUICK: 'quick',
  MACRO: 'macro',
  STOP: 'stop',
  ACK2: 'ack2'
}

export const FEATURE_LIST = [
  FEATURES.KEYS,
  FEATURES.TOUCH,
  FEATURES.QUICK,
  FEATURES.MACRO,
  FEATURES.STOP,
  FEATURES.ACK2
]

/** v2 触控手势类型。 */
export const TOUCH_OPS = {
  TAP: 'tap',
  DOUBLE_TAP: 'double_tap',
  LONG_PRESS: 'long_press',
  SWIPE: 'swipe',
  DRAG: 'drag',
  PINCH_IN: 'pinch_in',
  PINCH_OUT: 'pinch_out'
}

export const TOUCH_OP_LIST = [
  TOUCH_OPS.TAP,
  TOUCH_OPS.DOUBLE_TAP,
  TOUCH_OPS.LONG_PRESS,
  TOUCH_OPS.SWIPE,
  TOUCH_OPS.DRAG,
  TOUCH_OPS.PINCH_IN,
  TOUCH_OPS.PINCH_OUT
]

/** v2 多态回执状态。 */
export const STATES = {
  RECEIVED: 'received',
  RUNNING: 'running',
  COMPLETED: 'completed',
  SENT: 'sent',
  CANCELLED: 'cancelled',
  FAILED: 'failed'
}

export const STATE_LIST = [
  STATES.RECEIVED,
  STATES.RUNNING,
  STATES.COMPLETED,
  STATES.SENT,
  STATES.CANCELLED,
  STATES.FAILED
]

export const TERMINAL_STATE_LIST = [
  STATES.COMPLETED,
  STATES.SENT,
  STATES.CANCELLED,
  STATES.FAILED
]

/** v2 丰富原因码（空串表示无错误）。 */
export const REASONS = {
  OK: '',
  A11Y_DISABLED: 'a11y-disabled',
  SCREEN_OFF: 'screen-off',
  STALE_LAYOUT: 'stale-layout',
  STALE_CONFIG: 'stale-config',
  RECORDING_ACTIVE: 'recording-active',
  DISABLED: 'disabled',
  CONFIRM_REQUIRED: 'confirm-required',
  PERMISSION_MISSING: 'permission-missing',
  APP_UNAVAILABLE: 'app-unavailable',
  BAL_BLOCKED: 'bal-blocked',
  TORCH_UNAVAILABLE: 'torch-unavailable',
  NO_PLAYER: 'no-player',
  API_UNSUPPORTED: 'api-unsupported',
  BUSY: 'busy',
  CANCELLED: 'cancelled',
  GESTURE_FAILED: 'gesture-failed',
  OUT_OF_BOUNDS: 'out-of-bounds'
}

export const REASON_LIST = [
  REASONS.OK,
  REASONS.A11Y_DISABLED,
  REASONS.SCREEN_OFF,
  REASONS.STALE_LAYOUT,
  REASONS.STALE_CONFIG,
  REASONS.RECORDING_ACTIVE,
  REASONS.DISABLED,
  REASONS.CONFIRM_REQUIRED,
  REASONS.PERMISSION_MISSING,
  REASONS.APP_UNAVAILABLE,
  REASONS.BAL_BLOCKED,
  REASONS.TORCH_UNAVAILABLE,
  REASONS.NO_PLAYER,
  REASONS.API_UNSUPPORTED,
  REASONS.BUSY,
  REASONS.CANCELLED,
  REASONS.GESTURE_FAILED,
  REASONS.OUT_OF_BOUNDS
]

/** 快捷控制分组。 */
export const QUICK_GROUPS = {
  ALL: 'all',
  COMMON: 'common',
  MEDIA: 'media',
  TOOLS: 'tools',
  APPS: 'apps'
}

export const QUICK_GROUP_LIST = [
  QUICK_GROUPS.ALL,
  QUICK_GROUPS.COMMON,
  QUICK_GROUPS.MEDIA,
  QUICK_GROUPS.TOOLS,
  QUICK_GROUPS.APPS
]

/** 快捷控制卡片可见分组（qpage 条目禁止用 all）。 */
export const QUICK_ITEM_GROUP_LIST = [
  QUICK_GROUPS.COMMON,
  QUICK_GROUPS.MEDIA,
  QUICK_GROUPS.TOOLS,
  QUICK_GROUPS.APPS
]

/** 快捷控制条目状态枚举。 */
export const QUICK_STATUS = {
  READY: 'ready',
  UNKNOWN: 'unknown',
  DISABLED: 'disabled',
  UNAVAILABLE: 'unavailable',
  PERMISSION_MISSING: 'permission-missing',
  API_UNSUPPORTED: 'api-unsupported',
  BUSY: 'busy',
  ON: 'on',
  OFF: 'off'
}

export const QUICK_STATUS_LIST = [
  QUICK_STATUS.READY,
  QUICK_STATUS.UNKNOWN,
  QUICK_STATUS.DISABLED,
  QUICK_STATUS.UNAVAILABLE,
  QUICK_STATUS.PERMISSION_MISSING,
  QUICK_STATUS.API_UNSUPPORTED,
  QUICK_STATUS.BUSY,
  QUICK_STATUS.ON,
  QUICK_STATUS.OFF
]

/** 手电筒状态。 */
export const TORCH_STATES = {
  UNKNOWN: 'unknown',
  ON: 'on',
  OFF: 'off',
  UNAVAILABLE: 'unavailable'
}

export const TORCH_STATE_LIST = [
  TORCH_STATES.UNKNOWN,
  TORCH_STATES.ON,
  TORCH_STATES.OFF,
  TORCH_STATES.UNAVAILABLE
]

/** stop 目标范围。 */
export const STOP_TARGETS = {
  ALL: 'all',
  MACRO: 'macro',
  RINGTONE: 'ringtone',
  GESTURE: 'gesture'
}

export const STOP_TARGET_LIST = [
  STOP_TARGETS.ALL,
  STOP_TARGETS.MACRO,
  STOP_TARGETS.RINGTONE,
  STOP_TARGETS.GESTURE
]

/** qpage 严格禁止出现的敏感字段（防包名/轨迹泄漏到手环）。 */
export const FORBIDDEN_QUICK_KEYS = [
  'pkg',
  'package',
  'packageName',
  'steps',
  'points',
  'path',
  'trajectory',
  'strokes',
  'coords'
]

/** v1 cmd 单帧字节上限：极简单包，最小化蓝牙延迟。 */
export const MAX_CMD_BYTES = 120
/** v2 帧安全字节上限（caps / qpage 等）。 */
export const MAX_V2_BYTES = 1024
/** 快捷控制分页固定大小（对齐 pager.js SIZE=5）。 */
export const QUICK_PAGE_SIZE = 5
/** swipe / drag 紧凑路径点上限，禁止逐帧流式发送。 */
export const MAX_PATH_POINTS = 16
/** 快捷动作短名称字符上限。 */
export const MAX_SHORT_NAME_LEN = 16
/** ack2 note 提示文本字符上限。 */
export const MAX_NOTE_LEN = 40
/** 时长 / 停留时长合法上限（ms）。 */
export const MAX_DURATION_MS = 5000
/** 双指缩放倍数上限。 */
export const MAX_PINCH_SCALE = 5

export const ERRORS = {
  BAD_JSON: 'bad-json',
  BAD_APP: 'bad-app',
  VERSION: 'version',
  BAD_TYPE: 'bad-type',
  MISSING_ID: 'missing-id',
  MISSING_SEQ: 'missing-seq',
  BAD_SEQ: 'bad-seq',
  UNKNOWN_ACTION: 'unknown-action',
  BAD_ACK: 'bad-ack',
  BAD_FIELD: 'bad-field',
  TOO_LARGE: 'too-large'
}

/** 回执状态 → 中文提示（两端同步）。 */
export const STATE_TEXT = {
  'received': '已接收',
  'running': '执行中',
  'completed': '已执行',
  'sent': '已发出',
  'cancelled': '已取消',
  'failed': '执行失败'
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
  'bad-field': '消息字段非法',
  'too-large': '消息超过长度上限',
  '': '已执行',
  'a11y-disabled': '请在手机开启无障碍服务',
  'screen-off': '手机已锁屏或息屏，请先解锁',
  'stale-layout': '手机方向或布局已变化，请重试',
  'stale-config': '控制配置已更新，请刷新',
  'recording-active': '手机正在录制手势，暂不响应遥控',
  'disabled': '该按键已在手机禁用',
  'confirm-required': '该操作需确认后执行',
  'permission-missing': '手机缺少所需权限',
  'app-unavailable': '目标应用不可用或未安装',
  'bal-blocked': '系统限制后台启动，请在手机确认',
  'torch-unavailable': '手电筒不可用或被相机占用',
  'no-player': '未检测到播放器确认',
  'api-unsupported': '当前系统版本不支持此操作',
  'busy': '当前有操作正在执行，请稍候',
  'cancelled': '操作已取消',
  'gesture-failed': '系统拒绝注入手势，请重试',
  'out-of-bounds': '触控位置超出屏幕范围'
}

function isObj(v) {
  return !!v && typeof v === 'object' && !Array.isArray(v)
}

function isFin(v) {
  return typeof v === 'number' && Number.isFinite(v)
}

function isInt(v) {
  return typeof v === 'number' && Number.isInteger(v)
}

function isNonNegInt(v) {
  return isInt(v) && v >= 0
}

function isUnitCoord(v) {
  return isFin(v) && v >= 0 && v <= 1
}

function roundNorm(v) {
  return Math.round(v * 100000) / 100000
}

function isValidRot(v) {
  return isInt(v) && v >= 0 && v <= 3
}

function decodeObj(raw) {
  if (typeof raw === 'string') {
    try {
      const parsed = JSON.parse(raw)
      return isObj(parsed) ? parsed : null
    } catch (e) {
      return null
    }
  }
  return isObj(raw) ? raw : null
}

function filterFeatures(list) {
  const src = Array.isArray(list) ? list : FEATURE_LIST
  const out = []
  for (let i = 0; i < src.length; i++) {
    const f = src[i]
    if (typeof f === 'string' && FEATURE_LIST.indexOf(f) >= 0 && out.indexOf(f) < 0) {
      out.push(f)
    }
  }
  return out
}

function validateFeatures(list) {
  if (!Array.isArray(list)) return null
  const out = []
  for (let i = 0; i < list.length; i++) {
    const f = list[i]
    if (typeof f !== 'string') return null
    if (FEATURE_LIST.indexOf(f) >= 0 && out.indexOf(f) < 0) out.push(f)
  }
  return out
}

function hasForbiddenQuickKey(item) {
  for (let i = 0; i < FORBIDDEN_QUICK_KEYS.length; i++) {
    if (Object.prototype.hasOwnProperty.call(item, FORBIDDEN_QUICK_KEYS[i])) return true
  }
  return false
}

function fitsV2(json) {
  return byteLength(json) <= MAX_V2_BYTES ? json : null
}

function optTs(o) {
  return o && isFin(o.ts) ? o.ts : Date.now()
}

function optId(o, prefix) {
  return o && typeof o.id === 'string' && o.id.length > 0 ? o.id : makeId(prefix)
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

/** v1 动作是否合法。 */
export function isValidAction(action) {
  return ACTION_LIST.indexOf(action) >= 0
}

/** v2 触控操作是否合法。 */
export function isValidTouchOp(op) {
  return TOUCH_OP_LIST.indexOf(op) >= 0
}

/** v2 状态是否合法。 */
export function isValidState(state) {
  return STATE_LIST.indexOf(state) >= 0
}

/** v2 状态是否为终态。 */
export function isTerminalState(state) {
  return TERMINAL_STATE_LIST.indexOf(state) >= 0
}

/** v2 原因码是否合法。 */
export function isValidReason(reason) {
  return REASON_LIST.indexOf(reason) >= 0
}

/** 将 v2 原因码收敛为老手环可识别的 v1 ack 原因码。 */
export function toV1AckReason(reason) {
  if (reason === REASONS.OK) return ACK_REASONS.OK
  if (reason === REASONS.A11Y_DISABLED) return ACK_REASONS.A11Y_DISABLED
  if (reason === REASONS.SCREEN_OFF) return ACK_REASONS.SCREEN_OFF
  return ACK_REASONS.GESTURE_FAILED
}

/** 生成唯一 id：`rm-<base36 时间戳>-<随机后缀>`。 */
export function makeId(prefix) {
  const p = prefix || 'rm'
  const now = Date.now().toString(36)
  const rand = Math.random().toString(36).slice(2, 8)
  return p + '-' + now + '-' + rand
}

/** 递增序号：每次发送 +1。非法/缺失入参按 0 起算；负数收敛到 0。 */
export function nextSeq(prev) {
  const n = typeof prev === 'number' && Number.isFinite(prev) ? Math.floor(prev) : 0
  return Math.max(0, n) + 1
}

// ---------------------------------------------------------------------------
// v1 编解码与校验（保持 100% 兼容）
// ---------------------------------------------------------------------------

/**
 * 编码 v1 cmd 帧（字段顺序固定，单包 ≤ MAX_CMD_BYTES）。
 */
export function encodeCmd(action, seq, opts) {
  if (!isValidAction(action)) return null
  if (!isNonNegInt(seq)) return null
  const o = isObj(opts) ? opts : {}
  const id = optId(o)
  const ts = optTs(o)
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

/** 编码 v1 ack 帧。reason 不在 ACK_REASONS 内返回 null。 */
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
 * 解析 v1 协议消息（保持严格 v === 1，避免破坏既有 v1 调用方与单测）。
 * v2 或混合版本消息请用 parseV2 / parseAny。
 */
export function parse(raw) {
  const obj = decodeObj(raw)
  if (!obj) return { ok: false, reason: ERRORS.BAD_JSON }
  if (obj.app !== APP_ID) return { ok: false, reason: ERRORS.BAD_APP }
  if (obj.v !== VERSION) return { ok: false, reason: ERRORS.VERSION }
  if (typeof obj.type !== 'string') return { ok: false, reason: ERRORS.BAD_TYPE }
  return { ok: true, msg: obj }
}

/** 校验 v1 cmd 帧。 */
export function validateCmd(obj) {
  let msg = obj
  if (typeof obj === 'string') {
    const p = parse(obj)
    if (!p.ok) return { ok: false, reason: p.reason }
    msg = p.msg
  }
  if (!isObj(msg)) return { ok: false, reason: ERRORS.BAD_JSON }
  if (msg.app !== APP_ID) return { ok: false, reason: ERRORS.BAD_APP }
  if (msg.v !== VERSION) return { ok: false, reason: ERRORS.VERSION }
  if (msg.type !== TYPES.CMD) return { ok: false, reason: ERRORS.BAD_TYPE }
  if (typeof msg.id !== 'string' || msg.id.length === 0) {
    return { ok: false, reason: ERRORS.MISSING_ID }
  }
  if (typeof msg.seq !== 'number') return { ok: false, reason: ERRORS.MISSING_SEQ }
  if (!isNonNegInt(msg.seq)) return { ok: false, reason: ERRORS.BAD_SEQ }
  if (!isValidAction(msg.action)) return { ok: false, reason: ERRORS.UNKNOWN_ACTION }
  return {
    ok: true,
    id: msg.id,
    seq: msg.seq,
    action: msg.action,
    ts: typeof msg.ts === 'number' ? msg.ts : null
  }
}

/** 校验 v1 ack 帧。 */
export function validateAck(obj) {
  let msg = obj
  if (typeof obj === 'string') {
    const p = parse(obj)
    if (!p.ok) return { ok: false, reason: p.reason }
    msg = p.msg
  }
  if (!isObj(msg)) return { ok: false, reason: ERRORS.BAD_JSON }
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
  return { ok: true, id: msg.id, passed: msg.ok, reason: msg.reason }
}

// ---------------------------------------------------------------------------
// 通用分流解析（v1 + v2）
// ---------------------------------------------------------------------------

/** 解析 v2 协议信封（严格 v === 2 且 type 属于 V2_TYPE_LIST）。 */
export function parseV2(raw) {
  const obj = decodeObj(raw)
  if (!obj) return { ok: false, reason: ERRORS.BAD_JSON }
  if (obj.app !== APP_ID) return { ok: false, reason: ERRORS.BAD_APP }
  if (obj.v !== VERSION_V2) return { ok: false, reason: ERRORS.VERSION }
  if (typeof obj.type !== 'string' || V2_TYPE_LIST.indexOf(obj.type) < 0) {
    return { ok: false, reason: ERRORS.BAD_TYPE }
  }
  return { ok: true, v: VERSION_V2, type: obj.type, msg: obj }
}

/** 解析 v1 或 v2 协议信封，便于两端单入口分流（四向兼容）。 */
export function parseAny(raw) {
  const obj = decodeObj(raw)
  if (!obj) return { ok: false, reason: ERRORS.BAD_JSON }
  if (obj.app !== APP_ID) return { ok: false, reason: ERRORS.BAD_APP }
  if (obj.v === VERSION) {
    if (typeof obj.type !== 'string' || V1_TYPE_LIST.indexOf(obj.type) < 0) {
      return { ok: false, reason: ERRORS.BAD_TYPE }
    }
    return { ok: true, v: VERSION, type: obj.type, msg: obj }
  }
  if (obj.v === VERSION_V2) {
    if (typeof obj.type !== 'string' || V2_TYPE_LIST.indexOf(obj.type) < 0) {
      return { ok: false, reason: ERRORS.BAD_TYPE }
    }
    return { ok: true, v: VERSION_V2, type: obj.type, msg: obj }
  }
  return { ok: false, reason: ERRORS.VERSION }
}

// ---------------------------------------------------------------------------
// v2 编解码与校验
// ---------------------------------------------------------------------------

function checkV2Envelope(obj, expectedType) {
  let msg = obj
  if (typeof obj === 'string') {
    const p = parseV2(obj)
    if (!p.ok) return { ok: false, reason: p.reason }
    msg = p.msg
  }
  if (!isObj(msg)) return { ok: false, reason: ERRORS.BAD_JSON }
  if (msg.app !== APP_ID) return { ok: false, reason: ERRORS.BAD_APP }
  if (msg.v !== VERSION_V2) return { ok: false, reason: ERRORS.VERSION }
  if (msg.type !== expectedType) return { ok: false, reason: ERRORS.BAD_TYPE }
  if (typeof msg.id !== 'string' || msg.id.length === 0) {
    return { ok: false, reason: ERRORS.MISSING_ID }
  }
  return { ok: true, msg: msg }
}

/** 编码 v2 hello（watch → phone 能力协商）。 */
export function encodeHello(opts) {
  const o = isObj(opts) ? opts : {}
  const client = typeof o.client === 'string' && o.client.length > 0 ? o.client : 'watch'
  const maxV = o.maxV == null ? VERSION_V2 : o.maxV
  if (!isInt(maxV) || maxV < VERSION_V2) return null
  const feats = filterFeatures(o.feats)
  const payload = {
    app: APP_ID,
    v: VERSION_V2,
    type: TYPES.HELLO,
    id: optId(o),
    client: client,
    maxV: maxV,
    feats: feats,
    ts: optTs(o)
  }
  return fitsV2(JSON.stringify(payload))
}

/** 校验 v2 hello 帧。 */
export function validateHello(obj) {
  const env = checkV2Envelope(obj, TYPES.HELLO)
  if (!env.ok) return env
  const msg = env.msg
  const client = msg.client == null ? 'watch' : msg.client
  if (typeof client !== 'string' || client.length === 0) {
    return { ok: false, reason: ERRORS.BAD_FIELD }
  }
  const maxV = msg.maxV == null ? VERSION_V2 : msg.maxV
  if (!isInt(maxV) || maxV < VERSION_V2) {
    return { ok: false, reason: ERRORS.BAD_FIELD }
  }
  const feats = msg.feats == null ? [] : validateFeatures(msg.feats)
  if (feats === null) return { ok: false, reason: ERRORS.BAD_FIELD }
  return {
    ok: true,
    id: msg.id,
    client: client,
    maxV: maxV,
    feats: feats,
    ts: isFin(msg.ts) ? msg.ts : null
  }
}

/** 编码 v2 caps（phone → watch 能力与屏幕状态快照）。 */
export function encodeCaps(caps, opts) {
  if (!isObj(caps)) return null
  const o = isObj(opts) ? opts : {}
  const pv = caps.pv == null ? VERSION_V2 : caps.pv
  if (!isInt(pv) || pv < VERSION) return null
  const feats = filterFeatures(caps.feats)
  if (!isNonNegInt(caps.w) || !isNonNegInt(caps.h)) return null
  if (!isValidRot(caps.rot)) return null
  if (!isNonNegInt(caps.lv) || !isNonNegInt(caps.cv)) return null
  if (typeof caps.a11y !== 'boolean' || typeof caps.screenAllowed !== 'boolean') return null
  if (typeof caps.rec !== 'boolean') return null
  const torch = caps.torch == null ? TORCH_STATES.UNKNOWN : caps.torch
  if (TORCH_STATE_LIST.indexOf(torch) < 0) return null
  const activeRunId = caps.activeRunId == null ? '' : String(caps.activeRunId)
  if (!isNonNegInt(caps.quickCount)) return null
  const payload = {
    app: APP_ID,
    v: VERSION_V2,
    type: TYPES.CAPS,
    id: optId(o),
    pv: pv,
    feats: feats,
    w: caps.w,
    h: caps.h,
    rot: caps.rot,
    lv: caps.lv,
    cv: caps.cv,
    a11y: caps.a11y,
    screenAllowed: caps.screenAllowed,
    rec: caps.rec,
    torch: torch,
    activeRunId: activeRunId,
    quickCount: caps.quickCount,
    ts: optTs(o)
  }
  return fitsV2(JSON.stringify(payload))
}

/** 校验 v2 caps 帧。 */
export function validateCaps(obj) {
  const env = checkV2Envelope(obj, TYPES.CAPS)
  if (!env.ok) return env
  const msg = env.msg
  if (!isInt(msg.pv) || msg.pv < VERSION) return { ok: false, reason: ERRORS.BAD_FIELD }
  const feats = validateFeatures(msg.feats)
  if (feats === null) return { ok: false, reason: ERRORS.BAD_FIELD }
  if (!isNonNegInt(msg.w) || !isNonNegInt(msg.h)) return { ok: false, reason: ERRORS.BAD_FIELD }
  if (!isValidRot(msg.rot)) return { ok: false, reason: ERRORS.BAD_FIELD }
  if (!isNonNegInt(msg.lv) || !isNonNegInt(msg.cv)) return { ok: false, reason: ERRORS.BAD_FIELD }
  if (typeof msg.a11y !== 'boolean' || typeof msg.screenAllowed !== 'boolean' || typeof msg.rec !== 'boolean') {
    return { ok: false, reason: ERRORS.BAD_FIELD }
  }
  if (typeof msg.torch !== 'string' || TORCH_STATE_LIST.indexOf(msg.torch) < 0) {
    return { ok: false, reason: ERRORS.BAD_FIELD }
  }
  if (typeof msg.activeRunId !== 'string') return { ok: false, reason: ERRORS.BAD_FIELD }
  if (!isNonNegInt(msg.quickCount)) return { ok: false, reason: ERRORS.BAD_FIELD }
  return {
    ok: true,
    id: msg.id,
    pv: msg.pv,
    feats: feats,
    w: msg.w,
    h: msg.h,
    rot: msg.rot,
    lv: msg.lv,
    cv: msg.cv,
    a11y: msg.a11y,
    screenAllowed: msg.screenAllowed,
    rec: msg.rec,
    torch: msg.torch,
    activeRunId: msg.activeRunId,
    quickCount: msg.quickCount,
    ts: isFin(msg.ts) ? msg.ts : null
  }
}

/**
 * 编码 v2 touch 帧（归一化当前显示坐标，严禁越界吸附）。
 * params: { op, lv, rot?, x, y, path?:[[x,y],...], dur?, hold?, scale? }
 */
export function encodeTouch(params, seq, opts) {
  if (!isObj(params)) return null
  if (!isNonNegInt(seq)) return null
  if (!isValidTouchOp(params.op)) return null
  if (!isNonNegInt(params.lv)) return null
  if (params.rot != null && !isValidRot(params.rot)) return null
  if (!isUnitCoord(params.x) || !isUnitCoord(params.y)) return null

  let normPath = null
  if (params.path != null) {
    if (!Array.isArray(params.path) || params.path.length < 2 || params.path.length > MAX_PATH_POINTS) {
      return null
    }
    normPath = []
    for (let i = 0; i < params.path.length; i++) {
      const pt = params.path[i]
      if (!Array.isArray(pt) || pt.length !== 2 || !isUnitCoord(pt[0]) || !isUnitCoord(pt[1])) {
        return null
      }
      normPath.push([roundNorm(pt[0]), roundNorm(pt[1])])
    }
  }

  if (params.dur != null && (!isInt(params.dur) || params.dur < 1 || params.dur > MAX_DURATION_MS)) {
    return null
  }
  if (params.hold != null && (!isInt(params.hold) || params.hold < 0 || params.hold > MAX_DURATION_MS)) {
    return null
  }
  if (params.scale != null && (!isFin(params.scale) || params.scale <= 0 || params.scale > MAX_PINCH_SCALE)) {
    return null
  }

  const o = isObj(opts) ? opts : {}
  const payload = {
    app: APP_ID,
    v: VERSION_V2,
    type: TYPES.TOUCH,
    id: optId(o),
    seq: seq,
    op: params.op,
    lv: params.lv
  }
  if (params.rot != null) payload.rot = params.rot
  payload.x = roundNorm(params.x)
  payload.y = roundNorm(params.y)
  if (normPath) payload.path = normPath
  if (params.dur != null) payload.dur = params.dur
  if (params.hold != null) payload.hold = params.hold
  if (params.scale != null) payload.scale = Math.round(params.scale * 1000) / 1000
  payload.ts = optTs(o)
  return fitsV2(JSON.stringify(payload))
}

/** 校验 v2 touch 帧。 */
export function validateTouch(obj) {
  const env = checkV2Envelope(obj, TYPES.TOUCH)
  if (!env.ok) return env
  const msg = env.msg
  if (typeof msg.seq !== 'number') return { ok: false, reason: ERRORS.MISSING_SEQ }
  if (!isNonNegInt(msg.seq)) return { ok: false, reason: ERRORS.BAD_SEQ }
  if (!isValidTouchOp(msg.op)) return { ok: false, reason: ERRORS.UNKNOWN_ACTION }
  if (!isNonNegInt(msg.lv)) return { ok: false, reason: ERRORS.BAD_FIELD }
  if (msg.rot != null && !isValidRot(msg.rot)) return { ok: false, reason: ERRORS.BAD_FIELD }
  if (!isUnitCoord(msg.x) || !isUnitCoord(msg.y)) return { ok: false, reason: REASONS.OUT_OF_BOUNDS }

  let path = null
  if (msg.path != null) {
    if (!Array.isArray(msg.path) || msg.path.length < 2 || msg.path.length > MAX_PATH_POINTS) {
      return { ok: false, reason: ERRORS.BAD_FIELD }
    }
    path = []
    for (let i = 0; i < msg.path.length; i++) {
      const pt = msg.path[i]
      if (!Array.isArray(pt) || pt.length !== 2) return { ok: false, reason: ERRORS.BAD_FIELD }
      if (!isUnitCoord(pt[0]) || !isUnitCoord(pt[1])) {
        return { ok: false, reason: REASONS.OUT_OF_BOUNDS }
      }
      path.push([pt[0], pt[1]])
    }
  }

  if (msg.dur != null && (!isInt(msg.dur) || msg.dur < 1 || msg.dur > MAX_DURATION_MS)) {
    return { ok: false, reason: ERRORS.BAD_FIELD }
  }
  if (msg.hold != null && (!isInt(msg.hold) || msg.hold < 0 || msg.hold > MAX_DURATION_MS)) {
    return { ok: false, reason: ERRORS.BAD_FIELD }
  }
  if (msg.scale != null && (!isFin(msg.scale) || msg.scale <= 0 || msg.scale > MAX_PINCH_SCALE)) {
    return { ok: false, reason: ERRORS.BAD_FIELD }
  }

  return {
    ok: true,
    id: msg.id,
    seq: msg.seq,
    op: msg.op,
    lv: msg.lv,
    rot: msg.rot != null ? msg.rot : null,
    x: msg.x,
    y: msg.y,
    path: path,
    dur: msg.dur != null ? msg.dur : null,
    hold: msg.hold != null ? msg.hold : null,
    scale: msg.scale != null ? msg.scale : null,
    ts: isFin(msg.ts) ? msg.ts : null
  }
}

/** 编码 v2 qlist 帧（请求一页快捷控制，默认 size=5）。 */
export function encodeQList(params, opts) {
  const p = isObj(params) ? params : {}
  const group = p.group == null ? QUICK_GROUPS.ALL : p.group
  if (QUICK_GROUP_LIST.indexOf(group) < 0) return null
  const page = p.page == null ? 1 : p.page
  const size = p.size == null ? QUICK_PAGE_SIZE : p.size
  if (!isInt(page) || page < 1) return null
  if (!isInt(size) || size < 1 || size > QUICK_PAGE_SIZE) return null
  if (p.cv != null && !isNonNegInt(p.cv)) return null
  const o = isObj(opts) ? opts : {}
  const payload = {
    app: APP_ID,
    v: VERSION_V2,
    type: TYPES.QLIST,
    id: optId(o),
    group: group,
    page: page,
    size: size
  }
  if (p.cv != null) payload.cv = p.cv
  payload.ts = optTs(o)
  return fitsV2(JSON.stringify(payload))
}

/** 校验 v2 qlist 帧。 */
export function validateQList(obj) {
  const env = checkV2Envelope(obj, TYPES.QLIST)
  if (!env.ok) return env
  const msg = env.msg
  const group = msg.group == null ? QUICK_GROUPS.ALL : msg.group
  if (typeof group !== 'string' || QUICK_GROUP_LIST.indexOf(group) < 0) {
    return { ok: false, reason: ERRORS.BAD_FIELD }
  }
  if (!isInt(msg.page) || msg.page < 1) return { ok: false, reason: ERRORS.BAD_FIELD }
  if (!isInt(msg.size) || msg.size < 1 || msg.size > QUICK_PAGE_SIZE) {
    return { ok: false, reason: ERRORS.BAD_FIELD }
  }
  if (msg.cv != null && !isNonNegInt(msg.cv)) return { ok: false, reason: ERRORS.BAD_FIELD }
  return {
    ok: true,
    id: msg.id,
    group: group,
    page: msg.page,
    size: msg.size,
    cv: msg.cv != null ? msg.cv : null,
    ts: isFin(msg.ts) ? msg.ts : null
  }
}

/**
 * 编码 v2 qpage 帧（仅白名单短字段，严禁带包名或组合轨迹）。
 * data: { id, group, page, pages, total, cv, items:[{id,name,group,status,confirm,running}] }
 */
export function encodeQPage(data, opts) {
  if (!isObj(data)) return null
  const group = data.group == null ? QUICK_GROUPS.ALL : data.group
  if (QUICK_GROUP_LIST.indexOf(group) < 0) return null
  if (!isInt(data.page) || data.page < 1) return null
  if (!isInt(data.pages) || data.pages < 1) return null
  if (!isNonNegInt(data.total) || !isNonNegInt(data.cv)) return null
  if (!Array.isArray(data.items) || data.items.length > QUICK_PAGE_SIZE) return null

  const cleanItems = []
  for (let i = 0; i < data.items.length; i++) {
    const it = data.items[i]
    if (!isObj(it)) return null
    if (typeof it.id !== 'string' || it.id.length === 0) return null
    if (typeof it.name !== 'string' || it.name.length === 0) return null
    if (QUICK_ITEM_GROUP_LIST.indexOf(it.group) < 0) return null
    if (QUICK_STATUS_LIST.indexOf(it.status) < 0) return null
    const name = it.name.length > MAX_SHORT_NAME_LEN ? it.name.slice(0, MAX_SHORT_NAME_LEN) : it.name
    cleanItems.push({
      id: it.id,
      name: name,
      group: it.group,
      status: it.status,
      confirm: !!it.confirm,
      running: !!it.running
    })
  }

  const o = isObj(opts) ? opts : {}
  const id = typeof data.id === 'string' && data.id.length > 0 ? data.id : optId(o)
  const payload = {
    app: APP_ID,
    v: VERSION_V2,
    type: TYPES.QPAGE,
    id: id,
    group: group,
    page: data.page,
    pages: data.pages,
    total: data.total,
    cv: data.cv,
    items: cleanItems,
    ts: optTs(o)
  }
  return fitsV2(JSON.stringify(payload))
}

/** 校验 v2 qpage 帧（出现包名/轨迹等禁带字段一律拒收）。 */
export function validateQPage(obj) {
  const env = checkV2Envelope(obj, TYPES.QPAGE)
  if (!env.ok) return env
  const msg = env.msg
  if (typeof msg.group !== 'string' || QUICK_GROUP_LIST.indexOf(msg.group) < 0) {
    return { ok: false, reason: ERRORS.BAD_FIELD }
  }
  if (!isInt(msg.page) || msg.page < 1) return { ok: false, reason: ERRORS.BAD_FIELD }
  if (!isInt(msg.pages) || msg.pages < 1) return { ok: false, reason: ERRORS.BAD_FIELD }
  if (!isNonNegInt(msg.total) || !isNonNegInt(msg.cv)) return { ok: false, reason: ERRORS.BAD_FIELD }
  if (!Array.isArray(msg.items) || msg.items.length > QUICK_PAGE_SIZE) {
    return { ok: false, reason: ERRORS.BAD_FIELD }
  }

  const items = []
  for (let i = 0; i < msg.items.length; i++) {
    const it = msg.items[i]
    if (!isObj(it) || hasForbiddenQuickKey(it)) return { ok: false, reason: ERRORS.BAD_FIELD }
    if (typeof it.id !== 'string' || it.id.length === 0) return { ok: false, reason: ERRORS.BAD_FIELD }
    if (typeof it.name !== 'string' || it.name.length === 0 || it.name.length > MAX_SHORT_NAME_LEN) {
      return { ok: false, reason: ERRORS.BAD_FIELD }
    }
    if (typeof it.group !== 'string' || QUICK_ITEM_GROUP_LIST.indexOf(it.group) < 0) {
      return { ok: false, reason: ERRORS.BAD_FIELD }
    }
    if (typeof it.status !== 'string' || QUICK_STATUS_LIST.indexOf(it.status) < 0) {
      return { ok: false, reason: ERRORS.BAD_FIELD }
    }
    if (typeof it.confirm !== 'boolean' || typeof it.running !== 'boolean') {
      return { ok: false, reason: ERRORS.BAD_FIELD }
    }
    items.push({
      id: it.id,
      name: it.name,
      group: it.group,
      status: it.status,
      confirm: it.confirm,
      running: it.running
    })
  }

  return {
    ok: true,
    id: msg.id,
    group: msg.group,
    page: msg.page,
    pages: msg.pages,
    total: msg.total,
    cv: msg.cv,
    items: items,
    ts: isFin(msg.ts) ? msg.ts : null
  }
}

/** 编码 v2 qexec 帧（执行快捷控制或组合动作）。 */
export function encodeQExec(actionId, seq, opts) {
  if (typeof actionId !== 'string' || actionId.length === 0) return null
  if (!isNonNegInt(seq)) return null
  const o = isObj(opts) ? opts : {}
  if (o.cv != null && !isNonNegInt(o.cv)) return null
  const payload = {
    app: APP_ID,
    v: VERSION_V2,
    type: TYPES.QEXEC,
    id: optId(o),
    seq: seq,
    actionId: actionId
  }
  if (o.cv != null) payload.cv = o.cv
  if (o.confirmed === true) payload.confirmed = true
  if (typeof o.token === 'string' && o.token.length > 0) payload.token = o.token
  if (typeof o.runId === 'string' && o.runId.length > 0) payload.runId = o.runId
  payload.ts = optTs(o)
  return fitsV2(JSON.stringify(payload))
}

/** 校验 v2 qexec 帧。 */
export function validateQExec(obj) {
  const env = checkV2Envelope(obj, TYPES.QEXEC)
  if (!env.ok) return env
  const msg = env.msg
  if (typeof msg.seq !== 'number') return { ok: false, reason: ERRORS.MISSING_SEQ }
  if (!isNonNegInt(msg.seq)) return { ok: false, reason: ERRORS.BAD_SEQ }
  if (typeof msg.actionId !== 'string' || msg.actionId.length === 0) {
    return { ok: false, reason: ERRORS.BAD_FIELD }
  }
  if (msg.cv != null && !isNonNegInt(msg.cv)) return { ok: false, reason: ERRORS.BAD_FIELD }
  if (msg.confirmed != null && typeof msg.confirmed !== 'boolean') {
    return { ok: false, reason: ERRORS.BAD_FIELD }
  }
  if (msg.token != null && typeof msg.token !== 'string') return { ok: false, reason: ERRORS.BAD_FIELD }
  if (msg.runId != null && typeof msg.runId !== 'string') return { ok: false, reason: ERRORS.BAD_FIELD }
  return {
    ok: true,
    id: msg.id,
    seq: msg.seq,
    actionId: msg.actionId,
    cv: msg.cv != null ? msg.cv : null,
    confirmed: msg.confirmed === true,
    token: msg.token || '',
    runId: msg.runId || '',
    ts: isFin(msg.ts) ? msg.ts : null
  }
}

/** 编码 v2 stop 帧（停止组合回放 / 提示音 / 取消当前手势）。 */
export function encodeStop(opts) {
  const o = isObj(opts) ? opts : {}
  const target = o.target == null ? STOP_TARGETS.ALL : o.target
  if (STOP_TARGET_LIST.indexOf(target) < 0) return null
  const payload = {
    app: APP_ID,
    v: VERSION_V2,
    type: TYPES.STOP,
    id: optId(o),
    target: target
  }
  if (typeof o.runId === 'string' && o.runId.length > 0) payload.runId = o.runId
  payload.ts = optTs(o)
  return fitsV2(JSON.stringify(payload))
}

/** 校验 v2 stop 帧。 */
export function validateStop(obj) {
  const env = checkV2Envelope(obj, TYPES.STOP)
  if (!env.ok) return env
  const msg = env.msg
  const target = msg.target == null ? STOP_TARGETS.ALL : msg.target
  if (typeof target !== 'string' || STOP_TARGET_LIST.indexOf(target) < 0) {
    return { ok: false, reason: ERRORS.BAD_FIELD }
  }
  if (msg.runId != null && typeof msg.runId !== 'string') return { ok: false, reason: ERRORS.BAD_FIELD }
  return {
    ok: true,
    id: msg.id,
    target: target,
    runId: msg.runId || '',
    ts: isFin(msg.ts) ? msg.ts : null
  }
}

/** 编码 v2 ack2 多态回执与运行进度帧。 */
export function encodeAck2(id, state, reason, opts) {
  if (typeof id !== 'string' || id.length === 0) return null
  if (!isValidState(state)) return null
  const r = reason == null ? REASONS.OK : String(reason)
  if (!isValidReason(r)) return null
  const o = isObj(opts) ? opts : {}
  if (o.step != null && !isNonNegInt(o.step)) return null
  if (o.steps != null && !isNonNegInt(o.steps)) return null
  const payload = {
    app: APP_ID,
    v: VERSION_V2,
    type: TYPES.ACK2,
    id: id,
    state: state,
    reason: r
  }
  if (typeof o.runId === 'string' && o.runId.length > 0) payload.runId = o.runId
  if (o.step != null) payload.step = o.step
  if (o.steps != null) payload.steps = o.steps
  if (typeof o.token === 'string' && o.token.length > 0) payload.token = o.token
  if (typeof o.note === 'string' && o.note.length > 0) {
    payload.note = o.note.length > MAX_NOTE_LEN ? o.note.slice(0, MAX_NOTE_LEN) : o.note
  }
  payload.ts = optTs(o)
  return fitsV2(JSON.stringify(payload))
}

/** 校验 v2 ack2 帧。 */
export function validateAck2(obj) {
  const env = checkV2Envelope(obj, TYPES.ACK2)
  if (!env.ok) return env
  const msg = env.msg
  if (typeof msg.state !== 'string' || !isValidState(msg.state)) {
    return { ok: false, reason: ERRORS.BAD_ACK }
  }
  if (typeof msg.reason !== 'string' || !isValidReason(msg.reason)) {
    return { ok: false, reason: ERRORS.BAD_ACK }
  }
  if (msg.runId != null && typeof msg.runId !== 'string') return { ok: false, reason: ERRORS.BAD_ACK }
  if (msg.step != null && !isNonNegInt(msg.step)) return { ok: false, reason: ERRORS.BAD_ACK }
  if (msg.steps != null && !isNonNegInt(msg.steps)) return { ok: false, reason: ERRORS.BAD_ACK }
  if (msg.token != null && typeof msg.token !== 'string') return { ok: false, reason: ERRORS.BAD_ACK }
  if (msg.note != null && typeof msg.note !== 'string') return { ok: false, reason: ERRORS.BAD_ACK }
  return {
    ok: true,
    id: msg.id,
    state: msg.state,
    reason: msg.reason,
    runId: msg.runId || '',
    step: msg.step != null ? msg.step : null,
    steps: msg.steps != null ? msg.steps : null,
    token: msg.token || '',
    note: msg.note || '',
    ts: isFin(msg.ts) ? msg.ts : null
  }
}

/** 编码 v2 status 帧（伴侣侧状态增量推送，字段均按需携带）。 */
export function encodeStatus(status, opts) {
  if (!isObj(status)) return null
  const o = isObj(opts) ? opts : {}
  const payload = {
    app: APP_ID,
    v: VERSION_V2,
    type: TYPES.STATUS,
    id: optId(o, 'st')
  }
  if (status.w != null) {
    if (!isNonNegInt(status.w)) return null
    payload.w = status.w
  }
  if (status.h != null) {
    if (!isNonNegInt(status.h)) return null
    payload.h = status.h
  }
  if (status.rot != null) {
    if (!isValidRot(status.rot)) return null
    payload.rot = status.rot
  }
  if (status.lv != null) {
    if (!isNonNegInt(status.lv)) return null
    payload.lv = status.lv
  }
  if (status.cv != null) {
    if (!isNonNegInt(status.cv)) return null
    payload.cv = status.cv
  }
  if (status.a11y != null) {
    if (typeof status.a11y !== 'boolean') return null
    payload.a11y = status.a11y
  }
  if (status.screenAllowed != null) {
    if (typeof status.screenAllowed !== 'boolean') return null
    payload.screenAllowed = status.screenAllowed
  }
  if (status.rec != null) {
    if (typeof status.rec !== 'boolean') return null
    payload.rec = status.rec
  }
  if (status.torch != null) {
    if (TORCH_STATE_LIST.indexOf(status.torch) < 0) return null
    payload.torch = status.torch
  }
  if (status.activeRunId != null) {
    if (typeof status.activeRunId !== 'string') return null
    payload.activeRunId = status.activeRunId
  }
  if (status.ring != null) {
    if (typeof status.ring !== 'boolean') return null
    payload.ring = status.ring
  }
  if (status.quickCount != null) {
    if (!isNonNegInt(status.quickCount)) return null
    payload.quickCount = status.quickCount
  }
  payload.ts = optTs(o)
  return fitsV2(JSON.stringify(payload))
}

/** 校验 v2 status 帧。 */
export function validateStatus(obj) {
  const env = checkV2Envelope(obj, TYPES.STATUS)
  if (!env.ok) return env
  const msg = env.msg
  if (msg.w != null && !isNonNegInt(msg.w)) return { ok: false, reason: ERRORS.BAD_FIELD }
  if (msg.h != null && !isNonNegInt(msg.h)) return { ok: false, reason: ERRORS.BAD_FIELD }
  if (msg.rot != null && !isValidRot(msg.rot)) return { ok: false, reason: ERRORS.BAD_FIELD }
  if (msg.lv != null && !isNonNegInt(msg.lv)) return { ok: false, reason: ERRORS.BAD_FIELD }
  if (msg.cv != null && !isNonNegInt(msg.cv)) return { ok: false, reason: ERRORS.BAD_FIELD }
  if (msg.a11y != null && typeof msg.a11y !== 'boolean') return { ok: false, reason: ERRORS.BAD_FIELD }
  if (msg.screenAllowed != null && typeof msg.screenAllowed !== 'boolean') {
    return { ok: false, reason: ERRORS.BAD_FIELD }
  }
  if (msg.rec != null && typeof msg.rec !== 'boolean') return { ok: false, reason: ERRORS.BAD_FIELD }
  if (msg.torch != null && (typeof msg.torch !== 'string' || TORCH_STATE_LIST.indexOf(msg.torch) < 0)) {
    return { ok: false, reason: ERRORS.BAD_FIELD }
  }
  if (msg.activeRunId != null && typeof msg.activeRunId !== 'string') {
    return { ok: false, reason: ERRORS.BAD_FIELD }
  }
  if (msg.ring != null && typeof msg.ring !== 'boolean') return { ok: false, reason: ERRORS.BAD_FIELD }
  if (msg.quickCount != null && !isNonNegInt(msg.quickCount)) {
    return { ok: false, reason: ERRORS.BAD_FIELD }
  }
  return {
    ok: true,
    id: msg.id,
    w: msg.w != null ? msg.w : null,
    h: msg.h != null ? msg.h : null,
    rot: msg.rot != null ? msg.rot : null,
    lv: msg.lv != null ? msg.lv : null,
    cv: msg.cv != null ? msg.cv : null,
    a11y: msg.a11y != null ? msg.a11y : null,
    screenAllowed: msg.screenAllowed != null ? msg.screenAllowed : null,
    rec: msg.rec != null ? msg.rec : null,
    torch: msg.torch != null ? msg.torch : null,
    activeRunId: msg.activeRunId != null ? msg.activeRunId : null,
    ring: msg.ring != null ? msg.ring : null,
    quickCount: msg.quickCount != null ? msg.quickCount : null,
    ts: isFin(msg.ts) ? msg.ts : null
  }
}

export default {
  APP_ID,
  VERSION,
  VERSION_V2,
  TARGET_PKG,
  TYPES,
  V1_TYPE_LIST,
  V2_TYPE_LIST,
  ACTIONS,
  ACTION_LIST,
  ACK_REASONS,
  ACK_REASON_LIST,
  FEATURES,
  FEATURE_LIST,
  TOUCH_OPS,
  TOUCH_OP_LIST,
  STATES,
  STATE_LIST,
  TERMINAL_STATE_LIST,
  REASONS,
  REASON_LIST,
  QUICK_GROUPS,
  QUICK_GROUP_LIST,
  QUICK_ITEM_GROUP_LIST,
  QUICK_STATUS,
  QUICK_STATUS_LIST,
  TORCH_STATES,
  TORCH_STATE_LIST,
  STOP_TARGETS,
  STOP_TARGET_LIST,
  FORBIDDEN_QUICK_KEYS,
  MAX_CMD_BYTES,
  MAX_V2_BYTES,
  QUICK_PAGE_SIZE,
  MAX_PATH_POINTS,
  MAX_SHORT_NAME_LEN,
  MAX_NOTE_LEN,
  MAX_DURATION_MS,
  MAX_PINCH_SCALE,
  ERRORS,
  STATE_TEXT,
  ERROR_TEXT,
  byteLength,
  isValidAction,
  isValidTouchOp,
  isValidState,
  isTerminalState,
  isValidReason,
  toV1AckReason,
  makeId,
  nextSeq,
  encodeCmd,
  encodeAck,
  parse,
  parseV2,
  parseAny,
  validateCmd,
  validateAck,
  encodeHello,
  validateHello,
  encodeCaps,
  validateCaps,
  encodeTouch,
  validateTouch,
  encodeQList,
  validateQList,
  encodeQPage,
  validateQPage,
  encodeQExec,
  validateQExec,
  encodeStop,
  validateStop,
  encodeAck2,
  validateAck2,
  encodeStatus,
  validateStatus
}
