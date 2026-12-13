package com.lkjhg.bandbox.core.transport

import com.lkjhg.bandbox.core.log.InMemoryLogBus
import com.lkjhg.bandbox.core.settings.SettingsStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [WearCompanionClient] 重连监督 / 心跳 / 发送兜底单测。
 *
 * 用可编排的 [FakeWearTransport]（启动结果队列、发送失败注入、可外部推送的
 * connection 状态）注入短间隔，覆盖：
 * - 初次失败后重连成功；
 * - 心跳瞬时失败后恢复（不一击致命）；
 * - 心跳连续失败到阈值触发重连；
 * - 服务断开后重连；
 * - 重连期间用户发送（等待重连成功后发出 / 超时区分 reconnecting）。
 */
class WearCompanionClientReconnectTest {

    /** 可编排的假传输：启动结果队列 + 发送失败注入 + 外部可推送的连接态。 */
    private class FakeWearTransport : WearTransport {
        override val connection: MutableStateFlow<ConnectionState> =
            MutableStateFlow(ConnectionState.DISCONNECTED)
        override val device: MutableStateFlow<ConnectedDevice?> = MutableStateFlow(null)
        override val rttMs: MutableStateFlow<Int?> = MutableStateFlow(null)
        override val incoming: MutableSharedFlow<IncomingMessage> =
            MutableSharedFlow(extraBufferCapacity = 8)

        override var failureReason: String? = null

        var startResults = ArrayDeque<Boolean>()
        var sendResults = ArrayDeque<Boolean>()
        var defaultStartResult: Boolean = true
        var defaultSendResult: Boolean = true
        var startCount = 0
        var sendCount = 0
        var launchCount = 0
        var lastLaunchUri: String? = null
        var defaultLaunchResult: Boolean = true

        override suspend fun start() {
            startCount++
            val ok = if (startResults.isNotEmpty()) startResults.removeFirst() else defaultStartResult
            if (ok) {
                connection.value = ConnectionState.CONNECTED
                device.value = ConnectedDevice(name = "假手环", versionName = "0.2.0")
            } else {
                connection.value = ConnectionState.DISCONNECTED
            }
        }

        override fun stop() {
            connection.value = ConnectionState.DISCONNECTED
            device.value = null
        }

        override suspend fun send(app: String, json: String): SendResult {
            sendCount++
            if (connection.value != ConnectionState.CONNECTED) {
                return SendResult(ok = false, error = TransportErrorText.NOT_CONNECTED)
            }
            val ok = if (sendResults.isNotEmpty()) sendResults.removeFirst() else defaultSendResult
            return if (ok) SendResult(ok = true) else SendResult(ok = false, error = TransportErrorText.SEND_FAILED)
        }

        override suspend fun launchApp(uri: String): SendResult {
            launchCount++
            lastLaunchUri = uri
            if (connection.value != ConnectionState.CONNECTED) {
                return SendResult(ok = false, error = TransportErrorText.NOT_CONNECTED)
            }
            return if (defaultLaunchResult) {
                SendResult(ok = true)
            } else {
                SendResult(ok = false, error = TransportErrorText.APP_NOT_INSTALLED)
            }
        }
    }

    private class FakeSettingsStore(mode: String) : SettingsStore {
        private val _mode = MutableStateFlow(mode)
        private val _autoLaunch = MutableStateFlow(true)
        override val keepAlive: StateFlow<Boolean> = MutableStateFlow(false)
        override val transportMode: StateFlow<String> = _mode
        override val autoLaunchWatch: StateFlow<Boolean> = _autoLaunch
        override fun setKeepAlive(value: Boolean) = Unit
        override fun setTransportMode(mode: String) {
            _mode.value = mode
        }
        override fun setAutoLaunchWatch(value: Boolean) {
            _autoLaunch.value = value
        }
    }

    private fun newClient(
        fake: FakeWearTransport,
        heartbeatIntervalMillis: Long = 10_000L,
        reconnectDelayMillis: Long = 10L,
        sendConnectTimeoutMillis: Long = 50L,
        heartbeatFailureThreshold: Int = 3,
        maxReconnectAttempts: Int = WearCompanionClient.MAX_RECONNECT_ATTEMPTS,
    ) = WearCompanionClient(
        settings = FakeSettingsStore(WearCompanionClient.MODE_MOCK),
        logs = InMemoryLogBus(),
        transportFactory = { fake },
        heartbeatIntervalMillis = heartbeatIntervalMillis,
        reconnectDelayMillis = reconnectDelayMillis,
        maxReconnectDelayMillis = 50L,
        sendConnectTimeoutMillis = sendConnectTimeoutMillis,
        heartbeatFailureThreshold = heartbeatFailureThreshold,
        maxReconnectAttempts = maxReconnectAttempts,
    )

