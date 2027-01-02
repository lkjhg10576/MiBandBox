package com.lkjhg.bandbox.feature.remote

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * H1 组合手势数据模型与纯时间线编辑工具（无 `android.*` 依赖，可 JVM 单测）。
 *
 * 诚实与安全约束（见 docs/remote-controls-plan.md §4）：
 * - 明确区分录制能力边界：[CaptureScope.IN_APP_PASS_THROUGH] 已验证；
 *   [CaptureScope.CROSS_APP_UNVERIFIED] 尚未通过公开 API 验证，禁止伪装成通用跨应用捕获；
 * - 严禁保存键盘文字、密码、验证码、截图或窗口文本；仅保存归一化触点参数与短名称；
 * - [MacroDraft] 仅驻留内存，异常退出直接丢弃，绝不静默续录。
 */
enum class CaptureScope(
    val isVerified: Boolean,
    val label: String,
    val description: String,
    val limitations: List<String>,
) {
    /** 已验证：伴侣自身标定/测试页及明确配合的应用内表面直接向目标派发原始多指 MotionEvent，零额外 dispatchGesture。 */
    IN_APP_PASS_THROUGH(
        isVerified = true,
        label = "应用内直通录制（已验证）",
        description = "在 BandBox 内置触控测试页或配合表面内录制：原始多指触摸直达目标界面，伴侣同步记录轨迹，录制期间额外派发手势次数为 0。",
        limitations = listOf(
            "仅覆盖伴侣自身测试页或明确配合的应用内表面",
            "不含系统返回、硬件按键、应用切换与文本输入",
            "仅在用户主动开始录制时采集，录制与回放互斥",
        ),
    ),

    /** 诚实标注：Android 公开 API 尚无已验证的通用跨应用无感多指捕获方案。 */
    CROSS_APP_UNVERIFIED(
        isVerified = false,
        label = "跨应用录制（未验证，暂不开放）",
        description = "当前 Android 公开接口尚无已验证的通用方案，能在任意第三方应用保持正常触摸响应的同时获取完整多指轨迹。",
        limitations = listOf(
            "FLAG_WATCH_OUTSIDE_TOUCH 不提供完整的按下、移动与抬起轨迹",
            "AccessibilityService.onMotionEvent 会干扰正常输入分发",
            "TouchInteractionController 在交还手势后不再持续收到后续轨迹",
            "MediaProjection 只提供画面帧，不提供触摸坐标",
            "禁止用全屏拦截后重放替代原始输入，也不开启 canRetrieveWindowContent",
        ),
    ),
}

/** 录制目标描述（仅保留本地展示与校验所需元数据，不含窗口文本或截图）。 */
data class MacroTarget(
    val targetId: String,
    val displayName: String,
    /** 应用内目标或无包名目标为 null；非空包名仅存本机私有目录，绝不下发手环。 */
    val packageName: String? = null,
    val rotation: Int = GestureEngine.Rotation.ROTATION_0,
    val widthPx: Int = 0,
    val heightPx: Int = 0,
    val scope: CaptureScope = CaptureScope.IN_APP_PASS_THROUGH,
)

/** 归一化触点：坐标相对目标区域 [0f..1f]，[tOffsetMs] 为相对所在笔画起点的毫秒偏移。 */
data class TouchPoint(
    val nx: Float,
    val ny: Float,
    val tOffsetMs: Long,
) {
    /** 按计划 §6 公式换算到手机像素：`round(n * (size - 1))`；非法尺寸返回 null。 */
    fun toPixel(widthPx: Int, heightPx: Int): Pair<Int, Int>? {
        if (widthPx <= 0 || heightPx <= 0) return null
        if (!GestureMacroTimeline.isValidNormalized(nx, ny)) return null
        val x = (nx * (widthPx - 1).toFloat()).roundToInt()
        val y = (ny * (heightPx - 1).toFloat()).roundToInt()
        return x to y
    }
}

/** 笔画形态分类（仅用于时间线摘要展示）。 */
enum class MacroStrokeKind(val label: String) {
    TAP("单击"),
    LONG_PRESS("长按"),
    SWIPE_OR_DRAG("滑动/拖动"),
}

