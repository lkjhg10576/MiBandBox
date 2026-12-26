package com.lkjhg.bandbox.ui.transfer

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.lkjhg.bandbox.ui.Routes
import com.lkjhg.bandbox.ui.components.BandBoxCard
import com.lkjhg.bandbox.ui.components.BandBoxDivider
import com.lkjhg.bandbox.ui.components.BandBoxIcon
import com.lkjhg.bandbox.ui.components.BandBoxIcons
import com.lkjhg.bandbox.ui.components.IconTile
import com.lkjhg.bandbox.ui.components.PageScaffold
import com.lkjhg.bandbox.ui.components.SectionTitle
import com.lkjhg.bandbox.ui.components.StatusChip
import com.lkjhg.bandbox.ui.theme.BandBoxTheme
import com.lkjhg.bandbox.ui.theme.FeatureColors
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.symbol.VariableSymbol

/**
 * 传输枢纽（Tab 根页，统一左对齐大标题 + HyperOS 分组卡片列表）。
 */
@Composable
fun TransferHubScreen(onNavigate: (String) -> Unit) {
    val palette = BandBoxTheme.palette
    val features = BandBoxTheme.features

    PageScaffold(title = "传输", largeTitle = true) {
        SectionTitle(
            text = "插件同步",
            action = {
                StatusChip(
                    text = "4 项可用",
                    color = palette.statusConnected,
                    container = palette.statusConnectedContainer,
                    showDot = true,
                )
            },
        )
        BandBoxCard(contentPadding = PaddingValues(0.dp)) {
            TransferFeatureRow(
                title = "歌词本",
                subtitle = "在线搜歌词 · 逐字进度 · 专辑取色",
                icon = BandBoxIcons.Lyrics,
                colors = features.lyrics,
                onClick = { onNavigate(Routes.LYRICS) },
            )
            BandBoxDivider(startIndent = 72.dp, endIndent = 16.dp)
            TransferFeatureRow(
                title = "动态口令",
                subtitle = "TOTP 双向同步 · 时钟偏移校准",
                icon = BandBoxIcons.Totp,
                colors = features.totp,
                onClick = { onNavigate(Routes.OTP) },
            )
            BandBoxDivider(startIndent = 72.dp, endIndent = 16.dp)
            TransferFeatureRow(
                title = "二维码",
                subtitle = "推送 512 B 文本至手环收藏",
                icon = BandBoxIcons.QrCode,
                colors = features.qrcode,
                onClick = { onNavigate(Routes.QR) },
            )
            BandBoxDivider(startIndent = 72.dp, endIndent = 16.dp)
            TransferFeatureRow(
                title = "闪传便签",
                subtitle = "手机文本直达手环笔记本",
                icon = BandBoxIcons.Note,
                colors = features.note,
                onClick = { onNavigate(Routes.NOTE) },
            )
        }

        SectionTitle("系统直传")
        BandBoxCard(contentPadding = PaddingValues(0.dp)) {
            TransferFeatureRow(
                title = "剪贴板传入",
                subtitle = "读取剪贴板 · 支持磁贴与系统分享",
                icon = BandBoxIcons.PasteEditPoint,
                colors = features.clipboard,
                onClick = { onNavigate(Routes.CLIPBOARD) },
            )
        }

        Text(
            text = "所有同步操作均以手环保存回执为准；建议开启后台保活服务确保通道畅通。",
            style = BandBoxTheme.typography.caption.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Normal),
            color = palette.textSecondary,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

/**
 * 分组内功能行：超椭圆淡彩图标 + 标题/副标题 + 右侧轻量箭头，统一整行点击热区。
 */
@Composable
private fun TransferFeatureRow(
    title: String,
    subtitle: String,
    icon: VariableSymbol,
    colors: FeatureColors,
    onClick: () -> Unit,
) {
    val palette = BandBoxTheme.palette
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 68.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconTile(
            icon = icon,
            contentDescription = null,
            container = colors.container,
            tint = colors.primary,
            size = 44.dp,
            iconSize = 23.dp,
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
        Spacer(Modifier.width(8.dp))
        BandBoxIcon(
            icon = BandBoxIcons.Next,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
            tint = palette.textSecondary.copy(alpha = 0.6f),
            weight = 340f,
        )
    }
}
