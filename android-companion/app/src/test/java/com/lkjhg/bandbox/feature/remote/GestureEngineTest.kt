package com.lkjhg.bandbox.feature.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

/**
 * [GestureEngine] / [GestureThrottler] 纯 JVM 单测。
 *
 * 覆盖：竖屏五向坐标与时长、横屏换轴、上下 / 左右反转、幅度边界、
 * 统一时长覆盖、非法尺寸、节流窗口，以及 A2–A6 扩展手势与 H1 序列构造。
 */
class GestureEngineTest {

    private val portrait = GestureEngine.DisplayInfo(widthPx = 100, heightPx = 200, rotation = 0)
    private val landscape = GestureEngine.DisplayInfo(widthPx = 200, heightPx = 100, rotation = 1)
    private val phone = GestureEngine.DisplayInfo(widthPx = 1080, heightPx = 2400, rotation = 0)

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
        assertEquals(50f, up.startY, 0.01f)
        assertEquals(50f, up.endY, 0.01f)
        assertEquals(56f, up.startX, 0.01f)
        assertEquals(144f, up.endX, 0.01f)

        val left = plan(GestureEngine.GestureAction.LEFT, display = landscape)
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
        assertTrue(throttler.accept(GestureEngine.GestureAction.LEFT, windowMs = 150, nowMs = 130))