/** 单指连续笔画（从 DOWN/POINTER_DOWN 到 POINTER_UP/UP）。 */
data class MacroStroke(
    val pointerId: Int,
    /** 相对所属 [MacroStep] 起点的延迟（ms），支持错峰多指按下。 */
    val startOffsetMs: Long = 0L,
    val points: List<TouchPoint>,
    /** 笔画持续时长（ms，至少 1ms）。 */
    val durationMs: Long = computeDuration(points),
) {
    val kind: MacroStrokeKind
        get() {
            val disp = maxDisplacement()
            return when {
                disp >= GestureMacroTimeline.SWIPE_THRESHOLD_NORM -> MacroStrokeKind.SWIPE_OR_DRAG
                durationMs >= GestureMacroTimeline.LONG_PRESS_THRESHOLD_MS -> MacroStrokeKind.LONG_PRESS
                else -> MacroStrokeKind.TAP
            }
        }

    fun maxDisplacement(): Float {
        val first = points.firstOrNull() ?: return 0f
        var maxDist = 0f
        for (i in 1 until points.size) {
            val p = points[i]
            val d = hypot(p.nx - first.nx, p.ny - first.ny)
            if (d > maxDist) maxDist = d
        }
        return maxDist
    }

    companion object {
        fun computeDuration(points: List<TouchPoint>): Long {
            if (points.size < 2) return 1L
            val delta = points.last().tOffsetMs - points.first().tOffsetMs
            return if (delta > 0L) delta else 1L
        }
    }
}

/** 一个动作步骤：可为单指笔画，或同步多指笔画组（如双指捏合/放大）。 */
data class MacroStep(
    val stepId: String,
    /** 距上一步结束（或录制开始）的有效等待时长（ms，已排除暂停时长）。 */
    val waitBeforeMs: Long,
    val strokes: List<MacroStroke>,
    /** 可选短标签，仅用于编辑页标注，严禁填入键盘或窗口文本。 */
    val label: String = "",
) {
    val durationMs: Long
        get() = strokes.maxOfOrNull { it.startOffsetMs + it.durationMs } ?: 0L

    val isMultiTouch: Boolean
        get() = strokes.size > 1

    val summary: String
        get() = GestureMacroTimeline.stepSummary(this)
}

/** 仅驻留内存的录制草稿；停止后供时间线编辑，异常退出直接丢弃。 */
data class MacroDraft(
    val draftId: String,
    val target: MacroTarget,
    val steps: List<MacroStep>,
    /** 录制期间累计的有效时长（已排除暂停期间）。 */
    val activeElapsedMs: Long,
    /** 停止时丢弃的残缺或被取消手势数量。 */
    val discardedIncompleteCount: Int = 0,
    val createdAtMs: Long,
    val suggestedName: String = "",
) {
    val totalDurationMs: Long
        get() = GestureMacroTimeline.totalDurationMs(steps)

    val stepCount: Int
        get() = steps.size

    /**
     * 在用户明确确认命名后转为可落盘的 [GestureMacro]。
     * 不会自动保存，也不会触发任何回放或手势派发。
     */
    fun toMacro(
        id: String,
        name: String,
        nowMs: Long = createdAtMs,
    ): GestureMacro? {
        val cleanName = GestureMacroTimeline.sanitizeName(name, GestureMacroTimeline.MAX_MACRO_NAME_LEN)
        if (id.isBlank() || cleanName.isEmpty() || steps.isEmpty()) return null
        val macro = GestureMacro(
            schemaVersion = GestureMacro.CURRENT_SCHEMA_VERSION,
            id = id,
            name = cleanName,
            target = target,
            steps = steps,
            createdAtMs = createdAtMs,
            updatedAtMs = nowMs,
        )
        return if (GestureMacroTimeline.validateMacro(macro).ok) macro else null
    }
}

/**
 * 用户确认保存的组合手势。
 *
 * 严格不含键盘内容、密码、截图或窗口文本字段。
 */
