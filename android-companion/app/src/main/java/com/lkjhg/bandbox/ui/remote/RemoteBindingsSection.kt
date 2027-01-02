package com.lkjhg.bandbox.ui.remote

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lkjhg.bandbox.feature.remote.KeyBinding
import com.lkjhg.bandbox.feature.remote.KeyBindingMode
import com.lkjhg.bandbox.feature.remote.RemoteAction
import com.lkjhg.bandbox.feature.remote.RemoteActionConfigState
import com.lkjhg.bandbox.feature.remote.RemoteActionKind
import com.lkjhg.bandbox.feature.remote.RemoteKey
import com.lkjhg.bandbox.ui.components.BandBoxCard
import com.lkjhg.bandbox.ui.components.BandBoxDialog
import com.lkjhg.bandbox.ui.components.BandBoxDialogButton
import com.lkjhg.bandbox.ui.components.BandBoxDivider
import com.lkjhg.bandbox.ui.components.BandBoxIcon
import com.lkjhg.bandbox.ui.components.BandBoxIcons
import com.lkjhg.bandbox.ui.components.SecondaryButton
import com.lkjhg.bandbox.ui.components.SectionTitle
import com.lkjhg.bandbox.ui.components.SettingRow
import com.lkjhg.bandbox.ui.components.StatusChip
import com.lkjhg.bandbox.ui.theme.BandBoxTheme
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text

/**
 * 五键配置区（十字布局 + 动作选择器 + A7 禁用 + 二次确认覆盖 + 单键/全部恢复默认）。
 */
