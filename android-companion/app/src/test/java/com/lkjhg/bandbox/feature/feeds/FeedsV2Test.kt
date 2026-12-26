package com.lkjhg.bandbox.feature.feeds

import com.lkjhg.bandbox.core.net.JsonCache
import com.lkjhg.bandbox.core.transport.CompanionClient
import com.lkjhg.bandbox.core.transport.ConnectedDevice
import com.lkjhg.bandbox.core.transport.ConnectionState
import com.lkjhg.bandbox.core.transport.HeartbeatSnapshot
import com.lkjhg.bandbox.core.transport.IncomingMessage
import com.lkjhg.bandbox.core.transport.SendResult
import com.lkjhg.bandbox.core.transport.TransportStats
import com.lkjhg.bandbox.ui.feeds.FeedFormatters
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.util.Calendar

/** 信息流 V2 改版核心逻辑单测（RSS 初始化标识、连续添加、字段校验、平台排序、格式化）。 */
class FeedsV2Test {

    private class FakeClient : CompanionClient {
        override val connection: StateFlow<ConnectionState> = MutableStateFlow(ConnectionState.CONNECTED)
        override val device: StateFlow<ConnectedDevice?> = MutableStateFlow(null)
        override val stats: StateFlow<TransportStats> = MutableStateFlow(TransportStats(0, 0, null))
        private val flow = MutableSharedFlow<IncomingMessage>(extraBufferCapacity = 8)
        override val incoming: SharedFlow<IncomingMessage> = flow.asSharedFlow()
        override val failureReason: StateFlow<String?> = MutableStateFlow(null)
        override val reconnectAttempt: StateFlow<Int> = MutableStateFlow(0)
        override val reconnectExhausted: StateFlow<Boolean> = MutableStateFlow(false)
        override val heartbeat: StateFlow<HeartbeatSnapshot> = MutableStateFlow(HeartbeatSnapshot())
        override suspend fun send(app: String, json: String): SendResult = SendResult(ok = true)
        override suspend fun probeLink(timeoutMillis: Long): Boolean = true
        override suspend fun ensureConnected(timeoutMillis: Long): Boolean = true
        override fun start() = Unit
        override fun stop() = Unit
        override fun restart() = Unit
    }

    @Test
    fun `rss clearing all feeds does not restore defaults on restart`() {
        val kv = FeedTestSupport.MemoryKeyValueStore()
        val settings = FeedSettings(kv)
        val store = InMemoryRssStore()
        val http = FeedTestSupport.FakeHttp { _, _ -> FeedTestSupport.ok("") }

        // 首次安装：写入 4 个默认源并标记已初始化。
        val firstRepo = RssRepository(http, store, settings, requirePublicHttps = false)
        assertEquals(4, firstRepo.listFeeds().size)
        assertTrue(settings.rssDefaultsInitialized())

        // 用户主动清空全部订阅。
        firstRepo.listFeeds().forEach { firstRepo.removeFeed(it.id) }
        assertTrue(store.listFeeds().isEmpty())

        // 重启后重新构造 RssRepository：不应自动恢复默认源。
        val restartedRepo = RssRepository(http, store, settings, requirePublicHttps = false)
        assertTrue(restartedRepo.listFeeds().isEmpty())
    }

    @Test
    fun `rss upgrade with existing feeds marks initialized and respects subsequent clear`() {
        val kv = FeedTestSupport.MemoryKeyValueStore()
        val settings = FeedSettings(kv)
        val store = InMemoryRssStore()
        val http = FeedTestSupport.FakeHttp { _, _ -> FeedTestSupport.ok("") }

        // 模拟老版本升级前已有用户自定义订阅，但未写初始化标识。
        store.upsertFeed(RssFeed("custom1", "https://example.com/rss.xml", "自定义源"))
        assertFalse(settings.rssDefaultsInitialized())

        val upgradedRepo = RssRepository(http, store, settings, requirePublicHttps = false)
        assertTrue(settings.rssDefaultsInitialized())
        assertEquals(1, upgradedRepo.listFeeds().size)

        upgradedRepo.removeFeed("custom1")
        val restartedRepo = RssRepository(http, store, settings, requirePublicHttps = false)
        assertTrue(restartedRepo.listFeeds().isEmpty())
    }

