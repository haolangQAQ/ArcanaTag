package com.pictag.app

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.pictag.app.data.AppDatabase
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * v10 → v11 的**唯一一次**迁移覆盖测试。
 *
 * 沿用 [DatabaseMigrationTest] 的做法：用导出的 Room schema 造一个真 v10 库，
 * 再走完整迁移链打开，让 Room 自己校验 v11 的最终结构。
 *
 * 验证：
 * 1. 带真实图片 + 收藏夹数据的旧库零崩溃升到 v11；
 * 2. 旧 768 维 SigLIP2 向量被清空、相关 stage 位被抹掉（标记按需重建）；
 * 3. 图片与收藏夹数据一条不丢，新增列/表可用。
 */
@RunWith(RobolectricTestRunner::class)
class RoomMigrationV11Test {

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
    fun migrate10To11KeepsDataClearsLegacyVectorsAndBackfillsStackFlag() = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()
        val dbName = "pictag-migration-10-11-test.db"

        createDatabaseAtVersion(context, dbName, 10) { db ->
            db.execSQL(
                """
                INSERT INTO media(
                    id, displayName, mimeType, mediaType, encryptedName, encryptedThumbName,
                    sizeBytes, width, height, durationMs, takenAt, importedAt,
                    isR18, favorite, tagsJson, tagStatus, contentHash, tagsUpdatedAt, trashedAt
                ) VALUES(
                    1, 'a.jpg', 'image/jpeg', 'image', 'a.bin', 'a.thumb',
                    2048, 800, 2400, NULL, 1000, 1000, 0, 1, '[]', 'done', 'h1', 0, 0
                ),(
                    2, 'b.jpg', 'image/jpeg', 'image', 'b.bin', 'b.thumb',
                    2048, 800, 2400, NULL, 2000, 2000, 1, 0, '[]', 'done', 'h2', 0, 0
                )
                """.trimIndent(),
            )
            db.execSQL(
                "INSERT INTO albums (id, name, createdAt, collapseInGallery, clusterKind) VALUES " +
                    "(1, '已确认的漫画夹', 1, 0, 'manga')," +
                    "(2, '普通文件夹', 2, 0, NULL)",
            )
            db.execSQL("INSERT INTO album_media (albumId, mediaId, addedAt) VALUES (1,1,1),(1,2,2)")
            db.execSQL(
                "INSERT INTO media_ai_features (mediaId, siglipVec, stageMask, updatedAt) VALUES " +
                    "(1, X'00112233', 10, 5), (2, X'44556677', 2, 6)",
            )
        }

        val db = openMigrated(context, dbName)
        val raw = db.openHelper.writableDatabase

        // 1) 图片一条不丢
        raw.query("SELECT COUNT(*) FROM media").use { c ->
            c.moveToFirst()
            assertEquals(2, c.getInt(0))
        }
        // 2) 收藏夹保留；已确认漫画/差分自动开启主页堆叠，普通文件夹不动
        raw.query("SELECT name, layoutMode, gridColumns, collapseInGallery FROM albums ORDER BY id").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("已确认的漫画夹", c.getString(0))
            assertEquals("grid", c.getString(1))
            assertEquals(0, c.getInt(2))
            assertEquals(1, c.getInt(3))
            assertTrue(c.moveToNext())
            assertEquals("普通文件夹", c.getString(0))
            assertEquals(0, c.getInt(3))
        }
        // 3) 旧 768 维向量清空 + stage 位抹掉（否则会被当成"已算过"永不重建）
        raw.query("SELECT mediaId, siglipVec, stageMask FROM media_ai_features ORDER BY mediaId").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(1, c.getInt(0))
            assertTrue("siglipVec 必须被清空", c.isNull(1))
            assertEquals(10 and 2.inv() and 8.inv(), c.getInt(2))
            assertTrue(c.moveToNext())
            assertTrue("siglipVec 必须被清空", c.isNull(1))
            assertEquals(0, c.getInt(2))
        }
        // 4) dinov2 列可写
        raw.execSQL("UPDATE media_ai_features SET dinov2Vec = X'AABB' WHERE mediaId = 1")
        raw.query("SELECT dinov2Vec FROM media_ai_features WHERE mediaId = 1").use { c ->
            c.moveToFirst()
            assertTrue("dinov2Vec 应可写", !c.isNull(0))
        }
        // 5) series_groups 表存在且可写
        raw.execSQL(
            "INSERT INTO series_groups (signature, clusterKind, memberIds, memberCount, detectedAt) " +
                "VALUES ('sig1','VERTICAL_MANGA','1,2',2,123)",
        )
        raw.query("SELECT memberCount FROM series_groups WHERE signature = 'sig1'").use { c ->
            c.moveToFirst()
            assertEquals(2, c.getInt(0))
        }
        // 6) 走 DAO 也正常：说明实体与表结构一致
        assertEquals(2, db.mediaDao().allOnce().size)
        db.close()
    }
}
