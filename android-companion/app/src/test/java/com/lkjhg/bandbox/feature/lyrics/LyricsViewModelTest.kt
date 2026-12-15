package com.lkjhg.bandbox.feature.lyrics

import com.google.gson.JsonParser
import com.lkjhg.bandbox.core.transport.CompanionClient
import com.lkjhg.bandbox.core.transport.ConnectedDevice
import com.lkjhg.bandbox.core.transport.ConnectionState
import com.lkjhg.bandbox.core.transport.HeartbeatSnapshot
import com.lkjhg.bandbox.core.transport.HeartbeatState
import com.lkjhg.bandbox.core.transport.IncomingMessage
import com.lkjhg.bandbox.core.transport.SendResult
import com.lkjhg.bandbox.core.transport.TransportErrorText
import com.lkjhg.bandbox.core.transport.TransportStats
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [LyricsViewModel] 纯 JVM 单测：验证不再因未收到 `ready`/`pong` 而阻断发送，
 * 并覆盖 `ping`/`ready`/重入探活/断连复位/超时与 `not-armed` 提示。
 */
class LyricsViewModelTest {

    private class FakeCompanionClient(
        initialConnection: ConnectionState = ConnectionState.CONNECTED,
        private val onSend: suspend (FakeCompanionClient, String, String) -> SendResult = { _, _, _ ->
            SendResult(ok = true)
        },
    ) : CompanionClient {
        val connectionFlow = MutableStateFlow(initialConnection)
        override val connection: StateFlow<ConnectionState> = connectionFlow.asStateFlow()

        private val _device = MutableStateFlow<ConnectedDevice?>(ConnectedDevice("小米手环 10", "0.2.0"))
        override val device: StateFlow<ConnectedDevice?> = _device.asStateFlow()

        private val _stats = MutableStateFlow(TransportStats(0, 0, null))
        override val stats: StateFlow<TransportStats> = _stats.asStateFlow()

        private val _incoming = MutableSharedFlow<IncomingMessage>(extraBufferCapacity = 32)
        override val incoming: SharedFlow<IncomingMessage> = _incoming.asSharedFlow()

        override val failureReason: StateFlow<String?> = MutableStateFlow(null)
        override val reconnectAttempt: StateFlow<Int> = MutableStateFlow(0)
        override val reconnectExhausted: StateFlow<Boolean> = MutableStateFlow(false)
        override val heartbeat: StateFlow<HeartbeatSnapshot> = MutableStateFlow(
            HeartbeatSnapshot(state = HeartbeatState.RESPONSIVE),
        ).asStateFlow()

        /** 用例可覆盖：同步前 / 超时后的链路探活结果。 */
        var probeResult = true

        override suspend fun probeLink(timeoutMillis: Long): Boolean = probeResult

        val sent = mutableListOf<Pair<String, String>>()

        override suspend fun send(app: String, json: String): SendResult {
            sent += app to json
            return onSend(this, app, json)
        }

        override suspend fun ensureConnected(timeoutMillis: Long): Boolean =
            connectionFlow.value == ConnectionState.CONNECTED

        suspend fun emitIncoming(app: String, type: String, json: String) {
            _incoming.emit(IncomingMessage(app = app, type = type, json = json, atMillis = 1L))
        }

        override fun start() = Unit
        override fun stop() = Unit
        override fun restart() = Unit
    }

    private fun newVm(
        client: FakeCompanionClient,
        ackTimeoutMs: Long = 5_000L,
    ): Pair<LyricsViewModel, CoroutineScope> {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        return LyricsViewModel(client = client, scopeOverride = scope, ackTimeoutMs = ackTimeoutMs) to scope
    }

