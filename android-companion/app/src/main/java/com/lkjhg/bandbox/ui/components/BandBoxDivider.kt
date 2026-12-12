package com.lkjhg.bandbox.ui.components

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.lkjhg.bandbox.ui.theme.BandBoxTheme

/**
 * 卡片内部分割线（0.5dp）。
 */
@Composable
fun BandBoxDivider(modifier: Modifier = Modifier) {
    val palette = BandBoxTheme.palette
    HorizontalDivider(
        modifier = modifier
            .fillMaxWidth()
            .height(0.5.dp),
        color = palette.divider,
    )
}
