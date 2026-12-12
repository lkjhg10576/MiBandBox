package com.lkjhg.bandbox.feature.otp

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import java.net.URLDecoder

/**
 * OTP 账户模型：规范化 / 校验 / otpauth:// 解析与生成 / 合并与增量。
 *
 * 行为对齐 `src/utils/otpAccounts.js` 与插件侧同名文件（键序固定，三态 diff 依赖这一点）。
 * 账户对象只存内存，密钥不落盘、不写日志。
 */

/** 规范化后的账户，键序固定（与 JS `normalizeAccount` 返回顺序一致）。 */
data class Account(
    val id: String,
    val name: String,
    val issuer: String,
    val secret: String,
    val type: String,
    val algorithm: String,
    val digits: Int,
    val period: Int,
    val counter: Long,
    val createdAt: Long,
    val counterModifiedAt: Long,
    val extraParams: Map<String, Any?> = emptyMap(),
) {
    /** 固定键序的 JSON 对象（供稳定序列化与分片预算计量）。 */
    fun toJsonObject(): JsonObject {
        val o = JsonObject()
        o.addProperty("id", id)
        o.addProperty("name", name)
        o.addProperty("issuer", issuer)
        o.addProperty("secret", secret)
        o.addProperty("type", type)
        o.addProperty("algorithm", algorithm)
        o.addProperty("digits", digits)
        o.addProperty("period", period)
        o.addProperty("counter", counter)
        o.addProperty("createdAt", createdAt)
        o.addProperty("counterModifiedAt", counterModifiedAt)
        o.add("extraParams", OtpJson.toJsonElement(extraParams))
        return o
    }

    /** 稳定序列化（键序固定，`JSON.stringify` 对齐）。 */
    fun stableJson(): String = OtpJson.toJsonString(toJsonObject())

    fun deepCopy(): Account = copy(extraParams = LinkedHashMap(extraParams))
}

object OtpAccounts {

    val ALGORITHMS = listOf("SHA1", "SHA256", "SHA512")
    const val NAME_LIMIT = 40
    const val ISSUER_LIMIT = 24

    data class ParseAccountResult(
        val ok: Boolean,
        val account: Account? = null,
        val reason: String? = null,
    )

    data class ValidateResult(
        val ok: Boolean,
        val account: Account? = null,
        val reason: String? = null,
    )

    data class InvalidEntry(val index: Int, val line: String, val reason: String)

    data class ParseTextResult(
        val ok: Boolean,
        val accounts: List<Account>,
        val invalid: List<InvalidEntry>,
        val count: Int,
    )

    /** 与 otp.js 一致的 Base32 规范化（委托 [Totp]）。 */
    fun normalizeBase32(secret: Any?): String = Totp.normalizeBase32(secret)

    /** 与 otp.js 一致的 Base32 解码（委托 [Totp]）。 */
    fun decodeBase32(secret: Any?): Totp.DecodeResult = Totp.decodeBase32(secret)

    /** 生成账户 id：`acc_<ts>_<rand>`（仅用于存储索引与同步合并，不是密钥材料）。 */
    fun makeAccountId(): String {
        val rand = (1..3).joinToString("") { ((10 + kotlin.random.Random.nextInt(26))).toChar().toString() } +
            kotlin.random.Random.nextInt(1000, 9999)
        return "acc_${System.currentTimeMillis()}_$rand"
    }

    // ------------------------------------------------------------------
    // 规范化 / 校验
    // ------------------------------------------------------------------

    /**
     * 安全取整，对齐 JS `Math.floor(Number(v))`，返回 [Long] 以免 Int 饱和
     * （counter / createdAt / counterModifiedAt 可能超过 Int 范围）。
     */
    private fun toLong(v: Any?, def: Long): Long {
        val n = when (v) {
            null -> return def
            is Number -> Math.floor(v.toDouble())
            is Boolean -> if (v) 1.0 else 0.0
            is String -> if (v.isBlank()) 0.0 else v.toDoubleOrNull() ?: return def
            else -> return def
        }
        if (n.isNaN() || n.isInfinite()) return def
        return n.toLong()
    }

    private fun toInt(v: Any?, def: Int): Int = toLong(v, def.toLong()).toInt()

    private fun clampText(v: Any?, limit: Int): String = (v?.toString() ?: "").take(limit)

