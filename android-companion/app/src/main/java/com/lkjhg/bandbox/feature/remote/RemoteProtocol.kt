package com.lkjhg.bandbox.feature.remote

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonSyntaxException
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToLong
import kotlin.random.Random

/**
 * 手机遥控协议（`bandbox-remote`）Kotlin 实现：v1 五键翻页器 + v2 触屏器/快捷控制/组合手势。
 *
 * 真源：`src/utils/remoteProtocol.js`（两端字段名、枚举、校验规则与中文文案 1:1 对齐）。
 *
 * v1 帧（100% 保持原字段顺序与 120 字节上限）：
 *   cmd  { app, v:1, type:'cmd', id, seq, action, ts }
 *   ack  { app, v:1, type:'ack', id, ok, reason }
 *
 * v2 帧（app:'bandbox-remote', v:2）：
 *   hello  { app, v:2, type:'hello', id, client, maxV, feats, ts }
 *   caps   { app, v:2, type:'caps', id, pv, feats, w, h, rot, lv, cv, a11y, screenAllowed, rec, torch, activeRunId, quickCount, ts }
 *   touch  { app, v:2, type:'touch', id, seq, op, lv, rot?, x, y, path?, dur?, hold?, scale?, ts }
 *   qlist  { app, v:2, type:'qlist', id, group, page, size, cv?, ts }
 *   qpage  { app, v:2, type:'qpage', id, group, page, pages, total, cv, items, ts }
 *   qexec  { app, v:2, type:'qexec', id, seq, actionId, cv?, confirmed?, token?, runId?, ts }
 *   stop   { app, v:2, type:'stop', id, target, runId?, ts }
 *   ack2   { app, v:2, type:'ack2', id, state, reason, runId?, step?, steps?, token?, note?, ts }
 *   status { app, v:2, type:'status', id, w?, h?, rot?, lv?, cv?, a11y?, screenAllowed?, rec?, torch?, activeRunId?, ring?, quickCount?, ts }
 */
object RemoteProtocol {

    const val APP_ID = "bandbox-remote"
    const val VERSION = 1
    const val VERSION_V2 = 2

    /** 目标快应用包名（手表端 BandBox）。 */
    const val TARGET_PKG = "com.lkjhg.bandbox"

    object TYPES {
        const val CMD = "cmd"
        const val ACK = "ack"
        const val HELLO = "hello"
        const val CAPS = "caps"
        const val TOUCH = "touch"
        const val QLIST = "qlist"
        const val QPAGE = "qpage"
        const val QEXEC = "qexec"
        const val STOP = "stop"
        const val ACK2 = "ack2"
        const val STATUS = "status"
    }

    val V1_TYPE_LIST: List<String> = listOf(TYPES.CMD, TYPES.ACK)
    val V2_TYPE_LIST: List<String> = listOf(
        TYPES.HELLO,
        TYPES.CAPS,
        TYPES.TOUCH,
        TYPES.QLIST,
        TYPES.QPAGE,
        TYPES.QEXEC,
        TYPES.STOP,
        TYPES.ACK2,
        TYPES.STATUS,
    )

    /** 五向动作枚举（v1 cmd）。 */
    object ACTIONS {
        const val UP = "up"
        const val DOWN = "down"
        const val LEFT = "left"
        const val RIGHT = "right"
        const val TAP = "tap"
    }

    val ACTION_LIST: List<String> = listOf(
        ACTIONS.UP,
        ACTIONS.DOWN,
        ACTIONS.LEFT,
        ACTIONS.RIGHT,
        ACTIONS.TAP,
    )

    /** v1 回执原因枚举（空串表示成功；老手环只认这四项）。 */
    object ACK_REASONS {
        const val OK = ""
        const val A11Y_DISABLED = "a11y-disabled"
        const val SCREEN_OFF = "screen-off"
        const val GESTURE_FAILED = "gesture-failed"
    }

    val ACK_REASON_LIST: List<String> = listOf(
        ACK_REASONS.OK,
        ACK_REASONS.A11Y_DISABLED,
        ACK_REASONS.SCREEN_OFF,
        ACK_REASONS.GESTURE_FAILED,
    )

    /** v2 能力标识。 */
    object FEATURES {
        const val KEYS = "keys"
        const val TOUCH = "touch"
        const val QUICK = "quick"
        const val MACRO = "macro"
        const val STOP = "stop"
        const val ACK2 = "ack2"
    }

    val FEATURE_LIST: List<String> = listOf(
        FEATURES.KEYS,
        FEATURES.TOUCH,
        FEATURES.QUICK,
        FEATURES.MACRO,
        FEATURES.STOP,
        FEATURES.ACK2,
    )

    /** v2 触控手势类型。 */
    object TOUCH_OPS {
        const val TAP = "tap"
        const val DOUBLE_TAP = "double_tap"
        const val LONG_PRESS = "long_press"
        const val SWIPE = "swipe"
        const val DRAG = "drag"
        const val PINCH_IN = "pinch_in"
        const val PINCH_OUT = "pinch_out"
    }

    val TOUCH_OP_LIST: List<String> = listOf(
        TOUCH_OPS.TAP,
        TOUCH_OPS.DOUBLE_TAP,
        TOUCH_OPS.LONG_PRESS,
        TOUCH_OPS.SWIPE,
        TOUCH_OPS.DRAG,
        TOUCH_OPS.PINCH_IN,
        TOUCH_OPS.PINCH_OUT,
    )

    /** v2 多态回执状态。 */
    object STATES {
        const val RECEIVED = "received"
        const val RUNNING = "running"
        const val COMPLETED = "completed"
        const val SENT = "sent"
        const val CANCELLED = "cancelled"
        const val FAILED = "failed"
    }

    val STATE_LIST: List<String> = listOf(
        STATES.RECEIVED,
        STATES.RUNNING,
        STATES.COMPLETED,
        STATES.SENT,
        STATES.CANCELLED,
        STATES.FAILED,
    )

    val TERMINAL_STATE_LIST: List<String> = listOf(
        STATES.COMPLETED,
        STATES.SENT,
        STATES.CANCELLED,
        STATES.FAILED,
    )

    /** v2 丰富原因码（空串表示无错误）。 */
    object REASONS {
        const val OK = ""
        const val A11Y_DISABLED = "a11y-disabled"
        const val SCREEN_OFF = "screen-off"
        const val STALE_LAYOUT = "stale-layout"
        const val STALE_CONFIG = "stale-config"
        const val RECORDING_ACTIVE = "recording-active"
        const val DISABLED = "disabled"
        const val CONFIRM_REQUIRED = "confirm-required"
        const val PERMISSION_MISSING = "permission-missing"
        const val APP_UNAVAILABLE = "app-unavailable"
        const val BAL_BLOCKED = "bal-blocked"
        const val TORCH_UNAVAILABLE = "torch-unavailable"
        const val NO_PLAYER = "no-player"
        const val API_UNSUPPORTED = "api-unsupported"
        const val BUSY = "busy"
        const val CANCELLED = "cancelled"
        const val GESTURE_FAILED = "gesture-failed"
        const val OUT_OF_BOUNDS = "out-of-bounds"
    }

    val REASON_LIST: List<String> = listOf(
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
        REASONS.OUT_OF_BOUNDS,
    )

    /** 快捷控制分组。 */
    object QUICK_GROUPS {
        const val ALL = "all"
        const val COMMON = "common"
        const val MEDIA = "media"
        const val TOOLS = "tools"
        const val APPS = "apps"
    }

