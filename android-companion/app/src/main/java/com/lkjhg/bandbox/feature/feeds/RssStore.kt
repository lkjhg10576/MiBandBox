package com.lkjhg.bandbox.feature.feeds

/**
 * RSS 持久化抽象（Android 用 [SqliteRssStore]，JVM 单测用 [InMemoryRssStore]）。
 */
interface RssStore {
    fun listFeeds(): List<RssFeed>
    fun getFeed(fid: String): RssFeed?
    fun upsertFeed(feed: RssFeed)
    fun deleteFeed(fid: String)
    fun listArticles(filter: String, fid: String = "", limit: Int = Int.MAX_VALUE, offset: Int = 0): List<RssArticle>
    fun countArticles(filter: String, fid: String = ""): Int
    fun countUnread(fid: String? = null): Int
    fun getArticle(aid: String): RssArticle?
    /** 保存单篇抓取结果：保留已读状态与阅读偏移，正文变化时递增修订号 rev。返回 (是否新增, 是否内容变更)。 */
    fun upsertParsedArticle(fid: String, entry: ParsedRssEntry, summaryOnly: Boolean, nowMillis: Long): Pair<Boolean, Boolean>
    /** 更新阅读状态与偏移（read 不被 excerpt/progress 降级；excerpt 不被 progress 降级）。返回更新后文章。 */
    fun updateReadState(aid: String, status: String, offset: Int, nowMillis: Long, allowDowngrade: Boolean = false): RssArticle?
    /** 每源保留最近 [keepPerFeed] 篇，并清理超过 [maxAgeMillis] 的旧缓存。 */
    fun prune(nowMillis: Long, keepPerFeed: Int = MAX_PER_FEED, maxAgeMillis: Long = MAX_CACHE_AGE_MS)

    companion object {
        const val MAX_PER_FEED = 30
        const val MAX_CACHE_AGE_MS = 14L * 24L * 60L * 60L * 1000L

        /** 统一状态合并规则（read > excerpt > unread）。 */
        fun mergeReadState(current: String, action: String, allowDowngrade: Boolean): String {
            if (allowDowngrade) {
                return when (action) {
                    RssArticle.STATE_READ -> RssArticle.STATE_READ
                    RssArticle.STATE_EXCERPT -> RssArticle.STATE_EXCERPT
                    else -> RssArticle.STATE_UNREAD
                }
            }
            val curRank = stateRank(current)
            val next = when (action) {
                RssArticle.STATE_READ -> RssArticle.STATE_READ
                RssArticle.STATE_EXCERPT -> RssArticle.STATE_EXCERPT
                "progress" -> return current
                else -> return current
            }
            return if (stateRank(next) >= curRank) next else current
        }

        private fun stateRank(state: String): Int = when (state) {
            RssArticle.STATE_READ -> 2
            RssArticle.STATE_EXCERPT -> 1
            else -> 0
        }
    }
}

/** 内存实现（供纯 JVM 单测）。 */
class InMemoryRssStore : RssStore {

    private val feeds = LinkedHashMap<String, RssFeed>()
    private val articles = LinkedHashMap<String, RssArticle>()

    @Synchronized
    override fun listFeeds(): List<RssFeed> =
        feeds.values.sortedWith(compareBy<RssFeed> { it.sortOrder }.thenBy { it.title })

    @Synchronized
    override fun getFeed(fid: String): RssFeed? = feeds[fid]

    @Synchronized
    override fun upsertFeed(feed: RssFeed) {
        feeds[feed.id] = feed
    }

    @Synchronized
    override fun deleteFeed(fid: String) {
        feeds.remove(fid)
        articles.entries.removeAll { it.value.fid == fid }
    }

    @Synchronized
    override fun listArticles(filter: String, fid: String, limit: Int, offset: Int): List<RssArticle> {
        val sorted = filtered(filter, fid)
        if (offset >= sorted.size) return emptyList()
        val end = if (limit == Int.MAX_VALUE) sorted.size else (offset + limit).coerceAtMost(sorted.size)
        return sorted.subList(offset, end)
    }

    @Synchronized
    override fun countArticles(filter: String, fid: String): Int = filtered(filter, fid).size

