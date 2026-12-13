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
)

interface OnlineLyrics {
    suspend fun search(source: LyricsSource, query: String): List<OnlineSong>
    suspend fun fetch(song: OnlineSong): LrcParser.Parsed?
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
        if (out.size() + count > limit) throw IOException("歌词源响应过大")
        out.write(buffer, 0, count)
    }
}

private fun requestText(request: LyricsRequest): String {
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
        return connection.inputStream.use { it.readLyricsBytes().toString(Charsets.UTF_8) }
    } finally {
        connection.disconnect()
    }
}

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
                val album = (song.obj("al") ?: song.obj("album"))?.text("name") ?: song.text("albumname")
                val seconds = song.int("interval") ?: ((song.int("dt") ?: song.int("duration") ?: 0) / 1000)
                result[id] = OnlineSong(source, id, title, artist, album, seconds)
            }
        }
        return result.values.toList()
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
                )
            }
            LyricsSource.QQ -> {
                fun encode(value: String) = Base64.getEncoder().encodeToString(value.toByteArray())
                val params = mapOf(
                    "songID" to song.id, "songName" to encode(song.title), "singerName" to encode(song.artist),
                    "albumName" to encode(song.album), "interval" to song.seconds, "crypt" to 1,
                    "qrc" to 1, "lrc_t" to 0, "qrc_t" to 0, "cv" to 2111, "ct" to 19, "type" to 0,
                )
                val data = musicu("music.musichallSong.PlayLyricInfo", "GetPlayLyricInfo", params)
                OnlineLyricsParser.parse(song, QrcDecoder.decode(data.text("lyric")))
            }
        }
    }

    private companion object {
        const val QQ_REFERER = "https://y.qq.com/"
        fun JsonObject.obj(key: String) = get(key)?.takeIf { it.isJsonObject }?.asJsonObject
        fun JsonObject.array(key: String) = get(key)?.takeIf { it.isJsonArray }?.asJsonArray
        fun JsonArray?.objects() = this?.asSequence()?.filter { it.isJsonObject }?.map { it.asJsonObject } ?: emptySequence()
        fun JsonObject.text(vararg names: String) = names.firstNotNullOfOrNull { key ->
            get(key)?.takeIf { it.isJsonPrimitive }?.asString?.trim()?.takeIf { it.isNotEmpty() }
        }.orEmpty()
        fun JsonObject.int(key: String) = text(key).toIntOrNull()
    }
}
