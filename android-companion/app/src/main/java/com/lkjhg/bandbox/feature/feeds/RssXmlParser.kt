package com.lkjhg.bandbox.feature.feeds

import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXNotRecognizedException
import org.xml.sax.SAXNotSupportedException
import org.xml.sax.SAXParseException
import org.xml.sax.helpers.DefaultHandler
import java.io.StringReader
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.ArrayDeque
import java.util.Locale
import javax.xml.parsers.SAXParserFactory

/** RSS/Atom 响应内容问题（非安全攻击），携带可直接展示给用户的中文说明。 */
class FeedParseException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/**
 * RSS 2.0 / Atom 1.0 / RSS 1.0 RDF 安全流式解析器。
 *
 * - 编码优先级遵循 RFC 7303：BOM → HTTP Content-Type charset → XML 声明 → 严格 UTF-8 → GB18030；
 * - 安全防护遵循 Android XML 安全指南：禁用 DOCTYPE / 外部通用实体 / 外部参数实体 / 外部 DTD；
 * - 兼容常见不规范自定义源：前导空白、非法 XML 控制字符、HTML 命名实体、未转义 &、缺省命名空间声明、
 *   以及 `<content type="xhtml">` 等嵌套标签；
 * - 明确区分空响应体、HTML 网页、非 RSS/Atom XML 与恶意 DTD/ENTITY；
 * - 内容优先级：content:encoded / Atom content > description / summary；
 * - 不主动抓取原文网页；缺少全文时标记 summaryOnlyHint；
 * - 使用 JDK 与 Android 通用的 SAXParserFactory，零额外依赖。
 */
object RssXmlParser {

    private val CHARSET_HEADER = Regex("charset\\s*=\\s*\"?([A-Za-z0-9_\\-]+)", RegexOption.IGNORE_CASE)
    private val XML_ENCODING = Regex("<\\?xml[^>]*encoding\\s*=\\s*[\"']([A-Za-z0-9_\\-]+)[\"']", RegexOption.IGNORE_CASE)
    private val ENTITY_DECL = Regex("<!\\s*ENTITY\\b", RegexOption.IGNORE_CASE)
    private val DOCTYPE_DECL = Regex("<!\\s*DOCTYPE\\b", RegexOption.IGNORE_CASE)
    private val HTML_DOCTYPE = Regex("<!\\s*DOCTYPE\\s+html\\b", RegexOption.IGNORE_CASE)
    private val XML_PI_OR_COMMENT = Regex("^(\\s*<\\?(?:\\?(?!>)|[^?])*\\?>)*\\s*")
    private val HTML_ROOT = Regex("^<html\\b", RegexOption.IGNORE_CASE)
    private val BLOCK_TAGS = setOf("p", "div", "li", "h1", "h2", "h3", "h4", "h5", "h6", "tr", "blockquote", "pre", "section", "article", "br")
    private val XML_BUILTIN_ENTITIES = setOf("amp", "lt", "gt", "quot", "apos")
    private val VALID_FEED_ROOTS = setOf("rss", "feed", "rdf")

