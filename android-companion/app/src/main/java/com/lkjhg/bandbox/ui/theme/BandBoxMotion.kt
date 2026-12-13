package com.lkjhg.bandbox.ui.theme

import android.content.Context
import android.provider.Settings
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * 全局动效约定：集中时长与缓动，避免各处硬编码。
 *
 * 方向约定（[com.lkjhg.bandbox.ui.Navigator] + [com.lkjhg.bandbox.ui.motion.PageMotion] 使用）：
 * - PUSH：新页从右侧滑入盖住旧页，旧页向左退一段并被压暗；
 * - POP：当前页向右滑出，下层页从左侧归位并变亮（与 PUSH 镜像）；
 * - POP_REVERSE：预见式返回被取消时，把 POP 倒放回手势起点；
 * - TAB：整屏横向平移 —— 目标 Tab 在底栏上更靠右 → 界面往左平移（新页从右侧滑入），更靠左 → 往右平移；
 *   旧页与新页同速并排滑动，两页全程不透明（不做整页 alpha）。
 *
 * 页面级位移统一用 [emphasized]（起步快、收尾缓）；不带位移的小状态过渡（颜色 / 缩放 / 指示条 / 展开 / 淡入淡出）用 [easing]。
 */
object BandBoxMotionDefaults {
    /** 页面 push/pop 全程时长（ms）。 */
    const val PAGE = 360

    /** 手势提交 / 取消后收尾动画的最短时长（ms），避免手一松页面瞬移。 */
    const val PAGE_SETTLE_MIN = 140

    /** 底部 Tab 切换（横向平移）全程时长（ms）。 */
    const val TAB = 300

    /** 页面内卡片展开 / 收起时长（ms）。 */
    const val EXPAND = 240

    /** 页面淡入时长（ms）。 */
    const val FADE_ENTER = 220

    /** 页面淡出时长（ms）。 */
    const val FADE_EXIT = 200

    /** 底栏图标缩放时长（ms）。 */
    const val SCALE = 200

    /** 底栏选中色过渡时长（ms）。 */
    const val COLOR = 200

    /** 底栏指示条宽度过渡时长（ms）。 */
    const val INDICATOR = 220

    /** 页面级位移统一缓动：Material 3 emphasized（起步快、收尾缓，无回弹）。 */
    val emphasized: Easing = CubicBezierEasing(0.2f, 0f, 0f, 1f)

    /** 不带位移的小状态过渡（颜色 / 缩放 / 指示条 / 展开 / 淡入淡出）缓动：FastOutSlowIn。 */
    val easing: Easing = FastOutSlowInEasing
}

/**
 * 一套动效参数。[enabled] 为 false 时调用方应退化为无动画（instant），
 * 用于系统「关闭动画」降级（手势预览也一并关闭）。
 */
data class BandBoxMotion(
    val page: Int = BandBoxMotionDefaults.PAGE,
    val pageSettleMin: Int = BandBoxMotionDefaults.PAGE_SETTLE_MIN,
    val tab: Int = BandBoxMotionDefaults.TAB,
    val expand: Int = BandBoxMotionDefaults.EXPAND,
    val fadeEnter: Int = BandBoxMotionDefaults.FADE_ENTER,
    val fadeExit: Int = BandBoxMotionDefaults.FADE_EXIT,
    val scale: Int = BandBoxMotionDefaults.SCALE,
    val color: Int = BandBoxMotionDefaults.COLOR,
    val indicator: Int = BandBoxMotionDefaults.INDICATOR,
    val easing: Easing = BandBoxMotionDefaults.easing,
    val emphasized: Easing = BandBoxMotionDefaults.emphasized,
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
