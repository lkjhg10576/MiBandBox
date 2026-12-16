package com.lkjhg.bandbox.feature.feeds

import com.google.gson.JsonParser
import com.lkjhg.bandbox.core.net.KeyValueStore
import com.lkjhg.bandbox.core.transport.CompanionClient
import com.lkjhg.bandbox.core.transport.ConnectedDevice
import com.lkjhg.bandbox.core.transport.ConnectionState
import com.lkjhg.bandbox.core.transport.HeartbeatSnapshot
import com.lkjhg.bandbox.core.transport.IncomingMessage
import com.lkjhg.bandbox.core.transport.SendResult
import com.lkjhg.bandbox.core.transport.TransportStats
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [FeedHub] 纯 JVM 单测：请求 → 应答路由、非法请求、未知 type 静默、
 * `stock_push` / `fx_push` 推送与唯一 id。
 */
class FeedHubTest {

    private val scope = CoroutineScope(SupervisorJob())

    @After
    fun tearDown() {
        scope.cancel()
    }

    private class FakeCompanionClient : CompanionClient {
        override val connection: StateFlow<ConnectionState> = MutableStateFlow(ConnectionState.CONNECTED)
        override val device: StateFlow<ConnectedDevice?> = MutableStateFlow(null)
        override val stats: StateFlow<TransportStats> = MutableStateFlow(TransportStats(0, 0, null))
        private val incomingFlow = MutableSharedFlow<IncomingMessage>(extraBufferCapacity = 8)
        override val incoming: SharedFlow<IncomingMessage> = incomingFlow.asSharedFlow()
        override val failureReason: StateFlow<String?> = MutableStateFlow(null)
        override val reconnectAttempt: StateFlow<Int> = MutableStateFlow(0)
        override val reconnectExhausted: StateFlow<Boolean> = MutableStateFlow(false)
        override val heartbeat: StateFlow<HeartbeatSnapshot> = MutableStateFlow(HeartbeatSnapshot())

        // 并发应答用例里 send 会从多个子协程调用，使用线程安全列表避免测试自身的数据竞争。
        val sent = java.util.concurrent.CopyOnWriteArrayList<Pair<String, String>>()

        /** 测试用：模拟手环上行帧。 */
        suspend fun emit(msg: IncomingMessage) {
            incomingFlow.emit(msg)
        }

        /** 等待 FeedHub 的 collect 订阅生效，避免 SharedFlow 无订阅者时丢帧。 */
        suspend fun awaitSubscriber() {
            incomingFlow.subscriptionCount.first { it > 0 }
        }

        override suspend fun send(app: String, json: String): SendResult {
            sent += app to json
            return SendResult(ok = true)
        }

        override suspend fun probeLink(timeoutMillis: Long): Boolean = true
        override suspend fun ensureConnected(timeoutMillis: Long): Boolean = true
        override fun start() = Unit
        override fun stop() = Unit
        override fun restart() = Unit
    }

    private fun fakeHttp(): FeedTestSupport.FakeHttp = FeedTestSupport.FakeHttp { url, _ ->
        when {
            url.contains("qt.gtimg.cn") -> FeedTestSupport.ok(FeedTestSupport.readFixture("tencent_cn.txt"))
            url.contains("push2.eastmoney.com") ->
                FeedTestSupport.ok(FeedTestSupport.readFixture("eastmoney_mixed.json"))
            url.contains("/currencies") ->
                FeedTestSupport.ok(FeedTestSupport.readFixture("frankfurter_currencies.json"))
            url.contains("api.frankfurter.dev") ->
                FeedTestSupport.ok(FeedTestSupport.readFixture("frankfurter_rates.json"))
            else -> error("unexpected url $url")
        }
    }

    private fun hub(client: FakeCompanionClient): FeedHub {
        val store = FeedTestSupport.MemoryKeyValueStore()
        val settings = FeedSettings(store)
        val http = fakeHttp()
        return FeedHub(
            client = client,
            stockRepository = FeedTestSupport.stockRepository(http, store = store, settings = settings),
            fxRepository = FeedTestSupport.fxRepository(http, store = store, settings = settings),
            scope = scope,
        )
    }

    private fun message(json: String, type: String): IncomingMessage =
        IncomingMessage(app = FeedProtocol.APP_ID, type = type, json = json, atMillis = 1L)

    private fun typeOf(json: String): String =
        JsonParser.parseString(json).asJsonObject.get("type").asString