    val QUICK_GROUP_LIST: List<String> = listOf(
        QUICK_GROUPS.ALL,
        QUICK_GROUPS.COMMON,
        QUICK_GROUPS.MEDIA,
        QUICK_GROUPS.TOOLS,
        QUICK_GROUPS.APPS,
    )

    val QUICK_ITEM_GROUP_LIST: List<String> = listOf(
        QUICK_GROUPS.COMMON,
        QUICK_GROUPS.MEDIA,
        QUICK_GROUPS.TOOLS,
        QUICK_GROUPS.APPS,
    )

    /** 快捷控制条目状态枚举。 */
    object QUICK_STATUS {
        const val READY = "ready"
        const val UNKNOWN = "unknown"
        const val DISABLED = "disabled"
        const val UNAVAILABLE = "unavailable"
        const val PERMISSION_MISSING = "permission-missing"
        const val API_UNSUPPORTED = "api-unsupported"
        const val BUSY = "busy"
        const val ON = "on"
        const val OFF = "off"
    }

    val QUICK_STATUS_LIST: List<String> = listOf(
        QUICK_STATUS.READY,
        QUICK_STATUS.UNKNOWN,
        QUICK_STATUS.DISABLED,
        QUICK_STATUS.UNAVAILABLE,
        QUICK_STATUS.PERMISSION_MISSING,
        QUICK_STATUS.API_UNSUPPORTED,
        QUICK_STATUS.BUSY,
        QUICK_STATUS.ON,
        QUICK_STATUS.OFF,
    )

    /** 手电筒状态。 */
    object TORCH_STATES {
        const val UNKNOWN = "unknown"
        const val ON = "on"
        const val OFF = "off"
        const val UNAVAILABLE = "unavailable"
    }

    val TORCH_STATE_LIST: List<String> = listOf(
        TORCH_STATES.UNKNOWN,
        TORCH_STATES.ON,
        TORCH_STATES.OFF,
        TORCH_STATES.UNAVAILABLE,
    )

    /** stop 目标范围。 */
    object STOP_TARGETS {
        const val ALL = "all"
        const val MACRO = "macro"
        const val RINGTONE = "ringtone"
        const val GESTURE = "gesture"
    }

    val STOP_TARGET_LIST: List<String> = listOf(
        STOP_TARGETS.ALL,
        STOP_TARGETS.MACRO,
        STOP_TARGETS.RINGTONE,
        STOP_TARGETS.GESTURE,
    )

    /** qpage 严格禁止出现的敏感字段（防包名/轨迹泄漏到手环）。 */
    val FORBIDDEN_QUICK_KEYS: Set<String> = setOf(
        "pkg",
        "package",
        "packageName",
        "steps",
        "points",
        "path",
        "trajectory",
        "strokes",
        "coords",
    )

    /** v1 cmd 单帧字节上限：极简单包，最小化蓝牙延迟。 */
    const val MAX_CMD_BYTES = 120
    const val MAX_V2_BYTES = 1024
    const val QUICK_PAGE_SIZE = 5
    const val MAX_PATH_POINTS = 16
    const val MAX_SHORT_NAME_LEN = 16
    const val MAX_NOTE_LEN = 40
    const val MAX_DURATION_MS = 5000
    const val MAX_PINCH_SCALE = 5.0

    object ERRORS {
        const val BAD_JSON = "bad-json"
        const val BAD_APP = "bad-app"
        const val VERSION = "version"
        const val BAD_TYPE = "bad-type"
        const val MISSING_ID = "missing-id"
        const val MISSING_SEQ = "missing-seq"
        const val BAD_SEQ = "bad-seq"
        const val UNKNOWN_ACTION = "unknown-action"
        const val BAD_ACK = "bad-ack"
        const val BAD_FIELD = "bad-field"
        const val TOO_LARGE = "too-large"
    }

    /** 回执状态 → 中文提示（两端同步）。 */
    val STATE_TEXT: Map<String, String> = mapOf(
        STATES.RECEIVED to "已接收",
        STATES.RUNNING to "执行中",
        STATES.COMPLETED to "已执行",
        STATES.SENT to "已发出",
        STATES.CANCELLED to "已取消",
        STATES.FAILED to "执行失败",
    )

    /** 错误码 / 回执原因 → 中文提示（两端同步）。 */
    val ERROR_TEXT: Map<String, String> = mapOf(
        ERRORS.BAD_JSON to "消息格式错误",
        ERRORS.BAD_APP to "消息来源不匹配",
        ERRORS.VERSION to "协议版本不匹配，请更新插件或手环应用",
        ERRORS.BAD_TYPE to "消息类型不匹配",
        ERRORS.MISSING_ID to "指令缺少唯一 id",
        ERRORS.MISSING_SEQ to "指令缺少递增序号 seq",
        ERRORS.BAD_SEQ to "指令序号 seq 非法",
        ERRORS.UNKNOWN_ACTION to "未知翻页动作",
        ERRORS.BAD_ACK to "回执格式错误",
        ERRORS.BAD_FIELD to "消息字段非法",
        ERRORS.TOO_LARGE to "消息超过长度上限",
        REASONS.OK to "已执行",
        REASONS.A11Y_DISABLED to "请在手机开启无障碍服务",
        REASONS.SCREEN_OFF to "手机已锁屏或息屏，请先解锁",
        REASONS.STALE_LAYOUT to "手机方向或布局已变化，请重试",
        REASONS.STALE_CONFIG to "控制配置已更新，请刷新",
        REASONS.RECORDING_ACTIVE to "手机正在录制手势，暂不响应遥控",
        REASONS.DISABLED to "该按键已在手机禁用",
        REASONS.CONFIRM_REQUIRED to "该操作需确认后执行",
        REASONS.PERMISSION_MISSING to "手机缺少所需权限",
        REASONS.APP_UNAVAILABLE to "目标应用不可用或未安装",
        REASONS.BAL_BLOCKED to "系统限制后台启动，请在手机确认",
        REASONS.TORCH_UNAVAILABLE to "手电筒不可用或被相机占用",
        REASONS.NO_PLAYER to "未检测到播放器确认",
        REASONS.API_UNSUPPORTED to "当前系统版本不支持此操作",
        REASONS.BUSY to "当前有操作正在执行，请稍候",
        REASONS.CANCELLED to "操作已取消",
        REASONS.GESTURE_FAILED to "系统拒绝注入手势，请重试",
        REASONS.OUT_OF_BOUNDS to "触控位置超出屏幕范围",
    )

    private val gson: Gson = GsonBuilder().disableHtmlEscaping().create()

    // -----------------------------------------------------------------------
    // 数据类
    // -----------------------------------------------------------------------

    data class CmdMessage(
        val app: String,
        val v: Int,
        val type: String,
        val id: String,
        val seq: Int,
        val action: String,
        val ts: Long?,
    )

    data class AckMessage(
        val app: String,
        val v: Int,
        val type: String,
        val id: String,
        val ok: Boolean,
        val reason: String,
    )

    data class HelloMessage(
        val id: String,
        val client: String,
        val maxV: Int,
        val feats: List<String>,
        val ts: Long?,
    )

