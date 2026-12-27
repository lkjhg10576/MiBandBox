package com.lkjhg.bandbox.feature.feeds

import com.google.gson.JsonParser
import com.lkjhg.bandbox.core.net.HttpFetcher
import com.lkjhg.bandbox.core.net.HttpResult
import com.lkjhg.bandbox.core.net.JsonCache
import com.lkjhg.bandbox.core.transport.CompanionClient
import com.lkjhg.bandbox.core.transport.ConnectedDevice
import com.lkjhg.bandbox.core.transport.ConnectionState
import com.lkjhg.bandbox.core.transport.HeartbeatSnapshot
import com.lkjhg.bandbox.core.transport.IncomingMessage
import com.lkjhg.bandbox.core.transport.SendResult
import com.lkjhg.bandbox.core.transport.TransportStats
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.Charset
import java.util.concurrent.CopyOnWriteArrayList

class RssAndHotTest {

    private val scope = CoroutineScope(SupervisorJob())

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun `rss2 atom rdf gb18030 xxe and missing fields`() {
        val rss2 = """
            <?xml version="1.0" encoding="UTF-8"?>
            <rss version="2.0" xmlns:content="http://purl.org/rss/1.0/modules/content/">
              <channel><title>测试源</title>
                <item>
                  <title>文章一 &amp; 测试</title>
                  <link>https://example.com/a/?utm_source=x#top</link>
                  <description>摘要</description>
                  <content:encoded><![CDATA[<p>完整正文😀</p><script>alert(1)</script><p>第二段 &#x1F680;</p>]]></content:encoded>
                  <pubDate>Sun, 20 Dec 2026 10:00:00 GMT</pubDate>
                </item>
                <item>
                  <title>无 GUID 无日期</title>
                  <description>纯摘要内容</description>
                </item>
              </channel>
            </rss>
        """.trimIndent()
        val parsed = RssXmlParser.parse(rss2.toByteArray(Charsets.UTF_8), "f1")
        assertEquals("测试源", parsed.feedTitle)
        assertEquals(2, parsed.entries.size)
        assertEquals("文章一 & 测试", parsed.entries[0].title)
        assertTrue(parsed.entries[0].body.contains("完整正文😀"))
        assertTrue(parsed.entries[0].body.contains("🚀"))
        assertFalse(parsed.entries[0].body.contains("alert"))
        assertEquals("https://example.com/a", parsed.entries[0].link)
        assertFalse(parsed.entries[0].timeUnknown)
        assertTrue(parsed.entries[1].timeUnknown)
        assertFalse(parsed.entries[1].hasFullContent)

        val atom = """
            <?xml version="1.0" encoding="utf-8"?>
            <feed xmlns="http://www.w3.org/2005/Atom">
              <title>Atom 源</title>
              <entry>
                <id>urn:uuid:123</id>
                <title>Atom 标题</title>
                <link rel="alternate" href="https://example.com/atom/1"/>
                <updated>2026-12-20T08:30:00Z</updated>
                <content type="html">&lt;p&gt;Atom 正文内容&lt;/p&gt;</content>
              </entry>
            </feed>
        """.trimIndent()
        val atomParsed = RssXmlParser.parse(atom.toByteArray(Charsets.UTF_8), "f2")
        assertEquals("Atom 标题", atomParsed.entries.single().title)
        assertEquals("Atom 正文内容", atomParsed.entries.single().body)
        assertEquals("https://example.com/atom/1", atomParsed.entries.single().link)

        val rdf = """
            <?xml version="1.0" encoding="UTF-8"?>
            <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#" xmlns="http://purl.org/rss/1.0/" xmlns:dc="http://purl.org/dc/elements/1.1/">
              <channel><title>RDF 源</title></channel>
              <item rdf:about="https://example.com/rdf/1">
                <title>RDF 条目</title>
                <link>https://example.com/rdf/1</link>
                <description>RDF 内容</description>
                <dc:date>2026-12-20T12:00:00+08:00</dc:date>
              </item>
            </rdf:RDF>
        """.trimIndent()
        val rdfParsed = RssXmlParser.parse(rdf.toByteArray(Charsets.UTF_8), "f3")
        assertEquals("RDF 条目", rdfParsed.entries.single().title)

        // GB18030 无 XML charset 声明自动回退
        val gbXml = """<?xml version="1.0"?><rss version="2.0"><channel><title>中文源</title><item><title>汉字标题</title><description>你好世界</description></item></channel></rss>"""
        val gbBytes = gbXml.toByteArray(Charset.forName("GB18030"))
        val gbParsed = RssXmlParser.parse(gbBytes, "f4")
        assertEquals("汉字标题", gbParsed.entries.single().title)
        assertEquals("GB18030", gbParsed.charset)

        // XXE 拒绝（含伪装成 HTML DOCTYPE 的 ENTITY）
        val xxe = """<!DOCTYPE foo [<!ENTITY xxe SYSTEM "file:///etc/passwd">]><rss><channel><item><title>&xxe;</title></item></channel></rss>"""
        assertThrows(SecurityException::class.java) {
            RssXmlParser.parse(xxe.toByteArray(Charsets.UTF_8), "f5")
        }
        val htmlXxe = """<!DOCTYPE html [<!ENTITY xxe SYSTEM "file:///etc/passwd">]><html><body>&xxe;</body></html>"""
        assertThrows(SecurityException::class.java) {
            RssXmlParser.parse(htmlXxe.toByteArray(Charsets.UTF_8), "f6", "text/html")
        }
    }

