package com.lkjhg.bandbox.feature.backup

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/**
 * `bandbox-backup` 全量备份与恢复协议的 Kotlin 实现。
 *
 * 真源对齐：
 * - 手环端运行态 `src/utils/backupProtocol.js`
 * - 本文件（Android 伴侣端镜像）
 * - 跨端一致性单测 `tools/test-backup-protocol.mjs`（Node 侧读源码断言常量）
 * - 本模块单测 `feature/backup/BackupProtocolTest.kt`
 *
 * 所有消息都是 UTF-8 JSON 字符串，公共字段 `app` / `v` / `type` 固定在前。
 * CRC32（IEEE 反射多项式 0xEDB88320）对整份快照 JSON 的 UTF-8 字节计算，
 * 线格式为 8 位小写十六进制字符串；两端逐字节一致。
 * 该文件不依赖 Android framework，可在纯 JVM 下测试。
 */
object BackupProtocol {

    const val APP_ID = "bandbox-backup"
    const val VERSION = 1

    const val SCHEMA = "bandbox-backup"
    const val SCHEMA_VERSION = 1

    /** 允许恢复的最大快照 schema 版本；超过即拒绝。 */
    const val MAX_SCHEMA_VERSION = 1

    /** 单条上线消息的 UTF-8 字节上限。 */
    const val CHUNK_LIMIT = 12 * 1024

    /** 分片消息外层（app/v/type/id/seq/total/crc）的字节预留。 */
    const val ENVELOPE_RESERVE = 256

    /** 单片 data 的可用字节预算。 */
    const val MAX_PAYLOAD_BYTES = CHUNK_LIMIT - ENVELOPE_RESERVE

    /** 恢复暂存文件名（internal://files/bandbox/ 下）。 */
    const val PENDING_FILE = "restore_pending.json"

    /** 冷启动就绪标记文件名。 */
    const val READY_FLAG_FILE = "restore_ready.flag"

    object MESSAGE_TYPES {
        const val BACKUP_READY = "backup_ready"
        const val BACKUP_PING = "backup_ping"
        const val BACKUP_META = "backup_meta"
        const val CHUNK = "chunk"
        const val CHUNK_ACK = "chunk_ack"
        const val BACKUP_DONE = "backup_done"
        const val RESTORE_META = "restore_meta"
        const val RESTORE_ACCEPT = "restore_accept"
        const val RESTORE_STAGED = "restore_staged"
        const val ERR = "err"
    }

    /** 合法 type 枚举（解析时按此拦截非法枚举），与 JS `MESSAGE_TYPE_LIST` 同值同序。 */
    val MESSAGE_TYPE_LIST: List<String> = listOf(
        MESSAGE_TYPES.BACKUP_READY,
        MESSAGE_TYPES.BACKUP_PING,
        MESSAGE_TYPES.BACKUP_META,
        MESSAGE_TYPES.CHUNK,
        MESSAGE_TYPES.CHUNK_ACK,
        MESSAGE_TYPES.BACKUP_DONE,
        MESSAGE_TYPES.RESTORE_META,
        MESSAGE_TYPES.RESTORE_ACCEPT,
        MESSAGE_TYPES.RESTORE_STAGED,
        MESSAGE_TYPES.ERR,
    )

    object ERRORS {
        const val BAD_JSON = "bad-json"
        const val BAD_APP = "bad-app"
        const val VERSION = "version"
        const val BAD_TYPE = "bad-type"
        const val BAD_SEQ = "bad-seq"
        const val CRC_MISMATCH = "crc-mismatch"
        const val BAD_SCHEMA = "bad-schema"
        const val BAD_SCHEMA_VERSION = "bad-schema-version"
        const val BAD_SNAPSHOT = "bad-snapshot"
        const val BAD_KV = "bad-kv"
        const val BAD_NOTES = "bad-notes"
        const val BAD_LYRICS = "bad-lyrics"
        const val STORAGE_FULL = "storage-full"
        const val WRITE_FAILED = "write-failed"
    }

