package com.lkjhg.bandbox.ui.components

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.lkjhg.bandbox.ui.theme.BandBoxTheme

/**
 * 占位卡片：图标底托 + 标题 + 副标题。用于 Phase 1.1 的页面占位。
 */
@Composable
fun PlaceholderCard(
    title: String,
    subtitle: String? = null,
    iconRes: Int? = null,
    container: Color? = null,
    tint: Color? = null,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    val palette = BandBoxTheme.palette
    BandBoxCard(modifier = modifier, onClick = onClick) {
        if (iconRes != null) {
            IconTile(
                iconRes = iconRes,
                contentDescription = null,
                container = container ?: palette.surfaceSubtle,
                tint = tint ?: palette.brandPrimary,
            )
            Spacer(Modifier.height(12.dp))
        }
        Text(text = title, style = BandBoxTheme.typography.cardTitle, color = palette.textPrimary)
        if (subtitle != null) {
            Spacer(Modifier.height(4.dp))
            Text(text = subtitle, style = BandBoxTheme.typography.bodySecondary, color = palette.textSecondary)
        }
    }
}
