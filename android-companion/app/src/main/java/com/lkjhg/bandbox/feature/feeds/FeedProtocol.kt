package com.lkjhg.bandbox.feature.feeds

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonSyntaxException
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.random.Random

/**
 * 信息流协议（`bandbox-feed`）的 Kotlin 实现。
 *
 * 真源：`src/utils/feedProtocol.js`（tools/test-feed-protocol.mjs 读本文件断言两端常量一致，
 * 共享 fixtures 位于 `app/src/test/resources/feeds/`）。
 *
 * 单帧 UTF-8 上限 8192 字节，不分片、无 crc：
 *   手环→手机 stock_req { id, group, force }
 *   手机→手环 stock_res / stock_push { id, ok, group, src, tz, quoteAt, fetchedAt, cached, items[] }
 *   （items[] 为 code / name / price / pct / 可选 buy / 可选 shares / 可选 change；为空时不出现在线格式里）
 *   手环→手机 fx_req    { id, base, force }
 *   手机→手环 fx_res / fx_push       { id, ok, base, src, date, fetchedAt, cached, items[] }
 *
 * ok / cached 语义：
 *   ok=true,  cached=false → 本次成功拉取到最新数据
 *   ok=true,  cached=true  → 可用但非最新（TTL / force 冷却 / 上游失败回退缓存）
 *   ok=false               → 无可用数据，带 reason + 可选 msg（≤ 40 字）
 * 汇率 stale 与股指同口径（ok=false / cached=true / 请求失败超时）。date 仅作「汇率日」展示，
 * 不参与 stale 判定：Frankfurter date 是 UTC 0 点翻篇的日历起息日，与本地日期直接比较
 * 会在北京时间 00:00–08:00 把刚拉到的 cached=false 新鲜帧误判为 stale。
 */
object FeedProtocol {

    const val APP_ID = "bandbox-feed"
    const val VERSION = 1

    /** 目标快应用包名（手表端 BandBox）。 */
    const val TARGET_PKG = "com.lkjhg.bandbox"

    const val MAX_FRAME_BYTES = 8192
    const val REQUEST_TIMEOUT_MS = 8000
    const val MAX_MSG_CHARS = 40
    const val MAX_ID_CHARS = 64

    const val MAX_STOCK_ITEMS = 12
    const val MAX_FX_ITEMS = 12
    const val MAX_STOCK_NAME = 12
    const val MAX_FX_NAME = 12
    const val MAX_STOCK_CODE_CHARS = 32
    const val MAX_SRC_CHARS = 24
    const val MAX_NUMBER_CHARS = 24

    const val MAX_HOT_ITEMS = 20
    const val MAX_HOT_TITLE_ZH = 64
    const val MAX_HOT_TITLE_EN = 96
    const val MAX_HOT_HEAT_CHARS = 24
    const val MAX_HOT_TAG_CHARS = 12
    const val MAX_HOT_NAME_CHARS = 20
    const val MAX_HOT_PLATFORMS = 12

    const val RSS_DICT_VERSION = 1
    const val RSS_PHONE_MAX_CHARS = 50000
    const val RSS_WATCH_MAX_CHARS = 2000
    const val RSS_PAGE_MAX_BYTES = 400
    const val RSS_PAGE_MAX_CHARS = 240
    const val RSS_BATCH_SIZE = 5
    const val RSS_BATCH_MAX_PAGES = 10
    const val RSS_OFFLINE_ARTICLES = 3
    const val RSS_OFFLINE_PAGES_PER_ARTICLE = 3
    const val RSS_OFFLINE_MAX_BYTES = 3600
    const val MAX_RSS_FEEDS = 32
    const val MAX_RSS_LIST_ITEMS = 10
    const val MAX_RSS_TITLE_CHARS = 80
    const val MAX_RSS_FEED_NAME_CHARS = 24
    const val MAX_RSS_ID_CHARS = 64
    const val RSS_ENC_RAW = "raw"
    const val RSS_ENC_DICT = "dict-v1"

    const val DEFAULT_STOCK_GROUP = "cn"
    const val DEFAULT_FX_BASE = "CNY"

    /** 刷新期间页面固定提示（股指在最上方、汇率在最下方）。 */
    const val WAITING_TEXT = "刷新中，请确保手机端在线..."

    val STOCK_GROUPS: List<String> = listOf("cn", "hk", "us", "custom")
    val TZ_LIST: List<String> = listOf("CN", "HK", "US")
    val FX_UNITS: List<Int> = listOf(1, 100, 1000)
    val RSS_FILTERS: List<String> = listOf("unread", "recent", "feed")
    val RSS_READ_STATES: List<String> = listOf("unread", "excerpt", "read")
    val RSS_READ_ACTIONS: List<String> = listOf("progress", "excerpt", "read")

    /** 消息类型全表：stock / fx 本期实现，其余为后续工作包预留。 */
    object TYPES {
        const val STOCK_REQ = "stock_req"
        const val STOCK_RES = "stock_res"
        const val STOCK_PUSH = "stock_push"
        const val FX_REQ = "fx_req"
        const val FX_RES = "fx_res"
        const val FX_PUSH = "fx_push"
        const val HOT_REQ = "hot_req"
        const val HOT_RES = "hot_res"
        const val HOT_PUSH = "hot_push"
        const val EXP_LIST_REQ = "exp_list_req"
        const val EXP_LIST_RES = "exp_list_res"
        const val EXP_LIST_PUSH = "exp_list_push"
        const val EXP_DETAIL_REQ = "exp_detail_req"
        const val EXP_DETAIL_RES = "exp_detail_res"
        const val RSS_FEEDS_REQ = "rss_feeds_req"
        const val RSS_FEEDS_RES = "rss_feeds_res"
        const val RSS_FEEDS_PUSH = "rss_feeds_push"
        const val RSS_LIST_REQ = "rss_list_req"
        const val RSS_LIST_RES = "rss_list_res"
        const val RSS_BODY_REQ = "rss_body_req"
        const val RSS_BODY_RES = "rss_body_res"
        const val RSS_READ = "rss_read"
        const val RSS_READ_ACK = "rss_read_ack"
        const val HOT_OPEN = "hot_open"
        const val RSS_OPEN = "rss_open"
    }

    object REASONS {
        const val BAD_REQUEST = "bad-request"
        const val UNKNOWN_PLATFORM = "unknown-platform"
        const val SOURCE_BLOCKED = "source-blocked"
        const val SOURCE_TIMEOUT = "source-timeout"
        const val SOURCE_ERROR = "source-error"
        const val RATE_LIMITED = "rate-limited"
        const val NO_KEY = "no-key"
        const val KEY_INVALID = "key-invalid"
        const val QUOTA_EXHAUSTED = "quota-exhausted"
        const val NOT_FOUND = "not-found"
        const val PHONE_OFFLINE = "phone-offline"
        const val TOO_LARGE = "too-large"
        const val INTERNAL = "internal"
    }

    val REASON_LIST: List<String> = listOf(
        REASONS.BAD_REQUEST,
        REASONS.UNKNOWN_PLATFORM,
        REASONS.SOURCE_BLOCKED,
        REASONS.SOURCE_TIMEOUT,
        REASONS.SOURCE_ERROR,
        REASONS.RATE_LIMITED,
        REASONS.NO_KEY,
        REASONS.KEY_INVALID,
        REASONS.QUOTA_EXHAUSTED,
        REASONS.NOT_FOUND,
        REASONS.PHONE_OFFLINE,
        REASONS.TOO_LARGE,
        REASONS.INTERNAL,
    )

    /** reason → 手环中文文案（两端同步）。 */
    val REASON_TEXT: Map<String, String> = mapOf(
        REASONS.BAD_REQUEST to "请求参数有误",
        REASONS.UNKNOWN_PLATFORM to "暂不支持该平台",
        REASONS.SOURCE_BLOCKED to "该数据源暂不可用",
        REASONS.SOURCE_TIMEOUT to "数据源响应超时",
        REASONS.SOURCE_ERROR to "数据源返回异常",
        REASONS.RATE_LIMITED to "请求太频繁，请稍后再试",
        REASONS.NO_KEY to "手机端未配置快递 Key",
        REASONS.KEY_INVALID to "快递 Key 无效",
        REASONS.QUOTA_EXHAUSTED to "快递查询额度已用完",
        REASONS.NOT_FOUND to "没有找到对应内容",
        REASONS.PHONE_OFFLINE to "手机当前无网络",
        REASONS.TOO_LARGE to "数据过大，已截断",
        REASONS.INTERNAL to "手机端内部错误",
    )

    /** 解析层原因（不属于业务 reason，不写进 res.reason）。 */
    object PARSE_ERRORS {
        const val BAD_JSON = "bad-json"
        const val BAD_APP = "bad-app"
        const val VERSION = "version"
        const val BAD_TYPE = "bad-type"
        const val MISSING_ID = "missing-id"
    }

    private const val ID_DIGITS = "0123456789abcdefghijklmnopqrstuvwxyz"

    private val gson: Gson = GsonBuilder().disableHtmlEscaping().create()

    data class StockItem(
        val code: String,
        val name: String,
        val price: String,
        val pct: String,
        /** 买入价（可选，自选股由用户设置）：正数数字字符串，空串表示未设置。 */
        val buy: String = "",
        /** 已买入股数（可选，自选股由用户设置）：正数数字字符串，空串表示未设置。 */
        val shares: String = "",
        /** 今日涨跌额（可选，来自行情源 fields[31] / f4）：数字字符串（允许正负与 0），空串表示缺失。 */
        val change: String = "",
    )

    data class StockHolding(
        val buy: String,
        val shares: String,
        val buyTotal: String,
        val curTotal: String,
        val pnlText: String,
        val pnlSign: Int,
        val todayPnlText: String = "--",
        val todayPnlSign: Int = 0,
    )

    data class FxItem(
        val code: String,
        val name: String,
        val rate: String,
        val inv: String,
        val u: Int,
    )

    data class StockRes(
        val type: String,
        val id: String,
        val ok: Boolean,
        val group: String,
        val src: String,
        val tz: String,
        val quoteAt: String,
        val fetchedAt: String,
        val cached: Boolean,
        val items: List<StockItem>,
        val reason: String? = null,
        val msg: String? = null,
    )

    data class FxRes(
        val type: String,
        val id: String,
        val ok: Boolean,
        val base: String,
        val src: String,
        val date: String,
        val fetchedAt: String,
        val cached: Boolean,
        val items: List<FxItem>,
        val reason: String? = null,
        val msg: String? = null,
    )

    data class StockReqCheck(
        val ok: Boolean,
        val reason: String? = null,
        val id: String? = null,
        val group: String? = null,
        val force: Int = 0,
    )

    data class FxReqCheck(
        val ok: Boolean,
        val reason: String? = null,
        val id: String? = null,
        val base: String? = null,
        val force: Int = 0,
    )

    data class StockResCheck(
        val ok: Boolean,
        val reason: String? = null,
        val res: StockRes? = null,
    )

    data class FxResCheck(
        val ok: Boolean,
        val reason: String? = null,
        val res: FxRes? = null,
    )

    data class TrimResult(
        val ok: Boolean,
        val json: String? = null,
        val dropped: Int = 0,
        val bytes: Int = 0,
        val reason: String? = null,
    )

    data class Envelope(
        val type: String,
        val id: String?,
        val obj: JsonObject,
    )

    sealed class ParseResult {
        data class Success(val msg: Envelope) : ParseResult()
        data class Failure(val reason: String) : ParseResult()
    }

    /** UTF-8 字节长度（契约 F.2）。 */
    fun byteLength(str: String?): Int = (str ?: "").toByteArray(Charsets.UTF_8).size

