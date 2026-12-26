package com.lkjhg.bandbox.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lkjhg.bandbox.ui.theme.BandBoxTheme
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.squircle.squircleSurface

/**
 * HyperOS 连续轨道分段滑块控件。
 *
 * 替代旧版「高饱和蓝块 + 粗描边灰框」按钮组，统一信息流、歌词、便签等页面的分段切换视觉：
 * - 柔和连续轨道 + 白色/深灰悬浮指示滑块 + 弹性位移动画；
 * - 极轻的微投影与内描边，不抢页面主操作按钮的视觉焦点。
 */
@Composable
fun BandBoxSegmentedControl(
    labels: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    height: Dp = 40.dp,
    trackColor: Color = BandBoxTheme.palette.surfaceSubtle,
    thumbColor: Color = if (BandBoxTheme.palette.isDark) Color(0xFF3A3E48) else Color.White,
) {
    if (labels.isEmpty()) return
    val palette = BandBoxTheme.palette
    val safeIndex = selectedIndex.coerceIn(0, labels.lastIndex)
    val trackPadding = 3.dp
    val outerCorner = height / 2.9f
    val innerCorner = (height - trackPadding * 2) / 2.9f
    val thumbShape = remember(innerCorner) { RoundedCornerShape(innerCorner) }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .squircleSurface(
                color = trackColor,
                cornerRadius = outerCorner,
            )
            .squircleBorder(
                width = 0.5.dp,
                color = palette.cardBorder,
                cornerRadius = outerCorner,
            )
            .padding(trackPadding)
            .selectableGroup(),
    ) {
        val segmentWidth = maxWidth / labels.size
        val indicatorOffset by animateDpAsState(
            targetValue = segmentWidth * safeIndex,
            animationSpec = spring(
                dampingRatio = 0.85f,
                stiffness = Spring.StiffnessMediumLow,
            ),
            label = "segmentOffset",
        )

        // 悬浮白色滑块（浅色带极轻投影，深色带微弱亮边）。
        Box(
            modifier = Modifier
                .offset(x = indicatorOffset)
                .width(segmentWidth)
                .fillMaxHeight()
                .shadow(
                    elevation = if (palette.isDark) 0.dp else 2.5.dp,
                    shape = thumbShape,
                    ambientColor = Color.Black.copy(alpha = 0.08f),
                    spotColor = Color.Black.copy(alpha = 0.10f),
                )
                .squircleSurface(
                    color = thumbColor,
                    cornerRadius = innerCorner,
                )
                .squircleBorder(
                    width = 0.5.dp,
                    color = if (palette.isDark) Color(0x28FFFFFF) else Color(0x0A000000),
                    cornerRadius = innerCorner,
                ),
        )

        Row(modifier = Modifier.fillMaxSize()) {
            labels.forEachIndexed { index, label ->
                val selected = index == safeIndex
                val textColor by animateColorAsState(
                    targetValue = when {
                        !enabled -> palette.textSecondary.copy(alpha = 0.45f)
                        selected -> palette.textPrimary
                        else -> palette.textSecondary
                    },
                    label = "segmentTextColor",
                )
                val interactionSource = remember { MutableInteractionSource() }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clickable(
                            interactionSource = interactionSource,
                            indication = null,
                            enabled = enabled,
                            role = Role.Tab,
                            onClick = { if (!selected) onSelect(index) },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label,
                        style = BandBoxTheme.typography.bodySecondary.copy(
                            fontSize = 13.sp,
                            lineHeight = 18.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        ),
                        color = textColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
            }
        }
    }
}