data class GestureMacro(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val id: String,
    val name: String,
    val target: MacroTarget,
    val steps: List<MacroStep>,
    val createdAtMs: Long,
    val updatedAtMs: Long,
) {
    val totalDurationMs: Long
        get() = GestureMacroTimeline.totalDurationMs(steps)

    val stepCount: Int
        get() = steps.size

    /** 面向手环或列表的轻量摘要：不含轨迹坐标，也不含目标应用包名。 */
    fun toSummary(): MacroSummary = MacroSummary(
        id = id,
        name = name,
        stepCount = steps.size,
        totalDurationMs = totalDurationMs,
        scope = target.scope,
        targetName = target.displayName,
        rotation = target.rotation,
    )

    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
    }
}

/** 轻量摘要（不含坐标与包名）。 */
data class MacroSummary(
    val id: String,
    val name: String,
    val stepCount: Int,
    val totalDurationMs: Long,
    val scope: CaptureScope,
    val targetName: String,
    val rotation: Int,
)

/** 组合手势校验结果。 */
data class MacroValidationResult(
    val ok: Boolean,
    val reason: String? = null,
)

/** 纯时间线编辑与校验工具。所有编辑函数均返回新副本，不修改入参。 */
object GestureMacroTimeline {

    const val MAX_STEPS = 200
    const val MAX_STROKES_PER_STEP = 10
    const val MAX_POINTS_PER_STROKE = 256
    const val MAX_STROKE_DURATION_MS = 60_000L
    const val MAX_WAIT_MS = 600_000L
    const val MAX_MACRO_NAME_LEN = 32
    const val MAX_STEP_LABEL_LEN = 24
    const val MAX_ID_LEN = 64
    const val MAX_TARGET_TEXT_LEN = 64

    /** 位移超过 2% 视作滑动/拖动，避免手指自然抖动把点击误标为滑动。 */
    const val SWIPE_THRESHOLD_NORM = 0.02f

    /** 原地停留 >= 450ms 视作长按。 */
    const val LONG_PRESS_THRESHOLD_MS = 450L

    /** 内置安全测试目标标识（伴侣自身触控测试页）。 */
    const val BUILTIN_TEST_TARGET_ID = "bandbox:touch_test"
    const val BUILTIN_TEST_TARGET_NAME = "伴侣触控测试页"

    fun builtinTestTarget(
        rotation: Int = GestureEngine.Rotation.ROTATION_0,
        widthPx: Int = 0,
        heightPx: Int = 0,
    ): MacroTarget = MacroTarget(
        targetId = BUILTIN_TEST_TARGET_ID,
        displayName = BUILTIN_TEST_TARGET_NAME,
        packageName = null,
        rotation = rotation,
        widthPx = widthPx,
        heightPx = heightPx,
        scope = CaptureScope.IN_APP_PASS_THROUGH,
    )

    fun isValidNormalized(nx: Float, ny: Float): Boolean =
        nx.isFinite() && ny.isFinite() && nx in 0f..1f && ny in 0f..1f

    fun isValidId(id: String): Boolean {
        if (id.isEmpty() || id.length > MAX_ID_LEN) return false
        for (ch in id) {
            val ok = ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' || ch == '_' || ch == '-'
            if (!ok) return false
        }
        return true
    }

    /** 去除控制字符与首尾空白，限制长度，防止异常字符进入名称或展示层。 */
    fun sanitizeName(raw: String?, maxLen: Int = MAX_MACRO_NAME_LEN): String {
        if (raw == null || maxLen <= 0) return ""
        val sb = StringBuilder(raw.length)
        var lastWasSpace = false
        for (ch in raw.trim()) {
            if (ch.code < 0x20 || ch.code == 0x7F) continue
            if (ch.isWhitespace()) {
                if (!lastWasSpace && sb.isNotEmpty()) {
                    sb.append(' ')
                    lastWasSpace = true
                }
            } else {
                sb.append(ch)
                lastWasSpace = false
            }
            if (sb.length >= maxLen) break
        }
        return sb.toString().trim()
    }

