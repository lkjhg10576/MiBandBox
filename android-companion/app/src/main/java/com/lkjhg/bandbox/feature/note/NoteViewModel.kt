package com.lkjhg.bandbox.feature.note

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import com.lkjhg.bandbox.core.di.AppContainer
import com.lkjhg.bandbox.core.transport.CompanionClient
import com.lkjhg.bandbox.core.transport.TransportErrorText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 便签发送页状态。 */
enum class NoteUiStatus { IDLE, SENDING, SENT }

/**
 * 手机闪传便签视图模型：标题 / 正文 / 字数 / 字节数 / 重名策略 / 状态 / 错误 / 保存名，
 * 发送走 [CompanionClient]，并监听 `note_ack` / `note_err` 回执。
 */
class NoteViewModel(
    private val client: CompanionClient = AppContainer.client,
    scopeOverride: CoroutineScope? = null,
    private val ackTimeoutMs: Long = ACK_TIMEOUT_MS,
) : ViewModel() {

    private val ownsScope = scopeOverride == null
    private val scope: CoroutineScope = scopeOverride ?: CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    var title by mutableStateOf("")
        private set
    var body by mutableStateOf("")
        private set
    var conflict by mutableStateOf(NoteProtocol.CONFLICT_MODES.RENAME)
        private set
    var status by mutableStateOf(NoteUiStatus.IDLE)
        private set
    var ackConfirmed by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var savedName by mutableStateOf<String?>(null)
        private set
    var overwritten by mutableStateOf(false)
        private set

    /** 正文字数（UTF-16 代码单元，与 JS `String.length` 一致）。 */
    val charCount: Int get() = body.length

    /** 正文 UTF-8 字节数。 */
    val byteCount: Int get() = NoteProtocol.byteLength(body)

    /** 校验通过才可发送。 */
    val canSend: Boolean get() = NoteProtocol.validateNoteInput(title, body).ok

    /** 发送成功后手环实际保存名对应的文案（真源在 [NoteProtocol.describeReply]）。 */
    val savedText: String?
        get() {
            if (status != NoteUiStatus.SENT) return null
            if (!ackConfirmed) {
                return "已发送至手环（未收到回执，请在手环「笔记本」确认）"
            }
            val name = savedName ?: return "手环已保存"
            return NoteProtocol.describeReply(
                NoteProtocol.NoteMessage(
                    app = NoteProtocol.APP_ID,
                    v = NoteProtocol.VERSION,
                    type = "note_ack",
                    name = name,
                    overwritten = overwritten,
                )
            ).text
        }

    private var pendingId: String? = null
    private var ackJob: Job? = null

    init {
        observeReplies()
    }

    fun onTitleChange(value: String) {
        title = value
        error = null
        resetCompletedStateIfEditable()
    }

    fun onBodyChange(value: String) {
        body = value
        error = null
        resetCompletedStateIfEditable()
    }

    fun selectConflict(mode: String) {
        conflict = NoteProtocol.normalizeConflict(mode)
        resetCompletedStateIfEditable()
    }

    private fun resetCompletedStateIfEditable() {
        if (status != NoteUiStatus.SENDING) {
            ackJob?.cancel()
            pendingId = null
            savedName = null
            overwritten = false
            ackConfirmed = false
            status = NoteUiStatus.IDLE
        }
    }

    fun send() {
        if (status == NoteUiStatus.SENDING) return
        val validation = NoteProtocol.validateNoteInput(title, body)
        if (!validation.ok) {
            error = NoteProtocol.ERROR_TEXT[validation.reason] ?: "便签内容无法发送"
            ackConfirmed = false
            status = NoteUiStatus.IDLE
            return
        }
        ackJob?.cancel()
        val id = NoteProtocol.makeId("np")
        pendingId = id
        savedName = null
        overwritten = false
        ackConfirmed = false
        status = NoteUiStatus.SENDING
        error = null
        val json = NoteProtocol.notePushMessage(title, body, conflict, id)
        scope.launch {
            val result = client.send(NoteProtocol.APP_ID, json)
            if (pendingId != id) return@launch
            if (!result.ok) {
                ackJob?.cancel()
                ackConfirmed = false
                status = NoteUiStatus.IDLE
                error = TransportErrorText.text(result.error)
                return@launch
            }
            if (status == NoteUiStatus.SENDING) {
                scheduleAckTimeout(id)
            }
        }
    }

    private fun scheduleAckTimeout(id: String) {
        ackJob?.cancel()
        ackJob = scope.launch {
            delay(ackTimeoutMs)
            if (status == NoteUiStatus.SENDING && pendingId == id) {
                ackConfirmed = false
                status = NoteUiStatus.SENT
                error = null
            }
        }
    }

    private fun observeReplies() {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            client.incoming.collect { incoming ->
                if (incoming.app != NoteProtocol.APP_ID) return@collect
                when (val parsed = NoteProtocol.parse(incoming.json)) {
                    is NoteProtocol.ParseResult.Failure -> Unit
                    is NoteProtocol.ParseResult.Success -> handle(parsed.msg)
                }
            }
        }
    }

    private fun handle(msg: NoteProtocol.NoteMessage) {
        val expected = pendingId
        if (expected != null && msg.id != null && msg.id != expected) return
        if (expected == null) return
        when (msg.type) {
            "note_ack" -> {
                ackJob?.cancel()
                savedName = msg.name
                overwritten = msg.overwritten == true
                ackConfirmed = true
                status = NoteUiStatus.SENT
                error = null
            }
            "note_err" -> {
                ackJob?.cancel()
                ackConfirmed = false
                status = NoteUiStatus.IDLE
                error = NoteProtocol.ERROR_TEXT[msg.reason] ?: ("失败：" + (msg.reason ?: "未知原因"))
            }
        }
    }

    override fun onCleared() {
        ackJob?.cancel()
        if (ownsScope) scope.cancel()
        super.onCleared()
    }

    companion object {
        /** 手环可能处于仅 inbox 缓存或单向通道，短暂等待回执后即收口提示完成。 */
        const val ACK_TIMEOUT_MS = 3_000L
    }
}
