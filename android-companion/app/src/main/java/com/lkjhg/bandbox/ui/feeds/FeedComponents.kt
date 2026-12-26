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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lkjhg.bandbox.feature.feeds.FeedProtocol
import com.lkjhg.bandbox.feature.feeds.FeedTime
import com.lkjhg.bandbox.ui.components.BandBoxDialog
import com.lkjhg.bandbox.ui.components.BandBoxDialogButton
import com.lkjhg.bandbox.ui.components.BandBoxIcon
import com.lkjhg.bandbox.ui.components.BandBoxIcons
import com.lkjhg.bandbox.ui.components.PrimaryButton
import com.lkjhg.bandbox.ui.theme.BandBoxTheme
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.basic.TextFieldDefaults
import top.yukonga.miuix.kmp.symbol.VariableSymbol
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Calendar
import java.util.Locale

/**
 * 信息流 V2 通用格式化纯函数（无 Android 依赖，供 UI 与 JVM 单测共用）。
 */
internal object FeedFormatters {

    /** 市场简称：沪 / 深 / 港 / 美。 */
    fun marketShortLabel(code: String): String {
        val c = code.trim().lowercase(Locale.US)
        return when {
            c.startsWith("sh") -> "沪"
            c.startsWith("sz") -> "深"
            c.startsWith("hk") -> "港"
            c.startsWith("us") -> "美"
            else -> ""
        }
    }

    /** 市场完整标签：沪市 / 深市 / 港股 / 美股。 */
    fun marketFullLabel(code: String): String {
        val c = code.trim().lowercase(Locale.US)
        return when {
            c.startsWith("sh") -> "沪市"
            c.startsWith("sz") -> "深市"
            c.startsWith("hk") -> "港股"
            c.startsWith("us") -> "美股"
            else -> "市场"
        }
    }

    /** 去掉市场前缀后的展示代码（`sh600519` → `600519`，`usAAPL` → `AAPL`）。 */
    fun displayStockCode(code: String): String {
        val c = code.trim()
        if (c.length <= 2) return c
        val prefix = c.substring(0, 2).lowercase(Locale.US)
        return if (prefix in setOf("sh", "sz", "hk", "us")) c.substring(2) else c
    }

    /** 股票行次级标识：`沪 · 600519`。 */
    fun stockSubtitle(code: String, fullMarket: Boolean = false): String {
        val market = if (fullMarket) marketFullLabel(code) else marketShortLabel(code)
        val sym = displayStockCode(code)
        return if (market.isNotEmpty()) "$market · $sym" else sym
    }

    /** 市场计价币种符号。 */
    fun currencySymbol(code: String): String {
        val c = code.trim().lowercase(Locale.US)
        return when {
            c.startsWith("hk") -> "HK$"
            c.startsWith("us") -> "$"
            else -> "¥"
        }
    }

    /** 千分位金额格式化（保留 2 位小数）。 */
    fun formatMoney(amount: BigDecimal, code: String? = null): String {
        val scaled = amount.setScale(2, RoundingMode.HALF_UP)
        val fmt = DecimalFormat("#,##0.00", DecimalFormatSymbols(Locale.US))
        val text = fmt.format(scaled)
        return if (code != null) "${currencySymbol(code)}$text" else text
    }

    /** 盈亏带符号格式化（`+1,240.00` / `-320.50` / `0.00`）。 */
    fun formatSignedPnl(holding: FeedProtocol.StockHolding): String {
        val buy = holding.buyTotal.toBigDecimalOrNull() ?: return "--"
        val cur = holding.curTotal.toBigDecimalOrNull() ?: return "--"
        val diff = cur.subtract(buy).setScale(2, RoundingMode.HALF_UP)
        val fmt = DecimalFormat("#,##0.00", DecimalFormatSymbols(Locale.US))
        return when {
            diff.signum() > 0 -> "+${fmt.format(diff)}"
            diff.signum() < 0 -> fmt.format(diff)
            else -> "0.00"
        }
    }

    /** `MM-dd HH:mm` 或 `HH:mm` 提取纯时分（`12-25 16:14` → `16:14`）。 */
    fun clockOnly(shortTime: String): String {
        val t = shortTime.trim()
        val idx = t.indexOf(' ')
        return if (idx in 0 until t.length - 1) t.substring(idx + 1) else t
    }

