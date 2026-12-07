package com.pictag.app.ui

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed as lazyListItemsIndexed
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.itemsIndexed as staggeredItemsIndexed
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Collections
import androidx.compose.material.icons.filled.CollectionsBookmark
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.DriveFileRenameOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Upload
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.paging.compose.itemContentType
import androidx.paging.compose.itemKey
import com.pictag.app.GalleryViewModel
import com.pictag.app.PickerGuard
import com.pictag.app.data.Album
import com.pictag.app.data.MediaFilterState
import com.pictag.app.data.MediaItem
import com.pictag.app.data.PinyinSearch
import com.pictag.app.data.SmartAlbum
import com.pictag.app.ui.theme.LocalPicTagAccents
import com.pictag.app.ui.theme.PicTagTokens
import com.pictag.app.ui.theme.PicTagType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private sealed interface OpenCollectionRef {
    data class Regular(val id: Long) : OpenCollectionRef
    data class Smart(val id: Long) : OpenCollectionRef
}

/** 主页堆叠卡片的角标文案，与 FanStackMediaCard 保持同源，菜单/角标两处不再各写一份。 */
internal fun stackBadgeLabelOf(clusterKind: String?, memberCount: Int): String = when (clusterKind) {
    "manga" -> "漫画 · ${memberCount}P"
    "vertical_manga" -> "条漫 · ${memberCount}P"
    "diff" -> "差分 · ${memberCount}P"
    else -> "文件夹 · ${memberCount}P"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CollectionsScreen(
    albums: List<Album>,
    smartAlbums: List<SmartAlbum> = emptyList(),
    itemsById: Map<Long, MediaItem>,
    viewModel: GalleryViewModel,
    onCreate: (String) -> Unit,
    onRename: (Album, String) -> Unit,
    onDelete: (Album) -> Unit,
    onCreateSmart: (String, MediaFilterState) -> Unit = { _, _ -> },
    onRenameSmart: (SmartAlbum, String) -> Unit = { _, _ -> },
    onDeleteSmart: (SmartAlbum) -> Unit = {},
    onRemoveItem: (Long, Long) -> Unit,
    onToggleFavorite: (Long) -> Unit,
    onOpen: (List<MediaItem>, Int) -> Unit,
    onOpenAlbum: (Album, List<MediaItem>, Int) -> Unit = { _, list, idx -> onOpen(list, idx) },
    onOpenFiltered: (MediaFilterState, Long) -> Unit = { _, _ -> },
    trashCount: Int,
    onOpenTrash: () -> Unit,
    onOpenDuplicateScan: () -> Unit,
    onOpenSeriesOrganizer: () -> Unit = {},
    seriesCandidateCount: Int = 0,
    externalOpenAlbumId: Long? = null,
    onConsumeExternalOpenAlbumId: () -> Unit = {},
    onSelectionModeChange: (Boolean) -> Unit = {},
    gridColumns: Int,
    onGridColumnsChange: (Int) -> Unit = {},
    albumLayout: String = "grid",
    onAlbumLayoutChange: (String) -> Unit = {},
    /** 每个文件夹独立排版（v11）：只改传入的这个夹子。 */
    onAlbumLayoutModeChange: (Long, String) -> Unit = { _, _ -> },
    /** 每个文件夹独立列数（v11）：0 = 跟随全局。 */
    onAlbumColumnsChange: (Long, Int) -> Unit = { _, _ -> },
    /** 主页堆叠开关（v11）：文件夹菜单里的显式开关。 */
    onAlbumStackToggle: (Long, Boolean) -> Unit = { _, _ -> },
    /** 相册主列表排版模式：grid / list，DataStore 持久化。 */
    albumsMainLayout: String = "grid",
    onAlbumsMainLayoutChange: (String) -> Unit = {},
    /** P1 #8：相册主列表列数 1/2/3/4，DataStore 持久化。 */
    albumsGridColumns: Int = 2,
    onAlbumsGridColumnsChange: (Int) -> Unit = {},
    /** P1 #17：自定义文件夹顺序，DataStore 持久化，不动 Room。 */
    albumOrderIds: List<Long> = emptyList(),
    onAlbumOrderIdsChange: (List<Long>) -> Unit = {},
    onPrependAlbumOrderId: (Long) -> Unit = {},
    isActivePage: Boolean = true,
    bottomNavSpace: Dp,
    fabBottomProvider: () -> Dp,
    onDetailOpenChange: (Boolean) -> Unit,
    scrollToTopRequest: Int,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    var showCreate by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }
    var showQuickSmartDialog by remember { mutableStateOf(false) }
    var openRef by remember { mutableStateOf<OpenCollectionRef?>(null) }
    var pendingRenameAlbum by remember { mutableStateOf<Album?>(null) }
    var pendingRenameSmart by remember { mutableStateOf<SmartAlbum?>(null) }
    var renameText by remember { mutableStateOf("") }
    var pendingDeleteAlbum by remember { mutableStateOf<Album?>(null) }
    var pendingDeleteSmart by remember { mutableStateOf<SmartAlbum?>(null) }
    var pendingRemoveItem by remember { mutableStateOf<MediaItem?>(null) }
    var pendingSingleItem by remember { mutableStateOf<MediaItem?>(null) }
    var pendingTrashBatchAlbum by remember { mutableStateOf<Album?>(null) }

    var albumSelectionMode by remember { mutableStateOf(false) }
    val albumSelectedIds = remember { mutableStateListOf<Long>() }
    var albumActionBarHeight by remember { mutableStateOf(96.dp) }
    var albumSortMenuOpen by remember { mutableStateOf(false) }
    var pendingExportAlbumIds by remember { mutableStateOf<List<Long>>(emptyList()) }
    var renameAlbumSingleTarget by remember { mutableStateOf<MediaItem?>(null) }
    var renameAlbumBatchTargets by remember { mutableStateOf<Pair<Album, List<MediaItem>>?>(null) }
    var pendingRemoveBatchAlbum by remember { mutableStateOf<Album?>(null) }
    var transferSourceAlbum by remember { mutableStateOf<Album?>(null) }
    var transferMoveMode by remember { mutableStateOf(false) }
    var transferNewAlbumName by remember { mutableStateOf("") }
    var pickerTargetAlbum by remember { mutableStateOf<Album?>(null) }

    // ── P1 #8/#17：相册名搜索、新建置顶、自定义拖拽顺序 ─────────────────
    var albumQuery by remember { mutableStateOf("") }
    var reorderMode by remember { mutableStateOf(false) }
    var draggingAlbumId by remember { mutableStateOf<Long?>(null) }
    var dragOffset by remember { mutableStateOf(Offset.Zero) }
    var draftedOrder by remember { mutableStateOf<List<Long>>(emptyList()) }

    val visibleAlbums = remember(albums, albumOrderIds, albumQuery, draftedOrder, reorderMode) {
        val orderIndex = albumOrderIds.withIndex().associate { it.value to it.index }
        val base = albums.sortedWith(
            compareBy<Album> { orderIndex[it.id] ?: Int.MAX_VALUE }
                .thenByDescending { it.createdAt }
                .thenBy { it.name.lowercase() },
        )
        val q = albumQuery.trim().lowercase()
        val filtered = if (q.isEmpty()) {
            base
        } else {
            base.filter { album ->
                if (album.name.lowercase().contains(q)) return@filter true
                val (full, initials) = PinyinSearch.toPinyinKeys(album.name)
                full.contains(q) || initials.contains(q)
            }
        }
        if (reorderMode && draftedOrder.isNotEmpty()) {
            val byId = filtered.associateBy { it.id }
            draftedOrder.mapNotNull(byId::get) + filtered.filter { it.id !in draftedOrder }
        } else {
            filtered
        }
    }

    val exportAlbumTreeLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        PickerGuard.active = false
        if (uri != null && pendingExportAlbumIds.isNotEmpty()) {
            viewModel.exportSelected(pendingExportAlbumIds, uri)
            albumSelectedIds.clear()
            albumSelectionMode = false
        }
        pendingExportAlbumIds = emptyList()
    }

    LaunchedEffect(externalOpenAlbumId) {
        if (externalOpenAlbumId != null) {
            openRef = OpenCollectionRef.Regular(externalOpenAlbumId)
            onConsumeExternalOpenAlbumId()
        }
    }

    val openRegular = (openRef as? OpenCollectionRef.Regular)?.let { ref ->
        albums.firstOrNull { it.id == ref.id }
    }
    val openSmart = (openRef as? OpenCollectionRef.Smart)?.let { ref ->
        smartAlbums.firstOrNull { it.id == ref.id }
    }
    val detailOpen = openRegular != null || openSmart != null

    val albumGridState = rememberLazyGridState()
    val detailGridState = rememberLazyGridState()
    val detailStaggeredState = rememberLazyStaggeredGridState()
    val detailListState = rememberLazyListState()
    val smoothParallax = rememberSmoothScrollParallax()
    val accents = LocalPicTagAccents.current
    var showAlbumsMainDisplaySheet by remember { mutableStateOf(false) }
    var showDetailDisplaySheet by remember { mutableStateOf(false) }
    val effectiveAlbumsMainLayout = if (albumsMainLayout == "list" || albumsGridColumns == 1) "list" else "grid"
    val effectiveAlbumsMainCols = if (effectiveAlbumsMainLayout == "list") 1 else albumsGridColumns.coerceIn(2, 4)
    // ── 每个文件夹独立排版（v11）────────────────────────────────────────
    // 打开普通收藏夹时用夹子自己的 layoutMode / gridColumns；智能合集没有独立设置，回落到全局。
    val effectiveAlbumLayout: String = openRegular?.layoutMode ?: albumLayout
    val effectiveGridColumns: Int =
        openRegular?.gridColumns?.takeIf { it > 0 } ?: gridColumns

    fun clearAlbumSelection() {
        albumSelectedIds.clear()
        albumSelectionMode = false
    }

    fun toggleAlbumSelection(id: Long) {
        if (id in albumSelectedIds) albumSelectedIds.remove(id) else albumSelectedIds.add(id)
        if (albumSelectedIds.isEmpty()) albumSelectionMode = false
    }

    fun startAlbumSelection(id: Long) {
        albumSelectionMode = true
        if (id !in albumSelectedIds) albumSelectedIds.add(id)
    }

    BackHandler(enabled = pickerTargetAlbum != null) {
        pickerTargetAlbum = null
    }
    BackHandler(enabled = albumSelectionMode && pickerTargetAlbum == null) {
        clearAlbumSelection()
    }
    BackHandler(enabled = detailOpen && !albumSelectionMode && pickerTargetAlbum == null) {
        openRef = null
    }
    LaunchedEffect(openRef) {
        showDetailDisplaySheet = false
        if (openRef !is OpenCollectionRef.Regular) {
            clearAlbumSelection()
            pickerTargetAlbum = null
        }
    }
    LaunchedEffect(albumSelectionMode, pickerTargetAlbum, isActivePage) {
        if (isActivePage) onSelectionModeChange(albumSelectionMode || pickerTargetAlbum != null)
    }
    LaunchedEffect(detailOpen) { onDetailOpenChange(detailOpen) }
    DisposableEffect(Unit) {
        onDispose {
            onDetailOpenChange(false)
            onSelectionModeChange(false)
        }
    }
    LaunchedEffect(scrollToTopRequest) {
        if (scrollToTopRequest > 0) {
            if (detailOpen) {
                runCatching { detailGridState.animateScrollToItem(0) }
            } else {
                runCatching { albumGridState.animateScrollToItem(0) }
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        AnimatedContent(
            targetState = openRef,
        transitionSpec = {
            if (targetState != null) {
                (fadeIn(tween(PicTagTokens.motionStandard, easing = FastOutSlowInEasing)) +
                    slideInHorizontally(tween(PicTagTokens.motionStandard, easing = FastOutSlowInEasing)) { it / 12 }) togetherWith
                    fadeOut(tween(PicTagTokens.motionFast))
            } else {
                fadeIn(tween(PicTagTokens.motionStandard, easing = FastOutSlowInEasing)) togetherWith
                    (fadeOut(tween(PicTagTokens.motionFast)) +
                        slideOutHorizontally(tween(PicTagTokens.motionStandard, easing = FastOutSlowInEasing)) { it / 12 })
            }
        },
        label = "collectionDetail",
        modifier = Modifier.fillMaxSize(),
    ) { target ->
        when (target) {
            is OpenCollectionRef.Regular -> {
                val album = albums.firstOrNull { it.id == target.id }
                if (album == null) {
                    openRef = null
                    return@AnimatedContent
                }
                val albumItems = album.itemIds.mapNotNull { id -> itemsById[id] }
                val sortLabel = when (album.sortMode) {
                    "time_desc" -> "时间降序"
                    "time_asc" -> "时间升序"
                    "added" -> "加入顺序"
                    else -> "自然页码序"
                }
                val readModeLabel = when (album.readMode) {
                    "webtoon" -> "条漫长卷"
                    "manga_rtl" -> "日漫右往左"
                    else -> "标准翻页"
                }
                Box(modifier = Modifier.fillMaxSize()) {
                    Column(modifier = Modifier.fillMaxSize()) {
                        if (albumSelectionMode) {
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
                                    IconButton(onClick = { clearAlbumSelection() }) {
                                        Icon(Icons.Default.Close, contentDescription = "退出多选")
                                    }
                                    Text(
                                        "已选 ${albumSelectedIds.size} 项",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Surface(
                                        onClick = {
                                            // 反选：只对本收藏夹当前列表取补集
                                            val next = SelectionOps.invert(
                                                albumSelectedIds.toSet(),
                                                albumItems.map { it.id },
                                            )
                                            albumSelectedIds.clear()
                                            albumSelectedIds.addAll(next)
                                            if (albumSelectedIds.isEmpty()) albumSelectionMode = false
                                        },
                                        shape = CircleShape,
                                        color = MaterialTheme.colorScheme.surfaceVariant,
                                        modifier = Modifier.padding(end = 6.dp),
                                    ) {
                                        Text(
                                            "反选",
                                            style = MaterialTheme.typography.labelLarge,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                        )
                                    }
                                    Surface(
                                        onClick = {
                                            if (albumSelectedIds.size >= albumItems.size) {
                                                albumSelectedIds.clear()
                                            } else {
                                                albumSelectedIds.clear()
                                                albumSelectedIds.addAll(albumItems.map { it.id })
                                            }
                                        },
                                        shape = CircleShape,
                                        color = MaterialTheme.colorScheme.primaryContainer,
                                    ) {
                                        Text(
                                            if (albumItems.isNotEmpty() && albumSelectedIds.size >= albumItems.size) "取消全选" else "全选",
                                            style = MaterialTheme.typography.labelLarge,
                                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                                        )
                                    }
                                }
                            }
                        } else {
                            DetailGlassTopBar(
                                title = album.name,
                                subtitle = "${albumItems.size} 项 · $sortLabel · $readModeLabel",
                                onBack = { openRef = null },
                                onRename = {
                                    renameText = album.name
                                    pendingRenameAlbum = album
                                },
                                extraActions = {
                                    // 与主页一致的「排版与每行栏数」面板按钮（方格/画廊/列表 + 2/3/4 栏）。
                                    IconButton(onClick = { showDetailDisplaySheet = true }) {
                                        Icon(
                                            Icons.Default.Tune,
                                            contentDescription = "排版与每行栏数",
                                        )
                                    }
                                    IconButton(onClick = { pickerTargetAlbum = album }) {
                                        Icon(Icons.Default.Add, contentDescription = "从图库添加作品")
                                    }
                                    Box {
                                        IconButton(onClick = { albumSortMenuOpen = true }) {
                                            Icon(
                                                Icons.AutoMirrored.Filled.Sort,
                                                contentDescription = "收藏夹排序与阅读方式",
                                            )
                                        }
                                        DropdownMenu(
                                            expanded = albumSortMenuOpen,
                                            onDismissRequest = { albumSortMenuOpen = false },
                                        ) {
                                            listOf(
                                                "natural" to "自然页码序（p1, p2 ... p10）",
                                                "time_desc" to "时间倒序（新→旧）",
                                                "time_asc" to "时间正序（旧→新）",
                                                "added" to "加入收藏夹顺序",
                                            ).forEach { (modeKey, modeTitle) ->
                                                DropdownMenuItem(
                                                    text = {
                                                        Text(
                                                            if (album.sortMode == modeKey) "✓ $modeTitle" else modeTitle,
                                                            fontWeight = if (album.sortMode == modeKey) FontWeight.Bold else FontWeight.Normal,
                                                        )
                                                    },
                                                    onClick = {
                                                        albumSortMenuOpen = false
                                                        viewModel.setAlbumSortMode(album.id, modeKey)
                                                    },
                                                )
                                            }
                                            HorizontalDivider()
                                            listOf(
                                                "standard" to "阅读：标准左右翻页",
                                                "webtoon" to "阅读：条漫竖向无缝滚动",
                                                "manga_rtl" to "阅读：日漫右往左翻（RTL）",
                                            ).forEach { (modeKey, modeTitle) ->
                                                DropdownMenuItem(
                                                    text = {
                                                        Text(
                                                            if (album.readMode == modeKey) "✓ $modeTitle" else modeTitle,
                                                            fontWeight = if (album.readMode == modeKey) FontWeight.Bold else FontWeight.Normal,
                                                        )
                                                    },
                                                    onClick = {
                                                        albumSortMenuOpen = false
                                                        viewModel.setAlbumReadMode(album.id, modeKey)
                                                    },
                                                )
                                            }
                                            HorizontalDivider()
                                            // ── 在主页堆叠展示（v11：显式开关，任何文件夹都能开）──
                                            DropdownMenuItem(
                                                text = {
                                                    Column {
                                                        Text(
                                                            if (album.collapseInGallery) {
                                                                "✓ 在主页堆叠展示"
                                                            } else {
                                                                "在主页堆叠展示"
                                                            },
                                                            fontWeight = if (album.collapseInGallery) FontWeight.Bold else FontWeight.Normal,
                                                        )
                                                        Text(
                                                            if (albumItems.size < 2) {
                                                                "至少 2 张才会折叠成堆叠卡片"
                                                            } else {
                                                                "主页折叠为 1 张堆叠卡片 · ${stackBadgeLabelOf(album.clusterKind, albumItems.size)}"
                                                            },
                                                            style = MaterialTheme.typography.bodySmall,
                                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        )
                                                    }
                                                },
                                                onClick = {
                                                    albumSortMenuOpen = false
                                                    if (albumItems.size < 2) {
                                                        Toast.makeText(
                                                            context,
                                                            "这个文件夹只有 ${albumItems.size} 张，至少要 2 张才能堆叠",
                                                            Toast.LENGTH_SHORT,
                                                        ).show()
                                                    } else {
                                                        val nextCollapse = !album.collapseInGallery
                                                        onAlbumStackToggle(album.id, nextCollapse)
                                                        Toast.makeText(
                                                            context,
                                                            if (nextCollapse) {
                                                                "已开启：主页会把它折叠成一张堆叠卡片"
                                                            } else {
                                                                "已关闭：主页按单张平铺"
                                                            },
                                                            Toast.LENGTH_SHORT,
                                                        ).show()
                                                    }
                                                },
                                            )
                                            // ── 本夹独立列数 ──
                                            DropdownMenuItem(
                                                text = { Text("本夹每行列数：${if (album.gridColumns > 0) "${album.gridColumns} 栏" else "跟随全局（$gridColumns 栏）"}") },
                                                onClick = { /* 展开二级选择由下方三项承担 */ },
                                            )
                                            listOf(0, 2, 3, 4).forEach { cols ->
                                                DropdownMenuItem(
                                                    text = {
                                                        Text(
                                                            when (cols) {
                                                                0 -> if (album.gridColumns == 0) "  ✓ 跟随全局" else "    跟随全局"
                                                                2 -> if (album.gridColumns == 2) "  ✓ 2 栏" else "    2 栏"
                                                                3 -> if (album.gridColumns == 3) "  ✓ 3 栏" else "    3 栏"
                                                                else -> if (album.gridColumns == 4) "  ✓ 4 栏" else "    4 栏"
                                                            },
                                                            style = MaterialTheme.typography.bodySmall,
                                                        )
                                                    },
                                                    onClick = {
                                                        albumSortMenuOpen = false
                                                        onAlbumColumnsChange(album.id, cols)
                                                    },
                                                )
                                            }
                                            HorizontalDivider()
                                            if (albumItems.size >= 2) {
                                                DropdownMenuItem(
                                                    text = { Text("✨ 组内互相校准标签") },
                                                    onClick = {
                                                        albumSortMenuOpen = false
                                                        viewModel.refineAlbumClusterTags(album.id) { summary ->
                                                            scope.launch(Dispatchers.Main) {
                                                                val msg = if (summary.updatedCount > 0) {
                                                                    "已校准 ${summary.updatedCount} 张（补充 ${summary.addedTagsCount} 项、清理误标 ${summary.removedTagsCount} 项）"
                                                                } else {
                                                                    "组内作品标签已保持高度一致，无需调整"
                                                                }
                                                                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                                            }
                                                        }
                                                    },
                                                )
                                            }
                                            if (albumItems.isNotEmpty()) {
                                                DropdownMenuItem(
                                                    text = { Text("✨ AI 推荐最高画质封面") },
                                                    onClick = {
                                                        albumSortMenuOpen = false
                                                        viewModel.recommendAlbumCoverByAesthetic(album.id) { pickedId ->
                                                            scope.launch(Dispatchers.Main) {
                                                                Toast.makeText(
                                                                    context,
                                                                    if (pickedId != null) {
                                                                        "已从 AI 评分最高的作品中设为封面"
                                                                    } else {
                                                                        "正在生成画质评分，请先完成 AI 识别"
                                                                    },
                                                                    Toast.LENGTH_SHORT,
                                                                ).show()
                                                            }
                                                        }
                                                    },
                                                )
                                            }
                                            if (album.coverMediaId != null) {
                                                DropdownMenuItem(
                                                    text = { Text("恢复默认四宫格封面") },
                                                    onClick = {
                                                        albumSortMenuOpen = false
                                                        viewModel.setAlbumCover(album.id, null)
                                                        Toast.makeText(context, "已恢复默认封面", Toast.LENGTH_SHORT).show()
                                                    },
                                                )
                                            }
                                        }
                                    }
                                    IconButton(
                                        enabled = albumItems.isNotEmpty(),
                                        onClick = { albumSelectionMode = true },
                                    ) {
                                        Icon(Icons.Default.Checklist, contentDescription = "多选管理")
                                    }
                                },
                            )
                        }
                        if (!albumSelectionMode && albumItems.size > 1 && album.lastReadIndex in albumItems.indices && (album.lastReadIndex > 0 || album.lastReadMediaId != null)) {
                            Surface(
                                onClick = {
                                    val targetIdx = album.lastReadMediaId?.let { mid ->
                                        albumItems.indexOfFirst { it.id == mid }.takeIf { it >= 0 }
                                    } ?: album.lastReadIndex
                                    onOpenAlbum(album, albumItems, targetIdx)
                                },
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 4.dp),
                            ) {
                                val resumePos = (album.lastReadMediaId?.let { mid ->
                                    albumItems.indexOfFirst { it.id == mid }.takeIf { it >= 0 }
                                } ?: album.lastReadIndex) + 1
                                Row(
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        "📖 上次看到第 $resumePos / ${albumItems.size} 页",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        "继续阅读 ›",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.primary,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                            }
                        }
                        if (albumItems.isEmpty()) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = 24.dp)
                                    .padding(bottom = bottomNavSpace),
                                contentAlignment = Alignment.Center,
                            ) {
                                AntigravityParticleField(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(260.dp),
                                    intensity = 0.85f,
                                    active = isActivePage,
                                    interactive = true,
                                )
                                Surface(
                                    modifier = Modifier.widthIn(max = 420.dp).fillMaxWidth(),
                                    shape = RoundedCornerShape(PicTagTokens.radiusLarge),
                                    color = MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.88f),
                                    border = BorderStroke(1.dp, prismaticBorderBrush(0.65f)),
                                ) {
                                    Column(
                                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 28.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(52.dp)
                                                .clip(CircleShape)
                                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Icon(
                                                Icons.Default.Collections,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(26.dp),
                                            )
                                        }
                                        Spacer(Modifier.height(12.dp))
                                        Text(
                                            "这个收藏夹还是空的",
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.Bold,
                                        )
                                        Text(
                                            "可以直接从图库全部图片与视频中选择导入",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            textAlign = TextAlign.Center,
                                            modifier = Modifier.padding(top = 6.dp),
                                        )
                                        Spacer(Modifier.height(18.dp))
                                        PrismaticActionButton(
                                            text = "＋ 从图库选择导入",
                                            activeOrbit = isActivePage,
                                            onClick = { pickerTargetAlbum = album },
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                    }
                                }
                            }
                        } else {
                            val dense = effectiveGridColumns >= 3
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth(),
                            ) {
                                when (effectiveAlbumLayout) {
                                    "staggered" -> {
                                        LazyVerticalStaggeredGrid(
                                            columns = StaggeredGridCells.Fixed(effectiveGridColumns.coerceIn(2, 4)),
                                            state = detailStaggeredState,
                                            contentPadding = PaddingValues(
                                                start = if (dense) 10.dp else 14.dp,
                                                top = 8.dp,
                                                end = if (dense) 10.dp else 14.dp,
                                                bottom = if (albumSelectionMode) albumActionBarHeight + 18.dp else bottomNavSpace,
                                            ),
                                            horizontalArrangement = Arrangement.spacedBy(if (dense) 6.dp else 12.dp),
                                            verticalItemSpacing = if (dense) 6.dp else 12.dp,
                                            modifier = Modifier
                                                .align(Alignment.TopCenter)
                                                .widthIn(max = PicTagTokens.contentMaxWidth)
                                                .fillMaxSize(),
                                        ) {
                                            staggeredItemsIndexed(albumItems, key = { _, item -> item.id }) { index, item ->
                                                MediaCard(
                                                    item = item,
                                                    viewModel = viewModel,
                                                    selectionMode = albumSelectionMode,
                                                    selected = item.id in albumSelectedIds,
                                                    onClick = {
                                                        if (albumSelectionMode) {
                                                            toggleAlbumSelection(item.id)
                                                        } else {
                                                            onOpenAlbum(album, albumItems, index)
                                                        }
                                                    },
                                                    onLongClick = {
                                                        startAlbumSelection(item.id)
                                                        pendingSingleItem = item
                                                    },
                                                    onToggleFavorite = { onToggleFavorite(item.id) },
                                                    compactTile = dense,
                                                    masonryMode = true,
                                                )
                                            }
                                        }
                                        FastSideScrollbar(
                                            state = detailStaggeredState,
                                            totalCount = albumItems.size,
                                            headerCount = 0,
                                            bottomPadding = if (albumSelectionMode) albumActionBarHeight + 18.dp else bottomNavSpace,
                                            modifier = Modifier.align(Alignment.CenterEnd),
                                        )
                                    }
                                    "list" -> {
                                        LazyColumn(
                                            state = detailListState,
                                            contentPadding = PaddingValues(
                                                start = 16.dp,
                                                top = 8.dp,
                                                end = 16.dp,
                                                bottom = if (albumSelectionMode) albumActionBarHeight + 18.dp else bottomNavSpace,
                                            ),
                                            verticalArrangement = Arrangement.spacedBy(10.dp),
                                            modifier = Modifier
                                                .align(Alignment.TopCenter)
                                                .widthIn(max = PicTagTokens.contentMaxWidth)
                                                .fillMaxSize(),
                                        ) {
                                            lazyListItemsIndexed(albumItems, key = { _, item -> item.id }) { index, item ->
                                                MediaRow(
                                                    item = item,
                                                    viewModel = viewModel,
                                                    selectionMode = albumSelectionMode,
                                                    selected = item.id in albumSelectedIds,
                                                    onClick = {
                                                        if (albumSelectionMode) {
                                                            toggleAlbumSelection(item.id)
                                                        } else {
                                                            onOpenAlbum(album, albumItems, index)
                                                        }
                                                    },
                                                    onLongClick = {
                                                        startAlbumSelection(item.id)
                                                        pendingSingleItem = item
                                                    },
                                                    onToggleFavorite = { onToggleFavorite(item.id) },
                                                )
                                            }
                                        }
                                        FastSideScrollbar(
                                            state = detailListState,
                                            totalCount = albumItems.size,
                                            headerCount = 0,
                                            bottomPadding = if (albumSelectionMode) albumActionBarHeight + 18.dp else bottomNavSpace,
                                            modifier = Modifier.align(Alignment.CenterEnd),
                                        )
                                    }
                                    else -> {
                                        LazyVerticalGrid(
                                            columns = GridCells.Fixed(effectiveGridColumns.coerceIn(2, 4)),
                                            state = detailGridState,
                                            contentPadding = PaddingValues(
                                                start = if (dense) 10.dp else 14.dp,
                                                top = 8.dp,
                                                end = if (dense) 10.dp else 14.dp,
                                                bottom = if (albumSelectionMode) albumActionBarHeight + 18.dp else bottomNavSpace,
                                            ),
                                            horizontalArrangement = Arrangement.spacedBy(if (dense) 6.dp else 12.dp),
                                            verticalArrangement = Arrangement.spacedBy(if (dense) 6.dp else 12.dp),
                                            modifier = Modifier
                                                .align(Alignment.TopCenter)
                                                .widthIn(max = PicTagTokens.contentMaxWidth)
                                                .fillMaxSize(),
                                        ) {
                                            itemsIndexed(albumItems, key = { _, item -> item.id }) { index, item ->
                                                MediaCard(
                                                    item = item,
                                                    viewModel = viewModel,
                                                    selectionMode = albumSelectionMode,
                                                    selected = item.id in albumSelectedIds,
                                                    onClick = {
                                                        if (albumSelectionMode) {
                                                            toggleAlbumSelection(item.id)
                                                        } else {
                                                            onOpenAlbum(album, albumItems, index)
                                                        }
                                                    },
                                                    onLongClick = {
                                                        startAlbumSelection(item.id)
                                                        pendingSingleItem = item
                                                    },
                                                    onToggleFavorite = { onToggleFavorite(item.id) },
                                                    compactTile = dense,
                                                )
                                            }
                                        }
                                        FastSideScrollbar(
                                            state = detailGridState,
                                            totalCount = albumItems.size,
                                            headerCount = 0,
                                            bottomPadding = if (albumSelectionMode) albumActionBarHeight + 18.dp else bottomNavSpace,
                                            modifier = Modifier.align(Alignment.CenterEnd),
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (albumSelectionMode) {
                        SelectionBar(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .onSizeChanged { albumActionBarHeight = with(density) { it.height.toDp() } },
                            danger = {
                                // P1 #11：移出相册与移入回收站并列，文案明确区分。
                                SelectionAction(
                                    Icons.AutoMirrored.Filled.DriveFileMove,
                                    "移出相册",
                                    enabled = albumSelectedIds.isNotEmpty(),
                                ) {
                                    pendingRemoveBatchAlbum = album
                                }
                                SelectionAction(
                                    Icons.Default.Delete,
                                    "移入回收站",
                                    tint = MaterialTheme.colorScheme.error,
                                    enabled = albumSelectedIds.isNotEmpty(),
                                ) {
                                    pendingTrashBatchAlbum = album
                                }
                            },
                        ) {
                            if (albumSelectedIds.size == 1) {
                                SelectionAction(Icons.Default.Image, "设为封面") {
                                    val coverId = albumSelectedIds.first()
                                    viewModel.setAlbumCover(album.id, coverId)
                                    Toast.makeText(context, "已设为收藏夹封面", Toast.LENGTH_SHORT).show()
                                    clearAlbumSelection()
                                }
                            }
                            SelectionAction(
                                Icons.AutoMirrored.Filled.DriveFileMove,
                                "导入他夹",
                                enabled = albumSelectedIds.isNotEmpty(),
                            ) {
                                transferNewAlbumName = ""
                                transferMoveMode = false
                                transferSourceAlbum = album
                            }
                            SelectionAction(
                                Icons.Default.DriveFileRenameOutline,
                                "重命名",
                                enabled = albumSelectedIds.isNotEmpty(),
                            ) {
                                val selectedItems = albumItems.filter { it.id in albumSelectedIds }
                                if (selectedItems.size == 1) {
                                    renameAlbumSingleTarget = selectedItems.first()
                                } else if (selectedItems.size > 1) {
                                    renameAlbumBatchTargets = album to selectedItems
                                }
                            }
                            SelectionAction(
                                Icons.Default.Upload,
                                "导出",
                                enabled = albumSelectedIds.isNotEmpty(),
                            ) {
                                pendingExportAlbumIds = albumSelectedIds.toList()
                                PickerGuard.active = true
                                exportAlbumTreeLauncher.launch(null)
                            }
                        }
                    }
                }
            }

            is OpenCollectionRef.Smart -> {
                val smart = smartAlbums.firstOrNull { it.id == target.id }
                if (smart == null) {
                    openRef = null
                    return@AnimatedContent
                }
                val pagedFlow = remember(smart.id, smart.filter) {
                    viewModel.pagedForFilter(smart.filter)
                }
                val pagedSmartItems = pagedFlow.collectAsLazyPagingItems()
                val liveCount by remember(smart.id, smart.filter) {
                    viewModel.observeSmartAlbumCount(smart.filter)
                }.collectAsStateWithLifecycle(initialValue = 0)

                Column(modifier = Modifier.fillMaxSize()) {
                    DetailGlassTopBar(
                        title = "✦ ${smart.name}",
                        subtitle = "$liveCount 项自动匹配 · ${smart.filter.summaryText()}",
                        onBack = { openRef = null },
                        onRename = {
                            renameText = smart.name
                            pendingRenameSmart = smart
                        },
                        extraActions = {
                            IconButton(onClick = { showDetailDisplaySheet = true }) {
                                Icon(
                                    Icons.Default.Tune,
                                    contentDescription = "排版与每行栏数",
                                )
                            }
                        },
                    )
                    if (liveCount == 0 && pagedSmartItems.itemCount == 0) {
                        EmptyDetailHint(
                            text = "当前暂无作品命中此智能规则\n新导入并自动打标的作品命中后会自动归入此处",
                            isActivePage = isActivePage,
                            bottomNavSpace = bottomNavSpace,
                        )
                    } else {
                        val dense = gridColumns >= 3
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                        ) {
                            when (albumLayout) {
                                "staggered" -> {
                                    LazyVerticalStaggeredGrid(
                                        columns = StaggeredGridCells.Fixed(gridColumns.coerceIn(2, 4)),
                                        state = detailStaggeredState,
                                        contentPadding = PaddingValues(
                                            start = if (dense) 10.dp else 14.dp,
                                            top = 8.dp,
                                            end = if (dense) 10.dp else 14.dp,
                                            bottom = bottomNavSpace,
                                        ),
                                        horizontalArrangement = Arrangement.spacedBy(if (dense) 6.dp else 12.dp),
                                        verticalItemSpacing = if (dense) 6.dp else 12.dp,
                                        modifier = Modifier
                                            .align(Alignment.TopCenter)
                                            .widthIn(max = PicTagTokens.contentMaxWidth)
                                            .fillMaxSize(),
                                    ) {
                                        items(
                                            count = pagedSmartItems.itemCount,
                                            key = pagedSmartItems.itemKey { it.id },
                                            contentType = pagedSmartItems.itemContentType { it.type },
                                        ) { index ->
                                            val item = pagedSmartItems[index]
                                            if (item == null) {
                                                ThumbShimmerPlaceholder(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .aspectRatio(0.75f)
                                                        .clip(RoundedCornerShape(10.dp)),
                                                )
                                            } else {
                                                MediaCard(
                                                    item = item,
                                                    viewModel = viewModel,
                                                    selectionMode = false,
                                                    selected = false,
                                                    onClick = { onOpenFiltered(smart.filter, item.id) },
                                                    onLongClick = {},
                                                    onToggleFavorite = { onToggleFavorite(item.id) },
                                                    compactTile = dense,
                                                    masonryMode = true,
                                                )
                                            }
                                        }
                                    }
                                    FastSideScrollbar(
                                        state = detailStaggeredState,
                                        totalCount = pagedSmartItems.itemCount,
                                        headerCount = 0,
                                        bottomPadding = bottomNavSpace,
                                        modifier = Modifier.align(Alignment.CenterEnd),
                                    )
                                }
                                "list" -> {
                                    LazyColumn(
                                        state = detailListState,
                                        contentPadding = PaddingValues(
                                            start = 16.dp,
                                            top = 8.dp,
                                            end = 16.dp,
                                            bottom = bottomNavSpace,
                                        ),
                                        verticalArrangement = Arrangement.spacedBy(10.dp),
                                        modifier = Modifier
                                            .align(Alignment.TopCenter)
                                            .widthIn(max = PicTagTokens.contentMaxWidth)
                                            .fillMaxSize(),
                                    ) {
                                        items(
                                            count = pagedSmartItems.itemCount,
                                            key = pagedSmartItems.itemKey { it.id },
                                            contentType = pagedSmartItems.itemContentType { it.type },
                                        ) { index ->
                                            val item = pagedSmartItems[index]
                                            if (item == null) {
                                                ThumbShimmerPlaceholder(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .height(74.dp)
                                                        .clip(RoundedCornerShape(14.dp)),
                                                )
                                            } else {
                                                MediaRow(
                                                    item = item,
                                                    viewModel = viewModel,
                                                    selectionMode = false,
                                                    selected = false,
                                                    onClick = { onOpenFiltered(smart.filter, item.id) },
                                                    onLongClick = {},
                                                    onToggleFavorite = { onToggleFavorite(item.id) },
                                                )
                                            }
                                        }
                                    }
                                    FastSideScrollbar(
                                        state = detailListState,
                                        totalCount = pagedSmartItems.itemCount,
                                        headerCount = 0,
                                        bottomPadding = bottomNavSpace,
                                        modifier = Modifier.align(Alignment.CenterEnd),
                                    )
                                }
                                else -> {
                                    LazyVerticalGrid(
                                        columns = GridCells.Fixed(gridColumns.coerceIn(2, 4)),
                                        state = detailGridState,
                                        contentPadding = PaddingValues(
                                            start = if (dense) 10.dp else 14.dp,
                                            top = 8.dp,
                                            end = if (dense) 10.dp else 14.dp,
                                            bottom = bottomNavSpace,
                                        ),
                                        horizontalArrangement = Arrangement.spacedBy(if (dense) 6.dp else 12.dp),
                                        verticalArrangement = Arrangement.spacedBy(if (dense) 6.dp else 12.dp),
                                        modifier = Modifier
                                            .align(Alignment.TopCenter)
                                            .widthIn(max = PicTagTokens.contentMaxWidth)
                                            .fillMaxSize(),
                                    ) {
                                        items(
                                            count = pagedSmartItems.itemCount,
                                            key = pagedSmartItems.itemKey { it.id },
                                            contentType = pagedSmartItems.itemContentType { it.type },
                                        ) { index ->
                                            val item = pagedSmartItems[index]
                                            if (item == null) {
                                                ThumbShimmerPlaceholder(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .aspectRatio(if (dense) 1f else 0.78f)
                                                        .clip(RoundedCornerShape(10.dp)),
                                                )
                                            } else {
                                                MediaCard(
                                                    item = item,
                                                    viewModel = viewModel,
                                                    selectionMode = false,
                                                    selected = false,
                                                    onClick = { onOpenFiltered(smart.filter, item.id) },
                                                    onLongClick = {},
                                                    onToggleFavorite = { onToggleFavorite(item.id) },
                                                    compactTile = dense,
                                                )
                                            }
                                        }
                                    }
                                    FastSideScrollbar(
                                        state = detailGridState,
                                        totalCount = pagedSmartItems.itemCount,
                                        headerCount = 0,
                                        bottomPadding = bottomNavSpace,
                                        modifier = Modifier.align(Alignment.CenterEnd),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            null -> {
                val mainGridTotal by remember {
                    derivedStateOf { albumGridState.layoutInfo.totalItemsCount }
                }
                val mainLayoutBadge = if (effectiveAlbumsMainLayout == "list") {
                    "列表视图"
                } else {
                    "方格 · $effectiveAlbumsMainCols 栏"
                }
                Box(modifier = Modifier.fillMaxSize()) {
                    Column(modifier = Modifier.fillMaxSize()) {
                        AntigravityMasthead(
                            overline = "PICTAG",
                            title = "相册",
                            editorialSubtitle = "智能合集与精选收藏夹",
                            badgeText = "${albums.size + smartAlbums.size} 组",
                            activeParticles = isActivePage,
                            parallaxPxProvider = { smoothParallax.cumulativePixels },
                        )

                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                        ) {
                        LazyVerticalGrid(
                            columns = GridCells.Fixed(effectiveAlbumsMainCols),
                            state = albumGridState,
                            contentPadding = PaddingValues(
                                start = if (effectiveAlbumsMainCols >= 3) 12.dp else 16.dp,
                                top = 6.dp,
                                end = if (effectiveAlbumsMainCols >= 3) 12.dp else 16.dp,
                                bottom = bottomNavSpace + 76.dp,
                            ),
                            horizontalArrangement = Arrangement.spacedBy(if (effectiveAlbumsMainCols >= 3) 8.dp else 12.dp),
                            verticalArrangement = Arrangement.spacedBy(if (effectiveAlbumsMainCols >= 3) 12.dp else 16.dp),
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .widthIn(max = PicTagTokens.contentMaxWidth)
                                .fillMaxSize()
                                .nestedScroll(smoothParallax.connection),
                        ) {
                            // P1 #8：相册名搜索 + 排版/栏数面板入口 + 排序模式
                            item(key = "album_tools", span = { GridItemSpan(maxLineSpan) }) {
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    OutlinedTextField(
                                        value = albumQuery,
                                        onValueChange = { albumQuery = it },
                                        singleLine = true,
                                        placeholder = { Text("搜索相册名（支持拼音）") },
                                        leadingIcon = {
                                            Icon(Icons.Default.Search, contentDescription = null)
                                        },
                                        trailingIcon = {
                                            if (albumQuery.isNotEmpty()) {
                                                IconButton(onClick = { albumQuery = "" }) {
                                                    Icon(Icons.Default.Close, contentDescription = "清空搜索")
                                                }
                                            }
                                        },
                                        colors = OutlinedTextFieldDefaults.colors(),
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Surface(
                                            onClick = { showAlbumsMainDisplaySheet = true },
                                            shape = CircleShape,
                                            color = MaterialTheme.colorScheme.surfaceContainer,
                                            border = BorderStroke(1.dp, accentBorderBrush(0.65f)),
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                                            ) {
                                                Icon(
                                                    Icons.Default.Tune,
                                                    contentDescription = "相册排版与栏数",
                                                    tint = MaterialTheme.colorScheme.primary,
                                                    modifier = Modifier.size(15.dp),
                                                )
                                                Text(
                                                    mainLayoutBadge,
                                                    style = PicTagType.condensedPill,
                                                )
                                            }
                                        }
                                        Surface(
                                            onClick = {
                                                val wasReordering = reorderMode
                                                reorderMode = !wasReordering
                                                if (wasReordering) {
                                                    if (draftedOrder.isNotEmpty()) onAlbumOrderIdsChange(draftedOrder)
                                                    draftedOrder = emptyList()
                                                } else {
                                                    draftedOrder = visibleAlbums.map { it.id }
                                                }
                                                Toast.makeText(
                                                    context,
                                                    if (reorderMode) "拖动文件夹右侧拖柄调整顺序" else "排序已保存",
                                                    Toast.LENGTH_SHORT,
                                                ).show()
                                            },
                                            shape = CircleShape,
                                            color = if (reorderMode) {
                                                MaterialTheme.colorScheme.primaryContainer
                                            } else {
                                                MaterialTheme.colorScheme.surfaceContainer
                                            },
                                            border = BorderStroke(1.dp, accentBorderBrush(0.65f)),
                                        ) {
                                            Text(
                                                if (reorderMode) "完成排序" else "自定义排序",
                                                style = PicTagType.condensedPill,
                                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                            )
                                        }
                                    }
                                }
                            }
                            item(key = "library_shortcuts", span = { GridItemSpan(maxLineSpan) }) {
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(PicTagTokens.s),
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(PicTagTokens.m),
                                    ) {
                                        LibraryShortcutTile(
                                            icon = Icons.Default.AutoAwesome,
                                            iconTint = Color.White,
                                            orbBrush = Brush.linearGradient(
                                                listOf(accents.particleBlue, accents.particleCyan),
                                            ),
                                            title = "视觉查重清理",
                                            subtitle = "SHA256 · 相似图",
                                            onClick = onOpenDuplicateScan,
                                            modifier = Modifier.weight(1f),
                                        )
                                        LibraryShortcutTile(
                                            icon = Icons.Default.Delete,
                                            iconTint = Color.White,
                                            orbBrush = Brush.linearGradient(
                                                listOf(accents.particleViolet, accents.particleCoral),
                                            ),
                                            title = "回收站",
                                            subtitle = if (trashCount == 0) "空间洁净" else "$trashCount 项待清理",
                                            onClick = onOpenTrash,
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                    LibraryShortcutTile(
                                        icon = Icons.Default.CollectionsBookmark,
                                        iconTint = Color.White,
                                        orbBrush = Brush.linearGradient(
                                            listOf(accents.particleCyan, accents.particleAmber),
                                        ),
                                        title = "套图 · 差分智能归档",
                                        subtitle = if (seriesCandidateCount > 0) {
                                            "发现 $seriesCandidateCount 组散落漫画/套图/差分 · 点此建夹"
                                        } else {
                                            "自动识别连载页码、同图微调差分与连续分镜"
                                        },
                                        onClick = onOpenSeriesOrganizer,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                            }

                            // Section 1: Smart Dynamic Collections
                            item(key = "smart_albums_header", span = { GridItemSpan(maxLineSpan) }) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 4.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .weight(1f)
                                            .padding(end = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        AccentBar()
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                "✦ 智能动态合集",
                                                style = MaterialTheme.typography.titleMedium,
                                            )
                                            Text(
                                                "新导入打标命中的作品自动归入 · 图库筛选条也可一键保存",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                    Surface(
                                        onClick = { showQuickSmartDialog = true },
                                        shape = CircleShape,
                                        color = MaterialTheme.colorScheme.secondaryContainer,
                                        border = BorderStroke(1.dp, accentBorderBrush(0.65f)),
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            Icon(
                                                Icons.Default.Add,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                                modifier = Modifier.size(15.dp),
                                            )
                                            Text(
                                                "模板",
                                                style = PicTagType.condensedPill,
                                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                                maxLines = 1,
                                                softWrap = false,
                                            )
                                        }
                                    }
                                }
                            }

                            if (smartAlbums.isEmpty()) {
                                item(key = "smart_empty", span = { GridItemSpan(maxLineSpan) }) {
                                    val quickPresets = listOf(
                                        "待补标 (<2)" to MediaFilterState(tagCountMode = "sparse"),
                                        "无标签作品" to MediaFilterState(tagCountMode = "untagged"),
                                        "全部视频" to MediaFilterState(mediaKind = "video"),
                                        "常规非 R18" to MediaFilterState(r18 = "no"),
                                        "R18 馆藏" to MediaFilterState(r18 = "yes"),
                                    )
                                    Surface(
                                        onClick = { showQuickSmartDialog = true },
                                        shape = RoundedCornerShape(PicTagTokens.radiusMedium),
                                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                                        border = BorderStroke(1.dp, prismaticBorderBrush(0.55f)),
                                    ) {
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(vertical = 14.dp),
                                            verticalArrangement = Arrangement.spacedBy(10.dp),
                                        ) {
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(horizontal = 16.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                            ) {
                                                Icon(
                                                    Icons.Default.AutoAwesome,
                                                    contentDescription = null,
                                                    tint = MaterialTheme.colorScheme.primary,
                                                )
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text(
                                                        "创建你的第一个智能动态合集",
                                                        style = MaterialTheme.typography.titleSmall,
                                                    )
                                                    Text(
                                                        "点下方胶囊一键生成，或在图库组合筛选后点「存为智能合集」。",
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    )
                                                }
                                            }
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .horizontalScroll(rememberScrollState())
                                                    .padding(horizontal = 16.dp),
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            ) {
                                                quickPresets.forEach { (presetLabel, filter) ->
                                                    Surface(
                                                        onClick = { onCreateSmart(presetLabel, filter) },
                                                        shape = CircleShape,
                                                        color = MaterialTheme.colorScheme.surfaceContainer,
                                                        border = BorderStroke(1.dp, accentBorderBrush(0.65f)),
                                                    ) {
                                                        Text(
                                                            "✦ $presetLabel",
                                                            style = PicTagType.condensedPill,
                                                            color = MaterialTheme.colorScheme.onSurface,
                                                            maxLines = 1,
                                                            softWrap = false,
                                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            } else {
                                items(smartAlbums, key = { "smart_${it.id}" }) { smart ->
                                    SmartAlbumCard(
                                        smart = smart,
                                        viewModel = viewModel,
                                        onClick = { openRef = OpenCollectionRef.Smart(smart.id) },
                                        onRename = {
                                            renameText = smart.name
                                            pendingRenameSmart = smart
                                        },
                                        onDelete = { pendingDeleteSmart = smart },
                                    )
                                }
                            }

                            // Section 2: Manual Stacked-Deck Collections
                            item(key = "albums_title", span = { GridItemSpan(maxLineSpan) }) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 6.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        AccentBar()
                                        Text(
                                            "我的收藏夹",
                                            style = MaterialTheme.typography.titleMedium,
                                        )
                                    }
                                    Surface(
                                        onClick = { showAlbumsMainDisplaySheet = true },
                                        shape = CircleShape,
                                        color = MaterialTheme.colorScheme.surfaceContainer,
                                        border = BorderStroke(1.dp, accentBorderBrush(0.65f)),
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            Icon(
                                                Icons.Default.Tune,
                                                contentDescription = "调整收藏夹排版与栏数",
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(14.dp),
                                            )
                                            Text(
                                                if (effectiveAlbumsMainLayout == "list") "列表" else "排版 · $effectiveAlbumsMainCols 栏",
                                                style = PicTagType.condensedPill,
                                                maxLines = 1,
                                                softWrap = false,
                                            )
                                        }
                                    }
                                }
                            }

                            if (albums.isEmpty()) {
                                item(key = "albums_empty", span = { GridItemSpan(maxLineSpan) }) {
                                    Surface(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 8.dp),
                                        shape = RoundedCornerShape(PicTagTokens.radiusLarge),
                                        color = MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.78f),
                                        border = BorderStroke(1.dp, accentBorderBrush(0.55f)),
                                    ) {
                                        Column(
                                            modifier = Modifier.padding(24.dp),
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                        ) {
                                            Icon(
                                                Icons.Default.Collections,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(32.dp),
                                            )
                                            Text(
                                                "还没有手动收藏夹",
                                                style = MaterialTheme.typography.titleMedium,
                                                fontWeight = FontWeight.Bold,
                                                modifier = Modifier.padding(top = 10.dp),
                                            )
                                            Text(
                                                "点右下角流光「新建收藏夹」，自由收纳精选作品。",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                textAlign = TextAlign.Center,
                                                modifier = Modifier.padding(top = 4.dp),
                                            )
                                        }
                                    }
                                }
                            }
                            items(visibleAlbums, key = { "album_${it.id}" }) { album ->
                                val customCover = album.coverMediaId?.let { itemsById[it] }
                                val coverList = if (customCover != null) {
                                    listOf(customCover)
                                } else {
                                    album.itemIds.asSequence().mapNotNull { itemsById[it] }.take(4).toList()
                                }
                                val isDragging = draggingAlbumId == album.id
                                Box(
                                    modifier = Modifier
                                        .graphicsLayer {
                                            if (isDragging) {
                                                translationX = dragOffset.x
                                                translationY = dragOffset.y
                                                scaleX = 1.06f
                                                scaleY = 1.06f
                                                shadowElevation = 18f
                                            }
                                        },
                                ) {
                                    val cardDragHandle: (@Composable () -> Unit)? = if (reorderMode) {
                                        {
                                            IconButton(
                                                onClick = {},
                                                modifier = Modifier
                                                    .size(34.dp)
                                                    .pointerInput(album.id) {
                                                        detectDragGestures(
                                                            onDragStart = {
                                                                draggingAlbumId = album.id
                                                                dragOffset = Offset.Zero
                                                                draftedOrder = visibleAlbums.map { it.id }
                                                            },
                                                            onDrag = { change, amount ->
                                                                change.consume()
                                                                dragOffset += amount
                                                                val cell = albumGridState.layoutInfo.visibleItemsInfo
                                                                    .firstOrNull { it.key.toString().startsWith("album_") }
                                                                val cw = cell?.size?.width?.toFloat() ?: with(density) { 160.dp.toPx() }
                                                                val ch = cell?.size?.height?.toFloat() ?: with(density) { 190.dp.toPx() }
                                                                val columns = effectiveAlbumsMainCols.coerceAtLeast(1)
                                                                val shift = (dragOffset.y / ch).roundToInt() * columns +
                                                                    (dragOffset.x / cw).roundToInt()
                                                                val current = draftedOrder.indexOf(album.id).coerceAtLeast(0)
                                                                val target = (current + shift).coerceIn(0, draftedOrder.lastIndex)
                                                                if (target != current) {
                                                                    draftedOrder = draftedOrder.toMutableList().apply {
                                                                        remove(album.id)
                                                                        add(target, album.id)
                                                                    }
                                                                    dragOffset = Offset.Zero
                                                                }
                                                            },
                                                            onDragEnd = {
                                                                draggingAlbumId = null
                                                                dragOffset = Offset.Zero
                                                            },
                                                            onDragCancel = {
                                                                draggingAlbumId = null
                                                                dragOffset = Offset.Zero
                                                            },
                                                        )
                                                    },
                                            ) {
                                                Icon(
                                                    Icons.Default.DragHandle,
                                                    contentDescription = "拖动排序",
                                                    modifier = Modifier.size(18.dp),
                                                )
                                            }
                                        }
                                    } else {
                                        null
                                    }
                                    if (effectiveAlbumsMainLayout == "list") {
                                        AlbumListRow(
                                            album = album,
                                            covers = coverList,
                                            viewModel = viewModel,
                                            onClick = {
                                                if (!reorderMode) openRef = OpenCollectionRef.Regular(album.id)
                                            },
                                            onRename = {
                                                renameText = album.name
                                                pendingRenameAlbum = album
                                            },
                                            onDelete = { pendingDeleteAlbum = album },
                                            dragHandle = cardDragHandle,
                                        )
                                    } else {
                                        AlbumCard(
                                            album = album,
                                            covers = coverList,
                                            viewModel = viewModel,
                                            compact = effectiveAlbumsMainCols >= 3,
                                            onClick = {
                                                if (!reorderMode) openRef = OpenCollectionRef.Regular(album.id)
                                            },
                                            onRename = {
                                                renameText = album.name
                                                pendingRenameAlbum = album
                                            },
                                            onDelete = { pendingDeleteAlbum = album },
                                            dragHandle = cardDragHandle,
                                        )
                                    }
                                }
                            }
                        }
                        // P1 #13：放在列表容器 Box 内，确保从 Masthead 下方右侧对齐，不再落到左上角。
                        FastSideScrollbar(
                            state = albumGridState,
                            totalCount = mainGridTotal,
                            headerCount = 0,
                            minItemCount = 6,
                            topPadding = 8.dp,
                            bottomPadding = bottomNavSpace + 76.dp,
                            modifier = Modifier.align(Alignment.CenterEnd),
                        )
                        }
                    }
                    AntigravityLiftoffFab(
                        icon = Icons.Default.Add,
                        text = "新建收藏夹",
                        expanded = albumGridState.firstVisibleItemIndex == 0,
                        activeOrbit = isActivePage,
                        onClick = { showCreate = true },
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(end = 18.dp)
                            .offset { IntOffset(0, -fabBottomProvider().roundToPx()) },
                    )
                }
            }
        }
        }
        val activePickerAlbum = pickerTargetAlbum?.let { target ->
            albums.firstOrNull { it.id == target.id } ?: target
        }
        AnimatedVisibility(
            visible = activePickerAlbum != null,
            enter = fadeIn(tween(160, easing = FastOutSlowInEasing)) +
                slideInVertically(tween(200, easing = FastOutSlowInEasing)) { it / 16 },
            exit = fadeOut(tween(120, easing = FastOutSlowInEasing)) +
                slideOutVertically(tween(140, easing = FastOutSlowInEasing)) { it / 20 },
        ) {
            if (activePickerAlbum != null) {
                AlbumMediaPickerOverlay(
                    album = activePickerAlbum,
                    viewModel = viewModel,
                    gridColumns = gridColumns,
                    onDismiss = { pickerTargetAlbum = null },
                )
            }
        }
    }

    if (showAlbumsMainDisplaySheet) {
        AlbumsMainDisplaySheet(
            layout = effectiveAlbumsMainLayout,
            gridColumns = albumsGridColumns.coerceIn(2, 4),
            onLayoutChange = { next ->
                onAlbumsMainLayoutChange(next)
                if (next == "grid" && albumsGridColumns < 2) {
                    onAlbumsGridColumnsChange(2)
                }
            },
            onGridColumnsChange = { cols ->
                onAlbumsMainLayoutChange("grid")
                onAlbumsGridColumnsChange(cols)
            },
            onDismiss = { showAlbumsMainDisplaySheet = false },
        )
    }

    if (showDetailDisplaySheet && openRegular != null) {
        DisplayOptionsSheet(
            layout = effectiveAlbumLayout,
            onLayoutChange = { mode -> onAlbumLayoutModeChange(openRegular.id, mode) },
            gridColumns = effectiveGridColumns.coerceIn(2, 4),
            onGridColumnsChange = { cols -> onAlbumColumnsChange(openRegular.id, cols) },
            sortBy = null,
            sortAsc = false,
            onSortChange = null,
            onDismiss = { showDetailDisplaySheet = false },
        )
    } else if (showDetailDisplaySheet && openSmart != null) {
        DisplayOptionsSheet(
            layout = albumLayout,
            onLayoutChange = onAlbumLayoutChange,
            gridColumns = gridColumns.coerceIn(2, 4),
            onGridColumnsChange = onGridColumnsChange,
            sortBy = null,
            sortAsc = false,
            onSortChange = null,
            onDismiss = { showDetailDisplaySheet = false },
        )
    }

    if (showQuickSmartDialog) {
        val presets = listOf(
            "待补标作品 (<2个标签)" to MediaFilterState(tagCountMode = "sparse"),
            "无标签作品" to MediaFilterState(tagCountMode = "untagged"),
            "全部动态视频" to MediaFilterState(mediaKind = "video"),
            "常规非 R18 馆藏" to MediaFilterState(r18 = "no"),
            "R18 专属馆藏" to MediaFilterState(r18 = "yes"),
        )
        ModalBottomSheet(
            onDismissRequest = { showQuickSmartDialog = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .nestedScroll(rememberConsumeSheetNestedScroll())
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    "智能合集模板",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    "选择一个常用规则一键生成（如需自定义多标签 AND/OR/NOT 组合，可在图库设好筛选后点「存为智能合集」）：",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                presets.forEach { (presetTitle, filter) ->
                    Surface(
                        onClick = {
                            onCreateSmart(presetTitle, filter)
                            showQuickSmartDialog = false
                        },
                        shape = RoundedCornerShape(PicTagTokens.radiusSmall),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        border = BorderStroke(1.dp, accentBorderBrush(0.6f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                            Text(presetTitle, style = MaterialTheme.typography.titleSmall)
                            Text(
                                filter.summaryText(),
                                style = PicTagType.monoNumber.copy(fontSize = 11.sp),
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
            }
        }
    }

    transferSourceAlbum?.let { srcAlbum ->
        val selectedList = albumSelectedIds.toList()
        val otherAlbums = albums.filter { it.id != srcAlbum.id }
        val trimmedNew = transferNewAlbumName.trim()
        val canCreateAndTransfer = trimmedNew.isNotEmpty() && selectedList.isNotEmpty()
        AlertDialog(
            onDismissRequest = { transferSourceAlbum = null },
            title = { Text("导入已选 ${selectedList.size} 项到其他收藏夹") },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilterChip(
                            selected = !transferMoveMode,
                            onClick = { transferMoveMode = false },
                            label = { Text("复制到他夹") },
                        )
                        FilterChip(
                            selected = transferMoveMode,
                            onClick = { transferMoveMode = true },
                            label = { Text("移动到他夹") },
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = transferNewAlbumName,
                            onValueChange = { transferNewAlbumName = it.take(40) },
                            placeholder = { Text("或直接新建收藏夹…") },
                            singleLine = true,
                            shape = RoundedCornerShape(PicTagTokens.radiusSmall),
                            modifier = Modifier.weight(1f),
                        )
                        Button(
                            enabled = canCreateAndTransfer,
                            onClick = {
                                val removeSrc = transferMoveMode
                                transferSourceAlbum = null
                                viewModel.createAlbumWithItems(trimmedNew, selectedList) { createdId ->
                                    if (createdId != null && removeSrc) {
                                        viewModel.removeItemsFromAlbum(srcAlbum.id, selectedList)
                                    }
                                    scope.launch(Dispatchers.Main) {
                                        Toast.makeText(
                                            context,
                                            if (removeSrc) {
                                                "已移动 ${selectedList.size} 项到新建收藏夹「$trimmedNew」"
                                            } else {
                                                "已复制 ${selectedList.size} 项到新建收藏夹「$trimmedNew」"
                                            },
                                            Toast.LENGTH_SHORT,
                                        ).show()
                                        clearAlbumSelection()
                                    }
                                }
                            },
                        ) { Text("新建") }
                    }
                    if (otherAlbums.isEmpty()) {
                        Text(
                            "暂无其他收藏夹，可在上方直接输入名称新建并导入。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f, fill = false)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            otherAlbums.forEach { target ->
                                Surface(
                                    onClick = {
                                        val removeSrc = transferMoveMode
                                        transferSourceAlbum = null
                                        viewModel.transferAlbumItems(
                                            sourceAlbumId = srcAlbum.id,
                                            targetAlbumId = target.id,
                                            ids = selectedList,
                                            removeFromSource = removeSrc,
                                        ) { count ->
                                            Toast.makeText(
                                                context,
                                                if (removeSrc) {
                                                    "已移动 $count 项到「${target.name}」"
                                                } else {
                                                    "已复制 $count 项到「${target.name}」"
                                                },
                                                Toast.LENGTH_SHORT,
                                            ).show()
                                            clearAlbumSelection()
                                        }
                                    },
                                    shape = RoundedCornerShape(16.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainer,
                                    border = BorderStroke(
                                        0.8.dp,
                                        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                                    ),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 10.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        // 左侧 56×56 圆角封面（空夹显示默认图标）
                                        AlbumFolderCover(
                                            album = target,
                                            viewModel = viewModel,
                                        )
                                        Spacer(Modifier.width(12.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                target.name,
                                                style = MaterialTheme.typography.bodyLarge,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                "${target.itemIds.size} 张",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                        Icon(
                                            Icons.AutoMirrored.Filled.DriveFileMove,
                                            contentDescription = if (transferMoveMode) "移动到该收藏夹" else "复制到该收藏夹",
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(20.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { transferSourceAlbum = null }) { Text("关闭") }
            },
        )
    }

    if (showCreate) {
        AlertDialog(
            onDismissRequest = { showCreate = false },
            title = { Text("新建收藏夹") },
            text = {
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    label = { Text("名称") },
                    singleLine = true,
                    shape = RoundedCornerShape(PicTagTokens.radiusSmall),
                )
            },
            confirmButton = {
                TextButton(
                    enabled = newName.isNotBlank(),
                    onClick = {
                        if (newName.isNotBlank()) {
                            onCreate(newName.trim())
                            newName = ""
                            showCreate = false
                        }
                    },
                ) { Text("创建") }
            },
            dismissButton = {
                TextButton(onClick = { showCreate = false }) { Text("取消") }
            },
        )
    }

    pendingRenameAlbum?.let { album ->
        val trimmed = renameText.trim()
        val conflict = trimmed.isNotEmpty() && albums.any { it.id != album.id && it.name == trimmed }
        AlertDialog(
            onDismissRequest = { pendingRenameAlbum = null },
            title = { Text("重命名收藏夹") },
            text = {
                Column {
                    OutlinedTextField(
                        value = renameText,
                        onValueChange = { renameText = it.take(48) },
                        label = { Text("新名称") },
                        isError = conflict,
                        singleLine = true,
                        shape = RoundedCornerShape(PicTagTokens.radiusSmall),
                    )
                    if (conflict) {
                        Text(
                            "已有同名收藏夹",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(top = 6.dp),
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = trimmed.isNotEmpty() && !conflict,
                    onClick = {
                        onRename(album, trimmed)
                        pendingRenameAlbum = null
                    },
                ) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { pendingRenameAlbum = null }) { Text("取消") }
            },
        )
    }

    pendingRenameSmart?.let { smart ->
        val trimmed = renameText.trim()
        AlertDialog(
            onDismissRequest = { pendingRenameSmart = null },
            title = { Text("重命名智能合集") },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it.take(40) },
                    label = { Text("新名称") },
                    singleLine = true,
                    shape = RoundedCornerShape(PicTagTokens.radiusSmall),
                )
            },
            confirmButton = {
                TextButton(
                    enabled = trimmed.isNotEmpty(),
                    onClick = {
                        onRenameSmart(smart, trimmed)
                        pendingRenameSmart = null
                    },
                ) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { pendingRenameSmart = null }) { Text("取消") }
            },
        )
    }

    pendingDeleteAlbum?.let { album ->
        AlertDialog(
            onDismissRequest = { pendingDeleteAlbum = null },
            title = { Text("删除收藏夹「${album.name}」？") },
            text = { Text("只删除这个收藏夹，里面的 ${album.itemIds.size} 项图片和视频仍保留在图库中。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (openRegular?.id == album.id) openRef = null
                        onDelete(album)
                        pendingDeleteAlbum = null
                    },
                ) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteAlbum = null }) { Text("取消") }
            },
        )
    }

    pendingDeleteSmart?.let { smart ->
        AlertDialog(
            onDismissRequest = { pendingDeleteSmart = null },
            title = { Text("删除智能合集「${smart.name}」？") },
            text = { Text("只移除这条自动筛选规则，图库中的作品不受任何影响。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (openSmart?.id == smart.id) openRef = null
                        onDeleteSmart(smart)
                        pendingDeleteSmart = null
                    },
                ) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteSmart = null }) { Text("取消") }
            },
        )
    }

    val removeTarget = pendingRemoveItem
    if (removeTarget != null && openRegular != null) {
        AlertDialog(
            onDismissRequest = { pendingRemoveItem = null },
            title = { Text("移出收藏夹？") },
            text = { Text("「${removeTarget.name}」只会从「${openRegular.name}」移出，不会删除文件。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        onRemoveItem(openRegular.id, removeTarget.id)
                        pendingRemoveItem = null
                    },
                ) { Text("移出") }
            },
            dismissButton = {
                TextButton(onClick = { pendingRemoveItem = null }) { Text("取消") }
            },
        )
    }

    pendingRemoveBatchAlbum?.let { album ->
        AlertDialog(
            onDismissRequest = { pendingRemoveBatchAlbum = null },
            title = { Text("从收藏夹移出 ${albumSelectedIds.size} 项？") },
            text = { Text("所选作品仅从「${album.name}」中移出，不会删进回收站，原作品仍保留在图库中。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.removeItemsFromAlbum(album.id, albumSelectedIds.toList())
                        pendingRemoveBatchAlbum = null
                        clearAlbumSelection()
                    },
                ) { Text("移出", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { pendingRemoveBatchAlbum = null }) { Text("取消") }
            },
        )
    }

    // P1 #11：单图菜单 —— 移出相册 / 移入回收站并列。
    pendingSingleItem?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingSingleItem = null },
            title = { Text("「${target.name}」") },
            text = {
                Text(
                    "移出相册：只解除与本文件夹的关联，图库原图保留。" +
                        "移入回收站：软删除，作品进入回收站后可恢复，不会彻底销毁。",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingRemoveItem = target
                    pendingSingleItem = null
                }) { Text("移出相册") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        viewModel.moveToTrash(listOf(target.id))
                        pendingSingleItem = null
                        clearAlbumSelection()
                        Toast.makeText(context, "已移入回收站", Toast.LENGTH_SHORT).show()
                    }) {
                        Text("移入回收站", color = MaterialTheme.colorScheme.error)
                    }
                    TextButton(onClick = { pendingSingleItem = null }) { Text("取消") }
                }
            },
        )
    }

    pendingTrashBatchAlbum?.let { album ->
        AlertDialog(
            onDismissRequest = { pendingTrashBatchAlbum = null },
            title = { Text("移入回收站 ${albumSelectedIds.size} 项？") },
            text = {
                Text(
                    "所选作品会从「${album.name}」消失并进入回收站（软删除，可恢复），不是彻底销毁。",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.moveToTrash(albumSelectedIds.toList())
                    pendingTrashBatchAlbum = null
                    clearAlbumSelection()
                    Toast.makeText(context, "已移入回收站 ${albumSelectedIds.size} 项", Toast.LENGTH_SHORT).show()
                }) { Text("移入回收站", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { pendingTrashBatchAlbum = null }) { Text("取消") }
            },
        )
    }

    renameAlbumSingleTarget?.let { target ->
        SingleRenameDialog(
            currentName = target.name,
            onDismiss = { renameAlbumSingleTarget = null },
            onConfirm = { newStem ->
                viewModel.renameMedia(target.id, newStem) { ok ->
                    if (ok) Toast.makeText(context, "已重命名", Toast.LENGTH_SHORT).show()
                }
                renameAlbumSingleTarget = null
                clearAlbumSelection()
            },
        )
    }

    renameAlbumBatchTargets?.let { (album, targets) ->
        BatchRenameDialog(
            items = targets,
            defaultPrefix = album.name,
            onDismiss = { renameAlbumBatchTargets = null },
            onConfirm = { orderedIds, prefix, startNum ->
                viewModel.batchRenameMedia(orderedIds, prefix, startNum) { count ->
                    Toast.makeText(context, "已按序重命名 $count 项", Toast.LENGTH_SHORT).show()
                }
                renameAlbumBatchTargets = null
                clearAlbumSelection()
            },
        )
    }
}

