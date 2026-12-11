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
}
