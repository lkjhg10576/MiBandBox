package com.lkjhg.bandbox.feature.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot

/**
 * 触屏器坐标映射与安全触控板几何单测（纯 JVM）。
 * 向量与 `tools/test-remote-protocol.mjs` 对齐。
 */
class RemoteCoordinateMapperTest {

    private fun assertWithinOnePx(
        actual: RemoteCoordinateMapper.PixelPoint?,
        expected: RemoteCoordinateMapper.PixelPoint,
        label: String,
    ) {
        assertNotNull("$label 不应为 null", actual)
        assertTrue("$label x 误差>1: ${actual!!.x} vs ${expected.x}", abs(actual.x - expected.x) <= 1)
        assertTrue("$label y 误差>1: ${actual.y} vs ${expected.y}", abs(actual.y - expected.y) <= 1)
    }

    @Test
    fun `plan section 1 reference examples match exact pixels`() {
        assertEquals(
            RemoteCoordinateMapper.PixelPoint(809, 600),
            RemoteCoordinateMapper.mapNormToTarget(0.75, 0.25, 1080, 2400),
        )
        assertEquals(
            RemoteCoordinateMapper.PixelPoint(540, 1200),
            RemoteCoordinateMapper.mapNormToTarget(0.5, 0.5, 1080, 2400),
        )
        assertEquals(
            RemoteCoordinateMapper.PixelPoint(0, 0),
            RemoteCoordinateMapper.mapNormToTarget(0.0, 0.0, 1080, 2400),
        )
        assertEquals(
            RemoteCoordinateMapper.PixelPoint(1079, 2399),
            RemoteCoordinateMapper.mapNormToTarget(1.0, 1.0, 1080, 2400),
        )
    }

    @Test
    fun `capsule and circle safe boxes stay strictly inside safe region`() {
        val cap = RemoteCoordinateMapper.computeSafeBox(
            RemoteCoordinateMapper.SHAPES.CAPSULE,
            212.0,
            520.0,
            RemoteCoordinateMapper.SafeBoxOptions(edgeInsetX = 12.0, capInsetTop = 96.0, capInsetBottom = 110.0),
        )
        assertEquals(RemoteCoordinateMapper.SafeBox(12, 96, 188, 314), cap)

        val circ = RemoteCoordinateMapper.computeSafeBox(
            RemoteCoordinateMapper.SHAPES.CIRCLE,
            466.0,
            466.0,
            RemoteCoordinateMapper.SafeBoxOptions(topY = 96.0, bottomY = 370.0, inset = 8.0),
        )!!
        val r = 233.0 - 8.0
        val corners = listOf(
            circ.left.toDouble() to circ.top.toDouble(),
            (circ.left + circ.width).toDouble() to circ.top.toDouble(),
            circ.left.toDouble() to (circ.top + circ.height).toDouble(),
            (circ.left + circ.width).toDouble() to (circ.top + circ.height).toDouble(),
        )
        for ((cx, cy) in corners) {
            assertTrue(hypot(cx - 233.0, cy - 233.0) <= r + 0.001)
        }
    }

    @Test
    fun `corners edges center nine-zone zoom and rotations stay within 1 px`() {
        val safe = RemoteCoordinateMapper.computeSafeBox(
            RemoteCoordinateMapper.SHAPES.RECT,
            200.0,
            320.0,
            RemoteCoordinateMapper.SafeBoxOptions(padX = 4.0, padY = 4.0),
        )!!
        val probes = listOf(
            0.0 to 0.0, 0.5 to 0.0, 1.0 to 0.0,
            0.0 to 0.5, 0.5 to 0.5, 1.0 to 0.5,
            0.0 to 1.0, 0.5 to 1.0, 1.0 to 1.0,
        )
        val sizes = listOf(1080 to 2400, 2400 to 1080, 1200 to 2670, 2670 to 1200)
        for ((sw, sh) in sizes) {
            for (deg in listOf(0, 90, 180, 270)) {
                val board = RemoteCoordinateMapper.computeBoardRect(safe, sw, sh, deg)!!
                for ((pu, pv) in probes) {
                    val expected = RemoteCoordinateMapper.mapNormToTarget(pu, pv, sw, sh)!!
                    val fwd = RemoteCoordinateMapper.forwardBoardNorm(pu, pv, deg)!!
                    val tx = board.left + fwd.bu * (board.width - 1)
                    val ty = board.top + fwd.bv * (board.height - 1)
                    val got = RemoteCoordinateMapper.mapLocalToTarget(tx, ty, board, sw, sh, null)
                    assertWithinOnePx(got, expected, "full ${sw}x$sh deg=$deg ($pu,$pv)")

                    val back = RemoteCoordinateMapper.mapTargetToLocal(expected.x.toDouble(), expected.y.toDouble(), board, sw, sh, null)!!
                    assertTrue(abs(back.x - tx) <= 1.0 && abs(back.y - ty) <= 1.0)
                }

                for (z in 0 until 9) {
                    val sub = RemoteCoordinateMapper.zoneNormRect(z, deg)!!
                    for ((cu, cv) in listOf(0.0 to 0.0, 0.5 to 0.5, 1.0 to 1.0, 0.0 to 1.0, 1.0 to 0.0)) {
                        val ux = sub.x0 + cu * (sub.x1 - sub.x0)
                        val uy = sub.y0 + cv * (sub.y1 - sub.y0)
                        val expected = RemoteCoordinateMapper.mapNormToTarget(ux, uy, sw, sh)!!
                        val fwd = RemoteCoordinateMapper.forwardBoardNorm(cu, cv, deg)!!
                        val tx = board.left + fwd.bu * (board.width - 1)
                        val ty = board.top + fwd.bv * (board.height - 1)
                        val got = RemoteCoordinateMapper.mapLocalToTarget(tx, ty, board, sw, sh, sub)
                        assertWithinOnePx(got, expected, "zone=$z ${sw}x$sh deg=$deg ($cu,$cv)")
                    }
                }
            }
        }
    }

