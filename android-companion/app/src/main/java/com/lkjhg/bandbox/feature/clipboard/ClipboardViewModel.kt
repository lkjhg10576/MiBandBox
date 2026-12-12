package com.lkjhg.bandbox.feature.clipboard

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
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

/** 剪贴板传入页状态。 */
enum class ClipUiStatus { IDLE, SENDING, SENT }

/**
 * 一次推送的终态结果：供前台页展示横幅，也供透明 Activity 弹出 Toast 后 finish。
 *
 * [text] 始终是可展示的中文文案（成功 / 失败 / 在线未回执）。
 */
data class ClipUiResult(
    val status: ClipUiStatus,
    val ackConfirmed: Boolean,
    val text: String,
)

/**
 * 剪贴板读取源：生产实现走系统 [ClipboardManager]（仅界面获焦时调用），测试注入假实现。
 */
fun interface ClipboardSource {
    fun read(): String?
}

/**
 * 剪贴板传入视图模型：文本编辑 / 双限计数 / 进入页面自动读取一次 / 探活后发送 / 等 `clip_ack` | `clip_err`。
 *
 * 口径与 `src/utils/clipProtocol.js` 对齐（[ClipProtocol]）：
 * - 上限 1000 UTF-16 代码单元 / 3072 UTF-8 字节，超限直接拦截发送；
 * - 发送前先 [CompanionClient.probeLink] 真往返探活，无应答不发数据；
 * - 只有收到 `clip_ack` 才算确认送达（此时清空输入框）；超时 / 错误保留文本便于修改重发；
 * - 等待回执有 3s 硬超时，到期后再探活一次区分「手环应用在线但未回执」与「无法确认」。
 *
 * @param scopeOverride 测试注入协程作用域；为 null 时自带 Main.immediate 作用域并在 [onCleared] 取消。
 */
