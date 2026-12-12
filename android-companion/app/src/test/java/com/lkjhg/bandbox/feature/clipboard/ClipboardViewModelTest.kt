package com.lkjhg.bandbox.feature.clipboard

import com.google.gson.JsonParser
import com.lkjhg.bandbox.core.transport.CompanionClient
import com.lkjhg.bandbox.core.transport.ConnectedDevice
import com.lkjhg.bandbox.core.transport.ConnectionState
import com.lkjhg.bandbox.core.transport.HeartbeatSnapshot
import com.lkjhg.bandbox.core.transport.HeartbeatState
import com.lkjhg.bandbox.core.transport.IncomingMessage
import com.lkjhg.bandbox.core.transport.SendResult
import com.lkjhg.bandbox.core.transport.TransportStats
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [ClipboardViewModel] 纯 JVM 单测：双限、探活失败、ack / err、超时未回执、清空策略。
 */
class ClipboardViewModelTest {

    private class FakeCompanionClient(
        private val onSend: suspend (String, String) -> SendResult = { _, _ -> SendResult(ok = true) },
    ) : CompanionClient {
        val connectionFlow = MutableStateFlow(ConnectionState.CONNECTED)
        override val connection: StateFlow<ConnectionState> = connectionFlow
        override val device: StateFlow<ConnectedDevice?> = MutableStateFlow(null)
        override val stats: StateFlow<TransportStats> = MutableStateFlow(TransportStats(0, 0, null))
        private val _incoming = MutableSharedFlow<IncomingMessage>(extraBufferCapacity = 16)
        override val incoming: SharedFlow<IncomingMessage> = _incoming.asSharedFlow()
        override val failureReason: StateFlow<String?> = MutableStateFlow(null)
        override val reconnectAttempt: StateFlow<Int> = MutableStateFlow(0)
        override val reconnectExhausted: StateFlow<Boolean> = MutableStateFlow(false)
        override val heartbeat: StateFlow<HeartbeatSnapshot> = MutableStateFlow(
            HeartbeatSnapshot(state = HeartbeatState.RESPONSIVE),
        ).asStateFlow()

        /** 用例可覆盖：同步前 / 超时后的链路探活结果。 */
        var probeResult = true

        override suspend fun probeLink(timeoutMillis: Long): Boolean = probeResult

        val sent = mutableListOf<Pair<String, String>>()

        override suspend fun send(app: String, json: String): SendResult {
            sent += app to json
            return onSend(app, json)
        }

        override suspend fun ensureConnected(timeoutMillis: Long): Boolean = true

        suspend fun emitIncoming(json: String, type: String = "clip_ack") {
            _incoming.emit(IncomingMessage(app = ClipProtocol.APP_ID, type = type, json = json, atMillis = 1L))
        }

        override fun start() = Unit
        override fun stop() = Unit
        override fun restart() = Unit
    }

    private fun idOf(json: String): String =
        JsonParser.parseString(json).asJsonObject.get("id").asString

