package com.lkjhg.bandbox.feature.backup

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.lkjhg.bandbox.core.di.AppContainer
import com.lkjhg.bandbox.core.log.LogBus
import com.lkjhg.bandbox.core.transport.CompanionClient
import com.lkjhg.bandbox.core.transport.ConnectionState
import com.lkjhg.bandbox.core.transport.IncomingMessage
import com.lkjhg.bandbox.core.transport.TransportErrorText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** 备份页状态机。 */
enum class BackupStatus {
    /** 空闲。 */
    IDLE,

    /** 正在接收手环备份（watch → phone）。 */
    RECEIVING,

    /** 备份已保存。 */
    RECEIVED,

    /** 正在向手环下发恢复包（phone → watch）。 */
    RESTORING,

    /** 手环已暂存恢复包，等待冷启动提交。 */
    STAGED,

    /** 失败（错误见 [BackupUiState.error]）。 */
    FAILED,
}

/** 备份页不可变 UI 状态。 */
data class BackupUiState(
    val connected: Boolean = false,
    val reconnecting: Boolean = false,
    /** 手环停留在「数据备份与恢复」页（收到 `backup_ready` / `backup_ping`）。 */
    val ready: Boolean = false,
    val status: BackupStatus = BackupStatus.IDLE,
    val progressReceived: Int = 0,
    val progressTotal: Int = 0,
    val entries: List<BackupEntry> = emptyList(),
    val error: String? = null,
    /** 中性提示（就绪 / 进度 / 完成说明）。 */
    val notice: String? = null,
    val lastFileName: String? = null,
)

/**
 * 全量备份与恢复状态机。
 *
 * - 只订阅 `bandbox-backup`（手环端备份页自订阅，不进 pushInbox）。
 * - 方向 A（手环 → 手机）：`backup_meta` 建会话 → 逐片回 `chunk_ack` →
 *   收齐校验 CRC32 → 校验 schema → [BackupStore.saveSnapshot] → 回 `backup_done`。
 * - 方向 B（手机 → 手环）：探活 → `restore_meta` → 等 `restore_accept` →
 *   逐片发送（每片等 `chunk_ack`，超时重发 ≤ [MAX_CHUNK_RETRIES] 次）→ 等 `restore_staged`。
 * - 所有等待都有超时，并同时监听连接断开；失败一律给出明确文案。
 * - 日志只写类型 / 片数 / 字节数，绝不写快照正文或 TOTP secret。
 */
