package com.lkjhg.bandbox.ui.remote

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.lkjhg.bandbox.core.di.AppContainer
import com.lkjhg.bandbox.feature.remote.GestureRecorder
import com.lkjhg.bandbox.feature.remote.RemotePrefsState
import com.lkjhg.bandbox.feature.remote.RemoteViewModel
import com.lkjhg.bandbox.ui.components.BandBoxCard
import com.lkjhg.bandbox.ui.components.BandBoxDivider
import com.lkjhg.bandbox.ui.components.BandBoxIcons
import com.lkjhg.bandbox.ui.components.BandBoxSegmentedControl
import com.lkjhg.bandbox.ui.components.ConnectionStatusUi
import com.lkjhg.bandbox.ui.components.IconTile
import com.lkjhg.bandbox.ui.components.PageScaffold
import com.lkjhg.bandbox.ui.components.PrimaryButton
import com.lkjhg.bandbox.ui.components.SecondaryButton
import com.lkjhg.bandbox.ui.components.SectionTitle
import com.lkjhg.bandbox.ui.components.SettingRow
import com.lkjhg.bandbox.ui.components.StatusChip
import com.lkjhg.bandbox.ui.components.rememberKeepAliveHandler
import com.lkjhg.bandbox.ui.theme.BandBoxTheme
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import kotlin.math.roundToInt

/**
 * 组合手势界面入口临时屏蔽开关。
 *
 * false 时从手机遥控界面隐藏组合手势标签、直通录制测试与快捷动作类型中的「组合手势」入口；
 * 底层录制、存储、回放与协议代码保持不变。
 */
internal const val REMOTE_MACRO_UI_ENABLED = false

/**
 * 手机遥控主界面（原「五键翻页器」升级）。
 *
 * 顶部固定分段栏拆分为四个清晰模块：
 * - 状态与设置：无障碍/连接/心跳/锁屏策略/停止任务/标定入口/默认手势参数
 * - 五键配置：[RemoteBindingsSection]
 * - 快捷控制：[RemoteQuickActionsSection]
 * - 组合手势：[RemoteMacrosSection] + [RemoteMacroEditorDialog]（入口当前暂时屏蔽）
 */
