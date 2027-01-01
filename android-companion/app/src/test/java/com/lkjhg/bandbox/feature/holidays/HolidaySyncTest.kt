package com.lkjhg.bandbox.feature.holidays

import com.google.gson.JsonParser
import com.lkjhg.bandbox.core.transport.CompanionClient
import com.lkjhg.bandbox.core.transport.ConnectedDevice
import com.lkjhg.bandbox.core.transport.ConnectionState
import com.lkjhg.bandbox.core.transport.HeartbeatSnapshot
import com.lkjhg.bandbox.core.transport.HeartbeatState
import com.lkjhg.bandbox.core.transport.IncomingMessage
import com.lkjhg.bandbox.core.transport.SendResult
import com.lkjhg.bandbox.core.transport.TransportStats
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.time.YearMonth
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * [HolidaySync] 纯 JVM 单测：连接预取、首个可达心跳推送、SILENT→RESPONSIVE 重拉、
 * ACK 匹配与快速回包、有界重试、断开取消与旧连接隔离、切月跨年处理与线格式编码。
 */
class HolidaySyncTest {

    private class FakeClient(
        initialConnection: ConnectionState = ConnectionState.DISCONNECTED,
        initialHeartbeat: HeartbeatState = HeartbeatState.UNKNOWN,
    ) : CompanionClient {
        override val connection = MutableStateFlow(initialConnection)
        override val device = MutableStateFlow<ConnectedDevice?>(null)
        override val stats = MutableStateFlow(TransportStats(0, 0, null))
        private val _incoming = MutableSharedFlow<IncomingMessage>(extraBufferCapacity = 32)
        override val incoming: SharedFlow<IncomingMessage> = _incoming.asSharedFlow()
        override val heartbeat = MutableStateFlow(HeartbeatSnapshot(state = initialHeartbeat))
        override val failureReason = MutableStateFlow<String?>(null)
        override val reconnectAttempt = MutableStateFlow(0)
        override val reconnectExhausted = MutableStateFlow(false)

        val sent = CopyOnWriteArrayList<Pair<String, String>>()
        val launchCount = AtomicInteger(0)
        val probeCount = AtomicInteger(0)
        private val pongClock = AtomicLong(1L)

        @Volatile
        var onSend: suspend (app: String, json: String) -> SendResult = { app, json ->
            ackFor(json)?.let { emitIncoming(it) }
            SendResult(ok = true)
        }

        override suspend fun send(app: String, json: String): SendResult {
            sent += app to json
            return onSend(app, json)
        }

        override suspend fun probeLink(timeoutMillis: Long): Boolean {
            probeCount.incrementAndGet()
            return true
        }

        override suspend fun ensureConnected(timeoutMillis: Long): Boolean =
            connection.value == ConnectionState.CONNECTED

        override suspend fun launchWatchApp(uri: String): SendResult {
            launchCount.incrementAndGet()
            return SendResult(ok = true)
        }

        override fun start() = Unit
        override fun stop() = Unit
        override fun restart() = Unit

        fun emitHeartbeat(state: HeartbeatState) {
            heartbeat.value = HeartbeatSnapshot(
                state = state,
                rttMs = if (state == HeartbeatState.RESPONSIVE) 42 else null,
                lastPongAtMillis = pongClock.incrementAndGet(),
                consecutiveMisses = if (state == HeartbeatState.SILENT) 3 else 0,
            )
        }

        suspend fun emitIncoming(msg: IncomingMessage) {
            _incoming.emit(msg)
        }

        fun ackFor(json: String): IncomingMessage? {
            val obj = JsonParser.parseString(json).asJsonObject
            val id = obj.get("id")?.asString ?: return null
            return IncomingMessage(
                app = HolidaySync.APP_ID,
                type = HolidaySync.TYPE_ACK,
                json = """{"app":"bandbox-holiday","v":1,"type":"ack","id":"$id"}""",
                atMillis = 1L,
            )
        }

        fun syncIds(): List<String> = sent
            .filter { it.first == HolidaySync.APP_ID }
            .map { JsonParser.parseString(it.second).asJsonObject.get("id").asString }
    }

    private suspend fun awaitTrue(timeoutMs: Long = 2_000L, condition: () -> Boolean) {
        withTimeout(timeoutMs) {
            while (!condition()) {
                delay(10L)
            }
        }
    }

