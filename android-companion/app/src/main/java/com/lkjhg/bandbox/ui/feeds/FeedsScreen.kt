package com.lkjhg.bandbox.ui.feeds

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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import com.lkjhg.bandbox.ui.components.BandBoxDivider
import com.lkjhg.bandbox.ui.components.BandBoxDialog
import com.lkjhg.bandbox.ui.components.BandBoxDialogButton
import com.lkjhg.bandbox.ui.components.BandBoxIcon
import com.lkjhg.bandbox.ui.components.BandBoxSegmentedControl
import com.lkjhg.bandbox.ui.components.BandBoxTextField
import com.lkjhg.bandbox.ui.components.BandBoxTopBarAction
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.symbol.VariableSymbol
import androidx.compose.foundation.border
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.lkjhg.bandbox.R
import com.lkjhg.bandbox.core.transport.ConnectionState
import com.lkjhg.bandbox.feature.feeds.FeedProtocol
import com.lkjhg.bandbox.feature.feeds.FeedsViewModel
import com.lkjhg.bandbox.feature.feeds.HotRssViewModel
import com.lkjhg.bandbox.feature.feeds.StockSearchItem
import com.lkjhg.bandbox.feature.feeds.StockUniverse
import com.lkjhg.bandbox.ui.components.BandBoxCard
import com.lkjhg.bandbox.ui.components.IconTile
import com.lkjhg.bandbox.ui.components.PageScaffold
import com.lkjhg.bandbox.ui.components.SecondaryButton
import com.lkjhg.bandbox.ui.components.StatusChip
import com.lkjhg.bandbox.ui.theme.BandBoxTheme
import com.lkjhg.bandbox.ui.theme.FeatureColors
import com.lkjhg.bandbox.ui.components.BandBoxIcons


/**
 * 信息流（Tab 根页）。
 *
 * 结构：顶部红色保活提示（逐字见 [FeedNotices.KEEPALIVE]）与分类页签固定在页头下方，
 * 点选页签只渲染对应功能界面：股指卡（分组 / 行情列表 / 自选编辑 / 刷新 / 同步）/
 * 汇率卡（基准币 / 币种 / 汇率列表 / 刷新 / 同步）/ 热搜 / 快递 / RSS 占位卡。
 *
 * 数据来自手机端直连的免 Key 公开接口（腾讯 / 东财 / Frankfurter），
 * 手环端只收裁剪后的紧凑帧；这里展示的只是手机侧缓存与最近一次上游结果。
 */
@Composable
fun FeedsScreen() {
    val palette = BandBoxTheme.palette
    val features = BandBoxTheme.features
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
    val refreshAction: (() -> Unit)? = when (selectedTab) {
        FeedTab.STOCK -> vm::refreshStock
        FeedTab.FX -> vm::refreshFx
        FeedTab.HOT -> hotRssVm::refreshHot
        FeedTab.RSS -> hotRssVm::refreshRssAll
        FeedTab.EXPRESS -> null
    }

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
            FeedTab.STOCK -> StockFeedCard(
                state = stock,
                connected = connected,
                colors = features.stock,
                onSelectGroup = vm::selectGroup,
                onRefresh = vm::refreshStock,
                onPush = vm::pushStock,
                onCustomInput = vm::onCustomInputChange,
                onBuyInput = vm::onBuyInputChange,
                onSharesInput = vm::onSharesInputChange,
                onAddCustom = vm::addCustomCode,
                onRemoveCustom = vm::removeCustomCode,
                onUpdateHolding = vm::updateCustomHolding,
                onSearchNow = vm::searchNow,
                onAddSearchItem = vm::addSearchItem,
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
            FeedTab.HOT -> HotFeedCard(
                state = hot,
                connected = connected,
                colors = features.hot,
                onSelectPlatform = hotRssVm::selectHotPlatform,
                onRefresh = hotRssVm::refreshHot,
                onPush = hotRssVm::pushHot,
                onToggleManager = hotRssVm::toggleHotManager,
                onSetEnabled = hotRssVm::setHotPlatformEnabled,
                onMove = hotRssVm::moveHotPlatform,
                onReset = hotRssVm::resetHotPlatform,
                onDailyHotInput = hotRssVm::onDailyHotInputChange,
                onSaveDailyHot = hotRssVm::saveDailyHotUrl,
                onTestDailyHot = hotRssVm::testDailyHotUrl,
            )
            FeedTab.EXPRESS -> FeedPlaceholderCard(
                title = "快递查询",
                icon = BandBoxIcons.Express,
                colors = features.express,
                description = "手机代理查询 · 取件码高亮同步\n支持手动添加包裹与取件码",
            )
            FeedTab.RSS -> RssFeedCard(
                state = rss,
                connected = connected,
                colors = features.rss,
                feedNameOf = hotRssVm::feedNameOf,
                onSelectFilter = hotRssVm::selectRssFilter,
                onToggleManage = hotRssVm::toggleRssManage,
                onRefreshAll = hotRssVm::refreshRssAll,
                onRefreshFeed = hotRssVm::refreshSingleFeed,
                onPush = hotRssVm::pushRssFeeds,
                onCustomUrl = hotRssVm::onCustomFeedUrlChange,
                onCustomTitle = hotRssVm::onCustomFeedTitleChange,
                onAddCustom = hotRssVm::addCustomFeed,
                onAddCatalog = hotRssVm::addCatalogFeed,
                onToggleFeedEnabled = hotRssVm::toggleFeedEnabled,
                onDeleteFeed = hotRssVm::deleteFeed,
                onRssHubInput = hotRssVm::onRssHubInputChange,
                onSaveRssHub = hotRssVm::saveRssHubUrl,
                onOpenArticle = hotRssVm::openArticle,
                onCloseArticle = hotRssVm::closeArticle,
                onMarkRead = hotRssVm::markArticleRead,
                onImportOpml = hotRssVm::importOpmlText,
                onExportOpml = hotRssVm::exportOpmlText,
            )
        }
    }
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
// 股指卡
// ----------------------------------------------------------------------

