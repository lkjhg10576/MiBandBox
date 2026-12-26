package com.lkjhg.bandbox.ui.feeds

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lkjhg.bandbox.feature.feeds.FeedProtocol
import com.lkjhg.bandbox.feature.feeds.FeedsViewModel
import com.lkjhg.bandbox.feature.feeds.StockSearchItem
import com.lkjhg.bandbox.ui.components.BandBoxDivider
import com.lkjhg.bandbox.ui.components.BandBoxIcon
import com.lkjhg.bandbox.ui.components.BandBoxIcons
import com.lkjhg.bandbox.ui.components.BandBoxTextField
import com.lkjhg.bandbox.ui.components.PrimaryButton
import com.lkjhg.bandbox.ui.theme.BandBoxTheme
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.Text
import java.math.RoundingMode

/** 股指底部面板内部路由（单容器管理，避免多层弹窗叠加）。 */
internal sealed interface StockSheetRoute {
    data object Search : StockSheetRoute
    data class Holding(
        val code: String,
        val name: String,
        val isNew: Boolean,
        val fromSearch: Boolean,
    ) : StockSheetRoute
}

/**
 * 股指搜索、连续快捷添加与持仓编辑底部面板。
 */
@Composable
internal fun StockSearchSheet(
    route: StockSheetRoute?,
    state: FeedsViewModel.StockCardState,
    onQueryChange: (String) -> Unit,
    onClearQuery: () -> Unit,
    onSearchNow: () -> Unit,
    onQuickAdd: (StockSearchItem) -> Unit,
    onAddWithHolding: (code: String, name: String, buy: String, shares: String) -> FeedsViewModel.HoldingSaveResult,
    onUpdateHolding: (code: String, buy: String, shares: String) -> FeedsViewModel.HoldingSaveResult,
    onRemoveStock: (String) -> Unit,
    onNavigate: (StockSheetRoute) -> Unit,
    onDismiss: () -> Unit,
    onConsumeToast: (Long) -> Unit,
) {
    val active = route != null
    var lastRoute by remember { mutableStateOf<StockSheetRoute>(StockSheetRoute.Search) }
    if (route != null) lastRoute = route

    val searchListState = rememberLazyListState()
    var hasAutoFocusedSearch by remember(active) { mutableStateOf(false) }
    var showDiscardConfirm by remember { mutableStateOf(false) }
    var discardAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    var removeTarget by remember { mutableStateOf<Pair<String, String>?>(null) }
    var holdingDirty by remember { mutableStateOf(false) }

    val attemptClose: () -> Unit = {
        if (route is StockSheetRoute.Holding && holdingDirty) {
            discardAction = {
                holdingDirty = false
                onDismiss()
            }
            showDiscardConfirm = true
        } else {
            holdingDirty = false
            onDismiss()
        }
    }

    val attemptBack: () -> Unit = {
        if (route is StockSheetRoute.Holding && route.fromSearch) {
            if (holdingDirty) {
                discardAction = {
                    holdingDirty = false
                    onNavigate(StockSheetRoute.Search)
                }
                showDiscardConfirm = true
            } else {
                onNavigate(StockSheetRoute.Search)
            }
        } else {
            attemptClose()
        }
    }

    val sheetSize = when (lastRoute) {
        is StockSheetRoute.Search -> FeedSheetSize.LARGE
        is StockSheetRoute.Holding -> if ((lastRoute as StockSheetRoute.Holding).fromSearch) {
            FeedSheetSize.LARGE
        } else {
            FeedSheetSize.HALF
        }
    }

    FeedSheetContainer(
        show = active,
        size = sheetSize,
        onDismissRequest = attemptClose,
        onBackPress = attemptBack,
        toastEvent = state.toast,
        toastBottomPadding = if (lastRoute is StockSheetRoute.Search) 86.dp else 22.dp,
        onConsumeToast = onConsumeToast,
    ) { _, _ ->
        FeedSheetViewTransition(
            targetState = lastRoute,
            depthOf = { if (it is StockSheetRoute.Search) 0 else 1 },
            modifier = Modifier.then(
                if (sheetSize == FeedSheetSize.LARGE) Modifier.weight(1f) else Modifier,
            ),
        ) { current ->
            when (current) {
                is StockSheetRoute.Search -> StockSearchContent(
                    state = state,
                    listState = searchListState,
                    shouldAutoFocus = !hasAutoFocusedSearch,
                    onAutoFocused = { hasAutoFocusedSearch = true },
                    onQueryChange = onQueryChange,
                    onClearQuery = onClearQuery,
                    onSearchNow = onSearchNow,
                    onQuickAdd = onQuickAdd,
                    onOpenHolding = { item, added ->
                        holdingDirty = false
                        onNavigate(
                            StockSheetRoute.Holding(
                                code = item.code,
                                name = item.name,
                                isNew = !added,
                                fromSearch = true,
                            ),
                        )
                    },
                    onDone = onDismiss,
                )
                is StockSheetRoute.Holding -> {
                    val existingBuy = if (current.isNew) "" else state.customBuys[current.code].orEmpty()
                    val existingShares = if (current.isNew) "" else state.customShares[current.code].orEmpty()
                    val displayName = current.name.ifBlank {
                        state.customNames[current.code].orEmpty().ifBlank { current.code }
                    }
                    StockHoldingContent(
                        code = current.code,
                        name = displayName,
                        isNew = current.isNew,
                        fromSearch = current.fromSearch,
                        initialBuy = existingBuy,
                        initialShares = existingShares,
                        onDirtyChanged = { holdingDirty = it },
                        onBack = if (current.fromSearch) attemptBack else null,
                        onClose = attemptClose,
                        onSave = { buy, shares ->
                            val result = if (current.isNew) {
                                onAddWithHolding(current.code, displayName, buy, shares)
                            } else {
                                onUpdateHolding(current.code, buy, shares)
                            }
                            if (result.ok) {
                                holdingDirty = false
                                if (current.fromSearch) onNavigate(StockSheetRoute.Search) else onDismiss()
                            }
                            result
                        },
                        onRequestRemove = {
                            removeTarget = current.code to displayName
                        },
                    )
                }
            }
        }
    }

    removeTarget?.let { (code, name) ->
        FeedConfirmDialog(
            title = "移出自选？",
            message = "移出「$name」后，该股票的持仓成本记录也会一并清除，并同步更新手环自选。",
            confirmText = "确认移出",
            danger = true,
            onConfirm = {
                removeTarget = null
                holdingDirty = false
                onRemoveStock(code)
                if (lastRoute is StockSheetRoute.Holding && (lastRoute as StockSheetRoute.Holding).fromSearch) {
                    onNavigate(StockSheetRoute.Search)
                } else {
                    onDismiss()
                }
            },
            onDismiss = { removeTarget = null },
        )
    }

    if (showDiscardConfirm) {
        FeedConfirmDialog(
            title = "放弃未保存的修改？",
            message = "当前持仓输入尚未保存，离开后将丢失本次更改。",
            confirmText = "放弃修改",
            cancelText = "继续编辑",
            danger = true,
            onConfirm = {
                showDiscardConfirm = false
                discardAction?.invoke()
                discardAction = null
            },
            onDismiss = {
                showDiscardConfirm = false
                discardAction = null
            },
        )
    }
}

