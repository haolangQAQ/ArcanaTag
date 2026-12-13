package com.pictag.app

import com.pictag.app.data.DepthEstimator
import com.pictag.app.data.ImageTranslator
import com.pictag.app.data.MangaGgufTranslator
import com.pictag.app.ui.SpatialMeshProjection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 本轮四项修复的纯逻辑回归测试（不依赖真机 / 模型文件）。
 *
 * 1. 长文本按句切分（解决整段 400 字被复读 / 截断）
 * 2. GGUF 动态 max_new_tokens + 复读尾巴裁剪
 * 3. 深度图双边平滑（消除前景轮廓硬阶跃）
 * 4. 3D 细分网格透视投影（不露黑边、近景位移大于远景）
 */
class MangaLongTextAndMeshTest {

    // ── 1. 长文本切分 ──────────────────────────────────────────────────

    @Test
    fun shortTextIsNotSplit() {
        assertEquals(listOf("おはよう"), ImageTranslator.splitForTranslation("おはよう"))
        assertEquals(emptyList<String>(), ImageTranslator.splitForTranslation("   "))
    }

    @Test
    fun longParagraphIsSplitIntoShortChunksAndKeepsAllText() {
        val paragraph = buildString {
            repeat(20) { i -> append("これは${i}番目のセリフです。") }
        }
        assertTrue("测试文本必须足够长", paragraph.length > 200)
        val chunks = ImageTranslator.splitForTranslation(paragraph)
        assertTrue("必须切成多块，实际 ${chunks.size}", chunks.size > 1)
        chunks.forEach { chunk ->
            assertTrue("单块不得超过上限：${chunk.length} > ${ImageTranslator.CHUNK_MAX_CHARS}", chunk.length <= ImageTranslator.CHUNK_MAX_CHARS)
        }
        // 拼回去必须与原文一致（去空白比较，避免 trim 带来的假失败）
        val joined = chunks.joinToString("").filterNot { it.isWhitespace() }
        val origin = paragraph.filterNot { it.isWhitespace() }
        assertEquals("切分不能丢字或重复", origin, joined)
    }

    @Test
    fun closingQuoteStaysWithItsSentence() {
        val text = "「行くぞ」と言った。次の台詞です。"
        val chunks = ImageTranslator.splitForTranslation(text, maxChars = 16)
        assertTrue(chunks.size >= 2)
        assertTrue("右引号必须跟在前一句尾部，实际=${chunks.first()}", chunks.first().endsWith("。"))
        assertTrue(chunks.first().contains("」"))
    }

    @Test
    fun overlongSentenceWithoutPunctuationIsHardSplit() {
        val text = "あ".repeat(200)
        val chunks = ImageTranslator.splitForTranslation(text, maxChars = 60)
        assertTrue(chunks.size >= 3)
        assertTrue(chunks.all { it.length <= 60 })
        assertEquals(200, chunks.sumOf { it.length })
    }

    // ── 2. GGUF 生成预算与复读 ─────────────────────────────────────────

    @Test
    fun maxNewTokensScalesWithInputLength() {
        assertEquals(96, MangaGgufTranslator.maxNewTokensFor(10))
        assertEquals(96, MangaGgufTranslator.maxNewTokensFor(48))
        assertEquals(200, MangaGgufTranslator.maxNewTokensFor(100))
        assertEquals(320, MangaGgufTranslator.maxNewTokensFor(1000))
    }

    @Test
    fun repeatingTailIsCut() {
        val loop = "早上好，" + "和继续".repeat(5)
        val cut = MangaGgufTranslator.cutRepeatingLoop(loop)
        assertTrue("复读尾巴必须被砍掉，实际=$cut", cut.length < loop.length)
        assertTrue(cut.startsWith("早上好"))
        assertFalse("不能保留连续 3 次以上的同一短语", cut.endsWith("和继续和继续和继续"))
    }

    @Test
    fun normalOutputIsUntouched() {
        val text = "别过来，那里很危险。"
        assertEquals(text, MangaGgufTranslator.cutRepeatingLoop(text))
    }

    // ── 3. 深度双边平滑 ───────────────────────────────────────────────

