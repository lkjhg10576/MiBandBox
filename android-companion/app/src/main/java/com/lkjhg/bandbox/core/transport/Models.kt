package com.lkjhg.bandbox.core.transport

import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * 手环连接状态。与通信底座实现解耦，UI 只消费该枚举。
 */
enum class ConnectionState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    APP_NOT_INSTALLED,
    SDK_UNAVAILABLE
}

/**
 * 当前连接的手环设备。
 *
 * @param name 设备展示名（如「小米手环 10」）
 * @param versionName 手环端 BandBox 快应用版本名
 */
data class ConnectedDevice(
    val name: String,
    val versionName: String
)

/**
 * 一条从手环收到的原始消息。
 *
 * @param app 协议路由字段（bandbox-lyrics / bandbox-otp / bandbox-qr / bandbox-note）
 * @param type 消息类型（hello / pong / chunk / ...）
 * @param json 原始 UTF-8 JSON 文本
 * @param atMillis 本地接收时间（毫秒）
 */
data class IncomingMessage(
    val app: String,
    val type: String,
    val json: String,
    val atMillis: Long
)

/**
 * 传输统计。
 *
 * @param txCount 累计发送条数
 * @param rxCount 累计接收条数
 * @param rttMs 最近一次心跳往返时延，未测得为 null
 */
data class TransportStats(
    val txCount: Int,
    val rxCount: Int,
    val rttMs: Int?
)

/**
 * 发送结果。
 *
 * @param ok 是否成功
 * @param error 失败原因（成功时为 null）
 */
data class SendResult(
    val ok: Boolean,
    val error: String? = null
)

/**
 * 伴侣通信客户端抽象。UI / 功能页只依赖该接口，具体实现由通信底座提供。
 */
interface CompanionClient {
    val connection: StateFlow<ConnectionState>
    val device: StateFlow<ConnectedDevice?>
    val stats: StateFlow<TransportStats>
    val incoming: SharedFlow<IncomingMessage>

    /**
     * 双向心跳快照：手环是否回了 pong、最近一次 RTT。
     * `SILENT` 表示发送侧正常但手环应用一直没回包（可能未运行/未打开）。
     */
    val heartbeat: StateFlow<HeartbeatSnapshot>

    /** 最近一次连接失败的可读原因（重连成功时清空），供界面 / 诊断展示。 */
    val failureReason: StateFlow<String?>

    /** 当前重连轮次（0 = 未在重连），供界面显示「正在重连（第 N 次）」。 */
    val reconnectAttempt: StateFlow<Int>

    /**
     * 自动重连是否已达上限。true = 已停止自动重试，等待 [restart] 手动重试；
     * 此时 [send] 直接返回「连接失败」，[ensureConnected] 返回 false。
     */
    val reconnectExhausted: StateFlow<Boolean>

    suspend fun send(app: String, json: String): SendResult

    /**
     * 立即发一次双向心跳探测（ping → 等 pong），用于同步前确认链路真的可达。
     *
     * 与后台 5 秒心跳不同：这里同步等待回执并返回结果，超时即判失败；
     * 未连接 / 自动重连耗尽 / 通道发送失败时直接返回 false。
     */
    suspend fun probeLink(timeoutMillis: Long): Boolean

    /**
     * 未连接时先尝试重连，最多等待 [timeoutMillis]；连上返回 true。
     * 调用方（发送前）据此区分「正在重连」与「彻底未连接」。
     */
    suspend fun ensureConnected(timeoutMillis: Long): Boolean

    /**
     * 唤醒手环并打开手环端 BandBox 指定页面（默认「从手机传输」页 `/pages/set/transfer`）。
     */
    suspend fun launchWatchApp(uri: String = DEFAULT_WATCH_URI): SendResult =
        SendResult(ok = false, error = TransportErrorText.NOT_CONNECTED)

    fun start()
    fun stop()
    fun restart()

    companion object {
        const val DEFAULT_WATCH_URI = "/pages/set/transfer"
    }
}

/**
 * 双向心跳状态。
 */
enum class HeartbeatState {
    /** 刚连上，尚未完成一次 ping/pong 往返。 */
    UNKNOWN,

    /** 最近一次心跳收到了手环 pong，链路双向正常。 */
    RESPONSIVE,

    /** 连续多次心跳只发出、未收到 pong（手环应用未运行或单向通道）。 */
    SILENT,
}

/**
 * 双向心跳快照。
 *
 * @param state 当前心跳状态
 * @param rttMs 最近一次 pong 往返时延（毫秒），未测得为 null
 * @param lastPongAtMillis 最近一次收到 pong 的本机时间（毫秒），未测得为 null
 * @param consecutiveMisses 连续未收到 pong 的次数（收到 pong 清零）
 */
data class HeartbeatSnapshot(
    val state: HeartbeatState = HeartbeatState.UNKNOWN,
    val rttMs: Int? = null,
    val lastPongAtMillis: Long? = null,
    val consecutiveMisses: Int = 0,
)
