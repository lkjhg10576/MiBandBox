package com.lkjhg.bandbox.feature.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 五键翻页器协议单测，向量与 `tools/test-remote-protocol.mjs` 对齐。
 * 纯 JVM，不触碰 android.*。
 */
class RemoteProtocolTest {

    private fun cmd(action: String, seq: Int, id: String = "rm-test-$seq", ts: Long = 1000L): String {
        val json = RemoteProtocol.encodeCmd(action, seq, id, ts)
        assertTrue("应编码成功：$action/$seq", json != null)
        return json!!
    }

    @Test
    fun `encodeCmd roundtrip keeps all fields`() {
        val msg = RemoteProtocol.validateCmd(cmd("up", 1, "rm-test-1", 1000L))
        assertTrue(msg.ok)
        assertEquals("rm-test-1", msg.cmd!!.id)
        assertEquals(1, msg.cmd!!.seq)
        assertEquals("up", msg.cmd!!.action)
        assertEquals(1000L, msg.cmd!!.ts)
    }

    @Test
    fun `all five actions are valid and roundtrip`() {
        for (action in RemoteProtocol.ACTION_LIST) {
            assertTrue(RemoteProtocol.isValidAction(action))
            assertEquals(action, RemoteProtocol.validateCmd(cmd(action, 2)).cmd!!.action)
        }
    }

    @Test
    fun `wire field order is fixed for cmd and ack`() {
        assertEquals(
            """{"app":"bandbox-remote","v":1,"type":"cmd","id":"rm-test-1","seq":1,"action":"up","ts":1000}""",
            RemoteProtocol.encodeCmd("up", 1, "rm-test-1", 1000L),
        )
        assertEquals(
            """{"app":"bandbox-remote","v":1,"type":"ack","id":"rm-test-1","ok":true,"reason":""}""",
            RemoteProtocol.encodeAck("rm-test-1", true, ""),
        )
    }

    @Test
    fun `nextSeq increments and clamps illegal values to 1`() {
        assertEquals(1, RemoteProtocol.nextSeq(null))
        assertEquals(1, RemoteProtocol.nextSeq(0))
        assertEquals(2, RemoteProtocol.nextSeq(1))
        assertEquals(100, RemoteProtocol.nextSeq(99))
        assertEquals(1, RemoteProtocol.nextSeq(-5))
    }

    @Test
    fun `illegal action is rejected before encoding`() {
        for (bad in listOf<String?>(null, "click", "UP", "", "up ")) {
            assertNull(RemoteProtocol.encodeCmd(bad, 1, "rm-x", 1L))
        }
        assertNull(RemoteProtocol.encodeCmd(null, 1, "rm-x", 1L))
        for (bad in listOf("click", "UP", "", null)) {
            assertFalse(RemoteProtocol.isValidAction(bad))
        }
    }

    @Test
    fun `missing or illegal seq is rejected before encoding`() {
        assertNull(RemoteProtocol.encodeCmd("up", null, "rm-x", 1L))
        assertNull(RemoteProtocol.encodeCmd("up", -1, "rm-x", 1L))
    }

    @Test
    fun `cmd frame boundary length is 120 bytes`() {
        val normal = cmd("up", 1, "rm-1765123456-abcd", 1765123456789L)
        assertTrue(RemoteProtocol.byteLength(normal) < RemoteProtocol.MAX_CMD_BYTES)

        var maxFit = -1
        for (n in 1..400) {
            val json = RemoteProtocol.encodeCmd("up", 1, "x".repeat(n), 1L)
            if (json != null) maxFit = n else break
        }
        assertTrue(maxFit > 0)
        val atLimit = RemoteProtocol.encodeCmd("up", 1, "x".repeat(maxFit), 1L)
        assertTrue(atLimit != null)
        assertEquals(RemoteProtocol.MAX_CMD_BYTES, RemoteProtocol.byteLength(atLimit!!))
        assertNull(RemoteProtocol.encodeCmd("up", 1, "x".repeat(maxFit + 1), 1L))
    }

    @Test
    fun `validateCmd rejects missing id seq action app version and bad json`() {
        assertEquals(
            RemoteProtocol.ERRORS.MISSING_ID,
            RemoteProtocol.validateCmd(
                """{"app":"bandbox-remote","v":1,"type":"cmd","seq":1,"action":"up","ts":1}"""
            ).reason,
        )
        assertEquals(
            RemoteProtocol.ERRORS.MISSING_SEQ,
            RemoteProtocol.validateCmd(
                """{"app":"bandbox-remote","v":1,"type":"cmd","id":"rm-1","action":"up","ts":1}"""
            ).reason,
        )
        assertEquals(
            RemoteProtocol.ERRORS.UNKNOWN_ACTION,
            RemoteProtocol.validateCmd(
                """{"app":"bandbox-remote","v":1,"type":"cmd","id":"rm-1","seq":1,"action":"click"}"""
            ).reason,
        )
        assertEquals(
            RemoteProtocol.ERRORS.BAD_APP,
            RemoteProtocol.validateCmd(
                """{"app":"bandbox-note","v":1,"type":"cmd","id":"rm-1","seq":1,"action":"up"}"""
            ).reason,
        )
        assertEquals(
            RemoteProtocol.ERRORS.VERSION,
            RemoteProtocol.validateCmd(
                """{"app":"bandbox-remote","v":2,"type":"cmd","id":"rm-1","seq":1,"action":"up"}"""
            ).reason,
        )
        assertEquals(
            RemoteProtocol.ERRORS.BAD_JSON,
            RemoteProtocol.validateCmd("garbage").reason,
        )
    }

