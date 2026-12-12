package com.pictag.app

import android.graphics.BitmapFactory
import androidx.test.core.app.ApplicationProvider
import com.pictag.app.data.AutoTagger
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

/**
 * B1 验收：v2 词表契约 + Python→Kotlin 预处理/标签对齐对拍。
 *
 * fixture 由 `app/src/test/resources/v2_fixture/fixture.json` 提供，
 * 由 Python onnxruntime 在两张 640x480 / 480x640 测试图上跑 student_pro_q8 生成。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class V2ContractTest {

    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    private fun readAsset(name: String): String =
        context.assets.open(name).use { it.readBytes() }.toString(Charsets.UTF_8)

    @Test
    fun studentJtpVocabContainsArbitrationKeys() {
        val root = JSONObject(readAsset("models/pictag_v322_jtp_tags.json"))
        val arr = root.getJSONArray("tags")
        assertEquals("JTP 词表应为 8886 条", 8886, arr.length())

        val names = HashSet<String>(arr.length())
        for (i in 0 until arr.length()) {
            names += arr.getJSONArray(i).getString(0)
        }
        // 仲裁键必须真实存在，否则端上永远取 0
        assertTrue(names.contains("pokemon_(species)"))
        assertTrue(names.contains("male"))
        assertTrue(names.contains("female"))
        assertTrue(names.contains("explicit"))
    }

    @Test
    fun studentDanbooruVocabIsContinuous() {
        val root = JSONObject(readAsset("models/pictag_v322_wd_tags.json"))
        val arr = root.getJSONArray("tags")
        assertEquals("Danbooru 词表应为 22000 条", 22000, arr.length())
        var active = 0
        val index = HashMap<String, Int>(arr.length())
        for (i in 0 until arr.length()) {
            val row = arr.getJSONArray(i)
            if (row.getInt(1) != 0) active++
            index[row.getString(0)] = i
        }
        assertEquals("mask_d 有效列应为 21655", 21655, active)
        assertEquals("R18 黑名单应为 590 列", 590, root.getJSONArray("r18").length())
        // 抽查高频词条 + v3.2.2 实测命中位（no_humans 必须落在 307，与模型输出对齐）
        for (tag in listOf("1girl", "1boy", "solo", "pokemon_(creature)", "explicit")) {
            assertTrue("词表缺少 $tag", index.containsKey(tag))
        }
        assertEquals("no_humans 索引错位，模型输出会整体错位", 307, index["no_humans"])
    }

    @Test
    fun wdPreprocessingIsBgrMinusOneToOne() {
        val tagger = AutoTagger(context)
        // 纯红图：BGR 排布下 B 通道 = -1，R 通道 = +1
        val bmp = android.graphics.Bitmap.createBitmap(64, 64, android.graphics.Bitmap.Config.ARGB_8888)
        bmp.eraseColor(android.graphics.Color.RED)
        val input = tagger.wdConvNextInput(bmp)
        bmp.recycle()
        assertEquals("预处理张量长度应为 3*448*448", 3 * 448 * 448, input.size)
        val plane = 448 * 448
        assertEquals("B 通道应为 -1（BGR 排布）", -1f, input[0], 1e-4f)
        assertEquals("G 通道应为 -1", -1f, input[plane], 1e-4f)
        assertEquals("R 通道应为 +1", 1f, input[2 * plane], 1e-4f)
    }

    @Test
    fun arbitrationTriggersWithStudentJtpKeys() {
        val catalog = com.pictag.app.data.TagCatalog.load(context)
        // #7 性别：male_only 高、female 低 → 必须压掉 1girl
        val g = catalog.mapScores(
            scores = mapOf("1girl" to 0.90f, "1boy" to 0.30f),
            jtpScores = mapOf("male_only" to 0.95f, "male" to 0.96f, "female" to 0.02f),
        )
        assertTrue("male_only 未压制 1girl", g.none { it.first.id == "1girl" })
        // #8 宝可梦：jtp 两路都低 → 必须 veto pokemon_(creature)
        val p = catalog.mapScores(
            scores = mapOf("pokemon_(creature)" to 0.60f),
            jtpScores = mapOf("pokemon" to 0.10f, "pokemon_(species)" to 0.05f),
        )
        assertTrue("非宝可梦未被 veto", p.none { it.first.id == "pokemon_(creature)" })
    }

    private fun fixture(): JSONObject = JSONObject(
        javaClass.classLoader!!.getResourceAsStream("v2_fixture/fixture.json")!!
            .readBytes().toString(Charsets.UTF_8)
    )

    @Test
    fun camiePreprocessingMatchesPythonFixture() {
        val fx = fixture()
        val tagger = AutoTagger(context)
        for (key in listOf("test_0", "test_1")) {
            val bytes = javaClass.classLoader!!.getResourceAsStream("v2_fixture/$key.png")!!.readBytes()
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: error("decode $key")
            val input = tagger.camieInput(bmp)
            assertEquals("Camie 张量长度应为 3*512*512", 3 * 512 * 512, input.size)
            val sum = input.sumOf { it.toDouble() }
            val exp = fx.getJSONObject(key).getDouble("camie_input_sum")
            val delta = abs(sum - exp) / abs(exp)
            println("CAMIE_DELTA $key kotlin=%.2f python=%.2f delta=%.4f".format(sum, exp, delta))
            assertTrue("$key Camie 预处理漂移过大 delta=$delta", delta < 0.05)
        }
    }

    @Test
    fun camieStaysDisabledAfterGplRemoval() {
        val tagger = AutoTagger(context)
        val plain = mapOf("1girl" to 0.60f, "1boy" to 0.10f)
        // v1.2.9：Camie（GPL-3.0）已从 assets 移除，任何内存档位 / 串行高精开关都不得再触发二级补标。
        tagger.configure(com.pictag.app.data.TaggingOptions(memoryTierGb = 8))
        assertFalse("8G 默认不应全量融合", tagger.shouldRunCamie(plain))
        tagger.configure(com.pictag.app.data.TaggingOptions(memoryTierGb = 8, serialHighPrecision = true))
        assertFalse("串行高精也不得再触发（模型已移除）", tagger.shouldRunCamie(plain))
        tagger.configure(com.pictag.app.data.TaggingOptions(memoryTierGb = 16))
        assertFalse("16G 也不得融合", tagger.shouldRunCamie(plain))
        tagger.configure(com.pictag.app.data.TaggingOptions(memoryTierGb = 12))
        assertFalse("性别胶着也不得触发", tagger.shouldRunCamie(mapOf("1girl" to 0.50f, "1boy" to 0.45f)))
        assertFalse("宝可梦疑难也不得触发", tagger.shouldRunCamie(mapOf("pokemon_(creature)" to 0.50f)))
    }

    @Test
    fun nudeV2ParsingTriggersR18() {
        val tagger = AutoTagger(context)
        val anchors = 8400
        val flat = FloatArray(22 * anchors)
        flat[7 * anchors + 3] = 0.92f    // explicit 类
        flat[6 * anchors + 10] = 0.55f   // buttocks_exposed
        val d = tagger.parseNudeOutput(flat)
        assertEquals(0.92f, d.explicitMax, 1e-4f)
        assertEquals(0.55f, d.buttocksExposedMax, 1e-4f)
        assertEquals(0f, d.feetExposedMax, 1e-4f)
        assertTrue("explicit 0.92 应触发 R18", tagger.computeFusedR18(0f, d.explicitMax, 0f))
        assertFalse("全零不应触发 R18", tagger.computeFusedR18(0f, 0f, 0f))
    }
}