    @Test
    fun `rss parser handles empty html leading whitespace entities bare ampersand unbound ns and nested xhtml`() {
        // 空响应体 / 纯空白应抛 FeedParseException（而非晦涩的 IllegalArgumentException）
        val emptyErr = assertThrows(FeedParseException::class.java) {
            RssXmlParser.parse(ByteArray(0), "f_empty")
        }
        assertTrue(emptyErr.message!!.contains("空内容"))
        assertThrows(FeedParseException::class.java) {
            RssXmlParser.parse("   \r\n\t ".toByteArray(Charsets.UTF_8), "f_ws")
        }

        // HTML 网页（如反爬/404 页）应识别为非 RSS 网页，而非 SecurityException
        val htmlPage = """<!DOCTYPE html><html lang="zh"><head><title>404</title></head><body>Not Found</body></html>"""
        val htmlErr = assertThrows(FeedParseException::class.java) {
            RssXmlParser.parse(htmlPage.toByteArray(Charsets.UTF_8), "f_html", "text/html; charset=utf-8")
        }
        assertTrue(htmlErr.message!!.contains("HTML"))

        // 普通非订阅 XML 应给出明确错误
        val randomXml = """<?xml version="1.0"?><urlset><url><loc>https://example.com</loc></url></urlset>"""
        val nonFeedErr = assertThrows(FeedParseException::class.java) {
            RssXmlParser.parse(randomXml.toByteArray(Charsets.UTF_8), "f_nonfeed")
        }
        assertTrue(nonFeedErr.message!!.contains("RSS/Atom"))

        // 前导空白 + 非法 XML 字符 + 未声明 HTML 实体 + 裸 & + 缺失命名空间声明 + image/title 干扰
        val sloppyRss = "\n\r\t <?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
            "<rss version=\"2.0\">\n" +
            "  <channel>\n" +
            "    <image><title>Logo标题</title><url>https://example.com/logo.png</url></image>\n" +
            "    <title>真实源标题 &amp; 副标</title>\n" +
            "    <item>\n" +
            "      <title>R&D &mdash; 测试&nbsp;标题 &amp;nbsp;结束</title>\n" +
            "      <link>https://example.com/post?a=1&b=2</link>\n" +
            "      <media:thumbnail url=\"https://example.com/t.png\"/>\n" +
            "      <description>第一段\u000B第二段\uFFFE</description>\n" +
            "      <dc:date>2026-12-20T12:00:00+08:00</dc:date>\n" +
            "    </item>\n" +
            "  </channel>\n" +
            "</rss>"
        val sloppyParsed = RssXmlParser.parse(sloppyRss.toByteArray(Charsets.UTF_8), "f_sloppy")
        assertEquals("真实源标题 & 副标", sloppyParsed.feedTitle)
        assertEquals(1, sloppyParsed.entries.size)
        val e = sloppyParsed.entries.single()
        assertEquals("R&D — 测试 标题 结束", e.title)
        assertEquals("https://example.com/post?a=1&b=2", e.link)
        assertEquals("第一段第二段", e.body)

        // Atom 嵌套 XHTML 正文与 entry/source/title 不得串台或清空正文
        val xhtmlAtom = """
            <?xml version="1.0" encoding="utf-8"?>
            <feed xmlns="http://www.w3.org/2005/Atom">
              <title>Atom XHTML</title>
              <entry>
                <id>urn:entry:1</id>
                <title>正确文章标题</title>
                <source><title>来源站名</title></source>
                <content type="xhtml"><div xmlns="http://www.w3.org/1999/xhtml"><p>第一段文字</p><p>第二段文字</p></div></content>
              </entry>
            </feed>
        """.trimIndent()
        val xhtmlParsed = RssXmlParser.parse(xhtmlAtom.toByteArray(Charsets.UTF_8), "f_xhtml")
        assertEquals("正确文章标题", xhtmlParsed.entries.single().title)
        assertTrue(xhtmlParsed.entries.single().body.contains("第一段文字"))
        assertTrue(xhtmlParsed.entries.single().body.contains("第二段文字"))

        // 错误 Content-Type: charset=UTF-8 不应阻断回退到 GB18030
        val gbXml = """<?xml version="1.0"?><rss version="2.0"><channel><title>中文</title><item><title>国标汉字</title><description>测试正文</description></item></channel></rss>"""
        val gbParsed = RssXmlParser.parse(
            gbXml.toByteArray(Charset.forName("GB18030")),
            "f_gb_bad_hdr",
            contentTypeHeader = "text/xml; charset=UTF-8",
        )
        assertEquals("国标汉字", gbParsed.entries.single().title)
        assertEquals("GB18030", gbParsed.charset)
    }

