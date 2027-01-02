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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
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
import com.lkjhg.bandbox.ui.homelayout.HomeLayoutScreen
import com.lkjhg.bandbox.ui.motion.LayerPose
import com.lkjhg.bandbox.ui.motion.NavLayerRole
import com.lkjhg.bandbox.ui.motion.PageMotion
import com.lkjhg.bandbox.ui.remote.RemoteCalibrationScreen
import com.lkjhg.bandbox.ui.remote.RemoteScreen
import com.lkjhg.bandbox.ui.remote.RemoteTouchTestScreen
import com.lkjhg.bandbox.ui.settings.SettingsScreen
import com.lkjhg.bandbox.ui.theme.BandBoxAppTheme
import com.lkjhg.bandbox.ui.theme.BandBoxTheme
import com.lkjhg.bandbox.ui.transfer.TransferHubScreen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import com.lkjhg.bandbox.ui.components.createLayerStackBackdrop
import com.lkjhg.bandbox.ui.components.isGlassBlurSupported
import com.lkjhg.bandbox.ui.components.optionalLayerBackdrop
import com.lkjhg.bandbox.ui.components.rememberSafeLayerBackdrop
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.blur.LayerBackdrop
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
 * - 每个页面层直接作为根 `Box` 的兄弟节点参与 `zIndex` 排序（下层页 < 夹层底栏 < 上层页 < 顶置底栏），
 *   进入详情页时立即移除底栏，返回时仅在露出的 Tab 范围内绘制底栏。
 * - 每个页面层各自挂载独立 [LayerBackdrop]（仅 API 33+ 启用），悬浮底栏与玻璃弹窗通过
 *   组合采样源只读采样对应页面层，避免外层大 `layerBackdrop` 包裹所有页面破坏 `zIndex`
 *   以及快速切换时跨层引用已释放图层。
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
        val backGuardRef = remember { arrayOfNulls<() -> Boolean>(1) }

        PredictiveBackHandler(enabled = nav.canGoBack) { progress: Flow<BackEventCompat> ->
            try {
                progress.collect { event -> nav.onBackEvent(event.progress, event.swipeEdge) }
                nav.onBackCommitted()
            } catch (e: CancellationException) {
                nav.onBackCancelled()
                // 按 AndroidX PredictiveBackHandler 契约重抛取消异常，避免落入未完成 collect 断言。
                throw e
            }
        }

        val safeInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout)
        val insetPadding = safeInsets.asPaddingValues()
        val topInset = insetPadding.calculateTopPadding()
        val navBottom = insetPadding.calculateBottomPadding()

        // 各页面层的独立 Backdrop 注册表（仅 API 33+ 启用），页面退出时自动移除。
        val blurSupported = remember { isGlassBlurSupported() }
        val layerBackdrops = remember { mutableStateMapOf<String, LayerBackdrop>() }
        // 悬浮底栏采样源：PUSH/POP 期间只采样归属的 Tab 层，防止上层详情页穿透到底栏玻璃里。
        val barBackdrop = remember(nav, blurSupported) {
            if (!blurSupported) {
                null
            } else {
                createLayerStackBackdrop {
                    val role = nav.barRole
                    val layers = if (role == null) {
                        nav.layers
                    } else {
                        nav.layers.filter { it.role == role }
                    }
                    layers.mapNotNull { layer -> layerBackdrops[layer.route] }
                }
            }
        }
        // 玻璃弹窗采样源：按叠放顺序采样全部当前可见层。
        val dialogBackdrop = remember(nav, blurSupported) {
            if (!blurSupported) {
                null
            } else {
                createLayerStackBackdrop {
                    nav.layers.mapNotNull { layer -> layerBackdrops[layer.route] }
                }
            }
        }

        CompositionLocalProvider(
            LocalAppBackdrop provides dialogBackdrop,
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
                        .edgeBackGesture(nav, backGuard = { backGuardRef[0]?.invoke() == true }),
                ) {
                    // 页面层直接作为根 Box 子节点，保证 Z_LOWER < Z_BAR_BETWEEN < Z_UPPER < Z_BAR_TOP 生效。
                    nav.layers.forEach { layer ->
                        key(layer.route) {
                            val layerBackdrop = if (blurSupported) {
                                rememberSafeLayerBackdrop(backgroundColor = palette.background)
                            } else {
                                null
                            }
                            if (layerBackdrop != null) {
                                DisposableEffect(layerBackdrop, layer.route) {
                                    layerBackdrops[layer.route] = layerBackdrop
                                    onDispose {
                                        if (layerBackdrops[layer.route] === layerBackdrop) {
                                            layerBackdrops.remove(layer.route)
                                        }
                                    }
                                }
                            }
                            val routeBackGuard = remember(layer.route, nav) {
                                { guard: (() -> Boolean)? ->
                                    if (layer.route == nav.current) {
                                        backGuardRef[0] = guard
                                    }
                                }
                            }
                            NavPage(
                                layer = layer,
                                nav = nav,
                                bottomInset = if (Routes.isBottomTab(layer.route)) {
                                    navBottom + FLOATING_BOTTOM_BAR_SPACE
                                } else {
                                    navBottom
                                },
                                backdrop = layerBackdrop,
                            ) {
                                RouteContent(
                                    route = layer.route,
                                    nav = nav,
                                    registerBackGuard = routeBackGuard,
                                )
                            }
                        }
                    }

                    if (nav.barVisible) {
                        val role = nav.barRole
                        val pose = { role?.let { nav.poseOf(it) } ?: LayerPose.Identity }
                        val barZ = if (role == NavLayerRole.LOWER) Z_BAR_BETWEEN else Z_BAR_TOP

                        // 渐隐带与玻璃底栏共用裁剪和位移，避免任何一层盖到详情页按钮上。
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .zIndex(barZ)
                                .then(if (role == NavLayerRole.LOWER) Modifier.clipToRevealedTab(nav) else Modifier)
                                .applyPose(pose),
                            contentAlignment = Alignment.BottomCenter,
                        ) {
                            BottomEdgeFade(height = navBottom + 76.dp)
                            BandBoxBottomBar(
                                tabs = Routes.bottomTabItems,
                                currentRoute = nav.barRoute,
                                onSelect = { route -> nav.selectTab(route) },
                                backdrop = barBackdrop,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 返回时按详情页的实际边缘裁剪。裁剪放在底栏视差位移外侧，左右手势和取消回弹共用页面坐标。 */
private fun Modifier.clipToRevealedTab(nav: Navigator): Modifier = drawWithContent {
    val dx = nav.poseOf(NavLayerRole.UPPER).translationX * size.width
    val left = if (dx < 0f) size.width + dx else 0f
    clipRect(left = left, right = left + abs(dx)) {
        this@drawWithContent.drawContent()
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
    backdrop: LayerBackdrop?,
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
            // drawPose 放在 layerBackdrop 外层，保证上层页边缘阴影不会被 LayerBackdrop 裁剪，
            // 同时下层页压暗遮罩只作用在页面上，不在悬浮胶囊四周画矩形暗框。
            .drawPose(pose, shadowWidth = shadowWidth, towardRight = { nav.direction >= 0f })
            .optionalLayerBackdrop(backdrop)
            .background(palette.background),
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
private fun Modifier.edgeBackGesture(
    nav: Navigator,
    backGuard: () -> Boolean = { false },
): Modifier = pointerInput(nav) {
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
                    if (backGuard()) break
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
                if (size.width <= 0) break
                val rawProgress = inward / (size.width * FULL_PROGRESS_FRACTION)
                progress = if (rawProgress.isFinite()) rawProgress.coerceIn(0f, 1f) else 0f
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
private fun RouteContent(
    route: String,
    nav: Navigator,
    registerBackGuard: ((() -> Boolean)?) -> Unit = {},
) {
    when (route) {
        Routes.HOME -> HomeScreen(
            onNavigate = { nav.navigate(it) },
            onSelectTab = { nav.selectTab(it) },
        )
        Routes.HOME_LAYOUT -> HomeLayoutScreen(
            onBack = { nav.goBack() },
            registerBackGuard = registerBackGuard,
        )
        Routes.TRANSFER -> TransferHubScreen(onNavigate = { nav.navigate(it) })
        Routes.FEEDS -> FeedsScreen()
        // 诊断从设置页进入，是带返回箭头的详情页。
        Routes.DIAGNOSTICS -> DiagnosticsScreen(onBack = { nav.goBack() })
        // 设置是底栏根 Tab，不再显示返回箭头。
        Routes.SETTINGS -> SettingsScreen(onOpenDiagnostics = { nav.navigate(Routes.DIAGNOSTICS) })
        Routes.LYRICS -> LyricsScreen(onBack = { nav.goBack() })
        Routes.OTP -> OtpScreen(onBack = { nav.goBack() })
        Routes.QR -> QrScreen(onBack = { nav.goBack() })
        Routes.NOTE -> NoteScreen(onBack = { nav.goBack() })
        Routes.CLIPBOARD -> ClipboardScreen(onBack = { nav.goBack() })
        Routes.BACKUP -> BackupScreen(onBack = { nav.goBack() })
        Routes.REMOTE -> RemoteScreen(
            onBack = { nav.goBack() },
            onOpenCalibration = { nav.navigate(Routes.REMOTE_CALIBRATION) },
            onOpenTouchTest = { nav.navigate(Routes.REMOTE_TOUCH_TEST) },
        )
        Routes.REMOTE_CALIBRATION -> RemoteCalibrationScreen(
            onBack = { nav.goBack() },
        )
        Routes.REMOTE_TOUCH_TEST -> RemoteTouchTestScreen(
            onBack = { nav.goBack() },
            onOpenDraftEditor = { nav.goBack() },
        )
        else -> HomeScreen(onNavigate = { nav.navigate(it) })
    }
}
