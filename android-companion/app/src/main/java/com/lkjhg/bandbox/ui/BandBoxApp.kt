package com.lkjhg.bandbox.ui

import androidx.activity.BackEventCompat
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import top.yukonga.miuix.kmp.basic.Scaffold
import androidx.compose.runtime.Composable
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
import kotlin.math.abs

/** 底栏内容高度，与 Miuix NavigationBar 的 56dp 行高一致（不含底部导航条 Insets）。 */
private val BOTTOM_BAR_HEIGHT = 56.dp

/** 上层页朝向另一侧边缘的阴影宽度。 */
private val EDGE_SHADOW_WIDTH = 20.dp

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
 * 应用导航壳：route 栈（[Navigator]）+ 页面层 + 浮在页面上的底栏。
 *
 * 动效约定（几何真源见 [PageMotion]，时长 / 缓动见
 * [com.lkjhg.bandbox.ui.theme.BandBoxMotionDefaults]）：
 * - PUSH：新页从右侧滑入盖住旧页，旧页向左退 28% 并被遮罩压暗；
 * - POP：当前页向右滑出，下层页从左侧归位并变亮 —— 与 PUSH 严格镜像；
 * - 预见式返回：POP 过渡直接由手指进度驱动（页面跟手），提交后补完、取消后回弹；
 * - TAB：整屏横向平移 —— 目标 Tab 在底栏上更靠右 → 界面往左平移（新页从右侧滑入），更靠左 → 往右平移；
 *   旧页与新页同速并排滑动、首尾相接，底栏保持不动。
 *   不做整页透明度动画 —— 华为 / 鸿蒙（EMUI）上两层整页 alpha 合层会闪屏。
 *
 * 底栏是浮层，**不改变页面布局**，所以页面不会在过渡中被上下推动：
 * - 两端都是 Tab 页（或空闲 / Tab 切换）时盖在最上面，位置不动；
 * - 从详情页推入 / 退回 Tab 页时，它属于 Tab 那一页：Tab 页在下层就夹在两层之间，
 *   跟着下层页一起退场 / 归位，由上层页自然盖住 / 揭开；Tab 页在上层就跟着它一起滑入。
 *   两种情况都不另做滑入滑出。
 *
 * 页面几何只读 [Navigator.progress]（在 graphicsLayer / draw 阶段读），逐帧不触发重组。
 *
 * @param startRoute 调试直达路由（仅 debug 生效），空则回首页。
 */
@Composable
fun BandBoxApp(startRoute: String? = null) {
    BandBoxAppTheme {
        val palette = BandBoxTheme.palette
        val motion = BandBoxTheme.motion
        val nav = rememberNavigator(startRoute ?: Routes.HOME, motion)

        // 预见式返回（Android 14+ 边缘手势）：手势进行中页面跟手，提交后滑出、取消后回弹。
        // 不支持预见式返回的系统 / 导航方式下进度流为空，直接走普通返回动画。
        PredictiveBackHandler(enabled = nav.canGoBack) { progress: Flow<BackEventCompat> ->
            try {
                progress.collect { event -> nav.onBackEvent(event.progress, event.swipeEdge) }
                nav.onBackCommitted()
            } catch (e: CancellationException) {
                nav.onBackCancelled()
            }
        }

        // 系统栏 ∪ 挖孔区（刘海屏上内容不被摄像头开孔遮住）。
        val safeInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout)
        val navBottom = safeInsets.asPaddingValues().calculateBottomPadding()

        // Miuix 根 Scaffold：提供 HyperOS 弹窗 / 下拉 / 气泡的宿主（OverlayDialog 等依赖它）。
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = palette.background,
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
        ) { _ ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(palette.background)
                .windowInsetsPadding(safeInsets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                .edgeBackGesture(nav),
        ) {
            nav.layers.forEach { layer ->
                key(layer.route) {
                    NavPage(
                        layer = layer,
                        nav = nav,
                        // 底栏是浮层：Tab 页给底栏 + 导航栏留出底部空间，详情页只避开导航栏。
                        bottomInset = if (Routes.isBottomTab(layer.route)) {
                            navBottom + BOTTOM_BAR_HEIGHT
                        } else {
                            navBottom
                        },
                    ) {
                        RouteContent(route = layer.route, nav = nav)
                    }
                }
            }

            val barVisible by remember(nav) { derivedStateOf { nav.barVisible } }
            if (barVisible) {
                // 底栏属于过渡里的 Tab 那一页：夹在两层之间时跟着下层页走，否则保持在最上面。
                val role = nav.barRole
                val pose = { role?.let { nav.poseOf(it) } ?: LayerPose.Identity }
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .zIndex(if (role == NavLayerRole.LOWER) Z_BAR_BETWEEN else Z_BAR_TOP)
                        .applyPose(pose)
                        .drawPose(pose, shadowWidth = 0f, towardRight = { true }),
                ) {
                    BandBoxBottomBar(
                        tabs = Routes.bottomTabItems,
                        currentRoute = nav.current,
                        onSelect = { route -> nav.selectTab(route) },
                    )
                }
            }
        }
        }
    }
}

/**
 * 一层页面：整屏不透明底色 + 过渡几何 + 底部安全区。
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
            // 底色必须画在 graphicsLayer 里面：放在外面会画在父容器坐标系，
            // 上层页滑走时它的整屏底色仍然盖住下层页。
            .background(palette.background)
            .drawPose(pose, shadowWidth = shadowWidth, towardRight = { nav.direction >= 0f })
            .padding(bottom = bottomInset),
    ) {
        content()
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
 * 应用自己识别的边缘返回手势：系统不把进度事件交给应用时（部分 ROM 只在松手时补发一次返回，
 * 或起点事件是空的），由页面收到的触摸事件驱动同一套 POP 几何。
 *
 * 挂在根容器上、走 Main 阶段（子节点先处理）：页面自己的横向列表先消费了拖动就让给它；
 * 系统手势已经在驱动时 [Navigator.onAppBackEvent] 返回 false，同样让位。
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
                    // 页面自己的手势（横向列表等）先消费了 → 让给它。
                    if (change.isConsumed) break
                    val dx = change.position.x - startX
                    val dy = change.position.y - down.position.y
                    val inward = if (edge == Navigator.EDGE_LEFT) dx else -dx
                    // 往外侧拖、或基本是纵向滚动 → 不是返回手势。
                    if (inward < slop || abs(dx) < abs(dy)) continue
                    if (!nav.onAppBackEvent(0f, edge)) break
                    dragging = true
                    // 进度从识别点算起，避免起手那一下跳变。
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
            // 手势被打断（协程取消等）而没走到抬手：不提交，回弹。
            if (dragging && !released) nav.onAppBackEnd(commit = false)
        }
    }
}

/**
 * 在内容之上画这一层的遮罩（压暗下层）与朝向另一侧的边缘阴影（上层页才有）。
 *
 * @param shadowWidth 阴影宽度（px）；0 = 不画阴影。
 * @param towardRight 阴影画在哪条边：true = 左侧（上层页在右），false = 右侧。
 */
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
        // 上层页朝向另一侧的那条边往外投一条渐隐阴影，给两层之间一点纵深。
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
        Routes.DIAGNOSTICS -> DiagnosticsScreen(onBack = { nav.goBack() })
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
