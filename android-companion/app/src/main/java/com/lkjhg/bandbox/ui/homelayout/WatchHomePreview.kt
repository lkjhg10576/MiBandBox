package com.lkjhg.bandbox.ui.homelayout

import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lkjhg.bandbox.feature.homelayout.HomeLayoutPlanner
import com.lkjhg.bandbox.feature.homelayout.HomePreviewCatalogData
import com.lkjhg.bandbox.feature.homelayout.HomePreviewItem
import com.lkjhg.bandbox.feature.homelayout.WatchProfileSpec
import top.yukonga.miuix.kmp.basic.Text
import java.util.concurrent.ConcurrentHashMap

/** 进程级预览图缓存（assets/home_preview 目录下资源），避免拖动重组时重复解码 PNG。 */
internal object HomePreviewAssets {
    private val cache = ConcurrentHashMap<String, ImageBitmap>()

    fun load(context: Context, assetPath: String): ImageBitmap? {
        cache[assetPath]?.let { return it }
        return runCatching {
            context.assets.open(assetPath).use { stream ->
                BitmapFactory.decodeStream(stream)?.asImageBitmap()
            }
        }.getOrNull()?.also { bmp ->
            cache[assetPath] = bmp
        }
    }
}

@Composable
internal fun rememberPreviewAsset(assetPath: String): ImageBitmap? {
    val context = LocalContext.current
    return remember(context, assetPath) {
        HomePreviewAssets.load(context.applicationContext, assetPath)
    }
}

/**
 * 1:1 比例缩放的手环主页实时预览组件。
 *
 * - 严格使用 `HomePreviewCatalogData.PROFILES` 中物化自 `home.ux` + `PageHead.ux` 的几何参数；
 * - 列表视口按真实可视高度裁切（band9 244/334、band10 278/368、pro336 218/308、rw432 278/368），
 *   绝不把每页 8 项压缩进一屏，支持页内纵向滚动；
 * - 氛围光复用项目原始 `homeGlow.png`（圆屏复用 `homeGlowCircle.png`）；低性能模式切换为纯黑底 + 实色卡片；
 * - 圆屏（watch466 / watch466_41 / watch480）使用圆形表圈、`grid` 渲染 3-4-3 行网格（每页 10 项）、
 *   `list` 居中渲染单栏列表（每页 8 项），并固定使用底部 `.pagerC` + `.pgNumC` 翻页条；
 * - 目标日卡片只展示示例文案，不读取用户真实目标日内容；
 * - 支持左右滑动翻页、点击预览内置翻页条，以及点击画面放大查看。
 */
