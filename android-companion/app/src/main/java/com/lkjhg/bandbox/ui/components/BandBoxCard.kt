package com.lkjhg.bandbox.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import com.lkjhg.bandbox.ui.theme.BandBoxTheme

/** 按压缩放幅度：1.0 → 0.98。 */
private const val PRESS_SCALE = 0.98f

/** 按压缩放时长（ms）。 */
private const val PRESS_SCALE_MS = 120

/**
 * 主内容卡片：22dp 圆角，颜色取自色板（自动适配深色）。
 *
 * [onClick] 非空时附加按压缩放反馈（[MutableInteractionSource] + [collectIsPressedAsState]
 * + [animateFloatAsState] + [graphicsLayer]），仅视觉缩放、不改变布局尺寸与点击行为；
 * 点击事件与无障碍语义保持原样，指示效果仍取当前主题的 [LocalIndication]。
 */
@Composable
fun BandBoxCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    val palette = BandBoxTheme.palette
    val shape = RoundedCornerShape(22.dp)
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (onClick != null && pressed) PRESS_SCALE else 1f,
        animationSpec = tween(durationMillis = PRESS_SCALE_MS),
        label = "bandBoxCardPressScale",
    )
    val clickModifier = if (onClick != null) {
        modifier
            .clip(shape)
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
            ) { onClick() }
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
    } else {
        modifier
    }
    Surface(modifier = clickModifier, shape = shape, color = palette.surfaceCard) {
        Column(modifier = Modifier.padding(contentPadding), content = content)
    }
}
