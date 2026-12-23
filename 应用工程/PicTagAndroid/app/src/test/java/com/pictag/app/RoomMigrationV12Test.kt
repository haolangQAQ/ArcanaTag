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
 * 矩阵 T19：12 → 13 单跳迁移。
 *
 * 只允许**一条** v13 迁移（不得拆成多个同名 v12→v13），且必须：
 * - 补齐 pixelHash 六列与两个索引，旧行取默认值；
 * - 只清 JTP 两位阶段位，其他阶段位与业务数据不变；
 * - series_groups 新增稳定身份列，旧组可继续读。
 */
@RunWith(RobolectricTestRunner::class)
class RoomMigrationV12Test {

    private fun loadSchemaStatements(version: Int): List<String> {
        val stream = checkNotNull(
            javaClass.classLoader?.getResourceAsStream("com.pictag.app.data.AppDatabase/$version.json"),
        ) { "Missing exported schema $version.json on test classpath" }
        val database = JSONObject(stream.bufferedReader().use { it.readText() }).getJSONObject("database")
        val entities = database.getJSONArray("entities")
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
    fun migrate12To13AddsPixelHashAndStableGroupIdentity() = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()
        val dbName = "pictag-migration-12-13-test.db"

        createDatabaseAtVersion(context, dbName, 12) { db ->
            db.execSQL(
                """
                INSERT INTO media(
                    id, displayName, mimeType, mediaType, encryptedName, encryptedThumbName,
                    sizeBytes, width, height, durationMs, takenAt, importedAt,
                    isR18, favorite, tagsJson, tagStatus, contentHash, tagsUpdatedAt, trashedAt
                ) VALUES(
                    1, 'a.jpg', 'image/jpeg', 'image', 'a.bin', 'a.thumb',
                    2048, 800, 2400, NULL, 1000, 1000, 0, 1, '["少女"]', 'done', 'h1', 0, 0
                ),(
                    2, 'b.jpg', 'image/jpeg', 'image', 'b.bin', 'b.thumb',
                    2048, 800, 2400, NULL, 2000, 2000, 1, 0, '[]', 'done', 'h2', 0, 0
                )
                """.trimIndent(),
            )
            // 1: JTP 稀疏为空但阶段位仍标记完成（4 + 16），另带其他阶段位（2 + 8）必须保留
            db.execSQL(
                "INSERT INTO media_ai_features (mediaId, stageMask, updatedAt) VALUES " +
                    "(1, 30, 5), (2, 2, 6)",
            )
            db.execSQL(
                "INSERT INTO series_groups " +
                    "(signature, clusterKind, memberIds, memberCount, detectedAt, suggestedName, reason) " +
                    "VALUES ('sig1','VERTICAL_MANGA','1,2',2,123,'第 1 卷','同画师连续页')",
            )
        }

        val db = openMigrated(context, dbName)
        val raw = db.openHelper.writableDatabase

        // 1) 业务数据不丢
        raw.query("SELECT COUNT(*) FROM media").use { c ->
            c.moveToFirst()
            assertEquals(2, c.getInt(0))
        }
        // 2) pixelHash 六列默认值正确（旧行必须落在「待计算」，不能被当成已算）
        raw.query(
            "SELECT pixelHash, pixelHashAlgorithm, pixelHashVersion, pixelHashStatus, " +
                "pixelHashError, pixelHashSourceVersion FROM media WHERE id = 1",
        ).use { c ->
            assertTrue(c.moveToFirst())
            assertTrue("旧行没有像素哈希", c.isNull(0))
            assertEquals(0, c.getInt(1))
            assertEquals(0, c.getInt(2))
            assertEquals("待计算", 0, c.getInt(3))
            assertEquals(0, c.getInt(4))
            assertEquals(0L, c.getLong(5))
        }
        // 3) 只清 JTP 两位（4 / 16），其他阶段位保留
        raw.query("SELECT mediaId, stageMask FROM media_ai_features ORDER BY mediaId").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("JTP 位必须被清掉、其他位保留", 10, c.getInt(1))
            assertTrue(c.moveToNext())
            assertEquals("没有 JTP 位的行不受影响", 2, c.getInt(1))
        }
        // 4) 索引存在（查重与套图稳定身份都依赖它们）
        assertTrue(indexExists(raw, "media", "index_media_pixelHashVersion_pixelHash"))
        assertTrue(indexExists(raw, "media", "index_media_sourceUri"))
        assertTrue(indexExists(raw, "series_groups", "index_series_groups_stableGroupKey"))
        // 5) series_groups 新列可写，旧组保留
        raw.execSQL(
            "UPDATE series_groups SET stableGroupKey = 'k1', memberSetHash = 'm1', detectorVersion = 2 " +
                "WHERE signature = 'sig1'",
        )
        raw.query("SELECT memberCount, detectorVersion, stableGroupKey FROM series_groups").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(2, c.getInt(0))
            assertEquals(2, c.getInt(1))
            assertEquals("k1", c.getString(2))
        }
        // 6) 走 DAO 也正常：实体与表结构一致
        assertEquals(2, db.mediaDao().allOnce().size)
    }

    private fun indexExists(db: SupportSQLiteDatabase, table: String, index: String): Boolean {
        db.query("PRAGMA index_list(`$table`)").use { c ->
            val nameIndex = c.getColumnIndex("name")
            while (c.moveToNext()) {
                if (c.getString(nameIndex) == index) return true
            }
        }
        return false
    }
}
