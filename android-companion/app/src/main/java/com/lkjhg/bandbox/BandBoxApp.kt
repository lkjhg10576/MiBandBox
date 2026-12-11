package com.lkjhg.bandbox

import android.app.Application
import com.lkjhg.bandbox.core.di.AppContainer

/**
 * 应用入口：初始化全局依赖容器。
 */
class BandBoxApp : Application() {
    override fun onCreate() {
        super.onCreate()
        AppContainer.init(this)
    }
}
