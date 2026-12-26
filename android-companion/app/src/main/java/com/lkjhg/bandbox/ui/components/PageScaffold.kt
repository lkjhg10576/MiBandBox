package com.lkjhg.bandbox.ui.components

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.lkjhg.bandbox.ui.theme.BandBoxTheme
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior

/**
 * 通用页面骨架：HyperOS 双端穿透毛玻璃布局。
 *
 * - 滚动内容铺满全屏并挂载到页面级 `pageBackdrop`；
 * - 顶部 [BandBoxTopBar]（`GlassTopAppBar` + `progressiveBlur = true`）悬浮于内容上方，
 *   支持 [largeTitle] 左对齐大标题折叠与固定 [header]（如信息流的保活提示 + 分类分段栏）；
 * - 底部可选 [bottomBar] 包裹在 [GlassBottomOverlay] 渐进毛玻璃容器内，杜绝滚动文字穿透按钮；
 * - 顶部与底部避让高度均通过 `onSizeChanged` 动态实测，零写死、零遮挡。
 */
@Composable
fun PageScaffold(
    title: String,
    onBack: (() -> Unit)? = null,
    largeTitle: Boolean = false,
    actions: @Composable RowScope.() -> Unit = {},
    header: (@Composable ColumnScope.() -> Unit)? = null,
    bottomBar: (@Composable () -> Unit)? = null,
    scrollState: ScrollState = rememberScrollState(),
    content: @Composable ColumnScope.() -> Unit,
) {
    val palette = BandBoxTheme.palette
    val density = LocalDensity.current
    val topInset = LocalTopInset.current
    val bottomInset = LocalBottomInset.current

    // MiuixScrollBehavior 的嵌套滚动连接依赖顶栏测量后把 heightOffsetLimit 设成 -顶栏高，
    // 才会在顶栏收起后把剩余位移交给内容滚动。详情页不折叠顶栏（scrollBehavior 传 null），
    // 若仍创建并挂载该连接，limit 恒为初始值 -Float.MAX_VALUE，onPreScroll 会把每一次上滑
    // 全部当成「收起顶栏」消费掉，内容永远滚不动。因此只在 largeTitle 页面创建并挂载它。
    val scrollBehavior = if (largeTitle) MiuixScrollBehavior() else null
    val pageBackdrop = rememberSafeLayerBackdrop(backgroundColor = palette.background)
    val isScrolled by remember(scrollState) {
        derivedStateOf { scrollState.value > 2 }
    }

    // 以 topInset + largeTitle 为 key，并只记录展开态最大高度，避免滚动收起时 Spacer 缩水抖动。
    val minHeaderHeight = topInset + if (largeTitle) 104.dp else 54.dp
    var measuredHeaderHeight by remember(topInset, largeTitle, header != null) {
        mutableStateOf(if (header != null) minHeaderHeight + 104.dp else minHeaderHeight)
    }
    var measuredBottomHeight by remember(bottomInset, bottomBar != null) {
        mutableStateOf(if (bottomBar != null) bottomInset + 84.dp else bottomInset)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.background)
            .then(
                if (scrollBehavior != null) {
                    Modifier.nestedScroll(scrollBehavior.nestedScrollConnection)
                } else {
                    Modifier
                },
            ),
    ) {
        // 1) 全屏滚动内容层（挂载到 pageBackdrop 供顶栏与贴底操作条实时模糊采样）。
        Column(
            modifier = Modifier
                .fillMaxSize()
                .optionalLayerBackdrop(pageBackdrop)
                .verticalScroll(scrollState)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // 顶部占位：静止时内容紧贴顶栏下方并留 4dp 呼吸间距；上滑后平滑穿入顶栏玻璃下方。
            Spacer(Modifier.height(measuredHeaderHeight + 2.dp))
            content()
            // 底部占位：确保滚到底时最后一块内容完整露出在悬浮底栏或贴底操作条上方。
            Spacer(Modifier.height(measuredBottomHeight + 16.dp))
        }

        // 2) 顶部悬浮毛玻璃标题栏（+ 可选固定 header，如信息流提示条与分段控件）。
        BandBoxTopBar(
            title = title,
            onBack = onBack,
            largeTitle = largeTitle,
            backdrop = pageBackdrop,
            scrollBehavior = scrollBehavior,
            isContentScrolled = isScrolled,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .onSizeChanged { size ->
                    val h = with(density) { size.height.toDp() }
                    if (h > measuredHeaderHeight) measuredHeaderHeight = h
                },
            actions = actions,
            bottomContent = {
                if (header != null) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp)
                            .padding(top = 6.dp, bottom = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        content = header,
                    )
                }
            },
        )

        // 3) 底部可选渐进毛玻璃操作区。
        if (bottomBar != null) {
            GlassBottomOverlay(
                backdrop = pageBackdrop,
                modifier = Modifier.align(Alignment.BottomCenter),
                bottomPadding = bottomInset,
                onMeasuredHeight = { h ->
                    if (h > 0.dp) measuredBottomHeight = h
                },
            ) {
                bottomBar()
            }
        }
    }
}
