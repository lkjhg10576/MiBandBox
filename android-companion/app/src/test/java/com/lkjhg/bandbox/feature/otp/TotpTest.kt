package com.lkjhg.bandbox.feature.otp

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 纯 JVM 单测：RFC 4226 / RFC 6238 向量、Base32、动态截断、状态机。
 * 只依赖 JUnit4 + JDK 标准库。
 */
class TotpTest {

    private val rfcSecret = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"
    private val sha256Secret = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQGEZA"
    private val sha512Secret =
        "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQGEZDGNA"

    private fun account(
        secret: String = rfcSecret,
        type: String = "totp",
        algorithm: String = "SHA1",
        digits: Int = 6,
        period: Int = 30,
        counter: Long = 0L,
    ) = Account(
        id = "acc_test",
        name = "n",
        issuer = "i",
        secret = secret,
        type = type,
        algorithm = algorithm,
        digits = digits,
        period = period,
        counter = counter,
        createdAt = 1730000000L,
        counterModifiedAt = 0L,
    )

    private fun hex(b: ByteArray): String = b.joinToString("") { "%02x".format(it) }

    @Test
    fun `RFC 4226 Appendix D HOTP-SHA1 10 vectors`() {
        val expected = listOf(
            "755224", "287082", "359152", "969429", "338314",
            "254676", "287922", "162583", "399871", "520489",
        )
        for (i in expected.indices) {
            val res = Totp.generateHotp(rfcSecret, i.toLong(), "SHA1", 6)
            assertTrue("counter=$i ok", res.ok)
            assertEquals("counter=$i code", expected[i], res.code)
        }
    }

    @Test
    fun `RFC 6238 Appendix B TOTP-SHA1 8 digit vectors`() {
        val vectors = listOf(
            59L to "94287082",
            1111111109L to "07081804",
            1111111111L to "14050471",
            1234567890L to "89005924",
            2000000000L to "69279037",
            20000000000L to "65353130",
        )
        for ((t, code) in vectors) {
            val res = Totp.generateTotp(rfcSecret, t, "SHA1", 8, 30, 0)
            assertTrue("t=$t ok", res.ok)
            assertEquals("t=$t code", code, res.code)
        }
    }

    @Test
    fun `RFC 6238 Appendix B TOTP-SHA256 8 digit vectors`() {
        val vectors = listOf(
            59L to "46119246",
            1111111109L to "68084774",
            1111111111L to "67062674",
            1234567890L to "91819424",
            2000000000L to "90698825",
            20000000000L to "77737706",
        )
        for ((t, code) in vectors) {
            val res = Totp.generateTotp(sha256Secret, t, "SHA256", 8, 30, 0)
            assertTrue("t=$t ok", res.ok)
            assertEquals("t=$t code", code, res.code)
        }
    }

    @Test
    fun `RFC 6238 Appendix B TOTP-SHA512 8 digit vectors`() {
        val vectors = listOf(
            59L to "90693936",
            1111111109L to "25091201",
            1111111111L to "99943326",
            1234567890L to "93441116",
            2000000000L to "38618901",
            20000000000L to "47863826",
        )
        for ((t, code) in vectors) {
            val res = Totp.generateTotp(sha512Secret, t, "SHA512", 8, 30, 0)
            assertTrue("t=$t ok", res.ok)
            assertEquals("t=$t code", code, res.code)
        }
    }

    @Test
    fun `TOTP 6 and 8 digit share prefix`() {
        val t = 1111111109L
        val r8 = Totp.generateTotp(rfcSecret, t, "SHA1", 8, 30, 0)
        val r6 = Totp.generateTotp(rfcSecret, t, "SHA1", 6, 30, 0)
        assertTrue(r8.ok && r6.ok)
        assertEquals(r8.code.substring(2), r6.code)
    }

    @Test
    fun `SHA-1 standard vectors`() {
        assertEquals(
            "a9993e364706816aba3e25717850c26c9cd0d89d",
            hex(Totp.sha1("abc".toByteArray(Charsets.UTF_8))),
        )
        assertEquals(
            "da39a3ee5e6b4b0d3255bfef95601890afd80709",
            hex(Totp.sha1(ByteArray(0))),
        )
    }

    @Test
    fun `Base32 rejects illegal lengths`() {
        for (bad in listOf("A", "ABC", "ABCDEF")) {
            assertFalse(bad, Totp.decodeBase32(bad).ok)
            assertEquals("invalid-secret", Totp.decodeBase32(bad).reason)
        }
    }

