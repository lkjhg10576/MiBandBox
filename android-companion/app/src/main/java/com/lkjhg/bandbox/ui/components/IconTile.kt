package com.lkjhg.bandbox.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lkjhg.bandbox.ui.theme.BandBoxTheme
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.squircle.squircleClip
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.symbol.VariableSymbol

/**
 * 功能图标底托：HyperOS 连续超椭圆（squircle）+ 柔和线性高光渐变 + 极细内描边。
 */
@Composable
fun IconTile(
    icon: VariableSymbol,
    contentDescription: String?,
    container: Color,
    tint: Color,
    size: Dp = 44.dp,
    iconSize: Dp = 24.dp,
    cornerRadius: Dp = size * 0.30f,
) {
    val isDark = BandBoxTheme.palette.isDark
    val topHighlight = lerp(container, Color.White, if (isDark) 0.08f else 0.55f)
    val rimColor = if (isDark) {
        tint.copy(alpha = 0.22f)
    } else {
        tint.copy(alpha = 0.14f)
    }

    Box(
        modifier = Modifier
            .size(size)
            .squircleClip(cornerRadius = cornerRadius)
            .squircleSurface(
                color = container,
                cornerRadius = cornerRadius,
            )
            .background(
                brush = Brush.verticalGradient(
                    colors = listOf(topHighlight, container),
                ),
            )
            .squircleBorder(
                width = 0.75.dp,
                color = rimColor,
                cornerRadius = cornerRadius,
            ),
        contentAlignment = Alignment.Center,
    ) {
        BandBoxIcon(
            icon = icon,
            contentDescription = contentDescription,
            modifier = Modifier.size(iconSize),
            tint = tint,
        )
    }
}
