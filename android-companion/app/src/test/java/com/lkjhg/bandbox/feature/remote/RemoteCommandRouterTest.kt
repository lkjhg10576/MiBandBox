package com.lkjhg.bandbox.feature.remote

import com.lkjhg.bandbox.core.transport.CompanionClient
import com.lkjhg.bandbox.core.transport.ConnectedDevice
import com.lkjhg.bandbox.core.transport.ConnectionState
import com.lkjhg.bandbox.core.transport.HeartbeatSnapshot
import com.lkjhg.bandbox.core.transport.IncomingMessage
import com.lkjhg.bandbox.core.transport.SendResult
import com.lkjhg.bandbox.core.transport.TransportStats
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [RemoteCommandRouter] 纯 JVM 单测：三种失败回执原因 + 成功回执 + 去重 + 节流。
 */
class RemoteCommandRouterTest {

    private class FakeClient : CompanionClient {
        val connectionFlow = MutableStateFlow(ConnectionState.CONNECTED)
        override val connection: StateFlow<ConnectionState> = connectionFlow
        override val device: StateFlow<ConnectedDevice?> = MutableStateFlow(null)
        override val stats: StateFlow<TransportStats> = MutableStateFlow(TransportStats(0, 0, null))
        private val _incoming = MutableSharedFlow<IncomingMessage>(extraBufferCapacity = 16)
        override val incoming: SharedFlow<IncomingMessage> = _incoming.asSharedFlow()
        override val failureReason: StateFlow<String?> = MutableStateFlow(null)
        override val reconnectAttempt: StateFlow<Int> = MutableStateFlow(0)
        override val reconnectExhausted: StateFlow<Boolean> = MutableStateFlow(false)
        override val heartbeat: StateFlow<HeartbeatSnapshot> = MutableStateFlow(HeartbeatSnapshot())

        val sent = mutableListOf<Pair<String, String>>()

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

    private fun router(
        client: FakeClient,
        serviceAvailable: () -> Boolean = { true },
        screenOn: () -> Boolean = { true },
        throttleMs: Long = 150L,
        clock: () -> Long = { 0L },
        dispatch: (GestureEngine.GesturePlan) -> Boolean = { true },
    ): RemoteCommandRouter = RemoteCommandRouter(
        client = client,
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
        serviceAvailable = serviceAvailable,
        screenOn = screenOn,
        display = { GestureEngine.DisplayInfo(100, 200, GestureEngine.Rotation.ROTATION_0) },
        dispatch = { plan -> dispatch(plan) },
        config = { GestureEngine.GestureConfig(throttleMs = throttleMs) },
        clock = clock,
    )

    private fun cmd(action: String, seq: Int, id: String): String {
        val json = RemoteProtocol.encodeCmd(action, seq, id, seq.toLong())
        assertNotNull("应编码成功：$action", json)
        return json!!
    }

    private fun acks(client: FakeClient): List<RemoteProtocol.AckMessage> = client.sent
        .filter { it.first == RemoteProtocol.APP_ID }
        .mapNotNull { RemoteProtocol.validateAck(it.second).ack }

    @Test
    fun `success dispatches gesture and acks ok`() = runBlocking {
        val client = FakeClient()
        var dispatched: GestureEngine.GesturePlan? = null
        val router = router(client) { dispatched = it; true }

        router.handleIncoming(
            IncomingMessage(RemoteProtocol.APP_ID, "cmd", cmd("up", 1, "rm-1"), 1L),
        )

        assertNotNull(dispatched)
        assertEquals(50f, dispatched!!.startX, 0.01f)
        val result = acks(client)
        assertEquals(1, result.size)
        assertTrue(result[0].ok)
        assertEquals(RemoteProtocol.ACK_REASONS.OK, result[0].reason)
        assertEquals("rm-1", result[0].id)
    }

