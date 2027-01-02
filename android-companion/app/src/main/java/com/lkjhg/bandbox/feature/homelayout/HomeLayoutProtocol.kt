package com.lkjhg.bandbox.feature.homelayout

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.util.concurrent.atomic.AtomicLong

/**
 * `bandbox-home` v1 双向同步协议编解码（纯 JVM，不依赖 Android API / Gson 反射）。
 *
 * 与手环端 `src/utils/homeProtocol.js` 逐字段对齐。
 */
object HomeLayoutProtocol {
    const val APP_ID = "bandbox-home"
    const val VERSION = 1

    const val TYPE_GET = "get"
    const val TYPE_STATE = "state"
    const val TYPE_SET = "set"
    const val TYPE_ACK = "ack"
    const val TYPE_ERR = "err"

    const val ERR_CONFLICT = "conflict"
    const val ERR_PROFILE_MISMATCH = "profile-mismatch"
    const val ERR_BAD_JSON = "bad-json"
    const val ERR_VERSION = "version"
    const val ERR_BAD_REQUEST = "bad-request"
    const val ERR_BAD_ORDER = "bad-order"
    const val ERR_BAD_LAYOUT = "bad-layout"
    const val ERR_WRITE_FAILED = "write-failed"
    const val ERR_STORAGE_FAILED = "storage-failed"
    const val ERR_BUSY = "busy"

    private val idRegex = Regex("^[A-Za-z0-9_.:-]{1,64}$")
    private val seq = AtomicLong(0L)

    fun isValidId(id: String?): Boolean = id != null && idRegex.matches(id)

    fun newId(prefix: String = "hl", nowMillis: Long = System.currentTimeMillis()): String =
        "$prefix-${nowMillis.toString(36)}-${seq.incrementAndGet().toString(36)}"

    fun encodeGet(id: String): String =
        JsonObject().apply {
            addProperty("app", APP_ID)
            addProperty("v", VERSION)
            addProperty("type", TYPE_GET)
            addProperty("id", id)
        }.toString()

    fun encodeSet(
        id: String,
        profile: String,
        baseRev: String,
        order: List<String>,
        clearOrder: Boolean = false,
        applyLayout: Boolean = false,
        layout: String? = null,
    ): String =
        JsonObject().apply {
            addProperty("app", APP_ID)
            addProperty("v", VERSION)
            addProperty("type", TYPE_SET)
            addProperty("id", id)
            addProperty("profile", profile)
            addProperty("baseRev", baseRev)
            if (clearOrder) {
                addProperty("clearOrder", true)
            } else {
                add("order", JsonArray().apply { order.forEach(::add) })
            }
            addProperty("applyLayout", applyLayout)
            if (applyLayout && !layout.isNullOrBlank()) {
                addProperty("layout", layout)
            }
        }.toString()

    sealed class ParsedMessage {
        abstract val id: String

        data class State(override val id: String, val state: HomeLayoutState) : ParsedMessage()
        data class Ack(override val id: String, val rev: String, val state: HomeLayoutState?) : ParsedMessage()
        data class Err(
            override val id: String,
            val reason: String,
            val rev: String?,
            val state: HomeLayoutState?,
        ) : ParsedMessage()
    }

    fun parse(raw: String): ParsedMessage? {
        if (!raw.contains("\"$APP_ID\"")) return null
        val obj = runCatching { JsonParser.parseString(raw) }.getOrNull()?.takeIf { it.isJsonObject }?.asJsonObject
            ?: return null
        if (obj.str("app") != APP_ID) return null
        if (obj.int("v") != VERSION) return null
        val id = obj.str("id") ?: return null
        if (!isValidId(id)) return null

        return when (obj.str("type")) {
            TYPE_STATE -> parseStateObj(obj)?.let { ParsedMessage.State(id, it) }
            TYPE_ACK -> {
                val ok = obj.bool("ok") ?: false
                if (!ok) return null
                val stateObj = obj.get("state")?.takeIf { it.isJsonObject }?.asJsonObject
                val state = stateObj?.let(::parseStateObj)
                val rev = obj.str("rev") ?: state?.rev ?: ""
                ParsedMessage.Ack(id, rev, state)
            }
            TYPE_ERR -> {
                val reason = obj.str("reason") ?: ERR_BAD_REQUEST
                val stateObj = obj.get("state")?.takeIf { it.isJsonObject }?.asJsonObject
                val state = stateObj?.let(::parseStateObj)
                val rev = obj.str("rev") ?: state?.rev
                ParsedMessage.Err(id, reason, rev, state)
            }
            else -> null
        }
    }

