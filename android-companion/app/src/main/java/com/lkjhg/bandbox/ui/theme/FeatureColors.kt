package com.lkjhg.bandbox.ui.theme

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * 单个功能的软色底托 + 主色 + 柔和渐变高光色（HyperOS 风格的淡彩超椭圆卡片图标）。
 */
data class FeatureColors(
    val container: Color,
    val primary: Color,
)

/**
 * 12 个功能的图标配色。浅色 / 深色各一套，提高色相纯度与深色模式辨识度。
 */
data class FeaturePalette(
    val lyrics: FeatureColors,
    val totp: FeatureColors,
    val qrcode: FeatureColors,
    val note: FeatureColors,
    val remote: FeatureColors,
    val clipboard: FeatureColors,
    val backup: FeatureColors,
    val stock: FeatureColors,
    val exchange: FeatureColors,
    val hot: FeatureColors,
    val express: FeatureColors,
    val rss: FeatureColors,
)

val LightFeaturePalette = FeaturePalette(
    lyrics = FeatureColors(Color(0xFFE6F1FF), Color(0xFF2B7BFF)),
    totp = FeatureColors(Color(0xFFEEE8FF), Color(0xFF7248F5)),
    qrcode = FeatureColors(Color(0xFFE6ECFF), Color(0xFF3955F2)),
    note = FeatureColors(Color(0xFFFFF2DF), Color(0xFFEC8200)),
    remote = FeatureColors(Color(0xFFFFEEE0), Color(0xFFF96506)),
    clipboard = FeatureColors(Color(0xFFE6F0FF), Color(0xFF0A6BFF)),
    backup = FeatureColors(Color(0xFFE1F6EC), Color(0xFF00A870)),
    stock = FeatureColors(Color(0xFFFEEAEA), Color(0xFFE53935)),
    exchange = FeatureColors(Color(0xFFE2F3FE), Color(0xFF0582D6)),
    hot = FeatureColors(Color(0xFFFFEFE0), Color(0xFFF36B0E)),
    express = FeatureColors(Color(0xFFFFF6D6), Color(0xFFD09000)),
    rss = FeatureColors(Color(0xFFFFE6F1), Color(0xFFDC3C84)),
)

val DarkFeaturePalette = FeaturePalette(
    lyrics = FeatureColors(Color(0xFF142A4A), Color(0xFF7CB4FF)),
    totp = FeatureColors(Color(0xFF281D4C), Color(0xFFB596FF)),
    qrcode = FeatureColors(Color(0xFF1A2250), Color(0xFF909EFF)),
    note = FeatureColors(Color(0xFF3A290D), Color(0xFFF2AA4C)),
    remote = FeatureColors(Color(0xFF42220D), Color(0xFFFF9B42)),
    clipboard = FeatureColors(Color(0xFF12294D), Color(0xFF6DA6FF)),
    backup = FeatureColors(Color(0xFF0F3527), Color(0xFF34D399)),
    stock = FeatureColors(Color(0xFF421517), Color(0xFFFF7A7A)),
    exchange = FeatureColors(Color(0xFF0E2E44), Color(0xFF59B6F0)),
    hot = FeatureColors(Color(0xFF42220E), Color(0xFFFF9B42)),
    express = FeatureColors(Color(0xFF392F0E), Color(0xFFE6C049)),
    rss = FeatureColors(Color(0xFF421930), Color(0xFFF58AB6)),
)

val LocalFeaturePalette = staticCompositionLocalOf { LightFeaturePalette }
