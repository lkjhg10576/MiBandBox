package com.lkjhg.bandbox.feature.lyrics

import com.google.gson.JsonParser
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.Base64

class OnlineLyricsTest {
    private val qq = OnlineSong(LyricsSource.QQ, 42, "标题", "甲", "专辑", 99)
    private val ne = qq.copy(source = LyricsSource.NETEASE)

    @Test
    fun neteaseSearchAndYrcPreserveAbsoluteWordTimesAndPunctuation() = runBlocking {
        val client = MusicLyricsClient { req ->
            when {
                req.url.endsWith("cloudsearch/pc") -> {
                    assertTrue(req.body!!.contains("s=A%26B+%E7%94%B2&type=1"))
                    """{"code":200,"result":{"songs":[{"id":42,"name":"标题","ar":[{"name":"甲"}],"al":{"name":"专辑"},"dt":99000},null,{"name":"missing id"}]}}"""
                }
                else -> {
                    assertTrue(req.url.endsWith("song/lyric/v1"))
                    assertTrue(req.body!!.contains("id=42&"))
                    assertTrue(req.body.contains("yv=-1"))
                    """{"code":200,"yrc":{"lyric":"{\"t\":0}\n[4000,300](4000,300,0)尾\n[1000,2400](1100,300,0)A😀 (2600,300,0)(乙)"},"lrc":{"lyric":"[00:01]备用"}}"""
                }
            }
        }
        assertEquals(listOf(ne), client.search(ne.source, "  A&B 甲 "))
        val parsed = client.fetch(ne)!!
        assertEquals(listOf("A😀 (乙)", "尾"), parsed.lines)
        assertEquals(listOf(1000L, 4000L), parsed.timing.map { it.t })
        assertEquals("enhanced", parsed.format)
        val enhanced = LrcParser.buildCharTiming(parsed.lines, parsed.timing)
        assertEquals(listOf(1100L, 1200L, 1300L, 2600L, 2700L, 2800L), enhanced[0])
        val word = LrcParser.buildCharTiming(parsed.lines, parsed.timing, useDurations = false)
        assertEquals(listOf(1100L, 1600L, 2100L), word[0].take(3))
    }

    @Test
    fun qqWebSearchAndEncryptedQrc() = runBlocking {
        // Encrypted, zlib-compressed synthetic Lyric_1 XML containing AB, &amp; and 丙.
        val cipher = "c90db2e3f6940a43538b45865eb6753863c981f936a71a093b450246d48b65f0" +
            "372861fce185b0a2649aa6f2420b000d1ca2fb713cd2d584725a5168933536fb" +
            "8ebcb1c3ac5421a94072724094829f7a"
        val client = MusicLyricsClient { req ->
            if (req.body == null) {
                assertTrue(req.url.contains("w=A%2BB&"))
                assertEquals("https://y.qq.com/", req.referer)
                """{"code":0,"data":{"song":{"list":[{"songid":42,"songname":"标题","albumname":"专辑","singer":[{"name":"甲"}],"interval":99}]}}}"""
            } else {
                val message = JsonParser.parseString(req.body).asJsonObject.getAsJsonObject("req_0")
                assertEquals("GetPlayLyricInfo", message.get("method").asString)
                val params = message.getAsJsonObject("param")
                assertEquals(42L, params.get("songID").asLong)
                assertEquals("甲", Base64.getDecoder().decode(params.get("singerName").asString).toString(Charsets.UTF_8))
                assertEquals(1, params.get("qrc").asInt)
                """{"code":0,"req_0":{"code":0,"data":{"lyric":"$cipher"}}}"""
            }
        }
        assertEquals(listOf(qq), client.search(qq.source, "A+B"))
        val result = client.fetch(qq)!!
        assertEquals(listOf("AB&丙"), result.lines)
        assertEquals(listOf(500L, 600L, 800L, 900L), LrcParser.buildCharTiming(result.lines, result.timing).single())
    }

    @Test
    fun qqSearchTriesRemainingEndpointsAndDeduplicatesVersions() = runBlocking {
        var calls = 0
        val client = MusicLyricsClient { req ->
            when (++calls) {
                1 -> throw IOException()
                2 -> """{"code":0,"req_0":{"code":2001}}"""
                else -> {
                    assertTrue(req.body!!.contains("DoSearchForQQMusicDesktop"))
                    """{"code":0,"req_0":{"code":0,"data":{"body":{"song":{"list":[
                        {"id":1,"title":"A","grp":[{"id":2,"title":"B"}]},{"id":2,"title":"B"}]}}}}}"""
                }
            }
        }
        assertEquals(listOf(1L, 2L), client.search(qq.source, "A").map { it.id })
        assertEquals(3, calls)
    }

