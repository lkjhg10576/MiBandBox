package com.lkjhg.bandbox.feature.feeds

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.net.URLEncoder
import java.util.Locale

/**
 * 热搜平台定义（PLAN.md §2.1）。
 * 微博、抖音暂不接入直连；V2EX 与 HN 热门默认开启，其余可选默认关闭。
 */
data class HotPlatformDef(
    val id: String,
    val name: String,
    val url: String,
    val dailyHotSlug: String,
    val defaultEnabled: Boolean = false,
    val minManualIntervalMs: Long = HotRepository.MANUAL_COOLDOWN_MS,
    val note: String = "",
)

/** 单条热搜（仅手机端保留 url，下发手环时剥离 url/头像/用户 ID）。 */
data class HotEntry(
    val rank: Int,
    val title: String,
    val heat: String = "",
    val tag: String = "",
    val url: String = "",
)

/** 热搜平台快照。 */
data class HotSnapshot(
    val ok: Boolean,
    val platform: String,
    val name: String,
    val src: String = "",
    val fetchedAt: String = "",
    val cached: Boolean = false,
    val items: List<HotEntry> = emptyList(),
    val platforms: List<FeedProtocol.HotPlatform> = emptyList(),
    val reason: String? = null,
    val msg: String? = null,
) {
    fun wireItems(): List<FeedProtocol.HotItem> = items.take(FeedProtocol.MAX_HOT_ITEMS).map {
        FeedProtocol.HotItem(
            rank = it.rank,
            title = FeedProtocol.truncateHotTitle(it.title),
            heat = FeedProtocol.truncateCodePoints(it.heat, FeedProtocol.MAX_HOT_HEAT_CHARS),
            tag = FeedProtocol.truncateCodePoints(it.tag, FeedProtocol.MAX_HOT_TAG_CHARS),
        )
    }
}

/** 单平台运行状态（UI 展示与熔断/停用诊断）。 */
data class HotPlatformStatus(
    val id: String,
    val name: String,
    val enabled: Boolean,
    val lastSuccessAt: Long = 0L,
    val lastError: String = "",
    val failCount: Int = 0,
    val pausedUntil: Long = 0L,
    val blocked: Boolean = false,
    val note: String = "",
    val minManualIntervalMs: Long = HotRepository.MANUAL_COOLDOWN_MS,
)

/** 每个平台独立实现的适配器；任一接口改版不影响其他平台。 */
interface HotSource {
    val def: HotPlatformDef
    fun parse(body: String): List<HotEntry>
}

object HotSources {

    val ALL: List<HotSource> = listOf(
        V2exHotSource,
        HackerNewsHotSource,
        BaiduHotSource,
        ZhihuHotSource,
        ToutiaoHotSource,
        JuejinHotSource,
        BiliHotwordSource,
        BiliPopularSource,
        NeteaseHotSource,
    )

    val DEFAULT_ORDER: List<String> = ALL.map { it.def.id }
    val DEFAULT_ENABLED: List<String> = ALL.filter { it.def.defaultEnabled }.map { it.def.id }

    private val BY_ID: Map<String, HotSource> = ALL.associateBy { it.def.id }

    fun byId(id: String?): HotSource? = BY_ID[id?.trim()?.lowercase(Locale.US)]

    /** 统一检测响应正文是否包含验证码/风控/明确访问限制。 */
    fun looksLikeBlockOrCaptcha(status: Int, body: String): Boolean {
        if (status == 401 || status == 403 || status == 451) return true
        val lower = body.take(2000).lowercase(Locale.US)
        if (lower.startsWith("<!doctype html") || lower.startsWith("<html")) {
            return lower.contains("captcha") || lower.contains("verify") ||
                lower.contains("验证码") || lower.contains("访问受限") || lower.contains("安全验证") ||
                lower.contains("cloudflare") || lower.contains("turnstile")
        }
        return lower.contains("验证码") || lower.contains("访问频率过快请完成验证")
    }

    /** 解析自建 DailyHotApi 返回体（仅在允许使用且直连发生网络/格式故障时尝试）。 */
    fun parseDailyHotApi(body: String): List<HotEntry> {
        val obj = parseObj(body) ?: return emptyList()
        val data = obj.get("data")?.takeIf { it.isJsonArray }?.asJsonArray ?: return emptyList()
        val out = ArrayList<HotEntry>()
        for (el in data) {
            if (out.size >= FeedProtocol.MAX_HOT_ITEMS) break
            if (!el.isJsonObject) continue
            val item = el.asJsonObject
            val title = item.str("title").trim()
            if (title.isEmpty()) continue
            val heat = formatHeat(item.rawStr("hot"))
            val url = safeHttpUrl(item.str("url").ifEmpty { item.str("mobileUrl") })
            out.add(HotEntry(rank = out.size + 1, title = title, heat = heat, url = url))
        }
        return out
    }