    /** 按 UTF-16 代码单元截断，但不切开代理对。 */
    fun truncateText(text: String?, max: Int): String {
        val s = text ?: ""
        if (max <= 0) return ""
        val sb = StringBuilder()
        var units = 0
        var i = 0
        while (i < s.length) {
            val c = s[i]
            val need = if (Character.isHighSurrogate(c) && i + 1 < s.length &&
                Character.isLowSurrogate(s[i + 1])
            ) {
                2
            } else {
                1
            }
            if (units + need > max) break
            sb.append(s, i, i + need)
            units += need
            i += need
        }
        return sb.toString()
    }

    /** 生成唯一 id：`fd-<base36 时间戳>-<4 位随机>`（push 传 `fd-push`）。 */
    fun makeId(prefix: String = "fd"): String {
        val p = if (prefix.isEmpty()) "fd" else prefix
        val now = System.currentTimeMillis().toString(36)
        val rand = StringBuilder()
        for (i in 0 until 4) {
            rand.append(ID_DIGITS[Random.nextInt(ID_DIGITS.length)])
        }
        return "$p-$now-$rand"
    }

    /** id 是否可用（非空字符串且不超过 MAX_ID_CHARS）。 */
    fun isValidId(id: String?): Boolean = !id.isNullOrEmpty() && id.length <= MAX_ID_CHARS

    /** 构造消息对象：公共字段 app/v/type 在前，随后按 payload 插入顺序展开；null 不输出。 */
    fun message(type: String, payload: Map<String, Any?>): MutableMap<String, Any?> {
        val msg = LinkedHashMap<String, Any?>()
        msg["app"] = APP_ID
        msg["v"] = VERSION
        msg["type"] = type
        for ((key, value) in payload) {
            if (value != null) msg[key] = value
        }
        return msg
    }

    /** 序列化消息（Gson 关闭 HTML 转义，键序按 LinkedHashMap）。 */
    fun encode(type: String, payload: Map<String, Any?>): String = gson.toJson(message(type, payload))

    /** 解析一帧文本（只校验公共信封 app / v / type）；未知 type 返回 Success。 */
    fun parse(raw: String?): ParseResult {
        if (raw == null) return ParseResult.Failure(PARSE_ERRORS.BAD_JSON)
        val element: JsonElement = try {
            JsonParser.parseString(raw)
        } catch (_: JsonSyntaxException) {
            return ParseResult.Failure(PARSE_ERRORS.BAD_JSON)
        } catch (_: IllegalStateException) {
            return ParseResult.Failure(PARSE_ERRORS.BAD_JSON)
        }
        if (!element.isJsonObject) return ParseResult.Failure(PARSE_ERRORS.BAD_JSON)
        val obj = element.asJsonObject
        if (obj.string("app") != APP_ID) return ParseResult.Failure(PARSE_ERRORS.BAD_APP)
        if (obj.number("v")?.toDouble() != VERSION.toDouble()) {
            return ParseResult.Failure(PARSE_ERRORS.VERSION)
        }
        val type = obj.string("type") ?: return ParseResult.Failure(PARSE_ERRORS.BAD_TYPE)
        return ParseResult.Success(Envelope(type = type, id = obj.string("id"), obj = obj))
    }

    /** type 所属业务（未知返回空串；供 FeedHub 静默分流）。 */
    fun typeKind(type: String?): String = when (type) {
        TYPES.STOCK_REQ, TYPES.STOCK_RES, TYPES.STOCK_PUSH -> "stock"
        TYPES.FX_REQ, TYPES.FX_RES, TYPES.FX_PUSH -> "fx"
        TYPES.HOT_REQ, TYPES.HOT_RES, TYPES.HOT_PUSH, TYPES.HOT_OPEN -> "hot"
        TYPES.EXP_LIST_REQ, TYPES.EXP_LIST_RES, TYPES.EXP_LIST_PUSH,
        TYPES.EXP_DETAIL_REQ, TYPES.EXP_DETAIL_RES -> "exp"
        TYPES.RSS_FEEDS_REQ, TYPES.RSS_FEEDS_RES, TYPES.RSS_FEEDS_PUSH,
        TYPES.RSS_LIST_REQ, TYPES.RSS_LIST_RES, TYPES.RSS_BODY_REQ,
        TYPES.RSS_BODY_RES, TYPES.RSS_READ, TYPES.RSS_READ_ACK, TYPES.RSS_OPEN -> "rss"
        else -> ""
    }

    fun isKnownType(type: String?): Boolean = typeKind(type).isNotEmpty()

    fun isRequestType(type: String?): Boolean = when (type) {
        TYPES.STOCK_REQ, TYPES.FX_REQ, TYPES.HOT_REQ, TYPES.EXP_LIST_REQ,
        TYPES.EXP_DETAIL_REQ, TYPES.RSS_FEEDS_REQ, TYPES.RSS_LIST_REQ, TYPES.RSS_BODY_REQ -> true
        else -> false
    }

    fun isResType(type: String?): Boolean = when (type) {
        TYPES.STOCK_RES, TYPES.FX_RES, TYPES.HOT_RES, TYPES.EXP_LIST_RES,
        TYPES.EXP_DETAIL_RES, TYPES.RSS_FEEDS_RES, TYPES.RSS_LIST_RES,
        TYPES.RSS_BODY_RES, TYPES.RSS_READ_ACK -> true
        else -> false
    }

    fun isPushType(type: String?): Boolean = when (type) {
        TYPES.STOCK_PUSH, TYPES.FX_PUSH, TYPES.HOT_PUSH, TYPES.EXP_LIST_PUSH, TYPES.RSS_FEEDS_PUSH -> true
        else -> false
    }

    /** force 归一化：1 → 1，0/null → 0，其余 → -1（请求校验用）。 */
    fun normalizeForce(value: Int?): Int = when (value) {
        1 -> 1
        0, null -> 0
        else -> -1
    }

    /** 股指分组归一化（大小写不敏感）；非法返回 null。 */
    fun normalizeGroup(value: String?): String? {
        val g = (value ?: "").trim().lowercase(Locale.US)
        return if (STOCK_GROUPS.contains(g)) g else null
    }

    /** 汇率基准币归一化（大写 ISO 三字母）；非法返回 null。 */
    fun normalizeBase(value: String?): String? {
        val b = (value ?: "").trim().uppercase(Locale.US)
        return if (isCurrencyCode(b)) b else null
    }

    /** 时区归一化；非法返回 null。 */
    fun normalizeTz(value: String?): String? {
        val tz = (value ?: "").trim().uppercase(Locale.US)
        return if (TZ_LIST.contains(tz)) tz else null
    }

    /** 数据源标识归一化（截到 MAX_SRC_CHARS；空串表示缺失）。 */
    fun normalizeSrc(value: String?): String = truncateText((value ?: "").trim(), MAX_SRC_CHARS)

    /** reason 归一化：未知值一律落 internal（前向兼容）。 */
    fun normalizeReason(value: String?): String =
        if (value != null && REASON_TEXT.containsKey(value)) value else REASONS.INTERNAL

    /** reason → 中文文案（未知回落 internal 文案）。 */
    fun reasonText(reason: String?): String = REASON_TEXT.getValue(normalizeReason(reason))

    /** 数字字符串（可选正负号 + 至多一个小数点，至少一位数字）。 */
    fun isNumericText(value: String?): Boolean {
        val s = (value ?: "").trim()
        if (s.isEmpty()) return false
        var i = 0
        if (s[0] == '+' || s[0] == '-') i = 1
        var digits = 0
        var dot = false
        while (i < s.length) {
            val c = s[i]
            if (c in '0'..'9') {
                digits++
                i++
                continue
            }
            if (c == '.' && !dot) {
                dot = true
                i++
                continue
            }
            return false
        }
        return digits > 0
    }

    /** 本地短时间 `MM-DD HH:mm`。 */
    fun formatShortTime(date: Date = Date()): String =
        SimpleDateFormat("MM-dd HH:mm", Locale.US).format(date)

    /** 本地日期 `YYYY-MM-DD`。 */
    fun formatIsoDate(date: Date = Date()): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(date)

    private fun isDigits(s: String, from: Int, to: Int): Boolean {
        for (i in from until to) {
            val c = s[i]
            if (c < '0' || c > '9') return false
        }
        return true
    }

    private fun daysInMonth(year: Int, month: Int): Int = when (month) {
        2 -> {
            val leap = (year % 4 == 0 && year % 100 != 0) || year % 400 == 0
            if (leap) 29 else 28
        }
        4, 6, 9, 11 -> 30
        else -> 31
    }

    /** `MM-DD HH:mm` 严格校验。 */
    fun isShortTime(value: String?): Boolean {
        if (value == null || value.length != 11) return false
        if (value[2] != '-' || value[5] != ' ' || value[8] != ':') return false
        if (!isDigits(value, 0, 2) || !isDigits(value, 3, 5) ||
            !isDigits(value, 6, 8) || !isDigits(value, 9, 11)
        ) {
            return false
        }
        val month = value.substring(0, 2).toInt()
        val day = value.substring(3, 5).toInt()
        val hour = value.substring(6, 8).toInt()
        val minute = value.substring(9, 11).toInt()
        if (month < 1 || month > 12) return false
        if (day < 1 || day > daysInMonth(2024, month)) return false
        return hour <= 23 && minute <= 59
    }

    /** `YYYY-MM-DD` 严格校验（真实日历日）。 */
    fun isIsoDate(value: String?): Boolean {
        if (value == null || value.length != 10) return false
        if (value[4] != '-' || value[7] != '-') return false
        if (!isDigits(value, 0, 4) || !isDigits(value, 5, 7) || !isDigits(value, 8, 10)) {
            return false
        }
        val year = value.substring(0, 4).toInt()
        val month = value.substring(5, 7).toInt()
        val day = value.substring(8, 10).toInt()
        if (month < 1 || month > 12) return false
        return day >= 1 && day <= daysInMonth(year, month)
    }

    /** 涨跌幅格式化：两位小数、正数带 +、零 `0.00`、不带 %。 */
    fun formatPct(value: Double): String {
        val safe = if (value.isFinite()) value else 0.0
        val rounded = Math.round(Math.abs(safe) * 100.0) / 100.0
        if (rounded == 0.0) return "0.00"
        val text = String.format(Locale.US, "%.2f", rounded)
        return if (safe > 0) "+$text" else "-$text"
    }

    /** pct 原文归一化：去空白与 `%`、校验数字、统一两位小数与符号。 */
    fun normalizePct(raw: String?): String {
        var s = (raw ?: "").trim()
        if (s.isEmpty()) return ""
        if (s.endsWith("%")) s = s.substring(0, s.length - 1)
        if (!isNumericText(s)) return ""
        return formatPct(s.toDouble())
    }

    /** 涨跌方向：1 涨 / -1 跌 / 0 平（或无法解析）。 */
    fun pctSign(pct: String?): Int {
        var s = (pct ?: "").trim()
        if (s.isNotEmpty() && s.endsWith("%")) s = s.substring(0, s.length - 1)
        if (!isNumericText(s)) return 0
        val n = s.toDouble()
        return if (n > 0) 1 else if (n < 0) -1 else 0
    }

    /** 现价 / 汇率数字字符串归一化（保留源精度）。 */
    fun normalizePrice(raw: String?): String = normalizeNumber(raw, positiveOnly = false)

    fun normalizeRate(raw: String?): String = normalizeNumber(raw, positiveOnly = true)

    fun normalizeInv(raw: String?): String = normalizeNumber(raw, positiveOnly = true)

    /** 买入价（可选）：正数数字字符串（保留源精度）；空/非法返回空串，不丢弃条目。 */
    fun normalizeBuy(raw: String?): String = normalizeNumber(raw, positiveOnly = true)

    /** 已买入股数（可选）：正数数字字符串（保留源精度）；空/非法返回空串，不丢弃条目。 */
    fun normalizeShares(raw: String?): String = normalizeNumber(raw, positiveOnly = true)

