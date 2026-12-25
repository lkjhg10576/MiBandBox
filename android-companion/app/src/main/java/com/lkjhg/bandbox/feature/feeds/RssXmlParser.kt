package com.lkjhg.bandbox.feature.feeds

import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXNotRecognizedException
import org.xml.sax.SAXNotSupportedException
import org.xml.sax.helpers.DefaultHandler
import java.io.StringReader
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.Locale
import javax.xml.parsers.SAXParserFactory

/**
 * RSS 2.0 / Atom 1.0 / RSS 1.0 RDF 安全流式解析器。
 *
 * - 编码优先级遵循 RFC 7303：BOM → HTTP Content-Type charset → XML 声明 → 严格 UTF-8 → GB18030；
 * - 安全防护遵循 Android XML 安全指南：禁用 DOCTYPE / 外部通用实体 / 外部参数实体 / 外部 DTD；
 * - 内容优先级：content:encoded / Atom content > description / summary；
 * - 不主动抓取原文网页；缺少全文时标记 summaryOnlyHint；
 * - 使用 JDK 与 Android 通用的 SAXParserFactory，零额外依赖。
 */
object RssXmlParser {

    private val CHARSET_HEADER = Regex("charset\\s*=\\s*\"?([A-Za-z0-9_\\-]+)", RegexOption.IGNORE_CASE)
    private val XML_ENCODING = Regex("<\\?xml[^>]*encoding\\s*=\\s*[\"']([A-Za-z0-9_\\-]+)[\"']", RegexOption.IGNORE_CASE)
    private val DOCTYPE_OR_ENTITY = Regex("<!\\s*(DOCTYPE|ENTITY)\\b", RegexOption.IGNORE_CASE)
    private val CDATA_OR_COMMENT = Regex("<!\\[CDATA\\[[\\s\\S]*?\\]\\]>|<!--[\\s\\S]*?-->")

    fun parse(
        rawBytes: ByteArray,
        fid: String,
        contentTypeHeader: String? = null,
        maxPhoneChars: Int = FeedProtocol.RSS_PHONE_MAX_CHARS,
    ): ParsedRssFeed {
        if (rawBytes.isEmpty()) throw IllegalArgumentException("Empty feed body")
        val (decoded, charsetName) = decodeBytes(rawBytes, contentTypeHeader)
        val xml = stripIllegalXmlChars(decoded)
        if (containsUnsafeDtd(xml)) {
            throw SecurityException("XML DTD/ENTITY declarations are forbidden")
        }

        val factory = createSafeSaxFactory()
        val parser = factory.newSAXParser()
        val handler = FeedSaxHandler(fid, maxPhoneChars)
        parser.parse(InputSource(StringReader(xml)), handler)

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

    /** 按 RFC 7303 顺序判定字节流编码。 */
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
        // 2. HTTP Content-Type charset
        val headerCharset = CHARSET_HEADER.find(contentTypeHeader.orEmpty())?.groupValues?.getOrNull(1)
        safeCharset(headerCharset)?.let { cs ->
            decodeStrict(bytes, cs)?.let { return it to cs.name() }
            return String(bytes, cs) to cs.name()
        }
        // 3. XML 声明 encoding="..."
        val headAscii = String(bytes, 0, bytes.size.coerceAtMost(256), Charsets.ISO_8859_1)
        val xmlCharset = XML_ENCODING.find(headAscii)?.groupValues?.getOrNull(1)
        safeCharset(xmlCharset)?.let { cs ->
            decodeStrict(bytes, cs)?.let { return it to cs.name() }
            return String(bytes, cs) to cs.name()
        }
        // 4. 严格 UTF-8
        decodeStrict(bytes, Charsets.UTF_8)?.let { return it to "UTF-8" }
        // 5. 回退 GB18030（覆盖 GBK / GB2312）
        val gb18030 = safeCharset("GB18030") ?: Charsets.UTF_8
        return String(bytes, gb18030) to gb18030.name()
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
        val mapped = if (norm == "GB2312" || norm == "GBK") "GB18030" else norm
        return try {
            Charset.forName(mapped)
        } catch (_: Exception) {
            null
        }
    }

