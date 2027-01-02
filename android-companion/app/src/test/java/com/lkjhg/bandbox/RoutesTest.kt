package com.lkjhg.bandbox

import com.lkjhg.bandbox.ui.Routes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 纯 JVM 单测：只依赖 JUnit4 + JDK 标准库，不触碰 android.*。
 */
class RoutesTest {

    @Test
    fun `all frozen routes are present`() {
        val expected = setOf(
            "home", "home_layout", "transfer", "feeds", "diagnostics", "settings",
            "lyrics", "otp", "qr", "note", "clipboard", "backup", "remote",
        )
        val actual = setOf(
            Routes.HOME, Routes.HOME_LAYOUT, Routes.TRANSFER, Routes.FEEDS, Routes.DIAGNOSTICS,
            Routes.SETTINGS, Routes.LYRICS, Routes.OTP, Routes.QR, Routes.NOTE,
            Routes.CLIPBOARD, Routes.BACKUP, Routes.REMOTE,
        )
        assertEquals(expected, actual)
    }

    @Test
    fun `bottom tabs are four with settings last`() {
        assertEquals(
            listOf(Routes.HOME, Routes.TRANSFER, Routes.FEEDS, Routes.SETTINGS),
            Routes.bottomTabs,
        )
        assertEquals(4, Routes.bottomTabItems.size)
        assertEquals(Routes.SETTINGS, Routes.bottomTabItems.last().route)
        assertEquals("设置", Routes.bottomTabItems.last().label)
        assertTrue(Routes.isBottomTab(Routes.HOME))
        assertTrue(Routes.isBottomTab(Routes.TRANSFER))
        assertTrue(Routes.isBottomTab(Routes.FEEDS))
        assertTrue(Routes.isBottomTab(Routes.SETTINGS))
        assertTrue(!Routes.isBottomTab(Routes.DIAGNOSTICS))
    }

    @Test
    fun `debug start route key is startRoute`() {
        assertEquals("startRoute", com.lkjhg.bandbox.ui.MainActivity.EXTRA_START_ROUTE)
    }
}
