package com.lkjhg.bandbox.ui

import androidx.compose.runtime.MonotonicFrameClock
import com.lkjhg.bandbox.ui.motion.NavLayerRole
import com.lkjhg.bandbox.ui.motion.NavTransitionKind
import com.lkjhg.bandbox.ui.theme.BandBoxMotion
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 纯 JVM 单测：导航状态机（[Navigator]）的预见式返回手势。
 *
 * 守住三条不变量：
 * 1. 系统手势与应用自己识别的边缘滑动画的是同一套几何；
 * 2. 谁先开始谁驱动，另一条路径让位，不会叠出两套过渡；
 * 3. 应用手势提交后，系统随后补发的返回不会出第二次栈。
 */
class NavigatorTest {

    private val eps = 1e-5f

    private fun navigator(motion: BandBoxMotion = BandBoxMotion()): Navigator =
        Navigator(Routes.HOME, motion, TestScope())

    /** 动画不推进的 scope（launch 出来的协程直接是 cancelled）：停在过渡起点，便于检查叠放顺序。 */
    private fun frozenNavigator(
        startRoute: String = Routes.HOME,
        motion: BandBoxMotion = BandBoxMotion(),
    ): Navigator = Navigator(startRoute, motion, CoroutineScope(Job().apply { cancel() }))

    @Test
    fun `切 Tab 时新页在上层并与旧页同速平移`() {
        val nav = frozenNavigator()

        nav.selectTab(Routes.FEEDS)

        assertEquals(NavTransitionKind.TAB, nav.kind)
        assertEquals(Routes.HOME, nav.fromRoute)
        assertEquals(Routes.FEEDS, nav.toRoute)
        // 新页（上层）从一侧滑入，旧页（下层）同时滑出；不做整页淡出。
        assertEquals(
            listOf(
                NavLayer(Routes.HOME, NavLayerRole.LOWER),
                NavLayer(Routes.FEEDS, NavLayerRole.UPPER),
            ),
            nav.layers,
        )
        // 两端都是 Tab 页：底栏盖在最上面保持不动。
        assertTrue(nav.barVisible)
        assertEquals(Routes.FEEDS, nav.barRoute)
        assertNull(nav.barRole)
    }

    @Test
    fun `切到更靠右的 Tab 时界面往左平移`() {
        val nav = frozenNavigator(Routes.HOME)

        nav.selectTab(Routes.TRANSFER)

        assertEquals(-1f, nav.direction, eps)
        // 起点：新页整页停在右侧屏外，旧页原位。
        assertEquals(1f, nav.poseOf(NavLayerRole.UPPER).translationX, eps)
        assertEquals(0f, nav.poseOf(NavLayerRole.LOWER).translationX, eps)
    }

    @Test
    fun `切到更靠左的 Tab 时界面往右平移`() {
        val nav = frozenNavigator(Routes.TRANSFER)

        nav.selectTab(Routes.HOME)

        assertEquals(1f, nav.direction, eps)
        // 起点：新页整页停在左侧屏外，旧页原位。
        assertEquals(-1f, nav.poseOf(NavLayerRole.UPPER).translationX, eps)
        assertEquals(0f, nav.poseOf(NavLayerRole.LOWER).translationX, eps)
    }

    @Test
    fun `Tab 切换的平移方向只看底栏次序`() {
        // 跨多个 Tab 与相邻 Tab 同向：首页 → 设置往左，设置 → 首页往右。
        assertEquals(-1f, frozenNavigator(Routes.HOME).apply { selectTab(Routes.SETTINGS) }.direction, eps)
        assertEquals(1f, frozenNavigator(Routes.SETTINGS).apply { selectTab(Routes.HOME) }.direction, eps)
        // 从详情页直接切换 Tab：起点没有左右次序，按往左处理。
        val fromDetail = frozenNavigator().apply {
            navigate(Routes.DIAGNOSTICS)
            selectTab(Routes.TRANSFER)
        }
        assertEquals(-1f, fromDetail.direction, eps)
    }

