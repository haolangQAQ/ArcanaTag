package com.pictag.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.pictag.app.data.AiEngineRegistry
import com.pictag.app.data.AiEngineRole
import com.pictag.app.data.FortunaSideOutputs
import com.pictag.app.data.FortunaTierGate
import com.pictag.app.data.TaggingResult
import com.pictag.app.data.ThermalThrottle
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 命运之轮（Fortuna）侧挂分支的接线护栏。
 *
 * 钉三件事：
 * 1. 注册表登记了 448 档主干 + 侧挂适配器，且侧挂排在主干之后（`wdAssetPath` 取 firstOrNull）；
 * 2. 档位门控只在 v1（448）放行，v2.1（384）必须跳过——那边根本没有 s2/s3/s4/pooled；
 * 3. 侧挂适配器的 IO 契约与 `model_io_contract.json` 一致，改形状/改名字会在这里失败。
 */
@RunWith(RobolectricTestRunner::class)
class FortunaSideAdapterTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private val contract: JSONObject by lazy {
        val text = context.assets.open("models/model_io_contract.json")
            .bufferedReader(Charsets.UTF_8).use { it.readText() }
        JSONObject(text).getJSONObject("models")
    }

    // ── 注册表 ─────────────────────────────────────────────────────────────

    @Test
    fun fortunaEngineIsRegisteredAsSelectableVisualTier() {
        val engine = AiEngineRegistry.byId(AiEngineRegistry.ID_FORTUNA_V1)
        assertNotNull("命运之轮必须登记在册", engine)
        requireNotNull(engine)

        assertEquals(AiEngineRole.VISUAL, engine.role)
        assertEquals("命运之轮", engine.tarotName)
        assertTrue("命运之轮应允许用户切换", engine.selectable)
        assertFalse("默认档仍是标准视觉，命运之轮不抢默认", engine.isDefault)
        assertEquals("命运之轮走 448 档", 448, AiEngineRegistry.visualInputSide(engine))
        assertTrue(AiEngineRegistry.exposesFortunaTaps(engine))
    }

    @Test
    fun backboneAssetStaysFirstSoEnginePathResolutionKeepsWorking() {
        val engine = AiEngineRegistry.byId(AiEngineRegistry.ID_FORTUNA_V1)!!
        // AutoTagger.wdAssetPath 用 assets.firstOrNull() 当主干路径，顺序不能反。
        assertEquals("models/student_v3_2_2_fortuna_q8.onnx", engine.assets.first().assetPath)
        assertEquals(AiEngineRegistry.FORTUNA_SIDE_ADAPTER_FILE, engine.assets[1].assetPath.substringAfterLast('/'))
        assertEquals(
            "侧挂适配器资产必须可从注册表按文件名取回",
            engine.assets[1],
            AiEngineRegistry.fortunaSideAdapterAsset(),
        )
    }

    @Test
    fun sideAdapterIsPackagedAndEngineCountsAsInstalled() {
        val side = AiEngineRegistry.fortunaSideAdapterAsset()
        assertNotNull("侧挂适配器必须登记 sha256", side?.sha256?.takeIf { it.isNotBlank() })
        assertTrue("侧挂适配器体积应在 13 MB 量级", side!!.bytes in 13_000_000L..15_000_000L)
        // open 一次确认真的打进包了（缺失会抛 FileNotFoundException）。
        context.assets.open("models/${AiEngineRegistry.FORTUNA_SIDE_ADAPTER_FILE}").close()
        assertTrue(
            "命运之轮资产齐备时应判定为已安装",
            AiEngineRegistry.installedIds(context).contains(AiEngineRegistry.ID_FORTUNA_V1),
        )
    }

    // ── 档位门控 ───────────────────────────────────────────────────────────

    @Test
    fun onlyV1TierExposesSideAdapterTaps() {
        assertTrue(FortunaTierGate.supportsSideAdapter(AiEngineRegistry.ID_FORTUNA_V1))
        assertFalse(
            "标准档主干没有 s2/s3/s4/pooled",
            FortunaTierGate.supportsSideAdapter(AiEngineRegistry.ID_MATTO_V1),
        )
        assertFalse(
            "v2.1 极速档只有 6 个输出头",
            FortunaTierGate.supportsSideAdapter(AiEngineRegistry.ID_MATTO_V21),
        )
        assertFalse("未设置引擎时不得误跑侧挂", FortunaTierGate.supportsSideAdapter(null))
    }

    @Test
    fun sideAdapterRunsOnV1WhenMemoryAndThermalAllow() {
        assertTrue(
            FortunaTierGate.shouldRunSideAdapter(
                AiEngineRegistry.ID_FORTUNA_V1,
                memoryTierGb = 8,
                thermalStatus = ThermalThrottle.STATUS_NONE,
            ),
        )
        assertTrue(
            "内存档位未知（0）时按可用处理",
            FortunaTierGate.shouldRunSideAdapter(
                AiEngineRegistry.ID_FORTUNA_V1,
                memoryTierGb = FortunaTierGate.UNKNOWN_MEMORY_TIER_GB,
                thermalStatus = ThermalThrottle.STATUS_LIGHT,
            ),
        )
    }

    @Test
    fun v21TierIsGatedOutWithExplicitReason() {
        assertFalse(
            FortunaTierGate.shouldRunSideAdapter(
                AiEngineRegistry.ID_MATTO_V21,
                memoryTierGb = 16,
                thermalStatus = ThermalThrottle.STATUS_NONE,
            ),
        )
        val reason = FortunaTierGate.skipReason(
            AiEngineRegistry.ID_MATTO_V21,
            memoryTierGb = 16,
            thermalStatus = ThermalThrottle.STATUS_NONE,
        )
        assertNotNull(reason)
        assertTrue("跳过原因必须点名 384 档", reason!!.contains("384"))
    }

    @Test
    fun lowMemoryAndSevereThermalSkipSideAdapter() {
        assertFalse(
            "低于 8G 不跑侧挂",
            FortunaTierGate.shouldRunSideAdapter(
                AiEngineRegistry.ID_FORTUNA_V1,
                memoryTierGb = FortunaTierGate.MIN_MEMORY_TIER_GB - 1,
                thermalStatus = ThermalThrottle.STATUS_NONE,
            ),
        )
        assertFalse(
            "温控 SEVERE 起停掉非必要分支",
            FortunaTierGate.shouldRunSideAdapter(
                AiEngineRegistry.ID_FORTUNA_V1,
                memoryTierGb = 16,
                thermalStatus = ThermalThrottle.STATUS_SEVERE,
            ),
        )
        assertTrue(
            "温控 MODERATE 仍允许（只是插喘息间隔）",
            FortunaTierGate.shouldRunSideAdapter(
                AiEngineRegistry.ID_FORTUNA_V1,
                memoryTierGb = 16,
                thermalStatus = ThermalThrottle.STATUS_MODERATE,
            ),
        )
        assertNull(
            "放行时没有跳过原因",
            FortunaTierGate.skipReason(
                AiEngineRegistry.ID_FORTUNA_V1,
                memoryTierGb = 16,
                thermalStatus = ThermalThrottle.STATUS_NONE,
            ),
        )
    }

    // ── IO 契约 ────────────────────────────────────────────────────────────

    @Test
    fun sideAdapterContractMatchesFourTapsAndFourOutputs() {
        val side = contract.getJSONObject(AiEngineRegistry.FORTUNA_SIDE_ADAPTER_FILE)
        val inputs = side.getJSONObject("inputs")
        listOf("s2", "s3", "s4", "pooled").forEach {
            assertTrue("侧挂适配器必须声明输入 $it", inputs.has(it))
        }
        assertTapShape(inputs.getJSONObject("s2"), 256, 56, 56)
        assertTapShape(inputs.getJSONObject("s3"), 512, 28, 28)
        assertTapShape(inputs.getJSONObject("s4"), 1024, 14, 14)
        assertEquals(1024, inputs.getJSONObject("pooled").getJSONArray("shape").getInt(1))

        val outputs = side.getJSONObject("outputs")
        assertTapShape(outputs.getJSONObject("sp_14"), 64, 14, 14)
        listOf("emb_char", "emb_style", "emb_comp").forEach { name ->
            assertEquals(
                "$name 必须是 128-d",
                128,
                outputs.getJSONObject(name).getJSONArray("shape").getInt(1),
            )
        }
    }

    @Test
    fun backboneContractExposesTapsUnderGraphNames() {
        val backbone = contract.getJSONObject("student_v3_2_2_fortuna_q8.onnx")
        val outputs = backbone.getJSONObject("outputs")
        // 主干输出名是图节点名，Kotlin 侧必须按 graph_name 映射到侧挂适配器的 s2/s3/s4/pooled。
        assertEquals(
            "/stages/stages.2/downsample/downsample.0/Transpose_1_output_0",
            outputs.getJSONObject("s2").getString("graph_name"),
        )
        assertEquals(
            "/stages/stages.3/downsample/downsample.0/Transpose_1_output_0",
            outputs.getJSONObject("s3").getString("graph_name"),
        )
        assertEquals(
            "/stages/stages.3/blocks/blocks.2/Add_output_0",
            outputs.getJSONObject("s4").getString("graph_name"),
        )
        assertEquals(
            "/head/flatten/Flatten_output_0",
            outputs.getJSONObject("pooled").getString("graph_name"),
        )
        assertEquals("主干输入仍是 448", 448, backbone.getJSONObject("inputs").getJSONObject("input")
            .getJSONArray("shape").getInt(2))
    }

    // ── 结果对象 ───────────────────────────────────────────────────────────

    @Test
    fun sideOutputsContractCheckCatchesShapeDrift() {
        val good = FortunaSideOutputs(
            sp14 = FloatArray(64 * 14 * 14),
            embChar = FloatArray(128),
            embStyle = FloatArray(128),
            embComp = FloatArray(128),
        )
        assertTrue(good.matchesContract)
        assertFalse(good.isEmpty)

        val bad = FortunaSideOutputs(
            sp14 = FloatArray(64 * 7 * 7), // 误用 sp_64 的 7×7
            embChar = FloatArray(128),
            embStyle = FloatArray(128),
            embComp = FloatArray(128),
        )
        assertFalse("7×7 的 sp_64 不能冒充 14×14 的 sp_14", bad.matchesContract)
        assertTrue(FortunaSideOutputs(FloatArray(0), FloatArray(0), FloatArray(0), FloatArray(0)).isEmpty)
    }

    @Test
    fun taggingResultComparesFortunaPayloadByContent() {
        fun result(charFirst: Float) = TaggingResult(
            tags = listOf("1girl"),
            isR18 = false,
            fortuna = FortunaSideOutputs(
                sp14 = FloatArray(4) { charFirst },
                embChar = floatArrayOf(charFirst, 0f),
                embStyle = floatArrayOf(0.5f, 0.5f),
                embComp = floatArrayOf(0.25f, 0.75f),
            ),
        )

        assertEquals(result(0.5f), result(0.5f))
        assertEquals(result(0.5f).hashCode(), result(0.5f).hashCode())
        assertFalse("内容不同必须不相等", result(0.5f) == result(0.25f))
        assertFalse("无侧挂结果与有侧挂结果不等", result(0.5f) == TaggingResult(tags = listOf("1girl"), isR18 = false))
    }

    private fun assertTapShape(tap: JSONObject, channels: Int, side1: Int, side2: Int) {
        val shape = tap.getJSONArray("shape")
        assertEquals("batch 维必须是符号维", "batch", shape.getString(0))
        assertEquals(channels, shape.getInt(1))
        assertEquals(side1, shape.getInt(2))
        assertEquals(side2, shape.getInt(3))
    }
}