    /** CRC32 反射多项式（IEEE 802.3），与 JS `CRC_TABLE` 生成用常量一致。 */
    private const val CRC_POLY = 0xEDB88320

    private val CRC_TABLE: IntArray = IntArray(256) { n ->
        var c = n
        for (k in 0 until 8) {
            c = if ((c and 1) != 0) CRC_POLY.toInt() xor (c ushr 1) else c ushr 1
        }
        c
    }

    /** 必须 `disableHtmlEscaping()`：与 JS `JSON.stringify` 的转义口径保持一致。 */
    private val gson: Gson = GsonBuilder().disableHtmlEscaping().create()

    // ---------------------------------------------------------------------
    // 字节与 CRC
    // ---------------------------------------------------------------------

    /** UTF-8 字节长度（Kotlin 标准库自带编码器，孤立代理按 '?' 替换）。 */
    fun byteLength(str: String): Int = str.toByteArray(Charsets.UTF_8).size

    /** 单个码点的 UTF-8 字节数。 */
    private fun codePointSize(cp: Int): Int = when {
        cp < 0x80 -> 1
        cp < 0x800 -> 2
        cp < 0x10000 -> 3
        else -> 4
    }

    /**
     * 对字符串 UTF-8 字节计算 CRC32，返回无符号 32 位（以 Long 承载避免符号问题）。
     * 与 JS `crc32` 同向量同结果。
     */
    fun crc32(text: String): Long {
        val bytes = text.toByteArray(Charsets.UTF_8)
        var crc = 0xFFFFFFFFL
        for (b in bytes) {
            val idx = ((crc xor (b.toLong() and 0xFFL)) and 0xFFL).toInt()
            crc = (CRC_TABLE[idx].toLong() and 0xFFFFFFFFL) xor (crc ushr 8)
        }
        return (crc xor 0xFFFFFFFFL) and 0xFFFFFFFFL
    }

    /** CRC32 线格式：8 位小写十六进制字符串。 */
    fun crcHex(text: String): String = crc32(text).toString(16).padStart(8, '0')

    /** 校验 CRC：expected 支持 8 位十六进制字符串或无符号整数。 */
    fun verifyCrc(text: String, expected: Any?): Boolean {
        val actual = crcHex(text)
        val want = when (expected) {
            is Number -> (expected.toLong() and 0xFFFFFFFFL).toString(16).padStart(8, '0')
            is String -> expected.lowercase()
            else -> ""
        }
        return actual == want
    }

    // ---------------------------------------------------------------------
    // 分片
    // ---------------------------------------------------------------------

    data class SplitResult(val chunks: List<String>, val total: Int)

    /**
     * 一段文本放进 JSON 字符串后所占的字节数（不含两端引号），即 UTF-8 字节 + 转义开销。
     * 与 JS `jsonTextCost`（`JSON.stringify` 量）同口径：分片预算必须按「上线帧实际字节」计量，
     * 只按原始 UTF-8 切会漏掉 `\"` `\\` `\n` 等转义，导致帧超过 [CHUNK_LIMIT]。
     */
    fun jsonTextCost(text: String?): Int {
        val s = text ?: ""
        var cost = 0
        var i = 0
        while (i < s.length) {
            val c = s[i]
            cost += when {
                c == '"' || c == '\\' -> 2
                c == '\n' || c == '\r' || c == '\u0008' || c == '\u000C' -> 2
                c < ' ' -> 6
                else -> {
                    // 代理对按一个码点算 4 字节，不能按两个 UTF-16 单元各算一次。
                    val cp = s.codePointAt(i)
                    i += Character.charCount(cp) - 1
                    codePointSize(cp)
                }
            }
            i++
        }
        return cost
    }

    /**
     * 单片 data 的可用预算：[CHUNK_LIMIT] − 外层预留 − 该片的 JSON 转义开销。
     * 按「上线帧字节」计量，保证切出来的每片帧 ≤ [CHUNK_LIMIT]。
     */
    fun chunkBudget(): Int = CHUNK_LIMIT - ENVELOPE_RESERVE

