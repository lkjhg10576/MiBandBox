package com.lkjhg.bandbox.ui.remote

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lkjhg.bandbox.feature.remote.ActionReferences
import com.lkjhg.bandbox.feature.remote.CaptureScope
import com.lkjhg.bandbox.feature.remote.GestureMacro
import com.lkjhg.bandbox.feature.remote.GestureMacroTimeline
import com.lkjhg.bandbox.feature.remote.GestureRecorder
import com.lkjhg.bandbox.feature.remote.RecordingOverlayManager
import com.lkjhg.bandbox.ui.components.BandBoxCard
import com.lkjhg.bandbox.ui.components.BandBoxDialog
import com.lkjhg.bandbox.ui.components.BandBoxDialogButton
import com.lkjhg.bandbox.ui.components.BandBoxDivider
import com.lkjhg.bandbox.ui.components.BandBoxIcons
import com.lkjhg.bandbox.ui.components.BandBoxTextField
import com.lkjhg.bandbox.ui.components.PrimaryButton
import com.lkjhg.bandbox.ui.components.SecondaryButton
import com.lkjhg.bandbox.ui.components.SectionTitle
import com.lkjhg.bandbox.ui.components.StatusChip
import com.lkjhg.bandbox.ui.theme.BandBoxTheme
import top.yukonga.miuix.kmp.basic.Text

/**
 * H1 组合手势管理区：
 * - 诚实标注已验证（应用内直通录制）与未验证（跨应用公开 API 限制）范围；
 * - 显示录制悬浮控制条可用态（不可用时拒绝启动并引导授权）；
 * - 列表支持播放 / 停止 / 编辑时间线（只绘不派发）/ 重命名 / 加入快捷控制 / 引用安全删除。
 */
