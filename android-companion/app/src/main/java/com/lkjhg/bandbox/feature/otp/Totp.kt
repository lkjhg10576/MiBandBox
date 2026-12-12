package com.lkjhg.bandbox.feature.otp

import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * TOTP / HOTP 纯逻辑内核（RFC 4226 / RFC 6238）。
 *
 * 与手环端 `src/utils/otp.js`、插件端 `plugin/bandbox-helper/src/otp.js` 行为对齐：
 * - Base32 规范化 / 解码（RFC 4648，长度 %8 ∈ {1,3,6} 非法）；
 * - 动态截断、计数器 8 字节大端、位数 / 周期夹取；
 * - `totpCounter` 的剩余秒数口径。
 *
 * 差异（按本阶段任务要求）：底层 HMAC 提供 SHA1 / SHA256 / SHA512 三种（JDK `javax.crypto`），
 * 因此 [generateTotp] / [generateHotp] 能直接复现 RFC 6238 的三套向量；
 * 而账户级入口 [resolveOtpState] 仍按手环端 M1 口径只放行 SHA1，
 * SHA256 / SHA512 返回 `unsupported-algorithm`（账户字段保留、同步不受影响）。
 *
 * 密钥只作为局部变量参与计算，不落盘、不写日志。
 */
object Totp {

    const val B32 = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"

    const val REASON_INVALID_SECRET = "invalid-secret"
    const val REASON_UNSUPPORTED = "unsupported-algorithm"
    const val REASON_INVALID_ACCOUNT = "invalid-account"

    val ALGORITHMS = listOf("SHA1", "SHA256", "SHA512")

    data class DecodeResult(
        val ok: Boolean,
        val bytes: ByteArray = ByteArray(0),
        val reason: String? = null,
    )

    data class CodeResult(val ok: Boolean, val code: String = "", val reason: String? = null)

    data class TotpResult(
        val ok: Boolean,
        val code: String = "",
        val remaining: Int = 0,
        val counter: Long = 0,
        val period: Int = 30,
        val digits: Int = 6,
        val reason: String? = null,
    )

    data class OtpState(
        val ok: Boolean,
        val code: String = "",
        val remaining: Int = 0,
        val counter: Long = 0,
        val period: Int = 30,
        val digits: Int = 6,
        val reason: String? = null,
    )

    data class CounterState(
        val counter: Long,
        val remaining: Int,
        val period: Int,
        val time: Long,
    )

    /**
     * 规范化 Base32：大写，仅保留字母表字符（剔除空格 / 连字符 / `=` padding 与 `1` 等）。
     */
    fun normalizeBase32(secret: Any?): String {
        val s = secret?.toString() ?: ""
        val sb = StringBuilder(s.length)
        for (ch in s.uppercase()) {
            if (ch in B32) sb.append(ch)
        }
        return sb.toString()
    }

    /**
     * Base32 解码。长度 %8 ∈ {1,3,6} 非法；{0,2,4,5,7} 合法（尾部位按标准丢弃）。
     */
    fun decodeBase32(secret: Any?): DecodeResult {
        val clean = normalizeBase32(secret)
        if (clean.isEmpty()) return DecodeResult(false, reason = REASON_INVALID_SECRET)
        val mod = clean.length % 8
        if (mod == 1 || mod == 3 || mod == 6) {
            return DecodeResult(false, reason = REASON_INVALID_SECRET)
        }
        val out = mutableListOf<Byte>()
        var bits = 0
        var value = 0
        for (ch in clean) {
            value = ((value shl 5) or B32.indexOf(ch)) and 0xffff
            bits += 5
            if (bits >= 8) {
                bits -= 8
                out.add(((value ushr bits) and 0xff).toByte())
            }
        }
        return DecodeResult(true, out.toByteArray())
    }

    /** 计数器 → 8 字节大端（RFC 4226 5.2）。 */
    fun counterToBytes(counter: Long): ByteArray {
        var c = counter
        if (c < 0) c = 0
        val hi = (c ushr 32).toInt()
        val lo = (c and 0xffffffffL).toInt()
        return byteArrayOf(
            ((hi ushr 24) and 0xff).toByte(),
            ((hi ushr 16) and 0xff).toByte(),
            ((hi ushr 8) and 0xff).toByte(),
            (hi and 0xff).toByte(),
            ((lo ushr 24) and 0xff).toByte(),
            ((lo ushr 16) and 0xff).toByte(),
            ((lo ushr 8) and 0xff).toByte(),
            (lo and 0xff).toByte(),
        )
    }

