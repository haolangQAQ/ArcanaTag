package com.pictag.app.ui

import android.os.SystemClock
import android.widget.Toast
import kotlin.math.roundToInt
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridItemScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed as lazyRowItemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridItemScope
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Collections
import androidx.compose.material.icons.filled.CollectionsBookmark
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DriveFileRenameOutline
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.LocalOffer
import androidx.compose.material.icons.filled.Photo
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.itemContentType
import androidx.paging.compose.itemKey
import com.pictag.app.GalleryViewModel
import com.pictag.app.PickerGuard
import com.pictag.app.data.Album
import com.pictag.app.data.GalleryListPolicy
import com.pictag.app.data.MediaFilterState
import com.pictag.app.data.MediaItem
import com.pictag.app.data.SemanticSearchHit
import com.pictag.app.data.TRASH_RETENTION_DAYS
import com.pictag.app.data.TagCatalog
import com.pictag.app.ui.theme.LocalPicTagAccents
import com.pictag.app.ui.theme.PicTagTokens
import com.pictag.app.ui.theme.PicTagType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GalleryScreen(
    title: String,
    tagGroups: List<Pair<String, List<String>>>,
    tagCatalog: TagCatalog? = null,
    onAddTag: (String) -> Unit,
    pagedItems: LazyPagingItems<MediaItem>,
    totalCount: Int,
    filterState: MediaFilterState,
    albums: List<Album>,
    viewModel: GalleryViewModel,
    selectedTags: List<String>,
    excludedTags: List<String> = emptyList(),
    tagMatchMode: String = "and",
    onTagMatchModeChange: (String) -> Unit = {},
    tagCountMode: String = "all",
    onTagCountModeChange: (String) -> Unit = {},
    onClearTags: () -> Unit,
    onRemoveTag: (String) -> Unit = {},
    onRemoveExcludedTag: (String) -> Unit = {},
    onSaveSmartAlbum: ((String) -> Unit)? = null,
    favoriteTags: Set<String> = emptySet(),
    tagCounts: Map<String, Int> = emptyMap(),
    onOpenTagFilter: () -> Unit,
    query: String,
    onQueryChange: (String) -> Unit,
    r18: String,
    onR18Change: (String) -> Unit,
    mediaKind: String = "all",
    onMediaKindChange: (String) -> Unit = {},
    layout: String,
    onLayoutChange: (String) -> Unit,
    gridColumns: Int = 3,
    onGridColumnsChange: (Int) -> Unit,
    sortBy: String,
    sortAsc: Boolean,
    onSortChange: (String, Boolean) -> Unit,
    onReshuffle: () -> Unit = {},
    onOpenMedia: (Long) -> Unit,
    onOpenItems: (List<MediaItem>, Int) -> Unit = { _, _ -> },
    onToggleFavorite: (Long, Boolean) -> Unit,
    onImport: () -> Unit,
    importProgress: Float?,
    progressLabel: String,
    isFavorites: Boolean,
    isActivePage: Boolean,
    onSelectionModeChange: (Boolean) -> Unit,
    onGoToGallery: () -> Unit,
    onOpenDuplicateScan: (() -> Unit)? = null,
    onOpenHistory: (() -> Unit)? = null,
    collapsedStacks: Map<Long, Pair<Album, List<MediaItem>>> = emptyMap(),
    collapseStacksEnabled: Boolean = true,
    onCollapseStacksChange: ((Boolean) -> Unit)? = null,
    onOpenAlbumFromStack: ((Album, List<MediaItem>, Int) -> Unit)? = null,
    onJumpToAlbumFromStack: ((Long) -> Unit)? = null,
    bottomNavSpace: Dp,
    fabBottomProvider: () -> Dp,
    scrollToTopRequest: Int,
) {
    var showDisplaySheet by remember { mutableStateOf(false) }
    var showSaveSmartDialog by remember { mutableStateOf(false) }
    var smartAlbumName by remember { mutableStateOf("") }
    val gridState = rememberLazyGridState()
    val staggeredState = rememberLazyStaggeredGridState()
    val listState = rememberLazyListState()
    val smoothParallax = rememberSmoothScrollParallax()
    val scope = rememberCoroutineScope()
    var expandedStackAlbumId by remember { mutableStateOf<Long?>(null) }
    val stackPushSpring = remember {
        spring<IntOffset>(dampingRatio = 0.84f, stiffness = 320f)
    }

    val atTop by remember(layout) {
        derivedStateOf {
            when (layout) {
                "staggered" -> staggeredState.firstVisibleItemIndex == 0
                "list" -> listState.firstVisibleItemIndex == 0
                else -> gridState.firstVisibleItemIndex == 0
            }
        }
    }

    LaunchedEffect(scrollToTopRequest) {
        if (scrollToTopRequest > 0) {
            runCatching {
                when (layout) {
                    "staggered" -> staggeredState.animateScrollToItem(0)
                    "list" -> listState.animateScrollToItem(0)
                    else -> gridState.animateScrollToItem(0)
                }
            }
        }
    }

    val showImportFab = !isFavorites
    val selectedIds = remember { mutableStateListOf<Long>() }
    var selectionMode by remember { mutableStateOf(false) }
    val density = LocalDensity.current
    var actionBarHeight by remember { mutableStateOf(112.dp) }
    var showDeleteDialog by remember { mutableStateOf(false) }
    var showPermanentDeleteConfirm by remember { mutableStateOf(false) }
    var showAlbumDialog by remember { mutableStateOf(false) }
    var showRetagDialog by remember { mutableStateOf(false) }
    var batchTagSheet by remember { mutableStateOf(false) }
    var renameSingleTarget by remember { mutableStateOf<MediaItem?>(null) }
    var renameBatchTargets by remember { mutableStateOf<List<MediaItem>?>(null) }
    var pendingExportIds by remember { mutableStateOf<List<Long>>(emptyList()) }
    val context = LocalContext.current
    val snapshotItems = pagedItems.itemSnapshotList.items
    val selectedVisible = snapshotItems.filter { it.id in selectedIds }
    val allSelectedFavorite =
        selectedVisible.isNotEmpty() && selectedVisible.all { it.favorite }
    val allSelectedR18 =
        selectedVisible.isNotEmpty() && selectedVisible.all { it.isR18 }

    fun clearSelection() {
        selectedIds.clear()
        selectionMode = false
    }

    fun toggleSelection(id: Long) {
        if (id in selectedIds) selectedIds.remove(id) else selectedIds.add(id)
        if (selectedIds.isEmpty()) selectionMode = false
    }

    fun startSelection(id: Long) {
        selectionMode = true
        if (id !in selectedIds) selectedIds.add(id)
    }

    BackHandler(enabled = selectionMode) {
        clearSelection()
    }

    LaunchedEffect(selectionMode, isActivePage) {
        if (isActivePage) onSelectionModeChange(selectionMode)
    }

    val exportTreeLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        PickerGuard.active = false
        if (uri != null && pendingExportIds.isNotEmpty()) {
            viewModel.exportSelected(pendingExportIds, uri)
            clearSelection()
        }
        pendingExportIds = emptyList()
    }

    val accents = LocalPicTagAccents.current
    val haptics = LocalHapticFeedback.current
    var dragSelectActive by remember { mutableStateOf(false) }
    var dragPointerPos by remember { mutableStateOf(Offset.Zero) }
    var dragViewportSize by remember { mutableStateOf(IntSize.Zero) }
    var dragAnchorIdx by remember { mutableStateOf(-1) }
    var dragLastIdx by remember { mutableStateOf(-1) }
    var dragPreSelected by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var dragAdding by remember { mutableStateOf(true) }
    var lastLongPressSelectAtMs by remember { mutableLongStateOf(0L) }

    fun applyDragSelectionRange(fromIdx: Int, toIdx: Int, adding: Boolean) {
        val count = pagedItems.itemCount
        if (count <= 0) return
        val lo = minOf(fromIdx, toIdx).coerceIn(0, count - 1)
        val hi = maxOf(fromIdx, toIdx).coerceIn(0, count - 1)
        val next = LinkedHashSet(dragPreSelected)
        for (i in lo..hi) {
            val id = pagedItems.peek(i)?.id ?: continue
            if (adding) next += id else next -= id
        }
        selectedIds.clear()
        selectedIds.addAll(next)
    }

    LaunchedEffect(dragSelectActive, layout) {
        if (!dragSelectActive) return@LaunchedEffect
        val edgePx = with(density) { 56.dp.toPx() }
        val maxStepPx = with(density) { 14.dp.toPx() }
        while (dragSelectActive) {
            withFrameNanos {
                val h = dragViewportSize.height.toFloat()
                if (h > edgePx * 2f) {
                    val y = dragPointerPos.y
                    val scrollDelta = when {
                        y < edgePx -> -((edgePx - y) / edgePx).coerceIn(0f, 1f) * maxStepPx
                        y > h - edgePx -> ((y - (h - edgePx)) / edgePx).coerceIn(0f, 1f) * maxStepPx
                        else -> 0f
                    }
                    if (scrollDelta != 0f) {
                        scope.launch {
                            when (layout) {
                                "staggered" -> staggeredState.scrollBy(scrollDelta)
                                "grid" -> gridState.scrollBy(scrollDelta)
                            }
                        }
                    }
                }
            }
        }
    }

    val semanticOutcome by produceState<com.pictag.app.data.SemanticSearchOutcome>(
        initialValue = com.pictag.app.data.SemanticSearchOutcome(
            emptyList(),
            com.pictag.app.data.SemanticSearchMode.LEXICAL_ONLY_NO_QUERY,
        ),
        query,
        filterState,
        isFavorites,
    ) {
        val trimmed = query.trim()
        if (trimmed.length < 2) {
            value = com.pictag.app.data.SemanticSearchOutcome(
                emptyList(),
                com.pictag.app.data.SemanticSearchMode.LEXICAL_ONLY_NO_QUERY,
            )
            return@produceState
        }
        delay(180)
        value = withContext(Dispatchers.IO) {
            viewModel.semanticSearchOutcome(trimmed, filterState)
        }
    }
    val semanticHits = semanticOutcome.hits
    // WP5 8.1：语义模型不兼容时明确告知"当前使用标签搜索"，不把全 0 相似度包装成正常排序。
    val semanticDegradedNotice = query.trim().length >= 2 &&
        !semanticOutcome.semanticActive &&
        semanticOutcome.mode != com.pictag.app.data.SemanticSearchMode.LEXICAL_ONLY_NO_QUERY
    val semanticFallbackActive = query.trim().length >= 2 &&
        pagedItems.itemCount == 0 &&
        semanticHits.isNotEmpty()
    val hitItemsList = remember(semanticHits) { semanticHits.map { it.item } }
    val extraSemanticHits = remember(semanticHits, pagedItems.itemCount, snapshotItems) {
        if (pagedItems.itemCount == 0) {
            emptyList()
        } else {
            val visibleIds = snapshotItems.take(40).mapTo(HashSet()) { it.id }
            semanticHits.filter { it.item.id !in visibleIds }
        }
    }
    var hasLoadedOnce by remember(filterState) { mutableStateOf(false) }
    LaunchedEffect(pagedItems.loadState.refresh, pagedItems.itemCount) {
        if (pagedItems.loadState.refresh is LoadState.NotLoading || pagedItems.itemCount > 0) {
            hasLoadedOnce = true
        }
    }
    val isEmpty = (pagedItems.loadState.refresh is LoadState.NotLoading || hasLoadedOnce) &&
        pagedItems.itemCount == 0 &&
        semanticHits.isEmpty() &&
        importProgress == null
    val hasMeaningfulFilter = selectedTags.isNotEmpty() ||
        excludedTags.isNotEmpty() ||
        tagCountMode != "all" ||
        r18 != "all" ||
        mediaKind != "all"
    val noFilters = !hasMeaningfulFilter && query.isBlank()
    val canSaveSmart = (hasMeaningfulFilter || (query.isNotBlank() && (totalCount > 0 || semanticHits.isNotEmpty()))) &&
        onSaveSmartAlbum != null

    LaunchedEffect(selectionMode, filterState, layout) {
        if (selectionMode || filterState.hasActiveCriteria || !filterState.collapseClusterStacks) {
            expandedStackAlbumId = null
        }
    }
    LaunchedEffect(collapsedStacks) {
        val activeId = expandedStackAlbumId
        if (activeId != null && collapsedStacks.values.none { it.first.id == activeId }) {
            expandedStackAlbumId = null
        }
    }
    val expandedMatch = if (!selectionMode && expandedStackAlbumId != null) {
        val targetId = expandedStackAlbumId
        val idx = (0 until pagedItems.itemCount).firstOrNull { i ->
            val it = pagedItems.peek(i)
            it != null && collapsedStacks[it.id]?.first?.id == targetId
        } ?: -1
        if (idx >= 0) {
            val coverItem = pagedItems.peek(idx)
            val entry = coverItem?.let { collapsedStacks[it.id] }
            if (coverItem != null && entry != null) Triple(idx, coverItem.id, entry) else null
        } else {
            null
        }
    } else {
        null
    }
    val hasCollapsibleAlbums = remember(albums) {
        albums.any { it.collapseInGallery && it.itemIds.size >= 2 }
    }
    // #14 只有展开 / 收起堆叠时整列才会重排，这时才需要位移动画。
    // 普通浏览时的分页刷新（收藏、打标回写都会让 media 表失效）必须关掉动画，
    // 否则占位符 key 换成 mediaId key 的瞬间，整屏卡片会带着弹簧重新落位 = “乱飞”。
    val animatePlacement = GalleryListPolicy.shouldAnimatePlacement(expandedMatch != null)

    Box(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            if (selectionMode) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    shape = CircleShape,
                    color = accents.glass,
                    border = BorderStroke(1.dp, prismaticBorderBrush(0.8f)),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp)
                            .padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = { clearSelection() }) {
                            Icon(Icons.Default.Close, contentDescription = "退出多选")
                        }
                        Text(
                            "已选 ${selectedIds.size} 项",
                            style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f),
                        )
                        Surface(
                            onClick = {
                                // 反选：严格对"当前可见（当前筛选结果）"取补集，可见范围外的选择保留。
                                scope.launch {
                                    val allIds = viewModel.loadFilteredIds(filterState)
                                    val next = SelectionOps.invert(selectedIds.toSet(), allIds)
                                    selectedIds.clear()
                                    selectedIds.addAll(next)
                                    if (selectedIds.isEmpty()) selectionMode = false
                                }
                            },
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.padding(end = 6.dp),
                        ) {
                            Text(
                                text = "反选",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                            )
                        }
                        Surface(
                            onClick = {
                                if (totalCount > 0 && selectedIds.size >= totalCount) {
                                    selectedIds.clear()
                                } else {
                                    scope.launch {
                                        val allIds = viewModel.loadFilteredIds(filterState)
                                        selectedIds.clear()
                                        selectedIds.addAll(allIds)
                                    }
                                }
                            },
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.primaryContainer,
                        ) {
                            Text(
                                text = if (totalCount > 0 && selectedIds.size >= totalCount) "取消全选" else "全选",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                            )
                        }
                    }
                }
            } else {
                AntigravityMasthead(
                    overline = if (isFavorites) {
                        "02 // CURATED FAVORITES"
                    } else {
                        "01 // ZERO-G ENCRYPTED VAULT"
                    },
                    title = if (isFavorites) "收藏" else title.ifBlank { "ArcanaTag" },
                    editorialSubtitle = if (isFavorites) {
                        "Favorite Masterpieces · 心标珍藏馆"
                    } else {
                        "Private Offline Atelier · 端侧加密艺术馆"
                    },
                    badgeText = if (semanticFallbackActive) "${semanticHits.size} 匹配" else "$totalCount ITEMS",
                    activeParticles = isActivePage,
                    parallaxPxProvider = { smoothParallax.cumulativePixels },
                ) {
                    if (!isFavorites && onOpenHistory != null) {
                        // 「最近浏览」入口：带文字标签的胶囊，避免淹没在顶栏一排图标里点不到。
                        Surface(
                            onClick = onOpenHistory,
                            shape = CircleShape,
                            color = accents.glass,
                            border = BorderStroke(0.9.dp, accentBorderBrush(0.75f)),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(
                                    Icons.Default.History,
                                    contentDescription = "最近浏览",
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    "历史",
                                    style = PicTagType.condensedPill,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }
                    }
                    if (!isFavorites && onOpenDuplicateScan != null) {
                        IconButton(
                            onClick = onOpenDuplicateScan,
                            modifier = Modifier.size(38.dp),
                        ) {
                            Icon(
                                Icons.Default.AutoAwesome,
                                contentDescription = "重复与相似图清理",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(19.dp),
                            )
                        }
                    }
                    IconButton(
                        onClick = { selectionMode = true },
                        modifier = Modifier.size(38.dp),
                    ) {
                        Icon(
                            Icons.Default.Checklist,
                            contentDescription = "多选",
                            modifier = Modifier.size(19.dp),
                        )
                    }
                    IconButton(
                        onClick = { showDisplaySheet = true },
                        modifier = Modifier.size(38.dp),
                    ) {
                        Icon(
                            Icons.Default.Tune,
                            contentDescription = "显示与排序",
                            modifier = Modifier.size(19.dp),
                        )
                    }
                }
            }

            val isGridLike = layout == "grid" || layout == "staggered"
            val denseGrid = isGridLike && gridColumns >= 3
            val gridEdge = if (denseGrid) 10.dp else 14.dp
            val gridGap = if (denseGrid) 6.dp else 12.dp
            val listPadding = PaddingValues(
                start = gridEdge,
                top = 4.dp,
                end = gridEdge,
                bottom = when {
                    selectionMode -> actionBarHeight + 18.dp
                    showImportFab -> bottomNavSpace + 76.dp
                    else -> bottomNavSpace
                },
            )

            @Composable
            fun HeaderBlock(extraPadding: Modifier = Modifier) {
                Column(modifier = extraPadding) {
                    GalleryHeader(
                        itemsCount = totalCount,
                        isFavorites = isFavorites,
                        isActivePage = isActivePage,
                        importProgress = importProgress,
                        progressLabel = progressLabel,
                        query = query,
                        onQueryChange = onQueryChange,
                        r18 = r18,
                        onR18Change = onR18Change,
                        mediaKind = mediaKind,
                        onMediaKindChange = onMediaKindChange,
                        showMediaKindFilter = !isFavorites,
                        tagCountMode = tagCountMode,
                        onTagCountModeChange = onTagCountModeChange,
                        selectedTags = selectedTags,
                        excludedTags = excludedTags,
                        tagMatchMode = tagMatchMode,
                        onTagMatchModeChange = onTagMatchModeChange,
                        favoriteTags = favoriteTags,
                        onClearTags = onClearTags,
                        onRemoveTag = onRemoveTag,
                        onRemoveExcludedTag = onRemoveExcludedTag,
                        canSaveSmartAlbum = canSaveSmart,
                        onPromptSaveSmartAlbum = {
                            smartAlbumName = filterState.summaryText().take(24)
                            showSaveSmartDialog = true
                        },
                        onOpenTagFilter = onOpenTagFilter,
                        tagGroups = tagGroups,
                        tagCatalog = tagCatalog,
                        onAddTag = onAddTag,
                        sortBy = sortBy,
                        onSortChange = onSortChange,
                        onReshuffle = onReshuffle,
                        showCollapseChip = !isFavorites && hasCollapsibleAlbums && onCollapseStacksChange != null,
                        collapseStacksEnabled = collapseStacksEnabled,
                        onCollapseStacksChange = onCollapseStacksChange,
                        modifier = Modifier,
                    )
                    if (semanticDegradedNotice) {
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 10.dp),
                            shape = RoundedCornerShape(PicTagTokens.radiusSmall),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(
                                    Icons.Default.Info,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    "当前使用标签搜索：图像与文本向量不在同一空间（语义模型不兼容），" +
                                        "结果不代表语义相似度",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    if (semanticFallbackActive) {
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 10.dp),
                            shape = RoundedCornerShape(PicTagTokens.radiusSmall),
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.30f)),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(
                                    Icons.Default.AutoAwesome,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    if (semanticOutcome.semanticActive) {
                                        "AI 已按中文语境与画面匹配以下 ${semanticHits.size} 项（无需精确标签名）"
                                    } else {
                                        "标签匹配到 ${semanticHits.size} 项（语义模型不兼容，未参与排序）"
                                    },
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                )
                            }
                        }
                    } else if (extraSemanticHits.isNotEmpty()) {
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 10.dp),
                            shape = RoundedCornerShape(PicTagTokens.radiusMedium),
                            color = MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.88f),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.3f)),
                        ) {
                            Column(modifier = Modifier.padding(vertical = 10.dp)) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Icon(
                                        Icons.Default.AutoAwesome,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Text(
                                        "AI 画面语境补充匹配 (${extraSemanticHits.size}) · 点击直达",
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                                Spacer(Modifier.height(8.dp))
                                LazyRow(
                                    contentPadding = PaddingValues(horizontal = 12.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    val extraItems = extraSemanticHits.map { it.item }
                                    lazyRowItemsIndexed(extraSemanticHits, key = { _, h -> h.item.id }) { idx, hit ->
                                        val pct = (hit.score * 100f).roundToInt().coerceIn(1, 99)
                                        Surface(
                                            onClick = { onOpenItems(extraItems, idx) },
                                            shape = RoundedCornerShape(10.dp),
                                            color = MaterialTheme.colorScheme.surfaceContainer,
                                            modifier = Modifier.width(92.dp),
                                        ) {
                                            Column {
                                                Box(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .aspectRatio(1f),
                                                ) {
                                                    MediaThumb(
                                                        item = hit.item,
                                                        viewModel = viewModel,
                                                        modifier = Modifier.fillMaxSize(),
                                                    )
                                                    Surface(
                                                        shape = CircleShape,
                                                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.88f),
                                                        modifier = Modifier
                                                            .align(Alignment.TopEnd)
                                                            .padding(4.dp),
                                                    ) {
                                                        Text(
                                                            "$pct%",
                                                            style = PicTagType.monoNumber.copy(fontSize = 9.sp),
                                                            color = MaterialTheme.colorScheme.onPrimary,
                                                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                                                        )
                                                    }
                                                }
                                                Text(
                                                    hit.item.name,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            AnimatedContent(
                targetState = layout,
                transitionSpec = {
                    fadeIn(tween(130, easing = FastOutSlowInEasing)) togetherWith
                        fadeOut(tween(90, easing = FastOutSlowInEasing))
                },
                label = "layout",
                modifier = Modifier
                    .fillMaxSize()
                    .nestedScroll(smoothParallax.connection),
            ) { mode ->
                val itemKeyFn = pagedItems.itemKey { it.id }
                val itemContentTypeFn = pagedItems.itemContentType { it.type }
                val expandedMembersCount = expandedMatch?.third?.second?.size ?: 0
                val scrollbarTotalCount = when {
                    semanticFallbackActive -> semanticHits.size
                    expandedMatch != null -> pagedItems.itemCount + expandedMembersCount
                    else -> pagedItems.itemCount
                }

                when (mode) {
                    "staggered" -> {
                        Box(modifier = Modifier.fillMaxSize()) {
                            LazyVerticalStaggeredGrid(
                                columns = StaggeredGridCells.Fixed(gridColumns.coerceIn(2, 4)),
                                state = staggeredState,
                                contentPadding = listPadding,
                                horizontalArrangement = Arrangement.spacedBy(gridGap),
                                verticalItemSpacing = gridGap,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .onSizeChanged { dragViewportSize = it }
                                    .pointerInput(pagedItems.itemCount) {
                                        awaitEachGesture {
                                            val down = awaitFirstDown(requireUnconsumed = false)
                                            val longPress = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
                                            val hit = staggeredState.layoutInfo.visibleItemsInfo.firstOrNull { info ->
                                                info.key is Long &&
                                                    longPress.position.x >= info.offset.x &&
                                                    longPress.position.x <= info.offset.x + info.size.width &&
                                                    longPress.position.y >= info.offset.y &&
                                                    longPress.position.y <= info.offset.y + info.size.height
                                            } ?: return@awaitEachGesture
                                            val anchor = (hit.index - 1).coerceAtLeast(0)
                                            val anchorId = hit.key as Long
                                            val adding = if (selectionMode) anchorId !in selectedIds else true
                                            dragPreSelected = if (selectionMode) selectedIds.toSet() else emptySet()
                                            selectionMode = true
                                            dragAdding = adding
                                            dragAnchorIdx = anchor
                                            dragLastIdx = anchor
                                            dragPointerPos = longPress.position
                                            dragSelectActive = true
                                            lastLongPressSelectAtMs = SystemClock.uptimeMillis()
                                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                            applyDragSelectionRange(anchor, anchor, adding)
                                            try {
                                                while (true) {
                                                    // Consume in Initial pass so child MediaCard clickable
                                                    // never sees the release UP event after a long press.
                                                    val event = awaitPointerEvent(PointerEventPass.Initial)
                                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                                    change.consume()
                                                    if (!change.pressed) break
                                                    dragPointerPos = change.position
                                                    val movedHit = staggeredState.layoutInfo.visibleItemsInfo.firstOrNull { info ->
                                                        info.key is Long &&
                                                            change.position.x >= info.offset.x &&
                                                            change.position.x <= info.offset.x + info.size.width &&
                                                            change.position.y >= info.offset.y &&
                                                            change.position.y <= info.offset.y + info.size.height
                                                    }
                                                    if (movedHit != null) {
                                                        val curIdx = (movedHit.index - 1).coerceAtLeast(0)
                                                        if (curIdx != dragLastIdx) {
                                                            dragLastIdx = curIdx
                                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                            applyDragSelectionRange(dragAnchorIdx, curIdx, dragAdding)
                                                        }
                                                    }
                                                }
                                            } finally {
                                                dragSelectActive = false
                                                lastLongPressSelectAtMs = SystemClock.uptimeMillis()
                                                if (selectedIds.isEmpty()) selectionMode = false
                                            }
                                        }
                                    },
                            ) {
                                item(key = "gallery_header", span = StaggeredGridItemSpan.FullLine, contentType = "header") {
                                    HeaderBlock(if (denseGrid) Modifier.padding(horizontal = 6.dp) else Modifier)
                                }
                                if (isEmpty) {
                                    item(key = "empty", span = StaggeredGridItemSpan.FullLine, contentType = "empty") {
                                        GalleryEmptyState(
                                            isFavorites = isFavorites,
                                            isActivePage = isActivePage,
                                            noFilters = noFilters,
                                            onGoToGallery = onGoToGallery,
                                            onImport = onImport,
                                        )
                                    }
                                } else if (semanticFallbackActive) {
                                    items(
                                        count = semanticHits.size,
                                        key = { idx -> "sem_${semanticHits[idx].item.id}" },
                                        contentType = { idx -> semanticHits[idx].item.type },
                                    ) { index ->
                                        val item = semanticHits[index].item
                                        MediaCard(
                                            item = item,
                                            viewModel = viewModel,
                                            selectionMode = selectionMode,
                                            selected = item.id in selectedIds,
                                            onClick = {
                                                if (selectionMode) toggleSelection(item.id)
                                                else onOpenItems(hitItemsList, index)
                                            },
                                            onLongClick = { startSelection(item.id) },
                                            onToggleFavorite = { onToggleFavorite(item.id, item.favorite) },
                                            compactTile = denseGrid,
                                            masonryMode = true,
                                            enableLongClick = true,
                                        )
                                    }
                                } else if (expandedMatch != null) {
                                    val (expIdx, expCoverId, expPair) = expandedMatch
                                    val (expAlbum, expMembers) = expPair
                                    items(
                                        count = expIdx,
                                        key = itemKeyFn,
                                        contentType = itemContentTypeFn,
                                    ) { index ->
                                        val item = pagedItems[index]
                                        if (item == null) {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .aspectRatio(if (denseGrid) 0.9f else 0.78f)
                                                    .clip(RoundedCornerShape(if (denseGrid) PicTagTokens.radiusSmall else PicTagTokens.radiusMedium))
                                                    .then(placementModifier(animatePlacement, stackPushSpring)),
                                            ) {
                                                ThumbShimmerPlaceholder(modifier = Modifier.fillMaxSize())
                                            }
                                            return@items
                                        }
                                        val stackEntry = collapsedStacks[item.id]
                                        if (stackEntry != null) {
                                            val (stackAlbum, stackMembers) = stackEntry
                                            val backPreviews = remember(stackAlbum.id, item.id, stackMembers) {
                                                stackMembers.filter { it.id != item.id }.take(2)
                                            }
                                            FanStackMediaCard(
                                                coverItem = item,
                                                backPreviews = backPreviews,
                                                album = stackAlbum,
                                                memberCount = stackMembers.size,
                                                viewModel = viewModel,
                                                selectionMode = false,
                                                selected = false,
                                                onClick = {
                                                    if (SystemClock.uptimeMillis() - lastLongPressSelectAtMs >= 240L) {
                                                        expandedStackAlbumId = stackAlbum.id
                                                    }
                                                },
                                                onLongClick = { startSelection(item.id) },
                                                onToggleFavorite = { onToggleFavorite(item.id, item.favorite) },
                                                compactTile = denseGrid,
                                                masonryMode = true,
                                                enableLongClick = false,
                                                modifier = placementModifier(animatePlacement, stackPushSpring),
                                            )
                                        } else {
                                            MediaCard(
                                                item = item,
                                                viewModel = viewModel,
                                                selectionMode = false,
                                                selected = false,
                                                onClick = {
                                                    if (SystemClock.uptimeMillis() - lastLongPressSelectAtMs >= 240L) {
                                                        onOpenMedia(item.id)
                                                    }
                                                },
                                                onLongClick = { startSelection(item.id) },
                                                onToggleFavorite = { onToggleFavorite(item.id, item.favorite) },
                                                compactTile = denseGrid,
                                                masonryMode = true,
                                                enableLongClick = false,
                                                modifier = placementModifier(animatePlacement, stackPushSpring),
                                            )
                                        }
                                    }
                                    item(
                                        key = "stack_hdr_${expAlbum.id}",
                                        span = StaggeredGridItemSpan.FullLine,
                                        contentType = "stack_header",
                                    ) {
                                        InlineExpandedStackHeader(
                                            album = expAlbum,
                                            count = expMembers.size,
                                            onOpenAlbum = { onJumpToAlbumFromStack?.invoke(expAlbum.id) },
                                            onCollapse = { expandedStackAlbumId = null },
                                            modifier = placementModifier(animatePlacement, stackPushSpring),
                                        )
                                    }
                                    items(
                                        count = expMembers.size,
                                        key = { i ->
                                            val m = expMembers[i]
                                            if (m.id == expCoverId) expCoverId else "stack_${expAlbum.id}_${m.id}"
                                        },
                                        contentType = { i -> expMembers[i].type },
                                    ) { memberIdx ->
                                        val member = expMembers[memberIdx]
                                        MediaCard(
                                            item = member,
                                            viewModel = viewModel,
                                            selectionMode = false,
                                            selected = false,
                                            onClick = {
                                                if (SystemClock.uptimeMillis() - lastLongPressSelectAtMs >= 240L) {
                                                    onOpenAlbumFromStack?.invoke(expAlbum, expMembers, memberIdx)
                                                        ?: onOpenItems(expMembers, memberIdx)
                                                }
                                            },
                                            onLongClick = {},
                                            onToggleFavorite = { onToggleFavorite(member.id, member.favorite) },
                                            compactTile = denseGrid,
                                            masonryMode = true,
                                            enableLongClick = false,
                                            modifier = placementModifier(animatePlacement, stackPushSpring),
                                        )
                                    }
                                    items(
                                        count = (pagedItems.itemCount - expIdx - 1).coerceAtLeast(0),
                                        key = { rel -> itemKeyFn(expIdx + 1 + rel) },
                                        contentType = { rel -> itemContentTypeFn(expIdx + 1 + rel) },
                                    ) { relIndex ->
                                        val realIdx = expIdx + 1 + relIndex
                                        val item = pagedItems[realIdx]
                                        if (item == null) {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .aspectRatio(if (denseGrid) 0.9f else 0.78f)
                                                    .clip(RoundedCornerShape(if (denseGrid) PicTagTokens.radiusSmall else PicTagTokens.radiusMedium))
                                                    .then(placementModifier(animatePlacement, stackPushSpring)),
                                            ) {
                                                ThumbShimmerPlaceholder(modifier = Modifier.fillMaxSize())
                                            }
                                            return@items
                                        }
                                        val stackEntry = collapsedStacks[item.id]
                                        if (stackEntry != null) {
                                            val (stackAlbum, stackMembers) = stackEntry
                                            val backPreviews = remember(stackAlbum.id, item.id, stackMembers) {
                                                stackMembers.filter { it.id != item.id }.take(2)
                                            }
                                            FanStackMediaCard(
                                                coverItem = item,
                                                backPreviews = backPreviews,
                                                album = stackAlbum,
                                                memberCount = stackMembers.size,
                                                viewModel = viewModel,
                                                selectionMode = false,
                                                selected = false,
                                                onClick = {
                                                    if (SystemClock.uptimeMillis() - lastLongPressSelectAtMs >= 240L) {
                                                        expandedStackAlbumId = stackAlbum.id
                                                    }
                                                },
                                                onLongClick = { startSelection(item.id) },
                                                onToggleFavorite = { onToggleFavorite(item.id, item.favorite) },
                                                compactTile = denseGrid,
                                                masonryMode = true,
                                                enableLongClick = false,
                                                modifier = placementModifier(animatePlacement, stackPushSpring),
                                            )
                                        } else {
                                            MediaCard(
                                                item = item,
                                                viewModel = viewModel,
                                                selectionMode = false,
                                                selected = false,
                                                onClick = {
                                                    if (SystemClock.uptimeMillis() - lastLongPressSelectAtMs >= 240L) {
                                                        onOpenMedia(item.id)
                                                    }
                                                },
                                                onLongClick = { startSelection(item.id) },
                                                onToggleFavorite = { onToggleFavorite(item.id, item.favorite) },
                                                compactTile = denseGrid,
                                                masonryMode = true,
                                                enableLongClick = false,
                                                modifier = placementModifier(animatePlacement, stackPushSpring),
                                            )
                                        }
                                    }
                                } else {
                                    items(
                                        count = pagedItems.itemCount,
                                        key = itemKeyFn,
                                        contentType = itemContentTypeFn,
                                    ) { index ->
                                        val item = pagedItems[index]
                                        if (item == null) {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .aspectRatio(if (denseGrid) 0.9f else 0.78f)
                                                    .clip(RoundedCornerShape(if (denseGrid) PicTagTokens.radiusSmall else PicTagTokens.radiusMedium))
                                                    .then(placementModifier(animatePlacement, stackPushSpring)),
                                            ) {
                                                ThumbShimmerPlaceholder(modifier = Modifier.fillMaxSize())
                                            }
                                            return@items
                                        }
                                        val stackEntry = if (!selectionMode) collapsedStacks[item.id] else null
                                        if (stackEntry != null) {
                                            val (stackAlbum, stackMembers) = stackEntry
                                            val backPreviews = remember(stackAlbum.id, item.id, stackMembers) {
                                                stackMembers.filter { it.id != item.id }.take(2)
                                            }
                                            FanStackMediaCard(
                                                coverItem = item,
                                                backPreviews = backPreviews,
                                                album = stackAlbum,
                                                memberCount = stackMembers.size,
                                                viewModel = viewModel,
                                                selectionMode = false,
                                                selected = false,
                                                onClick = {
                                                    if (SystemClock.uptimeMillis() - lastLongPressSelectAtMs >= 240L) {
                                                        expandedStackAlbumId = stackAlbum.id
                                                    }
                                                },
                                                onLongClick = { startSelection(item.id) },
                                                onToggleFavorite = { onToggleFavorite(item.id, item.favorite) },
                                                compactTile = denseGrid,
                                                masonryMode = true,
                                                enableLongClick = false,
                                                modifier = placementModifier(animatePlacement, stackPushSpring),
                                            )
                                        } else {
                                            MediaCard(
                                                item = item,
                                                viewModel = viewModel,
                                                selectionMode = selectionMode,
                                                selected = item.id in selectedIds,
                                                onClick = {
                                                    if (SystemClock.uptimeMillis() - lastLongPressSelectAtMs >= 240L) {
                                                        if (selectionMode) toggleSelection(item.id)
                                                        else onOpenMedia(item.id)
                                                    }
                                                },
                                                onLongClick = { startSelection(item.id) },
                                                onToggleFavorite = { onToggleFavorite(item.id, item.favorite) },
                                                compactTile = denseGrid,
                                                masonryMode = true,
                                                enableLongClick = false,
                                                modifier = placementModifier(animatePlacement, stackPushSpring),
                                            )
                                        }
                                    }
                                }
                            }
                            FastSideScrollbar(
                                state = staggeredState,
                                totalCount = scrollbarTotalCount,
                                headerCount = 1,
                                bottomPadding = bottomNavSpace,
                                modifier = Modifier.align(Alignment.CenterEnd),
                            )
                        }
                    }

                    "grid" -> {
                        Box(modifier = Modifier.fillMaxSize()) {
                            LazyVerticalGrid(
                                columns = GridCells.Fixed(gridColumns.coerceIn(2, 4)),
                                state = gridState,
                                contentPadding = listPadding,
                                horizontalArrangement = Arrangement.spacedBy(gridGap),
                                verticalArrangement = Arrangement.spacedBy(gridGap),
                                modifier = Modifier
                                    .fillMaxSize()
                                    .onSizeChanged { dragViewportSize = it }
                                    .pointerInput(pagedItems.itemCount) {
                                        awaitEachGesture {
                                            val down = awaitFirstDown(requireUnconsumed = false)
                                            val longPress = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
                                            val hit = gridState.layoutInfo.visibleItemsInfo.firstOrNull { info ->
                                                info.key is Long &&
                                                    longPress.position.x >= info.offset.x &&
                                                    longPress.position.x <= info.offset.x + info.size.width &&
                                                    longPress.position.y >= info.offset.y &&
                                                    longPress.position.y <= info.offset.y + info.size.height
                                            } ?: return@awaitEachGesture
                                            val anchor = (hit.index - 1).coerceAtLeast(0)
                                            val anchorId = hit.key as Long
                                            val adding = if (selectionMode) anchorId !in selectedIds else true
                                            dragPreSelected = if (selectionMode) selectedIds.toSet() else emptySet()
                                            selectionMode = true
                                            dragAdding = adding
                                            dragAnchorIdx = anchor
                                            dragLastIdx = anchor
                                            dragPointerPos = longPress.position
                                            dragSelectActive = true
                                            lastLongPressSelectAtMs = SystemClock.uptimeMillis()
                                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                            applyDragSelectionRange(anchor, anchor, adding)
                                            try {
                                                while (true) {
                                                    val event = awaitPointerEvent(PointerEventPass.Initial)
                                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                                    change.consume()
                                                    if (!change.pressed) break
                                                    dragPointerPos = change.position
                                                    val movedHit = gridState.layoutInfo.visibleItemsInfo.firstOrNull { info ->
                                                        info.key is Long &&
                                                            change.position.x >= info.offset.x &&
                                                            change.position.x <= info.offset.x + info.size.width &&
                                                            change.position.y >= info.offset.y &&
                                                            change.position.y <= info.offset.y + info.size.height
                                                    }
                                                    if (movedHit != null) {
                                                        val curIdx = (movedHit.index - 1).coerceAtLeast(0)
                                                        if (curIdx != dragLastIdx) {
                                                            dragLastIdx = curIdx
                                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                            applyDragSelectionRange(dragAnchorIdx, curIdx, dragAdding)
                                                        }
                                                    }
                                                }
                                            } finally {
                                                dragSelectActive = false
                                                lastLongPressSelectAtMs = SystemClock.uptimeMillis()
                                                if (selectedIds.isEmpty()) selectionMode = false
                                            }
                                        }
                                    },
                            ) {
                                item(key = "gallery_header", span = { GridItemSpan(maxLineSpan) }, contentType = "header") {
                                    HeaderBlock(if (denseGrid) Modifier.padding(horizontal = 6.dp) else Modifier)
                                }
                                val initialLoading = !hasLoadedOnce &&
                                    totalCount > 0 &&
                                    pagedItems.loadState.refresh is LoadState.Loading &&
                                    pagedItems.itemCount == 0
                                if (initialLoading) {
                                    items(if (denseGrid) 9 else 6, key = { "skeleton_$it" }, contentType = { "skeleton" }) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .aspectRatio(1f)
                                                .clip(RoundedCornerShape(if (denseGrid) PicTagTokens.radiusSmall else PicTagTokens.radiusMedium)),
                                        ) {
                                            ThumbShimmerPlaceholder(modifier = Modifier.fillMaxSize())
                                        }
                                    }
                                } else if (isEmpty) {
                                    item(key = "empty", span = { GridItemSpan(maxLineSpan) }, contentType = "empty") {
                                        GalleryEmptyState(
                                            isFavorites = isFavorites,
                                            isActivePage = isActivePage,
                                            noFilters = noFilters,
                                            onGoToGallery = onGoToGallery,
                                            onImport = onImport,
                                        )
                                    }
                                } else if (semanticFallbackActive) {
                                    items(
                                        count = semanticHits.size,
                                        key = { idx -> "sem_g_${semanticHits[idx].item.id}" },
                                        contentType = { idx -> semanticHits[idx].item.type },
                                    ) { index ->
                                        val item = semanticHits[index].item
                                        MediaCard(
                                            item = item,
                                            viewModel = viewModel,
                                            selectionMode = selectionMode,
                                            selected = item.id in selectedIds,
                                            onClick = {
                                                if (selectionMode) toggleSelection(item.id)
                                                else onOpenItems(hitItemsList, index)
                                            },
                                            onLongClick = { startSelection(item.id) },
                                            onToggleFavorite = { onToggleFavorite(item.id, item.favorite) },
                                            compactTile = denseGrid,
                                            masonryMode = false,
                                            enableLongClick = true,
                                        )
                                    }
                                } else if (expandedMatch != null) {
                                    val (expIdx, expCoverId, expPair) = expandedMatch
                                    val (expAlbum, expMembers) = expPair
                                    items(
                                        count = expIdx,
                                        key = itemKeyFn,
                                        contentType = itemContentTypeFn,
                                    ) { index ->
                                        val item = pagedItems[index]
                                        if (item == null) {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .aspectRatio(1f)
                                                    .clip(RoundedCornerShape(if (denseGrid) PicTagTokens.radiusSmall else PicTagTokens.radiusMedium))
                                                    .then(placementModifier(animatePlacement, stackPushSpring)),
                                            ) {
                                                ThumbShimmerPlaceholder(modifier = Modifier.fillMaxSize())
                                            }
                                            return@items
                                        }
                                        val stackEntry = collapsedStacks[item.id]
                                        if (stackEntry != null) {
                                            val (stackAlbum, stackMembers) = stackEntry
                                            val backPreviews = remember(stackAlbum.id, item.id, stackMembers) {
                                                stackMembers.filter { it.id != item.id }.take(2)
                                            }
                                            FanStackMediaCard(
                                                coverItem = item,
                                                backPreviews = backPreviews,
                                                album = stackAlbum,
                                                memberCount = stackMembers.size,
                                                viewModel = viewModel,
                                                selectionMode = false,
                                                selected = false,
                                                onClick = {
                                                    if (SystemClock.uptimeMillis() - lastLongPressSelectAtMs >= 240L) {
                                                        expandedStackAlbumId = stackAlbum.id
                                                    }
                                                },
                                                onLongClick = { startSelection(item.id) },
                                                onToggleFavorite = { onToggleFavorite(item.id, item.favorite) },
                                                compactTile = denseGrid,
                                                masonryMode = false,
                                                enableLongClick = false,
                                                modifier = placementModifier(animatePlacement, stackPushSpring),
                                            )
                                        } else {
                                            MediaCard(
                                                item = item,
                                                viewModel = viewModel,
                                                selectionMode = false,
                                                selected = false,
                                                onClick = {
                                                    if (SystemClock.uptimeMillis() - lastLongPressSelectAtMs >= 240L) {
                                                        onOpenMedia(item.id)
                                                    }
                                                },
                                                onLongClick = { startSelection(item.id) },
                                                onToggleFavorite = { onToggleFavorite(item.id, item.favorite) },
                                                compactTile = denseGrid,
                                                masonryMode = false,
                                                enableLongClick = false,
                                                modifier = placementModifier(animatePlacement, stackPushSpring),
                                            )
                                        }
                                    }
                                    item(
                                        key = "stack_hdr_${expAlbum.id}",
                                        span = { GridItemSpan(maxLineSpan) },
                                        contentType = "stack_header",
                                    ) {
                                        InlineExpandedStackHeader(
                                            album = expAlbum,
                                            count = expMembers.size,
                                            onOpenAlbum = { onJumpToAlbumFromStack?.invoke(expAlbum.id) },
                                            onCollapse = { expandedStackAlbumId = null },
                                            modifier = placementModifier(animatePlacement, stackPushSpring),
                                        )
                                    }
                                    items(
                                        count = expMembers.size,
                                        key = { i ->
                                            val m = expMembers[i]
                                            if (m.id == expCoverId) expCoverId else "stack_${expAlbum.id}_${m.id}"
                                        },
                                        contentType = { i -> expMembers[i].type },
                                    ) { memberIdx ->
                                        val member = expMembers[memberIdx]
                                        MediaCard(
                                            item = member,
                                            viewModel = viewModel,
                                            selectionMode = false,
                                            selected = false,
                                            onClick = {
                                                if (SystemClock.uptimeMillis() - lastLongPressSelectAtMs >= 240L) {
                                                    onOpenAlbumFromStack?.invoke(expAlbum, expMembers, memberIdx)
                                                        ?: onOpenItems(expMembers, memberIdx)
                                                }
                                            },
                                            onLongClick = {},
                                            onToggleFavorite = { onToggleFavorite(member.id, member.favorite) },
                                            compactTile = denseGrid,
                                            masonryMode = false,
                                            enableLongClick = false,
                                            modifier = placementModifier(animatePlacement, stackPushSpring),
                                        )
                                    }
                                    items(
                                        count = (pagedItems.itemCount - expIdx - 1).coerceAtLeast(0),
                                        key = { rel -> itemKeyFn(expIdx + 1 + rel) },
                                        contentType = { rel -> itemContentTypeFn(expIdx + 1 + rel) },
                                    ) { relIndex ->
                                        val realIdx = expIdx + 1 + relIndex
                                        val item = pagedItems[realIdx]
                                        if (item == null) {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .aspectRatio(1f)
                                                    .clip(RoundedCornerShape(if (denseGrid) PicTagTokens.radiusSmall else PicTagTokens.radiusMedium))
                                                    .then(placementModifier(animatePlacement, stackPushSpring)),
                                            ) {
                                                ThumbShimmerPlaceholder(modifier = Modifier.fillMaxSize())
                                            }
                                            return@items
                                        }
                                        val stackEntry = collapsedStacks[item.id]
                                        if (stackEntry != null) {
                                            val (stackAlbum, stackMembers) = stackEntry
                                            val backPreviews = remember(stackAlbum.id, item.id, stackMembers) {
                                                stackMembers.filter { it.id != item.id }.take(2)
                                            }
                                            FanStackMediaCard(
                                                coverItem = item,
                                                backPreviews = backPreviews,
                                                album = stackAlbum,
                                                memberCount = stackMembers.size,
                                                viewModel = viewModel,
                                                selectionMode = false,
                                                selected = false,
                                                onClick = {
                                                    if (SystemClock.uptimeMillis() - lastLongPressSelectAtMs >= 240L) {
                                                        expandedStackAlbumId = stackAlbum.id
                                                    }
                                                },
                                                onLongClick = { startSelection(item.id) },
                                                onToggleFavorite = { onToggleFavorite(item.id, item.favorite) },
                                                compactTile = denseGrid,
                                                masonryMode = false,
                                                enableLongClick = false,
                                                modifier = placementModifier(animatePlacement, stackPushSpring),
                                            )
                                        } else {
                                            MediaCard(
                                                item = item,
                                                viewModel = viewModel,
                                                selectionMode = false,
                                                selected = false,
                                                onClick = {
                                                    if (SystemClock.uptimeMillis() - lastLongPressSelectAtMs >= 240L) {
                                                        onOpenMedia(item.id)
                                                    }
                                                },
                                                onLongClick = { startSelection(item.id) },
                                                onToggleFavorite = { onToggleFavorite(item.id, item.favorite) },
                                                compactTile = denseGrid,
                                                masonryMode = false,
                                                enableLongClick = false,
                                                modifier = placementModifier(animatePlacement, stackPushSpring),
                                            )
                                        }
                                    }
                                } else {
                                    items(
                                        count = pagedItems.itemCount,
                                        key = itemKeyFn,
                                        contentType = itemContentTypeFn,
                                    ) { index ->
                                        val item = pagedItems[index]
                                        if (item == null) {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .aspectRatio(1f)
                                                    .clip(RoundedCornerShape(if (denseGrid) PicTagTokens.radiusSmall else PicTagTokens.radiusMedium))
                                                    .then(placementModifier(animatePlacement, stackPushSpring)),
                                            ) {
                                                ThumbShimmerPlaceholder(modifier = Modifier.fillMaxSize())
                                            }
                                            return@items
                                        }
                                        val stackEntry = if (!selectionMode) collapsedStacks[item.id] else null
                                        if (stackEntry != null) {
                                            val (stackAlbum, stackMembers) = stackEntry
                                            val backPreviews = remember(stackAlbum.id, item.id, stackMembers) {
                                                stackMembers.filter { it.id != item.id }.take(2)
                                            }
                                            FanStackMediaCard(
                                                coverItem = item,
                                                backPreviews = backPreviews,
                                                album = stackAlbum,
                                                memberCount = stackMembers.size,
                                                viewModel = viewModel,
                                                selectionMode = false,
                                                selected = false,
                                                onClick = {
                                                    if (SystemClock.uptimeMillis() - lastLongPressSelectAtMs >= 240L) {
                                                        expandedStackAlbumId = stackAlbum.id
                                                    }
                                                },
                                                onLongClick = { startSelection(item.id) },
                                                onToggleFavorite = { onToggleFavorite(item.id, item.favorite) },
                                                compactTile = denseGrid,
                                                masonryMode = false,
                                                enableLongClick = false,
                                                modifier = placementModifier(animatePlacement, stackPushSpring),
                                            )
                                        } else {
                                            MediaCard(
                                                item = item,
                                                viewModel = viewModel,
                                                selectionMode = selectionMode,
                                                selected = item.id in selectedIds,
                                                onClick = {
                                                    if (SystemClock.uptimeMillis() - lastLongPressSelectAtMs >= 240L) {
                                                        if (selectionMode) toggleSelection(item.id)
                                                        else onOpenMedia(item.id)
                                                    }
                                                },
                                                onLongClick = { startSelection(item.id) },
                                                onToggleFavorite = { onToggleFavorite(item.id, item.favorite) },
                                                compactTile = denseGrid,
                                                masonryMode = false,
                                                enableLongClick = false,
                                                modifier = placementModifier(animatePlacement, stackPushSpring),
                                            )
                                        }
                                    }
                                }
                            }
                            FastSideScrollbar(
                                state = gridState,
                                totalCount = scrollbarTotalCount,
                                headerCount = 1,
                                bottomPadding = bottomNavSpace,
                                modifier = Modifier.align(Alignment.CenterEnd),
                            )
                        }
                    }

                    else -> {
                        Box(modifier = Modifier.fillMaxSize()) {
                            LazyColumn(
                                state = listState,
                                contentPadding = listPadding,
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier.fillMaxSize(),
                            ) {
                                item(key = "gallery_header", contentType = "header") {
                                    HeaderBlock()
                                }
                                if (isEmpty) {
                                    item(key = "empty", contentType = "empty") {
                                        GalleryEmptyState(
                                            isFavorites = isFavorites,
                                            isActivePage = isActivePage,
                                            noFilters = noFilters,
                                            onGoToGallery = onGoToGallery,
                                            onImport = onImport,
                                        )
                                    }
                                } else if (semanticFallbackActive) {
                                    items(
                                        count = semanticHits.size,
                                        key = { idx -> "sem_l_${semanticHits[idx].item.id}" },
                                        contentType = { idx -> semanticHits[idx].item.type },
                                    ) { index ->
                                        val item = semanticHits[index].item
                                        MediaRow(
                                            item = item,
                                            viewModel = viewModel,
                                            selectionMode = selectionMode,
                                            selected = item.id in selectedIds,
                                            onClick = {
                                                if (selectionMode) toggleSelection(item.id)
                                                else onOpenItems(hitItemsList, index)
                                            },
                                            onLongClick = { startSelection(item.id) },
                                            onToggleFavorite = { onToggleFavorite(item.id, item.favorite) },
                                        )
                                    }
                                } else if (expandedMatch != null) {
                                    val (expIdx, expCoverId, expPair) = expandedMatch
                                    val (expAlbum, expMembers) = expPair
                                    items(
                                        count = expIdx,
                                        key = itemKeyFn,
                                        contentType = itemContentTypeFn,
                                    ) { index ->
                                        val item = pagedItems[index]
                                        if (item == null) {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .height(92.dp)
                                                    .clip(RoundedCornerShape(PicTagTokens.radiusMedium))
                                                    .then(placementModifier(animatePlacement, stackPushSpring)),
                                            ) {
                                                ThumbShimmerPlaceholder(modifier = Modifier.fillMaxSize())
                                            }
                                            return@items
                                        }
                                        val stackEntry = collapsedStacks[item.id]
                                        Box(modifier = placementModifier(animatePlacement, stackPushSpring)) {
                                            MediaRow(
                                                item = item,
                                                viewModel = viewModel,
                                                selectionMode = false,
                                                selected = false,
                                                onClick = {
                                                    if (stackEntry != null) expandedStackAlbumId = stackEntry.first.id
                                                    else onOpenMedia(item.id)
                                                },
                                                onLongClick = { startSelection(item.id) },
                                                onToggleFavorite = { onToggleFavorite(item.id, item.favorite) },
                                                stackBadge = stackEntry?.let { (alb, mem) -> stackBadgeText(alb, mem.size) },
                                            )
                                        }
                                    }
                                    item(
                                        key = "stack_hdr_${expAlbum.id}",
                                        contentType = "stack_header",
                                    ) {
                                        InlineExpandedStackHeader(
                                            album = expAlbum,
                                            count = expMembers.size,
                                            onOpenAlbum = { onJumpToAlbumFromStack?.invoke(expAlbum.id) },
                                            onCollapse = { expandedStackAlbumId = null },
                                            modifier = placementModifier(animatePlacement, stackPushSpring),
                                        )
                                    }
                                    items(
                                        count = expMembers.size,
                                        key = { i ->
                                            val m = expMembers[i]
                                            if (m.id == expCoverId) expCoverId else "stack_${expAlbum.id}_${m.id}"
                                        },
                                        contentType = { i -> expMembers[i].type },
                                    ) { memberIdx ->
                                        val member = expMembers[memberIdx]
                                        Box(modifier = placementModifier(animatePlacement, stackPushSpring)) {
                                            MediaRow(
                                                item = member,
                                                viewModel = viewModel,
                                                selectionMode = false,
                                                selected = false,
                                                onClick = {
                                                    onOpenAlbumFromStack?.invoke(expAlbum, expMembers, memberIdx)
                                                        ?: onOpenItems(expMembers, memberIdx)
                                                },
                                                onLongClick = {},
                                                onToggleFavorite = { onToggleFavorite(member.id, member.favorite) },
                                            )
                                        }
                                    }
                                    items(
                                        count = (pagedItems.itemCount - expIdx - 1).coerceAtLeast(0),
                                        key = { rel -> itemKeyFn(expIdx + 1 + rel) },
                                        contentType = { rel -> itemContentTypeFn(expIdx + 1 + rel) },
                                    ) { relIndex ->
                                        val item = pagedItems[expIdx + 1 + relIndex]
                                        if (item == null) {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .height(92.dp)
                                                    .clip(RoundedCornerShape(PicTagTokens.radiusMedium))
                                                    .then(placementModifier(animatePlacement, stackPushSpring)),
                                            ) {
                                                ThumbShimmerPlaceholder(modifier = Modifier.fillMaxSize())
                                            }
                                            return@items
                                        }
                                        val stackEntry = collapsedStacks[item.id]
                                        Box(modifier = placementModifier(animatePlacement, stackPushSpring)) {
                                            MediaRow(
                                                item = item,
                                                viewModel = viewModel,
                                                selectionMode = false,
                                                selected = false,
                                                onClick = {
                                                    if (stackEntry != null) expandedStackAlbumId = stackEntry.first.id
                                                    else onOpenMedia(item.id)
                                                },
                                                onLongClick = { startSelection(item.id) },
                                                onToggleFavorite = { onToggleFavorite(item.id, item.favorite) },
                                                stackBadge = stackEntry?.let { (alb, mem) -> stackBadgeText(alb, mem.size) },
                                            )
                                        }
                                    }
                                } else {
                                    items(
                                        count = pagedItems.itemCount,
                                        key = itemKeyFn,
                                        contentType = itemContentTypeFn,
                                    ) { index ->
                                        val item = pagedItems[index]
                                        if (item == null) {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .height(92.dp)
                                                    .clip(RoundedCornerShape(PicTagTokens.radiusMedium))
                                                    .then(placementModifier(animatePlacement, stackPushSpring)),
                                            ) {
                                                ThumbShimmerPlaceholder(modifier = Modifier.fillMaxSize())
                                            }
                                            return@items
                                        }
                                        val stackEntry = if (!selectionMode) collapsedStacks[item.id] else null
                                        Box(modifier = placementModifier(animatePlacement, stackPushSpring)) {
                                            MediaRow(
                                                item = item,
                                                viewModel = viewModel,
                                                selectionMode = selectionMode,
                                                selected = item.id in selectedIds,
                                                onClick = {
                                                    when {
                                                        selectionMode -> toggleSelection(item.id)
                                                        stackEntry != null -> expandedStackAlbumId = stackEntry.first.id
                                                        else -> onOpenMedia(item.id)
                                                    }
                                                },
                                                onLongClick = { startSelection(item.id) },
                                                onToggleFavorite = { onToggleFavorite(item.id, item.favorite) },
                                                stackBadge = stackEntry?.let { (alb, mem) -> stackBadgeText(alb, mem.size) },
                                            )
                                        }
                                    }
                                }
                            }
                            FastSideScrollbar(
                                state = listState,
                                totalCount = scrollbarTotalCount,
                                headerCount = 1,
                                bottomPadding = bottomNavSpace,
                                modifier = Modifier.align(Alignment.CenterEnd),
                            )
                        }
                    }
                }
            }
        }

        if (showImportFab) {
            AnimatedVisibility(
                visible = !selectionMode,
                enter = scaleIn(
                    spring(
                        dampingRatio = Spring.DampingRatioMediumBouncy,
                        stiffness = Spring.StiffnessMedium,
                    ),
                ) + fadeIn(),
                exit = scaleOut(tween(PicTagTokens.motionFast)) + fadeOut(),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 18.dp)
                    .offset { IntOffset(0, -fabBottomProvider().roundToPx()) },
            ) {
                AntigravityLiftoffFab(
                    icon = Icons.Default.Add,
                    text = "导入",
                    expanded = atTop,
                    activeOrbit = isActivePage,
                    onClick = onImport,
                    modifier = Modifier.semantics { contentDescription = "导入图片或视频" },
                )
            }
        }

        if (selectionMode) {
            SelectionBar(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .onSizeChanged { actionBarHeight = with(density) { it.height.toDp() } },
                danger = {
                    SelectionAction(
                        Icons.Default.Delete,
                        "删除",
                        tint = MaterialTheme.colorScheme.error,
                        enabled = selectedIds.isNotEmpty(),
                    ) {
                        showDeleteDialog = true
                    }
                },
            ) {
                SelectionAction(
                    icon = if (allSelectedFavorite) Icons.Default.FavoriteBorder else Icons.Default.Favorite,
                    label = if (allSelectedFavorite) "取消收藏" else "收藏",
                    enabled = selectedIds.isNotEmpty(),
                ) {
                    viewModel.setFavorite(selectedIds.toList(), !allSelectedFavorite)
                    clearSelection()
                }
                SelectionAction(Icons.Default.Collections, "收藏夹", enabled = selectedIds.isNotEmpty()) {
                    showAlbumDialog = true
                }
                SelectionAction(Icons.Default.Upload, "导出", enabled = selectedIds.isNotEmpty()) {
                    pendingExportIds = selectedIds.toList()
                    PickerGuard.active = true
                    exportTreeLauncher.launch(null)
                }
                SelectionAction(Icons.Default.Edit, "重打标", enabled = selectedIds.isNotEmpty()) {
                    showRetagDialog = true
                }
                SelectionAction(
                    Icons.Default.DriveFileRenameOutline,
                    "重命名",
                    enabled = selectedIds.isNotEmpty(),
                ) {
                    val ids = selectedIds.toList()
                    scope.launch {
                        val loaded = viewModel.loadItemsByIds(ids)
                        if (loaded.size == 1) {
                            renameSingleTarget = loaded.first()
                        } else if (loaded.size > 1) {
                            renameBatchTargets = loaded
                        }
                    }
                }
                SelectionAction(Icons.Default.LocalOffer, "标签", enabled = selectedIds.isNotEmpty()) {
                    batchTagSheet = true
                }
                SelectionAction(
                    icon = Icons.Default.VisibilityOff,
                    label = if (allSelectedR18) "取消R18" else "标为R18",
                    enabled = selectedIds.isNotEmpty(),
                ) {
                    viewModel.setR18(selectedIds.toList(), !allSelectedR18)
                    clearSelection()
                }
            }
        }
    }

    if (showSaveSmartDialog && onSaveSmartAlbum != null) {
        AlertDialog(
            onDismissRequest = { showSaveSmartDialog = false },
            title = { Text("保存为智能动态合集") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "规则：${filterState.summaryText()}\n后续导入并自动打标的新作品若命中规则，将自动归入此合集。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = smartAlbumName,
                        onValueChange = { smartAlbumName = it.take(40) },
                        label = { Text("智能合集名称") },
                        singleLine = true,
                        shape = RoundedCornerShape(PicTagTokens.radiusSmall),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = smartAlbumName.isNotBlank(),
                    onClick = {
                        val trimmed = smartAlbumName.trim()
                        if (trimmed.isNotEmpty()) {
                            onSaveSmartAlbum(trimmed)
                            showSaveSmartDialog = false
                        }
                    },
                ) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { showSaveSmartDialog = false }) { Text("取消") }
            },
        )
    }

    if (batchTagSheet) {
        BatchTagSheet(
            tagGroups = tagGroups,
            tagCatalog = tagCatalog,
            favoriteTags = favoriteTags,
            counts = tagCounts,
            count = selectedIds.size,
            onPick = { tag, add ->
                viewModel.bulkTag(selectedIds.toList(), tag, add)
                batchTagSheet = false
            },
            onDismiss = { batchTagSheet = false },
        )
    }

    if (showDisplaySheet) {
        DisplayOptionsSheet(
            layout = layout,
            onLayoutChange = onLayoutChange,
            gridColumns = gridColumns,
            onGridColumnsChange = onGridColumnsChange,
            sortBy = sortBy,
            sortAsc = sortAsc,
            onSortChange = onSortChange,
            onDismiss = { showDisplaySheet = false },
        )
    }

    renameSingleTarget?.let { target ->
        SingleRenameDialog(
            currentName = target.name,
            onDismiss = { renameSingleTarget = null },
            onConfirm = { newStem ->
                viewModel.renameMedia(target.id, newStem) { ok ->
                    if (ok) {
                        Toast.makeText(context, "已重命名", Toast.LENGTH_SHORT).show()
                    }
                }
                renameSingleTarget = null
                clearSelection()
            },
        )
    }

    renameBatchTargets?.let { targets ->
        BatchRenameDialog(
            items = targets,
            onDismiss = { renameBatchTargets = null },
            onConfirm = { orderedIds, prefix, startNum ->
                viewModel.batchRenameMedia(orderedIds, prefix, startNum) { count ->
                    Toast.makeText(context, "已批量重命名 $count 项", Toast.LENGTH_SHORT).show()
                }
                renameBatchTargets = null
                clearSelection()
            },
        )
    }

    if (showDeleteDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteDialog = false },
            title = { Text("如何删除这 ${selectedIds.size} 项？") },
            text = {
                Text(
                    "默认先移入回收站（$TRASH_RETENTION_DAYS 天内可恢复），" +
                        "也可直接永久销毁 App 内加密副本；系统相册里的原文件不受影响。",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.moveToTrash(selectedIds.toList())
                        showDeleteDialog = false
                        clearSelection()
                    },
                ) { Text("移入回收站") }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = { showDeleteDialog = false }) { Text("取消") }
                    TextButton(
                        onClick = {
                            showDeleteDialog = false
                            showPermanentDeleteConfirm = true
                        },
                    ) { Text("直接彻底删除", color = MaterialTheme.colorScheme.error) }
                }
            },
        )
    }

    if (showPermanentDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showPermanentDeleteConfirm = false },
            title = { Text("确认永久彻底删除？") },
            text = {
                Text(
                    "将立即永久销毁这 ${selectedIds.size} 项的 App 内加密文件、缩略图与标签记录，" +
                        "无法从回收站恢复（系统相册里的原文件不受影响）。确定彻底删除吗？",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.permanentlyDelete(selectedIds.toList())
                        showPermanentDeleteConfirm = false
                        clearSelection()
                    },
                ) {
                    Text(
                        "确认彻底删除",
                        color = MaterialTheme.colorScheme.error,
                        fontWeight = FontWeight.Bold,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showPermanentDeleteConfirm = false }) { Text("返回") }
            },
        )
    }

    if (showAlbumDialog) {
        var newAlbumName by remember { mutableStateOf("") }
        ModalBottomSheet(
            onDismissRequest = { showAlbumDialog = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 18.dp),
            ) {
                Text(
                    "将 ${selectedIds.size} 项加入收藏夹",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(bottom = 10.dp),
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = newAlbumName,
                        onValueChange = { newAlbumName = it.take(40) },
                        placeholder = { Text("快速新建收藏夹…") },
                        singleLine = true,
                        shape = CircleShape,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedButton(
                        enabled = newAlbumName.isNotBlank(),
                        shape = CircleShape,
                        onClick = {
                            val trimmed = newAlbumName.trim()
                            if (trimmed.isNotEmpty()) {
                                viewModel.createAlbum(trimmed)
                                newAlbumName = ""
                            }
                        },
                    ) {
                        Text("创建")
                    }
                }
                if (albums.isEmpty()) {
                    Text(
                        "还没有收藏夹，直接在上方输入名称即可创建一个。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 12.dp),
                    )
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 360.dp)
                            .nestedScroll(rememberConsumeSheetNestedScroll())
                            .verticalScroll(rememberScrollState()),
                    ) {
                        albums.forEach { album ->
                            Surface(
                                onClick = {
                                    viewModel.addToAlbum(album.id, selectedIds.toList())
                                    showAlbumDialog = false
                                    clearSelection()
                                },
                                shape = RoundedCornerShape(PicTagTokens.radiusSmall),
                                color = MaterialTheme.colorScheme.surfaceContainer,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 3.dp),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        Icons.Default.Collections,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                    )
                                    Spacer(Modifier.width(12.dp))
                                    Text(
                                        album.name,
                                        style = MaterialTheme.typography.bodyLarge,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        "${album.itemIds.size} 项",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showRetagDialog) {
        AlertDialog(
            onDismissRequest = { showRetagDialog = false },
            title = { Text("重新自动打标选中项") },
            text = {
                Text(
                    "按当前设置重新识别选中作品。成功后更新 AI 标签，保留手动标签、已屏蔽标签和现有分级。",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.retagSelected(selectedIds.toList())
                        showRetagDialog = false
                        clearSelection()
                    },
                ) { Text("重新打标") }
            },
            dismissButton = {
                TextButton(onClick = { showRetagDialog = false }) { Text("取消") }
            },
        )
    }
}

