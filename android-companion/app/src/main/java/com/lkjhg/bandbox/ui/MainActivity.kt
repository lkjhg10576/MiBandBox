package com.lkjhg.bandbox.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.lkjhg.bandbox.BuildConfig
import com.lkjhg.bandbox.core.di.AppContainer

/**
 * 唯一 Activity，承载 Compose 导航壳。
 *
 * 调试直达：debug 构建读取 intent 的 `startRoute` 字符串额外参数作为初始路由，
 * 例如 `adb shell am start -n com.lkjhg.bandbox/.ui.MainActivity --es startRoute otp`。
 * release 构建忽略该参数。
 */
class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        AppContainer.init(applicationContext)
        val startRoute = if (BuildConfig.DEBUG) {
            intent?.getStringExtra(EXTRA_START_ROUTE)
        } else {
            null
        }
        setContent {
            BandBoxApp(startRoute = startRoute)
        }
    }

    override fun onStart() {
        super.onStart()
        AppContainer.onAppForegroundChanged(true)
        AppContainer.watchAutoLauncher.onAppForegrounded()
    }

    override fun onResume() {
        super.onResume()
        // 从系统设置（悬浮窗 / 省电策略）返回、或进程被系统回收后重建：
        // 校准保活服务（该跑没跑就拉起）与 1px 悬浮窗（新授权立即挂上）。
        AppContainer.keepAlive.sync()
    }

    override fun onStop() {
        // 屏幕旋转等配置重建不算退出到后台，避免重复唤醒手环。
        if (!isChangingConfigurations) {
            AppContainer.onAppForegroundChanged(false)
            AppContainer.watchAutoLauncher.onAppBackgrounded()
        }
        super.onStop()
    }

    companion object {
        const val EXTRA_START_ROUTE = "startRoute"
    }
}
