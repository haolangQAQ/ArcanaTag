package com.pictag.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.pictag.app.data.AiEngineRegistry
import com.pictag.app.data.AiEngineRole
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.FileNotFoundException

/**
 * 零 GPL / AGPL 合规护栏（Wave2）。
 *
 * 这条测试的价值在于**防回退**：任何人把 AGPL 权重放回 assets、或在注册表里重新登记，
 * 都会在这里直接失败，而不是等发版审计才发现。
 */
@RunWith(RobolectricTestRunner::class)
class ZeroGplAssetsTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun agplFaceModelIsNotPackaged() {
        // anime_head_yv11s_q8 元数据自述 AGPL-3.0（Ultralytics），已归档到 _archive/agpl-models/。
        try {
            context.assets.open("models/anime_head_yv11s_q8.onnx").close()
            fail("AGPL 人脸模型不得出现在 assets 中")
        } catch (_: FileNotFoundException) {
            // 期望路径：资产不存在
        } catch (e: Exception) {
            // 某些打包方式会抛 IOException 而非 FileNotFoundException，同样视为"不可加载"
            assertTrue("应因文件缺失而失败，实际：${e::class.simpleName}", e is java.io.IOException)
        }
    }

    @Test
    fun faceEngineDeclaresNoAssets() {
        val face = AiEngineRegistry.forRole(AiEngineRole.FACE)
        assertTrue("人脸角色应仍有登记项（面板要显示已移除原因）", face.isNotEmpty())
        face.forEach { engine ->
            assertTrue("${engine.displayName} 不得登记任何资产", engine.assets.isEmpty())
            assertTrue(
                "许可字段必须写明已移除原因，实际：${engine.license}",
                engine.license.contains("AGPL") && engine.license.contains("移除"),
            )
            assertTrue("必须说明降级行为", engine.limitations.any { it.contains("居中") })
        }
    }

    @Test
    fun noRegisteredEngineClaimsGplLicense() {
        val offenders = AiEngineRegistry.all().filter { engine ->
            // 只有"真的会打包资产"的引擎才构成合规风险；无资产的登记项只用于面板说明。
            if (engine.assets.isEmpty()) return@filter false
            val text = engine.license.uppercase()
            text.contains("GPL-3") || text.contains("AGPL")
        }
        assertTrue(
            "以下引擎仍以 GPL/AGPL 作为当前许可：${offenders.map { it.displayName }}",
            offenders.isEmpty(),
        )
    }

    @Test
    fun installedEnginesExcludeRemovedFaceModel() {
        val installed = AiEngineRegistry.installedIds(context)
        assertFalse(
            "已移除的人脸引擎不应被判定为已安装",
            installed.contains(AiEngineRegistry.ID_FACE_YV11S),
        )
        assertTrue("标准视觉引擎必须在包内", installed.contains(AiEngineRegistry.ID_MATTO_V1))
        assertTrue("Wave2 极速视觉档必须在包内", installed.contains(AiEngineRegistry.ID_MATTO_V21))
        assertTrue("Wave2 文本塔必须在包内", installed.contains(AiEngineRegistry.ID_MAGO_V1))
        assertTrue("ComicBubbleDetector 必须在包内", installed.contains(AiEngineRegistry.ID_PPOCR_V4) || com.pictag.app.data.ComicBubbleDetector.isAvailable(context))
    }

    @Test
    fun visualEngineResolutionFallsBackWhenSelectionInvalid() {
        val installed = AiEngineRegistry.installedIds(context)
        // 用户选了已下线的 id、或选了不存在的 id：必须回落到默认档而不是崩。
        val byStale = AiEngineRegistry.resolve(AiEngineRole.VISUAL, "removed_engine_id", installed)
        assertTrue("未知 id 应回落默认档", byStale?.id == AiEngineRegistry.ID_MATTO_V1)

        val byCrossRole = AiEngineRegistry.resolve(AiEngineRole.VISUAL, AiEngineRegistry.ID_MAGO_V1, installed)
        assertTrue("跨角色 id 应被拒绝并回落", byCrossRole?.id == AiEngineRegistry.ID_MATTO_V1)

        val explicit = AiEngineRegistry.resolve(AiEngineRole.VISUAL, AiEngineRegistry.ID_MATTO_V21, installed)
        assertTrue("显式选择极速档时应生效", explicit?.id == AiEngineRegistry.ID_MATTO_V21)
    }

    @Test
    fun visualInputSideFollowsEngine() {
        assertTrue(
            "标准档 448",
            AiEngineRegistry.visualInputSide(AiEngineRegistry.mattoV1) == 448,
        )
        assertTrue(
            "Wave2 极速档 384（不能沿用 448）",
            AiEngineRegistry.visualInputSide(AiEngineRegistry.mattoV21) == 384,
        )
    }
}
