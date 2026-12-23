package com.pictag.app.data

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Compact binary codecs & zero-allocation similarity math for PicTag v9 AI features:
 * 1. IEEE-754 Float16 dense embeddings (现役：图像 emb_sem 768 维 / emb_vis 1024 维；文本塔 512 维)。
 * 2. Top-64 WD ConvNeXt v3 + JTP-3 sparse IDF vector (sorted `(tagKey: Int, weight: Float16)` = <=384 bytes).
 * 3. C2 text-bubble-masked 4x4 spatial visual signature (luma + RGB chroma + HSV 6-bin palette = 76 bytes).
 */
object AiFeatureCodec {
    /**
     * 现役图像语义向量维度：主模型 `emb_sem` 输出 768 维（Float16 = 1536 B）。
     *
     * 旧的 `SIGLIP_DIM = 512` 是历史 Chinese-CLIP 视觉塔的尺寸，早已不是现役来源；
     * 保留旧名只会误导"图像/文本同空间"的判断，因此按真实输出来命名。
     */
    const val IMAGE_SEMANTIC_DIM = 768

    /** 现役图像视觉/差分向量维度：主模型 `emb_vis` 输出 1024 维（Float16 = 2048 B）。 */
    const val IMAGE_VISUAL_DIM = 1024

    /** 现役文本塔输出维度：512 维。与 [IMAGE_SEMANTIC_DIM] 不同，两者**不在同一向量空间**。 */
    const val TEXT_SEMANTIC_DIM = 512

    /**
     * 图像语义向量与文本查询向量是否可能在同一空间。
     *
     * 维度相同只是必要条件之一；维度不同则必然不兼容，任何余弦都无意义。
     * 调用方必须据此显式降级（标签搜索），不能把全 0 相似度包装成正常语义排序。
     */
    fun validVector(bytes: ByteArray, dimensions: Int): Boolean {
        if (bytes.size != dimensions * 2) return false
        var nonzero = false
        for (idx in 1 until bytes.size step 2) {
            val high = bytes[idx].toInt() and 0x7f
            if ((high and 0x7c) == 0x7c) return false
            if (high != 0 || bytes[idx - 1].toInt() != 0) nonzero = true
        }
        return nonzero
    }

    fun semanticSpaceCompatible(imageVec: ByteArray?, textQuery: FloatArray?): Boolean {
        if (imageVec == null || textQuery == null) return false
        if (imageVec.size != textQuery.size * 2) return false
        return textQuery.size == IMAGE_SEMANTIC_DIM
    }

    const val MAX_SPARSE_ENTRIES = 64
    const val JTP_KEY_OFFSET = 0x10000
    const val BLOCK_SIGNATURE_BYTES = 76 // 2B textMask + 16B luma + 48B RGB + 8B dHash + 2B pad/hsvSummary? Wait exact below!

    fun l2Normalize(src: FloatArray): FloatArray {
        val out = src.copyOf()
        var sumSq = 0.0
        for (v in out) sumSq += v.toDouble() * v.toDouble()
        val norm = sqrt(sumSq).toFloat()
        if (norm > 1e-8f) {
            for (i in out.indices) out[i] /= norm
        }
        return out
    }

    fun encodeFloat16Vector(vec: FloatArray, normalizeFirst: Boolean = true): ByteArray {
        val src = if (normalizeFirst) l2Normalize(vec) else vec
        val bytes = ByteArray(src.size * 2)
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        for (v in src) {
            bb.putShort(floatToHalf(v))
        }
        return bytes
    }

