package com.lkjhg.bandbox.feature.clipboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * [ClipboardIntents] 纯 JVM 单测：分享文本提取与首行摘要。
 *
 * 不构造 android.content.Intent（避免 mockable android.jar 抛错），
 * Intent 适配层 [ClipboardIntents.fromIntent] 只取三个原始字段，逻辑落在这里的纯函数上。
 */
class ClipboardIntentsTest {

    @Test
    fun `extracts text from a send share`() {
        assertEquals(
            "明天上午 10 点评审",
            ClipboardIntents.extractShareText(
                ClipboardIntents.ACTION_SEND,
                ClipboardIntents.MIME_TEXT_PLAIN,
                "明天上午 10 点评审",
            ),
        )
    }

    @Test
    fun `keeps surrounding whitespace but rejects blank text`() {
        assertEquals("  hi  ", ClipboardIntents.extractShareText("android.intent.action.SEND", "text/plain", "  hi  "))
        assertNull(ClipboardIntents.extractShareText("android.intent.action.SEND", "text/plain", "   \n "))
        assertNull(ClipboardIntents.extractShareText("android.intent.action.SEND", "text/plain", null))
    }

    @Test
    fun `rejects non send actions and non text mime types`() {
        assertNull(ClipboardIntents.extractShareText(null, "text/plain", "hi"))
        assertNull(ClipboardIntents.extractShareText("android.intent.action.VIEW", "text/plain", "hi"))
        assertNull(ClipboardIntents.extractShareText("android.intent.action.SEND", "image/png", "hi"))
        // 未声明类型但带 EXTRA_TEXT 的分享仍接收。
        assertEquals("hi", ClipboardIntents.extractShareText("android.intent.action.SEND", null, "hi"))
    }

    @Test
    fun `first line skips leading blanks and normalizes newlines`() {
        assertEquals("第一行", ClipboardIntents.firstLine("第一行\n第二行"))
        assertEquals("真内容", ClipboardIntents.firstLine("\r\n  \r真内容\r\n后续"))
        assertEquals("", ClipboardIntents.firstLine(null))
        assertEquals("", ClipboardIntents.firstLine("   \n \t "))
    }

    @Test
    fun `first line truncates by utf16 units`() {
        assertEquals("字".repeat(24), ClipboardIntents.firstLine("字".repeat(40)))
        assertEquals("abcd", ClipboardIntents.firstLine("abcdef", maxLen = 4))
        val emoji = ClipboardIntents.firstLine("😀".repeat(20), maxLen = 5)
        assertEquals(5, emoji.length)
    }
}
