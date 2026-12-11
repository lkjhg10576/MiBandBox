package com.lkjhg.bandbox.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * 语义色板（浅色 / 深色），严格对应 UI_DESIGN_SPEC 2.1。
 *
 * 页面与组件一律通过 [BandBoxTheme.palette] 取色，禁止硬编码十六进制。
 */
data class BandBoxPalette(
    val isDark: Boolean,
    val background: Color,
    val surfaceCard: Color,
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

val LightBandBoxPalette = BandBoxPalette(
    isDark = false,
    background = Color(0xFFF7F7F7),
    surfaceCard = Color(0xFFFFFFFF),
    surfaceSubtle = Color(0xFFF2F3F5),
    brandPrimary = Color(0xFF0D6EFF),
    textPrimary = Color(0xFF111827),
    textSecondary = Color(0xFF6B7280),
    divider = Color(0xFFEBECEF),
    statusConnected = Color(0xFF00B578),
    statusConnectedContainer = Color(0xFFE6F9F1),
    statusWarning = Color(0xFFFF6900),
    statusWarningContainer = Color(0xFFFFF0E6),
    statusInfo = Color(0xFF152D53),
    statusInfoContainer = Color(0xFFEAF2FD),
    statusInfoAccent = Color(0xFFDFA245),
    statusInfoBorder = Color(0xFFD3E3F7),
    avatarGithub = Color(0xFF24292F),
    stockUp = Color(0xFFE53935),
    stockDown = Color(0xFF00B578),
)

val DarkBandBoxPalette = BandBoxPalette(
    isDark = true,
    background = Color(0xFF000000),
    surfaceCard = Color(0xFF1C1C1E),
    surfaceSubtle = Color(0xFF2C2C2E),
    brandPrimary = Color(0xFF3B8BFF),
    textPrimary = Color(0xFFF5F5F7),
    textSecondary = Color(0xFF9CA3AF),
    divider = Color(0xFF2E2E32),
    statusConnected = Color(0xFF34D399),
    statusConnectedContainer = Color(0xFF064E3B),
    statusWarning = Color(0xFFFB923C),
    statusWarningContainer = Color(0xFF431407),
    statusInfo = Color(0xFFDCE8F7),
    statusInfoContainer = Color(0xFF0E2A47),
    statusInfoAccent = Color(0xFFE5A84B),
    statusInfoBorder = Color(0xFF1E3A5C),
    avatarGithub = Color(0xFF24292F),
    stockUp = Color(0xFFF87171),
    stockDown = Color(0xFF34D399),
)

val LocalBandBoxPalette = staticCompositionLocalOf { LightBandBoxPalette }
