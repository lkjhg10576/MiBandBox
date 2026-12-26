package com.lkjhg.bandbox.feature.otp

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import kotlin.random.Random

/**
 * 与 `JSON.stringify` 对齐的 JSON 写出器。
 *
 * 为什么不用 Gson 直接 `toJson`：Gson 会把 U+2028 / U+2029 转义成 `\u2028`（6 字节），
 * 而 `JSON.stringify` 原样输出（3 字节 UTF-8），会让 `jsonTextCost` 与分片预算整体错位
 * （契约 F.1 明确点名的坑）。这里只实现 JSON 字符串/对象/数组/原始值的写出，
 * 转义规则与 ECMAScript `JSON.stringify` 一致；解析仍用 Gson。
 */
object OtpJson {

    val gson: Gson = GsonBuilder().disableHtmlEscaping().create()

    /** JSON 字符串字面量（含两端引号），规则同 `JSON.stringify` 的单字符串。 */
    fun escape(s: String): String {
        val sb = StringBuilder(s.length + 2)
        sb.append('"')
        var i = 0
        while (i < s.length) {
            val c = s[i]
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                else -> {
                    val code = c.code
                    when {
                        code < 0x20 -> sb.append("\\u").append(hex4(code))
                        code in 0xD800..0xDBFF -> {
                            // 合法代理对原样输出（UTF-8 4 字节）；孤立代理转义。
                            if (i + 1 < s.length && s[i + 1].code in 0xDC00..0xDFFF) {
                                sb.append(c)
                                sb.append(s[i + 1])
                                i++
                            } else {
                                sb.append("\\u").append(hex4(code))
                            }
                        }
                        code in 0xDC00..0xDFFF -> sb.append("\\u").append(hex4(code))
                        else -> sb.append(c)
                    }
                }
            }
            i++
        }
        sb.append('"')
        return sb.toString()
    }

    private fun hex4(code: Int): String {
        val h = Integer.toHexString(code)
        return if (h.length >= 4) h.substring(h.length - 4) else "0".repeat(4 - h.length) + h
    }

    /** 递归写出 [element]，对象键序保持插入序。 */
    fun toJsonString(element: JsonElement): String {
        val sb = StringBuilder()
        write(element, sb)
        return sb.toString()
    }

    private fun write(element: JsonElement, sb: StringBuilder) {
        when {
            element.isJsonNull -> sb.append("null")
            element.isJsonArray -> {
                val arr = element.asJsonArray
                sb.append('[')
                for (i in 0 until arr.size()) {
                    if (i > 0) sb.append(',')
                    write(arr[i], sb)
                }
                sb.append(']')
            }
            element.isJsonObject -> {
                val obj = element.asJsonObject
                sb.append('{')
                var first = true
                for ((key, value) in obj.entrySet()) {
                    if (!first) sb.append(',')
                    first = false
                    sb.append(escape(key)).append(':')
                    write(value, sb)
                }
                sb.append('}')
            }
            element.isJsonPrimitive -> {
                val p = element.asJsonPrimitive
                when {
                    p.isBoolean -> sb.append(if (p.asBoolean) "true" else "false")
                    p.isNumber -> sb.append(p.asString)
                    else -> sb.append(escape(p.asString))
                }
            }
            else -> sb.append("null")
        }
    }

    /** 把任意协议值转成 [JsonElement]（对象 / 数组 / 原始值 / 账户）。 */
    fun toJsonElement(value: Any?): JsonElement {
        return when (value) {
            null -> JsonNull.INSTANCE
            is JsonElement -> value
            is Account -> value.toJsonObject()
            is Boolean -> JsonPrimitive(value)
            is Number -> JsonPrimitive(value)
            is String -> JsonPrimitive(value)
            is Map<*, *> -> {
                val o = JsonObject()
                for ((k, v) in value) o.add(k?.toString() ?: "null", toJsonElement(v))
                o
            }
            is List<*> -> {
                val a = JsonArray()
                for (v in value) a.add(toJsonElement(v))
                a
            }
            is Array<*> -> {
                val a = JsonArray()
                for (v in value) a.add(toJsonElement(v))
                a
            }
            else -> JsonPrimitive(value.toString())
        }
    }

    /** 一段文本放进 JSON 字符串后所占的字节数（不含两端引号）。 */
    fun jsonTextCost(text: String): Int = escape(text).toByteArray(Charsets.UTF_8).size - 2
}