    @Test
    fun `切 Tab 动画结束后只留下新页`() {
        val nav = navigator()

        nav.selectTab(Routes.TRANSFER)

        assertNull(nav.kind)
        assertNull(nav.fromRoute)
        assertEquals(Routes.TRANSFER, nav.toRoute)
        assertEquals(listOf(NavLayer(Routes.TRANSFER, NavLayerRole.LOWER)), nav.layers)
        assertEquals(1f, nav.direction, eps)
    }

    @Test
    fun `从详情页切 Tab 时底栏也固定在最上面`() {
        val nav = frozenNavigator()
        nav.navigate(Routes.DIAGNOSTICS)

        nav.selectTab(Routes.FEEDS)

        assertEquals(NavTransitionKind.TAB, nav.kind)
        assertEquals(
            listOf(
                NavLayer(Routes.DIAGNOSTICS, NavLayerRole.LOWER),
                NavLayer(Routes.FEEDS, NavLayerRole.UPPER),
            ),
            nav.layers,
        )
        // Tab 切换不参与底栏的夹层 / 跟随几何。
        assertNull(nav.barRole)
        assertTrue(nav.barVisible)
    }

    @Test
    fun `系统手势建立 POP 过渡并跟手`() {
        val nav = navigator()
        nav.navigate(Routes.DIAGNOSTICS)

        nav.onBackEvent(progress = 0.4f, swipeEdge = Navigator.EDGE_LEFT)

        assertEquals(NavTransitionKind.POP, nav.kind)
        assertEquals(Routes.DIAGNOSTICS, nav.fromRoute)
        assertEquals(Routes.HOME, nav.toRoute)
        assertEquals(0.4f, nav.progress.floatValue, eps)
        assertEquals(
            listOf(
                NavLayer(Routes.HOME, NavLayerRole.LOWER),
                NavLayer(Routes.DIAGNOSTICS, NavLayerRole.UPPER),
            ),
            nav.layers,
        )
    }

    @Test
    fun `应用手势与系统手势画同一套几何`() {
        val system = navigator().apply {
            navigate(Routes.DIAGNOSTICS)
            onBackEvent(progress = 0.5f, swipeEdge = Navigator.EDGE_LEFT)
        }
        val app = navigator().apply {
            navigate(Routes.DIAGNOSTICS)
            assertTrue(onAppBackEvent(progress = 0f, swipeEdge = Navigator.EDGE_LEFT))
            assertTrue(onAppBackEvent(progress = 0.5f, swipeEdge = Navigator.EDGE_LEFT))
        }

        assertEquals(system.kind, app.kind)
        for (role in NavLayerRole.entries) {
            assertEquals("role=$role", system.poseOf(role), app.poseOf(role))
        }
    }

    @Test
    fun `系统手势驱动时应用手势让位`() {
        val nav = navigator()
        nav.navigate(Routes.DIAGNOSTICS)
        nav.onBackEvent(progress = 0.2f, swipeEdge = Navigator.EDGE_LEFT)

        assertFalse(nav.onAppBackEvent(progress = 0.9f, swipeEdge = Navigator.EDGE_LEFT))
        assertEquals(0.2f, nav.progress.floatValue, eps)
    }

    @Test
    fun `应用手势驱动时系统事件不抢`() {
        val nav = navigator()
        nav.navigate(Routes.DIAGNOSTICS)
        nav.onAppBackEvent(progress = 0.3f, swipeEdge = Navigator.EDGE_LEFT)

        nav.onBackEvent(progress = 0.9f, swipeEdge = Navigator.EDGE_LEFT)

        assertEquals(0.3f, nav.progress.floatValue, eps)
    }

