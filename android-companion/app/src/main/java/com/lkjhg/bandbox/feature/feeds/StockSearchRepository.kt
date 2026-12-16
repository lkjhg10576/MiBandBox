package com.lkjhg.bandbox.feature.feeds

import com.lkjhg.bandbox.core.net.HttpFetcher
import com.lkjhg.bandbox.core.net.NetworkProbe
import com.lkjhg.bandbox.core.net.RateLimiter
import kotlinx.coroutines.CancellationException
import java.io.IOException
import java.net.URLEncoder

/**
 * 一次股票搜索的结果。
 *
 * `ok=true` 且 `items` 为空表示上游正常但无匹配；`ok=false` 表示上游失败 / 无网 / 查询非法。
 * `source` 取 `tencent` / `eastmoney` / 空串（用于诊断日志，不下发手环）。
 */
data class StockSearchResult(
    val ok: Boolean,
    val query: String = "",
    val items: List<StockSearchItem> = emptyList(),
    val source: String = "",
    val reason: String? = null,
    val msg: String? = null,
)

/**
 * 自选股搜索仓库：腾讯 smartbox 主源 + 东方财富 suggest 备源。
 *
 * - 输入先 trim；空查询不发请求；超过 [StockSearchParsers.MAX_QUERY_CHARS] 截断；
 * - 主源返回合法报文（哪怕空结果）就不打备源，避免无谓放大请求；主源失败 / 报文不可识别时
 *   才降级东财；
 * - 结果统一走 [StockSearchParsers.rank] 按相关性重排，并按代码去重、截到 [limit]；
 * - 请求经 [RateLimiter] 按 host 限流（腾讯 0.5s / 东财 1s + 抖动），与行情仓库共用间隔口径；
 * - 只读公网公开接口，不携带任何用户标识；无 Android 依赖，JVM 单测直接覆盖。
 */
class StockSearchRepository(
    private val http: HttpFetcher,
    private val limiter: RateLimiter = RateLimiter(
        intervalMillis = { host -> if (host.contains("eastmoney")) EASTMONEY_INTERVAL_MS else TENCENT_INTERVAL_MS },
        jitterMillis = EASTMONEY_JITTER_MS,
    ),
    private val network: NetworkProbe = NetworkProbe.ALWAYS,
    private val limit: Int = DEFAULT_LIMIT,
    private val smartboxEndpoint: String = SMARTBOX_ENDPOINT,
    private val eastMoneyEndpoint: String = EASTMONEY_ENDPOINT,
) {

    /**
     * 按完整自选代码反查展示名（直接输入代码加入自选时补名称用）。
     *
     * 查询串取代码去掉市场前缀（`sh600519` → `600519`、`hk00700` → `00700`、`usAAPL` → `AAPL`）；
     * 港股 5 位数字代码直接命中；美股指数内置代码（`usIXIC` 等）查询词是 `IXIC` 也能命中。
     * 找到同代码结果才返回名称，否则 null（不猜、不拿相似结果的名称）。
     */
    suspend fun lookupName(rawCode: String): String? {
        val code = StockUniverse.normalizeCustomCode(rawCode) ?: return null
        if (!network.isOnline()) return null
        val query = when {
            code.startsWith("sh") || code.startsWith("sz") || code.startsWith("hk") -> code.substring(2)
            code.startsWith("us") -> code.substring(2)
            else -> code
        }
        val primary = fetchSmartbox(query)
        val items = primary ?: fetchEastMoney(query) ?: return null
        return items.firstOrNull { it.code == code }?.name
    }

    suspend fun search(rawQuery: String): StockSearchResult {
        val query = rawQuery.trim().take(StockSearchParsers.MAX_QUERY_CHARS)
        if (query.isEmpty()) {
            return StockSearchResult(
                ok = false,
                query = query,
                reason = FeedProtocol.REASONS.BAD_REQUEST,
                msg = "请输入股票代码、名称或拼音",
            )
        }
        if (!network.isOnline()) {
            return StockSearchResult(
                ok = false,
                query = query,
                reason = FeedProtocol.REASONS.PHONE_OFFLINE,
                msg = "手机当前无网络",
            )
        }

        val primary = fetchSmartbox(query)
        if (primary != null) {
            return StockSearchResult(
                ok = true,
                query = query,
                items = StockSearchParsers.rank(primary, query).take(limit),
                source = "tencent",
            )
        }
        val secondary = fetchEastMoney(query)
        if (secondary != null) {
            return StockSearchResult(
                ok = true,
                query = query,
                items = StockSearchParsers.rank(secondary, query).take(limit),
                source = "eastmoney",
            )
        }
        return StockSearchResult(
            ok = false,
            query = query,
            reason = FeedProtocol.REASONS.SOURCE_ERROR,
            msg = "搜索源暂不可用，请稍后再试",
        )
    }

    /** 返回 null 表示主源不可用（应降级备源）；空表表示上游正常但无匹配。 */
    private suspend fun fetchSmartbox(query: String): List<StockSearchItem>? {
        val url = smartboxEndpoint + encode(query) + "&t=all"
        val body = when (val response = request("smartbox.gtimg.cn", url)) {
            is SourceResponse.Error -> return null
            is SourceResponse.Body -> response
        }
        if (!body.statusOk) return null
        return StockSearchParsers.parseSmartbox(body.body, limit)
    }

    private suspend fun fetchEastMoney(query: String): List<StockSearchItem>? {
        val url = eastMoneyEndpoint + encode(query) + "&type=14&count=$limit"
        val body = when (val response = request("searchapi.eastmoney.com", url)) {
            is SourceResponse.Error -> return null
            is SourceResponse.Body -> response
        }
        if (!body.statusOk) return null
        return StockSearchParsers.parseEastMoney(body.body, limit)
    }

    private suspend fun request(host: String, url: String): SourceResponse {
        return try {
            limiter.acquire(host)
            val result = http.get(url)
            SourceResponse.Body(status = result.status, body = result.body)
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            SourceResponse.Error
        } catch (e: Exception) {
            SourceResponse.Error
        }
    }

    private fun encode(text: String): String =
        URLEncoder.encode(text, Charsets.UTF_8.name()).replace("+", "%20")

    private sealed class SourceResponse {
        data class Body(val status: Int, val body: String) : SourceResponse() {
            val statusOk: Boolean get() = status in 200..299
        }

        object Error : SourceResponse()
    }

    companion object {
        const val DEFAULT_LIMIT = 8
        const val TENCENT_INTERVAL_MS = 500L
        const val EASTMONEY_INTERVAL_MS = 1_000L
        const val EASTMONEY_JITTER_MS = 200L

        const val SMARTBOX_ENDPOINT = "https://smartbox.gtimg.cn/s3/?v=2&q="
        const val EASTMONEY_ENDPOINT = "https://searchapi.eastmoney.com/api/suggest/get?input="
    }
}
