package com.pictag.app.ui

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.Settings
import android.util.LruCache
import android.util.Size
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.GifBox
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.pictag.app.PickerGuard
import com.pictag.app.data.ImportMediaCategory
import com.pictag.app.data.MediaFormatClassifier
import com.pictag.app.ui.theme.LocalPicTagAccents
import com.pictag.app.ui.theme.PicTagTokens
import com.pictag.app.ui.theme.PicTagType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

internal fun requiredLocalMediaPermissions(): Array<String> = when {
    Build.VERSION.SDK_INT >= 34 -> arrayOf(
        Manifest.permission.READ_MEDIA_IMAGES,
        Manifest.permission.READ_MEDIA_VIDEO,
        Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
    )
    Build.VERSION.SDK_INT >= 33 -> arrayOf(
        Manifest.permission.READ_MEDIA_IMAGES,
        Manifest.permission.READ_MEDIA_VIDEO,
    )
    else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
}

internal fun hasLocalMediaPermission(context: Context): Boolean {
    fun granted(perm: String): Boolean =
        ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
    return when {
        Build.VERSION.SDK_INT >= 34 ->
            granted(Manifest.permission.READ_MEDIA_IMAGES) ||
                granted(Manifest.permission.READ_MEDIA_VIDEO) ||
                granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        Build.VERSION.SDK_INT >= 33 ->
            granted(Manifest.permission.READ_MEDIA_IMAGES) ||
                granted(Manifest.permission.READ_MEDIA_VIDEO)
        else -> granted(Manifest.permission.READ_EXTERNAL_STORAGE)
    }
}

internal fun isPartialMediaAccessOnly(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < 34) return false
    fun granted(perm: String): Boolean =
        ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
    return granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) &&
        !granted(Manifest.permission.READ_MEDIA_IMAGES) &&
        !granted(Manifest.permission.READ_MEDIA_VIDEO)
}

private data class LocalMediaEntry(
    val uri: Uri,
    val displayName: String,
    val mimeType: String,
    val category: ImportMediaCategory,
    val sizeBytes: Long,
    val durationMs: Long,
    val bucketId: String,
    val bucketName: String,
)

private data class BucketSummary(
    val id: String,
    val name: String,
    val count: Int,
)

private enum class PickerKindFilter(val label: String) {
    ALL("全部"),
    IMAGE("图片"),
    GIF("动图"),
    VIDEO("视频"),
}

private object LocalPickerThumbCache {
    private val cache = object : LruCache<String, Bitmap>(16 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }
    private val gate = Semaphore(4)

    suspend fun load(context: Context, entry: LocalMediaEntry): Bitmap? {
        val key = entry.uri.toString()
        cache.get(key)?.let { return it }
        return withContext(Dispatchers.IO) {
            gate.withPermit {
                cache.get(key)?.let { return@withPermit it }
                val bmp = runCatching {
                    context.contentResolver.loadThumbnail(entry.uri, Size(260, 260), null)
                }.getOrNull() ?: if (entry.category != ImportMediaCategory.VIDEO) {
                    runCatching { decodeFallbackBitmap(context, entry.uri) }.getOrNull()
                } else {
                    null
                }
                if (bmp != null) {
                    runCatching { cache.put(key, bmp) }
                }
                bmp
            }
        }
    }

    private fun decodeFallbackBitmap(context: Context, uri: Uri): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, bounds)
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > 280 || bounds.outHeight / sample > 280) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        return context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, opts)
        }
    }
}

