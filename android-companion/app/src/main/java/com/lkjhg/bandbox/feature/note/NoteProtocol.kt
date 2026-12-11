package com.lkjhg.bandbox.feature.note

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonSyntaxException
import kotlin.random.Random

/**
 * 手机闪传便签协议（`bandbox-note`）的 Kotlin 实现。
 *
 * 真源：`src/utils/noteProtocol.js`（与 `plugin/bandbox-helper/src/noteProtocol.js` 逐字一致）。
 *
 * 单包直发，无分片：
 *   手机→手环 note_push { id, title, body, conflict:'rename'|'overwrite', ts }
 *   手环→手机 note_ack  { id, ok:true, name, overwritten }
 *   手环→手机 note_err  { id, reason }
 *
 * 上限：标题 24 UTF-16 代码单元；正文 1000 UTF-16 代码单元 / 3072 UTF-8 字节。
 */
object NoteProtocol {

    const val APP_ID = "bandbox-note"
    const val VERSION = 1

    /** 目标快应用包名（手表端 BandBox）。 */
    const val TARGET_PKG = "com.lkjhg.bandbox"

    const val MAX_TITLE_LEN = 24
    const val MAX_BODY_CHARS = 1000
    const val MAX_BODY_BYTES = 3072

    object CONFLICT_MODES {
        const val RENAME = "rename"
        const val OVERWRITE = "overwrite"
    }

    object ERRORS {
        const val BAD_JSON = "bad-json"
        const val BAD_APP = "bad-app"
        const val VERSION = "version"
        const val BAD_TYPE = "bad-type"
        const val EMPTY = "empty"
        const val TITLE_TOO_LONG = "title-too-long"
        const val BODY_TOO_LONG = "body-too-long"
        const val BODY_TOO_LARGE = "body-too-large"
        const val WRITE_FAILED = "write-failed"
    }

    /** 错误码 → 中文提示（两端同步）。 */
    val ERROR_TEXT: Map<String, String> = mapOf(
        ERRORS.BAD_JSON to "消息格式错误",
        ERRORS.BAD_APP to "消息来源不匹配",
        ERRORS.VERSION to "协议版本不匹配，请更新插件或手环应用",
        ERRORS.BAD_TYPE to "消息类型不匹配",
        ERRORS.EMPTY to "便签正文不能为空",
        ERRORS.TITLE_TOO_LONG to "标题过长（上限 24 字）",
        ERRORS.BODY_TOO_LONG to "正文过长（上限 1000 字）",
        ERRORS.BODY_TOO_LARGE to "正文体积过大（上限 3072 字节）",
        ERRORS.WRITE_FAILED to "手环保存笔记失败",
    )

    private val gson: Gson = GsonBuilder().disableHtmlEscaping().create()

    /** 一条便签协议消息（字段按协议可选）。 */
    data class NoteMessage(
        val app: String,
        val v: Int,
        val type: String,
        val id: String? = null,
        val title: String? = null,
        val body: String? = null,
        val conflict: String? = null,
        val ts: Long? = null,
        val ok: Boolean? = null,
        val name: String? = null,
        val overwritten: Boolean? = null,
        val reason: String? = null,
    )

    /** 校验结果：失败带 reason；成功带规范化后的 title/body 与计数。 */
    data class NoteValidation(
        val ok: Boolean,
        val reason: String? = null,
        val title: String? = null,
        val body: String? = null,
        val chars: Int? = null,
        val bytes: Int? = null,
        val titleLen: Int? = null,
    )

    sealed class ParseResult {
        data class Success(val msg: NoteMessage) : ParseResult()
        data class Failure(val reason: String) : ParseResult()
    }

    /** 给用户看的回执文案。 */
    data class Reply(val state: String, val text: String)

