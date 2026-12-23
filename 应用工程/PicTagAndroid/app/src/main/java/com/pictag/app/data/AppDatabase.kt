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
        TagJobRow::class,
        TagJobItemRow::class,
        SeriesSnapshotRow::class,
        SeriesVerificationRow::class,
        MediaConceptRow::class,
        SeriesFeatureRow::class,
    ],
    version = 19,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun mediaDao(): MediaDao
    abstract fun albumDao(): AlbumDao
    internal abstract fun tagJobDao(): TagJobDao
    internal abstract fun seriesAnalysisDao(): SeriesAnalysisDao
    internal abstract fun mediaConceptDao(): MediaConceptDao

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
         * 但 `collapseInGallery` 仍是 0 的夹子全部置 1 —— 这是"主页堆叠明明有分组却不折叠"的根因。
         * 3. `media_ai_features.dinov2Vec`：DINOv2-Small 384 维视觉/差分向量列。
         * 4. 清空旧 768 维 `siglipVec` 并清掉相关 stage 位，标记为"按需重建"：
         * 新语义向量是 Chinese-CLIP 512 维，旧 768 维留在库里只会在点积时越界/降级，
         * 严禁新旧维度混算。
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

        /**
         * 11 -> 12：主识别模型从 v2 student_pro（10866 词）换成 v3.2.2（22000 词）。
         *
         * `wdJtpSparse` 的 key 是**词表下标**，换词表后旧向量会把 A 标签的权重算到 B 标签头上，
         * 余弦相似度全是噪声。这里统一清空，等用户重新打标时按新词表重建。
         *
         * v1.3.0 修正（WP5 8.2）：稀疏向量清空后**必须同步清掉 JTP 阶段位**，
         * 否则 `stageMask` 仍会被判成「已处理」，这些记录永远不会被回填选中。
         * STAGE_JTP=4、STAGE_JTP_ATTEMPTED=16；只清这两位，其他阶段位保持不变。
         */
        val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val started = android.os.SystemClock.elapsedRealtime()
                AppLogger.database("migration", "start 11->12")
                try {
                    db.execSQL("UPDATE `media_ai_features` SET `wdJtpSparse` = NULL")
                    db.execSQL(
                        "UPDATE `media_ai_features` SET `stageMask` = `stageMask` & ~4 & ~16 " +
                            "WHERE `wdJtpSparse` IS NULL",
                    )
                } catch (e: Exception) {
                    AppLogger.database("migration", "failed 11->12", e)
                    throw e
                } finally {
                    AppLogger.database(
                        "migration",
                        "done 11->12 elapsed=${android.os.SystemClock.elapsedRealtime() - started}ms",
                    )
                }
            }
        }

        /**
         * 12 -> 13：v1.3.0 唯一的 schema 变更（WP5 8.3）。
         *
         * 1. `media.sourceUri` 索引：导入预筛与外链校验不再全表扫描。
         * 2. 精确像素证据字段：`pixelHash` / 算法 / 版本 / 状态 / 错误类别 / 源内容版本。
         * 3. 像素哈希组合索引：按「版本 + 值」归组。
         * 4. JTP 稀疏特征阶段位修复：已处于 v12 的用户同样能回填。
         * 5. 套图稳定身份 / 成员版本字段：支撑回放、忽略与增量归档。
         *
         * 迁移只改结构和状态，不在迁移回调里解码任何图片；
         * 像素哈希由可续跑的后台任务（`MediaRepository.backfillPixelHashes`）填充。
         */
        val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val started = android.os.SystemClock.elapsedRealtime()
                AppLogger.database("migration", "start 12->13")
                try {
                    db.execSQL("CREATE INDEX IF NOT EXISTS `index_media_sourceUri` ON `media` (`sourceUri`)")

                    db.execSQL("ALTER TABLE `media` ADD COLUMN `pixelHash` TEXT")
                    db.execSQL(
                        "ALTER TABLE `media` ADD COLUMN `pixelHashAlgorithm` INTEGER NOT NULL DEFAULT 0",
                    )
                    db.execSQL(
                        "ALTER TABLE `media` ADD COLUMN `pixelHashVersion` INTEGER NOT NULL DEFAULT 0",
                    )
                    db.execSQL(
                        "ALTER TABLE `media` ADD COLUMN `pixelHashStatus` INTEGER NOT NULL DEFAULT 0",
                    )
                    db.execSQL(
                        "ALTER TABLE `media` ADD COLUMN `pixelHashError` INTEGER NOT NULL DEFAULT 0",
                    )
                    db.execSQL(
                        "ALTER TABLE `media` ADD COLUMN `pixelHashSourceVersion` INTEGER NOT NULL DEFAULT 0",
                    )
                    db.execSQL(
                        "CREATE INDEX IF NOT EXISTS `index_media_pixelHashVersion_pixelHash` " +
                            "ON `media` (`pixelHashVersion`, `pixelHash`)",
                    )

                    // JTP 稀疏向量已被 v11→v12 清空，但阶段位可能仍标记「已完成」。
                    // 只清 JTP 相关两位（STAGE_JTP=4 / STAGE_JTP_ATTEMPTED=16），保留其他阶段。
                    db.execSQL(
                        "UPDATE `media_ai_features` SET `stageMask` = `stageMask` & ~4 & ~16 " +
                            "WHERE `wdJtpSparse` IS NULL",
                    )

                    db.execSQL(
                        "ALTER TABLE `series_groups` ADD COLUMN `stableGroupKey` TEXT NOT NULL DEFAULT ''",
                    )
                    db.execSQL(
                        "ALTER TABLE `series_groups` ADD COLUMN `memberSetHash` TEXT NOT NULL DEFAULT ''",
                    )
                    db.execSQL(
                        "ALTER TABLE `series_groups` ADD COLUMN `detectorVersion` INTEGER NOT NULL DEFAULT 0",
                    )
                    db.execSQL(
                        "ALTER TABLE `series_groups` ADD COLUMN `ignoredMemberSetHash` TEXT NOT NULL DEFAULT ''",
                    )
                    db.execSQL(
                        "CREATE INDEX IF NOT EXISTS `index_series_groups_stableGroupKey` " +
                            "ON `series_groups` (`stableGroupKey`)",
                    )
                } catch (e: Exception) {
                    AppLogger.database("migration", "failed 12->13", e)
                    throw e
                } finally {
                    AppLogger.database(
                        "migration",
                        "done 12->13 elapsed=${android.os.SystemClock.elapsedRealtime() - started}ms",
                    )
                }
            }
        }

        /**
         * v13 → v14：Wave2 引擎来源标记（唯一一条 v14 迁移，禁止拆成多条同名）。
         *
         * 只加两列 + 一个索引，**不动** v12→v13 已锁定的内容：
         * - `visualEngineId` / `textEngineId` 记录本行向量由哪个引擎产出；
         * - 旧行取 `''`（来源未知）；切换引擎后这些行会被判定为"需重算"，
         * 不会把两个模型的向量混在同一空间里比较；
         * - 不在这里清空任何向量：是否重算由用户切换动作触发，迁移只做标记。
         */
        val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val started = android.os.SystemClock.elapsedRealtime()
                AppLogger.database("migration", "start 13->14")
                try {
                    db.execSQL(
                        "ALTER TABLE `media_ai_features` ADD COLUMN `visualEngineId` TEXT NOT NULL DEFAULT ''",
                    )
                    db.execSQL(
                        "ALTER TABLE `media_ai_features` ADD COLUMN `textEngineId` TEXT NOT NULL DEFAULT ''",
                    )
                    db.execSQL(
                        "CREATE INDEX IF NOT EXISTS `index_media_ai_features_visualEngineId` " +
                            "ON `media_ai_features` (`visualEngineId`)",
                    )
                } catch (e: Exception) {
                    AppLogger.database("migration", "failed 13->14", e)
                    throw e
                } finally {
                    AppLogger.database(
                        "migration",
                        "done 13->14 elapsed=${android.os.SystemClock.elapsedRealtime() - started}ms",
                    )
                }
            }
        }

        /**
         * v14 → v15：新增 `media.taggedAt`（「按打标顺序（最新优先）」排序）。
         *
         * **纯增量、无损**：只加一列 + 一个索引，不动任何既有列、不重建表，
         * 因此加密图库、收藏、相册分组、加密库结构在覆盖安装后 100% 保留。
         * 老数据的 `taggedAt` 取 0（= 从未打标），排在新打标的图之后。
         */
        val MIGRATION_14_15 = object : Migration(14, 15) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val started = android.os.SystemClock.elapsedRealtime()
                AppLogger.database("migration", "start 14->15")
                try {
                    db.execSQL(
                        "ALTER TABLE `media` ADD COLUMN `taggedAt` INTEGER NOT NULL DEFAULT 0",
                    )
                    db.execSQL(
                        "CREATE INDEX IF NOT EXISTS `index_media_taggedAt` ON `media` (`taggedAt`)",
                    )
                    // 老数据回填：已打标（done）的图用 tagsUpdatedAt 兜底，
                    // 让升级后第一次点「打标顺序」就能看到有意义的顺序，而不是全 0。
                    db.execSQL(
                        "UPDATE `media` SET `taggedAt` = `tagsUpdatedAt` " +
                            "WHERE `taggedAt` = 0 AND `tagsUpdatedAt` > 0",
                    )
                } catch (e: Exception) {
                    AppLogger.database("migration", "failed 14->15", e)
                    throw e
                } finally {
                    AppLogger.database(
                        "migration",
                        "done 14->15 elapsed=${android.os.SystemClock.elapsedRealtime() - started}ms",
                    )
                }
            }
        }

        val MIGRATION_15_16 = object : Migration(15, 16) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS tag_job (" +
                        "id TEXT PRIMARY KEY NOT NULL, mode TEXT NOT NULL, options BLOB NOT NULL, " +
                        "retryFailed INTEGER NOT NULL, includeBackfill INTEGER NOT NULL, " +
                        "producerClosed INTEGER NOT NULL, paused INTEGER NOT NULL, state TEXT NOT NULL, " +
                        "createdAt INTEGER NOT NULL)",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS tag_job_item (" +
                        "jobId TEXT NOT NULL, mediaId INTEGER NOT NULL, contentRevision TEXT NOT NULL, " +
                        "state TEXT NOT NULL, lease TEXT, attempt INTEGER NOT NULL, retryAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL, " +
                        "PRIMARY KEY(jobId, mediaId), FOREIGN KEY(jobId) REFERENCES tag_job(id) ON DELETE CASCADE)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_tag_job_item_jobId_state_mediaId " +
                        "ON tag_job_item(jobId, state, mediaId)",
                )
            }
        }

        val MIGRATION_16_17 = object : Migration(16, 17) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS series_snapshot (" +
                        "slot INTEGER PRIMARY KEY NOT NULL, stamp TEXT NOT NULL, groups TEXT NOT NULL)",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS series_verification (" +
                        "fingerprint TEXT PRIMARY KEY NOT NULL, groups TEXT NOT NULL, checkedAt INTEGER NOT NULL)",
                )
            }
        }

        val MIGRATION_17_18 = object : Migration(17, 18) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE tag_job_item ADD COLUMN videoCheckpoint BLOB")
                db.execSQL("ALTER TABLE media_ai_features ADD COLUMN sceneVectors BLOB")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS analysis_feature (" +
                        "mediaId INTEGER PRIMARY KEY NOT NULL, revision TEXT NOT NULL, descriptor BLOB NOT NULL, " +
                        "FOREIGN KEY(mediaId) REFERENCES media(id) ON DELETE CASCADE)",
                )
                db.execSQL("ALTER TABLE media ADD COLUMN manualR18 INTEGER")
                db.execSQL("ALTER TABLE media ADD COLUMN modelR18 INTEGER")
                db.execSQL("ALTER TABLE media ADD COLUMN ratingEditedAt INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE media ADD COLUMN ratingReview INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE media ADD COLUMN sampledMsJson TEXT NOT NULL DEFAULT '[]'")
                db.execSQL("ALTER TABLE media ADD COLUMN timedTagsJson TEXT NOT NULL DEFAULT '[]'")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS media_concept (" +
                        "mediaId INTEGER NOT NULL, conceptId TEXT NOT NULL, displayName TEXT NOT NULL, " +
                        "score REAL NOT NULL, source TEXT NOT NULL, PRIMARY KEY(mediaId, conceptId), " +
                        "FOREIGN KEY(mediaId) REFERENCES media(id) ON DELETE CASCADE)",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_media_concept_conceptId_mediaId ON media_concept(conceptId, mediaId)")
            }
        }




        val MIGRATION_18_19 = object : Migration(18, 19) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // hotfix.15 review §5.4: distinguish a carried-over rating from a new conclusion.
                db.execSQL("ALTER TABLE media ADD COLUMN ratingStale INTEGER NOT NULL DEFAULT 0")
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
                    MIGRATION_11_12,
                    MIGRATION_12_13,
                    MIGRATION_13_14,
                    MIGRATION_14_15,
                    MIGRATION_15_16,
                    MIGRATION_16_17,
                    MIGRATION_17_18,
                    MIGRATION_18_19,
                )
                .build()
        }
    }
}