@Composable
private fun StockSearchContent(
    state: FeedsViewModel.StockCardState,
    listState: androidx.compose.foundation.lazy.LazyListState,
    shouldAutoFocus: Boolean,
    onAutoFocused: () -> Unit,
    onQueryChange: (String) -> Unit,
    onClearQuery: () -> Unit,
    onSearchNow: () -> Unit,
    onQuickAdd: (StockSearchItem) -> Unit,
    onOpenHolding: (StockSearchItem, Boolean) -> Unit,
    onDone: () -> Unit,
) {
    val palette = BandBoxTheme.palette
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val isFull = state.customCodes.size >= FeedProtocol.MAX_STOCK_ITEMS
    val autoFocusThisVisit = remember { shouldAutoFocus }

    LaunchedEffect(Unit) {
        if (autoFocusThisVisit) {
            onAutoFocused()
            delay(160L)
            try {
                focusRequester.requestFocus()
            } catch (_: Exception) {
            }
            keyboard?.show()
        }
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        FeedSheetHeader(
            title = "添加自选",
            onClose = onDone,
            trailing = {
                Text(
                    text = "${state.customCodes.size}/${FeedProtocol.MAX_STOCK_ITEMS}",
                    style = BandBoxTheme.typography.numeric.copy(
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                    color = if (isFull) palette.statusWarning else palette.textSecondary,
                    modifier = Modifier.padding(end = 4.dp),
                )
            },
        )

        Column(modifier = Modifier.padding(horizontal = 20.dp)) {
            FeedSearchBar(
                query = state.customInput,
                onQueryChange = onQueryChange,
                onClear = onClearQuery,
                onSearch = {
                    keyboard?.hide()
                    onSearchNow()
                },
                placeholder = "股票名称、拼音或代码",
                loading = state.searching,
                focusRequester = focusRequester,
            )

            if (isFull) {
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(palette.statusWarningContainer)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    BandBoxIcon(
                        icon = BandBoxIcons.Info,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp),
                        tint = palette.statusWarning,
                    )
                    Text(
                        text = "已达 ${FeedProtocol.MAX_STOCK_ITEMS} 只上限，移出后可继续添加",
                        style = BandBoxTheme.typography.caption.copy(fontWeight = FontWeight.Medium),
                        color = palette.statusWarning,
                    )
                }
            }

            state.inputError?.let {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = it,
                    style = BandBoxTheme.typography.caption,
                    color = palette.stockUp,
                )
            }
            state.searchError?.let {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = it,
                    style = BandBoxTheme.typography.caption,
                    color = palette.stockUp,
                )
            }
        }

        Spacer(Modifier.height(8.dp))

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when {
                state.searchItems.isNotEmpty() -> {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxWidth(),
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 4.dp),
                    ) {
                        item(key = "__header__") {
                            Text(
                                text = "搜索结果",
                                style = BandBoxTheme.typography.caption.copy(
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                ),
                                color = palette.textSecondary,
                                modifier = Modifier.padding(bottom = 6.dp),
                            )
                        }
                        itemsIndexed(
                            items = state.searchItems,
                            key = { _, item -> item.code },
                        ) { idx, item ->
                            if (idx > 0) BandBoxDivider()
                            val added = state.customCodes.contains(item.code)
                            SearchResultRowV2(
                                item = item,
                                query = state.customInput,
                                added = added,
                                disabledAdd = isFull && !added,
                                onRowClick = {
                                    if (!isFull || added) {
                                        keyboard?.hide()
                                        onOpenHolding(item, added)
                                    }
                                },
                                onQuickAdd = { onQuickAdd(item) },
                            )
                        }
                    }
                }
                state.searchAttempted && !state.searching && state.searchError == null -> {
                    FeedEmptyState(
                        icon = BandBoxIcons.Search,
                        title = "未找到匹配股票",
                        subtitle = "可尝试输入完整代码，如 sh600519、hk00700、usAAPL",
                        modifier = Modifier.padding(top = 12.dp),
                    )
                }
                state.customInput.isBlank() -> {
                    FeedEmptyState(
                        icon = BandBoxIcons.Search,
                        title = "搜索并连续添加",
                        subtitle = "支持中文名称、拼音首字母、数字代码或完整市场代码",
                        modifier = Modifier.padding(top = 12.dp),
                    )
                }
                state.searching -> {
                    Box(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 36.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "搜索中…",
                            style = BandBoxTheme.typography.bodySecondary,
                            color = palette.textSecondary,
                        )
                    }
                }
            }
        }

        // 固定底部完成按钮
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp),
        ) {
            PrimaryButton(
                text = "完成",
                onClick = {
                    keyboard?.hide()
                    onDone()
                },
                fillMaxWidth = true,
            )
        }
    }
}