@Composable
fun WatchHomePreview(
    spec: WatchProfileSpec,
    previewStyle: String,
    showToday: Boolean,
    lowPerf: Boolean,
    items: List<HomePreviewItem>,
    page: Int,
    pageCount: Int,
    highlightedToolId: String?,
    onPageChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
    pageSize: Int = HomePreviewCatalogData.HOME_PAGE_SIZE,
    maxWidth: Dp = 260.dp,
    maxHeight: Dp = 280.dp,
    onEnlarge: (() -> Unit)? = null,
) {
    val density = LocalDensity.current
    val glowAsset = if (spec.isCircle) HomePreviewCatalogData.GLOW_CIRCLE_ASSET else HomePreviewCatalogData.GLOW_ASSET
    val glowBitmap = if (!lowPerf) rememberPreviewAsset(glowAsset) else null
    val isCircleGrid = spec.isCircle && previewStyle != "list"
    val safePage = HomeLayoutPlanner.clampPage(page, pageCount)
    val pageItems = remember(items, safePage, pageSize) {
        HomeLayoutPlanner.pageSlice(items, safePage, pageSize)
    }
    val circleRows = remember(pageItems, spec, showToday, isCircleGrid) {
        if (isCircleGrid) HomeLayoutPlanner.buildCircleRows(pageItems, spec, showToday) else emptyList()
    }
    val listScroll = rememberScrollState()

    // 切换页码或高亮目标改变时自动滚到可见区（圆屏 3-4-3 一屏完整展示，无需滚动）。
    LaunchedEffect(safePage, previewStyle, showToday, highlightedToolId, isCircleGrid) {
        if (isCircleGrid) return@LaunchedEffect
        val targetIdx = if (highlightedToolId != null) {
            pageItems.indexOfFirst { it.id == highlightedToolId }
        } else {
            -1
        }
        if (targetIdx >= 0) {
            val itemPx = if (previewStyle == "list") {
                spec.rowH + spec.rowGap
            } else {
                spec.gridRowH
            }
            val row = if (previewStyle == "list") targetIdx else targetIdx / 2
            val viewportH = if (showToday) spec.listH else spec.listHUp
            val maxScale = minOf(maxWidth.value / spec.screenW.toFloat(), maxHeight.value / spec.screenH.toFloat())
            val s = with(density) { (maxScale.dp).toPx() }
            val desiredTop = (row * itemPx * s).toInt()
            val desiredBottom = ((row + 1) * itemPx * s).toInt()
            val vpPx = (viewportH * s).toInt()
            if (desiredBottom <= vpPx) {
                listScroll.scrollTo(0)
            } else if (desiredTop < listScroll.value) {
                listScroll.scrollTo(desiredTop)
            } else if (desiredBottom > listScroll.value + vpPx) {
                listScroll.scrollTo((desiredBottom - vpPx).coerceAtLeast(0))
            }
        } else {
            listScroll.scrollTo(0)
        }
    }

    BoxWithConstraints(
        modifier = modifier,
        contentAlignment = Alignment.Center,
    ) {
        val availW = minOf(maxWidth, if (this.maxWidth < Dp.Infinity) this.maxWidth else maxWidth)
        val availH = minOf(maxHeight, if (this.maxHeight < Dp.Infinity) this.maxHeight else maxHeight)
        val pad = 4.dp
        val scale = minOf(
            (availW - pad * 2).value / spec.screenW.toFloat(),
            (availH - pad * 2).value / spec.screenH.toFloat(),
        ).coerceAtLeast(0.25f)

        val screenDpW = (spec.screenW * scale).dp
        val screenDpH = (spec.screenH * scale).dp
        val cornerPx = if (spec.shape == "pill-shaped") spec.capRadius else if (spec.id == "rw432") 54 else 40
        val cornerDp = (cornerPx * scale).dp
        val screenShape = if (spec.isCircle) CircleShape else RoundedCornerShape(cornerDp)
        val bezelShape = if (spec.isCircle) CircleShape else RoundedCornerShape(cornerDp + 3.dp)

        fun px(v: Int): Dp = (v * scale).dp
        fun pxF(v: Float): Dp = (v * scale).dp
        fun spS(v: Int) = (v * scale).coerceAtLeast(5.5f).sp

        var dragAccum by remember { mutableFloatStateOf(0f) }

        Box(
            modifier = Modifier
                .size(width = screenDpW + 6.dp, height = screenDpH + 6.dp)
                .clip(bezelShape)
                .background(Color(0xFF1E222B))
                .border(1.dp, Color(0xFF3E4452), bezelShape)
                .padding(3.dp),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(width = screenDpW, height = screenDpH)
                    .clip(screenShape)
                    .background(Color.Black)
                    .then(
                        if (onEnlarge != null) Modifier.clickable { onEnlarge() } else Modifier,
                    )
                    .pointerInput(safePage, pageCount) {
                        detectHorizontalDragGestures(
                            onDragStart = { dragAccum = 0f },
                            onHorizontalDrag = { _, dragAmount -> dragAccum += dragAmount },
                            onDragEnd = {
                                if (dragAccum < -48f && safePage < pageCount) {
                                    onPageChange(safePage + 1)
                                } else if (dragAccum > 48f && safePage > 1) {
                                    onPageChange(safePage - 1)
                                }
                                dragAccum = 0f
                            },
                            onDragCancel = { dragAccum = 0f },
                        )
                    },
            ) {
                // 氛围光层（低性能模式下完全不绘制）。
                if (glowBitmap != null) {
                    Image(
                        bitmap = glowBitmap,
                        contentDescription = null,
                        contentScale = ContentScale.FillBounds,
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                // 顶部时钟与 BandBox 大字标（对应 PageHead.ux big 模式）。
                Box(
                    modifier = Modifier
                        .offset(y = px(spec.clockTop))
                        .size(width = screenDpW, height = px(spec.clockH)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "12:30",
                        color = Color.White.copy(alpha = 0.72f),
                        fontSize = spS(spec.clockFont),
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                    )
                }
                Box(
                    modifier = Modifier
                        .offset(y = px(spec.titleTop))
                        .size(width = screenDpW, height = px(spec.titleH)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "BandBox",
                        color = Color.White,
                        fontSize = spS(spec.titleFont),
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                    )
                }

                // 目标日示例卡片（遵循手环真实显隐状态，绝不展示用户真实目标日文案）。
                if (showToday) {
                    val todayBg = if (lowPerf) Color(0xFF162442) else Color(0x9E162442)
                    val todayBorder = if (lowPerf) Color(0xFF2A3C60) else Color(0x47A8CAFF)
                    val todayShape = RoundedCornerShape(px(spec.todayRadius))
                    Column(
                        modifier = Modifier
                            .offset(x = px(spec.todayLeft), y = px(spec.todayTop))
                            .size(width = px(spec.todayW), height = px(spec.todayH))
                            .clip(todayShape)
                            .background(todayBg)
                            .border(pxF(1f), todayBorder, todayShape)
                            .padding(horizontal = px(spec.todayPadH), vertical = px(spec.todayPadV)),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(px(spec.todayTopH)),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "5月12日 星期二",
                                color = Color.White.copy(alpha = 0.72f),
                                fontSize = spS(spec.todayDateFont),
                                lineHeight = spS(spec.todayTopH),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = "目标日 >",
                                color = Color.White.copy(alpha = 0.55f),
                                fontSize = spS(spec.todayGoFont),
                                lineHeight = spS(spec.todayTopH),
                                textAlign = TextAlign.End,
                                maxLines = 1,
                            )
                        }
                        Text(
                            text = "目标日示例",
                            color = Color.White,
                            fontSize = spS(spec.todayEventFont),
                            lineHeight = spS(spec.todayEventH),
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "还有 7 天",
                            color = Color(0xFF0D6EFF),
                            fontSize = spS(spec.todayDeltaFont),
                            lineHeight = spS(spec.todayDeltaH),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                val pillBg = if (lowPerf) Color(0xFF141C2E) else Color(0x8A14203A)
                val pillBorder = if (lowPerf) Color(0xFF263147) else Color(0x24FFFFFF)
                val pillShape = RoundedCornerShape(px(spec.pagerBtnRadius))
                val cardBg = if (lowPerf) Color(0xFF141C2E) else Color(0x9414203A)
                val cardBorder = if (lowPerf) Color(0xFF263147) else Color(0x29FFFFFF)
                val rowBorder = if (lowPerf) Color(0xFF263147) else Color(0x24FFFFFF)

                // 非圆屏顶部翻页条（.pagerTop / .pagerTopUp）；圆屏改用底部 .pagerC + .pgNumC。
                if (!spec.isCircle) {
                    val pagerY = if (showToday) spec.pagerTop else spec.pagerTopUp
                    Row(
                        modifier = Modifier
                            .offset(x = px(spec.pagerLeft), y = px(pagerY))
                            .size(width = px(spec.pagerW), height = px(spec.pagerH)),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(width = px(spec.pagerBtnW), height = px(spec.pagerBtnH))
                                .clip(pillShape)
                                .background(pillBg)
                                .border(pxF(1f), pillBorder, pillShape)
                                .clickable(enabled = safePage > 1) { onPageChange(safePage - 1) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "‹",
                                color = if (safePage > 1) Color(0xFF4E87FF) else Color.White.copy(alpha = 0.30f),
                                fontSize = spS(spec.pagerArrFont),
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                modifier = Modifier.offset(y = pxF(-1.5f)),
                            )
                        }
                        Box(
                            modifier = Modifier
                                .offset(y = px(spec.pagerNumOffsetY - 1))
                                .width(px(spec.pagerNumW)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "$safePage/$pageCount",
                                color = Color.White.copy(alpha = 0.72f),
                                fontSize = spS(spec.pagerNumFont),
                                textAlign = TextAlign.Center,
                                maxLines = 1,
                            )
                        }
                        Box(
                            modifier = Modifier
                                .size(width = px(spec.pagerBtnW), height = px(spec.pagerBtnH))
                                .clip(pillShape)
                                .background(pillBg)
                                .border(pxF(1f), pillBorder, pillShape)
                                .clickable(enabled = safePage < pageCount) { onPageChange(safePage + 1) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "›",
                                color = if (safePage < pageCount) Color(0xFF4E87FF) else Color.White.copy(alpha = 0.30f),
                                fontSize = spS(spec.pagerArrFont),
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                modifier = Modifier.offset(y = pxF(-1.5f)),
                            )
                        }
                    }
                }

                // 圆屏 3-4-3 网格（每页 10 项，一屏完整展示、无需纵向滚动）。
                if (isCircleGrid) {
                    val cellGap = 2
                    for (row in circleRows) {
                        Row(
                            modifier = Modifier
                                .offset(y = px(row.rowY))
                                .size(width = screenDpW, height = px(row.rowH)),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.Top,
                        ) {
                            for (cell in row.cells) {
                                val item = cell.item
                                val highlighted = item.id == highlightedToolId
                                val shape = RoundedCornerShape(px(spec.cellRadius))
                                val iconBmp = rememberPreviewAsset(item.iconAsset)
                                Column(
                                    modifier = Modifier
                                        .padding(horizontal = px(cellGap), vertical = px(1))
                                        .size(width = px(cell.w), height = px(cell.h))
                                        .clip(shape)
                                        .background(if (highlighted) Color(0xFF1B3A70) else cardBg)
                                        .border(
                                            width = if (highlighted) pxF(2f) else pxF(1f),
                                            color = if (highlighted) Color(0xFF4E87FF) else cardBorder,
                                            shape = shape,
                                        )
                                        .padding(top = px(cell.padTop)),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                ) {
                                    if (iconBmp != null) {
                                        Image(
                                            bitmap = iconBmp,
                                            contentDescription = null,
                                            modifier = Modifier.size(px(spec.cellIconSize)),
                                            contentScale = ContentScale.Fit,
                                        )
                                    } else {
                                        Spacer(Modifier.size(px(spec.cellIconSize)))
                                    }
                                    Spacer(Modifier.height(px(2)))
                                    Text(
                                        text = item.name,
                                        color = Color.White,
                                        fontSize = spS(spec.cellNameFont),
                                        lineHeight = spS(spec.cellNameH),
                                        fontWeight = FontWeight.SemiBold,
                                        textAlign = TextAlign.Center,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier
                                            .width(px(cell.nameW))
                                            .padding(horizontal = px(2)),
                                    )
                                }
                            }
                        }
                    }
                } else {
                    // 真实可视区域裁切 + 纵向可滚动工具列表（非圆屏 .appsPg / 圆屏单栏 .listApps）。
                    val listTop = if (showToday) spec.listTop else spec.listTopUp
                    val listH = if (showToday) spec.listH else spec.listHUp
                    val vpX = if (spec.isCircle && previewStyle == "list") spec.circleListLeft else 0
                    val vpW = if (spec.isCircle && previewStyle == "list") spec.rowW else spec.screenW
                    val listHorizPad = if (previewStyle == "list") {
                        if (spec.isCircle) 0 else spec.listPadH
                    } else {
                        spec.gridPadH
                    }

                    Box(
                        modifier = Modifier
                            .offset(x = px(vpX), y = px(listTop))
                            .size(width = px(vpW), height = px(listH))
                            .clip(RoundedCornerShape(0.dp)),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(listScroll)
                                .padding(horizontal = px(listHorizPad)),
                        ) {
                            if (previewStyle == "list") {
                                for (item in pageItems) {
                                    val highlighted = item.id == highlightedToolId
                                    val shape = RoundedCornerShape(px(spec.rowRadius))
                                    val iconBmp = rememberPreviewAsset(item.iconAsset)
                                    Row(
                                        modifier = Modifier
                                            .padding(bottom = px(spec.rowGap))
                                            .size(width = px(spec.rowW), height = px(spec.rowH))
                                            .clip(shape)
                                            .background(if (highlighted) Color(0xFF1B3A70) else cardBg)
                                            .border(
                                                width = if (highlighted) pxF(2f) else pxF(1f),
                                                color = if (highlighted) Color(0xFF4E87FF) else rowBorder,
                                                shape = shape,
                                            )
                                            .padding(horizontal = px(spec.rowPadH)),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        if (iconBmp != null) {
                                            Image(
                                                bitmap = iconBmp,
                                                contentDescription = null,
                                                modifier = Modifier.size(px(spec.rowIconSize)),
                                                contentScale = ContentScale.Fit,
                                            )
                                        } else {
                                            Spacer(Modifier.size(px(spec.rowIconSize)))
                                        }
                                        Spacer(Modifier.width(px(spec.rowIconGap)))
                                        Text(
                                            text = item.name,
                                            color = Color.White,
                                            fontSize = spS(spec.rowNameFont),
                                            lineHeight = spS(spec.rowNameFont + 6),
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                }
                                Spacer(Modifier.height(px(spec.listPadBottom)))
                            } else {
                                // 双栏网格（band9/band10 使用 .cell，pro336/rw432 使用 .cell2）。
                                val rows = pageItems.chunked(2)
                                for (pair in rows) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(px(spec.gridRowH)),
                                        horizontalArrangement = Arrangement.Start,
                                        verticalAlignment = Alignment.Top,
                                    ) {
                                        for (item in pair) {
                                            val highlighted = item.id == highlightedToolId
                                            val shape = RoundedCornerShape(px(spec.cellRadius))
                                            val iconBmp = rememberPreviewAsset(item.iconAsset)
                                            Column(
                                                modifier = Modifier
                                                    .padding(px(spec.cellMargin))
                                                    .size(width = px(spec.cellW), height = px(spec.cellH))
                                                    .clip(shape)
                                                    .background(if (highlighted) Color(0xFF1B3A70) else cardBg)
                                                    .border(
                                                        width = if (highlighted) pxF(2f) else pxF(1f),
                                                        color = if (highlighted) Color(0xFF4E87FF) else cardBorder,
                                                        shape = shape,
                                                    )
                                                    .padding(top = px(spec.cellPadTop)),
                                                horizontalAlignment = Alignment.CenterHorizontally,
                                            ) {
                                                if (iconBmp != null) {
                                                    Image(
                                                        bitmap = iconBmp,
                                                        contentDescription = null,
                                                        modifier = Modifier.size(px(spec.cellIconSize)),
                                                        contentScale = ContentScale.Fit,
                                                    )
                                                } else {
                                                    Spacer(Modifier.size(px(spec.cellIconSize)))
                                                }
                                                Spacer(Modifier.height(px(2)))
                                                Text(
                                                    text = item.name,
                                                    color = Color.White,
                                                    fontSize = spS(spec.cellNameFont),
                                                    lineHeight = spS(spec.cellNameH),
                                                    fontWeight = FontWeight.SemiBold,
                                                    textAlign = TextAlign.Center,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier
                                                        .width(px(spec.cellNameW))
                                                        .padding(horizontal = px(2)),
                                                )
                                            }
                                        }
                                    }
                                }
                                Spacer(Modifier.height(px(spec.gridPadBottom)))
                            }
                        }
                    }
                }

                // 圆屏底部翻页条（.pagerC 两键铺满 cardW，页码 .pgNumC 沉到键行下方）。
                if (spec.isCircle) {
                    val btnShape = RoundedCornerShape(px(spec.circlePagerH / 2))
                    Row(
                        modifier = Modifier
                            .offset(x = px(spec.circlePagerLeft), y = px(spec.circlePagerTop))
                            .size(width = px(spec.circlePagerW), height = px(spec.circlePagerH)),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(width = px(spec.circlePagerBtnW), height = px(spec.circlePagerH))
                                .clip(btnShape)
                                .background(pillBg)
                                .border(pxF(1f), pillBorder, btnShape)
                                .clickable(enabled = safePage > 1) { onPageChange(safePage - 1) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "‹",
                                color = if (safePage > 1) Color(0xFF4E87FF) else Color.White.copy(alpha = 0.30f),
                                fontSize = spS(spec.pagerArrFont),
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                modifier = Modifier.offset(y = pxF(-1.5f)),
                            )
                        }
                        Box(
                            modifier = Modifier
                                .size(width = px(spec.circlePagerBtnW), height = px(spec.circlePagerH))
                                .clip(btnShape)
                                .background(pillBg)
                                .border(pxF(1f), pillBorder, btnShape)
                                .clickable(enabled = safePage < pageCount) { onPageChange(safePage + 1) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "›",
                                color = if (safePage < pageCount) Color(0xFF4E87FF) else Color.White.copy(alpha = 0.30f),
                                fontSize = spS(spec.pagerArrFont),
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                modifier = Modifier.offset(y = pxF(-1.5f)),
                            )
                        }
                    }
                    Box(
                        modifier = Modifier
                            .offset(x = px(spec.circlePgNumLeft), y = px(spec.circlePgNumTop))
                            .size(width = px(spec.circlePgNumW), height = px(spec.circlePgNumH)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "$safePage/$pageCount",
                            color = Color.White.copy(alpha = 0.72f),
                            fontSize = spS(spec.circlePgNumFont),
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}
