package com.lkjhg.bandbox.ui.feeds

import androidx.compose.foundation.Canvas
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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lkjhg.bandbox.R
import com.lkjhg.bandbox.ui.components.BandBoxCard
import com.lkjhg.bandbox.ui.components.IconTile
import com.lkjhg.bandbox.ui.components.PageScaffold
import com.lkjhg.bandbox.ui.components.StatusChip
import com.lkjhg.bandbox.ui.theme.BandBoxTheme
import com.lkjhg.bandbox.ui.theme.FeatureColors

/**
 * 信息流（Tab 根页，预留页）。
 *
 * 结构照 04 参考图：顶部分类胶囊 + 五张聚合卡。
 * 全部数据能力属于第三阶段，卡片只放占位说明，不渲染任何真实行情 / 快递单号 / 热搜数据。
 */
@Composable
fun FeedsScreen() {
    val palette = BandBoxTheme.palette
    val features = BandBoxTheme.features
    var selectedCategory by remember { mutableStateOf("全部") }

    PageScaffold(
        title = "信息流",
        actions = {
            IconButton(onClick = {}, enabled = false) {
                SearchIcon(tint = palette.textSecondary)
            }
            IconButton(onClick = {}, enabled = false) {
                Icon(
                    painter = painterResource(R.drawable.ic_refresh),
                    contentDescription = "刷新",
                    tint = palette.textSecondary,
                    modifier = Modifier.size(22.dp),
                )
            }
        },
    ) {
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

        FeedPlaceholderCard(
            title = "股指行情",
            iconRes = R.drawable.ic_stock,
            colors = features.stock,
            description = "手机代理拉取 · 手环按需刷新\nA 股 / 全球 / 自选分组，第三阶段接入",
        )
        FeedPlaceholderCard(
            title = "实时汇率",
            iconRes = R.drawable.ic_exchange,
            colors = features.exchange,
            description = "手机代理拉取 · 手环按需刷新\nCNY 基准，常用币种离线换算",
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

/**
 * 搜索图标（Canvas 自绘，避免引入 material-icons 依赖）。
 */
@Composable
private fun SearchIcon(modifier: Modifier = Modifier, tint: Color) {
    Canvas(modifier = modifier.size(24.dp)) {
        val stroke = 2.dp.toPx()
        drawCircle(
            color = tint,
            radius = size.minDimension * 0.30f,
            center = Offset(size.width * 0.42f, size.height * 0.42f),
            style = Stroke(width = stroke),
        )
        drawLine(
            color = tint,
            start = Offset(size.width * 0.70f, size.height * 0.70f),
            end = Offset(size.width * 0.92f, size.height * 0.92f),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
    }
}
