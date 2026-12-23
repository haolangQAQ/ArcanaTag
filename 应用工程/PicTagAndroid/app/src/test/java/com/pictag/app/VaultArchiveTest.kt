package com.pictag.app

import android.content.ContentResolver
import android.content.Context
import android.database.sqlite.SQLiteException
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.pictag.app.data.AlbumEntity
import com.pictag.app.data.AlbumMediaCrossRef
import com.pictag.app.data.AppDatabase
import com.pictag.app.data.CryptoManager
import com.pictag.app.data.MediaEntity
import com.pictag.app.data.MediaFilterState
import com.pictag.app.data.MediaTagEntity
import com.pictag.app.data.SmartAlbumEntity
import com.pictag.app.data.VaultArchiveManager
import com.pictag.app.data.AiFeatureCodec
import com.pictag.app.data.AiEngineRegistry
import com.pictag.app.data.MediaAiFeatureEntity
import com.pictag.app.data.SceneVectors
import com.pictag.app.data.VaultBadPasswordException
import com.pictag.app.data.suppressedTagList
import com.pictag.app.data.tagList
import com.pictag.app.data.tagsToJson
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.SecureRandom
import javax.crypto.spec.SecretKeySpec

@RunWith(RobolectricTestRunner::class)
class VaultArchiveTest {
    private lateinit var srcDb: AppDatabase
    private lateinit var dstDb: AppDatabase
    private lateinit var srcDir: File
    private lateinit var dstDir: File
    private lateinit var srcCrypto: CryptoManager
    private lateinit var dstCrypto: CryptoManager

    @Before
    fun setUp() {
        val context: Context = ApplicationProvider.getApplicationContext()
        srcDb = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dstDb = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()

        srcDir = File(context.cacheDir, "vault_test_src_${System.nanoTime()}").apply { mkdirs() }
        dstDir = File(context.cacheDir, "vault_test_dst_${System.nanoTime()}").apply { mkdirs() }

        val keyA = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val keyB = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val preferences = context.getSharedPreferences("pictag_secrets", Context.MODE_PRIVATE)
        preferences.edit().clear().commit()
        srcCrypto = CryptoManager(context, SecretKeySpec(keyA, "AES"))
        srcCrypto.encryptBytes(byteArrayOf(0))
        preferences.edit().clear().commit()
        dstCrypto = CryptoManager(context, SecretKeySpec(keyB, "AES"))
    }

    @After
    fun tearDown() {
        srcDb.close()
        dstDb.close()
        srcDir.deleteRecursively()
        dstDir.deleteRecursively()
    }

