package com.pictag.app

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.room.withTransaction
import com.pictag.app.data.AppDatabase
import com.pictag.app.data.AiFeatureCodec
import com.pictag.app.data.SceneVectors
import com.pictag.app.data.AutoTagger
import com.pictag.app.data.BatchAlbumCreateRequest
import com.pictag.app.data.CryptoManager
import com.pictag.app.data.DuplicateEvidence
import com.pictag.app.data.DuplicateScanGroup
import com.pictag.app.data.SeriesAnalysisCodec
import com.pictag.app.data.SeriesOrganizerPolicy
import com.pictag.app.data.SeriesSnapshotRow
import com.pictag.app.data.SeriesClusterKind
import com.pictag.app.data.ImportStorageMode
import com.pictag.app.data.ImportTaggingJournal
import com.pictag.app.data.LowConfidenceTag
import com.pictag.app.data.MediaAiFeatureEntity
import com.pictag.app.data.MediaEntity
import com.pictag.app.data.MediaFilterState
import com.pictag.app.data.MediaRepository
import com.pictag.app.data.MediaTagEntity
import com.pictag.app.data.PerceptualHash
import com.pictag.app.data.PixelHashStatus
import com.pictag.app.data.SmartAlbumEntity
import com.pictag.app.data.TagRule
import com.pictag.app.data.TagCatalog
import com.pictag.app.data.ConceptDictionary
import com.pictag.app.data.TaggingOptions
import com.pictag.app.data.TaggingPhase
import com.pictag.app.data.TaggingResult
import com.pictag.app.data.TaggingSensitivity
import com.pictag.app.data.TaggingSession
import com.pictag.app.data.TaggingDiagnostics
import com.pictag.app.data.SeriesDescriptor
import com.pictag.app.data.MangaContinuityAnalyzer
import com.pictag.app.data.VaultStats
import com.pictag.app.data.VideoCheckpoint
import com.pictag.app.data.StudentHeads
import com.pictag.app.data.TimedConcept
import com.pictag.app.data.TagJobItemRow
import com.pictag.app.data.isExternalLink
import com.pictag.app.data.lowConfidenceTagsToJson
import com.pictag.app.data.suppressedTagList
import com.pictag.app.data.tagList
import com.pictag.app.data.tagsToJson
import kotlinx.coroutines.flow.first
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
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.SecureRandom
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

@RunWith(RobolectricTestRunner::class)
class MediaRepositoryTest {
    /**
     * Stands in for the ONNX-backed tagger (the model weights are not on the JVM
     * test classpath) so the real [MediaRepository.tagPending] pipeline —
     * decrypt, tag, suppression filter, DB write — can run end to end.
     */
    private class FakeAutoTagger(context: Context) : AutoTagger(context) {
        var nextResult = TaggingResult(tags = emptyList(), isR18 = false)
        var queryVector: FloatArray? = null
        override fun ensureJtp3Only(onStatus: (String) -> Unit) = true
        override fun ensureDinoVisionOnly(onStatus: (String) -> Unit) = false
        override fun ensureSiglipVisionOnly(onStatus: (String) -> Unit) = false
        override fun extractSparseIndex(file: File) = byteArrayOf(1, 2, 3)
        var queryVectors: Map<String, FloatArray> = emptyMap()
        override fun encodeTextQuery(query: String): FloatArray? = queryVectors[query] ?: queryVector
        var imageCalls = 0
        var lastOptions: TaggingOptions? = null
        var failNext = false
        val lastFileExtensions = mutableListOf<String>()

        override fun configure(options: TaggingOptions) {
            lastOptions = options
        }

        override fun ensureLoaded(onStatus: (String) -> Unit) = Unit

        override fun ensureHighLoaded(onStatus: (String) -> Unit): Boolean = true

        override fun releaseHighSession() = Unit

