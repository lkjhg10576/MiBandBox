package com.lkjhg.bandbox.feature.remote

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 手机遥控手势引擎（纯 Kotlin，无 `android.*` 依赖，可 JVM 单测）。
 *
 * 1. 旧五键默认动作（真源：Phase 2.1 §3.2）：
 *    - up   (0.50W, 0.72H) -> (0.50W, 0.28H)  默认 220ms
 *    - down (0.50W, 0.28H) -> (0.50W, 0.72H)  默认 220ms
 *    - left (0.78W, 0.50H) -> (0.22W, 0.50H)  默认 200ms
 *    - right(0.22W, 0.50H) -> (0.78W, 0.50H)  默认 200ms
 *    - tap  (0.50W, 0.50H) 单点                默认 50ms
 *    重要约束：旧 `invertVertical` / `invertHorizontal` **仅**在 [plan]（原默认五键动作）中生效，
 *    绝不应用于用户显式绑定的 A2–A6 动作、自由触控坐标或 H1 组合手势回放。
 *
 * 2. 扩展手势与组合手势（A2–A6 / H1）：
 *    - A2 定点单击（[buildTap]）
 *    - A3 定点双击（[buildDoubleTap]，拆分为两个独立步骤并带间隔，可中途取消）
 *    - A4 定点长按（[buildLongPress]，原地停留 holdMs）
 *    - A5 自定滑动/拖动（[buildSwipe] / [buildDrag]，多点折线；拖动增加起点停留 holdStartMs）
 *    - A6 双指缩放（[buildPinchOut] 放大 / [buildPinchIn] 缩小，以目标点为中心的对称双轨）
 *    - H1 定时组合回放（[buildSequence]，多指多步 + 步间等待，步骤间可取消）
 *
 * 节流见 [GestureThrottler]：默认同一轴 150ms 内不重复派发。
 */
object GestureEngine {

    /** 默认 / 最小 / 最大滑动幅度（占屏幕中点到端点的比例口径）。 */
    const val DEFAULT_AMPLITUDE = 0.44f
    const val MIN_AMPLITUDE = 0.25f
    const val MAX_AMPLITUDE = 0.70f

    const val DEFAULT_VERTICAL_DURATION_MS = 220L
    const val DEFAULT_HORIZONTAL_DURATION_MS = 200L
    const val DEFAULT_TAP_DURATION_MS = 50L

    /** 用户可调滑动时长范围（ms）；中心单点时长固定，不受该范围影响。 */
    const val MIN_DURATION_MS = 120L
    const val MAX_DURATION_MS = 400L

    /** 节流窗口默认值。 */
    const val DEFAULT_THROTTLE_MS = 150L

    /** 扩展手势默认参数与边界。 */
    const val DEFAULT_DOUBLE_TAP_GAP_MS = 80L
    const val MIN_DOUBLE_TAP_GAP_MS = 40L
    const val MAX_DOUBLE_TAP_GAP_MS = 300L

    const val DEFAULT_LONG_PRESS_MS = 600L
    const val MIN_LONG_PRESS_MS = 250L
    const val MAX_LONG_PRESS_MS = 5_000L

    const val DEFAULT_SWIPE_DURATION_MS = 260L
    const val MIN_CUSTOM_SWIPE_MS = 80L
    const val MAX_CUSTOM_SWIPE_MS = 3_000L

    const val DEFAULT_DRAG_HOLD_MS = 350L
    const val MIN_DRAG_HOLD_MS = 150L
    const val MAX_DRAG_HOLD_MS = 2_000L
    const val DEFAULT_DRAG_MOVE_MS = 350L

    const val DEFAULT_PINCH_DURATION_MS = 280L
    const val MIN_PINCH_DURATION_MS = 120L
    const val MAX_PINCH_DURATION_MS = 1_500L
    const val DEFAULT_PINCH_SCALE = 1.6f
    const val MIN_PINCH_SCALE = 1.1f
    const val MAX_PINCH_SCALE = 3.0f
    const val MIN_PINCH_RADIUS_PX = 4f

    const val MAX_STROKE_POINTS = 64

    /** 对角双指缩放单位方向向量（45° 右上 / 左下），降低触发侧滑返回边缘手势的概率。 */
    private const val PINCH_DIR_X = 0.70710677f
    private const val PINCH_DIR_Y = -0.70710677f

