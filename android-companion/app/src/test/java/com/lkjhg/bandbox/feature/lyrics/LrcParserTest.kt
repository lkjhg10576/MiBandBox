package com.lkjhg.bandbox.feature.lyrics

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.InputStreamReader

/**
 * 纯 JVM 单测：照抄 `plugin/bandbox-helper/test/lrc.test.mjs` 与
 * `tools/test-protocol.mjs` 的歌词解析向量。只依赖 JUnit4 + JDK 标准库。
 */
class LrcParserTest {

    // ---------- 时间轴剥离 ----------

    @Test
    fun `单个时间戳`() {
        val r = LrcParser.parseLrc("[00:12.00]第一行\n[00:15.30]第二行", null)
        assertTrue(r.ok)
        assertEquals(listOf("第一行", "第二行"), r.lines)
        assertEquals("line", r.format)
    }

    @Test
    fun `多个时间戳的同一行展开为多行`() {
        val r = LrcParser.parseLrc("[00:01.00][00:05.00]重复的词", null)
        assertEquals(listOf("重复的词", "重复的词"), r.lines)
        assertEquals("line", r.format)
    }

    @Test
    fun `增强 LRC 的逐字标签被去掉并拼接`() {
        val r = LrcParser.parseLrc("[00:01.00]<00:01.00>你<00:01.50>好<00:02.00>呀", null)
        assertEquals(listOf("你好呀"), r.lines)
        assertEquals("enhanced", r.format)
    }

    @Test
    fun `常规逐字歌词的行内时间标签被剥离`() {
        val r = LrcParser.parseLrc(
            "[00:00.000]浮[00:00.105]舟[00:00.210] - [00:00.315]铁[00:00.421]痕[00:00.526]电[00:00.631]台[00:00.736]-[00:00.841]MSR/",
            null,
        )
        assertTrue(r.ok)
        assertEquals(listOf("浮舟 - 铁痕电台-MSR/"), r.lines)
        assertEquals("word", r.format)
        assertTrue(r.hasTimestamp)
    }

    @Test
    fun `增强逐字歌词的逐字标签被剥离`() {
        val r = LrcParser.parseLrc(
            "[00:00.000] <00:00.000>浮<00:00.105>舟<00:00.210> - <00:00.315>铁<00:00.421>痕<00:00.526>电<00:00.631>台<00:00.736>-<00:00.841>MSR/",
            null,
        )
        assertEquals(listOf("浮舟 - 铁痕电台-MSR/"), r.lines)
        assertEquals("enhanced", r.format)
        assertTrue(r.hasTimestamp)
    }

    @Test
    fun `同一段歌词的逐行 逐字 增强逐字输出完全一致`() {
        val word = LrcParser.parseLrc(
            "[00:01.157]词[00:01.262] [00:01.367]Lyricist：[00:01.472]生[00:01.577]生[00:01.682]",
            null,
        )
        val enhanced = LrcParser.parseLrc(
            "[00:01.157] <00:01.157>词<00:01.262> <00:01.367>Lyricist：<00:01.472>生<00:01.577>生<00:01.682>",
            null,
        )
        val line = LrcParser.parseLrc("[00:01.157]词 Lyricist：生生", null)
        assertEquals(listOf("词 Lyricist：生生"), word.lines)
        assertEquals(word.lines, enhanced.lines)
        assertEquals(word.lines, line.lines)
        assertEquals("word", word.format)
        assertEquals("enhanced", enhanced.format)
        assertEquals("line", line.format)
    }

    @Test
    fun `逐字歌词保留英文单词之间的空格`() {
        val r = LrcParser.parseLrc("[00:02.313]Sound [00:02.418]Growth [00:02.523]Studios[00:02.628]", null)
        assertEquals(listOf("Sound Growth Studios"), r.lines)
    }

    @Test
    fun `逐字歌词末尾只有时间标签时不会丢行`() {
        val r = LrcParser.parseLrc("[00:01.000]一[00:02.000]\n[00:03.000]二[00:04.000]", null)
        assertEquals(listOf("一", "二"), r.lines)
    }

    @Test
    fun `增强逐字歌词无空格也能拼接`() {
        val r = LrcParser.parseLrc("[00:01.000]<00:01.000>你<00:01.500>好<00:02.000>", null)
        assertEquals(listOf("你好"), r.lines)
    }

