package com.lkjhg.bandbox.feature.note

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 便签协议单测，向量照抄 `plugin/bandbox-helper/test/note-protocol.test.mjs`
 * 与 `tools/test-note-protocol.mjs`。纯 JVM，不触碰 android.*。
 */
class NoteProtocolTest {

    private fun success(json: String): NoteProtocol.NoteMessage {
        val parsed = NoteProtocol.parse(json)
        assertTrue("应解析成功：$json", parsed is NoteProtocol.ParseResult.Success)
        return (parsed as NoteProtocol.ParseResult.Success).msg
    }

    @Test
    fun `notePushMessage roundtrip keeps all fields`() {
        val json = NoteProtocol.notePushMessage(
            title = "待办",
            body = "第一行\n第二行",
            conflict = "overwrite",
            id = "np-1",
            ts = 100L,
        )
        val msg = success(json)
        assertEquals(NoteProtocol.APP_ID, msg.app)
        assertEquals("note_push", msg.type)
        assertEquals("np-1", msg.id)
        assertEquals("待办", msg.title)
        assertEquals("第一行\n第二行", msg.body)
        assertEquals("overwrite", msg.conflict)
        assertEquals(100L, msg.ts)
    }

    @Test
    fun `notePushMessage defaults conflict to rename and normalizes body`() {
        val msg = success(NoteProtocol.notePushMessage("标题", "a\r\nb\rc"))
        assertEquals(NoteProtocol.CONFLICT_MODES.RENAME, msg.conflict)
        assertEquals("a\nb\nc", msg.body)
    }

    @Test
    fun `validateNoteInput derives title from first line`() {
        val derived = NoteProtocol.validateNoteInput("", "第一行标题/非法\n第二行正文")
        assertTrue(derived.ok)
        assertEquals("第一行标题 非法", derived.title)
        assertEquals("第一行标题/非法\n第二行正文", derived.body)
    }

    @Test
    fun `validateNoteInput rejects empty body`() {
        val empty = NoteProtocol.validateNoteInput("标题", "   \n\t ")
        assertEquals(false, empty.ok)
        assertEquals(NoteProtocol.ERRORS.EMPTY, empty.reason)
    }

    @Test
    fun `title length boundary is 24`() {
        val atLimit = NoteProtocol.validateNoteInput("一".repeat(24), "正文")
        assertTrue(atLimit.ok)
        assertEquals(24, atLimit.title!!.length)

        val over = NoteProtocol.validateNoteInput("一".repeat(25), "正文")
        assertEquals(false, over.ok)
        assertEquals(NoteProtocol.ERRORS.TITLE_TOO_LONG, over.reason)
        assertEquals(25, over.titleLen)
    }

    @Test
    fun `body char and byte boundaries`() {
        val maxCjk = NoteProtocol.validateNoteInput("t", "字".repeat(1000))
        assertTrue(maxCjk.ok)
        assertEquals(1000, maxCjk.chars)
        assertEquals(3000, maxCjk.bytes)

        val overChars = NoteProtocol.validateNoteInput("t", "a".repeat(1001))
        assertEquals(false, overChars.ok)
        assertEquals(NoteProtocol.ERRORS.BODY_TOO_LONG, overChars.reason)
        assertEquals(1001, overChars.chars)

        // 字节上限常量保留，但字符上限（1000 个 UTF-16 单元最多 3000 字节）先触发，
        // 与 JS 行为一致：body-too-large 分支实际不可达。
        assertEquals(4, NoteProtocol.byteLength("😀"))
        assertTrue(NoteProtocol.byteLength("字".repeat(1025)) > NoteProtocol.MAX_BODY_BYTES)
    }

    @Test
    fun `cleanTitleText replaces illegal chars and folds whitespace`() {
        assertEquals("a b c d e f g h i j", NoteProtocol.cleanTitleText("a/b\\c:d*e?f\"g<h>i|j"))
        assertEquals("多 空格", NoteProtocol.cleanTitleText("  多   空格  "))
        assertEquals("", NoteProtocol.cleanTitleText(null))
    }

