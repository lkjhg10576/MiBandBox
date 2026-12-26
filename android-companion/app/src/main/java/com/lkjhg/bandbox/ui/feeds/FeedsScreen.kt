package com.lkjhg.bandbox.ui.feeds

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.lkjhg.bandbox.core.transport.ConnectionState
import com.lkjhg.bandbox.feature.feeds.FeedProtocol
import com.lkjhg.bandbox.feature.feeds.FeedsViewModel
import com.lkjhg.bandbox.feature.feeds.HotRssViewModel
import com.lkjhg.bandbox.ui.components.BandBoxCard
import com.lkjhg.bandbox.ui.components.BandBoxDivider
import com.lkjhg.bandbox.ui.components.BandBoxIcon
import com.lkjhg.bandbox.ui.components.BandBoxIcons
import com.lkjhg.bandbox.ui.components.BandBoxSegmentedControl
import com.lkjhg.bandbox.ui.components.BandBoxTextField
import com.lkjhg.bandbox.ui.components.BandBoxTopBarAction
import com.lkjhg.bandbox.ui.components.IconTile
import com.lkjhg.bandbox.ui.components.LocalBottomInset
import com.lkjhg.bandbox.ui.components.PageScaffold
import com.lkjhg.bandbox.ui.components.SecondaryButton
import com.lkjhg.bandbox.ui.components.StatusChip
import com.lkjhg.bandbox.ui.theme.BandBoxTheme
import com.lkjhg.bandbox.ui.theme.FeatureColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.symbol.VariableSymbol

/**
 * 信息流（Tab 根页）。
 *
 * V2 改版：
 * - 股指自选、热搜、RSS 拆分为独立组件与底部面板（[StockFeedSection] / [StockSearchSheet]、
 *   [HotFeedSection] / [HotManagerSheet]、[RssFeedSection] / [RssManagerSheet] / [RssAddContent] / [RssReaderOverlay]）；
 * - 保留顶部固定保活提示（[FeedNotices.KEEPALIVE]）、五分类分段器、汇率与快递入口；
 * - 面板与全屏阅读层关闭后完整保留当前分类、筛选与滚动位置。
 */
