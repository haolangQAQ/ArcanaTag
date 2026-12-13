package com.pictag.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pictag.app.GalleryViewModel
import com.pictag.app.data.MediaItem
import com.pictag.app.data.TRASH_RETENTION_DAYS
import com.pictag.app.ui.theme.LocalPicTagAccents
import com.pictag.app.ui.theme.PicTagTokens

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TrashScreen(
    items: List<MediaItem>,
    viewModel: GalleryViewModel,
    layout: String,
    onLayoutChange: (String) -> Unit,
    gridColumns: Int = 3,
    onGridColumnsChange: (Int) -> Unit,
    retentionDays: Int = TRASH_RETENTION_DAYS,
    onBack: () -> Unit,
    isActivePage: Boolean,
    onSelectionModeChange: (Boolean) -> Unit,
    bottomNavSpace: Dp,
) {
    var selectionMode by remember { mutableStateOf(false) }
    var showDisplaySheet by remember { mutableStateOf(false) }
    val density = LocalDensity.current
    var actionBarHeight by remember { mutableStateOf(112.dp) }
    val selectedIds = remember { mutableStateListOf<Long>() }
    val trashGridState = rememberLazyGridState()
    val trashListState = rememberLazyListState()
    var showDeleteDialog by remember { mutableStateOf(false) }
    var showEmptyAllDialog by remember { mutableStateOf(false) }
    val accents = LocalPicTagAccents.current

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

    LaunchedEffect(Unit) {
        viewModel.cleanupTrash()
    }

    LaunchedEffect(items) {
        if (items.isEmpty() && selectionMode) clearSelection()
    }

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
                    shadowElevation = 8.dp,
                    border = BorderStroke(1.dp, prismaticBorderBrush(0.75f)),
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
                        TextButton(
                            onClick = {
                                // 反选：只对当前回收站列表取补集
                                val next = SelectionOps.invert(selectedIds.toSet(), items.map { it.id })
                                selectedIds.clear()
                                selectedIds.addAll(next)
                            },
                        ) { Text("反选") }
                        TextButton(
                            onClick = {
                                if (items.isNotEmpty() && selectedIds.size == items.size) {
                                    selectedIds.clear()
                                } else {
                                    selectedIds.clear()
                                    selectedIds.addAll(items.map { it.id })
                                }
                            },
                        ) {
                            Text(
                                if (items.isNotEmpty() && selectedIds.size == items.size) {
                                    "取消全选"
                                } else {
                                    "全选"
                                },
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                }
            } else {
                AtelierTopBar(
                    title = "加密回收站",
                    subtitle = "${items.size} 项 · $retentionDays 天后自动彻底清除",
                    onBack = onBack,
                    actions = {
                        if (items.isNotEmpty()) {
                            TextButton(onClick = { showEmptyAllDialog = true }) {
                                Text("清空", color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold)
                            }
                        }
                        IconButton(onClick = { selectionMode = true }, enabled = items.isNotEmpty()) {
                            Icon(Icons.Default.Checklist, contentDescription = "多选")
                        }
                        IconButton(onClick = { showDisplaySheet = true }) {
                            Icon(Icons.Default.Tune, contentDescription = "显示方式")
                        }
                    },
                )
            }

            val listPadding = PaddingValues(
                start = 14.dp,
                top = 8.dp,
                end = 14.dp,
                bottom = if (selectionMode) actionBarHeight + 18.dp else bottomNavSpace,
            )

            if (items.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 16.dp)
                        .padding(bottom = bottomNavSpace)
                        .verticalScroll(rememberScrollState()),
                    contentAlignment = Alignment.Center,
                ) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(PicTagTokens.radiusLarge),
                        color = MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.72f),
                        border = BorderStroke(1.dp, prismaticBorderBrush(0.55f)),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 240.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            AntigravityParticleField(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(240.dp),
                                intensity = 0.9f,
                                interactive = true,
                            )
                            Column(
                                modifier = Modifier
                                    .widthIn(max = 420.dp)
                                    .padding(24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Surface(
                                    modifier = Modifier.size(72.dp),
                                    shape = CircleShape,
                                    color = accents.glass,
                                    shadowElevation = 6.dp,
                                    border = BorderStroke(1.dp, prismaticBorderBrush(0.85f)),
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            Icons.Default.Delete,
                                            contentDescription = null,
                                            modifier = Modifier.size(32.dp),
                                            tint = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                }
                                Spacer(Modifier.height(14.dp))
                                Text(
                                    "回收站空间洁净",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                )
                                Text(
                                    "在图库中移除的加密媒体会暂存于此 $retentionDays 天，期间随时可无损恢复。",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontSize = 13.sp,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                                )
                            }
                        }
                    }
                }
            } else {
                AnimatedContent(
                    targetState = layout,
                    transitionSpec = {
                        fadeIn(tween(180)) togetherWith fadeOut(tween(PicTagTokens.motionFast))
                    },
                    label = "trashLayout",
                    modifier = Modifier.fillMaxSize(),
                ) { mode ->
                    Box(modifier = Modifier.fillMaxSize()) {
                    if (mode == "grid" || mode == "staggered") {
                        val dense = gridColumns >= 3
                        LazyVerticalGrid(
                            columns = GridCells.Fixed(gridColumns.coerceIn(2, 4)),
                            state = trashGridState,
                            contentPadding = if (dense) {
                                PaddingValues(
                                    start = 10.dp,
                                    top = 8.dp,
                                    end = 10.dp,
                                    bottom = if (selectionMode) actionBarHeight + 18.dp else bottomNavSpace,
                                )
                            } else {
                                listPadding
                            },
                            horizontalArrangement = Arrangement.spacedBy(if (dense) 6.dp else 12.dp),
                            verticalArrangement = Arrangement.spacedBy(if (dense) 6.dp else 12.dp),
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            itemsIndexed(
                                items,
                                key = { _, item -> item.id },
                                contentType = { _, item -> item.type },
                            ) { _, item ->
                                MediaCard(
                                    item = item,
                                    viewModel = viewModel,
                                    selectionMode = selectionMode,
                                    selected = item.id in selectedIds,
                                    onClick = {
                                        if (selectionMode) {
                                            toggleSelection(item.id)
                                        } else {
                                            startSelection(item.id)
                                        }
                                    },
                                    onLongClick = { startSelection(item.id) },
                                    onToggleFavorite = {},
                                    showFavorite = false,
                                    compactTile = dense,
                                )
                            }
                        }
                    } else {
                        LazyColumn(
                            state = trashListState,
                            contentPadding = listPadding,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            items(
                                items,
                                key = { it.id },
                                contentType = { it.type },
                            ) { item ->
                                MediaRow(
                                    item = item,
                                    viewModel = viewModel,
                                    selectionMode = selectionMode,
                                    selected = item.id in selectedIds,
                                    onClick = {
                                        if (selectionMode) {
                                            toggleSelection(item.id)
                                        } else {
                                            startSelection(item.id)
                                        }
                                    },
                                    onLongClick = { startSelection(item.id) },
                                    onToggleFavorite = {},
                                    showFavorite = false,
                                )
                            }
                        }
                    }
                    // 侧边快滑：网格与列表各自挂载，静止 8dp / 拖动 12dp / 热区 32dp
                    if (mode == "grid" || mode == "staggered") {
                        FastSideScrollbar(
                            state = trashGridState,
                            totalCount = items.size,
                            bottomPadding = if (selectionMode) actionBarHeight + 18.dp else bottomNavSpace,
                            modifier = Modifier.align(Alignment.CenterEnd),
                        )
                    } else {
                        FastSideScrollbar(
                            state = trashListState,
                            totalCount = items.size,
                            bottomPadding = if (selectionMode) actionBarHeight + 18.dp else bottomNavSpace,
                            modifier = Modifier.align(Alignment.CenterEnd),
                        )
                    }
                    }
                }
            }
        }

        if (selectionMode) {
            SelectionBar(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .onSizeChanged { actionBarHeight = with(density) { it.height.toDp() } },
                danger = {
                    SelectionAction(
                        Icons.Default.DeleteForever,
                        "彻底删除",
                        tint = MaterialTheme.colorScheme.error,
                        enabled = selectedIds.isNotEmpty(),
                    ) {
                        showDeleteDialog = true
                    }
                },
            ) {
                SelectionAction(Icons.Default.Restore, "恢复", enabled = selectedIds.isNotEmpty()) {
                    viewModel.restoreFromTrash(selectedIds.toList())
                    clearSelection()
                }
            }
        }
    }

    if (showDisplaySheet) {
        DisplayOptionsSheet(
            layout = layout,
            onLayoutChange = onLayoutChange,
            gridColumns = gridColumns,
            onGridColumnsChange = onGridColumnsChange,
            sortBy = null,
            sortAsc = false,
            onSortChange = null,
            onDismiss = { showDisplaySheet = false },
        )
    }

    if (showDeleteDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteDialog = false },
            title = { Text("彻底删除选中项") },
            text = {
                Text(
                    "将永久删除 App 内 ${selectedIds.size} 个加密副本，无法恢复。" +
                        "相册里的原文件不受影响。",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.permanentlyDelete(selectedIds.toList())
                        showDeleteDialog = false
                        clearSelection()
                    },
                ) { Text("彻底删除") }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteDialog = false }) { Text("取消") }
            },
        )
    }

    if (showEmptyAllDialog && items.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { showEmptyAllDialog = false },
            title = { Text("清空回收站？") },
            text = {
                Text(
                    "将永久删除回收站内全部 ${items.size} 个加密副本，无法恢复。" +
                        "系统相册里的原文件不受影响。",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.permanentlyDelete(items.map { it.id })
                        showEmptyAllDialog = false
                        clearSelection()
                    },
                ) { Text("全部彻底删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { showEmptyAllDialog = false }) { Text("取消") }
            },
        )
    }
}