    @Test
    fun `char and byte limits block send`() = runBlocking {
        val client = FakeCompanionClient()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val vm = ClipboardViewModel(client = client, scopeOverride = scope)
        try {
            vm.onTextChange("字".repeat(1000))
            assertEquals(1000, vm.charCount)
            assertEquals(3000, vm.byteCount)
            assertTrue(vm.canSend)

            vm.onTextChange("a".repeat(1001))
            assertTrue(vm.overCharLimit)
            assertFalse(vm.canSend)

            // 1025 个汉字同时越过字符与字节上限（1000 单元最多 3000 字节，
            // 单靠字节上限不可能在字符上限之内触发）。
            vm.onTextChange("字".repeat(1025))
            assertTrue(vm.overCharLimit)
            assertTrue(vm.overByteLimit)
            assertEquals(3075, vm.byteCount)
            assertFalse(vm.canSend)

            vm.onTextChange("   ")
            assertFalse(vm.canSend)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `ack confirms and clears the input`() = runBlocking {
        val client = FakeCompanionClient()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val vm = ClipboardViewModel(client = client, scopeOverride = scope)
        var done: ClipUiResult? = null
        try {
            vm.onTextChange("买牛奶")
            vm.send { done = it }
            assertEquals(ClipUiStatus.SENDING, vm.status)
            assertEquals(ClipProtocol.APP_ID, client.sent.last().first)

            val id = idOf(client.sent.last().second)
            client.emitIncoming("""{"app":"${ClipProtocol.APP_ID}","v":1,"type":"clip_ack","id":"$id","ok":true}""")

            assertEquals(ClipUiStatus.SENT, vm.status)
            assertTrue(vm.ackConfirmed)
            assertEquals("", vm.text)
            assertEquals(ClipboardViewModel.SUCCESS_TEXT, done?.text)
            assertTrue(vm.bannerText == ClipboardViewModel.SUCCESS_TEXT)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `err keeps text and shows mapped reason`() = runBlocking {
        val client = FakeCompanionClient()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val vm = ClipboardViewModel(client = client, scopeOverride = scope)
        var done: ClipUiResult? = null
        try {
            vm.onTextChange("超长内容")
            vm.send { done = it }
            val id = idOf(client.sent.last().second)
            client.emitIncoming(
                """{"app":"${ClipProtocol.APP_ID}","v":1,"type":"clip_err","id":"$id","reason":"too-large"}""",
                type = "clip_err",
            )

            assertEquals(ClipUiStatus.IDLE, vm.status)
            assertFalse(vm.ackConfirmed)
            assertEquals("超长内容", vm.text)
            assertEquals(ClipProtocol.REASON_TEXT[ClipProtocol.REASONS.TOO_LARGE], vm.error)
            assertFalse(done?.ackConfirmed ?: true)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `probe failure blocks send without transmitting data`() = runBlocking {
        val client = FakeCompanionClient().apply { probeResult = false }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val vm = ClipboardViewModel(client = client, scopeOverride = scope)
        var done: ClipUiResult? = null
        try {
            vm.onTextChange("不应发出")
            vm.send { done = it }
            delay(30L)

            assertEquals(ClipUiStatus.IDLE, vm.status)
            assertFalse(vm.ackConfirmed)
            assertTrue(vm.error?.contains("未响应") == true)
            assertTrue("探活失败时不应发出数据", client.sent.isEmpty())
            assertNotNull(done)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `timeout with responsive band reports online but unacked`() = runBlocking {
        val client = FakeCompanionClient()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val vm = ClipboardViewModel(client = client, scopeOverride = scope, ackTimeoutMs = 40L)
        try {
            vm.onTextChange("在线未回执")
            vm.send()
            assertEquals(ClipUiStatus.SENDING, vm.status)

            delay(200L)

            assertEquals(ClipUiStatus.SENT, vm.status)
            assertFalse(vm.ackConfirmed)
            assertTrue(vm.bannerText?.contains("手环应用在线但未回执") == true)
            // 未确认不清空，便于用户重发。
            assertEquals("在线未回执", vm.text)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `connection loss while waiting fails instead of claiming sent`() = runBlocking {
        val client = FakeCompanionClient()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val vm = ClipboardViewModel(client = client, scopeOverride = scope, ackTimeoutMs = 5_000L)
        try {
            vm.onTextChange("连接会断")
            vm.send()
            assertEquals(ClipUiStatus.SENDING, vm.status)

            client.connectionFlow.value = ConnectionState.DISCONNECTED
            delay(40L)

            assertEquals(ClipUiStatus.IDLE, vm.status)
            assertFalse(vm.ackConfirmed)
            assertTrue(vm.error?.contains("连接已中断") == true)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `loadClipboard normalizes empty and oversize content`() = runBlocking {
        var raw: String? = "第一行\r\n第二行"
        val client = FakeCompanionClient()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val vm = ClipboardViewModel(
            client = client,
            clipboard = ClipboardSource { raw },
            scopeOverride = scope,
        )
        try {
            vm.loadClipboard()
            assertEquals("第一行\n第二行", vm.text)
            assertNull(vm.error)

            raw = "   "
            vm.loadClipboard()
            assertEquals("", vm.text)
            assertEquals(ClipProtocol.REASON_TEXT[ClipProtocol.REASONS.EMPTY], vm.error)

            raw = "字".repeat(1100)
            vm.loadClipboard()
            assertEquals(1100, vm.charCount)
            assertFalse(vm.canSend)
            assertTrue(vm.error?.contains("1000 字") == true)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `late ack after editing is ignored`() = runBlocking {
        val client = FakeCompanionClient()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val vm = ClipboardViewModel(client = client, scopeOverride = scope)
        try {
            vm.onTextChange("原始内容")
            vm.send()
            val id = idOf(client.sent.last().second)

            vm.onTextChange("改过的内容")
            assertEquals(ClipUiStatus.IDLE, vm.status)
            assertNull(vm.error)

            client.emitIncoming("""{"app":"${ClipProtocol.APP_ID}","v":1,"type":"clip_ack","id":"$id","ok":true}""")
            assertEquals(ClipUiStatus.IDLE, vm.status)
            assertFalse(vm.ackConfirmed)
            assertEquals("改过的内容", vm.text)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `onCleared stops observing and sending jobs`() = runBlocking {
        val client = FakeCompanionClient()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val vm = ClipboardViewModel(client = client, scopeOverride = scope)
        vm.onTextChange("清理")
        vm.send()
        vm.release()
        // 注入迟到回执不应再改变状态（观察协程已停）。
        client.emitIncoming(
            """{"app":"${ClipProtocol.APP_ID}","v":1,"type":"clip_ack","id":"cl-late","ok":true}""",
        )
        assertEquals(ClipUiStatus.SENDING, vm.status)
        scope.cancel()
    }
}
