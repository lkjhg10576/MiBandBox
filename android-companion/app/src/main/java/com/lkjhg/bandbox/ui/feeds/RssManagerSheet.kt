package com.lkjhg.bandbox.ui.feeds

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lkjhg.bandbox.feature.feeds.HotRssViewModel
import com.lkjhg.bandbox.feature.feeds.RssCatalogEntry
import com.lkjhg.bandbox.feature.feeds.RssFeed
import com.lkjhg.bandbox.ui.components.BandBoxDivider
import com.lkjhg.bandbox.ui.components.BandBoxIcon
import com.lkjhg.bandbox.ui.components.BandBoxIcons
import com.lkjhg.bandbox.ui.components.BandBoxTextField
import com.lkjhg.bandbox.ui.components.PrimaryButton
import com.lkjhg.bandbox.ui.components.SecondaryButton
import com.lkjhg.bandbox.ui.theme.BandBoxTheme
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text

/** RSS 底部面板内部路由（单容器统一管理）。 */
internal sealed interface RssSheetRoute {
    data object SourcePicker : RssSheetRoute
    data object Manage : RssSheetRoute
    data class Detail(val fid: String) : RssSheetRoute
    data object Add : RssSheetRoute
    data object Opml : RssSheetRoute
    data object RssHub : RssSheetRoute
}

/**
 * RSS 来源选择、订阅管理、单源详情、添加订阅、OPML 导入导出与 RSSHub 实例管理面板。
 */
