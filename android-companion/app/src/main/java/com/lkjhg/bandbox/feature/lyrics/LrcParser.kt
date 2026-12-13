package com.lkjhg.bandbox.feature.lyrics

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/**
 * LRC 歌词解析：纯函数、无平台依赖，可在 JVM 下直接单测。
 *
 * 对齐真源 `plugin/bandbox-helper/src/lrc.js` 与契约 PROTOCOL_CONTRACT.md B.5：
 * - 编码：UTF-8 BOM → 严格 UTF-8 → GBK / GB18030 → 非严格 UTF-8 兜底
 * - 标题：`[ti:]` 优先（取第一个非空），其次文件名去扩展名
 * - 时间轴：行首连续 `[mm:ss.xx]` 是行时间；行内 `[..]`（逐字）与 `<..>`（增强逐字）剥离
 */
object LrcParser {

    /** 元数据标签（整行形如 `[ti:xxx]`），解析后丢弃。 */
    private val META_RE = Regex(
        "^\\[(ti|ar|al|by|offset|length|re|ve|au|by|tool|encoding):(.*)\\]$",
        RegexOption.IGNORE_CASE,
    )

    /** 时间标签本体：`[mm:ss.xx]` / `[mm:ss.xxx]` / `[mm:ss]`。 */
    private const val TIME_TAG_SRC = "\\[\\d{1,3}:\\d{1,2}(?:[.:]\\d{1,3})?\\]"

    /** 行首连续的行时间标签（允许多个标签之间有空白）。 */
    private val LEAD_TIME_RE = Regex("^(?:$TIME_TAG_SRC[ \\t]*)+")

    /** 行内时间标签：常规逐字歌词的 `[mm:ss.xx]`。 */
    private val INLINE_TIME_RE = Regex(TIME_TAG_SRC)

    /** 增强 LRC 的逐字标签 `<mm:ss.xx>`。 */
    private val WORD_RE = Regex("<\\d{1,3}:\\d{1,2}(?:[.:]\\d{1,3})?>")

    /** 任意行内时间标签（`[time]` 或 `<time>`）。 */
    private val ANY_INLINE_RE = Regex("$TIME_TAG_SRC|<\\d{1,3}:\\d{1,2}(?:[.:]\\d{1,3})?>")

    /** 单个时间标签解析（`[mm:ss.xx]` / `<mm:ss.xx>`）。 */
    private val TIME_TAG_PARSE_RE = Regex("^[\\[<](\\d{1,3}):(\\d{1,2})(?:[.:](\\d{1,3}))?[\\]>]$")

    /** 相邻双语行的最大时间差（毫秒）。 */
    private const val PAIR_TOLERANCE_MS = 300L

    /** 歌词格式的判定优先级：增强逐字 > 逐字 > 逐行 > 纯文本。 */
    private val FORMAT_RANK = mapOf("plain" to 0, "line" to 1, "word" to 2, "enhanced" to 3)

    /** 编码探测结果。 */
    data class DecodedText(val text: String, val encoding: String)

    /** 逐词时间切片。 */
    data class WordTiming(val t: Long, val text: String, val durationMs: Long? = null)

    /** 单行时间信息（`t < 0` 表示无时间戳）。 */
    data class LineTiming(val t: Long, val words: List<WordTiming> = emptyList())

    /** 解析结果。 */
    data class Parsed(
        val ok: Boolean,
        val title: String = "",
        val lines: List<String> = emptyList(),
        val hasTimestamp: Boolean = false,
        val format: String = "plain",
        val encoding: String = "UTF-8",
        val reason: String? = null,
        val timing: List<LineTiming> = emptyList(),
        val pairs: List<Pair<Int, Int>>? = null,
    )

    // ---------------------------------------------------------------------
    // 编码
    // ---------------------------------------------------------------------

