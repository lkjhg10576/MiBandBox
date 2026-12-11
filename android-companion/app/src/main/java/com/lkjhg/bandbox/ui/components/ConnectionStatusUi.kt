package com.lkjhg.bandbox.ui.components

import com.lkjhg.bandbox.core.transport.ConnectionState
import com.lkjhg.bandbox.core.transport.ConnectedDevice

/**
 * 连接态展示口径：首页 Hero 卡 / 引导卡与设置页「手环连接」行共用，避免各页各写一套分类。
 *
 * 分类规则：
 * - [exhausted] 为 true（自动重连已达上限）时一律按「未连接」展示，并提示手动重试；
 * - [ConnectionState.CONNECTED] 且有设备 = 已连接；
 * - [ConnectionState.CONNECTING] 或重连轮次 > 0 = 连接中 / 正在重连；
 * - 其余（[ConnectionState.DISCONNECTED] / APP_NOT_INSTALLED / SDK_UNAVAILABLE）= 未连接。
 */
object ConnectionStatusUi {

    /** 是否处于「连接中 / 重连中」过渡态；重连耗尽后不再视为连接中。 */
    fun isConnecting(
        state: ConnectionState,
        reconnectAttempt: Int,
        exhausted: Boolean,
    ): Boolean = !exhausted && (state == ConnectionState.CONNECTING || reconnectAttempt > 0)

    /**
     * Hero 卡设备名：有设备用设备名；重连中且尚无设备时提示「正在寻找手环…」，
     * 否则退回「未连接」。重连耗尽时固定显示「未连接」。
     */
    fun displayName(
        device: ConnectedDevice?,
        state: ConnectionState,
        reconnectAttempt: Int,
        exhausted: Boolean,
    ): String = if (exhausted) {
        "未连接"
    } else {
        device?.name
            ?: if (isConnecting(state, reconnectAttempt, exhausted)) "正在寻找手环…"
            else "未连接"
    }

    /**
     * 设置页「手环连接」副标题：
     * - 重连耗尽：「连接失败（已重试 N 次）」，有 [failureReason] 时附上原因；
     * - 已连接（含设备名）/ 正在连接… / 正在重连（第 N 次）/ 未连接。
     */
    fun subtitle(
        device: ConnectedDevice?,
        state: ConnectionState,
        reconnectAttempt: Int,
        failureReason: String?,
        exhausted: Boolean,
    ): String {
        val base = if (exhausted) {
            "连接失败（已重试 $reconnectAttempt 次）"
        } else {
            when {
                state == ConnectionState.CONNECTED && device != null -> "已连接 · ${device.name}"
                state == ConnectionState.CONNECTED -> "已连接"
                isConnecting(state, reconnectAttempt, exhausted) ->
                    if (reconnectAttempt > 0) "正在重连（第 $reconnectAttempt 次）" else "正在连接…"
                else -> "未连接"
            }
        }
        return if (failureReason.isNullOrBlank()) base else "$base · $failureReason"
    }
}
