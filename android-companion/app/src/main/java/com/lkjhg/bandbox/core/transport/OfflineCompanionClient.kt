package com.lkjhg.bandbox.core.transport

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 离线占位实现：始终「未连接」，不触碰任何系统 API。
 *
 * Phase 1.1 只保证工程可编译、状态机可跑；真实 Xiaomi interconnect 实现由后续阶段接入。
 * 之后可整体替换为 XiaomiWearTransport，接口不变。
 */
class OfflineCompanionClient : CompanionClient {

    private val _connection = MutableStateFlow(ConnectionState.DISCONNECTED)
    override val connection: StateFlow<ConnectionState> = _connection.asStateFlow()

    private val _device = MutableStateFlow<ConnectedDevice?>(null)
    override val device: StateFlow<ConnectedDevice?> = _device.asStateFlow()

    private val _stats = MutableStateFlow(TransportStats(txCount = 0, rxCount = 0, rttMs = null))
    override val stats: StateFlow<TransportStats> = _stats.asStateFlow()

    private val _incoming = MutableSharedFlow<IncomingMessage>(extraBufferCapacity = 32)
    override val incoming: SharedFlow<IncomingMessage> = _incoming.asSharedFlow()

    private val _failureReason = MutableStateFlow<String?>(null)
    override val failureReason: StateFlow<String?> = _failureReason.asStateFlow()

    private val _heartbeat = MutableStateFlow(HeartbeatSnapshot())
    override val heartbeat: StateFlow<HeartbeatSnapshot> = _heartbeat.asStateFlow()

    private val _reconnectAttempt = MutableStateFlow(0)
    override val reconnectAttempt: StateFlow<Int> = _reconnectAttempt.asStateFlow()

    // 离线占位永远不重连，因此不会进入 exhausted。
    private val _reconnectExhausted = MutableStateFlow(false)
    override val reconnectExhausted: StateFlow<Boolean> = _reconnectExhausted.asStateFlow()

    override suspend fun send(app: String, json: String): SendResult {
        // 离线态：不真正发送，返回标准错误。
        return SendResult(ok = false, error = "not-connected")
    }

    override suspend fun probeLink(timeoutMillis: Long): Boolean = false

    override suspend fun ensureConnected(timeoutMillis: Long): Boolean = false

    override suspend fun launchWatchApp(uri: String): SendResult =
        SendResult(ok = false, error = TransportErrorText.NOT_CONNECTED)

    override fun start() {
        _connection.value = ConnectionState.DISCONNECTED
    }

    override fun stop() {
        _connection.value = ConnectionState.DISCONNECTED
        _device.value = null
    }

    override fun restart() {
        stop()
        start()
    }
}
