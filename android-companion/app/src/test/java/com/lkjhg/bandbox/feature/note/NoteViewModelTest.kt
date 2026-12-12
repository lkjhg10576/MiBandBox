package com.lkjhg.bandbox.feature.note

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
 * [NoteViewModel] 纯 JVM 单测：覆盖 `note_ack`、`note_err`、出站失败与无回执兜底完成。
 */
class NoteViewModelTest {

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

        suspend fun emitIncoming(json: String, type: String = "note_ack") {
            _incoming.emit(IncomingMessage(app = NoteProtocol.APP_ID, type = type, json = json, atMillis = 1L))
        }

        override fun start() = Unit
        override fun stop() = Unit
        override fun restart() = Unit
    }

    @Test
    fun `ack and err handle NoteViewModel transitions`() = runBlocking {
        val client = FakeCompanionClient()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val vm = NoteViewModel(client = client, scopeOverride = scope, ackTimeoutMs = 5_000L)
        try {
            vm.onTitleChange("待办")
            vm.onBodyChange("买牛奶")
            vm.send()
            assertEquals(NoteUiStatus.SENDING, vm.status)
            val id = JsonParser.parseString(client.sent.last().second).asJsonObject.get("id").asString

            client.emitIncoming(
                """{"app":"${NoteProtocol.APP_ID}","v":1,"type":"note_ack","id":"$id","ok":true,"name":"待办_1.txt","overwritten":false}"""
            )
            assertEquals(NoteUiStatus.SENT, vm.status)
            assertTrue(vm.ackConfirmed)
            assertEquals("待办_1.txt", vm.savedName)
            assertTrue(vm.savedText?.contains("待办_1.txt") == true)

            vm.send()
            val id2 = JsonParser.parseString(client.sent.last().second).asJsonObject.get("id").asString
            client.emitIncoming(
                """{"app":"${NoteProtocol.APP_ID}","v":1,"type":"note_err","id":"$id2","reason":"${NoteProtocol.ERRORS.WRITE_FAILED}"}""",
                type = "note_err",
            )
            assertEquals(NoteUiStatus.IDLE, vm.status)
            assertFalse(vm.ackConfirmed)
            assertEquals(NoteProtocol.ERROR_TEXT[NoteProtocol.ERRORS.WRITE_FAILED], vm.error)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `quiet watch completes after grace window and resets cleanly on new edit`() = runBlocking {
        val client = FakeCompanionClient()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val vm = NoteViewModel(client = client, scopeOverride = scope, ackTimeoutMs = 40L)
        try {
            vm.onTitleChange("会议纪要")
            vm.onBodyChange("下午三点对齐接口")
            vm.send()
            val id = JsonParser.parseString(client.sent.last().second).asJsonObject.get("id").asString
            assertEquals(NoteUiStatus.SENDING, vm.status)

            delay(100L)
            assertEquals(NoteUiStatus.SENT, vm.status)
            assertFalse(vm.ackConfirmed)
            assertTrue(vm.savedText?.contains("未收到保存回执") == true)

            // 迟到 note_ack 仍可回填真实保存文件名
            client.emitIncoming(
                """{"app":"${NoteProtocol.APP_ID}","v":1,"type":"note_ack","id":"$id","ok":true,"name":"会议纪要.txt","overwritten":true}"""
            )
            assertEquals(NoteUiStatus.SENT, vm.status)
            assertTrue(vm.ackConfirmed)
            assertEquals("会议纪要.txt", vm.savedName)
            assertTrue(vm.savedText?.contains("覆盖") == true)

            // 修改正文后重置为 IDLE，并忽略迟到旧回执
            vm.onBodyChange("修改后的正文")
            assertEquals(NoteUiStatus.IDLE, vm.status)
            assertNull(vm.savedText)
            client.emitIncoming(
                """{"app":"${NoteProtocol.APP_ID}","v":1,"type":"note_ack","id":"$id","ok":true,"name":"会议纪要.txt","overwritten":false}"""
            )
            assertEquals(NoteUiStatus.IDLE, vm.status)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `probe failure blocks send with actionable error`() = runBlocking {
        val client = FakeCompanionClient().apply { probeResult = false }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val vm = NoteViewModel(client = client, scopeOverride = scope, ackTimeoutMs = 40L)
        try {
            vm.onTitleChange("t")
            vm.onBodyChange("b")
            vm.send()
            delay(20L)
            assertEquals(NoteUiStatus.IDLE, vm.status)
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
        val vm = NoteViewModel(client = client, scopeOverride = scope, ackTimeoutMs = 5_000L)
        try {
            vm.onTitleChange("t")
            vm.onBodyChange("b")
            vm.send()
            assertEquals(NoteUiStatus.SENDING, vm.status)

            client.connectionFlow.value = ConnectionState.DISCONNECTED
            delay(40L)

            assertEquals(NoteUiStatus.IDLE, vm.status)
            assertFalse(vm.ackConfirmed)
            assertTrue(vm.error?.contains("连接已中断") == true)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `send failure keeps state IDLE with error message`() = runBlocking {
        val client = FakeCompanionClient { _, _ -> SendResult(ok = false, error = "signature-mismatch") }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val vm = NoteViewModel(client = client, scopeOverride = scope, ackTimeoutMs = 40L)
        try {
            vm.onTitleChange("t")
            vm.onBodyChange("b")
            vm.send()
            delay(80L)
            assertEquals(NoteUiStatus.IDLE, vm.status)
            assertFalse(vm.ackConfirmed)
            assertNull(vm.savedText)
            assertTrue(vm.error?.contains("签名") == true)
        } finally {
            scope.cancel()
        }
    }
}
