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
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lkjhg.bandbox.feature.remote.ActionParams
import com.lkjhg.bandbox.feature.remote.ActionReferences
import com.lkjhg.bandbox.feature.remote.GestureEngine
import com.lkjhg.bandbox.feature.remote.GestureMacro
import com.lkjhg.bandbox.feature.remote.LaunchableAppInfo
import com.lkjhg.bandbox.feature.remote.QuickGroup
import com.lkjhg.bandbox.feature.remote.RemoteAction
import com.lkjhg.bandbox.feature.remote.RemoteActionConfigState
import com.lkjhg.bandbox.feature.remote.RemoteActionKind
import com.lkjhg.bandbox.feature.remote.ResolvedQuickCard
import com.lkjhg.bandbox.feature.remote.TorchState
import com.lkjhg.bandbox.ui.components.BandBoxCard
import com.lkjhg.bandbox.ui.components.BandBoxDialog
import com.lkjhg.bandbox.ui.components.BandBoxDialogButton
import com.lkjhg.bandbox.ui.components.BandBoxDivider
import com.lkjhg.bandbox.ui.components.BandBoxIcon
import com.lkjhg.bandbox.ui.components.BandBoxIcons
import com.lkjhg.bandbox.ui.components.BandBoxSegmentedControl
import com.lkjhg.bandbox.ui.components.BandBoxTextField
import com.lkjhg.bandbox.ui.components.PrimaryButton
import com.lkjhg.bandbox.ui.components.SecondaryButton
import com.lkjhg.bandbox.ui.components.SectionTitle
import com.lkjhg.bandbox.ui.components.StatusChip
import com.lkjhg.bandbox.ui.theme.BandBoxTheme
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import kotlin.math.roundToInt

/**
 * 快捷控制管理区：分组筛选、排序、改短名、试运行、新建/编辑 16 项动作与引用安全删除。
 */
