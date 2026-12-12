package com.pictag.app.data

import android.content.Context
import java.io.BufferedReader

/**
 * B2 新一代模型的**纯函数预处理**与分词器。
 *
 * 之所以把预处理写成"输入 IntArray / 输出 FloatArray"的纯函数（而不是直接吃 Bitmap），
 * 是为了能在 JVM 单测里和 Python 参考实现逐位对拍：单测环境没有 Android 图形栈，
 * 也跑不了 onnxruntime-android，但预处理和分词是所有数值差异的源头，必须能被锁死。
 */
object VisionPreprocess {
    const val INPUT_SIZE = 224
    private const val PRECISION_BITS = 22

    /** Chinese-CLIP 归一化常数（semantic_vision_q8）。 */
    val CLIP_MEAN = floatArrayOf(0.48145466f, 0.4578275f, 0.40821073f)
    val CLIP_STD = floatArrayOf(0.26862954f, 0.26130258f, 0.27577711f)

    /** ImageNet 归一化常数（dinov2_small_q8）。 */
    val IMAGENET_MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
    val IMAGENET_STD = floatArrayOf(0.229f, 0.224f, 0.225f)

    /**
     * 把 [srcPixels]（ARGB_8888，行优先，宽 [srcW] 高 [srcH]）重采样到 224×224，
     * 并按 [mean]/[std] 归一化后写成 NCHW（3 × 224 × 224）到 [out]。
     *
     * 重采样与 PIL 的 `Image.resize(..., BICUBIC)` 对齐（模型导出时用的是 bicubic）：
     * - 中心对齐坐标：center = (i + 0.5) * src/dst；
     * - Catmull-Rom（a = -0.5）三次卷积核；
     * - 缩小时按比例放大核支撑（抗锯齿），放大时支撑保持 2。
     * 这三点是"Python 参考实现 vs Kotlin 实现"最容易差出半个像素的地方，必须写死。
     */
    fun buildNchw(
        srcPixels: IntArray,
        srcW: Int,
        srcH: Int,
        mean: FloatArray,
        std: FloatArray,
        out: FloatArray = FloatArray(3 * INPUT_SIZE * INPUT_SIZE),
    ): FloatArray {
        require(srcW > 0 && srcH > 0) { "bad size $srcW x $srcH" }
        val size = INPUT_SIZE
        val plane = size * size
        require(out.size >= plane * 3) { "out too small: ${out.size}" }

        // 1) 横向：srcW -> size，得到 size × srcH 的中间缓冲（RGB 三通道）
        val tmp = IntArray(size * srcH * 3)
        val xw = resampleWeights(srcW, size)
        for (y in 0 until srcH) {
            val rowBase = y * srcW
            for (x in 0 until size) {
                val w = xw[x]
                var r = 1L shl (PRECISION_BITS - 1)
                var g = 1L shl (PRECISION_BITS - 1)
                var b = 1L shl (PRECISION_BITS - 1)
                for (k in w.start until w.end) {
                    val p = srcPixels[rowBase + k]
                    val wk = w.weights[k - w.start].toLong()
                    r += ((p ushr 16) and 0xFF).toLong() * wk
                    g += ((p ushr 8) and 0xFF).toLong() * wk
                    b += (p and 0xFF).toLong() * wk
                }
                val o = (y * size + x) * 3
                tmp[o] = clip8(r)
                tmp[o + 1] = clip8(g)
                tmp[o + 2] = clip8(b)
            }
        }

        // 2) 纵向：srcH -> size，同时归一化并写 NCHW
        val yw = resampleWeights(srcH, size)
        for (y in 0 until size) {
            val w = yw[y]
            for (x in 0 until size) {
                var r = 1L shl (PRECISION_BITS - 1)
                var g = 1L shl (PRECISION_BITS - 1)
                var b = 1L shl (PRECISION_BITS - 1)
                for (k in w.start until w.end) {
                    val o = (k * size + x) * 3
                    val wk = w.weights[k - w.start].toLong()
                    r += tmp[o].toLong() * wk
                    g += tmp[o + 1].toLong() * wk
                    b += tmp[o + 2].toLong() * wk
                }
                val i = y * size + x
                out[i] = (clip8(r) / 255f - mean[0]) / std[0]
                out[plane + i] = (clip8(g) / 255f - mean[1]) / std[1]
                out[plane * 2 + i] = (clip8(b) / 255f - mean[2]) / std[2]
            }
        }
        return out
    }

    private class Tap(val start: Int, val end: Int, val weights: IntArray)