    private fun normalizeAlgorithmRaw(v: Any?): String {
        val s = (v?.toString() ?: "").uppercase().filter { it in 'A'..'Z' || it in '0'..'9' }
        return if (s in ALGORITHMS) s else "SHA1"
    }

    private fun jsonElementToAny(e: JsonElement?): Any? {
        if (e == null || e.isJsonNull) return null
        if (e.isJsonPrimitive) {
            val p = e.asJsonPrimitive
            return when {
                p.isBoolean -> p.asBoolean
                p.isNumber -> {
                    val s = p.asString
                    if (s.matches(Regex("-?\\d+"))) s.toLong() else s.toDoubleOrNull() ?: s
                }
                else -> p.asString
            }
        }
        if (e.isJsonObject) {
            val m = LinkedHashMap<String, Any?>()
            for ((k, v) in e.asJsonObject.entrySet()) m[k] = jsonElementToAny(v)
            return m
        }
        if (e.isJsonArray) {
            val l = mutableListOf<Any?>()
            for (v in e.asJsonArray) l.add(jsonElementToAny(v))
            return l
        }
        return null
    }

    private fun toParamMap(extraRaw: Any?): Map<String, Any?> {
        val out = LinkedHashMap<String, Any?>()
        when (extraRaw) {
            is JsonObject -> for ((k, v) in extraRaw.entrySet()) out[k] = jsonElementToAny(v)
            is Map<*, *> -> for ((k, v) in extraRaw) if (k is String) out[k] = v
            else -> {}
        }
        return out
    }

    private fun normalize(get: (String) -> Any?, extraRaw: Any?): Account? {
        val id = get("id")?.toString() ?: ""
        if (id.isEmpty()) return null
        val secret = normalizeBase32(get("secret"))
        if (secret.isEmpty()) return null
        val type = if (get("type") == "hotp") "hotp" else "totp"
        val algorithm = normalizeAlgorithmRaw(get("algorithm"))
        val digits = if (toInt(get("digits"), 6) == 8) 8 else 6
        var period = toInt(get("period"), 30)
        if (period < 15 || period > 120) period = 30
        var counter = toLong(get("counter"), 0L)
        if (counter < 0) counter = 0
        var createdAt = toLong(get("createdAt"), 0L)
        if (createdAt <= 0) createdAt = System.currentTimeMillis() / 1000L
        val counterModifiedAt = toLong(get("counterModifiedAt"), 0L)
        return Account(
            id = id,
            name = clampText(get("name"), NAME_LIMIT),
            issuer = clampText(get("issuer"), ISSUER_LIMIT),
            secret = secret,
            type = type,
            algorithm = algorithm,
            digits = digits,
            period = period,
            counter = counter,
            createdAt = createdAt,
            counterModifiedAt = counterModifiedAt,
            extraParams = toParamMap(extraRaw),
        )
    }

    /** 规范化账户（Map 输入）。硬性字段缺失（无 id / 无 secret）返回 null。 */
    fun normalizeAccount(raw: Map<String, Any?>): Account? = normalize({ raw[it] }, raw["extraParams"])

    /** 规范化账户（JSON 对象输入）。 */
    fun normalizeAccount(raw: JsonObject): Account? =
        normalize({ jsonElementToAny(raw.get(it)) }, raw.get("extraParams"))

    /** 严格校验（入库 / 下发前）。 */
    fun validateAccount(raw: Map<String, Any?>): ValidateResult {
        val a = normalizeAccount(raw) ?: return ValidateResult(false, reason = "bad-account")
        val decoded = decodeBase32(a.secret)
        if (!decoded.ok || decoded.bytes.isEmpty()) return ValidateResult(false, reason = "bad-secret")
        return ValidateResult(true, account = a)
    }

    fun validateAccount(raw: JsonObject): ValidateResult {
        val a = normalizeAccount(raw) ?: return ValidateResult(false, reason = "bad-account")
        val decoded = decodeBase32(a.secret)
        if (!decoded.ok || decoded.bytes.isEmpty()) return ValidateResult(false, reason = "bad-secret")
        return ValidateResult(true, account = a)
    }

