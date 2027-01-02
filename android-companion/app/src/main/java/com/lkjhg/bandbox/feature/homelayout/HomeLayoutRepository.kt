package com.lkjhg.bandbox.feature.homelayout

import com.lkjhg.bandbox.core.transport.CompanionClient
import com.lkjhg.bandbox.core.transport.ConnectionState
import com.lkjhg.bandbox.core.transport.IncomingMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.withTimeoutOrNull

/** 从手环拉取首页配置的结果。 */
sealed class LoadLayoutResult {
    data class Success(val deviceName: String, val state: HomeLayoutState) : LoadLayoutResult()
    data class Disconnected(val message: String) : LoadLayoutResult()
    data class UnsupportedWatch(val message: String) : LoadLayoutResult()
    data class UnsupportedProfile(val deviceName: String, val state: HomeLayoutState) : LoadLayoutResult()
    data class Failed(val message: String) : LoadLayoutResult()
}

/** 将编辑草稿保存到手环的结果。 */
sealed class SaveLayoutResult {
    data class Saved(val state: HomeLayoutState?) : SaveLayoutResult()
    data class Conflict(val latest: HomeLayoutState?, val message: String) : SaveLayoutResult()
    data class DeviceChanged(val message: String) : SaveLayoutResult()
    data class Unconfirmed(val message: String) : SaveLayoutResult()
    data class Failed(val reason: String, val message: String) : SaveLayoutResult()
}

/**
 * `bandbox-home` v1 双向同步收发器。
 *
 * - 拉取前先 `probeLink()` 真往返探活，区分「蓝牙断开/应用未打开」与「旧版手环不支持本协议」；
 * - 保存前再次探活并核对设备名，收到对应请求 id 的 `ack` 才报成功；
 * - 等待回执期间监听断连，超时后再探活一次，避免把「未确认」误报为「已保存」。
 */