    /**
     * 生成与 PIL 完全一致的采样区间与**定点**权重。
     *
     * PIL 的 8 位重采样用的是 22 位定点卷积核（权重取整成 int32、累加时带半个 LSB 的舍入偏置）。
     * 如果这里用 double 累加，结果会和参考实现差 0.01%——对拍能过，但做不到逐位一致，
     * 而预处理一旦和训练/导出时不一致，语义检索的召回会悄悄变差。
     */
    private fun resampleWeights(srcSize: Int, dstSize: Int): Array<Tap> {
        val scale = srcSize.toDouble() / dstSize.toDouble()
        val support = 2.0 * maxOf(1.0, scale)
        val fscale = maxOf(1.0, scale)
        val taps = Array(dstSize) { IntArray(0) }
        val starts = IntArray(dstSize)
        val ends = IntArray(dstSize)
        for (i in 0 until dstSize) {
            val center = (i + 0.5) * scale
            var xmin = (center - support + 0.5).toInt()
            var xmax = (center + support + 0.5).toInt()
            if (xmin < 0) xmin = 0
            if (xmax > srcSize) xmax = srcSize
            if (xmax <= xmin) xmax = (xmin + 1).coerceAtMost(srcSize)
            val n = xmax - xmin
            val raw = DoubleArray(n)
            var sum = 0.0
            for (j in 0 until n) {
                val t = ((xmin + j) + 0.5 - center) / fscale
                val w = cubic(t)
                raw[j] = w
                sum += w
            }
            val fixed = IntArray(n)
            if (sum != 0.0) {
                for (j in 0 until n) {
                    fixed[j] = (raw[j] * (1 shl PRECISION_BITS) / sum + 0.5).toInt()
                }
            }
            taps[i] = fixed
            starts[i] = xmin
            ends[i] = xmin + n
        }
        return Array(dstSize) { i -> Tap(starts[i], ends[i], taps[i]) }
    }

    private fun clip8(v: Long): Int {
        val shifted = (v shr PRECISION_BITS).toInt()
        return when {
            shifted < 0 -> 0
            shifted > 255 -> 255
            else -> shifted
        }
    }

    /** Catmull-Rom 三次卷积核（a = -0.5），与 PIL bicubic 相同。 */
    private fun cubic(t: Double): Double {
        val a = -0.5
        val x = Math.abs(t)
        return when {
            x <= 1.0 -> ((a + 2.0) * x * x * x - (a + 3.0) * x * x + 1.0)
            x < 2.0 -> (a * x * x * x - 5.0 * a * x * x + 8.0 * a * x - 4.0 * a)
            else -> 0.0
        }
    }

    fun buildClip(srcPixels: IntArray, srcW: Int, srcH: Int): FloatArray =
        buildNchw(srcPixels, srcW, srcH, CLIP_MEAN, CLIP_STD)

    fun buildImageNet(srcPixels: IntArray, srcW: Int, srcH: Int): FloatArray =
        buildNchw(srcPixels, srcW, srcH, IMAGENET_MEAN, IMAGENET_STD)

}

/** [BertWordPieceTokenizer] 的输出：与 ONNX 的两个 int64 输入一一对应。 */
data class EncodedText(
    val inputIds: LongArray,
    val attentionMask: LongArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is EncodedText) return false
        return inputIds.contentEquals(other.inputIds) && attentionMask.contentEquals(other.attentionMask)
    }

    override fun hashCode(): Int = 31 * inputIds.contentHashCode() + attentionMask.contentHashCode()
}

/**
 * BERT WordPiece 分词器（对应 `semantic_vocab.txt`，Chinese-CLIP 文本塔）。
 *
 * 规则与 HuggingFace `BertTokenizer` 的 do_lower_case=true 路径保持一致：
 * 1. 空白与标点切分；CJK 字符逐字成词；
 * 2. 去重音符号（NFKD + 去掉 Mn）；
 * 3. WordPiece 贪心最长匹配，无法匹配则退化为 [UNK]；
 * 4. 首尾加 [CLS] / [SEP]，截断到 [DEFAULT_MAX_LENGTH]，不足用 [PAD] 补齐。
 */
