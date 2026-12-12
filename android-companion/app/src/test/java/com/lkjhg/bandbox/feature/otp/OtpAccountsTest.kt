package com.lkjhg.bandbox.feature.otp

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 纯 JVM 单测：账户规范化 / 校验 / otpauth 解析与生成 / 合并与增量。
 * 只依赖 JUnit4 + Gson + JDK 标准库。
 */
class OtpAccountsTest {

    private val b32 = "JBSWY3DPEHPK3PXP"

    private fun keysOf(a: Account): List<String> {
        val obj = JsonParser.parseString(a.stableJson()).asJsonObject
        return obj.keySet().toList()
    }

    @Test
    fun `normalizeAccount fields and fixed key order`() {
        val a = OtpAccounts.normalizeAccount(
            linkedMapOf("secret" to "jbsw y3dpeh pk3pxp", "name" to "alice", "issuer" to "GitHub", "algorithm" to "sha-1", "digits" to "8"),
        )
        assertEquals(null, a) // 无 id → null

        val b = OtpAccounts.normalizeAccount(
            linkedMapOf("id" to "acc_1", "secret" to "jbsw y3dpeh pk3pxp", "name" to "alice"),
        )
        assertNotNull(b)
        assertEquals("acc_1", b!!.id)
        assertEquals(b32, b.secret)
        assertEquals("totp", b.type)
        assertEquals("SHA1", b.algorithm)
        assertEquals(6, b.digits)
        assertEquals(30, b.period)
        assertEquals(
            listOf(
                "id", "name", "issuer", "secret", "type", "algorithm",
                "digits", "period", "counter", "createdAt", "counterModifiedAt", "extraParams",
            ),
            keysOf(b),
        )
    }

    @Test
    fun `normalizeAccount unknown algorithm and digits`() {
        val a = OtpAccounts.normalizeAccount(linkedMapOf("id" to "x", "secret" to b32, "algorithm" to "FOO", "digits" to 7))
        assertEquals("SHA1", a!!.algorithm)
        assertEquals(6, a.digits)
        val b = OtpAccounts.normalizeAccount(linkedMapOf("id" to "x", "secret" to b32, "digits" to 8))
        assertEquals(8, b!!.digits)
    }

    @Test
    fun `normalizeAccount period clamp and counter non negative`() {
        assertEquals(30, OtpAccounts.normalizeAccount(linkedMapOf("id" to "x", "secret" to b32, "period" to 10))!!.period)
        assertEquals(60, OtpAccounts.normalizeAccount(linkedMapOf("id" to "x", "secret" to b32, "period" to 60))!!.period)
        assertEquals(0, OtpAccounts.normalizeAccount(linkedMapOf("id" to "x", "secret" to b32, "counter" to -5))!!.counter)
    }

    @Test
    fun `normalizeAccount name issuer truncation`() {
        val a = OtpAccounts.normalizeAccount(
            linkedMapOf("id" to "x", "secret" to b32, "name" to "名".repeat(50), "issuer" to "I".repeat(30)),
        )!!
        assertEquals(OtpAccounts.NAME_LIMIT, a.name.length)
        assertEquals(OtpAccounts.ISSUER_LIMIT, a.issuer.length)
    }

    @Test
    fun `validateAccount rejects bad secret`() {
        assertFalse(OtpAccounts.validateAccount(linkedMapOf("id" to "x", "secret" to "A")).ok)
        assertEquals("bad-secret", OtpAccounts.validateAccount(linkedMapOf("id" to "x", "secret" to "A")).reason)
        assertFalse(OtpAccounts.validateAccount(linkedMapOf("secret" to b32)).ok)
        assertTrue(OtpAccounts.validateAccount(linkedMapOf("id" to "x", "secret" to b32)).ok)
    }

    @Test
    fun `newAccount generates id and createdAt`() {
        val a = OtpAccounts.newAccount(linkedMapOf("name" to "alice", "secret" to b32))
        assertNotNull(a)
        assertTrue(a!!.id.startsWith("acc_"))
        assertTrue(a.createdAt > 1600000000L)
    }

    @Test
    fun `parseOtpauthUri standard totp`() {
        val r = OtpAccounts.parseOtpauthUri("otpauth://totp/GitHub:alice?secret=$b32&issuer=GitHub")
        assertTrue(r.ok)
        assertEquals("GitHub", r.account!!.issuer)
        assertEquals("alice", r.account.name)
        assertEquals(b32, r.account.secret)
        assertEquals("totp", r.account.type)
    }