        now = 200
        assertFalse(throttler.accept(GestureEngine.GestureAction.RIGHT, windowMs = 150, nowMs = 200))
        now = 400
        assertTrue(throttler.accept(GestureEngine.GestureAction.UP, windowMs = 150, nowMs = 400))
    }

    @Test
    fun `extended tap double tap and long press reject out of bounds`() {
        val tap = GestureEngine.buildTap(809f, 600f, phone)
        assertNotNull(tap)
        assertEquals(1, tap!!.steps.size)
        assertEquals(809f, tap.steps[0].strokes[0].points[0].x, 0.01f)
        assertEquals(600f, tap.steps[0].strokes[0].points[0].y, 0.01f)
        assertNull(GestureEngine.buildTap(-1f, 600f, phone))
        assertNull(GestureEngine.buildTap(1080f, 600f, phone))
        assertNull(GestureEngine.buildTap(500f, 2400f, phone))
        assertNull(GestureEngine.buildTap(Float.NaN, 100f, phone))

        val dbl = GestureEngine.buildDoubleTap(540f, 1200f, phone, tapDurationMs = 45L, gapMs = 90L)
        assertNotNull(dbl)
        assertEquals(2, dbl!!.steps.size)
        assertEquals(0L, dbl.steps[0].delayBeforeMs)
        assertEquals(90L, dbl.steps[1].delayBeforeMs)
        assertEquals(45L, dbl.steps[0].strokes[0].durationMs)
        assertEquals(45L, dbl.steps[1].strokes[0].durationMs)

        val lp = GestureEngine.buildLongPress(540f, 1200f, phone, holdMs = 800L)
        assertNotNull(lp)
        assertEquals(800L, lp!!.steps[0].strokes[0].durationMs)
        assertEquals(1, lp.steps[0].strokes[0].points.size)
    }

    @Test
    fun `swipe and drag support multi-point path and drag start hold`() {
        val pts = listOf(
            GestureEngine.PathPoint(200f, 1800f, 0L),
            GestureEngine.PathPoint(540f, 1200f, 120L),
            GestureEngine.PathPoint(880f, 600f, 260L),
        )
        val swipe = GestureEngine.buildSwipe(pts, phone, durationMs = 300L)
        assertNotNull(swipe)
        assertEquals(0L, swipe!!.steps[0].strokes[0].holdStartMs)
        assertEquals(3, swipe.steps[0].strokes[0].points.size)
        assertEquals(300L, swipe.steps[0].strokes[0].durationMs)

        val drag = GestureEngine.buildDrag(pts, phone, holdMs = 400L, moveDurationMs = 500L)
        assertNotNull(drag)
        assertEquals(400L, drag!!.steps[0].strokes[0].holdStartMs)
        assertEquals(500L, drag.steps[0].strokes[0].durationMs)
        assertEquals(900L, drag.totalDurationMs)

        // 单点滑动或任一点越界均返回 null，不吸附边缘。
        assertNull(GestureEngine.buildSwipe(listOf(pts[0]), phone))
        assertNull(GestureEngine.buildDrag(pts + GestureEngine.PathPoint(1080f, 500f), phone))

        // 超过上限的点序列保留首尾并抽稀。
        val dense = (0..100).map { i -> GestureEngine.PathPoint(10f + i * 5f, 1000f, i * 2L) }
        val sampled = GestureEngine.buildSwipe(dense, phone)
        assertNotNull(sampled)
        val resultPts = sampled!!.steps[0].strokes[0].points
        assertEquals(GestureEngine.MAX_STROKE_POINTS, resultPts.size)
        assertEquals(10f, resultPts.first().x, 0.01f)
        assertEquals(510f, resultPts.last().x, 0.01f)
    }

    @Test
    fun `pinch out and pinch in are symmetric around target center`() {
        val cx = 540f
        val cy = 1200f
        val pinchOut = GestureEngine.buildPinchOut(cx, cy, phone, scale = 1.6f, durationMs = 280L)
        assertNotNull(pinchOut)
        val outStrokes = pinchOut!!.steps[0].strokes
        assertEquals(2, outStrokes.size)

        val f1s = outStrokes[0].points.first()
        val f1e = outStrokes[0].points.last()
        val f2s = outStrokes[1].points.first()
        val f2e = outStrokes[1].points.last()
        // 对称中心检查。
        assertEquals(cx, (f1s.x + f2s.x) / 2f, 0.01f)
        assertEquals(cy, (f1s.y + f2s.y) / 2f, 0.01f)
        assertEquals(cx, (f1e.x + f2e.x) / 2f, 0.01f)
        assertEquals(cy, (f1e.y + f2e.y) / 2f, 0.01f)
        // 放大：终点距离 > 起点距离。
        val outStartDist = hypot(f1s.x - f2s.x, f1s.y - f2s.y)
        val outEndDist = hypot(f1e.x - f2e.x, f1e.y - f2e.y)
        assertTrue(outEndDist > outStartDist)

        val pinchIn = GestureEngine.buildPinchIn(cx, cy, phone, scale = 1.6f, durationMs = 280L)
        assertNotNull(pinchIn)
        val inStrokes = pinchIn!!.steps[0].strokes
        val inStartDist = hypot(
            inStrokes[0].points.first().x - inStrokes[1].points.first().x,
            inStrokes[0].points.first().y - inStrokes[1].points.first().y,
        )
        val inEndDist = hypot(
            inStrokes[0].points.last().x - inStrokes[1].points.last().x,
            inStrokes[0].points.last().y - inStrokes[1].points.last().y,
        )
        assertTrue(inEndDist < inStartDist)

        // 贴边中心无法保证对称最小半径 -> 返回 null（不强行偏移/吸附）。
        assertNull(GestureEngine.buildPinchOut(0f, 0f, phone))
        // 靠近边缘但足够容纳小半径时仍严格在屏内且对称。
        val near = GestureEngine.buildPinchOut(40f, 1200f, phone, scale = 2.0f)
        assertNotNull(near)
        near!!.steps[0].strokes.flatMap { it.points }.forEach { pt ->
            assertTrue(GestureEngine.isPointInBounds(pt.x, pt.y, phone))
        }
    }

    @Test
    fun `macro sequence converts normalized coordinates and preserves waits`() {
        val steps = listOf(
            GestureEngine.NormalizedStepInput(
                delayBeforeMs = 0L,
                strokes = listOf(
                    GestureEngine.NormalizedStrokeInput(
                        points = listOf(GestureEngine.NormalizedPoint(0.5f, 0.5f, 0L)),
                        durationMs = 50L,
                    ),
                ),
                label = "open",
            ),
            GestureEngine.NormalizedStepInput(
                delayBeforeMs = 500L,
                strokes = listOf(
                    GestureEngine.NormalizedStrokeInput(
                        points = listOf(
                            GestureEngine.NormalizedPoint(0.25f, 0.25f, 0L),
                            GestureEngine.NormalizedPoint(0.75f, 0.25f, 200L),
                        ),
                        durationMs = 200L,
                    ),
                    GestureEngine.NormalizedStrokeInput(
                        points = listOf(
                            GestureEngine.NormalizedPoint(0.25f, 0.75f, 0L),
                            GestureEngine.NormalizedPoint(0.75f, 0.75f, 200L),
                        ),
                        durationMs = 200L,
                    ),
                ),
                label = "two-finger",
            ),
        )
        val seq = GestureEngine.buildSequence(steps, phone, label = "demo")
        assertNotNull(seq)
        assertEquals(2, seq!!.steps.size)
        assertEquals(500L, seq.steps[1].delayBeforeMs)
        assertEquals(2, seq.steps[1].strokes.size)
        assertEquals(750L, seq.totalDurationMs)
        assertEquals(540f, seq.steps[0].strokes[0].points[0].x, 0.5f)
        assertEquals(1200f, seq.steps[0].strokes[0].points[0].y, 0.5f)

        // 越界归一化点 -> null。
        val bad = listOf(
            GestureEngine.NormalizedStepInput(
                strokes = listOf(
                    GestureEngine.NormalizedStrokeInput(
                        points = listOf(GestureEngine.NormalizedPoint(1.2f, 0.5f, 0L)),
                        durationMs = 50L,
                    ),
                ),
            ),
        )
        assertNull(GestureEngine.buildSequence(bad, phone))
    }

    @Test
    fun `normalized to pixel uses round of n times maxIndex`() {
        val mid = GestureEngine.normalizedToPixel(0.5f, 0.5f, phone)!!
        assertEquals(540f, mid.first, 0.001f)
        assertEquals(1200f, mid.second, 0.001f)
        val corner = GestureEngine.normalizedToPixel(1f, 1f, phone)!!
        assertEquals(1079f, corner.first, 0.001f)
        assertEquals(2399f, corner.second, 0.001f)
        assertNull(GestureEngine.normalizedToPixel(-0.01f, 0.5f, phone))
    }
}
