package com.lkjhg.bandbox.ui.theme

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * BandBox 字体层级，按 Miuix / HyperOS 的字号梯度重排：
 * 大标题 32 / 正文 16 / 副文 14 / 脚注 12 / 标签 12。
 * 数字样式启用等宽数字特性 tnum。
 */
data class BandBoxTypography(
    val pageTitle: TextStyle,
    val topBarTitle: TextStyle,
    val cardTitle: TextStyle,
    val body: TextStyle,
    val bodySecondary: TextStyle,
    val tabLabel: TextStyle,
    val numeric: TextStyle,
)

private const val TNUM = "tnum"

val BandBoxTypographyLight = BandBoxTypography(
    pageTitle = TextStyle(fontSize = 32.sp, lineHeight = 38.sp, fontWeight = FontWeight.Bold),
    topBarTitle = TextStyle(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold),
    cardTitle = TextStyle(fontSize = 17.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold),
    body = TextStyle(fontSize = 16.sp, lineHeight = 24.sp, fontWeight = FontWeight.Normal),
    bodySecondary = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Normal),
    tabLabel = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium),
    numeric = TextStyle(
        fontSize = 16.sp,
        lineHeight = 24.sp,
        fontWeight = FontWeight.Normal,
        fontFeatureSettings = TNUM,
    ),
)

/** 浅色 / 深色共用同一套字号。 */
val BandBoxTypographyDark = BandBoxTypographyLight
