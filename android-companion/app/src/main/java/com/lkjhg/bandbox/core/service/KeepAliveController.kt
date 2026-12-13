package com.lkjhg.bandbox.core.service

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * 前台保活服务控制器抽象。
 *
 * [running] 是**真实运行态**（服务是否已进入前台），页面开关必须采集它而不是
 * 「用户意图」设置；[error] 是最近一次启动失败原因，供 UI 提示并触发回弹。
 */
interface KeepAliveController {
    val running: StateFlow<Boolean>
    val error: StateFlow<String?>

    fun isRunning(): Boolean = running.value

    /** @return true 表示已把启动请求交给系统（不代表异步进入前台一定成功）。 */
    fun start(): Boolean

    fun stop()

    /**
     * 校准：意图态为开但服务没跑（进程被回收 / 服务被杀）就重新拉起；
     * 服务在跑则投递一次刷新，让 1px 悬浮窗与最新授权状态对齐。
     */
    fun sync()
}

/**
 * 空实现占位：Phase 1.1 不启动任何服务，[running] 恒为 false。
 */
class NoopKeepAliveController : KeepAliveController {
    override val running: StateFlow<Boolean> = MutableStateFlow(false)
    override val error: StateFlow<String?> = MutableStateFlow(null)
    override fun start(): Boolean = false
    override fun stop() = Unit
    override fun sync() = Unit
}
