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
    private val creditLine = Regex(
        """^(?:作?词|作?曲|编曲|制作人|混音|母带|和声|吉他|贝斯|鼓|弦乐|录音|监制|出品|统筹|策划|翻译|鸣谢|演唱|Lyrics\s+by|Composed\s+by|Produced\s+by|Arranged\s+by)\s*[:：]""",
        RegexOption.IGNORE_CASE,
    )
    private val letterOrCjk = Regex("""[\p{L}]""")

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

    private fun extractRichBody(raw: String, qq: Boolean): String {
        if (!qq || !raw.contains("LyricContent=\"")) return raw
        val content = raw.substringAfter("LyricContent=\"")
        return unescape(xmlEnd.find(content)?.let { content.take(it.range.first) } ?: content)
    }

    private fun isCreditLine(line: String): Boolean = creditLine.containsMatchIn(line.trim())

    private fun isEmptyOrPlaceholder(line: String): Boolean {
        val t = line.trim()
        return t.isEmpty() || t == "//" || t == "/"
    }

    fun isForeignLyrics(lines: List<String>): Boolean {
        var chinese = 0
        var foreign = 0
        for (raw in lines) {
            val line = raw.trim()
            if (line.isEmpty() || isCreditLine(line) || !letterOrCjk.containsMatchIn(line)) continue
            if (LrcParser.isChinese(line)) chinese++ else foreign++
        }
        val total = chinese + foreign
        return foreign > 0 && foreign * 3 >= total
    }

    internal fun parseTranslationEntries(rawTrans: String, qq: Boolean): List<Pair<Long, String>> {
        if (rawTrans.isBlank()) return emptyList()
        val text = extractRichBody(rawTrans, qq)
        val qrcMatches = text.lineSequence().mapNotNull { raw ->
            val match = row.matchEntire(raw.trim()) ?: return@mapNotNull null
            val start = match.groupValues[1].toLong()
            val cleaned = match.groupValues[3]
                .replace(if (qq) qrc else yrc, "")
                .trim()
            if (isEmptyOrPlaceholder(cleaned)) null else start to cleaned
        }.toList()
        if (qrcMatches.isNotEmpty()) return qrcMatches.sortedBy { it.first }

        val timed = text.lineSequence()
            .map { it.trim().removePrefix("\uFEFF") }
            .filter { lrcLead.containsMatchIn(it) }
            .joinToString("\n")
        if (timed.isBlank()) return emptyList()
        val parsed = LrcParser.parseLrc(timed, null)
        if (!parsed.ok) return emptyList()
        return parsed.lines.indices.mapNotNull { i ->
            val t = parsed.timing[i].t
            val line = parsed.lines[i].trim()
            if (t < 0L || isEmptyOrPlaceholder(line)) null else t to line
        }.sortedBy { it.first }
    }

    fun mergeTranslation(
        orig: Parsed,
        transEntries: List<Pair<Long, String>>,
        toleranceMs: Long = 900L,
    ): Parsed {
        if (!orig.ok || orig.lines.isEmpty() || transEntries.isEmpty()) return orig
        if (orig.lines.size != orig.timing.size) return orig
        if (LrcParser.buildPairs(orig.lines, orig.timing.map { it.t }).isNotEmpty()) return orig

        val outLines = ArrayList<String>(orig.lines.size * 2)
        val outTiming = ArrayList<LineTiming>(orig.lines.size * 2)
        val outPairs = ArrayList<Pair<Int, Int>>(orig.lines.size)

        var ti = 0
        for (i in orig.lines.indices) {
            val line = orig.lines[i]
            val timing = orig.timing[i]
            val mainIdx = outLines.size
            outLines.add(line)
            outTiming.add(timing)

            val ot = timing.t
            if (ot < 0L || isCreditLine(line)) continue

            while (ti < transEntries.size && transEntries[ti].first < ot - toleranceMs) {
                ti++
            }
            if (ti < transEntries.size) {
                val (tt, trText) = transEntries[ti]
                val curDist = kotlin.math.abs(tt - ot)
                if (curDist <= toleranceMs) {
                    var closerToNext = false
                    var k = i + 1
                    while (k < orig.lines.size && isCreditLine(orig.lines[k])) k++
                    if (k < orig.lines.size) {
                        val nextOt = orig.timing[k].t
                        if (nextOt > ot && kotlin.math.abs(tt - nextOt) < curDist) {
                            closerToNext = true
                        }
                    }
                    if (!closerToNext) {
                        if (!trText.equals(line.trim(), ignoreCase = true) && trText !in instrumental) {
                            val subIdx = outLines.size
                            outLines.add(trText)
                            outTiming.add(LineTiming(t = ot, words = emptyList()))
                            outPairs.add(mainIdx to subIdx)
                        }
                        ti++
                    }
                }
            }
        }

        if (outPairs.isEmpty()) return orig
        return orig.copy(
            lines = outLines,
            timing = outTiming,
            pairs = outPairs,
        )
    }

    fun parse(
        song: OnlineSong,
        rich: String,
        lrc: String = "",
        richTrans: String = "",
        lrcTrans: String = "",
    ): Parsed? {
        val qq = song.source == LyricsSource.QQ
        // QRC can contain literal newlines inside an XML attribute. Do not load external XML entities.
        val text = extractRichBody(rich, qq)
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
            val orig = Parsed(
                ok = true,
                title = song.title,
                lines = rows.map { it.first },
                timing = rows.map { it.second },
                format = if (rows.any { it.second.words.isNotEmpty() }) "enhanced" else "line",
                hasTimestamp = true,
            )
            if (!isForeignLyrics(orig.lines)) return orig
            val entries = parseTranslationEntries(richTrans, qq).ifEmpty {
                if (lrcTrans != richTrans) parseTranslationEntries(lrcTrans, qq) else emptyList()
            }
            return mergeTranslation(orig, entries)
        }
        // Some responses contain JSON credits, XML wrappers or plain status messages.
        // Only pass timestamped lines to the tolerant local parser.
        val timed = lrc.ifBlank { text }.lineSequence()
            .map { it.trim().removePrefix("\uFEFF") }
            .filter { lrcLead.containsMatchIn(it) }.joinToString("\n")
        val parsed = LrcParser.parseLrc(timed, null)
        if (!parsed.ok || parsed.lines.singleOrNull() in instrumental) return null
        val order = parsed.timing.indices.sortedBy { parsed.timing[it].t }
        val orig = parsed.copy(title = song.title, lines = order.map(parsed.lines::get), timing = order.map(parsed.timing::get))
        if (!isForeignLyrics(orig.lines)) return orig
        val entries = parseTranslationEntries(lrcTrans.ifBlank { richTrans }, qq)
        return mergeTranslation(orig, entries)
    }
}
