package com.lkjhg.bandbox.ui.motion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 纯 JVM 单测：页面过渡几何（[PageMotion]）。
 *
 * 重点守住两条「不变量」：
 * 1. POP 与 PUSH 严格镜像（返回时页面往回走，而不是继续往左滑）；
 * 2. 预见式返回取消（POP_REVERSE）的起点 = 手势停下的位置（不跳变）。
 */
class PageMotionTest {

    private val eps = 1e-5f

    @Test
    fun `idle keeps every layer in place`() {
        for (role in NavLayerRole.entries) {
            val pose = PageMotion.pose(null, role, progress = 0.37f)
            assertEquals(0f, pose.translationX, eps)
            assertEquals(1f, pose.alpha, eps)
            assertEquals(1f, pose.scale, eps)
            assertEquals(0f, pose.scrim, eps)
            assertEquals(0f, pose.shadow, eps)
        }
    }

    @Test
    fun `push slides new page in from the right edge over the old one`() {
        val upperStart = PageMotion.pose(NavTransitionKind.PUSH, NavLayerRole.UPPER, 0f)
        val upperEnd = PageMotion.pose(NavTransitionKind.PUSH, NavLayerRole.UPPER, 1f)
        assertEquals(1f, upperStart.translationX, eps)
        assertEquals(0f, upperEnd.translationX, eps)
        assertEquals(1f, upperStart.shadow, eps)

        val lowerStart = PageMotion.pose(NavTransitionKind.PUSH, NavLayerRole.LOWER, 0f)
        val lowerEnd = PageMotion.pose(NavTransitionKind.PUSH, NavLayerRole.LOWER, 1f)
        assertEquals(0f, lowerStart.translationX, eps)
        assertEquals(-PageMotion.PARALLAX, lowerEnd.translationX, eps)
        assertEquals(0f, lowerStart.scrim, eps)
        assertEquals(PageMotion.SCRIM, lowerEnd.scrim, eps)
    }

    @Test
    fun `pop is the exact mirror of push`() {
        for (p in listOf(0f, 0.1f, 0.25f, 0.5f, 0.75f, 0.9f, 1f)) {
            for (role in NavLayerRole.entries) {
                val pop = PageMotion.pose(NavTransitionKind.POP, role, p)
                val push = PageMotion.pose(NavTransitionKind.PUSH, role, 1f - p)
                assertEquals("translationX role=$role p=$p", push.translationX, pop.translationX, eps)
                assertEquals("scrim role=$role p=$p", push.scrim, pop.scrim, eps)
            }
        }
    }

    @Test
    fun `pop moves top page to the right and reveals the lower one`() {
        val upperStart = PageMotion.pose(NavTransitionKind.POP, NavLayerRole.UPPER, 0f)
        val upperEnd = PageMotion.pose(NavTransitionKind.POP, NavLayerRole.UPPER, 1f)
        assertEquals(0f, upperStart.translationX, eps)
        assertEquals(1f, upperEnd.translationX, eps)

        val lowerStart = PageMotion.pose(NavTransitionKind.POP, NavLayerRole.LOWER, 0f)
        val lowerEnd = PageMotion.pose(NavTransitionKind.POP, NavLayerRole.LOWER, 1f)
        assertEquals(-PageMotion.PARALLAX, lowerStart.translationX, eps)
        assertEquals(0f, lowerEnd.translationX, eps)
        assertEquals(PageMotion.SCRIM, lowerStart.scrim, eps)
        assertEquals(0f, lowerEnd.scrim, eps)
    }

    @Test
    fun `cancelled back gesture starts exactly where the finger stopped`() {
        for (hold in listOf(0f, 0.05f, 0.2f, 0.4f, 0.7f, 1f)) {
            for (role in NavLayerRole.entries) {
                val stopped = PageMotion.pose(NavTransitionKind.POP, role, hold)
                val reversed = PageMotion.pose(NavTransitionKind.POP_REVERSE, role, 0f, hold = hold)
                assertEquals("translationX role=$role hold=$hold", stopped.translationX, reversed.translationX, eps)
                assertEquals("scrim role=$role hold=$hold", stopped.scrim, reversed.scrim, eps)
            }
        }
    }

