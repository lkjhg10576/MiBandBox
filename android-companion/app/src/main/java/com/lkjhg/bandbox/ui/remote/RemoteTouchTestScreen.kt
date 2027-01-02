package com.lkjhg.bandbox.ui.remote

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lkjhg.bandbox.core.di.AppContainer
import com.lkjhg.bandbox.feature.remote.CaptureScope
import com.lkjhg.bandbox.feature.remote.GestureMacroTimeline
import com.lkjhg.bandbox.feature.remote.GestureRecorder
import com.lkjhg.bandbox.feature.remote.MacroDraft
import com.lkjhg.bandbox.feature.remote.RemoteAccessibilityService
import com.lkjhg.bandbox.feature.remote.RemoteCommandRouter
import com.lkjhg.bandbox.ui.components.BandBoxCard
import com.lkjhg.bandbox.ui.components.BandBoxDivider
import com.lkjhg.bandbox.ui.components.PageScaffold
import com.lkjhg.bandbox.ui.components.PrimaryButton
import com.lkjhg.bandbox.ui.components.SecondaryButton
import com.lkjhg.bandbox.ui.components.SectionTitle
import com.lkjhg.bandbox.ui.components.StatusChip
import com.lkjhg.bandbox.ui.theme.BandBoxTheme
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.Text
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * H1 可控内置直通测试页（`CaptureScope.IN_APP_PASS_THROUGH`）。
 *
 * 设计目的（docs/remote-controls-plan.md §4 & §7）：
 * - 提供一块可交互测试卡片（单击打开/收起详情、双击快速缩放、长按收藏标记、单指拖动、双指捏合缩放）；
 * - 原始 [MotionEvent] 直达原生交互视图，同步旁路送入 [GestureRecorder.feedRawPointerFrame]，
 *   绝不消费或拦截重放，确保录制期间额外 `dispatchGesture` 次数恒为 0；
 * - 实时对比目标视图收到的手势次数与录制器记录步数，证明 1:1 原始输入响应。
 */