    @Test
    fun `rss repository surfaces clear errors and upgrades placeholder host title`() = runBlocking {
        var now = FeedTestSupport.NOW
        val store = InMemoryRssStore()
        val kv = FeedTestSupport.MemoryKeyValueStore()
        val settings = FeedSettings(kv)
        val seenAccept = ArrayList<String>()
        val http = object : HttpFetcher {
            override suspend fun get(url: String, forceCharset: Charset?, headers: Map<String, String>) =
                getRaw(url, headers, false, 5)

            override suspend fun getRaw(url: String, headers: Map<String, String>, requirePublicHttps: Boolean, maxRedirects: Int): HttpResult {
                headers["Accept"]?.let { seenAccept.add(it) }
                return when {
                    url.contains("empty.example") -> HttpResult(200, "", "UTF-8", 0, ByteArray(0), mapOf("content-type" to "application/rss+xml; charset=utf-8"))
                    url.contains("html.example") -> HttpResult(200, "", "UTF-8", 0, "<!DOCTYPE html><html><body>hi</body></html>".toByteArray(), mapOf("content-type" to "text/html"))
                    url.contains("nocontent.example") -> HttpResult(204, "", "UTF-8", 0, ByteArray(0), emptyMap())
                    else -> HttpResult(
                        200, "", "UTF-8", 0,
                        """<rss version="2.0"><channel><title>真正源名</title><item><guid>1</guid><title>T1</title><description>正文</description></item></channel></rss>""".toByteArray(),
                    )
                }
            }
        }
        val repo = RssRepository(http, store, settings, clock = { now }, requirePublicHttps = false)

        val (emptyFeed, _) = repo.addCustomFeed("https://empty.example/rss")
        val emptyRes = repo.refreshFeed(emptyFeed!!.id, force = true)
        assertFalse(emptyRes.ok)
        assertTrue(emptyRes.error.contains("空内容"))
        assertFalse(emptyRes.error.contains("IllegalArgumentException"))
        assertTrue(store.getFeed(emptyFeed.id)!!.pausedUntil == 0L)

        val (htmlFeed, _) = repo.addCustomFeed("https://html.example/feed")
        val htmlRes = repo.refreshFeed(htmlFeed!!.id, force = true)
        assertFalse(htmlRes.ok)
        assertTrue(htmlRes.error.contains("HTML"))
        assertTrue(store.getFeed(htmlFeed.id)!!.pausedUntil == 0L)

        val (noContentFeed, _) = repo.addCustomFeed("https://nocontent.example/rss")
        val noContentRes = repo.refreshFeed(noContentFeed!!.id, force = true)
        assertFalse(noContentRes.ok)
        assertTrue(noContentRes.error.contains("204"))

        // 未填名称时占位域名应在首次解析成功后升级为真实源标题；手动填写名称则保持不变
        val (autoTitleFeed, _) = repo.addCustomFeed("https://ok.example/rss")
        assertEquals("ok.example", autoTitleFeed!!.title)
        assertTrue(repo.refreshFeed(autoTitleFeed.id, force = true).ok)
        assertEquals("真正源名", store.getFeed(autoTitleFeed.id)!!.title)

        val (customTitleFeed, _) = repo.addCustomFeed("https://ok2.example/rss", title = "自定义名")
        assertTrue(repo.refreshFeed(customTitleFeed!!.id, force = true).ok)
        assertEquals("自定义名", store.getFeed(customTitleFeed.id)!!.title)

        assertTrue(seenAccept.isNotEmpty() && seenAccept.all { it.contains("application/rss+xml") })
    }

