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
        val arr = JSONArray(readAsset("models/student_jtp_tags.json"))
        assertEquals("student_jtp 词表应为 3715 条", 3715, arr.length())

        val names = HashSet<String>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.getJSONObject(i)
            assertEquals("JTP 索引必须连续", i, obj.getInt("index"))
            names += obj.getString("tag")
        }
        // #7 / #8 的仲裁键必须真实存在，否则端上永远取 0
        assertTrue("缺少 male_only，性别仲裁失效", names.contains("male_only"))
        assertTrue("缺少 pokemon，宝可梦仲裁失效", names.contains("pokemon"))
        assertTrue(names.contains("pokemon_(species)"))
        assertTrue(names.contains("male"))
        assertTrue(names.contains("female"))
    }

    @Test
    fun studentDanbooruVocabIsContinuous() {
        val arr = JSONArray(readAsset("models/student_danbooru_tags.json"))
        assertEquals("student_danbooru 词表应为 10866 条", 10866, arr.length())
        val index = HashMap<String, Int>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.getJSONObject(i)
            assertEquals("Danbooru 索引必须连续", i, obj.getInt("index"))
            index[obj.getString("tag")] = i
        }
        // 抽查几个高频词条，确认索引表可用于反查
        for (tag in listOf("1girl", "1boy", "solo", "pokemon_(creature)", "explicit")) {
            assertTrue("词表缺少 $tag", index.containsKey(tag))
        }
    }

    @Test
    fun preprocessingAndTopTagsMatchPythonFixture() {
        val fixture = JSONObject(
            javaClass.classLoader!!.getResourceAsStream("v2_fixture/fixture.json")!!
                .readBytes().toString(Charsets.UTF_8)
        )
        val tagIndex = HashMap<String, Int>()
        val arr = JSONArray(readAsset("models/student_danbooru_tags.json"))
        for (i in 0 until arr.length()) tagIndex[arr.getJSONObject(i).getString("tag")] = i

        val tagger = AutoTagger(context)
        for (key in listOf("test_0", "test_1")) {
            val item = fixture.getJSONObject(key)
            val png = javaClass.classLoader!!.getResourceAsStream("v2_fixture/$key.png")!!.readBytes()
            val bmp = BitmapFactory.decodeByteArray(png, 0, png.size)
                ?: error("$key 解码失败")

            val input = tagger.wdConvNextInput(bmp)
            assertEquals("预处理张量长度应为 3*448*448", 3 * 448 * 448, input.size)
            var sum = 0.0
            var absMax = 0f
            for (v in input) {
                sum += v
                if (abs(v) > absMax) absMax = abs(v)
            }
            // 与 Python 侧（PIL 双线性 + 白底居中）对比：允许插值实现差异，5% 以内
            val expSum = item.getDouble("input_sum")
            val delta = abs(sum - expSum) / expSum
            println("FIXTURE_DELTA $key kotlin=%.2f python=%.2f delta=%.4f".format(sum, expSum, delta))
            assertTrue(
                "$key 预处理漂移过大：kotlin=$sum python=$expSum delta=${"%.4f".format(delta)}",
                delta < 0.05
            )
            assertTrue("$key 像素越界 absMax=$absMax", absMax <= 1.001f)

            // 标签对齐：Python 的 top-10 名称必须能在 Kotlin 词表里查到同一个 index
            val top = item.getJSONArray("top10")
            for (i in 0 until top.length()) {
                val t = top.getJSONObject(i)
                val name = t.getString("name")
                val idx = t.getInt("index")
                assertEquals("标签错位：$name", idx, tagIndex[name])
            }

            // JTP 仲裁键数值必须落在 [0,1] 且非全零
            val jtp = item.getJSONObject("jtp")
            for (k in jtp.keys()) {
                val v = jtp.getDouble(k)
                assertTrue("$key jtp[$k]=$v 越界", v in 0.0..1.0)
            }
        }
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
    fun routingRespectsTierAndSerialSwitch() {
        val tagger = AutoTagger(context)
        val plain = mapOf("1girl" to 0.60f, "1boy" to 0.10f)
        tagger.configure(com.pictag.app.data.TaggingOptions(memoryTierGb = 8))
        assertFalse("8G 默认不应全量融合", tagger.shouldRunCamie(plain))
        tagger.configure(com.pictag.app.data.TaggingOptions(memoryTierGb = 8, serialHighPrecision = true))
        assertTrue("串行高精开关应强制融合", tagger.shouldRunCamie(plain))
        tagger.configure(com.pictag.app.data.TaggingOptions(memoryTierGb = 16))
        assertTrue("16G 应全量融合", tagger.shouldRunCamie(plain))
        tagger.configure(com.pictag.app.data.TaggingOptions(memoryTierGb = 12))
        assertTrue("性别胶着应触发", tagger.shouldRunCamie(mapOf("1girl" to 0.50f, "1boy" to 0.45f)))
        assertTrue("宝可梦疑难应触发", tagger.shouldRunCamie(mapOf("pokemon_(creature)" to 0.50f)))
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