    private fun sampleMonths(center: YearMonth): Map<YearMonth, List<HolidayDay>> = linkedMapOf(
        center to listOf(
            HolidayDay(day = 10, name = "国庆节", work = true),
            HolidayDay(day = 1, name = "国庆节", work = false),
        ),
        center.plusMonths(1) to emptyList(),
    )

    @Test
    fun `encodeSync orders months and days and encodes rest positive work negative`() {
        val input = linkedMapOf(
            YearMonth.of(2027, 1) to listOf(
                HolidayDay(31, "春节", true), HolidayDay(2, "元旦", false),
                HolidayDay(1, " 元旦 ", false), HolidayDay(3, "元旦", false),
            ),
            YearMonth.of(2026, 12) to emptyList(),
            YearMonth.of(2026, 11) to emptyList(),
        )
        val json = HolidaySync.encodeSync("hol-test-1", input)
        assertNotNull(json)
        assertEquals(
            """{"app":"bandbox-holiday","v":1,"type":"sync","id":"hol-test-1","months":{"2026-11":[],"2026-12":[],"2027-01":[[1,"元旦"],[2,"元旦"],[3,"元旦"],[-31,"春节"]]}}""",
            json,
        )
        input.remove(YearMonth.of(2026, 11))
        input[YearMonth.of(2026, 10)] = emptyList()
        assertNull(HolidaySync.encodeSync("hol-test-1", input))
    }

    @Test
    fun `encodeSync rejects empty map invalid id and skips corrupted months`() {
        assertNull(HolidaySync.encodeSync("hol-1", emptyMap()))
        assertNull(HolidaySync.encodeSync("", sampleMonths(YearMonth.of(2026, 10))))
        assertNull(HolidaySync.encodeSync("a".repeat(49), sampleMonths(YearMonth.of(2026, 10))))
        assertNull(HolidaySync.encodeSync("hol bad", sampleMonths(YearMonth.of(2026, 10))))
        assertNull(HolidaySync.encodeSync("hol-中文", sampleMonths(YearMonth.of(2026, 10))))

        val onlyCorrupted = mapOf(
            YearMonth.of(2026, 2) to listOf(HolidayDay(30, "异常", false)),
            YearMonth.of(2026, 3) to listOf(HolidayDay(1, "  ", false)),
        )
        assertNull(HolidaySync.encodeSync("hol-1", onlyCorrupted))

        val mixed = linkedMapOf(
            YearMonth.of(2026, 2) to listOf(HolidayDay(30, "异常", false)),
            YearMonth.of(2026, 11) to emptyList(),
            YearMonth.of(2026, 12) to listOf(HolidayDay(1, "示例", false)),
        )
        assertEquals(
            """{"app":"bandbox-holiday","v":1,"type":"sync","id":"hol-2","months":{"2026-11":[],"2026-12":[[1,"示例"]]}}""",
            HolidaySync.encodeSync("hol-2", mixed),
        )
    }

    @Test
    fun `parseAckId validates envelope version type and id`() {
        val valid = IncomingMessage(
            app = "bandbox-holiday",
            type = "ack",
            json = """{"app":"bandbox-holiday","v":1,"type":"ack","id":"hol-abc-123"}""",
            atMillis = 1L,
        )
        assertEquals("hol-abc-123", HolidaySync.parseAckId(valid))
        assertNull(HolidaySync.parseAckId(valid.copy(app = "bandbox-feed")))
        assertNull(HolidaySync.parseAckId(valid.copy(json = """{"app":"bandbox-holiday","v":2,"type":"ack","id":"hol-1"}""")))
        assertNull(HolidaySync.parseAckId(valid.copy(json = """{"app":"bandbox-holiday","v":"1","type":"ack","id":"hol-1"}""")))
        assertNull(HolidaySync.parseAckId(valid.copy(json = """{"app":"bandbox-holiday","v":1.5,"type":"ack","id":"hol-1"}""")))
        assertNull(HolidaySync.parseAckId(valid.copy(json = """{"app":"bandbox-holiday","v":1,"type":"sync","id":"hol-1"}""")))
        assertNull(HolidaySync.parseAckId(valid.copy(json = """{"app":"bandbox-holiday","v":1,"type":"ack","id":"${"x".repeat(49)}"}""")))
        assertNull(HolidaySync.parseAckId(valid.copy(json = "{bad json")))
    }