    internal fun createSafeSaxFactory(): SAXParserFactory {
        val factory = SAXParserFactory.newInstance()
        factory.isNamespaceAware = true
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
        val stripped = CDATA_OR_COMMENT.replace(xml, "")
        return DOCTYPE_OR_ENTITY.containsMatchIn(stripped)
    }

    private fun stripIllegalXmlChars(s: String): String {
        val sb = StringBuilder(s.length)
        for (i in s.indices) {
            val c = s[i]
            val code = c.code
            if (code == 0x09 || code == 0x0A || code == 0x0D || code >= 0x20) {
                sb.append(c)
            }
        }
        return sb.toString()
    }

    private fun medianLength(lengths: List<Int>): Int {
        if (lengths.isEmpty()) return 0
        val sorted = lengths.sorted()
        return sorted[sorted.size / 2]
    }

    private class FeedSaxHandler(
        private val fid: String,
        private val maxPhoneChars: Int,
    ) : DefaultHandler() {

        var feedTitle: String = ""
        val entries = ArrayList<ParsedRssEntry>()

        private var inChannel = false
        private var inFeed = false
        private var inItem = false
        private var currentTag = ""
        private var currentUri = ""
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
            val local = (localName?.takeIf { it.isNotEmpty() } ?: qName?.substringAfter(':').orEmpty())
                .lowercase(Locale.US)
            val ns = uri.orEmpty().lowercase(Locale.US)
            val q = qName.orEmpty().lowercase(Locale.US)

            if (local == "channel") inChannel = true
            if (local == "feed") inFeed = true
            if (local == "item" || local == "entry") {
                inItem = true
                resetItem()
                itemAbout = attributes?.getValue("rdf:about").orEmpty()
                    .ifEmpty { attributes?.getValue("http://www.w3.org/1999/02/22-rdf-syntax-ns#", "about").orEmpty() }
            }
            if (inItem && local == "link" && attributes != null) {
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
            currentTag = local
            currentUri = if (q.startsWith("content:") || ns.contains("purl.org/rss/1.0/modules/content")) {
                "content"
            } else if (q.startsWith("dc:") || ns.contains("purl.org/dc/elements")) {
                "dc"
            } else {
                ""
            }
            buf = StringBuilder()
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            if (currentTag.isNotEmpty()) buf.append(ch, start, length)
        }

        override fun endElement(uri: String?, localName: String?, qName: String?) {
            val local = (localName?.takeIf { it.isNotEmpty() } ?: qName?.substringAfter(':').orEmpty())
                .lowercase(Locale.US)
            val text = buf.toString()

            if (inItem) {
                when {
                    local == "title" && itemTitle.isEmpty() -> itemTitle = text
                    local == "link" && itemLink.isEmpty() && text.isNotBlank() -> itemLink = text.trim()
                    local == "guid" || local == "id" -> if (itemGuid.isEmpty() && text.isNotBlank()) itemGuid = text.trim()
                    local == "encoded" && currentUri == "content" -> if (itemEncoded.isEmpty()) itemEncoded = text
                    local == "content" && currentUri.isEmpty() -> if (itemContent.isEmpty()) itemContent = text
                    local == "summary" -> if (itemSummary.isEmpty()) itemSummary = text
                    local == "description" -> if (itemDesc.isEmpty()) itemDesc = text
                    local == "pubdate" || local == "published" -> if (itemDateRaw.isEmpty()) itemDateRaw = text.trim()
                    local == "date" && currentUri == "dc" -> if (itemDateRaw.isEmpty()) itemDateRaw = text.trim()
                    local == "updated" -> if (itemUpdatedRaw.isEmpty()) itemUpdatedRaw = text.trim()
                    local == "item" || local == "entry" -> {
                        commitItem()
                        inItem = false
                    }
                }
            } else if (inChannel || inFeed) {
                if (local == "title" && feedTitle.isEmpty() && text.isNotBlank()) {
                    feedTitle = RssTextCleaner.cleanTitle(text)
                }
                if (local == "channel") inChannel = false
                if (local == "feed") inFeed = false
            }
            currentTag = ""
            currentUri = ""
            buf = StringBuilder()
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
