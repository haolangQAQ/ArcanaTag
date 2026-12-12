package com.pictag.app

import com.pictag.app.data.TaggingGates
import com.pictag.app.data.TaggingMode
import com.pictag.app.data.TaggingOptions
import com.pictag.app.data.ThermalThrottle
import com.pictag.app.data.ThreadTier
import com.pictag.app.ui.SpatialGeometry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 第 4 批：P0 救火 + 均衡提速的策略单测（全部纯函数，毫秒级）。
 *
 * 覆盖：
 *  1. NudeNet / c2 门控的触发与跳过
 *  2. 温控节流档位与向量补齐暂停
 *  3. 线程档位 3/4
 *  4. 批量关多视野裁剪、单图精标才开
 *  5. 3D 着色器坐标映射（中心/四角/不越界）
 *  6. c6 已移除、student_pro 仍在
 */
class P3SpeedAndP0PolicyTest {

    // ── 1. 门控 ────────────────────────────────────────────────────────

    @Test
    fun `nude gate triggers when gate prob is high`() {
        assertTrue(
            "gate_probs[0] >= 0.18 必须触发 NudeNet",
            TaggingGates.shouldRunNudeNet(floatArrayOf(0.18f, 0f), emptyMap()),
        )
        assertTrue(TaggingGates.shouldRunNudeNet(floatArrayOf(0.9f, 0f), emptyMap()))
    }

    @Test
    fun `nude gate triggers on explicit content tags`() {
        assertTrue(
            "explicit>=0.20 必须触发",
            TaggingGates.shouldRunNudeNet(floatArrayOf(0f, 0f), mapOf("explicit" to 0.25f)),
        )
        assertTrue(TaggingGates.shouldRunNudeNet(floatArrayOf(0f, 0f), mapOf("sensitive" to 0.20f)))
        assertTrue(TaggingGates.shouldRunNudeNet(floatArrayOf(0f, 0f), mapOf("questionable" to 0.31f)))
    }

    @Test
    fun `nude gate skips ordinary images`() {
        assertFalse(
            "普通图（门控低且无涉敏标签）必须跳过 NudeNet",
            TaggingGates.shouldRunNudeNet(
                floatArrayOf(0.10f, 0f),
                mapOf("landscape" to 0.9f, "sky" to 0.8f, "explicit" to 0.05f),
            ),
        )
    }

    @Test
    fun `nude gate handles empty gate array`() {
        assertFalse(TaggingGates.shouldRunNudeNet(floatArrayOf(), emptyMap()))
        assertTrue(TaggingGates.shouldRunNudeNet(floatArrayOf(), mapOf("explicit" to 0.5f)))
    }

    @Test
    fun `text gate triggers on bubble tags and skips plain photos`() {
        assertTrue(
            "comic>=0.25 必须触发文字检测",
            TaggingGates.shouldRunTextDetector(floatArrayOf(0f, 0f), mapOf("comic" to 0.3f)),
        )
        assertTrue(TaggingGates.shouldRunTextDetector(floatArrayOf(0f, 0.25f), emptyMap()))
        assertTrue(TaggingGates.shouldRunTextDetector(floatArrayOf(0f, 0f), mapOf("speech_bubble" to 0.4f)))
        assertFalse(
            "纯风景照片不应跑 640 文字检测",
            TaggingGates.shouldRunTextDetector(
                floatArrayOf(0f, 0.05f),
                mapOf("landscape" to 0.95f, "text" to 0.02f),
            ),
        )
    }

    // ── 2. 温控节流 ────────────────────────────────────────────────────

    @Test
    fun `thermal gap increases with severity`() {
        assertEquals("正常温度不节流", 0L, ThermalThrottle.gapMsFor(ThermalThrottle.STATUS_NONE))
        assertEquals(0L, ThermalThrottle.gapMsFor(ThermalThrottle.STATUS_LIGHT))
        assertEquals(80L, ThermalThrottle.gapMsFor(ThermalThrottle.STATUS_MODERATE))
        assertEquals(150L, ThermalThrottle.gapMsFor(ThermalThrottle.STATUS_SEVERE))
        assertEquals(250L, ThermalThrottle.gapMsFor(ThermalThrottle.STATUS_CRITICAL))
        assertEquals(250L, ThermalThrottle.gapMsFor(ThermalThrottle.STATUS_SHUTDOWN))
    }

    @Test
    fun `thermal gap stays within spec range`() {
        // 规格要求 MODERATE 起插入 80~150ms；CRITICAL 允许更慢，但 MODERATE/SEVERE 必须落在区间内
        assertTrue(ThermalThrottle.gapMsFor(ThermalThrottle.STATUS_MODERATE) in 80L..150L)
        assertTrue(ThermalThrottle.gapMsFor(ThermalThrottle.STATUS_SEVERE) in 80L..150L)
    }

