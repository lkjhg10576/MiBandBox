package com.lkjhg.bandbox.feature.feeds

import java.net.URI
import java.security.MessageDigest
import java.util.Locale

/**
 * RSS 正文清洗、实体解码、链接归一化与稳定 ID 生成。
 */
object RssTextCleaner {

    private val DROP_BLOCKS = Regex(
        "<(script|style|noscript|svg|iframe|object|embed)\\b[^>]*>[\\s\\S]*?</\\1>",
        setOf(RegexOption.IGNORE_CASE),
    )
    private val HTML_COMMENTS = Regex("<!--[\\s\\S]*?-->")
    private val LINE_BREAKS = Regex("<br\\s*/?>", RegexOption.IGNORE_CASE)
    private val LIST_OPEN = Regex("<li\\b[^>]*>", RegexOption.IGNORE_CASE)
    private val BLOCK_END = Regex("</(p|div|li|h[1-6]|tr|blockquote|pre|section|article)>", RegexOption.IGNORE_CASE)
    private val BLOCK_START = Regex("<(p|div|h[1-6]|blockquote|pre|section|article)\\b[^>]*>", RegexOption.IGNORE_CASE)
    private val ANY_TAG = Regex("<[^>]+>")
    private val ENTITY_PATTERN = Regex("&(#x[0-9a-fA-F]+|#[0-9]+|[A-Za-z][A-Za-z0-9]+);")
    private val INVISIBLE_CHARS = Regex("[\\u200B-\\u200F\\u202A-\\u202E\\u2060-\\u206F\\uFEFF\\u00AD]")
    private val HORIZONTAL_SPACES = Regex("[ \\t\\x0B\\f\\u00A0\\u3000]+")
    private val MULTI_NEWLINES = Regex("\\n{3,}")

    private val NAMED_ENTITIES: Map<String, String> = mapOf(
        "amp" to "&",
        "lt" to "<",
        "gt" to ">",
        "quot" to "\"",
        "apos" to "'",
        "nbsp" to " ",
        "mdash" to "—",
        "ndash" to "–",
        "hellip" to "…",
        "ldquo" to "“",
        "rdquo" to "”",
        "lsquo" to "‘",
        "rsquo" to "’",
        "middot" to "·",
        "copy" to "©",
        "reg" to "®",
        "trade" to "™",
        "times" to "×",
        "divide" to "÷",
        "plusmn" to "±",
        "laquo" to "«",
        "raquo" to "»",
        "bull" to "•",
    )

    /** 清洗 HTML 正文为纯文本，按 50000 Unicode 码点截断并返回 (文本, 是否截断)。 */
    fun cleanHtml(raw: String?, maxCodePoints: Int = FeedProtocol.RSS_PHONE_MAX_CHARS): Pair<String, Boolean> {
        if (raw.isNullOrBlank()) return "" to false
        var s = raw
        s = HTML_COMMENTS.replace(s, "")
        s = DROP_BLOCKS.replace(s, "")
        s = LINE_BREAKS.replace(s, "\n")
        s = LIST_OPEN.replace(s, "\n• ")
        s = BLOCK_END.replace(s, "\n\n")
        s = BLOCK_START.replace(s, "\n")
        s = ANY_TAG.replace(s, "")
        s = decodeEntities(s)
        s = s.replace("\r\n", "\n").replace('\r', '\n')
        s = INVISIBLE_CHARS.replace(s, "")
        // 清除非法控制字符（保留 \n 和 \t）
        val cleaned = StringBuilder(s.length)
        for (i in s.indices) {
            val c = s[i]
            if (c == '\n' || c == '\t' || c.code >= 0x20) {
                cleaned.append(c)
            }
        }
        val lines = cleaned.toString().split('\n').map { line ->
            HORIZONTAL_SPACES.replace(line, " ").trim()
        }
        val normalized = MULTI_NEWLINES.replace(lines.joinToString("\n"), "\n\n").trim()
        val count = FeedProtocol.codePointLength(normalized)
        if (count > maxCodePoints) {
            return FeedProtocol.truncateCodePoints(normalized, maxCodePoints) to true
        }
        return normalized to false
    }

