package com.lkjhg.bandbox.core.service

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings

/**
 * 后台保活需要的系统授权入口。
 *
 * 只负责跳转，最终授权必须由用户在系统设置里完成（应用不静默改系统设置）：
 * - 悬浮窗权限（`SYSTEM_ALERT_WINDOW`）：授权后保活服务挂 1×1 像素透明悬浮窗，
 *   让系统把进程当作可见前台，降低 MIUI 等 ROM 的清理概率；
 * - 「允许后台高耗电」/ 省电策略：MIUI 优先直达 PowerKeeper 的省电策略页，
 *   其它 ROM 回退到应用详情页（电池项）。
 */
object KeepAlivePermissions {

    /** 是否已获得「显示在其他应用上层」权限。 */
    fun canDrawOverlays(context: Context): Boolean =
        runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false)

    /** 本应用的悬浮窗权限设置页。 */
    fun overlaySettingsIntent(context: Context): Intent =
        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, packageUri(context))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** 省电 / 后台高耗电设置页（MIUI 优先，其余 ROM 落到应用详情）。 */
    fun batterySettingsIntent(context: Context): Intent =
        if (isMiui()) miuiPowerKeeperIntent(context) else appDetailsIntent(context)

    fun openOverlaySettings(context: Context): Boolean =
        open(context, overlaySettingsIntent(context))

    /** 打开省电设置；MIUI PowerKeeper 页不存在时回退应用详情与系统设置。 */
    fun openBatterySettings(context: Context): Boolean {
        if (isMiui() && open(context, miuiPowerKeeperIntent(context))) return true
        if (open(context, appDetailsIntent(context))) return true
        return open(context, Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun open(context: Context, intent: Intent): Boolean = runCatching {
        context.startActivity(intent)
        true
    }.getOrDefault(false)

    private fun miuiPowerKeeperIntent(context: Context): Intent = Intent().apply {
        component = ComponentName(
            "com.miui.powerkeeper",
            "com.miui.powerkeeper.ui.HiddenAppsConfigActivity",
        )
        putExtra("package_name", context.packageName)
        putExtra("package_label", appLabel(context))
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    private fun appDetailsIntent(context: Context): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri(context))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    private fun packageUri(context: Context): Uri = Uri.parse("package:" + context.packageName)

    private fun appLabel(context: Context): String = runCatching {
        val info = context.packageManager.getApplicationInfo(context.packageName, 0)
        context.packageManager.getApplicationLabel(info).toString()
    }.getOrDefault("BandBox")

    private fun isMiui(): Boolean {
        val manufacturer = Build.MANUFACTURER.orEmpty()
        val brand = Build.BRAND.orEmpty()
        return manufacturer.equals("Xiaomi", ignoreCase = true) ||
            brand.equals("Xiaomi", ignoreCase = true) ||
            brand.equals("Redmi", ignoreCase = true) ||
            brand.equals("POCO", ignoreCase = true)
    }
}