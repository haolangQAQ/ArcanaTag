package com.pictag.app.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import org.json.JSONArray
import org.json.JSONObject

@Entity(
    tableName = "media_concept",
    primaryKeys = ["mediaId", "conceptId"],
    foreignKeys = [ForeignKey(
        entity = MediaEntity::class,
        parentColumns = ["id"],
        childColumns = ["mediaId"],
        onDelete = ForeignKey.CASCADE,
    )],
    indices = [Index("conceptId", "mediaId")],
)
data class MediaConceptRow(
    val mediaId: Long,
    val conceptId: String,
    val displayName: String,
    val score: Float,
    val source: String,
)

@Dao
internal interface MediaConceptDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun write(rows: List<MediaConceptRow>)

    @Query("DELETE FROM media_concept WHERE mediaId = :mediaId")
    suspend fun delete(mediaId: Long)

    /** hotfix.15: batch cleanup for the explicit "clear then retag" mode. */
    @Query("DELETE FROM media_concept WHERE mediaId IN (SELECT id FROM media WHERE trashedAt = 0)")
    suspend fun deleteAllActive()

    @Query("DELETE FROM media_concept WHERE mediaId IN (SELECT id FROM media WHERE trashedAt = 0) AND source != 'manual'")
    suspend fun deleteAllActiveAuto()

    @Query("DELETE FROM media_concept WHERE mediaId IN (:ids)")
    suspend fun deleteSelected(ids: List<Long>)

    @Query("DELETE FROM media_concept WHERE mediaId IN (:ids) AND source != 'manual'")
    suspend fun deleteSelectedAuto(ids: List<Long>)

    @Query("SELECT * FROM media_concept WHERE mediaId = :mediaId")
    suspend fun read(mediaId: Long): List<MediaConceptRow>

    @Query(
        "SELECT DISTINCT mt.mediaId FROM media_tag mt WHERE mt.mediaId > :afterId " +
            "AND NOT EXISTS (SELECT 1 FROM media_concept mc WHERE mc.mediaId = mt.mediaId) " +
            "ORDER BY mt.mediaId LIMIT 200",
    )
    suspend fun unindexed(afterId: Long): List<Long>

    @Query("SELECT DISTINCT mediaId FROM media_concept WHERE mediaId IN (:ids)")
    suspend fun alreadyIndexed(ids: List<Long>): List<Long>

    @Query("SELECT * FROM media_tag WHERE mediaId IN (:ids)")
    suspend fun tags(ids: List<Long>): List<MediaTagEntity>
}

internal fun List<MediaConceptRow>.toConceptJson(): JSONArray = JSONArray(map { row ->
    JSONObject().put("id", row.conceptId).put("name", row.displayName)
        .put("score", row.score.toDouble()).put("source", row.source)
})

internal fun parseConceptRows(array: JSONArray?): List<MediaConceptRow> {
    if (array == null) return emptyList()
    return (0 until array.length()).mapNotNull { index ->
        val entry = array.optJSONObject(index) ?: return@mapNotNull null
        val id = entry.optString("id")
        val name = entry.optString("name")
        val score = entry.optDouble("score", 1.0).toFloat()
        if (id.isBlank() || name.isBlank() || !score.isFinite()) return@mapNotNull null
        MediaConceptRow(0, id, name, score.coerceIn(0f, 1f), entry.optString("source", "auto"))
    }
}
