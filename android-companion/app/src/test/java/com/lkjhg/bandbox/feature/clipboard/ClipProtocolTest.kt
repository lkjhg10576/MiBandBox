package com.lkjhg.bandbox.feature.clipboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 剪贴板协议单测，向量照抄 `tools/test-clip-protocol.mjs`。纯 JVM，不触碰 android.* / Robolectric。
 *
 * 反向一致性（Kotlin 常量 ↔ JS）由 Node 侧 `tools/test-clip-protocol.mjs` 读本 Kotlin 源文件断言。
 */
class ClipProtocolTest {

    private fun success(json: String): ClipProtocol.ClipMessage {
        val parsed = ClipProtocol.parse(json)
        assertTrue("应解析成功：$json", parsed is ClipProtocol.ParseResult.Success)
        return (parsed as ClipProtocol.ParseResult.Success).msg
    }

    private fun failure(json: String): String {
        val parsed = ClipProtocol.parse(json)
        assertTrue("应解析失败：$json", parsed is ClipProtocol.ParseResult.Failure)
        return (parsed as ClipProtocol.ParseResult.Failure).reason
    }

    @Test
    fun `constants match the frozen spec`() {
        assertEquals("bandbox-clip", ClipProtocol.APP_ID)
        assertEquals(1, ClipProtocol.VERSION)
        assertEquals("com.lkjhg.bandbox", ClipProtocol.TARGET_PKG)
        assertEquals(1000, ClipProtocol.MAX_CHARS)
        assertEquals(3072, ClipProtocol.MAX_BYTES)
        assertEquals(10, ClipProtocol.HISTORY_MAX)
        assertEquals("empty", ClipProtocol.REASONS.EMPTY)
        assertEquals("bad-json", ClipProtocol.REASONS.BAD_JSON)
        assertEquals("too-large", ClipProtocol.REASONS.TOO_LARGE)
        assertEquals("clip_push", ClipProtocol.TYPES.PUSH)
        assertEquals("clip_ack", ClipProtocol.TYPES.ACK)
        assertEquals("clip_err", ClipProtocol.TYPES.ERR)
    }

    @Test
    fun `clipPushMessage roundtrip keeps all fields`() {
        val msg = success(
            ClipProtocol.clipPushMessage(text = "明天上午10点项目评审", ts = 12345L, id = "cl-1")
        )
        assertEquals(ClipProtocol.APP_ID, msg.app)
        assertEquals(ClipProtocol.TYPES.PUSH, msg.type)
        assertEquals("cl-1", msg.id)
        assertEquals("明天上午10点项目评审", msg.text)
        assertEquals(12345L, msg.ts)
    }

    @Test
    fun `clipPushMessage normalizes newlines and generates an id`() {
        val msg = success(ClipProtocol.clipPushMessage("a\r\nb\rc"))
        assertEquals("a\nb\nc", msg.text)
        assertTrue(msg.id!!.startsWith("cl-"))
    }

    @Test
    fun `missing id or wrong type is bad-json`() {
        assertEquals(
            ClipProtocol.REASONS.BAD_JSON,
            ClipProtocol.validatePush("""{"app":"bandbox-clip","v":1,"type":"clip_push"}""").reason,
        )
        assertEquals(
            ClipProtocol.REASONS.BAD_JSON,
            ClipProtocol.validatePush("""{"app":"bandbox-clip","v":1,"type":"clip_ack","id":"cl-x","text":"a"}""").reason,
        )
    }

    @Test
    fun `wrong app version and malformed json give their own reasons`() {
        assertEquals(
            ClipProtocol.PARSE_ERRORS.BAD_APP,
            failure("""{"app":"bandbox-qr","v":1,"type":"clip_push"}"""),
        )
        assertEquals(
            ClipProtocol.PARSE_ERRORS.VERSION,
            failure("""{"app":"bandbox-clip","v":2,"type":"clip_push"}"""),
        )
        assertEquals(
            ClipProtocol.PARSE_ERRORS.BAD_TYPE,
            failure("""{"app":"bandbox-clip","v":1}"""),
        )
        assertEquals(ClipProtocol.PARSE_ERRORS.BAD_JSON, failure("garbage{"))
        assertEquals(ClipProtocol.PARSE_ERRORS.BAD_JSON, failure("null"))
    }

    @Test
    fun `blank text is empty`() {
        val blank = ClipProtocol.validateText("   \n\t ")
        assertFalse(blank.ok)
        assertEquals(ClipProtocol.REASONS.EMPTY, blank.reason)

        val push = ClipProtocol.validatePush("""{"app":"bandbox-clip","v":1,"type":"clip_push","id":"c1","text":"  "}""")
        assertFalse(push.ok)
        assertEquals(ClipProtocol.REASONS.EMPTY, push.reason)
        assertEquals("c1", push.id)
    }

    @Test
    fun `length boundaries are 1000 chars and 3072 bytes`() {
        val atLimit = ClipProtocol.validateText("字".repeat(1000))
        assertTrue(atLimit.ok)
        assertEquals(1000, atLimit.chars)
        assertEquals(3000, atLimit.bytes)

        val overChars = ClipProtocol.validateText("a".repeat(1001))
        assertFalse(overChars.ok)
        assertEquals(ClipProtocol.REASONS.TOO_LARGE, overChars.reason)
        assertEquals(1001, overChars.chars)

        // 1000 emoji = 2000 UTF-16 units / 4000 bytes → char limit triggers first.
        val emoji = ClipProtocol.validateText("😀".repeat(1000))
        assertEquals(2000, emoji.chars)
        assertEquals(4000, emoji.bytes)
        assertEquals(ClipProtocol.REASONS.TOO_LARGE, emoji.reason)

        assertEquals(4, ClipProtocol.byteLength("😀"))
        assertEquals(3, ClipProtocol.byteLength("字"))
        assertTrue(ClipProtocol.byteLength("字".repeat(1025)) > ClipProtocol.MAX_BYTES)
    }

    @Test
    fun `ack and err frames parse with correct fields`() {
        val ack = success(ClipProtocol.ackMessage("cl-9"))
        assertEquals(ClipProtocol.TYPES.ACK, ack.type)
        assertEquals("cl-9", ack.id)
        assertEquals(true, ack.ok)

        val err = success(ClipProtocol.errMessage("cl-9", ClipProtocol.REASONS.TOO_LARGE))
        assertEquals(ClipProtocol.TYPES.ERR, err.type)
        assertEquals(ClipProtocol.REASONS.TOO_LARGE, err.reason)

        // 非法枚举被夹回合法值
        val clamped = success(ClipProtocol.errMessage("cl-9", "hax"))
        assertEquals(ClipProtocol.REASONS.BAD_JSON, clamped.reason)
    }

    @Test
    fun `trimHistory keeps only the newest HISTORY_MAX entries`() {
        val list = (0 until 15).toList()
        assertEquals((0 until 10).toList(), ClipProtocol.trimHistory(list))
        assertTrue(ClipProtocol.trimHistory<Int>(null).isEmpty())
    }
}
