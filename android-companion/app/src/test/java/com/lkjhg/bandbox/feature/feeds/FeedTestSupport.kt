package com.lkjhg.bandbox.feature.feeds

import com.lkjhg.bandbox.core.net.HttpFetcher
import com.lkjhg.bandbox.core.net.HttpResult
import com.lkjhg.bandbox.core.net.JsonCache
import com.lkjhg.bandbox.core.net.KeyValueStore
import com.lkjhg.bandbox.core.net.NetworkProbe
import com.lkjhg.bandbox.core.net.RateLimiter
import java.nio.charset.Charset

/**
 * 信息流单测公共夹具：内存 KV、可编程假 HTTP、无延迟限流器、fixture 读取。
 *
 * 全部为纯 JVM 实现，不依赖 Android framework，也不访问真实网络。
 */
object FeedTestSupport {

    const val NOW = 1_700_000_000_000L

    /** 内存 KeyValueStore（替代 SharedPreferences）。 */
    class MemoryKeyValueStore : KeyValueStore {
        val values = LinkedHashMap<String, String>()

        override fun getString(key: String): String? = values[key]

        override fun putString(key: String, value: String) {
            values[key] = value
        }

        override fun remove(key: String) {
            values.remove(key)
        }
    }

    /** 可编程假 HTTP：记录调用，按 URL 返回预置报文（handler 可 suspend，便于并发用例）。 */
    class FakeHttp(
        private val handler: suspend (String, Charset?) -> HttpResult,
    ) : HttpFetcher {

        data class Call(val url: String, val charset: Charset?)

        val calls = mutableListOf<Call>()

        override suspend fun get(
            url: String,
            forceCharset: Charset?,
            headers: Map<String, String>,
        ): HttpResult {
            calls += Call(url, forceCharset)
            return handler(url, forceCharset)
        }

        fun urlsMatching(fragment: String): List<String> = calls.map { it.url }.filter { it.contains(fragment) }
    }

    fun noDelayLimiter(): RateLimiter = RateLimiter(
        intervalMillis = { 0L },
        jitterMillis = 0L,
        sleeper = { },
    )

    fun ok(body: String, status: Int = 200): HttpResult =
        HttpResult(status = status, body = body, charset = "UTF-8", bytes = body.toByteArray().size)

    fun readFixture(name: String): String {
        val loader = FeedTestSupport::class.java.classLoader
            ?: error("classloader unavailable")
        val stream = loader.getResourceAsStream("feeds/$name")
            ?: error("fixture not found: feeds/$name")
        return stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
    }

    fun stockRepository(
        http: HttpFetcher,
        store: KeyValueStore = MemoryKeyValueStore(),
        settings: FeedSettings = FeedSettings(store),
        clock: () -> Long = { NOW },
        network: NetworkProbe = NetworkProbe.ALWAYS,
        ttlMillis: Long = StockRepository.CACHE_TTL_MS,
        forceCooldownMillis: Long = StockRepository.FORCE_COOLDOWN_MS,
    ): StockRepository = StockRepository(
        http = http,
        cache = JsonCache(store, clock),
        settings = settings,
        limiter = noDelayLimiter(),
        network = network,
        clock = clock,
        ttlMillis = ttlMillis,
        forceCooldownMillis = forceCooldownMillis,
    )

    fun fxRepository(
        http: HttpFetcher,
        store: KeyValueStore = MemoryKeyValueStore(),
        settings: FeedSettings = FeedSettings(store),
        clock: () -> Long = { NOW },
        network: NetworkProbe = NetworkProbe.ALWAYS,
        erApiEnabled: Boolean = false,
        ttlMillis: Long = FxRepository.CACHE_TTL_MS,
        forceCooldownMillis: Long = FxRepository.FORCE_COOLDOWN_MS,
    ): FxRepository = FxRepository(
        http = http,
        cache = JsonCache(store, clock),
        settings = settings,
        limiter = noDelayLimiter(),
        network = network,
        clock = clock,
        erApiEnabled = erApiEnabled,
        ttlMillis = ttlMillis,
        forceCooldownMillis = forceCooldownMillis,
    )
}