    @Test
    fun exportsAndRestoresEncryptedVaultAcrossDifferentHardwareKeysAndRejectsWrongPassword() = runBlocking {
        val srcMediaDir = File(srcDir, "media").apply { mkdirs() }
        val srcThumbDir = File(srcDir, "thumbs").apply { mkdirs() }

        val rawImageBytes = ByteArray(96 * 1024) { idx -> ((idx * 37 + 13) and 0xFF).toByte() }
        val rawThumbBytes = ByteArray(4096) { idx -> ((idx * 17 + 5) and 0xFF).toByte() }

        File(srcMediaDir, "item1.bin").writeBytes(srcCrypto.encryptBytes(rawImageBytes))
        File(srcThumbDir, "item1.thumb.bin").writeBytes(srcCrypto.encryptBytes(rawThumbBytes))

        val mediaId = srcDb.mediaDao().insert(
            MediaEntity(
                displayName = "artwork_01.png",
                mimeType = "image/png",
                mediaType = "image",
                encryptedName = "item1.bin",
                encryptedThumbName = "item1.thumb.bin",
                sizeBytes = rawImageBytes.size.toLong(),
                width = 1200,
                height = 1600,
                durationMs = null,
                takenAt = 1700000000L,
                importedAt = 1700001000L,
                isR18 = false,
                favorite = true,
                tagsJson = tagsToJson(listOf("狼兽人", "单人")),
                tagStatus = "done",
                contentHash = "sha256_artwork_01",
                tagsUpdatedAt = 1700002000L,
                perceptualHash = "aabbccddeeff0011",
                suppressedTagsJson = tagsToJson(listOf("多人")),
            ),
        )
        srcDb.mediaDao().insertMediaTags(
            listOf(
                MediaTagEntity(mediaId, "狼兽人", 0.92f, "auto"),
                MediaTagEntity(mediaId, "单人", 0.98f, "auto"),
            ),
        )
        val albumId = srcDb.albumDao().insert(AlbumEntity(name = "年度精选", createdAt = 100L))
        srcDb.albumDao().link(AlbumMediaCrossRef(albumId, mediaId))
        val smartFilter = MediaFilterState(
            selectedTags = listOf("狼兽人"),
            excludedTags = listOf("多人"),
        )
        srcDb.albumDao().insertSmart(
            SmartAlbumEntity(name = "单人狼主题", filterJson = smartFilter.toJson(), createdAt = 200L),
        )

        val archiveBytesOut = ByteArrayOutputStream()
        val exportSummary = VaultArchiveManager.exportArchive(
            output = archiveBytesOut,
            password = "CorrectHorseBattery!",
            mediaDir = srcMediaDir,
            thumbDir = srcThumbDir,
            crypto = srcCrypto,
            mediaDao = srcDb.mediaDao(),
            albumDao = srcDb.albumDao(),
            favoriteTags = setOf("狼兽人", "星空"),
            tagThresholds = mapOf("wolf_boy" to 0.42f),
            pbkdf2Iterations = 4_000, // Fast iterations in unit test
        )
        assertEquals(1, exportSummary.mediaCount)
        assertEquals(1, exportSummary.albumCount)
        assertEquals(1, exportSummary.smartAlbumCount)

        val archiveBytes = archiveBytesOut.toByteArray()
        assertTrue(archiveBytes.size > rawImageBytes.size)

        // Wipe device secrets to simulate migrating to a brand-new phone with a new hardware Keystore key
        ApplicationProvider.getApplicationContext<Context>()
            .getSharedPreferences("pictag_secrets", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()

        val dstMediaDir = File(dstDir, "media").apply { mkdirs() }
        val dstThumbDir = File(dstDir, "thumbs").apply { mkdirs() }

        // 1. Wrong password must fail cleanly with VaultBadPasswordException and insert 0 rows
        try {
            VaultArchiveManager.restoreArchive(
                input = ByteArrayInputStream(archiveBytes),
                password = "WrongPassword123",
                mediaDir = dstMediaDir,
                thumbDir = dstThumbDir,
                crypto = dstCrypto,
                database = dstDb,
            )
            fail("Expected VaultBadPasswordException for wrong password")
        } catch (_: VaultBadPasswordException) {
            // expected
        }
        assertTrue(dstDb.mediaDao().allIncludingTrashOnce().isEmpty())

        // 2. Correct password restores media, thumbs, tags, suppressedTags, albums, smartAlbums & extras
        val restoreSummary = VaultArchiveManager.restoreArchive(
            input = ByteArrayInputStream(archiveBytes),
            password = "CorrectHorseBattery!",
            mediaDir = dstMediaDir,
            thumbDir = dstThumbDir,
            crypto = dstCrypto,
            database = dstDb,
        )
        assertEquals(1, restoreSummary.importedMedia)
        assertEquals(0, restoreSummary.mergedExistingMedia)
        assertEquals(1, restoreSummary.restoredAlbums)
        assertEquals(1, restoreSummary.restoredSmartAlbums)
        assertEquals(setOf("狼兽人", "星空"), restoreSummary.restoredFavoriteTags)
        assertEquals(0.42f, restoreSummary.restoredThresholds["wolf_boy"] ?: 0f, 0.001f)

        val restoredRows = dstDb.mediaDao().allOnce()
        assertEquals(1, restoredRows.size)
        val restored = restoredRows.first()
        assertEquals("artwork_01.png", restored.displayName)
        assertTrue(restored.favorite)
        assertEquals(listOf("狼兽人", "单人"), restored.tagList())
        assertEquals(listOf("多人"), restored.suppressedTagList())

        val decryptedRestoredMedia = dstCrypto.decryptBytes(
            File(dstMediaDir, restored.encryptedName).readBytes(),
        )
        assertArrayEquals(rawImageBytes, decryptedRestoredMedia)

        val decryptedRestoredThumb = dstCrypto.decryptBytes(
            File(dstThumbDir, restored.encryptedThumbName!!).readBytes(),
        )
        assertArrayEquals(rawThumbBytes, decryptedRestoredThumb)

        assertEquals(listOf("年度精选"), dstDb.albumDao().albumNamesForMedia(restored.id))
        val smartRows = dstDb.albumDao().allSmartAlbumsOnce()
        assertEquals(1, smartRows.size)
        assertEquals(smartFilter, MediaFilterState.fromJson(smartRows.first().filterJson))
    }

    @Test
    fun restoresVideoSceneVectorsAndAll147TagsAcrossTwoEncryptedVaults() = runBlocking {
        val tags = (1..147).map { "标签$it" }
        val row = media("clip.mp4", "synthetic-clip").copy(
            mimeType = "video/mp4", mediaType = "video", durationMs = 5000L,
            tagsJson = tagsToJson(tags), sampledMsJson = "[0,4500]",
        )
        writeMedia(srcDir, srcCrypto, row)
        val id = srcDb.mediaDao().insert(row)
        val scenes = SceneVectors().apply {
            add(0L, FloatArray(768).apply { this[0] = 1f })
            add(4500L, FloatArray(768).apply { this[1] = 1f })
        }.encode()
        val vector = AiFeatureCodec.encodeFloat16Vector(FloatArray(768) { 1f })
        srcDb.mediaDao().upsertAiFeature(
            MediaAiFeatureEntity(id, siglipVec = vector, visualEngineId = AiEngineRegistry.ID_MATTO_V1,
                sceneVectors = scenes),
        )
        val output = ByteArrayOutputStream()
        export(output)
        assertEquals(1, restore(output.toByteArray()).importedMedia)
        assertEquals(1, restore(output.toByteArray()).mergedExistingMedia)
        val restored = dstDb.mediaDao().allOnce().single()
        assertEquals(tags, restored.tagList())
        val features = checkNotNull(dstDb.mediaDao().getAiFeature(restored.id))
        assertArrayEquals(scenes, features.sceneVectors)
        assertArrayEquals(vector, features.siglipVec)
    }

    @Test
    fun exportFailsWhenAnExternalOriginalIsMissing() = runBlocking {
        val original = File(srcDir, "missing.png")
        srcDb.mediaDao().insert(media("missing.png", "missing").copy(
            encryptedName = "",
            sourceUri = Uri.fromFile(original).toString(),
        ))
        val output = ByteArrayOutputStream()

        try {
            export(output, ApplicationProvider.getApplicationContext<Context>().contentResolver)
            fail("Expected an unreadable-original error")
        } catch (error: IOException) {
            assertTrue(error.message.orEmpty().contains("missing.png"))
        }

        try {
            restore(output.toByteArray())
            fail("Expected incomplete output to be rejected")
        } catch (_: IOException) {
            assertTrue(dstDb.mediaDao().allIncludingTrashOnce().isEmpty())
        }
    }

    @Test
    fun truncatedArchiveLeavesExistingRowsAndFilesIntact() = runBlocking {
        val existingId = createMatchingMedia()
        val bytes = exportTwoMedia()
        val bytesWithoutEndMarker = bytes.copyOf(bytes.size - 32)

        try {
            restore(bytesWithoutEndMarker)
            fail("Expected the missing authenticated trailer to be rejected")
        } catch (_: VaultBadPasswordException) {
            assertDestinationUnchanged(existingId)
        }
    }

    @Test
    fun failedAlbumWriteRollsBackMediaTagsAndFiles() = runBlocking {
        val existingId = createMatchingMedia()
        val bytes = exportTwoMedia()
        dstDb.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail_album_restore BEFORE INSERT ON albums " +
                "BEGIN SELECT RAISE(ABORT, 'test album restore failure'); END",
        )

        try {
            restore(bytes)
            fail("Expected a database write failure")
        } catch (_: SQLiteException) {
            assertDestinationUnchanged(existingId)
        }

        dstDb.openHelper.writableDatabase.execSQL("DROP TRIGGER fail_album_restore")
        val summary = restore(bytes)
        assertEquals(1, summary.importedMedia)
        assertEquals(1, summary.mergedExistingMedia)
        assertEquals(1, summary.restoredAlbums)
        assertEquals(listOf("本地", "归档"), dstDb.mediaDao().get(existingId)?.tagList())
        assertEquals(setOf("local.png.bin", dstDb.mediaDao().findByHash("new")?.encryptedName),
            File(dstDir, "media").list().orEmpty().toSet())
    }

