package com.pictag.app

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.pictag.app.data.AppDatabase
import com.pictag.app.data.MediaAiFeatureEntity
import com.pictag.app.data.MediaFilterState
import com.pictag.app.data.MediaQueryBuilder
import com.pictag.app.data.SmartAlbumEntity
import com.pictag.app.data.suppressedTagList
import com.pictag.app.data.tagList
import com.pictag.app.data.tagsToJson
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class DatabaseMigrationTest {
    private fun loadSchema(version: Int): JSONObject {
        val stream = checkNotNull(
            javaClass.classLoader?.getResourceAsStream("com.pictag.app.data.AppDatabase/$version.json"),
        ) { "Missing exported schema $version.json on test classpath" }
        return JSONObject(stream.bufferedReader().use { it.readText() }).getJSONObject("database")
    }

    private fun loadSchemaStatements(version: Int): List<String> {
        val entities = loadSchema(version).getJSONArray("entities")
        val sqls = mutableListOf<String>()
        for (i in 0 until entities.length()) {
            val entity = entities.getJSONObject(i)
            val table = entity.getString("tableName")
            sqls += entity.getString("createSql").replace("\${TABLE_NAME}", table)
            val indices = entity.optJSONArray("indices") ?: continue
            for (j in 0 until indices.length()) {
                sqls += indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", table)
            }
        }
        return sqls
    }

    /** Builds an authentic database at [version] from the exported Room schema, then seeds it. */
    private fun createDatabaseAtVersion(
        context: Context,
        dbName: String,
        version: Int,
        seed: (SupportSQLiteDatabase) -> Unit,
    ) {
        context.deleteDatabase(dbName)
        val config = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(dbName)
            .callback(object : SupportSQLiteOpenHelper.Callback(version) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    loadSchemaStatements(version).forEach { db.execSQL(it) }
                }

                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            })
            .build()
        val helper = FrameworkSQLiteOpenHelperFactory().create(config)
        helper.writableDatabase.use(seed)
        helper.close()
    }

    /** Opens with the same migration chain as [AppDatabase.open]; Room validates the final schema. */
    private fun openMigrated(context: Context, dbName: String): AppDatabase =
        Room.databaseBuilder(context, AppDatabase::class.java, dbName)
            .openHelperFactory(FrameworkSQLiteOpenHelperFactory())
            .addMigrations(
                AppDatabase.MIGRATION_1_2,
                AppDatabase.MIGRATION_2_3,
                AppDatabase.MIGRATION_3_4,
                AppDatabase.MIGRATION_4_5,
                AppDatabase.MIGRATION_5_6,
                AppDatabase.MIGRATION_6_7,
                AppDatabase.MIGRATION_7_8,
                AppDatabase.MIGRATION_8_9,
                AppDatabase.MIGRATION_9_10,
                AppDatabase.MIGRATION_10_11,
                // Room 会一路升到当前版本（13），链路缺一环即整体失败。
                AppDatabase.MIGRATION_11_12,
                AppDatabase.MIGRATION_12_13,
                AppDatabase.MIGRATION_13_14,
                AppDatabase.MIGRATION_14_15,
                AppDatabase.MIGRATION_15_16,
                AppDatabase.MIGRATION_16_17,
                AppDatabase.MIGRATION_17_18,
                AppDatabase.MIGRATION_18_19,
            )
            .allowMainThreadQueries()
            .build()

    @Test
    fun migrate3To4To5BackfillsMediaTagsAndValidatesWithRoomDao() = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()
        val dbName = "pictag-migration-3-5-test.db"
        createDatabaseAtVersion(context, dbName, 3) { db ->
            db.execSQL(
                """
                INSERT INTO media(
                    id, displayName, mimeType, mediaType, encryptedName, encryptedThumbName,
                    sizeBytes, width, height, durationMs, takenAt, importedAt,
                    isR18, favorite, tagsJson, tagStatus, contentHash, tagsUpdatedAt, trashedAt
                ) VALUES(
                    1, 'sample.jpg', 'image/jpeg', 'image', 'a.bin', 'a.thumb.bin',
                    1024, 800, 600, NULL, 1000, 2000,
                    1, 1, '["白丝","单人"]', 'done', 'abc', 3000, 0
                )
                """.trimIndent(),
            )
        }

        val roomDb = openMigrated(context, dbName)
        try {
            val dao = roomDb.mediaDao()
            val migratedEntity = dao.get(1)
            assertNotNull(migratedEntity)
            // v3 -> v4 columns
            assertEquals(false, migratedEntity!!.needsReview)
            assertEquals("[]", migratedEntity.lowConfidenceTagsJson)
            assertNull(migratedEntity.perceptualHash)
            assertEquals(0L, migratedEntity.collectionsUpdatedAt)
            // v4 -> v5 column
            assertEquals("[]", migratedEntity.suppressedTagsJson)
            assertTrue(migratedEntity.suppressedTagList().isEmpty())
            // Untouched user data
            assertEquals(listOf("白丝", "单人"), migratedEntity.tagList())
            assertTrue(migratedEntity.isR18)
            assertTrue(migratedEntity.favorite)
            assertEquals("done", migratedEntity.tagStatus)

            val counts = dao.observeTagCounts().first().associate { it.tag to it.count }
            assertEquals(1, counts["白丝"])
            assertEquals(1, counts["单人"])

            val matchingIds = dao.filteredIds(
                MediaQueryBuilder.buildIdsQuery(MediaFilterState(selectedTags = listOf("白丝"))),
            )
            assertEquals(listOf(1L), matchingIds)

            val emptyIds = dao.filteredIds(
                MediaQueryBuilder.buildIdsQuery(MediaFilterState(selectedTags = listOf("不存在"))),
            )
            assertTrue(emptyIds.isEmpty())
        } finally {
            roomDb.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun migrate4To5AddsSuppressedTagsWithDefaultAndKeepsExistingRows() = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()
        val dbName = "pictag-migration-4-5-test.db"
        createDatabaseAtVersion(context, dbName, 4) { db ->
            db.execSQL(
                """
                INSERT INTO media(
                    id, displayName, mimeType, mediaType, encryptedName, encryptedThumbName,
                    sizeBytes, width, height, durationMs, takenAt, importedAt,
                    isR18, favorite, tagsJson, tagStatus, contentHash, tagsUpdatedAt, trashedAt,
                    needsReview, lowConfidenceTagsJson, perceptualHash, collectionsUpdatedAt
                ) VALUES(
                    1, 'wolf.png', 'image/png', 'image', 'w.bin', 'w.thumb.bin',
                    2048, 1200, 1600, NULL, 1000, 2000,
                    0, 1, '["兽人","项圈"]', 'done', 'hash-1', 3000, 0,
                    1, '[{"tag":"眼镜","score":0.31}]', '00ff00ff00ff00ff', 4000
                )
                """.trimIndent(),
            )
            db.execSQL(
                """
                INSERT INTO media(
                    id, displayName, mimeType, mediaType, encryptedName, encryptedThumbName,
                    sizeBytes, width, height, durationMs, takenAt, importedAt,
                    isR18, favorite, tagsJson, tagStatus, contentHash, tagsUpdatedAt, trashedAt
                ) VALUES(
                    2, 'clip.mp4', 'video/mp4', 'video', 'c.bin', NULL,
                    4096, 1920, 1080, 12000, 1500, 2500,
                    1, 0, '[]', 'pending', 'hash-2', 0, 0
                )
                """.trimIndent(),
            )
            db.execSQL("INSERT INTO media_tag(mediaId, tag, confidence, source) VALUES(1, '兽人', 0.91, 'auto')")
            db.execSQL("INSERT INTO media_tag(mediaId, tag, confidence, source) VALUES(1, '项圈', 1.0, 'manual')")
            db.execSQL("INSERT INTO albums(id, name, createdAt) VALUES(1, '精选', 5000)")
            db.execSQL("INSERT INTO album_media(albumId, mediaId) VALUES(1, 1)")
        }

        val roomDb = openMigrated(context, dbName)
        try {
            val dao = roomDb.mediaDao()
            val wolf = dao.get(1)!!
            assertEquals("[]", wolf.suppressedTagsJson)
            assertTrue(wolf.suppressedTagList().isEmpty())
            assertEquals(listOf("兽人", "项圈"), wolf.tagList())
            assertTrue(wolf.needsReview)
            assertEquals("[{\"tag\":\"眼镜\",\"score\":0.31}]", wolf.lowConfidenceTagsJson)
            assertEquals("00ff00ff00ff00ff", wolf.perceptualHash)
            assertEquals(4000L, wolf.collectionsUpdatedAt)
            assertTrue(wolf.favorite)

            val clip = dao.get(2)!!
            assertEquals("[]", clip.suppressedTagsJson)
            assertEquals("pending", clip.tagStatus)
            assertEquals(12000L, clip.durationMs)

            val counts = dao.observeTagCounts().first().associate { it.tag to it.count }
            assertEquals(mapOf("兽人" to 1, "项圈" to 1), counts)
            assertEquals(listOf("精选"), roomDb.albumDao().albumNamesForMedia(1))

            // The new column is writable through the v5 DAO and survives a tagging reset.
            dao.setSuppressedTags(1, tagsToJson(listOf("白丝")))
            dao.resetSelectedTaggingAndRefs(listOf(1L))
            val reset = dao.get(1)!!
            assertEquals(listOf("白丝"), reset.suppressedTagList())
            assertEquals("pending", reset.tagStatus)
            assertTrue(reset.tagList().isEmpty())

            val stats = dao.observeVaultStats().first()
            assertEquals(2, stats.totalCount)
            assertEquals(1, stats.imageCount)
            assertEquals(1, stats.videoCount)
            assertEquals(2048L + 4096L, stats.totalBytes)
        } finally {
            roomDb.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun exportedSchema5MatchesMigration() {
        val schema = loadSchema(5)
        assertEquals(5, schema.getInt("version"))
        val entities = schema.getJSONArray("entities")
        val media = (0 until entities.length())
            .map { entities.getJSONObject(it) }
            .first { it.getString("tableName") == "media" }
        val fields = media.getJSONArray("fields")
        val suppressed = (0 until fields.length())
            .map { fields.getJSONObject(it) }
            .firstOrNull { it.getString("columnName") == "suppressedTagsJson" }
        assertNotNull("5.json should describe suppressedTagsJson", suppressed)
        assertEquals("TEXT", suppressed!!.getString("affinity"))
        assertTrue(suppressed.getBoolean("notNull"))
        assertEquals("'[]'", suppressed.getString("defaultValue"))

        // v4 must not know the column: the migration is what introduces it.
        assertTrue(loadSchemaStatements(4).none { "suppressedTagsJson" in it })
    }

    @Test
    fun migrate5To6AddsSmartAlbumsAndValidatesSchema6() = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()
        val dbName = "pictag-migration-5-6-test.db"
        createDatabaseAtVersion(context, dbName, 5) { db ->
            db.execSQL(
                """
                INSERT INTO media(
                    id, displayName, mimeType, mediaType, encryptedName, encryptedThumbName,
                    sizeBytes, width, height, durationMs, takenAt, importedAt,
                    isR18, favorite, tagsJson, tagStatus, contentHash, tagsUpdatedAt, trashedAt,
                    needsReview, lowConfidenceTagsJson, perceptualHash, collectionsUpdatedAt, suppressedTagsJson
                ) VALUES(
                    1, 'fox.png', 'image/png', 'image', 'f.bin', 'f.thumb.bin',
                    1024, 1000, 1400, NULL, 1000, 2000,
                    0, 1, '["狐兽人"]', 'done', 'hash-fox', 3000, 0,
                    0, '[]', '1122334455667788', 4000, '["多人"]'
                )
                """.trimIndent(),
            )
            db.execSQL("INSERT INTO media_tag(mediaId, tag, confidence, source) VALUES(1, '狐兽人', 0.95, 'auto')")
        }

        val roomDb = openMigrated(context, dbName)
        try {
            val albumDao = roomDb.albumDao()
            val filter = MediaFilterState(
                selectedTags = listOf("狐兽人", "狼兽人"),
                tagMatchMode = "or",
                excludedTags = listOf("多人"),
            )
            val smartId = albumDao.insertSmart(
                SmartAlbumEntity(
                    name = "犬科精选",
                    filterJson = filter.toJson(),
                    createdAt = 5000L,
                ),
            )
            assertTrue(smartId > 0L)
            val saved = albumDao.allSmartAlbumsOnce()
            assertEquals(1, saved.size)
            assertEquals("犬科精选", saved.first().name)
            assertEquals(filter, MediaFilterState.fromJson(saved.first().filterJson))

            val matchIds = roomDb.mediaDao().filteredIds(MediaQueryBuilder.buildIdsQuery(filter))
            assertEquals(listOf(1L), matchIds)

            val schema6 = loadSchema(6)
            assertEquals(6, schema6.getInt("version"))
            val entities = schema6.getJSONArray("entities")
            val smartTable = (0 until entities.length())
                .map { entities.getJSONObject(it) }
                .firstOrNull { it.getString("tableName") == "smart_albums" }
            assertNotNull("6.json should include smart_albums", smartTable)
        } finally {
            roomDb.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun migrate6To7AddsSourceUriAndValidatesSchema7() = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()
        val dbName = "pictag-migration-6-7-test.db"
        createDatabaseAtVersion(context, dbName, 6) { db ->
            db.execSQL(
                """
                INSERT INTO media(
                    id, displayName, mimeType, mediaType, encryptedName, encryptedThumbName,
                    sizeBytes, width, height, durationMs, takenAt, importedAt,
                    isR18, favorite, tagsJson, tagStatus, contentHash, tagsUpdatedAt, trashedAt,
                    needsReview, lowConfidenceTagsJson, perceptualHash, collectionsUpdatedAt, suppressedTagsJson
                ) VALUES(
                    1, 'legacy.jpg', 'image/jpeg', 'image', 'l.bin', 'l.thumb.bin',
                    4096, 1280, 960, NULL, 1000, 2000,
                    0, 0, '["风景"]', 'done', 'hash-6-7', 3000, 0,
                    0, '[]', NULL, 0, '[]'
                )
                """.trimIndent(),
            )
        }

        val roomDb = openMigrated(context, dbName)
        try {
            val row = roomDb.mediaDao().get(1)!!
            assertNull(row.sourceUri)
            assertEquals("l.bin", row.encryptedName)
            assertEquals(listOf("风景"), row.tagList())

            val linkedId = roomDb.mediaDao().insert(
                com.pictag.app.data.MediaEntity(
                    displayName = "linked_video.mp4",
                    mimeType = "video/mp4",
                    mediaType = "video",
                    encryptedName = "",
                    encryptedThumbName = null,
                    sizeBytes = 99_000_000L,
                    width = 1920,
                    height = 1080,
                    durationMs = 60_000L,
                    takenAt = 5000L,
                    importedAt = 6000L,
                    sourceUri = "content://media/external/video/42",
                ),
            )
            val linked = roomDb.mediaDao().get(linkedId)!!
            assertEquals("content://media/external/video/42", linked.sourceUri)
            assertNotNull(roomDb.mediaDao().findBySourceUri("content://media/external/video/42"))

            val schema7 = loadSchema(7)
            assertEquals(7, schema7.getInt("version"))
            val entities = schema7.getJSONArray("entities")
            val media = (0 until entities.length())
                .map { entities.getJSONObject(it) }
                .first { it.getString("tableName") == "media" }
            val fields = media.getJSONArray("fields")
            val sourceUriField = (0 until fields.length())
                .map { fields.getJSONObject(it) }
                .firstOrNull { it.getString("columnName") == "sourceUri" }
            assertNotNull("7.json should include sourceUri column", sourceUriField)
            assertFalse("sourceUri must be nullable", sourceUriField!!.getBoolean("notNull"))
        } finally {
            roomDb.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun migrate7To8AddsAlbumCoverSortModeAndAddedAtAndValidatesSchema8() = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()
        val dbName = "pictag-migration-7-8-test.db"
        createDatabaseAtVersion(context, dbName, 7) { db ->
            db.execSQL(
                """
                INSERT INTO media(
                    id, displayName, mimeType, mediaType, encryptedName, encryptedThumbName,
                    sizeBytes, width, height, durationMs, takenAt, importedAt,
                    isR18, favorite, tagsJson, tagStatus, contentHash, tagsUpdatedAt, trashedAt,
                    needsReview, lowConfidenceTagsJson, perceptualHash, collectionsUpdatedAt, suppressedTagsJson, sourceUri
                ) VALUES(
                    1, 'chapter_p10.jpg', 'image/jpeg', 'image', 'a.bin', NULL,
                    2048, 800, 1200, NULL, 1000, 2000,
                    0, 0, '[]', 'done', 'hash-a', 3000, 0,
                    0, '[]', NULL, 0, '[]', NULL
                )
                """.trimIndent(),
            )
            db.execSQL(
                """
                INSERT INTO media(
                    id, displayName, mimeType, mediaType, encryptedName, encryptedThumbName,
                    sizeBytes, width, height, durationMs, takenAt, importedAt,
                    isR18, favorite, tagsJson, tagStatus, contentHash, tagsUpdatedAt, trashedAt,
                    needsReview, lowConfidenceTagsJson, perceptualHash, collectionsUpdatedAt, suppressedTagsJson, sourceUri
                ) VALUES(
                    2, 'chapter_p2.jpg', 'image/jpeg', 'image', 'b.bin', NULL,
                    2048, 800, 1200, NULL, 1500, 2500,
                    0, 0, '[]', 'done', 'hash-b', 3000, 0,
                    0, '[]', NULL, 0, '[]', NULL
                )
                """.trimIndent(),
            )
            db.execSQL("INSERT INTO albums(id, name, createdAt) VALUES(1, '连载漫画', 5000)")
            db.execSQL("INSERT INTO album_media(albumId, mediaId) VALUES(1, 1)")
            db.execSQL("INSERT INTO album_media(albumId, mediaId) VALUES(1, 2)")
        }

        val roomDb = openMigrated(context, dbName)
        try {
            val albumDao = roomDb.albumDao()
            val albumsWithItems = albumDao.allAlbumsWithItemsOnce()
            assertEquals(1, albumsWithItems.size)
            val row = albumsWithItems.first()
            assertNull(row.album.coverMediaId)
            assertEquals("natural", row.album.sortMode)
            assertEquals(2, row.links.size)
            assertTrue(row.links.all { it.addedAt == 0L })

            val ordered = com.pictag.app.data.sortAlbumEntities(row.items, row.links, row.album.sortMode)
            assertEquals(listOf("chapter_p2.jpg", "chapter_p10.jpg"), ordered.map { it.displayName })

            albumDao.setAlbumCover(1L, 2L)
            albumDao.setAlbumSortMode(1L, "time_desc")
            val updated = albumDao.allAlbumsOnce().first()
            assertEquals(2L, updated.coverMediaId)
            assertEquals("time_desc", updated.sortMode)

            val schema8 = loadSchema(8)
            assertEquals(8, schema8.getInt("version"))
        } finally {
            roomDb.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun migrate8To9AddsAiFeaturesAndAlbumReadingColumnsAndValidatesSchema9() = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()
        val dbName = "pictag-migration-8-9-test.db"
        createDatabaseAtVersion(context, dbName, 8) { db ->
            db.execSQL(
                """
                INSERT INTO media(
                    id, displayName, mimeType, mediaType, encryptedName, encryptedThumbName,
                    sizeBytes, width, height, durationMs, takenAt, importedAt,
                    isR18, favorite, tagsJson, tagStatus, contentHash, tagsUpdatedAt, trashedAt,
                    needsReview, lowConfidenceTagsJson, perceptualHash, collectionsUpdatedAt, suppressedTagsJson, sourceUri
                ) VALUES(
                    1, 'cover_high.webp', 'image/webp', 'image', 'a.bin', NULL,
                    4096, 1200, 1600, NULL, 1000, 2000,
                    0, 0, '[]', 'done', 'hash-a', 3000, 0,
                    0, '[]', NULL, 0, '[]', NULL
                )
                """.trimIndent(),
            )
            db.execSQL(
                """
                INSERT INTO media(
                    id, displayName, mimeType, mediaType, encryptedName, encryptedThumbName,
                    sizeBytes, width, height, durationMs, takenAt, importedAt,
                    isR18, favorite, tagsJson, tagStatus, contentHash, tagsUpdatedAt, trashedAt,
                    needsReview, lowConfidenceTagsJson, perceptualHash, collectionsUpdatedAt, suppressedTagsJson, sourceUri
                ) VALUES(
                    2, 'cover_mid.webp', 'image/webp', 'image', 'b.bin', NULL,
                    4096, 1200, 1600, NULL, 2000, 3000,
                    0, 0, '[]', 'done', 'hash-b', 3000, 0,
                    0, '[]', NULL, 0, '[]', NULL
                )
                """.trimIndent(),
            )
            db.execSQL(
                "INSERT INTO albums(id, name, createdAt, coverMediaId, sortMode) " +
                    "VALUES(1, '条漫连载', 5000, 1, 'natural')",
            )
            db.execSQL("INSERT INTO album_media(albumId, mediaId, addedAt) VALUES(1, 1, 5000)")
            db.execSQL("INSERT INTO album_media(albumId, mediaId, addedAt) VALUES(1, 2, 5100)")
        }

        val roomDb = openMigrated(context, dbName)
        try {
            val albumDao = roomDb.albumDao()
            val mediaDao = roomDb.mediaDao()
            val album = albumDao.allAlbumsOnce().first()
            assertEquals("standard", album.readMode)
            assertNull(album.lastReadMediaId)
            assertEquals(0, album.lastReadIndex)

            albumDao.setAlbumReadMode(1L, "webtoon")
            albumDao.updateAlbumReadProgress(1L, 2L, 1)
            val updatedAlbum = albumDao.allAlbumsOnce().first()
            assertEquals("webtoon", updatedAlbum.readMode)
            assertEquals(2L, updatedAlbum.lastReadMediaId)
            assertEquals(1, updatedAlbum.lastReadIndex)

            mediaDao.upsertAiFeature(
                MediaAiFeatureEntity(
                    mediaId = 1L,
                    siglipVec = byteArrayOf(1, 2, 3, 4),
                    wdJtpSparse = byteArrayOf(5, 6),
                    blockHash = byteArrayOf(7, 8),
                    faceCenterX = 0.42f,
                    faceCenterY = 0.31f,
                    faceBoxNorm = "0.30,0.18,0.54,0.44",
                    faceCount = 1,
                    aestheticScore = 8.9f,
                    textRatio = 0.12f,
                    stageMask = 7,
                    updatedAt = 9999L,
                ),
            )
            mediaDao.upsertAiFeature(
                MediaAiFeatureEntity(
                    mediaId = 2L,
                    aestheticScore = 5.2f,
                    stageMask = 1,
                    updatedAt = 9999L,
                ),
            )
            val idsByAesthetic = mediaDao.filteredIds(
                MediaQueryBuilder.buildIdsQuery(MediaFilterState(sortBy = "aesthetic", sortAsc = false)),
            )
            assertEquals(listOf(1L, 2L), idsByAesthetic)

            val missingAllStages = mediaDao.mediaMissingFeatureStage(7)
            assertEquals(listOf(2L), missingAllStages.map { it.id })

            val feature1 = mediaDao.getAiFeature(1L)
            assertNotNull(feature1)
            assertEquals(0.42f, feature1!!.faceCenterX!!, 0.001f)
            assertEquals(8.9f, feature1.aestheticScore, 0.001f)

            val schema9 = loadSchema(9)
            assertEquals(9, schema9.getInt("version"))
        } finally {
            roomDb.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun migrate9To10AddsViewHistoryAndAlbumClusterColumnsAndValidatesSchema10() = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()
        val dbName = "pictag-migration-9-10-test.db"
        createDatabaseAtVersion(context, dbName, 9) { db ->
            db.execSQL(
                """
                INSERT INTO media(
                    id, displayName, mimeType, mediaType, encryptedName, encryptedThumbName,
                    sizeBytes, width, height, durationMs, takenAt, importedAt,
                    isR18, favorite, tagsJson, tagStatus, contentHash, tagsUpdatedAt, trashedAt,
                    needsReview, lowConfidenceTagsJson, perceptualHash, collectionsUpdatedAt, suppressedTagsJson, sourceUri
                ) VALUES(
                    1, 'img_01.webp', 'image/webp', 'image', 'm1.bin', NULL,
                    2048, 800, 1200, NULL, 1000, 2000,
                    0, 0, '["兽人"]', 'done', 'hash-m1', 3000, 0,
                    0, '[]', NULL, 0, '[]', NULL
                )
                """.trimIndent(),
            )
            db.execSQL(
                "INSERT INTO albums(id, name, createdAt, coverMediaId, sortMode, readMode, lastReadMediaId, lastReadIndex) " +
                    "VALUES(1, '普通收藏夹', 5000, 1, 'natural', 'standard', NULL, 0)",
            )
            db.execSQL("INSERT INTO album_media(albumId, mediaId, addedAt) VALUES(1, 1, 5000)")
        }

        val roomDb = openMigrated(context, dbName)
        try {
            val albumDao = roomDb.albumDao()
            val mediaDao = roomDb.mediaDao()
            val album = albumDao.allAlbumsOnce().first()
            assertNull(album.clusterKind)
            assertFalse(album.collapseInGallery)

            albumDao.updateClusterMeta(1L, "VISUAL_ALT", true)
            val updatedAlbum = albumDao.allAlbumsOnce().first()
            assertEquals("VISUAL_ALT", updatedAlbum.clusterKind)
            assertTrue(updatedAlbum.collapseInGallery)

            mediaDao.recordViewHistory(1L, viewedAt = 9000L, limit = 50)
            mediaDao.recordViewHistory(1L, viewedAt = 9500L, limit = 50)
            val history = mediaDao.observeViewHistory(50).first()
            assertEquals(listOf(1L), history.map { it.id })

            // Deleting media cascades into view_history cleanly
            mediaDao.deleteById(1L)
            val afterDelete = mediaDao.observeViewHistory(50).first()
            assertTrue(afterDelete.isEmpty())

            val schema10 = loadSchema(10)
            assertEquals(10, schema10.getInt("version"))
        } finally {
            roomDb.close()
            context.deleteDatabase(dbName)
        }
    }

    /**
     * v14 → v15：`media.taggedAt`（「按打标顺序（最新优先）」）。
     *
     * 断言三件事：
     * 1. 迁移**无损**——图片本体、收藏、相册分组、标签、加密文件名全部原样保留；
     * 2. 老数据按 `tagsUpdatedAt` 回填，升级后立刻能排出有意义的顺序；
     * 3. 新写入的 `taggedAt` 能被排序 SQL 正确使用。
     */
    @Test
    fun upgrades15Through17PreserveUserChoicesAndPendingWork() = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()
        for (version in 15..17) {
            val file = "upgrade-$version-18.db"
            createDatabaseAtVersion(context, file, version) { db ->
                db.execSQL(
                    """INSERT INTO media (id,displayName,mimeType,mediaType,encryptedName,sizeBytes,width,height,
                        takenAt,importedAt,isR18,favorite,tagsJson,tagStatus,suppressedTagsJson,taggedAt)
                        VALUES (1,'item.png','image/png','image','1.bin',123,10,10,10,11,1,1,'["旧名"]','done','["屏蔽"]',12)""",
                )
                db.execSQL("INSERT INTO media_tag(mediaId,tag,confidence,source) VALUES(1,'旧名',1.0,'manual')")
                if (version >= 16) {
                    db.execSQL("INSERT INTO tag_job VALUES('job','import',X'01',0,0,1,1,'open',50)")
                    db.execSQL("INSERT INTO tag_job_item VALUES('job',1,'v','pending',NULL,1,5000,50)")
                }
            }
            val db = openMigrated(context, file)
            try {
                val item = checkNotNull(db.mediaDao().get(1L))
                assertTrue(item.favorite && item.isR18 && item.manualR18 == null && item.modelR18 == null)
                assertEquals(listOf("屏蔽"), item.suppressedTagList())
                assertEquals("manual", db.mediaDao().getMediaTags(1L).single().source)
                if (version >= 16) {
                    assertTrue(db.tagJobDao().openJobs().single().paused)
                    assertEquals(5000L, db.tagJobDao().items("job").single().retryAt)
                }
            } finally {
                db.close()
                context.deleteDatabase(file)
            }
        }
    }

    @Test
    fun migrate14To15AddsTaggedAtAndKeepsUserData() = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()
        val dbName = "pictag-migration-14-15-test.db"
        createDatabaseAtVersion(context, dbName, 14) { db ->
            db.execSQL(
                """
                INSERT INTO media(
                    id, displayName, mimeType, mediaType, encryptedName, encryptedThumbName,
                    sizeBytes, width, height, durationMs, takenAt, importedAt,
                    isR18, favorite, tagsJson, tagStatus, contentHash, tagsUpdatedAt, trashedAt,
                    needsReview, lowConfidenceTagsJson, perceptualHash, collectionsUpdatedAt,
                    suppressedTagsJson, sourceUri
                ) VALUES(
                    1, 'old_tagged.jpg', 'image/jpeg', 'image', 'e1.bin', 'e1.thumb.bin',
                    2048, 800, 1200, NULL, 1000, 2000,
                    0, 1, '["兽人","单人"]', 'done', 'hash-1', 7777, 0,
                    0, '[]', 'ph1', 0, '[]', NULL
                )
                """.trimIndent(),
            )
            db.execSQL(
                """
                INSERT INTO media(
                    id, displayName, mimeType, mediaType, encryptedName, encryptedThumbName,
                    sizeBytes, width, height, durationMs, takenAt, importedAt,
                    isR18, favorite, tagsJson, tagStatus, contentHash, tagsUpdatedAt, trashedAt,
                    needsReview, lowConfidenceTagsJson, perceptualHash, collectionsUpdatedAt,
                    suppressedTagsJson, sourceUri
                ) VALUES(
                    2, 'never_tagged.jpg', 'image/jpeg', 'image', 'e2.bin', NULL,
                    2048, 800, 1200, NULL, 1500, 2500,
                    0, 0, '[]', 'pending', 'hash-2', 0, 0,
                    0, '[]', NULL, 0, '[]', NULL
                )
                """.trimIndent(),
            )
            db.execSQL("INSERT INTO media_tag(mediaId, tag, confidence, source) VALUES(1, '兽人', 1.0, 'auto')")
            db.execSQL("INSERT INTO albums(id, name, createdAt, coverMediaId) VALUES(9, '加密相册', 5000, 1)")
            db.execSQL("INSERT INTO album_media(albumId, mediaId, addedAt) VALUES(9, 1, 5000)")
        }

        val roomDb = openMigrated(context, dbName)
        try {
            val mediaDao = roomDb.mediaDao()
            val albumDao = roomDb.albumDao()

            // 1) 无损：收藏 / 标签 / 加密文件名 / 相册分组全部还在
            val tagged = mediaDao.get(1L)
            assertNotNull(tagged)
            assertEquals("e1.bin", tagged!!.encryptedName)
            assertTrue("收藏必须保留", tagged.favorite)
            assertEquals(listOf("兽人", "单人"), tagged.tagList())
            assertEquals("done", tagged.tagStatus)
            // 2) 回填：老数据的 taggedAt 取 tagsUpdatedAt
            assertEquals(7777L, tagged.taggedAt)

            val pending = mediaDao.get(2L)
            assertEquals(0L, pending!!.taggedAt)

            val album = albumDao.allAlbumsOnce().first { it.id == 9L }
            assertEquals("加密相册", album.name)
            assertEquals(1L, album.coverMediaId)
            assertEquals(1, albumDao.allAlbumsWithItemsOnce().first().items.size)

            // 3) 新写入的 taggedAt 参与排序
            mediaDao.setTagResult(
                id = 2L,
                isR18 = false,
                tagsJson = "[]",
                updatedAt = 9000L,
                taggedAt = 9000L,
            )
            val ordered = mediaDao.filteredIds(
                MediaQueryBuilder.buildIdsQuery(MediaFilterState(sortBy = "tagged")),
            )
            assertEquals("最新打标（2）必须排在旧打标（1）前面", listOf(2L, 1L), ordered)

            val schema15 = loadSchema(15)
            assertEquals(15, schema15.getInt("version"))
        } finally {
            roomDb.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun migrate18To19AddsRatingStaleAndResetAutoRatingKeepsManualAndTags() = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()
        val dbName = "pictag-migration-18-19-test.db"
        createDatabaseAtVersion(context, dbName, 18) { db ->
            db.execSQL(
                """
                INSERT INTO media(
                    id, displayName, mimeType, mediaType, encryptedName, encryptedThumbName,
                    sizeBytes, width, height, durationMs, takenAt, importedAt,
                    isR18, favorite, tagsJson, tagStatus, contentHash, tagsUpdatedAt, trashedAt,
                    needsReview, lowConfidenceTagsJson, perceptualHash, collectionsUpdatedAt,
                    suppressedTagsJson, sourceUri, manualR18, modelR18, ratingEditedAt, ratingReview
                ) VALUES(
                    1, 'old_r18.jpg', 'image/jpeg', 'image', 'e.bin', NULL,
                    2048, 800, 1200, NULL, 1000, 2000,
                    1, 0, '["保留标签"]', 'done', 'hash-1', 7777, 0,
                    0, '[]', NULL, 0, '[]', NULL, NULL, 1, 0, 0
                )
                """.trimIndent(),
            )
            db.execSQL("INSERT INTO media_tag(mediaId, tag, confidence, source) VALUES(1, '保留标签', 1.0, 'manual')")
        }

        val roomDb = openMigrated(context, dbName)
        try {
            val dao = roomDb.mediaDao()
            val before = dao.get(1L)!!
            assertFalse("迁移默认不是陈旧状态", before.ratingStale)
            assertTrue(before.isR18)
            assertEquals(19, loadSchema(19).getInt("version"))

            dao.resetAutoRating(9000L)
            val after = dao.get(1L)!!
            assertFalse("重置自动分级后恢复全年龄", after.isR18)
            assertNull(after.modelR18)
            assertFalse(after.ratingReview)
            assertFalse(after.ratingStale)
            assertEquals("done", after.tagStatus)
            assertEquals(listOf("保留标签"), after.tagList())
        } finally {
            roomDb.close()
            context.deleteDatabase(dbName)
        }
    }
}