    /**
     * 按 JSON 字节预算切片（UTF-8 + 转义开销），绝不切断 UTF-16 代理对：
     * emoji 作为 4 字节整体要么整块留在当前片、要么整块进入下一片。
     * 空串产出 1 片（[""]）。chunks.joinToString("") === 原文。
     */
    fun splitChunks(text: String?, limit: Int = CHUNK_LIMIT): SplitResult {
        val max = if (limit > 0) limit else CHUNK_LIMIT
        val s = text ?: ""
        val chunks = ArrayList<String>()
        val sb = StringBuilder()
        var size = 0
        var i = 0
        while (i < s.length) {
            var cp = s[i].toInt()
            var width = 1
            if (cp in 0xD800..0xDBFF) {
                if (i + 1 < s.length) {
                    val lo = s[i + 1].toInt()
                    if (lo in 0xDC00..0xDFFF) {
                        cp = 0x10000 + ((cp - 0xD800) shl 10) + (lo - 0xDC00)
                        width = 2
                    } else {
                        cp = 0xFFFD
                    }
                } else {
                    cp = 0xFFFD
                }
            } else if (cp in 0xDC00..0xDFFF) {
                cp = 0xFFFD
            }
            val sz = jsonTextCost(s.substring(i, i + width))
            if (sb.isNotEmpty() && size + sz > max) {
                chunks.add(sb.toString())
                sb.setLength(0)
                size = 0
            }
            sb.append(s.substring(i, i + width))
            size += sz
            i += width
        }
        chunks.add(sb.toString())
        return SplitResult(chunks, chunks.size)
    }

    /**
     * 实际发送分片：把 [text] 切成若干片，保证每片构造出的 `chunk` 帧
     * （含 app/v/type/id/seq/total/crc/data 全部字段与转义）≤ [CHUNK_LIMIT]。
     *
     * **必须计入 crc 字段**：[sendChunkWithRetry] 发送的是带 `crcHex(data)` 的 `chunkMessage`，
     * 预留里漏掉它会让生产帧超出上限（`crc` 为 8 字符时约 +16 字节）。
     *
     * [id] 参与帧体计算，长度随会话变化，故不能只用固定的 [MAX_PAYLOAD_BYTES] 预切。
     */
    fun planChunks(id: String, text: String?, crc: String? = null): SplitResult {
        val s = text ?: ""
        // 外层固定开销：app/v/type/id/seq/total(+crc) 的键名、引号、逗号与数字位宽上界。
        var reserve = 8 + byteLength(APP_ID) + 2 + 8 // "app":"…",
        reserve += byteLength(MESSAGE_TYPES.CHUNK) + 2 // "type":"…"
        reserve += 2 + 2 + 2 + byteLength(id) + 2 // "id":"…"
        reserve += 2 + 2 + 2 + 12 + 2 + 2 + 2 + 12 // "seq":…,"total":…
        // 生产路径恒带 crc：即使调用方未传，也按 8 位十六进制（crcHex 定长）预留，避免漏算。
        val crcLen = if (crc != null) byteLength(crc) else 8
        reserve += 2 + 2 + 2 + crcLen + 2 // ,"crc":"…"
        reserve += 2 + 2 + 2 // ,"data":…
        val budget = CHUNK_LIMIT - reserve
        if (budget <= 0) {
            // id 超长到装不下任何正文：仍返回整串一片，交由发送方按帧上限拦截。
            return SplitResult(listOf(s), 1)
        }
        return splitChunks(s, budget)
    }

    /** 按 seq 顺序拼接分片（下标即 seq）。 */
    fun joinChunks(chunks: List<String>?): String =
        (chunks ?: emptyList()).joinToString("")

    // ---------------------------------------------------------------------
    // 消息构造与解析
    // ---------------------------------------------------------------------

    fun message(type: String, payload: Map<String, Any?>? = null): JsonObject {
        val map = LinkedHashMap<String, Any?>()
        map["app"] = APP_ID
        map["v"] = VERSION
        map["type"] = type
        if (payload != null) {
            for ((key, value) in payload) {
                if (value != null) map[key] = value
            }
        }
        return gson.toJsonTree(map).asJsonObject
    }

