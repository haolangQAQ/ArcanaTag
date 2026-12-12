package com.pictag.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.pictag.app.data.MagoTokenizer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Mago 分词器与 Python 参考实现的逐 token 对齐（20 条中/日/英测试句）。
 *
 * 基准文件 `src/test/resources/mago_tokenizer_parity.json` 由
 * `app/src/main/assets/models/tokenizer.json` 用同一套规则在 Python 侧生成：
 * 归一化（NFKC + 去控制字符 + 折叠空格）→ Metaspace → Unigram Viterbi。
 *
 * 断言的是**完全相等**（含顺序与数量），不做容差。
 */
@RunWith(RobolectricTestRunner::class)
class MagoTokenizerParityTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun parityCases(): JSONObject {
        val stream = checkNotNull(
            javaClass.classLoader?.getResourceAsStream("mago_tokenizer_parity.json"),
        ) { "缺少 mago_tokenizer_parity.json" }
        return JSONObject(stream.bufferedReader().use { it.readText() })
    }

    @Test
    fun tokenizerLoadsWithExpectedVocabSize() {
        val model = MagoTokenizer.load(context)
        assertNotNull("tokenizer.json 必须能加载", model)
        assertEquals("词表规模应为 40000", 40000, model!!.size)
    }

    @Test
    fun twentySentencesMatchPythonTokenByToken() {
        val model = checkNotNull(MagoTokenizer.load(context))
        val data = parityCases()
        val cases = data.getJSONArray("cases")
        assertTrue("基准用例应为 20 条", cases.length() == 20)

        for (i in 0 until cases.length()) {
            val case = cases.getJSONObject(i)
            val text = case.getString("text")
            val expectedNorm = case.getString("normalized")
            val expectedIds = case.getJSONArray("ids").let { arr ->
                LongArray(arr.length()) { arr.getLong(it) }
            }
            val expectedPadded = case.getJSONArray("padded").let { arr ->
                LongArray(arr.length()) { arr.getLong(it) }
            }

            assertEquals(
                "归一化结果不一致：$text",
                expectedNorm,
                MagoTokenizer.normalize(text),
            )
            val actualIds = MagoTokenizer.encodeIds(model, text)
            assertEquals(
                "token 数量不一致（${text.take(12)}）：expected=${expectedIds.size} actual=${actualIds.size} " +
                    "actualHead=${actualIds.take(6)} expectedHead=${expectedIds.take(6)}",
                expectedIds.size,
                actualIds.size,
            )
            assertEquals(
                "token 序列不一致：${text.take(12)}",
                expectedIds.toList(),
                actualIds,
            )
            assertEquals(
                "补齐后的 id 序列不一致：$text",
                expectedPadded.toList(),
                MagoTokenizer.encode(model, text).toList(),
            )
        }
    }

    @Test
    fun paddedSequenceHasBosEosAndPad() {
        val model = checkNotNull(MagoTokenizer.load(context))
        val ids = MagoTokenizer.encode(model, "兽人 少女")
        assertEquals("长度固定 64", 64, ids.size)
        assertEquals(MagoTokenizer.BOS_ID, ids[0])
        val eosIndex = ids.indexOfFirst { it == MagoTokenizer.EOS_ID }
        assertTrue("必须含 EOS", eosIndex > 0)
        assertTrue(
            "EOS 之后必须全是 PAD",
            ids.drop(eosIndex + 1).all { it == MagoTokenizer.PAD_ID },
        )
        val mask = MagoTokenizer.attentionMask(ids)
        assertEquals(64, mask.size)
        assertEquals(0L, mask.last())
        assertEquals(1L, mask[0])
    }

    @Test
    fun overlongInputIsTruncatedNotOverflowed() {
        val model = checkNotNull(MagoTokenizer.load(context))
        val long = "兽人".repeat(80)
        val ids = MagoTokenizer.encode(model, long)
        assertEquals(64, ids.size)
        assertEquals(MagoTokenizer.EOS_ID, ids[63])
    }

    @Test
    fun emptyInputStillProducesTemplate() {
        val model = checkNotNull(MagoTokenizer.load(context))
        // Metaspace prepend_scheme=always：即使输入为空，也会产出一个 `▁` piece（与参考实现一致）。
        val ids = MagoTokenizer.encode(model, "")
        assertEquals(MagoTokenizer.BOS_ID, ids[0])
        assertEquals("空输入只有 ▁ 一个内容 token", 1, MagoTokenizer.encodeIds(model, "").size)
        assertEquals(MagoTokenizer.EOS_ID, ids[2])
        assertTrue(ids.drop(3).all { it == MagoTokenizer.PAD_ID })
    }
}
