package com.lkjhg.bandbox.feature.feeds

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.lkjhg.bandbox.core.net.HttpFetcher
import com.lkjhg.bandbox.core.net.JsonCache
import com.lkjhg.bandbox.core.net.NetworkProbe
import com.lkjhg.bandbox.core.net.RateLimiter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.math.BigDecimal
import java.math.RoundingMode
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap

/**
 * 一次汇率查询的结果。
 *
 * `ok=true, cached=false` = 本次真实上游成功；`cached=true` = 缓存 / 冷却 / 失败回退；
 * `ok=false` = 无可用数据。`date` 原样透传上游的日历起息日（`YYYY-MM-DD`）。
 */
data class FxSnapshot(
    val ok: Boolean,
    val base: String,
    val src: String = "",
    val date: String = "",
    val fetchedAt: String = "",
    val cached: Boolean = false,
    val items: List<FeedProtocol.FxItem> = emptyList(),
    val reason: String? = null,
    val msg: String? = null,
)

/**
 * 汇率仓库：Frankfurter v2 混合 → `providers=ecb` → ExchangeRate-API（默认关闭）。
 *
 * - 缓存 TTL 6 小时，`force` 冷却 30 分钟；
 * - 请求前用 `/v2/currencies`（缓存 24 小时）过滤不支持币种，422 时刷新币种表重试一次；
 * - `rate` 原样保留源精度，`inv` 用 BigDecimal 计算（1 目标币 = 多少基准币）；
 * - `u` 由 `inv` 派生（≥1 → 1，0.01–1 → 100，<0.01 → 1000），显示值舍入交给协议层；
 * - 降级成功时把实际 `src` 写回响应，界面与手环按此展示数据源。
 *
 * ExchangeRate-API 因条款未确认（要求署名 / 禁止再分发）默认关闭：
 * [erApiEnabled] 默认取自 [ER_API_ENABLED_DEFAULT]，保留实现与测试入口。
 */
