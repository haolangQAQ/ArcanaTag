package com.pictag.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CollectionsBookmark
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import com.pictag.app.data.BatchAlbumCreateRequest
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pictag.app.GalleryViewModel
import com.pictag.app.data.MediaItem
import com.pictag.app.data.SeriesClusterCandidate
import com.pictag.app.data.SeriesClusterKind
import com.pictag.app.data.toUi
import com.pictag.app.ui.theme.PicTagTokens
import com.pictag.app.ui.theme.PicTagType

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SeriesOrganizerSheet(
    viewModel: GalleryViewModel,
    ignoredSignatures: Set<String>,
    onIgnoreSignatures: suspend (Set<String>) -> Unit,
    onClearIgnored: suspend () -> Unit,
    previewVisible: Boolean,
    onOpenPreview: (List<MediaItem>, Int) -> Unit,
    onCreatedOrMerged: (String, Long?) -> Unit,
    onDismiss: () -> Unit,
    focusMediaId: Long? = null,
) {
    val scope = rememberCoroutineScope()
    var batchCreating by remember { mutableStateOf(false) }
    var refreshNonce by remember { mutableIntStateOf(0) }
    var forceNextScan by remember { mutableStateOf(false) }
    var chooseScan by remember { mutableStateOf(false) }
    var restoring by remember { mutableStateOf(true) }

    var loadError by remember { mutableStateOf<String?>(null) }
    var scanProgress by remember { mutableStateOf(com.pictag.app.data.MediaRepository.SeriesScanProgress(0f, "正在准备扫描…")) }
    val listState = rememberLazyListState()
    var candidates by remember { mutableStateOf<List<SeriesClusterCandidate>>(emptyList()) }
    var filterKind by remember { mutableStateOf<SeriesClusterKind?>(null) }
    LaunchedEffect(filterKind) { listState.scrollToItem(0) }
    var workLabel by remember { mutableStateOf("") }
    var hidden by remember { mutableStateOf(ignoredSignatures) }

    // Per-candidate editable state keyed by signature
    val editedNames = remember { mutableStateMapOf<String, String>() }
    val selectedMemberIds = remember { mutableStateMapOf<String, Set<Long>>() }
    val batchChecked = remember { mutableStateMapOf<String, Boolean>() }

    fun focused(groups: List<SeriesClusterCandidate>): List<SeriesClusterCandidate> {
        if (focusMediaId == null) return groups
        val (hit, others) = groups.partition { group -> group.items.any { it.id == focusMediaId } }
        return hit + others
    }

    LaunchedEffect(refreshNonce) {
        restoring = true

        loadError = null
        var lastProgressAt = 0L
        try {
            val raw = viewModel.openSeriesOrganizer(
                ignoredSignatures = hidden,
                forceRefresh = forceNextScan,
                onRestored = { candidates = focused(it) },
                onProgress = {

                    val now = android.os.SystemClock.uptimeMillis()
                    if (it.stage != scanProgress.stage || it.done <= 1 || it.done == it.total ||
                        now - lastProgressAt >= 100
                    ) {
                        scanProgress = it
                        lastProgressAt = now
                    }
                },
            )
            candidates = focused(raw)
            val live = raw.mapTo(HashSet()) { it.signature }
            batchChecked.keys.toList().filterNot(live::contains).forEach { batchChecked.remove(it) }
            forceNextScan = false
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            loadError = e.message?.takeIf { it.isNotBlank() } ?: "扫描未完成，请重试。"
        } finally {
            restoring = false

        }
    }

    val visibleCandidates = remember(candidates, filterKind) {
        candidates.filter { it.items.size >= 2 && (filterKind == null || it.kind == filterKind) }
    }
    val ready = !restoring && !batchCreating
    fun forget(keys: Set<String>) {
        for (key in keys) {
            batchChecked.remove(key)
            selectedMemberIds.remove(key)
            editedNames.remove(key)
        }
        candidates = candidates.filterNot { it.signature in keys }
    }
    fun action(label: String, block: suspend () -> Unit) {
        if (restoring || batchCreating) return
        batchCreating = true
        workLabel = label
        scope.launch {
            try {
                block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                onCreatedOrMerged("未能完成操作，请检查存储空间后重试", null)
            } finally {
                workLabel = ""
                batchCreating = false
            }
        }
    }
    fun ignore(groups: List<SeriesClusterCandidate>) {
        val keys = groups.mapTo(linkedSetOf()) { it.signature }
        action("正在忽略 ${keys.size} 组…") {
            onIgnoreSignatures(keys)
            hidden = hidden + keys
            forget(keys)
            viewModel.removeIgnoredGroups(keys)
            onCreatedOrMerged("已忽略 ${keys.size} 组", null)
        }
    }
    fun collect(groups: List<SeriesClusterCandidate>, separate: Boolean = false) {
        action("正在准备 ${groups.size} 组…") {
            val requests = groups.mapNotNull { c ->
                val chosen = selectedMemberIds[c.signature]
                val ids = c.items.map { it.id }.filter { chosen == null || it in chosen }.distinct()
                val name = (editedNames[c.signature] ?: c.suggestedName).trim()
                val target = c.targetExistingAlbum?.id?.takeUnless { separate }
                if (ids.isEmpty() || (target == null && ids.size < 2) || name.isBlank()) return@mapNotNull null
                BatchAlbumCreateRequest(
                    signature = c.signature, name = name, orderedIds = ids,
                    readMode = if (c.kind == SeriesClusterKind.VERTICAL_MANGA) "webtoon" else "standard",
                    clusterKind = when (c.kind) {
                        SeriesClusterKind.VISUAL_ALT -> "diff"
                        SeriesClusterKind.VERTICAL_MANGA -> "vertical_manga"
                        else -> "comic"
                    },
                    collapseInGallery = true, targetExistingAlbumId = target,
                )
            }
            if (requests.isEmpty()) {
                onCreatedOrMerged("请填写夹名，新建收藏夹至少选择两张图片", null)
                return@action
            }
            val result = viewModel.createAlbumsBatch(requests, hidden) { done ->
                workLabel = if (done == requests.size) "正在更新列表…" else "正在收纳 $done / ${requests.size} 组"
            }
            forget(result.completedSignatures)
            if (result.remainingCandidates != null) candidates = focused(result.remainingCandidates)
            else refreshNonce++
            val skipped = groups.size - result.completedSignatures.size
            val hint = if (skipped == 0) "" else "，$skipped 组未处理，请检查选图和夹名"
            onCreatedOrMerged("已收纳 ${result.completedSignatures.size} 组$hint", result.createdAlbumIds.singleOrNull())
        }
    }
    val checkedBatchList = visibleCandidates.filter { batchChecked[it.signature] == true }

    fun changeSplit(candidate: SeriesClusterCandidate, selected: Set<Long>?) {
        scope.launch {
            try {
                viewModel.editSeriesSplit(candidate, selected)
                selectedMemberIds.remove(candidate.signature)
                batchChecked.remove(candidate.signature)
                forceNextScan = false
                refreshNonce++
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                loadError = "分组修改保存失败"
            }
        }
    }

    BackHandler(enabled = !previewVisible) { if (!batchCreating) onDismiss() }
    if (chooseScan) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { chooseScan = false },
            title = { Text("重新扫描") },
            text = { Text("更新变化项会复用已有的校验结果。全量重算会重新分析所有候选，并保留手动分组。") },
            confirmButton = {
                TextButton(onClick = {
                    chooseScan = false
                    forceNextScan = false
                    refreshNonce++
                }) { Text("更新变化项") }
            },
            dismissButton = {
                TextButton(onClick = {
                    chooseScan = false
                    forceNextScan = true
                    refreshNonce++
                }) { Text("全量重算") }
            },
        )
    }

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
                title = "漫画 / 套图 / 差分智能整理",
                subtitle = "在手机本地自动找出连载页码、条漫、差分与连续套图，确认后一键建夹",
                onBack = { if (!batchCreating) onDismiss() },
                actions = {
                    if (hidden.isNotEmpty()) {
                        TextButton(enabled = ready, onClick = {
                            action("正在恢复…") {
                                onClearIgnored()
                                hidden = emptySet()
                                refreshNonce++
                            }
                        }) { Text("恢复已忽略 (${hidden.size})", fontSize = 12.sp) }
                    }
                    IconButton(
                        enabled = ready,
                        onClick = { chooseScan = true },
                    ) {
                        Icon(
                            Icons.Default.Refresh,
                            contentDescription = "重新扫描",
                        )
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
            Spacer(Modifier.height(10.dp))

            // Kind filter strip
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = filterKind == null,
                    onClick = { filterKind = null },
                    label = { Text("全部 (${candidates.size})") },
                )
                SeriesClusterKind.entries.forEach { kind ->
                    val count = candidates.count { it.kind == kind }
                    FilterChip(
                        selected = filterKind == kind,
                        onClick = { filterKind = if (filterKind == kind) null else kind },
                        label = { Text("${kind.badge} ($count)") },
                    )
                }
            }
            Spacer(Modifier.height(8.dp))

            if (batchCreating) {
                Text(workLabel, style = MaterialTheme.typography.bodyMedium)
                androidx.compose.material3.LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            if (!restoring && loadError == null && visibleCandidates.isNotEmpty()) {
                val visibleSigs = visibleCandidates.map { it.signature }
                val currentSelectedSigs = batchChecked.filterValues { it }.keys
                val allVisibleChecked = SelectionOps.isAllKeysSelected(currentSelectedSigs, visibleSigs)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "当前 ${visibleCandidates.size} 组 · 已选 ${checkedBatchList.size} 组",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    Surface(
                        onClick = {
                            val next = SelectionOps.invertKeys(currentSelectedSigs, visibleSigs)
                            visibleSigs.forEach { sig -> batchChecked[sig] = sig in next }
                        },
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surfaceVariant,
                    ) {
                        Text(
                            text = "反选",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        )
                    }
                    Surface(
                        onClick = {
                            val next = SelectionOps.toggleSelectAllKeys(currentSelectedSigs, visibleSigs)
                            visibleSigs.forEach { sig -> batchChecked[sig] = sig in next }
                        },
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primaryContainer,
                    ) {
                        Text(
                            text = if (allVisibleChecked) "取消全选" else "全选",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        )
                    }
                }
            }

            if (restoring) {
                val activeFraction = scanProgress.fraction.coerceIn(0f, 0.99f)
                val pct = (activeFraction * 100f).toInt()
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(if (visibleCandidates.isEmpty()) 220.dp else 88.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp),
                    ) {
                        androidx.compose.material3.LinearProgressIndicator(
                            progress = { activeFraction },
                            modifier = Modifier.fillMaxWidth(0.78f),
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = if (scanProgress.total > 0) {
                                "${scanProgress.stage.ifBlank { "正在离线扫描…" }} ($pct% · ${scanProgress.done}/${scanProgress.total})"
                            } else {
                                "${scanProgress.stage.ifBlank { "正在离线扫描文件名、感知哈希与连续套图…" }} ($pct%)"
                            },
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
            if (loadError != null) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text("套图扫描失败 · ${loadError.orEmpty()}", style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = { refreshNonce++ }) { Text("重试") }
                }
            } else if (visibleCandidates.isEmpty() && !restoring) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(if (candidates.isEmpty()) 220.dp else 100.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(horizontal = 24.dp),
                    ) {
                        Icon(
                            Icons.Default.AutoAwesome,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(34.dp),
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(
                            if (candidates.isEmpty()) {
                                "暂无尚未整理的散落漫画、套图或差分"
                            } else {
                                "当前分类下暂无待整理组"
                            },
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Text(
                            "新导入连续套图、_p0/p1 作品或微调差分图后，随时可在相册页打开此处一键建夹。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
            } else {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                ) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize().padding(end = if (visibleCandidates.size >= 3) 24.dp else 0.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    contentPadding = PaddingValues(bottom = 12.dp),
                ) {
                    items(visibleCandidates, key = { it.signature }) { candidate ->
                        val activeIds = selectedMemberIds[candidate.signature]
                            ?: candidate.items.map { it.id }.toSet()
                        val orderedSelectedIds = candidate.items.map { it.id }.filter { it in activeIds }
                        val uiItems = remember(candidate.items) { candidate.items.map { it.toUi() } }
                        val folderName = editedNames[candidate.signature] ?: candidate.suggestedName
                        val isFocus = focusMediaId != null && candidate.items.any { it.id == focusMediaId }

                        Surface(
                            shape = RoundedCornerShape(PicTagTokens.radiusMedium),
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            border = BorderStroke(
                                if (isFocus) 1.5.dp else 1.dp,
                                if (isFocus) prismaticBorderBrush(0.9f) else accentBorderBrush(0.6f),
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Checkbox(
                                        checked = batchChecked[candidate.signature] == true,
                                        onCheckedChange = { batchChecked[candidate.signature] = it },
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            Surface(
                                                shape = CircleShape,
                                                color = MaterialTheme.colorScheme.primaryContainer,
                                            ) {
                                                Text(
                                                    candidate.kind.badge,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontWeight = FontWeight.Bold,
                                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                                )
                                            }
                                            if (isFocus) {
                                                Text(
                                                    "包含当前作品",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.primary,
                                                    fontWeight = FontWeight.SemiBold,
                                                )
                                            }
                                        }
                                        Text(
                                            candidate.reason,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    IconButton(enabled = ready, onClick = { ignore(listOf(candidate)) }) {
                                        Icon(
                                            Icons.Default.VisibilityOff,
                                            contentDescription = "忽略此组",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }

                                OutlinedTextField(
                                    value = folderName,
                                    onValueChange = { editedNames[candidate.signature] = it.take(48) },
                                    label = { Text("目标收藏夹名称") },
                                    singleLine = true,
                                    shape = RoundedCornerShape(PicTagTokens.radiusSmall),
                                    modifier = Modifier.fillMaxWidth(),
                                )

                                LazyRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    itemsIndexed(uiItems, key = { _, it -> it.id }) { idx, uiItem ->
                                        val included = uiItem.id in activeIds
                                        Box(
                                            modifier = Modifier
                                                .size(84.dp)
                                                .clip(RoundedCornerShape(10.dp))
                                                .clickable { onOpenPreview(uiItems, idx) },
                                        ) {
                                            MediaThumb(
                                                item = uiItem,
                                                viewModel = viewModel,
                                                modifier = Modifier
                                                    .fillMaxSize()
                                                    .aspectRatio(1f),
                                            )
                                            if (!included) {
                                                Box(
                                                    modifier = Modifier
                                                        .fillMaxSize()
                                                        .background(Color.Black.copy(alpha = 0.58f)),
                                                )
                                            }
                                            Box(
                                                modifier = Modifier
                                                    .align(Alignment.TopEnd)
                                                    .padding(4.dp)
                                                    .size(22.dp)
                                                    .clip(CircleShape)
                                                    .background(
                                                        if (included) MaterialTheme.colorScheme.primary
                                                        else Color.Black.copy(alpha = 0.55f),
                                                    )
                                                    .clickable {
                                                        val next = if (included) activeIds - uiItem.id else activeIds + uiItem.id
                                                        selectedMemberIds[candidate.signature] = next
                                                    },
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                Icon(
                                                    if (included) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                                                    contentDescription = if (included) "取消包含" else "包含此页",
                                                    tint = Color.White,
                                                    modifier = Modifier.size(16.dp),
                                                )
                                            }
                                            Text(
                                                "${idx + 1}",
                                                style = PicTagType.monoNumber.copy(fontSize = 10.sp),
                                                color = Color.White,
                                                modifier = Modifier
                                                    .align(Alignment.BottomStart)
                                                    .padding(4.dp)
                                                    .background(Color.Black.copy(alpha = 0.6f), CircleShape)
                                                    .padding(horizontal = 6.dp, vertical = 1.dp),
                                            )
                                        }
                                    }
                                }

                                if (candidate.splitSource != null) {
                                    TextButton(enabled = ready, onClick = { changeSplit(candidate, null) }) {
                                        Text("撤销手动分组")
                                    }
                                } else if (!candidate.incremental && orderedSelectedIds.size in 2 until uiItems.size) {
                                    val removed = uiItems.size - orderedSelectedIds.size
                                    TextButton(enabled = ready, onClick = { changeSplit(candidate, activeIds) }) {
                                        Text(if (removed == 1) "移出未选的 1 项" else "把未选的 $removed 项拆为另一组")
                                    }
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    val existing = candidate.targetExistingAlbum
                                    if (existing != null) {
                                        PrismaticActionButton(
                                            text = "并入「${existing.name}」",
                                            enabled = ready && orderedSelectedIds.isNotEmpty(),
                                            modifier = Modifier.weight(1f), onClick = { collect(listOf(candidate)) },
                                        )
                                        OutlinedButton(
                                            enabled = ready && orderedSelectedIds.size >= 2 && folderName.isNotBlank(),
                                            onClick = { collect(listOf(candidate), separate = true) },
                                        ) { Text("另建新夹") }
                                    } else {
                                        PrismaticActionButton(
                                            text = "新建收藏夹收纳 (${orderedSelectedIds.size}张)",
                                            enabled = ready && orderedSelectedIds.size >= 2 && folderName.isNotBlank(),
                                            modifier = Modifier.weight(1f), onClick = { collect(listOf(candidate)) },
                                        )
                                    }
                                    Spacer(Modifier.width(2.dp))
                                }
                            }
                        }
                    }
                }
                FastSideScrollbar(
                    state = listState,
                    totalCount = visibleCandidates.size,
                    headerCount = 0,
                    minItemCount = 3,
                    bottomPadding = 12.dp,
                    modifier = Modifier.align(Alignment.CenterEnd),
                )
                }
            }

            if (checkedBatchList.isNotEmpty() && !restoring && loadError == null) {
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedButton(enabled = ready, onClick = { ignore(checkedBatchList) }) {
                        Text("忽略所选")
                    }
                    PrismaticActionButton(
                        text = "一键批量建夹 (${checkedBatchList.size})",
                        enabled = ready, modifier = Modifier.weight(1f),
                        onClick = { collect(checkedBatchList) },
                    )
                }
            }
            }
        }
    }
}