        override fun tagImage(
            file: File,
            displayName: String,
            onStage: (String, Float) -> Unit,
        ): TaggingResult {
            imageCalls++
            lastFileExtensions += file.extension.lowercase()
            check(file.exists() && file.length() > 0) { "tagger should receive the decrypted file" }
            if (failNext) {
                failNext = false
                error("模拟识别失败")
            }
            return nextResult
        }
    }

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var repo: MediaRepository
    private lateinit var masterKey: SecretKey
    private lateinit var tagger: FakeAutoTagger

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        File(context.filesDir, "media").deleteRecursively()
        File(context.filesDir, "thumbs").deleteRecursively()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val keyBytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
        masterKey = SecretKeySpec(keyBytes, "AES")
        val crypto = CryptoManager(context, masterKeyOverride = masterKey)
        tagger = FakeAutoTagger(context)
        repo = MediaRepository(
            context = context,
            database = db,
            crypto = crypto,
            autoTagger = tagger,
        )
    }

    @After
    fun tearDown() {
        db.close()
        File(context.filesDir, "media").deleteRecursively()
        File(context.filesDir, "thumbs").deleteRecursively()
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

    @Test
    fun importPlainFileDeduplicatesAndSetsR18AndTags() = runBlocking {
        val sample = createTempPng("sample_import.png", 0xFF336699.toInt())
        try {
            val hash1 = repo.importPlainFile(sample, "test_photo.png", "image/png", 1_000_000L)
            assertNotNull(hash1)
            val hash2 = repo.importPlainFile(sample, "test_photo_dup.png", "image/png", 2_000_000L)
            assertEquals(hash1, hash2)

            val all = db.mediaDao().allOnce()
            assertEquals(1, all.size)
            val id = all.first().id

            repo.setR18(id, true)
            assertTrue(db.mediaDao().get(id)!!.isR18)
            repo.toggleR18(id)
            assertFalse(db.mediaDao().get(id)!!.isR18)

            repo.toggleTag(id, "白丝")
            assertEquals(listOf("白丝"), db.mediaDao().get(id)!!.tagList())
            val counts = repo.tagCounts.first()
            assertEquals(1, counts["白丝"])
        } finally {
            sample.delete()
        }
    }

    private fun entity(
        name: String,
        mediaType: String = "image",
        sizeBytes: Long = 100L,
        tagStatus: String = "done",
        favorite: Boolean = false,
        trashedAt: Long = 0L,
    ) = MediaEntity(
        displayName = name,
        mimeType = if (mediaType == "video") "video/mp4" else "image/png",
        mediaType = mediaType,
        encryptedName = "$name.bin",
        encryptedThumbName = null,
        sizeBytes = sizeBytes,
        width = 100,
        height = 100,
        durationMs = if (mediaType == "video") 5_000L else null,
        takenAt = 1000L,
        importedAt = 1000L,
        favorite = favorite,
        tagStatus = tagStatus,
        trashedAt = trashedAt,
    )

    @Test
    fun parentSearchIncludesEveryChildEvenWhenItsOwnSemanticScoresAreLower() = runBlocking {
        fun axis(i: Int) = FloatArray(768).also { it[i] = 1f }
        tagger.queryVectors = mapOf("乳头" to axis(0), "乳头刺激" to axis(1))
        val dao = db.mediaDao()
        val exact = (1..6).map { dao.insert(entity("exact$it")) }
        dao.insertMediaTags(exact.map { MediaTagEntity(it, "玩乳头", 0.9f, "auto") })
        val child = (1..18).map { dao.insert(entity("child$it")) }
        val root = (1..4).map { dao.insert(entity("root$it")) }
        for (id in child + root) dao.upsertAiFeature(MediaAiFeatureEntity(
            mediaId = id, visualEngineId = tagger.visualEngineId,
            siglipVec = AiFeatureCodec.encodeFloat16Vector(axis(if (id in root) 0 else 1)), stageMask = 2,
        ))
        val narrow = MediaFilterState(query = "玩乳头")
        val wide = MediaFilterState(query = "乳头")
        // These rows are vector lookalikes, including a perfect match. They have no tag.
        dao.insertMediaTags(root.map { MediaTagEntity(it, "乳头", 0.9f, "auto") })
        val first = repo.filteredIds(wide)
        val second = repo.filteredIds(narrow)
        // hotfix.15: the ranked path now honours the explicit field sort (default: time DESC,
        // id DESC as tie-break) inside each tier instead of falling back to mediaId ASC.
        assertEquals(exact.reversed(), second)
        assertEquals(second, repo.filteredIds(narrow.copy(query = "乳头刺激")))
        assertTrue(first.none { it in child })
        assertEquals(second, repo.filteredIds(narrow.copy(query = "玩弄乳頭")))
        assertEquals(second, repo.filteredIds(MediaFilterState(selectedTags = listOf("玩乳头"))))
        assertEquals(10, first.distinct().size)
        assertTrue(first.containsAll(second))
        assertEquals(first.size, repo.observeFilteredCount(wide).first())
        assertEquals(first.take(4), repo.observeFilteredPreview(wide).first().map { it.id })
        assertTrue(repo.filteredIds(wide.copy(favoritesOnly = true)).isEmpty())
        assertEquals(exact.toSet(), repo.missingSearchIds(tagger.visualEngineId))
    }

    @Test
    fun mixedSearchRequiresKnownTagsAndRejectsWeakTextAndVideoMatches() = runBlocking {
        val dao = db.mediaDao()
        fun vector(cos: Float) = FloatArray(768).apply {
            this[0] = cos
            this[1] = kotlin.math.sqrt(1f - cos * cos)
        }
        tagger.queryVector = vector(1f)
        suspend fun addItem(name: String, tagged: Boolean, similarity: Float, video: Boolean = false): Long {
            val id = dao.insert(entity(name, mediaType = if (video) "video" else "image"))
            if (tagged) dao.insertMediaTags(listOf(MediaTagEntity(id, "玩乳头", 1f, "manual")))
            dao.upsertAiFeature(MediaAiFeatureEntity(
                mediaId = id, siglipVec = AiFeatureCodec.encodeFloat16Vector(vector(similarity).map { it * 7f }.toFloatArray()),
                sceneVectors = if (video) SceneVectors().apply { add(40L, vector(1f)) }.encode() else null,
                visualEngineId = tagger.visualEngineId,
            ))
            return id
        }
        val good = addItem("a", true, 0.65f)
        addItem("b", false, 1f, true)
        val weak = addItem("c", true, 0.08f)
        assertEquals(listOf(good), repo.filteredIds(MediaFilterState(query = "乳头刺激 frostylandscape")))
        assertEquals(setOf(good, weak), repo.filteredIds(MediaFilterState(query = "乳头刺激")).toSet())
        assertTrue(repo.filteredIds(MediaFilterState(query = "frostylandscape")).none { it == weak })
        assertTrue(repo.filteredIds(MediaFilterState(query = "乳头刺激 -玩乳头")).isEmpty())
        dao.insertMediaTags(listOf(MediaTagEntity(good, "私人资料编号甲", 1f, "manual")))
        assertEquals(listOf(good), repo.filteredIds(MediaFilterState(query = "私人资料编号甲")))
        assertTrue(repo.filteredIds(MediaFilterState(query = "排除")).isEmpty())
    }

    @Test
    fun damagedSearchVectorIsRepairedWithoutQueuingPendingOrDeletedMedia() = runBlocking {
        val dao = db.mediaDao()
        val id = dao.insert(entity("broken"))
        dao.insert(entity("deleted", trashedAt = 1L))
        dao.insert(entity("pending", tagStatus = "pending"))
        dao.upsertAiFeature(MediaAiFeatureEntity(mediaId = id, siglipVec = ByteArray(1536),
            visualEngineId = tagger.visualEngineId, stageMask = 2))
        assertEquals(setOf(id), repo.missingSearchIds(tagger.visualEngineId))
    }

    @Test
    fun pixelBackfillContinuesPastFailedRows() = runBlocking {
        val missing = db.mediaDao().insert(entity("missing.png"))
        val gif = db.mediaDao().insert(entity("animated.gif").copy(mimeType = "image/gif"))

        assertEquals(2, repo.backfillAllPixelHashes(batchSize = 1))
        assertEquals(PixelHashStatus.FAILED, db.mediaDao().get(missing)?.pixelHashStatus)
        assertEquals(PixelHashStatus.UNSUPPORTED, db.mediaDao().get(gif)?.pixelHashStatus)
        assertEquals(1, repo.backfillAllPixelHashes(batchSize = 1))
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun exactReviewBackfillsSmallQueueAndSeparatesPixelEvidenceFromByteEvidence() = runBlocking {
        val png = createTempPng("exact_review_sample.png", 0xff346b92.toInt()).readBytes()
        val crypto = CryptoManager(context, masterKeyOverride = masterKey)
        val variant = png + byteArrayOf(1, 2, 3)
        for ((index, data) in listOf(png, variant).withIndex()) {
            val hash = java.security.MessageDigest.getInstance("SHA-256").digest(data)
                .joinToString("") { "%02x".format(it) }
            val row = entity("exact_review_${index}.png").copy(contentHash = hash, sizeBytes = data.size.toLong())
            File(context.filesDir, "media/${row.encryptedName}").writeBytes(crypto.encryptBytes(data))
            db.mediaDao().insert(row)
        }
        assertTrue(repo.scanExactDuplicateGroups().isEmpty())
        val review = repo.scanExactDuplicatesForReview(refreshSmallBacklog = true)
        assertEquals(0, review.pendingPixelEvidence)
        assertEquals(listOf(DuplicateEvidence.NORMALIZED_PIXEL_IDENTICAL), review.groups.map { it.evidence })
        assertEquals(2, review.groups.single().items.size)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun nearDuplicateScanKeepsMatchingPairsWithoutTreatingThemAsExact() = runBlocking {
        val firstHash = 0x2a13695b4527a824L
        val crypto = CryptoManager(context, masterKeyOverride = masterKey)
        suspend fun image(
            name: String, hash: Long, gradient: Int, shade: Byte, edited: Boolean = false, missingThumb: Boolean = false,
        ): Long {
            val thumbName = if (missingThumb) null else "${name}.thumb"
            if (thumbName != null) {
                val bmp = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
                try {
                    val pixels = IntArray(128 * 128) { i ->
                        val x = i % 128
                        val y = i / 128
                        if (edited && x in 16..79 && y in 16..95) 0xffffc715.toInt()
                        else if ((x / 8 + y / 8) % 2 == 0) 0xff29458a.toInt()
                        else 0xff517dbe.toInt()
                    }
                    bmp.setPixels(pixels, 0, 128, 0, 0, 128, 128)
                    val stream = ByteArrayOutputStream()
                    check(bmp.compress(Bitmap.CompressFormat.PNG, 100, stream))
                    File(context.filesDir, "thumbs/$thumbName").writeBytes(crypto.encryptBytes(stream.toByteArray()))
                } finally {
                    bmp.recycle()
                }
            }
            val id = db.mediaDao().insert(entity(name).copy(perceptualHash = hash.toString(16), encryptedThumbName = thumbName))
            val signature = ByteArray(76)
            signature.fill(shade, 2, 66)
            signature[66] = gradient.toByte()
            db.mediaDao().upsertAiFeature(MediaAiFeatureEntity(mediaId = id, blockHash = signature))
            return id
        }

        val first = image("original.png", firstHash, 0, 80)
        val near = image("reencoded.png", firstHash xor 1L, 3, 83)
        // This image is close to reencoded.png but lies outside the first image's radius.
        image("another_edit.png", firstHash xor 15L, 7, 86)
        val collision = image("hash_collision.png", firstHash, 255, 10)
        val edited = image("large_edit.png", firstHash xor 2L, 3, 83, edited = true)
        val missing = image("no_thumbnail.png", firstHash xor 4L, 3, 83, missingThumb = true)

        val groups = repo.scanAllDuplicateGroups(maxDistance = 3)
        assertTrue(groups.any { group ->
            group.evidence == DuplicateEvidence.VISUAL_NEAR &&
                group.items.map { it.id }.containsAll(listOf(first, near))
        })
        assertTrue(groups.none { it.deletable || it.items.any { entity -> entity.id in setOf(collision, edited, missing) } })
        assertTrue(groups.none { it.items.size > 2 })
    }

    @Test
    fun seriesVerificationReportsWorkWithinOneLongImageGroup() = runBlocking {
        for (page in 1..6) {
            db.mediaDao().insert(
                entity("strip_0$page.webp").copy(
                    width = 800,
                    height = 6000,
                    takenAt = 1_700_000_000_000L + page * 1000L,
                ),
            )
        }
        val progress = mutableListOf<MediaRepository.SeriesScanProgress>()
        val groups = repo.scanSeriesClusters(onProgress = { progress += it })

        assertTrue(groups.any { it.items.size == 6 })
        assertTrue("Verification needs to report work before the first group completes", progress.any {
            it.fraction > 0.66f && it.fraction < 0.93f && it.done in 1 until it.total
        })
        assertEquals(1f, progress.last().fraction)

        val candidate = groups.single { it.items.size == 6 }
        val archived = candidate.items.take(4).map { it.id }
        val result = repo.createAlbumsBatch(
            requests = listOf(BatchAlbumCreateRequest(candidate.signature, "Archived Strip", archived)),
            ignoredSeriesSignatures = emptySet(),
        )
        val remaining = checkNotNull(result.remainingCandidates).single()
        assertEquals(candidate.items.drop(4).map { it.id }, remaining.items.map { it.id })
        assertEquals(result.createdAlbumIds.single(), remaining.targetExistingAlbum?.id)
    }

    @Test
    fun visualRowsGoToActionableGroupsAndOnlyVerifiedDuplicatesAreRemoved() {
        val a = entity("a").copy(id = 1, contentHash = "same")
        val b = entity("b").copy(id = 2, contentHash = "same")
        val c = entity("c").copy(id = 3, contentHash = "different")
        val d = entity("d").copy(id = 4)
        val active = SeriesOrganizerPolicy.uniqueImages(listOf(a, b, c, d)) {
            if (it.id in 1L..3L) "pixel-match" else null
        }.associateBy { it.id }
        assertEquals(setOf(1L, 4L), active.keys)
        val near = listOf(DuplicateScanGroup(true, 100, listOf(a, d)),
            DuplicateScanGroup(false, 95, listOf(a, b, c)),
            DuplicateScanGroup(false, 92, listOf(a, d)))
        val groups = SeriesOrganizerPolicy.combine(emptyList(), near, active)
        assertEquals(SeriesClusterKind.VISUAL_ALT, groups.single().kind)
        assertEquals(listOf(1L, 4L), groups.single().items.map { it.id })
    }

    @Test
    fun sixHundredSixteenGroupsSupportIgnoreAndRepeatedBatchesWithoutRescanning() = runBlocking {
        val dao = db.mediaDao()
        val items = db.withTransaction {
            (1..1232).map { index ->
                val row = entity("variant-$index.png")
                row.copy(id = dao.insert(row))
            }
        }
        val near = items.chunked(2).map { DuplicateScanGroup(false, 98, it) }
        val raw = SeriesOrganizerPolicy.combine(emptyList(), near, items.associateBy { it.id })
        assertEquals(616, raw.size)
        db.seriesAnalysisDao().publish(SeriesSnapshotRow(stamp = "fixture", groups = SeriesAnalysisCodec.encode(raw)))
        val projected = repo.loadPublishedSeries(emptySet())
        assertEquals(616, projected.size)
        val ignored = projected.take(8).mapTo(HashSet()) { it.signature }
        repo.removeIgnoredGroups(ignored)
        var remaining = repo.loadPublishedSeries(ignored)
        assertEquals(608, remaining.size)
        for (n in listOf(520, 88)) {
            val progress = mutableListOf<Int>()
            val result = repo.createAlbumsBatch(remaining.take(n).map { group ->
                BatchAlbumCreateRequest(group.signature, group.suggestedName, group.items.map { it.id },
                    clusterKind = "diff", collapseInGallery = true)
            }, ignored) { progress.add(it) }
            assertEquals(n, result.completedSignatures.size)
            assertEquals(n, progress.last())
            assertEquals(remaining.size - n, result.remainingCandidates!!.size)
            remaining = result.remainingCandidates!!
        }
        assertTrue(remaining.isEmpty())
        assertEquals(608, db.albumDao().allAlbumsOnce().count { it.collapseInGallery })
        assertEquals(8, repo.loadPublishedSeries(emptySet()).size)
    }

    @Test
    fun seriesOrganizerReopensEmptyAndPopulatedSnapshotsWithoutScanningOrRewriting() = runBlocking {
        val fileName = "organizer-${java.util.UUID.randomUUID()}.db"
        fun reopen() {
            db.close()
            db = Room.databaseBuilder(context, AppDatabase::class.java, fileName).allowMainThreadQueries().build()
            repo = MediaRepository(context, db, crypto = CryptoManager(context, masterKeyOverride = masterKey), autoTagger = tagger)
        }
        var restores = 0
        var scans = 0
        suspend fun open(force: Boolean = false) = repo.openSeriesOrganizer(
            emptySet(), force, { restores++ }, { scans++ },
        )
        try {
            reopen()
            assertTrue(open().isEmpty())
            assertTrue(scans > 0)
            scans = 0
            reopen()
            assertTrue(open().isEmpty())
            assertEquals(1, restores)
            assertEquals(0, scans)
            for (page in 1..6) {
                db.mediaDao().insert(entity("strip_0$page.webp").copy(width = 800, height = 6000))
            }
            val group = open().single { it.items.size == 6 }
            assertTrue(scans > 0)
            val stored = db.albumDao().allSeriesGroupsOnce()
            assertTrue(stored.isNotEmpty())
            scans = 0
            reopen()
            assertEquals(group.items, open().single { it.items.size == 6 }.items)
            assertEquals(0, scans)
            assertEquals(stored, db.albumDao().allSeriesGroupsOnce())
            val ignored = setOf(group.signature)
            val hidden = repo.openSeriesOrganizer(ignored, false, {}, { scans++ })
            assertTrue(hidden.none { it.signature == group.signature })
            assertTrue(open().any { it.signature == group.signature })
            assertEquals(0, scans)
            open(force = true)
            assertTrue(scans > 0)
        } finally {
            db.close()
            context.deleteDatabase(fileName)
        }
        Unit
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun seriesAnalysisReusesEncryptedThumbnailsAndCapsTheLongOriginalFallback() = runBlocking {
        fun png(name: String, width: Int, height: Int): File {
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val file = File(context.cacheDir, name)
            try {
                file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            } finally {
                bitmap.recycle()
            }
            return file
        }
        val thumb = png("series_thumb_local.png", 80, 400)
        val source = png("series_fallback_local.png", 800, 5600)
        val encryptedThumb = File(context.filesDir, "thumbs/series_thumb.bin")
        val crypto = CryptoManager(context, masterKeyOverride = masterKey)
        encryptedThumb.writeBytes(crypto.encryptBytes(thumb.readBytes()))
        val tall = entity("legacy_strip.png").copy(width = 800, height = 5600)
        try {
            val preview = checkNotNull(repo.loadSeriesAnalysisImage(tall.copy(encryptedThumbName = encryptedThumb.name)))
            assertEquals(400, preview.height)
            preview.recycle()

            val fallback = checkNotNull(
                repo.loadSeriesAnalysisImage(tall.copy(encryptedName = "", sourceUri = Uri.fromFile(source).toString())),
            )
            assertTrue(fallback.height in 200..448)
            fallback.recycle()
        } finally {
            source.delete()
            thumb.delete()
        }
    }

    @Test
    fun restartRetainsOnlyPendingImportBatchesAndTheirOptions() {
        val crypto = CryptoManager(context, masterKeyOverride = masterKey)
        val journal = repo.importTaggingJournal
        val options = TaggingOptions(
            sensitivity = TaggingSensitivity.RECALL,
            thresholdOverrides = mapOf("custom" to 0.42f),
            serialHighPrecision = true,
            visualEngineId = "saved-engine",
        )
        val outstanding = ImportTaggingJournal.Batch(1, listOf(3, 4))
        val legacyDir = File(context.noBackupFilesDir, "import_tagging_queue/test-recovery")
        legacyDir.mkdirs()
        try {
            File(legacyDir, "options").writeBytes(journal.encodeForDatabase(options))
            File(legacyDir, "paused").writeBytes(crypto.encryptBytes("paused".toByteArray()))
            File(legacyDir, "0").writeBytes(crypto.encryptBytes("[1,2]".toByteArray()))
            File(legacyDir, "1").writeBytes(crypto.encryptBytes("[3,4]".toByteArray()))
            journal.acknowledge("test-recovery", ImportTaggingJournal.Batch(0, listOf(1, 2)))
            val restarted = ImportTaggingJournal(context, crypto)
            val pending = restarted.pending().single { it.token == "test-recovery" }
            assertEquals(options, pending.options)
            assertEquals(listOf(outstanding), pending.batches)
            assertTrue(pending.paused)
        } finally {
            legacyDir.deleteRecursively()
        }
    }

    @Test
    fun ioRetriesAreDeferredAndLateWorkersCannotCommitCancelledJobs() = runBlocking {
        val dao = repo.tagJobs
        val id = "retry-test"
        dao.insert(repo.tagJob(id, TaggingOptions(), "selection"))
        dao.enqueue(listOf(com.pictag.app.data.TagJobItemRow(id, 1L, "v1")))
        var now = 100_000L
        for (delay in listOf(5_000L, 30_000L, 120_000L)) {
            assertEquals(1, dao.claim(id, 1L, "v1", "owner", now))
            assertEquals(1, dao.retryIo(id, 1L, "owner", now))
            now += delay
            assertTrue(dao.nextBatch(id, 8, now - 1).isEmpty())
            assertEquals(listOf(1L), dao.nextBatch(id, 8, now))
            assertEquals(1, dao.remaining(id))
        }
        assertEquals(1, dao.claim(id, 1L, "v1", "owner", now))
        assertEquals(0, dao.retryIo(id, 1L, "owner", now))
        dao.closeJob(id, "cancelled")
        assertEquals(0, dao.settle(id, 1L, "owner", "done", now))
    }

    @Test
    fun oldTagsAndManualRatingsSurviveReindexAndUnlock() = runBlocking {
        val dao = db.mediaDao()
        val id = dao.insert(entity("old.png").copy(tagsJson = """["黑丝","旧自定义"]""", modelR18 = true, isR18 = true))
        dao.insertMediaTags(listOf(MediaTagEntity(id, "黑丝"), MediaTagEntity(id, "旧自定义", source = "manual")))
        repo.backfillConcepts()
        repo.backfillConcepts()
        assertEquals(setOf("black_pantyhose", "legacy:旧自定义"), db.mediaConceptDao().read(id).map { it.conceptId }.toSet())
        repo.setR18(id, false)
        assertEquals(false, dao.get(id)?.manualR18)
        repo.resetRating(id)
        assertTrue(dao.get(id)!!.isR18)
        assertTrue(dao.get(id)!!.manualR18 == null)
        repo.toggleTag(id, "黑丝")
        assertEquals("旧自定义", db.mediaConceptDao().read(id).single().displayName)
        val job = repo.createManualTagJob("features", "features", TaggingOptions(), includeBackfill = true)
        assertEquals(1, repo.completeManualTagJob(job, TaggingOptions()))
    }

    @Test
    fun subjectRepairReplacesOnlyAutomaticSubjectEvidenceAndNeverWritesVisualFeatures() = runBlocking {
        val image = createTempPng("subjects.png", 0xff779933.toInt())
        repo.importPlainFile(image, image.name, "image/png", 0)
        val dao = db.mediaDao()
        val id = dao.allOnce().single().id
        val catalog = TagCatalog.load(context)
        fun label(key: String) = catalog.labelFor(catalog.byId.getValue(key))
        val retained = MediaTagEntity(id, "原创标签", 0.71f, "auto")
        val manual = MediaTagEntity(id, label("1boy"), 1f, "manual")
        val refs = listOf(retained, manual, MediaTagEntity(id, "旧版多人翻译"), MediaTagEntity(id, label("furry")))
        dao.applyTagResult(id, false, tagsToJson(refs.map { it.tag }), 8L, 7L, tagEntities = refs)
        dao.setSuppressedTags(id, tagsToJson(listOf(label("1girl"))))
        dao.updateTagEvidence(id, false, false, "[10]", """[{"id":"multiple","ms":10},{"id":"kiss","ms":10}]""", false)
        db.mediaConceptDao().write(listOf(
            com.pictag.app.data.MediaConceptRow(id, "1boy", manual.tag, 1f, "manual"),
            com.pictag.app.data.MediaConceptRow(id, "multiple", "旧版多人翻译", 0.6f, "auto"),
            com.pictag.app.data.MediaConceptRow(id, "kiss", "原创标签", 0.71f, "auto"),
        ))
        dao.upsertAiFeature(MediaAiFeatureEntity(mediaId = id, blockHash = byteArrayOf(7), updatedAt = 11L))
        val options = TaggingOptions(repairSubjectsOnly = true)
        tagger.nextResult = TaggingResult(
            tags = listOf(label("1girl"), label("solo"), label("hug")),
            concepts = mapOf("1girl" to 0.96f, "solo" to 0.8f, "hug" to 0.99f),
            isR18 = true, sampledMs = listOf(20L), blockHash = byteArrayOf(22),
            timedTags = listOf(TimedConcept("solo", 20, 0.8f), TimedConcept("hug", 20, 0.99f)),
        )
        assertEquals(1, repo.tagImported(listOf(id), options).tagged)
        val live = dao.get(id)!!
        assertTrue(live.isR18)
        assertEquals(7L, live.taggedAt)
        assertEquals(setOf("原创标签", manual.tag, label("solo")), live.tagList().toSet())
        assertEquals(listOf(label("1girl")), live.suppressedTagList())
        assertTrue(dao.getMediaTags(id).containsAll(listOf(retained, manual)))
        assertEquals(setOf("kiss", "1boy", "solo"), db.mediaConceptDao().read(id).map { it.conceptId }.toSet())
        assertTrue("kiss" in live.timedTagsJson && "solo" in live.timedTagsJson)
        assertFalse("multiple" in live.timedTagsJson || "hug" in live.timedTagsJson)
        assertEquals("[10,20]", live.sampledMsJson)
        assertEquals(11L, dao.getAiFeature(id)!!.updatedAt)
        repo.setR18(id, false)
        assertEquals(1, repo.tagImported(listOf(id), options).tagged)
        assertFalse(dao.get(id)!!.isR18)
        assertEquals(true, dao.get(id)!!.modelR18)
    }

    @Test
    fun cancelledOrFailedSubjectRepairNeverMarksPreviousTagsPendingOrFailed() = runBlocking {
        val image = createTempPng("no-change.png", 0xff774433.toInt())
        repo.importPlainFile(image, image.name, "image/png", 0)
        val dao = db.mediaDao()
        val id = dao.allOnce().single().id
        dao.setTagResult(id, true, tagsToJson(listOf("已有标签")), 11, 11)
        val before = dao.get(id)
        val options = TaggingOptions(repairSubjectsOnly = true)
        val session = TaggingSession.create(dynamicTotal = true)
        session.requestCancel()
        assertTrue(repo.tagImported(listOf(id), options, session).cancelled)
        assertEquals(before, dao.get(id))
        tagger.failNext = true
        assertEquals(1, repo.tagImported(listOf(id), options).failed)
        assertEquals(before, dao.get(id))
    }

    @Test
    fun subjectRepairPlanResumesOnlyPreviouslyTaggedActiveItemsWithoutRequeuingFullRetag() = runBlocking {
        val dao = db.mediaDao()
        val ids = (1..201).map { dao.insert(entity("done-$it.png")) }
        dao.insert(entity("waiting.png", tagStatus = "pending"))
        dao.insert(entity("trash.png", trashedAt = 100L))
        val options = TaggingOptions(repairSubjectsOnly = true)
        val plan = repo.createManualTagJob("repair-page", "repair", options)
        dao.insert(entity("later.png"))
        var page = 0
        try {
            repo.completeManualTagJob(plan, options) {
                if (++page == 2) throw kotlinx.coroutines.CancellationException("模拟中断")
            }
            error("应在第二页前停止")
        } catch (_: kotlinx.coroutines.CancellationException) {
            assertEquals(200, repo.tagJobs.count(plan.id))
        }
        val resumed = repo.tagJobs.openJobs().single()
        val decoded = repo.importTaggingJournal.decodeFromDatabase(resumed.options)
        assertTrue(decoded.repairSubjectsOnly)
        assertEquals(201, repo.completeManualTagJob(resumed, decoded))
        assertEquals(ids, repo.tagJobs.items(plan.id).map { it.mediaId })
        assertEquals("done", dao.get(ids.first())!!.tagStatus)
    }

    @Test
    fun interruptedRetagResumesAtLastPageAndKeepsManualEditsAndInputBoundary() = runBlocking {
        val dao = db.mediaDao()
        val ids = (1..203).map { dao.insert(entity("existing-$it.png")) }
        val first = ids.first()
        repo.toggleTag(first, "自定义")
        repo.setR18(first, true)
        val trash = dao.insert(entity("trash.png", trashedAt = 123))
        val options = TaggingOptions()
        val plan = repo.createManualTagJob("whole-library", "retag", options)
        assertEquals(0, repo.tagJobs.count(plan.id))
        val extra = dao.insert(entity("newer.png"))
        var page = 0
        try {
            repo.completeManualTagJob(plan, options) {
                if (++page == 2) throw kotlinx.coroutines.CancellationException("模拟进程中断")
            }
            error("清单应在第二页前停止")
        } catch (_: kotlinx.coroutines.CancellationException) {
            assertEquals(200, repo.tagJobs.count(plan.id))
        }
        val resumed = repo.tagJobs.openJobs().single()
        assertFalse(resumed.producerClosed)
        assertEquals(203, repo.completeManualTagJob(resumed, options))
        assertTrue(repo.tagJobs.openJobs().single().producerClosed)
        assertEquals(ids, repo.tagJobs.items(plan.id).map { it.mediaId })
        assertEquals("done", dao.get(extra)?.tagStatus)
        assertEquals("done", dao.get(trash)?.tagStatus)
        assertEquals("retag_pending", dao.get(first)?.tagStatus)
        assertEquals(listOf("自定义"), dao.get(first)?.tagList())
        assertEquals(true, dao.get(first)?.manualR18)
        assertEquals("manual", dao.getMediaTags(first).single().source)
    }

    @Test
    fun duplicateImportNotificationsCountEachIdOnce() {
        val controller = com.pictag.app.data.TaggingSessionController
        val queue = com.pictag.app.data.TaggingSessionController.ImportQueue(TaggingOptions(), {}, {})
        assertTrue(controller.enqueueImport(queue, listOf(1L, 2L, 2L)))
        assertTrue(controller.enqueueImport(queue, listOf(2L, 3L)))
        assertEquals(3, queue.session.snapshot().totalKnown)
        controller.endImportProducer(queue)
        assertEquals(3, queue.session.snapshot().total)
        assertFalse(controller.enqueueImport(queue, listOf(4L)))
    }

    @Test
    fun replayExactAndExcludedConceptsAcrossPlatforms() {
        val catalog = TagCatalog.load(context)
        val dictionary = ConceptDictionary.load(context, catalog)
        val raw = checkNotNull(javaClass.getResourceAsStream("/search_replay_v1.json"))
        val fixtures = org.json.JSONObject(raw.bufferedReader().use { it.readText() })
        val groups = fixtures.getJSONArray("equivalent")
        assertEquals(100, groups.length())
        for (i in 0 until groups.length()) {
            val group = groups.getJSONObject(i)
            val phrases = group.getJSONArray("phrases")
            for (j in 0 until phrases.length()) {
                val query = phrases.getString(j)
                val resolved = dictionary.parse(query).single()
                assertEquals(query, setOf(group.getString("id")), resolved.ids)
                assertFalse(resolved.negative)
            }
        }
        val cases = fixtures.getJSONArray("combined")
        assertEquals(50, cases.length())
        for (i in 0 until cases.length()) {
            val row = cases.getJSONObject(i)
            val terms = dictionary.parse(row.getString("query"))
            assertEquals(setOf(row.getString("expected")), terms.single { !it.negative }.ids)
            assertEquals(setOf(row.getString("forbidden")), terms.single { it.negative }.ids)
        }
    }

    @Test
    fun localAliasHasTheSameExactMatchesAndCanBeExportedAndRemoved() = runBlocking {
        val catalog = TagCatalog.load(context)
        val dictionary = ConceptDictionary.load(context, catalog)
        val crypto = CryptoManager(context, masterKeyOverride = masterKey)
        val key = "测试别称一号"
        val id = db.mediaDao().insert(entity("plain.png"))
        repo.toggleTag(id, "黑丝")
        val filter = MediaFilterState(query = key)
        assertTrue(repo.filteredIds(filter).isEmpty())
        try {
            dictionary.updateAlias(context, key, "black_pantyhose", crypto)
            assertEquals(listOf(id), repo.filteredIds(filter))
            assertEquals("black_pantyhose", catalog.search(key).first().id)
            assertEquals("black_pantyhose", org.json.JSONObject(dictionary.exportAliases())
                .getJSONObject("aliases").getString(key))
            assertTrue(runCatching { dictionary.editedAliases("眼镜", "black_pantyhose") }.isFailure)
        } finally {
            dictionary.updateAlias(context, key, null, crypto)
        }
        assertTrue(repo.filteredIds(filter).isEmpty())
    }

    @Test
    fun manualSplitsPreserveOrderSurviveDetectorRefreshAndSupportUndo() = runBlocking {
        val dao = db.mediaDao()
        val items = (1..5).map { n ->
            val source = entity("page-$n.png")
            source.copy(id = dao.insert(source))
        }.reversed()
        val candidate = com.pictag.app.data.SeriesClusterCandidate(
            "group", com.pictag.app.data.SeriesClusterKind.VISUAL_ALT, "测试组", "原始结果", items,
        )
        val analysis = db.seriesAnalysisDao()
        val json = com.pictag.app.data.SeriesAnalysisCodec.encode(listOf(candidate))
        analysis.publish(com.pictag.app.data.SeriesSnapshotRow(stamp = "cache", groups = json))
        repo.editSeriesSplit(candidate, items.take(3).map { it.id }.toSet())
        analysis.reset()
        val split = repo.loadPublishedSeries(emptySet())
        assertEquals(listOf(items.take(3), items.drop(3)), split.map { it.items })
        repo.editSeriesSplit(split.first(), null)
        assertEquals(items, repo.loadPublishedSeries(emptySet()).single().items)
        repo.editSeriesSplit(candidate, items.take(4).map { it.id }.toSet())
        assertEquals(items.take(4), repo.loadPublishedSeries(emptySet()).single().items)
        assertEquals(5, dao.allOnce().size)
    }

    @Test
    fun descriptorRoundTripMatchesPixelComparison() {
        val width = 192
        val height = 136
        val pixels = IntArray(width * height) { 0xFF000000.toInt() or (it * 0x5137) }
        val alternate = pixels.copyOf()
        for (i in 1000..6500) alternate[i] = 0xFF334455.toInt()
        val first = SeriesDescriptor.compute(pixels, width, height)
        val second = SeriesDescriptor.compute(alternate, width, height)
        val restored = SeriesDescriptor.read(first.encode())!!
        assertTrue(first.top.contentEquals(restored.top))
        assertTrue(first.bottom.contentEquals(restored.bottom))
        assertEquals(first.gutter, restored.gutter)
        assertEquals(
            MangaContinuityAnalyzer.fineDiffOf(pixels, width, height, alternate, width, height),
            MangaContinuityAnalyzer.verifyDescriptors(restored.blocks, second.blocks),
        )
        assertNull(SeriesDescriptor.read(ByteArray(4)))
    }

    @Test
    fun anonymousDiagnosticsRemainBoundedAcrossFlushesAndNeverIncludeTheCurrentFile() {
        val session = TaggingSession.create(jobId = "private-job")
        session.setCurrentFileName("private-file.png")
        session.setStage("private-tag")
        TaggingDiagnostics.configure(context, true)
        try {
            repeat(410) { TaggingDiagnostics.record("item_started", session.snapshot()) }
            val log = TaggingDiagnostics.flush()!!
            TaggingDiagnostics.record("tags_and_features_committed", session.snapshot())
            val entries = TaggingDiagnostics.flush()!!.readLines()
            assertEquals(400, entries.size)
            assertTrue(entries.last().contains("tags_and_features_committed"))
            assertTrue(entries.none { it.contains("private-") })
            assertEquals(log, TaggingDiagnostics.flush())
        } finally {
            TaggingDiagnostics.configure(context, false)
        }
    }

    @Test
    fun encryptedPlaybackSupportsTailReadsIndependentRetriesAndLegacySources() = runBlocking {
        val crypto = CryptoManager(context, masterKeyOverride = masterKey)
        val row = entity("clip.mp4", mediaType = "video").copy(id = 81, width = 0, height = 0)
        val stored = File(context.filesDir, "media/${row.encryptedName}")
        val chunk = 1024 * 1024
        for (length in listOf(133 * 1024, chunk, 2 * chunk + 23)) {
            val bytes = kotlin.random.Random(length).nextBytes(length)
            stored.writeBytes(crypto.encryptBytes(bytes))

            val stream = repo.prepareVideoSource(row) as com.pictag.app.data.PlaybackVideoSource.StreamingPtG3
            stream.crypto.openMediaDataSource(stream.file).use { source ->
                assertEquals(length.toLong(), source.size)
                val buffer = ByteArray(4130)
                for (offset in listOf(length - 12, 0, length / 2, minOf(length, chunk) - 11)) {
                    val count = source.readAt(offset.toLong(), buffer, 17, 4096)
                    assertEquals(minOf(4096, length - offset), count)
                    assertTrue(bytes.copyOfRange(offset, offset + count).contentEquals(buffer.copyOfRange(17, 17 + count)))
                }
                assertEquals(-1, source.readAt(length.toLong(), buffer, 0, 8))
            }
            val first = checkNotNull(repo.openVideoDescriptor(row))
            checkNotNull(repo.openVideoDescriptor(row)).use { second ->
                first.close()
                assertEquals(length.toLong(), second.length)
                java.io.FileInputStream(second.descriptor).use { assertTrue(bytes.contentEquals(it.readBytes())) }
            }
            assertTrue(context.cacheDir.listFiles().orEmpty().none { it.name.startsWith("video_81.") })
            assertTrue(bytes.contentEquals(crypto.decryptBytes(stored.readBytes())))
        }
        val legacy = kotlin.random.Random(7).nextBytes(8192)
        stored.writeBytes("PTG1".toByteArray() + crypto.encrypt(legacy))
        (repo.prepareVideoSource(row) as com.pictag.app.data.PlaybackVideoSource.TempFile).use { opened ->
            java.io.FileInputStream(opened.descriptor).use { assertTrue(legacy.contentEquals(it.readBytes())) }
        }
        stored.writeBytes(crypto.encryptBytes(legacy).copyOf(100))
        assertTrue(runCatching { repo.openVideoDescriptor(row) }.isFailure)
        assertTrue(context.cacheDir.listFiles().orEmpty().none { it.name.startsWith("video_81.") })
    }

    @Test
    fun videoReadFailureIsReportedSeparatelyFromAnUnsupportedFormat() {
        val io = com.pictag.app.ui.videoErrorMessage(1, android.media.MediaPlayer.MEDIA_ERROR_IO)
        assertTrue("读取" in io && "不支持" !in io)
        val unsupported = com.pictag.app.ui.videoErrorMessage(1, android.media.MediaPlayer.MEDIA_ERROR_UNSUPPORTED)
        assertTrue("不支持" in unsupported)
    }

    @Test
    fun videoSegmentsRequeueBehindShortTasksAndRestoreWithoutSpendingRetryBudget() = runBlocking {
        val heads = StudentHeads(floatArrayOf(0.6f), emptyMap(), floatArrayOf(0.4f), floatArrayOf(),
            3.5f, floatArrayOf(0.8f), floatArrayOf(0.7f))
        val segment = VideoCheckpoint(
            3, listOf(0L, 1000L, 2000L), 2, listOf(1000000L), true, false,
            intArrayOf(1, 2), mapOf("sample" to 2), mapOf("sample" to TimedConcept("sample", 1000, 0.96f)),
            1000000L, 2.1f, heads,
            countSamples = listOf(TimedConcept("solo", 1000L, 0.9f)),
            frameTimes = (0L..9L).map { it * 1000000L },
            sceneVectors = SceneVectors().apply { add(1000L, FloatArray(768) { 1f }) }.encode(),
            previousSignatures = listOf(IntArray(64) { 255 - it }),
        )
        val dao = repo.tagJobs
        val job = repo.tagJob("test-video", TaggingOptions(), "import")
        dao.insert(job)
        dao.enqueue(listOf(TagJobItemRow(job.id, 1, "v1"), TagJobItemRow(job.id, 2, "v1")))
        val now = System.currentTimeMillis()
        val bytes = segment.encode("model", 600000, 8)
        assertEquals(1, dao.claim(job.id, 1, "v1", "first", now))
        assertEquals(0, dao.yieldVideo(job.id, 1, "expired", bytes, now))
        assertEquals(1, dao.yieldVideo(job.id, 1, "first", bytes, now))
        assertEquals(listOf(2L, 1L), dao.nextBatch(job.id, 2, now))
        assertEquals(0, dao.items(job.id).first().attempt)
        assertEquals(1, dao.claim(job.id, 1, "v1", "second", now))
        val saved = dao.checkpoint(job.id, 1, "second")!!
        assertNull(VideoCheckpoint.decode(saved, "wrong", 600000, 8))
        assertNull(VideoCheckpoint.decode(saved, "model", 500000, 8))
        assertNull(VideoCheckpoint.decode(saved.copyOf(12), "model", 600000, 8))
        val progress = VideoCheckpoint.decode(saved, "model", 600000, 8)!!
        assertEquals(3, progress.nextFrame)
        assertTrue(segment.previousSignatures.single().contentEquals(progress.previousSignatures.single()))
        assertTrue(segment.sceneVectors.contentEquals(progress.sceneVectors))
        assertEquals(segment.frameTimes, progress.frameTimes)
        assertEquals(segment.countSamples, progress.countSamples)
        assertEquals(segment.sampledMs, progress.sampledMs)
        assertEquals(segment.evidence, progress.evidence)
        assertEquals(segment.positiveTimesUs, progress.positiveTimesUs)
        assertTrue(heads.visual.contentEquals(progress.bestHeads!!.visual))
        assertEquals(1, dao.settle(job.id, 1, "second", "done", now))
        assertNull(dao.items(job.id).first().videoCheckpoint)
    }

    @Test
    fun durableQueueSettlesWrittenItemsAndReclaimsAnInterruptedLease() = runBlocking {
        val first = createTempPng("job_first.png", 0xFF123456.toInt())
        val second = createTempPng("job_second.png", 0xFF654321.toInt())
        try {
            val job = repo.tagJob("fixture-run", TaggingOptions(maxTags = 147), "import")
            repo.tagJobs.insert(job)
            val imported = repo.importUris(listOf(Uri.fromFile(first), Uri.fromFile(second)), taggingJob = job) {}
            assertEquals(2, imported.imported)
            val rows = repo.tagJobs.items(job.id)
            assertEquals(2, rows.size)
            val now = System.currentTimeMillis()
            val complete = rows.first()
            val pending = rows.last()
            assertEquals(1, repo.tagJobs.claim(job.id, complete.mediaId, complete.contentRevision, "before", now))
            assertEquals(1, repo.tagJobs.settle(job.id, complete.mediaId, "before", "done", now))
            assertEquals(1, repo.tagJobs.claim(job.id, pending.mediaId, pending.contentRevision, "before", now))
            assertEquals(0, repo.tagJobs.claim(job.id, pending.mediaId, pending.contentRevision, "duplicate", now))
            repo.tagJobs.release(job.id)
            assertEquals(listOf("done", "pending"), repo.tagJobs.items(job.id).map { it.state })
            assertEquals(0, repo.tagJobs.settle(job.id, pending.mediaId, "before", "done", now))
            assertEquals(147, repo.importTaggingJournal.decodeFromDatabase(repo.tagJobs.openJobs().single().options).maxTags)
        } finally {
            first.delete()
            second.delete()
        }
    }

    @Test
    fun importTaggingLeavesPreparingAndCompletesTheFrozenProgress() = runBlocking {
        val sample = createTempPng("import_progress.png", 0xFF334455.toInt())
        try {
            val imported = repo.importUris(listOf(Uri.fromFile(sample))) {}
            val session = TaggingSession.create(dynamicTotal = true)
            session.discover(1)
            session.freezeTotal(1)
            val snapshots = mutableListOf<com.pictag.app.data.TaggingSessionSnapshot>()
            repo.tagImported(imported.importedIds, session = session) { snapshots += session.snapshot() }
            assertTrue(snapshots.any { it.phase == TaggingPhase.RUNNING && it.completed == 0 })
            assertEquals(1, snapshots.last().completed)
            // All items have settled, but the service must still drain and close its job.
            assertEquals(0.99f, snapshots.last().fraction!!, 0.0001f)
            session.setPhase(TaggingPhase.COMPLETED)
            assertEquals(1f, session.snapshot().fraction!!, 0.0001f)
        } finally {
            sample.delete()
        }
    }

    @Test
    fun removedTagIsSuppressedAndNotRestoredByRetag() = runBlocking {
        val sample = createTempPng("suppress_item.png", 0xFF2266AA.toInt())
        try {
            repo.importPlainFile(sample, "wolf.png", "image/png", 1000L)
            val id = db.mediaDao().allOnce().first().id
            tagger.nextResult = TaggingResult(
                tags = listOf("兽人", "白丝", "项圈"),
                isR18 = true,
                tagConfidences = mapOf("兽人" to 0.93f, "白丝" to 0.71f, "项圈" to 0.66f),
            )

            // First pass: nothing is suppressed yet, the model's answer is stored as-is.
            val first = repo.tagPending(TaggingOptions()) {}
            assertEquals(1, first.tagged)
            assertEquals(0, first.failed)
            val tagged = db.mediaDao().get(id)!!
            assertEquals("done", tagged.tagStatus)
            assertEquals(listOf("兽人", "白丝", "项圈"), tagged.tagList())
            assertTrue(tagged.isR18)
            assertTrue(tagged.suppressedTagList().isEmpty())

            // Removing the wrong tag from this item records it as suppressed.
            repo.toggleTag(id, "白丝")
            val removed = db.mediaDao().get(id)!!
            assertEquals(listOf("兽人", "项圈"), removed.tagList())
            assertEquals(listOf("白丝"), removed.suppressedTagList())

            // "重打标": the reset clears tags but must keep the suppression list.
            repo.resetTagging(listOf(id))
            val reset = db.mediaDao().get(id)!!
            assertEquals("pending", reset.tagStatus)
            assertTrue(reset.tagList().isEmpty())
            assertEquals(listOf("白丝"), reset.suppressedTagList())

            // The model still proposes 白丝; the repository must not bring it back.
            val second = repo.tagPending(TaggingOptions()) {}
            assertEquals(1, second.tagged)
            assertEquals(2, tagger.imageCalls)
            val retagged = db.mediaDao().get(id)!!
            assertEquals(listOf("兽人", "项圈"), retagged.tagList())
            assertEquals(listOf("白丝"), retagged.suppressedTagList())
            val counts = repo.tagCounts.first()
            assertNull(counts["白丝"])
            assertEquals(1, counts["兽人"])
            assertEquals(1, counts["项圈"])

            // Bulk removal also appends to the suppression list so retag will keep it excluded.
            repo.bulkTag(listOf(id), "眼镜", add = false)
            assertEquals(setOf("白丝", "眼镜"), db.mediaDao().get(id)!!.suppressedTagList().toSet())
            repo.resetTagging(listOf(id))
            repo.tagPending(TaggingOptions()) {}
            val filtered = db.mediaDao().get(id)!!
            assertFalse(filtered.needsReview)
            assertEquals(listOf("兽人", "项圈"), filtered.tagList())

            // The whole-library reset keeps suppressions too.
            repo.resetTagging()
            assertEquals(
                setOf("白丝", "眼镜"),
                db.mediaDao().get(id)!!.suppressedTagList().toSet(),
            )

            // Adding the tag back by hand lifts the suppression, so a later retag may keep it.
            repo.toggleTag(id, "白丝")
            val readded = db.mediaDao().get(id)!!
            assertTrue("白丝" in readded.tagList())
            assertEquals(listOf("眼镜"), readded.suppressedTagList())
            repo.resetTagging(listOf(id))
            repo.tagPending(TaggingOptions()) {}
            assertEquals(listOf("兽人", "白丝", "项圈"), db.mediaDao().get(id)!!.tagList())

            // Accepting a suggestion / bulk-adding lifts the suppression as well.
            repo.bulkTag(listOf(id), "眼镜", add = true)
            val bulkAdded = db.mediaDao().get(id)!!
            assertTrue("眼镜" in bulkAdded.tagList())
            assertTrue(bulkAdded.suppressedTagList().isEmpty())
        } finally {
            sample.delete()
        }
    }

    @Test
    fun coldJtpScoresUseTheBundledVocabularyBeforeAnyBackfill() {
        val words = context.assets.open("models/pictag_v322_jtp_tags.json").bufferedReader().use {
            org.json.JSONObject(it.readText()).getJSONArray("tags")
        }
        val needed = com.pictag.app.data.TagCatalog.load(context).jtpScoreNames()
        val index = (0 until words.length()).first { words.getJSONArray(it).getString(0) in needed }
        val name = words.getJSONArray(index).getString(0)
        val scores = FloatArray(words.length()).also { it[index] = 0.91f }
        assertEquals(0.91f, tagger.buildJtpScoreMap(scores).getValue(name), 0.0001f)
        assertTrue(tagger.buildJtpScoreMap(FloatArray(0)).isEmpty())
    }

    @Test
    fun specificActionsSurviveAppearanceHeavyTagLimits() = runBlocking {
        val png = createTempPng("specific.png", 0xff224466.toInt())
        repo.importPlainFile(png, png.name, "image/png", 0L)
        val id = db.mediaDao().allOnce().single().id
        val scores = mapOf("外观一" to 0.98f, "外观二" to 0.94f, "玩乳头" to 0.80f, "捏乳头" to 0.65f)
        tagger.nextResult = TaggingResult(
            tags = scores.keys.toList(), tagConfidences = scores,
            concepts = mapOf("nipple_tweak" to 0.65f, "nipple_play" to 0.80f), isR18 = false,
        )
        repo.queueRetagging(listOf(id))
        assertEquals(1, repo.tagImported(listOf(id), TaggingOptions(automaticTagLimit = 2)).tagged)
        assertEquals(setOf("外观一", "捏乳头"), db.mediaDao().get(id)!!.tagList().toSet())
        assertTrue(db.mediaConceptDao().read(id).any { it.conceptId == "nipple_tweak" })
    }

    @Test
    fun limitsApplyAfterSuppressionAndAreSavedWithTheJob() = runBlocking {
        val png = createTempPng("limits.png", 0xff224466.toInt())
        repo.importPlainFile(png, png.name, "image/png", 0L)
        val id = db.mediaDao().allOnce().single().id
        repo.toggleTag(id, "手工")
        repo.bulkTag(listOf(id), "屏蔽", false)
        repo.setR18(id, true)
        val labels = (1..147).map { "自动$it" }
        tagger.nextResult = TaggingResult(
            tags = listOf("手工", "屏蔽") + labels.reversed() + labels,
            tagConfidences = labels.withIndex().associate { it.value to 1f - it.index * 0.001f },
            isR18 = false,
        )
        for (limit in listOf(1, 26, 34, 0)) {
            val options = TaggingOptions(automaticTagLimit = limit)
            val saved = repo.importTaggingJournal.encodeForDatabase(options)
            val restored = repo.importTaggingJournal.decodeFromDatabase(saved)
            assertEquals(options, restored)
            repo.queueRetagging(listOf(id))
            assertEquals(1, repo.tagImported(listOf(id), restored).tagged)
            val expected = setOf("手工") + labels.take(if (limit == 0) labels.size else limit)
            val stored = db.mediaDao().get(id)!!
            assertEquals(expected, stored.tagList().toSet())
            assertEquals(expected, db.mediaDao().getMediaTags(id).map { it.tag }.toSet())
            assertEquals(expected, db.mediaConceptDao().read(id).map { it.displayName }.toSet())
            assertTrue(stored.isR18)
            assertTrue("屏蔽" in stored.suppressedTagList())
        }
    }

    @Test
    fun retagWithEverythingSuppressedCompletesWithoutTags() = runBlocking {
        val sample = createTempPng("suppress_all.png", 0xFF884422.toInt())
        try {
            repo.importPlainFile(sample, "plain.png", "image/png", 1000L)
            val id = db.mediaDao().allOnce().first().id
            db.mediaDao().setSuppressedTags(id, tagsToJson(listOf("单人")))
            tagger.nextResult = TaggingResult(
                tags = listOf("单人"),
                isR18 = false,
                tagConfidences = mapOf("单人" to 0.9f),
            )

            val summary = repo.tagPending(TaggingOptions()) {}
            assertEquals(1, summary.tagged)
            val result = db.mediaDao().get(id)!!
            assertEquals("done", result.tagStatus)
            assertTrue(result.tagList().isEmpty())
            assertFalse(result.needsReview)
            assertTrue(repo.tagCounts.first().isEmpty())
        } finally {
            sample.delete()
        }
    }

    @Test
    fun importTriggeredTaggingNeverSweepsOlderUntaggedRows() = runBlocking {
        val dao = db.mediaDao()
        // 预置 12 张“老图”：tagStatus 仍是 pending。
        // 这是 aiPipelineVersion=旧值 的等价（也是更狠）的构造——老图连“未打标”都成立，
        // 导入链路依然不许把它们带进队列。
        val oldIds = (1..12).map { idx ->
            dao.insert(entity("legacy_$idx.png", tagStatus = "pending"))
        }
        val sampleA = createTempPng("import_new_a.png", 0xFFAA3366.toInt())
        val sampleB = createTempPng("import_new_b.png", 0xFF3366AA.toInt())
        try {
            val imported = repo.importUris(
                listOf(Uri.fromFile(sampleA), Uri.fromFile(sampleB)),
                TaggingOptions(storageMode = ImportStorageMode.COPY_ENCRYPTED),
            ) {}
            assertEquals(2, imported.imported)
            assertEquals(2, imported.importedIds.size)

            tagger.nextResult = TaggingResult(tags = listOf("新导入"), isR18 = false)
            val summary = repo.tagImported(imported.importedIds, TaggingOptions()) {}

            assertEquals("入队集合必须精确等于本次导入的 2 张", 2, summary.enqueuedIds.size)
            assertEquals(imported.importedIds.toSet(), summary.enqueuedIds.toSet())
            assertTrue(
                "任何老图 id 都不允许出现在入队集合里",
                oldIds.none { it in summary.enqueuedIds },
            )
            assertEquals(2, summary.tagged)
            assertEquals("只应该跑 2 次模型", 2, tagger.imageCalls)
            oldIds.forEach { id ->
                val row = dao.get(id)!!
                assertEquals("老图必须原封不动", "pending", row.tagStatus)
                assertTrue(row.tagList().isEmpty())
            }
        } finally {
            sampleA.delete()
            sampleB.delete()
        }
    }

    @Test
    fun importedTaggingQueueIsExactlyNewIdsIntersectedWithUntagged() = runBlocking {
        val sample = createTempPng("import_intersection.png", 0xFF4477AA.toInt())
        try {
            val imported = repo.importUris(
                listOf(Uri.fromFile(sample)),
                TaggingOptions(storageMode = ImportStorageMode.COPY_ENCRYPTED),
            ) {}
            val id = imported.importedIds.single()

            tagger.nextResult = TaggingResult(tags = listOf("一次"), isR18 = false)
            val first = repo.tagImported(imported.importedIds, TaggingOptions()) {}
            assertEquals(listOf(id), first.enqueuedIds)
            assertEquals(1, first.tagged)

            // 已打标的条目不再满足“未打标”，第二次导入同一批 id 必须入队 0 张。
            val second = repo.tagImported(imported.importedIds, TaggingOptions()) {}
            assertTrue("已完成条目不得再次入队", second.enqueuedIds.isEmpty())
            assertEquals(0, second.tagged)
            assertEquals(1, tagger.imageCalls)
        } finally {
            sample.delete()
        }
    }

    @Test
    fun explicitLibraryWideTaggingStillPicksUpEveryPendingRow() = runBlocking {
        val colors = listOf(0xFF112233.toInt(), 0xFF445566.toInt(), 0xFF778899.toInt())
        val samples = colors.mapIndexed { idx, color -> createTempPng("library_$idx.png", color) }
        try {
            val imported = repo.importUris(
                samples.map { Uri.fromFile(it) },
                TaggingOptions(storageMode = ImportStorageMode.COPY_ENCRYPTED),
            ) {}
            assertEquals(3, imported.imported)
            tagger.nextResult = TaggingResult(tags = listOf("全库"), isR18 = false)

            // 用户显式触发（targetIds = null）仍然覆盖全库未打标项，这条路径不能被 #21 误伤。
            val summary = repo.tagPending(TaggingOptions()) {}
            assertEquals(3, summary.enqueuedIds.size)
            assertEquals(imported.importedIds.toSet(), summary.enqueuedIds.toSet())
            assertEquals(3, summary.tagged)
        } finally {
            samples.forEach { it.delete() }
        }
    }

    @Test
    fun vaultStatsCountActiveItemsOnly() = runBlocking {
        assertEquals(VaultStats(), repo.vaultStats.first())

        val dao = db.mediaDao()
        dao.insert(entity("a.png", sizeBytes = 1_000L, tagStatus = "done", favorite = true))
        dao.insert(entity("b.png", sizeBytes = 2_000L, tagStatus = "pending"))
        dao.insert(entity("c.png", sizeBytes = 4_000L, tagStatus = "error"))
        dao.insert(entity("d.png", sizeBytes = 8_000L, tagStatus = "done"))
        dao.insert(entity("e.mp4", mediaType = "video", sizeBytes = 16_000L, tagStatus = "done", favorite = true))
        val trashedId = dao.insert(
            entity("trashed.png", sizeBytes = 32_000L, tagStatus = "done", favorite = true),
        )
        dao.moveToTrash(listOf(trashedId), 9_999L)

        assertEquals(
            VaultStats(
                totalCount = 5,
                imageCount = 4,
                videoCount = 1,
                taggedCount = 3,
                pendingCount = 1,
                favoriteCount = 2,
                totalBytes = 31_000L,
                failedCount = 1,
            ),
            repo.vaultStats.first(),
        )

        // Restoring from the trash brings the item back into every counter.
        dao.restoreFromTrash(listOf(trashedId))
        val restored = repo.vaultStats.first()
        assertEquals(6, restored.totalCount)
        assertEquals(5, restored.imageCount)
        assertEquals(4, restored.taggedCount)
        assertEquals(3, restored.favoriteCount)
        assertEquals(63_000L, restored.totalBytes)
    }

    @Test
    fun albumCreateRenameToggleAndTrashLifecycle() = runBlocking {
        val sample = createTempPng("album_item.png", 0xFFAA4422.toInt())
        try {
            repo.importPlainFile(sample, "a.png", "image/png", 1000L)
            val mediaId = db.mediaDao().allOnce().first().id

            repo.createAlbum("精选")
            repo.createAlbum("精选") // duplicate ignored
            val albums1 = repo.albums.first()
            assertEquals(1, albums1.size)
            val albumId = albums1.first().album.id

            repo.toggleAlbumItem(albumId, mediaId)
            assertEquals(listOf(mediaId), repo.albums.first().first().items.map { it.id })

            assertTrue(repo.renameAlbum(albumId, "新精选"))
            assertEquals("新精选", repo.albums.first().first().album.name)
            assertTrue(db.mediaDao().get(mediaId)!!.collectionsUpdatedAt > 0L)

            repo.moveToTrash(listOf(mediaId))
            assertEquals(0, db.mediaDao().allOnce().size)
            assertEquals(1, db.mediaDao().observeTrash().first().size)

            repo.restoreFromTrash(listOf(mediaId))
            assertEquals(1, db.mediaDao().allOnce().size)

            val encFile = File(context.filesDir, "media/${db.mediaDao().get(mediaId)!!.encryptedName}")
            assertTrue(encFile.exists())
            repo.permanentlyDelete(listOf(mediaId))
            assertNull(db.mediaDao().get(mediaId))
            assertFalse(encFile.exists())
        } finally {
            sample.delete()
        }
    }

    @Test
    fun importUrisSkipsDuplicatesAndSupportsExternalLinkAndWebpCompression() = runBlocking {
        val sample = createTempPng("dup_webp_sample.png", 0xFF5588BB.toInt())
        val externalSample = createTempPng("external_link_sample.png", 0xFF9944AA.toInt())
        try {
            val uri1 = Uri.fromFile(sample)
            val first = repo.importUris(
                listOf(uri1),
                TaggingOptions(
                    storageMode = ImportStorageMode.COPY_ENCRYPTED,
                    compressImages = true,
                ),
            ) {}
            assertEquals(1, first.imported)
            assertEquals(0, first.failed)
            assertEquals(0, first.skippedDuplicates)

            // Importing identical file bytes again must skip automatically.
            val dup = repo.importUris(
                listOf(uri1),
                TaggingOptions(storageMode = ImportStorageMode.COPY_ENCRYPTED),
            ) {}
            assertEquals(0, dup.imported)
            assertEquals(1, dup.skippedDuplicates)
            assertEquals(1, db.mediaDao().allOnce().size)

            // Moving to trash then re-importing restores the trashed entry rather than duplicating it.
            val insertedId = db.mediaDao().allOnce().first().id
            repo.moveToTrash(listOf(insertedId))
            assertEquals(0, db.mediaDao().allOnce().size)
            val restored = repo.importUris(listOf(uri1)) {}
            assertEquals(1, restored.imported)
            assertEquals(0, restored.skippedDuplicates)
            assertEquals(1, db.mediaDao().allOnce().size)

            // Zero-copy external link mode keeps encryptedName empty and leaves original intact on delete.
            val extUri = Uri.fromFile(externalSample)
            val extResult = repo.importUris(
                listOf(extUri),
                TaggingOptions(storageMode = ImportStorageMode.LINK_EXTERNAL),
            ) {}
            assertEquals(1, extResult.imported)
            val extRow = db.mediaDao().allOnce().first { it.id != insertedId }
            assertTrue(extRow.isExternalLink)
            assertEquals("", extRow.encryptedName)
            assertEquals(extUri.toString(), extRow.sourceUri)

            repo.permanentlyDelete(listOf(extRow.id))
            assertTrue("External source file must never be deleted", externalSample.exists())
            assertTrue("Media directory must remain intact", File(context.filesDir, "media").exists())
        } finally {
            sample.delete()
            externalSample.delete()
        }
    }

    @Test
    fun movingTrashedExternalMediaReplacesItsBackingBeforeOfferingSourceDeletion() = runBlocking {
        val sample = createTempPng("trash_link_move.png", 0xFF224488.toInt())
        try {
            val uri = Uri.fromFile(sample)
            val original = sample.readBytes()
            val linked = repo.importUris(listOf(uri), TaggingOptions(storageMode = ImportStorageMode.LINK_EXTERNAL)) {}
            val id = linked.importedIds.single()
            assertTrue(linked.safeToDeleteUris.isEmpty())
            repo.toggleTag(id, "手工标签")
            repo.moveToTrash(id)

            val moved = repo.importUris(
                listOf(uri),
                TaggingOptions(storageMode = ImportStorageMode.MOVE_ENCRYPTED, compressImages = false),
            ) {}
            assertEquals(0, moved.failed)
            assertEquals(listOf(uri), moved.safeToDeleteUris)
            assertEquals(listOf(id), moved.importedIds)
            val restored = db.mediaDao().allOnce().single()
            assertFalse(restored.isExternalLink)
            assertEquals(listOf("手工标签"), restored.tagList())
            assertTrue(sample.delete())
            val decoded = ByteArrayOutputStream()
            val crypto = CryptoManager(context, masterKeyOverride = masterKey)
            File(context.filesDir, "media/${restored.encryptedName}").inputStream().use {
                crypto.decrypt(it, decoded)
            }
            assertTrue(decoded.toByteArray().contentEquals(original))
        } finally {
            sample.delete()
        }
    }

    @Test
    fun selectedRetagKeepsOldEditsOnFailureAndRetriesOnlyFailedMedia() = runBlocking {
        val selected = createTempPng("retag_selected.png", 0xFF442211.toInt())
        val waiting = createTempPng("retag_waiting.png", 0xFF440055.toInt())
        try {
            val first = repo.importUris(listOf(Uri.fromFile(selected))) {}
            val id = first.importedIds.single()
            tagger.nextResult = TaggingResult(tags = listOf("旧模型", "屏蔽词"), isR18 = true)
            repo.tagPending(targetIds = setOf(id)) {}
            repo.toggleTag(id, "手工词")
            repo.toggleTag(id, "屏蔽词")
            repo.setR18(id, false)
            val second = repo.importUris(listOf(Uri.fromFile(waiting))) {}
            val otherId = second.importedIds.single()

            repo.queueRetagging(listOf(id))
            tagger.failNext = true
            val failure = repo.tagPending(targetIds = setOf(id)) {}
            assertEquals(1, failure.failed)
            assertEquals("retag_error", db.mediaDao().get(id)!!.tagStatus)
            assertEquals(setOf("旧模型", "手工词"), db.mediaDao().get(id)!!.tagList().toSet())
            assertFalse(db.mediaDao().get(id)!!.isR18)
            assertEquals("pending", db.mediaDao().get(otherId)!!.tagStatus)

            tagger.nextResult = TaggingResult(tags = listOf("新模型", "屏蔽词"), isR18 = true)
            val retried = repo.tagPending(retryFailed = true) {}
            assertEquals(1, retried.tagged)
            val tagged = db.mediaDao().get(id)!!
            assertEquals(setOf("新模型", "手工词"), tagged.tagList().toSet())
            assertEquals(listOf("屏蔽词"), tagged.suppressedTagList())
            assertFalse(tagged.isR18)
            assertEquals("pending", db.mediaDao().get(otherId)!!.tagStatus)
        } finally {
            selected.delete()
            waiting.delete()
        }
    }

    @Test
    fun modelFailureStreakFollowsTheSessionAcrossBatches() {
        val session = TaggingSession.create(dynamicTotal = true)
        repeat(5) { session.recordFailure("model") }
        session.finishRecognitionBatch()
        repeat(3) { session.recordFailure("model") }
        assertEquals(8, session.failureStreak)
        assertEquals(1, session.recordFailure("timeout"))
        assertEquals(0, session.recordFailure(null))
    }

    @Test
    fun hotfix9ColdEngineAndCompatibleTiersRespectExistingIndex() = runBlocking {
        val dao = db.mediaDao()
        val id = dao.insert(entity("cold.jpg"))
        val vector = FloatArray(768).apply { this[1] = 1f }
        tagger.queryVector = vector
        val full = com.pictag.app.data.AiEngineRegistry.ID_FORTUNA_V1
        val lite = com.pictag.app.data.AiEngineRegistry.ID_MATTO_V21
        dao.upsertAiFeature(MediaAiFeatureEntity(mediaId = id, siglipVec = AiFeatureCodec.encodeFloat16Vector(vector),
            visualEngineId = full))
        repo.selectSearchEngine(lite)
        assertEquals(0, repo.semanticSearch("frostylandscape", MediaFilterState()).semanticCount)
        repo.selectSearchEngine(com.pictag.app.data.AiEngineRegistry.ID_MATTO_V1)
        assertEquals(1, repo.semanticSearch("frostylandscape", MediaFilterState()).semanticCount)
        assertEquals(full, dao.getAiFeature(id)?.visualEngineId)
    }

    @Test
    fun hotfix9SparseBackfillLeavesExistingRatingAndTagsAlone() = runBlocking {
        val file = createTempPng("hf9", 0xff888800.toInt())
        try {
            val id = repo.importUris(listOf(Uri.fromFile(file))) {}.importedIds.single()
            tagger.nextResult = TaggingResult(tags = listOf("原始标签"), isR18 = true)
            repo.tagPending(targetIds = setOf(id)) {}
            val dao = db.mediaDao()
            val before = checkNotNull(dao.get(id))
            assertTrue(before.isR18)
            dao.upsertAiFeature(MediaAiFeatureEntity(mediaId = id,
                siglipVec = AiFeatureCodec.encodeFloat16Vector(FloatArray(768) { 0.1f }),
                dinov2Vec = AiFeatureCodec.encodeFloat16Vector(FloatArray(1024) { 0.1f }),
                stageMask = 34, visualEngineId = tagger.visualEngineId))
            val options = TaggingOptions(enableFurryJtp = true)
            val job = repo.createManualTagJob("hf9", "backfill", options, includeBackfill = true)
            assertEquals(1, repo.completeManualTagJob(job, options))
            val result = repo.backfillJobBatch(job.id, listOf(id), options, TaggingSession.create(dynamicTotal = false)) {}
            assertEquals(1, result.tagged)
            assertTrue(dao.getAiFeature(id)?.wdJtpSparse?.contentEquals(byteArrayOf(1, 2, 3)) == true)
            assertEquals(before, dao.get(id))
        } finally {
            file.delete()
        }
    }

    @Test
    fun searchFindsOnlyTheLateFrameOnceAndRejectsInvalidAndStaleVectors() = runBlocking {
        fun axis(index: Int) = FloatArray(768).apply { this[index] = 1f }
        val dao = db.mediaDao()
        val id = dao.insert(entity("sample.mp4", mediaType = "video"))
        val scenes = SceneVectors().apply {
            for (i in 0..5) add(900L * i, axis(i))
            add(4600L, axis(5))
        }
        val packed = checkNotNull(scenes.encode())
        assertEquals(SceneVectors.MAX_BYTES, packed.size)
        assertNull(SceneVectors.decode(packed, 4000L))
        assertNull(SceneVectors.decode(packed.copyOf(packed.size - 1)))
        val row = MediaAiFeatureEntity(
            mediaId = id, siglipVec = AiFeatureCodec.encodeFloat16Vector(axis(0)),
            visualEngineId = tagger.visualEngineId, sceneVectors = packed,
        )
        dao.upsertAiFeature(row)
        tagger.queryVector = axis(5)
        val result = repo.semanticSearch("scene search", MediaFilterState())
        assertEquals(1, result.semanticCount)
        assertEquals(id, result.hits.single().item.id)
        assertEquals(4500L, result.hits.single().item.semanticMatchMs)
        dao.upsertAiFeature(row.copy(sceneVectors = byteArrayOf(1, 2, 3)))
        assertTrue(repo.semanticSearch("scene search", MediaFilterState()).hits.isEmpty())
        dao.upsertAiFeature(row)
        dao.invalidateVectorsForEngineChange("different")
        assertNull(dao.getAiFeature(id)?.sceneVectors)
    }

    @Test
    fun pagedSearchRetainsAllHitsAndRespectsExplicitTagFilters() = runBlocking {
        val dao = db.mediaDao()
        val expected = (1..503).map { dao.insert(entity("sample$it.png")) }
        val rejected = dao.insert(entity("rejected.png"))
        dao.insertMediaTags((expected + rejected).map { MediaTagEntity(it, "黑丝", 0.9f, "auto") })
        dao.insertMediaTags(listOf(MediaTagEntity(rejected, "眼镜", 1f, "manual")))
        repo.backfillConcepts()
        val filters = MediaFilterState(excludedTags = listOf("眼镜"), collapseClusterStacks = true)
        val actual = mutableListOf<Long>()
        var after: com.pictag.app.data.SearchCursor? = null
        var pages = 0
        do {
            val result = repo.semanticSearch("黑色丝袜", filters, after = after)
            assertEquals(503, result.exactCount)
            assertTrue(result.hits.size in 1..60)
            actual += result.hits.map { it.item.id }
            after = result.next
            pages++
            assertTrue(pages <= 9)
        } while (after != null)
        assertEquals(9, pages)
        // hotfix.15: default field sort (time DESC) breaks equal takenAt ties by id DESC.
        assertEquals(expected.reversed(), actual)
        for (alias in listOf("黑絲", "黑色丝袜", "black_pantyhose")) {
            assertEquals(expected.toSet(), repo.filteredIds(filters.copy(query = alias)).toSet())
            assertEquals(expected.toSet(), repo.filteredIds(filters.copy(selectedTags = listOf(alias))).toSet())
            assertTrue(repo.filteredIds(filters.copy(excludedTags = listOf(alias))).isEmpty())
        }
    }

    @Test
    fun migrateLegacyTagTranslationsRewritesTagsWithoutCollisionAndSemanticSearchMatchesCompoundQuery() = runBlocking {
        val furrySample = createTempPng("furry_goggles.png", 0xFF44AA66.toInt())
        val oceanSample = createTempPng("ocean_sunset.png", 0xFF2288CC.toInt())
        try {
            repo.importPlainFile(furrySample, "furry_goggles.png", "image/png", 1_000L)
            repo.importPlainFile(oceanSample, "ocean_sunset.png", "image/png", 2_000L)
            val rows = db.mediaDao().allOnce().sortedBy { it.takenAt }
            val furryId = rows[0].id
            val oceanId = rows[1].id

            val legacyTags = listOf("remilia scarlet", "乳胶/胶衣靴子", "穿着衣物男性裸体女性", "胶衣/乳胶", "胶衣", "兽人", "护目镜上头", "兽人男性", "白丝")
            val legacyRefs = legacyTags.mapIndexed { idx, t ->
                MediaTagEntity(
                    mediaId = furryId,
                    tag = t,
                    confidence = 0.7f + (idx % 3) * 0.1f,
                    source = if (t == "胶衣/乳胶") "manual" else "auto",
                )
            }
            db.mediaDao().updateManualTags(
                id = furryId,
                tagsJson = tagsToJson(legacyTags),
                updatedAt = 5_000L,
                tagEntities = legacyRefs,
                lowConfidenceTagsJson = lowConfidenceTagsToJson(listOf(LowConfidenceTag("乳胶/胶衣靴子", 0.55f))),
                suppressedTagsJson = tagsToJson(listOf("remilia scarlet")),
            )
            db.mediaDao().updateManualTags(
                id = oceanId,
                tagsJson = tagsToJson(listOf("海边", "夕阳")),
                updatedAt = 5_000L,
                tagEntities = listOf(
                    MediaTagEntity(oceanId, "海边", 0.9f, "auto"),
                    MediaTagEntity(oceanId, "夕阳", 0.9f, "auto"),
                ),
            )
            db.albumDao().insertSmart(
                SmartAlbumEntity(
                    name = "旧胶衣合集",
                    filterJson = MediaFilterState(selectedTags = listOf("乳胶/胶衣靴子")).toJson(),
                    createdAt = 1_000L,
                ),
            )

            repo.migrateLegacyTagTranslationsIfNeeded(force = true)

            val updated = db.mediaDao().get(furryId)!!
            val updatedTags = updated.tagList()
            assertTrue("Should migrate character tag cleanly", "蕾米莉亚·斯卡雷特" in updatedTags)
            assertTrue("Should migrate latex boots cleanly", "乳胶靴子" in updatedTags)
            assertTrue("Should migrate clothed male nude female cleanly", "男性穿衣女性裸体" in updatedTags)
            assertTrue("Should preserve White Silk", "白丝" in updatedTags)
            assertEquals("Merged duplicate 胶衣/乳胶 + 胶衣 should appear once", 1, updatedTags.count { it == "胶衣" })
            assertEquals(listOf("蕾米莉亚·斯卡雷特"), updated.suppressedTagList())
            val refsAfter = db.mediaDao().getMediaTags(furryId)
            assertEquals("manual source must be preserved after collision merge", "manual", refsAfter.first { it.tag == "胶衣" }.source)
            val updatedSmart = db.albumDao().allSmartAlbumsOnce().first()
            assertEquals(listOf("乳胶靴子"), MediaFilterState.fromJson(updatedSmart.filterJson).selectedTags)

            val hits = repo.semanticSearch("戴护目镜的兽人", MediaFilterState()).hits
            assertTrue("Compound Chinese query must match item tagged 护目镜上头 + 兽人", hits.isNotEmpty())
            assertEquals("furry_goggles.png", hits.first().item.name)
            assertFalse("Unrelated ocean item must not rank above furry goggles", hits.first().item.name == "ocean_sunset.png")
        } finally {
            furrySample.delete()
            oceanSample.delete()
        }
    }

    @Test
    fun previewStorageSlimCountsLargePngsAndKeepsAllMergedTags() = runBlocking {
        val dao = db.mediaDao()
        dao.insert(entity("small.png", sizeBytes = 400_000L).copy(encryptedThumbName = "thumb_small.bin"))
        dao.insert(entity("huge.png", sizeBytes = 3_500_000L).copy(encryptedThumbName = "thumb_huge.bin"))
        dao.insert(entity("photo.webp", sizeBytes = 5_000_000L).copy(mimeType = "image/webp"))

        val preview = repo.previewStorageSlim()
        assertEquals(2, preview.thumbCandidates)
        assertEquals(1, preview.largePngCount)
        assertEquals(3_500_000L, preview.largePngBytes)

        val rules = (1..25).map { idx ->
            TagRule(
                id = "t$idx",
                zh = "标签$idx",
                en = "tag $idx",
                category = "通用",
                rules = emptyList(),
                threshold = 0.35f,
                excludeTags = emptyList(),
                excludeThreshold = 0.4f,
                filenameKeywords = emptyList(),
            ) to (1.0f - idx * 0.01f)
        }
        val extraRules = (26..45).map { idx ->
            TagRule(
                id = "t$idx",
                zh = "标签$idx",
                en = "tag $idx",
                category = "通用",
                rules = emptyList(),
                threshold = 0.35f,
                excludeTags = emptyList(),
                excludeThreshold = 0.4f,
                filenameKeywords = emptyList(),
            ) to (0.7f - idx * 0.01f)
        }
        assertEquals(rules.map { it.first.zh to it.second }, tagger.mergeTagPairs(rules, maxTags = 2))
        val allRules = rules + extraRules
        assertEquals(allRules.map { it.first.zh to it.second }, tagger.mergeTagPairs(allRules, maxTags = 40))
    }

    @Test
    fun importUrisSkipsUnsupportedOtherFilesAndSupportsGifPlaybackAndTempExtension() = runBlocking {
        val samplePng = createTempPng("mix_valid.png", 0xFF3377AA.toInt())
        val sampleGif = File(context.cacheDir, "mix_anim.gif").apply {
            writeBytes(
                byteArrayOf(
                    0x47, 0x49, 0x46, 0x38, 0x39, 0x61,
                    0x01, 0x00, 0x01, 0x00, 0x80.toByte(), 0x00, 0x00,
                    0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0x00, 0x00, 0x00,
                    0x21, 0xF9.toByte(), 0x04, 0x00, 0x0A, 0x00, 0x00, 0x00,
                    0x2C, 0x00, 0x00, 0x00, 0x00, 0x01, 0x00, 0x01, 0x00, 0x00,
                    0x02, 0x02, 0x44, 0x01, 0x00,
                    0x21, 0xF9.toByte(), 0x04, 0x00, 0x0A, 0x00, 0x00, 0x00,
                    0x2C, 0x00, 0x00, 0x00, 0x00, 0x01, 0x00, 0x01, 0x00, 0x00,
                    0x02, 0x02, 0x4C, 0x01, 0x00,
                    0x3B,
                ),
            )
        }
        val otherTxt = File(context.cacheDir, "readme.txt").apply {
            writeText("not a media file")
        }
        try {
            val res = repo.importUris(
                listOf(Uri.fromFile(samplePng), Uri.fromFile(sampleGif), Uri.fromFile(otherTxt)),
                TaggingOptions(storageMode = ImportStorageMode.COPY_ENCRYPTED),
            ) {}
            assertEquals(2, res.imported)
            assertEquals(1, res.skippedUnsupported)
            assertEquals(0, res.failed)

            val all = db.mediaDao().allOnce()
            assertEquals(2, all.size)
            val pngEntity = all.first { it.displayName == "mix_valid.png" }
            val gifEntity = all.first { it.displayName == "mix_anim.gif" }
            assertEquals("image/gif", gifEntity.mimeType)
            assertEquals("image", gifEntity.mediaType)

            assertNotNull(repo.loadAnimatedGifBytes(gifEntity))
            assertNull(repo.loadAnimatedGifBytes(pngEntity))


            val tagSummary = repo.tagPending(TaggingOptions()) {}
            assertEquals(2, tagSummary.tagged)
            assertTrue("Expected .gif temp extension during GIF tagging", "gif" in tagger.lastFileExtensions)
        } finally {
            samplePng.delete()
            sampleGif.delete()
            otherTxt.delete()
        }
    }

    @Test
    fun filterImageIdsExcludesVideosAndTransferAlbumItemsCopiesAndMoves() = runBlocking {
        val dao = db.mediaDao()
        val idImg1 = dao.insert(entity("p1.png", mediaType = "image"))
        val idVid = dao.insert(entity("clip.mp4", mediaType = "video"))
        val idImg2 = dao.insert(entity("p2.jpg", mediaType = "image"))

        // #16: Reading Mode image filter keeps original order while excluding videos
        val filtered = repo.filterImageIds(listOf(idImg2, idVid, idImg1))
        assertEquals(listOf(idImg2, idImg1), filtered)

        // #25: Multi-select copy and move between albums
        val srcId = repo.createAlbumWithItems("原画集", listOf(idImg1, idVid, idImg2), coverMediaId = idImg1)!!
        val dstId = repo.createAlbumWithItems("精选夹", emptyList())!!

        repo.transferAlbumItems(
            sourceAlbumId = srcId,
            targetAlbumId = dstId,
            mediaIds = listOf(idImg2),
            removeFromSource = false,
        )
        assertEquals(setOf(idImg1, idVid, idImg2), db.albumDao().mediaIdsForAlbum(srcId).toSet())
        assertEquals(setOf(idImg2), db.albumDao().mediaIdsForAlbum(dstId).toSet())

        // Moving the cover clears source coverMediaId and unlinks from source
        repo.transferAlbumItems(
            sourceAlbumId = srcId,
            targetAlbumId = dstId,
            mediaIds = listOf(idImg1),
            removeFromSource = true,
        )
        assertEquals(setOf(idVid, idImg2), db.albumDao().mediaIdsForAlbum(srcId).toSet())
        assertEquals(setOf(idImg1, idImg2), db.albumDao().mediaIdsForAlbum(dstId).toSet())
        val srcAlbumAfter = db.albumDao().allAlbumsOnce().first { it.id == srcId }
        assertNull("Moving cover item out must clear source coverMediaId", srcAlbumAfter.coverMediaId)
    }

    @Test
    fun viewHistoryDeduplicatesCapsAt50ExcludesTrashAndClears() = runBlocking {
        val dao = db.mediaDao()
        val ids = (1..55).map { idx ->
            dao.insert(entity("hist_$idx.png", mediaType = "image"))
        }
        ids.forEachIndexed { idx, id ->
            repo.recordViewHistory(id, viewedAt = 1_000L + idx)
        }

        // Revisit one of the newest items to ensure it bubbles to the top without creating duplicates.
        val revisitedId = ids[10]
        repo.recordViewHistory(revisitedId, viewedAt = 9_999L)
        val history1 = repo.observeViewHistoryWithTime(50).first()
        assertEquals(50, history1.size)
        assertEquals(revisitedId, history1.first().media.id)
        assertEquals(9_999L, history1.first().viewedAt)
        assertEquals(50, history1.map { it.media.id }.distinct().size)

        // Trashed items must not appear in observed view history.
        repo.moveToTrash(listOf(revisitedId))
        val afterTrash = repo.observeViewHistoryWithTime(50).first()
        assertFalse(afterTrash.any { it.media.id == revisitedId })

        repo.clearViewHistory()
        assertTrue(repo.observeViewHistory(50).first().isEmpty())
    }

    @Test
    fun sharedCoverIsNeverExcludedByAnotherAlbumAndFilteredStacksStayCollapsed() = runBlocking {
        val dao = db.mediaDao()
        val ids = (1..5).map { dao.insert(entity("stack$it").copy(isR18 = it != 5)) }
        val memberships = listOf(listOf(ids[0], ids[1]), listOf(ids[0], ids[2], ids[3]), listOf(ids[1], ids[2]))
        val albums = repo.createAlbumsBatch(memberships.mapIndexed { i, items ->
            BatchAlbumCreateRequest("cover$i", "cover$i", items, collapseInGallery = true)
        }).createdAlbumIds
        val covers = com.pictag.app.data.GalleryStackPlan.assign(albums.zip(memberships).toMap())
        assertEquals(3, covers.size)
        val filter = MediaFilterState(r18 = "yes", collapseClusterStacks = true,
            autoStackAlbumIds = albums.toSet(), stackCoverIds = covers.keys)
        assertEquals(covers.keys, repo.filteredIds(filter).toSet())
        assertEquals(3, repo.observeFilteredCount(filter).first())
        assertEquals(4, repo.filteredIds(filter.copy(stackCoverIds = emptySet())).size)
    }

    @Test
    fun collapseClusterStacksHidesCollapsedMembersButKeepsCoverAndNormalAlbums() = runBlocking {
        val dao = db.mediaDao()
        val c1 = dao.insert(entity("comic_01.png"))
        val c2 = dao.insert(entity("comic_02.png"))
        val c3 = dao.insert(entity("comic_03.png"))
        val n1 = dao.insert(entity("normal_01.png"))
        val n2 = dao.insert(entity("normal_02.png"))

        repo.createAlbumWithItems(
            name = "连载漫画A",
            orderedIds = listOf(c1, c2, c3),
            coverMediaId = c2,
            readMode = "manga_rtl",
            clusterKind = "manga",
            collapseInGallery = true,
        )
        repo.createAlbumWithItems(
            name = "普通收藏夹B",
            orderedIds = listOf(n1, n2),
            coverMediaId = n1,
            collapseInGallery = false,
        )

        val uncollapsed = repo.filteredIds(MediaFilterState(collapseClusterStacks = false))
        assertEquals(setOf(c1, c2, c3, n1, n2), uncollapsed.toSet())

        val collapsed = repo.filteredIds(MediaFilterState(collapseClusterStacks = true))
        assertEquals(setOf(c2, n1, n2), collapsed.toSet())
    }
}