@Composable
private fun DetailGlassTopBar(
    title: String,
    subtitle: String,
    onBack: () -> Unit,
    onRename: () -> Unit,
    extraActions: @Composable () -> Unit = {},
) {
    AtelierTopBar(
        title = title,
        subtitle = subtitle,
        onBack = onBack,
        actions = {
            extraActions()
            IconButton(onClick = onRename) {
                Icon(Icons.Default.Edit, contentDescription = "重命名")
            }
        },
    )
}

@Composable
private fun EmptyDetailHint(
    text: String,
    isActivePage: Boolean,
    bottomNavSpace: Dp,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(bottom = bottomNavSpace),
        contentAlignment = Alignment.Center,
    ) {
        AntigravityParticleField(
            modifier = Modifier
                .fillMaxWidth()
                .height(220.dp),
            intensity = 0.85f,
            active = isActivePage,
            interactive = true,
        )
        Text(
            text,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(32.dp),
        )
    }
}

@Composable
private fun SmartAlbumCard(
    smart: SmartAlbum,
    viewModel: GalleryViewModel,
    onClick: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    val count by remember(smart.id, smart.filter) {
        viewModel.observeSmartAlbumCount(smart.filter)
    }.collectAsStateWithLifecycle(initialValue = 0)
    val covers by remember(smart.id, smart.filter) {
        viewModel.observeSmartAlbumPreview(smart.filter)
    }.collectAsStateWithLifecycle(initialValue = emptyList())

    Column(modifier = Modifier.fillMaxWidth()) {
        Surface(
            onClick = onClick,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.42f)),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1f),
                contentAlignment = Alignment.Center,
            ) {
                AlbumCoverMosaic(covers = covers, viewModel = viewModel, fallbackSmart = true)
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(8.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.65f))
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                ) {
                    Text(
                        "✦ 智能",
                        style = PicTagType.monoKicker.copy(fontSize = 9.sp, letterSpacing = 0.8.sp),
                        color = Color.White,
                    )
                }
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(8.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.65f))
                        .padding(horizontal = 9.dp, vertical = 3.dp),
                ) {
                    Text(
                        "$count",
                        style = PicTagType.monoNumber,
                        color = Color.White,
                    )
                }
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 4.dp, top = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    smart.name,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    smart.filter.summaryText(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Box {
                IconButton(onClick = { menuOpen = true }, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Default.MoreVert, contentDescription = "更多操作", modifier = Modifier.size(18.dp))
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text("重命名") },
                        leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null) },
                        onClick = {
                            menuOpen = false
                            onRename()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("删除智能合集", color = MaterialTheme.colorScheme.error) },
                        leadingIcon = {
                            Icon(
                                Icons.Default.Delete,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                            )
                        },
                        onClick = {
                            menuOpen = false
                            onDelete()
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun LibraryShortcutTile(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    iconTint: Color,
    orbBrush: Brush,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale = if (pressed) {
        val animated by animateFloatAsState(
            targetValue = 0.95f,
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioMediumBouncy,
                stiffness = Spring.StiffnessMedium,
            ),
            label = "shortcutScale",
        )
        animated
    } else {
        1f
    }

    Surface(
        onClick = onClick,
        interactionSource = interactionSource,
        modifier = modifier.graphicsLayer {
            if (scale != 1f) {
                scaleX = scale
                scaleY = scale
            }
        },
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.78f)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 70.dp)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(orbBrush),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(18.dp))
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 10.dp),
            ) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    subtitle,
                    style = PicTagType.monoNumber.copy(fontSize = 11.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun AlbumFolderCover(
    album: Album,
    viewModel: GalleryViewModel,
    modifier: Modifier = Modifier,
) {
    // 目标收藏夹的封面：优先用显式设置的封面，否则用第一张；都没有 = 空夹。
    val coverId = remember(album.id, album.coverMediaId, album.itemIds) {
        album.coverMediaId?.takeIf { album.itemIds.contains(it) } ?: album.itemIds.firstOrNull()
    }
    val cover by produceState<MediaItem?>(initialValue = null, coverId) {
        value = coverId?.let { id -> viewModel.loadItemsByIds(listOf(id)).firstOrNull() }
    }
    val thumbPx = with(LocalDensity.current) { 56.dp.toPx().toInt() }
    Box(
        modifier = modifier
            .size(56.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
        contentAlignment = Alignment.Center,
    ) {
        val item = cover
        if (item != null) {
            CompositionLocalProvider(LocalThumbTargetPx provides thumbPx) {
                MediaThumb(
                    item = item,
                    viewModel = viewModel,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        } else {
            Icon(
                Icons.Default.Collections,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.55f),
                modifier = Modifier.size(24.dp),
            )
        }
    }
}

@Composable
private fun AlbumCoverMosaic(
    covers: List<MediaItem>,
    viewModel: GalleryViewModel,
    fallbackSmart: Boolean = false,
) {
    when {
        covers.size >= 4 -> {
            Column(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    MediaThumb(
                        item = covers[0],
                        viewModel = viewModel,
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                    )
                    MediaThumb(
                        item = covers[1],
                        viewModel = viewModel,
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                    )
                }
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    MediaThumb(
                        item = covers[2],
                        viewModel = viewModel,
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                    )
                    MediaThumb(
                        item = covers[3],
                        viewModel = viewModel,
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                    )
                }
            }
        }
        covers.isNotEmpty() -> {
            MediaThumb(item = covers.first(), viewModel = viewModel, modifier = Modifier.fillMaxSize())
        }
        else -> {
            Icon(
                if (fallbackSmart) Icons.Default.AutoAwesome else Icons.Default.Collections,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.6f),
                modifier = Modifier.size(36.dp),
            )
        }
    }
    if (covers.isNotEmpty()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        listOf(Color.Transparent, Color.Black.copy(alpha = 0.42f)),
                    ),
                ),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AlbumsMainDisplaySheet(
    layout: String,
    gridColumns: Int,
    onLayoutChange: (String) -> Unit,
    onGridColumnsChange: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .nestedScroll(rememberConsumeSheetNestedScroll())
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp),
        ) {
            Text("相册排版与栏数", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            SheetLabel("我的收藏夹排版")
            AntigravitySegmentedTrack(
                options = listOf(
                    "grid" to "方格卡片",
                    "list" to "紧凑列表",
                ),
                selected = layout,
                onSelect = onLayoutChange,
                modifier = Modifier.fillMaxWidth(),
            )
            AnimatedVisibility(visible = layout == "grid") {
                Column {
                    SheetLabel("每行栏数")
                    AntigravitySegmentedTrack(
                        options = listOf(
                            2 to "2 栏大卡",
                            3 to "3 栏精排",
                            4 to "4 栏紧凑",
                        ),
                        selected = gridColumns,
                        onSelect = onGridColumnsChange,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

@Composable
private fun AlbumListRow(
    album: Album,
    covers: List<MediaItem>,
    viewModel: GalleryViewModel,
    onClick: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    dragHandle: (@Composable () -> Unit)? = null,
) {
    var menuOpen by remember { mutableStateOf(false) }
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.72f)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(64.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                contentAlignment = Alignment.Center,
            ) {
                AlbumCoverMosaic(covers = covers, viewModel = viewModel)
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    album.name,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val meta = buildString {
                    append("${album.itemIds.size} 项")
                    if (!album.clusterKind.isNullOrBlank()) {
                        append(" · ")
                        append(stackBadgeLabelOf(album.clusterKind, album.itemIds.size))
                    }
                }
                Text(
                    meta,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Box {
                IconButton(onClick = { menuOpen = true }, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Default.MoreVert, contentDescription = "更多操作", modifier = Modifier.size(18.dp))
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text("重命名") },
                        leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null) },
                        onClick = {
                            menuOpen = false
                            onRename()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("删除收藏夹", color = MaterialTheme.colorScheme.error) },
                        leadingIcon = {
                            Icon(
                                Icons.Default.Delete,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                            )
                        },
                        onClick = {
                            menuOpen = false
                            onDelete()
                        },
                    )
                }
            }
            if (dragHandle != null) {
                Box(modifier = Modifier.size(34.dp)) { dragHandle() }
            }
        }
    }
}

