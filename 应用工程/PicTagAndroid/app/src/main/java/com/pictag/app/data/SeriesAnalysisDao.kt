package com.pictag.app.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.ForeignKey
import java.nio.ByteBuffer
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import org.json.JSONArray
import org.json.JSONObject

@Entity(tableName = "series_snapshot")
internal data class SeriesSnapshotRow(@PrimaryKey val slot: Int = 0, val stamp: String, val groups: String)

@Entity(tableName = "series_verification")
internal data class SeriesVerificationRow(@PrimaryKey val fingerprint: String, val groups: String, val checkedAt: Long)

@Entity(
    tableName = "analysis_feature",
    foreignKeys = [ForeignKey(
        entity = MediaEntity::class,
        parentColumns = ["id"],
        childColumns = ["mediaId"],
        onDelete = ForeignKey.CASCADE,
    )],
)
internal data class SeriesFeatureRow(@PrimaryKey val mediaId: Long, val revision: String, val descriptor: ByteArray)

internal class SeriesDescriptor(
    val blocks: FloatArray,
    val top: FloatArray,
    val bottom: FloatArray,
    val gutter: Float,
) {
    fun encode(): ByteArray {
        val buffer = ByteBuffer.allocate((blocks.size + top.size + bottom.size + 1) * 4)
        buffer.asFloatBuffer().put(blocks).put(top).put(bottom).put(gutter)
        return buffer.array()
    }

    companion object {
        private const val BLOCKS = MangaContinuityAnalyzer.BLOCK_GRID * MangaContinuityAnalyzer.BLOCK_GRID * 4
        private const val EDGE = MangaContinuityAnalyzer.EDGE_TARGET_WIDTH * 3

        fun read(bytes: ByteArray): SeriesDescriptor? {
            if (bytes.size != (BLOCKS + EDGE * 2 + 1) * 4) return null
            val input = ByteBuffer.wrap(bytes).asFloatBuffer()
            fun floats(count: Int) = FloatArray(count).also { input.get(it) }
            return SeriesDescriptor(floats(BLOCKS), floats(EDGE), floats(EDGE), input.get())
        }

        fun compute(pixels: IntArray, width: Int, height: Int) = with(MangaContinuityAnalyzer) {
            SeriesDescriptor(
                describeBlocks(resizeToBlockSide(pixels, width, height)),
                edgeProfile(pixels, width, height, fromTop = true),
                edgeProfile(pixels, width, height, fromTop = false),
                gutterRatio(toGrayscale(pixels), width, height),
            )
        }
    }
}

@Dao
internal interface SeriesAnalysisDao {
    @Query("SELECT descriptor FROM analysis_feature WHERE mediaId = :id AND revision = :revision")
    suspend fun descriptor(id: Long, revision: String): ByteArray?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveFeatures(rows: List<SeriesFeatureRow>)

    @Query("DELETE FROM analysis_feature")
    suspend fun clearFeatures()

    @Query("SELECT * FROM series_snapshot WHERE slot = 0")
    suspend fun published(): SeriesSnapshotRow?

    /** Slot 1 belongs to manual decisions and survives detector refreshes. */
    @Query("SELECT groups FROM series_snapshot WHERE slot = 1")
    suspend fun splits(): String?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun publish(row: SeriesSnapshotRow)

    @Query("SELECT groups FROM series_verification WHERE fingerprint = :fingerprint")
    suspend fun verification(fingerprint: String): String?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun store(row: SeriesVerificationRow)

    @Query("SELECT * FROM series_verification WHERE fingerprint IN (:keys)")
    suspend fun checkedPairs(keys: List<String>): List<SeriesVerificationRow>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun storePairs(results: List<SeriesVerificationRow>)

    @Query(
        "DELETE FROM series_verification WHERE fingerprint NOT IN " +
            "(SELECT fingerprint FROM series_verification ORDER BY checkedAt DESC, rowid DESC LIMIT 8192)",
    )
    suspend fun trim()

    @Query("DELETE FROM series_verification")
    suspend fun reset()
}

internal object SeriesAnalysisCodec {
    fun splitKey(candidate: SeriesClusterCandidate): String =
        candidate.kind.name + ":" + candidate.items.map { it.id }.sorted().joinToString(",")

    fun partition(candidate: SeriesClusterCandidate, decisions: JSONObject): List<SeriesClusterCandidate> {
        if (decisions.length() == 0) return listOf(candidate)
        val key = splitKey(candidate)
        val ids = decisions.optJSONArray(key) ?: return listOf(candidate)
        val chosen = (0 until ids.length()).mapTo(HashSet()) { ids.getLong(it) }
        val (kept, other) = candidate.items.partition { it.id in chosen }
        if (kept.size < 2 || other.isEmpty()) return listOf(candidate)
        return listOf(kept, other).filter { it.size >= 2 }.mapIndexed { index, members ->
            candidate.copy(
                items = members,
                suggestedName = if (index == 0) candidate.suggestedName else candidate.suggestedName + " (2)",
                reason = if (other.size == 1) "已手动移出 1 项" else "已手动拆分",
                splitSource = key,
            )
        }
    }

    fun encode(groups: List<SeriesClusterCandidate>): String = JSONArray().apply {
        for (group in groups) put(JSONObject().apply {
            put("id", group.signature)
            put("kind", group.kind.name)
            put("name", group.suggestedName)
            put("reason", group.reason)
            put("items", JSONArray(group.items.map { it.id }))
            put("filename", group.isFilenameMatched)
            put("group", group.stableGroupKey)
            put("set", group.memberSetHash)
            put("version", group.detectorVersion)
        })
    }.toString()

    fun ids(groups: JSONArray): Set<Long> {
        return buildSet {
            for (g in 0 until groups.length()) {
                val members = groups.getJSONObject(g).getJSONArray("items")
                for (i in 0 until members.length()) add(members.getLong(i))
            }
        }
    }

    fun decode(payload: String, media: Map<Long, MediaEntity>): List<SeriesClusterCandidate> =
        decode(JSONArray(payload), media)

    fun decode(groups: JSONArray, media: Map<Long, MediaEntity>): List<SeriesClusterCandidate> {
        return (0 until groups.length()).mapNotNull { i ->
            val group = groups.getJSONObject(i)
            val ids = group.getJSONArray("items")
            val kind = SeriesClusterKind.valueOf(group.getString("kind"))
            val members = (0 until ids.length()).mapNotNull { row -> media[ids.getLong(row)] }
            if (members.size < 2) {
                return@mapNotNull null
            }
            SeriesClusterCandidate(
                signature = group.getString("id"),
                kind = kind,
                suggestedName = group.getString("name"),
                reason = group.getString("reason"),
                items = members,
                isFilenameMatched = group.getBoolean("filename"),
                stableGroupKey = group.getString("group"),
                memberSetHash = group.getString("set"),
                detectorVersion = group.getInt("version"),
            )
        }
    }
}
