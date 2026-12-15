package com.lkjhg.bandbox.feature.feeds

import java.util.Locale

/**
 * 内置股指代码表与自选代码校验。
 *
 * 真源：`docs/new-plan-extracted/Phase-3-信息流详细计划.md` §4.1 与
 * `Phase-3-信息流-API调研附录.md` B.4（两源数值逐项核对过）。
 *
 * 东财 `100.NDX` 的数值等于**纳斯达克综合指数**（与腾讯 `usIXIC` 一致），
 * 不是纳斯达克 100 —— 照表映射，不要改。
 */
object StockUniverse {

    /** 分组顺序即界面顺序。 */
    val GROUPS: List<String> = listOf("cn", "hk", "us", "custom")

    val GROUP_LABELS: Map<String, String> = linkedMapOf(
        "cn" to "A股",
        "hk" to "港股",
        "us" to "美股",
        "custom" to "自选",
    )

    private val CN = listOf(
        StockDef("sh000001", "上证指数", "1.000001", "CN"),
        StockDef("sz399001", "深证成指", "0.399001", "CN"),
        StockDef("sz399006", "创业板指", "0.399006", "CN"),
        StockDef("sh000300", "沪深300", "1.000300", "CN"),
        StockDef("sh000688", "科创50", "1.000688", "CN"),
    )

    private val HK = listOf(
        StockDef("hkHSI", "恒生指数", "100.HSI", "HK"),
        StockDef("hkHSTECH", "恒生科技", "124.HSTECH", "HK"),
    )

    private val US = listOf(
        StockDef("usDJI", "道琼斯", "100.DJIA", "US"),
        StockDef("usIXIC", "纳斯达克", "100.NDX", "US"),
        StockDef("usINX", "标普500", "100.SPX", "US"),
    )

    private val BUILT_IN: Map<String, List<StockDef>> = mapOf(
        "cn" to CN,
        "hk" to HK,
        "us" to US,
    )

    fun isValidGroup(group: String?): Boolean = group != null && GROUPS.contains(group)

    /** 分组对应的内置条目；自选组由 [FeedSettings] 提供代码，这里返回空表。 */
    fun defsFor(group: String): List<StockDef> = BUILT_IN[group].orEmpty()

    /** 自选组代码（已按用户顺序）；字符串本身区分大小写。 */
    fun customDefs(codes: List<String>): List<StockDef> = codes.mapNotNull { code ->
        val normalized = normalizeCustomCode(code) ?: return@mapNotNull null
        StockDef(normalized, normalized, secidOf(normalized), marketTzOf(normalized))
    }

    /** 该分组应发给腾讯的代码列表。 */
    fun codesFor(group: String, customCodes: List<String>): List<String> = when (group) {
        "custom" -> customCodes.mapNotNull { normalizeCustomCode(it) }.distinct().take(FeedProtocol.MAX_STOCK_ITEMS)
        else -> defsFor(group).map { it.code }
    }

    /**
     * 腾讯代码 → 东财 secid（仅 sh / sz / hk 有确定映射）。
     *
     * 美股个股没有确定映射（附录 B.2：`105.` 只验证过个案），返回 null，
     * 因此自选组含美股时不走东财降级。
     */
    fun secidOf(code: String): String? {
        val text = code.trim()
        if (text.length < 3) return null
        val prefix = text.substring(0, 2).lowercase(Locale.US)
        val rest = text.substring(2)
        return when (prefix) {
            "sh" -> if (rest.length == 6 && rest.all { it.isDigit() }) "1.$rest" else null
            "sz" -> if (rest.length == 6 && rest.all { it.isDigit() }) "0.$rest" else null
            "hk" -> if (rest.isNotEmpty() && rest.all { it.isLetterOrDigit() }) "116.$rest" else null
            else -> null
        }
    }

    /** 代码所属市场：CN / HK / US（异常短代码回退 CN，解析层不因坏行崩溃）。 */
    fun marketTzOf(code: String): String {
        val text = code.trim()
        if (text.length < 2) return "CN"
        return when (text.substring(0, 2).lowercase(Locale.US)) {
            "hk" -> "HK"
            "us" -> "US"
            else -> "CN"
        }
    }

    /**
     * 校验并归一化自选代码：
     * - `sh` / `sz` + 6 位数字（指数或个股，前缀统一小写）；
     * - `hk` + 1..10 位字母数字（指数 `hkHSI`、个股 `hk00700`，保留原大小写）；
     * - `us` + 1..10 位字母 / 点（`usAAPL`、`usDJI`，保留原大小写）；
     * - 其他返回 null。
     *
     * 长度上限 32 与协议 `MAX_STOCK_CODE_CHARS` 一致。
     */
    fun normalizeCustomCode(raw: String?): String? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty() || text.length > FeedProtocol.MAX_STOCK_CODE_CHARS) return null
        if (text.length < 3) return null
        val prefix = text.substring(0, 2).lowercase(Locale.US)
        val rest = text.substring(2)
        return when (prefix) {
            "sh", "sz" -> {
                if (rest.length != 6 || !rest.all { it.isDigit() }) null else prefix + rest
            }
            "hk" -> {
                if (rest.length > 10 || !rest.all { it.isLetterOrDigit() }) null else prefix + rest
            }
            "us" -> {
                val ok = rest.length in 1..10 && rest.all { it.isLetterOrDigit() || it == '.' }
                if (!ok) null else prefix + rest
            }
            else -> null
        }
    }

    /** 名称缺失时的兜底展示（内置表）。 */
    fun builtInName(code: String): String? =
        (CN + HK + US).firstOrNull { it.code == code }?.name

    data class StockDef(
        val code: String,
        val name: String,
        val secid: String?,
        val tz: String,
    )
}