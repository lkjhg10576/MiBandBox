package com.lkjhg.bandbox.ui.components

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lkjhg.bandbox.ui.theme.BandBoxTheme
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.utils.PressFeedbackType

/**
 * 主内容卡片：Miuix 超椭圆卡片（HyperOS 连续圆角 + 按压 Sink 回弹 + 极细边缘描边）。
 *
 * 浅色模式下极细 `cardBorder` 增强纯白卡与淡灰底的立体边界；
 * 深色模式下提供微弱白色高光描边，避免纯黑底上卡片糊成一片。
 */
@Composable
fun BandBoxCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    cornerRadius: Dp = 22.dp,
    containerColor: Color = BandBoxTheme.palette.surfaceCard,
    borderColor: Color = BandBoxTheme.palette.cardBorder,
    borderWidth: Dp = 0.75.dp,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    val palette = BandBoxTheme.palette
    val colors = CardDefaults.defaultColors(
        color = containerColor,
        contentColor = palette.textPrimary,
    )
    val borderedModifier = if (borderWidth > 0.dp && borderColor.alpha > 0f) {
        modifier.squircleBorder(
            width = borderWidth,
            color = borderColor,
            cornerRadius = cornerRadius,
        )
    } else {
        modifier
    }

    if (onClick != null) {
        Card(
            modifier = borderedModifier,
            cornerRadius = cornerRadius,
            insideMargin = contentPadding,
            colors = colors,
            pressFeedbackType = PressFeedbackType.Sink,
            onClick = onClick,
            content = content,
        )
    } else {
        Card(
            modifier = borderedModifier,
            cornerRadius = cornerRadius,
            insideMargin = contentPadding,
            colors = colors,
            content = content,
        )
    }
}