    @Test
    fun initialConnectFailureThenReconnectSucceeds() = runBlocking {
        val fake = FakeWearTransport()
        fake.startResults.add(false)
        val client = newClient(fake, reconnectDelayMillis = 10L)
        client.start()
        try {
            // 首次失败的原因必须可见，供界面 / 诊断展示。
            withTimeout(2_000) { client.connection.first { it == ConnectionState.DISCONNECTED } }
            assertNotNull(client.failureReason)

            withTimeout(2_000) { client.connection.first { it == ConnectionState.CONNECTED } }
            assertEquals(2, fake.startCount)
            assertEquals(ConnectionState.CONNECTED, client.connection.value)
            assertEquals(0, client.reconnectAttempt.value)
            delay(20)
            assertNull(client.failureReason.value)
        } finally {
            client.stop()
        }
    }

    @Test
    fun heartbeatTransientFailureThenRecovers() = runBlocking {
        val fake = FakeWearTransport()
        fake.sendResults.add(false) // 第一次心跳失败一次
        val client = newClient(
            fake,
            heartbeatIntervalMillis = 20L,
            heartbeatFailureThreshold = 3,
        )
        client.start()
        try {
            withTimeout(2_000) { client.connection.first { it == ConnectionState.CONNECTED } }
            delay(150)
            assertEquals(ConnectionState.CONNECTED, client.connection.value)
            assertEquals(0, client.reconnectAttempt.value)
            assertTrue(fake.sendCount >= 3)
        } finally {
            client.stop()
        }
    }

    @Test
    fun heartbeatRepeatedFailuresTriggerReconnect() = runBlocking {
        val fake = FakeWearTransport()
        fake.defaultSendResult = false // 心跳一直失败
        val client = newClient(
            fake,
            heartbeatIntervalMillis = 20L,
            reconnectDelayMillis = 10L,
            heartbeatFailureThreshold = 3,
        )
        client.start()
        try {
            withTimeout(2_000) { client.connection.first { it == ConnectionState.CONNECTED } }
            val startsBefore = fake.startCount
            // 连续 3 次失败到阈值 → 触发一次重连，重连后仍能回到 CONNECTED。
            withTimeout(2_000) {
                client.connection.first {
                    it == ConnectionState.CONNECTED && fake.startCount > startsBefore
                }
            }
            assertTrue(fake.startCount > startsBefore)
        } finally {
            client.stop()
        }
    }

    @Test
    fun serviceDisconnectThenReconnects() = runBlocking {
        val fake = FakeWearTransport()
        val client = newClient(fake, heartbeatIntervalMillis = 10_000L, reconnectDelayMillis = 10L)
        client.start()
        try {
            withTimeout(2_000) { client.connection.first { it == ConnectionState.CONNECTED } }
            val startsBefore = fake.startCount

            fake.connection.value = ConnectionState.DISCONNECTED

            withTimeout(2_000) {
                client.connection.first {
                    it == ConnectionState.CONNECTED && fake.startCount > startsBefore
                }
            }
            assertTrue(fake.startCount > startsBefore)
            delay(20)
            assertNull(client.failureReason.value)
        } finally {
            client.stop()
        }
    }

    @Test
    fun sendDuringReconnectWaitsAndSucceeds() = runBlocking {
        val fake = FakeWearTransport()
        fake.startResults.add(false) // 首次失败，进入退避
        val client = newClient(
            fake,
            reconnectDelayMillis = 100L,
            sendConnectTimeoutMillis = 2_000L,
            heartbeatIntervalMillis = 10_000L,
        )
        client.start()
        try {
            withTimeout(2_000) { client.connection.first { it == ConnectionState.DISCONNECTED } }

            val result = client.send("bandbox-otp", "{\"app\":\"bandbox-otp\",\"v\":1}")

            assertTrue(result.ok)
            assertEquals(ConnectionState.CONNECTED, client.connection.value)
        } finally {
            client.stop()
        }
    }

