package com.lkjhg.bandbox.ui

import com.lkjhg.bandbox.ui.components.BandBoxIcons
import com.lkjhg.bandbox.ui.components.BottomTab

/**
 * 全部路由常量。导航是一个 route 字符串状态机（不引入 navigation-compose）。
 */
object Routes {
    const val HOME = "home"
    const val TRANSFER = "transfer"
    const val FEEDS = "feeds"
    const val DIAGNOSTICS = "diagnostics"
    const val SETTINGS = "settings"
    const val LYRICS = "lyrics"
    const val OTP = "otp"
    const val QR = "qr"
    const val NOTE = "note"
    const val CLIPBOARD = "clipboard"
    const val BACKUP = "backup"
    const val REMOTE = "remote"
    const val REMOTE_CALIBRATION = "remote_calibration"
    const val REMOTE_TOUCH_TEST = "remote_touch_test"
    const val HOME_LAYOUT = "home_layout"

    val bottomTabs = listOf(HOME, TRANSFER, FEEDS, SETTINGS)

    val bottomTabItems: List<BottomTab> = listOf(
        BottomTab(HOME, "首页", BandBoxIcons.Home),
        BottomTab(TRANSFER, "传输", BandBoxIcons.Transfer),
        BottomTab(FEEDS, "信息流", BandBoxIcons.Feeds),
        BottomTab(SETTINGS, "设置", BandBoxIcons.Settings),
    )

    fun isBottomTab(route: String): Boolean = route in bottomTabs
}
