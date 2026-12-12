package com.lkjhg.bandbox.feature.remote

/**
 * 五键翻页器手势引擎（纯 Kotlin，无 `android.*` 依赖，可 JVM 单测）。
 *
 * 真源：Phase 2.1 §3.2。坐标按屏幕宽高比例计算，返回起止点与时长：
 * - up   (0.50W, 0.72H) -> (0.50W, 0.28H)  默认 220ms
 * - down (0.50W, 0.28H) -> (0.50W, 0.72H)  默认 220ms
 * - left (0.78W, 0.50H) -> (0.22W, 0.50H)  默认 200ms
 * - right(0.22W, 0.50H) -> (0.78W, 0.50H)  默认 200ms
 * - tap  (0.50W, 0.50H) 单点                默认 50ms
 *
 * 「幅度」= 以屏幕中点为基准的滑动距离缩放：默认 44% 精确复现上面的锚点；
 * 25%..70% 线性缩放（垂直用屏幕高、水平用屏幕宽）。横竖屏只交换坐标轴，
 * 不改变幅度语义；上下 / 左右反转分别在动作映射层生效。
 *
 * 节流见 [GestureThrottler]：默认同一轴 150ms 内不重复派发，避免前一个手势
 * 未结束就被后一个取消。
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

    /** 一次手势的起止点与时长（单位：当前显示像素 / 毫秒）。 */
    data class GesturePlan(
        val startX: Float,
        val startY: Float,
        val endX: Float,
        val endY: Float,
        val durationMs: Long,
    )

    /** 手势参数（幅度 / 时长 / 反转 / 节流窗口）。 */
    data class GestureConfig(
        val amplitude: Float = DEFAULT_AMPLITUDE,
        val verticalDurationMs: Long = DEFAULT_VERTICAL_DURATION_MS,
        val horizontalDurationMs: Long = DEFAULT_HORIZONTAL_DURATION_MS,
        val tapDurationMs: Long = DEFAULT_TAP_DURATION_MS,
        /** 用户设定的统一滑动时长；null 或越界时退回各自动作默认时长。 */
        val durationOverrideMs: Long? = null,
        val invertVertical: Boolean = false,
        val invertHorizontal: Boolean = false,
        val throttleMs: Long = DEFAULT_THROTTLE_MS,
    )

    /**
     * 计算手势计划。非法尺寸返回 null。
     *
     * 纯函数：入参（动作 / 参数 / 显示）确定则出参确定，无副作用。
     */
    fun plan(
        action: GestureAction,
        config: GestureConfig = GestureConfig(),
        display: DisplayInfo,
    ): GesturePlan? {
        if (display.widthPx <= 0 || display.heightPx <= 0) return null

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

    /** 上下 / 左右反转在动作映射层生效。 */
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
}
