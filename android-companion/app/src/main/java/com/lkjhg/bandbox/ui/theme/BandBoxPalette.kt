package com.lkjhg.bandbox.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import top.yukonga.miuix.kmp.theme.Colors as MiuixColors

/**
 * BandBox 语义色板（浅色 / 深色）。
 *
 * 数值以 Miuix 的 [MiuixColors]（HyperOS 色板）为基础真源，
 * 针对「浅色背景与纯白卡片拉层次」「深色卡片微高光描边」「精致玻璃托底」补充少量语义令牌。
 */
data class BandBoxPalette(
    val isDark: Boolean,
    /** 页面底色：浅色略凉的微灰 #F4F5F7（比 #F7F7F7 更衬纯白超椭圆卡与玻璃质感），深色纯黑。 */
    val background: Color,
    /** 卡片底色（Miuix surfaceContainer）。 */
    val surfaceCard: Color,
    /** 更柔和一档的容器（输入底、分段轨道、图标底托等）。 */
    val surfaceSubtle: Color,
    /** 卡片极细边缘高光/微阴影边框。 */
    val cardBorder: Color,
    /** 玻璃降级 / 叠加层半透明底色。 */
    val surfaceGlass: Color,
    val brandPrimary: Color,
    /** 主色淡底（tonal 强调按钮 / 选中徽标底托）。 */
    val brandContainer: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val divider: Color,
    val statusConnected: Color,
    val statusConnectedContainer: Color,
    val statusWarning: Color,
    val statusWarningContainer: Color,
    /** 危险 / 错误 / 临近超期态。 */
    val statusDanger: Color,
    val statusDangerContainer: Color,
    /** 信息态（时钟已校准横幅）：深蓝灰文字 / 浅蓝底 / 琥珀图标 / 浅蓝描边。 */
    val statusInfo: Color,
    val statusInfoContainer: Color,
    val statusInfoAccent: Color,
    val statusInfoBorder: Color,
    /** 账户头像品牌底：GitHub 近黑圆角方。 */
    val avatarGithub: Color,
    /** 诊断终端面板底色（深浅模式都保持专业暗色控制台质感）。 */
    val terminalBackground: Color,
    val terminalBorder: Color,
    val stockUp: Color,
    val stockUpContainer: Color,
    val stockDown: Color,
    val stockDownContainer: Color,
)

/** 由 Miuix 主题色推导 BandBox 语义色板（在 MiuixTheme 内调用）。 */
fun bandBoxPaletteOf(colors: MiuixColors, dark: Boolean): BandBoxPalette = BandBoxPalette(
    isDark = dark,
    background = if (dark) Color(0xFF000000) else Color(0xFFF3F4F6),
    surfaceCard = if (dark) Color(0xFF1A1C20) else Color(0xFFFFFFFF),
    surfaceSubtle = if (dark) Color(0xFF262930) else Color(0xFFECEEF2),
    cardBorder = if (dark) Color(0x1EFFFFFF) else Color(0x0D0F172A),
    surfaceGlass = if (dark) Color(0xCC14161A) else Color(0xE0FFFFFF),
    brandPrimary = colors.primary,
    brandContainer = if (dark) Color(0xFF162C4E) else Color(0xFFE8F1FF),
    textPrimary = colors.onBackground,
    textSecondary = if (dark) Color(0x99FFFFFF) else Color(0xFF6B7280),
    divider = if (dark) Color(0x1FFFFFFF) else Color(0x140F172A),
    statusConnected = if (dark) Color(0xFF34D399) else Color(0xFF00A870),
    statusConnectedContainer = if (dark) Color(0xFF113528) else Color(0xFFE4F7EF),
    statusWarning = if (dark) Color(0xFFFFA34A) else Color(0xFFEA6A08),
    statusWarningContainer = if (dark) Color(0xFF3E2610) else Color(0xFFFFF1E4),
    statusDanger = if (dark) Color(0xFFFF7A7A) else Color(0xFFDC3545),
    statusDangerContainer = if (dark) Color(0xFF3D161A) else Color(0xFFFEECEE),
    statusInfo = if (dark) Color(0xFFDCE8F7) else Color(0xFF153058),
    statusInfoContainer = if (dark) Color(0xFF12233D) else Color(0xFFEBF3FF),
    statusInfoAccent = if (dark) Color(0xFFE5A84B) else Color(0xFFD9932B),
    statusInfoBorder = if (dark) Color(0xFF243C5E) else Color(0xFFCDE0FA),
    avatarGithub = Color(0xFF24292F),
    terminalBackground = Color(0xFF14171D),
    terminalBorder = if (dark) Color(0x28FFFFFF) else Color(0x1A0F172A),
    stockUp = if (dark) Color(0xFFF87171) else Color(0xFFE03131),
    stockUpContainer = if (dark) Color(0xFF3B1518) else Color(0xFFFDECEC),
    stockDown = if (dark) Color(0xFF34D399) else Color(0xFF00A870),
    stockDownContainer = if (dark) Color(0xFF113528) else Color(0xFFE4F7EF),
)

/** 静态默认值仅用于 CompositionLocal 未提供时的兜底（正常路径由 BandBoxAppTheme 提供）。 */
val LightBandBoxPalette = BandBoxPalette(
    isDark = false,
    background = Color(0xFFF3F4F6),
    surfaceCard = Color(0xFFFFFFFF),
    surfaceSubtle = Color(0xFFECEEF2),
    cardBorder = Color(0x0D0F172A),
    surfaceGlass = Color(0xE0FFFFFF),
    brandPrimary = Color(0xFF3482FF),
    brandContainer = Color(0xFFE8F1FF),
    textPrimary = Color(0xFF000000),
    textSecondary = Color(0xFF6B7280),
    divider = Color(0x140F172A),
    statusConnected = Color(0xFF00A870),
    statusConnectedContainer = Color(0xFFE4F7EF),
    statusWarning = Color(0xFFEA6A08),
    statusWarningContainer = Color(0xFFFFF1E4),
    statusDanger = Color(0xFFDC3545),
    statusDangerContainer = Color(0xFFFEECEE),
    statusInfo = Color(0xFF153058),
    statusInfoContainer = Color(0xFFEBF3FF),
    statusInfoAccent = Color(0xFFD9932B),
    statusInfoBorder = Color(0xFFCDE0FA),
    avatarGithub = Color(0xFF24292F),
    terminalBackground = Color(0xFF14171D),
    terminalBorder = Color(0x1A0F172A),
    stockUp = Color(0xFFE03131),
    stockUpContainer = Color(0xFFFDECEC),
    stockDown = Color(0xFF00A870),
    stockDownContainer = Color(0xFFE4F7EF),
)

val LocalBandBoxPalette = staticCompositionLocalOf { LightBandBoxPalette }

/** 直接读取当前 Miuix 色板（需要 Miuix 原生色时使用）。 */
val BandBoxMiuixColors: MiuixColors
    @Composable
    @ReadOnlyComposable
    get() = top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme
