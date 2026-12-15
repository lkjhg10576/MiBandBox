package com.lkjhg.bandbox.feature.lyrics

import com.lkjhg.bandbox.core.transport.CompanionClient
import com.lkjhg.bandbox.core.transport.ConnectionState
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

/** Uses the foreground lyrics receiver. No cover bytes, URL or search terms cross the link. */
internal class AlbumSync(
    private val client: CompanionClient,
    private val timeout: Long = LyricsViewModel.ACK_TIMEOUT_MS,
) {
    suspend fun titles(): List<String> {
        val titles = linkedSetOf<String>()
        do {
            val response = exchange("list", mapOf("offset" to titles.size), "list_result")
            val names = response.obj.get("names")?.takeIf { it.isJsonArray }?.asJsonArray
                ?: throw IOException("歌词列表格式错误")
            for (entry in names) {
                if (!entry.isJsonPrimitive || !entry.asJsonPrimitive.isString ||
                    entry.asString.isBlank() || !titles.add(entry.asString)) {
                    throw IOException("歌词列表已变化，请刷新")
                }
            }
            val more = response.obj.get("more")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }
                ?.asBoolean ?: throw IOException("歌词列表不完整")
            if (more && names.size() == 0) throw IOException("歌词列表不完整")
        } while (more)
        return titles.toList()
    }

    suspend fun save(name: String, colors: List<String>) {
        val ack = exchange("set_bg", mapOf("name" to name, "colors" to colors), "ack")
        val ok = ack.obj.get("ok")
        if (ack.string("name") != name || ok == null || !ok.isJsonPrimitive ||
            !ok.asJsonPrimitive.isBoolean || !ok.asBoolean) throw IOException("手环未确认保存")
    }

    private suspend fun exchange(type: String, payload: Map<String, Any>, expected: String) = coroutineScope {
        if (client.connection.value != ConnectionState.CONNECTED) throw IOException("请先连接手环")
        if (!client.probeLink(LyricsViewModel.LINK_PROBE_TIMEOUT_MS)) throw IOException("手环未响应，请打开 BandBox")
        val id = LyricsProtocol.makeId("bg")
        val json = LyricsProtocol.encode(type, payload + ("id" to id))
        // Subscribe before dispatch, including when the transport replies synchronously.
        val reply = async(start = CoroutineStart.UNDISPATCHED) {
            client.incoming.mapNotNull {
                if (it.app != LyricsProtocol.APP_ID) null
                else (LyricsProtocol.parse(it.json) as? LyricsProtocol.ParseOutcome.Ok)?.message
            }.first { it.string("id") == id && (it.type == expected || it.type == "err") }
        }
        val lost = async(start = CoroutineStart.UNDISPATCHED) {
            client.connection.first { it != ConnectionState.CONNECTED }
        }
        try {
            val result = withTimeoutOrNull(timeout) {
                if (!client.send(LyricsProtocol.APP_ID, json).ok) throw IOException("发送失败，请检查连接")
                select {
                    reply.onAwait { it }
                    lost.onAwait { throw IOException("手环已断开") }
                }
            }
            if (result == null) {
                if (!client.probeLink(LyricsViewModel.LINK_PROBE_TIMEOUT_MS)) throw IOException("手环连接已失效")
                // A delayed ack may have arrived while rechecking connectivity.
                if (reply.isCompleted) return@coroutineScope checked(reply.await())
                throw IOException(if (type == "list") "请升级手环端并打开「设置 → 从手机传输」后刷新"
                    else "手环在线，尚未确认保存，请在手环上检查")
            }
            checked(result)
        } finally {
            reply.cancel()
            lost.cancel()
        }
    }

    private fun checked(result: LyricsProtocol.LyricMessage): LyricsProtocol.LyricMessage {
        if (result.type != "err") return result
        throw IOException(when (result.string("reason")) {
            "bad-json" -> "请更新手环端以支持渐变背景"
            "missing-lyrics" -> "该歌词已不存在，请刷新列表"
            "write-failed" -> "背景保存失败，请检查手环存储空间"
            else -> "手环请求失败，请刷新重试"
        })
    }
}
