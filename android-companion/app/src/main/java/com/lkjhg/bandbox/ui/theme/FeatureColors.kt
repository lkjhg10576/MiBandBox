package com.lkjhg.bandbox.ui.theme

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * 单个功能的软色底托 + 主色（HyperOS 风格的淡彩卡片图标）。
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
    lyrics = FeatureColors(Color(0xFFEAF3FF), Color(0xFF3482FF)),
    totp = FeatureColors(Color(0xFFF0EBFF), Color(0xFF7C4DFF)),
    qrcode = FeatureColors(Color(0xFFE8EEFF), Color(0xFF3D5AFE)),
    note = FeatureColors(Color(0xFFFFF4E3), Color(0xFFF08A00)),
    remote = FeatureColors(Color(0xFFFFF0E3), Color(0xFFFF6900)),
    clipboard = FeatureColors(Color(0xFFEAF2FF), Color(0xFF0D6EFF)),
    backup = FeatureColors(Color(0xFFE6F7EF), Color(0xFF00B578)),
    stock = FeatureColors(Color(0xFFFFEDED), Color(0xFFF04438)),
    exchange = FeatureColors(Color(0xFFE5F5FF), Color(0xFF0A84D8)),
    hot = FeatureColors(Color(0xFFFFF1E2), Color(0xFFF97316)),
    express = FeatureColors(Color(0xFFFFF8DD), Color(0xFFD89A00)),
    rss = FeatureColors(Color(0xFFFFEAF3), Color(0xFFE0458B)),
)

val DarkFeaturePalette = FeaturePalette(
    lyrics = FeatureColors(Color(0xFF15294A), Color(0xFF7FB5FF)),
    totp = FeatureColors(Color(0xFF2A1E4D), Color(0xFFB79BFF)),
    qrcode = FeatureColors(Color(0xFF1B2352), Color(0xFF93A0FF)),
    note = FeatureColors(Color(0xFF3D2B0C), Color(0xFFF0A84A)),
    remote = FeatureColors(Color(0xFF44230C), Color(0xFFFF9F45)),
    clipboard = FeatureColors(Color(0xFF12294F), Color(0xFF6FA8FF)),
    backup = FeatureColors(Color(0xFF0F3628), Color(0xFF34D399)),
    stock = FeatureColors(Color(0xFF451515), Color(0xFFFF7A7A)),
    exchange = FeatureColors(Color(0xFF0F2F45), Color(0xFF5BB8F0)),
    hot = FeatureColors(Color(0xFF45230F), Color(0xFFFF9F45)),
    express = FeatureColors(Color(0xFF3C320F), Color(0xFFE8C34D)),
    rss = FeatureColors(Color(0xFF451A31), Color(0xFFF78FB8)),
)

val LocalFeaturePalette = staticCompositionLocalOf { LightFeaturePalette }
