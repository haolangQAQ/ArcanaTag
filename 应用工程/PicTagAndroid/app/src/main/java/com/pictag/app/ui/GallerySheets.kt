package com.pictag.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pictag.app.GalleryViewModel
import com.pictag.app.data.DuplicateEvidence
import com.pictag.app.data.DuplicateScanGroup
import com.pictag.app.data.MediaRepository
import com.pictag.app.data.TRASH_RETENTION_DAYS
import com.pictag.app.data.TagCatalog
import com.pictag.app.data.toUi
import com.pictag.app.ui.theme.LocalPicTagAccents
import com.pictag.app.ui.theme.PicTagTokens
import com.pictag.app.ui.theme.PicTagType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
internal fun BatchTagSheet(
    tagGroups: List<Pair<String, List<String>>>,
    count: Int,
    onPick: (String, Boolean) -> Unit,
    onDismiss: () -> Unit,
    tagCatalog: TagCatalog? = null,
    favoriteTags: Set<String> = emptySet(),
    counts: Map<String, Int> = emptyMap(),
) {
    val accents = LocalPicTagAccents.current
    var add by remember { mutableStateOf(true) }
    var q by remember { mutableStateOf("") }
    val allTags = remember(tagGroups) { tagGroups.flatMap { it.second } }
    val frequentTags = remember(counts, favoriteTags) {
        counts.entries
            .asSequence()
            .filter { it.value > 0 && it.key !in favoriteTags }
            .sortedByDescending { it.value }
            .take(12)
            .map { it.key }
            .toList()
    }
    val filtered by produceState(initialValue = allTags.take(160), q, tagCatalog, allTags) {
        if (q.isBlank()) {
            value = allTags.take(160)
            return@produceState
        }
        delay(70)
        value = withContext(Dispatchers.Default) {
            if (tagCatalog != null) {
                tagCatalog.search(q, limit = 160).map { it.zh }
            } else {
                allTags.filter { it.contains(q, ignoreCase = true) }.take(160)
            }
        }
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
            Text(
                if (add) "给 $count 项批量添加标签" else "从 $count 项批量移除标签",
                style = MaterialTheme.typography.titleLarge,
            )
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = add,
                    onClick = { add = true },
                    shape = CircleShape,
                    label = { Text("批量添加") },
                )
                FilterChip(
                    selected = !add,
                    onClick = { add = false },
                    shape = CircleShape,
                    label = { Text("批量移除") },
                )
            }
            OutlinedTextField(
                value = q,
                onValueChange = { q = it },
                modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
                placeholder = { Text("搜索或输入自定义标签（支持拼音首字母）", fontSize = 13.sp) },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                trailingIcon = if (q.isNotEmpty()) {
                    {
                        IconButton(onClick = { q = "" }, modifier = Modifier.size(30.dp)) {
                            Icon(Icons.Default.Close, contentDescription = "清空", modifier = Modifier.size(16.dp))
                        }
                    }
                } else null,
                singleLine = true,
                shape = CircleShape,
            )
            val trimmedQ = q.trim()
            val exactMatch = trimmedQ.isNotEmpty() &&
                filtered.any { it.equals(trimmedQ, ignoreCase = true) }
            if (trimmedQ.isNotEmpty() && !exactMatch) {
                Surface(
                    onClick = { onPick(trimmedQ, add) },
                    shape = CircleShape,
                    color = accents.ctaContainer,
                    contentColor = accents.ctaContent,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                ) {
                    Text(
                        if (add) "＋ 批量新建并添加「$trimmedQ」" else "－ 批量移除「$trimmedQ」",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    )
                }
            }
            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 440.dp)
                    .nestedScroll(rememberConsumeSheetNestedScroll()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (q.isBlank() && favoriteTags.isNotEmpty()) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Column(modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
                            Text(
                                "★ 喜欢的标签",
                                style = MaterialTheme.typography.labelLarge,
                                color = accents.lineAlt,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(bottom = 4.dp),
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                favoriteTags.sorted().forEach { fav ->
                                    FilterChip(
                                        selected = false,
                                        onClick = { onPick(fav, add) },
                                        shape = CircleShape,
                                        label = { Text("★ $fav") },
                                    )
                                }
                            }
                        }
                    }
                }
                if (q.isBlank() && frequentTags.isNotEmpty()) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Column(modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
                            Text(
                                "高频常用",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(bottom = 4.dp),
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                frequentTags.forEach { freq ->
                                    FilterChip(
                                        selected = false,
                                        onClick = { onPick(freq, add) },
                                        shape = CircleShape,
                                        label = { Text(freq) },
                                    )
                                }
                            }
                            Text(
                                "全部标签",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                        }
                    }
                }
                items(filtered) { tag ->
                    FilterChip(
                        selected = false,
                        onClick = { onPick(tag, add) },
                        shape = CircleShape,
                        label = {
                            Text(tag, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
internal fun SelectionAction(
    icon: ImageVector,
    label: String,
    tint: Color = LocalContentColor.current,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val color = if (enabled) tint else tint.copy(alpha = 0.38f)
    Column(
        modifier = Modifier
            .clip(CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .widthIn(min = 60.dp)
            .heightIn(min = 54.dp)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(21.dp))
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            modifier = Modifier.padding(top = 3.dp),
        )
    }
}

@Composable
internal fun SelectionBar(
    modifier: Modifier = Modifier,
    danger: @Composable () -> Unit,
    actions: @Composable () -> Unit,
) {
    val accents = LocalPicTagAccents.current
    Box(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 12.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(28.dp),
            color = accents.glass,
            tonalElevation = 6.dp,
            shadowElevation = 14.dp,
            border = BorderStroke(1.dp, accentBorderBrush(0.8f)),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                ) {
                    actions()
                }
                Box(
                    modifier = Modifier
                        .padding(horizontal = 4.dp)
                        .width(1.dp)
                        .height(32.dp)
                        .background(MaterialTheme.colorScheme.outlineVariant),
                )
                danger()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun DisplayOptionsSheet(
    layout: String,
    onLayoutChange: (String) -> Unit,
    gridColumns: Int,
    onGridColumnsChange: (Int) -> Unit,
    sortBy: String?,
    sortAsc: Boolean,
    onSortChange: ((String, Boolean) -> Unit)?,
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
            Text("显示与排序", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            SheetLabel("画廊排版模式")
            AntigravitySegmentedTrack(
                options = listOf(
                    "staggered" to "艺术瀑布流",
                    "grid" to "等比方格",
                    "list" to "杂志列表",
                ),
                selected = layout,
                onSelect = onLayoutChange,
                modifier = Modifier.fillMaxWidth(),
            )
            AnimatedVisibility(visible = layout == "grid" || layout == "staggered") {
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
            if (sortBy != null && onSortChange != null) {
                SheetLabel("排序")
                val activeSortBy = if (sortBy in setOf("time", "name", "tagged")) sortBy else "time"
                AntigravitySegmentedTrack(
                    options = listOf(
                        "time" to "时间",
                        "name" to "名称",
                        "tagged" to "最近打标",
                    ),
                    selected = activeSortBy,
                    onSelect = { selected ->
                        when (selected) {
                            "name" -> onSortChange("name", true)
                            else -> onSortChange(selected, false)
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(10.dp))
                val dirOptions = when (activeSortBy) {
                    "name" -> listOf(
                        true to "正序（A → Z）",
                        false to "倒序（Z → A）",
                    )
                    else -> listOf(
                        false to "倒序（最新在前）",
                        true to "正序（最早在前）",
                    )
                }
                AntigravitySegmentedTrack(
                    options = dirOptions,
                    selected = sortAsc,
                    onSelect = { asc -> onSortChange(activeSortBy, asc) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
internal fun SheetLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 20.dp, bottom = 8.dp),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TagFilterSheet(
    tagGroups: List<Pair<String, List<String>>>,
    enByZh: Map<String, String>,
    selectedTags: List<String>,
    excludedTags: List<String> = emptyList(),
    tagMatchMode: String = "and",
    onTagMatchModeChange: (String) -> Unit = {},
    tagCountMode: String = "all",
    onTagCountModeChange: (String) -> Unit = {},
    counts: Map<String, Int>,
    favoriteTags: Set<String>,
    resultCount: Int,
    onToggle: (String) -> Unit,
    onToggleExclude: (String) -> Unit = {},
    onToggleFavorite: (String) -> Unit,
    onClear: () -> Unit,
    onDone: () -> Unit,
    tagCatalog: TagCatalog? = null,
    tagThresholds: Map<String, Float> = emptyMap(),
    onSetTagThreshold: ((String, Float?) -> Unit)? = null,
) {
    var pickExcludeMode by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(horizontal = 24.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "BOOLEAN TAG STUDIO",
                        style = PicTagType.monoKicker,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text("标签布尔组合筛选", style = MaterialTheme.typography.titleLarge)
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AntigravitySegmentedTrack(
                    options = listOf(
                        "and" to "必含 AND",
                        "or" to "任一 OR",
                    ),
                    selected = tagMatchMode,
                    onSelect = onTagMatchModeChange,
                    modifier = Modifier.weight(1f),
                )
                AntigravitySegmentedTrack(
                    options = listOf(
                        false to "点选：＋包含",
                        true to "点选：－排除",
                    ),
                    selected = pickExcludeMode,
                    onSelect = { pickExcludeMode = it },
                    modifier = Modifier.weight(1.15f),
                )
            }
            Spacer(Modifier.height(8.dp))
            AntigravitySegmentedTrack(
                options = listOf(
                    "all" to "不限标签数",
                    "untagged" to "无标签 (0)",
                    "sparse" to "少标签 (<2)",
                ),
                selected = tagCountMode,
                onSelect = onTagCountModeChange,
                modifier = Modifier.fillMaxWidth(),
            )
            if (excludedTags.isNotEmpty()) {
                Column(modifier = Modifier.padding(top = 8.dp)) {
                    Text(
                        "排除标签 (NOT · 点击移除)",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                    FlowRow(
                        modifier = Modifier.padding(top = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        excludedTags.forEach { ex ->
                            Surface(
                                onClick = { onToggleExclude(ex) },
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
                                        "排除 $ex ×",
                                        style = PicTagType.condensedPill,
                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .nestedScroll(rememberConsumeSheetNestedScroll())
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 12.dp),
        ) {
            DrawerTagFilter(
                enByZh = enByZh,
                tagGroups = tagGroups,
                selectedTags = selectedTags,
                counts = counts,
                favoriteTags = favoriteTags,
                onToggle = { tag ->
                    if (pickExcludeMode && tag !in selectedTags) {
                        onToggleExclude(tag)
                    } else {
                        onToggle(tag)
                    }
                },
                onToggleFavorite = onToggleFavorite,
                tagCatalog = tagCatalog,
                tagThresholds = tagThresholds,
                onSetTagThreshold = onSetTagThreshold,
            )
        }
        MechaHairline()
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedButton(
                onClick = onClear,
                enabled = selectedTags.isNotEmpty() || excludedTags.isNotEmpty() || tagCountMode != "all",
                shape = CircleShape,
                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
            ) { Text("重置") }
            PrismaticActionButton(
                text = "查看 $resultCount 项",
                onClick = onDone,
                modifier = Modifier.weight(1.65f),
            )
        }
    }
}

/** Library-wide scan for exact SHA-256 duplicates and pHash visually similar images. */
@Composable
internal fun DuplicateCleanupDialog(
    viewModel: GalleryViewModel,
    onDismiss: () -> Unit,
) {
    BackHandler(onBack = onDismiss)
    var refreshTick by remember { mutableStateOf(0) }
    var confirmRequest by remember { mutableStateOf<List<MediaRepository.DuplicateCleanupRequest>?>(null) }
    val pixelHashState by viewModel.pixelHashState.collectAsState()
    val cleanupState by viewModel.duplicateCleanupState.collectAsState()
    // 打开即补充精确像素证据（缺失/版本不符/上次失败），只做一次，可取消。
    LaunchedEffect(Unit) {
        viewModel.backfillPixelHashesForDuplicateScan()
    }
    val scanState by produceState<Pair<Boolean, List<DuplicateScanGroup>>>(
        initialValue = true to emptyList(),
        refreshTick,
        pixelHashState.running,
    ) {
        value = true to emptyList()
        val groups = viewModel.scanAllDuplicateGroups()
        value = false to groups
    }
    val (scanning, groups) = scanState
    // 只有字节相同 / 规范化像素相同两组证据允许清理；视觉近似只做参考。
    val exactGroups = remember(groups) { groups.filter { it.deletable } }
    val nearGroups = remember(groups) { groups.filter { !it.deletable } }
    var activeTab by remember { mutableIntStateOf(0) }
    val visibleGroups = if (activeTab == 0) exactGroups else nearGroups
    val listState = rememberLazyListState()
    LaunchedEffect(activeTab) {
        listState.scrollToItem(0)
    }
    val bestByGroupKey = remember(exactGroups) {
        exactGroups.associate { group ->
            val key = group.items.firstOrNull()?.id ?: 0L
            val best = group.items.maxByOrNull { it.width.toLong() * it.height + it.sizeBytes }?.id
                ?: group.items.firstOrNull()?.id
            key to best
        }
    }
    val keepByGroupKey = remember(exactGroups) {
        mutableStateMapOf<Long, Long>().apply {
            exactGroups.forEach { group ->
                val key = group.items.firstOrNull()?.id ?: return@forEach
                bestByGroupKey[key]?.let { put(key, it) }
            }
        }
    }
    val fmt = remember { SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()) }
    val removableIds = remember(exactGroups, keepByGroupKey.toMap()) {
        exactGroups.flatMap { g ->
            val key = g.items.firstOrNull()?.id ?: return@flatMap emptyList()
            val keep = keepByGroupKey[key] ?: g.items.first().id
            g.items.map { it.id }.filter { it != keep }
        }.distinct()
    }
    val savableBytes = remember(exactGroups, keepByGroupKey.toMap()) {
        val removeSet = removableIds.toSet()
        exactGroups.asSequence()
            .flatMap { it.items.asSequence() }
            .filter { it.id in removeSet }
            .distinctBy { it.id }
            .sumOf { it.sizeBytes }
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            AtelierTopBar(
                title = "重复与相似图整理",
                subtitle = when {
                    scanning -> "正在严格比对哈希与逐格像素指纹…"
                    groups.isEmpty() -> "图库整洁，无内容完全相同的重复文件"
                    else -> "精确重复 ${exactGroups.size} 组 · 视觉近似 ${nearGroups.size} 组（仅参考）" +
                        " · 预计释放 ${formatBytes(savableBytes)}"
                },
                onBack = onDismiss,
            )

            if (!scanning) {
                androidx.compose.material3.TabRow(
                    selectedTabIndex = activeTab,
                    containerColor = MaterialTheme.colorScheme.surface,
                ) {
                    androidx.compose.material3.Tab(
                        selected = activeTab == 0,
                        onClick = { activeTab = 0 },
                        text = { Text("精确重复 (${exactGroups.size})") },
                    )
                    androidx.compose.material3.Tab(
                        selected = activeTab == 1,
                        onClick = { activeTab = 1 },
                        text = { Text("视觉近似 (${nearGroups.size})") },
                    )
                }
            }

            if (pixelHashState.running) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        CircularProgressIndicator(
                            progress = { pixelHashState.fraction },
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                        )
                        Text(
                            text = pixelHashState.message ?: "正在补充精确像素证据…",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { viewModel.cancelPixelHashBackfill() }) {
                            Text("停止", fontSize = 12.sp)
                        }
                    }
                }
            }
            cleanupState.message?.let { message ->
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { viewModel.clearDuplicateCleanupMessage() }) {
                            Text("知道了", fontSize = 12.sp)
                        }
                    }
                }
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                if (scanning) {
                    Surface(
                        shape = RoundedCornerShape(PicTagTokens.radiusLarge),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(1.dp, accentBorderBrush(0.65f)),
                        modifier = Modifier.padding(24.dp),
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 32.dp, vertical = 28.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            CircularProgressIndicator()
                            Spacer(Modifier.height(14.dp))
                            Text(
                                "正在扫描内容完全相同的重复文件…",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                } else if (visibleGroups.isEmpty()) {
                    Surface(
                        modifier = Modifier
                            .widthIn(max = 520.dp)
                            .fillMaxWidth()
                            .padding(20.dp),
                        shape = RoundedCornerShape(PicTagTokens.radiusLarge),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(1.dp, prismaticBorderBrush(0.6f)),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 220.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            AntigravityParticleField(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(220.dp),
                                intensity = 0.8f,
                                interactive = true,
                            )
                            Column(
                                modifier = Modifier.padding(24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Icon(
                                    Icons.Default.AutoAwesome,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(34.dp),
                                )
                                Spacer(Modifier.height(10.dp))
                                Text(
                                    if (activeTab == 0) {
                                        "没有发现内容完全相同的重复文件"
                                    } else {
                                        "没有发现高置信度的视觉近似图"
                                    },
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    if (activeTab == 0) {
                                        "精确重复仅包含字节或全分辨率像素完全一致的图片（可安全清理）。"
                                    } else {
                                        "视觉近似已启用分块色彩与视觉向量复核（仅供对比参考，不可据此删除）。"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(top = 4.dp),
                                )
                            }
                        }
                    }
                } else {
                    Box(modifier = Modifier.fillMaxSize()) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .widthIn(max = 840.dp)
                            .align(Alignment.TopCenter)
                            .fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        itemsIndexed(visibleGroups, key = { idx, g -> "${activeTab}_${g.items.firstOrNull()?.id ?: idx}" }) { _, group ->
                            val groupKey = group.items.firstOrNull()?.id ?: 0L
                            val keepId = keepByGroupKey[groupKey] ?: group.items.first().id
                            val recommendedId = bestByGroupKey[groupKey]
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(18.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.78f)),
                            ) {
                                Column(modifier = Modifier.padding(14.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            Surface(
                                                shape = CircleShape,
                                                color = if (group.deletable) {
                                                    MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                                                } else {
                                                    MaterialTheme.colorScheme.secondary.copy(alpha = 0.16f)
                                                },
                                            ) {
                                                Text(
                                                    if (group.deletable) {
                                                        group.evidenceLabel
                                                    } else {
                                                        "视觉近似 ${group.similarityPercent}%（仅参考）"
                                                    },
                                                    style = MaterialTheme.typography.labelMedium,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = if (group.deletable) {
                                                        MaterialTheme.colorScheme.primary
                                                    } else {
                                                        MaterialTheme.colorScheme.secondary
                                                    },
                                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                                )
                                            }
                                            Text(
                                                "${group.items.size} 项",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                        if (group.deletable) {
                                            TextButton(
                                                onClick = {
                                                    val removeIds = group.items.map { it.id }.filter { it != keepId }
                                                    if (removeIds.isNotEmpty()) {
                                                        confirmRequest = listOf(
                                                            MediaRepository.DuplicateCleanupRequest(
                                                                keepId = keepId,
                                                                removeIds = removeIds,
                                                                evidence = group.evidence,
                                                            ),
                                                        )
                                                    }
                                                },
                                            ) {
                                                Text("清理本组")
                                            }
                                        } else {
                                            Text(
                                                "不可删除",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                    Spacer(Modifier.height(8.dp))
                                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        group.items.forEach { entity ->
                                            val item = remember(entity.id) { entity.toUi() }
                                            val isKeep = keepId == entity.id
                                            val isBest = recommendedId == entity.id
                                            Surface(
                                                onClick = {
                                                    if (group.deletable) keepByGroupKey[groupKey] = entity.id
                                                },
                                                shape = RoundedCornerShape(PicTagTokens.radiusMedium),
                                                color = if (group.deletable && isKeep) {
                                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                                                } else {
                                                    MaterialTheme.colorScheme.surfaceContainerHigh
                                                },
                                                border = if (group.deletable && isKeep) {
                                                    BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
                                                } else null,
                                            ) {
                                                Row(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    if (group.deletable) {
                                                        RadioButton(
                                                            selected = isKeep,
                                                            onClick = { keepByGroupKey[groupKey] = entity.id },
                                                        )
                                                    }
                                                    MediaThumb(
                                                        item = item,
                                                        viewModel = viewModel,
                                                        modifier = Modifier
                                                            .size(58.dp)
                                                            .clip(RoundedCornerShape(10.dp)),
                                                    )
                                                    Column(
                                                        modifier = Modifier
                                                            .weight(1f)
                                                            .padding(horizontal = 10.dp),
                                                    ) {
                                                        Row(
                                                            verticalAlignment = Alignment.CenterVertically,
                                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                        ) {
                                                            Text(
                                                                entity.displayName,
                                                                fontSize = 13.sp,
                                                                fontWeight = FontWeight.Medium,
                                                                maxLines = 1,
                                                                overflow = TextOverflow.Ellipsis,
                                                                modifier = Modifier.weight(1f, fill = false),
                                                            )
                                                            if (isBest) {
                                                                Surface(
                                                                    shape = CircleShape,
                                                                    color = MaterialTheme.colorScheme.tertiaryContainer,
                                                                ) {
                                                                    Text(
                                                                        "推荐",
                                                                        fontSize = 10.sp,
                                                                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                                                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                                                                    )
                                                                }
                                                            }
                                                        }
                                                        Text(
                                                            "${entity.width}×${entity.height} · ${formatBytes(entity.sizeBytes)} · ${fmt.format(Date(entity.takenAt))}",
                                                            fontSize = 11.sp,
                                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                            modifier = Modifier.padding(top = 2.dp),
                                                        )
                                                    }
                                                    if (group.deletable) {
                                                        Surface(
                                                            shape = CircleShape,
                                                            color = if (isKeep) {
                                                                MaterialTheme.colorScheme.primary
                                                            } else {
                                                                MaterialTheme.colorScheme.surfaceContainer
                                                            },
                                                        ) {
                                                            Text(
                                                                if (isKeep) "保留" else "回收站",
                                                                fontSize = 11.sp,
                                                                fontWeight = if (isKeep) FontWeight.SemiBold else FontWeight.Normal,
                                                                color = if (isKeep) {
                                                                    MaterialTheme.colorScheme.onPrimary
                                                                } else {
                                                                    MaterialTheme.colorScheme.onSurfaceVariant
                                                                },
                                                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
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
                    }
                    FastSideScrollbar(
                        state = listState,
                        totalCount = visibleGroups.size,
                        minItemCount = 4,
                        bottomPadding = 12.dp,
                        modifier = Modifier.align(Alignment.CenterEnd),
                    )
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
                        if (!scanning && groups.isNotEmpty()) {
                            OutlinedButton(
                                onClick = onDismiss,
                                shape = CircleShape,
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp),
                            ) {
                                Text("关闭")
                            }
                            PrismaticActionButton(
                                text = "清理 ${removableIds.size} 项精确重复",
                                enabled = removableIds.isNotEmpty() && !cleanupState.running,
                                onClick = {
                                    val requests = exactGroups.mapNotNull { g ->
                                        val key = g.items.firstOrNull()?.id ?: return@mapNotNull null
                                        val keep = keepByGroupKey[key] ?: g.items.first().id
                                        val removeIds = g.items.map { it.id }.filter { it != keep }
                                        if (removeIds.isEmpty()) {
                                            null
                                        } else {
                                            MediaRepository.DuplicateCleanupRequest(
                                                keepId = keep,
                                                removeIds = removeIds,
                                                evidence = g.evidence,
                                            )
                                        }
                                    }
                                    if (requests.isNotEmpty()) confirmRequest = requests
                                },
                                modifier = Modifier.weight(1.7f),
                            )
                        } else {
                            OutlinedButton(
                                onClick = onDismiss,
                                shape = CircleShape,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp),
                            ) {
                                Text("完成")
                            }
                        }
                    }
                    FastSideScrollbar(
                        state = listState,
                        totalCount = visibleGroups.size,
                        minItemCount = 4,
                        bottomPadding = 12.dp,
                        modifier = Modifier.align(Alignment.CenterEnd),
                    )
                }
            }
        }
    }

    // 删除前必须展示：证据类型、组内数量、将保留项、将处理项；一律进回收站。
    confirmRequest?.let { requests ->
        val totalRemove = requests.sumOf { it.removeIds.size }
        val evidenceSummary = requests.map { it.evidence }.distinct().joinToString("、") {
            when (it) {
                DuplicateEvidence.BYTE_IDENTICAL -> "字节完全相同"
                DuplicateEvidence.NORMALIZED_PIXEL_IDENTICAL -> "规范化像素完全相同"
                DuplicateEvidence.VISUAL_NEAR -> "视觉近似"
            }
        }
        AlertDialog(
            onDismissRequest = { confirmRequest = null },
            title = { Text("确认清理精确重复") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("证据：$evidenceSummary", style = MaterialTheme.typography.bodyMedium)
                    Text("分组：${requests.size} 组 · 将处理 $totalRemove 项", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "每组保留 1 项（共 ${requests.size} 项），其余移入应用回收站，可随时恢复。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    requests.take(4).forEach { request ->
                        Text(
                            "· 保留 #${request.keepId}，处理 ${request.removeIds.size} 项",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.cleanExactDuplicates(requests)
                        confirmRequest = null
                        refreshTick++
                    },
                ) {
                    Text("确认清理")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmRequest = null }) {
                    Text("取消")
                }
            },
        )
    }
}