@Composable
fun RemoteBindingsSection(
    config: RemoteActionConfigState,
    onBindKey: (key: RemoteKey, actionId: String, confirmOverride: Boolean?) -> Unit,
    onSetConfirmOverride: (key: RemoteKey, confirmOverride: Boolean?) -> Unit,
    onDisableKey: (RemoteKey) -> Unit,
    onResetKey: (RemoteKey) -> Unit,
    onResetAllKeys: () -> Unit,
) {
    val palette = BandBoxTheme.palette
    var selectedKey by remember { mutableStateOf<RemoteKey?>(null) }
    var showResetAllConfirm by remember { mutableStateOf(false) }

    SectionTitle(
        text = "十字五键映射",
        action = {
            Text(
                text = "配置 v${config.configVersion}",
                style = BandBoxTheme.typography.caption,
                color = palette.textSecondary,
                modifier = Modifier.padding(end = 4.dp),
            )
        },
    )

    BandBoxCard(contentPadding = PaddingValues(14.dp)) {
        Text(
            text = "点按任意按键修改绑定动作。自定义动作不受旧「上下/左右反转」影响；禁用按键（A7）同时停用点按与体感，不删除快捷卡片。",
            style = BandBoxTheme.typography.caption.copy(fontWeight = FontWeight.Normal),
            color = palette.textSecondary,
        )
        Spacer(Modifier.height(14.dp))

        // 十字五键布局
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
        ) {
            Spacer(Modifier.weight(1f))
            KeyCrossTile(
                key = RemoteKey.UP,
                binding = config.bindingFor(RemoteKey.UP),
                config = config,
                modifier = Modifier.weight(1.25f),
                onClick = { selectedKey = RemoteKey.UP },
            )
            Spacer(Modifier.weight(1f))
        }
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            KeyCrossTile(
                key = RemoteKey.LEFT,
                binding = config.bindingFor(RemoteKey.LEFT),
                config = config,
                modifier = Modifier.weight(1f),
                onClick = { selectedKey = RemoteKey.LEFT },
            )
            KeyCrossTile(
                key = RemoteKey.TAP,
                binding = config.bindingFor(RemoteKey.TAP),
                config = config,
                modifier = Modifier.weight(1f),
                onClick = { selectedKey = RemoteKey.TAP },
            )
            KeyCrossTile(
                key = RemoteKey.RIGHT,
                binding = config.bindingFor(RemoteKey.RIGHT),
                config = config,
                modifier = Modifier.weight(1f),
                onClick = { selectedKey = RemoteKey.RIGHT },
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
        ) {
            Spacer(Modifier.weight(1f))
            KeyCrossTile(
                key = RemoteKey.DOWN,
                binding = config.bindingFor(RemoteKey.DOWN),
                config = config,
                modifier = Modifier.weight(1.25f),
                onClick = { selectedKey = RemoteKey.DOWN },
            )
            Spacer(Modifier.weight(1f))
        }

        Spacer(Modifier.height(14.dp))
        SecondaryButton(
            text = "全部恢复默认（保留幅度与时长）",
            onClick = { showResetAllConfirm = true },
            icon = BandBoxIcons.Reset,
            compact = true,
        )
    }

    SectionTitle("当前按键详情")
    BandBoxCard(contentPadding = PaddingValues(0.dp)) {
        RemoteKey.entries.forEachIndexed { idx, key ->
            if (idx > 0) BandBoxDivider(startIndent = 16.dp, endIndent = 16.dp)
            val binding = config.bindingFor(key)
            val action = config.actionById(binding.actionId)
            val subtitle = when (binding.mode) {
                KeyBindingMode.DEFAULT -> "默认 · ${defaultKeyHint(key)}（应用旧反转设置）"
                KeyBindingMode.DISABLED -> "已禁用（A7：点按与体感同时停用）"
                KeyBindingMode.ACTION -> if (action != null) {
                    val confirm = config.effectiveConfirmRequired(binding, action)
                    val confirmText = if (confirm) " · 需确认" else ""
                    "${action.targetSummary()} · ${action.kind.permissionHint}$confirmText"
                } else {
                    "已禁用（原动作已移除）"
                }
            }
            SettingRow(
                title = "${key.label} → ${bindingTitle(key, binding, action)}",
                subtitle = subtitle,
                onClick = { selectedKey = key },
                trailing = {
                    BandBoxIcon(
                        icon = BandBoxIcons.Next,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = palette.textSecondary.copy(alpha = 0.6f),
                    )
                },
            )
        }
    }

    selectedKey?.let { key ->
        KeyBindingPickerDialog(
            key = key,
            binding = config.bindingFor(key),
            config = config,
            onSelectDefault = {
                onResetKey(key)
                selectedKey = null
            },
            onSelectDisabled = {
                onDisableKey(key)
                selectedKey = null
            },
            onSelectAction = { actionId, confirmOverride ->
                onBindKey(key, actionId, confirmOverride)
                selectedKey = null
            },
            onUpdateConfirmOverride = { override ->
                onSetConfirmOverride(key, override)
            },
            onDismiss = { selectedKey = null },
        )
    }

    if (showResetAllConfirm) {
        BandBoxDialog(
            title = "恢复五键默认映射？",
            summary = "上/下/左/右/中将恢复为默认滑动与中心点按；原有滑动幅度、时长与快捷控制卡片均保留不变。",
            onDismissRequest = { showResetAllConfirm = false },
            actions = {
                BandBoxDialogButton(
                    text = "恢复默认",
                    primary = true,
                    onClick = {
                        onResetAllKeys()
                        showResetAllConfirm = false
                    },
                )
                BandBoxDialogButton(text = "取消", onClick = { showResetAllConfirm = false })
            },
        )
    }
}

