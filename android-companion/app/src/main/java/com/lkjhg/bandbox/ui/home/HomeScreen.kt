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
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lkjhg.bandbox.R
import com.lkjhg.bandbox.BuildConfig
import com.lkjhg.bandbox.core.di.AppContainer
import com.lkjhg.bandbox.core.transport.ConnectionState
import com.lkjhg.bandbox.core.transport.WearCompanionClient
import com.lkjhg.bandbox.ui.Routes
import com.lkjhg.bandbox.ui.components.BandBoxCard
import com.lkjhg.bandbox.ui.components.BandBoxDivider
import com.lkjhg.bandbox.ui.components.ConnectionStatusUi
import com.lkjhg.bandbox.ui.components.IconTile
import com.lkjhg.bandbox.ui.components.PrimaryButton
import com.lkjhg.bandbox.ui.components.SecondaryButton
import com.lkjhg.bandbox.ui.components.rememberDeviceArtImage
import com.lkjhg.bandbox.ui.components.rememberKeepAliveHandler
import com.lkjhg.bandbox.ui.components.StatusChip
import com.lkjhg.bandbox.ui.theme.BandBoxTheme
import com.lkjhg.bandbox.ui.theme.FeatureColors

/** Hero 设备名：22sp Bold（UI_DESIGN_SPEC 卡片主文案）。 */
private val HeroDeviceStyle = TextStyle(
    fontSize = 22.sp,
    lineHeight = 28.sp,
    fontWeight = FontWeight.Bold,
)

/** 快捷推送名称：13sp Medium。 */
private val QuickLabelStyle = TextStyle(
    fontSize = 13.sp,
    lineHeight = 18.sp,
    fontWeight = FontWeight.Medium,
)

/**
 * 首页总览（对照 mockups/01_home_dashboard.jpg）：
 * 页头（BandBox + 设置）→ Hero 设备卡（插画 / 设备名 / 连接状态 / 保活开关）
 * → 2×2 功能卡 → 快捷推送卡。底部导航由外壳负责，本页面不绘制。
 *
 * 设备名 / 版本 / 连接态全部取自 [AppContainer.client]，保活开关取自
 * [AppContainer.keepAlive.running]（真实运行态），不使用任何假数据。
 */
