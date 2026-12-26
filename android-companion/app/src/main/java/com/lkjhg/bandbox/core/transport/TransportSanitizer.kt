package com.lkjhg.bandbox.core.transport

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive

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

    /** 最多解开的 JSON 转义层数（内层 JSON 嵌套通常 ≤2 层）。 */
    private const val MAX_DECODE_DEPTH = 4

    /** 密钥字段名（含常见变体）。 */
    private val SECRET_KEYS = setOf("secret", "secretkey", "otpsecret")

    /**
     * 用户正文类字段：剪贴板 `text`、便签 `body` / `title`、歌词行正文等。
     *
     * 这些不是密钥，但属于用户隐私文本（剪贴板可能含密码/验证码）。日志里不能留原文，
     * 也不能留可拼回的拼串，统一替换为定长占位符，只保留「有这段载荷」这一信息。
     */
    private val BODY_KEYS = setOf("text", "body", "title", "lines", "content")

    /** 正文载荷的占位符（带上原长度，便于排查体积异常）。 */
    private const val BODY_PLACEHOLDER = "<正文已脱敏>"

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
     *
     * 备份 `chunk` 的 `data` 是**转义** JSON（`\"secret\":\"…\"`），正则覆盖不了任意层
     * 转义形式，故用 Gson 解析后**递归**处理：字符串字段先脱敏、再尝试当 JSON 解一层，
     * 直到不是对象/数组为止；非字符串字段原样保留。这样无论转义多少层都能命中键名，
     * 且输出仍是合法 JSON（只改值、不改结构）。
     */
    fun redact(text: String): String {
        if (text.isEmpty()) return text
        val parsed = try {
            JsonParser.parseString(text)
        } catch (_: Exception) {
            // 非 JSON（如裸 otpauth:// URI）：只做 URI 参数掩码。
            return OTPAUTH_SECRET.replace(text) { m -> m.groupValues[1] + maskSecret(m.groupValues[2]) }
        }
        val out = redactElement(parsed, depth = 0).toString()
        return OTPAUTH_SECRET.replace(out) { match ->
            match.groupValues[1] + maskSecret(match.groupValues[2])
        }
    }

    /** 递归脱敏一个 JSON 元素，直接构造 JsonElement 树，避免把未加引号的字符串重新喂给 JsonParser。 */
    private fun redactElement(element: JsonElement, depth: Int): JsonElement {
        return when {
            element.isJsonObject -> {
                val obj = element.asJsonObject
                val out = JsonObject()
                for ((key, value) in obj.entrySet()) {
                    val lower = key.lowercase()
                    when {
                        SECRET_KEYS.contains(lower) && value.isJsonPrimitive && value.asJsonPrimitive.isString ->
                            out.addProperty(key, maskSecret(value.asString))

                        // 用户正文（剪贴板 / 便签 / 歌词）一律不留原文，只留长度提示
                        BODY_KEYS.contains(lower) ->
                            out.addProperty(
                                key,
                                if (value.isJsonArray) "$BODY_PLACEHOLDER ×${value.asJsonArray.size()}"
                                else BODY_PLACEHOLDER
                            )

                        value.isJsonPrimitive && value.asJsonPrimitive.isString ->
                            out.addProperty(key, redactString(value.asString, depth))

                        else -> out.add(key, redactElement(value, depth))
                    }
                }
                out
            }

            element.isJsonArray -> {
                val arr = element.asJsonArray
                val out = JsonArray()
                for (item in arr) {
                    out.add(redactElement(item, depth))
                }
                out
            }

            element.isJsonPrimitive && element.asJsonPrimitive.isString ->
                JsonPrimitive(redactString(element.asString, depth))

            else -> element
        }
    }

    /** 字符串值：掩码后若仍是 JSON，解一层继续脱敏（备份 chunk 的 data 即此形态）。 */
    private fun redactString(s: String, depth: Int): String {
        val masked = OTPAUTH_SECRET.replace(s) { m -> m.groupValues[1] + maskSecret(m.groupValues[2]) }
        if (depth >= MAX_DECODE_DEPTH) return masked
        return try {
            val el = JsonParser.parseString(masked)
            if (el.isJsonObject || el.isJsonArray) redactElement(el, depth + 1).toString() else masked
        } catch (_: Exception) {
            masked
        }
    }

    /** 解析顶层 app 字段；无法解析或非字符串时返回 "unknown"。 */
    fun appOf(json: String): String = try {
        val element = JsonParser.parseString(json)
        val app = if (element.isJsonObject) element.asJsonObject.get("app") else null
        if (app != null && app.isJsonPrimitive && app.asJsonPrimitive.isString) app.asString else "unknown"
    } catch (_: Exception) {
        "unknown"
    }

    /** 解析顶层 type 字段；无法解析或非字符串时返回 "bad-json"。 */
    fun typeOf(json: String): String = try {
        val element = JsonParser.parseString(json)
        val type = if (element.isJsonObject) element.asJsonObject.get("type") else null
        if (type != null && type.isJsonPrimitive && type.asJsonPrimitive.isString) type.asString else "bad-json"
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
