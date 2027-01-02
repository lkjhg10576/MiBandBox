package com.lkjhg.bandbox.feature.remote

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 翻页器用户可调参数（幅度 / 时长 / 反转 / 节流窗口）。
 *
 * 基于 SharedPreferences 的轻量实现，不引入 DataStore。状态同时暴露为
 * [StateFlow]，Compose 侧直接采集；[config] 是给路由 / 引擎用的纯参数快照。
 */
data class RemotePrefsState(
    /** 滑动幅度百分比，25..70，默认 44。 */
    val amplitudePercent: Int = DEFAULT_AMPLITUDE_PERCENT,
    /** 统一滑动时长（ms），120..400；null 表示用各动作默认（竖 220 / 横 200）。 */
    val durationMs: Int? = null,
    val invertVertical: Boolean = false,
    val invertHorizontal: Boolean = false,
    /** 节流窗口（ms），默认 150。 */
    val throttleMs: Int = GestureEngine.DEFAULT_THROTTLE_MS.toInt(),
) {
    companion object {
        const val DEFAULT_AMPLITUDE_PERCENT = 44
        const val MIN_AMPLITUDE_PERCENT = 25
        const val MAX_AMPLITUDE_PERCENT = 70
        const val MIN_DURATION_MS = 120
        const val MAX_DURATION_MS = 400

        /** UI 展示用的默认定时长（竖 / 横，ms）：与引擎常量同源，避免文案漂移。 */
        val DEFAULT_VERTICAL_UI_MS: Int = GestureEngine.DEFAULT_VERTICAL_DURATION_MS.toInt()
        val DEFAULT_HORIZONTAL_UI_MS: Int = GestureEngine.DEFAULT_HORIZONTAL_DURATION_MS.toInt()
    }
}

class RemotePrefs(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _state = MutableStateFlow(readState())
    val state: StateFlow<RemotePrefsState> = _state.asStateFlow()

    /** 给路由 / 引擎用的当前参数快照。 */
    val config: GestureEngine.GestureConfig
        get() {
            val s = _state.value
            return GestureEngine.GestureConfig(
                amplitude = s.amplitudePercent / 100f,
                verticalDurationMs = GestureEngine.DEFAULT_VERTICAL_DURATION_MS,
                horizontalDurationMs = GestureEngine.DEFAULT_HORIZONTAL_DURATION_MS,
                tapDurationMs = GestureEngine.DEFAULT_TAP_DURATION_MS,
                durationOverrideMs = s.durationMs?.toLong(),
                invertVertical = s.invertVertical,
                invertHorizontal = s.invertHorizontal,
                throttleMs = s.throttleMs.toLong(),
            )
        }

    fun setAmplitudePercent(value: Int) {
        val clamped = value.coerceIn(
            RemotePrefsState.MIN_AMPLITUDE_PERCENT,
            RemotePrefsState.MAX_AMPLITUDE_PERCENT,
        )
        write { it.putInt(KEY_AMPLITUDE, clamped) }
    }

    /** null 表示恢复各动作默认时长。 */
    fun setDurationMs(value: Int?) {
        write {
            if (value == null) {
                it.putInt(KEY_DURATION, DURATION_UNSET)
            } else {
                it.putInt(
                    KEY_DURATION,
                    value.coerceIn(RemotePrefsState.MIN_DURATION_MS, RemotePrefsState.MAX_DURATION_MS),
                )
            }
        }
    }

    fun setInvertVertical(value: Boolean) = write { it.putBoolean(KEY_INVERT_V, value) }

    fun setInvertHorizontal(value: Boolean) = write { it.putBoolean(KEY_INVERT_H, value) }

    fun setThrottleMs(value: Int) {
        val clamped = value.coerceIn(0, 1000)
        write { it.putInt(KEY_THROTTLE, clamped) }
    }

    /** 恢复全部手势参数至默认值（幅度 44%、自动时长、不反转、节流 150ms）。 */
    fun resetDefaults() = write {
        it.putInt(KEY_AMPLITUDE, RemotePrefsState.DEFAULT_AMPLITUDE_PERCENT)
        it.putInt(KEY_DURATION, DURATION_UNSET)
        it.putBoolean(KEY_INVERT_V, false)
        it.putBoolean(KEY_INVERT_H, false)
        it.putInt(KEY_THROTTLE, GestureEngine.DEFAULT_THROTTLE_MS.toInt())
    }

    private fun readState(): RemotePrefsState {
        val amplitude = prefs.getInt(KEY_AMPLITUDE, RemotePrefsState.DEFAULT_AMPLITUDE_PERCENT)
        val durationRaw = prefs.getInt(KEY_DURATION, DURATION_UNSET)
        return RemotePrefsState(
            amplitudePercent = amplitude.coerceIn(
                RemotePrefsState.MIN_AMPLITUDE_PERCENT,
                RemotePrefsState.MAX_AMPLITUDE_PERCENT,
            ),
            durationMs = if (durationRaw == DURATION_UNSET) null else durationRaw,
            invertVertical = prefs.getBoolean(KEY_INVERT_V, false),
            invertHorizontal = prefs.getBoolean(KEY_INVERT_H, false),
            throttleMs = prefs.getInt(KEY_THROTTLE, GestureEngine.DEFAULT_THROTTLE_MS.toInt()),
        )
    }

    private fun write(block: (SharedPreferences.Editor) -> Unit) {
        prefs.edit().apply { block(this) }.apply()
        _state.value = readState()
    }

    private companion object {
        const val PREFS_NAME = "bandbox_remote"
        const val KEY_AMPLITUDE = "amplitude_percent"
        const val KEY_DURATION = "duration_ms"
        const val KEY_INVERT_V = "invert_vertical"
        const val KEY_INVERT_H = "invert_horizontal"
        const val KEY_THROTTLE = "throttle_ms"

        /** 时长未设定标记（SharedPreferences 不存 null）。 */
        const val DURATION_UNSET = -1
    }
}
