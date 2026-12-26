package com.lkjhg.bandbox.feature.feeds

import com.lkjhg.bandbox.core.net.HttpResult
import com.lkjhg.bandbox.core.net.NetworkProbe
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.SocketTimeoutException

/**
 * [StockRepository] 纯 JVM 单测：TTL / force 冷却 / 东财降级 / 缓存回退 /
 * 无网与 HTTP 错误映射 / 自选串行与风险隔离。
 */
class StockRepositoryTest {

    private val cnBody = FeedTestSupport.readFixture("tencent_cn.txt")
    private val eastMoneyBody = FeedTestSupport.readFixture("eastmoney_mixed.json")

    private fun tencentHandler(
        tencent: () -> HttpResult = { FeedTestSupport.ok(cnBody) },
    ) = FeedTestSupport.FakeHttp { url, charset ->
        if (url.contains("qt.gtimg.cn")) tencent() else error("unexpected url $url")
    }

    private fun bothSources(
        tencent: () -> HttpResult,
        eastMoney: () -> HttpResult,
    ) = FeedTestSupport.FakeHttp { url, charset ->
        when {
            url.contains("qt.gtimg.cn") -> tencent()
            url.contains("push2.eastmoney.com") -> eastMoney()
            else -> error("unexpected url $url")
        }
    }

    @Test
    fun `fresh fetch is tencent and TTL hit returns cached without upstream`() = runBlocking {
        var now = FeedTestSupport.NOW
        val http = tencentHandler()
        val repo = FeedTestSupport.stockRepository(http, clock = { now })

        val first = repo.get("cn")
        assertTrue(first.ok)
        assertFalse(first.cached)
        assertEquals("cn", first.group)
        assertEquals("tencent", first.src)
        assertEquals("CN", first.tz)
        assertEquals("12-11 16:14", first.quoteAt)
        assertEquals(FeedTime.formatShortTime(now, FeedTime.BEIJING), first.fetchedAt)
        assertEquals(1, first.items.size)
        assertEquals("sh000001", first.items.first().code)
        assertEquals(1, http.calls.size)
        assertEquals(java.nio.charset.Charset.forName("GBK"), http.calls.first().charset)
        assertTrue(http.calls.first().url.contains("q=sh000001,sz399001,sz399006,sh000300,sh000688"))

        now += 10_000L
        val second = repo.get("cn")
        assertTrue(second.cached)
        assertEquals(first.fetchedAt, second.fetchedAt)
        assertEquals(1, http.calls.size)

        now += 25_000L
        val third = repo.get("cn")
        assertFalse(third.cached)
        assertEquals(2, http.calls.size)
    }

    @Test
    fun `force request obeys cooldown then refreshes`() = runBlocking {
        var now = FeedTestSupport.NOW
        val http = tencentHandler()
        val repo = FeedTestSupport.stockRepository(http, clock = { now })

        val first = repo.get("cn", force = true)
        assertFalse(first.cached)
        assertEquals(1, http.calls.size)

        now += 5_000L
        val cooling = repo.get("cn", force = true)
        assertTrue(cooling.cached)
        assertEquals(first.fetchedAt, cooling.fetchedAt)
        assertEquals(1, http.calls.size)

        now += 26_000L
        val refreshed = repo.get("cn", force = true)
        assertFalse(refreshed.cached)
        assertEquals(2, http.calls.size)
    }

    @Test
    fun `tencent http error falls back to eastmoney`() = runBlocking {
        val http = bothSources(
            tencent = { HttpResult(status = 500, body = "boom", charset = "UTF-8", bytes = 4) },
            eastMoney = { FeedTestSupport.ok(eastMoneyBody) },
        )
        val repo = FeedTestSupport.stockRepository(http)
        val snapshot = repo.get("cn")

        assertTrue(snapshot.ok)
        assertFalse(snapshot.cached)
        assertEquals("eastmoney", snapshot.src)
        assertEquals(1, snapshot.items.size)
        assertEquals("sh000001", snapshot.items.first().code)
        assertEquals("3629.1", snapshot.items.first().price)
        assertEquals(2, http.calls.size)
        assertTrue(http.calls.last().url.contains("secids=1.000001,0.399001,0.399006,1.000300,1.000688"))
    }

    @Test
    fun `tencent empty parse falls back to eastmoney`() = runBlocking {
        val http = bothSources(
            tencent = { FeedTestSupport.ok("v_sh000001=\"1~上证指数\";") },
            eastMoney = { FeedTestSupport.ok(eastMoneyBody) },
        )
        val repo = FeedTestSupport.stockRepository(http)
        val snapshot = repo.get("cn")
        assertTrue(snapshot.ok)
        assertEquals("eastmoney", snapshot.src)
    }

