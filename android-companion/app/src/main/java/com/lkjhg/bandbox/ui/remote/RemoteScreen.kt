package com.lkjhg.bandbox.ui.remote

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.text.font.FontWeight
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.lkjhg.bandbox.R
import com.lkjhg.bandbox.core.di.AppContainer
import com.lkjhg.bandbox.feature.remote.RemotePrefsState
import com.lkjhg.bandbox.feature.remote.RemoteViewModel
import com.lkjhg.bandbox.ui.components.BandBoxCard
import com.lkjhg.bandbox.ui.components.BandBoxDivider
import com.lkjhg.bandbox.ui.components.ConnectionStatusUi
import com.lkjhg.bandbox.ui.components.IconTile
import com.lkjhg.bandbox.ui.components.PageScaffold
import com.lkjhg.bandbox.ui.components.PrimaryButton
import com.lkjhg.bandbox.ui.components.SectionTitle
import com.lkjhg.bandbox.ui.components.SettingRow
import com.lkjhg.bandbox.ui.components.StatusChip
import com.lkjhg.bandbox.ui.components.rememberKeepAliveHandler
import com.lkjhg.bandbox.ui.theme.BandBoxTheme
import kotlin.math.roundToInt
import com.lkjhg.bandbox.ui.components.BandBoxIcons


/**
 * 五键翻页器（Phase 2.1）。
 *
 * 无障碍状态卡（一键跳转系统无障碍设置）+ 连接 / 息屏状态 + 前台保活开关 +
 * 手势参数（幅度 / 时长 / 上下·左右反转 / 节流说明）。
 * 手环五键指令由 [com.lkjhg.bandbox.feature.remote.RemoteCommandRouter] 接收并注入手势。
 */
@Composable
fun RemoteScreen(onBack: () -> Unit) {
    val palette = BandBoxTheme.palette
    val vm: RemoteViewModel = viewModel()

    val prefs by vm.prefsState.collectAsStateWithLifecycle()
    val a11yEnabled by vm.a11yEnabled.collectAsStateWithLifecycle()
    val screenOn by vm.screenOn.collectAsStateWithLifecycle()
    val connection by vm.connection.collectAsStateWithLifecycle()
    val device by vm.device.collectAsStateWithLifecycle()
    val heartbeat by vm.heartbeat.collectAsStateWithLifecycle()
    val failureReason by vm.failureReason.collectAsStateWithLifecycle()
    val reconnectAttempt by vm.reconnectAttempt.collectAsStateWithLifecycle()
    val reconnectExhausted by vm.reconnectExhausted.collectAsStateWithLifecycle()
    val keepAlive by AppContainer.keepAlive.running.collectAsStateWithLifecycle()
    val toggleKeepAlive = rememberKeepAliveHandler()

    PageScaffold(title = "五键翻页器", onBack = onBack) {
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
                onClick = vm::openAccessibilitySettings,
                icon = BandBoxIcons.Remote,
            )
        }

        BandBoxCard(contentPadding = PaddingValues(0.dp)) {
            SettingRow(
                title = "手环连接",
                subtitle = ConnectionStatusUi.subtitle(
                    device,
                    connection,
                    reconnectAttempt,
                    failureReason,
                    reconnectExhausted,
                ),
            )
            BandBoxDivider(startIndent = 16.dp, endIndent = 16.dp)
            SettingRow(
                title = "连接心跳",
                subtitle = ConnectionStatusUi.heartbeatSubtitle(heartbeat, connection),
            )
            BandBoxDivider(startIndent = 16.dp, endIndent = 16.dp)
            SettingRow(
                title = "手机屏幕",
                subtitle = if (screenOn) "已亮屏" else "已息屏 / 锁屏（暂不派发）",
            )
            BandBoxDivider(startIndent = 16.dp, endIndent = 16.dp)
            SettingRow(
                title = "后台保活服务",
                subtitle = if (keepAlive) "后台常驻运行中" else "已关闭",
                trailing = {
                    Switch(checked = keepAlive, onCheckedChange = toggleKeepAlive)
                },
            )
        }

        SectionTitle("手势设置")
        BandBoxCard(contentPadding = PaddingValues(0.dp)) {
            StepSliderRow(
                title = "滑动幅度",
                valueText = "${prefs.amplitudePercent}%",
                value = prefs.amplitudePercent.toFloat(),
                valueRange = RemotePrefsState.MIN_AMPLITUDE_PERCENT.toFloat()..
                    RemotePrefsState.MAX_AMPLITUDE_PERCENT.toFloat(),
                steps = (RemotePrefsState.MAX_AMPLITUDE_PERCENT - RemotePrefsState.MIN_AMPLITUDE_PERCENT - 1),
                enabled = true,
                onValue = { vm.setAmplitudePercent(it.roundToInt()) },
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
                            vm.setDurationMs(if (auto) null else DEFAULT_DURATION_UI)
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
                onValue = { vm.setDurationMs(it.roundToInt()) },
            )
            BandBoxDivider(startIndent = 16.dp, endIndent = 16.dp)
            SettingRow(
                title = "上下反转",
                subtitle = "上键 → 下滑，下键 → 上滑",
                trailing = {
                    Switch(checked = prefs.invertVertical, onCheckedChange = vm::setInvertVertical)
                },
            )
            BandBoxDivider(startIndent = 16.dp, endIndent = 16.dp)
            SettingRow(
                title = "左右反转",
                subtitle = "左键 → 右滑，右键 → 左滑",
                trailing = {
                    Switch(checked = prefs.invertHorizontal, onCheckedChange = vm::setInvertHorizontal)
                },
            )
            BandBoxDivider(startIndent = 16.dp, endIndent = 16.dp)
            SettingRow(
                title = "节流保护",
                subtitle = "同一方向 ${prefs.throttleMs}ms 内不重复派发，防止手势互相取消",
            )
        }

        Text(
            text = "在手环「五键翻页器」按上 / 下 / 左 / 右 / 中，手机即执行对应滑动手势或中心单点。" +
                "需先开启无障碍服务；手机息屏或锁屏时暂不派发。",
            style = BandBoxTheme.typography.caption.copy(fontWeight = FontWeight.Normal),
            color = palette.textSecondary,
            modifier = Modifier.padding(horizontal = 6.dp),
        )
    }
}

/** 滑杆行：标题左 + 主色数值胶囊右 + 充裕上下呼吸留白 + 禁用态视觉置灰。 */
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

/** 时长显示：未设定用自动默认；UI 滑杆默认落在竖滑默认值。 */
private fun durationText(prefs: RemotePrefsState): String =
    prefs.durationMs?.let { "${it}ms" } ?: "自动（竖 ${RemotePrefsState.DEFAULT_VERTICAL_UI_MS} / " +
        "横 ${RemotePrefsState.DEFAULT_HORIZONTAL_UI_MS}）"

/** 时长滑杆的默认显示值（竖屏滑动默认时长）。 */
private val DEFAULT_DURATION_UI = RemotePrefsState.DEFAULT_VERTICAL_UI_MS
