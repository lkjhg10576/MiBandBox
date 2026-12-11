package com.lkjhg.bandbox.feature.qr

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import com.lkjhg.bandbox.core.di.AppContainer
import com.lkjhg.bandbox.core.transport.CompanionClient
import com.lkjhg.bandbox.core.transport.ConnectionState
import com.lkjhg.bandbox.core.transport.TransportErrorText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** 二维码导入页状态。 */
enum class QrUiStatus { IDLE, SENDING, SENT, DUPLICATE }

/**
 * 二维码文本导入视图模型：文本 / 字节计数 / 状态 / 错误，发送走 [CompanionClient]，
 * 并监听 `qr_ack` / `qr_err` 回执（duplicate 时提示「手环已收藏过该内容」）。
 */
class QrViewModel(
    private val client: CompanionClient = AppContainer.client,
    scopeOverride: CoroutineScope? = null,
    private val ackTimeoutMs: Long = ACK_TIMEOUT_MS,
    private val linkProbeTimeoutMs: Long = LINK_PROBE_TIMEOUT_MS,
) : ViewModel() {

    private val ownsScope = scopeOverride == null
    private val scope: CoroutineScope = scopeOverride ?: CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    var text by mutableStateOf("")
        private set
    var status by mutableStateOf(QrUiStatus.IDLE)
        private set
    var ackConfirmed by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    /** 实时 UTF-8 字节数（上限 [QrProtocol.MAX_TEXT_BYTES]）。 */
    val byteCount: Int get() = QrProtocol.byteLength(text)

    /** 清洗后是否可发送。 */
    val canSend: Boolean get() = QrProtocol.clean(text) is QrProtocol.CleanResult.Success

    /** 成功 / 失败提示文案（真源在 [QrProtocol.describeReply]）。 */
    val statusText: String
        get() = when (status) {
            QrUiStatus.IDLE -> ""
            QrUiStatus.SENDING -> "发送中…"
            QrUiStatus.SENT -> if (ackConfirmed) {
                "手环已保存，可在「我的收藏」查看"
            } else {
                "手环应用在线，但未收到保存回执；请打开手环「二维码 → 从手机导入」后确认"
            }
            QrUiStatus.DUPLICATE -> "手环已收藏过该内容"
        }

    private var pendingId: String? = null
    private var ackJob: Job? = null

    init {
        observeReplies()
    }

    fun onTextChange(value: String) {
        text = value
        error = null
        if (status != QrUiStatus.SENDING) {
            ackJob?.cancel()
            pendingId = null
            ackConfirmed = false
            status = QrUiStatus.IDLE
        }
    }

    fun send() {
        if (status == QrUiStatus.SENDING) return
        val cleaned = QrProtocol.clean(text)
        if (cleaned !is QrProtocol.CleanResult.Success) {
            val reason = (cleaned as QrProtocol.CleanResult.Failure).reason
            error = QrProtocol.ERROR_TEXT[reason] ?: "内容无法发送"
            ackConfirmed = false
            status = QrUiStatus.IDLE
            return
        }
        ackJob?.cancel()
        val id = QrProtocol.makeId("qi")
        pendingId = id
        ackConfirmed = false
        status = QrUiStatus.SENDING
        error = null
        val json = QrProtocol.qrImportMessage(cleaned.text, id)
        scope.launch {
            // 发送前先做一次双向心跳探活：手环应用没应答就不发，避免把 SDK
            // 发送成功误当成已送达/已保存。
            if (!client.probeLink(linkProbeTimeoutMs)) {
                if (pendingId != id) return@launch
                ackJob?.cancel()
                pendingId = null
                ackConfirmed = false
                status = QrUiStatus.IDLE
                error = TransportErrorText.text(
                    if (client.connection.value == ConnectionState.CONNECTED) {
                        TransportErrorText.LINK_UNRESPONSIVE
                    } else {
                        TransportErrorText.NOT_CONNECTED
                    }
                )
                return@launch
            }
            val result = client.send(QrProtocol.APP_ID, json)
            if (pendingId != id) return@launch
            if (!result.ok) {
                ackJob?.cancel()
                ackConfirmed = false
                status = QrUiStatus.IDLE
                error = TransportErrorText.text(result.error)
                return@launch
            }
            if (status == QrUiStatus.SENDING) {
                scheduleAckTimeout(id)
            }
        }
    }

    /**
     * 回执等待窗口：
     * - 窗口内连接断开 → 终止并报「连接中断，未确认送达」；
     * - 到期后用双向心跳探活：手环应用有应答 = 在线但未回执；无应答 = 无法确认。
     *
     * 只有收到 `qr_ack` 才算「已保存」；超时不再乐观收口成「已发送」。
     */
    private fun scheduleAckTimeout(id: String) {
        ackJob?.cancel()
        ackJob = scope.launch {
            val lost = withTimeoutOrNull(ackTimeoutMs) {
                client.connection.first { it != ConnectionState.CONNECTED }
            }
            if (status != QrUiStatus.SENDING || pendingId != id) return@launch
            if (lost != null) {
                ackConfirmed = false
                status = QrUiStatus.IDLE
                error = TransportErrorText.text(TransportErrorText.LINK_LOST)
                return@launch
            }
            val responsive = client.probeLink(linkProbeTimeoutMs)
            if (status != QrUiStatus.SENDING || pendingId != id) return@launch
            ackConfirmed = false
            if (responsive) {
                status = QrUiStatus.SENT
                error = null
            } else {
                status = QrUiStatus.IDLE
                error = TransportErrorText.text(
                    if (client.connection.value == ConnectionState.CONNECTED) {
                        TransportErrorText.LINK_SILENT
                    } else {
                        TransportErrorText.LINK_LOST
                    }
                )
            }
        }
    }

    private fun observeReplies() {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            client.incoming.collect { incoming ->
                if (incoming.app != QrProtocol.APP_ID) return@collect
                when (val parsed = QrProtocol.parse(incoming.json)) {
                    is QrProtocol.ParseResult.Failure -> Unit
                    is QrProtocol.ParseResult.Success -> handle(parsed.msg)
                }
            }
        }
    }

    private fun handle(msg: QrProtocol.QrMessage) {
        val expected = pendingId
        if (expected != null && msg.id != null && msg.id != expected) return
        if (expected == null) return
        when (msg.type) {
            "qr_ack" -> {
                ackJob?.cancel()
                ackConfirmed = true
                status = if (msg.duplicate == true) QrUiStatus.DUPLICATE else QrUiStatus.SENT
                error = null
            }
            "qr_err" -> {
                ackJob?.cancel()
                pendingId = null
                ackConfirmed = false
                status = QrUiStatus.IDLE
                error = QrProtocol.ERROR_TEXT[msg.reason] ?: ("失败：" + (msg.reason ?: "未知原因"))
            }
        }
    }

    override fun onCleared() {
        ackJob?.cancel()
        if (ownsScope) scope.cancel()
        super.onCleared()
    }

    companion object {
        /** 等待落盘回执的窗口；到期后用双向心跳探活决定「在线未回执」还是「无响应」。 */
        const val ACK_TIMEOUT_MS = 5_000L

        /** 同步前 / 超时后的双向心跳探活超时。 */
        const val LINK_PROBE_TIMEOUT_MS = 2_000L
    }
}