@Composable
private fun StockFeedCard(
    state: FeedsViewModel.StockCardState,
    connected: Boolean,
    colors: FeatureColors,
    onSelectGroup: (String) -> Unit,
    onRefresh: () -> Unit,
    onPush: () -> Unit,
    onCustomInput: (String) -> Unit,
    onBuyInput: (String) -> Unit,
    onSharesInput: (String) -> Unit,
    onAddCustom: () -> Unit,
    onRemoveCustom: (String) -> Unit,
    onUpdateHolding: (String, String, String) -> String?,
    onSearchNow: () -> Unit,
    onAddSearchItem: (StockSearchItem) -> Unit,
) {
    val palette = BandBoxTheme.palette
    val snapshot = state.snapshot
    val cached = snapshot?.cached == true
    var editingCode by remember { mutableStateOf<String?>(null) }

    BandBoxCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconTile(
                icon = BandBoxIcons.Stock,
                contentDescription = null,
                container = colors.container,
                tint = colors.primary,
                size = 40.dp,
                iconSize = 24.dp,
            )
            Spacer(Modifier.width(12.dp))
            Text(
                text = "股指行情",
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
                showDot = !state.loading && snapshot != null,
            )
        }

        Spacer(Modifier.height(12.dp))
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (group in StockUniverse.GROUPS) {
                GroupPill(
                    label = StockUniverse.GROUP_LABELS[group] ?: group,
                    selected = state.group == group,
                    onClick = { onSelectGroup(group) },
                )
            }
        }

        Spacer(Modifier.height(12.dp))
        if (snapshot != null && snapshot.ok) {
            snapshot.items.forEachIndexed { index, item ->
                if (index > 0) BandBoxDivider()
                val editable = state.group == "custom" && state.customCodes.contains(item.code)
                StockQuoteRow(
                    item = item,
                    onClick = if (editable) {
                        { editingCode = item.code }
                    } else {
                        null
                    },
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = "数据源 ${sourceLabel(snapshot.src)} · 行情 ${snapshot.quoteAt} · 拉取 ${snapshot.fetchedAt}",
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
                text = "暂无行情缓存。连接网络后点「刷新」拉取。",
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

        if (state.group == "custom") {
            Spacer(Modifier.height(12.dp))
            CustomStockEditor(
                state = state,
                onCustomInput = onCustomInput,
                onBuyInput = onBuyInput,
                onSharesInput = onSharesInput,
                onAddCustom = onAddCustom,
                onEditCustom = { code -> editingCode = code },
                onRemoveCustom = onRemoveCustom,
                onSearchNow = onSearchNow,
                onAddSearchItem = onAddSearchItem,
            )
        }

        editingCode?.let { targetCode ->
            val targetName = state.customNames[targetCode].orEmpty()
                .ifBlank { snapshot?.items?.firstOrNull { it.code == targetCode }?.name.orEmpty() }
            EditCustomHoldingDialog(
                code = targetCode,
                name = targetName,
                initialBuy = state.customBuys[targetCode].orEmpty(),
                initialShares = state.customShares[targetCode].orEmpty(),
                onDismiss = { editingCode = null },
                onConfirm = { buy, shares ->
                    val err = onUpdateHolding(targetCode, buy, shares)
                    if (err == null) editingCode = null
                    err
                },
            )
        }

        Spacer(Modifier.height(10.dp))
        Text(
            text = FeedNotices.STOCK_DISCLAIMER,
            style = BandBoxTheme.typography.bodySecondary,
            color = palette.textSecondary,
        )
    }
}

@Composable
private fun StockQuoteRow(item: FeedProtocol.StockItem, onClick: (() -> Unit)? = null) {
    val palette = BandBoxTheme.palette
    val sign = FeedProtocol.pctSign(item.pct)
    val pctColor = when (sign) {
        1 -> palette.stockUp
        -1 -> palette.stockDown
        else -> palette.textSecondary
    }
    val pctBg = when (sign) {
        1 -> palette.stockUpContainer
        -1 -> palette.stockDownContainer
        else -> palette.surfaceSubtle
    }
    val hasHoldingInput = item.buy.isNotBlank() || item.shares.isNotBlank()
    val holding = if (hasHoldingInput) FeedProtocol.computeStockHolding(item) else null
    val pnlColor = when (holding?.pnlSign) {
        1 -> palette.stockUp
        -1 -> palette.stockDown
        else -> palette.textSecondary
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier)
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.name,
                style = BandBoxTheme.typography.body.copy(fontWeight = FontWeight.Medium),
                color = palette.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (holding != null) {
                val parts = ArrayList<String>(2)
                if (item.buy.isNotBlank()) parts.add("买入 ${item.buy}")
                if (item.shares.isNotBlank()) parts.add("${item.shares} 股")
                Text(
                    text = parts.joinToString(" · "),
                    style = BandBoxTheme.typography.bodySecondary.copy(fontSize = 12.sp),
                    color = palette.textSecondary,
                )
                if (holding.curTotal != "--" || holding.buyTotal != "--") {
                    Text(
                        text = if (holding.buyTotal != "--") {
                            "买额 ${holding.buyTotal} · 现值 ${holding.curTotal} · ${holding.pnlText}"
                        } else {
                            "现值 ${holding.curTotal}"
                        },
                        style = BandBoxTheme.typography.bodySecondary.copy(fontSize = 12.sp),
                        color = if (holding.pnlText != "--") pnlColor else palette.textSecondary,
                    )
                }
            }
        }
        Spacer(Modifier.width(8.dp))
        Text(
            text = item.price,
            style = BandBoxTheme.typography.numeric.copy(fontWeight = FontWeight.SemiBold),
            color = palette.textPrimary,
            textAlign = TextAlign.End,
            modifier = Modifier.width(88.dp),
        )
        Spacer(Modifier.width(10.dp))
        Box(
            modifier = Modifier
                .width(74.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(pctBg)
                .padding(horizontal = 6.dp, vertical = 4.dp),
            contentAlignment = Alignment.CenterEnd,
        ) {
            Text(
                text = "${item.pct}%",
                style = BandBoxTheme.typography.numeric.copy(
                    fontSize = 13.sp,
                    lineHeight = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = pctColor,
                textAlign = TextAlign.End,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun CustomStockEditor(
    state: FeedsViewModel.StockCardState,
    onCustomInput: (String) -> Unit,
    onBuyInput: (String) -> Unit,
    onSharesInput: (String) -> Unit,
    onAddCustom: () -> Unit,
    onEditCustom: (String) -> Unit,
    onRemoveCustom: (String) -> Unit,
    onSearchNow: () -> Unit,
    onAddSearchItem: (StockSearchItem) -> Unit,
) {
    val palette = BandBoxTheme.palette
    Text(
        text = "自选股票（最多 ${FeedProtocol.MAX_STOCK_ITEMS} 只；支持代码 / 名称 / 拼音搜索）",
        style = BandBoxTheme.typography.bodySecondary,
        color = palette.textSecondary,
    )
    Spacer(Modifier.height(6.dp))
    if (state.customCodes.isEmpty()) {
        Text(
            text = "还没有自选股票，搜索后点击结果即可加入，切到「自选」查看。",
            style = BandBoxTheme.typography.bodySecondary,
            color = palette.textSecondary,
        )
    } else {
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            for (code in state.customCodes) {
                RemovableStockChip(
                    name = state.customNames[code].orEmpty(),
                    code = code,
                    buy = state.customBuys[code].orEmpty(),
                    shares = state.customShares[code].orEmpty(),
                    onEdit = { onEditCustom(code) },
                    onRemove = { onRemoveCustom(code) },
                )
            }
        }
    }
    Spacer(Modifier.height(8.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        BandBoxTextField(
            value = state.customInput,
            onValueChange = onCustomInput,
            placeholder = "600519 / 贵州茅台 / gzmt / sh600519",
            singleLine = true,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        SecondaryButton(
            text = if (state.searching) "搜索中…" else "搜索",
            onClick = {
                if (StockUniverse.normalizeCustomCode(state.customInput) != null) onAddCustom() else onSearchNow()
            },
            enabled = state.customInput.isNotBlank() && !state.searching,
            fillMaxWidth = false,
            compact = true,
        )
    }
    Spacer(Modifier.height(6.dp))
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        BandBoxTextField(
            value = state.buyInput,
            onValueChange = onBuyInput,
            label = "买入价（可选）",
            placeholder = "如 1450.00",
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            singleLine = true,
            modifier = Modifier.weight(1f),
        )
        BandBoxTextField(
            value = state.sharesInput,
            onValueChange = onSharesInput,
            label = "买入股数（可选）",
            placeholder = "如 100",
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            singleLine = true,
            modifier = Modifier.weight(1f),
        )
    }
    Text(
        text = "可直接输入 sh600519 / hk00700 / usAAPL 点「搜索」加入；输入名称或拼音会自动搜索。买入价与已买入股数在添加时写入并同步到手环，点击自选标签或行情行可修改，留空表示不设置。",
        style = BandBoxTheme.typography.bodySecondary.copy(fontSize = 12.sp),
        color = palette.textSecondary,
        modifier = Modifier.padding(top = 4.dp),
    )
    state.inputError?.let {
        Spacer(Modifier.height(4.dp))
        Text(
            text = it,
            style = BandBoxTheme.typography.bodySecondary,
            color = palette.stockUp,
        )
    }
    state.searchError?.let {
        Spacer(Modifier.height(4.dp))
        Text(
            text = it,
            style = BandBoxTheme.typography.bodySecondary,
            color = palette.stockUp,
        )
    }
    if (state.searching) {
        Spacer(Modifier.height(6.dp))
        Text(
            text = "搜索中…",
            style = BandBoxTheme.typography.bodySecondary,
            color = palette.textSecondary,
        )
    } else if (state.searchAttempted && state.searchItems.isEmpty() && state.searchError == null) {
        Spacer(Modifier.height(6.dp))
        Text(
            text = "未找到匹配的股票，可尝试完整代码（如 sh600519）。",
            style = BandBoxTheme.typography.bodySecondary,
            color = palette.textSecondary,
        )
    }
    if (state.searchItems.isNotEmpty()) {
        Spacer(Modifier.height(6.dp))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(palette.surfaceSubtle),
        ) {
            for (item in state.searchItems) {
                SearchResultRow(
                    item = item,
                    added = state.customCodes.contains(item.code),
                    onClick = { onAddSearchItem(item) },
                )
            }
        }
    }
}

@Composable
private fun RemovableStockChip(
    name: String,
    code: String,
    buy: String,
    shares: String,
    onEdit: () -> Unit,
    onRemove: () -> Unit,
) {
    val palette = BandBoxTheme.palette
    Row(
        modifier = Modifier
            .heightIn(min = 40.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(palette.surfaceSubtle)
            .clickable { onEdit() }
            .padding(start = 12.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (name.isNotBlank()) {
            Text(
                text = name,
                style = BandBoxTheme.typography.bodySecondary.copy(fontSize = 13.sp),
                color = palette.textPrimary,
            )
            Spacer(Modifier.width(4.dp))
            Text(
                text = code,
                style = BandBoxTheme.typography.bodySecondary.copy(fontSize = 11.sp),
                color = palette.textSecondary,
            )
        } else {
            Text(
                text = code,
                style = BandBoxTheme.typography.bodySecondary.copy(fontSize = 13.sp),
                color = palette.textPrimary,
            )
        }
        if (buy.isNotBlank()) {
            Spacer(Modifier.width(4.dp))
            Text(
                text = "买 $buy",
                style = BandBoxTheme.typography.bodySecondary.copy(fontSize = 11.sp),
                color = palette.brandPrimary,
            )
        }
        if (shares.isNotBlank()) {
            Spacer(Modifier.width(4.dp))
            Text(
                text = "${shares}股",
                style = BandBoxTheme.typography.bodySecondary.copy(fontSize = 11.sp),
                color = palette.brandPrimary,
            )
        }
        Spacer(Modifier.width(2.dp))
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(999.dp))
                .clickable { onRemove() }
                .padding(horizontal = 6.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "×",
                style = BandBoxTheme.typography.bodySecondary.copy(fontSize = 15.sp),
                color = palette.textSecondary,
            )
        }
    }
}

@Composable
private fun EditCustomHoldingDialog(
    code: String,
    name: String,
    initialBuy: String,
    initialShares: String,
    onDismiss: () -> Unit,
    onConfirm: (String, String) -> String?,
) {
    val palette = BandBoxTheme.palette
    var buy by remember(code, initialBuy) { mutableStateOf(initialBuy) }
    var shares by remember(code, initialShares) { mutableStateOf(initialShares) }
    var error by remember(code) { mutableStateOf<String?>(null) }

    BandBoxDialog(
        title = if (name.isNotBlank()) "持仓设置 · $name" else "持仓设置 · $code",
        onDismissRequest = onDismiss,
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "代码 $code · 留空表示清除该项设置",
                    style = BandBoxTheme.typography.bodySecondary,
                    color = palette.textSecondary,
                )
                BandBoxTextField(
                    value = buy,
                    onValueChange = { buy = it; error = null },
                    label = "买入价格",
                    placeholder = "如 1450.00",
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                BandBoxTextField(
                    value = shares,
                    onValueChange = { shares = it; error = null },
                    label = "已买入股数",
                    placeholder = "如 100",
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                error?.let {
                    Text(
                        text = it,
                        style = BandBoxTheme.typography.bodySecondary,
                        color = palette.stockUp,
                    )
                }
            }
        },
        actions = {
            BandBoxDialogButton(
                text = "保存并同步",
                onClick = { error = onConfirm(buy, shares) },
                primary = true,
            )
            BandBoxDialogButton(
                text = "取消",
                onClick = onDismiss,
            )
        },
    )
}

@Composable
private fun SearchResultRow(
    item: StockSearchItem,
    added: Boolean,
    onClick: () -> Unit,
) {
    val palette = BandBoxTheme.palette
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = !added) { onClick() }
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = item.name,
                    style = BandBoxTheme.typography.body,
                    color = palette.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (item.kind.isNotBlank()) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = item.kind,
                        style = BandBoxTheme.typography.bodySecondary.copy(fontSize = 11.sp),
                        color = palette.textSecondary,
                    )
                }
            }
            Text(
                text = item.code,
                style = BandBoxTheme.typography.bodySecondary.copy(fontSize = 12.sp),
                color = palette.textSecondary,
            )
        }
        Spacer(Modifier.width(8.dp))
        Text(
            text = if (added) "已添加" else "＋ 添加",
            style = BandBoxTheme.typography.bodySecondary.copy(fontSize = 13.sp),
            color = if (added) palette.textSecondary else palette.brandPrimary,
        )
    }
}

// ----------------------------------------------------------------------
// 汇率卡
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

/** 分组胶囊：精致 36dp 视觉胶囊（淡主色选中态 + 微描边）。 */
@Composable
private fun GroupPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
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
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = BandBoxTheme.typography.caption.copy(
                fontSize = 13.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            ),
            color = content,
        )
    }
}

/** 可删除的代码胶囊（右侧 ×）。 */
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

/** 分类页签行：连续灰槽滑块分段器（告别旧版 5 个碎描边小方框）。 */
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

/**
 * 预留聚合卡：24dp 图标 + 16sp 标题 + 右上「第三阶段接入」灰色标签 + 13sp 占位说明。
 */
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