    /** 与 `android.view.Surface.ROTATION_*` 数值一致，避免引擎依赖 android。 */
    object Rotation {
        const val ROTATION_0 = 0
        const val ROTATION_90 = 1
        const val ROTATION_180 = 2
        const val ROTATION_270 = 3
    }

    /** 五向动作。 */
    enum class GestureAction {
        UP, DOWN, LEFT, RIGHT, TAP;

        companion object {
            /** 协议 action 字符串 -> 动作；非法返回 null。 */
            fun fromWire(raw: String?): GestureAction? = when (raw) {
                RemoteProtocol.ACTIONS.UP -> UP
                RemoteProtocol.ACTIONS.DOWN -> DOWN
                RemoteProtocol.ACTIONS.LEFT -> LEFT
                RemoteProtocol.ACTIONS.RIGHT -> RIGHT
                RemoteProtocol.ACTIONS.TAP -> TAP
                else -> null
            }
        }
    }

    /** 手势所在轴，用于节流冲突判定。 */
    enum class GestureAxis { VERTICAL, HORIZONTAL, TAP }

    fun axisOf(action: GestureAction): GestureAxis = when (action) {
        GestureAction.UP, GestureAction.DOWN -> GestureAxis.VERTICAL
        GestureAction.LEFT, GestureAction.RIGHT -> GestureAxis.HORIZONTAL
        GestureAction.TAP -> GestureAxis.TAP
    }

    /** 当前显示（旋转后的）尺寸与旋转方向。 */
    data class DisplayInfo(
        val widthPx: Int,
        val heightPx: Int,
        val rotation: Int,
    )

    /** 带布局版本的显示快照，用于校验转屏 / 分辨率变化后的过期坐标。 */
    data class DisplaySnapshot(
        val display: DisplayInfo,
        val layoutVersion: Int,
    )

    /** 一次旧五键单轨手势的起止点与时长（单位：当前显示像素 / 毫秒）。 */
    data class GesturePlan(
        val startX: Float,
        val startY: Float,
        val endX: Float,
        val endY: Float,
        val durationMs: Long,
    )

    /** 轨迹采样点（像素坐标 + 相对本轨迹起点的时间偏移 ms）。 */
    data class PathPoint(
        val x: Float,
        val y: Float,
        val tOffsetMs: Long = 0L,
    )

    /** 单指轨迹（可为静止点或折线；`holdStartMs > 0` 表示拖动时先在起点停留再沿折线移动）。 */
    data class GestureStroke(
        val points: List<PathPoint>,
        val startTimeMs: Long = 0L,
        val durationMs: Long,
        val holdStartMs: Long = 0L,
    ) {
        val totalDurationMs: Long
            get() = startTimeMs + holdStartMs + durationMs
    }

    /** 一次无障碍手势派发步骤：支持同帧多指轨迹及步骤前等待。 */
    data class TimedGestureStep(
        val delayBeforeMs: Long = 0L,
        val strokes: List<GestureStroke>,
        val label: String = "",
    ) {
        val gestureDurationMs: Long
            get() = strokes.maxOfOrNull { it.totalDurationMs } ?: 0L
    }

    /** 完整手势序列（如双击两步、H1 多步组合）。步骤之间可安全取消。 */
    data class GestureSequence(
        val steps: List<TimedGestureStep>,
        val label: String = "",
    ) {
        val totalDurationMs: Long
            get() = steps.sumOf { max(0L, it.delayBeforeMs) + max(0L, it.gestureDurationMs) }
    }

    /** 归一化轨迹点（0..1），用于预设与 H1 组合手势的设备无关存储。 */
    data class NormalizedPoint(
        val nx: Float,
        val ny: Float,
        val tOffsetMs: Long = 0L,
    )

    /** 归一化单指轨迹输入（供 H1 组合手势桥接至 [buildSequence]）。 */
    data class NormalizedStrokeInput(
        val points: List<NormalizedPoint>,
        val startTimeMs: Long = 0L,
        val durationMs: Long,
        val holdStartMs: Long = 0L,
    )

