package com.lkjhg.bandbox.feature.note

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

/** 便签发送页状态。 */
enum class NoteUiStatus { IDLE, SENDING, SENT }

/**
 * 手机闪传便签视图模型：标题 / 正文 / 字数 / 字节数 / 重名策略 / 状态 / 错误 / 保存名，
 * 发送走 [CompanionClient]，并监听 `note_ack` / `note_err` 回执。
 */
class NoteViewModel : ViewModel() {

    private val client: CompanionClient get() = AppContainer.client
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    var title by mutableStateOf("")
        private set
    var body by mutableStateOf("")
        private set
    var conflict by mutableStateOf(NoteProtocol.CONFLICT_MODES.RENAME)
        private set
    var status by mutableStateOf(NoteUiStatus.IDLE)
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
            val name = savedName ?: return null
            if (status != NoteUiStatus.SENT) return null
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

    init {
        observeReplies()
    }

    fun onTitleChange(value: String) {
        title = value
        error = null
    }

    fun onBodyChange(value: String) {
        body = value
        error = null
    }

    fun selectConflict(mode: String) {
        conflict = NoteProtocol.normalizeConflict(mode)
    }

    fun send() {
        val validation = NoteProtocol.validateNoteInput(title, body)
        if (!validation.ok) {
            error = NoteProtocol.ERROR_TEXT[validation.reason] ?: "便签内容无法发送"
            status = NoteUiStatus.IDLE
            return
        }
        val id = NoteProtocol.makeId("np")
        pendingId = id
        status = NoteUiStatus.SENDING
        error = null
        val json = NoteProtocol.notePushMessage(title, body, conflict, id)
        scope.launch {
            val result = client.send(NoteProtocol.APP_ID, json)
            if (!result.ok) {
                status = NoteUiStatus.IDLE
                error = TransportErrorText.text(result.error)
            }
        }
    }

    private fun observeReplies() {
        scope.launch {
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
        when (msg.type) {
            "note_ack" -> {
                savedName = msg.name
                overwritten = msg.overwritten == true
                status = NoteUiStatus.SENT
                error = null
            }
            "note_err" -> {
                status = NoteUiStatus.IDLE
                error = NoteProtocol.ERROR_TEXT[msg.reason] ?: ("失败：" + (msg.reason ?: "未知原因"))
            }
        }
    }

    override fun onCleared() {
        scope.cancel()
        super.onCleared()
    }
}