    @Test
    fun bilateralSmoothingSoftensStepWithoutErasingIt() {
        val w = 40
        val h = 8
        // 左半 40（远）/ 右半 220（近）的硬阶跃
        val raw = ByteArray(w * h) { i ->
            (if (i % w < w / 2) 40 else 220).toByte()
        }
        val out = DepthEstimator.smoothDepthForParallax(raw, w, h)
        val midY = h / 2
        // 远离边界处必须保持原值（不能把整张图糊平）
        assertEquals(40, out[midY * w + 1].toInt() and 0xFF)
        assertEquals(220, out[midY * w + (w - 2)].toInt() and 0xFF)
        // 边界处的阶跃必须被抹成中间值（不再是 40→220 的硬跳变）
        val atEdge = out[midY * w + (w / 2 - 1)].toInt() and 0xFF
        assertTrue("边界像素必须落在两值之间，实际=$atEdge", atEdge in 41..219)
        // 阶跃两侧的差值仍要保留（保边，不能糊成一片）
        val farSide = out[midY * w + (w / 2 - 4)].toInt() and 0xFF
        val nearSide = out[midY * w + (w / 2 + 4)].toInt() and 0xFF
        assertTrue("保边：两侧仍应有明显差异 $nearSide vs $farSide", nearSide - farSide > 80)
    }

    @Test
    fun bilateralSmoothingKeepsFlatField() {
        val raw = ByteArray(32 * 32) { 128.toByte() }
        val out = DepthEstimator.smoothDepthBilateral(raw, 32, 32, radius = 4)
        assertTrue(out.all { (it.toInt() and 0xFF) == 128 })
    }

    // ── 4. 3D 网格投影 ────────────────────────────────────────────────

    @Test
    fun orbitAngleIsClampedToSixDegrees() {
        assertEquals(0f, SpatialMeshProjection.orbitDegrees(0f), 1e-5f)
        assertEquals(6f, SpatialMeshProjection.orbitDegrees(5f), 1e-5f)
        assertEquals(-6f, SpatialMeshProjection.orbitDegrees(-9f), 1e-5f)
    }

    @Test
    fun nearVertexMovesMoreThanFarVertex() {
        val aspect = 0.75f
        val mvp = SpatialMeshProjection.mvp(aspect, 0f, SpatialMeshProjection.MAX_ORBIT_DEG)
        val near = SpatialMeshProjection.projectNdc(0.5f, 0.5f, 1f, aspect, mvp)
        val far = SpatialMeshProjection.projectNdc(0.5f, 0.5f, 0f, aspect, mvp)
        val center = SpatialMeshProjection.projectNdc(0.5f, 0.5f, 0.5f, aspect, mvp)
        assertTrue(
            "近景必须比远景位移更大：near=${near.first} far=${far.first} center=${center.first}",
            kotlin.math.abs(near.first - center.first) > kotlin.math.abs(far.first - center.first),
        )
    }

    @Test
    fun edgeZoomKeepsFarEdgeCoveringViewport() {
        // 零倾斜时，远景角点投影后仍须在视口之外（否则四周露黑边）
        val aspect = 1f
        val mvp = SpatialMeshProjection.mvp(aspect, 0f, 0f)
        val farTop = SpatialMeshProjection.projectNdc(0.5f, 0f, 0f, aspect, mvp)
        assertTrue("远景上边缘必须覆盖视口，实际 y=${farTop.second}", farTop.second >= 1f)
        val nearTop = SpatialMeshProjection.projectNdc(0.5f, 0f, 1f, aspect, mvp)
        assertTrue("近景上边缘必须覆盖视口，实际 y=${nearTop.second}", nearTop.second >= 1f)
    }

    @Test
    fun cameraDistanceFillsViewportExactly() {
        // 画面高度 1.0 在零倾斜下应正好映射到 NDC ±1（再乘边缘缩放）
        val mvp = SpatialMeshProjection.mvp(1f, 0f, 0f)
        val centerTop = SpatialMeshProjection.projectNdc(0.5f, 0f, 0.5f, 1f, mvp)
        assertEquals(
            SpatialMeshProjection.EDGE_ZOOM,
            centerTop.second,
            0.02f,
        )
    }
}
