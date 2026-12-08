package com.pictag.app

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.os.StatFs
import android.os.SystemClock
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.PagingData
import androidx.paging.cachedIn
import androidx.paging.map
import com.pictag.app.data.AlbumWithItems
import com.pictag.app.data.AiFeatureSummary
import com.pictag.app.data.BatchAlbumCreateRequest
import com.pictag.app.data.BatchAlbumCreateResult
import com.pictag.app.data.DuplicateScanGroup
import com.pictag.app.data.ImportCoordinator
import com.pictag.app.data.ImportMediaCategory
import com.pictag.app.data.ImportStorageMode
import com.pictag.app.data.MediaEntity
import com.pictag.app.data.MediaFilterState
import com.pictag.app.data.MediaFormatClassifier
import com.pictag.app.data.PerceptualHash
import com.pictag.app.data.MediaItem
import com.pictag.app.data.PendingImport
import com.pictag.app.data.PlaybackVideoSource
import com.pictag.app.data.SemanticSearchHit
import com.pictag.app.data.SimilarMediaMatch
import com.pictag.app.data.SmartAlbum
import com.pictag.app.data.StorageSlimPreview
import com.pictag.app.data.StorageSlimResult
import com.pictag.app.data.TRASH_RETENTION_DAYS
import com.pictag.app.data.TaggingFailureItem
import com.pictag.app.data.TaggingOptions
import com.pictag.app.data.TaggingRuntime
import com.pictag.app.data.TaggingProgress
import com.pictag.app.data.TaggingSummary
import com.pictag.app.data.TaggingTimeoutException
import com.pictag.app.data.VaultStats
import com.pictag.app.data.ViewedMediaEntry
import com.pictag.app.data.toUi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

@Immutable
data class TransferUiState(
    val running: Boolean = false,
    val paused: Boolean = false,
    val fraction: Float = 0f,
    val label: String = "",
    val stage: String = "",
    val phase: String = "",
    val currentFileName: String = "",
    val processed: Int = 0,
    val total: Int = 0,
    val etaText: String? = null,
    val message: String? = null,
    val failures: List<TaggingFailureItem> = emptyList(),
    val failedCount: Int = 0,
)

enum class TaggingAlertKind {
    COMPLETED_WITH_FAILURES,
    CONSECUTIVE_FAILURE_ABORT,
    FATAL_ERROR,
}

@Immutable
data class TaggingAlertState(
    val kind: TaggingAlertKind,
    val title: String,
    val message: String,
    val taggedCount: Int = 0,
    val failedCount: Int = 0,
    val timedOutCount: Int = 0,
    val consecutiveFailures: Int = 0,
    val canRetryFailed: Boolean = false,
    val errorReportLogged: Boolean = false,
    val failures: List<TaggingFailureItem> = emptyList(),
)

@Stable
@OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
class GalleryViewModel(application: Application) : AndroidViewModel(application) {
    private val container = (application as PicTagApplication).container
    private val repository = container.repository

    private val _decoyMode = MutableStateFlow(false)
    val decoyMode: StateFlow<Boolean> = _decoyMode.asStateFlow()

    private val _galleryFilter = MutableStateFlow(MediaFilterState())
    private val _favoritesFilter = MutableStateFlow(MediaFilterState(favoritesOnly = true))
    private val _optimisticFavorites = MutableStateFlow<Map<Long, Boolean>>(emptyMap())

    /**
     * #14 乐观收藏状态。
     *
     * 这里**不能**把它 combine 进 PagingData：每点一次赞都会生成一条新的 PagingData，
     * `LazyPagingItems` 会把整条流当成新一代重新收集（列表瞬间清空再回填 = 页面乱飞）。
     * 现在只作为渲染层的单条覆盖，卡片原地换图标，列表本身不重建。
     */
    val optimisticFavorites: StateFlow<Map<Long, Boolean>> = _optimisticFavorites.asStateFlow()

    private val basePagedGallery: Flow<PagingData<MediaItem>> = combine(_decoyMode, _galleryFilter) { decoy, filter ->
        decoy to filter
    }
        .distinctUntilChanged()
        .flatMapLatest { (decoy, filter) ->
            if (decoy) flowOf(PagingData.empty())
            else repository.pagedMedia(filter).map { paging -> paging.map { it.toUi() } }
        }
        .cachedIn(viewModelScope)

    val pagedGallery: Flow<PagingData<MediaItem>> = basePagedGallery

    private val basePagedFavorites: Flow<PagingData<MediaItem>> = combine(_decoyMode, _favoritesFilter) { decoy, filter ->
        decoy to filter
    }
        .distinctUntilChanged()
        .flatMapLatest { (decoy, filter) ->
            if (decoy) flowOf(PagingData.empty())
            else repository.pagedMedia(filter).map { paging -> paging.map { it.toUi() } }
        }
        .cachedIn(viewModelScope)

    val pagedFavorites: Flow<PagingData<MediaItem>> = basePagedFavorites

    val galleryFilteredCount: StateFlow<Int> = combine(_decoyMode, _galleryFilter) { decoy, filter ->
        decoy to filter
    }
        .distinctUntilChanged()
        .flatMapLatest { (decoy, filter) ->
            if (decoy) flowOf(0) else repository.observeFilteredCount(filter)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    val favoritesFilteredCount: StateFlow<Int> = combine(_decoyMode, _favoritesFilter) { decoy, filter ->
        decoy to filter
    }
        .distinctUntilChanged()
        .flatMapLatest { (decoy, filter) ->
            if (decoy) flowOf(0) else repository.observeFilteredCount(filter)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    val tagCounts: StateFlow<Map<String, Int>> = _decoyMode
        .flatMapLatest { decoy -> if (decoy) flowOf(emptyMap()) else repository.tagCounts }
        .debounce(150)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    val aiFeatureSummaries: StateFlow<Map<Long, AiFeatureSummary>> = _decoyMode
        .flatMapLatest { decoy -> if (decoy) flowOf(emptyMap()) else repository.aiFeatureSummaries }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    val favoriteCount: StateFlow<Int> = _decoyMode
        .flatMapLatest { decoy -> if (decoy) flowOf(0) else repository.favoriteCount }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    val vaultStats: StateFlow<VaultStats> = _decoyMode
        .flatMapLatest { decoy -> if (decoy) flowOf(VaultStats()) else repository.vaultStats }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), VaultStats())

    private val _trash = MutableStateFlow<List<MediaEntity>>(emptyList())
    val trash: StateFlow<List<MediaEntity>> = _trash.asStateFlow()

    private val _albums = MutableStateFlow<List<AlbumWithItems>>(emptyList())
    val albums: StateFlow<List<AlbumWithItems>> = _albums.asStateFlow()

