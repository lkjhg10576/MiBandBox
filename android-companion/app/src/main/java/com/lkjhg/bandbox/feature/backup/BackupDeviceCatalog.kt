package com.lkjhg.bandbox.feature.backup

import com.lkjhg.bandbox.core.device.DeviceArtCatalog

/**
 * 备份来源机型展示：[BackupEntry] 里的 `deviceProfile` / `deviceName` → 界面文案 + 外观图。
 *
 * 优先级：
 * 1. 接收备份时记录的小米穿戴设备名（最精确，能区分同一 profile 下的 NFC / Pro 等变体）；
 * 2. 快照里的构建期 profile id（导入文件时没有运行期设备名）。
 *
 * profile id 是快应用构建期常量（如 `band10`），与机型是多对一关系（band10 覆盖手环
 * 10/10 NFC/11/11 NFC），因此展示名用「/」并列；外观图取该组代表机型的 `device_art`。
 */
object BackupDeviceCatalog {

    /** 来源机型展示信息。[artAsset] 对应 `assets/device_art/<asset>.webp`，null 表示无图。 */
    data class Info(val displayName: String, val artAsset: String?)

    private data class ProfileInfo(val displayName: String, val artAsset: String)

    /** profile id → 展示名 + 代表机型外观图（与 profiles 下各机型 profile 的机型组一致）。 */
    private val profiles: Map<String, ProfileInfo> = mapOf(
        "band10" to ProfileInfo("小米手环 10 / 11", "mi_band_10"),
        "pro336" to ProfileInfo("小米手环 9 Pro / 10 Pro", "mi_band_10_pro"),
        "band9" to ProfileInfo("小米手环 9", "mi_band_9"),
        "rw432" to ProfileInfo("REDMI Watch 5 / 6", "redmi_watch_5"),
        "watch466" to ProfileInfo("小米手表 S3 / S4 / S4 Sport", "xiaomi_watch_s3"),
        "watch466_41" to ProfileInfo("小米手表 S4 / S5 41mm", "xiaomi_watch_s4_41"),
        "watch480" to ProfileInfo("小米手表 S5 46mm", "xiaomi_watch_s5_46"),
    )

    /** 解析来源机型；两者都为空返回 null（界面显示「未知机型」）。 */
    fun resolve(deviceProfile: String, deviceName: String): Info? {
        val name = deviceName.trim()
        if (name.isNotEmpty()) {
            val art = DeviceArtCatalog.match(name)
            // 匹配到机型时用目录里的标准名（中文展示统一），否则原样展示连接设备名。
            return Info(art?.displayName ?: name, art?.asset)
        }
        val id = deviceProfile.trim().lowercase()
        if (id.isEmpty()) return null
        val info = profiles[id] ?: return Info(deviceProfile.trim(), null)
        return Info(info.displayName, info.artAsset)
    }
}