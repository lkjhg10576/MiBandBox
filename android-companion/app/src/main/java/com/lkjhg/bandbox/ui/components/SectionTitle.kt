package com.lkjhg.bandbox.ui.components

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.lkjhg.bandbox.ui.theme.BandBoxTheme

/**
 * 区块标题，可选右侧动作。
 */
@Composable
fun SectionTitle(
    text: String,
    modifier: Modifier = Modifier,
    action: (@Composable () -> Unit)? = null,
) {
    val palette = BandBoxTheme.palette
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = text,
            style = BandBoxTheme.typography.cardTitle,
            color = palette.textPrimary,
            modifier = Modifier.weight(1f),
        )
        action?.invoke()
    }
}
