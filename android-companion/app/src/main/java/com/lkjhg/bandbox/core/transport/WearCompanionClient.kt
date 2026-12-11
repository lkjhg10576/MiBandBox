package com.lkjhg.bandbox.core.transport

import com.google.gson.JsonObject
import com.lkjhg.bandbox.core.log.LogBus
import com.lkjhg.bandbox.core.log.LogDirection
import com.lkjhg.bandbox.core.settings.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 单层传输抽象：实现方只负责「连上一台设备 / 发一帧 / 把收到的帧抛进来」。
 *
 * [WearCompanionClient] 在其之上统一维护连接状态、收发计数、RTT、心跳与日志脱敏。
 * Mock 与 Xiaomi 穿戴实现都只依赖该接口。
 */
interface WearTransport {

    val connection: StateFlow<ConnectionState>
    val device: StateFlow<ConnectedDevice?>
    val rttMs: StateFlow<Int?>
    val incoming: SharedFlow<IncomingMessage>

    /** 最近一次 [start] 失败的可读原因（成功时为 null），供重连界面 / 诊断展示。 */
    val failureReason: String? get() = null

    /** 建立连接（没有 SDK 时实现方应把状态置为 [ConnectionState.SDK_UNAVAILABLE]）。 */
    suspend fun start()

    /** 释放连接。实现方需可重复调用。 */
    fun stop()

    /** 发送一帧 UTF-8 JSON；成功返回 [SendResult.ok]。 */
    suspend fun send(app: String, json: String): SendResult
}

/**
 * 伴侣通信客户端：包装任意 [WearTransport]，提供状态、统计、心跳、重连与日志。
 *
 * - 传输通道按 [SettingsStore.transportMode] 选择：`xiaomi` 走 [XiaomiWearTransport]，
 *   其它值（`mock` / `auto` / 未知）走 [MockWearTransport]。
 * - [start] 后进入重连监督循环 [connectSupervisor]：未连上时按
 *   [reconnectDelayMillis] 起、每次翻倍、封顶 [maxReconnectDelayMillis] 的退避
 *   持续重试 [WearTransport.start]，直到 [stop]；连上后进入心跳维护，
 *   心跳连续失败到 [heartbeatFailureThreshold] 次才触发一次重连，不会一击致命。
 * - 每 5 秒发 `bandbox-lyrics` hello + `bandbox-otp` hello；发送统一走 [send]，
 *   未连接时先 [ensureConnected] 等一等，仍在重连则返回 `reconnecting`。
 * - 每条收发都写 [LogBus]，文本经 [TransportSanitizer] 脱敏，只含 app/type/大小/摘要。
 */
