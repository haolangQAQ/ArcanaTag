package com.pictag.app.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.LruCache
import android.webkit.MimeTypeMap
import androidx.documentfile.provider.DocumentFile
import com.pictag.app.AppLogger
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.room.withTransaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.DigestInputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONObject
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.sqrt

data class ImportProgress(
    val current: Int,
    val total: Int,
    val fileName: String,
    val fraction: Float,
    val phase: String = "importing",
)

data class ImportResult(
    val imported: Int,
    val failed: Int,
    val errors: List<String>,
    val successUris: List<Uri>,
    val skippedDuplicates: Int = 0,
    val skippedUnsupported: Int = 0,
    val importedIds: List<Long> = emptyList(),
    val safeToDeleteUris: List<Uri> = emptyList(),
)

sealed class PlaybackVideoSource : Closeable {
    class StreamingPtG3(val file: File, val crypto: CryptoManager) : PlaybackVideoSource() {
        override fun close() = Unit
    }

    class ExternalUri(val uri: Uri) : PlaybackVideoSource() {
        override fun close() = Unit
    }

    class TempFile(val file: File) : PlaybackVideoSource() {
        override fun close() {
            runCatching { file.delete() }
        }
    }
}

data class ExportBatchResult(
    val exported: Int,
    val failed: Int,
    val errors: List<String>,
)

data class TaggingProgress(
    val processed: Int,
    val total: Int,
    val fileName: String,
    val fraction: Float,
    val phase: String = "tagging",
    val etaMs: Long? = null,
    val stage: String = "",
    val failedCount: Int = 0,
)

data class TaggingFailureItem(
    val fileName: String,
    val reason: String,
)

data class TaggingSummary(
    val tagged: Int,
    val failed: Int,
    val errors: List<String>,
    val memoryDowngraded: Boolean = false,
    val cancelled: Boolean = false,
    val failures: List<TaggingFailureItem> = emptyList(),
    /**
     * 本次真正入队的 mediaId（= 调用方给的目标 id ∩ 未打标）。
     * 导入链路用它自证“只打了新图”，单测也断言这个集合。
     */
    val enqueuedIds: List<Long> = emptyList(),
    val timedOut: Int = 0,
    val abortedByConsecutiveFailures: Boolean = false,
    val consecutiveFailures: Int = 0,
    val consecutiveFailureLimit: Int = MediaRepository.MAX_CONSECUTIVE_FAILURES,
    val suspectFreeze: Boolean = false,
    val totalFrozenGapMs: Long = 0L,
    val errorReportLogged: Boolean = false,
    /** 明确跳过的项数（打标期间被删除 / 已缓存）。 */
    val skipped: Int = 0,
    /** worker 线程是否真的已终止（不再用固定等待时间假装"资源已释放"）。 */
    val workerTerminated: Boolean = true,
    /** 原生调用不可中断：worker 未停或 in-flight 推理仍活跃。 */
    val resourceStuck: Boolean = false,
)

data class EncryptionOptimizationResult(
    val migrated: Int,
    val failed: Int,
)

data class StorageSlimResult(
    val processed: Int,
    val converted: Int,
    val bytesSaved: Long,
)

data class StorageSlimPreview(
    val thumbCandidates: Int = 0,
    val largePngCount: Int = 0,
    val largePngBytes: Long = 0L,
)

data class SemanticSearchHit(
    val item: MediaItem,
    val score: Float,
)

/** 语义检索实际走了哪条链路（WP5 8.1）。 */
enum class SemanticSearchMode {
    /** 图像/文本向量同空间，语义排序真实有效。 */
    FULL,

    /** 图像 768 维 vs 文本 512 维：向量不兼容，已显式降级为标签搜索。 */
    LEXICAL_ONLY_INCOMPATIBLE,

    /** 文本塔不可用（模型未加载/分词失败）：只能标签搜索。 */
    LEXICAL_ONLY_NO_TEXT_TOWER,

    /** 空查询。 */
    LEXICAL_ONLY_NO_QUERY,
    ;

    val semanticActive: Boolean get() = this == FULL
}

data class SemanticSearchOutcome(
    val hits: List<SemanticSearchHit>,
    val mode: SemanticSearchMode,
) {
    val semanticActive: Boolean get() = mode.semanticActive
}

class TaggingTimeoutException(
    val itemName: String,
    val idleMs: Long,
    val activeElapsedMs: Long = idleMs,
    val wallElapsedMs: Long = idleMs,
    val frozenGapMs: Long = 0L,
    val freezeCount: Int = 0,
    val mediaId: Long = -1L,
    val suspectFreeze: Boolean = frozenGapMs > 0L,
    val cpuElapsedMs: Long = -1L,
) : RuntimeException(
    if (suspectFreeze || frozenGapMs > 0L) {
        "「$itemName」处理超时（活跃 ${activeElapsedMs / 1000}s，挂钟 ${wallElapsedMs / 1000}s，冻结约 ${frozenGapMs / 1000}s）"
    } else {
        "「$itemName」处理超过 ${idleMs / 1000} 秒仍未完成，已中断"
    },
)

data class SimilarMediaMatch(
    val entity: MediaEntity,
    val distance: Int,
    val similarityPercent: Int,
)

/**
 * 查重证据类型（WP3 6.1 四类语义永久分离）。
 *
 * 只有前两类允许「保留一张、其余清理」；后两类只能用于对比、收藏与建夹。
 */
enum class DuplicateEvidence {
    /** 原始内容 SHA-256 相同。 */
    BYTE_IDENTICAL,

    /** 同算法版本下，全分辨率规范化解码像素哈希相同。 */
    NORMALIZED_PIXEL_IDENTICAL,

    /** 视觉近似（pHash / blockHash / 差分）：禁止据此删除。 */
    VISUAL_NEAR,
}

data class DuplicateScanGroup(
    val isExact: Boolean,
    val similarityPercent: Int,
    val items: List<MediaEntity>,
    val evidence: DuplicateEvidence = if (isExact) {
        DuplicateEvidence.BYTE_IDENTICAL
    } else {
        DuplicateEvidence.VISUAL_NEAR
    },
) {
    /** 是否允许提供删除入口。 */
    val deletable: Boolean
        get() = evidence == DuplicateEvidence.BYTE_IDENTICAL ||
            evidence == DuplicateEvidence.NORMALIZED_PIXEL_IDENTICAL

    val evidenceLabel: String
        get() = when (evidence) {
            DuplicateEvidence.BYTE_IDENTICAL -> "字节完全相同（SHA-256）"
            DuplicateEvidence.NORMALIZED_PIXEL_IDENTICAL -> "规范化解码像素完全相同"
            DuplicateEvidence.VISUAL_NEAR -> "视觉近似（仅参考）"
        }
}

/** 统一建夹/并入结果（WP3 6.4）。 */
enum class AlbumMergeStatus {
    SUCCESS,
    REUSED_EXISTING,
    PARTIAL,
    NO_VALID_MEMBERS,
    TARGET_INVALID,
    FAILED,
}

data class AlbumMergeResult(
    val status: AlbumMergeStatus,
    val albumId: Long? = null,
    val albumName: String = "",
    val requested: Int = 0,
    val linked: Int = 0,
    val skipped: Int = 0,
    val message: String = "",
)

data class TagRefinementSummary(
    val updatedCount: Int,
    val addedTagsCount: Int,
    val removedTagsCount: Int,
)

data class BatchAlbumCreateRequest(
    val signature: String,
    val name: String,
    val orderedIds: List<Long>,
    val readMode: String = "standard",
    val clusterKind: String? = null,
    val collapseInGallery: Boolean = false,
    val targetExistingAlbumId: Long? = null,
)

data class BatchAlbumCreateResult(
    val completedSignatures: Set<String>,
    val createdAlbumIds: List<Long>,
)

enum class CropSaveMode {
    SAVE_AS_NEW,
    OVERWRITE,
}

data class CropNormalizedRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
)

