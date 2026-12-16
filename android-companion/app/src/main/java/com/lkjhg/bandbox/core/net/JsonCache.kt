package com.lkjhg.bandbox.core.net

import android.content.Context
import android.content.SharedPreferences
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonSyntaxException

/**
 * 极小的字符串键值存储抽象（SharedPreferences / 内存假实现）。
 *
 * 只读写字符串，避免把 Android framework 类型带进仓库层单测。
 */
interface KeyValueStore {
    fun getString(key: String): String?
    fun putString(key: String, value: String)
    fun remove(key: String)
}

/** SharedPreferences 实现；[name] 独立于设置库，缓存清空不误伤用户配置。 */
class SharedPreferencesKeyValueStore(
    context: Context,
    name: String = DEFAULT_NAME,
) : KeyValueStore {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(name, Context.MODE_PRIVATE)

    override fun getString(key: String): String? = prefs.getString(key, null)

    override fun putString(key: String, value: String) {
        prefs.edit().putString(key, value).apply()
    }

    override fun remove(key: String) {
        prefs.edit().remove(key).apply()
    }

    companion object {
        const val DEFAULT_NAME = "bandbox_feeds"
    }
}

/**
 * 带保存时间的 JSON TTL 缓存。
 *
 * 线格式 `{"at":<毫秒>,"json":"<原始 JSON 文本>"}`；原始文本原样保留，
 * 仓库层用同一套 Gson 再解析成快照，避免字段被二次归一化。
 */
class JsonCache(
    private val store: KeyValueStore,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {

    data class Entry(val json: String, val savedAtMillis: Long)

    private val gson: Gson = GsonBuilder().disableHtmlEscaping().create()

    fun read(key: String): Entry? {
        val raw = store.getString(key) ?: return null
        return try {
            val element = JsonParser.parseString(raw)
            if (!element.isJsonObject) return null
            val obj = element.asJsonObject
            val at = obj.get("at")
            val body = obj.get("json")
            if (at == null || !at.isJsonPrimitive || !at.asJsonPrimitive.isNumber) return null
            if (body == null || !body.isJsonPrimitive || !body.asJsonPrimitive.isString) return null
            Entry(json = body.asString, savedAtMillis = at.asLong)
        } catch (_: JsonSyntaxException) {
            null
        } catch (_: IllegalStateException) {
            null
        }
    }

    fun isFresh(entry: Entry?, ttlMillis: Long): Boolean {
        if (entry == null) return false
        if (ttlMillis <= 0L) return false
        val age = clock() - entry.savedAtMillis
        return age in 0 until ttlMillis
    }

    fun write(key: String, json: String, savedAtMillis: Long = clock()) {
        val obj = JsonObject()
        obj.addProperty("at", savedAtMillis)
        obj.addProperty("json", json)
        store.putString(key, gson.toJson(obj))
    }

    fun remove(key: String) = store.remove(key)

    fun ageMillis(entry: Entry?): Long = if (entry == null) Long.MAX_VALUE else clock() - entry.savedAtMillis
}