/**
 * `bandbox-otp` 协议规格副本（对齐 `src/utils/otpProtocol.js` 与插件侧同名文件）。
 *
 * 公共信封只有 `app` / `v` / `type`；chunk 消息没有 `crc`，`ts` 可选。
 * 单帧上限 12 KB，分片外层预留 256 字节。
 */
object OtpProtocol {

    const val APP_ID = "bandbox-otp"
    const val VERSION = 1
    const val TARGET_PKG = "com.lkjhg.bandbox"
    const val CHUNK_LIMIT = 12 * 1024
    const val MAX_SESSION_PARTS = 512
    const val MAX_SESSION_BYTES = 2 * 1024 * 1024
    const val ENVELOPE_RESERVE = 256

    const val OFFSET_MIN = -300
    const val OFFSET_MAX = 300

    const val ERR_BAD_JSON = "bad-json"
    const val ERR_BAD_APP = "bad-app"
    const val ERR_VERSION = "version"
    const val ERR_BAD_TYPE = "bad-type"
    const val ERR_BAD_SECRET = "bad-secret"
    const val ERR_BAD_ACCOUNT = "bad-account"
    const val ERR_BAD_SEQ = "bad-seq"
    const val ERR_WRITE_FAILED = "write-failed"
    const val ERR_NOT_READY = "not-ready"
    const val ERR_TOO_LARGE = "too-large"
    const val ERR_UNSUPPORTED = "unsupported-algorithm"
    const val ERR_UNKNOWN_ID = "unknown-id"

    val ERROR_TEXT: Map<String, String> = mapOf(
        ERR_BAD_JSON to "消息格式错误",
        ERR_BAD_APP to "消息来源不匹配",
        ERR_VERSION to "协议版本不匹配，请更新插件或手环应用",
        ERR_BAD_TYPE to "消息类型不匹配",
        ERR_BAD_SECRET to "密钥无效（需 Base32）",
        ERR_BAD_ACCOUNT to "账户数据无效",
        ERR_BAD_SEQ to "传输中断，请重新发送",
        ERR_WRITE_FAILED to "手环保存账户失败",
        ERR_NOT_READY to "手环未就绪",
        ERR_TOO_LARGE to "单条账户数据过大",
        ERR_UNSUPPORTED to "手环暂不支持该算法",
        ERR_UNKNOWN_ID to "账户不存在",
    )

    // ------------------------------------------------------------------
    // 消息构造与解析
    // ------------------------------------------------------------------

    /** 构造消息对象：公共字段在前，payload 键序在后。 */
    fun message(type: String, payload: Map<String, Any?> = emptyMap()): JsonObject {
        val o = JsonObject()
        o.addProperty("app", APP_ID)
        o.addProperty("v", VERSION)
        o.addProperty("type", type)
        for ((k, v) in payload) o.add(k, OtpJson.toJsonElement(v))
        return o
    }

    /** 序列化消息（字节与 `JSON.stringify` 对齐）。 */
    fun encode(type: String, payload: Map<String, Any?> = emptyMap()): String =
        OtpJson.toJsonString(message(type, payload))

    data class ParseOutcome(
        val ok: Boolean,
        val msg: JsonObject? = null,
        val reason: String? = null,
    )

    /** 解析协议文本；坏 JSON / 错 app / 错版本 / 缺 type 返回对应 reason。 */
    fun parse(raw: String?): ParseOutcome {
        if (raw == null) return ParseOutcome(false, reason = ERR_BAD_JSON)
        val element = try {
            JsonParser.parseString(raw)
        } catch (e: Exception) {
            return ParseOutcome(false, reason = ERR_BAD_JSON)
        }
        return parseObject(if (element.isJsonObject) element.asJsonObject else null)
    }