    fun decodeFloat16Vector(bytes: ByteArray): FloatArray {
        val count = bytes.size / 2
        val out = FloatArray(count)
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until count) {
            out[i] = halfToFloat(bb.short)
        }
        return out
    }

    /** Computes dot/cosine similarity directly against a L2-normalized Float32 query without allocation. */
    fun cosineFloat16VsFloat(packed: ByteArray, queryNormalized: FloatArray): Float {
        if (packed.size != queryNormalized.size * 2 || packed.isEmpty()) return 0f
        var dot = 0.0
        var normA = 0.0
        var normB = 0.0
        for (i in queryNormalized.indices) {
            val lo = packed[2 * i].toInt() and 0xFF
            val hi = packed[2 * i + 1].toInt() and 0xFF
            val a = halfToFloat(((hi shl 8) or lo).toShort()).toDouble()
            val b = queryNormalized[i].toDouble()
            dot += a * b
            normA += a * a
            normB += b * b
        }
        val scale = kotlin.math.sqrt(normA * normB)
        return if (scale > 0.0 && scale.isFinite()) (dot / scale).coerceIn(-1.0, 1.0).toFloat() else 0f
    }

    fun cosineFloat16Pair(a: ByteArray, b: ByteArray): Float {
        // v1.2.9：向量维度可能来自不同版本的模型（512/384 → 768/1024），
        // 长度不一致时直接判定为不相似，避免按 minOf 截断后算出错误相似度。
        if (a.size != b.size) return 0f
        val dim = a.size / 2
        if (dim == 0) return 0f
        var dot = 0f
        var normA = 0f
        var normB = 0f
        var idx = 0
        for (i in 0 until dim) {
            val ha = halfToFloat((((a[idx + 1].toInt() and 0xFF) shl 8) or (a[idx].toInt() and 0xFF)).toShort())
            val hb = halfToFloat((((b[idx + 1].toInt() and 0xFF) shl 8) or (b[idx].toInt() and 0xFF)).toShort())
            dot += ha * hb
            normA += ha * ha
            normB += hb * hb
            idx += 2
        }
        val denom = sqrt(normA * normB)
        return if (denom > 1e-8f) (dot / denom).coerceIn(-1f, 1f) else 0f
    }

    /**
     * Packs up to [maxEntries] WD + JTP raw concept logits weighted by [idfWeight]
     * sorted by integer key for O(K) merge cosine comparison.
     */
    fun encodeSparseTags(
        wdProbs: FloatArray?,
        jtpProbs: FloatArray?,
        wdCategories: IntArray? = null,
        jtpCategories: StringArrayListOrNull? = null,
        minScore: Float = 0.14f,
        maxEntries: Int = MAX_SPARSE_ENTRIES,
    ): ByteArray {
        val items = ArrayList<Pair<Int, Float>>(128)
        if (wdProbs != null) {
            for (i in wdProbs.indices) {
                val p = wdProbs[i]
                if (p < minScore) continue
                val catBoost = when (wdCategories?.getOrNull(i) ?: 0) {
                    4 -> 1.45f // character
                    3 -> 1.25f // copyright
                    else -> 1.0f
                }
                items += i to (p * catBoost)
            }
        }
        if (jtpProbs != null) {
            for (i in jtpProbs.indices) {
                val p = jtpProbs[i]
                if (p < minScore) continue
                val catBoost = when (jtpCategories?.categoryAt(i)) {
                    "character", "species" -> 1.35f
                    "copyright" -> 1.25f
                    else -> 1.0f
                }
                items += (JTP_KEY_OFFSET + i) to (p * catBoost)
            }
        }
        if (items.isEmpty()) return ByteArray(0)
        items.sortByDescending { it.second }
        val top = items.take(maxEntries).sortedBy { it.first }
        var sumSq = 0.0
        for ((_, w) in top) sumSq += w * w
        val norm = sqrt(sumSq).toFloat().coerceAtLeast(1e-6f)

        val out = ByteArray(top.size * 6)
        val bb = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        for ((k, w) in top) {
            bb.putInt(k)
            bb.putShort(floatToHalf(w / norm))
        }
        return out
    }

    /** Thin adapter avoiding heavy allocations when weighting JTP categories. */
    fun interface StringArrayListOrNull {
        fun categoryAt(index: Int): String?
    }

    fun sparseCosine(a: ByteArray?, b: ByteArray?): Float {
        if (a == null || b == null || a.size < 6 || b.size < 6) return 0f
        val countA = a.size / 6
        val countB = b.size / 6
        var ia = 0
        var ib = 0
        var dot = 0f
        while (ia < countA && ib < countB) {
            val ka = readIntLE(a, ia * 6)
            val kb = readIntLE(b, ib * 6)
            when {
                ka == kb -> {
                    val wa = halfToFloat(readShortLE(a, ia * 6 + 4))
                    val wb = halfToFloat(readShortLE(b, ib * 6 + 4))
                    dot += wa * wb
                    ia++
                    ib++
                }
                ka < kb -> ia++
                else -> ib++
            }
        }
        return dot.coerceIn(0f, 1f)
    }

    /**
     * Computes a compact 4x4 grid signature (76 bytes) excluding blocks dominated by C2 text bubbles:
     * - bytes 0..1: uint16 text-bubble occlusion mask (bit b = 1 when >45% of block b is text/speech bubble)
     * - bytes 2..17: 16 quantized block luma values (0..255)
     * - bytes 18..65: 16x3 quantized block RGB averages (48 bytes)
     * - bytes 66..73: 64-bit horizontal gradient dHash (little-endian Long)
     * - bytes 74..75: avg HSV saturation (0..255) and dominant hue sector variance
     */
    fun computeBlockSignature(
        bitmap: Bitmap,
        textBoxesNorm: List<RectF> = emptyList(),
    ): ByteArray {
        val sampleSize = 64
        val scaled = Bitmap.createScaledBitmap(bitmap, sampleSize, sampleSize, true)
        val pixels = IntArray(sampleSize * sampleSize)
        scaled.getPixels(pixels, 0, sampleSize, 0, 0, sampleSize, sampleSize)
        if (scaled !== bitmap) scaled.recycle()

        var textMask = 0
        val cellSize = sampleSize / 4 // 16x16 per cell
        for (by in 0 until 4) {
            for (bx in 0 until 4) {
                val cellIdx = by * 4 + bx
                val cx1 = bx * 0.25f
                val cy1 = by * 0.25f
                val cx2 = cx1 + 0.25f
                val cy2 = cy1 + 0.25f
                var coveredArea = 0f
                for (box in textBoxesNorm) {
                    val ix1 = maxOf(cx1, box.left)
                    val iy1 = maxOf(cy1, box.top)
                    val ix2 = minOf(cx2, box.right)
                    val iy2 = minOf(cy2, box.bottom)
                    if (ix2 > ix1 && iy2 > iy1) {
                        coveredArea += (ix2 - ix1) * (iy2 - iy1)
                    }
                }
                if (coveredArea / (0.25f * 0.25f) >= 0.45f) {
                    textMask = textMask or (1 shl cellIdx)
                }
            }
        }

        val out = ByteArray(76)
        out[0] = (textMask and 0xFF).toByte()
        out[1] = ((textMask ushr 8) and 0xFF).toByte()

        var satSum = 0f
        var hueWeightSum = 0f
        val hsv = FloatArray(3)
        for (by in 0 until 4) {
            for (bx in 0 until 4) {
                val cellIdx = by * 4 + bx
                var rAcc = 0L
                var gAcc = 0L
                var bAcc = 0L
                var lAcc = 0L
                val x0 = bx * cellSize
                val y0 = by * cellSize
                for (y in y0 until y0 + cellSize) {
                    val row = y * sampleSize
                    for (x in x0 until x0 + cellSize) {
                        val px = pixels[row + x]
                        val r = (px ushr 16) and 0xFF
                        val g = (px ushr 8) and 0xFF
                        val b = px and 0xFF
                        rAcc += r
                        gAcc += g
                        bAcc += b
                        lAcc += (299L * r + 587L * g + 114L * b) / 1000L
                    }
                }
                val n = (cellSize * cellSize).toLong()
                val rAvg = (rAcc / n).toInt().coerceIn(0, 255)
                val gAvg = (gAcc / n).toInt().coerceIn(0, 255)
                val bAvg = (bAcc / n).toInt().coerceIn(0, 255)
                val lAvg = (lAcc / n).toInt().coerceIn(0, 255)
                out[2 + cellIdx] = lAvg.toByte()
                val rgbBase = 18 + cellIdx * 3
                out[rgbBase] = rAvg.toByte()
                out[rgbBase + 1] = gAvg.toByte()
                out[rgbBase + 2] = bAvg.toByte()
                if ((textMask and (1 shl cellIdx)) == 0) {
                    Color.RGBToHSV(rAvg, gAvg, bAvg, hsv)
                    satSum += hsv[1]
                    hueWeightSum += 1f
                }
            }
        }

        // 9x8 downsampled horizontal gradient dHash (center-weighted from 64x64 pixels)
        var dHash = 0L
        for (row in 0 until 8) {
            val sy = row * 8 + 4
            var prev = lumaAt(pixels[sy * sampleSize + 3])
            for (col in 0 until 8) {
                val sx = (col + 1) * 7 + 4
                val cur = lumaAt(pixels[sy * sampleSize + sx])
                if (cur > prev) {
                    dHash = dHash or (1L shl (row * 8 + col))
                }
                prev = cur
            }
        }
        val bb = ByteBuffer.wrap(out, 66, 8).order(ByteOrder.LITTLE_ENDIAN)
        bb.putLong(dHash)
        out[74] = if (hueWeightSum > 0f) ((satSum / hueWeightSum) * 255f).toInt().coerceIn(0, 255).toByte() else 0
        out[75] = textMask.countOneBits().toByte()
        return out
    }

    /**
     * Computes structural + chroma similarity between two [blockHash] signatures after masking out
     * any 4x4 blocks covered by text bubbles in either image. Returns `[0f, 1f]`.
     */
    fun maskedBlockSimilarity(a: ByteArray?, b: ByteArray?): Float {
        if (a == null || b == null || a.size < 74 || b.size < 74) return 0f
        val maskA = (a[0].toInt() and 0xFF) or ((a[1].toInt() and 0xFF) shl 8)
        val maskB = (b[0].toInt() and 0xFF) or ((b[1].toInt() and 0xFF) shl 8)
        val combinedMask = maskA or maskB

        var validBlocks = 0
        var lumaDiffSum = 0f
        var rgbDiffSum = 0f
        for (cellIdx in 0 until 16) {
            if ((combinedMask and (1 shl cellIdx)) != 0) continue
            validBlocks++
            val la = a[2 + cellIdx].toInt() and 0xFF
            val lb = b[2 + cellIdx].toInt() and 0xFF
            lumaDiffSum += abs(la - lb) / 255f

            val base = 18 + cellIdx * 3
            val dr = abs((a[base].toInt() and 0xFF) - (b[base].toInt() and 0xFF))
            val dg = abs((a[base + 1].toInt() and 0xFF) - (b[base + 1].toInt() and 0xFF))
            val db = abs((a[base + 2].toInt() and 0xFF) - (b[base + 2].toInt() and 0xFF))
            rgbDiffSum += (dr + dg + db) / (3f * 255f)
        }

        // Fall back to all 16 blocks if dialogue bubbles occlude almost the entire canvas
        val blockSim = if (validBlocks >= 4) {
            val meanChromaDiff = rgbDiffSum / validBlocks
            val meanLumaDiff = lumaDiffSum / validBlocks
            (1f - (meanChromaDiff * 0.65f + meanLumaDiff * 0.35f) * 2.2f).coerceIn(0f, 1f)
        } else {
            var allRgb = 0f
            for (cellIdx in 0 until 16) {
                val base = 18 + cellIdx * 3
                val dr = abs((a[base].toInt() and 0xFF) - (b[base].toInt() and 0xFF))
                val dg = abs((a[base + 1].toInt() and 0xFF) - (b[base + 1].toInt() and 0xFF))
                val db = abs((a[base + 2].toInt() and 0xFF) - (b[base + 2].toInt() and 0xFF))
                allRgb += (dr + dg + db) / (3f * 255f)
            }
            (1f - (allRgb / 16f) * 2.2f).coerceIn(0f, 1f)
        }

        val dHashA = readLongLE(a, 66)
        val dHashB = readLongLE(b, 66)
        val hamming = java.lang.Long.bitCount(dHashA xor dHashB)
        val dHashSim = (1f - hamming / 64f).coerceIn(0f, 1f)
        return (blockSim * 0.62f + dHashSim * 0.38f).coerceIn(0f, 1f)
    }

    /**
     * Strict full-canvas 4x4 + dHash exact-content matcher for lossless / re-encode dedup (#4).
     * Checks ALL 16 cells without bubble masking so localized text/expression edits are never
     * conflated with identical files.
     */
    fun strictBlockExactMatch(a: ByteArray?, b: ByteArray?): Boolean {
        if (a == null || b == null || a.size < 74 || b.size < 74) return false
        for (cellIdx in 0 until 16) {
            val lumaDiff = abs((a[2 + cellIdx].toInt() and 0xFF) - (b[2 + cellIdx].toInt() and 0xFF))
            if (lumaDiff > 12) return false
            val base = 18 + cellIdx * 3
            val dr = abs((a[base].toInt() and 0xFF) - (b[base].toInt() and 0xFF))
            val dg = abs((a[base + 1].toInt() and 0xFF) - (b[base + 1].toInt() and 0xFF))
            val db = abs((a[base + 2].toInt() and 0xFF) - (b[base + 2].toInt() and 0xFF))
            if (dr > 14 || dg > 14 || db > 14) return false
        }
        val dHashA = readLongLE(a, 66)
        val dHashB = readLongLE(b, 66)
        return java.lang.Long.bitCount(dHashA xor dHashB) <= 1
    }

    fun nearDuplicateStructureMatches(a: ByteArray?, b: ByteArray?): Boolean {
        if (a == null || b == null || a.size < 74 || b.size < 74) return false
        val gradientDistance = java.lang.Long.bitCount(readLongLE(a, 66) xor readLongLE(b, 66))
        return gradientDistance <= 10 && maskedBlockSimilarity(a, b) >= 0.87f
    }

    /**
     * Local-diff detector (#5): scores images sharing >=10/16 locked 4x4 regions while differing in
     * 1..6 localized cells (face/expression/clothing/censor/dialogue alt-art edits).
     */
    fun localDiffSignatureScore(a: ByteArray?, b: ByteArray?): Float {
        if (a == null || b == null || a.size < 74 || b.size < 74) return 0f
        var sameCells = 0
        for (cellIdx in 0 until 16) {
            val la = a[2 + cellIdx].toInt() and 0xFF
            val lb = b[2 + cellIdx].toInt() and 0xFF
            val base = 18 + cellIdx * 3
            val dr = abs((a[base].toInt() and 0xFF) - (b[base].toInt() and 0xFF))
            val dg = abs((a[base + 1].toInt() and 0xFF) - (b[base + 1].toInt() and 0xFF))
            val db = abs((a[base + 2].toInt() and 0xFF) - (b[base + 2].toInt() and 0xFF))
            if (abs(la - lb) <= 11 && (dr + dg + db) <= 42) {
                sameCells++
            }
        }
        val changedCells = 16 - sameCells
        return when {
            sameCells == 16 -> 0.95f
            sameCells >= 10 && changedCells in 1..6 ->
                (0.76f + (sameCells - 10) * 0.032f).coerceIn(0f, 0.96f)
            else -> 0f
        }
    }

    private fun lumaAt(px: Int): Int {
        val r = (px ushr 16) and 0xFF
        val g = (px ushr 8) and 0xFF
        val b = px and 0xFF
        return (299 * r + 587 * g + 114 * b) / 1000
    }

    private fun readIntLE(arr: ByteArray, offset: Int): Int =
        (arr[offset].toInt() and 0xFF) or
            ((arr[offset + 1].toInt() and 0xFF) shl 8) or
            ((arr[offset + 2].toInt() and 0xFF) shl 16) or
            ((arr[offset + 3].toInt() and 0xFF) shl 24)

    private fun readShortLE(arr: ByteArray, offset: Int): Short =
        ((arr[offset].toInt() and 0xFF) or ((arr[offset + 1].toInt() and 0xFF) shl 8)).toShort()

    private fun readLongLE(arr: ByteArray, offset: Int): Long =
        ByteBuffer.wrap(arr, offset, 8).order(ByteOrder.LITTLE_ENDIAN).long

    /** Standard IEEE-754 Float32 -> Float16 conversion (pure JVM/Kotlin, works on API 26+). */
    fun floatToHalf(value: Float): Short {
        val fbits = java.lang.Float.floatToRawIntBits(value)
        val sign = (fbits ushr 16) and 0x8000
        var valBits = (fbits and 0x7FFFFFFF) + 0x1000
        if (valBits >= 0x47800000) {
            return if ((fbits and 0x7FFFFFFF) >= 0x47800000) {
                if (valBits < 0x7F800000) {
                    (sign or 0x7C00).toShort()
                } else {
                    (sign or 0x7C00 or ((fbits and 0x007FFFFF) ushr 13)).toShort()
                }
            } else {
                (sign or 0x7BFF).toShort()
            }
        }
        if (valBits >= 0x38800000) {
            return (sign or ((valBits - 0x38000000) ushr 13)).toShort()
        }
        if (valBits < 0x33000000) {
            return sign.toShort()
        }
        valBits = (fbits and 0x7FFFFFFF) ushr 23
        return (sign or ((((fbits and 0x007FFFFF) or 0x00800000) + (0x800000 ushr (valBits - 102))) ushr (126 - valBits))).toShort()
    }

    /** Standard IEEE-754 Float16 -> Float32 conversion (pure JVM/Kotlin, works on API 26+). */
    fun halfToFloat(half: Short): Float {
        val h = half.toInt() and 0xFFFF
        var mant = h and 0x03FF
        var exp = h and 0x7C00
        if (exp == 0x7C00) {
            exp = 0x3FC00
        } else if (exp != 0) {
            exp += 0x1C000
            if (mant == 0 && exp > 0x1C400) {
                return java.lang.Float.intBitsToFloat(((h and 0x8000) shl 16) or (exp shl 13) or 0x03FF)
            }
        } else if (mant != 0) {
            exp = 0x1C400
            do {
                mant = mant shl 1
                exp -= 0x400
            } while ((mant and 0x0400) == 0)
            mant = mant and 0x03FF
        }
        return java.lang.Float.intBitsToFloat(((h and 0x8000) shl 16) or ((exp or mant) shl 13))
    }
}
