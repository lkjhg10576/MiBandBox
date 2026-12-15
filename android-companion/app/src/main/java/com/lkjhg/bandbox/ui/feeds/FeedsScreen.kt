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
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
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
import com.lkjhg.bandbox.feature.feeds.StockUniverse
import com.lkjhg.bandbox.ui.components.BandBoxCard
import com.lkjhg.bandbox.ui.components.IconTile
import com.lkjhg.bandbox.ui.components.PageScaffold
import com.lkjhg.bandbox.ui.components.SecondaryButton
import com.lkjhg.bandbox.ui.components.StatusChip
import com.lkjhg.bandbox.ui.theme.BandBoxTheme
import com.lkjhg.bandbox.ui.theme.FeatureColors

/**
 * 信息流（Tab 根页）。
 *
 * 结构：顶部红色保活提示（逐字见 [FeedNotices.KEEPALIVE]）→ 分类胶囊 →
 * 股指卡（分组 / 行情列表 / 自选编辑 / 刷新 / 同步）→ 汇率卡（基准币 / 币种 /
 * 汇率列表 / 刷新 / 同步）→ 热搜 / 快递 / RSS 占位卡。
 *
 * 数据来自手机端直连的免 Key 公开接口（腾讯 / 东财 / Frankfurter），
 * 手环端只收裁剪后的紧凑帧；这里展示的只是手机侧缓存与最近一次上游结果。
 */
