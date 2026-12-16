package com.lkjhg.bandbox.feature.feeds

import com.lkjhg.bandbox.core.net.HttpResult
import com.lkjhg.bandbox.core.net.NetworkProbe
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [StockSearchParsers] / [StockSearchRepository] 纯 JVM 单测：
 * smartbox 解析与代码转换、东财兜底、类型过滤、相关性排序、主备源降级与无网。
 */
class StockSearchTest {

    private fun fixture(name: String): String = FeedTestSupport.readFixture(name)

    private fun searchRepository(
        http: FeedTestSupport.FakeHttp,
        network: NetworkProbe = NetworkProbe.ALWAYS,
    ): StockSearchRepository = StockSearchRepository(
        http = http,
        limiter = FeedTestSupport.noDelayLimiter(),
        network = network,
    )

    // ------------------------------------------------------------------
    // 解析与代码转换
    // ------------------------------------------------------------------

    @Test
    fun `smartbox parses unicode escapes and converts market codes`() {
        val items = StockSearchParsers.parseSmartbox(fixture("smartbox_multi.txt"))
        assertNotNull(items)
        val list = items!!

        val maotai = list.first { it.code == "sh600519" }
        assertEquals("贵州茅台", maotai.name)
        assertEquals("CN", maotai.market)
        assertEquals("A股", maotai.kind)

        val tencent = list.first { it.code == "hk00700" }
        assertEquals("腾讯控股", tencent.name)
        assertEquals("HK", tencent.market)
        assertEquals("港股", tencent.kind)

        // brk.b.n → 去掉交易所后缀并转大写 → usBRK.B
        val brk = list.first { it.code == "usBRK.B" }
        assertEquals("伯克希尔b", brk.name)
        assertEquals("US", brk.market)

        // spy.am → usSPY
        assertTrue(list.any { it.code == "usSPY" })
        // 指数 / ETF
        assertTrue(list.any { it.code == "sh000300" && it.kind == "指数" })
        assertTrue(list.any { it.code == "sh510300" && it.kind == "ETF" })
    }

    @Test
    fun `smartbox filters out fund and warrant noise and dedupes`() {
        val list = StockSearchParsers.parseSmartbox(fixture("smartbox_multi.txt"))!!
        // 场外基金 jj（007005）与窝轮 QZ（11316）被过滤。
        assertFalse(list.any { it.code == "hk007005" })
        assertFalse(list.any { it.code == "hk11316" })
        // 结果代码全部能通过现有自选校验。
        for (item in list) {
            assertEquals(item.code, StockUniverse.normalizeCustomCode(item.code))
        }
    }

    @Test
    fun `smartbox us exchange suffix stripping handles common exchanges`() {
        assertEquals("aapl", StockSearchParsers.stripUsExchangeSuffix("aapl.oq"))
        assertEquals("brk.b", StockSearchParsers.stripUsExchangeSuffix("brk.b.n"))
        assertEquals("spy", StockSearchParsers.stripUsExchangeSuffix("spy.am"))
        assertEquals("tcehy", StockSearchParsers.stripUsExchangeSuffix("tcehy.ps"))
        // 没有已知后缀时原样保留。
        assertEquals("brk.a", StockSearchParsers.stripUsExchangeSuffix("brk.a"))
        assertEquals("usBRK.A", StockSearchParsers.codeFromSmartbox("us", "brk.a.n"))
        // 港股数字不足 5 位左补 0。
        assertEquals("hk00700", StockSearchParsers.codeFromSmartbox("hk", "00700"))
        assertEquals("hk00700", StockSearchParsers.codeFromSmartbox("hk", "700"))
        assertEquals("hkHSI", StockSearchParsers.codeFromSmartbox("hk", "HSI"))
        // 不支持的市场返回 null。
        assertNull(StockSearchParsers.codeFromSmartbox("jj", "007005"))
        assertNull(StockSearchParsers.codeFromSmartbox("sh", "12345"))
    }

    @Test
    fun `smartbox empty marker and malformed body`() {
        assertEquals(emptyList<StockSearchItem>(), StockSearchParsers.parseSmartbox(fixture("smartbox_empty.txt")))  // 合法空结果
        assertNull(StockSearchParsers.parseSmartbox("not a hint response"))
        assertNull(StockSearchParsers.parseSmartbox(""))
    }