@Composable
fun HomeScreen(onNavigate: (String) -> Unit) {
    val palette = BandBoxTheme.palette
    val features = BandBoxTheme.features
    val motion = BandBoxTheme.motion
    val connection by AppContainer.client.connection.collectAsStateWithLifecycle()
    val device by AppContainer.client.device.collectAsStateWithLifecycle()
    val failureReason by AppContainer.client.failureReason.collectAsStateWithLifecycle()
    val reconnectAttempt by AppContainer.client.reconnectAttempt.collectAsStateWithLifecycle()
    val reconnectExhausted by AppContainer.client.reconnectExhausted.collectAsStateWithLifecycle()
    // 显示真实运行态，而不是「用户意图」；启动失败时控制器回滚意图态，开关自动回弹。
    val keepAlive by AppContainer.keepAlive.running.collectAsStateWithLifecycle()
    val transportMode by AppContainer.settings.transportMode.collectAsStateWithLifecycle()
    val toggleKeepAlive = rememberKeepAliveHandler()

    val effectiveMode = if (transportMode.equals(WearCompanionClient.MODE_AUTO, ignoreCase = true)) {
        BuildConfig.BANDBOX_TRANSPORT
    } else {
        transportMode
    }
    val realChannel = effectiveMode.equals(WearCompanionClient.MODE_XIAOMI, ignoreCase = true)

    // 引导卡进出动画：fade + expand/shrink，时长跟随全局动效约定。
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

    // 设备名：重连中且尚无设备时提示「正在寻找手环…」，其余交给共享口径。
    val deviceName = ConnectionStatusUi.displayName(device, connection, reconnectAttempt, reconnectExhausted)
    // 设备外观图：按 SDK 上报的设备名匹配 assets/device_art，未匹配回退内置插画。
    val deviceArt = rememberDeviceArtImage(device?.name)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.background),
    ) {
        // 1) 页头：左「BandBox」28sp Bold，右侧圆形浅底齿轮按钮。
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "BandBox",
                style = BandBoxTheme.typography.pageTitle,
                color = palette.textPrimary,
                modifier = Modifier.weight(1f),
            )
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(palette.surfaceSubtle)
                    .clickable { onNavigate(Routes.SETTINGS) },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_settings),
                    contentDescription = "设置",
                    tint = palette.textPrimary,
                    modifier = Modifier.size(22.dp),
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // 2) Hero 设备卡。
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
            // if 只负责「是不是真机通道」这一静态条件，动画交给 AnimatedVisibility：
            // visible 翻转时卡片才会播 expand/shrink + fade，而不是整块瞬间消失。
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
                        onOpenSettings = { onNavigate(Routes.SETTINGS) },
                        onRetry = { AppContainer.client.restart() },
                    )
                }
            }

            // 3) 2×2 功能卡。
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                FeatureCard(
                    title = "剪贴板传入",
                    subtitle = "一键推送至手环",
                    iconRes = R.drawable.ic_clipboard,
                    colors = features.clipboard,
                    modifier = Modifier.weight(1f),
                    onClick = { onNavigate(Routes.CLIPBOARD) },
                )
                FeatureCard(
                    title = "五键翻页器",
                    subtitle = "手势遥控 · 上下左右中",
                    iconRes = R.drawable.ic_remote,
                    colors = features.remote,
                    modifier = Modifier.weight(1f),
                    onClick = { onNavigate(Routes.REMOTE) },
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                FeatureCard(
                    title = "全量备份",
                    subtitle = "手环数据备份与恢复",
                    iconRes = R.drawable.ic_backup,
                    colors = features.backup,
                    modifier = Modifier.weight(1f),
                    onClick = { onNavigate(Routes.BACKUP) },
                )
                FeatureCard(
                    title = "插件同步",
                    subtitle = "歌词 · 口令 · 码 · 便签",
                    iconRes = R.drawable.ic_nav_transfer,
                    colors = features.qrcode,
                    modifier = Modifier.weight(1f),
                    onClick = { onNavigate(Routes.TRANSFER) },
                )
            }

            // 4) 快捷推送卡。
            QuickPushCard(
                onOpenTransfer = { onNavigate(Routes.TRANSFER) },
                onOpen = onNavigate,
            )
        }
    }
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
    BandBoxCard(contentPadding = PaddingValues(20.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // 有匹配的机型样式图就显示实拍风格图；未连接 / 未识别机型回退内置矢量插画。
            if (deviceArt != null) {
                Image(
                    bitmap = deviceArt,
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.size(width = 96.dp, height = 150.dp),
                )
            } else {
                BandIllustration(modifier = Modifier.size(width = 96.dp, height = 150.dp))
            }
            Spacer(Modifier.width(20.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(text = deviceName, style = HeroDeviceStyle, color = palette.textPrimary)
                Spacer(Modifier.height(8.dp))
                // 状态 chip：重连耗尽（warning）/ 已连接（绿）/ 连接中或重连（warning）/ 其它（灰）。
                val (chipText, chipColor, chipContainer) = when {
                    exhausted ->
                        Triple("连接失败", palette.statusWarning, palette.statusWarningContainer)
                    connection == ConnectionState.CONNECTED && versionName != null ->
                        Triple("已连接 · v$versionName", palette.statusConnected, palette.statusConnectedContainer)
                    ConnectionStatusUi.isConnecting(connection, reconnectAttempt, exhausted) -> {
                        val text = if (reconnectAttempt > 0) {
                            "正在重连（第 $reconnectAttempt 次）"
                        } else {
                            "正在连接…"
                        }
                        Triple(text, palette.statusWarning, palette.statusWarningContainer)
                    }
                    else -> Triple("未连接", palette.textSecondary, palette.surfaceSubtle)
                }
                StatusChip(text = chipText, color = chipColor, container = chipContainer)
            }
        }

        Spacer(Modifier.height(16.dp))
        BandBoxDivider()
        Spacer(Modifier.height(8.dp))

        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "后台保活服务",
                    style = BandBoxTheme.typography.cardTitle,
                    color = palette.textPrimary,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = if (keepAlive) "后台常驻运行中" else "已关闭",
                    style = BandBoxTheme.typography.bodySecondary,
                    color = palette.textSecondary,
                )
            }
            Switch(checked = keepAlive, onCheckedChange = onKeepAliveChange)
        }
    }
}

/**
 * 次级功能卡：18dp 圆角、16dp 内边距、44dp 图标底托。
 * （共享 [BandBoxCard] 固定 22dp 圆角，无法参数化，故本页本地实现。）
 */