    val smartAlbums: StateFlow<List<SmartAlbum>> = _decoyMode
        .flatMapLatest { decoy -> if (decoy) flowOf(emptyList()) else repository.smartAlbums }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val viewHistory: StateFlow<List<ViewedMediaEntry>> = _decoyMode
        .flatMapLatest { decoy ->
            if (decoy) {
                flowOf(emptyList())
            } else {
                repository.observeViewHistoryWithTime(50).map { rows ->
                    rows.map { row -> ViewedMediaEntry(row.media.toUi(), row.viewedAt) }
                }
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _vaultArchiveState = MutableStateFlow(TransferUiState())
    val vaultArchiveState: StateFlow<TransferUiState> = _vaultArchiveState.asStateFlow()

    private val _importState = MutableStateFlow(TransferUiState())
    val importState: StateFlow<TransferUiState> = _importState.asStateFlow()

    /** P0 #3/#7：选图/文件夹扫描的即时反馈，点击后同一个调用栈内就会更新。 */
    private val _importScanState = MutableStateFlow(TransferUiState())
    val importScanState: StateFlow<TransferUiState> = _importScanState.asStateFlow()

    /** P0 #1：导入唯一互斥锁，防止连续点击启动第二条导入协程。 */
    private val importCoordinator = ImportCoordinator()
    private val importPaused = AtomicBoolean(false)
    private var importJob: Job? = null

    /** #2：生产者-消费者打标流水线；导入落库小批后立刻推给消费者。 */
    private var importTagBatches = Channel<List<Long>>(Channel.UNLIMITED)
    private var importTagConsumer: Job? = null

    private val _exportState = MutableStateFlow(TransferUiState())
    val exportState: StateFlow<TransferUiState> = _exportState.asStateFlow()

    private val _taggingState = MutableStateFlow(TransferUiState())
    val taggingState: StateFlow<TransferUiState> = _taggingState.asStateFlow()

    private val _maintenanceState = MutableStateFlow(TransferUiState())
    val maintenanceState: StateFlow<TransferUiState> = _maintenanceState.asStateFlow()

    private val _taggingAlert = MutableStateFlow<TaggingAlertState?>(null)
    val taggingAlert: StateFlow<TaggingAlertState?> = _taggingAlert.asStateFlow()

    private val _diagnostics = MutableStateFlow<String?>(null)
    val diagnostics: StateFlow<String?> = _diagnostics.asStateFlow()

    private val _deletePromptUris = MutableStateFlow<List<Uri>>(emptyList())
    val deletePromptUris: StateFlow<List<Uri>> = _deletePromptUris.asStateFlow()

    private val _pendingImport = MutableStateFlow<PendingImport?>(null)
    val pendingImport: StateFlow<PendingImport?> = _pendingImport.asStateFlow()

    private val _moveOriginalUris = MutableStateFlow<List<Uri>>(emptyList())
    val moveOriginalUris: StateFlow<List<Uri>> = _moveOriginalUris.asStateFlow()

    private var lastTaggingOptions = TaggingOptions()

    @Volatile
    private var encryptionOptimized = false

    private val favoriteOpCounter = AtomicLong(0L)
    private val favoriteOpSeq = ConcurrentHashMap<Long, Long>()

    private val _databaseError = MutableStateFlow<String?>(null)
    val databaseError: StateFlow<String?> = _databaseError.asStateFlow()

    init {
        TaggingRuntime.bind(getApplication(), repository)
        // P0 #3：打标跑在进程级 TaggingRuntime.scope 里，界面重建后这里恢复进度，
        // 用户切回前台能立刻看到真实进度，而不是"任务消失/从 0 开始"。
        TaggingRuntime.latest()?.let { snapshot ->
            if (snapshot.running) _taggingState.value = snapshot
        }
        TaggingRuntime.latestAlert()?.let { alert ->
            _taggingAlert.value = alert
        }
        viewModelScope.launch(Dispatchers.IO) {
            TaggingRuntime.state.collect { snapshot ->
                if (snapshot != null) _taggingState.value = snapshot
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            TaggingRuntime.alert.collect { alert ->
                _taggingAlert.value = alert
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                combine(_decoyMode, repository.albums) { decoy, list ->
                    if (decoy) emptyList() else list
                }.collect { _albums.value = it }
            } catch (e: Exception) {
                if (!_decoyMode.value) _databaseError.value = e.message ?: "收藏夹读取失败"
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                combine(_decoyMode, repository.trashedMedia) { decoy, list ->
                    if (decoy) emptyList() else list
                }.collect { _trash.value = it }
            } catch (e: Exception) {
                if (!_decoyMode.value) _databaseError.value = e.message ?: "回收站读取失败"
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { repository.cleanupTrash() }
            runCatching { repository.migrateLegacyTagTranslationsIfNeeded() }
        }
        viewModelScope.launch(Dispatchers.IO) {
            // Do this once in the background after the first frame. It turns the
            // old whole-file Keystore ciphertext into fast chunked media files.
            delay(1_200)
            if (!_decoyMode.value) {
                ensureEncryptionOptimized()
                runCatching { repository.backfillPerceptualHashesIfNeeded() }
            }
        }
    }

    fun setDecoyMode(enabled: Boolean) {
        if (_decoyMode.value == enabled) return
        _decoyMode.value = enabled
    }

    fun updateGalleryFilter(filter: MediaFilterState) {
        _galleryFilter.value = filter.copy(favoritesOnly = false)
    }

    fun updateFavoritesFilter(filter: MediaFilterState) {
        _favoritesFilter.value = filter.copy(favoritesOnly = true)
    }

    fun observeMedia(id: Long): Flow<MediaEntity?> =
        if (_decoyMode.value) flowOf(null) else repository.observeMedia(id)

    suspend fun loadFilteredIds(filter: MediaFilterState): List<Long> =
        if (_decoyMode.value) emptyList() else repository.filteredIds(filter)

    suspend fun loadItemsByIds(ids: List<Long>): List<MediaItem> =
        if (_decoyMode.value) emptyList() else repository.loadItemsByIds(ids)

    fun observeSmartAlbumCount(filter: MediaFilterState): Flow<Int> =
        if (_decoyMode.value) flowOf(0) else repository.observeFilteredCount(filter)

    fun observeSmartAlbumPreview(filter: MediaFilterState): Flow<List<MediaItem>> =
        if (_decoyMode.value) {
            flowOf(emptyList())
        } else {
            repository.observeFilteredPreview(filter, 4).map { list -> list.map { it.toUi() } }
        }

    fun pagedForFilter(filter: MediaFilterState): Flow<PagingData<MediaItem>> =
        if (_decoyMode.value) {
            flowOf(PagingData.empty())
        } else {
            repository.pagedMedia(filter).map { paging -> paging.map { it.toUi() } }
        }

    suspend fun findExactDuplicates(hash: String): List<MediaEntity> =
        if (_decoyMode.value) emptyList() else repository.findExactDuplicates(hash)

    suspend fun findSimilarMedia(
        entity: MediaEntity,
        maxDistance: Int = PerceptualHash.DEFAULT_SIMILAR_MAX_DISTANCE,
    ): List<SimilarMediaMatch> =
        if (_decoyMode.value) emptyList() else repository.findSimilarMedia(entity, maxDistance)

    suspend fun scanAllDuplicateGroups(): List<DuplicateScanGroup> =
        if (_decoyMode.value) emptyList() else repository.scanAllDuplicateGroups()

    fun prepareImport(
        uris: List<Uri>,
        allowExternalLink: Boolean = true,
        append: Boolean = false,
    ) {
        if (_decoyMode.value || uris.isEmpty()) return
        if (importCoordinator.isRunning()) {
            _importState.value = TransferUiState(message = "已有导入任务进行中，请等待完成或取消")
            return
        }
        val existingPending = if (append) _pendingImport.value else null
        val mergedUris = ImportCoordinator.mergeUris(existingPending?.uris ?: emptyList(), uris)
        val combinedAllowLink = if (existingPending != null) {
            existingPending.allowExternalLink && allowExternalLink
        } else {
            allowExternalLink
        }
        // 点击后立刻给 UI 一个非阻塞的扫描提示，不等 IO 线程启动。
        _importScanState.value = TransferUiState(
            running = true,
            stage = "正在扫描文件 (0)...",
            label = "正在扫描文件…",
            phase = "scan",
            total = mergedUris.size,
        )
        viewModelScope.launch(Dispatchers.IO) {
            var total = 0L
            var unknown = false
            var imageCount = 0
            var gifCount = 0
            var videoCount = 0
            var otherCount = 0
            var compressibleImageBytes = 0L
            var gifBytes = 0L
            var videoBytes = 0L
            var otherBytes = 0L
            val resolver = getApplication<Application>().contentResolver
            val reportStep = ImportCoordinator.SCAN_REPORT_STEP
            mergedUris.forEachIndexed { index, uri ->
                if (index == 0 || index % reportStep == 0 || index == mergedUris.lastIndex) {
                    _importScanState.value = TransferUiState(
                        running = true,
                        stage = "正在扫描文件 ($index)...",
                        label = "正在扫描文件…",
                        phase = "scan",
                        processed = index,
                        total = mergedUris.size,
                    )
                }
                var size: Long? = null
                var displayName: String? = null
                runCatching {
                    resolver.query(
                        uri,
                        arrayOf(OpenableColumns.SIZE, OpenableColumns.DISPLAY_NAME),
                        null,
                        null,
                        null,
                    )?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                            if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                                size = cursor.getLong(sizeIdx).takeIf { it > 0 }
                            }
                            val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                            if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
                                displayName = cursor.getString(nameIdx)
                            }
                        }
                    }
                }
                val resolvedName = displayName?.takeIf { it.isNotBlank() }
                    ?: (if (uri.scheme == "file") uri.path?.let { File(it).name } else null)
                        ?.takeIf { it.isNotBlank() }
                    ?: uri.lastPathSegment
                        ?.substringAfterLast('/')
                        ?.substringAfterLast('\\')
                        ?.takeIf { it.isNotBlank() }
                val resolvedSize = size
                    ?: if (uri.scheme == "file") {
                        uri.path?.let { File(it).takeIf(File::exists)?.length()?.takeIf { l -> l > 0L } }
                    } else {
                        null
                    }
                val mime = runCatching { resolver.getType(uri) }.getOrNull()
                val category = MediaFormatClassifier.classify(mime, resolvedName)
                val bytes = resolvedSize ?: 0L
                if (resolvedSize != null) total += bytes else unknown = true
                when (category) {
                    ImportMediaCategory.IMAGE_STATIC -> {
                        imageCount++
                        compressibleImageBytes += bytes
                    }
                    ImportMediaCategory.IMAGE_GIF -> {
                        imageCount++
                        gifCount++
                        gifBytes += bytes
                    }
                    ImportMediaCategory.VIDEO -> {
                        videoCount++
                        videoBytes += bytes
                    }
                    ImportMediaCategory.OTHER -> {
                        otherCount++
                        otherBytes += bytes
                    }
                }
            }
            val stat = StatFs(getApplication<Application>().filesDir.path)
            val trashBytes = _trash.value.sumOf {
                if (it.encryptedName.isNotBlank()) it.sizeBytes else 0L
            }
            _pendingImport.value = PendingImport(
                uris = mergedUris,
                itemCount = mergedUris.size,
                estimatedBytes = total,
                freeBytes = stat.availableBytes,
                sizeUnknown = unknown,
                allowExternalLink = combinedAllowLink,
                trashBytes = trashBytes,
                imageCount = imageCount,
                gifCount = gifCount,
                videoCount = videoCount,
                otherCount = otherCount,
                compressibleImageBytes = compressibleImageBytes,
                gifBytes = gifBytes,
                videoBytes = videoBytes,
                otherBytes = otherBytes,
            )
            _importScanState.value = TransferUiState(
                running = false,
                stage = "已扫描 ${mergedUris.size} 个文件",
                processed = mergedUris.size,
                total = mergedUris.size,
            )
        }
    }

