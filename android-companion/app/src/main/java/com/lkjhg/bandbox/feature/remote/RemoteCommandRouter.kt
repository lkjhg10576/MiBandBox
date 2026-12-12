package com.lkjhg.bandbox.feature.remote

import android.app.KeyguardManager
import android.content.Context
import android.os.PowerManager
import com.lkjhg.bandbox.core.transport.CompanionClient
import com.lkjhg.bandbox.core.transport.IncomingMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * `bandbox-remote` 指令路由器：订阅 [CompanionClient.incoming]，把五键指令
 * 翻译成无障碍手势，并向手环回执。
 *
 * 处理链：app/type/cmd 校验 → id 去重 → 无障碍状态 → 息屏状态 → 节流 → 派发 → 回执。
 * 回执原因严格取 [RemoteProtocol.ACK_REASONS]（a11y-disabled / screen-off / gesture-failed）。
 *
 * 为可 JVM 单测，服务可用性 / 屏幕状态 / 显示信息 / 派发 / 参数 / 时钟全部为注入式 lambda。
 */
class RemoteCommandRouter(
    private val client: CompanionClient,
    private val scope: CoroutineScope,
    private val serviceAvailable: () -> Boolean,
    private val screenOn: () -> Boolean,
    private val display: () -> GestureEngine.DisplayInfo,
    private val dispatch: suspend (GestureEngine.GesturePlan) -> Boolean,
    private val config: () -> GestureEngine.GestureConfig,
    private val clock: () -> Long = System::currentTimeMillis,
    private val ackTimeoutMs: Long = ACK_TIMEOUT_MS,
) {

    private var collectJob: Job? = null
    private val throttler = GestureThrottler(clock)
    private val seenIds = ArrayDeque<String>()

    /** 启动订阅。重复调用幂等。 */
    fun start() {
        if (collectJob?.isActive == true) return
        collectJob = scope.launch {
            client.incoming.collect { msg -> handleIncoming(msg) }
        }
    }

    /** 停止订阅并释放 Job。 */
    fun stop() {
        collectJob?.cancel()
        collectJob = null
    }

    /**
     * 处理一条入站消息。导出给单测直接驱动，避免依赖 SharedFlow 时序。
     * 非 `bandbox-remote` / 非合法 cmd / 重复 id 一律忽略（不回执）。
     */
    suspend fun handleIncoming(msg: IncomingMessage) {
        if (msg.app != RemoteProtocol.APP_ID) return
        val check = RemoteProtocol.validateCmd(msg.json)
        if (!check.ok) return
        val cmd = check.cmd ?: return
        if (!dedupe(cmd.id)) return

        if (!serviceAvailable()) {
            ack(cmd.id, ok = false, reason = RemoteProtocol.ACK_REASONS.A11Y_DISABLED)
            return
        }
        if (!screenOn()) {
            ack(cmd.id, ok = false, reason = RemoteProtocol.ACK_REASONS.SCREEN_OFF)
            return
        }

        val action = GestureEngine.GestureAction.fromWire(cmd.action) ?: return
        val currentConfig = config()
        if (!throttler.accept(action, currentConfig.throttleMs, clock())) return

        val plan = GestureEngine.plan(action, currentConfig, display())
        if (plan == null) {
            ack(cmd.id, ok = false, reason = RemoteProtocol.ACK_REASONS.GESTURE_FAILED)
            return
        }
        val ok = try {
            dispatch(plan)
        } catch (_: Exception) {
            false
        }
        ack(
            cmd.id,
            ok = ok,
            reason = if (ok) RemoteProtocol.ACK_REASONS.OK else RemoteProtocol.ACK_REASONS.GESTURE_FAILED,
        )
    }

    private suspend fun ack(id: String, ok: Boolean, reason: String) {
        val json = RemoteProtocol.encodeAck(id, ok, reason) ?: return
        withTimeoutOrNull(ackTimeoutMs) {
            runCatching { client.send(RemoteProtocol.APP_ID, json) }
        }
    }

    /** 按 id 去重（有界 LRU），返回 true 表示首次见到。 */
    private fun dedupe(id: String): Boolean {
        if (seenIds.contains(id)) return false
        seenIds.addLast(id)
        while (seenIds.size > MAX_SEEN_IDS) seenIds.removeFirst()
        return true
    }

    companion object {
        /** 等待回执发送的超时。 */
        const val ACK_TIMEOUT_MS = 3_000L

        /** 等待系统手势回调的超时。 */
        const val DISPATCH_TIMEOUT_MS = 2_000L

        private const val MAX_SEEN_IDS = 256

        /**
         * 生产装配：显示 / 派发 / 屏幕状态取自 [RemoteAccessibilityService] 与系统服务。
         */
        fun create(
            context: Context,
            client: CompanionClient,
            prefs: RemotePrefs,
            scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
        ): RemoteCommandRouter {
            val appContext = context.applicationContext
            return RemoteCommandRouter(
                client = client,
                scope = scope,
                serviceAvailable = { RemoteAccessibilityService.isRunning() },
                screenOn = { canInject(appContext) },
                display = {
                    RemoteAccessibilityService.current()?.displayInfo()
                        ?: GestureEngine.DisplayInfo(0, 0, GestureEngine.Rotation.ROTATION_0)
                },
                dispatch = { plan -> dispatchViaService(plan) },
                config = { prefs.config },
            )
        }

        private fun isScreenOn(context: Context): Boolean {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
            return pm.isInteractive
        }

        /**
         * 可用于注入手势：亮屏 **且** 未锁屏。计划要求「已锁屏 / 息屏」都不派发；
         * 只判 [PowerManager.isInteractive] 会漏掉「亮屏但停在锁屏页」这一态
         * （此时注入的手势打在锁屏界面上，既点不中目标也不该越过锁屏）。
         */
        fun canInject(context: Context): Boolean =
            gateAllows(isScreenOn(context), isKeyguardLocked(context))

        /** 纯判据，便于 JVM 单测：亮屏且未锁屏才允许注入。 */
        fun gateAllows(screenOn: Boolean, keyguardLocked: Boolean): Boolean = screenOn && !keyguardLocked

        private fun isKeyguardLocked(context: Context): Boolean {
            val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager ?: return false
            return km.isKeyguardLocked
        }

        /** 把无障碍服务的回调式 dispatch 桥接成挂起调用，并加超时。 */
        private suspend fun dispatchViaService(plan: GestureEngine.GesturePlan): Boolean {
            val service = RemoteAccessibilityService.current() ?: return false
            return withTimeoutOrNull(DISPATCH_TIMEOUT_MS) {
                suspendCancellableCoroutine { continuation ->
                    val queued = try {
                        service.dispatch(plan) { ok ->
                            if (continuation.isActive) continuation.resume(ok)
                        }
                    } catch (_: Exception) {
                        false
                    }
                    if (!queued && continuation.isActive) continuation.resume(false)
                }
            } ?: false
        }
    }
}
