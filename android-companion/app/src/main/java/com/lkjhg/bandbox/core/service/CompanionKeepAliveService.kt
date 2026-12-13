package com.lkjhg.bandbox.core.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.lkjhg.bandbox.R
import com.lkjhg.bandbox.core.di.AppContainer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * 按需开启的前台保活服务。
 *
 * 只在用户打开「后台保活服务」后由 [AndroidKeepAliveController] 启动：
 * - 低优先级常驻通知，标题固定「BandBox 伴侣运行中」，内容显示当前设备名与连接状态；
 *   服务启动时手环往往还没连上，因此通知会**随后台连接状态实时刷新**
 *   （文案真源 [KeepAliveNotificationText]，观察 `client.connection` / `client.device`）；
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
 * 保活增强：用户授予「显示在其他应用上层」后，服务额外挂一个 1×1 像素、
 * 不可点不可聚焦的透明悬浮窗，让系统把进程视为前台可见，降低后续被清理的概率。
 * 悬浮窗权限由 UI 层引导申请；未授权时只是不加窗，不影响前台服务本身。
 *
 * 通知权限由 UI 层负责申请，本服务不主动请求。
 */
class CompanionKeepAliveService : Service() {

    private var windowManager: WindowManager? = null
    private var overlayView: View? = null

    /** 通知刷新协程（随服务生命周期回收）。 */
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var notifyJob: Job? = null

    /** 最近一次写进通知的正文，连接快照同文案时不再重复 notify。 */
    private var lastNotificationText: String? = null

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
            val contentText = currentNotificationText()
            lastNotificationText = contentText
            val notification = buildNotification(contentText)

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
            syncOverlay()
            // 连接状态晚于服务启动才就绪（冷启动时 SDK 还在连）：订阅并实时刷新通知。
            startNotificationUpdates()
        } catch (e: Exception) {
            // SecurityException（类型权限不足）/ ForegroundServiceStartNotAllowedException
            // （后台启动限制）/ InvalidForegroundServiceTypeException 等统一在此收口。
            removeOverlay()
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
        notifyJob?.cancel()
        notifyJob = null
        serviceScope.cancel()
        removeOverlay()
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

    /**
     * 1px 悬浮窗与授权状态对齐：有权限就挂、没有（或运行中被撤销）就撤。
     * 幂等，重复调用不会重复 addView。
     */
    private fun syncOverlay() {
        if (!KeepAlivePermissions.canDrawOverlays(this)) {
            removeOverlay()
            return
        }
        if (overlayView != null) return
        try {
            val manager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
            // 1×1 像素 + 1/255 alpha：肉眼不可见，但窗口确实可见，系统按前台进程看待。
            val view = View(this).apply { setBackgroundColor(OVERLAY_ALPHA_COLOR) }
            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            }
            val params = WindowManager.LayoutParams(
                1,
                1,
                type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = 0
                y = 0
            }
            manager.addView(view, params)
            windowManager = manager
            overlayView = view
        } catch (_: Exception) {
            // 权限被系统临时收回 / ROM 拒绝叠加窗：保活流程继续，只是少一层保险。
            windowManager = null
            overlayView = null
        }
    }

    private fun removeOverlay() {
        try {
            overlayView?.let { view -> windowManager?.removeView(view) }
        } catch (_: Exception) {
        }
        overlayView = null
        windowManager = null
    }

    /**
     * 当前连接快照对应的通知正文；服务启动与后续刷新共用同一口径。
     */
    private fun currentNotificationText(): String =
        KeepAliveNotificationText.content(
            AppContainer.client.connection.value,
            AppContainer.client.device.value?.name,
        )

    /**
     * 订阅连接状态与设备名：手环连上 / 断开 / 重连时刷新常驻通知。
     * 冷启动时服务往往先于 SDK 连上，通知不能停在启动瞬间的「未连接设备」。
     */
    private fun startNotificationUpdates() {
        if (notifyJob?.isActive == true) return
        notifyJob = serviceScope.launch {
            combine(
                AppContainer.client.connection,
                AppContainer.client.device,
            ) { connection, device ->
                KeepAliveNotificationText.content(connection, device?.name)
            }
                .distinctUntilChanged()
                .collect { contentText -> updateNotification(contentText) }
        }
    }

    /** 用同一通知 id 更新前台服务通知（不重复提醒、保持常驻）。 */
    private fun updateNotification(contentText: String) {
        if (contentText == lastNotificationText) return
        lastNotificationText = contentText
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(NOTIFICATION_ID, buildNotification(contentText))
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

    private fun buildNotification(contentText: String): Notification {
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
            .setContentText(contentText)
            .setSubText("后台保活已开启")
            .setOnlyAlertOnce(true)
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
        const val KEEPALIVE_PREFS = "bandbox_keep_alive"
        const val KEY_RUNNING = "running"

        /** 最近一次启动失败原因，供 UI 提示与状态回弹依据。 */
        const val KEY_LAST_ERROR = "last_error"
        private const val REQUEST_STOP = 1

        /** 1px 悬浮窗底色：alpha = 1/255，肉眼不可见但窗口真实可见。 */
        private const val OVERLAY_ALPHA_COLOR = 0x01000000
    }
}
