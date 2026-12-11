package com.lkjhg.bandbox.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.lkjhg.bandbox.ui.theme.BandBoxTheme

/** 按压缩放幅度：1.0 → 0.98（仅视觉，不改变布局尺寸与点击行为）。 */
private const val PRESS_SCALE = 0.98f

/** 按压缩放时长（ms）。 */
private const val PRESS_SCALE_MS = 120

/**
 * 主按钮：胶囊实心，品牌色底。
 */
@Composable
fun PrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    iconRes: Int? = null,
    fillMaxWidth: Boolean = true,
    compact: Boolean = false,
) {
    val palette = BandBoxTheme.palette
    val widthModifier = if (fillMaxWidth) modifier.fillMaxWidth() else modifier
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) PRESS_SCALE else 1f,
        animationSpec = tween(durationMillis = PRESS_SCALE_MS),
        label = "primaryButtonPressScale",
    )
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = widthModifier
            .height(52.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            },
        interactionSource = interactionSource,
        shape = RoundedCornerShape(999.dp),
        contentPadding = if (compact) PaddingValues(horizontal = 6.dp) else ButtonDefaults.ContentPadding,
        colors = ButtonDefaults.buttonColors(
            containerColor = palette.brandPrimary,
            contentColor = Color.White,
            disabledContainerColor = palette.brandPrimary.copy(alpha = 0.4f),
            disabledContentColor = Color.White.copy(alpha = 0.7f),
        ),
    ) {
        if (iconRes != null) {
            Icon(painter = painterResource(iconRes), contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(text, style = BandBoxTheme.typography.cardTitle, maxLines = 1)
    }
}

/**
 * 次级按钮：胶囊描边，品牌色文字。
 *
 * [neutral] 为中性灰描边样式（细灰边 + 深灰图文），用于参考图里的次级文件选择等操作。
 */
@Composable
fun SecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    iconRes: Int? = null,
    fillMaxWidth: Boolean = true,
    neutral: Boolean = false,
    compact: Boolean = false,
) {
    val palette = BandBoxTheme.palette
    val widthModifier = if (fillMaxWidth) modifier.fillMaxWidth() else modifier
    val contentColor = if (neutral) palette.textSecondary else palette.brandPrimary
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) PRESS_SCALE else 1f,
        animationSpec = tween(durationMillis = PRESS_SCALE_MS),
        label = "secondaryButtonPressScale",
    )
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = widthModifier
            .height(52.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            },
        interactionSource = interactionSource,
        shape = RoundedCornerShape(999.dp),
        contentPadding = if (compact) PaddingValues(horizontal = 6.dp) else ButtonDefaults.ContentPadding,
        border = BorderStroke(1.dp, if (neutral) palette.textSecondary.copy(alpha = 0.45f) else palette.brandPrimary),
        colors = ButtonDefaults.outlinedButtonColors(
            contentColor = contentColor,
            disabledContentColor = contentColor.copy(alpha = 0.4f),
        ),
    ) {
        if (iconRes != null) {
            Icon(painter = painterResource(iconRes), contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(text, style = BandBoxTheme.typography.cardTitle, maxLines = 1)
    }
}
