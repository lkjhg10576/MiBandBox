package com.lkjhg.bandbox.feature.remote

import android.app.KeyguardManager
import android.content.Context
import android.os.PowerManager
import com.lkjhg.bandbox.core.transport.CompanionClient
import com.lkjhg.bandbox.core.transport.ConnectionState
import com.lkjhg.bandbox.core.transport.IncomingMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.coroutineContext
import kotlin.math.max

/**
 * `bandbox-remote` 指令路由器（v1 五键兼容 + v2 触屏器 / 快捷控制 / H1 组合手势）。
 *
 * - v1 `cmd` 经由 [RemoteActionStore] 映射五键绑定：默认保留原滑动/点击（仅此路径应用旧反转），
 *   禁用键（A7）回执 `disabled` 绝不派发，需确认动作回执 `confirm-required` 绝不自动执行。
 * - v2 支持 `hello -> caps`、`touch`（校验 `layoutVersion`/`rotation`/边界，不二次旋转、不吸附边缘）、
 *   `qlist -> qpage`（每页 5 项，严禁下发包名或组合轨迹）、`qexec`、`stop`（抢占取消）。
 * - 全部手势串行执行，录制/暂停期间拒绝一切遥控指令（不排队补发），多步组合遇断连 / 锁屏 /
 *   转屏 / 目标切换 / 无障碍撤回 / 系统取消立即中止且不自动重试。
 * - 并发指令按各自 `id` 发送多态回执 `ack2`，组合任务附带独立 `runId`。
 */