class BackupViewModel(
    private val store: BackupStore,
    private val client: CompanionClient = AppContainer.client,
    private val logs: LogBus? = null,
    scopeOverride: CoroutineScope? = null,
    private val acceptTimeoutMs: Long = ACCEPT_TIMEOUT_MS,
    private val chunkAckTimeoutMs: Long = CHUNK_ACK_TIMEOUT_MS,
    private val stagedTimeoutMs: Long = STAGED_TIMEOUT_MS,
    private val linkProbeTimeoutMs: Long = LINK_PROBE_TIMEOUT_MS,
    private val maxChunkRetries: Int = MAX_CHUNK_RETRIES,
) : ViewModel() {

    private val ownsScope = scopeOverride == null
    private val scope: CoroutineScope =
        scopeOverride ?: CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _state = MutableStateFlow(BackupUiState())
    val state: StateFlow<BackupUiState> = _state.asStateFlow()

    /** 接收会话（watch → phone）。 */
    private class ReceiveSession(
        val id: String,
        val total: Int,
        val crc: String?,
        val totalBytes: Long,
    )

    private var receiveSession: ReceiveSession? = null
    private var chunkSession: BackupProtocol.ChunkSession? = null

    /** 下发恢复（phone → watch）等待中的事务：id → 回执 / 断连信号通道。 */
    private val waiters = ConcurrentHashMap<String, Channel<WaitSignal>>()

    /** 等待通道里的事件：一条协议回执，或连接断开。 */
    private sealed class WaitSignal {
        data class Msg(val msg: BackupProtocol.BackupMessage) : WaitSignal()
        object Lost : WaitSignal()
    }

    private var incomingJob: Job? = null
    private val txCounter = AtomicInteger(0)

    init {
        // 先同步启动入站监听，避免快速 / 同步回执早于订阅而丢失。
        incomingJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            client.incoming.collect {
                try {
                    handleIncoming(it)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // 单条坏消息不影响后续入站监听。
                }
            }
        }
        scope.launch {
            client.connection.collect { onConnection(it) }
        }
        refresh()
    }

    /** 页面重新进入前台：刷新列表并主动 ping 一次手环备份页。 */
    fun onScreenOpened() {
        refresh()
        scope.launch {
            runCatching { client.send(BackupProtocol.APP_ID, BackupProtocol.backupPingMessage(newTxId())) }
        }
    }

    fun refresh() {
        scope.launch {
            val entries = withContext(Dispatchers.IO) { runCatching { store.list() }.getOrDefault(emptyList()) }
            _state.update { it.copy(entries = entries) }
        }
    }

    // ------------------------------------------------------------------
    // 入站
    // ------------------------------------------------------------------

    private suspend fun handleIncoming(message: IncomingMessage) {
        if (message.app != BackupProtocol.APP_ID) return
        val parsed = BackupProtocol.parse(message.json)
        if (parsed !is BackupProtocol.ParseOutcome.Ok) return
        val msg = parsed.message
        // 先路由给可能正在等待该 id 的下发事务（通道无接收者也缓冲，不会丢快速回执）。
        msg.string("id")?.let { id -> waiters[id]?.trySend(WaitSignal.Msg(msg)) }

        when (msg.type) {
            BackupProtocol.MESSAGE_TYPES.BACKUP_READY,
            BackupProtocol.MESSAGE_TYPES.BACKUP_PING,
            -> _state.update {
                it.copy(ready = true, error = null, notice = "手环已在备份页就绪")
            }

            BackupProtocol.MESSAGE_TYPES.BACKUP_META -> onBackupMeta(msg)

            BackupProtocol.MESSAGE_TYPES.CHUNK -> onChunk(msg)

            BackupProtocol.MESSAGE_TYPES.ERR -> {
                val id = msg.string("id")
                if (id != null && id == receiveSession?.id) {
                    abortReceive(msg.string("reason") ?: BackupProtocol.ERRORS.BAD_TYPE)
                }
                // 下发侧 err 由 awaitMessage 取走，这里不重复处理。
            }

            else -> Unit
        }
    }

    private fun onBackupMeta(msg: BackupProtocol.BackupMessage) {
        val id = msg.string("id") ?: return
        val total = msg.int("totalChunks") ?: return
        if (total <= 0) {
            scope.launch { sendQuiet(BackupProtocol.errMessage(id, BackupProtocol.ERRORS.BAD_SEQ)) }
            return
        }
        receiveSession = ReceiveSession(
            id = id,
            total = total,
            crc = msg.string("crc"),
            totalBytes = msg.long("totalBytes") ?: 0L,
        )
        chunkSession = BackupProtocol.ChunkSession()
        log { "收到备份 meta：$total 片" }
        _state.update {
            it.copy(
                status = BackupStatus.RECEIVING,
                progressReceived = 0,
                progressTotal = total,
                error = null,
                notice = "正在接收手环备份…",
                lastFileName = null,
            )
        }
    }

    private suspend fun onChunk(msg: BackupProtocol.BackupMessage) {
        val session = receiveSession ?: return
        val id = msg.string("id") ?: return
        if (id != session.id) return
        val seq = msg.int("seq") ?: -1
        val cs = chunkSession ?: BackupProtocol.ChunkSession()
        when (val r = BackupProtocol.acceptChunk(cs, msg)) {
            is BackupProtocol.AcceptResult.Bad -> {
                awaitSend(BackupProtocol.errMessage(id, r.reason))
                abortReceive(r.reason)
            }

            is BackupProtocol.AcceptResult.Partial -> {
                awaitSend(BackupProtocol.chunkAckMessage(id, seq))
                _state.update {
                    it.copy(progressReceived = r.received, progressTotal = r.total)
                }
            }

            is BackupProtocol.AcceptResult.Done -> {
                awaitSend(BackupProtocol.chunkAckMessage(id, seq))
                finalizeReceive(session, r.text)
            }
        }
        chunkSession = cs
    }

    private suspend fun finalizeReceive(session: ReceiveSession, text: String) {
        val id = session.id
        if (session.crc != null && !BackupProtocol.verifyCrc(text, session.crc)) {
            awaitSend(BackupProtocol.errMessage(id, BackupProtocol.ERRORS.CRC_MISMATCH))
            receiveSession = null
            chunkSession = null
            log { "备份 CRC 校验失败，已丢弃" }
            _state.update {
                it.copy(status = BackupStatus.FAILED, error = reasonText(BackupProtocol.ERRORS.CRC_MISMATCH), notice = null)
            }
            return
        }
        when (val v = BackupProtocol.validateSnapshot(text)) {
            is BackupProtocol.Validation.Fail -> {
                awaitSend(BackupProtocol.errMessage(id, v.reason))
                receiveSession = null
                chunkSession = null
                log { "备份 schema 校验失败：${v.reason}" }
                _state.update {
                    it.copy(status = BackupStatus.FAILED, error = reasonText(v.reason), notice = null)
                }
                return
            }

            is BackupProtocol.Validation.Ok -> Unit
        }

        // 备份只能在手环应用停留在备份页时发起，当前连接设备就是来源机型；
        // 记下 SDK 上报的设备名，快照里的 profile id 作为导入场景的回退。
        val sourceDeviceName = client.device.value?.name ?: ""
        val saved = withContext(Dispatchers.IO) { store.saveSnapshot(text, sourceDeviceName) }
        receiveSession = null
        chunkSession = null
        saved.fold(
            onSuccess = { entry ->
                awaitSend(BackupProtocol.backupDoneMessage(id, true, entry.fileName))
                val entries = withContext(Dispatchers.IO) { runCatching { store.list() }.getOrDefault(emptyList()) }
                log { "备份已保存：${entry.fileName}（${entry.totalBytes}B）" }
                _state.update {
                    it.copy(
                        status = BackupStatus.RECEIVED,
                        progressReceived = session.total,
                        progressTotal = session.total,
                        entries = entries,
                        notice = "备份已保存：${entry.fileName}",
                        lastFileName = entry.fileName,
                        error = null,
                    )
                }
            },
            onFailure = { e ->
                awaitSend(BackupProtocol.errMessage(id, BackupProtocol.ERRORS.WRITE_FAILED))
                log { "备份保存失败：${e.message ?: "unknown"}" }
                _state.update {
                    it.copy(status = BackupStatus.FAILED, error = "保存备份失败：${e.message ?: "未知错误"}", notice = null)
                }
            },
        )
    }

    private fun abortReceive(reason: String) {
        receiveSession = null
        chunkSession = null
        _state.update {
            it.copy(status = BackupStatus.FAILED, error = reasonText(reason), notice = null)
        }
    }

    // ------------------------------------------------------------------
    // 下发恢复
    // ------------------------------------------------------------------

    /** 入口：要求手环先停留在备份页；随后在协程里执行下发。 */
    fun sendRestore(id: String) {
        val current = _state.value
        if (current.status == BackupStatus.RESTORING) return
        if (!current.connected) {
            failRestore(TransportErrorText.text(TransportErrorText.NOT_CONNECTED))
            return
        }
        if (!current.ready) {
            failRestore("请先在手环上打开「数据备份与恢复」页面")
            return
        }
        val entry = current.entries.firstOrNull { it.id == id }
        if (entry == null) {
            failRestore("找不到该快照")
            return
        }
        scope.launch {
            try {
                doRestore(entry)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                failRestore("恢复失败：${e.message ?: "未知错误"}")
            }
        }
    }

    private suspend fun doRestore(entry: BackupEntry) {
        val bytes = withContext(Dispatchers.IO) { store.read(entry.id) }
        if (bytes == null) {
            failRestore("读取快照失败")
            return
        }
        val json = String(bytes, Charsets.UTF_8)
        when (val v = BackupProtocol.validateSnapshot(json)) {
            is BackupProtocol.Validation.Fail -> {
                failRestore(reasonText(v.reason))
                return
            }

            is BackupProtocol.Validation.Ok -> Unit
        }

        val txId = newTxId()
        waiters[txId] = Channel(Channel.BUFFERED)
        _state.update {
            it.copy(
                status = BackupStatus.RESTORING,
                progressReceived = 0,
                progressTotal = 0,
                error = null,
                notice = "等待手环接受恢复包…",
            )
        }
        try {
            // 发送前双向探活：手环应用没应答就不发，避免把 SDK 发送成功当成送达。
            if (!client.probeLink(linkProbeTimeoutMs)) {
                failRestore(linkErrorText())
                return
            }

            val split = BackupProtocol.planChunks(txId, json)
            val meta = BackupProtocol.restoreMetaMessage(txId, json, BackupProtocol.SCHEMA_VERSION)
            val sent = client.send(BackupProtocol.APP_ID, meta)
            if (!sent.ok) {
                failRestore(TransportErrorText.text(sent.error))
                return
            }
            _state.update { it.copy(progressTotal = split.total) }

            when (val accept = awaitMessage(txId, setOf(RESTORE_ACCEPT, BackupProtocol.MESSAGE_TYPES.ERR), acceptTimeoutMs)) {
                is WaitOutcome.Lost -> {
                    failRestore(TransportErrorText.text(TransportErrorText.LINK_LOST))
                    return
                }

                is WaitOutcome.Timeout -> {
                    failRestore("手环未响应恢复请求，请确认停留在备份页后重试")
                    return
                }

                is WaitOutcome.Message -> {
                    if (accept.msg.type == BackupProtocol.MESSAGE_TYPES.ERR) {
                        failRestore(reasonText(accept.msg.string("reason") ?: BackupProtocol.ERRORS.BAD_TYPE))
                        return
                    }
                }
            }

            for (seq in 0 until split.total) {
                val ok = sendChunkWithRetry(txId, seq, split.total, split.chunks[seq])
                if (!ok) return
                val percent = (seq + 1) * 100 / split.total
                _state.update {
                    it.copy(progressReceived = seq + 1, notice = "接收中 $percent%")
                }
            }

            when (val staged = awaitMessage(txId, setOf(RESTORE_STAGED, BackupProtocol.MESSAGE_TYPES.ERR), stagedTimeoutMs)) {
                is WaitOutcome.Lost ->
                    failRestore(TransportErrorText.text(TransportErrorText.LINK_LOST))

                is WaitOutcome.Timeout ->
                    failRestore("等待手环确认超时，请重新发送")

                is WaitOutcome.Message -> {
                    when {
                        staged.msg.type == BackupProtocol.MESSAGE_TYPES.ERR ->
                            failRestore(reasonText(staged.msg.string("reason") ?: BackupProtocol.ERRORS.BAD_TYPE))

                        staged.msg.bool("ok") == true -> {
                            log { "恢复包已被手环暂存：$txId" }
                            _state.update {
                                it.copy(
                                    status = BackupStatus.STAGED,
                                    notice = "恢复包已就绪，退出并重新打开 BandBox 后自动恢复",
                                    error = null,
                                )
                            }
                        }

                        else ->
                            failRestore(reasonText(staged.msg.string("reason") ?: BackupProtocol.ERRORS.WRITE_FAILED))
                    }
                }
            }
        } finally {
            waiters.remove(txId)?.close()
        }
    }

    /** 逐片发送，每片等 `chunk_ack`；超时重发最多 [maxChunkRetries] 次。 */
    private suspend fun sendChunkWithRetry(txId: String, seq: Int, total: Int, data: String): Boolean {
        var attempt = 0
        while (true) {
            val frame = BackupProtocol.chunkMessage(txId, seq, total, data, BackupProtocol.crcHex(data))
            val sent = client.send(BackupProtocol.APP_ID, frame)
            if (!sent.ok) {
                failRestore(TransportErrorText.text(sent.error))
                return false
            }
            val ack = awaitMessage(
                id = txId,
                types = setOf(CHUNK_ACK, BackupProtocol.MESSAGE_TYPES.ERR),
                timeoutMs = chunkAckTimeoutMs,
                predicate = { it.int("seq") == seq },
            )
            when (ack) {
                is WaitOutcome.Message -> {
                    if (ack.msg.type == BackupProtocol.MESSAGE_TYPES.ERR) {
                        failRestore(reasonText(ack.msg.string("reason") ?: BackupProtocol.ERRORS.BAD_TYPE))
                        return false
                    }
                    return true
                }

                is WaitOutcome.Lost -> {
                    failRestore(TransportErrorText.text(TransportErrorText.LINK_LOST))
                    return false
                }

                is WaitOutcome.Timeout -> {
                    attempt++
                    if (attempt > maxChunkRetries) {
                        failRestore("第 ${seq + 1}/$total 片重发 $maxChunkRetries 次仍无回执，请重试")
                        return false
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // 导入 / 导出 / 删除
    // ------------------------------------------------------------------

    fun importFrom(uri: String) {
        scope.launch {
            val result = withContext(Dispatchers.IO) { store.importFrom(uri) }
            val entries = withContext(Dispatchers.IO) { runCatching { store.list() }.getOrDefault(emptyList()) }
            result.fold(
                onSuccess = { entry ->
                    _state.update {
                        it.copy(entries = entries, notice = "导入成功：${entry.fileName}", error = null)
                    }
                },
                onFailure = { e ->
                    _state.update { it.copy(entries = entries, error = importErrorText(e), notice = null) }
                },
            )
        }
    }

    fun exportTo(id: String, uri: String) {
        scope.launch {
            val result = withContext(Dispatchers.IO) { store.exportTo(uri, id) }
            result.fold(
                onSuccess = {
                    _state.update { it.copy(notice = "导出成功", error = null) }
                },
                onFailure = { e ->
                    _state.update { it.copy(error = exportErrorText(e), notice = null) }
                },
            )
        }
    }

    fun delete(id: String) {
        scope.launch {
            val ok = withContext(Dispatchers.IO) { store.delete(id) }
            val entries = withContext(Dispatchers.IO) { runCatching { store.list() }.getOrDefault(emptyList()) }
            _state.update {
                it.copy(
                    entries = entries,
                    notice = if (ok) "已删除快照" else "删除失败",
                    error = if (ok) null else "删除失败",
                )
            }
        }
    }

    // ------------------------------------------------------------------
    // 等待回执 / 小工具
    // ------------------------------------------------------------------

    private sealed class WaitOutcome {
        data class Message(val msg: BackupProtocol.BackupMessage) : WaitOutcome()
        object Timeout : WaitOutcome()
        object Lost : WaitOutcome()
    }

    /**
     * 等待某事务的某类回执；同时监听连接断开，并带超时。
     * [waiters] 通道无接收者也缓冲，快速回执 / 断连信号都不会丢。
     */
    private suspend fun awaitMessage(
        id: String,
        types: Set<String>,
        timeoutMs: Long,
        predicate: (BackupProtocol.BackupMessage) -> Boolean = { true },
    ): WaitOutcome {
        val channel = waiters[id] ?: return WaitOutcome.Timeout
        return withTimeoutOrNull(timeoutMs) {
            var result: WaitOutcome? = null
            while (result == null) {
                when (val signal = channel.receive()) {
                    is WaitSignal.Msg -> {
                        val msg = signal.msg
                        if (msg.type in types && predicate(msg)) {
                            result = WaitOutcome.Message(msg)
                        }
                    }

                    is WaitSignal.Lost -> result = WaitOutcome.Lost
                }
            }
            result
        } ?: WaitOutcome.Timeout
    }

    private suspend fun awaitSend(json: String) {
        try {
            client.send(BackupProtocol.APP_ID, json)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    private suspend fun sendQuiet(json: String) {
        try {
            client.send(BackupProtocol.APP_ID, json)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    private fun onConnection(state: ConnectionState) {
        val connected = state == ConnectionState.CONNECTED
        _state.update {
            it.copy(
                connected = connected,
                reconnecting = state == ConnectionState.CONNECTING,
                ready = if (connected) it.ready else false,
            )
        }
        // 断连：给所有正在等待回执的下发事务发信号，让它们立刻失败而不是等超时。
        if (!connected) {
            waiters.values.forEach { it.trySend(WaitSignal.Lost) }
        }
    }

    private fun failRestore(message: String) {
        _state.update { it.copy(status = BackupStatus.FAILED, error = message, notice = null) }
    }

    private fun linkErrorText(): String = if (client.connection.value == ConnectionState.CONNECTED) {
        TransportErrorText.text(TransportErrorText.LINK_UNRESPONSIVE)
    } else {
        TransportErrorText.text(TransportErrorText.NOT_CONNECTED)
    }

    private fun newTxId(): String =
        "bb-" + System.currentTimeMillis().toString(36) + "-" + txCounter.incrementAndGet()

    private inline fun log(block: () -> String) {
        logs?.add(com.lkjhg.bandbox.core.log.LogDirection.RX, BackupProtocol.APP_ID, block())
    }

    override fun onCleared() {
        incomingJob?.cancel()
        waiters.values.forEach { it.close() }
        waiters.clear()
        if (ownsScope) scope.cancel()
        super.onCleared()
    }

    companion object {
        const val RESTORE_ACCEPT = BackupProtocol.MESSAGE_TYPES.RESTORE_ACCEPT
        const val RESTORE_STAGED = BackupProtocol.MESSAGE_TYPES.RESTORE_STAGED
        const val CHUNK_ACK = BackupProtocol.MESSAGE_TYPES.CHUNK_ACK
        const val ERR = BackupProtocol.MESSAGE_TYPES.ERR

        /** 等待 `restore_accept` 的窗口。 */
        const val ACCEPT_TIMEOUT_MS = 8_000L

        /** 单片 `chunk_ack` 的等待窗口（超时即重发）。 */
        const val CHUNK_ACK_TIMEOUT_MS = 3_000L

        /** 等待 `restore_staged` 的窗口。 */
        const val STAGED_TIMEOUT_MS = 8_000L

        /** 同步前双向心跳探活超时。 */
        const val LINK_PROBE_TIMEOUT_MS = 2_000L

        /** 单片最大重发次数（不含首次）。 */
        const val MAX_CHUNK_RETRIES = 3

        fun reasonText(reason: String): String = when (reason) {
            BackupProtocol.ERRORS.BAD_JSON -> "消息格式错误"
            BackupProtocol.ERRORS.BAD_APP -> "协议应用标识错误"
            BackupProtocol.ERRORS.VERSION -> "协议版本不兼容"
            BackupProtocol.ERRORS.BAD_TYPE -> "未知消息类型"
            BackupProtocol.ERRORS.BAD_SEQ -> "分片序号错误"
            BackupProtocol.ERRORS.CRC_MISMATCH -> "备份校验失败（CRC32 不匹配）"
            BackupProtocol.ERRORS.BAD_SCHEMA -> "快照 schema 不合法"
            BackupProtocol.ERRORS.BAD_SCHEMA_VERSION -> "快照版本不受支持"
            BackupProtocol.ERRORS.BAD_SNAPSHOT -> "快照数据不合法"
            BackupProtocol.ERRORS.BAD_KV -> "快照 KV 数据不合法"
            BackupProtocol.ERRORS.BAD_NOTES -> "快照笔记数据不合法"
            BackupProtocol.ERRORS.BAD_LYRICS -> "快照歌词数据不合法"
            BackupProtocol.ERRORS.STORAGE_FULL -> "手环存储空间不足"
            BackupProtocol.ERRORS.WRITE_FAILED -> "写入失败"
            else -> "失败：$reason"
        }

        fun importErrorText(e: Throwable): String {
            val reason = e.message
            return if (reason != null && reason in PROTOCOL_REASONS) {
                reasonText(reason)
            } else {
                "导入失败：${reason ?: "未知错误"}"
            }
        }

        fun exportErrorText(e: Throwable): String = "导出失败：${e.message ?: "未知错误"}"

        private val PROTOCOL_REASONS = setOf(
            BackupProtocol.ERRORS.BAD_JSON,
            BackupProtocol.ERRORS.BAD_APP,
            BackupProtocol.ERRORS.VERSION,
            BackupProtocol.ERRORS.BAD_TYPE,
            BackupProtocol.ERRORS.BAD_SEQ,
            BackupProtocol.ERRORS.CRC_MISMATCH,
            BackupProtocol.ERRORS.BAD_SCHEMA,
            BackupProtocol.ERRORS.BAD_SCHEMA_VERSION,
            BackupProtocol.ERRORS.BAD_SNAPSHOT,
            BackupProtocol.ERRORS.BAD_KV,
            BackupProtocol.ERRORS.BAD_NOTES,
            BackupProtocol.ERRORS.BAD_LYRICS,
            BackupProtocol.ERRORS.STORAGE_FULL,
            BackupProtocol.ERRORS.WRITE_FAILED,
        )

        /** 生产工厂：私有目录 + 真机通道客户端。 */
        fun factory(context: Context): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val app = context.applicationContext
                BackupViewModel(
                    store = BackupStore(
                        // root = filesDir，dirName = "backups" → filesDir/backups/…
                        SafBackupStorage(app, app.filesDir),
                    ),
                    client = AppContainer.client,
                    logs = AppContainer.logs,
                )
            }
        }
    }
}