    /** 时间戳格式化为北京时间 `HH:mm`。 */
    fun formatClockMillis(epochMillis: Long): String {
        if (epochMillis <= 0L) return ""
        return clockOnly(FeedTime.formatShortTime(epochMillis, FeedTime.BEIJING))
    }

    /**
     * RSS 相对日期：今天显示 `HH:mm`，昨天显示 `昨天`，同一年更早显示 `MM-dd`，跨年显示 `yyyy-MM-dd`。
     */
    fun formatRelativeRssTime(
        epochMillis: Long?,
        nowMillis: Long,
        timeUnknown: Boolean = false,
    ): String {
        if (timeUnknown || epochMillis == null || epochMillis <= 0L) return "时间未知"
        val zone = FeedTime.BEIJING
        val targetCal = Calendar.getInstance(zone).apply { timeInMillis = epochMillis }
        val nowCal = Calendar.getInstance(zone).apply { timeInMillis = nowMillis }

        val sameYear = targetCal.get(Calendar.YEAR) == nowCal.get(Calendar.YEAR)
        val sameDay = sameYear && targetCal.get(Calendar.DAY_OF_YEAR) == nowCal.get(Calendar.DAY_OF_YEAR)
        if (sameDay) {
            return clockOnly(FeedTime.formatShortTime(epochMillis, zone))
        }
        val yesterdayCal = Calendar.getInstance(zone).apply {
            timeInMillis = nowMillis
            add(Calendar.DAY_OF_YEAR, -1)
        }
        val isYesterday = targetCal.get(Calendar.YEAR) == yesterdayCal.get(Calendar.YEAR) &&
            targetCal.get(Calendar.DAY_OF_YEAR) == yesterdayCal.get(Calendar.DAY_OF_YEAR)
        if (isYesterday) return "昨天"

        val iso = FeedTime.formatIsoDate(epochMillis, zone)
        return if (sameYear && iso.length >= 10) iso.substring(5) else iso
    }

    /** 从订阅地址提取域名（`https://www.ithome.com/rss/` → `www.ithome.com`）。 */
    fun extractDomain(url: String): String {
        val after = url.trim().substringAfter("://", missingDelimiterValue = url.trim())
        return after.substringBefore('/').substringBefore('?').substringBefore('#')
    }
}

/** 区域标题行：左侧标题 + 可选弱化副标题/计数，右侧固定强调色操作入口。 */
@Composable
internal fun FeedActionTextButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leadingIcon: VariableSymbol? = null,
    enabled: Boolean = true,
    danger: Boolean = false,
    muted: Boolean = false,
) {
    val palette = BandBoxTheme.palette
    val color = when {
        !enabled -> palette.textSecondary.copy(alpha = 0.45f)
        danger -> palette.stockUp
        muted -> palette.textSecondary
        else -> palette.brandPrimary
    }
    Row(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        if (leadingIcon != null) {
            BandBoxIcon(
                icon = leadingIcon,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = color,
            )
        }
        Text(
            text = text,
            style = BandBoxTheme.typography.bodySecondary.copy(
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
            ),
            color = color,
            maxLines = 1,
        )
    }
}