    @Test
    fun `normalizeTitle truncates to 24 utf16 units`() {
        assertEquals(24, NoteProtocol.normalizeTitle("一".repeat(30)).length)
        assertEquals("😀".repeat(12), NoteProtocol.normalizeTitle("😀".repeat(20)))
    }

    @Test
    fun `normalizeBody unifies newlines`() {
        assertEquals("a\nb\nc", NoteProtocol.normalizeBody("a\r\nb\rc"))
        assertEquals("", NoteProtocol.normalizeBody(null))
    }

    @Test
    fun `normalizeConflict only accepts overwrite`() {
        assertEquals(NoteProtocol.CONFLICT_MODES.OVERWRITE, NoteProtocol.normalizeConflict("overwrite"))
        assertEquals(NoteProtocol.CONFLICT_MODES.RENAME, NoteProtocol.normalizeConflict("rename"))
        assertEquals(NoteProtocol.CONFLICT_MODES.RENAME, NoteProtocol.normalizeConflict("xxx"))
        assertEquals(NoteProtocol.CONFLICT_MODES.RENAME, NoteProtocol.normalizeConflict(null))
    }

    @Test
    fun `deriveTitle fallback rules`() {
        assertEquals("已有标题", NoteProtocol.deriveTitle("已有标题", "第一行"))
        assertEquals("第一行", NoteProtocol.deriveTitle("", "第一行\n第二行"))
        assertEquals("非法 标题", NoteProtocol.deriveTitle("", "  /非法*标题 \n正文"))
        assertEquals("手机便签", NoteProtocol.deriveTitle("", "   \n\t"))
        assertEquals("手机便签", NoteProtocol.deriveTitle(null, null))
    }

    @Test
    fun `describeReply text for ack and err`() {
        val saved = NoteProtocol.describeReply(
            NoteProtocol.NoteMessage(
                app = NoteProtocol.APP_ID,
                v = NoteProtocol.VERSION,
                type = "note_ack",
                name = "备忘",
                overwritten = false,
            )
        )
        assertEquals("sent", saved.state)
        assertEquals("已保存到手表笔记本「备忘」", saved.text)

        val overwritten = NoteProtocol.describeReply(
            NoteProtocol.NoteMessage(
                app = NoteProtocol.APP_ID,
                v = NoteProtocol.VERSION,
                type = "note_ack",
                name = "备忘",
                overwritten = true,
            )
        )
        assertEquals("已覆盖手表笔记「备忘」", overwritten.text)

        val err = NoteProtocol.describeReply(
            NoteProtocol.NoteMessage(
                app = NoteProtocol.APP_ID,
                v = NoteProtocol.VERSION,
                type = "note_err",
                reason = "write-failed",
            )
        )
        assertEquals("failed", err.state)
    }

    @Test
    fun `parse rejects foreign and malformed messages`() {
        assertEquals(
            NoteProtocol.ERRORS.BAD_JSON,
            (NoteProtocol.parse("garbage") as NoteProtocol.ParseResult.Failure).reason,
        )
        assertEquals(
            NoteProtocol.ERRORS.BAD_APP,
            (NoteProtocol.parse("{\"app\":\"bandbox-qr\",\"v\":1,\"type\":\"qr_ack\"}") as NoteProtocol.ParseResult.Failure).reason,
        )
        assertEquals(
            NoteProtocol.ERRORS.VERSION,
            (NoteProtocol.parse("{\"app\":\"bandbox-note\",\"v\":2,\"type\":\"note_push\"}") as NoteProtocol.ParseResult.Failure).reason,
        )
        assertEquals(
            NoteProtocol.ERRORS.BAD_TYPE,
            (NoteProtocol.parse("{\"app\":\"bandbox-note\",\"v\":1}") as NoteProtocol.ParseResult.Failure).reason,
        )
    }

    @Test
    fun `encode keeps protocol key order`() {
        val json = NoteProtocol.notePushMessage("A", "B", "rename", "np-1", 7L)
        assertTrue(json, json.startsWith("{\"app\":\"bandbox-note\",\"v\":1,\"type\":\"note_push\",\"id\":\"np-1\",\"title\":\"A\",\"body\":\"B\",\"conflict\":\"rename\",\"ts\":7}"))
    }
}