class FxRepository(
    private val http: HttpFetcher,
    private val cache: JsonCache,
    private val settings: FeedSettings,
    private val limiter: RateLimiter = RateLimiter(
        intervalMillis = { host -> if (host.contains("er-api")) 1_000L else FRANKFURTER_INTERVAL_MS },
    ),
    private val network: NetworkProbe = NetworkProbe.ALWAYS,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val erApiEnabled: Boolean = ER_API_ENABLED_DEFAULT,
    private val ttlMillis: Long = CACHE_TTL_MS,
    private val forceCooldownMillis: Long = FORCE_COOLDOWN_MS,
    private val currenciesTtlMillis: Long = CURRENCIES_TTL_MS,
    private val frankfurterEndpoint: String = FRANKFURTER_ENDPOINT,
    private val erApiEndpoint: String = ER_API_ENDPOINT,
) {

    /** 当前配置的基准币（界面 / 推送使用）。 */
    fun base(): String = settings.fxBase()

    /** 当前配置的关注币种（已过滤基准币自身）。 */
    fun quotes(): List<String> = settings.fxQuotes().filter { it != base() }

    private val gson: Gson = GsonBuilder().disableHtmlEscaping().create()
    private val upstreamMutex = Mutex()
    private val lastUpstreamAt = ConcurrentHashMap<String, Long>()

    suspend fun get(base: String, force: Boolean = false): FxSnapshot {
        val targetBase = FeedProtocol.normalizeBase(base)
            ?: return failure(base, FeedProtocol.REASONS.BAD_REQUEST, "基准币无效")
        val quotes = settings.fxQuotes().filter { it != targetBase }
        if (quotes.isEmpty()) {
            return failure(targetBase, FeedProtocol.REASONS.NOT_FOUND, "关注币种为空")
        }
        val cacheKeyValue = cacheKey(targetBase)
        val cachedEntry = cache.read(cacheKeyValue)
        if (!force && cache.isFresh(cachedEntry, ttlMillis)) {
            return fromCache(targetBase, cachedEntry!!)
        }
        if (force && cachedEntry != null && isCoolingDown(stateKey(targetBase, quotes), clock())) {
            return fromCache(targetBase, cachedEntry)
        }

        return upstreamMutex.withLock {
            val entry = cache.read(cacheKeyValue)
            if (!force && cache.isFresh(entry, ttlMillis)) return@withLock fromCache(targetBase, entry!!)
            if (force && entry != null && isCoolingDown(stateKey(targetBase, quotes), clock())) {
                return@withLock fromCache(targetBase, entry)
            }
            if (!network.isOnline()) {
                return@withLock fallbackOrFail(targetBase, entry, FeedProtocol.REASONS.PHONE_OFFLINE, "手机当前无网络")
            }

            lastUpstreamAt[stateKey(targetBase, quotes)] = clock()
            val currencies = supportedCurrencies(force = false)
            var filtered = filterQuotes(quotes, currencies)
            if (filtered.isEmpty()) {
                return@withLock fallbackOrFail(targetBase, entry, FeedProtocol.REASONS.SOURCE_ERROR, "币种不支持")
            }

            var mixed = fetchFrankfurter(targetBase, filtered, providers = null, src = "frankfurter")
            if (mixed.needsCurrencyRefresh) {
                val refreshed = supportedCurrencies(force = true)
                filtered = filterQuotes(quotes, refreshed)
                if (filtered.isEmpty()) {
                    return@withLock fallbackOrFail(targetBase, entry, FeedProtocol.REASONS.SOURCE_ERROR, "币种不支持")
                }
                mixed = fetchFrankfurter(targetBase, filtered, providers = null, src = "frankfurter")
            }
            if (mixed.items.isNotEmpty()) {
                return@withLock success(targetBase, mixed, fresh = true, cacheKeyValue)
            }

            // 第二级：同服务的 ECB 口径（不支持的小币种会被静默省略）。
            val ecb = fetchFrankfurter(targetBase, quotes, providers = "ecb", src = "frankfurter-ecb")
            if (ecb.items.isNotEmpty()) {
                return@withLock success(targetBase, ecb, fresh = true, cacheKeyValue)
            }

            // 第三级：ExchangeRate-API（默认关闭，条款未确认）。
            if (erApiEnabled) {
                val erApi = fetchErApi(targetBase, quotes)
                if (erApi.items.isNotEmpty()) {
                    return@withLock success(targetBase, erApi, fresh = true, cacheKeyValue)
                }
            }

            val failures = listOfNotNull(mixed.failure, ecb.failure)
            val reason = failures.firstOrNull()?.reason ?: FeedProtocol.REASONS.SOURCE_ERROR
            val msg = failures.firstOrNull()?.msg ?: "汇率源返回异常"
            fallbackOrFail(targetBase, entry, reason, msg)
        }
    }

    private fun success(base: String, outcome: FxOutcome, fresh: Boolean, cacheKey: String): FxSnapshot {
        val items = outcome.items.take(FeedProtocol.MAX_FX_ITEMS)
        if (items.isEmpty()) {
            return failure(base, FeedProtocol.REASONS.SOURCE_ERROR, "暂无汇率数据")
        }
        val fetchedAt = FeedTime.formatShortTime(clock(), FeedTime.BEIJING)
        val snapshot = FxSnapshot(
            ok = true,
            base = base,
            src = outcome.src,
            date = outcome.date,
            fetchedAt = fetchedAt,
            cached = !fresh,
            items = items,
        )
        // 用进入请求时算好的键写回：改基准币 / 关注列表不会把旧列表数据写进新键。
        cache.write(
            cacheKey,
            gson.toJson(CachedFx(outcome.src, outcome.date, fetchedAt, items)),
            clock(),
        )
        return snapshot
    }

    private fun fromCache(base: String, entry: JsonCache.Entry): FxSnapshot {
        val cached = try {
            gson.fromJson(entry.json, CachedFx::class.java)
        } catch (_: Exception) {
            null
        }
        if (cached == null || cached.items.isEmpty()) {
            return failure(base, FeedProtocol.REASONS.SOURCE_ERROR, "缓存不可用")
        }
        return FxSnapshot(
            ok = true,
            base = base,
            src = cached.src,
            date = cached.date,
            fetchedAt = cached.fetchedAt,
            cached = true,
            items = cached.items,
        )
    }

    private fun fallbackOrFail(
        base: String,
        entry: JsonCache.Entry?,
        reason: String,
        msg: String,
    ): FxSnapshot {
        if (entry != null) {
            val cached = fromCache(base, entry)
            if (cached.ok) return cached
        }
        return failure(base, reason, msg)
    }

    private fun failure(base: String, reason: String, msg: String): FxSnapshot = FxSnapshot(
        ok = false,
        base = FeedProtocol.normalizeBase(base) ?: FeedProtocol.DEFAULT_FX_BASE,
        reason = FeedProtocol.normalizeReason(reason),
        msg = FeedProtocol.truncateText(msg, FeedProtocol.MAX_MSG_CHARS),
    )

    private fun isCoolingDown(key: String, now: Long): Boolean {
        val last = lastUpstreamAt[key] ?: return false
        return now - last in 0 until forceCooldownMillis
    }

    /** 缓存 / 冷却键带关注列表：改币种后不复用旧列表的缓存。 */
    private fun stateKey(base: String, quotes: List<String>): String =
        "fx:$base:" + quotes.joinToString(",")

    private fun cacheKey(base: String): String = stateKey(base, settings.fxQuotes().filter { it != base })

    private fun filterQuotes(quotes: List<String>, supported: Set<String>?): List<String> =
        if (supported == null) quotes else quotes.filter { supported.contains(it) }

    // ------------------------------------------------------------------
    // Frankfurter v2
    // ------------------------------------------------------------------

    private suspend fun fetchFrankfurter(
        base: String,
        quotes: List<String>,
        providers: String?,
        src: String,
    ): FxOutcome {
        if (quotes.isEmpty()) return FxOutcome.empty(FeedProtocol.REASONS.SOURCE_ERROR, "币种不支持")
        val query = buildString {
            append("/rates?base=").append(base)
            append("&quotes=").append(quotes.joinToString(","))
            if (providers != null) append("&providers=").append(providers)
        }
        val body = when (val response = request("api.frankfurter.dev", frankfurterEndpoint + query)) {
            is SourceResponse.Error -> return FxOutcome.empty(response.reason, response.msg)
            is SourceResponse.Body -> response
        }
        if (body.status == 422) {
            return FxOutcome(emptyList(), src = src, date = "", failure = null, needsCurrencyRefresh = true)
        }
        if (!body.statusOk) {
            return FxOutcome.empty(statusReason(body.status), statusMessage(body.status))
        }
        val parsed = parseFrankfurterBody(body.body, base, quotes, src)
        if (parsed.items.isEmpty()) {
            return FxOutcome.empty(FeedProtocol.REASONS.SOURCE_ERROR, "暂无汇率数据")
        }
        return parsed
    }

    private fun parseFrankfurterBody(
        body: String,
        base: String,
        quotes: List<String>,
        src: String,
    ): FxOutcome {
        val root: JsonElement = try {
            JsonParser.parseString(body)
        } catch (_: Exception) {
            return FxOutcome.empty(FeedProtocol.REASONS.SOURCE_ERROR, "汇率源返回异常")
        }
        if (!root.isJsonArray) return FxOutcome.empty(FeedProtocol.REASONS.SOURCE_ERROR, "汇率源返回异常")

        val byCode = LinkedHashMap<String, FxItemParts>()
        var date = ""
        for (child in root.asJsonArray) {
            if (!child.isJsonObject) continue
            val obj = child.asJsonObject
            val code = normalizeCurrency(obj.text("quote")) ?: continue
            if (code != base && quotes.contains(code) && !byCode.containsKey(code)) {
                val rate = plainNumber(obj.text("rate")) ?: continue
                val rateDecimal = rate.toBigDecimalOrNull() ?: continue
                if (rateDecimal <= BigDecimal.ZERO) continue
                val entryDate = obj.text("date")?.trim().orEmpty()
                if (FeedProtocol.isIsoDate(entryDate) && (date.isEmpty() || entryDate < date)) {
                    date = entryDate
                }
                val inv = computeInv(rate) ?: continue
                byCode[code] = FxItemParts(code, FxNames.of(code), rate, inv, FeedProtocol.fxDisplayUnit(inv.toDouble()))
            }
        }
        val items = ArrayList<FeedProtocol.FxItem>()
        for (code in quotes) {
            val parts = byCode[code] ?: continue
            items.add(FeedProtocol.FxItem(parts.code, parts.name, parts.rate, parts.inv, parts.unit))
            if (items.size >= FeedProtocol.MAX_FX_ITEMS) break
        }
        if (items.isEmpty()) {
            return FxOutcome.empty(FeedProtocol.REASONS.SOURCE_ERROR, "暂无汇率数据")
        }
        return FxOutcome(items = items, src = src, date = date.ifEmpty { FeedTime.formatIsoDate(clock(), FeedTime.BEIJING) })
    }

    // ------------------------------------------------------------------
    // 币种表（24 小时缓存，用于请求前过滤 + 422 重试）
    // ------------------------------------------------------------------

    private suspend fun supportedCurrencies(force: Boolean): Set<String>? {
        val key = CURRENCIES_CACHE_KEY
        val entry = cache.read(key)
        if (!force && cache.isFresh(entry, currenciesTtlMillis)) {
            parseCurrencyTable(entry!!.json)?.let { return it }
        }
        val response = request("api.frankfurter.dev", "$frankfurterEndpoint/currencies")
        if (response is SourceResponse.Body && response.statusOk) {
            val parsed = parseCurrencyTable(response.body)
            if (parsed != null && parsed.isNotEmpty()) {
                cache.write(key, response.body, clock())
                return parsed
            }
        }
        return parseCurrencyTable(entry?.json)
    }

    private fun parseCurrencyTable(body: String?): Set<String>? {
        if (body.isNullOrBlank()) return null
        val root: JsonElement = try {
            JsonParser.parseString(body)
        } catch (_: Exception) {
            return null
        }
        if (!root.isJsonArray) return null
        val out = LinkedHashSet<String>()
        for (child in root.asJsonArray) {
            if (!child.isJsonObject) continue
            val obj = child.asJsonObject
            val type = obj.text("type")?.trim()?.lowercase(Locale.US)
            if (!type.isNullOrEmpty() && type != "currency") continue
            val code = normalizeCurrency(obj.text("iso_code")) ?: continue
            out.add(code)
        }
        return if (out.isEmpty()) null else out
    }

    // ------------------------------------------------------------------
    // ExchangeRate-API（默认关闭）
    // ------------------------------------------------------------------

    private suspend fun fetchErApi(base: String, quotes: List<String>): FxOutcome {
        val body = when (val response = request("open.er-api.com", erApiEndpoint + base)) {
            is SourceResponse.Error -> return FxOutcome.empty(response.reason, response.msg)
            is SourceResponse.Body -> response
        }
        if (!body.statusOk) {
            return FxOutcome.empty(statusReason(body.status), statusMessage(body.status))
        }
        val root: JsonElement = try {
            JsonParser.parseString(body.body)
        } catch (_: Exception) {
            return FxOutcome.empty(FeedProtocol.REASONS.SOURCE_ERROR, "汇率源返回异常")
        }
        if (!root.isJsonObject) return FxOutcome.empty(FeedProtocol.REASONS.SOURCE_ERROR, "汇率源返回异常")
        val obj = root.asJsonObject
        if (obj.text("result") != "success") {
            return FxOutcome.empty(FeedProtocol.REASONS.SOURCE_ERROR, "汇率源返回异常")
        }
        val ratesElement = obj.get("rates")
        if (ratesElement == null || !ratesElement.isJsonObject) {
            return FxOutcome.empty(FeedProtocol.REASONS.SOURCE_ERROR, "暂无汇率数据")
        }
        val rates = ratesElement.asJsonObject
        val items = LinkedHashMap<String, FeedProtocol.FxItem>()
        for (code in quotes) {
            val rate = plainNumber(rates.text(code)) ?: continue
            val decimal = rate.toBigDecimalOrNull() ?: continue
            if (decimal <= BigDecimal.ZERO) continue
            val inv = computeInv(rate) ?: continue
            items[code] = FeedProtocol.FxItem(
                code,
                FxNames.of(code),
                rate,
                inv,
                FeedProtocol.fxDisplayUnit(inv.toDouble()),
            )
        }
        if (items.isEmpty()) {
            return FxOutcome.empty(FeedProtocol.REASONS.SOURCE_ERROR, "暂无汇率数据")
        }
        val unix = obj.number("time_last_update_unix")?.toLong()
        val date = if (unix != null && unix > 0L) {
            FeedTime.formatIsoDate(unix * 1000L, TimeZone.getTimeZone("UTC"))
        } else {
            FeedTime.formatIsoDate(clock(), FeedTime.BEIJING)
        }
        return FxOutcome(items = items.values.toList(), src = "er-api", date = date)
    }

    // ------------------------------------------------------------------
    // 工具
    // ------------------------------------------------------------------

    private suspend fun request(host: String, url: String): SourceResponse = try {
        limiter.acquire(host)
        val result = http.get(url)
        SourceResponse.Body(status = result.status, body = result.body)
    } catch (e: CancellationException) {
        throw e
    } catch (e: SocketTimeoutException) {
        SourceResponse.Error(FeedProtocol.REASONS.SOURCE_TIMEOUT, "汇率源响应超时")
    } catch (e: UnknownHostException) {
        SourceResponse.Error(offlineOrError(), "汇率源不可达")
    } catch (e: ConnectException) {
        SourceResponse.Error(offlineOrError(), "汇率源连接失败")
    } catch (e: IOException) {
        SourceResponse.Error(offlineOrError(), "汇率源返回异常")
    } catch (e: Exception) {
        SourceResponse.Error(FeedProtocol.REASONS.SOURCE_ERROR, "汇率源返回异常")
    }

    private fun offlineOrError(): String =
        if (!network.isOnline()) FeedProtocol.REASONS.PHONE_OFFLINE else FeedProtocol.REASONS.SOURCE_ERROR

    private fun statusReason(status: Int): String = when (status) {
        401, 403 -> FeedProtocol.REASONS.SOURCE_BLOCKED
        429 -> FeedProtocol.REASONS.RATE_LIMITED
        else -> FeedProtocol.REASONS.SOURCE_ERROR
    }

    private fun statusMessage(status: Int): String = when (status) {
        401, 403 -> "汇率源拒绝访问"
        429 -> "请求太频繁，请稍后再试"
        else -> "汇率源返回异常（HTTP $status）"
    }

    private fun normalizeCurrency(raw: String?): String? {
        val text = raw?.trim()?.uppercase(Locale.US).orEmpty()
        if (text.length != 3) return null
        if (!text.all { it in 'A'..'Z' }) return null
        return text
    }

    /**
     * 校验并保留源文本的数字（rate 要求「原样保留源精度」，不 strip 尾零）。
     * 只接受普通十进制写法（协议 `isNumericText`），不接受科学计数法。
     */
    private fun plainNumber(raw: String?): String? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty() || !FeedProtocol.isNumericText(text)) return null
        if (text.length > FeedProtocol.MAX_NUMBER_CHARS) return null
        return try {
            if (BigDecimal(text) <= BigDecimal.ZERO) null else text
        } catch (_: NumberFormatException) {
            null
        }
    }

    /** `1 quote = inv base`：inv ≥ 1 保留 4 位小数，否则 6 位（HALF_UP）。 */
    fun computeInv(rate: String): String? {
        val decimal = try {
            BigDecimal(rate)
        } catch (_: NumberFormatException) {
            return null
        }
        if (decimal <= BigDecimal.ZERO) return null
        val scale = if (decimal <= BigDecimal.ONE) 4 else 6
        return try {
            BigDecimal.ONE.divide(decimal, scale, RoundingMode.HALF_UP).toPlainString()
        } catch (_: ArithmeticException) {
            null
        }
    }

    private data class FxItemParts(
        val code: String,
        val name: String,
        val rate: String,
        val inv: String,
        val unit: Int,
    )

    private data class CachedFx(
        val src: String,
        val date: String,
        val fetchedAt: String,
        val items: List<FeedProtocol.FxItem>,
    )

    private data class FxOutcome(
        val items: List<FeedProtocol.FxItem>,
        val src: String,
        val date: String,
        val failure: FxFailure? = null,
        val needsCurrencyRefresh: Boolean = false,
    ) {
        companion object {
            fun empty(reason: String, msg: String): FxOutcome = FxOutcome(
                items = emptyList(),
                src = "",
                date = "",
                failure = FxFailure(reason, msg),
            )
        }
    }

    private data class FxFailure(val reason: String, val msg: String)

    private sealed class SourceResponse {
        data class Body(val status: Int, val body: String) : SourceResponse() {
            val statusOk: Boolean get() = status in 200..299
        }

        data class Error(val reason: String, val msg: String) : SourceResponse()
    }

    companion object {
        const val CACHE_TTL_MS = 6 * 60 * 60 * 1000L
        const val FORCE_COOLDOWN_MS = 30 * 60 * 1000L
        const val CURRENCIES_TTL_MS = 24 * 60 * 60 * 1000L
        const val FRANKFURTER_INTERVAL_MS = 500L

        /**
         * ExchangeRate-API 默认关闭：条款要求署名且禁止再分发，手环展示是否算再分发
         * 尚无书面答复。实现与测试入口保留，确认后可改为 true。
         */
        const val ER_API_ENABLED_DEFAULT = false

        const val FRANKFURTER_ENDPOINT = "https://api.frankfurter.dev/v2"
        const val ER_API_ENDPOINT = "https://open.er-api.com/v6/latest/"
        const val CURRENCIES_CACHE_KEY = "fx.currencies"
    }
}

