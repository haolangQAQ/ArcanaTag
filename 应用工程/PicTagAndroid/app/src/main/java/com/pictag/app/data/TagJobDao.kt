package com.pictag.app.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query

@Entity(tableName = "tag_job")
internal data class TagJobRow(
    @PrimaryKey val id: String,
    val mode: String,
    val options: ByteArray,
    val retryFailed: Boolean,
    val includeBackfill: Boolean,
    val producerClosed: Boolean = false,
    val paused: Boolean = false,
    val state: String = "open",
    val createdAt: Long = System.currentTimeMillis(),
)

@Entity(
    tableName = "tag_job_item",
    primaryKeys = ["jobId", "mediaId"],
    foreignKeys = [ForeignKey(
        entity = TagJobRow::class,
        parentColumns = ["id"],
        childColumns = ["jobId"],
        onDelete = ForeignKey.CASCADE,
    )],
    indices = [Index(value = ["jobId", "state", "mediaId"])],
)
internal data class TagJobItemRow(
    val jobId: String,
    val mediaId: Long,
    val contentRevision: String,
    val state: String = "pending",
    val lease: String? = null,
    val attempt: Int = 0,
    val retryAt: Long = 0,
    val videoCheckpoint: ByteArray? = null,
    val updatedAt: Long = System.currentTimeMillis(),
)

