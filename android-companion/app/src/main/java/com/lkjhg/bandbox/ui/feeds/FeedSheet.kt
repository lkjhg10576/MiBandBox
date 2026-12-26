package com.lkjhg.bandbox.ui.feeds

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lkjhg.bandbox.feature.feeds.FeedToastEvent
import com.lkjhg.bandbox.ui.components.BandBoxIcon
import com.lkjhg.bandbox.ui.components.BandBoxIcons
import com.lkjhg.bandbox.ui.theme.BandBoxTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.utils.MiuixPopupUtils
import kotlin.math.roundToInt

/** 底部面板规格：半屏自适应或大型（默认 85%，可上拉展开至 ~95%）。 */
internal enum class FeedSheetSize {
    HALF,
    LARGE,
}

/**
 * 信息流统一底部面板容器（HyperOS / Miuix 圆润 28dp 顶部轮廓）。
 *
 * - 通过 [MiuixPopupUtils.DialogLayout] 挂载到根 Scaffold 覆盖层，确保盖住悬浮底栏；
 * - 弹出时保留背后当前页面，通过柔和遮罩建立层级；
 * - 大型面板默认占屏 85%，支持拖动指示条向上展开至全屏安全区高度、向下收起或关闭；
 * - 支持软键盘避让（`imePadding`）、系统返回优先处理、以及关闭前未保存校验（调用方在 [onDismissRequest] 中拦截）；
 * - 严格遵守系统减少动态效果设置（[BandBoxTheme.motion]）。
 */