    @Test
    fun `send succeeds without prior ready or pong and completes on ack`() = runBlocking {
        val client = FakeCompanionClient(initialConnection = ConnectionState.CONNECTED)
        val (vm, scope) = newVm(client)
        try {
            vm.loadText("第一行歌词\n第二行歌词", "测试曲目.lrc")
            assertFalse(vm.state.value.ready)

            vm.send()

            assertEquals(LyricsStatus.SENDING, vm.state.value.status)
            assertNull(vm.state.value.error)
            val sentLyrics = client.sent.firstOrNull { (_, json) ->
                JsonParser.parseString(json).asJsonObject.get("type").asString == "lyrics"
            }
            assertTrue("应直接发出 lyrics 消息，不应被 ready 卡住", sentLyrics != null)

            val txId = JsonParser.parseString(sentLyrics!!.second).asJsonObject.get("id").asString
            client.emitIncoming(
                LyricsProtocol.APP_ID,
                "ack",
                LyricsProtocol.encode("ack", linkedMapOf("id" to txId, "ok" to true, "name" to "测试曲目")),
            )

            assertEquals(LyricsStatus.SENT, vm.state.value.status)
            assertTrue(vm.state.value.ackConfirmed)
            assertTrue(vm.state.value.ready)
            assertEquals("测试曲目", vm.state.value.savedName)
            assertNull(vm.state.value.error)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `chunked send succeeds when ready is false and refreshes timeout on progress`() = runBlocking {
        val client = FakeCompanionClient(initialConnection = ConnectionState.CONNECTED)
        val (vm, scope) = newVm(client, ackTimeoutMs = 150L)
        try {
            val longLines = (1..700).joinToString("\n") { "第$it 行歌词内容用于触发分片传输校验" }
            vm.loadText(longLines, "长歌词.txt")
            assertFalse(vm.state.value.ready)

            vm.send()

            val chunkFrames = client.sent.filter { (_, json) ->
                JsonParser.parseString(json).asJsonObject.get("type").asString == "chunk"
            }
            assertTrue("超 12KB 应走分片发送", chunkFrames.size > 1)
            val txId = JsonParser.parseString(chunkFrames.first().second).asJsonObject.get("id").asString

            delay(90L)
            client.emitIncoming(
                LyricsProtocol.APP_ID,
                "progress",
                LyricsProtocol.encode("progress", linkedMapOf("id" to txId, "received" to 1, "total" to chunkFrames.size)),
            )
            assertEquals(1, vm.state.value.progressReceived)
            assertEquals(LyricsStatus.SENDING, vm.state.value.status)

            // progress 重置了超时窗口：再等 90ms（总计 180ms > 150ms）仍不应超时
            delay(90L)
            assertEquals(LyricsStatus.SENDING, vm.state.value.status)

            client.emitIncoming(
                LyricsProtocol.APP_ID,
                "ack",
                LyricsProtocol.encode("ack", linkedMapOf("id" to txId, "ok" to true, "name" to "长歌词")),
            )
            assertEquals(LyricsStatus.SENT, vm.state.value.status)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `init subscribes incoming before hello so synchronous pong sets ready`() = runBlocking {
        val client = FakeCompanionClient(
            initialConnection = ConnectionState.CONNECTED,
            onSend = { c, app, json ->
                val obj = JsonParser.parseString(json).asJsonObject
                if (app == LyricsProtocol.APP_ID && obj.get("type").asString == "hello") {
                    val id = obj.get("id").asString
                    c.emitIncoming(
                        LyricsProtocol.APP_ID,
                        "pong",
                        LyricsProtocol.encode("pong", linkedMapOf("id" to id)),
                    )
                }
                SendResult(ok = true)
            },
        )
        val (vm, scope) = newVm(client)
        try {
            assertTrue(vm.state.value.ready)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `incoming ping and ready both mark ready and reply pong with matching id`() = runBlocking {
        val client = FakeCompanionClient(initialConnection = ConnectionState.CONNECTED)
        val (vm, scope) = newVm(client)
        try {
            client.sent.clear()
            client.emitIncoming(
                LyricsProtocol.APP_ID,
                "ping",
                LyricsProtocol.encode("ping", linkedMapOf("id" to "p-123")),
            )
            assertTrue(vm.state.value.ready)
            assertEquals(1, client.sent.size)
            val pingPong = JsonParser.parseString(client.sent[0].second).asJsonObject
            assertEquals("pong", pingPong.get("type").asString)
            assertEquals("p-123", pingPong.get("id").asString)

            client.connectionFlow.value = ConnectionState.DISCONNECTED
            assertFalse(vm.state.value.ready)

            client.connectionFlow.value = ConnectionState.CONNECTED
            client.sent.clear()
            client.emitIncoming(
                LyricsProtocol.APP_ID,
                "ready",
                LyricsProtocol.encode("ready", linkedMapOf("id" to "r-456")),
            )
            assertTrue(vm.state.value.ready)
            val readyPong = JsonParser.parseString(client.sent[0].second).asJsonObject
            assertEquals("pong", readyPong.get("type").asString)
            assertEquals("r-456", readyPong.get("id").asString)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `onScreenOpened probes only when connected`() = runBlocking {
        val client = FakeCompanionClient(initialConnection = ConnectionState.DISCONNECTED)
        val (vm, scope) = newVm(client)
        try {
            vm.onScreenOpened()
            assertTrue(client.sent.isEmpty())

            client.connectionFlow.value = ConnectionState.CONNECTED
            val countAfterConnect = client.sent.size
            assertTrue(countAfterConnect >= 1)

            vm.onScreenOpened()
            assertEquals(countAfterConnect + 1, client.sent.size)
            val helloObj = JsonParser.parseString(client.sent.last().second).asJsonObject
            assertEquals("hello", helloObj.get("type").asString)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `send while disconnected fails with connection prompt`() = runBlocking {
        val client = FakeCompanionClient(initialConnection = ConnectionState.DISCONNECTED)
        val (vm, scope) = newVm(client)
        try {
            vm.loadText("一行歌词", "歌.lrc")
            vm.send()
            assertEquals(LyricsStatus.FAILED, vm.state.value.status)
            assertEquals(TransportErrorText.text(TransportErrorText.NOT_CONNECTED), vm.state.value.error)

            client.connectionFlow.value = ConnectionState.CONNECTING
            vm.send()
            assertEquals(LyricsStatus.FAILED, vm.state.value.status)
            assertEquals("手环连接中，请稍候…", vm.state.value.error)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `quiet watch completes SENT after grace timeout and upgrades on late ack while err and send failure fail`() = runBlocking {
        var shouldFailSend = false
        val client = FakeCompanionClient(
            initialConnection = ConnectionState.CONNECTED,
            onSend = { _, _, _ ->
                if (shouldFailSend) SendResult(ok = false, error = "not-connected") else SendResult(ok = true)
            },
        )
        val (vm, scope) = newVm(client, ackTimeoutMs = 50L)
        try {
            vm.loadText("一行歌词", "歌.lrc")
            vm.send()
            val tx1 = JsonParser.parseString(client.sent.last().second).asJsonObject.get("id").asString
            assertEquals(LyricsStatus.SENDING, vm.state.value.status)
            assertTrue(vm.state.value.sendDispatched)

            delay(120L)
            assertEquals(LyricsStatus.SENT, vm.state.value.status)
            assertFalse(vm.state.value.ackConfirmed)
            assertNull(vm.state.value.error)

            // 迟到的 ack 仍能刷新为已确认及保存名
            client.emitIncoming(
                LyricsProtocol.APP_ID,
                "ack",
                LyricsProtocol.encode("ack", linkedMapOf("id" to tx1, "ok" to true, "name" to "歌")),
            )
            assertEquals(LyricsStatus.SENT, vm.state.value.status)
            assertTrue(vm.state.value.ackConfirmed)
            assertEquals("歌", vm.state.value.savedName)

            // 显式 err 依然走失败分支并保留操作引导
            vm.send()
            val tx2 = JsonParser.parseString(client.sent.last().second).asJsonObject.get("id").asString
            client.emitIncoming(
                LyricsProtocol.APP_ID,
                "err",
                LyricsProtocol.encode("err", linkedMapOf("id" to tx2, "reason" to LyricsProtocol.NOT_ARMED)),
            )
            assertEquals(LyricsStatus.FAILED, vm.state.value.status)
            assertTrue(vm.state.value.error?.contains("从手机传输") == true)

            // 出站发送本身失败时不得误判成功
            shouldFailSend = true
            vm.send()
            delay(120L)
            assertEquals(LyricsStatus.FAILED, vm.state.value.status)
            assertEquals("发送失败：${TransportErrorText.text(TransportErrorText.NOT_CONNECTED)}", vm.state.value.error)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `timed bilingual LRC sends times before lyrics with matching id and continues if times send fails`() = runBlocking {
        var failTimesOnly = false
        val client = FakeCompanionClient(
            initialConnection = ConnectionState.CONNECTED,
            onSend = { _, _, json ->
                val type = JsonParser.parseString(json).asJsonObject.get("type").asString
                if (failTimesOnly && type == "times") {
                    SendResult(ok = false, error = "not-connected")
                } else {
                    SendResult(ok = true)
                }
            },
        )
        val (vm, scope) = newVm(client)
        try {
            vm.loadText(
                "[00:01.00]<00:01.00>Hello <00:01.50>world\n[00:01.00]你好世界",
                "bilingual.lrc",
            )
            assertEquals("enhanced", vm.state.value.format)
            assertEquals(1, vm.state.value.pairCount)
            assertEquals(listOf(1000L, 1000L), vm.state.value.lineTimes)
            assertTrue(vm.state.value.charTimes != null)

            vm.send()
            val types1 = client.sent
                .map { JsonParser.parseString(it.second).asJsonObject }
                .filter { it.get("type").asString != "hello" }
            assertEquals(2, types1.size)
            assertEquals("times", types1[0].get("type").asString)
            assertEquals("lyrics", types1[1].get("type").asString)
            val timesId = types1[0].get("id").asString
            val lyricsId = types1[1].get("id").asString
            assertEquals(lyricsId, timesId)
            assertNull(vm.state.value.timesNote)

            client.emitIncoming(
                LyricsProtocol.APP_ID,
                "ack",
                LyricsProtocol.encode("ack", linkedMapOf("id" to lyricsId, "ok" to true, "name" to "bilingual")),
            )
            assertEquals(LyricsStatus.SENT, vm.state.value.status)
            assertTrue(vm.state.value.ackConfirmed)

            // 即使 times 发送失败，也不置 FAILED 且继续发送 lyrics 并按 ack 成功
            client.sent.clear()
            failTimesOnly = true
            vm.send()
            val types2 = client.sent
                .map { JsonParser.parseString(it.second).asJsonObject }
                .filter { it.get("type").asString != "hello" }
            assertEquals(listOf("times", "lyrics"), types2.map { it.get("type").asString })
            assertTrue(vm.state.value.timesNote != null)
            assertEquals(LyricsStatus.SENDING, vm.state.value.status)
            val lyricsId2 = types2[1].get("id").asString
            client.emitIncoming(
                LyricsProtocol.APP_ID,
                "ack",
                LyricsProtocol.encode("ack", linkedMapOf("id" to lyricsId2, "ok" to true, "name" to "bilingual")),
            )
            assertEquals(LyricsStatus.SENT, vm.state.value.status)
            assertTrue(vm.state.value.ackConfirmed)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `online preview sends each selected format with matching text and timeline`() = runBlocking {
        val song = OnlineSong(LyricsSource.QQ, 81, "测试歌", "甲", "例", 5)
        val online = object : OnlineLyrics {
            var requests = 0
            override suspend fun search(source: LyricsSource, query: String) = listOf(song)
            override suspend fun fetch(song: OnlineSong): LrcParser.Parsed? {
                requests++
                return OnlineLyricsParser.parse(song, "[1000,2000]甲乙(1000,300)丙(2000,400)")
            }
        }
        val client = FakeCompanionClient()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val vm = LyricsViewModel(client, scope, online = online)
        try {
            vm.editSearch("测试", song.source)
            vm.searchSongs()
            vm.selectSong(vm.state.value.search.results.single())
            assertEquals(song, vm.state.value.song)
            assertTrue(vm.state.value.nativeWordTiming)
            assertEquals(listOf("甲乙丙"), vm.state.value.lines)
            assertEquals(LyricsStatus.LOADED, vm.state.value.status)
            assertFalse(client.sent.any { it.second.contains("\"type\":\"lyrics\"") })
            for (format in LyricsFormat.entries) {
                client.sent.clear()
                vm.selectFormat(format)
                assertFalse(vm.state.value.ackConfirmed)
                vm.send()
                vm.selectFormat(LyricsFormat.LINE)
                vm.closePreview()
                assertEquals(format.wireName, vm.state.value.format)
                val frames = client.sent.map { JsonParser.parseString(it.second).asJsonObject }
                assertEquals(listOf("times", "lyrics"), frames.map { it.get("type").asString })
                val times = frames[0]
                assertEquals(format.wireName, times.get("fmt").asString)
                assertEquals(listOf(1000L), times.getAsJsonArray("lt").map { it.asLong })
                when (format) {
                    LyricsFormat.LINE -> assertFalse(times.has("ct"))
                    LyricsFormat.WORD -> assertEquals("[[1000,1500,2000]]", times.get("ct").toString())
                    LyricsFormat.ENHANCED -> assertEquals("[[1000,1150,2000]]", times.get("ct").toString())
                }
                val id = times.get("id").asString
                assertEquals(id, frames[1].get("id").asString)
                assertEquals(song.title, frames[1].get("title").asString)
                assertEquals("甲乙丙", frames[1].getAsJsonArray("lines").single().asString)
                client.emitIncoming(LyricsProtocol.APP_ID, "ack", LyricsProtocol.encode("ack", mapOf("id" to id)))
                assertTrue(vm.state.value.ackConfirmed)
            }
            assertEquals(1, online.requests)
            vm.closePreview()
            assertEquals(listOf(song), vm.state.value.search.results)
            assertTrue(vm.state.value.lines.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `source change and local import cancel stale searches and lyric downloads`() = runBlocking {
        val song = OnlineSong(LyricsSource.QQ, 8, "示例", "", "", 0)
        val pending = kotlinx.coroutines.CompletableDeferred<Unit>()
        val online = object : OnlineLyrics {
            override suspend fun search(source: LyricsSource, query: String): List<OnlineSong> {
                if (source == LyricsSource.NETEASE) pending.await()
                return listOf(song)
            }
            override suspend fun fetch(song: OnlineSong): LrcParser.Parsed {
                pending.await()
                return LrcParser.parseLrc("[00:01]旧请求", null)
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val vm = LyricsViewModel(FakeCompanionClient(), scope, online = online)
        try {
            vm.editSearch("示例")
            vm.searchSongs()
            assertTrue(vm.state.value.search.searching)
            vm.editSearch("示例", LyricsSource.QQ)
            vm.searchSongs()
            vm.selectSong(song)
            assertEquals(song.id, vm.state.value.search.fetchingId)
            vm.loadFile("本地.lrc", "[00:01]本地歌词".toByteArray())
            pending.complete(Unit)
            assertEquals(listOf("本地歌词"), vm.state.value.lines)
            assertEquals(LyricsSource.QQ, vm.state.value.search.source)
            assertNull(vm.state.value.search.fetchingId)
            assertFalse(vm.state.value.nativeWordTiming)
            vm.selectFormat(LyricsFormat.WORD)
            assertEquals("line", vm.state.value.format)
            assertNull(vm.state.value.charTimes)
            vm.selectFormat(LyricsFormat.ENHANCED)
            assertNull(vm.state.value.charTimes)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `no lyrics and failed requests do not create a sendable preview`() {
        val song = OnlineSong(LyricsSource.NETEASE, 7, "示例", "", "", 0)
        val online = object : OnlineLyrics {
            override suspend fun search(source: LyricsSource, query: String): List<OnlineSong> =
                when (query) {
                    "空" -> emptyList()
                    "失败" -> throw java.io.IOException()
                    else -> listOf(song)
                }
            override suspend fun fetch(song: OnlineSong): LrcParser.Parsed? = null
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val vm = LyricsViewModel(FakeCompanionClient(), scope, online = online)
        try {
            vm.editSearch("失败")
            vm.searchSongs()
            assertTrue(vm.state.value.search.message!!.contains("搜索失败"))
            vm.editSearch("空")
            vm.searchSongs()
            assertTrue(vm.state.value.search.message!!.contains("没有找到"))
            vm.editSearch("示例")
            vm.searchSongs()
            vm.selectSong(song)
            assertTrue(vm.state.value.search.message!!.contains("暂无可用歌词"))
            assertTrue(vm.state.value.lines.isEmpty())
            assertNull(vm.state.value.song)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `oversized character times are disclosed when protocol falls back to line times`() {
        val (vm, scope) = newVm(FakeCompanionClient())
        try {
            vm.loadText("[03:00.000]<03:00.000>" + "字".repeat(950) + "<03:05.000>" + "字".repeat(950))
            vm.selectFormat(LyricsFormat.ENHANCED)
            assertTrue(vm.state.value.timesNote!!.contains("将只导入行时间"))
            vm.send()
            assertTrue(vm.state.value.timesNote!!.contains("仅发送了行时间轴"))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `foreign online lyrics include translation by default and user can toggle original only before send`() = runBlocking {
        val song = OnlineSong(LyricsSource.NETEASE, 101, "Faded", "Alan Walker", "Different World", 212)
        val online = object : OnlineLyrics {
            override suspend fun search(source: LyricsSource, query: String) = listOf(song)
            override suspend fun fetch(song: OnlineSong): LrcParser.Parsed? = OnlineLyricsParser.parse(
                song,
                rich = "[1000,1000](1000,400,0)Hello (1400,600,0)world\n[3000,1000](3000,400,0)Fade (3400,600,0)away",
                richTrans = "[00:01.000]你好世界\n[00:03.000]消逝",
            )
        }
        val client = FakeCompanionClient()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val vm = LyricsViewModel(client, scope, online = online)
        try {
            vm.editSearch("Faded", LyricsSource.NETEASE)
            vm.searchSongs()
            vm.selectSong(vm.state.value.search.results.single())

            assertTrue(vm.state.value.isForeign)
            assertTrue(vm.state.value.hasTranslation)
            assertTrue(vm.state.value.includeTranslation)
            assertEquals(2, vm.state.value.translationCount)
            assertEquals(2, vm.state.value.pairCount)
            assertEquals(LyricsSource.NETEASE, vm.state.value.translationSource)
            assertEquals(listOf("Hello world", "你好世界", "Fade away", "消逝"), vm.state.value.lines)

            // 切换为「仅原文」后应保留逐字格式与原行，不含翻译及配对
            vm.setIncludeTranslation(false)
            assertFalse(vm.state.value.includeTranslation)
            assertTrue(vm.state.value.hasTranslation)
            assertEquals(2, vm.state.value.translationCount)
            assertEquals(0, vm.state.value.pairCount)
            assertEquals(listOf("Hello world", "Fade away"), vm.state.value.lines)

            // 切回逐字模式应记住用户选择的「仅原文」
            vm.selectFormat(LyricsFormat.WORD)
            assertFalse(vm.state.value.includeTranslation)
            assertEquals("word", vm.state.value.format)

            vm.send()
            val frames = client.sent
                .map { JsonParser.parseString(it.second).asJsonObject }
                .filter { it.get("type").asString != "hello" }
            assertEquals(listOf("times", "lyrics"), frames.map { it.get("type").asString })
            assertEquals(0, frames[0].getAsJsonArray("pair").size())
            assertEquals(listOf("Hello world", "Fade away"), frames[1].getAsJsonArray("lines").map { it.asString })

            // SENDING 期间禁止切换翻译选项，确认回执后切回「含翻译」再发送应携带配对
            vm.setIncludeTranslation(true)
            assertFalse(vm.state.value.includeTranslation)
            val id1 = frames[1].get("id").asString
            client.emitIncoming(LyricsProtocol.APP_ID, "ack", LyricsProtocol.encode("ack", mapOf("id" to id1)))

            client.sent.clear()
            vm.setIncludeTranslation(true)
            assertTrue(vm.state.value.includeTranslation)
            assertEquals(2, vm.state.value.pairCount)
            assertEquals(listOf("Hello world", "你好世界", "Fade away", "消逝"), vm.state.value.lines)
            vm.send()
            val frames2 = client.sent
                .map { JsonParser.parseString(it.second).asJsonObject }
                .filter { it.get("type").asString != "hello" }
            assertEquals(2, frames2[0].getAsJsonArray("pair").size())
            assertEquals(
                listOf("Hello world", "你好世界", "Fade away", "消逝"),
                frames2[1].getAsJsonArray("lines").map { it.asString },
            )
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `untranslated foreign song can search fallback translation and handles not found`() = runBlocking {
        val song = OnlineSong(LyricsSource.NETEASE, 202, "Starlight", "Muse", "Album", 240)
        var found: TranslationMatch? = null
        val online = object : OnlineLyrics {
            override suspend fun search(source: LyricsSource, query: String) = listOf(song)
            override suspend fun fetch(song: OnlineSong) = OnlineLyricsParser.parse(
                song,
                rich = "[1000,1000](1000,500,0)Hold (1500,500,0)you\n[3000,1000](3000,500,0)Far (3500,500,0)away",
            )
            override suspend fun findTranslation(song: OnlineSong, original: LrcParser.Parsed) = found
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val vm = LyricsViewModel(FakeCompanionClient(), scope, online = online)
        try {
            vm.editSearch("Starlight", LyricsSource.NETEASE)
            vm.searchSongs()
            vm.selectSong(song)

            assertTrue(vm.state.value.isForeign)
            assertFalse(vm.state.value.hasTranslation)
            assertFalse(vm.state.value.includeTranslation)

            vm.searchTranslation()
            assertFalse(vm.state.value.hasTranslation)
            assertTrue(vm.state.value.translationMessage!!.contains("未在QQ音乐找到"))

            val origParsed = online.fetch(song)!!
            val merged = OnlineLyricsParser.mergeTranslation(origParsed, listOf(1000L to "拥抱你", 3000L to "在远方"))
            found = TranslationMatch(LyricsSource.QQ, merged)

            vm.searchTranslation()
            assertTrue(vm.state.value.hasTranslation)
            assertTrue(vm.state.value.includeTranslation)
            assertEquals(LyricsSource.QQ, vm.state.value.translationSource)
            assertEquals(2, vm.state.value.pairCount)
            assertEquals(listOf("Hold you", "拥抱你", "Far away", "在远方"), vm.state.value.lines)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `local bilingual LRC supports toggling translation off and back on`() {
        val (vm, scope) = newVm(FakeCompanionClient())
        try {
            vm.loadText("[00:01.00]Hello\n[00:01.00]你好\n[00:03.00]World\n[00:03.00]世界", "local.lrc")
            assertTrue(vm.state.value.hasTranslation)
            assertTrue(vm.state.value.includeTranslation)
            assertEquals(2, vm.state.value.pairCount)

            vm.setIncludeTranslation(false)
            assertEquals(listOf("Hello", "World"), vm.state.value.lines)
            assertEquals(0, vm.state.value.pairCount)

            vm.setIncludeTranslation(true)
            assertEquals(listOf("Hello", "你好", "World", "世界"), vm.state.value.lines)
            assertEquals(2, vm.state.value.pairCount)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun albumSyncReadsPagesThenSendsOnlyNameAndPalette() = runBlocking {
        val client = FakeCompanionClient { c, app, json ->
            val obj = JsonParser.parseString(json).asJsonObject
            val id = obj["id"].asString
            val reply = when (obj["type"].asString) {
                "list" -> {
                    val first = obj["offset"].asInt == 0
                    if (!first) assertEquals(1, obj["offset"].asInt)
                    LyricsProtocol.encode("list_result", mapOf("id" to id, "more" to first,
                        "names" to listOf(if (first) "流年" else "传奇")))
                }
                else -> {
                    assertEquals(setOf("app", "v", "id", "type", "name", "colors"), obj.keySet())
                    assertEquals("set_bg", obj["type"].asString)
                    assertEquals("传奇", obj["name"].asString)
                    assertEquals(listOf("#582044", "#303040", "#101030"), obj["colors"].asJsonArray.map { it.asString })
                    LyricsProtocol.encode("ack", mapOf("id" to id, "ok" to true, "name" to "传奇"))
                }
            }
            c.emitIncoming(app, "err", LyricsProtocol.encode("err", mapOf("id" to "stale")))
            c.emitIncoming(app, JsonParser.parseString(reply).asJsonObject["type"].asString, reply)
            SendResult(true)
        }
        val sync = AlbumSync(client)
        assertEquals(listOf("流年", "传奇"), sync.titles())
        sync.save("传奇", listOf("#582044", "#303040", "#101030"))
        assertEquals(3, client.sent.size)
    }

    @Test
    fun albumSyncRequiresMatchingConfirmationAndLiveConnection() = runBlocking {
        suspend fun failure(client: FakeCompanionClient): String {
            val result = runCatching { AlbumSync(client, 60).save("流年", listOf("#582044", "#303040", "#101030")) }
            assertTrue(result.exceptionOrNull() is java.io.IOException)
            return result.exceptionOrNull()?.message.orEmpty()
        }
        val offline = FakeCompanionClient().apply { probeResult = false }
        assertTrue(failure(offline).contains("未响应"))
        assertTrue(offline.sent.isEmpty())
        assertTrue(failure(FakeCompanionClient()).contains("尚未确认"))
        val wrong = FakeCompanionClient { c, app, json ->
            val id = JsonParser.parseString(json).asJsonObject["id"].asString
            c.emitIncoming(app, "ack", LyricsProtocol.encode("ack", mapOf("id" to id, "name" to "其他", "ok" to true)))
            SendResult(true)
        }
        assertTrue(failure(wrong).contains("未确认"))
        val lost = FakeCompanionClient { c, _, _ ->
            c.connectionFlow.value = ConnectionState.DISCONNECTED
            SendResult(true)
        }
        assertTrue(failure(lost).contains("断开"))
    }
}
