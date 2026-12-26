package com.lkjhg.bandbox.core.transport

import com.google.gson.JsonParser
import com.lkjhg.bandbox.core.log.InMemoryLogBus
import com.lkjhg.bandbox.core.settings.SettingsStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [WearCompanionClient] 双向心跳单测：
 * - ping → pong 往返成功写下 RTT / RESPONSIVE；
 * - 只发不收时降级为 SILENT，但**不**触发重连（手环应用未运行 ≠ 蓝牙断开）；
 * - [CompanionClient.probeLink] 同步返回 pong 结果；
 * - 手环页面发来的 ping 由客户端统一回 pong（任意页面都可用）。
 */
class WearCompanionClientHeartbeatTest {

    /** 可编排的假传输：按配置对 ping / hello 回 pong。 */
    private class PongTransport(
        private val respondToPing: Boolean = true,
        private val respondToHello: Boolean = true,
    ) : WearTransport {
        override val connection: MutableStateFlow<ConnectionState> =
            MutableStateFlow(ConnectionState.DISCONNECTED)
        override val device: MutableStateFlow<ConnectedDevice?> = MutableStateFlow(null)
        override val rttMs: MutableStateFlow<Int?> = MutableStateFlow(null)
        override val incoming: MutableSharedFlow<IncomingMessage> =
            MutableSharedFlow(extraBufferCapacity = 64)

        // worker 线程发送与测试线程轮询并发读写，必须线程安全
        val sent = java.util.concurrent.CopyOnWriteArrayList<Pair<String, String>>()

        override suspend fun start() {
            connection.value = ConnectionState.CONNECTED
            device.value = ConnectedDevice(name = "假手环", versionName = "0.2.0")
        }

        override fun stop() {
            connection.value = ConnectionState.DISCONNECTED
            device.value = null
        }

        override suspend fun send(app: String, json: String): SendResult {
            sent.add(app to json)
            if (connection.value != ConnectionState.CONNECTED) {
                return SendResult(ok = false, error = TransportErrorText.NOT_CONNECTED)
            }
            val obj = JsonParser.parseString(json).asJsonObject
            val type = obj.get("type")?.takeIf { it.isJsonPrimitive }?.asString
            val id = obj.get("id")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
            val reply = (type == "ping" && respondToPing) || (type == "hello" && respondToHello)
            if (reply) {
                val pong = """{"app":"$app","v":1,"type":"pong","id":"$id"}"""
                incoming.emit(IncomingMessage(app = app, type = "pong", json = pong, atMillis = 1L))
            }
            return SendResult(ok = true)
        }
    }

    private class FakeSettingsStore : SettingsStore {
        override val keepAlive: StateFlow<Boolean> = MutableStateFlow(false)
        override val transportMode: StateFlow<String> = MutableStateFlow(WearCompanionClient.MODE_MOCK)
        override val autoLaunchWatch: StateFlow<Boolean> = MutableStateFlow(true)
        override fun setKeepAlive(value: Boolean) = Unit
        override fun setTransportMode(mode: String) = Unit
        override fun setAutoLaunchWatch(value: Boolean) = Unit
    }

    private fun newClient(
        transport: PongTransport,
        heartbeatIntervalMillis: Long = 20L,
        heartbeatPongTimeoutMillis: Long = 200L,
    ) = WearCompanionClient(
        settings = FakeSettingsStore(),
        logs = InMemoryLogBus(),
        transportFactory = { transport },
        heartbeatIntervalMillis = heartbeatIntervalMillis,
        heartbeatPongTimeoutMillis = heartbeatPongTimeoutMillis,
        reconnectDelayMillis = 10L,
        maxReconnectDelayMillis = 50L,
        sendConnectTimeoutMillis = 50L,
        heartbeatFailureThreshold = 3,
        maxReconnectAttempts = 3,
    )

    @Test
    fun `pong confirms heartbeat and records rtt`() = runBlocking {
        val transport = PongTransport()
        val client = newClient(transport)
        client.start()
        try {
            val snapshot = withTimeout(2_000) {
                client.heartbeat.first { it.state == HeartbeatState.RESPONSIVE }
            }
            assertNotNull(snapshot.rttMs)
            assertTrue((snapshot.rttMs ?: -1) >= 0)
            assertNotNull(snapshot.lastPongAtMillis)
            assertEquals(0, snapshot.consecutiveMisses)
            assertNotNull(client.stats.value.rttMs)
            assertEquals(ConnectionState.CONNECTED, client.connection.value)
        } finally {
            client.stop()
        }
    }

    @Test
    fun `sends without pong degrade to silent and keep connection`() = runBlocking {
        val transport = PongTransport(respondToPing = false, respondToHello = false)
        val client = newClient(transport, heartbeatIntervalMillis = 15L, heartbeatPongTimeoutMillis = 60L)
        client.start()
        try {
            val snapshot = withTimeout(3_000) {
                client.heartbeat.first { it.state == HeartbeatState.SILENT }
            }
            assertTrue(snapshot.consecutiveMisses >= WearCompanionClient.HEARTBEAT_SILENT_THRESHOLD)
            assertEquals("静默不等于断连，不应触发重连", ConnectionState.CONNECTED, client.connection.value)
            assertEquals(0, client.reconnectAttempt.value)
        } finally {
            client.stop()
        }
    }

