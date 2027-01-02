package com.lkjhg.bandbox.feature.homelayout

import com.google.gson.JsonParser
import com.lkjhg.bandbox.core.transport.CompanionClient
import com.lkjhg.bandbox.core.transport.ConnectedDevice
import com.lkjhg.bandbox.core.transport.ConnectionState
import com.lkjhg.bandbox.core.transport.HeartbeatSnapshot
import com.lkjhg.bandbox.core.transport.HeartbeatState
import com.lkjhg.bandbox.core.transport.IncomingMessage
import com.lkjhg.bandbox.core.transport.SendResult
import com.lkjhg.bandbox.core.transport.TransportStats
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class HomePreviewCatalogTest {
    @Test
    fun `catalog has 53 tools and all 4 non-circle profiles with exact viewport heights`() {
        assertEquals(53, HomePreviewCatalogData.DEFAULT_TOOLS.size)
        assertEquals(setOf("band9", "band10", "pro336", "rw432"), HomePreviewCatalog.supportedProfiles)

        val expected = mapOf(
            "band9" to listOf(192, 490, 244, 334),
            "band10" to listOf(212, 520, 278, 368),
            "pro336" to listOf(336, 480, 218, 308),
            "rw432" to listOf(432, 514, 278, 368),
        )
        for ((id, dims) in expected) {
            val spec = HomePreviewCatalog.profileSpec(id)
            assertNotNull("missing profile $id", spec)
            assertEquals(dims, listOf(spec!!.screenW, spec.screenH, spec.listH, spec.listHUp))
        }
        assertTrue(HomePreviewCatalog.isSupported("band10", "pill-shaped"))
        assertTrue(HomePreviewCatalog.isSupported("pro336", "rect"))
        assertFalse(HomePreviewCatalog.isSupported("watch466", "circle"))
        assertFalse(HomePreviewCatalog.isSupported("band10", "circle"))

        // Verify generated assets exist on disk.
        val assetsRoot = File("src/main/assets")
        assertTrue(File(assetsRoot, HomePreviewCatalogData.GLOW_ASSET).isFile)
        for (tool in HomePreviewCatalogData.DEFAULT_TOOLS) {
            assertTrue("missing icon for ${tool.id}", File(assetsRoot, tool.iconAsset).isFile)
        }
        assertTrue(File(assetsRoot, HomePreviewCatalogData.FAV_TILE.iconAsset).isFile)
        assertTrue(File(assetsRoot, HomePreviewCatalogData.SETTINGS_TILE.iconAsset).isFile)
    }
}

class HomeLayoutPlannerParityTest {
    @Test
    fun `matches watch-generated pagination vectors page-by-page`() {
        val stream = javaClass.classLoader!!.getResourceAsStream("home-layout-vectors.json")
        assertNotNull("missing home-layout-vectors.json fixture", stream)
        val root = JsonParser.parseString(stream!!.bufferedReader().readText()).asJsonObject
        val pageSize = root["pageSize"].asInt
        val cases = root["cases"].asJsonArray
        assertTrue(cases.size() >= 6)

        for (el in cases) {
            val c = el.asJsonObject
            val name = c["name"].asString
            val catalog = c["catalog"].asJsonArray.map { it.asString }
            val pin = c["pin"].asJsonArray.map { it.asString }
            val hide = c["hide"].asJsonArray.map { it.asString }
            val order = c["order"].asJsonArray.map { it.asString }
            val favCount = c["favCount"].asInt
            val hasFav = c["hasFav"].asBoolean
            val expectedPageCount = c["expectedPageCount"].asInt
            val expectedPages = c["expectedPages"].asJsonArray.map { p -> p.asJsonArray.map { it.asString } }

            val items = HomeLayoutPlanner.buildMainItems(catalog, pin, hasFav, favCount, hide, order)
            val gotPageCount = HomeLayoutPlanner.pageCount(items.size, pageSize)
            assertEquals("page count mismatch for $name", expectedPageCount, gotPageCount)
            val gotPages = (1..gotPageCount).map { p ->
                HomeLayoutPlanner.pageSlice(items, p, pageSize).map { it.id }
            }
            assertEquals("page contents mismatch for $name", expectedPages, gotPages)
        }
    }

