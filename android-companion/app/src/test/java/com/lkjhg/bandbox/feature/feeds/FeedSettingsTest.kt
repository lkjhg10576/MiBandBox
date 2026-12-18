package com.lkjhg.bandbox.feature.feeds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** [FeedSettings] / [StockUniverse] 的代码校验与容量边界（纯 JVM）。 */
class FeedSettingsTest {

    private fun settings(): FeedSettings = FeedSettings(FeedTestSupport.MemoryKeyValueStore())

    @Test
    fun `custom code validation keeps market prefix and us case`() {
        assertEquals("sh000001", StockUniverse.normalizeCustomCode("SH000001"))
        assertEquals("sz399006", StockUniverse.normalizeCustomCode(" sz399006 "))
        assertEquals("hk00700", StockUniverse.normalizeCustomCode("hk00700"))
        assertEquals("hkHSI", StockUniverse.normalizeCustomCode("hkHSI"))
        assertEquals("usAAPL", StockUniverse.normalizeCustomCode("usAAPL"))
        assertEquals("usBRK.A", StockUniverse.normalizeCustomCode("usBRK.A"))

        assertNull(StockUniverse.normalizeCustomCode("abc"))
        assertNull(StockUniverse.normalizeCustomCode("sh123"))
        assertNull(StockUniverse.normalizeCustomCode("sh0000011"))
        assertNull(StockUniverse.normalizeCustomCode("us"))
        assertNull(StockUniverse.normalizeCustomCode("us\$AAPL"))
        assertNull(StockUniverse.normalizeCustomCode("sh000001".repeat(5)))
    }

    @Test
    fun `custom list dedupes truncates at 12 and persists`() {
        val settings = settings()
        val codes = ArrayList<String>()
        for (i in 0 until 15) codes.add("sh" + (600000 + i).toString())
        codes.add("sh600000") // 重复
        codes.add("bad-code")

        val saved = settings.saveCustomStockCodes(codes)
        assertEquals(FeedProtocol.MAX_STOCK_ITEMS, saved.size)
        assertEquals("sh600000", saved.first())
        assertEquals(saved, settings.customStockCodes())
    }

    @Test
    fun `custom stock names persist and prune removed codes`() {
        val settings = settings()
        val saved = settings.saveCustomStockCodes(
            listOf("sh600519", "hk00700"),
            mapOf("sh600519" to "贵州茅台", "hk00700" to "腾讯控股", "usAAPL" to "苹果"),
        )
        assertEquals(listOf("sh600519", "hk00700"), saved)
        assertEquals(
            mapOf("sh600519" to "贵州茅台", "hk00700" to "腾讯控股"),
            settings.customStockNames(),
        )

        // 删除一只后只保留剩余代码的名称。
        settings.saveCustomStockCodes(listOf("hk00700"), settings.customStockNames())
        assertEquals(mapOf("hk00700" to "腾讯控股"), settings.customStockNames())

        // 缺省 names 时沿用旧名；全部删除时清掉名称键。
        settings.saveCustomStockCodes(listOf("hk00700", "usAAPL"))
        assertEquals("腾讯控股", settings.customStockNames()["hk00700"])
        assertNull(settings.customStockNames()["usAAPL"])
        settings.saveCustomStockCodes(emptyList())
        assertTrue(settings.customStockNames().isEmpty())
        assertEquals(emptyList<String>(), settings.customStockCodes())
    }

