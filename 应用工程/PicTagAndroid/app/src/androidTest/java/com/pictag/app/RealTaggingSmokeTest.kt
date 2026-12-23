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
 * hotfix.16 真实模型打标冒烟测试（仅用于本地 x86_64 模拟器 debug 构建）。
 * 使用随包模型对一张 Apache-2.0 的 SFW 漫画测试图执行完整 tagImage 链路，
 * 结果只写入 logcat 的 TAG_SMOKE 标签，不访问用户相册。
 */
@RunWith(AndroidJUnit4::class)
class RealTaggingSmokeTest {
    private val TAG = "TAG_SMOKE"

    @Test
    fun tagsRealMangaImageWithBundledModels() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val testCtx = InstrumentationRegistry.getInstrumentation().context
        val file = File(ctx.cacheDir, "smoke_manga.png")
        testCtx.assets.open("smoke_manga.png").use { input ->
            file.outputStream().use { out -> input.copyTo(out) }
        }
        assertTrue("测试图复制失败", file.length() > 1000)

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
        val result = tagger.tagImage(file, "smoke_manga.png") { stage, fraction ->
            Log.i(TAG, "stage=$stage fraction=$fraction")
        }
        Log.i(
            TAG,
            "inferMs=${System.currentTimeMillis() - t1} tags=${result.tags} " +
                "isR18=${result.isR18} review=${result.ratingReview} " +
                "conf=${result.tagConfidences} wdRaw=${result.wdRawProbs?.size}",
        )
        assertNotNull(result)
        assertTrue("真实模型应至少产出一个标签，实际=${result.tags}", result.tags.isNotEmpty())
        assertTrue("标签置信度不应为空", result.tagConfidences.isNotEmpty())
        tagger.releaseAllSessions()
    }
}
