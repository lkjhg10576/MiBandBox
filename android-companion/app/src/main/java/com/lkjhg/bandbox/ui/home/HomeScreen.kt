package com.lkjhg.bandbox.ui.home

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lkjhg.bandbox.BuildConfig
import com.lkjhg.bandbox.core.di.AppContainer
import com.lkjhg.bandbox.core.transport.ConnectionState
import com.lkjhg.bandbox.core.transport.WearCompanionClient
import com.lkjhg.bandbox.ui.Routes
import com.lkjhg.bandbox.ui.components.BandBoxCard
import com.lkjhg.bandbox.ui.components.BandBoxDivider
import com.lkjhg.bandbox.ui.components.BandBoxIcon
import com.lkjhg.bandbox.ui.components.BandBoxIcons
import com.lkjhg.bandbox.ui.components.BandBoxTopBar
import com.lkjhg.bandbox.ui.components.ConnectionStatusUi
import com.lkjhg.bandbox.ui.components.IconTile
import com.lkjhg.bandbox.ui.components.LocalBottomInset
import com.lkjhg.bandbox.ui.components.LocalTopInset
import com.lkjhg.bandbox.ui.components.PrimaryButton
import com.lkjhg.bandbox.ui.components.SecondaryButton
import com.lkjhg.bandbox.ui.components.StatusChip
import com.lkjhg.bandbox.ui.components.optionalLayerBackdrop
import com.lkjhg.bandbox.ui.components.rememberDeviceArtImage
import com.lkjhg.bandbox.ui.components.rememberKeepAliveHandler
import com.lkjhg.bandbox.ui.components.rememberSafeLayerBackdrop
import com.lkjhg.bandbox.ui.theme.BandBoxTheme
import com.lkjhg.bandbox.ui.theme.FeatureColors
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.symbol.VariableSymbol

/** Hero 设备主名：21sp Bold，紧凑有力。 */
private val HeroDeviceStyle = TextStyle(
    fontSize = 21.sp,
    lineHeight = 27.sp,
    fontWeight = FontWeight.Bold,
    letterSpacing = (-0.2).sp,
)

/** 快捷推送名称：12.5sp Medium。 */
private val QuickLabelStyle = TextStyle(
    fontSize = 12.5.sp,
    lineHeight = 17.sp,
    fontWeight = FontWeight.Medium,
)

/**
 * 首页总览：HyperOS 渐进模糊大标题 + 氛围光晕 Hero 设备卡 + 严格等高对齐 2×2 功能宫格 + 快捷推送卡。
 */