    /** 文件夹选择器展开前的即时提示（真正的 URI 收集在 IO 线程进行）。 */
    fun beginFolderScan() {
        _importScanState.value = TransferUiState(
            running = true,
            stage = "正在读取文件夹 (0)...",
            label = "正在读取文件夹…",
            phase = "scan",
        )
    }

    fun updateFolderScan(count: Int) {
        if (!_importScanState.value.running) return
        _importScanState.value = TransferUiState(
            running = true,
            stage = "正在读取文件 ($count)...",
            label = "正在读取文件夹…",
            phase = "scan",
            processed = count,
            total = count,
        )
    }

    fun endFolderScan() {
        if (_importScanState.value.running) {
            _importScanState.value = TransferUiState(running = false)
        }
    }

    fun emptyTrashNow() {
        if (_decoyMode.value) return
        val ids = _trash.value.map { it.id }
        if (ids.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            repository.permanentlyDelete(ids)
            _pendingImport.value?.let { pending ->
                val stat = StatFs(getApplication<Application>().filesDir.path)
                _pendingImport.value = pending.copy(
                    freeBytes = stat.availableBytes,
                    trashBytes = 0L,
                )
            }
        }
    }

    /**
     * Keeps "重新打标所选" and other option-less retags in step with the current
     * Settings defaults (domain profile, sensitivity, per-tag thresholds). Without
     * this a fresh session would retag with bare [TaggingOptions] defaults and
     * silently ignore thresholds the user just adjusted.
     */
    fun updateTaggingDefaults(options: TaggingOptions) {
        lastTaggingOptions = options
    }

    fun cancelPendingImport() {
        _pendingImport.value = null
    }

    fun confirmImport(options: TaggingOptions) {
        val pending = _pendingImport.value ?: return
        _pendingImport.value = null
        importUris(pending.uris, options)
    }

    /**
     * P0 #1/#2/#6/#14：唯一互斥导入 + 生产者/消费者边导边打标。
     *
     * 文件加密写入在 MediaRepository 里固定串行（并发 1），这里只负责队列、去重预筛、
     * 暂停/取消与 200ms 节流的 UI 进度。
     */
    fun importUris(uris: List<Uri>, options: TaggingOptions = lastTaggingOptions) {
        if (_decoyMode.value || uris.isEmpty()) return
        if (!importCoordinator.tryAcquire()) {
            _importState.value = TransferUiState(message = "已有导入任务进行中，请等待完成或取消")
            return
        }
        lastTaggingOptions = options
        importPaused.set(false)
        importTagBatches.close()
        importTagBatches = Channel(Channel.UNLIMITED)
        val batches = importTagBatches

        // 消费者：每收到一批新 mediaId 就调用导入专用打标入口（内部即 tagImported），
        // 绝不传 null targetIds，因此不会碰老图。
        importTagConsumer = viewModelScope.launch(Dispatchers.IO) {
            for (batch in batches) {
                if (batch.isEmpty()) continue
                tagPending(
                    options = options,
                    targetIds = batch.toSet(),
                    includeBackfill = false,
                    fromImport = true,
                )?.join()
            }
        }

        importJob = viewModelScope.launch {
            var lastUiAt = 0L
            var completed = false
            try {
                _importState.value = TransferUiState(
                    running = true,
                    label = "准备导入…",
                    stage = "初始化导入队列",
                    phase = "import",
                    total = uris.size,
                )
                // #6：导入前用 sourceUri / 文件名+大小 做轻量预筛，不读文件内容。
                val existingKeys = withContext(Dispatchers.IO) { repository.existingImportKeys() }
                val shouldImport: suspend (Uri, String) -> Boolean = { uri, name ->
                    val key = repository.candidateImportKey(uri, name)
                    !existingKeys.contains("uri:$uri") && (key == null || !existingKeys.contains(key))
                }
                val result = repository.importUris(
                    uris = uris,
                    options = options,
                    onProgress = { progress ->
                        val now = SystemClock.elapsedRealtime()
                        val isFinal = progress.current >= progress.total
                        if (isFinal || now - lastUiAt >= ImportCoordinator.PROGRESS_THROTTLE_MS) {
                            lastUiAt = now
                            val displayCur = progress.current.coerceIn(0, progress.total)
                            _importState.value = TransferUiState(
                                running = true,
                                paused = importPaused.get(),
                                fraction = progress.fraction.coerceIn(0f, 1f),
                                label = if (displayCur > 0) {
                                    "正在导入 $displayCur/${progress.total}：${progress.fileName}"
                                } else {
                                    "准备导入 ${progress.fileName}"
                                },
                                stage = "正在写入加密图库",
                                phase = "import",
                                currentFileName = progress.fileName,
                                processed = displayCur,
                                total = progress.total,
                            )
                        }
                    },
                    isPaused = { importPaused.get() },
                    onBatchImported = { ids -> batches.trySend(ids) },
                    shouldImport = shouldImport,
                )
                val modeSummary = when (options.storageMode) {
                    ImportStorageMode.LINK_EXTERNAL -> "原位零复制索引"
                    ImportStorageMode.MOVE_ENCRYPTED -> if (options.compressImages) "WebP 省空间加密保存" else "已加密保存"
                    ImportStorageMode.COPY_ENCRYPTED -> if (options.compressImages) "WebP 省空间加密保存" else "已加密保存"
                }
                val skipNote = if (result.skippedDuplicates > 0) {
                    "本次导入 ${result.imported} 张，自动跳过 ${result.skippedDuplicates} 张已存在图片"
                } else {
                    "本次导入 ${result.imported} 张"
                }
                val unsupportedNote = if (result.skippedUnsupported > 0) {
                    "，略过 ${result.skippedUnsupported} 个非图视格式"
                } else {
                    ""
                }
                val message = when {
                    result.failed == 0 && result.imported == 0 && result.skippedDuplicates > 0 && result.skippedUnsupported == 0 ->
                        "全部 ${result.skippedDuplicates} 张已在图库中，已自动跳过重复导入"
                    result.failed == 0 && result.imported == 0 && result.skippedUnsupported > 0 ->
                        "所选 ${result.skippedUnsupported} 项均为非图片/视频格式，已跳过导入"
                    result.failed == 0 ->
                        "$skipNote · $modeSummary$unsupportedNote"
                    else -> buildString {
                        append("$skipNote$unsupportedNote，失败 ${result.failed} 张")
                        result.errors.firstOrNull()?.let { append("：$it") }
                    }
                }
                _importState.value = TransferUiState(
                    running = false,
                    fraction = 1f,
                    message = message.take(300),
                )
                if (result.imported > 0) {
                    if (options.storageMode == ImportStorageMode.MOVE_ENCRYPTED || options.moveOriginals) {
                        _moveOriginalUris.value = (_moveOriginalUris.value + result.safeToDeleteUris).distinct()
                    }
                }
                completed = true
            } catch (e: CancellationException) {
                _importState.value = TransferUiState(
                    running = false,
                    message = "导入已取消，已导入的图片已保留在图库",
                )
            } catch (e: Exception) {
                AppLogger.import("error", "批次异常 ${e.message ?: e.javaClass.simpleName}", e)
                _importState.value = TransferUiState(
                    running = false,
                    message = "导入失败：${e.message ?: e.javaClass.simpleName}".take(300),
                )
            } finally {
                batches.close()
                importTagConsumer?.join()
                importTagConsumer = null
                importPaused.set(false)
                importJob = null
                importCoordinator.release()
                AppLogger.import("finished", "completed=$completed")
            }
        }
    }

    /** P0 #6：暂停只在两张之间生效，当前这张写完才挂起；已导入的立即在图库可见。 */
    fun togglePauseImport() {
        val next = !importPaused.get()
        importPaused.set(next)
        val current = _importState.value
        _importState.value = current.copy(
            paused = next,
            stage = if (next) "已暂停（当前图片写完后挂起）" else "正在写入加密图库",
        )
        AppLogger.import(if (next) "pause" else "resume", "processed=${current.processed}/${current.total}")
    }

    /** P0 #6：取消会安全收尾当前文件，其余未导入项直接丢弃。 */
    fun cancelImport() {
        if (!importCoordinator.isRunning()) return
        AppLogger.import("cancel", "processed=${_importState.value.processed}/${_importState.value.total}")
        importPaused.set(false)
        importJob?.cancel()
    }

    fun clearDeletePrompt() {
        _deletePromptUris.value = emptyList()
    }

    fun clearMovePrompt() {
        _moveOriginalUris.value = emptyList()
    }

