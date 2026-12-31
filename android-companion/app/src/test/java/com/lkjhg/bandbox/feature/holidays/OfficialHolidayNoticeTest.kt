package com.lkjhg.bandbox.feature.holidays

import com.lkjhg.bandbox.core.net.JsonCache
import com.lkjhg.bandbox.feature.feeds.FeedTestSupport.FakeHttp
import com.lkjhg.bandbox.feature.feeds.FeedTestSupport.MemoryKeyValueStore
import com.lkjhg.bandbox.feature.feeds.FeedTestSupport.ok
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.YearMonth

class OfficialHolidayNoticeTest {
    // 按 2027 年通知重建最小结构，模拟跨标签标题、日期注释、单天休假及跨月调休。
    private val notice = """
        <p>国务院办公厅关于2027年</p><p>部分节假日安排的通知</p>
        一、元旦：1月1日至3日放假，共3天。
        二、春节：2月5日（农历除夕、周五）至13日放假调休，共9天。
        1月31日（周日）、2月14日（周日）上班。
        三、清明节：4月3日至5日放假，共3天。
        四、劳动节：5月1日至5日放假调休，共5天。5月8日上班。
        五、端午节：6月9日放假，共1天。
        六、中秋节：9月15日放假，共1天。
        <strong>七、国庆节：</strong>10月1日至7日放假调休，共7天。9月26日、10月9日上班。
        节假日期间
    """.trimIndent()

    @Test
    fun `whole notice distinguishes one day holidays and workdays in another month`() {
        val days = requireNotNull(OfficialHolidayNotice.parse(2027, notice))
        assertEquals(34, days.size)
        assertEquals(5, days.values.count { it.endsWith("补班") })
        assertFalse(LocalDate.of(2027, 1, 4) in days)
        assertEquals("春节补班", days[LocalDate.of(2027, 1, 31)])
        assertEquals("端午节", days[LocalDate.of(2027, 6, 9)])
        assertEquals("国庆节补班", days[LocalDate.of(2027, 9, 26)])
    }

    @Test
    fun `rejects wrong year missing workdays mismatched totals invalid dates and overlaps`() {
        assertNull(OfficialHolidayNotice.parse(2026, notice))
        for (broken in listOf(
            notice.substringBefore("9月26日"), notice.replace("5月8日上班。", ""),
            notice.replace("共9天", "共8天"), notice.replace("2月14日", "2月30日"),
            notice.replace("5月8日", "5月3日"), notice.replace("六、中秋节", "六、未知节"),
        )) assertNull(OfficialHolidayNotice.parse(2027, broken))
    }

    @Test
    fun `prefer government and its verified cache after a temporary error`() = runBlocking {
        var fail = false
        val http = FakeHttp { _, _ -> if (fail) ok("", 503) else ok(notice) }
        val repo = HolidayRepository(http, JsonCache(MemoryKeyValueStore()))
        val center = YearMonth.of(2027, 2)
        val months = repo.load(center)
        assertEquals(3, months.size)
        assertEquals(HolidayDay(31, "春节", true), months.getValue(center.minusMonths(1)).last())
        fail = true
        assertEquals(months, repo.load(center))
        assertEquals(2, http.calls.size)
        assertTrue(http.calls.all { it.url.startsWith("https://www.gov.cn/") })
    }
}
