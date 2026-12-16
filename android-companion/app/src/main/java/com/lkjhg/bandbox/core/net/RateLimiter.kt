package com.lkjhg.bandbox.core.net

import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random

/**
 * 按 host 的最小请求间隔限流器（`Mutex` + `delay`）。
 *
 * - 每个 host 一把锁，慢 host 不会拖住快 host；
 * - 间隔可由调用方按 host 配置（腾讯 ≥ 0.5 秒、东财 ≥ 1 秒 + 抖动）；
 * - [clock] / [sleeper] 可注入，单测用假时钟验证「第二次请求确实等了」。
 */
class RateLimiter(
    private val intervalMillis: (String) -> Long = { DEFAULT_INTERVAL_MS },
    private val jitterMillis: Long = 0L,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val sleeper: suspend (Long) -> Unit = { delay(it) },
    private val random: Random = Random.Default,
) {

    private val locks = ConcurrentHashMap<String, Mutex>()
    private val lastAtMillis = ConcurrentHashMap<String, Long>()

    /**
     * 等待到该 host 允许发下一次请求的时点，返回实际等待的毫秒数（0 = 无需等待）。
     */
    suspend fun acquire(host: String): Long {
        val key = host.trim().lowercase(Locale.US)
        val lock = locks.computeIfAbsent(key) { Mutex() }
        return lock.withLock {
            val now = clock()
            val last = lastAtMillis[key]
            val jitter = if (jitterMillis > 0L) random.nextLong(0L, jitterMillis + 1L) else 0L
            val earliest = if (last == null) now else last + intervalMillis(key) + jitter
            val wait = earliest - now
            if (wait > 0L) sleeper(wait)
            lastAtMillis[key] = clock()
            if (wait > 0L) wait else 0L
        }
    }

    companion object {
        const val DEFAULT_INTERVAL_MS = 500L
    }
}