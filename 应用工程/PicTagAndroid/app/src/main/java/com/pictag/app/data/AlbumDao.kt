package com.pictag.app.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

data class MediaAlbumNameRow(
    val mediaId: Long,
    val albumName: String,
)

@Dao
interface AlbumDao {
    @Transaction
    @Query("SELECT * FROM albums ORDER BY createdAt ASC")
    fun observeAlbums(): Flow<List<AlbumWithItems>>

    @Query("SELECT * FROM albums ORDER BY createdAt ASC")
    suspend fun allAlbumsOnce(): List<AlbumEntity>

    @Transaction
    @Query("SELECT * FROM albums ORDER BY createdAt ASC")
    suspend fun allAlbumsWithItemsOnce(): List<AlbumWithItems>

    @Transaction
    @Query("SELECT * FROM albums WHERE id = :albumId")
    suspend fun albumWithItemsOnce(albumId: Long): AlbumWithItems?

    @Query("SELECT * FROM albums WHERE name = :name LIMIT 1")
    suspend fun findByName(name: String): AlbumEntity?

    @Query(
        "SELECT am.mediaId AS mediaId, a.name AS albumName " +
            "FROM album_media am INNER JOIN albums a ON a.id = am.albumId",
    )
    suspend fun allMediaAlbumNames(): List<MediaAlbumNameRow>

    @Query(
        "SELECT a.name FROM albums a " +
            "INNER JOIN album_media am ON a.id = am.albumId " +
            "WHERE am.mediaId = :mediaId ORDER BY a.createdAt ASC",
    )
    suspend fun albumNamesForMedia(mediaId: Long): List<String>

    @Insert
    suspend fun insert(album: AlbumEntity): Long

    @Query("UPDATE albums SET name = :name WHERE id = :albumId")
    suspend fun renameAlbum(albumId: Long, name: String)

    @Query("UPDATE albums SET coverMediaId = :coverMediaId WHERE id = :albumId")
    suspend fun setAlbumCover(albumId: Long, coverMediaId: Long?)

    @Query("UPDATE albums SET sortMode = :sortMode WHERE id = :albumId")
    suspend fun setAlbumSortMode(albumId: Long, sortMode: String)

    @Query("UPDATE albums SET readMode = :readMode WHERE id = :albumId")
    suspend fun setAlbumReadMode(albumId: Long, readMode: String)

    @Query("UPDATE albums SET lastReadMediaId = :mediaId, lastReadIndex = :index WHERE id = :albumId")
    suspend fun updateAlbumReadProgress(albumId: Long, mediaId: Long?, index: Int)

    @Query("UPDATE albums SET clusterKind = :clusterKind, collapseInGallery = :collapseInGallery WHERE id = :albumId")
    suspend fun updateClusterMeta(albumId: Long, clusterKind: String?, collapseInGallery: Boolean)

    /** 每个文件夹独立排版（v11）。 */
    @Query("UPDATE albums SET layoutMode = :layoutMode WHERE id = :albumId")
    suspend fun setAlbumLayoutMode(albumId: Long, layoutMode: String)

    /** 每个文件夹独立列数（v11）；0 = 跟随全局。 */
    @Query("UPDATE albums SET gridColumns = :columns WHERE id = :albumId")
    suspend fun setAlbumGridColumns(albumId: Long, columns: Int)

    /** 主页堆叠开关（v11 起在文件夹菜单里显式可切换）。 */
    @Query("UPDATE albums SET collapseInGallery = :enabled WHERE id = :albumId")
    suspend fun setCollapseInGallery(albumId: Long, enabled: Boolean)

    // ── 已识别的漫画/条漫/差分分组持久化（v11，#3）─────────────────────
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSeriesGroups(groups: List<SeriesGroupEntity>)

    @Query("SELECT * FROM series_groups ORDER BY detectedAt DESC")
    suspend fun allSeriesGroupsOnce(): List<SeriesGroupEntity>

    @Query("SELECT * FROM series_groups WHERE signature = :signature LIMIT 1")
    suspend fun findSeriesGroup(signature: String): SeriesGroupEntity?

    @Query("UPDATE series_groups SET albumId = :albumId WHERE signature = :signature")
    suspend fun bindSeriesGroupToAlbum(signature: String, albumId: Long)

    @Query("DELETE FROM series_groups WHERE signature = :signature")
    suspend fun deleteSeriesGroup(signature: String)

    @Query("DELETE FROM series_groups WHERE signature IN (:signatures)")
    suspend fun deleteSeriesGroups(signatures: List<String>)

    /** 徽标只读持久化候选数：不在 Compose 组合过程中触发全库扫描（WP4 7.5）。 */
    @Query("SELECT COUNT(*) FROM series_groups")
    fun observeSeriesGroupCount(): Flow<Int>

    /** 用本次投影结果替换旧结果：早于 [cutoff] 的记录已不在当前候选中。 */
    @Query("DELETE FROM series_groups WHERE detectedAt < :cutoff")
    suspend fun deleteSeriesGroupsBefore(cutoff: Long)

    @Query("SELECT * FROM album_media WHERE mediaId IN (:mediaIds)")
    suspend fun seriesAlbumLinks(mediaIds: List<Long>): List<AlbumMediaCrossRef>

    @Query("SELECT mediaId FROM album_media WHERE albumId = :albumId")
    suspend fun mediaIdsForAlbum(albumId: Long): List<Long>

    @Query("DELETE FROM albums WHERE id = :albumId")
    suspend fun deleteAlbum(albumId: Long)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun link(ref: AlbumMediaCrossRef)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun linkBatch(refs: List<AlbumMediaCrossRef>)

    @Query("DELETE FROM album_media WHERE albumId = :albumId AND mediaId = :mediaId")
    suspend fun unlink(albumId: Long, mediaId: Long)

    @Query("DELETE FROM album_media WHERE albumId = :albumId AND mediaId IN (:mediaIds)")
    suspend fun unlinkBatch(albumId: Long, mediaIds: List<Long>)

    @Query("DELETE FROM album_media WHERE mediaId = :mediaId")
    suspend fun unlinkAllForMedia(mediaId: Long)

    @Query("SELECT EXISTS(SELECT 1 FROM album_media WHERE albumId = :albumId AND mediaId = :mediaId)")
    suspend fun isLinked(albumId: Long, mediaId: Long): Boolean

    // Smart Dynamic Collections (v6)
    @Query("SELECT * FROM smart_albums ORDER BY createdAt DESC")
    fun observeSmartAlbums(): Flow<List<SmartAlbumEntity>>

    @Query("SELECT * FROM smart_albums ORDER BY createdAt ASC")
    suspend fun allSmartAlbumsOnce(): List<SmartAlbumEntity>

    @Query("SELECT * FROM smart_albums WHERE name = :name LIMIT 1")
    suspend fun findSmartByName(name: String): SmartAlbumEntity?

    @Insert
    suspend fun insertSmart(album: SmartAlbumEntity): Long

    @Query("UPDATE smart_albums SET name = :name, filterJson = :filterJson WHERE id = :id")
    suspend fun updateSmart(id: Long, name: String, filterJson: String)

    @Query("UPDATE smart_albums SET name = :name WHERE id = :id")
    suspend fun renameSmart(id: Long, name: String)

    @Query("DELETE FROM smart_albums WHERE id = :id")
    suspend fun deleteSmart(id: Long)
}
