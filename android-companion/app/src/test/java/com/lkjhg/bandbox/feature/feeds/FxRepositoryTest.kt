package com.lkjhg.bandbox.feature.feeds

import com.lkjhg.bandbox.core.net.HttpResult
import com.lkjhg.bandbox.core.net.NetworkProbe
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [FxRepository] 纯 JVM 单测：Frankfurter v2 数组解析 / 422 重试 / inv·u /
 * ECB 与 ER-API 降级 / 缓存与 force 冷却 / 币种表过滤。
 */
class FxRepositoryTest {

    private val ratesBody = FeedTestSupport.readFixture("frankfurter_rates.json")
    private val ecbBody = FeedTestSupport.readFixture("frankfurter_ecb_rates.json")
    private val currenciesBody = FeedTestSupport.readFixture("frankfurter_currencies.json")
    private val emptyBody = FeedTestSupport.readFixture("frankfurter_empty.json")
    private val erApiBody = FeedTestSupport.readFixture("er_api_rates.json")

    private class FxCounters {
        var rates = 0
        var ecb = 0
        var currencies = 0
        var erApi = 0
    }

    private fun handler(
        counters: FxCounters = FxCounters(),
        rates: () -> HttpResult = { FeedTestSupport.ok(ratesBody) },
        ecb: () -> HttpResult = { FeedTestSupport.ok(ecbBody) },
        currencies: () -> HttpResult = { FeedTestSupport.ok(currenciesBody) },
        erApi: () -> HttpResult = { FeedTestSupport.ok(erApiBody) },
    ): FeedTestSupport.FakeHttp = FeedTestSupport.FakeHttp { url, _ ->
        when {
            url.contains("/currencies") -> {
                counters.currencies++
                currencies()
            }
            url.contains("providers=ecb") -> {
                counters.ecb++
                ecb()
            }
            url.contains("api.frankfurter.dev") -> {
                counters.rates++
                rates()
            }
            url.contains("open.er-api.com") -> {
                counters.erApi++
                erApi()
            }
            else -> error("unexpected url $url")
        }
    }

    @Test
    fun `frankfurter array parses in configured order with inv and units`() = runBlocking {
        var now = FeedTestSupport.NOW
        val counters = FxCounters()
        val http = handler(counters)
        val repo = FeedTestSupport.fxRepository(http, clock = { now })
        val snapshot = repo.get("CNY")

        assertTrue(snapshot.ok)
        assertFalse(snapshot.cached)
        assertEquals("CNY", snapshot.base)
        assertEquals("frankfurter", snapshot.src)
        assertEquals("2026-12-13", snapshot.date)
        assertEquals(FeedTime.formatShortTime(now, FeedTime.BEIJING), snapshot.fetchedAt)
        assertEquals(10, snapshot.items.size)
        assertEquals(1, counters.currencies)
        assertEquals(1, counters.rates)

        // 按用户配置顺序（USD,EUR,HKD,JPY,GBP,KRW,AUD,CAD,SGD,TWD），不是上游字母序。
        assertEquals("USD", snapshot.items.first().code)
        val usd = snapshot.items.first { it.code == "USD" }
        assertEquals("美元", usd.name)
        assertEquals("0.14982", usd.rate)
        assertEquals("6.6747", usd.inv)
        assertEquals(1, usd.u)

        val jpy = snapshot.items.first { it.code == "JPY" }
        assertEquals("日元", jpy.name)
        assertEquals("0.041370", jpy.inv)
        assertEquals(100, jpy.u)

        val krw = snapshot.items.first { it.code == "KRW" }
        assertEquals("韩元", krw.name)
        assertEquals("0.005039", krw.inv)
        assertEquals(1000, krw.u)

        val hkd = snapshot.items.first { it.code == "HKD" }
        assertEquals("0.851644", hkd.inv)
        assertEquals(100, hkd.u)

        // 显示值：0.041370 × 100 = 4.1370；0.005039 × 1000 = 5.0390。
        assertEquals("4.1370", FeedProtocol.formatFxValue(jpy.inv, jpy.u))
        assertEquals("5.0390", FeedProtocol.formatFxValue(krw.inv, krw.u))
        assertEquals("6.6747", FeedProtocol.formatFxValue(usd.inv, usd.u))
    }

    @Test
    fun `cache TTL 6h and currencies TTL 24h are independent`() = runBlocking {
        var now = FeedTestSupport.NOW
        val counters = FxCounters()
        val repo = FeedTestSupport.fxRepository(handler(counters), clock = { now })
        val first = repo.get("CNY")
        assertTrue(first.ok)

        now += 60 * 60 * 1000L
        val cached = repo.get("CNY")
        assertTrue(cached.cached)
        assertEquals(first.fetchedAt, cached.fetchedAt)
        assertEquals(1, counters.rates)

        now += 6 * 60 * 60 * 1000L // 累计 7 小时：rates 缓存过期，币种表仍新鲜
        val refreshed = repo.get("CNY")
        assertFalse(refreshed.cached)
        assertEquals(2, counters.rates)
        assertEquals(1, counters.currencies)
    }

    @Test
    fun `force request cools down for 30 minutes`() = runBlocking {
        var now = FeedTestSupport.NOW
        val counters = FxCounters()
        val repo = FeedTestSupport.fxRepository(handler(counters), clock = { now })

        assertFalse(repo.get("CNY", force = true).cached)
        now += 10 * 60 * 1000L
        assertTrue(repo.get("CNY", force = true).cached)
        assertEquals(1, counters.rates)

        now += 21 * 60 * 1000L
        assertFalse(repo.get("CNY", force = true).cached)
        assertEquals(2, counters.rates)
    }

