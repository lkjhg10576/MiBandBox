package com.lkjhg.bandbox.ui.theme

import android.content.Context
import android.provider.Settings
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * 全局动效约定：集中时长与缓动，避免各处硬编码。
 *
 * 方向约定（[com.lkjhg.bandbox.ui.BandBoxApp] 使用）：
 * - PUSH：新页从右侧滑入 + 淡入，旧页向左滑出 1/3 + 淡出；
 * - POP：新页从左侧滑入 + 淡入，旧页向右滑出 1/3 + 淡出；
 * - TAB：新页淡入 + 0.98 缩放，旧页淡出。
 *
 * 所有时长落在 200~300ms，缓动统一 [FastOutSlowInEasing]（克制、无回弹）。
 */
object BandBoxMotionDefaults {
    /** 页面 push/pop 滑入时长（ms）。 */
    const val PAGE_ENTER = 260

    /** 页面 push/pop 滑出时长（ms）。 */
    const val PAGE_EXIT = 220

    /** 页面淡入时长（ms）。 */
    const val FADE_ENTER = 220

    /** 页面淡出时长（ms）。 */
    const val FADE_EXIT = 200

    /** Tab 切换缩放入场时长（ms）。 */
    const val TAB_SCALE = 200

    /** 底栏选中色过渡时长（ms）。 */
    const val COLOR = 200

    /** 底栏图标缩放时长（ms）。 */
    const val SCALE = 200

    /** 底栏指示条宽度过渡时长（ms）。 */
    const val INDICATOR = 220

    /** 统一缓动：FastOutSlowIn（先快后慢，无回弹）。 */
    val easing: Easing = FastOutSlowInEasing
}

/**
 * 一套动效参数。[enabled] 为 false 时调用方应退化为无动画（instant），
 * 用于系统「关闭动画」降级。
 */
data class BandBoxMotion(
    val pageEnter: Int = BandBoxMotionDefaults.PAGE_ENTER,
    val pageExit: Int = BandBoxMotionDefaults.PAGE_EXIT,
    val fadeEnter: Int = BandBoxMotionDefaults.FADE_ENTER,
    val fadeExit: Int = BandBoxMotionDefaults.FADE_EXIT,
    val tabScale: Int = BandBoxMotionDefaults.TAB_SCALE,
    val color: Int = BandBoxMotionDefaults.COLOR,
    val scale: Int = BandBoxMotionDefaults.SCALE,
    val indicator: Int = BandBoxMotionDefaults.INDICATOR,
    val easing: Easing = BandBoxMotionDefaults.easing,
    val enabled: Boolean = true,
)

val LocalBandBoxMotion = staticCompositionLocalOf { BandBoxMotion() }

/**
 * 系统「关闭动画」判定：Animator duration scale = 0 时视为需要降级。
 *
 * best-effort：部分 ROM 该值语义不一致，且 Compose 无内建 reduced-motion 开关，
 * 因此只作为默认降级依据，调用方仍可显式覆盖。
 */
fun reducedMotion(context: Context): Boolean =
    Settings.Global.getFloat(
        context.contentResolver,
        Settings.Global.ANIMATOR_DURATION_SCALE,
        1f,
    ) == 0f