    @Test
    fun `opml round trip deduplicates and rejects unsafe urls`() {
        val feeds = listOf(
            RssFeed("f1", "https://www.ithome.com/rss/", "IT之家", "科技"),
            RssFeed("f2", "https://www.ruanyifeng.com/blog/atom.xml", "阮一峰", "博客"),
        )
        val exported = OpmlCodec.exportOpml(feeds)
        assertTrue(exported.contains("https://www.ithome.com/rss/"))
        val mixedOpml = """
            <opml version="2.0"><body>
              <outline text="科技">
                <outline type="rss" text="IT之家" xmlUrl="https://www.ithome.com/rss/"/>
                <outline type="rss" text="新源" xmlUrl="https://example.com/feed.xml"/>
                <outline type="rss" text="不安全HTTP" xmlUrl="http://example.com/feed.xml"/>
                <outline type="rss" text="内网" xmlUrl="https://192.168.1.2/feed.xml"/>
              </outline>
            </body></opml>
        """.trimIndent()
        val res = OpmlCodec.importOpml(mixedOpml, feeds)
        assertEquals(1, res.imported)
        assertEquals(1, res.skippedDuplicates)
        assertEquals(2, res.rejected.size)
        assertEquals("科技", res.feeds.single().groupName)
    }

    @Test
    fun `rss repository conditional 304 revision bump read states and retention`() = runBlocking {
        var now = FeedTestSupport.NOW
        var callNum = 0
        val store = InMemoryRssStore()
        val kv = FeedTestSupport.MemoryKeyValueStore()
        val settings = FeedSettings(kv)
        val http = object : HttpFetcher {
            override suspend fun get(url: String, forceCharset: Charset?, headers: Map<String, String>) =
                getRaw(url, headers, false, 5)

            override suspend fun getRaw(url: String, headers: Map<String, String>, requirePublicHttps: Boolean, maxRedirects: Int): HttpResult {
                callNum++
                return when (callNum) {
                    1 -> HttpResult(
                        status = 200,
                        body = "",
                        charset = "UTF-8",
                        bytes = 0,
                        rawBytes = """<rss version="2.0"><channel><title>S</title><item><guid>g1</guid><title>T1</title><description>初版内容</description></item></channel></rss>""".toByteArray(),
                        headers = mapOf("etag" to "\"e1\""),
                    )
                    2 -> {
                        assertEquals("\"e1\"", headers["If-None-Match"])
                        HttpResult(304, "", "UTF-8", 0, ByteArray(0), emptyMap())
                    }
                    else -> HttpResult(
                        status = 200,
                        body = "",
                        charset = "UTF-8",
                        bytes = 0,
                        rawBytes = """<rss version="2.0"><channel><title>S</title><item><guid>g1</guid><title>T1</title><description>修订版内容</description></item></channel></rss>""".toByteArray(),
                    )
                }
            }
        }
        val repo = RssRepository(http, store, settings, clock = { now }, requirePublicHttps = false)
        assertEquals(4, repo.listFeeds().size)
        val r1 = repo.refreshFeed("ithome", force = true)
        assertTrue(r1.ok && r1.added == 1)
        val art1 = store.listArticles("feed", "ithome").single()
        repo.applyWatchRead(art1.aid, rev = 1, offset = 2, status = "excerpt")
        assertEquals(RssArticle.STATE_EXCERPT, store.getArticle(art1.aid)!!.readState)

        now += RssRepository.MANUAL_COOLDOWN_MS + 1
        val r2 = repo.refreshFeed("ithome", force = true)
        assertTrue(r2.ok && r2.notModified)

        now += RssRepository.MANUAL_COOLDOWN_MS + 1
        val r3 = repo.refreshFeed("ithome", force = true)
        assertTrue(r3.ok && r3.updated == 1)
        val art2 = store.getArticle(art1.aid)!!
        assertEquals(2, art2.rev)
        assertEquals(RssArticle.STATE_EXCERPT, art2.readState) // 保留阅读状态

        // read 不被 excerpt/progress 降级
        repo.applyWatchRead(art1.aid, rev = 2, offset = 4, status = "read")
        repo.applyWatchRead(art1.aid, rev = 2, offset = 1, status = "excerpt")
        assertEquals(RssArticle.STATE_READ, store.getArticle(art1.aid)!!.readState)
        assertEquals(4, store.getArticle(art1.aid)!!.readOffset)
    }

