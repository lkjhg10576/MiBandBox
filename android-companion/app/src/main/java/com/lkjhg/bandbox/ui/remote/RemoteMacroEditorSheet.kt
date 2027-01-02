package com.lkjhg.bandbox.ui.remote

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lkjhg.bandbox.feature.remote.GestureMacroTimeline
import com.lkjhg.bandbox.feature.remote.MacroDraft
import com.lkjhg.bandbox.feature.remote.MacroStep
import com.lkjhg.bandbox.feature.remote.RemoteAccessibilityService
import com.lkjhg.bandbox.ui.components.BandBoxCard
import com.lkjhg.bandbox.ui.components.BandBoxDialog
import com.lkjhg.bandbox.ui.components.BandBoxDialogButton
import com.lkjhg.bandbox.ui.components.BandBoxDivider
import com.lkjhg.bandbox.ui.components.BandBoxIcon
import com.lkjhg.bandbox.ui.components.BandBoxIcons
import com.lkjhg.bandbox.ui.components.BandBoxTextField
import com.lkjhg.bandbox.ui.components.SectionTitle
import com.lkjhg.bandbox.ui.components.StatusChip
import com.lkjhg.bandbox.ui.theme.BandBoxTheme
import top.yukonga.miuix.kmp.basic.Text
import java.util.Locale
import kotlin.math.roundToInt

/**
 * 组合手势时间线编辑与轨迹预览弹窗。
 *
 * 严格约束（docs/remote-controls-plan.md §4）：
 * - 轨迹预览只在 Canvas 内绘制归一化路径，绝不调用 `dispatchGesture`；
 * - 保存操作仅写入私有目录，绝不自动触发回放；
 * - 支持删除误触步骤、微调前置等待时长、调整起止触点归一化坐标与重命名。
 */