    @Test
    fun `stock search quick add keeps query and results and validates holding fields independently`() = runBlocking {
        val kv = FeedTestSupport.MemoryKeyValueStore()
        val settings = FeedSettings(kv)
        val client = FakeClient()
        val http = FeedTestSupport.FakeHttp { url, _ ->
            when {
                url.contains("smartbox") -> FeedTestSupport.ok("""v_hint="sh~600519~贵州茅台~gzmt~GP^sh~600903~贵州燃气~gzrq~GP"""")
                url.contains("qt.gtimg.cn") -> FeedTestSupport.ok(FeedTestSupport.readFixture("tencent_custom.txt"))
                url.contains("/currencies") -> FeedTestSupport.ok(FeedTestSupport.readFixture("frankfurter_currencies.json"))
                else -> FeedTestSupport.ok(FeedTestSupport.readFixture("frankfurter_rates.json"))
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val stockRepo = FeedTestSupport.stockRepository(http, store = kv, settings = settings)
        val fxRepo = FeedTestSupport.fxRepository(http, store = kv, settings = settings)
        val hub = FeedHub(client = client, stockRepository = stockRepo, fxRepository = fxRepo, scope = scope)
        val searchRepo = StockSearchRepository(http = http, limiter = FeedTestSupport.noDelayLimiter())
        val vm = FeedsViewModel(
            stockRepository = stockRepo,
            fxRepository = fxRepo,
            feedHub = hub,
            settings = settings,
            client = client,
            stockSearchRepository = searchRepo,
            scopeOverride = scope,
        )
        try {
            // 输入完整代码立即生成直接可添加候选项。
            vm.onCustomInputChange("sh600519")
            assertEquals(1, vm.stock.value.searchItems.size)
            assertEquals("sh600519", vm.stock.value.searchItems.first().code)

            // 快捷添加：保留搜索词与搜索结果。
            val first = StockSearchItem("sh600519", "贵州茅台", "CN", "A股")
            val second = StockSearchItem("sh600903", "贵州燃气", "CN", "A股")
            vm.onCustomInputChange("贵州")
            assertTrue(vm.quickAddSearchItem(first))
            assertEquals("贵州", vm.stock.value.customInput)
            assertTrue(vm.stock.value.customCodes.contains("sh600519"))
            assertNotNull(vm.stock.value.toast)

            // 连续快捷添加不携带持仓输入。
            assertTrue(vm.quickAddSearchItem(second))
            assertEquals(listOf("sh600519", "sh600903"), vm.stock.value.customCodes)
            assertTrue(vm.stock.value.customBuys.isEmpty())
            assertTrue(vm.stock.value.customShares.isEmpty())

            // 字段级校验：买入价与股数各自报错。
            val bad = vm.addStockWithHolding("hk00700", "腾讯控股", "-1", "abc")
            assertFalse(bad.ok)
            assertNotNull(bad.buyError)
            assertNotNull(bad.sharesError)

            val good = vm.addStockWithHolding("hk00700", "腾讯控股", "500.5", "100")
            assertTrue(good.ok)
            assertEquals("500.5", settings.customStockBuys()["hk00700"])
            assertEquals("100", settings.customStockShares()["hk00700"])

            // 达到 12 只上限拦截新增。
            for (i in 0 until 12) {
                vm.quickAddSearchItem(StockSearchItem("sz" + (100000 + i), "测试$i", "CN", "A股"))
            }
            assertEquals(FeedProtocol.MAX_STOCK_ITEMS, vm.stock.value.customCodes.size)
            assertFalse(vm.quickAddSearchItem(StockSearchItem("usAAPL", "Apple", "US", "美股")))
            assertTrue(vm.stock.value.toast?.isError == true)

            vm.clearSearch()
            assertEquals("", vm.stock.value.customInput)
            assertTrue(vm.stock.value.searchItems.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `hot reorder and rss disabling active feed resets filter and keeps failed initial add`() = runBlocking {
        val kv = FeedTestSupport.MemoryKeyValueStore()
        val settings = FeedSettings(kv)
        val rssStore = InMemoryRssStore()
        val http = FeedTestSupport.FakeHttp { url, _ ->
            if (url.contains("example.com/bad")) {
                com.lkjhg.bandbox.core.net.HttpResult(500, "err", "UTF-8", 3)
            } else {
                FeedTestSupport.ok("""[{"title":"T","replies":3,"url":"https://www.v2ex.com/t/1"}]""")
            }
        }
        val hotRepo = HotRepository(http, JsonCache(kv), settings)
        val rssRepo = RssRepository(http, rssStore, settings, requirePublicHttps = false)
        val client = FakeClient()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val hub = FeedHub(
            client = client,
            stockRepository = FeedTestSupport.stockRepository(http, kv, settings),
            fxRepository = FeedTestSupport.fxRepository(http, kv, settings),
            scope = scope,
            hotRepository = hotRepo,
            rssRepository = rssRepo,
        )
        val vm = HotRssViewModel(hotRepo, rssRepo, hub, client, scopeOverride = scope)
        try {
            // 热搜排序保存后立即反映到启用平台列表，停用平台保持在末尾。
            vm.saveHotEnabledOrder(listOf("hn", "v2ex"))
            assertEquals(listOf("hn", "v2ex"), hotRepo.enabledPlatforms().map { it.id })

            // 等待异步本地加载完成。
            withTimeout(2_000L) {
                while (vm.rss.value.feeds.isEmpty()) delay(10L)
            }
            // 筛选到 ithome 后停用该源，应自动切回全部未读。
            vm.selectRssFilter("feed", "ithome")
            assertEquals("feed", vm.rss.value.filter)
            vm.toggleFeedEnabled("ithome", false)
            assertEquals("unread", vm.rss.value.filter)
            assertEquals("", vm.rss.value.selectedFid)

            // 新增自定义源首次刷新失败时，订阅源仍应保留。
            vm.onCustomFeedUrlChange("https://example.com/bad.xml")
            vm.onCustomFeedTitleChange("测试异常源")
            vm.addCustomFeed()
            withTimeout(2_000L) {
                while (vm.rss.value.refreshingFeedId != null) delay(10L)
            }
            assertTrue(rssRepo.listFeeds().any { it.title == "测试异常源" })
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `formatters cover market labels currency relative times and domains`() {
        assertEquals("沪 · 600519", FeedFormatters.stockSubtitle("sh600519"))
        assertEquals("沪市 · 600519", FeedFormatters.stockSubtitle("sh600519", fullMarket = true))
        assertEquals("港 · 00700", FeedFormatters.stockSubtitle("hk00700"))
        assertEquals("美 · AAPL", FeedFormatters.stockSubtitle("usAAPL"))
        assertEquals("¥145,000.00", FeedFormatters.formatMoney(BigDecimal("145000"), "sh600519"))
        assertEquals("HK$42,000.00", FeedFormatters.formatMoney(BigDecimal("42000"), "hk00700"))
        assertEquals("\$22,400.00", FeedFormatters.formatMoney(BigDecimal("22400"), "usAAPL"))
        assertEquals("www.ithome.com", FeedFormatters.extractDomain("https://www.ithome.com/rss/"))

        val zone = FeedTime.BEIJING
        val now = Calendar.getInstance(zone).apply {
            set(2026, Calendar.DECEMBER, 26, 15, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val today = Calendar.getInstance(zone).apply {
            set(2026, Calendar.DECEMBER, 26, 14, 32, 0)
        }.timeInMillis
        val yesterday = Calendar.getInstance(zone).apply {
            set(2026, Calendar.DECEMBER, 25, 22, 10, 0)
        }.timeInMillis
        val earlier = Calendar.getInstance(zone).apply {
            set(2026, Calendar.DECEMBER, 20, 9, 0, 0)
        }.timeInMillis
        val prevYear = Calendar.getInstance(zone).apply {
            set(2025, Calendar.NOVEMBER, 5, 9, 0, 0)
        }.timeInMillis

        assertEquals("14:32", FeedFormatters.formatRelativeRssTime(today, now))
        assertEquals("昨天", FeedFormatters.formatRelativeRssTime(yesterday, now))
        assertEquals("12-20", FeedFormatters.formatRelativeRssTime(earlier, now))
        assertEquals("2025-11-05", FeedFormatters.formatRelativeRssTime(prevYear, now))
        assertEquals("时间未知", FeedFormatters.formatRelativeRssTime(null, now, timeUnknown = true))
    }
}