    data class CapsSnapshot(
        val pv: Int = VERSION_V2,
        val feats: List<String> = FEATURE_LIST,
        val w: Int,
        val h: Int,
        val rot: Int,
        val lv: Int,
        val cv: Int,
        val a11y: Boolean,
        val screenAllowed: Boolean,
        val rec: Boolean,
        val torch: String = TORCH_STATES.UNKNOWN,
        val activeRunId: String = "",
        val quickCount: Int = 0,
    )

    data class CapsMessage(
        val id: String,
        val pv: Int,
        val feats: List<String>,
        val w: Int,
        val h: Int,
        val rot: Int,
        val lv: Int,
        val cv: Int,
        val a11y: Boolean,
        val screenAllowed: Boolean,
        val rec: Boolean,
        val torch: String,
        val activeRunId: String,
        val quickCount: Int,
        val ts: Long?,
    )

    data class NormPoint(val x: Double, val y: Double)

    data class TouchParams(
        val op: String,
        val lv: Int,
        val x: Double,
        val y: Double,
        val rot: Int? = null,
        val path: List<NormPoint>? = null,
        val dur: Int? = null,
        val hold: Int? = null,
        val scale: Double? = null,
    )

    data class TouchMessage(
        val id: String,
        val seq: Int,
        val op: String,
        val lv: Int,
        val rot: Int?,
        val x: Double,
        val y: Double,
        val path: List<NormPoint>?,
        val dur: Int?,
        val hold: Int?,
        val scale: Double?,
        val ts: Long?,
    )

    data class QListMessage(
        val id: String,
        val group: String,
        val page: Int,
        val size: Int,
        val cv: Int?,
        val ts: Long?,
    )

    data class QuickItemSummary(
        val id: String,
        val name: String,
        val group: String,
        val status: String,
        val confirm: Boolean,
        val running: Boolean,
    )

    data class QPageMessage(
        val id: String,
        val group: String,
        val page: Int,
        val pages: Int,
        val total: Int,
        val cv: Int,
        val items: List<QuickItemSummary>,
        val ts: Long?,
    )

    data class QExecMessage(
        val id: String,
        val seq: Int,
        val actionId: String,
        val cv: Int?,
        val confirmed: Boolean,
        val token: String,
        val runId: String,
        val ts: Long?,
    )

    data class StopMessage(
        val id: String,
        val target: String,
        val runId: String,
        val ts: Long?,
    )

    data class Ack2Message(
        val id: String,
        val state: String,
        val reason: String,
        val runId: String,
        val step: Int?,
        val steps: Int?,
        val token: String,
        val note: String,
        val ts: Long?,
    )

    data class StatusSnapshot(
        val w: Int? = null,
        val h: Int? = null,
        val rot: Int? = null,
        val lv: Int? = null,
        val cv: Int? = null,
        val a11y: Boolean? = null,
        val screenAllowed: Boolean? = null,
        val rec: Boolean? = null,
        val torch: String? = null,
        val activeRunId: String? = null,
        val ring: Boolean? = null,
        val quickCount: Int? = null,
    )

    data class StatusMessage(
        val id: String,
        val status: StatusSnapshot,
        val ts: Long?,
    )

    /** 通用 v1 解析结果（保持原签名兼容）。 */
    sealed class ParseResult {
        data class Success(val msg: Map<String, Any?>) : ParseResult()
        data class Failure(val reason: String) : ParseResult()
    }

    /** v1 + v2 统一信封分流结果。 */
    sealed class EnvelopeResult {
        data class Success(val v: Int, val type: String, val jsonObject: JsonObject) : EnvelopeResult()
        data class Failure(val reason: String) : EnvelopeResult()
    }

    data class CmdCheck(val ok: Boolean, val reason: String? = null, val cmd: CmdMessage? = null)
    data class AckCheck(val ok: Boolean, val reason: String? = null, val ack: AckMessage? = null)
    data class Check<T>(val ok: Boolean, val reason: String? = null, val value: T? = null)

    // -----------------------------------------------------------------------
    // 通用工具
    // -----------------------------------------------------------------------

    fun byteLength(str: String?): Int = (str ?: "").toByteArray(Charsets.UTF_8).size

    fun isValidAction(action: String?): Boolean = ACTION_LIST.contains(action)

    fun isValidTouchOp(op: String?): Boolean = TOUCH_OP_LIST.contains(op)

    fun isValidState(state: String?): Boolean = STATE_LIST.contains(state)

    fun isTerminalState(state: String?): Boolean = TERMINAL_STATE_LIST.contains(state)

    fun isValidReason(reason: String?): Boolean = REASON_LIST.contains(reason)

    /** 将 v2 原因码收敛为老手环可识别的 v1 ack 原因码。 */
    fun toV1AckReason(reason: String?): String = when (reason) {
        REASONS.OK, null -> ACK_REASONS.OK
        REASONS.A11Y_DISABLED -> ACK_REASONS.A11Y_DISABLED
        REASONS.SCREEN_OFF -> ACK_REASONS.SCREEN_OFF
        else -> ACK_REASONS.GESTURE_FAILED
    }

    fun makeId(prefix: String = "rm"): String {
        val p = if (prefix.isEmpty()) "rm" else prefix
        val now = System.currentTimeMillis().toString(36)
        val rand = Random.nextInt(0, 0x1000000).toString(36)
        return "$p-$now-$rand"
    }

    fun nextSeq(prev: Int?): Int = ((prev ?: 0).coerceAtLeast(0)) + 1

    // -----------------------------------------------------------------------
    // v1 编解码与校验（保持 100% 兼容）
    // -----------------------------------------------------------------------

    fun encodeCmd(action: String?, seq: Int?, id: String? = null, ts: Long? = null): String? {
        if (!isValidAction(action)) return null
        if (seq == null || seq < 0) return null
        val msgId = if (id.isNullOrEmpty()) makeId() else id
        val msgTs = ts ?: System.currentTimeMillis()
        val json = gson.toJson(
            linkedMapOf(
                "app" to APP_ID,
                "v" to VERSION,
                "type" to TYPES.CMD,
                "id" to msgId,
                "seq" to seq,
                "action" to action,
                "ts" to msgTs,
            ),
        )
        if (byteLength(json) > MAX_CMD_BYTES) return null
        return json
    }

    fun encodeAck(id: String?, ok: Boolean, reason: String?): String? {
        val r = reason ?: ACK_REASONS.OK
        if (!ACK_REASON_LIST.contains(r)) return null
        return gson.toJson(
            linkedMapOf(
                "app" to APP_ID,
                "v" to VERSION,
                "type" to TYPES.ACK,
                "id" to (id ?: ""),
                "ok" to ok,
                "reason" to r,
            ),
        )
    }

    /** 严格解析 v1 消息（保持原行为）。 */
    fun parse(raw: String?): ParseResult {
        val obj = decodeObject(raw) ?: return ParseResult.Failure(ERRORS.BAD_JSON)
        if (obj.string("app") != APP_ID) return ParseResult.Failure(ERRORS.BAD_APP)
        if (obj.strictInt("v") != VERSION) return ParseResult.Failure(ERRORS.VERSION)
        val type = obj.string("type") ?: return ParseResult.Failure(ERRORS.BAD_TYPE)

        val map = LinkedHashMap<String, Any?>()
        map["app"] = APP_ID
        map["v"] = VERSION
        map["type"] = type
        map["id"] = obj.string("id")
        map["seq"] = obj.number("seq")?.toInt()
        map["action"] = obj.string("action")
        map["ts"] = obj.number("ts")?.toLong()
        map["ok"] = obj.boolean("ok")
        map["reason"] = obj.string("reason")
        return ParseResult.Success(map)
    }

