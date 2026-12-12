package com.pictag.app.data

import android.content.Context
import org.json.JSONObject
import java.text.Normalizer

/**
 * Arcana-Mago 文本塔分词器（HF `tokenizer.json` 的端侧实现）。
 *
 * 三段流水线：
 * 1. **归一化**：Unicode NFKC + 控制字符剔除 + 连续空格折叠；
 * 2. **切分**：`Metaspace`，空格换 `▁`，`prepend_scheme = always`；
 * 3. **编码**：Unigram Viterbi（最大对数似然路径），套 `<s> … </s>` 模板并补齐到 64。
 *
 * ## 与训练侧的已知偏差
 *
 * 官方 `tokenizer.json` 的 normalizer 是 SentencePiece `Precompiled` 字符映射（Darts 双数组
 * trie + 码点块）。该二进制布局在本仓库环境下**未能可靠反解**（头部尺寸字段与 trie 单元数
 * 不自洽，见 `docs/Wave2-模型契约扫描.md`），因此这里用 **NFKC** 作为等价替代：
 * 两者在常见的全角/兼容字符、CJK 标点上结果一致，但**不等价于逐字节相同**。
 *
 * 影响面：仅影响含全角/兼容字符的查询串的分词结果；纯 ASCII 标签与常规中文不受影响。
 * 端侧与 Python 参考实现的逐 token 对齐由 `MagoTokenizerParityTest` 保证（同一 NFKC 口径）。
 */
object MagoTokenizer {

    const val MAX_LENGTH = 64
    const val PAD_ID = 1L
    const val BOS_ID = 0L
    const val EOS_ID = 2L
    const val UNK_ID = 3L

    private const val METASPACE = '\u2581'

    /** 单条 piece 的最长匹配长度（字符数），仅用于限制 Viterbi 内层循环。 */
    private const val MAX_PIECE_CHARS = 24

    /** 控制字符（除 \t \n 之外全部剔除，与 NMT 归一化口径一致）。 */
    private val CONTROL = Regex("[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F\\u007F]")

    class Model internal constructor(
        internal val vocab: HashMap<String, Int>,
        internal val scores: FloatArray,
    ) {
        val size: Int get() = scores.size
    }

    /** 解析 `tokenizer.json`；失败返回 null（调用方回落到旧链路，不允许崩）。 */
    fun load(context: Context, assetPath: String = "models/tokenizer.json"): Model? = runCatching {
        val text = context.assets.open(assetPath).bufferedReader(Charsets.UTF_8).use { it.readText() }
        val root = JSONObject(text)
        val vocabArray = root.getJSONObject("model").getJSONArray("vocab")
        val vocab = HashMap<String, Int>(vocabArray.length() * 2)
        val scores = FloatArray(vocabArray.length())
        for (i in 0 until vocabArray.length()) {
            val row = vocabArray.getJSONArray(i)
            vocab[row.getString(0)] = i
            scores[i] = row.optDouble(1, 0.0).toFloat()
        }
        Model(vocab, scores)
    }.getOrNull()

    /**
     * 编码为定长 [maxLength] 的 id 序列（含 `<s>` / `</s>`，其余补 `<pad>`）。
     */
    fun encode(model: Model, text: String, maxLength: Int = MAX_LENGTH): LongArray {
        val pieces = encodeIds(model, text)
        val out = LongArray(maxLength) { PAD_ID }
        out[0] = BOS_ID
        val room = (maxLength - 2).coerceAtLeast(0)
        val body = if (pieces.size > room) pieces.take(room) else pieces
        for (i in body.indices) out[i + 1] = body[i]
        out[body.size + 1] = EOS_ID
        return out
    }

    /** 注意力掩码：非 PAD 位为 1。 */
    fun attentionMask(ids: LongArray): LongArray = LongArray(ids.size) { if (ids[it] == PAD_ID) 0L else 1L }

    /** 仅返回内容 token（不含模板与补齐），便于单测逐 token 对齐。 */
    fun encodeIds(model: Model, text: String): List<Long> {
        val normalized = normalize(text)
        val out = ArrayList<Long>(normalized.length)
        for (piece in metaspace(normalized)) {
            out += unigram(model, piece)
        }
        return out
    }

    /** 归一化：NFKC → 去控制字符 → 折叠连续空格。 */
    internal fun normalize(input: String): String {
        val nfkc = runCatching { Normalizer.normalize(input, Normalizer.Form.NFKC) }.getOrDefault(input)
        return CONTROL.replace(nfkc, "").replace(Regex(" {2,}"), " ")
    }

    /**
     * `prepend_scheme = always` + `split = true`：
     * 空格换 `▁`，开头补一个 `▁`，再按 `▁` 切块（每块保留自己的 `▁` 前缀）。
     */
    internal fun metaspace(text: String): List<String> {
        if (text.isEmpty()) return listOf(METASPACE.toString())
        val replaced = text.replace(' ', METASPACE)
        val withPrefix = if (replaced.startsWith(METASPACE)) replaced else METASPACE + replaced
        val out = ArrayList<String>()
        val current = StringBuilder()
        for (ch in withPrefix) {
            if (ch == METASPACE && current.isNotEmpty()) {
                out += current.toString()
                current.setLength(0)
            }
            current.append(ch)
        }
        if (current.isNotEmpty()) out += current.toString()
        return out
    }

    /** Unigram Viterbi：最大化 Σ log p(piece)。 */
    private fun unigram(model: Model, piece: String): List<Long> {
        if (piece.isEmpty()) return emptyList()
        val chars = piece.toCodePoints()
        val n = chars.size
        val best = DoubleArray(n + 1) { Double.NEGATIVE_INFINITY }
        val bestLen = IntArray(n + 1)
        best[0] = 0.0
        for (i in 0 until n) {
            if (best[i] == Double.NEGATIVE_INFINITY) continue
            var end = minOf(n, i + MAX_PIECE_CHARS)
            while (end > i) {
                val candidate = codePointsToString(chars, i, end - i)
                val id = model.vocab[candidate]
                if (id != null) {
                    val score = best[i] + model.scores[id].toDouble()
                    if (score > best[end]) {
                        best[end] = score
                        bestLen[end] = end - i
                    }
                }
                end--
            }
            // 单字符兜底：词表命中用命中分，否则按 UNK 罚分，保证路径一定可达
            val single = codePointsToString(chars, i, 1)
            val singleId = model.vocab[single]
            val fallback = best[i] + (if (singleId != null) model.scores[singleId].toDouble() else -100.0)
            if (fallback > best[i + 1]) {
                best[i + 1] = fallback
                bestLen[i + 1] = 1
            }
        }
        val ids = ArrayList<Long>()
        var pos = n
        while (pos > 0) {
            val len = if (bestLen[pos] > 0) bestLen[pos] else 1
            val start = pos - len
            ids.add((model.vocab[codePointsToString(chars, start, len)] ?: UNK_ID.toInt()).toLong())
            pos = start
        }
        ids.reverse()
        return ids
    }

    private fun codePointsToString(cps: IntArray, start: Int, count: Int): String {
        val sb = StringBuilder(count)
        for (i in start until start + count) sb.appendCodePoint(cps[i])
        return sb.toString()
    }

    private fun String.toCodePoints(): IntArray {
        val out = IntArray(Character.codePointCount(this, 0, length))
        var i = 0
        var idx = 0
        while (i < length) {
            val cp = Character.codePointAt(this, i)
            out[idx++] = cp
            i += Character.charCount(cp)
        }
        return out
    }
}