class MediaRepository(
    context: Context,
    private val database: AppDatabase,
    private val crypto: CryptoManager,
    private val autoTagger: AutoTagger,
) {
    private val mediaDao = database.mediaDao()
    private val albumDao = database.albumDao()
    private val appContext = context.applicationContext
    private val resolver = appContext.contentResolver
    private val mediaDir = File(appContext.filesDir, "media").apply { mkdirs() }
    private val thumbDir = File(appContext.filesDir, "thumbs").apply { mkdirs() }

    private val thumbCache = object : LruCache<String, Bitmap>(
        (Runtime.getRuntime().maxMemory() / 8).toInt().coerceAtLeast(8 * 1024 * 1024),
    ) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    private val fullImageCache = object : LruCache<String, Bitmap>(
        (Runtime.getRuntime().maxMemory() / 8).toInt().coerceAtLeast(12 * 1024 * 1024),
    ) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    /** 内存告急或切后台时按压力档位收缩图片 LruCache，降低后台 PSS。 */
    fun trimImageCaches(evictAll: Boolean) {
        if (evictAll) {
            fullImageCache.evictAll()
            thumbCache.evictAll()
        } else {
            fullImageCache.evictAll()
            thumbCache.trimToSize((thumbCache.maxSize() / 2).coerceAtLeast(1))
        }
    }

    // Fast scrolling otherwise starts dozens of decrypt/decode jobs at once,
    // which is both janky and a common source of temporary OOMs.
    private val thumbLoads = Semaphore(4)
    private val fullImageLoads = Semaphore(2)
    private val migrationMutex = Mutex()

    /**
     * 原始检测缓存（不含相册/忽略等 UI 投影状态）。
     *
     * 键只包含真正参与检测的输入版本：媒体成员、标签版本、特征版本、检测算法版本。
     */
    private data class RawSeriesCacheEntry(
        val signatureKey: String,
        val candidates: List<SeriesClusterCandidate>,
    )

    @Volatile
    private var cachedRawSeries: RawSeriesCacheEntry? = null

    @Volatile
    private var cachedSiglipVectors: Map<Long, ByteArray>? = null

    fun invalidateSeriesCache() {
        cachedRawSeries = null
    }

    private fun invalidateAiCaches() {
        cachedRawSeries = null
        cachedSiglipVectors = null
    }

    @Volatile
    var taggingPaused: Boolean = false

    @Volatile
    var taggingCancelled: Boolean = false

    /**
     * 暂停/取消等待。
     *
     * 取消语义按会话区分：只有**当前会话**请求取消才算用户取消；
     * 无会话时退回旧的进程级标志（兼容直接调用路径）。
     */
    private suspend fun awaitTaggingUnpaused(session: TaggingSession? = null): Boolean {
        while (true) {
            val paused = session?.isPaused ?: taggingPaused
            val cancelled = session?.isCancelRequested ?: taggingCancelled
            if (cancelled) return false
            if (!paused) return true
            delay(150)
        }
    }

    /**
     * 读取系统热状态并换算成「图间喘息间隔」。API < 29 或读不到时返回 null（不节流）。
     */
    private fun thermalGapMs(): Long? = runCatching {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.Q) return null
        val pm = appContext.getSystemService(android.content.Context.POWER_SERVICE)
            as? android.os.PowerManager ?: return null
        val status = pm.currentThermalStatus
        val gap = ThermalThrottle.gapMsFor(status)
        if (gap > 0L) {
            AppLogger.i("Thermal", "thermalStatus=$status 插入 ${gap}ms 喘息间隔")
        }
        gap.takeIf { it > 0L }
    }.getOrNull()

    private fun humanizeTaggingError(error: Throwable): String {
        val effective = if (error is RuntimeException && error !is TaggingTimeoutException && error.cause != null) {
            error.cause!!
        } else {
            error
        }
        val raw = effective.message ?: error.message.orEmpty()
        val lower = raw.lowercase()
        return when {
            effective is SecurityException ||
                "could not access" in lower ||
                "enoent" in lower ||
                "permission denial" in lower ||
                effective is java.io.FileNotFoundException ->
                "无法读取外部原文件（文件已被移动、删除，或系统临时访问权限已失效）"
            effective is OutOfMemoryError ->
                "处理该文件时手机可用内存不足，已自动跳过"
            "无法解码" in raw || "decode" in lower || "codec" in lower || "extractor" in lower ->
                "文件格式损坏或当前设备不支持该编码"
            effective is TaggingTimeoutException && (effective.suspectFreeze || effective.frozenGapMs > 0L) ->
                "检测到系统后台冻结导致超时，已自动跳过"
            "timeout" in lower || effective is TaggingTimeoutException ->
                "单项处理耗时过长，已自动跳过"
            raw.contains("content://") ->
                "无法读取所选媒体文件，请重新导入后重试"
            raw.isNotBlank() -> raw.take(120)
            else -> "处理失败（${effective.javaClass.simpleName}）"
        }
    }

    val allMedia: Flow<List<MediaEntity>> = mediaDao.observeAll()
    val favorites: Flow<List<MediaEntity>> = mediaDao.observeFavorites()
    val trashedMedia: Flow<List<MediaEntity>> = mediaDao.observeTrash()
    val albums: Flow<List<AlbumWithItems>> = albumDao.observeAlbums()
    val smartAlbums: Flow<List<SmartAlbum>> = albumDao.observeSmartAlbums().map { list ->
        list.map { row ->
            SmartAlbum(
                id = row.id,
                name = row.name,
                filter = MediaFilterState.fromJson(row.filterJson),
                createdAt = row.createdAt,
            )
        }
    }
    val tagCounts: Flow<Map<String, Int>> = mediaDao.observeTagCounts().map { rows ->
        rows.associate { it.tag to it.count }
    }
    val aiFeatureSummaries: Flow<Map<Long, AiFeatureSummary>> =
        mediaDao.observeAiFeatureSummaries().map { rows -> rows.associateBy { it.mediaId } }
    val favoriteCount: Flow<Int> = mediaDao.observeFavoriteCount()
    val vaultStats: Flow<VaultStats> = mediaDao.observeVaultStats()

    fun pagedMedia(filter: MediaFilterState): Flow<PagingData<MediaEntity>> = Pager(
        config = PagingConfig(
            pageSize = 60,
            prefetchDistance = 30,
            initialLoadSize = 120,
            enablePlaceholders = true,
        ),
        pagingSourceFactory = {
            mediaDao.pagedFiltered(MediaQueryBuilder.buildPagedQuery(filter))
        },
    ).flow

    fun observeFilteredCount(filter: MediaFilterState): Flow<Int> =
        mediaDao.observeFilteredCount(MediaQueryBuilder.buildCountQuery(filter))

    fun observeFilteredPreview(filter: MediaFilterState, limit: Int = 4): Flow<List<MediaEntity>> =
        mediaDao.observeFilteredPreview(MediaQueryBuilder.buildPreviewQuery(filter, limit))

    suspend fun filteredIds(filter: MediaFilterState): List<Long> = withContext(Dispatchers.IO) {
        mediaDao.filteredIds(MediaQueryBuilder.buildIdsQuery(filter))
    }

    suspend fun loadItemsByIds(ids: List<Long>): List<MediaItem> = withContext(Dispatchers.IO) {
        ids.mapNotNull { mediaDao.get(it)?.toUi() }
    }

    fun observeMedia(id: Long): Flow<MediaEntity?> = mediaDao.observe(id)

    /**
     * /#6/#14：单一串行导入（文件加密写入并发固定为 1），支持暂停/取消、去重预筛，
     * 以及每落库 [ImportCoordinator.TAGGING_BATCH_SIZE] 张就把 mediaId 推给打标队列。
     * 新增参数都有默认值，老的调用方与单测不受影响。
     */
    suspend fun importUris(
        uris: List<Uri>,
        options: TaggingOptions = TaggingOptions(),
        isPaused: () -> Boolean = { false },
        onBatchImported: (List<Long>) -> Unit = {},
        shouldImport: suspend (Uri, String) -> Boolean = { _, _ -> true },
        onProgress: (ImportProgress) -> Unit,
    ): ImportResult = withContext(Dispatchers.IO) {
        var imported = 0
        var failed = 0
        var skippedDuplicates = 0
        var skippedUnsupported = 0
        val errors = mutableListOf<String>()
        val successUris = mutableListOf<Uri>()
        val importedIds = mutableListOf<Long>()
        val safeToDeleteUris = mutableListOf<Uri>()
        val pendingTagBatch = ArrayList<Long>(ImportCoordinator.TAGGING_BATCH_SIZE)
        val removeSource = options.storageMode != ImportStorageMode.LINK_EXTERNAL &&
            (options.storageMode == ImportStorageMode.MOVE_ENCRYPTED || options.moveOriginals)
        val total = uris.size
        val startedAt = SystemClock.elapsedRealtime()
        AppLogger.import("start", "count=$total mode=${options.storageMode}")

        fun drainBatch() {
            if (pendingTagBatch.isEmpty()) return
            onBatchImported(pendingTagBatch.toList())
            pendingTagBatch.clear()
        }

        try {
            uris.forEachIndexed { index, uri ->
                currentCoroutineContext().ensureActive()
                // 暂停只发生在两张之间：当前这张要么已写完，要么还没开始，绝不会写一半。
                while (isPaused()) {
                    currentCoroutineContext().ensureActive()
                    delay(100)
                }
                val displayName = queryString(uri, OpenableColumns.DISPLAY_NAME)
                    ?.takeIf { it.isNotBlank() }
                    ?: (if (uri.scheme == "file") uri.path?.let { File(it).name } else null)
                        ?.takeIf { it.isNotBlank() }
                    ?: uri.lastPathSegment
                        ?.substringAfterLast('/')
                        ?.substringAfterLast('\\')
                        ?.takeIf { it.isNotBlank() }
                    ?: "导入文件_${index + 1}"
                try {
                    if (!shouldImport(uri, displayName)) {
                        skippedDuplicates++
                        // 严禁逐张写 skip 日志：大批量导入会瞬间刷爆 3 MiB 日志，
                        // 把真正的报错冲掉。批次结束只写一条汇总。
                        onProgress(
                            ImportProgress(index + 1, total, displayName, (index + 1f) / total)
                        )
                        return@forEachIndexed
                    }
                    onProgress(ImportProgress(index, total, displayName, index.toFloat() / total))
                    when (
                        val outcome = importOne(uri, displayName, options) { localFraction ->
                            onProgress(
                                ImportProgress(
                                    current = index,
                                    total = total,
                                    fileName = displayName,
                                    fraction = (index + localFraction) / total,
                                ),
                            )
                        }
                    ) {
                        is ImportOneOutcome.Inserted -> {
                            val newId = commitImportedMedia(outcome, removeSource)
                            imported++
                            successUris += uri
                            importedIds += newId
                            pendingTagBatch += newId
                            if (pendingTagBatch.size >= ImportCoordinator.TAGGING_BATCH_SIZE) drainBatch()
                            if (removeSource) safeToDeleteUris += uri
                        }
                        is ImportOneOutcome.RestoredFromTrash -> {
                            imported++
                            successUris += uri
                            if (outcome.needsTagging) {
                                importedIds += outcome.mediaId
                                pendingTagBatch += outcome.mediaId
                                if (pendingTagBatch.size >= ImportCoordinator.TAGGING_BATCH_SIZE) drainBatch()
                            }
                        }
                        ImportOneOutcome.SkippedDuplicate -> {
                            skippedDuplicates++
                            // 同上：只计数，不逐条写日志。
                        }
                        ImportOneOutcome.SkippedUnsupported -> {
                            skippedUnsupported++
                        }
                    }
                    onProgress(
                        ImportProgress(
                            current = index + 1,
                            total = total,
                            fileName = displayName,
                            fraction = (index + 1f) / total,
                        ),
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    // 单张失败必须隔离：解码 OOM / 损坏文件抛的是 Error，
                    // 用 Exception 接不住会直接把整个进程带走。
                    failed++
                    errors += "$displayName: ${e.message ?: e.javaClass.simpleName}"
                    AppLogger.import("error", "index=$index name=$displayName", e)
                }
            }
            drainBatch()
            AppLogger.import(
                "done",
                "imported=$imported skipped=$skippedDuplicates unsupported=$skippedUnsupported " +
                    "failed=$failed elapsed=${SystemClock.elapsedRealtime() - startedAt}ms",
            )
        } catch (e: CancellationException) {
            drainBatch()
            AppLogger.import(
                "cancel",
                "imported=$imported elapsed=${SystemClock.elapsedRealtime() - startedAt}ms",
            )
            throw e
        }
        if (imported > 0) invalidateAiCaches()
        ImportResult(imported, failed, errors, successUris, skippedDuplicates, skippedUnsupported, importedIds, safeToDeleteUris)
    }

    /**
     * 去重预筛用的轻量索引：sourceUri 或「文件名 + 文件大小」。
     * 只查数据库，不读文件内容，几千张也能在 IO 线程瞬间完成。
     *
     * v1.3.0：改用投影查询，不再把整行 `MediaEntity`（含 tagsJson / 稀疏向量等大字段）
     * 全表读进内存（WP6 9.1）。
     */
    suspend fun existingImportKeys(): Set<String> = withContext(Dispatchers.IO) {
        val rows = mediaDao.importKeyProjection()
        val keys = HashSet<String>(rows.size * 2)
        rows.forEach { row ->
            row.sourceUri?.takeIf { it.isNotBlank() }?.let { keys += "uri:$it" }
            if (row.displayName.isNotBlank() && row.sizeBytes > 0) {
                keys += "meta:${row.displayName.lowercase()}|${row.sizeBytes}"
            }
        }
        keys
    }

    /** 候选文件的预筛 key；读不到大小时返回 null，交由深层 contentHash 去重兜底。 */
    suspend fun candidateImportKey(uri: Uri, displayName: String): String? = withContext(Dispatchers.IO) {
        val size = queryLong(uri, OpenableColumns.SIZE)
            ?: if (uri.scheme == "file") {
                uri.path?.let { File(it).takeIf(File::exists)?.length()?.takeIf { l -> l > 0L } }
            } else {
                null
            }
        size?.let { "meta:${displayName.lowercase()}|$it" }
    }

    private sealed interface ImportOneOutcome {
        data class Inserted(val entity: MediaEntity, val replacedTrashId: Long? = null) : ImportOneOutcome
        data class RestoredFromTrash(val mediaId: Long, val needsTagging: Boolean) : ImportOneOutcome
        data object SkippedDuplicate : ImportOneOutcome
        data object SkippedUnsupported : ImportOneOutcome
    }

    private suspend fun commitImportedMedia(outcome: ImportOneOutcome.Inserted, verifyBeforeDeleting: Boolean): Long {
        val entity = outcome.entity
        var replaced: MediaEntity? = null
        val id = try {
            if (verifyBeforeDeleting) {
                check(entity.encryptedName.isNotBlank() && entity.sizeBytes > 0) { "加密副本为空，已保留原文件" }
                val context = currentCoroutineContext()
                var decodedSize = 0L
                File(mediaDir, entity.encryptedName).inputStream().use { input ->
                    crypto.decrypt(input, object : OutputStream() {
                        override fun write(b: Int) { decodedSize++ }
                        override fun write(b: ByteArray, off: Int, len: Int) { decodedSize += len }
                    }) { context.ensureActive() }
                }
                check(decodedSize == entity.sizeBytes) { "加密副本校验失败，已保留原文件" }
            }
            currentCoroutineContext().ensureActive()
            withContext(NonCancellable) {
                database.withTransaction {
                    val previous = outcome.replacedTrashId?.let { mediaDao.get(it) }
                    if (previous == null || previous.trashedAt == 0L) {
                        mediaDao.insert(entity)
                    } else {
                        mediaDao.update(previous.copy(
                            mimeType = entity.mimeType,
                            mediaType = entity.mediaType,
                            encryptedName = entity.encryptedName,
                            encryptedThumbName = entity.encryptedThumbName ?: previous.encryptedThumbName,
                            sizeBytes = entity.sizeBytes,
                            width = entity.width,
                            height = entity.height,
                            durationMs = entity.durationMs,
                            perceptualHash = entity.perceptualHash ?: previous.perceptualHash,
                            sourceUri = null,
                            trashedAt = 0L,
                        ))
                        replaced = previous
                        previous.id
                    }
                }
            }
        } catch (e: Exception) {
            entity.encryptedName.takeIf { it.isNotBlank() }?.let { File(mediaDir, it).delete() }
            entity.encryptedThumbName?.let { File(thumbDir, it).delete() }
            throw e
        }
        replaced?.encryptedName?.takeIf { it.isNotBlank() }?.let { File(mediaDir, it).delete() }
        if (entity.encryptedThumbName != null) {
            replaced?.encryptedThumbName?.let { File(thumbDir, it).delete() }
        }
        return id
    }

    private suspend fun importOne(
        uri: Uri,
        displayName: String,
        options: TaggingOptions,
        onFileProgress: (Float) -> Unit,
    ): ImportOneOutcome {
        val explicitMime = resolver.getType(uri)
        var category = MediaFormatClassifier.classify(explicitMime, displayName)
        var sniffedMime: String? = null
        if (category == ImportMediaCategory.OTHER) {
            val sniffed = runCatching {
                resolver.openInputStream(uri)?.use { sniffMediaMagic(it) }
            }.getOrNull()
            if (sniffed != null) {
                category = sniffed.first
                sniffedMime = sniffed.second
            }
        }
        if (category == ImportMediaCategory.OTHER) {
            return ImportOneOutcome.SkippedUnsupported
        }
        val rawMime = when (category) {
            ImportMediaCategory.IMAGE_GIF -> "image/gif"
            ImportMediaCategory.VIDEO -> sniffedMime
                ?: explicitMime?.takeIf { it.startsWith("video/", ignoreCase = true) }
                ?: mimeFromName(displayName).takeIf { it.startsWith("video/", ignoreCase = true) }
                ?: "video/mp4"
            ImportMediaCategory.IMAGE_STATIC -> sniffedMime
                ?: explicitMime?.takeIf { it.startsWith("image/", ignoreCase = true) && it != "image/svg+xml" }
                ?: mimeFromName(displayName).takeIf { it.startsWith("image/", ignoreCase = true) }
                ?: "image/jpeg"
            ImportMediaCategory.OTHER -> return ImportOneOutcome.SkippedUnsupported
        }
        val mediaType = if (category == ImportMediaCategory.VIDEO) "video" else "image"
        val size = queryLong(uri, OpenableColumns.SIZE) ?: -1L
        val takenAt = queryLong(uri, MediaStore.MediaColumns.DATE_TAKEN)?.takeIf { it > 0 }
            ?: queryLong(uri, MediaStore.MediaColumns.DATE_MODIFIED)
                ?.takeIf { it > 0 }
                ?.times(1000)
            ?: System.currentTimeMillis()
        val linkExternal = options.storageMode == ImportStorageMode.LINK_EXTERNAL
        val removeSource = options.storageMode == ImportStorageMode.MOVE_ENCRYPTED || options.moveOriginals

        if (linkExternal) {
            if (mediaDao.findBySourceUri(uri.toString()) != null) {
                return ImportOneOutcome.SkippedDuplicate
            }
            val digest = MessageDigest.getInstance("SHA-256")
            var readTotal = 0L
            resolver.openInputStream(uri)?.use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buf)
                    if (read < 0) break
                    digest.update(buf, 0, read)
                    readTotal += read
                    if (size > 0) onFileProgress((readTotal.toFloat() / size * 0.85f).coerceIn(0f, 0.85f))
                }
            } ?: throw IllegalStateException("无法读取来源文件")
            val contentHash = digest.digest().toHex()

            if (mediaDao.findByHash(contentHash) != null) {
                return ImportOneOutcome.SkippedDuplicate
            }
            val trashed = mediaDao.findTrashedByHash(contentHash)
            if (trashed != null) {
                if (isBackingReadable(trashed)) {
                    mediaDao.restoreFromTrash(listOf(trashed.id))
                    return ImportOneOutcome.RestoredFromTrash(
                        mediaId = trashed.id,
                        needsTagging = trashed.tagStatus == "pending" || trashed.tagsJson == "[]",
                    )
                } else {
                    permanentlyDelete(listOf(trashed.id))
                }
            }

            val uuid = UUID.randomUUID().toString()
            val thumbName = "$uuid.thumb.bin"
            val thumbFile = File(thumbDir, thumbName)
            var width = 0
            var height = 0
            var durationMs: Long? = null
            var perceptualHash: String? = null
            try {
                val thumbBytes = buildThumbBytes(
                    uri = uri,
                    mediaType = mediaType,
                    onImageMeta = { w, h, ph ->
                        width = w
                        height = h
                        perceptualHash = ph
                    },
                    onVideoMeta = { w, h, d, ph ->
                        width = w
                        height = h
                        durationMs = d
                        perceptualHash = ph
                    },
                )
                val encryptedThumbName = if (thumbBytes != null) {
                    writeBytesAtomically(thumbFile, crypto.encryptBytes(thumbBytes))
                    thumbName
                } else {
                    thumbFile.delete()
                    null
                }
                return ImportOneOutcome.Inserted(
                    MediaEntity(
                        displayName = displayName,
                        mimeType = rawMime,
                        mediaType = mediaType,
                        encryptedName = "",
                        encryptedThumbName = encryptedThumbName,
                        sizeBytes = if (size > 0) size else readTotal,
                        width = width,
                        height = height,
                        durationMs = durationMs,
                        takenAt = takenAt,
                        importedAt = System.currentTimeMillis(),
                        isR18 = false,
                        favorite = false,
                        tagsJson = "[]",
                        tagStatus = "pending",
                        contentHash = contentHash,
                        tagsUpdatedAt = 0,
                        perceptualHash = perceptualHash,
                        sourceUri = uri.toString(),
                    ),
                )
            } catch (e: Exception) {
                thumbFile.delete()
                throw e
            }
        }

        val uuid = UUID.randomUUID().toString()
        val encryptedName = "$uuid.bin"
        val thumbName = "$uuid.thumb.bin"
        val encryptedFile = File(mediaDir, encryptedName)
        val thumbFile = File(thumbDir, thumbName)
        var finalMime = rawMime
        var storedSize = size
        var width = 0
        var height = 0
        var durationMs: Long? = null
        val digest = MessageDigest.getInstance("SHA-256")
        val tempOrig = if (
            options.compressImages &&
            mediaType == "image" &&
            !rawMime.equals("image/gif", ignoreCase = true)
        ) {
            File(appContext.cacheDir, "imp_orig_$uuid.tmp")
        } else {
            null
        }
        val tempWebp = if (tempOrig != null) File(appContext.cacheDir, "imp_webp_$uuid.webp") else null

        try {
            if (tempOrig != null && tempWebp != null) {
                var writtenOrig = 0L
                resolver.openInputStream(uri)?.use { input ->
                    tempOrig.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val read = input.read(buf)
                            if (read < 0) break
                            digest.update(buf, 0, read)
                            out.write(buf, 0, read)
                            writtenOrig += read
                            if (size > 0) onFileProgress((writtenOrig.toFloat() / size * 0.6f).coerceIn(0f, 0.6f))
                        }
                    }
                } ?: throw IllegalStateException("无法读取来源文件")
                val contentHash = digest.digest().toHex()

                if (mediaDao.findByHash(contentHash) != null) {
                    return ImportOneOutcome.SkippedDuplicate
                }
                val trashed = mediaDao.findTrashedByHash(contentHash)
                if (trashed != null && !removeSource && !trashed.isExternalLink && isBackingReadable(trashed)) {
                    mediaDao.restoreFromTrash(listOf(trashed.id))
                    return ImportOneOutcome.RestoredFromTrash(
                        mediaId = trashed.id,
                        needsTagging = trashed.tagStatus == "pending" || trashed.tagsJson == "[]",
                    )
                }

                val compressedOk = tryCompressImageToWebp(tempOrig, tempWebp) &&
                    tempWebp.length() in 1L until tempOrig.length()
                onFileProgress(0.65f)
                val sourceForEncrypt = if (compressedOk) {
                    finalMime = "image/webp"
                    storedSize = tempWebp.length()
                    tempWebp
                } else {
                    storedSize = tempOrig.length()
                    tempOrig
                }
                sourceForEncrypt.inputStream().use { input ->
                    writeAtomically(encryptedFile) { raw ->
                        val totalEnc = sourceForEncrypt.length().coerceAtLeast(1L)
                        val counting = CountingOutputStream(raw, totalEnc) { w ->
                            onFileProgress((0.65f + (w.toFloat() / totalEnc) * 0.25f).coerceIn(0.65f, 0.90f))
                        }
                        crypto.encrypt(input, counting)
                    }
                }
                var perceptualHash: String? = null
                val thumbBytes = decodeImageThumbnail(sourceForEncrypt)?.let { pair ->
                    width = pair.width
                    height = pair.height
                    perceptualHash = runCatching { PerceptualHash.computeFromBitmap(pair.bitmap) }.getOrNull()
                    compressThumbWebp(pair.bitmap)
                }
                val encryptedThumbName = if (thumbBytes != null) {
                    writeBytesAtomically(thumbFile, crypto.encryptBytes(thumbBytes))
                    thumbName
                } else {
                    thumbFile.delete()
                    null
                }
                return ImportOneOutcome.Inserted(
                    MediaEntity(
                        displayName = displayName,
                        mimeType = finalMime,
                        mediaType = mediaType,
                        encryptedName = encryptedName,
                        encryptedThumbName = encryptedThumbName,
                        sizeBytes = if (storedSize > 0) storedSize else encryptedFile.length(),
                        width = width,
                        height = height,
                        durationMs = null,
                        takenAt = takenAt,
                        importedAt = System.currentTimeMillis(),
                        isR18 = false,
                        favorite = false,
                        tagsJson = "[]",
                        tagStatus = "pending",
                        contentHash = contentHash,
                        tagsUpdatedAt = 0,
                        perceptualHash = perceptualHash,
                    ),
                    replacedTrashId = trashed?.id,
                )
            }

            resolver.openInputStream(uri)?.use { input ->
                val digestInput = CountingInputStream(DigestInputStream(input, digest), size) {}
                writeAtomically(encryptedFile) { raw ->
                    val counting = CountingOutputStream(raw, size) { written ->
                        if (size > 0) onFileProgress((written.toFloat() / size * 0.85f).coerceIn(0f, 0.85f))
                    }
                    crypto.encrypt(digestInput, counting)
                }
                storedSize = digestInput.bytesRead
            } ?: throw IllegalStateException("无法读取来源文件")
            val contentHash = digest.digest().toHex()

            if (mediaDao.findByHash(contentHash) != null) {
                encryptedFile.delete()
                return ImportOneOutcome.SkippedDuplicate
            }
            val trashed = mediaDao.findTrashedByHash(contentHash)
            if (trashed != null && !removeSource && !trashed.isExternalLink && isBackingReadable(trashed)) {
                encryptedFile.delete()
                mediaDao.restoreFromTrash(listOf(trashed.id))
                return ImportOneOutcome.RestoredFromTrash(
                    mediaId = trashed.id,
                    needsTagging = trashed.tagStatus == "pending" || trashed.tagsJson == "[]",
                )
            }

            var perceptualHash: String? = null
            val thumbBytes = buildThumbBytes(
                uri = uri,
                mediaType = mediaType,
                onImageMeta = { w, h, ph ->
                    width = w
                    height = h
                    perceptualHash = ph
                },
                onVideoMeta = { w, h, d, ph ->
                    width = w
                    height = h
                    durationMs = d
                    perceptualHash = ph
                },
            )

            val encryptedThumbName = if (thumbBytes != null) {
                thumbFile.writeBytes(crypto.encryptBytes(thumbBytes))
                thumbName
            } else {
                thumbFile.delete()
                null
            }

            return ImportOneOutcome.Inserted(
                MediaEntity(
                    displayName = displayName,
                    mimeType = finalMime,
                    mediaType = mediaType,
                    encryptedName = encryptedName,
                    encryptedThumbName = encryptedThumbName,
                    sizeBytes = storedSize,
                    width = width,
                    height = height,
                    durationMs = durationMs,
                    takenAt = takenAt,
                    importedAt = System.currentTimeMillis(),
                    isR18 = false,
                    favorite = false,
                    tagsJson = "[]",
                    tagStatus = "pending",
                    contentHash = contentHash,
                    tagsUpdatedAt = 0,
                    perceptualHash = perceptualHash,
                ),
                replacedTrashId = trashed?.id,
            )
        } catch (e: Exception) {
            encryptedFile.delete()
            thumbFile.delete()
            throw e
        } finally {
            tempOrig?.delete()
            tempWebp?.delete()
        }
    }

    /**
     * 原子写入：先写 `.part`，成功后一次 rename 到最终文件名（WP6 9.1 导入耐久性）。
     *
     * 进程在中途被杀时只会留下 `.part`，由启动 reconciliation 隔离处理，
     * 不会出现"数据库有记录但文件是半截"的加密文件。
     */
    private fun writeAtomically(target: File, block: (java.io.OutputStream) -> Unit) {
        val tmp = File(target.parentFile, target.name + ".part")
        try {
            tmp.outputStream().use(block)
            if (target.exists()) target.delete()
            runCatching {
                Files.move(
                    tmp.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            }.onFailure {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (e: Throwable) {
            runCatching { tmp.delete() }
            throw e
        }
    }

    private fun writeBytesAtomically(target: File, bytes: ByteArray) =
        writeAtomically(target) { out -> out.write(bytes) }

    private fun buildThumbBytes(
        uri: Uri,
        mediaType: String,
        onImageMeta: (width: Int, height: Int, perceptualHash: String?) -> Unit,
        onVideoMeta: (width: Int, height: Int, durationMs: Long?, perceptualHash: String?) -> Unit,
    ): ByteArray? = if (mediaType == "image") {
        decodeImageThumbnail(uri)?.let { pair ->
            val ph = runCatching { PerceptualHash.computeFromBitmap(pair.bitmap) }.getOrNull()
            onImageMeta(pair.width, pair.height, ph)
            compressThumbWebp(pair.bitmap)
        }
    } else {
        decodeVideoThumbnail(uri)?.let { pair ->
            val ph = runCatching { PerceptualHash.computeFromBitmap(pair.bitmap) }.getOrNull()
            onVideoMeta(pair.width, pair.height, pair.durationMs ?: readDurationMs(uri), ph)
            compressThumbWebp(pair.bitmap)
        } ?: run {
            onVideoMeta(0, 0, readDurationMs(uri), null)
            null
        }
    }

    @Suppress("DEPRECATION")
    private fun tryCompressImageToWebp(source: File, dest: File): Boolean {
        val decoded = decodeSampledBitmap(source, 4096) ?: return false
        return try {
            val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Bitmap.CompressFormat.WEBP_LOSSY
            } else {
                Bitmap.CompressFormat.WEBP
            }
            dest.outputStream().use { out ->
                decoded.compress(format, 86, out)
            }
        } catch (_: Exception) {
            false
        } finally {
            decoded.recycle()
        }
    }

    suspend fun export(
        mediaId: Long,
        destination: Uri,
        onProgress: (Float) -> Unit = {},
    ): Boolean = withContext(Dispatchers.IO) {
        val entity = mediaDao.get(mediaId) ?: return@withContext false
        if (entity.isExternalLink) {
            val uri = runCatching { Uri.parse(entity.sourceUri) }.getOrNull() ?: return@withContext false
            val total = entity.sizeBytes.coerceAtLeast(1L)
            resolver.openOutputStream(destination)?.use { output ->
                resolver.openInputStream(uri)?.use { input ->
                    val buf = ByteArray(64 * 1024)
                    var copied = 0L
                    while (true) {
                        val read = input.read(buf)
                        if (read < 0) break
                        output.write(buf, 0, read)
                        copied += read
                        onProgress((copied.toFloat() / total).coerceIn(0f, 1f))
                    }
                } ?: return@withContext false
            } ?: return@withContext false
            onProgress(1f)
            return@withContext true
        }
        val source = File(mediaDir, entity.encryptedName)
        if (!source.exists()) return@withContext false
        resolver.openOutputStream(destination)?.use { output ->
            source.inputStream().use { input ->
                val counting = CountingInputStream(input, source.length()) { read ->
                    onProgress((read.toFloat() / source.length()).coerceIn(0f, 1f))
                }
                crypto.decrypt(counting, output)
            }
        } ?: return@withContext false
        onProgress(1f)
        true
    }

    fun peekThumbnail(entity: MediaEntity, targetPx: Int = 0): Bitmap? {
        val name = entity.encryptedThumbName ?: return null
        return thumbCache.get(thumbCacheKey(name, targetPx))
    }

    /**
     * 解码并返回缩略图。
     *
     * [targetPx] > 0 时按"目标像素"决定解码降采样系数（inSampleSize），
     * 避免"网格里 100dp 的小格子却解码 448px 原尺寸"这种纯浪费。
     *
     * 缓存键带的是**降采样系数**而不是原始像素值：系数相同 ⇒ 位图尺寸相同 ⇒ 可以直接共享，
     * 于是切换 3 栏/4 栏不会把缓存翻倍，而 68dp 的小头像又能真正省下 3/4 内存。
     *
     * 解码一律在 [Dispatchers.IO] 上、且受 [thumbLoads] 信号量限流，绝不阻塞主线程。
     */
    suspend fun loadThumbnail(entity: MediaEntity, targetPx: Int = 0): Bitmap? =
        withContext(Dispatchers.IO) {
            val name = entity.encryptedThumbName ?: return@withContext null
            val key = thumbCacheKey(name, targetPx)
            thumbCache.get(key)?.let { return@withContext it }
            thumbLoads.withPermit {
                thumbCache.get(key)?.let { return@withPermit it }
                val file = File(thumbDir, name)
                if (!file.exists()) return@withPermit null
                try {
                    val bytes = crypto.decryptBytes(file.readBytes())
                    val opts = BitmapFactory.Options().apply {
                        inSampleSize = thumbSampleSize(targetPx)
                        inPreferredConfig = Bitmap.Config.ARGB_8888
                        inScaled = false
                        inTempStorage = ByteArray(16 * 1024)
                    }
                    val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                    if (bitmap != null) thumbCache.put(key, bitmap)
                    bitmap
                } catch (_: OutOfMemoryError) {
                    // 一张异常大的图不该把整个图库拖垮：清空缓存让系统回收后继续。
                    thumbCache.evictAll()
                    null
                } catch (_: Exception) {
                    null
                }
            }
        }

    private fun thumbCacheKey(name: String, targetPx: Int): String {
        val sample = thumbSampleSize(targetPx)
        return if (sample <= 1) name else "$name@s$sample"
    }

    /**
     * 缩略图缓存按降采样系数分档（`name` / `name@s2` / `name@s4` …），
     * 删除/替换原文件时必须把所有档位一起清掉，否则会一直显示旧图。
     */
    private fun evictThumbnails(name: String) {
        // WP6 9.1：失效必须覆盖**所有**实际存在的档位，
        // 不能再硬编码 2/4/8（改上限后会残留旧图）。
        thumbCache.snapshot().keys
            .filter { it == name || it.startsWith("$name@") }
            .forEach { thumbCache.remove(it) }
        thumbCache.remove(name)
    }

    /**
     * 存储的缩略图最长边固定是 [THUMB_MAX]。
     * 选最大的 2 的幂，使降采样后仍不低于目标的 85%（宁可略清晰，也不要糊）。
     */
    private fun thumbSampleSize(targetPx: Int): Int {
        if (targetPx <= 0 || targetPx >= THUMB_MAX) return 1
        val floorPx = targetPx * 0.85f
        var sample = 1
        while (sample < 8 && THUMB_MAX / (sample * 2) >= floorPx) sample *= 2
        return sample
    }

    suspend fun loadFullImage(entity: MediaEntity, maxSize: Int = 2560): Bitmap? =
        withContext(Dispatchers.IO) {
            val key = "${entity.id}_$maxSize"
            fullImageCache.get(key)?.let { return@withContext it }
            fullImageLoads.withPermit {
                fullImageCache.get(key)?.let { return@withPermit it }
                val decoded = if (entity.isExternalLink) {
                    val uri = runCatching { Uri.parse(entity.sourceUri) }.getOrNull() ?: return@withPermit null
                    decodeSampledUri(uri, maxSize)
                } else {
                    val source = File(mediaDir, entity.encryptedName)
                    if (!source.exists()) return@withPermit null
                    val temp = File(
                        appContext.cacheDir,
                        "full_${entity.id}_${maxSize}_${UUID.randomUUID()}.img",
                    )
                    try {
                        decryptFile(source, temp)
                        decodeSampledBitmap(temp, maxSize)
                    } catch (_: Exception) {
                        null
                    } finally {
                        temp.delete()
                    }
                }
                if (decoded != null) {
                    runCatching { fullImageCache.put(key, decoded) }
                }
                decoded
            }
        }

    suspend fun loadAnimatedGifBytes(
        entity: MediaEntity,
        maxBytes: Long = 48L * 1024 * 1024,
    ): ByteArray? = withContext(Dispatchers.IO) {
        val isGif = entity.mimeType.equals("image/gif", ignoreCase = true) ||
            entity.displayName.endsWith(".gif", ignoreCase = true)
        if (!isGif) return@withContext null
        val bytes = if (entity.isExternalLink) {
            val uri = runCatching { Uri.parse(entity.sourceUri) }.getOrNull() ?: return@withContext null
            runCatching {
                resolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                    if (afd.length > maxBytes) return@withContext null
                }
                resolver.openInputStream(uri)?.use { input ->
                    val bos = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val r = input.read(buf)
                        if (r < 0) break
                        total += r
                        if (total > maxBytes) return@withContext null
                        bos.write(buf, 0, r)
                    }
                    bos.toByteArray()
                }
            }.getOrNull()
        } else {
            val source = File(mediaDir, entity.encryptedName)
            if (!source.exists() || source.length() > maxBytes) return@withContext null
            runCatching {
                val bos = java.io.ByteArrayOutputStream(source.length().toInt().coerceAtLeast(1024))
                source.inputStream().use { input ->
                    crypto.decrypt(input, bos)
                }
                bos.toByteArray()
            }.getOrNull()
        } ?: return@withContext null
        val info = GifHeaderParser.inspectBytes(bytes)
        if (info.isGif && info.frameCount > 1) bytes else null
    }

    suspend fun prepareVideoSource(
        entity: MediaEntity,
        onProgress: (Float) -> Unit = {},
    ): PlaybackVideoSource? = withContext(Dispatchers.IO) {
        if (entity.isExternalLink) {
            val uri = runCatching { Uri.parse(entity.sourceUri) }.getOrNull() ?: return@withContext null
            val readable = runCatching {
                resolver.openAssetFileDescriptor(uri, "r")?.use { true } ?: false
            }.getOrDefault(false)
            if (!readable) return@withContext null
            onProgress(1f)
            return@withContext PlaybackVideoSource.ExternalUri(uri)
        }
        val source = File(mediaDir, entity.encryptedName)
        if (!source.exists()) return@withContext null
        if (!crypto.isLegacy(source)) {
            onProgress(1f)
            return@withContext PlaybackVideoSource.StreamingPtG3(source, crypto)
        }
        prepareVideo(entity, onProgress)?.let { PlaybackVideoSource.TempFile(it) }
    }

    suspend fun prepareVideo(
        entity: MediaEntity,
        onProgress: (Float) -> Unit = {},
    ): File? = withContext(Dispatchers.IO) {
        val source = File(mediaDir, entity.encryptedName)
        if (!source.exists()) return@withContext null
        val extension = MimeTypeMap.getSingleton()
            .getExtensionFromMimeType(entity.mimeType)
            ?.takeIf { it.isNotBlank() }
            ?: "mp4"
        val temp = File(appContext.cacheDir, "video_${entity.id}.$extension")
        if (temp.exists() && temp.length() > 0) {
            onProgress(1f)
            return@withContext temp
        }
        try {
            decryptFile(source, temp, onProgress)
            temp
        } catch (_: Exception) {
            temp.delete()
            null
        }
    }

    suspend fun setFavorite(mediaId: Long, favorite: Boolean) {
        mediaDao.setFavoriteWithClock(mediaId, favorite, System.currentTimeMillis())
    }

    suspend fun setFavorite(ids: List<Long>, favorite: Boolean) = withContext(Dispatchers.IO) {
        if (ids.isNotEmpty()) {
            mediaDao.setFavoriteWithClock(ids, favorite, System.currentTimeMillis())
        }
    }

    suspend fun toggleFavorite(mediaId: Long) {
        val entity = mediaDao.get(mediaId) ?: return
        mediaDao.setFavoriteWithClock(mediaId, !entity.favorite, System.currentTimeMillis())
    }

    suspend fun setR18(mediaId: Long, isR18: Boolean) = withContext(Dispatchers.IO) {
        mediaDao.setR18WithClock(mediaId, isR18, System.currentTimeMillis())
    }

    suspend fun setR18(ids: List<Long>, isR18: Boolean) = withContext(Dispatchers.IO) {
        if (ids.isNotEmpty()) {
            mediaDao.setR18BatchWithClock(ids, isR18, System.currentTimeMillis())
        }
    }

    suspend fun toggleR18(mediaId: Long) = withContext(Dispatchers.IO) {
        val entity = mediaDao.get(mediaId) ?: return@withContext
        mediaDao.setR18WithClock(mediaId, !entity.isR18, System.currentTimeMillis())
    }

    suspend fun toggleTag(mediaId: Long, tag: String) = withContext(Dispatchers.IO) {
        val cleanTag = tag.trim()
        if (cleanTag.isEmpty()) return@withContext
        database.withTransaction {
            val entity = mediaDao.get(mediaId) ?: return@withTransaction
            val tags = entity.tagList().toMutableList()
            val suppressed = entity.suppressedTagList().toMutableSet()
            val added = !tags.remove(cleanTag)
            if (added) {
                tags.add(cleanTag)
                suppressed.remove(cleanTag)
            } else {
                suppressed.add(cleanTag)
            }
            saveManualTagEdit(mediaId, tags, suppressed, cleanTag.takeIf { added }, System.currentTimeMillis())
        }
    }

    /** Adds or removes one tag across many items (manual tags only). */
    /**
     * 批量加/删标签。
     *
     * WP6 9.1：整批一个事务（不再逐条 autocommit），失败可整体回滚；
     * 单条缺失只跳过该条，不影响其余项。
     */
    suspend fun bulkTag(ids: List<Long>, tag: String, add: Boolean) = withContext(Dispatchers.IO) {
        val cleanTag = tag.trim()
        if (cleanTag.isEmpty() || ids.isEmpty()) return@withContext
        val now = System.currentTimeMillis()
        database.withTransaction {
            ids.distinct().forEach { id ->
                val entity = mediaDao.get(id) ?: return@forEach
                val tags = entity.tagList().toMutableList()
                val suppressed = entity.suppressedTagList().toMutableSet()
                if (add) {
                    if (cleanTag !in tags) tags.add(0, cleanTag)
                    suppressed.remove(cleanTag)
                } else {
                    tags.remove(cleanTag)
                    suppressed.add(cleanTag)
                }
                saveManualTagEdit(id, tags, suppressed, cleanTag.takeIf { add }, now)
            }
        }
    }

    private suspend fun saveManualTagEdit(
        id: Long,
        tags: List<String>,
        suppressed: Set<String>,
        addedTag: String?,
        now: Long,
    ) {
        val previous = mediaDao.getMediaTags(id).associateBy { it.tag }
        val refs = tags.distinct().map { tag ->
            val existing = previous[tag]
            if (tag != addedTag && existing != null) {
                existing
            } else {
                MediaTagEntity(mediaId = id, tag = tag, confidence = 1f, source = "manual")
            }
        }
        mediaDao.updateManualTags(
            id = id,
            tagsJson = tagsToJson(tags),
            updatedAt = now,
            taggedAt = if (tags.isEmpty()) 0L else now,
            tagEntities = refs,
            suppressedTagsJson = tagsToJson(suppressed),
        )
    }

    suspend fun moveToTrash(mediaId: Long) = moveToTrash(listOf(mediaId))

    suspend fun moveToTrash(ids: List<Long>) = withContext(Dispatchers.IO) {
        if (ids.isEmpty()) return@withContext
        mediaDao.moveToTrash(ids, System.currentTimeMillis())
        invalidateSeriesCache()
    }

    suspend fun restoreFromTrash(ids: List<Long>) = withContext(Dispatchers.IO) {
        if (ids.isEmpty()) return@withContext
        mediaDao.restoreFromTrash(ids)
        invalidateSeriesCache()
    }

    /**
     * Removes all encrypted copies. Used by "彻底删除" and by the 30-day cleanup,
     * never by a normal gallery delete (that only moves items into the trash).
     */
    suspend fun permanentlyDelete(mediaId: Long) = permanentlyDelete(listOf(mediaId))

    suspend fun permanentlyDelete(ids: List<Long>) = withContext(Dispatchers.IO) {
        if (ids.isEmpty()) return@withContext
        val entities = ids.mapNotNull { mediaDao.get(it) }
        mediaDao.deleteByIds(ids)
        invalidateAiCaches()
        entities.forEach { entity ->
            if (entity.encryptedName.isNotBlank()) {
                File(mediaDir, entity.encryptedName).delete()
            }
            val prefix = "${entity.id}_"
            fullImageCache.snapshot().keys
                .filter { it.startsWith(prefix) }
                .forEach { fullImageCache.remove(it) }
            entity.encryptedThumbName?.let {
                evictThumbnails(it)
                File(thumbDir, it).delete()
            }
            appContext.cacheDir.listFiles()?.forEach { file ->
                if (file.name.startsWith("video_${entity.id}.") ||
                    file.name.startsWith("tag_${entity.id}.") ||
                    file.name == "full_${entity.id}.img"
                ) {
                    file.delete()
                }
            }
        }
    }

    suspend fun exportTagsJson(): String {
        val list = mediaDao.allOnce()
        val arr = org.json.JSONArray()
        for (e in list) {
            val o = org.json.JSONObject()
            o.put("name", e.displayName)
            o.put("hash", e.contentHash)
            o.put("r18", e.isR18)
            o.put("tags", org.json.JSONArray(e.tagList()))
            arr.put(o)
        }
        return arr.toString(2)
    }

    suspend fun cleanupTrash(retentionMs: Long = TRASH_RETENTION_MS): Int =
        withContext(Dispatchers.IO) {
            val cutoff = System.currentTimeMillis() - retentionMs
            val expired = mediaDao.trashedBefore(cutoff)
            if (expired.isNotEmpty()) {
                permanentlyDelete(expired.map { it.id })
            }
            expired.size
        }

    suspend fun addToAlbum(albumId: Long, ids: List<Long>) = withContext(Dispatchers.IO) {
        if (ids.isEmpty()) return@withContext
        val now = System.currentTimeMillis()
        ids.forEachIndexed { idx, id ->
            albumDao.link(AlbumMediaCrossRef(albumId, id, addedAt = now + idx))
        }
        mediaDao.touchCollectionsUpdatedAt(ids, now)
        invalidateSeriesCache()
    }

    suspend fun transferAlbumItems(
        sourceAlbumId: Long,
        targetAlbumId: Long,
        mediaIds: List<Long>,
        removeFromSource: Boolean,
    ): Int = withContext(Dispatchers.IO) {
        if (mediaIds.isEmpty() || sourceAlbumId == targetAlbumId) return@withContext 0
        val now = System.currentTimeMillis()
        val existingTarget = albumDao.mediaIdsForAlbum(targetAlbumId).toHashSet()
        mediaIds.forEachIndexed { idx, id ->
            if (id !in existingTarget) {
                albumDao.link(AlbumMediaCrossRef(targetAlbumId, id, addedAt = now + idx))
            }
        }
        if (removeFromSource) {
            albumDao.unlinkBatch(sourceAlbumId, mediaIds)
            val sourceAlbum = albumDao.allAlbumsOnce().firstOrNull { it.id == sourceAlbumId }
            if (sourceAlbum != null && sourceAlbum.coverMediaId != null && sourceAlbum.coverMediaId in mediaIds) {
                albumDao.setAlbumCover(sourceAlbumId, null)
            }
        }
        mediaDao.touchCollectionsUpdatedAt(mediaIds, now)
        invalidateSeriesCache()
        mediaIds.size
    }

    suspend fun filterImageIds(ids: List<Long>): List<Long> = withContext(Dispatchers.IO) {
        if (ids.isEmpty()) return@withContext emptyList()
        val allowed = HashSet<Long>(ids.size)
        ids.chunked(500).forEach { chunk ->
            allowed.addAll(mediaDao.filterImageIds(chunk))
        }
        ids.filter { it in allowed }
    }

    suspend fun removeItemsFromAlbum(albumId: Long, ids: List<Long>) = withContext(Dispatchers.IO) {
        if (ids.isEmpty()) return@withContext
        albumDao.unlinkBatch(albumId, ids)
        val album = albumDao.allAlbumsOnce().firstOrNull { it.id == albumId }
        if (album != null && album.coverMediaId != null && album.coverMediaId in ids) {
            albumDao.setAlbumCover(albumId, null)
        }
        mediaDao.touchCollectionsUpdatedAt(ids, System.currentTimeMillis())
        invalidateSeriesCache()
    }

    suspend fun setAlbumCover(albumId: Long, coverMediaId: Long?) = withContext(Dispatchers.IO) {
        albumDao.setAlbumCover(albumId, coverMediaId)
    }

    suspend fun setAlbumSortMode(albumId: Long, sortMode: String) = withContext(Dispatchers.IO) {
        albumDao.setAlbumSortMode(albumId, sortMode)
    }

    suspend fun setAlbumReadMode(albumId: Long, readMode: String) = withContext(Dispatchers.IO) {
        val safe = if (readMode in setOf("standard", "webtoon", "manga_rtl")) readMode else "standard"
        albumDao.setAlbumReadMode(albumId, safe)
    }

    suspend fun updateAlbumReadProgress(
        albumId: Long,
        mediaId: Long?,
        index: Int,
    ) = withContext(Dispatchers.IO) {
        albumDao.updateAlbumReadProgress(albumId, mediaId, index.coerceAtLeast(0))
    }

    suspend fun recommendAlbumCoverByAesthetic(albumId: Long): Long? = withContext(Dispatchers.IO) {
        val row = albumDao.allAlbumsWithItemsOnce().firstOrNull { it.album.id == albumId }
            ?: return@withContext null
        val activeIds = row.items.asSequence().filter { it.trashedAt == 0L }.map { it.id }.toList()
        if (activeIds.isEmpty()) return@withContext null
        val scores = mediaDao.allActiveAiFeatures().associate { it.mediaId to it.aestheticScore }
        val bestId = activeIds.maxByOrNull { scores[it] ?: 0f } ?: activeIds.first()
        albumDao.setAlbumCover(albumId, bestId)
        bestId
    }

    suspend fun saveCapturedVideoFrame(
        sourceMediaId: Long,
        frameBitmap: Bitmap,
        positionMs: Long,
    ): Long? = withContext(Dispatchers.IO) {
        val source = mediaDao.get(sourceMediaId) ?: return@withContext null
        val now = System.currentTimeMillis()
        val format = webpLossyFormat()
        val fullOut = java.io.ByteArrayOutputStream()
        if (!frameBitmap.compress(format, 92, fullOut)) return@withContext null
        val fullBytes = fullOut.toByteArray()
        val contentHash = MessageDigest.getInstance("SHA-256").digest(fullBytes).toHex()
        val w = frameBitmap.width
        val h = frameBitmap.height
        val thumbSrc = scaleDownCopy(frameBitmap, THUMB_MAX)
        val pHash = runCatching { PerceptualHash.computeFromBitmap(thumbSrc) }.getOrNull()
        val thumbBytes = compressThumbWebp(thumbSrc)

        val uuid = UUID.randomUUID().toString()
        val encName = "$uuid.bin"
        val thumbName = "$uuid.thumb.bin"
        val encFile = File(mediaDir, encName)
        val thumbFile = File(thumbDir, thumbName)
        try {
            fullBytes.inputStream().use { src ->
                encFile.outputStream().use { dst -> crypto.encrypt(src, dst) }
            }
            thumbFile.writeBytes(crypto.encryptBytes(thumbBytes))
        } catch (e: Exception) {
            encFile.delete()
            thumbFile.delete()
            throw e
        }

        val (stem, _) = splitNameAndExt(source.displayName)
        val sec = (positionMs.coerceAtLeast(0L) / 1000L)
        val newName = "${stem.ifBlank { "video" }}_frame_${sec}s.webp"
        val tags = source.tagList()
        val insertedId = mediaDao.insert(
            MediaEntity(
                displayName = newName,
                mimeType = "image/webp",
                mediaType = "image",
                encryptedName = encName,
                encryptedThumbName = thumbName,
                sizeBytes = fullBytes.size.toLong(),
                width = w,
                height = h,
                durationMs = null,
                takenAt = now,
                importedAt = now,
                isR18 = source.isR18,
                favorite = false,
                tagsJson = tagsToJson(tags),
                tagStatus = if (tags.isNotEmpty()) "done" else "pending",
                contentHash = contentHash,
                tagsUpdatedAt = if (tags.isNotEmpty()) now else 0L,
                taggedAt = if (tags.isNotEmpty()) now else 0L,
                perceptualHash = pHash,
                collectionsUpdatedAt = now,
                suppressedTagsJson = source.suppressedTagsJson,
            ),
        )
        if (tags.isNotEmpty()) {
            mediaDao.insertMediaTags(
                tags.map { t -> MediaTagEntity(insertedId, t, 1.0f, "manual") },
            )
        }
        albumDao.allAlbumsWithItemsOnce()
            .filter { row -> row.items.any { it.id == source.id } }
            .forEach { row ->
                albumDao.link(AlbumMediaCrossRef(row.album.id, insertedId, addedAt = now))
            }
        insertedId
    }

    suspend fun previewStorageSlim(
        minPngBytes: Long = 2L * 1024L * 1024L,
    ): StorageSlimPreview = withContext(Dispatchers.IO) {
        val all = mediaDao.allIncludingTrashOnce()
        val thumbs = all.count { !it.encryptedThumbName.isNullOrBlank() }
        val largePngs = all.filter {
            !it.isExternalLink &&
                it.mediaType == "image" &&
                it.mimeType.equals("image/png", ignoreCase = true) &&
                it.sizeBytes >= minPngBytes
        }
        StorageSlimPreview(
            thumbCandidates = thumbs,
            largePngCount = largePngs.size,
            largePngBytes = largePngs.sumOf { it.sizeBytes },
        )
    }

    suspend fun slimHistoricalThumbnails(
        onProgress: (done: Int, total: Int, label: String) -> Unit = { _, _, _ -> },
    ): StorageSlimResult = withContext(Dispatchers.IO) {
        val candidates = mediaDao.allIncludingTrashOnce()
            .filter { !it.encryptedThumbName.isNullOrBlank() }
        var converted = 0
        var bytesSaved = 0L
        candidates.forEachIndexed { index, entity ->
            onProgress(index, candidates.size, entity.displayName)
            val thumbName = entity.encryptedThumbName ?: return@forEachIndexed
            val thumbFile = File(thumbDir, thumbName)
            if (!thumbFile.exists()) return@forEachIndexed
            val oldSize = thumbFile.length()
            val plain = runCatching { crypto.decryptBytes(thumbFile.readBytes()) }.getOrNull()
                ?: return@forEachIndexed
            val isAlreadyWebp = plain.size >= 12 &&
                plain[0] == 'R'.code.toByte() &&
                plain[1] == 'I'.code.toByte() &&
                plain[2] == 'F'.code.toByte() &&
                plain[3] == 'F'.code.toByte() &&
                plain[8] == 'W'.code.toByte() &&
                plain[9] == 'E'.code.toByte() &&
                plain[10] == 'B'.code.toByte() &&
                plain[11] == 'P'.code.toByte()
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(plain, 0, plain.size, bounds)
            if (isAlreadyWebp && maxOf(bounds.outWidth, bounds.outHeight) in 1..THUMB_MAX) {
                return@forEachIndexed
            }
            val decoded = BitmapFactory.decodeByteArray(plain, 0, plain.size) ?: return@forEachIndexed
            var scaled: Bitmap? = null
            val newWebp = try {
                scaled = if (maxOf(decoded.width, decoded.height) > THUMB_MAX) {
                    scaleDown(decoded, THUMB_MAX)
                } else {
                    decoded
                }
                compressThumbWebp(scaled, quality = 80)
            } finally {
                if (scaled != null && !scaled.isRecycled) {
                    scaled.recycle()
                }
                if (!decoded.isRecycled) {
                    decoded.recycle()
                }
            }
            val encrypted = crypto.encryptBytes(newWebp)
            val tmpFile = File(thumbDir, "$thumbName.slimtmp")
            tmpFile.writeBytes(encrypted)
            Files.move(
                tmpFile.toPath(),
                thumbFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
            evictThumbnails(thumbName)
            converted++
            bytesSaved += (oldSize - thumbFile.length()).coerceAtLeast(0L)
        }
        onProgress(candidates.size, candidates.size, "缩略图瘦身完成")
        StorageSlimResult(candidates.size, converted, bytesSaved)
    }

    suspend fun archiveLargePngsToWebp(
        minBytes: Long = 2L * 1024L * 1024L,
        onProgress: (done: Int, total: Int, label: String) -> Unit = { _, _, _ -> },
    ): StorageSlimResult = withContext(Dispatchers.IO) {
        val candidates = mediaDao.allIncludingTrashOnce().filter {
            !it.isExternalLink &&
                it.mediaType == "image" &&
                it.mimeType.equals("image/png", ignoreCase = true) &&
                it.sizeBytes >= minBytes
        }
        var converted = 0
        var bytesSaved = 0L
        candidates.forEachIndexed { index, entity ->
            onProgress(index, candidates.size, entity.displayName)
            val source = File(mediaDir, entity.encryptedName)
            if (!source.exists()) return@forEachIndexed
            val temp = File(appContext.cacheDir, "slim_png_${entity.id}.png")
            try {
                decryptFile(source, temp)
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(temp.absolutePath, bounds)
                val pixelCount = bounds.outWidth.toLong() * bounds.outHeight.toLong()
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0 || pixelCount > MAX_ARCHIVE_PNG_PIXELS) {
                    AppLogger.w(
                        "StorageSlim",
                        "跳过超大或异常 PNG 瘦身: ${entity.displayName} (${bounds.outWidth}x${bounds.outHeight})",
                    )
                    return@forEachIndexed
                }
                val fullOpts = BitmapFactory.Options().apply {
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                    inScaled = false
                }
                val outStream = java.io.ByteArrayOutputStream()
                var rawBmp: Bitmap? = null
                var rotated: Bitmap? = null
                val ok = try {
                    rawBmp = BitmapFactory.decodeFile(temp.absolutePath, fullOpts) ?: return@forEachIndexed
                    rotated = applyExifRotation(temp, rawBmp)
                    rotated.compress(webpLossyFormat(), 92, outStream)
                } catch (oom: OutOfMemoryError) {
                    AppLogger.w("StorageSlim", "PNG 瘦身内存不足已跳过: ${entity.displayName}", oom)
                    return@forEachIndexed
                } finally {
                    if (rotated != null && rotated !== rawBmp && !rotated.isRecycled) {
                        rotated.recycle()
                    }
                    if (rawBmp != null && !rawBmp.isRecycled) {
                        rawBmp.recycle()
                    }
                }
                if (!ok) return@forEachIndexed
                val webpBytes = outStream.toByteArray()
                if (webpBytes.isEmpty() || webpBytes.size.toLong() >= entity.sizeBytes) {
                    return@forEachIndexed
                }
                val newHash = MessageDigest.getInstance("SHA-256").digest(webpBytes).toHex()
                val newEncName = "${UUID.randomUUID()}.bin"
                val newEncFile = File(mediaDir, newEncName)
                webpBytes.inputStream().use { inp ->
                    newEncFile.outputStream().use { dst -> crypto.encrypt(inp, dst) }
                }
                val (stem, _) = splitNameAndExt(entity.displayName)
                val updatedName = "${stem.ifBlank { "image" }}.webp"
                mediaDao.update(
                    entity.copy(
                        displayName = updatedName,
                        mimeType = "image/webp",
                        encryptedName = newEncName,
                        sizeBytes = webpBytes.size.toLong(),
                        contentHash = newHash,
                    ),
                )
                val cachePrefix = "${entity.id}_"
                fullImageCache.snapshot().keys
                    .filter { it.startsWith(cachePrefix) }
                    .forEach { fullImageCache.remove(it) }
                source.delete()
                converted++
                bytesSaved += (entity.sizeBytes - webpBytes.size.toLong()).coerceAtLeast(0L)
            } finally {
                temp.delete()
            }
        }
        onProgress(candidates.size, candidates.size, "原图无感瘦身完成")
        StorageSlimResult(candidates.size, converted, bytesSaved)
    }

    /**
     * Hybrid SigLIP2 + bilingual TagCatalog semantic search. Returns scored [SemanticSearchHit]s
     * ordered by descending relevance while respecting non-query attributes of [baseFilter].
     */
    /**
     * 语义检索（WP5 8.1）。
     *
     * 现役图像向量是主模型 `emb_sem`（768 维），文本塔是 512 维 —— **不在同一向量空间**。
     * 维度不一致时余弦恒为 0，旧实现会静默退化成标签匹配却仍宣称"语义搜索"。
     * 现在显式返回 [SemanticSearchMode]，由界面明示"当前使用标签搜索"。
     */
    suspend fun semanticSearch(
        query: String,
        baseFilter: MediaFilterState,
        limit: Int = 200,
    ): SemanticSearchOutcome = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            return@withContext SemanticSearchOutcome(emptyList(), SemanticSearchMode.LEXICAL_ONLY_NO_QUERY)
        }
        val allowedIds = mediaDao.filteredIds(MediaQueryBuilder.buildIdsQuery(baseFilter.copy(query = ""))).toHashSet()
        if (allowedIds.isEmpty()) {
            return@withContext SemanticSearchOutcome(emptyList(), SemanticSearchMode.FULL)
        }

        val allEntities = mediaDao.allOnce().filter { it.id in allowedIds }
        val siglipVecById = cachedSiglipVectors ?: mediaDao.allActiveAiFeatures()
            .asSequence()
            .mapNotNull { feature -> feature.siglipVec?.let { feature.mediaId to it } }
            .toMap()
            .also { cachedSiglipVectors = it }

        // Extract Chinese natural-language parts + core TagCatalog concepts ("戴护目镜的兽人" -> ["护目镜", "兽人"])
        val trimmedLower = trimmed.lowercase()
        val rawSegments = trimmedLower
            .split(SEMANTIC_PARTICLE_RE)
            .map { it.trim() }
            .filter { it.length >= 2 }
        val catalog = runCatching { TagCatalog.load(appContext) }.getOrNull()
        val matchedConceptRules = if (catalog != null) {
            val candidates = catalog.defs.filter { rule ->
                val zhLower = rule.zh.lowercase()
                val baseZh = rule.zh.substringBefore('（').lowercase()
                (zhLower.length >= 2 && trimmedLower.contains(zhLower)) ||
                    (baseZh.length >= 2 && trimmedLower.contains(baseZh)) ||
                    (rule.en.length >= 3 && trimmedLower.contains(rule.en.replace('_', ' ').lowercase()))
            }.sortedByDescending { cand ->
                cand.zh.substringBefore('（').length.coerceAtLeast(cand.zh.length)
            }
            val kept = ArrayList<TagRule>()
            for (cand in candidates) {
                val zhL = cand.zh.lowercase()
                val baseL = cand.zh.substringBefore('（').lowercase()
                val subsumed = kept.any { prev ->
                    val prevBase = prev.zh.substringBefore('（').lowercase()
                    (prev.zh.lowercase().contains(zhL) || prevBase.contains(baseL)) &&
                        rawSegments.none { it == zhL || it == baseL }
                }
                if (!subsumed && kept.none { it.zh == cand.zh }) {
                    kept += cand
                }
                if (kept.size >= 8) break
            }
            kept
        } else {
            emptyList()
        }
        val matchedConcepts = buildSet {
            matchedConceptRules.forEach { rule ->
                add(rule.zh.lowercase())
                val baseZh = rule.zh.substringBefore('（').lowercase()
                if (baseZh.length >= 2) add(baseZh)
            }
        }
        val coreTerms = buildList {
            rawSegments.forEach { if (it !in this) add(it) }
            matchedConceptRules.forEach { rule ->
                val baseZh = rule.zh.substringBefore('（').lowercase()
                val preferred = if (baseZh.length >= 2) baseZh else rule.zh.lowercase()
                if (preferred !in this) add(preferred)
            }
        }

        val zhVec = autoTagger.encodeTextQuery(trimmed)
        val enTerms = matchedConceptRules.map { it.en.replace('_', ' ') }.distinct().take(6)
        val enVec = if (enTerms.isNotEmpty()) {
            autoTagger.encodeTextQuery("an illustration of ${enTerms.joinToString(", ")}")
        } else {
            null
        }
        val hasQueryVec = zhVec != null || enVec != null
        // 先判断图像/文本是否同空间：不同空间直接跳过余弦计算，并明示降级。
        val textDim = zhVec?.size ?: enVec?.size
        val imageSample = siglipVecById.values.firstOrNull()
        val semanticCompatible = imageSample != null &&
            textDim != null &&
            AiFeatureCodec.semanticSpaceCompatible(imageSample, FloatArray(textDim))
        val mode = when {
            !hasQueryVec -> SemanticSearchMode.LEXICAL_ONLY_NO_TEXT_TOWER
            !semanticCompatible -> SemanticSearchMode.LEXICAL_ONLY_INCOMPATIBLE
            else -> SemanticSearchMode.FULL
        }

        var sumCos = 0.0
        var vecCount = 0
        val rawCosMap = HashMap<Long, Float>(allEntities.size)
        if (hasQueryVec && semanticCompatible) {
            for (e in allEntities) {
                val vec = siglipVecById[e.id] ?: continue
                val cosZh = zhVec?.let { AiFeatureCodec.cosineFloat16VsFloat(vec, it) } ?: -1f
                val cosEn = enVec?.let { AiFeatureCodec.cosineFloat16VsFloat(vec, it) * 0.96f } ?: -1f
                val cos = maxOf(cosZh, cosEn)
                if (cos > -0.5f) {
                    rawCosMap[e.id] = cos
                    sumCos += cos
                    vecCount++
                }
            }
        }
        // Library z-score calibration (#11) filters domain bias (e.g. homogeneous art collections)
        val meanCos = if (vecCount > 0) (sumCos / vecCount).toFloat() else 0.042f
        val stdDev = if (vecCount >= 8) {
            var sqSum = 0.0
            rawCosMap.values.forEach { c ->
                val d = c - meanCos
                sqSum += d * d
            }
            sqrt(sqSum / vecCount).toFloat().coerceAtLeast(0.012f)
        } else {
            0.018f
        }

        val hits = ArrayList<SemanticSearchHit>()
        for (entity in allEntities) {
            val lowerTags = entity.tagList().map { it.lowercase() }
            val lowerName = entity.displayName.lowercase()
            var lexicalScore = 0f

            if (lowerName.contains(trimmedLower) || lowerTags.any { it.contains(trimmedLower) }) {
                lexicalScore += 0.55f
            }
            if (coreTerms.isNotEmpty()) {
                var termHits = 0
                for (t in coreTerms) {
                    val matched = lowerName.contains(t) || lowerTags.any { it.contains(t) }
                    if (matched) termHits++
                }
                if (termHits > 0) {
                    lexicalScore += if (termHits == coreTerms.size && coreTerms.size >= 2) {
                        0.72f
                    } else {
                        0.32f * (termHits.toFloat() / coreTerms.size)
                    }
                }
            }
            if (matchedConcepts.isNotEmpty()) {
                val conceptExact = lowerTags.count { it in matchedConcepts }
                lexicalScore += (conceptExact * 0.14f).coerceAtMost(0.42f)
            }

            val rawCos = rawCosMap[entity.id] ?: 0f
            val zScore = if (vecCount > 0 && rawCos > 0f) (rawCos - meanCos) / stdDev else 0f
            val hasSemanticMatch = hasQueryVec && if (vecCount >= 8) {
                zScore >= 1.45f && rawCos >= 0.055f
            } else {
                rawCos >= 0.070f
            }
            if (lexicalScore > 0f || hasSemanticMatch) {
                val semanticScore = if (hasSemanticMatch) {
                    ((zScore - 1.0f) / 3.0f).coerceIn(0.12f, 0.85f)
                } else {
                    0f
                }
                val combined = when {
                    lexicalScore > 0f && semanticScore > 0f ->
                        (lexicalScore * 0.65f + semanticScore * 0.55f).coerceIn(0.10f, 0.99f)
                    lexicalScore > 0f -> lexicalScore.coerceIn(0.10f, 0.99f)
                    else -> semanticScore
                }
                hits += SemanticSearchHit(item = entity.toUi(), score = combined)
            }
        }
        hits.sortByDescending { it.score }
        SemanticSearchOutcome(hits.take(limit), mode)
    }

    /**
     * 统一建夹 / 并入接口（WP3 6.4）。
     *
     * 三个相似入口（同角色/画风、差分、视觉近似）都走这一条路径：
     * - [albumId] 非空 → 并入已有夹；为空 → 按 [name] 新建（同名自动加后缀，不静默复用）；
     * - 写入前复核媒体仍存在且未进回收站，目标相册仍存在；
     * - 单事务 + 幂等关联（已关联的计为 skipped，不重复写）；
     * - 返回结构化结果，成功/复用/部分成功/无有效成员/目标失效/失败都可区分。
     */
    suspend fun mergeIntoAlbum(
        albumId: Long?,
        name: String,
        orderedIds: List<Long>,
        clusterKind: String? = null,
        readMode: String = "standard",
    ): AlbumMergeResult = withContext(Dispatchers.IO) {
        val ids = orderedIds.distinct()
        if (ids.isEmpty()) {
            return@withContext AlbumMergeResult(
                status = AlbumMergeStatus.NO_VALID_MEMBERS,
                message = "没有可加入的成员",
            )
        }
        val safeReadMode = if (readMode in setOf("standard", "webtoon", "manga_rtl")) readMode else "standard"
        try {
            database.withTransaction {
                val active = ids.mapNotNull { id ->
                    mediaDao.get(id)?.takeIf { it.trashedAt == 0L }?.id
                }
                if (active.isEmpty()) {
                    return@withTransaction AlbumMergeResult(
                        status = AlbumMergeStatus.NO_VALID_MEMBERS,
                        requested = ids.size,
                        skipped = ids.size,
                        message = "成员都已删除或在回收站",
                    )
                }
                val now = System.currentTimeMillis()
                var reused = false
                val target = if (albumId != null) {
                    albumDao.allAlbumsOnce().firstOrNull { it.id == albumId }
                        ?: return@withTransaction AlbumMergeResult(
                            status = AlbumMergeStatus.TARGET_INVALID,
                            requested = ids.size,
                            message = "目标收藏夹已不存在",
                        )
                } else {
                    val rawName = name.trim().ifBlank { "相似作品" }.take(60)
                    val existing = albumDao.findByName(rawName)
                    if (existing != null) {
                        reused = true
                        existing
                    } else {
                        val newId = albumDao.insert(
                            AlbumEntity(
                                name = rawName,
                                createdAt = now,
                                coverMediaId = active.firstOrNull(),
                                sortMode = "natural",
                                readMode = safeReadMode,
                                clusterKind = clusterKind,
                                collapseInGallery = clusterKind != null,
                            ),
                        )
                        AlbumEntity(
                            id = newId,
                            name = rawName,
                            createdAt = now,
                            coverMediaId = active.firstOrNull(),
                            readMode = safeReadMode,
                            clusterKind = clusterKind,
                            collapseInGallery = clusterKind != null,
                        )
                    }
                }
                if (safeReadMode != "standard" && target.readMode != safeReadMode) {
                    albumDao.setAlbumReadMode(target.id, safeReadMode)
                }
                if (clusterKind != null && target.clusterKind.isNullOrBlank()) {
                    albumDao.updateClusterMeta(target.id, clusterKind, true)
                }
                if (target.coverMediaId == null) {
                    active.firstOrNull()?.let { albumDao.setAlbumCover(target.id, it) }
                }
                var linked = 0
                var already = 0
                active.forEachIndexed { index, mediaId ->
                    if (albumDao.isLinked(target.id, mediaId)) {
                        already++
                    } else {
                        albumDao.link(AlbumMediaCrossRef(target.id, mediaId, addedAt = now + index))
                        linked++
                    }
                }
                if (linked > 0) mediaDao.touchCollectionsUpdatedAt(active, now)
                val skipped = ids.size - active.size + already
                AlbumMergeResult(
                    status = when {
                        linked == 0 -> AlbumMergeStatus.REUSED_EXISTING
                        skipped > 0 -> AlbumMergeStatus.PARTIAL
                        reused -> AlbumMergeStatus.REUSED_EXISTING
                        else -> AlbumMergeStatus.SUCCESS
                    },
                    albumId = target.id,
                    albumName = target.name,
                    requested = ids.size,
                    linked = linked,
                    skipped = skipped,
                    message = when {
                        linked == 0 -> "「${target.name}」已包含所选成员"
                        skipped > 0 -> "已加入「${target.name}」$linked 项，跳过 $skipped 项"
                        else -> "已加入「${target.name}」$linked 项"
                    },
                )
            }
        } catch (e: Throwable) {
            if (!TaggingGates.shouldIsolateFailure(e)) throw e
            AppLogger.e("AlbumMerge", "统一建夹失败", e)
            AlbumMergeResult(
                status = AlbumMergeStatus.FAILED,
                requested = ids.size,
                message = "建夹失败：${e.message ?: e.javaClass.simpleName}".take(200),
            )
        }
    }

    suspend fun createAlbumWithItems(
        name: String,
        orderedIds: List<Long>,
        coverMediaId: Long? = orderedIds.firstOrNull(),
        sortMode: String = "natural",
        readMode: String = "standard",
        clusterKind: String? = null,
        collapseInGallery: Boolean = false,
    ): Long? = withContext(Dispatchers.IO) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return@withContext null
        val safeReadMode = if (readMode in setOf("standard", "webtoon", "manga_rtl")) readMode else "standard"
        val now = System.currentTimeMillis()
        val existing = albumDao.findByName(trimmed)
        val albumId = existing?.id ?: albumDao.insert(
            AlbumEntity(
                name = trimmed,
                createdAt = now,
                coverMediaId = coverMediaId,
                sortMode = sortMode,
                readMode = safeReadMode,
                clusterKind = clusterKind,
                collapseInGallery = collapseInGallery,
            ),
        )
        if (existing != null) {
            if (safeReadMode != "standard" && existing.readMode != safeReadMode) {
                albumDao.setAlbumReadMode(albumId, safeReadMode)
            }
            val nextCollapse = existing.collapseInGallery || collapseInGallery
            if (clusterKind != null || collapseInGallery) {
                albumDao.updateClusterMeta(
                    albumId,
                    existing.clusterKind ?: clusterKind,
                    nextCollapse,
                )
            }
            if (existing.coverMediaId == null && nextCollapse) {
                val resolvedCover = coverMediaId ?: orderedIds.firstOrNull()
                if (resolvedCover != null) {
                    albumDao.setAlbumCover(albumId, resolvedCover)
                }
            }
        }
        orderedIds.forEachIndexed { idx, mediaId ->
            albumDao.link(AlbumMediaCrossRef(albumId, mediaId, addedAt = now + idx))
        }
        if (orderedIds.isNotEmpty()) {
            mediaDao.touchCollectionsUpdatedAt(orderedIds, now)
        }
        invalidateSeriesCache()
        albumId
    }

    /**
     * 事务化串行批量建夹/并入：确保所有勾选组全部落库并统一失效缓存后再返回 UI，
     * 避免并发抢 SQLite 写锁或提前触发重扫导致的「要连点好几次才成功」。
     */
    suspend fun createAlbumsBatch(
        requests: List<BatchAlbumCreateRequest>,
    ): BatchAlbumCreateResult = withContext(Dispatchers.IO) {
        if (requests.isEmpty()) return@withContext BatchAlbumCreateResult(emptySet(), emptyList())
        val completedSigs = LinkedHashSet<String>()
        val touchedAlbumIds = ArrayList<Long>(requests.size)

        database.withTransaction {
            val now = System.currentTimeMillis()
            val existingAlbums = albumDao.allAlbumsOnce()
            val existingById = existingAlbums.associateBy { it.id }
            val usedNames = existingAlbums.mapTo(HashSet()) { it.name.trim().lowercase() }

            requests.forEachIndexed { reqIndex, req ->
                val rawName = req.name.trim()
                if (rawName.isEmpty() || req.orderedIds.isEmpty()) return@forEachIndexed
                val safeReadMode = if (req.readMode in setOf("standard", "webtoon", "manga_rtl")) {
                    req.readMode
                } else {
                    "standard"
                }
                val baseTs = now + reqIndex * 1_000L
                val targetExisting = req.targetExistingAlbumId?.let { existingById[it] }
                val albumId = if (targetExisting != null) {
                    if (safeReadMode != "standard" && targetExisting.readMode != safeReadMode) {
                        albumDao.setAlbumReadMode(targetExisting.id, safeReadMode)
                    }
                    val nextCollapse = targetExisting.collapseInGallery || req.collapseInGallery
                    if (req.clusterKind != null || req.collapseInGallery) {
                        albumDao.updateClusterMeta(
                            targetExisting.id,
                            targetExisting.clusterKind ?: req.clusterKind,
                            nextCollapse,
                        )
                    }
                    if (targetExisting.coverMediaId == null && nextCollapse) {
                        req.orderedIds.firstOrNull()?.let { albumDao.setAlbumCover(targetExisting.id, it) }
                    }
                    targetExisting.id
                } else {
                    var uniqueName = rawName
                    var suffix = 2
                    while (uniqueName.lowercase() in usedNames) {
                        uniqueName = "${rawName.take(40)} ($suffix)"
                        suffix++
                    }
                    usedNames += uniqueName.lowercase()
                    albumDao.insert(
                        AlbumEntity(
                            name = uniqueName,
                            createdAt = baseTs,
                            coverMediaId = req.orderedIds.firstOrNull(),
                            sortMode = "natural",
                            readMode = safeReadMode,
                            clusterKind = req.clusterKind,
                            collapseInGallery = req.collapseInGallery,
                        ),
                    )
                }

                req.orderedIds.forEachIndexed { idx, mediaId ->
                    albumDao.link(AlbumMediaCrossRef(albumId, mediaId, addedAt = baseTs + idx))
                }
                mediaDao.touchCollectionsUpdatedAt(req.orderedIds, baseTs)
                completedSigs += req.signature
                touchedAlbumIds += albumId
            }
        }

        val distinctAlbumIds = touchedAlbumIds.distinct()
        invalidateSeriesCache()
        distinctAlbumIds.forEach { albumId ->
            runCatching { refineAlbumClusterTags(albumId) }
        }
        AppLogger.i(
            "SeriesBatch",
            "batch created groups=${completedSigs.size} albums=${distinctAlbumIds.size}",
        )
        BatchAlbumCreateResult(
            completedSignatures = completedSigs,
            createdAlbumIds = distinctAlbumIds,
        )
    }

    /**
     * 每个文件夹独立排版（v11）。
     *
     * 只写这一条记录，其它文件夹完全不受影响——这是"全局共用一个 albumLayout"的替代方案。
     */
    suspend fun setAlbumLayoutMode(albumId: Long, mode: String) = withContext(Dispatchers.IO) {
        val safe = if (mode in setOf("grid", "staggered", "list")) mode else "grid"
        albumDao.setAlbumLayoutMode(albumId, safe)
    }

    suspend fun setAlbumGridColumns(albumId: Long, columns: Int) = withContext(Dispatchers.IO) {
        albumDao.setAlbumGridColumns(albumId, if (columns in 2..4) columns else 0)
    }

    suspend fun setAlbumStackInGallery(albumId: Long, enabled: Boolean) = withContext(Dispatchers.IO) {
        albumDao.setCollapseInGallery(albumId, enabled)
        invalidateSeriesCache()
    }

    suspend fun persistSeriesGroups(groups: List<SeriesGroupEntity>) = withContext(Dispatchers.IO) {
        if (groups.isNotEmpty()) albumDao.upsertSeriesGroups(groups)
    }

    suspend fun loadSeriesGroups(): List<SeriesGroupEntity> = withContext(Dispatchers.IO) {
        albumDao.allSeriesGroupsOnce()
    }

    suspend fun bindSeriesGroup(signature: String, albumId: Long) = withContext(Dispatchers.IO) {
        albumDao.bindSeriesGroupToAlbum(signature, albumId)
    }

    suspend fun updateAlbumClusterMeta(
        albumId: Long,
        clusterKind: String?,
        collapseInGallery: Boolean,
    ) = withContext(Dispatchers.IO) {
        albumDao.updateClusterMeta(albumId, clusterKind, collapseInGallery)
        if (collapseInGallery) {
            val row = albumDao.allAlbumsWithItemsOnce().firstOrNull { it.album.id == albumId }
            if (row != null && row.album.coverMediaId == null) {
                val activeIds = row.items.asSequence().filter { it.trashedAt == 0L }.map { it.id }.toHashSet()
                val firstLink = row.links
                    .asSequence()
                    .filter { it.mediaId in activeIds }
                    .sortedWith(compareBy<AlbumMediaCrossRef> { it.addedAt }.thenBy { it.mediaId })
                    .firstOrNull()
                val resolvedCover = firstLink?.mediaId ?: row.items.firstOrNull { it.trashedAt == 0L }?.id
                if (resolvedCover != null) {
                    albumDao.setAlbumCover(albumId, resolvedCover)
                }
            }
        }
        invalidateSeriesCache()
    }

    fun observeViewHistory(limit: Int = 50): Flow<List<MediaEntity>> =
        mediaDao.observeViewHistory(limit)

    fun observeViewHistoryWithTime(limit: Int = 50): Flow<List<ViewHistoryRow>> =
        mediaDao.observeViewHistoryWithTime(limit)

    suspend fun recordViewHistory(
        mediaId: Long,
        viewedAt: Long = System.currentTimeMillis(),
        limit: Int = 50,
    ) = withContext(Dispatchers.IO) {
        mediaDao.recordViewHistory(mediaId, viewedAt, limit)
    }

    suspend fun clearViewHistory() = withContext(Dispatchers.IO) {
        mediaDao.clearViewHistory()
    }

    suspend fun renameMedia(
        mediaId: Long,
        newStemOrName: String,
        preserveExtension: Boolean = true,
    ): Boolean = withContext(Dispatchers.IO) {
        val entity = mediaDao.get(mediaId) ?: return@withContext false
        val cleaned = sanitizeFileName(newStemOrName)
        if (cleaned.isEmpty()) return@withContext false
        val (_, origExt) = splitNameAndExt(entity.displayName)
        val finalName = if (preserveExtension && origExt.isNotEmpty() &&
            !cleaned.endsWith(origExt, ignoreCase = true)
        ) {
            "$cleaned$origExt"
        } else {
            cleaned
        }
        if (finalName == entity.displayName) return@withContext true
        mediaDao.updateDisplayName(mediaId, finalName)
        true
    }

    suspend fun batchRenameMedia(
        orderedIds: List<Long>,
        prefix: String,
        startNumber: Int = 1,
        padDigits: Int = 2,
    ): Int = withContext(Dispatchers.IO) {
        if (orderedIds.isEmpty()) return@withContext 0
        val cleanPrefix = sanitizeFileName(prefix).trimEnd('_', '-', ' ')
        if (cleanPrefix.isEmpty()) return@withContext 0
        val width = maxOf(
            padDigits,
            (startNumber + orderedIds.size - 1).coerceAtLeast(1).toString().length,
        )
        var renamed = 0
        orderedIds.forEachIndexed { idx, id ->
            val entity = mediaDao.get(id) ?: return@forEachIndexed
            val (_, origExt) = splitNameAndExt(entity.displayName)
            val seq = (startNumber + idx).coerceAtLeast(0).toString().padStart(width, '0')
            val finalName = "${cleanPrefix}_$seq$origExt"
            if (finalName != entity.displayName) {
                mediaDao.updateDisplayName(id, finalName)
            }
            renamed++
        }
        renamed
    }

    @Suppress("DEPRECATION")
    suspend fun cropImage(
        mediaId: Long,
        rect: CropNormalizedRect,
        rotationQuarters: Int = 0,
        saveMode: CropSaveMode = CropSaveMode.SAVE_AS_NEW,
    ): Long? = withContext(Dispatchers.IO) {
        val entity = mediaDao.get(mediaId) ?: return@withContext null
        if (entity.mediaType != "image") return@withContext null

        val sourceBmp = loadFullImage(entity, maxSize = 4096) ?: return@withContext null
        val q = ((rotationQuarters % 4) + 4) % 4
        val rotated = if (q != 0) {
            val matrix = Matrix().apply { postRotate(q * 90f) }
            Bitmap.createBitmap(sourceBmp, 0, 0, sourceBmp.width, sourceBmp.height, matrix, true)
        } else {
            sourceBmp
        }
        var cropped: Bitmap? = null
        try {
            val l = rect.left.coerceIn(0f, 0.98f)
            val t = rect.top.coerceIn(0f, 0.98f)
            val r = rect.right.coerceIn(l + 0.02f, 1f)
            val b = rect.bottom.coerceIn(t + 0.02f, 1f)
            val px = (l * rotated.width).toInt().coerceIn(0, (rotated.width - 1).coerceAtLeast(0))
            val py = (t * rotated.height).toInt().coerceIn(0, (rotated.height - 1).coerceAtLeast(0))
            val pw = ((r * rotated.width).toInt() - px).coerceIn(1, (rotated.width - px).coerceAtLeast(1))
            val ph = ((b * rotated.height).toInt() - py).coerceIn(1, (rotated.height - py).coerceAtLeast(1))
            cropped = Bitmap.createBitmap(rotated, px, py, pw, ph)
            val croppedW = cropped.width
            val croppedH = cropped.height

            val (format, outMime, outExt) = when {
                entity.mimeType.equals("image/png", ignoreCase = true) ->
                    Triple(Bitmap.CompressFormat.PNG, "image/png", ".png")
                entity.mimeType.equals("image/webp", ignoreCase = true) -> {
                    val fmt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        Bitmap.CompressFormat.WEBP_LOSSY
                    } else {
                        Bitmap.CompressFormat.WEBP
                    }
                    Triple(fmt, "image/webp", ".webp")
                }
                else -> Triple(Bitmap.CompressFormat.JPEG, "image/jpeg", ".jpg")
            }
            val encodedOut = java.io.ByteArrayOutputStream()
            val quality = if (format == Bitmap.CompressFormat.PNG) 100 else 92
            if (!cropped.compress(format, quality, encodedOut)) return@withContext null
            val croppedBytes = encodedOut.toByteArray()
            val contentHash = MessageDigest.getInstance("SHA-256").digest(croppedBytes).toHex()
            val pHash = runCatching { PerceptualHash.computeFromBitmap(cropped) }.getOrNull()

            // 所有权：缩略图用**副本**，cropped 仍归本函数所有，由 finally 统一释放。
            val thumbBmp = scaleDownCopy(cropped, THUMB_MAX)
            val thumbBytes = try {
                compressThumbWebp(thumbBmp)
            } finally {
                if (!thumbBmp.isRecycled) runCatching { thumbBmp.recycle() }
            }

            val uuid = UUID.randomUUID().toString()
            val newEncName = "$uuid.bin"
            val newThumbName = "$uuid.thumb.bin"
            val newEncFile = File(mediaDir, newEncName)
            val newThumbFile = File(thumbDir, newThumbName)
            try {
                croppedBytes.inputStream().use { src ->
                    newEncFile.outputStream().use { dst -> crypto.encrypt(src, dst) }
                }
                newThumbFile.writeBytes(crypto.encryptBytes(thumbBytes))
            } catch (e: Exception) {
                newEncFile.delete()
                newThumbFile.delete()
                throw e
            }

            val effectiveOverwrite = saveMode == CropSaveMode.OVERWRITE && !entity.isExternalLink
            if (effectiveOverwrite) {
                val oldEncName = entity.encryptedName
                val oldThumbName = entity.encryptedThumbName
                mediaDao.update(
                    entity.copy(
                        mimeType = outMime,
                        encryptedName = newEncName,
                        encryptedThumbName = newThumbName,
                        sizeBytes = croppedBytes.size.toLong(),
                        width = croppedW,
                        height = croppedH,
                        contentHash = contentHash,
                        perceptualHash = pHash,
                    ),
                )
                val cachePrefix = "${entity.id}_"
                fullImageCache.snapshot().keys
                    .filter { it.startsWith(cachePrefix) }
                    .forEach { fullImageCache.remove(it) }
                oldThumbName?.let {
                    evictThumbnails(it)
                    File(thumbDir, it).delete()
                }
                if (oldEncName.isNotBlank()) {
                    File(mediaDir, oldEncName).delete()
                }
                return@withContext entity.id
            } else {
                val (stem, _) = splitNameAndExt(entity.displayName)
                val now = System.currentTimeMillis()
                val newName = "${stem.ifBlank { "image" }}_crop$outExt"
                val insertedId = mediaDao.insert(
                    MediaEntity(
                        displayName = newName,
                        mimeType = outMime,
                        mediaType = "image",
                        encryptedName = newEncName,
                        encryptedThumbName = newThumbName,
                        sizeBytes = croppedBytes.size.toLong(),
                        width = croppedW,
                        height = croppedH,
                        durationMs = null,
                        takenAt = now,
                        importedAt = now,
                        isR18 = entity.isR18,
                        favorite = entity.favorite,
                        tagsJson = entity.tagsJson,
                        tagStatus = entity.tagStatus,
                        contentHash = contentHash,
                        tagsUpdatedAt = entity.tagsUpdatedAt,
                        taggedAt = entity.taggedAt,
                        perceptualHash = pHash,
                        collectionsUpdatedAt = now,
                        suppressedTagsJson = entity.suppressedTagsJson,
                    ),
                )
                val tags = entity.tagList()
                if (tags.isNotEmpty()) {
                    mediaDao.insertMediaTags(
                        tags.map { t -> MediaTagEntity(insertedId, t, 1.0f, "manual") },
                    )
                }
                val albumLinks = albumDao.allAlbumsWithItemsOnce()
                    .filter { row -> row.items.any { it.id == entity.id } }
                albumLinks.forEach { row ->
                    albumDao.link(AlbumMediaCrossRef(row.album.id, insertedId, addedAt = now))
                }
                return@withContext insertedId
            }
        } finally {
            // 位图所有权表（WP2 5.2）：
            // · sourceBmp 由 loadFullImage 从缓存借出 → 只读，禁止 recycle；
            // · rotated 仅在本函数创建时拥有；
            // · cropped 始终由本函数创建并拥有。
            if (rotated !== sourceBmp) {
                runCatching { if (!rotated.isRecycled) rotated.recycle() }
            }
            cropped?.let { runCatching { if (!it.isRecycled) it.recycle() } }
        }
    }

    /**
     * 套图扫描（WP4 7.1 分层）。
     *
     * 1. **原始检测层**：只看媒体、标签、稀疏/语义/视觉特征与 `detectorVersion`；
     * 不读"是否已忽略"，也不因相册成员变化而重算。
     * 2. **UI 投影层**：用当前完整相册成员关系生成归档目标、增量成员与忽略过滤。
     *
     * 因此：相册改名/成员变化只重跑投影（廉价），不会触发全库特征重算；
     * 也不再按"超过 60 组"静默截断候选。
     */
    data class SeriesScanProgress(
        val fraction: Float = 0f,
        val stage: String = "",
        val done: Int = 0,
        val total: Int = 0,
    )

    suspend fun scanSeriesClusters(
        ignoredSignatures: Set<String> = emptySet(),
        forceRefresh: Boolean = false,
        onProgress: (SeriesScanProgress) -> Unit = {},
    ): List<SeriesClusterCandidate> = withContext(Dispatchers.IO) {
        onProgress(SeriesScanProgress(0.08f, "正在加载图库文件与视觉特征…"))
        val allMedia = mediaDao.allOnce()
        val features = mediaDao.allActiveAiFeatures().associateBy { it.mediaId }

        val rawKey = rawSeriesCacheKey(allMedia, features)
        val raw = if (!forceRefresh) {
            cachedRawSeries?.takeIf { it.signatureKey == rawKey }?.candidates
        } else {
            null
        } ?: run {
            onProgress(SeriesScanProgress(0.25f, "正在分析文件名、感知哈希与视觉相似度…", 0, allMedia.size))
            val detected = SeriesClusterDetector.detect(
                allMedia = allMedia,
                // 原始层不接相册：是否已归档属于投影层，不能反过来影响检测结果。
                albums = emptyList(),
                ignoredSignatures = emptySet(),
                aiFeatures = features,
            )
            val refined = verifyAndRefineClusters(detected, features) { done, total ->
                val f = 0.30f + (done.toFloat() / total.coerceAtLeast(1)) * 0.62f
                onProgress(SeriesScanProgress(f, "正在像素校验候选分组…", done, total))
            }
            RawSeriesCacheEntry(rawKey, refined).also { cachedRawSeries = it }.candidates
        }

        onProgress(SeriesScanProgress(0.96f, "正在整理分组结果…"))
        val albums = albumDao.allAlbumsWithItemsOnce()
        val persisted = runCatching { albumDao.allSeriesGroupsOnce() }.getOrDefault(emptyList())
        val projected = projectSeriesCandidates(
            raw = raw,
            albums = albums,
            ignoredSignatures = ignoredSignatures,
            persisted = persisted,
        )
        persistSeriesProjection(projected)
        onProgress(SeriesScanProgress(1f, "扫描完成"))
        projected
    }

    /**
     * 原始检测缓存的键：只包含真正影响检测结果的输入版本。
     *
     * - 媒体成员：数量 + 最新导入时间；
     * - 标签：`tagsUpdatedAt` 的全局最大值（检测确实使用标签）；
     * - 特征：`media_ai_features.updatedAt` 最大值 + 行数（稀疏/语义/视觉向量）；
     * - 算法：`DETECTOR_VERSION`。
     *
     * 相册与忽略状态**不进入**此键：它们只影响投影。
     */
    private fun rawSeriesCacheKey(
        allMedia: List<MediaEntity>,
        features: Map<Long, MediaAiFeatureEntity>,
    ): String {
        val maxImported = allMedia.maxOfOrNull { it.importedAt } ?: 0L
        val maxTags = allMedia.maxOfOrNull { it.tagsUpdatedAt } ?: 0L
        val maxFeatureTs = features.values.maxOfOrNull { it.updatedAt } ?: 0L
        val featureBytes = features.values.sumOf { feature ->
            (feature.siglipVec?.size ?: 0).toLong() +
                (feature.dinov2Vec?.size ?: 0).toLong() +
                (feature.wdJtpSparse?.size ?: 0).toLong() +
                (feature.blockHash?.size ?: 0).toLong()
        }
        return "${allMedia.size}:$maxImported:$maxTags:${features.size}:$maxFeatureTs:$featureBytes:" +
            SeriesClusterDetector.DETECTOR_VERSION
    }

    /**
     * UI 投影：归档状态、增量成员与忽略过滤。
     *
     * - **完全归档**（同一相册已包含全部有效成员）才跳过；
     * - **部分归档**只保留"尚未归档的剩余成员"，已归档成员用于选择目标与排序；
     * - 不设"覆盖率 ≥80%""剩余不足 2 张即丢弃"这类会吞掉新成员的阈值；
     * - 忽略按 `stableGroupKey#memberSetHash` 记录：出现新成员时只提示增量变化。
     */
    private fun projectSeriesCandidates(
        raw: List<SeriesClusterCandidate>,
        albums: List<AlbumWithItems>,
        ignoredSignatures: Set<String>,
        persisted: List<SeriesGroupEntity>,
    ): List<SeriesClusterCandidate> {
        if (raw.isEmpty()) return emptyList()
        val activeMembers = albums.map { row ->
            row.album to row.items.asSequence().filter { it.trashedAt == 0L }.map { it.id }.toSet()
        }
        val albumsByMedia = HashMap<Long, MutableList<Pair<AlbumEntity, Set<Long>>>>()
        activeMembers.forEach { (album, ids) ->
            ids.forEach { mid -> albumsByMedia.getOrPut(mid) { mutableListOf() }.add(album to ids) }
        }
        val out = ArrayList<SeriesClusterCandidate>(raw.size)
        raw.forEach { candidate ->
            val memberIds = candidate.items.map { it.id }
            // 完全归档：存在一个相册包含全部成员。
            val fullyArchived = activeMembers.any { (_, ids) -> ids.containsAll(memberIds) }
            if (fullyArchived) return@forEach

            // 目标相册：覆盖成员最多的那个。
            val targetCounts = LinkedHashMap<AlbumEntity, Int>()
            memberIds.forEach { mid ->
                albumsByMedia[mid].orEmpty().forEach { (album, _) ->
                    targetCounts[album] = (targetCounts[album] ?: 0) + 1
                }
            }
            val target = targetCounts.entries.maxByOrNull { it.value }?.key
            val targetMembers = target?.let { album ->
                activeMembers.firstOrNull { it.first.id == album.id }?.second.orEmpty()
            } ?: emptySet()
            val archived = memberIds.filter { it in targetMembers }.toSet()
            val remaining = candidate.items.filterNot { it.id in archived }
            if (remaining.isEmpty()) return@forEach

            val incremental = archived.isNotEmpty()
            val memberSetHash = remaining.map { it.id }.sorted().joinToString(",")
            val stableKey = resolveStableGroupKey(candidate, remaining, persisted)
            val signature = "$stableKey#$memberSetHash"
            if (signature in ignoredSignatures || stableKey in ignoredSignatures) return@forEach

            out += candidate.copy(
                signature = signature,
                stableGroupKey = stableKey,
                memberSetHash = memberSetHash,
                items = remaining,
                targetExistingAlbum = target,
                incremental = incremental,
                reason = if (incremental) {
                    "${candidate.reason} · 增量 ${remaining.size} 项（已有 ${archived.size} 项归档）"
                } else {
                    candidate.reason
                },
            )
        }
        return out
    }

    /**
     * 稳定组身份：优先复用历史组（重叠成员 ≥ 50%），否则新建。
     *
     * 这样"新增成员"不会让组换身份，也不会让已忽略的组整组复活。
     */
    private fun resolveStableGroupKey(
        candidate: SeriesClusterCandidate,
        members: List<MediaEntity>,
        persisted: List<SeriesGroupEntity>,
    ): String {
        val ids = members.mapTo(HashSet()) { it.id }
        if (ids.isEmpty()) return "${candidate.kind.name}:empty"
        var bestKey: String? = null
        var bestOverlap = 0f
        persisted.forEach { group ->
            if (group.clusterKind != candidate.kind.name) return@forEach
            val prev = group.memberIds.split(',').mapNotNull { it.trim().toLongOrNull() }.toSet()
            if (prev.isEmpty()) return@forEach
            val intersection = prev.count { it in ids }.toFloat()
            val union = (prev + ids).size.toFloat()
            val jaccard = if (union > 0f) intersection / union else 0f
            if (jaccard >= 0.5f && jaccard > bestOverlap) {
                bestOverlap = jaccard
                bestKey = group.stableGroupKey.takeIf { it.isNotBlank() }
                    ?: group.signature.substringBefore('#')
            }
        }
        if (bestKey != null) return bestKey!!
        val anchor = ids.minOrNull() ?: 0L
        return "${candidate.kind.name}:$anchor"
    }

    private suspend fun persistSeriesProjection(candidates: List<SeriesClusterCandidate>) {
        if (candidates.isEmpty()) return
        val now = System.currentTimeMillis()
        runCatching {
            albumDao.upsertSeriesGroups(
                candidates.map { c ->
                    SeriesGroupEntity(
                        signature = c.signature,
                        clusterKind = c.kind.name,
                        albumId = c.targetExistingAlbum?.id,
                        memberIds = c.items.joinToString(",") { it.id.toString() },
                        memberCount = c.items.size,
                        suggestedName = c.suggestedName,
                        reason = c.reason,
                        detectedAt = now,
                        stableGroupKey = c.stableGroupKey,
                        memberSetHash = c.memberSetHash,
                        detectorVersion = c.detectorVersion,
                        ignoredMemberSetHash = "",
                    )
                },
            )
            albumDao.deleteSeriesGroupsBefore(now)
        }.onFailure { AppLogger.w("Series", "持久化套图结果失败: ${it.message}") }
    }

    /** 徽标数据源：只观察持久化候选数，不触发扫描。 */
    fun observeSeriesCandidateCount(): kotlinx.coroutines.flow.Flow<Int> = albumDao.observeSeriesGroupCount()

    suspend fun findSeriesClusterForMedia(
        mediaId: Long,
        ignoredSignatures: Set<String> = emptySet(),
    ): SeriesClusterCandidate? =
        scanSeriesClusters(ignoredSignatures = ignoredSignatures)
            .firstOrNull { c -> c.items.any { it.id == mediaId } }

    /**
     * 像素级精排与误报剔除：
     * - `VISUAL_ALT`（非显式差分文件名）：用前景加权 8×8 分块实测（拒绝白底不同角色误判）；
     * - 单图 `VERTICAL_MANGA`：用 gutterRatio + 漫画标签 + 文字占比 + 极端长宽比复核（拒绝普通竖屏长图/海报）；
     * - 多图漫画/连续套图：调用安全接缝检测与分镜变化率裁决，无像素支撑的非文件名弱组直接丢弃。
     */
    private suspend fun verifyAndRefineClusters(
        rawCandidates: List<SeriesClusterCandidate>,
        features: Map<Long, MediaAiFeatureEntity>,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): List<SeriesClusterCandidate> {
        if (rawCandidates.isEmpty()) return emptyList()
        val pixelCache = HashMap<Long, Triple<IntArray, Int, Int>>()

        suspend fun loadPixels192(entity: MediaEntity): Triple<IntArray, Int, Int>? {
            pixelCache[entity.id]?.let { return it }
            val bmp = runCatching { loadFullImage(entity, maxSize = 192) }.getOrNull() ?: return null
            // loadFullImage 返回的是 LruCache 共享位图，绝不能 recycle。
            val px = IntArray(bmp.width * bmp.height)
            bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
            return Triple(px, bmp.width, bmp.height).also { pixelCache[entity.id] = it }
        }

        val out = ArrayList<SeriesClusterCandidate>(rawCandidates.size)
        for ((idx, candidate) in rawCandidates.withIndex()) {
            onProgress(idx + 1, rawCandidates.size)
            // WP4 7.2：不再"超过 60 组静默丢弃"。候选全部进入校验，
            // 需要限流时由上层展示"已检查 X/Y"并支持续扫。
            when {
                candidate.kind == SeriesClusterKind.VISUAL_ALT && !candidate.isFilenameMatched -> {
                    if (candidate.items.size < 2) continue
                    val anchor = candidate.items.first()
                    val anchorData = loadPixels192(anchor)
                    if (anchorData == null) {
                        out += candidate
                        continue
                    }
                    val (anchorPx, aw, ah) = anchorData
                    val verifiedPeers = ArrayList<MediaEntity>(candidate.items.size)
                    var decodedCount = 0
                    for (peer in candidate.items.drop(1)) {
                        val peerData = loadPixels192(peer) ?: continue
                        decodedCount++
                        val (peerPx, pw, ph) = peerData
                        val rA = anchor.width.toFloat() / anchor.height.coerceAtLeast(1)
                        val rB = peer.width.toFloat() / peer.height.coerceAtLeast(1)
                        val aspectOk = anchor.width <= 0 || peer.width <= 0 ||
                            abs(rA - rB) / maxOf(rA, rB) <= 0.05f
                        if (!aspectOk) continue
                        val diffCheck = MangaContinuityAnalyzer.fineDiffOf(anchorPx, aw, ah, peerPx, pw, ph)
                        val isRealDiff = diffCheck.isVerifiedFineDiff || (
                            diffCheck.isExactDuplicate &&
                                (anchor.contentHash.isNullOrBlank() || anchor.contentHash != peer.contentHash)
                            )
                        if (isRealDiff) verifiedPeers += peer
                    }
                    if (decodedCount == 0) {
                        out += candidate
                    } else if (verifiedPeers.isNotEmpty()) {
                        val kept = listOf(anchor) + verifiedPeers
                        val sig = "${SeriesClusterKind.VISUAL_ALT.name}:${kept.map { it.id }.sorted().joinToString(",")}"
                        out += candidate.copy(
                            signature = sig,
                            items = kept,
                            reason = "8×8 前景差分实测通过 · 共 ${kept.size} 张",
                        )
                    }
                }

                candidate.kind == SeriesClusterKind.VERTICAL_MANGA && candidate.items.size == 1 -> {
                    val item = candidate.items.first()
                    val data = loadPixels192(item)
                    if (data == null) {
                        out += candidate
                        continue
                    }
                    val (px, w, h) = data
                    val gutter = MangaContinuityAnalyzer.gutterRatio(
                        MangaContinuityAnalyzer.toGrayscale(px),
                        w,
                        h,
                    )
                    val hits = MangaContinuityAnalyzer.mangaTagHits(item.tagList())
                    val textRatio = features[item.id]?.textRatio ?: 0f
                    val aspect = item.height.toFloat() / item.width.coerceAtLeast(1)
                    val scoreParts = MangaContinuityAnalyzer.mangaScore(gutter, hits, textRatio, aspect)
                    val confirmed = scoreParts.score >= MangaContinuityAnalyzer.MANGA_SCORE_THRESHOLD ||
                        (gutter >= 0.03f && aspect >= 2.2f) ||
                        (hits >= 1 && aspect >= 2.2f) ||
                        (textRatio >= 0.04f && aspect >= 2.2f) ||
                        aspect >= 3.2f
                    if (confirmed) {
                        out += candidate.copy(
                            reason = if (gutter >= 0.03f) {
                                "单图长条漫 · 分镜沟槽实测 ${(gutter * 100).toInt()}%"
                            } else {
                                "单图长条漫 · 综合漫画得分 ${(scoreParts.score * 100).toInt()}%"
                            },
                        )
                    }
                }

                else -> {
                    refineMangaContinuity(candidate, features, ::loadPixels192)?.let { out += it }
                }
            }
        }
        return out
    }

    /**
     * 第 5 批 · 漫画四维连贯复核（集成像素接缝、前景 8×8 差分、分镜沟槽与漫画概率）。
     */
    private suspend fun refineMangaContinuity(
        candidate: SeriesClusterCandidate,
        features: Map<Long, MediaAiFeatureEntity> = emptyMap(),
        pixelLoader: (suspend (MediaEntity) -> Triple<IntArray, Int, Int>?)? = null,
    ): SeriesClusterCandidate? {
        val items = candidate.items
        if (items.size < 2) return candidate
        val pairCount = kotlin.math.min(items.size - 1, 8)
        var seamHits = 0
        var fineDiffs = 0
        var bigChanges = 0
        var sampled = 0
        var mangaScoreSum = 0f
        var gutterSum = 0f
        var anyMangaTags = items.any { MangaContinuityAnalyzer.mangaTagHits(it.tagList()) >= 1 }
        val seamPairs = ArrayList<String>(pairCount)

        for (i in 0 until pairCount) {
            val a = items[i]
            val b = items[i + 1]
            if (a.mediaType != "image" || b.mediaType != "image") continue
            if (!MangaContinuityAnalyzer.sameWidth(a.width, b.width)) continue
            val dataA = pixelLoader?.invoke(a) ?: runCatching {
                val bmp = loadFullImage(a, maxSize = 192) ?: return@runCatching null
                val px = IntArray(bmp.width * bmp.height)
                bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
                Triple(px, bmp.width, bmp.height)
            }.getOrNull() ?: continue
            val dataB = pixelLoader?.invoke(b) ?: runCatching {
                val bmp = loadFullImage(b, maxSize = 192) ?: return@runCatching null
                val px = IntArray(bmp.width * bmp.height)
                bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
                Triple(px, bmp.width, bmp.height)
            }.getOrNull() ?: continue

            val (pxA, wA, hA) = dataA
            val (pxB, wB, hB) = dataB
            val bottom = MangaContinuityAnalyzer.edgeProfile(pxA, wA, hA, fromTop = false)
            val top = MangaContinuityAnalyzer.edgeProfile(pxB, wB, hB, fromTop = true)
            val fineCheck = MangaContinuityAnalyzer.fineDiffOf(pxA, wA, hA, pxB, wB, hB)
            val diff = fineCheck.blockDiff
            val seam = MangaContinuityAnalyzer.isVerifiedWebtoonSeam(bottom, top, diff)

            val gutterA = MangaContinuityAnalyzer.gutterRatio(MangaContinuityAnalyzer.toGrayscale(pxA), wA, hA)
            val aspectA = a.height.toFloat() / a.width.coerceAtLeast(1)
            val hitsA = MangaContinuityAnalyzer.mangaTagHits(a.tagList())
            val scoreA = MangaContinuityAnalyzer.mangaScore(
                gutterRatio = gutterA,
                tagHits = hitsA,
                textRatio = features[a.id]?.textRatio ?: 0f,
                aspectRatio = aspectA,
            ).score
            gutterSum += gutterA
            mangaScoreSum += scoreA

            sampled++
            if (seam) {
                seamHits++
                if (seamPairs.size < 3) {
                    seamPairs += "${a.displayName.take(18)} ↕ ${b.displayName.take(18)}"
                }
            }
            if (fineCheck.isVerifiedFineDiff && !seam) {
                fineDiffs++
            } else if (diff.unchangedRatio < MangaContinuityAnalyzer.MANGA_LOCKED_MAX && !seam) {
                bigChanges++
            }
        }

        if (sampled == 0) {
            return if (candidate.isFilenameMatched || candidate.kind == SeriesClusterKind.VERTICAL_MANGA) {
                candidate
            } else {
                null
            }
        }
        val avgMangaScore = mangaScoreSum / sampled
        val avgGutter = gutterSum / sampled
        AppLogger.i(
            "MangaContinuity",
            "cluster=${candidate.signature} sampled=$sampled seam=$seamHits fineDiff=$fineDiffs bigChange=$bigChanges manga=${"%.2f".format(avgMangaScore)}",
        )

        // 铁律 1：多数相邻页实测上下边缘连续（排除纯白/纯黑留白误劫持）→ 连贯条漫/漫画
        if (seamHits * 2 >= sampled) {
            val tallStrip = items.all { it.width > 0 && it.height >= it.width * 1.35f }
            val kind = if (tallStrip) SeriesClusterKind.VERTICAL_MANGA else SeriesClusterKind.FILENAME_SERIES
            return candidate.copy(
                kind = kind,
                reason = "上下边缘实测连续衔接 ${seamHits}/${sampled} 处 · 判定为连贯条漫" +
                    if (seamPairs.isNotEmpty()) "（${seamPairs.first()}）" else "",
            )
        }

        // 铁律 2：前景加权 8×8 判定为局部差分且无大面积构图跳变 → 精细差分
        if (fineDiffs * 2 > sampled && bigChanges == 0) {
            return candidate.copy(
                kind = SeriesClusterKind.VISUAL_ALT,
                reason = "8×8 前景差分实测 ${fineDiffs}/${sampled} 处 · 判定为精细差分",
            )
        }

        // 铁律 3：非文件名强匹配组，必须具备真实分镜沟槽、漫画特征分或显著分镜跳变，否则淘汰
        if (!candidate.isFilenameMatched) {
            val passed = when (candidate.kind) {
                SeriesClusterKind.VERTICAL_MANGA ->
                    avgMangaScore >= 0.45f || avgGutter >= 0.03f || anyMangaTags
                SeriesClusterKind.SEQUENTIAL_SET ->
                    avgMangaScore >= 0.42f || (bigChanges >= 1 && anyMangaTags)
                else -> true
            }
            if (!passed) return null
        }

        return candidate
    }

    suspend fun refineAlbumClusterTags(albumId: Long): TagRefinementSummary = withContext(Dispatchers.IO) {
        val row = albumDao.allAlbumsWithItemsOnce().firstOrNull { it.album.id == albumId }
            ?: return@withContext TagRefinementSummary(0, 0, 0)
        val activeItems = row.items.filter { it.trashedAt == 0L }
        if (activeItems.size < 2) return@withContext TagRefinementSummary(0, 0, 0)

        val existingRefsByMedia = HashMap<Long, List<MediaTagEntity>>(activeItems.size)
        val inputs = activeItems.map { entity ->
            val refs = mediaDao.getMediaTags(entity.id)
            existingRefsByMedia[entity.id] = refs
            val manual = refs.filter { it.source == "manual" }.mapTo(HashSet()) { it.tag }
            val auto = entity.tagList().filterNot { it in manual }
            ClusterTagInput(
                mediaId = entity.id,
                autoTags = auto,
                manualTags = manual,
                suppressedTags = entity.suppressedTagList().toSet(),
            )
        }
        val clusterKind = row.album.clusterKind ?: "comic"
        val updates = SeriesTagConsensusRefiner.refine(inputs, clusterKind)
        if (updates.isEmpty()) return@withContext TagRefinementSummary(0, 0, 0)

        val byId = activeItems.associateBy { it.id }
        val now = System.currentTimeMillis()
        var addedTotal = 0
        var removedTotal = 0
        var updatedCount = 0
        for (u in updates) {
            val latest = byId[u.mediaId] ?: continue
            val refs = existingRefsByMedia[u.mediaId].orEmpty()
            val manualTags = refs.filter { it.source == "manual" }.map { it.tag }
            val confMap = refs.associate { it.tag to it.confidence }
            val merged = (manualTags + u.finalAutoTags).distinct()
            val newRefs = merged.map { t ->
                val isManual = t in manualTags
                MediaTagEntity(
                    mediaId = u.mediaId,
                    tag = t,
                    confidence = confMap[t] ?: if (isManual) 1.0f else 0.78f,
                    source = if (isManual) "manual" else "auto",
                )
            }
            mediaDao.applyTagResult(
                id = u.mediaId,
                isR18 = latest.isR18,
                tagsJson = tagsToJson(merged),
                updatedAt = now,
                taggedAt = latest.taggedAt.takeIf { it > 0L } ?: now,
                status = latest.tagStatus,
                needsReview = latest.needsReview,
                lowConfidenceTagsJson = latest.lowConfidenceTagsJson,
                tagEntities = newRefs,
            )
            addedTotal += u.addedTags.size
            removedTotal += u.removedTags.size
            updatedCount++
        }
        if (updatedCount > 0) invalidateSeriesCache()
        TagRefinementSummary(updatedCount, addedTotal, removedTotal)
    }

    suspend fun findSimilarByStyleOrCharacter(
        mediaId: Long,
        limit: Int = 24,
    ): List<SimilarRecommendation> = withContext(Dispatchers.IO) {
        val features = mediaDao.allActiveAiFeatures().associateBy { it.mediaId }
        SeriesClusterDetector.findSimilarByStyleOrCharacter(
            targetId = mediaId,
            allMedia = mediaDao.allOnce(),
            aiFeatures = features,
            limit = limit,
        )
    }

    suspend fun findSimilarByComposition(
        mediaId: Long,
        limit: Int = 24,
    ): List<SimilarRecommendation> = withContext(Dispatchers.IO) {
        val features = mediaDao.allActiveAiFeatures().associateBy { it.mediaId }
        SeriesClusterDetector.findSimilarByComposition(
            targetId = mediaId,
            allMedia = mediaDao.allOnce(),
            aiFeatures = features,
            limit = limit,
        )
    }

    private fun isBackingReadable(entity: MediaEntity): Boolean {
        if (entity.isExternalLink) {
            val uri = runCatching { Uri.parse(entity.sourceUri) }.getOrNull() ?: return false
            return runCatching {
                resolver.openAssetFileDescriptor(uri, "r")?.use { true } ?: false
            }.getOrDefault(false)
        }
        return entity.encryptedName.isNotBlank() && File(mediaDir, entity.encryptedName).exists()
    }

    private fun sanitizeFileName(raw: String): String =
        raw.replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001F]"), "_").trim()

    private fun splitNameAndExt(name: String): Pair<String, String> {
        val dot = name.lastIndexOf('.')
        return if (dot > 0 && dot < name.length - 1) {
            val ext = name.substring(dot)
            if (ext.length <= 8 && ext.drop(1).all { it.isLetterOrDigit() }) {
                name.substring(0, dot) to ext
            } else {
                name to ""
            }
        } else {
            name to ""
        }
    }

    suspend fun resetTagging(ids: List<Long>) = withContext(Dispatchers.IO) {
        if (ids.isNotEmpty()) {
            mediaDao.resetSelectedTaggingAndRefs(ids)
            invalidateAiCaches()
        }
    }

    suspend fun exportToTree(
        ids: List<Long>,
        treeUri: Uri,
        onProgress: (index: Int, total: Int, name: String, fraction: Float) -> Unit = { _, _, _, _ -> },
    ): ExportBatchResult = withContext(Dispatchers.IO) {
        val directory = DocumentFile.fromTreeUri(appContext, treeUri)
            ?: return@withContext ExportBatchResult(0, ids.size, listOf("无法打开选择的文件夹"))
        var exported = 0
        var failed = 0
        val errors = mutableListOf<String>()
        ids.forEachIndexed { index, id ->
            val entity = mediaDao.get(id)
            if (entity == null) {
                failed++
                errors += "找不到媒体 $id"
                return@forEachIndexed
            }
            val mime = exportMime(entity)
            val name = uniqueDocumentName(directory, entity.displayName)
            val document = try {
                directory.createFile(mime, name)
            } catch (_: Exception) {
                null
            }
            if (document == null) {
                failed++
                errors += "无法创建 ${entity.displayName}"
                return@forEachIndexed
            }
            val ok = try {
                export(entity.id, document.uri) { fraction ->
                    onProgress(index, ids.size, entity.displayName, fraction)
                }
            } catch (_: Exception) {
                false
            }
            if (ok) {
                exported++
            } else {
                failed++
                errors += entity.displayName
                document.delete()
            }
        }
        ExportBatchResult(exported, failed, errors)
    }

    private fun exportMime(entity: MediaEntity): String {
        val mime = entity.mimeType
        if (mime.contains("/") && !mime.endsWith("/*")) return mime
        return if (entity.mediaType == "video") "video/mp4" else "image/jpeg"
    }

    private fun uniqueDocumentName(directory: DocumentFile, rawName: String): String {
        val name = rawName.ifBlank { "media_${System.currentTimeMillis()}" }
        if (directory.findFile(name) == null) return name
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val extension = if (dot > 0) name.substring(dot) else ""
        for (index in 1..999) {
            val candidate = "$base ($index)$extension"
            if (directory.findFile(candidate) == null) return candidate
        }
        return "$base ${System.currentTimeMillis()}$extension"
    }

    suspend fun resetTagging() = withContext(Dispatchers.IO) {
        mediaDao.resetAllTaggingAndRefs()
    }

    /**
     * Re-encrypts files written with the old whole-file Keystore format into the
     * chunked media-key format. The old format can take minutes for a 30 MB video
     * because every block goes through Android Keystore; after this pass, opening
     * and tagging are fast. Safe to call repeatedly: current files are skipped.
     */
    suspend fun optimizeEncryptionIfNeeded(
        onProgress: (done: Int, total: Int, itemFraction: Float) -> Unit = { _, _, _ -> },
    ): EncryptionOptimizationResult = migrationMutex.withLock {
        withContext(Dispatchers.IO) {
            cleanMigrationTemps()
            val files = (mediaDir.listFiles()?.toList().orEmpty() +
                thumbDir.listFiles()?.toList().orEmpty())
                .filter { it.isFile && it.length() > 8 && crypto.isLegacy(it) }
                .sortedBy { it.length() }
            var migrated = 0
            var failed = 0
            files.forEachIndexed { index, file ->
                onProgress(index, files.size, 0f)
                val ok = runCatching {
                    migrateLegacyFile(file) { fraction ->
                        onProgress(index, files.size, fraction)
                    }
                }.getOrDefault(false)
                if (ok) migrated++ else failed++
                onProgress(index + 1, files.size, 0f)
            }
            EncryptionOptimizationResult(migrated, failed)
        }
    }

    private fun cleanMigrationTemps() {
        (mediaDir.listFiles()?.toList().orEmpty() + thumbDir.listFiles()?.toList().orEmpty())
            .filter { it.name.endsWith(MIGRATION_SUFFIX) }
            .forEach { runCatching { it.delete() } }
    }

    private fun migrateLegacyFile(file: File, onFraction: (Float) -> Unit): Boolean {
        val total = file.length().coerceAtLeast(1L)
        val temp = File(file.parentFile, file.name + MIGRATION_SUFFIX)
        var lastFraction = -1f
        return try {
            crypto.decryptingInputStream(file) { read ->
                val fraction = (read.toFloat() / total).coerceIn(0f, 0.99f)
                if (fraction - lastFraction >= 0.01f) {
                    lastFraction = fraction
                    onFraction(fraction)
                }
            }.use { plain ->
                temp.outputStream().use { out -> crypto.encrypt(plain, out) }
            }
            if (temp.length() <= 8) return false
            val magic = ByteArray(4)
            var magicRead = 0
            temp.inputStream().use { stream ->
                while (magicRead < magic.size) {
                    val read = stream.read(magic, magicRead, magic.size - magicRead)
                    if (read < 0) break
                    magicRead += read
                }
            }
            if (magicRead != magic.size || !magic.contentEquals(MAGIC_V3)) return false
            try {
                Files.move(
                    temp.toPath(),
                    file.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (_: Exception) {
                Files.move(
                    temp.toPath(),
                    file.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
            }
            onFraction(1f)
            true
        } catch (_: Exception) {
            false
        } finally {
            temp.delete()
        }
    }

    suspend fun diagnose(mediaId: Long): TagDiagnostics? = withContext(Dispatchers.IO) {
        val entity = mediaDao.get(mediaId) ?: return@withContext null
        if (entity.mediaType == "video") {
            if (entity.isExternalLink) {
                val uri = Uri.parse(entity.sourceUri)
                autoTagger.diagnoseVideoUri(uri, entity.displayName, entity.durationMs)
            } else {
                val source = File(mediaDir, entity.encryptedName)
                if (source.exists() && !crypto.isLegacy(source)) {
                    crypto.openMediaDataSource(source).use { ds ->
                        autoTagger.diagnoseVideoDataSource(ds, entity.displayName, entity.durationMs)
                    }
                } else {
                    val temp = decryptToTemp(entity)
                    try {
                        autoTagger.diagnoseVideo(temp, entity.displayName, entity.durationMs)
                    } finally {
                        temp.delete()
                    }
                }
            }
        } else {
            val temp = copyOrDecryptToTemp(entity)
            try {
                autoTagger.diagnoseImage(temp, entity.displayName)
            } finally {
                temp.delete()
            }
        }
    }

    /**
     * 用户显式触发的打标（设置页“全库重打 / 补标”、勾选重打）。
     * [targetIds] 为 null 才表示全库；导入链路请走 [tagImported]。
     */
    suspend fun tagPending(
        options: TaggingOptions = TaggingOptions(),
        targetIds: Set<Long>? = null,
        includeBackfill: Boolean = false,
        retryFailed: Boolean = false,
        session: TaggingSession? = null,
        onProgress: (TaggingProgress) -> Unit,
    ): TaggingSummary = tagPendingInternal(
        options = options,
        targetIds = targetIds,
        includeBackfill = includeBackfill,
        retryFailed = retryFailed,
        onProgress = onProgress,
        session = session,
    )

    /**
     * #21 导入触发的自动打标：队列 = 本次新导入的 mediaId ∩ 未打标。
     *
     * 这个入口不接受“全库”语义，也永远不做特征回填：即使库里躺着几千张旧版本号、
     * 甚至仍处于 pending 的老图，它们也不会被这次导入顺带打标。全库回填只能走
     * [backfillAiFeaturesIfNeeded]（设置页显式按钮）。
     */
    suspend fun tagImported(
        mediaIds: Collection<Long>,
        options: TaggingOptions = TaggingOptions(),
        session: TaggingSession? = null,
        onProgress: (TaggingProgress) -> Unit = {},
    ): TaggingSummary {
        val ids = mediaIds.toHashSet()
        if (ids.isEmpty()) return TaggingSummary(0, 0, emptyList())
        return tagPendingInternal(
            options = options,
            targetIds = ids,
            includeBackfill = false,
            retryFailed = false,
            onProgress = onProgress,
            session = session,
        )
    }

    private suspend fun tagPendingInternal(
        options: TaggingOptions,
        targetIds: Set<Long>?,
        includeBackfill: Boolean,
        retryFailed: Boolean,
        onProgress: (TaggingProgress) -> Unit,
        session: TaggingSession? = null,
    ): TaggingSummary = withContext(Dispatchers.IO) {
        // 取消语义只认"当前会话"：别的会话（或上一次）的取消标志不得影响本次。
        fun cancelled(): Boolean = session?.isCancelRequested ?: taggingCancelled
        val pending = if (targetIds == null) {
            mediaDao.pendingTagging(retryFailed)
        } else {
            // 只在目标 id 里取未打标项，绝不退化成全库扫描。
            targetIds.chunked(SQL_ID_CHUNK)
                .flatMap { chunk -> mediaDao.pendingTaggingByIds(chunk, retryFailed) }
                .distinctBy { it.id }
                .sortedWith(compareBy({ it.importedAt }, { it.id }))
        }
        if (pending.isEmpty()) {
            return@withContext TaggingSummary(0, 0, emptyList())
        }
        onProgress(
            TaggingProgress(
                processed = 0,
                total = pending.size,
                fileName = "正在准备本地模型…",
                fraction = 0f,
                phase = "prepare",
            ),
        )
        autoTagger.configure(options)
        autoTagger.ensureLoaded { status ->
            onProgress(
                TaggingProgress(
                    processed = 0,
                    total = pending.size,
                    fileName = status,
                    fraction = 0f,
                    phase = "prepare",
                ),
            )
        }
        var memoryDowngraded = false
        if (options.mode == TaggingMode.HIGH) {
            runCatching {
                autoTagger.ensureHighLoaded { status ->
                    onProgress(
                        TaggingProgress(
                            processed = 0,
                            total = pending.size,
                            fileName = status,
                            fraction = 0f,
                            phase = "prepare",
                        ),
                    )
                }
            }.onFailure { e ->
                if (!TaggingGates.shouldIsolateFailure(e)) throw e
                memoryDowngraded = true
                AppLogger.w("Tagging", "精细模型加载异常，降级继续执行: ${e.message ?: e.javaClass.simpleName}", e)
            }
        }

        val hasBackfill = autoTagger.supportsAiBackfill()
        val extraSiglipBackfill = if (hasBackfill && targetIds == null && includeBackfill) {
            (mediaDao.mediaMissingFeatureStage(STAGE_SIGLIP, STAGE_SIGLIP_ATTEMPTED) +
                mediaDao.mediaMissingFeatureStage(STAGE_DINO, STAGE_DINO_ATTEMPTED)
                    .filter { it.mediaType == "image" })
                .distinctBy { it.id }
        } else {
            emptyList()
        }
        val extraJtpBackfill = if (hasBackfill && options.enableFurryJtp && targetIds == null && includeBackfill) {
            mediaDao.mediaMissingFeatureStage(STAGE_JTP, STAGE_JTP_ATTEMPTED)
                .filter { it.mediaType == "image" }
        } else {
            emptyList()
        }

        val totalItems = pending.size
        // #27 唯一进度口径：(已完成张数 + 当前张内阶段权重) / 总张数。
        // 会话存在时进度归会话所有（跨小批不重置）；否则退化为单次任务本地进度。
        val tracker = TaggingProgressTracker(if (session == null) totalItems else 0)
        if (session != null) {
            session.discover(totalItems)
            if (!session.dynamicTotal) session.freezeTotal(totalItems)
        }
        fun progressFraction(itemFraction: Float): Float =
            session?.onItemProgress(itemFraction) ?: tracker.onItemProgress(itemFraction)
        fun progressCompleted(): Int = session?.completedCount ?: tracker.completed
        fun progressTotal(): Int = session?.totalCount ?: totalItems
        fun finishItem(outcome: TaggingItemOutcome): Float =
            session?.onItemFinished(outcome) ?: tracker.onItemFinished(outcome)

        var tagged = 0
        var failed = 0
        var timedOut = 0
        var consecutiveFailures = 0
        var abortedByConsecutiveFailures = false
        var abortedConsecutiveCount = 0
        var abortSuspectFreeze = false
        var abortTotalFrozenGapMs = 0L
        var stoppedByUser = false
        val errors = mutableListOf<String>()
        val failureItems = mutableListOf<TaggingFailureItem>()
        val recentConsecutiveDetails = ArrayDeque<String>()
        var lastConsecutiveError: Throwable? = null
        val lightProcessedEntities = mutableListOf<MediaEntity>()
        val preserveRatingIds = mutableSetOf<Long>()
        val pendingVideoReps = HashMap<Long, ByteArray>()
        var processedCount = 0
        var lastEtaMs: Long? = null
        // 图片与视频耗时差一整档，混在一起取平均会让 ETA 严重偏差。
        var imageCostMs = 0L
        var videoDurationSum = 0L
        var imageDone = 0
        var videoCostMs = 0L
        var videoDone = 0
        var skippedCount = 0
        var workerTerminated = true
        var resourceStuck = false
        try {
            for ((index, entity) in pending.withIndex()) {
                if (!awaitTaggingUnpaused(session)) {
                    stoppedByUser = true
                    break
                }
                if (cancelled()) {
                    stoppedByUser = true
                    break
                }
                val itemStartedAt = SystemClock.elapsedRealtime()
                fun report(stage: String, itemFraction: Float) {
                    onProgress(
                        TaggingProgress(
                            processed = progressCompleted(),
                            total = progressTotal(),
                            fileName = entity.displayName,
                            fraction = progressFraction(itemFraction),
                            etaMs = lastEtaMs,
                            stage = stage,
                            failedCount = failed,
                        ),
                    )
                }
                report("正在解密…", 0f)
                var itemOutcome = TaggingItemOutcome.TAGGED
                try {
                    if (!autoTagger.supportsAiBackfill()) {
                        autoTagger.ensureLoaded {}
                    }
                    val result = tagEntityWithWatchdog(entity, session) { stage, itemFraction ->
                        report(stage, itemFraction)
                    }
                    if (!awaitTaggingUnpaused(session)) {
                        stoppedByUser = true
                        break
                    }
                    if (result.memoryDowngraded) memoryDowngraded = true
                    val hasFeatures = result.wdRawProbs != null ||
                        result.blockHash != null ||
                        result.faceCount > 0 ||
                        result.aestheticScore > 0f
                    val committed = database.withTransaction {
                        val latest = mediaDao.get(entity.id)?.takeIf { it.trashedAt == 0L }
                            ?: return@withTransaction false
                        val now = System.currentTimeMillis()
                        val preserveRating = latest.tagStatus.startsWith("retag_") ||
                            latest.tagsUpdatedAt != entity.tagsUpdatedAt
                        applyAutomaticTags(
                            latest = latest,
                            tags = result.tags,
                            confidences = result.tagConfidences,
                            rating = if (preserveRating) latest.isR18 else result.isR18,
                            now = now,
                        )
                        if (hasFeatures) {
                            val sparse = result.wdRawProbs?.let { probs ->
                                AiFeatureCodec.encodeSparseTags(
                                    wdProbs = probs,
                                    jtpProbs = null,
                                    wdCategories = result.wdCategories,
                                )
                            }
                            val prevFeature = mediaDao.getAiFeature(entity.id)
                            var stageMask = (prevFeature?.stageMask ?: 0) or STAGE_LIGHT
                            if (preserveRating) {
                                stageMask = stageMask and (STAGE_JTP or STAGE_JTP_ATTEMPTED).inv()
                            }
                            mediaDao.upsertAiFeature(
                                MediaAiFeatureEntity(
                                    mediaId = entity.id,
                                    siglipVec = prevFeature?.siglipVec,
                                    wdJtpSparse = sparse ?: prevFeature?.wdJtpSparse,
                                    blockHash = result.blockHash ?: prevFeature?.blockHash,
                                    faceCenterX = result.faceCenterX,
                                    faceCenterY = result.faceCenterY,
                                    faceBoxNorm = result.faceBoxNorm,
                                    faceCount = result.faceCount,
                                    aestheticScore = result.aestheticScore,
                                    textRatio = result.textRatio,
                                    stageMask = stageMask,
                                    updatedAt = now,
                                ),
                            )
                        }
                        if (preserveRating) preserveRatingIds += entity.id
                        true
                    }
                    if (!committed) {
                        // 打标期间被删除 / 移入回收站：也要计入“已完成”，否则进度条会停在原地；不增加失败计数。
                        itemOutcome = TaggingItemOutcome.SKIPPED
                        skippedCount++
                    } else {
                        if (hasFeatures) {
                            lightProcessedEntities += entity
                            result.videoRepJpeg?.let { bytes ->
                                if (pendingVideoReps.size < 80) pendingVideoReps[entity.id] = bytes
                            }
                        }
                        tagged++
                        consecutiveFailures = 0
                        recentConsecutiveDetails.clear()
                        lastConsecutiveError = null
                        abortSuspectFreeze = false
                        abortTotalFrozenGapMs = 0L
                    }
                } catch (e: TaggingTimeoutException) {
                    if (cancelled()) {
                        // 取消瞬间被 watchdog 打断：保持待处理/可重试，不记失败（WP1 4.4.6）。
                        stoppedByUser = true
                        break
                    }
                    runCatching { mediaDao.markTaggingFailed(entity.id) }
                    timedOut++
                    failed++
                    consecutiveFailures++
                    itemOutcome = TaggingItemOutcome.FAILED
                    val cleanReason = humanizeTaggingError(e)
                    errors += "${entity.displayName}: $cleanReason"
                    failureItems += TaggingFailureItem(entity.displayName, cleanReason)
                    if (e.suspectFreeze || e.frozenGapMs > 0L) {
                        abortSuspectFreeze = true
                        abortTotalFrozenGapMs += e.frozenGapMs.coerceAtLeast(0L)
                    }
                    if (recentConsecutiveDetails.size >= MAX_CONSECUTIVE_FAILURES) {
                        recentConsecutiveDetails.removeFirst()
                    }
                    recentConsecutiveDetails.addLast(
                        "#${consecutiveFailures} [TIMEOUT] mediaId=${entity.id} type=${entity.mediaType} " +
                            "mime=${entity.mimeType} activeMs=${e.activeElapsedMs} wallMs=${e.wallElapsedMs} " +
                            "frozenMs=${e.frozenGapMs} freezeCount=${e.freezeCount} cpuMs=${e.cpuElapsedMs} reason=$cleanReason",
                    )
                    lastConsecutiveError = e
                    AppLogger.e(
                        "Tagging",
                        "phase=tag_timeout mediaId=${entity.id} type=${entity.mediaType} " +
                            "activeMs=${e.activeElapsedMs} idleMs=${e.idleMs} wallMs=${e.wallElapsedMs} " +
                            "frozenMs=${e.frozenGapMs} freezeCount=${e.freezeCount} " +
                            "suspectFreeze=${e.suspectFreeze} cpuMs=${e.cpuElapsedMs} " +
                            "consecutiveFailures=$consecutiveFailures/$MAX_CONSECUTIVE_FAILURES",
                        e,
                    )
                } catch (e: Throwable) {
                    // 单张失败必须彻底隔离。这里刻意用 Throwable：
                    //  · 损坏 .webp / 超大图解码会抛 OutOfMemoryError（Error，不是 Exception）
                    //  · ONNX 原生层异常偶尔以 Error 形式冒出来
                    // 只有"取消"才向上传播，其余一律就地记录并继续下一张；连续达到上限才整批熔断。
                    if (!TaggingGates.shouldIsolateFailure(e)) throw e
                    if (cancelled()) {
                        // 只有当前会话已请求取消时才映射为用户取消。
                        stoppedByUser = true
                        break
                    }
                    if (e is InterruptedException) {
                        // 非取消的中断（超时/worker 异常）：记录为失败，不伪装成用户取消。
                        AppLogger.w(
                            "Tagging",
                            "mediaId=${entity.id} 推理线程被中断但会话未请求取消，按失败处理",
                        )
                    }
                    val cleanReason = humanizeTaggingError(e)
                    failed++
                    consecutiveFailures++
                    itemOutcome = TaggingItemOutcome.FAILED
                    errors += "${entity.displayName}: $cleanReason"
                    failureItems += TaggingFailureItem(entity.displayName, cleanReason)
                    if (recentConsecutiveDetails.size >= MAX_CONSECUTIVE_FAILURES) {
                        recentConsecutiveDetails.removeFirst()
                    }
                    recentConsecutiveDetails.addLast(
                        "#${consecutiveFailures} [${e.javaClass.simpleName}] mediaId=${entity.id} " +
                            "type=${entity.mediaType} mime=${entity.mimeType} reason=$cleanReason",
                    )
                    lastConsecutiveError = e
                    AppLogger.import(
                        "tag_failed",
                        "mediaId=${entity.id} name=${entity.displayName} mime=${entity.mimeType} " +
                            "video=${entity.mediaType == "video"} " +
                            "consecutiveFailures=$consecutiveFailures/$MAX_CONSECUTIVE_FAILURES reason=$cleanReason",
                        e,
                    )
                    runCatching { mediaDao.markTaggingFailed(entity.id) }
                    if (e is OutOfMemoryError || e.cause is OutOfMemoryError) {
                        runCatching { retireTaggingWorkerExecutor(awaitMs = 200L) }
                        runCatching { autoTagger.releaseHighSession() }
                        runCatching { trimImageCaches(evictAll = false) }
                    }
                }
                processedCount = index + 1
                val itemFractionAfter = finishItem(itemOutcome)
                val itemCostMs = (SystemClock.elapsedRealtime() - itemStartedAt).coerceAtLeast(1L)
                if (entity.mediaType == "video") {
                    videoCostMs += itemCostMs
                    videoDurationSum += (entity.durationMs ?: 0L).coerceAtLeast(1L)
                    videoDone++
                } else {
                    imageCostMs += itemCostMs
                    imageDone++
                }
                val rest = pending.subList(processedCount, pending.size)
                // ETA 只用本会话真实耗时；样本不足时返回 null，界面显示"正在估算"，
                // 不再用 900ms 之类的硬编码初值伪造剩余时间（WP1 4.7）。
                val hasSample = imageDone > 0 || videoDone > 0
                if (!hasSample || rest.isEmpty()) {
                    lastEtaMs = if (rest.isEmpty()) 0L else null
                } else {
                    val perImage = if (imageDone > 0) imageCostMs.toDouble() / imageDone else null
                    val perVideo = if (videoDone > 0) videoCostMs.toDouble() / videoDone else null
                    val avgVideoDuration = if (videoDone > 0) videoDurationSum.toDouble() / videoDone else 0.0
                    var estimated = 0.0
                    var estimable = true
                    for (item in rest) {
                        if (item.mediaType == "video") {
                            val unit = perVideo ?: perImage?.times(10.0)
                            if (unit == null) {
                                estimable = false
                                break
                            }
                            estimated += if (avgVideoDuration > 0.0) {
                                unit * ((item.durationMs ?: 0L).coerceAtLeast(1L) / avgVideoDuration)
                                    .coerceIn(0.3, 4.0)
                            } else {
                                unit
                            }
                        } else {
                            val unit = perImage ?: perVideo?.div(10.0)
                            if (unit == null) {
                                estimable = false
                                break
                            }
                            estimated += unit
                        }
                    }
                    lastEtaMs = if (estimable) (estimated * 1.08).toLong() + 2_000L else null
                }
                val progressStage = if (itemOutcome == TaggingItemOutcome.FAILED) {
                    "已跳过失败项（累计失败 $failed 项），继续下一项…"
                } else {
                    "已完成第一阶段识别"
                }
                onProgress(
                    TaggingProgress(
                        processed = progressCompleted(),
                        total = progressTotal(),
                        fileName = entity.displayName,
                        fraction = itemFractionAfter,
                        etaMs = lastEtaMs,
                        stage = progressStage,
                        failedCount = failed,
                    ),
                )
                if (consecutiveFailures >= MAX_CONSECUTIVE_FAILURES) {
                    abortedByConsecutiveFailures = true
                    abortedConsecutiveCount = consecutiveFailures
                    writeTaggingErrorReport(
                        consecutiveFailures = consecutiveFailures,
                        limit = MAX_CONSECUTIVE_FAILURES,
                        processed = processedCount,
                        total = totalItems,
                        tagged = tagged,
                        failed = failed,
                        timedOut = timedOut,
                        memoryDowngraded = memoryDowngraded,
                        options = options,
                        recentDetails = recentConsecutiveDetails.toList(),
                        lastError = lastConsecutiveError,
                    )
                    break
                }
                // 温控自适应节流：机身过热时在图间插入 80~250ms 喘息，
                // 避免持续满载撞温控墙被系统降频甚至杀后台。
                thermalGapMs()?.let { gap -> delay(gap) }
            }

            // 第一阶段全部收尾后，进度精确落在 1.0；阶段二/三只是特征补全，不再推动主进度条。
            if (!stoppedByUser && !cancelled() && !abortedByConsecutiveFailures) {
                val finishedFraction = session?.finishAll() ?: tracker.finish()
                onProgress(
                    TaggingProgress(
                        processed = progressCompleted(),
                        total = progressTotal(),
                        fileName = "",
                        fraction = finishedFraction,
                        etaMs = 0L,
                        stage = "识别完成",
                        failedCount = failed,
                    ),
                )
            }

            // Stage 2 & Stage 3 execute strictly serially after Stage 1 sessions unload so RAM stays bounded.
            if (!stoppedByUser && !cancelled() && !abortedByConsecutiveFailures && autoTagger.supportsAiBackfill()) {
                // 特征补全沿用主进度条的 100%，但把子批次计数放进阶段文案，
                // 避免“x/y 从 N/N 跳回 0/M”这种看起来像重置的假进度。
                val enrichProgress: (TaggingProgress) -> Unit = { p ->
                    onProgress(
                        p.copy(
                            processed = totalItems,
                            total = totalItems,
                            fraction = 1f,
                            etaMs = null,
                            stage = if (p.total > 0 && p.processed > 0) {
                                "${p.stage}（${p.processed}/${p.total}）"
                            } else {
                                p.stage
                            },
                            failedCount = failed,
                        ),
                    )
                }
                val needSiglip = (lightProcessedEntities + extraSiglipBackfill)
                    .distinctBy { it.id }
                if (needSiglip.isNotEmpty()) {
                    autoTagger.ensureDinoVisionOnly { msg ->
                        onProgress(
                            TaggingProgress(
                                processed = totalItems,
                                total = totalItems,
                                fileName = msg,
                                fraction = 1f,
                                phase = "stage2",
                                stage = msg.ifBlank { "正在加载视觉/差分特征模型…" },
                                failedCount = failed,
                            ),
                        )
                    }
                }
                if (needSiglip.isNotEmpty() && autoTagger.ensureSiglipVisionOnly { msg ->
                        onProgress(
                            TaggingProgress(
                                processed = totalItems,
                                total = totalItems,
                                fileName = msg,
                                fraction = 1f,
                                phase = "stage2",
                                stage = msg.ifBlank { "正在加载语义搜图模型…" },
                                failedCount = failed,
                            ),
                        )
                    }
                ) {
                    runCatching {
                        runStage2SiglipBatch(
                            items = needSiglip,
                            onProgress = enrichProgress,
                            cachedVideoReps = pendingVideoReps,
                            fractionStart = 1f,
                            fractionEnd = 1f,
                        )
                    }
                }
                autoTagger.releaseSiglipVisionSession()
                autoTagger.releaseDinoSession()

                if (!cancelled() && options.enableFurryJtp) {
                    val needJtp = (lightProcessedEntities + extraJtpBackfill)
                        .filter { it.mediaType == "image" }
                        .distinctBy { it.id }
                    if (needJtp.isNotEmpty() && autoTagger.ensureJtp3Only { msg ->
                            onProgress(
                                TaggingProgress(
                                    processed = totalItems,
                                    total = totalItems,
                                    fileName = msg,
                                    fraction = 1f,
                                    phase = "stage3",
                                    stage = msg.ifBlank { "正在加载兽人增强模型…" },
                                    failedCount = failed,
                                ),
                            )
                        }
                    ) {
                        runCatching {
                            runStage3JtpBatch(
                                items = needJtp,
                                onProgress = enrichProgress,
                                fractionStart = 1f,
                                fractionEnd = 1f,
                                maxTags = options.clampedMaxTags,
                                preserveRatingIds = preserveRatingIds,
                            )
                        }
                    }
                    autoTagger.releaseJtp3Session()
                }
            }
        } finally {
            runCatching { pendingVideoReps.clear() }
            // 资源终态必须来自真实终止结果，不能用"等了 500ms"冒充已释放（WP1 4.5）。
            workerTerminated = runCatching { retireTaggingWorkerExecutor(awaitMs = 2_000L) }
                .onFailure { AppLogger.w("Tagging", "retireTaggingWorkerExecutor failed: ${it.message}") }
                .getOrDefault(false)
            runCatching { autoTagger.releaseHighSession() }
                .onFailure { AppLogger.w("Tagging", "releaseHighSession failed: ${it.message}") }
            runCatching { autoTagger.releaseAllSessions() }
                .onFailure { AppLogger.w("Tagging", "releaseAllSessions failed: ${it.message}") }
            val inFlight = runCatching { autoTagger.inFlightInferenceCount() }.getOrDefault(0)
            resourceStuck = !workerTerminated || inFlight > 0
            AppLogger.i(
                "Tagging",
                "phase=resource_terminal workerTerminated=$workerTerminated inFlight=$inFlight " +
                    "stuck=$resourceStuck cancelled=${cancelled()} completed=${progressCompleted()}/${progressTotal()}",
            )
            session?.markWorker(
                when {
                    resourceStuck -> TaggingWorkerState.RESOURCE_STUCK
                    else -> TaggingWorkerState.SESSIONS_CLOSED
                },
            )
        }
        TaggingSummary(
            tagged = tagged,
            failed = failed,
            errors = errors,
            memoryDowngraded = memoryDowngraded,
            cancelled = stoppedByUser || taggingCancelled,
            failures = failureItems,
            enqueuedIds = pending.map { it.id },
            timedOut = timedOut,
            abortedByConsecutiveFailures = abortedByConsecutiveFailures,
            consecutiveFailures = abortedConsecutiveCount,
            consecutiveFailureLimit = MAX_CONSECUTIVE_FAILURES,
            suspectFreeze = abortSuspectFreeze,
            totalFrozenGapMs = abortTotalFrozenGapMs,
            errorReportLogged = abortedByConsecutiveFailures,
            skipped = skippedCount,
            workerTerminated = workerTerminated,
            resourceStuck = resourceStuck,
        )
    }

    private fun writeTaggingErrorReport(
        consecutiveFailures: Int,
        limit: Int,
        processed: Int,
        total: Int,
        tagged: Int,
        failed: Int,
        timedOut: Int,
        memoryDowngraded: Boolean,
        options: TaggingOptions,
        recentDetails: List<String>,
        lastError: Throwable?,
    ) {
        val report = buildString {
            appendLine("=== TAGGING ERROR REPORT (CONSECUTIVE_FAILURE_ABORT) ===")
            appendLine(
                "consecutive=$consecutiveFailures/$limit processed=$processed/$total " +
                    "tagged=$tagged failed=$failed timedOut=$timedOut " +
                    "mode=${options.mode} profile=${options.profile} memoryDowngraded=$memoryDowngraded",
            )
            recentDetails.forEach { detail -> appendLine(detail) }
            append("=== END TAGGING ERROR REPORT ===")
        }
        AppLogger.e("TaggingErrorReport", report, lastError)
        AppLogger.flush()
    }

    suspend fun queueRetagging(ids: List<Long>? = null) = withContext(Dispatchers.IO) {
        database.withTransaction {
            if (ids == null) {
                mediaDao.queueAllRetagging()
            } else {
                ids.distinct().chunked(500).forEach { mediaDao.queueRetagging(it) }
            }
        }
    }

    private suspend fun applyAutomaticTags(
        latest: MediaEntity,
        tags: List<String>,
        confidences: Map<String, Float>,
        rating: Boolean,
        now: Long,
        preserveExistingTaggedAt: Boolean = false,
    ) {
        val suppressed = latest.suppressedTagList().toSet()
        val previous = mediaDao.getMediaTags(latest.id)
        val indexed = previous.mapTo(HashSet()) { it.tag }
        val manual = previous.filter { it.source == "manual" }.map { it.tag } +
            latest.tagList().filterNot { it in indexed }
        val manualSet = manual.toSet()
        val merged = (manual + tags).distinct().filterNot { it in suppressed }
        val targetTaggedAt = if (preserveExistingTaggedAt && latest.taggedAt > 0L) latest.taggedAt else now
        mediaDao.applyTagResult(
            id = latest.id,
            isR18 = rating,
            tagsJson = tagsToJson(merged),
            updatedAt = now,
            taggedAt = targetTaggedAt,
            tagEntities = merged.map { tag ->
                if (tag in manualSet) {
                    MediaTagEntity(latest.id, tag, confidence = 1f, source = "manual")
                } else {
                    MediaTagEntity(latest.id, tag, confidence = confidences[tag] ?: 1f, source = "auto")
                }
            },
        )
    }

    private suspend fun runStage2SiglipBatch(
        items: List<MediaEntity>,
        onProgress: (TaggingProgress) -> Unit,
        cachedVideoReps: Map<Long, ByteArray> = emptyMap(),
        fractionStart: Float = 0f,
        fractionEnd: Float = 1f,
    ) {
        val span = (fractionEnd - fractionStart).coerceAtLeast(0f)
        val totalItems = items.size.coerceAtLeast(1)
        for ((idx, entity) in items.withIndex()) {
            if (taggingCancelled || !awaitTaggingUnpaused()) break
            val current = mediaDao.getAiFeature(entity.id)
            val hasSiglip = current != null &&
                (current.stageMask and STAGE_SIGLIP) != 0 &&
                current.siglipVec != null
            val hasDino = entity.mediaType != "image" || (
                current != null &&
                    (current.stageMask and STAGE_DINO) != 0 &&
                    current.dinov2Vec != null
                )
            val cached = hasSiglip && hasDino
            val preFrac = (fractionStart + (idx.toFloat() / totalItems) * span)
                .coerceIn(fractionStart, fractionEnd)
            onProgress(
                TaggingProgress(
                    processed = idx,
                    total = items.size,
                    fileName = entity.displayName,
                    fraction = preFrac,
                    phase = "stage2",
                    stage = if (cached) "已缓存中文搜图特征" else "构建中文搜图特征",
                ),
            )
            if (cached) {
                // 已缓存也算“已完成”，否则子进度会卡在这一张上。
                onProgress(
                    TaggingProgress(
                        processed = idx + 1,
                        total = items.size,
                        fileName = entity.displayName,
                        fraction = (fractionStart + ((idx + 1).toFloat() / totalItems) * span)
                            .coerceIn(fractionStart, fractionEnd),
                        phase = "stage2",
                        stage = "已缓存中文搜图特征",
                    ),
                )
                continue
            }
            var temp: File? = null
            var dinoVec: ByteArray? = null
            val vec = try {
                if (!hasSiglip) {
                    val cachedBytes = cachedVideoReps[entity.id]
                    if (cachedBytes != null) {
                        autoTagger.extractSiglipForEncodedFrame(cachedBytes)
                    } else if (entity.mediaType == "video") {
                        if (entity.isExternalLink) {
                            autoTagger.extractSiglipForVideoUri(Uri.parse(entity.sourceUri), entity.durationMs)
                        } else {
                            val source = File(mediaDir, entity.encryptedName)
                            if (source.exists() && !crypto.isLegacy(source)) {
                                crypto.openMediaDataSource(source).use { ds ->
                                    autoTagger.extractSiglipForVideoDataSource(ds, entity.durationMs)
                                }
                            } else {
                                temp = decryptToTemp(entity)
                                autoTagger.extractSiglipForVideo(temp, entity.durationMs)
                            }
                        }
                    } else {
                        temp = copyOrDecryptToTemp(entity)
                        // B2：同一张图一次解出两路向量 —— 512 维语义（检索）+ 384 维视觉（差分/套图）
                        autoTagger.extractSiglipForImage(temp).also {
                            if (!hasDino) {
                                dinoVec = runCatching { autoTagger.extractDinoForImage(temp) }.getOrNull()
                            }
                        }
                    }
                } else {
                    if (!hasDino && entity.mediaType == "image") {
                        temp = copyOrDecryptToTemp(entity)
                        dinoVec = runCatching { autoTagger.extractDinoForImage(temp) }.getOrNull()
                    }
                    null
                }
            } catch (_: Exception) {
                null
            } finally {
                runCatching { temp?.delete() }
            }
            if (taggingCancelled || !awaitTaggingUnpaused()) break
            val base = current ?: MediaAiFeatureEntity(mediaId = entity.id)
            val siglipOut = vec ?: base.siglipVec
            val dinoOut = dinoVec ?: base.dinov2Vec
            val dinoBits = if (entity.mediaType == "image") {
                STAGE_DINO_ATTEMPTED or (if (dinoOut != null) STAGE_DINO else 0)
            } else {
                0
            }
            mediaDao.upsertAiFeature(
                base.copy(
                    siglipVec = siglipOut,
                    dinov2Vec = dinoOut,
                    // 记录产出本行向量的引擎：切换引擎后靠它判断哪些行需要重算。
                    visualEngineId = if (siglipOut != null || dinoOut != null) {
                        autoTagger.visualEngineId
                    } else {
                        base.visualEngineId
                    },
                    stageMask = base.stageMask or
                        STAGE_SIGLIP_ATTEMPTED or
                        (if (siglipOut != null) STAGE_SIGLIP else 0) or
                        dinoBits,
                    updatedAt = System.currentTimeMillis(),
                ),
            )
            invalidateAiCaches()
            val postFrac = (fractionStart + ((idx + 1).toFloat() / totalItems) * span)
                .coerceIn(fractionStart, fractionEnd)
            onProgress(
                TaggingProgress(
                    processed = idx + 1,
                    total = items.size,
                    fileName = entity.displayName,
                    fraction = postFrac,
                    phase = "stage2",
                    stage = "构建中文搜图特征",
                ),
            )
        }
    }

    private suspend fun runStage3JtpBatch(
        items: List<MediaEntity>,
        onProgress: (TaggingProgress) -> Unit,
        fractionStart: Float = 0f,
        fractionEnd: Float = 1f,
        maxTags: Int = 34,
        preserveRatingIds: Set<Long> = emptySet(),
    ) {
        val clampedMax = maxTags.coerceIn(1, 34)
        val span = (fractionEnd - fractionStart).coerceAtLeast(0f)
        val totalItems = items.size.coerceAtLeast(1)
        for ((idx, entity) in items.withIndex()) {
            if (!awaitTaggingUnpaused()) break
            val latest = if (entity.mediaType == "image") mediaDao.get(entity.id) else null
            val current = latest?.let { mediaDao.getAiFeature(it.id) }
            val cached = current != null && (current.stageMask and STAGE_JTP) != 0
            val skipReason = when {
                latest == null -> "已跳过（非图片或已删除）"
                cached -> "已缓存兽人细节标签"
                else -> null
            }
            val preFrac = (fractionStart + (idx.toFloat() / totalItems) * span)
                .coerceIn(fractionStart, fractionEnd)
            onProgress(
                TaggingProgress(
                    processed = idx,
                    total = items.size,
                    fileName = entity.displayName,
                    fraction = preFrac,
                    phase = "stage3",
                    stage = skipReason ?: "融合兽人细节标签",
                ),
            )
            if (latest == null || cached) {
                // 跳过 / 已缓存同样计入“已完成”，避免子进度卡住。
                onProgress(
                    TaggingProgress(
                        processed = idx + 1,
                        total = items.size,
                        fileName = entity.displayName,
                        fraction = (fractionStart + ((idx + 1).toFloat() / totalItems) * span)
                            .coerceIn(fractionStart, fractionEnd),
                        phase = "stage3",
                        stage = skipReason ?: "融合兽人细节标签",
                    ),
                )
                continue
            }
            var temp: File? = null
            val output = try {
                temp = copyOrDecryptToTemp(latest)
                autoTagger.runJtp3ForImage(temp, latest.displayName, current, latest.isR18)
            } catch (_: Exception) {
                null
            } finally {
                runCatching { temp?.delete() }
            }
            if (output == null) {
                val base = current ?: MediaAiFeatureEntity(mediaId = latest.id)
                mediaDao.upsertAiFeature(
                    base.copy(
                        stageMask = base.stageMask or STAGE_JTP_ATTEMPTED,
                        updatedAt = System.currentTimeMillis(),
                    ),
                )
                val skipFrac = (fractionStart + ((idx + 1).toFloat() / totalItems) * span)
                    .coerceIn(fractionStart, fractionEnd)
                onProgress(
                    TaggingProgress(
                        processed = idx + 1,
                        total = items.size,
                        fileName = entity.displayName,
                        fraction = skipFrac,
                        phase = "stage3",
                        stage = "融合兽人细节标签",
                    ),
                )
                continue
            }

            if (!awaitTaggingUnpaused()) break
            database.withTransaction {
                val currentMedia = mediaDao.get(latest.id)?.takeIf { it.trashedAt == 0L }
                    ?: return@withTransaction
                val suppressed = currentMedia.suppressedTagList().toSet()
                val manual = mediaDao.getMediaTags(latest.id).filter { it.source == "manual" }.mapTo(HashSet()) { it.tag }
                val preservedAux = currentMedia.tagList().filter { it in STAGE1_AUX_TAGS }
                val autoTags = (output.fusedTags + preservedAux).distinct()
                    .filterNot { it in manual || it in suppressed }
                    .take(clampedMax)
                val now = System.currentTimeMillis()
                val keepRating = latest.id in preserveRatingIds || currentMedia.tagsUpdatedAt != latest.tagsUpdatedAt
                applyAutomaticTags(
                    latest = currentMedia,
                    tags = autoTags,
                    confidences = output.fusedConfidences,
                    rating = if (keepRating) currentMedia.isR18 else output.isR18,
                    now = now,
                    preserveExistingTaggedAt = true,
                )
                val base = current ?: MediaAiFeatureEntity(mediaId = latest.id)
                mediaDao.upsertAiFeature(
                    base.copy(
                        wdJtpSparse = output.wdJtpSparse,
                        stageMask = base.stageMask or STAGE_JTP or STAGE_JTP_ATTEMPTED,
                        updatedAt = now,
                    ),
                )
            }
            invalidateSeriesCache()
            val postFrac = (fractionStart + ((idx + 1).toFloat() / totalItems) * span)
                .coerceIn(fractionStart, fractionEnd)
            onProgress(
                TaggingProgress(
                    processed = idx + 1,
                    total = items.size,
                    fileName = entity.displayName,
                    fraction = postFrac,
                    phase = "stage3",
                    stage = "融合兽人细节标签",
                ),
            )
        }
    }

    /**
     * Migrates pre-v1.2.1 mixed-English/awkward tag names in Room & smart albums to v3 pure Chinese,
     * and preloads TagCatalog so UI e621 color coding is warm immediately.
     */
    suspend fun migrateLegacyTagTranslationsIfNeeded(force: Boolean = false) = withContext(Dispatchers.IO) {
        migrationMutex.withLock {
            runCatching { TagCatalog.load(appContext) }
            val prefs = appContext.getSharedPreferences("pictag_migrations", Context.MODE_PRIVATE)
            if (!force && prefs.getBoolean("tag_renames_v121_done", false)) {
                return@withLock
            }
            val renamesText = runCatching {
                appContext.assets.open("tag_renames_v121.json").bufferedReader().use { it.readText() }
            }.getOrNull() ?: return@withLock
            val obj = runCatching { JSONObject(renamesText.trimStart('\uFEFF')) }.getOrNull()
                ?: return@withLock
            val renames = HashMap<String, String>(obj.length())
            val keys = obj.keys()
            while (keys.hasNext()) {
                val oldZh = keys.next()
                val newZh = obj.optString(oldZh)
                if (oldZh.isNotBlank() && newZh.isNotBlank() && oldZh != newZh) {
                    renames[oldZh] = newZh
                }
            }
            if (renames.isEmpty()) {
                prefs.edit().putBoolean("tag_renames_v121_done", true).apply()
                return@withLock
            }

            val allEntities = mediaDao.allIncludingTrashOnce()
            val fallbackNow = System.currentTimeMillis()
            for (entity in allEntities) {
                val oldTags = entity.tagList()
                val newTags = oldTags.map { renames[it] ?: it }.distinct()
                val oldSupp = entity.suppressedTagList()
                val newSupp = oldSupp.map { renames[it] ?: it }.distinct()
                val oldLow = entity.lowConfidenceTagList()
                val newLow = oldLow.map { item ->
                    val mapped = renames[item.tag] ?: item.tag
                    if (mapped == item.tag) item else item.copy(tag = mapped)
                }.distinctBy { it.tag }
                val existingRows = mediaDao.getMediaTags(entity.id)
                val rowsNeedRename = existingRows.any { it.tag in renames }
                if (newTags != oldTags || newSupp != oldSupp || newLow != oldLow || rowsNeedRename) {
                    val mergedByTag = LinkedHashMap<String, MediaTagEntity>()
                    for (row in existingRows) {
                        val mappedTag = renames[row.tag] ?: row.tag
                        val prev = mergedByTag[mappedTag]
                        if (prev == null) {
                            mergedByTag[mappedTag] = row.copy(tag = mappedTag)
                        } else {
                            val mergedSource = if (prev.source == "manual" || row.source == "manual") {
                                "manual"
                            } else {
                                prev.source
                            }
                            mergedByTag[mappedTag] = MediaTagEntity(
                                mediaId = entity.id,
                                tag = mappedTag,
                                confidence = maxOf(prev.confidence, row.confidence),
                                source = mergedSource,
                            )
                        }
                    }
                    for (tag in newTags) {
                        mergedByTag.putIfAbsent(
                            tag,
                            MediaTagEntity(
                                mediaId = entity.id,
                                tag = tag,
                                confidence = 1.0f,
                                source = "auto",
                            ),
                        )
                    }
                    mediaDao.updateManualTags(
                        id = entity.id,
                        tagsJson = tagsToJson(newTags),
                        updatedAt = entity.tagsUpdatedAt.takeIf { it > 0L } ?: fallbackNow,
                        taggedAt = entity.taggedAt.takeIf { it > 0L }
                            ?: (entity.tagsUpdatedAt.takeIf { it > 0L } ?: fallbackNow),
                        tagEntities = mergedByTag.values.toList(),
                        needsReview = entity.needsReview,
                        lowConfidenceTagsJson = lowConfidenceTagsToJson(newLow),
                        suppressedTagsJson = tagsToJson(newSupp),
                    )
                }
            }

            for (sa in albumDao.allSmartAlbumsOnce()) {
                val filter = MediaFilterState.fromJson(sa.filterJson)
                val newSel = filter.selectedTags.map { renames[it] ?: it }.distinct()
                val newExc = filter.excludedTags.map { renames[it] ?: it }.distinct()
                if (newSel != filter.selectedTags || newExc != filter.excludedTags) {
                    val updated = filter.copy(selectedTags = newSel, excludedTags = newExc)
                    albumDao.updateSmart(sa.id, sa.name, updated.toJson())
                }
            }

            val favPrefs = appContext.getSharedPreferences("pictag_favorite_tags", Context.MODE_PRIVATE)
            val oldFavs = favPrefs.getStringSet("tags", null)
            if (!oldFavs.isNullOrEmpty() && oldFavs.any { it in renames }) {
                val newFavs = oldFavs.map { renames[it] ?: it }.toHashSet()
                favPrefs.edit().putStringSet("tags", newFavs).apply()
            }

            prefs.edit().putBoolean("tag_renames_v121_done", true).apply()
        }
    }

    /** Backfills Stage 2 (SigLIP2) and Stage 3 (JTP-3) AI features for legacy v1.1 items. */
    /**
     * 视觉引擎切换后的向量重算（Wave2）。
     *
     * 只作废旧引擎产出的向量，不动标签与稀疏特征；随后由回填链路按新引擎重算。
     * 返回作废行数——0 表示无需重算（例如用户切回原引擎）。
     */
    suspend fun invalidateVectorsForVisualEngine(engineId: String): Int = withContext(Dispatchers.IO) {
        val safe = AiEngineRegistry.byId(engineId)
            ?.takeIf { it.role == AiEngineRole.VISUAL }
            ?.id
            ?: return@withContext 0
        val affected = mediaDao.invalidateVectorsForEngineChange(safe)
        if (affected > 0) {
            invalidateAiCaches()
            AppLogger.i("AiEngine", "视觉引擎切换为 $safe，作废 $affected 行旧向量")
        }
        affected
    }

    data class AiBackfillSummary(
        val total: Int,
        val processed: Int,
        val cancelled: Boolean,
    )

    suspend fun backfillAiFeaturesIfNeeded(
        options: TaggingOptions = TaggingOptions(),
        onProgress: (TaggingProgress) -> Unit = {},
    ): AiBackfillSummary = withContext(Dispatchers.IO) {
        taggingCancelled = false
        taggingPaused = false
        autoTagger.configure(options)
        val missingSiglip = mediaDao.mediaMissingFeatureStage(STAGE_SIGLIP, STAGE_SIGLIP_ATTEMPTED)
        val missingDino = mediaDao.mediaMissingFeatureStage(STAGE_DINO, STAGE_DINO_ATTEMPTED)
            .filter { it.mediaType == "image" }
        val needStage2 = (missingSiglip + missingDino).distinctBy { it.id }
        if (needStage2.isEmpty()) return@withContext AiBackfillSummary(0, 0, false)
        var processed = 0
        try {
            val needImages = needStage2.any { it.mediaType == "image" }
            val dinoReady = if (needImages) autoTagger.ensureDinoVisionOnly {} else false
            val siglipReady = autoTagger.ensureSiglipVisionOnly {}
            if (siglipReady || dinoReady) {
                runStage2SiglipBatch(
                    items = needStage2,
                    onProgress = { p ->
                        processed = p.processed
                        onProgress(p)
                    },
                    fractionStart = 0f,
                    fractionEnd = 1f,
                )
                autoTagger.releaseSiglipVisionSession()
                autoTagger.releaseDinoSession()
            }
            AiBackfillSummary(
                total = needStage2.size,
                processed = processed,
                cancelled = taggingCancelled,
            )
        } finally {
            taggingCancelled = false
            taggingPaused = false
            autoTagger.releaseAllSessions()
        }
    }

    private val taggingWorkerLock = Any()
    private var taggingWorkerExecutor: ExecutorService? = null

    private fun acquireTaggingWorkerExecutor(): ExecutorService = synchronized(taggingWorkerLock) {
        val existing = taggingWorkerExecutor
        if (existing != null && !existing.isShutdown && !existing.isTerminated) {
            return existing
        }
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "pictag-tag-worker").apply { isDaemon = true }
        }.also { taggingWorkerExecutor = it }
    }

    /**
     * 退役打标 worker 线程。
     *
     * @return 线程池是否**真的**在超时前终止；false 表示原生调用仍卡住（RESOURCE_STUCK）。
     */
    private fun retireTaggingWorkerExecutor(
        target: ExecutorService? = null,
        awaitMs: Long = 500L,
    ): Boolean {
        val toShutdown = synchronized(taggingWorkerLock) {
            val current = taggingWorkerExecutor
            when {
                target == null -> {
                    taggingWorkerExecutor = null
                    current
                }
                current === target -> {
                    taggingWorkerExecutor = null
                    target
                }
                else -> target
            }
        } ?: return true
        toShutdown.shutdownNow()
        val wasInterrupted = Thread.interrupted()
        val terminated = runCatching {
            toShutdown.awaitTermination(awaitMs, TimeUnit.MILLISECONDS)
        }.getOrDefault(false)
        if (wasInterrupted) Thread.currentThread().interrupt()
        if (!terminated) {
            AppLogger.w("Tagging", "worker 线程未在 ${awaitMs}ms 内终止，标记资源受阻")
        }
        return terminated
    }

    /**
     * Runs one item on a reusable worker thread so a blocked codec/Keystore call can be
     * abandoned without freezing the rest of the batch. Only when an item times out or is
     * cancelled while blocked is the worker executor retired and replaced.
     */
    private fun tagEntityWithWatchdog(
        entity: MediaEntity,
        session: TaggingSession? = null,
        onStage: (stage: String, itemFraction: Float) -> Unit,
    ): TaggingResult {
        val lastProgressAt = AtomicLong(SystemClock.elapsedRealtime())
        val abandoned = AtomicBoolean(false)
        val executor = acquireTaggingWorkerExecutor()
        val future = executor.submit<TaggingResult> {
            var temp: File? = null
            try {
                if (entity.mediaType == "video") {
                    if (entity.isExternalLink) {
                        val uri = Uri.parse(entity.sourceUri)
                        lastProgressAt.set(SystemClock.elapsedRealtime())
                        autoTagger.tagVideoUri(
                            uri,
                            entity.displayName,
                            entity.durationMs,
                        ) { stage, fraction ->
                            if (!abandoned.get()) {
                                lastProgressAt.set(SystemClock.elapsedRealtime())
                                onStage(stage, 0.05f + fraction * 0.93f)
                            }
                        }
                    } else {
                        val source = File(mediaDir, entity.encryptedName)
                        if (source.exists() && !crypto.isLegacy(source)) {
                            lastProgressAt.set(SystemClock.elapsedRealtime())
                            crypto.openMediaDataSource(source).use { ds ->
                                autoTagger.tagVideoDataSource(
                                    ds,
                                    entity.displayName,
                                    entity.durationMs,
                                ) { stage, fraction ->
                                    if (!abandoned.get()) {
                                        lastProgressAt.set(SystemClock.elapsedRealtime())
                                        onStage(stage, 0.05f + fraction * 0.93f)
                                    }
                                }
                            }
                        } else {
                            temp = decryptToTemp(entity) { fraction ->
                                if (!abandoned.get()) {
                                    lastProgressAt.set(SystemClock.elapsedRealtime())
                                    onStage("正在解密 ${(fraction * 100).toInt()}%", fraction * 0.30f)
                                }
                            }
                            if (abandoned.get()) throw InterruptedException("打标已取消")
                            lastProgressAt.set(SystemClock.elapsedRealtime())
                            autoTagger.tagVideo(
                                temp,
                                entity.displayName,
                                entity.durationMs,
                            ) { stage, fraction ->
                                if (!abandoned.get()) {
                                    lastProgressAt.set(SystemClock.elapsedRealtime())
                                    onStage(stage, 0.30f + fraction * 0.68f)
                                }
                            }
                        }
                    }
                } else {
                    temp = copyOrDecryptToTemp(entity) { fraction ->
                        if (!abandoned.get()) {
                            lastProgressAt.set(SystemClock.elapsedRealtime())
                            onStage(
                                if (entity.isExternalLink) "正在读取原图…" else "正在解密 ${(fraction * 100).toInt()}%",
                                fraction * 0.30f,
                            )
                        }
                    }
                    if (abandoned.get()) throw InterruptedException("打标已取消")
                    lastProgressAt.set(SystemClock.elapsedRealtime())
                    autoTagger.tagImage(temp, entity.displayName) { stage, fraction ->
                        if (!abandoned.get()) {
                            lastProgressAt.set(SystemClock.elapsedRealtime())
                            onStage(stage, 0.30f + fraction * 0.68f)
                        }
                    }
                }
            } finally {
                runCatching { temp?.delete() }
            }
        }
        val startedWallMs = SystemClock.elapsedRealtime()
        val startedCpuMs = runCatching { android.os.Process.getElapsedCpuTime() }.getOrDefault(-1L)
        val clock = TaggingWatchdogClock(
            startedWallMs = startedWallMs,
            inactivityLimitMs = TAG_INACTIVITY_TIMEOUT_MS,
            maxItemLimitMs = TAG_MAX_ITEM_TIMEOUT_MS,
        )
        try {
            return awaitFutureWithWatchdog(
                future = future,
                itemName = entity.displayName,
                mediaId = entity.id,
                clock = clock,
                nowWallMs = { SystemClock.elapsedRealtime() },
                lastProgressWallMs = { lastProgressAt.get() },
                onResetProgressForPause = { now -> lastProgressAt.set(now) },
                isCancelled = { session?.isCancelRequested ?: taggingCancelled },
                isPaused = { session?.isPaused ?: taggingPaused },
                onAbandon = { abandoned.set(true) },
                cpuElapsedMs = {
                    if (startedCpuMs < 0L) {
                        -1L
                    } else {
                        runCatching {
                            (android.os.Process.getElapsedCpuTime() - startedCpuMs).coerceAtLeast(0L)
                        }.getOrDefault(-1L)
                    }
                },
            )
        } finally {
            if (abandoned.get()) {
                runCatching { retireTaggingWorkerExecutor(executor, awaitMs = 200L) }
            }
        }
    }

    private fun copyOrDecryptToTemp(
        entity: MediaEntity,
        onProgress: (Float) -> Unit = {},
    ): File {
        if (!entity.isExternalLink) return decryptToTemp(entity, onProgress)
        val uri = runCatching { Uri.parse(entity.sourceUri) }.getOrNull()
            ?: throw IllegalStateException("原文件链接无效")
        val isGif = entity.mimeType.equals("image/gif", ignoreCase = true) ||
            entity.displayName.endsWith(".gif", ignoreCase = true)
        val temp = File(appContext.cacheDir, "tag_${entity.id}.${if (isGif) "gif" else "img"}")
        resolver.openInputStream(uri)?.use { input ->
            temp.outputStream().use { out -> input.copyTo(out, 64 * 1024) }
        } ?: throw IllegalStateException("无法读取外链原图（可能已被移动或删除）")
        onProgress(1f)
        return temp
    }

    private fun decryptToTemp(
        entity: MediaEntity,
        onProgress: (Float) -> Unit = {},
    ): File {
        val source = File(mediaDir, entity.encryptedName)
        if (!source.exists()) throw IllegalStateException("加密媒体文件不存在")
        val extension = if (entity.mediaType == "video") {
            MimeTypeMap.getSingleton()
                .getExtensionFromMimeType(entity.mimeType)
                ?.takeIf { it.isNotBlank() }
                ?: "mp4"
        } else if (entity.mimeType.equals("image/gif", ignoreCase = true) ||
            entity.displayName.endsWith(".gif", ignoreCase = true)
        ) {
            "gif"
        } else {
            "img"
        }
        val temp = File(appContext.cacheDir, "tag_${entity.id}.$extension")
        decryptFile(source, temp, onProgress)
        return temp
    }

    private fun decryptFile(
        source: File,
        temp: File,
        onProgress: (Float) -> Unit = {},
    ) {
        val total = source.length().coerceAtLeast(1L)
        var lastUpdate = 0L
        source.inputStream().use { input ->
            temp.outputStream().use { output ->
                crypto.decrypt(input, output) { read ->
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastUpdate >= 200L || read >= total) {
                        lastUpdate = now
                        onProgress((read.toFloat() / total).coerceIn(0f, 1f))
                    }
                }
            }
        }
        onProgress(1f)
    }

    /**
     * Imports a plaintext file received from the PC sync endpoint. The caller owns
     * [file] and may delete it after this returns.
     */
    suspend fun importPlainFile(
        file: File,
        displayName: String,
        mimeType: String,
        takenAt: Long,
    ): String? = withContext(Dispatchers.IO) {
        if (!file.exists() || file.length() == 0L) return@withContext null
        val mediaType = if (mimeType.startsWith("video/")) "video" else "image"
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        val hash = digest.digest().toHex()
        mediaDao.findByHash(hash)?.let { return@withContext it.contentHash ?: hash }

        val uuid = UUID.randomUUID().toString()
        val encryptedName = "$uuid.bin"
        val thumbName = "$uuid.thumb.bin"
        val encryptedFile = File(mediaDir, encryptedName)
        val thumbFile = File(thumbDir, thumbName)
        var width = 0
        var height = 0
        var durationMs: Long? = null
        try {
            file.inputStream().use { input ->
                encryptedFile.outputStream().use { output ->
                    crypto.encrypt(input, output)
                }
            }
            var perceptualHash: String? = null
            val thumbBytes: ByteArray?
            if (mediaType == "image") {
                val image = decodeImageThumbnail(file)
                thumbBytes = image?.let { result ->
                    width = result.width
                    height = result.height
                    perceptualHash = runCatching {
                        PerceptualHash.computeFromBitmap(result.bitmap)
                    }.getOrNull()
                    compressThumbWebp(result.bitmap)
                }
            } else {
                val video = decodeVideoThumbnail(file)
                thumbBytes = video?.let { result ->
                    width = result.width
                    height = result.height
                    durationMs = result.durationMs
                    perceptualHash = runCatching {
                        PerceptualHash.computeFromBitmap(result.bitmap)
                    }.getOrNull()
                    compressThumbWebp(result.bitmap)
                }
            }
            val encryptedThumbName = if (thumbBytes != null) {
                thumbFile.writeBytes(crypto.encryptBytes(thumbBytes))
                thumbName
            } else {
                thumbFile.delete()
                null
            }
            mediaDao.insert(
                MediaEntity(
                    displayName = displayName,
                    mimeType = mimeType,
                    mediaType = mediaType,
                    encryptedName = encryptedName,
                    encryptedThumbName = encryptedThumbName,
                    sizeBytes = file.length(),
                    width = width,
                    height = height,
                    durationMs = durationMs,
                    takenAt = takenAt,
                    importedAt = System.currentTimeMillis(),
                    isR18 = false,
                    favorite = false,
                    tagsJson = "[]",
                    tagStatus = "pending",
                    contentHash = hash,
                    tagsUpdatedAt = 0,
                    perceptualHash = perceptualHash,
                ),
            )
            hash
        } catch (e: Exception) {
            encryptedFile.delete()
            thumbFile.delete()
            throw e
        }
    }

    private fun computeContentHash(entity: MediaEntity): String {
        val source = File(mediaDir, entity.encryptedName)
        if (!source.exists()) throw IllegalStateException("加密媒体文件不存在")
        val digest = MessageDigest.getInstance("SHA-256")
        val sink = object : OutputStream() {
            override fun write(b: Int) = Unit
            override fun write(b: ByteArray, off: Int, len: Int) = Unit
        }
        source.inputStream().use { input ->
            crypto.decrypt(input, DigestOutputStream(sink, digest))
        }
        return digest.digest().toHex()
    }

    private fun ByteArray.toHex(): String =
        joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    suspend fun createAlbum(name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        if (albumDao.findByName(trimmed) != null) return
        albumDao.insert(AlbumEntity(name = trimmed, createdAt = System.currentTimeMillis()))
        invalidateSeriesCache()
    }

    suspend fun renameAlbum(albumId: Long, newName: String): Boolean = withContext(Dispatchers.IO) {
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) return@withContext false
        val existing = albumDao.findByName(trimmed)
        if (existing != null && existing.id != albumId) return@withContext false
        albumDao.renameAlbum(albumId, trimmed)
        val mediaIds = albumDao.mediaIdsForAlbum(albumId)
        if (mediaIds.isNotEmpty()) {
            mediaDao.touchCollectionsUpdatedAt(mediaIds, System.currentTimeMillis())
        }
        invalidateSeriesCache()
        true
    }

    suspend fun deleteAlbum(albumId: Long) {
        val mediaIds = albumDao.mediaIdsForAlbum(albumId)
        albumDao.deleteAlbum(albumId)
        if (mediaIds.isNotEmpty()) {
            mediaDao.touchCollectionsUpdatedAt(mediaIds, System.currentTimeMillis())
        }
        invalidateSeriesCache()
    }

    suspend fun createSmartAlbum(name: String, filter: MediaFilterState): Boolean = withContext(Dispatchers.IO) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return@withContext false
        val existing = albumDao.findSmartByName(trimmed)
        if (existing != null) {
            albumDao.updateSmart(existing.id, trimmed, filter.toJson())
        } else {
            albumDao.insertSmart(
                SmartAlbumEntity(
                    name = trimmed,
                    filterJson = filter.toJson(),
                    createdAt = System.currentTimeMillis(),
                ),
            )
        }
        true
    }

    suspend fun renameSmartAlbum(id: Long, newName: String): Boolean = withContext(Dispatchers.IO) {
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) return@withContext false
        val conflict = albumDao.findSmartByName(trimmed)
        if (conflict != null && conflict.id != id) return@withContext false
        albumDao.renameSmart(id, trimmed)
        true
    }

    suspend fun deleteSmartAlbum(id: Long) = withContext(Dispatchers.IO) {
        albumDao.deleteSmart(id)
    }

    suspend fun exportVaultArchive(
        output: OutputStream,
        password: String,
        favoriteTags: Set<String>,
        tagThresholds: Map<String, Float>,
        pbkdf2Iterations: Int = 210_000,
        onProgress: (done: Int, total: Int, label: String) -> Unit = { _, _, _ -> },
    ): VaultArchiveExportSummary = withContext(Dispatchers.IO) {
        VaultArchiveManager.exportArchive(
            output = output,
            password = password,
            mediaDir = mediaDir,
            thumbDir = thumbDir,
            crypto = crypto,
            mediaDao = mediaDao,
            albumDao = albumDao,
            favoriteTags = favoriteTags,
            tagThresholds = tagThresholds,
            contentResolver = resolver,
            pbkdf2Iterations = pbkdf2Iterations,
            onProgress = onProgress,
        )
    }

    suspend fun restoreVaultArchive(
        input: InputStream,
        password: String,
        onProgress: (done: Int, total: Int, label: String) -> Unit = { _, _, _ -> },
    ): VaultArchiveRestoreSummary = withContext(Dispatchers.IO) {
        VaultArchiveManager.restoreArchive(
            input = input,
            password = password,
            mediaDir = mediaDir,
            thumbDir = thumbDir,
            crypto = crypto,
            database = database,
            onProgress = onProgress,
        ).also {
            invalidateAiCaches()
        }
    }

    suspend fun toggleAlbumItem(albumId: Long, mediaId: Long) {
        val now = System.currentTimeMillis()
        if (albumDao.isLinked(albumId, mediaId)) {
            albumDao.unlink(albumId, mediaId)
            val album = albumDao.allAlbumsOnce().firstOrNull { it.id == albumId }
            if (album?.coverMediaId == mediaId) {
                albumDao.setAlbumCover(albumId, null)
            }
        } else {
            albumDao.link(AlbumMediaCrossRef(albumId, mediaId, addedAt = now))
        }
        mediaDao.touchCollectionsUpdatedAt(listOf(mediaId), now)
        invalidateSeriesCache()
    }

    /**
     * 精确重复清理请求（WP0 3.2 / WP3）。
     *
     * 调用方必须显式给出「保留项 + 待处理项 + 证据类型」；不接受"一键清理全部相似组"。
     */
    data class DuplicateCleanupRequest(
        val keepId: Long,
        val removeIds: List<Long>,
        val evidence: DuplicateEvidence,
    )

    data class DuplicateCleanupResult(
        val movedToTrash: Int,
        val skipped: Int,
        val reasons: List<String>,
    )

    /**
     * 清理精确重复组：写入前**重新校验**证据、媒体存在性与用户选择。
     *
     * - 只接受 [DuplicateEvidence.BYTE_IDENTICAL] / [DuplicateEvidence.NORMALIZED_PIXEL_IDENTICAL]；
     * - 视觉近似直接拒绝；
     * - 一律进回收站（可恢复），不做永久删除；
     * - 任一项校验失败只跳过该项并报告原因，不影响其他项。
     */
    suspend fun cleanExactDuplicates(
        requests: List<DuplicateCleanupRequest>,
    ): DuplicateCleanupResult = withContext(Dispatchers.IO) {
        if (requests.isEmpty()) return@withContext DuplicateCleanupResult(0, 0, emptyList())
        var moved = 0
        var skipped = 0
        val reasons = mutableListOf<String>()
        val toTrash = mutableListOf<Long>()
        database.withTransaction {
            requests.forEach req@{ request ->
                if (request.evidence == DuplicateEvidence.VISUAL_NEAR) {
                    skipped += request.removeIds.size
                    reasons += "视觉近似结果不允许删除"
                    return@req
                }
                val keep = mediaDao.get(request.keepId)
                if (keep == null || keep.trashedAt != 0L) {
                    skipped += request.removeIds.size
                    reasons += "保留项已不存在或已在回收站"
                    return@req
                }
                request.removeIds.forEach rem@{ removeId ->
                    if (removeId == request.keepId) {
                        skipped++
                        reasons += "待处理项与保留项相同"
                        return@rem
                    }
                    val target = mediaDao.get(removeId)
                    if (target == null || target.trashedAt != 0L) {
                        skipped++
                        reasons += "待处理项已不存在"
                        return@rem
                    }
                    val sameEvidence = when (request.evidence) {
                        DuplicateEvidence.BYTE_IDENTICAL ->
                            !keep.contentHash.isNullOrBlank() && keep.contentHash == target.contentHash
                        DuplicateEvidence.NORMALIZED_PIXEL_IDENTICAL ->
                            keep.pixelHashStatus == PixelHashStatus.DONE &&
                                target.pixelHashStatus == PixelHashStatus.DONE &&
                                keep.pixelHashVersion == PixelHash.VERSION &&
                                target.pixelHashVersion == PixelHash.VERSION &&
                                !keep.pixelHash.isNullOrBlank() &&
                                keep.pixelHash == target.pixelHash
                        DuplicateEvidence.VISUAL_NEAR -> false
                    }
                    if (!sameEvidence) {
                        skipped++
                        reasons += "证据已变化（${target.displayName}）"
                    } else {
                        toTrash += removeId
                    }
                }
            }
            if (toTrash.isNotEmpty()) {
                mediaDao.moveToTrash(toTrash.distinct(), System.currentTimeMillis())
                moved = toTrash.distinct().size
            }
        }
        DuplicateCleanupResult(movedToTrash = moved, skipped = skipped, reasons = reasons.distinct().take(5))
    }

    suspend fun findExactDuplicates(hash: String): List<MediaEntity> = withContext(Dispatchers.IO) {
        if (hash.isBlank()) emptyList() else mediaDao.findAllByHash(hash)
    }

    suspend fun findSimilarMedia(
        entity: MediaEntity,
        maxDistance: Int = PerceptualHash.DEFAULT_SIMILAR_MAX_DISTANCE,
    ): List<SimilarMediaMatch> = withContext(Dispatchers.IO) {
        val targetHash = entity.perceptualHash ?: return@withContext emptyList()
        mediaDao.withPerceptualHashes()
            .asSequence()
            .filter { other ->
                other.id != entity.id &&
                    (entity.contentHash.isNullOrBlank() || other.contentHash != entity.contentHash)
            }
            .mapNotNull { other ->
                val dist = PerceptualHash.hammingDistance(targetHash, other.perceptualHash)
                if (dist <= maxDistance) {
                    SimilarMediaMatch(
                        entity = other,
                        distance = dist,
                        similarityPercent = PerceptualHash.similarityPercent(dist),
                    )
                } else {
                    null
                }
            }
            .sortedBy { it.distance }
            .toList()
    }

    /**
     * 查重扫描（WP3）：把「字节相同 / 规范化像素相同 / 视觉近似」分成三种证据，
     * 绝不混成一种"重复组"。
     *
     * - 只有前两种证据允许清理；[DuplicateScanGroup.deletable] 是唯一判定入口。
     * - 视觉近似只做参考与建夹，不再提供任何删除动作。
     * - pHash 仅用于近似候选，且相似度按 63 个有效位显示。
     */
    suspend fun scanAllDuplicateGroups(
        maxDistance: Int = PerceptualHash.DEFAULT_SIMILAR_MAX_DISTANCE,
    ): List<DuplicateScanGroup> = withContext(Dispatchers.IO) {
        val all = mediaDao.allOnce()
        val featuresById = mediaDao.allActiveAiFeatures().associateBy { it.mediaId }
        val groups = mutableListOf<DuplicateScanGroup>()
        val exactMemberIds = HashSet<Long>()

        // 1. 字节完全相同：原始内容 SHA-256 相同。
        all.asSequence()
            .filter { !it.contentHash.isNullOrBlank() }
            .groupBy { it.contentHash!! }
            .values
            .filter { it.size > 1 }
            .forEach { list ->
                val members = list.sortedBy { it.takenAt }
                exactMemberIds += members.map { it.id }
                groups += DuplicateScanGroup(
                    isExact = true,
                    similarityPercent = 100,
                    items = members,
                    evidence = DuplicateEvidence.BYTE_IDENTICAL,
                )
            }

        // 2. 规范化像素完全相同：同算法版本 + 同规范化版本 + 全分辨率像素哈希相同。
        all.asSequence()
            .filter {
                it.id !in exactMemberIds &&
                    it.pixelHashStatus == PixelHashStatus.DONE &&
                    !it.pixelHash.isNullOrBlank() &&
                    it.pixelHashVersion == PixelHash.VERSION &&
                    it.pixelHashAlgorithm == PixelHash.ALGORITHM_ID
            }
            .groupBy { "${it.pixelHashVersion}:${it.pixelHash}" }
            .values
            .filter { it.size > 1 }
            .forEach { list ->
                val members = list.sortedBy { it.takenAt }
                exactMemberIds += members.map { it.id }
                groups += DuplicateScanGroup(
                    isExact = true,
                    similarityPercent = 100,
                    items = members,
                    evidence = DuplicateEvidence.NORMALIZED_PIXEL_IDENTICAL,
                )
            }

        // 3. 视觉近似：pHash 初筛 + blockHash / 视觉向量硬校验，杜绝不同图片因低频碰撞误聚。
        val images = all.filter {
            it.mediaType == "image" &&
                it.id !in exactMemberIds &&
                !it.perceptualHash.isNullOrBlank()
        }
        val n = images.size
        if (n >= 2) {
            val pHashes = Array(n) { i ->
                PerceptualHash.parseHex(images[i].perceptualHash)
                    ?.takeUnless { PerceptualHash.isDegenerateHash(it) }
            }
            val blockCache = HashMap<Long, ByteArray?>()
            fun blockSigOf(entity: MediaEntity): ByteArray? {
                if (blockCache.containsKey(entity.id)) return blockCache[entity.id]
                val existing = featuresById[entity.id]?.blockHash?.takeIf { it.size >= 74 }
                if (existing != null) {
                    blockCache[entity.id] = existing
                    return existing
                }
                val thumbName = entity.encryptedThumbName ?: run {
                    blockCache[entity.id] = null
                    return null
                }
                val computed = runCatching {
                    val bytes = crypto.decryptBytes(File(thumbDir, thumbName).readBytes())
                    val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return@runCatching null
                    try {
                        AiFeatureCodec.computeBlockSignature(bmp)
                    } finally {
                        bmp.recycle()
                    }
                }.getOrNull()
                blockCache[entity.id] = computed
                return computed
            }

            fun visuallyMatched(a: MediaEntity, b: MediaEntity): Boolean {
                val sigA = blockSigOf(a) ?: return false
                val sigB = blockSigOf(b) ?: return false
                if (!AiFeatureCodec.strictBlockExactMatch(sigA, sigB)) return false
                val va = featuresById[a.id]?.dinov2Vec
                val vb = featuresById[b.id]?.dinov2Vec
                if (va != null && vb != null && va.size == vb.size && va.isNotEmpty()) {
                    if (AiFeatureCodec.cosineFloat16Pair(va, vb) < 0.94f) return false
                }
                return true
            }

            val parent = IntArray(n) { it }
            fun find(x: Int): Int {
                var c = x
                while (parent[c] != c) {
                    parent[c] = parent[parent[c]]
                    c = parent[c]
                }
                return c
            }
            fun union(a: Int, b: Int) {
                val ra = find(a)
                val rb = find(b)
                if (ra != rb) parent[rb] = ra
            }

            val strictMaxPHash = minOf(maxDistance, PerceptualHash.VALID_BITS)
            for (i in 0 until n) {
                val a = images[i]
                val ha = pHashes[i] ?: continue
                for (j in i + 1 until n) {
                    val b = images[j]
                    val hb = pHashes[j] ?: continue
                    if (a.width > 0 && a.height > 0 && b.width > 0 && b.height > 0) {
                        val ra = a.width.toDouble() / a.height.toDouble()
                        val rb = b.width.toDouble() / b.height.toDouble()
                        if (abs(ln(ra / rb)) > 0.06) continue
                    }
                    val dist = java.lang.Long.bitCount(ha xor hb)
                    if (dist <= strictMaxPHash &&
                        PerceptualHash.similarityPercent(dist) >= DUPLICATE_VISUAL_NEAR_MIN_PERCENT &&
                        visuallyMatched(a, b)
                    ) {
                        union(i, j)
                    }
                }
            }

            val clustered = LinkedHashMap<Int, MutableList<MediaEntity>>()
            for (i in 0 until n) {
                clustered.getOrPut(find(i)) { mutableListOf() }.add(images[i])
            }
            clustered.values.forEach { rawList ->
                if (rawList.size <= 1) return@forEach
                val members = rawList.sortedBy { it.takenAt }
                var maxDist = 0
                var allMatched = true
                for (i in members.indices) {
                    for (j in i + 1 until members.size) {
                        val d = PerceptualHash.hammingDistance(
                            members[i].perceptualHash,
                            members[j].perceptualHash,
                        )
                        if (d in 0..PerceptualHash.VALID_BITS && d > maxDist) maxDist = d
                        if (!visuallyMatched(members[i], members[j])) {
                            allMatched = false
                            break
                        }
                    }
                    if (!allMatched) break
                }
                if (!allMatched) return@forEach
                val simPercent = PerceptualHash.similarityPercent(maxDist)
                if (simPercent < DUPLICATE_VISUAL_NEAR_MIN_PERCENT) return@forEach
                groups += DuplicateScanGroup(
                    isExact = false,
                    similarityPercent = simPercent,
                    items = members,
                    evidence = DuplicateEvidence.VISUAL_NEAR,
                )
            }
        }
        // 可清理的精确组排前面，近似组在后。
        groups.sortedWith(compareBy({ !it.deletable }, { -it.items.size }))
    }

    /**
     * 可续跑的精确像素哈希回填（WP3 6.2 / WP5 8.3）。
     *
     * - 只处理「哈希缺失 / 版本不符 / 上次失败」的图片，判据不依赖任何阶段位；
     * - 每张都在后台线程解码全分辨率像素，分块读取，内存有界；
     * - 单项失败不阻塞全库；用户取消不算失败，直接停止且下次继续；
     * - 计算前核对源 `contentHash`，避免给旧内容写入新哈希。
     *
     * @return 实际写入的条目数（成功 + 明确标记不支持/失败的条目）。
     */
    suspend fun backfillAllPixelHashes(
        batchSize: Int = 200,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): Int = withContext(Dispatchers.IO) {
        val totalRemaining = mediaDao.countMissingPixelHash(PixelHash.VERSION)
        if (totalRemaining <= 0) return@withContext 0
        var totalWritten = 0
        var processed = 0
        val attemptedIds = HashSet<Long>()
        while (true) {
            ensureActive()
            val batch = mediaDao.mediaMissingPixelHash(PixelHash.VERSION, batchSize)
                .filter { it.id !in attemptedIds }
            if (batch.isEmpty()) break
            for (entity in batch) {
                ensureActive()
                attemptedIds += entity.id
                val sourceVersion = PixelHash.sourceVersionOf(entity.contentHash)
                val result = runCatching {
                    if (entity.mimeType.equals("image/gif", ignoreCase = true)) {
                        PixelHash.Result.Unsupported(PixelHashError.ANIMATED)
                    } else {
                        val temp = copyOrDecryptToTemp(entity)
                        try {
                            PixelHash.compute(temp)
                        } finally {
                            runCatching { temp.delete() }
                        }
                    }
                }.getOrElse { error ->
                    if (error is OutOfMemoryError) {
                        PixelHash.Result.Failed(PixelHashError.OUT_OF_MEMORY)
                    } else {
                        PixelHash.Result.Failed(PixelHashError.DECODE_FAILED)
                    }
                }
                when (result) {
                    is PixelHash.Result.Ok -> mediaDao.setPixelHash(
                        id = entity.id,
                        hash = result.hash,
                        algorithm = PixelHash.ALGORITHM_ID,
                        version = PixelHash.VERSION,
                        status = PixelHashStatus.DONE,
                        error = PixelHashError.NONE,
                        sourceVersion = sourceVersion,
                    )
                    is PixelHash.Result.Unsupported -> mediaDao.setPixelHash(
                        id = entity.id,
                        hash = null,
                        algorithm = PixelHash.ALGORITHM_ID,
                        version = PixelHash.VERSION,
                        status = PixelHashStatus.UNSUPPORTED,
                        error = result.error,
                        sourceVersion = sourceVersion,
                    )
                    is PixelHash.Result.Failed -> mediaDao.setPixelHash(
                        id = entity.id,
                        hash = null,
                        algorithm = PixelHash.ALGORITHM_ID,
                        version = PixelHash.VERSION,
                        status = PixelHashStatus.FAILED,
                        error = result.error,
                        sourceVersion = sourceVersion,
                    )
                }
                totalWritten++
                processed++
                onProgress(processed, totalRemaining.coerceAtLeast(processed))
            }
        }
        totalWritten
    }

    suspend fun backfillPixelHashes(
        limit: Int = 200,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): Int = withContext(Dispatchers.IO) {
        val targets = mediaDao.mediaMissingPixelHash(PixelHash.VERSION, limit)
        if (targets.isEmpty()) return@withContext 0
        var written = 0
        targets.forEachIndexed { index, entity ->
            ensureActive()
            val sourceVersion = PixelHash.sourceVersionOf(entity.contentHash)
            val result = runCatching {
                if (entity.mimeType.equals("image/gif", ignoreCase = true)) {
                    PixelHash.Result.Unsupported(PixelHashError.ANIMATED)
                } else {
                    // 统一走"解密到临时文件"：BitmapRegionDecoder 需要可定位的输入流，
                    // 直接对加密容器分块解码无法保证同一规范化结果。
                    val temp = copyOrDecryptToTemp(entity)
                    try {
                        PixelHash.compute(temp)
                    } finally {
                        runCatching { temp.delete() }
                    }
                }
            }.getOrElse { error ->
                if (error is OutOfMemoryError) {
                    PixelHash.Result.Failed(PixelHashError.OUT_OF_MEMORY)
                } else {
                    PixelHash.Result.Failed(PixelHashError.DECODE_FAILED)
                }
            }
            when (result) {
                is PixelHash.Result.Ok -> mediaDao.setPixelHash(
                    id = entity.id,
                    hash = result.hash,
                    algorithm = PixelHash.ALGORITHM_ID,
                    version = PixelHash.VERSION,
                    status = PixelHashStatus.DONE,
                    error = PixelHashError.NONE,
                    sourceVersion = sourceVersion,
                )
                is PixelHash.Result.Unsupported -> mediaDao.setPixelHash(
                    id = entity.id,
                    hash = null,
                    algorithm = PixelHash.ALGORITHM_ID,
                    version = PixelHash.VERSION,
                    status = PixelHashStatus.UNSUPPORTED,
                    error = result.error,
                    sourceVersion = sourceVersion,
                )
                is PixelHash.Result.Failed -> mediaDao.setPixelHash(
                    id = entity.id,
                    hash = null,
                    algorithm = PixelHash.ALGORITHM_ID,
                    version = PixelHash.VERSION,
                    status = PixelHashStatus.FAILED,
                    error = result.error,
                    sourceVersion = sourceVersion,
                )
            }
            written++
            onProgress(index + 1, targets.size)
        }
        written
    }

    suspend fun backfillPerceptualHashesIfNeeded(): Int = withContext(Dispatchers.IO) {
        val missing = mediaDao.missingPerceptualHash()
        var updated = 0
        missing.forEach { entity ->
            val name = entity.encryptedThumbName ?: return@forEach
            val file = File(thumbDir, name)
            if (!file.exists()) return@forEach
            val bitmap = runCatching {
                val bytes = crypto.decryptBytes(file.readBytes())
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            }.getOrNull() ?: return@forEach
            try {
                val hash = PerceptualHash.computeFromBitmap(bitmap)
                mediaDao.setPerceptualHash(entity.id, hash)
                updated++
            } finally {
                bitmap.recycle()
            }
        }
        updated
    }

    /**
     * 启动 reconciliation（WP6 9.1）。
     *
     * 只处理**经验证的应用自有文件**：文件名必须符合 `uuid.bin` / `uuid.thumb.bin` / `*.part`，
     * 且数据库里没有引用。处理方式是**先隔离**到 `filesDir/orphan_quarantine/`，
     * 不做任何宽泛删除，用户仍可手动恢复。
     *
     * @return 被隔离的文件数。
     */
    suspend fun reconcileOrphanMediaFiles(): Int = withContext(Dispatchers.IO) {
        val referenced = HashSet<String>()
        mediaDao.encryptedNames().forEach { row ->
            row.encryptedName.takeIf { it.isNotBlank() }?.let { referenced += it }
            row.encryptedThumbName?.takeIf { it.isNotBlank() }?.let { referenced += it }
        }
        val ownName = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}(\\.thumb)?\\.bin(\\.part)?$")
        val quarantine = File(appContext.filesDir, "orphan_quarantine").apply { mkdirs() }
        var moved = 0
        listOf(mediaDir, thumbDir).forEach { dir ->
            dir.listFiles()?.forEach { file ->
                if (!file.isFile) return@forEach
                if (!ownName.matches(file.name)) return@forEach
                if (file.name in referenced) return@forEach
                // 半截临时文件可以直接隔离；正式文件只有未被引用时才隔离。
                val dest = File(quarantine, "${System.currentTimeMillis()}_${file.name}")
                runCatching { file.renameTo(dest) }.isSuccess.let { ok ->
                    if (ok) moved++
                }
            }
        }
        if (moved > 0) {
            AppLogger.w("Import", "启动 reconciliation 隔离了 $moved 个未登记的加密/临时文件")
        }
        moved
    }

    fun cleanupTempFiles() {
        appContext.cacheDir.listFiles()?.forEach { file ->
            if (file.name.startsWith("full_") ||
                file.name.startsWith("video_") ||
                file.name.startsWith("tag_")
            ) {
                file.delete()
            }
        }
    }

    private fun computeSampleSize(outWidth: Int, outHeight: Int, maxSize: Int): Int {
        val ratio = maxOf(outWidth, outHeight).toFloat() / minOf(outWidth, outHeight).coerceAtLeast(1)
        val effectiveMax = if (ratio >= 2.4f) maxOf(maxSize, 4096) else maxSize
        var sample = 1
        while (outWidth / sample > effectiveMax || outHeight / sample > effectiveMax) {
            sample *= 2
        }
        // Guard against extreme ultra-tall webtoon bitmaps overflowing GL texture limits (~16 MP)
        while ((outWidth / sample).toLong() * (outHeight / sample).toLong() > 16_000_000L) {
            sample *= 2
        }
        return sample
    }

    private fun decodeSampledBitmap(file: File, maxSize: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val options = BitmapFactory.Options().apply {
            inSampleSize = computeSampleSize(bounds.outWidth, bounds.outHeight, maxSize)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bitmap = BitmapFactory.decodeFile(file.absolutePath, options) ?: return null
        return applyExifRotation(file, bitmap)
    }

    private fun decodeSampledUri(uri: Uri, maxSize: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val options = BitmapFactory.Options().apply {
            inSampleSize = computeSampleSize(bounds.outWidth, bounds.outHeight, maxSize)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bitmap = resolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, options)
        } ?: return null
        val orientation = try {
            resolver.openInputStream(uri)?.use {
                ExifInterface(it).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL,
                )
            } ?: ExifInterface.ORIENTATION_NORMAL
        } catch (_: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }
        return rotate(bitmap, orientation)
    }

    private fun decodeImageThumbnail(uri: Uri): ImageThumb? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > THUMB_MAX || bounds.outHeight / sample > THUMB_MAX) {
            sample *= 2
        }
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = resolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, options)
        } ?: return null
        val orientation = try {
            resolver.openInputStream(uri)?.use { ExifInterface(it).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            ) } ?: ExifInterface.ORIENTATION_NORMAL
        } catch (_: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }
        val bitmap = rotate(decoded, orientation)
        val swapDims = orientation == ExifInterface.ORIENTATION_ROTATE_90 ||
            orientation == ExifInterface.ORIENTATION_ROTATE_270 ||
            orientation == ExifInterface.ORIENTATION_TRANSPOSE ||
            orientation == ExifInterface.ORIENTATION_TRANSVERSE
        val origWidth = if (swapDims) bounds.outHeight else bounds.outWidth
        val origHeight = if (swapDims) bounds.outWidth else bounds.outHeight
        return ImageThumb(bitmap, origWidth, origHeight)
    }

    private fun decodeVideoThumbnail(uri: Uri): VideoThumb? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(appContext, uri)
            val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                ?.toIntOrNull() ?: 0
            val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                ?.toIntOrNull() ?: 0
            val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                ?.toIntOrNull() ?: 0
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
            val frame = retriever.getFrameAtTime(
                1_000_000L,
                MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
            ) ?: retriever.getFrameAtTime() ?: return null
            val scaled = scaleDownOwned(frame, THUMB_MAX)
            val rotated = rotate(scaled, orientationForDegrees(rotation))
            val displayWidth = if (rotation == 90 || rotation == 270) height else width
            val displayHeight = if (rotation == 90 || rotation == 270) width else height
            VideoThumb(rotated, displayWidth, displayHeight, durationMs)
        } catch (_: Exception) {
            null
        } finally {
            retriever.release()
        }
    }

    private fun decodeImageThumbnail(file: File): ImageThumb? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > THUMB_MAX || bounds.outHeight / sample > THUMB_MAX) {
            sample *= 2
        }
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = BitmapFactory.decodeFile(file.absolutePath, options) ?: return null
        val orientation = try {
            ExifInterface(file.absolutePath).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
        } catch (_: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }
        val bitmap = rotate(decoded, orientation)
        val swapDims = orientation == ExifInterface.ORIENTATION_ROTATE_90 ||
            orientation == ExifInterface.ORIENTATION_ROTATE_270 ||
            orientation == ExifInterface.ORIENTATION_TRANSPOSE ||
            orientation == ExifInterface.ORIENTATION_TRANSVERSE
        val origWidth = if (swapDims) bounds.outHeight else bounds.outWidth
        val origHeight = if (swapDims) bounds.outWidth else bounds.outHeight
        return ImageThumb(bitmap, origWidth, origHeight)
    }

    private fun decodeVideoThumbnail(file: File): VideoThumb? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                ?.toIntOrNull() ?: 0
            val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                ?.toIntOrNull() ?: 0
            val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                ?.toIntOrNull() ?: 0
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
            val frame = retriever.getFrameAtTime(
                1_000_000L,
                MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
            ) ?: retriever.getFrameAtTime() ?: return null
            val scaled = scaleDownOwned(frame, THUMB_MAX)
            val rotated = rotate(scaled, orientationForDegrees(rotation))
            val displayWidth = if (rotation == 90 || rotation == 270) height else width
            val displayHeight = if (rotation == 90 || rotation == 270) width else height
            VideoThumb(rotated, displayWidth, displayHeight, durationMs)
        } catch (_: Exception) {
            null
        } finally {
            retriever.release()
        }
    }

    private fun readDurationMs(uri: Uri): Long? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(appContext, uri)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
        } catch (_: Exception) {
            null
        } finally {
            retriever.release()
        }
    }

    @Suppress("DEPRECATION")
    private fun webpLossyFormat(): Bitmap.CompressFormat =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Bitmap.CompressFormat.WEBP_LOSSY
        } else {
            Bitmap.CompressFormat.WEBP
        }

    /**
     * 压缩缩略图。
     *
     * WP2 5.2：**不隐式回收输入**。所有权归调用方，调用点在 `finally` 中显式释放，
     * 避免"一个分支补副本、另一个分支双回收"。
     */
    private fun compressThumbWebp(bitmap: Bitmap, quality: Int = 80): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        bitmap.compress(webpLossyFormat(), quality, out)
        return out.toByteArray()
    }

    private fun scaleDownCopy(bitmap: Bitmap, maxSize: Int): Bitmap {
        val maxDimension = maxOf(bitmap.width, bitmap.height)
        if (maxDimension <= maxSize) {
            return bitmap.copy(Bitmap.Config.ARGB_8888, false)
        }
        val scale = maxSize.toFloat() / maxDimension
        return Bitmap.createScaledBitmap(
            bitmap,
            (bitmap.width * scale).toInt().coerceAtLeast(1),
            (bitmap.height * scale).toInt().coerceAtLeast(1),
            true,
        )
    }

    /** 非破坏性缩放：不回收输入，返回值可能等于入参（无需缩放时）。 */
    private fun scaleDown(bitmap: Bitmap, maxSize: Int): Bitmap {
        val maxDimension = maxOf(bitmap.width, bitmap.height)
        if (maxDimension <= maxSize) return bitmap
        val scale = maxSize.toFloat() / maxDimension
        return Bitmap.createScaledBitmap(
            bitmap,
            (bitmap.width * scale).toInt().coerceAtLeast(1),
            (bitmap.height * scale).toInt().coerceAtLeast(1),
            true,
        )
    }

    /**
     * 消费型缩放：明确表示"入参归本函数所有"。
     * 仅在调用点已经拥有该位图、且不会再用到时使用。
     */
    private fun scaleDownOwned(bitmap: Bitmap, maxSize: Int): Bitmap {
        val scaled = scaleDown(bitmap, maxSize)
        if (scaled !== bitmap) runCatching { bitmap.recycle() }
        return scaled
    }

    private fun applyExifRotation(file: File, bitmap: Bitmap): Bitmap {
        val orientation = try {
            ExifInterface(file.absolutePath).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
        } catch (_: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }
        return rotate(bitmap, orientation)
    }

    private fun rotate(bitmap: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            else -> return bitmap
        }
        val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        if (rotated !== bitmap) bitmap.recycle()
        return rotated
    }

    private fun orientationForDegrees(degrees: Int): Int = when (degrees) {
        90 -> ExifInterface.ORIENTATION_ROTATE_90
        180 -> ExifInterface.ORIENTATION_ROTATE_180
        270 -> ExifInterface.ORIENTATION_ROTATE_270
        else -> ExifInterface.ORIENTATION_NORMAL
    }

    private fun queryString(uri: Uri, column: String): String? {
        return try {
            resolver.query(uri, arrayOf(column), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getString(0) else null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun queryLong(uri: Uri, column: String): Long? {
        return try {
            resolver.query(uri, arrayOf(column), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun mimeFromName(name: String): String {
        val extension = name.substringAfterLast('.', "").lowercase()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
            ?: if (extension in setOf("mp4", "mkv", "webm", "mov", "avi", "m4v", "3gp", "flv")) {
                "video/*"
            } else {
                "image/*"
            }
    }

    private fun sniffMediaMagic(input: InputStream): Pair<ImportMediaCategory, String>? {
        val header = ByteArray(16)
        var totalRead = 0
        while (totalRead < header.size) {
            val r = input.read(header, totalRead, header.size - totalRead)
            if (r <= 0) break
            totalRead += r
        }
        if (totalRead < 4) return null
        if (totalRead >= 6 &&
            header[0] == 0x47.toByte() && header[1] == 0x49.toByte() && header[2] == 0x46.toByte() &&
            header[3] == 0x38.toByte() && (header[4] == 0x37.toByte() || header[4] == 0x39.toByte()) &&
            header[5] == 0x61.toByte()
        ) {
            return ImportMediaCategory.IMAGE_GIF to "image/gif"
        }
        if (header[0] == 0x89.toByte() && header[1] == 0x50.toByte() &&
            header[2] == 0x4E.toByte() && header[3] == 0x47.toByte()
        ) {
            return ImportMediaCategory.IMAGE_STATIC to "image/png"
        }
        if (header[0] == 0xFF.toByte() && header[1] == 0xD8.toByte() && header[2] == 0xFF.toByte()) {
            return ImportMediaCategory.IMAGE_STATIC to "image/jpeg"
        }
        if (header[0] == 0x42.toByte() && header[1] == 0x4D.toByte()) {
            return ImportMediaCategory.IMAGE_STATIC to "image/bmp"
        }
        if (totalRead >= 12 &&
            header[0] == 'R'.code.toByte() && header[1] == 'I'.code.toByte() &&
            header[2] == 'F'.code.toByte() && header[3] == 'F'.code.toByte()
        ) {
            val tag = String(header, 8, 4, Charsets.US_ASCII)
            if (tag == "WEBP") return ImportMediaCategory.IMAGE_STATIC to "image/webp"
            if (tag == "AVI ") return ImportMediaCategory.VIDEO to "video/x-msvideo"
        }
        if (header[0] == 0x1A.toByte() && header[1] == 0x45.toByte() &&
            header[2] == 0xDF.toByte() && header[3] == 0xA3.toByte()
        ) {
            return ImportMediaCategory.VIDEO to "video/webm"
        }
        if (totalRead >= 12 &&
            header[4] == 'f'.code.toByte() && header[5] == 't'.code.toByte() &&
            header[6] == 'y'.code.toByte() && header[7] == 'p'.code.toByte()
        ) {
            val brand = String(header, 8, 4, Charsets.US_ASCII).lowercase()
            return if (brand in setOf("heic", "heix", "hevc", "hevx", "mif1", "msf1", "avif", "avis")) {
                ImportMediaCategory.IMAGE_STATIC to if (brand.startsWith("avi")) "image/avif" else "image/heif"
            } else {
                ImportMediaCategory.VIDEO to "video/mp4"
            }
        }
        return null
    }

    private data class ImageThumb(val bitmap: Bitmap, val width: Int, val height: Int)
    private data class VideoThumb(
        val bitmap: Bitmap,
        val width: Int,
        val height: Int,
        val durationMs: Long?,
    )

    private class CountingOutputStream(
        out: OutputStream,
        private val total: Long,
        private val onProgress: (Long) -> Unit,
    ) : FilterOutputStream(out) {
        private var written = 0L

        override fun write(b: Int) {
            out.write(b)
            written++
            report()
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            out.write(b, off, len)
            written += len
            report()
        }

        private fun report() {
            if (total > 0) onProgress(written.coerceAtMost(total))
        }
    }

    private class CountingInputStream(
        input: InputStream,
        private val total: Long,
        private val onProgress: (Long) -> Unit,
    ) : FilterInputStream(input) {
        private var readTotal = 0L
        val bytesRead: Long get() = readTotal

        override fun read(): Int {
            val value = super.read()
            if (value >= 0) {
                readTotal++
                report()
            }
            return value
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val read = super.read(b, off, len)
            if (read > 0) {
                readTotal += read
                report()
            }
            return read
        }

        private fun report() {
            if (total > 0) onProgress(readTotal.coerceAtMost(total))
        }
    }

    companion object {
        private const val THUMB_MAX = 448
        private const val MAX_ARCHIVE_PNG_PIXELS = 36_000_000L
        private const val STAGE_LIGHT = 1
        private const val STAGE_SIGLIP = 2
        private const val STAGE_JTP = 4
        private const val STAGE_SIGLIP_ATTEMPTED = 8
        private const val STAGE_JTP_ATTEMPTED = 16
        private const val STAGE_DINO = 32
        private const val STAGE_DINO_ATTEMPTED = 64
        private const val MIGRATION_SUFFIX = ".v3tmp"
        private const val TAG_INACTIVITY_TIMEOUT_MS = 120_000L
        private const val TAG_MAX_ITEM_TIMEOUT_MS = 15 * 60_000L
        internal const val MAX_CONSECUTIVE_FAILURES = 8

        /** SQLite 单条语句的绑定变量上限是 999，按 500 分批查 id 集合。 */
        const val DUPLICATE_VISUAL_NEAR_MIN_PERCENT = 99
        private const val SQL_ID_CHUNK = 500
        private val STAGE1_AUX_TAGS = setOf(
            "高画质",
            "精选画质",
            "含对话/文字",
            "双人特写",
            "多人脸",
            "动图/GIF",
            "竖图",
            "横图",
        )
        private val MAGIC_V3 = byteArrayOf(0x50, 0x54, 0x47, 0x33) // PTG3
        private val SEMANTIC_PARTICLE_RE = Regex(
            "(戴着|穿着|拿着|有着|背着|骑着|抱着|牵着|坐在|躺在|站在|里面|上面的|下面的|" +
                "戴|穿|拿|有|背|骑|抱|牵|坐|的|地|得|着|了|和|与|跟|及|" +
                "一个|一只|一张|一名|几位|作品|图片|照片|插画|漫画|视频|[\\s,，。、!?！？/|+]+)",
        )
    }
}