    @Test
    fun missingRichLyricsFallBackToSortedLrcWithoutMetadata() = runBlocking {
        val lrc = "[ti:ignored]\n[00:09.00][00:02.100]乙\n[00:01.00]甲"
        val base64 = Base64.getEncoder().encodeToString(lrc.toByteArray())
        assertEquals(lrc, QrcDecoder.decode(lrc))
        val parsed = OnlineLyricsParser.parse(qq, QrcDecoder.decode(base64))!!
        assertEquals(parsed, OnlineLyricsParser.parse(ne, "{credits}", lrc))
        assertEquals(listOf(1000L, 2100L, 9000L), parsed.timing.map { it.t })
        assertEquals(listOf("甲", "乙", "乙"), parsed.lines)
        assertEquals("line", parsed.format)
        val client = MusicLyricsClient { """{"code":200,"nolyric":true}""" }
        assertNull(client.fetch(ne))
        assertNull(OnlineLyricsParser.parse(ne, "{broken}", "[00:00]纯音乐，请欣赏"))
        assertNull(OnlineLyricsParser.parse(qq, "<html>failure</html>"))
    }

    @Test
    fun networkFailuresAndInvalidResponsesAreNotSearchResults() {
        val failed = MusicLyricsClient { throw IOException() }
        assertThrows(IOException::class.java) { runBlocking { failed.search(qq.source, "test") } }
        assertThrows(IOException::class.java) { runBlocking { failed.search(ne.source, "test") } }
        assertThrows(IllegalArgumentException::class.java) { QrcDecoder.decode("abc123") }
        assertThrows(IOException::class.java) { ByteArray(100).inputStream().readLyricsBytes(50) }
        assertTrue(runBlocking { failed.search(ne.source, "   ") }.isEmpty())
    }

    @Test
    fun qrcXmlEscapesAndSpacesStayAligned() {
        val raw = """<Lyric_1 LyricType="1" LyricContent="[10,700]我(10,90) (100,30)&#x1F600;(150,120)!(300,50)&#10;[800,300]末行"/>"""
        val parsed = OnlineLyricsParser.parse(qq, raw)!!
        assertEquals(listOf("我 😀!", "末行"), parsed.lines)
        assertEquals(listOf(10L, 100L, 150L, 300L), LrcParser.buildCharTiming(parsed.lines, parsed.timing).first())
        assertFalse(parsed.lines.any { it.contains("LyricContent") })
    }

    @Test
    fun invalidWordOrderKeepsTheTextAndUsesLineTiming() {
        val parsed = OnlineLyricsParser.parse(ne, "[1000,900](1200,150,0)甲(1100,150,0)乙")!!
        assertEquals(listOf("甲乙"), parsed.lines)
        assertEquals("line", parsed.format)
        assertEquals(listOf(1000L), parsed.timing.map { it.t })
        assertNull(OnlineLyricsParser.parse(qq, "[0,400]纯音乐，请欣赏"))
    }

    @Test
    fun neteaseYrcMergesYtlrcAndFallsBackToTlyricWithoutStealingNextLine() = runBlocking {
        val foreignNe = OnlineSong(LyricsSource.NETEASE, 77, "Faded", "Alan Walker", "Different World", 212)
        val client = MusicLyricsClient { req ->
            when {
                req.url.endsWith("song/lyric/v1") -> """{
                    "code": 200,
                    "yrc": {"lyric": "{\"t\":0,\"c\":[{\"tx\":\"作词: Alan\"}]}\n[1000,1500](1000,400,0)Hello (1400,500,0)world\n[4000,2000](4000,500,0)Good (4500,500,0)night"},
                    "ytlrc": {"lyric": "[by:Translator]\n[00:01.000]你好世界\n[00:04.000]晚安"},
                    "lrc": {"lyric": "[00:01.000]Hello world\n[00:04.000]Good night"},
                    "tlyric": {"lyric": "[00:01.000]旧译文"}
                }"""
                else -> throw AssertionError("Unexpected url: ${req.url}")
            }
        }
        val parsed = client.fetch(foreignNe)!!
        assertEquals(listOf("Hello world", "你好世界", "Good night", "晚安"), parsed.lines)
        assertEquals(listOf(0 to 1, 2 to 3), parsed.pairs)
        assertEquals("enhanced", parsed.format)
        val ct = LrcParser.buildCharTiming(parsed.lines, parsed.timing, explicitPairs = parsed.pairs)
        assertEquals(11, ct[0].size)
        assertTrue(ct[1].isEmpty())
        assertEquals(10, ct[2].size)
        assertTrue(ct[3].isEmpty())

        // ytlrc 缺失时回退 tlyric，且跳过未翻译行不误抢下一句翻译
        val fallback = OnlineLyricsParser.parse(
            foreignNe,
            rich = "[1000,500](1000,500,0)Intro\n[1700,1500](1700,400,0)Dream (2100,500,0)on",
            lrcTrans = "[00:02.300]继续追梦",
        )!!
        assertEquals(listOf("Intro", "Dream on", "继续追梦"), fallback.lines)
        assertEquals(listOf(1 to 2), fallback.pairs)
    }