    fun togglePauseTagging() {
        TaggingRuntime.togglePause()
    }

    fun stopTaggingNow() {
        TaggingRuntime.stopNow()
    }

    fun tagPending(
        options: TaggingOptions = lastTaggingOptions,
        targetIds: Set<Long>? = null,
        includeBackfill: Boolean = false,
        retryFailed: Boolean = false,
        fromImport: Boolean = false,
    ): Job? {
        if (_decoyMode.value) return null
        lastTaggingOptions = options
        val generation = TaggingRuntime.queueGeneration()
        // P0 #3：launch 在进程级 scope 上 —— 退后台、Activity 重建都不会取消队列。
        return TaggingRuntime.scope.launch {
            TaggingRuntime.mutex.withLock {
                if (_decoyMode.value || generation != TaggingRuntime.queueGeneration()) return@withLock
                try {
                    runTagging(options, targetIds, includeBackfill, retryFailed, fromImport)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    AppLogger.e("TaggingErrorReport", "tagPending 外层异常已拦截（应用保持运行）", e)
                    AppLogger.flush()
                    publishTaggingAlert(
                        TaggingAlertState(
                            kind = TaggingAlertKind.FATAL_ERROR,
                            title = "自动打标遇到异常",
                            message = "打标任务遇到异常已安全停止：${e.message ?: e.javaClass.simpleName}\n\n" +
                                "详细错误报告已写入诊断日志，软件不会退出。你可以稍后重试。",
                            canRetryFailed = false,
                            errorReportLogged = true,
                        ),
                    )
                    publishTaggingState(
                        TransferUiState(
                            running = false,
                            paused = false,
                            message = "自动打标遇到异常已安全停止（已写入错误日志）",
                        ),
                    )
                }
            }
        }.also { TaggingRuntime.attach(it) }
    }

    private suspend fun runTagging(
        options: TaggingOptions,
        targetIds: Set<Long>?,
        includeBackfill: Boolean,
        retryFailed: Boolean,
        fromImport: Boolean,
    ) {
        AppLogger.i(
            "Tagging",
            "开始后台打标 targetIds=${targetIds?.size ?: -1} backfill=$includeBackfill retry=$retryFailed fromImport=$fromImport",
        )
        publishTaggingAlert(null)
        repository.taggingPaused = false
        repository.taggingCancelled = false
        TaggingRuntime.updateNotifySnapshot(
            processed = 0,
            total = 0,
            fraction = 0f,
            stage = "正在准备…",
            phase = "prepare",
            failedCount = 0,
        )
        TaggingService.start(getApplication())
        try {
            publishTaggingState(TransferUiState(
                running = true,
                paused = false,
                stage = "正在准备加密文件…",
                phase = "prepare",
                label = "正在准备加密文件…",
            ))
            ensureEncryptionOptimized(notify = true)
            publishTaggingState(TransferUiState(
                running = true,
                paused = false,
                stage = "正在加载本地 AI 模型…",
                phase = "prepare",
                label = "正在加载本地模型…",
            ))
            // 严格 >= 1500ms 节流刷新系统通知，但在阶段切换、失败数变化与完成瞬间立即刷新。
            var lastNotifyAt = 0L
            var prevPhase = "prepare"
            var prevFailedCount = 0
            val progressSink: (TaggingProgress) -> Unit = { progress ->
                val etaText = progress.etaMs?.let { formatEta(it) }
                val stageText = progress.stage.ifBlank { "正在识别中…" }
                val frac = progress.fraction.coerceIn(0f, 1f)
                val phaseChanged = progress.phase != prevPhase
                val failedChanged = progress.failedCount != prevFailedCount
                prevPhase = progress.phase
                prevFailedCount = progress.failedCount
                val failNote = if (progress.failedCount > 0) " · 失败 ${progress.failedCount} 项" else ""
                TaggingRuntime.updateNotifySnapshot(
                    processed = progress.processed,
                    total = progress.total,
                    fraction = frac,
                    stage = stageText,
                    phase = progress.phase,
                    failedCount = progress.failedCount,
                )
                publishTaggingState(TransferUiState(
                    running = true,
                    paused = repository.taggingPaused,
                    fraction = frac,
                    stage = stageText,
                    phase = progress.phase,
                    currentFileName = if (progress.phase == "prepare") "" else progress.fileName,
                    processed = progress.processed,
                    total = progress.total,
                    etaText = etaText,
                    failedCount = progress.failedCount,
                    label = when {
                        progress.phase == "prepare" -> progress.fileName
                        progress.processed == 0 && progress.total > 0 &&
                            (progress.phase == "stage2" || progress.phase == "stage3") ->
                            "自动打标$failNote · $stageText"
                        else -> buildString {
                            append("自动打标 ${progress.processed}/${progress.total}")
                            append(failNote)
                            if (etaText != null) {
                                append(" · 预计 $etaText 内完成")
                            }
                            append(" · $stageText")
                        }
                    },
                ))
                val now = SystemClock.elapsedRealtime()
                // 特征补全阶段 processed 恒等于 total，不能当成“最后一条”去绕过节流。
                val isFinal = progress.phase != "stage2" && progress.phase != "stage3" &&
                    progress.total > 0 && progress.processed >= progress.total
                val due = lastNotifyAt == 0L || phaseChanged || failedChanged || isFinal || (now - lastNotifyAt >= 1_500L)
                if (due) {
                    lastNotifyAt = now
                    TaggingService.updateProgress(
                        context = getApplication(),
                        processed = progress.processed,
                        total = progress.total,
                        fileName = progress.fileName,
                        fraction = frac,
                        etaText = etaText,
                        preparing = progress.phase == "prepare",
                        stage = stageText,
                        paused = repository.taggingPaused,
                        phase = progress.phase,
                        failedCount = progress.failedCount,
                    )
                }
            }
            val summary = if (fromImport && targetIds != null) {
                // #21 导入触发：队列 = 本次新导入 id ∩ 未打标，永不走全库回填。
                repository.tagImported(targetIds, options, progressSink)
            } else {
                repository.tagPending(
                    options = options,
                    targetIds = targetIds,
                    includeBackfill = includeBackfill,
                    retryFailed = retryFailed,
                    onProgress = progressSink,
                )
            }
            val downgradeNote = if (summary.memoryDowngraded) "（内存紧张，已自动切换快速模型）" else ""
            AppLogger.i(
                "Tagging",
                "打标结束 cancelled=${summary.cancelled} abortedConsecutive=${summary.abortedByConsecutiveFailures} " +
                    "tagged=${summary.tagged} failed=${summary.failed} timedOut=${summary.timedOut}",
            )
            when {
                summary.abortedByConsecutiveFailures -> {
                    publishTaggingAlert(buildConsecutiveFailureAlert(summary))
                    publishTaggingState(
                        TransferUiState(
                            running = false,
                            paused = false,
                            fraction = _taggingState.value.fraction.coerceIn(0f, 1f),
                            failedCount = summary.failed,
                            message = "打标已停止：连续 ${summary.consecutiveFailures} 项打标失败（共失败 ${summary.failed} 项，已写入错误日志）",
                            failures = summary.failures,
                        ),
                    )
                }
                !summary.cancelled && summary.failed > 0 -> {
                    AppLogger.w(
                        "Tagging",
                        "打标已完成但存在失败项 tagged=${summary.tagged} failed=${summary.failed} timedOut=${summary.timedOut}",
                    )
                    publishTaggingAlert(buildCompletionWithFailuresAlert(summary, downgradeNote))
                    publishTaggingState(
                        TransferUiState(
                            running = false,
                            paused = false,
                            fraction = 1f,
                            failedCount = summary.failed,
                            message = formatTaggingCompletionMessage(summary, downgradeNote),
                            failures = summary.failures,
                        ),
                    )
                }
                else -> {
                    publishTaggingState(
                        TransferUiState(
                            running = false,
                            paused = false,
                            fraction = 1f,
                            failedCount = summary.failed,
                            message = formatTaggingCompletionMessage(summary, downgradeNote),
                            failures = summary.failures,
                        ),
                    )
                }
            }
        } catch (e: TaggingTimeoutException) {
            AppLogger.e("TaggingErrorReport", "打标因连续超时中断（兜底捕获）", e)
            AppLogger.flush()
            val message = formatTaggingTimeoutAlert(e)
            publishTaggingAlert(
                TaggingAlertState(
                    kind = TaggingAlertKind.CONSECUTIVE_FAILURE_ABORT,
                    title = "连续失败已停止打标",
                    message = message,
                    failedCount = _taggingState.value.failedCount.coerceAtLeast(1),
                    timedOutCount = 1,
                    canRetryFailed = true,
                    errorReportLogged = true,
                    failures = _taggingState.value.failures,
                ),
            )
            val statusMessage = if (e.suspectFreeze || e.frozenGapMs > 0L) {
                "自动打标已停止：检测到后台冻结导致连续超时（已写入错误日志）"
            } else {
                "自动打标已中断：${e.itemName} 连续处理超时（已写入错误日志）"
            }
            publishTaggingState(TransferUiState(
                running = false,
                paused = false,
                failedCount = _taggingState.value.failedCount,
                message = statusMessage.take(120),
            ))
        } catch (e: CancellationException) {
            // 用户主动结束 / 进程级取消：不当作错误，但必须把 UI 与通知收干净。
            publishTaggingState(
                TransferUiState(
                    running = false,
                    paused = false,
                    message = "打标已停止",
                )
            )
            throw e
        } catch (e: Throwable) {
            // OOM / 原生层 Error 也必须兜住：这里再崩就真的是"打标失败即退软件"。
            AppLogger.e("TaggingErrorReport", "打标链路异常已安全拦截（应用保持运行）", e)
            AppLogger.flush()
            publishTaggingAlert(
                TaggingAlertState(
                    kind = TaggingAlertKind.FATAL_ERROR,
                    title = "自动打标遇到异常",
                    message = "打标过程遇到异常已安全停止：${e.message ?: e.javaClass.simpleName}\n\n" +
                        "详细错误报告已写入诊断日志，软件不会退出。你可以稍后重试。",
                    canRetryFailed = false,
                    errorReportLogged = true,
                ),
            )
            publishTaggingState(
                TransferUiState(
                    running = false,
                    paused = false,
                    message = "自动打标遇到异常已安全停止（已写入错误日志）",
                )
            )
        } finally {
            repository.taggingPaused = false
            repository.taggingCancelled = false
            TaggingRuntime.attach(null)
            // 兜底：任何路径退出都保证 HUD 不会卡在「运行中」。
            if (_taggingState.value.running) {
                publishTaggingState(
                    TransferUiState(running = false, paused = false, message = "打标已结束")
                )
            }
            runCatching { TaggingService.stop(getApplication()) }
        }
    }

