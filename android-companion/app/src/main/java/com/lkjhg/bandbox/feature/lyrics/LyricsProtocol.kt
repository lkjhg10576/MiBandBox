package com.lkjhg.bandbox.feature.lyrics

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlin.random.Random

/**
 * `bandbox-lyrics` 协议。
 *
 * 与真源逐字对齐：
 * - 手机端规格副本 `plugin/bandbox-helper/src/protocol.js`
 * - 手环端运行态 `src/utils/lyricsTransfer.js`
 * - 冻结契约 `android-companion/spec/PROTOCOL_CONTRACT.md`（B 节）
 *
 * 所有消息都是 UTF-8 JSON 字符串，公共字段 `app` / `v` / `type` 固定在前。
 * 该文件不依赖 Android framework，可在纯 JVM 下测试。
 */
object LyricsProtocol {

    const val APP_ID = "bandbox-lyrics"
    const val VERSION = 1

    /** 目标快应用包名（手环端 BandBox）。 */
    const val TARGET_PKG = "com.lkjhg.bandbox"

    /** 单条 JSON 超过该字节数就分片（按上线消息的 UTF-8 字节数计）。 */
    const val CHUNK_LIMIT = 12 * 1024

    /** 分片消息外层（app/v/type/id/seq/total/title）的字节预留。 */
    const val ENVELOPE_RESERVE = 256

    // ---- ERRORS（reason 字面量与真源一致）----
    const val BAD_JSON = "bad-json"
    const val NOT_ARMED = "not-armed"
    const val WRITE_FAILED = "write-failed"
    const val BAD_SEQ = "bad-seq"
    const val BAD_VERSION = "version"
    const val BAD_APP = "bad-app"
    const val BAD_TYPE = "bad-type"
    const val EMPTY = "empty"

    /** 与 `protocol.js` 的 `ERRORS` 同名同值，供需要名字键的调用方使用。 */
    val ERRORS: Map<String, String> = linkedMapOf(
        "BAD_JSON" to BAD_JSON,
        "NOT_ARMED" to NOT_ARMED,
        "WRITE_FAILED" to WRITE_FAILED,
        "BAD_SEQ" to BAD_SEQ,
        "VERSION" to BAD_VERSION,
        "BAD_APP" to BAD_APP,
        "BAD_TYPE" to BAD_TYPE,
        "EMPTY" to EMPTY,
    )

    /** 错误码 → 中文提示（照抄 `protocol.js` 的 `ERROR_TEXT`）。 */
    val ERROR_TEXT: Map<String, String> = linkedMapOf(
        BAD_JSON to "消息格式错误",
        NOT_ARMED to "请在手环上打开「从手机传输」页面",
        WRITE_FAILED to "手环保存歌词失败",
        BAD_SEQ to "传输中断，请重新发送",
        BAD_VERSION to "协议版本不匹配，请更新插件",
        BAD_APP to "消息来源不匹配",
        BAD_TYPE to "消息类型不匹配",
        EMPTY to "歌词内容为空",
    )

    /**
     * 必须 `disableHtmlEscaping()`：默认 Gson 会把 `<` / `>` / `&` / `=` / `'` 转成 `\u003c` 等，
     * 与 `JSON.stringify` 的输出不一致，导致 `jsonTextCost` 与字节预算错位。
     */
    val gson: Gson = GsonBuilder().disableHtmlEscaping().create()

    // ---------------------------------------------------------------------
    // 消息构造
    // ---------------------------------------------------------------------

    /**
     * 构造一条消息对象，公共字段顺序恒为 app → v → type，其余字段按 [payload] 插入顺序展开。
     * `null` 值不写入（等价 JS 里 `undefined` 被 `JSON.stringify` 省略）。
     */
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

    /** 序列化消息。 */
    fun encode(type: String, payload: Map<String, Any?>? = null): String =
        gson.toJson(message(type, payload))

    // ---------------------------------------------------------------------
    // 解析
    // ---------------------------------------------------------------------

    /** 一条已确认属于本协议的回执/请求。 */
    class LyricMessage internal constructor(val obj: JsonObject, val type: String) {
        val app: String? get() = obj.string("app")

        fun string(name: String): String? = obj.string(name)
        fun int(name: String): Int? = obj.int(name)
        fun long(name: String): Long? = obj.long(name)
    }

    sealed class ParseOutcome {
        data class Ok(val message: LyricMessage) : ParseOutcome()
        data class Fail(val reason: String) : ParseOutcome()
    }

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

    private fun JsonObject.long(name: String): Long? {
        val d = number(name) ?: return null
        if (!d.isFinite() || d != Math.rint(d)) return null
        return d.toLong()
    }