/** 搜索框：柔和底槽、左侧搜索图标、右侧轻量加载或一键清空按钮，支持键盘 Search 动作。 */
@Composable
internal fun FeedSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    onClear: () -> Unit = { onQueryChange("") },
    onSearch: (() -> Unit)? = null,
    loading: Boolean = false,
    focusRequester: FocusRequester? = null,
) {
    val palette = BandBoxTheme.palette
    // 使用 TextFieldValue 并在本地同步维护光标位置，彻底避免首个字符输入时
    // 因 StateFlow 回写或尾标显隐触发的光标回跳到 0 的问题。
    var fieldValue by remember {
        mutableStateOf(TextFieldValue(text = query, selection = TextRange(query.length)))
    }
    if (fieldValue.text != query) {
        fieldValue = TextFieldValue(
            text = query,
            selection = TextRange(query.length),
        )
    }

    val fieldModifier = if (focusRequester != null) {
        modifier.fillMaxWidth().focusRequester(focusRequester)
    } else {
        modifier.fillMaxWidth()
    }
    @Suppress("DEPRECATION")
    TextField(
        value = fieldValue,
        onValueChange = { next ->
            val prevText = fieldValue.text
            fieldValue = next
            if (next.text != prevText) {
                onQueryChange(next.text)
            }
        },
        modifier = fieldModifier,
        insideMargin = DpSize(12.dp, 11.dp),
        colors = TextFieldDefaults.textFieldColors(
            backgroundColor = palette.surfaceSubtle,
            labelColor = palette.textSecondary,
            borderColor = palette.brandPrimary,
        ),
        cornerRadius = 14.dp,
        label = placeholder,
        useLabelAsPlaceholder = placeholder.isNotBlank(),
        textStyle = BandBoxTheme.typography.body,
        singleLine = true,
        maxLines = 1,
        minLines = 1,
        keyboardOptions = KeyboardOptions(
            imeAction = if (onSearch != null) ImeAction.Search else ImeAction.Done,
        ),
        keyboardActions = KeyboardActions(
            onSearch = { onSearch?.invoke() },
            onDone = { onSearch?.invoke() },
        ),
        leadingIcon = {
            Box(
                modifier = Modifier.padding(start = 12.dp, end = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                BandBoxIcon(
                    icon = BandBoxIcons.Search,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = palette.textSecondary,
                )
            }
        },
        trailingIcon = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(end = 6.dp),
            ) {
                if (loading) {
                    InfiniteProgressIndicator(
                        modifier = Modifier
                            .padding(end = 4.dp)
                            .size(16.dp),
                    )
                }
                val hasQuery = fieldValue.text.isNotEmpty()
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .alpha(if (hasQuery) 1f else 0f)
                        .clip(CircleShape)
                        .clickable(
                            enabled = hasQuery,
                            role = Role.Button,
                            onClick = {
                                fieldValue = TextFieldValue(text = "", selection = TextRange.Zero)
                                onClear()
                            },
                        )
                        .semantics { contentDescription = "清空搜索" },
                    contentAlignment = Alignment.Center,
                ) {
                    BandBoxIcon(
                        icon = BandBoxIcons.Clear,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = palette.textSecondary,
                    )
                }
            }
        },
    )
}

/** 轻量匹配高亮文本（用于股票搜索结果中强调命中名称或代码片段）。 */
@Composable
internal fun FeedHighlightText(
    text: String,
    query: String,
    baseColor: Color,
    highlightColor: Color,
    style: TextStyle,
    modifier: Modifier = Modifier,
    maxLines: Int = 1,
    overflow: TextOverflow = TextOverflow.Ellipsis,
) {
    val q = query.trim()
    val annotated: AnnotatedString = if (q.isEmpty()) {
        AnnotatedString(text)
    } else {
        val lowerText = text.lowercase(Locale.US)
        val lowerQ = q.lowercase(Locale.US)
        val start = lowerText.indexOf(lowerQ)
        if (start < 0) {
            AnnotatedString(text)
        } else {
            buildAnnotatedString {
                append(text)
                addStyle(
                    style = SpanStyle(color = highlightColor, fontWeight = FontWeight.SemiBold),
                    start = start,
                    end = (start + lowerQ.length).coerceAtMost(text.length),
                )
            }
        }
    }
    Text(
        text = annotated,
        style = style,
        color = baseColor,
        maxLines = maxLines,
        overflow = overflow,
        modifier = modifier,
    )
}

/** 简洁空状态视图（无冗余大插图，图标 + 短标题 + 可选操作按钮）。 */
@Composable
internal fun FeedEmptyState(
    icon: VariableSymbol,
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    val palette = BandBoxTheme.palette
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 28.dp, horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .background(palette.surfaceSubtle),
            contentAlignment = Alignment.Center,
        ) {
            BandBoxIcon(
                icon = icon,
                contentDescription = null,
                modifier = Modifier.size(24.dp),
                tint = palette.textSecondary,
            )
        }
        Spacer(Modifier.height(2.dp))
        Text(
            text = title,
            style = BandBoxTheme.typography.body.copy(fontWeight = FontWeight.Medium),
            color = palette.textPrimary,
            textAlign = TextAlign.Center,
        )
        if (!subtitle.isNullOrBlank()) {
            Text(
                text = subtitle,
                style = BandBoxTheme.typography.bodySecondary,
                color = palette.textSecondary,
                textAlign = TextAlign.Center,
            )
        }
        if (!actionLabel.isNullOrBlank() && onAction != null) {
            Spacer(Modifier.height(4.dp))
            PrimaryButton(
                text = actionLabel,
                onClick = onAction,
                fillMaxWidth = false,
                compact = true,
            )
        }
    }
}

