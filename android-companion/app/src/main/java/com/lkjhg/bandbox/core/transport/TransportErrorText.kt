package com.lkjhg.bandbox.core.transport

/**
 * 发送错误码 → 中文文案（纯函数，无 Android 依赖，可单测）。
 *
 * 各功能页统一走这里，避免把 `not-connected` / `sdk-unavailable` 这类英文码
 * 直接抛给用户；「正在重连」与「未连接」必须区分文案。
 */
object TransportErrorText {

    const val NOT_CONNECTED = "not-connected"
    const val RECONNECTING = "reconnecting"
    const val RECONNECT_EXHAUSTED = "reconnect-exhausted"
    const val SDK_UNAVAILABLE = "sdk-unavailable"
    const val APP_NOT_INSTALLED = "app-not-installed"
    const val PERMISSION_DENIED = "permission-denied"
    const val SIGNATURE_MISMATCH = "signature-mismatch"
    const val SEND_FAILED = "send-failed"
    const val TIMEOUT = "timeout"

    /** 把 [SendResult.error] 映射为用户可读文案；null / 空串按「发送失败」兜底。 */
    fun text(error: String?): String = when (error) {
        null, "" -> "发送失败"
        RECONNECTING -> "手环正在重连，请稍候再试"
        RECONNECT_EXHAUSTED -> "连接失败，请返回首页手动重试"
        NOT_CONNECTED -> "手环未连接，请先连接手环"
        SDK_UNAVAILABLE -> "当前安装包未内置小米穿戴 SDK，无法连接手环"
        APP_NOT_INSTALLED -> "未安装小米运动健康，请先安装并连接手环"
        PERMISSION_DENIED -> "未授予「设备管理」权限，请在系统授权后重试"
        SIGNATURE_MISMATCH -> "签名校验失败：伴侣与手环端需使用同一张发行证书"
        TIMEOUT -> "连接超时，请重试"
        SEND_FAILED -> "发送失败，请重试"
        else -> "发送失败：$error"
    }
}
