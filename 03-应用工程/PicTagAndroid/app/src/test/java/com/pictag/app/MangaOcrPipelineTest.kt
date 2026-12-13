package com.pictag.app

import android.graphics.Rect
import com.pictag.app.data.ImageTranslator
import com.pictag.app.data.MangaOcrNoiseFilter
import com.pictag.app.data.MangaOcrRefiner
import com.pictag.app.data.MarianTranslator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * v1.3.x 方案 1（OCR 链路）与方案 2（Marian 动态 token）的纯函数契约。
 *
 * 全部不碰模型/不碰数据库：精修器只测**准入闸门与解码/清洗**这些决定性逻辑，
 * ONNX 前向由真机验证（未安装时链路必须静默跳过）。
 */
@RunWith(RobolectricTestRunner::class)
class MangaOcrPipelineTest {

    // ── 1. 噪声过滤 ────────────────────────────────────────────────────

    @Test
    fun isolatedAsciiInsideKanaIsDropped() {
        // 前后各 2+ 假名 → 判为识别噪声
        assertEquals("あいうえお", MangaOcrNoiseFilter.clean("あいう@えお"))
        assertEquals("こんにちは", MangaOcrNoiseFilter.clean("こんにgちは"))
    }

    @Test
    fun asciiNextToNonKanaIsKept() {
        // 前面只有 1 个假名、再往前是汉字 → 不满足窗口，保留（宁可留噪，不可误删）
        assertEquals("今日はg いい天気", MangaOcrNoiseFilter.clean("今日はg いい天気"))
        // 真正的英文短语（连续 ASCII）绝不删
        assertEquals("これはOKです", MangaOcrNoiseFilter.clean("これはOKです"))
    }

    @Test
    fun pathologicalRepeatsAreCompressedButLegitOnesAreKept() {
        assertEquals("あ", MangaOcrNoiseFilter.clean("ああああ"))
        // 长音符、波浪线属于合法重复，压在台词里保留
        assertEquals("そうかーー", MangaOcrNoiseFilter.clean("そうかーー"))
        // 纯符号行整体丢弃（省略号/感叹号本身就是合法重复，但整行没有内容）
        assertEquals("", MangaOcrNoiseFilter.clean("…………"))
        assertEquals("", MangaOcrNoiseFilter.clean("！！！"))
        // 有内容时，合法的 …… / ！？ 不被压缩
        assertEquals("え……そうなの？", MangaOcrNoiseFilter.clean("え……そうなの？"))
    }

    @Test
    fun pureSymbolLinesAreDropped() {
        assertEquals("", MangaOcrNoiseFilter.clean("……"))
        assertEquals("", MangaOcrNoiseFilter.clean("!!!???"))
        assertEquals("", MangaOcrNoiseFilter.clean("   "))
        // 数字行保留（可能是页码/编号）
        assertEquals("12", MangaOcrNoiseFilter.clean("12"))
    }

    @Test
    fun cleanLinesDropsEmptyResultsButKeepsOrder() {
        val out = MangaOcrNoiseFilter.cleanLines(listOf("ああああ", "……", "いい", ""))
        assertEquals(listOf("あ", "いい"), out)
    }

    // ── 2. 精修器准入闸门 ──────────────────────────────────────────────

    @Test
    fun refinerOnlyAcceptsSmallConfidentBlocks() {
        assertTrue(MangaOcrRefiner.shouldAttempt("おはよう"))
        assertTrue(MangaOcrRefiner.shouldAttempt("あいうえお\nかきくけこ"))
        // 单行超过 20 字 → 不精修
        assertFalse(MangaOcrRefiner.shouldAttempt("あ".repeat(21)))
        // 行数超过 8 → 不精修
        assertFalse(MangaOcrRefiner.shouldAttempt((1..9).joinToString("\n") { "あ" }))
        // 总长超过 96 字 → 不精修
        assertFalse(MangaOcrRefiner.shouldAttempt((1..6).joinToString("\n") { "あ".repeat(20) }))
        // 空 / 纯符号 → 不精修
        assertFalse(MangaOcrRefiner.shouldAttempt(""))
        assertFalse(MangaOcrRefiner.shouldAttempt("……"))
    }

    @Test
    fun cropRectExpandsAndClampsInsideImage() {
        val r = MangaOcrRefiner.cropRectFor(Rect(10, 10, 50, 50), width = 100, height = 100)
        assertEquals(Rect(6, 6, 54, 54), r)
        // 贴边时不越界
        val edge = MangaOcrRefiner.cropRectFor(Rect(0, 0, 99, 99), width = 100, height = 100)
        assertEquals(Rect(0, 0, 100, 100), edge)
    }

