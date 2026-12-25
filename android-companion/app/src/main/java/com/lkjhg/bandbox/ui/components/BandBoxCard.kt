package com.lkjhg.bandbox.ui.components

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.lkjhg.bandbox.ui.theme.BandBoxTheme
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.utils.PressFeedbackType

/**
 * 主内容卡片：Miuix squircle 卡片（HyperOS 圆角 + 按压回弹），默认 20dp 圆角、16dp 内边距。
 *
 * [onClick] 非空时走 Miuix Card 的点击重载，带 Sink 按压反馈与无障碍语义。
 */
@Composable
fun BandBoxCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    val palette = BandBoxTheme.palette
    val colors = CardDefaults.defaultColors(
        color = palette.surfaceCard,
        contentColor = palette.textPrimary,
    )
    if (onClick != null) {
        Card(
            modifier = modifier,
            cornerRadius = 20.dp,
            insideMargin = contentPadding,
            colors = colors,
            pressFeedbackType = PressFeedbackType.Sink,
            onClick = onClick,
            content = content,
        )
    } else {
        Card(
            modifier = modifier,
            cornerRadius = 20.dp,
            insideMargin = contentPadding,
            colors = colors,
            content = content,
        )
    }
}
