package com.lkjhg.bandbox.ui.components

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lkjhg.bandbox.ui.theme.BandBoxTheme
import top.yukonga.miuix.kmp.basic.HorizontalDivider

/**
 * 卡片内部分割线（Miuix 细线，0.6dp，支持水平缩进对齐正文基准线）。
 */
@Composable
fun BandBoxDivider(
    modifier: Modifier = Modifier,
    startIndent: Dp = 0.dp,
    endIndent: Dp = 0.dp,
) {
    val indented = if (startIndent > 0.dp || endIndent > 0.dp) {
        modifier.padding(start = startIndent, end = endIndent)
    } else {
        modifier
    }
    HorizontalDivider(
        modifier = indented,
        thickness = 0.6.dp,
        color = BandBoxTheme.palette.divider,
    )
}