@Composable
fun RemoteTouchTestScreen(
    onBack: () -> Unit,
    onOpenDraftEditor: () -> Unit = onBack,
) {
    val palette = BandBoxTheme.palette
    val context = LocalContext.current
    val recorder = AppContainer.gestureRecorder
    val overlayManager = AppContainer.recordingOverlayManager

    val snapshot by recorder.snapshot.collectAsStateWithLifecycle()
    val overlayAvailability = remember(snapshot.state) { overlayManager.availability() }

    var startDispatchCount by remember { mutableLongStateOf(RemoteAccessibilityService.dispatchGestureCount) }
    var currentDispatchCount by remember { mutableLongStateOf(RemoteAccessibilityService.dispatchGestureCount) }
    var surfaceSize by remember { mutableStateOf(0 to 0) }
    var feedbackMessage by remember { mutableStateOf<String?>(null) }
    var lastEventSummary by remember { mutableStateOf("等待触摸交互…") }
    var photoExpanded by remember { mutableStateOf(false) }
    var favoriteMarked by remember { mutableStateOf(false) }
    var liveScale by remember { mutableStateOf(1f) }
    var tapCount by remember { mutableIntStateOf(0) }
    var doubleTapCount by remember { mutableIntStateOf(0) }
    var longPressCount by remember { mutableIntStateOf(0) }
    var dragCount by remember { mutableIntStateOf(0) }
    var pinchCount by remember { mutableIntStateOf(0) }
    var rawDownCount by remember { mutableIntStateOf(0) }

    val activeElapsedMs = remember(snapshot.state, snapshot.activeElapsedMs) {
        recorder.currentActiveElapsedMs()
    }
    var tickedElapsedMs by remember { mutableStateOf(activeElapsedMs) }

    LaunchedEffect(snapshot.state) {
        while (true) {
            currentDispatchCount = RemoteAccessibilityService.dispatchGestureCount
            tickedElapsedMs = recorder.currentActiveElapsedMs()
            if (recorder.isRecordingOrPaused) {
                recorder.onRotationChanged(context.displayRotationCompat())
                if (!RemoteCommandRouter.canInject(context)) {
                    recorder.onScreenLockedOrOff()
                }
            }
            delay(200L)
        }
    }

    // 离开测试页时若仍在录制，按目标切换/异常规则安全停止悬浮条并中止未完成会话。
    DisposableEffect(Unit) {
        onDispose {
            if (recorder.isRecordingOrPaused) {
                overlayManager.hide()
                recorder.abort(
                    GestureRecorder.AbortReason.TARGET_SWITCHED,
                    "已离开内置触控测试页，已中止录制并丢弃临时轨迹",
                )
            }
        }
    }

    val dispatchDelta = (currentDispatchCount - startDispatchCount).coerceAtLeast(0)

    val startCapture: () -> Unit = {
        val avail = overlayManager.availability()
        if (!avail.available) {
            feedbackMessage = avail.reason
        } else {
            val rotation = context.displayRotationCompat()
            val (w, h) = surfaceSize
            val target = GestureMacroTimeline.builtinTestTarget(
                rotation = rotation,
                widthPx = w,
                heightPx = h,
            )
            startDispatchCount = RemoteAccessibilityService.dispatchGestureCount
            val res = recorder.startRecording(
                target = target,
                explicitUserAction = true,
                overlayReady = true,
                nowMs = SystemClock.uptimeMillis(),
            )
            when (res) {
                is GestureRecorder.StartResult.Started -> {
                    val shown = overlayManager.show { draft: MacroDraft? ->
                        if (draft != null) {
                            feedbackMessage = "已停止录制：共 ${draft.stepCount} 步（未触发回放）"
                        }
                    }
                    if (!shown) {
                        recorder.abort(GestureRecorder.AbortReason.OVERLAY_UNAVAILABLE)
                        feedbackMessage = "悬浮控制条启动失败，已拒绝录制"
                    } else {
                        feedbackMessage = "直通录制已开始（${avail.mode.label}），请直接操作下方测试卡片"
                    }
                }
                is GestureRecorder.StartResult.Refused -> {
                    feedbackMessage = res.message
                }
            }
        }
    }

    PageScaffold(
        title = "直通录制测试页",
        onBack = onBack,
        bottomBar = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                when (snapshot.state) {
                    GestureRecorder.RecorderState.RECORDING -> {
                        SecondaryButton(
                            text = "暂停",
                            onClick = {
                                recorder.pause(SystemClock.uptimeMillis())
                                overlayManager.refresh()
                            },
                            modifier = Modifier.weight(1f),
                            fillMaxWidth = false,
                        )
                        PrimaryButton(
                            text = "停止并编辑",
                            onClick = {
                                recorder.stop(SystemClock.uptimeMillis())
                                overlayManager.hide()
                                onOpenDraftEditor()
                            },
                            modifier = Modifier.weight(1f),
                            fillMaxWidth = false,
                        )
                    }
                    GestureRecorder.RecorderState.PAUSED -> {
                        SecondaryButton(
                            text = "继续录制",
                            onClick = {
                                recorder.resume(SystemClock.uptimeMillis())
                                overlayManager.refresh()
                            },
                            modifier = Modifier.weight(1f),
                            fillMaxWidth = false,
                        )
                        PrimaryButton(
                            text = "停止并编辑",
                            onClick = {
                                recorder.stop(SystemClock.uptimeMillis())
                                overlayManager.hide()
                                onOpenDraftEditor()
                            },
                            modifier = Modifier.weight(1f),
                            fillMaxWidth = false,
                        )
                    }
                    GestureRecorder.RecorderState.REVIEWING -> {
                        SecondaryButton(
                            text = "放弃草稿",
                            onClick = {
                                recorder.finishReview()
                                feedbackMessage = "已放弃临时草稿"
                            },
                            modifier = Modifier.weight(1f),
                            fillMaxWidth = false,
                        )
                        PrimaryButton(
                            text = "打开编辑器",
                            onClick = onOpenDraftEditor,
                            modifier = Modifier.weight(1f),
                            fillMaxWidth = false,
                        )
                    }
                    else -> {
                        PrimaryButton(
                            text = if (overlayAvailability.available) "开始直通录制" else "悬浮条不可用",
                            onClick = startCapture,
                            enabled = overlayAvailability.available,
                        )
                    }
                }
            }
        },
    ) {
        BandBoxCard(
            containerColor = palette.statusInfoContainer,
            borderColor = palette.statusInfoBorder,
            contentPadding = PaddingValues(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                StatusChip(
                    text = CaptureScope.IN_APP_PASS_THROUGH.label,
                    color = palette.statusConnected,
                    container = palette.statusConnectedContainer,
                    showDot = true,
                )
                StatusChip(
                    text = "额外派发 $dispatchDelta 次",
                    color = if (dispatchDelta == 0L) palette.statusConnected else palette.statusDanger,
                    container = if (dispatchDelta == 0L) {
                        palette.statusConnectedContainer
                    } else {
                        palette.statusDangerContainer
                    },
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = "本页原始触摸直接进入测试卡片（不拦截重放），同时旁路写入录制器。" +
                    "悬浮控制条可用态：${overlayAvailability.mode.label}。",
                style = BandBoxTheme.typography.caption.copy(fontWeight = FontWeight.Normal),
                color = palette.statusInfo,
            )
            if (!overlayAvailability.available) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = overlayAvailability.reason,
                    style = BandBoxTheme.typography.caption,
                    color = palette.statusWarning,
                )
            }
            if (feedbackMessage != null) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = feedbackMessage!!,
                    style = BandBoxTheme.typography.caption,
                    color = palette.brandPrimary,
                )
            }
        }

        SectionTitle("交互测试目标（单击/双击/长按/拖动/双指缩放）")
        BandBoxCard(contentPadding = PaddingValues(10.dp)) {
            AndroidView(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(320.dp),
                factory = { ctx ->
                    PassThroughPhotoTestView(ctx).apply {
                        onSurfaceMeasured = { w, h -> surfaceSize = w to h }
                        onRawFrame = { action, pointerId, samples, w, h, eventTime ->
                            if (action == GestureRecorder.MotionAction.DOWN) {
                                rawDownCount += 1
                            }
                            if (recorder.isRecordingOrPaused) {
                                recorder.feedRawPointerFrame(
                                    action = action,
                                    actionPointerId = pointerId,
                                    pointersPx = samples,
                                    surfaceWidthPx = w,
                                    surfaceHeightPx = h,
                                    eventTimeMs = eventTime,
                                )
                            }
                        }
                        onGestureFeedback = { summary, expanded, fav, scale, tap, dbl, lng, drg, pch ->
                            lastEventSummary = summary
                            photoExpanded = expanded
                            favoriteMarked = fav
                            liveScale = scale
                            tapCount = tap
                            doubleTapCount = dbl
                            longPressCount = lng
                            dragCount = drg
                            pinchCount = pch
                        }
                    }
                },
            )
        }

        SectionTitle("实时直通对账")
        BandBoxCard(contentPadding = PaddingValues(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                StatusChip(
                    text = "录制态: ${snapshot.state.name}",
                    color = if (snapshot.state == GestureRecorder.RecorderState.RECORDING) {
                        palette.statusDanger
                    } else {
                        palette.textSecondary
                    },
                    container = if (snapshot.state == GestureRecorder.RecorderState.RECORDING) {
                        palette.statusDangerContainer
                    } else {
                        palette.surfaceSubtle
                    },
                )
                StatusChip(
                    text = "有效 ${formatDurationMs(tickedElapsedMs)}",
                    color = palette.brandPrimary,
                    container = palette.brandContainer,
                )
                StatusChip(
                    text = "记录 ${snapshot.stepCount} 步",
                    color = palette.textPrimary,
                    container = palette.surfaceSubtle,
                )
            }
            Spacer(Modifier.height(8.dp))
            BandBoxDivider()
            Spacer(Modifier.height(8.dp))
            Text(
                text = "最近响应：$lastEventSummary",
                style = BandBoxTheme.typography.bodySecondary,
                color = palette.textPrimary,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "原始按下 $rawDownCount · 单击 $tapCount · 双击 $doubleTapCount · " +
                    "长按 $longPressCount · 拖动 $dragCount · 缩放 $pinchCount",
                style = BandBoxTheme.typography.caption,
                color = palette.textSecondary,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "卡片状态：${if (photoExpanded) "详情已展开" else "缩略卡"} · " +
                    "${if (favoriteMarked) "已星标" else "未星标"} · 缩放 ${String.format("%.2f×", liveScale)}",
                style = BandBoxTheme.typography.caption,
                color = palette.textSecondary,
            )
            Spacer(Modifier.height(8.dp))
            SecondaryButton(
                text = "重置测试卡片与计数",
                onClick = {
                    tapCount = 0
                    doubleTapCount = 0
                    longPressCount = 0
                    dragCount = 0
                    pinchCount = 0
                    rawDownCount = 0
                    photoExpanded = false
                    favoriteMarked = false
                    liveScale = 1f
                    lastEventSummary = "已重置，等待触摸交互…"
                },
                compact = true,
            )
        }
    }
}

