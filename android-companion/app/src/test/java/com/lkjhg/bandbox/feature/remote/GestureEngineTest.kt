package com.lkjhg.bandbox.feature.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [GestureEngine] / [GestureThrottler] 纯 JVM 单测。
 *
 * 覆盖：竖屏五向坐标与时长、横屏换轴、上下 / 左右反转、幅度边界、
 * 统一时长覆盖、非法尺寸、节流窗口。
 */
class GestureEngineTest {

    private val portrait = GestureEngine.DisplayInfo(widthPx = 100, heightPx = 200, rotation = 0)
    private val landscape = GestureEngine.DisplayInfo(widthPx = 200, heightPx = 100, rotation = 1)

    private fun plan(
        action: GestureEngine.GestureAction,
        config: GestureEngine.GestureConfig = GestureEngine.GestureConfig(),
        display: GestureEngine.DisplayInfo = portrait,
    ): GestureEngine.GesturePlan {
        val p = GestureEngine.plan(action, config, display)
        assertNotNull("应算出手势：$action", p)
        return p!!
    }

    @Test
    fun `portrait anchors and durations match spec`() {
        val up = plan(GestureEngine.GestureAction.UP)
        assertEquals(50f, up.startX, 0.01f)
        assertEquals(144f, up.startY, 0.01f)
        assertEquals(50f, up.endX, 0.01f)
        assertEquals(56f, up.endY, 0.01f)
        assertEquals(220L, up.durationMs)

        val down = plan(GestureEngine.GestureAction.DOWN)
        assertEquals(56f, down.startY, 0.01f)
        assertEquals(144f, down.endY, 0.01f)
        assertEquals(220L, down.durationMs)

        val left = plan(GestureEngine.GestureAction.LEFT)
        assertEquals(78f, left.startX, 0.01f)
        assertEquals(100f, left.startY, 0.01f)
        assertEquals(22f, left.endX, 0.01f)
        assertEquals(200L, left.durationMs)

        val right = plan(GestureEngine.GestureAction.RIGHT)
        assertEquals(22f, right.startX, 0.01f)
        assertEquals(78f, right.endX, 0.01f)
        assertEquals(200L, right.durationMs)
    }

    @Test
    fun `tap is screen centre with 50ms`() {
        val tap = plan(GestureEngine.GestureAction.TAP)
        assertEquals(50f, tap.startX, 0.01f)
        assertEquals(100f, tap.startY, 0.01f)
        assertEquals(tap.startX, tap.endX, 0.001f)
        assertEquals(tap.startY, tap.endY, 0.001f)
        assertEquals(50L, tap.durationMs)
    }

    @Test
    fun `landscape swaps axes`() {
        val up = plan(GestureEngine.GestureAction.UP, display = landscape)
        // 自然竖屏 (50,144)->(50,56) 旋转 90° 后应为水平滑动，y 恒为 50。
        assertEquals(50f, up.startY, 0.01f)
        assertEquals(50f, up.endY, 0.01f)
        assertEquals(56f, up.startX, 0.01f)
        assertEquals(144f, up.endX, 0.01f)

        val left = plan(GestureEngine.GestureAction.LEFT, display = landscape)
        // 自然竖屏 (78,100)->(22,100) 旋转 90° 后变为竖直向上滑动，x 恒为 100。
        assertEquals(100f, left.startX, 0.01f)
        assertEquals(100f, left.endX, 0.01f)
        assertEquals(78f, left.startY, 0.01f)
        assertEquals(22f, left.endY, 0.01f)

        val tap = plan(GestureEngine.GestureAction.TAP, display = landscape)
        assertEquals(100f, tap.startX, 0.01f)
        assertEquals(50f, tap.startY, 0.01f)
    }

    @Test
    fun `amplitude scales from centre and clamps to bounds`() {
        val min = plan(GestureEngine.GestureAction.UP, GestureEngine.GestureConfig(amplitude = 0.25f))
        assertEquals(125f, min.startY, 0.01f)
        assertEquals(75f, min.endY, 0.01f)

        val max = plan(GestureEngine.GestureAction.UP, GestureEngine.GestureConfig(amplitude = 0.70f))
        assertEquals(170f, max.startY, 0.01f)
        assertEquals(30f, max.endY, 0.01f)

        val maxLeft = plan(GestureEngine.GestureAction.LEFT, GestureEngine.GestureConfig(amplitude = 0.70f))
        assertEquals(94.545f, maxLeft.startX, 0.01f)
        assertEquals(5.454f, maxLeft.endX, 0.01f)

        // 越界幅度被夹到合法区间。
        val clamped = plan(GestureEngine.GestureAction.UP, GestureEngine.GestureConfig(amplitude = 5f))
        assertEquals(170f, clamped.startY, 0.01f)
    }

    @Test
    fun `vertical and horizontal inversion are independent`() {
        val up = plan(
            GestureEngine.GestureAction.UP,
            GestureEngine.GestureConfig(invertVertical = true),
        )
        assertEquals(56f, up.startY, 0.01f)
        assertEquals(144f, up.endY, 0.01f)

        val left = plan(
            GestureEngine.GestureAction.LEFT,
            GestureEngine.GestureConfig(invertHorizontal = true),
        )
        assertEquals(22f, left.startX, 0.01f)
        assertEquals(78f, left.endX, 0.01f)

        // 只反转上下时，左右不变。
        val leftUnchanged = plan(
            GestureEngine.GestureAction.LEFT,
            GestureEngine.GestureConfig(invertVertical = true),
        )
        assertEquals(78f, leftUnchanged.startX, 0.01f)
    }

    @Test
    fun `duration override applies to swipes only`() {
        val cfg = GestureEngine.GestureConfig(durationOverrideMs = 300L)
        assertEquals(300L, plan(GestureEngine.GestureAction.UP, cfg).durationMs)
        assertEquals(300L, plan(GestureEngine.GestureAction.LEFT, cfg).durationMs)
        assertEquals(50L, plan(GestureEngine.GestureAction.TAP, cfg).durationMs)

        // 越界覆盖退回各自动作默认。
        val bad = GestureEngine.GestureConfig(durationOverrideMs = 50L)
        assertEquals(220L, plan(GestureEngine.GestureAction.UP, bad).durationMs)
        assertEquals(200L, plan(GestureEngine.GestureAction.LEFT, bad).durationMs)
    }

    @Test
    fun `invalid display returns null`() {
        assertNull(GestureEngine.plan(GestureEngine.GestureAction.UP, display = portrait.copy(widthPx = 0)))
        assertNull(GestureEngine.plan(GestureEngine.GestureAction.TAP, display = portrait.copy(heightPx = -1)))
    }

    @Test
    fun `throttle drops same-axis gestures inside window`() {
        var now = 0L
        val throttler = GestureThrottler { now }

        assertTrue(throttler.accept(GestureEngine.GestureAction.UP, windowMs = 150, nowMs = 0))
        assertFalse(throttler.accept(GestureEngine.GestureAction.UP, windowMs = 150, nowMs = 100))
        assertFalse(throttler.accept(GestureEngine.GestureAction.DOWN, windowMs = 150, nowMs = 120))

        // 不同轴不互相阻塞。
        assertTrue(throttler.accept(GestureEngine.GestureAction.LEFT, windowMs = 150, nowMs = 130))

        now = 200
        assertFalse(throttler.accept(GestureEngine.GestureAction.RIGHT, windowMs = 150, nowMs = 200))
        now = 400
        assertTrue(throttler.accept(GestureEngine.GestureAction.UP, windowMs = 150, nowMs = 400))
    }
}