@Composable
fun FeedsScreen() {
    val features = BandBoxTheme.features
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val vm: FeedsViewModel = viewModel(factory = FeedsViewModel.factory())
    val hotRssVm: HotRssViewModel = viewModel(factory = HotRssViewModel.factory())

    val stock by vm.stock.collectAsStateWithLifecycle()
    val fx by vm.fx.collectAsStateWithLifecycle()
    val hot by hotRssVm.hot.collectAsStateWithLifecycle()
    val rss by hotRssVm.rss.collectAsStateWithLifecycle()
    val connection by vm.connection.collectAsStateWithLifecycle()
    val connected = connection == ConnectionState.CONNECTED

    var selectedTab by rememberSaveable { mutableStateOf(FeedTab.DEFAULT) }
    val contentScrollState = key(selectedTab) { rememberScrollState() }

    // 三个功能的单容器面板路由状态（同一时刻至多打开一个面板）。
    var stockSheetRoute by remember { mutableStateOf<StockSheetRoute?>(null) }
    var hotSheetRoute by remember { mutableStateOf<HotSheetRoute?>(null) }
    var rssSheetRoute by remember { mutableStateOf<RssSheetRoute?>(null) }

    // OPML 文件读写一律放到 IO 调度器，避免阻塞主线程。
    val importOpmlLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val xmlResult = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)
                        ?.bufferedReader(Charsets.UTF_8)
                        ?.use { it.readText() }
                        ?: throw IllegalStateException("无法读取所选文件")
                }
            }
            xmlResult.onSuccess { xml -> hotRssVm.importOpmlText(xml) }
                .onFailure { e -> hotRssVm.reportOpmlError("读取 OPML 文件失败：${e.message ?: "未知错误"}") }
        }
    }

    val exportOpmlLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/x-opml"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val count = rss.feeds.size
            val writeResult = withContext(Dispatchers.IO) {
                runCatching {
                    val xml = hotRssVm.exportOpmlSuspend()
                    val stream = context.contentResolver.openOutputStream(uri)
                        ?: throw IllegalStateException("无法写入目标文件")
                    stream.bufferedWriter(Charsets.UTF_8).use { it.write(xml) }
                }
            }
            writeResult.onSuccess { hotRssVm.reportOpmlExportSuccess(count) }
                .onFailure { e -> hotRssVm.reportOpmlError("导出 OPML 文件失败：${e.message ?: "未知错误"}") }
        }
    }

    val refreshAction: (() -> Unit)? = when (selectedTab) {
        FeedTab.STOCK -> vm::refreshStock
        FeedTab.FX -> vm::refreshFx
        FeedTab.HOT -> hotRssVm::refreshHot
        FeedTab.RSS -> hotRssVm::refreshRssAll
        FeedTab.EXPRESS -> null
    }

    val bottomInset = LocalBottomInset.current
    val anySheetOpen = stockSheetRoute != null || hotSheetRoute != null || rssSheetRoute != null

    Box(modifier = Modifier.fillMaxSize()) {
        PageScaffold(
            title = "信息流",
            largeTitle = true,
            actions = {
                if (refreshAction != null) {
                    BandBoxTopBarAction(
                        icon = BandBoxIcons.Refresh,
                        contentDescription = "刷新",
                        onClick = refreshAction,
                    )
                }
            },
            header = {
                KeepAliveNotice()
                FeedCategoryRow(
                    selected = selectedTab,
                    onSelect = { selectedTab = it },
                )
            },
            scrollState = contentScrollState,
        ) {
            when (selectedTab) {
                FeedTab.STOCK -> StockFeedSection(
                    state = stock,
                    connected = connected,
                    colors = features.stock,
                    onSelectGroup = vm::selectGroup,
                    onOpenAddSheet = {
                        hotSheetRoute = null
                        rssSheetRoute = null
                        stockSheetRoute = StockSheetRoute.Search
                    },
                    onEditHolding = { code, name ->
                        hotSheetRoute = null
                        rssSheetRoute = null
                        stockSheetRoute = StockSheetRoute.Holding(
                            code = code,
                            name = name,
                            isNew = false,
                            fromSearch = false,
                        )
                    },
                    onRefresh = vm::refreshStock,
                    onPush = vm::pushStock,
                )
                FeedTab.FX -> FxFeedCard(
                    state = fx,
                    connected = connected,
                    colors = features.exchange,
                    onRefresh = vm::refreshFx,
                    onPush = vm::pushFx,
                    onBaseInput = vm::onBaseInputChange,
                    onApplyBase = vm::applyBase,
                    onQuoteInput = vm::onQuoteInputChange,
                    onAddQuote = vm::addQuote,
                    onRemoveQuote = vm::removeQuote,
                )
                FeedTab.HOT -> HotFeedSection(
                    state = hot,
                    connected = connected,
                    colors = features.hot,
                    onOpenPicker = {
                        stockSheetRoute = null
                        rssSheetRoute = null
                        hotSheetRoute = HotSheetRoute.Picker
                    },
                    onOpenManager = {
                        stockSheetRoute = null
                        rssSheetRoute = null
                        hotSheetRoute = HotSheetRoute.Manage
                    },
                    onRefresh = hotRssVm::refreshHot,
                    onPush = hotRssVm::pushHot,
                )
                FeedTab.EXPRESS -> FeedPlaceholderCard(
                    title = "快递查询",
                    icon = BandBoxIcons.Express,
                    colors = features.express,
                    description = "手机代理查询 · 取件码高亮同步\n支持手动添加包裹与取件码",
                )
                FeedTab.RSS -> RssFeedSection(
                    state = rss,
                    connected = connected,
                    colors = features.rss,
                    feedNameOf = hotRssVm::feedNameOf,
                    onSelectFilter = hotRssVm::selectRssFilter,
                    onOpenSourcePicker = {
                        stockSheetRoute = null
                        hotSheetRoute = null
                        hotRssVm.reloadRssLocal()
                        rssSheetRoute = RssSheetRoute.SourcePicker
                    },
                    onOpenManager = {
                        stockSheetRoute = null
                        hotSheetRoute = null
                        hotRssVm.reloadRssLocal()
                        rssSheetRoute = RssSheetRoute.Manage
                    },
                    onOpenAddFeed = {
                        stockSheetRoute = null
                        hotSheetRoute = null
                        hotRssVm.reloadRssLocal()
                        rssSheetRoute = RssSheetRoute.Add
                    },
                    onRefreshAll = hotRssVm::refreshRssAll,
                    onPush = hotRssVm::pushRssFeeds,
                    onOpenArticle = hotRssVm::openArticle,
                )
            }
        }

        // 未打开底部面板时，在底栏上方展示轻提示。
        if (!anySheetOpen && rss.openArticle == null) {
            val activeToast = when (selectedTab) {
                FeedTab.STOCK -> stock.toast?.let { it to vm::consumeStockToast }
                FeedTab.HOT -> hot.toast?.let { it to hotRssVm::consumeHotToast }
                FeedTab.RSS -> rss.toast?.let { it to hotRssVm::consumeRssToast }
                else -> null
            }
            if (activeToast != null) {
                FeedToastPill(
                    event = activeToast.first,
                    onConsumed = activeToast.second,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = bottomInset + 12.dp, start = 20.dp, end = 20.dp),
                )
            }
        }
    }

    // 股指：搜索 / 连续添加 / 持仓编辑 单一底部面板
    StockSearchSheet(
        route = stockSheetRoute,
        state = stock,
        onQueryChange = vm::onCustomInputChange,
        onClearQuery = vm::clearSearch,
        onSearchNow = vm::searchNow,
        onQuickAdd = { item -> vm.quickAddSearchItem(item) },
        onAddWithHolding = vm::addStockWithHolding,
        onUpdateHolding = vm::updateCustomHoldingDetailed,
        onRemoveStock = vm::removeCustomCode,
        onNavigate = { stockSheetRoute = it },
        onDismiss = { stockSheetRoute = null },
        onConsumeToast = vm::consumeStockToast,
    )

    // 热搜：平台选择 / 平台管理 / 排序 / 备用数据源 单一底部面板
    HotManagerSheet(
        route = hotSheetRoute,
        state = hot,
        onSelectPlatform = hotRssVm::selectHotPlatform,
        onSetEnabled = hotRssVm::setHotPlatformEnabled,
        onSaveOrder = hotRssVm::saveHotEnabledOrder,
        onResetPlatform = hotRssVm::resetHotPlatform,
        onDailyHotInput = hotRssVm::onDailyHotInputChange,
        onSaveDailyHot = hotRssVm::saveDailyHotUrl,
        onClearDailyHot = hotRssVm::clearDailyHotUrl,
        onTestDailyHot = hotRssVm::testDailyHotUrl,
        onNavigate = { hotSheetRoute = it },
        onDismiss = { hotSheetRoute = null },
        onConsumeToast = hotRssVm::consumeHotToast,
    )

    // RSS：来源筛选 / 订阅管理 / 单源详情 / 添加订阅 / OPML / RSSHub 单一底部面板
    RssManagerSheet(
        route = rssSheetRoute,
        state = rss,
        onSelectSource = { fid -> hotRssVm.selectRssFilter("feed", fid) },
        onToggleFeedEnabled = hotRssVm::toggleFeedEnabled,
        onRefreshFeed = { fid -> hotRssVm.refreshSingleFeed(fid) },
        onDeleteFeed = hotRssVm::deleteFeed,
        onAddCatalog = hotRssVm::addCatalogFeed,
        onCustomUrlChange = hotRssVm::onCustomFeedUrlChange,
        onCustomTitleChange = hotRssVm::onCustomFeedTitleChange,
        onAddCustom = hotRssVm::addCustomFeed,
        onClearCustomFeedback = hotRssVm::clearCustomFeedFeedback,
        onRequestImportOpml = {
            importOpmlLauncher.launch(arrayOf("text/*", "application/xml", "*/*"))
        },
        onRequestExportOpml = {
            exportOpmlLauncher.launch("bandbox-feeds.opml")
        },
        onRssHubInputChange = hotRssVm::onRssHubInputChange,
        onSaveRssHub = hotRssVm::saveRssHubUrl,
        onShowToast = hotRssVm::showRssToast,
        onNavigate = { rssSheetRoute = it },
        onDismiss = { rssSheetRoute = null },
        onConsumeToast = hotRssVm::consumeRssToast,
    )

    // RSS 全屏正文阅读层
    RssReaderOverlay(
        article = rss.openArticle,
        sourceName = rss.openArticle?.let { hotRssVm.feedNameOf(it.fid) }.orEmpty(),
        resumeFromOffset = rss.resumeFromOffset,
        onToggleResume = hotRssVm::setResumeFromOffset,
        onMarkRead = hotRssVm::markArticleRead,
        onClose = hotRssVm::closeArticle,
    )
}

