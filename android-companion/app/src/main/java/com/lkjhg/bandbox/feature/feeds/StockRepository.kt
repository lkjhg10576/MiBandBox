package com.lkjhg.bandbox.feature.feeds

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonParser
import com.lkjhg.bandbox.core.net.HttpFetcher
import com.lkjhg.bandbox.core.net.JsonCache
import com.lkjhg.bandbox.core.net.NetworkProbe
import com.lkjhg.bandbox.core.net.RateLimiter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.charset.Charset
import java.util.concurrent.ConcurrentHashMap

/**
 * 一次股指查询的结果（协议应答 / 推送的仓库层形态）。
 *
 * `ok=true, cached=false` = 本次真实上游成功；`ok=true, cached=true` = 缓存 / 冷却 /
 * 上游失败回退（`src` / `fetchedAt` / `items` 保留最后一次成功值）；`ok=false` = 无可用数据。
 */
data class StockSnapshot(
    val ok: Boolean,
    val group: String,
    val src: String = "",
    val tz: String = "",
    val quoteAt: String = "",
    val fetchedAt: String = "",
    val cached: Boolean = false,
    val items: List<FeedProtocol.StockItem> = emptyList(),
    val reason: String? = null,
    val msg: String? = null,
)

/**
 * 股指仓库：腾讯主源 + 东财备源 + 30 秒 TTL / 30 秒 force 冷却。
 *
 * - 上游请求按仓库串行（`Mutex`），并用 [RateLimiter] 限制同一 host 的请求间隔；
 * - 任何失败都优先回退「最后一次成功缓存」，回退帧 `cached=true`；
 * - 只有本次真实上游成功才 `cached=false`；
 * - 输出已裁剪为协议 `items{code,name,price,pct,buy,shares,change}`，名称 ≤ 12 字符；
 *   `buy` / `shares` 仅自选组从 [FeedSettings.customStockBuys] / [FeedSettings.customStockShares]
 *   取值（内置指数无持仓字段）；`change` 为行情源涨跌额（供手环详情页精确计算今日盈亏）。
 *
 * 无 Android 依赖，构造参数可注入假 HTTP / 假时钟，JVM 单测直接覆盖。
 */
