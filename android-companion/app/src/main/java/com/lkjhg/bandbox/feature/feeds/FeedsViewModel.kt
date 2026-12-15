package com.lkjhg.bandbox.feature.feeds

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.lkjhg.bandbox.core.di.AppContainer
import com.lkjhg.bandbox.core.transport.CompanionClient
import com.lkjhg.bandbox.core.transport.ConnectionState
import kotlinx.coroutines.Dispatchers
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
) : ViewModel() {

    /** 股指卡不可变状态。 */
    data class StockCardState(
        val group: String = FeedProtocol.DEFAULT_STOCK_GROUP,
        val loading: Boolean = false,
        val pushing: Boolean = false,
        val snapshot: StockSnapshot? = null,
        val error: String? = null,
        val notice: String? = null,
        val customCodes: List<String> = emptyList(),
        val customInput: String = "",
        val inputError: String? = null,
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

    private val _stock = MutableStateFlow(StockCardState(customCodes = settings.customStockCodes()))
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
    private var fxRequestSeq = 0
    private var fxInFlightBase: String? = null

    init {
        loadStock(force = false)
        loadFx(force = false)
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
        viewModelScope.launch {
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

    fun onCustomInputChange(value: String) {
        _stock.update { it.copy(customInput = value, inputError = null) }
    }

    fun addCustomCode() {
        val state = _stock.value
        val code = StockUniverse.normalizeCustomCode(state.customInput)
        if (code == null) {
            _stock.update { it.copy(inputError = "代码无效，示例：sh000001 / hk00700 / usAAPL") }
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
        val saved = settings.saveCustomStockCodes(state.customCodes + code)
        _stock.update {
            it.copy(customCodes = saved, customInput = "", inputError = null, snapshot = null, error = null)
        }
        if (state.group == "custom") reloadStock()
    }

    fun removeCustomCode(code: String) {
        val state = _stock.value
        val saved = settings.saveCustomStockCodes(state.customCodes.filter { it != code })
        _stock.update {
            it.copy(customCodes = saved, snapshot = null, error = null, notice = null)
        }
        if (state.group == "custom") reloadStock()
    }

    fun pushStock() {
        if (_stock.value.pushing) return
        val group = _stock.value.group
        _stock.update { it.copy(pushing = true, notice = null) }
        viewModelScope.launch {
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
        viewModelScope.launch {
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
        viewModelScope.launch {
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
        fun factory(): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                FeedsViewModel(
                    stockRepository = AppContainer.stockRepository,
                    fxRepository = AppContainer.fxRepository,
                    feedHub = AppContainer.feedHub,
                    settings = AppContainer.feedSettings,
                    client = AppContainer.client,
                )
            }
        }
    }
}