// ----------------------------------------------------------------------
// 顶部提示
// ----------------------------------------------------------------------

/**
 * 保活提示：信息流页内容区最上方、分类胶囊之前的红字警示。
 * 文案逐字固定（契约 J.7.4），颜色取主题红色 [BandBoxTheme.palette.stockUp]。
 */
@Composable
private fun KeepAliveNotice() {
    val palette = BandBoxTheme.palette
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(palette.stockUpContainer.copy(alpha = if (palette.isDark) 0.75f else 0.9f))
            .border(0.75.dp, palette.stockUp.copy(alpha = if (palette.isDark) 0.28f else 0.16f), shape)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        BandBoxIcon(
            icon = BandBoxIcons.Info,
            contentDescription = null,
            modifier = Modifier
                .padding(top = 1.dp)
                .size(16.dp),
            tint = palette.stockUp,
        )
        Text(
            text = FeedNotices.KEEPALIVE,
            style = BandBoxTheme.typography.caption.copy(
                fontSize = 12.sp,
                lineHeight = 17.sp,
                fontWeight = FontWeight.Medium,
            ),
            color = palette.stockUp,
        )
    }
}

// ----------------------------------------------------------------------
// 汇率卡（保持既有行为与样式）
// ----------------------------------------------------------------------

@Composable
private fun FxFeedCard(
    state: FeedsViewModel.FxCardState,
    connected: Boolean,
    colors: FeatureColors,
    onRefresh: () -> Unit,
    onPush: () -> Unit,
    onBaseInput: (String) -> Unit,
    onApplyBase: () -> Unit,
    onQuoteInput: (String) -> Unit,
    onAddQuote: () -> Unit,
    onRemoveQuote: (String) -> Unit,
) {
    val palette = BandBoxTheme.palette
    val snapshot = state.snapshot
    val cached = snapshot?.cached == true

    BandBoxCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconTile(
                icon = BandBoxIcons.Exchange,
                contentDescription = null,
                container = colors.container,
                tint = colors.primary,
                size = 40.dp,
                iconSize = 24.dp,
            )
            Spacer(Modifier.width(12.dp))
            Text(
                text = "汇率换算",
                style = BandBoxTheme.typography.cardTitle,
                color = palette.textPrimary,
                modifier = Modifier.weight(1f),
            )
            StatusChip(
                text = when {
                    state.loading -> "刷新中"
                    snapshot == null -> "待加载"
                    cached -> "缓存"
                    else -> "最新"
                },
                color = when {
                    state.loading || snapshot == null -> palette.textSecondary
                    cached -> palette.statusWarning
                    else -> palette.statusConnected
                },
                container = when {
                    state.loading || snapshot == null -> palette.surfaceSubtle
                    cached -> palette.statusWarningContainer
                    else -> palette.statusConnectedContainer
                },
            )
        }

        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "基准币 ${state.base}",
                style = BandBoxTheme.typography.body,
                color = palette.textPrimary,
                modifier = Modifier.weight(1f),
            )
            BandBoxTextField(
                value = state.baseInput,
                onValueChange = onBaseInput,
                placeholder = "CNY",
                singleLine = true,
                modifier = Modifier.width(96.dp),
            )
            Spacer(Modifier.width(8.dp))
            SecondaryButton(
                text = "应用",
                onClick = onApplyBase,
                enabled = state.baseInput.isNotBlank(),
                fillMaxWidth = false,
                compact = true,
            )
        }

        Spacer(Modifier.height(10.dp))
        if (snapshot != null && snapshot.ok) {
            snapshot.items.forEachIndexed { index, item ->
                if (index > 0) BandBoxDivider()
                FxRateRow(item = item, base = snapshot.base)
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = "汇率日 ${snapshot.date} · 数据源 ${sourceLabel(snapshot.src)} · 拉取 ${snapshot.fetchedAt}",
                style = BandBoxTheme.typography.bodySecondary,
                color = palette.textSecondary,
            )
            if (snapshot.cached) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "缓存数据：不是本次最新拉取，下拉刷新或稍后再试。",
                    style = BandBoxTheme.typography.bodySecondary,
                    color = palette.statusWarning,
                )
            }
        } else if (state.loading) {
            Text(
                text = "刷新中，请稍候…",
                style = BandBoxTheme.typography.bodySecondary,
                color = palette.textSecondary,
            )
        } else {
            Text(
                text = "暂无汇率缓存。连接网络后点「刷新」拉取。",
                style = BandBoxTheme.typography.bodySecondary,
                color = palette.textSecondary,
            )
        }

        state.error?.let {
            Spacer(Modifier.height(6.dp))
            Text(
                text = it,
                style = BandBoxTheme.typography.bodySecondary,
                color = palette.stockUp,
            )
        }
        if (!connected) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = "手环未连接：可在手机查看数据，连接后才能「同步到手环」。",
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

        Spacer(Modifier.height(12.dp))
        FxQuoteEditor(
            state = state,
            onQuoteInput = onQuoteInput,
            onAddQuote = onAddQuote,
            onRemoveQuote = onRemoveQuote,
        )

        Spacer(Modifier.height(10.dp))
        Text(
            text = FeedNotices.FX_DISCLAIMER,
            style = BandBoxTheme.typography.bodySecondary,
            color = palette.textSecondary,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = if (snapshot?.src == "er-api") {
                FeedNotices.FX_ER_API_ATTRIBUTION
            } else {
                FeedNotices.FX_FRANKFURTER_ATTRIBUTION
            },
            style = BandBoxTheme.typography.bodySecondary,
            color = palette.textSecondary,
        )
    }
}