    @Test
    fun `ack reasons encode and validate with Chinese text`() {
        val okJson = RemoteProtocol.encodeAck("rm-1", true, "")
        assertTrue(okJson != null)
        val okCheck = RemoteProtocol.validateAck(okJson)
        assertTrue(okCheck.ok)
        assertTrue(okCheck.ack!!.ok)
        assertEquals("", okCheck.ack.reason)

        for (reason in listOf("a11y-disabled", "screen-off", "gesture-failed")) {
            val check = RemoteProtocol.validateAck(RemoteProtocol.encodeAck("rm-1", false, reason))
            assertTrue(reason, check.ok)
            assertFalse(check.ack!!.ok)
            assertEquals(reason, check.ack.reason)
            assertTrue(RemoteProtocol.ERROR_TEXT.containsKey(reason))
        }
        assertEquals(
            "",
            RemoteProtocol.validateAck(RemoteProtocol.encodeAck("rm-1", true, null)).ack!!.reason,
        )
    }

    @Test
    fun `ack rejects illegal input`() {
        assertNull(RemoteProtocol.encodeAck("rm-1", true, "nope"))
        assertEquals(
            RemoteProtocol.ERRORS.BAD_JSON,
            RemoteProtocol.validateAck("garbage").reason,
        )
        assertEquals(
            RemoteProtocol.ERRORS.BAD_ACK,
            RemoteProtocol.validateAck(
                """{"app":"bandbox-remote","v":1,"type":"ack","id":"rm-1","reason":""}"""
            ).reason,
        )
        assertEquals(
            RemoteProtocol.ERRORS.BAD_ACK,
            RemoteProtocol.validateAck(
                """{"app":"bandbox-remote","v":1,"type":"ack","id":"rm-1","ok":true}"""
            ).reason,
        )
        assertEquals(
            RemoteProtocol.ERRORS.BAD_ACK,
            RemoteProtocol.validateAck(
                """{"app":"bandbox-remote","v":1,"type":"ack","id":"rm-1","ok":false,"reason":"boom"}"""
            ).reason,
        )
        assertEquals(
            RemoteProtocol.ERRORS.MISSING_ID,
            RemoteProtocol.validateAck(
                """{"app":"bandbox-remote","v":1,"type":"ack","ok":true,"reason":""}"""
            ).reason,
        )
        assertEquals(
            RemoteProtocol.ERRORS.BAD_TYPE,
            RemoteProtocol.validateAck(cmd("up", 1)).reason,
        )
    }

    @Test
    fun `parse rejects foreign app version type and malformed json`() {
        assertEquals(RemoteProtocol.ERRORS.BAD_JSON, (RemoteProtocol.parse("garbage") as RemoteProtocol.ParseResult.Failure).reason)
        assertEquals(RemoteProtocol.ERRORS.BAD_JSON, (RemoteProtocol.parse("[]") as RemoteProtocol.ParseResult.Failure).reason)
        assertEquals(RemoteProtocol.ERRORS.BAD_JSON, (RemoteProtocol.parse(null) as RemoteProtocol.ParseResult.Failure).reason)
        assertEquals(
            RemoteProtocol.ERRORS.BAD_APP,
            (
                RemoteProtocol.parse("""{"app":"bandbox-qr","v":1,"type":"qr_ack"}""")
                    as RemoteProtocol.ParseResult.Failure
                ).reason,
        )
        assertEquals(
            RemoteProtocol.ERRORS.VERSION,
            (
                RemoteProtocol.parse("""{"app":"bandbox-remote","v":2,"type":"cmd"}""")
                    as RemoteProtocol.ParseResult.Failure
                ).reason,
        )
        assertEquals(
            RemoteProtocol.ERRORS.BAD_TYPE,
            (
                RemoteProtocol.parse("""{"app":"bandbox-remote","v":1}""")
                    as RemoteProtocol.ParseResult.Failure
                ).reason,
        )
    }

    @Test
    fun `makeId is unique and shape stable`() {
        val a = RemoteProtocol.makeId()
        val b = RemoteProtocol.makeId()
        assertTrue(a != b)
        assertTrue(Regex("^rm-[0-9a-z]+-[0-9a-z]+$").matches(a))
        assertTrue(RemoteProtocol.makeId("zz").startsWith("zz-"))
    }

    @Test
    fun `byteLength is utf8 size`() {
        assertEquals(3, RemoteProtocol.byteLength("abc"))
        assertEquals(3, RemoteProtocol.byteLength("字"))
        assertEquals(4, RemoteProtocol.byteLength("😀"))
        assertEquals(0, RemoteProtocol.byteLength(null))
    }

    @Test
    fun `ERROR_TEXT covers every error code and ack reason`() {
        val codes = listOf(
            RemoteProtocol.ERRORS.BAD_JSON,
            RemoteProtocol.ERRORS.BAD_APP,
            RemoteProtocol.ERRORS.VERSION,
            RemoteProtocol.ERRORS.BAD_TYPE,
            RemoteProtocol.ERRORS.MISSING_ID,
            RemoteProtocol.ERRORS.MISSING_SEQ,
            RemoteProtocol.ERRORS.BAD_SEQ,
            RemoteProtocol.ERRORS.UNKNOWN_ACTION,
            RemoteProtocol.ERRORS.BAD_ACK,
        )
        for (code in codes) {
            assertTrue("缺少文案 $code", RemoteProtocol.ERROR_TEXT.containsKey(code))
        }
        for (reason in RemoteProtocol.ACK_REASON_LIST) {
            assertTrue("缺少文案 $reason", RemoteProtocol.ERROR_TEXT.containsKey(reason))
        }
    }
}
