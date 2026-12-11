package com.lkjhg.bandbox.feature.qr

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import com.lkjhg.bandbox.core.di.AppContainer
import com.lkjhg.bandbox.core.transport.CompanionClient
import com.lkjhg.bandbox.core.transport.TransportErrorText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** 二维码导入页状态。 */
enum class QrUiStatus { IDLE, SENDING, SENT, DUPLICATE }

/**
 * 二维码文本导入视图模型：文本 / 字节计数 / 状态 / 错误，发送走 [CompanionClient]，
 * 并监听 `qr_ack` / `qr_err` 回执（duplicate 时提示「手环已收藏过该内容」）。
 */
class QrViewModel : ViewModel() {

    private val client: CompanionClient get() = AppContainer.client
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    var text by mutableStateOf("")
        private set
    var status by mutableStateOf(QrUiStatus.IDLE)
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
            QrUiStatus.SENT -> "手环已保存，可在「我的收藏」查看"
            QrUiStatus.DUPLICATE -> "手环已收藏过该内容"
        }

    private var pendingId: String? = null

    init {
        observeReplies()
    }

    fun onTextChange(value: String) {
        text = value
        error = null
        if (status != QrUiStatus.SENDING) status = QrUiStatus.IDLE
    }

    fun send() {
        val cleaned = QrProtocol.clean(text)
        if (cleaned !is QrProtocol.CleanResult.Success) {
            val reason = (cleaned as QrProtocol.CleanResult.Failure).reason
            error = QrProtocol.ERROR_TEXT[reason] ?: "内容无法发送"
            status = QrUiStatus.IDLE
            return
        }
        val id = QrProtocol.makeId("qi")
        pendingId = id
        status = QrUiStatus.SENDING
        error = null
        val json = QrProtocol.qrImportMessage(cleaned.text, id)
        scope.launch {
            val result = client.send(QrProtocol.APP_ID, json)
            if (!result.ok) {
                status = QrUiStatus.IDLE
                error = TransportErrorText.text(result.error)
            }
        }
    }

    private fun observeReplies() {
        scope.launch {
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
        when (msg.type) {
            "qr_ack" -> {
                status = if (msg.duplicate == true) QrUiStatus.DUPLICATE else QrUiStatus.SENT
                error = null
            }
            "qr_err" -> {
                status = QrUiStatus.IDLE
                error = QrProtocol.ERROR_TEXT[msg.reason] ?: ("失败：" + (msg.reason ?: "未知原因"))
            }
        }
    }

    override fun onCleared() {
        scope.cancel()
        super.onCleared()
    }
}