    /** 通用热度格式化（支持数值万/亿或已有文案）。 */
    internal fun formatHeat(raw: String?): String {
        val s = raw?.trim().orEmpty()
        if (s.isEmpty() || s == "0") return ""
        val num = s.toLongOrNull()
        if (num != null && num > 0L) {
            return when {
                num >= 100_000_000L -> String.format(Locale.US, "%.1f亿", num / 100_000_000.0)
                num >= 10_000L -> {
                    val w = num / 10_000.0
                    if (w >= 100.0) "${num / 10_000L}万" else String.format(Locale.US, "%.1f万", w)
                }
                else -> num.toString()
            }
        }
        return s.take(FeedProtocol.MAX_HOT_HEAT_CHARS)
    }

    internal fun safeHttpUrl(raw: String?): String {
        val s = raw?.trim().orEmpty()
        if (s.startsWith("https://") || s.startsWith("http://")) return s
        return ""
    }

    internal fun parseObj(body: String): JsonObject? = try {
        JsonParser.parseString(body).takeIf { it.isJsonObject }?.asJsonObject
    } catch (_: Exception) {
        null
    }

    internal fun parseArray(body: String): com.google.gson.JsonArray? = try {
        JsonParser.parseString(body).takeIf { it.isJsonArray }?.asJsonArray
    } catch (_: Exception) {
        null
    }
}

private fun JsonObject.str(key: String): String {
    val el = get(key) ?: return ""
    return if (el.isJsonPrimitive && el.asJsonPrimitive.isString) el.asString else ""
}

private fun JsonObject.rawStr(key: String): String {
    val el: JsonElement = get(key) ?: return ""
    if (!el.isJsonPrimitive) return ""
    val p = el.asJsonPrimitive
    return when {
        p.isString -> p.asString
        p.isNumber -> {
            val d = p.asDouble
            if (d.isFinite() && Math.floor(d) == d) d.toLong().toString() else p.asString
        }
        else -> ""
    }
}

// ---------------------------------------------------------------------
// 9 个独立平台适配器（字段映射与 PLAN.md §2.1 严格一致）
// ---------------------------------------------------------------------

object V2exHotSource : HotSource {
    override val def = HotPlatformDef(
        id = "v2ex",
        name = "V2EX",
        url = "https://www.v2ex.com/api/topics/hot.json",
        dailyHotSlug = "v2ex",
        defaultEnabled = true,
        note = "官方免鉴权开放接口（默认开启）",
    )

    override fun parse(body: String): List<HotEntry> {
        val arr = HotSources.parseArray(body) ?: return emptyList()
        val out = ArrayList<HotEntry>()
        for (el in arr) {
            if (out.size >= FeedProtocol.MAX_HOT_ITEMS) break
            if (!el.isJsonObject) continue
            val obj = el.asJsonObject
            val title = obj.str("title").trim()
            if (title.isEmpty()) continue
            val replies = obj.rawStr("replies")
            val heat = if (replies.isNotEmpty()) "${replies} 回复" else ""
            val tag = obj.getAsJsonObject("node")?.str("title").orEmpty()
            val url = HotSources.safeHttpUrl(obj.str("url"))
            out.add(HotEntry(out.size + 1, title, heat, tag.take(FeedProtocol.MAX_HOT_TAG_CHARS), url))
        }
        return out
    }
}

object HackerNewsHotSource : HotSource {
    override val def = HotPlatformDef(
        id = "hn",
        name = "HN 热门",
        url = "https://hn.algolia.com/api/v1/search?tags=front_page&hitsPerPage=20",
        dailyHotSlug = "hellogithub",
        defaultEnabled = true,
        note = "Algolia HN Search 首页热门（非官方排名，默认开启）",
    )

    override fun parse(body: String): List<HotEntry> {
        val obj = HotSources.parseObj(body) ?: return emptyList()
        val hits = obj.get("hits")?.takeIf { it.isJsonArray }?.asJsonArray ?: return emptyList()
        val out = ArrayList<HotEntry>()
        for (el in hits) {
            if (out.size >= FeedProtocol.MAX_HOT_ITEMS) break
            if (!el.isJsonObject) continue
            val h = el.asJsonObject
            val title = h.str("title").trim()
            if (title.isEmpty()) continue
            val pts = h.rawStr("points")
            val heat = if (pts.isNotEmpty()) "${pts} pts" else ""
            val url = HotSources.safeHttpUrl(h.str("url")).ifEmpty {
                val oid = h.str("objectID")
                if (oid.isNotEmpty()) "https://news.ycombinator.com/item?id=$oid" else ""
            }
            out.add(HotEntry(out.size + 1, title, heat, "", url))
        }
        return out
    }
}