@Composable
internal fun LocalMediaPickerScreen(
    isAppendMode: Boolean,
    alreadySelectedUris: Set<Uri> = emptySet(),
    onCancel: () -> Unit,
    onConfirmSelection: (List<Uri>) -> Unit,
    onOpenFolderPicker: () -> Unit,
    onOpenSystemFiles: () -> Unit,
) {
    val context = LocalContext.current
    val accents = LocalPicTagAccents.current
    var permissionGranted by remember { mutableStateOf(hasLocalMediaPermission(context)) }
    var permissionRequestedOnce by remember { mutableStateOf(false) }
    var reloadNonce by remember { mutableIntStateOf(0) }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) { _ ->
        PickerGuard.active = false
        permissionGranted = hasLocalMediaPermission(context)
        reloadNonce++
    }

    LaunchedEffect(Unit) {
        if (!permissionGranted && !permissionRequestedOnce) {
            permissionRequestedOnce = true
            PickerGuard.active = true
            permissionLauncher.launch(requiredLocalMediaPermissions())
        }
    }

    var allEntries by remember { mutableStateOf<List<LocalMediaEntry>>(emptyList()) }
    var loadingMedia by remember { mutableStateOf(false) }
    LaunchedEffect(permissionGranted, reloadNonce) {
        if (!permissionGranted) {
            allEntries = emptyList()
            loadingMedia = false
            return@LaunchedEffect
        }
        loadingMedia = true
        allEntries = withContext(Dispatchers.IO) { queryDeviceMedia(context) }
        loadingMedia = false
    }

    var selectedBucketId by remember { mutableStateOf<String?>(null) }
    var kindFilter by remember { mutableStateOf(PickerKindFilter.ALL) }
    val selectedOrder = remember { mutableStateListOf<Uri>() }

    val buckets = remember(allEntries) {
        allEntries
            .groupBy { it.bucketId to it.bucketName }
            .map { (pair, items) -> BucketSummary(pair.first, pair.second.ifBlank { "未分类文件夹" }, items.size) }
            .sortedByDescending { it.count }
    }

    val filteredEntries = remember(allEntries, selectedBucketId, kindFilter) {
        allEntries.filter { entry ->
            val bucketOk = selectedBucketId == null || entry.bucketId == selectedBucketId
            val kindOk = when (kindFilter) {
                PickerKindFilter.ALL -> true
                PickerKindFilter.IMAGE -> entry.category == ImportMediaCategory.IMAGE_STATIC
                PickerKindFilter.GIF -> entry.category == ImportMediaCategory.IMAGE_GIF
                PickerKindFilter.VIDEO -> entry.category == ImportMediaCategory.VIDEO
            }
            bucketOk && kindOk
        }
    }

    val entryByUri = remember(allEntries) { allEntries.associateBy { it.uri } }
    val selectedEntries = remember(selectedOrder.size, entryByUri) {
        selectedOrder.mapNotNull { entryByUri[it] }
    }
    val selectedImgCount = selectedEntries.count {
        it.category == ImportMediaCategory.IMAGE_STATIC || it.category == ImportMediaCategory.IMAGE_GIF
    }
    val selectedVidCount = selectedEntries.count { it.category == ImportMediaCategory.VIDEO }
    val selectedBytes = selectedEntries.sumOf { it.sizeBytes.coerceAtLeast(0L) }

    BackHandler(enabled = true) { onCancel() }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            AtelierTopBar(
                title = if (isAppendMode) "继续添加图片或视频" else "批量选择导入",
                subtitle = if (selectedOrder.isEmpty()) {
                    "单击即可连续多选，不自动退出"
                } else {
                    "已勾选 ${selectedOrder.size} 项（可跨文件夹继续点选）"
                },
                onBack = onCancel,
                actions = {
                    Surface(
                        onClick = onOpenFolderPicker,
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.72f)),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                Icons.Default.FolderOpen,
                                contentDescription = null,
                                modifier = Modifier.size(15.dp),
                                tint = MaterialTheme.colorScheme.primary,
                            )
                            Text("文件夹", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    Spacer(Modifier.width(6.dp))
                    Surface(
                        onClick = onOpenSystemFiles,
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.72f)),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                Icons.AutoMirrored.Filled.InsertDriveFile,
                                contentDescription = null,
                                modifier = Modifier.size(15.dp),
                                tint = MaterialTheme.colorScheme.secondary,
                            )
                            Text("文件", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    Spacer(Modifier.width(4.dp))
                },
            )
            if (permissionGranted && allEntries.isNotEmpty()) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = PicTagTokens.m, vertical = 8.dp),
                    ) {
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            contentPadding = PaddingValues(horizontal = 4.dp),
                        ) {
                            item(key = "all_buckets") {
                                FilterChip(
                                    selected = selectedBucketId == null,
                                    onClick = { selectedBucketId = null },
                                    label = { Text("全部相册 (${allEntries.size})", maxLines = 1) },
                                )
                            }
                            items(buckets, key = { it.id }) { bucket ->
                                FilterChip(
                                    selected = selectedBucketId == bucket.id,
                                    onClick = {
                                        selectedBucketId = if (selectedBucketId == bucket.id) null else bucket.id
                                    },
                                    label = { Text("${bucket.name} (${bucket.count})", maxLines = 1) },
                                )
                            }
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 4.dp, start = 4.dp, end = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                PickerKindFilter.entries.forEach { kind ->
                                    val active = kindFilter == kind
                                    Surface(
                                        onClick = { kindFilter = kind },
                                        shape = CircleShape,
                                        color = if (active) {
                                            MaterialTheme.colorScheme.primaryContainer
                                        } else {
                                            MaterialTheme.colorScheme.surfaceContainerHigh
                                        },
                                    ) {
                                        Text(
                                            kind.label,
                                            style = MaterialTheme.typography.labelMedium,
                                            color = if (active) {
                                                MaterialTheme.colorScheme.onPrimaryContainer
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            },
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                        )
                                    }
                                }
                            }
                            val allVisibleSelected = filteredEntries.isNotEmpty() &&
                                filteredEntries.all { it.uri in selectedOrder }
                            TextButton(
                                enabled = filteredEntries.isNotEmpty(),
                                onClick = {
                                    if (allVisibleSelected) {
                                        val visibleSet = filteredEntries.map { it.uri }.toSet()
                                        selectedOrder.removeAll { it in visibleSet }
                                    } else {
                                        val existing = selectedOrder.toHashSet()
                                        filteredEntries.forEach { entry ->
                                            if (existing.add(entry.uri)) {
                                                selectedOrder.add(entry.uri)
                                            }
                                        }
                                    }
                                },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            ) {
                                Icon(
                                    Icons.Default.SelectAll,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(if (allVisibleSelected) "取消本组" else "全选本组", fontSize = 12.sp)
                            }
                        }
                    }
                }
            } else {
                HorizontalDivider(
                    thickness = 0.75.dp,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                )
            }

            if (permissionGranted && allEntries.isNotEmpty()) {
                HorizontalDivider(
                    thickness = 0.75.dp,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                )
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                when {
                    !permissionGranted -> {
                        PickerPermissionFallback(
                            onRequestPermission = {
                                PickerGuard.active = true
                                val canShowRationale = requiredLocalMediaPermissions().any { perm ->
                                    androidx.core.app.ActivityCompat.shouldShowRequestPermissionRationale(
                                        context as? android.app.Activity ?: return@any true,
                                        perm,
                                    )
                                }
                                if (canShowRationale || !permissionRequestedOnce) {
                                    permissionLauncher.launch(requiredLocalMediaPermissions())
                                } else {
                                    runCatching {
                                        context.startActivity(
                                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                                data = Uri.fromParts("package", context.packageName, null)
                                            },
                                        )
                                    }.onFailure {
                                        permissionLauncher.launch(requiredLocalMediaPermissions())
                                    }
                                }
                            },
                            onOpenFolderPicker = onOpenFolderPicker,
                            onOpenSystemFiles = onOpenSystemFiles,
                        )
                    }
                    loadingMedia -> {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            CircularProgressIndicator()
                            Text(
                                "正在读取本机图片、GIF 与视频…",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    filteredEntries.isEmpty() -> {
                        Column(
                            modifier = Modifier.padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                "当前筛选下暂无媒体",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                "可切换相册/格式筛选，或从文件夹、系统文件批量挑选。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                if (isPartialMediaAccessOnly(context)) {
                                    OutlinedButton(
                                        onClick = {
                                            PickerGuard.active = true
                                            permissionLauncher.launch(requiredLocalMediaPermissions())
                                        },
                                        shape = CircleShape,
                                    ) {
                                        Text("补充授权照片")
                                    }
                                }
                                OutlinedButton(onClick = onOpenFolderPicker, shape = CircleShape) {
                                    Text("选择整个文件夹")
                                }
                                OutlinedButton(onClick = onOpenSystemFiles, shape = CircleShape) {
                                    Text("系统文件多选")
                                }
                            }
                        }
                    }
                    else -> {
                        val gridState = rememberLazyGridState()
                        Box(modifier = Modifier.fillMaxSize()) {
                            LazyVerticalGrid(
                                columns = GridCells.Adaptive(minSize = 108.dp),
                                state = gridState,
                                contentPadding = PaddingValues(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier.fillMaxSize(),
                            ) {
                                if (isPartialMediaAccessOnly(context)) {
                                    item(key = "partial_banner", span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) {
                                        Surface(
                                            onClick = {
                                                PickerGuard.active = true
                                                permissionLauncher.launch(requiredLocalMediaPermissions())
                                            },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(bottom = 4.dp),
                                            shape = RoundedCornerShape(PicTagTokens.radiusSmall),
                                            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f),
                                        ) {
                                            Text(
                                                "当前仅授权了部分照片，点此继续授权更多照片或视频 →",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                            )
                                        }
                                    }
                                }
                                items(filteredEntries, key = { it.uri.toString() }) { entry ->
                                    val orderIndex = selectedOrder.indexOf(entry.uri)
                                    val isSelected = orderIndex >= 0
                                    val alreadyInBatch = entry.uri in alreadySelectedUris
                                    LocalMediaTile(
                                        entry = entry,
                                        selectionOrder = if (isSelected) orderIndex + 1 else null,
                                        alreadyAdded = alreadyInBatch,
                                        onClick = {
                                            if (isSelected) {
                                                selectedOrder.remove(entry.uri)
                                            } else {
                                                selectedOrder.add(entry.uri)
                                            }
                                        },
                                    )
                                }
                            }
                            FastSideScrollbar(
                                state = gridState,
                                totalCount = filteredEntries.size,
                                headerCount = if (isPartialMediaAccessOnly(context)) 1 else 0,
                                bottomPadding = 16.dp,
                                modifier = Modifier.align(Alignment.CenterEnd),
                            )
                        }
                    }
                }
            }

            HorizontalDivider(
                thickness = 0.75.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
            )

            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = PicTagTokens.lg, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (selectedOrder.isEmpty()) {
                                "请勾选要导入的图片或视频"
                            } else {
                                "已选 ${selectedOrder.size} 项"
                            },
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (selectedOrder.isNotEmpty()) {
                            Text(
                                text = "图 $selectedImgCount · 视 $selectedVidCount · ${formatBytes(selectedBytes)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    if (selectedOrder.isNotEmpty()) {
                        TextButton(onClick = { selectedOrder.clear() }) {
                            Text("清空")
                        }
                    }
                    Button(
                        enabled = selectedOrder.isNotEmpty(),
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = accents.ctaContainer,
                            contentColor = accents.ctaContent,
                        ),
                        modifier = Modifier.heightIn(min = 46.dp),
                        onClick = { onConfirmSelection(selectedOrder.toList()) },
                    ) {
                        Text(
                            if (selectedOrder.isEmpty()) "下一步" else "下一步 (${selectedOrder.size})",
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LocalMediaTile(
    entry: LocalMediaEntry,
    selectionOrder: Int?,
    alreadyAdded: Boolean,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    val thumb by produceState<Bitmap?>(initialValue = null, entry.uri) {
        value = LocalPickerThumbCache.load(context, entry)
    }
    val selected = selectionOrder != null
    val scale by animateFloatAsState(
        targetValue = if (selected) 0.92f else 1f,
        animationSpec = tween(140),
        label = "pickerTileScale",
    )
    val shape = RoundedCornerShape(8.dp)

    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(onClick = onClick),
    ) {
        val imageBitmap = remember(thumb) { thumb?.asImageBitmap() }
        if (imageBitmap != null) {
            Image(
                bitmap = imageBitmap,
                contentDescription = entry.displayName,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                    }
                    .clip(if (selected) RoundedCornerShape(10.dp) else shape),
            )
        } else {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Default.PhotoLibrary,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                    modifier = Modifier.size(28.dp),
                )
            }
        }

        if (selected) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .border(2.5.dp, MaterialTheme.colorScheme.primary, shape)
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)),
            )
        }

        // Bottom metadata gradient & badge for GIF / Video / Already in queue
        if (entry.category == ImportMediaCategory.VIDEO || entry.category == ImportMediaCategory.IMAGE_GIF || alreadyAdded) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Transparent, Color.Black.copy(alpha = 0.65f)),
                        ),
                    )
                    .padding(horizontal = 5.dp, vertical = 4.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    when (entry.category) {
                        ImportMediaCategory.IMAGE_GIF -> Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = Color.Black.copy(alpha = 0.65f),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Icon(
                                    Icons.Default.GifBox,
                                    contentDescription = null,
                                    tint = Color(0xFF7DD3FC),
                                    modifier = Modifier.size(12.dp),
                                )
                                Text(
                                    "GIF",
                                    style = PicTagType.monoNumber.copy(fontSize = 9.sp),
                                    color = Color.White,
                                )
                            }
                        }
                        ImportMediaCategory.VIDEO -> Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Icon(
                                Icons.Default.PlayArrow,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(12.dp),
                            )
                            Text(
                                formatDurationCompact(entry.durationMs),
                                style = PicTagType.monoNumber.copy(fontSize = 10.sp),
                                color = Color.White,
                            )
                        }
                        else -> Spacer(Modifier.width(1.dp))
                    }
                    if (alreadyAdded) {
                        Text(
                            "已在队列",
                            fontSize = 9.sp,
                            color = Color(0xFFA7F3D0),
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }

        // Top-right selection counter ring
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(6.dp)
                .size(24.dp)
                .clip(CircleShape)
                .background(
                    if (selectionOrder != null) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        Color.Black.copy(alpha = 0.35f)
                    },
                )
                .border(
                    width = 1.5.dp,
                    color = if (selectionOrder != null) {
                        MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.9f)
                    } else {
                        Color.White.copy(alpha = 0.85f)
                    },
                    shape = CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (selectionOrder != null) {
                Text(
                    text = selectionOrder.toString(),
                    style = PicTagType.monoNumber.copy(fontSize = 11.sp),
                    color = MaterialTheme.colorScheme.onPrimary,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}

@Composable
private fun PickerPermissionFallback(
    onRequestPermission: () -> Unit,
    onOpenFolderPicker: () -> Unit,
    onOpenSystemFiles: () -> Unit,
) {
    Column(
        modifier = Modifier
            .widthIn(max = 460.dp)
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f),
        ) {
            Icon(
                Icons.Default.PhotoLibrary,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .padding(16.dp)
                    .size(32.dp),
            )
        }
        Text(
            "启用批量多选相册",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            "部分系统自带文件选择器点一下就会直接导入单项。开启本地相册读取权限后，可一次批量勾选多张图片、GIF 与视频（全程离线，绝不上传）。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Button(
            onClick = onRequestPermission,
            shape = CircleShape,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
        ) {
            Text("开启多选相册列表", fontWeight = FontWeight.SemiBold)
        }
        OutlinedButton(
            onClick = onOpenFolderPicker,
            shape = CircleShape,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 46.dp),
        ) {
            Text("直接导入整个文件夹")
        }
        TextButton(onClick = onOpenSystemFiles) {
            Text("改用系统文件管理器（多选需长按第一项）")
        }
    }
}