    fun parseV2(raw: String?): EnvelopeResult {
        val obj = decodeObject(raw) ?: return EnvelopeResult.Failure(ERRORS.BAD_JSON)
        if (obj.string("app") != APP_ID) return EnvelopeResult.Failure(ERRORS.BAD_APP)
        if (obj.strictInt("v") != VERSION_V2) return EnvelopeResult.Failure(ERRORS.VERSION)
        val type = obj.string("type") ?: return EnvelopeResult.Failure(ERRORS.BAD_TYPE)
        if (!V2_TYPE_LIST.contains(type)) return EnvelopeResult.Failure(ERRORS.BAD_TYPE)
        return EnvelopeResult.Success(VERSION_V2, type, obj)
    }

    fun parseAny(raw: String?): EnvelopeResult {
        val obj = decodeObject(raw) ?: return EnvelopeResult.Failure(ERRORS.BAD_JSON)
        if (obj.string("app") != APP_ID) return EnvelopeResult.Failure(ERRORS.BAD_APP)
        val v = obj.strictInt("v") ?: return EnvelopeResult.Failure(ERRORS.VERSION)
        val type = obj.string("type") ?: return EnvelopeResult.Failure(ERRORS.BAD_TYPE)
        return when (v) {
            VERSION -> if (V1_TYPE_LIST.contains(type)) {
                EnvelopeResult.Success(VERSION, type, obj)
            } else {
                EnvelopeResult.Failure(ERRORS.BAD_TYPE)
            }
            VERSION_V2 -> if (V2_TYPE_LIST.contains(type)) {
                EnvelopeResult.Success(VERSION_V2, type, obj)
            } else {
                EnvelopeResult.Failure(ERRORS.BAD_TYPE)
            }
            else -> EnvelopeResult.Failure(ERRORS.VERSION)
        }
    }

    fun validateCmd(raw: String?): CmdCheck {
        val parsed = parse(raw)
        if (parsed is ParseResult.Failure) return CmdCheck(ok = false, reason = parsed.reason)
        val msg = (parsed as ParseResult.Success).msg
        if (msg["type"] != TYPES.CMD) return CmdCheck(ok = false, reason = ERRORS.BAD_TYPE)
        val id = msg["id"] as? String
        if (id.isNullOrEmpty()) return CmdCheck(ok = false, reason = ERRORS.MISSING_ID)
        val seq = msg["seq"] as? Int ?: return CmdCheck(ok = false, reason = ERRORS.MISSING_SEQ)
        if (seq < 0) return CmdCheck(ok = false, reason = ERRORS.BAD_SEQ)
        val action = msg["action"] as? String
        if (action == null || !isValidAction(action)) {
            return CmdCheck(ok = false, reason = ERRORS.UNKNOWN_ACTION)
        }
        return CmdCheck(
            ok = true,
            cmd = CmdMessage(
                app = APP_ID,
                v = VERSION,
                type = TYPES.CMD,
                id = id,
                seq = seq,
                action = action,
                ts = msg["ts"] as? Long,
            ),
        )
    }

    fun validateAck(raw: String?): AckCheck {
        val parsed = parse(raw)
        if (parsed is ParseResult.Failure) return AckCheck(ok = false, reason = parsed.reason)
        val msg = (parsed as ParseResult.Success).msg
        if (msg["type"] != TYPES.ACK) return AckCheck(ok = false, reason = ERRORS.BAD_TYPE)
        val id = msg["id"] as? String
        if (id.isNullOrEmpty()) return AckCheck(ok = false, reason = ERRORS.MISSING_ID)
        val ok = msg["ok"] as? Boolean ?: return AckCheck(ok = false, reason = ERRORS.BAD_ACK)
        val reason = msg["reason"] as? String
            ?: return AckCheck(ok = false, reason = ERRORS.BAD_ACK)
        if (!ACK_REASON_LIST.contains(reason)) return AckCheck(ok = false, reason = ERRORS.BAD_ACK)
        return AckCheck(
            ok = true,
            ack = AckMessage(APP_ID, VERSION, TYPES.ACK, id, ok, reason),
        )
    }

    // -----------------------------------------------------------------------
    // v2 编解码与校验
    // -----------------------------------------------------------------------

    fun encodeHello(
        id: String? = null,
        client: String = "watch",
        maxV: Int = VERSION_V2,
        feats: List<String> = FEATURE_LIST,
        ts: Long? = null,
    ): String? {
        if (client.isEmpty() || maxV < VERSION_V2) return null
        val payload = linkedMapOf<String, Any?>(
            "app" to APP_ID,
            "v" to VERSION_V2,
            "type" to TYPES.HELLO,
            "id" to (if (id.isNullOrEmpty()) makeId() else id),
            "client" to client,
            "maxV" to maxV,
            "feats" to filterFeatures(feats),
            "ts" to (ts ?: System.currentTimeMillis()),
        )
        return fitsV2(gson.toJson(payload))
    }

    fun validateHello(raw: String?): Check<HelloMessage> {
        val env = checkV2Envelope(raw, TYPES.HELLO) ?: return Check(false, ERRORS.BAD_JSON)
        if (!env.ok) return Check(false, env.reason)
        val obj = env.obj!!
        val client = if (!obj.hasNonNull("client")) {
            "watch"
        } else {
            obj.string("client")?.takeIf { it.isNotEmpty() } ?: return Check(false, ERRORS.BAD_FIELD)
        }
        val maxV = if (!obj.hasNonNull("maxV")) {
            VERSION_V2
        } else {
            obj.strictInt("maxV")?.takeIf { it >= VERSION_V2 } ?: return Check(false, ERRORS.BAD_FIELD)
        }
        val feats = if (!obj.hasNonNull("feats")) {
            emptyList()
        } else {
            obj.readFeatures("feats") ?: return Check(false, ERRORS.BAD_FIELD)
        }
        return Check(
            ok = true,
            value = HelloMessage(env.id!!, client, maxV, feats, obj.number("ts")?.toLong()),
        )
    }

    fun encodeCaps(caps: CapsSnapshot, id: String? = null, ts: Long? = null): String? {
        if (caps.pv < VERSION || caps.w < 0 || caps.h < 0) return null
        if (caps.rot !in 0..3 || caps.lv < 0 || caps.cv < 0 || caps.quickCount < 0) return null
        if (!TORCH_STATE_LIST.contains(caps.torch)) return null
        val payload = linkedMapOf<String, Any?>(
            "app" to APP_ID,
            "v" to VERSION_V2,
            "type" to TYPES.CAPS,
            "id" to (if (id.isNullOrEmpty()) makeId() else id),
            "pv" to caps.pv,
            "feats" to filterFeatures(caps.feats),
            "w" to caps.w,
            "h" to caps.h,
            "rot" to caps.rot,
            "lv" to caps.lv,
            "cv" to caps.cv,
            "a11y" to caps.a11y,
            "screenAllowed" to caps.screenAllowed,
            "rec" to caps.rec,
            "torch" to caps.torch,
            "activeRunId" to caps.activeRunId,
            "quickCount" to caps.quickCount,
            "ts" to (ts ?: System.currentTimeMillis()),
        )
        return fitsV2(gson.toJson(payload))
    }

