package com.pictag.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CollectionsBookmark
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pictag.app.GalleryViewModel
import com.pictag.app.data.Album
import com.pictag.app.data.MediaItem
import com.pictag.app.data.SimilarRecommendation
import com.pictag.app.data.toUi
import com.pictag.app.ui.theme.PicTagType
import kotlin.math.roundToInt

/** 单图找相似只展示角色／画风和视觉近似；构图差分在相册整理。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SimilarMediaSheet(
    target: MediaItem,
    viewModel: GalleryViewModel,
    albums: List<Album>,
    onJumpCompare: (List<MediaItem>, Int) -> Unit,
    onAddedToAlbum: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var selectedTab by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    val similarGridState = rememberLazyGridState()
    var styleHits by remember { mutableStateOf<List<SimilarRecommendation>>(emptyList()) }
    var visualHits by remember { mutableStateOf<List<SimilarRecommendation>>(emptyList()) }
    var multiSelectMode by remember { mutableStateOf(false) }
    val checkedIds = remember { mutableStateMapOf<Long, Boolean>() }
    var showCreateAlbumInput by remember { mutableStateOf(false) }
    var newAlbumName by remember { mutableStateOf("") }

    LaunchedEffect(target.id) {
        loading = true
        styleHits = viewModel.findSimilarByStyleOrCharacter(target.id, limit = 30)
        visualHits = viewModel.findSimilarMedia(target.entity, maxDistance = 2).map {
            SimilarRecommendation(it.entity, it.similarityPercent / 100f, "已复核局部结构")
        }
        loading = false
    }

    val activeHits = if (selectedTab == 0) styleHits else visualHits
    val activeSelectedIds = remember(checkedIds.size, checkedIds.toMap(), activeHits) {
        activeHits.map { it.entity.id }.filter { checkedIds[it] == true }
    }

    // 统一建夹结果：成功/部分成功才从候选移除，失败保留候选并展示原因（WP3 6.4）。
    val mergeResult by viewModel.albumMergeState.collectAsState()
    LaunchedEffect(mergeResult) {
        val result = mergeResult ?: return@LaunchedEffect
        if (result.message.isNotBlank()) onAddedToAlbum(result.message)
        if (result.status == com.pictag.app.data.AlbumMergeStatus.SUCCESS ||
            result.status == com.pictag.app.data.AlbumMergeStatus.PARTIAL
        ) {
            val movedIds = (listOf(target.id) + activeSelectedIds).toSet()
            when (selectedTab) {
                0 -> styleHits = styleHits.filterNot { it.entity.id in movedIds }
                else -> visualHits = visualHits.filterNot { it.entity.id in movedIds }
            }
            checkedIds.clear()
        }
        viewModel.clearAlbumMergeResult()
    }

    BackHandler(onBack = onDismiss)

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding(),
        ) {
            AtelierTopBar(
                title = "本地找相似作品",
                subtitle = target.name,
                onBack = onDismiss,
                actions = {
                    TextButton(
                        onClick = {
                            multiSelectMode = !multiSelectMode
                            if (!multiSelectMode) checkedIds.clear()
                        },
                    ) {
                        Text(if (multiSelectMode) "退出多选" else "多选入册", fontSize = 13.sp)
                    }
                },
            )
            Column(
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .widthIn(max = 840.dp)
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(horizontal = 16.dp),
            ) {

            TabRow(
                selectedTabIndex = selectedTab,
                containerColor = Color.Transparent,
            ) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    text = {
                        Text("同角色/画风", style = PicTagType.condensedPill, maxLines = 1)
                    },
                    icon = { Icon(Icons.Filled.Palette, contentDescription = null, modifier = Modifier.size(16.dp)) },
                )
                Tab(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    text = {
                        Text("视觉近似", style = PicTagType.condensedPill, maxLines = 1)
                    },
                    icon = { Icon(Icons.Filled.CheckCircle, contentDescription = null, modifier = Modifier.size(16.dp)) },
                )
            }

            Spacer(Modifier.height(10.dp))

            if (loading) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(220.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator()
                        Spacer(Modifier.height(10.dp))
                        Text("正在比对图库…", style = MaterialTheme.typography.bodySmall)
                    }
                }
            } else if (activeHits.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(200.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        if (selectedTab == 0) "未找到同角色或画风。完成打标后可再试。"
                        else "没有通过局部结构检查的近似图",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                Box(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .fillMaxWidth(),
                ) {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    state = similarGridState,
                    modifier = Modifier.fillMaxSize(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 10.dp),
                ) {
                    itemsIndexed(activeHits, key = { _, hit -> "${selectedTab}_${hit.entity.id}" }) { idx, hit ->
                        val item = remember(hit.entity.id) { hit.entity.toUi() }
                        val checked = checkedIds[hit.entity.id] == true
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            border = if (checked) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    if (multiSelectMode) {
                                        checkedIds[hit.entity.id] = !checked
                                    } else {
                                        val list = listOf(target) + activeHits.map { it.entity.toUi() }
                                        onJumpCompare(list, idx + 1)
                                    }
                                },
                        ) {
                            Column {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .aspectRatio(1f)
                                        .clip(RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp)),
                                ) {
                                    MediaThumb(
                                        item = item,
                                        viewModel = viewModel,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                    Surface(
                                        color = Color.Black.copy(alpha = 0.68f),
                                        shape = CircleShape,
                                        modifier = Modifier
                                            .align(Alignment.TopStart)
                                            .padding(5.dp),
                                    ) {
                                        Text(
                                            "${(hit.score * 100f).roundToInt().coerceIn(1, 99)}%",
                                            style = PicTagType.monoNumber.copy(fontSize = 10.sp),
                                            color = Color.White,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                        )
                                    }
                                    if (multiSelectMode) {
                                        Icon(
                                            imageVector = if (checked) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked,
                                            contentDescription = null,
                                            tint = if (checked) MaterialTheme.colorScheme.primary else Color.White,
                                            modifier = Modifier
                                                .align(Alignment.TopEnd)
                                                .padding(5.dp)
                                                .size(20.dp)
                                                .background(Color.Black.copy(alpha = 0.45f), CircleShape),
                                        )
                                    }
                                }
                                Text(
                                    item.name,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
                                )
                            }
                        }
                    }
                }
                    // 侧边快滑：查重/差分结果也可长距离下滑
                    FastSideScrollbar(
                        state = similarGridState,
                        totalCount = activeHits.size,
                        minItemCount = 6,
                        bottomPadding = 12.dp,
                        modifier = Modifier.align(Alignment.CenterEnd),
                    )
                }
            }

            if (multiSelectMode) {
                Spacer(Modifier.height(8.dp))
                val targetIds = (listOf(target.id) + activeSelectedIds).distinct()
                if (showCreateAlbumInput) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedTextField(
                            value = newAlbumName,
                            onValueChange = { newAlbumName = it },
                            placeholder = { Text("输入新收藏夹名称") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        Button(
                            enabled = newAlbumName.isNotBlank() && activeSelectedIds.isNotEmpty(),
                            onClick = {
                                val title = newAlbumName.trim()
                                viewModel.mergeSimilarIntoAlbum(
                                    targetAlbumId = null,
                                    name = title,
                                    orderedIds = targetIds,
                                )
                            },
                        ) {
                            Text("创建并加入")
                        }
                    }
                } else {
                    val visibleIds = activeHits.map { it.entity.id }
                    val currentSet = checkedIds.filterValues { it }.keys
                    val allSelected = SelectionOps.isAllSelected(currentSet, visibleIds)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedButton(
                            onClick = {
                                val next = SelectionOps.toggleSelectAll(currentSet, visibleIds)
                                visibleIds.forEach { id -> checkedIds[id] = id in next }
                            },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Text(if (allSelected) "取消全选" else "全选", maxLines = 1, softWrap = false)
                        }
                        OutlinedButton(
                            onClick = {
                                val next = SelectionOps.invert(currentSet, visibleIds)
                                visibleIds.forEach { id -> checkedIds[id] = id in next }
                            },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Text("反选", maxLines = 1, softWrap = false)
                        }
                        Button(
                            enabled = activeSelectedIds.isNotEmpty(),
                            onClick = { showCreateAlbumInput = true },
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Filled.CollectionsBookmark, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.size(6.dp))
                            Text(
                                "当前分类已选 ${activeSelectedIds.size} 项 · 合入收藏夹",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    if (albums.isNotEmpty() && activeSelectedIds.isNotEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            albums.take(3).forEach { album ->
                                OutlinedButton(
                                    onClick = {
                                        viewModel.mergeSimilarIntoAlbum(
                                            targetAlbumId = album.id,
                                            name = album.name,
                                            orderedIds = targetIds,
                                        )
                                    },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                ) {
                                    Text(album.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 12.sp)
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            }
        }
    }
}