    fun parseStateObj(obj: JsonObject): HomeLayoutState? {
        val profile = obj.str("profile")?.takeIf { it.isNotBlank() } ?: return null
        val rev = obj.str("rev")?.takeIf { it.isNotBlank() } ?: return null
        val shape = obj.str("shape") ?: ""
        val cols = if (obj.int("cols") == 3) 3 else 2
        val layout = obj.str("layout") ?: "grid"
        val homeStyle = obj.str("homeStyle") ?: if (layout == "cat") "grid" else layout
        val todayAuto = obj.bool("todayAuto") ?: false
        val hasToday = obj.bool("hasToday") ?: false
        val showToday = obj.bool("showToday") ?: (!todayAuto || hasToday)
        val lowPerf = obj.bool("lowPerf") ?: (profile == "band9")
        val catalog = obj.stringList("catalog") ?: return null
        if (catalog.isEmpty()) return null
        val order = obj.stringList("order") ?: catalog
        val hasCustomOrder = obj.bool("hasCustomOrder") ?: false
        val pin = obj.stringList("pin") ?: emptyList()
        val favCount = (obj.int("favCount") ?: 0).coerceAtLeast(0)
        val hasFav = obj.bool("hasFav") ?: (favCount > 0)
        val hide = obj.stringList("hide") ?: emptyList()

        return HomeLayoutState(
            profile = profile,
            shape = shape,
            cols = cols,
            layout = layout,
            homeStyle = homeStyle,
            todayAuto = todayAuto,
            hasToday = hasToday,
            showToday = showToday,
            lowPerf = lowPerf,
            rev = rev,
            catalog = catalog,
            order = HomeLayoutPlanner.normalizeOrder(order, catalog),
            hasCustomOrder = hasCustomOrder,
            pin = pin,
            favCount = favCount,
            hasFav = hasFav,
            hide = hide,
        )
    }

    fun errorMessage(reason: String): String = when (reason) {
        ERR_CONFLICT -> "手环上的首页配置已变化，请重新载入或基于最新配置确认"
        ERR_PROFILE_MISMATCH -> "连接的设备机型与当前草稿不一致，已禁止覆盖"
        ERR_BAD_ORDER -> "工具排序数据不完整或包含无效项，未能保存"
        ERR_BAD_LAYOUT -> "目标首页样式与当前设备不匹配"
        ERR_WRITE_FAILED -> "手环写入存储失败，请检查存储空间后重试"
        ERR_STORAGE_FAILED -> "手环存储暂未就绪，请稍后重试"
        ERR_BUSY -> "手环正在处理上一条保存请求，请稍候重试"
        ERR_VERSION -> "协议版本不兼容，请升级手环端或伴侣应用"
        else -> "保存失败（$reason）"
    }

    private fun JsonObject.str(key: String): String? {
        val el = get(key) ?: return null
        return if (el.isJsonPrimitive && el.asJsonPrimitive.isString) el.asString else null
    }

    private fun JsonObject.int(key: String): Int? {
        val el = get(key) ?: return null
        if (!el.isJsonPrimitive || !el.asJsonPrimitive.isNumber) return null
        return runCatching { el.asLong.toInt() }.getOrNull()
    }

    private fun JsonObject.bool(key: String): Boolean? {
        val el = get(key) ?: return null
        return if (el.isJsonPrimitive && el.asJsonPrimitive.isBoolean) el.asBoolean else null
    }

    private fun JsonObject.stringList(key: String): List<String>? {
        val el = get(key) ?: return null
        if (!el.isJsonArray) return null
        val arr = el.asJsonArray
        val out = ArrayList<String>(arr.size())
        for (item in arr) {
            if (!item.isJsonPrimitive || !item.asJsonPrimitive.isString) return null
            out.add(item.asString)
        }
        return out
    }
}