@Composable
fun FeedsScreen() {
    val palette = BandBoxTheme.palette
    val features = BandBoxTheme.features
    val vm: FeedsViewModel = viewModel(factory = FeedsViewModel.factory())
    val stock by vm.stock.collectAsStateWithLifecycle()
    val fx by vm.fx.collectAsStateWithLifecycle()
    val connection by vm.connection.collectAsStateWithLifecycle()
    val connected = connection == ConnectionState.CONNECTED
    var selectedCategory by remember { mutableStateOf("全部") }

    PageScaffold(
        title = "信息流",
        actions = {
            IconButton(onClick = { vm.refreshAll() }) {
                Icon(
                    painter = painterResource(R.drawable.ic_refresh),
                    contentDescription = "刷新",
                    tint = palette.textPrimary,
                    modifier = Modifier.size(22.dp),
                )
            }
        },
    ) {
        KeepAliveNotice()

        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FeedCategoryChip("全部", selectedCategory == "全部") { selectedCategory = "全部" }
            FeedCategoryChip("股指", selectedCategory == "股指") { selectedCategory = "股指" }
            FeedCategoryChip("汇率", selectedCategory == "汇率") { selectedCategory = "汇率" }
            FeedCategoryChip("热搜", selectedCategory == "热搜") { selectedCategory = "热搜" }
            FeedCategoryChip("快递", selectedCategory == "快递") { selectedCategory = "快递" }
            FeedCategoryChip("RSS", selectedCategory == "RSS") { selectedCategory = "RSS" }
        }

        StockFeedCard(
            state = stock,
            connected = connected,
            colors = features.stock,
            onSelectGroup = vm::selectGroup,
            onRefresh = vm::refreshStock,
            onPush = vm::pushStock,
            onCustomInput = vm::onCustomInputChange,
            onAddCustom = vm::addCustomCode,
            onRemoveCustom = vm::removeCustomCode,
        )

        FxFeedCard(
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

        FeedPlaceholderCard(
            title = "快递查询",
            iconRes = R.drawable.ic_express,
            colors = features.express,
            description = "手机代理查询 · 取件码高亮同步\n支持手动添加包裹与取件码",
        )
        FeedPlaceholderCard(
            title = "热搜榜",
            iconRes = R.drawable.ic_hot,
            colors = features.hot,
            description = "多平台聚合 · 手机裁剪后下发\n微博 / 知乎 / B站 / 百度",
        )
        FeedPlaceholderCard(
            title = "RSS 阅读",
            iconRes = R.drawable.ic_rss,
            colors = features.rss,
            description = "OPML 导入 · 正文清洗分页下发\n手机解析，手环轻阅读",
        )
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
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(palette.stockUp.copy(alpha = 0.08f))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = FeedNotices.KEEPALIVE,
            style = BandBoxTheme.typography.bodySecondary.copy(fontSize = 13.sp, lineHeight = 19.sp),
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
    onAddCustom: () -> Unit,
    onRemoveCustom: (String) -> Unit,
) {
    val palette = BandBoxTheme.palette
    val snapshot = state.snapshot
    val cached = snapshot?.cached == true

    BandBoxCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconTile(
                iconRes = R.drawable.ic_stock,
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

        Spacer(Modifier.height(10.dp))
        if (snapshot != null && snapshot.ok) {
            for (item in snapshot.items) {
                StockQuoteRow(item)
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
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SecondaryButton(
                text = if (state.loading) "刷新中…" else "刷新",
                onClick = onRefresh,
                modifier = Modifier.weight(1f),
                enabled = !state.loading,
                fillMaxWidth = false,
            )
            SecondaryButton(
                text = if (state.pushing) "同步中…" else "同步到手环",
                onClick = onPush,
                modifier = Modifier.weight(1f),
                enabled = !state.pushing,
                fillMaxWidth = false,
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
                onAddCustom = onAddCustom,
                onRemoveCustom = onRemoveCustom,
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
private fun StockQuoteRow(item: FeedProtocol.StockItem) {
    val palette = BandBoxTheme.palette
    val sign = FeedProtocol.pctSign(item.pct)
    val pctColor = when (sign) {
        1 -> palette.stockUp
        -1 -> palette.stockDown
        else -> palette.textSecondary
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = item.name,
            style = BandBoxTheme.typography.body,
            color = palette.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = item.price,
            style = BandBoxTheme.typography.numeric,
            color = palette.textPrimary,
            textAlign = TextAlign.End,
            modifier = Modifier.width(96.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = "${item.pct}%",
            style = BandBoxTheme.typography.numeric,
            color = pctColor,
            textAlign = TextAlign.End,
            modifier = Modifier.width(76.dp),
        )
    }
}

@Composable
private fun CustomStockEditor(
    state: FeedsViewModel.StockCardState,
    onCustomInput: (String) -> Unit,
    onAddCustom: () -> Unit,
    onRemoveCustom: (String) -> Unit,
) {
    val palette = BandBoxTheme.palette
    Text(
        text = "自选代码（最多 ${FeedProtocol.MAX_STOCK_ITEMS} 只；美股区分大小写）",
        style = BandBoxTheme.typography.bodySecondary,
        color = palette.textSecondary,
    )
    Spacer(Modifier.height(6.dp))
    if (state.customCodes.isEmpty()) {
        Text(
            text = "还没有自选代码，添加后切到「自选」即可查看。",
            style = BandBoxTheme.typography.bodySecondary,
            color = palette.textSecondary,
        )
    } else {
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            for (code in state.customCodes) {
                RemovableCodeChip(code) { onRemoveCustom(code) }
            }
        }
    }
    Spacer(Modifier.height(8.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = state.customInput,
            onValueChange = onCustomInput,
            placeholder = { Text("sh000001 / hk00700 / usAAPL") },
            singleLine = true,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        SecondaryButton(
            text = "添加",
            onClick = onAddCustom,
            enabled = state.customInput.isNotBlank(),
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
                iconRes = R.drawable.ic_exchange,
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
            OutlinedTextField(
                value = state.baseInput,
                onValueChange = onBaseInput,
                placeholder = { Text("CNY") },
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
            for (item in snapshot.items) {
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
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SecondaryButton(
                text = if (state.loading) "刷新中…" else "刷新",
                onClick = onRefresh,
                modifier = Modifier.weight(1f),
                enabled = !state.loading,
                fillMaxWidth = false,
            )
            SecondaryButton(
                text = if (state.pushing) "同步中…" else "同步到手环",
                onClick = onPush,
                modifier = Modifier.weight(1f),
                enabled = !state.pushing,
                fillMaxWidth = false,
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
        OutlinedTextField(
            value = state.quoteInput,
            onValueChange = onQuoteInput,
            placeholder = { Text("USD / JPY") },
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

/** 分组 / 币种胶囊：选中蓝底白字，未选中浅灰；触控高度 ≥ 48dp。 */
@Composable
private fun GroupPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val palette = BandBoxTheme.palette
    val container = if (selected) palette.brandPrimary else palette.surfaceSubtle
    val content = if (selected) Color.White else palette.textSecondary
    Box(
        modifier = Modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(container)
            .clickable { onClick() }
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = BandBoxTheme.typography.bodySecondary.copy(fontSize = 13.sp),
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

/**
 * 分类胶囊：选中蓝底白字，未选中浅灰。触控高度 ≥ 48dp。
 */
@Composable
private fun FeedCategoryChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val palette = BandBoxTheme.palette
    val container = if (selected) palette.brandPrimary else palette.surfaceSubtle
    val content = if (selected) Color.White else palette.textSecondary
    Box(
        modifier = Modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(container)
            .clickable { onClick() }
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = BandBoxTheme.typography.bodySecondary.copy(fontSize = 13.sp),
            color = content,
        )
    }
}

/**
 * 预留聚合卡：24dp 图标 + 16sp 标题 + 右上「第三阶段接入」灰色标签 + 13sp 占位说明。
 */
@Composable
private fun FeedPlaceholderCard(
    title: String,
    iconRes: Int,
    colors: FeatureColors,
    description: String,
) {
    val palette = BandBoxTheme.palette
    BandBoxCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconTile(
                iconRes = iconRes,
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
