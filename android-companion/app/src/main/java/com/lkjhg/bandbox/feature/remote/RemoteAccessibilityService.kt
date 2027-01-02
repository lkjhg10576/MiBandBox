package com.lkjhg.bandbox.feature.remote

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Path
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max

/**
 * 手机遥控无障碍服务。
 *
 * 权限最小化：只声明 `canPerformGestures=true` 与 `typeWindowStateChanged` 事件，
 * `canRetrieveWindowContent=false` —— 绝不读取任何窗口文本、节点或屏幕内容，
 * 只在主动执行遥控/回放时派发手势或调用系统全局动作（截屏 / 锁屏）。
 *
 * - 支持多指轨迹派发（双指缩放、H1 组合手势）与拖动（`holdStartMs > 0` 时使用 `continueStroke`）。
 * - 维护 `layoutVersion`（尺寸或旋转变更即递增）及最近一次窗口状态事件包名（不读内容）。
 * - 维护原子计数 [dispatchGestureCount]，用于验证 H1 录制/暂停/停止/预览/保存/绑定期间零手势派发。
 */
class RemoteAccessibilityService : AccessibilityService() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var displayManager: DisplayManager? = null

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY) {
                refreshDisplaySnapshot()
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        displayManager = getSystemService(DisplayManager::class.java)
        displayManager?.registerDisplayListener(displayListener, mainHandler)
        refreshDisplaySnapshot()
        availabilityListeners.forEach { runCatching { it(true) } }
    }

    override fun onUnbind(intent: Intent?): Boolean {
        detachInstance()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        detachInstance()
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        refreshDisplaySnapshot()
    }

    /**
     * 仅从 `TYPE_WINDOW_STATE_CHANGED` 读取事件包名用于目标切换安全中止。
     * 不访问 `text`、`contentDescription`、`source` 或 `rootInActiveWindow`。
     */
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString()?.takeIf { it.isNotBlank() } ?: return
        val prev = lastPackageNameRef
        if (pkg != prev) {
            lastPackageNameRef = pkg
            packageListeners.forEach { runCatching { it(pkg) } }
        }
    }

    override fun onInterrupt() = Unit

    /**
     * 派发旧五键单轨手势。
     */
    fun dispatch(plan: GestureEngine.GesturePlan, onResult: (Boolean) -> Unit): Boolean {
        return dispatchStep(GestureEngine.planToStep(plan), onResult)
    }

    /**
     * 派发一个多指/折线手势步骤。
     *
     * 若为单指拖动（`strokes.size == 1 && holdStartMs > 0 && points.size >= 2`），
     * 使用 API 26+ `StrokeDescription(..., willContinue = true)` + `continueStroke(...)`
     * 在原地按住 [GestureEngine.GestureStroke.holdStartMs] ms 后无缝续接移动轨迹。
     *
     * @param cancelToken 可选取消标记；置 true 后不再续接拖动后半段。
     */
    fun dispatchStep(
        step: GestureEngine.TimedGestureStep,
        onResult: (Boolean) -> Unit,
        cancelToken: AtomicBoolean? = null,
    ): Boolean {
        if (step.strokes.isEmpty()) return false
        if (cancelToken?.get() == true) {
            onResult(false)
            return false
        }

        // 单指拖动路径：原地长按 (willContinue=true) -> continueStroke 移动。
        if (step.strokes.size == 1) {
            val single = step.strokes[0]
            if (single.holdStartMs > 0L && single.points.size >= 2) {
                return dispatchDragWithHold(single, onResult, cancelToken)
            }
        }

        val builder = GestureDescription.Builder()
        var added = 0
        for (stroke in step.strokes) {
            if (stroke.points.isEmpty()) continue
            val path = buildPath(stroke.points)
            val startTime = max(0L, stroke.startTimeMs)
            val duration = max(1L, stroke.holdStartMs + stroke.durationMs)
            builder.addStroke(GestureDescription.StrokeDescription(path, startTime, duration))
            added++
        }
        if (added == 0) return false
        return invokeDispatchGesture(
            description = builder.build(),
            onCompleted = { onResult(true) },
            onCancelled = { onResult(false) },
        )
    }

    private fun dispatchDragWithHold(
        stroke: GestureEngine.GestureStroke,
        onResult: (Boolean) -> Unit,
        cancelToken: AtomicBoolean?,
    ): Boolean {
        val first = stroke.points.first()
        val holdPath = Path().apply { moveTo(first.x, first.y) }
        val holdStroke = GestureDescription.StrokeDescription(
            holdPath,
            max(0L, stroke.startTimeMs),
            max(1L, stroke.holdStartMs),
            true,
        )
        val holdDesc = GestureDescription.Builder().addStroke(holdStroke).build()
        return invokeDispatchGesture(
            description = holdDesc,
            onCompleted = {
                if (cancelToken?.get() == true) {
                    onResult(false)
                    return@invokeDispatchGesture
                }
                val movePath = buildPath(stroke.points)
                val continued = try {
                    holdStroke.continueStroke(movePath, 0L, max(1L, stroke.durationMs), false)
                } catch (_: Exception) {
                    null
                }
                if (continued == null) {
                    onResult(false)
                    return@invokeDispatchGesture
                }
                val moveDesc = GestureDescription.Builder().addStroke(continued).build()
                val queuedMove = invokeDispatchGesture(
                    description = moveDesc,
                    onCompleted = { onResult(true) },
                    onCancelled = { onResult(false) },
                )
                if (!queuedMove) {
                    onResult(false)
                }
            },
            onCancelled = { onResult(false) },
        )
    }

    private fun invokeDispatchGesture(
        description: GestureDescription,
        onCompleted: () -> Unit,
        onCancelled: () -> Unit,
    ): Boolean {
        dispatchCounter.incrementAndGet()
        return try {
            dispatchGesture(
                description,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        onCompleted()
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        onCancelled()
                    }
                },
                mainHandler,
            )
        } catch (_: Exception) {
            false
        }
    }

    /** 执行系统全局动作（如截屏 / 锁屏），仅转发系统 API，不读取内容。 */
    fun performGlobalActionCompat(action: Int): Boolean {
        return try {
            performGlobalAction(action)
        } catch (_: Exception) {
            false
        }
    }

    /** 当前显示尺寸与旋转方向（与 `dispatchGesture` 真实屏幕坐标系对齐）。 */
    fun displayInfo(): GestureEngine.DisplayInfo = refreshDisplaySnapshot().display

    /** 当前带布局版本的显示快照。 */
    fun displaySnapshot(): GestureEngine.DisplaySnapshot = refreshDisplaySnapshot()

    @Suppress("DEPRECATION")
    private fun refreshDisplaySnapshot(): GestureEngine.DisplaySnapshot {
        val rotation = try {
            val dm = displayManager ?: getSystemService(DisplayManager::class.java)
            dm?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: GestureEngine.Rotation.ROTATION_0
        } catch (_: Exception) {
            GestureEngine.Rotation.ROTATION_0
        }

        var widthPx = 0
        var heightPx = 0
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                val bounds = getSystemService(WindowManager::class.java)?.currentWindowMetrics?.bounds
                if (bounds != null && bounds.width() > 0 && bounds.height() > 0) {
                    widthPx = bounds.width()
                    heightPx = bounds.height()
                }
            } catch (_: Exception) {
                // 回退到 DisplayMetrics
            }
        }
        if (widthPx <= 0 || heightPx <= 0) {
            try {
                val dm = displayManager ?: getSystemService(DisplayManager::class.java)
                val real = DisplayMetrics()
                dm?.getDisplay(Display.DEFAULT_DISPLAY)?.getRealMetrics(real)
                if (real.widthPixels > 0 && real.heightPixels > 0) {
                    widthPx = real.widthPixels
                    heightPx = real.heightPixels
                }
            } catch (_: Exception) {
                // 回退到 resources.displayMetrics
            }
        }
        if (widthPx <= 0 || heightPx <= 0) {
            val metrics = resources.displayMetrics
            widthPx = metrics.widthPixels
            heightPx = metrics.heightPixels
        }

        val info = GestureEngine.DisplayInfo(widthPx, heightPx, rotation)
        val changed: Boolean
        val version: Int
        synchronized(layoutLock) {
            if (cachedDisplay != info) {
                cachedDisplay = info
                version = layoutVersionCounter.incrementAndGet()
                changed = true
            } else {
                version = layoutVersionCounter.get()
                changed = false
            }
        }
        val snapshot = GestureEngine.DisplaySnapshot(info, version)
        if (changed) {
            layoutListeners.forEach { runCatching { it(snapshot) } }
        }
        return snapshot
    }

    private fun buildPath(points: List<GestureEngine.PathPoint>): Path {
        return Path().apply {
            val first = points.first()
            moveTo(first.x, first.y)
            var prevX = first.x
            var prevY = first.y
            for (i in 1 until points.size) {
                val pt = points[i]
                // 跳过相邻重合点，避免部分 ROM 将零长度线段判为非法路径。
                if (pt.x != prevX || pt.y != prevY) {
                    lineTo(pt.x, pt.y)
                    prevX = pt.x
                    prevY = pt.y
                }
            }
        }
    }

    private fun detachInstance() {
        displayManager?.unregisterDisplayListener(displayListener)
        displayManager = null
        if (instance === this) {
            instance = null
            availabilityListeners.forEach { runCatching { it(false) } }
        }
    }

    companion object {
        @Volatile
        private var instance: RemoteAccessibilityService? = null

        private val dispatchCounter = AtomicLong(0L)
        private val layoutVersionCounter = AtomicInteger(1)
        private val layoutLock = Any()

        @Volatile
        private var cachedDisplay: GestureEngine.DisplayInfo? = null

        @Volatile
        private var lastPackageNameRef: String? = null

        private val layoutListeners = CopyOnWriteArraySet<(GestureEngine.DisplaySnapshot) -> Unit>()
        private val packageListeners = CopyOnWriteArraySet<(String) -> Unit>()
        private val availabilityListeners = CopyOnWriteArraySet<(Boolean) -> Unit>()

        /** 服务是否已开启（已连接）。 */
        fun isRunning(): Boolean = instance != null

        fun current(): RemoteAccessibilityService? = instance

        /** 全局累计调用系统 `dispatchGesture` 的次数（用于 H1 零派发断言）。 */
        val dispatchGestureCount: Long
            get() = dispatchCounter.get()

        /** 当前布局版本号（尺寸或方向变化即递增）。 */
        val layoutVersion: Int
            get() = layoutVersionCounter.get()

        /** 最近一次 `TYPE_WINDOW_STATE_CHANGED` 报告的前台包名；未知时为 null。 */
        val lastPackageName: String?
            get() = lastPackageNameRef

        fun addLayoutListener(listener: (GestureEngine.DisplaySnapshot) -> Unit) {
            layoutListeners.add(listener)
        }

        fun removeLayoutListener(listener: (GestureEngine.DisplaySnapshot) -> Unit) {
            layoutListeners.remove(listener)
        }

        fun addPackageListener(listener: (String) -> Unit) {
            packageListeners.add(listener)
        }

        fun removePackageListener(listener: (String) -> Unit) {
            packageListeners.remove(listener)
        }

        fun addAvailabilityListener(listener: (Boolean) -> Unit) {
            availabilityListeners.add(listener)
        }

        fun removeAvailabilityListener(listener: (Boolean) -> Unit) {
            availabilityListeners.remove(listener)
        }
    }
}