    @Test
    fun `moveNormalTool keeps pinned and hidden tools anchored at original slots`() {
        val catalog = listOf("a", "b", "c", "d", "e")
        val pin = listOf("c")
        val hide = listOf("b")
        // Move "e" (normal #2) to normal #0 (before "a").
        val moved = HomeLayoutPlanner.moveNormalTool(catalog, catalog, pin, hide, "e", 0)
        assertEquals(listOf("e", "b", "c", "a", "d"), moved)

        // When unhidden, "b" returns between "e" and "a".
        val unhidden = HomeLayoutPlanner.buildMainItems(catalog, pin, false, 0, emptyList(), moved)
        assertEquals(listOf("c", "e", "b", "a", "d", "__settings__"), unhidden.map { it.id })
    }
}

class HomeLayoutProtocolTest {
    @Test
    fun `encodes and parses state, ack, and conflict err frames`() {
        val getFrame = HomeLayoutProtocol.encodeGet("get-1")
        assertTrue(getFrame.contains("\"type\":\"get\""))

        val stateJson = """
            {
              "app":"bandbox-home","v":1,"type":"state","id":"get-1",
              "profile":"pro336","shape":"rect","cols":3,"layout":"grid","homeStyle":"grid2",
              "todayAuto":true,"hasToday":false,"showToday":false,"lowPerf":false,
              "rev":"abc-12345678","catalog":["calculator","rss"],
              "order":["rss","calculator"],"hasCustomOrder":true,
              "pin":[],"favCount":0,"hasFav":false,"hide":[]
            }
        """.trimIndent()
        val parsed = HomeLayoutProtocol.parse(stateJson) as HomeLayoutProtocol.ParsedMessage.State
        assertEquals("pro336", parsed.state.profile)
        assertEquals(3, parsed.state.cols)
        assertTrue(parsed.state.isNonCustomLayout)
        assertEquals("grid2", parsed.state.dualLayoutMode)
        assertEquals("grid2", parsed.state.initialPreviewStyle)
        assertFalse(parsed.state.showToday)

        val errJson = """
            {
              "app":"bandbox-home","v":1,"type":"err","id":"set-1","reason":"conflict",
              "rev":"def-87654321",
              "state": {
                "profile":"band10","shape":"pill-shaped","cols":2,"layout":"grid","homeStyle":"grid",
                "todayAuto":false,"hasToday":true,"showToday":true,"lowPerf":false,
                "rev":"def-87654321","catalog":["calculator","rss"],
                "order":["calculator","rss"],"hasCustomOrder":false,
                "pin":[],"favCount":0,"hasFav":false,"hide":[]
              }
            }
        """.trimIndent()
        val err = HomeLayoutProtocol.parse(errJson) as HomeLayoutProtocol.ParsedMessage.Err
        assertEquals(HomeLayoutProtocol.ERR_CONFLICT, err.reason)
        assertEquals("def-87654321", err.state?.rev)
    }
}

class HomeLayoutViewModelTest {
    private class FakeClient(
        deviceName: String = "小米手环 10",
        var onSend: suspend (FakeClient, String, String) -> SendResult = { _, _, _ -> SendResult(ok = true) },
        var probeOk: Boolean = true,
    ) : CompanionClient {
        override val connection = MutableStateFlow(ConnectionState.CONNECTED)
        override val device = MutableStateFlow<ConnectedDevice?>(ConnectedDevice(deviceName, "0.2.5"))
        override val stats = MutableStateFlow(TransportStats(0, 0, 20))
        private val _incoming = MutableSharedFlow<IncomingMessage>(extraBufferCapacity = 32)
        override val incoming: SharedFlow<IncomingMessage> = _incoming
        override val heartbeat = MutableStateFlow(HeartbeatSnapshot(HeartbeatState.RESPONSIVE, 20, 0L, 0))
        override val failureReason = MutableStateFlow<String?>(null)
        override val reconnectAttempt = MutableStateFlow(0)
        override val reconnectExhausted = MutableStateFlow(false)
        val sentFrames = mutableListOf<Pair<String, String>>()

        suspend fun emitIncoming(app: String, type: String, json: String) {
            _incoming.emit(IncomingMessage(app, type, json, 0L))
        }

        override suspend fun send(app: String, json: String): SendResult {
            sentFrames += app to json
            return onSend(this, app, json)
        }

        override suspend fun probeLink(timeoutMillis: Long): Boolean = probeOk
        override suspend fun ensureConnected(timeoutMillis: Long): Boolean = connection.value == ConnectionState.CONNECTED
        override fun start() {}
        override fun stop() {}
        override fun restart() {}
    }

