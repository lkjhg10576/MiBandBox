package com.lkjhg.bandbox.ui.feeds

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.border
import androidx.compose.ui.text.font.FontWeight
import com.lkjhg.bandbox.ui.components.BandBoxDivider
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lkjhg.bandbox.R
import com.lkjhg.bandbox.feature.feeds.HotRssViewModel
import com.lkjhg.bandbox.ui.components.BandBoxCard
import com.lkjhg.bandbox.ui.components.IconTile
import com.lkjhg.bandbox.ui.components.SecondaryButton
import com.lkjhg.bandbox.ui.components.StatusChip
import com.lkjhg.bandbox.ui.theme.BandBoxTheme
import com.lkjhg.bandbox.ui.theme.FeatureColors
import com.lkjhg.bandbox.ui.components.BandBoxTextField
import com.lkjhg.bandbox.ui.components.BandBoxIcons


@Composable
internal fun HotFeedCard(
    state: HotRssViewModel.HotUiState,
    connected: Boolean,
    colors: FeatureColors,
    onSelectPlatform: (String) -> Unit,
    onRefresh: () -> Unit,
    onPush: () -> Unit,
    onToggleManager: () -> Unit,
    onSetEnabled: (String, Boolean) -> Unit,
    onMove: (String, Int) -> Unit,
    onReset: (String) -> Unit,
    onDailyHotInput: (String) -> Unit,
    onSaveDailyHot: () -> Unit,
    onTestDailyHot: () -> Unit,
) {
    val palette = BandBoxTheme.palette
    val context = LocalContext.current
    val snapshot = state.snapshot
    val enabled = state.statuses.filter { it.enabled }

    BandBoxCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconTile(
                icon = BandBoxIcons.Hot,
                contentDescription = null,
                container = colors.container,
                tint = colors.primary,
                size = 40.dp,
                iconSize = 24.dp,
            )
            Spacer(Modifier.width(12.dp))
            Text(
                text = "热搜榜",
                style = BandBoxTheme.typography.cardTitle,
                color = palette.textPrimary,
                modifier = Modifier.weight(1f),
            )
            StatusChip(
                text = when {
                    state.loading -> "刷新中"
                    snapshot == null -> "待加载"
                    snapshot.cached -> "缓存"
                    else -> "最新"
                },
                color = when {
                    state.loading || snapshot == null -> palette.textSecondary
                    snapshot.cached -> palette.statusWarning
                    else -> palette.statusConnected
                },
                container = when {
                    state.loading || snapshot == null -> palette.surfaceSubtle
                    snapshot.cached -> palette.statusWarningContainer
                    else -> palette.statusConnectedContainer
                },
            )
        }

        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (p in enabled) {
                SmallPill(
                    label = p.name,
                    selected = state.selectedPlatform == p.id,
                    onClick = { onSelectPlatform(p.id) },
                )
            }
            SmallPill(
                label = if (state.showManager) "收起管理" else "平台管理",
                selected = state.showManager,
                onClick = onToggleManager,
            )
        }

        if (state.showManager) {
            Spacer(Modifier.height(10.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(palette.surfaceSubtle)
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "平台独立启停与排序（默认仅开 V2EX 与 HN 热门；微博、抖音暂不接入直连）",
                    style = BandBoxTheme.typography.bodySecondary.copy(fontSize = 12.sp),
                    color = palette.textSecondary,
                )
                state.statuses.forEachIndexed { idx, st ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = st.name,
                                style = BandBoxTheme.typography.body,
                                color = palette.textPrimary,
                            )
                            Text(
                                text = buildString {
                                    append(st.note)
                                    if (st.blocked) append(" · 已停用")
                                    else if (st.lastError.isNotEmpty()) append(" · ${st.lastError}")
                                },
                                style = BandBoxTheme.typography.bodySecondary.copy(fontSize = 11.sp),
                                color = if (st.blocked) palette.stockUp else palette.textSecondary,
                            )
                        }
                        if (st.blocked || st.failCount >= 3) {
                            TextButton(
                                text = "重置",
                                onClick = { onReset(st.id) },
                                colors = compactTextButtonColors(),
                                insideMargin = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                minWidth = 40.dp,
                                minHeight = 36.dp,
                            )
                        }
                        if (idx > 0) {
                            TextButton(
                                text = "↑",
                                onClick = { onMove(st.id, -1) },
                                colors = compactTextButtonColors(),
                                insideMargin = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                minWidth = 40.dp,
                                minHeight = 36.dp,
                            )
                        }
                        if (idx < state.statuses.lastIndex) {
                            TextButton(
                                text = "↓",
                                onClick = { onMove(st.id, 1) },
                                colors = compactTextButtonColors(),
                                insideMargin = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                minWidth = 40.dp,
                                minHeight = 36.dp,
                            )
                        }
                        Switch(
                            checked = st.enabled,
                            onCheckedChange = { onSetEnabled(st.id, it) },
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "备用 DailyHotApi（可选，仅限自建公网 HTTPS，不预置第三方实例）",
                    style = BandBoxTheme.typography.bodySecondary.copy(fontSize = 12.sp),
                    color = palette.textSecondary,
                )
                BandBoxTextField(
                    value = state.dailyHotInput,
                    onValueChange = onDailyHotInput,
                    placeholder = "https://hot.example.com",
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SecondaryButton(
                        text = "保存地址",
                        onClick = onSaveDailyHot,
                        modifier = Modifier.weight(1f),
                        fillMaxWidth = false,
                        compact = true,
                    )
                    SecondaryButton(
                        text = if (state.testingDailyHot) "测试中…" else "连接测试",
                        onClick = onTestDailyHot,
                        modifier = Modifier.weight(1f),
                        enabled = !state.testingDailyHot,
                        fillMaxWidth = false,
                        compact = true,
                    )
                }
                state.dailyHotMessage?.let {
                    Text(
                        text = it,
                        style = BandBoxTheme.typography.bodySecondary.copy(fontSize = 12.sp),
                        color = if (it.startsWith("✗") || it.startsWith("仅支持") || it.startsWith("地址")) {
                            palette.stockUp
                        } else {
                            palette.statusConnected
                        },
                    )
                }
            }
        }

        Spacer(Modifier.height(10.dp))
        if (snapshot != null && snapshot.ok) {
            snapshot.items.forEachIndexed { idx, item ->
                if (idx > 0) BandBoxDivider(startIndent = 26.dp)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = item.url.isNotEmpty()) {
                            runCatching {
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(item.url)))
                            }
                        }
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Text(
                        text = "%02d".format(item.rank),
                        style = BandBoxTheme.typography.numeric.copy(fontSize = 13.sp),
                        color = if (item.rank <= 3) colors.primary else palette.textSecondary,
                        modifier = Modifier.width(26.dp),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = item.title,
                            style = BandBoxTheme.typography.body.copy(fontSize = 14.sp),
                            color = palette.textPrimary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val meta = listOfNotNull(
                            item.heat.takeIf { it.isNotEmpty() },
                            item.tag.takeIf { it.isNotEmpty() },
                        ).joinToString(" · ")
                        if (meta.isNotEmpty()) {
                            Text(
                                text = meta,
                                style = BandBoxTheme.typography.bodySecondary.copy(fontSize = 12.sp),
                                color = palette.textSecondary,
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = "来源 ${snapshot.src} · 更新 ${snapshot.fetchedAt}" + if (snapshot.cached) "（缓存）" else "",
                style = BandBoxTheme.typography.bodySecondary,
                color = if (snapshot.cached) palette.statusWarning else palette.textSecondary,
            )
        } else if (state.loading) {
            Text(
                text = "加载热搜中…",
                style = BandBoxTheme.typography.bodySecondary,
                color = palette.textSecondary,
            )
        } else {
            Text(
                text = "暂无榜单数据，点击「刷新」获取。",
                style = BandBoxTheme.typography.bodySecondary,
                color = palette.textSecondary,
            )
        }

        state.error?.let {
            Spacer(Modifier.height(6.dp))
            Text(text = it, style = BandBoxTheme.typography.bodySecondary, color = palette.stockUp)
        }
        if (!connected) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = "手环未连接：可在手机查看榜单，连接后可「同步到手环」。",
                style = BandBoxTheme.typography.bodySecondary,
                color = palette.textSecondary,
            )
        }

        Spacer(Modifier.height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SecondaryButton(
                text = if (state.loading) "刷新中…" else "刷新",
                onClick = onRefresh,
                modifier = Modifier.weight(1f),
                enabled = !state.loading,
                fillMaxWidth = false,
                compact = true,
            )
            SecondaryButton(
                text = if (state.pushing) "同步中…" else "同步到手环",
                onClick = onPush,
                modifier = Modifier.weight(1f),
                enabled = !state.pushing,
                fillMaxWidth = false,
                tonal = true,
                compact = true,
            )
        }
        state.notice?.let {
            Spacer(Modifier.height(6.dp))
            Text(
                text = it,
                style = BandBoxTheme.typography.bodySecondary,
                color = if (it.startsWith("同步失败")) palette.stockUp else palette.statusConnected,
            )
        }
    }
}

@Composable
internal fun SmallPill(label: String, selected: Boolean, onClick: () -> Unit) {
    val palette = BandBoxTheme.palette
    val container = if (selected) palette.brandPrimary else palette.surfaceSubtle
    val content = if (selected) Color.White else palette.textSecondary
    val shape = RoundedCornerShape(999.dp)
    Box(
        modifier = Modifier
            .height(34.dp)
            .clip(shape)
            .background(container)
            .then(
                if (!selected) {
                    Modifier.border(0.5.dp, palette.cardBorder, shape)
                } else {
                    Modifier
                },
            )
            .clickable { onClick() }
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = BandBoxTheme.typography.caption.copy(
                fontSize = 12.5.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            ),
            color = content,
        )
    }
}

@Composable
private fun compactTextButtonColors() = ButtonDefaults.textButtonColors(
    color = Color.Transparent,
    disabledColor = Color.Transparent,
    textColor = BandBoxTheme.palette.brandPrimary,
    disabledTextColor = BandBoxTheme.palette.textSecondary,
)