    /** 同时更新界面状态与进程级快照，保证界面重建后能恢复。 */
    private fun publishTaggingState(state: TransferUiState) {
        _taggingState.value = state
        TaggingRuntime.publish(state)
    }

    private fun publishTaggingAlert(alert: TaggingAlertState?) {
        _taggingAlert.value = alert
        TaggingRuntime.publishAlert(alert)
    }

    private suspend fun ensureEncryptionOptimized(notify: Boolean = false) {
        if (encryptionOptimized) return
        // Do NOT flash a bottom banner unless legacy PTG1 files actually exist.
        var lastMigrateNotifyAt = 0L
        runCatching {
            val result = repository.optimizeEncryptionIfNeeded { done, total, itemFraction ->
                if (total > 0) {
                    val fraction = ((done + itemFraction) / total).coerceIn(0f, 1f)
                    _maintenanceState.value = TransferUiState(
                        running = true,
                        fraction = fraction,
                        label = "正在优化加密格式 ${done + 1}/$total · " +
                            "${(itemFraction * 100).toInt()}% · 完成后视频打开会更快",
                    )
                    if (notify) {
                        val now = SystemClock.elapsedRealtime()
                        if (lastMigrateNotifyAt == 0L || now - lastMigrateNotifyAt >= 1_500L) {
                            lastMigrateNotifyAt = now
                            ensureTaggingNotification(
                                "正在优化加密格式 ${(fraction * 100).toInt()}%",
                            )
                        }
                    }
                }
            }
            encryptionOptimized = true
            _maintenanceState.value = if (result.failed == 0) {
                if (result.migrated > 0) {
                    TransferUiState(
                        running = false,
                        fraction = 1f,
                        message = "已优化 ${result.migrated} 个文件的加密格式，视频打开和打标会更快",
                    )
                } else {
                    TransferUiState()
                }
            } else {
                TransferUiState(
                    running = false,
                    fraction = 1f,
                    message = "已优化 ${result.migrated} 个文件，${result.failed} 个失败；" +
                        "失败的文件仍可读取，但打开和打标会较慢",
                )
            }
        }.onFailure { error ->
            if (_maintenanceState.value.running) {
                _maintenanceState.value = TransferUiState(
                    running = false,
                    message = "加密格式优化失败：${error.message ?: error.javaClass.simpleName}".take(300),
                )
            }
        }
    }

    private fun ensureTaggingNotification(stage: String) {
        TaggingService.updateProgress(
            context = getApplication(),
            processed = 0,
            total = 0,
            fileName = "",
            fraction = 0f,
            etaText = null,
            preparing = true,
            stage = stage,
        )
    }

    fun clearTaggingMessage() {
        if (!_taggingState.value.running) {
            _taggingState.value = TransferUiState()
            TaggingRuntime.clearState()
        }
    }

    fun clearMaintenanceMessage() {
        if (!_maintenanceState.value.running) _maintenanceState.value = TransferUiState()
    }

    fun clearTaggingAlert() {
        publishTaggingAlert(null)
    }

    fun retagAll(options: TaggingOptions = lastTaggingOptions) = enqueueRetag(null, options)

    fun diagnoseLatest() {
        if (_decoyMode.value) return
        _diagnostics.value = "正在运行本地模型诊断…"
        viewModelScope.launch {
            val latestId = repository.filteredIds(MediaFilterState()).firstOrNull()
            if (latestId == null) {
                _diagnostics.value = "图库里还没有媒体，先导入一张图片或视频。"
                return@launch
            }
            _diagnostics.value = try {
                val result = repository.diagnose(latestId)
                result?.let { formatDiagnostics(it) } ?: "诊断失败：找不到媒体"
            } catch (e: Exception) {
                "诊断失败：${e.message ?: e.javaClass.simpleName}"
            }
        }
    }

    fun clearDiagnostics() {
        _diagnostics.value = null
    }

    private fun formatDiagnostics(result: com.pictag.app.data.TagDiagnostics): String {
        return buildString {
            append("文件：").append(result.fileName).append('\n')
            append("尺寸：").append(result.width).append('x').append(result.height)
                .append(" · 平均色 ").append(result.averageColor).append('\n')
            append("标签表：").append(result.tagCount).append(" 项\n")
            append(result.modelStatus).append('\n')
            append("阈值样例：").append(result.thresholdSample).append('\n')
            append("模型输出：").append(result.rawStats).append('\n')
            append("R18：").append(if (result.isR18) "是" else "否")
                .append("（NudeNet ")
                .append(String.format(java.util.Locale.US, "%.4f", result.nudeScore))
                .append(" · A6 ")
                .append(String.format(java.util.Locale.US, "%.4f", result.a6ExplicitScore))
                .append("）\n")
            if (result.aestheticScore > 0f || result.faceCount > 0 || result.textRatio > 0f) {
                append("美学评分：")
                    .append(String.format(java.util.Locale.US, "%.2f/10", result.aestheticScore))
                    .append(" · 人脸：").append(result.faceCount).append(" 个")
                    .append(" · 文字密度：")
                    .append((result.textRatio * 100f).toInt()).append("%\n")
            }
            append("文件名关键词：")
            append(if (result.filenameTags.isEmpty()) "无" else result.filenameTags.joinToString("、"))
            append('\n')
            append("最终标签：")
            append(if (result.tags.isEmpty()) "无" else result.tags.joinToString("、"))
            append("\n\nConvNeXt v3 原始 Top 15：\n")
            result.topScores.forEach { (name, score) ->
                append(name)
                append("  ")
                append(String.format(java.util.Locale.US, "%.4f", score))
                append('\n')
            }
        }
    }

    fun clearImportMessage() {
        if (!_importState.value.running) _importState.value = TransferUiState()
    }

    fun export(mediaId: Long, destination: Uri) {
        if (_decoyMode.value || _exportState.value.running) return
        viewModelScope.launch {
            _exportState.value = TransferUiState(running = true, label = "正在解密导出…")
            val ok = repository.export(mediaId, destination) { fraction ->
                _exportState.value = TransferUiState(
                    running = true,
                    fraction = fraction.coerceIn(0f, 1f),
                    label = "正在解密导出…",
                )
            }
            _exportState.value = TransferUiState(
                running = false,
                fraction = 1f,
                message = if (ok) "导出完成" else "导出失败，请检查目标文件",
            )
        }
    }

    fun clearExportMessage() {
        if (!_exportState.value.running) _exportState.value = TransferUiState()
    }

