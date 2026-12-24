package com.lkjhg.bandbox.ui.settings

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lkjhg.bandbox.BuildConfig
import com.lkjhg.bandbox.core.di.AppContainer
import com.lkjhg.bandbox.core.transport.WearCompanionClient
import com.lkjhg.bandbox.ui.components.BandBoxCard
import com.lkjhg.bandbox.ui.components.BandBoxDivider
import com.lkjhg.bandbox.ui.components.ConnectionStatusUi
import com.lkjhg.bandbox.ui.components.PageScaffold
import com.lkjhg.bandbox.ui.components.SectionTitle
import com.lkjhg.bandbox.ui.components.rememberKeepAliveHandler
import com.lkjhg.bandbox.ui.theme.BandBoxTheme
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.RadioButtonPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference

/**
 * 设置页（Miuix HyperOS 设置列表）：
 * - 「连接与后台」：ArrowPreference / SwitchPreference 组合，连接态实时刷新；
 * - 「关于」：应用版本与包名。
 *
 * 连接诊断在底栏「诊断」Tab 常驻可达，这里不重复放入口。
 */
@Composable
fun SettingsScreen(
    onBack: () -> Unit,
) {
    val palette = BandBoxTheme.palette
    // 显示真实运行态，而不是「用户意图」；启动失败时控制器回滚意图态，开关自动回弹。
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

    // 「模拟设备」覆盖 mock 与默认的 auto（auto 当前仍解析到模拟通道）。
    val mockSelected = transportMode.equals(WearCompanionClient.MODE_MOCK, ignoreCase = true) ||
        transportMode.equals(WearCompanionClient.MODE_AUTO, ignoreCase = true)
    val xiaomiSelected = transportMode.equals(WearCompanionClient.MODE_XIAOMI, ignoreCase = true)

    fun selectTransport(mode: String) {
        AppContainer.settings.setTransportMode(mode)
        AppContainer.client.restart()
    }

    PageScaffold(title = "设置", onBack = onBack) {
        SectionTitle("连接与后台")
        BandBoxCard(contentPadding = PaddingValues(0.dp)) {
            // 实时连接态概览（文案口径与首页一致）；重连耗尽后整行可点，手动重试。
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
                )
            } else {
                StaticInfoRow(title = "手环连接", subtitle = connectionSummary)
            }
            BandBoxDivider()
            // 双向心跳：区分「蓝牙连上」与「手环应用真的在应答」，同步前探活用的就是它。
            StaticInfoRow(
                title = "连接心跳",
                subtitle = ConnectionStatusUi.heartbeatSubtitle(heartbeat, connection),
            )
            BandBoxDivider()
            SwitchPreference(
                title = "后台保活服务",
                summary = if (keepAlive) "后台常驻运行中" else "已关闭",
                checked = keepAlive,
                onCheckedChange = toggleKeepAlive,
                insideMargin = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            )
            BandBoxDivider()
            SwitchPreference(
                title = "打开时唤醒手环",
                summary = if (autoLaunchWatch) {
                    "打开伴侣 App 时自动唤醒手环并打开「从手机传输」"
                } else {
                    "已关闭"
                },
                checked = autoLaunchWatch,
                onCheckedChange = { enabled ->
                    AppContainer.settings.setAutoLaunchWatch(enabled)
                    AppContainer.watchAutoLauncher.onAutoLaunchSettingChanged(enabled)
                },
                insideMargin = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            )
            // 正式包固定走小米穿戴真机通道（AppContainer 启动时已强制纠正），
            // 不暴露通道切换；仅 debug 构建保留，方便无 AAR 时用模拟设备演示。
            if (BuildConfig.DEBUG) {
                BandBoxDivider()
                RadioButtonPreference(
                    title = "模拟设备（调试）",
                    selected = mockSelected,
                    onClick = { selectTransport(WearCompanionClient.MODE_MOCK) },
                )
                BandBoxDivider()
                RadioButtonPreference(
                    title = "小米穿戴（调试通道）",
                    selected = xiaomiSelected,
                    onClick = { selectTransport(WearCompanionClient.MODE_XIAOMI) },
                )
                Text(
                    text = "调试构建默认模拟设备；切换小米穿戴需本地 app/libs 打包 AAR。",
                    style = BandBoxTheme.typography.bodySecondary,
                    color = palette.textSecondary,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                )
            }
        }

        SectionTitle("关于")
        BandBoxCard(contentPadding = PaddingValues(0.dp)) {
            StaticInfoRow(title = "应用版本", subtitle = BuildConfig.VERSION_NAME)
            BandBoxDivider()
            StaticInfoRow(title = "包名", subtitle = BuildConfig.APPLICATION_ID)
        }
        Text(
            text = "BandBox 伴侣 · 与手环 BandBox 配套使用",
            style = BandBoxTheme.typography.bodySecondary,
            color = palette.textSecondary,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
    }
}

@Composable
private fun StaticInfoRow(title: String, subtitle: String) {
    val palette = BandBoxTheme.palette
    BasicComponent(
        modifier = Modifier.fillMaxWidth(),
        insideMargin = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        onClick = null,
    ) {
        Text(text = title, style = BandBoxTheme.typography.cardTitle, color = palette.textPrimary)
        Text(text = subtitle, style = BandBoxTheme.typography.bodySecondary, color = palette.textSecondary)
    }
}
