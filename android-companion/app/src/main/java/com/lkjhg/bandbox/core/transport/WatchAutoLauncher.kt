package com.lkjhg.bandbox.core.transport

import com.lkjhg.bandbox.core.settings.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * 伴侣 App 打开时自动唤醒手环并打开手环端 BandBox「从手机传输」页的前台协调器。
 *
 * 规则：
 * - 只在 [onAppForegrounded]（后台 → 前台，或冷启动进入前台）且 [SettingsStore.autoLaunchWatch]
 *   为 true 时登记一次待拉起；
 * - 若此时已经 [ConnectionState.CONNECTED]，立即调用 [CompanionClient.launchWatchApp]；
 *   若仍在连接中（冷启动常见），保持等待直到连上后自动触发；
 * - 每次进前台最多触发一次：屏幕旋转等配置重建不调 [onAppBackgrounded]，不重复拉起；
 *   同一前台会话内蓝牙瞬断重连也不重复拉起；
 * - 用户退出到后台（[onAppBackgrounded]）或关闭开关（[onAutoLaunchSettingChanged]）时，
 *   立即取消尚未执行的等待任务，避免在后台误唤醒手环。
 */
class WatchAutoLauncher(
    private val client: CompanionClient,
    private val settings: SettingsStore,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val uri: String = CompanionClient.DEFAULT_WATCH_URI,
) {

    private val lock = Any()
    private var inForeground = false
    private var pendingLaunch = false
    private var waiterJob: Job? = null

    /**
     * 伴侣 App 主界面进入前台（`MainActivity.onStart`）。
     * 重复进入（如配置变更重建时并未经历 `onStop`）保持幂等，不重复拉起。
     */
    fun onAppForegrounded() {
        val armed = synchronized(lock) {
            if (inForeground) return
            inForeground = true
            if (!settings.autoLaunchWatch.value) {
                pendingLaunch = false
                return
            }
            pendingLaunch = true
            true
        }
        if (armed) startWaiter()
    }

    /**
     * 伴侣 App 主界面真正退到后台（`MainActivity.onStop` 且非配置变更）。
     * 清空未完成的待拉起任务，保证后台重连不会意外唤醒手环。
     */
    fun onAppBackgrounded() {
        synchronized(lock) {
            inForeground = false
            pendingLaunch = false
            waiterJob?.cancel()
            waiterJob = null
        }
    }

    /** 设置开关变更时同步取消未完成的待拉起等待。 */
    fun onAutoLaunchSettingChanged(enabled: Boolean) {
        if (enabled) return
        synchronized(lock) {
            pendingLaunch = false
            waiterJob?.cancel()
            waiterJob = null
        }
    }

    /** 手动触发一次唤醒并打开手环端「从手机传输」页（如诊断页测试按钮）。 */
    suspend fun launchNow(): SendResult = client.launchWatchApp(uri)

    private fun startWaiter() {
        val job = synchronized(lock) {
            if (!inForeground || !pendingLaunch || !settings.autoLaunchWatch.value) return
            waiterJob?.cancel()
            val created = scope.launch(start = CoroutineStart.LAZY) {
                try {
                    awaitConnectedAndLaunch()
                } finally {
                    synchronized(lock) {
                        if (waiterJob === coroutineContext[Job]) {
                            waiterJob = null
                        }
                    }
                }
            }
            waiterJob = created
            created
        }
        job.start()
    }

    private suspend fun awaitConnectedAndLaunch() {
        var shouldRun = false
        combine(client.connection, settings.autoLaunchWatch) { connection, enabled ->
            when {
                !enabled -> false
                connection == ConnectionState.CONNECTED -> true
                else -> null
            }
        }.first { decision ->
            if (decision != null) {
                shouldRun = decision
                true
            } else {
                false
            }
        }
        if (!shouldRun) return

        val allowed = synchronized(lock) {
            if (!inForeground || !pendingLaunch || !settings.autoLaunchWatch.value) {
                false
            } else {
                pendingLaunch = false
                true
            }
        }
        if (!allowed) return
        client.launchWatchApp(uri)
    }
}
