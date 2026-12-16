package com.lkjhg.bandbox.feature.feeds

import com.google.gson.JsonElement
import com.google.gson.JsonParser
import java.util.Locale

/**
 * 一条股票搜索结果（手机端自选搜索用，不下发手环）。
 *
 * [code] 已归一化为腾讯行情可识别的自选代码（`sh600519` / `hk00700` / `usAAPL`），
 * 必须能通过 [StockUniverse.normalizeCustomCode] 校验。
 * [market] 取 `CN` / `HK` / `US`，[kind] 是展示用类型（A股 / 港股 / 美股 / 指数 / ETF / LOF / REIT / 基金）。
 */
data class StockSearchItem(
    val code: String,
    val name: String,
    val market: String,
    val kind: String,
)

/**
 * 股票搜索解析与代码转换（腾讯 smartbox 主源 + 东方财富 suggest 备源）。
 *
 * 纯函数、无状态、无 Android 依赖，JVM 单测直接覆盖。
 *
 * 代码转换要点（实测，改前先复核）：
 * - smartbox `hk~00700` → `hk00700`；港股数字代码不足 5 位左补 0（`hk0700` 腾讯查不到）；
 *   字母指数代码（`HSI` / `HSTECH`）保留并转大写；
 * - smartbox `us~aapl.oq` / `brk.b.n` / `spy.am` / `tcehy.ps` → 去掉末尾交易所后缀再转大写
 *   （腾讯行情区分大小写且不接受后缀：`usAAPL` 可查，`usaapl` / `usAAPL.OQ` 不可查）；
 * - smartbox 结果里的场外基金（`jj`）、窝轮牛熊证（`QZ`）等不可用腾讯行情查询，过滤掉；
 * - 东财 `QuoteID`：`1.` 沪 / `0.` 深 / `116.` 港股 / `105.`·`106.`·`107.` 美股 / `100.`·`124.` 指数；
 *   美股 `BRK_A` 需把下划线还原成点（`usBRK.A`）；
 *   东财 `100.NDX` 是纳斯达克综合（对齐腾讯 `usIXIC`，不是纳斯达克 100）。
 */
object StockSearchParsers {

    /** 搜索关键词上限（防止异常长输入撑爆 URL）。 */
    const val MAX_QUERY_CHARS = 32

    /** 搜索结果展示名上限。 */
    const val MAX_NAME_CHARS = 24

    private val HINT_PATTERN = Regex("v_hint=\"([^\"]*)\"")

    /** 美股代码末尾的交易所后缀（smartbox 格式 `<ticker>.<exchange>`）。 */
    private val US_EXCHANGE_SUFFIXES = setOf("oq", "n", "am", "ps", "nq")

    /** 东财指数 QuoteID → 腾讯代码（与 `StockUniverse` 内置表口径一致）。 */
    private val EASTMONEY_INDEX_CODES = mapOf(
        "100.HSI" to "hkHSI",
        "100.HSCEI" to "hkHSCEI",
        "124.HSTECH" to "hkHSTECH",
        "100.DJIA" to "usDJI",
        "100.NDX" to "usIXIC",
        "100.SPX" to "usINX",
    )

    /** 东财允许的证券分类（其余如 Bond / BK / NEEQ / XETR / LSE / OTCBB 一律过滤）。 */
    private val EASTMONEY_CLASSIFIES = mapOf(
        "AStock" to "A股",
        "HK" to "港股",
        "UsStock" to "美股",
        "Index" to "指数",
        "Fund" to "基金",
    )

    // ------------------------------------------------------------------
    // 腾讯 smartbox
    // ------------------------------------------------------------------

    /**
     * 解析 smartbox `v_hint="..."` 报文。
     *
     * 返回 null 表示报文无法识别（既不是合法 hint 也不是 `N` 空结果），
     * 返回空表表示合法但无结果。
     */
    fun parseSmartbox(body: String, limit: Int = 8): List<StockSearchItem>? {
        val match = HINT_PATTERN.find(body) ?: return null
        val content = decodeUnicodeEscapes(match.groupValues[1]).trim()
        if (content.isEmpty() || content == "N") return emptyList()
        val items = ArrayList<StockSearchItem>()
        for (raw in content.split('^')) {
            if (raw.isBlank()) continue
            val item = parseSmartboxEntry(raw) ?: continue
            items.add(item)
            if (items.size >= limit * 2) break
        }
        return dedupe(items).take(limit)
    }

