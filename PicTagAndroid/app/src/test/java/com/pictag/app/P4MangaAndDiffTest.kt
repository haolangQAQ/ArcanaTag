package com.pictag.app

import com.pictag.app.data.MangaContinuityAnalyzer
import com.pictag.app.data.MangaContinuityAnalyzer.PairClass
import com.pictag.app.ui.SelectionOps
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * 第 5 批：漫画四维连贯 + 8×8 精细差分 + 全选反选。
 *
 * 全部用**合成像素**构造，避免依赖任何真实图片与 Android 图形栈。
 */
class P4MangaAndDiffTest {

    // ── 工具：造图 ─────────────────────────────────────────────────────

    private fun argb(r: Int, g: Int, b: Int) =
        (0xFF shl 24) or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)

    /** 生成一张图：背景 base 色，可选一个矩形区域覆盖 patch 色。 */
    private fun image(
        w: Int,
        h: Int,
        base: Triple<Int, Int, Int>,
        patch: Rect? = null,
        patchColor: Triple<Int, Int, Int> = base,
    ): IntArray {
        val px = IntArray(w * h) { argb(base.first, base.second, base.third) }
        if (patch != null) {
            for (y in patch.top until patch.bottom) {
                for (x in patch.left until patch.right) {
                    if (x in 0 until w && y in 0 until h) {
                        px[y * w + x] = argb(patchColor.first, patchColor.second, patchColor.third)
                    }
                }
            }
        }
        return px
    }

    private data class Rect(val left: Int, val top: Int, val right: Int, val bottom: Int)

    /** 顶部/底部若干像素填指定颜色（模拟"上页底边与下页顶边衔接"）。 */
    private fun withEdgeBand(
        w: Int,
        h: Int,
        topPx: Int,
        bottomPx: Int,
        bandColor: Triple<Int, Int, Int>,
        base: Triple<Int, Int, Int>,
    ): IntArray {
        val px = image(w, h, base)
        val c = argb(bandColor.first, bandColor.second, bandColor.third)
        for (y in 0 until topPx) for (x in 0 until w) px[y * w + x] = c
        for (y in h - bottomPx until h) for (x in 0 until w) px[y * w + x] = c
        return px
    }

    // ── 1. 信号 A：上下边缘无缝衔接 ─────────────────────────────────────

    @Test
    fun `sliced webtoon with identical cut edges but different content is continuity`() {
        val w = 200
        val h = 150
        // 上一页：底部 16px 是白色分隔带，中间是红色画面
        val pageA = withEdgeBand(
            w, h, topPx = 0, bottomPx = 16,
            bandColor = Triple(255, 255, 255),
            base = Triple(200, 40, 40),
        )
        // 下一页：顶部 16px 也是白色分隔带，中间是蓝色画面（内容完全不同）
        val pageB = withEdgeBand(
            w, h, topPx = 16, bottomPx = 0,
            bandColor = Triple(255, 255, 255),
            base = Triple(30, 30, 200),
        )
        val bottom = MangaContinuityAnalyzer.edgeProfile(pageA, w, h, fromTop = false)
        val top = MangaContinuityAnalyzer.edgeProfile(pageB, w, h, fromTop = true)
        val sim = MangaContinuityAnalyzer.seamSimilarity(bottom, top)

        assertTrue("白色分隔带应高度一致，实际 sim=$sim", sim > 0.95f)
        assertTrue(
            "上下边缘无缝 → 必须判连贯条漫（即使中间画面完全不同）",
            MangaContinuityAnalyzer.isSeamContinuous(bottom, top),
        )

        // 8×8 分块会看到"大面积不同"，但 seam 优先级更高
        val diff = MangaContinuityAnalyzer.blockDiffOf(pageA, w, h, pageB, w, h)
        val cls = MangaContinuityAnalyzer.classifyPair(
            blockDiff = diff,
            seamContinuous = MangaContinuityAnalyzer.isSeamContinuous(bottom, top),
        )
        assertEquals("seam 必须压过 MANGA_PAGE/差分", PairClass.MANGA_CONTINUITY, cls)
    }

    @Test
    fun `different edges are not continuity`() {
        val w = 200
        val h = 150
        val pageA = image(w, h, Triple(10, 10, 10))
        val pageB = image(w, h, Triple(240, 240, 240))
        val bottom = MangaContinuityAnalyzer.edgeProfile(pageA, w, h, fromTop = false)
        val top = MangaContinuityAnalyzer.edgeProfile(pageB, w, h, fromTop = true)
        assertFalse(
            "一黑一白边缘不能算衔接",
            MangaContinuityAnalyzer.isSeamContinuous(bottom, top),
        )
    }

    @Test
    fun `pure white and pure black gutters both count as continuity`() {
        val w = 128
        val white = FloatArray(MangaContinuityAnalyzer.EDGE_TARGET_WIDTH * 3) { 1f }
        val white2 = FloatArray(MangaContinuityAnalyzer.EDGE_TARGET_WIDTH * 3) { 1f }
        assertTrue("纯白分镜留白应衔接", MangaContinuityAnalyzer.isSeamContinuous(white, white2))

        val black = FloatArray(MangaContinuityAnalyzer.EDGE_TARGET_WIDTH * 3) { 0f }
        val black2 = FloatArray(MangaContinuityAnalyzer.EDGE_TARGET_WIDTH * 3) { 0f }
        assertTrue("纯黑分镜留白应衔接", MangaContinuityAnalyzer.isSeamContinuous(black, black2))
    }

    @Test
    fun `same width tolerance is three percent`() {
        assertTrue(MangaContinuityAnalyzer.sameWidth(1000, 1030))
        assertTrue(MangaContinuityAnalyzer.sameWidth(1000, 971))
        assertFalse(MangaContinuityAnalyzer.sameWidth(1000, 1040))
        assertFalse(MangaContinuityAnalyzer.sameWidth(0, 100))
    }

    // ── 2. 8×8 分块三分类 ──────────────────────────────────────────────

    @Test
    fun `identical image is exact duplicate`() {
        val w = 256
        val h = 256
        val a = image(w, h, Triple(120, 130, 140))
        val b = image(w, h, Triple(120, 130, 140))
        val diff = MangaContinuityAnalyzer.blockDiffOf(a, w, h, b, w, h)
        assertEquals("完全相同时 100% 块锁死", 1f, diff.unchangedRatio, 1e-3f)
        val cls = MangaContinuityAnalyzer.classifyPair(diff, phashDistance = 0, dinoCosine = 0.999f)
        assertEquals(PairClass.EXACT_DUPLICATE, cls)
    }

    @Test
    fun `same background with small local change is fine diff`() {
        val w = 256
        val h = 256
        val base = Triple(110, 120, 130)
        val a = image(w, h, base)
        // 在右下 1/8 画面上放一个明显高对比块（约 12% 面积 → 约 12% 块变化）
        val b = image(
            w, h, base,
            patch = Rect(left = 160, top = 160, right = 256, bottom = 256),
            patchColor = Triple(250, 20, 20),
        )
        val diff = MangaContinuityAnalyzer.blockDiffOf(a, w, h, b, w, h)
        assertTrue("大部分块必须锁死，实际 ${diff.unchangedRatio}", diff.unchangedRatio >= 0.55f)
        assertTrue("必须有局部明显变化，实际 ${diff.changedRatio}", diff.changedRatio > 0f)
        val cls = MangaContinuityAnalyzer.classifyPair(diff, phashDistance = 8, dinoCosine = 0.93f)
        assertEquals("锁死背景 + 局部变化 → 精细差分", PairClass.FINE_DIFF, cls)
    }

    @Test
    fun `fine diff never becomes manga`() {
        val w = 256
        val h = 256
        val base = Triple(100, 110, 120)
        val a = image(w, h, base)
        val b = image(
            w, h, base,
            patch = Rect(left = 150, top = 150, right = 256, bottom = 256),
            patchColor = Triple(255, 240, 10),
        )
        val diff = MangaContinuityAnalyzer.blockDiffOf(a, w, h, b, w, h)
        val cls = MangaContinuityAnalyzer.classifyPair(diff, dinoCosine = 0.95f)
        assertEquals(PairClass.FINE_DIFF, cls)
        assertTrue("命中精细差分时 isFineDiff=true", MangaContinuityAnalyzer.classifyPair(diff, dinoCosine = 0.95f) == PairClass.FINE_DIFF)
        assertFalse("命中精细差分时绝不能 isBigCompositionChange", diff.unchangedRatio < MangaContinuityAnalyzer.MANGA_LOCKED_MAX)
    }

    @Test
    fun `totally different pages are manga pages not diff`() {
        val w = 256
        val h = 256
        // 左右两块互换：构图整体改变
        val a = image(w, h, Triple(10, 10, 10), Rect(0, 0, 128, 256), Triple(240, 240, 240))
        val b = image(w, h, Triple(10, 10, 10), Rect(128, 0, 256, 256), Triple(240, 240, 240))
        val diff = MangaContinuityAnalyzer.blockDiffOf(a, w, h, b, w, h)
        assertTrue("大面积变化，锁死块应 < 35%，实际 ${diff.unchangedRatio}", diff.unchangedRatio < 0.35f)
        val cls = MangaContinuityAnalyzer.classifyPair(diff, dinoCosine = 0.6f)
        assertEquals("大面积构图变化 → 漫画/分镜页", PairClass.MANGA_PAGE, cls)
    }

    @Test
    fun `three classes are mutually exclusive by construction`() {
        // 同一份 BlockDiff 只能得到一个分类
        val exact = MangaContinuityAnalyzer.BlockDiff(1.0f, 0f, 0f, 0f)
        val fine = MangaContinuityAnalyzer.BlockDiff(0.70f, 0.15f, 0.15f, 20f)
        val manga = MangaContinuityAnalyzer.BlockDiff(0.20f, 0.60f, 0.20f, 90f)

        assertEquals(PairClass.EXACT_DUPLICATE, MangaContinuityAnalyzer.classifyPair(exact, phashDistance = 0))
        assertEquals(PairClass.FINE_DIFF, MangaContinuityAnalyzer.classifyPair(fine, dinoCosine = 0.95f))
        assertEquals(PairClass.MANGA_PAGE, MangaContinuityAnalyzer.classifyPair(manga))

        // 三个分类互不相等
        val set = setOf(
            MangaContinuityAnalyzer.classifyPair(exact, phashDistance = 0),
            MangaContinuityAnalyzer.classifyPair(fine, dinoCosine = 0.95f),
            MangaContinuityAnalyzer.classifyPair(manga),
        )
        assertEquals(3, set.size)
    }

    // ── 3. 信号 B/D：mangaScore 与长条漫 ───────────────────────────────

    @Test
    fun `gutter detection finds white panel gaps`() {
        val w = 128
        val h = 200
        val gray = IntArray(w * h) { 40 }
        // 在第 80 行制造一条贯穿整页的纯白沟槽
        for (x in 0 until w) gray[80 * w + x] = 255
        val ratio = MangaContinuityAnalyzer.gutterRatio(gray, w, h)
        assertTrue("应检测到沟槽，实际 $ratio", ratio > 0.002f)
    }

    @Test
    fun `plain photo has almost no gutters`() {
        val w = 128
        val h = 200
        val gray = IntArray(w * h) { (it % 97 + 30).coerceIn(0, 255) }
        val ratio = MangaContinuityAnalyzer.gutterRatio(gray, w, h)
        assertTrue("普通照片几乎无贯穿纯色行，实际 $ratio", ratio < 0.01f)
    }

    @Test
    fun `manga score rises with manga tags and gutters`() {
        val comic = MangaContinuityAnalyzer.mangaScore(
            gutterRatio = 0.12f,
            tagHits = 3,
            textRatio = 0.08f,
            aspectRatio = 2.4f,
        )
        val photo = MangaContinuityAnalyzer.mangaScore(
            gutterRatio = 0.001f,
            tagHits = 0,
            textRatio = 0.001f,
            aspectRatio = 0.75f,
        )
        assertTrue("漫画页 score 应达标，实际 ${comic.score}", comic.score >= MangaContinuityAnalyzer.MANGA_SCORE_THRESHOLD)
        assertTrue("普通照片 score 应很低，实际 ${photo.score}", photo.score < 0.2f)
    }

    @Test
    fun `manga tag hits counts known tags`() {
        assertEquals(0, MangaContinuityAnalyzer.mangaTagHits(listOf("landscape", "sky")))
        assertTrue(
            MangaContinuityAnalyzer.mangaTagHits(listOf("comic", "speech_bubble", "monochrome")) >= 3,
        )
        assertTrue(MangaContinuityAnalyzer.mangaTagHits(listOf("漫画", "黑白")) == 2)
    }

    @Test
    fun `single tall webtoon follows 2_2 aspect rule`() {
        assertTrue(MangaContinuityAnalyzer.isSingleWebtoon(800, 1760))
        assertTrue(MangaContinuityAnalyzer.isSingleWebtoon(1000, 2200))
        assertFalse("16:9 竖图不是条漫", MangaContinuityAnalyzer.isSingleWebtoon(1080, 1920))
        assertFalse(MangaContinuityAnalyzer.isSingleWebtoon(0, 100))
    }

    // ── 4. 信号 C：跨页链 ──────────────────────────────────────────────

    @Test
    fun `seam continuity chains pages regardless of dino`() {
        assertTrue(
            MangaContinuityAnalyzer.canChainPages(
                sameWidth = true,
                aspectDiff = 0.01f,
                seamContinuous = true,
                dinoCosine = 0.3f,
                sharedTagCount = 0,
            ),
        )
    }

    @Test
    fun `big change needs dino mid band and shared tags`() {
        val bigChange = MangaContinuityAnalyzer.BlockDiff(0.2f, 0.6f, 0.2f, 80f)
        assertTrue(
            MangaContinuityAnalyzer.canChainPages(
                sameWidth = true, aspectDiff = 0.02f, seamContinuous = false,
                dinoCosine = 0.62f, sharedTagCount = 3, blockDiff = bigChange,
            ),
        )
        assertFalse(
            "无角色交集不能串链",
            MangaContinuityAnalyzer.canChainPages(
                sameWidth = true, aspectDiff = 0.02f, seamContinuous = false,
                dinoCosine = 0.62f, sharedTagCount = 0, blockDiff = bigChange,
            ),
        )
        assertFalse(
            "余弦过高（其实是差分）不能串链",
            MangaContinuityAnalyzer.canChainPages(
                sameWidth = true, aspectDiff = 0.02f, seamContinuous = false,
                dinoCosine = 0.97f, sharedTagCount = 5, blockDiff = bigChange,
            ),
        )
    }

    @Test
    fun `different width never chains`() {
        assertFalse(
            MangaContinuityAnalyzer.canChainPages(
                sameWidth = false, aspectDiff = 0.01f, seamContinuous = true,
                dinoCosine = 0.6f, sharedTagCount = 3,
            ),
        )
    }

    // ── 5. 全选 / 反选 ─────────────────────────────────────────────────

    @Test
    fun `select all adds only visible items`() {
        assertEquals(setOf(1L, 2L, 3L), SelectionOps.selectAll(setOf(1L), listOf(1L, 2L, 3L)))
        assertEquals(setOf(9L), SelectionOps.selectAll(setOf(9L), emptyList()))
    }

    @Test
    fun `invert takes complement of visible only`() {
        // 可见 [1,2,3]，已选 {2,4} → 可见内补集 {1,3} + 可见外保留 {4}
        assertEquals(
            setOf(1L, 3L, 4L),
            SelectionOps.invert(setOf(2L, 4L), listOf(1L, 2L, 3L)),
        )
    }

    @Test
    fun `invert twice restores original within visible range`() {
        val start = setOf(1L, 2L, 5L)
        val visible = listOf(1L, 2L, 3L, 4L)
        val once = SelectionOps.invert(start, visible)
        val twice = SelectionOps.invert(once, visible)
        assertEquals("反选两次应还原", start, twice)
    }

    @Test
    fun `all selected detection`() {
        assertTrue(SelectionOps.isAllSelected(setOf(1L, 2L, 3L), listOf(1L, 2L, 3L)))
        assertFalse(SelectionOps.isAllSelected(setOf(1L, 2L), listOf(1L, 2L, 3L)))
        assertFalse(SelectionOps.isAllSelected(setOf(1L), emptyList()))
    }

    @Test
    fun `toggle select all clears visible but keeps outside`() {
        // 已全选可见 → 取消，但可见外的 9 保留
        assertEquals(
            setOf(9L),
            SelectionOps.toggleSelectAll(setOf(1L, 2L, 9L), listOf(1L, 2L)),
        )
        // 未全选 → 全选
        assertEquals(
            setOf(1L, 2L, 9L),
            SelectionOps.toggleSelectAll(setOf(9L), listOf(1L, 2L)),
        )
    }

    @Test
    fun `retain existing drops stale ids`() {
        assertEquals(setOf(1L, 3L), SelectionOps.retainExisting(setOf(1L, 2L, 3L), listOf(1L, 3L, 4L)))
    }
}
