package com.lkjhg.bandbox.core.di

import android.content.Context
import com.lkjhg.bandbox.BuildConfig
import com.lkjhg.bandbox.core.log.InMemoryLogBus
import com.lkjhg.bandbox.core.log.LogBus
import com.lkjhg.bandbox.feature.remote.RemoteCommandRouter
import com.lkjhg.bandbox.feature.remote.RemotePrefs
import com.lkjhg.bandbox.core.service.AndroidKeepAliveController
import com.lkjhg.bandbox.core.service.KeepAliveController
import com.lkjhg.bandbox.core.settings.PrefsSettingsStore
import com.lkjhg.bandbox.core.settings.SettingsStore
import com.lkjhg.bandbox.core.transport.AndroidXiaomiWearBridge
import com.lkjhg.bandbox.core.transport.CompanionClient
import com.lkjhg.bandbox.core.transport.MockWearTransport
import com.lkjhg.bandbox.core.transport.WatchAutoLauncher
import com.lkjhg.bandbox.core.transport.WearCompanionClient
import com.lkjhg.bandbox.core.transport.XiaomiWearTransport

/**
 * 全局依赖容器（手写 DI，避免引入 Hilt/Kilt 增加构建面）。
 *
 * [client] 由 [WearCompanionClient] 按设置选择 Mock / 小米穿戴通道；
 * [keepAlive] 为真实前台服务控制器。页面只依赖这里的类型，不感知实现。
 */
object AppContainer {

    lateinit var client: CompanionClient
        private set
    lateinit var settings: SettingsStore
        private set
    lateinit var logs: LogBus
        private set
    lateinit var keepAlive: KeepAliveController
        private set
    lateinit var watchAutoLauncher: WatchAutoLauncher
        private set

    /** 五键翻页器参数与指令路由器（应用级常驻，随进程存活）。 */
    lateinit var remotePrefs: RemotePrefs
        private set
    lateinit var remoteRouter: RemoteCommandRouter
        private set

    fun init(context: Context) {
        if (::client.isInitialized) return
        val appContext = context.applicationContext
        settings = PrefsSettingsStore(appContext)
        // 正式包不允许停留在模拟通道（老版本预置的 "mock"/"auto" 在这里纠正）。
        if (!BuildConfig.DEBUG &&
            !settings.transportMode.value.equals(WearCompanionClient.MODE_XIAOMI, ignoreCase = true)
        ) {
            settings.setTransportMode(WearCompanionClient.MODE_XIAOMI)
        }
        logs = InMemoryLogBus()
        val xiaomiBridge = AndroidXiaomiWearBridge(appContext, logs)
        client = WearCompanionClient(
            settings,
            logs,
            transportFactory = { mode ->
                val resolved = if (mode.equals(WearCompanionClient.MODE_AUTO, ignoreCase = true)) {
                    BuildConfig.BANDBOX_TRANSPORT
                } else {
                    mode
                }
                if (resolved.equals(WearCompanionClient.MODE_XIAOMI, ignoreCase = true)) {
                    XiaomiWearTransport(logs, xiaomiBridge)
                } else {
                    MockWearTransport(logs = logs)
                }
            },
        )
        keepAlive = AndroidKeepAliveController(appContext)
        watchAutoLauncher = WatchAutoLauncher(client, settings)
        remotePrefs = RemotePrefs(appContext)
        remoteRouter = RemoteCommandRouter.create(appContext, client, remotePrefs)

        // 通信客户端随应用启动；用户上次打开了保活开关才拉起前台服务。
        client.start()
        remoteRouter.start()
        if (settings.keepAlive.value) keepAlive.start()
    }
}