    private suspend fun createMatchingMedia(): Long {
        val item = media("local.png", "same-hash").copy(tagsJson = tagsToJson(listOf("本地")))
        writeMedia(dstDir, dstCrypto, item)
        return dstDb.mediaDao().insert(item)
    }

    private suspend fun exportTwoMedia(): ByteArray {
        val matching = media("archive.png", "same-hash").copy(
            favorite = true,
            tagsJson = tagsToJson(listOf("归档")),
        )
        val newMedia = media("new.png", "new").copy(encryptedThumbName = "new.thumb.bin")
        writeMedia(srcDir, srcCrypto, matching)
        writeMedia(srcDir, srcCrypto, newMedia)
        val newMediaId = srcDb.mediaDao().insert(newMedia)
        srcDb.mediaDao().insert(matching)
        val albumId = srcDb.albumDao().insert(AlbumEntity(name = "归档相册", createdAt = 200L))
        srcDb.albumDao().link(AlbumMediaCrossRef(albumId, newMediaId))
        val output = ByteArrayOutputStream()
        export(output)
        return output.toByteArray()
    }

    private suspend fun assertDestinationUnchanged(existingId: Long) {
        val rows = dstDb.mediaDao().allIncludingTrashOnce()
        assertEquals(listOf(existingId), rows.map { it.id })
        assertEquals(listOf("本地"), rows.single().tagList())
        assertEquals("local.png", rows.single().displayName)
        assertTrue(!rows.single().favorite)
        assertEquals(listOf("local.png.bin"), File(dstDir, "media").list().orEmpty().toList())
        assertTrue(File(dstDir, "thumbs").list().orEmpty().isEmpty())
        assertTrue(dstDb.albumDao().allAlbumsOnce().isEmpty())
    }

