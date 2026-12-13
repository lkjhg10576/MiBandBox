package com.lkjhg.bandbox.ui.components

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lkjhg.bandbox.core.di.AppContainer
import com.lkjhg.bandbox.core.service.KeepAlivePermissions
import com.lkjhg.bandbox.ui.theme.BandBoxTheme

/**
 * 统一的「后台保活服务」开关处理器，设置页 / 首页 / 翻页器共用（避免多份逻辑漂移）。
 *
 * - 开启：Android 13+ 先申请 POST_NOTIFICATIONS（**无论授权与否都继续启动**，
 *   前台服务本身允许运行，未授权只是通知不展示）；随后弹出保活指引对话框，
 *   并在未授权悬浮窗时**自动跳转**系统「显示在其他应用上层」设置页；
 * - 关闭：停止服务、清运行态并收起指引；
 * - 失败提示：[com.lkjhg.bandbox.core.service.KeepAliveController.error] 变化时 Toast；
 *   开关状态由调用方采集 `AppContainer.keepAlive.running`（真实运行态），
 *   启动失败时控制器已回滚意图态，开关自动回弹为关。
 *
 * 从系统设置返回时（[LifecycleEventEffect] ON_RESUME）刷新授权状态并调用
 * [AppContainer.keepAlive.sync]，新授权的 1px 悬浮窗立即挂上。
 */
@Composable
fun rememberKeepAliveHandler(): (Boolean) -> Unit {
    val context = LocalContext.current
    val error by AppContainer.keepAlive.error.collectAsStateWithLifecycle()
    var showGuide by remember { mutableStateOf(false) }
    var overlayGranted by remember { mutableStateOf(KeepAlivePermissions.canDrawOverlays(context)) }

    LaunchedEffect(error) {
        error?.let {
            // SecurityException 的 message 会列出整张权限清单，Toast 只取首行前 80 字。
            val reason = it.lineSequence().firstOrNull()?.take(80) ?: it.take(80)
            Toast.makeText(context, "后台保活启动失败：$reason", Toast.LENGTH_SHORT).show()
        }
    }

    // 用户从系统设置（悬浮窗 / 省电策略）返回：刷新授权状态并校准服务。
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        overlayGranted = KeepAlivePermissions.canDrawOverlays(context)
        AppContainer.keepAlive.sync()
    }

    // 启动服务后统一走这里：弹指引 + 未授权时自动跳系统悬浮窗设置页。
    // 放在通知权限回调之后执行，避免权限对话框与设置页两个系统界面叠在一起。
    fun afterStartRequested() {
        overlayGranted = KeepAlivePermissions.canDrawOverlays(context)
        showGuide = true
        if (!overlayGranted) KeepAlivePermissions.openOverlaySettings(context)
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) {
        // FGS 通知豁免：拒绝通知权限也要尝试启动服务。
        AppContainer.keepAlive.start()
        afterStartRequested()
    }

    val handler: (Boolean) -> Unit = remember(permissionLauncher) {
        { enabled: Boolean ->
            if (enabled) {
                val needsPermission =
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        ContextCompat.checkSelfPermission(
                            context,
                            Manifest.permission.POST_NOTIFICATIONS,
                        ) != PackageManager.PERMISSION_GRANTED
                if (needsPermission) {
                    permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    AppContainer.keepAlive.start()
                    afterStartRequested()
                }
            } else {
                AppContainer.keepAlive.stop()
                showGuide = false
            }
        }
    }

    if (showGuide) {
        KeepAliveGuideDialog(
            overlayGranted = overlayGranted,
            onOpenBatterySettings = { KeepAlivePermissions.openBatterySettings(context) },
            onOpenOverlaySettings = {
                KeepAlivePermissions.openOverlaySettings(context)
                overlayGranted = KeepAlivePermissions.canDrawOverlays(context)
            },
            onDismiss = { showGuide = false },
        )
    }
    return handler
}

/** 保活指引：后台锁定 / 允许后台高耗电 / 悬浮窗权限。 */
@Composable
private fun KeepAliveGuideDialog(
    overlayGranted: Boolean,
    onOpenBatterySettings: () -> Unit,
    onOpenOverlaySettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = BandBoxTheme.palette
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(text = "提升后台保活成功率", color = palette.textPrimary)
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = "系统清理后台时保活服务可能被误杀。完成以下设置可显著降低概率：",
                    style = BandBoxTheme.typography.bodySecondary,
                    color = palette.textSecondary,
                )
                GuideStep(
                    index = 1,
                    title = "后台锁定",
                    body = "打开最近任务，长按 BandBox 卡片，选择「锁定」图标，避免一键清理时被关闭。",
                )
                GuideStep(
                    index = 2,
                    title = "允许后台高耗电",
                    body = "在应用设置的电池 / 省电策略中，将 BandBox 设为「无限制」或「允许后台高耗电」。",
                )
                TextButton(onClick = onOpenBatterySettings) {
                    Text(text = "打开应用设置", color = palette.brandPrimary)
                }
                GuideStep(
                    index = 3,
                    title = "悬浮窗权限",
                    body = if (overlayGranted) {
                        "已授权：保活期间会显示 1 像素透明视图（不影响使用），帮助应用保持前台可见。"
                    } else {
                        "未授权：已自动打开系统设置页，请允许「显示在其他应用上层」。"
                    },
                )
                TextButton(onClick = onOpenOverlaySettings) {
                    Text(
                        text = if (overlayGranted) "查看悬浮窗权限" else "打开悬浮窗设置",
                        color = palette.brandPrimary,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(text = "完成") }
        },
    )
}

@Composable
private fun GuideStep(index: Int, title: String, body: String) {
    val palette = BandBoxTheme.palette
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = "$index. $title",
            style = BandBoxTheme.typography.cardTitle,
            color = palette.textPrimary,
        )
        Text(
            text = body,
            style = BandBoxTheme.typography.bodySecondary,
            color = palette.textSecondary,
        )
    }
}