    @Test
    fun `rss prune keeps fresh unread and enforces age and per-feed retention`() {
        val store = InMemoryRssStore()
        val now = FeedTestSupport.NOW
        store.upsertFeed(RssFeed("f1", "https://example.com/feed", "源"))
        fun entry(i: Int, pub: Long?) = ParsedRssEntry(
            extKey = "e$i", aid = "a$i", title = "T$i", link = "", body = "B$i", contentHash = "h$i",
            pubAtMillis = pub, timeUnknown = pub == null, truncatedPhone = false, hasFullContent = true,
        )
        store.upsertParsedArticle("f1", entry(1, now), false, now)
        store.upsertParsedArticle("f1", entry(2, now - 15L * 24 * 3600 * 1000), false, now)
        for (i in 0 until 40) store.upsertParsedArticle("f1", entry(100 + i, now - i * 1000L), false, now)
        store.prune(now)
        assertNotNull(store.getArticle("a1"))
        assertTrue(store.getArticle("a2") == null)
        assertEquals(30, store.listArticles("feed", "f1").size)
    }

    @Test
    fun `hot repository cached snapshot round trip keeps typed entries`() = runBlocking {
        var now = FeedTestSupport.NOW
        val kv = FeedTestSupport.MemoryKeyValueStore()
        val settings = FeedSettings(kv)
        val http = FeedTestSupport.FakeHttp { _, _ ->
            FeedTestSupport.ok("""[{"title":"缓存标题","replies":7,"url":"https://www.v2ex.com/t/1"}]""")
        }
        val repo = HotRepository(http, JsonCache(kv) { now }, settings, clock = { now })
        val fresh = repo.get("v2ex", force = true)
        assertTrue(fresh.ok && !fresh.cached)
        val cachedRepo = HotRepository(http, JsonCache(kv) { now }, settings, clock = { now + 1000 })
        val cached = cachedRepo.get("v2ex", force = false)
        assertTrue(cached.ok && cached.cached)
        assertEquals(1, cached.items.size)
        assertEquals("缓存标题", cached.items[0].title)
        assertEquals(1, cached.items[0].rank)
    }