    private fun parseSmartboxEntry(raw: String): StockSearchItem? {
        val fields = raw.split('~')
        if (fields.size < 3) return null
        val market = fields[0].trim()
        val symbol = fields[1].trim()
        val name = truncateName(fields[2])
        if (name.isEmpty()) return null
        val type = fields.getOrNull(4)?.trim().orEmpty()
        if (!isSupportedSmartboxType(type)) return null
        val code = codeFromSmartbox(market, symbol) ?: return null
        return StockSearchItem(
            code = code,
            name = name,
            market = StockUniverse.marketTzOf(code),
            kind = smartboxKindLabel(market, type),
        )
    }

    /** smartbox 市场前缀 + 代码 → 腾讯自选代码；不支持的市场 / 格式返回 null。 */
    fun codeFromSmartbox(market: String, symbol: String): String? {
        val m = market.trim().lowercase(Locale.US)
        val s = symbol.trim()
        if (s.isEmpty()) return null
        return when (m) {
            "sh", "sz" -> {
                if (s.length == 6 && s.all { it.isDigit() }) m + s else null
            }
            "hk" -> {
                when {
                    s.all { it.isDigit() } -> if (s.length in 1..5) "hk" + s.padStart(5, '0') else null
                    s.length in 1..10 && s.all { it.isLetterOrDigit() } -> {
                        val upper = s.uppercase(Locale.US)
                        StockUniverse.normalizeCustomCode("hk$upper")
                    }
                    else -> null
                }
            }
            "us" -> {
                val ticker = stripUsExchangeSuffix(s).uppercase(Locale.US)
                if (ticker.isEmpty()) null else StockUniverse.normalizeCustomCode("us$ticker")
            }
            else -> null
        }
    }

    /** 去掉 smartbox 美股代码末尾的交易所后缀（`aapl.oq` → `aapl`，`brk.b.n` → `brk.b`）。 */
    fun stripUsExchangeSuffix(symbol: String): String {
        val parts = symbol.split('.')
        if (parts.size >= 2 && parts.last().lowercase(Locale.US) in US_EXCHANGE_SUFFIXES) {
            return parts.dropLast(1).joinToString(".")
        }
        return symbol
    }

    private fun isSupportedSmartboxType(type: String): Boolean {
        val t = type.trim().uppercase(Locale.US)
        if (t.isEmpty()) return true
        return when {
            t.startsWith("QZ") -> false // 窝轮 / 牛熊证
            t.startsWith("KJ") -> false // 场外基金
            t.startsWith("GP") -> true // 股票（A 股 / 港股 / 美股，含科创 / B 股）
            t == "ZS" -> true // 指数
            t == "ETF" || t.startsWith("QDII-ETF") -> true
            t == "LOF" || t.startsWith("QDII-LOF") -> true
            t == "FJ" -> true // REIT
            else -> false
        }
    }

    private fun smartboxKindLabel(market: String, type: String): String {
        val m = market.trim().lowercase(Locale.US)
        val t = type.trim().uppercase(Locale.US)
        return when {
            t == "ZS" -> "指数"
            t == "ETF" || t.startsWith("QDII-ETF") -> "ETF"
            t == "LOF" || t.startsWith("QDII-LOF") -> "LOF"
            t == "FJ" -> "REIT"
            m == "sh" || m == "sz" -> "A股"
            m == "hk" -> "港股"
            m == "us" -> "美股"
            else -> ""
        }
    }

    // ------------------------------------------------------------------
    // 东方财富 suggest
    // ------------------------------------------------------------------

    /**
     * 解析东财 `searchapi.eastmoney.com/api/suggest/get` JSON 报文。
     *
     * 返回 null 表示报文无法解析，空表表示合法但无结果。
     */
    fun parseEastMoney(body: String, limit: Int = 8): List<StockSearchItem>? {
        val root: JsonElement = try {
            JsonParser.parseString(body)
        } catch (_: Exception) {
            return null
        }
        if (!root.isJsonObject) return null
        val table = root.asJsonObject.get("QuotationCodeTable") ?: return null
        if (!table.isJsonObject) return null
        val data = table.asJsonObject.get("Data") ?: return emptyList()
        if (!data.isJsonArray) return emptyList()

        val items = ArrayList<StockSearchItem>()
        for (child in data.asJsonArray) {
            if (!child.isJsonObject) continue
            val obj = child.asJsonObject
            val item = parseEastMoneyEntry(obj) ?: continue
            items.add(item)
            if (items.size >= limit * 2) break
        }
        return dedupe(items).take(limit)
    }