    @Test
    fun `cancelled back gesture returns the top page to rest`() {
        for (hold in listOf(0f, 0.3f, 0.6f, 1f)) {
            val upperEnd = PageMotion.pose(NavTransitionKind.POP_REVERSE, NavLayerRole.UPPER, 1f, hold = hold)
            val lowerEnd = PageMotion.pose(NavTransitionKind.POP_REVERSE, NavLayerRole.LOWER, 1f, hold = hold)
            assertEquals(0f, upperEnd.translationX, eps)
            assertEquals(1f, upperEnd.alpha, eps)
            assertEquals(-PageMotion.PARALLAX, lowerEnd.translationX, eps)
            assertEquals(PageMotion.SCRIM, lowerEnd.scrim, eps)
        }
    }

    @Test
    fun `swipe from the right edge mirrors every horizontal move`() {
        for (kind in listOf(NavTransitionKind.PUSH, NavTransitionKind.POP, NavTransitionKind.POP_REVERSE)) {
            for (role in NavLayerRole.entries) {
                for (p in listOf(0f, 0.33f, 0.8f, 1f)) {
                    val left = PageMotion.pose(kind, role, p, direction = 1f, hold = 0.4f)
                    val right = PageMotion.pose(kind, role, p, direction = -1f, hold = 0.4f)
                    assertEquals("kind=$kind role=$role p=$p", -left.translationX, right.translationX, eps)
                }
            }
        }
    }

    @Test
    fun `tab switch drops the incoming page in without animating page alpha`() {
        // 新页（上层）全程不透明，只做垂直落定：上方 1.2% 屏高 → 原位。
        for (p in listOf(0f, 0.25f, 0.5f, 0.75f, 1f)) {
            val incoming = PageMotion.pose(NavTransitionKind.TAB, NavLayerRole.UPPER, p)
            assertEquals("alpha p=$p", 1f, incoming.alpha, eps)
            // Tab 切换不做横向位移 / 缩放 / 遮罩 / 阴影。
            assertEquals("translationX p=$p", 0f, incoming.translationX, eps)
            assertEquals(
                "translationY p=$p",
                -PageMotion.TAB_SETTLE * (1f - p),
                incoming.translationY,
                eps,
            )
            assertEquals("scale p=$p", 1f, incoming.scale, eps)
            assertEquals("scrim p=$p", 0f, incoming.scrim, eps)
            assertEquals("shadow p=$p", 0f, incoming.shadow, eps)
        }

        // 旧页（下层）全程原位不透明，被新页盖住。
        for (p in listOf(0f, 0.25f, 0.5f, 0.75f, 1f)) {
            assertEquals("p=$p", LayerPose.Identity, PageMotion.pose(NavTransitionKind.TAB, NavLayerRole.LOWER, p))
        }
    }

    @Test
    fun `no transition animates full page alpha`() {
        // 回归：华为 / 鸿蒙（EMUI）上整页 alpha 合层会闪屏，任何过渡都不许再动整页透明度。
        for (kind in NavTransitionKind.entries) {
            for (role in NavLayerRole.entries) {
                for (step in 0..20) {
                    val pose = PageMotion.pose(kind, role, step / 20f, hold = 0.5f)
                    assertEquals("kind=$kind role=$role p=$step", 1f, pose.alpha, eps)
                }
            }
        }
    }

    @Test
    fun `progress outside zero to one is clamped`() {
        for (kind in NavTransitionKind.entries) {
            for (role in NavLayerRole.entries) {
                assertEquals(
                    PageMotion.pose(kind, role, 0f),
                    PageMotion.pose(kind, role, -0.4f),
                )
                assertEquals(
                    PageMotion.pose(kind, role, 1f),
                    PageMotion.pose(kind, role, 1.7f),
                )
            }
        }
    }

    @Test
    fun `every pose stays within sane bounds`() {
        for (kind in NavTransitionKind.entries) {
            for (role in NavLayerRole.entries) {
                for (step in 0..20) {
                    val pose = PageMotion.pose(kind, role, step / 20f, hold = 0.5f)
                    assertTrue("tx kind=$kind role=$role", pose.translationX in -1f..1f)
                    assertTrue("ty kind=$kind role=$role", pose.translationY in -1f..1f)
                    assertTrue("alpha kind=$kind role=$role", pose.alpha in 0f..1f)
                    assertTrue("scrim kind=$kind role=$role", pose.scrim in 0f..1f)
                    assertTrue("scale kind=$kind role=$role", pose.scale in 0f..1f)
                }
            }
        }
    }
}
