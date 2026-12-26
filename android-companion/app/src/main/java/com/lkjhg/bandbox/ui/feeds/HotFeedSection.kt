package com.lkjhg.bandbox.ui.feeds

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lkjhg.bandbox.feature.feeds.HotRssViewModel
import com.lkjhg.bandbox.ui.components.BandBoxCard
import com.lkjhg.bandbox.ui.components.BandBoxDivider
import com.lkjhg.bandbox.ui.components.BandBoxIcon
import com.lkjhg.bandbox.ui.components.BandBoxIcons
import com.lkjhg.bandbox.ui.components.SecondaryButton
import com.lkjhg.bandbox.ui.theme.BandBoxTheme
import com.lkjhg.bandbox.ui.theme.FeatureColors
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.Text

/**
 * 热搜榜主页（V2 改版）。
 *
 * - 「管理平台」始终固定在标题栏右侧，无须横向滑动；
 * - 平台切换改为「当前平台名称 + 下拉箭头」按钮，点击弹出平台选择面板；
 * - 前三名暖色等宽排名数字，其余弱化次级色；标题最多两行，热度与标签无数据时不占位。
 */
@Composable
internal fun HotFeedSection(
    state: HotRssViewModel.HotUiState,
    connected: Boolean,
    colors: FeatureColors,
    onOpenPicker: () -> Unit,
    onOpenManager: () -> Unit,
    onRefresh: () -> Unit,
    onPush: () -> Unit,
) {
    val palette = BandBoxTheme.palette
    val context = LocalContext.current
    val snapshot = state.snapshot
    val enabled = state.statuses.filter { it.enabled }
    val currentName = enabled.firstOrNull { it.id == state.selectedPlatform }?.name
        ?: snapshot?.name?.takeIf { it.isNotBlank() }
        ?: "选择平台"

    BandBoxCard {
        // 标题行：「热搜榜」+ 右侧常驻「管理平台」
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "热搜榜",
                style = BandBoxTheme.typography.cardTitle.copy(fontSize = 18.sp),
                color = palette.textPrimary,
                modifier = Modifier.weight(1f),
            )
            FeedActionTextButton(
                text = "管理平台",
                onClick = onOpenManager,
            )
        }

        if (enabled.isEmpty()) {
            FeedEmptyState(
                icon = BandBoxIcons.Hot,
                title = "还没有启用热搜平台",
                subtitle = "开启至少一个平台即可浏览榜单",
                actionLabel = "管理平台",
                onAction = onOpenManager,
            )
        } else {
            Spacer(Modifier.height(4.dp))
            // 当前平台下拉切换器 + 右侧轻量更新时间。
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier
                        .heightIn(min = 40.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(palette.surfaceSubtle)
                        .clickable(role = Role.Button, onClick = onOpenPicker)
                        .padding(start = 14.dp, end = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = currentName,
                        style = BandBoxTheme.typography.bodySecondary.copy(
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    BandBoxIcon(
                        icon = BandBoxIcons.ChevronRight,
                        contentDescription = "切换平台",
                        modifier = Modifier
                            .size(14.dp)
                            .rotate(90f),
                        tint = palette.textSecondary,
                    )
                }

                Spacer(Modifier.weight(1f))

                if (state.loading) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        InfiniteProgressIndicator(modifier = Modifier.size(14.dp))
                        Text(
                            text = "刷新中",
                            style = BandBoxTheme.typography.caption.copy(fontWeight = FontWeight.Normal),
                            color = palette.textSecondary,
                        )
                    }
                } else if (snapshot != null && snapshot.ok) {
                    val time = FeedFormatters.clockOnly(snapshot.fetchedAt)
                    val label = buildString {
                        append("更新于 ")
                        append(time)
                        if (snapshot.cached) append(" · 缓存")
                    }
                    Text(
                        text = label,
                        style = BandBoxTheme.typography.caption.copy(
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Normal,
                        ),
                        color = if (snapshot.cached) palette.statusWarning else palette.textSecondary,
                        maxLines = 1,
                    )
                }
            }

            Spacer(Modifier.height(10.dp))

            if (snapshot != null && snapshot.ok && snapshot.items.isNotEmpty()) {
                snapshot.items.forEachIndexed { idx, item ->
                    if (idx > 0) BandBoxDivider(startIndent = 32.dp)
                    val hasUrl = item.url.isNotEmpty()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .then(
                                if (hasUrl) {
                                    Modifier.clickable {
                                        try {
                                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(item.url)))
                                        } catch (_: Exception) {
                                        }
                                    }
                                } else {
                                    Modifier
                                },
                            )
                            .padding(vertical = 9.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Text(
                            text = "%02d".format(item.rank),
                            style = BandBoxTheme.typography.numeric.copy(
                                fontSize = 14.sp,
                                lineHeight = 20.sp,
                                fontWeight = if (item.rank <= 3) FontWeight.Bold else FontWeight.Medium,
                            ),
                            color = if (item.rank <= 3) colors.primary else palette.textSecondary,
                            modifier = Modifier.width(32.dp),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = item.title,
                                style = BandBoxTheme.typography.body.copy(
                                    fontSize = 15.sp,
                                    lineHeight = 21.sp,
                                    fontWeight = FontWeight.Normal,
                                ),
                                color = palette.textPrimary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val meta = listOfNotNull(
                                item.heat.takeIf { it.isNotEmpty() },
                                item.tag.takeIf { it.isNotEmpty() },
                            ).joinToString(" · ")
                            if (meta.isNotEmpty()) {
                                Spacer(Modifier.height(3.dp))
                                Text(
                                    text = meta,
                                    style = BandBoxTheme.typography.caption.copy(
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Normal,
                                    ),
                                    color = palette.textSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }

                // 底部来源集中展示
                val srcLabel = hotSourceDisplayLabel(snapshot.src)
                if (srcLabel.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "来源 $srcLabel",
                        style = BandBoxTheme.typography.caption.copy(
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Normal,
                        ),
                        color = palette.textSecondary.copy(alpha = 0.85f),
                    )
                }
            } else if (state.loading) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 36.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "加载榜单中…",
                        style = BandBoxTheme.typography.bodySecondary,
                        color = palette.textSecondary,
                    )
                }
            } else {
                FeedEmptyState(
                    icon = BandBoxIcons.Hot,
                    title = "暂无榜单数据",
                    subtitle = state.error ?: "请检查网络后刷新重试",
                    actionLabel = "刷新榜单",
                    onAction = onRefresh,
                )
            }

            state.error?.takeIf { snapshot != null && snapshot.ok }?.let { err ->
                Spacer(Modifier.height(8.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    BandBoxIcon(
                        icon = BandBoxIcons.Error,
                        contentDescription = null,
                        modifier = Modifier.size(13.dp),
                        tint = palette.statusWarning,
                    )
                    Text(
                        text = err,
                        style = BandBoxTheme.typography.caption.copy(fontWeight = FontWeight.Normal),
                        color = palette.statusWarning,
                    )
                }
            }

            if (snapshot != null && snapshot.ok) {
                Spacer(Modifier.height(14.dp))
                SecondaryButton(
                    text = if (state.pushing) "同步中…" else "同步到手环",
                    onClick = onPush,
                    enabled = !state.pushing,
                    tonal = true,
                    fillMaxWidth = true,
                )
                if (!connected) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "手环未连接，连接后可同步到手环",
                        style = BandBoxTheme.typography.caption.copy(fontWeight = FontWeight.Normal),
                        color = palette.textSecondary,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

private fun hotSourceDisplayLabel(src: String): String = when (src) {
    "v2ex" -> "V2EX 官方接口"
    "hn" -> "Algolia HN Search"
    "baidu" -> "百度热搜"
    "zhihu" -> "知乎热榜"
    "toutiao" -> "今日头条"
    "juejin" -> "掘金热榜"
    "bili_hot" -> "哔哩哔哩热词"
    "bili_video" -> "哔哩哔哩热门"
    "netease" -> "网易新闻"
    "dailyhotapi" -> "自建 DailyHotApi"
    else -> src
}
