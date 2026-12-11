package com.lkjhg.bandbox.core.device

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * [DeviceArtCatalog] 设备名匹配单测（纯 JVM，不依赖 Compose / Android 资源）。
 *
 * 覆盖：模拟器设备名、中文变体优先级、英文蓝牙名、无基础图的旧机型回退、
 * 未知设备回退 null、目录别名唯一性与 assets 文件完整性。
 */
class DeviceArtCatalogTest {

    private fun assetOf(name: String?): String? = DeviceArtCatalog.match(name)?.asset

    @Test
    fun mockMiBand10MatchesBaseArt() {
        assertEquals("mi_band_10", assetOf("小米手环 10（模拟）"))
    }

    @Test
    fun chineseVariantsBeatBaseAlias() {
        assertEquals("mi_band_10_pro", assetOf("小米手环10 Pro"))
        assertEquals("mi_band_10_pro_ceramic", assetOf("小米手环 10 Pro 陶瓷版"))
        assertEquals("mi_band_10_ceramic", assetOf("小米手环10 陶瓷版"))
        assertEquals("mi_band_10_gold", assetOf("小米手环10 耀影金特别版"))
        assertEquals("mi_band_9_ceramic", assetOf("小米手环9陶瓷特别版"))
        assertEquals("mi_band_8_pro_genshin", assetOf("小米手环8 Pro 原神定制版"))
        assertEquals("redmi_watch_6_active", assetOf("Redmi Watch 6 活力版"))
    }

    @Test
    fun englishBluetoothNamesMatch() {
        assertEquals("mi_band_9", assetOf("Xiaomi Smart Band 9"))
        assertEquals("mi_band_10_pro", assetOf("Xiaomi Smart Band 10 Pro"))
        assertEquals("mi_band_7_pro", assetOf("Mi Band 7 Pro"))
        assertEquals("xiaomi_watch_s4_41", assetOf("XIAOMI Watch S4 41mm"))
        assertEquals("xiaomi_watch_s3_esim", assetOf("Xiaomi Watch S3 eSIM"))
        assertEquals("redmi_band_4", assetOf("Redmi Band 4"))
        assertEquals("redmi_watch_2", assetOf("REDMI Watch 2"))
    }

    @Test
    fun oldModelsWithoutBaseImageFallBackToSoleImage() {
        assertEquals("mi_band_8_nfc", assetOf("小米手环 8"))
        assertEquals("mi_band_7_nfc", assetOf("Mi Band 7"))
        assertEquals("mi_band_5_nfc", assetOf("小米手环5 NFC版"))
        assertEquals("mi_band_11_nfc", assetOf("小米手环 11"))
    }

    @Test
    fun unknownOrBlankReturnsNull() {
        assertNull(assetOf(null))
        assertNull(assetOf(""))
        assertNull(assetOf("Some Unknown Watch"))
    }

    @Test
    fun everyDisplayNameMatchesItsOwnArt() {
        for (art in DeviceArtCatalog.arts) {
            assertEquals(art.displayName, art.asset, assetOf(art.displayName))
        }
    }

    @Test
    fun aliasesAreUniqueAcrossModels() {
        val owners = mutableMapOf<String, String>()
        val collisions = mutableListOf<String>()
        for (art in DeviceArtCatalog.arts) {
            for (alias in art.aliases.map(DeviceArtCatalog::normalizeAlias).filter { it.isNotEmpty() }) {
                val previous = owners.putIfAbsent(alias, art.asset)
                if (previous != null && previous != art.asset) {
                    collisions += "$alias -> $previous / ${art.asset}"
                }
            }
        }
        assertTrue(collisions.toString(), collisions.isEmpty())
    }

    @Test
    fun everyCatalogAssetExists() {
        val dir = File("src/main/assets/device_art")
        assertTrue("缺少目录 $dir", dir.isDirectory)
        val missing = DeviceArtCatalog.arts.filter { !File(dir, "${it.asset}.webp").isFile }
        assertTrue("缺少样式图：$missing", missing.isEmpty())
    }
}