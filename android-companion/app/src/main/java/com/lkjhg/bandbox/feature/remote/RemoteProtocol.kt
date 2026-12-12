package com.lkjhg.bandbox.feature.remote

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonSyntaxException
import kotlin.random.Random

/**
 * 五键翻页器协议（`bandbox-remote`）的 Kotlin 实现。
 *
 * 真源：`src/utils/remoteProtocol.js`（手环端纯函数模块）。
 * 单包极简，无分片：
 *   手环 → 手机 cmd { app, v, type:'cmd', id, seq, action, ts }  单包 ≤ MAX_CMD_BYTES(120) 字节
 *   手机 → 手环 ack { app, v, type:'ack', id, ok, reason }      轻量回执
 *
 * seq 每次发送 +1；id 时间戳 + 随机后缀，规避 interconnectCore 的 80ms 同文本去重。
 */
object RemoteProtocol {

    const val APP_ID = "bandbox-remote"
    const val VERSION = 1

    /** 目标快应用包名（手表端 BandBox）。 */
    const val TARGET_PKG = "com.lkjhg.bandbox"

    object TYPES {
        const val CMD = "cmd"
        const val ACK = "ack"
    }

    /** 五向动作枚举。 */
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

    /** 回执原因枚举（空串表示成功）。 */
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

    /** cmd 单帧字节上限：极简单包，最小化蓝牙延迟。 */
    const val MAX_CMD_BYTES = 120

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
    }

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
        ACK_REASONS.OK to "已执行",
        ACK_REASONS.A11Y_DISABLED to "请在手机开启无障碍服务",
        ACK_REASONS.SCREEN_OFF to "手机已锁屏或息屏，请先解锁",
        ACK_REASONS.GESTURE_FAILED to "系统拒绝注入手势，请重试",
    )

    private val gson: Gson = GsonBuilder().disableHtmlEscaping().create()

    /** cmd 帧（字段顺序即线格式）。 */
    data class CmdMessage(
        val app: String,
        val v: Int,
        val type: String,
        val id: String,
        val seq: Int,
        val action: String,
        val ts: Long?,
    )

    /** ack 帧。 */
    data class AckMessage(
        val app: String,
        val v: Int,
        val type: String,
        val id: String,
        val ok: Boolean,
        val reason: String,
    )

    /** 通用解析结果。 */
    sealed class ParseResult {
        data class Success(val msg: Map<String, Any?>) : ParseResult()
        data class Failure(val reason: String) : ParseResult()
    }

    /** cmd 校验结果。 */
    data class CmdCheck(
        val ok: Boolean,
        val reason: String? = null,
        val cmd: CmdMessage? = null,
    )

    /** ack 校验结果。 */
    data class AckCheck(
        val ok: Boolean,
        val reason: String? = null,
        val ack: AckMessage? = null,
    )

    /** UTF-8 字节长度。 */
    fun byteLength(str: String?): Int = (str ?: "").toByteArray(Charsets.UTF_8).size

    /** 动作是否合法。 */
    fun isValidAction(action: String?): Boolean = ACTION_LIST.contains(action)

    /** 生成唯一 id：`rm-<base36 时间戳>-<随机后缀>`。 */
    fun makeId(prefix: String = "rm"): String {
        val p = if (prefix.isEmpty()) "rm" else prefix
        val now = System.currentTimeMillis().toString(36)
        val rand = Random.nextInt(0, 0x1000000).toString(36)
        return "$p-$now-$rand"
    }

    /** 递增序号：每次发送 +1。非法/缺失入参按 0 起算；负数收敛到 0。 */
    fun nextSeq(prev: Int?): Int = ((prev ?: 0).coerceAtLeast(0)) + 1

    /**
     * 编码 cmd 帧。action 非法或 seq 为负时返回 null（编码前拦截）；
     * 编码结果超过 MAX_CMD_BYTES 同样返回 null。
     */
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

    /** 编码 ack 帧。reason 不在 ACK_REASONS 内返回 null。 */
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

    /** 解析协议消息（只校验公共信封 app / v / type）。 */
    fun parse(raw: String?): ParseResult {
        if (raw == null) return ParseResult.Failure(ERRORS.BAD_JSON)
        val obj: JsonObject = try {
            val element = JsonParser.parseString(raw)
            if (!element.isJsonObject) return ParseResult.Failure(ERRORS.BAD_JSON)
            element.asJsonObject
        } catch (_: JsonSyntaxException) {
            return ParseResult.Failure(ERRORS.BAD_JSON)
        } catch (_: IllegalStateException) {
            return ParseResult.Failure(ERRORS.BAD_JSON)
        }

        if (obj.string("app") != APP_ID) return ParseResult.Failure(ERRORS.BAD_APP)
        if (obj.number("v")?.toDouble() != VERSION.toDouble()) return ParseResult.Failure(ERRORS.VERSION)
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

    /** 校验 cmd 帧。缺 id / 缺 seq / 非法 action 一律不接受。 */
    fun validateCmd(raw: String?): CmdCheck {
        val parsed = parse(raw)
        if (parsed is ParseResult.Failure) return CmdCheck(ok = false, reason = parsed.reason)
        val msg = (parsed as ParseResult.Success).msg
        if (msg["type"] != TYPES.CMD) return CmdCheck(ok = false, reason = ERRORS.BAD_TYPE)
        val id = msg["id"] as? String
        if (id.isNullOrEmpty()) return CmdCheck(ok = false, reason = ERRORS.MISSING_ID)
        val seq = msg["seq"] as? Int
        if (seq == null) return CmdCheck(ok = false, reason = ERRORS.MISSING_SEQ)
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

    /** 校验 ack 帧。 */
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
}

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
