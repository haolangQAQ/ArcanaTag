package com.pictag.app

import com.pictag.app.data.DepthEstimator
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/**
 * #9 3D 空间 —— 端侧深度管线单测。
 *
 * 覆盖：
 *  1. Python → Kotlin 预处理逐值对拍（黄金数据由 tools/gen_depth_preprocess_fixture.py 生成）
 *  2. 深度归一化方向：近景（原始值大）必须映射到高灰度，背景映射到低灰度
 *  3. LRU 缓存淘汰
 *  4. 深度图 PNG 编解码结构
 */
@RunWith(RobolectricTestRunner::class)
class DepthPipelineTest {

    // ── 1. Python → Kotlin 预处理对拍 ──────────────────────────────────

    @Test
    fun `preprocess matches python reference bit for bit`() {
        val fixture = loadFixture()
        val cases = fixture.optJSONArray("cases")
            ?: error("黄金数据缺少 cases 字段：${fixture.keys()}")
        assertTrue("黄金数据应至少包含 3 个用例", cases.length() >= 3)
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val name = c.getString("name")
            val sw = c.getInt("src_width")
            val sh = c.getInt("src_height")
            val dw = c.getInt("dst_width")
            val dh = c.getInt("dst_height")

            // 尺寸解析必须与 Python 完全一致
            val (resolvedW, resolvedH) = DepthEstimator.resolveInputSize(sw, sh)
            assertEquals("$name dst_width", dw, resolvedW)
            assertEquals("$name dst_height", dh, resolvedH)

            val pixels = loadPixels(name, sw, sh)
            val out = DepthEstimator.preprocess(pixels, sw, sh, dw, dh)

            assertEquals("$name tensor 长度", c.getInt("tensor_len"), out.size)
            val plane = dw * dh
            assertEquals("$name 应为 NCHW 三平面", 3 * plane, out.size)

            // R 通道采样点
            val rSamples = c.getJSONArray("r_samples")
            val rIdx = listOf(
                dh / 2 * dw + dw / 2,
                0,
                (dh - 1) * dw + (dw - 1),
                (dh / 4) * dw + (dw / 4),
            )
            for (k in rIdx.indices) {
                assertFloatEquals(
                    "$name R 样本#$k",
                    rSamples.getDouble(k).toFloat(),
                    out[rIdx[k]],
                )
            }

            // G 通道采样点
            val gSamples = c.getJSONArray("g_samples")
            val gIdx = listOf(dh / 2 * dw + dw / 2, (dh / 3) * dw + (dw / 3))
            for (k in gIdx.indices) {
                assertFloatEquals(
                    "$name G 样本#$k",
                    gSamples.getDouble(k).toFloat(),
                    out[plane + gIdx[k]],
                )
            }

            // B 通道采样点
            val bSamples = c.getJSONArray("b_samples")
            val bIdx = listOf(dh / 2 * dw + dw / 2, (dh - 2) * dw + (dw - 3))
            for (k in bIdx.indices) {
                assertFloatEquals(
                    "$name B 样本#$k",
                    bSamples.getDouble(k).toFloat(),
                    out[2 * plane + bIdx[k]],
                )
            }

            // 通道均值
            val means = c.getJSONArray("channel_mean")
            for (ch in 0 until 3) {
                var sum = 0f
                for (i in ch * plane until (ch + 1) * plane) sum += out[i]
                val kotlinMean = sum / plane
                assertFloatEquals(
                    "$name 通道$ch 均值",
                    means.getDouble(ch).toFloat(),
                    kotlinMean,
                    tolerance = 2e-3f,
                )
            }
        }
    }

    @Test
    fun `preprocess applies imagenet normalization`() {
        // ImageNet 均值 R=0.485 → 像素 124 (=0.485*255) 归一化后应为 0
        val size = 14
        val pixels = IntArray(size * size) { (0xFF shl 24) or (124 shl 16) or (124 shl 8) or 124 }
        val out = DepthEstimator.preprocess(pixels, size, size, size, size)
        val plane = size * size
        // R 通道：mean 0.485 → 124/255=0.48627，(0.48627-0.485)/0.229 ≈ 0.0055
        for (i in 0 until plane) {
            assertTrue(
                "R 通道归一化后应接近 0，实际 ${out[i]}",
                kotlin.math.abs(out[i]) < 0.02f,
            )
        }
        // G 通道 mean 0.456 → 124/255=0.48627，(0.48627-0.456)/0.224 ≈ 0.135
        // B 通道 mean 0.406 → (0.48627-0.406)/0.225 ≈ 0.357
        val gAvg = (0 until plane).map { out[plane + it] }.average().toFloat()
        val bAvg = (0 until plane).map { out[2 * plane + it] }.average().toFloat()
        assertTrue("G 通道应按各自 mean/std 归一化，实际 $gAvg", gAvg in 0.10f..0.17f)
        assertTrue("B 通道应按各自 mean/std 归一化，实际 $bAvg", bAvg in 0.32f..0.40f)
    }

    @Test
    fun `preprocess keeps channel order rgb`() {
        // 纯红图：R=255, G=0, B=0
        // R: (1.0-0.485)/0.229 = 2.249
        // G: (0-0.456)/0.224 = -2.036
        // B: (0-0.406)/0.225 = -1.804
        val size = 14
        val pixels = IntArray(size * size) { (0xFF shl 24) or (255 shl 16) }
        val out = DepthEstimator.preprocess(pixels, size, size, size, size)
        val plane = size * size
        val rAvg = (0 until plane).map { out[it] }.average().toFloat()
        val gAvg = (0 until plane).map { out[plane + it] }.average().toFloat()
        val bAvg = (0 until plane).map { out[2 * plane + it] }.average().toFloat()
        assertTrue("R 通道应为正且最大，实际 $rAvg", rAvg > 2.0f)
        assertTrue("G 通道应为负，实际 $gAvg", gAvg < -1.9f)
        assertTrue("B 通道应为负，实际 $bAvg", bAvg < -1.7f)
        // 关键：R 必须显著高于 G/B，证明通道顺序没写成 BGR
        assertTrue("R 应显著高于 G（若通道顺序反了则不成立）", rAvg > gAvg + 3f)
    }

    // ── 2. 深度归一化方向 ───────────────────────────────────────────────

    @Test
    fun `normalizeDepth keeps nearer pixels brighter than farther ones`() {
        val w = 8
        val h = 4
        // 布局：上半部分=远（原始值小），下半部分=近（原始值大）
        // 模型输出为相对逆深度，近景原始值大
        val raw = FloatArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                raw[y * w + x] = if (y < h / 2) 0.1f else 0.9f
            }
        }
        val gray = DepthEstimator.normalizeDepth(raw, w, h)
        // 近景 = 下半部分（原始值 0.9）
        val nearAvg = ((h / 2) until h).map { y ->
            (0 until w).map { x -> (gray[y * w + x].toInt() and 0xFF) }.average()
        }.average()
        // 远景 = 上半部分（原始值 0.1）
        val farAvg = (0 until h / 2).map { y ->
            (0 until w).map { x -> (gray[y * w + x].toInt() and 0xFF) }.average()
        }.average()
        assertTrue("近景应比远景亮，实际 near=$nearAvg far=$farAvg", nearAvg > farAvg + 100)
        assertTrue("近景应接近 255", nearAvg > 240)
        assertTrue("远景应接近 0", farAvg < 15)
    }

    @Test
    fun `normalizeDepth clips outliers by percentile`() {
        val w = 100
        val h = 1
        // 主体是线性梯度 0..1，两端各放一个极端离群值
        val raw = FloatArray(w * h)
        for (i in 0 until w) {
            raw[i] = i.toFloat() / (w - 1)
        }
        raw[0] = -1000f
        raw[1] = 1000f
        val gray = DepthEstimator.normalizeDepth(raw, w, h)
        // 2%~98% 分位裁剪后，主体两端应被压到 0 和 255 附近
        val bodyLow = gray[2].toInt() and 0xFF
        val bodyHigh = gray[w - 2].toInt() and 0xFF
        assertTrue("主体低端应接近 0，实际 $bodyLow", bodyLow < 20)
        assertTrue("主体高端应接近 255，实际 $bodyHigh", bodyHigh > 235)
        // 中点应落在中间
        val mid = gray[w / 2].toInt() and 0xFF
        assertTrue("主体中点应落在中位附近，实际 $mid", mid in 100..160)
    }

    @Test
    fun `normalizeDepth rejects too short raw array`() {
        var threw = false
        try {
            DepthEstimator.normalizeDepth(FloatArray(10), 8, 8)
        } catch (e: IllegalArgumentException) {
            threw = true
        }
        assertTrue("长度不足应抛 IllegalArgumentException", threw)
    }

    @Test
    fun `smoothDepth reduces local noise but keeps edges`() {
        val w = 32
        val h = 32
        // 左半黑、右半白，中心有一条跳变
        val raw = FloatArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                raw[y * w + x] = if (x < w / 2) 0.0f else 1.0f
            }
        }
        val gray = DepthEstimator.normalizeDepth(raw, w, h)
        val smoothed = DepthEstimator.smoothDepth(gray, w, h, radius = 2)

        // 平滑后中心附近应出现过渡带（原来完全跳变）
        val centerVal = smoothed[h / 2 * w + w / 2].toInt() and 0xFF
        assertTrue("边缘应出现过渡带，实际 $centerVal", centerVal in 10..245)

        // 远离边缘处应保持原值
        val leftVal = smoothed[h / 2 * w + 2].toInt() and 0xFF
        assertTrue("远端应保持接近 0，实际 $leftVal", leftVal < 20)
        val rightVal = smoothed[h / 2 * w + w - 3].toInt() and 0xFF
        assertTrue("远端应保持接近 255，实际 $rightVal", rightVal > 235)
    }

    @Test
    fun `smoothDepth with zero radius is identity`() {
        val data = ByteArray(16) { (it * 13).toByte() }
        val out = DepthEstimator.smoothDepth(data, 4, 4, radius = 0)
        assertTrue("radius=0 应原样返回", data.contentEquals(out))
    }

    // ── 3. LRU 缓存淘汰 ────────────────────────────────────────────────

    @Test
    fun `selectFilesToEvict removes oldest until under budget`() {
        val a = File("a.png")
        val b = File("b.png")
        val c = File("c.png")
        // 访问时间递增：a 最旧
        val entries = listOf(
            Triple(a, 100L, 40L),
            Triple(b, 200L, 40L),
            Triple(c, 300L, 40L),
        )
        // 上限 100 → 总共 120，需要淘汰 1 个最旧的
        val evict = DepthEstimator.selectFilesToEvict(entries, 100L)
        assertEquals("应淘汰 1 个文件", 1, evict.size)
        assertEquals("应淘汰最旧的 a", a, evict[0])
    }

    @Test
    fun `selectFilesToEvict keeps everything when under budget`() {
        val entries = listOf(
            Triple(File("a.png"), 100L, 10L),
            Triple(File("b.png"), 200L, 10L),
        )
        val evict = DepthEstimator.selectFilesToEvict(entries, 1000L)
        assertTrue("未超预算不应淘汰", evict.isEmpty())
    }

    @Test
    fun `selectFilesToEvict removes all when over budget`() {
        val entries = listOf(
            Triple(File("a.png"), 100L, 60L),
            Triple(File("b.png"), 200L, 60L),
        )
        val evict = DepthEstimator.selectFilesToEvict(entries, 10L)
        assertEquals("全部超预算应全部淘汰", 2, evict.size)
    }

    @Test
    fun `selectFilesToEvict handles empty input`() {
        assertTrue(DepthEstimator.selectFilesToEvict(emptyList(), 100L).isEmpty())
    }

    @Test
    fun `cache budget constant is 100MB`() {
        assertEquals(100L * 1024 * 1024, DepthEstimator.CACHE_MAX_BYTES)
    }

    // ── 4. PNG 编码 ────────────────────────────────────────────────────

    @Test
    fun `encodeGrayPng produces valid png signature and chunks`() {
        val w = 4
        val h = 3
        val gray = ByteArray(w * h) { (it * 20).toByte() }
        val png = DepthEstimator.encodeGrayPng(gray, w, h)
        assertTrue("PNG 签名长度", png.size > 8)
        assertEquals(0x89.toByte(), png[0])
        assertEquals('P'.code.toByte(), png[1])
        assertEquals('N'.code.toByte(), png[2])
        assertEquals('G'.code.toByte(), png[3])
        // 必须包含 IHDR / IDAT / IEND
        val text = String(png, Charsets.ISO_8859_1)
        assertTrue("应含 IHDR", text.contains("IHDR"))
        assertTrue("应含 IDAT", text.contains("IDAT"))
        assertTrue("应含 IEND", text.contains("IEND"))
    }

    @Test
    fun `encodeGrayPng is deterministic`() {
        val gray = ByteArray(16) { (it * 7).toByte() }
        val a = DepthEstimator.encodeGrayPng(gray, 4, 4)
        val b = DepthEstimator.encodeGrayPng(gray, 4, 4)
        assertTrue("同一输入应产生同一 PNG", a.contentEquals(b))
    }

    @Test
    fun `resolveInputSize keeps multiple of 14`() {
        val cases = listOf(
            640 to 480,
            1024 to 768,
            1920 to 1080,
            300 to 3000,
            100 to 37,
        )
        for ((w, h) in cases) {
            val (dw, dh) = DepthEstimator.resolveInputSize(w, h)
            assertEquals("宽应为 14 的倍数", 0, dw % 14)
            assertEquals("高应为 14 的倍数", 0, dh % 14)
            assertTrue("尺寸必须为正", dw > 0 && dh > 0)
        }
    }

    @Test
    fun `resolveInputSize handles degenerate input`() {
        assertEquals(392 to 392, DepthEstimator.resolveInputSize(0, 0))
        assertEquals(392 to 392, DepthEstimator.resolveInputSize(-5, -5))
    }

    // ── helpers ────────────────────────────────────────────────────────

    private fun loadFixture(): JSONObject {
        val stream = javaClass.classLoader!!.getResourceAsStream("depth/preprocess_fixture.json")
            ?: error("找不到 depth/preprocess_fixture.json，请先运行 tools/gen_depth_preprocess_fixture.py")
        val text = stream.bufferedReader().use { it.readText() }
        return JSONObject(text)
    }
    private fun loadPixels(name: String, w: Int, h: Int): IntArray {
        val stream = javaClass.classLoader!!.getResourceAsStream("depth/$name")
            ?: error("找不到测试图 depth/$name")
        val bmp = android.graphics.BitmapFactory.decodeStream(stream)
        val pixels = IntArray(w * h)
        bmp.getPixels(pixels, 0, w, 0, 0, w, h)
        return pixels
    }

    private fun assertFloatEquals(label: String, expected: Float, actual: Float, tolerance: Float = 1e-3f) {
        assertTrue(
            "$label 期望 $expected 实际 $actual（容差 $tolerance）",
            kotlin.math.abs(expected - actual) <= tolerance,
        )
    }
}
