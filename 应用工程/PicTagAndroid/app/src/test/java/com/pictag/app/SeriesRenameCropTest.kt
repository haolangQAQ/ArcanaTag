package com.pictag.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.pictag.app.data.AiFeatureCodec
import com.pictag.app.data.AlbumEntity
import com.pictag.app.data.AlbumMediaCrossRef
import com.pictag.app.data.AlbumWithItems
import com.pictag.app.data.AppDatabase
import com.pictag.app.data.AutoTagger
import com.pictag.app.data.CropNormalizedRect
import com.pictag.app.data.CropSaveMode
import com.pictag.app.data.CryptoManager
import com.pictag.app.data.MediaAiFeatureEntity
import com.pictag.app.data.MediaEntity
import com.pictag.app.data.MediaRepository
import com.pictag.app.data.NaturalSort
import com.pictag.app.data.SeriesClusterDetector
import com.pictag.app.data.SeriesClusterKind
import com.pictag.app.data.tagList
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.SecureRandom
import javax.crypto.spec.SecretKeySpec

@RunWith(RobolectricTestRunner::class)
class SeriesRenameCropTest {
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
        val crypto = CryptoManager(context, masterKeyOverride = SecretKeySpec(keyBytes, "AES"))
        repo = MediaRepository(
            context = context,
            database = db,
            crypto = crypto,
            autoTagger = AutoTagger(context),
        )
    }

    @After
    fun tearDown() {
        db.close()
        File(context.filesDir, "media").deleteRecursively()
        File(context.filesDir, "thumbs").deleteRecursively()
    }

    @Test
    fun naturalSortOrdersNumericAndFullwidthPages() {
        val raw = listOf(
            "作品_p10.jpg",
            "作品_p2.jpg",
            "作品_p１.jpg",
            "作品_p20.png",
            "作品_p3.jpg",
        )
        val sorted = raw.sortedWith(NaturalSort.FilenameComparator)
        assertEquals(
            listOf("作品_p１.jpg", "作品_p2.jpg", "作品_p3.jpg", "作品_p10.jpg", "作品_p20.png"),
            sorted,
        )
    }

    @Test
    fun seriesClusterDetectorFindsFilenameVisualAltAndSequentialSets() {
        val baseTime = 1_700_000_000_000L
        val comic1 = MediaEntity(
            id = 1,
            displayName = "12345678_p1.jpg",
            mimeType = "image/jpeg",
            mediaType = "image",
            encryptedName = "1.bin",
            encryptedThumbName = null,
            sizeBytes = 1000,
            width = 1000,
            height = 1400,
            durationMs = null,
            takenAt = baseTime,
            importedAt = baseTime,
            contentHash = "h1",
        )
        val comic2 = comic1.copy(id = 2, displayName = "12345678_p0.jpg", contentHash = "h2")
        val alt1 = MediaEntity(
            id = 3,
            displayName = "IMG_8812.png",
            mimeType = "image/png",
            mediaType = "image",
            encryptedName = "3.bin",
            encryptedThumbName = null,
            sizeBytes = 2000,
            width = 1200,
            height = 1600,
            durationMs = null,
            takenAt = baseTime + 5_000_000L,
            importedAt = baseTime + 5_000_000L,
            contentHash = "h3",
            perceptualHash = "000000000000000f",
        )
        val alt2 = alt1.copy(
            id = 4,
            displayName = "random_export.png",
            contentHash = "h4",
            perceptualHash = "00000000000000ff", // Hamming distance = 4
            takenAt = baseTime + 9_000_000L,
        )
        val seqList = (1..4).map { idx ->
            MediaEntity(
                id = 10L + idx,
                displayName = "mmexport_${idx}.jpg",
                mimeType = "image/jpeg",
                mediaType = "image",
                encryptedName = "s$idx.bin",
                encryptedThumbName = null,
                sizeBytes = 1500,
                width = 1140,
                height = 1600,
                durationMs = null,
                takenAt = baseTime + 50_000_000L + idx * 10_000L,
                importedAt = baseTime + 50_000_000L,
                contentHash = "hs$idx",
                tagsJson = """["漫画","白毛","猫耳","连衣裙"]""",
            )
        }
        val aiFeatures = (1..4).associate { idx ->
            val siglip = FloatArray(512) { d ->
                when {
                    d < 256 -> 1f
                    d in (256 + (idx - 1) * 20) until (256 + idx * 20) -> 0.8f
                    else -> 0f
                }
            }
            val dino = FloatArray(384) { d ->
                when {
                    d < 256 -> 1f
                    d in (256 + (idx - 1) * 20) until (256 + idx * 20) -> 2.45f
                    else -> 0f
                }
            }
            (10L + idx) to MediaAiFeatureEntity(
                mediaId = 10L + idx,
                siglipVec = AiFeatureCodec.encodeFloat16Vector(siglip),
                dinov2Vec = AiFeatureCodec.encodeFloat16Vector(dino),
                stageMask = 35,
            )
        }

        val all = listOf(comic1, comic2, alt1, alt2) + seqList
        val detected = SeriesClusterDetector.detect(all, emptyList(), emptySet(), aiFeatures)

        val filenameCluster = detected.firstOrNull { it.kind == SeriesClusterKind.FILENAME_SERIES }
        assertNotNull(filenameCluster)
        assertEquals(listOf(2L, 1L), filenameCluster!!.items.map { it.id }) // p0 before p1

        val visualCluster = detected.firstOrNull { it.kind == SeriesClusterKind.VISUAL_ALT }
        assertNotNull(visualCluster)
        assertEquals(setOf(3L, 4L), visualCluster!!.items.map { it.id }.toSet())

        val seqCluster = detected.firstOrNull { it.kind == SeriesClusterKind.SEQUENTIAL_SET }
        assertNotNull(seqCluster)
        assertEquals(4, seqCluster!!.items.size)

        // Ignored signature hides that candidate
        val filtered = SeriesClusterDetector.detect(
            all,
            emptyList(),
            setOf(visualCluster.signature),
            aiFeatures,
        )
        assertTrue(filtered.none { it.signature == visualCluster.signature })

        // Already grouped in one album hides that candidate
        val withAlbum = SeriesClusterDetector.detect(
            all,
            listOf(
                AlbumWithItems(
                    album = AlbumEntity(id = 1, name = "漫画夹", createdAt = baseTime),
                    items = listOf(comic1, comic2),
                    links = listOf(AlbumMediaCrossRef(1, 1), AlbumMediaCrossRef(1, 2)),
                ),
            ),
            emptySet(),
            aiFeatures,
        )
        assertTrue(withAlbum.none { it.kind == SeriesClusterKind.FILENAME_SERIES })
    }

    @Test
    fun renameMediaAndBatchRenamePreserveExtensionsAndSanitize() = runBlocking {
        val id1 = db.mediaDao().insert(
            MediaEntity(
                displayName = "alpha.png",
                mimeType = "image/png",
                mediaType = "image",
                encryptedName = "a.bin",
                encryptedThumbName = null,
                sizeBytes = 100,
                width = 100,
                height = 100,
                durationMs = null,
                takenAt = 1000,
                importedAt = 1000,
            ),
        )
        val id2 = db.mediaDao().insert(
            MediaEntity(
                displayName = "beta.mp4",
                mimeType = "video/mp4",
                mediaType = "video",
                encryptedName = "b.bin",
                encryptedThumbName = null,
                sizeBytes = 200,
                width = 100,
                height = 100,
                durationMs = 5000,
                takenAt = 2000,
                importedAt = 2000,
            ),
        )

        assertTrue(repo.renameMedia(id1, "角色/立绘:主图"))
        assertEquals("角色_立绘_主图.png", db.mediaDao().get(id1)?.displayName)

        val count = repo.batchRenameMedia(listOf(id1, id2), "夏祭特典", startNumber = 3)
        assertEquals(2, count)
        assertEquals("夏祭特典_03.png", db.mediaDao().get(id1)?.displayName)
        assertEquals("夏祭特典_04.mp4", db.mediaDao().get(id2)?.displayName)
    }

    @Test
    fun cropImageSupportsSaveAsNewAndOverwrite() = runBlocking {
        val sampleFile = File(context.cacheDir, "crop_source.png")
        val bmp = Bitmap.createBitmap(400, 200, Bitmap.Config.ARGB_8888)
        Canvas(bmp).drawRect(0f, 0f, 400f, 200f, Paint().apply { color = Color.CYAN })
        ByteArrayOutputStream().use { bos ->
            bmp.compress(Bitmap.CompressFormat.PNG, 100, bos)
            sampleFile.writeBytes(bos.toByteArray())
        }
        bmp.recycle()

        repo.importPlainFile(sampleFile, "crop_source.png", "image/png", System.currentTimeMillis())
        sampleFile.delete()
        val original = db.mediaDao().allOnce().first()
        repo.toggleTag(original.id, "双马尾")

        // 1. SAVE_AS_NEW: preserves original and copies tags
        val newId = repo.cropImage(
            mediaId = original.id,
            rect = CropNormalizedRect(0f, 0f, 0.5f, 0.5f),
            rotationQuarters = 0,
            saveMode = CropSaveMode.SAVE_AS_NEW,
        )
        assertNotNull(newId)
        assertNotEquals(original.id, newId)
        val croppedNew = db.mediaDao().get(newId!!)!!
        assertEquals(200, croppedNew.width)
        assertEquals(100, croppedNew.height)
        assertTrue(croppedNew.displayName.endsWith("_crop.png"))
        assertTrue("双马尾" in croppedNew.tagList())
        assertEquals(400, db.mediaDao().get(original.id)!!.width)

        // 2. OVERWRITE with 90° rotation: swaps dimensions & replaces encryptedName/thumbName
        val oldEnc = db.mediaDao().get(original.id)!!.encryptedName
        val overwrittenId = repo.cropImage(
            mediaId = original.id,
            rect = CropNormalizedRect(0f, 0f, 0.5f, 1.0f),
            rotationQuarters = 1,
            saveMode = CropSaveMode.OVERWRITE,
        )
        assertEquals(original.id, overwrittenId)
        val updated = db.mediaDao().get(original.id)!!
        // After 90° rotation of 400x200, image becomes 200x400; cropping 50% width * 100% height => 100x400.
        assertEquals(100, updated.width)
        assertEquals(400, updated.height)
        assertNotEquals(oldEnc, updated.encryptedName)
    }
}
