package com.pictag.app.ui

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.widget.ImageView
import android.widget.Toast
import androidx.compose.ui.viewinterop.AndroidView
import java.nio.ByteBuffer
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed as lazyListItemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed as lazyRowItemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Collections
import androidx.compose.material.icons.filled.Compare
import androidx.compose.material.icons.filled.Crop
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DriveFileRenameOutline
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.FitScreen
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.LocalOffer
import androidx.compose.material.icons.filled.Photo
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.filled.ViewInAr
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pictag.app.data.ImageTranslation
import com.pictag.app.data.ImageTranslator
import com.pictag.app.data.MangaGgufTranslator
import com.pictag.app.GalleryViewModel
import com.pictag.app.TransferUiState
import com.pictag.app.data.Album
import com.pictag.app.data.CropSaveMode
import com.pictag.app.data.MediaItem
import com.pictag.app.data.PlaybackVideoSource
import com.pictag.app.data.displayFraction
import com.pictag.app.data.SeriesClusterCandidate
import com.pictag.app.data.SimilarMediaMatch
import com.pictag.app.data.TRASH_RETENTION_DAYS
import com.pictag.app.data.TagCatalog
import com.pictag.app.data.suppressedTagList
import com.pictag.app.data.ViewerLocator
import com.pictag.app.data.isExternalLink
import com.pictag.app.data.toUi
import com.pictag.app.ui.theme.LocalPicTagAccents
import com.pictag.app.ui.theme.PicTagTokens
import com.pictag.app.ui.theme.PicTagType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun ViewerOverlay(
    viewerIds: List<Long>,
    viewerMatches: Map<Long, Long> = emptyMap(),
    initialMediaId: Long,
    albums: List<Album>,
    exportState: TransferUiState,
    tagGroups: List<Pair<String, List<String>>>,
    tagCatalog: TagCatalog? = null,
    tagCounts: Map<String, Int> = emptyMap(),
    enByZh: Map<String, String>,
    favoriteTags: Set<String>,
    viewModel: GalleryViewModel,
    onClose: () -> Unit,
    translateApiConfig: com.pictag.app.data.OnlineVlmConfig = com.pictag.app.data.OnlineVlmConfig(),
    onToggleFavorite: (Long) -> Unit,
    onToggleR18: (Long) -> Unit,
    onToggleTag: (Long, String) -> Unit,
    onToggleTagFavorite: (String) -> Unit,
    onToggleAlbum: (Long, Long) -> Unit,
    onCreateAlbum: ((String) -> Unit)? = null,
    onExport: (MediaItem) -> Unit,
    onTrashItem: (MediaItem) -> Unit,
    onPermanentDeleteItem: ((MediaItem) -> Unit)? = null,
    tagThresholds: Map<String, Float> = emptyMap(),
    onAdjustTagThreshold: ((tagZh: String, delta: Float) -> Unit)? = null,
    onFilterByTag: ((String) -> Unit)? = null,
    ignoredSeriesSignatures: Set<String> = emptySet(),
    onSwitchViewerIds: (List<Long>, Long) -> Unit = { _, _ -> },
    onJumpToAlbum: (Long) -> Unit = {},
    onOpenSeriesForMedia: (Long) -> Unit = {},
    albumContext: Album? = null,
) {
    if (viewerIds.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize().background(Color.Black))
        return
    }

    // ── #9 苹果式 3D 空间（真实单目深度图 + AGSL 分层视差） ──────────────
    val spatialController = rememberSpatial3DController()
    // 用户主动开启的 mediaId 集合；只有点「3D 空间」才会触发深度推理。
    val spatialEnabledIds = remember { mutableStateListOf<Long>() }
    var spatialBusy by remember { mutableStateOf(false) }
    var spatialBusyId by remember { mutableStateOf<Long?>(null) }
    // 离开看图页才复位（翻页时保持，避免连续看多张 3D 图被打断）：
    // 清空开关集合 + 释放全部深度位图，回到图库时不留任何 3D 状态。
    DisposableEffect(Unit) {
        onDispose {
            spatialEnabledIds.clear()
            spatialController.releaseAll()
        }
    }
    // ── 第 6 批：离线图片翻译 ────────────────────────────────────────
    val translations = remember { mutableStateMapOf<Long, ImageTranslation>() }
    var translationBusyIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var translationCancellingIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var lastTranslateTapMs by remember { mutableLongStateOf(0L) }
    val translationJobs = remember { mutableStateMapOf<Long, kotlinx.coroutines.Job>() }
    var translationProgress by remember {
        mutableStateOf<Pair<Long, ImageTranslator.TranslationProgress>?>(null)
    }
    // GGUF 未安装的非阻塞提示：每张图只提示一次，不弹 Toast、不阻断翻译。
    var ggufHintIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var ggufHintVisibleId by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(ggufHintVisibleId) {
        val id = ggufHintVisibleId ?: return@LaunchedEffect
        kotlinx.coroutines.delay(4_000)
        if (ggufHintVisibleId == id) ggufHintVisibleId = null
    }

    val imageOnlyIds by produceState(initialValue = viewerIds, viewerIds) {
        value = viewModel.filterImageIds(viewerIds)
    }
    var readMode by remember(albumContext?.id, albumContext?.readMode) {
        mutableStateOf(albumContext?.readMode ?: "standard")
    }
    var diffLockActive by remember { mutableStateOf(false) }
    val isReadingMode = readMode == "webtoon" || readMode == "manga_rtl"
    val activeIds = remember(viewerIds, imageOnlyIds, isReadingMode, diffLockActive) {
        when {
            diffLockActive || isReadingMode -> imageOnlyIds.ifEmpty { viewerIds }
            else -> viewerIds
        }
    }
    // #2 一律按 mediaId 定位：activeIds 可能被阅读模式 / 差分锁过滤，裸下标会错位。
    val safeInitial = ViewerLocator.indexOf(activeIds, initialMediaId)
    val pagerState = rememberPagerState(initialPage = safeInitial, pageCount = { activeIds.size })
    val webtoonListState = rememberLazyListState(initialFirstVisibleItemIndex = safeInitial)
    val diffBarListState = rememberLazyListState()
    var pendingJumpMediaId by remember { mutableStateOf<Long?>(null) }
    val activePageIndex by remember(readMode, activeIds) {
        derivedStateOf {
            val raw = if (readMode == "webtoon") {
                webtoonListState.firstVisibleItemIndex
            } else {
                pagerState.currentPage
            }
            raw.coerceIn(0, (activeIds.size - 1).coerceAtLeast(0))
        }
    }
    val view = LocalView.current
    val context = LocalContext.current
    var showAlbums by remember { mutableStateOf(false) }
    var showTags by remember { mutableStateOf(false) }
    var showInfo by remember { mutableStateOf(false) }
    var showRenameDialog by remember { mutableStateOf(false) }
    var showCropOverlay by remember { mutableStateOf(false) }
    var showAiSimilar by remember { mutableStateOf(false) }
    var holdingOriginal by remember { mutableStateOf(false) }
    var diffScale by remember { mutableFloatStateOf(1f) }
    var diffOffset by remember { mutableStateOf(Offset.Zero) }
    var diffAnchorIndex by remember(viewerIds, initialMediaId) { mutableIntStateOf(safeInitial) }
    val diffBitmapCache = remember(viewerIds) { mutableStateMapOf<Long, Bitmap?>() }
    var fitWidthMode by remember { mutableStateOf(false) }
    var activeAlbumMenuId by remember { mutableStateOf<Long?>(null) }
    var pendingTrashItem by remember { mutableStateOf<MediaItem?>(null) }
    var pendingPermanentDeleteItem by remember { mutableStateOf<MediaItem?>(null) }
    var showDuplicates by remember { mutableStateOf(false) }
    var showSimilar by remember { mutableStateOf(false) }
    var keepDuplicateId by remember { mutableStateOf<Long?>(null) }
    var keepSimilarId by remember { mutableStateOf<Long?>(null) }
    var chromeVisible by remember { mutableStateOf(true) }
    // 当前弹出反馈菜单的标签（中文名）；null 表示没有菜单。
    var activeTagMenu by remember { mutableStateOf<String?>(null) }

    // 上一次真正渲染过的列表 / 入参，用来判断这次是「换了一组」还是「同一组被过滤」。
    var lastActiveIds by remember { mutableStateOf(activeIds) }
    var lastViewerIds by remember { mutableStateOf(viewerIds) }
    var lastInitialId by remember { mutableStateOf(initialMediaId) }
    // 记录“用户停留过的下标”。列表缩短时 pager 会先把 currentPage 夹紧，
    // 直接读 currentPage 会拿到错位后的值，所以用滑动落定时的快照做锚点。
    var displayedIndex by remember { mutableStateOf(safeInitial) }
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.settledPage }.collect { displayedIndex = it }
    }
    LaunchedEffect(activeIds, viewerIds, initialMediaId, readMode, diffLockActive) {
        if (activeIds.isEmpty()) return@LaunchedEffect
        val jump = pendingJumpMediaId
        val openedAnotherSet = viewerIds != lastViewerIds || initialMediaId != lastInitialId
        val target = when {
            jump != null -> activeIds.indexOf(jump)
            openedAnotherSet -> ViewerLocator.indexOf(activeIds, initialMediaId)
            // 同一组被阅读模式 / 差分锁过滤：按“变化前这一页的 mediaId”重新锚定。
            else -> ViewerLocator.reanchorIndex(lastActiveIds, displayedIndex, activeIds)
        }
        lastViewerIds = viewerIds
        lastInitialId = initialMediaId
        lastActiveIds = activeIds
        pendingJumpMediaId = null
        if (target >= 0 && target != pagerState.currentPage) {
            pagerState.scrollToPage(target)
            webtoonListState.scrollToItem(target)
        }
    }

    val viewerActivity = remember(context) { context.findActivity() }
    val originalOrientation = remember {
        viewerActivity?.requestedOrientation ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    }
    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    DisposableEffect(viewerActivity) {
        onDispose { viewerActivity?.requestedOrientation = originalOrientation }
    }
    val toggleOrientation: () -> Unit = {
        viewerActivity?.requestedOrientation = if (isLandscape) {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        } else {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
    }

    BackHandler { onClose() }

    DisposableEffect(Unit) {
        val activity = context.findActivity()
        val controller = activity?.let {
            WindowCompat.getInsetsController(it.window, view)
        }
        controller?.hide(WindowInsetsCompat.Type.systemBars())
        controller?.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        onDispose {
            controller?.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    val currentId = activeIds.getOrNull(activePageIndex)
    LaunchedEffect(albumContext?.id, activePageIndex, currentId) {
        val album = albumContext ?: return@LaunchedEffect
        viewModel.updateAlbumReadProgress(album.id, currentId, activePageIndex)
    }
    LaunchedEffect(diffLockActive, activePageIndex) {
        if (diffLockActive && activePageIndex in activeIds.indices) {
            runCatching { diffBarListState.animateScrollToItem(activePageIndex) }
        }
    }
    LaunchedEffect(diffLockActive, activePageIndex, diffAnchorIndex, activeIds) {
        if (!diffLockActive) {
            diffBitmapCache.clear()
            holdingOriginal = false
            return@LaunchedEffect
        }
        val anchorId = activeIds.getOrNull(diffAnchorIndex)
        val warmIndices = buildSet {
            for (offset in -1..1) {
                val i = activePageIndex + offset
                if (i in activeIds.indices) add(i)
            }
            if (diffAnchorIndex in activeIds.indices) add(diffAnchorIndex)
        }
        val keepWindow = ((activePageIndex - 3)..(activePageIndex + 3))
            .filter { it in activeIds.indices }
            .mapTo(HashSet()) { activeIds[it] }
        warmIndices.forEach { idx ->
            val id = activeIds[idx]
            if (!diffBitmapCache.containsKey(id)) {
                while (diffBitmapCache.size >= 8) {
                    val evictKey = diffBitmapCache.keys.firstOrNull { k ->
                        k != anchorId && k !in keepWindow
                    } ?: diffBitmapCache.keys.firstOrNull { k -> k != anchorId } ?: break
                    diffBitmapCache.remove(evictKey)
                }
                val ent = withContext(Dispatchers.IO) {
                    viewModel.loadItemsByIds(listOf(id)).firstOrNull()?.entity
                }
                if (ent != null && ent.mediaType == "image") {
                    diffBitmapCache[id] = viewModel.loadFullImage(ent, maxSize = 2560)
                }
            }
        }
    }
    val currentEntity by produceState<com.pictag.app.data.MediaEntity?>(initialValue = null, currentId) {
        if (currentId == null) {
            value = null
            return@produceState
        }
        viewModel.observeMedia(currentId).collect { value = it }
    }
    val current = remember(currentEntity) { currentEntity?.toUi() }
    LaunchedEffect(current?.id) {
        val id = current?.id ?: return@LaunchedEffect
        kotlinx.coroutines.delay(600L)
        viewModel.recordView(id)
    }
    val detailsScrollState = rememberScrollState()
    LaunchedEffect(current?.id) { detailsScrollState.scrollTo(0) }

    val currentHash = current?.entity?.contentHash
    val duplicateGroup by produceState<List<MediaItem>>(
        initialValue = emptyList(),
        current?.id,
        currentHash,
    ) {
        value = if (currentHash.isNullOrBlank()) {
            emptyList()
        } else {
            viewModel.findExactDuplicates(currentHash).map { it.toUi() }
        }
    }

    val currentPHash = current?.perceptualHash
    val similarGroup by produceState<List<SimilarMediaMatch>>(
        initialValue = emptyList(),
        current?.id,
        currentPHash,
    ) {
        val entity = current?.entity
        value = if (entity == null || entity.mediaType != "image" || currentPHash.isNullOrBlank()) {
            emptyList()
        } else {
            viewModel.findSimilarMedia(entity)
        }
    }

    val isVideoPage = current?.type == "video"
    val containingAlbums = remember(current?.id, albums) {
        val cid = current?.id ?: return@remember emptyList()
        albums.filter { cid in it.itemIds }
    }
    val seriesCandidate by produceState<SeriesClusterCandidate?>(
        initialValue = null,
        current?.id,
        ignoredSeriesSignatures,
        albums.size,
    ) {
        val entity = current?.entity
        value = if (entity == null || entity.mediaType != "image") {
            null
        } else {
            viewModel.findSeriesClusterForMedia(entity.id, ignoredSeriesSignatures)
        }
    }
    var zoomed by remember { mutableStateOf(false) }
    var swipeUnlocked by remember { mutableStateOf(true) }
    var chromeInitialized by remember { mutableStateOf(false) }
    LaunchedEffect(current?.id) {
        if (!chromeInitialized) {
            chromeVisible = true
            chromeInitialized = true
        }
        zoomed = false
        swipeUnlocked = true
        activeTagMenu = null
        activeAlbumMenuId = null
    }
    val holdChrome = showTags || showAlbums || showInfo || showRenameDialog || showCropOverlay ||
        showAiSimilar || diffLockActive ||
        pendingTrashItem != null || pendingPermanentDeleteItem != null || showDuplicates || showSimilar || exportState.running ||
        activeTagMenu != null || activeAlbumMenuId != null
    val showChrome = chromeVisible
    val viewerScope = rememberCoroutineScope()
    val viewerDensity = LocalDensity.current
    var actionBarHeight by remember { mutableStateOf(64.dp) }

    val dismissOffset = remember { Animatable(0f) }
    val dismissThreshold = with(viewerDensity) { 140.dp.toPx() }
    val dismissProgress = (dismissOffset.value / (dismissThreshold * 2f)).coerceIn(0f, 1f)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 1f - dismissProgress * 0.75f))
            .pointerInput(zoomed, readMode) {
                if (zoomed) return@pointerInput
                val slop = viewConfiguration.touchSlop
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    var dragging = false
                    var totalX = 0f
                    var totalY = 0f
                    val tracker = VelocityTracker()
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) break
                        if (event.changes.count { it.pressed } > 1) break
                        val delta = change.positionChange()
                        if (!dragging) {
                            if (change.isConsumed) break
                            // #24 条漫 / 日漫竖滚里，列表还没回到顶部时下滑是“往回翻”，
                            // 不能被当成下拉关闭，否则读一半就退回上一页。
                            if (readMode == "webtoon" && webtoonListState.canScrollBackward) break
                            totalX += delta.x
                            totalY += delta.y
                            if (totalY > slop && totalY > kotlin.math.abs(totalX) * 1.5f) {
                                dragging = true
                            } else if (kotlin.math.abs(totalX) > slop || totalY < -slop) {
                                break
                            }
                        }
                        if (dragging) {
                            tracker.addPosition(change.uptimeMillis, change.position)
                            val next = (dismissOffset.value + delta.y).coerceAtLeast(0f)
                            viewerScope.launch { dismissOffset.snapTo(next) }
                            change.consume()
                        }
                    }
                    if (dragging) {
                        val velocity = tracker.calculateVelocity().y
                        if (dismissOffset.value > dismissThreshold || velocity > 2200f) {
                            onClose()
                        } else {
                            viewerScope.launch {
                                dismissOffset.animateTo(0f, tween(PicTagTokens.motionStandard))
                            }
                        }
                    }
                }
            }
            .safeDrawingPadding(),
    ) {
        if (readMode == "webtoon") {
            var webtoonScale by remember { mutableFloatStateOf(1f) }
            var webtoonPanX by remember { mutableFloatStateOf(0f) }
            LazyColumn(
                state = webtoonListState,
                verticalArrangement = Arrangement.spacedBy(0.dp),
                contentPadding = PaddingValues(bottom = actionBarHeight + 24.dp),
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(activeIds) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            do {
                                val event = awaitPointerEvent()
                                val pressed = event.changes.count { it.pressed }
                                if (pressed >= 2 || webtoonScale > 1.01f) {
                                    val z = event.calculateZoom()
                                    val pan = event.calculatePan()
                                    val nextScale = (webtoonScale * z).coerceIn(1f, 3f)
                                    val maxX = (size.width * (nextScale - 1f) / 2f).coerceAtLeast(0f)
                                    webtoonScale = nextScale
                                    webtoonPanX = if (nextScale <= 1.01f) 0f else (webtoonPanX + pan.x).coerceIn(-maxX, maxX)
                                    if (pressed >= 2) {
                                        event.changes.forEach { if (it.positionChanged()) it.consume() }
                                    }
                                }
                            } while (event.changes.any { it.pressed })
                        }
                    }
                    .graphicsLayer {
                        translationY = dismissOffset.value
                        scaleX = webtoonScale * (1f - dismissProgress * 0.2f)
                        scaleY = webtoonScale * (1f - dismissProgress * 0.2f)
                        translationX = webtoonPanX
                    },
            ) {
                lazyListItemsIndexed(activeIds, key = { _, id -> id }) { _, pageId ->
                    val pageEntity by viewModel.observeMedia(pageId).collectAsStateWithLifecycle(initialValue = null)
                    val pageItem = remember(pageEntity, viewerMatches) {
                        pageEntity?.toUi()?.copy(semanticMatchMs = viewerMatches[pageId])
                    }
                    if (pageItem == null) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(0.75f),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                        }
                    } else if (pageItem.type == "video") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(16f / 9f),
                        ) {
                            ViewerPage(
                                item = pageItem,
                                isCurrent = currentId == pageId,
                                viewModel = viewModel,
                                chromeVisible = chromeVisible,
                                onChromeVisibleChange = { chromeVisible = it },
                                holdChrome = holdChrome,
                                isLandscape = isLandscape,
                                onToggleOrientation = toggleOrientation,
                                fitWidthMode = true,
                                onZoomChange = { _, _ -> },
                                bottomInset = actionBarHeight,
                            )
                        }
                    } else {
                        WebtoonStripImage(
                            item = pageItem,
                            viewModel = viewModel,
                            onTap = { chromeVisible = !chromeVisible },
                            onDoubleTapReset = {
                                webtoonScale = if (webtoonScale > 1.01f) 1f else 2f
                                if (webtoonScale <= 1.01f) webtoonPanX = 0f
                            },
                        )
                    }
                }
            }
        } else {
            HorizontalPager(
                state = pagerState,
                key = { page -> activeIds[page] },
                reverseLayout = readMode == "manga_rtl",
                userScrollEnabled = (!zoomed || swipeUnlocked) && !diffLockActive,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        translationY = dismissOffset.value
                        val scale = 1f - dismissProgress * 0.2f
                        scaleX = scale
                        scaleY = scale
                    },
                // 放大 / 差分锁定时不再预合成相邻页：相邻页既会被放大后的内容盖住，
                // 也会在差分模式下露出"别的帧"，是"多张图重叠/露出"的直接原因。
                beyondViewportPageCount = if (zoomed || diffLockActive) 0 else 1,
            ) { page ->
                val pageId = activeIds[page]
                val pageEntity by viewModel.observeMedia(pageId).collectAsStateWithLifecycle(initialValue = null)
                val pageItem = remember(pageEntity, viewerMatches) {
                    pageEntity?.toUi()?.copy(semanticMatchMs = viewerMatches[pageId])
                }
                if (diffLockActive && pagerState.currentPage != page) {
                    // 差分锁定：只允许当前这一帧存在，其余页留空，杜绝透出其它帧。
                    Box(modifier = Modifier.fillMaxSize())
                } else if (pageItem != null) {
                    val overrideOriginal = if (diffLockActive && holdingOriginal) {
                        diffBitmapCache[activeIds.getOrNull(diffAnchorIndex)]
                    } else {
                        null
                    }
                    Box(
                        // 缩放后的内容必须裁在本格内，否则会溢出到相邻页形成"多张重叠"
                        modifier = Modifier
                            .fillMaxSize()
                            .clipToBounds(),
                    ) {
                    ViewerPage(
                        item = pageItem,
                        isCurrent = pagerState.currentPage == page,
                        viewModel = viewModel,
                        chromeVisible = chromeVisible,
                        onChromeVisibleChange = { chromeVisible = it },
                        holdChrome = holdChrome,
                        isLandscape = isLandscape,
                        onToggleOrientation = toggleOrientation,
                        fitWidthMode = fitWidthMode,
                        onZoomChange = { isZoom, canSwipe ->
                            if (pagerState.currentPage == page) {
                                zoomed = isZoom
                                swipeUnlocked = canSwipe
                            }
                        },
                        bottomInset = actionBarHeight,
                        lockedDiffActive = diffLockActive,
                        lockedScale = diffScale,
                        lockedOffset = diffOffset,
                        onLockedTransformChange = { ns, no ->
                            diffScale = ns
                            diffOffset = no
                        },
                        overrideBitmap = overrideOriginal ?: if (diffLockActive) diffBitmapCache[pageId] else null,
                        mangaRtlEdges = readMode == "manga_rtl" && !diffLockActive,
                        // 3D（深度网格 + 陀螺仪视差）只有顶部按钮这一个开关：
                        // 未开启时画面必须是完全静止的原图（不倾斜、不位移）。
                        spatialEnabled = spatialEnabledIds.contains(pageId),
                        translation = translations[pageId],
                        depthBitmap = spatialController.depthBitmap(pageId),
                        onEdgePrev = {
                            if (page > 0) viewerScope.launch { pagerState.animateScrollToPage(page - 1) }
                        },
                        onEdgeNext = {
                            if (page < activeIds.lastIndex) viewerScope.launch { pagerState.animateScrollToPage(page + 1) }
                        },
                    )
                    }
                } else {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }

        // ── #9 3D 空间：非阻塞提示（生成景深中） ────────────────────────
        AnimatedVisibility(
            visible = spatialBusy,
            enter = fadeIn(tween(180)),
            exit = fadeOut(tween(180)),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 96.dp),
        ) {
            Surface(
                shape = CircleShape,
                color = Color(0xCC090C14),
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.16f)),
                shadowElevation = 10.dp,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(
                        color = MaterialTheme.colorScheme.primary,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        "正在生成 3D 景深…",
                        color = Color.White,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(start = 10.dp),
                    )
                }
            }
        }

        val activeTrId = activeIds.getOrNull(pagerState.currentPage)
        val activeTrProgress = translationProgress?.takeIf { it.first == activeTrId }?.second
        if (activeTrProgress != null) {
            TranslationProgressHudCard(
                progress = activeTrProgress,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 84.dp, start = 20.dp, end = 20.dp),
            )
        }

        // ── 翻译：轻量引擎提示（GGUF 未安装，每张图一次，非阻塞） ────────
        AnimatedVisibility(
            visible = ggufHintVisibleId != null,
            enter = fadeIn(tween(180)),
            exit = fadeOut(tween(180)),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 96.dp, start = 24.dp, end = 24.dp),
        ) {
            TranslationHintPill(
                text = "当前使用轻量翻译引擎，安装漫画翻译模型可显著提升质量",
            )
        }

        AnimatedVisibility(
            visible = showChrome && dismissProgress == 0f,
            enter = fadeIn(tween(PicTagTokens.motionStandard)),
            exit = fadeOut(tween(PicTagTokens.motionStandard)),
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    shape = CircleShape,
                    color = Color(0xC2090C14),
                    shadowElevation = 10.dp,
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.16f)),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 50.dp)
                            .padding(horizontal = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = onClose) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回", tint = Color.White)
                        }
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .clickable(enabled = current != null) { showRenameDialog = true },
                        ) {
                            val taken = current?.entity?.takenAt ?: 0L
                            val dateTimeText = remember(taken) {
                                if (taken > 0) {
                                    SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
                                        .format(Date(taken))
                                } else {
                                    ""
                                }
                            }
                            Text(
                                current?.name.orEmpty().ifBlank { dateTimeText },
                                color = Color.White,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                buildString {
                                    append("${activePageIndex + 1} / ${activeIds.size}")
                                    if (dateTimeText.isNotEmpty()) append(" · $dateTimeText")
                                },
                                color = Color.White.copy(alpha = 0.72f),
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (!isVideoPage && current != null) {
                            if (albumContext != null && imageOnlyIds.size >= 2 && readMode != "webtoon") {
                                IconButton(
                                    onClick = {
                                        val next = !diffLockActive
                                        val curMediaId = currentId
                                        pendingJumpMediaId = curMediaId
                                        diffLockActive = next
                                        if (next) {
                                            val diffIdx = curMediaId?.let {
                                                imageOnlyIds.indexOf(it).takeIf { i -> i >= 0 }
                                            } ?: 0
                                            diffAnchorIndex = diffIdx
                                            diffScale = 1f
                                            diffOffset = Offset.Zero
                                            Toast.makeText(
                                                context,
                                                "全夹差分比对已开启（共 ${imageOnlyIds.size} 张）· 左右滚动序号闪切",
                                                Toast.LENGTH_SHORT,
                                            ).show()
                                        } else {
                                            holdingOriginal = false
                                        }
                                    },
                                ) {
                                    Icon(
                                        Icons.Default.Compare,
                                        contentDescription = "锁机位差分对比",
                                        tint = if (diffLockActive) MaterialTheme.colorScheme.primary else Color.White,
                                    )
                                }
                            }
                            if (albumContext != null || viewerIds.size >= 2) {
                                IconButton(
                                    onClick = {
                                        val nextMode = when (readMode) {
                                            "standard" -> "webtoon"
                                            "webtoon" -> "manga_rtl"
                                            else -> "standard"
                                        }
                                        if (nextMode != "standard" && imageOnlyIds.isEmpty()) {
                                            Toast.makeText(
                                                context,
                                                "当前列表没有图片，无法进入阅读模式",
                                                Toast.LENGTH_SHORT,
                                            ).show()
                                        } else {
                                            pendingJumpMediaId = currentId
                                            diffLockActive = false
                                            holdingOriginal = false
                                            readMode = nextMode
                                            albumContext?.let { viewModel.setAlbumReadMode(it.id, nextMode) }
                                            val label = when (nextMode) {
                                                "webtoon" -> "条漫竖向无缝滚动"
                                                "manga_rtl" -> "日漫右往左翻（支持点左右边缘翻页）"
                                                else -> "标准左右翻页"
                                            }
                                            val skipped = if (nextMode != "standard") {
                                                (viewerIds.size - imageOnlyIds.size).coerceAtLeast(0)
                                            } else {
                                                0
                                            }
                                            val extra = if (skipped > 0) " · 已跳过 $skipped 个视频" else ""
                                            Toast.makeText(context, "阅读模式：$label$extra", Toast.LENGTH_SHORT).show()
                                        }
                                    },
                                ) {
                                    Icon(
                                        Icons.AutoMirrored.Filled.MenuBook,
                                        contentDescription = "切换阅读模式",
                                        tint = if (readMode != "standard") MaterialTheme.colorScheme.primary else Color.White,
                                    )
                                }
                            }
                            if (readMode != "webtoon") {
                                // ── 第 6 批「翻译」：离线 OCR + 端侧 ONNX 日译中 ──
                                val trItem = current
                                val trId = trItem?.id
                                val trOn = trId != null && translations.containsKey(trId)
                                val trBusy = trId != null && translationBusyIds.contains(trId)
                                val hasDiskCache = remember(trId, trOn, trBusy) {
                                    trId != null && ImageTranslator.cacheFile(context, trId).exists()
                                }
                                fun launchTranslation(item: com.pictag.app.data.MediaItem, forceRefresh: Boolean) {
                                    val id = item.id
                                    if (id !in ggufHintIds) {
                                        ggufHintIds = ggufHintIds + id
                                        if (!MangaGgufTranslator.isInstalled(context)) {
                                            ggufHintVisibleId = id
                                        }
                                    }
                                    translationBusyIds = translationBusyIds + id
                                    translationJobs[id] = viewerScope.launch {
                                        try {
                                            val bmp = viewModel.loadFullImage(item.entity, maxSize = 2048)
                                            val result = if (bmp == null) {
                                                null
                                            } else {
                                                ImageTranslator.translate(
                                                    context = context,
                                                    mediaId = id,
                                                    bitmap = bmp,
                                                    apiConfig = translateApiConfig,
                                                    forceRefresh = forceRefresh,
                                                    onProgress = { p ->
                                                        translationProgress = id to p
                                                    },
                                                )
                                            }
                                            if (result == null || result.blocks.isEmpty()) {
                                                val msg = when {
                                                    result != null && result.detectedLines > 0 && !result.onlineError.isNullOrBlank() ->
                                                        "在线接口失败（${result.onlineError}），离线翻译未出结果"
                                                    result != null && result.detectedLines > 0 ->
                                                        "已识别到文字但翻译失败，请查看诊断日志或检查 API 配置"
                                                    else -> "未检测到英文或日文文字"
                                                }
                                                Toast.makeText(
                                                    context,
                                                    msg,
                                                    Toast.LENGTH_SHORT,
                                                ).show()
                                            } else {
                                                translations[id] = result
                                            }
                                        } catch (_: kotlinx.coroutines.CancellationException) {
                                            // 用户主动取消翻译
                                        } finally {
                                            translationJobs.remove(id)
                                            translationBusyIds = translationBusyIds - id
                                            translationCancellingIds = translationCancellingIds - id
                                            if (translationProgress?.first == id) {
                                                translationProgress = null
                                            }
                                        }
                                    }
                                }
                                IconButton(
                                    onClick = {
                                        val nowMs = android.os.SystemClock.uptimeMillis()
                                        if (nowMs - lastTranslateTapMs < 450L) return@IconButton
                                        lastTranslateTapMs = nowMs
                                        val item = trItem ?: return@IconButton
                                        if (item.type == "video") {
                                            Toast.makeText(context, "视频暂不支持翻译", Toast.LENGTH_SHORT).show()
                                            return@IconButton
                                        }
                                        val id = item.id
                                        if (translations.containsKey(id)) {
                                            translations.remove(id)
                                            Toast.makeText(context, "已关闭翻译", Toast.LENGTH_SHORT).show()
                                            return@IconButton
                                        }
                                        if (id in translationCancellingIds) {
                                            Toast.makeText(context, "正在取消翻译，请稍候…", Toast.LENGTH_SHORT).show()
                                            return@IconButton
                                        }
                                        if (translationJobs[id]?.isActive == true || id in translationBusyIds) {
                                            translationCancellingIds = translationCancellingIds + id
                                            translationJobs[id]?.cancel()
                                            if (translationProgress?.first == id) {
                                                translationProgress = null
                                            }
                                            Toast.makeText(context, "已取消翻译", Toast.LENGTH_SHORT).show()
                                            return@IconButton
                                        }
                                        launchTranslation(item, forceRefresh = false)
                                    },
                                ) {
                                    Icon(
                                        Icons.Default.Translate,
                                        contentDescription = "翻译图中的文字",
                                        tint = when {
                                            trOn -> MaterialTheme.colorScheme.primary
                                            trBusy -> MaterialTheme.colorScheme.tertiary
                                            else -> Color.White.copy(alpha = 0.72f)
                                        },
                                    )
                                }
                                if (trItem != null && trItem.type != "video" && (trOn || hasDiskCache) && !trBusy) {
                                    IconButton(
                                        onClick = {
                                            val nowMs = android.os.SystemClock.uptimeMillis()
                                            if (nowMs - lastTranslateTapMs < 450L) return@IconButton
                                            lastTranslateTapMs = nowMs
                                            translations.remove(trItem.id)
                                            Toast.makeText(context, "正在重新翻译当前图片…", Toast.LENGTH_SHORT).show()
                                            launchTranslation(trItem, forceRefresh = true)
                                        },
                                    ) {
                                        Icon(
                                            Icons.Default.Refresh,
                                            contentDescription = "重新翻译当前图片",
                                            tint = Color.White.copy(alpha = 0.85f),
                                        )
                                    }
                                }
                                // ── #9 「3D 空间」：真实深度图 + AGSL 分层视差 ──
                                val spatialOn = spatialEnabledIds.contains(current.id)
                                IconButton(
                                    onClick = {
                                        val item = current
                                        if (item.type == "video") {
                                            Toast.makeText(context, "视频暂不支持 3D 空间", Toast.LENGTH_SHORT).show()
                                            return@IconButton
                                        }
                                        val mediaId = item.id
                                        if (spatialEnabledIds.contains(mediaId)) {
                                            spatialEnabledIds.remove(mediaId)
                                            Toast.makeText(context, "已关闭 3D 空间", Toast.LENGTH_SHORT).show()
                                        } else {
                                            spatialEnabledIds.add(mediaId)
                                            if (!spatialController.isReady(mediaId)) {
                                                // 只在用户主动开启时触发深度推理
                                                spatialBusy = true
                                                spatialBusyId = mediaId
                                                viewerScope.launch {
                                                    try {
                                                        spatialController.ensureDepth(mediaId) {
                                                            viewModel.loadFullImage(item.entity, maxSize = 1024)
                                                        }
                                                    } finally {
                                                        if (spatialBusyId == mediaId) {
                                                            spatialBusy = false
                                                            spatialBusyId = null
                                                        }
                                                    }
                                                }
                                            } else {
                                                Toast.makeText(context, "3D 空间已开启", Toast.LENGTH_SHORT).show()
                                            }
                                        }
                                    },
                                ) {
                                    Icon(
                                        Icons.Default.ViewInAr,
                                        contentDescription = "3D 空间",
                                        tint = if (spatialOn) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            Color.White.copy(alpha = 0.72f)
                                        },
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        fitWidthMode = !fitWidthMode
                                        Toast.makeText(
                                            context,
                                            if (fitWidthMode) "已开启铺满屏宽" else "已切回适应屏幕",
                                            Toast.LENGTH_SHORT,
                                        ).show()
                                    },
                                ) {
                                    Icon(
                                        Icons.Default.FitScreen,
                                        contentDescription = if (fitWidthMode) "退出铺满宽" else "铺满屏幕宽度",
                                        tint = if (fitWidthMode) MaterialTheme.colorScheme.primary else Color.White,
                                    )
                                }
                            }
                        }
                        if (isVideoPage) {
                            IconButton(onClick = toggleOrientation) {
                                Icon(
                                    Icons.Default.ScreenRotation,
                                    contentDescription = if (isLandscape) "切换竖屏" else "切换横屏",
                                    tint = Color.White,
                                )
                            }
                        }
                        if (current != null) {
                            IconButton(onClick = { showRenameDialog = true }) {
                                Icon(
                                    Icons.Default.DriveFileRenameOutline,
                                    contentDescription = "重命名",
                                    tint = Color.White,
                                )
                            }
                            IconButton(onClick = { showInfo = true }) {
                                Icon(
                                    Icons.Default.Info,
                                    contentDescription = "媒体详情",
                                    tint = Color.White,
                                )
                            }
                        } else {
                            Spacer(Modifier.size(48.dp))
                        }
                    }
                }
                if (isVideoPage) {
                    Column(
                        modifier = Modifier
                            .align(Alignment.CenterHorizontally)
                            .padding(horizontal = 16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (exportState.running) {
                            ViewerPill {
                                Column(
                                    modifier = Modifier.widthIn(min = 180.dp, max = 320.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        exportState.label.ifBlank { "正在导出…" },
                                        color = Color.White,
                                        fontSize = 12.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    AntigravityProgressBar(
                                        progress = exportState.displayFraction,
                                        height = 6.dp,
                                    )
                                }
                            }
                        }
                        if (duplicateGroup.size > 1) {
                            ViewerPill(
                                onClick = {
                                    keepDuplicateId = current.id
                                    showDuplicates = true
                                },
                            ) {
                                Text(
                                    "发现 ${duplicateGroup.size} 个内容完全相同的文件",
                                    color = Color(0xFF8AB4F8),
                                    fontSize = 12.sp,
                                )
                            }
                        }
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = showChrome && current != null && dismissProgress == 0f,
            enter = fadeIn(tween(PicTagTokens.motionStandard)),
            exit = fadeOut(tween(PicTagTokens.motionStandard)),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            val item = current ?: return@AnimatedVisibility
            val hideFloatingTags = isVideoPage || diffLockActive || readMode == "webtoon" || readMode == "manga_rtl"
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(
                        if (hideFloatingTags) {
                            Modifier
                        } else {
                            Modifier.background(
                                Brush.verticalGradient(
                                    listOf(Color.Transparent, Color.Black.copy(alpha = 0.92f)),
                                ),
                            )
                        },
                    ),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (hideFloatingTags && !isVideoPage && exportState.running) {
                    ViewerPill {
                        Column(
                            modifier = Modifier.widthIn(min = 180.dp, max = 320.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                exportState.label.ifBlank { "正在导出…" },
                                color = Color.White,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            AntigravityProgressBar(
                                progress = exportState.displayFraction,
                                height = 6.dp,
                            )
                        }
                    }
                }
                if (!hideFloatingTags) {
                    Column(
                        modifier = Modifier
                            .widthIn(max = 840.dp)
                            .fillMaxWidth()
                            .heightIn(max = 220.dp)
                            .verticalScroll(detailsScrollState)
                            .padding(start = 20.dp, end = 20.dp, top = 12.dp),
                    ) {
                        if (exportState.running) {
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 10.dp),
                                colors = CardDefaults.cardColors(
                                    containerColor = Color.Black.copy(alpha = 0.72f),
                                ),
                            ) {
                                Column(
                                    modifier = Modifier.padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        exportState.label.ifBlank { "正在导出…" },
                                        color = Color.White,
                                        fontSize = 12.sp,
                                    )
                                    AntigravityProgressBar(
                                        progress = exportState.displayFraction,
                                        height = 6.dp,
                                    )
                                }
                            }
                        }
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            val ratingLabel = when {
                                item.entity.manualR18 != null -> if (item.isR18) "R18 · 手动" else "全年龄 · 手动"
                                item.entity.ratingReview && item.entity.ratingStale ->
                                    if (item.isR18) "待复核 · 上次 R18" else "待复核 · 上次全年龄"
                                item.entity.ratingReview -> "分级待复核"
                                item.isR18 -> "R18"
                                item.entity.tagStatus == "done" -> "全年龄"
                                else -> "分级未识别"
                            }
                            Surface(
                                onClick = { onToggleR18(item.id) },
                                shape = CircleShape,
                                color = if (item.isR18) {
                                    MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.9f)
                                } else {
                                    Color.White.copy(alpha = 0.14f)
                                },
                                modifier = Modifier.semantics {
                                    contentDescription = if (item.isR18) "$ratingLabel，改为全年龄" else "$ratingLabel，标为 R18"
                                },
                            ) {
                                Text(
                                    ratingLabel,
                                    style = PicTagType.condensedPill,
                                    color = if (item.isR18) MaterialTheme.colorScheme.onErrorContainer else Color.White.copy(alpha = 0.9f),
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                )
                            }
                            if (item.entity.manualR18 != null || item.entity.ratingReview) {
                                val manual = item.entity.manualR18 != null
                                val suggestion = when (item.entity.modelR18) {
                                    true -> "R18"
                                    false -> "全年龄"
                                    null -> "待复核"
                                }
                                Surface(
                                    onClick = {
                                        if (manual) viewModel.resetRating(item.id)
                                        else viewModel.setR18(listOf(item.id), false)
                                    },
                                    shape = CircleShape,
                                    color = Color.White.copy(alpha = 0.12f),
                                    modifier = Modifier.semantics {
                                        contentDescription = if (manual) "恢复自动分级，模型建议 $suggestion" else "确认为全年龄"
                                    },
                                ) {
                                    Text(
                                        if (manual) "恢复自动" else "确认为全年龄",
                                        color = Color.White,
                                        style = PicTagType.condensedPill,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                    )
                                }
                            }
                            if (item.tags.isEmpty()) {
                                Surface(
                                    onClick = { showTags = true },
                                    shape = RoundedCornerShape(50),
                                    color = Color.White.copy(alpha = 0.12f),
                                ) {
                                    Text(
                                        "添加标签",
                                        color = Color.White.copy(alpha = 0.85f),
                                        style = PicTagType.condensedPill,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                    )
                                }
                            } else {
                                val orderedTags = remember(item.tags, favoriteTags) {
                                    item.tags.sortedByDescending { it in favoriteTags }
                                }
                                val previewTagCount = 3
                                orderedTags.take(previewTagCount).forEach { tag ->
                                    val isFavTag = tag in favoriteTags
                                    val overlayColors = viewerTagOverlayColors(resolveTagVisualKind(tag, tagCatalog))
                                    Box {
                                        Surface(
                                            onClick = { activeTagMenu = tag },
                                            shape = CircleShape,
                                            color = when {
                                                activeTagMenu == tag -> MaterialTheme.colorScheme.primary.copy(alpha = 0.48f)
                                                isFavTag -> Color(0xFF8B5CF6).copy(alpha = 0.34f)
                                                overlayColors != null -> overlayColors.first
                                                else -> Color.White.copy(alpha = 0.14f)
                                            },
                                            border = BorderStroke(
                                                0.75.dp,
                                                when {
                                                    isFavTag -> Color(0xFFC4B5FD).copy(alpha = 0.48f)
                                                    overlayColors != null -> overlayColors.third
                                                    else -> Color.White.copy(alpha = 0.14f)
                                                },
                                            ),
                                        ) {
                                            Text(
                                                if (isFavTag) "★ $tag" else tag,
                                                color = when {
                                                    isFavTag -> Color.White.copy(alpha = 0.96f)
                                                    overlayColors != null -> overlayColors.second
                                                    else -> Color.White.copy(alpha = 0.95f)
                                                },
                                                style = PicTagType.condensedPill,
                                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                            )
                                        }
                                        ViewerTagMenu(
                                            expanded = activeTagMenu == tag,
                                            tag = tag,
                                            isFavorite = isFavTag,
                                            subtitle = enByZh[tag].orEmpty(),
                                            currentThreshold = tagCatalog?.byZh?.get(tag)?.let { rule ->
                                                tagThresholds[rule.id] ?: TagCatalog.defaultThreshold(rule)
                                            },
                                            onDismiss = { activeTagMenu = null },
                                            onToggleFavorite = {
                                                activeTagMenu = null
                                                onToggleTagFavorite(tag)
                                            },
                                            onFilterByTag = onFilterByTag?.let { filter ->
                                                {
                                                    activeTagMenu = null
                                                    filter(tag)
                                                }
                                            },
                                            onRemove = {
                                                activeTagMenu = null
                                                onToggleTag(item.id, tag)
                                                Toast.makeText(
                                                    context,
                                                    "已移除「$tag」，重新打标时不会再自动标回",
                                                    Toast.LENGTH_SHORT,
                                                ).show()
                                            },
                                            onAdjustThreshold = onAdjustTagThreshold?.let { adjust ->
                                                { delta, next ->
                                                    activeTagMenu = null
                                                    adjust(tag, delta)
                                                    Toast.makeText(
                                                        context,
                                                        "「$tag」阈值已调到 ${formatThreshold(next)}，" +
                                                            "之后的打标生效",
                                                        Toast.LENGTH_SHORT,
                                                    ).show()
                                                }
                                            },
                                            onOpenEditor = {
                                                activeTagMenu = null
                                                showTags = true
                                            },
                                        )
                                    }
                                }
                                if (item.tags.size > previewTagCount) {
                                    Surface(
                                        onClick = { showTags = true },
                                        shape = RoundedCornerShape(50),
                                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.35f),
                                    ) {
                                        Text(
                                            "+${item.tags.size - previewTagCount}",
                                            color = Color.White,
                                            style = PicTagType.monoNumber,
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                        )
                                    }
                                }
                            }
                        }
                        if (duplicateGroup.size > 1) {
                            TextButton(
                                onClick = {
                                    keepDuplicateId = item.id
                                    showDuplicates = true
                                },
                                contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp),
                            ) {
                                Text(
                                    "重复 · ${duplicateGroup.size} 项",
                                    color = Color(0xFF8AB4F8),
                                    style = PicTagType.condensedPill,
                                )
                            }
                        }
                        if (similarGroup.isNotEmpty()) {
                            TextButton(
                                onClick = {
                                    keepSimilarId = item.id
                                    showSimilar = true
                                },
                                contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp),
                            ) {
                                Text(
                                    "相似 · ${similarGroup.size} 项",
                                    color = Color(0xFFFACC15),
                                    style = PicTagType.condensedPill,
                                )
                            }
                        }
                        if (containingAlbums.isNotEmpty() || seriesCandidate != null) {
                            FlowRow(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                containingAlbums.forEach { album ->
                                    val idxInAlbum = album.itemIds.indexOf(item.id).coerceAtLeast(0)
                                    Box {
                                        Surface(
                                            onClick = { activeAlbumMenuId = album.id },
                                            shape = CircleShape,
                                            color = Color(0xFF38BDF8).copy(alpha = 0.24f),
                                            border = BorderStroke(0.75.dp, Color(0xFF7DD3FC).copy(alpha = 0.55f)),
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                            ) {
                                                Icon(
                                                    Icons.Default.FolderOpen,
                                                    contentDescription = null,
                                                    tint = Color(0xFFBAE6FD),
                                                    modifier = Modifier.size(13.dp),
                                                )
                                                Text(
                                                    "${album.name} (${idxInAlbum + 1}/${album.itemIds.size})",
                                                    color = Color(0xFFE0F2FE),
                                                    fontSize = 11.sp,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                        }
                                        DropdownMenu(
                                            expanded = activeAlbumMenuId == album.id,
                                            onDismissRequest = { activeAlbumMenuId = null },
                                        ) {
                                            DropdownMenuItem(
                                                text = { Text("按「${album.name}」页码连贯阅读 (${album.itemIds.size} 项)") },
                                                onClick = {
                                                    activeAlbumMenuId = null
                                                    if (album.itemIds.isNotEmpty()) {
                                                        onSwitchViewerIds(album.itemIds, current.id)
                                                    }
                                                },
                                            )
                                            DropdownMenuItem(
                                                text = { Text("前往「相册」查看此收藏夹") },
                                                onClick = {
                                                    activeAlbumMenuId = null
                                                    onJumpToAlbum(album.id)
                                                },
                                            )
                                        }
                                    }
                                }
                                seriesCandidate?.let { cluster ->
                                    Surface(
                                        onClick = { onOpenSeriesForMedia(item.id) },
                                        shape = CircleShape,
                                        color = Color(0xFFFACC15).copy(alpha = 0.22f),
                                        border = BorderStroke(0.75.dp, Color(0xFFFDE047).copy(alpha = 0.55f)),
                                    ) {
                                        Text(
                                            "✦ ${cluster.kind.badge} · ${cluster.items.size} 张",
                                            color = Color(0xFFFEF08A),
                                            fontSize = 11.sp,
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                if (diffLockActive && !isVideoPage && readMode != "webtoon" && activeIds.size >= 2) {
                    Surface(
                        shape = CircleShape,
                        color = Color(0xD90E121B),
                        border = BorderStroke(0.85.dp, Color.White.copy(alpha = 0.22f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            LazyRow(
                                state = diffBarListState,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                lazyRowItemsIndexed(activeIds, key = { _, id -> id }) { targetPage, _ ->
                                    val isSelectedSlot = activePageIndex == targetPage && !holdingOriginal
                                    val isAnchor = diffAnchorIndex == targetPage
                                    Surface(
                                        onClick = {
                                            holdingOriginal = false
                                            viewerScope.launch { pagerState.scrollToPage(targetPage) }
                                        },
                                        shape = CircleShape,
                                        color = when {
                                            isSelectedSlot -> MaterialTheme.colorScheme.primary
                                            isAnchor -> Color(0xFF22C55E).copy(alpha = 0.28f)
                                            else -> Color.White.copy(alpha = 0.14f)
                                        },
                                    ) {
                                        Text(
                                            if (isAnchor) "★${targetPage + 1}" else "${targetPage + 1}",
                                            color = if (isSelectedSlot) MaterialTheme.colorScheme.onPrimary else Color.White,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 12.sp,
                                            modifier = Modifier.padding(horizontal = 11.dp, vertical = 5.dp),
                                        )
                                    }
                                }
                            }
                            Surface(
                                onClick = {
                                    diffAnchorIndex = activePageIndex
                                    Toast.makeText(context, "已将第 ${activePageIndex + 1} 张设为基准原图", Toast.LENGTH_SHORT).show()
                                },
                                shape = CircleShape,
                                color = if (diffAnchorIndex == activePageIndex) {
                                    Color(0xFF22C55E).copy(alpha = 0.26f)
                                } else {
                                    Color.White.copy(alpha = 0.12f)
                                },
                            ) {
                                Text(
                                    if (diffAnchorIndex == activePageIndex) "基准图" else "设基准",
                                    color = Color.White,
                                    fontSize = 11.sp,
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                                )
                            }
                            Surface(
                                shape = CircleShape,
                                color = if (holdingOriginal) Color(0xFFFACC15) else Color(0xFFFACC15).copy(alpha = 0.25f),
                                modifier = Modifier.pointerInput(diffAnchorIndex) {
                                    detectTapGestures(
                                        onPress = {
                                            holdingOriginal = true
                                            tryAwaitRelease()
                                            holdingOriginal = false
                                        },
                                    )
                                },
                            ) {
                                Text(
                                    if (holdingOriginal) "正在看基准图" else "按住比对",
                                    color = if (holdingOriginal) Color.Black else Color(0xFFFEF08A),
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 11.sp,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                )
                            }
                        }
                    }
                }
                ViewerActionBar(
                    item = item,
                    solidBackground = isVideoPage || (hideFloatingTags && !diffLockActive),
                    onToggleFavorite = { onToggleFavorite(item.id) },
                    onAlbums = { showAlbums = true },
                    onTags = { showTags = true },
                    onCrop = if (!isVideoPage) ({ showCropOverlay = true }) else null,
                    onFindSimilar = if (!isVideoPage) ({ showAiSimilar = true }) else null,
                    onExport = { onExport(item) },
                    onTrash = { pendingTrashItem = item },
                    modifier = Modifier.onSizeChanged {
                        actionBarHeight = with(viewerDensity) { it.height.toDp() }
                    },
                )
            }
        }
    }

    if (showTags && current != null) {
        ModalBottomSheet(
            onDismissRequest = { showTags = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 16.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("编辑标签", style = MaterialTheme.typography.titleLarge)
                        Text(
                            "${current.name} · 已选 ${current.tags.size} 个",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    PrismaticActionButton(
                        text = "完成",
                        onClick = { showTags = false },
                    )
                }
                TagEditorContent(
                    enByZh = enByZh,
                    tagGroups = tagGroups,
                    tagCatalog = tagCatalog,
                    counts = tagCounts,
                    selectedTags = current.tags,
                    favoriteTags = favoriteTags,
                    onToggle = { tag -> onToggleTag(current.id, tag) },
                    onToggleFavorite = onToggleTagFavorite,
                    modifier = Modifier.heightIn(max = 500.dp),
                )
            }
        }
    }

    if (showAlbums && current != null) {
        var newAlbumName by remember { mutableStateOf("") }
        ModalBottomSheet(
            onDismissRequest = { showAlbums = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 18.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("加入收藏夹", style = MaterialTheme.typography.titleLarge)
                    PrismaticActionButton(
                        text = "完成",
                        onClick = { showAlbums = false },
                    )
                }
                if (onCreateAlbum != null) {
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
                                    onCreateAlbum(trimmed)
                                    newAlbumName = ""
                                }
                            },
                        ) {
                            Text("创建")
                        }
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
                            val checked = current.id in album.itemIds
                            Surface(
                                onClick = { onToggleAlbum(album.id, current.id) },
                                shape = RoundedCornerShape(PicTagTokens.radiusSmall),
                                color = if (checked) {
                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainer
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 3.dp),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Checkbox(
                                        checked = checked,
                                        onCheckedChange = {
                                            onToggleAlbum(album.id, current.id)
                                        },
                                    )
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

    if (showDuplicates && current != null && duplicateGroup.size > 1) {
        val selectedId = keepDuplicateId ?: current.id
        AlertDialog(
            onDismissRequest = { showDuplicates = false },
            title = { Text("内容完全相同 (${duplicateGroup.size} 项)") },
            text = {
                Column(
                    modifier = Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        "文件内容完全相同，保留选中项，其余移入回收站（$TRASH_RETENTION_DAYS 天内可恢复）。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    duplicateGroup.forEach { item ->
                        val isKeep = selectedId == item.id
                        val date = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
                            .format(Date(item.entity.takenAt))
                        Surface(
                            onClick = { keepDuplicateId = item.id },
                            shape = RoundedCornerShape(PicTagTokens.radiusMedium),
                            color = if (isKeep) {
                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerHigh
                            },
                            border = if (isKeep) {
                                BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
                            } else null,
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                RadioButton(
                                    selected = isKeep,
                                    onClick = { keepDuplicateId = item.id },
                                )
                                MediaThumb(
                                    item = item,
                                    viewModel = viewModel,
                                    modifier = Modifier
                                        .size(52.dp)
                                        .clip(RoundedCornerShape(8.dp)),
                                )
                                Column(modifier = Modifier.weight(1f).padding(horizontal = 10.dp)) {
                                    Text(
                                        if (item.id == current.id) "${item.name}（当前）" else item.name,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        "${item.entity.width}×${item.entity.height} · ${formatBytes(item.entity.sizeBytes)} · $date",
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                if (isKeep) {
                                    Surface(
                                        shape = CircleShape,
                                        color = MaterialTheme.colorScheme.primary,
                                    ) {
                                        Text(
                                            "保留",
                                            color = MaterialTheme.colorScheme.onPrimary,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val keep = keepDuplicateId ?: current.id
                        val removeIds = duplicateGroup.map { it.id }.filter { it != keep }
                        viewModel.moveToTrash(removeIds)
                        showDuplicates = false
                        if (current.id in removeIds) onClose()
                    },
                ) {
                    Text("保留选中项")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDuplicates = false }) {
                    Text("取消")
                }
            },
        )
    }

    if (showSimilar && current != null && !isVideoPage && similarGroup.isNotEmpty()) {
        val candidates = listOf(current to 100) + similarGroup.map { it.entity.toUi() to it.similarityPercent }
        val selectedId = keepSimilarId ?: current.id
        AlertDialog(
            onDismissRequest = { showSimilar = false },
            title = { Text("相似画面比对 (${candidates.size} 项)") },
            text = {
                Column(
                    modifier = Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        "保留清晰度更高的一份，其余移入回收站。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    candidates.forEach { (item, sim) ->
                        val isKeep = selectedId == item.id
                        val date = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
                            .format(Date(item.entity.takenAt))
                        Surface(
                            onClick = { keepSimilarId = item.id },
                            shape = RoundedCornerShape(PicTagTokens.radiusMedium),
                            color = if (isKeep) {
                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerHigh
                            },
                            border = if (isKeep) {
                                BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
                            } else null,
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                RadioButton(
                                    selected = isKeep,
                                    onClick = { keepSimilarId = item.id },
                                )
                                MediaThumb(
                                    item = item,
                                    viewModel = viewModel,
                                    modifier = Modifier
                                        .size(52.dp)
                                        .clip(RoundedCornerShape(8.dp)),
                                )
                                Column(modifier = Modifier.weight(1f).padding(horizontal = 10.dp)) {
                                    Text(
                                        if (item.id == current.id) "${item.name}（当前）" else "${item.name} · 约 $sim%",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        "${item.entity.width}×${item.entity.height} · ${formatBytes(item.entity.sizeBytes)} · $date",
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                if (isKeep) {
                                    Surface(
                                        shape = CircleShape,
                                        color = MaterialTheme.colorScheme.primary,
                                    ) {
                                        Text(
                                            "保留",
                                            color = MaterialTheme.colorScheme.onPrimary,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val keep = keepSimilarId ?: current.id
                        val removeIds = candidates.map { it.first.id }.filter { it != keep }
                        viewModel.moveToTrash(removeIds)
                        showSimilar = false
                        if (current.id in removeIds) onClose()
                    },
                ) {
                    Text("保留选中项")
                }
            },
            dismissButton = {
                TextButton(onClick = { showSimilar = false }) {
                    Text("取消")
                }
            },
        )
    }

    pendingTrashItem?.let { trashTarget ->
        AlertDialog(
            onDismissRequest = { pendingTrashItem = null },
            title = { Text("如何删除这张作品？") },
            text = {
                Text(
                    "「${trashTarget.name}」默认先移入回收站（$TRASH_RETENTION_DAYS 天内可恢复），" +
                        "也可直接永久销毁 App 内加密副本；系统相册里的原文件不受影响。",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingTrashItem = null
                        onTrashItem(trashTarget)
                    },
                ) { Text("移入回收站") }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = { pendingTrashItem = null }) { Text("取消") }
                    TextButton(
                        onClick = {
                            pendingTrashItem = null
                            pendingPermanentDeleteItem = trashTarget
                        },
                    ) { Text("直接彻底删除", color = MaterialTheme.colorScheme.error) }
                }
            },
        )
    }

    pendingPermanentDeleteItem?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingPermanentDeleteItem = null },
            title = { Text("确认永久彻底删除？") },
            text = {
                Text(
                    "「${target.name}」的 App 内加密文件、缩略图和标签将被立即永久销毁，" +
                        "无法从回收站恢复（相册原文件不受影响）。确定彻底删除吗？",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingPermanentDeleteItem = null
                        if (onPermanentDeleteItem != null) {
                            onPermanentDeleteItem(target)
                        } else {
                            viewModel.permanentlyDelete(listOf(target.id))
                        }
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
                TextButton(onClick = { pendingPermanentDeleteItem = null }) { Text("返回") }
            },
        )
    }

    if (showInfo && current != null) {
        MediaInfoDialog(
            item = current,
            albums = albums.filter { current.id in it.itemIds }.map { it.name },
            onToggleR18 = { onToggleR18(current.id) },
            onSetRating = { value -> viewModel.setR18(listOf(current.id), value) },
            onResetRating = { viewModel.resetRating(current.id) },
            onRename = {
                showInfo = false
                showRenameDialog = true
            },
            onDismiss = { showInfo = false },
        )
    }

    if (showRenameDialog && current != null) {
        SingleRenameDialog(
            currentName = current.name,
            onDismiss = { showRenameDialog = false },
            onConfirm = { newStem ->
                viewModel.renameMedia(current.id, newStem) { ok ->
                    if (ok) Toast.makeText(context, "已重命名", Toast.LENGTH_SHORT).show()
                }
                showRenameDialog = false
            },
        )
    }

    if (showCropOverlay && current != null) {
        ImageCropOverlay(
            item = current,
            viewModel = viewModel,
            onDismiss = { showCropOverlay = false },
            onSaved = { resultId, mode ->
                showCropOverlay = false
                if (mode == CropSaveMode.OVERWRITE) {
                    Toast.makeText(context, "已覆盖保存裁剪后的图片", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(context, "已另存为新图片并保留原图", Toast.LENGTH_SHORT).show()
                    val curPos = viewerIds.indexOf(current.id).coerceAtLeast(0)
                    val nextIds = viewerIds.toMutableList().apply {
                        if (resultId !in this) {
                            add((curPos + 1).coerceAtMost(size), resultId)
                        }
                    }
                    onSwitchViewerIds(nextIds, resultId)
                }
            },
        )
    }

    if (showAiSimilar && current != null && !isVideoPage) {
        SimilarMediaSheet(
            target = current,
            viewModel = viewModel,
            albums = albums,
            onJumpCompare = { items, idx ->
                showAiSimilar = false
                diffLockActive = albumContext != null
                diffAnchorIndex = idx
                onSwitchViewerIds(items.map { it.id }, items.getOrNull(idx)?.id ?: current.id)
            },
            onAddedToAlbum = { msg ->
                showAiSimilar = false
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            },
            onDismiss = { showAiSimilar = false },
        )
    }
}

/** 与 SettingsRepository.adjustTagThreshold 的夹取范围保持一致，仅用于菜单里的预览。 */
private const val TAG_THRESHOLD_MIN = 0.12f
private const val TAG_THRESHOLD_MAX = 0.92f
private const val TAG_THRESHOLD_RAISE = 0.08f
private const val TAG_THRESHOLD_LOWER = -0.06f

private fun formatThreshold(value: Float): String =
    String.format(Locale.US, "%.2f", value)

/**
 * 单图标签胶囊的反馈菜单：从此图移除并屏蔽、按误标/漏标微调该标签的全局阈值、
 * 或打开完整编辑器。[currentThreshold] 为 null 表示这是词库外的自定义标签，
 * 没有可调的模型阈值。
 */
@Composable
private fun ViewerTagMenu(
    expanded: Boolean,
    tag: String,
    isFavorite: Boolean,
    subtitle: String,
    currentThreshold: Float?,
    onDismiss: () -> Unit,
    onToggleFavorite: () -> Unit,
    onFilterByTag: (() -> Unit)?,
    onRemove: () -> Unit,
    onAdjustThreshold: ((delta: Float, next: Float) -> Unit)?,
    onOpenEditor: () -> Unit,
) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
            Text(tag, style = MaterialTheme.typography.titleSmall)
            val detail = buildString {
                if (subtitle.isNotBlank()) append(subtitle.replace('_', ' '))
                if (currentThreshold != null) {
                    if (isNotEmpty()) append(" · ")
                    append("当前阈值 ${formatThreshold(currentThreshold)}")
                }
            }
            if (detail.isNotEmpty()) {
                Text(
                    detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        HorizontalDivider()
        DropdownMenuItem(
            text = { Text(if (isFavorite) "取消喜欢该标签" else "★ 设为喜欢的标签") },
            onClick = onToggleFavorite,
        )
        if (onFilterByTag != null) {
            DropdownMenuItem(
                text = { Text("在图库中筛选「$tag」") },
                onClick = onFilterByTag,
            )
        }
        DropdownMenuItem(
            text = { Text("从此图移除并屏蔽自动再标") },
            onClick = onRemove,
        )
        if (currentThreshold != null && onAdjustThreshold != null) {
            val raised = (currentThreshold + TAG_THRESHOLD_RAISE)
                .coerceIn(TAG_THRESHOLD_MIN, TAG_THRESHOLD_MAX)
            val lowered = (currentThreshold + TAG_THRESHOLD_LOWER)
                .coerceIn(TAG_THRESHOLD_MIN, TAG_THRESHOLD_MAX)
            HorizontalDivider()
            DropdownMenuItem(
                text = { Text("太容易误标：提高阈值到 ${formatThreshold(raised)}") },
                enabled = raised > currentThreshold,
                onClick = { onAdjustThreshold(TAG_THRESHOLD_RAISE, raised) },
            )
            DropdownMenuItem(
                text = { Text("经常漏标：降低阈值到 ${formatThreshold(lowered)}") },
                enabled = lowered < currentThreshold,
                onClick = { onAdjustThreshold(TAG_THRESHOLD_LOWER, lowered) },
            )
        }
        HorizontalDivider()
        DropdownMenuItem(
            text = { Text("打开完整标签编辑器") },
            onClick = onOpenEditor,
        )
    }
}

@Composable
private fun MediaInfoDialog(
    item: MediaItem,
    albums: List<String>,
    onToggleR18: () -> Unit,
    onSetRating: (Boolean) -> Unit,
    onResetRating: () -> Unit,
    onRename: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val dateFmt = remember { SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("媒体详情") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        InfoFieldRow("文件名", item.name)
                    }
                    TextButton(onClick = onRename) { Text("重命名") }
                }
                InfoFieldRow(
                    "类型",
                    "${if (item.type == "video") "视频" else "图片"} · ${item.entity.mimeType}",
                )
                InfoFieldRow(
                    "分辨率",
                    if (item.entity.width > 0 && item.entity.height > 0) {
                        "${item.entity.width} × ${item.entity.height}"
                    } else {
                        "未知"
                    },
                )
                InfoFieldRow(
                    "存储模式",
                    if (item.entity.isExternalLink) {
                        "原位零复制索引（引用本机原文件 · 零额外媒介体积）"
                    } else {
                        "App 私有库分块加密 (AES-256-GCM)"
                    },
                )
                InfoFieldRow("文件大小", formatBytes(item.entity.sizeBytes))
                val sampling = remember(item.entity.sampledMsJson) {
                    runCatching {
                        val points = org.json.JSONArray(item.entity.sampledMsJson)
                        (0 until points.length()).map { points.getLong(it) }.distinct().sorted()
                    }.getOrDefault(emptyList())
                }
                if (sampling.isNotEmpty()) {
                    InfoFieldRow("已采样 ${sampling.size} 个位置", sampling.joinToString("、") { formatDuration(it) })
                }
                val catalog = TagCatalog.cachedOrNull()
                val byGroup = remember(item.tags, catalog) {
                    item.tags.groupBy { tag ->
                        when (catalog?.byZh?.get(tag)?.category) {
                            "人物与兽人", "动漫角色", "身体与服装", "姿势与表情" -> "角色与外貌服饰"
                            "行为与癖好" -> "XP 与玩法"
                            else -> "其他标签"
                        }
                    }
                }
                for ((group, labels) in byGroup) InfoFieldRow(group, labels.joinToString("、"))
                if (item.durationMs != null && item.durationMs > 0) {
                    InfoFieldRow("时长", formatDuration(item.durationMs))
                }
                if (item.entity.takenAt > 0) {
                    InfoFieldRow("拍摄/创建时间", dateFmt.format(Date(item.entity.takenAt)))
                }
                if (item.entity.importedAt > 0) {
                    InfoFieldRow("加密导入时间", dateFmt.format(Date(item.entity.importedAt)))
                }
                InfoFieldRow(
                    "SHA-256",
                    item.entity.contentHash?.let { "${it.take(16)}…" } ?: "待计算",
                    mono = true,
                )
                InfoFieldRow(
                    "感知哈希",
                    item.perceptualHash ?: "待生成",
                    mono = true,
                )
                InfoFieldRow(
                    "收藏夹",
                    if (albums.isEmpty()) "未加入" else albums.joinToString("、"),
                )
                InfoFieldRow(
                    "打标状态",
                    when (item.entity.tagStatus) {
                        "done" -> "已完成 (${item.tags.size} 个标签)"
                        "error" -> "识别失败"
                        else -> "未打标"
                    },
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("R18 分级标记", style = MaterialTheme.typography.titleSmall)
                        Text(
                            when {
                                item.entity.manualR18 != null -> if (item.isR18) "人工锁定为 R18" else "人工锁定为全年龄"
                                item.entity.ratingReview && item.entity.ratingStale ->
                                    "分级证据不足；当前显示的是上次结果（${if (item.isR18) "R18" else "全年龄"}），待复核"
                                item.entity.ratingReview -> "分级证据不足，待复核"
                                item.isR18 -> "当前为 R18 内容"
                                item.entity.tagStatus == "done" -> "全年龄"
                                else -> "待识别"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(checked = item.isR18, onCheckedChange = { onToggleR18() })
                }
                if (item.entity.manualR18 != null) {
                    TextButton(onClick = onResetRating) { Text("撤销人工分级") }
                } else if (item.entity.ratingReview) {
                    Row {
                        TextButton(onClick = { onSetRating(false) }) { Text("确认为全年龄") }
                        TextButton(onClick = { onSetRating(true) }) { Text("确认为 R18") }
                    }
                }
            }
        },
        dismissButton = {
            item.entity.contentHash?.let { fullHash ->
                TextButton(onClick = { copyToClipboard(context, fullHash) }) {
                    Text("复制哈希")
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        },
    )
}

@Composable
private fun InfoFieldRow(label: String, value: String, mono: Boolean = false) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            value,
            style = MaterialTheme.typography.bodySmall,
            fontFamily = if (mono) FontFamily.Monospace else FontFamily.Default,
        )
    }
}

@Composable
internal fun ViewerPage(
    item: MediaItem,
    isCurrent: Boolean,
    viewModel: GalleryViewModel,
    chromeVisible: Boolean,
    onChromeVisibleChange: (Boolean) -> Unit,
    holdChrome: Boolean,
    isLandscape: Boolean,
    onToggleOrientation: () -> Unit,
    fitWidthMode: Boolean,
    onZoomChange: (Boolean, Boolean) -> Unit,
    bottomInset: Dp,
    lockedDiffActive: Boolean = false,
    lockedScale: Float = 1f,
    lockedOffset: Offset = Offset.Zero,
    onLockedTransformChange: (Float, Offset) -> Unit = { _, _ -> },
    overrideBitmap: Bitmap? = null,
    mangaRtlEdges: Boolean = false,
    spatialEnabled: Boolean = false,
    depthBitmap: android.graphics.Bitmap? = null,
    translation: ImageTranslation? = null,
    onEdgePrev: () -> Unit = {},
    onEdgeNext: () -> Unit = {},
) {
    val currentChrome by rememberUpdatedState(chromeVisible)
    when {
        item.type == "video" && isCurrent -> VideoViewerPage(
            item = item,
            viewModel = viewModel,
            chromeVisible = chromeVisible,
            onChromeVisibleChange = onChromeVisibleChange,
            holdChrome = holdChrome,
            isLandscape = isLandscape,
            onToggleOrientation = onToggleOrientation,
            bottomInset = bottomInset,
        )
        item.type == "video" -> MediaThumb(
            item = item,
            viewModel = viewModel,
            modifier = Modifier.fillMaxSize(),
        )
        else -> ImageViewerPage(
            item = item,
            viewModel = viewModel,
            isCurrent = isCurrent,
            fitWidthMode = fitWidthMode,
            onTap = { onChromeVisibleChange(!currentChrome) },
            onZoomChange = onZoomChange,
            lockedDiffActive = lockedDiffActive,
            lockedScale = lockedScale,
            lockedOffset = lockedOffset,
            onLockedTransformChange = onLockedTransformChange,
            overrideBitmap = overrideBitmap,
            mangaRtlEdges = mangaRtlEdges,
            spatialEnabled = spatialEnabled,
            depthBitmap = depthBitmap,
            translation = translation,
            onEdgePrev = onEdgePrev,
            onEdgeNext = onEdgeNext,
        )
    }
}

@Composable
private fun WebtoonStripImage(
    item: MediaItem,
    viewModel: GalleryViewModel,
    onTap: () -> Unit,
    onDoubleTapReset: () -> Unit,
) {
    val contentRev = item.entity.encryptedName
    var preview by remember(item.id, item.entity.encryptedThumbName) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(item.id, item.entity.encryptedThumbName) {
        preview = viewModel.loadThumbnail(item.entity)
    }
    val bitmap by produceState<Bitmap?>(initialValue = null, item.id, contentRev) {
        value = viewModel.loadFullImage(item.entity, maxSize = 2048)
    }
    val active = bitmap ?: preview
    val ratio = remember(item.id, item.entity.width, item.entity.height, active) {
        val w = (active?.width ?: item.entity.width).coerceAtLeast(1).toFloat()
        val h = (active?.height ?: item.entity.height).coerceAtLeast(1).toFloat()
        (w / h).coerceIn(0.2f, 4.0f)
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(ratio)
            .pointerInput(item.id) {
                detectTapGestures(
                    onTap = { onTap() },
                    onDoubleTap = { onDoubleTapReset() },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        val imageBitmap = remember(active) { active?.asImageBitmap() }
        if (imageBitmap != null) {
            Image(
                bitmap = imageBitmap,
                contentDescription = item.name,
                contentScale = ContentScale.FillWidth,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            CircularProgressIndicator(
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(28.dp),
            )
        }
    }
}

@Composable
internal fun ViewerActionBar(
    item: MediaItem,
    solidBackground: Boolean,
    onToggleFavorite: () -> Unit,
    onAlbums: () -> Unit,
    onTags: () -> Unit,
    onCrop: (() -> Unit)? = null,
    onFindSimilar: (() -> Unit)? = null,
    onExport: () -> Unit,
    onTrash: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = CircleShape,
            color = Color(0xCC12151F),
            border = BorderStroke(0.85.dp, Color(0x2EFFFFFF)),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 5.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                ViewerAction(
                    icon = if (item.favorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                    label = if (item.favorite) "已收藏" else "收藏",
                    tint = if (item.favorite) Color(0xFFFF6B8B) else Color.White,
                    onClick = onToggleFavorite,
                )
                ViewerAction(Icons.Default.Collections, "收藏夹", onClick = onAlbums)
                ViewerAction(Icons.Default.LocalOffer, "标签", onClick = onTags)
                if (onCrop != null) {
                    ViewerAction(Icons.Default.Crop, "裁剪", onClick = onCrop)
                }
                if (item.type == "image" && onFindSimilar != null) {
                    ViewerAction(Icons.Default.AutoAwesome, "相似", onClick = onFindSimilar)
                }
                ViewerAction(Icons.Default.Upload, "导出", onClick = onExport)
                ViewerAction(Icons.Default.Delete, "删除", tint = Color(0xFFFF7A88), onClick = onTrash)
            }
        }
    }
}

@Composable
internal fun ViewerAction(
    icon: ImageVector,
    label: String,
    tint: Color = Color.White,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .clip(MaterialTheme.shapes.small)
            .clickable(role = Role.Button, onClick = onClick)
            .widthIn(min = 40.dp)
            .heightIn(min = 54.dp)
            .padding(horizontal = 3.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
        Text(
            label,
            color = Color.White.copy(alpha = 0.9f),
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.padding(top = 3.dp),
        )
    }
}

@Composable
internal fun ImageViewerPage(
    item: MediaItem,
    viewModel: GalleryViewModel,
    isCurrent: Boolean,
    fitWidthMode: Boolean,
    onTap: () -> Unit,
    onZoomChange: (isZoomed: Boolean, canSwipeHorizontal: Boolean) -> Unit,
    lockedDiffActive: Boolean = false,
    lockedScale: Float = 1f,
    lockedOffset: Offset = Offset.Zero,
    onLockedTransformChange: (Float, Offset) -> Unit = { _, _ -> },
    overrideBitmap: Bitmap? = null,
    mangaRtlEdges: Boolean = false,
    spatialEnabled: Boolean = false,
    depthBitmap: Bitmap? = null,
    translation: ImageTranslation? = null,
    onEdgePrev: () -> Unit = {},
    onEdgeNext: () -> Unit = {},
) {
    val contentRev = item.entity.encryptedName
    var loading by remember(item.id, contentRev) { mutableStateOf(true) }
    var preview by remember(item.id, item.entity.encryptedThumbName) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(item.id, item.entity.encryptedThumbName) {
        preview = viewModel.loadThumbnail(item.entity)
    }
    val bitmap by produceState<Bitmap?>(initialValue = null, item.id, contentRev) {
        loading = true
        value = viewModel.loadFullImage(item.entity, maxSize = 2560)
        loading = false
    }
    var scale by remember(item.id, contentRev) { mutableStateOf(1f) }
    var offset by remember(item.id, contentRev) { mutableStateOf(Offset.Zero) }
    val activeScale = if (lockedDiffActive) lockedScale else scale
    val activeOffset = if (lockedDiffActive) lockedOffset else offset
    // 手势协程里要读"当下"的缩放值（activeScale 是组合期 val，协程会捕获旧值）。
    val latestActiveScale by rememberUpdatedState(activeScale)
    var lastDoubleTapAtMs by remember { mutableLongStateOf(0L) }
    val hiResBitmap by produceState<Bitmap?>(initialValue = null, item.id, contentRev, activeScale > 1.35f) {
        if (activeScale > 1.35f) {
            value = viewModel.loadFullImage(item.entity, maxSize = 4096)
        }
    }
    var boxSize by remember { mutableStateOf(IntSize.Zero) }
    // 译文层的交互状态全部收在图页本体：覆盖层只负责画，不接手势。
    var translationPeek by remember(item.id) { mutableStateOf(false) }
    var selectedTranslationBlock by remember(item.id) { mutableStateOf<com.pictag.app.data.TranslatedBlock?>(null) }
    val currentTranslation by rememberUpdatedState(translation)
    val zoomScope = rememberCoroutineScope()
    val currentOnTap by rememberUpdatedState(onTap)
    val currentOnEdgePrev by rememberUpdatedState(onEdgePrev)
    val currentOnEdgeNext by rememberUpdatedState(onEdgeNext)
    val currentLockedScale by rememberUpdatedState(lockedScale)
    val currentLockedOffset by rememberUpdatedState(lockedOffset)
    val currentOnLockedTransform by rememberUpdatedState(onLockedTransformChange)
    val isGif = remember(item.id, item.entity.mimeType, item.name) {
        item.entity.mimeType.equals("image/gif", ignoreCase = true) ||
            item.name.endsWith(".gif", ignoreCase = true)
    }
    val animatedDrawable by produceState<AnimatedImageDrawable?>(
        initialValue = null,
        item.id,
        contentRev,
        isGif,
        overrideBitmap == null,
    ) {
        if (!isGif || overrideBitmap != null) {
            value = null
            return@produceState
        }
        val bytes = viewModel.loadAnimatedGifBytes(item.entity)
        if (bytes == null) {
            value = null
            return@produceState
        }
        value = withContext(Dispatchers.IO) {
            runCatching {
                val src = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
                ImageDecoder.decodeDrawable(src) as? AnimatedImageDrawable
            }.getOrNull()
        }
    }
    DisposableEffect(animatedDrawable, isCurrent) {
        val drawable = animatedDrawable
        if (drawable != null && isCurrent) {
            drawable.start()
        } else {
            drawable?.stop()
        }
        onDispose { drawable?.stop() }
    }
    val image = overrideBitmap ?: hiResBitmap ?: bitmap ?: preview
    val imgW = (animatedDrawable?.intrinsicWidth?.takeIf { it > 0 } ?: image?.width ?: item.entity.width)
        .coerceAtLeast(1)
        .toFloat()
    val imgH = (animatedDrawable?.intrinsicHeight?.takeIf { it > 0 } ?: image?.height ?: item.entity.height)
        .coerceAtLeast(1)
        .toFloat()
    val baseFitScale = if (boxSize.width > 0 && boxSize.height > 0) {
        minOf(boxSize.width.toFloat() / imgW, boxSize.height.toFloat() / imgH)
    } else {
        1f
    }
    val fittedW = imgW * baseFitScale
    val fittedH = imgH * baseFitScale
    val fillWidthScale = if (fittedW > 0f && boxSize.width > 0) {
        (boxSize.width.toFloat() / fittedW).coerceAtLeast(1f)
    } else {
        1f
    }
    val maxScale = maxOf(10f, fillWidthScale * 2.5f)

    fun maxOffsetFor(s: Float): Offset {
        val mx = ((fittedW * s - boxSize.width.toFloat()) / 2f).coerceAtLeast(0f)
        val my = ((fittedH * s - boxSize.height.toFloat()) / 2f).coerceAtLeast(0f)
        return Offset(mx, my)
    }

    fun clamp(target: Offset, s: Float): Offset {
        val m = maxOffsetFor(s)
        return Offset(target.x.coerceIn(-m.x, m.x), target.y.coerceIn(-m.y, m.y))
    }

    fun applyTransform(nextScale: Float, nextOffset: Offset) {
        if (lockedDiffActive) {
            currentOnLockedTransform(nextScale, nextOffset)
        } else {
            scale = nextScale
            offset = nextOffset
        }
    }

    fun animateZoom(targetScale: Float, targetOffset: Offset) {
        val startScale = activeScale
        val startOffset = activeOffset
        zoomScope.launch {
            animate(0f, 1f, animationSpec = tween(PicTagTokens.motionStandard)) { t, _ ->
                applyTransform(
                    startScale + (targetScale - startScale) * t,
                    startOffset + (targetOffset - startOffset) * t,
                )
            }
        }
    }

    LaunchedEffect(fitWidthMode, isCurrent, boxSize, fillWidthScale, fittedH, lockedDiffActive) {
        if (lockedDiffActive || !isCurrent || boxSize.width == 0 || boxSize.height == 0) return@LaunchedEffect
        if (fitWidthMode && fillWidthScale > 1.02f) {
            val topY = ((fittedH * fillWidthScale - boxSize.height.toFloat()) / 2f).coerceAtLeast(0f)
            scale = fillWidthScale
            offset = Offset(0f, topY)
        } else if (!fitWidthMode && scale > 1.01f) {
            animateZoom(1f, Offset.Zero)
        }
    }

    val isZoomed = activeScale > 1.01f
    val maxXAtScale = maxOffsetFor(activeScale).x
    val canSwipeHorizontal = !isZoomed || maxXAtScale <= 2f
    LaunchedEffect(isZoomed, canSwipeHorizontal, isCurrent) {
        if (isCurrent) onZoomChange(isZoomed, canSwipeHorizontal)
    }
    LaunchedEffect(isCurrent, fitWidthMode, lockedDiffActive) {
        if (!lockedDiffActive && !isCurrent && !fitWidthMode) {
            scale = 1f
            offset = Offset.Zero
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onSizeChanged { boxSize = it }
            .pointerInput(
                item.id,
                contentRev,
                boxSize,
                fittedW,
                fittedH,
                maxScale,
                fillWidthScale,
                lockedDiffActive,
                mangaRtlEdges,
            ) {
                detectTapGestures(
                    onPress = {
                        // 长按才临时看原图（短按不能闪一下译文层）。
                        val peekJob = zoomScope.launch {
                            delay(280)
                            if (currentTranslation != null) translationPeek = true
                        }
                        tryAwaitRelease()
                        peekJob.cancel()
                        translationPeek = false
                    },
                    onTap = { tap ->
                        // 先判译文框：只有**点进气泡内部**才弹对照卡片，
                        // 其它任何位置一律走「切换沉浸模式」的原逻辑。
                        val tr = currentTranslation
                        val hit = tr?.let { t ->
                            hitTestBlock(
                                translation = t,
                                imageRect = SpatialGeometry.fitRect(
                                    size.width.toFloat(),
                                    size.height.toFloat(),
                                    t.imageWidth.coerceAtLeast(1),
                                    t.imageHeight.coerceAtLeast(1),
                                ),
                                x = tap.x,
                                y = tap.y,
                            )
                        }
                        if (hit != null) {
                            selectedTranslationBlock = hit
                        } else {
                            selectedTranslationBlock = null
                            if (mangaRtlEdges && activeScale <= 1.01f && size.width > 0) {
                                val ratioX = tap.x / size.width.toFloat()
                                when {
                                    ratioX >= 0.72f -> currentOnEdgeNext()
                                    ratioX <= 0.28f -> currentOnEdgePrev()
                                    else -> currentOnTap()
                                }
                            } else {
                                currentOnTap()
                            }
                        }
                    },
                    onDoubleTap = { tap ->
                        selectedTranslationBlock = null
                        // 必须读最新值：activeScale 是组合期算出的普通 val，
                        // 而 pointerInput 的协程只会在 key 变化时重建，直接读会拿到旧值。
                        val nowScale = latestActiveScale
                        if (nowScale > 1.01f) {
                            lastDoubleTapAtMs = System.currentTimeMillis()
                            animateZoom(1f, Offset.Zero)
                        } else {
                            val target = maxOf(2.5f, fillWidthScale).coerceAtMost(maxScale)
                            val center = Offset(size.width / 2f, size.height / 2f)
                            lastDoubleTapAtMs = System.currentTimeMillis()
                            animateZoom(target, clamp((center - tap) * (target - 1f), target))
                        }
                    },
                )
            }
            .pointerInput(item.id, contentRev, boxSize, fittedW, fittedH, maxScale, lockedDiffActive) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.count { it.pressed }
                        val curScale = if (lockedDiffActive) currentLockedScale else scale
                        val curOffset = if (lockedDiffActive) currentLockedOffset else offset
                        if (pressed >= 2 || curScale > 1.01f) {
                            val zoom = event.calculateZoom()
                            val pan = event.calculatePan()
                            val centroid = event.calculateCentroid(useCurrent = false)
                            val center = Offset(size.width / 2f, size.height / 2f)
                            val newScale = (curScale * zoom).coerceIn(1f, maxScale)
                            val mx = ((fittedW * newScale - size.width.toFloat()) / 2f).coerceAtLeast(0f)
                            if (pressed == 1 && zoom == 1f && mx <= 2f && !lockedDiffActive && abs(pan.x) > abs(pan.y) * 1.35f) {
                                break
                            }
                            val anchored = if (centroid == Offset.Unspecified) {
                                curOffset + pan
                            } else {
                                centroid + pan - center - (centroid - center - curOffset) * (newScale / curScale)
                            }
                            applyTransform(newScale, clamp(anchored, newScale))
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                    val endScale = if (lockedDiffActive) currentLockedScale else scale
                    // 双击缩放是动画进行的，不能被这个并行手势的"收尾归零"立刻抹掉——
                    // 旧实现正是这样把双击放大吞掉的（表现为"双击无效"）。
                    val justDoubleTapped = System.currentTimeMillis() - lastDoubleTapAtMs < 400L
                    if (endScale < 1.01f && !justDoubleTapped) {
                        applyTransform(1f, Offset.Zero)
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        val activeGif = animatedDrawable
        val imageBitmap = remember(image) { image?.asImageBitmap() }
        val densityPx = LocalDensity.current.density
        // 陀螺仪视差**只在 3D 空间开启时**才注册监听：默认视图必须完全静止，
        // 关掉顶部「3D 空间」按钮即立刻注销传感器（省电、防发热）。
        val gyroTilt = rememberGyroParallax(
            enabled = spatialEnabled && isCurrent && activeScale <= 1.05f && !lockedDiffActive,
            resetKey = item.id,
        )
        val maxShiftPx = 12f * densityPx
        // 手指拖出来的视角偏移（与陀螺仪叠加），换图时归零。
        var dragTilt by remember(item.id) { mutableStateOf(Offset.Zero) }
        if (activeGif != null && overrideBitmap == null) {
            AndroidView(
                factory = { ctx ->
                    ImageView(ctx).apply {
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        adjustViewBounds = false
                    }
                },
                update = { iv ->
                    if (iv.drawable !== activeGif) {
                        iv.setImageDrawable(activeGif)
                    }
                    if (isCurrent) {
                        activeGif.start()
                    } else {
                        activeGif.stop()
                    }
                },
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = activeScale
                        scaleY = activeScale
                        // 未开启 3D 时位移/旋转一律为 0：默认视图是静止原图。
                        translationX = activeOffset.x + if (spatialEnabled) gyroTilt.shiftXFraction * maxShiftPx else 0f
                        translationY = activeOffset.y + if (spatialEnabled) gyroTilt.shiftYFraction * maxShiftPx else 0f
                        rotationX = if (spatialEnabled) gyroTilt.rotationX else 0f
                        rotationY = if (spatialEnabled) gyroTilt.rotationY else 0f
                        cameraDistance = 18f * densityPx
                    },
            )
        } else if (imageBitmap != null) {
            // ── #9 3D 空间：真实深度图 + AGSL 分层视差 ──────────────────
            // 冲突保护：放大 / 差分锁定 / GIF / 视频 一律退回平面渲染。
            val spatialUsable = spatialEnabled &&
                isCurrent &&
                !lockedDiffActive &&
                activeScale <= 1.01f &&
                overrideBitmap == null &&
                depthBitmap != null
            if (spatialUsable) {
                // 手指轻拖也能推视角：陀螺仪缺失/未授权时 3D 仍然可玩，
                // 而且拖动比晃动更容易让人「看到」前后景错位。
                val tiltX = (gyroTilt.shiftXFraction + dragTilt.x).coerceIn(-1f, 1f)
                val tiltY = (gyroTilt.shiftYFraction + dragTilt.y).coerceIn(-1f, 1f)
                val spatialConfig = remember(tiltX, tiltY) {
                    // 位移不再由「视差像素量」控制：倾斜 → 轨道角（±6°），
                    // 深度 → 顶点 Z 隆起，透视投影自然产生前后景分离。
                    SpatialRenderConfig(tiltX = tiltX, tiltY = tiltY)
                }
                // 内部已做三重兜底（API/编译/绘制异常），任何失败都会退回原图，不会黑屏。
                SpatialImageView(
                    image = imageBitmap,
                    depthBitmap = depthBitmap,
                    config = spatialConfig,
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(item.id) {
                            detectDragGestures { change, drag ->
                                change.consume()
                                dragTilt = Offset(
                                    (dragTilt.x + drag.x / (size.width * 0.30f)).coerceIn(-1f, 1f),
                                    (dragTilt.y + drag.y / (size.height * 0.30f)).coerceIn(-1f, 1f),
                                )
                            }
                        },
                )
            } else {
                Image(
                    bitmap = imageBitmap,
                    contentDescription = item.name,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            scaleX = activeScale
                            scaleY = activeScale
                            // 未开启 3D（含深度图尚未就绪、已放大、差分锁定）时：
                            // 不倾斜、不位移，画面是静止原图。
                            translationX = activeOffset.x + if (spatialEnabled) gyroTilt.shiftXFraction * maxShiftPx else 0f
                            translationY = activeOffset.y + if (spatialEnabled) gyroTilt.shiftYFraction * maxShiftPx else 0f
                            rotationX = if (spatialEnabled) gyroTilt.rotationX else 0f
                            rotationY = if (spatialEnabled) gyroTilt.rotationY else 0f
                            cameraDistance = 18f * densityPx
                        },
                )
            }
            if (bitmap == null && hiResBitmap == null && loading) {
                CircularProgressIndicator(
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.align(Alignment.Center).size(32.dp),
                )
            }
            // 第 6 批：原位译文层（纯绘制；点击/长按由本页手势统一处理）
            val activeTranslation = translation
            if (activeTranslation != null && activeTranslation.blocks.isNotEmpty() &&
                !lockedDiffActive && isCurrent
            ) {
                TranslationPageOverlay(
                    translation = activeTranslation,
                    imageWidth = imageBitmap.width,
                    imageHeight = imageBitmap.height,
                    modifier = Modifier.fillMaxSize(),
                    peeking = translationPeek,
                    selected = selectedTranslationBlock,
                    onDismissSelected = { selectedTranslationBlock = null },
                )
            }
        } else if (loading) {
            CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
        } else {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(
                    Icons.Default.Photo,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.6f),
                    modifier = Modifier.size(48.dp),
                )
                Text("无法解密或读取这张图片", color = Color.White.copy(alpha = 0.7f))
            }
        }
    }
}

@Composable
internal fun VideoViewerPage(
    item: MediaItem,
    viewModel: GalleryViewModel,
    chromeVisible: Boolean,
    onChromeVisibleChange: (Boolean) -> Unit,
    holdChrome: Boolean,
    isLandscape: Boolean,
    onToggleOrientation: () -> Unit,
    bottomInset: Dp = 0.dp,
) {
    var loading by remember(item.id) { mutableStateOf(true) }
    var progress by remember(item.id) { mutableStateOf(0f) }
    var preview by remember(item.id) { mutableStateOf<Bitmap?>(null) }
    var attempt by remember(item.id) { mutableStateOf(0) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(item.id) {
        preview = viewModel.loadThumbnail(item.entity)
    }
    var compatible by remember(item.id, attempt) { mutableStateOf(false) }
    var shortCompat by remember(item.id, attempt) { mutableStateOf(false) }
    val canTryShortCompat = !item.entity.isExternalLink &&
        com.pictag.app.data.ShortVideoRemuxPolicy.acceptsSource(item.entity.sizeBytes, item.entity.durationMs)
    val requestShortCompat: (() -> Unit)? = if (canTryShortCompat && !shortCompat) ({
        loading = true
        shortCompat = true
    }) else null
    var videoSource by remember(item.id, attempt, compatible, shortCompat) { mutableStateOf<PlaybackVideoSource?>(null) }
    var loadError by remember(item.id, attempt, compatible, shortCompat) { mutableStateOf("无法读取视频文件") }
    LaunchedEffect(item.id, attempt, compatible, shortCompat) {
        loading = true
        progress = 0f
        val opened = try {
            if (shortCompat) {
                viewModel.remuxSilentShortVideoForPlayback(item.entity).also {
                    if (it == null) loadError = "短片兼容播放未能打开原视频"
                }
            } else if (compatible) viewModel.openVideoDescriptor(item.entity) { progress = it }
            else viewModel.prepareVideoSource(item.entity) { progress = it }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            loadError = when {
                failure.message?.contains("ENOSPC") == true -> "临时存储空间不足，无法准备视频"
                item.entity.isExternalLink -> "无法读取原视频，请检查文件和访问权限"
                else -> "读取或解密视频失败，请检查文件完整性"
            }
            null
        }
        videoSource = opened
        loading = false
        if (opened != null) {
            try {
                kotlinx.coroutines.awaitCancellation()
            } finally {
                opened.close()
            }
        }
    }
    val previewBitmap = remember(preview) { preview?.asImageBitmap() }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
        contentAlignment = Alignment.Center,
    ) {
        val activeSource = videoSource
        if (activeSource != null) {
            key(item.id, activeSource) {
                VideoPlayer(
                    source = activeSource,
                    onCompatibilityNeeded = { compatible = true },
                    preferMedia3 = !compatible && !shortCompat,
                    onShortCompatRequested = requestShortCompat,
                    preview = preview,
                    chromeVisible = chromeVisible,
                    onChromeVisibleChange = onChromeVisibleChange,
                    holdChrome = holdChrome,
                    isLandscape = isLandscape,
                    onToggleOrientation = onToggleOrientation,
                    bottomInset = bottomInset,
                    onCaptureFrame = { bmp, posMs ->
                        viewModel.saveCapturedVideoFrame(item.id, bmp, posMs) { savedId ->
                            scope.launch(Dispatchers.Main) {
                                Toast.makeText(
                                    context,
                                    if (savedId != null) "已将当前帧加密入库并开始AI识图" else "截帧保存失败",
                                    Toast.LENGTH_SHORT,
                                ).show()
                            }
                        }
                    },
                )
            }
        } else if (loading) {
            previewBitmap?.let { bmp ->
                Image(
                    bitmap = bmp,
                    contentDescription = item.name,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.45f)),
                )
            }
            ViewerPill {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (progress > 0f) {
                        CircularProgressIndicator(
                            progress = { progress },
                            color = MaterialTheme.colorScheme.primary,
                            trackColor = Color.White.copy(alpha = 0.2f),
                            strokeWidth = 3.dp,
                            modifier = Modifier.size(22.dp),
                        )
                    } else {
                        CircularProgressIndicator(
                            color = MaterialTheme.colorScheme.primary,
                            strokeWidth = 3.dp,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    Text(
                        when {
                            shortCompat -> "正在准备短片兼容播放…"
                            compatible -> "正在切换兼容播放 ${(progress * 100).toInt()}%"
                            else -> "正在准备视频 ${(progress * 100).toInt()}%"
                        },
                        color = Color.White.copy(alpha = 0.9f),
                        fontSize = 13.sp,
                        modifier = Modifier.padding(start = 10.dp),
                    )
                }
            }
        } else {
            ViewerErrorMessage(
                text = loadError,
                onRetry = { attempt++ },
                onCompatibility = requestShortCompat,
            )
        }
    }
}
