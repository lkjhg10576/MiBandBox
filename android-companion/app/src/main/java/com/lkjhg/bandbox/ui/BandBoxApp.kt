package com.lkjhg.bandbox.ui

import androidx.activity.BackEventCompat
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.lkjhg.bandbox.feature.lyrics.LyricsScreen
import com.lkjhg.bandbox.feature.note.NoteScreen
import com.lkjhg.bandbox.feature.otp.OtpScreen
import com.lkjhg.bandbox.feature.qr.QrScreen
import com.lkjhg.bandbox.ui.backup.BackupScreen
import com.lkjhg.bandbox.ui.clipboard.ClipboardScreen
import com.lkjhg.bandbox.ui.components.BandBoxBottomBar
import com.lkjhg.bandbox.ui.components.BottomEdgeFade
import com.lkjhg.bandbox.ui.components.LocalAppBackdrop
import com.lkjhg.bandbox.ui.components.LocalBottomInset
import com.lkjhg.bandbox.ui.components.LocalTopInset
import com.lkjhg.bandbox.ui.diagnostics.DiagnosticsScreen
import com.lkjhg.bandbox.ui.feeds.FeedsScreen
import com.lkjhg.bandbox.ui.home.HomeScreen
import com.lkjhg.bandbox.ui.motion.LayerPose
import com.lkjhg.bandbox.ui.motion.NavLayerRole
import com.lkjhg.bandbox.ui.motion.PageMotion
import com.lkjhg.bandbox.ui.remote.RemoteScreen
import com.lkjhg.bandbox.ui.settings.SettingsScreen
import com.lkjhg.bandbox.ui.theme.BandBoxAppTheme
import com.lkjhg.bandbox.ui.theme.BandBoxTheme
import com.lkjhg.bandbox.ui.transfer.TransferHubScreen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import com.lkjhg.bandbox.ui.components.optionalLayerBackdrop
import com.lkjhg.bandbox.ui.components.rememberSafeLayerBackdrop
import top.yukonga.miuix.kmp.basic.Scaffold
import kotlin.math.abs

/** 悬浮玻璃底栏避让高度（胶囊 58dp + 悬浮底外距 12dp + 呼吸空间 10dp）。 */
private val FLOATING_BOTTOM_BAR_SPACE = 80.dp

/** 上层页朝向另一侧边缘的阴影宽度。 */
private val EDGE_SHADOW_WIDTH = 22.dp

/** 边缘识别区宽度：只有从屏幕左右这条窄带起手，才可能是返回手势。 */
private val EDGE_ZONE = 24.dp

/** 拖动超过这个距离才算返回手势；之前不消费事件，页面自己的滚动 / 点击照常。 */
private val EDGE_SLOP = 16.dp

/** 拖到屏幕宽度的这个比例算手势走完。 */
private const val FULL_PROGRESS_FRACTION = 0.4f

/** 松手时进度超过这个比例算确认返回。 */
private const val COMMIT_PROGRESS = 0.3f

/** 叠放顺序：下层页 < 夹在两层之间的底栏 < 上层页 < 盖在最上面的底栏。 */
private const val Z_LOWER = 0f
private const val Z_BAR_BETWEEN = 1f
private const val Z_UPPER = 2f
private const val Z_BAR_TOP = 3f

/**
 * 应用导航壳：route 栈（[Navigator]）+ 全屏通透页面层 + 悬浮液态玻璃底栏。
 *
 * - 根页面层通过 [layerBackdrop] 捕获到 `appBackdrop`（不包含底栏与 Scaffold 弹窗），
 *   悬浮玻璃底栏 [BandBoxBottomBar] 与玻璃弹窗 [com.lkjhg.bandbox.ui.components.BandBoxDialog]
 *   直接采样该层，零自采样且支持 Android 13+ 实时模糊。
 * - Tab 根页与详情页均铺满屏幕上下边缘（状态栏与底部导航条背后通透滚动），
 *   通过 [LocalTopInset] 与 [LocalBottomInset] 把避让高度传给内容滚动容器。
 * - Tab 切换严格保持 `alpha = 1f`（EMUI 防闪屏契约，见 [PageMotion]）。
 */
