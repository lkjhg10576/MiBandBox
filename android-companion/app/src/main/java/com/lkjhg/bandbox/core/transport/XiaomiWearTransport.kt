package com.lkjhg.bandbox.core.transport

import com.lkjhg.bandbox.core.log.LogBus
import com.lkjhg.bandbox.core.log.LogDirection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * 小米穿戴开放能力桥接扩展点。
 *
 * 仓库不提交闭源 AAR；本机 app/libs/ 存在 SDK 时由 AndroidXiaomiWearBridge 提供真实实现，
 * 没有 SDK 的 mock/开源构建则由 [XiaomiWearTransport] 报告 SDK_UNAVAILABLE，绝不假装连上真机。
 *
 * 实现本接口即可接入真机：
 * - [available]：SDK 是否可用（依赖是否安装 / 权限是否就绪）；
 * - [connect] / [disconnect]：建立与释放连接；
 * - [send]：把 UTF-8 JSON 帧发给手环，返回带错误码的 [SendResult]；
 * - [incomingMessages]：手环回执流，帧格式与 [IncomingMessage] 一致；
 * - [connection]：服务/连接真实状态（ServiceApi 回调 + NodeApi 查询/订阅驱动）。
 */
interface XiaomiWearBridge {
    val available: Boolean
    val deviceName: String?
    val deviceVersionName: String?
    val incomingMessages: Flow<IncomingMessage>

    /** 连接失败时给出的具体状态（如 APP_NOT_INSTALLED）；null 表示普通断开。 */
    val failureState: ConnectionState?

    /** 连接失败的可读原因，写日志与界面引导用。 */
    val failureDetail: String?

    /**
     * 真实连接状态：由 ServiceApi 回调与 NodeApi 的 ITEM_CONNECTION 查询/订阅驱动。
     * 传输层镜像它，服务断开时 [WearCompanionClient] 据此触发重连。
     */
    val connection: StateFlow<ConnectionState>

    suspend fun connect(): Boolean

    /** 发一帧；失败时 [SendResult.error] 必须是 [TransportErrorText] 里的错误码。 */
    suspend fun send(pkg: String, json: String): SendResult

    /** 唤醒手环并在手环端打开指定页面。 */
    suspend fun launchApp(uri: String): SendResult =
        SendResult(ok = false, error = TransportErrorText.SDK_UNAVAILABLE)

    fun disconnect()
}

/**
 * 小米穿戴传输通道。
 *
 * 没有 SDK（bridge == null 或 [XiaomiWearBridge.available] == false）时：
 * - [start] 把状态置为 [ConnectionState.SDK_UNAVAILABLE]；
 * - 写一条 SYS 日志「当前安装包未内置小米穿戴 SDK」；
 * - [send] 返回失败，不会伪造已连通真机。
 * 打包了 AAR 的 release 包由 [AndroidXiaomiWearBridge] 提供真实 bridge。
 */
class XiaomiWearTransport(
    private val logs: LogBus? = null,
    private val bridge: XiaomiWearBridge? = null
) : WearTransport {

    private val _connection = MutableStateFlow(ConnectionState.DISCONNECTED)
    override val connection: StateFlow<ConnectionState> = _connection.asStateFlow()

    private val _device = MutableStateFlow<ConnectedDevice?>(null)
    override val device: StateFlow<ConnectedDevice?> = _device.asStateFlow()

    private val _rttMs = MutableStateFlow<Int?>(null)
    override val rttMs: StateFlow<Int?> = _rttMs.asStateFlow()

    private val _incoming = MutableSharedFlow<IncomingMessage>(extraBufferCapacity = 64)
    override val incoming: SharedFlow<IncomingMessage> = _incoming.asSharedFlow()

    override val failureReason: String?
        get() = bridge?.failureDetail

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var incomingJob: Job? = null
    private var bridgeJob: Job? = null

    override suspend fun start() {
        val current = bridge
        if (current == null || !current.available) {
            _connection.value = ConnectionState.SDK_UNAVAILABLE
            logs?.add(
                LogDirection.SYS,
                APP_DIAG,
                "当前安装包未内置小米穿戴 SDK（mock/开源构建）"
            )
            return
        }

        _connection.value = ConnectionState.CONNECTING
        // 先订阅入站流再建立连接，防止 addMessageListener 注册后立即到达的消息在订阅前被丢弃。
        incomingJob?.cancel()
        incomingJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            current.incomingMessages.collect { message -> _incoming.emit(message) }
        }
        val connected = try {
            current.connect()
        } catch (_: Exception) {
            false
        }
        if (!connected) {
            incomingJob?.cancel()
            incomingJob = null
            _connection.value = current.failureState ?: ConnectionState.DISCONNECTED
            logs?.add(
                LogDirection.SYS,
                APP_DIAG,
                current.failureDetail ?: "小米穿戴连接失败"
            )
            return
        }

        _connection.value = ConnectionState.CONNECTED
        _device.value = ConnectedDevice(
            name = current.deviceName ?: "小米穿戴设备",
            versionName = current.deviceVersionName ?: ""
        )
        _rttMs.value = null

        bridgeJob?.cancel()
        bridgeJob = scope.launch {
            // 镜像桥接层的真实连接态：服务断开 / NodeApi 连接态变化会经此传给客户端触发重连。
            // 启动期的初始 DISCONNECTED 不镜像，避免覆盖本次 start 刚建立的 CONNECTED。
            current.connection.collect { state ->
                if (state == ConnectionState.CONNECTED ||
                    _connection.value == ConnectionState.CONNECTED
                ) {
                    _connection.value = state
                }
            }
        }
    }

    override fun stop() {
        incomingJob?.cancel()
        incomingJob = null
        bridgeJob?.cancel()
        bridgeJob = null
        bridge?.disconnect()
        _connection.value = ConnectionState.DISCONNECTED
        _device.value = null
        _rttMs.value = null
    }

    override suspend fun send(app: String, json: String): SendResult {
        val current = bridge
        if (current == null || !current.available) {
            return SendResult(ok = false, error = TransportErrorText.SDK_UNAVAILABLE)
        }
        if (_connection.value != ConnectionState.CONNECTED) {
            return SendResult(ok = false, error = TransportErrorText.NOT_CONNECTED)
        }
        // 错误码由桥接层穿透（含签名校验失败），不再统一压成 send-failed。
        return try {
            current.send(TARGET_PKG, json)
        } catch (_: Exception) {
            SendResult(ok = false, error = TransportErrorText.SEND_FAILED)
        }
    }

    override suspend fun launchApp(uri: String): SendResult {
        val current = bridge
        if (current == null || !current.available) {
            return SendResult(ok = false, error = TransportErrorText.SDK_UNAVAILABLE)
        }
        if (_connection.value != ConnectionState.CONNECTED) {
            return SendResult(ok = false, error = TransportErrorText.NOT_CONNECTED)
        }
        return try {
            current.launchApp(uri)
        } catch (_: Exception) {
            SendResult(ok = false, error = TransportErrorText.SEND_FAILED)
        }
    }

    companion object {
        const val APP_DIAG = "xiaomi"

        /** 手环端 BandBox 快应用包名（各协议 TARGET_PKG 一致）。 */
        const val TARGET_PKG = "com.lkjhg.bandbox"
    }
}
