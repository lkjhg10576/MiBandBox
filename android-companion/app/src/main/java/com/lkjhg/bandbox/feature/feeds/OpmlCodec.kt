package com.lkjhg.bandbox.feature.feeds

import com.lkjhg.bandbox.core.net.UrlSafety
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import java.io.StringReader
import java.util.ArrayDeque

/**
 * OPML 1.0 / 2.0 导入与导出（支持嵌套分组、重复源过滤、公网 HTTPS 安全校验与失败项汇总）。
 */
object OpmlCodec {

    fun importOpml(xml: String, existingFeeds: List<RssFeed>): OpmlImportResult {
        if (RssXmlParser.containsUnsafeDtd(xml)) {
            return OpmlImportResult(0, 0, listOf("拒绝包含 DTD/ENTITY 的不安全 OPML"), emptyList())
        }
        val factory = RssXmlParser.createSafeSaxFactory()
        val parser = factory.newSAXParser()
        val seenUrls = HashSet<String>(existingFeeds.map { RssTextCleaner.canonicalizeUrl(it.url) })
        val imported = ArrayList<RssFeed>()
        val rejected = ArrayList<String>()
        var skipped = 0
        var sortIdx = existingFeeds.size

        val handler = object : DefaultHandler() {
            private val groupStack = ArrayDeque<String>()

            override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes?) {
                val local = (localName?.takeIf { it.isNotEmpty() } ?: qName?.substringAfter(':').orEmpty()).lowercase()
                if (local != "outline" || attributes == null) return
                val xmlUrl = attributes.getValue("xmlUrl") ?: attributes.getValue("xmlurl")
                val label = (attributes.getValue("title") ?: attributes.getValue("text") ?: "").trim()
                if (xmlUrl.isNullOrBlank()) {
                    // 嵌套分组节点
                    groupStack.push(label)
                    return
                }
                val trimmedUrl = xmlUrl.trim()
                if (!UrlSafety.isAllowedSyntax(trimmedUrl)) {
                    rejected.add("${label.ifEmpty { trimmedUrl }}（仅支持公网 HTTPS）")
                    groupStack.push("") // 匹配 endElement pop
                    return
                }
                val canon = RssTextCleaner.canonicalizeUrl(trimmedUrl)
                if (!seenUrls.add(canon)) {
                    skipped++
                    groupStack.push("")
                    return
                }
                val group = groupStack.firstOrNull { it.isNotBlank() }.orEmpty()
                imported.add(
                    RssFeed(
                        id = RssTextCleaner.feedIdForUrl(trimmedUrl),
                        url = trimmedUrl,
                        title = label.ifEmpty { trimmedUrl },
                        groupName = group,
                        enabled = true,
                        sortOrder = sortIdx++,
                    ),
                )
                groupStack.push("")
            }

            override fun endElement(uri: String?, localName: String?, qName: String?) {
                val local = (localName?.takeIf { it.isNotEmpty() } ?: qName?.substringAfter(':').orEmpty()).lowercase()
                if (local == "outline" && groupStack.isNotEmpty()) {
                    groupStack.pop()
                }
            }
        }
        parser.parse(InputSource(StringReader(xml)), handler)
        return OpmlImportResult(
            imported = imported.size,
            skippedDuplicates = skipped,
            rejected = rejected,
            feeds = imported,
        )
    }

    fun exportOpml(feeds: List<RssFeed>, title: String = "BandBox RSS 订阅"): String {
        val grouped = LinkedHashMap<String, MutableList<RssFeed>>()
        for (feed in feeds) {
            grouped.getOrPut(feed.groupName.trim()) { ArrayList() }.add(feed)
        }
        val sb = StringBuilder()
        sb.append("""<?xml version="1.0" encoding="UTF-8"?>""").append('\n')
        sb.append("""<opml version="2.0">""").append('\n')
        sb.append("  <head><title>").append(escapeXml(title)).append("</title></head>\n")
        sb.append("  <body>\n")
        for ((group, list) in grouped) {
            if (group.isNotEmpty()) {
                sb.append("    <outline text=\"").append(escapeXml(group))
                    .append("\" title=\"").append(escapeXml(group)).append("\">\n")
                for (f in list) appendFeedOutline(sb, f, "      ")
                sb.append("    </outline>\n")
            } else {
                for (f in list) appendFeedOutline(sb, f, "    ")
            }
        }
        sb.append("  </body>\n")
        sb.append("</opml>\n")
        return sb.toString()
    }

    private fun appendFeedOutline(sb: StringBuilder, f: RssFeed, indent: String) {
        sb.append(indent)
            .append("<outline type=\"rss\" text=\"").append(escapeXml(f.title))
            .append("\" title=\"").append(escapeXml(f.title))
            .append("\" xmlUrl=\"").append(escapeXml(f.url))
            .append("\"/>\n")
    }

    private fun escapeXml(s: String): String = s
        .replace("&", "&amp;")
        .replace("\"", "&quot;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("'", "&apos;")
}