    /** 归一化步骤输入（供 H1 组合手势桥接至 [buildSequence]）。 */
    data class NormalizedStepInput(
        val delayBeforeMs: Long = 0L,
        val strokes: List<NormalizedStrokeInput>,
        val label: String = "",
    )

    /** 手势参数（幅度 / 时长 / 反转 / 节流窗口）。 */
    data class GestureConfig(
        val amplitude: Float = DEFAULT_AMPLITUDE,
        val verticalDurationMs: Long = DEFAULT_VERTICAL_DURATION_MS,
        val horizontalDurationMs: Long = DEFAULT_HORIZONTAL_DURATION_MS,
        val tapDurationMs: Long = DEFAULT_TAP_DURATION_MS,
        /** 用户设定的统一滑动时长；null 或越界时退回各自动作默认时长。 */
        val durationOverrideMs: Long? = null,
        /** 仅作用于原默认五键动作，不作用于用户显式绑定的动作。 */
        val invertVertical: Boolean = false,
        /** 仅作用于原默认五键动作，不作用于用户显式绑定的动作。 */
        val invertHorizontal: Boolean = false,
        val throttleMs: Long = DEFAULT_THROTTLE_MS,
    )

    /**
     * 计算**原默认五键**手势计划。非法尺寸返回 null。
     *
     * 只有此函数应用 [GestureConfig.invertVertical] / [GestureConfig.invertHorizontal]。
     */
    fun plan(
        action: GestureAction,
        config: GestureConfig = GestureConfig(),
        display: DisplayInfo,
    ): GesturePlan? {
        if (!isValidDisplay(display)) return null

        val effective = applyInversion(action, config)
        val amplitude = config.amplitude.coerceIn(MIN_AMPLITUDE, MAX_AMPLITUDE)
        val scale = amplitude / DEFAULT_AMPLITUDE

        // 先在「自然竖屏」坐标系里算锚点，再旋转到当前显示，保证横屏只是换轴。
        val naturalWidth: Float
        val naturalHeight: Float
        when (display.rotation) {
            Rotation.ROTATION_90, Rotation.ROTATION_270 -> {
                naturalWidth = display.heightPx.toFloat()
                naturalHeight = display.widthPx.toFloat()
            }
            else -> {
                naturalWidth = display.widthPx.toFloat()
                naturalHeight = display.heightPx.toFloat()
            }
        }

        val verticalHalf = (0.72f - 0.50f) * scale
        val horizontalHalf = (0.78f - 0.50f) * scale

        val startFractionX: Float
        val startFractionY: Float
        val endFractionX: Float
        val endFractionY: Float
        val baseDurationMs: Long
        when (effective) {
            GestureAction.UP -> {
                startFractionX = 0.50f; startFractionY = 0.50f + verticalHalf
                endFractionX = 0.50f; endFractionY = 0.50f - verticalHalf
                baseDurationMs = config.verticalDurationMs
            }
            GestureAction.DOWN -> {
                startFractionX = 0.50f; startFractionY = 0.50f - verticalHalf
                endFractionX = 0.50f; endFractionY = 0.50f + verticalHalf
                baseDurationMs = config.verticalDurationMs
            }
            GestureAction.LEFT -> {
                startFractionX = 0.50f + horizontalHalf; startFractionY = 0.50f
                endFractionX = 0.50f - horizontalHalf; endFractionY = 0.50f
                baseDurationMs = config.horizontalDurationMs
            }
            GestureAction.RIGHT -> {
                startFractionX = 0.50f - horizontalHalf; startFractionY = 0.50f
                endFractionX = 0.50f + horizontalHalf; endFractionY = 0.50f
                baseDurationMs = config.horizontalDurationMs
            }
            GestureAction.TAP -> {
                startFractionX = 0.50f; startFractionY = 0.50f
                endFractionX = 0.50f; endFractionY = 0.50f
                baseDurationMs = config.tapDurationMs
            }
        }

        // 用户时长只覆盖滑动手势；中心单点固定用自身时长。
        val durationMs = if (effective == GestureAction.TAP) {
            baseDurationMs
        } else {
            config.durationOverrideMs
                ?.takeIf { it in MIN_DURATION_MS..MAX_DURATION_MS }
                ?: baseDurationMs
        }

        val start = rotateToDisplay(
            startFractionX * naturalWidth,
            startFractionY * naturalHeight,
            naturalWidth,
            naturalHeight,
            display.rotation,
        )
        val end = rotateToDisplay(
            endFractionX * naturalWidth,
            endFractionY * naturalHeight,
            naturalWidth,
            naturalHeight,
            display.rotation,
        )
        return GesturePlan(
            startX = start.first,
            startY = start.second,
            endX = end.first,
            endY = end.second,
            durationMs = durationMs,
        )
    }

