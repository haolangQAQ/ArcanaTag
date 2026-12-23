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
        // v13：来源查询（导入预筛 / 外链校验）不再全表扫描。
        Index("sourceUri"),
        // v13：精确像素证据按「算法版本 + 哈希值」归组。
        Index(value = ["pixelHashVersion", "pixelHash"]),
        // v15：「按打标顺序（最新优先）」排序。
        Index("taggedAt"),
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
    val manualR18: Boolean? = null,
    val modelR18: Boolean? = null,
    @ColumnInfo(defaultValue = "0") val ratingEditedAt: Long = 0,
    @ColumnInfo(defaultValue = "0") val ratingReview: Boolean = false,
    /** hotfix.15: current isR18 is carried over from a previous result, not a new conclusion. */
    @ColumnInfo(defaultValue = "0") val ratingStale: Boolean = false,
    @ColumnInfo(defaultValue = "'[]'") val sampledMsJson: String = "[]",
    @ColumnInfo(defaultValue = "'[]'") val timedTagsJson: String = "[]",
    // ── v13 精确像素证据（与 perceptualHash 的「视觉近似」永久分离）──────────
    /** 全分辨率规范化解码像素哈希（十六进制）；null = 尚未计算或无法计算。 */
    val pixelHash: String? = null,
    /** 算法标识，见 [PixelHash.ALGORITHM_ID]；与 [pixelHashVersion] 一起构成哈希口径。 */
    @ColumnInfo(defaultValue = "0") val pixelHashAlgorithm: Int = 0,
    /** 规范化版本；不同版本之间禁止直接比较。 */
    @ColumnInfo(defaultValue = "0") val pixelHashVersion: Int = 0,
    /** 计算状态，见 [PixelHashStatus]。 */
    @ColumnInfo(defaultValue = "0") val pixelHashStatus: Int = 0,
    /** 失败/不支持的原因分类，见 [PixelHashError]。 */
    @ColumnInfo(defaultValue = "0") val pixelHashError: Int = 0,
    /** 计算时源内容的 [contentHash] 版本（内容变化后旧哈希自动失效）。 */
    @ColumnInfo(defaultValue = "0") val pixelHashSourceVersion: Long = 0,
    /**
     * 最近一次**完成打标**的时间戳（自动 / 手动都算）。
     *
     * 与 [tagsUpdatedAt] 的区别：后者参与跨端同步的新旧比较，会被导入/合并/清空反复写；
     * 这里只关心「这张图什么时候被打过标」，专门用于「按打标顺序（最新优先）」排序。
     * 0 = 从未打标。
     */
    @ColumnInfo(defaultValue = "0") val taggedAt: Long = 0,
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
        Index("visualEngineId"),
    ],
)
data class MediaAiFeatureEntity(
    @PrimaryKey val mediaId: Long,
    /**
     * 语义向量：现役来自主模型 `emb_sem`（768 维 Float16 = 1536 B）。
     *
     * 列名沿用历史 `siglipVec` 以免触发无谓的表重建，但**内容不是 SigLIP/Chinese-CLIP**；
     * 旧 512/768 维遗留数据由 v10→v11 迁移清空。
     */
    val siglipVec: ByteArray? = null,
    /**
     * 视觉/差分向量：现役来自主模型 `emb_vis`（1024 维 Float16 = 2048 B）。
     *
     * 列名沿用历史 `dinov2Vec`，内容并非 DINOv2-Small 384 维。
     */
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
    /**
     * 产出本行 `siglipVec`/`dinov2Vec` 的视觉引擎 id（见 [AiEngineRegistry]）。
     *
     * `''` = v14 之前的旧口径，来源未知。切换引擎后，旧 id 的行必须视为"向量需重算"，
     * 否则会把两个不同模型产出的向量混在一个空间里比较。
     */
    @ColumnInfo(defaultValue = "") val visualEngineId: String = "",
    /** 产出本行 `siglipVec` 的文本引擎 id；`''` = 旧 512 维链路或未使用文本塔。 */
    @ColumnInfo(defaultValue = "") val textEngineId: String = "",
    val sceneVectors: ByteArray? = null,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is MediaAiFeatureEntity) return false
        return mediaId == other.mediaId &&
            sceneVectors.contentEquals(other.sceneVectors) &&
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
            updatedAt == other.updatedAt &&
            visualEngineId == other.visualEngineId &&
            textEngineId == other.textEngineId
    }

    override fun hashCode(): Int {
        var result = mediaId.hashCode()
        result = 31 * result + (sceneVectors?.contentHashCode() ?: 0)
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
        result = 31 * result + visualEngineId.hashCode()
        result = 31 * result + textEngineId.hashCode()
        return result
    }
}

@Immutable
data class AiFeatureSummary(
    val mediaId: Long,
    val faceCenterX: Float? = null,
    val faceCenterY: Float? = null,
    val faceBoxNorm: String? = null,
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
 *
 * v13 起把「组身份」和「成员集合版本」拆开（WP4 7.3）：
 * - [stableGroupKey]：尽量稳定的组身份，不由当前 kind 或完整成员列表单独决定；
 * - [memberSetHash]：当前排序/成员集合的版本；
 * - [detectorVersion]：生成该结果的算法版本；
 * - [ignoredMemberSetHash]：被忽略时的成员快照，用于「新增成员只提示增量」。
 */
@Entity(
    tableName = "series_groups",
    indices = [Index("signature"), Index("albumId"), Index("detectedAt"), Index("stableGroupKey")],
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
    @ColumnInfo(defaultValue = "") val stableGroupKey: String = "",
    @ColumnInfo(defaultValue = "") val memberSetHash: String = "",
    @ColumnInfo(defaultValue = "0") val detectorVersion: Int = 0,
    @ColumnInfo(defaultValue = "") val ignoredMemberSetHash: String = "",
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