    @Test
    fun `both sources failing returns last cache and keeps its metadata`() = runBlocking {
        var now = FeedTestSupport.NOW
        var fail = false
        val http = bothSources(
            tencent = {
                if (fail) throw SocketTimeoutException("timeout") else FeedTestSupport.ok(cnBody)
            },
            eastMoney = { error("eastmoney should not be called on success") },
        )
        val repo = FeedTestSupport.stockRepository(http, clock = { now })
        val first = repo.get("cn")
        assertTrue(first.ok)

        fail = true
        now += 31_000L
        val fallback = repo.get("cn", force = true)
        assertTrue(fallback.ok)
        assertTrue(fallback.cached)
        assertEquals("tencent", fallback.src)
        assertEquals(first.fetchedAt, fallback.fetchedAt)
        assertEquals(first.quoteAt, fallback.quoteAt)
        assertEquals(first.items, fallback.items)
    }

    @Test
    fun `both sources failing without cache reports source-timeout`() = runBlocking {
        val http = bothSources(
            tencent = { throw SocketTimeoutException("timeout") },
            eastMoney = { throw SocketTimeoutException("timeout") },
        )
        val repo = FeedTestSupport.stockRepository(http)
        val snapshot = repo.get("cn")

        assertFalse(snapshot.ok)
        assertEquals(FeedProtocol.REASONS.SOURCE_TIMEOUT, snapshot.reason)
        assertEquals("行情源响应超时", snapshot.msg)
        assertEquals(2, http.calls.size)
    }

    @Test
    fun `status 403 maps to source-blocked and 429 to rate-limited`() = runBlocking {
        val forbidden = bothSources(
            tencent = { HttpResult(403, "forbidden", "UTF-8", 9) },
            eastMoney = { HttpResult(403, "forbidden", "UTF-8", 9) },
        )
        val blocked = FeedTestSupport.stockRepository(forbidden).get("cn")
        assertFalse(blocked.ok)
        assertEquals(FeedProtocol.REASONS.SOURCE_BLOCKED, blocked.reason)

        val throttled = bothSources(
            tencent = { HttpResult(429, "too many", "UTF-8", 8) },
            eastMoney = { HttpResult(429, "too many", "UTF-8", 8) },
        )
        val limited = FeedTestSupport.stockRepository(throttled).get("cn")
        assertFalse(limited.ok)
        assertEquals(FeedProtocol.REASONS.RATE_LIMITED, limited.reason)
    }

    @Test
    fun `offline phone never calls upstream and can fall back to cache`() = runBlocking {
        var online = true
        var now = FeedTestSupport.NOW
        val http = tencentHandler()
        val repo = FeedTestSupport.stockRepository(
            http,
            clock = { now },
            network = NetworkProbe { online },
        )

        val first = repo.get("cn")
        assertTrue(first.ok)
        assertEquals(1, http.calls.size)

        online = false
        now += 31_000L
        val cached = repo.get("cn", force = true)
        assertTrue(cached.ok)
        assertTrue(cached.cached)
        assertEquals(1, http.calls.size)

        val noCacheRepo = FeedTestSupport.stockRepository(
            http,
            network = NetworkProbe { false },
        )
        val offline = noCacheRepo.get("hk")
        assertFalse(offline.ok)
        assertEquals(FeedProtocol.REASONS.PHONE_OFFLINE, offline.reason)
        assertEquals(1, http.calls.size)
    }

    @Test
    fun `us group keeps tencent quote time and timezone`() = runBlocking {
        val http = FeedTestSupport.FakeHttp { url, _ ->
            if (url.contains("qt.gtimg.cn")) {
                FeedTestSupport.ok(FeedTestSupport.readFixture("tencent_us.txt"))
            } else {
                error("unexpected url $url")
            }
        }
        val repo = FeedTestSupport.stockRepository(http)
        val snapshot = repo.get("us")
        assertTrue(snapshot.ok)
        assertEquals("US", snapshot.tz)
        assertEquals("12-11 16:40", snapshot.quoteAt)
        assertEquals(2, snapshot.items.size)
        assertEquals(listOf("usDJI", "usIXIC"), snapshot.items.map { it.code })
    }

    @Test
    fun `custom group sends codes in order and skips eastmoney when us stocks present`() = runBlocking {
        val store = FeedTestSupport.MemoryKeyValueStore()
        val settings = FeedSettings(store)
        settings.saveCustomStockCodes(listOf("usAAPL", "sh600519", "hk00700"))
        val http = bothSources(
            tencent = { FeedTestSupport.ok("") },
            eastMoney = { FeedTestSupport.ok(eastMoneyBody) },
        )
        val repo = FeedTestSupport.stockRepository(http, store = store, settings = settings)
        val snapshot = repo.get("custom")

        assertEquals(1, http.calls.size)
        assertTrue(http.calls.first().url.contains("q=usAAPL,sh600519,hk00700"))
        assertFalse(snapshot.ok)
        assertEquals("custom", snapshot.group)
    }

