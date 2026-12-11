package com.lkjhg.bandbox.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import com.lkjhg.bandbox.ui.theme.BandBoxTheme

data class BottomTab(
    val route: String,
    val label: String,
    val iconRes: Int,
)

/** 选中态图标/文字缩放：1.06 = 轻微放大；走 graphicsLayer，不改变布局尺寸。 */
private const val SELECTED_SCALE = 1.06f

/** 选中指示条宽度：0 ↔ 26dp 过渡。 */
private val SELECTED_INDICATOR_WIDTH = 26.dp

/** 指示条高度。 */
private val INDICATOR_HEIGHT = 3.dp

/**
 * 底部主导航：4 个一级 Tab，图标 24dp + 标签 11sp，高度 64dp。
 *
 * 导航栏 Insets 由调用方负责（BandBoxApp 在外层 Column 上应用 `navigationBarsPadding()`），
 * 这样收起/展开时 Scaffold 的 innerPadding 才能跟随底栏高度逐帧变化。
 *
 * 选中态动效：颜色用 [animateColorAsState]、图标轻微缩放用 [animateFloatAsState]、
 * 顶部指示条宽度用 [animateDpAsState]（0↔26dp），时长/缓动统一取 [BandBoxTheme.motion]。
 * 缩放只作用于 graphicsLayer，不会引起布局跳动。
 */
@Composable
fun BandBoxBottomBar(
    tabs: List<BottomTab>,
    currentRoute: String,
    onSelect: (String) -> Unit,
) {
    val palette = BandBoxTheme.palette
    val motion = BandBoxTheme.motion
    Surface(color = palette.surfaceCard) {
        Column {
            Row(modifier = Modifier.fillMaxWidth().height(64.dp)) {
                tabs.forEach { tab ->
                    val selected = tab.route == currentRoute
                    // 系统关闭动画时退化为瞬时（durationMillis = 0）。
                    val tint by animateColorAsState(
                        targetValue = if (selected) palette.brandPrimary else palette.textSecondary,
                        animationSpec = tween(
                            durationMillis = if (motion.enabled) motion.color else 0,
                            easing = motion.easing,
                        ),
                        label = "tabTint",
                    )
                    val scale by animateFloatAsState(
                        targetValue = if (selected) SELECTED_SCALE else 1f,
                        animationSpec = tween(
                            durationMillis = if (motion.enabled) motion.scale else 0,
                            easing = motion.easing,
                        ),
                        label = "tabScale",
                    )
                    val indicatorWidth by animateDpAsState(
                        targetValue = if (selected) SELECTED_INDICATOR_WIDTH else 0.dp,
                        animationSpec = tween(
                            durationMillis = if (motion.enabled) motion.indicator else 0,
                            easing = motion.easing,
                        ),
                        label = "tabIndicator",
                    )
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                    ) {
                        // 顶部选中指示条：纯装饰，不参与语义。
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .width(indicatorWidth)
                                .height(INDICATOR_HEIGHT)
                                .clip(RoundedCornerShape(2.dp))
                                .background(palette.brandPrimary)
                                .clearAndSetSemantics { },
                        )
                        Column(
                            modifier = Modifier
                                // 必须铺满整个槽位：只给高度时 Box 默认按 TopStart 摆放，
                                // 图标会贴到槽位左上角、与居中的指示条错开。
                                .fillMaxSize()
                                .clickable { onSelect(tab.route) }
                                .graphicsLayer {
                                    scaleX = scale
                                    scaleY = scale
                                },
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Icon(
                                painter = painterResource(tab.iconRes),
                                contentDescription = tab.label,
                                tint = tint,
                                modifier = Modifier.size(24.dp),
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = tab.label,
                                style = BandBoxTheme.typography.tabLabel,
                                color = tint,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
    }
}
