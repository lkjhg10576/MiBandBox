package com.lkjhg.bandbox.ui.feeds

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lkjhg.bandbox.feature.feeds.HotRssViewModel
import com.lkjhg.bandbox.feature.feeds.RssArticle
import com.lkjhg.bandbox.ui.components.BandBoxCard
import com.lkjhg.bandbox.ui.components.BandBoxDivider
import com.lkjhg.bandbox.ui.components.BandBoxIcon
import com.lkjhg.bandbox.ui.components.BandBoxIcons
import com.lkjhg.bandbox.ui.components.SecondaryButton
import com.lkjhg.bandbox.ui.theme.BandBoxTheme
import com.lkjhg.bandbox.ui.theme.FeatureColors
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.squircle.squircleSurface

/**
 * RSS 阅读主页（V2 改版）。
 *
 * - 「管理订阅」始终固定在标题栏右侧；
 * - 「全部未读 / 最近阅读 / 按来源⌄」等宽分段排列，按来源弹出底部搜索选择面板；
 * - 未读用圆点 + 稍高字重区分，去掉每行重复的「未读」文字；
 * - 相对时间：今天 HH:mm / 昨天 / MM-dd；保留续读、仅摘要与阅读进度。
 */
@Composable
internal fun RssFeedSection(
    state: HotRssViewModel.RssUiState,
    connected: Boolean,
    colors: FeatureColors,
    feedNameOf: (String) -> String,
    onSelectFilter: (filter: String, fid: String) -> Unit,
    onOpenSourcePicker: () -> Unit,
    onOpenManager: () -> Unit,
    onOpenAddFeed: () -> Unit,
    onRefreshAll: () -> Unit,
    onPush: () -> Unit,
    onOpenArticle: (RssArticle, Boolean) -> Unit,
) {
    val palette = BandBoxTheme.palette
    val now = remember(state.articles.size, state.refreshing) { System.currentTimeMillis() }
    val enabledFeeds = state.feeds.filter { it.enabled }
    val selectedFeedLabel = if (state.filter == "feed" && state.selectedFid.isNotEmpty()) {
        feedNameOf(state.selectedFid).take(6)
    } else {
        "按来源"
    }

    BandBoxCard {
        // 标题行：「RSS 阅读」+ 未读计数 + 右侧常驻「管理订阅」
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "RSS 阅读",
                        style = BandBoxTheme.typography.cardTitle.copy(fontSize = 18.sp),
                        color = palette.textPrimary,
                    )
                    if (state.refreshing) {
                        InfiniteProgressIndicator(modifier = Modifier.size(14.dp))
                    }
                }
                if (state.feeds.isNotEmpty()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = if (state.refreshing) "正在同步订阅…" else "${state.totalUnread} 篇未读",
                        style = BandBoxTheme.typography.caption.copy(
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Normal,
                        ),
                        color = palette.textSecondary,
                    )
                }
            }
            FeedActionTextButton(
                text = "管理订阅",
                onClick = onOpenManager,
            )
        }

        Spacer(Modifier.height(10.dp))

        // 等宽三段筛选：全部未读 / 最近阅读 / 按来源⌄
        RssFilterBar(
            filter = state.filter,
            sourceLabel = selectedFeedLabel,
            onSelectUnread = { onSelectFilter("unread", "") },
            onSelectRecent = { onSelectFilter("recent", "") },
            onOpenSourcePicker = onOpenSourcePicker,
        )

        Spacer(Modifier.height(10.dp))

        when {
            state.feeds.isEmpty() && !state.localLoading -> {
                FeedEmptyState(
                    icon = BandBoxIcons.Rss,
                    title = "还没有订阅源",
                    subtitle = "从精选列表添加，或输入自定义 HTTPS 地址",
                    actionLabel = "添加订阅",
                    onAction = onOpenAddFeed,
                )
            }
            enabledFeeds.isEmpty() && state.filter == "unread" && !state.localLoading -> {
                FeedEmptyState(
                    icon = BandBoxIcons.Rss,
                    title = "已停用全部订阅",
                    subtitle = "打开订阅管理重新启用需要的来源",
                    actionLabel = "管理订阅",
                    onAction = onOpenManager,
                )
            }
            state.articles.isEmpty() && state.localLoading -> {
                Box(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 32.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "读取本地文章…",
                        style = BandBoxTheme.typography.bodySecondary,
                        color = palette.textSecondary,
                    )
                }
            }
            state.articles.isEmpty() -> {
                val (emptyTitle, emptySub) = when (state.filter) {
                    "recent" -> "还没有阅读记录" to "打开任意文章后将出现在这里"
                    "feed" -> "该来源暂无文章" to "点击下方刷新获取最新内容"
                    else -> "暂无未读文章" to "刷新订阅以检查最新更新"
                }
                FeedEmptyState(
                    icon = BandBoxIcons.Rss,
                    title = emptyTitle,
                    subtitle = emptySub,
                    actionLabel = if (state.filter == "recent") null else "刷新全部",
                    onAction = if (state.filter == "recent") null else onRefreshAll,
                )
            }
            else -> {
                state.articles.forEachIndexed { idx, article ->
                    if (idx > 0) BandBoxDivider(startIndent = 14.dp)
                    RssArticleRowV2(
                        article = article,
                        sourceName = feedNameOf(article.fid),
                        nowMillis = now,
                        accentColor = palette.brandPrimary,
                        onOpen = { onOpenArticle(article, false) },
                        onResume = { onOpenArticle(article, true) },
                    )
                }
            }
        }

        state.error?.takeIf { state.articles.isNotEmpty() }?.let { err ->
            Spacer(Modifier.height(8.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                BandBoxIcon(
                    icon = BandBoxIcons.Error,
                    contentDescription = null,
                    modifier = Modifier.size(13.dp),
                    tint = palette.stockUp,
                )
                Text(
                    text = err,
                    style = BandBoxTheme.typography.caption.copy(fontWeight = FontWeight.Normal),
                    color = palette.stockUp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        if (enabledFeeds.isNotEmpty()) {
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
                    text = "手环未连接，可在手机阅读全文，连接后可同步目录",
                    style = BandBoxTheme.typography.caption.copy(fontWeight = FontWeight.Normal),
                    color = palette.textSecondary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun RssFilterBar(
    filter: String,
    sourceLabel: String,
    onSelectUnread: () -> Unit,
    onSelectRecent: () -> Unit,
    onOpenSourcePicker: () -> Unit,
) {
    val palette = BandBoxTheme.palette
    val selectedIndex = when (filter) {
        "recent" -> 1
        "feed" -> 2
        else -> 0
    }
    val height = 38.dp
    val trackPadding = 3.dp
    val outerCorner = height / 2.9f
    val innerCorner = (height - trackPadding * 2) / 2.9f
    val thumbShape = remember(innerCorner) { RoundedCornerShape(innerCorner) }
    val trackColor = palette.surfaceSubtle
    val thumbColor = if (palette.isDark) Color(0xFF3A3E48) else Color.White

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .height(height)
            .squircleSurface(color = trackColor, cornerRadius = outerCorner)
            .squircleBorder(width = 0.5.dp, color = palette.cardBorder, cornerRadius = outerCorner)
            .padding(trackPadding)
            .selectableGroup(),
    ) {
        val segWidth = maxWidth / 3f
        val offset by animateDpAsState(
            targetValue = segWidth * selectedIndex,
            animationSpec = spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMediumLow),
            label = "rssFilterOffset",
        )
        Box(
            modifier = Modifier
                .offset(x = offset)
                .width(segWidth)
                .fillMaxHeight()
                .shadow(
                    elevation = if (palette.isDark) 0.dp else 2.5.dp,
                    shape = thumbShape,
                    ambientColor = Color.Black.copy(alpha = 0.08f),
                    spotColor = Color.Black.copy(alpha = 0.10f),
                )
                .squircleSurface(color = thumbColor, cornerRadius = innerCorner)
                .squircleBorder(
                    width = 0.5.dp,
                    color = if (palette.isDark) Color(0x28FFFFFF) else Color(0x0A000000),
                    cornerRadius = innerCorner,
                ),
        )
        Row(modifier = Modifier.fillMaxSize()) {
            RssFilterSegment("全部未读", selected = selectedIndex == 0, onClick = onSelectUnread, modifier = Modifier.weight(1f))
            RssFilterSegment("最近阅读", selected = selectedIndex == 1, onClick = onSelectRecent, modifier = Modifier.weight(1f))
            RssFilterSegment(
                label = sourceLabel,
                selected = selectedIndex == 2,
                showChevron = true,
                onClick = onOpenSourcePicker,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun RssFilterSegment(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    showChevron: Boolean = false,
) {
    val palette = BandBoxTheme.palette
    val textColor by animateColorAsState(
        targetValue = if (selected) palette.textPrimary else palette.textSecondary,
        label = "rssFilterTextColor",
    )
    Row(
        modifier = modifier
            .fillMaxHeight()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Tab,
                onClick = onClick,
            )
            .padding(horizontal = 4.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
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
            modifier = Modifier.weight(1f, fill = false),
        )
        if (showChevron) {
            Spacer(Modifier.width(3.dp))
            BandBoxIcon(
                icon = BandBoxIcons.ChevronRight,
                contentDescription = null,
                modifier = Modifier
                    .size(12.dp)
                    .rotate(90f),
                tint = textColor,
            )
        }
    }
}

@Composable
private fun RssArticleRowV2(
    article: RssArticle,
    sourceName: String,
    nowMillis: Long,
    accentColor: Color,
    onOpen: () -> Unit,
    onResume: () -> Unit,
) {
    val palette = BandBoxTheme.palette
    val isRead = article.readState == RssArticle.STATE_READ
    val hasResume = article.readOffset > 0 && !isRead
    val timeStr = FeedFormatters.formatRelativeRssTime(
        epochMillis = article.pubAtMillis ?: if (article.timeUnknown) null else article.firstSeenAtMillis,
        nowMillis = nowMillis,
        timeUnknown = article.timeUnknown,
    )
    val meta = buildString {
        append(sourceName)
        append(" · ")
        append(timeStr)
        if (article.summaryOnly) append(" · 仅摘要")
        if (article.readState == RssArticle.STATE_EXCERPT) append(" · 节选已读")
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 60.dp)
            .clickable(onClick = onOpen)
            .padding(vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 未读圆点（已读保留占位留白，使标题垂直左对齐如阅读器）
        Box(
            modifier = Modifier.width(14.dp).padding(top = 6.dp).align(Alignment.Top),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (!isRead) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(accentColor),
                )
            }
        }

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = article.title,
                style = BandBoxTheme.typography.body.copy(
                    fontSize = 15.5.sp,
                    lineHeight = 22.sp,
                    fontWeight = if (isRead) FontWeight.Normal else FontWeight.SemiBold,
                ),
                color = if (isRead) palette.textSecondary else palette.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(4.dp))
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

        if (hasResume) {
            Spacer(Modifier.width(6.dp))
            Box(
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(role = Role.Button, onClick = onResume)
                    .padding(horizontal = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "续读",
                    style = BandBoxTheme.typography.caption.copy(
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = accentColor,
                )
            }
        }
    }
}
