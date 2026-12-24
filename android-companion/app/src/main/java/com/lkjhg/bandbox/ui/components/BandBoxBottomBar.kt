package com.lkjhg.bandbox.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.lkjhg.bandbox.ui.theme.BandBoxTheme
import top.yukonga.miuix.kmp.basic.NavigationBar
import top.yukonga.miuix.kmp.basic.NavigationBarDefaults
import top.yukonga.miuix.kmp.basic.NavigationBarItem
import top.yukonga.miuix.kmp.symbol.SymbolWeights
import top.yukonga.miuix.kmp.symbol.VariableSymbol
import top.yukonga.miuix.kmp.symbol.toImageVector

data class BottomTab(
    val route: String,
    val label: String,
    val icon: VariableSymbol,
)

/**
 * 底部主导航：Miuix NavigationBar（HyperOS 图标 26dp + 12sp 标签、选中加粗）。
 *
 * 导航栏自己处理底部导航条 Insets 并铺底色；外层只负责页面过渡几何。
 */
@Composable
fun BandBoxBottomBar(
    tabs: List<BottomTab>,
    currentRoute: String,
    onSelect: (String) -> Unit,
) {
    val palette = BandBoxTheme.palette
    NavigationBar(
        color = palette.surfaceCard,
        showDivider = true,
        defaultWindowInsetsPadding = true,
    ) {
        tabs.forEach { tab ->
            val icon = remember(tab.icon) {
                tab.icon.toImageVector(weight = SymbolWeights.Medium)
            }
            NavigationBarItem(
                selected = tab.route == currentRoute,
                onClick = { onSelect(tab.route) },
                icon = icon,
                label = tab.label,
                colors = NavigationBarDefaults.navigationBarItemColors(
                    unselectedContentColor = palette.textSecondary,
                    selectedContentColor = palette.brandPrimary,
                ),
            )
        }
    }
}
