package com.lkjhg.bandbox.feature.qr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 二维码文本清洗单测，向量照抄 `plugin/bandbox-helper/test/qr-import.test.mjs`。
 */
class QrCleanTest {

    private fun cleanOk(text: String?): String {
        val res = QrProtocol.clean(text)
        assertTrue("应清洗成功：$text", res is QrProtocol.CleanResult.Success)
        return (res as QrProtocol.CleanResult.Success).text
    }

    private fun cleanFail(text: String?): String {
        val res = QrProtocol.clean(text)
        assertTrue(res is QrProtocol.CleanResult.Failure)
        return (res as QrProtocol.CleanResult.Failure).reason
    }

    @Test
    fun `clean removes all newlines and trims`() {
        assertEquals("https://example.com/abc", cleanOk("  https://example.com\n/abc\r\n  "))
    }

    @Test
    fun `clean joins lines instead of keeping breaks`() {
        val text = cleanOk("WIFI:T:WPA;\nS:家;\r\nP:密码;;")
        assertEquals("WIFI:T:WPA;S:家;P:密码;;", text)
        assertFalse(text.contains("\n"))
        assertFalse(text.contains("\r"))
    }

    @Test
    fun `clean returns empty for blank input`() {
        assertEquals(QrProtocol.ERRORS.EMPTY, cleanFail(""))
        assertEquals(QrProtocol.ERRORS.EMPTY, cleanFail("   \n\r  "))
        assertEquals(QrProtocol.ERRORS.EMPTY, cleanFail(null))
    }

    @Test
    fun `clean enforces 512 byte limit`() {
        val ok512 = "a".repeat(512)
        assertEquals(ok512, cleanOk(ok512))
        assertEquals(QrProtocol.ERRORS.TOO_LARGE, cleanFail("a".repeat(513)))
    }

    @Test
    fun `clean counts chinese and emoji as utf8 bytes`() {
        val cn = "中".repeat(170)
        assertEquals(510, QrProtocol.byteLength(cn))
        assertTrue(QrProtocol.clean(cn) is QrProtocol.CleanResult.Success)

        val cn2 = "中".repeat(171)
        assertEquals(513, QrProtocol.byteLength(cn2))
        assertEquals(QrProtocol.ERRORS.TOO_LARGE, cleanFail(cn2))

        assertEquals(4, QrProtocol.byteLength("😀"))
        assertTrue(QrProtocol.clean("😀".repeat(128)) is QrProtocol.CleanResult.Success)
        assertEquals(QrProtocol.ERRORS.TOO_LARGE, cleanFail("😀".repeat(129)))
    }

    @Test
    fun `clean passes normal text through`() {
        assertEquals(
            "https://bandbox.example/qr?x=1",
            cleanOk("https://bandbox.example/qr?x=1"),
        )
    }
}