@Composable
internal fun GalleryEmptyState(
    isFavorites: Boolean,
    isActivePage: Boolean = true,
    noFilters: Boolean,
    onGoToGallery: () -> Unit,
    onImport: () -> Unit,
) {
    val accents = LocalPicTagAccents.current
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 20.dp),
        shape = RoundedCornerShape(PicTagTokens.radiusLarge),
        color = MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.78f),
        border = BorderStroke(1.dp, prismaticBorderBrush(0.55f)),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 256.dp),
            contentAlignment = Alignment.Center,
        ) {
            AntigravityParticleField(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(256.dp),
                intensity = 1.0f,
                active = false,
                interactive = true,
            )
            Column(
                modifier = Modifier
                    .widthIn(max = 420.dp)
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Surface(
                    modifier = Modifier.size(82.dp),
                    shape = CircleShape,
                    color = accents.glass,
                    border = BorderStroke(1.2.dp, prismaticBorderBrush(0.9f)),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            if (isFavorites) Icons.Default.FavoriteBorder else Icons.Default.Photo,
                            contentDescription = null,
                            modifier = Modifier.size(34.dp),
                            tint = if (isFavorites) accents.favorite else MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                Spacer(Modifier.height(14.dp))
                Text(
                    if (isFavorites) "FAVORITE ARCHIVE" else "EXPERIENCE LIFTOFF",
                    style = PicTagType.monoKicker,
                    color = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    when {
                        isFavorites && noFilters -> "还没有心标收藏"
                        isFavorites -> "没有匹配的收藏"
                        noFilters -> "零重力加密图库已就绪"
                        else -> "没有命中筛选条件的作品"
                    },
                    style = MaterialTheme.typography.headlineSmall,
                )
                Text(
                    if (isFavorites) {
                        "点作品右下角的爱心，把钟爱的画面收进这片纯粹画室。"
                    } else {
                        "轻点屏幕触发反重力微胶囊环绕 · 导入作品经 AES-256 分块加密保存于本地。"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp),
                )
                if (noFilters) {
                    PrismaticActionButton(
                        text = if (isFavorites) "前往图库挑选" else "＋ 导入图片 / 视频",
                        onClick = if (isFavorites) onGoToGallery else onImport,
                        activeOrbit = false,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }
        }
    }
}

@Composable
internal fun GalleryHeader(
    itemsCount: Int,
    tagGroups: List<Pair<String, List<String>>>,
    tagCatalog: TagCatalog? = null,
    onAddTag: (String) -> Unit,
    isFavorites: Boolean,
    isActivePage: Boolean = true,
    importProgress: Float?,
    progressLabel: String,
    query: String,
    onQueryChange: (String) -> Unit,
    r18: String,
    onR18Change: (String) -> Unit,
    mediaKind: String = "all",
    onMediaKindChange: (String) -> Unit = {},
    showMediaKindFilter: Boolean = true,
    tagCountMode: String = "all",
    onTagCountModeChange: (String) -> Unit = {},
    selectedTags: List<String>,
    excludedTags: List<String> = emptyList(),
    tagMatchMode: String = "and",
    onTagMatchModeChange: (String) -> Unit = {},
    favoriteTags: Set<String> = emptySet(),
    onClearTags: () -> Unit,
    onRemoveTag: (String) -> Unit = {},
    onRemoveExcludedTag: (String) -> Unit = {},
    canSaveSmartAlbum: Boolean = false,
    onPromptSaveSmartAlbum: () -> Unit = {},
    onOpenTagFilter: () -> Unit = {},
    sortBy: String = "time",
    onSortChange: ((String, Boolean) -> Unit)? = null,
    onReshuffle: () -> Unit = {},
    showCollapseChip: Boolean = false,
    collapseStacksEnabled: Boolean = true,
    onCollapseStacksChange: ((Boolean) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val accents = LocalPicTagAccents.current
    val tagSuggestions: List<String> by produceState(
        initialValue = emptyList(),
        query,
        tagCatalog,
        tagGroups.size,
    ) {
        if (query.isBlank() || (tagCatalog == null && tagGroups.isEmpty())) {
            value = emptyList()
            return@produceState
        }
        delay(90)
        value = withContext(Dispatchers.Default) {
            val suggestionLimit = if (query.trim().length >= 4) 4 else 5
            if (tagCatalog != null) {
                tagCatalog.search(query, limit = suggestionLimit).map { it.zh }
            } else {
                tagGroups.asSequence()
                    .flatMap { it.second.asSequence() }
                    .filter { it.contains(query, ignoreCase = true) }
                    .distinct()
                    .take(suggestionLimit)
                    .toList()
            }
        }
    }

    val totalTagRules = selectedTags.size + excludedTags.size

    Column(modifier = modifier.fillMaxWidth()) {
        if (importProgress != null) {
            val pct = (importProgress.coerceIn(0f, 1f) * 100f).roundToInt().coerceIn(0, 100)
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp),
                shape = RoundedCornerShape(PicTagTokens.radiusMedium),
                color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.94f),
                border = BorderStroke(1.dp, prismaticBorderBrush(0.68f)),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            Icons.Default.AutoAwesome,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(15.dp),
                        )
                        Text(
                            progressLabel.ifBlank { "正在导入加密图库…" },
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                        ) {
                            Text(
                                "$pct%",
                                style = PicTagType.monoNumber.copy(fontSize = 11.sp),
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            )
                        }
                    }
                    AntigravityProgressBar(
                        progress = if (importProgress <= 0f) null else importProgress,
                        height = 7.dp,
                    )
                }
            }
        }

        // Search Command Capsule + Compact Tag Filter Trigger
        val commandActive = query.isNotEmpty() || totalTagRules > 0
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 2.dp, bottom = 10.dp),
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(
                width = if (commandActive) 1.2.dp else 0.75.dp,
                color = if (commandActive) {
                    MaterialTheme.colorScheme.primary.copy(alpha = 0.75f)
                } else {
                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.85f)
                },
            ),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .padding(start = 8.dp, end = 6.dp, top = 5.dp, bottom = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(
                            Brush.linearGradient(
                                listOf(
                                    accents.particleBlue.copy(alpha = 0.20f),
                                    accents.particleViolet.copy(alpha = 0.20f),
                                ),
                            ),
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Default.Search,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (query.isEmpty()) {
                        Text(
                            "搜标签、拼音，或直接中文描述画面…",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    BasicTextField(
                        value = query,
                        onValueChange = onQueryChange,
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                            color = MaterialTheme.colorScheme.onSurface,
                        ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (query.isNotEmpty()) {
                    IconButton(
                        onClick = { onQueryChange("") },
                        modifier = Modifier.size(34.dp),
                    ) {
                        Icon(
                            Icons.Default.Close,
                            contentDescription = "清除搜索",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(17.dp),
                        )
                    }
                }
                // Compact rounded-rectangle boolean tag trigger (no outer ring gap)
                val tagBtnShape = RoundedCornerShape(10.dp)
                val tagBtnBg = if (totalTagRules > 0) {
                    accents.ctaContainer
                } else {
                    MaterialTheme.colorScheme.surfaceContainer
                }
                val tagBtnFg = if (totalTagRules > 0) {
                    accents.ctaContent
                } else {
                    MaterialTheme.colorScheme.onSurface
                }
                Box(
                    modifier = Modifier
                        .clip(tagBtnShape)
                        .background(tagBtnBg, tagBtnShape)
                        .border(
                            width = 1.dp,
                            color = if (totalTagRules > 0) {
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
                            } else {
                                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.78f)
                            },
                            shape = tagBtnShape,
                        )
                        .clickable(
                            role = androidx.compose.ui.semantics.Role.Button,
                            onClick = onOpenTagFilter,
                        )
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Icon(
                            Icons.Default.LocalOffer,
                            contentDescription = "打开布尔标签筛选",
                            tint = tagBtnFg,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = if (totalTagRules == 0) "标签组合" else "组合 $totalTagRules",
                            style = PicTagType.condensedPill,
                            fontWeight = FontWeight.Bold,
                            color = tagBtnFg,
                            maxLines = 1,
                        )
                    }
                }
            }
        }

        if (tagSuggestions.isNotEmpty()) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 10.dp),
                shape = RoundedCornerShape(PicTagTokens.radiusMedium),
                color = accents.glass,
                border = BorderStroke(1.dp, accentBorderBrush(0.85f)),
            ) {
                Column(modifier = Modifier.padding(vertical = 6.dp)) {
                    tagSuggestions.forEach { tag ->
                        val tagPalette = rememberTagPillPalette(resolveTagVisualKind(tag, tagCatalog))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onAddTag(tag) }
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                Icons.Default.Add,
                                contentDescription = null,
                                tint = tagPalette?.content ?: MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                tag,
                                style = MaterialTheme.typography.bodyMedium,
                                color = tagPalette?.content ?: MaterialTheme.colorScheme.onSurface,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(start = 10.dp),
                            )
                        }
                    }
                }
            }
        }

        // Segmented Filter Tracks + One-Tap Untagged / Sparse-Tag Quick Pills
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (showMediaKindFilter) {
                AntigravitySegmentedTrack(
                    options = listOf(
                        "all" to "全部",
                        "image" to "图片",
                        "video" to "视频",
                    ),
                    selected = mediaKind,
                    onSelect = onMediaKindChange,
                    modifier = Modifier.width(164.dp),
                )
            }
            AntigravitySegmentedTrack(
                options = listOf(
                    "all" to "全分级",
                    "no" to "常规",
                    "yes" to "R18",
                ),
                selected = r18,
                onSelect = onR18Change,
                modifier = Modifier.width(168.dp),
            )
            // Quick补标视图: 无标签 / 少标签(<2)
            listOf(
                "untagged" to "无标签",
                "sparse" to "少标签 <2",
            ).forEach { (modeVal, label) ->
                val active = tagCountMode == modeVal
                Surface(
                    onClick = {
                        onTagCountModeChange(if (active) "all" else modeVal)
                    },
                    shape = CircleShape,
                    color = if (active) {
                        MaterialTheme.colorScheme.tertiaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerLow
                    },
                    border = BorderStroke(
                        0.75.dp,
                        if (active) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.82f),
                    ),
                    modifier = Modifier.height(36.dp),
                ) {
                    Box(
                        modifier = Modifier.padding(horizontal = 13.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            label,
                            style = PicTagType.condensedPill,
                            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                            color = if (active) {
                                MaterialTheme.colorScheme.onTertiaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                }
            }
            if (!isFavorites && onSortChange != null) {
                val aestheticSorting = sortBy == "aesthetic"
                Surface(
                    onClick = {
                        if (aestheticSorting) onSortChange("time", false) else onSortChange("aesthetic", false)
                    },
                    shape = CircleShape,
                    color = if (aestheticSorting) {
                        accents.ctaContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerLow
                    },
                    border = BorderStroke(
                        0.75.dp,
                        if (aestheticSorting) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.82f),
                    ),
                    modifier = Modifier.height(36.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 13.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Icon(
                            Icons.Default.AutoAwesome,
                            contentDescription = "按画质排序",
                            tint = if (aestheticSorting) accents.ctaContent else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            "精选画质",
                            style = PicTagType.condensedPill,
                            fontWeight = if (aestheticSorting) FontWeight.Bold else FontWeight.Medium,
                            color = if (aestheticSorting) accents.ctaContent else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                val shuffling = sortBy == "shuffle"
                Surface(
                    onClick = {
                        if (shuffling) onReshuffle() else onSortChange("shuffle", false)
                    },
                    shape = CircleShape,
                    color = if (shuffling) {
                        accents.ctaContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerLow
                    },
                    border = BorderStroke(
                        0.75.dp,
                        if (shuffling) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.82f),
                    ),
                    modifier = Modifier.height(36.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 13.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Icon(
                            if (shuffling) Icons.Default.Refresh else Icons.Default.Shuffle,
                            contentDescription = if (shuffling) "换一批随机排序" else "切换随机漫游",
                            tint = if (shuffling) accents.ctaContent else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            if (shuffling) "换一批" else "随机漫游",
                            style = PicTagType.condensedPill,
                            fontWeight = if (shuffling) FontWeight.Bold else FontWeight.Medium,
                            color = if (shuffling) accents.ctaContent else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            if (showCollapseChip && onCollapseStacksChange != null) {
                Surface(
                    onClick = { onCollapseStacksChange(!collapseStacksEnabled) },
                    shape = CircleShape,
                    color = if (collapseStacksEnabled) {
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.78f)
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerLow
                    },
                    border = BorderStroke(
                        0.75.dp,
                        if (collapseStacksEnabled) {
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
                        } else {
                            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.82f)
                        },
                    ),
                    modifier = Modifier.height(36.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 13.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Icon(
                            Icons.Default.CollectionsBookmark,
                            contentDescription = "切换首页套图堆叠",
                            tint = if (collapseStacksEnabled) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            "堆叠显示",
                            style = PicTagType.condensedPill,
                            fontWeight = if (collapseStacksEnabled) FontWeight.Bold else FontWeight.Medium,
                            color = if (collapseStacksEnabled) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                }
            }
        }

        // One-Tap Favorite Tags Ribbon
        val sortedFavs = remember(favoriteTags) { favoriteTags.sorted() }
        if (sortedFavs.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                sortedFavs.forEach { fav ->
                    val isSelected = fav in selectedTags
                    Surface(
                        onClick = {
                            if (isSelected) onRemoveTag(fav) else onAddTag(fav)
                        },
                        shape = CircleShape,
                        color = if (isSelected) {
                            MaterialTheme.colorScheme.secondaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerLow
                        },
                        border = BorderStroke(
                            1.dp,
                            if (isSelected) {
                                accents.lineAlt.copy(alpha = 0.78f)
                            } else {
                                accents.lineAlt.copy(alpha = 0.28f)
                            },
                        ),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                Icons.Default.Star,
                                contentDescription = null,
                                tint = accents.lineAlt,
                                modifier = Modifier.size(12.dp),
                            )
                            Text(
                                text = fav,
                                style = PicTagType.condensedPill.copy(fontSize = 11.sp),
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                color = if (isSelected) {
                                    MaterialTheme.colorScheme.onSecondaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }

        // Active Boolean Filter Strip (AND/OR switch + Included + Excluded NOT + Save as Smart Collection!)
        val showActiveBar = totalTagRules > 0 || canSaveSmartAlbum
        AnimatedVisibility(visible = showActiveBar) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (canSaveSmartAlbum) {
                    Surface(
                        onClick = onPromptSaveSmartAlbum,
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.68f),
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        border = BorderStroke(
                            1.dp,
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.36f),
                        ),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Icon(
                                Icons.Default.BookmarkAdd,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                "存为智能合集",
                                style = PicTagType.condensedPill.copy(fontSize = 11.sp),
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }

                if (selectedTags.size >= 2) {
                    Surface(
                        onClick = {
                            onTagMatchModeChange(if (tagMatchMode == "and") "or" else "and")
                        },
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.5f)),
                    ) {
                        Text(
                            text = if (tagMatchMode == "or") "任一 OR ⇄" else "必含 AND ⇄",
                            style = PicTagType.monoKicker.copy(fontSize = 10.sp, letterSpacing = 0.5.sp),
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        )
                    }
                }

                selectedTags.forEach { tag ->
                    val tagPalette = rememberTagPillPalette(resolveTagVisualKind(tag, tagCatalog))
                    val pillBg = tagPalette?.selectedContainer ?: MaterialTheme.colorScheme.primaryContainer
                    val pillFg = tagPalette?.selectedContent ?: MaterialTheme.colorScheme.onPrimaryContainer
                    val pillBorder = tagPalette?.border ?: MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
                    Surface(
                        onClick = { onRemoveTag(tag) },
                        shape = CircleShape,
                        color = pillBg,
                        border = BorderStroke(1.dp, pillBorder),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                "+ $tag",
                                style = PicTagType.condensedPill,
                                color = pillFg,
                            )
                            Icon(
                                Icons.Default.Close,
                                contentDescription = "移除筛选 $tag",
                                tint = pillFg.copy(alpha = 0.75f),
                                modifier = Modifier.size(13.dp),
                            )
                        }
                    }
                }

                excludedTags.forEach { exTag ->
                    Surface(
                        onClick = { onRemoveExcludedTag(exTag) },
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.errorContainer,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.45f)),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                Icons.Default.Block,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.size(12.dp),
                            )
                            Text(
                                "排除 $exTag",
                                style = PicTagType.condensedPill,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                            Icon(
                                Icons.Default.Close,
                                contentDescription = "取消排除 $exTag",
                                tint = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.75f),
                                modifier = Modifier.size(13.dp),
                            )
                        }
                    }
                }

                if (totalTagRules > 0) {
                    TextButton(
                        onClick = onClearTags,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    ) {
                        Text("清空标签", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
        Spacer(Modifier.height(10.dp))
    }
}

private fun stackBadgeText(album: Album, count: Int): String = when (album.clusterKind) {
    "manga" -> "漫画 · ${count}P"
    "vertical_manga" -> "条漫 · ${count}P"
    "diff" -> "差分 · ${count}张"
    else -> "合集 · ${count}张"
}

@Composable
private fun InlineExpandedStackHeader(
    album: Album,
    count: Int,
    onOpenAlbum: () -> Unit,
    onCollapse: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val kindLabel = when (album.clusterKind) {
        "manga" -> "漫画"
        "vertical_manga" -> "条漫"
        "diff" -> "差分"
        else -> "套图"
    }
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.56f),
        border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
            ) {
                Text(
                    text = kindLabel,
                    style = PicTagType.monoKicker.copy(fontSize = 10.sp),
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
            Text(
                text = "${album.name} · $count 张",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            TextButton(
                onClick = onOpenAlbum,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
            ) {
                Text("进入收藏夹", fontSize = 12.sp)
            }
            Surface(
                onClick = onCollapse,
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Text(
                    text = "收起",
                    style = PicTagType.condensedPill.copy(fontSize = 11.sp),
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
        }
    }
}

/**
 * #14 位移动画只在展开/收起堆叠时开启。
 *
 * `animateItem` 是 Lazy 作用域内的扩展，必须按容器类型分别声明；
 * 普通浏览刷新时返回空 Modifier，卡片就不会在分页刷新时“飞”到新位置。
 */
private fun LazyItemScope.placementModifier(
    animate: Boolean,
    spec: FiniteAnimationSpec<IntOffset>,
): Modifier = if (animate) Modifier.animateItem(placementSpec = spec) else Modifier

private fun LazyGridItemScope.placementModifier(
    animate: Boolean,
    spec: FiniteAnimationSpec<IntOffset>,
): Modifier = if (animate) Modifier.animateItem(placementSpec = spec) else Modifier

private fun LazyStaggeredGridItemScope.placementModifier(
    animate: Boolean,
    spec: FiniteAnimationSpec<IntOffset>,
): Modifier = if (animate) Modifier.animateItem(placementSpec = spec) else Modifier
