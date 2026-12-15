package com.lkjhg.bandbox.feature.lyrics

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lkjhg.bandbox.core.di.AppContainer
import com.lkjhg.bandbox.core.transport.ConnectionState
import com.lkjhg.bandbox.core.transport.CompanionClient
import com.lkjhg.bandbox.core.transport.IncomingMessage
import com.lkjhg.bandbox.core.transport.TransportErrorText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

/** UI 发送态。 */
enum class LyricsStatus {
    /** 未选择文件 / 初始。 */
    IDLE,

    /** 已解析出可发送歌词。 */
    LOADED,

    /** 正在分片推送，等待手环回执。 */
    SENDING,

    /** 已发送完成（ackConfirmed = true 表示收到手环 ack；false 表示已发往手环但未收到回执）。 */
    SENT,

    /** 解析失败 / 发送失败 / 收到 err。 */
    FAILED,
}

enum class LyricsFormat(val wireName: String, val label: String) {
    LINE("line", "逐行"), WORD("word", "逐字"), ENHANCED("enhanced", "增强型逐字"),
}

data class SongSearchState(
    val source: LyricsSource = LyricsSource.NETEASE,
    val query: String = "",
    val results: List<OnlineSong> = emptyList(),
    val searching: Boolean = false,
    val fetchingId: Long? = null,
    val message: String? = null,
)