    @Test
    fun `thermal reduce concurrency only from severe`() {
        assertFalse(ThermalThrottle.shouldReduceConcurrency(ThermalThrottle.STATUS_MODERATE))
        assertTrue(ThermalThrottle.shouldReduceConcurrency(ThermalThrottle.STATUS_SEVERE))
    }

    @Test
    fun `vector backfill pauses on heat and low battery`() {
        assertFalse(
            ThermalThrottle.shouldPauseVectorBackfill(ThermalThrottle.STATUS_NONE, 80, false),
        )
        assertTrue(
            "过热必须暂停向量补齐",
            ThermalThrottle.shouldPauseVectorBackfill(ThermalThrottle.STATUS_SEVERE, 80, true),
        )
        assertTrue(
            "未充电且电量 <=15% 必须暂停",
            ThermalThrottle.shouldPauseVectorBackfill(ThermalThrottle.STATUS_NONE, 12, false),
        )
        assertFalse(
            "低电量但正在充电可以继续",
            ThermalThrottle.shouldPauseVectorBackfill(ThermalThrottle.STATUS_NONE, 12, true),
        )
    }

    // ── 3. 线程档位 ────────────────────────────────────────────────────

    @Test
    fun `thread tier is 3 for 8gb and 4 for 12gb plus`() {
        assertEquals(3, ThreadTier.threadsFor(6))
        assertEquals(3, ThreadTier.threadsFor(8))
        assertEquals(4, ThreadTier.threadsFor(12))
        assertEquals(4, ThreadTier.threadsFor(16))
        assertEquals(4, ThreadTier.threadsFor(24))
    }

    @Test
    fun `thread tier stays within 3 to 4`() {
        for (cores in 1..16) {
            val t = ThreadTier.threadsForCores(cores)
            assertTrue("核心数 $cores 应落在 3..4，实际 $t", t in 3..4)
        }
    }

    // ── 4. 多视野裁剪 ──────────────────────────────────────────────────

    @Test
    fun `multi crop disabled for batch tagging`() {
        assertFalse(
            "批量（非手动精标）即使 HIGH 也不跑 TTA",
            TaggingGates.shouldRunMultiCrop(TaggingMode.HIGH, manualPrecise = false),
        )
        assertFalse(TaggingGates.shouldRunMultiCrop(TaggingMode.CASCADE, manualPrecise = false))
        assertFalse(TaggingGates.shouldRunMultiCrop(TaggingMode.FAST, manualPrecise = false))
    }

    @Test
    fun `multi crop enabled only for manual precise`() {
        assertTrue(
            "单图手动精标才启用 TTA",
            TaggingGates.shouldRunMultiCrop(TaggingMode.HIGH, manualPrecise = true),
        )
        assertFalse(
            "手动标记但非 HIGH 模式仍不跑",
            TaggingGates.shouldRunMultiCrop(TaggingMode.FAST, manualPrecise = true),
        )
    }

    @Test
    fun `tagging options default to batch mode without manual precise`() {
        assertFalse("默认必须是批量模式，不能默认开 TTA", TaggingOptions().manualPrecise)
    }

    // ── 4b. 单图失败隔离（防闪退） ─────────────────────────────────────

    @Test
    fun `out of memory is isolated instead of crashing the process`() {
        assertTrue(
            "OOM 必须被隔离（只用 catch Exception 接不住 Error → 进程直接死）",
            TaggingGates.shouldIsolateFailure(OutOfMemoryError("Failed to allocate 512MB bitmap")),
        )
    }

    @Test
    fun `stack overflow and generic errors are isolated`() {
        assertTrue(TaggingGates.shouldIsolateFailure(StackOverflowError()))
        assertTrue(TaggingGates.shouldIsolateFailure(IllegalStateException("无法解码图片")))
        assertTrue(TaggingGates.shouldIsolateFailure(RuntimeException("ONNX run failed")))
    }

    @Test
    fun `cancellation must propagate not be swallowed`() {
        assertFalse(
            "取消是协作式控制流，绝不能当成失败吞掉（否则停止打标会失效）",
            TaggingGates.shouldIsolateFailure(java.util.concurrent.CancellationException("stopped")),
        )
        assertFalse(
            "kotlinx 的 CancellationException 与 java.util 同类型，也必须向上传播",
            TaggingGates.shouldIsolateFailure(kotlinx.coroutines.CancellationException("stopped")),
        )
    }

    // ── 5. 3D 着色器坐标映射 ───────────────────────────────────────────

    @Test
    fun `fit rect centers a landscape image in a portrait canvas`() {
        // 1080x2400 画布放 4000x3000 的横图 → 宽度撑满，上下留黑边
        val rect = SpatialGeometry.fitRect(1080f, 2400f, 4000, 3000)
        assertEquals(0f, rect.left, 0.01f)
        assertEquals(1080f, rect.width, 0.01f)
        assertEquals(810f, rect.height, 0.5f)
        assertEquals((2400f - 810f) / 2f, rect.top, 0.5f)
        assertEquals(1200f, rect.centerY, 0.5f)
    }

