package com.lkjhg.bandbox.ui.diagnostics

import com.google.gson.JsonParser
import com.lkjhg.bandbox.core.log.LogDirection
import com.lkjhg.bandbox.core.log.LogEntry
import com.lkjhg.bandbox.core.transport.IncomingMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 连接诊断页的纯 JVM 单测：只依赖 JUnit4 + Gson + JDK 标准库，不触碰 android.*。
 */
class DiagnosticsLogicTest {

    // ---- Ping 负载与回执匹配 ----

    @Test
    fun buildPingEnvelopeHasProtocolFields() {
        val json = buildPingEnvelope("ping-abc-1")
        val obj = JsonParser.parseString(json).asJsonObject
        assertEquals("bandbox-lyrics", obj.get("app").asString)
        assertEquals(1, obj.get("v").asInt)
        assertEquals("hello", obj.get("type").asString)
        assertEquals("ping-abc-1", obj.get("id").asString)
    }

    @Test
    fun extractPongIdReadsTopLevelId() {
        assertEquals("ping-1", extractPongId("""{"app":"bandbox-lyrics","type":"pong","id":"ping-1"}"""))
        assertNull(extractPongId("""{"app":"bandbox-lyrics","type":"pong"}"""))
        assertNull(extractPongId("not-json"))
    }

    @Test
    fun isPongForMatchesSameIdOnly() {
        fun msg(app: String, type: String, id: String) = IncomingMessage(
            app = app,
            type = type,
            json = """{"app":"$app","type":"$type","id":"$id"}""",
            atMillis = 0L,
        )
        assertTrue(isPongFor(msg("bandbox-lyrics", "pong", "ping-1"), "ping-1"))
        assertFalse(isPongFor(msg("bandbox-lyrics", "pong", "ping-2"), "ping-1"))
        assertFalse(isPongFor(msg("bandbox-lyrics", "hello", "ping-1"), "ping-1"))
        assertFalse(isPongFor(msg("bandbox-otp", "pong", "ping-1"), "ping-1"))
    }

    @Test
    fun newPingIdHasPrefixAndIsStableForSameArgs() {
        assertTrue(newPingId(nowMillis = 1_000L, salt = 42).startsWith("ping-"))
        assertEquals(newPingId(1_000L, 42), newPingId(1_000L, 42))
    }

    // ---- 日志格式化 ----

    @Test
    fun formatLogLineUsesDirectionAppSummary() {
        assertEquals(
            "[TX] bandbox-lyrics · hello 45B {...}",
            formatLogLine(LogDirection.TX, "bandbox-lyrics", "hello 45B {...}"),
        )
        assertEquals(
            "[SYS] diag · 发送失败：未连接",
            formatLogLine(LogDirection.SYS, "diag", "发送失败：未连接"),
        )
    }

    @Test
    fun formatLogLinesTakesNewest50InChronologicalOrder() {
        // LogBus 存的是「新→旧」：m59 最新。
        val entries = (59 downTo 0).map {
            LogEntry(atMillis = it.toLong(), direction = LogDirection.RX, app = "bandbox-clip", text = "m$it")
        }
        val lines = formatLogLines(entries)
        assertEquals(50, lines.size)
        assertTrue(lines.first().endsWith("· m10"))
        assertTrue(lines.last().endsWith("· m59"))
        assertEquals("[RX] bandbox-clip · m10", lines.first())
    }

    @Test
    fun formatLogLinesHandlesEmpty() {
        assertTrue(formatLogLines(emptyList()).isEmpty())
    }

    // ---- Ping 状态文案 ----

    @Test
    fun pingStatusTextPerState() {
        assertNull(pingStatusText(PingState.Idle))
        assertEquals("正在测试…", pingStatusText(PingState.Running))
        assertEquals("Ping 成功 · 42ms", pingStatusText(PingState.Success(42)))
        assertEquals("Ping 失败 · 超时", pingStatusText(PingState.Failed(null)))
        assertEquals("Ping 失败 · 未连接", pingStatusText(PingState.Failed("未连接")))
    }

    @Test
    fun launchStatusTextPerState() {
        assertNull(launchStatusText(LaunchState.Idle))
        assertEquals("正在唤醒手环…", launchStatusText(LaunchState.Running))
        assertEquals("已唤醒手环并打开 BandBox", launchStatusText(LaunchState.Success))
        assertEquals("唤醒失败", launchStatusText(LaunchState.Failed(null)))
        assertEquals("唤醒失败 · 手环未连接", launchStatusText(LaunchState.Failed("手环未连接")))
    }

    // ---- 签名 SHA-256 ----

    @Test
    fun sha256HexMatchesKnownVectorAndIsLowercaseHex64() {
        // SHA-256("abc") 的标准测试向量。
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            SignatureInfo.sha256Hex("abc".toByteArray(Charsets.UTF_8)),
        )
        val hex = SignatureInfo.sha256Hex(byteArrayOf(0, 1, 2, 255.toByte()))
        assertEquals(64, hex.length)
        assertTrue(hex.all { it in '0'..'9' || it in 'a'..'f' })
    }

    @Test
    fun hasFingerprintFollowsHexPresence() {
        assertFalse(SignatureInfo("com.lkjhg.bandbox", "", debugBuild = true).hasFingerprint)
        assertTrue(SignatureInfo("com.lkjhg.bandbox", "ab".repeat(32), debugBuild = false).hasFingerprint)
    }
}