    @Test
    fun `hot sources parse and repository enforces cooldown circuit breaker 403 stop and backup`() = runBlocking {
        // 验证核心适配器解析映射
        assertEquals(1, V2exHotSource.parse("""[{"title":"V2 主题","replies":42,"url":"https://www.v2ex.com/t/1"}]""").size)
        assertEquals(1, HackerNewsHotSource.parse("""{"hits":[{"title":"HN Story","points":123,"objectID":"1"}]}""").size)
        assertEquals(1, BaiduHotSource.parse("""{"data":{"cards":[{"content":[{"word":"百度词","hotScore":7800000}]}]}}""").size)
        assertEquals(1, ZhihuHotSource.parse("""{"data":[{"target":{"id":1,"title":"知乎题"},"detail_text":"500 万热度"}]}""").size)
        assertEquals(1, ToutiaoHotSource.parse("""{"data":[{"Title":"头条热","HotValue":"120000"}]}""").size)
        assertEquals(1, JuejinHotSource.parse("""{"data":[{"content":{"title":"掘金文","content_id":"9"},"content_counter":{"hot_rank":88}}]}""").size)
        assertEquals(1, BiliHotwordSource.parse("""{"list":[{"keyword":"B站词","heat_score":10000}]}""").size)
        assertEquals(1, BiliPopularSource.parse("""{"data":{"list":[{"title":"B站视频","stat":{"view":50000},"bvid":"BV1"}]}}""").size)
        assertEquals(1, NeteaseHotSource.parse("""{"data":{"items":[{"title":"网易热","hotValue":999,"docid":"D1"}]}}""").size)

        var now = FeedTestSupport.NOW
        val kv = FeedTestSupport.MemoryKeyValueStore()
        val settings = FeedSettings(kv)
        var v2exStatus = 500
        var v2exBody = ""
        var backupCalls = 0
        var directCalls = 0
        val http = object : HttpFetcher {
            override suspend fun get(url: String, forceCharset: Charset?, headers: Map<String, String>) =
                getRaw(url, headers, true, 5)

            override suspend fun getRaw(url: String, headers: Map<String, String>, requirePublicHttps: Boolean, maxRedirects: Int): HttpResult {
                if (url.contains("hot.example.com")) {
                    backupCalls++
                    return FeedTestSupport.ok("""{"data":[{"title":"备用热搜","hot":99999}]}""")
                }
                directCalls++
                return HttpResult(v2exStatus, v2exBody, "UTF-8", v2exBody.length)
            }
        }
        val repo = HotRepository(http, JsonCache(kv) { now }, settings, clock = { now })
        // 默认开启 v2ex 与 hn
        assertEquals(listOf("v2ex", "hn"), repo.enabledPlatforms().map { it.id })

        // 无备用源：连续 3 次普通失败 -> 暂停 30 分钟
        assertFalse(repo.get("v2ex", force = true).ok)
        now += 61_000
        assertFalse(repo.get("v2ex", force = true).ok)
        now += 61_000
        assertFalse(repo.get("v2ex", force = true).ok)
        assertEquals(3, directCalls)
        now += 61_000
        assertFalse(repo.get("v2ex", force = true).ok)
        assertEquals(3, directCalls) // 暂停期间不再打上游

        // 重置后遇到 403 -> 立即停用，即使配置了 DailyHotApi 也不调用备用源
        repo.resetPlatformState("v2ex")
        repo.saveDailyHotApiUrl("https://hot.example.com")
        v2exStatus = 403
        v2exBody = "Forbidden"
        val blocked = repo.get("v2ex", force = true)
        assertEquals(FeedProtocol.REASONS.SOURCE_BLOCKED, blocked.reason)
        assertEquals(0, backupCalls)
        assertEquals(4, directCalls)
        now += 61_000
        repo.get("v2ex", force = true)
        assertEquals(4, directCalls) // 停用后彻底停止请求

        // 普通 500 故障且有备用源 -> 允许回退 DailyHotApi
        repo.resetPlatformState("v2ex")
        v2exStatus = 500
        val okBackup = repo.get("v2ex", force = true)
        assertTrue(okBackup.ok)
        assertEquals("dailyhotapi", okBackup.src)
        assertEquals(1, backupCalls)

        // 429 遵循 Retry-After
        repo.resetPlatformState("hn")
        val http429 = object : HttpFetcher {
            override suspend fun get(url: String, forceCharset: Charset?, headers: Map<String, String>) =
                getRaw(url, headers, true, 5)
            override suspend fun getRaw(url: String, headers: Map<String, String>, requirePublicHttps: Boolean, maxRedirects: Int) =
                HttpResult(429, "", "UTF-8", 0, ByteArray(0), mapOf("retry-after" to "120"))
        }
        val repo429 = HotRepository(http429, JsonCache(FeedTestSupport.MemoryKeyValueStore()) { now }, FeedSettings(FeedTestSupport.MemoryKeyValueStore()), clock = { now })
        assertEquals(FeedProtocol.REASONS.RATE_LIMITED, repo429.get("hn", force = true).reason)
        assertTrue(repo429.platformStatuses().first { it.id == "hn" }.pausedUntil == now + 120_000L)
    }