    fun validateCaps(raw: String?): Check<CapsMessage> {
        val env = checkV2Envelope(raw, TYPES.CAPS) ?: return Check(false, ERRORS.BAD_JSON)
        if (!env.ok) return Check(false, env.reason)
        val obj = env.obj!!
        val pv = obj.strictInt("pv")?.takeIf { it >= VERSION } ?: return Check(false, ERRORS.BAD_FIELD)
        val feats = obj.readFeatures("feats") ?: return Check(false, ERRORS.BAD_FIELD)
        val w = obj.strictNonNegInt("w") ?: return Check(false, ERRORS.BAD_FIELD)
        val h = obj.strictNonNegInt("h") ?: return Check(false, ERRORS.BAD_FIELD)
        val rot = obj.strictInt("rot")?.takeIf { it in 0..3 } ?: return Check(false, ERRORS.BAD_FIELD)
        val lv = obj.strictNonNegInt("lv") ?: return Check(false, ERRORS.BAD_FIELD)
        val cv = obj.strictNonNegInt("cv") ?: return Check(false, ERRORS.BAD_FIELD)
        val a11y = obj.boolean("a11y") ?: return Check(false, ERRORS.BAD_FIELD)
        val screenAllowed = obj.boolean("screenAllowed") ?: return Check(false, ERRORS.BAD_FIELD)
        val rec = obj.boolean("rec") ?: return Check(false, ERRORS.BAD_FIELD)
        val torch = obj.string("torch")?.takeIf { TORCH_STATE_LIST.contains(it) }
            ?: return Check(false, ERRORS.BAD_FIELD)
        val activeRunId = obj.string("activeRunId") ?: return Check(false, ERRORS.BAD_FIELD)
        val quickCount = obj.strictNonNegInt("quickCount") ?: return Check(false, ERRORS.BAD_FIELD)
        return Check(
            ok = true,
            value = CapsMessage(
                id = env.id!!,
                pv = pv,
                feats = feats,
                w = w,
                h = h,
                rot = rot,
                lv = lv,
                cv = cv,
                a11y = a11y,
                screenAllowed = screenAllowed,
                rec = rec,
                torch = torch,
                activeRunId = activeRunId,
                quickCount = quickCount,
                ts = obj.number("ts")?.toLong(),
            ),
        )
    }

    fun encodeTouch(
        params: TouchParams,
        seq: Int?,
        id: String? = null,
        ts: Long? = null,
    ): String? {
        if (seq == null || seq < 0) return null
        if (!isValidTouchOp(params.op) || params.lv < 0) return null
        if (params.rot != null && params.rot !in 0..3) return null
        if (!isUnitCoord(params.x) || !isUnitCoord(params.y)) return null
        val pathEncoded = params.path?.let { pts ->
            if (pts.size < 2 || pts.size > MAX_PATH_POINTS) return null
            pts.map { pt ->
                if (!isUnitCoord(pt.x) || !isUnitCoord(pt.y)) return null
                listOf(roundNorm(pt.x), roundNorm(pt.y))
            }
        }
        if (params.dur != null && params.dur !in 1..MAX_DURATION_MS) return null
        if (params.hold != null && params.hold !in 0..MAX_DURATION_MS) return null
        if (params.scale != null && (!params.scale.isFinite() || params.scale <= 0.0 || params.scale > MAX_PINCH_SCALE)) {
            return null
        }

        val payload = linkedMapOf<String, Any?>(
            "app" to APP_ID,
            "v" to VERSION_V2,
            "type" to TYPES.TOUCH,
            "id" to (if (id.isNullOrEmpty()) makeId() else id),
            "seq" to seq,
            "op" to params.op,
            "lv" to params.lv,
        )
        if (params.rot != null) payload["rot"] = params.rot
        payload["x"] = roundNorm(params.x)
        payload["y"] = roundNorm(params.y)
        if (pathEncoded != null) payload["path"] = pathEncoded
        if (params.dur != null) payload["dur"] = params.dur
        if (params.hold != null) payload["hold"] = params.hold
        if (params.scale != null) payload["scale"] = (params.scale * 1000.0).roundToLong() / 1000.0
        payload["ts"] = ts ?: System.currentTimeMillis()
        return fitsV2(gson.toJson(payload))
    }

    fun validateTouch(raw: String?): Check<TouchMessage> {
        val env = checkV2Envelope(raw, TYPES.TOUCH) ?: return Check(false, ERRORS.BAD_JSON)
        if (!env.ok) return Check(false, env.reason)
        val obj = env.obj!!
        if (!obj.hasNonNull("seq") || obj.number("seq") == null) {
            return Check(false, ERRORS.MISSING_SEQ)
        }
        val seq = obj.strictNonNegInt("seq") ?: return Check(false, ERRORS.BAD_SEQ)
        val op = obj.string("op")?.takeIf { isValidTouchOp(it) }
            ?: return Check(false, ERRORS.UNKNOWN_ACTION)
        val lv = obj.strictNonNegInt("lv") ?: return Check(false, ERRORS.BAD_FIELD)
        val rot = if (!obj.hasNonNull("rot")) {
            null
        } else {
            obj.strictInt("rot")?.takeIf { it in 0..3 } ?: return Check(false, ERRORS.BAD_FIELD)
        }
        val x = obj.finiteDouble("x") ?: return Check(false, REASONS.OUT_OF_BOUNDS)
        val y = obj.finiteDouble("y") ?: return Check(false, REASONS.OUT_OF_BOUNDS)
        if (!isUnitCoord(x) || !isUnitCoord(y)) return Check(false, REASONS.OUT_OF_BOUNDS)

        val path = if (!obj.hasNonNull("path")) {
            null
        } else {
            val el = obj.get("path")
            if (el == null || !el.isJsonArray) return Check(false, ERRORS.BAD_FIELD)
            val arr = el.asJsonArray
            if (arr.size() < 2 || arr.size() > MAX_PATH_POINTS) return Check(false, ERRORS.BAD_FIELD)
            val out = ArrayList<NormPoint>(arr.size())
            for (i in 0 until arr.size()) {
                val pEl = arr[i]
                if (!pEl.isJsonArray) return Check(false, ERRORS.BAD_FIELD)
                val pArr = pEl.asJsonArray
                if (pArr.size() != 2) return Check(false, ERRORS.BAD_FIELD)
                val px = pArr[0].finiteDouble() ?: return Check(false, REASONS.OUT_OF_BOUNDS)
                val py = pArr[1].finiteDouble() ?: return Check(false, REASONS.OUT_OF_BOUNDS)
                if (!isUnitCoord(px) || !isUnitCoord(py)) return Check(false, REASONS.OUT_OF_BOUNDS)
                out.add(NormPoint(px, py))
            }
            out
        }

        val dur = if (!obj.hasNonNull("dur")) {
            null
        } else {
            obj.strictInt("dur")?.takeIf { it in 1..MAX_DURATION_MS }
                ?: return Check(false, ERRORS.BAD_FIELD)
        }
        val hold = if (!obj.hasNonNull("hold")) {
            null
        } else {
            obj.strictInt("hold")?.takeIf { it in 0..MAX_DURATION_MS }
                ?: return Check(false, ERRORS.BAD_FIELD)
        }
        val scale = if (!obj.hasNonNull("scale")) {
            null
        } else {
            obj.finiteDouble("scale")?.takeIf { it > 0.0 && it <= MAX_PINCH_SCALE }
                ?: return Check(false, ERRORS.BAD_FIELD)
        }

        return Check(
            ok = true,
            value = TouchMessage(
                id = env.id!!,
                seq = seq,
                op = op,
                lv = lv,
                rot = rot,
                x = x,
                y = y,
                path = path,
                dur = dur,
                hold = hold,
                scale = scale,
                ts = obj.number("ts")?.toLong(),
            ),
        )
    }