    fun totalDurationMs(steps: List<MacroStep>): Long {
        var total = 0L
        for (step in steps) {
            val w = if (step.waitBeforeMs > 0L) step.waitBeforeMs else 0L
            val d = if (step.durationMs > 0L) step.durationMs else 0L
            total += w + d
        }
        return total
    }

    fun stepSummary(step: MacroStep): String {
        val custom = sanitizeName(step.label, MAX_STEP_LABEL_LEN)
        val base = when {
            step.strokes.isEmpty() -> "空步骤"
            step.strokes.size > 1 -> "${step.strokes.size}指手势 ${step.durationMs}ms"
            else -> {
                val stroke = step.strokes[0]
                when (stroke.kind) {
                    MacroStrokeKind.TAP -> "单击"
                    MacroStrokeKind.LONG_PRESS -> "长按 ${stroke.durationMs}ms"
                    MacroStrokeKind.SWIPE_OR_DRAG -> "滑动 ${stroke.durationMs}ms"
                }
            }
        }
        return if (custom.isNotEmpty()) "$custom · $base" else base
    }

    /** 删除误触步骤。默认直接移除，避免把误触前的空白拖长成意外等待。 */
    fun deleteStep(draft: MacroDraft, stepId: String): MacroDraft {
        val next = draft.steps.filterNot { it.stepId == stepId }
        return if (next.size == draft.steps.size) draft else draft.copy(steps = next)
    }

    /** 在已保存的组合中删除步骤（用于编辑页修改后重新保存）。 */
    fun deleteStep(macro: GestureMacro, stepId: String, nowMs: Long = macro.updatedAtMs): GestureMacro {
        val next = macro.steps.filterNot { it.stepId == stepId }
        return if (next.size == macro.steps.size) macro else macro.copy(steps = next, updatedAtMs = nowMs)
    }

    /** 修改某一步的前置等待时长（钳制到 [0..MAX_WAIT_MS]）。 */
    fun updateWaitBefore(draft: MacroDraft, stepId: String, waitBeforeMs: Long): MacroDraft {
        val clamped = waitBeforeMs.coerceIn(0L, MAX_WAIT_MS)
        return draft.copy(
            steps = draft.steps.map { step ->
                if (step.stepId == stepId) step.copy(waitBeforeMs = clamped) else step
            },
        )
    }

    /**
     * 调整单点归一化坐标。索引越界或出现 NaN/Infinity 时返回 null（拒绝脏数据）；
     * 若新坐标超出 [0..1]，默认拒绝返回 null（严禁强行吸附边缘）。
     */
    fun updatePoint(
        draft: MacroDraft,
        stepId: String,
        strokeIndex: Int,
        pointIndex: Int,
        nx: Float,
        ny: Float,
    ): MacroDraft? {
        if (!isValidNormalized(nx, ny)) return null
        val stepIdx = draft.steps.indexOfFirst { it.stepId == stepId }
        if (stepIdx < 0) return null
        val step = draft.steps[stepIdx]
        if (strokeIndex !in step.strokes.indices) return null
        val stroke = step.strokes[strokeIndex]
        if (pointIndex !in stroke.points.indices) return null

        val oldPoint = stroke.points[pointIndex]
        if (abs(oldPoint.nx - nx) == 0f && abs(oldPoint.ny - ny) == 0f) return draft

        val newPoints = stroke.points.toMutableList()
        newPoints[pointIndex] = oldPoint.copy(nx = nx, ny = ny)
        val newStrokes = stroke.let {
            step.strokes.toMutableList().apply {
                set(strokeIndex, it.copy(points = newPoints))
            }
        }
        val newSteps = draft.steps.toMutableList().apply {
            set(stepIdx, step.copy(strokes = newStrokes))
        }
        return draft.copy(steps = newSteps)
    }

    /** 修改步骤短标签。 */
    fun renameStep(draft: MacroDraft, stepId: String, label: String): MacroDraft {
        val clean = sanitizeName(label, MAX_STEP_LABEL_LEN)
        return draft.copy(
            steps = draft.steps.map { step ->
                if (step.stepId == stepId) step.copy(label = clean) else step
            },
        )
    }

