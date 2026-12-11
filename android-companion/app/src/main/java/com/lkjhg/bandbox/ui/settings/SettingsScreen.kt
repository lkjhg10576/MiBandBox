package com.lkjhg.bandbox.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lkjhg.bandbox.BuildConfig
import com.lkjhg.bandbox.core.di.AppContainer
import com.lkjhg.bandbox.core.transport.WearCompanionClient
import com.lkjhg.bandbox.ui.Routes
import com.lkjhg.bandbox.ui.components.BandBoxCard
import com.lkjhg.bandbox.ui.components.BandBoxDivider
import com.lkjhg.bandbox.ui.components.ConnectionStatusUi
import com.lkjhg.bandbox.ui.components.PageScaffold
import com.lkjhg.bandbox.ui.components.rememberKeepAliveHandler
import com.lkjhg.bandbox.ui.components.SectionTitle
import com.lkjhg.bandbox.ui.components.SettingRow
import com.lkjhg.bandbox.ui.theme.BandBoxTheme

/**
 * 设置页（同一视觉语言）：
 * - 「连接与后台」：后台保活开关 + 通信通道（模拟设备 / 小米穿戴 SDK）两行单选；
 * - 「关于」：应用版本、包名、连接诊断入口与 Phase 1 说明。
 *
 * @param onBack 返回。
 * @param onNavigate 二级页跳转（「连接诊断」用）。外壳当前只传 [onBack]，
 *   默认空实现保证既有调用可编译；接入导航后传 `{ stack.add(it) }` 即可。
 */
@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    onNavigate: (String) -> Unit = {},
) {
    val palette = BandBoxTheme.palette
    // 显示真实运行态，而不是「用户意图」；启动失败时控制器回滚意图态，开关自动回弹。
    val keepAlive by AppContainer.keepAlive.running.collectAsStateWithLifecycle()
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
        BandBoxCard {
            // 实时连接态概览（文案口径与首页一致）；重连耗尽后整行可点，手动重试。
            SettingRow(
                title = "手环连接",
                subtitle = ConnectionStatusUi.subtitle(
                    device,
                    connection,
                    reconnectAttempt,
                    failureReason,
                    reconnectExhausted,
                ),
                onClick = if (reconnectExhausted) {
                    { AppContainer.client.restart() }
                } else {
                    null
                },
                trailing = if (reconnectExhausted) {
                    {
                        Text(
                            text = "重试",
                            style = BandBoxTheme.typography.body,
                            color = palette.brandPrimary,
                        )
                    }
                } else {
                    null
                },
            )
            BandBoxDivider()
            // 双向心跳：区分「蓝牙连上」与「手环应用真的在应答」，同步前探活用的就是它。
            SettingRow(
                title = "连接心跳",
                subtitle = ConnectionStatusUi.heartbeatSubtitle(heartbeat, connection),
            )
            BandBoxDivider()
            SettingRow(
                title = "后台保活服务",
                subtitle = if (keepAlive) "后台常驻运行中" else "已关闭",
                trailing = {
                    Switch(checked = keepAlive, onCheckedChange = toggleKeepAlive)
                },
            )
            BandBoxDivider()
            if (BuildConfig.DEBUG) {
                TransportModeRow(
                    label = "模拟设备（调试）",
                    selected = mockSelected,
                    onClick = { selectTransport(WearCompanionClient.MODE_MOCK) },
                )
                BandBoxDivider()
            }
            TransportModeRow(
                label = "小米穿戴（正式通道）",
                selected = xiaomiSelected,
                onClick = { selectTransport(WearCompanionClient.MODE_XIAOMI) },
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = if (BuildConfig.DEBUG) {
                    "调试构建默认模拟设备；切换小米穿戴需本地 app/libs 打包 AAR。"
                } else {
                    "正式包使用小米穿戴真机通道；手机需安装小米运动健康并连接手环。"
                },
                style = BandBoxTheme.typography.bodySecondary,
                color = palette.textSecondary,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }

        SectionTitle("关于")
        BandBoxCard {
            SettingRow(title = "应用版本", subtitle = BuildConfig.VERSION_NAME)
            BandBoxDivider()
            SettingRow(title = "包名", subtitle = BuildConfig.APPLICATION_ID)
            BandBoxDivider()
            SettingRow(
                title = "连接诊断",
                subtitle = "实时日志与 Ping",
                onClick = { onNavigate(Routes.DIAGNOSTICS) },
            )
        }
        Text(
            text = "BandBox 伴侣 Phase 1 · 仅实现插件四项能力",
            style = BandBoxTheme.typography.bodySecondary,
            color = palette.textSecondary,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
    }
}

/** 通信通道单选行：整行可点，高度 ≥ 48dp。 */
@Composable
private fun TransportModeRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val palette = BandBoxTheme.palette
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable { onClick() }
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Spacer(Modifier.width(8.dp))
        Text(text = label, style = BandBoxTheme.typography.body, color = palette.textPrimary)
    }
}