    private fun parseEastMoneyEntry(obj: com.google.gson.JsonObject): StockSearchItem? {
        val classify = obj.jsonText("Classify").orEmpty()
        val kind = EASTMONEY_CLASSIFIES[classify] ?: return null
        val code = obj.jsonText("Code").orEmpty().trim()
        val name = truncateName(obj.jsonText("Name").orEmpty())
        if (code.isEmpty() || name.isEmpty()) return null
        val quoteId = obj.jsonText("QuoteID").orEmpty().trim()
        val tencentCode = codeFromEastMoneyQuoteId(quoteId, code) ?: return null
        return StockSearchItem(
            code = tencentCode,
            name = name,
            market = StockUniverse.marketTzOf(tencentCode),
            kind = kind,
        )
    }

    /** 东财 `QuoteID` → 腾讯自选代码；不支持的市场 / 格式返回 null。 */
    fun codeFromEastMoneyQuoteId(quoteId: String, code: String): String? {
        val dot = quoteId.indexOf('.')
        if (dot <= 0 || dot >= quoteId.length - 1) return null
        val market = quoteId.substring(0, dot)
        val symbol = quoteId.substring(dot + 1)
        return when (market) {
            "1" -> if (symbol.length == 6 && symbol.all { it.isDigit() }) "sh$symbol" else null
            "0" -> if (symbol.length == 6 && symbol.all { it.isDigit() }) "sz$symbol" else null
            "116" -> {
                if (symbol.all { it.isDigit() } && symbol.length in 1..5) {
                    "hk" + symbol.padStart(5, '0')
                } else {
                    StockUniverse.normalizeCustomCode("hk" + symbol.uppercase(Locale.US))
                }
            }
            "105", "106", "107" -> {
                val ticker = symbol.replace('_', '.').uppercase(Locale.US)
                StockUniverse.normalizeCustomCode("us$ticker")
            }
            "100", "124" -> EASTMONEY_INDEX_CODES[quoteId]
            else -> null
        }
    }

    // ------------------------------------------------------------------
    // 通用
    // ------------------------------------------------------------------

    /** 按相关性重排：代码精确匹配 > 名称精确匹配 > 代码前缀 > 名称前缀，其余保持源顺序。 */
    fun rank(items: List<StockSearchItem>, query: String): List<StockSearchItem> {
        val q = query.trim().lowercase(Locale.US)
        if (q.isEmpty()) return items
        return items.withIndex().sortedWith(
            compareBy({ relevance(it.value, q) }, { it.index }),
        ).map { it.value }
    }

    private fun relevance(item: StockSearchItem, q: String): Int {
        val code = item.code.lowercase(Locale.US)
        val suffix = when {
            code.startsWith("sh") || code.startsWith("sz") || code.startsWith("hk") -> code.substring(2)
            code.startsWith("us") -> code.substring(2)
            else -> code
        }
        val name = item.name.lowercase(Locale.US)
        return when {
            code == q || suffix == q -> 0
            name == q -> 1
            code.startsWith(q) || suffix.startsWith(q) -> 2
            name.startsWith(q) -> 3
            name.contains(q) -> 4
            else -> 5
        }
    }

    /** 解码 `\uXXXX` 转义（smartbox 中文名是 JSON 风格转义）。 */
    fun decodeUnicodeEscapes(text: String): String {
        if (!text.contains("\\u")) return text
        val sb = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '\\' && i + 5 < text.length && text[i + 1] == 'u') {
                val hex = text.substring(i + 2, i + 6)
                val code = hex.toIntOrNull(16)
                if (code != null) {
                    sb.append(code.toChar())
                    i += 6
                    continue
                }
            }
            sb.append(c)
            i++
        }
        return sb.toString()
    }

    private fun truncateName(raw: String?): String {
        val text = raw?.trim().orEmpty()
        return if (text.length <= MAX_NAME_CHARS) text else text.substring(0, MAX_NAME_CHARS)
    }

    private fun dedupe(items: List<StockSearchItem>): List<StockSearchItem> {
        val seen = HashSet<String>()
        val out = ArrayList<StockSearchItem>()
        for (item in items) {
            if (seen.add(item.code)) out.add(item)
        }
        return out
    }
}

private fun com.google.gson.JsonObject.jsonText(key: String): String? {
    val element = get(key) ?: return null
    if (!element.isJsonPrimitive) return null
    val primitive = element.asJsonPrimitive
    return when {
        primitive.isString -> primitive.asString
        primitive.isNumber -> primitive.asString
        else -> null
    }
}
