package com.lkjhg.bandbox.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.lkjhg.bandbox.ui.backup.BackupScreen
import com.lkjhg.bandbox.ui.clipboard.ClipboardScreen
import com.lkjhg.bandbox.ui.components.BandBoxBottomBar
import com.lkjhg.bandbox.ui.diagnostics.DiagnosticsScreen
import com.lkjhg.bandbox.ui.feeds.FeedsScreen
import com.lkjhg.bandbox.ui.home.HomeScreen
import com.lkjhg.bandbox.ui.remote.RemoteScreen
import com.lkjhg.bandbox.ui.settings.SettingsScreen
import com.lkjhg.bandbox.ui.theme.BandBoxAppTheme
import com.lkjhg.bandbox.ui.theme.BandBoxMotion
import com.lkjhg.bandbox.ui.theme.BandBoxTheme
import com.lkjhg.bandbox.ui.transfer.TransferHubScreen
import com.lkjhg.bandbox.feature.lyrics.LyricsScreen
import com.lkjhg.bandbox.feature.note.NoteScreen
import com.lkjhg.bandbox.feature.otp.OtpScreen
import com.lkjhg.bandbox.feature.qr.QrScreen

/** Tab 切换入场缩放起点：0.98 = 轻微放大到位，避免明显弹动感。 */
private const val TAB_ENTER_SCALE = 0.98f

/** 导航方向：决定 [AnimatedContent] 的进出方向。 */
private enum class NavDirection { PUSH, POP, TAB }

/**
 * 按方向生成页面切换动画（时长见 [BandBoxMotion]）：
 * - PUSH：新页从右侧滑入 + 淡入，旧页向左滑出 1/3 + 淡出；
 * - POP：新页从左侧滑入 + 淡入，旧页向右滑出 1/3 + 淡出；
 * - TAB：新页淡入 + 0.98 缩放，旧页淡出。
 *
 * [BandBoxMotion.enabled] 为 false（系统关闭动画）时退化为无动画。
 */
private fun contentTransform(direction: NavDirection, motion: BandBoxMotion): ContentTransform {
    if (!motion.enabled) return EnterTransition.None togetherWith ExitTransition.None
    return when (direction) {
        NavDirection.PUSH ->
            (slideInHorizontally(tween(motion.pageEnter, easing = motion.easing)) { it } +
                fadeIn(tween(motion.fadeEnter, easing = motion.easing))) togetherWith
                (slideOutHorizontally(tween(motion.pageExit, easing = motion.easing)) { -it / 3 } +
                    fadeOut(tween(motion.fadeExit, easing = motion.easing)))

        NavDirection.POP ->
            (slideInHorizontally(tween(motion.pageEnter, easing = motion.easing)) { -it } +
                fadeIn(tween(motion.fadeEnter, easing = motion.easing))) togetherWith
                (slideOutHorizontally(tween(motion.pageExit, easing = motion.easing)) { it / 3 } +
                    fadeOut(tween(motion.fadeExit, easing = motion.easing)))

        NavDirection.TAB ->
            (fadeIn(tween(motion.fadeEnter, easing = motion.easing)) +
                scaleIn(tween(motion.tabScale, easing = motion.easing), initialScale = TAB_ENTER_SCALE)) togetherWith
                fadeOut(tween(motion.fadeExit, easing = motion.easing))
    }
}

/**
 * 应用导航壳：route 字符串状态机 + 底部 Tab + BackHandler。
 *
 * 动效约定：页面 push/pop 走 [AnimatedContent]（见 [contentTransform]），
 * Tab 切换走淡入 + 轻缩放；底栏用 [AnimatedVisibility] 收起/展开。
 * 首次组合不播动画（[AnimatedContent] 默认行为）。
 *
 * @param startRoute 调试直达路由（仅 debug 生效），空则回首页。
 */
