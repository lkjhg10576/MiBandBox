package com.lkjhg.bandbox.core.service

import com.lkjhg.bandbox.core.transport.ConnectionState
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 纯 JVM 单测：保活通知正文（回归：手环已连接时通知仍显示「未连接设备」）。
 */
class KeepAliveNotificationTextTest {

    @Test
    fun `connected shows the device name`() {
        assertEquals(
            "已连接：小米手环 10",
            KeepAliveNotificationText.content(ConnectionState.CONNECTED, "小米手环 10"),
        )
    }

    @Test
    fun `connected without a readable name still says connected`() {
        assertEquals("已连接", KeepAliveNotificationText.content(ConnectionState.CONNECTED, null))
        assertEquals("已连接", KeepAliveNotificationText.content(ConnectionState.CONNECTED, "  "))
    }

    @Test
    fun `pending and failed states never claim a connection`() {
        assertEquals("正在连接…", KeepAliveNotificationText.content(ConnectionState.CONNECTING, null))
        assertEquals("未连接设备", KeepAliveNotificationText.content(ConnectionState.DISCONNECTED, null))
        assertEquals(
            "未连接设备（未安装小米运动健康）",
            KeepAliveNotificationText.content(ConnectionState.APP_NOT_INSTALLED, null),
        )
        assertEquals(
            "未连接设备（当前安装包未内置小米穿戴 SDK）",
            KeepAliveNotificationText.content(ConnectionState.SDK_UNAVAILABLE, null),
        )
    }

    @Test
    fun `stale device name is ignored while disconnected`() {
        // 掉线后 transport 的设备名可能还没清空：只有 CONNECTED 才允许报「已连接」。
        assertEquals(
            "未连接设备",
            KeepAliveNotificationText.content(ConnectionState.DISCONNECTED, "小米手环 10"),
        )
        assertEquals(
            "正在连接…",
            KeepAliveNotificationText.content(ConnectionState.CONNECTING, "小米手环 10"),
        )
    }
}