    @Test
    fun `a11y disabled acks a11y-disabled`() = runBlocking {
        val client = FakeClient()
        val router = router(client, serviceAvailable = { false })

        router.handleIncoming(
            IncomingMessage(RemoteProtocol.APP_ID, "cmd", cmd("down", 1, "rm-2"), 1L),
        )

        val result = acks(client)
        assertEquals(1, result.size)
        assertTrue(!result[0].ok)
        assertEquals(RemoteProtocol.ACK_REASONS.A11Y_DISABLED, result[0].reason)
    }

    @Test
    fun `screen off acks screen-off`() = runBlocking {
        val client = FakeClient()
        val router = router(client, screenOn = { false })

        router.handleIncoming(
            IncomingMessage(RemoteProtocol.APP_ID, "cmd", cmd("left", 1, "rm-3"), 1L),
        )

        val result = acks(client)
        assertEquals(1, result.size)
        assertTrue(!result[0].ok)
        assertEquals(RemoteProtocol.ACK_REASONS.SCREEN_OFF, result[0].reason)
    }

    @Test
    fun `dispatch failure acks gesture-failed`() = runBlocking {
        val client = FakeClient()
        val router = router(client) { false }

        router.handleIncoming(
            IncomingMessage(RemoteProtocol.APP_ID, "cmd", cmd("right", 1, "rm-4"), 1L),
        )

        val result = acks(client)
        assertEquals(1, result.size)
        assertTrue(!result[0].ok)
        assertEquals(RemoteProtocol.ACK_REASONS.GESTURE_FAILED, result[0].reason)
    }

    @Test
    fun `duplicate id is deduped`() = runBlocking {
        val client = FakeClient()
        val router = router(client)

        val json = cmd("up", 1, "rm-dup")
        router.handleIncoming(IncomingMessage(RemoteProtocol.APP_ID, "cmd", json, 1L))
        router.handleIncoming(IncomingMessage(RemoteProtocol.APP_ID, "cmd", json, 2L))

        assertEquals(1, acks(client).size)
    }

    @Test
    fun `same-axis gesture inside throttle window is dropped`() = runBlocking {
        val client = FakeClient()
        var now = 0L
        val router = router(client, clock = { now }, throttleMs = 150L)

        router.handleIncoming(
            IncomingMessage(RemoteProtocol.APP_ID, "cmd", cmd("up", 1, "rm-a"), 1L),
        )
        router.handleIncoming(
            IncomingMessage(RemoteProtocol.APP_ID, "cmd", cmd("up", 2, "rm-b"), 2L),
        )
        assertEquals("窗口内第二条应被节流丢弃", 1, acks(client).size)

        now = 200L
        router.handleIncoming(
            IncomingMessage(RemoteProtocol.APP_ID, "cmd", cmd("up", 3, "rm-c"), 3L),
        )
        assertEquals(2, acks(client).size)
    }

    @Test
    fun `other app and invalid cmd are ignored`() = runBlocking {
        val client = FakeClient()
        val router = router(client)

        router.handleIncoming(
            IncomingMessage("bandbox-otp", "cmd", cmd("up", 1, "rm-x"), 1L),
        )
        router.handleIncoming(
            IncomingMessage(RemoteProtocol.APP_ID, "cmd", "{ not json", 2L),
        )
        router.handleIncoming(
            IncomingMessage(
                RemoteProtocol.APP_ID,
                "cmd",
                """{"app":"bandbox-remote","v":1,"type":"cmd","id":"rm-y","seq":3,"action":"bogus","ts":3}""",
                3L,
            ),
        )

        assertTrue(acks(client).isEmpty())
    }

    /**
     * 回归：计划要求「已锁屏 / 息屏」都不派发，之前只判 isInteractive，
     * 「亮屏但锁屏」会照常注入手势打在锁屏界面上。
     */
    @Test
    fun `inject gate requires screen on and keyguard unlocked`() {
        assertTrue(RemoteCommandRouter.gateAllows(screenOn = true, keyguardLocked = false))
        assertTrue(!RemoteCommandRouter.gateAllows(screenOn = true, keyguardLocked = true))
        assertTrue(!RemoteCommandRouter.gateAllows(screenOn = false, keyguardLocked = false))
        assertTrue(!RemoteCommandRouter.gateAllows(screenOn = false, keyguardLocked = true))
    }
}
