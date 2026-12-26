package com.lkjhg.bandbox.feature.feeds

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.lkjhg.bandbox.core.net.HttpFetcher
import com.lkjhg.bandbox.core.net.JsonCache
import com.lkjhg.bandbox.core.net.NetworkProbe
import com.lkjhg.bandbox.core.net.UrlSafety
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentHashMap

/**
 * 热搜仓库：单源独立缓存（5 分钟 TTL）、手动冷却（常规 60 秒 / 百度 5 分钟）、
 * 故障隔离与熔断（连续 3 次普通失败停 30 分钟；403/验证码立即停用；429 遵循 Retry-After）、
 * 可选用户自建 DailyHotApi 公网 HTTPS 备用源（绝不预置第三方公共实例）。
 */
class HotRepository(
    private val http: HttpFetcher,
    private val cache: JsonCache,
    private val settings: FeedSettings,
    private val network: NetworkProbe = NetworkProbe.ALWAYS,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val ttlMillis: Long = CACHE_TTL_MS,
) {

    private data class CachedHot(
        val platform: String,
        val name: String,
        val src: String,
        val fetchedAt: String,
        val savedAtMillis: Long,
        val items: List<HotEntry>,
    )

    private data class RuntimeState(
        var lastManualAt: Long = 0L,
        var failCount: Int = 0,
        var pausedUntil: Long = 0L,
        var blocked: Boolean = false,
        var lastError: String = "",
        var lastSuccessAt: Long = 0L,
    )

    private val gson: Gson = GsonBuilder().disableHtmlEscaping().create()
    private val mutexByPlatform = ConcurrentHashMap<String, Mutex>()
    private val runtime = ConcurrentHashMap<String, RuntimeState>()

    fun enabledPlatforms(): List<FeedProtocol.HotPlatform> {
        val enabledSet = settings.hotEnabledPlatforms().toSet()
        return settings.hotPlatformOrder().mapNotNull { id ->
            if (!enabledSet.contains(id)) return@mapNotNull null
            val def = HotSources.byId(id)?.def ?: return@mapNotNull null
            FeedProtocol.HotPlatform(def.id, def.name)
        }
    }

    fun platformStatuses(): List<HotPlatformStatus> {
        val enabledSet = settings.hotEnabledPlatforms().toSet()
        return settings.hotPlatformOrder().mapNotNull { id ->
            val def = HotSources.byId(id)?.def ?: return@mapNotNull null
            val st = runtime[id] ?: RuntimeState()
            val cached = readCached(id)
            HotPlatformStatus(
                id = def.id,
                name = def.name,
                enabled = enabledSet.contains(id),
                lastSuccessAt = if (st.lastSuccessAt > 0L) st.lastSuccessAt else (cached?.savedAtMillis ?: 0L),
                lastError = st.lastError,
                failCount = st.failCount,
                pausedUntil = st.pausedUntil,
                blocked = st.blocked,
                note = def.note,
                minManualIntervalMs = def.minManualIntervalMs,
            )
        }
    }

    fun setPlatformEnabled(id: String, enabled: Boolean) {
        val pid = FeedProtocol.normalizePlatformId(id) ?: return
        if (HotSources.byId(pid) == null) return
        val cur = settings.hotEnabledPlatforms().toMutableList()
        if (enabled) {
            if (!cur.contains(pid)) cur.add(pid)
            // 用户重新启用时解除旧熔断
            resetPlatformState(pid)
        } else {
            cur.remove(pid)
        }
        settings.saveHotEnabledPlatforms(cur)
    }

    fun movePlatform(id: String, delta: Int) {
        val order = settings.hotPlatformOrder().toMutableList()
        val idx = order.indexOf(id)
        if (idx < 0) return
        val target = (idx + delta).coerceIn(0, order.size - 1)
        if (target == idx) return
        val item = order.removeAt(idx)
        order.add(target, item)
        settings.saveHotPlatformOrder(order)
    }

    /** 批量保存平台顺序（未列出的平台保持原相对顺序附在末尾）。 */
    fun setPlatformOrder(orderedIds: List<String>) {
        val current = settings.hotPlatformOrder()
        val clean = ArrayList<String>(current.size)
        for (id in orderedIds) {
            if (HotSources.byId(id) != null && !clean.contains(id)) {
                clean.add(id)
            }
        }
        for (id in current) {
            if (!clean.contains(id)) clean.add(id)
        }
        settings.saveHotPlatformOrder(clean)
    }

    fun resetPlatformState(id: String) {
        runtime[id] = RuntimeState()
    }

    fun dailyHotApiUrl(): String = settings.dailyHotApiUrl()

    fun saveDailyHotApiUrl(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            settings.saveDailyHotApiUrl("")
            return null
        }
        val norm = UrlSafety.normalizeBaseUrl(trimmed)
            ?: return "仅支持公网 HTTPS 地址（禁止内网/localhost/凭据）"
        settings.saveDailyHotApiUrl(norm)
        return null
    }

    /** 测试用户配置的自建 DailyHotApi 实例连通性。 */
    suspend fun testDailyHotApi(rawUrl: String): Pair<Boolean, String> {
        val base = UrlSafety.normalizeBaseUrl(rawUrl)
            ?: return false to "地址非法：仅支持公网 HTTPS"
        if (!network.isOnline()) return false to "手机当前无网络"
        return try {
            val res = withTimeout(REQUEST_TIMEOUT_MS) {
                http.getRaw("$base/v2ex?limit=5", requirePublicHttps = true)
            }
            if (!res.isSuccess) return false to "HTTP ${res.status}"
            val items = HotSources.parseDailyHotApi(res.body)
            if (items.isNotEmpty()) true to "连接成功（解析 ${items.size} 条）"
            else false to "响应格式不兼容 DailyHotApi"
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false to "连接失败：${e.message ?: e.javaClass.simpleName}"
        }
    }

    suspend fun get(requestedPlatform: String?, force: Boolean = false): HotSnapshot {
        val enabled = enabledPlatforms()
        val pid = FeedProtocol.normalizePlatformId(requestedPlatform).orEmpty()
            .ifEmpty { enabled.firstOrNull()?.id ?: "v2ex" }
        val source = HotSources.byId(pid)
            ?: return HotSnapshot(
                ok = false, platform = pid, name = pid,
                platforms = enabled,
                reason = FeedProtocol.REASONS.UNKNOWN_PLATFORM,
                msg = "暂不支持该平台",
            )
        if (enabled.none { it.id == pid }) {
            return HotSnapshot(
                ok = false, platform = pid, name = source.def.name,
                platforms = enabled,
                reason = FeedProtocol.REASONS.SOURCE_BLOCKED,
                msg = "该平台已在手机端关闭",
            )
        }

        val lock = mutexByPlatform.computeIfAbsent(pid) { Mutex() }
        return lock.withLock {
            val now = clock()
            val st = runtime.computeIfAbsent(pid) { RuntimeState() }
            val cached = readCached(pid)

            // 403 / 验证码已停用：立即停止请求，不走备用源
            if (st.blocked) {
                return@withLock cachedFallbackOrFail(
                    source, enabled, cached, FeedProtocol.REASONS.SOURCE_BLOCKED,
                    st.lastError.ifEmpty { "源站访问受限，已停止请求" },
                )
            }

            // 熔断 / 429 暂停期
            if (now < st.pausedUntil) {
                return@withLock cachedFallbackOrFail(
                    source, enabled, cached, FeedProtocol.REASONS.RATE_LIMITED,
                    st.lastError.ifEmpty { "该平台暂停请求中" },
                )
            }

            // TTL 缓存命中
            if (!force && cached != null && now - cached.savedAtMillis in 0 until ttlMillis) {
                return@withLock cached.toSnapshot(enabled, cached = true)
            }

            // 手动刷新冷却（百度 5 分钟，其余 60 秒）
            if (force && st.lastManualAt > 0L && now - st.lastManualAt in 0 until source.def.minManualIntervalMs) {
                if (cached != null) return@withLock cached.toSnapshot(enabled, cached = true)
                return@withLock HotSnapshot(
                    ok = false, platform = pid, name = source.def.name,
                    platforms = enabled,
                    reason = FeedProtocol.REASONS.RATE_LIMITED,
                    msg = "刷新过于频繁，请稍后再试",
                )
            }

            if (!network.isOnline()) {
                return@withLock cachedFallbackOrFail(
                    source, enabled, cached, FeedProtocol.REASONS.PHONE_OFFLINE, "手机当前无网络",
                )
            }

            if (force) st.lastManualAt = now

            // 1. 直连请求（6 秒超时，预留至少 2 秒给手环回包）
            val direct = fetchDirect(source, now)
            when (direct) {
                is FetchOutcome.Ok -> {
                    val saved = saveSuccess(source, direct.items, src = source.def.id, now = now)
                    st.failCount = 0
                    st.pausedUntil = 0L
                    st.lastError = ""
                    st.lastSuccessAt = now
                    return@withLock saved.toSnapshot(enabled, cached = false)
                }
                is FetchOutcome.Blocked -> {
                    st.blocked = true
                    st.lastError = direct.msg
                    // 遇到 403 / 验证码 / 明确限制：立即停止，绝不尝试备用实例
                    return@withLock cachedFallbackOrFail(source, enabled, cached, FeedProtocol.REASONS.SOURCE_BLOCKED, direct.msg)
                }
                is FetchOutcome.RateLimited -> {
                    val wait = direct.retryAfterMs ?: PAUSE_MS
                    st.pausedUntil = now + wait
                    st.lastError = direct.msg
                    return@withLock cachedFallbackOrFail(source, enabled, cached, FeedProtocol.REASONS.RATE_LIMITED, direct.msg)
                }
                is FetchOutcome.NormalError -> {
                    // 2. 仅普通网络失败 / 结构变化时，才允许尝试用户自建 DailyHotApi
                    val fallbackBase = settings.dailyHotApiUrl()
                    if (fallbackBase.isNotEmpty()) {
                        val backup = fetchDailyHotBackup(source, fallbackBase)
                        if (backup is FetchOutcome.Ok) {
                            val saved = saveSuccess(source, backup.items, src = "dailyhotapi", now = now)
                            st.failCount = 0
                            st.pausedUntil = 0L
                            st.lastError = ""
                            st.lastSuccessAt = now
                            return@withLock saved.toSnapshot(enabled, cached = false)
                        }
                    }
                    st.failCount++
                    st.lastError = direct.msg
                    if (st.failCount >= FAIL_PAUSE_THRESHOLD) {
                        st.pausedUntil = now + PAUSE_MS
                    }
                    return@withLock cachedFallbackOrFail(source, enabled, cached, direct.reason, direct.msg)
                }
            }
        }
    }

    private suspend fun fetchDirect(source: HotSource, now: Long): FetchOutcome {
        val resp = try {
            withTimeout(REQUEST_TIMEOUT_MS) {
                http.getRaw(source.def.url, requirePublicHttps = true)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
            return FetchOutcome.NormalError(FeedProtocol.REASONS.SOURCE_TIMEOUT, "热搜源响应超时")
        } catch (e: Exception) {
            return FetchOutcome.NormalError(FeedProtocol.REASONS.SOURCE_ERROR, "热搜源请求失败")
        }

        if (resp.status == 429) {
            val wait = RetryAfterParser.parseMillis(resp.header("retry-after"), now)
            return FetchOutcome.RateLimited(wait, "请求太频繁（429），已暂停")
        }
        if (HotSources.looksLikeBlockOrCaptcha(resp.status, resp.body)) {
            return FetchOutcome.Blocked("源站拒绝访问或要求验证，已停止")
        }
        if (!resp.isSuccess) {
            return FetchOutcome.NormalError(FeedProtocol.REASONS.SOURCE_ERROR, "HTTP ${resp.status}")
        }
        val items = try {
            source.parse(resp.body)
        } catch (e: Exception) {
            return FetchOutcome.NormalError(FeedProtocol.REASONS.SOURCE_ERROR, "数据结构变化，解析异常")
        }
        if (items.isEmpty()) {
            return FetchOutcome.NormalError(FeedProtocol.REASONS.SOURCE_ERROR, "解析结果为空（保留旧榜单）")
        }
        return FetchOutcome.Ok(items)
    }

    private suspend fun fetchDailyHotBackup(source: HotSource, baseUrl: String): FetchOutcome {
        val norm = UrlSafety.normalizeBaseUrl(baseUrl) ?: return FetchOutcome.NormalError(FeedProtocol.REASONS.BAD_REQUEST, "备用地址无效")
        return try {
            val resp = withTimeout(REQUEST_TIMEOUT_MS) {
                http.getRaw("$norm/${source.def.dailyHotSlug}?limit=20", requirePublicHttps = true)
            }
            if (!resp.isSuccess || HotSources.looksLikeBlockOrCaptcha(resp.status, resp.body)) {
                return FetchOutcome.NormalError(FeedProtocol.REASONS.SOURCE_ERROR, "备用源不可用")
            }
            val items = HotSources.parseDailyHotApi(resp.body)
            if (items.isEmpty()) FetchOutcome.NormalError(FeedProtocol.REASONS.SOURCE_ERROR, "备用源为空")
            else FetchOutcome.Ok(items)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            FetchOutcome.NormalError(FeedProtocol.REASONS.SOURCE_ERROR, "备用源请求失败")
        }
    }

    private fun saveSuccess(source: HotSource, items: List<HotEntry>, src: String, now: Long): CachedHot {
        val clean = items.take(FeedProtocol.MAX_HOT_ITEMS).mapIndexed { idx, e ->
            e.copy(rank = idx + 1)
        }
        val cached = CachedHot(
            platform = source.def.id,
            name = source.def.name,
            src = src,
            fetchedAt = FeedTime.formatShortTime(now, FeedTime.BEIJING),
            savedAtMillis = now,
            items = clean,
        )
        cache.write(cacheKey(source.def.id), gson.toJson(cached), now)
        return cached
    }

    private fun readCached(pid: String): CachedHot? {
        val entry = cache.read(cacheKey(pid)) ?: return null
        return try {
            val obj = gson.fromJson(entry.json, CachedHot::class.java) ?: return null
            if (obj.items.isEmpty()) null else obj
        } catch (_: Exception) {
            null
        }
    }

    private fun CachedHot.toSnapshot(platforms: List<FeedProtocol.HotPlatform>, cached: Boolean) = HotSnapshot(
        ok = true,
        platform = platform,
        name = name,
        src = src,
        fetchedAt = fetchedAt,
        cached = cached,
        items = items,
        platforms = platforms,
    )

    private fun cachedFallbackOrFail(
        source: HotSource,
        platforms: List<FeedProtocol.HotPlatform>,
        cached: CachedHot?,
        reason: String,
        msg: String,
    ): HotSnapshot {
        if (cached != null) return cached.toSnapshot(platforms, cached = true).copy(reason = reason, msg = msg)
        return HotSnapshot(
            ok = false,
            platform = source.def.id,
            name = source.def.name,
            platforms = platforms,
            reason = reason,
            msg = FeedProtocol.truncateText(msg, FeedProtocol.MAX_MSG_CHARS),
        )
    }

    private fun cacheKey(pid: String): String = "hot:$pid"

    private sealed class FetchOutcome {
        data class Ok(val items: List<HotEntry>) : FetchOutcome()
        data class Blocked(val msg: String) : FetchOutcome()
        data class RateLimited(val retryAfterMs: Long?, val msg: String) : FetchOutcome()
        data class NormalError(val reason: String, val msg: String) : FetchOutcome()
    }

    companion object {
        const val CACHE_TTL_MS = 5L * 60L * 1000L
        const val MANUAL_COOLDOWN_MS = 60_000L
        const val PAUSE_MS = 30L * 60L * 1000L
        const val FAIL_PAUSE_THRESHOLD = 3
        const val REQUEST_TIMEOUT_MS = 6_000L
    }
}