@Composable
fun RemoteQuickActionsSection(
    config: RemoteActionConfigState,
    macros: List<GestureMacro>,
    launchableApps: List<LaunchableAppInfo>,
    torchState: TorchState,
    ringtonePlaying: Boolean,
    onRefreshApps: () -> Unit,
    onCreateAction: (
        kind: RemoteActionKind,
        name: String,
        shortName: String,
        group: QuickGroup,
        confirmRequired: Boolean,
        params: ActionParams,
    ) -> Unit,
    onUpdateAction: (RemoteAction) -> Unit,
    onReferencesOf: (String) -> ActionReferences,
    onDeleteAction: (String) -> Unit,
    onMoveCard: (cardId: String, delta: Int) -> Unit,
    onRenameCard: (cardId: String, shortName: String) -> Unit,
    onRemoveCard: (cardId: String) -> Unit,
    onExecuteAction: (actionId: String) -> Unit,
    onStopRingtone: () -> Unit,
    onToggleTorch: () -> Unit,
) {
    val palette = BandBoxTheme.palette
    val groups = QuickGroup.entries
    var groupIndex by remember { mutableIntStateOf(0) }
    val activeGroup = groups[groupIndex]

    var showCreateDialog by remember { mutableStateOf(false) }
    var editingAction by remember { mutableStateOf<RemoteAction?>(null) }
    var renamingCard by remember { mutableStateOf<ResolvedQuickCard?>(null) }
    var pendingDeleteRefs by remember { mutableStateOf<Pair<RemoteAction, ActionReferences>?>(null) }
    var pendingRunAction by remember { mutableStateOf<RemoteAction?>(null) }

    val resolvedCards = remember(config, activeGroup) {
        val byId = config.actions.associateBy { it.id }
        config.cards.mapNotNull { card ->
            if (card.group != activeGroup) return@mapNotNull null
            val act = byId[card.actionId] ?: return@mapNotNull null
            val shortName = card.shortName.trim().ifEmpty { act.watchShortName() }
            ResolvedQuickCard(card, act, shortName)
        }
    }

    // 实时硬件状态快捷条（手电筒 & 找手机提示音）
    BandBoxCard(contentPadding = PaddingValues(12.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            StatusChip(
                text = "手电筒：${torchLabel(torchState)}",
                color = when (torchState) {
                    TorchState.ON -> palette.statusWarning
                    TorchState.OFF -> palette.textSecondary
                    TorchState.UNAVAILABLE -> palette.statusDanger
                    TorchState.UNKNOWN -> palette.textSecondary
                },
                container = when (torchState) {
                    TorchState.ON -> palette.statusWarningContainer
                    TorchState.UNAVAILABLE -> palette.statusDangerContainer
                    else -> palette.surfaceSubtle
                },
                showDot = true,
            )
            Spacer(Modifier.weight(1f))
            SecondaryButton(
                text = if (torchState == TorchState.ON) "关灯" else "开灯",
                onClick = onToggleTorch,
                enabled = torchState != TorchState.UNAVAILABLE,
                fillMaxWidth = false,
                compact = true,
            )
            if (ringtonePlaying) {
                PrimaryButton(
                    text = "停响铃",
                    onClick = onStopRingtone,
                    fillMaxWidth = false,
                    compact = true,
                )
            }
        }
    }

    PrimaryButton(
        text = "新建快捷动作",
        icon = BandBoxIcons.Add,
        onClick = {
            onRefreshApps()
            showCreateDialog = true
        },
    )

    BandBoxSegmentedControl(
        labels = listOf("常用", "媒体", "工具", "应用/组合"),
        selectedIndex = groupIndex,
        onSelect = { groupIndex = it },
        height = 38.dp,
    )

    SectionTitle("${activeGroup.label}（${resolvedCards.size} 张）")
    if (resolvedCards.isEmpty()) {
        BandBoxCard(contentPadding = PaddingValues(16.dp)) {
            Text(
                text = "该分组暂无快捷卡片，点击上方「新建快捷动作」添加。",
                style = BandBoxTheme.typography.bodySecondary,
                color = palette.textSecondary,
            )
        }
    } else {
        resolvedCards.forEachIndexed { idx, item ->
            val act = item.action
            BandBoxCard(contentPadding = PaddingValues(14.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = item.effectiveShortName,
                                style = BandBoxTheme.typography.cardTitle,
                                color = palette.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            StatusChip(
                                text = act.kind.label,
                                color = palette.brandPrimary,
                                container = palette.brandContainer,
                            )
                            if (act.confirmRequired) {
                                StatusChip(
                                    text = "需确认",
                                    color = palette.statusWarning,
                                    container = palette.statusWarningContainer,
                                )
                            }
                        }
                        Spacer(Modifier.height(3.dp))
                        Text(
                            text = "${act.targetSummary()} · ${act.kind.permissionHint}",
                            style = BandBoxTheme.typography.caption.copy(fontWeight = FontWeight.Normal),
                            color = palette.textSecondary,
                        )
                    }
                    SecondaryButton(
                        text = if (act.kind == RemoteActionKind.RINGTONE_TOGGLE && ringtonePlaying) "停止" else "运行",
                        onClick = {
                            if (act.kind == RemoteActionKind.RINGTONE_TOGGLE && ringtonePlaying) {
                                onStopRingtone()
                            } else if (act.confirmRequired) {
                                pendingRunAction = act
                            } else {
                                onExecuteAction(act.id)
                            }
                        },
                        fillMaxWidth = false,
                        compact = true,
                        tonal = true,
                    )
                }
                Spacer(Modifier.height(10.dp))
                BandBoxDivider()
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MiniActionPill(
                        label = "上移",
                        enabled = idx > 0,
                        onClick = { onMoveCard(item.card.id, -1) },
                    )
                    MiniActionPill(
                        label = "下移",
                        enabled = idx < resolvedCards.lastIndex,
                        onClick = { onMoveCard(item.card.id, 1) },
                    )
                    MiniActionPill(label = "短名", onClick = { renamingCard = item })
                    MiniActionPill(
                        label = "编辑",
                        onClick = {
                            onRefreshApps()
                            editingAction = act
                        },
                    )
                    MiniActionPill(
                        label = "移出",
                        onClick = { onRemoveCard(item.card.id) },
                    )
                    Spacer(Modifier.weight(1f))
                    MiniActionPill(
                        label = "删除动作",
                        danger = true,
                        onClick = {
                            pendingDeleteRefs = act to onReferencesOf(act.id)
                        },
                    )
                }
            }
        }
    }

    if (showCreateDialog) {
        ActionEditorDialog(
            initial = null,
            defaultGroup = activeGroup,
            macros = macros,
            launchableApps = launchableApps,
            onRefreshApps = onRefreshApps,
            onSave = { kind, name, shortName, group, confirm, params ->
                onCreateAction(kind, name, shortName, group, confirm, params)
                showCreateDialog = false
            },
            onDismiss = { showCreateDialog = false },
        )
    }

    editingAction?.let { existing ->
        ActionEditorDialog(
            initial = existing,
            defaultGroup = existing.group,
            macros = macros,
            launchableApps = launchableApps,
            onRefreshApps = onRefreshApps,
            onSave = { _, name, shortName, group, confirm, params ->
                onUpdateAction(
                    existing.copy(
                        name = name,
                        shortName = shortName,
                        group = group,
                        confirmRequired = confirm,
                        params = params,
                    ),
                )
                editingAction = null
            },
            onDismiss = { editingAction = null },
        )
    }

    renamingCard?.let { item ->
        var shortName by remember(item.card.id) { mutableStateOf(item.effectiveShortName) }
        BandBoxDialog(
            title = "修改卡片短名称",
            summary = "手环快捷控制仅展示短名称（最多 ${RemoteAction.MAX_SHORT_NAME_CHARS} 字）。",
            onDismissRequest = { renamingCard = null },
            content = {
                BandBoxTextField(
                    value = shortName,
                    onValueChange = { shortName = it.take(RemoteAction.MAX_SHORT_NAME_CHARS) },
                    label = "短名称",
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            actions = {
                BandBoxDialogButton(
                    text = "保存",
                    primary = true,
                    enabled = shortName.isNotBlank(),
                    onClick = {
                        onRenameCard(item.card.id, shortName)
                        renamingCard = null
                    },
                )
                BandBoxDialogButton(text = "取消", onClick = { renamingCard = null })
            },
        )
    }

    pendingDeleteRefs?.let { (act, refs) ->
        val keyList = if (refs.boundKeys.isEmpty()) "无" else refs.boundKeys.joinToString("、") { it.label }
        val cardList = if (refs.cards.isEmpty()) "无" else "${refs.cards.size} 张（${refs.cards.joinToString("、") { it.group.label }}）"
        BandBoxDialog(
            title = "确认删除动作「${act.name}」？",
            summary = "以下引用将被同步处理，受影响的按键将置为「已禁用」，不会自动退回默认滑动：\n• 绑定按键：$keyList\n• 快捷卡片：$cardList",
            onDismissRequest = { pendingDeleteRefs = null },
            actions = {
                BandBoxDialogButton(
                    text = "删除并禁用受影响按键",
                    danger = true,
                    onClick = {
                        onDeleteAction(act.id)
                        pendingDeleteRefs = null
                    },
                )
                BandBoxDialogButton(text = "取消", onClick = { pendingDeleteRefs = null })
            },
        )
    }

    pendingRunAction?.let { act ->
        BandBoxDialog(
            title = "确认执行「${act.name}」？",
            summary = "目标：${act.targetSummary()}。该操作默认开启二次确认。",
            onDismissRequest = { pendingRunAction = null },
            actions = {
                BandBoxDialogButton(
                    text = "确认执行",
                    primary = true,
                    onClick = {
                        onExecuteAction(act.id)
                        pendingRunAction = null
                    },
                )
                BandBoxDialogButton(text = "取消", onClick = { pendingRunAction = null })
            },
        )
    }
}

@Composable
private fun ActionEditorDialog(
    initial: RemoteAction?,
    defaultGroup: QuickGroup,
    macros: List<GestureMacro>,
    launchableApps: List<LaunchableAppInfo>,
    onRefreshApps: () -> Unit,
    onSave: (
        kind: RemoteActionKind,
        name: String,
        shortName: String,
        group: QuickGroup,
        confirmRequired: Boolean,
        params: ActionParams,
    ) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = BandBoxTheme.palette
    val isEdit = initial != null

    var kind by remember(initial?.id) { mutableStateOf(initial?.kind ?: RemoteActionKind.TAP_PRESET) }
    var name by remember(initial?.id) { mutableStateOf(initial?.name ?: kind.label) }
    var shortName by remember(initial?.id) { mutableStateOf(initial?.shortName ?: kind.label) }
    var group by remember(initial?.id) { mutableStateOf(initial?.group ?: defaultGroup) }
    var confirmRequired by remember(initial?.id) {
        mutableStateOf(initial?.confirmRequired ?: kind.defaultConfirmRequired)
    }

    // 动作参数
    var nx by remember(initial?.id) { mutableFloatStateOf(initial?.params?.nx ?: 0.5f) }
    var ny by remember(initial?.id) { mutableFloatStateOf(initial?.params?.ny ?: 0.5f) }
    var endNx by remember(initial?.id) {
        mutableFloatStateOf(initial?.params?.points?.lastOrNull()?.nx ?: 0.5f)
    }
    var endNy by remember(initial?.id) {
        mutableFloatStateOf(initial?.params?.points?.lastOrNull()?.ny ?: 0.25f)
    }
    var drag by remember(initial?.id) { mutableStateOf(initial?.params?.drag ?: false) }
    var holdMs by remember(initial?.id) {
        mutableIntStateOf((initial?.params?.holdMs ?: GestureEngine.DEFAULT_LONG_PRESS_MS).toInt())
    }
    var durationMs by remember(initial?.id) {
        mutableIntStateOf((initial?.params?.durationMs ?: 260L).toInt())
    }
    var zoomIn by remember(initial?.id) { mutableStateOf(initial?.params?.zoomIn ?: true) }
    var scale by remember(initial?.id) { mutableFloatStateOf(initial?.params?.scale ?: GestureEngine.DEFAULT_PINCH_SCALE) }
    var selectedPkg by remember(initial?.id) { mutableStateOf(initial?.params?.packageName.orEmpty()) }
    var selectedAppLabel by remember(initial?.id) { mutableStateOf(initial?.params?.appLabel.orEmpty()) }
    var autoStopSec by remember(initial?.id) {
        mutableIntStateOf(initial?.params?.autoStopSeconds ?: ActionParams.DEFAULT_RINGTONE_AUTO_STOP_SEC)
    }
    var selectedMacroId by remember(initial?.id) { mutableStateOf(initial?.params?.macroId.orEmpty()) }
    var selectedMacroName by remember(initial?.id) { mutableStateOf(initial?.params?.macroName.orEmpty()) }
    var appFilter by remember { mutableStateOf("") }
    var errorText by remember { mutableStateOf<String?>(null) }

    BandBoxDialog(
        title = if (isEdit) "编辑动作" else "新建快捷动作",
        summary = kind.permissionHint,
        onDismissRequest = onDismiss,
        content = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (!isEdit) {
                    Text(
                        text = "选择动作类型（16 项首版范围）",
                        style = BandBoxTheme.typography.caption,
                        color = palette.textSecondary,
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        val selectableKinds = if (REMOTE_MACRO_UI_ENABLED) {
                            RemoteActionKind.entries
                        } else {
                            RemoteActionKind.entries.filter { it != RemoteActionKind.MACRO_REF }
                        }
                        selectableKinds.chunked(3).forEach { row ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                row.forEach { k ->
                                    val active = k == kind
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(if (active) palette.brandPrimary else palette.surfaceSubtle)
                                            .clickable {
                                                kind = k
                                                name = k.label
                                                shortName = k.label.take(RemoteAction.MAX_SHORT_NAME_CHARS)
                                                group = k.defaultGroup
                                                confirmRequired = k.defaultConfirmRequired
                                                errorText = null
                                            }
                                            .padding(horizontal = 4.dp, vertical = 7.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = k.label,
                                            style = BandBoxTheme.typography.caption.copy(
                                                fontSize = 11.sp,
                                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                            ),
                                            color = if (active) Color.White else palette.textPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                    }
                }

                BandBoxTextField(
                    value = name,
                    onValueChange = { name = it.take(24) },
                    label = "动作名称",
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                BandBoxTextField(
                    value = shortName,
                    onValueChange = { shortName = it.take(RemoteAction.MAX_SHORT_NAME_CHARS) },
                    label = "手环短名称（最多 ${RemoteAction.MAX_SHORT_NAME_CHARS} 字）",
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    QuickGroup.entries.forEach { g ->
                        val active = g == group
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (active) palette.brandContainer else palette.surfaceSubtle)
                                .border(
                                    width = if (active) 1.dp else 0.5.dp,
                                    color = if (active) palette.brandPrimary else palette.cardBorder,
                                    shape = RoundedCornerShape(10.dp),
                                )
                                .clickable { group = g }
                                .padding(vertical = 6.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = g.label,
                                style = BandBoxTheme.typography.caption.copy(fontSize = 11.sp),
                                color = if (active) palette.brandPrimary else palette.textSecondary,
                                maxLines = 1,
                            )
                        }
                    }
                }

                // 参数编辑区
                when (kind) {
                    RemoteActionKind.TAP_PRESET,
                    RemoteActionKind.DOUBLE_TAP_PRESET,
                    RemoteActionKind.LONG_PRESS_PRESET,
                    -> {
                        NormalizedSlider("横坐标 X", nx) { nx = it }
                        NormalizedSlider("纵坐标 Y", ny) { ny = it }
                        if (kind == RemoteActionKind.LONG_PRESS_PRESET) {
                            IntSlider("长按停留 (ms)", holdMs, 450..2000) { holdMs = it }
                        }
                    }
                    RemoteActionKind.SWIPE_PRESET -> {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "拖动模式（起点停留）",
                                style = BandBoxTheme.typography.bodySecondary,
                                color = palette.textPrimary,
                                modifier = Modifier.weight(1f),
                            )
                            Switch(checked = drag, onCheckedChange = { drag = it })
                        }
                        NormalizedSlider("起点 X", nx) { nx = it }
                        NormalizedSlider("起点 Y", ny) { ny = it }
                        NormalizedSlider("终点 X", endNx) { endNx = it }
                        NormalizedSlider("终点 Y", endNy) { endNy = it }
                        IntSlider("滑动时长 (ms)", durationMs, 120..1200) { durationMs = it }
                        if (drag) {
                            IntSlider("起点停留 (ms)", holdMs, 200..1500) { holdMs = it }
                        }
                    }
                    RemoteActionKind.PINCH_PRESET -> {
                        BandBoxSegmentedControl(
                            labels = listOf("双指放大", "双指缩小"),
                            selectedIndex = if (zoomIn) 0 else 1,
                            onSelect = { zoomIn = it == 0 },
                            height = 34.dp,
                        )
                        NormalizedSlider("中心点 X", nx) { nx = it }
                        NormalizedSlider("中心点 Y", ny) { ny = it }
                        NormalizedSlider("缩放幅度", (scale - 1.1f) / 1.9f, displayText = String.format("%.2f×", scale)) {
                            scale = (1.1f + it * 1.9f).coerceIn(1.1f, 3.0f)
                        }
                        IntSlider("缩放时长 (ms)", durationMs, 160..1000) { durationMs = it }
                    }
                    RemoteActionKind.LAUNCH_APP -> {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = if (selectedAppLabel.isNotBlank()) "已选：$selectedAppLabel" else "请选择可启动应用",
                                style = BandBoxTheme.typography.bodySecondary,
                                color = palette.textPrimary,
                                modifier = Modifier.weight(1f),
                            )
                            MiniActionPill(label = "刷新", onClick = onRefreshApps)
                        }
                        BandBoxTextField(
                            value = appFilter,
                            onValueChange = { appFilter = it },
                            placeholder = "筛选应用名或包名",
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        val filtered = launchableApps.filter {
                            appFilter.isBlank() ||
                                it.label.contains(appFilter, ignoreCase = true) ||
                                it.packageName.contains(appFilter, ignoreCase = true)
                        }.take(20)
                        if (filtered.isEmpty()) {
                            Text(
                                text = "未查询到可启动应用（需 Android 11+ `<queries>` 已生效）。",
                                style = BandBoxTheme.typography.caption,
                                color = palette.textSecondary,
                            )
                        } else {
                            filtered.forEach { app ->
                                val active = app.packageName == selectedPkg
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(if (active) palette.brandContainer else palette.surfaceSubtle)
                                        .clickable {
                                            selectedPkg = app.packageName
                                            selectedAppLabel = app.label
                                            if (name == kind.label || name.isBlank()) name = app.label
                                            shortName = app.label.take(RemoteAction.MAX_SHORT_NAME_CHARS)
                                            errorText = null
                                        }
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = app.label,
                                        style = BandBoxTheme.typography.bodySecondary,
                                        color = if (active) palette.brandPrimary else palette.textPrimary,
                                        modifier = Modifier.weight(1f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (active) {
                                        BandBoxIcon(
                                            icon = BandBoxIcons.Ok,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp),
                                            tint = palette.brandPrimary,
                                        )
                                    }
                                }
                            }
                        }
                    }
                    RemoteActionKind.RINGTONE_TOGGLE -> {
                        IntSlider(
                            label = "自动停止 (秒)",
                            value = autoStopSec,
                            range = ActionParams.MIN_RINGTONE_AUTO_STOP_SEC..ActionParams.MAX_RINGTONE_AUTO_STOP_SEC,
                        ) { autoStopSec = it }
                    }
                    RemoteActionKind.VIBRATE -> {
                        IntSlider("振动时长 (ms)", durationMs.coerceIn(50, 2000), 50..2000) { durationMs = it }
                    }
                    RemoteActionKind.MACRO_REF -> {
                        if (macros.isEmpty()) {
                            Text(
                                text = "还没有已保存的组合手势，请先到「组合手势」标签录制并保存。",
                                style = BandBoxTheme.typography.caption,
                                color = palette.statusWarning,
                            )
                        } else {
                            macros.forEach { m ->
                                val active = m.id == selectedMacroId
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(if (active) palette.brandContainer else palette.surfaceSubtle)
                                        .clickable {
                                            selectedMacroId = m.id
                                            selectedMacroName = m.name
                                            name = m.name
                                            shortName = m.name.take(RemoteAction.MAX_SHORT_NAME_CHARS)
                                            errorText = null
                                        }
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "${m.name}（${m.stepCount}步）",
                                        style = BandBoxTheme.typography.bodySecondary,
                                        color = if (active) palette.brandPrimary else palette.textPrimary,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (active) {
                                        BandBoxIcon(
                                            icon = BandBoxIcons.Ok,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp),
                                            tint = palette.brandPrimary,
                                        )
                                    }
                                }
                            }
                        }
                    }
                    else -> Unit
                }

                // 二次确认开关
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "执行前需二次确认",
                            style = BandBoxTheme.typography.bodySecondary,
                            color = palette.textPrimary,
                        )
                        Text(
                            text = if (kind == RemoteActionKind.LOCK_SCREEN || kind == RemoteActionKind.MACRO_REF) {
                                "高风险或多步操作默认开启"
                            } else {
                                "开启后手环显示动作名与目标"
                            },
                            style = BandBoxTheme.typography.caption,
                            color = palette.textSecondary,
                        )
                    }
                    Switch(checked = confirmRequired, onCheckedChange = { confirmRequired = it })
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
                text = if (isEdit) "保存修改" else "创建",
                primary = true,
                onClick = {
                    if (kind == RemoteActionKind.LAUNCH_APP && selectedPkg.isBlank()) {
                        errorText = "请先选择一个可启动应用"
                        return@BandBoxDialogButton
                    }
                    if (kind == RemoteActionKind.MACRO_REF && selectedMacroId.isBlank()) {
                        errorText = "请先选择一个已保存的组合手势"
                        return@BandBoxDialogButton
                    }
                    val params = ActionParams(
                        nx = nx.coerceIn(0f, 1f),
                        ny = ny.coerceIn(0f, 1f),
                        durationMs = when (kind) {
                            RemoteActionKind.SWIPE_PRESET,
                            RemoteActionKind.PINCH_PRESET,
                            RemoteActionKind.VIBRATE,
                            -> durationMs.toLong()
                            else -> null
                        },
                        holdMs = when (kind) {
                            RemoteActionKind.LONG_PRESS_PRESET -> holdMs.toLong()
                            RemoteActionKind.SWIPE_PRESET -> if (drag) holdMs.toLong() else null
                            else -> null
                        },
                        drag = drag,
                        points = if (kind == RemoteActionKind.SWIPE_PRESET) {
                            listOf(
                                GestureEngine.NormalizedPoint(nx.coerceIn(0f, 1f), ny.coerceIn(0f, 1f), 0L),
                                GestureEngine.NormalizedPoint(
                                    endNx.coerceIn(0f, 1f),
                                    endNy.coerceIn(0f, 1f),
                                    durationMs.toLong(),
                                ),
                            )
                        } else {
                            emptyList()
                        },
                        zoomIn = zoomIn,
                        scale = scale.coerceIn(1.1f, 3.0f),
                        packageName = selectedPkg,
                        appLabel = selectedAppLabel,
                        autoStopSeconds = autoStopSec.coerceIn(
                            ActionParams.MIN_RINGTONE_AUTO_STOP_SEC,
                            ActionParams.MAX_RINGTONE_AUTO_STOP_SEC,
                        ),
                        macroId = selectedMacroId,
                        macroName = selectedMacroName,
                    )
                    onSave(
                        kind,
                        name.trim().ifEmpty { kind.label },
                        shortName.trim().ifEmpty { name.trim().ifEmpty { kind.label } },
                        group,
                        confirmRequired,
                        params,
                    )
                },
            )
            BandBoxDialogButton(text = "取消", onClick = onDismiss)
        },
    )
}