    fun encodeQList(
        group: String = QUICK_GROUPS.ALL,
        page: Int = 1,
        size: Int = QUICK_PAGE_SIZE,
        cv: Int? = null,
        id: String? = null,
        ts: Long? = null,
    ): String? {
        if (!QUICK_GROUP_LIST.contains(group)) return null
        if (page < 1 || size !in 1..QUICK_PAGE_SIZE) return null
        if (cv != null && cv < 0) return null
        val payload = linkedMapOf<String, Any?>(
            "app" to APP_ID,
            "v" to VERSION_V2,
            "type" to TYPES.QLIST,
            "id" to (if (id.isNullOrEmpty()) makeId() else id),
            "group" to group,
            "page" to page,
            "size" to size,
        )
        if (cv != null) payload["cv"] = cv
        payload["ts"] = ts ?: System.currentTimeMillis()
        return fitsV2(gson.toJson(payload))
    }

    fun validateQList(raw: String?): Check<QListMessage> {
        val env = checkV2Envelope(raw, TYPES.QLIST) ?: return Check(false, ERRORS.BAD_JSON)
        if (!env.ok) return Check(false, env.reason)
        val obj = env.obj!!
        val group = if (!obj.hasNonNull("group")) {
            QUICK_GROUPS.ALL
        } else {
            obj.string("group")?.takeIf { QUICK_GROUP_LIST.contains(it) }
                ?: return Check(false, ERRORS.BAD_FIELD)
        }
        val page = obj.strictInt("page")?.takeIf { it >= 1 } ?: return Check(false, ERRORS.BAD_FIELD)
        val size = obj.strictInt("size")?.takeIf { it in 1..QUICK_PAGE_SIZE }
            ?: return Check(false, ERRORS.BAD_FIELD)
        val cv = if (!obj.hasNonNull("cv")) {
            null
        } else {
            obj.strictNonNegInt("cv") ?: return Check(false, ERRORS.BAD_FIELD)
        }
        return Check(
            ok = true,
            value = QListMessage(env.id!!, group, page, size, cv, obj.number("ts")?.toLong()),
        )
    }

    /**
     * 编码 v2 qpage 帧（仅白名单 6 字段，严禁带包名或组合轨迹）。
     */
    fun encodeQPage(
        id: String,
        group: String,
        page: Int,
        pages: Int,
        total: Int,
        cv: Int,
        items: List<QuickItemSummary>,
        ts: Long? = null,
    ): String? {
        if (id.isEmpty() || !QUICK_GROUP_LIST.contains(group)) return null
        if (page < 1 || pages < 1 || total < 0 || cv < 0) return null
        if (items.size > QUICK_PAGE_SIZE) return null
        val cleanItems = ArrayList<Map<String, Any>>(items.size)
        for (item in items) {
            if (item.id.isEmpty() || item.name.isEmpty()) return null
            if (!QUICK_ITEM_GROUP_LIST.contains(item.group)) return null
            if (!QUICK_STATUS_LIST.contains(item.status)) return null
            val shortName = if (item.name.length > MAX_SHORT_NAME_LEN) {
                item.name.substring(0, MAX_SHORT_NAME_LEN)
            } else {
                item.name
            }
            cleanItems.add(
                linkedMapOf(
                    "id" to item.id,
                    "name" to shortName,
                    "group" to item.group,
                    "status" to item.status,
                    "confirm" to item.confirm,
                    "running" to item.running,
                ),
            )
        }
        val payload = linkedMapOf<String, Any?>(
            "app" to APP_ID,
            "v" to VERSION_V2,
            "type" to TYPES.QPAGE,
            "id" to id,
            "group" to group,
            "page" to page,
            "pages" to pages,
            "total" to total,
            "cv" to cv,
            "items" to cleanItems,
            "ts" to (ts ?: System.currentTimeMillis()),
        )
        return fitsV2(gson.toJson(payload))
    }

    fun validateQPage(raw: String?): Check<QPageMessage> {
        val env = checkV2Envelope(raw, TYPES.QPAGE) ?: return Check(false, ERRORS.BAD_JSON)
        if (!env.ok) return Check(false, env.reason)
        val obj = env.obj!!
        val group = obj.string("group")?.takeIf { QUICK_GROUP_LIST.contains(it) }
            ?: return Check(false, ERRORS.BAD_FIELD)
        val page = obj.strictInt("page")?.takeIf { it >= 1 } ?: return Check(false, ERRORS.BAD_FIELD)
        val pages = obj.strictInt("pages")?.takeIf { it >= 1 } ?: return Check(false, ERRORS.BAD_FIELD)
        val total = obj.strictNonNegInt("total") ?: return Check(false, ERRORS.BAD_FIELD)
        val cv = obj.strictNonNegInt("cv") ?: return Check(false, ERRORS.BAD_FIELD)
        val arr = obj.get("items")?.takeIf { it.isJsonArray }?.asJsonArray
            ?: return Check(false, ERRORS.BAD_FIELD)
        if (arr.size() > QUICK_PAGE_SIZE) return Check(false, ERRORS.BAD_FIELD)

        val items = ArrayList<QuickItemSummary>(arr.size())
        for (i in 0 until arr.size()) {
            val itEl = arr[i]
            if (!itEl.isJsonObject) return Check(false, ERRORS.BAD_FIELD)
            val itObj = itEl.asJsonObject
            for (forbidden in FORBIDDEN_QUICK_KEYS) {
                if (itObj.has(forbidden)) return Check(false, ERRORS.BAD_FIELD)
            }
            val itemId = itObj.string("id")?.takeIf { it.isNotEmpty() }
                ?: return Check(false, ERRORS.BAD_FIELD)
            val name = itObj.string("name")?.takeIf { it.isNotEmpty() && it.length <= MAX_SHORT_NAME_LEN }
                ?: return Check(false, ERRORS.BAD_FIELD)
            val itemGroup = itObj.string("group")?.takeIf { QUICK_ITEM_GROUP_LIST.contains(it) }
                ?: return Check(false, ERRORS.BAD_FIELD)
            val status = itObj.string("status")?.takeIf { QUICK_STATUS_LIST.contains(it) }
                ?: return Check(false, ERRORS.BAD_FIELD)
            val confirm = itObj.boolean("confirm") ?: return Check(false, ERRORS.BAD_FIELD)
            val running = itObj.boolean("running") ?: return Check(false, ERRORS.BAD_FIELD)
            items.add(QuickItemSummary(itemId, name, itemGroup, status, confirm, running))
        }
        return Check(
            ok = true,
            value = QPageMessage(env.id!!, group, page, pages, total, cv, items, obj.number("ts")?.toLong()),
        )
    }

