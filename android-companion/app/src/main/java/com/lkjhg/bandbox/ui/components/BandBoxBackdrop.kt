package com.lkjhg.bandbox.ui.components

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lkjhg.bandbox.ui.theme.BandBoxTheme
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.blur.ProgressiveBlur
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.progressiveTextureBlur
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported

/**
 * 根级页面内容 Backdrop（不包含悬浮底栏与 root Scaffold 弹窗）。
 * 供悬浮液态玻璃底栏 [BandBoxBottomBar] 与玻璃弹窗 [BandBoxDialog] 实时采样，避免自采样。
 */
val LocalAppBackdrop = staticCompositionLocalOf<Backdrop?> { null }

/** 屏幕顶部系统栏 / 挖孔安全区高度（由 [com.lkjhg.bandbox.ui.BandBoxApp] 下发）。 */
val LocalTopInset = staticCompositionLocalOf { 0.dp }

/**
 * 页面底部需要避让的浮层高度（Tab 根页 = 导航栏 + 悬浮玻璃底栏高度；详情页 = 导航栏高度）。
 * 页面本身不裁剪该区域，滚动内容穿透到浮层背后形成毛玻璃层次。
 */
val LocalBottomInset = staticCompositionLocalOf { 0.dp }

/** 当前平台是否支持实时 AGSL RuntimeShader 模糊/玻璃渲染（严格限制 Android 13 / API 33+）。 */
fun isGlassBlurSupported(): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && isRuntimeShaderSupported()

/**
 * API 安全的 [LayerBackdrop] 创建器：仅在 Android 13+（API 33+ 且支持 RuntimeShader）创建，
 * 低版本（API 26–32）返回 `null`，确保绝不触达 `miuix-blur` 的高版本 API 实现。
 */
@Composable
fun rememberSafeLayerBackdrop(backgroundColor: Color): LayerBackdrop? =
    if (isGlassBlurSupported()) {
        rememberLayerBackdrop(backgroundColor = backgroundColor)
    } else {
        null
    }

/** 当 [backdrop] 非空（仅 API 33+）时挂上 `layerBackdrop`，低版本零开销透传。 */
fun Modifier.optionalLayerBackdrop(backdrop: LayerBackdrop?): Modifier =
    if (backdrop != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        this.layerBackdrop(backdrop)
    } else {
        this
    }

/**
 * 组合多个 [LayerBackdrop] 的只读采样源（仅 API 33+ 使用）。
 *
 * 用于让各个 `NavPage` 保持为导航根 `Box` 的直接兄弟节点（确保 `zIndex` 正常生效、
 * 详情页能立刻滑入盖住底栏），同时仍允许悬浮底栏与玻璃弹窗按当前可见层顺序采样模糊背景。
 */
fun createLayerStackBackdrop(layers: () -> List<LayerBackdrop>): Backdrop? =
    if (isGlassBlurSupported()) {
        LayerStackBackdrop(layers)
    } else {
        null
    }

private class LayerStackBackdrop(
    private val layers: () -> List<LayerBackdrop>,
) : Backdrop {
    override val isCoordinatesDependent: Boolean = true

    override fun DrawScope.drawBackdrop(
        density: Density,
        coordinates: LayoutCoordinates?,
        layerBlock: (GraphicsLayerScope.() -> Unit)?,
        downscaleFactor: Float,
    ) {
        val active = layers()
        for (i in active.indices) {
            val layer = active[i]
            with(layer) {
                this@drawBackdrop.drawBackdrop(density, coordinates, layerBlock, downscaleFactor)
            }
        }
    }
}

/**
 * 贴底渐进毛玻璃操作栏容器。
 *
 * 用于详情页底部固定主按钮（歌词导入、动态口令、闪传便签、剪贴板、备份恢复等）：
 * 内容滚过按钮后方时呈现 HyperOS 渐进高斯模糊 + 柔雾渐变遮罩，
 * 彻底杜绝滚动文字硬切或穿透压字。
 *
 * 注意：[backdrop] 必须挂在滚动内容兄弟层上，切勿包裹本组件。
 */
@Composable
fun GlassBottomOverlay(
    backdrop: Backdrop?,
    modifier: Modifier = Modifier,
    bottomPadding: Dp = LocalBottomInset.current,
    onMeasuredHeight: ((Dp) -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val palette = BandBoxTheme.palette
    val density = LocalDensity.current
    val blurEnabled = backdrop != null && isGlassBlurSupported()

    val scrimBrush = remember(palette.background, blurEnabled) {
        if (blurEnabled) {
            Brush.verticalGradient(
                0f to Color.Transparent,
                0.28f to palette.background.copy(alpha = 0.56f),
                0.68f to palette.background.copy(alpha = 0.86f),
                1f to palette.background.copy(alpha = 0.96f),
            )
        } else {
            Brush.verticalGradient(
                0f to palette.background.copy(alpha = 0f),
                0.22f to palette.background.copy(alpha = 0.84f),
                0.55f to palette.background.copy(alpha = 0.97f),
                1f to palette.background,
            )
        }
    }

    val progressiveGradient = remember {
        ProgressiveBlur.Bottom.copy(startFraction = 0f, endFraction = 1f, curve = 0.65f)
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (onMeasuredHeight != null) {
                    Modifier.onSizeChanged { size ->
                        onMeasuredHeight(with(density) { size.height.toDp() })
                    }
                } else {
                    Modifier
                },
            )
            .then(
                if (blurEnabled) {
                    Modifier.progressiveTextureBlur(
                        backdrop = backdrop,
                        shape = RectangleShape,
                        gradient = progressiveGradient,
                        blurRadius = 26f,
                        enabled = true,
                    )
                } else {
                    Modifier
                },
            )
            .background(scrimBrush),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(top = 18.dp, bottom = bottomPadding + 14.dp),
            content = content,
        )
    }
}

/**
 * 底部纯视觉渐隐模糊条（没有固定操作按钮时使用），
 * 在 Tab 根页的悬浮液态玻璃底栏下方柔和过渡，让内容自然沉入底栏。
 */
@Composable
fun BottomEdgeFade(
    height: Dp,
    modifier: Modifier = Modifier,
) {
    val bg = BandBoxTheme.palette.background
    val brush = remember(bg) {
        Brush.verticalGradient(
            0f to Color.Transparent,
            0.5f to bg.copy(alpha = 0.45f),
            1f to bg.copy(alpha = 0.82f),
        )
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .background(brush),
    )
}
