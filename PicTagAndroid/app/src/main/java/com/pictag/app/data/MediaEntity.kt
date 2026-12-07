package com.pictag.app.data

import androidx.compose.runtime.Immutable
import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Junction
import androidx.room.PrimaryKey
import androidx.room.Relation
import org.json.JSONArray
import org.json.JSONObject

@Immutable
@Entity(
    tableName = "media",
    indices = [
        Index("takenAt"),
        Index("favorite"),
        Index("tagStatus"),
        Index("contentHash"),
        Index("trashedAt"),
        Index("needsReview"),
        Index("perceptualHash"),
    ],
)
data class MediaEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val displayName: String,
    val mimeType: String,
    val mediaType: String, // image / video
    val encryptedName: String,
    val encryptedThumbName: String?,
    val sizeBytes: Long,
    val width: Int,
    val height: Int,
    val durationMs: Long?,
    val takenAt: Long,
    val importedAt: Long,
    val isR18: Boolean = false,
    val favorite: Boolean = false,
    val tagsJson: String = "[]",
    val tagStatus: String = "pending", // pending / done / error
    val contentHash: String? = null,
    @ColumnInfo(defaultValue = "0") val tagsUpdatedAt: Long = 0,
    @ColumnInfo(defaultValue = "0") val trashedAt: Long = 0,
    @ColumnInfo(defaultValue = "0") val needsReview: Boolean = false,
    @ColumnInfo(defaultValue = "[]") val lowConfidenceTagsJson: String = "[]",
    val perceptualHash: String? = null,
    @ColumnInfo(defaultValue = "0") val collectionsUpdatedAt: Long = 0,
    @ColumnInfo(defaultValue = "[]") val suppressedTagsJson: String = "[]",
    val sourceUri: String? = null,
)

val MediaEntity.isExternalLink: Boolean
    get() = !sourceUri.isNullOrBlank() && encryptedName.isBlank()