    fun parse(
        rawBytes: ByteArray,
        fid: String,
        contentTypeHeader: String? = null,
        maxPhoneChars: Int = FeedProtocol.RSS_PHONE_MAX_CHARS,
    ): ParsedRssFeed {
        if (rawBytes.isEmpty()) {
            throw FeedParseException("源站返回空内容（未提供 RSS/Atom 数据）")
        }
        val (decoded, charsetName) = decodeBytes(rawBytes, contentTypeHeader)
        val xml = stripIllegalXmlChars(decoded).trimStart()
        if (xml.isEmpty()) {
            throw FeedParseException("源站返回空内容（未提供 RSS/Atom 数据）")
        }

        val stripped = stripCdataAndComments(xml)
        // 先拦截任何 ENTITY 声明（含伪装成 <!DOCTYPE html [<!ENTITY ...>]> 的 XXE）。
        if (ENTITY_DECL.containsMatchIn(stripped)) {
            throw SecurityException("XML DTD/ENTITY declarations are forbidden")
        }
        if (isHtmlDocument(stripped, contentTypeHeader)) {
            throw FeedParseException("源站返回的是网页（HTML），非 RSS/Atom 源")
        }
        if (DOCTYPE_DECL.containsMatchIn(stripped)) {
            throw SecurityException("XML DTD/ENTITY declarations are forbidden")
        }

        val sanitized = sanitizeXmlOutsideCdata(xml)
        val handler = try {
            parseWithSax(sanitized, fid, maxPhoneChars, namespaceAware = true)
        } catch (e: SAXParseException) {
            // 部分自定义源使用了未声明 xmlns 的前缀（如 media: / dc: / content:），降级关闭命名空间校验重试一次。
            parseWithSax(sanitized, fid, maxPhoneChars, namespaceAware = false)
        }

        if (handler.rootTag == "html") {
            throw FeedParseException("源站返回的是网页（HTML），非 RSS/Atom 源")
        }
        if (handler.rootTag !in VALID_FEED_ROOTS && handler.entries.isEmpty()) {
            throw FeedParseException("响应内容不是有效的 RSS/Atom 订阅源")
        }

        val entries = handler.entries
        val summaryHint = entries.isNotEmpty() && entries.none { it.hasFullContent } &&
            medianLength(entries.map { FeedProtocol.codePointLength(it.body) }) < 260
        return ParsedRssFeed(
            feedTitle = handler.feedTitle.trim(),
            entries = entries,
            charset = charsetName,
            summaryOnlyHint = summaryHint,
        )
    }

    private fun parseWithSax(
        xml: String,
        fid: String,
        maxPhoneChars: Int,
        namespaceAware: Boolean,
    ): FeedSaxHandler {
        val factory = createSafeSaxFactory(namespaceAware = namespaceAware)
        val parser = factory.newSAXParser()
        val handler = FeedSaxHandler(fid, maxPhoneChars)
        parser.parse(InputSource(StringReader(xml)), handler)
        return handler
    }

