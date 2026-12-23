package com.pictag.app

import android.content.Context
import android.graphics.Bitmap
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.pictag.app.data.AppDatabase
import com.pictag.app.data.AutoTagger
import com.pictag.app.data.CryptoManager
import com.pictag.app.data.MediaRepository
import com.pictag.app.data.MediaTagEntity
import com.pictag.app.data.TaggingOptions
import com.pictag.app.data.TaggingResult
import com.pictag.app.data.tagList
import com.pictag.app.data.tagsToJson
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.security.SecureRandom
import javax.crypto.spec.SecretKeySpec

/**
 * hotfix.15 review §5.4 / §10.3: from the public tagging entry to Room commit, an
 * insufficient new result must not silently keep an old R18 as a new conclusion; it
 * keeps the last display value with ratingReview + ratingStale, and resetAutoRating
 * clears only automatic ratings.
 */
@RunWith(RobolectricTestRunner::class)
class RatingStaleIntegrationTest {
    private class FakeAutoTagger(
        context: Context,
        private val result: TaggingResult,
    ) : AutoTagger(context) {
        override fun configure(options: TaggingOptions) = Unit
        override fun supportsAiBackfill(): Boolean = false
        override fun ensureLoaded(onStatus: (String) -> Unit) = Unit
        override fun ensureHighLoaded(onStatus: (String) -> Unit): Boolean = true
        override fun releaseHighSession() = Unit
        override fun tagImage(
            file: File,
            displayName: String,
            onStage: (String, Float) -> Unit,
        ): TaggingResult = result
    }

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var repo: MediaRepository
    private var result = TaggingResult(tags = listOf("自动新标签"), isR18 = false, ratingReview = true)

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val keyBytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val crypto = CryptoManager(context, masterKeyOverride = SecretKeySpec(keyBytes, "AES"))
        repo = MediaRepository(context, db, crypto, FakeAutoTagger(context, result))
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun createTempPng(name: String, fillColor: Int): File {
        val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        for (x in 0 until 64) {
            for (y in 0 until 64) {
                bmp.setPixel(x, y, if ((x + y) % 5 == 0) fillColor else (fillColor xor 0x00112233))
            }
        }
        val file = File(context.cacheDir, name)
        file.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
        return file
    }

    /** Imports a real (decryptable) item and seeds an old R18 conclusion + tags. */
    private suspend fun seed(name: String, manualR18: Boolean? = null): Long {
        val file = createTempPng(name, 0xFF336699.toInt() xor name.hashCode())
        repo.importPlainFile(file, name, "image/png", 1_000L)
        val dao = db.mediaDao()
        val id = dao.allOnce().first { it.displayName == name }.id
        dao.setTagResult(id, true, tagsToJson(listOf("旧自动标签", "手动标签")), 500L, 500L)
        dao.replaceMediaTags(
            id,
            listOf(
                MediaTagEntity(id, "旧自动标签", 0.8f, "auto"),
                MediaTagEntity(id, "手动标签", 1f, "manual"),
            ),
        )
        // Old model conclusion = R18.
        dao.updateTagEvidence(id, false, false, "[]", "[]", true)
        if (manualR18 != null) dao.setR18WithClock(id, manualR18, 1L)
        return id
    }

    @Test
    fun reviewAfterRetagKeepsOldValueAsStaleNotAsNewConclusion() = runBlocking {
        val id = seed("stale.png")
        repo.createManualTagJob(
            id = "retag-stale",
            mode = "retag",
            options = TaggingOptions(),
            targetIds = setOf(id),
        )
        repo.tagImported(listOf(id), TaggingOptions())

        val entity = db.mediaDao().get(id)!!
        assertTrue("旧展示值保留", entity.isR18)
        assertTrue("必须待复核", entity.ratingReview)
        assertTrue("必须标为陈旧（来自上次结果）", entity.ratingStale)
        assertNull("本次模型建议应为空", entity.modelR18)
        assertTrue("新标签仍可写入", "自动新标签" in entity.tagList())
        assertTrue("手动标签保留", "手动标签" in entity.tagList())
        assertEquals(
            listOf(MediaTagEntity(id, "手动标签", 1f, "manual")),
            db.mediaDao().getMediaTags(id).filter { it.source == "manual" },
        )
    }

    @Test
    fun resetAutoRatingClearsOnlyAutomaticRatings() = runBlocking {
        val autoId = seed("auto.png")
        val manualId = seed("manual.png", manualR18 = true)
        repo.resetAutoRating()

        val auto = db.mediaDao().get(autoId)!!
        assertFalse(auto.isR18)
        assertNull(auto.modelR18)
        assertFalse(auto.ratingReview)
        assertFalse(auto.ratingStale)
        assertEquals("done", auto.tagStatus)
        assertTrue("标签不受影响", "手动标签" in auto.tagList())

        val manual = db.mediaDao().get(manualId)!!
        assertTrue("手动分级保留", manual.isR18)
        assertEquals(true, manual.manualR18)
        assertFalse(manual.ratingReview)
        assertFalse(manual.ratingStale)
    }

    @Test
    fun reliableNewConclusionClearsStaleAndWritesNewValue() = runBlocking {
        val reliable = TaggingResult(tags = listOf("全年龄"), isR18 = false, ratingReview = false)
        db.close()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val keyBytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val crypto = CryptoManager(context, masterKeyOverride = SecretKeySpec(keyBytes, "AES"))
        repo = MediaRepository(context, db, crypto, FakeAutoTagger(context, reliable))
        val id = seed("reliable.png")
        repo.createManualTagJob(
            id = "retag-reliable",
            mode = "retag",
            options = TaggingOptions(),
            targetIds = setOf(id),
        )
        repo.tagImported(listOf(id), TaggingOptions())

        val entity = db.mediaDao().get(id)!!
        assertFalse("可靠新结论写入全年龄", entity.isR18)
        assertFalse(entity.ratingReview)
        assertFalse(entity.ratingStale)
        assertEquals(false, entity.modelR18)
    }
}