    @Test
    fun `probeLink returns pong result synchronously`() = runBlocking {
        val responsive = PongTransport()
        val client = newClient(responsive)
        client.start()
        try {
            withTimeout(2_000) { client.connection.first { it == ConnectionState.CONNECTED } }
            assertTrue(client.probeLink(500L))
        } finally {
            client.stop()
        }

        val silent = PongTransport(respondToPing = false, respondToHello = false)
        val silentClient = newClient(silent)
        silentClient.start()
        try {
            withTimeout(2_000) { silentClient.connection.first { it == ConnectionState.CONNECTED } }
            assertFalse(silentClient.probeLink(100L))
        } finally {
            silentClient.stop()
        }
    }

    @Test
    fun `probeLink returns false when stopped`() = runBlocking {
        val client = newClient(PongTransport())
        assertFalse(client.probeLink(50L))
    }

    @Test
    fun `incoming ping is answered with pong even without feature screen`() = runBlocking {
        val transport = PongTransport()
        val client = newClient(transport, heartbeatIntervalMillis = 10_000L)
        client.start()
        try {
            withTimeout(2_000) { client.connection.first { it == ConnectionState.CONNECTED } }
            transport.incoming.emit(
                IncomingMessage(
                    app = "bandbox-otp",
                    type = "ping",
                    json = """{"app":"bandbox-otp","v":1,"type":"ping","id":"op-1"}""",
                    atMillis = 1L,
                )
            )
            withTimeout(2_000) {
                while (transport.sent.none { (app, json) ->
                        app == "bandbox-otp" &&
                            JsonParser.parseString(json).asJsonObject.get("type")?.asString == "pong" &&
                            JsonParser.parseString(json).asJsonObject.get("id")?.asString == "op-1"
                    }) {
                    delay(10L)
                }
            }
        } finally {
            client.stop()
        }
    }

    @Test
    fun `stop resets heartbeat snapshot`() = runBlocking {
        val transport = PongTransport()
        val client = newClient(transport)
        client.start()
        try {
            withTimeout(2_000) { client.heartbeat.first { it.state == HeartbeatState.RESPONSIVE } }
        } finally {
            client.stop()
        }
        assertEquals(HeartbeatState.UNKNOWN, client.heartbeat.value.state)
        assertNull(client.heartbeat.value.rttMs)
    }

    @Test
    fun `incoming ping burst is serialized by single worker and bounded queue`() = runBlocking {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val inFlight = java.util.concurrent.atomic.AtomicInteger(0)
        val maxInFlight = java.util.concurrent.atomic.AtomicInteger(0)
        val pongStarted = java.util.concurrent.atomic.AtomicInteger(0)
        val pongDone = java.util.concurrent.atomic.AtomicInteger(0)

        val transport = object : WearTransport {
            override val connection: MutableStateFlow<ConnectionState> = MutableStateFlow(ConnectionState.DISCONNECTED)
            override val device: MutableStateFlow<ConnectedDevice?> = MutableStateFlow(null)
            override val rttMs: MutableStateFlow<Int?> = MutableStateFlow(null)
            override val incoming: MutableSharedFlow<IncomingMessage> = MutableSharedFlow(extraBufferCapacity = 256)
            override suspend fun start() { connection.value = ConnectionState.CONNECTED }
            override fun stop() { connection.value = ConnectionState.DISCONNECTED }
            override suspend fun send(app: String, json: String): SendResult {
                val obj = JsonParser.parseString(json).asJsonObject
                if (obj.get("type")?.asString == "pong") {
                    val cur = inFlight.incrementAndGet()
                    maxInFlight.updateAndGet { prev -> maxOf(prev, cur) }
                    pongStarted.incrementAndGet()
                    gate.await()
                    inFlight.decrementAndGet()
                    pongDone.incrementAndGet()
                }
                return SendResult(ok = true)
            }
        }
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)
        val client = WearCompanionClient(
            settings = FakeSettingsStore(),
            logs = InMemoryLogBus(),
            transportFactory = { transport },
            scope = scope,
            heartbeatIntervalMillis = 10_000L,
            reconnectDelayMillis = 50L,
            maxReconnectDelayMillis = 50L,
            sendConnectTimeoutMillis = 50L,
        )

        client.start()
        try {
            withTimeout(2_000) { client.connection.first { it == ConnectionState.CONNECTED } }
            // 第 1 个 ping 让 worker 卡在发送上
            transport.incoming.emit(IncomingMessage(app = "bandbox-otp", type = "ping", json = """{"app":"bandbox-otp","v":1,"type":"ping","id":"p0"}""", atMillis = 1L))
            withTimeout(2_000) { while (pongStarted.get() < 1) delay(5L) }

            // 再发 60 个 ping：有界队列最多缓存 8 条，其余丢弃；绝不每 ping 起一个并发协程
            for (i in 1..60) {
                transport.incoming.emit(
                    IncomingMessage(app = "bandbox-otp", type = "ping", json = """{"app":"bandbox-otp","v":1,"type":"ping","id":"p$i"}""", atMillis = 1L)
                )
            }
            delay(150L)
            assertEquals("worker 卡住时不得并发发起更多 pong 发送", 1, pongStarted.get())

            gate.complete(Unit)
            var lastDone = -1
            var stableRounds = 0
            withTimeout(3_000) {
                while (stableRounds < 6) {
                    val cur = pongDone.get()
                    if (cur == lastDone) stableRounds++ else { lastDone = cur; stableRounds = 0 }
                    delay(20L)
                }
            }
            assertTrue("实际回复 pong 数应在 1..9（1 在途 + 8 队列），实际 ${pongDone.get()}", pongDone.get() in 1..9)
            assertEquals("任意时刻最多只有 1 个 pong send 在飞", 1, maxInFlight.get())
        } finally {
            gate.complete(Unit)
            client.stop()
            scope.cancel()
        }
    }
}
