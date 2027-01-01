package com.lkjhg.bandbox.core.di

import android.content.Context
import com.lkjhg.bandbox.BuildConfig
import com.lkjhg.bandbox.core.log.InMemoryLogBus
import com.lkjhg.bandbox.core.log.LogBus
import com.lkjhg.bandbox.core.net.AndroidNetworkProbe
import com.lkjhg.bandbox.core.net.HttpClient
import com.lkjhg.bandbox.core.net.JsonCache
import com.lkjhg.bandbox.core.net.SharedPreferencesKeyValueStore
import com.lkjhg.bandbox.feature.feeds.FeedHub
import com.lkjhg.bandbox.feature.feeds.FeedSettings
import com.lkjhg.bandbox.feature.feeds.FxRepository
import com.lkjhg.bandbox.feature.feeds.HotRepository
import com.lkjhg.bandbox.feature.feeds.RssRepository
import com.lkjhg.bandbox.feature.feeds.SqliteRssStore
import com.lkjhg.bandbox.feature.feeds.StockRepository
import com.lkjhg.bandbox.feature.feeds.StockSearchRepository
import com.lkjhg.bandbox.feature.holidays.HolidayRepository
import com.lkjhg.bandbox.feature.holidays.HolidaySync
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
import java.util.concurrent.atomic.AtomicBoolean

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

    /** 信息流配置（自选股 / 汇率基准与关注币种）与只读上游仓库。 */
    lateinit var feedSettings: FeedSettings
        private set
    lateinit var stockRepository: StockRepository
        private set
    lateinit var fxRepository: FxRepository
        private set
    lateinit var stockSearchRepository: StockSearchRepository
        private set
    lateinit var hotRepository: HotRepository
        private set
    lateinit var rssRepository: RssRepository
        private set

    /** 信息流消息中枢：进程级订阅 `bandbox-feed`，不依赖页面打开。 */
    lateinit var feedHub: FeedHub
        private set

    /** 节假日仓库与应用级同步调度器：订阅连接/心跳自动推送 `bandbox-holiday`。 */
    lateinit var holidayRepository: HolidayRepository
        private set
    lateinit var holidaySync: HolidaySync
        private set

    private val appInForeground = AtomicBoolean(false)
    private var xiaomiBridgeRef: AndroidXiaomiWearBridge? = null

    /** 主界面前后台状态更新；若此前在后台跳过了设备管理授权弹窗，回前台立即补连。 */
    fun onAppForegroundChanged(foreground: Boolean) {
        appInForeground.set(foreground)
        if (foreground &&
            ::client.isInitialized &&
            xiaomiBridgeRef?.consumeForegroundPermissionRetry() == true
        ) {
            client.restart()
        }
    }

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
        val xiaomiBridge = AndroidXiaomiWearBridge(
            appContext,
            logs,
            isForeground = { appInForeground.get() },
        )
        xiaomiBridgeRef = xiaomiBridge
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
                } else if (BuildConfig.DEBUG) {
                    MockWearTransport(logs = logs)
                } else {
                    // Release builds are fixed to the real Xiaomi Wear channel.
                    XiaomiWearTransport(logs, xiaomiBridge)
                }
            },
        )
        keepAlive = AndroidKeepAliveController(appContext)
        watchAutoLauncher = WatchAutoLauncher(client, settings)
        remotePrefs = RemotePrefs(appContext)
        remoteRouter = RemoteCommandRouter.create(appContext, client, remotePrefs)

        // 信息流底座：配置与缓存分库存储；HTTP 只读公网行情 / 汇率，不带任何用户标识。
        val feedStore = SharedPreferencesKeyValueStore(appContext)
        feedSettings = FeedSettings(feedStore)
        val feedCache = JsonCache(
            SharedPreferencesKeyValueStore(appContext, SharedPreferencesKeyValueStore.DEFAULT_NAME + "_cache"),
        )
        val feedHttp = HttpClient(userAgent = "BandBox-Companion/${BuildConfig.VERSION_NAME}")
        val network = AndroidNetworkProbe(appContext)
        stockRepository = StockRepository(feedHttp, feedCache, feedSettings, network = network)
        fxRepository = FxRepository(feedHttp, feedCache, feedSettings, network = network)
        stockSearchRepository = StockSearchRepository(feedHttp, network = network)
        hotRepository = HotRepository(feedHttp, feedCache, feedSettings, network = network)
        val rssStore = SqliteRssStore(appContext)
        rssRepository = RssRepository(feedHttp, rssStore, feedSettings, network = network)
        feedHub = FeedHub(
            client = client,
            stockRepository = stockRepository,
            fxRepository = fxRepository,
            logs = logs,
            hotRepository = hotRepository,
            rssRepository = rssRepository,
        )
        holidayRepository = HolidayRepository(feedHttp, feedCache, network)
        holidaySync = HolidaySync(
            client = client,
            loadHolidays = { center -> holidayRepository.load(center) },
            logs = logs,
        )

        // 通信客户端随应用启动；用户上次打开了保活开关才拉起前台服务。
        client.start()
        remoteRouter.start()
        feedHub.start()
        holidaySync.start()
        if (settings.keepAlive.value) keepAlive.start()
    }
}
