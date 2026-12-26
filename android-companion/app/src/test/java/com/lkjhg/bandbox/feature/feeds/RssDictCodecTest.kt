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
        assertTrue("截断结果应是前 2000 码点的前缀", watchExpected.startsWith(rebuilt.toString()))
        assertEquals(FeedProtocol.codePointLength(rebuilt.toString()), paginated.watchChars)
        if (FeedProtocol.codePointLength(mixed) > 2000) {
            assertTrue("截断应在最后 200 码点内寻找自然断点: ${paginated.watchChars}", paginated.watchChars in 1800..2000)
            val tail = rebuilt.toString().last()
            assertTrue("截断应落在段末或句末: '$tail'", tail == '\n' || tail == '。' || tail == '！' || tail == '？' || tail == '.')
        } else {
            assertEquals(watchExpected, rebuilt.toString())
        }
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

    @Test
    fun `smart pagination keeps complete paragraphs and allows extending up to 400 bytes`() {
        // 优先级 2：两段合起来在 raw 下约 375 B（超过 360 B 目标但 ≤ 400 B 硬上限），应延伸至段末
        val p1 = "a".repeat(185) + "\n\n"
        val p2 = "b".repeat(186) + "\n\n"
        val p3 = "c".repeat(120)
        val body = p1 + p2 + p3
        val paginated = RssDictCodec.paginate(body, clientDictVersion = 0, pageBytes = 400)
        // raw 硬上限 240 码点；用小字数英文+中文混合测字节延伸（码点 < 240，字节 360..400）
        val cn1 = "甲".repeat(62) + "\n\n" // 188 B raw
        val cn2 = "乙".repeat(62) + "\n\n" // 188 B raw，合计 376 B（128 码点，>360 且 <=400）
        val cn3 = "丙".repeat(40)
        val cnRes = RssDictCodec.paginate(cn1 + cn2 + cn3, clientDictVersion = 0, pageBytes = 400)
        assertEquals(2, cnRes.pages.size)
        assertEquals(cn1 + cn2, cnRes.pages[0].text)
        assertEquals(cn3, cnRes.pages[1].text)
        assertTrue(FeedProtocol.jsonContentBytes(cnRes.pages[0].text) in 361..400)

        // 优先级 3：第二段无法整体放入 400 B，应提前在第一段末尾结束，将第二段完整留到下一片
        val e1 = "甲".repeat(70) + "\n\n" // 212 B raw
        val e2 = "乙".repeat(100) + "\n\n" // 302 B raw，合计 514 B > 400 B
        val e3 = "丙".repeat(30)
        val early = RssDictCodec.paginate(e1 + e2 + e3, clientDictVersion = 0, pageBytes = 400)
        assertEquals(e1, early.pages[0].text)
        assertEquals(e2 + e3, early.pages[1].text)

        // 验证上述纯 ASCII 仍严格遵守 240 码点硬上限且无损
        assertTrue(paginated.pages.all { FeedProtocol.codePointLength(it.text) <= 240 })
        assertEquals(body, paginated.pages.joinToString("") { it.text })
    }

    @Test
    fun `overlong single paragraph prefers sentence end then clause or space and never splits emoji`() {
        // 优先级 4a：中文句末优先于分句标点，不拆开右引号
        val zhLong = "第一部分内容很长，包含很多细节，" + "测试数据".repeat(20) + "。”" + "第二部分内容非常长，" + "继续延伸".repeat(30)
        val zhP = RssDictCodec.paginate(zhLong, clientDictVersion = 0, pageBytes = 400)
        assertTrue(zhP.pages.size >= 2)
        assertTrue("第一片应停在句末右引号后: ${zhP.pages[0].text.takeLast(12)}", zhP.pages[0].text.endsWith("。”"))
        assertEquals(zhLong, zhP.pages.joinToString("") { it.text })

        // 优先级 4a：英文句末避免拆小数点和域名
        val enLong = "This overview mentions version 3.14 and visits example.com for details. " +
            "Another sentence keeps going with plain words until the end of this long paragraph and mentions 1,000 items at 12:30 today. " +
            "Trailing words keep the length over two hundred forty code points easily so splitting triggers cleanly."
        val enP = RssDictCodec.paginate(enLong, clientDictVersion = 0, pageBytes = 400)
        assertTrue(enP.pages.size >= 2)
        assertFalse(enP.pages[0].text.endsWith("3."))
        assertFalse(enP.pages[0].text.endsWith("example."))
        assertTrue("英文句末应停在完整句子边界: '${enP.pages[0].text.takeLast(15)}'", enP.pages[0].text.endsWith("."))
        assertEquals(enLong, enP.pages.joinToString("") { it.text })

        // 优先级 4b：无句末标点时在分句标点/空格处切分，避免拆千分位 1,000 或时间 12:30
        val noSent = "a".repeat(220) + " 1,000 12:30 " + "b".repeat(40)
        val noSentP = RssDictCodec.paginate(noSent, clientDictVersion = 0, pageBytes = 400)
        assertTrue(noSentP.pages.size >= 2)
        assertFalse(noSentP.pages[0].text.endsWith("1,"))
        assertFalse(noSentP.pages[0].text.endsWith("12:"))
        assertEquals(noSent, noSentP.pages.joinToString("") { it.text })

        // 优先级 5：无任何自然断点 + Emoji 连续长串，不得拆开代理对
        val emojiStream = "😀🎉🚀".repeat(120)
        val emP = RssDictCodec.paginate(emojiStream, clientDictVersion = 1, pageBytes = 400)
        assertTrue(emP.pages.size >= 2)
        val rebuilt = StringBuilder()
        for (pg in emP.pages) {
            val dec = RssDictCodec.decode(pg.enc, pg.text)!!
            assertTrue(FeedProtocol.jsonContentBytes(pg.text) <= 400)
            assertTrue(FeedProtocol.codePointLength(dec) <= 240)
            // 确保无孤立代理项
            for (idx in dec.indices) {
                val c = dec[idx]
                if (Character.isHighSurrogate(c)) {
                    assertTrue(idx + 1 < dec.length && Character.isLowSurrogate(dec[idx + 1]))
                } else if (Character.isLowSurrogate(c)) {
                    assertTrue(idx > 0 && Character.isHighSurrogate(dec[idx - 1]))
                }
            }
            rebuilt.append(dec)
        }
        assertEquals(emojiStream, rebuilt.toString())
    }

    @Test
    fun `truncation at 2000 code points prefers paragraph end then sentence end in last 200 chars`() {
        // 最后 200 码点内存在完整段末（含连续换行）→ 截在首个 \n 之后，不留多余空行
        val withPara = "中".repeat(1880) + "\n\n" + "乙".repeat(200)
        val p1 = RssDictCodec.paginate(withPara, clientDictVersion = 1, pageBytes = 400)
        assertTrue(p1.truncated)
        assertEquals(1881, p1.watchChars)
        val d1 = p1.pages.joinToString("") { RssDictCodec.decode(it.enc, it.text)!! }
        assertTrue(d1.endsWith("中\n"))
        assertFalse(d1.contains("乙"))

        // 无段末但有句末 → 截在句末
        val withSent = "中".repeat(1850) + "。" + "乙".repeat(200)
        val p2 = RssDictCodec.paginate(withSent, clientDictVersion = 1, pageBytes = 400)
        assertTrue(p2.truncated)
        assertEquals(1851, p2.watchChars)
        val d2 = p2.pages.joinToString("") { RssDictCodec.decode(it.enc, it.text)!! }
        assertTrue(d2.endsWith("。"))
        assertFalse(d2.contains("乙"))

        // 最后 200 码点内无段末也无句末 → 在 2000 处硬截断
        val plain = "中".repeat(1700) + "。" + "甲".repeat(400)
        val p3 = RssDictCodec.paginate(plain, clientDictVersion = 1, pageBytes = 400)
        assertTrue(p3.truncated)
        assertEquals(2000, p3.watchChars)

        // 标题过短（<80B）紧跟超长段（>400B）时，不浪费一整片只放标题
        val tinyTitle = "引言\n\n" + "很长一段正文".repeat(120)
        val tp = RssDictCodec.paginate(tinyTitle, clientDictVersion = 0, pageBytes = 400)
        assertTrue(FeedProtocol.jsonContentBytes(tp.pages[0].text) >= 120)
        assertEquals(tinyTitle, tp.pages.joinToString("") { it.text })

        // 小容量 pageBytes 请求仍兼容旧设备
        val small = RssDictCodec.paginate("第一段短文。\n\n第二段短文。\n\n第三段短文。".repeat(8), clientDictVersion = 0, pageBytes = 200)
        assertTrue(small.pages.all { FeedProtocol.jsonContentBytes(it.text) <= 200 })

        // 连续换行无损拼接 + 跨片超长段落不额外插换行
        val multiNl = "段甲\n\n\n段乙\n段丙"
        val mnP = RssDictCodec.paginate(multiNl, clientDictVersion = 1, pageBytes = 400)
        assertEquals(multiNl, mnP.pages.joinToString("") { RssDictCodec.decode(it.enc, it.text)!! })
    }
}
