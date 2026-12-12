package com.lkjhg.bandbox.feature.clipboard

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.TileService
import android.widget.Toast
import com.lkjhg.bandbox.core.di.AppContainer
import com.lkjhg.bandbox.core.transport.ConnectionState

/**
 * 控制中心快捷磁贴「BandBox 传剪贴板」。
 *
 * 合规要点：磁贴本身**不读剪贴板**（Android 10+ 后台应用无剪贴板访问权），
 * 只做两件事：未连接时先提示一句，然后用 [startActivityAndCollapse] 拉起
 * 透明页 [ClipSendActivity]，由它在获焦后读剪贴板并发送。
 *
 * manifest 登记要求：exported=true + BIND_QUICK_SETTINGS_TILE 权限 +
 * `android.service.quicksettings.action.QS_TILE` intent-filter。
 */
class ClipTileService : TileService() {

    override fun onClick() {
        super.onClick()
        if (AppContainer.client.connection.value != ConnectionState.CONNECTED) {
            Toast.makeText(this, "手环未连接，请先连接后再试", Toast.LENGTH_SHORT).show()
        }
        if (isLocked) {
            unlockAndRun { launchSendActivity() }
        } else {
            launchSendActivity()
        }
    }

    private fun launchSendActivity() {
        val intent = Intent(this, ClipSendActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pending = PendingIntent.getActivity(
                this,
                REQUEST_CODE,
                intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            startActivityAndCollapse(pending)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    companion object {
        private const val REQUEST_CODE = 4101
    }
}