    fun encodeQExec(
        actionId: String?,
        seq: Int?,
        cv: Int? = null,
        confirmed: Boolean = false,
        token: String? = null,
        runId: String? = null,
        id: String? = null,
        ts: Long? = null,
    ): String? {
        if (actionId.isNullOrEmpty() || seq == null || seq < 0) return null
        if (cv != null && cv < 0) return null
        val payload = linkedMapOf<String, Any?>(
            "app" to APP_ID,
            "v" to VERSION_V2,
            "type" to TYPES.QEXEC,
            "id" to (if (id.isNullOrEmpty()) makeId() else id),
            "seq" to seq,
            "actionId" to actionId,
        )
        if (cv != null) payload["cv"] = cv
        if (confirmed) payload["confirmed"] = true
        if (!token.isNullOrEmpty()) payload["token"] = token
        if (!runId.isNullOrEmpty()) payload["runId"] = runId
        payload["ts"] = ts ?: System.currentTimeMillis()
        return fitsV2(gson.toJson(payload))
    }

    fun validateQExec(raw: String?): Check<QExecMessage> {
        val env = checkV2Envelope(raw, TYPES.QEXEC) ?: return Check(false, ERRORS.BAD_JSON)
        if (!env.ok) return Check(false, env.reason)
        val obj = env.obj!!
        if (!obj.hasNonNull("seq") || obj.number("seq") == null) {
            return Check(false, ERRORS.MISSING_SEQ)
        }
        val seq = obj.strictNonNegInt("seq") ?: return Check(false, ERRORS.BAD_SEQ)
        val actionId = obj.string("actionId")?.takeIf { it.isNotEmpty() }
            ?: return Check(false, ERRORS.BAD_FIELD)
        val cv = if (!obj.hasNonNull("cv")) {
            null
        } else {
            obj.strictNonNegInt("cv") ?: return Check(false, ERRORS.BAD_FIELD)
        }
        val confirmed = if (!obj.hasNonNull("confirmed")) {
            false
        } else {
            obj.boolean("confirmed") ?: return Check(false, ERRORS.BAD_FIELD)
        }
        val token = if (!obj.hasNonNull("token")) {
            ""
        } else {
            obj.string("token") ?: return Check(false, ERRORS.BAD_FIELD)
        }
        val runId = if (!obj.hasNonNull("runId")) {
            ""
        } else {
            obj.string("runId") ?: return Check(false, ERRORS.BAD_FIELD)
        }
        return Check(
            ok = true,
            value = QExecMessage(env.id!!, seq, actionId, cv, confirmed, token, runId, obj.number("ts")?.toLong()),
        )
    }

    fun encodeStop(
        target: String = STOP_TARGETS.ALL,
        runId: String? = null,
        id: String? = null,
        ts: Long? = null,
    ): String? {
        if (!STOP_TARGET_LIST.contains(target)) return null
        val payload = linkedMapOf<String, Any?>(
            "app" to APP_ID,
            "v" to VERSION_V2,
            "type" to TYPES.STOP,
            "id" to (if (id.isNullOrEmpty()) makeId() else id),
            "target" to target,
        )
        if (!runId.isNullOrEmpty()) payload["runId"] = runId
        payload["ts"] = ts ?: System.currentTimeMillis()
        return fitsV2(gson.toJson(payload))
    }

    fun validateStop(raw: String?): Check<StopMessage> {
        val env = checkV2Envelope(raw, TYPES.STOP) ?: return Check(false, ERRORS.BAD_JSON)
        if (!env.ok) return Check(false, env.reason)
        val obj = env.obj!!
        val target = if (!obj.hasNonNull("target")) {
            STOP_TARGETS.ALL
        } else {
            obj.string("target")?.takeIf { STOP_TARGET_LIST.contains(it) }
                ?: return Check(false, ERRORS.BAD_FIELD)
        }
        val runId = if (!obj.hasNonNull("runId")) {
            ""
        } else {
            obj.string("runId") ?: return Check(false, ERRORS.BAD_FIELD)
        }
        return Check(
            ok = true,
            value = StopMessage(env.id!!, target, runId, obj.number("ts")?.toLong()),
        )
    }

    fun encodeAck2(
        id: String?,
        state: String?,
        reason: String?,
        runId: String? = null,
        step: Int? = null,
        steps: Int? = null,
        token: String? = null,
        note: String? = null,
        ts: Long? = null,
    ): String? {
        if (id.isNullOrEmpty() || !isValidState(state)) return null
        val r = reason ?: REASONS.OK
        if (!isValidReason(r)) return null
        if (step != null && step < 0) return null
        if (steps != null && steps < 0) return null
        val payload = linkedMapOf<String, Any?>(
            "app" to APP_ID,
            "v" to VERSION_V2,
            "type" to TYPES.ACK2,
            "id" to id,
            "state" to state,
            "reason" to r,
        )
        if (!runId.isNullOrEmpty()) payload["runId"] = runId
        if (step != null) payload["step"] = step
        if (steps != null) payload["steps"] = steps
        if (!token.isNullOrEmpty()) payload["token"] = token
        if (!note.isNullOrEmpty()) {
            payload["note"] = if (note.length > MAX_NOTE_LEN) note.substring(0, MAX_NOTE_LEN) else note
        }
        payload["ts"] = ts ?: System.currentTimeMillis()
        return fitsV2(gson.toJson(payload))
    }

    fun validateAck2(raw: String?): Check<Ack2Message> {
        val env = checkV2Envelope(raw, TYPES.ACK2) ?: return Check(false, ERRORS.BAD_JSON)
        if (!env.ok) return Check(false, env.reason)
        val obj = env.obj!!
        val state = obj.string("state")?.takeIf { isValidState(it) }
            ?: return Check(false, ERRORS.BAD_ACK)
        val reason = obj.string("reason")?.takeIf { isValidReason(it) }
            ?: return Check(false, ERRORS.BAD_ACK)
        val runId = if (!obj.hasNonNull("runId")) {
            ""
        } else {
            obj.string("runId") ?: return Check(false, ERRORS.BAD_ACK)
        }
        val step = if (!obj.hasNonNull("step")) {
            null
        } else {
            obj.strictNonNegInt("step") ?: return Check(false, ERRORS.BAD_ACK)
        }
        val steps = if (!obj.hasNonNull("steps")) {
            null
        } else {
            obj.strictNonNegInt("steps") ?: return Check(false, ERRORS.BAD_ACK)
        }
        val token = if (!obj.hasNonNull("token")) {
            ""
        } else {
            obj.string("token") ?: return Check(false, ERRORS.BAD_ACK)
        }
        val note = if (!obj.hasNonNull("note")) {
            ""
        } else {
            obj.string("note") ?: return Check(false, ERRORS.BAD_ACK)
        }
        return Check(
            ok = true,
            value = Ack2Message(
                id = env.id!!,
                state = state,
                reason = reason,
                runId = runId,
                step = step,
                steps = steps,
                token = token,
                note = note,
                ts = obj.number("ts")?.toLong(),
            ),
        )
    }

    fun encodeStatus(status: StatusSnapshot, id: String? = null, ts: Long? = null): String? {
        val payload = linkedMapOf<String, Any?>(
            "app" to APP_ID,
            "v" to VERSION_V2,
            "type" to TYPES.STATUS,
            "id" to (if (id.isNullOrEmpty()) makeId("st") else id),
        )
        status.w?.let {
            if (it < 0) return null
            payload["w"] = it
        }
        status.h?.let {
            if (it < 0) return null
            payload["h"] = it
        }
        status.rot?.let {
            if (it !in 0..3) return null
            payload["rot"] = it
        }
        status.lv?.let {
            if (it < 0) return null
            payload["lv"] = it
        }
        status.cv?.let {
            if (it < 0) return null
            payload["cv"] = it
        }
        status.a11y?.let { payload["a11y"] = it }
        status.screenAllowed?.let { payload["screenAllowed"] = it }
        status.rec?.let { payload["rec"] = it }
        status.torch?.let {
            if (!TORCH_STATE_LIST.contains(it)) return null
            payload["torch"] = it
        }
        status.activeRunId?.let { payload["activeRunId"] = it }
        status.ring?.let { payload["ring"] = it }
        status.quickCount?.let {
            if (it < 0) return null
            payload["quickCount"] = it
        }
        payload["ts"] = ts ?: System.currentTimeMillis()
        return fitsV2(gson.toJson(payload))
    }