class ClipboardViewModel(
    private val client: CompanionClient = AppContainer.client,
    private val clipboard: ClipboardSource = ClipboardSource { null },
    scopeOverride: CoroutineScope? = null,
    private val ackTimeoutMs: Long = ACK_TIMEOUT_MS,
    private val linkProbeTimeoutMs: Long = LINK_PROBE_TIMEOUT_MS,
) : ViewModel() {

    private val ownsScope = scopeOverride == null
    private val scope: CoroutineScope =
        scopeOverride ?: CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    var text by mutableStateOf("")
        private set
    var status by mutableStateOf(ClipUiStatus.IDLE)
        private set
    var ackConfirmed by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    /** 字数（UTF-16 代码单元，与 JS `String.length` 一致）。 */
    val charCount: Int get() = text.length

    /** UTF-8 字节数。 */
    val byteCount: Int get() = ClipProtocol.byteLength(text)

    val overCharLimit: Boolean get() = charCount > ClipProtocol.MAX_CHARS
    val overByteLimit: Boolean get() = byteCount > ClipProtocol.MAX_BYTES

    /** 超限说明（精确到字符 / 字节哪条先超）；未超限为 null。 */
    val limitMessage: String?
        get() = when {
            overCharLimit -> "内容超过 ${ClipProtocol.MAX_CHARS} 字上限，请删减后再发送"
            overByteLimit -> "内容超过 ${ClipProtocol.MAX_BYTES} 字节上限，请删减后再发送"
            else -> null
        }

    /** 校验通过才可发送（超限 / 空内容均拦截）。 */
    val canSend: Boolean
        get() = status != ClipUiStatus.SENDING &&
            !overCharLimit &&
            !overByteLimit &&
            text.isNotBlank()

    /** 页面横幅文案：错误 / 超限 / 发送中 / 已确认 / 在线未回执。 */
    val bannerText: String?
        get() = when {
            error != null -> error
            overCharLimit || overByteLimit -> limitMessage
            status == ClipUiStatus.SENDING -> "发送中…"
            status == ClipUiStatus.SENT && ackConfirmed -> SUCCESS_TEXT
            status == ClipUiStatus.SENT && !ackConfirmed -> UNACKED_TEXT
            else -> null
        }

    private var pendingId: String? = null
    private var ackJob: Job? = null
    private var observeJob: Job? = null
    private var pendingDone: ((ClipUiResult) -> Unit)? = null

    init {
        observeReplies()
    }

    /**
     * 读取一次剪贴板并填入文本框（仅在界面已获焦时由页面调用）。
     * 空内容清空输入并提示；超限保留全文供用户裁剪，发送仍被拦截。
     */
    fun loadClipboard() {
        if (status == ClipUiStatus.SENDING) return
        val raw = clipboard.read()
        val checked = ClipProtocol.validateText(raw)
        text = checked.text ?: ClipProtocol.normalizeText(raw)
        ackJob?.cancel()
        pendingId = null
        pendingDone = null
        ackConfirmed = false
        status = ClipUiStatus.IDLE
        error = if (!checked.ok) {
            if (checked.reason == ClipProtocol.REASONS.EMPTY) text = ""
            limitMessage
                ?: ClipProtocol.REASON_TEXT[checked.reason]
                ?: "剪贴板内容无法发送"
        } else {
            null
        }
    }

    /**
     * 编辑文本：任何编辑都会取消仍在等待回执的发送（迟到回执按 id / pendingId 忽略），
     * 避免用户改完内容后被旧回执清空或提示成功。
     */
    fun onTextChange(value: String) {
        text = value
        resetCompletedState()
    }

    private fun resetCompletedState() {
        ackJob?.cancel()
        pendingId = null
        pendingDone = null
        ackConfirmed = false
        status = ClipUiStatus.IDLE
        error = null
    }

    /**
     * 发送当前文本。
     *
     * @param onDone 可选终态回调（透明 Activity 用它 Toast + finish）；前台页不需要。
     */
    fun send(onDone: (ClipUiResult) -> Unit = {}) {
        if (status == ClipUiStatus.SENDING) return
        val checked = ClipProtocol.validateText(text)
        if (!checked.ok) {
            ackJob?.cancel()
            pendingId = null
            pendingDone = null
            ackConfirmed = false
            status = ClipUiStatus.IDLE
            error = limitMessage
                ?: ClipProtocol.REASON_TEXT[checked.reason]
                ?: "剪贴板内容无法发送"
            onDone(ClipUiResult(status, ackConfirmed, error ?: ""))
            return
        }
        ackJob?.cancel()
        val id = ClipProtocol.makeId("cl")
        pendingId = id
        pendingDone = onDone
        ackConfirmed = false
        error = null
        status = ClipUiStatus.SENDING
        val payload = checked.text ?: text
        scope.launch {
            // 发送前双向心跳探活：手环应用没应答就不发，避免把 SDK 发送成功误当成送达。
            if (!client.probeLink(linkProbeTimeoutMs)) {
                if (!isCurrent(id)) return@launch
                finishWith(
                    ClipUiStatus.IDLE,
                    TransportErrorText.text(
                        if (client.connection.value == ConnectionState.CONNECTED) {
                            TransportErrorText.LINK_UNRESPONSIVE
                        } else {
                            TransportErrorText.NOT_CONNECTED
                        }
                    ),
                )
                return@launch
            }
            val result = client.send(ClipProtocol.APP_ID, ClipProtocol.clipPushMessage(payload, id = id))
            if (!isCurrent(id)) return@launch
            if (!result.ok) {
                finishWith(ClipUiStatus.IDLE, TransportErrorText.text(result.error))
                return@launch
            }
            if (status == ClipUiStatus.SENDING && pendingId == id) scheduleAckTimeout(id)
        }
    }

    /**
     * 回执等待窗口（[ackTimeoutMs]）：
     * - 窗口内连接断开 → 报「连接中断，未确认送达」；
     * - 到期后用双向心跳再探活：有应答 = 手环应用在线但未回执；无应答 = 无法确认。
     */
    private fun scheduleAckTimeout(id: String) {
        ackJob?.cancel()
        ackJob = scope.launch {
            val lost = withTimeoutOrNull(ackTimeoutMs) {
                client.connection.first { it != ConnectionState.CONNECTED }
            }
            if (!isCurrent(id)) return@launch
            if (lost != null) {
                finishWith(ClipUiStatus.IDLE, TransportErrorText.text(TransportErrorText.LINK_LOST))
                return@launch
            }
            val responsive = client.probeLink(linkProbeTimeoutMs)
            if (!isCurrent(id)) return@launch
            ackConfirmed = false
            if (responsive) {
                status = ClipUiStatus.SENT
                error = null
                deliver(ClipUiResult(ClipUiStatus.SENT, ackConfirmed = false, UNACKED_TEXT))
            } else {
                val code = if (client.connection.value == ConnectionState.CONNECTED) {
                    TransportErrorText.LINK_SILENT
                } else {
                    TransportErrorText.LINK_LOST
                }
                finishWith(ClipUiStatus.IDLE, TransportErrorText.text(code))
            }
        }
    }

    private fun observeReplies() {
        observeJob?.cancel()
        observeJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            client.incoming.collect { incoming ->
                if (incoming.app != ClipProtocol.APP_ID) return@collect
                when (val parsed = ClipProtocol.parse(incoming.json)) {
                    is ClipProtocol.ParseResult.Failure -> Unit
                    is ClipProtocol.ParseResult.Success -> handle(parsed.msg)
                }
            }
        }
    }

    private fun handle(msg: ClipProtocol.ClipMessage) {
        val expected = pendingId ?: return
        if (msg.id != null && msg.id != expected) return
        when (msg.type) {
            ClipProtocol.TYPES.ACK -> {
                ackJob?.cancel()
                ackConfirmed = true
                status = ClipUiStatus.SENT
                error = null
                // 清空策略：确认送达后清空输入框，避免重复发送同一内容。
                text = ""
                deliver(ClipUiResult(ClipUiStatus.SENT, ackConfirmed = true, SUCCESS_TEXT))
            }
            ClipProtocol.TYPES.ERR -> {
                ackJob?.cancel()
                ackConfirmed = false
                status = ClipUiStatus.IDLE
                val message = ClipProtocol.REASON_TEXT[msg.reason]
                    ?: ("失败：" + (msg.reason ?: "未知原因"))
                error = message
                deliver(ClipUiResult(ClipUiStatus.IDLE, ackConfirmed = false, message))
            }
        }
    }

    private fun isCurrent(id: String): Boolean = pendingId == id

    /** 终态收口：置错误、清 pending，并把结果交给本次 send 的回调。 */
    private fun finishWith(status: ClipUiStatus, message: String) {
        ackConfirmed = false
        this.status = status
        error = message
        deliver(ClipUiResult(status, ackConfirmed = false, message))
    }

    private fun deliver(result: ClipUiResult) {
        val callback = pendingDone
        pendingDone = null
        pendingId = null
        callback?.invoke(result)
    }

    /**
     * 主动释放：取消回执监听与等待任务。由 [onCleared] 自动调用；
     * 手动构造（透明 Activity）时也可显式调用。
     */
    fun release() {
        observeJob?.cancel()
        ackJob?.cancel()
        pendingDone = null
        pendingId = null
        if (ownsScope) scope.cancel()
    }

    override fun onCleared() {
        release()
        super.onCleared()
    }

    companion object {
        /** 等待回执的窗口（协议要求 3s 超时提示「手环应用在线但未回执」）。 */
        const val ACK_TIMEOUT_MS = 3_000L

        /** 同步前 / 超时后的双向心跳探活超时。 */
        const val LINK_PROBE_TIMEOUT_MS = 2_000L

        const val SUCCESS_TEXT = "已发送到手环，可在手环「剪贴板同步」页查看"
        const val UNACKED_TEXT = "手环应用在线但未回执，请在手环「剪贴板同步」页确认"

        /** 构造一次性的系统剪贴板读取源（只应在界面获焦时调用）。 */
        fun systemClipboard(context: Context): ClipboardSource =
            ClipboardSource { readSystemClipboard(context) }

        /** 供 Compose 页面创建带剪贴板源的 ViewModel。 */
        fun factory(source: ClipboardSource): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    ClipboardViewModel(clipboard = source) as T
            }

        private fun readSystemClipboard(context: Context): String? {
            return try {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    ?: return null
                if (!cm.hasPrimaryClip()) return null
                cm.primaryClip
                    ?.takeIf { it.itemCount > 0 }
                    ?.getItemAt(0)
                    ?.coerceToText(context)
                    ?.toString()
            } catch (_: Exception) {
                null
            }
        }
    }
}
