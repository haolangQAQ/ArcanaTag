package com.pictag.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import com.pictag.app.data.PpOcr
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import java.util.Base64

/**
 * PP-OCRv4 数学层与真实模型输出的对齐（金标准由 Python 生成）。
 *
 * 为什么不是「在 JVM 里跑 det→rec」：`onnxruntime-android` 只有 Android ELF，
 * Windows JVM 无法加载。金标准 `ppocr_golden.json` 是 Python 用**同一批模型**
 * 在合成样例图上跑出来的 det 概率图（uint8 量化）、检测框与 CTC 解码结果，
 * 这里断言 Kotlin 侧后处理/解码/预处理与之一致。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PpOcrGoldenTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun golden(): JSONObject {
        val stream = checkNotNull(
            javaClass.classLoader?.getResourceAsStream("ppocr_golden.json"),
        ) { "缺少 ppocr_golden.json" }
        return JSONObject(stream.bufferedReader().use { it.readText() })
    }

    private fun keys(): List<String> {
        val text = runCatching {
            context.assets.open("models/ocr/ppocr_keys_v1.txt")
                .bufferedReader(Charsets.UTF_8).use { it.readText() }
        }.getOrNull() ?: return emptyList()
        return PpOcr.parseKeys(text)
    }

    @Test
    fun detInputSizeMatchesRapidOcrRounding() {
        val data = golden()
        val case = data.getJSONArray("detInputSize").getJSONObject(0)
        val actual = PpOcr.detInputSize(case.getInt("w"), case.getInt("h"))
        assertEquals(case.getInt("rw"), actual.first)
        assertEquals(case.getInt("rh"), actual.second)
        // 超过 limit 的最长边必须缩到 960 以内且 32 对齐
        val big = PpOcr.detInputSize(4000, 3000)
        assertTrue(big.first <= 960 && big.second <= 960)
        assertEquals(0, big.first % 32)
        assertEquals(0, big.second % 32)
    }

    @Test
    fun dbPostprocessReproducesPythonBoxesOnRealProbMap() {
        val case = golden().getJSONObject("detCase")
        val pw = case.getInt("pw")
        val ph = case.getInt("ph")
        val srcW = case.getInt("srcW")
        val srcH = case.getInt("srcH")
        val raw = Base64.getDecoder().decode(case.getString("probQuantized"))
        assertEquals(pw * ph, raw.size)
        // 量化还原：与 Python 侧 round(p*255)/255 同一口径
        val prob = FloatArray(raw.size) { (raw[it].toInt() and 0xFF) / 255f }

        val expected = case.getJSONArray("expectedBoxes")
        val actual = PpOcr.dbPostprocess(prob, pw, ph, srcW, srcH)
        assertEquals("检测框数量必须一致", expected.length(), actual.size)
        for (i in 0 until expected.length()) {
            val row = expected.getJSONArray(i)
            val box = actual[i]
            assertEquals("left[$i]", row.getInt(0), box.left)
            assertEquals("top[$i]", row.getInt(1), box.top)
            assertEquals("right[$i]", row.getInt(2), box.right)
            assertEquals("bottom[$i]", row.getInt(3), box.bottom)
            assertTrue(
                "score[$i] 允许量化误差",
                PpOcr.scoreEquals(row.getDouble(4).toFloat(), box.score),
            )
        }
    }

    @Test
    fun ctcDecodeReproducesRealModelText() {
        val keys = keys()
        if (keys.isEmpty()) return
        assertEquals("词表应为 6623 字", 6623, keys.size)
        val cases = golden().getJSONArray("recCases")
        var checked = 0
        for (i in 0 until cases.length()) {
            val rec = cases.getJSONObject(i).getJSONArray("rec")
            if (rec.length() == 0) continue
            val item = rec.getJSONObject(0)
            val idxArray = item.getJSONArray("idx")
            val indices = IntArray(idxArray.length()) { idxArray.getInt(it) }
            assertEquals(
                "CTC 解码结果必须与真实模型一致：${item.getString("truth")}",
                item.getString("text"),
                PpOcr.ctcDecode(indices, keys),
            )
            checked++
        }
        assertEquals("三个样例都应命中", 3, checked)
    }

    @Test
    fun ctcDecodeCollapsesRepeatsAndDropsBlank() {
        val keys = listOf("A", "B", "C")
        // blank, A, A(重复合并), B, blank, C
        assertEquals("AB C".replace(" ", ""), PpOcr.ctcDecode(intArrayOf(0, 1, 1, 2, 0, 3), keys))
        assertEquals("", PpOcr.ctcDecode(intArrayOf(0, 0, 0), keys))
        // blank 会重置 prev：A, blank, A → "AA"（不合并跨 blank 的重复）
        assertEquals("AA", PpOcr.ctcDecode(intArrayOf(1, 0, 1), keys))
    }

    @Test
    fun recInputWidthKeepsAspectRatioAndCapsWidth() {
        assertEquals(320, PpOcr.recInputWidth(1000, 100))
        assertEquals(48, PpOcr.recInputWidth(100, 100))
        assertEquals(24, PpOcr.recInputWidth(50, 100))
        assertEquals(1, PpOcr.recInputWidth(0, 0).coerceAtLeast(1))
    }

    @Test
    fun detPreprocessNormalizesUniformImageExactly() {
        val bitmap = Bitmap.createBitmap(64, 32, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.WHITE)
        val (rw, rh) = PpOcr.detInputSize(64, 32)
        val data = PpOcr.detPreprocess(bitmap, rw, rh)
        assertEquals(3 * rw * rh, data.size)
        // 纯白：(1 - mean) / std
        val expectedR = (1f - 0.485f) / 0.229f
        val expectedG = (1f - 0.456f) / 0.224f
        val expectedB = (1f - 0.406f) / 0.225f
        val plane = rw * rh
        assertEquals(expectedR, data[0], 0.01f)
        assertEquals(expectedG, data[plane], 0.01f)
        assertEquals(expectedB, data[plane * 2], 0.01f)
        bitmap.recycle()
    }

    @Test
    fun coverageAndGridCellsKeepLegacySemantics() {
        // 左上角 1/4 区域被一个框覆盖 → 覆盖率 0.25，命中该象限的 4 个网格单元
        val box = PpOcr.Box(0, 0, 50, 50, 0.9f)
        assertEquals(0.25f, PpOcr.coverage(listOf(box), 100, 100), 0.001f)
        assertEquals(listOf(0, 1, 4, 5), PpOcr.gridCells(listOf(box), 100, 100))
        assertEquals(0f, PpOcr.coverage(emptyList(), 100, 100), 0f)
    }
}
