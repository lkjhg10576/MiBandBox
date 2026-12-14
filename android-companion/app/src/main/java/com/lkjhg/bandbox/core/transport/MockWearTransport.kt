package com.lkjhg.bandbox.core.transport

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.lkjhg.bandbox.BuildConfig
import com.lkjhg.bandbox.core.log.LogBus
import com.lkjhg.bandbox.core.log.LogDirection
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 模拟「小米手环 10（模拟）」的本地传输通道。
 *
 * 仅用于演示与单测：不触碰任何真实设备 / BLE / interconnect SDK，也不冒充真机。
 * start() 后立即 [ConnectionState.CONNECTED]，设备名固定为「小米手环 10（模拟）」，
 * RTT 固定 42ms；stop() 后回到 [ConnectionState.DISCONNECTED]。
 *
 * 收到手机帧后由 [handle] 按协议生成回执，默认模拟 30~60ms 传输延迟。
 * 单测可直接调用 [handle]（非 suspend、无延迟），或注入 `latencyMillis = 0`。
 */
class MockWearTransport(
    private val versionName: String = BuildConfig.VERSION_NAME,
    private val fixedLatencyMillis: Long? = null,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val logs: LogBus? = null,
    private val latencyDelay: suspend (Long) -> Unit = { delay(it) }
) : WearTransport {

    private val gson: Gson = GsonBuilder().disableHtmlEscaping().create()

    private val _connection = MutableStateFlow(ConnectionState.DISCONNECTED)
    override val connection: StateFlow<ConnectionState> = _connection.asStateFlow()

    private val _device = MutableStateFlow<ConnectedDevice?>(null)
    override val device: StateFlow<ConnectedDevice?> = _device.asStateFlow()

    private val _rttMs = MutableStateFlow<Int?>(null)
    override val rttMs: StateFlow<Int?> = _rttMs.asStateFlow()

    private val _incoming = MutableSharedFlow<IncomingMessage>(extraBufferCapacity = 64)
    override val incoming: SharedFlow<IncomingMessage> = _incoming.asSharedFlow()

    private val lyricBackgrounds = linkedMapOf<String, String>()
    private val lyricsSessions = mutableMapOf<String, LyricsSession>()
    private val qrTexts = LinkedHashSet<String>()
    private val noteStore = MockNoteStore()
    private var otpOffsetSec = 0

    /** 模拟通道下记录的拉起次数与最近一次目标 URI，供单测核验。 */
    var launchCount: Int = 0
        private set
    var lastLaunchedUri: String? = null
        private set

    override suspend fun start() {
        _connection.value = ConnectionState.CONNECTING
        _device.value = ConnectedDevice(name = "小米手环 10（模拟）", versionName = versionName)
        _rttMs.value = MOCK_RTT_MS
        _connection.value = ConnectionState.CONNECTED
    }

    override fun stop() {
        _connection.value = ConnectionState.DISCONNECTED
        _device.value = null
        _rttMs.value = null
        lyricsSessions.clear()
    }

    override suspend fun send(app: String, json: String): SendResult {
        if (_connection.value != ConnectionState.CONNECTED) {
            return SendResult(ok = false, error = "not-connected")
        }
        val latency = nextLatency()
        if (latency > 0L) {
            latencyDelay(latency)
        }
        if (_connection.value != ConnectionState.CONNECTED) {
            return SendResult(ok = false, error = "not-connected")
        }
        val at = clock() + latency
        handle(app, json, at).forEach { _incoming.emit(it) }
        return SendResult(ok = true)
    }

    override suspend fun launchApp(uri: String): SendResult {
        if (_connection.value != ConnectionState.CONNECTED) {
            return SendResult(ok = false, error = TransportErrorText.NOT_CONNECTED)
        }
        val latency = nextLatency()
        if (latency > 0L) {
            latencyDelay(latency)
        }
        if (_connection.value != ConnectionState.CONNECTED) {
            return SendResult(ok = false, error = TransportErrorText.NOT_CONNECTED)
        }
        launchCount++
        lastLaunchedUri = uri
        return SendResult(ok = true)
    }

    /**
     * 处理一帧手机发来的 JSON，返回手环应当回给手机的帧（同时不在此处emit，
     * 由 [send] 统一广播；单测可直接调用本方法检查回执）。
     */
    fun handle(app: String, json: String, atMillis: Long = clock()): List<IncomingMessage> {
        val obj = try {
            val element = JsonParser.parseString(json)
            if (!element.isJsonObject) return unknownType(app, atMillis, "bad-json")
            element.asJsonObject
        } catch (_: Exception) {
            logs?.add(LogDirection.SYS, app, "消息格式错误")
            return emptyList()
        }

        return when (app) {
            APP_LYRICS -> handleLyrics(obj, atMillis)
            APP_OTP -> handleOtp(obj, atMillis)
            APP_QR -> handleQr(obj, atMillis)
            APP_NOTE -> handleNote(obj, atMillis)
            APP_HEARTBEAT -> handleHeartbeat(obj, atMillis)
            else -> {
                logs?.add(LogDirection.SYS, app, "未知 app：$app")
                emptyList()
            }
        }
    }

    // ------------------------------------------------------------------
    // bandbox-hb（应用级双向心跳）
    // ------------------------------------------------------------------

    private fun handleHeartbeat(obj: JsonObject, at: Long): List<IncomingMessage> {
        return when (obj.string("type")) {
            "ping", "hello" -> listOf(
                reply(APP_HEARTBEAT, "pong", at, "id" to obj.string("id").orEmpty(), "ts" to clock())
            )
            else -> unknownType(APP_HEARTBEAT, at, obj.string("type") ?: "bad-type")
        }
    }

    // ------------------------------------------------------------------
    // bandbox-lyrics
    // ------------------------------------------------------------------

    private fun handleLyrics(obj: JsonObject, at: Long): List<IncomingMessage> {
        return when (obj.string("type")) {
            "hello", "ping" -> listOf(
                reply(APP_LYRICS, "pong", at, "id" to obj.string("id").orEmpty())
            )
            "list" -> {
                val offset = obj.int("offset") ?: 0
                val names = lyricBackgrounds.keys.drop(offset.coerceAtLeast(0)).take(20)
                listOf(reply(APP_LYRICS, "list_result", at, "id" to obj.string("id"),
                    "names" to gson.toJsonTree(names).asJsonArray, "more" to (offset + names.size < lyricBackgrounds.size)))
            }
            "set_bg" -> {
                val name = obj.string("name").orEmpty()
                val id = obj.string("id").orEmpty()
                if (name !in lyricBackgrounds) return listOf(err(APP_LYRICS, id, "missing-lyrics", at))
                val colors = obj.get("colors")?.takeIf { it.isJsonArray }?.asJsonArray
                if (colors?.size() != 3) return listOf(err(APP_LYRICS, id, "bad-json", at))
                lyricBackgrounds[name] = colors.joinToString(",") { it.asString }
                listOf(reply(APP_LYRICS, "ack", at, "id" to id, "ok" to true, "name" to name))
            }
            "lyrics" -> listOf(
                reply(
                    APP_LYRICS, "ack", at,
                    "id" to obj.string("id").orEmpty(),
                    "ok" to true,
                    "name" to (obj.string("title").orEmpty())
                )
            ).also { obj.string("title")?.let { lyricBackgrounds.putIfAbsent(it, "") } }
            "chunk" -> handleLyricsChunk(obj, at)
            else -> unknownType(APP_LYRICS, at, obj.string("type") ?: "bad-type")
        }
    }

    private fun handleLyricsChunk(obj: JsonObject, at: Long): List<IncomingMessage> {
        val id = obj.string("id") ?: ""
        val seq = obj.int("seq")
        val total = obj.int("total")
        val title = obj.string("title").orEmpty()
        val data = obj.string("data").orEmpty()

        if (id.isEmpty() || seq == null || total == null || total <= 0 || seq < 0 || seq >= total) {
            return listOf(err(APP_LYRICS, id, "bad-seq", at))
        }

        val existing = lyricsSessions[id]
        if (existing == null) {
            lyricsSessions[id] = LyricsSession(id = id, title = title, total = total)
        } else {
            if (existing.total != total) {
                lyricsSessions.remove(id)
                return listOf(err(APP_LYRICS, id, "bad-seq", at))
            }
            if (seq != existing.expectedSeq) {
                lyricsSessions.remove(id)
                return listOf(err(APP_LYRICS, id, "bad-seq", at))
            }
        }

        val session = lyricsSessions.getValue(id)
        session.parts.add(data)
        session.expectedSeq = seq + 1

        val replies = mutableListOf<IncomingMessage>()
        replies += reply(
            APP_LYRICS, "progress", at,
            "id" to id,
            "received" to session.expectedSeq,
            "total" to total
        )
        if (session.expectedSeq >= total) {
            lyricBackgrounds.putIfAbsent(session.title, "")
            replies += reply(
                APP_LYRICS, "ack", at,
                "id" to id,
                "ok" to true,
                "name" to session.title
            )
            lyricsSessions.remove(id)
        }
        return replies
    }

    // ------------------------------------------------------------------
    // bandbox-otp
    // ------------------------------------------------------------------

    private fun handleOtp(obj: JsonObject, at: Long): List<IncomingMessage> {
        return when (obj.string("type")) {
            "hello", "ping" -> listOf(otpPong(obj.string("id").orEmpty(), at))
            "list_accounts" -> {
                val array = JsonArray()
                sampleAccounts().forEach { array.add(it) }
                listOf(
                    reply(
                        APP_OTP, "accounts", at,
                        "id" to obj.string("id").orEmpty(),
                        "accounts" to array,
                        "ts" to at
                    )
                )
            }
            "sync_delta" -> listOf(
                reply(
                    APP_OTP, "ack", at,
                    "id" to obj.string("id").orEmpty(),
                    "ok" to true,
                    "received" to (obj.arrayLen("upsert") + obj.arrayLen("remove"))
                )
            )
            "upsert_accounts" -> listOf(
                reply(
                    APP_OTP, "ack", at,
                    "id" to obj.string("id").orEmpty(),
                    "ok" to true,
                    "received" to obj.arrayLen("accounts")
                )
            )
            "remove_account" -> listOf(
                reply(
                    APP_OTP, "ack", at,
                    "id" to obj.string("id").orEmpty(),
                    "ok" to true,
                    "received" to obj.arrayLen("ids")
                )
            )
            "set_offset" -> {
                val raw = obj.int("offset") ?: 0
                otpOffsetSec = raw.coerceIn(-MAX_OFFSET_SEC, MAX_OFFSET_SEC)
                listOf(
                    reply(
                        APP_OTP, "ack", at,
                        "id" to obj.string("id").orEmpty(),
                        "ok" to true
                    )
                )
            }
            else -> unknownType(APP_OTP, at, obj.string("type") ?: "bad-type")
        }
    }

    private fun otpPong(id: String, at: Long): IncomingMessage = reply(
        APP_OTP, "pong", at,
        "id" to id,
        "accountsCount" to sampleAccounts().size,
        "timeOffsetSec" to otpOffsetSec,
        "time" to clock() / 1000L
    )

    private fun sampleAccounts(): List<JsonObject> {
        val createdAt = clock() / 1000L
        return listOf(
            sampleAccount(
                id = "mock-github",
                name = "lkjhg10576",
                issuer = "GitHub",
                secret = "JBSWY3DPEHPK3PXP",
                createdAt = createdAt
            ),
            sampleAccount(
                id = "mock-google",
                name = "bandbox",
                issuer = "Google",
                secret = "KRSXG5CTMVRXEZLU",
                createdAt = createdAt
            )
        )
    }

    private fun sampleAccount(
        id: String,
        name: String,
        issuer: String,
        secret: String,
        createdAt: Long
    ): JsonObject {
        val obj = JsonObject()
        obj.addProperty("id", id)
        obj.addProperty("name", name)
        obj.addProperty("issuer", issuer)
        obj.addProperty("secret", secret)
        obj.addProperty("type", "totp")
        obj.addProperty("algorithm", "SHA1")
        obj.addProperty("digits", 6)
        obj.addProperty("period", 30)
        obj.addProperty("counter", 0)
        obj.addProperty("createdAt", createdAt)
        obj.addProperty("counterModifiedAt", 0)
        return obj
    }

    // ------------------------------------------------------------------
    // bandbox-qr
    // ------------------------------------------------------------------

    private fun handleQr(obj: JsonObject, at: Long): List<IncomingMessage> {
        if (obj.string("type") != "qr_import") {
            return unknownType(APP_QR, at, obj.string("type") ?: "bad-type")
        }
        val id = obj.string("id").orEmpty()
        val text = obj.string("text")
        if (text.isNullOrEmpty()) {
            return listOf(reply(APP_QR, "qr_err", at, "id" to id, "reason" to "empty"))
        }
        val duplicate = qrTexts.contains(text)
        qrTexts.add(text)
        return listOf(
            reply(
                APP_QR, "qr_ack", at,
                "id" to id,
                "ok" to true,
                "duplicate" to duplicate
            )
        )
    }

    // ------------------------------------------------------------------
    // bandbox-note
    // ------------------------------------------------------------------

    private fun handleNote(obj: JsonObject, at: Long): List<IncomingMessage> {
        if (obj.string("type") != "note_push") {
            return unknownType(APP_NOTE, at, obj.string("type") ?: "bad-type")
        }
        val id = obj.string("id").orEmpty()
        val title = obj.string("title").orEmpty()
        val body = obj.string("body").orEmpty()
        val conflict = obj.string("conflict") ?: "rename"
        val resolution = noteStore.resolve(title, body, conflict, clock())
        return listOf(
            reply(
                APP_NOTE, "note_ack", at,
                "id" to id,
                "ok" to true,
                "name" to resolution.name,
                "overwritten" to resolution.overwritten
            )
        )
    }

    // ------------------------------------------------------------------
    // 小工具
    // ------------------------------------------------------------------

    private fun reply(
        app: String,
        type: String,
        at: Long,
        vararg payload: Pair<String, Any?>
    ): IncomingMessage {
        val obj = JsonObject()
        obj.addProperty("app", app)
        obj.addProperty("v", PROTOCOL_VERSION)
        obj.addProperty("type", type)
        for ((key, value) in payload) {
            when (value) {
                null -> Unit
                is String -> obj.addProperty(key, value)
                is Int -> obj.addProperty(key, value)
                is Long -> obj.addProperty(key, value)
                is Boolean -> obj.addProperty(key, value)
                is JsonArray -> obj.add(key, value)
                is JsonObject -> obj.add(key, value)
                else -> obj.addProperty(key, value.toString())
            }
        }
        return IncomingMessage(app = app, type = type, json = gson.toJson(obj), atMillis = at)
    }

    private fun err(app: String, id: String, reason: String, at: Long): IncomingMessage =
        reply(app, "err", at, "id" to id, "reason" to reason)

    private fun unknownType(app: String, at: Long, type: String): List<IncomingMessage> {
        logs?.add(LogDirection.SYS, app, "未知消息类型：$type")
        return emptyList()
    }

    private fun nextLatency(): Long = fixedLatencyMillis ?: (MIN_LATENCY_MS..MAX_LATENCY_MS).random()

    private data class LyricsSession(
        val id: String,
        val title: String,
        val total: Int
    ) {
        var expectedSeq: Int = 0
        val parts: MutableList<String> = mutableListOf()
    }

    companion object {
        const val APP_LYRICS = "bandbox-lyrics"
        const val APP_OTP = "bandbox-otp"
        const val APP_QR = "bandbox-qr"
        const val APP_NOTE = "bandbox-note"
        const val APP_HEARTBEAT = "bandbox-hb"
        const val PROTOCOL_VERSION = 1
        const val MOCK_RTT_MS = 42
        const val MIN_LATENCY_MS = 30L
        const val MAX_LATENCY_MS = 60L
        const val MAX_OFFSET_SEC = 300
    }
}

