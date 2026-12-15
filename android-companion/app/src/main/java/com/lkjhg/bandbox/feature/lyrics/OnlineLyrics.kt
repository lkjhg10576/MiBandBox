package com.lkjhg.bandbox.feature.lyrics

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.Instant
import java.time.ZoneOffset
import java.util.Base64
import kotlin.random.Random

enum class LyricsSource(val label: String) {
    NETEASE("网易云音乐"), QQ("QQ音乐"),
}

data class OnlineSong(
    val source: LyricsSource,
    val id: Long,
    val title: String,
    val artist: String,
    val album: String,
    val seconds: Int,
    val coverUrl: String = "",
    val releaseDate: String = "",
)

data class TranslationMatch(
    val source: LyricsSource,
    val parsed: LrcParser.Parsed,
)

interface OnlineLyrics {
    suspend fun search(source: LyricsSource, query: String): List<OnlineSong>
    suspend fun fetch(song: OnlineSong): LrcParser.Parsed?
    suspend fun findTranslation(song: OnlineSong, original: LrcParser.Parsed): TranslationMatch? = null
}

internal data class LyricsRequest(
    val url: String,
    val referer: String,
    val body: String? = null,
    val json: Boolean = false,
)

/** Bound both HTTP bodies and uncompressed lyrics, including responses with no Content-Length. */
internal fun InputStream.readLyricsBytes(limit: Int = 2 * 1024 * 1024): ByteArray {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val count = read(buffer)
        if (count < 0) return out.toByteArray()
        if (out.size() + count > limit) throw IOException("响应过大")
        out.write(buffer, 0, count)
    }
}

internal fun requestBytes(request: LyricsRequest, limit: Int): ByteArray {
    val connection = URL(request.url).openConnection() as HttpURLConnection
    try {
        connection.connectTimeout = 6000
        connection.readTimeout = 9000
        connection.instanceFollowRedirects = false
        connection.useCaches = false
        connection.setRequestProperty("User-Agent", "Mozilla/5.0")
        connection.setRequestProperty("Referer", request.referer)
        request.body?.let { body ->
            connection.requestMethod = "POST"
            connection.doOutput = true
            val type = if (request.json) "application/json" else "application/x-www-form-urlencoded"
            connection.setRequestProperty("Content-Type", "$type; charset=utf-8")
            connection.outputStream.use { it.write(body.toByteArray()) }
        }
        if (connection.responseCode !in 200..299) throw IOException("HTTP ${connection.responseCode}")
        return connection.inputStream.use { it.readLyricsBytes(limit) }
    } finally {
        connection.disconnect()
    }
}

private fun requestText(request: LyricsRequest) = requestBytes(request, 2 * 1024 * 1024).toString(Charsets.UTF_8)

