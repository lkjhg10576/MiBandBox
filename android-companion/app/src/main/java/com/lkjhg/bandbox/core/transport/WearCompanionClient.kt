package com.lkjhg.bandbox.core.transport

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.lkjhg.bandbox.BuildConfig
import com.lkjhg.bandbox.core.log.LogBus
import com.lkjhg.bandbox.core.log.LogDirection
import com.lkjhg.bandbox.core.settings.SettingsStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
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
import java.util.concurrent.ConcurrentHashMap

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

    /** 唤醒手环并打开手环端 BandBox 指定页面。 */
    suspend fun launchApp(uri: String): SendResult =
        SendResult(ok = false, error = TransportErrorText.SDK_UNAVAILABLE)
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
 * - 每 5 秒发一轮双向心跳：`bandbox-hb` ping + `bandbox-lyrics`/`bandbox-otp` hello，
 *   同一 id 等任意一方回 pong；收到即记 RTT，连续 [HEARTBEAT_SILENT_THRESHOLD] 轮
 *   无 pong 判为 [HeartbeatState.SILENT]（只降级心跳状态，不触发重连）。
 * - 发送侧失败仍按原有阈值触发重连；同步功能用 [probeLink] 做发送前/超时后的
 *   链路判定，区分「手环在线未回执」与「手环应用无响应」。
 * - 每条收发都写 [LogBus]，文本经 [TransportSanitizer] 脱敏，只含 app/type/大小/摘要。
 */
