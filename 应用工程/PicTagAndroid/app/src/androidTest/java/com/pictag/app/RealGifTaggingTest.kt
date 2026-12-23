package com.pictag.app

import android.content.Context
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.pictag.app.data.AiEngineRegistry
import com.pictag.app.data.AutoTagger
import com.pictag.app.data.TaggingAcceleration
import com.pictag.app.data.TaggingMode
import com.pictag.app.data.TaggingOptions
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * hotfix.17: 真实模型 + 动图（GIF）路径冒烟，验证 hotfix.16 新增的 FrameCoverage
 * 在真实 Android 解码/推理链路上被正确写入（仅测试用 x86_64 模拟器 debug 构建）。
 * 测试素材 smoke_anim.gif 由同一张 Apache-2.0 SFW 漫画图生成的 4 帧动图。
 */
@RunWith(AndroidJUnit4::class)
class RealGifTaggingTest {
    private val TAG = "TAG_GIF_SMOKE"

    @Test
    fun tagsAnimatedGifWithRealModelsAndCoverage() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val testCtx = InstrumentationRegistry.getInstrumentation().context
        val file = File(ctx.cacheDir, "smoke_anim.gif")
        testCtx.assets.open("smoke_anim.gif").use { input ->
            file.outputStream().use { out -> input.copyTo(out) }
        }
        assertTrue("测试 GIF 复制失败", file.length() > 1000)

        val tagger = AutoTagger(ctx)
        tagger.configure(
            TaggingOptions(
                mode = TaggingMode.FAST,
                acceleration = TaggingAcceleration.CPU,
                visualEngineId = AiEngineRegistry.ID_MATTO_V1,
            ),
        )
        val t0 = System.currentTimeMillis()
        tagger.ensureLoaded { stage -> Log.i(TAG, "load stage=$stage") }
        Log.i(TAG, "loadMs=${System.currentTimeMillis() - t0}")

        val t1 = System.currentTimeMillis()
        val result = tagger.tagImage(file, "smoke_anim.gif") { stage, fraction ->
            Log.i(TAG, "stage=$stage fraction=$fraction")
        }
        val c = result.coverage
        Log.i(
            TAG,
            "inferMs=${System.currentTimeMillis() - t1} tags=${result.tags} " +
                "isR18=${result.isR18} review=${result.ratingReview} sampledMs=${result.sampledMs} " +
                "coverage=${c?.toJson()}",
        )
        assertNotNull(result)
        assertTrue("GIF 应至少产出一个标签，实际=${result.tags}", result.tags.isNotEmpty())
        assertNotNull("动图必须返回 FrameCoverage，不能退化为布尔值", c)
        c!!
        assertTrue("极短动图至少规划 3 帧，实际=${c.basePlanned}", c.basePlanned >= 3)
        assertTrue("至少一帧完成评分，实际=${c.baseScored}", c.baseScored >= 1)
        assertTrue("不应有未解码的计划帧，coverage=${c.toJson()}", c.baseMissing == 0)
        assertTrue("不应有已规划但未评分的补充帧，coverage=${c.toJson()}", c.extraMissing == 0)
        assertTrue("采样时间点应非空", result.sampledMs.isNotEmpty())
        tagger.releaseAllSessions()
    }
}