    @Test
    fun `custom group with only mapped codes can fall back to eastmoney`() = runBlocking {
        val store = FeedTestSupport.MemoryKeyValueStore()
        val settings = FeedSettings(store)
        settings.saveCustomStockCodes(listOf("sh600519", "hk00700"))
        val http = bothSources(
            tencent = { HttpResult(500, "boom", "UTF-8", 4) },
            eastMoney = { FeedTestSupport.ok(eastMoneyBody) },
        )
        val repo = FeedTestSupport.stockRepository(http, store = store, settings = settings)
        val snapshot = repo.get("custom")

        assertEquals(2, http.calls.size)
        assertTrue(http.calls.last().url.contains("secids=1.600519,116.00700"))
        assertTrue(snapshot.ok)
        assertEquals("eastmoney", snapshot.src)
    }

    @Test
    fun `custom group attaches buy prices and shares and cached reads pick up changes`() = runBlocking {
        val store = FeedTestSupport.MemoryKeyValueStore()
        val settings = FeedSettings(store)
        settings.saveCustomStockCodes(
            listOf("sh600519", "hk00700"),
            mapOf("sh600519" to "贵州茅台", "hk00700" to "腾讯控股"),
            mapOf("sh600519" to "1450.00"),
            mapOf("sh600519" to "100"),
        )
        var now = FeedTestSupport.NOW
        val customBody = FeedTestSupport.readFixture("tencent_custom.txt")
        val cnBody = FeedTestSupport.readFixture("tencent_cn.txt")
        val http = FeedTestSupport.FakeHttp { url, _ ->
            if (url.contains("q=sh600519,hk00700")) FeedTestSupport.ok(customBody) else FeedTestSupport.ok(cnBody)
        }
        val repo = FeedTestSupport.stockRepository(http, store = store, settings = settings, clock = { now })

        val fresh = repo.get("custom")
        assertTrue(fresh.ok)
        assertFalse(fresh.cached)
        assertEquals("1450.00", fresh.items.first { it.code == "sh600519" }.buy)
        assertEquals("100", fresh.items.first { it.code == "sh600519" }.shares)
        assertEquals("20.00", fresh.items.first { it.code == "sh600519" }.change)
        assertEquals("", fresh.items.first { it.code == "hk00700" }.buy)
        assertEquals("", fresh.items.first { it.code == "hk00700" }.shares)
        assertEquals("-2.000", fresh.items.first { it.code == "hk00700" }.change)

        // TTL 内改买入价与股数：读缓存也返回最新持仓，同时保留行情涨跌额。
        settings.saveCustomStockCodes(
            listOf("sh600519", "hk00700"),
            settings.customStockNames(),
            mapOf("sh600519" to "1480.00", "hk00700" to "420.000"),
            mapOf("sh600519" to "200", "hk00700" to "300"),
        )
        now += 10_000L
        val cached = repo.get("custom")
        assertTrue(cached.cached)
        assertEquals("1480.00", cached.items.first { it.code == "sh600519" }.buy)
        assertEquals("200", cached.items.first { it.code == "sh600519" }.shares)
        assertEquals("20.00", cached.items.first { it.code == "sh600519" }.change)
        assertEquals("420.000", cached.items.first { it.code == "hk00700" }.buy)
        assertEquals("300", cached.items.first { it.code == "hk00700" }.shares)
        assertEquals("-2.000", cached.items.first { it.code == "hk00700" }.change)

        // 内置分组不带买入价与股数（即便自选里配置了同一代码）。
        val cn = repo.get("cn")
        assertTrue(cn.ok)
        assertTrue(cn.items.all { it.buy.isEmpty() && it.shares.isEmpty() })
    }

    @Test
    fun `custom watchlist edits invalidate cache key`() = runBlocking {
        val store = FeedTestSupport.MemoryKeyValueStore()
        val settings = FeedSettings(store)
        settings.saveCustomStockCodes(listOf("sh600519"))
        var now = FeedTestSupport.NOW
        var body = FeedTestSupport.readFixture("tencent_custom.txt")
        val http = FeedTestSupport.FakeHttp { url, _ -> FeedTestSupport.ok(body) }
        val repo = FeedTestSupport.stockRepository(http, store = store, settings = settings, clock = { now })

        repo.get("custom")
        assertEquals(1, http.calls.size)

        // 同一份代码列表 10 秒内命中缓存。
        now += 10_000L
        assertTrue(repo.get("custom").cached)
        assertEquals(1, http.calls.size)

        // 改列表：缓存键变化 → 立刻重新请求（哪怕原缓存仍在 TTL 内）。
        settings.saveCustomStockCodes(listOf("sh600519", "hk00700"))
        body = FeedTestSupport.readFixture("tencent_custom.txt")
        val refreshed = repo.get("custom")
        assertEquals(2, http.calls.size)
        assertTrue(http.calls.last().url.contains("q=sh600519,hk00700"))
        assertFalse(refreshed.cached)
    }
}