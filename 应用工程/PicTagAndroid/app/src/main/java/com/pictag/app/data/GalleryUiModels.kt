package com.pictag.app.data

import androidx.compose.runtime.Immutable

const val TRASH_RETENTION_DAYS = 30
const val TRASH_RETENTION_MS = TRASH_RETENTION_DAYS * 24L * 60 * 60 * 1000
private const val DAY_MS = 24L * 60 * 60 * 1000

@Immutable
data class MediaItem(
    val id: Long,
    val name: String,
    val type: String,
    val tags: List<String>,
    val isR18: Boolean,
    val timestamp: Long,
    val favorite: Boolean,
    val durationMs: Long? = null,
    val trashedAt: Long = 0,
    val perceptualHash: String? = null,
    val entity: MediaEntity,
    val tagCount: Int = tags.size,
    val semanticMatchMs: Long? = null,
) {
    val aspectRatio: Float
        get() {
            val w = entity.width
            val h = entity.height
            return if (w > 0 && h > 0) {
                (w.toFloat() / h.toFloat()).coerceIn(0.60f, 1.65f)
            } else {
                1f
            }
        }
}

fun MediaItem.trashDaysLeft(
    now: Long = System.currentTimeMillis(),
    retentionDays: Int = TRASH_RETENTION_DAYS,
): Int {
    if (trashedAt <= 0) return 0
    val retentionMs = retentionDays.coerceIn(1, 365) * 24L * DAY_MS
    val remaining = retentionMs - (now - trashedAt).coerceAtLeast(0)
    return ((remaining.coerceAtLeast(0) + DAY_MS - 1) / DAY_MS).toInt()
}

@Immutable
data class Album(
    val id: Long,
    val name: String,
    val itemIds: List<Long>,
    val coverMediaId: Long? = null,
    val sortMode: String = "natural",
    val readMode: String = "standard",
    val lastReadMediaId: Long? = null,
    val lastReadIndex: Int = 0,
    val clusterKind: String? = null,
    val collapseInGallery: Boolean = false,
    /** 本文件夹独立排版：staggered / grid / list（v11，不再全局共用）。 */
    val layoutMode: String = "grid",
    /** 本文件夹独立列数；0 = 跟随全局设置。 */
    val gridColumns: Int = 0,
    /** 创建时间：相册主列表默认按它倒序（新文件夹置顶）。 */
    val createdAt: Long = 0L,
)

fun sortAlbumEntities(
    items: List<MediaEntity>,
    links: List<AlbumMediaCrossRef>,
    sortMode: String,
): List<MediaEntity> {
    if (items.size <= 1) return items
    return when (sortMode) {
        "time_asc" -> items.sortedWith(
            compareBy<MediaEntity> { it.takenAt }
                .thenBy(NaturalSort.FilenameComparator) { it.displayName }
                .thenBy { it.id },
        )
        "time_desc" -> items.sortedWith(
            compareByDescending<MediaEntity> { it.takenAt }
                .thenBy(NaturalSort.FilenameComparator) { it.displayName }
                .thenBy { it.id },
        )
        "added" -> {
            val addedMap = links.associate { it.mediaId to it.addedAt }
            items.sortedWith(
                compareBy<MediaEntity> { addedMap[it.id] ?: 0L }
                    .thenBy { it.id },
            )
        }
        else -> items.sortedWith(
            compareBy<MediaEntity, String>(NaturalSort.FilenameComparator) { it.displayName }
                .thenBy { it.takenAt }
                .thenBy { it.id },
        )
    }
}

@Immutable
data class SmartAlbum(
    val id: Long,
    val name: String,
    val filter: MediaFilterState,
    val createdAt: Long = 0L,
)

@Immutable
data class ViewedMediaEntry(
    val item: MediaItem,
    val viewedAt: Long,
)

fun MediaEntity.toUi(): MediaItem = MediaItem(
    id = id,
    name = displayName,
    type = mediaType,
    tags = tagList(),
    isR18 = isR18,
    timestamp = takenAt,
    favorite = favorite,
    durationMs = durationMs,
    trashedAt = trashedAt,
    perceptualHash = perceptualHash,
    entity = this,
)


data class GalleryGridRow(
    val id: Long,
    val displayName: String,
    val mimeType: String,
    val mediaType: String,
    val encryptedThumbName: String?,
    val sizeBytes: Long,
    val width: Int,
    val height: Int,
    val durationMs: Long?,
    val takenAt: Long,
    val importedAt: Long,
    val isR18: Boolean,
    val favorite: Boolean,
    val tagStatus: String,
    val tagsUpdatedAt: Long,
    val tagOne: String?,
    val tagTwo: String?,
    val tagCount: Int,
) {
    fun toUi(): MediaItem = MediaItem(
        id = id, name = displayName, type = mediaType, tags = listOfNotNull(tagOne, tagTwo),
        isR18 = isR18, timestamp = takenAt, favorite = favorite, durationMs = durationMs, tagCount = tagCount,
        entity = MediaEntity(
            id = id, displayName = displayName, mimeType = mimeType, mediaType = mediaType,
            encryptedName = "", encryptedThumbName = encryptedThumbName, sizeBytes = sizeBytes,
            width = width, height = height, durationMs = durationMs, takenAt = takenAt, importedAt = importedAt,
            isR18 = isR18, favorite = favorite, tagStatus = tagStatus, tagsUpdatedAt = tagsUpdatedAt,
        ),
    )
}