    fun encode(type: String, payload: Map<String, Any?>? = null): String =
        gson.toJson(message(type, payload))

    private fun JsonObject.string(name: String): String? {
        val el = get(name) ?: return null
        if (!el.isJsonPrimitive) return null
        val p = el.asJsonPrimitive
        return if (p.isString) p.asString else null
    }

    private fun JsonObject.number(name: String): Double? {
        val el = get(name) ?: return null
        if (!el.isJsonPrimitive) return null
        val p = el.asJsonPrimitive
        return if (p.isNumber) p.asDouble else null
    }

    private fun JsonObject.int(name: String): Int? {
        val d = number(name) ?: return null
        if (!d.isFinite() || d != Math.rint(d)) return null
        return d.toInt()
    }

    private fun JsonObject.longValue(name: String): Long? {
        val d = number(name) ?: return null
        if (!d.isFinite() || d != Math.rint(d)) return null
        return d.toLong()
    }

    class BackupMessage internal constructor(val obj: JsonObject, val type: String) {
        val app: String? get() = obj.string("app")
        fun string(name: String): String? = obj.string(name)
        fun int(name: String): Int? = obj.int(name)
        fun long(name: String): Long? {
            val d = obj.number(name) ?: return null
            if (!d.isFinite() || d != Math.rint(d)) return null
            return d.toLong()
        }
        fun bool(name: String): Boolean? = if (obj.has(name) && obj.get(name).isJsonPrimitive) {
            obj.getAsJsonPrimitive(name).asBoolean
        } else null
    }

    sealed class ParseOutcome {
        data class Ok(val message: BackupMessage) : ParseOutcome()
        data class Fail(val reason: String) : ParseOutcome()
    }

    /**
     * 解析一条 interconnect 消息：先 JSON 反序列化，再校验对象形态 / app / v / type 枚举。
     * 未知 app/type 不抛异常。
     */
    fun parse(raw: Any?): ParseOutcome {
        val obj: JsonObject? = when (raw) {
            null -> null
            is JsonObject -> raw
            is Map<*, *> -> try {
                gson.toJsonTree(raw).asJsonObject
            } catch (e: RuntimeException) {
                null
            }
            is String -> {
                if (raw.isEmpty()) null else try {
                    val el = JsonParser.parseString(raw)
                    if (el.isJsonObject) el.asJsonObject else null
                } catch (e: RuntimeException) {
                    null
                }
            }
            else -> null
        }
        val o = obj ?: return ParseOutcome.Fail(ERRORS.BAD_JSON)
        if (o.string("app") != APP_ID) return ParseOutcome.Fail(ERRORS.BAD_APP)
        if (o.int("v") != VERSION) return ParseOutcome.Fail(ERRORS.VERSION)
        val type = o.string("type") ?: return ParseOutcome.Fail(ERRORS.BAD_TYPE)
        if (type !in MESSAGE_TYPE_LIST) return ParseOutcome.Fail(ERRORS.BAD_TYPE)
        return ParseOutcome.Ok(BackupMessage(o, type))
    }

    // ---------------------------------------------------------------------
    // 消息构造
    // ---------------------------------------------------------------------

    fun backupReadyMessage(
        id: String,
        kvKeys: List<String> = emptyList(),
        notesCount: Int = 0,
        lyricsCount: Int = 0,
        estBytes: Int = 0,
    ): String = encode(
        MESSAGE_TYPES.BACKUP_READY,
        linkedMapOf(
            "id" to id,
            "kvKeys" to kvKeys,
            "notesCount" to notesCount,
            "lyricsCount" to lyricsCount,
            "estBytes" to estBytes,
        ),
    )

    fun backupPingMessage(id: String): String =
        encode(MESSAGE_TYPES.BACKUP_PING, linkedMapOf("id" to id))

