package com.lkjhg.bandbox.feature.clipboard

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonSyntaxException
import kotlin.random.Random

/**
 * 剪贴板传入协议（`bandbox-clip`）的 Kotlin 实现。
 *
 * 真源：`src/utils/clipProtocol.js`（tools/test-clip-protocol.mjs 读本文件断言两端常量一致）。
 *
 * 单包直发，无分片：
 *   手机→手环 clip_push { id, text, ts }
 *   手环→手机 clip_ack  { id, ok:true }
 *   手环→手机 clip_err  { id, reason:'empty'|'bad-json'|'too-large' }
 *
 * 上限：1000 UTF-16 代码单元 / 3072 UTF-8 字节；历史容量 10 条。
 */
object ClipProtocol {

    const val APP_ID = "bandbox-clip"
    const val VERSION = 1

    /** 目标快应用包名（手表端 BandBox）。 */
    const val TARGET_PKG = "com.lkjhg.bandbox"

    const val MAX_CHARS = 1000
    const val MAX_BYTES = 3072
    const val HISTORY_MAX = 10

    object TYPES {
        const val PUSH = "clip_push"
        const val ACK = "clip_ack"
        const val ERR = "clip_err"
    }

    object REASONS {
        const val EMPTY = "empty"
        const val BAD_JSON = "bad-json"
        const val TOO_LARGE = "too-large"
    }

    /** 解析层内部原因（不写入 clip_err.reason 合法枚举）。 */
    object PARSE_ERRORS {
        const val BAD_JSON = "bad-json"
        const val BAD_APP = "bad-app"
        const val VERSION = "version"
        const val BAD_TYPE = "bad-type"
    }

    /** reason → 中文提示（两端同步）。 */
    val REASON_TEXT: Map<String, String> = mapOf(
        REASONS.EMPTY to "剪贴板内容为空",
        REASONS.BAD_JSON to "消息格式错误",
        REASONS.TOO_LARGE to "剪贴板内容过大",
    )

    private val gson: Gson = GsonBuilder().disableHtmlEscaping().create()

    /** 一帧剪贴板协议消息（字段按协议可选）。 */
    data class ClipMessage(
        val app: String,
        val v: Int,
        val type: String,
        val id: String? = null,
        val text: String? = null,
        val ts: Long? = null,
        val ok: Boolean? = null,
        val reason: String? = null,
    )

    /** 校验结果：失败带 reason；成功带规范化后的 text 与计数。 */
    data class TextValidation(
        val ok: Boolean,
        val reason: String? = null,
        val text: String? = null,
        val chars: Int? = null,
        val bytes: Int? = null,
    )

    sealed class ParseResult {
        data class Success(val msg: ClipMessage) : ParseResult()
        data class Failure(val reason: String) : ParseResult()
    }

    /** 推送帧校验结果。 */
    data class PushValidation(
        val ok: Boolean,
        val reason: String? = null,
        val id: String? = null,
        val text: String? = null,
        val ts: Long? = null,
        val chars: Int? = null,
        val bytes: Int? = null,
    )

    /** 换行统一：CRLF / CR → LF。 */
    fun normalizeText(s: String?): String = (s ?: "").replace(Regex("\r\n?"), "\n")

    /**
     * 校验待收剪贴板文本：先 empty（trim 后为空），再按字符数、UTF-8 字节判 too-large。
     */
    fun validateText(raw: String?): TextValidation {
        val t = normalizeText(raw)
        if (t.trim().isEmpty()) {
            return TextValidation(ok = false, reason = REASONS.EMPTY, chars = t.length, bytes = byteLength(t))
        }
        val bytes = byteLength(t)
        if (t.length > MAX_CHARS) {
            return TextValidation(ok = false, reason = REASONS.TOO_LARGE, chars = t.length, bytes = bytes)
        }
        if (bytes > MAX_BYTES) {
            return TextValidation(ok = false, reason = REASONS.TOO_LARGE, chars = t.length, bytes = bytes)
        }
        return TextValidation(ok = true, text = t, chars = t.length, bytes = bytes)
    }

    /** UTF-8 字节长度（契约 F.2）。 */
    fun byteLength(str: String?): Int = (str ?: "").toByteArray(Charsets.UTF_8).size

    /** 生成唯一 id（默认前缀 cl）。 */
    fun makeId(prefix: String = "cl"): String {
        val p = if (prefix.isEmpty()) "cl" else prefix
        val now = System.currentTimeMillis().toString(36)
        val rand = Random.nextInt(0, 0x1000000).toString(36)
        return "$p-$now-$rand"
    }

