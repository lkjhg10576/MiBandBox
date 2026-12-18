package com.lkjhg.bandbox.feature.feeds

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.lkjhg.bandbox.core.di.AppContainer
import com.lkjhg.bandbox.core.transport.CompanionClient
import com.lkjhg.bandbox.core.transport.ConnectionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 信息流页状态机（股指 / 汇率两张卡）。
 *
 * - 仓库调用全部在 IO 调度器，UI 只读 StateFlow；
 * - 编辑态（分组 / 自选输入 / 币种输入 / 基准币输入）放在 ViewModel 里，
 *   旋转与 recomposition 后保持稳定；
 * - 失败时保留上一次成功快照（界面继续显示数据 + 错误提示）；
 * - 「同步到手环」走 [FeedHub] 的 `*_push`，结果只显示成功 / 失败，不改变本地快照。
 */
class FeedsViewModel(
    private val stockRepository: StockRepository,
    private val fxRepository: FxRepository,
    private val feedHub: FeedHub,
    private val settings: FeedSettings,
    private val client: CompanionClient,
    private val stockSearchRepository: StockSearchRepository,
    private val scopeOverride: CoroutineScope? = null,
) : ViewModel() {
    private val scope: CoroutineScope get() = scopeOverride ?: viewModelScope

    /** 股指卡不可变状态。 */
    data class StockCardState(
        val group: String = FeedProtocol.DEFAULT_STOCK_GROUP,
        val loading: Boolean = false,
        val pushing: Boolean = false,
        val snapshot: StockSnapshot? = null,
        val error: String? = null,
        val notice: String? = null,
        val customCodes: List<String> = emptyList(),
        val customNames: Map<String, String> = emptyMap(),
        val customBuys: Map<String, String> = emptyMap(),
        val customShares: Map<String, String> = emptyMap(),
        val customInput: String = "",
        val buyInput: String = "",
        val sharesInput: String = "",
        val inputError: String? = null,
        val searching: Boolean = false,
        val searchItems: List<StockSearchItem> = emptyList(),
        val searchError: String? = null,
        val searchAttempted: Boolean = false,
    )

    /** 汇率卡不可变状态。 */
    data class FxCardState(
        val base: String = FeedProtocol.DEFAULT_FX_BASE,
        val quotes: List<String> = emptyList(),
        val baseInput: String = FeedProtocol.DEFAULT_FX_BASE,
        val quoteInput: String = "",
        val loading: Boolean = false,
        val pushing: Boolean = false,
        val snapshot: FxSnapshot? = null,
        val error: String? = null,
        val notice: String? = null,
        val inputError: String? = null,
    )

    private val _stock = MutableStateFlow(
        StockCardState(
            customCodes = settings.customStockCodes(),
            customNames = settings.customStockNames(),
            customBuys = settings.customStockBuys(),
            customShares = settings.customStockShares(),
        ),
    )
    val stock: StateFlow<StockCardState> = _stock.asStateFlow()

    private val _fx = MutableStateFlow(
        FxCardState(
            base = settings.fxBase(),
            quotes = fxRepository.quotes(),
            baseInput = settings.fxBase(),
        ),
    )
    val fx: StateFlow<FxCardState> = _fx.asStateFlow()

    val connection: StateFlow<ConnectionState> = client.connection

    /** 请求代次与在途标记：切换分组 / 改配置时旧请求的结果必须作废。 */
    private var stockRequestSeq = 0
    private var stockInFlightGroup: String? = null
    private var searchJob: Job? = null
    private var searchSeq = 0
    private var autoPushJob: Job? = null
    private var autoPushPending = false
    private var fxRequestSeq = 0
    private var fxInFlightBase: String? = null

    init {
        loadStock(force = false)
        loadFx(force = false)
        backfillCustomNames()
    }

    // ------------------------------------------------------------------
    // 股指
    // ------------------------------------------------------------------

    fun selectGroup(group: String) {
        if (!StockUniverse.isValidGroup(group) || _stock.value.group == group) return
        _stock.update { it.copy(group = group, snapshot = null, error = null, notice = null, inputError = null) }
        loadStock(force = false)
    }

    fun refreshStock() = loadStock(force = true)

    fun refreshAll() {
        refreshStock()
        refreshFx()
    }

    private fun loadStock(force: Boolean) {
        val group = _stock.value.group
        // 同一分组只保留一个在途请求；切组 / 改自选时用 [reloadStock] 先作废旧请求。
        if (stockInFlightGroup == group) return
        stockInFlightGroup = group
        val request = ++stockRequestSeq
        _stock.update { it.copy(loading = true, error = null, notice = null) }
        scope.launch {
            val snapshot = withContext(Dispatchers.IO) {
                try {
                    stockRepository.get(group, force = force)
                } catch (e: Exception) {
                    StockSnapshot(
                        ok = false,
                        group = group,
                        reason = FeedProtocol.REASONS.INTERNAL,
                        msg = "手机端内部错误",
                    )
                }
            }
            if (request != stockRequestSeq) return@launch
            _stock.update { state ->
                state.copy(
                    loading = false,
                    snapshot = if (snapshot.ok) snapshot else state.snapshot,
                    error = if (snapshot.ok) null else stockErrorText(snapshot),
                )
            }
            stockInFlightGroup = null
        }
    }

    /** 自选列表变化：缓存键与在途请求都作废，立即按新列表重新取数。 */
    private fun reloadStock() {
        stockInFlightGroup = null
        loadStock(force = false)
    }

    /** 买入价输入变化（可选，添加自选时生效）。 */
    fun onBuyInputChange(value: String) {
        _stock.update { it.copy(buyInput = value, inputError = null) }
    }

    /** 买入股数输入变化（可选，添加自选时生效）。 */
    fun onSharesInputChange(value: String) {
        _stock.update { it.copy(sharesInput = value, inputError = null) }
    }

    /**
     * 校验买入价输入：空 → ''（不设置）；合法正数 → 归一化值；非法 → false 并带提示。
     * 返回 (是否合法, 归一化买入价, 错误提示)。
     */
    private fun parseBuyInput(raw: String): Triple<Boolean, String, String?> {
        val text = raw.trim()
        if (text.isEmpty()) return Triple(true, "", null)
        val normalized = FeedProtocol.normalizeBuy(text)
        if (normalized.isEmpty()) {
            return Triple(false, "", "买入价无效，请输入正数（如 1500.00）")
        }
        return Triple(true, normalized, null)
    }

    /**
     * 校验买入股数输入：空 → ''（不设置）；合法正数 → 归一化值；非法 → false 并带提示。
     */
    private fun parseSharesInput(raw: String): Triple<Boolean, String, String?> {
        val text = raw.trim()
        if (text.isEmpty()) return Triple(true, "", null)
        val normalized = FeedProtocol.normalizeShares(text)
        if (normalized.isEmpty()) {
            return Triple(false, "", "买入股数无效，请输入正数（如 100）")
        }
        return Triple(true, normalized, null)
    }

    /** 搜索输入变化：更新文本并防抖 300ms 后自动搜索（至少 2 个字符）。 */
    fun onCustomInputChange(value: String) {
        _stock.update {
            it.copy(
                customInput = value,
                inputError = null,
                searchError = null,
                searchAttempted = false,
            )
        }
        searchJob?.cancel()
        val query = value.trim()
        // 已输入完整带前缀代码时直接等用户点「搜索」加入，不自动搜索。
        if (query.length < 2 || StockUniverse.normalizeCustomCode(query) != null) {
            searchSeq++
            _stock.update { it.copy(searching = false, searchItems = emptyList()) }
            return
        }
        searchJob = scope.launch {
            delay(SEARCH_DEBOUNCE_MS)
            runSearch(query)
        }
    }

    /** 立即搜索当前输入（「搜索」按钮 / 回车）。 */
    fun searchNow() {
        searchJob?.cancel()
        val query = _stock.value.customInput.trim()
        if (query.isEmpty()) {
            _stock.update { it.copy(inputError = "请输入股票代码、名称或拼音") }
            return
        }
        searchJob = scope.launch { runSearch(query) }
    }

    private suspend fun runSearch(query: String) {
        val request = ++searchSeq
        _stock.update { it.copy(searching = true, searchError = null, searchAttempted = false) }
        val result = withContext(Dispatchers.IO) {
            try {
                stockSearchRepository.search(query)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                StockSearchResult(
                    ok = false,
                    query = query,
                    reason = FeedProtocol.REASONS.INTERNAL,
                    msg = "手机端内部错误",
                )
            }
        }
        if (request != searchSeq) return
        _stock.update {
            it.copy(
                searching = false,
                searchItems = if (result.ok) result.items else emptyList(),
                searchError = if (result.ok) null else (result.msg ?: FeedProtocol.reasonText(result.reason)),
                searchAttempted = true,
            )
        }
    }

    /** 点击搜索结果：加入自选（带名称，可带买入价），清空搜索，并在手环在线时自动同步到手环。 */
    fun addSearchItem(item: StockSearchItem) {
        val state = _stock.value
        if (state.customCodes.contains(item.code)) {
            _stock.update { it.copy(inputError = "已在自选列表") }
            return
        }
        if (state.customCodes.size >= FeedProtocol.MAX_STOCK_ITEMS) {
            _stock.update { it.copy(inputError = "自选最多 ${FeedProtocol.MAX_STOCK_ITEMS} 只") }
            return
        }
        val buy = parseBuyInput(state.buyInput)
        if (!buy.first) {
            _stock.update { it.copy(inputError = buy.third) }
            return
        }
        val shares = parseSharesInput(state.sharesInput)
        if (!shares.first) {
            _stock.update { it.copy(inputError = shares.third) }
            return
        }
        val names = state.customNames + (item.code to item.name)
        val buys = if (buy.second.isEmpty()) state.customBuys else state.customBuys + (item.code to buy.second)
        val sharesMap = if (shares.second.isEmpty()) state.customShares else state.customShares + (item.code to shares.second)
        val saved = settings.saveCustomStockCodes(state.customCodes + item.code, names, buys, sharesMap)
        _stock.update {
            it.copy(
                customCodes = saved,
                customNames = settings.customStockNames(),
                customBuys = settings.customStockBuys(),
                customShares = settings.customStockShares(),
                customInput = "",
                buyInput = "",
                sharesInput = "",
                inputError = null,
                searchItems = emptyList(),
                searchError = null,
                searchAttempted = false,
                searching = false,
                snapshot = null,
                error = null,
            )
        }
        searchSeq++
        searchJob?.cancel()
        if (state.group == "custom") reloadStock()
        scheduleAutoPushCustom()
    }

    fun addCustomCode() {
        val state = _stock.value
        val code = StockUniverse.normalizeCustomCode(state.customInput)
        if (code == null) {
            // 不是完整带前缀代码（如 600519 / 贵州茅台 / gzmt）：按搜索处理。
            searchNow()
            return
        }
        if (state.customCodes.contains(code)) {
            _stock.update { it.copy(inputError = "已在自选列表") }
            return
        }
        if (state.customCodes.size >= FeedProtocol.MAX_STOCK_ITEMS) {
            _stock.update { it.copy(inputError = "自选最多 ${FeedProtocol.MAX_STOCK_ITEMS} 只") }
            return
        }
        val buy = parseBuyInput(state.buyInput)
        if (!buy.first) {
            _stock.update { it.copy(inputError = buy.third) }
            return
        }
        val shares = parseSharesInput(state.sharesInput)
        if (!shares.first) {
            _stock.update { it.copy(inputError = shares.third) }
            return
        }
        val buys = if (buy.second.isEmpty()) state.customBuys else state.customBuys + (code to buy.second)
        val sharesMap = if (shares.second.isEmpty()) state.customShares else state.customShares + (code to shares.second)
        val saved = settings.saveCustomStockCodes(state.customCodes + code, state.customNames, buys, sharesMap)
        _stock.update {
            it.copy(
                customCodes = saved,
                customNames = settings.customStockNames(),
                customBuys = settings.customStockBuys(),
                customShares = settings.customStockShares(),
                customInput = "",
                buyInput = "",
                sharesInput = "",
                inputError = null,
                searchItems = emptyList(),
                searchError = null,
                searchAttempted = false,
                searching = false,
                snapshot = null,
                error = null,
            )
        }
        searchSeq++
        searchJob?.cancel()
        if (state.group == "custom") reloadStock()
        if (!state.customNames.containsKey(code)) lookupCustomName(code)
        scheduleAutoPushCustom()
    }

    /**
     * 补齐自选展示名：直接输入完整代码加入（或旧版本遗留）的条目没有名称，
     * 逐条异步反查一次，查到就落库并刷新 chip 显示；查不到保持只显示代码。
     */
    private fun backfillCustomNames() {
        val state = _stock.value
        for (code in state.customCodes) {
            if (!state.customNames.containsKey(code)) lookupCustomName(code)
        }
    }

    private fun lookupCustomName(code: String) {
        scope.launch {
            val name = try {
                withContext(Dispatchers.IO) { stockSearchRepository.lookupName(code) }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            } ?: return@launch
            val state = _stock.value
            if (!state.customCodes.contains(code) || state.customNames.containsKey(code)) return@launch
            val names = state.customNames + (code to name)
            settings.saveCustomStockCodes(state.customCodes, names)
            _stock.update {
                it.copy(customNames = settings.customStockNames())
            }
        }
    }

    /** 修改已加入自选股的买入价与股数；校验失败返回错误文案，成功返回 null 并自动同步手环。 */
    fun updateCustomHolding(code: String, buyRaw: String, sharesRaw: String): String? {
        val state = _stock.value
        if (!state.customCodes.contains(code)) return null
        val buy = parseBuyInput(buyRaw)
        if (!buy.first) return buy.third
        val shares = parseSharesInput(sharesRaw)
        if (!shares.first) return shares.third
        val buys = if (buy.second.isEmpty()) {
            state.customBuys.filterKeys { it != code }
        } else {
            state.customBuys + (code to buy.second)
        }
        val sharesMap = if (shares.second.isEmpty()) {
            state.customShares.filterKeys { it != code }
        } else {
            state.customShares + (code to shares.second)
        }
        settings.saveCustomStockCodes(state.customCodes, state.customNames, buys, sharesMap)
        _stock.update {
            it.copy(
                customBuys = settings.customStockBuys(),
                customShares = settings.customStockShares(),
                inputError = null,
            )
        }
        if (state.group == "custom") reloadStock()
        scheduleAutoPushCustom()
        return null
    }

    fun removeCustomCode(code: String) {
        val state = _stock.value
        val names = state.customNames.filterKeys { it != code }
        val buys = state.customBuys.filterKeys { it != code }
        val sharesMap = state.customShares.filterKeys { it != code }
        val saved = settings.saveCustomStockCodes(state.customCodes.filter { it != code }, names, buys, sharesMap)
        _stock.update {
            it.copy(
                customNames = settings.customStockNames(),
                customBuys = settings.customStockBuys(),
                customShares = settings.customStockShares(),
                customCodes = saved,
                snapshot = null,
                error = null,
                notice = null,
            )
        }
        if (state.group == "custom") reloadStock()
        scheduleAutoPushCustom()
    }

    /**
     * 自选变化后的自动同步：合并防抖（连续增删只推最终列表），推送中再次变化则标记 pending，
     * 本轮结束后补推一次。手环未连接时只给提示、不排队（手动「同步到手环」仍可用）。
     */
    private fun scheduleAutoPushCustom() {
        autoPushPending = true
        if (autoPushJob?.isActive == true) return
        autoPushJob = scope.launch {
            delay(AUTO_PUSH_DEBOUNCE_MS)
            while (autoPushPending) {
                autoPushPending = false
                pushCustomIfConnected()
            }
        }
    }

    private suspend fun pushCustomIfConnected() {
        if (client.connection.value != ConnectionState.CONNECTED) {
            _stock.update { it.copy(notice = "已更新自选（手环未连接，连接后可点同步到手环）") }
            return
        }
        if (_stock.value.customCodes.isEmpty()) return
        if (_stock.value.pushing) {
            // 手动「同步到手环」进行中：等它结束再补推，避免空转。
            autoPushPending = true
            delay(AUTO_PUSH_RETRY_MS)
            return
        }
        _stock.update { it.copy(pushing = true, notice = null) }
        val result = try {
            withContext(Dispatchers.IO) { feedHub.pushStock("custom") }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            FeedHub.FeedPushResult(
                ok = false,
                type = FeedProtocol.TYPES.STOCK_PUSH,
                error = "手机端内部错误",
            )
        }
        _stock.update {
            it.copy(
                pushing = false,
                notice = if (result.ok) {
                    "自选已同步到手环（${result.byteLength} 字节）"
                } else {
                    "同步失败：${result.error ?: "未知错误"}"
                },
            )
        }
    }

    fun pushStock() {
        if (_stock.value.pushing) return
        val group = _stock.value.group
        _stock.update { it.copy(pushing = true, notice = null) }
        scope.launch {
            val result = try {
                withContext(Dispatchers.IO) { feedHub.pushStock(group) }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                FeedHub.FeedPushResult(
                    ok = false,
                    type = FeedProtocol.TYPES.STOCK_PUSH,
                    error = "手机端内部错误",
                )
            }
            _stock.update {
                it.copy(
                    pushing = false,
                    notice = if (result.ok) {
                        "已同步到手环（${result.byteLength} 字节）"
                    } else {
                        "同步失败：${result.error ?: "未知错误"}"
                    },
                )
            }
            // 手动同步期间若自选又变过，结束后补推最终列表。
            if (autoPushPending) scheduleAutoPushCustom()
        }
    }

    private fun stockErrorText(snapshot: StockSnapshot): String {
        val msg = snapshot.msg?.takeIf { it.isNotBlank() }
        return msg ?: FeedProtocol.reasonText(snapshot.reason)
    }

    // ------------------------------------------------------------------
    // 汇率
    // ------------------------------------------------------------------

    fun refreshFx() = loadFx(force = true)

    private fun loadFx(force: Boolean) {
        val base = _fx.value.base
        if (fxInFlightBase == base) return
        fxInFlightBase = base
        val request = ++fxRequestSeq
        _fx.update { it.copy(loading = true, error = null, notice = null) }
        scope.launch {
            val snapshot = withContext(Dispatchers.IO) {
                try {
                    fxRepository.get(base, force = force)
                } catch (e: Exception) {
                    FxSnapshot(
                        ok = false,
                        base = base,
                        reason = FeedProtocol.REASONS.INTERNAL,
                        msg = "手机端内部错误",
                    )
                }
            }
            if (request != fxRequestSeq) return@launch
            _fx.update { state ->
                state.copy(
                    loading = false,
                    snapshot = if (snapshot.ok) snapshot else state.snapshot,
                    error = if (snapshot.ok) null else fxErrorText(snapshot),
                )
            }
            fxInFlightBase = null
        }
    }

    /** 基准币 / 关注币种变化：作废旧在途请求，按新配置重新取数。 */
    private fun reloadFx() {
        fxInFlightBase = null
        loadFx(force = false)
    }

    fun onBaseInputChange(value: String) {
        _fx.update { it.copy(baseInput = value, inputError = null) }
    }

    fun applyBase() {
        val normalized = FeedProtocol.normalizeBase(_fx.value.baseInput)
        if (normalized == null) {
            _fx.update { it.copy(inputError = "基准币无效，示例：CNY / USD") }
            return
        }
        settings.saveFxBase(normalized)
        val quotes = settings.fxQuotes().filter { it != normalized }
        _fx.update {
            it.copy(
                base = normalized,
                baseInput = normalized,
                quotes = quotes,
                snapshot = null,
                error = null,
                notice = null,
                inputError = null,
            )
        }
        reloadFx()
    }

    fun onQuoteInputChange(value: String) {
        _fx.update { it.copy(quoteInput = value, inputError = null) }
    }

    fun addQuote() {
        val state = _fx.value
        val code = FeedProtocol.normalizeBase(state.quoteInput)
        if (code == null) {
            _fx.update { it.copy(inputError = "币种无效，示例：USD / JPY") }
            return
        }
        if (code == state.base) {
            _fx.update { it.copy(inputError = "基准币无需加入关注列表") }
            return
        }
        if (state.quotes.contains(code)) {
            _fx.update { it.copy(inputError = "已在关注列表") }
            return
        }
        if (state.quotes.size >= FeedProtocol.MAX_FX_ITEMS) {
            _fx.update { it.copy(inputError = "关注币种最多 ${FeedProtocol.MAX_FX_ITEMS} 个") }
            return
        }
        val saved = settings.saveFxQuotes(state.quotes + code).filter { it != state.base }
        _fx.update {
            it.copy(quotes = saved, quoteInput = "", inputError = null, snapshot = null, error = null)
        }
        reloadFx()
    }

    fun removeQuote(code: String) {
        val state = _fx.value
        val saved = settings.saveFxQuotes(state.quotes.filter { it != code }).filter { it != state.base }
        _fx.update { it.copy(quotes = saved, snapshot = null, error = null, notice = null) }
        reloadFx()
    }

    fun pushFx() {
        if (_fx.value.pushing) return
        _fx.update { it.copy(pushing = true, notice = null) }
        scope.launch {
            val result = try {
                withContext(Dispatchers.IO) { feedHub.pushFx() }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                FeedHub.FeedPushResult(
                    ok = false,
                    type = FeedProtocol.TYPES.FX_PUSH,
                    error = "手机端内部错误",
                )
            }
            _fx.update {
                it.copy(
                    pushing = false,
                    notice = if (result.ok) {
                        "已同步到手环（${result.byteLength} 字节）"
                    } else {
                        "同步失败：${result.error ?: "未知错误"}"
                    },
                )
            }
        }
    }

    private fun fxErrorText(snapshot: FxSnapshot): String {
        val msg = snapshot.msg?.takeIf { it.isNotBlank() }
        return msg ?: FeedProtocol.reasonText(snapshot.reason)
    }

    companion object {
        const val SEARCH_DEBOUNCE_MS = 300L
        const val AUTO_PUSH_DEBOUNCE_MS = 250L
        const val AUTO_PUSH_RETRY_MS = 300L

        fun factory(): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                FeedsViewModel(
                    stockRepository = AppContainer.stockRepository,
                    fxRepository = AppContainer.fxRepository,
                    feedHub = AppContainer.feedHub,
                    settings = AppContainer.feedSettings,
                    client = AppContainer.client,
                    stockSearchRepository = AppContainer.stockSearchRepository,
                )
            }
        }
    }
}