private fun formatDurationCompact(durationMs: Long): String {
    if (durationMs <= 0L) return "视频"
    val totalSec = (durationMs / 1000L).coerceAtLeast(1L)
    val min = totalSec / 60L
    val sec = totalSec % 60L
    return String.format(java.util.Locale.US, "%d:%02d", min, sec)
}

private fun queryDeviceMedia(context: Context): List<LocalMediaEntry> {
    val result = mutableListOf<LocalMediaEntry>()
    val collection = MediaStore.Files.getContentUri("external")
    val projection = arrayOf(
        MediaStore.Files.FileColumns._ID,
        MediaStore.Files.FileColumns.MEDIA_TYPE,
        MediaStore.MediaColumns.MIME_TYPE,
        MediaStore.MediaColumns.DISPLAY_NAME,
        MediaStore.MediaColumns.SIZE,
        MediaStore.Video.VideoColumns.DURATION,
        MediaStore.MediaColumns.BUCKET_ID,
        MediaStore.MediaColumns.BUCKET_DISPLAY_NAME,
    )
    val selection = "(${MediaStore.Files.FileColumns.MEDIA_TYPE} = ? OR " +
        "${MediaStore.Files.FileColumns.MEDIA_TYPE} = ?)"
    val selectionArgs = arrayOf(
        MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE.toString(),
        MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO.toString(),
    )
    val sortOrder = "${MediaStore.MediaColumns.DATE_MODIFIED} DESC, ${MediaStore.MediaColumns._ID} DESC"

    runCatching {
        context.contentResolver.query(collection, projection, selection, selectionArgs, sortOrder)?.use { cursor ->
            val idCol = cursor.getColumnIndex(MediaStore.Files.FileColumns._ID)
            val typeCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.MEDIA_TYPE)
            val mimeCol = cursor.getColumnIndex(MediaStore.MediaColumns.MIME_TYPE)
            val nameCol = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
            val sizeCol = cursor.getColumnIndex(MediaStore.MediaColumns.SIZE)
            val durCol = cursor.getColumnIndex(MediaStore.Video.VideoColumns.DURATION)
            val bucketIdCol = cursor.getColumnIndex(MediaStore.MediaColumns.BUCKET_ID)
            val bucketNameCol = cursor.getColumnIndex(MediaStore.MediaColumns.BUCKET_DISPLAY_NAME)

            while (cursor.moveToNext() && result.size < 12_000) {
                if (idCol < 0 || typeCol < 0) continue
                val id = cursor.getLong(idCol)
                val mediaType = cursor.getInt(typeCol)
                val baseUri = if (mediaType == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO) {
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                } else {
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                }
                val itemUri = ContentUris.withAppendedId(baseUri, id)
                val mime = if (mimeCol >= 0 && !cursor.isNull(mimeCol)) cursor.getString(mimeCol).orEmpty() else ""
                val name = if (nameCol >= 0 && !cursor.isNull(nameCol)) cursor.getString(nameCol).orEmpty() else "媒体"
                val category = MediaFormatClassifier.classify(mime, name)
                if (category == ImportMediaCategory.OTHER) continue
                val size = if (sizeCol >= 0 && !cursor.isNull(sizeCol)) cursor.getLong(sizeCol) else 0L
                val duration = if (durCol >= 0 && !cursor.isNull(durCol)) cursor.getLong(durCol) else 0L
                val bucketId = if (bucketIdCol >= 0 && !cursor.isNull(bucketIdCol)) cursor.getString(bucketIdCol).orEmpty() else "0"
                val bucketName = if (bucketNameCol >= 0 && !cursor.isNull(bucketNameCol)) cursor.getString(bucketNameCol).orEmpty() else "相册"
                result += LocalMediaEntry(
                    uri = itemUri,
                    displayName = name,
                    mimeType = mime,
                    category = category,
                    sizeBytes = size,
                    durationMs = duration,
                    bucketId = bucketId,
                    bucketName = bucketName,
                )
            }
        }
    }
    return result
}
