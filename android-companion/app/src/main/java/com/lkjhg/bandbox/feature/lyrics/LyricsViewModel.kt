package com.lkjhg.bandbox.feature.lyrics

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lkjhg.bandbox.core.di.AppContainer
import com.lkjhg.bandbox.core.transport.ConnectionState
import com.lkjhg.bandbox.core.transport.CompanionClient
import com.lkjhg.bandbox.core.transport.IncomingMessage
import com.lkjhg.bandbox.core.transport.TransportErrorText
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.IOException

/** UI 发送态。 */
enum class LyricsStatus {
    /** 未选择文件 / 初始。 */
    IDLE,

    /** 已解析出可发送歌词。 */
    LOADED,

    /** 正在分片推送，等待手环回执。 */
    SENDING,

    /** 收到 ack。 */
    SENT,

    /** 解析失败 / 发送失败 / 收到 err / 超时。 */
    FAILED,
}

/** LRC 推送页的不可变 UI 状态。 */
data class LyricsUiState(
    val fileName: String? = null,
    val title: String = "",
    val lines: List<String> = emptyList(),
    val encodingLabel: String = "",
    val format: String = "plain",
    val hasTimestamp: Boolean = false,
    val status: LyricsStatus = LyricsStatus.IDLE,
    val progressReceived: Int = 0,
    val progressTotal: Int = 0,
    val savedName: String? = null,
    val error: String? = null,
    /** 手环已进入「从手机传输」页面（ready 或 pong）。 */
    val ready: Boolean = false,
    val connected: Boolean = false,
    /** 连接监督循环正在重连（区别于彻底未连接，文案不同）。 */
    val reconnecting: Boolean = false,
)

/**
 * LRC 歌词推送状态机。
 *
 * - 只订阅 `bandbox-lyrics`（与手环端一致：歌词页自订阅 interconnect，不进 pushInbox）。
 * - 进度完全以手环 `progress` 回执为准，不乐观递增。
 * - 收到 `ack` 才置 SENT；20 秒无回执视为超时失败。
 */
