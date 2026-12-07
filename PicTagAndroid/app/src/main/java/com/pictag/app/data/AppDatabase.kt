package com.pictag.app.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.pictag.app.AppLogger
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import org.json.JSONArray

@Database(
    entities = [
        MediaEntity::class,
        MediaTagEntity::class,
        AlbumEntity::class,
        AlbumMediaCrossRef::class,
        SmartAlbumEntity::class,
        MediaAiFeatureEntity::class,
        ViewHistoryEntity::class,
        SeriesGroupEntity::class,
    ],
    version = 11,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun mediaDao(): MediaDao
    abstract fun albumDao(): AlbumDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE media ADD COLUMN contentHash TEXT")
                db.execSQL(
                    "ALTER TABLE media ADD COLUMN tagsUpdatedAt INTEGER NOT NULL DEFAULT 0",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_media_contentHash ON media(contentHash)",
                )
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE media ADD COLUMN trashedAt INTEGER NOT NULL DEFAULT 0",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_media_trashedAt ON media(trashedAt)",
                )
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE media ADD COLUMN needsReview INTEGER NOT NULL DEFAULT 0",
                )
                db.execSQL(
                    "ALTER TABLE media ADD COLUMN lowConfidenceTagsJson TEXT NOT NULL DEFAULT '[]'",
                )
                db.execSQL("ALTER TABLE media ADD COLUMN perceptualHash TEXT")
                db.execSQL(
                    "ALTER TABLE media ADD COLUMN collectionsUpdatedAt INTEGER NOT NULL DEFAULT 0",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_media_needsReview ON media(needsReview)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_media_perceptualHash ON media(perceptualHash)",
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS media_tag (
                        mediaId INTEGER NOT NULL,
                        tag TEXT NOT NULL,
                        confidence REAL NOT NULL DEFAULT 1.0,
                        source TEXT NOT NULL DEFAULT 'auto',
                        PRIMARY KEY(mediaId, tag),
                        FOREIGN KEY(mediaId) REFERENCES media(id) ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_media_tag_tag ON media_tag(tag)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_media_tag_mediaId ON media_tag(mediaId)",
                )
                db.query("SELECT id, tagsJson FROM media").use { cursor ->
                    val stmt = db.compileStatement(
                        "INSERT OR IGNORE INTO media_tag(mediaId, tag, confidence, source) VALUES(?, ?, 1.0, 'auto')",
                    )
                    try {
                        while (cursor.moveToNext()) {
                            val mediaId = cursor.getLong(0)
                            val json = cursor.getString(1) ?: "[]"
                            val arr = runCatching { JSONArray(json) }.getOrNull() ?: continue
                            for (i in 0 until arr.length()) {
                                val tag = arr.optString(i).trim()
                                if (tag.isNotEmpty()) {
                                    stmt.bindLong(1, mediaId)
                                    stmt.bindString(2, tag)
                                    stmt.executeInsert()
                                    stmt.clearBindings()
                                }
                            }
                        }
                    } finally {
                        stmt.close()
                    }
                }
            }
        }

        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE media ADD COLUMN suppressedTagsJson TEXT NOT NULL DEFAULT '[]'",
                )
            }
        }

        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS smart_albums (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        name TEXT NOT NULL,
                        filterJson TEXT NOT NULL,
                        createdAt INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
            }
        }

        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE media ADD COLUMN sourceUri TEXT")
            }
        }

        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE albums ADD COLUMN coverMediaId INTEGER")
                db.execSQL("ALTER TABLE albums ADD COLUMN sortMode TEXT NOT NULL DEFAULT 'natural'")
                db.execSQL("ALTER TABLE album_media ADD COLUMN addedAt INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `media_ai_features` (
                        `mediaId` INTEGER NOT NULL,
                        `siglipVec` BLOB,
                        `wdJtpSparse` BLOB,
                        `blockHash` BLOB,
                        `faceCenterX` REAL,
                        `faceCenterY` REAL,
                        `faceBoxNorm` TEXT,
                        `faceCount` INTEGER NOT NULL DEFAULT 0,
                        `aestheticScore` REAL NOT NULL DEFAULT 0.0,
                        `textRatio` REAL NOT NULL DEFAULT 0.0,
                        `stageMask` INTEGER NOT NULL DEFAULT 0,
                        `updatedAt` INTEGER NOT NULL DEFAULT 0,
                        PRIMARY KEY(`mediaId`),
                        FOREIGN KEY(`mediaId`) REFERENCES `media`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_media_ai_features_aestheticScore` " +
                        "ON `media_ai_features` (`aestheticScore`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_media_ai_features_faceCount` " +
                        "ON `media_ai_features` (`faceCount`)",
                )
                db.execSQL("ALTER TABLE `albums` ADD COLUMN `readMode` TEXT NOT NULL DEFAULT 'standard'")
                db.execSQL("ALTER TABLE `albums` ADD COLUMN `lastReadMediaId` INTEGER")
                db.execSQL("ALTER TABLE `albums` ADD COLUMN `lastReadIndex` INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `view_history` (
                        `mediaId` INTEGER NOT NULL,
                        `viewedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`mediaId`),
                        FOREIGN KEY(`mediaId`) REFERENCES `media`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_view_history_viewedAt` ON `view_history` (`viewedAt`)",
                )
                db.execSQL("ALTER TABLE `albums` ADD COLUMN `clusterKind` TEXT")
                db.execSQL("ALTER TABLE `albums` ADD COLUMN `collapseInGallery` INTEGER NOT NULL DEFAULT 0")
            }
        }

        /**
         * v10 → v11：B2 的**唯一一次**结构变更，把本轮所有 DB 需求一次性吃进来。
         *
         * 1. `albums.layoutMode` / `albums.gridColumns`：每个文件夹独立排版（互不影响）。
         * 2. `albums.collapseInGallery` 回填：老库里 `clusterKind` 有值（已确认为漫画/条漫/差分）
         *    但 `collapseInGallery` 仍是 0 的夹子全部置 1 —— 这是"主页堆叠明明有分组却不折叠"的根因。
         * 3. `media_ai_features.dinov2Vec`：DINOv2-Small 384 维视觉/差分向量列。
         * 4. 清空旧 768 维 `siglipVec` 并清掉相关 stage 位，标记为"按需重建"：
         *    新语义向量是 Chinese-CLIP 512 维，旧 768 维留在库里只会在点积时越界/降级，
         *    严禁新旧维度混算。
         * 5. `series_groups`：漫画/条漫/差分识别结果持久化，解决"每次进去重复识别"。
         */
        val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val started = android.os.SystemClock.elapsedRealtime()
                AppLogger.database("migration", "start 10->11")
                try {
                // ── 1. 每个文件夹独立排版 ────────────────────────────────
                db.execSQL("ALTER TABLE `albums` ADD COLUMN `layoutMode` TEXT NOT NULL DEFAULT 'grid'")
                db.execSQL("ALTER TABLE `albums` ADD COLUMN `gridColumns` INTEGER NOT NULL DEFAULT 0")

                // ── 2. 已确认的漫画/条漫/差分套图默认在主页堆叠 ──────────────
                db.execSQL(
                    "UPDATE `albums` SET `collapseInGallery` = 1 " +
                        "WHERE `clusterKind` IS NOT NULL AND TRIM(`clusterKind`) != ''",
                )

                // ── 3. DINOv2 384 维视觉向量列 ──────────────────────────
                db.execSQL("ALTER TABLE `media_ai_features` ADD COLUMN `dinov2Vec` BLOB")

                // ── 4. 清掉旧 768 维 SigLIP2 向量，标记按需重建 ─────────────
                // STAGE_SIGLIP=2, STAGE_SIGLIP_ATTEMPTED=8：一起清掉，否则会被当成"已尝试过"永不重算。
                db.execSQL("UPDATE `media_ai_features` SET `siglipVec` = NULL")
                db.execSQL("UPDATE `media_ai_features` SET `stageMask` = `stageMask` & ~2 & ~8")

                // ── 5. 分组识别结果持久化 ────────────────────────────────
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `series_groups` (
                        `signature` TEXT NOT NULL,
                        `clusterKind` TEXT NOT NULL,
                        `albumId` INTEGER,
                        `memberIds` TEXT NOT NULL,
                        `memberCount` INTEGER NOT NULL,
                        `suggestedName` TEXT NOT NULL DEFAULT '',
                        `reason` TEXT NOT NULL DEFAULT '',
                        `detectedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`signature`)
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_series_groups_signature` ON `series_groups` (`signature`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_series_groups_albumId` ON `series_groups` (`albumId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_series_groups_detectedAt` ON `series_groups` (`detectedAt`)")
                } catch (e: Exception) {
                    AppLogger.database("migration", "failed 10->11", e)
                    throw e
                } finally {
                    AppLogger.database("migration", "done 10->11 elapsed=${android.os.SystemClock.elapsedRealtime() - started}ms")
                }
            }
        }

        fun open(context: Context, passphrase: ByteArray): AppDatabase {
            val factory = SupportOpenHelperFactory(passphrase)
            return Room.databaseBuilder(
                context.applicationContext,
                AppDatabase::class.java,
                "pictag.db",
            )
                .openHelperFactory(factory)
                .addMigrations(
                    MIGRATION_1_2,
                    MIGRATION_2_3,
                    MIGRATION_3_4,
                    MIGRATION_4_5,
                    MIGRATION_5_6,
                    MIGRATION_6_7,
                    MIGRATION_7_8,
                    MIGRATION_8_9,
                    MIGRATION_9_10,
                    MIGRATION_10_11,
                )
                .build()
        }
    }
}