    @Test
    fun `逐字与增强逐字标签可以混用`() {
        val r = LrcParser.parseLrc("[00:01.000]你[00:01.200]<00:01.400>好<00:02.000>", null)
        assertEquals(listOf("你好"), r.lines)
        assertEquals("enhanced", r.format)
    }

    @Test
    fun `非时间方括号原样保留`() {
        val r = LrcParser.parseLrc("[00:01.00][Chorus] 一起唱\n[00:02.00][Verse 1] 第一段", null)
        assertEquals(listOf("[Chorus] 一起唱", "[Verse 1] 第一段"), r.lines)
        assertEquals("line", r.format)
    }

    @Test
    fun `同一时间戳的多行参照歌词按文件顺序保留`() {
        val r = LrcParser.parseLrc("[00:01.00]Hello\n[00:01.00]你好\n[00:02.00]World", null)
        assertEquals(listOf("Hello", "你好", "World"), r.lines)
    }

    @Test
    fun `只有时间标签没有文本的行被丢弃`() {
        val r = LrcParser.parseLrc("[00:01.00]\n[00:02.00][00:02.50]", null)
        assertFalse(r.ok)
    }

    @Test
    fun `行首多个标签且行内仍有逐字标签时只输出一次`() {
        val r = LrcParser.parseLrc("[00:01.00][00:01.10]Hello[00:02.00]", null)
        assertEquals(listOf("Hello"), r.lines)
        assertEquals("word", r.format)
    }

    @Test
    fun `空行被丢弃`() {
        val r = LrcParser.parseLrc("[00:01.00]一\n\n\n[00:02.00]二\n   \n", null)
        assertEquals(listOf("一", "二"), r.lines)
    }

    @Test
    fun `行内空格保留`() {
        val r = LrcParser.parseLrc("[00:01.00]hello   world", null)
        assertEquals(listOf("hello   world"), r.lines)
    }

    @Test
    fun `无时间轴的纯文本按行保留`() {
        val r = LrcParser.parseLrc("第一行\n第二行\n第三行", null)
        assertTrue(r.ok)
        assertEquals(listOf("第一行", "第二行", "第三行"), r.lines)
        assertFalse(r.hasTimestamp)
        assertEquals("plain", r.format)
    }

    @Test
    fun `空文件返回失败`() {
        val r = LrcParser.parseLrc("", null)
        assertFalse(r.ok)
        assertTrue(r.reason!!.contains("没有可用的歌词行"))
    }

    @Test
    fun `只有时间轴没有文本时返回失败`() {
        val r = LrcParser.parseLrc("[00:01.00]\n[00:02.00]", null)
        assertFalse(r.ok)
    }

    @Test
    fun `1000 行大文件`() {
        val lines = (0 until 1000).map {
            "[00:" + (it % 60).toString().padStart(2, '0') + "." + (it % 100).toString().padStart(2, '0') + "]第" + it + "行"
        }
        val r = LrcParser.parseLrc(lines.joinToString("\n"), null)
        assertTrue(r.ok)
        assertEquals(1000, r.lines.size)
        assertEquals("第0行", r.lines.first())
        assertEquals("第999行", r.lines.last())
    }

    // ---------- 元数据 / 标题 ----------

    @Test
    fun `ti 标签作为标题 优先于文件名`() {
        val r = LrcParser.parseLrc("[ti:起风了]\n[ar:买辣椒也用券]\n[00:01.00]歌词", "song.lrc")
        assertEquals("起风了", r.title)
        assertEquals(listOf("歌词"), r.lines)
    }

    @Test
    fun `缺少 ti 标签时用文件名`() {
        val r = LrcParser.parseLrc("[00:01.00]歌词", "my-song.lrc")
        assertEquals("my-song", r.title)
    }

    @Test
    fun `元数据标签全部丢弃`() {
        val r = LrcParser.parseLrc("[ar:A]\n[al:B]\n[by:C]\n[length:03:20]\n[offset:+200]\n[00:01.00]歌词", null)
        assertEquals(listOf("歌词"), r.lines)
        assertEquals("", r.title)
    }

    @Test
    fun `第一个非空 ti 生效`() {
        val r = LrcParser.parseLrc("[ti:]\n[ti:第二个]\n[00:01.00]歌词", "file.lrc")
        assertEquals("第二个", r.title)
    }

