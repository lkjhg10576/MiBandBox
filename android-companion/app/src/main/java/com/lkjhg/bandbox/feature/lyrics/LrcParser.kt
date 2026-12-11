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

    /** 歌词格式的判定优先级：增强逐字 > 逐字 > 逐行 > 纯文本。 */
    private val FORMAT_RANK = mapOf("plain" to 0, "line" to 1, "word" to 2, "enhanced" to 3)

    /** 编码探测结果。 */
    data class DecodedText(val text: String, val encoding: String)

    /** 解析结果。 */
    data class Parsed(
        val ok: Boolean,
        val title: String = "",
        val lines: List<String> = emptyList(),
        val hasTimestamp: Boolean = false,
        val format: String = "plain",
        val encoding: String = "UTF-8",
        val reason: String? = null,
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
            repeat(repeat) { lines.add(content) }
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
            )
        } else {
            Parsed(
                ok = true,
                title = title,
                lines = lines,
                hasTimestamp = hasTimestamp,
                format = format,
                encoding = "UTF-8",
            )
        }
    }

    /** 解析选中的文件（字节 → 结果），并带上探测出的编码标签。 */
    fun parseBytes(bytes: ByteArray?, fileName: String?): Parsed {
        val decoded = decodeText(bytes)
        return parseLrc(decoded.text, fileName).copy(encoding = decoded.encoding)
    }
}
