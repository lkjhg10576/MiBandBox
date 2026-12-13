package com.lkjhg.bandbox.core.service

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import androidx.core.content.ContextCompat
import com.lkjhg.bandbox.core.di.AppContainer
import com.lkjhg.bandbox.core.settings.SettingsStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 前台保活服务控制器。
 *
 * 运行态真值 = [CompanionKeepAliveService.KEEPALIVE_PREFS] 里的 KEY_RUNNING：
 * 服务成功进入前台后写 true，启动失败 / onDestroy 写 false。控制器注册
 * [SharedPreferences.OnSharedPreferenceChangeListener] 把该值同步到 [running]
 * StateFlow，页面据此显示实际运行态（而不是 [SettingsStore.keepAlive] 的意图态）。
 *
 * 启动失败时回滚 KEY_RUNNING、写入 KEY_LAST_ERROR，并把 SettingsStore.keepAlive
 * 置回 false，让开关自动回弹；[error] 驱动 UI 的失败提示。
 */
class AndroidKeepAliveController(
    private val context: Context,
) : KeepAliveController {

    /** 用户意图态（设置）在 di 容器里；运行态真值走 prefs，见 [running]。 */
    private val settings: SettingsStore get() = AppContainer.settings

    private val prefs: SharedPreferences =
        context.getSharedPreferences(CompanionKeepAliveService.KEEPALIVE_PREFS, Context.MODE_PRIVATE)

    // 不从这里读 prefs 初值：控制器在进程启动时构造，此时旧进程的 running 标记
    // 已随进程死亡失效（服务与进程同生共死），直接采信会让开关显示「运行中」而
    // 实际没有服务。真实状态由服务写入 prefs、经下面的 listener 同步进来。
    private val _running = MutableStateFlow(false)
    override val running: StateFlow<Boolean> = _running.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    override val error: StateFlow<String?> = _error.asStateFlow()

    private val prefListener =
        SharedPreferences.OnSharedPreferenceChangeListener { sp, key ->
            when (key) {
                CompanionKeepAliveService.KEY_RUNNING ->
                    _running.value = sp.getBoolean(CompanionKeepAliveService.KEY_RUNNING, false)
                CompanionKeepAliveService.KEY_LAST_ERROR -> {
                    val message = sp.getString(CompanionKeepAliveService.KEY_LAST_ERROR, null)
                    _error.value = message
                    // 服务内 startForeground 异步失败时也要回滚用户意图态与运行态：
                    // 失败路径的 KEY_RUNNING=false 往往是一次「同值写入」（服务从未写 true），
                    // 不会触发上面的 KEY_RUNNING 分支，只能在这里一并落定。
                    if (message != null) {
                        _running.value = false
                        settings.setKeepAlive(false)
                    }
                }
                else -> Unit
            }
        }

    init {
        prefs.registerOnSharedPreferenceChangeListener(prefListener)
    }

    override fun start(): Boolean {
        // 清掉上一次的失败原因，成功路径由服务再清一次，失败则写新值。
        prefs.edit().remove(CompanionKeepAliveService.KEY_LAST_ERROR).apply()
        // 设备名不再写死进 Intent：服务的通知会订阅连接状态实时刷新（冷启动时通常还没连上）。
        val intent = Intent(context, CompanionKeepAliveService::class.java)
        return try {
            ContextCompat.startForegroundService(context, intent)
            // 运行态不能只依赖 listener：进程死亡 / START_STICKY 重启后服务会再次
            // putBoolean(running, true)，同值写入不产生 keysModified，listener 不回调，
            // _running 会一直停在 false（开关永久显示关闭且点不到开）。提交成功后直接校准。
            _running.value = true
            // 同时持久化用户意图：冷启动时 AppContainer.init 靠 settings.keepAlive
            // 决定是否自动拉起；只写运行态不落设置会导致「后台保活」跨重启失效。
            settings.setKeepAlive(true)
            true
        } catch (e: Exception) {
            fail("无法启动前台服务：${e.message ?: e.javaClass.simpleName}")
            false
        }
    }

    override fun stop() {
        context.stopService(Intent(context, CompanionKeepAliveService::class.java))
        prefs.edit()
            .putBoolean(CompanionKeepAliveService.KEY_RUNNING, false)
            .remove(CompanionKeepAliveService.KEY_LAST_ERROR)
            .apply()
        settings.setKeepAlive(false)
    }

    /**
     * 校准保活服务与悬浮窗：
     * - 运行中：投递一次同步，让服务按最新悬浮窗授权挂上 / 撤下 1px 视图；
     * - 意图开但没跑（进程被回收、服务被系统停止）：重新拉起前台服务。
     */
    override fun sync() {
        val intent = Intent(context, CompanionKeepAliveService::class.java)
        if (_running.value) {
            runCatching { context.startService(intent) }
        } else if (settings.keepAlive.value) {
            start()
        }
    }

    /** 统一失败收口：清运行态、记原因、回滚用户意图态。 */
    private fun fail(message: String) {
        prefs.edit()
            .putBoolean(CompanionKeepAliveService.KEY_RUNNING, false)
            .putString(CompanionKeepAliveService.KEY_LAST_ERROR, message)
            .apply()
        settings.setKeepAlive(false)
    }
}