@Dao
internal interface TagJobDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(job: TagJobRow): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun enqueue(items: List<TagJobItemRow>)

    @Query("SELECT * FROM tag_job WHERE state = 'open' ORDER BY createdAt, id")
    suspend fun openJobs(): List<TagJobRow>

    @Query("SELECT * FROM tag_job_item WHERE jobId = :jobId ORDER BY mediaId")
    suspend fun items(jobId: String): List<TagJobItemRow>

    @Query(
        "SELECT mediaId FROM tag_job_item WHERE jobId = :jobId AND state = 'pending' " +
            "AND (retryAt <= :now OR retryAt > :now + 120000) ORDER BY retryAt, mediaId LIMIT :size",
    )
    suspend fun nextBatch(jobId: String, size: Int, now: Long = System.currentTimeMillis()): List<Long>

    @Query("SELECT videoCheckpoint FROM tag_job_item WHERE jobId = :jobId AND mediaId = :mediaId AND lease = :lease")
    suspend fun checkpoint(jobId: String, mediaId: Long, lease: String): ByteArray?

    @Query(
        "UPDATE tag_job_item SET state = 'pending', lease = NULL, attempt = MAX(0, attempt - 1), " +
            "videoCheckpoint = :payload, retryAt = :now, updatedAt = :now " +
            "WHERE jobId = :jobId AND mediaId = :mediaId AND lease = :lease AND state = 'leased' " +
            "AND EXISTS (SELECT 1 FROM tag_job WHERE id = :jobId AND state = 'open')",
    )
    suspend fun yieldVideo(jobId: String, mediaId: Long, lease: String, payload: ByteArray, now: Long): Int

    @Query("UPDATE tag_job_item SET videoCheckpoint = NULL WHERE jobId = :jobId AND videoCheckpoint IS NOT NULL")
    suspend fun clearCheckpoints(jobId: String)

    @Query("SELECT MIN(retryAt) FROM tag_job_item WHERE jobId = :jobId AND state = 'pending'")
    suspend fun nextRetry(jobId: String): Long?

    @Query("SELECT COALESCE(MAX(mediaId), 0) FROM tag_job_item WHERE jobId = :jobId")
    suspend fun lastQueuedId(jobId: String): Long

    @Query("SELECT COUNT(*) FROM tag_job_item WHERE jobId = :jobId")
    suspend fun count(jobId: String): Int

    @Query("SELECT COUNT(*) FROM tag_job_item WHERE jobId = :jobId AND state = :state")
    suspend fun countState(jobId: String, state: String): Int

    @Query(
        "UPDATE tag_job_item SET state = 'pending', lease = NULL, updatedAt = :now, " +
            "retryAt = :now + CASE attempt WHEN 1 THEN 5000 WHEN 2 THEN 30000 ELSE 120000 END " +
            "WHERE jobId = :jobId AND mediaId = :mediaId AND lease = :lease AND state = 'leased' " +
            "AND attempt BETWEEN 1 AND 3 AND EXISTS (SELECT 1 FROM tag_job WHERE id = :jobId AND state = 'open')",
    )
    suspend fun retryIo(jobId: String, mediaId: Long, lease: String, now: Long): Int

    @Query("SELECT COUNT(*) FROM tag_job_item WHERE jobId = :jobId AND state IN ('pending', 'leased')")
    suspend fun remaining(jobId: String): Int

    @Query(
        "SELECT " +
            "COALESCE(SUM(CASE WHEN m.mediaType IS NOT NULL AND m.mediaType != 'video' THEN 1 ELSE 0 END), 0) AS images, " +
            "COALESCE(SUM(CASE WHEN m.mediaType = 'video' THEN 1 ELSE 0 END), 0) AS videos, " +
            "COALESCE(SUM(CASE WHEN m.mediaType = 'video' AND m.durationMs > 0 THEN m.durationMs ELSE 0 END), 0) AS videoDurationMs, " +
            "COALESCE(SUM(CASE WHEN m.mediaType = 'video' AND m.durationMs > 0 THEN 1 ELSE 0 END), 0) AS videosWithDuration, " +
            "COALESCE(SUM(CASE WHEN t.state = 'pending' AND t.retryAt > :now AND t.retryAt <= :now + 120000 THEN 1 ELSE 0 END), 0) AS waiting " +
            "FROM tag_job_item t LEFT JOIN media m ON m.id = t.mediaId AND m.trashedAt = 0 " +
            "WHERE t.jobId = :jobId AND t.state IN ('pending', 'leased')",
    )
    suspend fun recognitionWork(jobId: String, now: Long = System.currentTimeMillis()): TagRecognitionWork

    @Query("UPDATE tag_job SET paused = :paused WHERE id = :jobId AND state = 'open'")
    suspend fun setPaused(jobId: String, paused: Boolean)

    @Query("UPDATE tag_job SET producerClosed = 1 WHERE id = :jobId")
    suspend fun closeProducer(jobId: String)

    @Query("UPDATE tag_job SET state = :state, producerClosed = 1 WHERE id = :jobId AND state = 'open'")
    suspend fun closeJob(jobId: String, state: String)

    @Query("DELETE FROM tag_job WHERE state IN ('complete','cancelled') AND createdAt < :cutoff " +
        "AND id NOT IN (SELECT id FROM tag_job WHERE state IN ('complete','cancelled') ORDER BY createdAt DESC LIMIT 10)")
    suspend fun pruneFinished(cutoff: Long): Int

    @Query(
        "UPDATE tag_job_item SET state = 'leased', lease = :lease, attempt = attempt + 1, updatedAt = :now " +
            "WHERE jobId = :jobId AND mediaId = :mediaId AND state = 'pending' AND contentRevision = :revision " +
            "AND (retryAt <= :now OR retryAt > :now + 120000) " +
            "AND EXISTS (SELECT 1 FROM tag_job WHERE id = :jobId AND state = 'open')",
    )
    suspend fun claim(jobId: String, mediaId: Long, revision: String, lease: String, now: Long): Int

    @Query(
        "UPDATE tag_job_item SET state = :state, videoCheckpoint = NULL, lease = NULL, updatedAt = :now " +
            "WHERE jobId = :jobId AND mediaId = :mediaId AND state = 'leased' AND lease = :lease " +
            "AND EXISTS (SELECT 1 FROM tag_job WHERE id = :jobId AND state = 'open')",
    )
    suspend fun settle(jobId: String, mediaId: Long, lease: String, state: String, now: Long): Int

    @Query(
        "UPDATE tag_job_item SET state = 'skipped', videoCheckpoint = NULL, updatedAt = :now " +
            "WHERE jobId = :jobId AND mediaId IN (:ids) AND state = 'pending'",
    )
    suspend fun skip(jobId: String, ids: List<Long>, now: Long): Int

    @Query(
        "UPDATE tag_job_item SET state = 'pending', lease = NULL " +
            "WHERE state = 'leased' AND jobId = :jobId AND (:lease IS NULL OR lease = :lease)",
    )
    suspend fun release(jobId: String, lease: String? = null)
}

internal fun MediaEntity.tagJobRevision(): String =
    "${importedAt}:${sizeBytes}:${contentHash.orEmpty()}:${encryptedName}:${sourceUri.orEmpty()}"