    /** 今日涨跌额（可选）：数字字符串（允许正负与 0，保留源精度）；空/非法返回空串，不丢弃条目。 */
    fun normalizeChange(raw: String?): String = normalizeNumber(raw, positiveOnly = false)

    /** 计算自选股持仓总额、总盈亏与今日盈亏（金额四舍五入保留 2 位小数，正赚负亏）。 */
    fun computeStockHolding(item: StockItem): StockHolding {
        val buy = normalizeBuy(item.buy)
        val shares = normalizeShares(item.shares)
        val price = normalizePrice(item.price)
        val change = normalizeChange(item.change)
        val buyNum = buy.toBigDecimalOrNull()
        val sharesNum = shares.toBigDecimalOrNull()
        val priceNum = price.toBigDecimalOrNull()
        val changeNum = change.toBigDecimalOrNull()
        val buyTotalBd = if (buyNum != null && sharesNum != null) {
            buyNum.multiply(sharesNum).setScale(2, RoundingMode.HALF_UP)
        } else {
            null
        }
        val curTotalBd = if (priceNum != null && sharesNum != null) {
            priceNum.multiply(sharesNum).setScale(2, RoundingMode.HALF_UP)
        } else {
            null
        }
        val diff = if (buyTotalBd != null && curTotalBd != null) curTotalBd.subtract(buyTotalBd) else null
        val pnlSign = diff?.signum() ?: 0
        val pnlText = formatPnlText(diff, pnlSign)
        val todayBd = if (changeNum != null && sharesNum != null) {
            changeNum.multiply(sharesNum).setScale(2, RoundingMode.HALF_UP)
        } else {
            null
        }
        val todayPnlSign = todayBd?.signum() ?: 0
        val todayPnlText = formatPnlText(todayBd, todayPnlSign)
        return StockHolding(
            buy = buy.ifEmpty { "--" },
            shares = shares.ifEmpty { "--" },
            buyTotal = buyTotalBd?.toPlainString() ?: "--",
            curTotal = curTotalBd?.toPlainString() ?: "--",
            pnlText = pnlText,
            pnlSign = pnlSign,
            todayPnlText = todayPnlText,
            todayPnlSign = todayPnlSign,
        )
    }

    private fun formatPnlText(amount: BigDecimal?, sign: Int): String = when {
        amount == null -> "--"
        sign > 0 -> "赚 +${amount.toPlainString()}"
        sign < 0 -> "亏 ${amount.toPlainString()}"
        else -> "持平 0.00"
    }

    private fun normalizeNumber(raw: String?, positiveOnly: Boolean): String {
        val s = (raw ?: "").trim()
        if (s.isEmpty() || s.length > MAX_NUMBER_CHARS) return ""
        if (!isNumericText(s)) return ""
        val n = s.toDoubleOrNull() ?: return ""
        if (!n.isFinite()) return ""
        if (positiveOnly && n <= 0) return ""
        return s
    }

    /** 汇率显示单位：inv≥1 → 1；0.01≤inv<1 → 100；inv<0.01 → 1000。 */
    fun fxDisplayUnit(inv: Double): Int {
        if (inv <= 0.0 || !inv.isFinite()) return 1
        if (inv >= 1.0) return 1
        if (inv >= 0.01) return 100
        return 1000
    }

    /** 显示值 `v = inv × u`：v≥100 保留 2 位，否则 4 位（四舍五入）。 */
    fun formatFxValue(inv: String?, u: Int?): String {
        if (!isNumericText(inv)) return ""
        val invNum = inv!!.toDouble()
        val unit = u ?: return ""
        val v = invNum * unit
        if (!v.isFinite()) return ""
        val decimals = if (v >= 100.0) 2 else 4
        val factor = if (decimals == 2) 100.0 else 10000.0
        val rounded = Math.round(v * factor) / factor
        return String.format(Locale.US, if (decimals == 2) "%.2f" else "%.4f", rounded)
    }

    /** fetchedAt 的 `HH:mm` 片段；非法返回空串。 */
    fun updatedHm(fetchedAt: String?): String {
        if (!isShortTime(fetchedAt)) return ""
        return fetchedAt!!.substring(6, 11)
    }

    fun updatedHm(res: StockRes?): String = updatedHm(res?.fetchedAt)

    fun updatedHm(res: FxRes?): String = updatedHm(res?.fetchedAt)

    /** 单帧是否在字节上限内。 */
    fun withinLimit(raw: String?, maxBytes: Int = MAX_FRAME_BYTES): Boolean {
        val limit = if (maxBytes > 0) maxBytes else MAX_FRAME_BYTES
        return byteLength(raw) <= limit
    }

    /**
     * 裁剪一帧到字节上限内：先丢 items 尾部，再压缩 msg，再截 src。
     * 返回 [TrimResult]；输入不是 JSON 对象时 reason=bad-json，仍超限 reason=too-large。
     */
    fun trimToLimit(raw: String?, maxBytes: Int = MAX_FRAME_BYTES): TrimResult {
        val limit = if (maxBytes > 0) maxBytes else MAX_FRAME_BYTES
        val s = raw ?: return TrimResult(ok = false, reason = PARSE_ERRORS.BAD_JSON, bytes = 0)
        val bytes = byteLength(s)

        val obj: JsonObject = try {
            val element = JsonParser.parseString(s)
            if (!element.isJsonObject) {
                return TrimResult(ok = false, reason = PARSE_ERRORS.BAD_JSON, bytes = bytes)
            }
            element.asJsonObject
        } catch (_: JsonSyntaxException) {
            return TrimResult(ok = false, reason = PARSE_ERRORS.BAD_JSON, bytes = bytes)
        } catch (_: IllegalStateException) {
            return TrimResult(ok = false, reason = PARSE_ERRORS.BAD_JSON, bytes = bytes)
        }

        if (bytes <= limit) return TrimResult(ok = true, json = s, dropped = 0, bytes = bytes)

        var dropped = 0
        val itemsElement = obj.get("items")
        if (itemsElement != null && itemsElement.isJsonArray) {
            val arr: JsonArray = itemsElement.asJsonArray
            while (arr.size() > 0 && byteLength(gson.toJson(obj)) > limit) {
                arr.remove(arr.size() - 1)
                dropped++
            }
        }
        val feedsElement = obj.get("feeds")
        if (feedsElement != null && feedsElement.isJsonArray) {
            val arr: JsonArray = feedsElement.asJsonArray
            while (arr.size() > 0 && byteLength(gson.toJson(obj)) > limit) {
                arr.remove(arr.size() - 1)
                dropped++
            }
        }
        val pagesElement = obj.get("pages")
        if (pagesElement != null && pagesElement.isJsonArray) {
            val arr: JsonArray = pagesElement.asJsonArray
            while (arr.size() > 1 && byteLength(gson.toJson(obj)) > limit) {
                arr.remove(arr.size() - 1)
                dropped++
            }
        }
        var out = gson.toJson(obj)

        if (byteLength(out) > limit) {
            val msgElement = obj.get("msg")
            val full = if (msgElement != null && msgElement.isJsonPrimitive &&
                msgElement.asJsonPrimitive.isString
            ) {
                msgElement.asJsonPrimitive.asString
            } else {
                null
            }
            if (full != null) {
                var max = if (full.length > MAX_MSG_CHARS) MAX_MSG_CHARS else full.length
                val initial = truncateText(full, max)
                if (initial.isEmpty()) obj.remove("msg") else obj.addProperty("msg", initial)
                out = gson.toJson(obj)
                while (max > 0 && byteLength(out) > limit) {
                    max--
                    val cut = truncateText(full, max)
                    if (cut.isEmpty()) obj.remove("msg") else obj.addProperty("msg", cut)
                    out = gson.toJson(obj)
                }
            }
        }

        if (byteLength(out) > limit) {
            val srcElement = obj.get("src")
            if (srcElement != null && srcElement.isJsonPrimitive && srcElement.asJsonPrimitive.isString) {
                obj.addProperty("src", truncateText(srcElement.asJsonPrimitive.asString, MAX_SRC_CHARS))
                out = gson.toJson(obj)
            }
        }

        if (byteLength(out) > limit) {
            return TrimResult(
                ok = false,
                reason = REASONS.TOO_LARGE,
                dropped = dropped,
                bytes = byteLength(out),
            )
        }
        return TrimResult(ok = true, json = out, dropped = dropped, bytes = byteLength(out))
    }

    /** 校验手环→手机 stock_req。 */
    fun validateStockReq(raw: String?): StockReqCheck {
        val parsed = parse(raw)
        if (parsed is ParseResult.Failure) {
            return StockReqCheck(ok = false, reason = parsed.reason)
        }
        val env = (parsed as ParseResult.Success).msg
        if (env.type != TYPES.STOCK_REQ) {
            return StockReqCheck(ok = false, reason = PARSE_ERRORS.BAD_TYPE)
        }
        val id = env.id
        if (id == null || !isValidId(id)) {
            return StockReqCheck(ok = false, reason = PARSE_ERRORS.MISSING_ID)
        }
        val obj = env.obj
        val group = if (obj.get("group") == null) {
            DEFAULT_STOCK_GROUP
        } else {
            normalizeGroup(obj.string("group"))
                ?: return StockReqCheck(ok = false, reason = REASONS.BAD_REQUEST)
        }
        val forceElement = obj.get("force")
        val force = if (forceElement == null) {
            0
        } else {
            forceOf(forceElement) ?: return StockReqCheck(ok = false, reason = REASONS.BAD_REQUEST)
        }
        return StockReqCheck(ok = true, id = id, group = group, force = force)
    }

    /** 校验手环→手机 fx_req。 */
    fun validateFxReq(raw: String?): FxReqCheck {
        val parsed = parse(raw)
        if (parsed is ParseResult.Failure) {
            return FxReqCheck(ok = false, reason = parsed.reason)
        }
        val env = (parsed as ParseResult.Success).msg
        if (env.type != TYPES.FX_REQ) {
            return FxReqCheck(ok = false, reason = PARSE_ERRORS.BAD_TYPE)
        }
        val id = env.id
        if (id == null || !isValidId(id)) {
            return FxReqCheck(ok = false, reason = PARSE_ERRORS.MISSING_ID)
        }
        val obj = env.obj
        val base = if (obj.get("base") == null) {
            DEFAULT_FX_BASE
        } else {
            normalizeBase(obj.string("base"))
                ?: return FxReqCheck(ok = false, reason = REASONS.BAD_REQUEST)
        }
        val forceElement = obj.get("force")
        val force = if (forceElement == null) {
            0
        } else {
            forceOf(forceElement) ?: return FxReqCheck(ok = false, reason = REASONS.BAD_REQUEST)
        }
        return FxReqCheck(ok = true, id = id, base = base, force = force)
    }

