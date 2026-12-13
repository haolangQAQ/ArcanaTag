package com.pictag.app.data

import androidx.compose.runtime.Immutable
import androidx.paging.PagingSource
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RawQuery
import androidx.room.Transaction
import androidx.room.Update
import androidx.sqlite.db.SupportSQLiteQuery
import kotlinx.coroutines.flow.Flow

data class TagCountRow(
    val tag: String,
    val count: Int,
)

@Immutable
data class VaultStats(
    val totalCount: Int = 0,
    val imageCount: Int = 0,
    val videoCount: Int = 0,
    val taggedCount: Int = 0,
    val pendingCount: Int = 0,
    val favoriteCount: Int = 0,
    val totalBytes: Long = 0L,
    val failedCount: Int = 0,
)

data class ViewHistoryRow(
    @androidx.room.Embedded val media: MediaEntity,
    val viewedAt: Long,
)

@Dao
interface MediaDao {
    @Query("SELECT * FROM media WHERE trashedAt = 0 ORDER BY takenAt DESC")
    fun observeAll(): Flow<List<MediaEntity>>

    @Query("SELECT * FROM media WHERE favorite = 1 AND trashedAt = 0 ORDER BY takenAt DESC")
    fun observeFavorites(): Flow<List<MediaEntity>>

    @Query("SELECT * FROM media WHERE trashedAt > 0 ORDER BY trashedAt DESC")
    fun observeTrash(): Flow<List<MediaEntity>>

    @RawQuery(observedEntities = [MediaEntity::class, MediaTagEntity::class, MediaAiFeatureEntity::class, AlbumEntity::class, AlbumMediaCrossRef::class])
    fun pagedFiltered(query: SupportSQLiteQuery): PagingSource<Int, MediaEntity>

    @RawQuery(observedEntities = [MediaEntity::class, MediaTagEntity::class, MediaAiFeatureEntity::class, AlbumEntity::class, AlbumMediaCrossRef::class])
    fun observeFilteredCount(query: SupportSQLiteQuery): Flow<Int>

    @RawQuery(observedEntities = [MediaEntity::class, MediaTagEntity::class, MediaAiFeatureEntity::class, AlbumEntity::class, AlbumMediaCrossRef::class])
    fun observeFilteredPreview(query: SupportSQLiteQuery): Flow<List<MediaEntity>>

    @RawQuery(observedEntities = [MediaEntity::class, MediaTagEntity::class, MediaAiFeatureEntity::class, AlbumEntity::class, AlbumMediaCrossRef::class])
    suspend fun filteredIds(query: SupportSQLiteQuery): List<Long>

    @Query(
        "SELECT mt.tag AS tag, COUNT(*) AS count FROM media_tag mt " +
            "INNER JOIN media m ON m.id = mt.mediaId " +
            "WHERE m.trashedAt = 0 " +
            "GROUP BY mt.tag ORDER BY count DESC",
    )
    fun observeTagCounts(): Flow<List<TagCountRow>>

    @Query("SELECT COUNT(*) FROM media WHERE favorite = 1 AND trashedAt = 0")
    fun observeFavoriteCount(): Flow<Int>

    @Query(
        "SELECT " +
            "COUNT(*) AS totalCount, " +
            "COALESCE(SUM(CASE WHEN mediaType = 'image' THEN 1 ELSE 0 END), 0) AS imageCount, " +
            "COALESCE(SUM(CASE WHEN mediaType = 'video' THEN 1 ELSE 0 END), 0) AS videoCount, " +
            "COALESCE(SUM(CASE WHEN tagStatus = 'done' THEN 1 ELSE 0 END), 0) AS taggedCount, " +
            "COALESCE(SUM(CASE WHEN tagStatus IN ('pending', 'retag_pending') THEN 1 ELSE 0 END), 0) AS pendingCount, " +
            "COALESCE(SUM(CASE WHEN tagStatus IN ('error', 'retag_error') THEN 1 ELSE 0 END), 0) AS failedCount, " +
            "COALESCE(SUM(CASE WHEN favorite = 1 THEN 1 ELSE 0 END), 0) AS favoriteCount, " +
            "COALESCE(SUM(sizeBytes), 0) AS totalBytes " +
            "FROM media WHERE trashedAt = 0",
    )
    fun observeVaultStats(): Flow<VaultStats>