    /** 将旧五键 [GesturePlan] 转为统一的 [TimedGestureStep] 供派发器执行。 */
    fun planToStep(plan: GesturePlan, label: String = "legacy"): TimedGestureStep {
        val points = if (plan.startX == plan.endX && plan.startY == plan.endY) {
            listOf(PathPoint(plan.startX, plan.startY, 0L))
        } else {
            listOf(
                PathPoint(plan.startX, plan.startY, 0L),
                PathPoint(plan.endX, plan.endY, max(1L, plan.durationMs)),
            )
        }
        return TimedGestureStep(
            delayBeforeMs = 0L,
            strokes = listOf(GestureStroke(points = points, durationMs = max(1L, plan.durationMs))),
            label = label,
        )
    }

    /** 判断像素坐标是否严格落在屏幕有效下标 `[0, w-1] × [0, h-1]` 内。 */
    fun isPointInBounds(x: Float, y: Float, display: DisplayInfo): Boolean {
        if (!isValidDisplay(display)) return false
        if (!x.isFinite() || !y.isFinite()) return false
        val maxX = (display.widthPx - 1).toFloat()
        val maxY = (display.heightPx - 1).toFloat()
        return x >= 0f && x <= maxX && y >= 0f && y <= maxY
    }

    /**
     * 归一化坐标 `(0..1, 0..1)` 转当前显示像素（`round(n * (size - 1))`）。
     * 越界或非法值一律返回 null，绝不夹逼或吸附边缘。
     */
    fun normalizedToPixel(nx: Float, ny: Float, display: DisplayInfo): Pair<Float, Float>? {
        if (!isValidDisplay(display)) return null
        if (!nx.isFinite() || !ny.isFinite()) return null
        if (nx < 0f || nx > 1f || ny < 0f || ny > 1f) return null
        val x = (nx * (display.widthPx - 1)).roundToInt().toFloat()
        val y = (ny * (display.heightPx - 1)).roundToInt().toFloat()
        return x to y
    }

    /** A2：定点单击。越界返回 null（不吸附边缘）。不受旧反转设置影响。 */
    fun buildTap(
        x: Float,
        y: Float,
        display: DisplayInfo,
        durationMs: Long = DEFAULT_TAP_DURATION_MS,
    ): GestureSequence? {
        if (!isPointInBounds(x, y, display)) return null
        val dur = durationMs.coerceIn(1L, 500L)
        return GestureSequence(
            steps = listOf(
                TimedGestureStep(
                    delayBeforeMs = 0L,
                    strokes = listOf(
                        GestureStroke(points = listOf(PathPoint(x, y, 0L)), durationMs = dur),
                    ),
                    label = "tap",
                ),
            ),
            label = "tap",
        )
    }

    /**
     * A3：定点双击。拆成两个独立单点步骤并保留显式间隔，避免延迟普通单击，也便于中途取消。
     * 不受旧反转设置影响。
     */
    fun buildDoubleTap(
        x: Float,
        y: Float,
        display: DisplayInfo,
        tapDurationMs: Long = DEFAULT_TAP_DURATION_MS,
        gapMs: Long = DEFAULT_DOUBLE_TAP_GAP_MS,
    ): GestureSequence? {
        if (!isPointInBounds(x, y, display)) return null
        val dur = tapDurationMs.coerceIn(1L, 300L)
        val gap = gapMs.coerceIn(MIN_DOUBLE_TAP_GAP_MS, MAX_DOUBLE_TAP_GAP_MS)
        val tapStroke = GestureStroke(points = listOf(PathPoint(x, y, 0L)), durationMs = dur)
        return GestureSequence(
            steps = listOf(
                TimedGestureStep(delayBeforeMs = 0L, strokes = listOf(tapStroke), label = "double_tap_1"),
                TimedGestureStep(delayBeforeMs = gap, strokes = listOf(tapStroke), label = "double_tap_2"),
            ),
            label = "double_tap",
        )
    }

