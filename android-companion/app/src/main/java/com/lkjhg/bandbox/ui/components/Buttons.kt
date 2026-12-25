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
import top.yukonga.miuix.kmp.theme.MiuixTheme

private fun buttonContentPadding(compact: Boolean) = PaddingValues(
    horizontal = if (compact) 12.dp else 20.dp,
    vertical = 13.dp,
)

/**
 * 主按钮：Miuix HyperOS 圆角实心按钮，主色底白字。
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
    val widthModifier = if (fillMaxWidth) modifier.fillMaxWidth() else modifier
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = widthModifier,
        cornerRadius = 16.dp,
        colors = ButtonDefaults.buttonColorsPrimary(),
        insideMargin = buttonContentPadding(compact),
    ) {
        if (icon != null) {
            BandBoxIcon(icon = icon, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(
            text = text,
            style = BandBoxTheme.typography.body.copy(fontWeight = FontWeight.SemiBold),
            maxLines = 1,
        )
    }
}

/**
 * 次级按钮：Miuix 浅底按钮（HyperOS 的灰色次级按钮）。
 *
 * [neutral] 为中性灰文字样式；其余用主色文字，用于工具类次要操作。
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
    compact: Boolean = false,
) {
    val palette = BandBoxTheme.palette
    val widthModifier = if (fillMaxWidth) modifier.fillMaxWidth() else modifier
    val contentColor = if (neutral) palette.textSecondary else palette.brandPrimary
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = widthModifier,
        cornerRadius = 16.dp,
        colors = ButtonDefaults.buttonColors(
            color = MiuixTheme.colorScheme.secondaryContainerVariant,
            disabledColor = MiuixTheme.colorScheme.disabledSecondaryVariant,
            contentColor = contentColor,
            disabledContentColor = contentColor.copy(alpha = 0.4f),
        ),
        insideMargin = buttonContentPadding(compact),
    ) {
        if (icon != null) {
            BandBoxIcon(icon = icon, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(
            text = text,
            style = BandBoxTheme.typography.body.copy(fontWeight = FontWeight.SemiBold),
            maxLines = 1,
        )
    }
}