@Composable
internal fun AlbumCard(
    album: Album,
    covers: List<MediaItem>,
    viewModel: GalleryViewModel,
    onClick: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    compact: Boolean = false,
    dragHandle: (@Composable () -> Unit)? = null,
) {
    var menuOpen by remember { mutableStateOf(false) }
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale = if (pressed) {
        val animated by animateFloatAsState(
            targetValue = 0.95f,
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioMediumBouncy,
                stiffness = Spring.StiffnessMedium,
            ),
            label = "albumDeckScale",
        )
        animated
    } else {
        1f
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                if (scale != 1f) {
                    scaleX = scale
                    scaleY = scale
                }
            },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(0.76f)
                .height(4.dp)
                .clip(RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.55f)),
        )
        Spacer(Modifier.height(2.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth(0.88f)
                .height(4.dp)
                .clip(RoundedCornerShape(topStart = 10.dp, topEnd = 10.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.78f)),
        )
        Spacer(Modifier.height(2.dp))

        Surface(
            onClick = onClick,
            interactionSource = interactionSource,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(if (compact) 14.dp else 18.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.78f)),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1f),
                contentAlignment = Alignment.Center,
            ) {
                AlbumCoverMosaic(covers = covers, viewModel = viewModel)
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(if (compact) 6.dp else PicTagTokens.s)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.65f))
                        .border(0.75.dp, Color.White.copy(alpha = 0.22f), CircleShape)
                        .padding(horizontal = if (compact) 7.dp else 9.dp, vertical = 3.dp),
                ) {
                    Text(
                        "${album.itemIds.size}",
                        style = if (compact) PicTagType.monoNumber.copy(fontSize = 11.sp) else PicTagType.monoNumber,
                        color = Color.White,
                    )
                }
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = if (compact) 2.dp else 6.dp, top = if (compact) 4.dp else 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    album.name,
                    style = if (compact) MaterialTheme.typography.bodySmall else MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "${album.itemIds.size} 项",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Box {
                IconButton(onClick = { menuOpen = true }, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Default.MoreVert, contentDescription = "更多操作", modifier = Modifier.size(18.dp))
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text("重命名") },
                        leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null) },
                        onClick = {
                            menuOpen = false
                            onRename()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("删除收藏夹", color = MaterialTheme.colorScheme.error) },
                        leadingIcon = {
                            Icon(
                                Icons.Default.Delete,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                            )
                        },
                        onClick = {
                            menuOpen = false
                            onDelete()
                        },
                    )
                }
            }
            if (dragHandle != null) {
                Box(modifier = Modifier.size(34.dp)) { dragHandle() }
            }
        }
    }
}

