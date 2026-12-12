package com.lkjhg.bandbox.core.settings

import android.content.Context
import android.content.SharedPreferences
import com.lkjhg.bandbox.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 应用设置读写抽象。
 */
interface SettingsStore {
    val keepAlive: StateFlow<Boolean>
    val transportMode: StateFlow<String>
    fun setKeepAlive(value: Boolean)
    fun setTransportMode(mode: String)
}

/**
 * 基于 SharedPreferences 的轻量实现（不引入 DataStore，保持底座零额外依赖）。
 */
class PrefsSettingsStore(context: Context) : SettingsStore {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("bandbox_settings", Context.MODE_PRIVATE)

    private val _keepAlive = MutableStateFlow(prefs.getBoolean(KEY_KEEP_ALIVE, false))
    override val keepAlive: StateFlow<Boolean> = _keepAlive.asStateFlow()

    private val _transportMode = MutableStateFlow(
        prefs.getString(KEY_TRANSPORT_MODE, DEFAULT_TRANSPORT_MODE) ?: DEFAULT_TRANSPORT_MODE
    )
    override val transportMode: StateFlow<String> = _transportMode.asStateFlow()

    override fun setKeepAlive(value: Boolean) {
        prefs.edit().putBoolean(KEY_KEEP_ALIVE, value).apply()
        _keepAlive.value = value
    }

    override fun setTransportMode(mode: String) {
        prefs.edit().putString(KEY_TRANSPORT_MODE, mode).apply()
        _transportMode.value = mode
    }

    private companion object {
        const val KEY_KEEP_ALIVE = "keep_alive"
        const val KEY_TRANSPORT_MODE = "transport_mode"

        /**
         * 首次安装的默认通道由构建类型决定：debug = mock（演示/自动化），
         * release = xiaomi（正式包默认走真实 SDK）。设置页仍可手动切换。
         */
        val DEFAULT_TRANSPORT_MODE = BuildConfig.BANDBOX_TRANSPORT
    }
}
