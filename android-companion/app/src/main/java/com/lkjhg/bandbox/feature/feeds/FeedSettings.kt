package com.lkjhg.bandbox.feature.feeds

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonParser
import com.lkjhg.bandbox.core.net.KeyValueStore
import java.util.Locale

/**
 * 信息流用户配置（自选代码 / 汇率基准与关注币种）。
 *
 * 只存代码与 ISO 币种，不存任何行情数据；数据缓存在 [com.lkjhg.bandbox.core.net.JsonCache]。
 * 统一走 [KeyValueStore]，JVM 单测用内存实现。
 */
class FeedSettings(private val store: KeyValueStore) {

    private val gson: Gson = GsonBuilder().disableHtmlEscaping().create()

    // ------------------------------------------------------------------
    // 自选股（最多 12，校验前缀与长度；美股保留大小写）
    // ------------------------------------------------------------------

    fun customStockCodes(): List<String> {
        val raw = store.getString(KEY_STOCK_CUSTOM) ?: return emptyList()
        val list = parseStringArray(raw) ?: return emptyList()
        val out = ArrayList<String>()
        for (code in list) {
            val normalized = StockUniverse.normalizeCustomCode(code) ?: continue
            if (out.size >= FeedProtocol.MAX_STOCK_ITEMS) break
            if (!out.contains(normalized)) out.add(normalized)
        }
        return out
    }

    /** 自选代码 → 展示名（仅存用户搜索选中的名称，不存行情数据；缺省时界面回退显示代码）。 */
    fun customStockNames(): Map<String, String> {
        val raw = store.getString(KEY_STOCK_NAMES) ?: return emptyMap()
        val obj = try {
            val element: JsonElement = JsonParser.parseString(raw)
            if (!element.isJsonObject) null else element.asJsonObject
        } catch (_: Exception) {
            null
        } ?: return emptyMap()
        val out = LinkedHashMap<String, String>()
        for ((key, value) in obj.entrySet()) {
            val code = StockUniverse.normalizeCustomCode(key) ?: continue
            if (!value.isJsonPrimitive || !value.asJsonPrimitive.isString) continue
            val name = value.asString.trim()
            if (name.isEmpty()) continue
            out[code] = truncateName(name)
        }
        return out
    }

    /**
     * 保存自选列表；返回实际落库的（去重、截断后的）列表。
     * 非法代码直接丢弃，调用方需要逐条提示时先用 [StockUniverse.normalizeCustomCode] 校验。
     * [names] 提供时一并更新展示名，[buys] 提供时一并更新买入价，
     * [shares] 提供时一并更新已买入股数（都只保留仍在自选里的代码）；缺省时沿用旧值。
     */
    fun saveCustomStockCodes(
        codes: List<String>,
        names: Map<String, String>? = null,
        buys: Map<String, String>? = null,
        shares: Map<String, String>? = null,
    ): List<String> {
        val normalized = ArrayList<String>()
        for (code in codes) {
            val item = StockUniverse.normalizeCustomCode(code) ?: continue
            if (normalized.size >= FeedProtocol.MAX_STOCK_ITEMS) break
            if (!normalized.contains(item)) normalized.add(item)
        }
        store.putString(KEY_STOCK_CUSTOM, gson.toJson(normalized))
        val existingNames = if (names == null) customStockNames() else emptyMap()
        val mergedNames = LinkedHashMap<String, String>()
        for (code in normalized) {
            val name = (names?.get(code) ?: existingNames[code])?.trim().orEmpty()
            if (name.isNotEmpty()) mergedNames[code] = truncateName(name)
        }
        if (mergedNames.isEmpty()) store.remove(KEY_STOCK_NAMES) else store.putString(KEY_STOCK_NAMES, gson.toJson(mergedNames))
        val existingBuys = if (buys == null) customStockBuys() else emptyMap()
        val mergedBuys = LinkedHashMap<String, String>()
        for (code in normalized) {
            val buy = FeedProtocol.normalizeBuy(buys?.get(code) ?: existingBuys[code])
            if (buy.isNotEmpty()) mergedBuys[code] = buy
        }
        if (mergedBuys.isEmpty()) store.remove(KEY_STOCK_BUYS) else store.putString(KEY_STOCK_BUYS, gson.toJson(mergedBuys))
        val existingShares = if (shares == null) customStockShares() else emptyMap()
        val mergedShares = LinkedHashMap<String, String>()
        for (code in normalized) {
            val share = FeedProtocol.normalizeShares(shares?.get(code) ?: existingShares[code])
            if (share.isNotEmpty()) mergedShares[code] = share
        }
        if (mergedShares.isEmpty()) store.remove(KEY_STOCK_SHARES) else store.putString(KEY_STOCK_SHARES, gson.toJson(mergedShares))
        return normalized
    }