/** Only the selected provider sees the query. No account, device identifiers or persistent cookies. */
internal class MusicLyricsClient(
    private val request: (LyricsRequest) -> String = ::requestText,
) : OnlineLyrics {
    private val gson = Gson()

    private fun read(req: LyricsRequest, success: Int): JsonObject {
        val root = JsonParser.parseString(request(req)).asJsonObject
        if (root.int("code") != success) throw IOException("歌词源返回异常")
        return root
    }

    private fun netease(path: String, form: String) =
        read(LyricsRequest("https://music.163.com/api/$path", "https://music.163.com/", form), 200)

    private fun musicu(module: String, method: String, param: Map<String, Any>, desktop: Boolean = false): JsonObject {
        val comm = if (desktop) mapOf("ct" to "19", "cv" to "1873", "uin" to "0") else mapOf(
            "ct" to "11", "cv" to "1003006", "v" to "1003006", "os_ver" to "15",
            "phonetype" to "24122RKC7C", "tmeAppID" to "qqmusiclight", "nettype" to "NETWORK_WIFI",
        )
        val body = gson.toJson(mapOf(
            "comm" to comm,
            "req_0" to mapOf("module" to module, "method" to method, "param" to param),
        ))
        val host = if (desktop) "shu6" else "u"
        val req = LyricsRequest("https://$host.y.qq.com/cgi-bin/musicu.fcg", QQ_REFERER, body, json = true)
        val result = read(req, 0).obj("req_0")
        if (result?.int("code") != 0) throw IOException("QQ音乐请求失败")
        return result.obj("data") ?: throw IOException("QQ音乐响应不完整")
    }

    override suspend fun search(source: LyricsSource, query: String): List<OnlineSong> = withContext(Dispatchers.IO) {
        val keyword = query.trim()
        if (keyword.isEmpty()) return@withContext emptyList()
        val encoded = URLEncoder.encode(keyword, "UTF-8")
        when (source) {
            LyricsSource.NETEASE -> {
                // Lyrico's cloudsearch fallback and the non-EAPI lyric endpoint both work without registration.
                val result = netease("cloudsearch/pc", "s=$encoded&type=1&offset=0&limit=20").obj("result")
                    ?: throw IOException("网易云音乐响应不完整")
                songs(source, result.array("songs"))
            }
            LyricsSource.QQ -> searchQq(keyword, encoded)
        }
    }

    private suspend fun searchQq(query: String, encoded: String): List<OnlineSong> {
        val params = mapOf("query" to query, "search_type" to 0, "page_num" to 1, "num_per_page" to 20, "grp" to 1)
        val lite = params + mapOf(
            "search_id" to Random.nextLong(10000000000000000L, 90000000000000000L).toString(),
            "remoteplace" to "search.android.keyboard", "highlight" to 0, "nqc_flag" to 0, "page_id" to 1,
        )
        // Web search first. Some networks return code 2001 for both MusicU search methods.
        val attempts = listOf(
            {
                val url = "https://c.y.qq.com/soso/fcgi-bin/search_for_qq_cp?format=json&aggr=1&w=$encoded&n=20&p=1"
                read(LyricsRequest(url, QQ_REFERER), 0).obj("data")?.obj("song")?.array("list")
            },
            { musicu("music.search.SearchCgiService", "DoSearchForQQMusicLite", lite).songList() },
            { musicu("music.search.SearchCgiService", "DoSearchForQQMusicDesktop", params, desktop = true).songList() },
        )
        var validResponse = false
        for (attempt in attempts) {
            currentCoroutineContext().ensureActive()
            val items = try {
                attempt() ?: continue
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                continue
            }
            validResponse = true
            val matches = songs(LyricsSource.QQ, items)
            if (matches.isNotEmpty()) return matches
        }
        if (!validResponse) throw IOException("QQ音乐搜索不可用")
        return emptyList()
    }

    private fun JsonObject.songList(): JsonArray? {
        val body = obj("body") ?: return null
        return body.array("item_song") ?: body.obj("song")?.array("list")
    }

    private fun songs(source: LyricsSource, rows: JsonArray?): List<OnlineSong> {
        val result = linkedMapOf<Long, OnlineSong>()
        for (item in rows.objects()) {
            val versions = sequenceOf(item) + item.array("grp").objects()
            for (song in versions) {
                val id = song.text("id", "songid").toLongOrNull() ?: continue
                val title = song.text("title", "songname", "name")
                if (id <= 0 || id in result || title.isBlank()) continue
                val artists = song.array("ar") ?: song.array("artists") ?: song.array("singer")
                val artist = artists.objects().map { it.text("name") }.filter(String::isNotBlank).joinToString(" / ")
                val info = song.obj("al") ?: song.obj("album")
                val album = info?.text("name") ?: song.text("albumname")
                // Lyrico-Plugins: NetEase al.picUrl, QQ T002 by album MID (web and MusicU).
                val cover = when (source) {
                    LyricsSource.NETEASE -> info?.text("picUrl").orEmpty().replaceFirst("http://", "https://")
                        .takeIf { NETEASE_COVER.matches(it) }.orEmpty()
                    LyricsSource.QQ -> {
                        val mid = info?.text("mid").orEmpty().ifBlank { song.text("albummid") }
                        if (ALBUM_MID.matches(mid)) "https://y.gtimg.cn/music/photo_new/T002R1200x1200M000$mid.jpg" else ""
                    }
                }
                val seconds = song.int("interval") ?: ((song.int("dt") ?: song.int("duration") ?: 0) / 1000)
                result[id] = OnlineSong(source, id, title, artist, album, seconds, cover, song.releaseDate(info))
            }
        }
        return result.values.toList()
    }

    private fun JsonObject.releaseDate(album: JsonObject?): String {
        text("time_public").takeIf { DATE.matches(it) }?.let { return it }
        val millis = sequenceOf(text("publishTime", "publishTimeMs"), album?.text("publishTime", "publishTimeMs"))
            .mapNotNull { it?.toLongOrNull() }.firstOrNull { it in 1..9_999_999_999_999L }
            ?: text("pubtime").toLongOrNull()?.takeIf { it in 1..9_999_999_999L }?.times(1000) ?: return ""
        return Instant.ofEpochMilli(millis).atOffset(ZoneOffset.ofHours(8)).toLocalDate().toString()
    }

    override suspend fun fetch(song: OnlineSong): LrcParser.Parsed? = withContext(Dispatchers.IO) {
        when (song.source) {
            LyricsSource.NETEASE -> {
                val params = "id=${song.id}&lv=-1&tv=-1&rv=-1&yv=-1"
                val root = try {
                    netease("song/lyric/v1", params)
                } catch (_: IOException) {
                    currentCoroutineContext().ensureActive()
                    netease("song/lyric", params)
                }
                if (root.text("nolyric") == "true" || root.text("uncollected") == "true") return@withContext null
                OnlineLyricsParser.parse(
                    song,
                    rich = root.obj("yrc")?.text("lyric").orEmpty(),
                    lrc = root.obj("lrc")?.text("lyric").orEmpty(),
                    richTrans = root.obj("ytlrc")?.text("lyric").orEmpty(),
                    lrcTrans = root.obj("tlyric")?.text("lyric").orEmpty(),
                )
            }
            LyricsSource.QQ -> {
                fun encode(value: String) = Base64.getEncoder().encodeToString(value.toByteArray())
                val params = mapOf(
                    "songID" to song.id, "songName" to encode(song.title), "singerName" to encode(song.artist),
                    "albumName" to encode(song.album), "interval" to song.seconds, "crypt" to 1,
                    "qrc" to 1, "trans" to 1, "lrc_t" to 0, "qrc_t" to 0, "trans_t" to 0,
                    "cv" to 2111, "ct" to 19, "type" to 0,
                )
                val data = musicu("music.musichallSong.PlayLyricInfo", "GetPlayLyricInfo", params)
                val lyric = QrcDecoder.decode(data.text("lyric"))
                val transRaw = data.text("trans")
                val trans = if (transRaw.isNotEmpty()) {
                    try {
                        QrcDecoder.decode(transRaw)
                    } catch (_: Exception) {
                        ""
                    }
                } else ""
                OnlineLyricsParser.parse(song, lyric, richTrans = trans, lrcTrans = trans)
            }
        }
    }

    override suspend fun findTranslation(
        song: OnlineSong,
        original: LrcParser.Parsed,
    ): TranslationMatch? = withContext(Dispatchers.IO) {
        if (!original.hasTimestamp || !OnlineLyricsParser.isForeignLyrics(original.lines)) return@withContext null
        val otherSource = if (song.source == LyricsSource.NETEASE) LyricsSource.QQ else LyricsSource.NETEASE
        val cleanTitle = stripParens(song.title).ifBlank { song.title }
        val primaryArtist = song.artist.substringBefore(" /").trim()
        val query = listOf(cleanTitle, primaryArtist).filter { it.isNotBlank() }.joinToString(" ")
        if (query.isBlank()) return@withContext null

        val candidates = search(otherSource, query)
        val ranked = rankCandidates(song, candidates)
        val minRequired = minOf(3, maxOf(1, original.lines.size / 2))

        for (candidate in ranked.take(2)) {
            currentCoroutineContext().ensureActive()
            val candidateParsed = try {
                fetch(candidate) ?: continue
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                continue
            }
            val pairs = candidateParsed.pairs ?: LrcParser.buildPairs(
                candidateParsed.lines,
                candidateParsed.timing.map { it.t },
            )
            if (pairs.isEmpty()) continue
            val entries = pairs.mapNotNull { (mainIdx, subIdx) ->
                val t = candidateParsed.timing.getOrNull(mainIdx)?.t ?: -1L
                val text = candidateParsed.lines.getOrNull(subIdx)?.trim().orEmpty()
                if (t >= 0L && text.isNotEmpty()) t to text else null
            }.sortedBy { it.first }
            if (entries.isEmpty()) continue
            val merged = OnlineLyricsParser.mergeTranslation(original, entries, toleranceMs = 1000L)
            val matched = merged.pairs?.size ?: 0
            if (matched >= minRequired) {
                return@withContext TranslationMatch(otherSource, merged)
            }
        }
        null
    }

    private fun rankCandidates(target: OnlineSong, candidates: List<OnlineSong>): List<OnlineSong> {
        val targetTitle = normalizeName(stripParens(target.title).ifBlank { target.title })
        val targetArtist = normalizeName(target.artist.substringBefore(" /"))
        val targetSpecial = SPECIAL_VERSION.containsMatchIn(target.title)
        return candidates
            .filter { cand ->
                target.seconds <= 0 || cand.seconds <= 0 || kotlin.math.abs(cand.seconds - target.seconds) <= 8
            }
            .sortedByDescending { cand ->
                val candTitle = normalizeName(stripParens(cand.title).ifBlank { cand.title })
                val candArtist = normalizeName(cand.artist)
                var score = 0
                if (candTitle == targetTitle) score += 100
                else if (targetTitle.isNotEmpty() && (candTitle.contains(targetTitle) || targetTitle.contains(candTitle))) score += 40
                if (targetArtist.isNotEmpty() && candArtist.contains(targetArtist)) score += 30
                if (!targetSpecial && SPECIAL_VERSION.containsMatchIn(cand.title)) score -= 50
                if (target.seconds > 0 && cand.seconds > 0) score -= kotlin.math.abs(cand.seconds - target.seconds)
                score
            }
    }

    private companion object {
        val ALBUM_MID = Regex("[A-Za-z0-9]{1,40}")
        val NETEASE_COVER = Regex("""https://[a-zA-Z0-9-]+\.music\.126\.net/[^\s]+""")
        val DATE = Regex("""\d{4}-\d{2}-\d{2}""")
        const val QQ_REFERER = "https://y.qq.com/"
        private val PARENS = Regex("""\s*[（(][^()（）]*[)）]""")
        private val NON_ALNUM = Regex("""[\s\p{Punct}]""")
        private val SPECIAL_VERSION = Regex("""\b(remix|live|cover|acoustic|instrumental|karaoke|ver\.?)\b|伴奏|纯音乐|现场""", RegexOption.IGNORE_CASE)
        fun stripParens(s: String) = PARENS.replace(s, "").trim()
        fun normalizeName(s: String) = NON_ALNUM.replace(s.lowercase(), "")
        fun JsonObject.obj(key: String) = get(key)?.takeIf { it.isJsonObject }?.asJsonObject
        fun JsonObject.array(key: String) = get(key)?.takeIf { it.isJsonArray }?.asJsonArray
        fun JsonArray?.objects() = this?.asSequence()?.filter { it.isJsonObject }?.map { it.asJsonObject } ?: emptySequence()
        fun JsonObject.text(vararg names: String) = names.firstNotNullOfOrNull { key ->
            get(key)?.takeIf { it.isJsonPrimitive }?.asString?.trim()?.takeIf { it.isNotEmpty() }
        }.orEmpty()
        fun JsonObject.int(key: String) = text(key).toIntOrNull()
    }
}
