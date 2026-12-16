package com.lkjhg.bandbox.feature.feeds

import java.text.ParseException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * 信息流时间口径工具。
 *
 * - `fetchedAt` / 界面「拉取时间」一律北京时间（`Asia/Shanghai`）；
 * - `quoteAt` 是行情自带时间，按该市场的本地时区解析与展示（不换算成北京时间）；
 * - 腾讯三种市场的时间串格式不同（A 股 `yyyyMMddHHmmss`、港股 `yyyy/MM/dd HH:mm:ss`、
 *   美股 `yyyy-MM-dd HH:mm:ss`），统一用 [parseTencentQuoteTime] 解析成绝对时间后再比较「最旧」。
 */
object FeedTime {

    val BEIJING: TimeZone = TimeZone.getTimeZone("Asia/Shanghai")
    val NEW_YORK: TimeZone = TimeZone.getTimeZone("America/New_York")
    val HONG_KONG: TimeZone = TimeZone.getTimeZone("Asia/Hong_Kong")

    const val SHORT_PATTERN = "MM-dd HH:mm"
    const val ISO_DATE_PATTERN = "yyyy-MM-dd"

    /** `tz`（CN/HK/US）→ 市场时区；未知回退北京时间。 */
    fun zoneOf(tz: String?): TimeZone = when (tz?.uppercase(Locale.US)) {
        "HK" -> HONG_KONG
        "US" -> NEW_YORK
        else -> BEIJING
    }

    fun formatShortTime(epochMillis: Long, zone: TimeZone = BEIJING): String =
        format(SHORT_PATTERN, epochMillis, zone)

    fun formatIsoDate(epochMillis: Long, zone: TimeZone = BEIJING): String =
        format(ISO_DATE_PATTERN, epochMillis, zone)

    /** 行情时间：`MM-DD HH:mm`（该市场本地时间）。 */
    fun formatQuoteAt(epochMillis: Long, tz: String): String =
        format(SHORT_PATTERN, epochMillis, zoneOf(tz))

    /**
     * 解析腾讯字段 `[30]` 的行情时间串，返回 epoch 毫秒；无法解析返回 null。
     *
     * 支持三种实测格式：
     * - `20261211161427`（A 股，14 位数字）
     * - `2026/12/11 18:31:35`（港股）
     * - `2026-12-11 16:40:01`（美股，推断为美东时间）
     */
    fun parseTencentQuoteTime(raw: String?, tz: String): Long? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null
        val pattern = when {
            DIGITS_14.matches(text) -> "yyyyMMddHHmmss"
            SLASH_TIME.matches(text) -> "yyyy/MM/dd HH:mm:ss"
            DASH_TIME.matches(text) -> "yyyy-MM-dd HH:mm:ss"
            else -> return null
        }
        return parse(pattern, text, zoneOf(tz))
    }

    /** 东财 `f124` Unix 秒 → epoch 毫秒。 */
    fun fromUnixSeconds(seconds: Long?): Long? = seconds?.takeIf { it > 0L }?.times(1000L)

    private fun format(pattern: String, epochMillis: Long, zone: TimeZone): String {
        val format = SimpleDateFormat(pattern, Locale.US)
        format.timeZone = zone
        return format.format(Date(epochMillis))
    }

    private fun parse(pattern: String, text: String, zone: TimeZone): Long? {
        val format = SimpleDateFormat(pattern, Locale.US)
        format.timeZone = zone
        format.isLenient = false
        return try {
            format.parse(text)?.time
        } catch (_: ParseException) {
            null
        }
    }

    private val DIGITS_14 = Regex("\\d{14}")
    private val SLASH_TIME = Regex("\\d{4}/\\d{2}/\\d{2} \\d{2}:\\d{2}:\\d{2}")
    private val DASH_TIME = Regex("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}")
}