class BertWordPieceTokenizer(
    private val vocab: Map<String, Int>,
) {
    private val clsId: Int = vocab["[CLS]"] ?: error("vocab 缺少 [CLS]")
    private val sepId: Int = vocab["[SEP]"] ?: error("vocab 缺少 [SEP]")
    private val padId: Int = vocab["[PAD]"] ?: 0
    private val unkId: Int = vocab["[UNK]"] ?: error("vocab 缺少 [UNK]")

    fun encode(text: String, maxLength: Int = DEFAULT_MAX_LENGTH): EncodedText {
        val tokens = tokenize(text)
        val ids = LongArray(maxLength)
        val mask = LongArray(maxLength)
        ids[0] = clsId.toLong()
        mask[0] = 1L
        var pos = 1
        for (tok in tokens) {
            if (pos >= maxLength - 1) break
            ids[pos] = (vocab[tok] ?: unkId).toLong()
            mask[pos] = 1L
            pos++
        }
        ids[pos] = sepId.toLong()
        mask[pos] = 1L
        pos++
        for (i in pos until maxLength) {
            ids[i] = padId.toLong()
            mask[i] = 0L
        }
        return EncodedText(ids, mask)
    }

    /** 与 BasicTokenizer 对齐的切分结果（WordPiece 之前的词粒度）。 */
    fun basicTokens(text: String): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        for (ch in normalize(text)) {
            when {
                ch.isWhitespace() -> {
                    if (sb.isNotEmpty()) {
                        out += sb.toString()
                        sb.setLength(0)
                    }
                }
                isPunctuation(ch) -> {
                    if (sb.isNotEmpty()) {
                        out += sb.toString()
                        sb.setLength(0)
                    }
                    out += ch.toString()
                }
                isCjk(ch) -> {
                    if (sb.isNotEmpty()) {
                        out += sb.toString()
                        sb.setLength(0)
                    }
                    out += ch.toString()
                }
                else -> sb.append(ch)
            }
        }
        if (sb.isNotEmpty()) out += sb.toString()
        return out
    }

    fun tokenize(text: String): List<String> {
        val out = ArrayList<String>()
        for (word in basicTokens(text)) {
            if (word.length > MAX_WORD_CHARS) {
                out += "[UNK]"
                continue
            }
            var start = 0
            var bad = false
            val subTokens = ArrayList<String>()
            while (start < word.length) {
                var end = word.length
                var cur: String? = null
                while (start < end) {
                    var piece = word.substring(start, end)
                    if (start > 0) piece = "##$piece"
                    if (vocab.containsKey(piece)) {
                        cur = piece
                        break
                    }
                    end--
                }
                if (cur == null) {
                    bad = true
                    break
                }
                subTokens += cur
                start = end
            }
            if (bad) out += "[UNK]" else out += subTokens
        }
        return out
    }

    /** 小写化 + NFKD 去重音。 */
    private fun normalize(text: String): String {
        val lowered = text.lowercase()
        val decomposed = java.text.Normalizer.normalize(lowered, java.text.Normalizer.Form.NFKD)
        return buildString(decomposed.length) {
            for (ch in decomposed) {
                if (java.lang.Character.getType(ch) != java.lang.Character.NON_SPACING_MARK.toInt()) {
                    append(ch)
                }
            }
        }
    }

    private fun isPunctuation(ch: Char): Boolean {
        val type = java.lang.Character.getType(ch)
        return (type >= java.lang.Character.CONNECTOR_PUNCTUATION.toInt() &&
            type <= java.lang.Character.OTHER_PUNCTUATION.toInt()) ||
            ch in ASCII_PUNCTUATION
    }

    private fun isCjk(ch: Char): Boolean {
        val block = Character.UnicodeBlock.of(ch)
        return block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS ||
            block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A ||
            block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_B ||
            block == Character.UnicodeBlock.CJK_COMPATIBILITY_IDEOGRAPHS ||
            block == Character.UnicodeBlock.CJK_SYMBOLS_AND_PUNCTUATION ||
            block == Character.UnicodeBlock.HIRAGANA ||
            block == Character.UnicodeBlock.KATAKANA ||
            block == Character.UnicodeBlock.HANGUL_SYLLABLES
    }

    companion object {
        const val DEFAULT_MAX_LENGTH = 52
        private const val MAX_WORD_CHARS = 100
        private val ASCII_PUNCTUATION = charArrayOf(
            '!', '"', '#', '$', '%', '&', '\'', '(', ')', '*', '+', ',', '-', '.', '/',
            ':', ';', '<', '=', '>', '?', '@', '[', '\\', ']', '^', '_', '`', '{', '|', '}', '~',
        )

        fun load(context: Context, assetPath: String = ASSET_SEMANTIC_VOCAB): BertWordPieceTokenizer {
            val map = HashMap<String, Int>(32768)
            context.assets.open(assetPath).bufferedReader().use { reader: BufferedReader ->
                var idx = 0
                reader.forEachLine { line ->
                    map[line] = idx
                    idx++
                }
            }
            return BertWordPieceTokenizer(map)
        }

        const val ASSET_SEMANTIC_VOCAB = "models/semantic_vocab.txt"
    }
}