    @Query("SELECT * FROM media WHERE id = :id")
    suspend fun get(id: Long): MediaEntity?

    @Query("SELECT * FROM media WHERE id = :id")
    fun observe(id: Long): Flow<MediaEntity?>

    @Query(
        "SELECT * FROM media WHERE trashedAt = 0 AND (" +
            "(:retryFailed AND tagStatus IN ('error', 'retag_error')) OR " +
            "(NOT :retryFailed AND tagStatus IN ('pending', 'retag_pending'))) " +
            "ORDER BY importedAt ASC",
    )
    suspend fun pendingTagging(retryFailed: Boolean): List<MediaEntity>

    /**
     * #21 导入触发打标专用：只在给定 id 集合里取“仍未打标”的条目。
     *
     * 与 [pendingTagging] 的区别是分母被 SQL 钉死，调用方不可能因为多带一个条件
     * 就把整库旧图卷进来（旧实现是先把全库 pending 读进内存再在 Kotlin 里过滤）。
     */
    @Query(
        "SELECT * FROM media WHERE trashedAt = 0 AND id IN (:ids) AND (" +
            "(:retryFailed AND tagStatus IN ('error', 'retag_error')) OR " +
            "(NOT :retryFailed AND tagStatus IN ('pending', 'retag_pending'))) " +
            "ORDER BY importedAt ASC",
    )
    suspend fun pendingTaggingByIds(ids: List<Long>, retryFailed: Boolean): List<MediaEntity>

    @Query(
        "UPDATE media SET tagStatus = CASE WHEN tagStatus = 'error' THEN 'pending' ELSE 'retag_pending' END " +
            "WHERE trashedAt = 0 AND id IN (:ids) AND tagStatus NOT IN ('pending', 'retag_pending')",
    )
    suspend fun queueRetagging(ids: List<Long>)

    @Query(
        "UPDATE media SET tagStatus = CASE WHEN tagStatus = 'error' THEN 'pending' ELSE 'retag_pending' END " +
            "WHERE trashedAt = 0 AND tagStatus NOT IN ('pending', 'retag_pending')",
    )
    suspend fun queueAllRetagging()

    @Insert
    suspend fun insert(media: MediaEntity): Long