@Composable
fun RemoteMacroEditorDialog(
    draft: MacroDraft,
    initialName: String,
    isEditingExisting: Boolean,
    onUpdateDraft: (MacroDraft) -> Unit,
    onSave: (name: String) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = BandBoxTheme.palette
    var name by remember(draft.draftId, initialName) {
        mutableStateOf(
            initialName.ifBlank { draft.suggestedName }.ifBlank { "组合手势" },
        )
    }
    var selectedStepId by remember(draft.draftId) {
        mutableStateOf(draft.steps.firstOrNull()?.stepId)
    }
    var errorText by remember { mutableStateOf<String?>(null) }
    val dispatchCount = RemoteAccessibilityService.dispatchGestureCount

    val aspectRatio = remember(draft.target.widthPx, draft.target.heightPx) {
        if (draft.target.widthPx > 0 && draft.target.heightPx > 0) {
            (draft.target.widthPx.toFloat() / draft.target.heightPx.toFloat()).coerceIn(0.45f, 1.8f)
        } else {
            0.52f
        }
    }

    BandBoxDialog(
        title = if (isEditingExisting) "编辑组合手势" else "审阅并保存组合手势",
        summary = "预览仅绘制路径，不会派发任何手势（累计派发 $dispatchCount 次）。保存后不会自动回放。",
        onDismissRequest = onDismiss,
        content = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                BandBoxTextField(
                    value = name,
                    onValueChange = {
                        name = it.take(GestureMacroTimeline.MAX_MACRO_NAME_LEN)
                        errorText = null
                    },
                    label = "组合名称（不含密码等敏感词）",
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    StatusChip(
                        text = "${draft.stepCount} 步",
                        color = palette.brandPrimary,
                        container = palette.brandContainer,
                    )
                    StatusChip(
                        text = "总时长 ${formatDurationMs(draft.totalDurationMs)}",
                        color = palette.textSecondary,
                        container = palette.surfaceSubtle,
                    )
                    if (draft.discardedIncompleteCount > 0) {
                        StatusChip(
                            text = "已丢弃残缺 ${draft.discardedIncompleteCount}",
                            color = palette.statusWarning,
                            container = palette.statusWarningContainer,
                        )
                    }
                }

                SectionTitle("轨迹预览（只绘不派发）")
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(170.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(palette.surfaceSubtle)
                        .border(0.75.dp, palette.cardBorder, RoundedCornerShape(14.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    MacroTrajectoryCanvas(
                        steps = draft.steps,
                        selectedStepId = selectedStepId,
                        modifier = Modifier
                            .padding(10.dp)
                            .height(150.dp)
                            .aspectRatio(aspectRatio),
                    )
                }

                SectionTitle("步骤时间线")
                if (draft.steps.isEmpty()) {
                    BandBoxCard(
                        containerColor = palette.surfaceSubtle,
                        borderWidth = 0.dp,
                        contentPadding = PaddingValues(12.dp),
                    ) {
                        Text(
                            text = "当前没有有效步骤，请取消后重新录制。",
                            style = BandBoxTheme.typography.bodySecondary,
                            color = palette.textSecondary,
                        )
                    }
                } else {
                    draft.steps.forEachIndexed { index, step ->
                        val selected = step.stepId == selectedStepId
                        StepEditorCard(
                            index = index,
                            step = step,
                            selected = selected,
                            targetWidthPx = draft.target.widthPx,
                            targetHeightPx = draft.target.heightPx,
                            onSelect = { selectedStepId = step.stepId },
                            onDelete = {
                                val next = GestureMacroTimeline.deleteStep(draft, step.stepId)
                                if (selectedStepId == step.stepId) {
                                    selectedStepId = next.steps.firstOrNull()?.stepId
                                }
                                onUpdateDraft(next)
                            },
                            onAdjustWait = { deltaMs ->
                                val nextWait = (step.waitBeforeMs + deltaMs)
                                    .coerceIn(0L, GestureMacroTimeline.MAX_WAIT_MS)
                                onUpdateDraft(
                                    GestureMacroTimeline.updateWaitBefore(draft, step.stepId, nextWait),
                                )
                            },
                            onAdjustStartPoint = { dx, dy ->
                                val stroke = step.strokes.firstOrNull() ?: return@StepEditorCard
                                val pt = stroke.points.firstOrNull() ?: return@StepEditorCard
                                val nx = (pt.nx + dx).coerceIn(0f, 1f)
                                val ny = (pt.ny + dy).coerceIn(0f, 1f)
                                val next = GestureMacroTimeline.updatePoint(
                                    draft = draft,
                                    stepId = step.stepId,
                                    strokeIndex = 0,
                                    pointIndex = 0,
                                    nx = nx,
                                    ny = ny,
                                )
                                if (next != null) onUpdateDraft(next)
                            },
                            onAdjustEndPoint = { dx, dy ->
                                val stroke = step.strokes.firstOrNull() ?: return@StepEditorCard
                                val lastIdx = stroke.points.lastIndex
                                if (lastIdx <= 0) return@StepEditorCard
                                val pt = stroke.points[lastIdx]
                                val nx = (pt.nx + dx).coerceIn(0f, 1f)
                                val ny = (pt.ny + dy).coerceIn(0f, 1f)
                                val next = GestureMacroTimeline.updatePoint(
                                    draft = draft,
                                    stepId = step.stepId,
                                    strokeIndex = 0,
                                    pointIndex = lastIdx,
                                    nx = nx,
                                    ny = ny,
                                )
                                if (next != null) onUpdateDraft(next)
                            },
                        )
                    }
                }

                if (errorText != null) {
                    Text(
                        text = errorText!!,
                        style = BandBoxTheme.typography.caption,
                        color = palette.statusDanger,
                    )
                }
            }
        },
        actions = {
            BandBoxDialogButton(
                text = if (isEditingExisting) "保存修改（不回放）" else "保存组合（不回放）",
                primary = true,
                enabled = draft.steps.isNotEmpty(),
                onClick = {
                    val clean = GestureMacroTimeline.sanitizeName(name, GestureMacroTimeline.MAX_MACRO_NAME_LEN)
                    if (clean.isEmpty()) {
                        errorText = "请输入有效的组合名称"
                        return@BandBoxDialogButton
                    }
                    onSave(clean)
                },
            )
            BandBoxDialogButton(
                text = "取消并丢弃改动",
                onClick = onDismiss,
            )
        },
    )
}