    @Test
    fun `Base32 accepts legal lengths`() {
        for (good in listOf("AB", "ABCD", "ABCDE", "ABCDEFG", "JBSWY3DPEHPK3PXP")) {
            assertTrue(good, Totp.decodeBase32(good).ok)
        }
    }

    @Test
    fun `Base32 normalization`() {
        assertEquals("JBSWY3DPEHPK3PXP", Totp.normalizeBase32("jbsw y3dp-ehp k3pxp=="))
        assertEquals("JBSWY3DP", Totp.normalizeBase32("jbsw1y3dp"))
    }

    @Test
    fun `Base32 decode Hello`() {
        val r = Totp.decodeBase32("JBSWY3DP")
        assertTrue(r.ok)
        assertEquals("Hello", String(r.bytes, Charsets.UTF_8))
    }

    @Test
    fun `counterToBytes 64 bit big endian`() {
        assertArrayEquals(ByteArray(8), Totp.counterToBytes(0))
        assertArrayEquals(
            byteArrayOf(0, 0, 0, 0, 0, 0, 0, 1),
            Totp.counterToBytes(1),
        )
        assertArrayEquals(
            byteArrayOf(0, 0, 0, 0x01, 0x23, 0x45, 0x67, 0x89.toByte()),
            Totp.counterToBytes(4886718345),
        )
    }

    @Test
    fun `dynamicTruncate manual vector`() {
        val mac = ByteArray(20) { it.toByte() }
        mac[19] = 0x1f
        val expected = ((0x0f and 0x7f) shl 24) or (0x10 shl 16) or (0x11 shl 8) or 0x12
        assertEquals(expected, Totp.dynamicTruncate(mac))
    }

    @Test
    fun `padCode pads and mods`() {
        assertEquals("000042", Totp.padCode(42, 6))
        assertEquals("234567", Totp.padCode(1234567, 6))
        assertEquals("00000000", Totp.padCode(0, 8))
    }

    @Test
    fun `formatCode splits in half`() {
        assertEquals("123 456", Totp.formatCode("123456"))
        assertEquals("", Totp.formatCode(""))
    }

    @Test
    fun `totpCounter remaining seconds`() {
        val c = Totp.totpCounter(59, 30, 0)
        assertEquals(1, c.counter)
        assertEquals(1, c.remaining)
        val c2 = Totp.totpCounter(60, 30, 0)
        assertEquals(2, c2.counter)
        assertEquals(30, c2.remaining)
    }

    @Test
    fun `clampPeriod outside range falls back to 30`() {
        assertEquals(30, Totp.totpCounter(0, 10, 0).period)
        assertEquals(60, Totp.totpCounter(0, 60, 0).period)
    }

    @Test
    fun `resolveOtpState invalid secret`() {
        val res = Totp.resolveOtpState(account(secret = "A"), 59, 0)
        assertFalse(res.ok)
        assertEquals("invalid-secret", res.reason)
    }

    @Test
    fun `resolveOtpState SHA256 unsupported in M1`() {
        val res = Totp.resolveOtpState(account(algorithm = "SHA256"), 59, 0)
        assertFalse(res.ok)
        assertEquals("unsupported-algorithm", res.reason)
    }

    @Test
    fun `resolveOtpState null or empty account`() {
        assertEquals("invalid-account", Totp.resolveOtpState(null, 59, 0).reason)
        assertEquals(
            "invalid-account",
            Totp.resolveOtpState(account(secret = ""), 59, 0).reason,
        )
    }

    @Test
    fun `resolveOtpState normal code matches RFC 6238`() {
        val res = Totp.resolveOtpState(account(digits = 8), 1111111109, 0)
        assertTrue(res.ok)
        assertEquals("07081804", res.code)
        assertEquals(1, res.remaining)
        assertEquals("0708 1804", Totp.formatCode(res.code))
    }

    @Test
    fun `timeOffsetSec equals time shift`() {
        val acc = account(digits = 8)
        val base = Totp.resolveOtpState(acc, 1111111109, 0)
        val shifted = Totp.resolveOtpState(acc, 1111111109 + 30, -30)
        assertEquals(base.code, shifted.code)
        assertEquals(base.remaining, shifted.remaining)
    }

    @Test
    fun `HOTP account state`() {
        val res = Totp.resolveOtpState(account(type = "hotp", counter = 0), 0, 0)
        assertTrue(res.ok)
        assertEquals("755224", res.code)
    }
}