    /** 修改草稿建议名称。 */
    fun rename(draft: MacroDraft, name: String): MacroDraft =
        draft.copy(suggestedName = sanitizeName(name, MAX_MACRO_NAME_LEN))

    /** 修改已保存组合名称；空白名返回 null。 */
    fun rename(macro: GestureMacro, name: String, nowMs: Long = macro.updatedAtMs): GestureMacro? {
        val clean = sanitizeName(name, MAX_MACRO_NAME_LEN)
        if (clean.isEmpty()) return null
        return macro.copy(name = clean, updatedAtMs = nowMs)
    }

    /** 将已保存组合转为可编辑草稿副本（纯内存编辑，不影响磁盘原件）。 */
    fun toDraft(macro: GestureMacro): MacroDraft = MacroDraft(
        draftId = "edit-${macro.id}",
        target = macro.target,
        steps = macro.steps,
        activeElapsedMs = macro.totalDurationMs,
        discardedIncompleteCount = 0,
        createdAtMs = macro.createdAtMs,
        suggestedName = macro.name,
    )

    /** 严格校验组合手势合法性（用于保存前与磁盘读回时防御损坏数据）。 */
    fun validateMacro(macro: GestureMacro): MacroValidationResult {
        if (macro.schemaVersion != GestureMacro.CURRENT_SCHEMA_VERSION) {
            return MacroValidationResult(false, "不支持的组合版本: ${macro.schemaVersion}")
        }
        if (!isValidId(macro.id)) {
            return MacroValidationResult(false, "组合标识非法")
        }
        if (sanitizeName(macro.name, MAX_MACRO_NAME_LEN).isEmpty()) {
            return MacroValidationResult(false, "组合名称不能为空")
        }
        if (macro.target.targetId.isBlank() || macro.target.displayName.isBlank()) {
            return MacroValidationResult(false, "目标信息不完整")
        }
        if (macro.target.rotation !in 0..3) {
            return MacroValidationResult(false, "屏幕方向非法")
        }
        if (macro.target.widthPx < 0 || macro.target.heightPx < 0) {
            return MacroValidationResult(false, "目标尺寸非法")
        }
        if (macro.steps.isEmpty()) {
            return MacroValidationResult(false, "至少需要一个有效步骤")
        }
        if (macro.steps.size > MAX_STEPS) {
            return MacroValidationResult(false, "步骤数超过上限 ($MAX_STEPS)")
        }
        for (step in macro.steps) {
            if (step.stepId.isBlank()) return MacroValidationResult(false, "步骤标识缺失")
            if (step.waitBeforeMs !in 0L..MAX_WAIT_MS) {
                return MacroValidationResult(false, "等待时长越界")
            }
            if (step.strokes.isEmpty() || step.strokes.size > MAX_STROKES_PER_STEP) {
                return MacroValidationResult(false, "步骤笔画数量非法")
            }
            for (stroke in step.strokes) {
                if (stroke.startOffsetMs !in 0L..MAX_STROKE_DURATION_MS) {
                    return MacroValidationResult(false, "笔画起始偏移越界")
                }
                if (stroke.durationMs !in 1L..MAX_STROKE_DURATION_MS) {
                    return MacroValidationResult(false, "笔画时长越界")
                }
                if (stroke.points.isEmpty() || stroke.points.size > MAX_POINTS_PER_STROKE) {
                    return MacroValidationResult(false, "笔画轨迹点数非法")
                }
                var prevT = -1L
                for (p in stroke.points) {
                    if (!isValidNormalized(p.nx, p.ny)) {
                        return MacroValidationResult(false, "触点坐标越界或非法")
                    }
                    if (p.tOffsetMs < 0L || p.tOffsetMs > MAX_STROKE_DURATION_MS) {
                        return MacroValidationResult(false, "触点时间戳越界")
                    }
                    if (p.tOffsetMs < prevT) {
                        return MacroValidationResult(false, "触点时间戳未递增")
                    }
                    prevT = p.tOffsetMs
                }
            }
        }
        return MacroValidationResult(true)
    }
}
