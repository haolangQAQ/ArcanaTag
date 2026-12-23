package com.pictag.app.ui

import com.pictag.app.data.displayFraction

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.documentfile.provider.DocumentFile
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Surface
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.draw.clip
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.zIndex
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.paging.compose.collectAsLazyPagingItems
import com.pictag.app.GalleryViewModel
import com.pictag.app.PickerGuard
import com.pictag.app.TaggingAlertKind
import com.pictag.app.data.Album
import com.pictag.app.data.AppSettings
import com.pictag.app.data.TaggingSensitivity
import com.pictag.app.data.MediaFilterState
import com.pictag.app.data.MediaItem
import com.pictag.app.data.PendingImport
import com.pictag.app.data.TagCatalog
import com.pictag.app.data.sampleTagNames
import com.pictag.app.data.sortAlbumEntities
import com.pictag.app.data.GalleryStackPlan
import com.pictag.app.data.resolveMemoryTierGb
import com.pictag.app.data.toTaggingOptions
import com.pictag.app.data.toUi
import com.pictag.app.ui.theme.PicTagTokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PicTagApp(
    settings: AppSettings,
    isDecoyMode: Boolean = false,
    incomingShareUris: List<Uri> = emptyList(),
    onConsumeShareUris: () -> Unit = {},
    onDarkThemeChange: (Boolean) -> Unit,
    onLayoutChange: (String) -> Unit,
    onGridColumnsChange: (Int) -> Unit,
    onSortChange: (String, Boolean) -> Unit,
    onTouchParticlesChange: (Boolean) -> Unit = {},
    onBiometricUnlockChange: (Boolean) -> Unit = {},
    onTaggingDefaultsChange: ((com.pictag.app.data.TaggingOptions) -> com.pictag.app.data.TaggingOptions) -> Unit,
    onFlagSecureChange: (Boolean) -> Unit,
    onSetPin: (String) -> Unit,
    onClearPin: () -> Unit,
    onSetDecoyPin: (String) -> Unit,
    onClearDecoyPin: () -> Unit,
    onSetTagThreshold: (String, Float?) -> Unit,
    onAdjustTagThreshold: (tagId: String, defaultThreshold: Float, delta: Float) -> Unit,
    onClearTagThresholds: () -> Unit,
    onMergeTagThresholds: (Map<String, Float>) -> Unit = {},
    onIgnoreSeriesSignatures: suspend (Set<String>) -> Unit = {},
    onClearIgnoredSeriesSignatures: suspend () -> Unit = {},
    onTrashRetentionDaysChange: (Int) -> Unit = {},
    onOnboardingCompletedChange: (Boolean) -> Unit = {},
    onAlbumLayoutChange: (String) -> Unit = {},
    onClearDepthCache: () -> Long = { 0L },
    onSerialHighPrecisionChange: (Boolean) -> Unit = {},
    onPerformanceTierChange: (String) -> Unit = {},
    onAlbumsMainLayoutChange: (String) -> Unit = {},
    onAlbumsGridColumnsChange: (Int) -> Unit = {},
    onAlbumOrderIdsChange: (List<Long>) -> Unit = {},
    onPrependAlbumOrderId: (Long) -> Unit = {},
    onAutoStackAlbumsInGalleryChange: (Boolean) -> Unit = {},
    onAlbumStackDisabledChange: (Long, Boolean) -> Unit = { _, _ -> },
    onGridQuickFavoriteChange: (Boolean) -> Unit = {},
    onTranslateApiChange: (Boolean, String, String, String) -> Unit = { _, _, _, _ -> },
) {
    val viewModel: GalleryViewModel = viewModel()
    LaunchedEffect(isDecoyMode) {
        viewModel.setDecoyMode(isDecoyMode)
        if (!isDecoyMode) viewModel.restoreInterruptedTagging()
    }
    // 让「重新打标所选」等不带参数的重打入口跟随当前设置（领域、严格度、自定义阈值）。
    val appContext = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val detectedTierGb = remember(appContext) { com.pictag.app.data.detectMemoryTierGb(appContext) }
    // 性能分级「自动/低/中/高」在设置层已闭环：自动 → 探测值，其余 → 用户锁定档。
    val memoryTierGb = remember(settings.performanceTier, detectedTierGb) {
        settings.resolveMemoryTierGb(appContext, detectedTierGb)
    }
    var pendingSensitivity by remember(isDecoyMode) { mutableStateOf<TaggingSensitivity?>(null) }
    var pendingLimit by remember(isDecoyMode) { mutableStateOf<Int?>(null) }
    LaunchedEffect(settings.taggingSensitivity) {
        if (pendingSensitivity?.name == settings.taggingSensitivity) pendingSensitivity = null
    }
    LaunchedEffect(settings.taggingMaxTags) {
        if (pendingLimit == settings.taggingMaxTags) pendingLimit = null
    }
    val effectiveSettings = remember(settings, pendingSensitivity, pendingLimit) {
        settings.copy(
            taggingSensitivity = pendingSensitivity?.name ?: settings.taggingSensitivity,
            taggingMaxTags = pendingLimit ?: settings.taggingMaxTags,
        )
    }
    val taggingDefaults = remember(effectiveSettings, memoryTierGb) { effectiveSettings.toTaggingOptions(memoryTierGb) }
    LaunchedEffect(taggingDefaults) {
        viewModel.updateTaggingDefaults(taggingDefaults)
    }

    val pagedGalleryItems = viewModel.pagedGallery.collectAsLazyPagingItems()
    val pagedFavoriteItems = viewModel.pagedFavorites.collectAsLazyPagingItems()
    val galleryFilteredCount by viewModel.galleryFilteredCount.collectAsStateWithLifecycle()
    val favoritesFilteredCount by viewModel.favoritesFilteredCount.collectAsStateWithLifecycle()
    val dbTagCounts by viewModel.tagCounts.collectAsStateWithLifecycle()
    val vaultStats by viewModel.vaultStats.collectAsStateWithLifecycle()
    val albumRows by viewModel.albums.collectAsStateWithLifecycle()
    // 新建文件夹默认置顶。首次加载不写排序；之后发现的新 id 插到自定义排序头部。
    val knownAlbumIds = remember { HashSet<Long>() }
    LaunchedEffect(albumRows) {
        val fresh = albumRows.filter { it.album.id !in knownAlbumIds && it.album.createdAt > 0L }
        val hadBaseline = knownAlbumIds.isNotEmpty()
        knownAlbumIds.clear()
        albumRows.mapTo(knownAlbumIds) { it.album.id }
        if (hadBaseline) {
            fresh.maxByOrNull { it.album.createdAt }?.let { onPrependAlbumOrderId(it.album.id) }
        }
    }
    val smartAlbums by viewModel.smartAlbums.collectAsStateWithLifecycle()
    val viewHistory by viewModel.viewHistory.collectAsStateWithLifecycle()
    val vaultArchiveState by viewModel.vaultArchiveState.collectAsStateWithLifecycle()
    val importState by viewModel.importState.collectAsStateWithLifecycle()
    val importScanState by viewModel.importScanState.collectAsStateWithLifecycle()
    val pendingImport by viewModel.pendingImport.collectAsStateWithLifecycle()
    val moveOriginalUris by viewModel.moveOriginalUris.collectAsStateWithLifecycle()
    val exportState by viewModel.exportState.collectAsStateWithLifecycle()
    val taggingState by viewModel.taggingState.collectAsStateWithLifecycle()
    val missingSearchCount by viewModel.missingSearchCount.collectAsStateWithLifecycle()
    val indexBusy = taggingState.running || importState.running || importScanState.running || pendingImport != null
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(isDecoyMode, indexBusy, taggingDefaults.visualEngineId, lifecycle) {
        if (isDecoyMode || indexBusy) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
            kotlinx.coroutines.delay(12_000L)
            viewModel.checkSearchIndex(taggingDefaults)
        }
    }
    val maintenanceState by viewModel.maintenanceState.collectAsStateWithLifecycle()
    val taggingAlert by viewModel.taggingAlert.collectAsStateWithLifecycle()
    val aiFeatureSummaries = viewModel.aiFeatureSummaries.collectAsStateWithLifecycle()
    val optimisticFavorites by viewModel.optimisticFavorites.collectAsStateWithLifecycle()
    val diagnostics by viewModel.diagnostics.collectAsStateWithLifecycle()
    val deletePromptUris by viewModel.deletePromptUris.collectAsStateWithLifecycle()
    val trashEntities by viewModel.trash.collectAsStateWithLifecycle()
    LaunchedEffect(isDecoyMode, settings.trashRetentionDays) {
        if (!isDecoyMode) {
            viewModel.cleanupTrash(settings.trashRetentionDays)
        }
    }
    LaunchedEffect(incomingShareUris, isDecoyMode) {
        if (incomingShareUris.isNotEmpty()) {
            if (!isDecoyMode) {
                viewModel.prepareImport(incomingShareUris, allowExternalLink = false)
            }
            onConsumeShareUris()
        }
    }
    val context = LocalContext.current
    var shuffleSeed by remember {
        mutableStateOf((System.currentTimeMillis() and 0x7FFFFFFFL).toInt().coerceAtLeast(1))
    }
    val onReshuffle: () -> Unit = {
        shuffleSeed = kotlin.random.Random.nextInt(1, Int.MAX_VALUE)
    }
    var showOnboardingReplay by remember { mutableStateOf(false) }
    var tagCatalog by remember { mutableStateOf<TagCatalog?>(null) }
    var tagGroups by remember {
        mutableStateOf<List<Pair<String, List<String>>>>(emptyList())
    }
    var enByZh by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    LaunchedEffect(context) {
        val loaded = withContext(Dispatchers.IO) {
            runCatching { TagCatalog.load(context) }.getOrNull()
        }
        tagCatalog = loaded
        tagGroups = loaded?.tagGroups
            ?: listOf("标签" to sampleTagNames.drop(1))
        enByZh = loaded?.enByZh ?: emptyMap()
    }

    val trashItems = remember(trashEntities, isDecoyMode) {
        if (isDecoyMode) emptyList() else trashEntities.map { it.toUi() }
    }
    val albums by produceState(emptyList<Album>(), albumRows, isDecoyMode, settings.albumStackDisabledIds) {
        value = withContext(Dispatchers.Default) {
            if (isDecoyMode) emptyList()
            else albumRows.map { row ->
                val ordered = sortAlbumEntities(
                    items = row.items.filter { it.trashedAt == 0L },
                    links = row.links,
                    sortMode = row.album.sortMode,
                )
                Album(
                    id = row.album.id,
                    name = row.album.name,
                    itemIds = ordered.map { it.id },
                    coverMediaId = row.album.coverMediaId,
                    sortMode = row.album.sortMode,
                    readMode = row.album.readMode,
                    lastReadMediaId = row.album.lastReadMediaId,
                    lastReadIndex = row.album.lastReadIndex,
                    clusterKind = row.album.clusterKind,
                    collapseInGallery = row.album.id !in settings.albumStackDisabledIds,
                    layoutMode = row.album.layoutMode,
                    gridColumns = row.album.gridColumns,
                    createdAt = row.album.createdAt,
                )
            }
        }
    }

    val albumItemsById by produceState(emptyMap<Long, MediaItem>(), albumRows, isDecoyMode) {
        value = withContext(Dispatchers.Default) {
            if (isDecoyMode) emptyMap()
            else albumRows.asSequence()
                .flatMap { it.items.asSequence() }
                .filter { it.trashedAt == 0L }
                .associate { it.id to it.toUi() }
        }
    }

    val collapseStacksEnabled = settings.autoStackAlbumsInGallery
    val navController = rememberNavController()
    val scope = rememberCoroutineScope()
    val homePagerState = rememberPagerState(pageCount = { HOME_PAGE_COUNT })
    var homeSelectionActive by remember { mutableStateOf(false) }
    var albumSelectionActive by remember { mutableStateOf(false) }
    var albumDetailOpen by remember { mutableStateOf(false) }
    var externalOpenAlbumId by remember { mutableStateOf<Long?>(null) }
    val density = LocalDensity.current
    var bottomNavHeight by remember { mutableStateOf(92.dp) }
    val scrollToTopRequests = remember { mutableStateMapOf<Int, Int>() }
    var showTagSheet by remember { mutableStateOf(false) }
    var showDuplicateScan by remember { mutableStateOf(false) }
    var seriesPreview by remember { mutableStateOf(false) }
    var showSeriesOrganizer by remember { mutableStateOf(false) }
    var seriesFocusMediaId by remember { mutableStateOf<Long?>(null) }
    var showViewHistory by remember { mutableStateOf(false) }
    var showMediaPicker by remember { mutableStateOf(false) }
    var appendToPendingImport by remember { mutableStateOf(false) }
    // WP4 7.5：徽标读持久化候选数，绝不在组合过程中触发全库扫描。
    val seriesCandidateCount by viewModel.seriesCandidateCount.collectAsStateWithLifecycle()
    val currentBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = currentBackStackEntry?.destination?.route
    val jumpAlpha = remember { Animatable(1f) }
    val jumpRise = remember { Animatable(0f) }

    fun goToPage(page: Int) {
        val current = homePagerState.currentPage
        if (current == page) return
        scope.launch {
            if (abs(page - current) > 1) {
                // Non-adjacent jump: snap instantly without dragging intermediate grids,
                // then settle with a pure-GPU micro-dissolve so transitions never hitch.
                jumpAlpha.snapTo(0.86f)
                jumpRise.snapTo(18f)
                homePagerState.scrollToPage(page)
                launch {
                    jumpAlpha.animateTo(1f, tween(150, easing = FastOutSlowInEasing))
                }
                jumpRise.animateTo(0f, tween(150, easing = FastOutSlowInEasing))
            } else {
                homePagerState.animateScrollToPage(
                    page = page,
                    animationSpec = tween(durationMillis = 190, easing = FastOutSlowInEasing),
                )
            }
        }
    }
    val selectedTags = remember { mutableStateListOf<String>() }
    val excludedTags = remember { mutableStateListOf<String>() }
    var tagMatchMode by remember { mutableStateOf("and") }
    var tagCountMode by remember { mutableStateOf("all") }
    val favoritePrefs = remember(context) {
        context.getSharedPreferences("pictag_favorite_tags", Context.MODE_PRIVATE)
    }
    var favoriteTags by remember {
        mutableStateOf(favoritePrefs.getStringSet("tags", emptySet())?.toSet() ?: emptySet<String>())
    }
    val toggleFavoriteTag: (String) -> Unit = { tag ->
        val next = if (tag in favoriteTags) favoriteTags - tag else favoriteTags + tag
        favoriteTags = next
        favoritePrefs.edit().putStringSet("tags", next).apply()
    }
    var query by remember { mutableStateOf("") }
    var r18 by remember { mutableStateOf("all") }
    var mediaKind by remember { mutableStateOf("all") }
    var viewerIds by remember { mutableStateOf<List<Long>>(emptyList()) }
    var viewerMatches by remember { mutableStateOf<Map<Long, Long>>(emptyMap()) }
    // #2 打开的是哪一张：唯一真相是 mediaId，不再保存容易错位的裸下标。
    var viewerMediaId by remember { mutableStateOf<Long?>(null) }
    var viewerAlbumId by remember { mutableStateOf<Long?>(null) }
    var exportItem by remember { mutableStateOf<MediaItem?>(null) }

    val effectiveCollapseStacks = collapseStacksEnabled && query.isBlank() && !isDecoyMode &&
        selectedTags.isEmpty() && excludedTags.isEmpty() && tagCountMode == "all"
    val collapsedStackByCoverId = remember(
        albums, albumItemsById, effectiveCollapseStacks, mediaKind, r18, settings.albumStackDisabledIds,
    ) {
        val groups = LinkedHashMap<Long, Pair<Album, List<MediaItem>>>()
        val preferences = LinkedHashMap<Long, List<Long>>()
        if (effectiveCollapseStacks) for (album in albums) {
            if (album.id in settings.albumStackDisabledIds) continue
            val items = album.itemIds.mapNotNull(albumItemsById::get)
                .filter { GalleryStackPlan.matches(it.entity, mediaKind, r18) }
            if (items.size < 2) continue
            val ids = items.map { it.id }
            val cover = album.coverMediaId?.takeIf { it in ids }
            preferences[album.id] = if (cover == null) ids else listOf(cover) + ids.filterNot { it == cover }
            groups[album.id] = album.copy(itemIds = ids) to items
        }
        GalleryStackPlan.assign(preferences).mapValues { (cover, id) ->
            val (album, items) = groups.getValue(id)
            album.copy(coverMediaId = cover) to items
        }
    }
    val autoStackAlbumIds = remember(collapsedStackByCoverId) {
        collapsedStackByCoverId.values.mapTo(HashSet()) { it.first.id }
    }

    val galleryFilter = MediaFilterState(
        favoritesOnly = false,
        mediaKind = mediaKind,
        r18 = r18,
        selectedTags = selectedTags.toList(),
        tagMatchMode = tagMatchMode,
        excludedTags = excludedTags.toList(),
        tagCountMode = tagCountMode,
        query = query,
        sortBy = settings.sortBy,
        sortAsc = settings.sortAsc,
        shuffleSeed = shuffleSeed,
        collapseClusterStacks = effectiveCollapseStacks,
        autoStackAlbumIds = autoStackAlbumIds,
        stackCoverIds = collapsedStackByCoverId.keys,
    )
    val favoritesFilter = MediaFilterState(
        favoritesOnly = true,
        mediaKind = "all",
        r18 = r18,
        selectedTags = selectedTags.toList(),
        tagMatchMode = tagMatchMode,
        excludedTags = excludedTags.toList(),
        tagCountMode = tagCountMode,
        query = query,
        sortBy = settings.sortBy,
        sortAsc = settings.sortAsc,
        shuffleSeed = shuffleSeed,
    )
    LaunchedEffect(galleryFilter) {
        viewModel.updateGalleryFilter(galleryFilter)
    }
    LaunchedEffect(favoritesFilter) {
        viewModel.updateFavoritesFilter(favoritesFilter)
    }

    fun handlePickedUris(uris: List<Uri>, append: Boolean, allowTreeLink: Boolean = false) {
        if (uris.isEmpty()) return
        viewModel.checkImportAccess(uris, append) {
            val fullMediaPerm = hasLocalMediaPermission(context) && !isPartialMediaAccessOnly(context)
            var allGranted = true
            uris.forEach { uri ->
                val ok = if (uri.authority == MediaStore.AUTHORITY) {
                    fullMediaPerm
                } else if (allowTreeLink) {
                    true
                } else {
                    runCatching {
                        context.contentResolver.takePersistableUriPermission(
                            uri,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION,
                        )
                        true
                    }.getOrDefault(false)
                }
                if (!ok) allGranted = false
            }
            val persistedSet = runCatching {
                context.contentResolver.persistedUriPermissions
                    .filter { it.isReadPermission }
                    .map { it.uri }
                    .toSet()
            }.getOrDefault(emptySet())
            val allowLink = allGranted && uris.all { uri ->
                allowTreeLink ||
                    (uri.authority == MediaStore.AUTHORITY && fullMediaPerm) ||
                    uri in persistedSet
            }
            allowLink
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        PickerGuard.active = false
        val append = appendToPendingImport
        appendToPendingImport = false
        if (uris.isNotEmpty()) {
            showMediaPicker = false
            handlePickedUris(uris, append = append)
        }
    }

    val folderImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { treeUri ->
        PickerGuard.active = false
        val append = appendToPendingImport
        appendToPendingImport = false
        if (treeUri != null) {
            val treePersisted = runCatching {
                context.contentResolver.takePersistableUriPermission(
                    treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
                true
            }.getOrDefault(false)
            // /#7：点击后立刻给扫描反馈，真正的文件树遍历在 IO 线程分批进行。
            viewModel.beginFolderScan()
            scope.launch {
                val collected = try { withContext(Dispatchers.IO) {
                    collectDocumentTreeUris(
                        context,
                        treeUri,
                        maxDepth = 4,
                        maxFiles = 2000,
                        onProgress = { viewModel.updateFolderScan(it) },
                    )
                } } catch (failure: Exception) {
                    viewModel.endFolderScan()
                    if (failure is kotlinx.coroutines.CancellationException) throw failure
                    Toast.makeText(context, "无法读取这个文件夹，请重新选择", Toast.LENGTH_SHORT).show()
                    return@launch
                }
                if (collected.isEmpty()) {
                    viewModel.endFolderScan()
                    Toast.makeText(context, "该文件夹内没有可导入的文件", Toast.LENGTH_SHORT).show()
                } else {
                    viewModel.updateFolderScan(collected.size)
                    showMediaPicker = false
                    handlePickedUris(collected, append = append, allowTreeLink = treePersisted)
                }
            }
        }
    }

    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri ->
        PickerGuard.active = false
        val item = exportItem
        if (uri != null && item != null) {
            viewModel.export(item.id, uri)
        }
        exportItem = null
    }

    val deleteOriginalsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult(),
    ) { _ ->
    }

    fun requestDeleteOriginals(uris: List<Uri>) {
        viewModel.clearDeletePrompt()
        viewModel.clearMovePrompt()
        if (uris.isEmpty()) return

        var deletedDocuments = 0
        var failedDocuments = 0
        val mediaUris = mutableListOf<Uri>()
        uris.forEach { uri ->
            val mediaUri = if (uri.authority == MediaStore.AUTHORITY) {
                uri
            } else {
                runCatching { MediaStore.getMediaUri(context, uri) }.getOrNull()
            }
            if (mediaUri != null) {
                if (Build.VERSION.SDK_INT >= 30) {
                    mediaUris += mediaUri
                } else {
                    val deleted = runCatching {
                        context.contentResolver.delete(mediaUri, null, null) > 0
                    }.getOrDefault(false)
                    if (deleted) deletedDocuments++ else failedDocuments++
                }
            } else if (Build.VERSION.SDK_INT >= 30) {
                val deleted = runCatching {
                    DocumentsContract.deleteDocument(context.contentResolver, uri)
                }.getOrDefault(false)
                if (deleted) deletedDocuments++ else failedDocuments++
            } else {
                val deleted = runCatching {
                    DocumentsContract.deleteDocument(context.contentResolver, uri)
                }.getOrDefault(false)
                if (deleted) deletedDocuments++ else failedDocuments++
            }
        }

        if (mediaUris.isNotEmpty() && Build.VERSION.SDK_INT >= 30) {
            try {
                val request = MediaStore.createDeleteRequest(
                    context.contentResolver,
                    mediaUris,
                )
                deleteOriginalsLauncher.launch(
                    IntentSenderRequest.Builder(request.intentSender).build(),
                )
                if (failedDocuments > 0) {
                    Toast.makeText(
                        context,
                        "已请求删除相册媒体；另有 $failedDocuments 个文件需手动删除。",
                        Toast.LENGTH_LONG,
                    ).show()
                }
                return
            } catch (e: Exception) {
                Toast.makeText(
                    context,
                    "系统无法批量删除这些文件：${e.message}",
                    Toast.LENGTH_LONG,
                ).show()
            }
        }

        val message = when {
            deletedDocuments > 0 && failedDocuments == 0 ->
                "已在文件管理器里删除 $deletedDocuments 个原文件。"
            deletedDocuments > 0 ->
                "已删除 $deletedDocuments 个原文件，另有 $failedDocuments 个删除失败，请手动处理。"
            failedDocuments > 0 ->
                "这些文件无法由 App 删除，请在文件管理器里手动删除原文件。"
            else -> "没有可删除的原文件。"
        }
        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
    }

    fun openViewerList(list: List<MediaItem>, index: Int) {
        if (isDecoyMode || list.isEmpty()) return
        viewerAlbumId = null
        viewerMatches = list.mapNotNull { item -> item.semanticMatchMs?.let { item.id to it } }.toMap()
        viewerIds = list.map { it.id }
        // #2 立刻把裸下标换算成 mediaId，后续全部按 mediaId 定位。
        viewerMediaId = list.getOrNull(index.coerceIn(0, list.lastIndex))?.id ?: list.first().id
    }

    fun openAlbumViewer(album: Album, list: List<MediaItem>, index: Int) {
        if (isDecoyMode || list.isEmpty()) return
        viewerMatches = emptyMap()
        viewerAlbumId = album.id
        viewerIds = list.map { it.id }
        viewerMediaId = list.getOrNull(index.coerceIn(0, list.lastIndex))?.id ?: list.first().id
    }

    fun openFilteredViewer(filter: MediaFilterState, targetMediaId: Long) {
        if (isDecoyMode) return
        scope.launch {
            val ids = viewModel.loadFilteredIds(filter)
            if (ids.isNotEmpty()) {
                viewerAlbumId = null
                viewerMatches = emptyMap()
                viewerIds = ids
                viewerMediaId = targetMediaId
            }
        }
    }

    fun toggleTagForViewer(id: Long, tag: String) {
        viewModel.toggleTag(id, tag)
    }

    val navBarInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val navSpace = bottomNavHeight + 8.dp
    val fabBottom = bottomNavHeight + 12.dp
    val selectedNavPage by remember { derivedStateOf { homePagerState.targetPage } }
    val settledNavPage by remember { derivedStateOf { homePagerState.currentPage } }

    // 网格格子实际像素宽：缩略图按这个尺寸降采样解码，不再一上来就解 448px 全尺寸。
    val appDensity = androidx.compose.ui.platform.LocalDensity.current
    val screenWidthDp = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp
    val thumbTargetPx = remember(settings.layout, settings.gridColumns, screenWidthDp, appDensity) {
        val cols = if (settings.layout == "list") 1 else settings.gridColumns.coerceIn(1, 4)
        ((screenWidthDp.toFloat() / cols) * appDensity.density).toInt().coerceIn(96, 512)
    }

    CompositionLocalProvider(
        LocalAiFeatureSummaries provides aiFeatureSummaries,
        // #14 收藏只做单条覆盖，不重建分页流。
        LocalOptimisticFavorites provides optimisticFavorites,
        LocalThumbTargetPx provides thumbTargetPx,
        LocalGridQuickFavorite provides settings.gridQuickFavorite,
    ) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        MechaAmbientBackdrop()
        NavHost(
            navController = navController,
            startDestination = "home",
            enterTransition = {
                fadeIn(tween(PicTagTokens.motionStandard, easing = FastOutSlowInEasing)) +
                    slideInHorizontally(tween(PicTagTokens.motionStandard, easing = FastOutSlowInEasing)) { it / 14 }
            },
            exitTransition = { fadeOut(tween(PicTagTokens.motionFast)) },
            popEnterTransition = { fadeIn(tween(PicTagTokens.motionStandard, easing = FastOutSlowInEasing)) },
            popExitTransition = {
                fadeOut(tween(PicTagTokens.motionFast)) +
                    slideOutHorizontally(tween(PicTagTokens.motionStandard, easing = FastOutSlowInEasing)) { it / 14 }
            },
        ) {
            composable("home") {
                BackHandler(
                    enabled = settledNavPage != 0 &&
                        !homeSelectionActive &&
                        !albumDetailOpen,
                ) {
                    goToPage(0)
                }
                Box(modifier = Modifier.fillMaxSize()) {
                    HorizontalPager(
                        state = homePagerState,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                if (jumpAlpha.value != 1f) alpha = jumpAlpha.value
                                if (jumpRise.value != 0f) translationY = jumpRise.value
                            },
                        userScrollEnabled = !homeSelectionActive && pendingImport == null && !showMediaPicker && !showViewHistory && viewerMediaId == null && !showDuplicateScan,
                        beyondViewportPageCount = 0,
                    ) { page ->
                        when (page) {
                            0 -> GalleryScreen(
                                title = "图库",
                                pagedItems = pagedGalleryItems,
                                totalCount = if (isDecoyMode) 0 else galleryFilteredCount,
                                filterState = galleryFilter,
                                albums = albums,
                                viewModel = viewModel,
                                selectedTags = selectedTags,
                                excludedTags = excludedTags,
                                tagMatchMode = tagMatchMode,
                                onTagMatchModeChange = { tagMatchMode = it },
                                tagCountMode = tagCountMode,
                                onTagCountModeChange = { tagCountMode = it },
                                onClearTags = {
                                    selectedTags.clear()
                                    excludedTags.clear()
                                    tagCountMode = "all"
                                },
                                onRemoveTag = { tag -> selectedTags.remove(tag) },
                                onRemoveExcludedTag = { tag -> excludedTags.remove(tag) },
                                onSaveSmartAlbum = if (isDecoyMode) null else ({ name ->
                                    viewModel.createSmartAlbum(name, galleryFilter)
                                    Toast.makeText(context, "已保存智能合集「$name」", Toast.LENGTH_SHORT).show()
                                }),
                                favoriteTags = favoriteTags,
                                tagCounts = dbTagCounts,
                                tagGroups = tagGroups,
                                tagCatalog = tagCatalog,
                                onAddTag = { tag ->
                                    excludedTags.remove(tag)
                                    if (tag !in selectedTags) selectedTags.add(tag)
                                    query = ""
                                },
                                onOpenTagFilter = { showTagSheet = true },
                                query = query,
                                onQueryChange = { query = it },
                                r18 = r18,
                                onR18Change = { r18 = it },
                                mediaKind = mediaKind,
                                onMediaKindChange = { mediaKind = it },
                                layout = settings.layout,
                                onLayoutChange = onLayoutChange,
                                gridColumns = settings.gridColumns,
                                onGridColumnsChange = onGridColumnsChange,
                                sortBy = settings.sortBy,
                                sortAsc = settings.sortAsc,
                                onSortChange = onSortChange,
                                onReshuffle = onReshuffle,
                                onOpenMedia = { mediaId -> openFilteredViewer(galleryFilter, mediaId) },
                                onOpenItems = ::openViewerList,
                                onToggleFavorite = { id, fav -> viewModel.toggleFavorite(id, fav) },
                                onImport = {
                                    if (isDecoyMode) {
                                        Toast.makeText(context, "当前无可导入来源", Toast.LENGTH_SHORT).show()
                                    } else {
                                        appendToPendingImport = false
                                        showMediaPicker = true
                                    }
                                },
                                importProgress = if (!isDecoyMode && importState.running) {
                                    importState.fraction
                                } else {
                                    null
                                },
                                progressLabel = if (isDecoyMode) "" else importState.label,
                                isFavorites = false,
                                isActivePage = settledNavPage == page,
                                onSelectionModeChange = { homeSelectionActive = it },
                                onGoToGallery = {},
                                onOpenDuplicateScan = if (isDecoyMode) null else ({ showDuplicateScan = true }),
                                onOpenHistory = if (isDecoyMode) null else ({ showViewHistory = true }),
                                collapsedStacks = if (effectiveCollapseStacks) collapsedStackByCoverId else emptyMap(),
                                collapseStacksEnabled = collapseStacksEnabled,
                                onCollapseStacksChange = { onAutoStackAlbumsInGalleryChange(it) },
                                onOpenAlbumFromStack = ::openAlbumViewer,
                                onJumpToAlbumFromStack = { albumId ->
                                    externalOpenAlbumId = albumId
                                    goToPage(2)
                                },
                                bottomNavSpace = navSpace,
                                fabBottomProvider = { fabBottom },
                                scrollToTopRequest = scrollToTopRequests[page] ?: 0,
                            )
                            1 -> GalleryScreen(
                                title = "收藏",
                                pagedItems = pagedFavoriteItems,
                                totalCount = if (isDecoyMode) 0 else favoritesFilteredCount,
                                filterState = favoritesFilter,
                                albums = albums,
                                viewModel = viewModel,
                                selectedTags = selectedTags,
                                excludedTags = excludedTags,
                                tagMatchMode = tagMatchMode,
                                onTagMatchModeChange = { tagMatchMode = it },
                                tagCountMode = tagCountMode,
                                onTagCountModeChange = { tagCountMode = it },
                                onClearTags = {
                                    selectedTags.clear()
                                    excludedTags.clear()
                                    tagCountMode = "all"
                                },
                                onRemoveTag = { tag -> selectedTags.remove(tag) },
                                onRemoveExcludedTag = { tag -> excludedTags.remove(tag) },
                                onSaveSmartAlbum = if (isDecoyMode) null else ({ name ->
                                    viewModel.createSmartAlbum(name, favoritesFilter)
                                    Toast.makeText(context, "已保存智能合集「$name」", Toast.LENGTH_SHORT).show()
                                }),
                                favoriteTags = favoriteTags,
                                tagCounts = dbTagCounts,
                                tagGroups = tagGroups,
                                tagCatalog = tagCatalog,
                                onAddTag = { tag ->
                                    excludedTags.remove(tag)
                                    if (tag !in selectedTags) selectedTags.add(tag)
                                    query = ""
                                },
                                onOpenTagFilter = { showTagSheet = true },
                                query = query,
                                onQueryChange = { query = it },
                                r18 = r18,
                                onR18Change = { r18 = it },
                                layout = settings.layout,
                                onLayoutChange = onLayoutChange,
                                gridColumns = settings.gridColumns,
                                onGridColumnsChange = onGridColumnsChange,
                                sortBy = settings.sortBy,
                                sortAsc = settings.sortAsc,
                                onSortChange = onSortChange,
                                onReshuffle = onReshuffle,
                                onOpenMedia = { mediaId -> openFilteredViewer(favoritesFilter, mediaId) },
                                onOpenItems = ::openViewerList,
                                onToggleFavorite = { id, fav -> viewModel.toggleFavorite(id, fav) },
                                onImport = {
                                    if (!isDecoyMode) {
                                        appendToPendingImport = false
                                        showMediaPicker = true
                                    }
                                },
                                importProgress = if (!isDecoyMode && importState.running) {
                                    importState.fraction
                                } else {
                                    null
                                },
                                progressLabel = if (isDecoyMode) "" else importState.label,
                                isFavorites = true,
                                isActivePage = settledNavPage == page,
                                onSelectionModeChange = { homeSelectionActive = it },
                                onGoToGallery = { goToPage(0) },
                                bottomNavSpace = navSpace,
                                fabBottomProvider = { fabBottom },
                                scrollToTopRequest = scrollToTopRequests[page] ?: 0,
                            )
                            2 -> CollectionsScreen(
                                albums = albums,
                                smartAlbums = smartAlbums,
                                itemsById = albumItemsById,
                                viewModel = viewModel,
                                onCreate = { name -> viewModel.createAlbum(name) },
                                onRename = { album, newName -> viewModel.renameAlbum(album.id, newName) },
                                onDelete = { album -> viewModel.deleteAlbum(album.id) },
                                onCreateSmart = { name, filter -> viewModel.createSmartAlbum(name, filter) },
                                onRenameSmart = { smart, newName -> viewModel.renameSmartAlbum(smart.id, newName) },
                                onDeleteSmart = { smart -> viewModel.deleteSmartAlbum(smart.id) },
                                onRemoveItem = { albumId, itemId ->
                                    viewModel.toggleAlbumItem(albumId, itemId)
                                },
                                onToggleFavorite = { id -> viewModel.toggleFavorite(id) },
                                onOpen = ::openViewerList,
                                onOpenAlbum = ::openAlbumViewer,
                                onOpenFiltered = ::openFilteredViewer,
                                trashCount = trashItems.size,
                                onOpenTrash = {
                                    navController.navigate("trash") { launchSingleTop = true }
                                },
                                onOpenDuplicateScan = {
                                    if (!isDecoyMode) showDuplicateScan = true
                                },
                                onOpenSeriesOrganizer = {
                                    if (!isDecoyMode) {
                                        seriesFocusMediaId = null
                                        showSeriesOrganizer = true
                                    }
                                },
                                seriesCandidateCount = seriesCandidateCount,
                                externalOpenAlbumId = externalOpenAlbumId,
                                onConsumeExternalOpenAlbumId = { externalOpenAlbumId = null },
                                onSelectionModeChange = { albumSelectionActive = it },
                                gridColumns = settings.gridColumns,
                                onGridColumnsChange = onGridColumnsChange,
                                albumLayout = settings.albumLayout,
                                onAlbumLayoutChange = onAlbumLayoutChange,
                                onAlbumLayoutModeChange = { albumId, mode ->
                                    viewModel.setAlbumLayoutMode(albumId, mode)
                                },
                                onAlbumColumnsChange = { albumId, cols ->
                                    viewModel.setAlbumGridColumns(albumId, cols)
                                },
                                onAlbumStackToggle = { albumId, enabled ->
                                    viewModel.setAlbumStackInGallery(albumId, enabled)
                                    onAlbumStackDisabledChange(albumId, !enabled)
                                },
                                albumsMainLayout = settings.albumsMainLayout,
                                onAlbumsMainLayoutChange = onAlbumsMainLayoutChange,
                                albumsGridColumns = settings.albumsGridColumns,
                                onAlbumsGridColumnsChange = onAlbumsGridColumnsChange,
                                albumOrderIds = settings.albumOrderIds,
                                onAlbumOrderIdsChange = onAlbumOrderIdsChange,
                                onPrependAlbumOrderId = onPrependAlbumOrderId,
                                isActivePage = settledNavPage == page,
                                bottomNavSpace = navSpace,
                                fabBottomProvider = { fabBottom },
                                onDetailOpenChange = { albumDetailOpen = it },
                                scrollToTopRequest = scrollToTopRequests[page] ?: 0,
                            )
                            else -> SettingsScreen(
                                settings = effectiveSettings,
                                isDecoyMode = isDecoyMode,
                                tagCatalog = tagCatalog,
                                vaultStats = vaultStats,
                                onDarkThemeChange = onDarkThemeChange,
                                onLayoutChange = onLayoutChange,
                                onGridColumnsChange = onGridColumnsChange,
                                onSortChange = onSortChange,
                                onReshuffle = onReshuffle,
                                onTouchParticlesChange = onTouchParticlesChange,
                                onClearDepthCache = onClearDepthCache,
                                onSerialHighPrecisionChange = onSerialHighPrecisionChange,
                                onPerformanceTierChange = onPerformanceTierChange,
                                onBiometricUnlockChange = onBiometricUnlockChange,
                                onFlagSecureChange = onFlagSecureChange,
                                onSetPin = onSetPin,
                                onClearPin = onClearPin,
                                onSetDecoyPin = onSetDecoyPin,
                                onClearDecoyPin = onClearDecoyPin,
                                onTagPending = { density -> viewModel.tagPending(taggingDefaults.copy(sensitivity = density)) },
                                onRetryFailedTagging = { density ->
                                    viewModel.tagPending(taggingDefaults.copy(sensitivity = density), retryFailed = true)
                                },
                                taggingRunning = taggingState.running,
                                taggingState = taggingState,
                                onTaggingDefaultsChange = { change ->
                                    val next = change(taggingDefaults)
                                    if (next.sensitivity != taggingDefaults.sensitivity) pendingSensitivity = next.sensitivity
                                    if (next.automaticTagLimit != taggingDefaults.automaticTagLimit) pendingLimit = next.automaticTagLimit
                                    viewModel.updateTaggingDefaults(next)
                                    onTaggingDefaultsChange(change)
                                },
                                onSetTagThreshold = onSetTagThreshold,
                                onClearTagThresholds = onClearTagThresholds,
                                onDiagnose = { viewModel.diagnoseLatest(taggingDefaults) },
                                onClearDiagnostics = { viewModel.clearDiagnostics() },
                                diagnostics = diagnostics,
                                onResetAndRetag = { density, clearBeforeRetag, clearManualTags ->
                                    viewModel.retagAll(
                                        taggingDefaults.copy(sensitivity = density),
                                        clearBeforeRetag = clearBeforeRetag,
                                        clearManualTags = clearManualTags,
                                    )
                                },
                                onRepairSubjects = { density ->
                                    viewModel.repairSubjects(taggingDefaults.copy(sensitivity = density))
                                },
                                onResetAutoRating = { viewModel.resetAutoRating() },
                                bottomNavSpace = navSpace,
                                isActivePage = settledNavPage == page,
                                scrollToTopRequest = scrollToTopRequests[page] ?: 0,
                                onExportBackup = { uri -> viewModel.exportTags(uri) },
                                vaultArchiveState = vaultArchiveState,
                                onClearVaultArchiveMessage = { viewModel.clearVaultArchiveMessage() },
                                onExportVaultArchive = if (isDecoyMode) null else ({ uri, pass ->
                                    viewModel.exportVaultArchive(
                                        uri = uri,
                                        password = pass,
                                        favoriteTags = favoriteTags,
                                        tagThresholds = settings.tagThresholds,
                                    )
                                }),
                                onRestoreVaultArchive = if (isDecoyMode) null else ({ uri, pass ->
                                    viewModel.restoreVaultArchive(uri, pass) { restoredFavs, restoredThresholds ->
                                        if (restoredFavs.isNotEmpty()) {
                                            val merged = favoriteTags + restoredFavs
                                            favoriteTags = merged
                                            favoritePrefs.edit().putStringSet("tags", merged).apply()
                                        }
                                        if (restoredThresholds.isNotEmpty()) {
                                            onMergeTagThresholds(restoredThresholds)
                                        }
                                    }
                                }),
                                onOpenDuplicateScan = {
                                    if (!isDecoyMode) showDuplicateScan = true
                                },
                                trashCount = trashItems.size,
                                onEmptyTrash = { viewModel.emptyTrashNow() },
                                onTrashRetentionDaysChange = onTrashRetentionDaysChange,
                                maintenanceState = maintenanceState,
                                onSlimHistoricalThumbs = { viewModel.slimHistoricalThumbnails() },
                                onArchiveLargePngs = { viewModel.archiveLargePngsToWebp() },
                                onLoadSlimPreview = { viewModel.previewStorageSlim() },
                                missingSearchCount = if (isDecoyMode) null else missingSearchCount,
                                onBackfillMissingAiFeatures = { viewModel.backfillMissingAiFeatures(taggingDefaults) },
                                onReplayOnboarding = { showOnboardingReplay = true },
                                autoStackAlbumsInGallery = settings.autoStackAlbumsInGallery,
                                gridQuickFavorite = settings.gridQuickFavorite,
                                onAutoStackAlbumsInGalleryChange = onAutoStackAlbumsInGalleryChange,
                                onGridQuickFavoriteChange = onGridQuickFavoriteChange,
                                onTranslateApiChange = onTranslateApiChange,
                            )
                        }
                    }
                    AnimatedVisibility(
                        visible = !homeSelectionActive && !albumSelectionActive,
                        enter = slideInVertically(tween(PicTagTokens.motionStandard, easing = FastOutSlowInEasing)) { it } +
                            fadeIn(tween(PicTagTokens.motionFast)),
                        exit = slideOutVertically(tween(PicTagTokens.motionStandard, easing = FastOutSlowInEasing)) { it } +
                            fadeOut(tween(PicTagTokens.motionFast)),
                        modifier = Modifier.align(Alignment.BottomCenter),
                    ) {
                        MechaBottomNav(
                            currentPage = selectedNavPage,
                            pageProgressProvider = {
                                homePagerState.currentPage + homePagerState.currentPageOffsetFraction
                            },
                            onSelectPage = { index ->
                                if (index == settledNavPage) {
                                    scrollToTopRequests[index] = (scrollToTopRequests[index] ?: 0) + 1
                                } else {
                                    goToPage(index)
                                }
                            },
                            modifier = Modifier.onSizeChanged {
                                bottomNavHeight = with(density) { it.height.toDp() }
                            },
                        )
                    }
                }
            }
            composable("trash") {
                TrashScreen(
                    items = trashItems,
                    viewModel = viewModel,
                    layout = settings.layout,
                    onLayoutChange = onLayoutChange,
                    gridColumns = settings.gridColumns,
                    onGridColumnsChange = onGridColumnsChange,
                    retentionDays = settings.trashRetentionDays,
                    onBack = { navController.popBackStack() },
                    isActivePage = true,
                    onSelectionModeChange = {},
                    bottomNavSpace = navBarInset + 16.dp,
                )
            }
        }

        if (!isDecoyMode) {
            TransferFeedback(
                viewModel = viewModel,
                taggingDefaults = taggingDefaults,
                archiveVisibleInSettings = currentRoute == "home" && settledNavPage == 3,
                bottomPadding = when {
                    currentRoute == "home" && !homeSelectionActive ->
                        bottomNavHeight + (if (settledNavPage == 0) 76.dp else 12.dp)
                    else -> 16.dp
                },
                modifier = Modifier.align(Alignment.BottomEnd),
            )
        }
    }

    if (!isDecoyMode && deletePromptUris.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { viewModel.clearDeletePrompt() },
            title = { Text("原文件还在相册里") },
            text = {
                Text(
                    "已加密导入 ${deletePromptUris.size} 项。App 里的副本是私有加密文件，" +
                        "相册看不到；但导入前的原图/视频仍然在系统相册里。\n\n" +
                        "要让它们在相册里消失，需要让系统删除这些原文件。App 内副本不受影响。",
                )
            },
            confirmButton = {
                TextButton(onClick = { requestDeleteOriginals(deletePromptUris) }) {
                    Text("删除原文件")
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.clearDeletePrompt() }) {
                    Text("先保留")
                }
            },
        )
    }

    if (!isDecoyMode && moveOriginalUris.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { viewModel.clearMovePrompt() },
            title = { Text("已移动到 App") },
            text = {
                Text(
                    "已加密导入 ${moveOriginalUris.size} 项。移动模式会在导入成功后删除原文件，" +
                        "以释放手机空间；系统可能要求确认。\n\n" +
                        "如果暂时不想删除，可以稍后在文件管理器里手动处理。",
                )
            },
            confirmButton = {
                TextButton(onClick = { requestDeleteOriginals(moveOriginalUris) }) {
                    Text("删除原文件")
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.clearMovePrompt() }) {
                    Text("稍后")
                }
            },
        )
    }

    var showDiagnosticLogFromAlert by remember { mutableStateOf(false) }

    val activeTaggingAlert = taggingAlert
    if (!isDecoyMode && activeTaggingAlert != null && !showDiagnosticLogFromAlert) {
        val previewFailures = activeTaggingAlert.failures.take(15)
        AlertDialog(
            onDismissRequest = { viewModel.clearTaggingAlert() },
            title = { Text(activeTaggingAlert.title) },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(activeTaggingAlert.message)
                    if (previewFailures.isNotEmpty()) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            previewFailures.forEach { failure ->
                                Column(modifier = Modifier.fillMaxWidth()) {
                                    Text(
                                        failure.fileName,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        failure.reason,
                                        fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.padding(top = 1.dp),
                                    )
                                }
                            }
                            if (activeTaggingAlert.failures.size > previewFailures.size) {
                                Text(
                                    "…等共 ${activeTaggingAlert.failures.size} 项失败（已跳过并在列表保留失败标记）",
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    if (activeTaggingAlert.errorReportLogged) {
                        OutlinedButton(
                            onClick = { showDiagnosticLogFromAlert = true },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("查看错误日志")
                        }
                    }
                }
            },
            confirmButton = {
                if (activeTaggingAlert.canRetryFailed && activeTaggingAlert.failedCount > 0) {
                    TextButton(
                        onClick = {
                            viewModel.clearTaggingAlert()
                            viewModel.tagPending(taggingDefaults, retryFailed = true)
                        },
                    ) {
                        Text(
                            if (activeTaggingAlert.kind == TaggingAlertKind.COMPLETED_WITH_FAILURES) {
                                "重新打标 (${activeTaggingAlert.failedCount} 项)"
                            } else {
                                "重试失败项 (${activeTaggingAlert.failedCount} 项)"
                            },
                        )
                    }
                } else {
                    TextButton(onClick = { viewModel.clearTaggingAlert() }) {
                        Text("知道了")
                    }
                }
            },
            dismissButton = if (activeTaggingAlert.canRetryFailed && activeTaggingAlert.failedCount > 0) {
                {
                    TextButton(onClick = { viewModel.clearTaggingAlert() }) {
                        Text("暂不重试")
                    }
                }
            } else {
                null
            },
        )
    }

    if (!isDecoyMode && showDiagnosticLogFromAlert) {
        DiagnosticLogSheet(onDismiss = { showDiagnosticLogFromAlert = false })
    }

    if (!isDecoyMode && (!settings.onboardingCompleted || showOnboardingReplay)) {
        OnboardingTutorialDialog(
            onFinish = {
                showOnboardingReplay = false
                if (!settings.onboardingCompleted) {
                    onOnboardingCompletedChange(true)
                }
            },
        )
    }

    if (showTagSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false)
        ModalBottomSheet(
            onDismissRequest = { showTagSheet = false },
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
        ) {
            TagFilterSheet(
                enByZh = enByZh,
                tagGroups = tagGroups,
                tagCatalog = tagCatalog,
                tagThresholds = settings.tagThresholds,
                onSetTagThreshold = if (isDecoyMode) null else onSetTagThreshold,
                selectedTags = selectedTags,
                excludedTags = excludedTags,
                tagMatchMode = tagMatchMode,
                onTagMatchModeChange = { tagMatchMode = it },
                tagCountMode = tagCountMode,
                onTagCountModeChange = { tagCountMode = it },
                counts = if (isDecoyMode) emptyMap() else dbTagCounts,
                favoriteTags = favoriteTags,
                resultCount = when {
                    isDecoyMode -> 0
                    homePagerState.currentPage == 1 -> favoritesFilteredCount
                    else -> galleryFilteredCount
                },
                onToggle = { tag ->
                    excludedTags.remove(tag)
                    if (tag in selectedTags) selectedTags.remove(tag) else selectedTags.add(tag)
                },
                onToggleExclude = { tag ->
                    selectedTags.remove(tag)
                    if (tag in excludedTags) excludedTags.remove(tag) else excludedTags.add(tag)
                },
                onToggleFavorite = toggleFavoriteTag,
                onClear = {
                    selectedTags.clear()
                    excludedTags.clear()
                    tagCountMode = "all"
                },
                onDone = {
                    scope.launch { sheetState.hide() }.invokeOnCompletion { showTagSheet = false }
                },
            )
        }
    }

    if (!isDecoyMode && showViewHistory) {
        ViewHistoryOverlay(
            entries = viewHistory,
            viewModel = viewModel,
            onOpenAt = ::openViewerList,
            onClearHistory = { viewModel.clearViewHistory() },
            onDismiss = { showViewHistory = false },
        )
    }

    AnimatedVisibility(
        modifier = Modifier.zIndex(if (showSeriesOrganizer && seriesPreview) 2f else 0f),
        visible = !isDecoyMode && viewerMediaId != null,
        enter = fadeIn(tween(150, easing = FastOutSlowInEasing)) +
            scaleIn(
                animationSpec = spring(
                    dampingRatio = 0.82f,
                    stiffness = Spring.StiffnessMedium,
                ),
                initialScale = 0.92f,
            ),
        exit = fadeOut(tween(115, easing = FastOutSlowInEasing)) +
            scaleOut(animationSpec = tween(115, easing = FastOutSlowInEasing), targetScale = 0.96f),
    ) {
        val initialMediaId = viewerMediaId
        if (!isDecoyMode && initialMediaId != null) {
            ViewerOverlay(
                viewerIds = viewerIds,
                viewerMatches = viewerMatches,
                initialMediaId = initialMediaId,
                albums = albums,
                exportState = exportState,
                tagGroups = tagGroups,
                tagCatalog = tagCatalog,
                tagCounts = dbTagCounts,
                enByZh = enByZh,
                favoriteTags = favoriteTags,
                viewModel = viewModel,
                onClose = {
                    seriesPreview = false
                    viewerMediaId = null
                    viewerAlbumId = null
                },
                onToggleFavorite = { id -> viewModel.toggleFavorite(id) },
                onToggleR18 = { id -> viewModel.toggleR18(id) },
                onToggleTag = ::toggleTagForViewer,
                onToggleTagFavorite = toggleFavoriteTag,
                onToggleAlbum = { albumId, itemId ->
                    viewModel.toggleAlbumItem(albumId, itemId)
                },
                onCreateAlbum = { name ->
                    viewModel.createAlbum(name)
                },
                onExport = { item ->
                    exportItem = item
                    PickerGuard.active = true
                    exportLauncher.launch(item.name)
                },
                onTrashItem = { item ->
                    viewModel.moveToTrash(item.id)
                    val pos = viewerIds.indexOf(item.id)
                    val nextIds = viewerIds.filter { it != item.id }
                    viewerIds = nextIds
                    // 删掉当前这张后，把“下一张”的 mediaId 作为新的锚点。
                    viewerMediaId = if (nextIds.isEmpty()) {
                        null
                    } else {
                        nextIds[pos.coerceAtLeast(0).coerceAtMost(nextIds.lastIndex)]
                    }
                },
                onPermanentDeleteItem = { item ->
                    viewModel.permanentlyDelete(listOf(item.id))
                    val pos = viewerIds.indexOf(item.id)
                    val nextIds = viewerIds.filter { it != item.id }
                    viewerIds = nextIds
                    viewerMediaId = if (nextIds.isEmpty()) {
                        null
                    } else {
                        nextIds[pos.coerceAtLeast(0).coerceAtMost(nextIds.lastIndex)]
                    }
                },
                tagThresholds = settings.tagThresholds,
                onAdjustTagThreshold = { tagZh, delta ->
                    tagCatalog?.byZh?.get(tagZh)?.let { rule ->
                        onAdjustTagThreshold(rule.id, TagCatalog.defaultThreshold(rule), delta)
                    }
                },
                onFilterByTag = { tag ->
                    viewerMediaId = null
                    selectedTags.clear()
                    selectedTags.add(tag)
                    goToPage(0)
                },
                ignoredSeriesSignatures = settings.ignoredSeriesSignatures,
                onSwitchViewerIds = { nextIds, nextMediaId ->
                    if (nextIds.isNotEmpty()) {
                        viewerMatches = emptyMap()
                        viewerIds = nextIds
                        viewerMediaId = nextMediaId
                    }
                },
                onJumpToAlbum = { albumId ->
                    viewerMediaId = null
                    externalOpenAlbumId = albumId
                    goToPage(2)
                },
                translateApiConfig = com.pictag.app.data.OnlineVlmConfig(
                    enabled = settings.translateApiEnabled,
                    baseUrl = settings.translateApiBaseUrl,
                    apiKey = settings.translateApiKey,
                    model = settings.translateApiModel,
                ),
                onOpenSeriesForMedia = { mediaId ->
                    seriesFocusMediaId = mediaId
                    showSeriesOrganizer = true
                },
                albumContext = viewerAlbumId?.let { aid -> albums.firstOrNull { it.id == aid } },
            )
        }
    }

    if (!isDecoyMode && showSeriesOrganizer) {
        SeriesOrganizerSheet(
            viewModel = viewModel,
            ignoredSignatures = settings.ignoredSeriesSignatures,
            onIgnoreSignatures = onIgnoreSeriesSignatures,
            previewVisible = seriesPreview && viewerMediaId != null,
            onClearIgnored = onClearIgnoredSeriesSignatures,
            onOpenPreview = { items, index ->
                seriesPreview = true
                openViewerList(items, index)
            },
            onCreatedOrMerged = { msg, _ ->
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            },
            onDismiss = { seriesPreview = false; showSeriesOrganizer = false },
            focusMediaId = seriesFocusMediaId,
        )
    }

    AnimatedVisibility(
        visible = !isDecoyMode && showDuplicateScan,
        enter = fadeIn(tween(160, easing = FastOutSlowInEasing)) +
            slideInVertically(tween(200, easing = FastOutSlowInEasing)) { it / 16 },
        exit = fadeOut(tween(120, easing = FastOutSlowInEasing)) +
            slideOutVertically(tween(140, easing = FastOutSlowInEasing)) { it / 20 },
    ) {
        if (!isDecoyMode && showDuplicateScan) {
            DuplicateCleanupDialog(
                viewModel = viewModel,
                onDismiss = { showDuplicateScan = false },
            )
        }
    }

    var lastPendingImport by remember { mutableStateOf<PendingImport?>(null) }
    if (pendingImport != null) {
        lastPendingImport = pendingImport
    }
    AnimatedVisibility(
        visible = !isDecoyMode && pendingImport != null,
        enter = fadeIn(tween(160, easing = FastOutSlowInEasing)) +
            slideInVertically(tween(200, easing = FastOutSlowInEasing)) { it / 16 },
        exit = fadeOut(tween(120, easing = FastOutSlowInEasing)) +
            slideOutVertically(tween(140, easing = FastOutSlowInEasing)) { it / 20 },
    ) {
        val activePending = pendingImport ?: lastPendingImport
        if (!isDecoyMode && activePending != null) {
            ImportOptionsDialog(
                pending = activePending,
                defaults = taggingDefaults,
                onEmptyTrash = { viewModel.emptyTrashNow() },
                onAddMoreMedia = {
                    appendToPendingImport = true
                    showMediaPicker = true
                },
                onAddFolder = {
                    appendToPendingImport = true
                    PickerGuard.active = true
                    folderImportLauncher.launch(null)
                },
                onCancel = { viewModel.cancelPendingImport() },
                onConfirm = { options -> viewModel.confirmImport(options) },
            )
        }
    }

    AnimatedVisibility(
        visible = !isDecoyMode && showMediaPicker,
        enter = fadeIn(tween(160, easing = FastOutSlowInEasing)) +
            slideInVertically(tween(200, easing = FastOutSlowInEasing)) { it / 16 },
        exit = fadeOut(tween(120, easing = FastOutSlowInEasing)) +
            slideOutVertically(tween(140, easing = FastOutSlowInEasing)) { it / 20 },
    ) {
        if (!isDecoyMode && showMediaPicker) {
            LocalMediaPickerScreen(
                isAppendMode = appendToPendingImport && pendingImport != null,
                alreadySelectedUris = pendingImport?.uris?.toSet().orEmpty(),
                onCancel = {
                    showMediaPicker = false
                    appendToPendingImport = false
                },
                onConfirmSelection = { uris ->
                    val append = appendToPendingImport && pendingImport != null
                    appendToPendingImport = false
                    showMediaPicker = false
                    handlePickedUris(uris, append = append)
                },
                onOpenFolderPicker = {
                    PickerGuard.active = true
                    folderImportLauncher.launch(null)
                },
                onOpenSystemFiles = {
                    PickerGuard.active = true
                    importLauncher.launch(arrayOf("*/*"))
                },
            )
        }
    }
    if (!isDecoyMode && importScanState.running) {
        ImportScanDialog(importScanState)
    }
    }
}

