package com.lkjhg.bandbox.feature.otp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 纯 JVM 单测：baseline / local / deletedIds 三态差分。
 * 只依赖 JUnit4 + JDK 标准库。
 */
class OtpSyncTest {

    private val b32 = "JBSWY3DPEHPK3PXP"

    private fun mk(name: String): Account =
        OtpAccounts.newAccount(linkedMapOf("name" to name, "secret" to b32))!!

    @Test
    fun `replaceAll converges and has no pending`() {
        val sync = OtpSync.createOtpSync()
        val a = mk("a")
        val b = mk("b")
        OtpSync.replaceAll(sync, listOf(a, b))
        assertTrue(sync.loaded)
        assertFalse(OtpSync.hasPending(sync))
        val d = OtpSync.getSyncDelta(sync)
        assertEquals(0, d.upsert.size)
        assertEquals(0, d.remove.size)
    }

    @Test
    fun `local edit and add produce delta with only changes`() {
        val sync = OtpSync.createOtpSync()
        val a = mk("a")
        val b = mk("b")
        OtpSync.replaceAll(sync, listOf(a, b))
        OtpSync.applyLocalUpsert(sync, listOf(a.copy(name = "a2")))
        val c = mk("c")
        OtpSync.applyLocalUpsert(sync, listOf(c))
        val d = OtpSync.getSyncDelta(sync)
        assertEquals(2, d.upsert.size)
        assertTrue(d.upsert.any { it.id == a.id && it.name == "a2" })
        assertTrue(d.upsert.any { it.id == c.id })
        assertEquals(0, d.remove.size)
    }

    @Test
    fun `local remove goes to remove and not upsert`() {
        val sync = OtpSync.createOtpSync()
        val a = mk("a")
        OtpSync.replaceAll(sync, listOf(a))
        OtpSync.applyLocalRemove(sync, a.id)
        val d = OtpSync.getSyncDelta(sync)
        assertEquals(listOf(a.id), d.remove)
        assertEquals(0, d.upsert.size)
    }

    @Test
    fun `same credential reuses existing id`() {
        val sync = OtpSync.createOtpSync()
        val a = mk("a")
        OtpSync.replaceAll(sync, listOf(a))
        OtpSync.applyLocalUpsert(sync, listOf(mk("a")))
        assertEquals(1, sync.local.size)
        assertEquals(a.id, sync.local[0].id)
    }

    @Test
    fun `commitSuccess advances baseline and discardLocal rolls back`() {
        val sync = OtpSync.createOtpSync()
        val a = mk("a")
        OtpSync.replaceAll(sync, listOf(a))
        OtpSync.applyLocalUpsert(sync, listOf(a.copy(name = "edited")))
        OtpSync.commitSuccess(sync)
        assertFalse(OtpSync.hasPending(sync))
        assertEquals("edited", sync.baseline[0].name)
        OtpSync.applyLocalUpsert(sync, listOf(a.copy(name = "more")))
        OtpSync.discardLocal(sync)
        assertEquals("edited", sync.local[0].name)
        assertFalse(OtpSync.hasPending(sync))
    }

    @Test
    fun `replaceAll empty marks loaded`() {
        val sync = OtpSync.createOtpSync()
        OtpSync.replaceAll(sync, emptyList())
        assertTrue(sync.loaded)
        assertEquals(0, sync.local.size)
    }

    @Test
    fun `deleted id does not reappear in upsert`() {
        val sync = OtpSync.createOtpSync()
        val a = mk("a")
        OtpSync.replaceAll(sync, listOf(a))
        OtpSync.applyLocalRemove(sync, a.id)
        // 删了又用同 id 重建（异常路径）：不应回到 upsert
        OtpSync.applyLocalUpsert(sync, listOf(a.copy(name = "again")))
        val d = OtpSync.getSyncDelta(sync)
        assertEquals(0, d.upsert.size)
        assertEquals(listOf(a.id), d.remove)
    }
}