    /** A4：定点长按。越界返回 null。不受旧反转设置影响。 */
    fun buildLongPress(
        x: Float,
        y: Float,
        display: DisplayInfo,
        holdMs: Long = DEFAULT_LONG_PRESS_MS,
    ): GestureSequence? {
        if (!isPointInBounds(x, y, display)) return null
        val dur = holdMs.coerceIn(MIN_LONG_PRESS_MS, MAX_LONG_PRESS_MS)
        return GestureSequence(
            steps = listOf(
                TimedGestureStep(
                    delayBeforeMs = 0L,
                    strokes = listOf(
                        GestureStroke(points = listOf(PathPoint(x, y, 0L)), durationMs = dur),
                    ),
                    label = "long_press",
                ),
            ),
            label = "long_press",
        )
    }

    /**
     * A5：自定多点滑动（折线路径）。任意点越界或点数不足 2 返回 null（不吸附边缘）。
     * 超过 [MAX_STROKE_POINTS] 时均匀抽稀并保留首尾点。不受旧反转设置影响。
     */
    fun buildSwipe(
        points: List<PathPoint>,
        display: DisplayInfo,
        durationMs: Long = DEFAULT_SWIPE_DURATION_MS,
    ): GestureSequence? {
        val valid = sanitizePath(points, display) ?: return null
        if (valid.size < 2) return null
        val dur = durationMs.coerceIn(MIN_CUSTOM_SWIPE_MS, MAX_CUSTOM_SWIPE_MS)
        return GestureSequence(
            steps = listOf(
                TimedGestureStep(
                    delayBeforeMs = 0L,
                    strokes = listOf(GestureStroke(points = valid, durationMs = dur, holdStartMs = 0L)),
                    label = "swipe",
                ),
            ),
            label = "swipe",
        )
    }

    /**
     * A5：自定拖动（起点停留 [holdMs] 后再沿折线移动 [moveDurationMs]）。
     * 任意点越界或点数不足 2 返回 null。不受旧反转设置影响。
     */
    fun buildDrag(
        points: List<PathPoint>,
        display: DisplayInfo,
        holdMs: Long = DEFAULT_DRAG_HOLD_MS,
        moveDurationMs: Long = DEFAULT_DRAG_MOVE_MS,
    ): GestureSequence? {
        val valid = sanitizePath(points, display) ?: return null
        if (valid.size < 2) return null
        val hold = holdMs.coerceIn(MIN_DRAG_HOLD_MS, MAX_DRAG_HOLD_MS)
        val move = moveDurationMs.coerceIn(MIN_CUSTOM_SWIPE_MS, MAX_CUSTOM_SWIPE_MS)
        return GestureSequence(
            steps = listOf(
                TimedGestureStep(
                    delayBeforeMs = 0L,
                    strokes = listOf(
                        GestureStroke(points = valid, durationMs = move, holdStartMs = hold),
                    ),
                    label = "drag",
                ),
            ),
            label = "drag",
        )
    }

    /** A6：双指张开（放大）。 */
    fun buildPinchOut(
        centerX: Float,
        centerY: Float,
        display: DisplayInfo,
        scale: Float = DEFAULT_PINCH_SCALE,
        durationMs: Long = DEFAULT_PINCH_DURATION_MS,
    ): GestureSequence? = buildPinch(
        centerX = centerX,
        centerY = centerY,
        zoomIn = true,
        display = display,
        scale = scale,
        durationMs = durationMs,
    )

    /** A6：双指捏合（缩小）。 */
    fun buildPinchIn(
        centerX: Float,
        centerY: Float,
        display: DisplayInfo,
        scale: Float = DEFAULT_PINCH_SCALE,
        durationMs: Long = DEFAULT_PINCH_DURATION_MS,
    ): GestureSequence? = buildPinch(
        centerX = centerX,
        centerY = centerY,
        zoomIn = false,
        display = display,
        scale = scale,
        durationMs = durationMs,
    )

