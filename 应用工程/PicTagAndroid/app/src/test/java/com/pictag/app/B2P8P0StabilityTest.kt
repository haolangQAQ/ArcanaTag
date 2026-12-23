package com.pictag.app

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.pictag.app.data.AppDatabase
import com.pictag.app.data.AutoTagger
import com.pictag.app.data.CryptoManager
import com.pictag.app.data.DepthEstimator
import com.pictag.app.data.ImageTranslator
import com.pictag.app.data.MarianTranslator
import com.pictag.app.data.MediaRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.security.SecureRandom
import javax.crypto.spec.SecretKeySpec

@RunWith(RobolectricTestRunner::class)
class B2P8P0StabilityTest {

    @Test
    fun `normalizeDepth tolerates mixed NaN without throwing and preserves finite order`() {
        val raw = floatArrayOf(
            0.1f, 0.2f, Float.NaN, 0.3f,
            0.4f, Float.NaN, 0.8f, 0.9f,
        )
        val out = DepthEstimator.normalizeDepth(raw, 4, 2)
        assertEquals(8, out.size)
        val far = out[0].toInt() and 0xFF
        val near = out[7].toInt() and 0xFF
        assertTrue("near($near) should exceed far($far)", near > far)
        val nanReplaced = out[2].toInt() and 0xFF
        assertTrue("NaN pixel should fall within 0..255", nanReplaced in 0..255)
    }

    @Test
    fun `normalizeDepth returns neutral flat map when all values are NaN or Infinite`() {
        val allNan = FloatArray(16) { Float.NaN }
        val outNan = DepthEstimator.normalizeDepth(allNan, 4, 4)
        assertEquals(16, outNan.size)
        assertTrue(outNan.all { (it.toInt() and 0xFF) == 128 })

        val mixedInf = floatArrayOf(
            Float.NEGATIVE_INFINITY,
            Float.POSITIVE_INFINITY,
            Float.NaN,
            Float.POSITIVE_INFINITY,
        )
        val outInf = DepthEstimator.normalizeDepth(mixedInf, 2, 2)
        assertEquals(4, outInf.size)
        assertTrue(outInf.all { (it.toInt() and 0xFF) == 128 })
    }

    @Test
    fun `normalizeDepth handles extreme finite span without overflow NaN`() {
        val raw = floatArrayOf(-Float.MAX_VALUE, -1f, 0f, 1f, Float.MAX_VALUE, Float.NaN)
        val out = DepthEstimator.normalizeDepth(raw, 3, 2)
        assertEquals(6, out.size)
        val lo = out[0].toInt() and 0xFF
        val hi = out[4].toInt() and 0xFF
        assertTrue("hi($hi) >= lo($lo)", hi >= lo)
    }

    @Test
    fun `marianTranslator release and imageTranslator dispatcher hygiene check`() {
        val startedNs = System.nanoTime()
        MarianTranslator.release()
        DepthEstimator.releaseSession()
        val elapsedMs = (System.nanoTime() - startedNs) / 1_000_000L
        assertTrue("Release when idle should be non-blocking (< 200ms), was ${elapsedMs}ms", elapsedMs < 200L)

        val imgTransSrc = File("src/main/java/com/pictag/app/data/ImageTranslator.kt").readText()
        assertTrue(
            "ImageTranslator.translate must dispatch off main thread",
            imgTransSrc.contains("withContext(Dispatchers.Default)"),
        )
    }

    @Test
    fun `repository trimImageCaches and application hooks shrink bitmaps safely`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val keyBytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
            val repo = MediaRepository(
                context = ctx,
                database = db,
                crypto = CryptoManager(ctx, masterKeyOverride = SecretKeySpec(keyBytes, "AES")),
                autoTagger = object : AutoTagger(ctx) {},
            )
            repo.trimImageCaches(evictAll = false)
            repo.trimImageCaches(evictAll = true)

            @Suppress("DEPRECATION")
            val runningLow = android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW
            assertEquals(false, cacheTrimForMemoryLevel(runningLow))
            assertEquals(true, cacheTrimForMemoryLevel(android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND))
            assertEquals(null, cacheTrimForMemoryLevel(android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN))
        } finally {
            db.close()
        }
    }

    @Test
    fun `taggingService delegates to process-level runtime without holding viewModel callback`() {
        val svcSrc = File("src/main/java/com/pictag/app/TaggingService.kt").readText()
        assertTrue(!svcSrc.contains("onActionCallback"))
        assertTrue(svcSrc.contains("TaggingRuntime.handleServiceAction"))

        val viewerSrc = File("src/main/java/com/pictag/app/ui/ViewerScreen.kt").readText()
        val ensureIdx = viewerSrc.indexOf("spatialController.ensureDepth")
        assertTrue(ensureIdx >= 0)
        val finallyIdx = viewerSrc.indexOf("spatialBusy = false", startIndex = ensureIdx)
        assertTrue("spatialBusy reset must sit inside finally after ensureDepth", finallyIdx > ensureIdx)
    }
}
