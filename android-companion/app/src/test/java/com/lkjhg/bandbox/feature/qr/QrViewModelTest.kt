package com.lkjhg.bandbox.feature.qr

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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [QrViewModel] 纯 JVM 单测：覆盖 `qr_ack`、`duplicate`、`qr_err`、出站失败与无回执兜底完成。
 */
class QrViewModelTest {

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

        suspend fun emitIncoming(json: String, type: String = "qr_ack") {
            _incoming.emit(IncomingMessage(app = QrProtocol.APP_ID, type = type, json = json, atMillis = 1L))
        }

        override fun start() = Unit
        override fun stop() = Unit
        override fun restart() = Unit
    }

    @Test
    fun `ack and err update QrViewModel status precisely`() = runBlocking {
        val client = FakeCompanionClient()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val vm = QrViewModel(client = client, scopeOverride = scope, ackTimeoutMs = 5_000L)
        try {
            vm.onTextChange("https://example.com")
            vm.send()
            assertEquals(QrUiStatus.SENDING, vm.status)
            val id = JsonParser.parseString(client.sent.last().second).asJsonObject.get("id").asString

            client.emitIncoming(
                """{"app":"${QrProtocol.APP_ID}","v":1,"type":"qr_ack","id":"$id","ok":true,"duplicate":false}"""
            )
            assertEquals(QrUiStatus.SENT, vm.status)
            assertTrue(vm.ackConfirmed)
            assertNull(vm.error)
            assertEquals("手环已保存，可在「我的收藏」查看", vm.statusText)

            vm.send()
            val id2 = JsonParser.parseString(client.sent.last().second).asJsonObject.get("id").asString
            client.emitIncoming(
                """{"app":"${QrProtocol.APP_ID}","v":1,"type":"qr_err","id":"$id2","reason":"${QrProtocol.ERRORS.WRITE_FAILED}"}""",
                type = "qr_err",
            )
            assertEquals(QrUiStatus.IDLE, vm.status)
            assertFalse(vm.ackConfirmed)
            assertEquals(QrProtocol.ERROR_TEXT[QrProtocol.ERRORS.WRITE_FAILED], vm.error)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `quiet watch completes after grace window and upgrades on late duplicate ack`() = runBlocking {
        val client = FakeCompanionClient()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val vm = QrViewModel(client = client, scopeOverride = scope, ackTimeoutMs = 40L)
        try {
            vm.onTextChange("bandbox-qr-payload")
            vm.send()
            val id = JsonParser.parseString(client.sent.last().second).asJsonObject.get("id").asString
            assertEquals(QrUiStatus.SENDING, vm.status)

            delay(100L)
            assertEquals(QrUiStatus.SENT, vm.status)
            assertFalse(vm.ackConfirmed)
            assertNull(vm.error)
            assertTrue(vm.statusText.contains("未收到保存回执"))

            // 迟到 ack(duplicate=true) 在用户未改文本前仍能更新精确状态
            client.emitIncoming(
                """{"app":"${QrProtocol.APP_ID}","v":1,"type":"qr_ack","id":"$id","ok":true,"duplicate":true}"""
            )
            assertEquals(QrUiStatus.DUPLICATE, vm.status)
            assertTrue(vm.ackConfirmed)

            // 用户改写新文本后，旧 id 的迟到回执不再覆盖新草稿
            vm.onTextChange("new-content")
            assertEquals(QrUiStatus.IDLE, vm.status)
            client.emitIncoming(
                """{"app":"${QrProtocol.APP_ID}","v":1,"type":"qr_ack","id":"$id","ok":true,"duplicate":false}"""
            )
            assertEquals(QrUiStatus.IDLE, vm.status)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `probe failure blocks send with actionable error`() = runBlocking {
        val client = FakeCompanionClient().apply { probeResult = false }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val vm = QrViewModel(client = client, scopeOverride = scope, ackTimeoutMs = 40L)
        try {
            vm.onTextChange("https://example.com")
            vm.send()
            delay(20L)
            assertEquals(QrUiStatus.IDLE, vm.status)
            assertFalse(vm.ackConfirmed)
            assertTrue(vm.error?.contains("未响应") == true)
            assertTrue("探活失败时不应发出数据", client.sent.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `connection loss while waiting ack fails instead of claiming sent`() = runBlocking {
        val client = FakeCompanionClient()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val vm = QrViewModel(client = client, scopeOverride = scope, ackTimeoutMs = 5_000L)
        try {
            vm.onTextChange("https://example.com/lost")
            vm.send()
            assertEquals(QrUiStatus.SENDING, vm.status)

            client.connectionFlow.value = ConnectionState.DISCONNECTED
            delay(40L)

            assertEquals(QrUiStatus.IDLE, vm.status)
            assertFalse(vm.ackConfirmed)
            assertTrue(vm.error?.contains("连接已中断") == true)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `send failure does not falsely complete`() = runBlocking {
        val client = FakeCompanionClient { _, _ -> SendResult(ok = false, error = "not-connected") }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val vm = QrViewModel(client = client, scopeOverride = scope, ackTimeoutMs = 40L)
        try {
            vm.onTextChange("https://bandbox.example")
            vm.send()
            delay(80L)
            assertEquals(QrUiStatus.IDLE, vm.status)
            assertFalse(vm.ackConfirmed)
            assertTrue(vm.error?.contains("手环未连接") == true)
        } finally {
            scope.cancel()
        }
    }
}