@Composable
private fun KeyCrossTile(
    key: RemoteKey,
    binding: KeyBinding,
    config: RemoteActionConfigState,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val palette = BandBoxTheme.palette
    val action = config.actionById(binding.actionId)
    val (bg, border, labelColor) = when (binding.mode) {
        KeyBindingMode.DEFAULT -> Triple(palette.surfaceSubtle, palette.cardBorder, palette.textPrimary)
        KeyBindingMode.DISABLED -> Triple(palette.statusDangerContainer, palette.statusDanger.copy(alpha = 0.35f), palette.statusDanger)
        KeyBindingMode.ACTION -> Triple(palette.brandContainer, palette.brandPrimary.copy(alpha = 0.45f), palette.brandPrimary)
    }
    val needsConfirm = binding.mode == KeyBindingMode.ACTION &&
        action != null &&
        config.effectiveConfirmRequired(binding, action)

    Column(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(bg)
            .border(1.dp, border, RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = key.label,
            style = BandBoxTheme.typography.caption.copy(fontSize = 11.sp, fontWeight = FontWeight.Medium),
            color = palette.textSecondary,
        )
        Spacer(Modifier.height(3.dp))
        Text(
            text = bindingTitle(key, binding, action),
            style = BandBoxTheme.typography.body.copy(fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
            color = labelColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
        if (needsConfirm) {
            Spacer(Modifier.height(2.dp))
            Text(
                text = "需确认",
                style = BandBoxTheme.typography.caption.copy(fontSize = 10.sp),
                color = palette.statusWarning,
            )
        }
    }
}

@Composable
private fun KeyBindingPickerDialog(
    key: RemoteKey,
    binding: KeyBinding,
    config: RemoteActionConfigState,
    onSelectDefault: () -> Unit,
    onSelectDisabled: () -> Unit,
    onSelectAction: (actionId: String, confirmOverride: Boolean?) -> Unit,
    onUpdateConfirmOverride: (Boolean?) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = BandBoxTheme.palette
    val currentAction = config.actionById(binding.actionId)
    var riskyPendingAction by remember { mutableStateOf<RemoteAction?>(null) }
    var riskyConfirmOn by remember { mutableStateOf(true) }

    BandBoxDialog(
        title = "配置${key.label}",
        summary = "选择默认动作、禁用（A7）或已配置的快捷动作。点按与体感将同时执行同一绑定。",
        onDismissRequest = onDismiss,
        content = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (riskyPendingAction != null) {
                    val act = riskyPendingAction!!
                    BandBoxCard(
                        cornerRadius = 14.dp,
                        containerColor = palette.statusWarningContainer,
                        borderColor = palette.statusWarning.copy(alpha = 0.4f),
                        contentPadding = PaddingValues(12.dp),
                    ) {
                        Text(
                            text = "误挥风险提示",
                            style = BandBoxTheme.typography.cardTitle,
                            color = palette.statusWarning,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "「${act.name}」涉及锁屏或多步操作。绑定到五键后挥手也可能误触发，建议保留二次确认。",
                            style = BandBoxTheme.typography.caption.copy(fontWeight = FontWeight.Normal),
                            color = palette.textPrimary,
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "执行前需二次确认",
                                style = BandBoxTheme.typography.bodySecondary,
                                color = palette.textPrimary,
                                modifier = Modifier.weight(1f),
                            )
                            Switch(checked = riskyConfirmOn, onCheckedChange = { riskyConfirmOn = it })
                        }
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            BandBoxDialogButton(
                                text = "确认绑定",
                                primary = true,
                                modifier = Modifier.weight(1f),
                                onClick = { onSelectAction(act.id, riskyConfirmOn) },
                            )
                            BandBoxDialogButton(
                                text = "返回",
                                modifier = Modifier.weight(1f),
                                onClick = { riskyPendingAction = null },
                            )
                        }
                    }
                    return@Column
                }

                // 若当前已绑定自定义动作，显示二次确认开关
                if (binding.mode == KeyBindingMode.ACTION && currentAction != null) {
                    val effectiveConfirm = config.effectiveConfirmRequired(binding, currentAction)
                    BandBoxCard(
                        cornerRadius = 14.dp,
                        containerColor = palette.brandContainer.copy(alpha = 0.45f),
                        borderColor = palette.brandPrimary.copy(alpha = 0.35f),
                        contentPadding = PaddingValues(12.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "二次确认保护",
                                    style = BandBoxTheme.typography.body.copy(fontSize = 14.sp, fontWeight = FontWeight.Medium),
                                    color = palette.textPrimary,
                                )
                                Text(
                                    text = "点按与体感触发前均在手环确认",
                                    style = BandBoxTheme.typography.caption,
                                    color = palette.textSecondary,
                                )
                            }
                            Switch(
                                checked = effectiveConfirm,
                                onCheckedChange = { onUpdateConfirmOverride(it) },
                            )
                        }
                    }
                }

                PickerOptionCard(
                    title = "默认（${defaultKeyHint(key)}）",
                    subtitle = "仅默认模式应用旧上下/左右反转设置",
                    selected = binding.mode == KeyBindingMode.DEFAULT,
                    onClick = onSelectDefault,
                )
                PickerOptionCard(
                    title = "禁用该键（A7）",
                    subtitle = "同时停用点按与体感，不删除快捷卡片",
                    selected = binding.mode == KeyBindingMode.DISABLED,
                    danger = true,
                    onClick = onSelectDisabled,
                )

                SectionTitle("绑定到已配置动作")
                config.actions.forEach { act ->
                    val isSelected = binding.mode == KeyBindingMode.ACTION && binding.actionId == act.id
                    val isRisky = act.kind == RemoteActionKind.LOCK_SCREEN ||
                        act.kind == RemoteActionKind.MACRO_REF
                    PickerOptionCard(
                        title = act.name,
                        subtitle = "${act.targetSummary()} · ${act.kind.permissionHint}",
                        badge = if (isRisky) "建议确认" else null,
                        selected = isSelected,
                        onClick = {
                            if (isRisky && !isSelected) {
                                riskyConfirmOn = true
                                riskyPendingAction = act
                            } else {
                                onSelectAction(act.id, null)
                            }
                        },
                    )
                }
            }
        },
        actions = {
            BandBoxDialogButton(text = "关闭", onClick = onDismiss)
        },
    )
}