    @Test
    fun `stock request replies with same id and fresh tencent data`() = runBlocking {
        val client = FakeCompanionClient()
        val hub = hub(client)
        val json = """{"app":"bandbox-feed","v":1,"type":"stock_req","id":"fd-mk-1a2b","group":"cn","force":1}"""

        hub.handle(message(json, "stock_req"))

        val (app, frame) = client.sent.single()
        assertEquals(FeedProtocol.APP_ID, app)
        assertTrue(FeedProtocol.withinLimit(frame))
        val obj = JsonParser.parseString(frame).asJsonObject
        assertEquals("stock_res", obj.get("type").asString)
        assertEquals("fd-mk-1a2b", obj.get("id").asString)
        assertTrue(obj.get("ok").asBoolean)
        assertFalse(obj.get("cached").asBoolean)
        assertEquals("cn", obj.get("group").asString)
        assertEquals("tencent", obj.get("src").asString)
        assertEquals("CN", obj.get("tz").asString)
        assertEquals(1, obj.getAsJsonArray("items").size())
        assertEquals("上证指数", obj.getAsJsonArray("items")[0].asJsonObject.get("name").asString)
    }

    @Test
    fun `fx request replies with same id and frankfurter data`() = runBlocking {
        val client = FakeCompanionClient()
        val hub = hub(client)
        val json = """{"app":"bandbox-feed","v":1,"type":"fx_req","id":"fd-fx-4d5e","base":"CNY","force":1}"""

        hub.handle(message(json, "fx_req"))

        val frame = client.sent.single().second
        val obj = JsonParser.parseString(frame).asJsonObject
        assertEquals("fx_res", obj.get("type").asString)
        assertEquals("fd-fx-4d5e", obj.get("id").asString)
        assertTrue(obj.get("ok").asBoolean)
        assertEquals("CNY", obj.get("base").asString)
        assertEquals("frankfurter", obj.get("src").asString)
        assertEquals("2026-12-13", obj.get("date").asString)
        assertTrue(obj.getAsJsonArray("items").size() >= 1)
    }

    @Test
    fun `invalid group replies bad-request with same id`() = runBlocking {
        val client = FakeCompanionClient()
        val hub = hub(client)
        val json = """{"app":"bandbox-feed","v":1,"type":"stock_req","id":"fd-bad","group":"global","force":1}"""

        hub.handle(message(json, "stock_req"))

        val obj = JsonParser.parseString(client.sent.single().second).asJsonObject
        assertEquals("stock_res", obj.get("type").asString)
        assertEquals("fd-bad", obj.get("id").asString)
        assertFalse(obj.get("ok").asBoolean)
        assertEquals(FeedProtocol.REASONS.BAD_REQUEST, obj.get("reason").asString)
    }

    @Test
    fun `missing id bad json and unknown type stay silent`() = runBlocking {
        val client = FakeCompanionClient()
        val hub = hub(client)

        hub.handle(
            message(
                """{"app":"bandbox-feed","v":1,"type":"stock_req","group":"cn"}""",
                "stock_req",
            ),
        )
        hub.handle(message("not json", "stock_req"))
        hub.handle(message("""{"app":"bandbox-feed","v":1,"type":"hot_req","id":"fd-hot"}""", "hot_req"))
        hub.handle(message("""{"app":"bandbox-feed","v":2,"type":"stock_req","id":"fd-v2"}""", "stock_req"))

        assertTrue(client.sent.isEmpty())
    }

    @Test
    fun `push stock sends unique fd-push ids and legal frames`() = runBlocking {
        val client = FakeCompanionClient()
        val hub = hub(client)

        val first = hub.pushStock("cn")
        val second = hub.pushStock("cn")

        assertTrue(first.ok)
        assertTrue(second.ok)
        assertEquals(2, client.sent.size)
        val objects = client.sent.map { JsonParser.parseString(it.second).asJsonObject }
        assertTrue(objects.all { it.get("type").asString == "stock_push" })
        assertTrue(objects.all { it.get("ok").asBoolean })
        assertTrue(objects.all { it.get("id").asString.startsWith("fd-push-") })
        assertNotEquals(objects[0].get("id").asString, objects[1].get("id").asString)
        assertTrue(FeedProtocol.withinLimit(client.sent[0].second))
        assertTrue(FeedProtocol.withinLimit(client.sent[1].second))
    }

