package com.lkjhg.bandbox.ui.feeds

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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lkjhg.bandbox.feature.feeds.FeedProtocol
import com.lkjhg.bandbox.feature.feeds.FeedsViewModel
import com.lkjhg.bandbox.feature.feeds.StockUniverse
import com.lkjhg.bandbox.ui.components.BandBoxCard
import com.lkjhg.bandbox.ui.components.BandBoxDivider
import com.lkjhg.bandbox.ui.components.BandBoxIcon
import com.lkjhg.bandbox.ui.components.BandBoxIcons
import com.lkjhg.bandbox.ui.components.BandBoxSegmentedControl
import com.lkjhg.bandbox.ui.components.SecondaryButton
import com.lkjhg.bandbox.ui.theme.BandBoxTheme
import com.lkjhg.bandbox.ui.theme.FeatureColors
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.Text

/**
 * 股指行情与自选主页（V2 改版）。
 *
 * - 四个市场分组（A股 / 港股 / 美股 / 自选）等宽排列，无横向滚动；
 * - 自选页直接展示本地自选列表与持仓盈亏，无行情时价格显示 `--`，仍可点击编辑与移出；
 * - 顶部右侧固定「＋ 添加」入口，点击弹出底部大型搜索面板；
 * - 移除旧版重复的自选横向标签栏与常驻表单输入区。
 */
@Composable
internal fun StockFeedSection(
    state: FeedsViewModel.StockCardState,
    connected: Boolean,
    colors: FeatureColors,
    onSelectGroup: (String) -> Unit,
    onOpenAddSheet: () -> Unit,
    onEditHolding: (code: String, name: String) -> Unit,
    onRefresh: () -> Unit,
    onPush: () -> Unit,
) {
    val palette = BandBoxTheme.palette
    val snapshot = state.snapshot
    val isCustom = state.group == "custom"
    val groups = StockUniverse.GROUPS
    val selectedIdx = groups.indexOf(state.group).coerceAtLeast(0)

    BandBoxCard {
        // 等宽市场分段器：A股 / 港股 / 美股 / 自选。
        BandBoxSegmentedControl(
            labels = groups.map { StockUniverse.GROUP_LABELS[it] ?: it },
            selectedIndex = selectedIdx,
            onSelect = { onSelectGroup(groups[it]) },
            height = 38.dp,
        )

        Spacer(Modifier.height(14.dp))

        if (isCustom) {
            // 自选头部：弱化计数 + 主题强调色「＋ 添加」入口（始终可见）。
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "我的自选",
                        style = BandBoxTheme.typography.cardTitle,
                        color = palette.textPrimary,
                    )
                    Text(
                        text = "${state.customCodes.size}/${FeedProtocol.MAX_STOCK_ITEMS}",
                        style = BandBoxTheme.typography.numeric.copy(
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                        ),
                        color = palette.textSecondary,
                    )
                    if (state.loading) {
                        InfiniteProgressIndicator(modifier = Modifier.size(14.dp))
                    }
                }
                FeedActionTextButton(
                    text = "添加",
                    leadingIcon = BandBoxIcons.Add,
                    onClick = onOpenAddSheet,
                    enabled = true,
                )
            }

            Spacer(Modifier.height(4.dp))

            if (state.customCodes.isEmpty()) {
                FeedEmptyState(
                    icon = BandBoxIcons.Stock,
                    title = "还没有自选股票",
                    subtitle = "点击添加搜索名称、拼音或股票代码",
                    actionLabel = "添加自选",
                    onAction = onOpenAddSheet,
                )
            } else {
                // 列头
                StockColumnHeader(nameLabel = "股票名称")

                val liveByCode = snapshot?.takeIf { it.ok && it.group == "custom" }
                    ?.items?.associateBy { it.code }.orEmpty()

                state.customCodes.forEachIndexed { index, code ->
                    if (index > 0) BandBoxDivider()
                    val live = liveByCode[code] ?: state.knownQuotes[code]
                    val name = state.customNames[code]?.takeIf { it.isNotBlank() }
                        ?: live?.name?.takeIf { it.isNotBlank() }
                        ?: StockUniverse.builtInName(code)
                        ?: FeedFormatters.displayStockCode(code)
                    val buy = state.customBuys[code].orEmpty()
                    val shares = state.customShares[code].orEmpty()
                    val displayItem = FeedProtocol.StockItem(
                        code = code,
                        name = name,
                        price = live?.price?.takeIf { it.isNotBlank() } ?: "--",
                        pct = live?.pct?.takeIf { it.isNotBlank() } ?: "--",
                        buy = buy,
                        shares = shares,
                        change = live?.change.orEmpty(),
                    )
                    StockQuoteRowV2(
                        item = displayItem,
                        onClick = { onEditHolding(code, name) },
                    )
                }
            }
        } else {
            // 内置指数列表（A股 / 港股 / 美股）
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "${StockUniverse.GROUP_LABELS[state.group] ?: state.group}指数",
                    style = BandBoxTheme.typography.cardTitle,
                    color = palette.textPrimary,
                    modifier = Modifier.weight(1f),
                )
                if (state.loading) {
                    InfiniteProgressIndicator(modifier = Modifier.size(14.dp))
                }
            }
            Spacer(Modifier.height(6.dp))

            if (snapshot != null && snapshot.ok && snapshot.items.isNotEmpty()) {
                StockColumnHeader(nameLabel = "指数名称")
                snapshot.items.forEachIndexed { index, item ->
                    if (index > 0) BandBoxDivider()
                    StockQuoteRowV2(item = item, onClick = null)
                }
            } else if (state.loading) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 32.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "正在获取最新行情…",
                        style = BandBoxTheme.typography.bodySecondary,
                        color = palette.textSecondary,
                    )
                }
            } else {
                FeedEmptyState(
                    icon = BandBoxIcons.Stock,
                    title = "暂未获取到行情",
                    subtitle = state.error ?: "请检查网络后重试",
                    actionLabel = "重新加载",
                    onAction = onRefresh,
                )
            }
        }

        // 状态摘要行（简洁单行，避免重复堆叠）。
        val hasRows = if (isCustom) state.customCodes.isNotEmpty() else (snapshot != null && snapshot.ok)
        if (hasRows && snapshot != null && snapshot.ok) {
            Spacer(Modifier.height(10.dp))
            val timeText = FeedFormatters.clockOnly(snapshot.fetchedAt)
            val srcText = sourceLabel(snapshot.src)
            val cacheSuffix = if (snapshot.cached) " · 缓存" else ""
            Text(
                text = "更新于 $timeText · $srcText$cacheSuffix",
                style = BandBoxTheme.typography.caption.copy(
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Normal,
                ),
                color = if (snapshot.cached) palette.statusWarning else palette.textSecondary,
            )
        }

        state.error?.takeIf { hasRows }?.let { err ->
            Spacer(Modifier.height(6.dp))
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
                    modifier = Modifier.weight(1f),
                )
            }
        }

        // 底部主操作：同步到手环。
        if (!isCustom || state.customCodes.isNotEmpty()) {
            Spacer(Modifier.height(14.dp))
            SecondaryButton(
                text = if (state.pushing) "同步中…" else "同步到手环",
                onClick = onPush,
                enabled = !state.pushing,
                tonal = true,
                fillMaxWidth = true,
                compact = false,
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

        Spacer(Modifier.height(10.dp))
        Text(
            text = FeedNotices.STOCK_DISCLAIMER,
            style = BandBoxTheme.typography.caption.copy(
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Normal,
            ),
            color = palette.textSecondary.copy(alpha = 0.85f),
        )
    }
}

