package com.lkjhg.bandbox.ui.components

import com.lkjhg.bandbox.core.transport.ConnectionState
import com.lkjhg.bandbox.core.transport.ConnectedDevice
import com.lkjhg.bandbox.core.transport.HeartbeatSnapshot
import com.lkjhg.bandbox.core.transport.HeartbeatState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [ConnectionStatusUi] 展示口径单测（纯 JVM，不依赖 Compose）：
 * 重连耗尽必须覆盖「正在连接 / 正在重连」的过渡态文案。
 */
class ConnectionStatusUiTest {

    private val device = ConnectedDevice(name = "小米手环 10", versionName = "0.2.0")

    @Test
    fun exhaustedIsNotConnectingAndShowsDisconnected() {
        assertFalse(ConnectionStatusUi.isConnecting(ConnectionState.CONNECTING, 10, exhausted = true))
        assertEquals(
            "未连接",
            ConnectionStatusUi.displayName(device, ConnectionState.CONNECTING, 10, exhausted = true),
        )
    }

    @Test
    fun exhaustedSubtitleStartsFromFailureAndIncludesReason() {
        val subtitle = ConnectionStatusUi.subtitle(
            device = device,
            state = ConnectionState.DISCONNECTED,
            reconnectAttempt = 10,
            failureReason = "传输层报告连接断开",
            exhausted = true,
        )
        assertTrue(subtitle.startsWith("连接失败（已重试 10 次）"))
        assertTrue(subtitle.contains("传输层报告连接断开"))
    }

    @Test
    fun heartbeatSubtitleCoversResponsiveSilentAndUnknown() {
        assertEquals(
            "双向心跳正常 · RTT 42ms",
            ConnectionStatusUi.heartbeatSubtitle(
                HeartbeatSnapshot(state = HeartbeatState.RESPONSIVE, rttMs = 42),
                ConnectionState.CONNECTED,
            ),
        )
        assertEquals(
            "手环应用未响应：请打开手表上的 BandBox",
            ConnectionStatusUi.heartbeatSubtitle(
                HeartbeatSnapshot(state = HeartbeatState.SILENT),
                ConnectionState.CONNECTED,
            ),
        )
        assertEquals(
            "等待首次心跳…",
            ConnectionStatusUi.heartbeatSubtitle(
                HeartbeatSnapshot(state = HeartbeatState.UNKNOWN),
                ConnectionState.CONNECTED,
            ),
        )
        assertEquals(
            "未连接",
            ConnectionStatusUi.heartbeatSubtitle(
                HeartbeatSnapshot(state = HeartbeatState.SILENT),
                ConnectionState.DISCONNECTED,
            ),
        )
    }

    @Test
    fun nonExhaustedKeepsTransitionPresentation() {
        assertTrue(ConnectionStatusUi.isConnecting(ConnectionState.CONNECTING, 3, exhausted = false))
        assertEquals(
            "正在寻找手环…",
            ConnectionStatusUi.displayName(null, ConnectionState.CONNECTING, 3, exhausted = false),
        )
        assertTrue(
            ConnectionStatusUi.subtitle(null, ConnectionState.CONNECTING, 3, null, exhausted = false)
                .startsWith("正在重连（第 3 次）"),
        )
    }
}
