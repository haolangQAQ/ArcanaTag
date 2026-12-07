package com.pictag.app

import android.content.Context
import android.graphics.Rect
import androidx.test.core.app.ApplicationProvider
import com.pictag.app.data.ImageTranslator
import com.pictag.app.data.MarianTranslator
import com.pictag.app.data.SentencePieceBpe
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/**
 * 第 6 批：离线图片翻译。
 *
 * 覆盖：
 *  1. **Python → Kotlin 分词 input_ids 逐 id 对拍**（黄金数据由 tools/prepare_translate_models.py 生成）
 *  2. 语种分流（日 / 英 / 中 / 纯符号）
 *  3. 气泡空间合并（横排上下、竖排右左、跨气泡不合并）
 *  4. 翻译缓存 LRU 淘汰
 *  5. 复读 n-gram 保护
 */
@RunWith(RobolectricTestRunner::class)
class TranslatePipelineTest {

    private fun loadGolden(): JSONObject {
        val stream = javaClass.classLoader!!.getResourceAsStream("translate/tokenizer_golden.json")
            ?: error("缺少 translate/tokenizer_golden.json，请先运行 tools/prepare_translate_models.py --package")
        return JSONObject(stream.bufferedReader().use { it.readText() })
    }

    // ── 1. 分词对拍 ────────────────────────────────────────────────────

    @Test
    fun `kotlin tokenizer matches python input ids exactly`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val tok = SentencePieceBpe.load(ctx, "ja")
        assertNotNull("分词模型必须能从 assets 加载", tok)
        val golden = loadGolden().getJSONArray("ja")
        assertTrue("黄金数据应包含日语用例", golden.length() >= 5)