    /**
     * 解析手环回执。先 JSON 反序列化，再依次校验对象形态 / app / v / type。
     * 返回 `Fail(reason)` 或 `Ok(message)`；未知 app/type 不抛异常。
     */
    fun parse(raw: Any?): ParseOutcome {
        val rawObj: JsonObject? = when (raw) {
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
        val obj = rawObj ?: return ParseOutcome.Fail(BAD_JSON)

        if (obj.string("app") != APP_ID) return ParseOutcome.Fail(BAD_APP)
        if (obj.int("v") != VERSION) return ParseOutcome.Fail(BAD_VERSION)
        val type = obj.string("type") ?: return ParseOutcome.Fail(BAD_TYPE)
        return ParseOutcome.Ok(LyricMessage(obj, type))
    }

    // ---------------------------------------------------------------------
    // 字节与成本
    // ---------------------------------------------------------------------

    /** UTF-8 字节长度。 */
    fun byteLength(str: String): Int = str.toByteArray(Charsets.UTF_8).size

    /**
     * 一段文本放进 JSON 字符串后所占的字节数（不含两端引号）。
     * 用 Gson 序列化后的 UTF-8 字节数减 2，转义开销自动计入。
     *
     * 注意：Gson 2.11 会把 U+2028 / U+2029 转义成 `\u2028`（6 字节），而 `JSON.stringify`
     * 原样输出（3 字节）。歌词中几乎不会出现这两个字符，且本实现的编码与预算都基于
     * 同一份 Gson 输出，内部自洽；与 JS 切分点可能略有差异但都满足 ≤ 上限。
     */
    fun jsonTextCost(text: String?): Int =
        gson.toJson(text ?: "").toByteArray(Charsets.UTF_8).size - 2

    /** 单片正文可用字节预算 = 12 KB − 外层预留 − 标题原始 UTF-8 字节。 */
    fun chunkBudget(title: String?): Int =
        CHUNK_LIMIT - ENVELOPE_RESERVE - byteLength(title ?: "")

    /** 判断单条消息是否需要分片（按 UTF-8 字节数算）。 */
    fun needsChunk(json: String, limit: Int = CHUNK_LIMIT): Boolean {
        val max = if (limit > 0) limit else CHUNK_LIMIT
        return byteLength(json) > max
    }

    // ---------------------------------------------------------------------
    // 分片
    // ---------------------------------------------------------------------

    data class SplitResult(val chunks: List<String>, val total: Int)

    /**
     * 把歌词行切成若干片，按 JSON 字节计量（UTF-8 + 转义开销），绝不切断一行。
     * `text` 为空也产出 1 片（`chunks = [""]`）；前导空行保留。
     */
    fun splitChunks(text: String?, limit: Int = CHUNK_LIMIT): SplitResult {
        val max = if (limit > 0) limit else CHUNK_LIMIT
        val lines = splitKeepingEmpty(text ?: "")
        val chunks = ArrayList<String>()
        val buf = ArrayList<String>()
        var cost = 0
        for (line in lines) {
            val lc = jsonTextCost(line)
            // 行间换行在 JSON 里转义成 \n，占 2 字节
            if (buf.isNotEmpty() && cost + 2 + lc > max) {
                chunks.add(buf.joinToString("\n"))
                buf.clear()
                cost = 0
            }
            if (buf.isNotEmpty()) cost += 2
            cost += lc
            buf.add(line)
        }
        chunks.add(buf.joinToString("\n"))
        return SplitResult(chunks, chunks.size)
    }

    /** 与 JS `text.split('\n')` 语义一致：保留尾随空串。 */
    private fun splitKeepingEmpty(src: String): List<String> {
        val out = ArrayList<String>()
        var start = 0
        for (i in src.indices) {
            if (src[i] == '\n') {
                out.add(src.substring(start, i))
                start = i + 1
            }
        }
        out.add(src.substring(start))
        return out
    }

    // ---------------------------------------------------------------------
    // 发送前校验
    // ---------------------------------------------------------------------

    data class TransferCheck(
        val ok: Boolean,
        val reason: String? = null,
        val lineIndex: Int? = null,
        val bytes: Int? = null,
        val limit: Int? = null,
    )

    /**
     * 校验一份歌词是否可以整份传输：单行正文超预算（切不开、会破坏「不切断一行」约定）
     * 或标题超长时返回失败。
     */
    fun checkTransferable(title: String?, lines: List<String>?): TransferCheck {
        val t = title ?: ""
        val titleLimit = CHUNK_LIMIT - ENVELOPE_RESERVE
        val tBytes = byteLength(t)
        if (tBytes > titleLimit) {
            return TransferCheck(ok = false, reason = "title-too-long", bytes = tBytes, limit = titleLimit)
        }
        val budget = chunkBudget(t)
        val arr = lines ?: emptyList()
        for ((index, line) in arr.withIndex()) {
            val cost = jsonTextCost(line)
            if (cost > budget) {
                return TransferCheck(
                    ok = false,
                    reason = "line-too-long",
                    lineIndex = index,
                    bytes = cost,
                    limit = budget,
                )
            }
        }
        return TransferCheck(ok = true)
    }

    // ---------------------------------------------------------------------
    // 发送计划
    // ---------------------------------------------------------------------

    data class SendPlan(
        val mode: String,
        val id: String,
        val json: String? = null,
        val title: String? = null,
        val chunks: List<String> = emptyList(),
        val total: Int = 0,
    )

    /** 把解析结果打包成发送计划：单包 `{mode:'single', json}` 或分片 `{mode:'chunk', ...}`。 */
    fun planSend(title: String, lines: List<String>, id: String? = null): SendPlan {
        val msgId = id ?: makeId("ly")
        val body = lines.joinToString("\n")
        val single = encode(
            "lyrics",
            linkedMapOf(
                "id" to msgId,
                "title" to title,
                "lines" to lines,
                "count" to lines.size,
                "ts" to System.currentTimeMillis(),
            ),
        )
        if (!needsChunk(single)) {
            return SendPlan(mode = "single", id = msgId, json = single)
        }
        val split = splitChunks(body, chunkBudget(title))
        return SendPlan(
            mode = "chunk",
            id = msgId,
            title = title,
            chunks = split.chunks,
            total = split.total,
        )
    }

    /** 生成 chunk 消息。 */
    fun chunkMessage(id: String, seq: Int, total: Int, title: String, data: String): String =
        encode(
            "chunk",
            linkedMapOf(
                "id" to id,
                "seq" to seq,
                "total" to total,
                "title" to title,
                "data" to data,
            ),
        )

    /**
     * 生成时间轴与双语配对消息 `times`。
     *
     * - `ct` 仅在 `word`/`enhanced` 时携带；
     * - 超出 `CHUNK_LIMIT - ENVELOPE_RESERVE`（12032 B）先丢弃 `ct`，仍超则返回 null 不发。
     */
    fun timesMessage(
        id: String,
        title: String,
        fmt: String,
        lt: List<Long>,
        ct: List<List<Long>>?,
        pairs: List<Pair<Int, Int>>?,
    ): String? =
        planTimes(id, title, fmt, lt, ct, pairs).json

    internal data class TimesPlan(val json: String?, val includesChars: Boolean)

    internal fun planTimes(
        id: String,
        title: String,
        fmt: String,
        lt: List<Long>,
        ct: List<List<Long>>?,
        pairs: List<Pair<Int, Int>>?,
    ): TimesPlan {
        if (lt.isEmpty()) return TimesPlan(null, false)
        val limit = CHUNK_LIMIT - ENVELOPE_RESERVE
        val pairArr = (pairs ?: emptyList()).map { listOf(it.first, it.second) }
        val normFmt = fmt.ifEmpty { "line" }
        val allowCt = (normFmt == "word" || normFmt == "enhanced") && ct != null && ct.size == lt.size

        if (allowCt) {
            val withCt = encode(
                "times",
                linkedMapOf(
                    "id" to id,
                    "title" to title,
                    "fmt" to normFmt,
                    "lt" to lt,
                    "ct" to ct,
                    "pair" to pairArr,
                ),
            )
            if (byteLength(withCt) <= limit) return TimesPlan(withCt, true)
        }

        val withoutCt = encode(
            "times",
            linkedMapOf(
                "id" to id,
                "title" to title,
                "fmt" to normFmt,
                "lt" to lt,
                "pair" to pairArr,
            ),
        )
        return TimesPlan(withoutCt.takeIf { byteLength(it) <= limit }, false)
    }

    // ---------------------------------------------------------------------
    // 心跳
    // ---------------------------------------------------------------------

    /** 生成唯一 id（不依赖加密随机，保证在快应用环境可用）。 */
    fun makeId(prefix: String = "m"): String {
        val now = System.currentTimeMillis().toString(36)
        val rand = Random.nextLong(until = Long.MAX_VALUE).toString(36)
        return "$prefix-$now-$rand"
    }

    /** 生成 hello 探活消息。 */
    fun hello(id: String? = null): String =
        encode("hello", linkedMapOf("id" to (id ?: makeId("h"))))

    /** 生成 pong 消息（回复手环的 ready / ping）。 */
    fun pong(id: String? = null): String =
        encode("pong", linkedMapOf("id" to (id ?: "")))

    // ---------------------------------------------------------------------
    // 回执解释
    // ---------------------------------------------------------------------

    data class ReplyDescription(val state: String, val text: String)

    /** 解释手环回执，产出给用户看的中文文案。 */
    fun describeReply(msg: JsonObject?): ReplyDescription {
        if (msg == null) return ReplyDescription("unknown", "未收到手环回应")
        val type = msg.string("type")
        return when (type) {
            "ack" -> ReplyDescription("sent", "已发送到 " + (msg.string("name") ?: "手环"))
            "err" -> {
                val reason = msg.string("reason")
                ReplyDescription(
                    "failed",
                    ERROR_TEXT[reason] ?: ("失败：" + (reason ?: "未知原因")),
                )
            }
            "pong" -> ReplyDescription("pong", "手环已响应")
            "ready" -> ReplyDescription("ready", "手环已进入「从手机传输」页面")
            "progress" -> ReplyDescription(
                "progress",
                "传输中 " + (msg.int("received") ?: 0) + "/" + (msg.int("total") ?: 0),
            )
            else -> ReplyDescription("unknown", "未知回执：" + (type ?: ""))
        }
    }

    // ---------------------------------------------------------------------
    // 落盘文本（发送端不需要，保留以对齐真源与测试向量）
    // ---------------------------------------------------------------------

    /** 首行是标题，其余是正文；正文为空时只写标题。 */
    fun buildText(title: String?, body: Any?): String {
        val text = when (body) {
            is List<*> -> body.joinToString("\n") { it?.toString() ?: "null" }
            else -> body?.toString() ?: ""
        }
        val head = title ?: ""
        return if (text.isEmpty()) head else "$head\n$text"
    }

    data class LyricsPayload(
        val ok: Boolean,
        val reason: String? = null,
        val title: String = "",
        val lines: List<String> = emptyList(),
        val text: String = "",
    )

    /** 从手机发来的 lyrics 消息构造待落盘内容。 */
    fun toLyricsPayload(msg: LyricMessage): LyricsPayload {
        val title = msg.string("title") ?: ""
        if (title.isEmpty()) return LyricsPayload(ok = false, reason = EMPTY)
        val linesEl = msg.obj.get("lines")
        if (linesEl == null || !linesEl.isJsonArray || linesEl.asJsonArray.size() == 0) {
            return LyricsPayload(ok = false, reason = EMPTY)
        }
        val lines = linesEl.asJsonArray.map { it.asString }
        return LyricsPayload(ok = true, title = title, lines = lines, text = buildText(title, lines))
    }

    /** 分片会话状态机：按 seq 顺序累积分片（对齐 `lyricsTransfer.js`）。 */
    class ChunkSession {
        var id: String = ""
        var total: Int = 0
        var seq: Int = -1
        var title: String = ""
        val parts = ArrayList<String>()
        var startedAt: Long = 0
    }

    sealed class AcceptResult {
        data class Partial(val received: Int, val total: Int) : AcceptResult()
        data class Done(val received: Int, val total: Int, val title: String, val text: String) : AcceptResult()
        data class Bad(val reason: String) : AcceptResult()
    }

    /** 处理一条 chunk 消息：未收齐返回 Partial，收齐返回 Done，坏序列返回 Bad(bad-seq)。 */
    fun acceptChunk(session: ChunkSession, msg: LyricMessage): AcceptResult {
        val seq = msg.int("seq")
        val total = msg.int("total")
        if (seq == null || total == null) return AcceptResult.Bad(BAD_SEQ)
        if (total <= 0 || seq < 0 || seq >= total) return AcceptResult.Bad(BAD_SEQ)

        val id = msg.string("id") ?: ""
        if (session.id != id) {
            session.id = id
            session.total = total
            session.seq = -1
            session.title = msg.string("title") ?: ""
            session.parts.clear()
        }
        if (session.total != total) return AcceptResult.Bad(BAD_SEQ)
        if (seq != session.seq + 1) return AcceptResult.Bad(BAD_SEQ)

        session.seq = seq
        session.parts.add(msg.string("data") ?: "")
        val received = session.parts.size
        return if (received < session.total) {
            AcceptResult.Partial(received, session.total)
        } else {
            AcceptResult.Done(received, session.total, session.title, session.parts.joinToString("\n"))
        }
    }
}