@Composable
fun HomeScreen(
    onNavigate: (String) -> Unit,
    onSelectTab: (String) -> Unit = onNavigate,
) {
    val palette = BandBoxTheme.palette
    val features = BandBoxTheme.features
    val motion = BandBoxTheme.motion
    val density = LocalDensity.current
    val topInset = LocalTopInset.current
    val bottomInset = LocalBottomInset.current

    val connection by AppContainer.client.connection.collectAsStateWithLifecycle()
    val device by AppContainer.client.device.collectAsStateWithLifecycle()
    val failureReason by AppContainer.client.failureReason.collectAsStateWithLifecycle()
    val reconnectAttempt by AppContainer.client.reconnectAttempt.collectAsStateWithLifecycle()
    val reconnectExhausted by AppContainer.client.reconnectExhausted.collectAsStateWithLifecycle()
    val keepAlive by AppContainer.keepAlive.running.collectAsStateWithLifecycle()
    val transportMode by AppContainer.settings.transportMode.collectAsStateWithLifecycle()
    val toggleKeepAlive = rememberKeepAliveHandler()

    val effectiveMode = if (transportMode.equals(WearCompanionClient.MODE_AUTO, ignoreCase = true)) {
        BuildConfig.BANDBOX_TRANSPORT
    } else {
        transportMode
    }
    val realChannel = effectiveMode.equals(WearCompanionClient.MODE_XIAOMI, ignoreCase = true)

    val helpEnter: EnterTransition =
        if (motion.enabled) {
            fadeIn(tween(motion.fadeEnter, easing = motion.easing)) +
                expandVertically(tween(motion.expand, easing = motion.easing))
        } else {
            EnterTransition.None
        }
    val helpExit: ExitTransition =
        if (motion.enabled) {
            fadeOut(tween(motion.fadeExit, easing = motion.easing)) +
                shrinkVertically(tween(motion.expand, easing = motion.easing))
        } else {
            ExitTransition.None
        }

    val deviceName = ConnectionStatusUi.displayName(device, connection, reconnectAttempt, reconnectExhausted)
    val deviceArt = rememberDeviceArtImage(device?.name)

    val scrollState = rememberScrollState()
    val scrollBehavior = MiuixScrollBehavior()
    val pageBackdrop = rememberSafeLayerBackdrop(backgroundColor = palette.background)
    val isScrolled by remember(scrollState) { derivedStateOf { scrollState.value > 2 } }
    val minHeaderHeight = topInset + 104.dp
    var measuredHeaderHeight by remember(topInset) { mutableStateOf(minHeaderHeight) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.background)
            .nestedScroll(scrollBehavior.nestedScrollConnection),
    ) {
        // 1) 全屏滚动内容（挂载到 pageBackdrop 供顶栏渐进模糊实时采样）。
        Column(
            modifier = Modifier
                .fillMaxSize()
                .optionalLayerBackdrop(pageBackdrop)
                .verticalScroll(scrollState)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Spacer(Modifier.height(measuredHeaderHeight + 2.dp))

            // 2) Hero 设备卡（带柔和氛围光晕 + 呼吸状态圆点 + 保活开关行）。
            HeroCard(
                deviceName = deviceName,
                deviceArt = deviceArt,
                versionName = device?.versionName,
                connection = connection,
                reconnectAttempt = reconnectAttempt,
                exhausted = reconnectExhausted,
                keepAlive = keepAlive,
                onKeepAliveChange = toggleKeepAlive,
            )

            // 2.5) 真机通道未连通时给出可操作引导（mock 通道不显示）。
            if (realChannel) {
                AnimatedVisibility(
                    visible = connection != ConnectionState.CONNECTED,
                    enter = helpEnter,
                    exit = helpExit,
                ) {
                    ConnectionHelpCard(
                        connection = connection,
                        failureReason = failureReason,
                        reconnectAttempt = reconnectAttempt,
                        exhausted = reconnectExhausted,
                        onOpenSettings = { onSelectTab(Routes.SETTINGS) },
                        onRetry = { AppContainer.client.restart() },
                    )
                }
            }

            // 2.8) 手环主页布局入口卡（位于设备卡下方）。
            HomeLayoutEntryCard(onClick = { onNavigate(Routes.HOME_LAYOUT) })

            // 3) 2×2 功能宫格：IntrinsicSize.Max + fillMaxHeight 确保任意屏宽/字体下严格等高四边对齐。
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Max),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                FeatureCard(
                    title = "剪贴板传入",
                    subtitle = "一键推送至手环",
                    icon = BandBoxIcons.PasteEditPoint,
                    colors = features.clipboard,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                    onClick = { onNavigate(Routes.CLIPBOARD) },
                )
                FeatureCard(
                    title = "手机遥控",
                    subtitle = "触控 · 五键 · 快捷控制",
                    icon = BandBoxIcons.Remote,
                    colors = features.remote,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                    onClick = { onNavigate(Routes.REMOTE) },
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Max),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                FeatureCard(
                    title = "全量备份",
                    subtitle = "数据备份与恢复",
                    icon = BandBoxIcons.Backup,
                    colors = features.backup,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                    onClick = { onNavigate(Routes.BACKUP) },
                )
                FeatureCard(
                    title = "插件同步",
                    subtitle = "歌词·口令·码·便签",
                    icon = BandBoxIcons.Transfer,
                    colors = features.qrcode,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                    onClick = { onNavigate(Routes.TRANSFER) },
                )
            }

            // 4) 快捷推送卡。
            QuickPushCard(
                onOpenTransfer = { onNavigate(Routes.TRANSFER) },
                onOpen = onNavigate,
            )

            Spacer(Modifier.height(bottomInset + 12.dp))
        }

        // 2) 悬浮渐进模糊大标题顶栏。
        BandBoxTopBar(
            title = "BandBox",
            largeTitle = true,
            backdrop = pageBackdrop,
            scrollBehavior = scrollBehavior,
            isContentScrolled = isScrolled,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .onSizeChanged { size ->
                    val h = with(density) { size.height.toDp() }
                    if (h > measuredHeaderHeight) measuredHeaderHeight = h
                },
        )
    }
}