    @Test
    fun `应用手势提交后系统补发的返回不出第二次栈`() {
        val nav = navigator()
        nav.navigate(Routes.DIAGNOSTICS)
        nav.onAppBackEvent(progress = 0.6f, swipeEdge = Navigator.EDGE_LEFT)

        nav.onAppBackEnd(commit = true)
        assertEquals(Routes.HOME, nav.current)

        // 部分 ROM 在松手时才补发一次返回键 / onBackInvoked。
        nav.onBackEvent(progress = 0f, swipeEdge = Navigator.EDGE_UNKNOWN)
        nav.onBackCommitted()

        assertEquals(Routes.HOME, nav.current)
        assertFalse(nav.canGoBack)
    }

    @Test
    fun `应用手势取消时栈不动`() {
        val nav = navigator()
        nav.navigate(Routes.DIAGNOSTICS)
        nav.onAppBackEvent(progress = 0.4f, swipeEdge = Navigator.EDGE_LEFT)

        nav.onAppBackEnd(commit = false)

        assertEquals(Routes.DIAGNOSTICS, nav.current)
        assertTrue(nav.canGoBack)
    }

    @Test
    fun `系统提交落在应用手势上时只出一次栈`() {
        val nav = navigator()
        nav.navigate(Routes.DIAGNOSTICS)
        nav.onAppBackEvent(progress = 0.4f, swipeEdge = Navigator.EDGE_LEFT)

        nav.onBackCommitted()
        nav.onAppBackEnd(commit = true)

        assertEquals(Routes.HOME, nav.current)
        assertFalse(nav.canGoBack)
    }

    @Test
    fun `起点事件没有边缘信息时由进度事件校正方向`() {
        val nav = navigator()
        nav.navigate(Routes.DIAGNOSTICS)

        nav.onBackEvent(progress = 0f, swipeEdge = Navigator.EDGE_UNKNOWN)
        assertEquals(1f, nav.direction, eps)

        nav.onBackEvent(progress = 0.2f, swipeEdge = Navigator.EDGE_RIGHT)
        assertEquals(-1f, nav.direction, eps)
    }

    @Test
    fun `栈底与关闭动画时都不预览`() {
        val root = navigator()
        assertFalse(root.onAppBackEvent(progress = 0.5f, swipeEdge = Navigator.EDGE_LEFT))

        val reduced = navigator(BandBoxMotion(enabled = false)).apply { navigate(Routes.DIAGNOSTICS) }
        assertFalse(reduced.onAppBackEvent(progress = 0.5f, swipeEdge = Navigator.EDGE_LEFT))
        assertNull(reduced.kind)
        assertFalse(reduced.barVisible)
        reduced.goBack()
        assertTrue(reduced.barVisible)
    }

    @Test
    fun `首页快捷入口推入传输页仍保留固定底栏`() {
        val nav = frozenNavigator()
        nav.navigate(Routes.TRANSFER)
        assertTrue(nav.barVisible)
        assertEquals(Routes.TRANSFER, nav.barRoute)
        assertNull(nav.barRole)
        nav.goBack()
        assertTrue(nav.barVisible)
        assertEquals(Routes.HOME, nav.barRoute)
        assertNull(nav.barRole)
    }

    @Test
    fun `从 Tab 推入详情页的第一帧就移除底栏并持续到落定`() {
        for ((tab, detail) in listOf(
            Routes.HOME to Routes.CLIPBOARD,
            Routes.TRANSFER to Routes.LYRICS,
            Routes.SETTINGS to Routes.DIAGNOSTICS,
        )) {
            val nav = frozenNavigator(tab)
            assertTrue(nav.barVisible)
            nav.navigate(detail)
            assertEquals(NavTransitionKind.PUSH, nav.kind)
            for (p in listOf(0f, 0.5f, 1f)) {
                nav.progress.floatValue = p
                assertFalse("$tab → $detail, progress=$p", nav.barVisible)
                assertNull(nav.barRole)
            }
        }
    }