@Composable
fun RemoteMacrosSection(
    macros: List<GestureMacro>,
    recorderSnapshot: GestureRecorder.RecorderSnapshot,
    overlayAvailability: RecordingOverlayManager.OverlayAvailability,
    activeRunId: String,
    onOpenTouchTest: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onOpenOverlaySettings: () -> Unit,
    onPlayMacro: (String) -> Unit,
    onStopActiveRun: () -> Unit,
    onEditMacro: (GestureMacro) -> Unit,
    onRenameMacro: (id: String, name: String) -> Unit,
    onAddMacroToQuick: (GestureMacro) -> Unit,
    onReferencesOfMacro: (String) -> ActionReferences,
    onDeleteMacro: (String) -> Unit,
    onResetAbort: () -> Unit,
) {
    val palette = BandBoxTheme.palette
    var showTargetPicker by remember { mutableStateOf(false) }
    var renamingMacro by remember { mutableStateOf<GestureMacro?>(null) }
    var pendingDelete by remember { mutableStateOf<Pair<GestureMacro, ActionReferences>?>(null) }

    // 诚实能力边界横幅
    BandBoxCard(
        containerColor = palette.statusInfoContainer,
        borderColor = palette.statusInfoBorder,
        contentPadding = PaddingValues(14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StatusChip(
                text = "直通已验证",
                color = palette.statusConnected,
                container = palette.statusConnectedContainer,
                showDot = true,
            )
            StatusChip(
                text = "跨应用未验证",
                color = palette.statusWarning,
                container = palette.statusWarningContainer,
                showDot = true,
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = CaptureScope.IN_APP_PASS_THROUGH.description,
            style = BandBoxTheme.typography.caption.copy(fontWeight = FontWeight.Normal),
            color = palette.statusInfo,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = CaptureScope.CROSS_APP_UNVERIFIED.description,
            style = BandBoxTheme.typography.caption.copy(fontWeight = FontWeight.Normal),
            color = palette.textSecondary,
        )
        Spacer(Modifier.height(4.dp))
        CaptureScope.CROSS_APP_UNVERIFIED.limitations.forEach { line ->
            Text(
                text = "• $line",
                style = BandBoxTheme.typography.caption.copy(fontSize = 11.sp, fontWeight = FontWeight.Normal),
                color = palette.textSecondary,
            )
        }
    }

    // 悬浮录制条可用性
    BandBoxCard(contentPadding = PaddingValues(14.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "录制悬浮控制条",
                style = BandBoxTheme.typography.cardTitle,
                color = palette.textPrimary,
                modifier = Modifier.weight(1f),
            )
            StatusChip(
                text = overlayAvailability.mode.label,
                color = if (overlayAvailability.available) palette.statusConnected else palette.statusDanger,
                container = if (overlayAvailability.available) {
                    palette.statusConnectedContainer
                } else {
                    palette.statusDangerContainer
                },
                showDot = true,
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = overlayAvailability.reason,
            style = BandBoxTheme.typography.caption.copy(fontWeight = FontWeight.Normal),
            color = palette.textSecondary,
        )
        if (!overlayAvailability.available) {
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SecondaryButton(
                    text = "开启无障碍",
                    onClick = onOpenAccessibilitySettings,
                    modifier = Modifier.weight(1f),
                    fillMaxWidth = false,
                    compact = true,
                )
                SecondaryButton(
                    text = "授悬浮窗权",
                    onClick = onOpenOverlaySettings,
                    modifier = Modifier.weight(1f),
                    fillMaxWidth = false,
                    compact = true,
                )
            }
        }
    }

    // 安全中止提示
    if (recorderSnapshot.state == GestureRecorder.RecorderState.ABORTED) {
        BandBoxCard(
            containerColor = palette.statusWarningContainer,
            borderColor = palette.statusWarning.copy(alpha = 0.4f),
            contentPadding = PaddingValues(14.dp),
        ) {
            Text(
                text = "录制已安全中止（未保存临时轨迹）",
                style = BandBoxTheme.typography.cardTitle,
                color = palette.statusWarning,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = recorderSnapshot.lastAbortMessage ?: "已丢弃未完成步骤，不会静默续录。",
                style = BandBoxTheme.typography.caption,
                color = palette.textPrimary,
            )
            Spacer(Modifier.height(8.dp))
            SecondaryButton(
                text = "知道了",
                onClick = onResetAbort,
                compact = true,
            )
        }
    }

    PrimaryButton(
        text = "新建录制（选择目标）",
        icon = BandBoxIcons.Add,
        onClick = { showTargetPicker = true },
    )

    if (activeRunId.isNotEmpty()) {
        SecondaryButton(
            text = "停止当前回放任务",
            onClick = onStopActiveRun,
            tonal = true,
        )
    }

    SectionTitle("已保存组合（${macros.size}）")
    if (macros.isEmpty()) {
        BandBoxCard(contentPadding = PaddingValues(16.dp)) {
            Text(
                text = "暂无已保存的组合手势。可点击「新建录制」进入内置直通测试页完成录制、审阅与保存。" +
                    "组合仅存本机私有目录 `remote_macros/`，已排除系统自动备份。",
                style = BandBoxTheme.typography.bodySecondary,
                color = palette.textSecondary,
            )
        }
    } else {
        macros.forEach { macro ->
            BandBoxCard(contentPadding = PaddingValues(14.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = macro.name,
                            style = BandBoxTheme.typography.cardTitle,
                            color = palette.textPrimary,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = "${macro.stepCount} 步 · ${formatDurationMs(macro.totalDurationMs)} · ${macro.target.displayName}",
                            style = BandBoxTheme.typography.caption.copy(fontWeight = FontWeight.Normal),
                            color = palette.textSecondary,
                        )
                    }
                    if (activeRunId.isNotEmpty()) {
                        SecondaryButton(
                            text = "停止",
                            onClick = onStopActiveRun,
                            fillMaxWidth = false,
                            compact = true,
                        )
                    } else {
                        SecondaryButton(
                            text = "播放",
                            onClick = { onPlayMacro(macro.id) },
                            fillMaxWidth = false,
                            compact = true,
                            tonal = true,
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                BandBoxDivider()
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MiniActionPill(label = "编辑", onClick = { onEditMacro(macro) })
                    MiniActionPill(label = "重命名", onClick = { renamingMacro = macro })
                    MiniActionPill(label = "加快捷", onClick = { onAddMacroToQuick(macro) })
                    Spacer(Modifier.weight(1f))
                    MiniActionPill(
                        label = "删除",
                        danger = true,
                        onClick = { pendingDelete = macro to onReferencesOfMacro(macro.id) },
                    )
                }
            }
        }
    }

    if (showTargetPicker) {
        BandBoxDialog(
            title = "选择录制目标",
            summary = if (overlayAvailability.available) {
                "录制控制条将使用「${overlayAvailability.mode.label}」，暂停/停止不计入手势。"
            } else {
                "当前悬浮控制条不可用：${overlayAvailability.reason}"
            },
            onDismissRequest = { showTargetPicker = false },
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    BandBoxCard(
                        cornerRadius = 14.dp,
                        containerColor = palette.brandContainer.copy(alpha = 0.55f),
                        borderColor = palette.brandPrimary,
                        contentPadding = PaddingValues(12.dp),
                        onClick = {
                            if (overlayAvailability.available) {
                                showTargetPicker = false
                                onOpenTouchTest()
                            }
                        },
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            StatusChip(
                                text = "已验证",
                                color = palette.statusConnected,
                                container = palette.statusConnectedContainer,
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = GestureMacroTimeline.BUILTIN_TEST_TARGET_NAME,
                                style = BandBoxTheme.typography.cardTitle,
                                color = palette.textPrimary,
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "直通多指触控测试卡片，原始触摸直达目标视图，额外派发手势次数恒为 0。",
                            style = BandBoxTheme.typography.caption.copy(fontWeight = FontWeight.Normal),
                            color = palette.textSecondary,
                        )
                    }

                    BandBoxCard(
                        cornerRadius = 14.dp,
                        containerColor = palette.surfaceSubtle,
                        borderColor = palette.statusWarning.copy(alpha = 0.35f),
                        contentPadding = PaddingValues(12.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            StatusChip(
                                text = "暂不开放",
                                color = palette.statusWarning,
                                container = palette.statusWarningContainer,
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "任意第三方应用（跨应用）",
                                style = BandBoxTheme.typography.cardTitle,
                                color = palette.textSecondary,
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "公开 API 暂无法在不干扰正常触摸的前提下获得完整多指轨迹。禁止使用全屏拦截重放或读窗口内容替代。",
                            style = BandBoxTheme.typography.caption.copy(fontWeight = FontWeight.Normal),
                            color = palette.textSecondary,
                        )
                    }
                }
            },
            actions = {
                if (overlayAvailability.available) {
                    BandBoxDialogButton(
                        text = "进入直通测试页开始录制",
                        primary = true,
                        onClick = {
                            showTargetPicker = false
                            onOpenTouchTest()
                        },
                    )
                }
                BandBoxDialogButton(text = "取消", onClick = { showTargetPicker = false })
            },
        )
    }

    renamingMacro?.let { macro ->
        var newName by remember(macro.id) { mutableStateOf(macro.name) }
        BandBoxDialog(
            title = "重命名组合手势",
            onDismissRequest = { renamingMacro = null },
            content = {
                BandBoxTextField(
                    value = newName,
                    onValueChange = { newName = it.take(GestureMacroTimeline.MAX_MACRO_NAME_LEN) },
                    label = "组合名称",
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            actions = {
                BandBoxDialogButton(
                    text = "保存",
                    primary = true,
                    enabled = newName.isNotBlank(),
                    onClick = {
                        onRenameMacro(macro.id, newName)
                        renamingMacro = null
                    },
                )
                BandBoxDialogButton(text = "取消", onClick = { renamingMacro = null })
            },
        )
    }

    pendingDelete?.let { (macro, refs) ->
        val keyList = if (refs.boundKeys.isEmpty()) "无" else refs.boundKeys.joinToString("、") { it.label }
        val cardList = if (refs.cards.isEmpty()) "无" else "${refs.cards.size} 张"
        BandBoxDialog(
            title = "确认删除组合「${macro.name}」？",
            summary = "删除后关联动作将被移除，绑定按键置为「已禁用」（不会退回默认滑动）：\n• 绑定按键：$keyList\n• 快捷卡片：$cardList",
            onDismissRequest = { pendingDelete = null },
            actions = {
                BandBoxDialogButton(
                    text = "删除并禁用受影响按键",
                    danger = true,
                    onClick = {
                        onDeleteMacro(macro.id)
                        pendingDelete = null
                    },
                )
                BandBoxDialogButton(text = "取消", onClick = { pendingDelete = null })
            },
        )
    }
}
