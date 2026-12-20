package com.lkjhg.bandbox.feature.feeds

/**
 * RSS 精选订阅源目录（PLAN.md §2.2）。
 *
 * 默认仅启用 4 个中文源；其余为可选精选 / 摘要源 / 英文源。
 * 不内置任何公共 RSSHub 实例，仅接受用户自行配置的公网 HTTPS 实例。
 */
object RssCatalog {

    val ENTRIES: List<RssCatalogEntry> = listOf(
        // 默认订阅（4 个中文源）
        RssCatalogEntry(
            id = "ithome",
            title = "IT之家",
            url = "https://www.ithome.com/rss/",
            groupName = "科技资讯",
            defaultEnabled = true,
        ),
        RssCatalogEntry(
            id = "appinn",
            title = "小众软件",
            url = "https://www.appinn.com/feed/",
            groupName = "效率工具",
            defaultEnabled = true,
        ),
        RssCatalogEntry(
            id = "ifanr",
            title = "爱范儿",
            url = "https://www.ifanr.com/feed",
            groupName = "科技资讯",
            defaultEnabled = true,
        ),
        RssCatalogEntry(
            id = "ruanyifeng",
            title = "阮一峰的网络日志",
            url = "https://www.ruanyifeng.com/blog/atom.xml",
            groupName = "技术博客",
            defaultEnabled = true,
        ),
        // 精选可选
        RssCatalogEntry(
            id = "meituan_tech",
            title = "美团技术团队",
            url = "https://tech.meituan.com/rss.xml",
            groupName = "技术博客",
            note = "缺省发布时间时按首次发现时间排序",
        ),
        RssCatalogEntry(
            id = "sspai",
            title = "少数派",
            url = "https://sspai.com/feed",
            groupName = "效率工具",
            summaryOnly = true,
            note = "仅摘要",
        ),
        RssCatalogEntry(
            id = "solidot",
            title = "Solidot",
            url = "https://www.solidot.org/index.rss",
            groupName = "科技资讯",
        ),
        RssCatalogEntry(
            id = "oschina",
            title = "开源中国",
            url = "https://www.oschina.net/news/rss",
            groupName = "技术资讯",
        ),
        RssCatalogEntry(
            id = "v2ex_tech",
            title = "V2EX 技术",
            url = "https://www.v2ex.com/feed/tab/tech.xml",
            groupName = "技术社区",
        ),
        RssCatalogEntry(
            id = "cnbeta",
            title = "cnBeta",
            url = "https://rss.cnbeta.com.tw/",
            groupName = "科技资讯",
            summaryOnly = true,
            note = "仅摘要",
        ),
        // 英文可选
        RssCatalogEntry(
            id = "arstechnica",
            title = "Ars Technica",
            url = "https://feeds.arstechnica.com/arstechnica/index",
            groupName = "英文科技",
            english = true,
        ),
        RssCatalogEntry(
            id = "kotlin_blog",
            title = "Kotlin Blog",
            url = "https://blog.jetbrains.com/kotlin/feed/",
            groupName = "英文技术",
            english = true,
        ),
        RssCatalogEntry(
            id = "mozilla_blog",
            title = "Mozilla Blog",
            url = "https://blog.mozilla.org/en/feed/",
            groupName = "英文科技",
            english = true,
        ),
    )

    val DEFAULT_FEEDS: List<RssCatalogEntry> get() = ENTRIES.filter { it.defaultEnabled }

    fun byId(id: String): RssCatalogEntry? = ENTRIES.firstOrNull { it.id == id }

    fun byUrl(url: String): RssCatalogEntry? {
        val norm = RssTextCleaner.canonicalizeUrl(url)
        return ENTRIES.firstOrNull { RssTextCleaner.canonicalizeUrl(it.url) == norm }
    }
}