    @Test
    fun sendWhileReconnectingTimesOutWithDistinctError() = runBlocking {
        val fake = FakeWearTransport()
        fake.defaultStartResult = false // 永远连不上
        val client = newClient(
            fake,
            reconnectDelayMillis = 10_000L,
            sendConnectTimeoutMillis = 50L,
            heartbeatIntervalMillis = 10_000L,
        )
        client.start()
        try {
            withTimeout(2_000) { client.connection.first { it == ConnectionState.DISCONNECTED } }

            val result = client.send("bandbox-otp", "{}")

            assertFalse(result.ok)
            assertEquals(TransportErrorText.RECONNECTING, result.error)
        } finally {
            client.stop()
        }
    }

    @Test
    fun reconnectStopsAtLimitAndWaitsForManualRetry() = runBlocking {
        val fake = FakeWearTransport()
        fake.defaultStartResult = false // 永远连不上
        val client = newClient(
            fake,
            reconnectDelayMillis = 10L,
            maxReconnectAttempts = 2,
        )
        client.start()
        try {
            withTimeout(2_000) { client.reconnectExhausted.first { it } }

            // 首次连接 + 2 次重连后停止：共 3 次 start。
            assertEquals(3, fake.startCount)
            assertEquals(2, client.reconnectAttempt.value)
            assertTrue(client.reconnectExhausted.value)
            assertNotNull(client.failureReason.value)

            // 达上限后监督循环退出，不再发起新的 start。
            delay(100)
            val startsAfterExhaust = fake.startCount
            delay(100)
            assertEquals(startsAfterExhaust, fake.startCount)
        } finally {
            client.stop()
        }
    }

    @Test
    fun restartAfterExhaustedClearsRoundsAndReconnects() = runBlocking {
        val fake = FakeWearTransport()
        fake.defaultStartResult = false // 先永远失败，触发耗尽
        val client = newClient(
            fake,
            reconnectDelayMillis = 10L,
            maxReconnectAttempts = 2,
        )
        client.start()
        try {
            withTimeout(2_000) { client.reconnectExhausted.first { it } }
            assertEquals(2, client.reconnectAttempt.value)

            // 改为可连接，手动重试应清空轮次与 exhausted 并重新连上。
            fake.defaultStartResult = true
            client.restart()

            withTimeout(2_000) { client.connection.first { it == ConnectionState.CONNECTED } }
            assertFalse(client.reconnectExhausted.value)
            assertEquals(0, client.reconnectAttempt.value)
            assertNull(client.failureReason.value)
        } finally {
            client.stop()
        }
    }

    @Test
    fun launchWatchAppDelegatesWhenConnected() = runBlocking {
        val fake = FakeWearTransport()
        val client = newClient(fake)
        client.start()
        try {
            withTimeout(2_000) { client.connection.first { it == ConnectionState.CONNECTED } }
            val result = client.launchWatchApp()
            assertTrue(result.ok)
            assertEquals(1, fake.launchCount)
            assertEquals(CompanionClient.DEFAULT_WATCH_URI, fake.lastLaunchUri)
        } finally {
            client.stop()
        }
    }

    @Test
    fun launchWatchAppReturnsExhaustedWithoutWaiting() = runBlocking {
        val fake = FakeWearTransport().apply { defaultStartResult = false }
        val client = newClient(fake, reconnectDelayMillis = 10L, maxReconnectAttempts = 1)
        client.start()
        try {
            withTimeout(2_000) { client.reconnectExhausted.first { it } }
            val result = client.launchWatchApp()
            assertFalse(result.ok)
            assertEquals(TransportErrorText.RECONNECT_EXHAUSTED, result.error)
            assertEquals(0, fake.launchCount)
        } finally {
            client.stop()
        }
    }

    @Test
    fun sendAfterExhaustedReturnsReconnectExhausted() = runBlocking {
        val fake = FakeWearTransport()
        fake.defaultStartResult = false
        val client = newClient(
            fake,
            reconnectDelayMillis = 10L,
            maxReconnectAttempts = 2,
        )
        client.start()
        try {
            withTimeout(2_000) { client.reconnectExhausted.first { it } }

            val result = client.send("bandbox-otp", "{}")
            assertFalse(result.ok)
            assertEquals(TransportErrorText.RECONNECT_EXHAUSTED, result.error)
            // ensureConnected 也不再空等。
            assertFalse(client.ensureConnected(50L))
        } finally {
            client.stop()
        }
    }
}