    @Test
    fun `eastmoney parses and maps quote ids to tencent codes`() {
        val items = StockSearchParsers.parseEastMoney(fixture("eastmoney_suggest.json"))
        assertNotNull(items)
        val list = items!!
        assertTrue(list.any { it.code == "hk01810" && it.name == "小米集团-W" && it.kind == "港股" })
        assertTrue(list.any { it.code == "usAAPL" && it.kind == "美股" })
        assertTrue(list.any { it.code == "usBRK.A" }) // 106.BRK_A → 下划线还原成点
        assertTrue(list.any { it.code == "usSPY" }) // 107.SPY → 美股 ETF
        assertTrue(list.any { it.code == "sh600519" && it.kind == "A股" })
        assertTrue(list.any { it.code == "hkHSI" && it.kind == "指数" })
        assertTrue(list.any { it.code == "hk00700" })
        // Bond / BK 分类被过滤。
        assertFalse(list.any { it.code == "sh500700" })
        assertFalse(list.any { it.name == "小米概念" })
    }

    @Test
    fun `eastmoney empty and malformed body`() {
        assertEquals(emptyList<StockSearchItem>(), StockSearchParsers.parseEastMoney(fixture("eastmoney_suggest_empty.json")))
        assertNull(StockSearchParsers.parseEastMoney("not json"))
        assertNull(StockSearchParsers.parseEastMoney("{}"))
    }

    @Test
    fun `rank puts exact code and name matches first`() {
        val items = listOf(
            StockSearchItem("hk00700", "腾讯控股", "HK", "港股"),
            StockSearchItem("sh000847", "腾讯济安", "CN", "指数"),
            StockSearchItem("usTCEHY", "腾讯控股(ADR)", "US", "美股"),
        )
        val ranked = StockSearchParsers.rank(items, "腾讯控股")
        assertEquals("hk00700", ranked.first().code)
        val codeRanked = StockSearchParsers.rank(items, "00700")
        assertEquals("hk00700", codeRanked.first().code)
        // 精确名称命中（腾讯济安）排在名称前缀/包含命中之前。
        val nameExact = StockSearchParsers.rank(items, "腾讯济安")
        assertEquals("sh000847", nameExact.first().code)
    }

    // ------------------------------------------------------------------
    // 仓库：主备源与错误语义
    // ------------------------------------------------------------------

    @Test
    fun `primary source success does not call eastmoney`() = runBlocking {
        val http = FeedTestSupport.FakeHttp { url, _ ->
            if (url.contains("smartbox.gtimg.cn")) {
                FeedTestSupport.ok(fixture("smartbox_multi.txt"))
            } else {
                error("unexpected url $url")
            }
        }
        val result = searchRepository(http).search(" 茅台 ")
        assertTrue(result.ok)
        assertEquals("tencent", result.source)
        assertEquals("茅台", result.query)
        assertTrue(result.items.isNotEmpty())
        assertEquals(1, http.calls.size)
        assertTrue(http.calls.first().url.contains("q=%E8%8C%85%E5%8F%B0&t=all"))
    }

    @Test
    fun `primary empty result stays on tencent without fallback`() = runBlocking {
        val http = FeedTestSupport.FakeHttp { url, _ ->
            if (url.contains("smartbox.gtimg.cn")) FeedTestSupport.ok(fixture("smartbox_empty.txt"))
            else error("unexpected url $url")
        }
        val result = searchRepository(http).search("zzzz")
        assertTrue(result.ok)
        assertEquals("tencent", result.source)
        assertTrue(result.items.isEmpty())
        assertEquals(1, http.calls.size)
    }

    @Test
    fun `primary failure falls back to eastmoney`() = runBlocking {
        val http = FeedTestSupport.FakeHttp { url, _ ->
            when {
                url.contains("smartbox.gtimg.cn") -> HttpResult(500, "boom", "UTF-8", 4)
                url.contains("searchapi.eastmoney.com") -> FeedTestSupport.ok(fixture("eastmoney_suggest.json"))
                else -> error("unexpected url $url")
            }
        }
        val result = searchRepository(http).search("小米")
        assertTrue(result.ok)
        assertEquals("eastmoney", result.source)
        assertTrue(result.items.any { it.code == "hk01810" })
        assertEquals(2, http.calls.size)
        assertTrue(http.calls.last().url.contains("input=%E5%B0%8F%E7%B1%B3&type=14&count=8"))
    }

