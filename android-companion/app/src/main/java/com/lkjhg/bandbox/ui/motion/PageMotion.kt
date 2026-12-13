package com.lkjhg.bandbox.ui.motion

/**
 * 导航过渡的种类（纯数据，不依赖 Compose，可单测）。
 *
 * 约定：几何全部是「进度 p ∈ [0,1] 的线性函数」，缓动只作用在 p 随时间的推进上。
 * 这样手势拖动时页面严格跟手，提交 / 取消后的收尾动画与手势无缝衔接。
 */
enum class NavTransitionKind {
    /** 进入下级页：新页从右侧滑入盖住旧页，旧页向左退一段并变暗。 */
    PUSH,

    /** 返回上级页：当前页向右滑出，下层页从左侧归位并变亮。 */
    POP,

    /** 预见式返回被取消：把 POP 从手势停下的位置倒放回起点。 */
    POP_REVERSE,

    /**
     * 底部 Tab 切换：整屏横向平移 —— 旧页与新页同速并排滑动，
     * 目标 Tab 在底栏上更靠右 → 界面往左平移（新页从右侧滑入），更靠左 → 往右平移。
     * **刻意不做整页透明度动画**：华为 / 鸿蒙（EMUI）上两层整页 alpha 合层会闪屏。
     */
    TAB,
}

/** 过渡中某一层的角色。 */
enum class NavLayerRole {
    /** 下层：被上层盖住 / 被揭开的那一页。 */
    LOWER,

    /** 上层：画在最上面的那一页。 */
    UPPER,
}

/**
 * 一层在某一帧的几何结果。
 *
 * @param translationX 横向位移，以容器宽度为 1 归一（调用方乘以实际宽度换算成 px）。
 * @param translationY 纵向位移，以容器高度为 1 归一（当前没有过渡使用，恒 0）。
 * @param alpha 本层不透明度（整页过渡不使用，恒 1；华为 / 鸿蒙整页 alpha 合层会闪屏）。
 * @param scale 本层缩放（绕中心）。
 * @param scrim 盖在本层上面的黑色遮罩不透明度（把下层页压暗）。
 * @param shadow 本层朝向另一侧边缘的阴影强度 0..1（上层页才有）。
 */
data class LayerPose(
    val translationX: Float,
    val translationY: Float = 0f,
    val alpha: Float = 1f,
    val scale: Float = 1f,
    val scrim: Float = 0f,
    val shadow: Float = 0f,
) {
    companion object {
        /** 静止姿态：不位移、不透明、无遮罩。 */
        val Identity = LayerPose(translationX = 0f)
    }
}

/**
 * 页面过渡的几何真源：给定「过渡种类 + 层角色 + 进度」，算出这一层该怎么摆。
 *
 * 所有页面过渡（按钮返回、系统返回键、手势拖动、取消回弹）共用同一套函数，
 * 所以手势预览和收尾动画天然连续，不存在「预览一套、提交另一套」的跳变。
 */
object PageMotion {

    /** 下层页的视差位移：上层页走满屏宽时，下层页只走这个比例。 */
    const val PARALLAX = 0.28f

    /** 下层页被完全盖住时的遮罩不透明度。 */
    const val SCRIM = 0.18f

    /** 上层页边缘阴影的最大不透明度。 */
    const val SHADOW = 0.16f

    /**
     * @param kind 当前过渡种类；null = 没有过渡，各层保持原位。
     * @param role 本层角色。
     * @param progress 过渡进度 0..1（线性）。
     * @param direction +1 = 页面往右走（默认）；-1 = 镜像（从右边缘发起的返回手势 / 切到更靠右的 Tab）。
     * @param hold 仅 [NavTransitionKind.POP_REVERSE] 用：手势取消时已经拖到的 POP 进度。
     */
    fun pose(
        kind: NavTransitionKind?,
        role: NavLayerRole,
        progress: Float,
        direction: Float = 1f,
        hold: Float = 0f,
    ): LayerPose {
        if (kind == null) return LayerPose.Identity
        val p = progress.coerceIn(0f, 1f)
        val d = if (direction < 0f) -1f else 1f
        return when (kind) {
            NavTransitionKind.PUSH -> if (role == NavLayerRole.UPPER) {
                LayerPose(translationX = d * (1f - p), shadow = 1f)
            } else {
                LayerPose(translationX = -d * p * PARALLAX, scrim = p * SCRIM)
            }

            NavTransitionKind.POP -> if (role == NavLayerRole.UPPER) {
                LayerPose(translationX = d * p, shadow = 1f)
            } else {
                LayerPose(translationX = -d * (1f - p) * PARALLAX, scrim = (1f - p) * SCRIM)
            }

            NavTransitionKind.POP_REVERSE -> {
                // 等效的 POP 进度：反向动画起点 = 手势停下的位置，终点 = 0。
                val k = hold.coerceIn(0f, 1f) * (1f - p)
                if (role == NavLayerRole.UPPER) {
                    LayerPose(translationX = d * k, shadow = 1f)
                } else {
                    LayerPose(translationX = -d * (1f - k) * PARALLAX, scrim = (1f - k) * SCRIM)
                }
            }

            NavTransitionKind.TAB -> if (role == NavLayerRole.UPPER) {
                // 新页：整页不透明地从「来的那一侧」滑到原位（界面往左走 → 从右侧滑入）。
                LayerPose(translationX = -d * (1f - p))
            } else {
                // 旧页：与新页同速向另一侧滑出。两页始终相隔恰好一屏宽、首尾相接，
                // 任意一帧都不留缝、不透出窗口底色；两层全程不透明
                // （不用整页 alpha：华为 / 鸿蒙（EMUI）上两层整页透明度合成会闪屏）。
                LayerPose(translationX = d * p)
            }
        }
    }
}