class RemoteCommandRouter(
    private val client: CompanionClient,
    private val scope: CoroutineScope,
    private val serviceAvailable: () -> Boolean,
    private val screenOn: () -> Boolean,
    private val display: () -> GestureEngine.DisplayInfo,
    private val dispatch: suspend (GestureEngine.GesturePlan) -> Boolean,
    private val config: () -> GestureEngine.GestureConfig,
    private val clock: () -> Long = System::currentTimeMillis,
    private val ackTimeoutMs: Long = ACK_TIMEOUT_MS,
    private val displaySnapshot: () -> GestureEngine.DisplaySnapshot = {
        GestureEngine.DisplaySnapshot(display(), 1)
    },
    private val dispatchStep: suspend (GestureEngine.TimedGestureStep, AtomicBoolean) -> Boolean = { step, _ ->
        val first = step.strokes.firstOrNull()
        val p0 = first?.points?.firstOrNull()
        val p1 = first?.points?.lastOrNull()
        if (first != null && p0 != null && p1 != null) {
            dispatch(GestureEngine.GesturePlan(p0.x, p0.y, p1.x, p1.y, first.durationMs))
        } else {
            false
        }
    },
    private val actionStore: RemoteActionStore? = null,
    private val systemActionsExecutor: ((RemoteAction) -> SystemActionOutcome)? = null,
    private val availabilityResolver: ((RemoteAction, Boolean) -> ActionAvailability)? = null,
    private val torchStateProvider: () -> String = { RemoteProtocol.TORCH_STATES.UNKNOWN },
    private val ringtonePlayingProvider: () -> Boolean = { false },
    private val stopRingtone: () -> Boolean = { false },
    private val macroLoader: ((String) -> GestureMacro?)? = null,
    private val recordingActiveProvider: () -> Boolean = { false },
    private val foregroundPackageProvider: () -> String? = { null },
    private val delayFn: suspend (Long) -> Unit = { delay(it) },
    private val onDetachListeners: (() -> Unit)? = null,
) {

    private var collectJob: Job? = null
    private var connectionJob: Job? = null
    private val throttler = GestureThrottler(clock)
    private val stateLock = Any()
    private val seenIds = ArrayDeque<String>()
    private val pendingConfirmTokens = LinkedHashMap<String, String>()
    private val gestureMutex = Mutex()
    private val executionActive = AtomicBoolean(false)

    private data class ActiveRun(
        val cmdId: String,
        val runId: String,
        val actionId: String?,
        val targetPackage: String?,
        val startLayoutVersion: Int,
        val cancelToken: AtomicBoolean,
        @Volatile var cancelReason: String = RemoteProtocol.REASONS.CANCELLED,
        @Volatile var job: Job? = null,
    )

    @Volatile
    private var activeRun: ActiveRun? = null

    private val _activeRunId = MutableStateFlow("")
    val activeRunId: StateFlow<String> = _activeRunId.asStateFlow()

    private val _lastStatusNote = MutableStateFlow("")
    val lastStatusNote: StateFlow<String> = _lastStatusNote.asStateFlow()

    /** 回放/手势执行中标记，供 H1 录制器互斥校验（防止录制与回放并发或递归）。 */
    val isPlaybackActive: Boolean
        get() = executionActive.get() || activeRun != null

    /** 启动入站消息与连接状态监听。重复调用幂等。 */
    fun start() {
        if (collectJob?.isActive == true) return
        collectJob = scope.launch {
            client.incoming.collect { msg ->
                // 每条入站消息独立派发协程，保证 stop / hello / qlist 不被长宏阻塞。
                launch { handleIncoming(msg) }
            }
        }
        connectionJob = scope.launch {
            var prev = client.connection.value
            client.connection.collect { cur ->
                if (prev == ConnectionState.CONNECTED && cur != ConnectionState.CONNECTED) {
                    abortActiveRun(RemoteProtocol.REASONS.CANCELLED, stopRing = false)
                }
                prev = cur
            }
        }
    }

    /** 停止监听并中止正在执行的任务。 */
    fun stop() {
        abortActiveRun(RemoteProtocol.REASONS.CANCELLED, stopRing = false)
        collectJob?.cancel()
        collectJob = null
        connectionJob?.cancel()
        connectionJob = null
        onDetachListeners?.invoke()
    }

    /** 外部事件（转屏 / 无障碍撤回 / 目标切换 / 停止按钮）中止当前运行中手势或组合。 */
    fun abortActiveRun(
        reason: String = RemoteProtocol.REASONS.CANCELLED,
        stopRing: Boolean = false,
    ): String {
        val stoppedId: String
        val run = synchronized(stateLock) {
            val r = activeRun
            if (r != null) {
                r.cancelReason = reason
                r.cancelToken.set(true)
                r.job?.cancel()
                stoppedId = r.runId
            } else {
                stoppedId = ""
            }
            r
        }
        if (stopRing) {
            runCatching { stopRingtone() }
        }
        if (run != null) {
            _lastStatusNote.value = RemoteProtocol.ERROR_TEXT[reason] ?: "已取消"
        }
        return stoppedId
    }

    /** 无障碍服务报告布局变化时中止运行中的组合并可选同步状态。 */
    fun onLayoutChanged(snapshot: GestureEngine.DisplaySnapshot) {
        val run = activeRun
        if (run != null && snapshot.layoutVersion != run.startLayoutVersion) {
            abortActiveRun(RemoteProtocol.REASONS.STALE_LAYOUT)
        }
        scope.launch { pushStatusSnapshot() }
    }

    /** 无障碍服务启用/撤回通知。 */
    fun onAccessibilityChanged(enabled: Boolean) {
        if (!enabled) {
            abortActiveRun(RemoteProtocol.REASONS.A11Y_DISABLED)
        }
        scope.launch { pushStatusSnapshot() }
    }

    /** 前台窗口包名变化（仅基于 `TYPE_WINDOW_STATE_CHANGED`，不读窗口内容）。 */
    fun onForegroundPackageChanged(pkg: String) {
        val run = activeRun ?: return
        val target = run.targetPackage
        if (!target.isNullOrBlank() && pkg != target) {
            abortActiveRun(RemoteProtocol.REASONS.CANCELLED)
        }
    }

    /** 向手环主动推送一条精简 `status` 快照。 */
    suspend fun pushStatusSnapshot() {
        val snap = displaySnapshot()
        val a11y = serviceAvailable()
        val status = RemoteProtocol.StatusSnapshot(
            w = snap.display.widthPx,
            h = snap.display.heightPx,
            rot = snap.display.rotation,
            lv = snap.layoutVersion,
            cv = actionStore?.configVersion ?: 0,
            a11y = a11y,
            screenAllowed = screenOn(),
            rec = recordingActiveProvider(),
            torch = torchStateProvider(),
            activeRunId = _activeRunId.value,
            ring = ringtonePlayingProvider(),
            quickCount = actionStore?.allResolvedQuickCards()?.size ?: 0,
        )
        val json = RemoteProtocol.encodeStatus(status) ?: return
        withTimeoutOrNull(ackTimeoutMs) {
            runCatching { client.send(RemoteProtocol.APP_ID, json) }
        }
    }

    /** 手机 UI 本地试运行/执行某个动作（与手环走同一串行、锁屏、互斥检查链）。 */
    suspend fun executeLocalAction(
        actionId: String,
        confirmed: Boolean = false,
        runId: String = "",
    ): String {
        val store = actionStore ?: return RemoteProtocol.REASONS.STALE_CONFIG
        val action = store.actionById(actionId) ?: return RemoteProtocol.REASONS.STALE_CONFIG
        if (recordingActiveProvider()) return RemoteProtocol.REASONS.RECORDING_ACTIVE
        if (action.confirmRequired && !confirmed) return RemoteProtocol.REASONS.CONFIRM_REQUIRED
        val outcome = executeAction(
            cmdId = RemoteProtocol.makeId("loc"),
            action = action,
            requestedRunId = runId,
            emitAck2 = false,
        )
        _lastStatusNote.value = outcome.note
        return outcome.reason
    }

    /** 手机 UI 本地主动播放一条已保存 H1 组合手势。 */
    suspend fun executeLocalMacro(macroId: String): String {
        if (recordingActiveProvider()) return RemoteProtocol.REASONS.RECORDING_ACTIVE
        val outcome = executeMacro(
            cmdId = RemoteProtocol.makeId("mrun"),
            actionId = null,
            macroId = macroId,
            requestedRunId = "",
            emitAck2 = false,
        )
        _lastStatusNote.value = outcome.note
        return outcome.reason
    }

    /**
     * 处理一条入站消息。导出给单测直接驱动。
     * 非 `bandbox-remote` / 非合法帧 / 重复 id 一律忽略。
     */
    suspend fun handleIncoming(msg: IncomingMessage) {
        if (msg.app != RemoteProtocol.APP_ID) return
        val env = RemoteProtocol.parseAny(msg.json)
        if (env !is RemoteProtocol.EnvelopeResult.Success) return
        when (env.v) {
            RemoteProtocol.VERSION -> if (env.type == RemoteProtocol.TYPES.CMD) {
                handleV1Cmd(msg.json)
            }
            RemoteProtocol.VERSION_V2 -> when (env.type) {
                RemoteProtocol.TYPES.HELLO -> handleHello(msg.json)
                RemoteProtocol.TYPES.TOUCH -> handleTouch(msg.json)
                RemoteProtocol.TYPES.QLIST -> handleQList(msg.json)
                RemoteProtocol.TYPES.QEXEC -> handleQExec(msg.json)
                RemoteProtocol.TYPES.STOP -> handleStop(msg.json)
            }
        }
    }

    // -----------------------------------------------------------------------
    // v1 cmd（兼容老手环 + 五键映射 + A7 禁用 + 二次确认）
    // -----------------------------------------------------------------------

    private suspend fun handleV1Cmd(raw: String) {
        val check = RemoteProtocol.validateCmd(raw)
        if (!check.ok) return
        val cmd = check.cmd ?: return
        if (!dedupe(cmd.id)) return

        if (recordingActiveProvider()) {
            ackV1AndOptionalAck2(cmd.id, RemoteProtocol.REASONS.RECORDING_ACTIVE)
            return
        }

        val key = RemoteKey.fromWire(cmd.action) ?: return
        val store = actionStore
        if (store != null) {
            val snap = store.current
            val binding = snap.bindingFor(key)
            when (binding.mode) {
                KeyBindingMode.DISABLED -> {
                    ackV1AndOptionalAck2(cmd.id, RemoteProtocol.REASONS.DISABLED)
                    return
                }
                KeyBindingMode.ACTION -> {
                    val action = snap.actionById(binding.actionId)
                    if (action == null) {
                        ackV1AndOptionalAck2(cmd.id, RemoteProtocol.REASONS.DISABLED)
                        return
                    }
                    if (snap.effectiveConfirmRequired(binding, action)) {
                        val token = issueConfirmToken(action.id)
                        ackV1AndOptionalAck2(
                            cmd.id,
                            RemoteProtocol.REASONS.CONFIRM_REQUIRED,
                            token = token,
                            note = action.watchShortName(),
                        )
                        return
                    }
                    val outcome = executeAction(
                        cmdId = cmd.id,
                        action = action,
                        requestedRunId = "",
                        emitAck2 = false,
                    )
                    if (outcome.ok) {
                        ackV1(cmd.id, ok = true, reason = RemoteProtocol.ACK_REASONS.OK)
                    } else {
                        ackV1AndOptionalAck2(cmd.id, outcome.reason, note = outcome.note)
                    }
                    return
                }
                KeyBindingMode.DEFAULT -> Unit
            }
        }

        // 原默认五键动作（只有此处应用旧 invertVertical / invertHorizontal）。
        if (!serviceAvailable()) {
            ackV1(cmd.id, ok = false, reason = RemoteProtocol.ACK_REASONS.A11Y_DISABLED)
            return
        }
        if (!screenOn()) {
            ackV1(cmd.id, ok = false, reason = RemoteProtocol.ACK_REASONS.SCREEN_OFF)
            return
        }
        val gestureAction = GestureEngine.GestureAction.fromWire(cmd.action) ?: return
        val currentConfig = config()
        if (!throttler.accept(gestureAction, currentConfig.throttleMs, clock())) return

        val plan = GestureEngine.plan(gestureAction, currentConfig, display())
        if (plan == null) {
            ackV1(cmd.id, ok = false, reason = RemoteProtocol.ACK_REASONS.GESTURE_FAILED)
            return
        }
        val ok = runSerializedLegacy(plan)
        ackV1(
            cmd.id,
            ok = ok,
            reason = if (ok) RemoteProtocol.ACK_REASONS.OK else RemoteProtocol.ACK_REASONS.GESTURE_FAILED,
        )
    }

    private suspend fun runSerializedLegacy(plan: GestureEngine.GesturePlan): Boolean {
        return gestureMutex.withLock {
            if (recordingActiveProvider() || !serviceAvailable() || !screenOn()) return@withLock false
            executionActive.set(true)
            try {
                dispatch(plan)
            } catch (_: CancellationException) {
                false
            } catch (_: Exception) {
                false
            } finally {
                executionActive.set(false)
            }
        }
    }

    // -----------------------------------------------------------------------
    // v2 协商 / 触屏 / 快捷列表 / 执行 / 停止
    // -----------------------------------------------------------------------

    private suspend fun handleHello(raw: String) {
        val check = RemoteProtocol.validateHello(raw)
        if (!check.ok || check.value == null) return
        val hello = check.value
        val snap = displaySnapshot()
        val caps = RemoteProtocol.CapsSnapshot(
            pv = RemoteProtocol.VERSION_V2,
            feats = RemoteProtocol.FEATURE_LIST,
            w = snap.display.widthPx,
            h = snap.display.heightPx,
            rot = snap.display.rotation,
            lv = snap.layoutVersion,
            cv = actionStore?.configVersion ?: 0,
            a11y = serviceAvailable(),
            screenAllowed = screenOn(),
            rec = recordingActiveProvider(),
            torch = torchStateProvider(),
            activeRunId = _activeRunId.value,
            quickCount = actionStore?.allResolvedQuickCards()?.size ?: 0,
        )
        val json = RemoteProtocol.encodeCaps(caps, id = hello.id, ts = clock()) ?: return
        sendRaw(json)
    }

    private suspend fun handleQList(raw: String) {
        val check = RemoteProtocol.validateQList(raw)
        if (!check.ok || check.value == null) return
        val req = check.value
        val store = actionStore
        val cv = store?.configVersion ?: 0
        val a11y = serviceAvailable()
        val cards = if (store == null) {
            emptyList()
        } else if (req.group == RemoteProtocol.QUICK_GROUPS.ALL) {
            store.allResolvedQuickCards()
        } else {
            val g = QuickGroup.fromWire(req.group) ?: QuickGroup.COMMON
            store.quickCardsForGroup(g)
        }

        val total = cards.size
        val size = req.size.coerceIn(1, RemoteProtocol.QUICK_PAGE_SIZE)
        val pages = max(1, (total + size - 1) / size)
        val safePage = req.page.coerceIn(1, pages)
        val start = (safePage - 1) * size
        val end = (start + size).coerceAtMost(total)
        val runningActionId = activeRun?.actionId
        val ringPlaying = ringtonePlayingProvider()

        val items = if (start >= end) {
            emptyList()
        } else {
            cards.subList(start, end).map { resolved ->
                val act = resolved.action
                val avail = availabilityResolver?.invoke(act, a11y)
                    ?: defaultAvailability(act, a11y)
                val statusWire = when {
                    !avail.available && avail.reason == RemoteProtocol.REASONS.PERMISSION_MISSING ->
                        RemoteProtocol.QUICK_STATUS.PERMISSION_MISSING
                    !avail.available && avail.reason == RemoteProtocol.REASONS.API_UNSUPPORTED ->
                        RemoteProtocol.QUICK_STATUS.API_UNSUPPORTED
                    !avail.available && avail.reason == RemoteProtocol.REASONS.DISABLED ->
                        RemoteProtocol.QUICK_STATUS.DISABLED
                    avail.status in RemoteProtocol.QUICK_STATUS_LIST -> avail.status
                    avail.available -> RemoteProtocol.QUICK_STATUS.READY
                    else -> RemoteProtocol.QUICK_STATUS.UNAVAILABLE
                }
                val isRunning = (runningActionId != null && runningActionId == act.id) ||
                    (act.kind == RemoteActionKind.RINGTONE_TOGGLE && ringPlaying)
                // 严格仅下发白名单 6 字段（无包名、无轨迹）。
                RemoteProtocol.QuickItemSummary(
                    id = act.id,
                    name = resolved.effectiveShortName.ifBlank { act.watchShortName() }
                        .take(RemoteProtocol.MAX_SHORT_NAME_LEN),
                    group = resolved.card.group.wire,
                    status = statusWire,
                    confirm = act.confirmRequired,
                    running = isRunning,
                )
            }
        }

        val json = RemoteProtocol.encodeQPage(
            id = req.id,
            group = req.group,
            page = safePage,
            pages = pages,
            total = total,
            cv = cv,
            items = items,
            ts = clock(),
        ) ?: return
        sendRaw(json)
    }

    private suspend fun handleTouch(raw: String) {
        val check = RemoteProtocol.validateTouch(raw)
        if (!check.ok) {
            // 若能取出合法 id，回执具体原因（如 out-of-bounds）。
            val env = RemoteProtocol.parseV2(raw)
            if (env is RemoteProtocol.EnvelopeResult.Success) {
                val id = env.jsonObject.get("id")?.takeIf { it.isJsonPrimitive }?.asString
                if (!id.isNullOrEmpty() && dedupe(id)) {
                    val reason = if (check.reason == RemoteProtocol.REASONS.OUT_OF_BOUNDS) {
                        RemoteProtocol.REASONS.OUT_OF_BOUNDS
                    } else {
                        RemoteProtocol.REASONS.GESTURE_FAILED
                    }
                    ack2(id, RemoteProtocol.STATES.FAILED, reason)
                }
            }
            return
        }
        val msg = check.value ?: return
        if (!dedupe(msg.id)) return

        ack2(msg.id, RemoteProtocol.STATES.RECEIVED, RemoteProtocol.REASONS.OK)

        if (recordingActiveProvider()) {
            ack2(msg.id, RemoteProtocol.STATES.FAILED, RemoteProtocol.REASONS.RECORDING_ACTIVE)
            return
        }
        if (!serviceAvailable()) {
            ack2(msg.id, RemoteProtocol.STATES.FAILED, RemoteProtocol.REASONS.A11Y_DISABLED)
            return
        }
        if (!screenOn()) {
            ack2(msg.id, RemoteProtocol.STATES.FAILED, RemoteProtocol.REASONS.SCREEN_OFF)
            return
        }

        val snap = displaySnapshot()
        if (msg.lv != snap.layoutVersion) {
            ack2(msg.id, RemoteProtocol.STATES.FAILED, RemoteProtocol.REASONS.STALE_LAYOUT)
            return
        }
        if (msg.rot != null && msg.rot != snap.display.rotation) {
            ack2(msg.id, RemoteProtocol.STATES.FAILED, RemoteProtocol.REASONS.STALE_LAYOUT)
            return
        }

        if ((msg.op == RemoteProtocol.TOUCH_OPS.SWIPE || msg.op == RemoteProtocol.TOUCH_OPS.DRAG) && msg.path == null) {
            ack2(msg.id, RemoteProtocol.STATES.FAILED, RemoteProtocol.REASONS.GESTURE_FAILED, note = "缺少滑动路径")
            return
        }

        val sequence = buildTouchSequence(msg, snap.display)
        if (sequence == null) {
            ack2(msg.id, RemoteProtocol.STATES.FAILED, RemoteProtocol.REASONS.OUT_OF_BOUNDS)
            return
        }

        val outcome = runSequence(
            cmdId = msg.id,
            actionId = null,
            requestedRunId = "",
            sequence = sequence,
            targetPackage = null,
            startLayoutVersion = snap.layoutVersion,
            emitAck2 = true,
        )
        _lastStatusNote.value = outcome.note
    }

    private suspend fun handleQExec(raw: String) {
        val check = RemoteProtocol.validateQExec(raw)
        if (!check.ok || check.value == null) return
        val msg = check.value
        if (!dedupe(msg.id)) return

        ack2(msg.id, RemoteProtocol.STATES.RECEIVED, RemoteProtocol.REASONS.OK)

        if (recordingActiveProvider()) {
            ack2(msg.id, RemoteProtocol.STATES.FAILED, RemoteProtocol.REASONS.RECORDING_ACTIVE)
            return
        }
        val store = actionStore
        if (store == null) {
            ack2(msg.id, RemoteProtocol.STATES.FAILED, RemoteProtocol.REASONS.API_UNSUPPORTED)
            return
        }
        if (msg.cv != null && msg.cv != store.configVersion) {
            ack2(msg.id, RemoteProtocol.STATES.FAILED, RemoteProtocol.REASONS.STALE_CONFIG)
            return
        }
        val action = store.actionById(msg.actionId)
        if (action == null) {
            ack2(msg.id, RemoteProtocol.STATES.FAILED, RemoteProtocol.REASONS.STALE_CONFIG)
            return
        }
        if (action.confirmRequired) {
            if (!msg.confirmed) {
                val token = issueConfirmToken(action.id)
                ack2(
                    id = msg.id,
                    state = RemoteProtocol.STATES.FAILED,
                    reason = RemoteProtocol.REASONS.CONFIRM_REQUIRED,
                    token = token,
                    note = action.watchShortName(),
                )
                return
            }
            if (msg.token.isNotEmpty() && !consumeConfirmToken(msg.token, action.id)) {
                ack2(msg.id, RemoteProtocol.STATES.FAILED, RemoteProtocol.REASONS.STALE_CONFIG)
                return
            }
        }

        val outcome = executeAction(
            cmdId = msg.id,
            action = action,
            requestedRunId = msg.runId,
            emitAck2 = true,
        )
        _lastStatusNote.value = outcome.note
    }

    private suspend fun handleStop(raw: String) {
        val check = RemoteProtocol.validateStop(raw)
        if (!check.ok || check.value == null) return
        val msg = check.value
        if (!dedupe(msg.id)) return

        var stoppedRunId = ""
        val matchesRun = {
            val r = activeRun
            r != null && (msg.runId.isEmpty() || r.runId == msg.runId)
        }
        when (msg.target) {
            RemoteProtocol.STOP_TARGETS.ALL -> {
                if (matchesRun()) stoppedRunId = abortActiveRun(RemoteProtocol.REASONS.CANCELLED)
                stopRingtone()
            }
            RemoteProtocol.STOP_TARGETS.MACRO,
            RemoteProtocol.STOP_TARGETS.GESTURE,
            -> {
                if (matchesRun()) stoppedRunId = abortActiveRun(RemoteProtocol.REASONS.CANCELLED)
            }
            RemoteProtocol.STOP_TARGETS.RINGTONE -> {
                stopRingtone()
            }
        }
        ack2(
            id = msg.id,
            state = RemoteProtocol.STATES.COMPLETED,
            reason = RemoteProtocol.REASONS.OK,
            runId = stoppedRunId,
            note = "已发送停止",
        )
        pushStatusSnapshot()
    }

    // -----------------------------------------------------------------------
    // 统一动作与手势序列执行引擎
    // -----------------------------------------------------------------------

    private data class ExecOutcome(
        val ok: Boolean,
        val state: String,
        val reason: String,
        val note: String = "",
    )

    private suspend fun executeAction(
        cmdId: String,
        action: RemoteAction,
        requestedRunId: String,
        emitAck2: Boolean,
    ): ExecOutcome {
        if (recordingActiveProvider()) {
            if (emitAck2) ack2(cmdId, RemoteProtocol.STATES.FAILED, RemoteProtocol.REASONS.RECORDING_ACTIVE)
            return ExecOutcome(false, RemoteProtocol.STATES.FAILED, RemoteProtocol.REASONS.RECORDING_ACTIVE)
        }

        // 锁屏闸门：默认拦截全部；仅当用户显式开启开关且属于媒体键/音量/找手机时放行。
        val allowOnLock = actionStore?.current?.allowMediaAndRingOnLockScreen == true
        if (!screenOn() && !(allowOnLock && action.kind.allowedWhenLockPolicyEnabled)) {
            if (emitAck2) ack2(cmdId, RemoteProtocol.STATES.FAILED, RemoteProtocol.REASONS.SCREEN_OFF)
            return ExecOutcome(false, RemoteProtocol.STATES.FAILED, RemoteProtocol.REASONS.SCREEN_OFF)
        }

        if (action.kind.requiresAccessibility && !serviceAvailable()) {
            if (emitAck2) ack2(cmdId, RemoteProtocol.STATES.FAILED, RemoteProtocol.REASONS.A11Y_DISABLED)
            return ExecOutcome(false, RemoteProtocol.STATES.FAILED, RemoteProtocol.REASONS.A11Y_DISABLED)
        }

        return when (action.kind) {
            RemoteActionKind.MACRO_REF -> executeMacro(
                cmdId = cmdId,
                actionId = action.id,
                macroId = action.params.macroId,
                requestedRunId = requestedRunId,
                emitAck2 = emitAck2,
            )
            RemoteActionKind.TAP_PRESET,
            RemoteActionKind.DOUBLE_TAP_PRESET,
            RemoteActionKind.LONG_PRESS_PRESET,
            RemoteActionKind.SWIPE_PRESET,
            RemoteActionKind.PINCH_PRESET,
            -> {
                val snap = displaySnapshot()
                val seq = buildPresetSequence(action, snap.display)
                if (seq == null) {
                    if (emitAck2) ack2(cmdId, RemoteProtocol.STATES.FAILED, RemoteProtocol.REASONS.OUT_OF_BOUNDS)
                    return ExecOutcome(false, RemoteProtocol.STATES.FAILED, RemoteProtocol.REASONS.OUT_OF_BOUNDS)
                }
                runSequence(
                    cmdId = cmdId,
                    actionId = action.id,
                    requestedRunId = requestedRunId,
                    sequence = seq,
                    targetPackage = null,
                    startLayoutVersion = snap.layoutVersion,
                    emitAck2 = emitAck2,
                )
            }
            else -> {
                val executor = systemActionsExecutor
                if (executor == null) {
                    if (emitAck2) ack2(cmdId, RemoteProtocol.STATES.FAILED, RemoteProtocol.REASONS.API_UNSUPPORTED)
                    return ExecOutcome(false, RemoteProtocol.STATES.FAILED, RemoteProtocol.REASONS.API_UNSUPPORTED)
                }
                if (emitAck2) ack2(cmdId, RemoteProtocol.STATES.RUNNING, RemoteProtocol.REASONS.OK)
                val res = try {
                    executor(action)
                } catch (_: Exception) {
                    SystemActionOutcome.Failed(RemoteProtocol.REASONS.GESTURE_FAILED, "动作执行异常")
                }
                when (res) {
                    is SystemActionOutcome.Completed -> {
                        if (emitAck2) {
                            ack2(cmdId, RemoteProtocol.STATES.COMPLETED, RemoteProtocol.REASONS.OK, note = res.detail)
                        }
                        if (action.kind == RemoteActionKind.TORCH_TOGGLE || action.kind == RemoteActionKind.RINGTONE_TOGGLE) {
                            pushStatusSnapshot()
                        }
                        ExecOutcome(true, RemoteProtocol.STATES.COMPLETED, RemoteProtocol.REASONS.OK, res.detail)
                    }
                    is SystemActionOutcome.Sent -> {
                        if (emitAck2) {
                            ack2(cmdId, RemoteProtocol.STATES.SENT, RemoteProtocol.REASONS.OK, note = res.detail)
                        }
                        ExecOutcome(true, RemoteProtocol.STATES.SENT, RemoteProtocol.REASONS.OK, res.detail)
                    }
                    is SystemActionOutcome.Failed -> {
                        val validReason = if (RemoteProtocol.isValidReason(res.reason)) {
                            res.reason
                        } else {
                            RemoteProtocol.REASONS.GESTURE_FAILED
                        }
                        if (emitAck2) {
                            ack2(cmdId, RemoteProtocol.STATES.FAILED, validReason, note = res.detail)
                        }
                        ExecOutcome(false, RemoteProtocol.STATES.FAILED, validReason, res.detail)
                    }
                }
            }
        }
    }

    private suspend fun executeMacro(
        cmdId: String,
        actionId: String?,
        macroId: String,
        requestedRunId: String,
        emitAck2: Boolean,
    ): ExecOutcome {
        if (!serviceAvailable()) {
            if (emitAck2) ack2(cmdId, RemoteProtocol.STATES.FAILED, RemoteProtocol.REASONS.A11Y_DISABLED)
            return ExecOutcome(false, RemoteProtocol.STATES.FAILED, RemoteProtocol.REASONS.A11Y_DISABLED)
        }
        if (!screenOn()) {
            if (emitAck2) ack2(cmdId, RemoteProtocol.STATES.FAILED, RemoteProtocol.REASONS.SCREEN_OFF)
            return ExecOutcome(false, RemoteProtocol.STATES.FAILED, RemoteProtocol.REASONS.SCREEN_OFF)
        }
        val macro = macroLoader?.invoke(macroId)
        if (macro == null) {
            if (emitAck2) ack2(cmdId, RemoteProtocol.STATES.FAILED, RemoteProtocol.REASONS.STALE_CONFIG, note = "组合不存在")
            return ExecOutcome(false, RemoteProtocol.STATES.FAILED, RemoteProtocol.REASONS.STALE_CONFIG, "组合不存在")
        }
        val snap = displaySnapshot()
        if (macro.target.widthPx > 0 && macro.target.rotation != snap.display.rotation) {
            if (emitAck2) ack2(cmdId, RemoteProtocol.STATES.FAILED, RemoteProtocol.REASONS.STALE_LAYOUT, note = "方向不一致")
            return ExecOutcome(false, RemoteProtocol.STATES.FAILED, RemoteProtocol.REASONS.STALE_LAYOUT, "方向不一致")
        }
        val fgPkg = foregroundPackageProvider()
        val targetPkg = macro.target.packageName?.takeIf { it.isNotBlank() }
        if (targetPkg != null && fgPkg != null && fgPkg != targetPkg) {
            if (emitAck2) ack2(cmdId, RemoteProtocol.STATES.FAILED, RemoteProtocol.REASONS.STALE_LAYOUT, note = "目标应用不匹配")
            return ExecOutcome(false, RemoteProtocol.STATES.FAILED, RemoteProtocol.REASONS.STALE_LAYOUT, "目标应用不匹配")
        }

        val stepInputs = macro.steps.map { step ->
            GestureEngine.NormalizedStepInput(
                delayBeforeMs = step.waitBeforeMs,
                strokes = step.strokes.map { stroke ->
                    GestureEngine.NormalizedStrokeInput(
                        points = stroke.points.map { pt ->
                            GestureEngine.NormalizedPoint(pt.nx, pt.ny, pt.tOffsetMs)
                        },
                        startTimeMs = stroke.startOffsetMs,
                        durationMs = stroke.durationMs,
                    )
                },
                label = step.label,
            )
        }
        val seq = GestureEngine.buildSequence(stepInputs, snap.display, macro.name)
        if (seq == null) {
            if (emitAck2) ack2(cmdId, RemoteProtocol.STATES.FAILED, RemoteProtocol.REASONS.OUT_OF_BOUNDS, note = "组合轨迹越界")
            return ExecOutcome(false, RemoteProtocol.STATES.FAILED, RemoteProtocol.REASONS.OUT_OF_BOUNDS, "组合轨迹越界")
        }

        return runSequence(
            cmdId = cmdId,
            actionId = actionId,
            requestedRunId = requestedRunId,
            sequence = seq,
            targetPackage = targetPkg,
            startLayoutVersion = snap.layoutVersion,
            emitAck2 = emitAck2,
        )
    }

    private suspend fun runSequence(
        cmdId: String,
        actionId: String?,
        requestedRunId: String,
        sequence: GestureEngine.GestureSequence,
        targetPackage: String?,
        startLayoutVersion: Int,
        emitAck2: Boolean,
    ): ExecOutcome {
        val runId = requestedRunId.ifBlank { RemoteProtocol.makeId("run") }
        val totalSteps = sequence.steps.size
        val myJob = coroutineContext[Job]
        val cancelToken = AtomicBoolean(false)

        return gestureMutex.withLock {
            val run = ActiveRun(
                cmdId = cmdId,
                runId = runId,
                actionId = actionId,
                targetPackage = targetPackage,
                startLayoutVersion = startLayoutVersion,
                cancelToken = cancelToken,
                job = myJob,
            )
            synchronized(stateLock) {
                activeRun = run
            }
            executionActive.set(true)
            _activeRunId.value = runId
            try {
                for (index in 0 until totalSteps) {
                    val step = sequence.steps[index]
                    val abortReason = checkAbortCondition(run)
                    if (abortReason != null) {
                        val st = if (abortReason == RemoteProtocol.REASONS.CANCELLED) {
                            RemoteProtocol.STATES.CANCELLED
                        } else {
                            RemoteProtocol.STATES.FAILED
                        }
                        if (emitAck2) ack2(cmdId, st, abortReason, runId = runId, step = index + 1, steps = totalSteps)
                        return@withLock ExecOutcome(false, st, abortReason)
                    }

                    if (step.delayBeforeMs > 0L) {
                        delayFn(step.delayBeforeMs)
                        val afterWaitAbort = checkAbortCondition(run)
                        if (afterWaitAbort != null) {
                            val st = if (afterWaitAbort == RemoteProtocol.REASONS.CANCELLED) {
                                RemoteProtocol.STATES.CANCELLED
                            } else {
                                RemoteProtocol.STATES.FAILED
                            }
                            if (emitAck2) ack2(cmdId, st, afterWaitAbort, runId = runId, step = index + 1, steps = totalSteps)
                            return@withLock ExecOutcome(false, st, afterWaitAbort)
                        }
                    }

                    if (emitAck2) {
                        ack2(
                            id = cmdId,
                            state = RemoteProtocol.STATES.RUNNING,
                            reason = RemoteProtocol.REASONS.OK,
                            runId = runId,
                            step = index + 1,
                            steps = totalSteps,
                        )
                    }

                    val stepOk = try {
                        dispatchStep(step, cancelToken)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        false
                    }
                    if (!stepOk) {
                        val postReason = checkAbortCondition(run)
                        val finalReason = postReason ?: RemoteProtocol.REASONS.GESTURE_FAILED
                        val st = if (finalReason == RemoteProtocol.REASONS.CANCELLED) {
                            RemoteProtocol.STATES.CANCELLED
                        } else {
                            RemoteProtocol.STATES.FAILED
                        }
                        if (emitAck2) ack2(cmdId, st, finalReason, runId = runId, step = index + 1, steps = totalSteps)
                        // 严禁自动重试。
                        return@withLock ExecOutcome(false, st, finalReason)
                    }
                }
                if (emitAck2) {
                    ack2(
                        id = cmdId,
                        state = RemoteProtocol.STATES.COMPLETED,
                        reason = RemoteProtocol.REASONS.OK,
                        runId = runId,
                        step = totalSteps,
                        steps = totalSteps,
                    )
                }
                ExecOutcome(true, RemoteProtocol.STATES.COMPLETED, RemoteProtocol.REASONS.OK, "已执行")
            } catch (_: CancellationException) {
                val reason = run.cancelReason.ifBlank { RemoteProtocol.REASONS.CANCELLED }
                val st = if (reason == RemoteProtocol.REASONS.CANCELLED) {
                    RemoteProtocol.STATES.CANCELLED
                } else {
                    RemoteProtocol.STATES.FAILED
                }
                if (emitAck2) {
                    withContext(NonCancellable) {
                        ack2(cmdId, st, reason, runId = runId)
                    }
                }
                ExecOutcome(false, st, reason)
            } finally {
                synchronized(stateLock) {
                    if (activeRun === run) {
                        activeRun = null
                    }
                }
                executionActive.set(false)
                _activeRunId.value = ""
            }
        }
    }

    private fun checkAbortCondition(run: ActiveRun): String? {
        if (run.cancelToken.get()) return run.cancelReason
        if (recordingActiveProvider()) return RemoteProtocol.REASONS.RECORDING_ACTIVE
        if (!serviceAvailable()) return RemoteProtocol.REASONS.A11Y_DISABLED
        if (!screenOn()) return RemoteProtocol.REASONS.SCREEN_OFF
        if (displaySnapshot().layoutVersion != run.startLayoutVersion) {
            return RemoteProtocol.REASONS.STALE_LAYOUT
        }
        val targetPkg = run.targetPackage
        val currentPkg = foregroundPackageProvider()
        if (!targetPkg.isNullOrBlank() && currentPkg != null && currentPkg != targetPkg) {
            return RemoteProtocol.REASONS.CANCELLED
        }
        return null
    }

    /**
     * 将 v2 `touch` 帧（归一化坐标已处于手机当前显示坐标系）转换为像素手势序列。
     * 严禁再次按 rotation 旋转！越界返回 null，严禁夹紧边缘！
     */
    private fun buildTouchSequence(
        msg: RemoteProtocol.TouchMessage,
        display: GestureEngine.DisplayInfo,
    ): GestureEngine.GestureSequence? {
        val target = RemoteCoordinateMapper.mapNormToTarget(msg.x, msg.y, display.widthPx, display.heightPx)
            ?: return null
        val px = target.x.toFloat()
        val py = target.y.toFloat()
        return when (msg.op) {
            RemoteProtocol.TOUCH_OPS.TAP ->
                GestureEngine.buildTap(px, py, display, msg.dur?.toLong() ?: GestureEngine.DEFAULT_TAP_DURATION_MS)
            RemoteProtocol.TOUCH_OPS.DOUBLE_TAP ->
                GestureEngine.buildDoubleTap(
                    px,
                    py,
                    display,
                    tapDurationMs = msg.dur?.toLong() ?: GestureEngine.DEFAULT_TAP_DURATION_MS,
                )
            RemoteProtocol.TOUCH_OPS.LONG_PRESS ->
                GestureEngine.buildLongPress(
                    px,
                    py,
                    display,
                    holdMs = msg.hold?.toLong() ?: msg.dur?.toLong() ?: GestureEngine.DEFAULT_LONG_PRESS_MS,
                )
            RemoteProtocol.TOUCH_OPS.SWIPE -> {
                val path = mapNormPoints(msg.path, display) ?: return null
                GestureEngine.buildSwipe(path, display, msg.dur?.toLong() ?: GestureEngine.DEFAULT_SWIPE_DURATION_MS)
            }
            RemoteProtocol.TOUCH_OPS.DRAG -> {
                val path = mapNormPoints(msg.path, display) ?: return null
                GestureEngine.buildDrag(
                    path,
                    display,
                    holdMs = msg.hold?.toLong() ?: GestureEngine.DEFAULT_DRAG_HOLD_MS,
                    moveDurationMs = msg.dur?.toLong() ?: GestureEngine.DEFAULT_DRAG_MOVE_MS,
                )
            }
            RemoteProtocol.TOUCH_OPS.PINCH_IN ->
                GestureEngine.buildPinchIn(
                    px,
                    py,
                    display,
                    scale = msg.scale?.toFloat() ?: GestureEngine.DEFAULT_PINCH_SCALE,
                    durationMs = msg.dur?.toLong() ?: GestureEngine.DEFAULT_PINCH_DURATION_MS,
                )
            RemoteProtocol.TOUCH_OPS.PINCH_OUT ->
                GestureEngine.buildPinchOut(
                    px,
                    py,
                    display,
                    scale = msg.scale?.toFloat() ?: GestureEngine.DEFAULT_PINCH_SCALE,
                    durationMs = msg.dur?.toLong() ?: GestureEngine.DEFAULT_PINCH_DURATION_MS,
                )
            else -> null
        }
    }

    /** 将动作库中的 A2–A6 预设转为像素手势序列（不受旧上下/左右反转影响）。 */
    private fun buildPresetSequence(
        action: RemoteAction,
        display: GestureEngine.DisplayInfo,
    ): GestureEngine.GestureSequence? {
        val p = action.params
        val pt = GestureEngine.normalizedToPixel(p.nx, p.ny, display)
        return when (action.kind) {
            RemoteActionKind.TAP_PRESET -> {
                val (x, y) = pt ?: return null
                GestureEngine.buildTap(x, y, display, p.durationMs ?: GestureEngine.DEFAULT_TAP_DURATION_MS)
            }
            RemoteActionKind.DOUBLE_TAP_PRESET -> {
                val (x, y) = pt ?: return null
                GestureEngine.buildDoubleTap(
                    x,
                    y,
                    display,
                    tapDurationMs = p.durationMs ?: GestureEngine.DEFAULT_TAP_DURATION_MS,
                    gapMs = p.gapMs ?: GestureEngine.DEFAULT_DOUBLE_TAP_GAP_MS,
                )
            }
            RemoteActionKind.LONG_PRESS_PRESET -> {
                val (x, y) = pt ?: return null
                GestureEngine.buildLongPress(x, y, display, p.holdMs ?: p.durationMs ?: GestureEngine.DEFAULT_LONG_PRESS_MS)
            }
            RemoteActionKind.SWIPE_PRESET -> {
                val mapped = ArrayList<GestureEngine.PathPoint>(p.points.size)
                for (np in p.points) {
                    val (x, y) = GestureEngine.normalizedToPixel(np.nx, np.ny, display) ?: return null
                    mapped.add(GestureEngine.PathPoint(x, y, np.tOffsetMs))
                }
                if (p.drag) {
                    GestureEngine.buildDrag(
                        mapped,
                        display,
                        holdMs = p.holdMs ?: GestureEngine.DEFAULT_DRAG_HOLD_MS,
                        moveDurationMs = p.durationMs ?: GestureEngine.DEFAULT_DRAG_MOVE_MS,
                    )
                } else {
                    GestureEngine.buildSwipe(mapped, display, p.durationMs ?: GestureEngine.DEFAULT_SWIPE_DURATION_MS)
                }
            }
            RemoteActionKind.PINCH_PRESET -> {
                val (x, y) = pt ?: return null
                GestureEngine.buildPinch(
                    x,
                    y,
                    zoomIn = p.zoomIn,
                    display = display,
                    scale = p.scale,
                    durationMs = p.durationMs ?: GestureEngine.DEFAULT_PINCH_DURATION_MS,
                )
            }
            else -> null
        }
    }

    private fun mapNormPoints(
        points: List<RemoteProtocol.NormPoint>?,
        display: GestureEngine.DisplayInfo,
    ): List<GestureEngine.PathPoint>? {
        if (points == null || points.size < 2) return null
        val out = ArrayList<GestureEngine.PathPoint>(points.size)
        for (p in points) {
            val px = RemoteCoordinateMapper.mapNormToTarget(p.x, p.y, display.widthPx, display.heightPx)
                ?: return null
            out.add(GestureEngine.PathPoint(px.x.toFloat(), px.y.toFloat(), 0L))
        }
        return out
    }

    private fun defaultAvailability(action: RemoteAction, a11y: Boolean): ActionAvailability {
        return when {
            action.kind == RemoteActionKind.TORCH_TOGGLE -> {
                val t = torchStateProvider()
                when (t) {
                    RemoteProtocol.TORCH_STATES.ON -> ActionAvailability(true, RemoteProtocol.QUICK_STATUS.ON)
                    RemoteProtocol.TORCH_STATES.OFF -> ActionAvailability(true, RemoteProtocol.QUICK_STATUS.OFF)
                    RemoteProtocol.TORCH_STATES.UNAVAILABLE -> ActionAvailability(false, RemoteProtocol.QUICK_STATUS.UNAVAILABLE)
                    else -> ActionAvailability(true, RemoteProtocol.QUICK_STATUS.UNKNOWN)
                }
            }
            action.kind == RemoteActionKind.RINGTONE_TOGGLE -> {
                if (ringtonePlayingProvider()) ActionAvailability(true, RemoteProtocol.QUICK_STATUS.ON)
                else ActionAvailability(true, RemoteProtocol.QUICK_STATUS.OFF)
            }
            action.kind.requiresAccessibility && !a11y ->
                ActionAvailability(false, RemoteProtocol.QUICK_STATUS.UNAVAILABLE, RemoteProtocol.REASONS.A11Y_DISABLED)
            else -> ActionAvailability(true, RemoteProtocol.QUICK_STATUS.READY)
        }
    }

    // -----------------------------------------------------------------------
    // 回执与令牌工具
    // -----------------------------------------------------------------------

    private suspend fun ackV1(id: String, ok: Boolean, reason: String) {
        val json = RemoteProtocol.encodeAck(id, ok, reason) ?: return
        sendRaw(json)
    }

    /**
     * 对 v1 `cmd` 发送兼容老手环的 v1 `ack`；若失败原因属于 v2 精细码（如 `disabled`、
     * `confirm-required`、`recording-active`），同时发送 `ack2` 供新版手环精确呈现。
     */
    private suspend fun ackV1AndOptionalAck2(
        id: String,
        v2Reason: String,
        token: String = "",
        note: String = "",
    ) {
        val v1Reason = RemoteProtocol.toV1AckReason(v2Reason)
        ackV1(id, ok = false, reason = v1Reason)
        if (v2Reason != v1Reason) {
            ack2(id, RemoteProtocol.STATES.FAILED, v2Reason, token = token, note = note)
        }
    }

    private suspend fun ack2(
        id: String,
        state: String,
        reason: String,
        runId: String? = null,
        step: Int? = null,
        steps: Int? = null,
        token: String? = null,
        note: String? = null,
    ) {
        val json = RemoteProtocol.encodeAck2(
            id = id,
            state = state,
            reason = reason,
            runId = runId,
            step = step,
            steps = steps,
            token = token,
            note = note,
            ts = clock(),
        ) ?: return
        sendRaw(json)
    }

    private suspend fun sendRaw(json: String) {
        withTimeoutOrNull(ackTimeoutMs) {
            runCatching { client.send(RemoteProtocol.APP_ID, json) }
        }
    }

    private fun dedupe(id: String): Boolean = synchronized(stateLock) {
        if (seenIds.contains(id)) return@synchronized false
        seenIds.addLast(id)
        while (seenIds.size > MAX_SEEN_IDS) seenIds.removeFirst()
        true
    }

    private fun issueConfirmToken(actionId: String): String = synchronized(stateLock) {
        val token = RemoteProtocol.makeId("cf")
        pendingConfirmTokens[token] = actionId
        while (pendingConfirmTokens.size > MAX_CONFIRM_TOKENS) {
            val oldest = pendingConfirmTokens.entries.firstOrNull()?.key ?: break
            pendingConfirmTokens.remove(oldest)
        }
        token
    }

    private fun consumeConfirmToken(token: String, actionId: String): Boolean = synchronized(stateLock) {
        val expected = pendingConfirmTokens[token] ?: return@synchronized false
        if (expected != actionId) return@synchronized false
        pendingConfirmTokens.remove(token)
        true
    }

    companion object {
        /** 等待回执发送的超时。 */
        const val ACK_TIMEOUT_MS = 3_000L

        /** 等待系统手势回调的超时。 */
        const val DISPATCH_TIMEOUT_MS = 6_000L

        private const val MAX_SEEN_IDS = 256
        private const val MAX_CONFIRM_TOKENS = 32

        /**
         * 生产装配：接入动作库、系统动作、H1 组合库与录制器互斥守卫。
         * 保留旧 3 参重载以免既有调用点在 DI 更新前编译中断。
         */
        fun create(
            context: Context,
            client: CompanionClient,
            prefs: RemotePrefs,
            scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
        ): RemoteCommandRouter = create(
            context = context,
            client = client,
            prefs = prefs,
            actionStore = RemoteActionStore.create(context),
            systemActions = RemoteSystemActions(context),
            macroStore = null,
            recorder = null,
            scope = scope,
        )

        /** 完整生产装配（供 `AppContainer` 注入全部协作对象）。 */
        fun create(
            context: Context,
            client: CompanionClient,
            prefs: RemotePrefs,
            actionStore: RemoteActionStore,
            systemActions: RemoteSystemActions,
            macroStore: GestureMacroStore? = null,
            recorder: GestureRecorder? = null,
            scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
        ): RemoteCommandRouter {
            val appContext = context.applicationContext
            lateinit var router: RemoteCommandRouter

            val layoutListener: (GestureEngine.DisplaySnapshot) -> Unit = { snap ->
                router.onLayoutChanged(snap)
            }
            val availListener: (Boolean) -> Unit = { enabled ->
                router.onAccessibilityChanged(enabled)
            }
            val pkgListener: (String) -> Unit = { pkg ->
                router.onForegroundPackageChanged(pkg)
            }

            router = RemoteCommandRouter(
                client = client,
                scope = scope,
                serviceAvailable = { RemoteAccessibilityService.isRunning() },
                screenOn = { canInject(appContext) },
                display = {
                    RemoteAccessibilityService.current()?.displayInfo()
                        ?: GestureEngine.DisplayInfo(0, 0, GestureEngine.Rotation.ROTATION_0)
                },
                displaySnapshot = {
                    RemoteAccessibilityService.current()?.displaySnapshot()
                        ?: GestureEngine.DisplaySnapshot(
                            GestureEngine.DisplayInfo(0, 0, GestureEngine.Rotation.ROTATION_0),
                            RemoteAccessibilityService.layoutVersion,
                        )
                },
                dispatch = { plan -> dispatchStepViaService(GestureEngine.planToStep(plan), AtomicBoolean(false)) },
                dispatchStep = { step, cancelToken -> dispatchStepViaService(step, cancelToken) },
                config = { prefs.config },
                actionStore = actionStore,
                systemActionsExecutor = { action -> systemActions.execute(action) },
                availabilityResolver = { action, a11y -> systemActions.availabilityOf(action, a11y) },
                torchStateProvider = { systemActions.torchState.value.wire },
                ringtonePlayingProvider = { systemActions.ringtonePlaying.value },
                stopRingtone = { systemActions.stopRingtone() },
                macroLoader = { id -> macroStore?.get(id) },
                recordingActiveProvider = { recorder?.isRecordingOrPaused == true },
                foregroundPackageProvider = { RemoteAccessibilityService.lastPackageName },
                onDetachListeners = {
                    RemoteAccessibilityService.removeLayoutListener(layoutListener)
                    RemoteAccessibilityService.removeAvailabilityListener(availListener)
                    RemoteAccessibilityService.removePackageListener(pkgListener)
                },
            )

            RemoteAccessibilityService.addLayoutListener(layoutListener)
            RemoteAccessibilityService.addAvailabilityListener(availListener)
            RemoteAccessibilityService.addPackageListener(pkgListener)
            recorder?.setPlaybackActiveProvider { router.isPlaybackActive }
            return router
        }

        private fun isScreenOn(context: Context): Boolean {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
            return pm.isInteractive
        }

        /** 可用于注入手势：亮屏 **且** 未锁屏。 */
        fun canInject(context: Context): Boolean =
            gateAllows(isScreenOn(context), isKeyguardLocked(context))

        /** 纯判据，便于 JVM 单测：亮屏且未锁屏才允许注入。 */
        fun gateAllows(screenOn: Boolean, keyguardLocked: Boolean): Boolean = screenOn && !keyguardLocked

        private fun isKeyguardLocked(context: Context): Boolean {
            val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager ?: return false
            return km.isKeyguardLocked
        }

        /** 把无障碍服务的回调式多轨 dispatchStep 桥接成挂起调用，并加超时。 */
        private suspend fun dispatchStepViaService(
            step: GestureEngine.TimedGestureStep,
            cancelToken: AtomicBoolean,
        ): Boolean {
            val service = RemoteAccessibilityService.current() ?: return false
            val timeoutMs = max(DISPATCH_TIMEOUT_MS, step.gestureDurationMs + 2_000L)
            return withTimeoutOrNull(timeoutMs) {
                suspendCancellableCoroutine { continuation ->
                    continuation.invokeOnCancellation {
                        cancelToken.set(true)
                    }
                    val queued = try {
                        service.dispatchStep(
                            step = step,
                            onResult = { ok ->
                                if (continuation.isActive) continuation.resume(ok)
                            },
                            cancelToken = cancelToken,
                        )
                    } catch (_: Exception) {
                        false
                    }
                    if (!queued && continuation.isActive) continuation.resume(false)
                }
            } ?: false
        }
    }
}
