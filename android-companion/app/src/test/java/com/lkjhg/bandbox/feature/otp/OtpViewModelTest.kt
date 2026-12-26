package com.lkjhg.bandbox.feature.otp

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
 * [OtpViewModel] 纯 JVM 单测：覆盖 `syncDelta` / `setOffset` / `refresh` 的回执完成、无回执兜底与失败处理。
 */
class OtpViewModelTest {

    private class FakeCompanionClient(
        private val onSend: suspend (String, String) -> SendResult = { _, _ -> SendResult(ok = true) },
    ) : CompanionClient {
        val connectionFlow = MutableStateFlow(ConnectionState.CONNECTED)
        override val connection: StateFlow<ConnectionState> = connectionFlow
        override val device: StateFlow<ConnectedDevice?> = MutableStateFlow(null)
        override val stats: StateFlow<TransportStats> = MutableStateFlow(TransportStats(0, 0, null))
        private val _incoming = MutableSharedFlow<IncomingMessage>(extraBufferCapacity = 32)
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

        suspend fun emitIncoming(json: String, type: String = "ack") {
            _incoming.emit(IncomingMessage(app = OtpProtocol.APP_ID, type = type, json = json, atMillis = 1L))
        }

        override fun start() = Unit
        override fun stop() = Unit
        override fun restart() = Unit
    }

    @Test
    fun `syncDelta and setOffset complete after ack`() = runBlocking {
        val client = FakeCompanionClient()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val vm = OtpViewModel(
            client = client,
            scopeOverride = scope,
            ackTimeoutMs = 5_000L,
            pullTimeoutMs = 5_000L,
            chunkIntervalMs = 0L,
        )
        try {
            vm.onOpen()
            vm.importText("otpauth://totp/GitHub:alice@example.com?secret=JBSWY3DPEHPK3PXP&issuer=GitHub")
            assertTrue(vm.state.value.hasPending)

            vm.syncDelta()
            assertTrue(vm.state.value.sending)
            val syncObj = JsonParser.parseString(client.sent.last().second).asJsonObject
            val syncId = syncObj.get("id").asString
            client.emitIncoming("""{"app":"${OtpProtocol.APP_ID}","v":1,"type":"ack","id":"$syncId","ok":true}""")

            assertFalse(vm.state.value.sending)
            assertTrue(vm.state.value.ackConfirmed)
            assertFalse(vm.state.value.hasPending)
            assertEquals("手环已保存", vm.state.value.status)

            vm.setOffset(-15)
            assertTrue(vm.state.value.sending)
            val offId = JsonParser.parseString(client.sent.last().second).asJsonObject.get("id").asString
            client.emitIncoming("""{"app":"${OtpProtocol.APP_ID}","v":1,"type":"ack","id":"$offId","ok":true}""")

            assertFalse(vm.state.value.sending)
            assertTrue(vm.state.value.ackConfirmed)
            assertEquals(-15, vm.state.value.offsetSec)
        } finally {
            vm.onClose()
            scope.cancel()
        }
    }

    @Test
    fun `quiet watch exits sending for syncDelta and setOffset and finishes pull timeout`() = runBlocking {
        val client = FakeCompanionClient()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val vm = OtpViewModel(
            client = client,
            scopeOverride = scope,
            ackTimeoutMs = 40L,
            pullTimeoutMs = 50L,
            chunkIntervalMs = 0L,
        )
        try {
            vm.onOpen()
            assertEquals("正在从手环拉取…", vm.state.value.status)
            delay(100L)
            assertFalse(vm.state.value.status.contains("正在从手环拉取"))

            vm.importText("otpauth://totp/Google:bob@example.com?secret=JBSWY3DPEHPK3PXP&issuer=Google")
            vm.syncDelta()
            val syncId = JsonParser.parseString(client.sent.last().second).asJsonObject.get("id").asString
            delay(90L)
            assertFalse(vm.state.value.sending)
            assertFalse(vm.state.value.ackConfirmed)
            assertTrue("无回执不得推进 baseline", vm.state.value.hasPending)
            assertTrue(vm.state.value.status.contains("未收到保存回执"))

            // 超时后用户的后续编辑不能被迟到的旧 ack 误提交
            vm.importText("otpauth://totp/GitLab:carol@example.com?secret=JBSWY3DPEHPK3PXP&issuer=GitLab")
            assertTrue(vm.state.value.hasPending)
            client.emitIncoming("""{"app":"${OtpProtocol.APP_ID}","v":1,"type":"ack","id":"$syncId","ok":true}""")
            assertTrue(vm.state.value.hasPending)

            vm.setOffset(20)
            delay(90L)
            assertFalse(vm.state.value.sending)
            assertFalse(vm.state.value.ackConfirmed)
            assertEquals("未回执不得乐观改本地偏移", 0, vm.state.value.offsetSec)
            assertTrue(vm.state.value.status.contains("未收到时钟偏移回执"))
        } finally {
            vm.onClose()
            scope.cancel()
        }
    }