@Composable
private fun StockColumnHeader(nameLabel: String) {
    val palette = BandBoxTheme.palette
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = nameLabel,
            style = BandBoxTheme.typography.caption.copy(fontSize = 12.sp),
            color = palette.textSecondary,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = "最新价",
            style = BandBoxTheme.typography.caption.copy(fontSize = 12.sp),
            color = palette.textSecondary,
            textAlign = TextAlign.End,
            modifier = Modifier.width(80.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = "涨跌幅",
            style = BandBoxTheme.typography.caption.copy(fontSize = 12.sp),
            color = palette.textSecondary,
            textAlign = TextAlign.End,
            modifier = Modifier.width(72.dp),
        )
    }
}

@Composable
private fun StockQuoteRowV2(
    item: FeedProtocol.StockItem,
    onClick: (() -> Unit)?,
) {
    val palette = BandBoxTheme.palette
    val hasPct = item.pct != "--" && item.pct.isNotBlank()
    val sign = if (hasPct) FeedProtocol.pctSign(item.pct) else 0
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
    val hasHolding = item.buy.isNotBlank() || item.shares.isNotBlank()
    val holding = if (hasHolding) FeedProtocol.computeStockHolding(item) else null
    val pnlColor = when (holding?.pnlSign) {
        1 -> palette.stockUp
        -1 -> palette.stockDown
        else -> palette.textSecondary
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 58.dp)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(vertical = 10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.name,
                    style = BandBoxTheme.typography.body.copy(
                        fontSize = 15.5.sp,
                        lineHeight = 20.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = palette.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = FeedFormatters.stockSubtitle(item.code),
                    style = BandBoxTheme.typography.caption.copy(
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Normal,
                    ),
                    color = palette.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(6.dp))
            Text(
                text = item.price,
                style = BandBoxTheme.typography.numeric.copy(
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = if (item.price == "--") palette.textSecondary else palette.textPrimary,
                textAlign = TextAlign.End,
                maxLines = 1,
                modifier = Modifier.width(80.dp),
            )
            Spacer(Modifier.width(8.dp))
            Box(
                modifier = Modifier
                    .width(72.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(pctBg)
                    .padding(horizontal = 5.dp, vertical = 5.dp),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Text(
                    text = if (hasPct) "${item.pct}%" else "--",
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

        // 持仓信息独占一行，避免挤压名称与价格。
        if (holding != null) {
            Spacer(Modifier.height(5.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                val qtyLabel = when {
                    item.shares.isNotBlank() -> "持仓 ${item.shares}股"
                    item.buy.isNotBlank() -> "买入 ${item.buy}"
                    else -> ""
                }
                if (qtyLabel.isNotEmpty()) {
                    Text(
                        text = qtyLabel,
                        style = BandBoxTheme.typography.numeric.copy(
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Normal,
                        ),
                        color = palette.textSecondary,
                    )
                }
                val signedPnl = FeedFormatters.formatSignedPnl(holding)
                if (signedPnl != "--") {
                    Text(
                        text = "盈亏 $signedPnl",
                        style = BandBoxTheme.typography.numeric.copy(
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                        ),
                        color = pnlColor,
                    )
                } else if (item.shares.isNotBlank() && item.buy.isNotBlank()) {
                    Text(
                        text = "买入 ${item.buy}",
                        style = BandBoxTheme.typography.numeric.copy(
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Normal,
                        ),
                        color = palette.textSecondary,
                    )
                }
            }
        }
    }
}