    /** 解析已结构化的 JSON 对象。 */
    fun parseObject(obj: JsonObject?): ParseOutcome {
        if (obj == null) return ParseOutcome(false, reason = ERR_BAD_JSON)
        // JS `obj.app !== APP_ID`：app 为 null / object / array / 非字符串一律 bad-app，
        // 不能直接 `asString`（JsonNull 抛 UnsupportedOperationException、容器抛 IllegalStateException）。
        val app = obj.get("app")
        if (app == null || !app.isJsonPrimitive || !app.asJsonPrimitive.isString || app.asString != APP_ID) {
            return ParseOutcome(false, reason = ERR_BAD_APP)
        }
        // JS `obj.v !== VERSION`：必须严格等于数字 1。`asInt` 会把 1.9 截断成 1 而误放行，
        // 因此按数值比较（1.0 与 1 同等，字符串 "1" / true / null 均拒）。
        val v = obj.get("v")
        if (v == null || !v.isJsonPrimitive || !v.asJsonPrimitive.isNumber ||
            v.asJsonPrimitive.asDouble != VERSION.toDouble()
        ) {
            return ParseOutcome(false, reason = ERR_VERSION)
        }
        val type = obj.get("type")
        if (type == null || !type.isJsonPrimitive || !type.asJsonPrimitive.isString) {
            return ParseOutcome(false, reason = ERR_BAD_TYPE)
        }
        return ParseOutcome(true, obj)
    }

    // ------------------------------------------------------------------
    // 字节与分片
    // ------------------------------------------------------------------

    fun byteLength(str: String?): Int = Totp.byteLength(str)

    fun jsonTextCost(text: String): Int = OtpJson.jsonTextCost(text)

    fun chunkBudget(): Int = CHUNK_LIMIT - ENVELOPE_RESERVE

    /** 生成唯一消息 id（仅用于去重与回执关联，不是密钥材料）。 */
    fun makeId(prefix: String = "ot"): String {
        val p = prefix.ifEmpty { "ot" }
        val now = System.currentTimeMillis().toString(36)
        val rand = Random.nextInt(0, 1.shl(30)).toString(36)
        return "$p-$now-$rand"
    }

    data class SplitResult<T>(
        val groups: List<List<T>>,
        val tooLarge: List<Int>,
        val total: Int,
    )

    private fun accountCost(a: Account): Int = OtpJson.jsonTextCost(a.stableJson())

    /**
     * 按单个账户条目切分成组（JSON 字节计量，含条目间逗号开销）。
     * 超预算账户进 [SplitResult.tooLarge]，不发。
     */
    fun splitAccountChunks(accounts: List<Account>, limit: Int = 0): SplitResult<Account> {
        val max = if (limit > 0) limit else chunkBudget()
        val groups = mutableListOf<MutableList<Account>>()
        val tooLarge = mutableListOf<Int>()
        var buf = mutableListOf<Account>()
        var cost = 0
        for (i in accounts.indices) {
            val c = accountCost(accounts[i])
            if (c + 1 > max) {
                tooLarge.add(i)
                continue
            }
            if (buf.isNotEmpty() && cost + 1 + c > max) {
                groups.add(buf)
                buf = mutableListOf()
                cost = 0
            }
            if (buf.isNotEmpty()) cost += 1
            cost += c
            buf.add(accounts[i])
        }
        groups.add(buf)
        return SplitResult(groups, tooLarge, groups.size)
    }

    /** 按 id 字符串切分成组（remove_account / sync_delta 的 remove 字段用）。 */
    fun splitIdChunks(ids: List<String>, limit: Int = 0): SplitResult<String> {
        val max = if (limit > 0) limit else chunkBudget()
        val groups = mutableListOf<MutableList<String>>()
        val tooLarge = mutableListOf<Int>()
        var buf = mutableListOf<String>()
        var cost = 0
        for (i in ids.indices) {
            val item = ids[i]
            val c = OtpJson.jsonTextCost(item)
            if (c + 1 > max) {
                tooLarge.add(i)
                continue
            }
            if (buf.isNotEmpty() && cost + 1 + c > max) {
                groups.add(buf)
                buf = mutableListOf()
                cost = 0
            }
            if (buf.isNotEmpty()) cost += 1
            cost += c
            buf.add(item)
        }
        groups.add(buf)
        return SplitResult(groups, tooLarge, groups.size)
    }

