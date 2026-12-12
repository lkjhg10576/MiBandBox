package com.lkjhg.bandbox.core.device

import java.text.Normalizer

/**
 * 设备样式图目录：把小米穿戴 SDK 上报的设备名（`ConnectedDevice.name`，如
 * 「小米手环 10」「Xiaomi Smart Band 9」「XIAOMI Watch S4 41mm」）匹配到
 * `assets/device_art/<asset>.webp`，供首页 Hero 卡显示对应机型外观。
 *
 * 机型与别名数据由 `scripts/prepare-device-art.py` 生成到 [DeviceArtData]，
 * 不要手改；匹配规则在本文件。
 */
object DeviceArtCatalog {

    /** 一台机型的样式图。[asset] 对应 assets/device_art 下的文件名（不含扩展名）。 */
    data class Art(
        val asset: String,
        val displayName: String,
        val aliases: List<String>,
    )

    val arts: List<Art> = DeviceArtData.arts

    private val normalizedArts: List<Pair<Art, List<String>>> = arts.map { art ->
        art to art.aliases
            .map(::normalizeAlias)
            .filter { it.isNotEmpty() }
            .distinct()
    }

    /**
     * 按设备名匹配样式图；无匹配返回 null（调用方回退到内置矢量插画）。
     *
     * 规则：规范化后「整名相等」优先，其次是「包含别名」；同档内别名越长越优先。
     * 变体名（Pro / 陶瓷 / NFC / 42mm / 原神）天然比基础名长，因此变体不会被
     * 基础图抢走；只有图包里没有基础图的旧机型，基础名才挂在唯一代表图上。
     */
    fun match(deviceName: String?): Art? {
        val name = normalizeAlias(deviceName ?: return null)
        if (name.isEmpty()) return null
        var best: Art? = null
        var bestScore = -1
        for ((art, aliases) in normalizedArts) {
            for (alias in aliases) {
                val score = when {
                    name == alias -> EXACT_SCORE + alias.length
                    name.contains(alias) -> CONTAINS_SCORE + alias.length
                    else -> -1
                }
                if (score > bestScore) {
                    bestScore = score
                    best = art
                }
            }
        }
        return best
    }

    /**
     * 设备名规范化：全角转半角、小写、去掉模拟器标记，只保留字母与数字。
     * 中文机型名里的空格 / 括号 / NFC 等分隔符都被抹平，所以
     * 「小米手环 10（模拟）」「小米手环10 Pro」「Xiaomi Smart Band 10 Pro」
     * 都能按同一个键比较。
     */
    internal fun normalizeAlias(raw: String): String =
        Normalizer.normalize(raw, Normalizer.Form.NFKC)
            .lowercase()
            .replace("模拟", "")
            .replace("mock", "")
            .filter { it.isLetterOrDigit() }

    private const val EXACT_SCORE = 10_000
    private const val CONTAINS_SCORE = 1_000
}