    /**
     * 校验 stock_res / stock_push 并归一化。
     * [StockResCheck.ok]=true 表示帧可解析（res.ok 才是业务成功与否）；
     * false 表示帧格式非法（调用方丢弃 / 记日志）。
     */
    fun validateStockRes(raw: String?): StockResCheck {
        val parsed = parse(raw)
        if (parsed is ParseResult.Failure) {
            return StockResCheck(ok = false, reason = parsed.reason)
        }
        val env = (parsed as ParseResult.Success).msg
        if (env.type != TYPES.STOCK_RES && env.type != TYPES.STOCK_PUSH) {
            return StockResCheck(ok = false, reason = PARSE_ERRORS.BAD_TYPE)
        }
        val id = env.id
        if (id == null || !isValidId(id)) {
            return StockResCheck(ok = false, reason = PARSE_ERRORS.MISSING_ID)
        }
        val obj = env.obj
        val okElement = obj.get("ok")
        if (okElement == null || !okElement.isJsonPrimitive ||
            !okElement.asJsonPrimitive.isBoolean
        ) {
            return StockResCheck(ok = false, reason = REASONS.BAD_REQUEST)
        }
        val businessOk = okElement.asJsonPrimitive.asBoolean
        val cached = obj.boolean("cached") ?: false
        val fallbackGroup = normalizeGroup(obj.string("group")) ?: DEFAULT_STOCK_GROUP
        val fallbackSrc = normalizeSrc(obj.string("src"))
        val fallbackTz = normalizeTz(obj.string("tz")) ?: ""
        val fallbackQuoteAt = if (isShortTime(obj.string("quoteAt"))) obj.string("quoteAt")!! else ""
        val fallbackFetchedAt = if (isShortTime(obj.string("fetchedAt"))) obj.string("fetchedAt")!! else ""

        if (!businessOk) {
            val reasonRaw = obj.string("reason")
                ?: return StockResCheck(ok = false, reason = REASONS.BAD_REQUEST)
            return StockResCheck(
                ok = true,
                res = StockRes(
                    type = env.type,
                    id = id,
                    ok = false,
                    group = fallbackGroup,
                    src = fallbackSrc,
                    tz = fallbackTz,
                    quoteAt = fallbackQuoteAt,
                    fetchedAt = fallbackFetchedAt,
                    cached = cached,
                    items = emptyList(),
                    reason = normalizeReason(reasonRaw),
                    msg = truncateText(obj.string("msg"), MAX_MSG_CHARS),
                ),
            )
        }

        val group = normalizeGroup(obj.string("group"))
            ?: return StockResCheck(ok = false, reason = REASONS.BAD_REQUEST)
        val src = normalizeSrc(obj.string("src"))
        if (src.isEmpty()) return StockResCheck(ok = false, reason = REASONS.BAD_REQUEST)
        val tz = normalizeTz(obj.string("tz"))
            ?: return StockResCheck(ok = false, reason = REASONS.BAD_REQUEST)
        val quoteAt = obj.string("quoteAt")
            ?: return StockResCheck(ok = false, reason = REASONS.BAD_REQUEST)
        if (!isShortTime(quoteAt)) return StockResCheck(ok = false, reason = REASONS.BAD_REQUEST)
        val fetchedAt = obj.string("fetchedAt")
            ?: return StockResCheck(ok = false, reason = REASONS.BAD_REQUEST)
        if (!isShortTime(fetchedAt)) return StockResCheck(ok = false, reason = REASONS.BAD_REQUEST)

        val items = readStockItems(obj.get("items"))
        if (items.isEmpty()) {
            return StockResCheck(
                ok = true,
                res = StockRes(
                    type = env.type,
                    id = id,
                    ok = false,
                    group = group,
                    src = src,
                    tz = tz,
                    quoteAt = quoteAt,
                    fetchedAt = fetchedAt,
                    cached = cached,
                    items = emptyList(),
                    reason = REASONS.SOURCE_ERROR,
                    msg = "暂无行情数据",
                ),
            )
        }
        return StockResCheck(
            ok = true,
            res = StockRes(
                type = env.type,
                id = id,
                ok = true,
                group = group,
                src = src,
                tz = tz,
                quoteAt = quoteAt,
                fetchedAt = fetchedAt,
                cached = cached,
                items = items,
            ),
        )
    }

    /** 校验 fx_res / fx_push 并归一化。语义同 [validateStockRes]。 */
    fun validateFxRes(raw: String?): FxResCheck {
        val parsed = parse(raw)
        if (parsed is ParseResult.Failure) {
            return FxResCheck(ok = false, reason = parsed.reason)
        }
        val env = (parsed as ParseResult.Success).msg
        if (env.type != TYPES.FX_RES && env.type != TYPES.FX_PUSH) {
            return FxResCheck(ok = false, reason = PARSE_ERRORS.BAD_TYPE)
        }
        val id = env.id
        if (id == null || !isValidId(id)) {
            return FxResCheck(ok = false, reason = PARSE_ERRORS.MISSING_ID)
        }
        val obj = env.obj
        val okElement = obj.get("ok")
        if (okElement == null || !okElement.isJsonPrimitive ||
            !okElement.asJsonPrimitive.isBoolean
        ) {
            return FxResCheck(ok = false, reason = REASONS.BAD_REQUEST)
        }
        val businessOk = okElement.asJsonPrimitive.asBoolean
        val cached = obj.boolean("cached") ?: false
        val fallbackBase = normalizeBase(obj.string("base")) ?: DEFAULT_FX_BASE
        val fallbackSrc = normalizeSrc(obj.string("src"))
        val fallbackDate = if (isIsoDate(obj.string("date"))) obj.string("date")!! else ""
        val fallbackFetchedAt = if (isShortTime(obj.string("fetchedAt"))) obj.string("fetchedAt")!! else ""

        if (!businessOk) {
            val reasonRaw = obj.string("reason")
                ?: return FxResCheck(ok = false, reason = REASONS.BAD_REQUEST)
            return FxResCheck(
                ok = true,
                res = FxRes(
                    type = env.type,
                    id = id,
                    ok = false,
                    base = fallbackBase,
                    src = fallbackSrc,
                    date = fallbackDate,
                    fetchedAt = fallbackFetchedAt,
                    cached = cached,
                    items = emptyList(),
                    reason = normalizeReason(reasonRaw),
                    msg = truncateText(obj.string("msg"), MAX_MSG_CHARS),
                ),
            )
        }

        val base = normalizeBase(obj.string("base"))
            ?: return FxResCheck(ok = false, reason = REASONS.BAD_REQUEST)
        val src = normalizeSrc(obj.string("src"))
        if (src.isEmpty()) return FxResCheck(ok = false, reason = REASONS.BAD_REQUEST)
        val date = obj.string("date") ?: return FxResCheck(ok = false, reason = REASONS.BAD_REQUEST)
        if (!isIsoDate(date)) return FxResCheck(ok = false, reason = REASONS.BAD_REQUEST)
        val fetchedAt = obj.string("fetchedAt")
            ?: return FxResCheck(ok = false, reason = REASONS.BAD_REQUEST)
        if (!isShortTime(fetchedAt)) return FxResCheck(ok = false, reason = REASONS.BAD_REQUEST)

        val items = readFxItems(obj.get("items"))
        if (items.isEmpty()) {
            return FxResCheck(
                ok = true,
                res = FxRes(
                    type = env.type,
                    id = id,
                    ok = false,
                    base = base,
                    src = src,
                    date = date,
                    fetchedAt = fetchedAt,
                    cached = cached,
                    items = emptyList(),
                    reason = REASONS.SOURCE_ERROR,
                    msg = "暂无汇率数据",
                ),
            )
        }
        return FxResCheck(
            ok = true,
            res = FxRes(
                type = env.type,
                id = id,
                ok = true,
                base = base,
                src = src,
                date = date,
                fetchedAt = fetchedAt,
                cached = cached,
                items = items,
            ),
        )
    }

    /** 是否 stale：ok=false / cached=true / 请求失败超时。 */
    fun isStockStale(res: StockRes?, requestFailed: Boolean = false): Boolean {
        if (requestFailed) return true
        if (res == null || !res.ok) return true
        return res.cached
    }

    /**
     * 汇率 stale：与股指完全一致（ok=false / cached=true / 请求失败超时）。
     * today 仅为兼容既有调用点保留，**不参与判定**：fx date 是 UTC 0 点翻篇的日历起息日，
     * 与本地日期直接比较会在北京时间 00:00–08:00 把新鲜帧误判为 stale。
     */
    @Suppress("UNUSED_PARAMETER")
    fun isFxStale(res: FxRes?, today: String? = null, requestFailed: Boolean = false): Boolean {
        if (requestFailed) return true
        if (res == null || !res.ok) return true
        return res.cached
    }

    /** 手环→手机：请求股指。 */
    fun stockReqMessage(
        group: String? = DEFAULT_STOCK_GROUP,
        force: Int = 0,
        id: String? = null,
    ): String = encode(
        TYPES.STOCK_REQ,
        linkedMapOf(
            "id" to (if (isValidId(id)) id!! else makeId("fd")),
            "group" to (normalizeGroup(group) ?: DEFAULT_STOCK_GROUP),
            "force" to (if (normalizeForce(force) == 1) 1 else 0),
        ),
    )

    /** 手环→手机：请求汇率。 */
    fun fxReqMessage(
        base: String? = DEFAULT_FX_BASE,
        force: Int = 0,
        id: String? = null,
    ): String = encode(
        TYPES.FX_REQ,
        linkedMapOf(
            "id" to (if (isValidId(id)) id!! else makeId("fd")),
            "base" to (normalizeBase(base) ?: DEFAULT_FX_BASE),
            "force" to (if (normalizeForce(force) == 1) 1 else 0),
        ),
    )

    /** 手机→手环：应答股指（id 必须与请求一致；缺失返回 null）。 */
    fun stockResMessage(
        id: String,
        group: String? = DEFAULT_STOCK_GROUP,
        src: String? = null,
        tz: String? = null,
        quoteAt: String? = null,
        fetchedAt: String? = null,
        cached: Boolean = false,
        items: List<StockItem> = emptyList(),
        ok: Boolean = true,
        reason: String? = null,
        msg: String? = null,
    ): String? = buildStock(
        type = TYPES.STOCK_RES,
        id = id,
        group = group,
        src = src,
        tz = tz,
        quoteAt = quoteAt,
        fetchedAt = fetchedAt,
        cached = cached,
        items = items,
        ok = ok,
        reason = reason,
        msg = msg,
    )

    /** 手机→手环：主动推送股指；无 id 时自动生成 `fd-push-...`。 */
    fun stockPushMessage(
        group: String? = DEFAULT_STOCK_GROUP,
        src: String? = null,
        tz: String? = null,
        quoteAt: String? = null,
        fetchedAt: String? = null,
        cached: Boolean = false,
        items: List<StockItem> = emptyList(),
        ok: Boolean = true,
        reason: String? = null,
        msg: String? = null,
        id: String? = null,
    ): String? = buildStock(
        type = TYPES.STOCK_PUSH,
        id = if (isValidId(id)) id else makeId("fd-push"),
        group = group,
        src = src,
        tz = tz,
        quoteAt = quoteAt,
        fetchedAt = fetchedAt,
        cached = cached,
        items = items,
        ok = ok,
        reason = reason,
        msg = msg,
    )

    /** 手机→手环：应答汇率（id 必须与请求一致；缺失返回 null）。 */
    fun fxResMessage(
        id: String,
        base: String? = DEFAULT_FX_BASE,
        src: String? = null,
        date: String? = null,
        fetchedAt: String? = null,
        cached: Boolean = false,
        items: List<FxItem> = emptyList(),
        ok: Boolean = true,
        reason: String? = null,
        msg: String? = null,
    ): String? = buildFx(
        type = TYPES.FX_RES,
        id = id,
        base = base,
        src = src,
        date = date,
        fetchedAt = fetchedAt,
        cached = cached,
        items = items,
        ok = ok,
        reason = reason,
        msg = msg,
    )

    /** 手机→手环：主动推送汇率；无 id 时自动生成 `fd-push-...`。 */
    fun fxPushMessage(
        base: String? = DEFAULT_FX_BASE,
        src: String? = null,
        date: String? = null,
        fetchedAt: String? = null,
        cached: Boolean = false,
        items: List<FxItem> = emptyList(),
        ok: Boolean = true,
        reason: String? = null,
        msg: String? = null,
        id: String? = null,
    ): String? = buildFx(
        type = TYPES.FX_PUSH,
        id = if (isValidId(id)) id else makeId("fd-push"),
        base = base,
        src = src,
        date = date,
        fetchedAt = fetchedAt,
        cached = cached,
        items = items,
        ok = ok,
        reason = reason,
        msg = msg,
    )

