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

    fun similarityPercent(distance: Int): Int {
        if (distance < 0 || distance > 64) return 0
        return ((64 - distance) * 100) / 64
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