    /** 构造消息对象：公共字段 app/v/type 在前，随后按 payload 插入顺序展开。 */
    fun message(type: String, payload: Map<String, Any?>): MutableMap<String, Any?> {
        val msg = LinkedHashMap<String, Any?>()
        msg["app"] = APP_ID
        msg["v"] = VERSION
        msg["type"] = type
        for ((key, value) in payload) {
            if (value != null) msg[key] = value
        }
        return msg
    }

    /** 序列化消息。 */
    fun encode(type: String, payload: Map<String, Any?>): String =
        gson.toJson(message(type, payload))

    /** 解析剪贴板协议消息。只校验 app / v / type；非本协议消息返回 [PARSE_ERRORS.BAD_APP]。 */
    fun parse(raw: String?): ParseResult {
        if (raw == null) return ParseResult.Failure(PARSE_ERRORS.BAD_JSON)
        val obj: JsonObject = try {
            val element = JsonParser.parseString(raw)
            if (!element.isJsonObject) return ParseResult.Failure(PARSE_ERRORS.BAD_JSON)
            element.asJsonObject
        } catch (_: JsonSyntaxException) {
            return ParseResult.Failure(PARSE_ERRORS.BAD_JSON)
        } catch (_: IllegalStateException) {
            return ParseResult.Failure(PARSE_ERRORS.BAD_JSON)
        }

        if (obj.string("app") != APP_ID) return ParseResult.Failure(PARSE_ERRORS.BAD_APP)
        if (obj.number("v")?.toDouble() != VERSION.toDouble()) return ParseResult.Failure(PARSE_ERRORS.VERSION)
        val type = obj.string("type") ?: return ParseResult.Failure(PARSE_ERRORS.BAD_TYPE)

        return ParseResult.Success(
            ClipMessage(
                app = APP_ID,
                v = VERSION,
                type = type,
                id = obj.string("id"),
                text = obj.string("text"),
                ts = obj.number("ts")?.toLong(),
                ok = obj.boolean("ok"),
                reason = obj.string("reason"),
            )
        )
    }

    /** 校验手机→手环的推送帧：parse 通过后要求 clip_push + 非空 id + 文本合法。 */
    fun validatePush(raw: String?): PushValidation {
        val parsed = parse(raw)
        if (parsed is ParseResult.Failure) {
            return PushValidation(ok = false, reason = REASONS.BAD_JSON)
        }
        val m = (parsed as ParseResult.Success).msg
        if (m.type != TYPES.PUSH) return PushValidation(ok = false, reason = REASONS.BAD_JSON)
        val id = m.id
        if (id.isNullOrEmpty()) return PushValidation(ok = false, reason = REASONS.BAD_JSON)
        val checked = validateText(m.text)
        if (!checked.ok) {
            return PushValidation(
                ok = false,
                reason = checked.reason,
                id = id,
                chars = checked.chars,
                bytes = checked.bytes,
            )
        }
        return PushValidation(
            ok = true,
            id = id,
            text = checked.text,
            ts = m.ts ?: System.currentTimeMillis(),
            chars = checked.chars,
            bytes = checked.bytes,
        )
    }

    /** 手机→手环：推送一帧剪贴板（text 先做换行归一）。 */
    fun clipPushMessage(text: String?, ts: Long? = null, id: String? = null): String = encode(
        TYPES.PUSH,
        linkedMapOf(
            "id" to (id ?: makeId("cl")),
            "text" to normalizeText(text),
            "ts" to (ts ?: System.currentTimeMillis()),
        ),
    )

    /** 手环→手机：确认回执。 */
    fun ackMessage(id: String?): String = encode(
        TYPES.ACK,
        linkedMapOf(
            "id" to (id ?: ""),
            "ok" to true,
        ),
    )

    /** 手环→手机：错误回执（reason 限定 empty / bad-json / too-large）。 */
    fun errMessage(id: String?, reason: String?): String = encode(
        TYPES.ERR,
        linkedMapOf(
            "id" to (id ?: ""),
            "reason" to knownReason(reason),
        ),
    )

    /** 历史裁剪：保留最近 [HISTORY_MAX] 条（新记录在前）。 */
    fun <T> trimHistory(list: List<T>?): List<T> = (list ?: emptyList()).take(HISTORY_MAX)

    private fun knownReason(reason: String?): String =
        when (reason) {
            REASONS.EMPTY, REASONS.BAD_JSON, REASONS.TOO_LARGE -> reason
            else -> REASONS.BAD_JSON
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