/** LRC 推送页的不可变 UI 状态。 */
data class LyricsUiState(
    val search: SongSearchState = SongSearchState(),
    val song: OnlineSong? = null,
    val nativeWordTiming: Boolean = false,
    val fileName: String? = null,
    val title: String = "",
    val lines: List<String> = emptyList(),
    val encodingLabel: String = "",
    val format: String = "plain",
    val hasTimestamp: Boolean = false,
    val lineTimes: List<Long> = emptyList(),
    val charTimes: List<List<Long>>? = null,
    val pairs: List<Pair<Int, Int>> = emptyList(),
    val pairCount: Int = 0,
    val isForeign: Boolean = false,
    val hasTranslation: Boolean = false,
    val includeTranslation: Boolean = true,
    val translationCount: Int = 0,
    val translationSource: LyricsSource? = null,
    val searchingTranslation: Boolean = false,
    val translationMessage: String? = null,
    val timesNote: String? = null,
    val status: LyricsStatus = LyricsStatus.IDLE,
    val progressReceived: Int = 0,
    val progressTotal: Int = 0,
    /** 所有出站分片已成功提交给小米穿戴 SDK，正在等待手环可选回执。 */
    val sendDispatched: Boolean = false,
    /** 仅在明确收到当前传输的手环 ack 时为 true。 */
    val ackConfirmed: Boolean = false,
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
 * - 发送前双向探活，只有 ack 才确认保存。
 */
class LyricsViewModel(
    private val client: CompanionClient = AppContainer.client,
    scopeOverride: CoroutineScope? = null,
    private val ackTimeoutMs: Long = ACK_TIMEOUT_MS,
    private val linkProbeTimeoutMs: Long = LINK_PROBE_TIMEOUT_MS,
    private val online: OnlineLyrics = MusicLyricsClient(),
) : ViewModel() {

    private val scope: CoroutineScope = scopeOverride ?: viewModelScope
    internal val albumSync = AlbumSync(client, ackTimeoutMs)
    private val _state = MutableStateFlow(LyricsUiState())
    val state: StateFlow<LyricsUiState> = _state.asStateFlow()

    /** 当前事务 id；回执只认它。 */
    private var txId: String? = null
    private var ackJob: Job? = null
    private var lookupJob: Job? = null
    private var translationJob: Job? = null
    private var original: LrcParser.Parsed? = null

    init {
        // 先同步启动入站监听再探活，避免快速 / 同步回执早于订阅而丢失。
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            client.incoming.collect { handleIncoming(it) }
        }
        scope.launch {
            client.connection.collect { connection ->
                val connected = connection == ConnectionState.CONNECTED
                val reconnecting = connection == ConnectionState.CONNECTING
                _state.update {
                    it.copy(
                        connected = connected,
                        reconnecting = reconnecting,
                        ready = if (connected) it.ready else false,
                    )
                }
                if (connected) sendHello()
            }
        }
    }

    /** 页面重新进入前台时触发探活（ViewModel 挂在 Activity 上，切回不会重新执行 init）。 */
    fun onScreenOpened() {
        if (_state.value.connected) sendHello()
    }

    /** 进入页面 / 重连时探活一次；手环会以 pong 回应并把手机标记为 ready。 */
    fun sendHello() {
        scope.launch {
            client.send(LyricsProtocol.APP_ID, LyricsProtocol.hello())
        }
    }

    private fun handleIncoming(message: IncomingMessage) {
        // 其它三套协议的消息直接忽略（Contract F.5：不抛异常、不崩溃）。
        if (message.app != LyricsProtocol.APP_ID) return
        val parsed = LyricsProtocol.parse(message.json)
        if (parsed !is LyricsProtocol.ParseOutcome.Ok) return
        val msg = parsed.message

        when (msg.type) {
            "ready", "ping" -> {
                _state.update { it.copy(ready = true) }
                // 原样回 pong（transfer.ux:213-217, 343-347），异步发送以免阻塞入站消费。
                msg.string("id")?.let { id ->
                    scope.launch {
                        client.send(LyricsProtocol.APP_ID, LyricsProtocol.pong(id))
                    }
                }
            }
            "pong" -> _state.update { it.copy(ready = true) }
            "progress" -> {
                if (msg.string("id") == txId && _state.value.status == LyricsStatus.SENDING) {
                    _state.update {
                        it.copy(
                            ready = true,
                            progressReceived = msg.int("received") ?: 0,
                            progressTotal = msg.int("total") ?: 0,
                        )
                    }
                    if (_state.value.sendDispatched) {
                        txId?.let { scheduleAckTimeout(it) }
                    }
                }
            }
            "ack" -> {
                if (txId == null || msg.string("id") != txId) return
                ackJob?.cancel()
                _state.update {
                    it.copy(
                        ready = true,
                        status = LyricsStatus.SENT,
                        ackConfirmed = true,
                        progressReceived = it.progressTotal,
                        savedName = msg.string("name"),
                        error = null,
                    )
                }
            }
            "err" -> {
                if (txId == null || msg.string("id") != txId) return
                ackJob?.cancel()
                txId = null
                val reason = msg.string("reason") ?: LyricsProtocol.BAD_JSON
                _state.update {
                    it.copy(
                        status = LyricsStatus.FAILED,
                        ackConfirmed = false,
                        error = errorText(reason),
                    )
                }
            }
        }
    }

    fun editSearch(query: String, source: LyricsSource = state.value.search.source) {
        if (state.value.lines.isNotEmpty()) return
        lookupJob?.cancel()
        _state.update { it.copy(search = SongSearchState(source, query.take(120)), error = null) }
    }

    fun searchSongs() {
        val search = state.value.search
        if (search.query.isBlank() || state.value.lines.isNotEmpty()) return
        lookupJob?.cancel()
        val pending = SongSearchState(search.source, search.query, searching = true)
        _state.update { it.copy(search = pending, error = null) }
        lookupJob = scope.launch {
            val result = try {
                val songs = online.search(search.source, search.query.trim())
                pending.copy(
                    results = songs,
                    searching = false,
                    message = if (songs.isEmpty()) "没有找到歌曲，换个关键词或音乐源试试" else null,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                pending.copy(searching = false, message = "${search.source.label}搜索失败，请检查网络或切换音乐源")
            }
            ensureActive()
            _state.update { it.copy(search = result) }
        }
    }

    fun selectSong(song: OnlineSong) {
        val search = state.value.search
        if (state.value.lines.isNotEmpty() || song !in search.results) return
        lookupJob?.cancel()
        _state.update { it.copy(search = search.copy(fetchingId = song.id, message = null), error = null) }
        lookupJob = scope.launch {
            try {
                val parsed = online.fetch(song)
                ensureActive()
                if (parsed == null || !parsed.ok || parsed.lines.isEmpty()) {
                    finishLookup("《${song.title}》暂无可用歌词，请尝试其他版本")
                } else {
                    val basePairs = parsed.pairs ?: LrcParser.buildPairs(parsed.lines, parsed.timing.map { it.t })
                    applyParsed(
                        parsed = parsed,
                        displayName = null,
                        song = song,
                        translationSource = song.source.takeIf { basePairs.isNotEmpty() },
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                ensureActive()
                finishLookup("获取《${song.title}》歌词失败，请重试或切换歌词源")
            }
        }
    }

    private fun finishLookup(message: String? = null) {
        _state.update {
            it.copy(search = it.search.copy(searching = false, fetchingId = null, message = message))
        }
    }

    fun cancelLookup() {
        lookupJob?.cancel()
        finishLookup()
    }

    fun closePreview() {
        if (state.value.status == LyricsStatus.SENDING) return
        ackJob?.cancel()
        translationJob?.cancel()
        txId = null
        original = null
        _state.update {
            LyricsUiState(search = it.search, connected = it.connected, reconnecting = it.reconnecting, ready = it.ready)
        }
    }

    fun selectFormat(format: LyricsFormat) {
        val current = state.value
        if (current.status == LyricsStatus.SENDING || current.format == format.wireName) return
        val parsed = original ?: return
        if (current.nativeWordTiming && parsed.hasTimestamp) {
            applyParsed(
                parsed = parsed,
                displayName = current.fileName,
                song = current.song,
                format = format.wireName,
                includeTranslation = current.includeTranslation,
                translationSource = current.translationSource,
            )
        }
    }

    fun setIncludeTranslation(include: Boolean) {
        val current = state.value
        if (current.status == LyricsStatus.SENDING || !current.hasTranslation || current.includeTranslation == include) return
        val parsed = original ?: return
        applyParsed(
            parsed = parsed,
            displayName = current.fileName,
            song = current.song,
            format = current.format,
            includeTranslation = include,
            translationSource = current.translationSource,
        )
    }

    fun searchTranslation() {
        val current = state.value
        val song = current.song ?: return
        val parsed = original ?: return
        if (current.status == LyricsStatus.SENDING || current.searchingTranslation || current.hasTranslation || !current.isForeign) return
        val other = if (song.source == LyricsSource.NETEASE) LyricsSource.QQ else LyricsSource.NETEASE
        translationJob?.cancel()
        _state.update { it.copy(searchingTranslation = true, translationMessage = null) }
        translationJob = scope.launch {
            val outcome = try {
                online.findTranslation(song, parsed)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                ensureActive()
                _state.update {
                    it.copy(searchingTranslation = false, translationMessage = "从${other.label}搜索翻译失败，请检查网络")
                }
                return@launch
            }
            ensureActive()
            if (outcome == null || (outcome.parsed.pairs ?: emptyList()).isEmpty()) {
                _state.update {
                    it.copy(searchingTranslation = false, translationMessage = "未在${other.label}找到匹配的翻译")
                }
            } else {
                applyParsed(
                    parsed = outcome.parsed,
                    displayName = current.fileName,
                    song = song,
                    format = current.format,
                    includeTranslation = true,
                    translationSource = outcome.source,
                )
            }
        }
    }

    fun loadFile(displayName: String?, bytes: ByteArray) {
        if (state.value.status == LyricsStatus.SENDING) return
        cancelLookup()
        translationJob?.cancel()
        applyParsed(LrcParser.parseBytes(bytes, displayName), displayName)
    }

    fun loadText(text: String, displayName: String? = null) {
        if (state.value.status == LyricsStatus.SENDING) return
        cancelLookup()
        translationJob?.cancel()
        applyParsed(LrcParser.parseLrc(text, displayName), displayName)
    }

    fun reportError(message: String) {
        cancelLookup()
        translationJob?.cancel()
        fail(message)
    }

    private fun applyParsed(
        parsed: LrcParser.Parsed,
        displayName: String?,
        song: OnlineSong? = null,
        format: String = parsed.format,
        includeTranslation: Boolean = true,
        translationSource: LyricsSource? = null,
    ) {
        ackJob?.cancel()
        translationJob?.cancel()
        txId = null
        original = parsed.takeIf { it.ok }
        if (!parsed.ok) {
            closePreview()
            fail(parsed.reason ?: "解析失败")
            return
        }
        val basePairs = parsed.pairs ?: LrcParser.buildPairs(parsed.lines, parsed.timing.map { it.t })
        val hasTranslation = basePairs.isNotEmpty()
        val effectiveInclude = hasTranslation && includeTranslation
        val origOnly = if (hasTranslation) LrcParser.withoutTranslation(parsed, basePairs) else parsed
        val isForeign = OnlineLyricsParser.isForeignLyrics(origOnly.lines)
        val effective = if (hasTranslation && !effectiveInclude) origOnly else parsed
        val pairs = if (effectiveInclude) basePairs else emptyList()
        val lt = effective.timing.map { it.t }
        val ct = if (format == "word" || format == "enhanced") {
            LrcParser.buildCharTiming(
                effective.lines,
                effective.timing,
                useDurations = format == "enhanced",
                explicitPairs = pairs,
            )
        } else null
        val title = song?.title ?: LrcParser.pickTitle(effective, displayName)
        // Preview the same byte budget as the wire encoder, including a full-size transaction id.
        val warning = if (effective.hasTimestamp) {
            val plan = LyricsProtocol.planTimes("ly-xxxxxxxx-xxxxxxxxxxxxx", title, format, lt, ct, pairs)
            when {
                plan.json == null -> "时间轴超长，将只导入歌词正文"
                ct != null && !plan.includesChars -> "逐字时间轴超长，将只导入行时间"
                else -> null
            }
        } else null
        _state.update {
            LyricsUiState(
                search = it.search.copy(fetchingId = null, searching = false, message = null),
                connected = it.connected,
                reconnecting = it.reconnecting,
                ready = it.ready,
                song = song,
                nativeWordTiming = effective.timing.any { line -> line.words.isNotEmpty() },
                fileName = displayName,
                title = title,
                timesNote = warning,
                lines = effective.lines,
                encodingLabel = effective.encoding,
                format = format,
                hasTimestamp = effective.hasTimestamp,
                lineTimes = lt,
                charTimes = ct,
                pairs = pairs,
                pairCount = pairs.size,
                isForeign = isForeign,
                hasTranslation = hasTranslation,
                includeTranslation = effectiveInclude,
                translationCount = basePairs.size,
                translationSource = if (hasTranslation) translationSource else null,
                searchingTranslation = false,
                translationMessage = null,
                status = LyricsStatus.LOADED,
            )
        }
    }

    /**
     * 发送前检查：必须已连接、有歌词且通过传输校验。
     * 不再以本地 `ready` 标志拦截发送（避免部分固件单向可用或页面切换时序导致误拦）。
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
        if (current.lines.isEmpty()) {
            fail("请先选择歌词")
            return
        }

        val check = LyricsProtocol.checkTransferable(current.title, current.lines)
        if (!check.ok) {
            fail(validateError(check))
            return
        }

        val plan = LyricsProtocol.planSend(current.title, current.lines)
        ackJob?.cancel()
        translationJob?.cancel()
        txId = plan.id
        _state.update {
            it.copy(
                status = LyricsStatus.SENDING,
                searchingTranslation = false,
                sendDispatched = false,
                ackConfirmed = false,
                progressReceived = 0,
                progressTotal = if (plan.mode == "chunk") plan.total else 1,
                error = null,
                timesNote = null,
                savedName = null,
            )
        }

        scope.launch {
            // 发送前先做一次双向心跳探活：手环应用没应答就不发，避免把 SDK
            // 发送成功误当成已送达（歌词没有 pushInbox 缓冲，页面没开就等于丢帧）。
            if (!client.probeLink(linkProbeTimeoutMs)) {
                if (txId == plan.id) {
                    val code = if (client.connection.value == ConnectionState.CONNECTED) {
                        TransportErrorText.LINK_UNRESPONSIVE
                    } else {
                        TransportErrorText.LINK_LOST
                    }
                    fail(TransportErrorText.text(code))
                }
                return@launch
            }
            // 正文之前先发时间轴与翻译配对 sidecar；失败仅记录提示，不置 FAILED、不阻断正文发送
            if (current.hasTimestamp && current.lineTimes.size == current.lines.size) {
                val times = LyricsProtocol.planTimes(
                    id = plan.id,
                    title = current.title,
                    fmt = current.format,
                    lt = current.lineTimes,
                    ct = current.charTimes,
                    pairs = current.pairs,
                )
                if (times.json != null) {
                    val tRes = client.send(LyricsProtocol.APP_ID, times.json)
                    if (!tRes.ok && txId == plan.id) {
                        _state.update { it.copy(timesNote = "时间轴未送达，将按默认节奏播放") }
                    } else if (current.charTimes != null && !times.includesChars && txId == plan.id) {
                        _state.update { it.copy(timesNote = "逐字时间轴超长，仅发送了行时间轴") }
                    }
                } else if (txId == plan.id) {
                    _state.update { it.copy(timesNote = "时间轴超长已省略，将按默认节奏播放") }
                }
            }
            try {
                if (plan.mode == "single") {
                    val result = client.send(LyricsProtocol.APP_ID, plan.json!!)
                    if (!result.ok) throw IOException(TransportErrorText.text(result.error))
                } else {
                    for ((seq, chunk) in plan.chunks.withIndex()) {
                        if (_state.value.status != LyricsStatus.SENDING || txId != plan.id) return@launch
                        val json = LyricsProtocol.chunkMessage(plan.id, seq, plan.total, plan.title!!, chunk)
                        val result = client.send(LyricsProtocol.APP_ID, json)
                        if (!result.ok) throw IOException(TransportErrorText.text(result.error))
                    }
                }
                if (txId == plan.id && _state.value.status == LyricsStatus.SENDING) {
                    _state.update { it.copy(sendDispatched = true) }
                    scheduleAckTimeout(plan.id)
                }
            } catch (e: Exception) {
                if (txId == plan.id) {
                    ackJob?.cancel()
                    txId = null
                    _state.update {
                        it.copy(
                            status = LyricsStatus.FAILED,
                            sendDispatched = false,
                            ackConfirmed = false,
                            error = "发送失败：${e.message ?: "未知错误"}",
                        )
                    }
                }
            }
        }
    }

    /**
     * 回执等待窗口：
     * - 窗口内连接断开 → 终止并报「连接中断，未确认送达」；
     * - 到期后用双向心跳探活：手环应用有应答 = 在线但未回执；无应答 = 无法确认。
     *
     * 只有收到 `ack` 才算「已保存」；超时不再乐观收口成「已发送」。
     */
    private fun scheduleAckTimeout(planId: String) {
        ackJob?.cancel()
        ackJob = scope.launch {
            val lost = withTimeoutOrNull(ackTimeoutMs) {
                client.connection.first { it != ConnectionState.CONNECTED }
            }
            val current = _state.value
            if (current.status != LyricsStatus.SENDING || txId != planId || !current.sendDispatched) {
                return@launch
            }
            if (lost != null) {
                txId = null
                _state.update {
                    it.copy(
                        status = LyricsStatus.FAILED,
                        sendDispatched = false,
                        ackConfirmed = false,
                        error = TransportErrorText.text(TransportErrorText.LINK_LOST),
                    )
                }
                return@launch
            }
            val responsive = client.probeLink(linkProbeTimeoutMs)
            val after = _state.value
            if (after.status != LyricsStatus.SENDING || txId != planId || !after.sendDispatched) {
                return@launch
            }
            if (responsive) {
                _state.update {
                    it.copy(
                        status = LyricsStatus.SENT,
                        ackConfirmed = false,
                        progressReceived = it.progressTotal,
                        error = null,
                    )
                }
            } else {
                txId = null
                _state.update {
                    it.copy(
                        status = LyricsStatus.FAILED,
                        sendDispatched = false,
                        ackConfirmed = false,
                        error = TransportErrorText.text(
                            if (client.connection.value == ConnectionState.CONNECTED) {
                                TransportErrorText.LINK_SILENT
                            } else {
                                TransportErrorText.LINK_LOST
                            }
                        ),
                    )
                }
            }
        }
    }

    private fun fail(message: String) {
        ackJob?.cancel()
        txId = null
        _state.update { it.copy(status = LyricsStatus.FAILED, sendDispatched = false, ackConfirmed = false, error = message) }
    }

    private fun validateError(check: LyricsProtocol.TransferCheck): String = when (check.reason) {
        "title-too-long" -> "标题过长（${check.bytes} 字节，上限 ${check.limit} 字节）"
        "line-too-long" -> "第 ${(check.lineIndex ?: 0) + 1} 行过长（${check.bytes} 字节，上限 ${check.limit} 字节），无法分片"
        else -> "内容无法传输：${check.reason}"
    }

    private fun errorText(reason: String): String {
        val base = LyricsProtocol.ERROR_TEXT[reason] ?: "失败：$reason"
        // 契约 B.1 的 not-armed 文案为「请在手环上打开『从手机传输』页面」，
        // UI 侧补一句更具体的操作路径（引导到「设置 → 从手机传输」）。
        return if (reason == LyricsProtocol.NOT_ARMED) {
            "$base；也可在「设置 → 从手机传输」中打开后重试"
        } else {
            base
        }
    }

    override fun onCleared() {
        ackJob?.cancel()
        lookupJob?.cancel()
        translationJob?.cancel()
        super.onCleared()
    }

    companion object {
        /** 等待最终 ack 的窗口（分片 progress 会重置该窗口）。 */
        const val ACK_TIMEOUT_MS = 5_000L

        /** 同步前 / 超时后的双向心跳探活超时。 */
        const val LINK_PROBE_TIMEOUT_MS = 2_000L
    }
}
