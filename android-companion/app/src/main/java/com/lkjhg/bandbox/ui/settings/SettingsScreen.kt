package com.lkjhg.bandbox.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lkjhg.bandbox.BuildConfig
import com.lkjhg.bandbox.core.di.AppContainer
import com.lkjhg.bandbox.core.transport.ConnectionState
import com.lkjhg.bandbox.core.transport.WearCompanionClient
import com.lkjhg.bandbox.ui.components.BandBoxCard
import com.lkjhg.bandbox.ui.components.BandBoxDivider
import com.lkjhg.bandbox.ui.components.ConnectionStatusUi
import com.lkjhg.bandbox.ui.components.PageScaffold
import com.lkjhg.bandbox.ui.components.SectionTitle
import com.lkjhg.bandbox.ui.components.StatusChip
import com.lkjhg.bandbox.ui.components.rememberKeepAliveHandler
import com.lkjhg.bandbox.ui.theme.BandBoxTheme
import top.yukonga.miuix.kmp.basic.RadioButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference

/**
 * 设置页（HyperOS 严格对齐分组设置列表）：
 * - 修复原 `RadioButtonPreference` 文字缩进错位：统一左对齐基准线，单选圆点置于右侧；
 * - 调试通道说明移出卡片至脚注；
 * - 「关于」项采用左右分栏，值右对齐；
 * - 作为底栏根 Tab 显示大标题（无返回箭头），「连接与后台」组内提供连接诊断详情入口。
 */
