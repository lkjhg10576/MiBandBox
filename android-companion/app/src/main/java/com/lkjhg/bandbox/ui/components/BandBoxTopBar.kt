package com.lkjhg.bandbox.ui.components

import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.lkjhg.bandbox.ui.theme.BandBoxTheme
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import com.lkjhg.bandbox.ui.components.BandBoxIcons

/**
 * 通用页头：Miuix SmallTopAppBar（HyperOS 标题栏），可选返回箭头 + 标题 + 右侧 actions。
 *
 * 页面根节点已经处理过状态栏安全区，所以这里关闭 Miuix 的默认窗口 Insets，
 * 避免重复留白。
 */
@Composable
fun BandBoxTopBar(
    title: String,
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val palette = BandBoxTheme.palette
    SmallTopAppBar(
        title = title,
        color = palette.background,
        titleColor = palette.textPrimary,
        navigationIcon = {
            if (onBack != null) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier.size(48.dp),
                    minWidth = 48.dp,
                    minHeight = 48.dp,
                ) {
                    BandBoxIcon(
                        icon = BandBoxIcons.Back,
                        contentDescription = "返回",
                        modifier = Modifier.size(24.dp),
                        tint = palette.textPrimary,
                    )
                }
            }
        },
        actions = actions,
        defaultWindowInsetsPadding = false,
        titlePadding = 16.dp,
        navigationIconPadding = 4.dp,
        actionIconPadding = 4.dp,
    )
}
