package com.lkjhg.bandbox.ui.components

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.lkjhg.bandbox.ui.theme.BandBoxTheme
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Text

/**
 * 设置行：Miuix BasicComponent（HyperOS 行高、按压反馈、无障碍角色），标题 + 副标题 + 右侧 trailing。
 */
@Composable
fun SettingRow(
    title: String,
    subtitle: String? = null,
    onClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    leading: (@Composable () -> Unit)? = null,
) {
    val palette = BandBoxTheme.palette
    BasicComponent(
        modifier = Modifier.fillMaxWidth(),
        startAction = leading,
        endActions = trailing?.let { trailingContent -> { trailingContent() } },
        insideMargin = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        onClick = onClick,
    ) {
        Text(
            text = title,
            style = BandBoxTheme.typography.cardTitle,
            color = palette.textPrimary,
        )
        if (subtitle != null) {
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = BandBoxTheme.typography.bodySecondary,
                color = palette.textSecondary,
            )
        }
    }
}
