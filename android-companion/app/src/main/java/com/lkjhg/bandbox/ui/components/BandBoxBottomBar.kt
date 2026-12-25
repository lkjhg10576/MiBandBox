package com.lkjhg.bandbox.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.lkjhg.bandbox.ui.theme.BandBoxTheme
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.glass.GlassNavigationBar
import top.yukonga.miuix.kmp.glass.GlassNavigationBarDefaults
import top.yukonga.miuix.kmp.glass.GlassNavigationItem
import top.yukonga.miuix.kmp.symbol.SymbolWeights
import top.yukonga.miuix.kmp.symbol.VariableSymbol
import top.yukonga.miuix.kmp.symbol.toImageVector

data class BottomTab(
    val route: String,
    val label: String,
    val icon: VariableSymbol,
)

/**
 * 底部主导航：Miuix [GlassNavigationBar] 悬浮液态玻璃胶囊。
 *
 * - 支持 Android 13+ 实时 AGSL 模糊折射 + 高光边缘描边 + 柔和悬浮投影；
 * - 指示胶囊拖拽跟手 + 弹性落定；
 * - 传入 [backdrop] 必须来自页面层兄弟容器（由 [com.lkjhg.bandbox.ui.BandBoxApp] 提供），防止自采样；
 * - 低版本自动优雅回退为高质感圆角胶囊底色。
 */
@Composable
fun BandBoxBottomBar(
    tabs: List<BottomTab>,
    currentRoute: String,
    onSelect: (String) -> Unit,
    backdrop: Backdrop? = LocalAppBackdrop.current,
    modifier: Modifier = Modifier,
) {
    val palette = BandBoxTheme.palette
    val items = remember(tabs) {
        tabs.map { tab ->
            GlassNavigationItem(
                icon = tab.icon.toImageVector(weight = SymbolWeights.Medium),
                label = tab.label,
                contentDescription = tab.label,
            )
        }
    }
    val selectedIndex = remember(tabs, currentRoute) {
        tabs.indexOfFirst { it.route == currentRoute }.coerceAtLeast(0)
    }

    GlassNavigationBar(
        items = items,
        selectedIndex = selectedIndex,
        onSelect = { index ->
            tabs.getOrNull(index)?.let { onSelect(it.route) }
        },
        backdrop = backdrop,
        modifier = modifier,
        defaultWindowInsetsPadding = true,
        height = 58.dp,
        indicatorColor = if (palette.isDark) {
            Color.White.copy(alpha = 0.14f)
        } else {
            palette.brandPrimary.copy(alpha = 0.10f)
        },
        indicatorPressedColor = if (palette.isDark) {
            Color.White.copy(alpha = 0.24f)
        } else {
            palette.brandPrimary.copy(alpha = 0.18f)
        },
        selectedColor = palette.brandPrimary,
        unselectedColor = palette.textSecondary,
        material = GlassNavigationBarDefaults.material(),
        stroke = GlassNavigationBarDefaults.stroke(),
    )
}