    /** 清洗标题：去标签、解实体、压成单行。 */
    fun cleanTitle(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val text = cleanHtml(raw, FeedProtocol.MAX_RSS_TITLE_CHARS * 4).first
        return text.replace('\n', ' ').replace(Regex("\\s+"), " ").trim()
    }

    /** 将 HTML 命名实体（不含 XML 内置五种）映射为数字字符引用，供严格 XML 解析前预处理。 */
    internal fun htmlNamedEntityNumeric(name: String): String? {
        val lower = name.lowercase(Locale.US)
        if (lower == "amp" || lower == "lt" || lower == "gt" || lower == "quot" || lower == "apos") {
            return null
        }
        val decoded = NAMED_ENTITIES[lower] ?: NAMED_ENTITIES[name] ?: return null
        val cp = decoded.codePointAt(0)
        return "&#$cp;"
    }

    /** 解码常见 HTML 命名实体与数字实体（支持 Emoji 代理对）。 */
    fun decodeEntities(input: String): String {
        if (!input.contains('&')) return input
        return ENTITY_PATTERN.replace(input) { match ->
            val token = match.groupValues[1]
            when {
                token.startsWith("#x", ignoreCase = true) -> {
                    val cp = token.substring(2).toIntOrNull(16)
                    if (cp != null && Character.isValidCodePoint(cp) && cp != 0) String(Character.toChars(cp)) else match.value
                }
                token.startsWith("#") -> {
                    val cp = token.substring(1).toIntOrNull(10)
                    if (cp != null && Character.isValidCodePoint(cp) && cp != 0) String(Character.toChars(cp)) else match.value
                }
                else -> NAMED_ENTITIES[token.lowercase(Locale.US)] ?: NAMED_ENTITIES[token] ?: match.value
            }
        }
    }

    /** 链接归一化（去 utm_* / fragment / 尾斜杠、协议主机小写），用于去重与稳定 ID。 */
    fun canonicalizeUrl(raw: String?): String {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return ""
        return try {
            val uri = URI(text)
            val scheme = uri.scheme?.lowercase(Locale.US) ?: return text
            val host = uri.host?.lowercase(Locale.US) ?: return text
            val port = if (uri.port == -1 || (scheme == "https" && uri.port == 443) || (scheme == "http" && uri.port == 80)) {
                ""
            } else {
                ":${uri.port}"
            }
            val rawPath = (uri.rawPath ?: "").replace(Regex("/+$"), "").ifEmpty { "/" }
            val query = uri.rawQuery?.split('&')?.filter { part ->
                val k = part.substringBefore('=').lowercase(Locale.US)
                k.isNotEmpty() && !k.startsWith("utm_") && k != "spm" && k != "fbclid" && k != "gclid"
            }?.sorted()?.joinToString("&")?.takeIf { it.isNotEmpty() }
            if (query != null) "$scheme://$host$port$rawPath?$query" else "$scheme://$host$port$rawPath"
        } catch (_: Exception) {
            text
        }
    }

    fun sha256Hex(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) {
            val v = b.toInt() and 0xFF
            sb.append(HEX[v ushr 4]).append(HEX[v and 0x0F])
        }
        return sb.toString()
    }

    fun feedIdForUrl(url: String): String {
        val norm = canonicalizeUrl(url)
        return "f_" + sha256Hex(norm).substring(0, 12)
    }

    fun articleId(fid: String, extKey: String): String =
        "a_" + sha256Hex("$fid|$extKey").substring(0, 16)

    fun contentHash(title: String, body: String): String =
        sha256Hex("$title\n$body").substring(0, 20)

    private const val HEX = "0123456789abcdef"
}
