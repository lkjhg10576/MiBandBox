package com.lkjhg.bandbox.ui.components

import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.lkjhg.bandbox.ui.theme.BandBoxTheme
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.glass.GlassIconButton
import top.yukonga.miuix.kmp.glass.GlassTopAppBar
import top.yukonga.miuix.kmp.glass.GlassTopAppBarDefaults
import top.yukonga.miuix.kmp.symbol.VariableSymbol

/**
 * 通用页头：Miuix [GlassTopAppBar]（HyperOS 液态玻璃按钮 + 顶部渐进高斯模糊）。
 *
 * - [largeTitle] = true：Tab 根页左对齐大标题模式（滚动后收起并居中模糊过渡）；
 * - [largeTitle] = false：详情页紧凑标题模式；
 * - [backdrop] 必须挂在滚动内容兄弟层上（由 [PageScaffold] 或根页自建），零自采样；
 * - 内置 `topInset` 处理状态栏安全区，背景渐进模糊层自动贯穿屏幕最顶边。
 */
@Composable
fun BandBoxTopBar(
    title: String,
    onBack: (() -> Unit)? = null,
    largeTitle: Boolean = false,
    subtitle: String = "",
    backdrop: Backdrop? = null,
    scrollBehavior: ScrollBehavior? = null,
    isContentScrolled: Boolean? = null,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
    bottomContent: @Composable () -> Unit = {},
) {
    val palette = BandBoxTheme.palette
    val topInset = LocalTopInset.current
    val bandBrush = remember(palette.background) {
        GlassTopAppBarDefaults.bandBrush(palette.background)
    }
    val navIcon: @Composable () -> Unit = {
        if (onBack != null) {
            BandBoxTopBarAction(
                icon = BandBoxIcons.Back,
                contentDescription = "返回",
                onClick = onBack,
            )
        }
    }

    if (isContentScrolled != null) {
        GlassTopAppBar(
            title = title,
            isContentScrolled = isContentScrolled,
            modifier = modifier,
            contentModifier = Modifier.padding(top = topInset),
            expandable = largeTitle,
            progressiveBlur = backdrop != null,
            backdrop = backdrop,
            largeTitle = title,
            subtitle = subtitle,
            scrollBehavior = scrollBehavior,
            bandBrush = bandBrush,
            defaultWindowInsetsPadding = false,
            navigationIcon = navIcon,
            actions = actions,
            bottomContent = bottomContent,
        )
    } else {
        GlassTopAppBar(
            title = title,
            modifier = modifier,
            contentModifier = Modifier.padding(top = topInset),
            expandable = largeTitle,
            progressiveBlur = backdrop != null,
            backdrop = backdrop,
            largeTitle = title,
            subtitle = subtitle,
            scrollBehavior = scrollBehavior,
            bandBrush = bandBrush,
            defaultWindowInsetsPadding = false,
            navigationIcon = navIcon,
            actions = actions,
            bottomContent = bottomContent,
        )
    }
}

/**
 * 顶栏液态玻璃圆形图标按钮：继承 [GlassTopAppBar] 的材质与高光边，
 * 告别旧版纯灰实心大圆底。
 */
@Composable
fun BandBoxTopBarAction(
    icon: VariableSymbol,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = BandBoxTheme.palette
    GlassIconButton(
        onClick = onClick,
        modifier = modifier,
        size = 40.dp,
    ) {
        BandBoxIcon(
            icon = icon,
            contentDescription = contentDescription,
            modifier = Modifier.size(21.dp),
            tint = palette.textPrimary,
        )
    }
}