    /** 生成 chunk 消息（`data` 为 JSON 数组字符串）。 */
    fun chunkMessage(id: String, seq: Int, total: Int, kind: String, field: String, data: String): String =
        encode(
            "chunk",
            linkedMapOf(
                "id" to id,
                "seq" to seq,
                "total" to total,
                "kind" to kind,
                "field" to field,
                "data" to data,
            ),
        )

    data class SyncPayload(
        val accounts: List<Account> = emptyList(),
        val upsert: List<Account> = emptyList(),
        val remove: List<String> = emptyList(),
    )

    sealed class SyncPlan {
        data class Single(val id: String, val json: String) : SyncPlan()
        data class Chunk(val id: String, val jsons: List<String>, val total: Int) : SyncPlan()
        data class Invalid(val reason: String, val index: Int, val id: String) : SyncPlan()
    }

    private fun accountsArrayJson(list: List<Account>): String {
        val arr = JsonArray()
        for (a in list) arr.add(a.toJsonObject())
        return OtpJson.toJsonString(arr)
    }

    private fun idsArrayJson(list: List<String>): String {
        val arr = JsonArray()
        for (s in list) arr.add(JsonPrimitive(s))
        return OtpJson.toJsonString(arr)
    }

    /** 把一次同步打包成 single / chunk / invalid(too-large) 三种模式。 */
    fun planSync(kind: String, payload: SyncPayload, id: String? = null): SyncPlan {
        val msgId = id ?: makeId("ot")
        if (kind == "sync_delta") {
            val single = encode(
                "sync_delta",
                linkedMapOf(
                    "id" to msgId,
                    "upsert" to payload.upsert,
                    "remove" to payload.remove,
                    "ts" to System.currentTimeMillis(),
                ),
            )
            if (byteLength(single) <= CHUNK_LIMIT) return SyncPlan.Single(msgId, single)
            val spU = splitAccountChunks(payload.upsert)
            if (spU.tooLarge.isNotEmpty()) {
                return SyncPlan.Invalid(ERR_TOO_LARGE, spU.tooLarge[0], msgId)
            }
            val spR = splitIdChunks(payload.remove)
            val jsons = mutableListOf<String>()
            val total = spU.groups.size + spR.groups.size
            var seq = 0
            for (g in spU.groups) {
                jsons.add(chunkMessage(msgId, seq++, total, "sync_delta", "upsert", accountsArrayJson(g)))
            }
            for (g in spR.groups) {
                jsons.add(chunkMessage(msgId, seq++, total, "sync_delta", "remove", idsArrayJson(g)))
            }
            return SyncPlan.Chunk(msgId, jsons, total)
        }

        val single = encode(
            kind,
            linkedMapOf(
                "id" to msgId,
                "accounts" to payload.accounts,
                "ts" to System.currentTimeMillis(),
            ),
        )
        if (byteLength(single) <= CHUNK_LIMIT) return SyncPlan.Single(msgId, single)
        val sp = splitAccountChunks(payload.accounts)
        if (sp.tooLarge.isNotEmpty()) {
            return SyncPlan.Invalid(ERR_TOO_LARGE, sp.tooLarge[0], msgId)
        }
        val jsons = mutableListOf<String>()
        for (i in sp.groups.indices) {
            jsons.add(chunkMessage(msgId, i, sp.groups.size, kind, "accounts", accountsArrayJson(sp.groups[i])))
        }
        return SyncPlan.Chunk(msgId, jsons, jsons.size)
    }

    // ------------------------------------------------------------------
    // 分片会话
    // ------------------------------------------------------------------