    @Test
    fun `parseOtpauthUri keeps literal plus in label`() {
        // decodeURIComponent 不把 '+' 当空格（URLDecoder 会），否则 name/issuer 与真源不一致。
        val r = OtpAccounts.parseOtpauthUri("otpauth://totp/Issuer:a+b?secret=$b32")
        assertTrue(r.ok)
        assertEquals("a+b", r.account!!.name)
        assertEquals("Issuer", r.account.issuer)
        // %2B 与字面 + 等价。
        assertEquals(
            "a+b",
            OtpAccounts.parseOtpauthUri("otpauth://totp/Issuer:a%2Bb?secret=$b32").account!!.name,
        )
        // 查询参数里的 + 仍按 JS 口径解码为空格。
        assertEquals(
            "a b",
            OtpAccounts.parseOtpauthUri("otpauth://totp/x?secret=$b32&issuer=a+b").account!!.issuer,
        )
    }

    @Test
    fun `normalizeAccount keeps values beyond Int range`() {
        val a = OtpAccounts.normalizeAccount(
            linkedMapOf(
                "id" to "x",
                "secret" to b32,
                "counter" to 5000000000L,
                "createdAt" to 1770000000000L,
                "counterModifiedAt" to 9000000000L,
            ),
        )!!
        assertEquals(5000000000L, a.counter)
        assertEquals(1770000000000L, a.createdAt)
        assertEquals(9000000000L, a.counterModifiedAt)
        // 非整数仍向下取整（JS Math.floor）。
        assertEquals(
            7L,
            OtpAccounts.normalizeAccount(linkedMapOf("id" to "y", "secret" to b32, "counter" to 7.9))!!.counter,
        )
    }

    @Test
    fun `parseOtpauthUri escaped slash and html entity`() {
        val r = OtpAccounts.parseOtpauthUri(
            "otpauth:\\/\\/totp\\/GitHub:alice?secret=$b32&amp;issuer=GitHub&amp;digits=8",
        )
        assertTrue(r.ok)
        assertEquals(8, r.account!!.digits)
        assertEquals("GitHub", r.account.issuer)
    }

    @Test
    fun `parseOtpauthUri case insensitive params and label fallback`() {
        val r = OtpAccounts.parseOtpauthUri("otpauth://totp/My%20Issuer%3Abob?SECRET=$b32&Digits=6")
        assertTrue(r.ok)
        assertEquals("My Issuer", r.account!!.issuer)
        assertEquals("bob", r.account.name)
    }

    @Test
    fun `parseOtpauthUri issuer param wins over label prefix`() {
        val r = OtpAccounts.parseOtpauthUri("otpauth://totp/A:alice?secret=$b32&issuer=B")
        assertEquals("B", r.account!!.issuer)
        assertEquals("alice", r.account.name)
    }

    @Test
    fun `parseOtpauthUri invalid forms`() {
        assertFalse(OtpAccounts.parseOtpauthUri("otpauth://totp/x?secret=$b32&digits=7").ok)
        assertFalse(OtpAccounts.parseOtpauthUri("https://totp/x?secret=$b32").ok)
        assertFalse(OtpAccounts.parseOtpauthUri("otpauth://totp/x?secret=A").ok)
        assertFalse(OtpAccounts.parseOtpauthUri("otpauth://hotp/x?secret=$b32&counter=-1").ok)
    }

    @Test
    fun `parseOtpauthUri hotp counter and sha256`() {
        val r = OtpAccounts.parseOtpauthUri("otpauth://hotp/x?secret=$b32&counter=5&algorithm=SHA256")
        assertTrue(r.ok)
        assertEquals("hotp", r.account!!.type)
        assertEquals(5, r.account.counter)
        assertEquals("SHA256", r.account.algorithm)
    }

    @Test
    fun `parseOtpauthText multiline with invalid tokens`() {
        val text = listOf(
            "otpauth://totp/A:one?secret=$b32",
            "junk line",
            "otpauth://totp/B:two?secret=GEZDGNBVGY3TQOJQ",
        ).joinToString("\n")
        val r = OtpAccounts.parseOtpauthText(text)
        assertEquals(2, r.count)
        assertEquals(2, r.invalid.size)
        assertEquals("bad-account", r.invalid[0].reason)
        assertFalse(r.ok)
    }

