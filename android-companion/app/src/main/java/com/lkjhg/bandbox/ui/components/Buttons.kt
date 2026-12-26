package com.lkjhg.bandbox.ui.components

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.lkjhg.bandbox.ui.theme.BandBoxTheme
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.symbol.VariableSymbol

private fun buttonContentPadding(compact: Boolean) = PaddingValues(
    horizontal = if (compact) 14.dp else 20.dp,
    vertical = if (compact) 11.dp else 13.dp,
)

/**
 * 主按钮：Miuix 超椭圆实心按钮。
 *
 * 优化禁用态对比度（修复旧版淡粉蓝底配纯白字几乎看不清的问题）。
 */
@Composable
fun PrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: VariableSymbol? = null,
    fillMaxWidth: Boolean = true,
    compact: Boolean = false,
) {
    val palette = BandBoxTheme.palette
    val widthModifier = if (fillMaxWidth) modifier.fillMaxWidth() else modifier
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = widthModifier,
        cornerRadius = 16.dp,
        colors = ButtonDefaults.buttonColors(
            color = palette.brandPrimary,
            disabledColor = if (palette.isDark) {
                palette.brandPrimary.copy(alpha = 0.22f)
            } else {
                palette.brandPrimary.copy(alpha = 0.16f)
            },
            contentColor = androidx.compose.ui.graphics.Color.White,
            disabledContentColor = if (palette.isDark) {
                androidx.compose.ui.graphics.Color.White.copy(alpha = 0.45f)
            } else {
                palette.brandPrimary.copy(alpha = 0.55f)
            },
        ),
        insideMargin = buttonContentPadding(compact),
    ) {
        if (icon != null) {
            BandBoxIcon(icon = icon, contentDescription = null, modifier = Modifier.size(19.dp))
            Spacer(Modifier.width(7.dp))
        }
        Text(
            text = text,
            style = BandBoxTheme.typography.body.copy(fontWeight = FontWeight.SemiBold),
            maxLines = 1,
        )
    }
}

/**
 * 次级按钮：Miuix 浅底圆角按钮。
 *
 * - [tonal]：淡主色底 + 主色字，用于「同步到手环」等次主强调操作，与纯灰「刷新」拉开层级；
 * - [neutral]：中性灰文字样式。
 */
@Composable
fun SecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: VariableSymbol? = null,
    fillMaxWidth: Boolean = true,
    neutral: Boolean = false,
    tonal: Boolean = false,
    compact: Boolean = false,
) {
    val palette = BandBoxTheme.palette
    val widthModifier = if (fillMaxWidth) modifier.fillMaxWidth() else modifier
    val containerColor = when {
        tonal -> palette.brandContainer
        palette.isDark -> androidx.compose.ui.graphics.Color(0xFF282C34)
        else -> palette.surfaceSubtle
    }
    val contentColor = when {
        neutral -> if (palette.isDark) androidx.compose.ui.graphics.Color(0xFFD1D5DB) else palette.textSecondary
        else -> palette.brandPrimary
    }
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = widthModifier,
        cornerRadius = 16.dp,
        colors = ButtonDefaults.buttonColors(
            color = containerColor,
            disabledColor = containerColor.copy(alpha = 0.55f),
            contentColor = contentColor,
            disabledContentColor = contentColor.copy(alpha = 0.42f),
        ),
        insideMargin = buttonContentPadding(compact),
    ) {
        if (icon != null) {
            BandBoxIcon(icon = icon, contentDescription = null, modifier = Modifier.size(19.dp))
            Spacer(Modifier.width(7.dp))
        }
        Text(
            text = text,
            style = BandBoxTheme.typography.body.copy(fontWeight = FontWeight.SemiBold),
            maxLines = 1,
        )
    }
}