/** 分组小标题（可选数量弱化文本与折叠箭头）。 */
@Composable
internal fun FeedListGroupHeader(
    title: String,
    count: Int? = null,
    modifier: Modifier = Modifier,
    collapsible: Boolean = false,
    expanded: Boolean = true,
    onToggle: (() -> Unit)? = null,
) {
    val palette = BandBoxTheme.palette
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 38.dp)
            .then(
                if (collapsible && onToggle != null) {
                    Modifier.clickable(role = Role.Button, onClick = onToggle)
                } else {
                    Modifier
                },
            )
            .padding(top = 10.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = BandBoxTheme.typography.caption.copy(
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
            ),
            color = palette.textSecondary,
        )
        if (count != null) {
            Spacer(Modifier.width(6.dp))
            Text(
                text = count.toString(),
                style = BandBoxTheme.typography.numeric.copy(
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                ),
                color = palette.textSecondary.copy(alpha = 0.72f),
            )
        }
        Spacer(Modifier.weight(1f))
        if (collapsible) {
            BandBoxIcon(
                icon = BandBoxIcons.ChevronRight,
                contentDescription = if (expanded) "收起" else "展开",
                modifier = Modifier
                    .size(16.dp)
                    .rotate(if (expanded) -90f else 90f),
                tint = palette.textSecondary,
            )
        }
    }
}

/** 极克制的次级标签（仅摘要 / EN / 续读 等）。 */
@Composable
internal fun FeedBadgeTag(
    text: String,
    modifier: Modifier = Modifier,
    accent: Boolean = false,
) {
    val palette = BandBoxTheme.palette
    val bg = if (accent) palette.brandContainer else palette.surfaceSubtle
    val fg = if (accent) palette.brandPrimary else palette.textSecondary
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(bg)
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        Text(
            text = text,
            style = BandBoxTheme.typography.caption.copy(
                fontSize = 11.sp,
                lineHeight = 14.sp,
                fontWeight = FontWeight.Medium,
            ),
            color = fg,
            maxLines = 1,
        )
    }
}

/** 通用带开关列表行（点击行体与切换开关相互独立，最小行高 60dp）。 */
@Composable
internal fun FeedSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    subtitleIsError: Boolean = false,
    onRowClick: (() -> Unit)? = null,
) {
    val palette = BandBoxTheme.palette
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 60.dp)
            .then(
                if (onRowClick != null) Modifier.clickable(onClick = onRowClick) else Modifier,
            )
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = title,
                style = BandBoxTheme.typography.body.copy(
                    fontSize = 15.5.sp,
                    fontWeight = FontWeight.Medium,
                ),
                color = palette.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (subtitleIsError) {
                        BandBoxIcon(
                            icon = BandBoxIcons.Error,
                            contentDescription = null,
                            modifier = Modifier.size(13.dp),
                            tint = palette.statusWarning,
                        )
                    }
                    Text(
                        text = subtitle,
                        style = BandBoxTheme.typography.bodySecondary.copy(fontSize = 12.5.sp),
                        color = if (subtitleIsError) palette.statusWarning else palette.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
        )
    }
}

/** 通用二级菜单行（如「备用数据源 ›」「导入与导出 ›」）。 */
@Composable
internal fun FeedMenuRow(
    title: String,
    modifier: Modifier = Modifier,
    value: String? = null,
    onClick: () -> Unit,
) {
    val palette = BandBoxTheme.palette
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = BandBoxTheme.typography.body.copy(
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
            ),
            color = palette.textPrimary,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (!value.isNullOrBlank()) {
            Text(
                text = value,
                style = BandBoxTheme.typography.bodySecondary.copy(fontSize = 13.sp),
                color = palette.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(end = 4.dp),
            )
        }
        BandBoxIcon(
            icon = BandBoxIcons.ChevronRight,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
            tint = palette.textSecondary.copy(alpha = 0.7f),
        )
    }
}

/** 统一确认弹窗（明确显示影响范围）。 */
@Composable
internal fun FeedConfirmDialog(
    title: String,
    message: String,
    confirmText: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    cancelText: String = "取消",
    danger: Boolean = true,
) {
    BandBoxDialog(
        title = title,
        summary = message,
        onDismissRequest = onDismiss,
        actions = {
            BandBoxDialogButton(
                text = confirmText,
                onClick = onConfirm,
                primary = !danger,
                danger = danger,
            )
            BandBoxDialogButton(
                text = cancelText,
                onClick = onDismiss,
            )
        },
    )
}