@Composable
internal fun FeedSheetContainer(
    show: Boolean,
    size: FeedSheetSize = FeedSheetSize.LARGE,
    onDismissRequest: () -> Unit,
    onBackPress: (() -> Unit)? = null,
    toastEvent: FeedToastEvent? = null,
    toastBottomPadding: Dp = 22.dp,
    onConsumeToast: ((Long) -> Unit)? = null,
    content: @Composable ColumnScope.(expanded: Boolean, onToggleExpand: () -> Unit) -> Unit,
) {
    val palette = BandBoxTheme.palette
    val motionEnabled = BandBoxTheme.motion.enabled
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()

    val visibleState = remember { mutableStateOf(show) }
    var sheetShown by remember { mutableStateOf(false) }
    var expanded by remember(size) { mutableStateOf(false) }
    var dragOffsetPx by remember { mutableFloatStateOf(0f) }

    val animProgress = remember { Animatable(0f) }

    LaunchedEffect(show) {
        if (show) {
            expanded = false
            dragOffsetPx = 0f
            visibleState.value = true
            sheetShown = true
            if (motionEnabled) {
                animProgress.animateTo(
                    targetValue = 1f,
                    animationSpec = spring(
                        dampingRatio = 0.88f,
                        stiffness = Spring.StiffnessMediumLow,
                    ),
                )
            } else {
                animProgress.snapTo(1f)
            }
        } else if (visibleState.value) {
            if (motionEnabled) {
                animProgress.animateTo(
                    targetValue = 0f,
                    animationSpec = tween(durationMillis = 200),
                )
            } else {
                animProgress.snapTo(0f)
            }
            sheetShown = false
            visibleState.value = false
            dragOffsetPx = 0f
            expanded = false
        }
    }

    MiuixPopupUtils.DialogLayout(
        visible = visibleState,
        enterTransition = fadeIn(animationSpec = snap()),
        exitTransition = fadeOut(animationSpec = snap()),
        enableWindowDim = false,
        enableAutoLargeScreen = false,
        dimEnterTransition = null,
        dimExitTransition = null,
        dimAlpha = null,
        onDismissFinished = null,
        renderInRootScaffold = true,
    ) {
        if (!visibleState.value && !sheetShown) return@DialogLayout

        BackHandler(enabled = show) {
            if (onBackPress != null) {
                onBackPress()
            } else {
                onDismissRequest()
            }
        }

        val dismissThresholdPx = with(density) { 110.dp.toPx() }
        val expandThresholdPx = with(density) { 56.dp.toPx() }
        val fullProgress = animProgress.value
        val dragFractionPreview = (dragOffsetPx / 1200f).coerceIn(0f, 1f)
        val scrimAlpha = ((if (palette.isDark) 0.62f else 0.40f) * fullProgress * (1f - dragFractionPreview * 0.7f))
            .coerceIn(0f, 0.65f)

        Box(modifier = Modifier.fillMaxSize()) {
            // 全屏柔和遮罩（覆盖状态栏与导航栏，点击空白区域请求关闭）。
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = scrimAlpha))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onDismissRequest,
                    ),
            )

            // 安全区内布局面板：软键盘弹起时严格停留在状态栏下方、键盘上方，绝不遮挡顶部时钟。
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .padding(top = 8.dp)
                    .imePadding(),
            ) {
                val totalHeight = maxHeight
                val totalHeightPx = with(density) { totalHeight.toPx() }
                val progress = animProgress.value

                val sheetFraction by animateFloatAsState(
                    targetValue = when (size) {
                        FeedSheetSize.HALF -> 0.80f
                        FeedSheetSize.LARGE -> if (expanded) 0.96f else 0.85f
                    },
                    animationSpec = if (motionEnabled) {
                        spring(dampingRatio = 0.88f, stiffness = Spring.StiffnessMediumLow)
                    } else {
                        snap()
                    },
                    label = "sheetHeightFraction",
                )
                val targetMaxHeight = totalHeight * sheetFraction
                val baseOffsetPx = ((1f - progress) * totalHeightPx).coerceAtLeast(0f)
                val currentOffsetPx = (baseOffsetPx + dragOffsetPx.coerceAtLeast(0f)).roundToInt()

                val sheetShape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
                val settleBack: () -> Unit = {
                    scope.launch {
                        val start = dragOffsetPx
                        if (motionEnabled && start != 0f) {
                            val anim = Animatable(start)
                            anim.animateTo(
                                targetValue = 0f,
                                animationSpec = spring(dampingRatio = 0.86f, stiffness = Spring.StiffnessMedium),
                            ) {
                                dragOffsetPx = value
                            }
                        } else {
                            dragOffsetPx = 0f
                        }
                    }
                }

                // 面板主体。
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .offset { IntOffset(0, currentOffsetPx) }
                        .shadow(
                            elevation = if (palette.isDark) 0.dp else 18.dp,
                            shape = sheetShape,
                            ambientColor = Color.Black.copy(alpha = 0.14f),
                            spotColor = Color.Black.copy(alpha = 0.18f),
                        )
                        .clip(sheetShape)
                        .background(palette.surfaceCard)
                        .then(
                            if (palette.isDark) {
                                Modifier.border(0.75.dp, Color(0x26FFFFFF), sheetShape)
                            } else {
                                Modifier
                            },
                        )
                        .then(
                            if (size == FeedSheetSize.LARGE) {
                                Modifier.height(targetMaxHeight)
                            } else {
                                Modifier.heightIn(max = targetMaxHeight)
                            },
                        )
                        // 阻止点击面板内容穿透到遮罩。
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {},
                        )
                        .navigationBarsPadding(),
                ) {
                    // 居中拖动指示条（可下滑关闭，大型面板可上滑展开/下滑收起）。
                    var accumulatedDrag by remember { mutableFloatStateOf(0f) }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(26.dp)
                            .semantics { contentDescription = if (size == FeedSheetSize.LARGE) "拖动调整面板高度或关闭" else "向下拖动关闭面板" }
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                enabled = size == FeedSheetSize.LARGE,
                            ) { expanded = !expanded }
                            .pointerInput(size, expanded) {
                                detectVerticalDragGestures(
                                    onDragStart = { accumulatedDrag = 0f },
                                    onVerticalDrag = { _, dragAmount ->
                                        accumulatedDrag += dragAmount
                                        if (accumulatedDrag > 0f) {
                                            dragOffsetPx = if (size == FeedSheetSize.LARGE && expanded) {
                                                (accumulatedDrag * 0.35f).coerceAtLeast(0f)
                                            } else {
                                                accumulatedDrag
                                            }
                                        }
                                    },
                                    onDragEnd = {
                                        when {
                                            size == FeedSheetSize.LARGE && !expanded && accumulatedDrag < -expandThresholdPx -> {
                                                expanded = true
                                                dragOffsetPx = 0f
                                            }
                                            size == FeedSheetSize.LARGE && expanded && accumulatedDrag > expandThresholdPx -> {
                                                expanded = false
                                                settleBack()
                                            }
                                            dragOffsetPx > dismissThresholdPx -> {
                                                onDismissRequest()
                                                settleBack()
                                            }
                                            else -> settleBack()
                                        }
                                        accumulatedDrag = 0f
                                    },
                                    onDragCancel = {
                                        accumulatedDrag = 0f
                                        settleBack()
                                    },
                                )
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            modifier = Modifier
                                .width(38.dp)
                                .height(4.dp)
                                .clip(CircleShape)
                                .background(palette.textSecondary.copy(alpha = if (palette.isDark) 0.38f else 0.28f)),
                        )
                    }

                    content(expanded) { expanded = !expanded }
                }

                // 面板内轻提示（避开底部固定操作按钮与导航条，不拦截点击）。
                if (toastEvent != null && onConsumeToast != null) {
                    FeedToastPill(
                        event = toastEvent,
                        onConsumed = onConsumeToast,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .navigationBarsPadding()
                            .padding(start = 20.dp, end = 20.dp, bottom = toastBottomPadding),
                    )
                }
            }
        }
    }
}

/**
 * 面板内部子视图切换过渡（短距离水平滑动，遵守系统减少动态效果设置）。
 */
