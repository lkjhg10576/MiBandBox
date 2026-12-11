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
     * 未连接时先尝试重连，最多等待 [timeoutMillis]；连上返回 true。
     * 调用方（发送前）据此区分「正在重连」与「彻底未连接」。
     */
    suspend fun ensureConnected(timeoutMillis: Long): Boolean

    fun start()
    fun stop()
    fun restart()
}