    @Test
    fun `generateId stays unique printable ascii within 48 chars`() {
        val ids = (1..50).map { HolidaySync.generateId(nowMillis = 1_798_732_800_000L) }
        assertEquals(ids.size, ids.toSet().size)
        assertTrue(ids.all { HolidaySync.isValidId(it) })
    }

    @Test
    fun `connect prefetches once pushes on first responsive heartbeat and does not resend or wake`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val client = FakeClient()
            val fetches = CopyOnWriteArrayList<YearMonth>()
            val sync = HolidaySync(
                client = client,
                loadHolidays = { center ->
                    fetches += center
                    sampleMonths(center)
                },
                scope = scope,
                todayMonth = { YearMonth.of(2026, 12) },
                ackTimeoutMillis = 200L,
                retryDelayMillis = 20L,
            )
            sync.start()

            client.connection.value = ConnectionState.CONNECTED
            awaitTrue { fetches.size == 1 }
            delay(80L)
            assertTrue("手环未可达前不应发送", client.sent.isEmpty())
            assertEquals(0, client.launchCount.get())
            assertEquals(0, client.probeCount.get())

            client.emitHeartbeat(HeartbeatState.RESPONSIVE)
            awaitTrue { client.sent.size == 1 }
            assertEquals(listOf(YearMonth.of(2026, 12)), fetches)

            // 后续同月心跳不得重取或重发
            client.emitHeartbeat(HeartbeatState.RESPONSIVE)
            client.emitHeartbeat(HeartbeatState.RESPONSIVE)
            delay(100L)
            assertEquals(1, fetches.size)
            assertEquals(1, client.sent.size)
            assertEquals(0, client.launchCount.get())
            assertEquals(0, client.probeCount.get())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `responsive arriving during inflight prefetch reuses single fetch`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val client = FakeClient()
            val fetchStarted = CompletableDeferred<Unit>()
            val releaseFetch = CompletableDeferred<Map<YearMonth, List<HolidayDay>>>()
            val fetchCount = AtomicInteger(0)
            val sync = HolidaySync(
                client = client,
                loadHolidays = {
                    fetchCount.incrementAndGet()
                    fetchStarted.complete(Unit)
                    releaseFetch.await()
                },
                scope = scope,
                todayMonth = { YearMonth.of(2026, 10) },
            )
            sync.start()

            client.connection.value = ConnectionState.CONNECTED
            fetchStarted.await()
            client.emitHeartbeat(HeartbeatState.RESPONSIVE)
            delay(50L)
            assertEquals(1, fetchCount.get())
            assertTrue(client.sent.isEmpty())

            releaseFetch.complete(sampleMonths(YearMonth.of(2026, 10)))
            awaitTrue { client.sent.size == 1 }
            assertEquals(1, fetchCount.get())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `silent to responsive refetches and pushes fresh id`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val client = FakeClient()
            val fetchCount = AtomicInteger(0)
            val sync = HolidaySync(
                client = client,
                loadHolidays = { center ->
                    fetchCount.incrementAndGet()
                    sampleMonths(center)
                },
                scope = scope,
                todayMonth = { YearMonth.of(2026, 10) },
            )
            sync.start()

            client.connection.value = ConnectionState.CONNECTED
            client.emitHeartbeat(HeartbeatState.RESPONSIVE)
            awaitTrue { client.sent.size == 1 }
            assertEquals(1, fetchCount.get())

            client.emitHeartbeat(HeartbeatState.SILENT)
            client.emitHeartbeat(HeartbeatState.SILENT)
            delay(80L)
            assertEquals(1, fetchCount.get())
            assertEquals(1, client.sent.size)

