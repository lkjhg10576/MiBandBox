package com.lkjhg.bandbox.core.transport

import com.google.gson.JsonParser

/**
 * 通信日志脱敏工具。
 *
 * 通信层写入 [com.lkjhg.bandbox.core.log.LogBus] 的每一条文本都必须经这里处理：
 * 只保留 app / type / 字节数 / 截断摘要，任何 `secret` 字段与 `otpauth://` URI
 * 中的 `secret=` 参数都先掩码。原文（尤其 TOTP 密钥）绝不进日志。
 *
 * 纯 JVM 实现，不依赖 Android framework，可直接单测。
 */
object TransportSanitizer {

    /** 单条日志摘要最多保留的字符数（掩码后）。 */
    private const val MAX_SUMMARY_CHARS = 160

    /** JSON 中的密钥字段（含常见变体），值整体掩码。 */
    private val SECRET_FIELD = Regex(
        """("(?:secret|secretKey|otpSecret)"\s*:\s*")((?:[^"\\]|\\.)*)(")""",
        RegexOption.IGNORE_CASE
    )

    /** otpauth:// URI 的 secret 查询参数。 */
    private val OTPAUTH_SECRET = Regex(
        """(secret=)([^&\s"']+)""",
        RegexOption.IGNORE_CASE
    )

    /**
     * 掩码一个密钥值。短值整体打码；长值保留首尾各 2 个字符便于人工辨别。
     */
    fun maskSecret(value: String): String {
        if (value.isEmpty()) return ""
        if (value.length <= 8) return "****"
        return value.take(2) + "****" + value.takeLast(2)
    }

    /**
     * 对任意文本（通常是协议 JSON）做脱敏：掩码 secret 字段与 otpauth URI 参数。
     * 非 JSON 输入也能处理 URI 形式；解析失败不会抛异常。
     */
    fun redact(text: String): String {
        if (text.isEmpty()) return text
        val maskedFields = SECRET_FIELD.replace(text) { match ->
            match.groupValues[1] + maskSecret(match.groupValues[2]) + match.groupValues[3]
        }
        return OTPAUTH_SECRET.replace(maskedFields) { match ->
            match.groupValues[1] + maskSecret(match.groupValues[2])
        }
    }

    /** 解析顶层 app 字段；无法解析时返回 "unknown"。 */
    fun appOf(json: String): String = try {
        val element = JsonParser.parseString(json)
        if (element.isJsonObject && element.asJsonObject.has("app")) {
            element.asJsonObject.get("app").asString
        } else {
            "unknown"
        }
    } catch (_: Exception) {
        "unknown"
    }

    /** 解析顶层 type 字段；无法解析时返回 "bad-json"。 */
    fun typeOf(json: String): String = try {
        val element = JsonParser.parseString(json)
        if (element.isJsonObject && element.asJsonObject.has("type")) {
            element.asJsonObject.get("type").asString
        } else {
            "bad-json"
        }
    } catch (_: Exception) {
        "bad-json"
    }

    /**
     * 生成一条日志文本：`type 字节数 摘要`。
     *
     * 字节数按 UTF-8 原始 JSON 计；摘要按 [MAX_SUMMARY_CHARS] 截断并已脱敏。
     */
    fun entryText(type: String, json: String): String {
        val bytes = json.toByteArray(Charsets.UTF_8).size
        val safe = redact(json)
        val summary = if (safe.length > MAX_SUMMARY_CHARS) {
            safe.take(MAX_SUMMARY_CHARS) + "…"
        } else {
            safe
        }
        return "$type ${bytes}B $summary"
    }
}