class StockRepository(
    private val http: HttpFetcher,
    private val cache: JsonCache,
    private val settings: FeedSettings,
    private val limiter: RateLimiter = RateLimiter(
        intervalMillis = { host -> if (host.contains("eastmoney")) EASTMONEY_INTERVAL_MS else TENCENT_INTERVAL_MS },
        jitterMillis = EASTMONEY_JITTER_MS,
    ),
    private val network: NetworkProbe = NetworkProbe.ALWAYS,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val ttlMillis: Long = CACHE_TTL_MS,
    private val forceCooldownMillis: Long = FORCE_COOLDOWN_MS,
    private val tencentEndpoint: String = TENCENT_ENDPOINT,
    private val eastMoneyEndpoint: String = EASTMONEY_ENDPOINT,
) {

    private val gson: Gson = GsonBuilder().disableHtmlEscaping().create()
    private val upstreamMutex = Mutex()
    private val lastUpstreamAt = ConcurrentHashMap<String, Long>()

    suspend fun get(group: String, force: Boolean = false): StockSnapshot {
        val normalized = FeedProtocol.normalizeGroup(group)
            ?: return failure(group, FeedProtocol.REASONS.BAD_REQUEST, "分组无效")
        val codes = StockUniverse.codesFor(normalized, settings.customStockCodes())
        if (codes.isEmpty()) {
            return failure(normalized, FeedProtocol.REASONS.NOT_FOUND, "自选列表为空")
        }
        val cacheKeyValue = cacheKey(normalized)
        val cachedEntry = cache.read(cacheKeyValue)
        if (!force && cache.isFresh(cachedEntry, ttlMillis)) {
            return fromCache(normalized, cachedEntry!!)
        }
        if (force && cachedEntry != null && isCoolingDown(stateKey(normalized), clock())) {
            return fromCache(normalized, cachedEntry)
        }

        return upstreamMutex.withLock {
            // 等锁期间可能已有并发请求刷新过缓存，进锁后再判一次。
            val entry = cache.read(cacheKeyValue)
            if (!force && cache.isFresh(entry, ttlMillis)) return@withLock fromCache(normalized, entry!!)
            if (force && entry != null && isCoolingDown(stateKey(normalized), clock())) return@withLock fromCache(normalized, entry)
            if (!network.isOnline()) {
                return@withLock fallbackOrFail(normalized, entry, FeedProtocol.REASONS.PHONE_OFFLINE, "手机当前无网络")
            }

            lastUpstreamAt[stateKey(normalized)] = clock()
            val primary = fetchTencent(normalized, codes)
            if (primary.quotes.isNotEmpty()) {
                return@withLock success(normalized, primary.quotes, "tencent", fresh = true, cacheKeyValue)
            }
            val secondary = fetchEastMoney(normalized, codes)
            if (secondary.quotes.isNotEmpty()) {
                return@withLock success(normalized, secondary.quotes, "eastmoney", fresh = true, cacheKeyValue)
            }
            val reason = primary.failure?.reason ?: secondary.failure?.reason ?: FeedProtocol.REASONS.SOURCE_ERROR
            val msg = primary.failure?.msg ?: secondary.failure?.msg ?: "行情源返回异常"
            fallbackOrFail(normalized, entry, reason, msg)
        }
    }

    private fun success(
        group: String,
        quotes: List<StockQuote>,
        src: String,
        fresh: Boolean,
        cacheKey: String,
    ): StockSnapshot {
        val items = applyHoldings(group, toItems(quotes))
        if (items.isEmpty()) {
            return failure(group, FeedProtocol.REASONS.SOURCE_ERROR, "暂无行情数据")
        }
        val oldest = quotes.minByOrNull { it.quoteEpochMillis } ?: return failure(
            group,
            FeedProtocol.REASONS.SOURCE_ERROR,
            NO_DATA_MSG,
        )
        val tz = if (group == "custom") oldest.tz else tzForGroup(group)
        val quoteAt = FeedTime.formatQuoteAt(oldest.quoteEpochMillis, oldest.tz)
        val fetchedAt = FeedTime.formatShortTime(clock(), FeedTime.BEIJING)
        val snapshot = StockSnapshot(
            ok = true,
            group = group,
            src = src,
            tz = tz,
            quoteAt = quoteAt,
            fetchedAt = fetchedAt,
            cached = !fresh,
            items = items,
        )
        // 用进入请求时算好的键写回：配置在请求途中变化也不会写进新列表的缓存位。
        cache.write(cacheKey, gson.toJson(CachedStock(src, tz, quoteAt, fetchedAt, items)), clock())
        return snapshot
    }

    private fun fromCache(group: String, entry: JsonCache.Entry): StockSnapshot {
        val cached = try {
            gson.fromJson(entry.json, CachedStock::class.java)
        } catch (_: Exception) {
            null
        }
        if (cached == null || cached.items.isEmpty()) {
            return failure(group, FeedProtocol.REASONS.SOURCE_ERROR, "缓存不可用")
        }
        // 旧缓存可能缺 buy/shares/change（Gson 反射置 null）或写入后又改过持仓：读缓存时统一清洗并挂当前配置。
        val items = applyHoldings(
            group,
            cached.items.map {
                it.copy(
                    buy = FeedProtocol.normalizeBuy(it.buy),
                    shares = FeedProtocol.normalizeShares(it.shares),
                    change = FeedProtocol.normalizeChange(it.change),
                )
            },
        )
        return StockSnapshot(
            ok = true,
            group = group,
            src = cached.src,
            tz = cached.tz,
            quoteAt = cached.quoteAt,
            fetchedAt = cached.fetchedAt,
            cached = true,
            items = items,
        )
    }

    private fun fallbackOrFail(
        group: String,
        entry: JsonCache.Entry?,
        reason: String,
        msg: String,
    ): StockSnapshot {
        if (entry != null) {
            val cached = fromCache(group, entry)
            if (cached.ok) return cached
        }
        return failure(group, reason, msg)
    }

    private fun failure(group: String, reason: String, msg: String): StockSnapshot = StockSnapshot(
        ok = false,
        group = FeedProtocol.normalizeGroup(group) ?: FeedProtocol.DEFAULT_STOCK_GROUP,
        reason = FeedProtocol.normalizeReason(reason),
        msg = FeedProtocol.truncateText(msg, FeedProtocol.MAX_MSG_CHARS),
    )

    private fun isCoolingDown(key: String, now: Long): Boolean {
        val last = lastUpstreamAt[key] ?: return false
        return now - last in 0 until forceCooldownMillis
    }

    /**
     * 自选组的缓存 / 冷却键带上当前代码列表：增删代码立刻与旧缓存区隔开，
     * 不会把上一份列表的数据当成新列表的可用缓存。
     */
    private fun stateKey(group: String): String =
        if (group == "custom") {
            "stock:custom:" + settings.customStockCodes().joinToString(",")
        } else {
            "stock:$group"
        }

    private fun cacheKey(group: String): String = stateKey(group)

    private fun tzForGroup(group: String): String = when (group) {
        "hk" -> "HK"
        "us" -> "US"
        else -> "CN"
    }

    /** 自选组按代码挂当前买入价与已买入股数；内置分组保持空串。 */
    private fun applyHoldings(group: String, items: List<FeedProtocol.StockItem>): List<FeedProtocol.StockItem> {
        if (group != "custom") return items.map { it.copy(buy = "", shares = "") }
        val buys = settings.customStockBuys()
        val sharesMap = settings.customStockShares()
        return items.map { item ->
            item.copy(
                buy = buys[item.code] ?: "",
                shares = sharesMap[item.code] ?: "",
            )
        }
    }

    private fun toItems(quotes: List<StockQuote>): List<FeedProtocol.StockItem> {
        val out = ArrayList<FeedProtocol.StockItem>()
        for (quote in quotes) {
            if (out.size >= FeedProtocol.MAX_STOCK_ITEMS) break
            val price = FeedProtocol.normalizePrice(quote.price)
            val pct = FeedProtocol.normalizePct(quote.pct)
            if (price.isEmpty() || pct.isEmpty()) continue
            out.add(
                FeedProtocol.StockItem(
                    code = quote.code,
                    name = FeedProtocol.truncateText(quote.name, FeedProtocol.MAX_STOCK_NAME),
                    price = price,
                    pct = pct,
                    change = FeedProtocol.normalizeChange(quote.change),
                ),
            )
        }
        return out
    }

    // ------------------------------------------------------------------
    // 上游
    // ------------------------------------------------------------------

    private suspend fun fetchTencent(group: String, codes: List<String>): SourceOutcome {
        val url = tencentEndpoint + codes.joinToString(",")
        val body = when (val response = request("qt.gtimg.cn", url, GBK)) {
            is SourceResponse.Error -> return SourceOutcome.empty(response.reason, response.msg)
            is SourceResponse.Body -> response
        }
        if (!body.statusOk) {
            return SourceOutcome.empty(statusReason(body.status), statusMessage(body.status))
        }
        val parsed = TencentQuoteParser.parse(body.body, codes.toSet())
        if (parsed.quotes.isEmpty()) {
            return SourceOutcome.empty(FeedProtocol.REASONS.SOURCE_ERROR, "暂无行情数据")
        }
        return SourceOutcome(quotes = parsed.quotes, failure = null)
    }

    private suspend fun fetchEastMoney(group: String, codes: List<String>): SourceOutcome {
        val defs = if (group == "custom") {
            StockUniverse.customDefs(codes)
        } else {
            StockUniverse.defsFor(group)
        }
        // 自选组含美股个股时没有东财映射，放弃降级（不做错误映射）。
        if (defs.isEmpty() || defs.any { it.secid == null }) {
            return SourceOutcome.empty(FeedProtocol.REASONS.SOURCE_ERROR, "无备源映射")
        }
        val bySecid = defs.associateBy { it.secid!! }
        val url = eastMoneyEndpoint +
            "?fltt=2&invt=2&fields=f2,f3,f4,f12,f13,f14,f18,f124&secids=" +
            defs.joinToString(",") { it.secid!! }
        val body = when (val response = request("push2.eastmoney.com", url, null)) {
            is SourceResponse.Error -> return SourceOutcome.empty(response.reason, response.msg)
            is SourceResponse.Body -> response
        }
        // 403 / 429 不重试（也不做二次降级），直接按停用处理。
        if (!body.statusOk) {
            return SourceOutcome.empty(statusReason(body.status), statusMessage(body.status))
        }
        val parsed = EastMoneyQuoteParser.parse(body.body, bySecid)
        if (parsed.quotes.isEmpty()) {
            return SourceOutcome.empty(FeedProtocol.REASONS.SOURCE_ERROR, "备源暂无行情数据")
        }
        return SourceOutcome(quotes = parsed.quotes, failure = null)
    }

    private suspend fun request(host: String, url: String, charset: java.nio.charset.Charset?): SourceResponse {
        return try {
            limiter.acquire(host)
            val result = http.get(url, forceCharset = charset)
            SourceResponse.Body(status = result.status, body = result.body)
        } catch (e: CancellationException) {
            throw e
        } catch (e: SocketTimeoutException) {
            SourceResponse.Error(FeedProtocol.REASONS.SOURCE_TIMEOUT, "行情源响应超时")
        } catch (e: UnknownHostException) {
            SourceResponse.Error(offlineOrError(), "行情源不可达")
        } catch (e: ConnectException) {
            SourceResponse.Error(offlineOrError(), "行情源连接失败")
        } catch (e: IOException) {
            SourceResponse.Error(offlineOrError(), "行情源返回异常")
        } catch (e: Exception) {
            SourceResponse.Error(FeedProtocol.REASONS.SOURCE_ERROR, "行情源返回异常")
        }
    }

    private fun offlineOrError(): String =
        if (!network.isOnline()) FeedProtocol.REASONS.PHONE_OFFLINE else FeedProtocol.REASONS.SOURCE_ERROR

    private fun statusReason(status: Int): String = when (status) {
        401, 403 -> FeedProtocol.REASONS.SOURCE_BLOCKED
        429 -> FeedProtocol.REASONS.RATE_LIMITED
        else -> FeedProtocol.REASONS.SOURCE_ERROR
    }

    private fun statusMessage(status: Int): String = when (status) {
        401, 403 -> "行情源拒绝访问"
        429 -> "请求太频繁，请稍后再试"
        else -> "行情源返回异常（HTTP $status）"
    }

    private data class CachedStock(
        val src: String,
        val tz: String,
        val quoteAt: String,
        val fetchedAt: String,
        val items: List<FeedProtocol.StockItem>,
    )

    private data class SourceOutcome(
        val quotes: List<StockQuote>,
        val failure: SourceFailure?,
    ) {
        companion object {
            fun empty(reason: String, msg: String) = SourceOutcome(emptyList(), SourceFailure(reason, msg))
        }
    }

    private data class SourceFailure(val reason: String, val msg: String)

    private sealed class SourceResponse {
        data class Body(val status: Int, val body: String) : SourceResponse() {
            val statusOk: Boolean get() = status in 200..299
        }

        data class Error(val reason: String, val msg: String) : SourceResponse()
    }

    companion object {
        const val CACHE_TTL_MS = 30_000L
        const val FORCE_COOLDOWN_MS = 30_000L
        const val TENCENT_INTERVAL_MS = 500L
        const val EASTMONEY_INTERVAL_MS = 1_000L
        const val EASTMONEY_JITTER_MS = 200L

        /** 腾讯行情固定 GBK；不能用默认 UTF-8。 */
        val GBK: Charset = Charset.forName("GBK")

        const val TENCENT_ENDPOINT = "https://qt.gtimg.cn/q="
        const val EASTMONEY_ENDPOINT = "https://push2.eastmoney.com/api/qt/ulist.np/get"

        /** 上游解析成功但无条目时给手环的补充说明。 */
        const val NO_DATA_MSG = "暂无行情数据"
    }
}