    fun toggleFavorite(mediaId: Long, currentFavorite: Boolean? = null) {
        if (_decoyMode.value) return
        val mySeq = favoriteOpCounter.incrementAndGet()
        favoriteOpSeq[mediaId] = mySeq
        // 连点时以“上一次乐观值”为基线，避免第二次仍按旧值取反把状态翻回去。
        val baseline = _optimisticFavorites.value[mediaId] ?: currentFavorite
        if (baseline != null) {
            _optimisticFavorites.update { it + (mediaId to !baseline) }
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                if (baseline != null) {
                    repository.setFavorite(mediaId, !baseline)
                } else {
                    repository.toggleFavorite(mediaId)
                }
                kotlinx.coroutines.delay(450)
            } finally {
                if (favoriteOpSeq[mediaId] == mySeq) {
                    _optimisticFavorites.update { it - mediaId }
                    favoriteOpSeq.remove(mediaId, mySeq)
                }
            }
        }
    }

    fun toggleR18(mediaId: Long) {
        if (_decoyMode.value) return
        viewModelScope.launch(Dispatchers.IO) { repository.toggleR18(mediaId) }
    }

    fun setR18(ids: List<Long>, isR18: Boolean) {
        if (_decoyMode.value || ids.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) { repository.setR18(ids, isR18) }
    }

    fun toggleTag(mediaId: Long, tag: String) {
        if (_decoyMode.value) return
        viewModelScope.launch(Dispatchers.IO) { repository.toggleTag(mediaId, tag) }
    }

    fun createAlbum(name: String) {
        if (_decoyMode.value || name.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) { repository.createAlbum(name) }
    }

    fun renameAlbum(albumId: Long, newName: String) {
        if (_decoyMode.value || newName.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) { repository.renameAlbum(albumId, newName) }
    }

    fun deleteAlbum(albumId: Long) {
        if (_decoyMode.value) return
        viewModelScope.launch(Dispatchers.IO) { repository.deleteAlbum(albumId) }
    }

    fun createSmartAlbum(name: String, filter: MediaFilterState) {
        if (_decoyMode.value || name.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) { repository.createSmartAlbum(name, filter) }
    }

    fun renameSmartAlbum(id: Long, newName: String) {
        if (_decoyMode.value || newName.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) { repository.renameSmartAlbum(id, newName) }
    }

    fun deleteSmartAlbum(id: Long) {
        if (_decoyMode.value) return
        viewModelScope.launch(Dispatchers.IO) { repository.deleteSmartAlbum(id) }
    }

    fun toggleAlbumItem(albumId: Long, mediaId: Long) {
        if (_decoyMode.value) return
        viewModelScope.launch(Dispatchers.IO) { repository.toggleAlbumItem(albumId, mediaId) }
    }

    fun moveToTrash(mediaId: Long) {
        if (_decoyMode.value) return
        viewModelScope.launch(Dispatchers.IO) { repository.moveToTrash(mediaId) }
    }

    fun moveToTrash(ids: List<Long>) {
        if (_decoyMode.value || ids.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) { repository.moveToTrash(ids) }
    }

    fun restoreFromTrash(ids: List<Long>) {
        if (_decoyMode.value || ids.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) { repository.restoreFromTrash(ids) }
    }

    fun permanentlyDelete(ids: List<Long>) {
        if (_decoyMode.value || ids.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) { repository.permanentlyDelete(ids) }
    }

    fun bulkTag(ids: List<Long>, tag: String, add: Boolean) {
        if (_decoyMode.value) return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { repository.bulkTag(ids, tag, add) }
        }
    }

    fun exportTags(uri: Uri) {
        if (_decoyMode.value) return
        viewModelScope.launch(Dispatchers.IO) {
            val app = getApplication<Application>()
            val ok = runCatching {
                val json = repository.exportTagsJson()
                app.contentResolver.openOutputStream(uri)?.use {
                    it.write(json.toByteArray(Charsets.UTF_8))
                } ?: error("无法打开输出流")
            }.isSuccess
            withContext(Dispatchers.Main) {
                Toast.makeText(
                    app,
                    if (ok) "标签备份已导出" else "导出失败，换个位置再试",
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }

    fun cleanupTrash(retentionDays: Int = TRASH_RETENTION_DAYS) {
        val ms = retentionDays.coerceIn(1, 365) * 24L * 60 * 60 * 1000
        viewModelScope.launch(Dispatchers.IO) { runCatching { repository.cleanupTrash(ms) } }
    }

    fun setFavorite(ids: List<Long>, favorite: Boolean) {
        if (_decoyMode.value || ids.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) { repository.setFavorite(ids, favorite) }
    }

    fun addToAlbum(albumId: Long, ids: List<Long>) {
        if (_decoyMode.value || ids.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) { repository.addToAlbum(albumId, ids) }
    }

    fun transferAlbumItems(
        sourceAlbumId: Long,
        targetAlbumId: Long,
        ids: List<Long>,
        removeFromSource: Boolean,
        onDone: (Int) -> Unit = {},
    ) {
        if (_decoyMode.value || ids.isEmpty() || sourceAlbumId == targetAlbumId) {
            onDone(0)
            return
        }
        viewModelScope.launch {
            val moved = withContext(Dispatchers.IO) {
                repository.transferAlbumItems(sourceAlbumId, targetAlbumId, ids, removeFromSource)
            }
            onDone(moved)
        }
    }

    suspend fun filterImageIds(ids: List<Long>): List<Long> =
        if (_decoyMode.value) emptyList() else repository.filterImageIds(ids)

    fun removeItemsFromAlbum(albumId: Long, ids: List<Long>) {
        if (_decoyMode.value || ids.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) { repository.removeItemsFromAlbum(albumId, ids) }
    }

    fun setAlbumCover(albumId: Long, coverMediaId: Long?) {
        if (_decoyMode.value) return
        viewModelScope.launch(Dispatchers.IO) { repository.setAlbumCover(albumId, coverMediaId) }
    }

    fun setAlbumSortMode(albumId: Long, sortMode: String) {
        if (_decoyMode.value) return
        viewModelScope.launch(Dispatchers.IO) { repository.setAlbumSortMode(albumId, sortMode) }
    }

    fun setAlbumReadMode(albumId: Long, readMode: String) {
        if (_decoyMode.value) return
        viewModelScope.launch(Dispatchers.IO) { repository.setAlbumReadMode(albumId, readMode) }
    }

    fun updateAlbumReadProgress(albumId: Long, mediaId: Long?, index: Int) {
        if (_decoyMode.value) return
        viewModelScope.launch(Dispatchers.IO) {
            repository.updateAlbumReadProgress(albumId, mediaId, index)
        }
    }

    fun recommendAlbumCoverByAesthetic(albumId: Long, onDone: (Long?) -> Unit = {}) {
        if (_decoyMode.value) {
            onDone(null)
            return
        }
        viewModelScope.launch {
            val picked = withContext(Dispatchers.IO) { repository.recommendAlbumCoverByAesthetic(albumId) }
            onDone(picked)
        }
    }

    suspend fun semanticSearch(
        query: String,
        filter: MediaFilterState,
    ): List<SemanticSearchHit> =
        if (_decoyMode.value) emptyList() else repository.semanticSearch(query, filter)

    fun saveCapturedVideoFrame(
        sourceMediaId: Long,
        frameBitmap: Bitmap,
        positionMs: Long,
        onDone: (Long?) -> Unit = {},
    ) {
        if (_decoyMode.value) {
            onDone(null)
            return
        }
        viewModelScope.launch {
            val savedId = runCatching {
                repository.saveCapturedVideoFrame(sourceMediaId, frameBitmap, positionMs)
            }.getOrNull()
            onDone(savedId)
        }
    }

    suspend fun previewStorageSlim(): StorageSlimPreview =
        if (_decoyMode.value) StorageSlimPreview() else repository.previewStorageSlim()

    fun slimHistoricalThumbnails() {
        if (_decoyMode.value || _maintenanceState.value.running) return
        viewModelScope.launch {
            _maintenanceState.value = TransferUiState(running = true, label = "正在扫描旧版缩略图…")
            try {
                val res = repository.slimHistoricalThumbnails { done, total, label ->
                    _maintenanceState.value = TransferUiState(
                        running = true,
                        fraction = (done.toFloat() / total.coerceAtLeast(1)).coerceIn(0f, 1f),
                        label = "转码 448px WebP ($done/$total)：$label",
                    )
                }
                val savedMb = String.format(java.util.Locale.US, "%.2f", res.bytesSaved / 1048576.0)
                _maintenanceState.value = TransferUiState(
                    running = false,
                    fraction = 1f,
                    message = "缩略图瘦身完成：已转换 ${res.converted} 项，累计释放 $savedMb MB",
                )
            } catch (e: Exception) {
                _maintenanceState.value = TransferUiState(
                    running = false,
                    message = "缩略图瘦身失败：${e.message ?: e.javaClass.simpleName}",
                )
            }
        }
    }

    fun archiveLargePngsToWebp() {
        if (_decoyMode.value || _maintenanceState.value.running) return
        viewModelScope.launch {
            _maintenanceState.value = TransferUiState(running = true, label = "正在查找大体积 PNG 原图…")
            try {
                val res = repository.archiveLargePngsToWebp { done, total, label ->
                    _maintenanceState.value = TransferUiState(
                        running = true,
                        fraction = (done.toFloat() / total.coerceAtLeast(1)).coerceIn(0f, 1f),
                        label = "高画质 WebP 瘦身 ($done/$total)：$label",
                    )
                }
                val savedMb = String.format(java.util.Locale.US, "%.2f", res.bytesSaved / 1048576.0)
                _maintenanceState.value = TransferUiState(
                    running = false,
                    fraction = 1f,
                    message = "PNG 归档瘦身完成：已转换 ${res.converted} 张，节省空间 $savedMb MB",
                )
            } catch (e: Exception) {
                _maintenanceState.value = TransferUiState(
                    running = false,
                    message = "PNG 瘦身失败：${e.message ?: e.javaClass.simpleName}",
                )
            }
        }
    }

    fun backfillMissingAiFeatures(options: TaggingOptions = lastTaggingOptions) {
        // 与主打标共用进程级互斥锁，避免"补特征"和"打标"同时抢模型把内存打爆。
        if (_decoyMode.value || !TaggingRuntime.mutex.tryLock()) return
        viewModelScope.launch {
            try {
                _taggingState.value = TransferUiState(
                    running = true,
                    stage = "正在补全语义搜图与精细特征…",
                    phase = "stage2",
                    label = "正在补全语义搜图与精细特征…",
                )
                repository.backfillAiFeaturesIfNeeded(options) { progress ->
                    _taggingState.value = TransferUiState(
                        running = true,
                        fraction = progress.fraction,
                        stage = progress.stage.ifBlank { "构建特征索引" },
                        phase = progress.phase,
                        currentFileName = progress.fileName,
                        processed = progress.processed,
                        total = progress.total,
                        label = progress.stage.ifBlank { progress.fileName },
                    )
                }
                _taggingState.value = TransferUiState(
                    running = false,
                    fraction = 1f,
                    message = "离线模型特征索引已更新完成",
                )
            } catch (e: Exception) {
                _taggingState.value = TransferUiState(
                    running = false,
                    message = "特征更新失败：${e.message ?: e.javaClass.simpleName}",
                )
            } finally {
                TaggingRuntime.mutex.unlock()
            }
        }
    }

    fun createAlbumWithItems(
        name: String,
        orderedIds: List<Long>,
        coverMediaId: Long? = orderedIds.firstOrNull(),
        readMode: String = "standard",
        clusterKind: String? = null,
        collapseInGallery: Boolean = false,
        onCreated: (Long?) -> Unit = {},
    ) {
        if (_decoyMode.value || name.isBlank()) return
        viewModelScope.launch {
            val albumId = withContext(Dispatchers.IO) {
                repository.createAlbumWithItems(
                    name = name,
                    orderedIds = orderedIds,
                    coverMediaId = coverMediaId,
                    readMode = readMode,
                    clusterKind = clusterKind,
                    collapseInGallery = collapseInGallery,
                )
            }
            onCreated(albumId)
        }
    }

    suspend fun createAlbumsBatch(
        requests: List<BatchAlbumCreateRequest>,
    ): BatchAlbumCreateResult {
        if (_decoyMode.value || requests.isEmpty()) {
            return BatchAlbumCreateResult(emptySet(), emptyList())
        }
        return repository.createAlbumsBatch(requests)
    }

    fun setAlbumLayoutMode(albumId: Long, mode: String) {
        viewModelScope.launch { repository.setAlbumLayoutMode(albumId, mode) }
    }

    fun setAlbumGridColumns(albumId: Long, columns: Int) {
        viewModelScope.launch { repository.setAlbumGridColumns(albumId, columns) }
    }

    fun setAlbumStackInGallery(albumId: Long, enabled: Boolean) {
        viewModelScope.launch { repository.setAlbumStackInGallery(albumId, enabled) }
    }

    fun updateAlbumClusterMeta(albumId: Long, clusterKind: String?, collapseInGallery: Boolean) {
        if (_decoyMode.value) return
        viewModelScope.launch(Dispatchers.IO) {
            repository.updateAlbumClusterMeta(albumId, clusterKind, collapseInGallery)
        }
    }

    fun recordView(mediaId: Long) {
        if (_decoyMode.value) return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { repository.recordViewHistory(mediaId) }
        }
    }

    fun clearViewHistory() {
        if (_decoyMode.value) return
        viewModelScope.launch(Dispatchers.IO) {
            repository.clearViewHistory()
        }
    }

    fun refineAlbumClusterTags(
        albumId: Long,
        onDone: (com.pictag.app.data.TagRefinementSummary) -> Unit = {},
    ) {
        if (_decoyMode.value) {
            onDone(com.pictag.app.data.TagRefinementSummary(0, 0, 0))
            return
        }
        viewModelScope.launch {
            val summary = withContext(Dispatchers.IO) {
                repository.refineAlbumClusterTags(albumId)
            }
            onDone(summary)
        }
    }

    fun renameMedia(mediaId: Long, newName: String, onDone: (Boolean) -> Unit = {}) {
        if (_decoyMode.value) return
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) {
                repository.renameMedia(mediaId, newName)
            }
            onDone(ok)
        }
    }

    fun batchRenameMedia(
        orderedIds: List<Long>,
        prefix: String,
        startNumber: Int = 1,
        onDone: (Int) -> Unit = {},
    ) {
        if (_decoyMode.value || orderedIds.isEmpty()) return
        viewModelScope.launch {
            val count = withContext(Dispatchers.IO) {
                repository.batchRenameMedia(orderedIds, prefix, startNumber)
            }
            onDone(count)
        }
    }

    fun cropImage(
        mediaId: Long,
        rect: com.pictag.app.data.CropNormalizedRect,
        rotationQuarters: Int = 0,
        saveMode: com.pictag.app.data.CropSaveMode = com.pictag.app.data.CropSaveMode.SAVE_AS_NEW,
        onDone: (Long?) -> Unit = {},
    ) {
        if (_decoyMode.value) {
            onDone(null)
            return
        }
        viewModelScope.launch {
            val resultId = withContext(Dispatchers.IO) {
                runCatching {
                    repository.cropImage(mediaId, rect, rotationQuarters, saveMode)
                }.getOrNull()
            }
            onDone(resultId)
        }
    }

    suspend fun scanSeriesClusters(
        ignoredSignatures: Set<String> = emptySet(),
        forceRefresh: Boolean = false,
    ): List<com.pictag.app.data.SeriesClusterCandidate> =
        if (_decoyMode.value) emptyList() else repository.scanSeriesClusters(ignoredSignatures, forceRefresh)

    suspend fun findSeriesClusterForMedia(
        mediaId: Long,
        ignoredSignatures: Set<String> = emptySet(),
    ): com.pictag.app.data.SeriesClusterCandidate? =
        if (_decoyMode.value) null else repository.findSeriesClusterForMedia(mediaId, ignoredSignatures)

    suspend fun findSimilarByStyleOrCharacter(
        mediaId: Long,
        limit: Int = 24,
    ): List<com.pictag.app.data.SimilarRecommendation> =
        if (_decoyMode.value) emptyList() else repository.findSimilarByStyleOrCharacter(mediaId, limit)

    suspend fun findSimilarByComposition(
        mediaId: Long,
        limit: Int = 24,
    ): List<com.pictag.app.data.SimilarRecommendation> =
        if (_decoyMode.value) emptyList() else repository.findSimilarByComposition(mediaId, limit)

    fun retagSelected(ids: List<Long>) {
        if (_decoyMode.value || ids.isEmpty()) return
        enqueueRetag(ids, lastTaggingOptions)
    }

    private fun enqueueRetag(ids: List<Long>?, options: TaggingOptions) {
        if (_decoyMode.value) return
        viewModelScope.launch {
            try {
                repository.queueRetagging(ids)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (e is CancellationException) throw e
                AppLogger.e("Tagging", "加入重打标队列失败", e)
                publishTaggingAlert(
                    TaggingAlertState(
                        kind = TaggingAlertKind.FATAL_ERROR,
                        title = "无法加入重打标队列",
                        message = "无法加入重打标队列：${e.message ?: e.javaClass.simpleName}",
                        canRetryFailed = false,
                        errorReportLogged = true,
                    ),
                )
                return@launch
            }
            tagPending(options, targetIds = ids?.toSet())
        }
    }

    fun exportSelected(ids: List<Long>, treeUri: Uri) {
        if (_decoyMode.value || ids.isEmpty() || _exportState.value.running) return
        viewModelScope.launch {
            _exportState.value = TransferUiState(running = true, label = "正在导出…")
            val result = repository.exportToTree(ids, treeUri) { index, total, name, fraction ->
                _exportState.value = TransferUiState(
                    running = true,
                    fraction = ((index + fraction) / total).coerceIn(0f, 1f),
                    label = "导出 ${index + 1}/$total：$name",
                )
            }
            val message = if (result.failed == 0) {
                "已导出 ${result.exported} 项到所选文件夹"
            } else {
                "已导出 ${result.exported} 项，失败 ${result.failed} 项" +
                    (result.errors.firstOrNull()?.let { "：$it" } ?: "")
            }
            _exportState.value = TransferUiState(
                running = false,
                fraction = 1f,
                message = message.take(300),
            )
        }
    }

    fun peekThumbnail(entity: MediaEntity, targetPx: Int = 0): Bitmap? =
        repository.peekThumbnail(entity, targetPx)

    suspend fun loadThumbnail(entity: MediaEntity, targetPx: Int = 0): Bitmap? =
        repository.loadThumbnail(entity, targetPx)

    fun clearVaultArchiveMessage() {
        _vaultArchiveState.value = _vaultArchiveState.value.copy(message = null)
    }

    fun exportVaultArchive(
        uri: Uri,
        password: String,
        favoriteTags: Set<String>,
        tagThresholds: Map<String, Float>,
    ) {
        if (_decoyMode.value || _vaultArchiveState.value.running) return
        viewModelScope.launch {
            _vaultArchiveState.value = TransferUiState(
                running = true,
                fraction = 0f,
                label = "正在准备整库加密迁移包…",
            )
            val app = getApplication<Application>()
            var exportComplete = false
            try {
                val summary = withContext(Dispatchers.IO) {
                    val out = app.contentResolver.openOutputStream(uri)
                        ?: error("无法写入所选文件")
                    out.use {
                        repository.exportVaultArchive(
                            output = it,
                            password = password,
                            favoriteTags = favoriteTags,
                            tagThresholds = tagThresholds,
                        ) { done, total, label ->
                            _vaultArchiveState.value = TransferUiState(
                                running = true,
                                fraction = (done.toFloat() / total.coerceAtLeast(1)).coerceIn(0f, 1f),
                                label = label,
                            )
                        }
                    }.also { exportComplete = true }
                }
                _vaultArchiveState.value = TransferUiState(
                    running = false,
                    fraction = 1f,
                    message = "整库加密包导出成功：共 ${summary.mediaCount} 项媒体、${summary.albumCount} 个收藏夹、${summary.smartAlbumCount} 个智能合集。",
                )
            } catch (e: Exception) {
                val removed = exportComplete || withContext(NonCancellable + Dispatchers.IO) {
                    runCatching {
                        android.provider.DocumentsContract.deleteDocument(app.contentResolver, uri)
                    }.getOrDefault(false)
                }
                if (e is CancellationException) throw e
                _vaultArchiveState.value = TransferUiState(
                    running = false,
                    message = "导出失败：${e.message ?: e.javaClass.simpleName}" +
                        if (removed) "" else "。所选位置可能留有不完整的备份文件。",
                )
            }
        }
    }

    fun restoreVaultArchive(
        uri: Uri,
        password: String,
        onRestoredExtras: (Set<String>, Map<String, Float>) -> Unit,
    ) {
        if (_decoyMode.value || _vaultArchiveState.value.running) return
        viewModelScope.launch {
            _vaultArchiveState.value = TransferUiState(
                running = true,
                fraction = 0f,
                label = "正在校验密码并准备恢复整库…",
            )
            val app = getApplication<Application>()
            try {
                val summary = withContext(Dispatchers.IO) {
                    val stream = app.contentResolver.openInputStream(uri)
                        ?: error("无法读取所选归档文件")
                    repository.restoreVaultArchive(
                        input = stream,
                        password = password,
                    ) { done, total, label ->
                        _vaultArchiveState.value = TransferUiState(
                            running = true,
                            fraction = (done.toFloat() / total.coerceAtLeast(1)).coerceIn(0f, 1f),
                            label = label,
                        )
                    }
                }
                onRestoredExtras(summary.restoredFavoriteTags, summary.restoredThresholds)
                _vaultArchiveState.value = TransferUiState(
                    running = false,
                    fraction = 1f,
                    message = "整库恢复完成：新增 ${summary.importedMedia} 项、合并已有 ${summary.mergedExistingMedia} 项、恢复收藏夹 ${summary.restoredAlbums} 个、智能合集 ${summary.restoredSmartAlbums} 个。",
                )
            } catch (e: Exception) {
                _vaultArchiveState.value = TransferUiState(
                    running = false,
                    message = "恢复失败：${e.message ?: e.javaClass.simpleName}",
                )
            }
        }
    }

    suspend fun loadFullImage(entity: MediaEntity, maxSize: Int = 2560): Bitmap? =
        repository.loadFullImage(entity, maxSize)

    suspend fun loadAnimatedGifBytes(entity: MediaEntity): ByteArray? =
        repository.loadAnimatedGifBytes(entity)

    suspend fun prepareVideoSource(
        entity: MediaEntity,
        onProgress: (Float) -> Unit = {},
    ): PlaybackVideoSource? = repository.prepareVideoSource(entity, onProgress)

    suspend fun prepareVideo(
        entity: MediaEntity,
        onProgress: (Float) -> Unit = {},
    ): File? = repository.prepareVideo(entity, onProgress)
}