@Composable
internal fun RssManagerSheet(
    route: RssSheetRoute?,
    state: HotRssViewModel.RssUiState,
    onSelectSource: (String) -> Unit,
    onToggleFeedEnabled: (String, Boolean) -> Unit,
    onRefreshFeed: (String) -> Unit,
    onDeleteFeed: (String) -> Unit,
    onAddCatalog: (RssCatalogEntry) -> Unit,
    onCustomUrlChange: (String) -> Unit,
    onCustomTitleChange: (String) -> Unit,
    onAddCustom: () -> Unit,
    onClearCustomFeedback: () -> Unit,
    onRequestImportOpml: () -> Unit,
    onRequestExportOpml: () -> Unit,
    onRssHubInputChange: (String) -> Unit,
    onSaveRssHub: () -> Boolean,
    onShowToast: (String, Boolean) -> Unit,
    onNavigate: (RssSheetRoute) -> Unit,
    onDismiss: () -> Unit,
    onConsumeToast: (Long) -> Unit,
) {
    val active = route != null
    var lastRoute by remember { mutableStateOf<RssSheetRoute>(RssSheetRoute.Manage) }
    if (route != null) lastRoute = route

    var deleteTarget by remember { mutableStateOf<RssFeed?>(null) }
    var rssHubDirty by remember { mutableStateOf(false) }
    var initialRssHub by remember { mutableStateOf(state.rssHubInput) }
    var showDiscardRssHub by remember { mutableStateOf(false) }
    var discardAction by remember { mutableStateOf<(() -> Unit)?>(null) }

    LaunchedEffect(route) {
        if (route == RssSheetRoute.RssHub) {
            initialRssHub = state.rssHubInput
            rssHubDirty = false
        }
    }

    val attemptClose: () -> Unit = {
        if (route == RssSheetRoute.RssHub && rssHubDirty) {
            discardAction = {
                onRssHubInputChange(initialRssHub)
                rssHubDirty = false
                onDismiss()
            }
            showDiscardRssHub = true
        } else {
            onClearCustomFeedback()
            onDismiss()
        }
    }

    val handleBack: () -> Unit = {
        when (route) {
            is RssSheetRoute.Detail, RssSheetRoute.Add, RssSheetRoute.Opml -> {
                onClearCustomFeedback()
                onNavigate(RssSheetRoute.Manage)
            }
            RssSheetRoute.RssHub -> {
                if (rssHubDirty) {
                    discardAction = {
                        onRssHubInputChange(initialRssHub)
                        rssHubDirty = false
                        onNavigate(RssSheetRoute.Manage)
                    }
                    showDiscardRssHub = true
                } else {
                    onNavigate(RssSheetRoute.Manage)
                }
            }
            else -> attemptClose()
        }
    }

    val sheetSize = when (lastRoute) {
        RssSheetRoute.SourcePicker -> FeedSheetSize.HALF
        else -> FeedSheetSize.LARGE
    }

    FeedSheetContainer(
        show = active,
        size = sheetSize,
        onDismissRequest = attemptClose,
        onBackPress = handleBack,
        toastEvent = state.toast,
        onConsumeToast = onConsumeToast,
    ) { _, _ ->
        FeedSheetViewTransition(
            targetState = lastRoute,
            depthOf = {
                when (it) {
                    RssSheetRoute.SourcePicker -> 0
                    RssSheetRoute.Manage -> 1
                    is RssSheetRoute.Detail, RssSheetRoute.Add, RssSheetRoute.Opml, RssSheetRoute.RssHub -> 2
                }
            },
            modifier = Modifier.then(
                if (sheetSize == FeedSheetSize.LARGE) Modifier.weight(1f) else Modifier,
            ),
        ) { current ->
            when (current) {
                RssSheetRoute.SourcePicker -> RssSourcePickerContent(
                    state = state,
                    onSelectSource = { fid ->
                        onSelectSource(fid)
                        onDismiss()
                    },
                    onOpenManager = { onNavigate(RssSheetRoute.Manage) },
                )
                RssSheetRoute.Manage -> RssManageContent(
                    state = state,
                    onToggleFeedEnabled = onToggleFeedEnabled,
                    onOpenDetail = { fid -> onNavigate(RssSheetRoute.Detail(fid)) },
                    onOpenAdd = {
                        onClearCustomFeedback()
                        onNavigate(RssSheetRoute.Add)
                    },
                    onOpenOpml = { onNavigate(RssSheetRoute.Opml) },
                    onOpenRssHub = { onNavigate(RssSheetRoute.RssHub) },
                    onClose = attemptClose,
                )
                is RssSheetRoute.Detail -> {
                    val feed = state.feeds.firstOrNull { it.id == current.fid }
                    if (feed == null) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            FeedSheetHeader(title = "订阅详情", onBack = handleBack)
                            FeedEmptyState(
                                icon = BandBoxIcons.Rss,
                                title = "该订阅源已删除",
                            )
                        }
                    } else {
                        RssFeedDetailContent(
                            feed = feed,
                            unread = state.unreadByFeed[feed.id] ?: 0,
                            feedback = state.feedFeedback[feed.id],
                            onToggleEnabled = { onToggleFeedEnabled(feed.id, it) },
                            onRefresh = { onRefreshFeed(feed.id) },
                            onCopyUrl = { onShowToast("已复制订阅地址", false) },
                            onRequestDelete = { deleteTarget = feed },
                            onBack = handleBack,
                        )
                    }
                }
                RssSheetRoute.Add -> RssAddContent(
                    state = state,
                    onAddCatalog = onAddCatalog,
                    onCustomUrlChange = onCustomUrlChange,
                    onCustomTitleChange = onCustomTitleChange,
                    onAddCustom = onAddCustom,
                    onBack = handleBack,
                )
                RssSheetRoute.Opml -> RssOpmlContent(
                    state = state,
                    onImport = onRequestImportOpml,
                    onExport = onRequestExportOpml,
                    onBack = handleBack,
                )
                RssSheetRoute.RssHub -> RssHubContent(
                    input = state.rssHubInput,
                    message = state.rssHubMessage,
                    isError = state.rssHubIsError,
                    onInputChange = {
                        rssHubDirty = it.trim() != initialRssHub.trim()
                        onRssHubInputChange(it)
                    },
                    onSave = {
                        if (onSaveRssHub()) {
                            initialRssHub = state.rssHubInput.trim()
                            rssHubDirty = false
                        }
                    },
                    onBack = handleBack,
                )
            }
        }
    }

    deleteTarget?.let { feed ->
        FeedConfirmDialog(
            title = "删除订阅「${feed.title}」？",
            message = "删除后将不再拉取更新，该订阅源的本地文章缓存也将一并删除。",
            confirmText = "确认删除",
            danger = true,
            onConfirm = {
                deleteTarget = null
                onDeleteFeed(feed.id)
                onNavigate(RssSheetRoute.Manage)
            },
            onDismiss = { deleteTarget = null },
        )
    }

    if (showDiscardRssHub) {
        FeedConfirmDialog(
            title = "放弃未保存的修改？",
            message = "RSSHub 实例地址尚未保存，离开后将恢复原地址。",
            confirmText = "放弃修改",
            cancelText = "继续编辑",
            danger = true,
            onConfirm = {
                showDiscardRssHub = false
                discardAction?.invoke()
                discardAction = null
            },
            onDismiss = {
                showDiscardRssHub = false
                discardAction = null
            },
        )
    }
}

