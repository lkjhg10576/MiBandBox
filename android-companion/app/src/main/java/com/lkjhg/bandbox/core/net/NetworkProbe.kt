package com.lkjhg.bandbox.core.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

/**
 * 手机是否具备可用网络（用于 `phone-offline` 判定）。
 *
 * 纯 JVM 单测注入 [ALWAYS]；生产实现读系统 ConnectivityManager，
 * 需要 `ACCESS_NETWORK_STATE` 权限。
 */
fun interface NetworkProbe {
    fun isOnline(): Boolean

    companion object {
        /** 测试 / 无 Context 场景的默认值：不拦截请求，让 HTTP 层给出真实失败。 */
        val ALWAYS: NetworkProbe = NetworkProbe { true }
    }
}

/** Android 实现：有默认网络且具备 INTERNET 能力即视为在线。 */
class AndroidNetworkProbe(context: Context) : NetworkProbe {

    private val manager: ConnectivityManager? =
        context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    override fun isOnline(): Boolean {
        val current = manager ?: return true
        val network = current.activeNetwork ?: return false
        val capabilities = current.getNetworkCapabilities(network) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }
}