    private fun media(name: String, hash: String) = MediaEntity(
        displayName = name,
        mimeType = "image/png",
        mediaType = "image",
        encryptedName = "$name.bin",
        encryptedThumbName = null,
        sizeBytes = 3,
        width = 1,
        height = 1,
        durationMs = null,
        takenAt = 1,
        importedAt = 1,
        isR18 = false,
        favorite = false,
        tagsJson = "[]",
        tagStatus = "done",
        contentHash = hash,
    )

    private fun writeMedia(dir: File, crypto: CryptoManager, media: MediaEntity) {
        val mediaDir = File(dir, "media").apply { mkdirs() }
        File(mediaDir, media.encryptedName).writeBytes(crypto.encryptBytes(byteArrayOf(1, 2, 3)))
        media.encryptedThumbName?.let { name ->
            val thumbDir = File(dir, "thumbs").apply { mkdirs() }
            File(thumbDir, name).writeBytes(crypto.encryptBytes(byteArrayOf(4, 5, 6)))
        }
    }

    private suspend fun export(output: ByteArrayOutputStream, resolver: ContentResolver? = null) =
        VaultArchiveManager.exportArchive(
            output = output,
            password = "archive-password",
            mediaDir = File(srcDir, "media"),
            thumbDir = File(srcDir, "thumbs"),
            crypto = srcCrypto,
            mediaDao = srcDb.mediaDao(),
            albumDao = srcDb.albumDao(),
            favoriteTags = emptySet(),
            tagThresholds = emptyMap(),
            contentResolver = resolver,
            pbkdf2Iterations = 4_000,
        )

    private suspend fun restore(bytes: ByteArray) =
        VaultArchiveManager.restoreArchive(
            input = ByteArrayInputStream(bytes),
            password = "archive-password",
            mediaDir = File(dstDir, "media"),
            thumbDir = File(dstDir, "thumbs"),
            crypto = dstCrypto,
            database = dstDb,
        )
}
