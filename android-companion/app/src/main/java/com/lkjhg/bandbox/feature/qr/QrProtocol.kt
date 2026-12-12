package com.lkjhg.bandbox.feature.qr

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonSyntaxException
import kotlin.random.Random

/**
 * 二维码文本导入协议（`bandbox-qr`）的 Kotlin 实现。
 *
 * 真源：`src/utils/qrProtocol.js`、`plugin/bandbox-helper/src/qrProtocol.js`、
 * `plugin/bandbox-helper/src/qrImport.js`（两端协议文件逐字一致）。
 *
 * 单包直发，无分片：
 *   手机→手环 qr_import { id, text, ts }
 *   手环→手机 qr_ack    { id, ok:true, duplicate }
 *   手环→手机 qr_err    { id, reason }
 *
 * 文本上限 [MAX_TEXT_BYTES] = 512 UTF-8 字节；[clean] 去所有 `\r` / `\n` 后 trim。
 */
object QrProtocol {

    const val APP_ID = "bandbox-qr"
    const val VERSION = 1

    /** 目标快应用包名（手表端 BandBox）。 */
    const val TARGET_PKG = "com.lkjhg.bandbox"

    /** 单条二维码文本的 UTF-8 字节上限。 */
    const val MAX_TEXT_BYTES = 512

    object ERRORS {
        const val BAD_JSON = "bad-json"
        const val BAD_APP = "bad-app"
        const val VERSION = "version"
        const val BAD_TYPE = "bad-type"
        const val EMPTY = "empty"
        const val TOO_LARGE = "too-large"
        const val WRITE_FAILED = "write-failed"
    }

    /** 错误码 → 中文提示（两端同步）。 */
    val ERROR_TEXT: Map<String, String> = mapOf(
        ERRORS.BAD_JSON to "消息格式错误",
        ERRORS.BAD_APP to "消息来源不匹配",
        ERRORS.VERSION to "协议版本不匹配，请更新插件或手环应用",
        ERRORS.BAD_TYPE to "消息类型不匹配",
        ERRORS.EMPTY to "内容为空",
        ERRORS.TOO_LARGE to "内容过长（上限 512 字节）",
        ERRORS.WRITE_FAILED to "手环保存收藏失败",
    )

    /**
     * 必须 `disableHtmlEscaping()`：否则 `<`、`>`、`&`、`=`、`'` 会被转成 `\u003c` 等，
     * 与 JS `JSON.stringify` 的字节成本错位（契约 F.1）。
     */
    private val gson: Gson = GsonBuilder().disableHtmlEscaping().create()

    /** 一条二维码协议消息（字段按协议可选）。 */
    data class QrMessage(
        val app: String,
        val v: Int,
        val type: String,
        val id: String? = null,
        val text: String? = null,
        val ts: Long? = null,
        val ok: Boolean? = null,
        val duplicate: Boolean? = null,
        val reason: String? = null,
    )

    sealed class ParseResult {
        data class Success(val msg: QrMessage) : ParseResult()
        data class Failure(val reason: String) : ParseResult()
    }

    sealed class CleanResult {
        data class Success(val text: String) : CleanResult()
        data class Failure(val reason: String) : CleanResult()
    }

    /** 给用户看的回执文案。 */
    data class Reply(val state: String, val text: String)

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

    /** 序列化消息（Gson 保持 LinkedHashMap 插入顺序，与 JSON.stringify 对齐）。 */
    fun encode(type: String, payload: Map<String, Any?>): String =
        gson.toJson(message(type, payload))

    /**
     * 解析二维码协议消息。只校验 app / v / type；非本协议消息返回 [ERRORS.BAD_APP]。
     */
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

        return ParseResult.Success(
            QrMessage(
                app = APP_ID,
                v = VERSION,
                type = type,
                id = obj.string("id"),
                text = obj.string("text"),
                ts = obj.number("ts")?.toLong(),
                ok = obj.boolean("ok"),
                duplicate = obj.boolean("duplicate"),
                reason = obj.string("reason"),
            )
        )
    }

    /** UTF-8 字节长度（契约 F.2：与 JS `byteLength` 对齐）。 */
    fun byteLength(str: String?): Int = (str ?: "").toByteArray(Charsets.UTF_8).size

    /** 生成唯一 id（Date.now + 随机；仅用于去重与回执关联，不是密钥材料）。 */
    fun makeId(prefix: String = "qr"): String {
        val p = if (prefix.isEmpty()) "qr" else prefix
        val now = System.currentTimeMillis().toString(36)
        val rand = Random.nextInt(0, 0x1000000).toString(36)
        return "$p-$now-$rand"
    }

    /** 手机→手环：导入一条二维码原文本。 */
    fun qrImportMessage(text: String?, id: String? = null): String = encode(
        "qr_import",
        linkedMapOf(
            "id" to (id ?: makeId("qi")),
            "text" to (text ?: ""),
            "ts" to System.currentTimeMillis(),
        ),
    )

    /** 手环→手机：确认回执（duplicate 表示该文本已在收藏中）。 */
    fun qrAckMessage(id: String?, duplicate: Boolean): String = encode(
        "qr_ack",
        linkedMapOf(
            "id" to (id ?: ""),
            "ok" to true,
            "duplicate" to duplicate,
        ),
    )

    /** 手环→手机：错误回执。 */
    fun qrErrMessage(id: String?, reason: String?): String = encode(
        "qr_err",
        linkedMapOf(
            "id" to (id ?: ""),
            "reason" to (reason ?: ERRORS.WRITE_FAILED),
        ),
    )

    /**
     * 清洗待导入文本：去所有 `\r` / `\n` → trim → 空返回 empty → 超 512 UTF-8 字节返回 too-large。
     */
    fun clean(text: String?): CleanResult {
        val raw = text ?: ""
        val normalized = raw.replace(Regex("[\\r\\n]"), "").trim()
        if (normalized.isEmpty()) return CleanResult.Failure(ERRORS.EMPTY)
        if (byteLength(normalized) > MAX_TEXT_BYTES) return CleanResult.Failure(ERRORS.TOO_LARGE)
        return CleanResult.Success(normalized)
    }

    /** 解释手环回执，产出给用户看的中文文案。 */
    fun describeReply(msg: QrMessage?): Reply {
        if (msg == null) return Reply("unknown", "未收到手环回应")
        return when (msg.type) {
            "qr_ack" -> Reply(
                "sent",
                if (msg.duplicate == true) "手环已收藏过该内容" else "手环已保存，可在「我的收藏」查看",
            )
            "qr_err" -> Reply(
                "failed",
                ERROR_TEXT[msg.reason] ?: ("失败：" + (msg.reason ?: "未知原因")),
            )
            else -> Reply("unknown", "未知回执：" + msg.type)
        }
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
