package com.lkjhg.bandbox.feature.feeds

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlin.math.abs

/**
 * 一条解析后的行情（两个上游共用）。
 *
 * [pct] 已按协议归一化为「带符号、两位小数、不带 %」；
 * [price] 保留源精度（A 股 2 位、港股 3 位、美股 2 位）。
 */
data class StockQuote(
    val code: String,
    val name: String,
    val price: String,
    val pct: String,
    val quoteEpochMillis: Long,
    val tz: String,
    /** 今日涨跌额（保留源精度，含符号），用于手环详情页精确计算今日盈亏。 */
    val change: String = "",
)

/** 解析结果：有效行 + 被丢弃行数（供诊断日志，不下发）。 */
data class StockParseOutcome(
    val quotes: List<StockQuote>,
    val skipped: Int,
)

/**
 * 腾讯财经 `qt.gtimg.cn` 报文解析（GBK 已由 HttpClient 解码成字符串）。
 *
 * - 按 `;` 分行、按 `~` 拆字段并**保留空字段**（不能用会吞空位的 `split`）；
 * - 代码区分大小写：按返回行 `v_<code>` 回填，不按请求顺序；
 * - 字段 `[1]` 名称 / `[2]` 代码 / `[3]` 现价 / `[4]` 昨收 / `[30]` 行情时间 /
 *   `[31]` 涨跌额 / `[32]` 涨跌幅；
 * - 一致性校验（阈值 0.02 元 / 0.05 个百分点）不过的行整条丢弃。
 */
object TencentQuoteParser {

    /** 至少包含到下标 32 的字段；实测 A 股 88 / 港股 78 / 美股 73。 */
    const val MIN_FIELDS = 35

    const val PRICE_TOLERANCE = 0.02
    const val PCT_TOLERANCE = 0.05

    /** 浮点边界容差：阈值本身（恰好 0.02 / 0.05）必须通过。 */
    const val EPSILON = 1e-9

    fun parse(body: String, expectedCodes: Set<String>? = null): StockParseOutcome {
        val quotes = ArrayList<StockQuote>()
        var skipped = 0
        for (match in ROW_PATTERN.findAll(body)) {
            val code = match.groupValues[1]
            if (expectedCodes != null && !expectedCodes.contains(code)) {
                skipped++
                continue
            }
            val quote = parseRow(code, match.groupValues[2])
            if (quote == null) {
                skipped++
            } else {
                quotes.add(quote)
            }
        }
        return StockParseOutcome(quotes, skipped)
    }

    /** 解析单行 `v_<code>="..."` 的 payload；非法返回 null。 */
    fun parseRow(code: String, payload: String, tz: String = StockUniverse.marketTzOf(code)): StockQuote? {
        val fields = splitFields(payload)
        if (fields.size < MIN_FIELDS) return null

        val name = fields[1].trim()
        if (name.isEmpty()) return null

        val priceRaw = fields[3].trim()
        val prevRaw = fields[4].trim()
        val changeRaw = fields[31].trim()
        val pctRaw = fields[32].trim()
        if (!FeedProtocol.isNumericText(priceRaw) ||
            !FeedProtocol.isNumericText(prevRaw) ||
            !FeedProtocol.isNumericText(changeRaw) ||
            !FeedProtocol.isNumericText(pctRaw)
        ) {
            return null
        }
        val price = priceRaw.toDoubleOrNull() ?: return null
        val prev = prevRaw.toDoubleOrNull() ?: return null
        val change = changeRaw.toDoubleOrNull() ?: return null
        val pct = pctRaw.toDoubleOrNull() ?: return null
        if (!passesConsistency(price, prev, change, pct)) return null

        val quoteAt = FeedTime.parseTencentQuoteTime(fields[30], tz) ?: return null
        val normalizedPct = FeedProtocol.normalizePct(pctRaw)
        if (normalizedPct.isEmpty()) return null
        return StockQuote(
            code = code,
            name = name,
            price = priceRaw,
            pct = normalizedPct,
            quoteEpochMillis = quoteAt,
            tz = tz,
            change = changeRaw,
        )
    }

    /**
     * 一致性校验：
     * - `现价 − 昨收 ≈ 涨跌额`（±0.02）；
     * - `涨跌额 ÷ 昨收 × 100 ≈ 涨跌幅`（±0.05 个百分点；昨收为 0 时跳过除法）。
     */
    fun passesConsistency(price: Double, prevClose: Double, change: Double, pct: Double): Boolean {
        if (!price.isFinite() || !prevClose.isFinite() || !change.isFinite() || !pct.isFinite()) return false
        if (abs(price - prevClose - change) > PRICE_TOLERANCE + EPSILON) return false
        if (prevClose != 0.0) {
            val derived = change / prevClose * 100.0
            if (abs(derived - pct) > PCT_TOLERANCE + EPSILON) return false
        }
        return true
    }