object BaiduHotSource : HotSource {
    override val def = HotPlatformDef(
        id = "baidu",
        name = "百度热搜",
        url = "https://top.baidu.com/api/board?platform=pc&tab=realtime",
        dailyHotSlug = "baidu",
        defaultEnabled = false,
        minManualIntervalMs = 5L * 60L * 1000L,
        note = "榜单每 5 分钟更新，默认关闭",
    )

    override fun parse(body: String): List<HotEntry> {
        val root = HotSources.parseObj(body) ?: return emptyList()
        val cards = root.getAsJsonObject("data")?.get("cards")?.takeIf { it.isJsonArray }?.asJsonArray ?: return emptyList()
        val content = cards.firstOrNull()?.takeIf { it.isJsonObject }?.asJsonObject
            ?.get("content")?.takeIf { it.isJsonArray }?.asJsonArray ?: return emptyList()
        val out = ArrayList<HotEntry>()
        for (el in content) {
            if (out.size >= FeedProtocol.MAX_HOT_ITEMS) break
            if (!el.isJsonObject) continue
            val obj = el.asJsonObject
            val title = obj.str("word").trim()
            if (title.isEmpty()) continue
            val heat = HotSources.formatHeat(obj.rawStr("hotScore"))
            val tag = obj.str("hotTagLabel").ifEmpty {
                when (obj.rawStr("hotTag")) {
                    "1" -> "新"
                    "3" -> "热"
                    else -> ""
                }
            }
            val url = HotSources.safeHttpUrl(obj.str("url").ifEmpty { obj.str("rawUrl") })
            out.add(HotEntry(out.size + 1, title, heat, tag, url))
        }
        return out
    }
}

object ZhihuHotSource : HotSource {
    override val def = HotPlatformDef(
        id = "zhihu",
        name = "知乎热榜",
        url = "https://api.zhihu.com/topstory/hot-lists/total?limit=50",
        dailyHotSlug = "zhihu",
        defaultEnabled = false,
        note = "可选源，默认关闭",
    )

    override fun parse(body: String): List<HotEntry> {
        val root = HotSources.parseObj(body) ?: return emptyList()
        val arr = root.get("data")?.takeIf { it.isJsonArray }?.asJsonArray ?: return emptyList()
        val out = ArrayList<HotEntry>()
        for (el in arr) {
            if (out.size >= FeedProtocol.MAX_HOT_ITEMS) break
            if (!el.isJsonObject) continue
            val obj = el.asJsonObject
            val target = obj.getAsJsonObject("target") ?: continue
            val title = target.str("title").trim()
            if (title.isEmpty()) continue
            val heat = obj.str("detail_text").replace("热度", "").trim()
            val qid = target.rawStr("id")
            val url = if (qid.isNotEmpty()) "https://www.zhihu.com/question/$qid" else ""
            out.add(HotEntry(out.size + 1, title, heat, "", url))
        }
        return out
    }
}

object ToutiaoHotSource : HotSource {
    override val def = HotPlatformDef(
        id = "toutiao",
        name = "今日头条",
        url = "https://www.toutiao.com/hot-event/hot-board/?origin=toutiao_pc",
        dailyHotSlug = "toutiao",
        defaultEnabled = false,
        note = "可选源，默认关闭",
    )

    override fun parse(body: String): List<HotEntry> {
        val root = HotSources.parseObj(body) ?: return emptyList()
        val arr = root.get("data")?.takeIf { it.isJsonArray }?.asJsonArray ?: return emptyList()
        val out = ArrayList<HotEntry>()
        for (el in arr) {
            if (out.size >= FeedProtocol.MAX_HOT_ITEMS) break
            if (!el.isJsonObject) continue
            val obj = el.asJsonObject
            val title = obj.str("Title").trim()
            if (title.isEmpty()) continue
            val heat = HotSources.formatHeat(obj.rawStr("HotValue"))
            val tag = obj.str("LabelDesc").take(FeedProtocol.MAX_HOT_TAG_CHARS)
            val url = HotSources.safeHttpUrl(obj.str("Url"))
            out.add(HotEntry(out.size + 1, title, heat, tag, url))
        }
        return out
    }
}

object JuejinHotSource : HotSource {
    override val def = HotPlatformDef(
        id = "juejin",
        name = "掘金",
        url = "https://api.juejin.cn/content_api/v1/content/article_rank?category_id=1&type=hot",
        dailyHotSlug = "juejin",
        defaultEnabled = false,
        note = "可选源，默认关闭",
    )

