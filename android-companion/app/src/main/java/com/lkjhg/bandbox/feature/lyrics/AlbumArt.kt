package com.lkjhg.bandbox.feature.lyrics

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.IOException

internal data class AlbumArt(val image: Bitmap, val width: Int, val height: Int) {
    suspend fun background(): List<String> = withContext(Dispatchers.Default) {
        val sample = Bitmap.createScaledBitmap(image, 64, 64, true)
        try {
            val pixels = IntArray(64 * 64)
            sample.getPixels(pixels, 0, 64, 0, 0, 64, 64)
            albumPalette(pixels)
        } finally {
            if (sample !== image) sample.recycle()
        }
    }
}

/** Weight the top, middle and bottom of the artwork separately. Prefer distinct, saturated clusters. */
internal fun albumPalette(pixels: IntArray): List<String> {
    val weights = Array(3) { IntArray(512) }
    val sums = Array(3) { IntArray(512) }
    val counts = IntArray(512)
    for ((index, pixel) in pixels.withIndex()) {
        if (pixel ushr 24 < 128) continue
        val r = pixel shr 16 and 255
        val g = pixel shr 8 and 255
        val b = pixel and 255
        val bin = (r shr 5) * 64 + (g shr 5) * 8 + (b shr 5)
        counts[bin]++
        sums[0][bin] += r
        sums[1][bin] += g
        sums[2][bin] += b
        val weight = 12 + maxOf(r, g, b) - minOf(r, g, b)
        val zone = index * 3 / pixels.size
        for (i in 0..2) weights[i][bin] += weight * (if (i == zone) 6 else 1)
    }
    val bins = counts.indices.filter { counts[it] > 0 }
    if (bins.isEmpty()) return listOf("#34476A", "#202A43", "#0C1424")
    val chosen = mutableListOf<Int>()
    for (zone in 0..2) {
        val best = bins.maxBy { bin ->
            val distance = chosen.minOfOrNull { other ->
                sums.sumOf { channel ->
                    kotlin.math.abs(channel[bin] / counts[bin] - channel[other] / counts[other])
                }
            } ?: 180
            weights[zone][bin] * (24L + distance.coerceAtMost(180))
        }
        chosen.add(best)
    }
    // Limit brightness around the active lyric. Even a monochrome cover gets a tonal gradient.
    val peaks = intArrayOf(112, 68, 37)
    return chosen.mapIndexed { i, bin ->
        val rgb = sums.map { it[bin] / counts[bin] }
        val peak = rgb.max()
        val luma = (rgb[0] * 3 + rgb[1] * 6 + rgb[2]) / 10
        val limit = minOf(peaks[i], peaks[i] * 65 * (peak + 8) / (100 * (luma + 8)))
        rgb.joinToString("", prefix = "#") {
            val channel = 6 + (it + 8) * (limit - 6) / (peak + 8)
            channel.toString(16).padStart(2, '0').uppercase()
        }
    }
}

internal class AlbumArtLoader {
    private val permits = Semaphore(3)
    private val cache = object : LruCache<String, AlbumArt>(12 * 1024 * 1024) {
        override fun sizeOf(key: String, value: AlbumArt) = value.image.allocationByteCount
    }

    suspend fun load(song: OnlineSong): AlbumArt = permits.withPermit {
        cache.get(song.coverUrl) ?: withContext(Dispatchers.IO) {
            val referer = if (song.source == LyricsSource.QQ) "https://y.qq.com/" else "https://music.163.com/"
            val bytes = requestBytes(LyricsRequest(song.coverUrl, referer), 8 * 1024 * 1024)
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            val width = options.outWidth
            val height = options.outHeight
            if (width !in 1..16384 || height !in 1..16384) throw IOException("图片尺寸异常")
            options.inJustDecodeBounds = false
            options.inSampleSize = 1
            while (maxOf(width, height) / options.inSampleSize > 640) options.inSampleSize *= 2
            val image = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                ?: throw IOException("无法解码封面")
            AlbumArt(image, width, height).also { cache.put(song.coverUrl, it) }
        }
    }
}