    /** 按 `~` 拆分并保留头尾空字段。 */
    fun splitFields(text: String): List<String> {
        val out = ArrayList<String>()
        var start = 0
        var index = 0
        while (index <= text.length) {
            if (index == text.length || text[index] == '~') {
                out.add(text.substring(start, index))
                start = index + 1
            }
            index++
        }
        return out
    }

    private val ROW_PATTERN = Regex("v_([A-Za-z0-9_.]+)=\"([^\"]*)\"")
}

/**
 * 东方财富 `push2.eastmoney.com` 解析。
 *
 * `f2` 现价 / `f3` 涨跌幅 / `f4` 涨跌额 / `f12` 代码 / `f13` 市场号 /
 * `f14` 名称 / `f18` 昨收 / `f124` Unix 秒；`data` 为 null 或 diff 为空即失败。
 * 回填按 `f13.f12` 反查请求的 secid → 腾讯代码，不按数组顺序。
 */
object EastMoneyQuoteParser {

    fun parse(body: String, defsBySecid: Map<String, StockUniverse.StockDef>): StockParseOutcome {
        val root: JsonElement = try {
            JsonParser.parseString(body)
        } catch (_: Exception) {
            return StockParseOutcome(emptyList(), 1)
        }
        if (!root.isJsonObject) return StockParseOutcome(emptyList(), 1)
        val obj = root.asJsonObject
        val rc = obj.number("rc")
        if (rc != null && rc.toInt() != 0) return StockParseOutcome(emptyList(), 1)
        val data = obj.get("data")
        if (data == null || !data.isJsonObject) return StockParseOutcome(emptyList(), 1)
        val diff = data.asJsonObject.get("diff")
        if (diff == null || !diff.isJsonArray) return StockParseOutcome(emptyList(), 1)

        val quotes = ArrayList<StockQuote>()
        var skipped = 0
        for (child in diff.asJsonArray) {
            if (!child.isJsonObject) {
                skipped++
                continue
            }
            val quote = parseItem(child.asJsonObject, defsBySecid)
            if (quote == null) skipped++ else quotes.add(quote)
        }
        return StockParseOutcome(quotes, skipped)
    }

    private fun parseItem(obj: JsonObject, defsBySecid: Map<String, StockUniverse.StockDef>): StockQuote? {
        val codeField = obj.text("f12")
        val marketField = obj.text("f13")
        if (codeField.isNullOrEmpty() || marketField.isNullOrEmpty()) return null
        val def = defsBySecid["$marketField.$codeField"] ?: return null

        val priceRaw = obj.text("f2")
        val prevRaw = obj.text("f18")
        val changeRaw = obj.text("f4")
        val pctRaw = obj.text("f3")
        if (!FeedProtocol.isNumericText(priceRaw) ||
            !FeedProtocol.isNumericText(prevRaw) ||
            !FeedProtocol.isNumericText(changeRaw) ||
            !FeedProtocol.isNumericText(pctRaw)
        ) {
            return null
        }
        val price = priceRaw!!.toDoubleOrNull() ?: return null
        val prev = prevRaw!!.toDoubleOrNull() ?: return null
        val change = changeRaw!!.toDoubleOrNull() ?: return null
        val pct = pctRaw!!.toDoubleOrNull() ?: return null
        if (!TencentQuoteParser.passesConsistency(price, prev, change, pct)) return null

        val epoch = FeedTime.fromUnixSeconds(obj.number("f124")?.toLong()) ?: return null
        val normalizedPct = FeedProtocol.normalizePct(pctRaw)
        if (normalizedPct.isEmpty()) return null
        val name = obj.text("f14")?.trim().orEmpty().ifEmpty { def.name }
        return StockQuote(
            code = def.code,
            name = name,
            price = priceRaw,
            pct = normalizedPct,
            quoteEpochMillis = epoch,
            tz = def.tz,
            change = changeRaw,
        )
    }
}

private fun JsonObject.text(key: String): String? {
    val element = get(key) ?: return null
    if (!element.isJsonPrimitive) return null
    val primitive = element.asJsonPrimitive
    return when {
        primitive.isString -> primitive.asString
        primitive.isNumber -> primitive.asString
        else -> null
    }
}

private fun JsonObject.number(key: String): Number? {
    val element = get(key) ?: return null
    if (!element.isJsonPrimitive || !element.asJsonPrimitive.isNumber) return null
    return element.asJsonPrimitive.asNumber
}