@Composable
private fun RssSourcePickerContent(
    state: HotRssViewModel.RssUiState,
    onSelectSource: (String) -> Unit,
    onOpenManager: () -> Unit,
) {
    val palette = BandBoxTheme.palette
    var query by remember { mutableStateOf("") }
    val enabledFeeds = remember(state.feeds, query) {
        val q = query.trim().lowercase()
        state.feeds.filter { it.enabled }.filter { f ->
            q.isEmpty() || f.title.lowercase().contains(q) ||
                FeedFormatters.extractDomain(f.url).lowercase().contains(q)
        }
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        FeedSheetHeader(
            title = "按来源筛选",
            trailing = {
                FeedActionTextButton(
                    text = "管理订阅",
                    onClick = onOpenManager,
                )
            },
        )
        Box(modifier = Modifier.padding(horizontal = 20.dp)) {
            FeedSearchBar(
                query = query,
                onQueryChange = { query = it },
                placeholder = "搜索订阅源",
            )
        }
        Spacer(Modifier.height(8.dp))

        if (enabledFeeds.isEmpty()) {
            FeedEmptyState(
                icon = BandBoxIcons.Rss,
                title = if (query.isBlank()) "暂无已启用的订阅源" else "未找到匹配来源",
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 4.dp),
            ) {
                itemsIndexed(
                    items = enabledFeeds,
                    key = { _, item -> item.id },
                ) { idx, feed ->
                    if (idx > 0) BandBoxDivider()
                    val selected = state.filter == "feed" && state.selectedFid == feed.id
                    val unread = state.unreadByFeed[feed.id] ?: 0
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 54.dp)
                            .clickable(role = Role.RadioButton) { onSelectSource(feed.id) }
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(
                                text = feed.title,
                                style = BandBoxTheme.typography.body.copy(
                                    fontSize = 15.5.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                ),
                                color = if (selected) palette.brandPrimary else palette.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = FeedFormatters.extractDomain(feed.url),
                                style = BandBoxTheme.typography.caption.copy(
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Normal,
                                ),
                                color = palette.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (unread > 0) {
                            Text(
                                text = "$unread 篇未读",
                                style = BandBoxTheme.typography.numeric.copy(
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.Medium,
                                ),
                                color = if (selected) palette.brandPrimary else palette.textSecondary,
                                modifier = Modifier.padding(end = if (selected) 8.dp else 0.dp),
                            )
                        }
                        if (selected) {
                            BandBoxIcon(
                                icon = BandBoxIcons.Ok,
                                contentDescription = "已选中",
                                modifier = Modifier.size(18.dp),
                                tint = palette.brandPrimary,
                            )
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(10.dp))
    }
}

@Composable
private fun RssManageContent(
    state: HotRssViewModel.RssUiState,
    onToggleFeedEnabled: (String, Boolean) -> Unit,
    onOpenDetail: (String) -> Unit,
    onOpenAdd: () -> Unit,
    onOpenOpml: () -> Unit,
    onOpenRssHub: () -> Unit,
    onClose: () -> Unit,
) {
    val palette = BandBoxTheme.palette
    var query by remember { mutableStateOf("") }
    var disabledExpanded by remember { mutableStateOf(false) }

    val q = query.trim().lowercase()
    val filteredFeeds = remember(state.feeds, q) {
        state.feeds.filter { f ->
            q.isEmpty() || f.title.lowercase().contains(q) ||
                FeedFormatters.extractDomain(f.url).lowercase().contains(q)
        }
    }
    val enabled = filteredFeeds.filter { it.enabled }
    val disabled = filteredFeeds.filter { !it.enabled }
    val showDisabledList = disabledExpanded || q.isNotEmpty() || enabled.isEmpty()

    Column(modifier = Modifier.fillMaxWidth()) {
        FeedSheetHeader(
            title = "订阅管理",
            onClose = onClose,
            trailing = {
                FeedActionTextButton(
                    text = "添加",
                    leadingIcon = BandBoxIcons.Add,
                    onClick = onOpenAdd,
                )
            },
        )

        Box(modifier = Modifier.padding(horizontal = 20.dp)) {
            FeedSearchBar(
                query = query,
                onQueryChange = { query = it },
                placeholder = "搜索订阅源",
            )
        }

        Spacer(Modifier.height(6.dp))

        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 24.dp),
        ) {
            if (filteredFeeds.isEmpty()) {
                item(key = "__empty__") {
                    FeedEmptyState(
                        icon = BandBoxIcons.Rss,
                        title = if (q.isEmpty()) "还没有订阅源" else "未找到匹配订阅源",
                        actionLabel = if (q.isEmpty()) "添加订阅" else null,
                        onAction = if (q.isEmpty()) onOpenAdd else null,
                    )
                }
            } else {
                item(key = "__enabled_header__") {
                    FeedListGroupHeader(title = "已启用", count = enabled.size)
                }
                if (enabled.isEmpty()) {
                    item(key = "__enabled_empty__") {
                        Text(
                            text = if (q.isEmpty()) "当前没有已启用的订阅" else "无已启用匹配项",
                            style = BandBoxTheme.typography.bodySecondary,
                            color = palette.textSecondary,
                            modifier = Modifier.padding(vertical = 10.dp),
                        )
                    }
                } else {
                    itemsIndexed(
                        items = enabled,
                        key = { _, f -> "en_${f.id}" },
                    ) { idx, feed ->
                        if (idx > 0) BandBoxDivider()
                        val unread = state.unreadByFeed[feed.id] ?: 0
                        val hasErr = feed.lastError.isNotBlank() || feed.pausedUntil > System.currentTimeMillis()
                        val subtitle = if (hasErr) {
                            "获取失败"
                        } else {
                            buildString {
                                append("$unread 篇未读")
                                if (feed.lastFetchedAt > 0L) {
                                    append(" · ${FeedFormatters.formatClockMillis(feed.lastFetchedAt)} 更新")
                                }
                            }
                        }
                        FeedSwitchRow(
                            title = feed.title,
                            subtitle = subtitle,
                            subtitleIsError = hasErr,
                            checked = true,
                            onCheckedChange = { onToggleFeedEnabled(feed.id, it) },
                            onRowClick = { onOpenDetail(feed.id) },
                            modifier = Modifier.animateItem(),
                        )
                    }
                }

                if (disabled.isNotEmpty()) {
                    item(key = "__disabled_header__") {
                        Spacer(Modifier.height(10.dp))
                        FeedListGroupHeader(
                            title = "已停用",
                            count = disabled.size,
                            collapsible = true,
                            expanded = showDisabledList,
                            onToggle = { disabledExpanded = !showDisabledList },
                        )
                    }
                    if (showDisabledList) {
                        itemsIndexed(
                            items = disabled,
                            key = { _, f -> "dis_${f.id}" },
                        ) { idx, feed ->
                            if (idx > 0) BandBoxDivider()
                            val unread = state.unreadByFeed[feed.id] ?: 0
                            FeedSwitchRow(
                                title = feed.title,
                                subtitle = "$unread 篇本地文章 · 已暂停更新",
                                checked = false,
                                onCheckedChange = { onToggleFeedEnabled(feed.id, it) },
                                onRowClick = { onOpenDetail(feed.id) },
                                modifier = Modifier.animateItem(),
                            )
                        }
                    }
                }
            }

            item(key = "__more_header__") {
                Spacer(Modifier.height(14.dp))
                FeedListGroupHeader(title = "更多设置")
            }
            item(key = "__opml_row__") {
                FeedMenuRow(
                    title = "导入与导出",
                    value = "OPML",
                    onClick = onOpenOpml,
                )
            }
            item(key = "__more_divider__") {
                BandBoxDivider()
            }
            item(key = "__rsshub_row__") {
                FeedMenuRow(
                    title = "RSSHub 实例",
                    value = if (state.rssHubInput.isNotBlank()) "已配置" else "未配置",
                    onClick = onOpenRssHub,
                )
            }
        }
    }
}