    /** 按 RFC 7303 顺序判定字节流编码；严格解码全部失败后才回退宽松解码。 */
    fun decodeBytes(bytes: ByteArray, contentTypeHeader: String?): Pair<String, String> {
        // 1. BOM
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
            return String(bytes, 3, bytes.size - 3, Charsets.UTF_8) to "UTF-8"
        }
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE) to "UTF-16BE"
        }
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE) to "UTF-16LE"
        }
        // 2. HTTP Content-Type charset（严格解码失败时继续探测，避免错误响应头造成乱码）
        val headerCharset = safeCharset(CHARSET_HEADER.find(contentTypeHeader.orEmpty())?.groupValues?.getOrNull(1))
        headerCharset?.let { cs ->
            decodeStrict(bytes, cs)?.let { return it to cs.name() }
        }
        // 3. XML 声明 encoding="..."
        val headAscii = String(bytes, 0, bytes.size.coerceAtMost(256), Charsets.ISO_8859_1)
        val xmlCharset = safeCharset(XML_ENCODING.find(headAscii)?.groupValues?.getOrNull(1))
        xmlCharset?.let { cs ->
            decodeStrict(bytes, cs)?.let { return it to cs.name() }
        }
        // 4. 严格 UTF-8
        decodeStrict(bytes, Charsets.UTF_8)?.let { return it to "UTF-8" }
        // 5. 严格 GB18030（覆盖 GBK / GB2312）
        val gb18030 = safeCharset("GB18030") ?: Charsets.UTF_8
        decodeStrict(bytes, gb18030)?.let { return it to gb18030.name() }
        // 6. 均失败时按 header / xml / GB18030 宽松解码
        val fallback = headerCharset ?: xmlCharset ?: gb18030
        return String(bytes, fallback) to fallback.name()
    }

    private fun decodeStrict(bytes: ByteArray, charset: Charset): String? = try {
        val decoder = charset.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        decoder.decode(ByteBuffer.wrap(bytes)).toString()
    } catch (_: Exception) {
        null
    }

    private fun safeCharset(name: String?): Charset? {
        if (name.isNullOrBlank()) return null
        val norm = name.trim().uppercase(Locale.US)
        val mapped = when (norm) {
            "GB2312", "GBK", "GB_2312", "CSGB2312" -> "GB18030"
            "UTF8" -> "UTF-8"
            else -> norm
        }
        return try {
            Charset.forName(mapped)
        } catch (_: Exception) {
            null
        }
    }

    internal fun createSafeSaxFactory(namespaceAware: Boolean = true): SAXParserFactory {
        val factory = SAXParserFactory.newInstance()
        factory.isNamespaceAware = namespaceAware
        factory.isValidating = false
        setFeatureQuiet(factory, "http://apache.org/xml/features/disallow-doctype-decl", true)
        setFeatureQuiet(factory, "http://xml.org/sax/features/external-general-entities", false)
        setFeatureQuiet(factory, "http://xml.org/sax/features/external-parameter-entities", false)
        setFeatureQuiet(factory, "http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
        try {
            factory.isXIncludeAware = false
        } catch (_: Exception) {
            // 部分实现不支持 XInclude 开关，已忽略
        }
        return factory
    }

    private fun setFeatureQuiet(factory: SAXParserFactory, name: String, value: Boolean) {
        try {
            factory.setFeature(name, value)
        } catch (_: SAXNotRecognizedException) {
            // Android Expat 与 JDK Xerces 支持的特性集略有差异
        } catch (_: SAXNotSupportedException) {
        }
    }

    internal fun containsUnsafeDtd(xml: String): Boolean {
        val stripped = stripCdataAndComments(xml)
        return DOCTYPE_DECL.containsMatchIn(stripped) || ENTITY_DECL.containsMatchIn(stripped)
    }

    private fun isHtmlDocument(strippedXml: String, contentTypeHeader: String?): Boolean {
        if (HTML_DOCTYPE.containsMatchIn(strippedXml)) return true
        val contentType = contentTypeHeader.orEmpty().lowercase(Locale.US)
        val afterProlog = XML_PI_OR_COMMENT.replaceFirst(strippedXml, "")
        return HTML_ROOT.containsMatchIn(afterProlog) &&
            (contentType.isEmpty() || contentType.contains("text/html") || contentType.contains("application/xhtml"))
    }

    /** 线性扫描剥离 CDATA 与 XML 注释，避免正则在大正文上回溯或栈溢出。 */
    private fun stripCdataAndComments(xml: String): String {
        if (!xml.contains("<![CDATA[") && !xml.contains("<!--")) return xml
        val sb = StringBuilder(xml.length)
        var i = 0
        val n = xml.length
        while (i < n) {
            when {
                xml.startsWith("<![CDATA[", i) -> {
                    val end = xml.indexOf("]]>", i + 9)
                    if (end < 0) break
                    i = end + 3
                }
                xml.startsWith("<!--", i) -> {
                    val end = xml.indexOf("-->", i + 4)
                    if (end < 0) break
                    i = end + 3
                }
                else -> {
                    sb.append(xml[i])
                    i++
                }
            }
        }
        return sb.toString()
    }

    /**
     * 在安全校验通过后，线性修复 CDATA/注释之外的未声明 HTML 实体与裸 `&`。
     * 仅保留 XML 1.0 内置五种实体和合法的数值字符引用。
     */
    internal fun sanitizeXmlOutsideCdata(xml: String): String {
        if (!xml.contains('&')) return xml
        val sb = StringBuilder(xml.length + 32)
        var i = 0
        val n = xml.length
        while (i < n) {
            when {
                xml.startsWith("<![CDATA[", i) -> {
                    val end = xml.indexOf("]]>", i + 9)
                    if (end < 0) {
                        sb.append(xml, i, n)
                        break
                    }
                    sb.append(xml, i, end + 3)
                    i = end + 3
                }
                xml.startsWith("<!--", i) -> {
                    val end = xml.indexOf("-->", i + 4)
                    if (end < 0) {
                        sb.append(xml, i, n)
                        break
                    }
                    sb.append(xml, i, end + 3)
                    i = end + 3
                }
                xml[i] == '&' -> {
                    val semi = findEntityEnd(xml, i)
                    if (semi > i + 1) {
                        val token = xml.substring(i + 1, semi)
                        val replacement = resolveXmlEntity(token)
                        if (replacement != null) {
                            sb.append(replacement)
                        } else {
                            sb.append("&amp;").append(token).append(';')
                        }
                        i = semi + 1
                    } else {
                        sb.append("&amp;")
                        i++
                    }
                }
                else -> {
                    sb.append(xml[i])
                    i++
                }
            }
        }
        return sb.toString()
    }

    private fun findEntityEnd(xml: String, ampIndex: Int): Int {
        val limit = (ampIndex + 16).coerceAtMost(xml.length)
        var j = ampIndex + 1
        while (j < limit) {
            val c = xml[j]
            if (c == ';') return j
            if (c == '&' || c == '<' || c == '>' || c.isWhitespace()) return -1
            j++
        }
        return -1
    }

    private fun resolveXmlEntity(token: String): String? {
        if (token in XML_BUILTIN_ENTITIES) return "&$token;"
        if (token.startsWith("#x", ignoreCase = true)) {
            val cp = token.substring(2).toIntOrNull(16) ?: return null
            return if (isLegalXmlCodePoint(cp)) "&#x${token.substring(2)};" else ""
        }
        if (token.startsWith("#")) {
            val cp = token.substring(1).toIntOrNull(10) ?: return null
            return if (isLegalXmlCodePoint(cp)) "&#${token.substring(1)};" else ""
        }
        return RssTextCleaner.htmlNamedEntityNumeric(token)
    }

    private fun isLegalXmlCodePoint(cp: Int): Boolean =
        cp == 0x09 || cp == 0x0A || cp == 0x0D ||
            cp in 0x20..0xD7FF ||
            cp in 0xE000..0xFFFD ||
            cp in 0x10000..0x10FFFF

    private fun stripIllegalXmlChars(s: String): String {
        val sb = StringBuilder(s.length)
        var i = 0
        val n = s.length
        while (i < n) {
            val c = s[i]
            when {
                Character.isHighSurrogate(c) -> {
                    if (i + 1 < n && Character.isLowSurrogate(s[i + 1])) {
                        sb.append(c).append(s[i + 1])
                        i += 2
                    } else {
                        i++
                    }
                }
                Character.isLowSurrogate(c) -> i++
                c.code == 0x09 || c.code == 0x0A || c.code == 0x0D ||
                    c.code in 0x20..0xD7FF ||
                    c.code in 0xE000..0xFFFD -> {
                    sb.append(c)
                    i++
                }
                else -> i++
            }
        }
        return sb.toString()
    }

    private fun medianLength(lengths: List<Int>): Int {
        if (lengths.isEmpty()) return 0
        val sorted = lengths.sorted()
        return sorted[sorted.size / 2]
    }

    private enum class CaptureSlot {
        NONE,
        FEED_TITLE,
        ITEM_TITLE,
        ITEM_LINK,
        ITEM_GUID,
        ITEM_ENCODED,
        ITEM_CONTENT,
        ITEM_SUMMARY,
        ITEM_DESC,
        ITEM_PUBDATE,
        ITEM_UPDATED,
    }

    private class FeedSaxHandler(
        private val fid: String,
        private val maxPhoneChars: Int,
    ) : DefaultHandler() {

        var rootTag: String = ""
        var feedTitle: String = ""
        val entries = ArrayList<ParsedRssEntry>()

        private val stack = ArrayDeque<String>()
        private var itemDepth = 0
        private var captureSlot = CaptureSlot.NONE
        private var captureDepth = 0
        private var buf = StringBuilder()

        private var itemTitle = ""
        private var itemLink = ""
        private var itemGuid = ""
        private var itemAbout = ""
        private var itemDateRaw = ""
        private var itemUpdatedRaw = ""
        private var itemEncoded = ""
        private var itemContent = ""
        private var itemSummary = ""
        private var itemDesc = ""
        private var itemLinkIsAlt = false

        override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes?) {
            val local = extractLocal(localName, qName)
            val parent = stack.peekFirst().orEmpty()
            val ns = uri.orEmpty().lowercase(Locale.US)
            val q = qName.orEmpty().lowercase(Locale.US)

            if (rootTag.isEmpty()) rootTag = local
            stack.push(local)
            val depth = stack.size

            // 若已在捕获目标字段（如 <content type="xhtml"><div><p>...</p></div></content>），保留内部标签交由 cleanHtml 处理。
            if (captureSlot != CaptureSlot.NONE) {
                if (isRichSlot(captureSlot) && local in BLOCK_TAGS) {
                    buf.append('<').append(local).append('>')
                }
                return
            }

            if (itemDepth == 0 && (local == "item" || local == "entry")) {
                itemDepth = depth
                resetItem()
                itemAbout = attributes?.getValue("rdf:about").orEmpty()
                    .ifEmpty { attributes?.getValue("http://www.w3.org/1999/02/22-rdf-syntax-ns#", "about").orEmpty() }
                return
            }

            if (itemDepth > 0 && depth == itemDepth + 1) {
                val isContentNs = q.startsWith("content:") || ns.contains("purl.org/rss/1.0/modules/content")
                val isDcNs = q.startsWith("dc:") || ns.contains("purl.org/dc/elements")
                val isPlainNs = !q.contains(':') || q.startsWith("atom:")
                if (local == "link" && attributes != null) {
                    val href = attributes.getValue("href")
                    if (!href.isNullOrBlank()) {
                        val rel = attributes.getValue("rel")?.lowercase(Locale.US).orEmpty()
                        if (rel.isEmpty() || rel == "alternate") {
                            itemLink = href.trim()
                            itemLinkIsAlt = true
                        } else if (!itemLinkIsAlt && itemLink.isEmpty()) {
                            itemLink = href.trim()
                        }
                    }
                }
                val slot = when {
                    local == "title" && isPlainNs && itemTitle.isEmpty() -> CaptureSlot.ITEM_TITLE
                    local == "link" && isPlainNs && itemLink.isEmpty() -> CaptureSlot.ITEM_LINK
                    (local == "guid" || local == "id") && isPlainNs && itemGuid.isEmpty() -> CaptureSlot.ITEM_GUID
                    local == "encoded" && isContentNs && itemEncoded.isEmpty() -> CaptureSlot.ITEM_ENCODED
                    local == "content" && isPlainNs && itemContent.isEmpty() -> CaptureSlot.ITEM_CONTENT
                    local == "summary" && isPlainNs && itemSummary.isEmpty() -> CaptureSlot.ITEM_SUMMARY
                    local == "description" && isPlainNs && itemDesc.isEmpty() -> CaptureSlot.ITEM_DESC
                    (local == "pubdate" || local == "published") && isPlainNs && itemDateRaw.isEmpty() -> CaptureSlot.ITEM_PUBDATE
                    local == "date" && isDcNs && itemDateRaw.isEmpty() -> CaptureSlot.ITEM_PUBDATE
                    local == "updated" && isPlainNs && itemUpdatedRaw.isEmpty() -> CaptureSlot.ITEM_UPDATED
                    else -> CaptureSlot.NONE
                }
                if (slot != CaptureSlot.NONE) beginCapture(slot, depth)
                return
            }

            if (itemDepth == 0 && local == "title" && (parent == "channel" || parent == "feed") && feedTitle.isEmpty()) {
                beginCapture(CaptureSlot.FEED_TITLE, depth)
            }
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            if (captureSlot != CaptureSlot.NONE) {
                buf.append(ch, start, length)
            }
        }

        override fun endElement(uri: String?, localName: String?, qName: String?) {
            val local = extractLocal(localName, qName)
            val depth = stack.size

            if (captureSlot != CaptureSlot.NONE) {
                if (depth > captureDepth) {
                    if (isRichSlot(captureSlot) && local in BLOCK_TAGS && local != "br") {
                        buf.append("</").append(local).append('>')
                    }
                    if (stack.isNotEmpty()) stack.pop()
                    return
                }
                if (depth == captureDepth) {
                    commitCapture(buf.toString())
                    captureSlot = CaptureSlot.NONE
                    captureDepth = 0
                    buf = StringBuilder()
                }
            }

            if (itemDepth > 0 && depth == itemDepth && (local == "item" || local == "entry")) {
                commitItem()
                itemDepth = 0
            }
            if (stack.isNotEmpty()) stack.pop()
        }

        private fun extractLocal(localName: String?, qName: String?): String =
            (localName?.takeIf { it.isNotEmpty() } ?: qName?.substringAfter(':').orEmpty())
                .lowercase(Locale.US)

        private fun isRichSlot(slot: CaptureSlot): Boolean =
            slot == CaptureSlot.ITEM_ENCODED ||
                slot == CaptureSlot.ITEM_CONTENT ||
                slot == CaptureSlot.ITEM_SUMMARY ||
                slot == CaptureSlot.ITEM_DESC ||
                slot == CaptureSlot.ITEM_TITLE ||
                slot == CaptureSlot.FEED_TITLE

        private fun beginCapture(slot: CaptureSlot, depth: Int) {
            captureSlot = slot
            captureDepth = depth
            buf = StringBuilder()
        }

        private fun commitCapture(text: String) {
            when (captureSlot) {
                CaptureSlot.FEED_TITLE -> if (feedTitle.isEmpty() && text.isNotBlank()) feedTitle = RssTextCleaner.cleanTitle(text)
                CaptureSlot.ITEM_TITLE -> if (itemTitle.isEmpty()) itemTitle = text
                CaptureSlot.ITEM_LINK -> if (itemLink.isEmpty() && text.isNotBlank()) itemLink = text.trim()
                CaptureSlot.ITEM_GUID -> if (itemGuid.isEmpty() && text.isNotBlank()) itemGuid = text.trim()
                CaptureSlot.ITEM_ENCODED -> if (itemEncoded.isEmpty()) itemEncoded = text
                CaptureSlot.ITEM_CONTENT -> if (itemContent.isEmpty()) itemContent = text
                CaptureSlot.ITEM_SUMMARY -> if (itemSummary.isEmpty()) itemSummary = text
                CaptureSlot.ITEM_DESC -> if (itemDesc.isEmpty()) itemDesc = text
                CaptureSlot.ITEM_PUBDATE -> if (itemDateRaw.isEmpty()) itemDateRaw = text.trim()
                CaptureSlot.ITEM_UPDATED -> if (itemUpdatedRaw.isEmpty()) itemUpdatedRaw = text.trim()
                CaptureSlot.NONE -> Unit
            }
        }

        private fun resetItem() {
            itemTitle = ""
            itemLink = ""
            itemGuid = ""
            itemAbout = ""
            itemDateRaw = ""
            itemUpdatedRaw = ""
            itemEncoded = ""
            itemContent = ""
            itemSummary = ""
            itemDesc = ""
            itemLinkIsAlt = false
        }

        private fun commitItem() {
            val title = RssTextCleaner.cleanTitle(itemTitle)
            if (title.isEmpty()) return

            val fullRaw = itemEncoded.ifBlank { itemContent }
            val fallbackRaw = itemDesc.ifBlank { itemSummary }
            val hasFull = fullRaw.isNotBlank()
            val bodyRaw = if (hasFull) fullRaw else fallbackRaw
            val (body, truncatedPhone) = RssTextCleaner.cleanHtml(bodyRaw, maxPhoneChars)

            val dateRaw = itemDateRaw.ifBlank { itemUpdatedRaw }
            val pubMillis = RssDateParser.parse(dateRaw)
            val canonLink = RssTextCleaner.canonicalizeUrl(itemLink)

            val extKey = when {
                itemGuid.isNotBlank() -> itemGuid.trim()
                itemAbout.isNotBlank() -> RssTextCleaner.canonicalizeUrl(itemAbout)
                canonLink.isNotBlank() -> canonLink
                else -> "$title|$dateRaw"
            }
            val aid = RssTextCleaner.articleId(fid, extKey)
            val hash = RssTextCleaner.contentHash(title, body)
            entries.add(
                ParsedRssEntry(
                    extKey = extKey,
                    aid = aid,
                    title = title,
                    link = canonLink,
                    body = body,
                    contentHash = hash,
                    pubAtMillis = pubMillis,
                    timeUnknown = pubMillis == null,
                    truncatedPhone = truncatedPhone,
                    hasFullContent = hasFull,
                ),
            )
        }
    }
}
