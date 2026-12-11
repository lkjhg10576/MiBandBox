package com.lkjhg.bandbox.ui.backup

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lkjhg.bandbox.R
import com.lkjhg.bandbox.ui.components.BandBoxCard
import com.lkjhg.bandbox.ui.components.PageScaffold
import com.lkjhg.bandbox.ui.components.SectionTitle
import com.lkjhg.bandbox.ui.components.StatusChip
import com.lkjhg.bandbox.ui.theme.BandBoxTheme

/**
 * 数据备份与恢复（预留页）。
 *
 * 状态为「第二阶段接入」：状态卡 + 空态历史快照 + 两个灰色描边胶囊。
 * 描边胶囊视觉上不可用，点击只提示「第二阶段实现」，不执行任何备份 / 恢复动作。
 */
@Composable
fun BackupScreen(onBack: () -> Unit) {
    val palette = BandBoxTheme.palette

    PageScaffold(
        title = "数据备份与恢复",
        onBack = onBack,
        actions = {
            IconButton(onClick = {}, enabled = false) {
                Icon(
                    painter = painterResource(R.drawable.ic_more),
                    contentDescription = "更多",
                    tint = palette.textSecondary,
                )
            }
        },
    ) {
        BandBoxCard {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.fillMaxWidth(),
            ) {
                CircleBadge(
                    iconRes = R.drawable.ic_backup,
                    container = palette.surfaceSubtle,
                    tint = palette.textSecondary,
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    text = "数据备份将在第二阶段接入",
                    style = BandBoxTheme.typography.cardTitle,
                    color = palette.textPrimary,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "手环全量打包 · 冷启动原子恢复",
                    style = BandBoxTheme.typography.bodySecondary,
                    color = palette.textSecondary,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(8.dp))
                StatusChip(
                    text = "预留",
                    color = palette.textSecondary,
                    container = palette.surfaceSubtle,
                )
            }
        }

        SectionTitle("历史快照")
        BandBoxCard {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(72.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "暂无快照",
                    style = BandBoxTheme.typography.bodySecondary.copy(fontSize = 13.sp),
                    color = palette.textSecondary,
                )
            }
        }

        val context = LocalContext.current
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ReservedOutlineButton(
                text = "导出备份 (SAF)",
                modifier = Modifier.weight(1f),
            ) {
                showReservedToast(context)
            }
            ReservedOutlineButton(
                text = "导入本地备份",
                modifier = Modifier.weight(1f),
            ) {
                showReservedToast(context)
            }
        }
    }
}

/**
 * 灰色描边胶囊：视觉禁用态，点击只提示「第二阶段实现」。
 */
@Composable
private fun ReservedOutlineButton(
    text: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val palette = BandBoxTheme.palette
    Box(
        modifier = modifier
            .height(52.dp)
            .clip(RoundedCornerShape(999.dp))
            .border(1.dp, palette.divider, RoundedCornerShape(999.dp))
            .clickable { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = BandBoxTheme.typography.cardTitle,
            color = palette.textSecondary,
        )
    }
}

/**
 * 圆形图标底托（参考图 05 的状态卡样式）。
 */
@Composable
private fun CircleBadge(
    iconRes: Int,
    container: Color,
    tint: Color,
    size: Dp = 56.dp,
    iconSize: Dp = 32.dp,
) {
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(container),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(iconSize),
        )
    }
}

private fun showReservedToast(context: Context) {
    Toast.makeText(context, "第二阶段实现", Toast.LENGTH_SHORT).show()
}
