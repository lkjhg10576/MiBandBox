package com.lkjhg.bandbox.core.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.lkjhg.bandbox.R
import com.lkjhg.bandbox.core.di.AppContainer

/**
 * 按需开启的前台保活服务。
 *
 * 只在用户打开「后台保活服务」后由 [AndroidKeepAliveController] 启动：
 * - 低优先级常驻通知，标题固定「BandBox 伴侣运行中」，内容显示当前设备名；
 * - 通知带「停止服务」动作，点击后 stopSelf 并移除通知；
 * - Android 14+ 使用 [ServiceCompat.startForeground] +
 *   [ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE]。
 *
 * 为什么是 specialUse：旧实现用 connectedDevice，该类型在 API 34+ 要求额外持有
 * 蓝牙 / NFC / USB / UWB 等前置权限之一，而本应用并不使用这些硬件能力；缺权时
 * startForeground 抛 SecurityException，且异常冒泡会直接杀死进程（API 35 实测）。
 * specialUse 只需 FOREGROUND_SERVICE_SPECIAL_USE 权限，语义就是「厂商自定义常驻
 * 用途」，与「陪伴手环保持连接」相符。
 *
 * 整个进入前台的路径包在 try/catch 里：失败时清运行态、写错误原因、stopSelf 并返回
 * START_NOT_STICKY，绝不把异常抛给系统（否则系统会按 START_STICKY 重启形成崩溃循环）。
 *
 * 通知权限由 UI 层负责申请，本服务不主动请求。
 */
class CompanionKeepAliveService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            // 通知上的「停止服务」同样要回滚意图态，否则下次冷启动又自动拉起。
            AppContainer.settings.setKeepAlive(false)
            stopSelf()
            return START_NOT_STICKY
        }

        val prefs = getSharedPreferences(KEEPALIVE_PREFS, Context.MODE_PRIVATE)
        try {
            createChannel()
            val deviceName = intent?.getStringExtra(EXTRA_DEVICE_NAME)
                ?: AppContainer.client.device.value?.name
                ?: "未连接设备"
            val notification = buildNotification(deviceName)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            // 只有成功进入前台后才写运行态；失败时 KEY_RUNNING 保持 false。
            prefs.edit()
                .putBoolean(KEY_RUNNING, true)
                .remove(KEY_LAST_ERROR)
                .apply()
        } catch (e: Exception) {
            // SecurityException（类型权限不足）/ ForegroundServiceStartNotAllowedException
            // （后台启动限制）/ InvalidForegroundServiceTypeException 等统一在此收口。
            prefs.edit()
                .putBoolean(KEY_RUNNING, false)
                .putString(KEY_LAST_ERROR, e.message ?: e.javaClass.simpleName)
                .apply()
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        try {
            getSharedPreferences(KEEPALIVE_PREFS, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_RUNNING, false)
                .remove(KEY_LAST_ERROR)
                .apply()
        } catch (_: Exception) {
            // 进程正在退出时 prefs 写入失败无关紧要，别让 onDestroy 再抛异常。
        }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            "BandBox 伴侣保活",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "保持与手环的通信连接"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(deviceName: String): Notification {
        val stopIntent = Intent(this, CompanionKeepAliveService::class.java)
            .setAction(ACTION_STOP)
        val stopPendingIntent = PendingIntent.getService(
            this,
            REQUEST_STOP,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_nav_home)
            .setContentTitle("BandBox 伴侣运行中")
            .setContentText("当前设备：$deviceName")
            .setSubText("后台保活已开启")
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .addAction(
                NotificationCompat.Action.Builder(
                    R.drawable.ic_nav_home,
                    "停止服务",
                    stopPendingIntent
                ).build()
            )
            .build()
    }

    companion object {
        const val CHANNEL_ID = "bandbox_companion"
        const val NOTIFICATION_ID = 1001
        const val ACTION_STOP = "com.lkjhg.bandbox.action.STOP_COMPANION"
        const val EXTRA_DEVICE_NAME = "device_name"
        const val KEEPALIVE_PREFS = "bandbox_keep_alive"
        const val KEY_RUNNING = "running"

        /** 最近一次启动失败原因，供 UI 提示与状态回弹依据。 */
        const val KEY_LAST_ERROR = "last_error"
        private const val REQUEST_STOP = 1
    }
}
