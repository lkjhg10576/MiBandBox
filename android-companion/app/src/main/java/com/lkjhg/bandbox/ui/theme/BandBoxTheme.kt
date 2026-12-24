package com.lkjhg.bandbox.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController

/**
 * 应用主题：MiuixTheme（HyperOS 浅色 / 深色）为唯一配色来源，
 * 再通过 CompositionLocal 暴露 BandBox 语义色板与功能色板。
 *
 * ```
 * val palette = BandBoxTheme.palette
 * val features = BandBoxTheme.features
 * ```
 */
@Composable
fun BandBoxAppTheme(
    content: @Composable () -> Unit,
) {
    val darkTheme = isSystemInDarkTheme()
    val controller = remember { ThemeController(ColorSchemeMode.System) }
    val features = if (darkTheme) DarkFeaturePalette else LightFeaturePalette

    // 系统「关闭动画」时降级为无动效；只在 context 变化时重算一次。
    val context = LocalContext.current
    val motion = remember(context) { BandBoxMotion(enabled = !reducedMotion(context)) }

    MiuixTheme(controller = controller) {
        val palette = bandBoxPaletteOf(
            colors = MiuixTheme.colorScheme,
            dark = darkTheme,
        )
        CompositionLocalProvider(
            LocalBandBoxPalette provides palette,
            LocalFeaturePalette provides features,
            LocalBandBoxMotion provides motion,
        ) {
            content()
        }
    }
}

object BandBoxTheme {
    val palette: BandBoxPalette
        @Composable
        @ReadOnlyComposable
        get() = LocalBandBoxPalette.current

    val features: FeaturePalette
        @Composable
        @ReadOnlyComposable
        get() = LocalFeaturePalette.current

    val typography: BandBoxTypography
        @Composable
        @ReadOnlyComposable
        get() = BandBoxTypographyLight

    /** 动效参数（时长 / 缓动 / 降级开关），集中定义在 [BandBoxMotionDefaults]。 */
    val motion: BandBoxMotion
        @Composable
        @ReadOnlyComposable
        get() = LocalBandBoxMotion.current
}