class WearCompanionClient(
    private val settings: SettingsStore,
    private val logs: LogBus,
    private val transportFactory: (String) -> WearTransport = { mode ->
        if (mode.equals(MODE_XIAOMI, ignoreCase = true)) {
            XiaomiWearTransport(logs)
        } else {
            MockWearTransport(logs = logs)
        }
    },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val heartbeatIntervalMillis: Long = HEARTBEAT_INTERVAL_MILLIS,
    private val reconnectDelayMillis: Long = RECONNECT_DELAY_MILLIS,
    private val maxReconnectDelayMillis: Long = MAX_RECONNECT_DELAY_MILLIS,
    private val sendConnectTimeoutMillis: Long = SEND_CONNECT_TIMEOUT_MILLIS,
    private val heartbeatFailureThreshold: Int = HEARTBEAT_FAILURE_THRESHOLD,
    private val maxReconnectAttempts: Int = MAX_RECONNECT_ATTEMPTS
) : CompanionClient {

    private val _connection = MutableStateFlow(ConnectionState.DISCONNECTED)
    override val connection: StateFlow<ConnectionState> = _connection.asStateFlow()

    private val _device = MutableStateFlow<ConnectedDevice?>(null)
    override val device: StateFlow<ConnectedDevice?> = _device.asStateFlow()

    private val _stats = MutableStateFlow(TransportStats(txCount = 0, rxCount = 0, rttMs = null))
    override val stats: StateFlow<TransportStats> = _stats.asStateFlow()

    private val _incoming = MutableSharedFlow<IncomingMessage>(extraBufferCapacity = 64)
    override val incoming: SharedFlow<IncomingMessage> = _incoming.asSharedFlow()

    private val _failureReason = MutableStateFlow<String?>(null)
    override val failureReason: StateFlow<String?> = _failureReason.asStateFlow()

    private val _reconnectAttempt = MutableStateFlow(0)
    override val reconnectAttempt: StateFlow<Int> = _reconnectAttempt.asStateFlow()

    private val _reconnectExhausted = MutableStateFlow(false)
    override val reconnectExhausted: StateFlow<Boolean> = _reconnectExhausted.asStateFlow()

    private var transport: WearTransport? = null
    private var started = false
    private var supervisorJob: Job? = null
    private val attemptJobs = mutableListOf<Job>()
    private var lastLoggedFailure: String? = null

    override fun start() {
        if (started) return
        started = true
        supervisorJob = scope.launch { connectSupervisor() }
    }

    override fun stop() {
        started = false
        supervisorJob?.cancel()
        supervisorJob = null
        cancelAttemptJobs()
        transport?.stop()
        transport = null
        _connection.value = ConnectionState.DISCONNECTED
        _device.value = null
        _failureReason.value = null
        _reconnectAttempt.value = 0
        _reconnectExhausted.value = false
        lastLoggedFailure = null
    }

    override fun restart() {
        stop()
        start()
    }

    override suspend fun send(app: String, json: String): SendResult {
        // 自动重连已达上限：不再等待、不再自动重试，直接给出「连接失败」让用户手动重试。
        if (_reconnectExhausted.value) {
            logs.add(LogDirection.SYS, app, "发送失败：${TransportErrorText.RECONNECT_EXHAUSTED}")
            return SendResult(ok = false, error = TransportErrorText.RECONNECT_EXHAUSTED)
        }
        if (_connection.value != ConnectionState.CONNECTED) {
            // 未连接：先等监督循环重连；彻底未连接与「正在重连」给出可区分的错误码。
            val error = if (!started) {
                TransportErrorText.NOT_CONNECTED
            } else if (ensureConnected(sendConnectTimeoutMillis)) {
                null
            } else {
                TransportErrorText.RECONNECTING
            }
            if (error != null) {
                logs.add(LogDirection.SYS, app, "发送失败：$error")
                return SendResult(ok = false, error = error)
            }
        }
        // 重连可能刚换了传输实例，这里重新取当前 transport，避免拿到已 stop 的旧实例。
        val current = transport
        if (current == null || _connection.value != ConnectionState.CONNECTED) {
            val error = if (started) TransportErrorText.RECONNECTING else TransportErrorText.NOT_CONNECTED
            logs.add(LogDirection.SYS, app, "发送失败：$error")
            return SendResult(ok = false, error = error)
        }
        val result = current.send(app, json)
        if (result.ok) {
            _stats.value = _stats.value.copy(txCount = _stats.value.txCount + 1)
            logs.add(
                LogDirection.TX,
                app,
                TransportSanitizer.entryText(TransportSanitizer.typeOf(json), json)
            )
        } else {
            logs.add(LogDirection.SYS, app, "发送失败：${result.error ?: "unknown"}")
        }
        return result
    }

    override suspend fun ensureConnected(timeoutMillis: Long): Boolean {
        if (_reconnectExhausted.value) return false
        if (_connection.value == ConnectionState.CONNECTED) return true
        if (!started) return false
        return withTimeoutOrNull(timeoutMillis) {
            connection.first { it == ConnectionState.CONNECTED }
        } != null
    }

    /**
     * 重连监督循环：连上→维护→断开→退避→再连，直到 [stop] 或达到 [maxReconnectAttempts]。
     *
     * [retries] 是「连续失败的重连次数」：首次连接为 0，掉线后的第一次重连计 1。
     * 每次失败后若已达上限则 [exhaust] 停止自动重试；否则计数加一并按退避继续。
     * 连上即清零 [retries] 与 [reconnectExhausted]。退避从 [reconnectDelayMillis]
     * 起指数翻倍并封顶 [maxReconnectDelayMillis]，成功后清零。
     */
    private suspend fun connectSupervisor() {
        var backoff = reconnectDelayMillis
        var retries = 0
        while (started && currentCoroutineContext().isActive) {
            _reconnectAttempt.value = retries
            val target = transportFactory(settings.transportMode.value)
            transport = target
            startAttemptCollectors(target)
            _connection.value = ConnectionState.CONNECTING
            _failureReason.value = null

            val startOk = try {
                target.start()
                true
            } catch (_: Exception) {
                false
            }
            if (!started) {
                target.stop()
                break
            }

            if (startOk && target.connection.value == ConnectionState.CONNECTED) {
                _connection.value = ConnectionState.CONNECTED
                _device.value = target.device.value
                _stats.value = _stats.value.copy(rttMs = target.rttMs.value)
                _failureReason.value = null
                _reconnectAttempt.value = 0
                _reconnectExhausted.value = false
                lastLoggedFailure = null
                backoff = reconnectDelayMillis
                retries = 0

                val loss = maintainConnection(target)
                // 连接丢失：保留原因并按一次失败计入重连续数，再决定继续还是放弃。
                _connection.value = ConnectionState.CONNECTING
                _failureReason.value = loss
                target.stop()
                cancelAttemptJobs()
                if (retries >= maxReconnectAttempts) {
                    exhaust(loss, ConnectionState.DISCONNECTED)
                    break
                }
                retries++
                _reconnectAttempt.value = retries
                delay(backoff)
                backoff = nextBackoff(backoff)
            } else {
                val state = target.connection.value
                // 传输层没给原因时按状态给人类可读文案，避免界面出现英文枚举。
                val reason = target.failureReason ?: when (state) {
                    ConnectionState.SDK_UNAVAILABLE -> "当前安装包未内置小米穿戴 SDK"
                    ConnectionState.APP_NOT_INSTALLED -> "未安装小米运动健康"
                    ConnectionState.CONNECTING -> "手环仍在连接中"
                    else -> "手环未连接或连接已断开"
                }
                _failureReason.value = reason
                target.stop()
                cancelAttemptJobs()
                if (retries >= maxReconnectAttempts) {
                    exhaust(reason, state)
                    break
                }
                retries++
                _reconnectAttempt.value = retries
                _connection.value = if (state == ConnectionState.CONNECTED) {
                    ConnectionState.DISCONNECTED
                } else {
                    state
                }
                if (reason != lastLoggedFailure) {
                    lastLoggedFailure = reason
                    logs.add(
                        LogDirection.SYS,
                        APP_DIAG,
                        "连接失败：$reason；${backoff}ms 后重试"
                    )
                }
                delay(backoff)
                backoff = nextBackoff(backoff)
            }
        }
    }

    /**
     * 达到自动重连上限：保留最后一次失败态，置 [reconnectExhausted]，退出监督循环。
     * 之后只能由用户手动 [restart] 重新尝试。
     */
    private fun exhaust(lastReason: String, state: ConnectionState) {
        _connection.value = if (state == ConnectionState.CONNECTED) {
            ConnectionState.DISCONNECTED
        } else {
            state
        }
        _failureReason.value = lastReason
        _reconnectAttempt.value = maxReconnectAttempts
        _reconnectExhausted.value = true
        logs.add(
            LogDirection.SYS,
            APP_DIAG,
            "已达重连上限（${maxReconnectAttempts} 次），停止自动重连；请手动重试"
        )
    }

    /**
     * 已连接阶段：并发跑「传输层断开监听」与「心跳」，任一先报丢失就返回原因。
     * 子协程挂在本协程作用域下，[stop] 取消监督循环时一并回收。
     */
    private suspend fun maintainConnection(target: WearTransport): String = coroutineScope {
        val loss = Channel<String>(Channel.CONFLATED)
        val watcher = launch {
            target.connection.collect { state ->
                if (state != ConnectionState.CONNECTED) {
                    loss.trySend("传输层报告连接断开（$state）")
                }
            }
        }
        val heartbeat = launch {
            loss.trySend(heartbeatLoop(target))
        }
        try {
            loss.receive()
        } finally {
            watcher.cancel()
            heartbeat.cancel()
        }
    }

    /**
     * 心跳循环：连续失败到 [heartbeatFailureThreshold] 次才判定丢失并返回原因，
     * 单次瞬时失败只计数、不触发重连。
     */
    private suspend fun heartbeatLoop(target: WearTransport): String {
        var failures = 0
        while (currentCoroutineContext().isActive) {
            if (_connection.value == ConnectionState.CONNECTED) {
                if (sendHeartbeat(target)) {
                    failures = 0
                } else {
                    failures++
                    if (failures >= heartbeatFailureThreshold) {
                        return "心跳连续 $heartbeatFailureThreshold 次失败，正在重连"
                    }
                }
            }
            delay(heartbeatIntervalMillis)
        }
        return "心跳已停止"
    }

    private suspend fun sendHeartbeat(target: WearTransport): Boolean {
        val lyricsId = makeClientId("hb")
        val lyricsJson = envelope("bandbox-lyrics", "hello", lyricsId)
        val lyricsResult = target.send("bandbox-lyrics", lyricsJson)
        if (!lyricsResult.ok) {
            logs.add(LogDirection.SYS, "bandbox-lyrics", "心跳发送失败：${lyricsResult.error ?: "unknown"}")
            return false
        }

        val otpId = makeClientId("oh")
        val otpObj = JsonObject()
        otpObj.addProperty("app", "bandbox-otp")
        otpObj.addProperty("v", PROTOCOL_VERSION)
        otpObj.addProperty("type", "hello")
        otpObj.addProperty("id", otpId)
        otpObj.addProperty("time", System.currentTimeMillis() / 1000L)
        val otpJson = otpObj.toString()
        val otpResult = target.send("bandbox-otp", otpJson)
        if (!otpResult.ok) {
            logs.add(LogDirection.SYS, "bandbox-otp", "心跳发送失败：${otpResult.error ?: "unknown"}")
            return false
        }
        return true
    }

    private fun startAttemptCollectors(target: WearTransport) {
        cancelAttemptJobs()
        attemptJobs += scope.launch {
            target.incoming.collect { msg -> handleIncoming(msg) }
        }
        attemptJobs += scope.launch {
            target.device.collect { value -> _device.value = value }
        }
        attemptJobs += scope.launch {
            target.rttMs.collect { value -> _stats.value = _stats.value.copy(rttMs = value) }
        }
    }

    private suspend fun handleIncoming(msg: IncomingMessage) {
        _stats.value = _stats.value.copy(rxCount = _stats.value.rxCount + 1)
        if (msg.app in KNOWN_APPS) {
            logs.add(
                LogDirection.RX,
                msg.app,
                TransportSanitizer.entryText(msg.type, msg.json)
            )
        } else {
            logs.add(LogDirection.SYS, msg.app, "未知 app：${msg.app}")
        }
        _incoming.emit(msg)
    }

    private fun cancelAttemptJobs() {
        attemptJobs.forEach { it.cancel() }
        attemptJobs.clear()
    }

    private fun nextBackoff(current: Long): Long =
        if (current >= maxReconnectDelayMillis) {
            maxReconnectDelayMillis
        } else {
            minOf(current * 2, maxReconnectDelayMillis)
        }

    private fun envelope(app: String, type: String, id: String): String {
        val obj = JsonObject()
        obj.addProperty("app", app)
        obj.addProperty("v", PROTOCOL_VERSION)
        obj.addProperty("type", type)
        obj.addProperty("id", id)
        return obj.toString()
    }

    private fun makeClientId(prefix: String): String =
        prefix + "-" + System.currentTimeMillis().toString(36) + "-" + (1000..9999).random()

    companion object {
        const val MODE_MOCK = "mock"
        const val MODE_XIAOMI = "xiaomi"
        const val MODE_AUTO = "auto"
        const val HEARTBEAT_INTERVAL_MILLIS = 5_000L
        const val RECONNECT_DELAY_MILLIS = 2_000L
        const val MAX_RECONNECT_DELAY_MILLIS = 30_000L
        const val SEND_CONNECT_TIMEOUT_MILLIS = 8_000L

        /** 心跳连续失败多少次才判定连接丢失（瞬时单次失败不重连）。 */
        const val HEARTBEAT_FAILURE_THRESHOLD = 3

        /** 自动重连上限：连续失败这么多次后停止自动重试，等待手动 [restart]。 */
        const val MAX_RECONNECT_ATTEMPTS = 10
        const val PROTOCOL_VERSION = 1
        const val APP_DIAG = "bandbox"

        val KNOWN_APPS = setOf("bandbox-lyrics", "bandbox-otp", "bandbox-qr", "bandbox-note")
    }
}