@Composable
fun BandBoxApp(startRoute: String? = null) {
    BandBoxAppTheme {
        val palette = BandBoxTheme.palette
        val motion = BandBoxTheme.motion
        val nav = rememberNavigator(startRoute ?: Routes.HOME, motion)

        PredictiveBackHandler(enabled = nav.canGoBack) { progress: Flow<BackEventCompat> ->
            try {
                progress.collect { event -> nav.onBackEvent(event.progress, event.swipeEdge) }
                nav.onBackCommitted()
            } catch (e: CancellationException) {
                nav.onBackCancelled()
            }
        }

        val safeInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout)
        val insetPadding = safeInsets.asPaddingValues()
        val topInset = insetPadding.calculateTopPadding()
        val navBottom = insetPadding.calculateBottomPadding()

        // 捕获所有页面层供悬浮底栏与玻璃弹窗采样（仅 API 33+ 启用）。
        val appBackdrop = rememberSafeLayerBackdrop(backgroundColor = palette.background)

        CompositionLocalProvider(
            LocalAppBackdrop provides appBackdrop,
            LocalTopInset provides topInset,
        ) {
            // Miuix 根 Scaffold：提供 OverlayDialog / GlassDialog 等弹层宿主。
            Scaffold(
                modifier = Modifier.fillMaxSize(),
                containerColor = palette.background,
                contentWindowInsets = WindowInsets(0, 0, 0, 0),
            ) { _ ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(palette.background)
                        .windowInsetsPadding(safeInsets.only(WindowInsetsSides.Horizontal))
                        .edgeBackGesture(nav),
                ) {
                    // 页面层统一挂载到 appBackdrop：内容直抵屏幕底边，穿透到玻璃底栏后方。
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .optionalLayerBackdrop(appBackdrop),
                    ) {
                        nav.layers.forEach { layer ->
                            key(layer.route) {
                                NavPage(
                                    layer = layer,
                                    nav = nav,
                                    bottomInset = if (Routes.isBottomTab(layer.route)) {
                                        navBottom + FLOATING_BOTTOM_BAR_SPACE
                                    } else {
                                        navBottom
                                    },
                                ) {
                                    RouteContent(route = layer.route, nav = nav)
                                }
                            }
                        }
                    }

                    val barVisible by remember(nav) { derivedStateOf { nav.barVisible } }
                    if (barVisible) {
                        val role = nav.barRole
                        val pose = { role?.let { nav.poseOf(it) } ?: LayerPose.Identity }
                        val barZ = if (role == NavLayerRole.LOWER) Z_BAR_BETWEEN else Z_BAR_TOP

                        // 底部柔和渐隐带（不拦截点击，仅视觉沉底）。
                        BottomEdgeFade(
                            height = navBottom + 76.dp,
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .zIndex(barZ - 0.1f)
                                .applyPose(pose),
                        )

                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .zIndex(barZ)
                                .applyPose(pose)
                                .drawPose(pose, shadowWidth = 0f, towardRight = { true }),
                        ) {
                            BandBoxBottomBar(
                                tabs = Routes.bottomTabItems,
                                currentRoute = nav.current,
                                onSelect = { route -> nav.selectTab(route) },
                                backdrop = appBackdrop,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * 一层页面：整屏不透明底色 + 过渡几何 + 底部浮层避让值下发。
 *
 * 位移 / 透明度 / 缩放、遮罩、边缘阴影都在绘制阶段按进度计算，
 * 逐帧只更新图层属性，不重组页面内容。
 */
@Composable
private fun NavPage(
    layer: NavLayer,
    nav: Navigator,
    bottomInset: Dp,
    content: @Composable () -> Unit,
) {
    val palette = BandBoxTheme.palette
    val shadowWidth = with(LocalDensity.current) { EDGE_SHADOW_WIDTH.toPx() }
    val pose = { nav.poseOf(layer.role) }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .zIndex(if (layer.role == NavLayerRole.UPPER) Z_UPPER else Z_LOWER)
            .applyPose(pose)
            .background(palette.background)
            .drawPose(pose, shadowWidth = shadowWidth, towardRight = { nav.direction >= 0f }),
    ) {
        CompositionLocalProvider(LocalBottomInset provides bottomInset) {
            content()
        }
    }
}

/** 把一层的姿态（位移 / 透明度 / 缩放）写进 graphicsLayer；姿态在绘制阶段读，逐帧不重组。 */
private fun Modifier.applyPose(pose: () -> LayerPose): Modifier = graphicsLayer {
    val current = pose()
    translationX = current.translationX * size.width
    translationY = current.translationY * size.height
    alpha = current.alpha
    scaleX = current.scale
    scaleY = current.scale
}

/**
 * 应用自己识别的边缘返回手势。
 */
private fun Modifier.edgeBackGesture(nav: Navigator): Modifier = pointerInput(nav) {
    val edgeZone = EDGE_ZONE.toPx()
    val slop = EDGE_SLOP.toPx()
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        val edge = when {
            down.position.x <= edgeZone -> Navigator.EDGE_LEFT
            down.position.x >= size.width - edgeZone -> Navigator.EDGE_RIGHT
            else -> return@awaitEachGesture
        }
        if (!nav.canGoBack) return@awaitEachGesture
        var dragging = false
        var released = false
        var startX = down.position.x
        var progress = 0f
        try {
            while (true) {
                val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id }
                if (change == null || !change.pressed) {
                    released = true
                    if (dragging) {
                        nav.onAppBackEnd(commit = change != null && progress >= COMMIT_PROGRESS)
                    }
                    break
                }
                if (!dragging) {
                    if (change.isConsumed) break
                    val dx = change.position.x - startX
                    val dy = change.position.y - down.position.y
                    val inward = if (edge == Navigator.EDGE_LEFT) dx else -dx
                    if (inward < slop || abs(dx) < abs(dy)) continue
                    if (!nav.onAppBackEvent(0f, edge)) break
                    dragging = true
                    startX = change.position.x
                }
                change.consume()
                val inward = if (edge == Navigator.EDGE_LEFT) {
                    change.position.x - startX
                } else {
                    startX - change.position.x
                }
                progress = (inward / (size.width * FULL_PROGRESS_FRACTION)).coerceIn(0f, 1f)
                nav.onAppBackEvent(progress, edge)
            }
        } finally {
            if (dragging && !released) nav.onAppBackEnd(commit = false)
        }
    }
}

private fun Modifier.drawPose(
    pose: () -> LayerPose,
    shadowWidth: Float,
    towardRight: () -> Boolean,
): Modifier = drawWithContent {
    drawContent()
    val current = pose()
    if (current.scrim > 0f) {
        drawRect(color = Color.Black.copy(alpha = current.scrim))
    }
    if (current.shadow > 0f && shadowWidth > 0f) {
        val edge = Color.Black.copy(alpha = current.shadow * PageMotion.SHADOW)
        val onLeft = towardRight()
        val brush = if (onLeft) {
            Brush.horizontalGradient(
                colors = listOf(Color.Transparent, edge),
                startX = -shadowWidth,
                endX = 0f,
            )
        } else {
            Brush.horizontalGradient(
                colors = listOf(edge, Color.Transparent),
                startX = size.width,
                endX = size.width + shadowWidth,
            )
        }
        drawRect(
            brush = brush,
            topLeft = Offset(if (onLeft) -shadowWidth else size.width, 0f),
            size = Size(shadowWidth, size.height),
        )
    }
}

/** 路由 → 页面。未知路由回首页。 */
@Composable
private fun RouteContent(route: String, nav: Navigator) {
    when (route) {
        Routes.HOME -> HomeScreen(onNavigate = { nav.navigate(it) })
        Routes.TRANSFER -> TransferHubScreen(onNavigate = { nav.navigate(it) })
        Routes.FEEDS -> FeedsScreen()
        // 诊断是底栏根 Tab，不再显示返回箭头。
        Routes.DIAGNOSTICS -> DiagnosticsScreen(onBack = null)
        Routes.SETTINGS -> SettingsScreen(onBack = { nav.goBack() })
        Routes.LYRICS -> LyricsScreen(onBack = { nav.goBack() })
        Routes.OTP -> OtpScreen(onBack = { nav.goBack() })
        Routes.QR -> QrScreen(onBack = { nav.goBack() })
        Routes.NOTE -> NoteScreen(onBack = { nav.goBack() })
        Routes.CLIPBOARD -> ClipboardScreen(onBack = { nav.goBack() })
        Routes.BACKUP -> BackupScreen(onBack = { nav.goBack() })
        Routes.REMOTE -> RemoteScreen(onBack = { nav.goBack() })
        else -> HomeScreen(onNavigate = { nav.navigate(it) })
    }
}