@Composable
fun BandBoxApp(startRoute: String? = null) {
    BandBoxAppTheme {
        val palette = BandBoxTheme.palette
        val motion = BandBoxTheme.motion
        val stack = remember { mutableStateListOf(startRoute ?: Routes.HOME) }
        var direction by remember { mutableStateOf(NavDirection.TAB) }
        val current = stack.last()
        val isTab = Routes.isBottomTab(current)
        // 供 transitionSpec 读取：与 targetState 同一次重组更新，保证方向已是新值。
        val navDir = direction

        fun navigate(route: String) {
            direction = NavDirection.PUSH
            stack.add(route)
        }

        fun goBack() {
            if (stack.size > 1) {
                direction = NavDirection.POP
                stack.removeAt(stack.lastIndex)
            }
        }

        fun selectTab(route: String) {
            direction = NavDirection.TAB
            stack.clear()
            stack.add(route)
        }

        BackHandler(enabled = stack.size > 1) { goBack() }

        // 底栏收起/展开：仅在 Tab 页可见。用 expand/shrinkVertically 让高度随动画逐帧变化，
        // Scaffold 的 innerPadding 才能平滑跟随，避免淡入淡出（不改布局）造成的整页跳变。
        val barEnter: EnterTransition =
            if (motion.enabled) {
                fadeIn(tween(motion.fadeEnter, easing = motion.easing)) +
                    expandVertically(
                        animationSpec = tween(motion.pageExit, easing = motion.easing),
                        expandFrom = Alignment.Bottom,
                    )
            } else {
                EnterTransition.None
            }
        val barExit: ExitTransition =
            if (motion.enabled) {
                fadeOut(tween(motion.fadeExit, easing = motion.easing)) +
                    shrinkVertically(
                        animationSpec = tween(motion.pageExit, easing = motion.easing),
                        shrinkTowards = Alignment.Bottom,
                    )
            } else {
                ExitTransition.None
            }

        // 底栏容器的底色：Tab 页与底栏同为 surfaceCard，非 Tab 页回到页面底色，
        // 保证导航栏 Insets 那条区域在收起前后都无突变。
        val barContainerColor by animateColorAsState(
            targetValue = if (isTab) palette.surfaceCard else palette.background,
            animationSpec = tween(
                durationMillis = if (motion.enabled) motion.fadeEnter else 0,
                easing = motion.easing,
            ),
            label = "barContainerColor",
        )

        Scaffold(
            containerColor = palette.background,
            bottomBar = {
                // 导航栏 Insets 放外层：收起后仍保留 nav 高度，innerPadding 全程连续。
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(barContainerColor)
                        .navigationBarsPadding(),
                ) {
                    AnimatedVisibility(visible = isTab, enter = barEnter, exit = barExit) {
                        BandBoxBottomBar(
                            tabs = Routes.bottomTabItems,
                            currentRoute = current,
                            onSelect = { route -> selectTab(route) },
                        )
                    }
                }
            },
        ) { innerPadding ->
            AnimatedContent(
                targetState = current,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                transitionSpec = { contentTransform(navDir, motion) },
            ) { route ->
                when (route) {
                    Routes.HOME -> HomeScreen(onNavigate = { navigate(it) })
                    Routes.TRANSFER -> TransferHubScreen(onNavigate = { navigate(it) })
                    Routes.FEEDS -> FeedsScreen()
                    Routes.DIAGNOSTICS -> DiagnosticsScreen(onBack = { goBack() })
                    Routes.SETTINGS -> SettingsScreen(onBack = { goBack() })
                    Routes.LYRICS -> LyricsScreen(onBack = { goBack() })
                    Routes.OTP -> OtpScreen(onBack = { goBack() })
                    Routes.QR -> QrScreen(onBack = { goBack() })
                    Routes.NOTE -> NoteScreen(onBack = { goBack() })
                    Routes.CLIPBOARD -> ClipboardScreen(onBack = { goBack() })
                    Routes.BACKUP -> BackupScreen(onBack = { goBack() })
                    Routes.REMOTE -> RemoteScreen(onBack = { goBack() })
                    else -> HomeScreen(onNavigate = { navigate(it) })
                }
            }
        }
    }
}
