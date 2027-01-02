package com.lkjhg.bandbox.ui.remote

import android.content.Context
import android.hardware.display.DisplayManager
import android.view.Display
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lkjhg.bandbox.feature.remote.RemoteCoordinateMapper
import com.lkjhg.bandbox.ui.components.BandBoxCard
import com.lkjhg.bandbox.ui.components.BandBoxIcon
import com.lkjhg.bandbox.ui.components.BandBoxIcons
import com.lkjhg.bandbox.ui.components.BandBoxSegmentedControl
import com.lkjhg.bandbox.ui.components.LocalBottomInset
import com.lkjhg.bandbox.ui.components.LocalTopInset
import com.lkjhg.bandbox.ui.components.SecondaryButton
import com.lkjhg.bandbox.ui.components.StatusChip
import com.lkjhg.bandbox.ui.theme.BandBoxTheme
import top.yukonga.miuix.kmp.basic.Text
import kotlin.math.hypot
import kotlin.math.roundToInt

private data class CalibAnchor(
    val id: String,
    val label: String,
    val nx: Double,
    val ny: Double,
)

private val CALIB_ANCHORS = listOf(
    CalibAnchor("tl", "左上角", 0.0, 0.0),
    CalibAnchor("tc", "上中点", 0.5, 0.0),
    CalibAnchor("tr", "右上角", 1.0, 0.0),
    CalibAnchor("ml", "左中点", 0.0, 0.5),
    CalibAnchor("cc", "中心", 0.5, 0.5),
    CalibAnchor("mr", "右中点", 1.0, 0.5),
    CalibAnchor("bl", "左下角", 0.0, 1.0),
    CalibAnchor("bc", "下中点", 0.5, 1.0),
    CalibAnchor("br", "右下角", 1.0, 1.0),
)

/**
 * 全屏标定与方向测试页（仅在伴侣自身屏幕内对照，不读取任何其他应用内容）。
 *
 * - 模式 0「9点标定」：中心、四角、四边中点预期像素 vs 实测点击像素与公式换算误差；
 * - 模式 1「精点预览」：先选九宫格一区放大到整块区域，再点选换算为全屏像素；
 * - 模式 2「方向测试」：验证 0° / 90° / 180° / 270° 板旋转与顶部方向标记的逆变换往返误差。
 */