@Composable
private fun SearchResultRowV2(
    item: StockSearchItem,
    query: String,
    added: Boolean,
    disabledAdd: Boolean,
    onRowClick: () -> Unit,
    onQuickAdd: () -> Unit,
) {
    val palette = BandBoxTheme.palette
    val motionEnabled = BandBoxTheme.motion.enabled
    val marketText = FeedFormatters.stockSubtitle(item.code)
    val showKind = item.kind.isNotBlank() && item.kind !in setOf("A股", "港股", "美股", "沪市", "深市")

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 62.dp)
            .clickable(enabled = !disabledAdd || added, onClick = onRowClick)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                FeedHighlightText(
                    text = item.name,
                    query = query,
                    baseColor = palette.textPrimary,
                    highlightColor = palette.brandPrimary,
                    style = BandBoxTheme.typography.body.copy(
                        fontSize = 15.5.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (showKind) {
                    FeedBadgeTag(text = item.kind)
                }
            }
            Spacer(Modifier.height(2.dp))
            FeedHighlightText(
                text = marketText,
                query = FeedFormatters.displayStockCode(query),
                baseColor = palette.textSecondary,
                highlightColor = palette.brandPrimary,
                style = BandBoxTheme.typography.caption.copy(
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Normal,
                ),
            )
        }

        // 右侧快捷添加：短动画变为勾选「已添加」状态。
        AnimatedContent(
            targetState = added,
            transitionSpec = {
                if (motionEnabled) {
                    (fadeIn(tween(180)) + scaleIn(
                        initialScale = 0.72f,
                        animationSpec = spring(dampingRatio = 0.65f, stiffness = Spring.StiffnessMedium),
                    )) togetherWith (fadeOut(tween(120)) + scaleOut(targetScale = 0.8f))
                } else {
                    fadeIn(snap()) togetherWith fadeOut(snap())
                }
            },
            label = "stockAddedToggle",
        ) { isAdded ->
            if (isAdded) {
                Row(
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .padding(horizontal = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    BandBoxIcon(
                        icon = BandBoxIcons.Ok,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = palette.textSecondary,
                    )
                    Text(
                        text = "已添加",
                        style = BandBoxTheme.typography.caption.copy(
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                        ),
                        color = palette.textSecondary,
                    )
                }
            } else {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .clickable(
                            enabled = !disabledAdd,
                            role = Role.Button,
                            onClick = onQuickAdd,
                        )
                        .semantics { contentDescription = "添加${item.name}" },
                    contentAlignment = Alignment.Center,
                ) {
                    BandBoxIcon(
                        icon = BandBoxIcons.AddCircle,
                        contentDescription = null,
                        modifier = Modifier.size(26.dp),
                        tint = if (disabledAdd) {
                            palette.textSecondary.copy(alpha = 0.35f)
                        } else {
                            palette.brandPrimary
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun StockHoldingContent(
    code: String,
    name: String,
    isNew: Boolean,
    fromSearch: Boolean,
    initialBuy: String,
    initialShares: String,
    onDirtyChanged: (Boolean) -> Unit,
    onBack: (() -> Unit)?,
    onClose: () -> Unit,
    onSave: (buy: String, shares: String) -> FeedsViewModel.HoldingSaveResult,
    onRequestRemove: () -> Unit,
) {
    val palette = BandBoxTheme.palette
    val keyboard = LocalSoftwareKeyboardController.current

    var buy by remember(code, isNew, initialBuy) { mutableStateOf(initialBuy) }
    var shares by remember(code, isNew, initialShares) { mutableStateOf(initialShares) }
    var buyError by remember(code, isNew) { mutableStateOf<String?>(null) }
    var sharesError by remember(code, isNew) { mutableStateOf<String?>(null) }
    var generalError by remember(code, isNew) { mutableStateOf<String?>(null) }

    LaunchedEffect(buy, shares, initialBuy, initialShares) {
        onDirtyChanged(buy.trim() != initialBuy.trim() || shares.trim() != initialShares.trim())
    }

    val buyNorm = FeedProtocol.normalizeBuy(buy)
    val sharesNorm = FeedProtocol.normalizeShares(shares)
    val costPreview = if (buyNorm.isNotEmpty() && sharesNorm.isNotEmpty()) {
        val b = buyNorm.toBigDecimalOrNull()
        val s = sharesNorm.toBigDecimalOrNull()
        if (b != null && s != null) {
            FeedFormatters.formatMoney(b.multiply(s).setScale(2, RoundingMode.HALF_UP), code)
        } else {
            null
        }
    } else {
        null
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (fromSearch) Modifier else Modifier.verticalScroll(rememberScrollState())),
    ) {
        FeedSheetHeader(
            title = name,
            subtitle = FeedFormatters.stockSubtitle(code, fullMarket = true),
            onBack = onBack,
            onClose = if (fromSearch) null else onClose,
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .then(if (fromSearch) Modifier.weight(1f).verticalScroll(rememberScrollState()) else Modifier),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column {
                Text(
                    text = "买入价格（可选）",
                    style = BandBoxTheme.typography.caption.copy(
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                    color = palette.textSecondary,
                    modifier = Modifier.padding(bottom = 6.dp),
                )
                BandBoxTextField(
                    value = buy,
                    onValueChange = {
                        buy = it
                        buyError = null
                        generalError = null
                    },
                    placeholder = "例如 1450.00（${FeedFormatters.currencySymbol(code)}）",
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                buyError?.let {
                    Text(
                        text = it,
                        style = BandBoxTheme.typography.caption,
                        color = palette.stockUp,
                        modifier = Modifier.padding(top = 4.dp, start = 4.dp),
                    )
                }
            }

            Column {
                Text(
                    text = "持有股数（可选）",
                    style = BandBoxTheme.typography.caption.copy(
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                    color = palette.textSecondary,
                    modifier = Modifier.padding(bottom = 6.dp),
                )
                BandBoxTextField(
                    value = shares,
                    onValueChange = {
                        shares = it
                        sharesError = null
                        generalError = null
                    },
                    placeholder = "例如 100",
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                sharesError?.let {
                    Text(
                        text = it,
                        style = BandBoxTheme.typography.caption,
                        color = palette.stockUp,
                        modifier = Modifier.padding(top = 4.dp, start = 4.dp),
                    )
                }
            }

            if (costPreview != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(palette.surfaceSubtle)
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "持仓成本",
                        style = BandBoxTheme.typography.bodySecondary,
                        color = palette.textSecondary,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = costPreview,
                        style = BandBoxTheme.typography.numeric.copy(
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = palette.textPrimary,
                    )
                }
            }

            generalError?.let {
                Text(
                    text = it,
                    style = BandBoxTheme.typography.caption,
                    color = palette.stockUp,
                )
            }

            Spacer(Modifier.height(4.dp))

            PrimaryButton(
                text = if (isNew) "加入自选" else "保存修改",
                onClick = {
                    keyboard?.hide()
                    val result = onSave(buy, shares)
                    buyError = result.buyError
                    sharesError = result.sharesError
                    generalError = result.generalError
                },
                fillMaxWidth = true,
            )

            if (!isNew) {
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    FeedActionTextButton(
                        text = "移出自选",
                        onClick = {
                            keyboard?.hide()
                            onRequestRemove()
                        },
                        danger = true,
                    )
                }
            }

            Spacer(Modifier.height(10.dp))
        }
    }
}
