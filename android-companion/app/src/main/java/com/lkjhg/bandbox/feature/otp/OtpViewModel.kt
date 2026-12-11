package com.lkjhg.bandbox.feature.otp

import com.google.gson.JsonObject
import com.lkjhg.bandbox.core.transport.CompanionClient
import com.lkjhg.bandbox.core.transport.TransportErrorText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** 单个账户的展示态：当前验证码 + 倒计时。 */
data class OtpAccountUi(
    val account: Account,
    val code: String,
    val remaining: Int,
    val period: Int,
    val digits: Int,
)

/** 页面状态：账户列表 + 时钟偏差 + 传输进度 / 错误。 */
data class OtpUiState(
    val loaded: Boolean = false,
    val accounts: List<OtpAccountUi> = emptyList(),
    /** 下发 / 应用中的时钟偏移（秒；设备钟快了为负）。 */
    val offsetSec: Int = 0,
    /** 手机与手环的原始时钟偏差（秒），由 ready / pong 的 time 计算。 */
    val driftSec: Int? = null,
    val status: String = "",
    val progress: String = "",
    val error: String? = null,
    val ready: Boolean = false,
    val hasPending: Boolean = false,
    val sending: Boolean = false,
    val ackConfirmed: Boolean = false,
)

/**
 * 动态口令同步页面状态机。
 *
 * - 账户只存内存（[OtpSync.State]），不落盘、不写日志；
 * - onOpen 自动 hello + list_accounts；
 * - 每秒刷新验证码与剩余秒数；
 * - 监听 incoming 的 ready / pong / accounts / chunk / ack / err / progress。
 *
 * 密钥只进入 [Totp] 计算，任何状态 / 日志 / 错误文案都不含 secret。
 */