@Composable
fun RemoteCalibrationScreen(onBack: () -> Unit) {
    val palette = BandBoxTheme.palette
    val context = LocalContext.current
    val topInset = LocalTopInset.current
    val bottomInset = LocalBottomInset.current

    var surfaceSize by remember { mutableStateOf(IntSize.Zero) }
    var tabIndex by remember { mutableIntStateOf(0) }
    var selectedAnchorIndex by remember { mutableIntStateOf(4) } // 默认中心
    var selectedZone by remember { mutableIntStateOf(-1) }
    var previewRotateDeg by remember { mutableIntStateOf(0) }

    var lastTapActual by remember { mutableStateOf<Offset?>(null) }
    var lastTapSummary by remember { mutableStateOf("点击屏幕上的目标点或任意位置，对比预期与实测像素") }
    var lastErrorPx by remember { mutableStateOf<Float?>(null) }
    var lastDirectionLabel by remember { mutableStateOf("未测试") }

    val displayRotation = remember { readDisplayRotation(context) }
    val w = surfaceSize.width.coerceAtLeast(1)
    val h = surfaceSize.height.coerceAtLeast(1)
    val anchor = CALIB_ANCHORS[selectedAnchorIndex]
    val expectedPx = remember(anchor, w, h) {
        RemoteCoordinateMapper.mapNormToTarget(anchor.nx, anchor.ny, w, h)
    }
    val subRect = remember(selectedZone, previewRotateDeg) {
        if (selectedZone in 0..8) {
            RemoteCoordinateMapper.zoneNormRect(selectedZone, previewRotateDeg)
        } else {
            null
        }
    }
    val topDirLabel = remember(previewRotateDeg) {
        when (RemoteCoordinateMapper.topDirection(previewRotateDeg)) {
            RemoteCoordinateMapper.TOP_DIRS.RIGHT -> "手机顶部朝右 (90°)"
            RemoteCoordinateMapper.TOP_DIRS.BOTTOM -> "手机顶部朝下 (180°)"
            RemoteCoordinateMapper.TOP_DIRS.LEFT -> "手机顶部朝左 (270°)"
            else -> "手机顶部朝上 (0°)"
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(if (palette.isDark) Color(0xFF0A0C10) else Color(0xFFF3F5F9))
            .onSizeChanged { surfaceSize = it }
            .pointerInput(tabIndex, selectedAnchorIndex, selectedZone, previewRotateDeg, surfaceSize) {
                detectTapGestures { offset ->
                    val sw = surfaceSize.width
                    val sh = surfaceSize.height
                    if (sw < 2 || sh < 2) return@detectTapGestures
                    lastTapActual = offset
                    val ax = offset.x.roundToInt()
                    val ay = offset.y.roundToInt()

                    when (tabIndex) {
                        0 -> {
                            val exp = RemoteCoordinateMapper.mapNormToTarget(anchor.nx, anchor.ny, sw, sh)
                            if (exp != null) {
                                val dx = ax - exp.x
                                val dy = ay - exp.y
                                val dist = hypot(dx.toFloat(), dy.toFloat())
                                lastErrorPx = dist
                                lastTapSummary =
                                    "${anchor.label} · 预期 (${exp.x}, ${exp.y}) / 实测 ($ax, $ay) · 误差 Δ($dx, $dy) = ${dist.roundToInt()}px"
                            }
                        }
                        1 -> {
                            val fullBoard = RemoteCoordinateMapper.BoardRect(
                                left = 0,
                                top = 0,
                                width = sw,
                                height = sh,
                                screenW = sw,
                                screenH = sh,
                                boardRotateDeg = previewRotateDeg,
                                topDir = RemoteCoordinateMapper.topDirection(previewRotateDeg),
                            )
                            if (selectedZone < 0) {
                                val z = RemoteCoordinateMapper.zoneAtPoint(
                                    offset.x.toDouble(),
                                    offset.y.toDouble(),
                                    fullBoard,
                                )
                                if (z in 0..8) {
                                    selectedZone = z
                                    lastErrorPx = null
                                    lastTapSummary = "已选中第 ${z + 1} 区并放大至全屏；请再次点击以换算全屏坐标"
                                }
                            } else {
                                val mapped = RemoteCoordinateMapper.mapLocalToTarget(
                                    touchX = offset.x.toDouble(),
                                    touchY = offset.y.toDouble(),
                                    board = fullBoard,
                                    targetW = sw,
                                    targetH = sh,
                                    subRect = subRect,
                                )
                                lastErrorPx = null
                                lastTapSummary = if (mapped != null) {
                                    "分区 #${selectedZone + 1} 内点击 ($ax, $ay) → 全屏目标像素 (${mapped.x}, ${mapped.y})"
                                } else {
                                    "点位越界，已按规则忽略（未吸附边缘）"
                                }
                            }
                        }
                        else -> {
                            val board = RemoteCoordinateMapper.BoardRect(
                                left = 0,
                                top = 0,
                                width = sw,
                                height = sh,
                                screenW = sw,
                                screenH = sh,
                                boardRotateDeg = previewRotateDeg,
                                topDir = RemoteCoordinateMapper.topDirection(previewRotateDeg),
                            )
                            val norm = RemoteCoordinateMapper.mapLocalToNorm(
                                touchX = offset.x.toDouble(),
                                touchY = offset.y.toDouble(),
                                board = board,
                            )
                            val back = norm?.let {
                                RemoteCoordinateMapper.mapTargetToLocal(
                                    phoneX = it.x * (sw - 1),
                                    phoneY = it.y * (sh - 1),
                                    board = board,
                                    targetW = sw,
                                    targetH = sh,
                                )
                            }
                            if (norm != null && back != null) {
                                val roundTripErr = hypot(
                                    (back.x - offset.x).toFloat(),
                                    (back.y - offset.y).toFloat(),
                                )
                                lastErrorPx = roundTripErr
                                val zoneDir = when {
                                    norm.y < 0.33 -> "上侧"
                                    norm.y > 0.67 -> "下侧"
                                    norm.x < 0.33 -> "左侧"
                                    norm.x > 0.67 -> "右侧"
                                    else -> "中心"
                                }
                                lastDirectionLabel = "逆变换指向手机$zoneDir"
                                val tx = (norm.x * (sw - 1)).roundToInt()
                                val ty = (norm.y * (sh - 1)).roundToInt()
                                lastTapSummary =
                                    "$lastDirectionLabel · 手机像素 ($tx, $ty) · 往返误差 ${String.format("%.2f", roundTripErr)}px"
                            }
                        }
                    }
                }
            },
    ) {
        // 全屏标定网格与靶点画布
        Canvas(modifier = Modifier.fillMaxSize()) {
            val cw = size.width
            val ch = size.height
            val gridColor = palette.divider.copy(alpha = if (palette.isDark) 0.55f else 0.7f)
            // 九宫格线
            for (i in 1..2) {
                val gx = cw * i / 3f
                val gy = ch * i / 3f
                drawLine(gridColor, Offset(gx, 0f), Offset(gx, ch), strokeWidth = 2f)
                drawLine(gridColor, Offset(0f, gy), Offset(cw, gy), strokeWidth = 2f)
            }
            // 四边高亮框
            drawRect(
                color = palette.brandPrimary.copy(alpha = 0.25f),
                topLeft = Offset(1f, 1f),
                size = Size((cw - 2f).coerceAtLeast(1f), (ch - 2f).coerceAtLeast(1f)),
                style = Stroke(width = 3f),
            )
            // 方向指示边
            val dirColor = palette.statusWarning
            when (RemoteCoordinateMapper.topDirection(previewRotateDeg)) {
                RemoteCoordinateMapper.TOP_DIRS.RIGHT -> drawLine(
                    dirColor,
                    Offset(cw - 6f, ch * 0.3f),
                    Offset(cw - 6f, ch * 0.7f),
                    strokeWidth = 10f,
                    cap = StrokeCap.Round,
                )
                RemoteCoordinateMapper.TOP_DIRS.BOTTOM -> drawLine(
                    dirColor,
                    Offset(cw * 0.3f, ch - 6f),
                    Offset(cw * 0.7f, ch - 6f),
                    strokeWidth = 10f,
                    cap = StrokeCap.Round,
                )
                RemoteCoordinateMapper.TOP_DIRS.LEFT -> drawLine(
                    dirColor,
                    Offset(6f, ch * 0.3f),
                    Offset(6f, ch * 0.7f),
                    strokeWidth = 10f,
                    cap = StrokeCap.Round,
                )
                else -> drawLine(
                    dirColor,
                    Offset(cw * 0.3f, 6f),
                    Offset(cw * 0.7f, 6f),
                    strokeWidth = 10f,
                    cap = StrokeCap.Round,
                )
            }

            if (tabIndex == 0) {
                CALIB_ANCHORS.forEachIndexed { idx, a ->
                    val px = (a.nx * (cw - 1f)).toFloat()
                    val py = (a.ny * (ch - 1f)).toFloat()
                    val isSelected = idx == selectedAnchorIndex
                    val r = if (isSelected) 24f else 14f
                    drawCircle(
                        color = if (isSelected) palette.brandPrimary else palette.textSecondary.copy(alpha = 0.45f),
                        radius = r,
                        center = Offset(px, py),
                        style = Stroke(width = if (isSelected) 5f else 3f),
                    )
                    drawCircle(
                        color = if (isSelected) palette.brandPrimary else palette.textSecondary.copy(alpha = 0.6f),
                        radius = if (isSelected) 6f else 4f,
                        center = Offset(px, py),
                    )
                }
            } else if (tabIndex == 1 && selectedZone in 0..8) {
                val col = selectedZone % 3
                val row = selectedZone / 3
                drawRect(
                    color = palette.brandPrimary.copy(alpha = 0.14f),
                    topLeft = Offset(cw * col / 3f, ch * row / 3f),
                    size = Size(cw / 3f, ch / 3f),
                )
            }

            // 实测落点十字准星
            lastTapActual?.let { pt ->
                drawCircle(
                    color = palette.statusConnected,
                    radius = 18f,
                    center = pt,
                    style = Stroke(width = 4f),
                )
                drawLine(
                    palette.statusConnected,
                    Offset(pt.x - 28f, pt.y),
                    Offset(pt.x + 28f, pt.y),
                    strokeWidth = 2.5f,
                )
                drawLine(
                    palette.statusConnected,
                    Offset(pt.x, pt.y - 28f),
                    Offset(pt.x, pt.y + 28f),
                    strokeWidth = 2.5f,
                )
            }
        }

        // 顶部精简信息卡
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .padding(top = topInset + 10.dp, start = 14.dp, end = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            BandBoxCard(contentPadding = PaddingValues(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(palette.surfaceSubtle)
                            .clickable(onClick = onBack),
                        contentAlignment = Alignment.Center,
                    ) {
                        BandBoxIcon(
                            icon = BandBoxIcons.Back,
                            contentDescription = "返回",
                            modifier = Modifier.size(18.dp),
                            tint = palette.textPrimary,
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "全屏标定与方向测试",
                            style = BandBoxTheme.typography.cardTitle,
                            color = palette.textPrimary,
                        )
                        Text(
                            text = "画布 ${surfaceSize.width}×${surfaceSize.height}px · 旋转 ${displayRotation * 90}° · 仅伴侣页内对照",
                            style = BandBoxTheme.typography.caption.copy(fontSize = 11.sp),
                            color = palette.textSecondary,
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                BandBoxSegmentedControl(
                    labels = listOf("9点标定", "精点预览", "方向测试"),
                    selectedIndex = tabIndex,
                    onSelect = {
                        tabIndex = it
                        if (it != 1) selectedZone = -1
                    },
                    height = 36.dp,
                )
            }
        }

        // 底部结果与控制卡
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(bottom = bottomInset + 14.dp, start = 14.dp, end = 14.dp),
        ) {
            BandBoxCard(contentPadding = PaddingValues(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    StatusChip(
                        text = if (tabIndex == 0) anchor.label else if (tabIndex == 1) {
                            if (selectedZone < 0) "待选区" else "已放大 #${selectedZone + 1}"
                        } else topDirLabel,
                        color = palette.brandPrimary,
                        container = palette.brandContainer,
                    )
                    if (lastErrorPx != null) {
                        StatusChip(
                            text = "误差 ${String.format("%.1f", lastErrorPx)}px",
                            color = if (lastErrorPx!! <= 1.0f) palette.statusConnected else palette.statusWarning,
                            container = if (lastErrorPx!! <= 1.0f) {
                                palette.statusConnectedContainer
                            } else {
                                palette.statusWarningContainer
                            },
                        )
                    }
                    if (tabIndex == 0 && expectedPx != null) {
                        StatusChip(
                            text = "(${expectedPx.x}, ${expectedPx.y})",
                            color = palette.textSecondary,
                            container = palette.surfaceSubtle,
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    text = lastTapSummary,
                    style = BandBoxTheme.typography.bodySecondary.copy(fontSize = 12.5.sp),
                    color = palette.textPrimary,
                )
                Spacer(Modifier.height(8.dp))

                when (tabIndex) {
                    0 -> {
                        // 切换靶点（中心 / 四角 / 四边中点）
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            SecondaryButton(
                                text = "上一靶点",
                                onClick = {
                                    selectedAnchorIndex =
                                        (selectedAnchorIndex - 1 + CALIB_ANCHORS.size) % CALIB_ANCHORS.size
                                },
                                modifier = Modifier.weight(1f),
                                fillMaxWidth = false,
                                compact = true,
                            )
                            SecondaryButton(
                                text = "下一靶点",
                                onClick = {
                                    selectedAnchorIndex = (selectedAnchorIndex + 1) % CALIB_ANCHORS.size
                                },
                                modifier = Modifier.weight(1f),
                                fillMaxWidth = false,
                                compact = true,
                            )
                        }
                    }
                    1 -> {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            SecondaryButton(
                                text = "返回全屏",
                                onClick = {
                                    selectedZone = -1
                                    lastTapSummary = "已返回全屏九宫格；点击任一区放大"
                                },
                                enabled = selectedZone >= 0,
                                modifier = Modifier.weight(1f),
                                fillMaxWidth = false,
                                compact = true,
                            )
                            SecondaryButton(
                                text = "清除落点",
                                onClick = {
                                    lastTapActual = null
                                    lastErrorPx = null
                                    lastTapSummary = "已清除落点标记"
                                },
                                modifier = Modifier.weight(1f),
                                fillMaxWidth = false,
                                compact = true,
                            )
                        }
                    }
                    else -> {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            listOf(0, 90, 180, 270).forEach { deg ->
                                val active = previewRotateDeg == deg
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(if (active) palette.brandPrimary else palette.surfaceSubtle)
                                        .clickable {
                                            previewRotateDeg = deg
                                            lastTapSummary = "已切换板旋转预览为 ${deg}°（$topDirLabel）"
                                        }
                                        .padding(vertical = 8.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = "${deg}°",
                                        style = BandBoxTheme.typography.caption.copy(fontWeight = FontWeight.SemiBold),
                                        color = if (active) Color.White else palette.textPrimary,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun readDisplayRotation(context: Context): Int = try {
    val dm = context.getSystemService(DisplayManager::class.java)
    dm?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: RemoteCoordinateMapper.ROTATION_0
} catch (_: Exception) {
    RemoteCoordinateMapper.ROTATION_0
}