/**
 * 手环侧便签文件名表（纯逻辑，可单测）。
 *
 * 规则对齐 `src/utils/noteBridge.js` 的 `resolveUniqueTitle`：
 * - rename：base → base (2) → base (3) …（最多 99），超限改用 `-<4 位 base36 时间>`；
 * - overwrite：始终用 base，并回报是否覆盖了已有文件。
 * 文件名维护在内存 [LinkedHashSet] 中，不落盘。
 */
class MockNoteStore {

    private val names = LinkedHashSet<String>()

    /** 已保存的文件名（按保存顺序），只读视图。 */
    val savedNames: List<String> get() = names.toList()

    fun resolve(title: String, body: String, conflict: String, nowMillis: Long): MockNoteResolution {
        val base = normalizeTitle(title).ifEmpty { deriveTitle(title, body) }
        if (conflict == "overwrite") {
            val overwritten = names.contains(base)
            names.add(base)
            return MockNoteResolution(base, overwritten)
        }
        val name = uniqueRename(base, nowMillis)
        names.add(name)
        return MockNoteResolution(name, overwritten = false)
    }

    private fun uniqueRename(base: String, nowMillis: Long): String {
        if (!names.contains(base)) return base
        var n = 2
        while (n <= 99) {
            val suffix = " ($n)"
            val headMax = maxOf(1, MAX_TITLE_LEN - suffix.length)
            val head = normalizeTitle(base.take(headMax)).ifEmpty { "便签" }
            val candidate = head + suffix
            if (!names.contains(candidate)) return candidate
            n++
        }
        val tail = "-" + nowMillis.toString(36).takeLast(4)
        val headMax = maxOf(1, MAX_TITLE_LEN - tail.length)
        val head = normalizeTitle(base.take(headMax)).ifEmpty { "便签" }
        return head + tail
    }

