package com.lkjhg.bandbox.feature.feeds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 腾讯 / 东财报文解析单测（脱敏合成 fixture，不请求真实上游）。
 *
 * 覆盖：A 股 / 港股 / 美股字段映射、空字段保留、代码大小写过滤、
 * 一致性校验边界、字段数不足丢弃、东财 secid 回填与 data=null。
 */
class StockParsersTest {

    private fun fixture(name: String): String = FeedTestSupport.readFixture(name)

    // ------------------------------------------------------------------
    // 腾讯
    // ------------------------------------------------------------------

    @Test
    fun `tencent cn row maps fields and keeps source precision`() {
        val outcome = TencentQuoteParser.parse(
            fixture("tencent_cn.txt"),
            expectedCodes = setOf("sh000001", "sz399999"),
        )
        assertEquals(1, outcome.quotes.size)
        // 空 payload 行 + 不一致行各计一次丢弃。
        assertEquals(2, outcome.skipped)

        val quote = outcome.quotes.first()
        assertEquals("sh000001", quote.code)
        assertEquals("上证指数", quote.name)
        assertEquals("3629.10", quote.price)
        assertEquals("-0.65", quote.pct)
        assertEquals("-23.61", quote.change)
        assertEquals("CN", quote.tz)
        assertEquals("12-11 16:14", FeedTime.formatQuoteAt(quote.quoteEpochMillis, quote.tz))
        assertTrue(quote.quoteEpochMillis > 0L)
    }

    @Test
    fun `tencent hk row keeps three decimals and market timezone`() {
        val outcome = TencentQuoteParser.parse(fixture("tencent_hk.txt"), expectedCodes = setOf("hkHSI"))
        assertEquals(1, outcome.quotes.size)
        // 小写代码行（Tencent 实际不会返回）被 expectedCodes 过滤。
        assertEquals(1, outcome.skipped)

        val quote = outcome.quotes.first()
        assertEquals("hkHSI", quote.code)
        assertEquals("恒生指数", quote.name)
        assertEquals("22227.410", quote.price)
        assertEquals("-0.88", quote.pct)
        assertEquals("HK", quote.tz)
        assertEquals("12-11 18:31", FeedTime.formatQuoteAt(quote.quoteEpochMillis, quote.tz))
    }

    @Test
    fun `tencent us rows keep case and common quote time`() {
        val outcome = TencentQuoteParser.parse(
            fixture("tencent_us.txt"),
            expectedCodes = setOf("usDJI", "usIXIC"),
        )
        assertEquals(2, outcome.quotes.size)
        assertEquals(1, outcome.skipped)

        val dji = outcome.quotes.first { it.code == "usDJI" }
        assertEquals("道琼斯", dji.name)
        assertEquals("48993.88", dji.price)
        assertEquals("-0.31", dji.pct)
        assertEquals("US", dji.tz)
        assertEquals("12-11 16:40", FeedTime.formatQuoteAt(dji.quoteEpochMillis, dji.tz))

        val ixic = outcome.quotes.first { it.code == "usIXIC" }
        assertEquals("+1.09", ixic.pct)
        assertEquals("23587.96", ixic.price)
    }

    @Test
    fun `tencent splitting preserves empty fields`() {
        assertEquals(listOf("a", "", "b", ""), TencentQuoteParser.splitFields("a~~b~"))
        assertEquals(listOf(""), TencentQuoteParser.splitFields(""))
        assertEquals(listOf("", "", ""), TencentQuoteParser.splitFields("~~"))
    }

    @Test
    fun `tencent short row and empty payload are dropped`() {
        assertNull(TencentQuoteParser.parseRow("sh000001", "1~上证指数~000001~3629.10"))
        assertNull(TencentQuoteParser.parseRow("sh999999", ""))
        assertEquals(0, TencentQuoteParser.parse("v_sh999999=\"\";").quotes.size)
        assertEquals(0, TencentQuoteParser.parse("not a quote line").quotes.size)
    }

    @Test
    fun `consistency thresholds accept exact boundaries and reject beyond`() {
        // 现价 − 昨收 = 0.02（恰好阈值）通过；0.021 拒绝。
        assertTrue(TencentQuoteParser.passesConsistency(100.02, 100.0, 0.02, 0.02))
        assertFalse(TencentQuoteParser.passesConsistency(100.05, 100.0, 0.02, 0.02))

        // 涨跌幅偏差恰好 0.05 通过；0.06 拒绝。
        assertTrue(TencentQuoteParser.passesConsistency(101.0, 100.0, 1.0, 1.05))
        assertFalse(TencentQuoteParser.passesConsistency(101.0, 100.0, 1.0, 1.06))

        // 昨收为 0 时跳过除法校验，只校验价差。
        assertTrue(TencentQuoteParser.passesConsistency(100.0, 0.0, 100.0, 0.0))

        // 非有限值一律拒绝。
        assertFalse(TencentQuoteParser.passesConsistency(Double.NaN, 1.0, 0.0, 0.0))
    }

    // ------------------------------------------------------------------
    // 东方财富
    // ------------------------------------------------------------------

    private fun eastMoneyDefs(): Map<String, StockUniverse.StockDef> = listOf(
        StockUniverse.StockDef("sh000001", "上证指数", "1.000001", "CN"),
        StockUniverse.StockDef("sz399999", "异常指数", "0.399999", "CN"),
        StockUniverse.StockDef("hkHSI", "恒生指数", "100.HSI", "HK"),
        StockUniverse.StockDef("usDJI", "道琼斯", "100.DJIA", "US"),
    ).associateBy { it.secid!! }

    @Test
    fun `eastmoney maps market and code back to tencent codes`() {
        val outcome = EastMoneyQuoteParser.parse(fixture("eastmoney_mixed.json"), eastMoneyDefs())
        assertEquals(3, outcome.skipped) // 399999 价差不一致 + 两条不在 defs 表的行
        assertEquals(3, outcome.quotes.size)

        val sh = outcome.quotes.first { it.code == "sh000001" }
        assertEquals("上证指数", sh.name)
        assertEquals("3629.1", sh.price)
        assertEquals("-0.65", sh.pct)
        assertEquals("-23.61", sh.change)
        assertEquals("CN", sh.tz)
        assertEquals(1_796_976_717_000L, sh.quoteEpochMillis)
        assertEquals("12-11 16:11", FeedTime.formatQuoteAt(sh.quoteEpochMillis, sh.tz))

        val hk = outcome.quotes.first { it.code == "hkHSI" }
        assertEquals("HK", hk.tz)
        assertEquals(1_796_976_538_000L, hk.quoteEpochMillis)
        assertEquals("12-11 16:08", FeedTime.formatQuoteAt(hk.quoteEpochMillis, hk.tz))

        val us = outcome.quotes.first { it.code == "usDJI" }
        assertEquals("US", us.tz)
        assertEquals(1_797_022_786_000L, us.quoteEpochMillis)
        // f124 是绝对时间；美股按美东展示（15:59:46）。
        assertEquals("12-11 15:59", FeedTime.formatQuoteAt(us.quoteEpochMillis, us.tz))
    }

    @Test
    fun `eastmoney null data and unknown secids are failures`() {
        val empty = EastMoneyQuoteParser.parse(fixture("eastmoney_empty.json"), eastMoneyDefs())
        assertEquals(0, empty.quotes.size)

        val unknown = EastMoneyQuoteParser.parse(fixture("eastmoney_mixed.json"), emptyMap())
        assertEquals(0, unknown.quotes.size)

        val garbage = EastMoneyQuoteParser.parse("{not json", eastMoneyDefs())
        assertEquals(0, garbage.quotes.size)
    }
}