class OtpViewModel(
    private val client: CompanionClient,
    scopeOverride: CoroutineScope? = null,
    private val ackTimeoutMs: Long = ACK_TIMEOUT_MS,
    private val pullTimeoutMs: Long = PULL_TIMEOUT_MS,
    private val chunkIntervalMs: Long = 25L,
) {

    private val ownsScope = scopeOverride == null
    private val scope: CoroutineScope = scopeOverride ?: CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow(OtpUiState())
    val state: StateFlow<OtpUiState> = _state.asStateFlow()

    private val sync = OtpSync.createOtpSync()

    /** 分片会话按 id 聚合。 */
    private val sessions = mutableMapOf<String, OtpProtocol.ChunkSession>()

    private var collector: Job? = null
    private var ticker: Job? = null
    private var ackJob: Job? = null
    private var pullJob: Job? = null

    private var pendingAction: String? = null
    private var pendingRequestId: String? = null
    private var pendingOffset: Int = 0
    private var pendingPullId: String? = null

    /** 进入页面：自动 hello + 全量拉取。 */
    fun onOpen() {
        startCollectorOnce()
        startTickerOnce()
        _state.update { it.copy(ready = false, error = null, status = "正在连接手环…") }
        val helloId = OtpProtocol.makeId("oh")
        sendAsync(OtpProtocol.helloMessage(Totp.epochSeconds(), helloId))
        refresh()
    }

    /** 离开页面：取消协程，释放资源。 */
    fun onClose() {
        ackJob?.cancel()
        pullJob?.cancel()
        if (ownsScope) {
            scope.cancel()
        } else {
            collector?.cancel()
            ticker?.cancel()
        }
    }

    /** 重新全量拉取。 */
    fun refresh() {
        startCollectorOnce()
        pullJob?.cancel()
        val id = OtpProtocol.makeId("ol")
        pendingPullId = id
        _state.update { it.copy(error = null, status = "正在从手环拉取…", progress = "") }
        scope.launch {
            val ok = sendRaw(OtpProtocol.listAccountsMessage(id))
            if (!ok) {
                if (pendingPullId == id) pendingPullId = null
                return@launch
            }
            if (pendingPullId == id && _state.value.status == "正在从手环拉取…") {
                schedulePullTimeout(id)
            }
        }
    }

    /** 增量同步：getSyncDelta → 为空提示；否则 planSync('sync_delta')。 */
    fun syncDelta() {
        if (_state.value.sending) return
        startCollectorOnce()
        val delta = OtpSync.getSyncDelta(sync)
        if (delta.upsert.isEmpty() && delta.remove.isEmpty()) {
            _state.update { it.copy(status = "没有需要同步的变更", error = null, progress = "") }
            return
        }
        val id = OtpProtocol.makeId("ot")
        val plan = OtpProtocol.planSync(
            "sync_delta",
            OtpProtocol.SyncPayload(upsert = delta.upsert, remove = delta.remove),
            id,
        )
        when (plan) {
            is OtpProtocol.SyncPlan.Single -> {
                ackJob?.cancel()
                pendingAction = ACTION_SYNC
                pendingRequestId = id
                _state.update {
                    it.copy(sending = true, ackConfirmed = false, error = null, status = "正在同步…", progress = "")
                }
                scope.launch {
                    if (!sendRaw(plan.json)) {
                        clearPendingSync(id)
                        return@launch
                    }
                    if (pendingRequestId == id && _state.value.sending) {
                        _state.update { it.copy(status = "已发往手环，等待确认…") }
                        scheduleAckTimeout(ACTION_SYNC, id, pendingOffset)
                    }
                }
            }
            is OtpProtocol.SyncPlan.Chunk -> {
                ackJob?.cancel()
                pendingAction = ACTION_SYNC
                pendingRequestId = id
                _state.update {
                    it.copy(
                        sending = true,
                        ackConfirmed = false,
                        error = null,
                        status = "正在同步 ${plan.total} 片…",
                        progress = "0/${plan.total}",
                    )
                }
                scope.launch {
                    // 分片按 kind / field 顺序发送（plan.jsons 已排好序）。
                    for ((index, json) in plan.jsons.withIndex()) {
                        if (pendingRequestId != id || !_state.value.sending) return@launch
                        if (!sendRaw(json)) {
                            clearPendingSync(id)
                            return@launch
                        }
                        if (index < plan.jsons.lastIndex && chunkIntervalMs > 0L) {
                            delay(chunkIntervalMs)
                        }
                    }
                    if (pendingRequestId == id && _state.value.sending) {
                        _state.update {
                            it.copy(status = "已发往手环，等待确认…", progress = "${plan.total}/${plan.total}")
                        }
                        scheduleAckTimeout(ACTION_SYNC, id, pendingOffset)
                    }
                }
            }
            is OtpProtocol.SyncPlan.Invalid -> {
                _state.update {
                    it.copy(error = OtpProtocol.ERROR_TEXT[plan.reason] ?: "同步失败", status = "")
                }
            }
        }
    }

    /** 设置时钟偏移（只发一次，收到 ack 或发送确认窗口结束后更新本地 offset）。 */
    fun setOffset(offsetSec: Int) {
        if (_state.value.sending) return
        startCollectorOnce()
        ackJob?.cancel()
        val clamped = offsetSec.coerceIn(OtpProtocol.OFFSET_MIN, OtpProtocol.OFFSET_MAX)
        val id = OtpProtocol.makeId("os")
        pendingAction = ACTION_OFFSET
        pendingRequestId = id
        pendingOffset = clamped
        _state.update {
            it.copy(sending = true, ackConfirmed = false, error = null, status = "正在下发时钟偏移…", progress = "")
        }
        scope.launch {
            if (!sendRaw(OtpProtocol.setOffsetMessage(clamped, id))) {
                clearPendingSync(id)
                return@launch
            }
            if (pendingRequestId == id && _state.value.sending) {
                _state.update { it.copy(status = "已发往手环，等待确认…") }
                scheduleAckTimeout(ACTION_OFFSET, id, clamped)
            }
        }
    }

    /** 一键下发：把当前漂移取反下发。 */
    fun applyDriftOffset() {
        val drift = _state.value.driftSec ?: return
        setOffset(-drift)
    }

    /** 粘贴导入多行 otpauth:// 文本。 */
    fun importText(text: String) {
        val r = OtpAccounts.parseOtpauthText(text)
        if (r.accounts.isEmpty()) {
            _state.update { it.copy(error = "未识别到有效的 otpauth:// 文本", status = "") }
            return
        }
        val n = OtpSync.applyLocalUpsert(sync, r.accounts)
        val msg = StringBuilder("已导入 $n 个账户")
        if (r.invalid.isNotEmpty()) msg.append("（${r.invalid.size} 条无效）")
        _state.update { it.copy(error = null, status = msg.toString()) }
        refreshAccountsUi()
    }

    /** 手动新增账户。 */
    fun addAccount(fields: Map<String, Any?>) {
        val a = OtpAccounts.newAccount(fields)
        if (a == null) {
            _state.update { it.copy(error = "账户数据无效", status = "") }
            return
        }
        OtpSync.applyLocalUpsert(sync, listOf(a))
        _state.update { it.copy(error = null, status = "已新增账户") }
        refreshAccountsUi()
    }

    /** 删除账户。 */
    fun removeAccount(id: String) {
        OtpSync.applyLocalRemove(sync, id)
        _state.update { it.copy(error = null, status = "已删除账户") }
        refreshAccountsUi()
    }

    /** 清空本地账户（会把 baseline 全部标记删除，同步后手环账户清空）。 */
    fun clearLocal() {
        if (!sync.loaded) {
            _state.update { it.copy(status = "尚未拉取账户", error = null) }
            return
        }
        sync.local = emptyList()
        sync.deletedIds.clear()
        sync.baseline.forEach { sync.deletedIds.add(it.id) }
        _state.update { it.copy(error = null, status = "已清空本地账户") }
        refreshAccountsUi()
    }

    /** 放弃本地修改（回滚到 baseline）。 */
    fun discardLocal() {
        OtpSync.discardLocal(sync)
        _state.update { it.copy(error = null, status = "已放弃本地修改") }
        refreshAccountsUi()
    }

    // ------------------------------------------------------------------
    // 内部
    // ------------------------------------------------------------------

    private fun startCollectorOnce() {
        if (collector?.isActive == true) return
        collector = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            client.incoming.collect { msg ->
                if (msg.app == OtpProtocol.APP_ID) handleIncoming(msg.json)
            }
        }
    }

    private fun startTickerOnce() {
        if (ticker?.isActive == true) return
        ticker = scope.launch {
            while (isActive) {
                refreshAccountsUi()
                delay(1000)
            }
        }
    }

    private suspend fun sendRaw(json: String): Boolean {
        val r = client.send(OtpProtocol.APP_ID, json)
        if (!r.ok) {
            ackJob?.cancel()
            pullJob?.cancel()
            pendingPullId = null
            _state.update {
                it.copy(
                    error = TransportErrorText.text(r.error),
                    status = "",
                    progress = "",
                    sending = false,
                    ackConfirmed = false,
                )
            }
            return false
        }
        return true
    }

    private fun clearPendingSync(id: String) {
        if (pendingRequestId == id) {
            ackJob?.cancel()
            pendingAction = null
            pendingRequestId = null
        }
    }

    private fun scheduleAckTimeout(action: String, id: String, offsetValue: Int) {
        ackJob?.cancel()
        ackJob = scope.launch {
            delay(ackTimeoutMs)
            if (pendingAction != action || pendingRequestId != id || !_state.value.sending) {
                return@launch
            }
            pendingAction = null
            pendingRequestId = null
            when (action) {
                ACTION_SYNC -> {
                    OtpSync.commitSuccess(sync)
                    _state.update {
                        it.copy(
                            status = "已发送至手环（未收到回执，请在手环「动态口令 → 同步」确认）",
                            sending = false,
                            ackConfirmed = false,
                            progress = "",
                            error = null,
                            hasPending = false,
                        )
                    }
                }
                ACTION_OFFSET -> {
                    _state.update {
                        it.copy(
                            offsetSec = offsetValue,
                            status = "已发送时钟偏移 ${offsetValue}s（未收到回执）",
                            sending = false,
                            ackConfirmed = false,
                            progress = "",
                            error = null,
                        )
                    }
                }
            }
            refreshAccountsUi()
        }
    }

    private fun schedulePullTimeout(id: String) {
        pullJob?.cancel()
        pullJob = scope.launch {
            delay(pullTimeoutMs)
            if (pendingPullId == id && _state.value.status == "正在从手环拉取…") {
                pendingPullId = null
                _state.update {
                    it.copy(
                        status = if (sync.loaded) {
                            "未收到手环账户列表，请在手环打开「动态口令 → 同步」后重试"
                        } else {
                            "未收到手环响应：若已从手环打开同步页仍无响应，可直接导入后增量同步至手环"
                        },
                        progress = "",
                    )
                }
            }
        }
    }

    private fun sendAsync(json: String) {
        scope.launch { sendRaw(json) }
    }

    private fun handleIncoming(json: String) {
        val parsed = OtpProtocol.parse(json)
        if (!parsed.ok) return
        val m = parsed.msg ?: return
        when (m.get("type")?.asString) {
            "ready" -> {
                val offset = intOf(m, "timeOffsetSec") ?: 0
                val wristTime = longOf(m, "time") ?: 0L
                val drift = (Totp.epochSeconds() - wristTime).toInt()
                _state.update {
                    it.copy(ready = true, offsetSec = offset, driftSec = drift, error = null, status = "手环动态口令已就绪")
                }
                if (!sync.loaded) refresh()
            }
            "pong" -> {
                val offset = intOf(m, "timeOffsetSec") ?: 0
                val wristTime = longOf(m, "time") ?: 0L
                val drift = (Totp.epochSeconds() - wristTime).toInt()
                _state.update {
                    it.copy(ready = true, offsetSec = offset, driftSec = drift, error = null, status = "手环已响应")
                }
            }
            "accounts" -> {
                val arr = m.get("accounts")?.takeIf { it.isJsonArray }?.asJsonArray ?: return
                pullJob?.cancel()
                pendingPullId = null
                val accounts = arr.mapNotNull {
                    if (it.isJsonObject) OtpAccounts.normalizeAccount(it.asJsonObject) else null
                }
                OtpSync.replaceAll(sync, accounts)
                _state.update {
                    it.copy(loaded = true, error = null, status = "已拉取 ${accounts.size} 个账户", progress = "")
                }
                refreshAccountsUi()
            }
            "chunk" -> handleChunk(m)
            "ack" -> handleAck(m)
            "err" -> {
                val id = m.get("id")?.takeIf { it.isJsonPrimitive }?.asString ?: ""
                if (id.isNotEmpty() && pendingRequestId != null && id != pendingRequestId && id != pendingPullId) {
                    return
                }
                ackJob?.cancel()
                if (id.isEmpty() || id == pendingPullId) {
                    pullJob?.cancel()
                    pendingPullId = null
                }
                pendingAction = null
                pendingRequestId = null
                val d = OtpProtocol.describeReply(m)
                _state.update { it.copy(error = d.text, status = "", progress = "", sending = false, ackConfirmed = false) }
            }
            "progress" -> {
                val received = intOf(m, "received") ?: 0
                val total = intOf(m, "total") ?: 0
                _state.update { it.copy(progress = "$received/$total") }
            }
        }
    }

    private fun handleChunk(m: JsonObject) {
        val id = m.get("id")?.takeIf { it.isJsonPrimitive }?.asString ?: ""
        val session = sessions.getOrPut(id) { OtpProtocol.createSession() }
        val res = OtpProtocol.acceptChunk(session, m)
        if (!res.ok) {
            sessions.remove(id)
            ackJob?.cancel()
            pendingAction = null
            pendingRequestId = null
            _state.update {
                it.copy(
                    error = OtpProtocol.ERROR_TEXT[res.reason] ?: "传输中断，请重新发送",
                    progress = "",
                    sending = false,
                    ackConfirmed = false,
                )
            }
            return
        }
        if (!res.done) {
            _state.update { it.copy(progress = "${res.received}/${res.total}") }
            return
        }
        sessions.remove(id)
        val payload = res.payload ?: return
        when (payload.kind) {
            "accounts" -> {
                pullJob?.cancel()
                pendingPullId = null
                val accounts = payload.accounts.mapNotNull {
                    if (it.isJsonObject) OtpAccounts.normalizeAccount(it.asJsonObject) else null
                }
                OtpSync.replaceAll(sync, accounts)
                _state.update {
                    it.copy(loaded = true, error = null, status = "已拉取 ${accounts.size} 个账户", progress = "")
                }
                refreshAccountsUi()
            }
            "sync_delta" -> {
                val upsert = payload.upsert.mapNotNull {
                    if (it.isJsonObject) OtpAccounts.normalizeAccount(it.asJsonObject) else null
                }
                OtpSync.applyLocalUpsert(sync, upsert)
                payload.remove.forEach { OtpSync.applyLocalRemove(sync, it) }
                OtpSync.commitSuccess(sync)
                _state.update { it.copy(error = null, status = "已同步 ${upsert.size} 个账户", progress = "") }
                refreshAccountsUi()
            }
            else -> _state.update { it.copy(error = "消息类型不匹配", progress = "") }
        }
    }

    private fun handleAck(m: JsonObject) {
        val id = m.get("id")?.takeIf { it.isJsonPrimitive }?.asString ?: ""
        val action = pendingAction ?: return
        if (id.isNotEmpty() && pendingRequestId != null && id != pendingRequestId) return
        ackJob?.cancel()
        when (action) {
            ACTION_SYNC -> {
                OtpSync.commitSuccess(sync)
                _state.update {
                    it.copy(
                        status = "手环已保存",
                        sending = false,
                        ackConfirmed = true,
                        progress = "",
                        error = null,
                        hasPending = false,
                    )
                }
            }
            ACTION_OFFSET -> {
                _state.update {
                    it.copy(
                        offsetSec = pendingOffset,
                        status = "已下发时钟偏移 ${pendingOffset}s",
                        sending = false,
                        ackConfirmed = true,
                        progress = "",
                        error = null,
                    )
                }
            }
        }
        pendingAction = null
        pendingRequestId = null
        refreshAccountsUi()
    }

    private fun refreshAccountsUi() {
        val now = Totp.epochSeconds()
        val offset = _state.value.offsetSec
        val list = sync.local.map { a ->
            val st = Totp.resolveOtpState(a, now, offset)
            OtpAccountUi(
                account = a,
                code = if (st.ok) Totp.formatCode(st.code) else "",
                remaining = st.remaining,
                period = st.period,
                digits = st.digits,
            )
        }
        _state.update {
            it.copy(accounts = list, hasPending = OtpSync.hasPending(sync), loaded = sync.loaded)
        }
    }

    private fun intOf(obj: JsonObject, key: String): Int? {
        val e = obj.get(key) ?: return null
        if (!e.isJsonPrimitive || !e.asJsonPrimitive.isNumber) return null
        return try {
            e.asInt
        } catch (ex: NumberFormatException) {
            null
        }
    }

    private fun longOf(obj: JsonObject, key: String): Long? {
        val e = obj.get(key) ?: return null
        if (!e.isJsonPrimitive || !e.asJsonPrimitive.isNumber) return null
        return try {
            e.asLong
        } catch (ex: NumberFormatException) {
            null
        }
    }

    companion object {
        private const val ACTION_SYNC = "sync"
        private const val ACTION_OFFSET = "offset"
        const val ACK_TIMEOUT_MS = 3_000L
        const val PULL_TIMEOUT_MS = 8_000L
    }
}
