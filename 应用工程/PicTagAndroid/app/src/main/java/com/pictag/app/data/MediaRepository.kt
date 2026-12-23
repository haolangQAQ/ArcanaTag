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
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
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
import org.json.JSONArray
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

    class TempFile(private val file: File) : PlaybackVideoSource() {
        private val reader = FileInputStream(file)
        val descriptor get() = reader.fd
        val length get() = reader.channel.size()

        override fun close() {
            runCatching { reader.close() }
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

enum class SearchTier { EXACT, NARROWER, SEMANTIC }

data class SearchCursor(val tier: SearchTier, val score: Float, val mediaId: Long, val matchMs: Long? = null) {
    companion object {
        val order = compareBy<SearchCursor> { it.tier }.thenByDescending { it.score }.thenBy { it.mediaId }
    }
}

data class SemanticSearchHit(
    val item: MediaItem,
    val score: Float,
    val tier: SearchTier = SearchTier.SEMANTIC,
)

/** 语义检索实际走了哪条链路（WP5 8.1）。 */
enum class SemanticSearchMode {
    /** 图像/文本向量同空间，语义排序真实有效。 */
    FULL,

    /** 图像 768 维 vs 文本 512 维：向量不兼容，已显式降级为标签搜索。 */
    LEXICAL_ONLY_INCOMPATIBLE,

    /** 文本塔不可用（模型未加载/分词失败）：只能标签搜索。 */
    LEXICAL_ONLY_NO_TEXT_TOWER,

    LEXICAL_ONLY_TAGS,
    /** 空查询。 */
    LEXICAL_ONLY_NO_QUERY,
    ;

    val semanticActive: Boolean get() = this == FULL
}

data class SemanticSearchOutcome(
    val hits: List<SemanticSearchHit>,
    val mode: SemanticSearchMode,
    val next: SearchCursor? = null,
    val exactCount: Int = 0,
    val narrowerCount: Int = 0,
    val semanticCount: Int = 0,
    val missingVectors: Int? = null,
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
    val suggestions: List<String> = emptyList(),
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
    val remainingCandidates: List<SeriesClusterCandidate>? = null,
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
    internal val importTaggingJournal = ImportTaggingJournal(appContext, crypto)

    internal val tagJobs = database.tagJobDao()

    internal fun tagJob(
        id: String,
        options: TaggingOptions,
        mode: String,
        retryFailed: Boolean = false,
        includeBackfill: Boolean = false,
    ) = TagJobRow(id, mode, importTaggingJournal.encodeForDatabase(options), retryFailed, includeBackfill)

    /** 只固定输入边界，等前台服务确认后再分页生成全库清单。显式选择在此事务内固化。 */
    internal suspend fun createManualTagJob(
        id: String,
        mode: String,
        options: TaggingOptions,
        targetIds: Set<Long>? = null,
        retryFailed: Boolean = false,
        includeBackfill: Boolean = false,
    ): TagJobRow = database.withTransaction {
        require((mode == "repair") == options.repairSubjectsOnly)
        require(!options.repairSubjectsOnly || (!includeBackfill && !retryFailed))
        val upperId = if (targetIds == null) mediaDao.lastMediaId() else null
        val optionsBytes = importTaggingJournal.encodeForDatabase(options, upperId)
        val job = TagJobRow(id, mode, optionsBytes, retryFailed, includeBackfill, producerClosed = targetIds != null)
        check(tagJobs.insert(job) != -1L)
        if (mode == "retag" && options.clearBeforeRetag) {
            // Same transaction as job creation: commit the clear first, then page/enqueue.
            clearTagsForRetag(targetIds?.toList(), options.clearManualTags)
        }
        if (targetIds != null) {
            for (ids in targetIds.chunked(200)) {
                if (mode == "retag") mediaDao.queueRetagging(ids)
                val candidates = if (includeBackfill || options.repairSubjectsOnly) mediaDao.activeMediaByIds(ids).filter { it.tagStatus == "done" }
                    else mediaDao.pendingTaggingByIds(ids, retryFailed)
                enqueueTagJobItems(id, candidates)
            }
        }
        job
    }

    internal suspend fun completeManualTagJob(
        job: TagJobRow,
        options: TaggingOptions,
        beforePage: suspend () -> Unit = {},
    ): Int {
        if (job.producerClosed) return tagJobs.count(job.id)
        val upperId = importTaggingJournal.upperMediaId(job.options)
        if (job.includeBackfill) autoTagger.configure(options)
        var cursor = tagJobs.lastQueuedId(job.id)
        while (cursor < upperId) {
            beforePage()
            val lastId = database.withTransaction {
                val page = when {
                    job.includeBackfill -> mediaDao.missingFeaturesPage(
                        cursor, upperId, VisualSpace.engines(autoTagger.visualEngineId), options.enableFurryJtp,
                    )
                    job.mode == "retag" -> mediaDao.retagPage(cursor, upperId)
                    job.mode == "repair" -> mediaDao.subjectRepairPage(cursor, upperId)
                    else -> mediaDao.pendingPage(cursor, upperId, job.retryFailed)
                }
                if (page.isEmpty()) return@withTransaction null
                if (job.mode == "retag") mediaDao.queueRetagging(page.map { it.id })
                enqueueTagJobItems(job.id, page)
                page.last().id
            } ?: break
            cursor = lastId
        }
        tagJobs.closeProducer(job.id)
        return tagJobs.count(job.id)
    }

    /**
     * hotfix.15: explicit "clear then retag" mode (diagnostic report §3.4).
     *
     * Runs inside the retag job-creation transaction, before any page is queued.
     * - Cleared: tagsJson / tagsUpdatedAt / taggedAt / tagStatus, auto `media_tag` rows,
     *   auto `media_concept` rows, isR18 / needsReview / lowConfidenceTagsJson, modelR18 /
     *   ratingReview / ratingEditedAt, and the tag-mapping sparse head (`wdJtpSparse` + JTP bits).
     * - Kept: embeddings / scene vectors / blockHash, video checkpoints
     *   (`sampledMsJson` / `timedTagsJson`), and — unless [includeManual] — manual tags,
     *   manual concepts, `suppressedTagsJson` and `manualR18`.
     */
    private suspend fun clearTagsForRetag(targetIds: List<Long>?, includeManual: Boolean) {
        val concepts = database.mediaConceptDao()
        if (targetIds == null) {
            mediaDao.clearAutoTaggingAll(includeManual)
            if (includeManual) mediaDao.deleteAllActiveMediaTags() else mediaDao.deleteAllActiveAutoMediaTags()
            if (includeManual) concepts.deleteAllActive() else concepts.deleteAllActiveAuto()
            mediaDao.invalidateActiveSparseHeads()
            return
        }
        for (chunk in targetIds.distinct().chunked(SQL_ID_CHUNK)) {
            mediaDao.clearAutoTaggingSelected(chunk, includeManual)
            if (includeManual) mediaDao.deleteMediaTags(chunk) else mediaDao.deleteSelectedAutoMediaTags(chunk)
            if (includeManual) concepts.deleteSelected(chunk) else concepts.deleteSelectedAuto(chunk)
            mediaDao.invalidateSelectedSparseHeads(chunk)
        }
    }

    private suspend fun pendingTagTargets(targetIds: Set<Long>?, retryFailed: Boolean): List<MediaEntity> =
        if (targetIds == null) mediaDao.pendingTagging(retryFailed)
        else targetIds.chunked(SQL_ID_CHUNK)
            .flatMap { mediaDao.pendingTaggingByIds(it, retryFailed) }
            .distinctBy { it.id }.sortedWith(compareBy({ it.importedAt }, { it.id }))

    private suspend fun enqueueTagJobItems(jobId: String, items: List<MediaEntity>) {
        tagJobs.enqueue(items.map { TagJobItemRow(jobId, it.id, it.tagJobRevision()) })
    }

    internal suspend fun importLegacyTagJobs() {
        for (saved in importTaggingJournal.pending()) {
            val job = tagJob(saved.token, saved.options, "import").copy(producerClosed = true, paused = saved.paused)
            for (batch in saved.batches) {
                database.withTransaction {
                    tagJobs.insert(job)
                    val ids = batch.ids.distinct()
                    val rows = ids.map { id ->
                        val source = mediaDao.get(id)
                        if (source == null) TagJobItemRow(job.id, id, "", state = "skipped")
                        else TagJobItemRow(job.id, id, source.tagJobRevision())
                    }
                    tagJobs.enqueue(rows)
                    check(tagJobs.count(job.id) >= ids.size)
                }
                importTaggingJournal.acknowledge(saved.token, batch)
            }
        }
    }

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
    private val analysisThumbLoads = Semaphore(1)
    private data class ThumbRequest(val deferred: Deferred<Bitmap?>, var readers: Int)
    private val thumbRequests = HashMap<String, ThumbRequest>()
    private val fullImageLoads = Semaphore(2)
    private val migrationMutex = Mutex()

    /**
     * 原始检测缓存（不含相册/忽略等 UI 投影状态）。
     *
     * 键只包含真正参与检测的输入版本：媒体成员、标签版本、特征版本、检测算法版本。
     */
    private val seriesScanMutex = Mutex()
    private val seriesRepairMutex = Mutex()
    private val seriesAnalysis = database.seriesAnalysisDao()
    private val seriesObservers = java.util.concurrent.CopyOnWriteArrayList<(SeriesScanProgress) -> Unit>()
    private var seriesTask: Deferred<List<SeriesClusterCandidate>>? = null



    fun invalidateSeriesCache() = Unit

    private fun invalidateAiCaches() {
        invalidateSeriesCache()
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
        if (session != null) return TaggingSessionController.awaitUnpaused(session)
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

    private val tagDictionary by lazy {
        val catalog = TagCatalog.load(appContext)
        ConceptDictionary.load(appContext, catalog)
    }

    internal suspend fun backfillConcepts() = withContext(Dispatchers.IO) {
        val concepts = database.mediaConceptDao()
        var cursor = 0L
        while (true) {
            val ids = concepts.unindexed(cursor)
            if (ids.isEmpty()) break
            val dictionary = tagDictionary
            database.withTransaction {
                val indexed = concepts.tags(ids)
                val existing = concepts.alreadyIndexed(ids).toHashSet()
                val rows = dictionary.conceptRows(indexed.filterNot { it.mediaId in existing })
                if (rows.isNotEmpty()) concepts.write(rows)
            }
            cursor = ids.last()
            kotlinx.coroutines.yield()
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private fun <T> Flow<T>.refreshOnAliasEdit(filter: MediaFilterState): Flow<T> {
        if (filter.query.isBlank() && filter.selectedTags.isEmpty() && filter.excludedTags.isEmpty()) return this
        return ConceptDictionary.changes.flatMapLatest { this@refreshOnAliasEdit }
    }

    private fun withConceptQuery(filter: MediaFilterState): MediaFilterState {
        if (filter.query.isBlank() && filter.selectedTags.isEmpty() && filter.excludedTags.isEmpty()) return filter
        val tags = (filter.selectedTags + filter.excludedTags).map(String::trim).distinct()
        val tagTerms = tags.mapNotNull { label -> tagDictionary.searchTerm(label)?.let { label to tagDictionary.expand(it) } }.toMap()
        return filter.copy(
            queryTerms = if (filter.query.isBlank()) emptyList() else tagDictionary.parse(filter.query),
            tagTerms = tagTerms,
            collapseClusterStacks = false,
        )
    }

    private val MediaFilterState.ranked: Boolean
        get() = query.isNotBlank() || selectedTags.size == 1

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private fun rankings(filter: MediaFilterState) = kotlinx.coroutines.flow.flow {
        emitAll(search.observe(filter))
    }.flowOn(Dispatchers.IO)

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private fun <T : Any> rankedPages(
        filter: MediaFilterState, id: (T) -> Long, load: suspend (List<Long>) -> List<T>,
    ): Flow<PagingData<T>> = rankings(filter).flatMapLatest { result ->
        Pager(PagingConfig(pageSize = 60, prefetchDistance = 20, initialLoadSize = 60)) {
            RankedPagingSource(result.rows, load, id)
        }.flow
    }

    fun pagedGrid(filter: MediaFilterState): Flow<PagingData<GalleryGridRow>> =
        if (filter.ranked) rankedPages(filter, GalleryGridRow::id) { ids ->
            mediaDao.rankedGridRows(MediaQueryBuilder.rankedRows(ids))
        } else Pager(
        config = PagingConfig(pageSize = 60, prefetchDistance = 20, initialLoadSize = 60, enablePlaceholders = true),
        pagingSourceFactory = {
            val normalized = withConceptQuery(filter)
            val query = MediaQueryBuilder.buildGridQuery(normalized)
            when {
                filter.sortBy == "aesthetic" -> mediaDao.pagedGridByAesthetic(query)
                filter.collapseClusterStacks || filter.query.isNotBlank() || filter.selectedTags.isNotEmpty() ||
                    filter.excludedTags.isNotEmpty() || filter.tagCountMode != "all" -> mediaDao.pagedGridWithIndex(query)
                else -> mediaDao.pagedGrid(query)
            }
        },
    ).flow.flowOn(Dispatchers.IO).refreshOnAliasEdit(filter)

    fun pagedMedia(filter: MediaFilterState): Flow<PagingData<MediaEntity>> =
        if (filter.ranked) rankedPages(filter, MediaEntity::id, mediaDao::activeMediaByIds)
        else Pager(
        config = PagingConfig(
            pageSize = 60,
            prefetchDistance = 30,
            initialLoadSize = 120,
            enablePlaceholders = true,
        ),
        pagingSourceFactory = {
            mediaDao.pagedFiltered(MediaQueryBuilder.buildPagedQuery(withConceptQuery(filter)))
        },
    ).flow.flowOn(Dispatchers.IO).refreshOnAliasEdit(filter)

    fun observeFilteredCount(filter: MediaFilterState): Flow<Int> =
        if (filter.ranked) rankings(filter).map { it.rows.size }
        else kotlinx.coroutines.flow.flow {
            emitAll(mediaDao.observeFilteredCount(MediaQueryBuilder.buildCountQuery(withConceptQuery(filter))))
        }.flowOn(Dispatchers.IO).refreshOnAliasEdit(filter)

    fun observeFilteredPreview(filter: MediaFilterState, limit: Int = 4): Flow<List<MediaEntity>> =
        if (filter.ranked) rankings(filter).map { rank ->
            val ids = rank.rows.take(limit.coerceIn(1, 500)).map { it.mediaId }
            val rows = if (ids.isEmpty()) emptyMap() else mediaDao.activeMediaByIds(ids).associateBy { it.id }
            ids.mapNotNull(rows::get)
        } else kotlinx.coroutines.flow.flow {
            emitAll(mediaDao.observeFilteredPreview(MediaQueryBuilder.buildPreviewQuery(withConceptQuery(filter), limit)))
        }.flowOn(Dispatchers.IO).refreshOnAliasEdit(filter)

    suspend fun filteredIds(filter: MediaFilterState): List<Long> = withContext(Dispatchers.IO) {
        if (filter.ranked) search.ranking(filter).rows.map { it.mediaId }
        else mediaDao.filteredIds(MediaQueryBuilder.buildIdsQuery(withConceptQuery(filter)))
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
    internal suspend fun importUris(
        uris: List<Uri>,
        options: TaggingOptions = TaggingOptions(),
        isPaused: () -> Boolean = { false },
        onBatchImported: (List<Long>) -> Unit = {},
        shouldImport: suspend (Uri, String) -> Boolean = { _, _ -> true },
        taggingJob: TagJobRow? = null,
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
                            val newId = commitImportedMedia(outcome, removeSource, taggingJob)
                            imported++
                            successUris += uri
                            importedIds += newId
                            pendingTagBatch += newId
                            if (pendingTagBatch.size >= ImportCoordinator.TAGGING_BATCH_SIZE) drainBatch()
                            if (removeSource) safeToDeleteUris += uri
                        }
                        is ImportOneOutcome.RestoredFromTrash -> {
                            database.withTransaction {
                                mediaDao.restoreFromTrash(listOf(outcome.mediaId))
                                if (outcome.needsTagging && taggingJob != null) {
                                    mediaDao.get(outcome.mediaId)?.let { enqueueTagJobItems(taggingJob.id, listOf(it)) }
                                }
                            }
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

    private suspend fun commitImportedMedia(
        outcome: ImportOneOutcome.Inserted,
        verifyBeforeDeleting: Boolean,
        taggingJob: TagJobRow?,
    ): Long {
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
                    val insertedId = if (previous == null || previous.trashedAt == 0L) {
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
                    if (taggingJob != null) {
                        val inserted = checkNotNull(mediaDao.get(insertedId))
                        enqueueTagJobItems(taggingJob.id, listOf(inserted))
                    }
                    insertedId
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
    suspend fun loadThumbnail(entity: MediaEntity, targetPx: Int = 0): Bitmap? {
        val name = entity.encryptedThumbName ?: return null
        val key = thumbCacheKey(name, targetPx)
        thumbCache.get(key)?.let { return it }
        val request = synchronized(thumbRequests) {
            thumbRequests[key]?.also { it.readers++ } ?: ThumbRequest(
                TaggingSessionController.scope.async(Dispatchers.IO) { decodeThumbnail(name, key, targetPx) },
                readers = 1,
            ).also { thumbRequests[key] = it }
        }
        return try {
            request.deferred.await()
        } finally {
            synchronized(thumbRequests) {
                request.readers--
                if (request.readers == 0 && thumbRequests[key] === request) {
                    thumbRequests.remove(key)
                    request.deferred.cancel()
                }
            }
        }
    }

    private suspend fun decodeThumbnail(name: String, key: String, targetPx: Int): Bitmap? =
            thumbLoads.withPermit {
                thumbCache.get(key)?.let { return@withPermit it }
                val file = File(thumbDir, name)
                if (!file.exists()) return@withPermit null
                try {
                    currentCoroutineContext().ensureActive()
                    val bytes = crypto.decryptBytes(file.readBytes())
                    currentCoroutineContext().ensureActive()
                    val opts = BitmapFactory.Options().apply {
                        inSampleSize = thumbSampleSize(targetPx)
                        inPreferredConfig = Bitmap.Config.ARGB_8888
                        inScaled = false
                        inTempStorage = ByteArray(16 * 1024)
                    }
                    val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                    if (bitmap != null) thumbCache.put(key, bitmap)
                    bitmap
                } catch (e: CancellationException) {
                    throw e
                } catch (_: OutOfMemoryError) {
                    // 一张异常大的图不该把整个图库拖垮：清空缓存让系统回收后继续。
                    thumbCache.evictAll()
                    null
                } catch (_: Exception) {
                    null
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

    /** Owned bitmap for background analysis. Callers recycle it after extracting features. */
    private suspend fun loadAnalysisThumbnail(entity: MediaEntity, maxSize: Int = 192): Bitmap? {
        val name = entity.encryptedThumbName ?: return null
        return analysisThumbLoads.withPermit {
            currentCoroutineContext().ensureActive()
            try {
                val bytes = crypto.decryptBytes(File(thumbDir, name).readBytes())
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withPermit null
                currentCoroutineContext().ensureActive()
                val options = BitmapFactory.Options().apply {
                    inSampleSize = computeSampleSize(bounds.outWidth, bounds.outHeight, maxSize, false)
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                    inScaled = false
                }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.let { scaleDownOwned(it, maxSize) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }
    }

    internal suspend fun loadSeriesAnalysisImage(entity: MediaEntity): Bitmap? = withContext(Dispatchers.IO) {
        val shortSide = minOf(entity.width, entity.height).coerceAtLeast(1)
        val longSide = maxOf(entity.width, entity.height)
        val maxSize = if (longSide / shortSide.toFloat() >= 2.4f) THUMB_MAX else 192
        loadAnalysisThumbnail(entity, maxSize)?.let { return@withContext it }
        try {
            val bitmap = if (entity.isExternalLink) {
                decodeSampledUri(Uri.parse(entity.sourceUri), maxSize, preserveTallDetail = false)
            } else {
                val context = currentCoroutineContext()
                val temp = copyOrDecryptToTemp(entity) { context.ensureActive() }
                try {
                    context.ensureActive()
                    decodeSampledBitmap(temp, maxSize, preserveTallDetail = false)
                } finally {
                    temp.delete()
                }
            }
            bitmap?.let { scaleDownOwned(it, maxSize) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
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
    ): PlaybackVideoSource? {
        if (entity.isExternalLink) {
            val uri = runCatching { Uri.parse(entity.sourceUri) }.getOrNull() ?: return null
            val readable = withContext(Dispatchers.IO) {
                runCatching { resolver.openAssetFileDescriptor(uri, "r")?.use { true } ?: false }
                    .getOrDefault(false)
            }
            if (!readable) return null
            onProgress(1f)
            return PlaybackVideoSource.ExternalUri(uri)
        }
        val source = File(mediaDir, entity.encryptedName)
        val legacy = withContext(Dispatchers.IO) {
            if (source.isFile) crypto.isLegacy(source) else null
        } ?: return null
        if (!legacy) {
            onProgress(1f)
            return PlaybackVideoSource.StreamingPtG3(source, crypto)
        }
        return openVideoDescriptor(entity, onProgress)
    }

    /** An independent seekable handle for extractors that reject MediaDataSource. */
    suspend fun openVideoDescriptor(
        entity: MediaEntity,
        onProgress: (Float) -> Unit = {},
    ): PlaybackVideoSource.TempFile? {
        if (entity.isExternalLink) return null
        var opened: PlaybackVideoSource.TempFile? = null
        try {
            withContext(Dispatchers.IO) {
                val source = File(mediaDir, entity.encryptedName)
                if (!source.isFile) return@withContext
                val temp = File.createTempFile("video_${entity.id}.", ".tmp", appContext.cacheDir)
                try {
                    temp.outputStream().use { output ->
                        val handle = PlaybackVideoSource.TempFile(temp)
                        opened = handle
                        // Android keeps both handles valid after unlink. A process exit also frees the data.
                        temp.delete()
                        val job = currentCoroutineContext()
                        val size = source.length().coerceAtLeast(1)
                        var lastUpdate = 0L
                        source.inputStream().use { input ->
                            crypto.decrypt(input, output) { read ->
                                job.ensureActive()
                                val now = SystemClock.elapsedRealtime()
                                if (now - lastUpdate >= 200) {
                                    onProgress((read.toFloat() / size).coerceIn(0f, 1f))
                                    lastUpdate = now
                                }
                            }
                        }
                        check(handle.length > 0L) { "视频内容为空" }
                        onProgress(1f)
                    }
                } finally {
                    temp.delete()
                }
            }
            return opened
        } catch (failure: Throwable) {
            opened?.close()
            throw failure
        }
    }

    suspend fun remuxSilentShortVideoForPlayback(entity: MediaEntity): PlaybackVideoSource.TempFile? {
        if (entity.isExternalLink || !ShortVideoRemuxPolicy.acceptsSource(entity.sizeBytes, entity.durationMs)) {
            return null
        }
        var opened: PlaybackVideoSource.TempFile? = null
        return try {
            withContext(Dispatchers.IO) {
                val coroutine = currentCoroutineContext()
                val original = openVideoDescriptor(entity) ?: return@withContext null
                original.use { input ->
                    if (input.length !in 1..ShortVideoRemuxPolicy.MAX_BYTES) return@withContext null
                    val temp = File.createTempFile("compat_video_", ".tmp", appContext.cacheDir)
                    try {
                        java.io.RandomAccessFile(temp, "rw").use { writer ->
                            opened = PlaybackVideoSource.TempFile(temp)
                            // Never write a clear MP4 to a named cache entry. The two descriptors
                            // hold the unlinked inode until the player and writer are closed.
                            check(temp.delete()) { "Cannot unlink the playback descriptor" }
                            remuxSilentAvcPlayback(input.descriptor, input.length, writer.fd) {
                                coroutine.ensureActive()
                            }
                        }
                        check((opened?.length ?: 0L) > 0L) { "Empty compatibility output" }
                        AppLogger.i("VideoPlayback", "silent_avc_remux_ready")
                        opened
                    } finally {
                        if (temp.exists()) temp.delete()
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            opened?.close()
            throw cancelled
        } catch (error: Exception) {
            opened?.close()
            AppLogger.w("VideoPlayback", "silent_avc_remux_failed type=${error.javaClass.simpleName}")
            null
        }
    }

    suspend fun prepareVideo(
        entity: MediaEntity,
        onProgress: (Float) -> Unit = {},
    ): File? {
        var temp: File? = null
        try {
            return withContext(Dispatchers.IO) {
                val source = File(mediaDir, entity.encryptedName)
                if (!source.isFile || entity.isExternalLink) return@withContext null
                val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(entity.mimeType)
                    ?.takeIf { it.isNotBlank() } ?: "mp4"
                val output = File.createTempFile("video_${entity.id}.", ".$extension", appContext.cacheDir)
                temp = output
                decryptFile(source, output, onProgress)
                output
            }
        } catch (failure: Throwable) {
            temp?.delete()
            if (failure is CancellationException || failure !is Exception) throw failure
            return null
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

    suspend fun resetRating(mediaId: Long) = mediaDao.resetRating(mediaId, System.currentTimeMillis())

    /** Clear only automatic R18 results; manual rating, tags, suppressed words stay untouched. */
    suspend fun resetAutoRating() = withContext(Dispatchers.IO) {
        mediaDao.resetAutoRating(System.currentTimeMillis())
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
        val concepts = database.mediaConceptDao()
        val rows = tagDictionary.conceptRows(refs, concepts.read(id))
        concepts.delete(id)
        if (rows.isNotEmpty()) concepts.write(rows)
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
        val concepts = mediaDao.allConcepts().groupBy { it.mediaId }
        val manual = mediaDao.allMediaTags().filter { it.source == "manual" }.groupBy { it.mediaId }
        val arr = org.json.JSONArray()
        for (e in list) {
            val o = org.json.JSONObject()
            o.put("name", e.displayName)
            o.put("hash", e.contentHash)
            o.put("r18", e.isR18)
            e.manualR18?.let { o.put("manualR18", it) }
            e.modelR18?.let { o.put("modelR18", it) }
            o.put("ratingEditedAt", e.ratingEditedAt)
            o.put("ratingReview", e.ratingReview)
            o.put("ratingStale", e.ratingStale)
            o.put("conceptVersion", 1)
            o.put("concepts", concepts[e.id].orEmpty().toConceptJson())
            o.put("sampledMs", JSONArray(e.sampledMsJson))
            o.put("timedTags", JSONArray(e.timedTagsJson))
            o.put("manualTags", JSONArray(manual[e.id].orEmpty().map { it.tag }))
            o.put("suppressedTags", JSONArray(e.suppressedTagList()))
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
        val scores = activeIds.chunked(SQL_ID_CHUNK).flatMap { mediaDao.aestheticScores(it) }
            .associate { it.mediaId to it.aestheticScore }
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

    private val selectedVisualEngine = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    private val search by lazy { GallerySearch(database, autoTagger, tagDictionary, ::withConceptQuery, selectedVisualEngine) }
    fun selectSearchEngine(id: String): String = VisualSpace.selected(id).also { selectedVisualEngine.value = it }

    /** Rank exact and narrower hits before compatible whole-image or video scene matches. */
    suspend fun semanticSearch(
        query: String,
        baseFilter: MediaFilterState,
        limit: Int = 60,
        includeExact: Boolean = true,
        after: SearchCursor? = null,
    ): SemanticSearchOutcome = withContext(Dispatchers.IO) {
        search.semanticSearch(selectedVisualEngine.value ?: autoTagger.visualEngineId, query, baseFilter, limit, includeExact, after)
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
    suspend fun removeIgnoredGroups(signatures: Set<String>) = withContext(Dispatchers.IO) {
        database.withTransaction {
            signatures.chunked(100).forEach { albumDao.deleteSeriesGroups(it) }
        }
    }

    suspend fun createAlbumsBatch(
        requests: List<BatchAlbumCreateRequest>,
        ignoredSeriesSignatures: Set<String>? = null,
        onProgress: (Int) -> Unit = {},
    ): BatchAlbumCreateResult = withContext(Dispatchers.IO) {
        if (requests.isEmpty()) return@withContext BatchAlbumCreateResult(emptySet(), emptyList())
        val lastDetection = if (ignoredSeriesSignatures != null) seriesAnalysis.published()?.let { readPublishedSeries(it) } else null
        val completedSigs = LinkedHashSet<String>()
        val touchedAlbumIds = ArrayList<Long>(requests.size)

        database.withTransaction {
            val now = System.currentTimeMillis()
            val existingAlbums = albumDao.allAlbumsOnce()
            val existingById = existingAlbums.associateBy { it.id }
            val usedNames = existingAlbums.mapTo(HashSet()) { it.name.trim().lowercase() }

            val available = requests.flatMap { it.orderedIds }.distinct().chunked(SQL_ID_CHUNK)
                .flatMap { mediaDao.activeMediaByIds(it) }.mapTo(HashSet()) { it.id }
            val stored = albumDao.allSeriesGroupsOnce().associateBy { it.signature }
            val remove = ArrayList<String>()
            requests.forEachIndexed { reqIndex, req ->
                val rawName = req.name.trim()
                if (reqIndex % 8 == 0) onProgress(reqIndex)
                if (rawName.isEmpty() || req.orderedIds.isEmpty() || req.signature in completedSigs ||
                    !available.containsAll(req.orderedIds) ||
                    (req.targetExistingAlbumId != null && req.targetExistingAlbumId !in existingById)
                ) return@forEachIndexed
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

                req.orderedIds.chunked(SQL_ID_CHUNK).forEachIndexed { block, ids ->
                    albumDao.linkBatch(ids.mapIndexed { idx, mediaId ->
                        AlbumMediaCrossRef(albumId, mediaId, addedAt = baseTs + block * SQL_ID_CHUNK + idx)
                    })
                    mediaDao.touchCollectionsUpdatedAt(ids, baseTs)
                }
                val saved = stored[req.signature]
                if (saved != null && req.orderedIds.toSet().containsAll(
                        saved.memberIds.split(',').mapNotNull(String::toLongOrNull),
                    )
                ) {
                    remove += req.signature
                }
                completedSigs += req.signature
                touchedAlbumIds += albumId
            }
            remove.chunked(100).forEach { albumDao.deleteSeriesGroups(it) }
        }
        onProgress(requests.size)

        val distinctAlbumIds = touchedAlbumIds.distinct()
        invalidateSeriesCache()
        AppLogger.i(
            "SeriesBatch",
            "batch created groups=${completedSigs.size} albums=${distinctAlbumIds.size}",
        )
        BatchAlbumCreateResult(
            completedSignatures = completedSigs,
            createdAlbumIds = distinctAlbumIds,
            remainingCandidates = try {
                lastDetection?.let { projectAndSaveSeries(it, ignoredSeriesSignatures.orEmpty()) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                AppLogger.e("SeriesBatch", "分组已保存，列表更新失败", failure)
                null
            },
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
        seriesObservers.add(onProgress)
        val raw = try {
            val task = synchronized(this@MediaRepository) {
                seriesTask?.takeUnless { it.isCompleted } ?: TaggingSessionController.scope.async(Dispatchers.IO) {
                    scanSeriesRaw(forceRefresh) { progress -> seriesObservers.forEach { it(progress) } }
                }.also { seriesTask = it }
            }
            task.await()
        } finally {
            seriesObservers.remove(onProgress)
        }
        onProgress(SeriesScanProgress(0.96f, "正在整理分组结果…"))
        val projected = projectAndSaveSeries(raw, ignoredSignatures)
        onProgress(SeriesScanProgress(1f, "扫描完成"))
        projected
    }

    /** Restore even an empty publication. Only changed inputs or an explicit full scan need the detector. */
    suspend fun openSeriesOrganizer(
        ignoredSignatures: Set<String>,
        forceRefresh: Boolean,
        onRestored: (List<SeriesClusterCandidate>) -> Unit,
        onProgress: (SeriesScanProgress) -> Unit,
    ): List<SeriesClusterCandidate> = withContext(Dispatchers.IO) {
        if (!forceRefresh) {
            val snapshot = seriesAnalysis.published()
            if (snapshot != null) {
                val previous = albumDao.allSeriesGroupsOnce()
                val cached = projectSeriesCandidates(readPublishedSeries(snapshot), ignoredSignatures, previous)
                onRestored(cached)
                if (snapshot.stamp == "${SeriesClusterDetector.DETECTOR_VERSION}:${seriesFingerprint()}") {
                    persistSeriesProjection(cached, previous)
                    return@withContext cached
                }
            } else {
                val legacy = loadPublishedSeries(ignoredSignatures)
                if (legacy.isNotEmpty()) onRestored(legacy)
            }
        }
        scanSeriesClusters(ignoredSignatures, forceRefresh, onProgress)
    }

    suspend fun loadPublishedSeries(ignoredSignatures: Set<String>): List<SeriesClusterCandidate> =
        withContext(Dispatchers.IO) {
            val snapshot = seriesAnalysis.published()
            val previous = albumDao.allSeriesGroupsOnce()
            val raw = if (snapshot != null) {
                readPublishedSeries(snapshot)
            } else {
                val ids = previous.flatMap { it.memberIds.split(',') }.mapNotNull(String::toLongOrNull).distinct()
                val media = ids.chunked(SQL_ID_CHUNK).flatMap { mediaDao.activeSeriesMembers(it) }.associateBy { it.id }
                previous.mapNotNull { row ->
                    val kind = SeriesClusterKind.entries.firstOrNull { it.name == row.clusterKind } ?: return@mapNotNull null
                    val members = row.memberIds.split(',').mapNotNull { media[it.toLongOrNull()] }
                    if (members.size < 2) {
                        return@mapNotNull null
                    }
                    SeriesClusterCandidate(row.signature, kind, row.suggestedName, "上次结果，正在复核", members)
                }
            }
            projectSeriesCandidates(raw, ignoredSignatures, previous)
        }

    private suspend fun readPublishedSeries(snapshot: SeriesSnapshotRow): List<SeriesClusterCandidate> {
        val groups = JSONArray(snapshot.groups)
        val ids = SeriesAnalysisCodec.ids(groups)
        val media = ids.chunked(SQL_ID_CHUNK).flatMap { mediaDao.activeSeriesMembers(it) }.associateBy { it.id }
        return SeriesAnalysisCodec.decode(groups, media)
    }

    private suspend fun seriesFingerprint(): String {
        val digest = MessageDigest.getInstance("SHA-256")
        var cursor = 0L
        while (true) {
            val revisions = mediaDao.seriesRevisions(cursor)
            if (revisions.isEmpty()) break
            for (row in revisions) {
                digest.update(row.toByteArray())
                digest.update(0.toByte())
            }
            cursor = revisions.last().substringBefore(':').toLong()
        }
        return digest.digest().toHex()
    }

    private suspend fun scanSeriesRaw(
        forceRefresh: Boolean,
        onProgress: (SeriesScanProgress) -> Unit,
    ): List<SeriesClusterCandidate> {
        onProgress(SeriesScanProgress(0.08f, "正在读取图库索引…"))
        return seriesScanMutex.withLock {
            var fingerprint = seriesFingerprint()
            var publication = "${SeriesClusterDetector.DETECTOR_VERSION}:$fingerprint"
            if (!forceRefresh) {
                val saved = seriesAnalysis.published()
                if (saved?.stamp == publication) return@withLock readPublishedSeries(saved)
            } else {
                seriesAnalysis.reset()
                seriesAnalysis.clearFeatures()
            }
            // Include the former separate near-match pass before publishing the snapshot.
            val near = scanVisualNearGroups(includeFineDiff = true, onProgress = { done, total ->
                onProgress(SeriesScanProgress(0.08f + 0.06f * done / total.coerceAtLeast(1), "正在比对相近构图…", done, total))
            })
            val check = near.asSequence().flatMap { it.items.asSequence() }.distinctBy { it.id }
                .filter { !isCurrentPixelEvidence(it) && it.pixelHashStatus != PixelHashStatus.UNSUPPORTED &&
                    !it.contentHash.isNullOrBlank() }.toList()
            val workContext = currentCoroutineContext()
            check.forEachIndexed { index, item ->
                workContext.ensureActive()
                if (index % 8 == 0) onProgress(SeriesScanProgress(0.14f + 0.03f * index / check.size,
                    "正在分离像素完全相同的图片…", index, check.size))
                val result = computeExactPixelEvidence(item) { workContext.ensureActive() }
                if (result is PixelHash.Result.Ok) {
                    mediaDao.setPixelHash(item.id, result.hash, PixelHash.ALGORITHM_ID, PixelHash.VERSION,
                        PixelHashStatus.DONE, PixelHashError.NONE, PixelHash.sourceVersionOf(item.contentHash),
                        item.contentHash, item.encryptedName, item.sourceUri)
                }
            }
            fingerprint = seriesFingerprint()
            publication = "${SeriesClusterDetector.DETECTOR_VERSION}:$fingerprint"
            onProgress(SeriesScanProgress(0.17f, "正在加载图库与视觉特征…"))
            val allMedia = SeriesOrganizerPolicy.uniqueImages(mediaDao.allActiveImagesOnce()) {
                if (isCurrentPixelEvidence(it)) it.pixelHash else null
            }
            val features = HashMap<Long, MediaAiFeatureEntity>()
            for (ids in allMedia.map { it.id }.chunked(SQL_ID_CHUNK)) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                for (row in mediaDao.seriesFeatures(ids)) features[row.mediaId] = row.feature()
            }
            onProgress(SeriesScanProgress(0.18f, "正在分析文件名与页码…"))
            val detected = withContext(Dispatchers.Default) {
                SeriesClusterDetector.detect(
                    allMedia = allMedia,
                    albums = emptyList(),
                    aiFeatures = features,
                    checkCancelled = { ensureActive() },
                    onGraphProgress = { done, total ->
                        val pairFraction = done.toFloat() / total.coerceAtLeast(1)
                        onProgress(SeriesScanProgress(0.22f + pairFraction * 0.43f, "正在比对视觉相似度…", done, total))
                    },
                )
            }
            val repairs = LinkedHashMap<Long, MediaEntity>()
            val refined = verifyAndRefineClusters(detected, features, repairs) { done, total ->
                val fraction = 0.66f + done.toFloat() / total.coerceAtLeast(1) * 0.27f
                val stage = if (repairs.isEmpty()) "正在校验候选图片…" else "校验中 · ${repairs.size} 项待修复"
                onProgress(SeriesScanProgress(fraction, stage, done, total))
            }
            val complete = SeriesOrganizerPolicy.combine(refined, near, allMedia.associateBy { it.id })
            database.withTransaction {
                if (seriesFingerprint() == fingerprint) {
                    seriesAnalysis.publish(SeriesSnapshotRow(stamp = publication, groups = SeriesAnalysisCodec.encode(complete)))
                }
                seriesAnalysis.trim()
            }
            if (repairs.isNotEmpty() && seriesRepairMutex.tryLock()) {
                TaggingSessionController.scope.launch(Dispatchers.IO) {
                    try {
                        for (entity in repairs.values) {
                            if (galleryScrolling) delay(40)
                            try {
                                repairSeriesThumbnail(entity)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (error: Exception) {
                                TaggingDiagnostics.record("thumbnail_retry", null, error.javaClass.simpleName)
                            }
                        }
                    } finally {
                        seriesRepairMutex.unlock()
                    }
                }
            }
            complete
        }
    }

    /** Only the single repair consumer may open originals. Never hold a transaction while decoding. */
    private suspend fun repairSeriesThumbnail(entity: MediaEntity) {
        val bitmap = loadSeriesAnalysisImage(entity) ?: return
        val encrypted = try {
            val bytes = compressThumbWebp(bitmap)
            if (bytes.isEmpty()) return
            crypto.encryptBytes(bytes)
        } finally {
            bitmap.recycle()
        }
        val target = File(thumbDir, UUID.randomUUID().toString() + ".thumb.bin")
        target.writeBytes(encrypted)
        val installed = database.withTransaction {
            val current = mediaDao.get(entity.id)
            if (current == null || current.trashedAt != 0L || current.tagJobRevision() != entity.tagJobRevision() ||
                current.encryptedThumbName != entity.encryptedThumbName
            ) return@withTransaction false
            mediaDao.update(current.copy(encryptedThumbName = target.name))
            true
        }
        if (!installed) target.delete()
    }

    private suspend fun projectAndSaveSeries(
        raw: List<SeriesClusterCandidate>,
        ignoredSignatures: Set<String>,
    ): List<SeriesClusterCandidate> {
        val persisted = albumDao.allSeriesGroupsOnce()
        val projected = projectSeriesCandidates(raw, ignoredSignatures, persisted)
        persistSeriesProjection(projected, persisted)
        return projected
    }

    /**
     * UI 投影：归档状态、增量成员与忽略过滤。
     *
     * - **完全归档**（同一相册已包含全部有效成员）才跳过；
     * - **部分归档**只保留"尚未归档的剩余成员"，已归档成员用于选择目标与排序；
     * - 不设"覆盖率 ≥80%""剩余不足 2 张即丢弃"这类会吞掉新成员的阈值；
     * - 忽略按 `stableGroupKey#memberSetHash` 记录：出现新成员时只提示增量变化。
     */
    suspend fun editSeriesSplit(candidate: SeriesClusterCandidate, selected: Set<Long>?) {
        database.withTransaction {
            val decisions = JSONObject(seriesAnalysis.splits() ?: "{}")
            if (selected == null) {
                decisions.remove(checkNotNull(candidate.splitSource))
            } else {
                val ids = candidate.items.map { it.id }.filter { it in selected }
                require(candidate.splitSource == null && !candidate.incremental && ids.size in 2 until candidate.items.size)
                decisions.put(SeriesAnalysisCodec.splitKey(candidate), JSONArray(ids))
            }
            seriesAnalysis.publish(SeriesSnapshotRow(1, "manual-splits-v1", decisions.toString()))
        }
    }

    private suspend fun projectSeriesCandidates(
        raw: List<SeriesClusterCandidate>,
        ignoredSignatures: Set<String>,
        persisted: List<SeriesGroupEntity>,
    ): List<SeriesClusterCandidate> {
        if (raw.isEmpty()) return emptyList()
        // Only a previous group with a shared member can pass the overlap test.
        val priorByMember = HashMap<Long, MutableList<Int>>()
        val priorMembers = persisted.mapIndexed { index, group ->
            val ids = group.memberIds.split(',').mapNotNullTo(HashSet()) { it.trim().toLongOrNull() }
            for (id in ids) priorByMember.getOrPut(id) { mutableListOf() }.add(index)
            group to ids
        }
        val albums = albumDao.allAlbumsOnce()
        val memberships = if (albums.isEmpty()) emptyMap() else {
            val ids = raw.flatMapTo(HashSet()) { group -> group.items.map { it.id } }
            ids.chunked(SQL_ID_CHUNK).flatMap { albumDao.seriesAlbumLinks(it) }.groupBy { it.albumId }
        }
        val albumsByMedia = HashMap<Long, MutableList<AlbumEntity>>()
        for (album in albums) {
            for (link in memberships[album.id].orEmpty()) {
                albumsByMedia.getOrPut(link.mediaId) { mutableListOf() }.add(album)
            }
        }
        val out = ArrayList<SeriesClusterCandidate>(raw.size)
        val decisions = JSONObject(seriesAnalysis.splits() ?: "{}")
        raw.flatMap { SeriesAnalysisCodec.partition(it, decisions) }.forEach { candidate ->
            val memberIds = candidate.items.map { it.id }
            val targetCounts = LinkedHashMap<AlbumEntity, Int>()
            memberIds.forEach { mid ->
                albumsByMedia[mid].orEmpty().forEach { album ->
                    targetCounts[album] = (targetCounts[album] ?: 0) + 1
                }
            }
            val target = targetCounts.maxByOrNull { it.value }?.key
            val archived = if (target == null) emptySet() else {
                memberIds.filterTo(HashSet()) { target in albumsByMedia[it].orEmpty() }
            }
            val remaining = candidate.items.filterNot { it.id in archived }
            if (remaining.size < 2) return@forEach

            val incremental = archived.isNotEmpty()
            val memberSetHash = remaining.map { it.id }.sorted().joinToString(",")
            val overlapping = remaining.flatMap { priorByMember[it.id].orEmpty() }
                .distinct().sorted().map { priorMembers[it] }
                .filter { it.first.clusterKind == candidate.kind.name }
            val stableKey = resolveStableGroupKey(candidate, remaining, overlapping)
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
        return out.distinctBy { it.signature }
    }

    /**
     * 稳定组身份：优先复用历史组（重叠成员 ≥ 50%），否则新建。
     *
     * 这样"新增成员"不会让组换身份，也不会让已忽略的组整组复活。
     */
    private fun resolveStableGroupKey(
        candidate: SeriesClusterCandidate,
        members: List<MediaEntity>,
        persisted: List<Pair<SeriesGroupEntity, Set<Long>>>,
    ): String {
        val ids = members.mapTo(HashSet()) { it.id }
        if (ids.isEmpty()) return "${candidate.kind.name}:empty"
        var bestKey: String? = null
        var bestOverlap = 0f
        persisted.forEach { (group, prev) ->
            if (prev.isEmpty()) return@forEach
            val intersection = if (prev.size < ids.size) prev.count { it in ids } else ids.count { it in prev }
            val union = prev.size + ids.size - intersection
            val jaccard = intersection.toFloat() / union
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

    private suspend fun persistSeriesProjection(
        candidates: List<SeriesClusterCandidate>,
        previous: List<SeriesGroupEntity>,
    ) {
        val prior = previous.associateBy { it.signature }
        val now = System.currentTimeMillis()
        val rows = candidates.map { c ->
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
        }
        if (previous.size == rows.size && rows.all { prior[it.signature]?.copy(detectedAt = now) == it }) return
        database.withTransaction {
            val active = rows.mapTo(HashSet()) { it.signature }
            for (old in previous) {
                if (old.signature !in active) albumDao.deleteSeriesGroup(old.signature)
            }
            if (rows.isNotEmpty()) albumDao.upsertSeriesGroups(rows)
        }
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
        repairs: MutableMap<Long, MediaEntity>,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): List<SeriesClusterCandidate> {
        if (rawCandidates.isEmpty()) return emptyList()
        val cache = LruCache<Long, SeriesDescriptor>(1024)
        val pending = ArrayList<SeriesFeatureRow>(32)
        val pendingPairs = ArrayList<SeriesVerificationRow>(32)
        val previews = LruCache<Long, Pair<Int, IntArray>>(4)
        var cacheable = true

        suspend fun flushPairs() {
            if (pendingPairs.isEmpty()) return
            seriesAnalysis.storePairs(pendingPairs)
            pendingPairs.clear()
        }

        suspend fun preview(entity: MediaEntity): Pair<Int, IntArray>? {
            previews[entity.id]?.let { return it }
            if (galleryScrolling) delay(40)
            val bitmap = loadAnalysisThumbnail(entity, THUMB_MAX) ?: loadSeriesAnalysisImage(entity) ?: return null
            try {
                if (maxOf(bitmap.height, bitmap.width) < 384) return null
                val pixels = IntArray(bitmap.width * bitmap.height)
                bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                val result = bitmap.width to MangaContinuityAnalyzer.toGrayscale(pixels)
                previews.put(entity.id, result)
                return result
            } finally {
                bitmap.recycle()
            }
        }

        suspend fun hasLocalChange(first: MediaEntity, second: MediaEntity): Boolean {
            if (!first.contentHash.isNullOrBlank() && first.contentHash == second.contentHash) return false
            if ((features[first.id]?.textRatio ?: 0f) >= 0.04f || (features[second.id]?.textRatio ?: 0f) >= 0.04f) {
                return false
            }
            val (width, a) = preview(first) ?: return false
            val (otherWidth, b) = preview(second) ?: return false
            if (width != otherWidth || a.size != b.size) return false
            return MangaContinuityAnalyzer.localizedPreviewChange(a, b, width, a.size / width)
        }

        fun pairKey(first: MediaEntity, second: MediaEntity): String {
            val hash = MessageDigest.getInstance("SHA-256")
            hash.update("pair|${SeriesClusterDetector.DETECTOR_VERSION}".toByteArray())
            for (item in listOf(first, second).sortedBy { it.id }) {
                val input = "|${item.id}|${item.tagJobRevision()}|${item.encryptedThumbName}" +
                    "|${item.width}x${item.height}|${features[item.id]?.textRatio}"
                hash.update(input.toByteArray())
            }
            return "pair:" + hash.digest().toHex()
        }

        suspend fun flushFeatures() {
            if (pending.isEmpty()) return
            database.withTransaction {
                val active = mediaDao.activeMediaByIds(pending.map { it.mediaId }).mapTo(HashSet()) { it.id }
                seriesAnalysis.saveFeatures(pending.filter { it.mediaId in active })
            }
            pending.clear()
        }

        suspend fun describe(entity: MediaEntity): SeriesDescriptor? {
            currentCoroutineContext().ensureActive()
            cache[entity.id]?.let { return it }
            if (entity.id in repairs) {
                cacheable = false
                return null
            }
            if (galleryScrolling) delay(40)
            val longStrip = maxOf(entity.height, entity.width).toFloat() / minOf(entity.height, entity.width).coerceAtLeast(1) >= 2.4f
            val size = if (longStrip) THUMB_MAX else 192
            val revision = MessageDigest.getInstance("SHA-256").digest(
                "blocks1|$size|${entity.tagJobRevision()}|${entity.encryptedThumbName}".toByteArray(),
            ).toHex()
            seriesAnalysis.descriptor(entity.id, revision)?.let(SeriesDescriptor::read)?.let {
                cache.put(entity.id, it)
                return it
            }
            val bitmap = loadAnalysisThumbnail(entity, size) ?: loadSeriesAnalysisImage(entity)
            if (bitmap == null) {
                repairs[entity.id] = entity
                cacheable = false
                return null
            }
            val descriptor = try {
                val pixels = IntArray(bitmap.width * bitmap.height)
                bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                SeriesDescriptor.compute(pixels, bitmap.width, bitmap.height)
            } finally {
                bitmap.recycle()
            }
            cache.put(entity.id, descriptor)
            pending += SeriesFeatureRow(entity.id, revision, descriptor.encode())
            if (pending.size >= 32) flushFeatures()
            return descriptor
        }

        val work = rawCandidates.map { candidate ->
            val pairs = candidate.items.size - 1
            if (candidate.kind == SeriesClusterKind.VISUAL_ALT && !candidate.isFilenameMatched) {
                pairs.coerceAtLeast(1)
            } else {
                pairs.coerceIn(1, 8)
            }
        }
        val total = work.sum()
        var done = 0
        onProgress(done, total)
        val out = ArrayList<SeriesClusterCandidate>(rawCandidates.size)
        for ((idx, candidate) in rawCandidates.withIndex()) {
            currentCoroutineContext().ensureActive()
            val start = done
            done += work[idx]
            onProgress(start, total)
            val fingerprint = MessageDigest.getInstance("SHA-256").apply {
                update("${SeriesClusterDetector.DETECTOR_VERSION}|${candidate.kind}|${candidate.isFilenameMatched}".toByteArray())
                for (item in candidate.items) {
                    update("|${item.id}|${item.tagJobRevision()}|${item.tagsUpdatedAt}|${item.encryptedThumbName}|${features[item.id]?.updatedAt}".toByteArray())
                }
            }.digest().toHex()
            val checkpoint = seriesAnalysis.verification(fingerprint)
            if (checkpoint != null) {
                out += SeriesAnalysisCodec.decode(checkpoint, candidate.items.associateBy { it.id })
                onProgress(done, total)
                continue
            }
            val startResult = out.size
            cacheable = true
            val reportPair: suspend (Int) -> Unit = { offset ->
                currentCoroutineContext().ensureActive()
                onProgress(start + offset, total)
            }
            // WP4 7.2：不再"超过 60 组静默丢弃"。候选全部进入校验，
            // 需要限流时由上层展示"已检查 X/Y"并支持续扫。
            when {
                candidate.kind == SeriesClusterKind.VISUAL_ALT && !candidate.isFilenameMatched -> {
                    if (candidate.items.size < 2) continue
                    val anchor = candidate.items.firstOrNull { describe(it) != null }
                    val anchorData = anchor?.let { describe(it) }
                    if (anchor == null || anchorData == null) {
                        out += candidate.copy(reason = "缩略图缺失，待复核")
                        onProgress(done, total)
                        continue
                    }
                    val verifiedPeers = ArrayList<MediaEntity>(candidate.items.size)
                    var decodedCount = 0
                    var localChanges = 0
                    val peers = candidate.items.filterNot { it.id == anchor.id }
                    val pairKeys = peers.map { pairKey(anchor, it) }
                    val known = pairKeys.chunked(SQL_ID_CHUNK).flatMap { seriesAnalysis.checkedPairs(it) }
                        .associate { it.fingerprint to it.groups }
                    for ((peerIndex, peer) in peers.withIndex()) {
                        reportPair(peerIndex)
                        val key = pairKeys[peerIndex]
                        val previous = known[key]
                        if (previous != null) {
                            decodedCount++
                            if (previous == "blocks" || previous == "local") verifiedPeers += peer
                            if (previous == "local") localChanges++
                            reportPair(peerIndex + 1)
                            continue
                        }
                        val rA = anchor.width.toFloat() / anchor.height.coerceAtLeast(1)
                        val rB = peer.width.toFloat() / peer.height.coerceAtLeast(1)
                        val aspectOk = anchor.width <= 0 || peer.width <= 0 ||
                            abs(rA - rB) / maxOf(rA, rB) <= 0.05f
                        // A geometry rejection is evidence against this peer even when
                        // there is no need to open its thumbnail.
                        if (!aspectOk) {
                            decodedCount++
                            reportPair(peerIndex + 1)
                            continue
                        }
                        val peerData = describe(peer)
                        if (peerData == null) {
                            reportPair(peerIndex + 1)
                            continue
                        }
                        decodedCount++
                        val diffCheck = MangaContinuityAnalyzer.verifyDescriptors(anchorData.blocks, peerData.blocks)
                        val verdict = when {
                            diffCheck.isVerifiedFineDiff && !diffCheck.isExactDuplicate -> "blocks"
                            diffCheck.isExactDuplicate && hasLocalChange(anchor, peer) -> "local"
                            else -> "rejected"
                        }
                        if (verdict != "rejected") verifiedPeers += peer
                        if (verdict == "local") localChanges++
                        pendingPairs += SeriesVerificationRow(key, verdict, System.currentTimeMillis())
                        if (pendingPairs.size >= 32) flushPairs()
                        reportPair(peerIndex + 1)
                    }
                    if (decodedCount == 0) {
                        out += candidate.copy(reason = "缩略图缺失，待复核")
                    } else if (verifiedPeers.isNotEmpty()) {
                        val kept = listOf(anchor) + verifiedPeers
                        val sig = "${SeriesClusterKind.VISUAL_ALT.name}:${kept.map { it.id }.sorted().joinToString(",")}"
                        out += candidate.copy(
                            signature = sig,
                            items = kept,
                            reason = if (localChanges > 0) "发现 $localChanges 处局部变化，请复核"
                                else "8×8 前景差分实测通过 · 共 ${kept.size} 张",
                        )
                    }
                }

                else -> {
                    refineMangaContinuity(candidate, features, ::describe, reportPair)?.let { out += it }
                }
            }
            if (cacheable) {
                val payload = SeriesAnalysisCodec.encode(out.subList(startResult, out.size))
                seriesAnalysis.store(SeriesVerificationRow(fingerprint, payload, System.currentTimeMillis()))
            }
            onProgress(done, total)
        }
        flushFeatures()
        flushPairs()
        onProgress(total, total)
        return out
    }

    /**
     * 第 5 批 · 漫画四维连贯复核（集成像素接缝、前景 8×8 差分、分镜沟槽与漫画概率）。
     */
    private suspend fun refineMangaContinuity(
        candidate: SeriesClusterCandidate,
        features: Map<Long, MediaAiFeatureEntity>,
        descriptor: suspend (MediaEntity) -> SeriesDescriptor?,
        onPair: suspend (Int) -> Unit,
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

        for (sample in 0 until pairCount) {
            onPair(sample)
            val i = if (pairCount == 1) 0 else (sample.toLong() * (items.size - 2) / (pairCount - 1)).toInt()
            val a = items[i]
            val b = items[i + 1]
            if (a.mediaType != "image" || b.mediaType != "image") continue
            if (!MangaContinuityAnalyzer.sameWidth(a.width, b.width)) continue
            val dataA = descriptor(a) ?: continue
            val dataB = descriptor(b) ?: continue
            val fineCheck = MangaContinuityAnalyzer.verifyDescriptors(dataA.blocks, dataB.blocks)
            val diff = fineCheck.blockDiff
            val seam = MangaContinuityAnalyzer.isVerifiedWebtoonSeam(dataA.bottom, dataB.top, diff)
            val gutterA = dataA.gutter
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
            onPair(sample + 1)
        }

        if (sampled == 0) {
            return if (candidate.isFilenameMatched || candidate.kind == SeriesClusterKind.VERTICAL_MANGA) {
                candidate.copy(reason = "尚无可比较的画面，待复核")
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
        val row = albumDao.albumWithItemsOnce(albumId)
            ?: return@withContext TagRefinementSummary(0, 0, 0)
        val activeItems = row.items.filter { it.trashedAt == 0L }
        if (activeItems.size < 2) return@withContext TagRefinementSummary(0, 0, 0)

        val inputs = activeItems.map { entity ->
            val refs = mediaDao.getMediaTags(entity.id)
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

        val catalog = TagCatalog.load(appContext)
        val suggestions = updates.flatMap { it.addedTags }.distinct().filter { tag ->
            catalog.rulesByZh[tag]?.singleOrNull()?.let { rule ->
                rule.isCharacter || rule.tagType in setOf("character", "copyright", "species")
            } == true
        }
        TagRefinementSummary(0, 0, 0, suggestions)
    }

    suspend fun findSimilarByStyleOrCharacter(
        mediaId: Long,
        limit: Int = 24,
    ): List<SimilarRecommendation> = withContext(Dispatchers.IO) {
        mediaDao.recommend(mediaId, limit, false)
    }

    suspend fun findSimilarByComposition(
        mediaId: Long,
        limit: Int = 24,
    ): List<SimilarRecommendation> = withContext(Dispatchers.IO) {
        mediaDao.recommend(mediaId, limit, true)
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

    suspend fun diagnose(mediaId: Long, options: TaggingOptions): TagDiagnostics? = withContext(Dispatchers.IO) {
        val entity = mediaDao.get(mediaId) ?: return@withContext null
        TaggingSessionController.withIdleModels {
            try {
                autoTagger.configure(options)
                diagnoseEntity(entity)
            } finally {
                releaseTaggingModels()
            }
        }
    }

    private suspend fun diagnoseEntity(entity: MediaEntity): TagDiagnostics =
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
        keepModelsLoaded = session?.jobId != null,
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
        keepModelsLoaded: Boolean = false,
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
            keepModelsLoaded = keepModelsLoaded,
        )
    }

    private suspend fun tagPendingInternal(
        options: TaggingOptions,
        targetIds: Set<Long>?,
        includeBackfill: Boolean,
        retryFailed: Boolean,
        onProgress: (TaggingProgress) -> Unit,
        session: TaggingSession? = null,
        keepModelsLoaded: Boolean = false,
    ): TaggingSummary = withContext(Dispatchers.IO) {
        // 取消语义只认"当前会话"：别的会话（或上一次）的取消标志不得影响本次。
        fun cancelled(): Boolean = session?.isCancelRequested ?: taggingCancelled
        val repair = options.repairSubjectsOnly
        val pending = if (repair) {
            // No transition to retag_pending. Existing search results and tag state stay live.
            require(!retryFailed && !includeBackfill)
            requireNotNull(targetIds) { "分级修复必须使用已确认的作品清单" }
                .chunked(SQL_ID_CHUNK).flatMap { ids -> mediaDao.activeMediaByIds(ids) }
                .filter { it.tagStatus == "done" }
        } else pendingTagTargets(targetIds, retryFailed)
        if (session != null && !TaggingSessionController.awaitUnpaused(session)) {
            return@withContext TaggingSummary(0, 0, emptyList(), cancelled = true)
        }
        val jobId = session?.jobId
        val lease = session?.leaseId
        if (session?.dynamicTotal == true && targetIds != null) {
            val selected = pending.mapTo(HashSet()) { it.id }
            val skipped = targetIds.filterNot(selected::contains)
            if (jobId != null) {
                for (batch in skipped.chunked(SQL_ID_CHUNK)) tagJobs.skip(jobId, batch, System.currentTimeMillis())
            }
            repeat(skipped.size) { session.onItemFinished(TaggingItemOutcome.SKIPPED) }
        }
        if (pending.isEmpty()) {
            if (includeBackfill && targetIds == null && session == null) {
                backfillAiFeaturesIfNeeded(options, onProgress)
            }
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
            session?.onItemProgress(itemFraction.coerceAtMost(0.99f)) ?: tracker.onItemProgress(itemFraction)
        fun progressCompleted(): Int = session?.completedCount ?: tracker.completed
        fun progressTotal(): Int = session?.totalCount ?: totalItems
        fun finishItem(outcome: TaggingItemOutcome): Float =
            session?.onItemFinished(outcome) ?: tracker.onItemFinished(outcome)

        var tagged = 0
        var failed = 0
        var timedOut = 0
        var consecutiveFailures = session?.failureStreak ?: 0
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
                if (jobId != null && lease != null &&
                    tagJobs.claim(jobId, entity.id, entity.tagJobRevision(), lease, System.currentTimeMillis()) == 0
                ) {
                    if (tagJobs.skip(jobId, listOf(entity.id), System.currentTimeMillis()) == 1) {
                        finishItem(TaggingItemOutcome.SKIPPED)
                        skippedCount++
                    }
                    continue
                }
                val itemToken = if (TaggingDiagnostics.enabled) UUID.randomUUID().toString() else null
                session?.onItemStart(entity.displayName)
                TaggingDiagnostics.record("item_started", session?.snapshot(), itemToken = itemToken)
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
                    val checkpoint = if (jobId != null && lease != null && entity.mediaType == "video") {
                        tagJobs.checkpoint(jobId, entity.id, lease) ?: ByteArray(0)
                    } else null
                    val result = tagEntityWithWatchdog(entity, session, checkpoint, itemToken) { stage, itemFraction ->
                        report(stage, itemFraction)
                    }
                    if (!awaitTaggingUnpaused(session)) {
                        stoppedByUser = true
                        break
                    }
                    TaggingDiagnostics.record("rules_end", session?.snapshot(), itemToken = itemToken)
                    if (result.memoryDowngraded) memoryDowngraded = true
                    val hasFeatures = !repair && (result.wdRawProbs != null ||
                        result.blockHash != null ||
                        result.faceCount > 0 ||
                        result.aestheticScore > 0f)
                    val committed = database.withTransaction {
                        val latest = mediaDao.get(entity.id)?.takeIf {
                            it.trashedAt == 0L && (!repair || it.tagStatus == "done") &&
                                it.tagJobRevision() == entity.tagJobRevision()
                        } ?: return@withTransaction false
                        if (session?.isCancelRequested == true) return@withTransaction false
                        if (jobId != null && lease != null &&
                            tagJobs.settle(jobId, entity.id, lease, "done", System.currentTimeMillis()) == 0
                        ) return@withTransaction false
                        val now = System.currentTimeMillis()
                        val blockedIds = suppressedConcepts(latest)
                        if (repair) {
                            repairSubjectTags(latest, entity, result, blockedIds, options.automaticTagLimit, now)
                            return@withTransaction true
                        }
                        val liveRows = applyAutomaticTags(
                            latest = latest,
                            automaticTagLimit = options.automaticTagLimit,
                            blockedIds = blockedIds,
                            tags = result.tags,
                            confidences = result.tagConfidences,
                            rating = BinaryRating.commit(latest, entity, result),
                            now = now,
                            concepts = result.concepts,
                        )
                        val liveConcepts = liveRows.mapTo(HashSet()) { it.conceptId }
                        val showCountTimeline = liveConcepts.any { it in FrameEvidence.totalIds }
                        val evidence = JSONArray(result.timedTags.filter { hit ->
                            hit.id in liveConcepts ||
                                (showCountTimeline && hit.id in FrameEvidence.totalIds && hit.id !in blockedIds)
                        }.map { hit ->
                            JSONObject().put("id", hit.id).put("ms", hit.timeMs).put("score", hit.score.toDouble())
                        })
                        val ratingStale = BinaryRating.stale(latest, result)
                        mediaDao.updateTagEvidence(
                            entity.id, result.ratingReview, ratingStale, JSONArray(result.sampledMs).toString(),
                            evidence.toString(), result.isR18.takeUnless { result.ratingReview },
                        )
                        if (hasFeatures) {
                            val sparse = result.wdRawProbs?.let { probs ->
                                AiFeatureCodec.encodeSparseTags(
                                    wdProbs = probs,
                                    jtpProbs = result.jtpRawProbs,
                                    wdCategories = result.wdCategories,
                                )
                            }
                            val base = mediaDao.getAiFeature(entity.id) ?: MediaAiFeatureEntity(mediaId = entity.id)
                            val sem = result.semantic?.takeIf { it.size == 768 && it.all(Float::isFinite) }
                                ?.let { AiFeatureCodec.encodeFloat16Vector(it, normalizeFirst = true) }
                            val vis = result.visual?.takeIf { it.size == 1024 && it.all(Float::isFinite) }
                                ?.let { AiFeatureCodec.encodeFloat16Vector(it, normalizeFirst = true) }
                            val sameEngine = VisualSpace.compatible(base.visualEngineId, autoTagger.visualEngineId)
                            val siglip = sem?.takeIf { AiFeatureCodec.validVector(it, 768) }
                                ?: base.siglipVec?.takeIf { sameEngine && AiFeatureCodec.validVector(it, 768) }
                            val dino = vis?.takeIf { AiFeatureCodec.validVector(it, 1024) }
                                ?: base.dinov2Vec?.takeIf { sameEngine && AiFeatureCodec.validVector(it, 1024) }
                            val stageMask = (base.stageMask and
                                (STAGE_SIGLIP or STAGE_DINO or STAGE_JTP).inv()) or STAGE_LIGHT or
                                (if (siglip != null) STAGE_SIGLIP else 0) or
                                (if (dino != null) STAGE_DINO else 0) or
                                (if (result.jtpRawProbs != null) STAGE_JTP else 0)
                            mediaDao.upsertAiFeature(
                                base.copy(
                                    siglipVec = siglip,
                                    sceneVectors = result.sceneVectors,
                                    dinov2Vec = dino,
                                    visualEngineId = autoTagger.visualEngineId,
                                    wdJtpSparse = sparse ?: base.wdJtpSparse.takeIf { sameEngine },
                                    blockHash = result.blockHash ?: base.blockHash,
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
                        true
                    }
                    if (!committed) {
                        if (cancelled()) {
                            stoppedByUser = true
                            break
                        }
                        if (jobId != null && lease != null) {
                            tagJobs.settle(jobId, entity.id, lease, "skipped", System.currentTimeMillis())
                        }
                        // 打标期间被删除 / 移入回收站：也要计入“已完成”，否则进度条会停在原地；不增加失败计数。
                        itemOutcome = TaggingItemOutcome.SKIPPED
                        skippedCount++
                    } else {
                        if (hasFeatures) {
                            if (result.semantic == null || result.visual == null ||
                                (options.enableFurryJtp && result.jtpRawProbs == null)
                            ) lightProcessedEntities += entity
                            result.videoRepJpeg?.let { bytes ->
                                if (pendingVideoReps.size < 80) pendingVideoReps[entity.id] = bytes
                            }
                        }
                        if (itemToken != null) TaggingDiagnostics.record(
                            "tags_and_features_committed", session?.snapshot(), itemToken = itemToken,
                            durationMs = SystemClock.elapsedRealtime() - itemStartedAt,
                        )
                        tagged++
                        consecutiveFailures = session?.recordFailure(null) ?: 0
                        recentConsecutiveDetails.clear()
                        lastConsecutiveError = null
                        abortSuspectFreeze = false
                        abortTotalFrozenGapMs = 0L
                    }
                } catch (segment: VideoSegmentReady) {
                    if (jobId == null || lease == null) throw segment
                    if (cancelled()) {
                        stoppedByUser = true
                        break
                    }
                    database.withTransaction {
                        val latest = mediaDao.get(entity.id)
                        val now = System.currentTimeMillis()
                        if (latest?.trashedAt == 0L && latest.tagJobRevision() == entity.tagJobRevision()) {
                            check(tagJobs.yieldVideo(jobId, entity.id, lease, segment.payload, now) == 1)
                        } else if (tagJobs.settle(jobId, entity.id, lease, "skipped", now) == 1) {
                            skippedCount++
                            finishItem(TaggingItemOutcome.SKIPPED)
                        }
                    }
                    TaggingDiagnostics.record("video_checkpoint", session.snapshot(), itemToken = itemToken)
                    continue
                } catch (e: TaggingTimeoutException) {
                    if (cancelled()) {
                        // 取消瞬间被 watchdog 打断：保持待处理/可重试，不记失败（WP1 4.4.6）。
                        stoppedByUser = true
                        break
                    }
                    database.withTransaction {
                        val latest = mediaDao.get(entity.id)
                        if (!repair && latest?.trashedAt == 0L && latest.tagJobRevision() == entity.tagJobRevision()) {
                            mediaDao.markTaggingFailed(entity.id)
                        }
                        if (jobId != null && lease != null) {
                            tagJobs.settle(jobId, entity.id, lease, "failed", System.currentTimeMillis())
                        }
                    }
                    timedOut++
                    failed++
                    consecutiveFailures = session?.recordFailure("timeout") ?: (consecutiveFailures + 1)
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
                    val causes = generateSequence(e) { it.cause }.take(8).toList()
                    val permission = causes.any { it is SecurityException } ||
                        (entity.isExternalLink && causes.any { it is java.io.FileNotFoundException })
                    val temporary = !permission && causes.none { it is java.io.FileNotFoundException } &&
                        causes.any { it is java.io.IOException }
                    if (temporary && jobId != null && lease != null &&
                        tagJobs.retryIo(jobId, entity.id, lease, System.currentTimeMillis()) == 1
                    ) {
                        session.retries++
                        TaggingDiagnostics.record("retry_scheduled", session.snapshot(), "io", itemToken)
                        consecutiveFailures = session?.recordFailure(null) ?: 0
                        continue
                    }
                    if (permission) TaggingDiagnostics.record("source_permission_required", session?.snapshot(), itemToken = itemToken)
                    val cleanReason = if (permission) "需要重新授权或选择文件" else humanizeTaggingError(e)
                    failed++
                    val isolatedSourceFailure = permission || temporary || causes.any {
                        it is java.io.FileNotFoundException || it is android.graphics.ImageDecoder.DecodeException
                    }
                    consecutiveFailures = if (isolatedSourceFailure) {
                        session?.recordFailure(null) ?: 0
                    } else {
                        session?.recordFailure(e.javaClass.name) ?: (consecutiveFailures + 1)
                    }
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
                    database.withTransaction {
                        val latest = mediaDao.get(entity.id)
                        if (!repair && latest?.trashedAt == 0L && latest.tagJobRevision() == entity.tagJobRevision()) {
                            mediaDao.markTaggingFailed(entity.id)
                        }
                        if (jobId != null && lease != null) {
                            tagJobs.settle(jobId, entity.id, lease, if (permission) "needs_permission" else "failed", System.currentTimeMillis())
                        }
                    }
                    if (e is OutOfMemoryError || e.cause is OutOfMemoryError) {
                        if (retireTaggingWorkerExecutor(awaitMs = 200L)) runCatching { autoTagger.releaseHighSession() }
                        runCatching { trimImageCaches(evictAll = false) }
                    }
                }
                processedCount = index + 1
                val itemFractionAfter = finishItem(itemOutcome)
                TaggingDiagnostics.record("item_settled", session?.snapshot(), itemOutcome.name, itemToken)
                val itemCostMs = (SystemClock.elapsedRealtime() - itemStartedAt).coerceAtLeast(1L)
                if (itemOutcome == TaggingItemOutcome.TAGGED) {
                    session?.recordRecognitionSample(entity.mediaType, entity.durationMs, itemCostMs)
                }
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
                if (retiringWorker?.isTerminated == false) {
                    resourceStuck = true
                    break
                }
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
            if (!stoppedByUser && !cancelled() && !resourceStuck && !abortedByConsecutiveFailures) {
                val finishedFraction = session?.finishRecognitionBatch() ?: tracker.finish()
                onProgress(
                    TaggingProgress(
                        processed = progressCompleted(),
                        total = progressTotal(),
                        fileName = "",
                        fraction = finishedFraction,
                        etaMs = 0L,
                        stage = "已提交识别结果",
                        failedCount = failed,
                    ),
                )
            }

            // Stage 2 & Stage 3 execute strictly serially after Stage 1 sessions unload so RAM stays bounded.
            if (!repair && !stoppedByUser && !cancelled() && !resourceStuck && !abortedByConsecutiveFailures && autoTagger.supportsAiBackfill()) {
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
                    try {
                        runStage2SiglipBatch(
                            items = needSiglip,
                            onProgress = enrichProgress,
                            cachedVideoReps = pendingVideoReps,
                            fractionStart = 1f,
                            fractionEnd = 1f,
                        )
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        AppLogger.w("Tagging", "event=vector_batch_failed type=${failure.javaClass.simpleName}")
                    }
                }
                autoTagger.releaseSiglipVisionSession()
                autoTagger.releaseDinoSession()

                if (!cancelled() && options.enableFurryJtp) {
                    val needJtp = (lightProcessedEntities + extraJtpBackfill)
                        .filter { it.mediaType == "image" &&
                            ((mediaDao.getAiFeature(it.id)?.stageMask ?: 0) and STAGE_JTP) == 0 }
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
                        try {
                            runStage3JtpBatch(
                                items = needJtp,
                                onProgress = enrichProgress,
                                fractionStart = 1f,
                                fractionEnd = 1f,
                            )
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            AppLogger.w("Tagging", "event=jtp_batch_failed type=${failure.javaClass.simpleName}")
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
            workerTerminated = workerTerminated && retiringWorker?.isTerminated != false
            if (!keepModelsLoaded || cancelled() || abortedByConsecutiveFailures) releaseTaggingModels()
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
                    keepModelsLoaded && !cancelled() && !resourceStuck && !abortedByConsecutiveFailures ->
                        TaggingWorkerState.WORKER_STOPPED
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

    internal fun releaseTaggingModels() {
        if (retiringWorker?.isTerminated == false || autoTagger.inFlightInferenceCount() > 0) return
        runCatching { autoTagger.releaseHighSession() }
            .onFailure { AppLogger.w("Tagging", "releaseHighSession failed: ${it.message}") }
        runCatching { autoTagger.releaseAllSessions() }
            .onFailure { AppLogger.w("Tagging", "releaseAllSessions failed: ${it.message}") }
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

    private fun suppressedConcepts(entity: MediaEntity): Set<String> =
        entity.suppressedTagList().flatMapTo(HashSet()) { tagDictionary.term(it)?.ids.orEmpty() }

    /** Called in the lease settlement transaction. Repair never rebuilds the image/search index. */
    private suspend fun repairSubjectTags(
        latest: MediaEntity,
        observed: MediaEntity,
        result: TaggingResult,
        blocked: Set<String>,
        limit: Int,
        now: Long,
    ) {
        val catalog = TagCatalog.load(appContext)
        val concepts = database.mediaConceptDao()
        val previous = mediaDao.getMediaTags(latest.id).associateBy { it.tag }
        val oldRows = concepts.read(latest.id)
        val known = oldRows.groupBy { it.displayName }
        fun target(id: String) = catalog.byId[id]?.let(SubjectPolicy::targets) == true
        fun subject(label: String): Boolean {
            // Prefer stored IDs over translated labels. Ambiguous legacy names are kept.
            val resolved = known[label].orEmpty().mapNotNull { catalog.byId[it.conceptId] }
            if (resolved.isNotEmpty()) return resolved.all(SubjectPolicy::targets)
            val rule = catalog.byZh[label] ?: tagDictionary.term(label)?.ids?.singleOrNull()?.let(catalog.byId::get)
            return rule?.let(SubjectPolicy::targets) == true
        }
        val kept = linkedMapOf<String, MediaTagEntity>()
        for (label in latest.tagList() + previous.keys) {
            val ref = previous[label] ?: MediaTagEntity(latest.id, label, 1f, "manual")
            if (ref.source != "auto" || known[label].orEmpty().any { it.source == "manual" } || !subject(label)) {
                kept[label] = ref
            }
        }
        val retained = oldRows.filter { it.displayName in kept }
        val retainedIds = tagDictionary.conceptRows(kept.values.toList(), retained).mapTo(HashSet()) { it.conceptId }
        val manualCount = retainedIds.any { it in FrameEvidence.totalIds }
        val suppressed = latest.suppressedTagList().toHashSet()
        val budget = limit.asAutomaticTagLimit().let { max ->
            if (max == 0) Int.MAX_VALUE else (max - kept.values.count { it.source == "auto" }).coerceAtLeast(0)
        }
        val additions = result.concepts.mapNotNull { (id, score) ->
            val rule = catalog.byId[id] ?: return@mapNotNull null
            if (!SubjectPolicy.targets(rule) || id in blocked || id in retainedIds ||
                (manualCount && id in FrameEvidence.totalIds)) return@mapNotNull null
            val label = catalog.labelFor(rule)
            if (label in suppressed || label in kept || label !in result.tags) return@mapNotNull null
            MediaConceptRow(latest.id, id, label, score, "auto")
        }.sortedByDescending { it.score }.distinctBy { it.displayName }.take(budget)
        for (row in additions) kept[row.displayName] = MediaTagEntity(latest.id, row.displayName, row.score, "auto")
        val refs = kept.values.toList()
        val rows = tagDictionary.conceptRows(refs, retained + additions)
        val low = latest.lowConfidenceTagList()
        val remaining = low.filterNot { subject(it.tag) }
        mediaDao.setTagResult(
            latest.id, BinaryRating.commit(latest, observed, result), tagsToJson(kept.keys), now, latest.taggedAt,
            status = latest.tagStatus,
            needsReview = latest.needsReview && (low.isEmpty() || remaining.isNotEmpty()),
            lowConfidenceTagsJson = if (remaining.size == low.size) latest.lowConfidenceTagsJson else lowConfidenceTagsToJson(remaining),
        )
        if (previous != kept) mediaDao.replaceMediaTags(latest.id, refs)
        if (oldRows.toSet() != rows.toSet()) {
            if (oldRows.isNotEmpty()) concepts.delete(latest.id)
            if (rows.isNotEmpty()) concepts.write(rows)
        }
        val evidence = JSONArray()
        val prior = JSONArray(latest.timedTagsJson)
        for (i in 0 until prior.length()) {
            val id = prior.optJSONObject(i)?.optString("id").orEmpty()
            if (!target(id) || id in retainedIds) evidence.put(prior.get(i))
        }
        val changed = additions.mapTo(HashSet()) { it.conceptId }
        val countTimeline = changed.any { it in FrameEvidence.totalIds }
        for (hit in result.timedTags) {
            if (hit.id in changed || (countTimeline && hit.id in FrameEvidence.totalIds && hit.id !in blocked)) {
                evidence.put(JSONObject().put("id", hit.id).put("ms", hit.timeMs).put("score", hit.score.toDouble()))
            }
        }
        val priorSamples = JSONArray(latest.sampledMsJson)
        val samples = (List(priorSamples.length()) { priorSamples.getLong(it) } + result.sampledMs).distinct().sorted()
        val repairStale = BinaryRating.stale(latest, result)
        mediaDao.updateTagEvidence(
            latest.id, result.ratingReview, repairStale, JSONArray(samples).toString(), evidence.toString(),
            result.isR18.takeUnless { result.ratingReview },
        )
    }

    /** Called inside the job transaction. Only the final, deduplicated automatic labels use the budget. */
    private suspend fun applyAutomaticTags(
        latest: MediaEntity,
        tags: List<String>,
        automaticTagLimit: Int,
        blockedIds: Set<String>,
        confidences: Map<String, Float>,
        rating: Boolean,
        now: Long,
        preserveExistingTaggedAt: Boolean = false,
        concepts: Map<String, Float>? = null,
    ): List<MediaConceptRow> {
        val suppressed = latest.suppressedTagList().toSet()
        val previous = mediaDao.getMediaTags(latest.id).associateBy { it.tag }
        // hotfix.15: after the one-time reconciliation, media_tag.source is the single
        // source of truth for manual tags. A runtime inconsistency (e.g. a restored backup)
        // is logged and repaired by keeping the label as manual — never silently dropped.
        val manual = previous.values.filter { it.source == "manual" }.mapTo(linkedSetOf()) { it.tag }
        val missingManual = latest.tagList().filter { it !in previous && it !in suppressed }
        if (missingManual.isNotEmpty()) {
            AppLogger.w(
                "TagReconcile",
                "event=manual_tag_backfill mediaId=${latest.id} count=${missingManual.size}",
            )
            manual.addAll(missingManual)
        }
        manual.removeAll(suppressed)
        val allowed = tags.distinct().filterNot { tag ->
            tag in manual || tag in suppressed || (blockedIds.isNotEmpty() &&
                tagDictionary.term(tag)?.ids?.any { it in blockedIds } == true)
        }
        fun confidence(tag: String) = confidences[tag] ?: previous[tag]?.confidence ?: 1f
        val limit = automaticTagLimit.asAutomaticTagLimit()
        val catalog = TagCatalog.load(appContext)
        val selected = if (limit in 1 until allowed.size) {
            val ranked = allowed.sortedByDescending(::confidence)
            val actions = ranked.mapNotNull { label ->
                catalog.byZh[label]?.takeIf { it.id in concepts.orEmpty() && ActionRules.prioritize(it) }
            }
            // Prefer the most specific *observed* action, even when it has subtypes of its own.
            val observed = actions.mapTo(HashSet()) { it.id }
            val (specific, broad) = actions.partition { rule ->
                val term = tagDictionary.term(rule.id) ?: return@partition true
                tagDictionary.expand(term).ids.none { it !in term.ids && it in observed }
            }
            val protected = (specific + broad).take((limit + 2) / 3).map(catalog::labelFor)
            (protected + ranked).distinct().take(limit)
        } else allowed
        val merged = manual + selected
        val refs = merged.map { tag ->
            if (tag in manual) MediaTagEntity(latest.id, tag, 1f, "manual")
            else MediaTagEntity(latest.id, tag, confidence(tag), "auto")
        }
        val targetTaggedAt = if (preserveExistingTaggedAt && latest.taggedAt > 0L) latest.taggedAt else now
        mediaDao.setTagResult(latest.id, rating, tagsToJson(merged), now, targetTaggedAt)
        if (previous.size != refs.size || refs.any { previous[it.tag] != it }) {
            mediaDao.replaceMediaTags(latest.id, refs)
        }

        val dao = database.mediaConceptDao()
        val oldRows = dao.read(latest.id)
        val retained = oldRows.filter { it.displayName in manual || concepts == null }
        val recognized = concepts.orEmpty().mapNotNull { (id, score) ->
            val rule = catalog.byId[id] ?: return@mapNotNull null
            val label = catalog.labelFor(rule)
            if (label !in merged || id in blockedIds) return@mapNotNull null
            MediaConceptRow(latest.id, id, label, score, if (label in manual) "manual" else "auto")
        }
        val rows = tagDictionary.conceptRows(refs, retained + recognized)
        if (oldRows.size != rows.size || !oldRows.toHashSet().containsAll(rows)) {
            if (oldRows.isNotEmpty()) dao.delete(latest.id)
            if (rows.isNotEmpty()) dao.write(rows)
        }
        return rows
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
            val hasSiglip = current != null && VisualSpace.compatible(current.visualEngineId, autoTagger.visualEngineId) &&
                (current.stageMask and STAGE_SIGLIP) != 0 && current.siglipVec?.let { AiFeatureCodec.validVector(it, 768) } == true
            val hasDino = entity.mediaType != "image" || (
                current != null && VisualSpace.compatible(current.visualEngineId, autoTagger.visualEngineId) &&
                    (current.stageMask and STAGE_DINO) != 0 && current.dinov2Vec?.let { AiFeatureCodec.validVector(it, 1024) } == true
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
                        val vectors = autoTagger.extractPrimaryVectorsForImage(temp)
                        if (!hasDino) dinoVec = vectors?.second
                        vectors?.first
                    }
                } else {
                    if (!hasDino && entity.mediaType == "image") {
                        temp = copyOrDecryptToTemp(entity)
                        dinoVec = autoTagger.extractPrimaryVectorsForImage(temp)?.second
                    }
                    null
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                AppLogger.w("Tagging", "event=vector_backfill_failed type=${failure.javaClass.simpleName}")
                null
            } finally {
                runCatching { temp?.delete() }
            }
            if (taggingCancelled || !awaitTaggingUnpaused()) break
            database.withTransaction {
                val latest = mediaDao.get(entity.id) ?: return@withTransaction
                if (latest.trashedAt != 0L || latest.tagJobRevision() != entity.tagJobRevision()) return@withTransaction
                val base = mediaDao.getAiFeature(entity.id) ?: MediaAiFeatureEntity(mediaId = entity.id)
                val engine = autoTagger.visualEngineId
                val same = VisualSpace.compatible(base.visualEngineId, engine)
                val siglipOut = vec?.takeIf { AiFeatureCodec.validVector(it, 768) }
                    ?: base.siglipVec?.takeIf { same && AiFeatureCodec.validVector(it, 768) }
                val dinoOut = dinoVec?.takeIf { AiFeatureCodec.validVector(it, 1024) }
                    ?: base.dinov2Vec?.takeIf { same && AiFeatureCodec.validVector(it, 1024) }
                if (!same && siglipOut == null && dinoOut == null) return@withTransaction
                val previous = if (same) base.stageMask else base.stageMask and (STAGE_JTP or STAGE_JTP_ATTEMPTED).inv()
                val mask = (previous and (STAGE_SIGLIP or STAGE_DINO).inv()) or STAGE_SIGLIP_ATTEMPTED or
                    (if (entity.mediaType == "image") STAGE_DINO_ATTEMPTED else 0) or
                    (if (siglipOut != null) STAGE_SIGLIP else 0) or (if (dinoOut != null) STAGE_DINO else 0)
                mediaDao.upsertAiFeature(
                    base.copy(
                        siglipVec = siglipOut, dinov2Vec = dinoOut, visualEngineId = engine,
                        sceneVectors = base.sceneVectors.takeIf { same },
                        wdJtpSparse = base.wdJtpSparse.takeIf { same },
                        stageMask = mask, updatedAt = System.currentTimeMillis(),
                    ),
                )
            }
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
    ) {
        val span = (fractionEnd - fractionStart).coerceAtLeast(0f)
        val totalItems = items.size.coerceAtLeast(1)
        for ((idx, entity) in items.withIndex()) {
            if (!awaitTaggingUnpaused()) break
            val latest = if (entity.mediaType == "image") mediaDao.get(entity.id) else null
            val current = latest?.let { mediaDao.getAiFeature(it.id) }
            val cached = current != null && VisualSpace.compatible(current.visualEngineId, autoTagger.visualEngineId) && current.wdJtpSparse != null &&
                (current.stageMask and STAGE_JTP) != 0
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
                    stage = skipReason ?: "构建细节检索索引",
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
                        stage = skipReason ?: "构建细节检索索引",
                    ),
                )
                continue
            }
            var temp: File? = null
            val output = try {
                temp = copyOrDecryptToTemp(latest)
                autoTagger.extractSparseIndex(temp)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                AppLogger.w("Tagging", "event=jtp_backfill_failed type=${failure.javaClass.simpleName}")
                null
            } finally {
                runCatching { temp?.delete() }
            }
            if (output == null) {
                database.withTransaction {
                    val live = mediaDao.get(latest.id) ?: return@withTransaction
                    if (live.trashedAt != 0L || live.tagJobRevision() != latest.tagJobRevision()) return@withTransaction
                    val base = mediaDao.getAiFeature(latest.id) ?: MediaAiFeatureEntity(mediaId = latest.id)
                    mediaDao.upsertAiFeature(
                        base.copy(
                            stageMask = base.stageMask or STAGE_JTP_ATTEMPTED,
                            updatedAt = System.currentTimeMillis(),
                        ),
                    )
                }
                val skipFrac = (fractionStart + ((idx + 1).toFloat() / totalItems) * span)
                    .coerceIn(fractionStart, fractionEnd)
                onProgress(
                    TaggingProgress(
                        processed = idx + 1,
                        total = items.size,
                        fileName = entity.displayName,
                        fraction = skipFrac,
                        phase = "stage3",
                        stage = "构建细节检索索引",
                    ),
                )
                continue
            }

            if (!awaitTaggingUnpaused()) break
            database.withTransaction {
                mediaDao.get(latest.id)?.takeIf {
                    it.trashedAt == 0L && it.tagJobRevision() == latest.tagJobRevision()
                } ?: return@withTransaction
                val now = System.currentTimeMillis()
                val base = mediaDao.getAiFeature(latest.id) ?: MediaAiFeatureEntity(mediaId = latest.id)
                if (!VisualSpace.compatible(base.visualEngineId, autoTagger.visualEngineId)) return@withTransaction
                mediaDao.upsertAiFeature(
                    base.copy(
                        wdJtpSparse = output,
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
                    stage = "构建细节检索索引",
                ),
            )
        }
    }

    /**
     * hotfix.15: one-time legacy tag reconciliation (diagnostic report §3.5).
     *
     * The 3→4 migration backfilled `media_tag` from `tagsJson` with source='auto', so a
     * manual tag that only lives in `tagsJson` cannot be told apart from an automatic one.
     * Run once: every label present in `tagsJson` but missing from `media_tag` is written
     * explicitly as source='manual' (prefer keeping a user tag over losing it), and the
     * completion flag is stored so it never runs again.
     */
    suspend fun reconcileLegacyManualTagsIfNeeded(): Int = withContext(Dispatchers.IO) {
        val prefs = appContext.getSharedPreferences("pictag_migrations", Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_TAG_RECONCILE_DONE, false)) return@withContext 0
        var repairedRows = 0
        var repairedMedia = 0
        var cursor = 0L
        while (true) {
            val next = database.withTransaction {
                val page = mediaDao.mediaTagsJsonPage(cursor, 200)
                if (page.isEmpty()) return@withTransaction null
                val existing = mediaDao.mediaTagsFor(page.map { it.id }).groupBy({ it.mediaId }, { it.tag })
                val inserts = ArrayList<MediaTagEntity>()
                for (row in page) {
                    val present = existing[row.id].orEmpty().toHashSet()
                    val labels = parseTagLabels(row.tagsJson)
                    var added = 0
                    for (label in labels) {
                        if (present.add(label)) {
                            inserts += MediaTagEntity(mediaId = row.id, tag = label, confidence = 1f, source = "manual")
                            added++
                        }
                    }
                    if (added > 0) {
                        repairedMedia++
                        repairedRows += added
                    }
                }
                for (chunk in inserts.chunked(SQL_ID_CHUNK)) mediaDao.insertMediaTags(chunk)
                page.last().id
            } ?: break
            cursor = next
        }
        prefs.edit().putBoolean(KEY_TAG_RECONCILE_DONE, true).apply()
        if (repairedRows > 0) {
            AppLogger.i("TagReconcile", "event=reconciled media=$repairedMedia rows=$repairedRows")
        }
        repairedRows
    }

    private fun parseTagLabels(raw: String): List<String> = try {
        val array = JSONArray(raw)
        (0 until array.length()).mapNotNull { index ->
            array.optString(index).trim().takeIf { it.isNotEmpty() }
        }.distinct()
    } catch (_: Exception) {
        emptyList()
    }

    /**
     * Migrates pre-v1.2.1 mixed-English/awkward tag names in Room & smart albums to v3 pure Chinese,
     * and preloads TagCatalog so UI e621 color coding is warm immediately.
     */
    suspend fun migrateLegacyTagTranslationsIfNeeded(force: Boolean = false) = withContext(Dispatchers.IO) {
        migrationMutex.withLock {
            runCatching { TagCatalog.load(appContext) }
            val prefs = appContext.getSharedPreferences("pictag_migrations", Context.MODE_PRIVATE)
            if (!force && prefs.getBoolean("tag_renames_v10_156_done", false)) {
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
                prefs.edit().putBoolean("tag_renames_v10_156_done", true).apply()
                return@withLock
            }

            // Bounded transactions keep tag JSON, normalized rows and IDs in sync.
            val concepts = database.mediaConceptDao()
            var cursor = 0L
            while (true) {
                val next = database.withTransaction {
                    val batch = mediaDao.translationPage(cursor)
                    if (batch.isEmpty()) return@withTransaction null
                    val rowsByMedia = concepts.tags(batch.map { it.id }).groupBy { it.mediaId }
                    for (entity in batch) {
                        val oldTags = entity.tagList()
                        val newTags = oldTags.map { renames[it] ?: it }.distinct()
                        val oldSupp = entity.suppressedTagList()
                        val newSupp = oldSupp.map { renames[it] ?: it }.distinct()
                        val oldLow = entity.lowConfidenceTagList()
                        val newLow = oldLow.map { item ->
                            val mapped = renames[item.tag] ?: item.tag
                            if (mapped == item.tag) item else item.copy(tag = mapped)
                        }.distinctBy { it.tag }
                        val existingRows = rowsByMedia[entity.id].orEmpty()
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
                            val known = concepts.read(entity.id).map { row ->
                                row.copy(displayName = renames[row.displayName] ?: row.displayName)
                            }
                            mediaDao.updateManualTags(
                                id = entity.id,
                                tagsJson = tagsToJson(newTags),
                                updatedAt = entity.tagsUpdatedAt,
                                taggedAt = entity.taggedAt,
                                tagEntities = mergedByTag.values.toList(),
                                needsReview = entity.needsReview,
                                lowConfidenceTagsJson = lowConfidenceTagsToJson(newLow),
                                suppressedTagsJson = tagsToJson(newSupp),
                            )
                            val mapped = tagDictionary.conceptRows(mergedByTag.values.toList(), known)
                            concepts.delete(entity.id)
                            if (mapped.isNotEmpty()) concepts.write(mapped)
                        }
                    }
                    batch.last().id
                } ?: break
                cursor = next
                kotlinx.coroutines.yield()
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

            prefs.edit().putBoolean("tag_renames_v10_156_done", true).apply()
        }
    }

    data class AiBackfillSummary(
        val total: Int,
        val processed: Int,
        val cancelled: Boolean,
    )

    /** Validate half floats too. A zero vector has the right byte count but cannot be searched. */
    suspend fun missingSearchIds(engineId: String): Set<Long> = withContext(Dispatchers.IO) {
        val engines = VisualSpace.engines(VisualSpace.selected(engineId))
        val missing = linkedSetOf<Long>()
        var cursor = 0L
        while (true) {
            val page = mediaDao.indexProbe(cursor, engines)
            if (page.isEmpty()) break
            for (entry in page) {
                if (entry.vector == null || !AiFeatureCodec.validVector(entry.vector, 768)) missing += entry.id
            }
            cursor = page.last().id
            kotlinx.coroutines.yield()
        }
        missing
    }

    internal suspend fun backfillJobBatch(
        jobId: String,
        ids: List<Long>,
        options: TaggingOptions,
        session: TaggingSession,
        onProgress: (TaggingProgress) -> Unit,
    ): TaggingSummary = withContext(Dispatchers.IO) {
        autoTagger.configure(options)
        val active = mediaDao.activeMediaByIds(ids).associateBy { it.id }
        val claimed = ids.mapNotNull { id ->
            val entity = active[id]
            if (entity != null && tagJobs.claim(jobId, id, entity.tagJobRevision(), session.leaseId, System.currentTimeMillis()) == 1) {
                entity
            } else {
                if (tagJobs.skip(jobId, listOf(id), System.currentTimeMillis()) == 1) {
                    session.onItemFinished(TaggingItemOutcome.SKIPPED)
                }
                null
            }
        }
        if (claimed.isEmpty()) return@withContext TaggingSummary(0, 0, emptyList())
        val images = claimed.filter { it.mediaType == "image" }
        val dinoReady = images.isNotEmpty() && autoTagger.ensureDinoVisionOnly {}
        if (autoTagger.ensureSiglipVisionOnly {} || dinoReady) runStage2SiglipBatch(claimed, onProgress)
        if (options.enableFurryJtp && images.isNotEmpty() && !session.isCancelRequested && autoTagger.ensureJtp3Only {}) {
            runStage3JtpBatch(images, onProgress)
        }
        var success = 0
        var failures = 0
        for (item in claimed) {
            if (!awaitTaggingUnpaused(session)) break
            val state = database.withTransaction {
                val current = mediaDao.get(item.id)
                val feature = mediaDao.getAiFeature(item.id)
                val state = when {
                    current == null || current.trashedAt != 0L || current.tagJobRevision() != item.tagJobRevision() -> "skipped"
                    feature == null || !VisualSpace.compatible(feature.visualEngineId, autoTagger.visualEngineId) || feature.siglipVec?.let { AiFeatureCodec.validVector(it, 768) } != true -> "failed"
                    item.mediaType == "image" && feature.dinov2Vec?.let { AiFeatureCodec.validVector(it, 1024) } != true -> "failed"
                    item.mediaType == "image" && options.enableFurryJtp &&
                        (feature.wdJtpSparse == null || feature.stageMask and STAGE_JTP == 0) -> "failed"
                    else -> "done"
                }
                if (tagJobs.settle(jobId, item.id, session.leaseId, state, System.currentTimeMillis()) == 1) state else null
            }
            when (state) {
                "done" -> { success++; session.onItemFinished(TaggingItemOutcome.TAGGED) }
                "failed" -> { failures++; session.onItemFinished(TaggingItemOutcome.FAILED) }
                "skipped" -> session.onItemFinished(TaggingItemOutcome.SKIPPED)
            }
        }
        TaggingSummary(success, failures, emptyList(), cancelled = session.isCancelRequested)
    }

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
    @Volatile private var retiringWorker: ExecutorService? = null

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
            retiringWorker = toShutdown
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
        checkpoint: ByteArray? = null,
        itemToken: String? = null,
        onStage: (stage: String, itemFraction: Float) -> Unit,
    ): TaggingResult {
        val lastProgressAt = AtomicLong(SystemClock.elapsedRealtime())
        val abandoned = AtomicBoolean(false)
        val executor = acquireTaggingWorkerExecutor()
        val future = executor.submit<TaggingResult> {
            var temp: File? = null
            TaggingDiagnostics.beginItem(itemToken)
            try {
                TaggingDiagnostics.workerEvent("source_open")
                if (entity.mediaType == "video") {
                    if (entity.isExternalLink) {
                        val uri = Uri.parse(entity.sourceUri)
                        lastProgressAt.set(SystemClock.elapsedRealtime())
                        autoTagger.tagVideoUri(
                            uri,
                            entity.displayName,
                            entity.durationMs,
                            checkpoint = checkpoint,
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
                                    checkpoint = checkpoint,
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
                                checkpoint = checkpoint,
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
                    TaggingDiagnostics.workerEvent("decrypt_end")
                    autoTagger.tagImage(temp, entity.displayName) { stage, fraction ->
                        if (!abandoned.get()) {
                            lastProgressAt.set(SystemClock.elapsedRealtime())
                            onStage(stage, 0.30f + fraction * 0.68f)
                        }
                    }
                }
            } finally {
                TaggingDiagnostics.endItem()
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
        val temp = File.createTempFile("tag_${entity.id}_", if (isGif) ".gif" else ".img", appContext.cacheDir)
        try {
            resolver.openInputStream(uri)?.use { input ->
                temp.outputStream().use { out -> input.copyTo(out, 64 * 1024) }
            } ?: throw IllegalStateException("无法读取外链原图（可能已被移动或删除）")
            onProgress(1f)
            return temp
        } catch (error: Throwable) {
            temp.delete()
            throw error
        }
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
        val temp = File.createTempFile("tag_${entity.id}_", ".$extension", appContext.cacheDir)
        try {
            decryptFile(source, temp, onProgress)
            return temp
        } catch (error: Throwable) {
            temp.delete()
            throw error
        }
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
            backfillConcepts()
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
        val keepIds = requests.mapTo(HashSet()) { it.keepId }
        val considered = requests.flatMap { it.removeIds }.toSet()
        val reasons = linkedSetOf<String>()
        val accepted = LinkedHashMap<Long, Pair<MediaEntity, MediaEntity>>()
        val current = currentCoroutineContext()
        val liveHashes = HashMap<Long, String?>()
        suspend fun sourceIsCurrent(item: MediaEntity): Boolean {
            if (!liveHashes.containsKey(item.id)) {
                liveHashes[item.id] = hashDuplicateSource(item) { current.ensureActive() }
            }
            return !item.contentHash.isNullOrBlank() && liveHashes[item.id] == item.contentHash
        }

        for (request in requests) {
            current.ensureActive()
            if (request.evidence == DuplicateEvidence.VISUAL_NEAR) {
                reasons += "视觉近似结果不允许清理"
                continue
            }
            val keep = mediaDao.get(request.keepId)
            if (keep == null || keep.trashedAt != 0L || !sourceIsCurrent(keep)) {
                reasons += "保留项不可读取或原文件已变化，请重扫"
                continue
            }
            for (id in request.removeIds.distinct()) {
                if (id in keepIds) {
                    reasons += "已保护其他组选择保留的项目"
                    continue
                }
                if (id in accepted) continue
                val item = mediaDao.get(id)
                val matches = item != null && item.trashedAt == 0L && when (request.evidence) {
                    DuplicateEvidence.BYTE_IDENTICAL -> keep.contentHash == item.contentHash
                    DuplicateEvidence.NORMALIZED_PIXEL_IDENTICAL ->
                        isCurrentPixelEvidence(keep) && isCurrentPixelEvidence(item) && keep.pixelHash == item.pixelHash
                    DuplicateEvidence.VISUAL_NEAR -> false
                }
                if (item == null || !matches || !sourceIsCurrent(item)) {
                    reasons += "项目不可读取或证据已变化，请重扫"
                    continue
                }
                accepted[id] = keep to item
            }
        }

        val moved = database.withTransaction {
            val ids = accepted.filter { (_, pair) ->
                val (keep, item) = pair
                matchesDuplicateSnapshot(keep, mediaDao.get(keep.id)) &&
                    matchesDuplicateSnapshot(item, mediaDao.get(item.id))
            }.keys.toList()
            if (ids.size < accepted.size) reasons += "数据库中的媒体版本已变化，请重扫"
            for (batch in ids.chunked(SQL_ID_CHUNK)) mediaDao.moveToTrash(batch, System.currentTimeMillis())
            ids.size
        }
        DuplicateCleanupResult(moved, considered.size - moved, reasons.toList())
    }

    private fun matchesDuplicateSnapshot(old: MediaEntity, current: MediaEntity?): Boolean =
        current != null && current.trashedAt == 0L &&
            old.contentHash == current.contentHash && old.sizeBytes == current.sizeBytes &&
            old.encryptedName == current.encryptedName && old.sourceUri == current.sourceUri &&
            old.pixelHash == current.pixelHash && old.pixelHashStatus == current.pixelHashStatus &&
            old.pixelHashAlgorithm == current.pixelHashAlgorithm && old.pixelHashVersion == current.pixelHashVersion &&
            old.pixelHashSourceVersion == current.pixelHashSourceVersion

    private fun hashDuplicateSource(entity: MediaEntity, checkCancelled: () -> Unit): String? {
        val digest = MessageDigest.getInstance("SHA-256")
        return try {
            if (entity.isExternalLink) {
                val uri = Uri.parse(entity.sourceUri)
                resolver.openInputStream(uri)?.use { input ->
                    val buffer = ByteArray(128 * 1024)
                    while (true) {
                        checkCancelled()
                        val n = input.read(buffer)
                        if (n < 0) break
                        digest.update(buffer, 0, n)
                    }
                } ?: return null
            } else {
                if (entity.encryptedName.isBlank()) return null
                File(mediaDir, entity.encryptedName).inputStream().use { input ->
                    crypto.decrypt(input, object : OutputStream() {
                        override fun write(value: Int) = digest.update(value.toByte())
                        override fun write(bytes: ByteArray, offset: Int, length: Int) = digest.update(bytes, offset, length)
                    }) { checkCancelled() }
                }
            }
            digest.digest().toHex()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    private fun isCurrentPixelEvidence(item: MediaEntity): Boolean =
        item.trashedAt == 0L && item.mediaType == "image" && item.pixelHashStatus == PixelHashStatus.DONE &&
            item.pixelHashAlgorithm == PixelHash.ALGORITHM_ID && item.pixelHashVersion == PixelHash.VERSION &&
            !item.pixelHash.isNullOrBlank() && !item.contentHash.isNullOrBlank() &&
            item.pixelHashSourceVersion == PixelHash.sourceVersionOf(item.contentHash)

    suspend fun findExactDuplicates(hash: String): List<MediaEntity> = withContext(Dispatchers.IO) {
        if (hash.isBlank()) emptyList() else mediaDao.findAllByHash(hash)
    }

    private suspend fun nearDuplicateDescriptor(entity: MediaEntity): FloatArray? {
        val thumbnail = loadAnalysisThumbnail(entity) ?: loadSeriesAnalysisImage(entity) ?: return null
        try {
            val side = MangaContinuityAnalyzer.BLOCK_SIDE
            val scaled = Bitmap.createScaledBitmap(thumbnail, side, side, true)
            try {
                val pixels = IntArray(side * side)
                scaled.getPixels(pixels, 0, side, 0, 0, side, side)
                return MangaContinuityAnalyzer.describeBlocks(pixels)
            } finally {
                if (scaled !== thumbnail) scaled.recycle()
            }
        } finally {
            thumbnail.recycle()
        }
    }

    private fun verifiedVisualNear(a: FloatArray?, b: FloatArray?, includeFineDiff: Boolean = false): Boolean {
        if (a == null || b == null) return false
        val diff = MangaContinuityAnalyzer.verifyDescriptors(a, b)
        // A similar thumbnail can propose a variant, never authorize a deletion.
        return if (diff.isVerifiedFineDiff) includeFineDiff else diff.isExactDuplicate
    }

    suspend fun findSimilarMedia(
        entity: MediaEntity,
        maxDistance: Int = PerceptualHash.DEFAULT_SIMILAR_MAX_DISTANCE,
    ): List<SimilarMediaMatch> = withContext(Dispatchers.IO) {
        val targetHash = entity.perceptualHash ?: return@withContext emptyList()
        val targetDescriptor = if (entity.mediaType == "image") {
            nearDuplicateDescriptor(entity) ?: return@withContext emptyList()
        } else null
        val matches = mediaDao.withPerceptualHashes()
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
        if (targetDescriptor == null) return@withContext matches
        // Cap thumbnail work on an interactive single-image request.
        val verified = ArrayList<SimilarMediaMatch>()
        for (match in matches.take(96)) {
            ensureActive()
            val other = match.entity
            if (other.mediaType != "image") continue
            if (!SeriesClusterDetector.P1Similarity.isExactDuplicate(
                    aspectA = if (entity.width > 0 && entity.height > 0) entity.width.toFloat() / entity.height else 0f,
                    aspectB = if (other.width > 0 && other.height > 0) other.width.toFloat() / other.height else 0f,
                    phashDistance = match.distance,
                )
            ) continue
            if (verifiedVisualNear(targetDescriptor, nearDuplicateDescriptor(other))) verified.add(match)
        }
        verified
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
    ): List<DuplicateScanGroup> = scanExactDuplicateGroups() + scanVisualNearGroups(maxDistance)

    data class ExactDuplicateReview(val groups: List<DuplicateScanGroup>, val pendingPixelEvidence: Int)

    suspend fun scanExactDuplicatesForReview(refreshSmallBacklog: Boolean): ExactDuplicateReview = withContext(Dispatchers.IO) {
        val initial = mediaDao.pixelHashBackfillWindow(PixelHash.VERSION).total
        // Small libraries or just a few new imports should not silently miss exact pixel matches.
        // Keep larger migrations explicit and cancellable via the existing backfill control.
        if (refreshSmallBacklog && initial in 1..8) backfillPixelHashes(limit = initial)
        ExactDuplicateReview(scanExactDuplicateGroups(), mediaDao.pixelHashBackfillWindow(PixelHash.VERSION).total)
    }

    suspend fun scanExactDuplicateGroups(): List<DuplicateScanGroup> = withContext(Dispatchers.IO) {
        val all = mediaDao.allOnce().filter { it.trashedAt == 0L }
        val byContent = all.filter { !it.contentHash.isNullOrBlank() }.groupBy { it.contentHash }
        val byteGroups = byContent.values.filter { it.size > 1 }
        val pixelGroups = byContent.values.asSequence()
            .mapNotNull { duplicates -> duplicates.filter(::isCurrentPixelEvidence).minByOrNull { it.id } }
            .groupBy { it.pixelHash }.values.filter { it.size > 1 }
        (byteGroups.map { members ->
            DuplicateScanGroup(true, 100, members.sortedBy { it.id }, DuplicateEvidence.BYTE_IDENTICAL)
        } + pixelGroups.map { members ->
            DuplicateScanGroup(true, 100, members.sortedBy { it.id }, DuplicateEvidence.NORMALIZED_PIXEL_IDENTICAL)
        }).sortedByDescending { it.items.size }
    }

    suspend fun scanVisualNearGroups(
        maxDistance: Int = PerceptualHash.DEFAULT_SIMILAR_MAX_DISTANCE,
        includeFineDiff: Boolean = false,
        onProgress: (Int, Int) -> Unit = { _, _ -> },
    ): List<DuplicateScanGroup> = withContext(Dispatchers.IO) {
        require(maxDistance in 0..PerceptualHash.VALID_BITS)
        val images = SeriesOrganizerPolicy.uniqueImages(mediaDao.allActiveImagesOnce()) {
            if (isCurrentPixelEvidence(it)) it.pixelHash else null
        }.sortedWith(compareBy({ it.takenAt }, { it.id }))
        val storedBlocks = mediaDao.activeImageBlockHashes().associate { it.mediaId to it.blockHash }
        val blockCache = HashMap<Long, ByteArray?>()
        val hashes = LongArray(images.size)
        val aspects = DoubleArray(images.size)
        val candidates = VisualNearCandidateIndex(maxDistance, images.size)
        val verified = LinkedHashMap<Int, MutableMap<Int, Int>>()
        val detailCache = object : LinkedHashMap<Int, FloatArray?>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, FloatArray?>?): Boolean = size > 384
        }
        suspend fun detailOf(index: Int): FloatArray? {
            if (detailCache.containsKey(index)) return detailCache[index]
            return nearDuplicateDescriptor(images[index]).also { detailCache[index] = it }
        }

        fun aspectOf(entity: MediaEntity): Double =
            if (entity.width > 0 && entity.height > 0) ln(entity.width.toDouble() / entity.height) else Double.NaN

        suspend fun cacheAnalysis(entity: MediaEntity, block: ByteArray, hash: String? = null) {
            database.withTransaction {
                val current = mediaDao.get(entity.id) ?: return@withTransaction
                if (current.trashedAt != 0L || current.tagJobRevision() != entity.tagJobRevision() ||
                    current.encryptedThumbName != entity.encryptedThumbName
                ) return@withTransaction
                if (hash != null && current.perceptualHash == entity.perceptualHash) {
                    mediaDao.setPerceptualHash(entity.id, hash)
                }
                val base = mediaDao.getAiFeature(entity.id) ?: MediaAiFeatureEntity(mediaId = entity.id)
                if ((base.blockHash?.size ?: 0) < 74) {
                    mediaDao.upsertAiFeature(base.copy(blockHash = block, updatedAt = System.currentTimeMillis()))
                }
            }
        }

        suspend fun blockOf(index: Int): ByteArray? {
            val entity = images[index]
            storedBlocks[entity.id]?.takeIf { it.size >= 74 }?.let { return it }
            if (!blockCache.containsKey(entity.id)) {
                val thumbnail = loadAnalysisThumbnail(entity) ?: loadSeriesAnalysisImage(entity)
                blockCache[entity.id] = if (thumbnail == null) null else try {
                    AiFeatureCodec.computeBlockSignature(thumbnail).also { cacheAnalysis(entity, it) }
                } finally {
                    thumbnail.recycle()
                }
            }
            return blockCache[entity.id]
        }

        for ((i, image) in images.withIndex()) {
            ensureActive()
            if (i % 64 == 0) onProgress(i, images.size)
            var hash = PerceptualHash.parseHex(image.perceptualHash)
            if (hash == null) {
                val thumb = loadAnalysisThumbnail(image) ?: loadSeriesAnalysisImage(image) ?: continue
                try {
                    val block = AiFeatureCodec.computeBlockSignature(thumb)
                    val hex = PerceptualHash.computeFromBitmap(thumb)
                    blockCache[image.id] = block
                    hash = PerceptualHash.parseHex(hex)
                    cacheAnalysis(image, block, hex)
                } finally {
                    thumb.recycle()
                }
            }
            if (hash == null || (hash ushr 63) != 0L || PerceptualHash.isDegenerateHash(hash)) continue
            hashes[i] = hash
            aspects[i] = aspectOf(image)

            if (!aspects[i].isFinite()) continue
            for (peer in candidates.possibleAnchors(hash, i)) {
                ensureActive()
                val distance = java.lang.Long.bitCount(hash xor hashes[peer])
                if (distance <= maxDistance && abs(aspects[i] - aspects[peer]) <= 0.06 &&
                    AiFeatureCodec.nearDuplicateStructureMatches(blockOf(i), blockOf(peer)) &&
                    verifiedVisualNear(detailOf(i), detailOf(peer), includeFineDiff)
                ) {
                    verified.getOrPut(peer) { linkedMapOf() }[i] = distance
                }
            }
            candidates.add(hash, i)
        }

        // A displayed group contains only directly verified pairs. Edges that do not
        // fit the same group remain visible in a separate group with their own anchor.
        val covered = HashMap<Int, MutableSet<Int>>()
        val groups = ArrayList<DuplicateScanGroup>()
        for ((anchor, neighbors) in verified) {
            ensureActive()
            val members = mutableListOf(anchor)
            var furthest = 0
            fun edge(a: Int, b: Int): Int? = verified[minOf(a, b)]?.get(maxOf(a, b))
            fun emit() {
                if (members.size < 2) return
                for (member in members) {
                    covered.getOrPut(member) { HashSet() }.addAll(members.filter { it > member })
                }
                groups += DuplicateScanGroup(
                    isExact = false,
                    similarityPercent = PerceptualHash.similarityPercent(furthest),
                    items = members.map { images[it] },
                    evidence = DuplicateEvidence.VISUAL_NEAR,
                )
                members.subList(1, members.size).clear()
                furthest = 0
            }
            for ((peer, distance) in neighbors) {
                if (covered[anchor]?.contains(peer) == true) continue
                val inside = members.map { edge(it, peer) }
                if (inside.any { it == null }) emit()
                else furthest = maxOf(furthest, inside.filterNotNull().maxOrNull() ?: 0)
                members.add(peer)
                furthest = maxOf(furthest, distance)
            }
            emit()
        }
        groups.sortedByDescending { it.items.size }
    }

    /**
     * Checkpoint exact pixel evidence in small transactions and advance by media ID.
     * Failed rows are eligible on the next run without blocking later IDs in this one.
     */
    data class PixelProgress(
        val checked: Int, val total: Int, val success: Int, val failed: Int, val unsupported: Int, val changed: Int,
    )

    @Volatile internal var galleryScrolling = false

    suspend fun backfillAllPixelHashes(
        batchSize: Int = 16,
        onCounts: (PixelProgress) -> Unit = {},
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): Int = backfillPixelHashesInOrder(batchSize, Int.MAX_VALUE, onProgress, onCounts)

    suspend fun backfillPixelHashes(
        limit: Int = 200,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): Int = backfillPixelHashesInOrder(16, limit, onProgress)

    private suspend fun backfillPixelHashesInOrder(
        batchSize: Int,
        limit: Int,
        onProgress: (Int, Int) -> Unit,
        onCounts: (PixelProgress) -> Unit = {},
    ): Int = withContext(Dispatchers.IO) {
        val window = mediaDao.pixelHashBackfillWindow(PixelHash.VERSION)
        val total = minOf(window.total, limit)
        if (total <= 0) return@withContext 0
        onProgress(0, total)
        val workContext = currentCoroutineContext()
        var cursor = 0L
        var processed = 0
        var written = 0
        var success = 0
        var failed = 0
        var unsupported = 0
        val reusable = object : LinkedHashMap<String, PixelHash.Result.Ok>() {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, PixelHash.Result.Ok>?): Boolean = size > 512
        }

        while (processed < limit && cursor < window.lastId) {
            ensureActive()
            val batch = mediaDao.mediaMissingPixelHash(
                version = PixelHash.VERSION,
                afterId = cursor,
                lastId = window.lastId,
                limit = minOf(batchSize.coerceIn(1, 32), limit - processed),
            )
            if (batch.isEmpty()) break
            val results = batch.map { entity ->
                ensureActive()
                while (galleryScrolling) delay(120)
                val hash = entity.contentHash?.takeIf { !entity.isExternalLink && it.length == 64 }
                val evidence = hash?.let(reusable::get) ?: computeExactPixelEvidence(entity) { workContext.ensureActive() }
                if (hash != null && evidence is PixelHash.Result.Ok) reusable[hash] = evidence
                entity to evidence
            }
            written += database.withTransaction {
                results.sumOf { (entity, result) ->
                    val (status, error) = when (result) {
                        is PixelHash.Result.Ok -> PixelHashStatus.DONE to PixelHashError.NONE
                        is PixelHash.Result.Unsupported -> PixelHashStatus.UNSUPPORTED to result.error
                        is PixelHash.Result.Failed -> PixelHashStatus.FAILED to result.error
                    }
                    mediaDao.setPixelHash(
                        id = entity.id,
                        hash = (result as? PixelHash.Result.Ok)?.hash,
                        algorithm = PixelHash.ALGORITHM_ID,
                        version = PixelHash.VERSION,
                        status = status,
                        error = error,
                        sourceVersion = PixelHash.sourceVersionOf(entity.contentHash),
                        expectedContentHash = entity.contentHash,
                        expectedEncryptedName = entity.encryptedName,
                        expectedSourceUri = entity.sourceUri,
                    ).also { changed ->
                        if (changed == 1) when (result) {
                            is PixelHash.Result.Ok -> success++
                            is PixelHash.Result.Failed -> failed++
                            is PixelHash.Result.Unsupported -> unsupported++
                        }
                    }
                }
            }
            cursor = batch.last().id
            processed += batch.size
            onCounts(PixelProgress(processed, total, success, failed, unsupported, processed - written))
            onProgress(processed, maxOf(total, processed))
        }
        written
    }

    private fun computeExactPixelEvidence(
        entity: MediaEntity,
        checkCancelled: () -> Unit,
    ): PixelHash.Result {
        if (entity.mimeType.equals("image/gif", ignoreCase = true)) {
            return PixelHash.Result.Unsupported(PixelHashError.ANIMATED)
        }
        return try {
            checkCancelled()
            if (entity.isExternalLink) {
                val uri = Uri.parse(entity.sourceUri)
                if (hashDuplicateSource(entity, checkCancelled) != entity.contentHash || entity.contentHash.isNullOrBlank()) {
                    return PixelHash.Result.Failed(PixelHashError.UNREADABLE)
                }
                return PixelHash.computeFromStream(checkCancelled) { resolver.openInputStream(uri) }
            }
            val temp = decryptToTemp(entity) { checkCancelled() }
            try {
                PixelHash.compute(temp, checkCancelled)
            } finally {
                temp.delete()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: OutOfMemoryError) {
            PixelHash.Result.Failed(PixelHashError.OUT_OF_MEMORY)
        } catch (_: Exception) {
            PixelHash.Result.Failed(PixelHashError.UNREADABLE)
        }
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
    suspend fun reconcileOrphanMediaFiles(olderThan: Long = Long.MAX_VALUE): Int = withContext(Dispatchers.IO) {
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
                if (file.name in referenced || file.lastModified() >= olderThan) return@forEach
                if (mediaDao.referencesFile(file.name)) return@forEach
                // 半截临时文件可以直接隔离；正式文件只有未被引用时才隔离。
                val dest = File(quarantine, "${System.currentTimeMillis()}_${file.name}")
                runCatching { file.renameTo(dest) }.getOrDefault(false).let { ok ->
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

    private fun computeSampleSize(
        outWidth: Int,
        outHeight: Int,
        maxSize: Int,
        preserveTallDetail: Boolean,
    ): Int {
        val ratio = maxOf(outWidth, outHeight).toFloat() / minOf(outWidth, outHeight).coerceAtLeast(1)
        val effectiveMax = if (preserveTallDetail && ratio >= 2.4f) maxOf(maxSize, 4096) else maxSize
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

    private fun decodeSampledBitmap(file: File, maxSize: Int, preserveTallDetail: Boolean = true): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val options = BitmapFactory.Options().apply {
            inSampleSize = computeSampleSize(bounds.outWidth, bounds.outHeight, maxSize, preserveTallDetail)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bitmap = BitmapFactory.decodeFile(file.absolutePath, options) ?: return null
        return applyExifRotation(file, bitmap)
    }

    private fun decodeSampledUri(uri: Uri, maxSize: Int, preserveTallDetail: Boolean = true): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val options = BitmapFactory.Options().apply {
            inSampleSize = computeSampleSize(bounds.outWidth, bounds.outHeight, maxSize, preserveTallDetail)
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
        private const val KEY_TAG_RECONCILE_DONE = "tag_reconcile_manual_v1_done"
        private const val TAG_INACTIVITY_TIMEOUT_MS = 120_000L
        private const val TAG_MAX_ITEM_TIMEOUT_MS = 15 * 60_000L
        internal const val MAX_CONSECUTIVE_FAILURES = 8

        /** SQLite 单条语句的绑定变量上限是 999，按 500 分批查 id 集合。 */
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