@Composable
fun SettingsScreen(
    onOpenDiagnostics: () -> Unit,
    onBack: (() -> Unit)? = null,
) {
    val palette = BandBoxTheme.palette
    val keepAlive by AppContainer.keepAlive.running.collectAsStateWithLifecycle()
    val autoLaunchWatch by AppContainer.settings.autoLaunchWatch.collectAsStateWithLifecycle()
    val transportMode by AppContainer.settings.transportMode.collectAsStateWithLifecycle()
    val connection by AppContainer.client.connection.collectAsStateWithLifecycle()
    val device by AppContainer.client.device.collectAsStateWithLifecycle()
    val heartbeat by AppContainer.client.heartbeat.collectAsStateWithLifecycle()
    val failureReason by AppContainer.client.failureReason.collectAsStateWithLifecycle()
    val reconnectAttempt by AppContainer.client.reconnectAttempt.collectAsStateWithLifecycle()
    val reconnectExhausted by AppContainer.client.reconnectExhausted.collectAsStateWithLifecycle()
    val toggleKeepAlive = rememberKeepAliveHandler()

    val mockSelected = transportMode.equals(WearCompanionClient.MODE_MOCK, ignoreCase = true) ||
        transportMode.equals(WearCompanionClient.MODE_AUTO, ignoreCase = true)
    val xiaomiSelected = transportMode.equals(WearCompanionClient.MODE_XIAOMI, ignoreCase = true)

    fun selectTransport(mode: String) {
        AppContainer.settings.setTransportMode(mode)
        AppContainer.client.restart()
    }

    PageScaffold(title = "设置", onBack = onBack, largeTitle = onBack == null) {
        SectionTitle("连接与后台")
        BandBoxCard(contentPadding = PaddingValues(0.dp)) {
            val connectionSummary = ConnectionStatusUi.subtitle(
                device,
                connection,
                reconnectAttempt,
                failureReason,
                reconnectExhausted,
            )
            if (reconnectExhausted) {
                ArrowPreference(
                    title = "手环连接",
                    summary = connectionSummary,
                    onClick = { AppContainer.client.restart() },
                    insideMargin = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                )
            } else {
                InfoRow(
                    title = "手环连接",
                    subtitle = connectionSummary,
                    badge = if (connection == ConnectionState.CONNECTED) {
                        {
                            StatusChip(
                                text = "已连接",
                                color = palette.statusConnected,
                                container = palette.statusConnectedContainer,
                                showDot = true,
                            )
                        }
                    } else null,
                )
            }
            BandBoxDivider(startIndent = 16.dp, endIndent = 16.dp)
            InfoRow(
                title = "连接心跳",
                subtitle = ConnectionStatusUi.heartbeatSubtitle(heartbeat, connection),
            )
            BandBoxDivider(startIndent = 16.dp, endIndent = 16.dp)
            SwitchPreference(
                title = "后台保活服务",
                summary = if (keepAlive) "后台常驻运行中" else "已关闭",
                checked = keepAlive,
                onCheckedChange = toggleKeepAlive,
                insideMargin = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            )
            BandBoxDivider(startIndent = 16.dp, endIndent = 16.dp)
            SwitchPreference(
                title = "打开时唤醒手环",
                summary = if (autoLaunchWatch) {
                    "打开 App 时自动唤醒手环传输页"
                } else {
                    "已关闭"
                },
                checked = autoLaunchWatch,
                onCheckedChange = { enabled ->
                    AppContainer.settings.setAutoLaunchWatch(enabled)
                    AppContainer.watchAutoLauncher.onAutoLaunchSettingChanged(enabled)
                },
                insideMargin = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            )
            BandBoxDivider(startIndent = 16.dp, endIndent = 16.dp)
            ArrowPreference(
                title = "连接诊断",
                summary = "签名指纹、连接心跳与实时通信日志",
                onClick = onOpenDiagnostics,
                insideMargin = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            )
        }

        // 仅 debug 构建保留通道切换，独立分组且严格左对齐。
        if (BuildConfig.DEBUG) {
            SectionTitle("调试通道")
            BandBoxCard(contentPadding = PaddingValues(0.dp)) {
                ChannelOptionRow(
                    title = "模拟设备",
                    subtitle = "无需真实手环，用于演示与自动化测试",
                    selected = mockSelected,
                    onClick = { selectTransport(WearCompanionClient.MODE_MOCK) },
                )
                BandBoxDivider(startIndent = 16.dp, endIndent = 16.dp)
                ChannelOptionRow(
                    title = "小米穿戴",
                    subtitle = "真实穿戴通道（需本地 app/libs 打包 AAR）",
                    selected = xiaomiSelected,
                    onClick = { selectTransport(WearCompanionClient.MODE_XIAOMI) },
                )
            }
            Text(
                text = "正式版固定走小米穿戴真机通道，不显示此调试分组。",
                style = BandBoxTheme.typography.caption.copy(fontWeight = FontWeight.Normal),
                color = palette.textSecondary,
                modifier = Modifier.padding(horizontal = 6.dp),
            )
        }

        SectionTitle("关于")
        BandBoxCard(contentPadding = PaddingValues(0.dp)) {
            KeyValueRow(
                title = "应用版本",
                value = "v${BuildConfig.VERSION_NAME}",
            )
            BandBoxDivider(startIndent = 16.dp, endIndent = 16.dp)
            KeyValueRow(
                title = "包名",
                value = BuildConfig.APPLICATION_ID,
                monospace = true,
            )
        }
        Text(
            text = "BandBox 伴侣 · 与手环 BandBox 配套使用",
            style = BandBoxTheme.typography.caption.copy(fontWeight = FontWeight.Normal),
            color = palette.textSecondary,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun InfoRow(
    title: String,
    subtitle: String,
    badge: (@Composable () -> Unit)? = null,
) {
    val palette = BandBoxTheme.palette
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = BandBoxTheme.typography.cardTitle, color = palette.textPrimary)
            Spacer(Modifier.height(2.dp))
            Text(text = subtitle, style = BandBoxTheme.typography.bodySecondary, color = palette.textSecondary)
        }
        if (badge != null) {
            Spacer(Modifier.width(8.dp))
            badge()
        }
    }
}

@Composable
private fun ChannelOptionRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val palette = BandBoxTheme.palette
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 60.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = BandBoxTheme.typography.cardTitle,
                color = if (selected) palette.brandPrimary else palette.textPrimary,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = BandBoxTheme.typography.bodySecondary,
                color = palette.textSecondary,
            )
        }
        Spacer(Modifier.width(12.dp))
        RadioButton(selected = selected, onClick = onClick)
    }
}

@Composable
private fun KeyValueRow(
    title: String,
    value: String,
    monospace: Boolean = false,
) {
    val palette = BandBoxTheme.palette
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = BandBoxTheme.typography.cardTitle,
            color = palette.textPrimary,
        )
        Spacer(Modifier.width(12.dp))
        Spacer(Modifier.weight(1f))
        Text(
            text = value,
            style = BandBoxTheme.typography.bodySecondary.copy(
                fontFamily = if (monospace) FontFamily.Monospace else FontFamily.Default,
                fontSize = if (monospace) 13.sp else 14.sp,
            ),
            color = palette.textSecondary,
        )
    }
}
