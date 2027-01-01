package com.lkjhg.bandbox.feature.holidays

import com.google.gson.JsonParser
import com.lkjhg.bandbox.core.net.JsonCache
import com.lkjhg.bandbox.core.net.NetworkProbe
import com.lkjhg.bandbox.feature.feeds.FeedTestSupport.FakeHttp
import com.lkjhg.bandbox.feature.feeds.FeedTestSupport.MemoryKeyValueStore
import com.lkjhg.bandbox.feature.feeds.FeedTestSupport.ok
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.time.YearMonth

class HolidayRepositoryTest {
    private val jan = YearMonth.of(2027, 1)
    private val cache = JsonCache(MemoryKeyValueStore())

    // 按已核实的日期生成年度接口响应，不依赖网络。
    private fun api(year: Int): String {
        val rows = mutableListOf<String>()
        fun add(month: Int, name: String, vararg dates: Int) {
            for (day in dates) {
                val date = YearMonth.of(year, month).atDay(kotlin.math.abs(day))
                val type = if (day > 0) "holiday" else "workday"
                val label = if (day > 0) name else name + "调休"
                rows += """{"date":"$date","type":"$type","name":"$label"}"""
            }
        }
        add(1, "元旦", 1, 2, 3)
        add(4, "清明节", 3, 4, 5)
        add(5, "劳动节", 1, 2, 3, 4, 5, -8)
        add(6, "端午节", 9)
        add(9, "中秋节", 15)
        add(10, "国庆节", 1, 2, 3, 4, 5, 6, 7, -9)
        add(9, "国庆节", -26)
        add(2, "春节", 5, 6, 7, 8, 9, 10, 11, 12, 13, -14)
        add(1, "春节", -31)
        return """{"code":0,"msg":"success","data":[${rows.joinToString()}]}"""
    }

    @Test
    fun `fallback uses one annual query per year and resync refreshes online`() = runBlocking {
        val http = FakeHttp { url, _ ->
            when {
                url.contains("www.gov.cn") -> ok("<html>暂时不可用</html>")
                url.endsWith("/2027") -> ok(api(2027))
                else -> throw IOException("unavailable")
            }
        }
        val repo = HolidayRepository(http, cache)
        val data = repo.load(jan)
        assertEquals(listOf(jan, jan.plusMonths(1)), data.keys.toList())
        assertEquals(listOf(1, 2, 3, 31), data.getValue(jan).map { it.day })
        assertEquals(HolidayDay(31, "春节", true), data.getValue(jan).last())
        assertEquals(10, data.getValue(jan.plusMonths(1)).size)
        assertEquals(2, http.urlsMatching("www.gov.cn").size)
        assertEquals(2, http.urlsMatching("api.apisbo.com/holidays/year/").size)
        val wire = JsonParser.parseString(HolidaySync.encodeSync("check", data)).asJsonObject
        assertEquals("""[[1,"元旦"],[2,"元旦"],[3,"元旦"],[-31,"春节"]]""",
            wire.getAsJsonObject("months")["2027-01"].toString())
        assertEquals(data, repo.load(jan))
        assertEquals(2, http.urlsMatching("/year/2027").size)
    }

    @Test
    fun `offline cold start omits unknown months and warm cache preserves real empty months`() = runBlocking {
        val http = FakeHttp { url, _ -> if (url.contains("gov.cn")) ok("", 503) else ok(api(2027)) }
        val offline = HolidayRepository(http, cache, NetworkProbe { false })
        val center = YearMonth.of(2027, 3)
        assertTrue(offline.load(center).isEmpty())
        assertTrue(http.calls.isEmpty())
        val loaded = HolidayRepository(http, cache).load(center)
        assertEquals(3, loaded.size)
        assertTrue(loaded.getValue(center).isEmpty())
        assertEquals(loaded, offline.load(center))
        assertEquals(2, http.calls.size)
    }

    @Test
    fun `invalid annual responses never replace good data or clear unknown months`() = runBlocking {
        val source = api(2027)
        var body = source
        val http = FakeHttp { url, _ -> if (url.contains("gov.cn")) ok("", 500) else ok(body) }
        val center = YearMonth.of(2027, 9)
        val repo = HolidayRepository(http, cache)
        val original = repo.load(center)
        assertEquals(HolidayDay(26, "国庆节", true), original.getValue(center).last())
        for (broken in listOf(
            "{}", """{"code":0,"data":[]}""", source.replace("\"code\":0", "\"code\":401"),
            source.replace("2027-01-31", "2027-02-30"), source.replace("workday", "weekend"),
            source.replace("2027-02-14", "2027-02-13"), source.replace("2027-05-08", "2026-05-08"),
            source.replace("清明节", "未知"),
        )) {
            body = broken
            assertTrue(HolidayRepository(http, JsonCache(MemoryKeyValueStore())).load(center).isEmpty())
            assertEquals(original, repo.load(center))
        }
    }
}
