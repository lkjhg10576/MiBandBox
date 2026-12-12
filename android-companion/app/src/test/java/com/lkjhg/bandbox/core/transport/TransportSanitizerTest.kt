package com.lkjhg.bandbox.core.transport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 日志脱敏纯 JVM 单测。
 */
class TransportSanitizerTest {

    private val secret = "JBSWY3DPEHPK3PXP"

    @Test
    fun maskSecretShortValueIsFullyMasked() {
        assertEquals("****", TransportSanitizer.maskSecret("AB"))
        assertEquals("****", TransportSanitizer.maskSecret("12345678"))
    }

    @Test
    fun maskSecretLongValueKeepsOnlyEdges() {
        val masked = TransportSanitizer.maskSecret(secret)
        assertEquals("JB****XP", masked)
        assertFalse(masked.contains(secret))
    }

    @Test
    fun redactJsonSecretField() {
        val raw = """{"app":"bandbox-otp","type":"accounts","secret":"$secret","issuer":"GitHub"}"""
        val out = TransportSanitizer.redact(raw)
        assertFalse(out.contains(secret))
        assertTrue(out.contains("JB****XP"))
        assertTrue(out.contains("GitHub"))
    }

    @Test
    fun redactIsCaseAndWhitespaceInsensitive() {
        val raw = """{ "SecretKey" : "$secret" }"""
        val out = TransportSanitizer.redact(raw)
        assertFalse(out.contains(secret))
        assertTrue(out.contains("****"))
    }

    @Test
    fun redactOtpauthUriSecretParameter() {
        val raw = "otpauth://totp/GitHub:alice?secret=$secret&issuer=GitHub"
        val out = TransportSanitizer.redact(raw)
        assertFalse(out.contains(secret))
        assertTrue(out.contains("secret=JB****XP"))
        assertTrue(out.contains("issuer=GitHub"))
    }

    @Test
    fun entryTextHasTypeSizeAndNoSecret() {
        val raw = """{"app":"bandbox-otp","type":"hello","secret":"$secret"}"""
        val text = TransportSanitizer.entryText("hello", raw)
        assertTrue(text.startsWith("hello "))
        assertTrue(text.contains("B "))
        assertFalse(text.contains(secret))
    }

    /**
     * 回归：备份 `chunk` 的 `data` 内层是**转义** JSON（`\"secret\":\"…\"`），
     * 单层正则匹配不到，TOTP 密钥会明文进日志。
     */
    @Test
    fun redactNestedEscapedJsonSecretField() {
        val raw = """{"app":"bandbox-backup","type":"chunk","data":"{\"kv\":{\"otp.accounts\":[{\"secret\":\"$secret\"}]}}"}"""
        val out = TransportSanitizer.redact(raw)
        assertFalse("转义内层 secret 泄漏：$out", out.contains(secret))
        assertTrue(out.contains("JB****XP"))
    }

    @Test
    fun redactNestedEscapedJsonKeepsOtherFields() {
        val raw = """{"app":"bandbox-backup","type":"chunk","data":"{\"kv\":{\"home\":\"grid\",\"notes\":[{\"name\":\"n\",\"text\":\"t\"}]}}"}"""
        val out = TransportSanitizer.redact(raw)
        assertTrue(out.contains("grid"))
        assertTrue(out.contains("notes"))
    }

    @Test
    fun redactDoublyNestedEscapedJson() {
        // 两层转义（内层 JSON 的字符串字段里还有一份 JSON）
        val raw = """{"type":"chunk","data":"{\"data\":\"{\\\"secret\\\":\\\"$secret\\\"}\"}"}"""
        val out = TransportSanitizer.redact(raw)
        assertFalse("两层转义内层 secret 泄漏：$out", out.contains(secret))
    }

    /**
     * 回归：剪贴板 `text` 属于用户隐私正文（可能含密码 / 验证码），
     * 之前只掩码 secret，正文原文直接进了 TX/RX 日志与诊断页。
     */
    @Test
    fun redactClipboardTextBody() {
        val raw = """{"app":"bandbox-clip","type":"clip_push","id":"c1","text":"我的密码 p@ssw0rd"}"""
        val out = TransportSanitizer.redact(raw)
        assertFalse("剪贴板正文泄漏：$out", out.contains("p@ssw0rd"))
        assertTrue(out.contains("clip_push"))
        assertTrue(out.contains("c1"))
    }

    @Test
    fun redactNoteBodyAndTitle() {
        val raw = """{"app":"bandbox-note","type":"note_push","title":"私人标题","body":"私人正文"}"""
        val out = TransportSanitizer.redact(raw)
        assertFalse("便签正文泄漏：$out", out.contains("私人正文"))
        assertFalse("便签标题泄漏：$out", out.contains("私人标题"))
    }

    @Test
    fun redactLyricsLinesArray() {
        val raw = """{"app":"bandbox-lyrics","type":"line","title":"歌名","lines":["第一句","第二句"]}"""
        val out = TransportSanitizer.redact(raw)
        assertFalse("歌词行泄漏：$out", out.contains("第一句"))
        assertFalse("歌词标题泄漏：$out", out.contains("歌名"))
        assertTrue("数组应带条数提示：$out", out.contains("×2"))
    }

    @Test
    fun redactKeepsRoutingFieldsForDiagnostics() {
        // 脱敏只动用户正文，路由 / 协议字段必须保留，否则诊断页认不出消息是什么
        val raw = """{"app":"bandbox-clip","v":1,"type":"clip_ack","id":"c9","ok":true,"reason":"ok","text":"正文"}"""
        val out = TransportSanitizer.redact(raw)
        assertTrue(out.contains("bandbox-clip"))
        assertTrue(out.contains("\"type\":\"clip_ack\""))
        assertTrue(out.contains("\"id\":\"c9\""))
        assertTrue(out.contains("\"ok\":true"))
    }

    @Test
    fun redactClipboardInsideBackupChunk() {
        // 备份 chunk 的 data 内层含历史剪贴板，正文同样不得泄漏
        val raw = """{"app":"bandbox-backup","type":"chunk","data":"{\"kv\":{\"clipHistory\":[{\"text\":\"银行验证码 123456\"}]}}"}"""
        val out = TransportSanitizer.redact(raw)
        assertFalse("备份内剪贴板正文泄漏：$out", out.contains("123456"))
        assertTrue(out.contains("clipHistory"))
    }
}
