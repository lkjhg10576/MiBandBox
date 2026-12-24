package com.lkjhg.bandbox.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import top.yukonga.miuix.kmp.theme.Colors as MiuixColors

/**
 * BandBox 语义色板（浅色 / 深色）。
 *
 * 数值不再手写：除状态色外，全部来自 Miuix 的 [MiuixColors]（HyperOS 色板），
 * 页面与组件一律通过 [BandBoxTheme.palette] 取色，保证与 Miuix 组件同色系。
 */
data class BandBoxPalette(
    val isDark: Boolean,
    /** 页面底色（Miuix surface：浅色 #F7F7F7 / 深色 #000000）。 */
    val background: Color,
    /** 卡片底色（Miuix surfaceContainer）。 */
    val surfaceCard: Color,
    /** 更浅一档的容器（输入底、胶囊、图标底托等）。 */
    val surfaceSubtle: Color,
    val brandPrimary: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val divider: Color,
    val statusConnected: Color,
    val statusConnectedContainer: Color,
    val statusWarning: Color,
    val statusWarningContainer: Color,
    /** 信息态（时钟已校准横幅）：深蓝灰文字 / 浅蓝底 / 琥珀图标 / 浅蓝描边。 */
    val statusInfo: Color,
    val statusInfoContainer: Color,
    val statusInfoAccent: Color,
    val statusInfoBorder: Color,
    /** 账户头像品牌底：GitHub 近黑圆角方。 */
    val avatarGithub: Color,
    val stockUp: Color,
    val stockDown: Color,
)

/** 由 Miuix 主题色推导 BandBox 语义色板（在 MiuixTheme 内调用）。 */
fun bandBoxPaletteOf(colors: MiuixColors, dark: Boolean): BandBoxPalette = BandBoxPalette(
    isDark = dark,
    background = colors.surface,
    surfaceCard = colors.surfaceContainer,
    surfaceSubtle = colors.surfaceContainerHigh,
    brandPrimary = colors.primary,
    textPrimary = colors.onBackground,
    textSecondary = colors.onSurfaceVariantSummary,
    divider = colors.dividerLine,
    statusConnected = if (dark) Color(0xFF34D399) else Color(0xFF00B578),
    statusConnectedContainer = if (dark) Color(0xFF123D2E) else Color(0xFFE6F7EF),
    statusWarning = if (dark) Color(0xFFFF9F45) else Color(0xFFFF6900),
    statusWarningContainer = if (dark) Color(0xFF4A2A0C) else Color(0xFFFFF0E3),
    statusInfo = if (dark) Color(0xFFDCE8F7) else Color(0xFF152D53),
    statusInfoContainer = if (dark) Color(0xFF12233D) else Color(0xFFEAF3FF),
    statusInfoAccent = if (dark) Color(0xFFE5A84B) else Color(0xFFDFA245),
    statusInfoBorder = if (dark) Color(0xFF243C5E) else Color(0xFFD3E3F7),
    avatarGithub = Color(0xFF24292F),
    stockUp = if (dark) Color(0xFFF87171) else Color(0xFFE53935),
    stockDown = if (dark) Color(0xFF34D399) else Color(0xFF00B578),
)

/** 静态默认值仅用于 CompositionLocal 未提供时的兜底（正常路径由 BandBoxAppTheme 提供）。 */
val LightBandBoxPalette = BandBoxPalette(
    isDark = false,
    background = Color(0xFFF7F7F7),
    surfaceCard = Color(0xFFFFFFFF),
    surfaceSubtle = Color(0xFFF0F0F0),
    brandPrimary = Color(0xFF3482FF),
    textPrimary = Color(0xFF000000),
    textSecondary = Color(0x99000000),
    divider = Color(0xFFE0E0E0),
    statusConnected = Color(0xFF00B578),
    statusConnectedContainer = Color(0xFFE6F7EF),
    statusWarning = Color(0xFFFF6900),
    statusWarningContainer = Color(0xFFFFF0E3),
    statusInfo = Color(0xFF152D53),
    statusInfoContainer = Color(0xFFEAF3FF),
    statusInfoAccent = Color(0xFFDFA245),
    statusInfoBorder = Color(0xFFD3E3F7),
    avatarGithub = Color(0xFF24292F),
    stockUp = Color(0xFFE53935),
    stockDown = Color(0xFF00B578),
)

val LocalBandBoxPalette = staticCompositionLocalOf { LightBandBoxPalette }

/** 直接读取当前 Miuix 色板（需要 Miuix 原生色时使用）。 */
val BandBoxMiuixColors: MiuixColors
    @Composable
    @ReadOnlyComposable
    get() = top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme
