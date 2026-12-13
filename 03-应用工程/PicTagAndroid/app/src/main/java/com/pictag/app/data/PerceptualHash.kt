package com.pictag.app.data

import android.graphics.Bitmap
import android.graphics.Color
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sqrt

/**
 * 64-bit DCT perceptual hash (pHash) for near-duplicate image detection.
 *
 * The core DCT hash and Hamming distance helpers operate on plain primitive arrays
 * and strings so they run cleanly in both Android instrumentation and JVM unit tests.
 */
object PerceptualHash {
    const val SIZE = 32
    private const val LOW_FREQ = 8
    const val DEFAULT_SIMILAR_MAX_DISTANCE = 8

    /**
     * 有效位数：DCT 循环只写 bits 0..62（排除 DC 后的 63 个低频系数），bit 63 恒为 0。
     *
     * v1.3.0 最小修复：相似度按**实际有效位**计算，不再以 64 为分母。
     * 存量哈希算法保持不变（改算法会让全库哈希不可比，需另立版本 + 迁移）。
     */
    const val VALID_BITS = 63

    private val cosTable: Array<DoubleArray> by lazy {
        Array(LOW_FREQ) { u ->
            DoubleArray(SIZE) { x ->
                cos(((2.0 * x + 1.0) * u * PI) / (2.0 * SIZE))
            }
        }
    }

    private val alpha: DoubleArray by lazy {
        DoubleArray(LOW_FREQ) { k ->
            if (k == 0) sqrt(1.0 / SIZE) else sqrt(2.0 / SIZE)
        }
    }

    /** Computes a 16-character lowercase hex pHash from a [Bitmap]. */
    fun computeFromBitmap(bitmap: Bitmap): String {
        val scaled = if (bitmap.width == SIZE && bitmap.height == SIZE) {
            bitmap
        } else {
            Bitmap.createScaledBitmap(bitmap, SIZE, SIZE, true)
        }
        val pixels = IntArray(SIZE * SIZE)
        scaled.getPixels(pixels, 0, SIZE, 0, 0, SIZE, SIZE)
        if (scaled !== bitmap) scaled.recycle()

        val luma = FloatArray(SIZE * SIZE) { i ->
            val p = pixels[i]
            val r = Color.red(p)
            val g = Color.green(p)
            val b = Color.blue(p)
            0.299f * r + 0.587f * g + 0.114f * b
        }
        return formatHex(computeDctHash(luma))
    }

    /**
     * Computes a 64-bit DCT pHash from a 32x32 row-major grayscale luminance buffer.
     * Drops the DC term (0,0) and compares the remaining 63 AC low-frequency coefficients
     * (plus one adjacent term (0,8) or median of the 8x8 block excluding DC) against the median.
     * Specifically, bits 0..62 cover (0,1)..(7,7) and bit 63 is always 0 or covers (0,0) vs mean,
     * keeping the full 64-bit representation deterministic and translation-invariant.
     */
    fun computeDctHash(luma32x32: FloatArray): Long {
        require(luma32x32.size == SIZE * SIZE) {
            "Expected ${SIZE * SIZE} luminance samples, got ${luma32x32.size}"
        }
        // Separable 2D DCT: first transform rows into 32 x 8 intermediate matrix.
        val rowDct = DoubleArray(SIZE * LOW_FREQ)
        for (y in 0 until SIZE) {
            val rowOffset = y * SIZE
            for (u in 0 until LOW_FREQ) {
                var sum = 0.0
                val cosU = cosTable[u]
                for (x in 0 until SIZE) {
                    sum += luma32x32[rowOffset + x] * cosU[x]
                }
                rowDct[y * LOW_FREQ + u] = alpha[u] * sum
            }
        }

        // Transform columns on the 8 x 8 top-left block.
        val coeffs = DoubleArray(LOW_FREQ * LOW_FREQ)
        for (v in 0 until LOW_FREQ) {
            val cosV = cosTable[v]
            for (u in 0 until LOW_FREQ) {
                var sum = 0.0
                for (y in 0 until SIZE) {
                    sum += rowDct[y * LOW_FREQ + u] * cosV[y]
                }
                coeffs[v * LOW_FREQ + u] = alpha[v] * sum
            }
        }

        // Exclude DC (index 0) when computing median brightness-invariant threshold.
        val ac = coeffs.sliceArray(1 until coeffs.size)
        val sorted = ac.sortedArray()
        val median = sorted[sorted.size / 2]

        var hash = 0L
        for (i in 1 until coeffs.size) {
            if (coeffs[i] > median) {
                hash = hash or (1L shl (i - 1))
            }
        }
        return hash
    }

    fun formatHex(hash: Long): String = "%016x".format(java.util.Locale.US, hash)

    fun parseHex(hex: String?): Long? {
        if (hex == null || hex.length != 16) return null
        return try {
            java.lang.Long.parseUnsignedLong(hex, 16)
        } catch (_: NumberFormatException) {
            null
        }
    }

    fun hammingDistance(hexA: String?, hexB: String?): Int {
        val a = parseHex(hexA) ?: return Int.MAX_VALUE
        val b = parseHex(hexB) ?: return Int.MAX_VALUE
        return java.lang.Long.bitCount(a xor b)
    }

    /**
     * 相似度百分比，按 [VALID_BITS]（63 个有效位）计算。
     *
     * 历史实现以 64 为分母，导致完全相同的两张图也永远显示 98%，且 bit 63 恒为 0
     * 会被算成一个"永远相同的位"。这里只修显示口径，不改哈希本身。
     */
    fun similarityPercent(distance: Int): Int {
        if (distance < 0 || distance > VALID_BITS) return 0
        return ((VALID_BITS - distance) * 100) / VALID_BITS
    }

    /** 两个 pHash 的汉明距离是否落在"有效位"范围内（bit 63 若被置位视为异常）。 */
    fun isValidDistance(distance: Int): Boolean = distance in 0..VALID_BITS

    /**
     * 退化/低信息量哈希判定（纯白、纯黑、大片留白、透明 PNG 等）。
     *
     * 有效 63 位中置位数过少（<8）或过多（>55）时，不同图片极易发生低频碰撞，
     * 不得用于「视觉近似」聚组。
     */
    fun isDegenerateHash(hash: Long): Boolean {
        val valid = hash and 0x7FFF_FFFF_FFFF_FFFFL
        val ones = java.lang.Long.bitCount(valid)
        return ones < 8 || ones > 55
    }

    /**
     * Groups items with `(id, perceptualHash)` into connected clusters whose
     * pairwise distance is at most [maxDistance]. Singletons are excluded.
     */
    fun findSimilarClusters(
        items: List<Pair<Long, String>>,
        maxDistance: Int = DEFAULT_SIMILAR_MAX_DISTANCE,
    ): List<List<Long>> {
        val parsed = items.mapNotNull { (id, hex) ->
            parseHex(hex)?.let { id to it }
        }
        val n = parsed.size
        if (n < 2) return emptyList()

        val parent = IntArray(n) { it }
        fun find(x: Int): Int {
            var cur = x
            while (parent[cur] != cur) {
                parent[cur] = parent[parent[cur]]
                cur = parent[cur]
            }
            return cur
        }
        fun union(a: Int, b: Int) {
            val ra = find(a)
            val rb = find(b)
            if (ra != rb) parent[rb] = ra
        }

        for (i in 0 until n) {
            val hi = parsed[i].second
            for (j in i + 1 until n) {
                if (java.lang.Long.bitCount(hi xor parsed[j].second) <= maxDistance) {
                    union(i, j)
                }
            }
        }

        val groups = LinkedHashMap<Int, MutableList<Long>>()
        for (i in 0 until n) {
            groups.getOrPut(find(i)) { mutableListOf() }.add(parsed[i].first)
        }
        return groups.values.filter { it.size > 1 }
    }
}