    fun validateStatus(raw: String?): Check<StatusMessage> {
        val env = checkV2Envelope(raw, TYPES.STATUS) ?: return Check(false, ERRORS.BAD_JSON)
        if (!env.ok) return Check(false, env.reason)
        val obj = env.obj!!
        val w = obj.optNonNegInt("w") ?: if (obj.hasNonNull("w")) return Check(false, ERRORS.BAD_FIELD) else null
        val h = obj.optNonNegInt("h") ?: if (obj.hasNonNull("h")) return Check(false, ERRORS.BAD_FIELD) else null
        val rot = if (obj.hasNonNull("rot")) {
            obj.strictInt("rot")?.takeIf { it in 0..3 } ?: return Check(false, ERRORS.BAD_FIELD)
        } else {
            null
        }
        val lv = obj.optNonNegInt("lv") ?: if (obj.hasNonNull("lv")) return Check(false, ERRORS.BAD_FIELD) else null
        val cv = obj.optNonNegInt("cv") ?: if (obj.hasNonNull("cv")) return Check(false, ERRORS.BAD_FIELD) else null
        val a11y = if (obj.hasNonNull("a11y")) obj.boolean("a11y") ?: return Check(false, ERRORS.BAD_FIELD) else null
        val screenAllowed = if (obj.hasNonNull("screenAllowed")) {
            obj.boolean("screenAllowed") ?: return Check(false, ERRORS.BAD_FIELD)
        } else {
            null
        }
        val rec = if (obj.hasNonNull("rec")) obj.boolean("rec") ?: return Check(false, ERRORS.BAD_FIELD) else null
        val torch = if (obj.hasNonNull("torch")) {
            obj.string("torch")?.takeIf { TORCH_STATE_LIST.contains(it) }
                ?: return Check(false, ERRORS.BAD_FIELD)
        } else {
            null
        }
        val activeRunId = if (obj.hasNonNull("activeRunId")) {
            obj.string("activeRunId") ?: return Check(false, ERRORS.BAD_FIELD)
        } else {
            null
        }
        val ring = if (obj.hasNonNull("ring")) obj.boolean("ring") ?: return Check(false, ERRORS.BAD_FIELD) else null
        val quickCount = obj.optNonNegInt("quickCount")
            ?: if (obj.hasNonNull("quickCount")) return Check(false, ERRORS.BAD_FIELD) else null
        return Check(
            ok = true,
            value = StatusMessage(
                id = env.id!!,
                status = StatusSnapshot(w, h, rot, lv, cv, a11y, screenAllowed, rec, torch, activeRunId, ring, quickCount),
                ts = obj.number("ts")?.toLong(),
            ),
        )
    }

    // -----------------------------------------------------------------------
    // 内部帮助方法
    // -----------------------------------------------------------------------

    private data class V2Env(val ok: Boolean, val reason: String? = null, val id: String? = null, val obj: JsonObject? = null)

    private fun checkV2Envelope(raw: String?, expectedType: String): V2Env? {
        val obj = decodeObject(raw) ?: return null
        if (obj.string("app") != APP_ID) return V2Env(false, ERRORS.BAD_APP)
        if (obj.strictInt("v") != VERSION_V2) return V2Env(false, ERRORS.VERSION)
        if (obj.string("type") != expectedType) return V2Env(false, ERRORS.BAD_TYPE)
        val id = obj.string("id")?.takeIf { it.isNotEmpty() } ?: return V2Env(false, ERRORS.MISSING_ID)
        return V2Env(true, id = id, obj = obj)
    }

    private fun decodeObject(raw: String?): JsonObject? {
        if (raw == null) return null
        return try {
            val element = JsonParser.parseString(raw)
            if (element.isJsonObject) element.asJsonObject else null
        } catch (_: JsonSyntaxException) {
            null
        } catch (_: IllegalStateException) {
            null
        }
    }

    private fun filterFeatures(list: List<String>): List<String> {
        val out = ArrayList<String>(list.size)
        for (f in list) {
            if (FEATURE_LIST.contains(f) && !out.contains(f)) out.add(f)
        }
        return out
    }

    private fun isUnitCoord(v: Double): Boolean = v.isFinite() && v in 0.0..1.0

    private fun roundNorm(v: Double): Double = floor(v * 100000.0 + 0.5) / 100000.0

    private fun fitsV2(json: String): String? = if (byteLength(json) <= MAX_V2_BYTES) json else null
}

private fun JsonObject.hasNonNull(key: String): Boolean = has(key) && !get(key).isJsonNull

private fun JsonObject.string(key: String): String? {
    val element = get(key) ?: return null
    if (!element.isJsonPrimitive) return null
    val primitive = element.asJsonPrimitive
    return if (primitive.isString) primitive.asString else null
}

private fun JsonObject.number(key: String): Number? {
    val element = get(key) ?: return null
    if (!element.isJsonPrimitive) return null
    val primitive = element.asJsonPrimitive
    return if (primitive.isNumber) primitive.asNumber else null
}

private fun JsonObject.boolean(key: String): Boolean? {
    val element = get(key) ?: return null
    if (!element.isJsonPrimitive) return null
    val primitive = element.asJsonPrimitive
    return if (primitive.isBoolean) primitive.asBoolean else null
}

private fun JsonElement.finiteDouble(): Double? {
    if (!isJsonPrimitive || !asJsonPrimitive.isNumber) return null
    val d = asJsonPrimitive.asDouble
    return if (d.isFinite()) d else null
}

private fun JsonObject.finiteDouble(key: String): Double? = get(key)?.finiteDouble()

private fun JsonObject.strictInt(key: String): Int? {
    val d = finiteDouble(key) ?: return null
    val rounded = floor(d)
    if (abs(d - rounded) != 0.0) return null
    if (d < Int.MIN_VALUE.toDouble() || d > Int.MAX_VALUE.toDouble()) return null
    return rounded.toInt()
}

private fun JsonObject.strictNonNegInt(key: String): Int? = strictInt(key)?.takeIf { it >= 0 }

private fun JsonObject.optNonNegInt(key: String): Int? =
    if (!hasNonNull(key)) null else strictNonNegInt(key)

private fun JsonObject.readFeatures(key: String): List<String>? {
    val el = get(key) ?: return null
    if (!el.isJsonArray) return null
    val arr: JsonArray = el.asJsonArray
    val out = ArrayList<String>(arr.size())
    for (i in 0 until arr.size()) {
        val fEl = arr[i]
        if (!fEl.isJsonPrimitive || !fEl.asJsonPrimitive.isString) return null
        val f = fEl.asString
        if (RemoteProtocol.FEATURE_LIST.contains(f) && !out.contains(f)) out.add(f)
    }
    return out
}
