package com.lkjhg.bandbox.feature.remote

import android.app.Application
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.lifecycle.AndroidViewModel
import com.lkjhg.bandbox.core.di.AppContainer
import com.lkjhg.bandbox.core.transport.CompanionClient
import com.lkjhg.bandbox.core.transport.ConnectionState
import com.lkjhg.bandbox.core.transport.ConnectedDevice
import com.lkjhg.bandbox.core.transport.HeartbeatSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 五键翻页器页面状态。
 *
 * - 手势参数（幅度 / 时长 / 反转）读写统一走 [RemotePrefs]；
 * - 无障碍 / 息屏状态轮询刷新（服务实例与 PowerManager 均无公开变更事件）；
 * - 作用域随 [onCleared] 取消，轮询 Job 一并回收。
 */
class RemoteViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext: Context = application.applicationContext
    private val prefs: RemotePrefs = AppContainer.remotePrefs
    private val client: CompanionClient = AppContainer.client

    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val prefsState: StateFlow<RemotePrefsState> = prefs.state
    val connection: StateFlow<ConnectionState> = client.connection
    val device: StateFlow<ConnectedDevice?> = client.device
    val heartbeat: StateFlow<HeartbeatSnapshot> = client.heartbeat
    val failureReason: StateFlow<String?> = client.failureReason
    val reconnectAttempt: StateFlow<Int> = client.reconnectAttempt
    val reconnectExhausted: StateFlow<Boolean> = client.reconnectExhausted

    private val _a11yEnabled = MutableStateFlow(RemoteAccessibilityService.isRunning())
    val a11yEnabled: StateFlow<Boolean> = _a11yEnabled.asStateFlow()

    private val _screenOn = MutableStateFlow(isScreenOn())
    val screenOn: StateFlow<Boolean> = _screenOn.asStateFlow()

    private var pollJob: Job? = null

    init {
        pollJob = scope.launch {
            while (isActive) {
                _a11yEnabled.value = RemoteAccessibilityService.isRunning()
                _screenOn.value = isScreenOn()
                delay(POLL_INTERVAL_MS)
            }
        }
    }

    fun setAmplitudePercent(value: Int) = prefs.setAmplitudePercent(value)

    /** null 恢复默认时长。 */
    fun setDurationMs(value: Int?) = prefs.setDurationMs(value)

    fun setInvertVertical(value: Boolean) = prefs.setInvertVertical(value)

    fun setInvertHorizontal(value: Boolean) = prefs.setInvertHorizontal(value)

    /** 跳转系统无障碍设置页，使用户能开启本服务。 */
    fun openAccessibilitySettings() {
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { appContext.startActivity(intent) }
    }

    /**
     * 可派发状态：亮屏且未锁屏。与 [RemoteCommandRouter.canInject] 共用同一判据，
     * 避免出现「页面显示已亮屏、实际因锁屏不派发」的口径分叉。
     */
    private fun isScreenOn(): Boolean = RemoteCommandRouter.canInject(appContext)

    override fun onCleared() {
        pollJob?.cancel()
        scope.cancel()
        super.onCleared()
    }

    private companion object {
        /** 无障碍 / 息屏状态轮询间隔。 */
        const val POLL_INTERVAL_MS = 500L
    }
}