    /** 自选代码 → 买入价（正数数字字符串，保留源精度；未设置不出现在表里）。 */
    fun customStockBuys(): Map<String, String> = readCustomNumberMap(KEY_STOCK_BUYS, FeedProtocol::normalizeBuy)

    /** 自选代码 → 已买入股数（正数数字字符串，保留源精度；未设置不出现在表里）。 */
    fun customStockShares(): Map<String, String> = readCustomNumberMap(KEY_STOCK_SHARES, FeedProtocol::normalizeShares)

    private fun readCustomNumberMap(key: String, normalize: (String?) -> String): Map<String, String> {
        val raw = store.getString(key) ?: return emptyMap()
        val obj = try {
            val element: JsonElement = JsonParser.parseString(raw)
            if (!element.isJsonObject) null else element.asJsonObject
        } catch (_: Exception) {
            null
        } ?: return emptyMap()
        val out = LinkedHashMap<String, String>()
        for ((entryKey, value) in obj.entrySet()) {
            val code = StockUniverse.normalizeCustomCode(entryKey) ?: continue
            if (!value.isJsonPrimitive || !value.asJsonPrimitive.isString) continue
            val normalized = normalize(value.asString)
            if (normalized.isEmpty()) continue
            out[code] = normalized
        }
        return out
    }

    private fun truncateName(name: String): String =
        if (name.length <= StockSearchParsers.MAX_NAME_CHARS) name else name.substring(0, StockSearchParsers.MAX_NAME_CHARS)

    // ------------------------------------------------------------------
    // 汇率：基准币 + 关注币种（最多 12）
    // ------------------------------------------------------------------

    fun fxBase(): String {
        val raw = store.getString(KEY_FX_BASE)
        return normalizeCurrency(raw) ?: FeedProtocol.DEFAULT_FX_BASE
    }

    fun saveFxBase(base: String?): String? {
        val normalized = normalizeCurrency(base) ?: return null
        store.putString(KEY_FX_BASE, normalized)
        return normalized
    }

    fun fxQuotes(): List<String> {
        val raw = store.getString(KEY_FX_QUOTES) ?: return DEFAULT_FX_QUOTES
        val list = parseStringArray(raw) ?: return DEFAULT_FX_QUOTES
        return normalizeQuotes(list, fxBase())
    }

    fun saveFxQuotes(quotes: List<String>): List<String> {
        val normalized = normalizeQuotes(quotes, fxBase())
        store.putString(KEY_FX_QUOTES, gson.toJson(normalized))
        return normalized
    }

    /** 过滤基准币自身、去重、截断 12 个；全部非法时回落默认列表。 */
    fun normalizeQuotes(quotes: List<String>, base: String?): List<String> {
        val targetBase = normalizeCurrency(base) ?: FeedProtocol.DEFAULT_FX_BASE
        val out = ArrayList<String>()
        for (raw in quotes) {
            val code = normalizeCurrency(raw) ?: continue
            if (code == targetBase) continue
            if (out.size >= FeedProtocol.MAX_FX_ITEMS) break
            if (!out.contains(code)) out.add(code)
        }
        if (out.isEmpty()) {
            for (code in DEFAULT_FX_QUOTES) {
                if (code == targetBase) continue
                out.add(code)
                if (out.size >= FeedProtocol.MAX_FX_ITEMS) break
            }
        }
        return out
    }

    private fun normalizeCurrency(raw: String?): String? {
        val text = raw?.trim()?.uppercase(Locale.US).orEmpty()
        if (text.length != 3) return null
        if (!text.all { it in 'A'..'Z' }) return null
        return text
    }

    private fun parseStringArray(raw: String): List<String>? = try {
        val element: JsonElement = JsonParser.parseString(raw)
        if (!element.isJsonArray) {
            null
        } else {
            val array: JsonArray = element.asJsonArray
            array.mapNotNull { item ->
                if (item.isJsonPrimitive && item.asJsonPrimitive.isString) item.asString else null
            }
        }
    } catch (_: Exception) {
        null
    }