@Suppress("DEPRECATION")
@Composable
private fun RssFeedDetailContent(
    feed: RssFeed,
    unread: Int,
    feedback: HotRssViewModel.FeedRefreshFeedback?,
    onToggleEnabled: (Boolean) -> Unit,
    onRefresh: () -> Unit,
    onCopyUrl: () -> Unit,
    onRequestDelete: () -> Unit,
    onBack: () -> Unit,
) {
    val palette = BandBoxTheme.palette
    val clipboard = LocalClipboardManager.current
    val now = System.currentTimeMillis()
    val isPaused = feed.pausedUntil > now
    val statusText = when {
        !feed.enabled -> "已停用"
        isPaused -> "暂停中"
        feed.lastError.isNotBlank() -> "获取失败"
        else -> "正常"
    }
    val statusIsError = feed.enabled && (isPaused || feed.lastError.isNotBlank())
    val lastUpdatedText = if (feed.lastFetchedAt > 0L) {
        FeedFormatters.formatClockMillis(feed.lastFetchedAt)
    } else {
        "尚未更新"
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        FeedSheetHeader(title = "订阅详情", onBack = onBack)

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
        ) {
            Text(
                text = feed.title,
                style = BandBoxTheme.typography.topBarTitle.copy(
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                ),
                color = palette.textPrimary,
            )
            Spacer(Modifier.height(2.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = FeedFormatters.extractDomain(feed.url),
                    style = BandBoxTheme.typography.bodySecondary,
                    color = palette.textSecondary,
                )
                if (feed.summaryOnly) FeedBadgeTag(text = "仅摘要")
            }

            Spacer(Modifier.height(18.dp))

            // 属性列表（细分割线，避免多层嵌套卡片）
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "启用订阅",
                    style = BandBoxTheme.typography.body.copy(fontSize = 15.sp),
                    color = palette.textPrimary,
                    modifier = Modifier.weight(1f),
                )
                Switch(checked = feed.enabled, onCheckedChange = onToggleEnabled)
            }
            BandBoxDivider()
            DetailInfoRow("未读文章", "$unread 篇")
            BandBoxDivider()
            DetailInfoRow("最近更新", lastUpdatedText)
            BandBoxDivider()
            DetailInfoRow(
                label = "订阅状态",
                value = statusText,
                valueColor = if (statusIsError) palette.statusWarning else palette.textPrimary,
            )

            if (feed.lastError.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(palette.statusWarningContainer)
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    BandBoxIcon(
                        icon = BandBoxIcons.Error,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp).padding(top = 1.dp),
                        tint = palette.statusWarning,
                    )
                    Text(
                        text = feed.lastError,
                        style = BandBoxTheme.typography.caption.copy(fontSize = 12.5.sp),
                        color = palette.statusWarning,
                    )
                }
            }

            Spacer(Modifier.height(16.dp))

            // 订阅地址 + 复制按钮
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "订阅地址",
                    style = BandBoxTheme.typography.caption.copy(
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                    color = palette.textSecondary,
                    modifier = Modifier.weight(1f),
                )
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .clickable(role = Role.Button) {
                            clipboard.setText(AnnotatedString(feed.url))
                            onCopyUrl()
                        }
                        .semantics { contentDescription = "复制订阅地址" },
                    contentAlignment = Alignment.Center,
                ) {
                    BandBoxIcon(
                        icon = BandBoxIcons.Copy,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = palette.brandPrimary,
                    )
                }
            }
            SelectionContainer {
                Text(
                    text = feed.url,
                    style = BandBoxTheme.typography.bodySecondary.copy(fontSize = 13.sp),
                    color = palette.textSecondary,
                )
            }

            // 单源刷新反馈
            feedback?.let { fb ->
                if (fb.message.isNotBlank()) {
                    Spacer(Modifier.height(12.dp))
                    val (bg, fg) = when {
                        fb.loading -> palette.surfaceSubtle to palette.textSecondary
                        fb.ok == false -> palette.stockUpContainer to palette.stockUp
                        fb.isCooldown -> palette.statusWarningContainer to palette.statusWarning
                        else -> palette.statusConnectedContainer to palette.statusConnected
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(bg)
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                    ) {
                        Text(
                            text = fb.message,
                            style = BandBoxTheme.typography.caption.copy(fontSize = 12.5.sp),
                            color = fg,
                        )
                    }
                }
            }

            Spacer(Modifier.height(20.dp))

            PrimaryButton(
                text = if (feedback?.loading == true) "刷新中…" else "立即刷新",
                onClick = onRefresh,
                enabled = feedback?.loading != true && feed.enabled,
                fillMaxWidth = true,
            )

            Spacer(Modifier.height(8.dp))

            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                FeedActionTextButton(
                    text = "删除订阅",
                    onClick = onRequestDelete,
                    danger = true,
                )
            }

            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun DetailInfoRow(
    label: String,
    value: String,
    valueColor: androidx.compose.ui.graphics.Color = BandBoxTheme.palette.textPrimary,
) {
    val palette = BandBoxTheme.palette
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = BandBoxTheme.typography.body.copy(fontSize = 15.sp),
            color = palette.textPrimary,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = value,
            style = BandBoxTheme.typography.numeric.copy(
                fontSize = 14.5.sp,
                fontWeight = FontWeight.Medium,
            ),
            color = valueColor,
        )
    }
}