@Composable
private fun FeatureCard(
    title: String,
    subtitle: String,
    iconRes: Int,
    colors: FeatureColors,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val palette = BandBoxTheme.palette
    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(18.dp))
            .clickable { onClick() },
        shape = RoundedCornerShape(18.dp),
        color = palette.surfaceCard,
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            IconTile(
                iconRes = iconRes,
                contentDescription = null,
                container = colors.container,
                tint = colors.primary,
            )
            Spacer(Modifier.height(12.dp))
            Text(text = title, style = BandBoxTheme.typography.cardTitle, color = palette.textPrimary)
            Spacer(Modifier.height(4.dp))
            Text(
                text = subtitle,
                style = BandBoxTheme.typography.bodySecondary,
                color = palette.textSecondary,
            )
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
    BandBoxCard {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .clickable { onOpenTransfer() }
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "快捷推送",
                style = BandBoxTheme.typography.cardTitle,
                color = palette.textPrimary,
                modifier = Modifier.weight(1f),
            )
            Icon(
                painter = painterResource(R.drawable.ic_chevron),
                contentDescription = null,
                tint = palette.textSecondary,
                modifier = Modifier.size(20.dp),
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(modifier = Modifier.fillMaxWidth()) {
            QuickPushItem(R.drawable.ic_lyrics, "LRC歌词", features.lyrics) { onOpen(Routes.LYRICS) }
            QuickPushItem(R.drawable.ic_totp, "动态口令", features.totp) { onOpen(Routes.OTP) }
            QuickPushItem(R.drawable.ic_qrcode, "二维码", features.qrcode) { onOpen(Routes.QR) }
            QuickPushItem(R.drawable.ic_note, "闪传便签", features.note) { onOpen(Routes.NOTE) }
        }
    }
}

@Composable
private fun RowScope.QuickPushItem(
    iconRes: Int,
    label: String,
    colors: FeatureColors,
    onClick: () -> Unit,
) {
    val palette = BandBoxTheme.palette
    Column(
        modifier = Modifier
            .weight(1f)
            .clip(RoundedCornerShape(12.dp))
            .clickable { onClick() }
            .padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        IconTile(
            iconRes = iconRes,
            contentDescription = null,
            container = colors.container,
            tint = colors.primary,
            size = 48.dp,
            iconSize = 26.dp,
        )
        Spacer(Modifier.height(8.dp))
        Text(text = label, style = QuickLabelStyle, color = palette.textPrimary, maxLines = 1)
    }
}

/**
 * 手环插画（96×150dp 画布内居中）：竖长机身 + 竖向屏幕，表带自机身上下延伸，
 * 屏幕内缩一圈金属边框、圆角足够，屏内为上下堆叠的 10 / 08 与顶部彩弧、底部绿弧。
 *
 * 比例参照 `assets/band-hero.png` 实拍测量（机身 W/H≈0.436、屏幕 W/H≈0.41、
 * 边框≈5% 机身宽、机身两端半圆胶囊）：机身 51×112dp、屏幕 41×102dp、边框 2.5dp。
 * 全部几何用 `s`（dp→px）归一，避免裸 px 随密度漂移。纯 Compose Canvas 自绘，不使用图片。
 */