private fun collectDocumentTreeUris(
    context: Context,
    treeUri: Uri,
    maxDepth: Int,
    maxFiles: Int,
    onProgress: (Int) -> Unit = {},
): List<Uri> {
    val root = DocumentFile.fromTreeUri(context, treeUri) ?: return emptyList()
    val collected = ArrayList<Uri>(64)
    val queue = ArrayDeque<Pair<DocumentFile, Int>>()
    queue.addLast(root to 0)
    while (queue.isNotEmpty() && collected.size < maxFiles) {
        val (dir, depth) = queue.removeFirst()
        val children = runCatching { dir.listFiles() }.getOrNull() ?: continue
        for (child in children) {
            if (collected.size >= maxFiles) break
            val name = child.name.orEmpty()
            if (name.startsWith(".")) continue
            if (child.isDirectory) {
                if (depth < maxDepth) {
                    queue.addLast(child to (depth + 1))
                }
            } else if (child.isFile && child.canRead()) {
                collected += child.uri
                // 每 25 个文件回报一次，UI 能显示「正在读取文件 (420)...」。
                if (collected.size % 25 == 0) onProgress(collected.size)
            }
        }
    }
    return collected
}

@Composable
private fun TransferFeedback(
    viewModel: GalleryViewModel,
    taggingDefaults: com.pictag.app.data.TaggingOptions,
    archiveVisibleInSettings: Boolean,
    bottomPadding: Dp,
    modifier: Modifier = Modifier,
) {
    val databaseError by viewModel.databaseError.collectAsStateWithLifecycle()
    val importState by viewModel.importState.collectAsStateWithLifecycle()
    val exportState by viewModel.exportState.collectAsStateWithLifecycle()
    val vaultArchiveState by viewModel.vaultArchiveState.collectAsStateWithLifecycle()
    val maintenanceState by viewModel.maintenanceState.collectAsStateWithLifecycle()
    val taggingState by viewModel.taggingState.collectAsStateWithLifecycle()
    val message = databaseError?.let { "数据库错误：$it" }
        ?: vaultArchiveState.message
        ?: exportState.message
        ?: importState.message
        ?: taggingState.message
        ?: maintenanceState.message
    var progressOverlayExpanded by rememberSaveable { mutableStateOf(true) }
    Column(
        modifier = modifier
            .widthIn(max = 360.dp)
            .navigationBarsPadding()
            .padding(horizontal = 16.dp)
            .padding(bottom = bottomPadding),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        val anyProgress = importState.running || vaultArchiveState.running ||
            exportState.running || maintenanceState.running || taggingState.running
        if (anyProgress && !progressOverlayExpanded) {
            CollapsedProgressPill(
                fraction = when {
                    importState.running && taggingState.running -> null
                    importState.running -> importState.displayFraction
                    taggingState.running -> taggingState.displayFraction
                    maintenanceState.running -> maintenanceState.displayFraction
                    exportState.running -> exportState.displayFraction
                    else -> vaultArchiveState.displayFraction
                },
                label = when {
                    importState.running && taggingState.running ->
                        "导入 ${importState.processed}/${importState.total} · 已打标 ${taggingState.processed}"
                    importState.running -> "导入中"
                    taggingState.running -> when {
                        taggingState.phase == "cancelling" -> "正在停止打标"
                        taggingState.paused -> "打标已暂停"
                        taggingState.failedCount > 0 -> "打标中 · 失败${taggingState.failedCount}"
                        else -> if (importState.message != null) "导入结束 · 打标中" else "打标中"
                    }
                    maintenanceState.running -> "优化中"
                    exportState.running -> "导出中"
                    else -> "处理中"
                },
                onExpand = { progressOverlayExpanded = true },
                modifier = Modifier.align(Alignment.End),
            )
        } else {
        if (anyProgress) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.92f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .clickable { progressOverlayExpanded = false },
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.Default.ExpandMore,
                            contentDescription = "收起进度浮窗",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
        if (importState.running) {
            ImportProgressHudCard(
                state = importState,
                onTogglePause = { viewModel.togglePauseImport() },
                onCancel = { viewModel.cancelImport() },
            )
        }
        if (vaultArchiveState.running && !archiveVisibleInSettings) {
            TransferProgressHudCard(
                state = vaultArchiveState,
                fallbackTitle = "正在处理 .ptvault 归档…",
            )
        }
        if (exportState.running) {
            TransferProgressHudCard(
                state = exportState,
                fallbackTitle = "正在加密导出…",
            )
        }
        if (maintenanceState.running) {
            TransferProgressHudCard(
                state = maintenanceState,
                fallbackTitle = "正在优化本地存储…",
            )
        }
        if (taggingState.running) {
            TaggingProgressHudCard(
                state = taggingState,
                onTogglePause = { viewModel.togglePauseTagging() },
                onStop = { viewModel.stopTaggingNow() },
            )
        }
        }
        if (message != null) {
            var showFailureDetails by remember { mutableStateOf(false) }
            val activeFailures = if (message == taggingState.message) {
                taggingState.failures
            } else {
                emptyList()
            }
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                ),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(message, fontSize = 12.sp, modifier = Modifier.weight(1f))
                    if (activeFailures.isNotEmpty()) {
                        TextButton(onClick = { showFailureDetails = true }) {
                            Text("查看失败项")
                        }
                    }
                    TextButton(
                        onClick = {
                            when {
                                databaseError != null -> Unit
                                vaultArchiveState.message != null -> viewModel.clearVaultArchiveMessage()
                                exportState.message != null -> viewModel.clearExportMessage()
                                importState.message != null -> viewModel.clearImportMessage()
                                taggingState.message != null -> viewModel.clearTaggingMessage()
                                else -> viewModel.clearMaintenanceMessage()
                            }
                        },
                    ) {
                        Text(if (databaseError != null) "关闭" else "知道了")
                    }
                }
            }
            if (showFailureDetails && activeFailures.isNotEmpty()) {
                AlertDialog(
                    onDismissRequest = { showFailureDetails = false },
                    title = { Text("打标失败项目 (${activeFailures.size})") },
                    text = {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 360.dp)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            activeFailures.forEach { failure ->
                                Column(modifier = Modifier.fillMaxWidth()) {
                                    Text(
                                        failure.fileName,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        failure.reason,
                                        fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.padding(top = 2.dp),
                                    )
                                }
                            }
                        }
                    },
                    confirmButton = {
                        TextButton(onClick = {
                            showFailureDetails = false
                            viewModel.tagPending(taggingDefaults, retryFailed = true)
                        }) {
                            Text("重试")
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { showFailureDetails = false }) {
                            Text("关闭")
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun ImportScanDialog(scan: com.pictag.app.TransferUiState) {
    androidx.compose.ui.window.Dialog(
        onDismissRequest = {},
        properties = androidx.compose.ui.window.DialogProperties(
            dismissOnBackPress = false, dismissOnClickOutside = false,
        ),
    ) {
        Card(shape = androidx.compose.foundation.shape.RoundedCornerShape(24.dp)) {
            androidx.compose.foundation.layout.Column(
                Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text("准备导入", style = MaterialTheme.typography.titleMedium)
                val total = scan.total
                val count = scan.processed.coerceIn(0, total.coerceAtLeast(0))
                if (total > 0) {
                    androidx.compose.material3.LinearProgressIndicator(
                        progress = { count.toFloat() / total }, modifier = Modifier.fillMaxWidth(),
                    )
                    Text(scan.label.trimEnd('…') + "  $count / $total", style = MaterialTheme.typography.bodyMedium)
                } else {
                    androidx.compose.material3.LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    Text(scan.stage, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}