@Composable
private fun RssOpmlContent(
    state: HotRssViewModel.RssUiState,
    onImport: () -> Unit,
    onExport: () -> Unit,
    onBack: () -> Unit,
) {
    val palette = BandBoxTheme.palette
    Column(modifier = Modifier.fillMaxWidth()) {
        FeedSheetHeader(title = "导入与导出", onBack = onBack)
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "支持标准 OPML 2.0 文件导入与导出。导入时会自动去重，并拒绝非公网 HTTPS 地址。",
                style = BandBoxTheme.typography.bodySecondary,
                color = palette.textSecondary,
            )

            // 完整宽度操作行
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(palette.surfaceSubtle),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .clickable(role = Role.Button, onClick = onImport)
                        .padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    BandBoxIcon(
                        icon = BandBoxIcons.Import,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                        tint = palette.brandPrimary,
                    )
                    Text(
                        text = "导入 OPML 文件",
                        style = BandBoxTheme.typography.body.copy(fontWeight = FontWeight.Medium),
                        color = palette.textPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    BandBoxIcon(
                        icon = BandBoxIcons.ChevronRight,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = palette.textSecondary,
                    )
                }
                BandBoxDivider(startIndent = 48.dp)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .clickable(role = Role.Button, onClick = onExport)
                        .padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    BandBoxIcon(
                        icon = BandBoxIcons.Export,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                        tint = palette.brandPrimary,
                    )
                    Text(
                        text = "导出 OPML 文件",
                        style = BandBoxTheme.typography.body.copy(fontWeight = FontWeight.Medium),
                        color = palette.textPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    BandBoxIcon(
                        icon = BandBoxIcons.ChevronRight,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = palette.textSecondary,
                    )
                }
            }

            state.lastOpmlReport?.let { report ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(palette.statusConnectedContainer)
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "最近导入结果",
                        style = BandBoxTheme.typography.caption.copy(fontWeight = FontWeight.SemiBold),
                        color = palette.statusConnected,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Text("新增 ${report.imported}", style = BandBoxTheme.typography.numeric.copy(fontSize = 14.sp), color = palette.textPrimary)
                        Text("重复 ${report.skippedDuplicates}", style = BandBoxTheme.typography.numeric.copy(fontSize = 14.sp), color = palette.textSecondary)
                        Text("无效 ${report.rejected.size}", style = BandBoxTheme.typography.numeric.copy(fontSize = 14.sp), color = if (report.rejected.isNotEmpty()) palette.statusWarning else palette.textSecondary)
                    }
                    if (report.rejected.isNotEmpty()) {
                        Text(
                            text = report.rejected.take(3).joinToString("\n"),
                            style = BandBoxTheme.typography.caption.copy(fontWeight = FontWeight.Normal),
                            color = palette.statusWarning,
                        )
                    }
                }
            }

            state.opmlExportMessage?.let { msg ->
                Text(
                    text = msg,
                    style = BandBoxTheme.typography.bodySecondary,
                    color = palette.statusConnected,
                )
            }

            state.opmlError?.let { err ->
                Text(
                    text = err,
                    style = BandBoxTheme.typography.bodySecondary,
                    color = palette.stockUp,
                )
            }
        }
    }
}

