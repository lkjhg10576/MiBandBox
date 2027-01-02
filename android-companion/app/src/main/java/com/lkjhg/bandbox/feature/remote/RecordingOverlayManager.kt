package com.lkjhg.bandbox.feature.remote

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.lkjhg.bandbox.core.service.KeepAlivePermissions
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * H1 专用、可见、可拖动、可停止的录制悬浮控制条。
 *
 * 与 [com.lkjhg.bandbox.core.service.CompanionKeepAliveService] 的 1×1 不可触摸保活窗完全独立：
 * - 优先使用无障碍覆盖窗（`TYPE_ACCESSIBILITY_OVERLAY`），否则使用用户已授权的普通悬浮窗
 *   （`TYPE_APPLICATION_OVERLAY`）；两者均不可用时明确返回 [OverlayMode.UNAVAILABLE] 并拒绝启动录制。
 * - 窗口尺寸严格为 `WRAP_CONTENT × WRAP_CONTENT`，不加 `FLAG_WATCH_OUTSIDE_TOUCH`，不拦截窗口外触摸。
 * - 拖拽、暂停/继续、停止事件仅由控制条自身消费，绝不传入 [GestureRecorder.feedMotionFrame]。
 */
class RecordingOverlayManager(
    context: Context,
    private val recorder: GestureRecorder,
    private val accessibilityServiceProvider: () -> AccessibilityService? = {
        RemoteAccessibilityService.current()
    },
    private val canDrawOverlaysProvider: (Context) -> Boolean = { ctx ->
        KeepAlivePermissions.canDrawOverlays(ctx)
    },
) {
    enum class OverlayMode(val label: String) {
        ACCESSIBILITY_OVERLAY("无障碍覆盖窗"),
        APPLICATION_OVERLAY("应用悬浮窗"),
        UNAVAILABLE("不可用"),
    }

    data class OverlayAvailability(
        val mode: OverlayMode,
        val available: Boolean,
        val reason: String,
    )

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())

    private var activeWindowManager: WindowManager? = null
    private var overlayView: View? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var currentMode: OverlayMode = OverlayMode.UNAVAILABLE

    private var dotView: View? = null
    private var statusView: TextView? = null
    private var metaView: TextView? = null
    private var pauseButton: TextView? = null
    private var onStoppedCallback: ((MacroDraft?) -> Unit)? = null

    private val tickRunnable = object : Runnable {
        override fun run() {
            if (overlayView == null) return
            val snap = recorder.snapshot.value
            if (!snap.isRecordingOrPaused) {
                hideInternal()
                return
            }
            if (!isCurrentOverlayStillPermitted()) {
                hideInternal()
                recorder.onOverlayRevoked()
                return
            }
            renderSnapshot(snap)
            mainHandler.postDelayed(this, TICK_INTERVAL_MS)
        }
    }

    /** 检查当前可用的悬浮控制条模式，诚实上报缺权状态。 */
    fun availability(): OverlayAvailability {
        val a11yService = accessibilityServiceProvider()
        if (a11yService != null) {
            return OverlayAvailability(
                mode = OverlayMode.ACCESSIBILITY_OVERLAY,
                available = true,
                reason = "将使用无障碍覆盖窗显示录制控制条（仅响应控制条自身点击）",
            )
        }
        if (canDrawOverlaysProvider(appContext)) {
            return OverlayAvailability(
                mode = OverlayMode.APPLICATION_OVERLAY,
                available = true,
                reason = "将使用系统悬浮窗显示录制控制条（仅响应控制条自身点击）",
            )
        }
        return OverlayAvailability(
            mode = OverlayMode.UNAVAILABLE,
            available = false,
            reason = "未启用无障碍服务且未授予「显示在其他应用上层」权限，无法显示录制控制条",
        )
    }

    /** 快捷判断录制控制条当前是否可用。 */
    fun isAvailable(): Boolean = availability().available

    /** 当前是否正在显示录制控制条。 */
    fun isShowing(): Boolean = overlayView != null

    /** 当前挂载的覆盖窗模式。 */
    fun activeOverlayMode(): OverlayMode = currentMode

    /**
     * 显示录制悬浮条。若无障碍覆盖窗和普通悬浮窗均不可用则返回 false（调用方应拒绝启动录制）。
     */
    fun show(onStopped: ((MacroDraft?) -> Unit)? = null): Boolean {
        if (!isAvailable()) return false
        onStoppedCallback = onStopped
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return showInternal()
        }
        var shown = false
        val latch = CountDownLatch(1)
        mainHandler.post {
            shown = showInternal()
            latch.countDown()
        }
        runCatching { latch.await(SHOW_TIMEOUT_MS, TimeUnit.MILLISECONDS) }
        return shown
    }

    /** 隐藏并移除悬浮条（幂等，可在任意线程调用）。 */
    fun hide() {
        onStoppedCallback = null
        if (Looper.myLooper() == Looper.getMainLooper()) {
            hideInternal()
        } else {
            mainHandler.post { hideInternal() }
        }
    }

    /** 主动刷新一次 UI（例如外部直接调用 pause/resume 后）。 */
    fun refresh() {
        mainHandler.post {
            if (overlayView != null) {
                renderSnapshot(recorder.snapshot.value)
            }
        }
    }

    private fun showInternal(): Boolean {
        if (overlayView != null) {
            renderSnapshot(recorder.snapshot.value)
            return true
        }
        val a11yService = accessibilityServiceProvider()
        if (a11yService != null && tryAttach(
                hostContext = a11yService,
                windowManager = a11yService.getSystemService(Context.WINDOW_SERVICE) as? WindowManager,
                windowType = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                mode = OverlayMode.ACCESSIBILITY_OVERLAY,
            )
        ) {
            return true
        }
        if (canDrawOverlaysProvider(appContext)) {
            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            }
            if (tryAttach(
                    hostContext = appContext,
                    windowManager = appContext.getSystemService(Context.WINDOW_SERVICE) as? WindowManager,
                    windowType = type,
                    mode = OverlayMode.APPLICATION_OVERLAY,
                )
            ) {
                return true
            }
        }
        return false
    }

    private fun tryAttach(
        hostContext: Context,
        windowManager: WindowManager?,
        windowType: Int,
        mode: OverlayMode,
    ): Boolean {
        windowManager ?: return false
        return try {
            val bar = buildBarView(hostContext)
            val dm = hostContext.resources.displayMetrics
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                windowType,
                // 不含 FLAG_NOT_TOUCHABLE（可点可拖），也不含 FLAG_WATCH_OUTSIDE_TOUCH（不碰窗外触摸）。
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = dp(hostContext, 16)
                y = (dm.heightPixels * 0.14f).toInt().coerceAtLeast(dp(hostContext, 64))
            }
            attachDragHandler(bar, params, windowManager, hostContext)
            windowManager.addView(bar, params)
            activeWindowManager = windowManager
            overlayView = bar
            layoutParams = params
            currentMode = mode
            renderSnapshot(recorder.snapshot.value)
            mainHandler.removeCallbacks(tickRunnable)
            mainHandler.postDelayed(tickRunnable, TICK_INTERVAL_MS)
            true
        } catch (_: Exception) {
            hideInternal()
            false
        }
    }

    private fun hideInternal() {
        mainHandler.removeCallbacks(tickRunnable)
        val view = overlayView
        val wm = activeWindowManager
        overlayView = null
        activeWindowManager = null
        layoutParams = null
        currentMode = OverlayMode.UNAVAILABLE
        dotView = null
        statusView = null
        metaView = null
        pauseButton = null
        if (view != null && wm != null) {
            runCatching { wm.removeView(view) }
        }
    }

    private fun isCurrentOverlayStillPermitted(): Boolean = when (currentMode) {
        OverlayMode.ACCESSIBILITY_OVERLAY -> accessibilityServiceProvider() != null
        OverlayMode.APPLICATION_OVERLAY -> canDrawOverlaysProvider(appContext)
        OverlayMode.UNAVAILABLE -> false
    }

    private fun buildBarView(ctx: Context): View {
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(ctx, 12), dp(ctx, 8), dp(ctx, 10), dp(ctx, 8))
            elevation = dp(ctx, 8).toFloat()
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(ctx, 24).toFloat()
                setColor(COLOR_BAR_BG)
                setStroke(dp(ctx, 1), COLOR_BAR_BORDER)
            }
            contentDescription = "组合手势录制控制条"
        }

        val dot = View(ctx).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(COLOR_REC_DOT)
            }
        }
        dotView = dot
        root.addView(
            dot,
            LinearLayout.LayoutParams(dp(ctx, 10), dp(ctx, 10)).apply {
                marginEnd = dp(ctx, 8)
            },
        )

        val textCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val statusTv = TextView(ctx).apply {
            text = "录制中"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            includeFontPadding = false
        }
        statusView = statusTv
        val metaTv = TextView(ctx).apply {
            text = "00:00 · 0 步"
            setTextColor(COLOR_META_TEXT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            includeFontPadding = false
        }
        metaView = metaTv
        textCol.addView(statusTv)
        textCol.addView(metaTv)
        root.addView(
            textCol,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                marginEnd = dp(ctx, 12)
            },
        )

        val pauseBtn = makePillButton(ctx, "暂停", COLOR_PAUSE_BG, Color.WHITE).apply {
            setOnClickListener {
                // 暂停/继续仅作用在录制器状态机，绝不向 feedMotionFrame 注入触摸。
                val state = recorder.snapshot.value.state
                if (state == GestureRecorder.RecorderState.RECORDING) {
                    recorder.pause()
                } else if (state == GestureRecorder.RecorderState.PAUSED) {
                    recorder.resume()
                }
                val updated = recorder.snapshot.value
                if (!updated.isRecordingOrPaused) {
                    hideInternal()
                } else {
                    renderSnapshot(updated)
                }
            }
        }
        pauseButton = pauseBtn
        root.addView(
            pauseBtn,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                marginEnd = dp(ctx, 6)
            },
        )

        val stopBtn = makePillButton(ctx, "停止", COLOR_STOP_BG, Color.WHITE).apply {
            setOnClickListener {
                // 停止只结束采集并返回草稿，绝不触发回放或 dispatchGesture。
                val cb = onStoppedCallback
                val draft = recorder.stop()
                onStoppedCallback = null
                hideInternal()
                cb?.invoke(draft)
            }
        }
        root.addView(stopBtn)
        return root
    }

    private fun makePillButton(
        ctx: Context,
        label: String,
        bgColor: Int,
        textColor: Int,
    ): TextView = TextView(ctx).apply {
        text = label
        setTextColor(textColor)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        isClickable = true
        isFocusable = false
        setPadding(dp(ctx, 12), dp(ctx, 6), dp(ctx, 12), dp(ctx, 6))
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(ctx, 16).toFloat()
            setColor(bgColor)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachDragHandler(
        bar: View,
        params: WindowManager.LayoutParams,
        wm: WindowManager,
        ctx: Context,
    ) {
        val touchSlop = ViewConfiguration.get(ctx).scaledTouchSlop
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var dragging = false

        bar.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = params.x
                    startY = params.y
                    dragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downRawX).toInt()
                    val dy = (event.rawY - downRawY).toInt()
                    if (!dragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        dragging = true
                    }
                    if (dragging) {
                        val dm = ctx.resources.displayMetrics
                        params.x = (startX + dx).coerceIn(0, (dm.widthPixels - bar.width).coerceAtLeast(0))
                        params.y = (startY + dy).coerceIn(0, (dm.heightPixels - bar.height).coerceAtLeast(0))
                        runCatching { wm.updateViewLayout(bar, params) }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    dragging = false
                    true
                }
                else -> false
            }
        }
    }

    private fun renderSnapshot(snapshot: GestureRecorder.RecorderSnapshot) {
        val paused = snapshot.state == GestureRecorder.RecorderState.PAUSED
        val elapsedMs = recorder.currentActiveElapsedMs()
        statusView?.text = if (paused) "已暂停" else "录制中"
        metaView?.text = "${formatElapsed(elapsedMs)} · ${snapshot.stepCount} 步"
        pauseButton?.text = if (paused) "继续" else "暂停"
        (dotView?.background as? GradientDrawable)?.setColor(
            if (paused) COLOR_PAUSED_DOT else COLOR_REC_DOT,
        )
    }

    private fun formatElapsed(ms: Long): String {
        val totalSec = (ms.coerceAtLeast(0L) / 1000L)
        val min = totalSec / 60L
        val sec = totalSec % 60L
        return String.format(Locale.US, "%02d:%02d", min, sec)
    }

    private fun dp(ctx: Context, value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            ctx.resources.displayMetrics,
        ).toInt()

    private companion object {
        const val TICK_INTERVAL_MS = 200L
        const val SHOW_TIMEOUT_MS = 1_500L

        const val COLOR_BAR_BG = 0xEE1C1C1E.toInt()
        const val COLOR_BAR_BORDER = 0x44FFFFFF
        const val COLOR_META_TEXT = 0xCCFFFFFF.toInt()
        const val COLOR_REC_DOT = 0xFFFF453A.toInt()
        const val COLOR_PAUSED_DOT = 0xFFFF9F0A.toInt()
        const val COLOR_PAUSE_BG = 0xFF3A3A3C.toInt()
        const val COLOR_STOP_BG = 0xFFFF453A.toInt()
    }
}
