package com.pictag.app

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.pictag.app.data.AppDatabase
import com.pictag.app.data.AutoTagger
import com.pictag.app.data.CryptoManager
import com.pictag.app.data.MediaAiFeatureEntity
import com.pictag.app.data.MediaConceptRow
import com.pictag.app.data.MediaEntity
import com.pictag.app.data.MediaRepository
import com.pictag.app.data.MediaTagEntity
import com.pictag.app.data.TaggingOptions
import com.pictag.app.data.TaggingResult
import com.pictag.app.data.suppressedTagList
import com.pictag.app.data.tagList
import com.pictag.app.data.tagsToJson
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
 * hotfix.15 / diagnostic report stage 2: explicit "clear then retag" mode.
 *
 * Mode B clears automatic tags / grading / concept rows in the job-creation transaction;
 * manual tags, suppressed tags, manual rating, embeddings and video checkpoints survive
 * unless the user explicitly opts into deleting manual data.
 */
@RunWith(RobolectricTestRunner::class)
class RetagClearModeTest {
    private class FakeAutoTagger(context: Context) : AutoTagger(context) {
        override fun configure(options: TaggingOptions) = Unit
        override fun supportsAiBackfill(): Boolean = false
        override fun ensureLoaded(onStatus: (String) -> Unit) = Unit
        override fun ensureHighLoaded(onStatus: (String) -> Unit): Boolean = true
        override fun releaseHighSession() = Unit
        override fun tagImage(
            file: File,
            displayName: String,
            onStage: (String, Float) -> Unit,
        ): TaggingResult = TaggingResult(tags = listOf("自动结果"), isR18 = false)
    }

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var repo: MediaRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val keyBytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val crypto = CryptoManager(context, masterKeyOverride = SecretKeySpec(keyBytes, "AES"))
        repo = MediaRepository(context, db, crypto, FakeAutoTagger(context))
    }

    @After
    fun tearDown() {
        db.close()
    }

    private suspend fun seed(name: String): Long {
        val id = db.mediaDao().insert(
            MediaEntity(
                displayName = name,
                mimeType = "image/png",
                mediaType = "image",
                encryptedName = "$name.bin",
                encryptedThumbName = null,
                sizeBytes = 1024,
                width = 100,
                height = 100,
                durationMs = null,
                takenAt = 1_000L,
                importedAt = 1_000L,
                isR18 = true,
                tagStatus = "done",
                tagsJson = tagsToJson(listOf("自动标签", "手动标签")),
                tagsUpdatedAt = 500L,
                taggedAt = 500L,
                needsReview = true,
                lowConfidenceTagsJson = "[{\"tag\":\"低置信\",\"score\":0.3}]",
                suppressedTagsJson = tagsToJson(listOf("屏蔽词")),
                manualR18 = false,
                modelR18 = true,
                ratingEditedAt = 123L,
                ratingReview = true,
                sampledMsJson = "[0,1000]",
                timedTagsJson = "[{\"id\":\"solo\",\"ms\":0,\"score\":0.9}]",
            ),
        )
        db.mediaDao().insertMediaTags(
            listOf(
                MediaTagEntity(id, "自动标签", 0.8f, "auto"),
                MediaTagEntity(id, "手动标签", 1f, "manual"),
            ),
        )
        db.mediaConceptDao().write(
            listOf(
                MediaConceptRow(id, "solo", "单人", 0.8f, "auto"),
                MediaConceptRow(id, "animal_ears", "兽耳", 1f, "manual"),
            ),
        )
        db.mediaDao().upsertAiFeature(
            MediaAiFeatureEntity(
                mediaId = id,
                siglipVec = ByteArray(1536) { 1 },
                dinov2Vec = ByteArray(2048) { 1 },
                wdJtpSparse = ByteArray(64) { 1 },
                blockHash = ByteArray(8) { 1 },
                stageMask = 1 or 2 or 4 or 8 or 16 or 32 or 64,
                updatedAt = 1L,
                visualEngineId = "m",
            ),
        )
        return id
    }

    @Test
    fun clearModeRemovesAutoDataAndKeepsManualDataAndEmbeddings() = runBlocking {
        val id = seed("clear_auto.png")

        repo.createManualTagJob(
            id = "retag-clear-auto",
            mode = "retag",
            options = TaggingOptions(clearBeforeRetag = true),
            targetIds = null,
        )

        val entity = db.mediaDao().get(id)!!
        assertEquals("pending", entity.tagStatus)
        assertTrue(entity.tagList().isEmpty())
        assertEquals(0L, entity.tagsUpdatedAt)
        assertEquals(0L, entity.taggedAt)
        assertFalse(entity.isR18)
        assertFalse(entity.needsReview)
        assertEquals("[]", entity.lowConfidenceTagsJson)
        assertNull(entity.modelR18)
        assertFalse(entity.ratingReview)
        assertEquals(0L, entity.ratingEditedAt)
        // Manual data preserved by default.
        assertEquals(false, entity.manualR18)
        assertEquals(listOf("屏蔽词"), entity.suppressedTagList())
        assertEquals("[0,1000]", entity.sampledMsJson)
        assertTrue(entity.timedTagsJson.contains("solo"))

        assertEquals(
            listOf(MediaTagEntity(id, "手动标签", 1f, "manual")),
            db.mediaDao().getMediaTags(id),
        )
        assertEquals(
            listOf(MediaConceptRow(id, "animal_ears", "兽耳", 1f, "manual")),
            db.mediaConceptDao().read(id),
        )

        val feature = db.mediaDao().getAiFeature(id)!!
        assertNotNull("语义向量保留", feature.siglipVec)
        assertNotNull("视觉向量保留", feature.dinov2Vec)
        assertNotNull("块签名保留", feature.blockHash)
        assertNull("稀疏标签头在清空模式下失效", feature.wdJtpSparse)
        assertEquals("只清 JTP=4 / JTP_ATTEMPTED=16 阶段位", 1 or 2 or 8 or 32 or 64, feature.stageMask)
    }

    @Test
    fun clearModeWithManualFlagDeletesManualTagsSuppressionAndManualRating() = runBlocking {
        val id = seed("clear_manual.png")

        repo.createManualTagJob(
            id = "retag-clear-manual",
            mode = "retag",
            options = TaggingOptions(clearBeforeRetag = true, clearManualTags = true),
            targetIds = null,
        )

        val entity = db.mediaDao().get(id)!!
        assertNull(entity.manualR18)
        assertTrue(entity.suppressedTagList().isEmpty())
        assertTrue(db.mediaDao().getMediaTags(id).isEmpty())
        assertTrue(db.mediaConceptDao().read(id).isEmpty())
        assertEquals(0L, entity.taggedAt)
    }

    @Test
    fun clearModeForSelectedIdsLeavesOtherItemsUntouched() = runBlocking {
        val selected = seed("selected.png")
        val other = seed("other.png")

        repo.createManualTagJob(
            id = "retag-clear-selected",
            mode = "retag",
            options = TaggingOptions(clearBeforeRetag = true),
            targetIds = setOf(selected),
        )

        assertTrue(db.mediaDao().getMediaTags(selected).none { it.tag == "自动标签" })
        val untouched = db.mediaDao().get(other)!!
        assertEquals("done", untouched.tagStatus)
        assertEquals(listOf("自动标签", "手动标签"), untouched.tagList())
        assertEquals(2, db.mediaDao().getMediaTags(other).size)
        assertEquals(2, db.mediaConceptDao().read(other).size)
        assertNotNull(db.mediaDao().getAiFeature(other)!!.wdJtpSparse)
    }

    @Test
    fun clearedItemThatFailsDuringRetagKeepsNoOldTagsAndIsMarkedError() = runBlocking {
        val id = seed("clear_fail.png")

        repo.createManualTagJob(
            id = "retag-clear-fail",
            mode = "retag",
            options = TaggingOptions(clearBeforeRetag = true),
            targetIds = null,
        )
        // No encrypted payload exists for this seeded row, so recognition fails.
        val summary = repo.tagImported(listOf(id), TaggingOptions(clearBeforeRetag = true))
        assertEquals(1, summary.failed)
        assertEquals(0, summary.tagged)

        val entity = db.mediaDao().get(id)!!
        assertTrue(entity.tagList().isEmpty())
        val remaining = db.mediaDao().getMediaTags(id)
        assertTrue("失败项不得残留自动标签", remaining.none { it.source == "auto" })
        assertEquals("人工标签默认保留", listOf(MediaTagEntity(id, "手动标签", 1f, "manual")), remaining)
        assertTrue("失败项必须标记为错误状态", entity.tagStatus == "error" || entity.tagStatus == "retag_error")
    }

    @Test
    fun clearModeDoesNotChangeDefaultRetagBehaviour() = runBlocking {
        val id = seed("default_retag.png")
        repo.createManualTagJob(
            id = "retag-default",
            mode = "retag",
            options = TaggingOptions(),
            targetIds = null,
        )
        val entity = db.mediaDao().get(id)!!
        assertEquals("done", entity.tagStatus)
        assertEquals(listOf("自动标签", "手动标签"), entity.tagList())
        assertEquals(2, db.mediaDao().getMediaTags(id).size)
    }
}