    @Synchronized
    override fun countUnread(fid: String?): Int {
        val enabledFids = feeds.values.filter { it.enabled }.map { it.id }.toSet()
        return articles.values.count { a ->
            a.readState != RssArticle.STATE_READ &&
                if (fid != null) a.fid == fid else enabledFids.contains(a.fid)
        }
    }

    @Synchronized
    override fun getArticle(aid: String): RssArticle? = articles[aid]

    @Synchronized
    override fun upsertParsedArticle(
        fid: String,
        entry: ParsedRssEntry,
        summaryOnly: Boolean,
        nowMillis: Long,
    ): Pair<Boolean, Boolean> {
        val existing = articles[entry.aid]
        if (existing == null) {
            articles[entry.aid] = RssArticle(
                aid = entry.aid,
                fid = fid,
                extKey = entry.extKey,
                title = entry.title,
                link = entry.link,
                body = entry.body,
                contentHash = entry.contentHash,
                rev = 1,
                pubAtMillis = entry.pubAtMillis,
                firstSeenAtMillis = nowMillis,
                timeUnknown = entry.timeUnknown,
                truncatedPhone = entry.truncatedPhone,
                summaryOnly = summaryOnly || !entry.hasFullContent,
            )
            return true to false
        }
        if (existing.contentHash == entry.contentHash) {
            if (existing.pubAtMillis == null && entry.pubAtMillis != null) {
                articles[entry.aid] = existing.copy(pubAtMillis = entry.pubAtMillis, timeUnknown = false)
            }
            return false to false
        }
        articles[entry.aid] = existing.copy(
            title = entry.title,
            link = entry.link.ifEmpty { existing.link },
            body = entry.body,
            contentHash = entry.contentHash,
            rev = existing.rev + 1,
            pubAtMillis = entry.pubAtMillis ?: existing.pubAtMillis,
            timeUnknown = (entry.pubAtMillis ?: existing.pubAtMillis) == null,
            truncatedPhone = entry.truncatedPhone,
            summaryOnly = summaryOnly || !entry.hasFullContent,
        )
        return false to true
    }

    @Synchronized
    override fun updateReadState(
        aid: String,
        status: String,
        offset: Int,
        nowMillis: Long,
        allowDowngrade: Boolean,
    ): RssArticle? {
        val existing = articles[aid] ?: return null
        val nextState = RssStore.mergeReadState(existing.readState, status, allowDowngrade)
        val safeOffset = offset.coerceAtLeast(0)
        val updated = existing.copy(
            readState = nextState,
            readOffset = if (allowDowngrade && status == RssArticle.STATE_UNREAD) safeOffset else maxOf(existing.readOffset, safeOffset),
            lastReadAtMillis = nowMillis,
        )
        articles[aid] = updated
        return updated
    }

    @Synchronized
    override fun prune(nowMillis: Long, keepPerFeed: Int, maxAgeMillis: Long) {
        val cutoff = nowMillis - maxAgeMillis
        articles.entries.removeAll { (_, a) ->
            val ts = a.pubAtMillis ?: a.firstSeenAtMillis
            ts < cutoff && a.lastReadAtMillis < cutoff
        }
        val byFeed = articles.values.groupBy { it.fid }
        for ((_, list) in byFeed) {
            if (list.size <= keepPerFeed) continue
            val drop = list.sortedByDescending { it.pubAtMillis ?: it.firstSeenAtMillis }.drop(keepPerFeed)
            for (d in drop) articles.remove(d.aid)
        }
    }

    private fun filtered(filter: String, fid: String): List<RssArticle> {
        val enabledFids = feeds.values.filter { it.enabled }.map { it.id }.toSet()
        return when (filter) {
            "feed" -> articles.values.filter { it.fid == fid }
                .sortedByDescending { it.pubAtMillis ?: it.firstSeenAtMillis }
            "recent" -> articles.values.filter { it.lastReadAtMillis > 0L || it.readOffset > 0 }
                .sortedByDescending { it.lastReadAtMillis }
            else -> articles.values.filter {
                enabledFids.contains(it.fid) && it.readState != RssArticle.STATE_READ
            }.sortedByDescending { it.pubAtMillis ?: it.firstSeenAtMillis }
        }
    }
}
