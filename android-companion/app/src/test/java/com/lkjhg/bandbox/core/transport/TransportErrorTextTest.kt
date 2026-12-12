package com.lkjhg.bandbox.core.transport

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * [TransportErrorText] 错误码 → 文案单测：页面不再直接显示英文错误码，
 * 且「正在重连」与「未连接」必须区分文案。
 */
class TransportErrorTextTest {

    @Test
    fun notConnectedHasOwnText() {
        assertEquals("手环未连接，请先连接手环", TransportErrorText.text("not-connected"))
    }

    @Test
    fun reconnectingHasDistinctText() {
        assertEquals("手环正在重连，请稍候再试", TransportErrorText.text("reconnecting"))
    }

    @Test
    fun reconnectExhaustedHasOwnText() {
        assertEquals("reconnect-exhausted", TransportErrorText.RECONNECT_EXHAUSTED)
        assertEquals("连接失败，请返回首页手动重试", TransportErrorText.text(TransportErrorText.RECONNECT_EXHAUSTED))
    }

    @Test
    fun signatureMismatchSurfaces() {
        assertEquals(
            "签名校验失败：伴侣与手环端需使用同一张发行证书",
            TransportErrorText.text("signature-mismatch"),
        )
    }

    @Test
    fun sdkUnavailableHasOwnText() {
        assertEquals(
            "当前安装包未内置小米穿戴 SDK，无法连接手环",
            TransportErrorText.text("sdk-unavailable"),
        )
    }

    @Test
    fun nullFallsBackToSendFailed() {
        assertEquals("发送失败", TransportErrorText.text(null))
        assertEquals("发送失败", TransportErrorText.text(""))
    }
}