    // ---------- 编码 ----------

    @Test
    fun `GBK 编码的 LRC 能正确解码`() {
        val gbk = hexBytes(0xd6, 0xd0, 0xce, 0xc4, 0xb8, 0xe8, 0xb4, 0xca)
        val r = LrcParser.parseBytes(gbk, "x.lrc")
        assertTrue(r.ok)
        assertEquals(listOf("中文歌词"), r.lines)
        assertEquals("GB18030", r.encoding)
    }

    @Test
    fun `GBK 编码且带时间轴`() {
        val gbk = hexBytes(
            0x5b, 0x30, 0x30, 0x3a, 0x30, 0x31, 0x2e, 0x30, 0x30, 0x5d,
            0xd6, 0xd0, 0xce, 0xc4, 0xb8, 0xe8, 0xb4, 0xca,
        )
        val r = LrcParser.parseBytes(gbk, "x.lrc")
        assertTrue(r.ok)
        assertEquals(listOf("中文歌词"), r.lines)
        assertEquals("GB18030", r.encoding)
    }

    @Test
    fun `UTF-8 BOM 被去掉`() {
        val bytes = hexBytes(
            0xef, 0xbb, 0xbf,
            0x5b, 0x30, 0x30, 0x3a, 0x30, 0x31, 0x2e, 0x30, 0x30, 0x5d,
            0xe4, 0xb8, 0xad, 0xe6, 0x96, 0x87,
        )
        val r = LrcParser.parseBytes(bytes, "x.lrc")
        assertEquals(listOf("中文"), r.lines)
        assertEquals("UTF-8", r.encoding)
    }

    @Test
    fun `严格 UTF-8 编码标签为 UTF-8`() {
        val bytes = "[00:01.00]中文".toByteArray(Charsets.UTF_8)
        assertEquals("UTF-8", LrcParser.parseBytes(bytes, "x.lrc").encoding)
    }

    @Test
    fun `CRLF 换行被正确处理`() {
        val r = LrcParser.parseLrc("[00:01.00]一\r\n[00:02.00]二\r\n", null)
        assertEquals(listOf("一", "二"), r.lines)
    }

    @Test
    fun `decodeText 对空输入返回空串`() {
        assertEquals("", LrcParser.decodeText(null).text)
        assertEquals("", LrcParser.decodeText(ByteArray(0)).text)
    }

    // ---------- 标题来源 ----------

    @Test
    fun `titleFromFileName 去掉扩展名`() {
        assertEquals("a", LrcParser.titleFromFileName("a.lrc"))
        assertEquals("a.b", LrcParser.titleFromFileName("a.b.lrc"))
        assertEquals("", LrcParser.titleFromFileName(""))
        assertEquals("", LrcParser.titleFromFileName(null))
    }

    @Test
    fun `pickTitle 优先 ti`() {
        val parsed = LrcParser.parseLrc("[ti:起风了]\n[00:01.00]词", "song.lrc")
        assertEquals("起风了", LrcParser.pickTitle(parsed, "song.lrc"))
    }

    @Test
    fun `pickTitle 回落文件名`() {
        val parsed = LrcParser.parseLrc("[00:01.00]词", "my-song.lrc")
        assertEquals("my-song", LrcParser.pickTitle(parsed, "my-song.lrc"))
    }

    @Test
    fun `pickTitle 对 URI 形态文件名取首行前 30 字`() {
        val firstLine = "字".repeat(40)
        val parsed = LrcParser.parseLrc("[00:01.00]$firstLine", "audio%3A1000012345")
        assertEquals(30, LrcParser.pickTitle(parsed, "audio%3A1000012345").length)
        assertEquals("字".repeat(30), LrcParser.pickTitle(parsed, "audio%3A1000012345"))
    }

    @Test
    fun `pickTitle 全空回落未命名`() {
        val parsed = LrcParser.parseLrc("[00:01.00]词", "")
        assertEquals("未命名", LrcParser.pickTitle(parsed, ""))
    }

    private fun hexBytes(vararg values: Int): ByteArray =
        ByteArray(values.size) { i -> values[i].toByte() }

    // ---------- 时间轴、逐字、语种与双语配对（共享向量） ----------

