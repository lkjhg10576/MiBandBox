package com.lkjhg.bandbox.feature.backup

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
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

private fun typeOf(json: String): String = try {
    JsonParser.parseString(json).asJsonObject.get("type")?.asString ?: "bad-json"
} catch (_: Exception) {
    "bad-json"
}

private fun idOf(json: String): String = try {
    JsonParser.parseString(json).asJsonObject.get("id")?.asString ?: ""
} catch (_: Exception) {
    ""
}

private fun reasonOf(json: String): String =
    JsonParser.parseString(json).asJsonObject.get("reason")?.asString ?: ""

/**
 * [BackupViewModel] 纯 JVM 单测：手环 → 手机接收（收齐 / CRC 失败 / 乱序）、
 * 手机 → 手环下发（重试 / 未就绪 / 探活失败 / 超时 / 断连）。
 */
class BackupViewModelTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private class FakeClient(
        initialConnection: ConnectionState = ConnectionState.CONNECTED,
        private val onSend: suspend (FakeClient, String, String) -> SendResult = { _, _, _ ->
            SendResult(ok = true)
        },
    ) : CompanionClient {
        val connectionFlow = MutableStateFlow(initialConnection)
        override val connection: StateFlow<ConnectionState> = connectionFlow.asStateFlow()

        override val device: StateFlow<ConnectedDevice?> = MutableStateFlow(null)
        override val stats: StateFlow<TransportStats> = MutableStateFlow(TransportStats(0, 0, null))

        private val _incoming = MutableSharedFlow<IncomingMessage>(extraBufferCapacity = 64)
        override val incoming: SharedFlow<IncomingMessage> = _incoming.asSharedFlow()

        override val failureReason: StateFlow<String?> = MutableStateFlow(null)
        override val reconnectAttempt: StateFlow<Int> = MutableStateFlow(0)
        override val reconnectExhausted: StateFlow<Boolean> = MutableStateFlow(false)
        override val heartbeat: StateFlow<HeartbeatSnapshot> =
            MutableStateFlow(HeartbeatSnapshot(state = HeartbeatState.RESPONSIVE)).asStateFlow()

        var probeResult = true
        val sent = mutableListOf<Pair<String, String>>()

        override suspend fun probeLink(timeoutMillis: Long): Boolean = probeResult

        override suspend fun send(app: String, json: String): SendResult {
            sent += app to json
            return onSend(this, app, json)
        }

        override suspend fun ensureConnected(timeoutMillis: Long): Boolean =
            connectionFlow.value == ConnectionState.CONNECTED

        suspend fun emit(app: String, json: String) {
            _incoming.emit(
                IncomingMessage(
                    app = app,
                    type = typeOf(json),
                    json = json,
                    atMillis = 1L,
                ),
            )
        }

        override fun start() = Unit
        override fun stop() = Unit
        override fun restart() = Unit
    }

    private fun snapshotJson(
        exportedAt: Long = 1_700_000_000_000L,
        notes: List<Map<String, String>> = listOf(mapOf("name" to "工作备忘", "text" to "正文")),
    ): String = BackupProtocol.snapshotJson(
        appVersion = "0.3.0",
        deviceProfile = "band10",
        kv = mapOf("home" to "grid", "otp.accounts" to listOf(mapOf("id" to "a"))),
        notes = notes,
        lyrics = listOf(mapOf("name" to "晴天", "text" to "歌词")),
        exportedAt = exportedAt,
    )

    private fun newVm(
        client: FakeClient,
        store: BackupStore,
        acceptTimeoutMs: Long = 8_000L,
        chunkAckTimeoutMs: Long = 3_000L,
        stagedTimeoutMs: Long = 8_000L,
        linkProbeTimeoutMs: Long = 2_000L,
        maxChunkRetries: Int = BackupViewModel.MAX_CHUNK_RETRIES,
    ): Pair<BackupViewModel, CoroutineScope> {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val vm = BackupViewModel(
            store = store,
            client = client,
            scopeOverride = scope,
            acceptTimeoutMs = acceptTimeoutMs,
            chunkAckTimeoutMs = chunkAckTimeoutMs,
            stagedTimeoutMs = stagedTimeoutMs,
            linkProbeTimeoutMs = linkProbeTimeoutMs,
            maxChunkRetries = maxChunkRetries,
        )
        return vm to scope
    }

    private suspend fun awaitStatus(
        vm: BackupViewModel,
        timeoutMs: Long = 3_000L,
        predicate: (BackupStatus) -> Boolean,
    ) = withTimeout(timeoutMs) { vm.state.first { predicate(it.status) } }

    private suspend fun awaitState(
        vm: BackupViewModel,
        timeoutMs: Long = 3_000L,
        predicate: (BackupUiState) -> Boolean,
    ) = withTimeout(timeoutMs) { vm.state.first(predicate) }

    @Test
    fun `手环备份收齐校验保存并回 chunk_ack 与 backup_done`() = runBlocking {
        val client = FakeClient()
        val store = BackupStore(FileBackupStorage(tmp.root))
        val (vm, scope) = newVm(client, store)
        try {
            val json = snapshotJson()
            client.emit(BackupProtocol.APP_ID, BackupProtocol.backupMetaMessage("bk-1", json))
            assertEquals(BackupStatus.RECEIVING, vm.state.value.status)

            val split = BackupProtocol.splitChunks(json, BackupProtocol.MAX_PAYLOAD_BYTES)
            for (i in 0 until split.total) {
                client.emit(
                    BackupProtocol.APP_ID,
                    BackupProtocol.chunkMessage("bk-1", i, split.total, split.chunks[i]),
                )
            }

            val final = awaitStatus(vm) { it == BackupStatus.RECEIVED || it == BackupStatus.FAILED }
            assertEquals(BackupStatus.RECEIVED, final.status)
            assertNull(final.error)
            assertEquals(1, store.list().size)
            assertEquals(split.total, client.sent.count { typeOf(it.second) == "chunk_ack" })
            val done = client.sent.filter { typeOf(it.second) == "backup_done" }
            assertEquals(1, done.size)
            assertTrue(JsonParser.parseString(done[0].second).asJsonObject.get("ok").asBoolean)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `CRC 失败丢弃并回 err`() = runBlocking {
        val client = FakeClient()
        val store = BackupStore(FileBackupStorage(tmp.root))
        val (vm, scope) = newVm(client, store)
        try {
            val json = snapshotJson()
            val wrong = json + "x"
            val split = BackupProtocol.splitChunks(wrong, BackupProtocol.MAX_PAYLOAD_BYTES)
            val meta = BackupProtocol.encode(
                "backup_meta",
                linkedMapOf(
                    "id" to "bk-2",
                    "totalChunks" to split.total,
                    "totalBytes" to BackupProtocol.byteLength(wrong),
                    "crc" to BackupProtocol.crcHex(json),
                ),
            )
            client.emit(BackupProtocol.APP_ID, meta)
            for (i in 0 until split.total) {
                client.emit(
                    BackupProtocol.APP_ID,
                    BackupProtocol.chunkMessage("bk-2", i, split.total, split.chunks[i]),
                )
            }

            val final = awaitStatus(vm) { it == BackupStatus.FAILED || it == BackupStatus.RECEIVED }
            assertEquals(BackupStatus.FAILED, final.status)
            assertTrue(final.error?.contains("CRC") == true)
            assertTrue("CRC 失败的备份不应落盘", store.list().isEmpty())
            val errs = client.sent.filter { typeOf(it.second) == "err" }
            assertTrue(errs.isNotEmpty())
            assertEquals(BackupProtocol.ERRORS.CRC_MISMATCH, reasonOf(errs.last().second))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `乱序分片被拒绝且不影响后续按序重组`() = runBlocking {
        val client = FakeClient()
        val store = BackupStore(FileBackupStorage(tmp.root))
        val (vm, scope) = newVm(client, store)
        try {
            val json = snapshotJson()
            client.emit(BackupProtocol.APP_ID, BackupProtocol.backupMetaMessage("bk-3", json))
            // 先发 seq=1（应为 0）→ 严格顺序重组拒绝
            client.emit(BackupProtocol.APP_ID, BackupProtocol.chunkMessage("bk-3", 1, 2, "a"))

            val failed = awaitStatus(vm) { it == BackupStatus.FAILED || it == BackupStatus.RECEIVED }
            assertEquals(BackupStatus.FAILED, failed.status)
            assertTrue(failed.error?.contains("分片序号") == true)
            assertTrue(store.list().isEmpty())
            assertEquals(
                BackupProtocol.ERRORS.BAD_SEQ,
                reasonOf(client.sent.last { typeOf(it.second) == "err" }.second),
            )

            // 新会话按序收齐 → 正常重组保存
            client.emit(BackupProtocol.APP_ID, BackupProtocol.backupMetaMessage("bk-4", json))
            val split = BackupProtocol.splitChunks(json, BackupProtocol.MAX_PAYLOAD_BYTES)
            for (i in 0 until split.total) {
                client.emit(
                    BackupProtocol.APP_ID,
                    BackupProtocol.chunkMessage("bk-4", i, split.total, split.chunks[i]),
                )
            }
            val ok = awaitStatus(vm) { it == BackupStatus.RECEIVED || it == BackupStatus.FAILED }
            assertEquals(BackupStatus.RECEIVED, ok.status)
            assertEquals(1, store.list().size)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `恢复逐片等 ack 且首片超时重发`() = runBlocking {
        val client = FakeClient()
        val store = BackupStore(FileBackupStorage(tmp.root))
        val entry = store.saveSnapshot(snapshotJson()).getOrThrow()
        val split = BackupProtocol.splitChunks(
            store.read(entry.id)!!.toString(Charsets.UTF_8),
            BackupProtocol.MAX_PAYLOAD_BYTES,
        )
        val chunkZeroSends = intArrayOf(0)

        val sendingClient = FakeClient(
            onSend = { c, _, frame ->
                val type = typeOf(frame)
                val id = idOf(frame)
                when (type) {
                    "restore_meta" -> {
                        c.emit(BackupProtocol.APP_ID, BackupProtocol.restoreAcceptMessage(id))
                    }

                    "chunk" -> {
                        val seq = JsonParser.parseString(frame).asJsonObject.get("seq").asInt
                        if (seq == 0) {
                            chunkZeroSends[0]++
                            if (chunkZeroSends[0] >= 2) {
                                c.emit(BackupProtocol.APP_ID, BackupProtocol.chunkAckMessage(id, 0))
                            }
                        } else {
                            c.emit(BackupProtocol.APP_ID, BackupProtocol.chunkAckMessage(id, seq))
                        }
                        if (seq == split.total - 1) {
                            c.emit(BackupProtocol.APP_ID, BackupProtocol.restoreStagedMessage(id, true))
                        }
                    }
                }
                SendResult(ok = true)
            },
        )
        val (vm, scope) = newVm(
            sendingClient,
            store,
            acceptTimeoutMs = 500L,
            chunkAckTimeoutMs = 80L,
            stagedTimeoutMs = 500L,
        )
        try {
            sendingClient.emit(
                BackupProtocol.APP_ID,
                BackupProtocol.backupReadyMessage("rdy"),
            )
            awaitState(vm) { it.entries.isNotEmpty() }
            assertTrue(vm.state.value.ready)

            vm.sendRestore(entry.id)
            val final = awaitStatus(vm) { it == BackupStatus.STAGED || it == BackupStatus.FAILED }
            assertEquals(BackupStatus.STAGED, final.status)
            assertNull(final.error)
            assertTrue(final.notice?.contains("自动恢复") == true)
            assertEquals("首片应重发一次", 2, chunkZeroSends[0])
        } finally {
            scope.cancel()
        }
    }

    /**
     * 回归：发送端停等 2s 未收到 ack 会重发同一 seq。接收端必须把重复 seq 当
     * 「ack 丢失」补 ack 继续，而不是判 BAD_SEQ 中止整单备份。
     */
    @Test
    fun `手环重发同一 seq 时不中止且继续收齐`() = runBlocking {
        val client = FakeClient()
        val store = BackupStore(FileBackupStorage(tmp.root))
        val (vm, scope) = newVm(client, store)
        try {
            val json = snapshotJson()
            client.emit(BackupProtocol.APP_ID, BackupProtocol.backupMetaMessage("bk-retry", json))
            val split = BackupProtocol.splitChunks(json, BackupProtocol.CHUNK_LIMIT)

            // seq=0 连发两次（模拟 ack 丢失重发）
            client.emit(
                BackupProtocol.APP_ID,
                BackupProtocol.chunkMessage("bk-retry", 0, split.total, split.chunks[0]),
            )
            client.emit(
                BackupProtocol.APP_ID,
                BackupProtocol.chunkMessage("bk-retry", 0, split.total, split.chunks[0]),
            )

            val final = awaitStatus(vm) { it == BackupStatus.RECEIVED || it == BackupStatus.FAILED }
            assertEquals(BackupStatus.RECEIVED, final.status)
            assertNull(final.error)
            assertEquals(1, store.list().size)
            assertEquals(split.total, client.sent.count { typeOf(it.second) == "chunk_ack" })
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `手环未在备份页时拒绝下发且不发数据`() = runBlocking {
        val client = FakeClient()
        val store = BackupStore(FileBackupStorage(tmp.root))
        val entry = store.saveSnapshot(snapshotJson()).getOrThrow()
        val (vm, scope) = newVm(client, store)
        try {
            awaitState(vm) { it.entries.isNotEmpty() }
            vm.sendRestore(entry.id)
            assertEquals(BackupStatus.FAILED, vm.state.value.status)
            assertTrue(vm.state.value.error?.contains("请先在手环上打开") == true)
            assertTrue("未就绪时不应发任何数据", client.sent.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `探活失败拦截下发`() = runBlocking {
        val client = FakeClient().apply { probeResult = false }
        val store = BackupStore(FileBackupStorage(tmp.root))
        val entry = store.saveSnapshot(snapshotJson()).getOrThrow()
        val (vm, scope) = newVm(client, store)
        try {
            client.emit(BackupProtocol.APP_ID, BackupProtocol.backupReadyMessage("rdy"))
            awaitState(vm) { it.entries.isNotEmpty() && it.ready }
            vm.sendRestore(entry.id)
            val final = awaitStatus(vm) { it == BackupStatus.FAILED }
            assertEquals(BackupStatus.FAILED, final.status)
            assertTrue(final.error?.contains("未响应") == true)
            assertTrue(client.sent.none { typeOf(it.second) == "restore_meta" })
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `restore_accept 超时给明确错误且不发分片`() = runBlocking {
        val client = FakeClient()
        val store = BackupStore(FileBackupStorage(tmp.root))
        val entry = store.saveSnapshot(snapshotJson()).getOrThrow()
        val (vm, scope) = newVm(client, store, acceptTimeoutMs = 60L)
        try {
            client.emit(BackupProtocol.APP_ID, BackupProtocol.backupReadyMessage("rdy"))
            awaitState(vm) { it.entries.isNotEmpty() && it.ready }
            vm.sendRestore(entry.id)
            val final = awaitStatus(vm) { it == BackupStatus.FAILED || it == BackupStatus.STAGED }
            assertEquals(BackupStatus.FAILED, final.status)
            assertTrue(final.error?.contains("未响应") == true)
            assertTrue(client.sent.none { typeOf(it.second) == "chunk" })
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `等待分片回执时断连立即失败`() = runBlocking {
        val client = FakeClient(
            onSend = { c, _, frame ->
                when (typeOf(frame)) {
                    "restore_meta" -> c.emit(BackupProtocol.APP_ID, BackupProtocol.restoreAcceptMessage(idOf(frame)))
                    "chunk" -> c.connectionFlow.value = ConnectionState.DISCONNECTED
                }
                SendResult(ok = true)
            },
        )
        val store = BackupStore(FileBackupStorage(tmp.root))
        val entry = store.saveSnapshot(snapshotJson()).getOrThrow()
        val (vm, scope) = newVm(client, store, chunkAckTimeoutMs = 500L)
        try {
            client.emit(BackupProtocol.APP_ID, BackupProtocol.backupReadyMessage("rdy"))
            awaitState(vm) { it.entries.isNotEmpty() && it.ready }
            vm.sendRestore(entry.id)
            val final = awaitStatus(vm) { it == BackupStatus.FAILED || it == BackupStatus.STAGED }
            assertEquals(BackupStatus.FAILED, final.status)
            assertTrue(final.error?.contains("连接已中断") == true)
        } finally {
            scope.cancel()
        }
    }
}