    /** 新建账户（自动生成 id 与 createdAt）。字段不合法时返回 null。 */
    fun newAccount(fields: Map<String, Any?>): Account? {
        val fid = fields["id"]
        val id = if (fid == null || fid == "") makeAccountId() else fid
        return normalizeAccount(
            linkedMapOf(
                "id" to id,
                "name" to fields["name"],
                "issuer" to fields["issuer"],
                "secret" to fields["secret"],
                "type" to fields["type"],
                "algorithm" to fields["algorithm"],
                "digits" to fields["digits"],
                "period" to fields["period"],
                "counter" to fields["counter"],
                "createdAt" to fields["createdAt"],
                "counterModifiedAt" to 0,
                "extraParams" to fields["extraParams"],
            ),
        )
    }

    // ------------------------------------------------------------------
    // otpauth:// 解析与生成
    // ------------------------------------------------------------------

    /**
     * 等价 `decodeURIComponent`：百分号解码为 UTF-8，但**不**把字面 `+` 当空格。
     * 查询参数需要 `+`→空格时由调用方先替换（对齐 JS `v.replace(/\+/g, ' ')`）。
     */
    private fun decodeUriComponent(s: String): String =
        URLDecoder.decode(s.replace("+", "%2B"), Charsets.UTF_8.name())

    private const val URI_SAFE = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_.!~*'()"

    /** 等价 `encodeURIComponent`（空格 → %20，非 ASCII 按 UTF-8 百分号编码）。 */
    fun encodeURIComponent(s: String): String {
        val bytes = s.toByteArray(Charsets.UTF_8)
        val sb = StringBuilder()
        for (b in bytes) {
            val c = b.toInt() and 0xff
            val ch = c.toChar()
            if (ch in URI_SAFE) {
                sb.append(ch)
            } else {
                sb.append('%')
                sb.append("0123456789ABCDEF"[c ushr 4])
                sb.append("0123456789ABCDEF"[c and 0x0f])
            }
        }
        return sb.toString()
    }

    /** 解析单条 otpauth:// URI。 */
    fun parseOtpauthUri(uri: String): ParseAccountResult {
        val text = uri.trim()
            .replace("\\/", "/")
            .replace(Regex("&amp;", RegexOption.IGNORE_CASE), "&")
        if (!Regex("^otpauth://", RegexOption.IGNORE_CASE).containsMatchIn(text)) {
            return ParseAccountResult(false, reason = "bad-account")
        }
        val rest = text.substring("otpauth://".length)
        val qIdx = rest.indexOf('?')
        val pathPart = if (qIdx >= 0) rest.substring(0, qIdx) else rest
        val queryPart = if (qIdx >= 0) rest.substring(qIdx + 1) else ""
        val slash = pathPart.indexOf('/')
        val type = (if (slash >= 0) pathPart.substring(0, slash) else pathPart).lowercase()
        val labelRaw = if (slash >= 0) pathPart.substring(slash + 1) else ""
        if (type != "totp" && type != "hotp") return ParseAccountResult(false, reason = "bad-account")

        val params = LinkedHashMap<String, String>()
        if (queryPart.isNotEmpty()) {
            for (pair in queryPart.split("&")) {
                if (pair.isEmpty()) continue
                val eq = pair.indexOf('=')
                val k = (if (eq >= 0) pair.substring(0, eq) else pair).lowercase()
                var v = if (eq >= 0) pair.substring(eq + 1) else ""
                v = try {
                    decodeUriComponent(v.replace("+", " "))
                } catch (e: Exception) {
                    v
                }
                if (k.isNotEmpty()) params[k] = v
            }
        }

        var label = labelRaw
        try {
            label = decodeUriComponent(labelRaw)
        } catch (e: Exception) {
            // 非法编码：用原文
        }
        var name = label
        var issuerFromLabel = ""
        val colon = label.indexOf(':')
        if (colon > 0) {
            issuerFromLabel = label.substring(0, colon).trim()
            name = label.substring(colon + 1).trim()
        }

        val secret = normalizeBase32(params["secret"])
        if (secret.isEmpty()) return ParseAccountResult(false, reason = "bad-secret")
        if (!decodeBase32(secret).ok) return ParseAccountResult(false, reason = "bad-secret")

        val digitsParam = params["digits"]
        if (digitsParam != null && digitsParam != "" && digitsParam != "6" && digitsParam != "8") {
            return ParseAccountResult(false, reason = "bad-account")
        }
        val digits = if (digitsParam == "8") 8 else 6

        if (type == "totp") {
            val p = params["period"]
            if (p != null && p != "") {
                val v = toInt(p, 0)
                if (v < 15 || v > 120) return ParseAccountResult(false, reason = "bad-account")
            }
        }
        if (type == "hotp") {
            val c = params["counter"]
            if (c != null && c != "" && toInt(c, -1) < 0) {
                return ParseAccountResult(false, reason = "bad-account")
            }
        }

        val ip = params["issuer"]
        val issuer = (if (ip.isNullOrEmpty()) issuerFromLabel else ip).trim()
        val known = setOf("secret", "issuer", "algorithm", "digits", "period", "counter")
        val extra = LinkedHashMap<String, Any?>()
        for ((k, v) in params) if (k !in known) extra[k] = v

        val account = normalizeAccount(
            linkedMapOf(
                "id" to makeAccountId(),
                "name" to name,
                "issuer" to issuer,
                "secret" to secret,
                "type" to type,
                "algorithm" to (params["algorithm"] ?: "SHA1"),
                "digits" to digits,
                "period" to params["period"],
                "counter" to params["counter"],
                "extraParams" to extra,
            ),
        ) ?: return ParseAccountResult(false, reason = "bad-secret")
        return ParseAccountResult(true, account)
    }