    private fun sampleStateJson(
        id: String,
        type: String = "state",
        profile: String = "band10",
        shape: String = "pill-shaped",
        cols: Int = 2,
        layout: String = "grid",
        rev: String = "rev-1",
        catalog: List<String> = HomePreviewCatalog.defaultCatalogIds(),
        order: List<String> = catalog,
        hasCustomOrder: Boolean = false,
        pin: List<String> = listOf("calculator"),
        favCount: Int = 1,
        hide: List<String> = emptyList(),
    ): String {
        val catJson = catalog.joinToString(",") { "\"$it\"" }
        val ordJson = order.joinToString(",") { "\"$it\"" }
        val pinJson = pin.joinToString(",") { "\"$it\"" }
        val hideJson = hide.joinToString(",") { "\"$it\"" }
        val stateBody = """
            "profile":"$profile","shape":"$shape","cols":$cols,"layout":"$layout","homeStyle":"${if (layout == "cat") "grid" else layout}",
            "todayAuto":false,"hasToday":true,"showToday":true,"lowPerf":false,
            "rev":"$rev","catalog":[$catJson],"order":[$ordJson],"hasCustomOrder":$hasCustomOrder,
            "pin":[$pinJson],"favCount":$favCount,"hasFav":${favCount > 0},"hide":[$hideJson]
        """.trimIndent()
        return if (type == "ack") {
            """{"app":"bandbox-home","v":1,"type":"ack","id":"$id","ok":true,"rev":"$rev","state":{$stateBody}}"""
        } else {
            """{"app":"bandbox-home","v":1,"type":"state","id":"$id",$stateBody}"""
        }
    }

