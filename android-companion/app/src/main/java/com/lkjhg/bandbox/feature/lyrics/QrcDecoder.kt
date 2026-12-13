package com.lkjhg.bandbox.feature.lyrics

import java.util.Base64
import java.util.zip.InflaterInputStream

/**
 * QQ Music online QRC. Adapted from Replica0110/Lyrico-Plugins, qq/source.js
 * (Apache-2.0, see assets/licenses). Rewritten with table-driven permutations.
 * QRC uses little-endian 32-bit halves, altered S-boxes and a shifted right key
 * half. A standard DESede cipher does not decode this wire format.
 */
internal object QrcDecoder {
    private val sBoxes = listOf(
        "e4d12fb83a6c59070f74e2d1a6cb953841e8d62bfc973a50fc8249175b3ea06d",
        "f18e6b34972dc05a3d47f28fc01a69b50e7ba4d158c6932fd8a13f42b67c05e9",
        "a09e63f51dc7b428d709346a285ecbf1d6498f30b12c5ae71ad069874fe3b52c",
        "7de3069a1285bc4fd8b56f03472c1ae9a690cb7df13e52843f06aad8945bc72e",
        "2c417ab6853fd0e9eb2c47d150fa3986421bad78f9c5630eb8c71e2d6f09a453",
        "c1af92680d34e75baf427c9561de0b389ef528c3704a1db6432c95fabe17608d",
        "4b2ef08d3c975a61d0b7491ae35c2f8614bdc37eaf6805926bd814a7950fe23c",
        "d2846fb1a93e50c71fd8a374c56b0e927b419ce206adf35821e74a8dfc90356b",
    )
    private val initial = IntArray(64) { i -> 56 - (i % 8) * 8 + (i / 8 % 4) * 2 + 1 - i / 32 }
    private val inverse = IntArray(64) { initial.indexOf(it) }
    private val expansion = IntArray(48) { (it / 6 * 4 + it % 6 + 31) % 32 }
    private val permutation = intArrayOf(
        15, 6, 19, 20, 28, 11, 27, 16, 0, 14, 22, 25, 4, 17, 30, 9,
        1, 7, 23, 13, 31, 26, 2, 8, 18, 12, 29, 5, 21, 10, 3, 24,
    )

    private fun select(value: Long, bits: Int, indices: IntArray): Long {
        var result = 0L
        for (i in indices) result = (result shl 1) or ((value ushr (bits - i - 1)) and 1)
        return result
    }

    private fun block(bytes: ByteArray, start: Int): Long {
        var value = 0L
        for (i in 0..7) value = (value shl 8) or (bytes[start + (i xor 3)].toLong() and 255)
        return value
    }

    private fun roundKeys(key: Long): LongArray {
        var left = select(key, 64, intArrayOf(
            56, 48, 40, 32, 24, 16, 8, 0, 57, 49, 41, 33, 25, 17, 9, 1, 58, 50, 42, 34, 26, 18, 10, 2, 59, 51, 43, 35,
        ))
        var right = select(key, 64, intArrayOf(
            62, 54, 46, 38, 30, 22, 14, 6, 61, 53, 45, 37, 29, 21, 13, 5, 60, 52, 44, 36, 28, 20, 12, 4, 27, 19, 11, 3,
        ))
        val indices = intArrayOf(
            13, 16, 10, 23, 0, 4, 2, 27, 14, 5, 20, 9, 22, 18, 11, 3, 25, 7, 15, 6, 26, 19, 12, 1,
            40, 51, 30, 36, 46, 54, 29, 39, 50, 44, 32, 47, 43, 48, 38, 55, 33, 52, 45, 41, 49, 35, 28, 31,
        )
        fun rotate(v: Long, n: Int) = ((v shl n) or (v ushr (28 - n))) and 0xfffffff
        return LongArray(16) { round ->
            val n = if (round == 0 || round == 1 || round == 8 || round == 15) 1 else 2
            left = rotate(left, n)
            right = rotate(right, n)
            select((left shl 28) or ((right shl 1) and 0xfffffff), 56, indices)
        }
    }

    private val keys = "!@#)(*$%123ZXC!@!@#)(NHL".toByteArray().let {
        listOf(roundKeys(block(it, 16)).reversedArray(), roundKeys(block(it, 8)), roundKeys(block(it, 0)).reversedArray())
    }

    // Fold the final permutation into the eight 6-bit lookup tables.
    private val boxes = Array(8) { box ->
        IntArray(64) { v ->
            val index = (v and 32) or ((v and 1) shl 4) or ((v and 31) ushr 1)
            val nibble = sBoxes[box][index].digitToInt(16).toLong()
            select(nibble shl (28 - 4 * box), 32, permutation).toInt()
        }
    }

    private fun decrypt(input: Long): Long {
        val permuted = select(input, 64, initial)
        var left = (permuted ushr 32).toInt()
        var right = permuted.toInt()
        for (rounds in keys) {
            for (key in rounds) {
                val bits = select(right.toLong(), 32, expansion) xor key
                var next = left
                for (i in 0..7) next = next xor boxes[i][(bits ushr (42 - 6 * i)).toInt() and 63]
                left = right
                right = next
            }
            val tmp = left
            left = right
            right = tmp
        }
        return select((left.toLong() shl 32) or (right.toLong() and 0xffffffffL), 64, inverse)
    }

    fun decode(payload: String): String {
        val text = payload.trim().removePrefix("\uFEFF")
        if (text.startsWith('<') || text.startsWith('[')) return text
        val raw = text.filterNot { it.isWhitespace() }
        if (raw.isEmpty()) return ""
        if (!raw.all { it.digitToIntOrNull(16) != null }) {
            return Base64.getDecoder().decode(raw).toString(Charsets.UTF_8).removePrefix("\uFEFF")
        }
        require(raw.length % 16 == 0 && raw.length <= 512 * 1024)
        val bytes = ByteArray(raw.length / 2) { i ->
            (raw[i * 2].digitToInt(16) * 16 + raw[i * 2 + 1].digitToInt(16)).toByte()
        }
        for (start in bytes.indices step 8) {
            val value = decrypt(block(bytes, start))
            for (i in 0..7) bytes[start + (i xor 3)] = (value ushr (56 - i * 8)).toByte()
        }
        return InflaterInputStream(bytes.inputStream()).use {
            it.readLyricsBytes(512 * 1024).toString(Charsets.UTF_8).removePrefix("\uFEFF")
        }
    }
}
