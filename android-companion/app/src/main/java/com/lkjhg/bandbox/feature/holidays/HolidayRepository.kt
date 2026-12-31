package com.lkjhg.bandbox.feature.holidays

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.lkjhg.bandbox.core.net.HttpFetcher
import com.lkjhg.bandbox.core.net.JsonCache
import com.lkjhg.bandbox.core.net.NetworkProbe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.time.LocalDate
import java.time.YearMonth

data class HolidayDay(val day: Int, val name: String, val work: Boolean)

/** 全国放假调休安排。只向公网请求年份或公开通知，不发送手环或用户信息。 */
class HolidayRepository(
    private val http: HttpFetcher,
    private val cache: JsonCache,
    private val network: NetworkProbe = NetworkProbe.ALWAYS,
) {
    /** 缺失的月份表示来源不可用，不能当作该月没有节假日。 */
    suspend fun load(center: YearMonth): Map<YearMonth, List<HolidayDay>> = coroutineScope {
        val months = listOf(center.minusMonths(1), center, center.plusMonths(1))
        val online = network.isOnline()
        val years = months.map { it.year }.distinct().map { year ->
            async { year to calendar(year, online) }
        }.awaitAll().toMap()

        buildMap {
            for (month in months) {
                val days = years[month.year] ?: continue
                put(month, days.entries.filter { YearMonth.from(it.key) == month }
                    .sortedBy { it.key }
                    .map { (date, label) ->
                        HolidayDay(date.dayOfMonth, label.removeSuffix("补班"), label.endsWith("补班"))
                    })
            }
        }
    }

    // 按年复用已校验的结果。每次在线连接都重新请求官文，第三方数据不覆盖官方缓存。
    private suspend fun calendar(year: Int, online: Boolean): Map<LocalDate, String>? {
        val official = when (year) {
            2026 -> "202511/content_7047091.htm"
            2027 -> "202611/content_7085102.htm"
            else -> null
        }
        val key = "holiday.v1.$year"
        if (official != null) {
            val url = "https://www.gov.cn/zhengce/zhengceku/$official"
            val days = if (online) fetch(url) { OfficialHolidayNotice.parse(year, it) } else null
            if (days != null) return remember("$key.gov", days)
            cached("$key.gov", year)?.let { return it }
        }
        if (online) {
            val days = fetch("https://api.apisbo.com/holidays/year/$year") { parseApi(year, it) }
            if (days != null) return remember(key, days)
        }
        return cached(key, year)
    }

    private suspend fun fetch(
        url: String,
        parse: (String) -> Map<LocalDate, String>?,
    ): Map<LocalDate, String>? = try {
        val response = http.getRaw(url, requirePublicHttps = true, maxRedirects = 0)
        if (response.status == 200 && response.bytes <= 256 * 1024) parse(response.body) else null
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (_: Exception) {
        null
    }

    private fun remember(key: String, days: Map<LocalDate, String>): Map<LocalDate, String> {
        val json = JsonObject()
        days.forEach { (date, label) -> json.addProperty(date.toString(), label) }
        val value = json.toString()
        if (cache.read(key)?.json != value) cache.write(key, value)
        return days
    }

    private fun cached(key: String, year: Int): Map<LocalDate, String>? {
        val json = cache.read(key)?.json ?: return null
        return runCatching {
            val entries = JsonParser.parseString(json).asJsonObject.entrySet()
            entries.associate { LocalDate.parse(it.key) to it.value.asString }.takeIf { complete(year, it) }
        }.getOrNull()
    }

    // APIsBO /year 的 workday 是调休上班，普通周末、普通工作日都不在年度表中。
    private fun parseApi(year: Int, body: String): Map<LocalDate, String>? {
        val obj = JsonParser.parseString(body).asJsonObject
        if (obj.get("code")?.toString() != "0") return null
        val rows = obj.getAsJsonArray("data") ?: return null
        if (rows.size() !in 20..80) return null
        val days = linkedMapOf<LocalDate, String>()
        for (row in rows) {
            val item = row.asJsonObject
            val date = LocalDate.parse(item.get("date").asString)
            val name = item.get("name").asString.trim().removeSuffix("调休").removeSuffix("补班")
            if (name.isEmpty() || date in days) return null
            days[date] = when (item.get("type").asString) {
                "holiday" -> name
                "workday" -> name + "补班"
                else -> return null
            }
        }
        return days.takeIf { complete(year, it) }
    }

    // 防止未公布、跨年错表或仅返回个别节日的响应清掉手环上其它月份的标记。
    private fun complete(year: Int, days: Map<LocalDate, String>): Boolean {
        if (days.size !in 20..80 || days.any { (day, label) ->
                day.year != year || !LABEL.matches(label.removeSuffix("补班"))
            }) return false
        val rest = days.filterValues { !it.endsWith("补班") }
        return rest.containsKey(LocalDate.of(year, 1, 1)) &&
            rest.containsKey(LocalDate.of(year, 10, 1)) &&
            FESTIVALS.all { festival -> rest.values.any { it.contains(festival) } }
    }

    private companion object {
        val LABEL = Regex("[一-龥、]{1,10}")
        val FESTIVALS = listOf("元旦", "春节", "清明", "劳动", "端午", "中秋", "国庆")
    }
}