    // ------------------------------------------------------------------
    // 热搜与 RSS 配置
    // ------------------------------------------------------------------

    fun hotEnabledPlatforms(): List<String> {
        val raw = store.getString(KEY_HOT_ENABLED) ?: return HotSources.DEFAULT_ENABLED
        val list = parseStringArray(raw) ?: return HotSources.DEFAULT_ENABLED
        return list.mapNotNull { FeedProtocol.normalizePlatformId(it) }.filter { HotSources.byId(it) != null }.distinct()
    }

    fun saveHotEnabledPlatforms(ids: List<String>) {
        val clean = ids.mapNotNull { FeedProtocol.normalizePlatformId(it) }.filter { HotSources.byId(it) != null }.distinct()
        store.putString(KEY_HOT_ENABLED, gson.toJson(clean))
    }

    fun hotPlatformOrder(): List<String> {
        val raw = store.getString(KEY_HOT_ORDER)
        val parsed = if (raw != null) parseStringArray(raw) else null
        val out = ArrayList<String>()
        for (id in parsed ?: emptyList()) {
            val pid = FeedProtocol.normalizePlatformId(id) ?: continue
            if (HotSources.byId(pid) != null && !out.contains(pid)) out.add(pid)
        }
        for (id in HotSources.DEFAULT_ORDER) {
            if (!out.contains(id)) out.add(id)
        }
        return out
    }

    fun saveHotPlatformOrder(ids: List<String>) {
        val clean = ArrayList<String>()
        for (id in ids) {
            val pid = FeedProtocol.normalizePlatformId(id) ?: continue
            if (HotSources.byId(pid) != null && !clean.contains(pid)) clean.add(pid)
        }
        for (id in HotSources.DEFAULT_ORDER) {
            if (!clean.contains(id)) clean.add(id)
        }
        store.putString(KEY_HOT_ORDER, gson.toJson(clean))
    }

    fun dailyHotApiUrl(): String = store.getString(KEY_DAILY_HOT_URL).orEmpty().trim()

    fun saveDailyHotApiUrl(url: String) {
        val clean = url.trim().trimEnd('/')
        if (clean.isEmpty()) store.remove(KEY_DAILY_HOT_URL) else store.putString(KEY_DAILY_HOT_URL, clean)
    }

    fun rssHubBaseUrl(): String = store.getString(KEY_RSSHUB_URL).orEmpty().trim()

    fun saveRssHubBaseUrl(url: String) {
        val clean = url.trim().trimEnd('/')
        if (clean.isEmpty()) store.remove(KEY_RSSHUB_URL) else store.putString(KEY_RSSHUB_URL, clean)
    }

    /** 是否已完成过 RSS 默认精选源的首次初始化（区分初次安装与用户主动清空）。 */
    fun rssDefaultsInitialized(): Boolean = store.getString(KEY_RSS_DEFAULTS_INITIALIZED) == "1"

    fun markRssDefaultsInitialized() {
        store.putString(KEY_RSS_DEFAULTS_INITIALIZED, "1")
    }

    companion object {
        const val KEY_STOCK_CUSTOM = "feeds.stock.custom"
        const val KEY_STOCK_NAMES = "feeds.stock.names"
        const val KEY_STOCK_BUYS = "feeds.stock.buys"
        const val KEY_STOCK_SHARES = "feeds.stock.shares"
        const val KEY_FX_BASE = "feeds.fx.base"
        const val KEY_FX_QUOTES = "feeds.fx.quotes"
        const val KEY_HOT_ENABLED = "feeds.hot.enabled"
        const val KEY_HOT_ORDER = "feeds.hot.order"
        const val KEY_DAILY_HOT_URL = "feeds.hot.dailyhot_url"
        const val KEY_RSSHUB_URL = "feeds.rss.rsshub_url"
        const val KEY_RSS_DEFAULTS_INITIALIZED = "feeds.rss.defaults_initialized"

        /** 默认关注币种（详细计划 §5.1）。 */
        val DEFAULT_FX_QUOTES: List<String> = listOf(
            "USD", "EUR", "HKD", "JPY", "GBP", "KRW", "AUD", "CAD", "SGD", "TWD",
        )
    }
}