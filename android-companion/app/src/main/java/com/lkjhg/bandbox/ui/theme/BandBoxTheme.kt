package com.lkjhg.bandbox.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

/**
 * 应用主题：把语义色板与功能色板通过 CompositionLocal 暴露给整棵组件树。
 *
 * ```
 * val palette = BandBoxTheme.palette
 * val features = BandBoxTheme.features
 * ```
 */
@Composable
fun BandBoxAppTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val palette = if (darkTheme) DarkBandBoxPalette else LightBandBoxPalette
    val features = if (darkTheme) DarkFeaturePalette else LightFeaturePalette

    // 系统「关闭动画」时降级为无动效；只在 context 变化时重算一次。
    val context = LocalContext.current
    val motion = remember(context) { BandBoxMotion(enabled = !reducedMotion(context)) }

    val colorScheme = if (darkTheme) {
        darkColorScheme(
            primary = palette.brandPrimary,
            onPrimary = androidx.compose.ui.graphics.Color.White,
            background = palette.background,
            onBackground = palette.textPrimary,
            surface = palette.surfaceCard,
            onSurface = palette.textPrimary,
            surfaceVariant = palette.surfaceSubtle,
            onSurfaceVariant = palette.textSecondary,
            outline = palette.divider,
            error = palette.statusWarning,
        )
    } else {
        lightColorScheme(
            primary = palette.brandPrimary,
            onPrimary = androidx.compose.ui.graphics.Color.White,
            background = palette.background,
            onBackground = palette.textPrimary,
            surface = palette.surfaceCard,
            onSurface = palette.textPrimary,
            surfaceVariant = palette.surfaceSubtle,
            onSurfaceVariant = palette.textSecondary,
            outline = palette.divider,
            error = palette.statusWarning,
        )
    }

    val materialTypography = Typography(
        headlineLarge = BandBoxTypographyLight.pageTitle,
        titleMedium = BandBoxTypographyLight.cardTitle,
        bodyMedium = BandBoxTypographyLight.body,
        bodySmall = BandBoxTypographyLight.bodySecondary,
        labelSmall = BandBoxTypographyLight.tabLabel,
    )

    CompositionLocalProvider(
        LocalBandBoxPalette provides palette,
        LocalFeaturePalette provides features,
        LocalBandBoxMotion provides motion,
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = materialTypography,
            content = content,
        )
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