    @Test
    fun `thin landscape recommends 90 degree rotation with top direction`() {
        val safe = RemoteCoordinateMapper.computeSafeBox(
            RemoteCoordinateMapper.SHAPES.CAPSULE,
            212.0,
            520.0,
            RemoteCoordinateMapper.SafeBoxOptions(edgeInsetX = 10.0, capInsetTop = 100.0, capInsetBottom = 110.0),
        )
        assertTrue(RemoteCoordinateMapper.shouldSuggestRotate(safe, 2400, 1080))
        assertFalse(RemoteCoordinateMapper.shouldSuggestRotate(safe, 1080, 2400))
        assertEquals("top", RemoteCoordinateMapper.topDirection(0))
        assertEquals("right", RemoteCoordinateMapper.topDirection(90))
        assertEquals("bottom", RemoteCoordinateMapper.topDirection(180))
        assertEquals("left", RemoteCoordinateMapper.topDirection(270))
    }

    @Test
    fun `out of bounds returns null and never clamps`() {
        val board = RemoteCoordinateMapper.BoardRect(38, 100, 135, 300, 1080, 2400, 0, "top")
        assertNull(RemoteCoordinateMapper.mapLocalToTarget(37.0, 200.0, board, 1080, 2400))
        assertNull(RemoteCoordinateMapper.mapLocalToTarget(173.0, 200.0, board, 1080, 2400))
        assertNull(RemoteCoordinateMapper.mapLocalToTarget(100.0, 99.0, board, 1080, 2400))
        assertNull(RemoteCoordinateMapper.mapLocalToTarget(100.0, 400.0, board, 1080, 2400))
        assertNull(RemoteCoordinateMapper.mapLocalToNorm(Double.NaN, 150.0, board))
        assertNull(RemoteCoordinateMapper.mapDisplayRatio(-1.0, 0.0, 135, 300, 1080, 2400))
        assertNull(RemoteCoordinateMapper.mapDisplayRatio(135.0, 0.0, 135, 300, 1080, 2400))
        assertEquals(-1, RemoteCoordinateMapper.zoneAtPoint(37.0, 100.0, board))
        assertEquals(0, RemoteCoordinateMapper.zoneAtPoint(38.0, 100.0, board))
        assertEquals(8, RemoteCoordinateMapper.zoneAtPoint(172.0, 399.0, board))
    }

    @Test
    fun `natural to display rotation helpers invert cleanly`() {
        for (rot in 0..3) {
            val d = RemoteCoordinateMapper.rotateNaturalToDisplay(0.2, 0.75, rot)!!
            val back = RemoteCoordinateMapper.unrotateDisplayToNatural(d.x, d.y, rot)!!
            assertTrue(abs(back.x - 0.2) < 1e-9 && abs(back.y - 0.75) < 1e-9)
        }
    }

    @Test
    fun `samplePath preserves endpoints and bounds size`() {
        val pts = (0 until 40).map { RemoteProtocol.NormPoint(it / 39.0, (39 - it) / 39.0) }
        val sampled = RemoteCoordinateMapper.samplePath(pts, 16)!!
        assertEquals(16, sampled.size)
        assertEquals(RemoteProtocol.NormPoint(0.0, 1.0), sampled.first())
        assertEquals(RemoteProtocol.NormPoint(1.0, 0.0), sampled.last())
        assertNull(RemoteCoordinateMapper.samplePath(listOf(RemoteProtocol.NormPoint(-0.1, 0.0), RemoteProtocol.NormPoint(1.0, 1.0)), 16))
        assertEquals(RemoteCoordinateMapper.GridLines(45, 90, 100, 200), RemoteCoordinateMapper.gridLines(RemoteCoordinateMapper.BoardRect(0, 0, 135, 300, 1080, 2400, 0, "top")))
    }
}
