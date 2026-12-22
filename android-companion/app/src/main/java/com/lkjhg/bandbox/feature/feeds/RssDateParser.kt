package com.lkjhg.bandbox.feature.feeds

import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * RSS / Atom 日期解析：支持 RFC 822 / RFC 1123、ISO 8601 / RFC 3339 及常见日期格式。
 * 无法解析返回 null（调用方标记 timeUnknown=true 并用 firstSeenAtMillis 排序）。
 */
object RssDateParser {

    private val PATTERNS: List<Pair<String, TimeZone?>> = listOf(
        "EEE, dd MMM yyyy HH:mm:ss Z" to null,
        "EEE, d MMM yyyy HH:mm:ss Z" to null,
        "EEE, dd MMM yyyy HH:mm:ss z" to null,
        "EEE, d MMM yyyy HH:mm:ss z" to null,
        "dd MMM yyyy HH:mm:ss Z" to null,
        "d MMM yyyy HH:mm:ss Z" to null,
        "dd MMM yyyy HH:mm:ss z" to null,
        "EEE, dd MMM yyyy HH:mm Z" to null,
        "yyyy-MM-dd'T'HH:mm:ss.SSSXXX" to null,
        "yyyy-MM-dd'T'HH:mm:ssXXX" to null,
        "yyyy-MM-dd'T'HH:mmXXX" to null,
        "yyyy-MM-dd'T'HH:mm:ss.SSSZ" to null,
        "yyyy-MM-dd'T'HH:mm:ssZ" to null,
        "yyyy-MM-dd'T'HH:mm:ss" to TimeZone.getTimeZone("UTC"),
        "yyyy-MM-dd HH:mm:ss Z" to null,
        "yyyy-MM-dd HH:mm:ss" to TimeZone.getTimeZone("Asia/Shanghai"),
        "yyyy-MM-dd HH:mm" to TimeZone.getTimeZone("Asia/Shanghai"),
        "yyyy-MM-dd" to TimeZone.getTimeZone("UTC"),
    )

    private val NAMED_TZ = mapOf(
        "UT" to "+0000",
        "UTC" to "+0000",
        "GMT" to "+0000",
        "Z" to "+0000",
        "EST" to "-0500",
        "EDT" to "-0400",
        "CST" to "+0800",
        "CDT" to "-0500",
        "MST" to "-0700",
        "MDT" to "-0600",
        "PST" to "-0800",
        "PDT" to "-0700",
        "JST" to "+0900",
    )

    fun parse(raw: String?): Long? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null
        val normalized = normalizeIsoAndZone(text)
        for ((pattern, fallbackZone) in PATTERNS) {
            val fmt = SimpleDateFormat(pattern, Locale.US).apply {
                isLenient = false
                if (fallbackZone != null) timeZone = fallbackZone
            }
            val pos = ParsePosition(0)
            val date = try {
                fmt.parse(normalized, pos)
            } catch (_: Exception) {
                null
            }
            if (date != null && pos.index == normalized.length) {
                return date.time
            }
        }
        return null
    }

    private fun normalizeIsoAndZone(raw: String): String {
        var s = raw.replace(Regex("\\s+"), " ").trim()
        // ISO 8601 结尾 'Z' 统一转 +00:00；过长小数秒裁成 3 位毫秒
        s = s.replace(Regex("(\\.\\d{3})\\d+"), "$1")
        if (s.endsWith("Z") && s.contains('T')) {
            s = s.dropLast(1) + "+00:00"
        }
        // RFC 822 末尾常见命名时区（如 GMT / EST / CST）统一转 ±HHMM
        val lastSpace = s.lastIndexOf(' ')
        if (lastSpace > 0) {
            val tail = s.substring(lastSpace + 1).uppercase(Locale.US)
            val offset = NAMED_TZ[tail]
            if (offset != null) {
                s = s.substring(0, lastSpace + 1) + offset
            }
        }
        return s
    }
}