@Composable
internal fun <T> FeedSheetViewTransition(
    targetState: T,
    depthOf: (T) -> Int,
    modifier: Modifier = Modifier,
    content: @Composable (T) -> Unit,
) {
    val motionEnabled = BandBoxTheme.motion.enabled
    AnimatedContent(
        targetState = targetState,
        modifier = modifier,
        transitionSpec = {
            if (!motionEnabled) {
                fadeIn(snap()) togetherWith fadeOut(snap())
            } else {
                val forward = depthOf(targetState) >= depthOf(initialState)
                val slideIn = slideInHorizontally(
                    animationSpec = tween(durationMillis = 220),
                ) { fullWidth -> if (forward) fullWidth / 4 else -fullWidth / 4 }
                val slideOut = slideOutHorizontally(
                    animationSpec = tween(durationMillis = 200),
                ) { fullWidth -> if (forward) -fullWidth / 5 else fullWidth / 5 }
                (slideIn + fadeIn(tween(200))) togetherWith (slideOut + fadeOut(tween(140)))
            }
        },
        label = "feedSheetInnerNav",
    ) { state ->
        content(state)
    }
}

/**
 * 面板标准标题栏：可选返回键、20sp 半粗标题、可选数量弱化文本、可选右侧文字操作与关闭按钮。
 */
@Composable
internal fun FeedSheetHeader(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    onClose: (() -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    val palette = BandBoxTheme.palette
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(
                start = if (onBack != null) 8.dp else 20.dp,
                end = if (onClose != null) 8.dp else 20.dp,
                top = 2.dp,
                bottom = 8.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .clickable(role = Role.Button, onClick = onBack)
                    .semantics { contentDescription = "返回" },
                contentAlignment = Alignment.Center,
            ) {
                BandBoxIcon(
                    icon = BandBoxIcons.ChevronLeft,
                    contentDescription = null,
                    modifier = Modifier.size(22.dp),
                    tint = palette.textPrimary,
                )
            }
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 6.dp),
        ) {
            Text(
                text = title,
                style = BandBoxTheme.typography.topBarTitle.copy(
                    fontSize = 20.sp,
                    lineHeight = 26.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = palette.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = BandBoxTheme.typography.bodySecondary.copy(fontSize = 12.5.sp),
                    color = palette.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (trailing != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                content = trailing,
            )
        }
        if (onClose != null) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .clickable(role = Role.Button, onClick = onClose)
                    .semantics { contentDescription = "关闭" },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(palette.surfaceSubtle),
                    contentAlignment = Alignment.Center,
                ) {
                    BandBoxIcon(
                        icon = BandBoxIcons.Close,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = palette.textSecondary,
                    )
                }
            }
        }
    }
}

/**
 * 轻量悬浮提示条（不中断操作、自动消失）。
 */
@Composable
internal fun FeedToastPill(
    event: FeedToastEvent,
    onConsumed: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = BandBoxTheme.palette
    val motionEnabled = BandBoxTheme.motion.enabled
    var visible by remember(event.id) { mutableStateOf(false) }

    LaunchedEffect(event.id) {
        visible = true
        delay(if (event.isError) 2800L else 2000L)
        visible = false
        delay(if (motionEnabled) 220L else 0L)
        onConsumed(event.id)
    }

    val alpha by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = if (motionEnabled) tween(180) else snap(),
        label = "toastAlpha",
    )
    val offsetY by animateDpAsState(
        targetValue = if (visible) 0.dp else 10.dp,
        animationSpec = if (motionEnabled) tween(180) else snap(),
        label = "toastOffsetY",
    )

    if (alpha <= 0.01f) return
    val bg = when {
        event.isError -> if (palette.isDark) Color(0xFF4A1D22) else Color(0xFF2B1A1C)
        palette.isDark -> Color(0xFF2F333C)
        else -> Color(0xFF1F2329)
    }
    Row(
        modifier = modifier
            .offset(y = offsetY)
            .shadow(
                elevation = 8.dp,
                shape = RoundedCornerShape(999.dp),
                ambientColor = Color.Black.copy(alpha = 0.18f * alpha),
                spotColor = Color.Black.copy(alpha = 0.22f * alpha),
            )
            .clip(RoundedCornerShape(999.dp))
            .background(bg.copy(alpha = 0.94f * alpha))
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        BandBoxIcon(
            icon = if (event.isError) BandBoxIcons.Error else BandBoxIcons.Ok,
            contentDescription = null,
            modifier = Modifier.size(16.dp),
            tint = (if (event.isError) Color(0xFFFF8A8A) else Color(0xFF5CE1A8)).copy(alpha = alpha),
        )
        Text(
            text = event.message,
            style = BandBoxTheme.typography.bodySecondary.copy(
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
            ),
            color = Color.White.copy(alpha = alpha),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
