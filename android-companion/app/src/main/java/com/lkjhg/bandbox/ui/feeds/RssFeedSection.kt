package com.lkjhg.bandbox.ui.feeds

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.PaddingValues
import com.lkjhg.bandbox.ui.components.BandBoxDialog
import com.lkjhg.bandbox.ui.components.BandBoxDialogButton
import com.lkjhg.bandbox.ui.components.BandBoxDivider
import com.lkjhg.bandbox.ui.components.BandBoxTextField
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lkjhg.bandbox.R
import com.lkjhg.bandbox.feature.feeds.FeedProtocol
import com.lkjhg.bandbox.feature.feeds.FeedTime
import com.lkjhg.bandbox.feature.feeds.HotRssViewModel
import com.lkjhg.bandbox.feature.feeds.RssArticle
import com.lkjhg.bandbox.feature.feeds.RssCatalog
import com.lkjhg.bandbox.feature.feeds.RssCatalogEntry
import com.lkjhg.bandbox.ui.components.BandBoxCard
import com.lkjhg.bandbox.ui.components.IconTile
import com.lkjhg.bandbox.ui.components.SecondaryButton
import com.lkjhg.bandbox.ui.components.StatusChip
import com.lkjhg.bandbox.ui.theme.BandBoxTheme
import com.lkjhg.bandbox.ui.theme.FeatureColors
import com.lkjhg.bandbox.ui.components.BandBoxIcons