    /** 解析一段批量粘贴文本（可含多条 URI、多行、混合空白分隔）。 */
    fun parseOtpauthText(text: String): ParseTextResult {
        val accounts = mutableListOf<Account>()
        val invalid = mutableListOf<InvalidEntry>()
        val tokens = text.split(Regex("\\s+"))
        for ((i, token) in tokens.withIndex()) {
            if (token.isEmpty()) continue
            if (Regex("^otpauth://", RegexOption.IGNORE_CASE).containsMatchIn(token)) {
                val r = parseOtpauthUri(token)
                if (r.ok && r.account != null) {
                    accounts.add(r.account)
                } else {
                    invalid.add(InvalidEntry(i, token, r.reason ?: "bad-account"))
                }
            } else {
                invalid.add(InvalidEntry(i, token, "bad-account"))
            }
        }
        return ParseTextResult(invalid.isEmpty(), accounts, invalid, accounts.size)
    }

    /** 生成 otpauth:// URI（与 Google Authenticator 导出格式兼容）。 */
    fun buildOtpauthUri(account: Account?): String {
        val a = account ?: return ""
        if (a.secret.isEmpty()) return ""
        val label = if (a.issuer.isNotEmpty()) "${a.issuer}:${a.name}" else a.name
        val sb = StringBuilder("otpauth://${a.type}/${encodeURIComponent(label)}?secret=${a.secret}")
        if (a.issuer.isNotEmpty()) sb.append("&issuer=").append(encodeURIComponent(a.issuer))
        if (a.algorithm != "SHA1") sb.append("&algorithm=").append(a.algorithm)
        if (a.digits != 6) sb.append("&digits=").append(a.digits)
        if (a.type == "totp" && a.period != 30) sb.append("&period=").append(a.period)
        if (a.type == "hotp") sb.append("&counter=").append(a.counter)
        return sb.toString()
    }

    /** 全量导出：多行 otpauth:// URI 文本（空列表返回空串）。 */
    fun exportAllAsUris(accounts: List<Account>): String =
        accounts.map { buildOtpauthUri(it) }.filter { it.isNotEmpty() }.joinToString("\n")

    // ------------------------------------------------------------------
    // 合并与增量
    // ------------------------------------------------------------------

    /** 按 id 合并：incoming 覆盖 existing 中同 id 项（保持原位置），新项追加到尾部。 */
    fun upsertAccounts(existing: List<Account>, incoming: List<Account>): List<Account> {
        val result = existing.toMutableList()
        for (n in incoming) {
            val idx = result.indexOfFirst { it.id == n.id }
            if (idx >= 0) result[idx] = n else result.add(n)
        }
        return result
    }

    /** 增量合并：先删 removeIds，再应用 upsert。 */
    fun mergeDelta(existing: List<Account>, upsert: List<Account>, removeIds: List<String>): List<Account> {
        val removeSet = removeIds.map { it.toString() }.toSet()
        val list = existing.filter { it.id !in removeSet }
        return upsertAccounts(list, upsert)
    }

    /** 判断两个账户是否指向同一凭据（issuer + name + type + secret 一致）。 */
    fun sameAccountCore(a: Account?, b: Account?): Boolean {
        if (a == null || b == null) return false
        return a.secret == b.secret && a.issuer == b.issuer && a.name == b.name && a.type == b.type
    }
}