/** 仅绘制轨迹的静态预览画布（零 dispatchGesture 调用）。 */
@Composable
private fun MacroTrajectoryCanvas(
    steps: List<MacroStep>,
    selectedStepId: String?,
    modifier: Modifier = Modifier,
) {
    val palette = BandBoxTheme.palette
    val colors = remember {
        listOf(
            Color(0xFF3482FF),
            Color(0xFF00A870),
            Color(0xFFEA6A08),
            Color(0xFF9333EA),
            Color(0xFFDC3545),
        )
    }
    Canvas(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (palette.isDark) Color(0xFF101318) else Color.White)
            .border(1.dp, palette.divider, RoundedCornerShape(8.dp)),
    ) {
        val w = size.width
        val h = size.height
        // 淡九宫格参考线
        for (i in 1..2) {
            val gx = w * i / 3f
            val gy = h * i / 3f
            drawLine(palette.divider, Offset(gx, 0f), Offset(gx, h), strokeWidth = 1f)
            drawLine(palette.divider, Offset(0f, gy), Offset(w, gy), strokeWidth = 1f)
        }
        // 顶部方向标记
        drawLine(
            color = palette.brandPrimary.copy(alpha = 0.7f),
            start = Offset(w * 0.35f, 4f),
            end = Offset(w * 0.65f, 4f),
            strokeWidth = 3f,
            cap = StrokeCap.Round,
        )

        steps.forEachIndexed { stepIndex, step ->
            val selected = step.stepId == selectedStepId
            val baseColor = colors[stepIndex % colors.size]
            val strokeColor = if (selectedStepId == null || selected) {
                baseColor
            } else {
                baseColor.copy(alpha = 0.25f)
            }
            step.strokes.forEach { stroke ->
                val pts = stroke.points
                if (pts.isEmpty()) return@forEach
                val first = Offset(pts.first().nx * w, pts.first().ny * h)
                if (pts.size == 1) {
                    drawCircle(color = strokeColor, radius = if (selected) 7f else 5f, center = first)
                } else {
                    val path = Path().apply {
                        moveTo(first.x, first.y)
                        for (i in 1 until pts.size) {
                            lineTo(pts[i].nx * w, pts[i].ny * h)
                        }
                    }
                    drawPath(
                        path = path,
                        color = strokeColor,
                        style = Stroke(
                            width = if (selected) 5f else 2.5f,
                            cap = StrokeCap.Round,
                            join = StrokeJoin.Round,
                        ),
                    )
                    drawCircle(color = strokeColor, radius = if (selected) 6f else 4f, center = first)
                    val last = Offset(pts.last().nx * w, pts.last().ny * h)
                    drawCircle(
                        color = Color.White,
                        radius = if (selected) 5f else 3f,
                        center = last,
                    )
                    drawCircle(
                        color = strokeColor,
                        radius = if (selected) 5f else 3f,
                        center = last,
                        style = Stroke(width = 2f),
                    )
                }
            }
        }
    }
}

