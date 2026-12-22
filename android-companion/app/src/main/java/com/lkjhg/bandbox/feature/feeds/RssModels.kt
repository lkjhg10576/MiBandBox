package com.lkjhg.bandbox.feature.feeds

/** 订阅源目录条目（预置默认 / 精选可选 / 摘要源 / 英文可选）。 */
data class RssCatalogEntry(
    val id: String,
    val title: String,
    val url: String,
    val groupName: String,
    val defaultEnabled: Boolean = false,
    val summaryOnly: Boolean = false,
    val english: Boolean = false,
    val note: String = "",
)

/** 已保存的订阅源记录。 */
data class RssFeed(
    val id: String,
    val url: String,
    val title: String,
    val groupName: String = "",
    val enabled: Boolean = true,
    val etag: String = "",
    val lastModified: String = "",
    val summaryOnly: Boolean = false,
    val lastFetchedAt: Long = 0L,
    val lastManualAt: Long = 0L,
    val lastError: String = "",
    val failCount: Int = 0,
    val pausedUntil: Long = 0L,
    val sortOrder: Int = 0,
)

/** 已入库的文章记录（手机端正文上限 50000 Unicode 码点）。 */
data class RssArticle(
    val aid: String,
    val fid: String,
    val extKey: String,
    val title: String,
    val link: String = "",
    val body: String,
    val contentHash: String,
    val rev: Int = 1,
    val pubAtMillis: Long? = null,
    val firstSeenAtMillis: Long,
    val timeUnknown: Boolean = false,
    val truncatedPhone: Boolean = false,
    val summaryOnly: Boolean = false,
    val readState: String = STATE_UNREAD,
    val readOffset: Int = 0,
    val lastReadAtMillis: Long = 0L,
) {
    companion object {
        const val STATE_UNREAD = "unread"
        const val STATE_EXCERPT = "excerpt"
        const val STATE_READ = "read"
    }
}

/** XML 解析出的单篇原始文章。 */
data class ParsedRssEntry(
    val extKey: String,
    val aid: String,
    val title: String,
    val link: String,
    val body: String,
    val contentHash: String,
    val pubAtMillis: Long?,
    val timeUnknown: Boolean,
    val truncatedPhone: Boolean,
    val hasFullContent: Boolean,
)

/** XML 解析结果。 */
data class ParsedRssFeed(
    val feedTitle: String,
    val entries: List<ParsedRssEntry>,
    val charset: String,
    val summaryOnlyHint: Boolean,
)

/** OPML 导入结果汇总。 */
data class OpmlImportResult(
    val imported: Int,
    val skippedDuplicates: Int,
    val rejected: List<String>,
    val feeds: List<RssFeed>,
)

/** 单源刷新结果。 */
data class RssRefreshResult(
    val fid: String,
    val ok: Boolean,
    val notModified: Boolean = false,
    val added: Int = 0,
    val updated: Int = 0,
    val error: String = "",
)

/** 手环/手机共用的订阅目录快照。 */
data class RssFeedsSnapshot(
    val ok: Boolean,
    val fetchedAt: String,
    val cached: Boolean,
    val totalUnread: Int,
    val feeds: List<FeedProtocol.RssFeedSummary>,
    val firstItems: List<FeedProtocol.RssArticleSummary>,
    val reason: String? = null,
    val msg: String? = null,
)

/** 分页文章目录结果。 */
data class RssListSnapshot(
    val ok: Boolean,
    val filter: String,
    val fid: String,
    val page: Int,
    val pageCount: Int,
    val total: Int,
    val fetchedAt: String,
    val cached: Boolean,
    val items: List<FeedProtocol.RssArticleSummary>,
    val reason: String? = null,
    val msg: String? = null,
)