    /** backup_meta：crc 为整份快照 JSON 的 8 位十六进制 CRC32。 */
    fun backupMetaMessage(id: String, json: String, summary: JsonObject? = null): String {
        val text = json ?: ""
        val split = splitChunks(text, MAX_PAYLOAD_BYTES)
        return encode(
            MESSAGE_TYPES.BACKUP_META,
            linkedMapOf(
                "id" to id,
                "totalChunks" to split.total,
                "totalBytes" to byteLength(text),
                "crc" to crcHex(text),
                "summary" to (summary ?: summarize(null)),
            ),
        )
    }

    fun chunkMessage(id: String, seq: Int, total: Int, data: String, crc: String? = null): String {
        val payload = LinkedHashMap<String, Any?>()
        payload["id"] = id
        payload["seq"] = seq
        payload["total"] = total
        payload["data"] = data ?: ""
        if (crc != null) payload["crc"] = crc
        return encode(MESSAGE_TYPES.CHUNK, payload)
    }

    fun chunkAckMessage(id: String, seq: Int): String =
        encode(MESSAGE_TYPES.CHUNK_ACK, linkedMapOf("id" to id, "seq" to seq))

    fun backupDoneMessage(id: String, ok: Boolean, fileName: String? = null, reason: String? = null): String {
        val payload = LinkedHashMap<String, Any?>()
        payload["id"] = id
        payload["ok"] = ok
        if (!fileName.isNullOrEmpty()) payload["fileName"] = fileName
        if (!reason.isNullOrEmpty()) payload["reason"] = reason
        return encode(MESSAGE_TYPES.BACKUP_DONE, payload)
    }

    fun restoreMetaMessage(id: String, json: String, schemaVersion: Int = SCHEMA_VERSION): String {
        val text = json ?: ""
        val split = splitChunks(text, MAX_PAYLOAD_BYTES)
        return encode(
            MESSAGE_TYPES.RESTORE_META,
            linkedMapOf(
                "id" to id,
                "totalChunks" to split.total,
                "totalBytes" to byteLength(text),
                "crc" to crcHex(text),
                "schemaVersion" to schemaVersion,
            ),
        )
    }

    fun restoreAcceptMessage(id: String): String =
        encode(MESSAGE_TYPES.RESTORE_ACCEPT, linkedMapOf("id" to id))

    fun restoreStagedMessage(id: String, ok: Boolean, reason: String? = null): String {
        val payload = LinkedHashMap<String, Any?>()
        payload["id"] = id
        payload["ok"] = ok
        if (!reason.isNullOrEmpty()) payload["reason"] = reason
        return encode(MESSAGE_TYPES.RESTORE_STAGED, payload)
    }

    fun errMessage(id: String, reason: String): String =
        encode(MESSAGE_TYPES.ERR, linkedMapOf("id" to id, "reason" to reason))

    // ---------------------------------------------------------------------
    // 快照
    // ---------------------------------------------------------------------

    fun kvKeys(kv: Map<String, *>?): List<String> = (kv ?: emptyMap<String, Any>()).keys.toList()

    /** 构造快照对象（不落盘、不校验）。 */
    fun buildSnapshot(
        appVersion: String = "",
        deviceProfile: String = "",
        kv: Map<String, Any?> = emptyMap(),
        notes: List<Map<String, String>> = emptyList(),
        lyrics: List<Map<String, String>> = emptyList(),
        exportedAt: Long = System.currentTimeMillis(),
    ): JsonObject = gson.toJsonTree(
        linkedMapOf(
            "schema" to SCHEMA,
            "schemaVersion" to SCHEMA_VERSION,
            "appVersion" to appVersion,
            "exportedAt" to exportedAt,
            "deviceProfile" to deviceProfile,
            "kv" to kv,
            "notes" to notes,
            "lyrics" to lyrics,
        ),
    ).asJsonObject

