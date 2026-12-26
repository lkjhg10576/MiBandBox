package com.lkjhg.bandbox.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.lkjhg.bandbox.ui.theme.BandBoxTheme
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.glass.GlassDialogButton
import top.yukonga.miuix.kmp.glass.GlassDialogButtonRole
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 统一弹窗：Miuix [GlassDialog]（Android 13+ 实时采样背景毛玻璃，低版本优雅回落实色卡片）。
 *
 * 需要根容器存在 Miuix Scaffold 并提供 [LocalAppBackdrop]（[com.lkjhg.bandbox.ui.BandBoxApp] 已提供）。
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
    val appBackdrop = LocalAppBackdrop.current
    GlassDialog(
        show = true,
        backdrop = appBackdrop,
        title = title,
        titleColor = palette.textPrimary,
        summary = summary,
        summaryColor = palette.textSecondary,
        containerColor = palette.surfaceCard,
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
 * 玻璃弹窗操作按钮：Miuix [GlassDialogButton]。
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
    val role = when {
        primary -> GlassDialogButtonRole.Primary
        danger -> GlassDialogButtonRole.Destructive
        else -> GlassDialogButtonRole.Normal
    }
    GlassDialogButton(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        enabled = enabled,
        role = role,
    ) {
        Text(text = text, style = MiuixTheme.textStyles.button)
    }
}