@Composable
private fun AlbumMediaPickerOverlay(
    album: Album,
    viewModel: GalleryViewModel,
    gridColumns: Int,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var searchQuery by remember(album.id) { mutableStateOf("") }
    var mediaKind by remember(album.id) { mutableStateOf("all") }
    val pickedIds = remember(album.id) { mutableStateListOf<Long>() }
    val existingSet = remember(album.itemIds) { album.itemIds.toSet() }

    val filter = remember(searchQuery, mediaKind) {
        MediaFilterState(
            query = searchQuery.trim(),
            mediaKind = mediaKind,
        )
    }
    val pagedItems = remember(filter) {
        viewModel.pagedForFilter(filter)
    }.collectAsLazyPagingItems()
    val totalCount by remember(filter) {
        viewModel.observeSmartAlbumCount(filter)
    }.collectAsStateWithLifecycle(initialValue = 0)
    val pickedSet = remember(pickedIds.size) { pickedIds.toSet() }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding(),
                    contentAlignment = Alignment.Center,
                ) {
                    Row(
                        modifier = Modifier
                            .widthIn(max = 840.dp)
                            .fillMaxWidth()
                            .padding(horizontal = PicTagTokens.m, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                        }
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(start = 4.dp),
                        ) {
                            Text(
                                "导入到「${album.name}」",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                "图库共 $totalCount 项 · 已选 ${pickedIds.size} 项",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 2.dp),
                            )
                        }
                        if (pickedIds.isNotEmpty()) {
                            TextButton(onClick = { pickedIds.clear() }) {
                                Text("清空")
                            }
                        }
                    }
                }
            }

            HorizontalDivider(
                thickness = 0.5.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
            )

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.65f)),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    modifier = Modifier
                        .widthIn(max = 840.dp)
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text("搜索文件名、中文标签或拼音首字母", fontSize = 13.sp) },
                        leadingIcon = {
                            Icon(
                                Icons.Default.Search,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                        trailingIcon = if (searchQuery.isNotEmpty()) {
                            {
                                IconButton(onClick = { searchQuery = "" }, modifier = Modifier.size(32.dp)) {
                                    Icon(Icons.Default.Close, contentDescription = "清空", modifier = Modifier.size(16.dp))
                                }
                            }
                        } else null,
                        singleLine = true,
                        shape = CircleShape,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                            unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
                        ),
                    )
                    AntigravitySegmentedTrack(
                        options = listOf(
                            "all" to "全部",
                            "image" to "图片",
                            "video" to "视频",
                        ),
                        selected = mediaKind,
                        onSelect = { mediaKind = it },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                if (totalCount == 0 && pagedItems.itemCount == 0) {
                    Text(
                        if (searchQuery.isNotBlank() || mediaKind != "all") {
                            "没有匹配的作品，试试换个关键词"
                        } else {
                            "图库还没有作品，请先在「图库」页从系统相册导入"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(32.dp),
                    )
                } else {
                    val dense = gridColumns >= 3
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(gridColumns.coerceIn(2, 4)),
                        contentPadding = PaddingValues(
                            start = if (dense) 10.dp else 14.dp,
                            top = 10.dp,
                            end = if (dense) 10.dp else 14.dp,
                            bottom = 14.dp,
                        ),
                        horizontalArrangement = Arrangement.spacedBy(if (dense) 6.dp else 10.dp),
                        verticalArrangement = Arrangement.spacedBy(if (dense) 6.dp else 10.dp),
                        modifier = Modifier
                            .widthIn(max = PicTagTokens.contentMaxWidth)
                            .fillMaxSize(),
                    ) {
                        items(
                            count = pagedItems.itemCount,
                            key = pagedItems.itemKey { it.id },
                            contentType = pagedItems.itemContentType { it.type },
                        ) { index ->
                            val item = pagedItems[index]
                            if (item == null) {
                                ThumbShimmerPlaceholder(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .aspectRatio(1f)
                                        .clip(RoundedCornerShape(PicTagTokens.radiusSmall)),
                                )
                                return@items
                            }
                            val alreadyInAlbum = item.id in existingSet
                            val isSelected = item.id in pickedSet
                            Surface(
                                onClick = {
                                    if (!alreadyInAlbum) {
                                        if (isSelected) pickedIds.remove(item.id) else pickedIds.add(item.id)
                                    }
                                },
                                shape = RoundedCornerShape(PicTagTokens.radiusSmall),
                                border = if (isSelected) {
                                    BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
                                } else null,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .aspectRatio(1f),
                                ) {
                                    MediaThumb(
                                        item = item,
                                        viewModel = viewModel,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                    if (alreadyInAlbum) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .background(Color.Black.copy(alpha = 0.52f)),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Surface(
                                                shape = CircleShape,
                                                color = Color.Black.copy(alpha = 0.72f),
                                            ) {
                                                Text(
                                                    "已在夹内",
                                                    color = Color.White,
                                                    fontSize = 11.sp,
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                                )
                                            }
                                        }
                                    } else {
                                        if (isSelected) {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxSize()
                                                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)),
                                            )
                                        }
                                        Box(
                                            modifier = Modifier
                                                .align(Alignment.TopEnd)
                                                .padding(6.dp)
                                                .size(24.dp)
                                                .clip(CircleShape)
                                                .background(
                                                    if (isSelected) {
                                                        MaterialTheme.colorScheme.primary
                                                    } else {
                                                        Color.Black.copy(alpha = 0.42f)
                                                    },
                                                )
                                                .border(
                                                    1.2.dp,
                                                    if (isSelected) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.85f),
                                                    CircleShape,
                                                ),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            if (isSelected) {
                                                Icon(
                                                    Icons.Default.CheckCircle,
                                                    contentDescription = "已选中",
                                                    tint = MaterialTheme.colorScheme.onPrimary,
                                                    modifier = Modifier.size(18.dp),
                                                )
                                            }
                                        }
                                    }
                                    if (item.type == "video") {
                                        Surface(
                                            shape = CircleShape,
                                            color = Color.Black.copy(alpha = 0.65f),
                                            modifier = Modifier
                                                .align(Alignment.BottomStart)
                                                .padding(6.dp),
                                        ) {
                                            Text(
                                                "视频",
                                                color = Color.White,
                                                fontSize = 10.sp,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            HorizontalDivider(
                thickness = 0.5.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
            )

            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding(),
                    contentAlignment = Alignment.Center,
                ) {
                    Row(
                        modifier = Modifier
                            .widthIn(max = 840.dp)
                            .fillMaxWidth()
                            .padding(horizontal = PicTagTokens.lg, vertical = PicTagTokens.m),
                        horizontalArrangement = Arrangement.spacedBy(PicTagTokens.m),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedButton(
                            onClick = onDismiss,
                            shape = CircleShape,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp),
                        ) {
                            Text("取消")
                        }
                        PrismaticActionButton(
                            text = if (pickedIds.isEmpty()) "请点选作品" else "导入 ${pickedIds.size} 项",
                            enabled = pickedIds.isNotEmpty(),
                            onClick = {
                                val ids = pickedIds.toList()
                                viewModel.addToAlbum(album.id, ids)
                                Toast.makeText(
                                    context,
                                    "已导入 ${ids.size} 项到「${album.name}」",
                                    Toast.LENGTH_SHORT,
                                ).show()
                                onDismiss()
                            },
                            modifier = Modifier.weight(1.7f),
                        )
                    }
                }
            }
        }
    }
}