    @Test
    fun `parseTimeTagMs 解析常见时间标签与非法输入`() {
        assertEquals(1500L, LrcParser.parseTimeTagMs("[00:01.50]"))
        assertEquals(62123L, LrcParser.parseTimeTagMs("[01:02.123]"))
        assertEquals(5200L, LrcParser.parseTimeTagMs("<00:05.2>"))
        assertEquals(120000L, LrcParser.parseTimeTagMs("[02:00]"))
        assertEquals(-1L, LrcParser.parseTimeTagMs("bad"))
    }

    @Test
    fun `isChinese 区分中文、日文假名汉字与韩文谚文`() {
        assertTrue(LrcParser.isChinese("你好世界"))
        assertTrue(LrcParser.isChinese("浮舟 - 铁痕电台-MSR/"))
        assertFalse(LrcParser.isChinese("Hello world"))
        assertFalse(LrcParser.isChinese("僕は君が好き"))
        assertFalse(LrcParser.isChinese("夜明け"))
        assertFalse(LrcParser.isChinese("사랑해요"))
        assertFalse(LrcParser.isChinese("--- ♪"))
    }

    @Test
    fun `共享向量：时间轴与双语配对和插件端完全一致`() {
        val stream = javaClass.classLoader!!.getResourceAsStream("lyrics-timing-vectors.json")
        assertNotNull("找不到共享测试向量 lyrics-timing-vectors.json", stream)
        val root = InputStreamReader(stream!!, Charsets.UTF_8).use { JsonParser.parseReader(it).asJsonObject }
        val vectors = root.getAsJsonArray("vectors")
        assertTrue(vectors.size() > 0)

        for (el in vectors) {
            val v = el.asJsonObject
            val name = v.get("name").asString
            val lrc = v.get("lrc").asString
            val wantLines = v.getAsJsonArray("lines").map { it.asString }
            val wantFormat = v.get("format").asString
            val wantHasTs = v.get("hasTimestamp").asBoolean
            val wantLt = v.getAsJsonArray("lt").map { it.asLong }
            val wantCt = v.getAsJsonArray("ct").map { row -> row.asJsonArray.map { it.asLong } }
            val wantPair = v.getAsJsonArray("pair").map { p ->
                val a = p.asJsonArray
                a[0].asInt to a[1].asInt
            }

            val r = LrcParser.parseLrc(lrc, null)
            assertTrue("$name parse failed", r.ok)
            assertEquals("$name lines", wantLines, r.lines)
            assertEquals("$name format", wantFormat, r.format)
            assertEquals("$name hasTimestamp", wantHasTs, r.hasTimestamp)
            assertEquals("$name timing size", r.lines.size, r.timing.size)

            val lt = r.timing.map { it.t }
            assertEquals("$name lt", wantLt, lt)
            val ct = LrcParser.buildCharTiming(r.lines, r.timing)
            assertEquals("$name ct", wantCt, ct)
            val pairs = LrcParser.buildPairs(r.lines, lt)
            assertEquals("$name pair", wantPair, pairs)
        }
    }

    @Test
    fun `withoutTranslation 移除翻译行并保留逐字时间，explicitPairs 跳过配对行计算行尾`() {
        val parsed = LrcParser.Parsed(
            ok = true,
            title = "Test",
            lines = listOf("約束", "约定", "終わり"),
            hasTimestamp = true,
            format = "word",
            timing = listOf(
                LrcParser.LineTiming(1000L, listOf(LrcParser.WordTiming(1000L, "約"), LrcParser.WordTiming(1500L, "束"))),
                LrcParser.LineTiming(1000L),
                LrcParser.LineTiming(4000L, listOf(LrcParser.WordTiming(4000L, "終"), LrcParser.WordTiming(4500L, "わり"))),
            ),
            pairs = listOf(0 to 1),
        )
        val ct = LrcParser.buildCharTiming(parsed.lines, parsed.timing, useDurations = false, explicitPairs = parsed.pairs)
        assertEquals(listOf(1000L, 1500L), ct[0])
        assertTrue(ct[1].isEmpty())

        val origOnly = LrcParser.withoutTranslation(parsed)
        assertEquals(listOf("約束", "終わり"), origOnly.lines)
        assertEquals(listOf(1000L, 4000L), origOnly.timing.map { it.t })
        assertTrue(origOnly.pairs!!.isEmpty())
    }
}
