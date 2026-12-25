package com.lkjhg.bandbox.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.lkjhg.bandbox.ui.theme.BandBoxTheme
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 统一弹窗：Miuix OverlayDialog（手机端从底部滑入的 HyperOS 弹层）。
 *
 * 需要根容器存在 Miuix Scaffold（[com.lkjhg.bandbox.ui.BandBoxApp] 已提供）。
 * [content] 为正文，[actions] 为底部纵向排列的整宽按钮（HyperOS 弹窗样式）。
 */
@Composable
fun BandBoxDialog(
    title: String,
    onDismissRequest: () -> Unit,
    summary: String? = null,
    content: (@Composable ColumnScope.() -> Unit)? = null,
    actions: (@Composable ColumnScope.() -> Unit)? = null,
) {
    val palette = BandBoxTheme.palette
    OverlayDialog(
        show = true,
        title = title,
        titleColor = palette.textPrimary,
        summary = summary,
        summaryColor = palette.textSecondary,
        backgroundColor = palette.surfaceCard,
        onDismissRequest = onDismissRequest,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            if (content != null) content()
            if (actions != null) {
                Spacer(Modifier.height(16.dp))
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    actions()
                }
            }
        }
    }
}

/**
 * 弹窗按钮：Miuix 整宽圆角按钮。[primary] 主色底，[danger] 红色文字浅底。
 */
@Composable
fun BandBoxDialogButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    enabled: Boolean = true,
    danger: Boolean = false,
) {
    val scheme = MiuixTheme.colorScheme
    val colors = when {
        primary -> ButtonDefaults.buttonColorsPrimary()
        danger -> ButtonDefaults.buttonColors(
            color = scheme.errorContainer,
            disabledColor = scheme.disabledSecondary,
            contentColor = scheme.error,
            disabledContentColor = scheme.disabledOnSurface,
        )
        else -> ButtonDefaults.buttonColors(
            color = scheme.secondaryContainerVariant,
            disabledColor = scheme.disabledSecondaryVariant,
            contentColor = scheme.onSecondaryVariant,
            disabledContentColor = scheme.disabledOnSecondaryVariant,
        )
    }
    Button(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        enabled = enabled,
        cornerRadius = 14.dp,
        colors = colors,
        insideMargin = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Text(text = text, style = MiuixTheme.textStyles.button)
    }
}
