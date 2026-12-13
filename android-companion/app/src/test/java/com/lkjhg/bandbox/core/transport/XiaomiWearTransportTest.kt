package com.lkjhg.bandbox.core.transport

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 小米穿戴传输通道纯 JVM 单测。
 *
 * 重点锁定：
 * - 桥接层的 `pkg` 参数必须是手环端快应用包名（各协议 TARGET_PKG）；
 * - 桥接层 connect 失败（含部分授权被拒）时传输层必须停在 DISCONNECTED，不能报 CONNECTED；
 * - 桥接层的错误码（如签名校验失败）必须穿透到 [SendResult.error]，不能被压成 send-failed。
 */
class XiaomiWearTransportTest {

    private class RecordingBridge(
        private val sendResult: Boolean = true,
        private val sendError: String? = null,
        private val connectResult: Boolean = true,
        private val onConnect: (suspend (MutableSharedFlow<IncomingMessage>) -> Unit)? = null,
    ) : XiaomiWearBridge {
        override val available: Boolean = true
        override val deviceName: String? = "测试手环"
        override val deviceVersionName: String? = "0.2.0"
        private val _incomingMessages = MutableSharedFlow<IncomingMessage>(extraBufferCapacity = 8)
        override val incomingMessages: Flow<IncomingMessage> = _incomingMessages
        override var failureState: ConnectionState? = null
        override var failureDetail: String? = null
        private val _connection = MutableStateFlow(ConnectionState.DISCONNECTED)
        override val connection: StateFlow<ConnectionState> = _connection

        var sentPkg: String? = null
        var sentJson: String? = null
        var sendCount = 0
        var launchUri: String? = null
        var launchCount = 0
        var launchResult: Boolean = true
        var launchError: String? = null
        var connected = false

        override suspend fun connect(): Boolean {
            onConnect?.invoke(_incomingMessages)
            connected = connectResult
            _connection.value = if (connectResult) ConnectionState.CONNECTED else ConnectionState.DISCONNECTED
            return connectResult
        }

        override suspend fun send(pkg: String, json: String): SendResult {
            sentPkg = pkg
            sentJson = json
            sendCount++
            return if (sendResult) SendResult(ok = true) else SendResult(ok = false, error = sendError)
        }

        override suspend fun launchApp(uri: String): SendResult {
            launchUri = uri
            launchCount++
            return if (launchResult) SendResult(ok = true) else SendResult(ok = false, error = launchError)
        }

        override fun disconnect() {
            connected = false
            _connection.value = ConnectionState.DISCONNECTED
        }
    }

    @Test
    fun sendUsesWatchTargetPackageNotProtocolApp() = runBlocking {
        val bridge = RecordingBridge()
        val transport = XiaomiWearTransport(logs = null, bridge = bridge)
        transport.start()
        assertEquals(ConnectionState.CONNECTED, transport.connection.value)

        val result = transport.send("bandbox-otp", "{\"app\":\"bandbox-otp\",\"v\":1}")

        assertTrue(result.ok)
        assertEquals("com.lkjhg.bandbox", XiaomiWearTransport.TARGET_PKG)
        assertEquals("com.lkjhg.bandbox", bridge.sentPkg)
        assertEquals("{\"app\":\"bandbox-otp\",\"v\":1}", bridge.sentJson)
        assertEquals(1, bridge.sendCount)
        transport.stop()
    }

    @Test
    fun unavailableBridgeReportsSdkUnavailable() = runBlocking {
        val transport = XiaomiWearTransport(logs = null, bridge = null)
        transport.start()
        assertEquals(ConnectionState.SDK_UNAVAILABLE, transport.connection.value)

        val result = transport.send("bandbox-otp", "{}")

        assertFalse(result.ok)
        assertEquals("sdk-unavailable", result.error)
    }

    @Test
    fun partialPermissionConnectFailureStaysDisconnected() = runBlocking {
        val bridge = RecordingBridge(connectResult = false).apply {
            failureState = ConnectionState.DISCONNECTED
            failureDetail = "未授予权限：DEVICE_MANAGER，请在系统弹窗中允许"
        }
        val transport = XiaomiWearTransport(logs = null, bridge = bridge)
        transport.start()

        assertEquals(ConnectionState.DISCONNECTED, transport.connection.value)
        val result = transport.send("bandbox-otp", "{}")
        assertFalse(result.ok)
        assertEquals("not-connected", result.error)
    }

    @Test
    fun bridgeErrorCodePassesThroughToSendResult() = runBlocking {
        val bridge = RecordingBridge(sendResult = false, sendError = "signature-mismatch")
        val transport = XiaomiWearTransport(logs = null, bridge = bridge)
        transport.start()
        assertEquals(ConnectionState.CONNECTED, transport.connection.value)

        val result = transport.send("bandbox-otp", "{}")

        assertFalse(result.ok)
        assertEquals("signature-mismatch", result.error)
    }

    @Test
    fun earlyIncomingMessagesEmittedDuringConnectAreNotDropped() = runBlocking {
        val bridge = RecordingBridge(
            onConnect = { flow ->
                flow.tryEmit(
                    IncomingMessage(
                        app = "bandbox-lyrics",
                        type = "ready",
                        json = """{"app":"bandbox-lyrics","v":1,"type":"ready","id":"early-1"}""",
                        atMillis = 123L,
                    )
                )
            },
        )
        val transport = XiaomiWearTransport(logs = null, bridge = bridge)
        val received = CompletableDeferred<IncomingMessage>()
        val collectJob = launch(start = CoroutineStart.UNDISPATCHED) {
            transport.incoming.collect { received.complete(it) }
        }
        // 让 collect 启动就绪后触发 start()
        withTimeout(1_000L) {
            transport.start()
            val msg = received.await()
            assertEquals("bandbox-lyrics", msg.app)
            assertEquals("ready", msg.type)
        }
        collectJob.cancel()
        transport.stop()
    }

    @Test
    fun launchAppDelegatesToBridgeWhenConnected() = runBlocking {
        val bridge = RecordingBridge()
        val transport = XiaomiWearTransport(logs = null, bridge = bridge)
        transport.start()

        val result = transport.launchApp("/pages/home")

        assertTrue(result.ok)
        assertEquals(1, bridge.launchCount)
        assertEquals("/pages/home", bridge.launchUri)
        transport.stop()
    }

    @Test
    fun launchAppReportsDisconnectedOrUnavailableOrBridgeError() = runBlocking {
        val noBridge = XiaomiWearTransport(logs = null, bridge = null)
        noBridge.start()
        assertEquals(TransportErrorText.SDK_UNAVAILABLE, noBridge.launchApp("/pages/home").error)

        val disconnected = XiaomiWearTransport(logs = null, bridge = RecordingBridge())
        assertEquals(TransportErrorText.NOT_CONNECTED, disconnected.launchApp("/pages/home").error)

        val errored = XiaomiWearTransport(
            logs = null,
            bridge = RecordingBridge().apply {
                launchResult = false
                launchError = TransportErrorText.APP_NOT_INSTALLED
            },
        )
        errored.start()
        val result = errored.launchApp("/pages/home")
        assertFalse(result.ok)
        assertEquals(TransportErrorText.APP_NOT_INSTALLED, result.error)
        errored.stop()
    }
}