/** 拆分设备名与尾缀括号标识（如「小米手环 10 （模拟）」→「小米手环 10」+「模拟」），消除全角括号宽隙。 */
private fun splitDeviceName(raw: String): Pair<String, String?> {
    val trimmed = raw.trim()
    val match = Regex("^(.*?)\\s*[（(]([^）)]+)[）)]\\s*$").find(trimmed) ?: return trimmed to null
    val main = match.groupValues[1].trim()
    val tag = match.groupValues[2].trim()
    return if (main.isNotEmpty() && tag.isNotEmpty()) main to tag else trimmed to null
}

@Composable
private fun HeroCard(
    deviceName: String,
    deviceArt: ImageBitmap?,
    versionName: String?,
    connection: ConnectionState,
    reconnectAttempt: Int,
    exhausted: Boolean,
    keepAlive: Boolean,
    onKeepAliveChange: (Boolean) -> Unit,
) {
    val palette = BandBoxTheme.palette
    val features = BandBoxTheme.features
    val isConnected = connection == ConnectionState.CONNECTED
    val isConnecting = ConnectionStatusUi.isConnecting(connection, reconnectAttempt, exhausted)

    val (mainName, nameBadge) = remember(deviceName) { splitDeviceName(deviceName) }

    // 柔和设备展台光晕色：跟随连接态变化，增加景深与精致度。
    val glowColor = when {
        exhausted -> palette.statusWarning.copy(alpha = if (palette.isDark) 0.22f else 0.14f)
        isConnected -> palette.brandPrimary.copy(alpha = if (palette.isDark) 0.24f else 0.13f)
        isConnecting -> palette.statusWarning.copy(alpha = if (palette.isDark) 0.20f else 0.12f)
        else -> palette.textSecondary.copy(alpha = if (palette.isDark) 0.10f else 0.08f)
    }
    val glowEdge = Color.Transparent

    BandBoxCard(
        cornerRadius = 24.dp,
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // 设备图展台：柔和径向氛围光晕 + 设备外观图 / 升级版矢量插画。
            Box(
                modifier = Modifier
                    .size(width = 96.dp, height = 132.dp)
                    .background(
                        brush = Brush.radialGradient(
                            colors = listOf(glowColor, glowEdge),
                            radius = 190f,
                        ),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                if (deviceArt != null) {
                    Image(
                        bitmap = deviceArt,
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.size(width = 88.dp, height = 128.dp),
                    )
                } else {
                    BandIllustration(modifier = Modifier.size(width = 80.dp, height = 124.dp))
                }
            }
            Spacer(Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = mainName,
                    style = HeroDeviceStyle,
                    color = palette.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (nameBadge != null) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "${nameBadge}通道",
                        style = BandBoxTheme.typography.caption,
                        color = palette.textSecondary,
                    )
                }
                Spacer(Modifier.height(10.dp))
                val (chipText, chipColor, chipContainer) = when {
                    exhausted ->
                        Triple("连接失败", palette.statusWarning, palette.statusWarningContainer)
                    isConnected && versionName != null ->
                        Triple("已连接 · v$versionName", palette.statusConnected, palette.statusConnectedContainer)
                    isConnecting -> {
                        val text = if (reconnectAttempt > 0) {
                            "重连中（第 $reconnectAttempt 次）"
                        } else {
                            "正在连接…"
                        }
                        Triple(text, palette.statusWarning, palette.statusWarningContainer)
                    }
                    else -> Triple("未连接", palette.textSecondary, palette.surfaceSubtle)
                }
                StatusChip(
                    text = chipText,
                    color = chipColor,
                    container = chipContainer,
                    showDot = true,
                    borderColor = chipColor.copy(alpha = if (palette.isDark) 0.25f else 0.14f),
                )
            }
        }

        Spacer(Modifier.height(14.dp))
        BandBoxDivider()
        Spacer(Modifier.height(12.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconTile(
                icon = BandBoxIcons.Shield,
                contentDescription = null,
                container = if (keepAlive) features.lyrics.container else palette.surfaceSubtle,
                tint = if (keepAlive) palette.brandPrimary else palette.textSecondary,
                size = 34.dp,
                iconSize = 18.dp,
                cornerRadius = 10.dp,
            )
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "后台保活服务",
                    style = BandBoxTheme.typography.cardTitle.copy(fontSize = 15.sp),
                    color = palette.textPrimary,
                )
                Text(
                    text = if (keepAlive) "后台常驻运行中" else "已关闭 · 建议开启以稳定接收推送",
                    style = BandBoxTheme.typography.caption.copy(fontWeight = FontWeight.Normal),
                    color = palette.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            Switch(checked = keepAlive, onCheckedChange = onKeepAliveChange)
        }
    }
}