@Composable
fun RemoteScreen(
    onBack: () -> Unit,
    onOpenCalibration: () -> Unit = {},
    onOpenTouchTest: () -> Unit = {},
) {
    val palette = BandBoxTheme.palette
    val vm: RemoteViewModel = viewModel()

    val prefs by vm.prefsState.collectAsStateWithLifecycle()
    val config by vm.configState.collectAsStateWithLifecycle()
    val macros by vm.macros.collectAsStateWithLifecycle()
    val recorderSnapshot by vm.recorderSnapshot.collectAsStateWithLifecycle()
    val torchState by vm.torchState.collectAsStateWithLifecycle()
    val ringtonePlaying by vm.ringtonePlaying.collectAsStateWithLifecycle()
    val activeRunId by vm.activeRunId.collectAsStateWithLifecycle()
    val lastStatusNote by vm.lastStatusNote.collectAsStateWithLifecycle()
    val a11yEnabled by vm.a11yEnabled.collectAsStateWithLifecycle()
    val screenOn by vm.screenOn.collectAsStateWithLifecycle()
    val launchableApps by vm.launchableApps.collectAsStateWithLifecycle()
    val feedback by vm.feedbackMessage.collectAsStateWithLifecycle()
    val editingMacroId by vm.editingMacroId.collectAsStateWithLifecycle()
    val editingDraft by vm.editingDraft.collectAsStateWithLifecycle()

    val connection by vm.connection.collectAsStateWithLifecycle()
    val device by vm.device.collectAsStateWithLifecycle()
    val heartbeat by vm.heartbeat.collectAsStateWithLifecycle()
    val failureReason by vm.failureReason.collectAsStateWithLifecycle()
    val reconnectAttempt by vm.reconnectAttempt.collectAsStateWithLifecycle()
    val reconnectExhausted by vm.reconnectExhausted.collectAsStateWithLifecycle()
    val keepAlive by AppContainer.keepAlive.running.collectAsStateWithLifecycle()
    val toggleKeepAlive = rememberKeepAliveHandler()

    var tabIndex by rememberSaveable { mutableIntStateOf(0) }
    val overlayAvailability = vm.overlayAvailability()
    val tabLabels = if (REMOTE_MACRO_UI_ENABLED) {
        listOf("状态", "五键配置", "快捷控制", "组合手势")
    } else {
        listOf("状态", "五键配置", "快捷控制")
    }
    val safeTabIndex = tabIndex.coerceAtMost(tabLabels.lastIndex)

    PageScaffold(
        title = "手机遥控",
        onBack = onBack,
        header = {
            BandBoxSegmentedControl(
                labels = tabLabels,
                selectedIndex = safeTabIndex,
                onSelect = { tabIndex = it },
                height = 38.dp,
            )
            if (activeRunId.isNotEmpty() || ringtonePlaying) {
                BandBoxCard(
                    cornerRadius = 14.dp,
                    containerColor = palette.statusWarningContainer,
                    borderColor = palette.statusWarning.copy(alpha = 0.4f),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = when {
                                activeRunId.isNotEmpty() && ringtonePlaying -> "任务执行中且提示音播放中"
                                activeRunId.isNotEmpty() -> "正在执行遥控任务"
                                else -> "找手机提示音播放中"
                            },
                            style = BandBoxTheme.typography.caption.copy(fontWeight = FontWeight.SemiBold),
                            color = palette.statusWarning,
                            modifier = Modifier.weight(1f),
                        )
                        SecondaryButton(
                            text = "停止",
                            onClick = vm::stopActiveRun,
                            fillMaxWidth = false,
                            compact = true,
                        )
                    }
                }
            }
        },
    ) {
        if (!feedback.isNullOrBlank()) {
            BandBoxCard(
                cornerRadius = 14.dp,
                containerColor = palette.statusInfoContainer,
                borderColor = palette.statusInfoBorder,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                onClick = vm::clearFeedback,
            ) {
                Text(
                    text = feedback!!,
                    style = BandBoxTheme.typography.caption.copy(fontWeight = FontWeight.Normal),
                    color = palette.statusInfo,
                )
            }
        }

        when (safeTabIndex) {
            0 -> RemoteStatusTab(
                prefs = prefs,
                allowMediaAndRingOnLockScreen = config.allowMediaAndRingOnLockScreen,
                a11yEnabled = a11yEnabled,
                screenOn = screenOn,
                keepAlive = keepAlive,
                activeRunId = activeRunId,
                lastStatusNote = lastStatusNote,
                connectionSubtitle = ConnectionStatusUi.subtitle(
                    device,
                    connection,
                    reconnectAttempt,
                    failureReason,
                    reconnectExhausted,
                ),
                heartbeatSubtitle = ConnectionStatusUi.heartbeatSubtitle(heartbeat, connection),
                onOpenAccessibilitySettings = vm::openAccessibilitySettings,
                onToggleKeepAlive = toggleKeepAlive,
                onToggleLockPolicy = vm::setAllowMediaAndRingOnLockScreen,
                onStopActiveRun = vm::stopActiveRun,
                onOpenCalibration = onOpenCalibration,
                onOpenTouchTest = onOpenTouchTest,
                onAmplitude = vm::setAmplitudePercent,
                onDuration = vm::setDurationMs,
                onInvertVertical = vm::setInvertVertical,
                onInvertHorizontal = vm::setInvertHorizontal,
            )
            1 -> RemoteBindingsSection(
                config = config,
                onBindKey = vm::bindKeyToAction,
                onSetConfirmOverride = vm::setKeyConfirmOverride,
                onDisableKey = vm::disableKey,
                onResetKey = vm::resetKeyToDefault,
                onResetAllKeys = vm::resetAllKeysToDefault,
            )
            2 -> RemoteQuickActionsSection(
                config = config,
                macros = macros,
                launchableApps = launchableApps,
                torchState = torchState,
                ringtonePlaying = ringtonePlaying,
                onRefreshApps = vm::refreshLaunchableApps,
                onCreateAction = { kind, name, shortName, group, confirm, params ->
                    vm.createAction(kind, name, shortName, group, confirm, params)
                },
                onUpdateAction = vm::updateAction,
                onReferencesOf = vm::referencesOf,
                onDeleteAction = { vm.deleteAction(it) },
                onMoveCard = vm::moveCard,
                onRenameCard = vm::renameCard,
                onRemoveCard = vm::removeCard,
                onExecuteAction = { vm.executeAction(it, confirmed = true) },
                onStopRingtone = vm::stopRingtone,
                onToggleTorch = vm::toggleTorch,
            )
            else -> if (REMOTE_MACRO_UI_ENABLED) {
                RemoteMacrosSection(
                    macros = macros,
                    recorderSnapshot = recorderSnapshot,
                    overlayAvailability = overlayAvailability,
                    activeRunId = activeRunId,
                    onOpenTouchTest = onOpenTouchTest,
                    onOpenAccessibilitySettings = vm::openAccessibilitySettings,
                    onOpenOverlaySettings = vm::openOverlaySettings,
                    onPlayMacro = vm::playMacro,
                    onStopActiveRun = vm::stopActiveRun,
                    onEditMacro = vm::startEditExistingMacro,
                    onRenameMacro = vm::renameMacro,
                    onAddMacroToQuick = vm::addMacroToQuick,
                    onReferencesOfMacro = vm::referencesOfMacro,
                    onDeleteMacro = vm::deleteMacro,
                    onResetAbort = vm::resetRecorderAbort,
                )
            }
        }
    }

    // 编辑已有组合手势，或刚从直通测试页停止录制返回时的草稿编辑器（入口屏蔽时不展示）
    if (REMOTE_MACRO_UI_ENABLED) {
        val dialogDraft = editingDraft ?: recorderSnapshot.draft.takeIf {
            recorderSnapshot.state == GestureRecorder.RecorderState.REVIEWING
        }
        if (dialogDraft != null) {
            RemoteMacroEditorDialog(
                draft = dialogDraft,
                initialName = dialogDraft.suggestedName,
                isEditingExisting = editingMacroId != null,
                onUpdateDraft = vm::updateEditingDraft,
                onSave = { name -> vm.saveDraft(name) },
                onDismiss = vm::dismissDraftEditor,
            )
        }
    }
}