@Composable
private fun StepEditorCard(
    index: Int,
    step: MacroStep,
    selected: Boolean,
    targetWidthPx: Int,
    targetHeightPx: Int,
    onSelect: () -> Unit,
    onDelete: () -> Unit,
    onAdjustWait: (Long) -> Unit,
    onAdjustStartPoint: (dx: Float, dy: Float) -> Unit,
    onAdjustEndPoint: (dx: Float, dy: Float) -> Unit,
) {
    val palette = BandBoxTheme.palette
    val firstStroke = step.strokes.firstOrNull()
    val firstPt = firstStroke?.points?.firstOrNull()
    val lastPt = firstStroke?.points?.lastOrNull()
    val hasEndPt = (firstStroke?.points?.size ?: 0) > 1

    BandBoxCard(
        cornerRadius = 14.dp,
        containerColor = if (selected) palette.brandContainer.copy(alpha = 0.55f) else palette.surfaceSubtle,
        borderColor = if (selected) palette.brandPrimary else palette.cardBorder,
        borderWidth = if (selected) 1.dp else 0.5.dp,
        contentPadding = PaddingValues(10.dp),
        onClick = onSelect,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StatusChip(
                text = "#${index + 1}",
                color = if (selected) palette.brandPrimary else palette.textSecondary,
                container = if (selected) palette.surfaceCard else palette.background,
            )
            Spacer(Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = step.summary,
                    style = BandBoxTheme.typography.body.copy(fontSize = 14.sp, fontWeight = FontWeight.Medium),
                    color = palette.textPrimary,
                )
                Text(
                    text = "等待 ${formatDurationMs(step.waitBeforeMs)} · 执行 ${step.durationMs}ms",
                    style = BandBoxTheme.typography.caption,
                    color = palette.textSecondary,
                )
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onDelete)
                    .padding(6.dp),
            ) {
                BandBoxIcon(
                    icon = BandBoxIcons.Delete,
                    contentDescription = "删除步骤",
                    modifier = Modifier.size(18.dp),
                    tint = palette.statusDanger,
                )
            }
        }

        if (selected) {
            Spacer(Modifier.height(8.dp))
            BandBoxDivider()
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "前置等待",
                    style = BandBoxTheme.typography.caption,
                    color = palette.textSecondary,
                    modifier = Modifier.weight(1f),
                )
                MiniStepChip("-500ms") { onAdjustWait(-500L) }
                MiniStepChip("-100ms") { onAdjustWait(-100L) }
                MiniStepChip("+100ms") { onAdjustWait(100L) }
                MiniStepChip("+500ms") { onAdjustWait(500L) }
            }

            if (firstPt != null) {
                Spacer(Modifier.height(6.dp))
                val startText = formatPointLabel(firstPt.nx, firstPt.ny, targetWidthPx, targetHeightPx)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = "起点 $startText",
                        style = BandBoxTheme.typography.caption,
                        color = palette.textSecondary,
                        modifier = Modifier.weight(1f),
                    )
                    MiniStepChip("←") { onAdjustStartPoint(-0.02f, 0f) }
                    MiniStepChip("→") { onAdjustStartPoint(0.02f, 0f) }
                    MiniStepChip("↑") { onAdjustStartPoint(0f, -0.02f) }
                    MiniStepChip("↓") { onAdjustStartPoint(0f, 0.02f) }
                }
            }

            if (hasEndPt && lastPt != null) {
                Spacer(Modifier.height(6.dp))
                val endText = formatPointLabel(lastPt.nx, lastPt.ny, targetWidthPx, targetHeightPx)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = "终点 $endText",
                        style = BandBoxTheme.typography.caption,
                        color = palette.textSecondary,
                        modifier = Modifier.weight(1f),
                    )
                    MiniStepChip("←") { onAdjustEndPoint(-0.02f, 0f) }
                    MiniStepChip("→") { onAdjustEndPoint(0.02f, 0f) }
                    MiniStepChip("↑") { onAdjustEndPoint(0f, -0.02f) }
                    MiniStepChip("↓") { onAdjustEndPoint(0f, 0.02f) }
                }
            }
        }
    }
}

@Composable
private fun MiniStepChip(label: String, onClick: () -> Unit) {
    val palette = BandBoxTheme.palette
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(palette.surfaceCard)
            .border(0.5.dp, palette.divider, RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 7.dp, vertical = 4.dp),
    ) {
        Text(
            text = label,
            style = BandBoxTheme.typography.caption.copy(fontSize = 11.sp, fontWeight = FontWeight.Medium),
            color = palette.textPrimary,
        )
    }
}

private fun formatPointLabel(nx: Float, ny: Float, widthPx: Int, heightPx: Int): String {
    val pct = "${(nx * 100f).roundToInt()}%, ${(ny * 100f).roundToInt()}%"
    return if (widthPx > 0 && heightPx > 0) {
        val px = (nx * (widthPx - 1)).roundToInt()
        val py = (ny * (heightPx - 1)).roundToInt()
        "$pct ($px,$py)"
    } else {
        pct
    }
}

internal fun formatDurationMs(ms: Long): String {
    val safe = ms.coerceAtLeast(0L)
    return if (safe < 1000L) {
        "${safe}ms"
    } else {
        String.format(Locale.US, "%.1fs", safe / 1000f)
    }
}