/**
 * 原生交互照片卡测试视图：
 * - 使用 [GestureDetector] + [ScaleGestureDetector] + 平移逻辑响应真实手势，抬手前即可看到拖动与缩放；
 * - 同一份原始 [MotionEvent] 直接旁路抄送给 [onRawFrame]，绝不做拦截重放或 `dispatchGesture`。
 */
private class PassThroughPhotoTestView(context: Context) : View(context) {

    var onSurfaceMeasured: ((Int, Int) -> Unit)? = null
    var onRawFrame: ((
        action: GestureRecorder.MotionAction,
        actionPointerId: Int,
        samples: List<GestureRecorder.RawPointerSample>,
        widthPx: Int,
        heightPx: Int,
        eventTimeMs: Long,
    ) -> Unit)? = null
    var onGestureFeedback: ((
        summary: String,
        expanded: Boolean,
        favorite: Boolean,
        scale: Float,
        tapCount: Int,
        doubleTapCount: Int,
        longPressCount: Int,
        dragCount: Int,
        pinchCount: Int,
    ) -> Unit)? = null

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = AndroidColor.parseColor("#111827") }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.parseColor("#24FFFFFF")
        strokeWidth = 2f
    }
    private val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = AndroidColor.parseColor("#3482FF") }
    private val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = AndroidColor.parseColor("#EA6A08") }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.WHITE
        textSize = 36f
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.parseColor("#DDFFFFFF")
        textSize = 24f
        textAlign = Paint.Align.CENTER
    }
    private val rect = RectF()
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private var expanded = false
    private var favorite = false
    private var scaleFactor = 1f
    private var panX = 0f
    private var panY = 0f
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var downX = 0f
    private var downY = 0f
    private var draggedThisGesture = false
    private var pinchedThisGesture = false
    private var multiTouchActive = false

    private var tapCount = 0
    private var doubleTapCount = 0
    private var longPressCount = 0
    private var dragCount = 0
    private var pinchCount = 0
    private var lastSummary = "点按卡片试一下"

    private val gestureDetector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                expanded = !expanded
                tapCount += 1
                lastSummary = if (expanded) "单击：展开照片详情" else "单击：收起照片详情"
                emitFeedback()
                invalidate()
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                scaleFactor = if (scaleFactor > 1.3f) 1f else 2f
                doubleTapCount += 1
                lastSummary = "双击：缩放切换至 ${String.format("%.1f×", scaleFactor)}"
                emitFeedback()
                invalidate()
                return true
            }

            override fun onLongPress(e: MotionEvent) {
                favorite = !favorite
                longPressCount += 1
                lastSummary = if (favorite) "长按：已星标卡片" else "长按：取消星标"
                emitFeedback()
                invalidate()
            }
        },
    )

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val factor = detector.scaleFactor
                if (!factor.isFinite() || factor <= 0f) return false
                scaleFactor = (scaleFactor * factor).coerceIn(0.6f, 3.0f)
                pinchedThisGesture = true
                lastSummary = "双指缩放中：${String.format("%.2f×", scaleFactor)}"
                emitFeedback()
                invalidate()
                return true
            }
        },
    )

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        onSurfaceMeasured?.invoke(w, h)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        // 1) 原始帧直通旁路给 GestureRecorder（不改变事件，不调用 dispatchGesture）。
        forwardRawFrame(event)

        // 2) 防止父级 ScrollView 抢走单指拖动或双指缩放。
        if (event.actionMasked == MotionEvent.ACTION_DOWN || event.pointerCount >= 2) {
            parent?.requestDisallowInterceptTouchEvent(true)
        } else if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            parent?.requestDisallowInterceptTouchEvent(false)
        }

        // 3) 真实 UI 响应（抬手前实时移动与缩放）。
        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                lastTouchX = event.x
                lastTouchY = event.y
                draggedThisGesture = false
                pinchedThisGesture = false
                multiTouchActive = false
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                multiTouchActive = true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!multiTouchActive && !scaleDetector.isInProgress && event.pointerCount == 1) {
                    val dx = event.x - lastTouchX
                    val dy = event.y - lastTouchY
                    if (!draggedThisGesture && hypot(event.x - downX, event.y - downY) > touchSlop) {
                        draggedThisGesture = true
                    }
                    if (draggedThisGesture) {
                        panX = (panX + dx).coerceIn(-width * 0.35f, width * 0.35f)
                        panY = (panY + dy).coerceIn(-height * 0.35f, height * 0.35f)
                        lastSummary = "拖动中：(${panX.roundToInt()}, ${panY.roundToInt()})"
                        emitFeedback()
                        invalidate()
                    }
                }
                lastTouchX = event.x
                lastTouchY = event.y
            }
            MotionEvent.ACTION_UP -> {
                if (pinchedThisGesture) {
                    pinchCount += 1
                    lastSummary = "完成双指缩放：${String.format("%.2f×", scaleFactor)}"
                    emitFeedback()
                } else if (draggedThisGesture) {
                    dragCount += 1
                    lastSummary = "完成拖动：(${panX.roundToInt()}, ${panY.roundToInt()})"
                    emitFeedback()
                }
                multiTouchActive = false
            }
            MotionEvent.ACTION_CANCEL -> {
                multiTouchActive = false
            }
        }
        return true
    }

    private fun forwardRawFrame(event: MotionEvent) {
        val action = when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> GestureRecorder.MotionAction.DOWN
            MotionEvent.ACTION_POINTER_DOWN -> GestureRecorder.MotionAction.POINTER_DOWN
            MotionEvent.ACTION_MOVE -> GestureRecorder.MotionAction.MOVE
            MotionEvent.ACTION_POINTER_UP -> GestureRecorder.MotionAction.POINTER_UP
            MotionEvent.ACTION_UP -> GestureRecorder.MotionAction.UP
            MotionEvent.ACTION_CANCEL -> GestureRecorder.MotionAction.CANCEL
            else -> return
        }
        val samples = ArrayList<GestureRecorder.RawPointerSample>(event.pointerCount)
        for (i in 0 until event.pointerCount) {
            samples.add(
                GestureRecorder.RawPointerSample(
                    pointerId = event.getPointerId(i),
                    xPx = event.getX(i),
                    yPx = event.getY(i),
                ),
            )
        }
        val idx = event.actionIndex.coerceIn(0, (event.pointerCount - 1).coerceAtLeast(0))
        val actionPointerId = if (event.pointerCount > 0) event.getPointerId(idx) else 0
        onRawFrame?.invoke(action, actionPointerId, samples, width, height, event.eventTime)
    }

    private fun emitFeedback() {
        onGestureFeedback?.invoke(
            lastSummary,
            expanded,
            favorite,
            scaleFactor,
            tapCount,
            doubleTapCount,
            longPressCount,
            dragCount,
            pinchCount,
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        rect.set(0f, 0f, w, h)
        canvas.drawRoundRect(rect, 32f, 32f, bgPaint)

        // 辅助九宫格
        for (i in 1..2) {
            val gx = w * i / 3f
            val gy = h * i / 3f
            canvas.drawLine(gx, 0f, gx, h, gridPaint)
            canvas.drawLine(0f, gy, w, gy, gridPaint)
        }

        // 交互照片卡
        val baseW = if (expanded) w * 0.62f else w * 0.44f
        val baseH = if (expanded) h * 0.50f else h * 0.34f
        val cardW = baseW * scaleFactor
        val cardH = baseH * scaleFactor
        val cx = w / 2f + panX
        val cy = h / 2f + panY
        rect.set(cx - cardW / 2f, cy - cardH / 2f, cx + cardW / 2f, cy + cardH / 2f)
        cardPaint.color = AndroidColor.parseColor(if (expanded) "#00A870" else "#3482FF")
        canvas.drawRoundRect(rect, 28f, 28f, cardPaint)

        if (favorite) {
            canvas.drawCircle(rect.right - 26f, rect.top + 26f, 14f, badgePaint)
        }

        canvas.drawText(
            if (expanded) "照片详情" else "测试照片卡",
            cx,
            cy - 6f,
            textPaint,
        )
        canvas.drawText(
            String.format("%.2f× · %s", scaleFactor, if (favorite) "★" else "点/双/长/拖/捏"),
            cx,
            cy + 28f,
            subPaint,
        )
    }
}

private fun Context.displayRotationCompat(): Int {
    return try {
        val dm = getSystemService(android.hardware.display.DisplayManager::class.java)
        dm?.getDisplay(android.view.Display.DEFAULT_DISPLAY)?.rotation ?: 0
    } catch (_: Exception) {
        0
    }
}