private fun formatEta(ms: Long): String {
    val totalSeconds = ((ms.coerceAtLeast(0) + 999) / 1000).toInt()
    return if (totalSeconds >= 60) {
        "${totalSeconds / 60}分${totalSeconds % 60}秒"
    } else {
        "${totalSeconds}秒"
    }
}

internal fun formatTaggingCompletionMessage(
    summary: TaggingSummary,
    downgradeNote: String = "",
): String {
    val timeoutNote = if (summary.timedOut > 0) "（其中 ${summary.timedOut} 项超时跳过）" else ""
    return when {
        summary.abortedByConsecutiveFailures ->
            "打标已停止（连续 ${summary.consecutiveFailures} 项失败） · " +
                "成功 ${summary.tagged} 项，失败 ${summary.failed} 项$timeoutNote$downgradeNote"
        summary.cancelled ->
            "打标已停止 · 成功 ${summary.tagged} 项" +
                (if (summary.failed > 0) "，失败 ${summary.failed} 项$timeoutNote" else "") +
                downgradeNote
        summary.tagged == 0 && summary.failed == 0 -> "没有待打标项目"
        summary.timedOut > 0 ->
            "已完成其余项目 · 成功 ${summary.tagged} 项，失败 ${summary.failed} 项$timeoutNote$downgradeNote"
        else -> "打标完成 · 成功 ${summary.tagged} 项，失败 ${summary.failed} 项$downgradeNote"
    }
}