    @Test
    fun preprocessConfigFallsBackToNeutralInsteadOfImageNetDefaults() {
        val fallback = MangaOcrRefiner.parsePreprocessConfig(null)
        assertEquals(0.5f, fallback.mean[0])
        assertEquals(0.5f, fallback.std[0])

        val parsed = MangaOcrRefiner.parsePreprocessConfig(
            """{"image_mean":[0.7,0.6,0.5],"image_std":[0.3,0.2,0.1],"size":{"height":224}}""",
        )
        assertEquals(0.7f, parsed.mean[0])
        assertEquals(0.1f, parsed.std[2])
        assertEquals(224, parsed.size)

        // 非法 std（0）不能被除零：退回中性默认
        val bad = MangaOcrRefiner.parsePreprocessConfig("""{"image_std":[0,0,0]}""")
        assertEquals(0.5f, bad.std[0])
    }

    @Test
    fun normalizationProducesNchwTensor() {
        val size = 2
        val white = 0xFFFFFFFF.toInt()
        val black = 0xFF000000.toInt()
        val pixels = intArrayOf(white, black, white, black)
        val out = MangaOcrRefiner.normalizeToTensor(
            pixels,
            size,
            floatArrayOf(0.5f, 0.5f, 0.5f),
            floatArrayOf(0.5f, 0.5f, 0.5f),
        )
        assertEquals(3 * size * size, out.size)
        assertEquals(1f, out[0])   // R 平面第一个像素（白）
        assertEquals(-1f, out[1])  // R 平面第二个像素（黑）
        assertEquals(1f, out[2 * size * size]) // G 平面起点
    }

    @Test
    fun tokenDecodingJoinsJapaneseWithoutSpaces() {
        val vocab = listOf("[PAD]", "[UNK]", "[CLS]", "[SEP]", "[MASK]", "こ", "ん", "に", "ち", "は")
        assertEquals("こんにちは", MangaOcrRefiner.decodeTokenIds(listOf(2, 5, 6, 7, 8, 9, 3), vocab))
        // ## 子词直接拼在前一个 token 后
        val subwordVocab = listOf("[PAD]", "[UNK]", "[CLS]", "[SEP]", "[MASK]", "ゴ", "##ー", "ル")
        assertEquals("ゴール", MangaOcrRefiner.decodeTokenIds(listOf(5, 6, 7), subwordVocab))
        // 越界 id 直接跳过，不抛异常
        assertEquals("こ", MangaOcrRefiner.decodeTokenIds(listOf(5, 999), vocab))
    }

    @Test
    fun implausibleRefinementsAreRejected() {
        // 长度差太大 → 幻觉
        assertFalse(MangaOcrRefiner.isPlausible("あ", "こんにちは世界のみなさん"))
        assertFalse(MangaOcrRefiner.isPlausible("あ".repeat(60), "おはよう"))
        // 没有假名/汉字 → decoder 跑飞
        assertFalse(MangaOcrRefiner.isPlausible("hello", "おはよう"))
        // 正常精修
        assertTrue(MangaOcrRefiner.isPlausible("おはようございます", "おはようこざいます"))
    }

    // ── 3. 两级聚类合并 ───────────────────────────────────────────────

    @Test
    fun adjacentBubblesAreNotWeldedIntoOneColumn() {
        // 气泡 A：两行；气泡 B：两行，中间隔了两个行高
        val lines = listOf(
            ImageTranslator.OcrLine("あああ", Rect(10, 10, 110, 30)),
            ImageTranslator.OcrLine("いいい", Rect(10, 34, 110, 54)),
            ImageTranslator.OcrLine("ううう", Rect(10, 96, 110, 116)),
            ImageTranslator.OcrLine("えええ", Rect(10, 120, 110, 140)),
        )
        val merged = ImageTranslator.mergeBubbles(lines)
        assertEquals("两个气泡必须分成两块", 2, merged.size)
        assertEquals("あああいいい", merged[0].text)
        assertEquals("うううえええ", merged[1].text)
    }

    @Test
    fun eighteenLineColumnIsSplitByTheSixLineGate() {
        // 18 行整栏：必须被「框高 ≤ 6 行」闸门切开，不能焊成一个大框
        val lines = (0 until 18).map { i ->
            ImageTranslator.OcrLine("行$i", Rect(10, 10 + i * 24, 110, 30 + i * 24))
        }
        val merged = ImageTranslator.mergeBubbles(lines)
        assertTrue("必须切成多块，实际 ${merged.size}", merged.size >= 3)
        merged.forEach { block ->
            val lineCount = block.text.split("行").filter { it.isNotEmpty() }.size
            assertTrue("单块不得超过 6 行，实际 $lineCount（${block.text}）", lineCount <= 6)
        }
    }