    private fun decodeStrict(bytes: ByteArray, charset: Charset): String? {
        val decoder = charset.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            decoder.decode(ByteBuffer.wrap(bytes)).toString()
        } catch (e: CharacterCodingException) {
            null
        }
    }

    /**
     * 解码字节为文本：优先严格 UTF-8，失败再试 GBK / GB18030，最后非严格 UTF-8 兜底。
     * 返回的 [DecodedText.encoding] 供 UI 展示（`UTF-8` / `GB18030`）。
     */
    fun decodeText(bytes: ByteArray?): DecodedText {
        if (bytes == null || bytes.isEmpty()) return DecodedText("", "UTF-8")

        // 去掉 BOM（与 lrc.js 一致：UTF-8 BOM 或 UTF-16 LE BOM）
        val body = when {
            bytes.size >= 3 &&
                bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte() ->
                bytes.copyOfRange(3, bytes.size)
            bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() ->
                bytes.copyOfRange(2, bytes.size)
            else -> bytes
        }

        decodeStrict(body, Charsets.UTF_8)?.let { return DecodedText(it, "UTF-8") }
        decodeStrict(body, Charset.forName("GBK"))?.let { return DecodedText(it, "GB18030") }
        decodeStrict(body, Charset.forName("GB18030"))?.let { return DecodedText(it, "GB18030") }

        // 最后兜底：非严格 UTF-8（非法序列替换为 U+FFFD）
        return DecodedText(String(body, Charsets.UTF_8), "UTF-8")
    }

    // ---------------------------------------------------------------------
    // 标题
    // ---------------------------------------------------------------------

    /** 从文件名猜测标题（去掉扩展名）。 */
    fun titleFromFileName(fileName: String?): String {
        if (fileName.isNullOrEmpty()) return ""
        val dot = fileName.lastIndexOf('.')
        val name = if (dot > 0) fileName.substring(0, dot) else fileName
        return name.trim()
    }

    /** 安卓文件选择器有时只返回 content URI 片段，用它推出来的歌名会是 `audio%3A...` 之类。 */
    fun isUriLikeName(name: String?): Boolean {
        val text = name ?: return false
        return text.contains("%3A") ||
            text.contains("%2F") ||
            text.startsWith("content:") ||
            text.startsWith("document%3A") ||
            text.startsWith("primary%3A")
    }

    /**
     * 选择歌名（对齐插件端 `pickTitle`）：优先 `[ti:]`，其次正常文件名；
     * 文件名像 URI 时取正文第一行前 30 字，空则「未命名」。
     */
    fun pickTitle(parsed: Parsed, fileName: String?): String {
        val fromName = titleFromFileName(fileName)
        if (parsed.title.isNotEmpty() && parsed.title != fromName) return parsed.title
        if (isUriLikeName(fileName)) {
            val first = parsed.lines.firstOrNull() ?: ""
            return if (first.isNotEmpty()) first.take(30) else "未命名"
        }
        return parsed.title.ifEmpty { fromName.ifEmpty { "未命名" } }
    }

    // ---------------------------------------------------------------------
    // 解析
    // ---------------------------------------------------------------------

    /** 与 JS `split(/\r\n|\r|\n/)` 语义一致：保留尾随空串。 */
    private fun splitNewlines(src: String): List<String> {
        val out = ArrayList<String>()
        var start = 0
        var i = 0
        while (i < src.length) {
            val c = src[i]
            if (c == '\r' || c == '\n') {
                out.add(src.substring(start, i))
                if (c == '\r' && i + 1 < src.length && src[i + 1] == '\n') i++
                i++
                start = i
            } else {
                i++
            }
        }
        out.add(src.substring(start))
        return out
    }

    /** 解析 LRC 文本（不改变传入字符串的语义，换行按 `\r\n|\r|\n` 切分）。 */
    fun parseLrc(text: String?, fileName: String?): Parsed {
        val src = text ?: ""
        val rawLines = splitNewlines(src)

        val lines = ArrayList<String>()
        val timing = ArrayList<LineTiming>()
        var title = ""
        var hasTimestamp = false
        var format = "plain"

        for (rawLine in rawLines) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue

            val meta = META_RE.find(line)
            if (meta != null) {
                val key = meta.groupValues[1].lowercase()
                val value = meta.groupValues[2].trim()
                if (key == "ti" && value.isNotEmpty() && title.isEmpty()) title = value
                continue
            }

            val lead = LEAD_TIME_RE.find(line)
            val stamps: List<String> =
                if (lead != null) INLINE_TIME_RE.findAll(lead.value).map { it.value }.toList()
                else emptyList()
            val rest = if (lead != null) line.substring(lead.value.length) else line

            val inlineTimes = INLINE_TIME_RE.findAll(rest).count()
            val inlineWords = WORD_RE.findAll(rest).count()
            val content = rest.replace(INLINE_TIME_RE, "").replace(WORD_RE, "").trim()
            if (content.isEmpty()) continue

            val lineFormat = when {
                inlineWords > 0 -> "enhanced"
                inlineTimes > 0 -> "word"
                stamps.isNotEmpty() -> "line"
                else -> "plain"
            }
            if ((FORMAT_RANK[lineFormat] ?: 0) > (FORMAT_RANK[format] ?: 0)) format = lineFormat

            if (stamps.isNotEmpty() || inlineTimes > 0 || inlineWords > 0) hasTimestamp = true

            // 行首有多个标签、行内又有逐字标签时，后续标签更可能是首个词的起点，
            // 不要把整行重复多次。
            val repeat = if (stamps.size > 1 && (inlineTimes > 0 || inlineWords > 0)) {
                1
            } else {
                maxOf(1, stamps.size)
            }
            val stampMs = stamps.map { parseTimeTagMs(it) }
            val hasInline = inlineTimes > 0 || inlineWords > 0
            val defaultWordStart = stampMs.lastOrNull() ?: -1L
            val words = if (hasInline) extractInlineWords(rest, defaultWordStart) else emptyList()

            for (r in 0 until repeat) {
                lines.add(content)
                val lineT = when {
                    stampMs.isNotEmpty() -> stampMs[minOf(r, stampMs.lastIndex)]
                    words.isNotEmpty() -> words[0].t
                    else -> -1L
                }
                timing.add(LineTiming(t = lineT, words = words))
            }
        }

        if (title.isEmpty()) title = titleFromFileName(fileName)

        return if (lines.isEmpty()) {
            Parsed(
                ok = false,
                title = title,
                lines = emptyList(),
                hasTimestamp = hasTimestamp,
                format = format,
                encoding = "UTF-8",
                reason = "该文件没有可用的歌词行",
                timing = emptyList(),
            )
        } else {
            Parsed(
                ok = true,
                title = title,
                lines = lines,
                hasTimestamp = hasTimestamp,
                format = format,
                encoding = "UTF-8",
                timing = timing,
            )
        }
    }

    /** 解析单个时间标签为毫秒；非法返回 `-1L`。 */
    fun parseTimeTagMs(tag: String?): Long {
        if (tag == null) return -1L
        val m = TIME_TAG_PARSE_RE.find(tag) ?: return -1L
        val min = m.groupValues[1].toLongOrNull() ?: return -1L
        val sec = m.groupValues[2].toLongOrNull() ?: return -1L
        val frac = m.groupValues[3]
        val ms = when (frac.length) {
            1 -> (frac.toLongOrNull() ?: 0L) * 100L
            2 -> (frac.toLongOrNull() ?: 0L) * 10L
            3 -> frac.toLongOrNull() ?: 0L
            else -> 0L
        }
        return min * 60_000L + sec * 1_000L + ms
    }

    private fun splitCodePoints(str: String): List<String> {
        val out = ArrayList<String>()
        var i = 0
        while (i < str.length) {
            val cp = str.codePointAt(i)
            val len = Character.charCount(cp)
            out.add(str.substring(i, i + len))
            i += len
        }
        return out
    }

    private fun extractInlineWords(rest: String, defaultStart: Long): List<WordTiming> {
        val matches = ANY_INLINE_RE.findAll(rest).toList()
        if (matches.isEmpty()) return emptyList()

        val tokens = ArrayList<Pair<Long, String>>()
        val prefix = rest.substring(0, matches[0].range.first)
        val trimmedPrefix = prefix.trimStart()
        var leadingDone = false
        if (trimmedPrefix.isNotEmpty()) {
            val t0 = if (defaultStart >= 0L) defaultStart else parseTimeTagMs(matches[0].value)
            tokens.add(t0 to trimmedPrefix)
            leadingDone = true
        }

        for (i in matches.indices) {
            val segStart = matches[i].range.last + 1
            val segEnd = if (i + 1 < matches.size) matches[i + 1].range.first else rest.length
            var segText = rest.substring(segStart, segEnd)
            if (!leadingDone) {
                segText = segText.trimStart()
                if (segText.isNotEmpty()) leadingDone = true
            }
            tokens.add(parseTimeTagMs(matches[i].value) to segText)
        }

        for (j in tokens.indices.reversed()) {
            val (t, text) = tokens[j]
            if (text.isEmpty()) continue
            val trimmed = text.trimEnd()
            tokens[j] = t to trimmed
            if (trimmed.isNotEmpty()) break
        }

        return tokens.map { WordTiming(it.first, it.second) }
    }

    /**
     * 语种判定（对齐 `lrc.js`）：
     * - 含假名（U+3040–U+30FF）或谚文（U+AC00–U+D7AF）→ 非中文
     * - 否则 CJK 表意文字占「字母数字 + CJK」>= 50% → 中文；无字母数字/CJK → false
     */
    fun isChinese(text: String?): Boolean {
        val s = text ?: return false
        var cjk = 0
        var nonCjkAlnum = 0
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            i += Character.charCount(cp)
            if (cp in 0x3040..0x30FF) return false
            if (cp in 0xAC00..0xD7AF) return false
            if (cp in 0x4E00..0x9FFF || cp in 0x3400..0x4DBF) {
                cjk++
            } else if (
                cp in 0x30..0x39 ||
                cp in 0x41..0x5A ||
                cp in 0x61..0x7A ||
                cp in 0x00C0..0x024F ||
                cp in 0x0400..0x04FF ||
                cp in 0xFF10..0xFF19 ||
                cp in 0xFF21..0xFF3A ||
                cp in 0xFF41..0xFF5A
            ) {
                nonCjkAlnum++
            }
        }
        val total = cjk + nonCjkAlnum
        if (total == 0) return false
        return cjk * 2 >= total
    }

    /** 识别双语歌词的原文-翻译配对：`Pair(mainIdx, subIdx)`，`main` 恒为非中文行。 */
    fun buildPairs(lines: List<String>, lt: List<Long>): List<Pair<Int, Int>> {
        val pairs = ArrayList<Pair<Int, Int>>()
        if (lines.size != lt.size) return pairs
        var i = 0
        while (i + 1 < lines.size) {
            val t0 = lt[i]
            val t1 = lt[i + 1]
            if (t0 >= 0L && t1 >= 0L && kotlin.math.abs(t1 - t0) <= PAIR_TOLERANCE_MS) {
                val c0 = isChinese(lines[i])
                val c1 = isChinese(lines[i + 1])
                if (c0 != c1) {
                    pairs.add(if (c0) (i + 1) to i else i to (i + 1))
                    i += 2
                    continue
                }
            }
            i += 1
        }
        return pairs
    }

    /** 逐词时间按 Unicode 码点展开，只有行时间时返回空行，供手环整句点亮。 */
    fun buildCharTiming(
        lines: List<String>,
        timing: List<LineTiming>,
        useDurations: Boolean = true,
        explicitPairs: List<Pair<Int, Int>>? = null,
    ): List<List<Long>> {
        if (lines.size != timing.size) return emptyList()
        val lt = timing.map { it.t }
        val pairs = explicitPairs ?: buildPairs(lines, lt)
        val partnerOf = HashMap<Int, Int>()
        for ((a, b) in pairs) {
            partnerOf[a] = b
            partnerOf[b] = a
        }

        var isMonotonic = true
        var prevPos = -1L
        val sortedTimes = ArrayList<Long>()
        for (t in lt) {
            if (t >= 0L) {
                if (t < prevPos) isMonotonic = false
                prevPos = t
                sortedTimes.add(t)
            }
        }
        sortedTimes.sort()

        fun findLineEnd(idx: Int, startT: Long, charCount: Int): Long {
            var candidate = -1L
            for (j in idx + 1 until lt.size) {
                if (partnerOf[idx] == j) continue
                if (lt[j] > startT) {
                    candidate = lt[j]
                    break
                }
            }
            if (!isMonotonic) {
                for (st in sortedTimes) {
                    if (st > startT) {
                        if (candidate < 0L || st < candidate) {
                            val pIdx = partnerOf[idx]
                            if (pIdx != null && st == lt[pIdx]) continue
                            candidate = st
                        }
                        break
                    }
                }
            }
            return if (candidate > startT) candidate else startT + maxOf(2000L, charCount.toLong() * 400L)
        }

        val out = ArrayList<List<Long>>(lines.size)
        for (i in lines.indices) {
            val cps = splitCodePoints(lines[i])
            val n = cps.size
            val lineT = timing[i].t
            if (n == 0) {
                out.add(emptyList())
                continue
            }
            if (lineT < 0L) {
                out.add(List(n) { -1L })
                continue
            }

            val words = timing[i].words
            if (words.isNotEmpty()) {
                val lineEnd = findLineEnd(i, lineT, n)
                val chars = ArrayList<Long>(n)
                for (w in words.indices) {
                    val wCps = splitCodePoints(words[w].text)
                    val m = wCps.size
                    if (m == 0) continue
                    val wStart = if (words[w].t >= 0L) words[w].t else lineT
                    // YRC / QRC 给出词长，增强模式不把词后的停顿均摊到词内。
                    val duration = words[w].durationMs
                    val wEnd = if (useDurations && duration != null && duration > 0L) {
                        minOf(wStart + duration, words.getOrNull(w + 1)?.t ?: Long.MAX_VALUE)
                    } else if (w + 1 < words.size && words[w + 1].t >= 0L) {
                        words[w + 1].t
                    } else {
                        if (lineEnd > wStart) lineEnd else wStart + maxOf(2000L, m.toLong() * 400L)
                    }
                    val span = maxOf(0L, wEnd - wStart)
                    for (k in 0 until m) {
                        chars.add(wStart + (k.toLong() * span) / m.toLong())
                    }
                }
                if (chars.size == n) {
                    out.add(chars)
                    continue
                }
            }

            out.add(emptyList())
        }
        return out
    }

    /** 移除配对的翻译行，仅保留原文与对应时间轴。 */
    fun withoutTranslation(
        parsed: Parsed,
        pairs: List<Pair<Int, Int>> = parsed.pairs ?: buildPairs(parsed.lines, parsed.timing.map { it.t }),
    ): Parsed {
        if (pairs.isEmpty()) return parsed.copy(pairs = emptyList())
        val subIndices = pairs.map { it.second }.toSet()
        val keptLines = ArrayList<String>(parsed.lines.size)
        val keptTiming = ArrayList<LineTiming>(parsed.timing.size)
        for (i in parsed.lines.indices) {
            if (i !in subIndices) {
                keptLines.add(parsed.lines[i])
                if (i < parsed.timing.size) keptTiming.add(parsed.timing[i])
            }
        }
        if (keptLines.isEmpty()) return parsed
        return parsed.copy(
            lines = keptLines,
            timing = keptTiming,
            pairs = emptyList(),
        )
    }

    /** 解析选中的文件（字节 → 结果），并带上探测出的编码标签。 */
    fun parseBytes(bytes: ByteArray?, fileName: String?): Parsed {
        val decoded = decodeText(bytes)
        return parseLrc(decoded.text, fileName).copy(encoding = decoded.encoding)
    }
}
