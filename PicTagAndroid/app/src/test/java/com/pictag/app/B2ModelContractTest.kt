package com.pictag.app

import com.pictag.app.data.BertWordPieceTokenizer
import com.pictag.app.data.VisionPreprocess
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.math.abs

/**
 * B2 模型预处理 + 分词的 Python↔Kotlin 对拍。
 *
 * 参考值由 `tools/gen_b2_fixture.py` 用 PIL(BICUBIC) + 手写 BERT WordPiece 生成，
 * 这里只校验 Kotlin 实现是否逐位一致——不依赖 Android 图形栈，也不需要跑 ONNX。
 */
@RunWith(RobolectricTestRunner::class)
class B2ModelContractTest {

    private val fixture: JSONObject by lazy {
        val stream = javaClass.classLoader!!.getResourceAsStream("b2_fixture.json")
            ?: error("缺少 b2_fixture.json，请先执行 python tools/gen_b2_fixture.py")
        JSONObject(stream.bufferedReader().readText())
    }

    private fun argbPixels(): Triple<IntArray, Int, Int> {
        val img = fixture.getJSONObject("image")
        val arr = img.getJSONArray("argb")
        val out = IntArray(arr.length())
        // 必须走 getLong().toInt()：ARGB 带 alpha 时值会超过 Int.MAX_VALUE，
        // org.json 的 getInt 会对越界值做饱和（返回 Integer.MAX_VALUE），像素位模式就全错了。
        for (i in 0 until arr.length()) out[i] = arr.getLong(i).toInt()
        return Triple(out, img.getInt("width"), img.getInt("height"))
    }

    @Test
    fun semanticVisionPreprocessMatchesPython() {
        val (pixels, w, h) = argbPixels()
        val out = VisionPreprocess.buildClip(pixels, w, h)
        val expect = fixture.getJSONObject("clip")

        assertEquals("尺寸必须是 3×224×224", 3 * 224 * 224, out.size)
        assertClose("clip sum", expect.getDouble("sum"), out.sumOf { it.toDouble() }, 0.5)
        assertClose("clip absmax", expect.getDouble("absmax"), out.maxOf { abs(it) }.toDouble(), 1e-3)

        val first8 = expect.getJSONArray("first8")
        for (i in 0 until first8.length()) {
            assertClose("clip first8[$i]", first8.getDouble(i), out[i].toDouble(), 1e-3)
        }
        val center = expect.getJSONArray("center")
        val idx = (224 / 2) * 224 + (224 / 2)
        assertClose("clip center R", center.getDouble(0), out[idx].toDouble(), 1e-3)
        assertClose("clip center G", center.getDouble(1), out[224 * 224 + idx].toDouble(), 1e-3)
        assertClose("clip center B", center.getDouble(2), out[2 * 224 * 224 + idx].toDouble(), 1e-3)
    }

    @Test
    fun dinoV2PreprocessMatchesPython() {
        val (pixels, w, h) = argbPixels()
        val out = VisionPreprocess.buildImageNet(pixels, w, h)
        val expect = fixture.getJSONObject("dino")

        assertClose("dino sum", expect.getDouble("sum"), out.sumOf { it.toDouble() }, 0.5)
        assertClose("dino absmax", expect.getDouble("absmax"), out.maxOf { abs(it) }.toDouble(), 1e-3)
        val first8 = expect.getJSONArray("first8")
        for (i in 0 until first8.length()) {
            assertClose("dino first8[$i]", first8.getDouble(i), out[i].toDouble(), 1e-3)
        }
    }

    @Test
    fun bertWordPieceTokenizerMatchesPythonBitForBit() {
        val vocab = loadVocab()
        val tok = BertWordPieceTokenizer(vocab)
        val texts = fixture.getJSONArray("texts")
        assertTrue("fixture 至少要有 4 条文本", texts.length() >= 4)

        for (i in 0 until texts.length()) {
            val entry = texts.getJSONObject(i)
            val text = entry.getString("text")
            val encoded = tok.encode(text)
            val expectIds = entry.getJSONArray("input_ids")
            val expectMask = entry.getJSONArray("attention_mask")

            assertEquals("$text: 长度", expectIds.length(), encoded.inputIds.size)
            for (k in 0 until expectIds.length()) {
                assertEquals(
                    "$text input_ids[$k]",
                    expectIds.getLong(k),
                    encoded.inputIds[k],
                )
                assertEquals(
                    "$text attention_mask[$k]",
                    expectMask.getLong(k),
                    encoded.attentionMask[k],
                )
            }
        }
    }

    @Test
    fun tokenizerKeepsMaxLengthAndSpecialTokens() {
        val tok = BertWordPieceTokenizer(loadVocab())
        val long = tok.encode("girl ".repeat(200))
        assertEquals(BertWordPieceTokenizer.DEFAULT_MAX_LENGTH, long.inputIds.size)
        assertEquals(101L, long.inputIds[0])
        assertEquals(102L, long.inputIds[BertWordPieceTokenizer.DEFAULT_MAX_LENGTH - 1])
        // 截断后仍然是以 [SEP] 结尾的有效序列
        assertEquals(1L, long.attentionMask[BertWordPieceTokenizer.DEFAULT_MAX_LENGTH - 1])
    }

    private fun loadVocab(): Map<String, Int> {
        val stream = javaClass.classLoader!!.getResourceAsStream("semantic_vocab.txt")
            ?: error("缺少 semantic_vocab.txt（测试资源）")
        val map = HashMap<String, Int>(32768)
        stream.bufferedReader().useLines { lines ->
            lines.forEachIndexed { idx, line -> map[line] = idx }
        }
        return map
    }

    private fun assertClose(label: String, expect: Double, actual: Double, tol: Double) {
        val diff = abs(expect - actual)
        assertTrue("$label 期望=$expect 实际=$actual 差=$diff 容差=$tol", diff <= tol)
    }

    @Suppress("unused")
    private fun JSONArray.toLongArray(): LongArray = LongArray(length()) { getLong(it) }
}
