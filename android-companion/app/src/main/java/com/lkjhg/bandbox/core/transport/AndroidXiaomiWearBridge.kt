package com.lkjhg.bandbox.core.transport

import android.content.Context
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.lkjhg.bandbox.BuildConfig
import com.lkjhg.bandbox.core.log.LogBus
import com.lkjhg.bandbox.core.log.LogDirection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * 小米穿戴开放能力 SDK 的真实桥接实现。
 *
 * 只在 APK 里打包了 xms-wearable AAR 时可用；AAR 不存在时 [available] 为 false，
 * [XiaomiWearTransport] 会照旧报告 SDK_UNAVAILABLE。仓库本身不包含这个闭源 AAR，
 * 由 scripts/fetch-wear-sdk.sh 下载到被 gitignore 的 app/libs/。
 *
 * 连接流程：SDK 类存在 → 小米运动健康/穿戴服务可见 → 主线程注册服务监听 →
 * 确认 XMS_WEARABLE_SERVICE 绑定就绪（含死 Binder 自愈与超时重置）→ 取已连接手环 →
 * 申请 DEVICE_MANAGER（不强绑未使用的 NOTIFY；后台不强弹授权框）→ 注册消息监听
 * （保留真实错误，修复 SDK 残留 d.l 死锁）→ NodeApi.query + subscribeConnection 组合复核
 * （[ConnectionGate]）→ 报 CONNECTED。
 *
 * nodeId 在拿到 node 后立即赋值：此后任一步失败都经 [releaseConnectionResources]
 * 清掉监听与订阅，避免旧 proxy 泄漏到下一次 connect。服务断开 / 连接态变化经
 * [connection] 传给传输层，由 [WearCompanionClient] 触发重连。
 */
