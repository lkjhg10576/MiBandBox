package com.lkjhg.bandbox.ui.theme

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * BandBox 字体层级，按 HyperOS / Miuix 字号梯度编排：
 * 大标题 32 / 顶栏 19 / 卡片主标 16 / 正文 15 / 副文 13 / 脚注 12 / 标签 11.5。
 * 数字样式启用等宽数字特性 tnum。
 */
data class BandBoxTypography(
    val pageTitle: TextStyle,
    val topBarTitle: TextStyle,
    val cardTitle: TextStyle,
    val body: TextStyle,
    val bodySecondary: TextStyle,
    val caption: TextStyle,
    val tabLabel: TextStyle,
    val numeric: TextStyle,
    val displayNumber: TextStyle,
)

private const val TNUM = "tnum"

val BandBoxTypographyLight = BandBoxTypography(
    pageTitle = TextStyle(
        fontSize = 32.sp,
        lineHeight = 38.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.5).sp,
    ),
    topBarTitle = TextStyle(
        fontSize = 19.sp,
        lineHeight = 26.sp,
        fontWeight = FontWeight.SemiBold,
    ),
    cardTitle = TextStyle(
        fontSize = 16.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.SemiBold,
    ),
    body = TextStyle(
        fontSize = 15.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.Normal,
    ),
    bodySecondary = TextStyle(
        fontSize = 13.sp,
        lineHeight = 19.sp,
        fontWeight = FontWeight.Normal,
    ),
    caption = TextStyle(
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Medium,
    ),
    tabLabel = TextStyle(
        fontSize = 11.sp,
        lineHeight = 15.sp,
        fontWeight = FontWeight.Medium,
    ),
    numeric = TextStyle(
        fontSize = 15.sp,
        lineHeight = 21.sp,
        fontWeight = FontWeight.Medium,
        fontFeatureSettings = TNUM,
    ),
    displayNumber = TextStyle(
        fontSize = 30.sp,
        lineHeight = 36.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.5).sp,
        fontFeatureSettings = TNUM,
    ),
)

/** 浅色 / 深色共用同一套字号。 */
val BandBoxTypographyDark = BandBoxTypographyLight
