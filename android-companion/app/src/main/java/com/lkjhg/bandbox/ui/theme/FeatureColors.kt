package com.lkjhg.bandbox.ui.theme

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * 单个功能的软色底托 + 主色（UI_DESIGN_SPEC 4.2）。
 */
data class FeatureColors(
    val container: Color,
    val primary: Color,
)

/**
 * 12 个功能的图标配色。浅色 / 深色各一套。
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
    lyrics = FeatureColors(Color(0xFFE6F4FF), Color(0xFF0D84FF)),
    totp = FeatureColors(Color(0xFFF3E8FF), Color(0xFF7C3AED)),
    qrcode = FeatureColors(Color(0xFFEEF2FF), Color(0xFF4F46E5)),
    note = FeatureColors(Color(0xFFFEF3C7), Color(0xFFD97706)),
    remote = FeatureColors(Color(0xFFFFF0E6), Color(0xFFFF6900)),
    clipboard = FeatureColors(Color(0xFFE6F0FF), Color(0xFF0D6EFF)),
    backup = FeatureColors(Color(0xFFE6F9F1), Color(0xFF00B578)),
    stock = FeatureColors(Color(0xFFFEE2E2), Color(0xFFE53935)),
    exchange = FeatureColors(Color(0xFFE0F2FE), Color(0xFF0284C7)),
    hot = FeatureColors(Color(0xFFFFEDD5), Color(0xFFEA580C)),
    express = FeatureColors(Color(0xFFFEF9C3), Color(0xFFCA8A04)),
    rss = FeatureColors(Color(0xFFFCE7F3), Color(0xFFDB2777)),
)

val DarkFeaturePalette = FeaturePalette(
    lyrics = FeatureColors(Color(0xFF0D2A44), Color(0xFF66B2FF)),
    totp = FeatureColors(Color(0xFF2E1A47), Color(0xFFB07FE8)),
    qrcode = FeatureColors(Color(0xFF1B1C3A), Color(0xFF8B85F0)),
    note = FeatureColors(Color(0xFF3A2A08), Color(0xFFE5A23A)),
    remote = FeatureColors(Color(0xFF431407), Color(0xFFFB923C)),
    clipboard = FeatureColors(Color(0xFF0E2A52), Color(0xFF3B8BFF)),
    backup = FeatureColors(Color(0xFF064E3B), Color(0xFF34D399)),
    stock = FeatureColors(Color(0xFF450A0A), Color(0xFFF87171)),
    exchange = FeatureColors(Color(0xFF083344), Color(0xFF38BDF8)),
    hot = FeatureColors(Color(0xFF431407), Color(0xFFFB923C)),
    express = FeatureColors(Color(0xFF422006), Color(0xFFEAB308)),
    rss = FeatureColors(Color(0xFF500724), Color(0xFFF472B6)),
)

val LocalFeaturePalette = staticCompositionLocalOf { LightFeaturePalette }