    /**
     * A6：双指对称缩放。
     * - [zoomIn] = true（放大 / pinch_out）：两指从内半径向两侧外半径张开
     * - [zoomIn] = false（缩小 / pinch_in）：两指从外半径向中心内半径收拢
     * 中心点越界或无法构造屏内对称半径时返回 null。不受旧反转设置影响。
     */
    fun buildPinch(
        centerX: Float,
        centerY: Float,
        zoomIn: Boolean,
        display: DisplayInfo,
        scale: Float = DEFAULT_PINCH_SCALE,
        durationMs: Long = DEFAULT_PINCH_DURATION_MS,
    ): GestureSequence? {
        if (!isPointInBounds(centerX, centerY, display)) return null
        val maxX = (display.widthPx - 1).toFloat()
        val maxY = (display.heightPx - 1).toFloat()
        val symX = min(centerX, maxX - centerX) / abs(PINCH_DIR_X)
        val symY = min(centerY, maxY - centerY) / abs(PINCH_DIR_Y)
        val maxSymRadius = min(symX, symY)
        if (maxSymRadius < MIN_PINCH_RADIUS_PX) return null

        val clampedScale = scale.takeIf { it.isFinite() }?.coerceIn(MIN_PINCH_SCALE, MAX_PINCH_SCALE)
            ?: DEFAULT_PINCH_SCALE
        val minDim = min(display.widthPx, display.heightPx).toFloat()
        val desiredOuter = min(minDim * 0.36f, minDim * 0.14f * clampedScale)
        val outerR = min(desiredOuter, maxSymRadius)
        if (outerR < MIN_PINCH_RADIUS_PX) return null
        val innerR = max(outerR * 0.25f, min(outerR * 0.5f, 12f))
        if (innerR >= outerR) return null

        val startR = if (zoomIn) innerR else outerR
        val endR = if (zoomIn) outerR else innerR
        val dur = durationMs.coerceIn(MIN_PINCH_DURATION_MS, MAX_PINCH_DURATION_MS)

        val f1Start = PathPoint(centerX + PINCH_DIR_X * startR, centerY + PINCH_DIR_Y * startR, 0L)
        val f1End = PathPoint(centerX + PINCH_DIR_X * endR, centerY + PINCH_DIR_Y * endR, dur)
        val f2Start = PathPoint(centerX - PINCH_DIR_X * startR, centerY - PINCH_DIR_Y * startR, 0L)
        val f2End = PathPoint(centerX - PINCH_DIR_X * endR, centerY - PINCH_DIR_Y * endR, dur)

        val label = if (zoomIn) "pinch_out" else "pinch_in"
        return GestureSequence(
            steps = listOf(
                TimedGestureStep(
                    delayBeforeMs = 0L,
                    strokes = listOf(
                        GestureStroke(points = listOf(f1Start, f1End), startTimeMs = 0L, durationMs = dur),
                        GestureStroke(points = listOf(f2Start, f2End), startTimeMs = 0L, durationMs = dur),
                    ),
                    label = label,
                ),
            ),
            label = label,
        )
    }

    /**
     * H1：将归一化多步组合转换为当前显示像素下的 [GestureSequence]。
     * 任意坐标越界或空步骤返回 null；不受旧反转设置影响。
     */
    fun buildSequence(
        steps: List<NormalizedStepInput>,
        display: DisplayInfo,
        label: String = "macro",
    ): GestureSequence? {
        if (!isValidDisplay(display) || steps.isEmpty()) return null
        val builtSteps = ArrayList<TimedGestureStep>(steps.size)
        for (step in steps) {
            if (step.strokes.isEmpty()) return null
            val builtStrokes = ArrayList<GestureStroke>(step.strokes.size)
            for (stroke in step.strokes) {
                if (stroke.points.isEmpty()) return null
                val pxPoints = ArrayList<PathPoint>(stroke.points.size)
                for (pt in stroke.points) {
                    val mapped = normalizedToPixel(pt.nx, pt.ny, display) ?: return null
                    pxPoints.add(PathPoint(mapped.first, mapped.second, max(0L, pt.tOffsetMs)))
                }
                val sampled = downsample(pxPoints, MAX_STROKE_POINTS)
                val dur = max(1L, stroke.durationMs)
                val startTime = max(0L, stroke.startTimeMs)
                val hold = max(0L, stroke.holdStartMs)
                builtStrokes.add(
                    GestureStroke(
                        points = sampled,
                        startTimeMs = startTime,
                        durationMs = dur,
                        holdStartMs = hold,
                    ),
                )
            }
            builtSteps.add(
                TimedGestureStep(
                    delayBeforeMs = max(0L, step.delayBeforeMs),
                    strokes = builtStrokes,
                    label = step.label,
                ),
            )
        }
        return GestureSequence(steps = builtSteps, label = label)
    }