    fun snapshotJson(
        appVersion: String = "",
        deviceProfile: String = "",
        kv: Map<String, Any?> = emptyMap(),
        notes: List<Map<String, String>> = emptyList(),
        lyrics: List<Map<String, String>> = emptyList(),
        exportedAt: Long = System.currentTimeMillis(),
    ): String = gson.toJson(buildSnapshot(appVersion, deviceProfile, kv, notes, lyrics, exportedAt))

    fun estimateBytes(
        appVersion: String = "",
        deviceProfile: String = "",
        kv: Map<String, Any?> = emptyMap(),
        notes: List<Map<String, String>> = emptyList(),
        lyrics: List<Map<String, String>> = emptyList(),
        exportedAt: Long = System.currentTimeMillis(),
    ): Int = byteLength(snapshotJson(appVersion, deviceProfile, kv, notes, lyrics, exportedAt))

    /** backup_meta.summary：机器可读摘要。 */
    fun summarize(snapshot: JsonObject?): JsonObject = gson.toJsonTree(
        linkedMapOf(
            "schema" to (snapshot?.string("schema") ?: SCHEMA),
            "schemaVersion" to (snapshot?.int("schemaVersion") ?: SCHEMA_VERSION),
            "kvKeys" to readKeys(snapshot, "kv"),
            "notesCount" to readArray(snapshot, "notes").size(),
            "lyricsCount" to readArray(snapshot, "lyrics").size(),
        ),
    ).asJsonObject

    private fun readKeys(obj: JsonObject?, name: String): List<String> {
        val el = obj?.get(name) ?: return emptyList()
        if (!el.isJsonObject) return emptyList()
        return el.asJsonObject.keySet().toList()
    }

    private fun readArray(obj: JsonObject?, name: String): com.google.gson.JsonArray {
        val el = obj?.get(name) ?: return com.google.gson.JsonArray()
        return if (el.isJsonArray) el.asJsonArray else com.google.gson.JsonArray()
    }

    sealed class Validation {
        data class Ok(val snapshot: JsonObject) : Validation()
        data class Fail(val reason: String) : Validation()
    }

    private fun entries(obj: JsonObject, name: String): List<JsonObject> {
        val el = obj.get(name) ?: return emptyList()
        if (!el.isJsonArray) return emptyList()
        return el.asJsonArray.mapNotNull { if (it.isJsonObject) it.asJsonObject else null }
    }

    private fun entryOk(item: JsonObject): Boolean =
        item.string("name") != null && item.string("text") != null

    /**
     * 快照校验：schema / schemaVersion ≤ 1 / kv 普通对象 / notes、lyrics 数组 /
     * 每项 { name:string, text:string }。失败返回明确 reason。
     */
    fun validateSnapshot(input: Any?): Validation {
        val obj: JsonObject? = when (input) {
            null -> null
            is JsonObject -> input
            is Map<*, *> -> try {
                gson.toJsonTree(input).asJsonObject
            } catch (e: RuntimeException) {
                null
            }
            is String -> if (input.isEmpty()) null else try {
                val el = JsonParser.parseString(input)
                if (el.isJsonObject) el.asJsonObject else null
            } catch (e: RuntimeException) {
                null
            }
            else -> null
        }
        val o = obj ?: return Validation.Fail(ERRORS.BAD_SNAPSHOT)
        if (o.string("schema") != SCHEMA) return Validation.Fail(ERRORS.BAD_SCHEMA)
        val sv = o.int("schemaVersion")
        if (sv == null || sv < 1 || sv > MAX_SCHEMA_VERSION) {
            return Validation.Fail(ERRORS.BAD_SCHEMA_VERSION)
        }
        val kvEl = o.get("kv")
        if (kvEl == null || !kvEl.isJsonObject) return Validation.Fail(ERRORS.BAD_KV)
        if (o.get("notes")?.isJsonArray != true) return Validation.Fail(ERRORS.BAD_NOTES)
        if (o.get("lyrics")?.isJsonArray != true) return Validation.Fail(ERRORS.BAD_LYRICS)
        for (item in entries(o, "notes")) {
            if (!entryOk(item)) return Validation.Fail(ERRORS.BAD_NOTES)
        }
        for (item in entries(o, "lyrics")) {
            if (!entryOk(item)) return Validation.Fail(ERRORS.BAD_LYRICS)
        }
        return Validation.Ok(o)
    }

