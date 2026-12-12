package com.lkjhg.bandbox.ui.theme

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * 字体层级（UI_DESIGN_SPEC 2.2）。数字样式启用等宽数字特性 tnum。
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
    pageTitle = TextStyle(fontSize = 28.sp, lineHeight = 34.sp, fontWeight = FontWeight.Bold),
    topBarTitle = TextStyle(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold),
    cardTitle = TextStyle(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold),
    body = TextStyle(fontSize = 15.sp, lineHeight = 22.sp, fontWeight = FontWeight.Normal),
    bodySecondary = TextStyle(fontSize = 12.sp, lineHeight = 18.sp, fontWeight = FontWeight.Normal),
    tabLabel = TextStyle(fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.Medium),
    numeric = TextStyle(
        fontSize = 15.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.Normal,
        fontFeatureSettings = TNUM,
    ),
)

/** 目前字色由调用点注入，浅色 / 深色共用同一套字号。 */
val BandBoxTypographyDark = BandBoxTypographyLight