    /** 标题清洗：`\/:*?"<>|` → 空格，折叠空白，trim。 */
    fun cleanTitleText(s: String?): String =
        (s ?: "")
            .replace(Regex("""[\\/:*?"<>|]"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()

    /** 标题规范化：清洗后截断到 [MAX_TITLE_LEN]（UTF-16 代码单元）。 */
    fun normalizeTitle(s: String?): String = cleanTitleText(s).take(MAX_TITLE_LEN)

    /** 正文规范化：CRLF / CR 统一成 LF。 */
    fun normalizeBody(s: String?): String = (s ?: "").replace(Regex("\r\n?"), "\n")

    /** 冲突策略归一化：只认 overwrite，其余一律 rename。 */
    fun normalizeConflict(conflict: String?): String =
        if (conflict == CONFLICT_MODES.OVERWRITE) CONFLICT_MODES.OVERWRITE else CONFLICT_MODES.RENAME

    /** 标题缺省时从正文首行提取有效标题，仍为空回落「手机便签」。 */
    fun deriveTitle(title: String?, body: String?): String {
        val t = normalizeTitle(title)
        if (t.isNotEmpty()) return t
        val lines = normalizeBody(body).split('\n')
        for (line in lines) {
            val normalized = normalizeTitle(line)
            if (normalized.isNotEmpty()) return normalized
        }
        return "手机便签"
    }

    /** 校验待发便签输入（标题 ≤24 字；正文非空且 ≤1000 字、≤3072 字节）。 */
    fun validateNoteInput(title: String?, body: String?): NoteValidation {
        val rawTitle = cleanTitleText(title)
        if (rawTitle.length > MAX_TITLE_LEN) {
            return NoteValidation(ok = false, reason = ERRORS.TITLE_TOO_LONG, titleLen = rawTitle.length)
        }
        val b = normalizeBody(body)
        if (b.trim().isEmpty()) {
            return NoteValidation(ok = false, reason = ERRORS.EMPTY)
        }
        if (b.length > MAX_BODY_CHARS) {
            return NoteValidation(
                ok = false,
                reason = ERRORS.BODY_TOO_LONG,
                chars = b.length,
                bytes = byteLength(b),
            )
        }
        val bytes = byteLength(b)
        if (bytes > MAX_BODY_BYTES) {
            return NoteValidation(
                ok = false,
                reason = ERRORS.BODY_TOO_LARGE,
                chars = b.length,
                bytes = bytes,
            )
        }
        return NoteValidation(
            ok = true,
            title = rawTitle.ifEmpty { deriveTitle("", b) },
            body = b,
            chars = b.length,
            bytes = bytes,
        )
    }

    /** UTF-8 字节长度（契约 F.2）。 */
    fun byteLength(str: String?): Int = (str ?: "").toByteArray(Charsets.UTF_8).size

    /** 生成唯一 id。 */
    fun makeId(prefix: String = "np"): String {
        val p = if (prefix.isEmpty()) "np" else prefix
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

    /** 解析便签协议消息。只校验 app / v / type；非本协议消息返回 [ERRORS.BAD_APP]。 */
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
            NoteMessage(
                app = APP_ID,
                v = VERSION,
                type = type,
                id = obj.string("id"),
                title = obj.string("title"),
                body = obj.string("body"),
                conflict = obj.string("conflict"),
                ts = obj.number("ts")?.toLong(),
                ok = obj.boolean("ok"),
                name = obj.string("name"),
                overwritten = obj.boolean("overwritten"),
                reason = obj.string("reason"),
            )
        )
    }

    /** 手机→手环：推送一条便签（标题/正文在内部规范化）。 */
    fun notePushMessage(
        title: String?,
        body: String?,
        conflict: String? = null,
        id: String? = null,
        ts: Long? = null,
    ): String = encode(
        "note_push",
        linkedMapOf(
            "id" to (id ?: makeId("np")),
            "title" to normalizeTitle(title),
            "body" to normalizeBody(body),
            "conflict" to normalizeConflict(conflict),
            "ts" to (ts ?: System.currentTimeMillis()),
        ),
    )

    /** 手环→手机：确认回执（name 为手环保存后的文件名）。 */
    fun noteAckMessage(id: String?, name: String?, overwritten: Boolean): String = encode(
        "note_ack",
        linkedMapOf(
            "id" to (id ?: ""),
            "ok" to true,
            "name" to (name ?: ""),
            "overwritten" to overwritten,
        ),
    )

    /** 手环→手机：错误回执。 */
    fun noteErrMessage(id: String?, reason: String?): String = encode(
        "note_err",
        linkedMapOf(
            "id" to (id ?: ""),
            "reason" to (reason ?: ERRORS.WRITE_FAILED),
        ),
    )

    /** 解释手环回执，产出给用户看的中文文案。 */
    fun describeReply(msg: NoteMessage?): Reply {
        if (msg == null) return Reply("unknown", "未收到手环回应")
        return when (msg.type) {
            "note_ack" -> Reply(
                "sent",
                if (msg.overwritten == true) {
                    "已覆盖手表笔记「${msg.name ?: ""}」"
                } else {
                    "已保存到手表笔记本「${msg.name ?: ""}」"
                },
            )
            "note_err" -> Reply(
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
