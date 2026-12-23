package com.pictag.app

import android.content.Context
import android.graphics.Bitmap
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.pictag.app.data.AppDatabase
import com.pictag.app.data.AutoTagger
import com.pictag.app.data.CryptoManager
import com.pictag.app.data.MediaEntity
import com.pictag.app.data.MediaRepository
import com.pictag.app.data.MediaTagEntity
import com.pictag.app.data.TaggingOptions
import com.pictag.app.data.TaggingResult
import com.pictag.app.data.tagList
import com.pictag.app.data.tagsToJson
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.security.SecureRandom
import javax.crypto.spec.SecretKeySpec

/**
 * hotfix.15 / diagnostic report stage 3: one-time legacy tag reconciliation.
 *
 * 3→4 migration backfilled `media_tag` from `tagsJson` as source='auto'. Labels that only
 * exist in `tagsJson` are written explicitly as manual once; afterwards `media_tag.source`
 * is authoritative and runtime inconsistencies are logged and backfilled, never dropped.
 */
@RunWith(RobolectricTestRunner::class)
class LegacyTagReconciliationTest {
    private class FakeAutoTagger(context: Context) : AutoTagger(context) {
        var nextResult = TaggingResult(tags = listOf("新自动"), isR18 = false)
        override fun configure(options: TaggingOptions) = Unit
        override fun supportsAiBackfill(): Boolean = false
        override fun ensureLoaded(onStatus: (String) -> Unit) = Unit
        override fun ensureHighLoaded(onStatus: (String) -> Unit): Boolean = true
        override fun releaseHighSession() = Unit
        override fun tagImage(
            file: File,
            displayName: String,
            onStage: (String, Float) -> Unit,
        ): TaggingResult {
            check(file.exists() && file.length() > 0)
            return nextResult
        }
    }

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var repo: MediaRepository
    private lateinit var tagger: FakeAutoTagger

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("pictag_migrations", Context.MODE_PRIVATE).edit().clear().commit()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val keyBytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val crypto = CryptoManager(context, masterKeyOverride = SecretKeySpec(keyBytes, "AES"))
        tagger = FakeAutoTagger(context)
        repo = MediaRepository(context, db, crypto, tagger)
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun createTempPng(name: String, fillColor: Int): File {
        val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        for (x in 0 until 64) for (y in 0 until 64) {
            bmp.setPixel(x, y, if ((x + y) % 5 == 0) fillColor else (fillColor xor 0x00112233))
        }
        val file = File(context.cacheDir, name)
        file.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
        return file
    }

    private suspend fun setLegacyTags(id: Long, tagsJson: List<String>) {
        val current = db.mediaDao().get(id)!!
        db.mediaDao().update(current.copy(tagsJson = tagsToJson(tagsJson)))
    }

    @Test
    fun reconcileWritesJsonOnlyLabelsAsManualOnce() = runBlocking {
        val a = createTempPng("reconcile_a.png", 0xFF112233.toInt())
        val b = createTempPng("reconcile_b.png", 0xFF445566.toInt())
        try {
            repo.importPlainFile(a, "a.png", "image/png", 1_000L)
            repo.importPlainFile(b, "b.png", "image/png", 1_000L)
            val all = db.mediaDao().allOnce().sortedBy { it.displayName }
            val idA = all.first { it.displayName == "a.png" }.id
            val idB = all.first { it.displayName == "b.png" }.id

            // a: one label exists in media_tag (auto), one only in tagsJson.
            setLegacyTags(idA, listOf("仅JSON标签", "已有自动"))
            db.mediaDao().insertMediaTags(listOf(MediaTagEntity(idA, "已有自动", 0.8f, "auto")))
            // b: same label in both places (3→4 backfilled as auto) — no diff, untouched.
            setLegacyTags(idB, listOf("旧自动"))
            db.mediaDao().insertMediaTags(listOf(MediaTagEntity(idB, "旧自动", 0.8f, "auto")))

            assertEquals(1, repo.reconcileLegacyManualTagsIfNeeded())

            val tagsA = db.mediaDao().getMediaTags(idA).associateBy { it.tag }
            assertEquals("manual", tagsA.getValue("仅JSON标签").source)
            assertEquals("auto", tagsA.getValue("已有自动").source)
            assertEquals("auto", db.mediaDao().getMediaTags(idB).single().source)

            // The completion flag makes it strictly one-time.
            assertEquals(0, repo.reconcileLegacyManualTagsIfNeeded())
            assertEquals(2, db.mediaDao().getMediaTags(idA).size)
        } finally {
            a.delete()
            b.delete()
        }
    }

    @Test
    fun retagKeepsReconciledManualTagAndBackfillsRuntimeMismatch() = runBlocking {
        val a = createTempPng("reconcile_keep_a.png", 0xFF778899.toInt())
        val c = createTempPng("reconcile_keep_c.png", 0xFFAABBCC.toInt())
        try {
            repo.importPlainFile(a, "a.png", "image/png", 1_000L)
            repo.importPlainFile(c, "c.png", "image/png", 1_000L)
            val all = db.mediaDao().allOnce().sortedBy { it.displayName }
            val idA = all.first { it.displayName == "a.png" }.id
            val idC = all.first { it.displayName == "c.png" }.id

            setLegacyTags(idA, listOf("仅JSON标签", "旧自动"))
            db.mediaDao().insertMediaTags(listOf(MediaTagEntity(idA, "旧自动", 0.8f, "auto")))
            assertEquals(1, repo.reconcileLegacyManualTagsIfNeeded())

            // After reconciliation: media_tag.source is authoritative; old auto label replaced.
            repo.tagImported(listOf(idA), TaggingOptions())
            val taggedA = db.mediaDao().get(idA)!!
            assertTrue("仅JSON标签" in taggedA.tagList())
            assertTrue("新自动" in taggedA.tagList())
            assertTrue("旧自动" !in taggedA.tagList())
            val rowsA = db.mediaDao().getMediaTags(idA).associateBy { it.tag }
            assertEquals("manual", rowsA.getValue("仅JSON标签").source)
            assertEquals("auto", rowsA.getValue("新自动").source)

            // Runtime inconsistency (e.g. restored backup): label in tagsJson without a
            // media_tag row is logged and kept as manual, never silently dropped.
            setLegacyTags(idC, listOf("运行时缺失"))
            repo.tagImported(listOf(idC), TaggingOptions())
            val taggedC = db.mediaDao().get(idC)!!
            assertTrue("运行时缺失" in taggedC.tagList())
            assertTrue("新自动" in taggedC.tagList())
            val rowsC = db.mediaDao().getMediaTags(idC).associateBy { it.tag }
            assertEquals("manual", rowsC.getValue("运行时缺失").source)
            assertEquals("auto", rowsC.getValue("新自动").source)
        } finally {
            a.delete()
            c.delete()
        }
    }
}