@Composable
private fun RemoteStatusTab(
    prefs: RemotePrefsState,
    allowMediaAndRingOnLockScreen: Boolean,
    a11yEnabled: Boolean,
    screenOn: Boolean,
    keepAlive: Boolean,
    activeRunId: String,
    lastStatusNote: String,
    connectionSubtitle: String,
    heartbeatSubtitle: String,
    onOpenAccessibilitySettings: () -> Unit,
    onToggleKeepAlive: (Boolean) -> Unit,
    onToggleLockPolicy: (Boolean) -> Unit,
    onStopActiveRun: () -> Unit,
    onOpenCalibration: () -> Unit,
    onOpenTouchTest: () -> Unit,
    onAmplitude: (Int) -> Unit,
    onDuration: (Int?) -> Unit,
    onInvertVertical: (Boolean) -> Unit,
    onInvertHorizontal: (Boolean) -> Unit,
) {
    val palette = BandBoxTheme.palette

    BandBoxCard {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.fillMaxWidth(),
        ) {
            IconTile(
                icon = BandBoxIcons.Remote,
                contentDescription = null,
                container = palette.surfaceSubtle,
                tint = if (a11yEnabled) palette.statusConnected else palette.textSecondary,
                size = 56.dp,
                iconSize = 32.dp,
            )
            Spacer(Modifier.height(12.dp))
            Text(
                text = if (a11yEnabled) "无障碍服务已开启" else "无障碍服务未开启",
                style = BandBoxTheme.typography.cardTitle,
                color = palette.textPrimary,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "仅注入手势与系统动作，不读取任何屏幕或窗口内容",
                style = BandBoxTheme.typography.caption.copy(fontWeight = FontWeight.Normal),
                color = palette.textSecondary,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(8.dp))
            StatusChip(
                text = if (a11yEnabled) "可遥控" else "未开启",
                color = if (a11yEnabled) palette.statusConnected else palette.textSecondary,
                container = if (a11yEnabled) {
                    palette.statusConnectedContainer
                } else {
                    palette.surfaceSubtle
                },
                showDot = true,
            )
        }
    }

    if (!a11yEnabled) {
        PrimaryButton(
            text = "开启无障碍服务",
            onClick = onOpenAccessibilitySettings,
            icon = BandBoxIcons.Remote,
        )
    }

    if (activeRunId.isNotEmpty()) {
        PrimaryButton(
            text = "停止当前执行任务",
            onClick = onStopActiveRun,
            icon = BandBoxIcons.Close,
        )
    }

    BandBoxCard(contentPadding = PaddingValues(0.dp)) {
        SettingRow(title = "手环连接", subtitle = connectionSubtitle)
        BandBoxDivider(startIndent = 16.dp, endIndent = 16.dp)
        SettingRow(title = "连接心跳", subtitle = heartbeatSubtitle)
        BandBoxDivider(startIndent = 16.dp, endIndent = 16.dp)
        SettingRow(
            title = "手机屏幕",
            subtitle = if (screenOn) "已亮屏且未锁屏" else "已息屏 / 锁屏",
        )
        if (lastStatusNote.isNotBlank()) {
            BandBoxDivider(startIndent = 16.dp, endIndent = 16.dp)
            SettingRow(title = "最近状态", subtitle = lastStatusNote)
        }
        BandBoxDivider(startIndent = 16.dp, endIndent = 16.dp)
        SettingRow(
            title = "后台保活服务",
            subtitle = if (keepAlive) "后台常驻运行中" else "已关闭",
            trailing = {
                Switch(checked = keepAlive, onCheckedChange = onToggleKeepAlive)
            },
        )
        BandBoxDivider(startIndent = 16.dp, endIndent = 16.dp)
        SettingRow(
            title = "锁屏放行媒体与找手机",
            subtitle = "默认关闭（拦截全部）。开启后仅允许媒体键/音量与提示音；触控、回放与应用跳转永不穿越锁屏。",
            trailing = {
                Switch(
                    checked = allowMediaAndRingOnLockScreen,
                    onCheckedChange = onToggleLockPolicy,
                )
            },
        )
    }

    SectionTitle("标定与验证")
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SecondaryButton(
            text = "全屏标定测试",
            onClick = onOpenCalibration,
            icon = BandBoxIcons.FullScreen,
            modifier = Modifier.weight(1f),
            fillMaxWidth = false,
            tonal = true,
        )
        if (REMOTE_MACRO_UI_ENABLED) {
            SecondaryButton(
                text = "直通录制测试",
                onClick = onOpenTouchTest,
                icon = BandBoxIcons.Edit,
                modifier = Modifier.weight(1f),
                fillMaxWidth = false,
            )
        }
    }

    SectionTitle("默认五键手势参数")
    BandBoxCard(contentPadding = PaddingValues(0.dp)) {
        StepSliderRow(
            title = "滑动幅度",
            valueText = "${prefs.amplitudePercent}%",
            value = prefs.amplitudePercent.toFloat(),
            valueRange = RemotePrefsState.MIN_AMPLITUDE_PERCENT.toFloat()..
                RemotePrefsState.MAX_AMPLITUDE_PERCENT.toFloat(),
            steps = (RemotePrefsState.MAX_AMPLITUDE_PERCENT - RemotePrefsState.MIN_AMPLITUDE_PERCENT - 1),
            enabled = true,
            onValue = { onAmplitude(it.roundToInt()) },
        )
        BandBoxDivider(startIndent = 16.dp, endIndent = 16.dp)
        SettingRow(
            title = "自动时长",
            subtitle = "竖滑 ${RemotePrefsState.DEFAULT_VERTICAL_UI_MS}ms · " +
                "横滑 ${RemotePrefsState.DEFAULT_HORIZONTAL_UI_MS}ms",
            trailing = {
                Switch(
                    checked = prefs.durationMs == null,
                    onCheckedChange = { auto ->
                        onDuration(if (auto) null else DEFAULT_DURATION_UI)
                    },
                )
            },
        )
        BandBoxDivider(startIndent = 16.dp, endIndent = 16.dp)
        StepSliderRow(
            title = "滑动时长",
            valueText = durationText(prefs),
            value = (prefs.durationMs ?: DEFAULT_DURATION_UI).toFloat(),
            valueRange = RemotePrefsState.MIN_DURATION_MS.toFloat()..
                RemotePrefsState.MAX_DURATION_MS.toFloat(),
            steps = 0,
            enabled = prefs.durationMs != null,
            onValue = { onDuration(it.roundToInt()) },
        )
        BandBoxDivider(startIndent = 16.dp, endIndent = 16.dp)
        SettingRow(
            title = "上下反转（仅对原默认动作生效）",
            subtitle = "上键 → 下滑，下键 → 上滑；自定义绑定动作不受影响",
            trailing = {
                Switch(checked = prefs.invertVertical, onCheckedChange = onInvertVertical)
            },
        )
        BandBoxDivider(startIndent = 16.dp, endIndent = 16.dp)
        SettingRow(
            title = "左右反转（仅对原默认动作生效）",
            subtitle = "左键 → 右滑，右键 → 左滑；自定义绑定动作不受影响",
            trailing = {
                Switch(checked = prefs.invertHorizontal, onCheckedChange = onInvertHorizontal)
            },
        )
        BandBoxDivider(startIndent = 16.dp, endIndent = 16.dp)
        SettingRow(
            title = "节流保护",
            subtitle = "同一方向 ${prefs.throttleMs}ms 内不重复派发，防止手势互相取消",
        )
    }

    Text(
        text = if (REMOTE_MACRO_UI_ENABLED) {
            "在手环「触屏器」可直接点按/精点/手势或切回五键；「快捷控制」提供媒体、工具、应用与组合入口。"
        } else {
            "在手环「触屏器」可直接点按/精点/手势或切回五键；「快捷控制」提供媒体、工具与应用入口。"
        },
        style = BandBoxTheme.typography.caption.copy(fontWeight = FontWeight.Normal),
        color = palette.textSecondary,
        modifier = Modifier.padding(horizontal = 6.dp),
    )
}

@Composable
private fun StepSliderRow(
    title: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    steps: Int,
    enabled: Boolean,
    onValue: (Float) -> Unit,
) {
    val palette = BandBoxTheme.palette
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                style = BandBoxTheme.typography.cardTitle,
                color = if (enabled) palette.textPrimary else palette.textSecondary,
                modifier = Modifier.weight(1f),
            )
            StatusChip(
                text = valueText,
                color = if (enabled) palette.brandPrimary else palette.textSecondary,
                container = if (enabled) palette.brandContainer else palette.surfaceSubtle,
            )
        }
        Spacer(Modifier.height(10.dp))
        Slider(
            value = value,
            onValueChange = onValue,
            enabled = enabled,
            valueRange = valueRange,
            steps = steps,
            height = 22.dp,
        )
    }
}

private fun durationText(prefs: RemotePrefsState): String =
    prefs.durationMs?.let { "${it}ms" } ?: "自动（竖 ${RemotePrefsState.DEFAULT_VERTICAL_UI_MS} / " +
        "横 ${RemotePrefsState.DEFAULT_HORIZONTAL_UI_MS}）"

private val DEFAULT_DURATION_UI = RemotePrefsState.DEFAULT_VERTICAL_UI_MS
