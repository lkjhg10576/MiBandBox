package com.lkjhg.bandbox.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.lkjhg.bandbox.ui.theme.BandBoxTheme

/**
 * 设置行：标题 + 副标题 + 右侧 trailing。触控高度 ≥ 48dp。
 */
@Composable
fun SettingRow(
    title: String,
    subtitle: String? = null,
    onClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val palette = BandBoxTheme.palette
    val rowModifier = if (onClick != null) {
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable { onClick() }
    } else {
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
    }
    Row(
        modifier = rowModifier.padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = BandBoxTheme.typography.cardTitle, color = palette.textPrimary)
            if (subtitle != null) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = BandBoxTheme.typography.bodySecondary,
                    color = palette.textSecondary,
                )
            }
        }
        trailing?.invoke()
    }
}