@Composable
private fun PickerOptionCard(
    title: String,
    subtitle: String,
    selected: Boolean,
    badge: String? = null,
    danger: Boolean = false,
    onClick: () -> Unit,
) {
    val palette = BandBoxTheme.palette
    val bg = when {
        selected && danger -> palette.statusDangerContainer
        selected -> palette.brandContainer
        else -> palette.surfaceSubtle
    }
    val border = when {
        selected && danger -> palette.statusDanger
        selected -> palette.brandPrimary
        else -> palette.cardBorder
    }
    BandBoxCard(
        cornerRadius = 14.dp,
        containerColor = bg,
        borderColor = border,
        borderWidth = if (selected) 1.dp else 0.5.dp,
        contentPadding = PaddingValues(12.dp),
        onClick = onClick,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = title,
                        style = BandBoxTheme.typography.body.copy(fontSize = 14.sp, fontWeight = FontWeight.Medium),
                        color = if (danger && selected) palette.statusDanger else palette.textPrimary,
                    )
                    if (badge != null) {
                        StatusChip(
                            text = badge,
                            color = palette.statusWarning,
                            container = palette.statusWarningContainer,
                        )
                    }
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = BandBoxTheme.typography.caption.copy(fontWeight = FontWeight.Normal),
                    color = palette.textSecondary,
                )
            }
            if (selected) {
                BandBoxIcon(
                    icon = BandBoxIcons.Ok,
                    contentDescription = "已选中",
                    modifier = Modifier.size(18.dp),
                    tint = if (danger) palette.statusDanger else palette.brandPrimary,
                )
            }
        }
    }
}

private fun bindingTitle(key: RemoteKey, binding: KeyBinding, action: RemoteAction?): String =
    when (binding.mode) {
        KeyBindingMode.DEFAULT -> defaultKeyHint(key)
        KeyBindingMode.DISABLED -> "已禁用"
        KeyBindingMode.ACTION -> action?.shortName ?: "已禁用"
    }

private fun defaultKeyHint(key: RemoteKey): String = when (key) {
    RemoteKey.UP -> "上滑"
    RemoteKey.DOWN -> "下滑"
    RemoteKey.LEFT -> "左滑"
    RemoteKey.RIGHT -> "右滑"
    RemoteKey.TAP -> "中心点按"
}