            client.emitHeartbeat(HeartbeatState.RESPONSIVE)
            awaitTrue { client.sent.size == 2 }
            assertEquals(2, fetchCount.get())
            val ids = client.syncIds()
            assertNotEquals(ids[0], ids[1])
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `fast synchronous ack inside send is not missed`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val client = FakeClient()
            client.onSend = { _, json ->
                client.ackFor(json)?.let { client.emitIncoming(it) }
                SendResult(ok = true)
            }
            val sync = HolidaySync(
                client = client,
                loadHolidays = { center -> sampleMonths(center) },
                scope = scope,
                todayMonth = { YearMonth.of(2026, 10) },
                ackTimeoutMillis = 200L,
                maxSendAttempts = 3,
                retryDelayMillis = 20L,
            )
            sync.start()

            client.connection.value = ConnectionState.CONNECTED
            client.emitHeartbeat(HeartbeatState.RESPONSIVE)
            awaitTrue { client.sent.size == 1 }
            delay(150L)
            assertEquals("快速回包应一次确认不重发", 1, client.sent.size)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `lost ack retries bounded with same id and stops until silent to responsive`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val client = FakeClient()
            client.onSend = { _, _ -> SendResult(ok = true) }
            val sync = HolidaySync(
                client = client,
                loadHolidays = { center -> sampleMonths(center) },
                scope = scope,
                todayMonth = { YearMonth.of(2026, 10) },
                ackTimeoutMillis = 40L,
                maxSendAttempts = 3,
                retryDelayMillis = 15L,
            )
            sync.start()

            client.connection.value = ConnectionState.CONNECTED
            client.emitHeartbeat(HeartbeatState.RESPONSIVE)
            awaitTrue { client.sent.size == 3 }
            delay(120L)
            assertEquals(3, client.sent.size)
            assertEquals(1, client.syncIds().toSet().size)

            // 心跳保持 RESPONSIVE 不得再重发
            client.emitHeartbeat(HeartbeatState.RESPONSIVE)
            delay(100L)
            assertEquals(3, client.sent.size)

            // 手环重新上线后应重新拉取并推送新 id
            client.onSend = { _, json ->
                client.ackFor(json)?.let { client.emitIncoming(it) }
                SendResult(ok = true)
            }
            client.emitHeartbeat(HeartbeatState.SILENT)
            delay(50L)
            client.emitHeartbeat(HeartbeatState.RESPONSIVE)
            awaitTrue { client.sent.size == 4 }
            assertNotEquals(client.syncIds()[0], client.syncIds()[3])
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `late ack during retry delay prevents duplicate resend`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val client = FakeClient()
            client.onSend = { _, json ->
                val ack = client.ackFor(json)
                scope.launch {
                    delay(80L)
                    ack?.let { client.emitIncoming(it) }
                }
                SendResult(ok = true)
            }
            val sync = HolidaySync(
                client = client,
                loadHolidays = { center -> sampleMonths(center) },
                scope = scope,
                todayMonth = { YearMonth.of(2026, 10) },
                ackTimeoutMillis = 40L,
                maxSendAttempts = 3,
                retryDelayMillis = 160L,
            )
            sync.start()

            client.connection.value = ConnectionState.CONNECTED
            client.emitHeartbeat(HeartbeatState.RESPONSIVE)
            delay(300L)
            assertEquals("退避期间收到迟到 ACK 不应再次发送", 1, client.sent.size)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `wrong ack id is ignored and send failure retries bounded`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val client = FakeClient()
            val sendCalls = AtomicInteger(0)
            client.onSend = { _, json ->
                val n = sendCalls.incrementAndGet()
                if (n == 1) {
                    client.emitIncoming(
                        IncomingMessage(
                            app = HolidaySync.APP_ID,
                            type = HolidaySync.TYPE_ACK,
                            json = """{"app":"bandbox-holiday","v":1,"type":"ack","id":"wrong-id"}""",
                            atMillis = 1L,
                        ),
                    )
                    SendResult(ok = true)
                } else {
                    client.ackFor(json)?.let { client.emitIncoming(it) }
                    SendResult(ok = true)
                }
            }
            val sync = HolidaySync(
                client = client,
                loadHolidays = { center -> sampleMonths(center) },
                scope = scope,
                todayMonth = { YearMonth.of(2026, 10) },
                ackTimeoutMillis = 40L,
                maxSendAttempts = 3,
                retryDelayMillis = 15L,
            )
            sync.start()

            client.connection.value = ConnectionState.CONNECTED
            client.emitHeartbeat(HeartbeatState.RESPONSIVE)
            awaitTrue { client.sent.size == 2 }
            delay(100L)
            assertEquals(2, client.sent.size)