    // ---------------------------------------------------------------------
    // 分片接收会话
    // ---------------------------------------------------------------------

    class ChunkSession {
        var id: String = ""
        var total: Int = 0
        var seq: Int = -1
        val parts = ArrayList<String>()
    }

    sealed class AcceptResult {
        data class Partial(val received: Int, val total: Int) : AcceptResult()
        data class Done(val received: Int, val total: Int, val text: String) : AcceptResult()
        data class Bad(val reason: String) : AcceptResult()
    }

    /**
     * 处理一条已解析的 chunk 消息。
     *
     * 发送端是停等协议：一片等 `chunk_ack`，2s 未收到就重发**同一 seq**（`ACK_TIMEOUT_MS`）。
     * 因此重复 seq 不是错误，而是 ack 丢失的重发——此时补发 ack 并沿用已收正文，
     * 只有真正乱序（seq > 期望）才判 [ERRORS.BAD_SEQ]。
     */
    fun acceptChunk(session: ChunkSession, msg: BackupMessage): AcceptResult {
        val seq = msg.int("seq")
        val total = msg.int("total")
        if (seq == null || total == null) return AcceptResult.Bad(ERRORS.BAD_SEQ)
        if (total <= 0 || seq < 0 || seq >= total) return AcceptResult.Bad(ERRORS.BAD_SEQ)
        val id = msg.string("id") ?: ""
        if (session.id != id) {
            session.id = id
            session.total = total
            session.seq = -1
            session.parts.clear()
        }
        if (session.total != total) return AcceptResult.Bad(ERRORS.BAD_SEQ)
        val expected = session.seq + 1
        if (seq > expected) return AcceptResult.Bad(ERRORS.BAD_SEQ)
        if (seq == expected) {
            session.seq = seq
            session.parts.add(msg.string("data") ?: "")
        }
        // seq < expected：重发同一片（ack 丢失），正文已在 parts 中，仅补 ack。
        return if (session.parts.size < session.total) {
            AcceptResult.Partial(session.parts.size, session.total)
        } else {
            AcceptResult.Done(session.parts.size, session.total, joinChunks(session.parts))
        }
    }

    // ---------------------------------------------------------------------
    // 冷启动暂存文件契约
    // ---------------------------------------------------------------------

    data class ReadyFlag(val id: String, val crc: String, val stagedAt: Long)

    /** restore_ready.flag 内容：{ id, crc, stagedAt }（crc 为 8 位十六进制字符串）。 */
    fun buildReadyFlag(id: String, crc: String, stagedAt: Long = System.currentTimeMillis()): String =
        gson.toJson(linkedMapOf("id" to id, "crc" to crc, "stagedAt" to stagedAt))

    sealed class FlagResult {
        data class Ok(val flag: ReadyFlag) : FlagResult()
        data class Fail(val reason: String) : FlagResult()
    }

    fun parseReadyFlag(raw: Any?): FlagResult {
        val obj: JsonObject? = when (raw) {
            null -> null
            is JsonObject -> raw
            is Map<*, *> -> try {
                gson.toJsonTree(raw).asJsonObject
            } catch (e: RuntimeException) {
                null
            }
            is String -> if (raw.isEmpty()) null else try {
                val el = JsonParser.parseString(raw)
                if (el.isJsonObject) el.asJsonObject else null
            } catch (e: RuntimeException) {
                null
            }
            else -> null
        }
        val o = obj ?: return FlagResult.Fail(ERRORS.BAD_JSON)
        val id = o.string("id")
        val crc = o.string("crc")
        val stagedAt = o.longValue("stagedAt")
        if (id.isNullOrEmpty() || crc == null || stagedAt == null) {
            return FlagResult.Fail(ERRORS.BAD_JSON)
        }
        return FlagResult.Ok(ReadyFlag(id, crc, stagedAt))
    }
}