    @Test
    fun shortVerticalColumnsMergeRightToLeft() {
        // 短竖排：30 宽 60 高（比值 2.0 < 2.2），紧邻同带 → 仍按列从右到左
        val right = ImageTranslator.OcrLine("こんにちは", Rect(46, 10, 76, 70))
        val left = ImageTranslator.OcrLine("さようなら", Rect(10, 10, 40, 70))
        val merged = ImageTranslator.mergeBubbles(listOf(left, right))
        assertEquals(1, merged.size)
        assertEquals("こんにちはさようなら", merged[0].text)
    }

    @Test
    fun shortHorizontalLineIsNotTreatedAsColumn() {
        // 一行两三个字的横排（高/宽 = 1.5）：不能按竖排从右往左拼
        val a = ImageTranslator.OcrLine("はい", Rect(10, 10, 60, 30))
        val b = ImageTranslator.OcrLine("そうだ", Rect(10, 34, 80, 54))
        val merged = ImageTranslator.mergeBubbles(listOf(a, b))
        assertEquals(1, merged.size)
        assertEquals("はいそうだ", merged[0].text)
    }

    @Test
    fun clusterBubblesKeepsFarAwayLinesSeparate() {
        val clusters = ImageTranslator.clusterBubbles(
            listOf(
                ImageTranslator.OcrLine("a", Rect(0, 0, 50, 20)),
                ImageTranslator.OcrLine("b", Rect(400, 400, 450, 420)),
            ),
        )
        assertEquals(2, clusters.size)
    }

    // ── 4. OCR 两路择优 ───────────────────────────────────────────────

    @Test
    fun japaneseResultWinsWhenKanaRatioIsHealthy() {
        val ja = listOf(ImageTranslator.OcrLine("おはようございます", Rect(0, 0, 100, 20)))
        val en = listOf(ImageTranslator.OcrLine("garbled text that is much longer", Rect(0, 0, 100, 20)))
        assertTrue(ImageTranslator.kanaRatioOf(ja) >= ImageTranslator.KANA_RATIO_MIN)
        assertEquals(ja, ImageTranslator.chooseOcrResult(ja, en))
    }

    @Test
    fun englishResultWinsWhenJapaneseReadsGarbage() {
        val ja = listOf(ImageTranslator.OcrLine("gu@%", Rect(0, 0, 100, 20)))
        val en = listOf(ImageTranslator.OcrLine("Good morning everyone", Rect(0, 0, 100, 20)))
        assertEquals(0f, ImageTranslator.kanaRatioOf(ja))
        assertEquals(en, ImageTranslator.chooseOcrResult(ja, en))
    }

    @Test
    fun chooseOcrResultHandlesEmptySides() {
        val ja = listOf(ImageTranslator.OcrLine("あ", Rect(0, 0, 10, 20)))
        assertEquals(ja, ImageTranslator.chooseOcrResult(ja, emptyList()))
        assertEquals(ja, ImageTranslator.chooseOcrResult(emptyList(), ja))
        assertTrue(ImageTranslator.chooseOcrResult(emptyList(), emptyList()).isEmpty())
    }

    // ── 5. Marian 动态 token ──────────────────────────────────────────

    @Test
    fun marianTokenBudgetMatchesGgufFormula() {
        assertEquals(96, MarianTranslator.maxNewTokensFor(10))
        assertEquals(200, MarianTranslator.maxNewTokensFor(100))
        assertEquals(320, MarianTranslator.maxNewTokensFor(500))
        // 与 GGUF 侧同一口径
        (0..200 step 7).forEach { chars ->
            assertEquals(
                "chars=$chars 两侧口径必须一致",
                com.pictag.app.data.MangaGgufTranslator.maxNewTokensFor(chars),
                MarianTranslator.maxNewTokensFor(chars),
            )
        }
    }

    @Test
    fun comicBubbleDetectorKeepsOrphanBubbles() {
        val labels = longArrayOf(
            com.pictag.app.data.ComicBubbleDetector.LABEL_BUBBLE.toLong(),
            com.pictag.app.data.ComicBubbleDetector.LABEL_BUBBLE.toLong(),
            com.pictag.app.data.ComicBubbleDetector.LABEL_TEXT_BUBBLE.toLong(),
        )
        val boxes = arrayOf(
            floatArrayOf(10f, 10f, 110f, 110f),
            floatArrayOf(200f, 10f, 300f, 110f),
            floatArrayOf(20f, 20f, 100f, 100f),
        )
        val scores = floatArrayOf(0.9f, 0.85f, 0.8f)
        val dets = com.pictag.app.data.ComicBubbleDetector.postprocess(labels, boxes, scores, 400, 400)
        assertEquals("应保留 text_bubble 及未被覆盖的孤立 bubble", 2, dets.size)
        assertTrue(dets.any { it.box == Rect(200, 10, 300, 110) })
    }
}