    @Test
    fun neteaseLrcMergesMultiTimestampTlyricAndKeepsPureKanjiJapanesePair() {
        val jpNe = OnlineSong(LyricsSource.NETEASE, 88, "Lemon", "米津玄師", "Lemon", 256)
        val parsed = OnlineLyricsParser.parse(
            jpNe,
            rich = "",
            lrc = "[00:01.00]夢ならば\n[00:05.00][00:15.00]約束",
            lrcTrans = "[00:01.00]如果只是梦\n[00:05.00][00:15.00]约定",
        )!!
        assertEquals(listOf("夢ならば", "如果只是梦", "約束", "约定", "約束", "约定"), parsed.lines)
        assertEquals(listOf(0 to 1, 2 to 3, 4 to 5), parsed.pairs)
    }

    @Test
    fun qqFetchRequestsAndDecodesTransSkippingPlaceholdersAndKanaTags() = runBlocking {
        val foreignQq = OnlineSong(LyricsSource.QQ, 99, "Shape of You", "Ed Sheeran", "÷", 233)
        val qrcXml = """<Lyric_1 LyricType="1" LyricContent="[0,500]Shape(0,500)&#10;[9551,2000]The (9551,400)club(9951,600)"/>"""
        val transLrc = "[ti:Shape of You]\n[kana:1xxx]\n[00:00.00]//\n[00:09.55]俱乐部不是最佳去处\n"
        val encodedTrans = Base64.getEncoder().encodeToString(transLrc.toByteArray())
        val client = MusicLyricsClient { req ->
            val params = JsonParser.parseString(req.body).asJsonObject
                .getAsJsonObject("req_0").getAsJsonObject("param")
            assertEquals(1, params.get("trans").asInt)
            assertEquals(0, params.get("trans_t").asInt)
            """{"code":0,"req_0":{"code":0,"data":{"lyric":${JsonParser.parseString("\"" + qrcXml.replace("\"", "\\\"") + "\"")},"trans":"$encodedTrans"}}}"""
        }
        val parsed = client.fetch(foreignQq)!!
        assertEquals(listOf("Shape", "The club", "俱乐部不是最佳去处"), parsed.lines)
        assertEquals(listOf(1 to 2), parsed.pairs)

        // 翻译载荷损坏时不阻断原歌词解析
        val badTransClient = MusicLyricsClient {
            """{"code":0,"req_0":{"code":0,"data":{"lyric":"[0,500]Hello(0,500)","trans":"abc123"}}}"""
        }
        val fallback = badTransClient.fetch(foreignQq)!!
        assertEquals(listOf("Hello"), fallback.lines)
        assertNull(fallback.pairs)
    }

    @Test
    fun chineseLyricsDoNotAttachExtraneousTranslation() {
        val cnSong = OnlineSong(LyricsSource.NETEASE, 12, "稻香", "周杰伦", "魔杰座", 223)
        val parsed = OnlineLyricsParser.parse(
            cnSong,
            rich = "",
            lrc = "[00:01.00]还记得你说家是唯一的城堡\n[00:05.00]随着稻香河流继续奔跑",
            lrcTrans = "[00:01.00]Remember you said home is the only castle\n[00:05.00]Keep running with the rice fragrance",
        )!!
        assertEquals(listOf("还记得你说家是唯一的城堡", "随着稻香河流继续奔跑"), parsed.lines)
        assertNull(parsed.pairs)
    }

    @Test
    fun findTranslationSearchesOtherProviderRespectingDurationAndAligns() = runBlocking {
        val neSong = OnlineSong(LyricsSource.NETEASE, 501, "Starlight", "Muse", "Black Holes", 240)
        val original = OnlineLyricsParser.parse(
            neSong,
            rich = "[1000,1500](1000,500,0)Hold (1500,500,0)you\n[5000,1500](5000,500,0)Far (5500,500,0)away",
        )!!
        assertNull(original.pairs)

        val client = MusicLyricsClient { req ->
            when {
                req.url.contains("search_for_qq_cp") -> {
                    """{"code":0,"data":{"song":{"list":[
                        {"songid":701,"songname":"Starlight (Extended Remix)","singer":[{"name":"Muse"}],"interval":360},
                        {"songid":702,"songname":"Starlight","singer":[{"name":"Muse"}],"interval":241}
                    ]}}}"""
                }
                req.url.contains("musicu.fcg") -> {
                    val params = JsonParser.parseString(req.body).asJsonObject
                        .getAsJsonObject("req_0").getAsJsonObject("param")
                    assertEquals(702L, params.get("songID").asLong)
                    val lrc = Base64.getEncoder().encodeToString("[00:01.20]Hold you\n[00:05.10]Far away".toByteArray())
                    val tr = Base64.getEncoder().encodeToString("[00:01.20]拥抱你\n[00:05.10]在远方".toByteArray())
                    """{"code":0,"req_0":{"code":0,"data":{"lyric":"$lrc","trans":"$tr"}}}"""
                }
                else -> throw AssertionError("Unexpected url: ${req.url}")
            }
        }

        val match = client.findTranslation(neSong, original)!!
        assertEquals(LyricsSource.QQ, match.source)
        assertEquals(listOf("Hold you", "拥抱你", "Far away", "在远方"), match.parsed.lines)
        assertEquals(listOf(0 to 1, 2 to 3), match.parsed.pairs)
        assertEquals("enhanced", match.parsed.format)
    }
}