    @Update
    suspend fun update(media: MediaEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMediaTags(tags: List<MediaTagEntity>)

    @Query("SELECT * FROM media_tag WHERE mediaId = :mediaId")
    suspend fun getMediaTags(mediaId: Long): List<MediaTagEntity>

    /** 批量读取全部标签：导出/归档避免逐媒体查询造成 N+1（WP6 9.1）。 */
    @Query("SELECT * FROM media_tag")
    suspend fun allMediaTags(): List<MediaTagEntity>

    @Query("DELETE FROM media_tag WHERE mediaId = :mediaId")
    suspend fun deleteMediaTags(mediaId: Long)

    @Query("DELETE FROM media_tag WHERE mediaId IN (:mediaIds)")
    suspend fun deleteMediaTags(mediaIds: List<Long>)

    @Query(
        "DELETE FROM media_tag WHERE mediaId IN " +
            "(SELECT id FROM media WHERE trashedAt = 0)",
    )
    suspend fun deleteAllActiveMediaTags()

    @Transaction
    suspend fun replaceMediaTags(mediaId: Long, tags: List<MediaTagEntity>) {
        deleteMediaTags(mediaId)
        if (tags.isNotEmpty()) insertMediaTags(tags)
    }

    @Query("UPDATE media SET favorite = :favorite WHERE id = :id")
    suspend fun setFavorite(id: Long, favorite: Boolean)

    @Query("UPDATE media SET favorite = :favorite, collectionsUpdatedAt = :updatedAt WHERE id = :id")
    suspend fun setFavoriteWithClock(id: Long, favorite: Boolean, updatedAt: Long)

    @Query("UPDATE media SET favorite = :favorite WHERE id IN (:ids)")
    suspend fun setFavorite(ids: List<Long>, favorite: Boolean)

    @Query("UPDATE media SET favorite = :favorite, collectionsUpdatedAt = :updatedAt WHERE id IN (:ids)")
    suspend fun setFavoriteWithClock(ids: List<Long>, favorite: Boolean, updatedAt: Long)

    @Query(
        "UPDATE media SET isR18 = :isR18, tagsUpdatedAt = :updatedAt, tagStatus = CASE " +
            "WHEN tagStatus = 'pending' THEN 'retag_pending' WHEN tagStatus = 'error' THEN 'retag_error' ELSE tagStatus END " +
            "WHERE id = :id",
    )
    suspend fun setR18WithClock(id: Long, isR18: Boolean, updatedAt: Long)

    @Query(
        "UPDATE media SET isR18 = :isR18, tagsUpdatedAt = :updatedAt, tagStatus = CASE " +
            "WHEN tagStatus = 'pending' THEN 'retag_pending' WHEN tagStatus = 'error' THEN 'retag_error' ELSE tagStatus END " +
            "WHERE id IN (:ids)",
    )
    suspend fun setR18BatchWithClock(ids: List<Long>, isR18: Boolean, updatedAt: Long)

    @Query("UPDATE media SET collectionsUpdatedAt = :updatedAt WHERE id IN (:ids)")
    suspend fun touchCollectionsUpdatedAt(ids: List<Long>, updatedAt: Long)

    @Query("DELETE FROM media WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<Long>)

    @Query("UPDATE media SET trashedAt = :timestamp WHERE id IN (:ids)")
    suspend fun moveToTrash(ids: List<Long>, timestamp: Long)

    @Query("UPDATE media SET trashedAt = 0 WHERE id IN (:ids)")
    suspend fun restoreFromTrash(ids: List<Long>)

    @Query("SELECT * FROM media WHERE trashedAt > 0 AND trashedAt <= :cutoff")
    suspend fun trashedBefore(cutoff: Long): List<MediaEntity>

    @Query(
        "UPDATE media SET tagsJson = :tagsJson, tagsUpdatedAt = :updatedAt, taggedAt = :taggedAt, " +
            "needsReview = :needsReview, lowConfidenceTagsJson = :lowConfidenceTagsJson " +
            "WHERE id = :id",
    )
    suspend fun setTags(
        id: Long,
        tagsJson: String,
        updatedAt: Long,
        taggedAt: Long,
        needsReview: Boolean = false,
        lowConfidenceTagsJson: String = "[]",
    )

    @Query("UPDATE media SET suppressedTagsJson = :suppressedTagsJson WHERE id = :id")
    suspend fun setSuppressedTags(id: Long, suppressedTagsJson: String)

    @Transaction
    suspend fun updateManualTags(
        id: Long,
        tagsJson: String,
        updatedAt: Long,
        tagEntities: List<MediaTagEntity>,
        taggedAt: Long = updatedAt,
        needsReview: Boolean = false,
        lowConfidenceTagsJson: String = "[]",
        suppressedTagsJson: String? = null,
    ) {
        setTags(id, tagsJson, updatedAt, taggedAt, needsReview, lowConfidenceTagsJson)
        if (suppressedTagsJson != null) {
            setSuppressedTags(id, suppressedTagsJson)
        }
        replaceMediaTags(id, tagEntities)
    }

    @Query(
        "UPDATE media SET isR18 = :isR18, tagsJson = :tagsJson, tagStatus = :status, " +
            "tagsUpdatedAt = :updatedAt, taggedAt = :taggedAt, needsReview = :needsReview, " +
            "lowConfidenceTagsJson = :lowConfidenceTagsJson WHERE id = :id",
    )
    suspend fun setTagResult(
        id: Long,
        isR18: Boolean,
        tagsJson: String,
        updatedAt: Long,
        taggedAt: Long,
        status: String = "done",
        needsReview: Boolean = false,
        lowConfidenceTagsJson: String = "[]",
    )

    @Transaction
    suspend fun applyTagResult(
        id: Long,
        isR18: Boolean,
        tagsJson: String,
        updatedAt: Long,
        taggedAt: Long,
        status: String = "done",
        needsReview: Boolean = false,
        lowConfidenceTagsJson: String = "[]",
        tagEntities: List<MediaTagEntity>,
    ) {
        setTagResult(id, isR18, tagsJson, updatedAt, taggedAt, status, needsReview, lowConfidenceTagsJson)
        replaceMediaTags(id, tagEntities)
    }

    @Query("SELECT * FROM media WHERE contentHash = :hash AND trashedAt = 0 LIMIT 1")
    suspend fun findByHash(hash: String): MediaEntity?

    @Query("SELECT * FROM media WHERE contentHash = :hash AND trashedAt > 0 LIMIT 1")
    suspend fun findTrashedByHash(hash: String): MediaEntity?

    @Query("SELECT * FROM media WHERE sourceUri = :uri AND trashedAt = 0 LIMIT 1")
    suspend fun findBySourceUri(uri: String): MediaEntity?

    @Query("SELECT * FROM media WHERE contentHash = :hash AND trashedAt = 0 ORDER BY takenAt ASC")
    suspend fun findAllByHash(hash: String): List<MediaEntity>

    @Query("UPDATE media SET contentHash = :hash WHERE id = :id")
    suspend fun setContentHash(id: Long, hash: String)

    @Query("SELECT * FROM media WHERE trashedAt = 0 AND perceptualHash IS NULL")
    suspend fun missingPerceptualHash(): List<MediaEntity>

    @Query("UPDATE media SET perceptualHash = :pHash WHERE id = :id")
    suspend fun setPerceptualHash(id: Long, pHash: String)

    @Query("SELECT * FROM media WHERE trashedAt = 0 AND perceptualHash IS NOT NULL ORDER BY takenAt ASC")
    suspend fun withPerceptualHashes(): List<MediaEntity>

    @Query("SELECT * FROM media WHERE contentHash IS NOT NULL AND trashedAt = 0")
    suspend fun withHashes(): List<MediaEntity>

    @Query("SELECT * FROM media WHERE trashedAt = 0")
    suspend fun allOnce(): List<MediaEntity>

    @Query("SELECT * FROM media ORDER BY id ASC")
    suspend fun allIncludingTrashOnce(): List<MediaEntity>

    @Query("UPDATE media SET tagStatus = :status WHERE id = :id")
    suspend fun setTagStatus(id: Long, status: String)

    @Query(
        "UPDATE media SET tagStatus = CASE WHEN tagStatus IN ('retag_pending', 'retag_error') " +
            "THEN 'retag_error' ELSE 'error' END WHERE id = :id",
    )
    suspend fun markTaggingFailed(id: Long)

    @Query("UPDATE media SET displayName = :displayName WHERE id = :id")
    suspend fun updateDisplayName(id: Long, displayName: String)

    /**
     * 只清 `media` 表里的打标列，**不删 `media_tag` 关联**。
     *
     * 名字显式带 `ColumnsOnly`：旧名 `resetTagging()` 与 Repository 层的
     * `resetTagging()`（会连带删关联）重名，误用时表现为「标签还在、打标状态没了」。
     * 需要「清干净」请用 [resetAllTaggingAndRefs]。
     */
    @Query(
        "UPDATE media SET tagStatus='pending', tagsJson='[]', tagsUpdatedAt=0, taggedAt=0, isR18=0, " +
            "needsReview=0, lowConfidenceTagsJson='[]' WHERE trashedAt = 0",
    )
    suspend fun resetTaggingColumnsOnly()

    @Transaction
    suspend fun resetAllTaggingAndRefs() {
        resetTaggingColumnsOnly()
        deleteAllActiveMediaTags()
    }

    @Query(
        "UPDATE media SET tagStatus='pending', tagsJson='[]', tagsUpdatedAt=0, taggedAt=0, isR18=0, " +
            "needsReview=0, lowConfidenceTagsJson='[]' WHERE id IN (:ids)",
    )
    suspend fun resetTagging(ids: List<Long>)

    @Transaction
    suspend fun resetSelectedTaggingAndRefs(ids: List<Long>) {
        if (ids.isEmpty()) return
        resetTagging(ids)
        deleteMediaTags(ids)
    }

    @Query("DELETE FROM media WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("SELECT COUNT(*) FROM media WHERE trashedAt = 0")
    fun observeCount(): Flow<Int>

    // v9 Multi-Model AI Features (SigLIP2, WD+JTP3 sparse, 4x4 blockHash, C4 face, C6 aesthetic, C2 textRatio)
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAiFeature(feature: MediaAiFeatureEntity)

    @Query("SELECT * FROM media_ai_features WHERE mediaId = :mediaId LIMIT 1")
    suspend fun getAiFeature(mediaId: Long): MediaAiFeatureEntity?

    @Query("SELECT * FROM media_ai_features WHERE mediaId = :mediaId LIMIT 1")
    fun observeAiFeature(mediaId: Long): Flow<MediaAiFeatureEntity?>

    @Query(
        "SELECT af.* FROM media_ai_features af " +
            "INNER JOIN media m ON m.id = af.mediaId " +
            "WHERE m.trashedAt = 0",
    )
    suspend fun allActiveAiFeatures(): List<MediaAiFeatureEntity>

    @Query(
        "SELECT mediaId, faceCenterX, faceCenterY, faceBoxNorm, faceCount, " +
            "aestheticScore, textRatio, stageMask FROM media_ai_features",
    )
    fun observeAiFeatureSummaries(): Flow<List<AiFeatureSummary>>

    /**
     * 待补算特征（WP5 8.2 防御性回填）。
     *
     * 判据不再只看阶段位：只要**所需向量为空**就视为缺失，
     * 即使 stage bit 仍标着"已完成"（v11→v12 遗留问题）也能被选中回填。
     *
     * 位定义：STAGE_SIGLIP=2、STAGE_JTP=4、STAGE_DINO=32。
     */
    @Query(
        "SELECT m.* FROM media m " +
            "LEFT JOIN media_ai_features af ON af.mediaId = m.id " +
            "WHERE m.trashedAt = 0 AND (" +
            "af.mediaId IS NULL " +
            "OR ((:requiredMask & 4) != 0 AND af.wdJtpSparse IS NULL) " +
            "OR ((:requiredMask & 2) != 0 AND af.siglipVec IS NULL) " +
            "OR ((:requiredMask & 32) != 0 AND af.dinov2Vec IS NULL) " +
            "OR ((af.stageMask & :requiredMask) != :requiredMask AND " +
            "(:attemptedMask = 0 OR (af.stageMask & :attemptedMask) = 0))" +
            ") " +
            "ORDER BY m.importedAt ASC",
    )
    suspend fun mediaMissingFeatureStage(requiredMask: Int, attemptedMask: Int = 0): List<MediaEntity>

    /**
     * 视觉引擎切换后作废旧向量（Wave2）。
     *
     * 只清"不属于当前引擎"的行：`siglipVec`/`dinov2Vec` 置空、来源标记归零、
     * 抹掉与向量相关的阶段位（SIGLIP=2 / SIGLIP_ATTEMPTED=8 / DINO=32 / DINO_ATTEMPTED=64），
     * 保留 `wdJtpSparse` 与轻量阶段（标签不受视觉引擎影响）。
     *
     * 返回受影响行数，供上层决定是否提示"需要重新建立索引"。
     */
    @Query(
        "UPDATE media_ai_features SET siglipVec = NULL, dinov2Vec = NULL, " +
            "stageMask = stageMask & ~2 & ~8 & ~32 & ~64, visualEngineId = '' " +
            "WHERE visualEngineId != :engineId",
    )
    suspend fun invalidateVectorsForEngineChange(engineId: String): Int

    @Query("DELETE FROM media_ai_features WHERE mediaId = :mediaId")
    suspend fun deleteAiFeature(mediaId: Long)

    // v10 Viewing History (separate table to avoid invalidating media paging on view)
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertViewHistory(entry: ViewHistoryEntity)

    @Query(
        "DELETE FROM view_history WHERE mediaId NOT IN " +
            "(SELECT mediaId FROM view_history ORDER BY viewedAt DESC LIMIT :limit)",
    )
    suspend fun pruneViewHistory(limit: Int = 50)

    @Transaction
    suspend fun recordViewHistory(mediaId: Long, viewedAt: Long, limit: Int = 50) {
        upsertViewHistory(ViewHistoryEntity(mediaId = mediaId, viewedAt = viewedAt))
        pruneViewHistory(limit)
    }

    @Query(
        "SELECT m.* FROM view_history vh " +
            "INNER JOIN media m ON m.id = vh.mediaId " +
            "WHERE m.trashedAt = 0 " +
            "ORDER BY vh.viewedAt DESC LIMIT :limit",
    )
    fun observeViewHistory(limit: Int = 50): Flow<List<MediaEntity>>

    @Query(
        "SELECT m.*, vh.viewedAt AS viewedAt FROM view_history vh " +
            "INNER JOIN media m ON m.id = vh.mediaId " +
            "WHERE m.trashedAt = 0 " +
            "ORDER BY vh.viewedAt DESC LIMIT :limit",
    )
    fun observeViewHistoryWithTime(limit: Int = 50): Flow<List<ViewHistoryRow>>

    @Query("DELETE FROM view_history")
    suspend fun clearViewHistory()

    @Query(
        "SELECT id FROM media WHERE id IN (:ids) AND mediaType = 'image' AND trashedAt = 0",
    )
    suspend fun filterImageIds(ids: List<Long>): List<Long>

    // ── v13 精确像素证据 ────────────────────────────────────────────────
    /**
     * 待补算像素哈希的图片。
     *
     * 判据是「向量/哈希本身缺失或版本不符」，**不**依赖任何阶段位：
     * 阶段位只能说明"尝试过"，不能证明数据完整（WP5 8.2 的防御性回填）。
     */
    @Query(
        "SELECT * FROM media WHERE trashedAt = 0 AND mediaType = 'image' AND `pixelHashStatus` != 3 AND (" +
            "`pixelHash` IS NULL OR `pixelHashVersion` != :version OR `pixelHashStatus` IN (0, 4)) " +
            "ORDER BY importedAt ASC LIMIT :limit",
    )
    suspend fun mediaMissingPixelHash(version: Int, limit: Int): List<MediaEntity>

    @Query(
        "SELECT COUNT(*) FROM media WHERE trashedAt = 0 AND mediaType = 'image' AND `pixelHashStatus` != 3 AND (" +
            "`pixelHash` IS NULL OR `pixelHashVersion` != :version OR `pixelHashStatus` IN (0, 4))",
    )
    suspend fun countMissingPixelHash(version: Int): Int

    @Query(
        "UPDATE media SET `pixelHash` = :hash, `pixelHashAlgorithm` = :algorithm, " +
            "`pixelHashVersion` = :version, `pixelHashStatus` = :status, " +
            "`pixelHashError` = :error, `pixelHashSourceVersion` = :sourceVersion WHERE id = :id",
    )
    suspend fun setPixelHash(
        id: Long,
        hash: String?,
        algorithm: Int,
        version: Int,
        status: Int,
        error: Int,
        sourceVersion: Long,
    )

    @Query(
        "SELECT * FROM media WHERE trashedAt = 0 AND `pixelHash` IS NOT NULL AND " +
            "`pixelHashVersion` = :version AND `pixelHashStatus` = 2 ORDER BY takenAt ASC",
    )
    suspend fun withPixelHashes(version: Int): List<MediaEntity>

    /** 启动 reconciliation 用的文件名投影（只读两个加密文件名列）。 */
    @Query("SELECT encryptedName, encryptedThumbName FROM media")
    suspend fun encryptedNames(): List<EncryptedNameRow>

    /** 导入预筛用的轻量投影：不再把整行实体（含 tagsJson 等大字段）读进内存。 */
    @Query("SELECT id, displayName, sizeBytes, sourceUri FROM media WHERE trashedAt = 0")
    suspend fun importKeyProjection(): List<ImportKeyRow>
}

data class EncryptedNameRow(
    val encryptedName: String,
    val encryptedThumbName: String?,
)

/** 导入预筛投影（WP6 9.1：`existingImportKeys()` 不再全实体加载）。 */
data class ImportKeyRow(
    val id: Long,
    val displayName: String,
    val sizeBytes: Long,
    val sourceUri: String?,
)