    class ChunkSession(
        var id: String = "",
        var total: Int = 0,
        var seq: Int = -1,
        var kind: String = "",
        val parts: MutableList<Pair<String, String>> = mutableListOf(),
        var bytes: Int = 0,
    )

    fun createSession(): ChunkSession = ChunkSession()

    data class ChunkPayload(
        val kind: String,
        val accounts: List<JsonElement> = emptyList(),
        val upsert: List<JsonElement> = emptyList(),
        val remove: List<String> = emptyList(),
    )

    data class ChunkResult(
        val ok: Boolean,
        val done: Boolean = false,
        val received: Int = 0,
        val total: Int = 0,
        val payload: ChunkPayload? = null,
        val reason: String? = null,
    )

    private fun intOf(obj: JsonObject, key: String): Int? {
        val e = obj.get(key) ?: return null
        if (!e.isJsonPrimitive || !e.asJsonPrimitive.isNumber) return null
        return try {
            e.asInt
        } catch (ex: NumberFormatException) {
            null
        }
    }

    private fun strOf(obj: JsonObject, key: String): String {
        val e = obj.get(key) ?: return ""
        if (!e.isJsonPrimitive) return ""
        val p = e.asJsonPrimitive
        return when {
            p.isString -> p.asString
            p.isNumber -> p.asString
            p.isBoolean -> p.asBoolean.toString()
            else -> ""
        }
    }

    private fun isStringPrimitive(obj: JsonObject, key: String): String {
        val e = obj.get(key) ?: return ""
        if (!e.isJsonPrimitive || !e.asJsonPrimitive.isString) return ""
        return e.asString
    }

    /** 处理一条 chunk 消息：严格按 seq+1 累加，收齐后按 field 拼装 payload。 */
    fun acceptChunk(session: ChunkSession, msg: JsonObject): ChunkResult {
        val seq = intOf(msg, "seq")
        val total = intOf(msg, "total")
        if (seq == null || total == null) return ChunkResult(false, reason = ERR_BAD_SEQ)
        if (total <= 0 || total > MAX_SESSION_PARTS || seq < 0 || seq >= total) return ChunkResult(false, reason = ERR_BAD_SEQ)
        val kind = isStringPrimitive(msg, "kind")
        val field = isStringPrimitive(msg, "field")
        if (kind.isEmpty() || field.isEmpty()) return ChunkResult(false, reason = ERR_BAD_TYPE)

        val msgId = strOf(msg, "id")
        if (session.id != msgId || session.kind != kind) {
            session.id = msgId
            session.total = total
            session.seq = -1
            session.kind = kind
            session.parts.clear()
            session.bytes = 0
        }
        if (session.total != total) return ChunkResult(false, reason = ERR_BAD_SEQ)
        if (seq != session.seq + 1) return ChunkResult(false, reason = ERR_BAD_SEQ)

        val partData = strOf(msg, "data")
        val partBytes = partData.toByteArray(Charsets.UTF_8).size
        if (session.bytes + partBytes > MAX_SESSION_BYTES) {
            return ChunkResult(false, reason = ERR_TOO_LARGE)
        }
        session.seq = seq
        session.bytes += partBytes
        session.parts.add(field to partData)
        val received = session.parts.size
        if (received < session.total) {
            return ChunkResult(true, done = false, received = received, total = session.total)
        }

        val accounts = mutableListOf<JsonElement>()
        val upsert = mutableListOf<JsonElement>()
        val remove = mutableListOf<String>()
        for ((f, data) in session.parts) {
            val arr = try {
                val el = JsonParser.parseString(data)
                if (el.isJsonArray) el.asJsonArray else null
            } catch (e: Exception) {
                null
            } ?: return ChunkResult(false, reason = ERR_BAD_ACCOUNT)

            when (f) {
                "accounts", "upsert" -> {
                    val bin = if (f == "accounts") accounts else upsert
                    for (e in arr) bin.add(e)
                }
                "remove" -> {
                    for (e in arr) {
                        remove.add(
                            if (e.isJsonPrimitive) e.asJsonPrimitive.asString else e.toString(),
                        )
                    }
                }
                else -> return ChunkResult(false, reason = ERR_BAD_TYPE)
            }
        }
        return ChunkResult(
            ok = true,
            done = true,
            received = received,
            total = session.total,
            payload = ChunkPayload(kind, accounts, upsert, remove),
        )
    }