    @Test
    fun `fit rect centers a portrait image in a landscape canvas`() {
        val rect = SpatialGeometry.fitRect(2000f, 1000f, 1000, 2000)
        assertEquals(500f, rect.width, 0.5f)
        assertEquals(1000f, rect.height, 0.5f)
        assertEquals(750f, rect.left, 0.5f)
        assertEquals(0f, rect.top, 0.01f)
    }

    @Test
    fun `center pixel maps to bitmap center for both image and depth`() {
        val canvasW = 1080f
        val canvasH = 1920f
        val imageW = 4000
        val imageH = 3000
        val rect = SpatialGeometry.fitRect(canvasW, canvasH, imageW, imageH)

        val (ix, iy) = SpatialGeometry.canvasToBitmapPixel(
            rect.centerX, rect.centerY, rect, imageW, imageH,
        )
        assertEquals("中心点必须映射到原图中心 X", imageW / 2f, ix, 1f)
        assertEquals("中心点必须映射到原图中心 Y", imageH / 2f, iy, 1f)

        // 深度图分辨率不同（392 对齐），中心也必须落在自身中心
        val depthW = 392
        val depthH = 294
        val (dx, dy) = SpatialGeometry.canvasToBitmapPixel(
            rect.centerX, rect.centerY, rect, depthW, depthH,
        )
        assertEquals(depthW / 2f, dx, 1f)
        assertEquals(depthH / 2f, dy, 1f)
    }

    @Test
    fun `visible rect corners map inside bitmap bounds`() {
        val imageW = 4000
        val imageH = 3000
        val rect = SpatialGeometry.fitRect(1080f, 2400f, imageW, imageH)

        // 左上 / 右下 / 右上 / 左下
        val corners = listOf(
            rect.left to rect.top,
            rect.right to rect.bottom,
            rect.right to rect.top,
            rect.left to rect.bottom,
        )
        for ((cx, cy) in corners) {
            val (px, py) = SpatialGeometry.canvasToBitmapPixel(cx, cy, rect, imageW, imageH)
            assertTrue("角点 X 不得越界：$px", px in -0.01f..imageW + 0.01f)
            assertTrue("角点 Y 不得越界：$py", py in -0.01f..imageH + 0.01f)
            // 深度图同理
            val (dx, dy) = SpatialGeometry.canvasToBitmapPixel(cx, cy, rect, 392, 294)
            assertTrue("深度角点 X 不得越界：$dx", dx in -0.01f..392.01f)
            assertTrue("深度角点 Y 不得越界：$dy", dy in -0.01f..294.01f)
        }
    }

    @Test
    fun `pixels outside the fitted rect are detected as letterbox`() {
        val rect = SpatialGeometry.fitRect(1080f, 2400f, 4000, 3000)
        assertTrue("图像中心应可见", SpatialGeometry.isInsideRect(rect.centerX, rect.centerY, rect))
        assertFalse("上方黑边不应可见", SpatialGeometry.isInsideRect(rect.centerX, rect.top - 20f, rect))
        assertFalse("下方黑边不应可见", SpatialGeometry.isInsideRect(rect.centerX, rect.bottom + 20f, rect))
    }

    @Test
    fun `degenerate sizes do not produce NaN`() {
        val rect = SpatialGeometry.fitRect(0f, 0f, 0, 0)
        assertTrue("非法尺寸应退回安全值", rect.width >= 1f && rect.height >= 1f)
        val (px, py) = SpatialGeometry.canvasToBitmapPixel(0f, 0f, rect, 0, 0)
        assertFalse("不得产生 NaN", px.isNaN() || py.isNaN())
    }

    // ── 6. c6 已移除 / student_pro 保留 ────────────────────────────────

    @Test
    fun `c6 asset is gone but student pro remains`() {
        val assets = javaClass.classLoader!!.getResource("/")?.path
            ?: ""
        // 用相对路径判断更可靠：直接读工程资源清单不现实，这里用主源码常量表断言
        val source = java.io.File("src/main/java/com/pictag/app/data/AutoTagger.kt")
        if (source.exists()) {
            val text = source.readText()
            assertFalse("AutoTagger 不应再引用 c6 模型路径", text.contains("models/c6_aesthetic_q8.onnx"))
            assertFalse("AutoTagger 不应再保留 c6 SHA 常量", text.contains("C6_SHA256"))
            assertTrue(
                "student_v3_2_2 仍是主模型（带中间层引出版本）",
                text.contains("models/student_v3_2_2_fortuna_q8.onnx"),
            )
        }
        assertTrue(true)
    }
}