    override fun parse(body: String): List<HotEntry> {
        val root = HotSources.parseObj(body) ?: return emptyList()
        val arr = root.get("data")?.takeIf { it.isJsonArray }?.asJsonArray ?: return emptyList()
        val out = ArrayList<HotEntry>()
        for (el in arr) {
            if (out.size >= FeedProtocol.MAX_HOT_ITEMS) break
            if (!el.isJsonObject) continue
            val obj = el.asJsonObject
            val content = obj.getAsJsonObject("content") ?: continue
            val title = content.str("title").trim()
            if (title.isEmpty()) continue
            val heat = HotSources.formatHeat(obj.getAsJsonObject("content_counter")?.rawStr("hot_rank"))
            val cid = content.rawStr("content_id")
            val url = if (cid.isNotEmpty()) "https://juejin.cn/post/$cid" else ""
            out.add(HotEntry(out.size + 1, title, heat, "", url))
        }
        return out
    }
}

object BiliHotwordSource : HotSource {
    override val def = HotPlatformDef(
        id = "bili_hot",
        name = "B站热词",
        url = "https://s.search.bilibili.com/main/hotword",
        dailyHotSlug = "bilibili",
        defaultEnabled = false,
        note = "搜索热词榜（与热门视频独立），默认关闭",
    )

    override fun parse(body: String): List<HotEntry> {
        val root = HotSources.parseObj(body) ?: return emptyList()
        val arr = root.get("list")?.takeIf { it.isJsonArray }?.asJsonArray ?: return emptyList()
        val out = ArrayList<HotEntry>()
        for (el in arr) {
            if (out.size >= FeedProtocol.MAX_HOT_ITEMS) break
            if (!el.isJsonObject) continue
            val obj = el.asJsonObject
            val title = obj.str("keyword").ifEmpty { obj.str("show_name") }.trim()
            if (title.isEmpty()) continue
            val heat = HotSources.formatHeat(obj.rawStr("heat_score"))
            val url = "https://search.bilibili.com/all?keyword=" + URLEncoder.encode(title, "UTF-8")
            out.add(HotEntry(out.size + 1, title, heat, "", url))
        }
        return out
    }
}

object BiliPopularSource : HotSource {
    override val def = HotPlatformDef(
        id = "bili_video",
        name = "B站视频",
        url = "https://api.bilibili.com/x/web-interface/popular?ps=20&pn=1",
        dailyHotSlug = "bilibili",
        defaultEnabled = false,
        note = "热门视频榜（与搜索热词独立），默认关闭",
    )

    override fun parse(body: String): List<HotEntry> {
        val root = HotSources.parseObj(body) ?: return emptyList()
        val arr = root.getAsJsonObject("data")?.get("list")?.takeIf { it.isJsonArray }?.asJsonArray ?: return emptyList()
        val out = ArrayList<HotEntry>()
        for (el in arr) {
            if (out.size >= FeedProtocol.MAX_HOT_ITEMS) break
            if (!el.isJsonObject) continue
            val obj = el.asJsonObject
            val title = obj.str("title").trim()
            if (title.isEmpty()) continue
            val views = HotSources.formatHeat(obj.getAsJsonObject("stat")?.rawStr("view"))
            val heat = if (views.isNotEmpty()) "${views} 播放" else ""
            val url = HotSources.safeHttpUrl(obj.str("short_link_v2").ifEmpty { obj.str("short_link") })
                .ifEmpty {
                    val bvid = obj.str("bvid")
                    if (bvid.isNotEmpty()) "https://www.bilibili.com/video/$bvid" else ""
                }
            out.add(HotEntry(out.size + 1, title, heat, "", url))
        }
        return out
    }
}

object NeteaseHotSource : HotSource {
    override val def = HotPlatformDef(
        id = "netease",
        name = "网易新闻",
        url = "https://gw.m.163.com/nc-main/api/v1/hqc/no-repeat-hot-list?source=hotTag",
        dailyHotSlug = "netease-news",
        defaultEnabled = false,
        note = "可选源，默认关闭",
    )

    override fun parse(body: String): List<HotEntry> {
        val root = HotSources.parseObj(body) ?: return emptyList()
        val arr = root.getAsJsonObject("data")?.get("items")?.takeIf { it.isJsonArray }?.asJsonArray ?: return emptyList()
        val out = ArrayList<HotEntry>()
        for (el in arr) {
            if (out.size >= FeedProtocol.MAX_HOT_ITEMS) break
            if (!el.isJsonObject) continue
            val obj = el.asJsonObject
            val title = obj.str("title").trim()
            if (title.isEmpty()) continue
            val heat = HotSources.formatHeat(obj.rawStr("hotValue"))
            val docid = obj.str("docid")
            val url = HotSources.safeHttpUrl(obj.str("url")).ifEmpty {
                if (docid.isNotEmpty()) "https://www.163.com/dy/article/$docid.html" else ""
            }
            out.add(HotEntry(out.size + 1, title, heat, "", url))
        }
        return out
    }
}
