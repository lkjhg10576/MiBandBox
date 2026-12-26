package com.lkjhg.bandbox.ui

import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import com.lkjhg.bandbox.ui.motion.LayerPose
import com.lkjhg.bandbox.ui.motion.NavLayerRole
import com.lkjhg.bandbox.ui.motion.NavTransitionKind
import com.lkjhg.bandbox.ui.motion.PageMotion
import com.lkjhg.bandbox.ui.theme.BandBoxMotion
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** 过渡中的某一层：哪条路由、扮演什么角色。 */
data class NavLayer(val route: String, val role: NavLayerRole)

/** 预见式返回手势由谁驱动：系统返回手势 / 应用自己识别的边缘滑动。 */
private enum class BackGestureSource { SYSTEM, APP }

/**
 * 导航状态机：route 栈 + 一次只进行一个的页面过渡。
 *
 * 与旧实现（`AnimatedContent` + 闭包捕获方向的 `transitionSpec`）的区别：
 * - 过渡种类写在这里的状态里（[kind]），页面几何统一由 [PageMotion.pose] 按进度算，
 *   不依赖 Compose 何时、用哪个闭包实例去求值 transitionSpec，所以方向不会过期；
 * - 进度 [progress] 是线性量：按钮 / 返回键触发的过渡由时间缓动推进，
 *   预见式返回手势则直接写手指进度，两条路径画出来的是同一套几何；
 * - 手势期间栈不动：提交时才出栈，取消后逻辑状态原样不动。
 *
 * 预见式返回有两条驱动路径，画的是同一套几何：
 * - **系统手势**（[onBackEvent]）：平台把手指进度交给应用；
 * - **应用自己识别的边缘滑动**（[onAppBackEvent]）：平台不交付进度时（部分 ROM 只在松手时
 *   补发一次返回，或起点事件是空的），由页面收到的触摸事件驱动。
 *
 * 系统手势在驱动时应用手势让位；应用手势提交后，系统随后补发的返回由 [systemBackMuted] 吞掉，
 * 不会出两次栈。
 *
 * 任何新的导航请求都会先 [interrupt] 掉进行中的过渡（直接落到它的终点），
 * 所以快速连点不会叠出半截的过渡，也不会丢点击。
 */