@Composable
internal fun RssFeedCard(
    state: HotRssViewModel.RssUiState,
    connected: Boolean,
    colors: FeatureColors,
    feedNameOf: (String) -> String,
    onSelectFilter: (String, String) -> Unit,
    onToggleManage: () -> Unit,
    onRefreshAll: () -> Unit,
    onRefreshFeed: (String) -> Unit,
    onPush: () -> Unit,
    onCustomUrl: (String) -> Unit,
    onCustomTitle: (String) -> Unit,
    onAddCustom: () -> Unit,
    onAddCatalog: (RssCatalogEntry) -> Unit,
    onToggleFeedEnabled: (String, Boolean) -> Unit,
    onDeleteFeed: (String) -> Unit,
    onRssHubInput: (String) -> Unit,
    onSaveRssHub: () -> Unit,
    onOpenArticle: (RssArticle, Boolean) -> Unit,
    onCloseArticle: () -> Unit,
    onMarkRead: (String, Boolean) -> Unit,
    onImportOpml: (String) -> Unit,
    onExportOpml: () -> String,
) {
    val palette = BandBoxTheme.palette
    val context = LocalContext.current

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
            }.getOrNull()?.let { xml -> onImportOpml(xml) }
        }
    }

    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/x-opml"),
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.openOutputStream(uri)?.bufferedWriter(Charsets.UTF_8)?.use {
                    it.write(onExportOpml())
                }
            }
        }
    }

    BandBoxCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconTile(
                icon = BandBoxIcons.Rss,
                contentDescription = null,
                container = colors.container,
                tint = colors.primary,
                size = 40.dp,
                iconSize = 24.dp,
            )
            Spacer(Modifier.width(12.dp))
            Text(
                text = "RSS 阅读",
                style = BandBoxTheme.typography.cardTitle,
                color = palette.textPrimary,
                modifier = Modifier.weight(1f),
            )
            StatusChip(
                text = if (state.refreshing) "刷新中" else "未读 ${state.totalUnread}",
                color = if (state.refreshing) palette.textSecondary else colors.primary,
                container = if (state.refreshing) palette.surfaceSubtle else colors.container,
            )
        }

        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SmallPill("全部未读", !state.showManage && state.filter == "unread") { onSelectFilter("unread", "") }
            SmallPill("最近阅读", !state.showManage && state.filter == "recent") { onSelectFilter("recent", "") }
            for (feed in state.feeds.filter { it.enabled }) {
                SmallPill(feed.title, !state.showManage && state.filter == "feed" && state.selectedFid == feed.id) {
                    onSelectFilter("feed", feed.id)
                }
            }
            SmallPill(if (state.showManage) "收起管理" else "订阅管理", state.showManage) { onToggleManage() }
        }

        if (state.showManage) {
            Spacer(Modifier.height(10.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(palette.surfaceSubtle)
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("已添加订阅（每源保留 30 篇 / 14 天）", style = BandBoxTheme.typography.bodySecondary, color = palette.textSecondary)
                state.feeds.forEach { f ->
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = f.title + if (f.summaryOnly) "（仅摘要）" else "",
                                style = BandBoxTheme.typography.body.copy(fontSize = 14.sp),
                                color = palette.textPrimary,
                            )
                            Text(
                                text = f.lastError.ifEmpty { f.url },
                                style = BandBoxTheme.typography.bodySecondary.copy(fontSize = 11.sp),
                                color = if (f.lastError.isNotEmpty()) palette.stockUp else palette.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        TextButton(
                            text = "刷",
                            onClick = { onRefreshFeed(f.id) },
                            colors = compactTextButtonColors(),
                            insideMargin = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                            minWidth = 36.dp,
                            minHeight = 36.dp,
                        )
                        TextButton(
                            text = "删",
                            onClick = { onDeleteFeed(f.id) },
                            colors = compactTextButtonColors(BandBoxTheme.palette.stockUp),
                            insideMargin = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                            minWidth = 36.dp,
                            minHeight = 36.dp,
                        )
                        Switch(checked = f.enabled, onCheckedChange = { onToggleFeedEnabled(f.id, it) })
                    }
                }

                Spacer(Modifier.height(4.dp))
                Text("添加自定义 HTTPS 订阅", style = BandBoxTheme.typography.bodySecondary, color = palette.textSecondary)
                BandBoxTextField(
                    value = state.customUrlInput,
                    onValueChange = onCustomUrl,
                    placeholder = "https://example.com/feed.xml",
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                BandBoxTextField(
                    value = state.customTitleInput,
                    onValueChange = onCustomTitle,
                    placeholder = "名称（可选）",
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SecondaryButton("添加订阅", onAddCustom, Modifier.weight(1f), fillMaxWidth = false, compact = true)
                    SecondaryButton(
                        "OPML 导入",
                        { importLauncher.launch(arrayOf("text/*", "application/xml", "*/*")) },
                        Modifier.weight(1f),
                        fillMaxWidth = false,
                        compact = true,
                    )
                    SecondaryButton(
                        "OPML 导出",
                        { exportLauncher.launch("bandbox-feeds.opml") },
                        Modifier.weight(1f),
                        fillMaxWidth = false,
                        compact = true,
                    )
                }

                Spacer(Modifier.height(4.dp))
                Text("精选可选源", style = BandBoxTheme.typography.bodySecondary, color = palette.textSecondary)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val existingIds = state.feeds.map { it.id }.toSet()
                    RssCatalog.ENTRIES.filter { !existingIds.contains(it.id) }.forEach { entry ->
                        val label = buildString {
                            append("＋ ")
                            append(entry.title)
                            if (entry.summaryOnly) append("·摘要")
                            if (entry.english) append("·EN")
                        }
                        SmallPill(label, false) { onAddCatalog(entry) }
                    }
                }

                Spacer(Modifier.height(4.dp))
                Text("RSSHub 实例（可选，仅自建公网 HTTPS）", style = BandBoxTheme.typography.bodySecondary, color = palette.textSecondary)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    BandBoxTextField(
                        value = state.rssHubInput,
                        onValueChange = onRssHubInput,
                        placeholder = "https://rsshub.example.com",
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    SecondaryButton("保存", onSaveRssHub, fillMaxWidth = false, compact = true)
                }
            }
        } else {
            Spacer(Modifier.height(10.dp))
            if (state.articles.isEmpty()) {
                Text(
                    text = "暂无文章。点「刷新全部」抓取最新订阅内容。",
                    style = BandBoxTheme.typography.bodySecondary,
                    color = palette.textSecondary,
                )
            } else {
                state.articles.forEachIndexed { idx, art ->
                    if (idx > 0) BandBoxDivider()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenArticle(art, false) }
                            .padding(vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = art.title,
                                style = BandBoxTheme.typography.body.copy(fontSize = 14.sp),
                                color = if (art.readState == RssArticle.STATE_READ) palette.textSecondary else palette.textPrimary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val timeStr = if (art.timeUnknown || art.pubAtMillis == null) {
                                "时间未知"
                            } else {
                                FeedTime.formatShortTime(art.pubAtMillis, FeedTime.BEIJING)
                            }
                            val stateStr = when (art.readState) {
                                RssArticle.STATE_READ -> "已读"
                                RssArticle.STATE_EXCERPT -> "节选已读"
                                else -> "未读"
                            }
                            val sumStr = if (art.summaryOnly) " · 仅摘要" else ""
                            Text(
                                text = "${feedNameOf(art.fid)} · $timeStr · $stateStr$sumStr",
                                style = BandBoxTheme.typography.bodySecondary.copy(fontSize = 11.sp),
                                color = palette.textSecondary,
                            )
                        }
                        if (art.readOffset > 0 && art.readState != RssArticle.STATE_READ) {
                            TextButton(
                                text = "续读",
                                onClick = { onOpenArticle(art, true) },
                                colors = compactTextButtonColors(),
                                insideMargin = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                minWidth = 40.dp,
                                minHeight = 36.dp,
                            )
                        }
                    }
                }
            }
        }

        state.error?.let {
            Spacer(Modifier.height(6.dp))
            Text(text = it, style = BandBoxTheme.typography.bodySecondary, color = palette.stockUp)
        }
        if (!connected) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = "手环未连接：可在手机阅读全文，连接后可「同步目录到手环」。",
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
                text = if (state.refreshing) "刷新中…" else "刷新全部",
                onClick = onRefreshAll,
                modifier = Modifier.weight(1f),
                enabled = !state.refreshing,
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

    state.openArticle?.let { article ->
        val scroll = androidx.compose.foundation.rememberScrollState()
        val displayText = if (state.resumeFromOffset && article.readOffset > 0) {
            val len = FeedProtocol.codePointLength(article.body)
            val skip = article.readOffset.coerceAtMost(len)
            val startIdx = article.body.offsetByCodePoints(0, skip)
            "…（已从手环阅读位置 $skip 字处继续）\n\n" + article.body.substring(startIdx)
        } else {
            article.body
        }
        LaunchedEffect(article.aid, state.resumeFromOffset) {
            scroll.scrollTo(0)
        }
        BandBoxDialog(
            title = article.title,
            onDismissRequest = onCloseArticle,
            content = {
                Column(
                    modifier = Modifier
                        .heightIn(max = 420.dp)
                        .verticalScroll(scroll),
                ) {
                    val badges = buildList {
                        add(feedNameOf(article.fid))
                        if (article.summaryOnly) add("仅摘要")
                        if (article.truncatedPhone) add("已截断至 50000 字")
                        if (article.readOffset > 0) add("手环进度 ${article.readOffset} 字")
                    }.joinToString(" · ")
                    Text(
                        text = badges,
                        style = BandBoxTheme.typography.bodySecondary,
                        color = palette.textSecondary,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = displayText.ifBlank { "（该文章暂无正文内容）" },
                        style = BandBoxTheme.typography.body,
                        color = palette.textPrimary,
                    )
                }
            },
            actions = {
                val isRead = article.readState == RssArticle.STATE_READ
                BandBoxDialogButton(
                    text = if (isRead) "标为未读" else "标为已读",
                    onClick = { onMarkRead(article.aid, !isRead) },
                    primary = true,
                )
                if (article.link.startsWith("https://") || article.link.startsWith("http://")) {
                    BandBoxDialogButton(
                        text = "打开原文",
                        onClick = {
                            runCatching {
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(article.link)))
                            }
                        },
                    )
                }
                BandBoxDialogButton(
                    text = "关闭",
                    onClick = onCloseArticle,
                )
            },
        )
    }
}

@Composable
private fun compactTextButtonColors(textColor: androidx.compose.ui.graphics.Color? = null) =
    ButtonDefaults.textButtonColors(
        color = androidx.compose.ui.graphics.Color.Transparent,
        disabledColor = androidx.compose.ui.graphics.Color.Transparent,
        textColor = textColor ?: BandBoxTheme.palette.brandPrimary,
        disabledTextColor = BandBoxTheme.palette.textSecondary,
    )

