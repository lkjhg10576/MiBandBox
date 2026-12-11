package com.lkjhg.bandbox.ui.remote

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lkjhg.bandbox.R
import com.lkjhg.bandbox.ui.components.BandBoxCard
import com.lkjhg.bandbox.ui.components.IconTile
import com.lkjhg.bandbox.ui.components.PageScaffold
import com.lkjhg.bandbox.ui.components.SettingRow
import com.lkjhg.bandbox.ui.components.StatusChip
import com.lkjhg.bandbox.ui.theme.BandBoxTheme

/**
 * 五键翻页器（预留页）。
 *
 * 状态卡 + 禁用的无障碍开关 + 说明。本阶段不申请无障碍权限、不注册任何服务，
 * 全部能力标注为第二阶段。
 */
@Composable
fun RemoteScreen(onBack: () -> Unit) {
    val palette = BandBoxTheme.palette

    PageScaffold(title = "五键翻页器", onBack = onBack) {
        BandBoxCard {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.fillMaxWidth(),
            ) {
                IconTile(
                    iconRes = R.drawable.ic_remote,
                    contentDescription = null,
                    container = palette.surfaceSubtle,
                    tint = palette.textSecondary,
                    size = 56.dp,
                    iconSize = 32.dp,
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    text = "第二阶段实现 · 需要无障碍服务",
                    style = BandBoxTheme.typography.cardTitle,
                    color = palette.textPrimary,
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

        BandBoxCard {
            SettingRow(
                title = "无障碍服务",
                subtitle = "第二阶段实现",
                trailing = {
                    Switch(
                        checked = false,
                        onCheckedChange = null,
                        enabled = false,
                    )
                },
            )
        }

        Text(
            text = "手环五键 → 手机无障碍手势，本阶段不申请权限",
            style = BandBoxTheme.typography.bodySecondary.copy(fontSize = 13.sp),
            color = palette.textSecondary,
        )
    }
}
