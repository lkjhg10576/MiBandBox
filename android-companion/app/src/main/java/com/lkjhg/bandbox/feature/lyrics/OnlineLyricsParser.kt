package com.lkjhg.bandbox.feature.lyrics

import com.lkjhg.bandbox.feature.lyrics.LrcParser.LineTiming
import com.lkjhg.bandbox.feature.lyrics.LrcParser.Parsed
import com.lkjhg.bandbox.feature.lyrics.LrcParser.WordTiming

/** Convert YRC / QRC to the same text and absolute millisecond timeline as a local LRC. */
internal object OnlineLyricsParser {
    private val instrumental = setOf("纯音乐，请欣赏", "此歌曲为没有填词的纯音乐，请您欣赏")
    private val row = Regex("""^\[(\d{1,10}),(\d{1,10})](.*)$""")
    private val yrc = Regex("""\((\d{1,10}),(\d{1,10}),\d+\)""")
    private val qrc = Regex("""\((\d{1,10}),(\d{1,10})\)""")
    private val xmlEnd = Regex(""""\s*/>""")
    private val entity = Regex("""&(amp|quot|apos|lt|gt|#\d{1,7}|#x[0-9a-fA-F]{1,6});""")
    private val lrcLead = Regex("""^\[\d{1,3}:\d{1,2}(?:[.:]\d{1,3})?]""")

    private fun unescape(text: String) = entity.replace(text) { match ->
        when (val token = match.groupValues[1]) {
            "amp" -> "&"
            "quot" -> "\""
            "apos" -> "'"
            "lt" -> "<"
            "gt" -> ">"
            else -> {
                val cp = if (token.startsWith("#x")) token.drop(2).toInt(16) else token.drop(1).toInt()
                if (Character.isValidCodePoint(cp)) String(Character.toChars(cp)) else match.value
            }
        }
    }

    fun parse(song: OnlineSong, rich: String, lrc: String = ""): Parsed? {
        val qq = song.source == LyricsSource.QQ
        // QRC can contain literal newlines inside an XML attribute. Do not load external XML entities.
        val text = if (qq) {
            val content = rich.substringAfter("LyricContent=\"")
            unescape(xmlEnd.find(content)?.let { content.take(it.range.first) } ?: content)
        } else rich
        val rows = text.lineSequence().mapNotNull { raw ->
            val match = row.matchEntire(raw.trim()) ?: return@mapNotNull null
            val start = match.groupValues[1].toLong()
            val body = match.groupValues[3]
            val markers = (if (qq) qrc else yrc).findAll(body).toList()
            // NetEase precedes each token with (start,duration,flags), QQ follows it with (start,duration).
            val words = markers.mapIndexed { index, marker ->
                val token = if (qq) {
                    val startIndex = markers.getOrNull(index - 1)?.range?.last?.plus(1) ?: 0
                    val suffix = if (index == markers.lastIndex) body.substring(marker.range.last + 1) else ""
                    body.substring(startIndex, marker.range.first) + suffix
                } else {
                    val endIndex = markers.getOrNull(index + 1)?.range?.first ?: body.length
                    val prefix = if (index == 0) body.take(marker.range.first) else ""
                    prefix + body.substring(marker.range.last + 1, endIndex)
                }
                WordTiming(marker.groupValues[1].toLong(), token, marker.groupValues[2].toLong())
            }.dropWhile { it.text.isBlank() }.dropLastWhile { it.text.isBlank() }.toMutableList()
            val line = if (markers.isEmpty()) body.trim() else {
                if (words.isEmpty()) return@mapNotNull null
                words[0] = words.first().copy(text = words.first().text.trimStart())
                words[words.lastIndex] = words.last().copy(text = words.last().text.trimEnd())
                words.joinToString("") { it.text }
            }
            // The band uses binary search for highlighting. Fall back to the line
            // start for a row with invalid word order rather than reordering text.
            val ordered = words.indices.all { it == 0 || words[it - 1].t <= words[it].t }
            if (line.isBlank()) null else line to LineTiming(start, if (ordered) words else emptyList())
        }.sortedBy { it.second.t }.toList()

        if (rows.isNotEmpty()) {
            if (rows.singleOrNull()?.first in instrumental) return null
            return Parsed(
                ok = true,
                title = song.title,
                lines = rows.map { it.first },
                timing = rows.map { it.second },
                format = if (rows.any { it.second.words.isNotEmpty() }) "enhanced" else "line",
                hasTimestamp = true,
            )
        }
        // Some responses contain JSON credits, XML wrappers or plain status messages.
        // Only pass timestamped lines to the tolerant local parser.
        val timed = lrc.ifBlank { text }.lineSequence()
            .map { it.trim().removePrefix("\uFEFF") }
            .filter { lrcLead.containsMatchIn(it) }.joinToString("\n")
        val parsed = LrcParser.parseLrc(timed, null)
        if (!parsed.ok || parsed.lines.singleOrNull() in instrumental) return null
        val order = parsed.timing.indices.sortedBy { parsed.timing[it].t }
        return parsed.copy(title = song.title, lines = order.map(parsed.lines::get), timing = order.map(parsed.timing::get))
    }
}