@Composable
private fun HomeLayoutEntryCard(onClick: () -> Unit) {
    val palette = BandBoxTheme.palette
    val features = BandBoxTheme.features
    BandBoxCard(
        cornerRadius = 20.dp,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        onClick = onClick,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconTile(
                icon = BandBoxIcons.Sort,
                contentDescription = null,
                container = features.lyrics.container,
                tint = palette.brandPrimary,
                size = 40.dp,
                iconSize = 20.dp,
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "手环主页布局",
                    style = BandBoxTheme.typography.cardTitle,
                    color = palette.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "拖动排序 · 实时预览 · 同步至手环",
                    style = BandBoxTheme.typography.caption.copy(fontWeight = FontWeight.Normal),
                    color = palette.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BandBoxIcon(
                icon = BandBoxIcons.Next,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = palette.textSecondary.copy(alpha = 0.5f),
                weight = 360f,
            )
        }
    }
}

/**
 * 次级功能卡：严格等高对齐（配合 Row IntrinsicSize.Max）、统一 20dp 超椭圆 + 右上微箭头引导。
 */
@Composable
private fun FeatureCard(
    title: String,
    subtitle: String,
    icon: VariableSymbol,
    colors: FeatureColors,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val palette = BandBoxTheme.palette
    BandBoxCard(
        modifier = modifier,
        cornerRadius = 20.dp,
        contentPadding = PaddingValues(14.dp),
        onClick = onClick,
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                IconTile(
                    icon = icon,
                    contentDescription = null,
                    container = colors.container,
                    tint = colors.primary,
                    size = 42.dp,
                    iconSize = 22.dp,
                )
                BandBoxIcon(
                    icon = BandBoxIcons.Next,
                    contentDescription = null,
                    modifier = Modifier
                        .padding(top = 4.dp)
                        .size(16.dp),
                    tint = palette.textSecondary.copy(alpha = 0.45f),
                    weight = 360f,
                )
            }
            Spacer(Modifier.height(12.dp))
            Column {
                Text(
                    text = title,
                    style = BandBoxTheme.typography.cardTitle,
                    color = palette.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = BandBoxTheme.typography.caption.copy(fontWeight = FontWeight.Normal),
                    color = palette.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun QuickPushCard(
    onOpenTransfer: () -> Unit,
    onOpen: (String) -> Unit,
) {
    val palette = BandBoxTheme.palette
    val features = BandBoxTheme.features
    BandBoxCard(
        cornerRadius = 22.dp,
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .clickable { onOpenTransfer() }
                .padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "快捷推送",
                style = BandBoxTheme.typography.cardTitle,
                color = palette.textPrimary,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = "全部",
                style = BandBoxTheme.typography.caption,
                color = palette.textSecondary,
            )
            Spacer(Modifier.width(2.dp))
            BandBoxIcon(
                icon = BandBoxIcons.Next,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = palette.textSecondary.copy(alpha = 0.7f),
                weight = 350f,
            )
        }
        Spacer(Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            QuickPushItem(BandBoxIcons.Lyrics, "歌词本", features.lyrics) { onOpen(Routes.LYRICS) }
            QuickPushItem(BandBoxIcons.Totp, "动态口令", features.totp) { onOpen(Routes.OTP) }
            QuickPushItem(BandBoxIcons.QrCode, "二维码", features.qrcode) { onOpen(Routes.QR) }
            QuickPushItem(BandBoxIcons.Note, "闪传便签", features.note) { onOpen(Routes.NOTE) }
        }
    }
}

@Composable
private fun RowScope.QuickPushItem(
    icon: VariableSymbol,
    label: String,
    colors: FeatureColors,
    onClick: () -> Unit,
) {
    val palette = BandBoxTheme.palette
    Column(
        modifier = Modifier
            .weight(1f)
            .clip(RoundedCornerShape(14.dp))
            .clickable { onClick() }
            .padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        IconTile(
            icon = icon,
            contentDescription = null,
            container = colors.container,
            tint = colors.primary,
            size = 46.dp,
            iconSize = 24.dp,
        )
        Spacer(Modifier.height(7.dp))
        Text(
            text = label,
            style = QuickLabelStyle,
            color = palette.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * 升级版手环矢量插画：带金属渐变中框、立体表带、柔和屏幕高光与表盘彩弧。
 * 全部几何用 `s`（dp→px）归一，未匹配实拍机型图时回退展示。
 */
@Composable
private fun BandIllustration(modifier: Modifier = Modifier) {
    val textMeasurer = rememberTextMeasurer()
    val timeStyle = TextStyle(
        fontSize = 22.sp,
        lineHeight = 24.sp,
        fontWeight = FontWeight.Bold,
        color = Color.White,
        fontFeatureSettings = "tnum",
    )
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val s = minOf(w / 96f, h / 150f)
        val cx = 48f * s

        // 表带（带上下暗调立体渐变）。
        drawRoundRect(
            brush = Brush.verticalGradient(
                colors = listOf(Color(0xFF151921), Color(0xFF282E3A), Color(0xFF151921)),
                startY = 0f,
                endY = 150f * s,
            ),
            topLeft = Offset(23.5f * s, 0f),
            size = Size(49f * s, 150f * s),
            cornerRadius = CornerRadius(24.5f * s, 24.5f * s),
        )

        // 机身外廓。
        drawRoundRect(
            color = Color(0xFF0E1015),
            topLeft = Offset(22.5f * s, 19f * s),
            size = Size(51f * s, 112f * s),
            cornerRadius = CornerRadius(25.5f * s, 25.5f * s),
        )

        // 金属拉丝渐变边框。
        drawRoundRect(
            brush = Brush.linearGradient(
                colors = listOf(Color(0xFF8B8D98), Color(0xFF3E404A), Color(0xFF6B6D78)),
                start = Offset(25f * s, 21f * s),
                end = Offset(71f * s, 128f * s),
            ),
            topLeft = Offset(25f * s, 21.5f * s),
            size = Size(46f * s, 107f * s),
            cornerRadius = CornerRadius(23f * s, 23f * s),
        )

        // AMOLED 屏幕底面。
        drawRoundRect(
            brush = Brush.verticalGradient(
                colors = listOf(Color(0xFF0E1118), Color(0xFF030406)),
                startY = 24f * s,
                endY = 126f * s,
            ),
            topLeft = Offset(27.5f * s, 24f * s),
            size = Size(41f * s, 102f * s),
            cornerRadius = CornerRadius(17f * s, 17f * s),
        )

        // 顶部彩弧。
        drawArc(
            brush = Brush.sweepGradient(
                colors = listOf(
                    Color(0xFF2B7BFF),
                    Color(0xFF00C782),
                    Color(0xFFFF7A1A),
                    Color(0xFF2B7BFF),
                ),
                center = Offset(cx, 40f * s),
            ),
            startAngle = 180f,
            sweepAngle = 180f,
            useCenter = false,
            topLeft = Offset(37f * s, 29f * s),
            size = Size(22f * s, 22f * s),
            style = Stroke(width = 2.6f * s),
        )

        // 底部绿弧。
        drawArc(
            color = Color(0xFF00C782),
            startAngle = 0f,
            sweepAngle = 180f,
            useCenter = false,
            topLeft = Offset(37f * s, 94f * s),
            size = Size(22f * s, 22f * s),
            style = Stroke(width = 2.6f * s),
        )

        // 10:08 堆叠表盘时间。
        val ten = textMeasurer.measure("10", timeStyle)
        val eight = textMeasurer.measure("08", timeStyle)
        drawText(textLayoutResult = ten, topLeft = Offset((w - ten.size.width) / 2f, 46f * s))
        drawText(textLayoutResult = eight, topLeft = Offset((w - eight.size.width) / 2f, 72f * s))

        // 玻璃面板微弱斜向反光。
        drawRoundRect(
            brush = Brush.linearGradient(
                colors = listOf(Color.White.copy(alpha = 0.14f), Color.Transparent),
                start = Offset(28f * s, 24f * s),
                end = Offset(58f * s, 72f * s),
            ),
            topLeft = Offset(28.5f * s, 25f * s),
            size = Size(39f * s, 52f * s),
            cornerRadius = CornerRadius(15f * s, 15f * s),
        )
    }
}

/**
 * 真机通道引导卡：只在正式通道未连上时出现，明确告诉用户下一步做什么。
 */
@Composable
private fun ConnectionHelpCard(
    connection: ConnectionState,
    failureReason: String?,
    reconnectAttempt: Int,
    exhausted: Boolean,
    onOpenSettings: () -> Unit,
    onRetry: () -> Unit,
) {
    val palette = BandBoxTheme.palette
    val context = LocalContext.current
    val title: String
    val body: String
    val action: String
    val actionIsSettings: Boolean
    when {
        connection == ConnectionState.APP_NOT_INSTALLED -> {
            title = "需要小米运动健康"
            body = "安装并登录小米运动健康后，伴侣 App 才能与手环通信。"
            action = "安装 / 打开"
            actionIsSettings = false
        }
        connection == ConnectionState.SDK_UNAVAILABLE -> {
            title = "当前包未内置小米穿戴 SDK"
            body = "这是模拟 / 开源构建，无法连接真实手环；正式包请使用 AAR 构建。"
            action = "查看设置"
            actionIsSettings = true
        }
        ConnectionStatusUi.isConnecting(connection, reconnectAttempt, exhausted) -> {
            title = "正在重新连接手环"
            body = if (reconnectAttempt > 0) {
                "正在进行第 $reconnectAttempt 次连接尝试，请保持手机与手环靠近。"
            } else {
                "正在连接手环，请稍候…"
            }
            action = "打开小米运动健康"
            actionIsSettings = false
        }
        else -> {
            title = "等待手环连接"
            body = if (!failureReason.isNullOrBlank()) {
                failureReason
            } else {
                "请在小米运动健康中连接手环，并允许「设备管理」授权。"
            }
            action = "打开小米运动健康"
            actionIsSettings = false
        }
    }

    val finalTitle = if (exhausted) "连接失败" else title
    val finalBody = if (!exhausted) {
        body
    } else {
        buildString {
            append(body)
            append("已自动重试 ")
            append(reconnectAttempt)
            append(" 次仍未连上，请检查手环与小米运动健康后手动重试")
            val reasonAlreadyExplained = connection == ConnectionState.SDK_UNAVAILABLE ||
                connection == ConnectionState.APP_NOT_INSTALLED
            if (!reasonAlreadyExplained && !failureReason.isNullOrBlank() && !body.contains(failureReason)) {
                append("：").append(failureReason)
            }
        }
    }

    BandBoxCard(
        containerColor = if (palette.isDark) Color(0xFF281D14) else Color(0xFFFFF8F1),
        borderColor = palette.statusWarning.copy(alpha = if (palette.isDark) 0.28f else 0.18f),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconTile(
                icon = BandBoxIcons.Remote,
                contentDescription = null,
                container = palette.statusWarningContainer,
                tint = palette.statusWarning,
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = finalTitle,
                    style = BandBoxTheme.typography.cardTitle,
                    color = palette.textPrimary,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = finalBody,
                    style = BandBoxTheme.typography.bodySecondary,
                    color = palette.textSecondary,
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SecondaryButton(
                text = action,
                onClick = {
                    if (actionIsSettings) onOpenSettings() else openXiaomiWear(context)
                },
                modifier = if (exhausted) Modifier.weight(1f) else Modifier.fillMaxWidth(),
                fillMaxWidth = !exhausted,
                tonal = true,
                compact = true,
                icon = if (actionIsSettings) BandBoxIcons.Settings else BandBoxIcons.Refresh,
            )
            if (exhausted) {
                PrimaryButton(
                    text = "手动重试",
                    onClick = onRetry,
                    modifier = Modifier.weight(1f),
                    fillMaxWidth = false,
                    compact = true,
                )
            }
        }
    }
}

/** 打开小米运动健康（未安装时回落到应用商店）。 */
private fun openXiaomiWear(context: android.content.Context) {
    val pm = context.packageManager
    for (pkg in listOf("com.mi.health", "com.xiaomi.wearable")) {
        val intent = pm.getLaunchIntentForPackage(pkg)
        if (intent != null) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            return
        }
    }
    try {
        context.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=com.mi.health"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    } catch (_: Exception) {
        try {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse("https://app.mi.com/details?id=com.mi.health"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        } catch (_: Exception) {
            // 无应用市场/浏览器时静默失败，不让首页崩
        }
    }
}