@Composable
private fun NormalizedSlider(
    label: String,
    value: Float,
    displayText: String = "${(value.coerceIn(0f, 1f) * 100f).roundToInt()}%",
    onValue: (Float) -> Unit,
) {
    val palette = BandBoxTheme.palette
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = label,
                style = BandBoxTheme.typography.caption,
                color = palette.textSecondary,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = displayText,
                style = BandBoxTheme.typography.caption.copy(fontWeight = FontWeight.SemiBold),
                color = palette.brandPrimary,
            )
        }
        Spacer(Modifier.height(4.dp))
        Slider(
            value = value.coerceIn(0f, 1f),
            onValueChange = onValue,
            valueRange = 0f..1f,
            height = 20.dp,
        )
    }
}

@Composable
private fun IntSlider(
    label: String,
    value: Int,
    range: IntRange,
    onValue: (Int) -> Unit,
) {
    val palette = BandBoxTheme.palette
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = label,
                style = BandBoxTheme.typography.caption,
                color = palette.textSecondary,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = value.toString(),
                style = BandBoxTheme.typography.caption.copy(fontWeight = FontWeight.SemiBold),
                color = palette.brandPrimary,
            )
        }
        Spacer(Modifier.height(4.dp))
        Slider(
            value = value.coerceIn(range.first, range.last).toFloat(),
            onValueChange = { onValue(it.roundToInt().coerceIn(range.first, range.last)) },
            valueRange = range.first.toFloat()..range.last.toFloat(),
            height = 20.dp,
        )
    }
}

@Composable
internal fun MiniActionPill(
    label: String,
    enabled: Boolean = true,
    danger: Boolean = false,
    onClick: () -> Unit,
) {
    val palette = BandBoxTheme.palette
    val textColor = when {
        !enabled -> palette.textSecondary.copy(alpha = 0.4f)
        danger -> palette.statusDanger
        else -> palette.textPrimary
    }
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (danger) palette.statusDangerContainer else palette.surfaceSubtle)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 5.dp),
    ) {
        Text(
            text = label,
            style = BandBoxTheme.typography.caption.copy(fontSize = 11.sp, fontWeight = FontWeight.Medium),
            color = textColor,
        )
    }
}

private fun torchLabel(state: TorchState): String = when (state) {
    TorchState.ON -> "已开启"
    TorchState.OFF -> "已关闭"
    TorchState.UNAVAILABLE -> "不可用"
    TorchState.UNKNOWN -> "未知"
}