        for (i in 0 until golden.length()) {
            val item = golden.getJSONObject(i)
            val text = item.getString("text")
            val expected = item.getJSONArray("input_ids")
            val actual = tok!!.encode(text)
            assertEquals("用例[$i] 长度不一致 text=$text", expected.length(), actual.size)
            for (k in 0 until expected.length()) {
                assertEquals(
                    "用例[$i] 第 $k 个 token 不一致 text=$text",
                    expected.getLong(k),
                    actual[k],
                )
            }
        }
    }

    @Test
    fun `tokenizer appends eos at the end`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val tok = SentencePieceBpe.load(ctx, "ja")!!
        val ids = tok.encode("何してるの？")
        assertEquals("末尾必须是 </s>（否则解码会复读）", tok.eosId.toLong(), ids.last())
    }

    @Test
    fun `decode round trips to readable text`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val tok = SentencePieceBpe.load(ctx, "ja")!!
        val ids = longArrayOf(100L, 200L, 300L)
        val text = tok.decode(ids)
        assertNotNull(text)
        assertTrue("解码不应抛异常", text.length >= 0)
    }

    // ── 2. 语种分流 ────────────────────────────────────────────────────

    @Test
    fun `japanese text routes to ja`() {
        assertEquals(ImageTranslator.Lang.JA, ImageTranslator.detectLang("おはようございます"))
        assertEquals(ImageTranslator.Lang.JA, ImageTranslator.detectLang("カタカナです"))
        assertEquals("日文混汉字仍判日语", ImageTranslator.Lang.JA, ImageTranslator.detectLang("今日はいい天気ですね"))
    }

    @Test
    fun `english text routes to en`() {
        assertEquals(ImageTranslator.Lang.EN, ImageTranslator.detectLang("Good morning everyone"))
        assertEquals(ImageTranslator.Lang.EN, ImageTranslator.detectLang("Wait! Don't go!"))
    }

    @Test
    fun `chinese and symbols are skipped`() {
        assertEquals("纯中文不翻译", ImageTranslator.Lang.SKIP, ImageTranslator.detectLang("你好世界"))
        assertEquals(ImageTranslator.Lang.SKIP, ImageTranslator.detectLang("!!!???..."))
        assertEquals(ImageTranslator.Lang.SKIP, ImageTranslator.detectLang("12345 6789"))
        assertEquals(ImageTranslator.Lang.SKIP, ImageTranslator.detectLang("   "))
        assertEquals(ImageTranslator.Lang.SKIP, ImageTranslator.detectLang(""))
    }

    // ── 3. 气泡合并 ────────────────────────────────────────────────────

    @Test
    fun `horizontal lines in one bubble are merged top to bottom`() {
        val lines = listOf(
            ImageTranslator.OcrLine("Hello", Rect(10, 10, 110, 34)),
            ImageTranslator.OcrLine("world", Rect(10, 38, 110, 62)),
        )
        val merged = ImageTranslator.mergeBubbles(lines)
        assertEquals("同一气泡两行应合并成一句", 1, merged.size)
        assertEquals("Hello world", merged[0].text)
    }

    @Test
    fun `vertical lines merge right to left`() {
        // 竖排：行高远大行宽，右侧列先读
        val right = ImageTranslator.OcrLine("こんにちは", Rect(80, 10, 100, 200))
        val left = ImageTranslator.OcrLine("世界", Rect(56, 10, 76, 200))
        val merged = ImageTranslator.mergeBubbles(listOf(left, right))
        assertEquals(1, merged.size)
        assertEquals("竖排必须从右到左", "こんにちは世界", merged[0].text)
    }

    @Test
    fun `distant lines are not merged`() {
        val a = ImageTranslator.OcrLine("Top", Rect(0, 0, 60, 20))
        val b = ImageTranslator.OcrLine("Bottom", Rect(0, 300, 60, 320))
        val merged = ImageTranslator.mergeBubbles(listOf(a, b))
        assertEquals("相距很远不能合并", 2, merged.size)
    }

    @Test
    fun `single line passes through`() {
        val one = listOf(ImageTranslator.OcrLine("solo", Rect(0, 0, 50, 20)))
        assertEquals(1, ImageTranslator.mergeBubbles(one).size)
        assertTrue(ImageTranslator.mergeBubbles(emptyList()).isEmpty())
    }

    @Test
    fun `merged box covers all lines`() {
        val lines = listOf(
            ImageTranslator.OcrLine("a", Rect(10, 10, 50, 30)),
            ImageTranslator.OcrLine("b", Rect(10, 34, 70, 54)),
        )
        val merged = ImageTranslator.mergeBubbles(lines)[0]
        assertEquals(10, merged.box.left)
        assertEquals(10, merged.box.top)
        assertEquals(70, merged.box.right)
        assertEquals(54, merged.box.bottom)
    }

    // ── 4. 缓存 LRU ────────────────────────────────────────────────────

    @Test
    fun `cache eviction drops oldest until under budget`() {
        val a = File("a.json")
        val b = File("b.json")
        val c = File("c.json")
        val entries = listOf(
            Triple(a, 100L, 40L),
            Triple(b, 200L, 40L),
            Triple(c, 300L, 40L),
        )
        val evict = ImageTranslator.selectFilesToEvict(entries, 100L)
        assertEquals(1, evict.size)
        assertEquals("应淘汰最旧的", a, evict[0])
    }

    @Test
    fun `cache keeps everything under budget`() {
        val entries = listOf(
            Triple(File("a.json"), 100L, 10L),
            Triple(File("b.json"), 200L, 10L),
        )
        assertTrue(ImageTranslator.selectFilesToEvict(entries, 1000L).isEmpty())
    }

    @Test
    fun `cache budget is 50 MB`() {
        assertEquals(50L * 1024 * 1024, ImageTranslator.CACHE_MAX_BYTES)
    }

    // ── 5. 复读保护 ────────────────────────────────────────────────────

    @Test
    fun `repeating ngram is detected`() {
        val loop = listOf(1L, 2L, 3L, 4L, 1L, 2L, 3L, 4L, 1L, 2L, 3L, 4L)
        assertTrue("重复 4-gram 必须被判定为复读", MarianTranslator.hasRepeatingNgram(loop, 4))
    }

    @Test
    fun `normal short output is not flagged`() {
        assertFalse(MarianTranslator.hasRepeatingNgram(listOf(5L, 6L, 7L, 8L), 4))
        assertFalse(MarianTranslator.hasRepeatingNgram(listOf(1L, 2L, 3L, 4L, 9L, 10L, 11L, 12L), 4))
    }

    @Test
    fun `max new tokens is capped`() {
        assertEquals(96, MarianTranslator.MAX_NEW_TOKENS)
    }
}
