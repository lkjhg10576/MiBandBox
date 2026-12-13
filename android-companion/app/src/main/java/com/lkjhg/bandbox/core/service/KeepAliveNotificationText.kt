package com.lkjhg.bandbox.core.service

import com.lkjhg.bandbox.core.transport.ConnectionState

/**
 * 保活常驻通知的正文文案（纯函数，可单测）。
 *
 * 通知在服务进入前台时构建一次，之后由 [CompanionKeepAliveService] 订阅
 * `client.connection` / `client.device` 实时刷新 —— 服务启动时手环往往还没连上，
 * 文案不能把「未连接设备」写死到通知生命周期里。
 */
object KeepAliveNotificationText {

    /**
     * @param connection 当前连接状态
     * @param deviceName 当前设备名（未连接时通常为 null）
     */
    fun content(connection: ConnectionState, deviceName: String?): String {
        val name = deviceName?.takeIf { it.isNotBlank() }
        return when (connection) {
            ConnectionState.CONNECTED ->
                if (name != null) "已连接：$name" else "已连接"
            ConnectionState.CONNECTING -> "正在连接…"
            ConnectionState.APP_NOT_INSTALLED -> "未连接设备（未安装小米运动健康）"
            ConnectionState.SDK_UNAVAILABLE -> "未连接设备（当前安装包未内置小米穿戴 SDK）"
            ConnectionState.DISCONNECTED -> "未连接设备"
        }
    }
}