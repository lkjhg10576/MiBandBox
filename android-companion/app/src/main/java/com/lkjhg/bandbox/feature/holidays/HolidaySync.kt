package com.lkjhg.bandbox.feature.holidays

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.lkjhg.bandbox.core.log.LogBus
import com.lkjhg.bandbox.core.log.LogDirection
import com.lkjhg.bandbox.core.transport.CompanionClient
import com.lkjhg.bandbox.core.transport.ConnectionState
import com.lkjhg.bandbox.core.transport.HeartbeatState
import com.lkjhg.bandbox.core.transport.IncomingMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.time.YearMonth
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicLong

/** 一次设备连接对应一个会话。蓝牙已连时预取，等快应用有心跳再发，不主动唤醒手环。 */
class HolidaySync(
    private val client: CompanionClient,
    private val loadHolidays: suspend (YearMonth) -> Map<YearMonth, List<HolidayDay>>,
    private val logs: LogBus? = null,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val todayMonth: () -> YearMonth = { YearMonth.now(CHINA_ZONE) },
    private val ackTimeoutMillis: Long = 3_000L,
    private val maxSendAttempts: Int = 3,
    private val retryDelayMillis: Long = 1_500L,
    private val maxFetchAttempts: Int = 2,
    private val fetchRetryDelayMillis: Long = 3_000L,
) {
    private var observer: Job? = null

    @Synchronized
    fun start() {
        if (observer?.isActive == true) return
        observer = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var session: Job? = null
            client.connection.collect { state ->
                // 不等待旧 HTTP 请求返回，新连接可以立即预取。
                session?.cancel()
                session = if (state == ConnectionState.CONNECTED) launch { connected() } else null
            }
        }
    }

    @Synchronized
    fun stop() {
        observer?.cancel()
        observer = null
    }

    private suspend fun connected() = coroutineScope {
        val initialMonth = todayMonth()
        val preload = async { fetch(initialMonth) }
        var reuse = true
        var push: Job? = null
        // 除去每次 pong 都变化的 RTT/时间戳，只在可达性变化或跨月时处理。
        client.heartbeat.map { it.state to todayMonth() }.distinctUntilChanged().collect { (state, month) ->
            push?.cancel()
            if (state == HeartbeatState.SILENT || month != initialMonth) {
                preload.cancel()
                reuse = false
            }
            if (state != HeartbeatState.RESPONSIVE) return@collect

            val first = if (reuse) preload else null
            reuse = false
            push = launch {
                val data = first?.await()?.takeIf { it.isNotEmpty() } ?: fetch(month)
                ensureActive()
                if (month != todayMonth() || data.isEmpty()) return@launch
                val id = generateId()
                val frame = encodeSync(id, data) ?: return@launch
                sendWithAck(id, frame)
            }
        }
    }

    private suspend fun fetch(month: YearMonth): Map<YearMonth, List<HolidayDay>> {
        for (attempt in 1..maxFetchAttempts) {
            try {
                val days = loadHolidays(month)
                currentCoroutineContext().ensureActive()
                return days
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                if (attempt < maxFetchAttempts) delay(fetchRetryDelayMillis)
            }
        }
        return emptyMap()
    }

    private suspend fun sendWithAck(id: String, frame: String) = coroutineScope {
        // 先订阅再发送，既能接住同步返回的 ACK，也能接住同一 id 重试间隔内的迟到回执。
        val ack = async(start = CoroutineStart.UNDISPATCHED) {
            client.incoming.first { parseAckId(it) == id }
        }
        try {
            for (attempt in 1..maxSendAttempts) {
                ensureActive()
                if (client.connection.value != ConnectionState.CONNECTED ||
                    client.heartbeat.value.state != HeartbeatState.RESPONSIVE) return@coroutineScope
                val ok = try {
                    client.send(APP_ID, frame).ok
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    false
                }
                val wait = (if (ok) ackTimeoutMillis else 0L) +
                    (if (attempt < maxSendAttempts) retryDelayMillis else 0L)
                if (ack.isCompleted || withTimeoutOrNull(wait) { ack.await() } != null) return@coroutineScope
            }
            logs?.add(LogDirection.SYS, APP_ID, "节假日同步未确认")
        } finally {
            ack.cancel()
        }
    }

    companion object {
        const val APP_ID = "bandbox-holiday"
        const val TYPE_ACK = "ack"
        private val CHINA_ZONE = ZoneId.of("Asia/Shanghai")
        private val sequence = AtomicLong()
        private val validLabel = Regex("[一-龥、]{1,10}")
        private val validId = Regex("[A-Za-z0-9_.:-]{1,48}")
        fun isValidId(id: String) = validId.matches(id)
        fun generateId(nowMillis: Long = System.currentTimeMillis()) =
            "hol-${nowMillis.toString(36)}-${sequence.incrementAndGet().toString(36)}"

        /** 仅传休假和补班。[] 表示可信空月，缺少整月表示没有可靠数据。 */
        fun encodeSync(id: String, months: Map<YearMonth, List<HolidayDay>>): String? {
            if (!isValidId(id) || months.size !in 1..3) return null
            val payload = JsonObject()
            for ((month, days) in months.toSortedMap()) {
                if (month.year !in 2000..2099 ||
                    days.any { it.day !in 1..month.lengthOfMonth() || !validLabel.matches(it.name.trim()) } ||
                    days.distinctBy { it.day }.size != days.size) continue
                val rows = JsonArray()
                for (day in days.sortedBy { it.day }) {
                    rows.add(JsonArray().apply {
                        add(if (day.work) -day.day else day.day)
                        add(day.name.trim())
                    })
                }
                payload.add(month.toString(), rows)
            }
            if (payload.size() == 0) return null
            val keys = payload.keySet()
            if (YearMonth.parse(keys.last()) > YearMonth.parse(keys.first()).plusMonths(2)) return null
            return JsonObject().apply {
                addProperty("app", APP_ID)
                addProperty("v", 1)
                addProperty("type", "sync")
                addProperty("id", id)
                add("months", payload)
            }.toString()
        }

        fun parseAckId(msg: IncomingMessage): String? {
            if (msg.app != APP_ID || msg.type != TYPE_ACK) return null
            return runCatching {
                val obj = JsonParser.parseString(msg.json).asJsonObject
                if (obj["app"].asString != APP_ID || obj["type"].asString != TYPE_ACK ||
                    obj["v"].toString() != "1" || !obj["id"].asJsonPrimitive.isString) return null
                obj["id"].asString.takeIf(::isValidId)
            }.getOrNull()
        }
    }
}