class AndroidXiaomiWearBridge(
    private val context: Context,
    private val logs: LogBus? = null,
    private val isForeground: () -> Boolean = { true },
) : XiaomiWearBridge {

    private val gson = Gson()

    private val _incoming = MutableSharedFlow<IncomingMessage>(extraBufferCapacity = 64)
    override val incomingMessages: Flow<IncomingMessage> = _incoming.asSharedFlow()

    private val _connection = MutableStateFlow(ConnectionState.DISCONNECTED)
    override val connection: StateFlow<ConnectionState> = _connection.asStateFlow()

    override val available: Boolean
        get() = XiaomiWearSdkBridge.isSdkPresent()

    @Volatile
    private var nodeId: String? = null
    @Volatile
    private var nodeName: String? = null
    @Volatile
    private var serviceConnected = false
    private val connectionEpoch = AtomicLong(0L)
    private val pendingForegroundPermissionRetry = AtomicBoolean(false)

    private var lastFailureState: ConnectionState? = null
    private var lastFailureDetail: String? = null

    /** 若上次连接因处于后台而未弹授权框，返回 true 并清标记（供回前台自动重试）。 */
    fun consumeForegroundPermissionRetry(): Boolean =
        pendingForegroundPermissionRetry.getAndSet(false)

    override val failureState: ConnectionState?
        get() = lastFailureState
    override val failureDetail: String?
        get() = lastFailureDetail

    override val deviceName: String?
        get() = nodeName

    override val deviceVersionName: String?
        get() = BuildConfig.VERSION_NAME

    private val serviceListener = object : WearServiceListener {
        override fun onServiceConnected() {
            serviceConnected = true
            logs?.add(LogDirection.SYS, APP_DIAG, "小米穿戴服务已连接")
        }

        override fun onServiceDisconnected() {
            serviceConnected = false
            logs?.add(LogDirection.SYS, APP_DIAG, "小米穿戴服务已断开")
            // 服务断开：立即把连接态置断开，客户端监督循环据此重连。
            _connection.value = ConnectionState.DISCONNECTED
        }
    }

    override suspend fun connect(): Boolean {
        val epoch = connectionEpoch.incrementAndGet()
        pendingForegroundPermissionRetry.set(false)
        lastFailureState = null
        lastFailureDetail = null
        _connection.value = ConnectionState.CONNECTING

        if (!XiaomiWearSdkBridge.isSdkPresent()) {
            fail(ConnectionState.SDK_UNAVAILABLE, "安装包未内置小米穿戴 SDK")
            _connection.value = ConnectionState.SDK_UNAVAILABLE
            return false
        }
        if (!XiaomiWearSdkBridge.isHostInstalled(context)) {
            fail(ConnectionState.APP_NOT_INSTALLED, "未安装小米运动健康，无法连接手环")
            _connection.value = ConnectionState.APP_NOT_INSTALLED
            return false
        }

        return try {
            // 先在主线程注册服务监听，再确认服务绑定就绪（修复异步 bind / 死 Binder / 卡死重绑）。
            XiaomiWearSdkBridge.registerServiceListener(context, serviceListener)
            XiaomiWearSdkBridge.ensureServiceBound(context) { diag ->
                logs?.add(LogDirection.SYS, APP_DIAG, diag)
            }
            if (epoch != connectionEpoch.get()) {
                releaseConnectionResources()
                return false
            }
            serviceConnected = true

            val nodes = XiaomiWearSdkBridge.connectedNodes(context)
            logs?.add(
                LogDirection.SYS,
                APP_DIAG,
                "已发现 ${nodes.size} 台设备：${nodes.joinToString("、") { it.name }}",
            )

            var lastError: WearSdkError? = null
            for (node in nodes) {
                if (epoch != connectionEpoch.get() || !serviceConnected) {
                    releaseConnectionResources()
                    _connection.value = ConnectionState.DISCONNECTED
                    return false
                }
                val connected = try {
                    tryConnectNode(node, epoch)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: WearSdkError) {
                    releaseConnectionResources()
                    if (WearNodePolicy.shouldTryNextNode(e)) {
                        lastError = e
                        false
                    } else {
                        throw e
                    }
                }
                if (connected) return true
                if (pendingForegroundPermissionRetry.get() ||
                    lastFailureDetail?.contains("未授予权限") == true
                ) {
                    return false
                }
            }
            if (lastError != null && lastFailureDetail == null) {
                throw lastError
            }
            false
        } catch (e: CancellationException) {
            releaseConnectionResources()
            throw e
        } catch (e: WearSdkError.ForegroundRequiredForPermission) {
            pendingForegroundPermissionRetry.set(true)
            fail(ConnectionState.DISCONNECTED, e.message ?: "请打开 BandBox 后授予「设备管理」权限")
            releaseConnectionResources()
            _connection.value = ConnectionState.DISCONNECTED
            false
        } catch (e: WearSdkError) {
            val state = mapState(e)
            fail(state, e.message ?: "小米穿戴连接失败")
            releaseConnectionResources()
            _connection.value = state
            false
        } catch (e: Exception) {
            fail(ConnectionState.DISCONNECTED, "小米穿戴连接失败：${e.message ?: "未知错误"}")
            releaseConnectionResources()
            _connection.value = ConnectionState.DISCONNECTED
            false
        }
    }

    private suspend fun tryConnectNode(node: WearNode, epoch: Long): Boolean {
        // 先落 nodeId：后续任一步失败都能经 releaseConnectionResources() 清干净，
        // 不会出现「nodeId 未赋值 → disconnect 不 removeMessageListener」的泄漏。
        nodeId = node.id
        nodeName = node.name

        val permission = XiaomiWearSdkBridge.ensurePermissions(
            context = context,
            nodeId = node.id,
            allowRequestDialog = isForeground(),
        )
        if (!permission.allGranted) {
            val denied = permission.deniedNames
                .map { PermissionGate.displayName(it) }
                .joinToString("、")
                .ifEmpty { "设备管理" }
            fail(
                ConnectionState.DISCONNECTED,
                "未授予权限：$denied，请在小米运动健康弹窗中允许",
            )
            releaseConnectionResources()
            _connection.value = ConnectionState.DISCONNECTED
            return false
        }

        XiaomiWearSdkBridge.addMessageListener(
            context,
            node.id,
        ) { _, payload ->
            if (epoch != connectionEpoch.get()) return@addMessageListener
            val json = String(payload, Charsets.UTF_8)
            val (app, type) = parseEnvelope(json)
            _incoming.tryEmit(
                IncomingMessage(
                    app = app,
                    type = type,
                    json = json,
                    atMillis = System.currentTimeMillis(),
                )
            )
        }

        // 用 query + subscribe 组合复核真实连接态：服务在但手环没连上时不能报
        // CONNECTED；查询不可用时按订阅结果决定，绝不把「未知」当通过。
        var queryResult = XiaomiWearSdkBridge.queryConnectionDetailed(context, node.id)
        if (queryResult.connected == false) {
            // 部分手机在服务刚绑定完成时首查返回瞬时 false，短暂停顿复查一次。
            delay(QUERY_RETRY_DELAY_MS)
            queryResult = XiaomiWearSdkBridge.queryConnectionDetailed(context, node.id)
        }
        val queried = queryResult.connected
        if (queryResult.error != null) {
            logs?.add(LogDirection.SYS, APP_DIAG, "连接态查询失败：${queryResult.error}")
        } else if (queried == false) {
            logs?.add(LogDirection.SYS, APP_DIAG, "连接态查询返回未连接：${node.name}")
        }

        val subscribeResult = XiaomiWearSdkBridge.subscribeConnectionDetailed(context, node.id) { connected ->
            if (epoch == connectionEpoch.get()) {
                _connection.value =
                    if (connected) ConnectionState.CONNECTED else ConnectionState.DISCONNECTED
            }
        }
        val subscribed = subscribeResult.ok
        if (!subscribed && subscribeResult.error != null) {
            logs?.add(LogDirection.SYS, APP_DIAG, "连接态订阅失败：${subscribeResult.error}")
        }

        val decision = ConnectionGate.decide(queried, subscribed)
        if (!decision.connected) {
            fail(
                ConnectionState.DISCONNECTED,
                decision.failureDetail ?: "无法确认手环连接状态",
            )
            releaseConnectionResources()
            _connection.value = ConnectionState.DISCONNECTED
            return false
        }
        if (decision.subscriptionFallback) {
            logs?.add(
                LogDirection.SYS,
                APP_DIAG,
                "连接态复核不可用，改用订阅监听",
            )
        } else if (decision.subscriptionDegraded) {
            logs?.add(
                LogDirection.SYS,
                APP_DIAG,
                "连接态订阅失败，仍按查询结果保持连接（失去变化推送）",
            )
        }

        if (epoch != connectionEpoch.get() || !serviceConnected) {
            releaseConnectionResources()
            _connection.value = ConnectionState.DISCONNECTED
            return false
        }
        _connection.value = ConnectionState.CONNECTED

        val watchInstalled = XiaomiWearSdkBridge.isWatchAppInstalled(context, node.id)
        if (watchInstalled == false) {
            logs?.add(
                LogDirection.SYS,
                APP_DIAG,
                "手环端未安装 BandBox（已连接，发送可能失败）",
            )
        }
        logs?.add(LogDirection.SYS, APP_DIAG, "已连接 ${node.name}")
        return true
    }

    override suspend fun send(pkg: String, json: String): SendResult {
        val id = nodeId ?: return SendResult(ok = false, error = TransportErrorText.NOT_CONNECTED)
        return try {
            // SDK 按「手机 App 包名 + 签名」把消息路由到手环上同包的快应用，
            // sendMessage 本身只需要 nodeId；pkg 保留在接口里用于日志/未来扩展。
            XiaomiWearSdkBridge.sendMessage(context, id, json.toByteArray(Charsets.UTF_8))
            SendResult(ok = true)
        } catch (e: WearSdkError) {
            logs?.add(LogDirection.SYS, APP_DIAG, "发送失败：${e.message ?: "未知"}")
            SendResult(ok = false, error = sdkErrorToCode(e))
        } catch (e: Exception) {
            logs?.add(LogDirection.SYS, APP_DIAG, "发送失败：${e.message ?: "未知"}")
            SendResult(ok = false, error = TransportErrorText.SEND_FAILED)
        }
    }

    override suspend fun launchApp(uri: String): SendResult {
        val id = nodeId ?: return SendResult(ok = false, error = TransportErrorText.NOT_CONNECTED)
        return try {
            XiaomiWearSdkBridge.launchWearApp(context, id, uri)
            SendResult(ok = true)
        } catch (e: WearSdkError) {
            logs?.add(LogDirection.SYS, APP_DIAG, "唤醒手环失败：${e.message ?: "未知"}")
            SendResult(ok = false, error = sdkErrorToCode(e))
        } catch (e: Exception) {
            logs?.add(LogDirection.SYS, APP_DIAG, "唤醒手环失败：${e.message ?: "未知"}")
            SendResult(ok = false, error = TransportErrorText.SEND_FAILED)
        }
    }

    override fun disconnect() {
        connectionEpoch.incrementAndGet()
        serviceConnected = false
        releaseConnectionResources()
        XiaomiWearSdkBridge.unregisterServiceListener(context)
        _connection.value = ConnectionState.DISCONNECTED
    }

    /**
     * 释放本次连接在 SDK 侧的资源（消息监听 + 连接态订阅）并清空 nodeId。
     *
     * 幂等：nodeId 为空时只置状态、不重复调 SDK；任何「注册监听之后」的失败路径
     * 都必须调用它，避免 proxy / 订阅泄漏到下一次 connect。
     */
    private fun releaseConnectionResources() {
        val id = nodeId
        nodeId = null
        nodeName = null
        if (id != null) {
            XiaomiWearSdkBridge.removeMessageListener(context, id)
            XiaomiWearSdkBridge.unsubscribeConnection(context, id)
        }
    }

    private fun parseEnvelope(json: String): Pair<String, String> {
        return try {
            val obj = gson.fromJson(json, JsonObject::class.java)
            val app = obj?.get("app")?.takeIf { it.isJsonPrimitive }?.asString ?: "unknown"
            val type = obj?.get("type")?.takeIf { it.isJsonPrimitive }?.asString ?: "unknown"
            app to type
        } catch (_: Exception) {
            "unknown" to "unknown"
        }
    }

    private fun fail(state: ConnectionState, detail: String) {
        lastFailureState = state
        lastFailureDetail = detail
        logs?.add(LogDirection.SYS, APP_DIAG, detail)
    }

    private fun mapState(error: WearSdkError): ConnectionState {
        return when (error) {
            is WearSdkError.HostNotInstalled -> ConnectionState.APP_NOT_INSTALLED
            is WearSdkError.SdkUnavailable -> ConnectionState.SDK_UNAVAILABLE
            else -> ConnectionState.DISCONNECTED
        }
    }

    /** WearSdkError → [TransportErrorText] 错误码，保证签名不符等具体原因能穿透到页面。 */
    private fun sdkErrorToCode(error: WearSdkError): String {
        return when (error) {
            is WearSdkError.SignatureVerifyFailed -> TransportErrorText.SIGNATURE_MISMATCH
            is WearSdkError.PermissionDenied -> TransportErrorText.PERMISSION_DENIED
            is WearSdkError.WatchAppNotInstalled -> TransportErrorText.APP_NOT_INSTALLED
            is WearSdkError.DeviceDisconnected -> TransportErrorText.NOT_CONNECTED
            is WearSdkError.SdkUnavailable -> TransportErrorText.SDK_UNAVAILABLE
            is WearSdkError.Timeout -> TransportErrorText.TIMEOUT
            else -> TransportErrorText.SEND_FAILED
        }
    }

    private companion object {
        const val APP_DIAG = "xiaomi"
        const val QUERY_RETRY_DELAY_MS = 300L
    }
}
