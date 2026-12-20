package com.lkjhg.bandbox.feature.feeds

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RssDictCodecTest {

    @Test
    fun `shared vectors round trip identically`() {
        val rawJson = FeedTestSupport.readFixture("rss_dict_vectors.json")
        val root = JsonParser.parseString(rawJson).asJsonObject
        assertEquals(RssDictCodec.fingerprint(), root.get("fingerprint").asString)
        assertEquals(RssDictCodec.dictVersion(), root.get("version").asInt)
        for (el in root.getAsJsonArray("samples")) {
            val obj = el.asJsonObject
            val raw = obj.get("raw").asString
            val expectedEncoded = obj.get("encoded").asString
            assertEquals(expectedEncoded, RssDictCodec.encode(raw))
            assertEquals(raw, RssDictCodec.decode(FeedProtocol.RSS_ENC_DICT, expectedEncoded))
        }
        for (el in root.getAsJsonArray("invalidEncoded")) {
            assertNull("非法编码应返回 null: ${el.asString}", RssDictCodec.decode(FeedProtocol.RSS_ENC_DICT, el.asString))
        }
    }

    @Test
    fun `pagination respects 400 byte and 240 char boundaries and is lossless`() {
        val mixed = buildString {
            repeat(30) { idx ->
                append("第${idx + 1}段：今天我们在手环上阅读信息流文章，包含繁体字「繁體中文」、罕见字「龘」、Emoji 😀🎉🚀 与代码 const a = \"hi\\n\\\\\" + x[0]; ")
                if (idx % 3 == 2) append("\n\n")
            }
        }
        val paginated = RssDictCodec.paginate(mixed, clientDictVersion = 1, pageBytes = 400)
        assertTrue(paginated.pages.isNotEmpty())
        val rebuilt = StringBuilder()
        var expectedStart = 0
        for (pg in paginated.pages) {
            val jsonBytes = FeedProtocol.jsonContentBytes(pg.text)
            assertTrue("单页编码字节超 400: $jsonBytes", jsonBytes <= 400)
            val decoded = RssDictCodec.decode(pg.enc, pg.text)
            assertNotNull("解码失败 page=${pg.page}", decoded)
            val cpLen = FeedProtocol.codePointLength(decoded!!)
            assertTrue("单页字符数超 240: $cpLen", cpLen <= 240)
            assertEquals(expectedStart, pg.start)
            assertEquals(expectedStart + cpLen, pg.end)
            expectedStart = pg.end
            rebuilt.append(decoded)
        }
        val watchExpected = FeedProtocol.truncateCodePoints(mixed, 2000)
        assertEquals(watchExpected, rebuilt.toString())
        assertEquals(FeedProtocol.codePointLength(mixed) > 2000, paginated.truncated)
    }

    @Test
    fun `boundary lengths 1999 2000 2001 and raw fallback when dict unsupported`() {
        for ((len, expectTrunc) in listOf(1999 to false, 2000 to false, 2001 to true)) {
            val text = "中".repeat(len)
            val p = RssDictCodec.paginate(text, clientDictVersion = 1, pageBytes = 400)
            assertEquals("len=$len truncated", expectTrunc, p.truncated)
            assertEquals(minOf(len, 2000), p.watchChars)
            val decoded = p.pages.joinToString("") { RssDictCodec.decode(it.enc, it.text)!! }
            assertEquals(text.take(2000), decoded)
        }
        // 不支持字表时全部回退 raw
        val rawFallback = RssDictCodec.paginate("中文测试".repeat(100), clientDictVersion = 0, pageBytes = 400)
        assertEquals(0, rawFallback.dictVersion)
        assertTrue(rawFallback.pages.all { it.enc == FeedProtocol.RSS_ENC_RAW })
        assertTrue(rawFallback.pages.all { FeedProtocol.jsonContentBytes(it.text) <= 400 })
        // 英文密集文本自动回退 raw
        val english = "The quick brown fox jumps over the lazy dog. ".repeat(30)
        val engP = RssDictCodec.paginate(english, clientDictVersion = 1, pageBytes = 400)
        assertTrue(engP.pages.all { it.enc == FeedProtocol.RSS_ENC_RAW })
        assertFalse(engP.pages.any { FeedProtocol.codePointLength(it.text) > 240 })
        // 边界 50000 / 50001
        val (clean50k, trunc50k) = RssTextCleaner.cleanHtml("a".repeat(50000))
        assertEquals(50000, clean50k.length)
        assertFalse(trunc50k)
        val (clean50k1, trunc50k1) = RssTextCleaner.cleanHtml("a".repeat(50001))
        assertEquals(50000, clean50k1.length)
        assertTrue(trunc50k1)
        // json 转义密集页严格 <= 400 字节
        val quotes = "\"\\".repeat(250)
        val qp = RssDictCodec.paginate(quotes, clientDictVersion = 1, pageBytes = 400)
        assertTrue(qp.pages.all { FeedProtocol.jsonContentBytes(it.text) <= 400 })
    }
}
