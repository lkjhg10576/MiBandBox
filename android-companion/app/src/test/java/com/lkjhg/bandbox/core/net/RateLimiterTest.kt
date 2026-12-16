package com.lkjhg.bandbox.core.net

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [RateLimiter] 纯 JVM 单测：同 host 最小间隔、跨 host 互不影响、抖动可注入。
 */
class RateLimiterTest {

    @Test
    fun `same host waits the configured interval`() = runBlocking {
        var now = 0L
        val waits = mutableListOf<Long>()
        val limiter = RateLimiter(
            intervalMillis = { 1_000L },
            clock = { now },
            sleeper = { ms ->
                waits += ms
                now += ms
            },
        )

        assertEquals(0L, limiter.acquire("qt.gtimg.cn"))
        assertEquals(1_000L, limiter.acquire("qt.gtimg.cn"))
        assertEquals(listOf(1_000L), waits)
    }

    @Test
    fun `different hosts have independent clocks`() = runBlocking {
        var now = 0L
        val waits = mutableListOf<Long>()
        val limiter = RateLimiter(
            intervalMillis = { 500L },
            clock = { now },
            sleeper = { ms ->
                waits += ms
                now += ms
            },
        )

        limiter.acquire("qt.gtimg.cn")
        limiter.acquire("push2.eastmoney.com")
        assertTrue(waits.isEmpty())

        limiter.acquire("qt.gtimg.cn")
        assertEquals(listOf(500L), waits)
    }

    @Test
    fun `host interval can differ by host`() = runBlocking {
        var now = 0L
        val waits = mutableListOf<Long>()
        val limiter = RateLimiter(
            intervalMillis = { host -> if (host.contains("eastmoney")) 1_000L else 500L },
            clock = { now },
            sleeper = { ms ->
                waits += ms
                now += ms
            },
        )

        limiter.acquire("push2.eastmoney.com")
        limiter.acquire("push2.eastmoney.com")
        assertEquals(listOf(1_000L), waits)
    }
}