            // send 持续失败也应有界停止（前阶段 2 次 + 本阶段 maxSendAttempts 3 次 = 5 次）
            client.onSend = { _, _ -> SendResult(ok = false, error = "ble-busy") }
            client.emitHeartbeat(HeartbeatState.SILENT)
            delay(50L)
            client.emitHeartbeat(HeartbeatState.RESPONSIVE)
            awaitTrue { client.sent.size == 5 }
            delay(120L)
            assertEquals(5, client.sent.size)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `empty map is never sent and single empty trustworthy month is sent`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val client = FakeClient()
            var nextResult: Map<YearMonth, List<HolidayDay>> = emptyMap()
            val fetches = AtomicInteger(0)
            val sync = HolidaySync(
                client = client,
                loadHolidays = {
                    fetches.incrementAndGet()
                    nextResult
                },
                scope = scope,
                todayMonth = { YearMonth.of(2026, 11) },
            )
            sync.start()

            client.connection.value = ConnectionState.CONNECTED
            awaitTrue { fetches.get() == 1 }
            // 等首轮预取收尾，确保随后 RESPONSIVE 走「首轮空结果后再试一次」分支
            delay(50L)
            client.emitHeartbeat(HeartbeatState.RESPONSIVE)
            awaitTrue { fetches.get() == 2 }
            delay(80L)
            assertTrue("空 map 不得发送", client.sent.isEmpty())

            // 后续心跳不无限重试
            client.emitHeartbeat(HeartbeatState.RESPONSIVE)
            delay(60L)
            assertEquals(2, fetches.get())
            assertTrue(client.sent.isEmpty())

            // 可信但当月无休假（{"2026-11":[]}）不是空 map，应当发送
            nextResult = mapOf(YearMonth.of(2026, 11) to emptyList())
            client.emitHeartbeat(HeartbeatState.SILENT)
            delay(50L)
            client.emitHeartbeat(HeartbeatState.RESPONSIVE)
            awaitTrue { client.sent.size == 1 }
            val months = JsonParser.parseString(client.sent[0].second).asJsonObject.getAsJsonObject("months")
            assertEquals(1, months.size())
            assertEquals(0, months.getAsJsonArray("2026-11").size())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `fetch exception retries bounded and recovers`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val client = FakeClient()
            val attempts = AtomicInteger(0)
            val sync = HolidaySync(
                client = client,
                loadHolidays = { center ->
                    if (attempts.incrementAndGet() == 1) throw IOException("offline")
                    sampleMonths(center)
                },
                scope = scope,
                todayMonth = { YearMonth.of(2026, 10) },
                maxFetchAttempts = 3,
                fetchRetryDelayMillis = 15L,
            )
            sync.start()

