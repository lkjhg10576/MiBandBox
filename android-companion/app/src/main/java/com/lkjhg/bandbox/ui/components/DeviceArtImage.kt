package com.lkjhg.bandbox.ui.components

import android.content.Context
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import com.lkjhg.bandbox.core.device.DeviceArtCatalog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 按设备名加载 `assets/device_art/<asset>.webp`，供首页 Hero 卡显示。
 *
 * - 设备名 → [DeviceArtCatalog.match] 在组合线程完成（数据量小），解码放 IO 线程；
 * - 命中缓存直接出图，避免每次回到首页都重新解码；
 * - 未匹配 / 资源缺失 / 解码失败统一返回 null，由调用方回退到内置矢量插画。
 */
@Composable
fun rememberDeviceArtImage(deviceName: String?): ImageBitmap? {
    val art = remember(deviceName) { DeviceArtCatalog.match(deviceName) }
    return rememberDeviceArtByAsset(art?.asset)
}

/**
 * 直接按资源名加载 `assets/device_art/<asset>.webp`（备份来源机型等已知资源场景），
 * 不走设备名匹配；null / 资源缺失 / 解码失败返回 null。
 */
@Composable
fun rememberDeviceArtByAsset(asset: String?): ImageBitmap? {
    val context = LocalContext.current
    val state by produceState<ImageBitmap?>(
        initialValue = asset?.let { DeviceArtCache.get(it) },
        key1 = asset,
    ) {
        value = if (asset == null) {
            null
        } else {
            DeviceArtCache.load(context.applicationContext, asset)
        }
    }
    return state
}

private object DeviceArtCache {
    /** 按解码后字节数计容量（上限 6MB），避免只按张数计量时大分辨率 WebP 常驻过多原生内存。 */
    private const val MAX_CACHE_BYTES = 6 * 1024 * 1024
    private val cache = object : LruCache<String, ImageBitmap>(MAX_CACHE_BYTES) {
        override fun sizeOf(key: String, value: ImageBitmap): Int {
            return value.width * value.height * 4
        }
    }

    fun get(asset: String): ImageBitmap? = cache.get(asset)

    suspend fun load(context: Context, asset: String): ImageBitmap? {
        cache.get(asset)?.let { return it }
        return withContext(Dispatchers.IO) {
            val bitmap = runCatching {
                context.assets.open("device_art/$asset.webp").use { stream ->
                    BitmapFactory.decodeStream(stream)?.asImageBitmap()
                }
            }.getOrNull()
            if (bitmap != null) cache.put(asset, bitmap)
            bitmap
        }
    }
}