    @Test
    fun `both sources failing returns source-error`() = runBlocking {
        val http = FeedTestSupport.FakeHttp { _, _ -> HttpResult(503, "down", "UTF-8", 4) }
        val result = searchRepository(http).search("600519")
        assertFalse(result.ok)
        assertEquals(FeedProtocol.REASONS.SOURCE_ERROR, result.reason)
        assertEquals(2, http.calls.size)
    }

    @Test
    fun `offline and blank queries skip network`() = runBlocking {
        val http = FeedTestSupport.FakeHttp { _, _ -> error("must not call network") }
        val offline = searchRepository(http, network = NetworkProbe { false }).search("600519")
        assertFalse(offline.ok)
        assertEquals(FeedProtocol.REASONS.PHONE_OFFLINE, offline.reason)

        val blank = searchRepository(http).search("   ")
        assertFalse(blank.ok)
        assertEquals(FeedProtocol.REASONS.BAD_REQUEST, blank.reason)
        assertTrue(http.calls.isEmpty())
    }

    @Test
    fun `results are limited and ranked`() = runBlocking {
        val http = FeedTestSupport.FakeHttp { url, _ ->
            if (url.contains("smartbox.gtimg.cn")) FeedTestSupport.ok(fixture("smartbox_multi.txt"))
            else error("unexpected url $url")
        }
        val result = searchRepository(http).search("600519")
        assertTrue(result.ok)
        assertTrue(result.items.size <= StockSearchRepository.DEFAULT_LIMIT)
        assertEquals("sh600519", result.items.first().code)
    }

    // ------------------------------------------------------------------
    // 代码反查名称（直接输入完整代码加入自选时补名称）
    // ------------------------------------------------------------------

    @Test
    fun `lookupName queries code without market prefix and matches exact code`() = runBlocking {
        val http = FeedTestSupport.FakeHttp { url, _ ->
            if (url.contains("smartbox.gtimg.cn")) FeedTestSupport.ok(fixture("smartbox_multi.txt"))
            else error("unexpected url $url")
        }
        val repo = searchRepository(http)

        assertEquals("贵州茅台", repo.lookupName("sh600519"))
        assertTrue(http.calls.first().url.contains("q=600519&t=all"))

        assertEquals("腾讯控股", repo.lookupName("hk00700"))
        assertEquals("伯克希尔b", repo.lookupName("usBRK.B"))
        assertNull(repo.lookupName("usAAPL")) // fixture 里没有 AAPL 条目：不拿相似结果充数
    }

    @Test
    fun `lookupName returns null when no exact code match or invalid input`() = runBlocking {
        val http = FeedTestSupport.FakeHttp { url, _ ->
            if (url.contains("smartbox.gtimg.cn")) FeedTestSupport.ok(fixture("smartbox_empty.txt"))
            else error("unexpected url $url")
        }
        val repo = searchRepository(http)
        assertNull(repo.lookupName("sh600519"))
        assertNull(repo.lookupName("not-a-code"))
        assertTrue(http.calls.isNotEmpty())
        val callsAfterInvalid = http.calls.size
        assertNull(repo.lookupName("abc"))
        assertEquals(callsAfterInvalid, http.calls.size) // 非法代码不发请求
    }

    @Test
    fun `lookupName falls back to eastmoney when smartbox fails`() = runBlocking {
        val http = FeedTestSupport.FakeHttp { url, _ ->
            when {
                url.contains("smartbox.gtimg.cn") -> HttpResult(500, "boom", "UTF-8", 4)
                url.contains("searchapi.eastmoney.com") -> FeedTestSupport.ok(fixture("eastmoney_suggest.json"))
                else -> error("unexpected url $url")
            }
        }
        val repo = searchRepository(http)
        assertEquals("贵州茅台", repo.lookupName("sh600519"))
        assertEquals("苹果", repo.lookupName("usAAPL"))
        assertEquals("恒生指数", repo.lookupName("hkHSI"))
        // 每次反查都是主源失败 + 备源成功 = 2 次请求，共 3 次反查。
        assertEquals(6, http.calls.size)
    }
}