@Stable
class Navigator(
    startRoute: String,
    private val motion: BandBoxMotion,
    private val scope: CoroutineScope,
) {
    private val stack: SnapshotStateList<String> = mutableStateListOf(startRoute)

    /** 逻辑当前页（栈顶）。底栏选中项以它为准。 */
    val current: String get() = stack.last()

    /** 是否还有上级页可退；false 时系统返回直接交给系统（回桌面）。 */
    val canGoBack: Boolean get() = stack.size > 1

    /** 过渡起点页；null 表示当前没有过渡。 */
    var fromRoute by mutableStateOf<String?>(null)
        private set

    /** 过渡终点页；空闲时等于 [current]。 */
    var toRoute by mutableStateOf(startRoute)
        private set

    /** 当前过渡种类；空闲时为 null（各层保持原位）。 */
    var kind by mutableStateOf<NavTransitionKind?>(null)
        private set

    /** 位移方向：+1 往右（默认），-1 往左（从右边缘发起的返回手势 / 切到更靠右的 Tab）。 */
    var direction by mutableFloatStateOf(1f)
        private set

    /** [NavTransitionKind.POP_REVERSE] 开始时对应的 POP 进度（手势取消时的拖动量）。 */
    var hold by mutableFloatStateOf(0f)
        private set

    /** 过渡进度 0..1（线性；缓动只作用在它随时间的推进上）。 */
    val progress = mutableFloatStateOf(0f)

    private var job: Job? = null

    /** 进行中的过渡最终会落在哪一页（被打断时直接落到这里）。 */
    private var landing: String = startRoute

    /** 单调递增的过渡代数，防止被取消/被打断的旧动画协程误调 [settle]。 */
    private var transitionToken = 0

    /** 预见式返回手势是否正在拖动（尚未提交 / 取消）。 */
    private var gestureActive = false

    /** 当前手势由谁驱动；null = 没有手势在拖动。 */
    private var gestureSource: BackGestureSource? = null

    /** 应用手势最近一次提交的时间，用来吞掉系统随后补发的返回。 */
    private var appCommittedAt = 0L

    /** 当前需要画出来的层；顺序即叠放顺序，最后一层在最上面。 */
    val layers: List<NavLayer>
        get() {
            val from = fromRoute
            if (from == null || from == toRoute) return listOf(NavLayer(toRoute, NavLayerRole.LOWER))
            return when (kind) {
                // PUSH / TAB：新页在上层。TAB 是两页同速横向平移（旧页同时滑出），不做整页淡出。
                NavTransitionKind.PUSH, NavTransitionKind.TAB ->
                    listOf(NavLayer(from, NavLayerRole.LOWER), NavLayer(toRoute, NavLayerRole.UPPER))
                // POP / POP_REVERSE：当前页在上层滑出，下面那页在下层归位。
                else -> listOf(NavLayer(toRoute, NavLayerRole.LOWER), NavLayer(from, NavLayerRole.UPPER))
            }
        }

    /** 过渡起点是不是 Tab 页（空闲时等于终点）。 */
    private val fromIsTab: Boolean get() = Routes.isBottomTab(fromRoute ?: toRoute)

    /** 过渡终点是不是 Tab 页。 */
    private val toIsTab: Boolean get() = Routes.isBottomTab(toRoute)

    /** 底栏是否需要参与组合：空闲时看当前页是不是 Tab 页；过渡中只要有一端是 Tab 页就要画。 */
    val barVisible: Boolean get() = fromIsTab || toIsTab

    /**
     * 底栏当前应高亮的 Tab 路由：从「传输」「设置」等 Tab 推入详情页时，
     * [current] 已经切到详情路由，这里保持停在来源 Tab，避免指示胶囊误跳回「首页」。
     */
    val barRoute: String
        get() {
            if (Routes.isBottomTab(current)) return current
            val from = fromRoute
            if (from != null && Routes.isBottomTab(from)) return from
            return stack.lastOrNull { Routes.isBottomTab(it) } ?: Routes.HOME
        }

    /**
     * 底栏属于哪一层：
     * - null：盖在最上面、保持不动（空闲，或两端同为 Tab 页 / 同为详情页 / Tab 切换）；
     * - [NavLayerRole.LOWER]：夹在两层之间，跟着下层页一起退场 / 归位，由上层页盖住 / 揭开；
     * - [NavLayerRole.UPPER]：盖在上层页上面，跟着上层页一起滑入（从详情页推入 Tab 页）。
     */
    val barRole: NavLayerRole?
        get() {
            if (fromRoute == null || fromIsTab == toIsTab) return null
            // Tab 切换时底栏直接盖在最上面，不参与页面几何。
            if (kind == NavTransitionKind.TAB) return null
            val push = kind == NavTransitionKind.PUSH
            return if (toIsTab) {
                if (push) NavLayerRole.UPPER else NavLayerRole.LOWER
            } else {
                if (push) NavLayerRole.LOWER else NavLayerRole.UPPER
            }
        }

    /** 某一层在当前进度下的姿态。 */
    fun poseOf(role: NavLayerRole): LayerPose =
        PageMotion.pose(kind, role, progress.floatValue, direction, hold)

    /** 进入下级页。重复导航到当前页直接忽略（不叠栈、不重播动画）。 */
    fun navigate(route: String) {
        if (route == current) return
        interrupt()
        appCommittedAt = 0L
        val from = current
        stack.add(route)
        begin(NavTransitionKind.PUSH, from, route)
        animateTo(1f, motion.page, route)
    }

    /** 返回上级页（页头返回箭头 / 系统返回键 / 不支持预见式返回时的手势）。 */
    fun goBack() {
        if (!canGoBack) return
        interrupt()
        val from = current
        stack.removeAt(stack.lastIndex)
        begin(NavTransitionKind.POP, from, current)
        animateTo(1f, motion.page, current)
    }

    /** 切换底部 Tab：清空栈并以该 Tab 为根。点到当前 Tab 视为无操作。 */
    fun selectTab(route: String) {
        if (route == current) return
        interrupt()
        appCommittedAt = 0L
        val from = current
        stack.clear()
        stack.add(route)
        begin(NavTransitionKind.TAB, from, route, direction = tabDirection(from, route))
        // 横向平移是页面级位移，与 PUSH / POP 用同一套缓动 [BandBoxMotion.emphasized]。
        animateTo(1f, motion.tab, route)
    }

    /**
     * Tab 切换的平移方向（+1 往右 / -1 往左）：按底栏从左到右的次序，
     * 目标 Tab 在当前页右边 → 界面往左平移（新页从右侧滑入），在左边 → 往右平移。
     *
     * 起点不是 Tab 页（详情页推入途中点了底栏）时没有左右可言，按「往左」处理。
     */
    private fun tabDirection(from: String, to: String): Float =
        if (Routes.bottomTabs.indexOf(to) < Routes.bottomTabs.indexOf(from)) 1f else -1f

    /**
     * 系统返回手势事件（起点 / 进度）：第一次事件建立「当前页在上、上级页在下」的过渡，
     * 之后每来一个事件就把进度写成手指进度（页面跟手）。
     *
     * @param swipeEdge 手势从哪条边缘发起；系统没给（起点事件为空 / 按键返回）传 [EDGE_UNKNOWN]，
     *   此时先用默认方向，等第一个带边缘信息的进度事件再校正。
     */
    fun onBackEvent(progress: Float, swipeEdge: Int) {
        // 系统关闭动画时不预览，提交时直接瞬切。
        if (!motion.enabled || !canGoBack) return
        // 应用手势在驱动时不抢：它按页面收到的触摸事件走，比系统事件更跟手。
        if (gestureActive && gestureSource == BackGestureSource.APP) return
        if (!gestureActive) {
            if (systemBackMuted()) return
            startGesture(BackGestureSource.SYSTEM, swipeEdge)
        } else if (swipeEdge == EDGE_LEFT || swipeEdge == EDGE_RIGHT) {
            // 起点事件没给边缘时，用第一个带边缘信息的进度事件校正方向。
            direction = directionOf(swipeEdge)
        }
        this.progress.floatValue = if (progress.isFinite()) progress.coerceIn(0f, 1f) else 0f
    }

    /**
     * 应用自己识别的边缘滑动事件（起点 / 进度），几何与 [onBackEvent] 完全一致。
     *
     * @return 是否接管；false 表示系统手势正在驱动（或当前不能返回），调用方应停止驱动。
     */
    fun onAppBackEvent(progress: Float, swipeEdge: Int): Boolean {
        if (!motion.enabled || !canGoBack) return false
        if (gestureActive && gestureSource == BackGestureSource.SYSTEM) return false
        if (!gestureActive) startGesture(BackGestureSource.APP, swipeEdge)
        this.progress.floatValue = if (progress.isFinite()) progress.coerceIn(0f, 1f) else 0f
        return true
    }

    /** 应用手势结束：commit = 松手确认返回；否则从停下的位置回弹。 */
    fun onAppBackEnd(commit: Boolean) {
        if (!gestureActive || gestureSource != BackGestureSource.APP) return
        if (commit) appCommittedAt = System.currentTimeMillis()
        if (commit) commitGesture() else cancelGesture()
    }

    /** 手势提交：出栈，并把剩下的路程补完。 */
    fun onBackCommitted() {
        if (!canGoBack) return
        if (!gestureActive) {
            // 没有手势在拖动：普通返回键，或系统在手势结束后补发的返回。
            if (systemBackMuted()) return
            goBack()
            return
        }
        commitGesture()
    }

    /** 手势取消：栈不动，把已经拖出去的部分倒放回原位。 */
    fun onBackCancelled() {
        if (!gestureActive) return
        cancelGesture()
    }

    private fun startGesture(source: BackGestureSource, swipeEdge: Int) {
        interrupt()
        gestureActive = true
        gestureSource = source
        begin(
            kind = NavTransitionKind.POP,
            from = current,
            to = stack[stack.lastIndex - 1],
            direction = directionOf(swipeEdge),
        )
    }

    private fun commitGesture() {
        gestureActive = false
        gestureSource = null
        val target = toRoute
        stack.removeAt(stack.lastIndex)
        animateTo(1f, settleDuration(1f - progress.floatValue), target)
    }

    private fun cancelGesture() {
        gestureActive = false
        gestureSource = null
        val stay = fromRoute ?: return
        hold = progress.floatValue
        kind = NavTransitionKind.POP_REVERSE
        progress.floatValue = 0f
        animateTo(1f, settleDuration(hold), stay)
    }

    /** 应用手势刚提交过：系统随后补发的返回（部分 ROM 在松手时才注入返回键）不再重复出栈。 */
    private fun systemBackMuted(): Boolean =
        System.currentTimeMillis() - appCommittedAt < APP_COMMIT_MUTE_MS

    private fun directionOf(swipeEdge: Int): Float = if (swipeEdge == EDGE_RIGHT) -1f else 1f

    /**
     * 打断进行中的过渡：取消动画并直接落到它的终点。
     * 手势若还在进行（手指没抬起就来了别的导航），下一次进度事件会按新的当前页重建过渡。
     */
    private fun interrupt() {
        transitionToken++
        job?.cancel()
        job = null
        gestureActive = false
        gestureSource = null
        settle()
    }

    private fun begin(kind: NavTransitionKind, from: String, to: String, direction: Float = 1f) {
        transitionToken++
        this.kind = kind
        fromRoute = from
        toRoute = to
        this.direction = direction
        hold = 0f
        progress.floatValue = 0f
    }

    private fun animateTo(
        target: Float,
        durationMillis: Int,
        landing: String,
        easing: Easing = motion.emphasized,
    ) {
        val token = ++transitionToken
        job?.cancel()
        this.landing = landing
        if (!motion.enabled || durationMillis <= 0) {
            progress.floatValue = target
            settle()
            return
        }
        job = scope.launch {
            animate(
                initialValue = progress.floatValue,
                targetValue = target,
                animationSpec = tween(durationMillis, easing = easing),
            ) { value, _ ->
                if (token == transitionToken) {
                    progress.floatValue = value
                }
            }
            if (token == transitionToken) {
                settle()
            }
        }
    }

    /** 过渡结束：只留下终点页。 */
    private fun settle() {
        toRoute = landing
        fromRoute = null
        kind = null
        direction = 1f
        hold = 0f
        progress.floatValue = 0f
    }

    /** 收尾动画时长：与剩余路程成正比，太短时抬到下限，避免手一松页面瞬移。 */
    private fun settleDuration(remaining: Float): Int =
        (motion.page * remaining.coerceIn(0f, 1f)).roundToInt().coerceAtLeast(motion.pageSettleMin)

    companion object {
        /** 手势从屏幕左边缘发起（页面往右走）。与 `BackEventCompat.EDGE_LEFT` 一致。 */
        const val EDGE_LEFT = 0

        /** 手势从屏幕右边缘发起（页面往左走）。与 `BackEventCompat.EDGE_RIGHT` 一致。 */
        const val EDGE_RIGHT = 1

        /** 系统没给边缘信息（起点事件为空 / 按键触发的返回）。 */
        const val EDGE_UNKNOWN = -1

        /** 应用手势提交后，系统补发的返回在这个时间窗内不再重复出栈。 */
        private const val APP_COMMIT_MUTE_MS = 400L
    }
}

@Composable
fun rememberNavigator(startRoute: String, motion: BandBoxMotion): Navigator {
    val scope = rememberCoroutineScope()
    return remember(startRoute, motion, scope) { Navigator(startRoute, motion, scope) }
}
