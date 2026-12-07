package com.pictag.app

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.pictag.app.data.AppDatabase
import com.pictag.app.data.AutoTagger
import com.pictag.app.data.CryptoManager
import com.pictag.app.data.ImportCoordinator
import com.pictag.app.data.ImportStorageMode
import com.pictag.app.data.MediaEntity
import com.pictag.app.data.MediaRepository
import com.pictag.app.data.TaggingOptions
import com.pictag.app.data.TaggingResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.security.SecureRandom
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

/** P0 #1/#6/#14：导入防重入、去重预筛、暂停/取消、边导边打分批。 */
@RunWith(RobolectricTestRunner::class)
class P0ImportPipelineTest {
    private class FakeTagger(context: Context) : AutoTagger(context) {
        override fun configure(options: TaggingOptions) = Unit
        override fun ensureLoaded(onStatus: (String) -> Unit) = Unit
        override fun ensureHighLoaded(onStatus: (String) -> Unit): Boolean = true
        override fun releaseHighSession() = Unit
        override fun tagImage(
            file: File,
            displayName: String,
            onStage: (String, Float) -> Unit,
        ): TaggingResult = TaggingResult(tags = emptyList(), isR18 = false)
    }

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var repo: MediaRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        File(context.filesDir, "media").deleteRecursively()
        File(context.filesDir, "thumbs").deleteRecursively()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val keyBytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val key: SecretKey = SecretKeySpec(keyBytes, "AES")
        repo = MediaRepository(
            context = context,
            database = db,
            crypto = CryptoManager(context, masterKeyOverride = key),
            autoTagger = FakeTagger(context),
        )
    }

    @After
    fun tearDown() {
        db.close()
        File(context.filesDir, "media").deleteRecursively()
        File(context.filesDir, "thumbs").deleteRecursively()
    }

    private fun png(name: String, index: Int): File {
        val bmp = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        for (x in 0 until 32) for (y in 0 until 32) {
            bmp.setPixel(x, y, (0xFF000000.toInt() or (index shl 16) or (x * 7 shl 8) or (y * 5)))
        }
        val file = File(context.cacheDir, name)
        file.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
        return file
    }

    private suspend fun prefilter(): suspend (Uri, String) -> Boolean {
        val keys = repo.existingImportKeys()
        return { uri, name ->
            val key = repo.candidateImportKey(uri, name)
            !keys.contains("uri:$uri") && (key == null || !keys.contains(key))
        }
    }

    @Test
    fun coordinatorRejectsConcurrentImportAndMergesUris() {
        val coordinator = ImportCoordinator()
        assertTrue(coordinator.tryAcquire("first"))
        assertTrue(coordinator.isRunning())
        assertFalse("第二次导入必须被拒绝，不能并发踩同一批文件", coordinator.tryAcquire("second"))
        coordinator.release()
        assertFalse(coordinator.isRunning())
        assertTrue(coordinator.tryAcquire("third"))
        coordinator.release()

        val a = Uri.parse("content://x/a.png")
        val b = Uri.parse("content://x/b.png")
        val merged = ImportCoordinator.mergeUris(listOf(a), listOf(a, b))
        assertEquals(listOf(a, b), merged)
    }

    @Test
    fun prefilterSkipsAlreadyImportedBySourceUriAndNameSize() = runBlocking {
        val existing = png("already_here.png", 1)
        val uri = Uri.fromFile(existing)
        db.mediaDao().insert(
            MediaEntity(
                displayName = existing.name,
                mimeType = "image/png",
                mediaType = "image",
                encryptedName = "ignored.bin",
                encryptedThumbName = null,
                sizeBytes = existing.length(),
                width = 32,
                height = 32,
                durationMs = null,
                takenAt = 1L,
                importedAt = 1L,
                tagStatus = "done",
                sourceUri = uri.toString(),
            ),
        )
        val keys = repo.existingImportKeys()
        assertTrue("sourceUri 必须进预筛索引", keys.contains("uri:$uri"))
        assertEquals(
            "meta:${existing.name.lowercase()}|${existing.length()}",
            repo.candidateImportKey(uri, existing.name),
        )

        val fresh = png("fresh_one.png", 2)
        val result = repo.importUris(
            listOf(uri, Uri.fromFile(fresh)),
            TaggingOptions(storageMode = ImportStorageMode.COPY_ENCRYPTED),
            onProgress = {},
            shouldImport = prefilter(),
        )
        assertEquals(1, result.imported)
        assertEquals(1, result.skippedDuplicates)
        // 预置的那条 + 本次新导入的 1 张
        assertEquals(2, db.mediaDao().allOnce().size)
    }

    @Test
    fun pauseWaitsBetweenFilesAndCancelStopsSafely() = runBlocking {
        val a = png("pause_a.png", 3)
        val b = png("pause_b.png", 4)
        val paused = java.util.concurrent.atomic.AtomicBoolean(true)
        val deferred = async(Dispatchers.IO) {
            repo.importUris(
                listOf(Uri.fromFile(a), Uri.fromFile(b)),
                TaggingOptions(storageMode = ImportStorageMode.COPY_ENCRYPTED),
                onProgress = {},
                isPaused = { paused.get() },
            )
        }
        delay(200)
        assertTrue("暂停期间不应有任何文件被导入", deferred.isActive)
        assertEquals(0, db.mediaDao().allOnce().size)
        paused.set(false)
        val result = deferred.await()
        assertEquals(2, result.imported)

        val c = png("cancel_c.png", 5)
        val hold = java.util.concurrent.atomic.AtomicBoolean(true)
        val cancelJob = async(Dispatchers.IO) {
            repo.importUris(
                listOf(Uri.fromFile(c)),
                TaggingOptions(storageMode = ImportStorageMode.COPY_ENCRYPTED),
                onProgress = {},
                isPaused = { hold.get() },
            )
        }
        delay(150)
        cancelJob.cancelAndJoin()
        assertTrue(cancelJob.isCancelled)
        assertEquals(2, db.mediaDao().allOnce().size)
    }

    @Test
    fun importedIdsAreStreamedInBatchesBeforeWholeImportFinishes() = runBlocking {
        val files = (0 until 9).map { png("batch_$it.png", it + 10) }
        val batches = mutableListOf<List<Long>>()
        val seenDuringImport = mutableListOf<Int>()
        val result = repo.importUris(
            files.map(Uri::fromFile),
            TaggingOptions(storageMode = ImportStorageMode.COPY_ENCRYPTED),
            onProgress = { progress ->
                // 第 8 张写完时第一批必须已经推给打标队列。
                if (progress.current == 8) seenDuringImport += batches.sumOf { it.size }
            },
            onBatchImported = { batches += it },
        )
        assertEquals(9, result.imported)
        assertEquals(listOf(8, 1), batches.map { it.size })
        assertEquals(listOf(8), seenDuringImport.distinct())
    }
}
