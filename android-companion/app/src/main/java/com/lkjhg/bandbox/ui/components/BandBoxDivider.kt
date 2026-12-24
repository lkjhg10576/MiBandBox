package com.lkjhg.bandbox.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.lkjhg.bandbox.ui.theme.BandBoxTheme
import top.yukonga.miuix.kmp.basic.HorizontalDivider

/**
 * 卡片内部分割线（Miuix 细线，0.75dp）。
 */
@Composable
fun BandBoxDivider(modifier: Modifier = Modifier) {
    HorizontalDivider(
        modifier = modifier,
        thickness = 0.75.dp,
        color = BandBoxTheme.palette.divider,
    )
}