    /** 计算折线总像素长度（单测与拖动校验辅助）。 */
    fun pathLengthPx(points: List<PathPoint>): Float {
        if (points.size < 2) return 0f
        var sum = 0f
        for (i in 1 until points.size) {
            sum += hypot(points[i].x - points[i - 1].x, points[i].y - points[i - 1].y)
        }
        return sum
    }

    private fun isValidDisplay(display: DisplayInfo): Boolean =
        display.widthPx > 0 && display.heightPx > 0

    private fun sanitizePath(points: List<PathPoint>, display: DisplayInfo): List<PathPoint>? {
        if (!isValidDisplay(display) || points.isEmpty()) return null
        for (pt in points) {
            if (!isPointInBounds(pt.x, pt.y, display)) return null
        }
        return downsample(points, MAX_STROKE_POINTS)
    }

    private fun downsample(points: List<PathPoint>, maxPoints: Int): List<PathPoint> {
        if (points.size <= maxPoints) return points
        if (maxPoints <= 2) return listOf(points.first(), points.last())
        val out = ArrayList<PathPoint>(maxPoints)
        val lastIdx = points.size - 1
        for (i in 0 until maxPoints) {
            val idx = ((i.toLong() * lastIdx) / (maxPoints - 1)).toInt()
            out.add(points[idx])
        }
        return out
    }

    /** 上下 / 左右反转仅在原默认五键动作映射层生效。 */
    private fun applyInversion(action: GestureAction, config: GestureConfig): GestureAction {
        if (config.invertVertical) {
            when (action) {
                GestureAction.UP -> return GestureAction.DOWN
                GestureAction.DOWN -> return GestureAction.UP
                else -> Unit
            }
        }
        if (config.invertHorizontal) {
            when (action) {
                GestureAction.LEFT -> return GestureAction.RIGHT
                GestureAction.RIGHT -> return GestureAction.LEFT
                else -> Unit
            }
        }
        return action
    }

    /**
     * 自然竖屏坐标 -> 当前显示坐标。
     *
     * 约定：ROTATION_90 / ROTATION_270 为横屏，交换 x/y 轴；ROTATION_180 反向。
     */
    private fun rotateToDisplay(
        naturalX: Float,
        naturalY: Float,
        naturalWidth: Float,
        naturalHeight: Float,
        rotation: Int,
    ): Pair<Float, Float> = when (rotation) {
        Rotation.ROTATION_90 -> (naturalHeight - naturalY) to naturalX
        Rotation.ROTATION_180 -> (naturalWidth - naturalX) to (naturalHeight - naturalY)
        Rotation.ROTATION_270 -> naturalY to (naturalWidth - naturalX)
        else -> naturalX to naturalY
    }
}

/**
 * 手势节流器：同一轴在 [windowMs] 内重复到来时拒绝派发。
 *
 * 纯逻辑，时钟可注入（[clock]），便于单测。首次派发恒接受；不同轴互不阻塞。
 */
class GestureThrottler(
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private var lastAtMs: Long = Long.MIN_VALUE
    private var lastAxis: GestureEngine.GestureAxis? = null

    /** @return true 表示允许派发；false 表示落在节流窗口内、应丢弃。 */
    fun accept(
        action: GestureEngine.GestureAction,
        windowMs: Long = GestureEngine.DEFAULT_THROTTLE_MS,
        nowMs: Long = clock(),
    ): Boolean {
        val axis = GestureEngine.axisOf(action)
        val window = if (windowMs < 0L) 0L else windowMs
        if (lastAxis == axis && nowMs >= lastAtMs && nowMs - lastAtMs < window) {
            return false
        }
        lastAtMs = nowMs
        lastAxis = axis
        return true
    }

    fun reset() {
        lastAtMs = Long.MIN_VALUE
        lastAxis = null
    }
}