    @Test
    fun `422 refreshes currency table and retries once`() = runBlocking {
        val counters = FxCounters()
        var ratesCalls = 0
        val http = handler(
            counters = counters,
            rates = {
                ratesCalls++
                if (ratesCalls == 1) {
                    HttpResult(422, "{\"status\":422,\"message\":\"invalid currency: ABC\"}", "UTF-8", 40)
                } else {
                    FeedTestSupport.ok(ratesBody)
                }
            },
        )
        val repo = FeedTestSupport.fxRepository(http)
        val snapshot = repo.get("CNY")

        assertTrue(snapshot.ok)
        assertEquals("frankfurter", snapshot.src)
        assertEquals(2, counters.rates)
        assertEquals(2, counters.currencies)
    }

    @Test
    fun `empty mixed response degrades to ecb and reports actual src`() = runBlocking {
        val counters = FxCounters()
        val http = handler(
            counters = counters,
            rates = { FeedTestSupport.ok(emptyBody) },
        )
        val repo = FeedTestSupport.fxRepository(http)
        val snapshot = repo.get("CNY")

        assertTrue(snapshot.ok)
        assertEquals("frankfurter-ecb", snapshot.src)
        assertEquals("2026-12-11", snapshot.date)
        assertEquals(9, snapshot.items.size)
        assertTrue(snapshot.items.none { it.code == "TWD" })
        assertEquals(1, counters.ecb)
    }

    @Test
    fun `er-api stays disabled by default and can be enabled explicitly`() = runBlocking {
        val disabledCounters = FxCounters()
        val disabled = FeedTestSupport.fxRepository(
            handler(
                counters = disabledCounters,
                rates = { FeedTestSupport.ok(emptyBody) },
                ecb = { FeedTestSupport.ok(emptyBody) },
            ),
        )
        val disabledSnapshot = disabled.get("CNY")
        assertFalse(disabledSnapshot.ok)
        assertEquals(FeedProtocol.REASONS.SOURCE_ERROR, disabledSnapshot.reason)
        assertEquals(0, disabledCounters.erApi)

        val enabledCounters = FxCounters()
        val enabled = FeedTestSupport.fxRepository(
            handler(
                counters = enabledCounters,
                rates = { FeedTestSupport.ok(emptyBody) },
                ecb = { FeedTestSupport.ok(emptyBody) },
            ),
            erApiEnabled = true,
        )
        val snapshot = enabled.get("CNY")
        assertTrue(snapshot.ok)
        assertEquals("er-api", snapshot.src)
        assertEquals("2026-12-13", snapshot.date)
        assertEquals(1, enabledCounters.erApi)
        assertTrue(snapshot.items.any { it.code == "USD" })
        assertTrue(snapshot.items.any { it.code == "TWD" })
    }

    @Test
    fun `network offline returns phone-offline without HTTP`() = runBlocking {
        val counters = FxCounters()
        val repo = FeedTestSupport.fxRepository(
            handler(counters),
            network = NetworkProbe { false },
        )
        val snapshot = repo.get("CNY")
        assertFalse(snapshot.ok)
        assertEquals(FeedProtocol.REASONS.PHONE_OFFLINE, snapshot.reason)
        assertEquals(0, counters.rates)
        assertEquals(0, counters.currencies)
    }

    @Test
    fun `unsupported currencies are filtered before requesting rates`() = runBlocking {
        val store = FeedTestSupport.MemoryKeyValueStore()
        val settings = FeedSettings(store)
        settings.saveFxQuotes(FeedSettings.DEFAULT_FX_QUOTES + listOf("ABC"))
        val http = handler()
        val repo = FeedTestSupport.fxRepository(http, store = store, settings = settings)
        val snapshot = repo.get("CNY")

        assertTrue(snapshot.ok)
        val ratesUrl = http.urlsMatching("/rates").first()
        assertFalse(ratesUrl.contains("ABC"))
        assertTrue(ratesUrl.contains("USD"))
    }

    @Test
    fun `base currency is excluded from quotes and request`() = runBlocking {
        val http = handler()
        val repo = FeedTestSupport.fxRepository(http)
        val snapshot = repo.get("USD")

        assertTrue(snapshot.ok)
        assertEquals("USD", snapshot.base)
        assertTrue(snapshot.items.none { it.code == "USD" })
        val ratesUrl = http.urlsMatching("/rates").first()
        assertTrue(ratesUrl.contains("base=USD"))
        assertFalse(ratesUrl.contains("quotes=USD"))
    }

    @Test
    fun `inv rounding and unknown names`() {
        val repo = FeedTestSupport.fxRepository(handler())
        assertEquals("6.6747", repo.computeInv("0.14982"))
        assertEquals("0.041370", repo.computeInv("24.172"))
        assertEquals("0.005039", repo.computeInv("198.44"))
        assertEquals("0.851644", repo.computeInv("1.1742"))
        assertEquals(null, repo.computeInv("0"))
        assertEquals(null, repo.computeInv("-1"))

        assertEquals("美元", FxNames.of("USD"))
        assertEquals("新台币", FxNames.of("TWD"))
        assertEquals("ABC", FxNames.of("ABC"))
        assertNotEquals("ABC", FxNames.of("usd"))
    }
}