    /** SHA-1 摘要（暴露供 RFC 向量单测）。 */
    fun sha1(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-1").digest(data)

    /** HMAC（SHA1 / SHA256 / SHA512），JDK 标准库实现。 */
    fun hmac(algorithm: String, key: ByteArray, message: ByteArray): ByteArray {
        val jca = when (algorithm) {
            "SHA1" -> "HmacSHA1"
            "SHA256" -> "HmacSHA256"
            "SHA512" -> "HmacSHA512"
            else -> throw IllegalArgumentException("unsupported algorithm: $algorithm")
        }
        val mac = Mac.getInstance(jca)
        mac.init(SecretKeySpec(key, jca))
        return mac.doFinal(message)
    }

    /**
     * 动态截断（RFC 4226 5.3），返回 31 位非负整数。
     * 偏移取 **MAC 最后一个字节** 的低 4 位：SHA-1 时即 `mac[19]`（与 JS 一致），
     * SHA-256 / SHA-512 时必须取 `mac[31]` / `mac[63]`，否则截断位置错误。
     */
    fun dynamicTruncate(mac: ByteArray): Int {
        if (mac.isEmpty()) return 0
        val off = mac[mac.size - 1].toInt() and 0x0f
        return ((mac[off].toInt() and 0x7f) shl 24) or
            ((mac[off + 1].toInt() and 0xff) shl 16) or
            ((mac[off + 2].toInt() and 0xff) shl 8) or
            (mac[off + 3].toInt() and 0xff)
    }

    /** 算法名规范化：大写 + 去非 [A-Z0-9]；白名单外返回空串。 */
    fun normalizeAlgorithm(name: String?): String {
        val s = (name ?: "").uppercase().filter { it in 'A'..'Z' || it in '0'..'9' }
        return if (s in ALGORITHMS) s else ""
    }

    /** 位数夹取：算法层只认 6 / 7 / 8，默认 6。 */
    fun clampDigits(digits: Int?): Int = when (digits) {
        8 -> 8
        7 -> 7
        else -> 6
    }

    /** 周期夹取：15..120 秒，否则 30。 */
    fun clampPeriod(period: Int?): Int {
        val p = period ?: 0
        return if (p in 15..120) p else 30
    }

    /** 数字 → 定长验证码字符串（不足补零，超出对 10^digits 取模）。 */
    fun padCode(num: Long, digits: Int): String {
        val d = clampDigits(digits)
        var p = 1L
        repeat(d) { p *= 10 }
        val v = ((num % p) + p) % p
        return v.toString().padStart(d, '0')
    }

    /**
     * TOTP 计数器与剩余秒数。offsetSec 为人工校时偏移（设备钟快了传负数）。
     * remaining = period - (t mod period)，<=0 时取 period。
     */
    fun totpCounter(nowSec: Long, period: Int, offsetSec: Int): CounterState {
        val p = clampPeriod(period)
        val t = nowSec + offsetSec
        val counter = Math.floorDiv(t, p.toLong())
        var remaining = (p - (t - counter * p)).toInt()
        if (remaining <= 0) remaining = p
        return CounterState(counter, remaining, p, t)
    }

    /**
     * HOTP：密钥 + 计数器 → 验证码。支持 SHA1 / SHA256 / SHA512。
     */
    fun generateHotp(secret: String, counter: Long, algorithm: String?, digits: Int?): CodeResult {
        val decoded = decodeBase32(secret)
        if (!decoded.ok) return CodeResult(false, reason = decoded.reason)
        val algo = normalizeAlgorithm(algorithm)
        if (algo.isEmpty()) return CodeResult(false, reason = REASON_UNSUPPORTED)
        val mac = hmac(algo, decoded.bytes, counterToBytes(counter))
        return CodeResult(true, padCode(dynamicTruncate(mac).toLong(), clampDigits(digits)))
    }

    /**
     * TOTP：密钥 + 当前时间 → 验证码 + 剩余秒数。支持 SHA1 / SHA256 / SHA512。
     */
    fun generateTotp(
        secret: String,
        nowSec: Long,
        algorithm: String?,
        digits: Int?,
        period: Int?,
        offsetSec: Int?,
    ): TotpResult {
        val decoded = decodeBase32(secret)
        if (!decoded.ok) return TotpResult(false, reason = decoded.reason)
        val algo = normalizeAlgorithm(algorithm)
        if (algo.isEmpty()) return TotpResult(false, reason = REASON_UNSUPPORTED)
        val p = clampPeriod(period)
        val c = totpCounter(nowSec, p, offsetSec ?: 0)
        val mac = hmac(algo, decoded.bytes, counterToBytes(c.counter))
        return TotpResult(
            ok = true,
            code = padCode(dynamicTruncate(mac).toLong(), clampDigits(digits)),
            remaining = c.remaining,
            counter = c.counter,
            period = p,
            digits = clampDigits(digits),
        )
    }

    /**
     * 账户状态机（手环端 M1 口径）：账户 + 当前时间 → 验证码或失败原因。
     * 仅 SHA1 出码；SHA256 / SHA512 返回 `unsupported-algorithm`。
     */
    fun resolveOtpState(account: Account?, nowSec: Long, offsetSec: Int): OtpState {
        if (account == null || account.secret.isEmpty()) {
            return OtpState(false, reason = REASON_INVALID_ACCOUNT)
        }
        if (account.algorithm != "SHA1") {
            return OtpState(false, reason = REASON_UNSUPPORTED)
        }
        if (account.type == "hotp") {
            val res = generateHotp(account.secret, account.counter.toLong(), account.algorithm, account.digits)
            if (!res.ok) return OtpState(false, reason = res.reason)
            return OtpState(
                ok = true,
                code = res.code,
                remaining = 0,
                counter = account.counter.toLong(),
                period = account.period,
                digits = clampDigits(account.digits),
            )
        }
        val r = generateTotp(
            account.secret,
            nowSec,
            account.algorithm,
            account.digits,
            account.period,
            offsetSec,
        )
        if (!r.ok) return OtpState(false, reason = r.reason)
        return OtpState(true, r.code, r.remaining, r.counter, r.period, r.digits)
    }

    /** 验证码排版：对半插一个空格（6 位 "123 456"）。 */
    fun formatCode(code: String?): String {
        val s = code ?: ""
        if (s.isEmpty()) return ""
        val mid = s.length / 2
        return s.substring(0, mid) + " " + s.substring(mid)
    }

    /** Unix 秒。 */
    fun epochSeconds(): Long = System.currentTimeMillis() / 1000L

    /** UTF-8 字节长度。 */
    fun byteLength(str: String?): Int = (str ?: "").toByteArray(Charsets.UTF_8).size
}