    @Test
    fun `buildOtpauthUri roundtrip`() {
        val a = OtpAccounts.newAccount(linkedMapOf("name" to "alice", "issuer" to "GitHub", "secret" to b32))!!
        val uri = OtpAccounts.buildOtpauthUri(a)
        assertTrue(uri.startsWith("otpauth://totp/GitHub%3Aalice?secret=$b32"))
        assertTrue(uri.contains("&issuer=GitHub"))
        val back = OtpAccounts.parseOtpauthUri(uri)
        assertTrue(back.ok)
        assertEquals(a.secret, back.account!!.secret)
        assertEquals(a.issuer, back.account.issuer)
        assertEquals(a.name, back.account.name)
    }

    @Test
    fun `buildOtpauthUri non default fields`() {
        val a = OtpAccounts.newAccount(
            linkedMapOf("name" to "x", "secret" to b32, "algorithm" to "SHA256", "digits" to 8, "period" to 60),
        )!!
        val uri = OtpAccounts.buildOtpauthUri(a)
        assertTrue(uri.contains("&algorithm=SHA256"))
        assertTrue(uri.contains("&digits=8"))
        assertTrue(uri.contains("&period=60"))
    }

    @Test
    fun `exportAllAsUris multiline`() {
        val list = listOf(
            OtpAccounts.newAccount(linkedMapOf("name" to "a", "secret" to b32))!!,
            OtpAccounts.newAccount(linkedMapOf("name" to "b", "secret" to "GEZDGNBVGY3TQOJQ"))!!,
        )
        val text = OtpAccounts.exportAllAsUris(list)
        assertEquals(2, text.split("\n").size)
        assertEquals(2, OtpAccounts.parseOtpauthText(text).count)
    }

    @Test
    fun `upsertAccounts replaces in place and appends`() {
        val a1 = OtpAccounts.newAccount(linkedMapOf("name" to "a", "secret" to b32))!!
        val a2 = OtpAccounts.newAccount(linkedMapOf("name" to "b", "secret" to "GEZDGNBVGY3TQOJQ"))!!
        val a3 = OtpAccounts.newAccount(linkedMapOf("name" to "c", "secret" to "MFRGGZDFMZTWQ2LK"))!!
        val merged = OtpAccounts.upsertAccounts(listOf(a1, a2), listOf(a2.copy(name = "b2"), a3))
        assertEquals(3, merged.size)
        assertEquals(a1.id, merged[0].id)
        assertEquals("b2", merged[1].name)
        assertEquals(a3.id, merged[2].id)
    }

    @Test
    fun `mergeDelta removes then upserts`() {
        val a1 = OtpAccounts.newAccount(linkedMapOf("name" to "a", "secret" to b32))!!
        val a2 = OtpAccounts.newAccount(linkedMapOf("name" to "b", "secret" to "GEZDGNBVGY3TQOJQ"))!!
        val a3 = OtpAccounts.newAccount(linkedMapOf("name" to "c", "secret" to "MFRGGZDFMZTWQ2LK"))!!
        val out = OtpAccounts.mergeDelta(listOf(a1, a2), listOf(a3), listOf(a1.id))
        assertEquals(2, out.size)
        assertEquals(a2.id, out[0].id)
        assertEquals(a3.id, out[1].id)
    }

    @Test
    fun `sameAccountCore compares credentials`() {
        val a = OtpAccounts.newAccount(linkedMapOf("name" to "a", "issuer" to "I", "secret" to b32))!!
        val b = OtpAccounts.newAccount(linkedMapOf("name" to "a", "issuer" to "I", "secret" to b32))!!
        assertTrue(OtpAccounts.sameAccountCore(a, b))
        val c = OtpAccounts.newAccount(linkedMapOf("name" to "a", "issuer" to "I", "secret" to "GEZDGNBVGY3TQOJQ"))!!
        assertFalse(OtpAccounts.sameAccountCore(a, c))
    }

    @Test
    fun `normalizeAccount output json is stable`() {
        val a = OtpAccounts.newAccount(linkedMapOf("name" to "a", "secret" to b32))!!
        val b = OtpAccounts.normalizeAccount(
            JsonParser.parseString(a.stableJson()).asJsonObject,
        )!!
        assertEquals(a.stableJson(), b.stableJson())
    }
}