            client.connection.value = ConnectionState.CONNECTED
            client.emitHeartbeat(HeartbeatState.RESPONSIVE)
            awaitTrue { client.sent.size == 1 }
            assertEquals(2, attempts.get())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `disconnect cancels inflight work and stale fetch does not block or leak into new connection`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val staleReturn = CompletableDeferred<Map<YearMonth, List<HolidayDay>>>()
        try {
            val client = FakeClient()
            val firstStarted = CompletableDeferred<Unit>()
            val firstCancelled = CompletableDeferred<Unit>()
            val fetchCalls = AtomicInteger(0)

            val sync = HolidaySync(
                client = client,
                loadHolidays = { center ->
                    val call = fetchCalls.incrementAndGet()
                    if (call == 1) {
                        firstStarted.complete(Unit)
                        try {
                            awaitTrue(timeoutMs = 2_000L) { false }
                        } catch (e: CancellationException) {
                            firstCancelled.complete(Unit)
                            throw e
                        }
                        emptyMap()
                    } else if (call == 2) {
                        // 模拟阻塞 I/O 不响应取消，仍不得阻塞或污染下一条连接
                        withContext(NonCancellable) { staleReturn.await() }
                    } else {
                        mapOf(YearMonth.of(2027, 1) to listOf(HolidayDay(1, "元旦", false)))
                    }
                },
                scope = scope,
                todayMonth = { YearMonth.of(2026, 12) },
            )
            sync.start()

            client.connection.value = ConnectionState.CONNECTED
            firstStarted.await()
            client.connection.value = ConnectionState.DISCONNECTED
            firstCancelled.await()
            assertTrue(client.sent.isEmpty())

            // 第二次连接：先挂住旧 fetch，断开后立刻重连，第三次连接应不被阻塞且只发送新数据
            client.connection.value = ConnectionState.CONNECTED
            awaitTrue { fetchCalls.get() == 2 }
            client.connection.value = ConnectionState.DISCONNECTED
            delay(50L)
            client.connection.value = ConnectionState.CONNECTED
            client.emitHeartbeat(HeartbeatState.RESPONSIVE)
            awaitTrue { client.sent.size == 1 }
            assertEquals(3, fetchCalls.get())

            // 旧连接遗留 fetch 此刻返回，也不得再发第二帧
            staleReturn.complete(mapOf(YearMonth.of(2026, 10) to listOf(HolidayDay(1, "旧数据", false))))
            delay(100L)
            assertEquals(1, client.sent.size)
            assertTrue(client.sent[0].second.contains("2027-01"))
            assertFalse(client.sent[0].second.contains("旧数据"))
        } finally {
            staleReturn.complete(emptyMap())
            scope.cancel()
        }
    }

    @Test
    fun `month and year rollover refetches and pushes while connected`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val client = FakeClient()
            var currentMonth = YearMonth.of(2026, 12)
            val fetches = CopyOnWriteArrayList<YearMonth>()
            val sync = HolidaySync(
                client = client,
                loadHolidays = { center ->
                    fetches += center
                    sampleMonths(center)
                },
                scope = scope,
                todayMonth = { currentMonth },
            )
            sync.start()

            client.connection.value = ConnectionState.CONNECTED
            client.emitHeartbeat(HeartbeatState.RESPONSIVE)
            awaitTrue { client.sent.size == 1 }
            assertEquals(listOf(YearMonth.of(2026, 12)), fetches)

            // 跨年切月：2026-12 -> 2027-01
            currentMonth = YearMonth.of(2027, 1)
            client.emitHeartbeat(HeartbeatState.RESPONSIVE)
            awaitTrue { client.sent.size == 2 }
            assertEquals(listOf(YearMonth.of(2026, 12), YearMonth.of(2027, 1)), fetches)

            // 新月后续心跳不重发
            client.emitHeartbeat(HeartbeatState.RESPONSIVE)
            delay(80L)
            assertEquals(2, fetches.size)
            assertEquals(2, client.sent.size)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `rollover between prefetch and first responsive refetches new month`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val client = FakeClient()
            var currentMonth = YearMonth.of(2026, 12)
            val fetches = CopyOnWriteArrayList<YearMonth>()
            val sync = HolidaySync(
                client = client,
                loadHolidays = { center ->
                    fetches += center
                    sampleMonths(center)
                },
                scope = scope,
                todayMonth = { currentMonth },
            )
            sync.start()

            client.connection.value = ConnectionState.CONNECTED
            awaitTrue { fetches.size == 1 }
            assertEquals(YearMonth.of(2026, 12), fetches[0])

            currentMonth = YearMonth.of(2027, 1)
            client.emitHeartbeat(HeartbeatState.RESPONSIVE)
            awaitTrue { client.sent.size == 1 }
            assertEquals(listOf(YearMonth.of(2026, 12), YearMonth.of(2027, 1)), fetches)
            assertTrue(client.sent[0].second.contains("2027-01"))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `stop cancels subscription and ignores subsequent connections`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val client = FakeClient()
            val fetches = AtomicInteger(0)
            val sync = HolidaySync(
                client = client,
                loadHolidays = { center ->
                    fetches.incrementAndGet()
                    sampleMonths(center)
                },
                scope = scope,
                todayMonth = { YearMonth.of(2026, 12) },
            )
            sync.start()
            sync.stop()

            client.connection.value = ConnectionState.CONNECTED
            client.emitHeartbeat(HeartbeatState.RESPONSIVE)
            delay(80L)
            assertEquals(0, fetches.get())
            assertTrue(client.sent.isEmpty())
        } finally {
            scope.cancel()
        }
    }
}