@Composable
private fun FxRateRow(item: FeedProtocol.FxItem, base: String) {
    val palette = BandBoxTheme.palette
    val value = FeedProtocol.formatFxValue(item.inv, item.u).ifEmpty { item.inv }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "${item.name} ${item.code}",
                style = BandBoxTheme.typography.body,
                color = palette.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "1 ${base} = ${item.rate} ${item.code}",
                style = BandBoxTheme.typography.bodySecondary,
                color = palette.textSecondary,
            )
        }
        Spacer(Modifier.width(8.dp))
        Text(
            text = "${item.u} ${item.code} = $value $base",
            style = BandBoxTheme.typography.numeric,
            color = palette.textPrimary,
            textAlign = TextAlign.End,
        )
    }
}

@Composable
private fun FxQuoteEditor(
    state: FeedsViewModel.FxCardState,
    onQuoteInput: (String) -> Unit,
    onAddQuote: () -> Unit,
    onRemoveQuote: (String) -> Unit,
) {
    val palette = BandBoxTheme.palette
    Text(
        text = "关注币种（最多 ${FeedProtocol.MAX_FX_ITEMS} 个，基准币除外）",
        style = BandBoxTheme.typography.bodySecondary,
        color = palette.textSecondary,
    )
    Spacer(Modifier.height(6.dp))
    Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        for (code in state.quotes) {
            RemovableCodeChip(code) { onRemoveQuote(code) }
        }
    }
    Spacer(Modifier.height(8.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        BandBoxTextField(
            value = state.quoteInput,
            onValueChange = onQuoteInput,
            placeholder = "USD / JPY",
            singleLine = true,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        SecondaryButton(
            text = "添加",
            onClick = onAddQuote,
            enabled = state.quoteInput.isNotBlank(),
            fillMaxWidth = false,
            compact = true,
        )
    }
    state.inputError?.let {
        Spacer(Modifier.height(4.dp))
        Text(
            text = it,
            style = BandBoxTheme.typography.bodySecondary,
            color = palette.stockUp,
        )
    }
}

// ----------------------------------------------------------------------
// 公共小件
// ----------------------------------------------------------------------

@Composable
private fun RemovableCodeChip(code: String, onRemove: () -> Unit) {
    val palette = BandBoxTheme.palette
    Row(
        modifier = Modifier
            .heightIn(min = 40.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(palette.surfaceSubtle)
            .clickable { onRemove() }
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = code,
            style = BandBoxTheme.typography.bodySecondary.copy(fontSize = 13.sp),
            color = palette.textPrimary,
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = "×",
            style = BandBoxTheme.typography.bodySecondary.copy(fontSize = 15.sp),
            color = palette.textSecondary,
        )
    }
}

/** 信息源展示名（未知源直接显示原始标识）。 */
internal fun sourceLabel(src: String): String = when (src) {
    "tencent" -> "腾讯行情"
    "eastmoney" -> "东方财富"
    "frankfurter" -> "Frankfurter"
    "frankfurter-ecb" -> "Frankfurter · ECB"
    "frankfurter-cfets" -> "Frankfurter · CFETS"
    "er-api" -> "ExchangeRate-API"
    "mock" -> "模拟通道"
    "" -> "未知来源"
    else -> src
}

/** 分类页签行：连续灰槽滑块分段器。 */
@Composable
private fun FeedCategoryRow(
    selected: FeedTab,
    onSelect: (FeedTab) -> Unit,
) {
    val palette = BandBoxTheme.palette
    val tabs = FeedTab.entries
    BandBoxSegmentedControl(
        labels = tabs.map { it.label },
        selectedIndex = tabs.indexOf(selected).coerceAtLeast(0),
        onSelect = { index -> onSelect(tabs[index]) },
        height = 40.dp,
        trackColor = if (palette.isDark) Color(0xFF1F2228) else Color(0xFFE5E7EC),
        thumbColor = if (palette.isDark) Color(0xFF353942) else Color.White,
    )
}

/** 预留聚合卡：快递查询占位。 */
@Composable
private fun FeedPlaceholderCard(
    title: String,
    icon: VariableSymbol,
    colors: FeatureColors,
    description: String,
) {
    val palette = BandBoxTheme.palette
    BandBoxCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconTile(
                icon = icon,
                contentDescription = null,
                container = colors.container,
                tint = colors.primary,
                size = 40.dp,
                iconSize = 24.dp,
            )
            Spacer(Modifier.width(12.dp))
            Text(
                text = title,
                style = BandBoxTheme.typography.cardTitle,
                color = palette.textPrimary,
                modifier = Modifier.weight(1f),
            )
            StatusChip(
                text = "第三阶段接入",
                color = palette.textSecondary,
                container = palette.surfaceSubtle,
            )
        }
        Spacer(Modifier.height(10.dp))
        Text(
            text = description,
            style = BandBoxTheme.typography.bodySecondary.copy(fontSize = 13.sp),
            color = palette.textSecondary,
        )
    }
}
