package com.lkjhg.bandbox.ui.components

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lkjhg.bandbox.core.di.AppContainer

/**
 * 统一的「后台保活服务」开关处理器，设置页与首页共用（避免两份逻辑漂移）。
 *
 * - 开启：Android 13+ 先申请 POST_NOTIFICATIONS；**无论授权与否都继续尝试启动**
 *   （前台服务本身允许运行，未授权只是通知不展示）；
 * - 关闭：停止服务并清运行态；
 * - 失败提示：[com.lkjhg.bandbox.core.service.KeepAliveController.error] 变化时 Toast；
 *   开关状态由调用方采集 `AppContainer.keepAlive.running`（真实运行态），
 *   启动失败时控制器已回滚意图态，开关自动回弹为关。
 */
@Composable
fun rememberKeepAliveHandler(): (Boolean) -> Unit {
    val context = LocalContext.current
    val error by AppContainer.keepAlive.error.collectAsStateWithLifecycle()

    LaunchedEffect(error) {
        error?.let {
            // SecurityException 的 message 会列出整张权限清单，Toast 只取首行前 80 字。
            val reason = it.lineSequence().firstOrNull()?.take(80) ?: it.take(80)
            Toast.makeText(context, "后台保活启动失败：$reason", Toast.LENGTH_SHORT).show()
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) {
        // FGS 通知豁免：拒绝通知权限也要尝试启动服务。
        AppContainer.keepAlive.start()
    }

    return remember(permissionLauncher) {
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
                }
            } else {
                AppContainer.keepAlive.stop()
            }
        }
    }
}