@Composable
private fun BandIllustration(modifier: Modifier = Modifier) {
    val textMeasurer = rememberTextMeasurer()
    val timeStyle = TextStyle(
        fontSize = 22.sp,
        lineHeight = 24.sp,
        fontWeight = FontWeight.Bold,
        color = Color.White,
    )
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        // 96×150dp 画布的 dp→px 比例（取小值兜住非等比画布）。
        val s = minOf(w / 96f, h / 150f)
        val cx = 48f * s

        // 表带（竖向，上下延伸出机身）。
        drawRoundRect(
            color = Color(0xFF1F2937),
            topLeft = Offset(22.5f * s, 0f),
            size = Size(51f * s, 150f * s),
            cornerRadius = CornerRadius(25.5f * s, 25.5f * s),
        )

        // 机身（竖向体育场形，宽高比 ≈0.455）。
        drawRoundRect(
            color = Color(0xFF101014),
            topLeft = Offset(22.5f * s, 19f * s),
            size = Size(51f * s, 112f * s),
            cornerRadius = CornerRadius(25.5f * s, 25.5f * s),
        )

        // 金属边框（竖向圆角环，露出 2.5dp 边）。
        drawRoundRect(
            color = Color(0xFF4E4E57),
            topLeft = Offset(25f * s, 21.5f * s),
            size = Size(46f * s, 107f * s),
            cornerRadius = CornerRadius(23f * s, 23f * s),
        )

        // 屏幕（竖向，宽高比 ≈0.402，圆角接近胶囊）。
        drawRoundRect(
            color = Color(0xFF050507),
            topLeft = Offset(27.5f * s, 24f * s),
            size = Size(41f * s, 102f * s),
            cornerRadius = CornerRadius(16f * s, 16f * s),
        )

        // 顶部彩弧（上半环，蓝→绿→橙→蓝）。
        drawArc(
            brush = Brush.sweepGradient(
                colors = listOf(
                    Color(0xFF0D6EFF),
                    Color(0xFF00B578),
                    Color(0xFFFF6900),
                    Color(0xFF0D6EFF),
                ),
                center = Offset(cx, 40f * s),
            ),
            startAngle = 180f,
            sweepAngle = 180f,
            useCenter = false,
            topLeft = Offset(37f * s, 29f * s),
            size = Size(22f * s, 22f * s),
            style = Stroke(width = 2.5f * s),
        )

        // 底部绿弧（下半环）。
        drawArc(
            color = Color(0xFF00B578),
            startAngle = 0f,
            sweepAngle = 180f,
            useCenter = false,
            topLeft = Offset(37f * s, 94f * s),
            size = Size(22f * s, 22f * s),
            style = Stroke(width = 2.5f * s),
        )

        // 10:08 上下两行堆叠（对照 mockup，居中于屏内）。
        // 相对顶部彩弧整体下移 2dp：弧端点（y=40 + 描边）与「10」字顶保留 ≥2dp 净空，不压字。
        val ten = textMeasurer.measure("10", timeStyle)
        val eight = textMeasurer.measure("08", timeStyle)
        drawText(
            textLayoutResult = ten,
            topLeft = Offset((w - ten.size.width) / 2f, 46f * s),
        )
        drawText(
            textLayoutResult = eight,
            topLeft = Offset((w - eight.size.width) / 2f, 72f * s),
        )
    }
}

/**
 * 真机通道引导卡：只在正式通道未连上时出现，明确告诉用户下一步做什么。
 * mock 通道不会走到这里（它始终 CONNECTED）。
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
        // 这两个是专属文案，优先保留，不被重连 / 通用分支覆盖。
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
            // DISCONNECTED 且有具体原因时直接展示原因，否则给通用操作指引。
            body = if (!failureReason.isNullOrBlank()) {
                failureReason
            } else {
                "请在小米运动健康中连接手环，并允许「设备管理」授权。"
            }
            action = "打开小米运动健康"
            actionIsSettings = false
        }
    }

    // 重连耗尽：保留状态引导，改标题为「连接失败」并追加手动重试说明。
    val finalTitle = if (exhausted) "连接失败" else title
    val finalBody = if (!exhausted) {
        body
    } else {
        buildString {
            append(body)
            append("已自动重试 ")
            append(reconnectAttempt)
            append(" 次仍未连上，请检查手环与小米运动健康后手动重试")
            // failureReason 非空且未被状态引导正文覆盖时附上；这两个状态的专属正文已说明原因，不再追加。
            val reasonAlreadyExplained = connection == ConnectionState.SDK_UNAVAILABLE ||
                connection == ConnectionState.APP_NOT_INSTALLED
            if (!reasonAlreadyExplained && !failureReason.isNullOrBlank() && !body.contains(failureReason)) {
                append("：").append(failureReason)
            }
        }
    }

    BandBoxCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconTile(
                iconRes = R.drawable.ic_remote,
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
                Spacer(Modifier.height(4.dp))
                Text(
                    text = finalBody,
                    style = BandBoxTheme.typography.bodySecondary,
                    color = palette.textSecondary,
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        SecondaryButton(
            text = action,
            onClick = {
                if (actionIsSettings) onOpenSettings() else openXiaomiWear(context)
            },
            fillMaxWidth = false,
            iconRes = if (actionIsSettings) R.drawable.ic_settings else R.drawable.ic_refresh,
        )
        if (exhausted) {
            Spacer(Modifier.height(8.dp))
            PrimaryButton(text = "手动重试", onClick = onRetry)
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
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    } catch (_: Exception) {
        try {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse("https://app.mi.com/details?id=com.mi.health"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (_: Exception) {
            // 无应用市场/浏览器时静默失败，不让首页崩
        }
    }
}