@Composable
private fun RssHubContent(
    input: String,
    message: String?,
    isError: Boolean,
    onInputChange: (String) -> Unit,
    onSave: () -> Unit,
    onBack: () -> Unit,
) {
    val palette = BandBoxTheme.palette
    Column(modifier = Modifier.fillMaxWidth()) {
        FeedSheetHeader(title = "RSSHub 实例", onBack = onBack)
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "可选配置自建 RSSHub 服务地址，仅支持公网 HTTPS，不预置公共第三方实例。",
                style = BandBoxTheme.typography.bodySecondary,
                color = palette.textSecondary,
            )
            Column {
                Text(
                    text = "实例地址",
                    style = BandBoxTheme.typography.caption.copy(
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                    color = palette.textSecondary,
                    modifier = Modifier.padding(bottom = 6.dp),
                )
                BandBoxTextField(
                    value = input,
                    onValueChange = onInputChange,
                    placeholder = "https://rsshub.example.com",
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            message?.let { msg ->
                Text(
                    text = msg,
                    style = BandBoxTheme.typography.caption.copy(fontSize = 12.5.sp),
                    color = if (isError) palette.stockUp else palette.statusConnected,
                )
            }
            Spacer(Modifier.height(4.dp))
            PrimaryButton(
                text = "保存地址",
                onClick = onSave,
                fillMaxWidth = true,
            )
            if (input.isNotBlank()) {
                SecondaryButton(
                    text = "清空地址",
                    onClick = {
                        onInputChange("")
                    },
                    neutral = true,
                    fillMaxWidth = true,
                )
            }
        }
    }
}
