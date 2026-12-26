package com.lkjhg.bandbox.feature.feeds

import com.lkjhg.bandbox.core.net.HttpFetcher
import com.lkjhg.bandbox.core.net.NetworkProbe
import com.lkjhg.bandbox.core.net.UrlSafety
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeout
import org.xml.sax.SAXParseException

/**
 * RSS 仓库：订阅管理、条件抓取（ETag / Last-Modified / 304）、并发上限 3、
 * 本地去重与修订号维护、OPML 导入导出、手环目录/正文分页/进度回执构造。
 */
class RssRepository(
    private val http: HttpFetcher,
    private val store: RssStore,
    private val settings: FeedSettings,
    private val network: NetworkProbe = NetworkProbe.ALWAYS,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val requirePublicHttps: Boolean = true,
) {

    private val fetchSemaphore = Semaphore(MAX_CONCURRENCY)

    init {
        ensureDefaultFeeds()
    }

    /**
     * 首次安装无订阅时写入精选 4 个默认中文源；
     * 一旦完成过初始化（或升级前已存在订阅），用户主动清空后重启不再自动恢复。
     */
    fun ensureDefaultFeeds() {
        val existing = store.listFeeds()
        if (existing.isNotEmpty()) {
            if (!settings.rssDefaultsInitialized()) {
                settings.markRssDefaultsInitialized()
            }
            return
        }
        if (settings.rssDefaultsInitialized()) return
        RssCatalog.DEFAULT_FEEDS.forEachIndexed { idx, entry ->
            store.upsertFeed(
                RssFeed(
                    id = entry.id,
                    url = entry.url,
                    title = entry.title,
                    groupName = entry.groupName,
                    enabled = true,
                    summaryOnly = entry.summaryOnly,
                    sortOrder = idx,
                ),
            )
        }
        settings.markRssDefaultsInitialized()
    }

    /** 一次性读取各订阅源本地未读数（供 UI 在 IO 线程批量查询，不触发网络）。 */
    fun unreadCountsByFeed(feeds: List<RssFeed> = store.listFeeds()): Map<String, Int> {
        val out = HashMap<String, Int>(feeds.size)
        for (feed in feeds) {
            out[feed.id] = store.countUnread(feed.id)
        }
        return out
    }

    /** 仅从本地数据库统计全部已启用订阅的未读总数（不发起网络请求）。 */
    fun countTotalUnread(): Int = store.countUnread(null)

    fun listFeeds(): List<RssFeed> = store.listFeeds()

    fun listArticles(filter: String, fid: String = "", limit: Int = 60, offset: Int = 0): List<RssArticle> =
        store.listArticles(filter, fid, limit, offset)

    fun getArticle(aid: String): RssArticle? = store.getArticle(aid)

    fun rssHubBaseUrl(): String = settings.rssHubBaseUrl()

    fun saveRssHubBaseUrl(rawUrl: String): String? {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) {
            settings.saveRssHubBaseUrl("")
            return null
        }
        val norm = UrlSafety.normalizeBaseUrl(trimmed)
            ?: return "仅支持公网 HTTPS 地址（禁止内网/localhost/凭据）"
        settings.saveRssHubBaseUrl(norm)
        return null
    }

    fun addCustomFeed(rawUrl: String, title: String = "", groupName: String = ""): Pair<RssFeed?, String?> {
        val url = rawUrl.trim()
        if (!UrlSafety.isAllowedSyntax(url)) {
            return null to "仅支持公网 HTTPS 订阅地址"
        }
        val canon = RssTextCleaner.canonicalizeUrl(url)
        val existing = store.listFeeds().firstOrNull { RssTextCleaner.canonicalizeUrl(it.url) == canon }
        if (existing != null) {
            return existing to "该订阅源已存在"
        }
        val catalog = RssCatalog.byUrl(url)
        val feed = RssFeed(
            id = catalog?.id ?: RssTextCleaner.feedIdForUrl(url),
            url = url,
            title = title.trim().ifEmpty { catalog?.title ?: url.substringAfter("://").substringBefore('/') },
            groupName = groupName.trim().ifEmpty { catalog?.groupName.orEmpty() },
            enabled = true,
            summaryOnly = catalog?.summaryOnly ?: false,
            sortOrder = store.listFeeds().size,
        )
        store.upsertFeed(feed)
        return feed to null
    }

    fun addCatalogFeed(entry: RssCatalogEntry): Pair<RssFeed?, String?> =
        addCustomFeed(entry.url, entry.title, entry.groupName)

    fun setFeedEnabled(fid: String, enabled: Boolean) {
        val f = store.getFeed(fid) ?: return
        store.upsertFeed(f.copy(enabled = enabled, pausedUntil = if (enabled) 0L else f.pausedUntil))
    }

    fun removeFeed(fid: String) {
        store.deleteFeed(fid)
    }

    fun markRead(aid: String, read: Boolean): RssArticle? {
        val art = store.getArticle(aid) ?: return null
        val target = if (read) RssArticle.STATE_READ else RssArticle.STATE_UNREAD
        val offset = if (read) art.readOffset else 0
        return store.updateReadState(aid, target, offset, clock(), allowDowngrade = true)
    }

    fun applyWatchRead(aid: String, rev: Int, offset: Int, status: String): RssArticle? {
        val art = store.getArticle(aid) ?: return null
        // 即使修订号变化仍保留阅读状态；offset 只在同修订号或更高修订号时更新（不降级）
        val safeOffset = if (rev >= art.rev) offset else art.readOffset
        return store.updateReadState(aid, status, safeOffset, clock(), allowDowngrade = false)
    }

    fun importOpml(xml: String): OpmlImportResult {
        val res = OpmlCodec.importOpml(xml, store.listFeeds())
        for (feed in res.feeds) store.upsertFeed(feed)
        return res
    }

    fun exportOpml(): String = OpmlCodec.exportOpml(store.listFeeds())

    /** 立即从本地库构建订阅目录与首屏摘要（不阻塞等待网络抓取）。 */
    fun feedsSnapshot(includeFirstItems: Boolean = true): RssFeedsSnapshot {
        val feeds = store.listFeeds().filter { it.enabled }
        val summaries = feeds.map { f ->
            val latest = store.listArticles("feed", f.id, limit = 1, offset = 0).firstOrNull()
            val lastAt = latest?.let { FeedTime.formatShortTime(it.pubAtMillis ?: it.firstSeenAtMillis, FeedTime.BEIJING) }.orEmpty()
            FeedProtocol.RssFeedSummary(
                id = f.id,
                name = FeedProtocol.truncateCodePoints(f.title, FeedProtocol.MAX_RSS_FEED_NAME_CHARS),
                unread = store.countUnread(f.id),
                summaryOnly = f.summaryOnly,
                lastAt = lastAt,
            )
        }
        val firstItems = if (includeFirstItems) {
            store.listArticles("unread", limit = FeedProtocol.RSS_BATCH_SIZE, offset = 0).map { toSummary(it) }
        } else {
            emptyList()
        }
        val fetchedAt = FeedTime.formatShortTime(clock(), FeedTime.BEIJING)
        return RssFeedsSnapshot(
            ok = true,
            fetchedAt = fetchedAt,
            cached = feeds.any { it.lastFetchedAt == 0L || clock() - it.lastFetchedAt > NORMAL_TTL_MS },
            totalUnread = store.countUnread(null),
            feeds = summaries,
            firstItems = firstItems,
        )
    }

    fun listSnapshot(filter: String, fid: String, page: Int, pageSize: Int): RssListSnapshot {
        val safeFilter = FeedProtocol.normalizeRssFilter(filter) ?: "unread"
        val safeSize = pageSize.coerceIn(1, FeedProtocol.MAX_RSS_LIST_ITEMS)
        val total = store.countArticles(safeFilter, fid)
        val pageCount = ((total + safeSize - 1) / safeSize).coerceAtLeast(1)
        val safePage = page.coerceIn(1, pageCount)
        val offset = (safePage - 1) * safeSize
        val items = store.listArticles(safeFilter, fid, limit = safeSize, offset = offset).map { toSummary(it) }
        return RssListSnapshot(
            ok = true,
            filter = safeFilter,
            fid = if (safeFilter == "feed") fid else "",
            page = safePage,
            pageCount = pageCount,
            total = total,
            fetchedAt = FeedTime.formatShortTime(clock(), FeedTime.BEIJING),
            cached = false,
            items = items,
        )
    }

    /** 构造手环正文批量响应（优先 dict-v1，不支持时自动回退 raw）。 */
    fun buildBodyRes(req: FeedProtocol.RssBodyReqCheck): String? {
        val id = req.id ?: return null
        val article = store.getArticle(req.aid)
            ?: return FeedProtocol.rssBodyResMessage(
                id = id, aid = req.aid, ok = false, reason = FeedProtocol.REASONS.NOT_FOUND, msg = "文章不存在或已清理",
            )
        val paginated = RssDictCodec.paginate(
            body = article.body,
            clientDictVersion = req.dictVersion,
            pageBytes = req.pageBytes,
        )
        if (paginated.pages.isEmpty()) {
            return FeedProtocol.rssBodyResMessage(
                id = id, aid = article.aid, ok = false, reason = FeedProtocol.REASONS.NOT_FOUND, msg = "该文章暂无正文",
            )
        }
        val startIdx = (req.page - 1).coerceIn(0, paginated.pages.size - 1)
        val endIdx = (startIdx + req.count).coerceAtMost(paginated.pages.size)
        val batch = paginated.pages.subList(startIdx, endIdx)
        val feed = store.getFeed(article.fid)
        val pubAt = article.pubAtMillis?.let { FeedTime.formatShortTime(it, FeedTime.BEIJING) }.orEmpty()
        return FeedProtocol.rssBodyResMessage(
            id = id,
            aid = article.aid,
            title = article.title,
            src = feed?.title ?: article.fid,
            pubAt = pubAt,
            rev = article.rev,
            pageCount = paginated.pages.size,
            totalChars = paginated.watchChars,
            truncated = paginated.truncated || article.truncatedPhone,
            dictVersion = paginated.dictVersion,
            read = article.readState,
            resumeOffset = article.readOffset,
            pages = batch,
            ok = true,
        )
    }

    /** 是否存在需要刷新的启用源。 */
    fun hasStaleFeeds(force: Boolean = false): Boolean {
        val now = clock()
        return store.listFeeds().any { f ->
            f.enabled && now >= f.pausedUntil && if (force) {
                f.lastManualAt == 0L || now - f.lastManualAt >= MANUAL_COOLDOWN_MS
            } else {
                f.lastFetchedAt == 0L || now - f.lastFetchedAt >= NORMAL_TTL_MS
            }
        }
    }

    /** 并发刷新所有到期订阅源（最多同时 3 个源）。 */
    suspend fun refreshAll(force: Boolean = false): List<RssRefreshResult> {
        if (!network.isOnline()) return emptyList()
        val targets = store.listFeeds().filter { it.enabled }
        val results = coroutineScope {
            targets.map { f ->
                async {
                    fetchSemaphore.withPermit {
                        refreshFeedInternal(f.id, force = force)
                    }
                }
            }.awaitAll()
        }
        store.prune(clock())
        return results
    }

    /** 刷新单个订阅源（遵守 15m TTL / 10m 手动冷却 / 条件请求 / 故障隔离）。 */
    suspend fun refreshFeed(fid: String, force: Boolean = false): RssRefreshResult {
        if (!network.isOnline()) return RssRefreshResult(fid, false, error = "手机当前无网络")
        val res = fetchSemaphore.withPermit { refreshFeedInternal(fid, force = force) }
        store.prune(clock())
        return res
    }

    private suspend fun refreshFeedInternal(fid: String, force: Boolean): RssRefreshResult {
        val feed = store.getFeed(fid) ?: return RssRefreshResult(fid, false, error = "订阅源不存在")
        val now = clock()
        if (now < feed.pausedUntil) {
            return RssRefreshResult(fid, false, error = feed.lastError.ifEmpty { "暂停中" })
        }
        if (!force && feed.lastFetchedAt > 0L && now - feed.lastFetchedAt < NORMAL_TTL_MS) {
            return RssRefreshResult(fid, ok = true, notModified = true)
        }
        if (force && feed.lastManualAt > 0L && now - feed.lastManualAt < MANUAL_COOLDOWN_MS) {
            return RssRefreshResult(fid, ok = true, notModified = true, error = "刷新过于频繁（10分钟冷却）")
        }

        val headers = LinkedHashMap<String, String>()
        headers["Accept"] = RSS_ACCEPT_HEADER
        if (feed.etag.isNotBlank()) headers["If-None-Match"] = feed.etag
        if (feed.lastModified.isNotBlank()) headers["If-Modified-Since"] = feed.lastModified

        val resp = try {
            withTimeout(PER_FEED_TIMEOUT_MS) {
                http.getRaw(feed.url, headers = headers, requirePublicHttps = requirePublicHttps)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: SecurityException) {
            return recordFailure(feed, now, "仅支持公网 HTTPS 地址", block = true)
        } catch (e: Exception) {
            return recordFailure(feed, now, e.message ?: "请求失败", block = false)
        }

        if (resp.status == 304) {
            store.upsertFeed(
                feed.copy(
                    lastFetchedAt = now,
                    lastManualAt = if (force) now else feed.lastManualAt,
                    lastError = "",
                    failCount = 0,
                    pausedUntil = 0L,
                ),
            )
            return RssRefreshResult(fid, ok = true, notModified = true)
        }

        if (resp.status == 403 || resp.status == 401) {
            return recordFailure(feed, now, "源站拒绝访问（HTTP ${resp.status}）", block = true)
        }
        if (resp.status == 429) {
            val wait = RetryAfterParser.parseMillis(resp.header("retry-after"), now) ?: PAUSE_MS
            store.upsertFeed(feed.copy(lastError = "请求受限（429）", pausedUntil = now + wait, lastManualAt = if (force) now else feed.lastManualAt))
            return RssRefreshResult(fid, ok = false, error = "请求受限（429）")
        }
        if (resp.status == 204) {
            return recordFailure(feed, now, "源站返回空内容（HTTP 204）", block = false)
        }
        if (!resp.isSuccess) {
            return recordFailure(feed, now, "HTTP ${resp.status}", block = false)
        }

        val parsed = try {
            RssXmlParser.parse(resp.rawBytes, feed.id, resp.header("content-type"))
        } catch (e: FeedParseException) {
            return recordFailure(feed, now, e.message ?: "订阅源解析失败", block = false)
        } catch (e: SecurityException) {
            return recordFailure(feed, now, "XML 安全校验未通过", block = true)
        } catch (e: SAXParseException) {
            val msg = if (e.lineNumber > 0) "XML 解析失败（第 ${e.lineNumber} 行）" else "XML 格式解析失败"
            return recordFailure(feed, now, msg, block = false)
        } catch (e: Exception) {
            val detail = e.message?.trim()?.take(48)?.ifBlank { null } ?: e.javaClass.simpleName
            return recordFailure(feed, now, "解析异常：$detail", block = false)
        }

        val isSummaryOnly = feed.summaryOnly || parsed.summaryOnlyHint
        var added = 0
        var updated = 0
        for (entry in parsed.entries.take(RssStore.MAX_PER_FEED)) {
            val (isNew, isChanged) = store.upsertParsedArticle(feed.id, entry, isSummaryOnly, now)
            if (isNew) added++ else if (isChanged) updated++
        }
        val hostPlaceholder = feed.url.substringAfter("://").substringBefore('/')
        val resolvedTitle = when {
            feed.title.isBlank() -> parsed.feedTitle.ifBlank { hostPlaceholder.ifBlank { feed.id } }
            feed.title == hostPlaceholder && parsed.feedTitle.isNotBlank() -> parsed.feedTitle
            else -> feed.title
        }
        store.upsertFeed(
            feed.copy(
                title = resolvedTitle,
                etag = resp.header("etag") ?: feed.etag,
                lastModified = resp.header("last-modified") ?: feed.lastModified,
                summaryOnly = isSummaryOnly,
                lastFetchedAt = now,
                lastManualAt = if (force) now else feed.lastManualAt,
                lastError = "",
                failCount = 0,
                pausedUntil = 0L,
            ),
        )
        return RssRefreshResult(fid, ok = true, added = added, updated = updated)
    }

    private fun recordFailure(feed: RssFeed, now: Long, error: String, block: Boolean): RssRefreshResult {
        val nextCount = feed.failCount + 1
        val pausedUntil = when {
            block -> Long.MAX_VALUE / 2
            nextCount >= FAIL_PAUSE_THRESHOLD -> now + PAUSE_MS
            else -> feed.pausedUntil
        }
        store.upsertFeed(
            feed.copy(
                failCount = nextCount,
                lastError = error.take(64),
                pausedUntil = pausedUntil,
            ),
        )
        return RssRefreshResult(feed.id, ok = false, error = error)
    }

    private fun toSummary(a: RssArticle): FeedProtocol.RssArticleSummary {
        val feed = store.getFeed(a.fid)
        val pubAt = a.pubAtMillis?.let { FeedTime.formatShortTime(it, FeedTime.BEIJING) }.orEmpty()
        return FeedProtocol.RssArticleSummary(
            aid = a.aid,
            fid = a.fid,
            src = FeedProtocol.truncateCodePoints(feed?.title ?: a.fid, FeedProtocol.MAX_RSS_FEED_NAME_CHARS),
            title = FeedProtocol.truncateCodePoints(a.title, FeedProtocol.MAX_RSS_TITLE_CHARS),
            pubAt = pubAt,
            timeUnknown = a.timeUnknown,
            read = a.readState,
            truncated = a.truncatedPhone || FeedProtocol.codePointLength(a.body) > FeedProtocol.RSS_WATCH_MAX_CHARS,
            rev = a.rev,
        )
    }

    companion object {
        const val NORMAL_TTL_MS = 15L * 60L * 1000L
        const val MANUAL_COOLDOWN_MS = 10L * 60L * 1000L
        const val PAUSE_MS = 30L * 60L * 1000L
        const val FAIL_PAUSE_THRESHOLD = 3
        const val MAX_CONCURRENCY = 3
        const val PER_FEED_TIMEOUT_MS = 10_000L
        private const val RSS_ACCEPT_HEADER =
            "application/rss+xml, application/atom+xml, application/xml, text/xml;q=0.9, */*;q=0.8"
    }
}

/** `Retry-After` 解析（支持秒数或 RFC 1123 日期）。 */
internal object RetryAfterParser {
    fun parseMillis(raw: String?, nowMillis: Long): Long? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null
        text.toLongOrNull()?.let { seconds ->
            return if (seconds > 0L) seconds * 1000L else null
        }
        val ts = RssDateParser.parse(text) ?: return null
        val diff = ts - nowMillis
        return if (diff > 0L) diff else null
    }
}
