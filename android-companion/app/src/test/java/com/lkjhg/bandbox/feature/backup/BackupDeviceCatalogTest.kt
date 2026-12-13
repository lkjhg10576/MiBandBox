package com.lkjhg.bandbox.feature.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * [BackupDeviceCatalog] 纯 JVM 单测：设备名优先、profile 回退、未知来源。
 */
class BackupDeviceCatalogTest {

    @Test
    fun `设备名优先并匹配到标准名与外观图`() {
        val info = BackupDeviceCatalog.resolve("band10", "Xiaomi Smart Band 10")
        assertEquals("小米手环 10", info?.displayName)
        assertEquals("mi_band_10", info?.artAsset)
    }

    @Test
    fun `无设备名时按 profile 回退到机型组与代表图`() {
        val pro = BackupDeviceCatalog.resolve("pro336", "")
        assertEquals("小米手环 9 Pro / 10 Pro", pro?.displayName)
        assertEquals("mi_band_10_pro", pro?.artAsset)

        val circle41 = BackupDeviceCatalog.resolve("watch466_41", "  ")
        assertEquals("小米手表 S4 / S5 41mm", circle41?.displayName)
        assertEquals("xiaomi_watch_s4_41", circle41?.artAsset)
    }

    @Test
    fun `未知 profile 原样展示且没有外观图`() {
        val info = BackupDeviceCatalog.resolve("band99", "")
        assertEquals("band99", info?.displayName)
        assertNull(info?.artAsset)
    }

    @Test
    fun `profile 与设备名都为空返回 null`() {
        assertNull(BackupDeviceCatalog.resolve("", ""))
        assertNull(BackupDeviceCatalog.resolve("   ", "  "))
    }
}