package com.lkjhg.bandbox.feature.holidays

import java.time.DateTimeException
import java.time.LocalDate

/** 仅接受完整的国务院办公厅年度通知。版式或表述变动时，整年交给备用来源。 */
internal object OfficialHolidayNotice {
    private val names = listOf("元旦", "春节", "清明节", "劳动节", "端午节", "中秋节", "国庆节")
    private val tags = Regex("<[^>]+>")
    private val spaces = Regex("""\s+|&nbsp;|&#160;|[　 ]""")
    private val annotation = Regex("（[^（）]{1,40}）")
    private val period = Regex(
        """(\d{1,2})月(\d{1,2})日(?:至(?:(\d{1,2})月)?(\d{1,2})日)?放假(调休)?，共(\d{1,2})天。"""
    )
    private val work = Regex("""(\d{1,2}月\d{1,2}日(?:、\d{1,2}月\d{1,2}日)*)上班。""")

    fun parse(year: Int, html: String): Map<LocalDate, String>? {
        val text = html.replace(tags, "").replace(spaces, "").replace(annotation, "")
        if ("国务院办公厅关于${year}年部分节假日安排的通知" !in text) return null
        var pos = text.indexOf("一、元旦：")
        if (pos < 0) return null
        val days = linkedMapOf<LocalDate, String>()
        try {
            for ((index, name) in names.withIndex()) {
                val heading = "一二三四五六七"[index] + "、$name："
                if (!text.startsWith(heading, pos)) return null
                val rest = period.matchAt(text, pos + heading.length) ?: return null
                val (month, day, endMonth, endDay, adjusted, count) = rest.destructured
                val first = LocalDate.of(year, month.toInt(), day.toInt())
                val last = LocalDate.of(year, endMonth.ifEmpty { month }.toInt(), endDay.ifEmpty { day }.toInt())
                if (count.toInt() !in 1..15 || first.plusDays(count.toLong() - 1) != last) return null
                repeat(count.toInt()) {
                    if (days.put(first.plusDays(it.toLong()), name) != null) return null
                }
                pos = rest.range.last + 1
                if (adjusted.isNotEmpty()) {
                    val shifts = work.matchAt(text, pos) ?: return null
                    for (date in shifts.groupValues[1].split('、')) {
                        val m = date.substringBefore('月').toInt()
                        val d = date.substringAfter('月').removeSuffix("日").toInt()
                        if (days.put(LocalDate.of(year, m, d), name + "补班") != null) return null
                    }
                    pos = shifts.range.last + 1
                }
            }
        } catch (_: DateTimeException) {
            return null
        }
        return days.takeIf { text.startsWith("鼓励", pos) || text.startsWith("节假日期间", pos) }
    }
}