    @Test
    fun `custom stock buys and shares persist normalize and prune with codes`() {
        val settings = settings()
        val saved = settings.saveCustomStockCodes(
            listOf("sh600519", "hk00700", "usAAPL"),
            mapOf("sh600519" to "贵州茅台", "hk00700" to "腾讯控股", "usAAPL" to "苹果"),
            mapOf("sh600519" to "1450.00", "hk00700" to " 420.000 ", "usAAPL" to "abc"),
            mapOf("sh600519" to " 100 ", "hk00700" to "200", "usAAPL" to "-5"),
        )
        assertEquals(3, saved.size)
        assertEquals(mapOf("sh600519" to "1450.00", "hk00700" to "420.000"), settings.customStockBuys())
        assertEquals(mapOf("sh600519" to "100", "hk00700" to "200"), settings.customStockShares())

        // 删除一只后买入价与股数随之清理。
        settings.saveCustomStockCodes(
            listOf("hk00700"),
            settings.customStockNames(),
            settings.customStockBuys(),
            settings.customStockShares(),
        )
        assertEquals(mapOf("hk00700" to "420.000"), settings.customStockBuys())
        assertEquals(mapOf("hk00700" to "200"), settings.customStockShares())

        // 缺省 buys / shares 时沿用旧值（不因改名/补名丢失持仓）。
        settings.saveCustomStockCodes(listOf("hk00700", "sh600519"))
        assertEquals("420.000", settings.customStockBuys()["hk00700"])
        assertEquals("200", settings.customStockShares()["hk00700"])
        assertNull(settings.customStockBuys()["sh600519"])
        assertNull(settings.customStockShares()["sh600519"])

        // 显式传入 buys / shares 覆盖旧值。
        settings.saveCustomStockCodes(
            listOf("hk00700"),
            settings.customStockNames(),
            mapOf("hk00700" to "410.5"),
            mapOf("hk00700" to "350"),
        )
        assertEquals(mapOf("hk00700" to "410.5"), settings.customStockBuys())
        assertEquals(mapOf("hk00700" to "350"), settings.customStockShares())

        settings.saveCustomStockCodes(emptyList())
        assertTrue(settings.customStockBuys().isEmpty())
        assertTrue(settings.customStockShares().isEmpty())
    }

    @Test
    fun `fx base and quotes are normalized and capped`() {
        val settings = settings()
        assertEquals("CNY", settings.fxBase())
        assertEquals(10, settings.fxQuotes().size)

        assertEquals("USD", settings.saveFxBase("usd"))
        assertEquals("USD", settings.fxBase())
        assertNull(settings.saveFxBase("US"))
        assertNull(settings.saveFxBase("US1"))

        val quotes = listOf(
            "USD", "EUR", "HKD", "JPY", "GBP", "KRW", "AUD", "CAD", "SGD", "TWD",
            "CHF", "NZD", "SEK", "PLN", "USD",
        )
        val saved = settings.saveFxQuotes(quotes)
        assertEquals(FeedProtocol.MAX_FX_ITEMS, saved.size)
        assertTrue(saved.none { it == "USD" }) // 基准币被排除
        assertTrue(saved.contains("CHF"))
        assertTrue(saved.contains("NZD"))
        assertTrue(saved.contains("SEK"))
        assertTrue(!saved.contains("PLN"))
    }

    @Test
    fun `empty quote list falls back to defaults without base`() {
        val settings = settings()
        val saved = settings.saveFxQuotes(emptyList())
        assertEquals(10, saved.size)
        assertTrue(saved.none { it == "CNY" })

        settings.saveFxBase("USD")
        val defaults = settings.fxQuotes()
        assertTrue(defaults.none { it == "USD" })
    }

    @Test
    fun `secid mapping only covers sh sz and hk`() {
        assertEquals("1.000001", StockUniverse.secidOf("sh000001"))
        assertEquals("0.399001", StockUniverse.secidOf("sz399001"))
        assertEquals("116.00700", StockUniverse.secidOf("hk00700"))
        assertNull(StockUniverse.secidOf("usAAPL"))
        assertNull(StockUniverse.secidOf("usDJI"))
        assertNull(StockUniverse.secidOf("sh123"))
        assertNull(StockUniverse.secidOf("xx000001"))
    }

    @Test
    fun `market timezone follows code prefix`() {
        assertEquals("CN", StockUniverse.marketTzOf("sh000001"))
        assertEquals("CN", StockUniverse.marketTzOf("sz399001"))
        assertEquals("HK", StockUniverse.marketTzOf("hkHSI"))
        assertEquals("US", StockUniverse.marketTzOf("usDJI"))
        assertEquals("CN", StockUniverse.marketTzOf("a"))
    }
}