internal fun buildCompletionWithFailuresAlert(
    summary: TaggingSummary,
    downgradeNote: String = "",
): TaggingAlertState {
    val timeoutNote = if (summary.timedOut > 0) "（其中 ${summary.timedOut} 项超时跳过）" else ""
    return TaggingAlertState(
        kind = TaggingAlertKind.COMPLETED_WITH_FAILURES,
        title = "打标完成（失败 ${summary.failed} 项）",
        message = "本次打标已全部完成：成功 ${summary.tagged} 项，失败 ${summary.failed} 项$timeoutNote$downgradeNote。\n\n" +
            "打标过程中已自动跳过失败项并继续完成后续项目，是否立即重新打标这 ${summary.failed} 个失败项目？",
        taggedCount = summary.tagged,
        failedCount = summary.failed,
        timedOutCount = summary.timedOut,
        canRetryFailed = true,
        errorReportLogged = false,
        failures = summary.failures,
    )
}

internal fun buildConsecutiveFailureAlert(summary: TaggingSummary): TaggingAlertState {
    val freezeTip = if (summary.suspectFreeze || summary.totalFrozenGapMs > 0L) {
        val frozenSec = (summary.totalFrozenGapMs / 1000L).coerceAtLeast(1L)
        "\n\n检测到系统后台冻结约 ${frozenSec} 秒。建议在系统电池设置中将 PicTag 设为「无限制」，" +
            "并在最近任务界面下拉锁定 PicTag 卡片后再重试。"
    } else {
        ""
    }
    val remainingUnfinishedHint = "\n\n系统已自动生成详细错误报告并写入诊断日志（软件保持正常运行未退出），" +
        "你可以点击「查看错误日志」排查具体报错，或稍后尝试重新打标失败项目。"
    return TaggingAlertState(
        kind = TaggingAlertKind.CONSECUTIVE_FAILURE_ABORT,
        title = "连续失败已停止打标",
        message = "连续 ${summary.consecutiveFailures} 项打标失败，已自动停止本次打标（累计成功 ${summary.tagged} 项，失败 ${summary.failed} 项）。" +
            freezeTip +
            remainingUnfinishedHint,
        taggedCount = summary.tagged,
        failedCount = summary.failed,
        timedOutCount = summary.timedOut,
        consecutiveFailures = summary.consecutiveFailures,
        canRetryFailed = summary.failed > 0,
        errorReportLogged = summary.errorReportLogged,
        failures = summary.failures,
    )
}

internal fun formatTaggingTimeoutAlert(e: TaggingTimeoutException): String {
    val activeSec = (e.activeElapsedMs / 1000L).coerceAtLeast(1L)
    return if (e.suspectFreeze || e.frozenGapMs > 0L) {
        val frozenSec = (e.frozenGapMs / 1000L).coerceAtLeast(1L)
        val wallSec = (e.wallElapsedMs / 1000L).coerceAtLeast(1L)
        "连续多项处理超时，已暂停本次打标（最后一项「${e.itemName}」）。\n\n" +
            "检测到系统后台冻结/休眠约 ${frozenSec} 秒（累计挂钟 ${wallSec} 秒，活跃超时 ${activeSec} 秒）。\n" +
            "建议在系统电池设置中将 PicTag 设为「无限制」，并在最近任务界面下拉锁定 PicTag 卡片后再重试。"
    } else {
        "「${e.itemName}」活跃处理超过 ${activeSec} 秒仍未完成，连续超时已中断本次打标并把该项标记为失败。\n\n" +
            "可以稍后重试；如果仍然卡住，建议先导出该文件检查是否损坏。"
    }
}
