package com.lkjhg.bandbox.ui.clipboard

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lkjhg.bandbox.R
import com.lkjhg.bandbox.ui.components.BandBoxCard
import com.lkjhg.bandbox.ui.components.BandBoxDivider
import com.lkjhg.bandbox.ui.components.PageScaffold
import com.lkjhg.bandbox.ui.components.PrimaryButton
import com.lkjhg.bandbox.ui.components.SectionTitle
import com.lkjhg.bandbox.ui.components.SettingRow
import com.lkjhg.bandbox.ui.theme.BandBoxTheme

/**
 * 剪贴板传入（预留页）。
 *
 * 结构照 03 参考图右屏：禁用的大文本框 + 双限计数 + 禁用的主发送按钮 + 快捷触发方式。
 * 本阶段不读取剪贴板、不发送任何数据，全部能力标注为第二阶段。
 */
@Composable
fun ClipboardScreen(onBack: () -> Unit) {
    val palette = BandBoxTheme.palette

    PageScaffold(
        title = "剪贴板传入",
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
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(180.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(palette.surfaceSubtle)
                .border(1.dp, palette.divider, RoundedCornerShape(18.dp))
                .padding(16.dp),
        ) {
            Text(
                text = "第二阶段实现后可在此预览剪贴板内容",
                style = BandBoxTheme.typography.bodySecondary.copy(fontSize = 13.sp),
                color = palette.textSecondary,
            )
        }

        Text(
            text = "0 / 1000 字 · 0 / 3072 B",
            style = BandBoxTheme.typography.numeric,
            color = palette.textSecondary,
            textAlign = TextAlign.End,
            modifier = Modifier.fillMaxWidth(),
        )

        PrimaryButton(
            text = "发送到手环",
            onClick = {},
            enabled = false,
            iconRes = R.drawable.ic_send,
        )

        SectionTitle("快捷触发方式")
        BandBoxCard {
            SettingRow(
                title = "控制中心磁贴",
                trailing = {
                    Text(
                        text = "预留",
                        style = BandBoxTheme.typography.bodySecondary,
                        color = palette.textSecondary,
                    )
                },
            )
            BandBoxDivider()
            SettingRow(
                title = "系统分享菜单",
                subtitle = "选中文字直接分享至手环",
            )
        }
    }
}