/** 内置币种中文名；未知币种显示代码本身（协议约定手环不内置币种表）。 */
object FxNames {

    private val NAMES: Map<String, String> = mapOf(
        "USD" to "美元",
        "EUR" to "欧元",
        "HKD" to "港币",
        "JPY" to "日元",
        "GBP" to "英镑",
        "KRW" to "韩元",
        "AUD" to "澳元",
        "CAD" to "加元",
        "SGD" to "新加坡元",
        "TWD" to "新台币",
        "CNY" to "人民币",
        "CHF" to "瑞士法郎",
        "NZD" to "新西兰元",
        "THB" to "泰铢",
        "MYR" to "马来西亚林吉特",
        "RUB" to "俄罗斯卢布",
        "INR" to "印度卢比",
        "BRL" to "巴西雷亚尔",
        "ZAR" to "南非兰特",
        "MXN" to "墨西哥比索",
        "SEK" to "瑞典克朗",
        "NOK" to "挪威克朗",
        "DKK" to "丹麦克朗",
        "TRY" to "土耳其里拉",
        "AED" to "阿联酋迪拉姆",
        "SAR" to "沙特里亚尔",
        "PHP" to "菲律宾比索",
        "VND" to "越南盾",
        "IDR" to "印尼盾",
        "PLN" to "波兰兹罗提",
        "CZK" to "捷克克朗",
        "HUF" to "匈牙利福林",
        "ILS" to "以色列新谢克尔",
    )

    fun of(code: String): String = NAMES[code.uppercase(Locale.US)] ?: code.uppercase(Locale.US)
}
// ------------------------------------------------------------------
// Gson JsonObject 便捷读取（文件内私有，避免与 StockParsers 的私有扩展冲突）
// ------------------------------------------------------------------

private fun JsonObject.text(key: String): String? {
    val element = get(key) ?: return null
    if (!element.isJsonPrimitive) return null
    val primitive = element.asJsonPrimitive
    return when {
        primitive.isString -> primitive.asString
        primitive.isNumber -> primitive.asString
        else -> null
    }
}

private fun JsonObject.number(key: String): Number? {
    val element = get(key) ?: return null
    if (!element.isJsonPrimitive || !element.asJsonPrimitive.isNumber) return null
    return element.asJsonPrimitive.asNumber
}