    @Test
    fun `push fx sends fx_push with configured base`() = runBlocking {
        val client = FakeCompanionClient()
        val hub = hub(client)

        val result = hub.pushFx()

        assertTrue(result.ok)
        val obj = JsonParser.parseString(client.sent.single().second).asJsonObject
        assertEquals("fx_push", obj.get("type").asString)
        assertEquals("CNY", obj.get("base").asString)
        assertTrue(obj.has("cached"))
        assertTrue(FeedProtocol.withinLimit(client.sent.single().second))
    }

    @Test
    fun `messages from other apps are ignored`() = runBlocking {
        val client = FakeCompanionClient()
        val hub = hub(client)
        hub.handle(
            IncomingMessage(
                app = "bandbox-lyrics",
                type = "stock_req",
                json = """{"app":"bandbox-lyrics","v":1,"type":"stock_req","id":"fd-x"}""",
                atMillis = 1L,
            ),
        )
        assertTrue(client.sent.isEmpty())
    }

    @Test
    fun `in-flight stock request does not block fx request`() = runBlocking {
        val client = FakeCompanionClient()
        val store = FeedTestSupport.MemoryKeyValueStore()
        val settings = FeedSettings(store)
        val stockStarted = CompletableDeferred<Unit>()
        val releaseStock = CompletableDeferred<Unit>()
        val http = FeedTestSupport.FakeHttp { url, _ ->
            when {
                url.contains("qt.gtimg.cn") -> {
                    stockStarted.complete(Unit)
                    releaseStock.await() // 模拟腾讯→东财顺序降级期间的长耗时
                    FeedTestSupport.ok(FeedTestSupport.readFixture("tencent_cn.txt"))
                }
                url.contains("/currencies") ->
                    FeedTestSupport.ok(FeedTestSupport.readFixture("frankfurter_currencies.json"))
                url.contains("api.frankfurter.dev") ->
                    FeedTestSupport.ok(FeedTestSupport.readFixture("frankfurter_rates.json"))
                else -> error("unexpected url $url")
            }
        }
        val hub = FeedHub(
            client = client,
            stockRepository = FeedTestSupport.stockRepository(http, store = store, settings = settings),
            fxRepository = FeedTestSupport.fxRepository(http, store = store, settings = settings),
            scope = scope,
        )
        hub.start()
        try {
            client.awaitSubscriber()
            client.emit(
                message(
                    """{"app":"bandbox-feed","v":1,"type":"stock_req","id":"fd-slow","group":"cn","force":1}""",
                    "stock_req",
                ),
            )
            withTimeout(2_000L) { stockStarted.await() }

            // 股指上游仍被挂起时，汇率请求必须能独立完成并回包。
            client.emit(
                message(
                    """{"app":"bandbox-feed","v":1,"type":"fx_req","id":"fd-fast","base":"CNY","force":1}""",
                    "fx_req",
                ),
            )
            withTimeout(2_000L) {
                while (client.sent.none { typeOf(it.second) == "fx_res" }) delay(5L)
            }
            assertTrue(client.sent.none { typeOf(it.second) == "stock_res" })

            releaseStock.complete(Unit)
            withTimeout(2_000L) {
                while (client.sent.size < 2) delay(5L)
            }
            val types = client.sent.map { typeOf(it.second) }
            assertEquals(listOf("fx_res", "stock_res"), types)
        } finally {
            releaseStock.complete(Unit)
            hub.stop()
        }
    }

    @Test
    fun `push and request handling swallow repository exceptions`() = runBlocking {
        val client = FakeCompanionClient()
        val settings = FeedSettings(FeedTestSupport.MemoryKeyValueStore())
        val throwingStore = object : KeyValueStore {
            override fun getString(key: String): String? = throw IllegalStateException("boom")
            override fun putString(key: String, value: String) = Unit
            override fun remove(key: String) = Unit
        }
        val http = fakeHttp()
        val hub = FeedHub(
            client = client,
            stockRepository = FeedTestSupport.stockRepository(http, store = throwingStore, settings = settings),
            fxRepository = FeedTestSupport.fxRepository(http, store = throwingStore, settings = settings),
            scope = scope,
        )

        val push = hub.pushStock("cn")
        assertFalse(push.ok)
        assertEquals("手机端内部错误", push.error)
        assertTrue(client.sent.isEmpty())

        hub.handle(
            message(
                """{"app":"bandbox-feed","v":1,"type":"stock_req","id":"fd-throw","group":"cn","force":1}""",
                "stock_req",
            ),
        )
        val res = FeedProtocol.validateStockRes(client.sent.single().second).res!!
        assertFalse(res.ok)
        assertEquals(FeedProtocol.REASONS.INTERNAL, res.reason)
        assertEquals("fd-throw", res.id)
    }
}
