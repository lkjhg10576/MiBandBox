package com.lkjhg.bandbox.feature.remote

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs
import kotlin.random.Random

/**
 * H1 手势录制状态机与多指轨迹记录器（无 `android.*` 依赖，纯 JVM 可测）。
 *
 * 状态迁移：
 * `IDLE -> RECORDING <-> PAUSED -> REVIEWING -> IDLE`
 * 任意安全中断 -> `ABORTED`（丢弃未完成笔画与临时草稿，绝不静默续录）。
 *
 * 安全红线：
 * - 只有用户显式操作且悬浮控制条就绪时才允许启动；
 * - 录制与回放严格互斥（回放中禁止启动录制；录制/暂停中拒绝一切遥控手势，不排队补发）；
 * - 暂停期间的输入与耗时严格排除在时间线之外；
 * - `stop()` / `save` / `preview` / `bind` 永不触发回放或 `dispatchGesture`；
 * - 跨应用未验证目标默认拒绝录制，绝不伪装成已支持。
 */
class GestureRecorder(
    private val clock: () -> Long = System::currentTimeMillis,
    private var overlayAvailable: () -> Boolean = { true },
    private var playbackActive: () -> Boolean = { false },
) {
    enum class RecorderState {
        IDLE,
        RECORDING,
        PAUSED,
        REVIEWING,
        ABORTED,
    }

    enum class MotionAction {
        DOWN,
        POINTER_DOWN,
        MOVE,
        POINTER_UP,
        UP,
        CANCEL,
    }

    enum class AbortReason(val label: String) {
        DISCONNECTED("连接已断开，已中止录制并丢弃临时轨迹"),
        SCREEN_LOCKED_OR_OFF("屏幕已锁定或息屏，已中止录制并丢弃临时轨迹"),
        TARGET_SWITCHED("目标应用已切换，已中止录制并丢弃临时轨迹"),
        ROTATION_CHANGED("屏幕方向已变化，已中止录制并丢弃临时轨迹"),
        OVERLAY_UNAVAILABLE("悬浮控制条不可用，已中止录制并丢弃临时轨迹"),
        PERMISSION_REVOKED("相关权限已撤回，已中止录制并丢弃临时轨迹"),
        ABNORMAL_EXIT("异常退出，已丢弃临时轨迹，不会自动续录"),
        USER_CANCELLED("已取消录制并丢弃临时轨迹"),
        INVALID_TARGET("目标信息无效，已中止录制"),
        PLAYBACK_CONFLICT("正在执行回放，已中止录制以防冲突"),
    }

    enum class StartRefusal {
        ALREADY_ACTIVE,
        PLAYBACK_ACTIVE,
        OVERLAY_UNAVAILABLE,
        CROSS_APP_UNSUPPORTED,
        INVALID_TARGET,
        USER_CONFIRMATION_REQUIRED,
    }

    sealed class StartResult {
        data object Started : StartResult()
        data class Refused(val reason: StartRefusal, val message: String) : StartResult()
    }

    /** 单帧中的一个触点（归一化相对目标区域 `0f..1f`）。 */
    data class PointerSample(
        val pointerId: Int,
        val nx: Float,
        val ny: Float,
    )

    /** 单帧中的原始像素触点，由 [feedRawPointerFrame] 按 `px / (size - 1)` 归一化。 */
    data class RawPointerSample(
        val pointerId: Int,
        val xPx: Float,
        val yPx: Float,
    )

    /** 归一化输入帧：伴侣内测页与单元测试共用同一入口。 */
    data class MotionFrame(
        val action: MotionAction,
        val actionPointerId: Int,
        val pointers: List<PointerSample>,
        val eventTimeMs: Long,
    )

    /** 对外不可变状态快照。 */
    data class RecorderSnapshot(
        val state: RecorderState = RecorderState.IDLE,
        val target: MacroTarget? = null,
        val activeElapsedMs: Long = 0L,
        val stepCount: Int = 0,
        val hasActivePointers: Boolean = false,
        val discardedIncompleteCount: Int = 0,
        val lastAbortReason: AbortReason? = null,
        val lastAbortMessage: String? = null,
        val draft: MacroDraft? = null,
    ) {
        val isRecordingOrPaused: Boolean
            get() = state == RecorderState.RECORDING || state == RecorderState.PAUSED
    }

    private class ActiveStroke(
        val pointerId: Int,
        val startOffsetMs: Long,
        val startActiveMs: Long,
        val points: MutableList<TouchPoint>,
    )

    private val lock = Any()

    private val _snapshot = MutableStateFlow(RecorderSnapshot())
    val snapshot: StateFlow<RecorderSnapshot> = _snapshot.asStateFlow()

    private val _isRecordingOrPausedFlow = MutableStateFlow(false)
    /** 供 [RemoteCommandRouter] 订阅，录制或暂停期间拒绝一切远端手势（不排队补发）。 */
    val isRecordingOrPausedFlow: StateFlow<Boolean> = _isRecordingOrPausedFlow.asStateFlow()

    /** 供 [RemoteCommandRouter] 同步读取的互斥守卫。 */
    val isRecordingOrPaused: Boolean
        get() = _isRecordingOrPausedFlow.value

    private var state: RecorderState = RecorderState.IDLE
    private var currentTarget: MacroTarget? = null
    private var currentDraftId: String = ""
    private var sessionCreatedAtMs: Long = 0L

    private var activeBaselineMs: Long = 0L
    private var segmentStartMs: Long = 0L
    private var lastCompletedStepEndActiveMs: Long = 0L
    private var discardedIncompleteCount: Int = 0
    private var lastAbortReason: AbortReason? = null
    private var lastAbortMessage: String? = null

    private val committedSteps = mutableListOf<MacroStep>()
    private var gestureStartActiveMs: Long = -1L
    private var gestureWaitBeforeMs: Long = 0L
    private val activePointers = LinkedHashMap<Int, ActiveStroke>()
    private val finishedStrokes = mutableListOf<ActiveStroke>()
    private var currentDraft: MacroDraft? = null
    private var stepCounter: Int = 0

    @Volatile
    private var onAbortedListener: ((AbortReason, String) -> Unit)? = null

    /** 后置注入回放状态探测，避免 DI 装配时的循环依赖。 */
    fun setPlaybackActiveProvider(provider: () -> Boolean) {
        synchronized(lock) {
            playbackActive = provider
        }
    }

    /** 后置注入悬浮控制条可用性探测。 */
    fun setOverlayAvailableProvider(provider: () -> Boolean) {
        synchronized(lock) {
            overlayAvailable = provider
        }
    }

    /** 注册安全中断回调（如自动隐藏悬浮录制条）。回调在锁外执行。 */
    fun setOnAbortedListener(listener: ((AbortReason, String) -> Unit)?) {
        onAbortedListener = listener
    }

    /** 供 [RemoteCommandRouter] 查询：录制/暂停期间禁止执行任何遥控指令。 */
    fun canDispatchRemoteCommand(): Boolean = !isRecordingOrPaused

    /** 供回放器查询：只有非录制/暂停状态才允许启动回放。 */
    fun canStartPlayback(): Boolean = !isRecordingOrPaused

    /** 实时有效录制时长（ms，严格排除暂停时段）。 */
    fun currentActiveElapsedMs(nowMs: Long = clock()): Long = synchronized(lock) {
        activeAtLocked(nowMs)
    }

    /**
     * 显式启动录制。
     *
     * @param target 用户选定目标；[CaptureScope.CROSS_APP_UNVERIFIED] 诚实拒绝。
     * @param explicitUserAction 必须为 true，防止后台或回放静默拉起录制。
     * @param overlayReady 调用方当前确认的悬浮条就绪态；与 [overlayAvailable] 同时为 true 才允许启动。
     */
    fun startRecording(
        target: MacroTarget,
        explicitUserAction: Boolean = true,
        overlayReady: Boolean = true,
        nowMs: Long = clock(),
    ): StartResult {
        synchronized(lock) {
            if (!explicitUserAction) {
                return StartResult.Refused(
                    StartRefusal.USER_CONFIRMATION_REQUIRED,
                    "只能由用户主动操作开始录制",
                )
            }
            if (playbackActive()) {
                return StartResult.Refused(
                    StartRefusal.PLAYBACK_ACTIVE,
                    "正在回放手势，请先停止回放后再录制",
                )
            }
            if (state != RecorderState.IDLE && state != RecorderState.ABORTED) {
                return StartResult.Refused(
                    StartRefusal.ALREADY_ACTIVE,
                    "当前会话尚未结束，请先停止或放弃草稿",
                )
            }
            if (target.targetId.isBlank() || target.displayName.isBlank() || target.rotation !in 0..3) {
                return StartResult.Refused(
                    StartRefusal.INVALID_TARGET,
                    "录制目标信息无效",
                )
            }
            if (target.scope != CaptureScope.IN_APP_PASS_THROUGH) {
                return StartResult.Refused(
                    StartRefusal.CROSS_APP_UNSUPPORTED,
                    "跨应用完整多指轨迹尚未通过公开 API 验证，暂不开放跨应用录制",
                )
            }
            if (!overlayReady || !overlayAvailable()) {
                return StartResult.Refused(
                    StartRefusal.OVERLAY_UNAVAILABLE,
                    "录制悬浮控制条不可用，请先启用无障碍或悬浮窗权限",
                )
            }

            clearSessionLocked()
            state = RecorderState.RECORDING
            currentTarget = target.copy(
                displayName = GestureMacroTimeline.sanitizeName(
                    target.displayName,
                    GestureMacroTimeline.MAX_TARGET_TEXT_LEN,
                ).ifEmpty { "触控目标" },
            )
            currentDraftId = makeId("draft", nowMs)
            sessionCreatedAtMs = nowMs
            activeBaselineMs = 0L
            segmentStartMs = nowMs
            lastCompletedStepEndActiveMs = 0L
            publishLocked(activeElapsedMs = 0L)
            return StartResult.Started
        }
    }

    /** 暂停录制：冻结有效计时并丢弃尚未抬起的残缺手势。 */
    fun pause(nowMs: Long = clock()): Boolean = synchronized(lock) {
        if (state != RecorderState.RECORDING) return false
        activeBaselineMs = activeAtLocked(nowMs)
        segmentStartMs = nowMs
        discardIncompleteGestureLocked()
        state = RecorderState.PAUSED
        publishLocked(activeElapsedMs = activeBaselineMs)
        true
    }

    /** 恢复录制：从新的时间段续算有效时长，暂停期间不计入。 */
    fun resume(nowMs: Long = clock()): Boolean = synchronized(lock) {
        if (state != RecorderState.PAUSED) return false
        if (playbackActive()) {
            val reason = AbortReason.PLAYBACK_CONFLICT
            abortLocked(reason, reason.label)
            notifyAborted(reason, reason.label)
            return false
        }
        if (!overlayAvailable()) {
            val reason = AbortReason.OVERLAY_UNAVAILABLE
            abortLocked(reason, reason.label)
            notifyAborted(reason, reason.label)
            return false
        }
        segmentStartMs = nowMs
        state = RecorderState.RECORDING
        publishLocked(activeElapsedMs = activeBaselineMs)
        true
    }

    /**
     * 停止录制并返回内存草稿供时间线编辑。
     * 丢弃未完成/被取消的笔画；绝不触发回放或 `dispatchGesture`。
     */
    fun stop(nowMs: Long = clock()): MacroDraft? = synchronized(lock) {
        if (state != RecorderState.RECORDING && state != RecorderState.PAUSED) return null
        val target = currentTarget ?: return null
        val finalElapsed = if (state == RecorderState.RECORDING) {
            activeAtLocked(nowMs)
        } else {
            activeBaselineMs
        }
        discardIncompleteGestureLocked()
        val draft = MacroDraft(
            draftId = currentDraftId,
            target = target,
            steps = committedSteps.toList(),
            activeElapsedMs = finalElapsed,
            discardedIncompleteCount = discardedIncompleteCount,
            createdAtMs = sessionCreatedAtMs,
            suggestedName = "",
        )
        activeBaselineMs = finalElapsed
        currentDraft = draft
        state = RecorderState.REVIEWING
        publishLocked(activeElapsedMs = finalElapsed)
        draft
    }

    /**
     * 输入一帧归一化触点事件（伴侣内测页与单元测试共用）。
     * 悬浮条自身的拖拽、暂停、停止按钮事件严禁传入此方法。
     *
     * @return true 表示该帧被记录器接受并参与状态更新。
     */
    fun feedMotionFrame(frame: MotionFrame): Boolean = synchronized(lock) {
        if (state != RecorderState.RECORDING) return false
        if (committedSteps.size >= GestureMacroTimeline.MAX_STEPS) return false
        val activeMs = activeAtLocked(frame.eventTimeMs)

        return when (frame.action) {
            MotionAction.DOWN -> handleDownLocked(frame, activeMs)
            MotionAction.POINTER_DOWN -> handlePointerDownLocked(frame, activeMs)
            MotionAction.MOVE -> handleMoveLocked(frame, activeMs)
            MotionAction.POINTER_UP -> handlePointerUpLocked(frame, activeMs)
            MotionAction.UP -> handleUpLocked(frame, activeMs)
            MotionAction.CANCEL -> handleCancelLocked(activeMs)
        }
    }

    /** 便捷重载：直接传入事件字段。 */
    fun feedMotionFrame(
        action: MotionAction,
        actionPointerId: Int,
        pointers: List<PointerSample>,
        eventTimeMs: Long = clock(),
    ): Boolean = feedMotionFrame(
        MotionFrame(
            action = action,
            actionPointerId = actionPointerId,
            pointers = pointers,
            eventTimeMs = eventTimeMs,
        ),
    )

    /**
     * 像素坐标输入入口：按计划 §6 `px / (size - 1)` 归一化，越界触点直接忽略，绝不钳制到边缘。
     * 对 [MotionAction.UP] / [MotionAction.POINTER_UP]，若抬起点越界，则使用该指最后一次合法点收尾，
     * 避免指针永久悬空。
     */
    fun feedRawPointerFrame(
        action: MotionAction,
        actionPointerId: Int,
        pointersPx: List<RawPointerSample>,
        surfaceWidthPx: Int,
        surfaceHeightPx: Int,
        eventTimeMs: Long = clock(),
    ): Boolean {
        if (surfaceWidthPx <= 1 || surfaceHeightPx <= 1) return false
        val maxX = (surfaceWidthPx - 1).toFloat()
        val maxY = (surfaceHeightPx - 1).toFloat()
        val normalized = ArrayList<PointerSample>(pointersPx.size)
        for (raw in pointersPx) {
            if (!raw.xPx.isFinite() || !raw.yPx.isFinite()) continue
            if (raw.xPx < 0f || raw.xPx > maxX || raw.yPx < 0f || raw.yPx > maxY) continue
            normalized.add(
                PointerSample(
                    pointerId = raw.pointerId,
                    nx = raw.xPx / maxX,
                    ny = raw.yPx / maxY,
                ),
            )
        }
        val isRelease = action == MotionAction.UP || action == MotionAction.POINTER_UP
        if (normalized.isEmpty() && !isRelease && action != MotionAction.CANCEL) {
            return false
        }
        return feedMotionFrame(
            MotionFrame(
                action = action,
                actionPointerId = actionPointerId,
                pointers = normalized,
                eventTimeMs = eventTimeMs,
            ),
        )
    }

    /** 在 [REVIEWING] 状态下更新草稿（供时间线编辑器调用）。 */
    fun updateDraft(transform: (MacroDraft) -> MacroDraft?): MacroDraft? = synchronized(lock) {
        if (state != RecorderState.REVIEWING) return null
        val existing = currentDraft ?: return null
        val next = transform(existing) ?: return null
        currentDraft = next
        publishLocked(activeElapsedMs = activeBaselineMs)
        next
    }

    fun deleteDraftStep(stepId: String): MacroDraft? =
        updateDraft { GestureMacroTimeline.deleteStep(it, stepId) }

    fun updateDraftWait(stepId: String, waitBeforeMs: Long): MacroDraft? =
        updateDraft { GestureMacroTimeline.updateWaitBefore(it, stepId, waitBeforeMs) }

    fun updateDraftPoint(
        stepId: String,
        strokeIndex: Int,
        pointIndex: Int,
        nx: Float,
        ny: Float,
    ): MacroDraft? = updateDraft {
        GestureMacroTimeline.updatePoint(it, stepId, strokeIndex, pointIndex, nx, ny)
    }

    fun renameDraft(name: String): MacroDraft? =
        updateDraft { GestureMacroTimeline.rename(it, name) }

    /** 把当前草稿转化为用户确认的 [GestureMacro]；不自动落盘、不自动回放。 */
    fun buildMacroFromDraft(name: String, nowMs: Long = clock()): GestureMacro? = synchronized(lock) {
        if (state != RecorderState.REVIEWING) return null
        val draft = currentDraft ?: return null
        return draft.toMacro(id = makeId("mc", nowMs), name = name, nowMs = nowMs)
    }

    /** 结束草稿审阅并清空内存缓冲，回到 [RecorderState.IDLE]。 */
    fun finishReview() {
        synchronized(lock) {
            if (state != RecorderState.REVIEWING) return
            clearSessionLocked()
            state = RecorderState.IDLE
            publishLocked(activeElapsedMs = 0L)
        }
    }

    /**
     * 安全中断：立即丢弃当前未完成笔画与草稿，进入 [RecorderState.ABORTED]，绝不静默续录。
     */
    fun abort(reason: AbortReason, detail: String? = null) {
        val msg = detail?.takeIf { it.isNotBlank() } ?: reason.label
        val shouldNotify = synchronized(lock) {
            if (state == RecorderState.IDLE || state == RecorderState.ABORTED) return@synchronized false
            abortLocked(reason, msg)
            true
        }
        if (shouldNotify) {
            notifyAborted(reason, msg)
        }
    }

    /** 确认中止提示后回到空闲态（不恢复任何旧数据）。 */
    fun resetToIdle() = synchronized(lock) {
        clearSessionLocked()
        lastAbortReason = null
        lastAbortMessage = null
        state = RecorderState.IDLE
        publishLocked(activeElapsedMs = 0L)
    }

    fun onDisconnected() {
        if (isRecordingOrPaused) abort(AbortReason.DISCONNECTED)
    }

    fun onScreenLockedOrOff() {
        if (isRecordingOrPaused) abort(AbortReason.SCREEN_LOCKED_OR_OFF)
    }

    fun onTargetChanged(newPackageName: String?) {
        val expected = synchronized(lock) {
            if (state != RecorderState.RECORDING && state != RecorderState.PAUSED) return
            currentTarget?.packageName
        }
        if (expected != null && newPackageName != expected) {
            abort(AbortReason.TARGET_SWITCHED)
        }
    }

    fun onRotationChanged(newRotation: Int) {
        val expected = synchronized(lock) {
            if (state != RecorderState.RECORDING && state != RecorderState.PAUSED) return
            currentTarget?.rotation
        }
        if (expected != null && newRotation != expected) {
            abort(AbortReason.ROTATION_CHANGED)
        }
    }

    fun onOverlayRevoked() {
        if (isRecordingOrPaused) abort(AbortReason.OVERLAY_UNAVAILABLE)
    }

    fun onPermissionRevoked() {
        if (isRecordingOrPaused) abort(AbortReason.PERMISSION_REVOKED)
    }

    fun onAbnormalExit() {
        if (isRecordingOrPaused || state == RecorderState.REVIEWING) {
            abort(AbortReason.ABNORMAL_EXIT)
        }
    }

    private fun handleDownLocked(frame: MotionFrame, activeMs: Long): Boolean {
        val sample = findPointer(frame.pointers, frame.actionPointerId) ?: frame.pointers.firstOrNull()
            ?: return false
        if (!GestureMacroTimeline.isValidNormalized(sample.nx, sample.ny)) return false
        if (activePointers.isNotEmpty() || finishedStrokes.isNotEmpty()) {
            // 出现缺失 UP 的残缺前序手势，先丢弃再开始新步骤。
            discardIncompleteGestureLocked()
        }
        gestureStartActiveMs = activeMs
        gestureWaitBeforeMs = (activeMs - lastCompletedStepEndActiveMs)
            .coerceIn(0L, GestureMacroTimeline.MAX_WAIT_MS)
        val stroke = ActiveStroke(
            pointerId = sample.pointerId,
            startOffsetMs = 0L,
            startActiveMs = activeMs,
            points = mutableListOf(TouchPoint(sample.nx, sample.ny, 0L)),
        )
        activePointers[sample.pointerId] = stroke
        publishLocked(activeElapsedMs = activeMs)
        return true
    }

    private fun handlePointerDownLocked(frame: MotionFrame, activeMs: Long): Boolean {
        if (gestureStartActiveMs < 0L || activePointers.isEmpty()) return false
        if (activePointers.size + finishedStrokes.size >= GestureMacroTimeline.MAX_STROKES_PER_STEP) {
            return false
        }
        val sample = findPointer(frame.pointers, frame.actionPointerId) ?: return false
        if (!GestureMacroTimeline.isValidNormalized(sample.nx, sample.ny)) return false
        if (activePointers.containsKey(sample.pointerId)) return false
        val startOffset = (activeMs - gestureStartActiveMs)
            .coerceIn(0L, GestureMacroTimeline.MAX_STROKE_DURATION_MS)
        activePointers[sample.pointerId] = ActiveStroke(
            pointerId = sample.pointerId,
            startOffsetMs = startOffset,
            startActiveMs = activeMs,
            points = mutableListOf(TouchPoint(sample.nx, sample.ny, 0L)),
        )
        publishLocked(activeElapsedMs = activeMs)
        return true
    }

    private fun handleMoveLocked(frame: MotionFrame, activeMs: Long): Boolean {
        if (activePointers.isEmpty()) return false
        var updated = false
        for (sample in frame.pointers) {
            val stroke = activePointers[sample.pointerId] ?: continue
            if (!GestureMacroTimeline.isValidNormalized(sample.nx, sample.ny)) continue
            // 为最终 UP 点预留 1 个槽位。
            if (stroke.points.size >= GestureMacroTimeline.MAX_POINTS_PER_STROKE - 1) continue
            val last = stroke.points.last()
            val moved = abs(sample.nx - last.nx) >= MIN_MOVE_DELTA ||
                abs(sample.ny - last.ny) >= MIN_MOVE_DELTA
            if (!moved) continue
            val tOffset = (activeMs - stroke.startActiveMs)
                .coerceIn(last.tOffsetMs, GestureMacroTimeline.MAX_STROKE_DURATION_MS)
            stroke.points.add(TouchPoint(sample.nx, sample.ny, tOffset))
            updated = true
        }
        if (updated) publishLocked(activeElapsedMs = activeMs)
        return updated
    }

    private fun handlePointerUpLocked(frame: MotionFrame, activeMs: Long): Boolean {
        val stroke = activePointers.remove(frame.actionPointerId) ?: return false
        val sample = findPointer(frame.pointers, frame.actionPointerId)
        finalizeStrokeLocked(stroke, sample, activeMs)
        publishLocked(activeElapsedMs = activeMs)
        return true
    }

    private fun handleUpLocked(frame: MotionFrame, activeMs: Long): Boolean {
        if (activePointers.isEmpty() && finishedStrokes.isEmpty()) return false
        val primaryId = if (activePointers.containsKey(frame.actionPointerId)) {
            frame.actionPointerId
        } else {
            activePointers.keys.firstOrNull()
        }
        if (primaryId != null) {
            val stroke = activePointers.remove(primaryId)
            if (stroke != null) {
                finalizeStrokeLocked(stroke, findPointer(frame.pointers, primaryId), activeMs)
            }
        }
        // 若仍有其他未收到 POINTER_UP 的悬空指针，视作残缺部分并计数丢弃。
        if (activePointers.isNotEmpty()) {
            discardedIncompleteCount += 1
            activePointers.clear()
        }
        commitGestureStepLocked(activeMs)
        publishLocked(activeElapsedMs = activeMs)
        return true
    }

    private fun handleCancelLocked(activeMs: Long): Boolean {
        if (activePointers.isEmpty() && finishedStrokes.isEmpty()) return false
        discardIncompleteGestureLocked()
        publishLocked(activeElapsedMs = activeMs)
        return true
    }

    private fun finalizeStrokeLocked(
        stroke: ActiveStroke,
        sample: PointerSample?,
        activeMs: Long,
    ) {
        val last = stroke.points.last()
        val endX: Float
        val endY: Float
        if (sample != null && GestureMacroTimeline.isValidNormalized(sample.nx, sample.ny)) {
            endX = sample.nx
            endY = sample.ny
        } else {
            endX = last.nx
            endY = last.ny
        }
        val tOffset = (activeMs - stroke.startActiveMs)
            .coerceIn(last.tOffsetMs, GestureMacroTimeline.MAX_STROKE_DURATION_MS)
        if (stroke.points.size < GestureMacroTimeline.MAX_POINTS_PER_STROKE) {
            stroke.points.add(TouchPoint(endX, endY, tOffset))
        } else {
            stroke.points[stroke.points.lastIndex] = TouchPoint(endX, endY, tOffset)
        }
        finishedStrokes.add(stroke)
    }

    private fun commitGestureStepLocked(activeMs: Long) {
        if (finishedStrokes.isEmpty()) {
            gestureStartActiveMs = -1L
            gestureWaitBeforeMs = 0L
            return
        }
        val strokes = finishedStrokes
            .map { s ->
                val pts = s.points.toList()
                val duration = MacroStroke.computeDuration(pts)
                    .coerceIn(1L, GestureMacroTimeline.MAX_STROKE_DURATION_MS)
                MacroStroke(
                    pointerId = s.pointerId,
                    startOffsetMs = s.startOffsetMs,
                    points = pts,
                    durationMs = duration,
                )
            }
            .sortedWith(compareBy<MacroStroke> { it.startOffsetMs }.thenBy { it.pointerId })
        stepCounter += 1
        committedSteps.add(
            MacroStep(
                stepId = "st-$stepCounter",
                waitBeforeMs = gestureWaitBeforeMs,
                strokes = strokes,
            ),
        )
        finishedStrokes.clear()
        gestureStartActiveMs = -1L
        gestureWaitBeforeMs = 0L
        lastCompletedStepEndActiveMs = activeMs
    }

    private fun discardIncompleteGestureLocked() {
        if (activePointers.isNotEmpty() || finishedStrokes.isNotEmpty()) {
            discardedIncompleteCount += 1
        }
        activePointers.clear()
        finishedStrokes.clear()
        gestureStartActiveMs = -1L
        gestureWaitBeforeMs = 0L
    }

    private fun abortLocked(reason: AbortReason, message: String) {
        clearSessionLocked()
        lastAbortReason = reason
        lastAbortMessage = message
        state = RecorderState.ABORTED
        publishLocked(activeElapsedMs = 0L)
    }

    private fun clearSessionLocked() {
        currentTarget = null
        currentDraftId = ""
        sessionCreatedAtMs = 0L
        activeBaselineMs = 0L
        segmentStartMs = 0L
        lastCompletedStepEndActiveMs = 0L
        discardedIncompleteCount = 0
        committedSteps.clear()
        activePointers.clear()
        finishedStrokes.clear()
        gestureStartActiveMs = -1L
        gestureWaitBeforeMs = 0L
        currentDraft = null
        stepCounter = 0
    }

    private fun activeAtLocked(nowMs: Long): Long = when (state) {
        RecorderState.RECORDING -> {
            val delta = nowMs - segmentStartMs
            activeBaselineMs + if (delta > 0L) delta else 0L
        }
        RecorderState.PAUSED, RecorderState.REVIEWING -> activeBaselineMs
        else -> 0L
    }

    private fun publishLocked(activeElapsedMs: Long) {
        val recOrPaused = state == RecorderState.RECORDING || state == RecorderState.PAUSED
        val count = if (state == RecorderState.REVIEWING) {
            currentDraft?.stepCount ?: 0
        } else {
            committedSteps.size
        }
        _isRecordingOrPausedFlow.value = recOrPaused
        _snapshot.value = RecorderSnapshot(
            state = state,
            target = currentTarget,
            activeElapsedMs = activeElapsedMs,
            stepCount = count,
            hasActivePointers = activePointers.isNotEmpty() || finishedStrokes.isNotEmpty(),
            discardedIncompleteCount = discardedIncompleteCount,
            lastAbortReason = lastAbortReason,
            lastAbortMessage = lastAbortMessage,
            draft = currentDraft,
        )
    }

    private fun notifyAborted(reason: AbortReason, message: String) {
        val listener = onAbortedListener ?: return
        runCatching { listener(reason, message) }
    }

    private fun findPointer(pointers: List<PointerSample>, pointerId: Int): PointerSample? {
        for (p in pointers) {
            if (p.pointerId == pointerId) return p
        }
        return null
    }

    private fun makeId(prefix: String, nowMs: Long): String {
        val ts = nowMs.coerceAtLeast(0L).toString(36)
        val rand = Random.nextInt(0, 0x100000).toString(36)
        return "$prefix-$ts-$rand"
    }

    companion object {
        /** 忽略极小抖动（约 0.1% 屏宽/高），保留真实拖拽轨迹并控制点数。 */
        const val MIN_MOVE_DELTA = 0.001f
    }
}