class LyricsViewModel(
    private val client: CompanionClient = AppContainer.client,
) : ViewModel() {

    private val _state = MutableStateFlow(LyricsUiState())
    val state: StateFlow<LyricsUiState> = _state.asStateFlow()

    /** 当前事务 id；回执只认它。 */
    private var txId: String? = null
    private var ackJob: Job? = null

    init {
        viewModelScope.launch {
            client.connection.collect { connection ->
                val connected = connection == ConnectionState.CONNECTED
                val reconnecting = connection == ConnectionState.CONNECTING
                _state.value = _state.value.copy(connected = connected, reconnecting = reconnecting)
                if (connected) sendHello()
            }
        }
        viewModelScope.launch {
            client.incoming.collect { handleIncoming(it) }
        }
    }

    /** 进入页面 / 重连时探活一次；手环会以 pong 回应并把手机标记为 ready。 */
    fun sendHello() {
        viewModelScope.launch {
            client.send(LyricsProtocol.APP_ID, LyricsProtocol.hello())
        }
    }

    private suspend fun handleIncoming(message: IncomingMessage) {
        // 其它三套协议的消息直接忽略（Contract F.5：不抛异常、不崩溃）。
        if (message.app != LyricsProtocol.APP_ID) return
        val parsed = LyricsProtocol.parse(message.json)
        if (parsed !is LyricsProtocol.ParseOutcome.Ok) return
        val msg = parsed.message

        when (msg.type) {
            "ready" -> {
                _state.value = _state.value.copy(ready = true)
                // 原样回 pong（transfer.ux:213-217）
                msg.string("id")?.let { id ->
                    client.send(LyricsProtocol.APP_ID, LyricsProtocol.pong(id))
                }
            }
            "pong" -> _state.value = _state.value.copy(ready = true)
            "progress" -> {
                if (msg.string("id") == txId && _state.value.status == LyricsStatus.SENDING) {
                    _state.value = _state.value.copy(
                        progressReceived = msg.int("received") ?: 0,
                        progressTotal = msg.int("total") ?: 0,
                    )
                }
            }
            "ack" -> {
                if (msg.string("id") != txId) return
                ackJob?.cancel()
                _state.value = _state.value.copy(
                    status = LyricsStatus.SENT,
                    savedName = msg.string("name"),
                    error = null,
                )
            }
            "err" -> {
                if (msg.string("id") != txId) return
                ackJob?.cancel()
                val reason = msg.string("reason") ?: LyricsProtocol.BAD_JSON
                _state.value = _state.value.copy(status = LyricsStatus.FAILED, error = errorText(reason))
            }
        }
    }

    /** 加载选中的文件字节：编码探测 + 时间轴剥离 + 标题清洗。 */
    fun loadFile(displayName: String?, bytes: ByteArray) {
        applyParsed(LrcParser.parseBytes(bytes, displayName), displayName)
    }

    /** 直接以文本加载（供粘贴/调试入口使用）。 */
    fun loadText(text: String, displayName: String? = null) {
        applyParsed(LrcParser.parseLrc(text, displayName), displayName)
    }

    /** 读取文件失败等场景的外部错误入口。 */
    fun reportError(message: String) {
        _state.value = _state.value.copy(status = LyricsStatus.FAILED, error = message)
    }

    private fun applyParsed(parsed: LrcParser.Parsed, displayName: String?) {
        if (!parsed.ok) {
            _state.value = _state.value.copy(
                fileName = displayName,
                title = "",
                lines = emptyList(),
                status = LyricsStatus.FAILED,
                error = parsed.reason ?: "解析失败",
                savedName = null,
                progressReceived = 0,
                progressTotal = 0,
            )
            return
        }
        _state.value = _state.value.copy(
            fileName = displayName,
            title = LrcParser.pickTitle(parsed, displayName),
            lines = parsed.lines,
            encodingLabel = parsed.encoding,
            format = parsed.format,
            hasTimestamp = parsed.hasTimestamp,
            status = LyricsStatus.LOADED,
            error = null,
            savedName = null,
            progressReceived = 0,
            progressTotal = 0,
        )
    }

    /**
     * 发送前检查：必须已连接、手环已 ready、有歌词且通过传输校验。
     * 单包 ≤ 12 KB 直接发 `lyrics`；否则按行分片，每片单独 `client.send`。
     */
    fun send() {
        val current = _state.value
        if (current.status == LyricsStatus.SENDING) return
        if (!current.connected) {
            fail(
                if (current.reconnecting) "手环连接中，请稍候…"
                else "手环未连接，请先连接手环"
            )
            return
        }
        if (!current.ready) {
            fail("请在手环上打开「歌词本 → 从手机传输」页面后重试")
            return
        }
        if (current.lines.isEmpty()) {
            fail("请先选择歌词文件")
            return
        }

        val check = LyricsProtocol.checkTransferable(current.title, current.lines)
        if (!check.ok) {
            fail(validateError(check))
            return
        }

        val plan = LyricsProtocol.planSend(current.title, current.lines)
        txId = plan.id
        ackJob?.cancel()
        _state.value = current.copy(
            status = LyricsStatus.SENDING,
            progressReceived = 0,
            progressTotal = if (plan.mode == "chunk") plan.total else 1,
            error = null,
            savedName = null,
        )
        ackJob = viewModelScope.launch {
            delay(ACK_TIMEOUT_MS)
            if (_state.value.status == LyricsStatus.SENDING && txId == plan.id) {
                _state.value = _state.value.copy(
                    status = LyricsStatus.FAILED,
                    error = "等待手环回执超时（20 秒），请重试",
                )
            }
        }

        viewModelScope.launch {
            try {
                if (plan.mode == "single") {
                    val result = client.send(LyricsProtocol.APP_ID, plan.json!!)
                    if (!result.ok) throw IOException(TransportErrorText.text(result.error))
                } else {
                    for ((seq, chunk) in plan.chunks.withIndex()) {
                        if (_state.value.status != LyricsStatus.SENDING) return@launch
                        val json = LyricsProtocol.chunkMessage(plan.id, seq, plan.total, plan.title!!, chunk)
                        val result = client.send(LyricsProtocol.APP_ID, json)
                        if (!result.ok) throw IOException(TransportErrorText.text(result.error))
                    }
                }
            } catch (e: Exception) {
                if (txId == plan.id) {
                    ackJob?.cancel()
                    _state.value = _state.value.copy(
                        status = LyricsStatus.FAILED,
                        error = "发送失败：${e.message ?: "未知错误"}",
                    )
                }
            }
        }
    }

    private fun fail(message: String) {
        _state.value = _state.value.copy(status = LyricsStatus.FAILED, error = message)
    }

    private fun validateError(check: LyricsProtocol.TransferCheck): String = when (check.reason) {
        "title-too-long" -> "标题过长（${check.bytes} 字节，上限 ${check.limit} 字节）"
        "line-too-long" -> "第 ${(check.lineIndex ?: 0) + 1} 行过长（${check.bytes} 字节，上限 ${check.limit} 字节），无法分片"
        else -> "内容无法传输：${check.reason}"
    }

    private fun errorText(reason: String): String {
        val base = LyricsProtocol.ERROR_TEXT[reason] ?: "失败：$reason"
        // 契约 B.1 的 not-armed 文案为「请在手环上打开『从手机传输』页面」，
        // UI 侧补一句更具体的操作路径（Phase-1.2 要求引导到「歌词本 → 从手机传输」）。
        return if (reason == LyricsProtocol.NOT_ARMED) {
            "$base；也可在「歌词本 → 从手机传输」中开启后重试"
        } else {
            base
        }
    }

    override fun onCleared() {
        ackJob?.cancel()
        super.onCleared()
    }

    companion object {
        const val ACK_TIMEOUT_MS = 20_000L
    }
}