    fun normalizeTitle(value: String?): String = cleanTitleText(value).take(MAX_TITLE_LEN)

    fun deriveTitle(title: String?, body: String?): String {
        val direct = normalizeTitle(title)
        if (direct.isNotEmpty()) return direct
        val normalizedBody = (body ?: "").replace(Regex("\r\n?"), "\n")
        val firstLine = normalizedBody.split('\n')
            .map { normalizeTitle(it) }
            .firstOrNull { it.isNotEmpty() }
        return firstLine ?: "手机便签"
    }

    private fun cleanTitleText(value: String?): String =
        (value ?: "")
            .replace(Regex("[\\\\/:*?\"<>|]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    companion object {
        const val MAX_TITLE_LEN = 24
    }
}

/** 便签落盘结果。 */
data class MockNoteResolution(
    val name: String,
    val overwritten: Boolean
)

// ------------------------------------------------------------------
// Gson JsonObject 便捷读取扩展（仅本文件使用）
// ------------------------------------------------------------------

private fun JsonObject.string(key: String): String? {
    if (!has(key)) return null
    val element = get(key)
    return if (element.isJsonPrimitive && element.asJsonPrimitive.isString) element.asString else null
}

private fun JsonObject.int(key: String): Int? {
    if (!has(key)) return null
    val element = get(key)
    if (!element.isJsonPrimitive || !element.asJsonPrimitive.isNumber) return null
    return try {
        element.asLong.toInt()
    } catch (_: NumberFormatException) {
        null
    }
}

private fun JsonObject.arrayLen(key: String): Int {
    if (!has(key)) return 0
    val element = get(key)
    return if (element.isJsonArray) element.asJsonArray.size() else 0
}