    private fun buildStock(
        type: String,
        id: String?,
        group: String?,
        src: String?,
        tz: String?,
        quoteAt: String?,
        fetchedAt: String?,
        cached: Boolean,
        items: List<StockItem>?,
        ok: Boolean,
        reason: String?,
        msg: String?,
    ): String? {
        if (!isValidId(id)) return null
        val safeId = id!!
        if (!ok) {
            val payload = linkedMapOf<String, Any?>(
                "id" to safeId,
                "ok" to false,
                "group" to (normalizeGroup(group) ?: DEFAULT_STOCK_GROUP),
                "reason" to normalizeReason(reason),
                "cached" to cached,
            )
            val text = truncateText(msg, MAX_MSG_CHARS)
            if (text.isNotEmpty()) payload["msg"] = text
            return fitFrame(encode(type, payload))
        }

        val realGroup = normalizeGroup(group) ?: return null
        val realSrc = normalizeSrc(src)
        if (realSrc.isEmpty()) return null
        val realTz = normalizeTz(tz) ?: return null
        val quote = quoteAt ?: return null
        if (!isShortTime(quote)) return null
        val fetched = fetchedAt ?: return null
        if (!isShortTime(fetched)) return null
        val realItems = sanitizeStockItems(items)
        if (realItems.isEmpty()) return null
        return fitFrame(
            encode(
                type,
                linkedMapOf(
                    "id" to safeId,
                    "ok" to true,
                    "group" to realGroup,
                    "src" to realSrc,
                    "tz" to realTz,
                    "quoteAt" to quote,
                    "fetchedAt" to fetched,
                    "cached" to cached,
                    "items" to realItems.map { stockItemMap(it) },
                ),
            ),
        )
    }

    private fun buildFx(
        type: String,
        id: String?,
        base: String?,
        src: String?,
        date: String?,
        fetchedAt: String?,
        cached: Boolean,
        items: List<FxItem>?,
        ok: Boolean,
        reason: String?,
        msg: String?,
    ): String? {
        if (!isValidId(id)) return null
        val safeId = id!!
        if (!ok) {
            val payload = linkedMapOf<String, Any?>(
                "id" to safeId,
                "ok" to false,
                "base" to (normalizeBase(base) ?: DEFAULT_FX_BASE),
                "reason" to normalizeReason(reason),
                "cached" to cached,
            )
            val text = truncateText(msg, MAX_MSG_CHARS)
            if (text.isNotEmpty()) payload["msg"] = text
            return fitFrame(encode(type, payload))
        }

        val realBase = normalizeBase(base) ?: return null
        val realSrc = normalizeSrc(src)
        if (realSrc.isEmpty()) return null
        val realDate = date ?: return null
        if (!isIsoDate(realDate)) return null
        val fetched = fetchedAt ?: return null
        if (!isShortTime(fetched)) return null
        val realItems = sanitizeFxItems(items)
        if (realItems.isEmpty()) return null
        return fitFrame(
            encode(
                type,
                linkedMapOf(
                    "id" to safeId,
                    "ok" to true,
                    "base" to realBase,
                    "src" to realSrc,
                    "date" to realDate,
                    "fetchedAt" to fetched,
                    "cached" to cached,
                    "items" to realItems.map { fxItemMap(it) },
                ),
            ),
        )
    }

    private fun fitFrame(json: String): String? {
        val trimmed = trimToLimit(json)
        return if (trimmed.ok) trimmed.json else null
    }

    private fun stockItemMap(item: StockItem): Map<String, Any?> {
        val out = linkedMapOf<String, Any?>(
            "code" to item.code,
            "name" to item.name,
            "price" to item.price,
            "pct" to item.pct,
        )
        val buy = normalizeBuy(item.buy)
        if (buy.isNotEmpty()) out["buy"] = buy
        val shares = normalizeShares(item.shares)
        if (shares.isNotEmpty()) out["shares"] = shares
        val change = normalizeChange(item.change)
        if (change.isNotEmpty()) out["change"] = change
        return out
    }

    private fun fxItemMap(item: FxItem): Map<String, Any?> = linkedMapOf(
        "code" to item.code,
        "name" to item.name,
        "rate" to item.rate,
        "inv" to item.inv,
        "u" to item.u,
    )

    private fun sanitizeStockItems(items: List<StockItem>?): List<StockItem> {
        val out = ArrayList<StockItem>()
        for (item in items ?: emptyList()) {
            if (out.size >= MAX_STOCK_ITEMS) break
            val code = item.code.trim()
            if (code.isEmpty() || code.length > MAX_STOCK_CODE_CHARS) continue
            val name = item.name.trim()
            if (name.isEmpty()) continue
            val price = normalizePrice(item.price)
            if (price.isEmpty()) continue
            val pct = normalizePct(item.pct)
            if (pct.isEmpty()) continue
            out.add(
                StockItem(
                    code = code,
                    name = truncateText(name, MAX_STOCK_NAME),
                    price = price,
                    pct = pct,
                    buy = normalizeBuy(item.buy),
                    shares = normalizeShares(item.shares),
                    change = normalizeChange(item.change),
                ),
            )
        }
        return out
    }

    private fun sanitizeFxItems(items: List<FxItem>?): List<FxItem> {
        val out = ArrayList<FxItem>()
        for (item in items ?: emptyList()) {
            if (out.size >= MAX_FX_ITEMS) break
            val code = normalizeCurrencyCode(item.code) ?: continue
            val name = item.name.trim()
            if (name.isEmpty()) continue
            val rate = normalizeRate(item.rate)
            if (rate.isEmpty()) continue
            val inv = normalizeInv(item.inv)
            if (inv.isEmpty()) continue
            out.add(
                FxItem(
                    code,
                    truncateText(name, MAX_FX_NAME),
                    rate,
                    inv,
                    fxDisplayUnit(inv.toDouble()),
                ),
            )
        }
        return out
    }

    private fun readStockItems(element: JsonElement?): List<StockItem> {
        val out = ArrayList<StockItem>()
        if (element == null || !element.isJsonArray) return out
        for (child in element.asJsonArray) {
            if (out.size >= MAX_STOCK_ITEMS) break
            if (!child.isJsonObject) continue
            val item = stockItemFromJson(child.asJsonObject) ?: continue
            out.add(item)
        }
        return out
    }

    private fun stockItemFromJson(obj: JsonObject): StockItem? {
        val code = (obj.string("code") ?: "").trim()
        if (code.isEmpty() || code.length > MAX_STOCK_CODE_CHARS) return null
        val name = (obj.string("name") ?: "").trim()
        if (name.isEmpty()) return null
        val price = normalizePrice(obj.string("price"))
        if (price.isEmpty()) return null
        val pct = normalizePct(obj.string("pct"))
        if (pct.isEmpty()) return null
        val buy = normalizeBuy(obj.string("buy"))
        val shares = normalizeShares(obj.string("shares"))
        val change = normalizeChange(obj.string("change"))
        return StockItem(code, truncateText(name, MAX_STOCK_NAME), price, pct, buy, shares, change)
    }

    private fun readFxItems(element: JsonElement?): List<FxItem> {
        val out = ArrayList<FxItem>()
        if (element == null || !element.isJsonArray) return out
        for (child in element.asJsonArray) {
            if (out.size >= MAX_FX_ITEMS) break
            if (!child.isJsonObject) continue
            val item = fxItemFromJson(child.asJsonObject) ?: continue
            out.add(item)
        }
        return out
    }

    private fun fxItemFromJson(obj: JsonObject): FxItem? {
        val code = normalizeCurrencyCode(obj.string("code")) ?: return null
        val name = (obj.string("name") ?: "").trim()
        if (name.isEmpty()) return null
        val rate = normalizeRate(obj.string("rate"))
        if (rate.isEmpty()) return null
        val inv = normalizeInv(obj.string("inv"))
        if (inv.isEmpty()) return null
        return FxItem(
            code,
            truncateText(name, MAX_FX_NAME),
            rate,
            inv,
            fxDisplayUnit(inv.toDouble()),
        )
    }

    private fun normalizeCurrencyCode(raw: String?): String? {
        val code = (raw ?: "").trim().uppercase(Locale.US)
        return if (isCurrencyCode(code)) code else null
    }

    private fun isCurrencyCode(value: String): Boolean {
        if (value.length != 3) return false
        for (i in 0 until 3) {
            val c = value[i]
            if (c < 'A' || c > 'Z') return false
        }
        return true
    }

    // =================================================================
    // 热搜榜（hot）与 RSS 阅读（rss）协议扩展（bandbox-feed v1）
    // =================================================================

    data class HotPlatform(val id: String, val name: String)

    data class HotItem(
        val rank: Int,
        val title: String,
        val heat: String = "",
        val tag: String = "",
    )

    data class HotRes(
        val type: String,
        val id: String,
        val ok: Boolean,
        val platform: String,
        val name: String,
        val src: String,
        val fetchedAt: String,
        val cached: Boolean,
        val platforms: List<HotPlatform>,
        val items: List<HotItem>,
        val reason: String? = null,
        val msg: String? = null,
    )

    data class HotReqCheck(
        val ok: Boolean,
        val reason: String? = null,
        val id: String? = null,
        val platform: String = "",
        val force: Int = 0,
    )

    data class HotResCheck(
        val ok: Boolean,
        val reason: String? = null,
        val res: HotRes? = null,
    )

    data class RssFeedSummary(
        val id: String,
        val name: String,
        val unread: Int,
        val summaryOnly: Boolean = false,
        val lastAt: String = "",
    )

    data class RssArticleSummary(
        val aid: String,
        val fid: String,
        val src: String,
        val title: String,
        val pubAt: String = "",
        val timeUnknown: Boolean = false,
        val read: String = "unread",
        val truncated: Boolean = false,
        val rev: Int = 1,
    )

    data class RssPageSlice(
        val page: Int,
        val enc: String,
        val text: String,
        val start: Int,
        val end: Int,
    )

    data class RssFeedsReqCheck(val ok: Boolean, val reason: String? = null, val id: String? = null, val force: Int = 0)

    data class RssListReqCheck(
        val ok: Boolean,
        val reason: String? = null,
        val id: String? = null,
        val filter: String = "unread",
        val fid: String = "",
        val page: Int = 1,
        val pageSize: Int = RSS_BATCH_SIZE,
    )

    data class RssBodyReqCheck(
        val ok: Boolean,
        val reason: String? = null,
        val id: String? = null,
        val aid: String = "",
        val rev: Int = 0,
        val page: Int = 1,
        val count: Int = RSS_BATCH_SIZE,
        val dictVersion: Int = 0,
        val pageBytes: Int = RSS_PAGE_MAX_BYTES,
    )

    data class RssReadCheck(
        val ok: Boolean,
        val reason: String? = null,
        val id: String? = null,
        val aid: String = "",
        val rev: Int = 1,
        val offset: Int = 0,
        val status: String = "progress",
    )

    data class RssReadAck(
        val type: String,
        val id: String,
        val ok: Boolean,
        val aid: String,
        val rev: Int,
        val offset: Int,
        val status: String,
        val reason: String? = null,
        val msg: String? = null,
    )

    data class RssReadAckCheck(val ok: Boolean, val reason: String? = null, val res: RssReadAck? = null)

    data class RssBodyRes(
        val type: String,
        val id: String,
        val ok: Boolean,
        val aid: String,
        val title: String,
        val src: String,
        val pubAt: String,
        val rev: Int,
        val pageCount: Int,
        val totalChars: Int,
        val truncated: Boolean,
        val dictVersion: Int,
        val read: String,
        val resumeOffset: Int,
        val pages: List<RssPageSlice>,
        val reason: String? = null,
        val msg: String? = null,
    )

    data class RssBodyResCheck(val ok: Boolean, val reason: String? = null, val res: RssBodyRes? = null)

    fun codePointLength(str: String?): Int {
        val s = str ?: return 0
        return s.codePointCount(0, s.length)
    }