@Entity(
    tableName = "media_tag",
    primaryKeys = ["mediaId", "tag"],
    foreignKeys = [
        ForeignKey(
            entity = MediaEntity::class,
            parentColumns = ["id"],
            childColumns = ["mediaId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("tag"), Index("mediaId")],
)
data class MediaTagEntity(
    val mediaId: Long,
    val tag: String,
    @ColumnInfo(defaultValue = "1.0") val confidence: Float = 1.0f,
    @ColumnInfo(defaultValue = "auto") val source: String = "auto",
)

data class LowConfidenceTag(
    val tag: String,
    val score: Float,
)

@Entity(tableName = "albums")
data class AlbumEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val createdAt: Long,
    val coverMediaId: Long? = null,
    @ColumnInfo(defaultValue = "'natural'") val sortMode: String = "natural",
    @ColumnInfo(defaultValue = "'standard'") val readMode: String = "standard",
    val lastReadMediaId: Long? = null,
    @ColumnInfo(defaultValue = "0") val lastReadIndex: Int = 0,
    val clusterKind: String? = null,
    @ColumnInfo(defaultValue = "0") val collapseInGallery: Boolean = false,
    /** 本文件夹独立排版：`staggered` 画廊瀑布流 / `grid` 方格 / `list` 列表。 */
    @ColumnInfo(defaultValue = "'grid'") val layoutMode: String = "grid",
    /** 本文件夹独立列数；0 = 跟随全局设置。 */
    @ColumnInfo(defaultValue = "0") val gridColumns: Int = 0,
)

@Immutable
@Entity(
    tableName = "view_history",
    foreignKeys = [
        ForeignKey(
            entity = MediaEntity::class,
            parentColumns = ["id"],
            childColumns = ["mediaId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("viewedAt")],
)
data class ViewHistoryEntity(
    @PrimaryKey val mediaId: Long,
    val viewedAt: Long,
)

@Immutable
@Entity(
    tableName = "media_ai_features",
    foreignKeys = [
        ForeignKey(
            entity = MediaEntity::class,
            parentColumns = ["id"],
            childColumns = ["mediaId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index("aestheticScore"),
        Index("faceCount"),
    ],
)
data class MediaAiFeatureEntity(
    @PrimaryKey val mediaId: Long,
    /** 语义向量：Chinese-CLIP 512 维 Float16（1024 B）。旧 SigLIP2 768 维数据由 v11 迁移清空。 */
    val siglipVec: ByteArray? = null,
    /** 视觉/差分向量：DINOv2-Small 384 维 Float16（768 B）。 */
    val dinov2Vec: ByteArray? = null,
    val wdJtpSparse: ByteArray? = null,
    val blockHash: ByteArray? = null,
    val faceCenterX: Float? = null,
    val faceCenterY: Float? = null,
    val faceBoxNorm: String? = null,
    @ColumnInfo(defaultValue = "0") val faceCount: Int = 0,
    @ColumnInfo(defaultValue = "0.0") val aestheticScore: Float = 0f,
    @ColumnInfo(defaultValue = "0.0") val textRatio: Float = 0f,
    @ColumnInfo(defaultValue = "0") val stageMask: Int = 0,
    @ColumnInfo(defaultValue = "0") val updatedAt: Long = 0L,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is MediaAiFeatureEntity) return false
        return mediaId == other.mediaId &&
            siglipVec.contentEquals(other.siglipVec) &&
            dinov2Vec.contentEquals(other.dinov2Vec) &&
            wdJtpSparse.contentEquals(other.wdJtpSparse) &&
            blockHash.contentEquals(other.blockHash) &&
            faceCenterX == other.faceCenterX &&
            faceCenterY == other.faceCenterY &&
            faceBoxNorm == other.faceBoxNorm &&
            faceCount == other.faceCount &&
            aestheticScore == other.aestheticScore &&
            textRatio == other.textRatio &&
            stageMask == other.stageMask &&
            updatedAt == other.updatedAt
    }

    override fun hashCode(): Int {
        var result = mediaId.hashCode()
        result = 31 * result + (siglipVec?.contentHashCode() ?: 0)
        result = 31 * result + (dinov2Vec?.contentHashCode() ?: 0)
        result = 31 * result + (wdJtpSparse?.contentHashCode() ?: 0)
        result = 31 * result + (blockHash?.contentHashCode() ?: 0)
        result = 31 * result + (faceCenterX?.hashCode() ?: 0)
        result = 31 * result + (faceCenterY?.hashCode() ?: 0)
        result = 31 * result + (faceBoxNorm?.hashCode() ?: 0)
        result = 31 * result + faceCount
        result = 31 * result + aestheticScore.hashCode()
        result = 31 * result + textRatio.hashCode()
        result = 31 * result + stageMask
        result = 31 * result + updatedAt.hashCode()
        return result
    }
}

@Immutable
data class AiFeatureSummary(
    val mediaId: Long,
    val faceCenterX: Float? = null,
    val faceCenterY: Float? = null,
    val faceBoxNorm: String? = null,
    val faceCount: Int = 0,
    val aestheticScore: Float = 0f,
    val textRatio: Float = 0f,
    val stageMask: Int = 0,
)

@Entity(tableName = "smart_albums")
data class SmartAlbumEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val filterJson: String,
    val createdAt: Long,
)

/**
 * 已识别的「漫画 / 条漫 / 差分 / 套图」分组结果（#3 持久化）。
 *
 * 以前只在内存里缓存，退出 App 或换页就丢，于是每次进入「套图归档」都要把全库重算一遍。
 * 现在按 [signature] 落库：只要媒体集合签名没变，直接回放上次结果；新建夹后写入 [albumId]。
 */
@Entity(
    tableName = "series_groups",
    indices = [Index("signature"), Index("albumId"), Index("detectedAt")],
)
data class SeriesGroupEntity(
    @PrimaryKey val signature: String,
    val clusterKind: String,
    val albumId: Long? = null,
    /** 成员 mediaId，逗号分隔；顺序即建议阅读顺序。 */
    val memberIds: String,
    val memberCount: Int,
    val suggestedName: String = "",
    val reason: String = "",
    val detectedAt: Long,
)

@Entity(
    tableName = "album_media",
    primaryKeys = ["albumId", "mediaId"],
    foreignKeys = [
        ForeignKey(
            entity = AlbumEntity::class,
            parentColumns = ["id"],
            childColumns = ["albumId"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = MediaEntity::class,
            parentColumns = ["id"],
            childColumns = ["mediaId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("mediaId")],
)
data class AlbumMediaCrossRef(
    val albumId: Long,
    val mediaId: Long,
    @ColumnInfo(defaultValue = "0") val addedAt: Long = 0L,
)

data class AlbumWithItems(
    @androidx.room.Embedded val album: AlbumEntity,
    @Relation(
        parentColumn = "id",
        entityColumn = "id",
        associateBy = Junction(
            value = AlbumMediaCrossRef::class,
            parentColumn = "albumId",
            entityColumn = "mediaId",
        ),
    )
    val items: List<MediaEntity>,
    @Relation(
        parentColumn = "id",
        entityColumn = "albumId",
    )
    val links: List<AlbumMediaCrossRef> = emptyList(),
)

fun tagsToJson(tags: Collection<String>): String {
    val array = JSONArray()
    tags.distinct().forEach { array.put(it) }
    return array.toString()
}

fun MediaEntity.tagList(): List<String> = try {
    val array = JSONArray(tagsJson)
    (0 until array.length()).mapNotNull { index ->
        array.optString(index).takeIf { it.isNotBlank() }
    }
} catch (_: Exception) {
    emptyList()
}

fun MediaEntity.suppressedTagList(): List<String> = try {
    val array = JSONArray(suppressedTagsJson)
    (0 until array.length()).mapNotNull { index ->
        array.optString(index).takeIf { it.isNotBlank() }
    }.distinct()
} catch (_: Exception) {
    emptyList()
}

fun lowConfidenceTagsToJson(items: Collection<LowConfidenceTag>): String {
    val array = JSONArray()
    items.distinctBy { it.tag }.forEach { item ->
        array.put(
            JSONObject()
                .put("tag", item.tag)
                .put("score", item.score.toDouble()),
        )
    }
    return array.toString()
}

fun MediaEntity.lowConfidenceTagList(): List<LowConfidenceTag> = try {
    val array = JSONArray(lowConfidenceTagsJson)
    (0 until array.length()).mapNotNull { index ->
        val obj = array.optJSONObject(index)
        if (obj != null) {
            val tag = obj.optString("tag").trim()
            val score = obj.optDouble("score", 0.0).toFloat()
            if (tag.isNotEmpty()) LowConfidenceTag(tag, score) else null
        } else {
            val raw = array.optString(index).trim()
            if (raw.isNotEmpty()) LowConfidenceTag(raw, 0f) else null
        }
    }
} catch (_: Exception) {
    emptyList()
}