class HomeLayoutRepository(
    private val client: CompanionClient,
    private val probeTimeoutMillis: Long = 2_500L,
    private val replyTimeoutMillis: Long = 4_500L,
    private val ensureConnectedTimeoutMillis: Long = 3_000L,
) {
    suspend fun fetchState(): LoadLayoutResult = coroutineScope {
        if (client.connection.value != ConnectionState.CONNECTED) {
            client.ensureConnected(ensureConnectedTimeoutMillis)
        }
        if (client.connection.value != ConnectionState.CONNECTED) {
            return@coroutineScope LoadLayoutResult.Disconnected("未连接到手环，请先连接设备")
        }
        if (!client.probeLink(probeTimeoutMillis)) {
            return@coroutineScope LoadLayoutResult.Disconnected("未收到手环应用响应，请唤醒手环并打开 BandBox")
        }

        val deviceName = client.device.value?.name?.takeIf { it.isNotBlank() } ?: "手环设备"
        val reqId = HomeLayoutProtocol.newId("get")
        val replyDeferred = async(start = CoroutineStart.UNDISPATCHED) {
            client.incoming
                .mapNotNull(::parseHomeMessage)
                .first { it.id == reqId }
        }
        val disconnectDeferred = async(start = CoroutineStart.UNDISPATCHED) {
            client.connection.filter { it != ConnectionState.CONNECTED }.first()
        }

        try {
            val sendRes = client.send(
                HomeLayoutProtocol.APP_ID,
                HomeLayoutProtocol.encodeGet(reqId),
            )
            if (!sendRes.ok) {
                return@coroutineScope LoadLayoutResult.Failed(sendRes.error ?: "读取请求发送失败")
            }

            val msg = withTimeoutOrNull(replyTimeoutMillis) {
                kotlinx.coroutines.selects.select<HomeLayoutProtocol.ParsedMessage?> {
                    replyDeferred.onAwait { it }
                    disconnectDeferred.onAwait { null }
                }
            }
            if (msg == null) {
                if (client.connection.value != ConnectionState.CONNECTED) {
                    return@coroutineScope LoadLayoutResult.Disconnected("读取过程中连接已断开")
                }
                val stillAlive = client.probeLink(probeTimeoutMillis)
                return@coroutineScope if (stillAlive) {
                    LoadLayoutResult.UnsupportedWatch("当前手环端 BandBox 版本较旧，暂不支持首页布局同步，请升级手环端应用。")
                } else {
                    LoadLayoutResult.Disconnected("手环应用未响应，请打开手环端 BandBox 后重试")
                }
            }

            when (msg) {
                is HomeLayoutProtocol.ParsedMessage.State -> {
                    val state = msg.state
                    if (!HomePreviewCatalog.isSupported(state.profile, state.shape)) {
                        LoadLayoutResult.UnsupportedProfile(deviceName, state)
                    } else {
                        LoadLayoutResult.Success(deviceName, state)
                    }
                }
                is HomeLayoutProtocol.ParsedMessage.Err ->
                    LoadLayoutResult.Failed(HomeLayoutProtocol.errorMessage(msg.reason))
                is HomeLayoutProtocol.ParsedMessage.Ack ->
                    LoadLayoutResult.Failed("收到异常回执，请重试")
            }
        } catch (e: CancellationException) {
            throw e
        } finally {
            replyDeferred.cancel()
            disconnectDeferred.cancel()
        }
    }

    suspend fun saveDraft(
        draft: HomeLayoutDraft,
        requestId: String = HomeLayoutProtocol.newId("set"),
    ): SaveLayoutResult = coroutineScope {
        if (client.connection.value != ConnectionState.CONNECTED) {
            client.ensureConnected(ensureConnectedTimeoutMillis)
        }
        if (client.connection.value != ConnectionState.CONNECTED) {
            return@coroutineScope SaveLayoutResult.Failed("disconnected", "手环未连接，草稿已保留，重连后可继续保存")
        }

        val currentName = client.device.value?.name?.takeIf { it.isNotBlank() } ?: "手环设备"
        if (draft.deviceName.isNotBlank() && currentName != draft.deviceName) {
            return@coroutineScope SaveLayoutResult.DeviceChanged(
                "已切换设备（当前：$currentName，草稿来源：${draft.deviceName}），禁止直接覆盖，请重新载入。",
            )
        }

        if (!client.probeLink(probeTimeoutMillis)) {
            return@coroutineScope SaveLayoutResult.Failed("probe-failed", "手环应用未响应，草稿已保留，请打开 BandBox 后重试")
        }

        val recheckedName = client.device.value?.name?.takeIf { it.isNotBlank() } ?: currentName
        if (draft.deviceName.isNotBlank() && recheckedName != draft.deviceName) {
            return@coroutineScope SaveLayoutResult.DeviceChanged(
                "保存前检测到设备已切换（当前：$recheckedName），已阻止覆盖。",
            )
        }

        val frame = HomeLayoutProtocol.encodeSet(
            id = requestId,
            profile = draft.base.profile,
            baseRev = draft.base.rev,
            order = draft.order,
            clearOrder = draft.clearOrder,
            applyLayout = draft.applyStyleOnSave,
            layout = if (draft.applyStyleOnSave) draft.previewStyle else null,
        )

        val replyDeferred = async(start = CoroutineStart.UNDISPATCHED) {
            client.incoming
                .mapNotNull(::parseHomeMessage)
                .first { it.id == requestId }
        }
        val disconnectDeferred = async(start = CoroutineStart.UNDISPATCHED) {
            client.connection.filter { it != ConnectionState.CONNECTED }.first()
        }

        try {
            val sendRes = client.send(HomeLayoutProtocol.APP_ID, frame)
            if (!sendRes.ok) {
                return@coroutineScope SaveLayoutResult.Failed("send-failed", sendRes.error ?: "保存指令发送失败，草稿已保留")
            }

            val msg = withTimeoutOrNull(replyTimeoutMillis) {
                kotlinx.coroutines.selects.select<HomeLayoutProtocol.ParsedMessage?> {
                    replyDeferred.onAwait { it }
                    disconnectDeferred.onAwait { null }
                }
            }

            if (msg == null) {
                if (client.connection.value != ConnectionState.CONNECTED) {
                    return@coroutineScope SaveLayoutResult.Failed("disconnected", "等待确认时连接断开，草稿已保留")
                }
                val stillAlive = client.probeLink(probeTimeoutMillis)
                return@coroutineScope if (stillAlive) {
                    SaveLayoutResult.Unconfirmed("手环在线但未收到保存确认（回执可能丢失），请勿重复修改，建议重新载入核对。")
                } else {
                    SaveLayoutResult.Failed("timeout", "未收到手环回执且链路无响应，草稿已保留")
                }
            }

            when (msg) {
                is HomeLayoutProtocol.ParsedMessage.Ack -> SaveLayoutResult.Saved(msg.state)
                is HomeLayoutProtocol.ParsedMessage.Err -> when (msg.reason) {
                    HomeLayoutProtocol.ERR_CONFLICT -> SaveLayoutResult.Conflict(
                        latest = msg.state,
                        message = HomeLayoutProtocol.errorMessage(msg.reason),
                    )
                    HomeLayoutProtocol.ERR_PROFILE_MISMATCH -> SaveLayoutResult.DeviceChanged(
                        HomeLayoutProtocol.errorMessage(msg.reason),
                    )
                    else -> SaveLayoutResult.Failed(msg.reason, HomeLayoutProtocol.errorMessage(msg.reason))
                }
                is HomeLayoutProtocol.ParsedMessage.State ->
                    SaveLayoutResult.Failed("bad-reply", "收到意外响应，请重试")
            }
        } catch (e: CancellationException) {
            throw e
        } finally {
            replyDeferred.cancel()
            disconnectDeferred.cancel()
        }
    }

    private fun parseHomeMessage(msg: IncomingMessage): HomeLayoutProtocol.ParsedMessage? {
        if (msg.app != HomeLayoutProtocol.APP_ID) return null
        return HomeLayoutProtocol.parse(msg.json)
    }
}
