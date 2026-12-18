package com.lkjhg.bandbox.feature.feeds

import com.lkjhg.bandbox.core.transport.CompanionClient
import com.lkjhg.bandbox.core.transport.ConnectedDevice
import com.lkjhg.bandbox.core.transport.ConnectionState
import com.lkjhg.bandbox.core.transport.HeartbeatSnapshot
import com.lkjhg.bandbox.core.transport.IncomingMessage
import com.lkjhg.bandbox.core.transport.SendResult
import com.lkjhg.bandbox.core.transport.TransportStats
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** [FeedsViewModel] 自选股买入价 / 已买入股数录入、编辑与同步到手环单测。 */
class FeedsViewModelTest {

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
        val sent = java.util.concurrent.CopyOnWriteArrayList<Pair<String, String>>()

        override suspend fun send(app: String, json: String): SendResult {
            sent += app to json
            return SendResult(ok = true)
        }

        override suspend fun probeLink(timeoutMillis: Long): Boolean = true
        override suspend fun ensureConnected(timeoutMillis: Long): Boolean = true
        override fun start() = Unit
        override fun stop() = Unit
        override fun restart() = Unit
    }

    @Test
    fun `add and edit custom stock holding persists buy and shares and pushes to band`() = runBlocking {
        val store = FeedTestSupport.MemoryKeyValueStore()
        val settings = FeedSettings(store)
        val client = FakeClient()
        val customBody = FeedTestSupport.readFixture("tencent_custom.txt")
        val cnBody = FeedTestSupport.readFixture("tencent_cn.txt")
        val fxCur = FeedTestSupport.readFixture("frankfurter_currencies.json")
        val fxRates = FeedTestSupport.readFixture("frankfurter_rates.json")
        val smartbox = FeedTestSupport.readFixture("smartbox_empty.txt")
        val http = FeedTestSupport.FakeHttp { url, _ ->
            when {
                url.contains("q=sh600519") -> FeedTestSupport.ok(customBody)
                url.contains("qt.gtimg.cn") -> FeedTestSupport.ok(cnBody)
                url.contains("smartbox.gtimg.cn") -> FeedTestSupport.ok(smartbox)
                url.contains("/currencies") -> FeedTestSupport.ok(fxCur)
                url.contains("api.frankfurter.dev") -> FeedTestSupport.ok(fxRates)
                else -> FeedTestSupport.ok("")
            }
        }
        val stockRepo = FeedTestSupport.stockRepository(http, store = store, settings = settings)
        val fxRepo = FeedTestSupport.fxRepository(http, store = store, settings = settings)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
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
            // 非法股数被拦截，不保存
            vm.onCustomInputChange("sh600519")
            vm.onBuyInputChange("1450.00")
            vm.onSharesInputChange("-10")
            vm.addCustomCode()
            assertNotNull(vm.stock.value.inputError)
            assertTrue(settings.customStockCodes().isEmpty())

            // 合法买入价 + 股数加入自选并清空输入框
            vm.onSharesInputChange("100")
            vm.addCustomCode()
            assertNull(vm.stock.value.inputError)
            assertEquals("", vm.stock.value.buyInput)
            assertEquals("", vm.stock.value.sharesInput)
            assertEquals(mapOf("sh600519" to "1450.00"), settings.customStockBuys())
            assertEquals(mapOf("sh600519" to "100"), settings.customStockShares())

            withTimeout(3_000L) {
                while (client.sent.isEmpty()) delay(20L)
            }
            val firstPush = FeedProtocol.validateStockRes(client.sent.last().second).res!!
            assertEquals("1450.00", firstPush.items.first().buy)
            assertEquals("100", firstPush.items.first().shares)

            // 切到自选组后修改持仓，再推一次更新帧
            vm.selectGroup("custom")
            assertEquals("请输入正数", vm.updateCustomHolding("sh600519", "1460", "abc")?.let { "请输入正数" })
            val err = vm.updateCustomHolding("sh600519", "1460.50", "200")
            assertNull(err)
            assertEquals("1460.50", settings.customStockBuys()["sh600519"])
            assertEquals("200", settings.customStockShares()["sh600519"])

            val countBefore = client.sent.size
            withTimeout(3_000L) {
                while (client.sent.size <= countBefore) delay(20L)
            }
            val secondPush = FeedProtocol.validateStockRes(client.sent.last().second).res!!
            assertEquals("1460.50", secondPush.items.first().buy)
            assertEquals("200", secondPush.items.first().shares)

            // 移除股票同步清理买入价与股数
            vm.removeCustomCode("sh600519")
            assertTrue(settings.customStockBuys().isEmpty())
            assertTrue(settings.customStockShares().isEmpty())
        } finally {
            scope.cancel()
        }
    }
}