    @Test
    fun `从非首页 Tab 推入详情页时保留原页面层和 Tab 选择`() {
        val nav = frozenNavigator(Routes.TRANSFER)

        nav.navigate(Routes.LYRICS)

        assertEquals(NavTransitionKind.PUSH, nav.kind)
        assertFalse(nav.barVisible)
        assertEquals(Routes.TRANSFER, nav.barRoute)
        assertEquals(
            listOf(
                NavLayer(Routes.TRANSFER, NavLayerRole.LOWER),
                NavLayer(Routes.LYRICS, NavLayerRole.UPPER),
            ),
            nav.layers,
        )
    }

    @Test
    fun `退出详情页途中快速进入另一详情页不会乱栈且无重复层`() {
        val nav = frozenNavigator(Routes.TRANSFER)
        nav.navigate(Routes.LYRICS)

        nav.goBack()
        assertEquals(Routes.TRANSFER, nav.current)
        assertEquals(NavTransitionKind.POP, nav.kind)
        assertTrue(nav.barVisible)
        assertEquals(NavLayerRole.LOWER, nav.barRole)

        nav.navigate(Routes.OTP)
        assertEquals(Routes.OTP, nav.current)
        assertTrue(nav.canGoBack)
        assertEquals(NavTransitionKind.PUSH, nav.kind)
        assertFalse(nav.barVisible)
        assertNull(nav.barRole)
        assertEquals(Routes.TRANSFER, nav.barRoute)
        assertEquals(
            listOf(
                NavLayer(Routes.TRANSFER, NavLayerRole.LOWER),
                NavLayer(Routes.OTP, NavLayerRole.UPPER),
            ),
            nav.layers,
        )
    }

    @Test
    fun `返回预览露出原 Tab 底栏，取消后详情页不残留底栏`() {
        val nav = Navigator(Routes.SETTINGS, BandBoxMotion(), TestScope())
        nav.navigate(Routes.DIAGNOSTICS)
        assertFalse(nav.barVisible)
        nav.onBackEvent(0.4f, Navigator.EDGE_RIGHT)
        assertTrue(nav.barVisible)
        assertEquals(NavLayerRole.LOWER, nav.barRole)
        assertEquals(Routes.SETTINGS, nav.barRoute)
        nav.onBackCancelled()
        assertFalse(nav.barVisible)
        nav.goBack()
        assertTrue(nav.barVisible)
        assertEquals(Routes.SETTINGS, nav.barRoute)
        assertNull(nav.barRole)
    }

    @Test
    fun `应用手势退出后立即进入新详情页不吞掉新页的返回`() {
        val nav = navigator()
        nav.navigate(Routes.CLIPBOARD)
        nav.onAppBackEvent(progress = 0.6f, swipeEdge = Navigator.EDGE_LEFT)
        nav.onAppBackEnd(commit = true)
        assertEquals(Routes.HOME, nav.current)

        nav.navigate(Routes.REMOTE)
        assertEquals(Routes.REMOTE, nav.current)

        nav.onBackCommitted()
        assertEquals(Routes.HOME, nav.current)
        assertFalse(nav.canGoBack)
    }

    @Test
    fun `非有限手势进度被安全归一化`() {
        val nav = navigator()
        nav.navigate(Routes.CLIPBOARD)

        nav.onAppBackEvent(progress = Float.NaN, swipeEdge = Navigator.EDGE_LEFT)
        assertEquals(0f, nav.progress.floatValue, eps)

        nav.onBackEvent(progress = Float.POSITIVE_INFINITY, swipeEdge = Navigator.EDGE_LEFT)
        assertEquals(0f, nav.progress.floatValue, eps)
    }

    /** 让 `animate` 有帧时钟可用：每次取帧把时间往前推一帧，动画同步跑完。 */
    private object TestFrameClock : MonotonicFrameClock {
        private var time = 0L
        override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R {
            time += 16_000_000L
            return onFrame(time)
        }
    }

    private class TestScope : CoroutineScope {
        override val coroutineContext = Job() + Dispatchers.Unconfined + TestFrameClock
    }
}