class WearCompanionClient(
    private val settings: SettingsStore,
    private val logs: LogBus,
    private val transportFactory: (String) -> WearTransport = { mode ->
        // Release builds never use the mock transport (the R8 full-mode build strips
        // the unreachable MockWearTransport class entirely).
        if (BuildConfig.DEBUG && !mode.equals(MODE_XIAOMI, ignoreCase = true)) {
            MockWearTransport(logs = logs)
        } else {
            XiaomiWearTransport(logs)
        }
    },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val heartbeatIntervalMillis: Long = HEARTBEAT_INTERVAL_MILLIS,
    private val heartbeatPongTimeoutMillis: Long = HEARTBEAT_PONG_TIMEOUT_MILLIS,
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

    private val _heartbeat = MutableStateFlow(HeartbeatSnapshot())
    override val heartbeat: StateFlow<HeartbeatSnapshot> = _heartbeat.asStateFlow()

    /** 本轮 / 本次探活等待中的 pong 关联表（id → 等待信号）。 */
    private val pendingPongs = ConcurrentHashMap<String, CompletableDeferred<Unit>>()

    private val _reconnectAttempt = MutableStateFlow(0)
    override val reconnectAttempt: StateFlow<Int> = _reconnectAttempt.asStateFlow()

    private val _reconnectExhausted = MutableStateFlow(false)
    override val reconnectExhausted: StateFlow<Boolean> = _reconnectExhausted.asStateFlow()

    private var transport: WearTransport? = null
    private var started = false
    private var supervisorJob: Job? = null
    private val attemptJobs = mutableListOf<Job>()
    private var pongOutbox: Channel<Pair<String, String>>? = null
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
        _heartbeat.value = HeartbeatSnapshot()
        pendingPongs.clear()
        _reconnectAttempt.value = 0
        _reconnectExhausted.value = false
        lastLoggedFailure = null
    }

    override fun restart() {
        stop()
        start()
    }

    override suspend fun send(app: String, json: String): SendResult {
        val (current, error) = resolveTransportForAction(actionLabel = "发送", logApp = app)
        if (current == null) {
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

    override suspend fun launchWatchApp(uri: String): SendResult {
        val (current, error) = resolveTransportForAction(actionLabel = "唤醒手环", logApp = APP_DIAG)
        if (current == null) {
            return SendResult(ok = false, error = error)
        }
        val result = current.launchApp(uri)
        if (result.ok) {
            logs.add(LogDirection.SYS, APP_DIAG, "已唤醒手环并打开「从手机传输」（$uri）")
        } else {
            logs.add(LogDirection.SYS, APP_DIAG, "唤醒手环失败：${result.error ?: "unknown"}")
        }
        return result
    }

    /** 发送 / 拉起前校验连接并等待重连窗口，区分未连接、正在重连与重连耗尽。 */
    private suspend fun resolveTransportForAction(
        actionLabel: String,
        logApp: String,
    ): Pair<WearTransport?, String?> {
        // 自动重连已达上限：不再等待、不再自动重试，直接给出「连接失败」让用户手动重试。
        if (_reconnectExhausted.value) {
            logs.add(LogDirection.SYS, logApp, "${actionLabel}失败：${TransportErrorText.RECONNECT_EXHAUSTED}")
            return null to TransportErrorText.RECONNECT_EXHAUSTED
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
                logs.add(LogDirection.SYS, logApp, "${actionLabel}失败：$error")
                return null to error
            }
        }
        // 重连可能刚换了传输实例，这里重新取当前 transport，避免拿到已 stop 的旧实例。
        val current = transport
        if (current == null || _connection.value != ConnectionState.CONNECTED) {
            val error = if (started) TransportErrorText.RECONNECTING else TransportErrorText.NOT_CONNECTED
            logs.add(LogDirection.SYS, logApp, "${actionLabel}失败：$error")
            return null to error
        }
        return current to null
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
                _heartbeat.value = HeartbeatSnapshot()
                _failureReason.value = null
                _reconnectAttempt.value = 0
                _reconnectExhausted.value = false
                lastLoggedFailure = null
                backoff = reconnectDelayMillis
                retries = 0

                val loss = maintainConnection(target)
                // 连接丢失：保留原因并按一次失败计入重连续数，再决定继续还是放弃。
                _connection.value = ConnectionState.CONNECTING
                _heartbeat.value = HeartbeatSnapshot()
                pendingPongs.clear()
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
     * 心跳循环：每轮发一次双向心跳（hb ping + 两路 hello）并等 pong。
     *
     * - 收到 pong：双向正常，RTT 写入快照 / 统计；
     * - 发送成功但无 pong：[HeartbeatState.SILENT]（连续到阈值才降级），
     *   不触发重连——手环应用没运行不等于蓝牙断开；
     * - 发送失败：按 [heartbeatFailureThreshold] 连续失败才判定连接丢失。
     */
    private suspend fun heartbeatLoop(target: WearTransport): String {
        var failures = 0
        var misses = 0
        while (currentCoroutineContext().isActive) {
            if (_connection.value == ConnectionState.CONNECTED) {
                val outcome = try {
                    sendHeartbeat(target)
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    logs.add(LogDirection.SYS, APP_DIAG, "心跳异常：${e.message ?: e.javaClass.simpleName}")
                    HeartbeatOutcome.SEND_FAILED
                }
                when (outcome) {
                    HeartbeatOutcome.RESPONSIVE -> {
                        failures = 0
                        misses = 0
                    }
                    HeartbeatOutcome.SILENT -> {
                        // 发送侧正常，只是手环应用没回包：不累计发送失败，只降级心跳状态。
                        failures = 0
                        misses++
                        markHeartbeatMiss(misses)
                    }
                    HeartbeatOutcome.SEND_FAILED -> {
                        failures++
                        misses++
                        markHeartbeatMiss(misses)
                        if (failures >= heartbeatFailureThreshold) {
                            return "心跳连续 $heartbeatFailureThreshold 次失败，正在重连"
                        }
                    }
                }
            }
            delay(heartbeatIntervalMillis)
        }
        return "心跳已停止"
    }

    private fun markHeartbeatMiss(misses: Int) {
        val current = _heartbeat.value
        _heartbeat.value = current.copy(
            state = if (misses >= HEARTBEAT_SILENT_THRESHOLD) {
                HeartbeatState.SILENT
            } else {
                current.state
            },
            consecutiveMisses = misses,
        )
    }

    /**
     * 一轮心跳：同一个 id 同时发给 `bandbox-hb` ping 与两路 hello。
     *
     * 手环任意一处回 pong 都算链路双向可用：
     * - 新版手环应用的 pushInbox 直接应答 `bandbox-hb`（任意页面都可用）；
     * - 旧版手环应用由歌词传输页 / OTP 桥接页回 pong（兼容路径）。
     */
    private suspend fun sendHeartbeat(target: WearTransport): HeartbeatOutcome {
        val id = makeClientId("hb")
        val pong = CompletableDeferred<Unit>()
        pendingPongs[id] = pong
        val sentAt = nowMillis()
        try {
            val hb = target.send(APP_HEARTBEAT, envelope(APP_HEARTBEAT, "ping", id))
            if (!hb.ok) {
                logs.add(LogDirection.SYS, APP_DIAG, "心跳发送失败：${hb.error ?: "unknown"}")
                return HeartbeatOutcome.SEND_FAILED
            }
            val lyrics = target.send("bandbox-lyrics", envelope("bandbox-lyrics", "hello", id))
            if (!lyrics.ok) {
                logs.add(LogDirection.SYS, "bandbox-lyrics", "心跳发送失败：${lyrics.error ?: "unknown"}")
            }
            val otp = target.send("bandbox-otp", otpHello(id))
            if (!otp.ok) {
                logs.add(LogDirection.SYS, "bandbox-otp", "心跳发送失败：${otp.error ?: "unknown"}")
            }

            if (withTimeoutOrNull(heartbeatPongTimeoutMillis) { pong.await() } == null) {
                return HeartbeatOutcome.SILENT
            }

            val rtt = (nowMillis() - sentAt).toInt().coerceAtLeast(0)
            _heartbeat.value = HeartbeatSnapshot(
                state = HeartbeatState.RESPONSIVE,
                rttMs = rtt,
                lastPongAtMillis = System.currentTimeMillis(),
                consecutiveMisses = 0,
            )
            _stats.value = _stats.value.copy(rttMs = rtt)
            return HeartbeatOutcome.RESPONSIVE
        } finally {
            pendingPongs.remove(id)
        }
    }

    /**
     * 同步前 / 同步超时后的即时探活：发一次心跳并同步等 pong。
     *
     * 与后台心跳共用 [pendingPongs] 关联表，但使用独立 id，互不干扰。
     * 返回 false 表示「发送侧失败 / 手环未回包 / 未连接」，调用方据此给出
     * 失败或未确认结论，而不是把「SDK 发送成功」当成同步完成。
     */
    override suspend fun probeLink(timeoutMillis: Long): Boolean {
        if (!started || _reconnectExhausted.value) return false
        if (_connection.value != ConnectionState.CONNECTED) return false
        val current = transport ?: return false
        val id = makeClientId("lp")
        val pong = CompletableDeferred<Unit>()
        pendingPongs[id] = pong
        val sentAt = nowMillis()
        try {
            val hb = current.send(APP_HEARTBEAT, envelope(APP_HEARTBEAT, "ping", id))
            if (!hb.ok) {
                logs.add(LogDirection.SYS, APP_DIAG, "同步探活发送失败：${hb.error ?: "unknown"}")
                return false
            }
            // 旧版手环应用：页面级 hello → pong 作为兼容证据（发送失败不影响 hb 结论）。
            sendQuiet(current, "bandbox-lyrics", envelope("bandbox-lyrics", "hello", id))
            sendQuiet(current, "bandbox-otp", otpHello(id))

            if (withTimeoutOrNull(timeoutMillis) { pong.await() } == null) {
                logs.add(LogDirection.SYS, APP_DIAG, "同步探活超时：手环未回心跳")
                return false
            }
            val rtt = (nowMillis() - sentAt).toInt().coerceAtLeast(0)
            _heartbeat.value = HeartbeatSnapshot(
                state = HeartbeatState.RESPONSIVE,
                rttMs = rtt,
                lastPongAtMillis = System.currentTimeMillis(),
                consecutiveMisses = 0,
            )
            _stats.value = _stats.value.copy(rttMs = rtt)
            return true
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            logs.add(LogDirection.SYS, APP_DIAG, "同步探活异常：${e.message ?: e.javaClass.simpleName}")
            return false
        } finally {
            pendingPongs.remove(id)
        }
    }

    private enum class HeartbeatOutcome { RESPONSIVE, SILENT, SEND_FAILED }

    private fun startAttemptCollectors(target: WearTransport) {
        cancelAttemptJobs()
        val outbox = Channel<Pair<String, String>>(MAX_PENDING_PONGS)
        pongOutbox = outbox
        attemptJobs += scope.launch(start = CoroutineStart.UNDISPATCHED) {
            for ((app, json) in outbox) {
                sendQuiet(target, app, json)
            }
        }
        attemptJobs += scope.launch(start = CoroutineStart.UNDISPATCHED) {
            target.incoming.collect { msg -> handleIncoming(msg) }
        }
        attemptJobs += scope.launch(start = CoroutineStart.UNDISPATCHED) {
            target.device.collect { value -> _device.value = value }
        }
        attemptJobs += scope.launch(start = CoroutineStart.UNDISPATCHED) {
            target.rttMs.collect { value -> _stats.value = _stats.value.copy(rttMs = value) }
        }
    }

    private suspend fun handleIncoming(msg: IncomingMessage) {
        _stats.value = _stats.value.copy(rxCount = _stats.value.rxCount + 1)

        // 先完成心跳等待：pong 只用于链路判定，不写用户日志（避免每 5 秒刷屏）。
        if (msg.type == "pong") {
            idOf(msg.json)?.let { id -> pendingPongs[id]?.complete(Unit) }
        }

        when {
            msg.app == APP_HEARTBEAT -> Unit
            msg.app in KNOWN_APPS -> logs.add(
                LogDirection.RX,
                msg.app,
                TransportSanitizer.entryText(msg.type, msg.json)
            )
            else -> logs.add(LogDirection.SYS, msg.app, "未知 app：${msg.app}")
        }

        // 双向心跳的另一半：手环页面发来的 ping 由客户端统一回 pong，不依赖哪个页面开着。
        if (msg.type == "ping") replyPing(msg)

        _incoming.emit(msg)
    }

    /** 手环发来 ping 时原样回 pong（歌词 / OTP / 心跳协议同规则）；单 worker 消费有界队列，超额丢弃。 */
    private fun replyPing(msg: IncomingMessage) {
        if (msg.app !in KNOWN_APPS && msg.app != APP_HEARTBEAT) return
        val id = idOf(msg.json) ?: return
        val json = envelope(msg.app, "pong", id)
        pongOutbox?.trySend(msg.app to json)
    }

    /** 读取顶层字符串 id；非法 JSON / 缺失时返回 null。 */
    private fun idOf(json: String): String? = try {
        val element = JsonParser.parseString(json)
        if (!element.isJsonObject) {
            null
        } else {
            val id = element.asJsonObject.get("id")
            if (id != null && id.isJsonPrimitive && id.asJsonPrimitive.isString) id.asString else null
        }
    } catch (_: Exception) {
        null
    }

    /** OTP hello 负载（带手机 Unix 秒，手环用于时钟偏差提示）。 */
    private fun otpHello(id: String): String {
        val obj = JsonObject()
        obj.addProperty("app", "bandbox-otp")
        obj.addProperty("v", PROTOCOL_VERSION)
        obj.addProperty("type", "hello")
        obj.addProperty("id", id)
        obj.addProperty("time", System.currentTimeMillis() / 1000L)
        return obj.toString()
    }

    /** 兼容探测用的 best-effort 发送：失败静默，不打断主心跳等待。 */
    private suspend fun sendQuiet(target: WearTransport, app: String, json: String) {
        try {
            target.send(app, json)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    private fun nowMillis(): Long = System.nanoTime() / 1_000_000L

    private fun cancelAttemptJobs() {
        pongOutbox?.close()
        pongOutbox = null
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
        private const val MAX_PENDING_PONGS = 8
        const val MODE_MOCK = "mock"
        const val MODE_XIAOMI = "xiaomi"
        const val MODE_AUTO = "auto"
        const val HEARTBEAT_INTERVAL_MILLIS = 5_000L

        /** 单轮心跳等待 pong 的超时（手环应用级应答通常在百毫秒级）。 */
        const val HEARTBEAT_PONG_TIMEOUT_MILLIS = 3_000L

        /** 连续多少轮「发送成功但无 pong」才把心跳降级为 SILENT。 */
        const val HEARTBEAT_SILENT_THRESHOLD = 3

        /** 应用级双向心跳协议：手环 pushInbox 收到 ping/hello 直接回 pong。 */
        const val APP_HEARTBEAT = "bandbox-hb"

        const val RECONNECT_DELAY_MILLIS = 2_000L
        const val MAX_RECONNECT_DELAY_MILLIS = 30_000L
        const val SEND_CONNECT_TIMEOUT_MILLIS = 8_000L

        /** 心跳连续失败多少次才判定连接丢失（瞬时单次失败不重连）。 */
        const val HEARTBEAT_FAILURE_THRESHOLD = 3

        /** 自动重连上限：连续失败这么多次后停止自动重试，等待手动 [restart]。 */
        const val MAX_RECONNECT_ATTEMPTS = 10
        const val PROTOCOL_VERSION = 1
        const val APP_DIAG = "bandbox"

        val KNOWN_APPS = setOf(
            "bandbox-lyrics", "bandbox-otp", "bandbox-qr", "bandbox-note", "bandbox-feed", "bandbox-holiday", "bandbox-home",
        )
    }
}