    fun truncateCodePoints(text: String?, max: Int): String {
        val s = text ?: return ""
        if (max <= 0) return ""
        val sb = StringBuilder()
        var i = 0
        var count = 0
        while (i < s.length && count < max) {
            val cp = s.codePointAt(i)
            sb.appendCodePoint(cp)
            i += Character.charCount(cp)
            count++
        }
        return sb.toString()
    }

    /** 字符串作为 JSON 字符串内容（不含外层引号）时的 UTF-8 字节数（与 Gson disableHtmlEscaping 一致）。 */
    fun jsonContentBytes(str: String?): Int {
        val s = str ?: return 0
        var len = 0
        var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                c == '"' || c == '\\' || c == '\b' || c == '\u000C' || c == '\n' || c == '\r' || c == '\t' -> {
                    len += 2
                    i++
                }
                c.code < 0x20 -> {
                    len += 6
                    i++
                }
                c.code < 0x80 -> {
                    len += 1
                    i++
                }
                c.code < 0x800 -> {
                    len += 2
                    i++
                }
                Character.isHighSurrogate(c) && i + 1 < s.length && Character.isLowSurrogate(s[i + 1]) -> {
                    len += 4
                    i += 2
                }
                else -> {
                    len += 3
                    i++
                }
            }
        }
        return len
    }

    fun hasCjk(str: String?): Boolean {
        val s = str ?: return false
        for (i in s.indices) {
            val c = s[i].code
            if (c in 0x4E00..0x9FFF || c in 0x3400..0x4DBF || c in 0x3000..0x303F || c in 0xFF00..0xFFEF) {
                return true
            }
        }
        return false
    }

    fun truncateHotTitle(title: String?): String {
        val s = (title ?: "").trim()
        if (s.isEmpty()) return ""
        val max = if (hasCjk(s)) MAX_HOT_TITLE_ZH else MAX_HOT_TITLE_EN
        return if (codePointLength(s) <= max) s else truncateCodePoints(s, max - 1) + "…"
    }

    fun normalizePlatformId(value: String?): String? {
        val s = (value ?: "").trim().lowercase(Locale.US)
        if (s.isEmpty() || s.length > 24) return null
        return if (s.all { it in 'a'..'z' || it in '0'..'9' || it == '_' || it == '-' }) s else null
    }

    fun normalizeRssId(value: String?): String? {
        val s = (value ?: "").trim()
        if (s.isEmpty() || s.length > MAX_RSS_ID_CHARS) return null
        return if (s.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '.' || it == '_' || it == ':' || it == '-' }) {
            s
        } else {
            null
        }
    }

    fun normalizeRssFilter(value: String?): String? {
        val s = (value ?: "").trim().lowercase(Locale.US)
        return if (RSS_FILTERS.contains(s)) s else null
    }

    fun normalizeRssReadState(value: String?): String? {
        val s = (value ?: "").trim().lowercase(Locale.US)
        return if (RSS_READ_STATES.contains(s)) s else null
    }

    fun normalizeRssReadAction(value: String?): String? {
        val s = (value ?: "").trim().lowercase(Locale.US)
        return if (RSS_READ_ACTIONS.contains(s)) s else null
    }

    fun validateHotReq(raw: String?): HotReqCheck {
        val parsed = parse(raw)
        if (parsed is ParseResult.Failure) return HotReqCheck(ok = false, reason = parsed.reason)
        val env = (parsed as ParseResult.Success).msg
        if (env.type != TYPES.HOT_REQ) return HotReqCheck(ok = false, reason = PARSE_ERRORS.BAD_TYPE)
        val id = env.id
        if (id == null || !isValidId(id)) return HotReqCheck(ok = false, reason = PARSE_ERRORS.MISSING_ID)
        val obj = env.obj
        val pEl = obj.get("platform")
        val platform = if (pEl == null || pEl.isJsonNull || obj.string("platform").orEmpty().isEmpty()) {
            ""
        } else {
            normalizePlatformId(obj.string("platform"))
                ?: return HotReqCheck(ok = false, reason = REASONS.BAD_REQUEST)
        }
        val fEl = obj.get("force")
        val force = if (fEl == null || fEl.isJsonNull) 0 else forceOf(fEl) ?: return HotReqCheck(ok = false, reason = REASONS.BAD_REQUEST)
        return HotReqCheck(ok = true, id = id, platform = platform, force = force)
    }

    fun validateHotRes(raw: String?): HotResCheck {
        val parsed = parse(raw)
        if (parsed is ParseResult.Failure) return HotResCheck(ok = false, reason = parsed.reason)
        val env = (parsed as ParseResult.Success).msg
        if (env.type != TYPES.HOT_RES && env.type != TYPES.HOT_PUSH) {
            return HotResCheck(ok = false, reason = PARSE_ERRORS.BAD_TYPE)
        }
        val id = env.id
        if (id == null || !isValidId(id)) return HotResCheck(ok = false, reason = PARSE_ERRORS.MISSING_ID)
        val obj = env.obj
        val okEl = obj.get("ok")
        if (okEl == null || !okEl.isJsonPrimitive || !okEl.asJsonPrimitive.isBoolean) {
            return HotResCheck(ok = false, reason = REASONS.BAD_REQUEST)
        }
        val cached = obj.boolean("cached") ?: false
        val platforms = readHotPlatforms(obj.get("platforms"))
        val platform = normalizePlatformId(obj.string("platform")) ?: ""
        val name = truncateCodePoints((obj.string("name") ?: "").trim(), MAX_HOT_NAME_CHARS)
        val src = normalizeSrc(obj.string("src"))
        val fetchedAt = obj.string("fetchedAt")?.takeIf { isShortTime(it) } ?: ""
        if (!okEl.asJsonPrimitive.asBoolean) {
            val reasonRaw = obj.string("reason") ?: return HotResCheck(ok = false, reason = REASONS.BAD_REQUEST)
            return HotResCheck(
                ok = true,
                res = HotRes(
                    type = env.type, id = id, ok = false, platform = platform, name = name,
                    src = src, fetchedAt = fetchedAt, cached = cached, platforms = platforms,
                    items = emptyList(), reason = normalizeReason(reasonRaw),
                    msg = truncateText(obj.string("msg"), MAX_MSG_CHARS),
                ),
            )
        }
        if (platform.isEmpty() || name.isEmpty() || src.isEmpty() || fetchedAt.isEmpty()) {
            return HotResCheck(ok = false, reason = REASONS.BAD_REQUEST)
        }
        val items = readHotItems(obj.get("items"))
        if (items.isEmpty()) {
            return HotResCheck(
                ok = true,
                res = HotRes(
                    type = env.type, id = id, ok = false, platform = platform, name = name,
                    src = src, fetchedAt = fetchedAt, cached = cached, platforms = platforms,
                    items = emptyList(), reason = REASONS.SOURCE_ERROR, msg = "暂无热搜数据",
                ),
            )
        }
        return HotResCheck(
            ok = true,
            res = HotRes(env.type, id, true, platform, name, src, fetchedAt, cached, platforms, items),
        )
    }

    fun hotResMessage(
        id: String,
        platform: String? = null,
        name: String? = null,
        src: String? = null,
        fetchedAt: String? = null,
        cached: Boolean = false,
        platforms: List<HotPlatform> = emptyList(),
        items: List<HotItem> = emptyList(),
        ok: Boolean = true,
        reason: String? = null,
        msg: String? = null,
    ): String? = buildHot(TYPES.HOT_RES, id, platform, name, src, fetchedAt, cached, platforms, items, ok, reason, msg)

    fun hotPushMessage(
        platform: String? = null,
        name: String? = null,
        src: String? = null,
        fetchedAt: String? = null,
        cached: Boolean = false,
        platforms: List<HotPlatform> = emptyList(),
        items: List<HotItem> = emptyList(),
        ok: Boolean = true,
        reason: String? = null,
        msg: String? = null,
        id: String? = null,
    ): String? = buildHot(
        TYPES.HOT_PUSH,
        if (isValidId(id)) id!! else makeId("fd-push"),
        platform, name, src, fetchedAt, cached, platforms, items, ok, reason, msg,
    )

    private fun buildHot(
        type: String,
        id: String,
        platform: String?,
        name: String?,
        src: String?,
        fetchedAt: String?,
        cached: Boolean,
        platforms: List<HotPlatform>,
        items: List<HotItem>,
        ok: Boolean,
        reason: String?,
        msg: String?,
    ): String? {
        if (!isValidId(id)) return null
        val safePlatforms = sanitizeHotPlatforms(platforms).map { linkedMapOf("id" to it.id, "name" to it.name) }
        if (!ok) {
            val payload = linkedMapOf<String, Any?>(
                "id" to id,
                "ok" to false,
                "platform" to normalizePlatformId(platform),
                "reason" to normalizeReason(reason),
                "cached" to cached,
            )
            if (safePlatforms.isNotEmpty()) payload["platforms"] = safePlatforms
            val text = truncateText(msg, MAX_MSG_CHARS)
            if (text.isNotEmpty()) payload["msg"] = text
            return fitFrame(encode(type, payload))
        }
        val realPlatform = normalizePlatformId(platform) ?: return null
        val realName = truncateCodePoints((name ?: "").trim(), MAX_HOT_NAME_CHARS)
        val realSrc = normalizeSrc(src)
        if (realName.isEmpty() || realSrc.isEmpty() || !isShortTime(fetchedAt)) return null
        val safeItems = sanitizeHotItems(items)
        if (safeItems.isEmpty()) return null
        return fitFrame(
            encode(
                type,
                linkedMapOf(
                    "id" to id,
                    "ok" to true,
                    "platform" to realPlatform,
                    "name" to realName,
                    "src" to realSrc,
                    "fetchedAt" to fetchedAt!!,
                    "cached" to cached,
                    "platforms" to safePlatforms,
                    "items" to safeItems.map { item ->
                        linkedMapOf<String, Any?>(
                            "rank" to item.rank,
                            "title" to item.title,
                            "heat" to item.heat.ifEmpty { null },
                            "tag" to item.tag.ifEmpty { null },
                        )
                    },
                ),
            ),
        )
    }

    fun validateRssFeedsReq(raw: String?): RssFeedsReqCheck {
        val parsed = parse(raw)
        if (parsed is ParseResult.Failure) return RssFeedsReqCheck(ok = false, reason = parsed.reason)
        val env = (parsed as ParseResult.Success).msg
        if (env.type != TYPES.RSS_FEEDS_REQ) return RssFeedsReqCheck(ok = false, reason = PARSE_ERRORS.BAD_TYPE)
        val id = env.id ?: return RssFeedsReqCheck(ok = false, reason = PARSE_ERRORS.MISSING_ID)
        if (!isValidId(id)) return RssFeedsReqCheck(ok = false, reason = PARSE_ERRORS.MISSING_ID)
        val fEl = env.obj.get("force")
        val force = if (fEl == null || fEl.isJsonNull) 0 else forceOf(fEl) ?: return RssFeedsReqCheck(ok = false, reason = REASONS.BAD_REQUEST)
        return RssFeedsReqCheck(ok = true, id = id, force = force)
    }

    fun rssFeedsResMessage(
        id: String,
        fetchedAt: String,
        cached: Boolean,
        totalUnread: Int,
        feeds: List<RssFeedSummary>,
        items: List<RssArticleSummary> = emptyList(),
        ok: Boolean = true,
        reason: String? = null,
        msg: String? = null,
    ): String? = buildRssFeeds(TYPES.RSS_FEEDS_RES, id, fetchedAt, cached, totalUnread, feeds, items, ok, reason, msg)

    fun rssFeedsPushMessage(
        fetchedAt: String,
        cached: Boolean,
        totalUnread: Int,
        feeds: List<RssFeedSummary>,
        items: List<RssArticleSummary> = emptyList(),
        ok: Boolean = true,
        reason: String? = null,
        msg: String? = null,
        id: String? = null,
    ): String? = buildRssFeeds(
        TYPES.RSS_FEEDS_PUSH,
        if (isValidId(id)) id!! else makeId("fd-push"),
        fetchedAt, cached, totalUnread, feeds, items, ok, reason, msg,
    )

    private fun buildRssFeeds(
        type: String,
        id: String,
        fetchedAt: String,
        cached: Boolean,
        totalUnread: Int,
        feeds: List<RssFeedSummary>,
        items: List<RssArticleSummary>,
        ok: Boolean,
        reason: String?,
        msg: String?,
    ): String? {
        if (!isValidId(id)) return null
        if (!ok) {
            val payload = linkedMapOf<String, Any?>(
                "id" to id, "ok" to false, "reason" to normalizeReason(reason), "cached" to cached,
            )
            val text = truncateText(msg, MAX_MSG_CHARS)
            if (text.isNotEmpty()) payload["msg"] = text
            return fitFrame(encode(type, payload))
        }
        if (!isShortTime(fetchedAt)) return null
        val safeFeeds = feeds.take(MAX_RSS_FEEDS).mapNotNull { f ->
            val fid = normalizeRssId(f.id) ?: return@mapNotNull null
            val name = truncateCodePoints(f.name.trim(), MAX_RSS_FEED_NAME_CHARS)
            if (name.isEmpty()) return@mapNotNull null
            linkedMapOf<String, Any?>(
                "id" to fid,
                "name" to name,
                "unread" to f.unread.coerceAtLeast(0),
                "summaryOnly" to (if (f.summaryOnly) true else null),
                "lastAt" to (if (isShortTime(f.lastAt)) f.lastAt else null),
            )
        }
        val safeItems = items.take(RSS_BATCH_SIZE).mapNotNull { rssSummaryMap(it) }
        val payload = linkedMapOf<String, Any?>(
            "id" to id,
            "ok" to true,
            "fetchedAt" to fetchedAt,
            "cached" to cached,
            "totalUnread" to totalUnread.coerceAtLeast(0),
            "feeds" to safeFeeds,
        )
        if (safeItems.isNotEmpty()) payload["items"] = safeItems
        return fitFrame(encode(type, payload))
    }

    fun validateRssListReq(raw: String?): RssListReqCheck {
        val parsed = parse(raw)
        if (parsed is ParseResult.Failure) return RssListReqCheck(ok = false, reason = parsed.reason)
        val env = (parsed as ParseResult.Success).msg
        if (env.type != TYPES.RSS_LIST_REQ) return RssListReqCheck(ok = false, reason = PARSE_ERRORS.BAD_TYPE)
        val id = env.id ?: return RssListReqCheck(ok = false, reason = PARSE_ERRORS.MISSING_ID)
        if (!isValidId(id)) return RssListReqCheck(ok = false, reason = PARSE_ERRORS.MISSING_ID)
        val obj = env.obj
        val filter = if (obj.get("filter") == null) "unread" else {
            normalizeRssFilter(obj.string("filter")) ?: return RssListReqCheck(ok = false, reason = REASONS.BAD_REQUEST)
        }
        val fid = if (filter == "feed") {
            normalizeRssId(obj.string("fid")) ?: return RssListReqCheck(ok = false, reason = REASONS.BAD_REQUEST)
        } else {
            ""
        }
        val page = exactInt(obj.get("page"), 1) ?: return RssListReqCheck(ok = false, reason = REASONS.BAD_REQUEST)
        val pageSize = exactInt(obj.get("pageSize"), RSS_BATCH_SIZE) ?: return RssListReqCheck(ok = false, reason = REASONS.BAD_REQUEST)
        if (page < 1 || pageSize < 1 || pageSize > MAX_RSS_LIST_ITEMS) {
            return RssListReqCheck(ok = false, reason = REASONS.BAD_REQUEST)
        }
        return RssListReqCheck(ok = true, id = id, filter = filter, fid = fid, page = page, pageSize = pageSize)
    }

    fun rssListResMessage(
        id: String,
        filter: String,
        fid: String = "",
        page: Int = 1,
        pageCount: Int = 1,
        total: Int = 0,
        fetchedAt: String = "",
        cached: Boolean = false,
        items: List<RssArticleSummary> = emptyList(),
        ok: Boolean = true,
        reason: String? = null,
        msg: String? = null,
    ): String? {
        if (!isValidId(id)) return null
        val safeFilter = normalizeRssFilter(filter) ?: "unread"
        val safeFid = normalizeRssId(fid)
        if (!ok) {
            val payload = linkedMapOf<String, Any?>(
                "id" to id, "ok" to false, "filter" to safeFilter,
                "fid" to safeFid, "reason" to normalizeReason(reason), "cached" to cached,
            )
            val text = truncateText(msg, MAX_MSG_CHARS)
            if (text.isNotEmpty()) payload["msg"] = text
            return fitFrame(encode(TYPES.RSS_LIST_RES, payload))
        }
        if (!isShortTime(fetchedAt) || page < 1 || pageCount < 1 || total < 0) return null
        val payload = linkedMapOf<String, Any?>(
            "id" to id, "ok" to true, "filter" to safeFilter, "fid" to safeFid,
            "page" to page, "pageCount" to pageCount, "total" to total,
            "fetchedAt" to fetchedAt, "cached" to cached,
            "items" to items.take(MAX_RSS_LIST_ITEMS).mapNotNull { rssSummaryMap(it) },
        )
        return fitFrame(encode(TYPES.RSS_LIST_RES, payload))
    }

    fun validateRssBodyReq(raw: String?): RssBodyReqCheck {
        val parsed = parse(raw)
        if (parsed is ParseResult.Failure) return RssBodyReqCheck(ok = false, reason = parsed.reason)
        val env = (parsed as ParseResult.Success).msg
        if (env.type != TYPES.RSS_BODY_REQ) return RssBodyReqCheck(ok = false, reason = PARSE_ERRORS.BAD_TYPE)
        val id = env.id ?: return RssBodyReqCheck(ok = false, reason = PARSE_ERRORS.MISSING_ID)
        if (!isValidId(id)) return RssBodyReqCheck(ok = false, reason = PARSE_ERRORS.MISSING_ID)
        val obj = env.obj
        val aid = normalizeRssId(obj.string("aid")) ?: return RssBodyReqCheck(ok = false, reason = REASONS.BAD_REQUEST)
        val page = exactInt(obj.get("page"), 1) ?: return RssBodyReqCheck(ok = false, reason = REASONS.BAD_REQUEST)
        val count = exactInt(obj.get("count"), RSS_BATCH_SIZE) ?: return RssBodyReqCheck(ok = false, reason = REASONS.BAD_REQUEST)
        val dictVersion = exactInt(obj.get("dictVersion"), 0) ?: return RssBodyReqCheck(ok = false, reason = REASONS.BAD_REQUEST)
        val pageBytes = exactInt(obj.get("pageBytes"), RSS_PAGE_MAX_BYTES) ?: return RssBodyReqCheck(ok = false, reason = REASONS.BAD_REQUEST)
        val rev = if (obj.get("rev") == null || obj.get("rev").isJsonNull) 0 else {
            val r = exactInt(obj.get("rev"), -1) ?: return RssBodyReqCheck(ok = false, reason = REASONS.BAD_REQUEST)
            if (r < 1) return RssBodyReqCheck(ok = false, reason = REASONS.BAD_REQUEST)
            r
        }
        if (page < 1 || count < 1 || count > RSS_BATCH_SIZE || dictVersion < 0 || pageBytes < 120 || pageBytes > RSS_PAGE_MAX_BYTES) {
            return RssBodyReqCheck(ok = false, reason = REASONS.BAD_REQUEST)
        }
        return RssBodyReqCheck(ok = true, id = id, aid = aid, rev = rev, page = page, count = count, dictVersion = dictVersion, pageBytes = pageBytes)
    }

    fun rssBodyResMessage(
        id: String,
        aid: String,
        title: String = "",
        src: String = "",
        pubAt: String = "",
        rev: Int = 1,
        pageCount: Int = 1,
        totalChars: Int = 0,
        truncated: Boolean = false,
        dictVersion: Int = 0,
        read: String = "unread",
        resumeOffset: Int = 0,
        pages: List<RssPageSlice> = emptyList(),
        ok: Boolean = true,
        reason: String? = null,
        msg: String? = null,
    ): String? {
        if (!isValidId(id)) return null
        val safeAid = normalizeRssId(aid)
        if (!ok) {
            val payload = linkedMapOf<String, Any?>(
                "id" to id, "ok" to false, "aid" to safeAid, "reason" to normalizeReason(reason),
            )
            val text = truncateText(msg, MAX_MSG_CHARS)
            if (text.isNotEmpty()) payload["msg"] = text
            return fitFrame(encode(TYPES.RSS_BODY_RES, payload))
        }
        val realAid = safeAid ?: return null
        val realTitle = truncateCodePoints(title.trim(), MAX_RSS_TITLE_CHARS)
        val realSrc = truncateCodePoints(src.trim(), MAX_RSS_FEED_NAME_CHARS)
        if (realTitle.isEmpty() || realSrc.isEmpty() || rev < 1 || pageCount < 1 || totalChars < 0 || dictVersion < 0) return null
        if (pages.isEmpty() || pages.size > RSS_BATCH_SIZE) return null
        val wirePages = ArrayList<Map<String, Any?>>(pages.size)
        for (pg in pages) {
            if (pg.page < 1 || (pg.enc != RSS_ENC_RAW && pg.enc != RSS_ENC_DICT)) return null
            if (jsonContentBytes(pg.text) > RSS_PAGE_MAX_BYTES) return null
            if (pg.enc == RSS_ENC_RAW && codePointLength(pg.text) > RSS_PAGE_MAX_CHARS) return null
            if (pg.start < 0 || pg.end < pg.start) return null
            wirePages.add(
                linkedMapOf(
                    "page" to pg.page,
                    "enc" to pg.enc,
                    "text" to pg.text,
                    "start" to pg.start,
                    "end" to pg.end,
                ),
            )
        }
        val payload = linkedMapOf<String, Any?>(
            "id" to id, "ok" to true, "aid" to realAid, "title" to realTitle, "src" to realSrc,
            "rev" to rev, "pageCount" to pageCount, "totalChars" to totalChars,
            "truncated" to truncated, "dictVersion" to dictVersion,
            "read" to (normalizeRssReadState(read) ?: "unread"),
            "pages" to wirePages,
        )
        if (isShortTime(pubAt)) payload["pubAt"] = pubAt
        if (resumeOffset > 0) payload["resumeOffset"] = resumeOffset
        return fitFrame(encode(TYPES.RSS_BODY_RES, payload))
    }

    fun validateRssBodyRes(raw: String?): RssBodyResCheck {
        val parsed = parse(raw)
        if (parsed is ParseResult.Failure) return RssBodyResCheck(ok = false, reason = parsed.reason)
        val env = (parsed as ParseResult.Success).msg
        if (env.type != TYPES.RSS_BODY_RES) return RssBodyResCheck(ok = false, reason = PARSE_ERRORS.BAD_TYPE)
        val id = env.id ?: return RssBodyResCheck(ok = false, reason = PARSE_ERRORS.MISSING_ID)
        if (!isValidId(id)) return RssBodyResCheck(ok = false, reason = PARSE_ERRORS.MISSING_ID)
        val obj = env.obj
        val okEl = obj.get("ok")
        if (okEl == null || !okEl.isJsonPrimitive || !okEl.asJsonPrimitive.isBoolean) {
            return RssBodyResCheck(ok = false, reason = REASONS.BAD_REQUEST)
        }
        val aid = normalizeRssId(obj.string("aid")) ?: ""
        if (!okEl.asJsonPrimitive.asBoolean) {
            val reasonRaw = obj.string("reason") ?: return RssBodyResCheck(ok = false, reason = REASONS.BAD_REQUEST)
            return RssBodyResCheck(
                ok = true,
                res = RssBodyRes(
                    env.type, id, false, aid, "", "", "", 0, 0, 0, false, 0, "unread", 0, emptyList(),
                    normalizeReason(reasonRaw), truncateText(obj.string("msg"), MAX_MSG_CHARS),
                ),
            )
        }
        if (aid.isEmpty()) return RssBodyResCheck(ok = false, reason = REASONS.BAD_REQUEST)
        val title = truncateCodePoints((obj.string("title") ?: "").trim(), MAX_RSS_TITLE_CHARS)
        val src = truncateCodePoints((obj.string("src") ?: "").trim(), MAX_RSS_FEED_NAME_CHARS)
        val rev = exactInt(obj.get("rev"), -1) ?: return RssBodyResCheck(ok = false, reason = REASONS.BAD_REQUEST)
        val pageCount = exactInt(obj.get("pageCount"), -1) ?: return RssBodyResCheck(ok = false, reason = REASONS.BAD_REQUEST)
        val totalChars = exactInt(obj.get("totalChars"), -1) ?: return RssBodyResCheck(ok = false, reason = REASONS.BAD_REQUEST)
        val dictVersion = exactInt(obj.get("dictVersion"), -1) ?: return RssBodyResCheck(ok = false, reason = REASONS.BAD_REQUEST)
        if (title.isEmpty() || src.isEmpty() || rev < 1 || pageCount < 1 || totalChars < 0 || dictVersion < 0) {
            return RssBodyResCheck(ok = false, reason = REASONS.BAD_REQUEST)
        }
        val pagesEl = obj.get("pages") ?: return RssBodyResCheck(ok = false, reason = REASONS.BAD_REQUEST)
        if (!pagesEl.isJsonArray) return RssBodyResCheck(ok = false, reason = REASONS.BAD_REQUEST)
        val pages = ArrayList<RssPageSlice>()
        for (el in pagesEl.asJsonArray) {
            if (pages.size >= RSS_BATCH_SIZE) break
            if (!el.isJsonObject) return RssBodyResCheck(ok = false, reason = REASONS.BAD_REQUEST)
            val po = el.asJsonObject
            val page = exactInt(po.get("page"), -1) ?: return RssBodyResCheck(ok = false, reason = REASONS.BAD_REQUEST)
            val enc = (po.string("enc") ?: "").trim()
            val text = po.string("text") ?: return RssBodyResCheck(ok = false, reason = REASONS.BAD_REQUEST)
            val start = exactInt(po.get("start"), -1) ?: return RssBodyResCheck(ok = false, reason = REASONS.BAD_REQUEST)
            val end = exactInt(po.get("end"), -1) ?: return RssBodyResCheck(ok = false, reason = REASONS.BAD_REQUEST)
            if (page < 1 || (enc != RSS_ENC_RAW && enc != RSS_ENC_DICT)) return RssBodyResCheck(ok = false, reason = REASONS.BAD_REQUEST)
            if (jsonContentBytes(text) > RSS_PAGE_MAX_BYTES) return RssBodyResCheck(ok = false, reason = REASONS.BAD_REQUEST)
            if (enc == RSS_ENC_RAW && codePointLength(text) > RSS_PAGE_MAX_CHARS) return RssBodyResCheck(ok = false, reason = REASONS.BAD_REQUEST)
            if (start < 0 || end < start) return RssBodyResCheck(ok = false, reason = REASONS.BAD_REQUEST)
            pages.add(RssPageSlice(page, enc, text, start, end))
        }
        if (pages.isEmpty()) return RssBodyResCheck(ok = false, reason = REASONS.BAD_REQUEST)
        val resumeOffset = (exactInt(obj.get("resumeOffset"), 0) ?: 0).coerceAtLeast(0)
        return RssBodyResCheck(
            ok = true,
            res = RssBodyRes(
                type = env.type, id = id, ok = true, aid = aid, title = title, src = src,
                pubAt = obj.string("pubAt")?.takeIf { isShortTime(it) } ?: "",
                rev = rev, pageCount = pageCount, totalChars = totalChars,
                truncated = obj.boolean("truncated") ?: false,
                dictVersion = dictVersion,
                read = normalizeRssReadState(obj.string("read")) ?: "unread",
                resumeOffset = resumeOffset,
                pages = pages,
            ),
        )
    }

    fun validateRssRead(raw: String?): RssReadCheck {
        val parsed = parse(raw)
        if (parsed is ParseResult.Failure) return RssReadCheck(ok = false, reason = parsed.reason)
        val env = (parsed as ParseResult.Success).msg
        if (env.type != TYPES.RSS_READ) return RssReadCheck(ok = false, reason = PARSE_ERRORS.BAD_TYPE)
        val id = env.id ?: return RssReadCheck(ok = false, reason = PARSE_ERRORS.MISSING_ID)
        if (!isValidId(id)) return RssReadCheck(ok = false, reason = PARSE_ERRORS.MISSING_ID)
        val obj = env.obj
        val aid = normalizeRssId(obj.string("aid")) ?: return RssReadCheck(ok = false, reason = REASONS.BAD_REQUEST)
        val rev = exactInt(obj.get("rev"), -1) ?: return RssReadCheck(ok = false, reason = REASONS.BAD_REQUEST)
        val offset = exactInt(obj.get("offset"), -1) ?: return RssReadCheck(ok = false, reason = REASONS.BAD_REQUEST)
        val status = normalizeRssReadAction(obj.string("status")) ?: return RssReadCheck(ok = false, reason = REASONS.BAD_REQUEST)
        if (rev < 1 || offset < 0) return RssReadCheck(ok = false, reason = REASONS.BAD_REQUEST)
        return RssReadCheck(ok = true, id = id, aid = aid, rev = rev, offset = offset, status = status)
    }

    fun rssReadAckMessage(
        id: String,
        aid: String = "",
        rev: Int = 1,
        offset: Int = 0,
        status: String = "progress",
        ok: Boolean = true,
        reason: String? = null,
        msg: String? = null,
    ): String? {
        if (!isValidId(id)) return null
        val safeAid = normalizeRssId(aid)
        if (!ok) {
            val payload = linkedMapOf<String, Any?>(
                "id" to id, "ok" to false, "aid" to safeAid, "reason" to normalizeReason(reason),
            )
            val text = truncateText(msg, MAX_MSG_CHARS)
            if (text.isNotEmpty()) payload["msg"] = text
            return fitFrame(encode(TYPES.RSS_READ_ACK, payload))
        }
        val realAid = safeAid ?: return null
        val realStatus = normalizeRssReadAction(status) ?: return null
        if (rev < 1 || offset < 0) return null
        return fitFrame(encode(TYPES.RSS_READ_ACK, linkedMapOf("id" to id, "ok" to true, "aid" to realAid, "rev" to rev, "offset" to offset, "status" to realStatus)))
    }

    private fun readHotPlatforms(element: JsonElement?): List<HotPlatform> {
        val out = ArrayList<HotPlatform>()
        if (element == null || !element.isJsonArray) return out
        for (child in element.asJsonArray) {
            if (out.size >= MAX_HOT_PLATFORMS) break
            if (!child.isJsonObject) continue
            val obj = child.asJsonObject
            val id = normalizePlatformId(obj.string("id")) ?: continue
            val name = truncateCodePoints((obj.string("name") ?: "").trim(), MAX_HOT_NAME_CHARS)
            if (name.isEmpty()) continue
            out.add(HotPlatform(id, name))
        }
        return out
    }

    private fun sanitizeHotPlatforms(list: List<HotPlatform>): List<HotPlatform> {
        val out = ArrayList<HotPlatform>()
        for (p in list) {
            if (out.size >= MAX_HOT_PLATFORMS) break
            val id = normalizePlatformId(p.id) ?: continue
            val name = truncateCodePoints(p.name.trim(), MAX_HOT_NAME_CHARS)
            if (name.isEmpty()) continue
            out.add(HotPlatform(id, name))
        }
        return out
    }

    private fun readHotItems(element: JsonElement?): List<HotItem> {
        val out = ArrayList<HotItem>()
        if (element == null || !element.isJsonArray) return out
        for (child in element.asJsonArray) {
            if (out.size >= MAX_HOT_ITEMS) break
            if (!child.isJsonObject) continue
            val obj = child.asJsonObject
            val rank = exactInt(obj.get("rank"), -1) ?: continue
            val title = truncateHotTitle(obj.string("title"))
            if (rank < 1 || title.isEmpty()) continue
            val heat = truncateCodePoints((obj.string("heat") ?: "").trim(), MAX_HOT_HEAT_CHARS)
            val tag = truncateCodePoints((obj.string("tag") ?: "").trim(), MAX_HOT_TAG_CHARS)
            out.add(HotItem(rank, title, heat, tag))
        }
        return out
    }

    private fun sanitizeHotItems(list: List<HotItem>): List<HotItem> {
        val out = ArrayList<HotItem>()
        for (it in list) {
            if (out.size >= MAX_HOT_ITEMS) break
            val title = truncateHotTitle(it.title)
            if (it.rank < 1 || title.isEmpty()) continue
            val heat = truncateCodePoints(it.heat.trim(), MAX_HOT_HEAT_CHARS)
            val tag = truncateCodePoints(it.tag.trim(), MAX_HOT_TAG_CHARS)
            out.add(HotItem(it.rank, title, heat, tag))
        }
        return out
    }

    private fun rssSummaryMap(it: RssArticleSummary): Map<String, Any?>? {
        val aid = normalizeRssId(it.aid) ?: return null
        val fid = normalizeRssId(it.fid) ?: return null
        val title = truncateCodePoints(it.title.trim(), MAX_RSS_TITLE_CHARS)
        if (title.isEmpty()) return null
        val src = truncateCodePoints(it.src.trim(), MAX_RSS_FEED_NAME_CHARS).ifEmpty { fid }
        return linkedMapOf<String, Any?>(
            "aid" to aid,
            "fid" to fid,
            "src" to src,
            "title" to title,
            "pubAt" to (if (isShortTime(it.pubAt)) it.pubAt else null),
            "timeUnknown" to (if (it.timeUnknown) true else null),
            "read" to (normalizeRssReadState(it.read) ?: "unread"),
            "truncated" to (if (it.truncated) true else null),
            "rev" to it.rev.coerceAtLeast(1),
        )
    }

    private fun exactInt(element: JsonElement?, defaultValue: Int): Int? {
        if (element == null || element.isJsonNull) return defaultValue
        if (!element.isJsonPrimitive || !element.asJsonPrimitive.isNumber) return null
        val d = element.asJsonPrimitive.asDouble
        if (!d.isFinite() || Math.floor(d) != d) return null
        return if (d < Int.MIN_VALUE || d > Int.MAX_VALUE) null else d.toInt()
    }

    private fun forceOf(element: JsonElement): Int? {
        if (!element.isJsonPrimitive) return null
        val primitive = element.asJsonPrimitive
        if (primitive.isBoolean) return if (primitive.asBoolean) 1 else 0
        if (!primitive.isNumber) return null
        return when (primitive.asDouble) {
            0.0 -> 0
            1.0 -> 1
            else -> null
        }
    }
}

private fun JsonObject.string(key: String): String? {
    val element = get(key) ?: return null
    if (!element.isJsonPrimitive) return null
    val primitive = element.asJsonPrimitive
    return if (primitive.isString) primitive.asString else null
}

private fun JsonObject.number(key: String): Number? {
    val element = get(key) ?: return null
    if (!element.isJsonPrimitive) return null
    val primitive = element.asJsonPrimitive
    return if (primitive.isNumber) primitive.asNumber else null
}

private fun JsonObject.boolean(key: String): Boolean? {
    val element = get(key) ?: return null
    if (!element.isJsonPrimitive) return null
    val primitive = element.asJsonPrimitive
    return if (primitive.isBoolean) primitive.asBoolean else null
}