    private fun waitUntil(timeoutMs: Long = 2_000L, cond: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (cond()) return
            Thread.sleep(10)
        }
        assertTrue("condition timed out", cond())
    }

    @Test
    fun `disconnected editing keeps draft and reconnect saves cleanly`() = runBlocking {
        val client = FakeClient()
        var revCounter = 1
        client.onSend = { c, app, json ->
            val obj = JsonParser.parseString(json).asJsonObject
            val id = obj["id"].asString
            when (obj["type"].asString) {
                "get" -> c.emitIncoming(app, "state", sampleStateJson(id = id, rev = "rev-$revCounter"))
                "set" -> {
                    revCounter++
                    val ord = obj["order"].asJsonArray.map { it.asString }
                    c.emitIncoming(app, "ack", sampleStateJson(id = id, type = "ack", rev = "rev-$revCounter", order = ord, hasCustomOrder = true))
                }
            }
            SendResult(ok = true)
        }
        val repo = HomeLayoutRepository(client, probeTimeoutMillis = 200, replyTimeoutMillis = 300, ensureConnectedTimeoutMillis = 100)
        val vm = HomeLayoutViewModel(client, repo, CoroutineScope(SupervisorJob() + Dispatchers.Default))
        vm.load()
        waitUntil { vm.uiState.value.status == HomeLayoutLoadStatus.Ready }

        // Move RSS to first normal slot while disconnected.
        client.connection.value = ConnectionState.DISCONNECTED
        waitUntil { vm.uiState.value.connection == ConnectionState.DISCONNECTED }
        vm.moveToolToNormalIndex("rss", 0)
        assertTrue(vm.uiState.value.draft!!.isDirty)
        assertEquals("rss", vm.uiState.value.normalToolIds.first())
        assertEquals(1, vm.uiState.value.previewPage)

        // Undo and redo via move.
        vm.undo()
        assertFalse(vm.uiState.value.draft!!.isDirty)
        vm.moveToolToNormalIndex("rss", 0)
        assertTrue(vm.uiState.value.draft!!.isDirty)

        // Reconnect and save.
        client.connection.value = ConnectionState.CONNECTED
        vm.requestSave()
        waitUntil { vm.uiState.value.notice?.text == "已保存到手环" }
        assertFalse(vm.uiState.value.draft!!.isDirty)
        vm.clear()
    }

    @Test
    fun `blocks overwrite when device switched`() = runBlocking {
        val client = FakeClient("小米手环 10")
        client.onSend = { c, app, json ->
            val id = JsonParser.parseString(json).asJsonObject["id"].asString
            c.emitIncoming(app, "state", sampleStateJson(id = id))
            SendResult(ok = true)
        }
        val repo = HomeLayoutRepository(client, probeTimeoutMillis = 200, replyTimeoutMillis = 300, ensureConnectedTimeoutMillis = 100)
        val vm = HomeLayoutViewModel(client, repo, CoroutineScope(SupervisorJob() + Dispatchers.Default))
        vm.load()
        waitUntil { vm.uiState.value.status == HomeLayoutLoadStatus.Ready }

        client.device.value = ConnectedDevice("小米手环 9", "0.2.5")
        waitUntil { vm.uiState.value.deviceMismatch }
        vm.moveToolToNormalIndex("rss", 0)
        vm.requestSave()
        assertTrue(vm.uiState.value.notice?.text?.contains("禁止直接覆盖") == true)
        vm.clear()
    }

    @Test
    fun `handles conflict, keep draft rebase, write failure, ack timeout, old watch, and circle device`() = runBlocking {
        // 1) Old watch: heartbeat alive but get times out.
        val oldWatch = FakeClient(probeOk = true)
        val oldVm = HomeLayoutViewModel(
            oldWatch,
            HomeLayoutRepository(oldWatch, probeTimeoutMillis = 80, replyTimeoutMillis = 100, ensureConnectedTimeoutMillis = 50),
            CoroutineScope(SupervisorJob() + Dispatchers.Default),
        )
        oldVm.load()
        waitUntil { oldVm.uiState.value.status is HomeLayoutLoadStatus.Unsupported }
        assertTrue((oldVm.uiState.value.status as HomeLayoutLoadStatus.Unsupported).message.contains("版本较旧"))
        oldVm.clear()

        // 2) Circle watch rejected.
        val circleClient = FakeClient("Xiaomi Watch S4")
        circleClient.onSend = { c, app, json ->
            val id = JsonParser.parseString(json).asJsonObject["id"].asString
            c.emitIncoming(app, "state", sampleStateJson(id = id, profile = "watch466", shape = "circle", cols = 3))
            SendResult(ok = true)
        }
        val circleVm = HomeLayoutViewModel(
            circleClient,
            HomeLayoutRepository(circleClient, probeTimeoutMillis = 80, replyTimeoutMillis = 100, ensureConnectedTimeoutMillis = 50),
            CoroutineScope(SupervisorJob() + Dispatchers.Default),
        )
        circleVm.load()
        waitUntil { circleVm.uiState.value.status is HomeLayoutLoadStatus.Unsupported }
        assertTrue((circleVm.uiState.value.status as HomeLayoutLoadStatus.Unsupported).message.contains("圆屏"))
        circleVm.clear()

        // 3) Conflict + write-failed + lost ack retry reusing same request id.
        val client = FakeClient("小米手环 10")
        val setIds = mutableListOf<String>()
        var mode = "conflict"
        client.onSend = { c, app, json ->
            val obj = JsonParser.parseString(json).asJsonObject
            val id = obj["id"].asString
            if (obj["type"].asString == "get") {
                c.emitIncoming(app, "state", sampleStateJson(id = id, rev = "rev-1", layout = "cat"))
            } else {
                setIds += id
                when (mode) {
                    "conflict" -> {
                        val latest = sampleStateJson(id = id, rev = "rev-2", layout = "cat")
                        val latestObj = JsonParser.parseString(latest).asJsonObject
                        latestObj.addProperty("type", "err")
                        latestObj.addProperty("reason", "conflict")
                        latestObj.add("state", JsonParser.parseString(sampleStateJson(id = id, rev = "rev-2", layout = "cat")).asJsonObject)
                        c.emitIncoming(app, "err", latestObj.toString())
                    }
                    "write-fail" -> {
                        c.emitIncoming(app, "err", """{"app":"bandbox-home","v":1,"type":"err","id":"$id","reason":"write-failed"}""")
                    }
                    "drop-ack" -> Unit
                    "ack" -> {
                        c.emitIncoming(app, "ack", sampleStateJson(id = id, type = "ack", rev = "rev-3", layout = "list"))
                    }
                }
            }
            SendResult(ok = true)
        }
        val vm = HomeLayoutViewModel(
            client,
            HomeLayoutRepository(client, probeTimeoutMillis = 80, replyTimeoutMillis = 120, ensureConnectedTimeoutMillis = 50),
            CoroutineScope(SupervisorJob() + Dispatchers.Default),
        )
        vm.load()
        waitUntil { vm.uiState.value.status == HomeLayoutLoadStatus.Ready }

        // Applying preview style on cat mode shows confirm dialog.
        vm.selectPreviewStyle("list")
        vm.setApplyStyleOnSave(true)
        vm.requestSave()
        assertTrue(vm.uiState.value.showStyleSwitchConfirm)
        vm.confirmStyleSwitchAndSave()
        waitUntil { vm.uiState.value.conflictState != null }

        // Keep draft rebase onto latest rev-2.
        vm.resolveConflictKeepDraft()
        assertEquals("rev-2", vm.uiState.value.draft!!.base.rev)

        // Write failure shows error (never falsely reports saved).
        mode = "write-fail"
        vm.confirmStyleSwitchAndSave()
        waitUntil { !vm.uiState.value.saving && vm.uiState.value.notice?.kind == HomeLayoutNoticeKind.ERROR }

        // Lost ack reports unconfirmed and preserves retry id for idempotent resend.
        mode = "drop-ack"
        vm.confirmStyleSwitchAndSave()
        waitUntil { !vm.uiState.value.saving && vm.uiState.value.notice?.text?.contains("未收到保存确认") == true }
        val retryId = vm.uiState.value.pendingRetryId
        assertNotNull(retryId)

        // Retry reuses same id and succeeds.
        mode = "ack"
        vm.confirmStyleSwitchAndSave()
        waitUntil { vm.uiState.value.notice?.text == "已保存到手环" }
        assertEquals(retryId, setIds.last())
        assertNull(vm.uiState.value.pendingRetryId)
        vm.clear()
    }

    @Test
    fun `restoreDefaultOrder keeps pin, fav, and hide untouched`() = runBlocking {
        val client = FakeClient("小米手环 10")
        client.onSend = { c, app, json ->
            val id = JsonParser.parseString(json).asJsonObject["id"].asString
            c.emitIncoming(
                app,
                "state",
                sampleStateJson(
                    id = id,
                    order = HomePreviewCatalog.defaultCatalogIds().reversed(),
                    hasCustomOrder = true,
                    pin = listOf("calculator"),
                    favCount = 3,
                    hide = listOf("fish"),
                ),
            )
            SendResult(ok = true)
        }
        val vm = HomeLayoutViewModel(
            client,
            HomeLayoutRepository(client, probeTimeoutMillis = 100, replyTimeoutMillis = 150, ensureConnectedTimeoutMillis = 50),
            CoroutineScope(SupervisorJob() + Dispatchers.Default),
        )
        vm.load()
        waitUntil { vm.uiState.value.status == HomeLayoutLoadStatus.Ready }

        vm.restoreDefaultOrder()
        val d = vm.uiState.value.draft!!
        assertTrue(d.clearOrder)
        assertEquals(listOf("calculator"), d.base.pin)
        assertEquals(3, d.base.favCount)
        assertEquals(listOf("fish"), d.base.hide)
        assertEquals(HomePreviewCatalog.defaultCatalogIds(), d.order)
        vm.clear()
    }
}
