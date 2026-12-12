package com.lkjhg.bandbox.ui.transfer

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lkjhg.bandbox.R
import com.lkjhg.bandbox.ui.Routes
import com.lkjhg.bandbox.ui.components.BandBoxCard
import com.lkjhg.bandbox.ui.components.IconTile
import com.lkjhg.bandbox.ui.components.PageScaffold
import com.lkjhg.bandbox.ui.theme.BandBoxTheme
import com.lkjhg.bandbox.ui.theme.FeatureColors

/**
 * 传输枢纽（Tab 根页，无返回）。
 *
 * 插件能力（歌词 / 动态口令 / 二维码 / 闪传便签）与剪贴板传入均已开放，
 * 全部为可点击的真实功能入口。
 */
@Composable
fun TransferHubScreen(onNavigate: (String) -> Unit) {
    val palette = BandBoxTheme.palette
    val features = BandBoxTheme.features

    PageScaffold(title = "传输") {
        Text(
            text = "能力总览 · 均可用",
            style = BandBoxTheme.typography.bodySecondary.copy(fontSize = 13.sp),
            color = palette.textSecondary,
        )

        TransferFeatureRow(
            title = "歌词",
            subtitle = "LRC 文件 · 分片推送",
            iconRes = R.drawable.ic_lyrics,
            colors = features.lyrics,
            onClick = { onNavigate(Routes.LYRICS) },
        )
        TransferFeatureRow(
            title = "动态口令",
            subtitle = "TOTP 双向同步",
            iconRes = R.drawable.ic_totp,
            colors = features.totp,
            onClick = { onNavigate(Routes.OTP) },
        )
        TransferFeatureRow(
            title = "二维码",
            subtitle = "512 B 文本",
            iconRes = R.drawable.ic_qrcode,
            colors = features.qrcode,
            onClick = { onNavigate(Routes.QR) },
        )
        TransferFeatureRow(
            title = "闪传便签",
            subtitle = "笔记本闪传",
            iconRes = R.drawable.ic_note,
            colors = features.note,
            onClick = { onNavigate(Routes.NOTE) },
        )

        TransferFeatureRow(
            title = "剪贴板传入",
            subtitle = "读取手机剪贴板 · 推送至手环",
            iconRes = R.drawable.ic_clipboard,
            colors = features.clipboard,
            onClick = { onNavigate(Routes.CLIPBOARD) },
        )
    }
}

/**
 * 功能行卡：左侧彩色图标底托 + 标题 16sp + 副题 12sp + 右侧 chevron。
 * 整卡可点，高度 ≥ 64dp。
 */
@Composable
private fun TransferFeatureRow(
    title: String,
    subtitle: String,
    iconRes: Int,
    colors: FeatureColors,
    onClick: () -> Unit,
) {
    val palette = BandBoxTheme.palette
    BandBoxCard(onClick = onClick) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 64.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconTile(
                iconRes = iconRes,
                contentDescription = null,
                container = colors.container,
                tint = colors.primary,
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = BandBoxTheme.typography.cardTitle,
                    color = palette.textPrimary,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = BandBoxTheme.typography.bodySecondary,
                    color = palette.textSecondary,
                )
            }
            Icon(
                painter = painterResource(R.drawable.ic_chevron),
                contentDescription = null,
                tint = palette.textSecondary,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