    // ------------------------------------------------------------------
    // 消息构造器
    // ------------------------------------------------------------------

    /** 手机→手环 心跳（带手机 Unix 秒）。 */
    fun helloMessage(time: Long, id: String? = null): String = encode(
        "hello",
        linkedMapOf("id" to (id ?: makeId("oh")), "time" to time),
    )

    /** 手机→手环 探测心跳。 */
    fun pingMessage(id: String? = null): String =
        encode("ping", linkedMapOf("id" to (id ?: makeId("op"))))

    /** 手机→手环 拉取全量。 */
    fun listAccountsMessage(id: String? = null): String =
        encode("list_accounts", linkedMapOf("id" to (id ?: makeId("ol"))))

    /** 手机→手环 设置时间偏移（秒；手环钟快了传负数）。 */
    fun setOffsetMessage(offset: Int, id: String? = null): String =
        encode("set_offset", linkedMapOf("id" to (id ?: makeId("os")), "offset" to offset))

    /** 手环→手机 就绪广播。 */
    fun readyMessage(accountsCount: Int, timeOffsetSec: Int, time: Long): String = encode(
        "ready",
        linkedMapOf(
            "accountsCount" to accountsCount,
            "timeOffsetSec" to timeOffsetSec,
            "time" to time,
        ),
    )

    /** 手环→手机 回复心跳。 */
    fun pongMessage(id: String, accountsCount: Int, timeOffsetSec: Int, time: Long): String = encode(
        "pong",
        linkedMapOf(
            "id" to id,
            "accountsCount" to accountsCount,
            "timeOffsetSec" to timeOffsetSec,
            "time" to time,
        ),
    )

    /** 手环→手机 确认。 */
    fun ackMessage(id: String, received: Int? = null): String {
        val payload = linkedMapOf<String, Any?>("id" to id, "ok" to true)
        if (received != null) payload["received"] = received
        return encode("ack", payload)
    }

    /** 手环→手机 错误。 */
    fun errMessage(id: String, reason: String): String =
        encode("err", linkedMapOf("id" to id, "reason" to reason))

    /** 手环→手机 分片进度。 */
    fun progressMessage(id: String, received: Int, total: Int): String =
        encode("progress", linkedMapOf("id" to id, "received" to received, "total" to total))

    data class ReplyDescription(val state: String, val text: String)

    /** 解释手环回执，产出给用户看的中文文案。 */
    fun describeReply(msg: JsonObject?): ReplyDescription {
        if (msg == null) return ReplyDescription("unknown", "未收到手环回应")
        return when (msg.get("type")?.asString) {
            "ack" -> ReplyDescription("sent", "手环已保存")
            "err" -> {
                val reason = msg.get("reason")?.takeIf { it.isJsonPrimitive }?.asString
                ReplyDescription("failed", ERROR_TEXT[reason] ?: "失败：${reason ?: "未知原因"}")
            }
            "pong" -> ReplyDescription("pong", "手环已响应")
            "ping" -> ReplyDescription("ping", "收到心跳探测")
            "ready" -> ReplyDescription("ready", "手环动态口令已就绪")
            "accounts" -> {
                val count = msg.get("accounts")?.takeIf { it.isJsonArray }?.asJsonArray?.size() ?: 0
                ReplyDescription("accounts", "已拉取 $count 个账户")
            }
            "progress" -> {
                val received = msg.get("received")?.takeIf { it.isJsonPrimitive }?.asString ?: "0"
                val total = msg.get("total")?.takeIf { it.isJsonPrimitive }?.asString ?: "0"
                ReplyDescription("progress", "传输中 $received/$total")
            }
            else -> ReplyDescription("unknown", "未知回执：${msg.get("type")?.asString}")
        }
    }
}