    @Test
    fun `feedhub routes hot and rss end to end`() = runBlocking {
        val kv = FeedTestSupport.MemoryKeyValueStore()
        val settings = FeedSettings(kv)
        val rssStore = InMemoryRssStore()
        val rssRepo = RssRepository(
            http = FeedTestSupport.FakeHttp { _, _ -> FeedTestSupport.ok("") },
            store = rssStore,
            settings = settings,
            requirePublicHttps = false,
        )
        val entry = ParsedRssEntry(
            extKey = "e1", aid = "a_demo1", title = "手环阅读测试", link = "https://example.com/1",
            body = "今天测试信息流阅读与字表编码。".repeat(80), contentHash = "h1",
            pubAtMillis = FeedTestSupport.NOW, timeUnknown = false, truncatedPhone = false, hasFullContent = true,
        )
        rssStore.upsertParsedArticle("ithome", entry, false, FeedTestSupport.NOW)
        val hotHttp = FeedTestSupport.FakeHttp { _, _ ->
            FeedTestSupport.ok("""[{"title":"V2EX 热门测试","replies":18,"url":"https://www.v2ex.com/t/1"}]""")
        }
        val hotRepo = HotRepository(hotHttp, JsonCache(kv), settings)
        val sent = CopyOnWriteArrayList<String>()
        val client = object : CompanionClient {
            override val connection: StateFlow<ConnectionState> = MutableStateFlow(ConnectionState.CONNECTED)
            override val device: StateFlow<ConnectedDevice?> = MutableStateFlow(null)
            override val stats: StateFlow<TransportStats> = MutableStateFlow(TransportStats(0, 0, null))
            override val incoming: SharedFlow<IncomingMessage> = MutableSharedFlow<IncomingMessage>().asSharedFlow()
            override val failureReason: StateFlow<String?> = MutableStateFlow(null)
            override val reconnectAttempt: StateFlow<Int> = MutableStateFlow(0)
            override val reconnectExhausted: StateFlow<Boolean> = MutableStateFlow(false)
            override val heartbeat: StateFlow<HeartbeatSnapshot> = MutableStateFlow(HeartbeatSnapshot())
            override suspend fun send(app: String, json: String): SendResult { sent.add(json); return SendResult(true) }
            override suspend fun probeLink(timeoutMillis: Long) = true
            override suspend fun ensureConnected(timeoutMillis: Long) = true
            override fun start() = Unit
            override fun stop() = Unit
            override fun restart() = Unit
        }
        val hub = FeedHub(
            client = client,
            stockRepository = FeedTestSupport.stockRepository(hotHttp, kv, settings),
            fxRepository = FeedTestSupport.fxRepository(hotHttp, kv, settings),
            scope = scope,
            hotRepository = hotRepo,
            rssRepository = rssRepo,
        )
        hub.handle(IncomingMessage(FeedProtocol.APP_ID, "hot_req", """{"app":"bandbox-feed","v":1,"type":"hot_req","id":"fd-h1","platform":"v2ex","force":1}""", 1L))
        val hotRes = FeedProtocol.validateHotRes(sent.last()).res!!
        assertTrue(hotRes.ok)
        assertEquals("v2ex", hotRes.platform)

        hub.handle(IncomingMessage(FeedProtocol.APP_ID, "rss_body_req", """{"app":"bandbox-feed","v":1,"type":"rss_body_req","id":"fd-b1","aid":"a_demo1","page":1,"count":5,"dictVersion":1,"pageBytes":400}""", 2L))
        val bodyRes = FeedProtocol.validateRssBodyRes(sent.last()).res!!
        assertTrue(bodyRes.ok)
        assertEquals(5, bodyRes.pages.size)
        assertTrue(FeedProtocol.byteLength(sent.last()) <= FeedProtocol.MAX_FRAME_BYTES)

        hub.handle(IncomingMessage(FeedProtocol.APP_ID, "rss_read", """{"app":"bandbox-feed","v":1,"type":"rss_read","id":"fd-r1","aid":"a_demo1","rev":1,"offset":200,"status":"read"}""", 3L))
        val ackObj = JsonParser.parseString(sent.last()).asJsonObject
        assertEquals("rss_read_ack", ackObj.get("type").asString)
        assertTrue(ackObj.get("ok").asBoolean)
        assertEquals(RssArticle.STATE_READ, rssStore.getArticle("a_demo1")!!.readState)

        // 手机「同步到手环」：目录推送必须带上未读文章摘要（修复 prune 误删后不再为空）
        rssStore.upsertParsedArticle("ithome", entry.copy(extKey = "e2", aid = "a_demo2", title = "未读推送测试", contentHash = "h2"), false, FeedTestSupport.NOW)
        val push = hub.pushRssFeeds()
        assertTrue(push.ok)
        val pushObj = JsonParser.parseString(sent.last()).asJsonObject
        assertEquals(FeedProtocol.TYPES.RSS_FEEDS_PUSH, pushObj.get("type").asString)
        assertTrue(pushObj.get("items").asJsonArray.size() >= 1)
    }
}