    @Test
    fun `chunked syncDelta exits sending after all chunks dispatched without ack`() = runBlocking {
        val client = FakeCompanionClient()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val vm = OtpViewModel(
            client = client,
            scopeOverride = scope,
            ackTimeoutMs = 40L,
            pullTimeoutMs = 50L,
            chunkIntervalMs = 0L,
        )
        try {
            val bulk = (1..120).joinToString("\n") { i ->
                "otpauth://totp/Issuer$i:account_$i@example.com?secret=JBSWY3DPEHPK3PXP&issuer=Issuer$i"
            }
            vm.importText(bulk)
            assertTrue(vm.state.value.hasPending)

            vm.syncDelta()
            val chunkCount = client.sent.count { (_, json) ->
                JsonParser.parseString(json).asJsonObject.get("type").asString == "chunk"
            }
            assertTrue("多账户应触发分片下发", chunkCount > 1)

            delay(100L)
            assertFalse(vm.state.value.sending)
            assertFalse(vm.state.value.ackConfirmed)
            assertTrue("无回执不得推进 baseline", vm.state.value.hasPending)
            assertEquals("", vm.state.value.progress)
            assertTrue(vm.state.value.status.contains("未收到保存回执"))
        } finally {
            vm.onClose()
            scope.cancel()
        }
    }

    @Test
    fun `probe failure blocks sync and keeps pending`() = runBlocking {
        val client = FakeCompanionClient().apply { probeResult = false }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val vm = OtpViewModel(
            client = client,
            scopeOverride = scope,
            ackTimeoutMs = 5_000L,
            pullTimeoutMs = 5_000L,
            chunkIntervalMs = 0L,
        )
        try {
            vm.importText("otpauth://totp/Test:user@example.com?secret=JBSWY3DPEHPK3PXP&issuer=Test")
            vm.syncDelta()
            delay(20L)
            assertFalse(vm.state.value.sending)
            assertFalse(vm.state.value.ackConfirmed)
            assertTrue("探活失败不得提交本地变更", vm.state.value.hasPending)
            assertTrue(vm.state.value.error?.contains("未响应") == true)
            assertTrue("探活失败时不应发出同步数据", client.sent.isEmpty())
        } finally {
            vm.onClose()
            scope.cancel()
        }
    }

    @Test
    fun `connection loss while waiting ack fails instead of claiming sent`() = runBlocking {
        val client = FakeCompanionClient()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val vm = OtpViewModel(
            client = client,
            scopeOverride = scope,
            ackTimeoutMs = 5_000L,
            pullTimeoutMs = 5_000L,
            chunkIntervalMs = 0L,
        )
        try {
            vm.importText("otpauth://totp/Lost:user@example.com?secret=JBSWY3DPEHPK3PXP&issuer=Lost")
            vm.syncDelta()
            assertTrue(vm.state.value.sending)

            client.connectionFlow.value = ConnectionState.DISCONNECTED
            delay(60L)

            assertFalse(vm.state.value.sending)
            assertFalse(vm.state.value.ackConfirmed)
            assertTrue(vm.state.value.hasPending)
            assertTrue(vm.state.value.error?.contains("连接已中断") == true)
        } finally {
            vm.onClose()
            scope.cancel()
        }
    }

    @Test
    fun `send failure clears sending and surfaces error`() = runBlocking {
        val client = FakeCompanionClient { _, _ -> SendResult(ok = false, error = "timeout") }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val vm = OtpViewModel(
            client = client,
            scopeOverride = scope,
            ackTimeoutMs = 40L,
            pullTimeoutMs = 50L,
            chunkIntervalMs = 0L,
        )
        try {
            vm.importText("otpauth://totp/Test:user@example.com?secret=JBSWY3DPEHPK3PXP&issuer=Test")
            vm.syncDelta()
            delay(80L)
            assertFalse(vm.state.value.sending)
            assertTrue(vm.state.value.hasPending)
            assertNull(vm.state.value.status.takeIf { it.contains("已发送") })
            assertTrue(vm.state.value.error?.contains("超时") == true)
        } finally {
            vm.onClose()
            scope.cancel()
        }
    }

    @Test
    fun `refresh clears partial chunk sessions so stale fragments cannot complete`() = runBlocking {
        val client = FakeCompanionClient()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val vm = OtpViewModel(
            client = client,
            scopeOverride = scope,
            ackTimeoutMs = 5_000L,
            pullTimeoutMs = 5_000L,
            chunkIntervalMs = 0L,
        )
        try {
            vm.onOpen() // 启动 incoming collector（refresh 内部也会 startCollectorOnce）
            client.emitIncoming(
                """{"app":"${OtpProtocol.APP_ID}","v":1,"type":"chunk","id":"sess1","seq":0,"total":2,"kind":"accounts","field":"accounts","data":"[]"}""",
                type = "chunk",
            )
            delay(20L)
            assertEquals("1/2", vm.state.value.progress)

            // refresh 清空旧分片会话；随后到达的 seq=1 缺前片，按 bad-seq 失败而不是拼出完整会话
            vm.refresh()
            client.emitIncoming(
                """{"app":"${OtpProtocol.APP_ID}","v":1,"type":"chunk","id":"sess1","seq":1,"total":2,"kind":"accounts","field":"accounts","data":"[]"}""",
                type = "chunk",
            )
            delay(20L)
            assertEquals("", vm.state.value.progress)
            assertTrue("缺 seq=0 的残片不得拼成完整 payload", vm.state.value.error != null)
            assertTrue(vm.state.value.status.isEmpty() || !vm.state.value.status.contains("已拉取"))
        } finally {
            vm.onClose()
            scope.cancel()
        }
    }
}
