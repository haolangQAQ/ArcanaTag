package com.pictag.app.ui

import android.graphics.Bitmap
import android.graphics.Matrix
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.RotateRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pictag.app.GalleryViewModel
import com.pictag.app.data.CropNormalizedRect
import com.pictag.app.data.CropSaveMode
import com.pictag.app.data.MediaItem
import com.pictag.app.data.isExternalLink
import com.pictag.app.ui.theme.PicTagTokens
import com.pictag.app.ui.theme.PicTagType
import kotlin.math.abs

private enum class CropDragHandle {
    NONE,
    INSIDE,
    TOP_LEFT,
    TOP_RIGHT,
    BOTTOM_LEFT,
    BOTTOM_RIGHT,
    LEFT,
    TOP,
    RIGHT,
    BOTTOM,
}

private data class AspectOption(
    val key: String,
    val label: String,
    val ratio: Float?, // null = free
)

@Composable
internal fun ImageCropOverlay(
    item: MediaItem,
    viewModel: GalleryViewModel,
    onDismiss: () -> Unit,
    onSaved: (resultId: Long, mode: CropSaveMode) -> Unit,
) {
    BackHandler { onDismiss() }

    val sourceBitmap by produceState<Bitmap?>(initialValue = null, item.id) {
        value = viewModel.loadFullImage(item.entity, maxSize = 4096)
    }

    var rotationQuarters by remember(item.id) { mutableIntStateOf(0) }
    val displayBitmap = remember(sourceBitmap, rotationQuarters) {
        val src = sourceBitmap ?: return@remember null
        val q = ((rotationQuarters % 4) + 4) % 4
        if (q == 0) {
            src
        } else {
            val matrix = Matrix().apply { postRotate(q * 90f) }
            Bitmap.createBitmap(src, 0, 0, src.width, src.height, matrix, true)
        }
    }

    val faceBoxCoords = LocalAiFeatureSummaries.current.value[item.id]?.faceBoxNorm
        ?.split(',')
        ?.mapNotNull { it.toFloatOrNull() }
        ?.takeIf { it.size == 4 && it[2] > it[0] && it[3] > it[1] }

    var cropRect by remember(item.id) { mutableStateOf(CropNormalizedRect(0.06f, 0.06f, 0.94f, 0.94f)) }
    var aspectKey by remember(item.id) { mutableStateOf("free") }
    var boxSize by remember { mutableStateOf(IntSize.Zero) }
    var showSaveDialog by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }

    val bmpW = displayBitmap?.width ?: item.entity.width.coerceAtLeast(1)
    val bmpH = displayBitmap?.height ?: item.entity.height.coerceAtLeast(1)
    val origRatio = bmpW.toFloat() / bmpH.coerceAtLeast(1).toFloat()

    val aspectOptions = remember(origRatio) {
        listOf(
            AspectOption("free", "自由", null),
            AspectOption("orig", "原图", origRatio),
            AspectOption("1_1", "1:1", 1f),
            AspectOption("3_4", "3:4", 3f / 4f),
            AspectOption("4_3", "4:3", 4f / 3f),
            AspectOption("9_16", "9:16", 9f / 16f),
            AspectOption("16_9", "16:9", 16f / 9f),
        )
    }
    val activeAspect = aspectOptions.firstOrNull { it.key == aspectKey }?.ratio

    fun applyAspectRatio(ratio: Float?) {
        if (ratio == null || displayBitmap == null) return
        val cx = (cropRect.left + cropRect.right) * 0.5f
        val cy = (cropRect.top + cropRect.bottom) * 0.5f
        val curWpx = (cropRect.right - cropRect.left) * bmpW
        val curHpx = (cropRect.bottom - cropRect.top) * bmpH
        var newWpx = curWpx
        var newHpx = newWpx / ratio
        if (newHpx > bmpH) {
            newHpx = bmpH.toFloat()
            newWpx = newHpx * ratio
        }
        if (newWpx > bmpW) {
            newWpx = bmpW.toFloat()
            newHpx = newWpx / ratio
        }
        val wn = (newWpx / bmpW).coerceIn(0.08f, 1f)
        val hn = (newHpx / bmpH).coerceIn(0.08f, 1f)
        val left = (cx - wn * 0.5f).coerceIn(0f, 1f - wn)
        val top = (cy - hn * 0.5f).coerceIn(0f, 1f - hn)
        cropRect = CropNormalizedRect(left, top, left + wn, top + hn)
    }

    val outW = ((cropRect.right - cropRect.left) * bmpW).toInt().coerceAtLeast(1)
    val outH = ((cropRect.bottom - cropRect.top) * bmpH).toInt().coerceAtLeast(1)

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = Color(0xFF06080F),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            // Top bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { if (!saving) onDismiss() }) {
                        Icon(Icons.Default.Close, contentDescription = "关闭裁剪", tint = Color.White)
                    }
                    Column {
                        Text(
                            "裁剪图片",
                            color = Color.White,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            "${outW} × ${outH} px",
                            style = PicTagType.monoNumber.copy(fontSize = 11.sp),
                            color = Color(0xFF94A3B8),
                        )
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    IconButton(
                        enabled = displayBitmap != null && !saving,
                        onClick = {
                            rotationQuarters = (rotationQuarters + 1) % 4
                            // Rotate normalized rect 90° CW: (l,t,r,b) -> (1-b, l, 1-t, r)
                            cropRect = CropNormalizedRect(
                                left = (1f - cropRect.bottom).coerceIn(0f, 0.94f),
                                top = cropRect.left.coerceIn(0f, 0.94f),
                                right = (1f - cropRect.top).coerceIn(0.06f, 1f),
                                bottom = cropRect.right.coerceIn(0.06f, 1f),
                            )
                        },
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.RotateRight,
                            contentDescription = "顺时针旋转90°",
                            tint = Color.White,
                        )
                    }
                    PrismaticActionButton(
                        text = if (saving) "处理中…" else "保存",
                        enabled = displayBitmap != null && !saving,
                        onClick = { showSaveDialog = true },
                    )
                }
            }

            // Interactive Canvas Area
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(14.dp)
                    .onSizeChanged { boxSize = it },
                contentAlignment = Alignment.Center,
            ) {
                val bmp = displayBitmap
                if (bmp == null) {
                    CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                } else {
                    val imageBitmap = remember(bmp) { bmp.asImageBitmap() }
                    val fitScale = if (boxSize.width > 0 && boxSize.height > 0) {
                        minOf(
                            boxSize.width.toFloat() / bmp.width.toFloat(),
                            boxSize.height.toFloat() / bmp.height.toFloat(),
                        )
                    } else {
                        1f
                    }
                    val dispW = bmp.width * fitScale
                    val dispH = bmp.height * fitScale
                    val imgLeft = (boxSize.width - dispW) * 0.5f
                    val imgTop = (boxSize.height - dispH) * 0.5f

                    val handleRadiusPx = with(LocalDensity.current) { 24.dp.toPx() }
                    val latestCrop by rememberUpdatedState(cropRect)
                    val latestAspect by rememberUpdatedState(activeAspect)

                    Image(
                        bitmap = imageBitmap,
                        contentDescription = item.name,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize(),
                    )

                    Canvas(
                        modifier = Modifier
                            .fillMaxSize()
                            .pointerInput(bmp.width, bmp.height, boxSize, dispW, dispH) {
                                if (dispW <= 10f || dispH <= 10f) return@pointerInput
                                val minSpanPx = 48f
                                val minNormW = (minSpanPx / dispW).coerceIn(0.05f, 0.4f)
                                val minNormH = (minSpanPx / dispH).coerceIn(0.05f, 0.4f)

                                awaitEachGesture {
                                    val down = awaitFirstDown(requireUnconsumed = false)
                                    val r0 = latestCrop
                                    val rx0 = imgLeft + r0.left * dispW
                                    val ry0 = imgTop + r0.top * dispH
                                    val rx1 = imgLeft + r0.right * dispW
                                    val ry1 = imgTop + r0.bottom * dispH
                                    val p = down.position

                                    val nearLeft = abs(p.x - rx0) <= handleRadiusPx
                                    val nearRight = abs(p.x - rx1) <= handleRadiusPx
                                    val nearTop = abs(p.y - ry0) <= handleRadiusPx
                                    val nearBottom = abs(p.y - ry1) <= handleRadiusPx
                                    val inX = p.x in (rx0 - handleRadiusPx)..(rx1 + handleRadiusPx)
                                    val inY = p.y in (ry0 - handleRadiusPx)..(ry1 + handleRadiusPx)

                                    val handle = when {
                                        nearLeft && nearTop -> CropDragHandle.TOP_LEFT
                                        nearRight && nearTop -> CropDragHandle.TOP_RIGHT
                                        nearLeft && nearBottom -> CropDragHandle.BOTTOM_LEFT
                                        nearRight && nearBottom -> CropDragHandle.BOTTOM_RIGHT
                                        nearLeft && inY -> CropDragHandle.LEFT
                                        nearRight && inY -> CropDragHandle.RIGHT
                                        nearTop && inX -> CropDragHandle.TOP
                                        nearBottom && inX -> CropDragHandle.BOTTOM
                                        p.x in rx0..rx1 && p.y in ry0..ry1 -> CropDragHandle.INSIDE
                                        else -> CropDragHandle.NONE
                                    }
                                    if (handle == CropDragHandle.NONE) return@awaitEachGesture
                                    down.consume()

                                    while (true) {
                                        val event = awaitPointerEvent()
                                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                        if (!change.pressed) break
                                        val delta = change.positionChange()
                                        change.consume()

                                        val dx = delta.x / dispW
                                        val dy = delta.y / dispH
                                        val cur = latestCrop
                                        val lockRatio = latestAspect

                                        var l = cur.left
                                        var t = cur.top
                                        var r = cur.right
                                        var b = cur.bottom

                                        if (handle == CropDragHandle.INSIDE) {
                                            val w = r - l
                                            val h = b - t
                                            l = (l + dx).coerceIn(0f, 1f - w)
                                            t = (t + dy).coerceIn(0f, 1f - h)
                                            r = l + w
                                            b = t + h
                                        } else {
                                            when (handle) {
                                                CropDragHandle.TOP_LEFT -> {
                                                    l = (l + dx).coerceIn(0f, r - minNormW)
                                                    t = (t + dy).coerceIn(0f, b - minNormH)
                                                }
                                                CropDragHandle.TOP_RIGHT -> {
                                                    r = (r + dx).coerceIn(l + minNormW, 1f)
                                                    t = (t + dy).coerceIn(0f, b - minNormH)
                                                }
                                                CropDragHandle.BOTTOM_LEFT -> {
                                                    l = (l + dx).coerceIn(0f, r - minNormW)
                                                    b = (b + dy).coerceIn(t + minNormH, 1f)
                                                }
                                                CropDragHandle.BOTTOM_RIGHT -> {
                                                    r = (r + dx).coerceIn(l + minNormW, 1f)
                                                    b = (b + dy).coerceIn(t + minNormH, 1f)
                                                }
                                                CropDragHandle.LEFT -> l = (l + dx).coerceIn(0f, r - minNormW)
                                                CropDragHandle.RIGHT -> r = (r + dx).coerceIn(l + minNormW, 1f)
                                                CropDragHandle.TOP -> t = (t + dy).coerceIn(0f, b - minNormH)
                                                CropDragHandle.BOTTOM -> b = (b + dy).coerceIn(t + minNormH, 1f)
                                                else -> Unit
                                            }
                                            if (lockRatio != null) {
                                                val imgAspect = bmp.width.toFloat() / bmp.height.toFloat()
                                                // In normalized coordinates, normRatio = (r-l)/(b-t) = lockRatio / imgAspect
                                                val normRatio = lockRatio / imgAspect
                                                val anchorTop = handle in setOf(
                                                    CropDragHandle.BOTTOM_LEFT,
                                                    CropDragHandle.BOTTOM_RIGHT,
                                                    CropDragHandle.BOTTOM,
                                                    CropDragHandle.LEFT,
                                                    CropDragHandle.RIGHT,
                                                )
                                                val anchorLeft = handle in setOf(
                                                    CropDragHandle.TOP_RIGHT,
                                                    CropDragHandle.BOTTOM_RIGHT,
                                                    CropDragHandle.RIGHT,
                                                    CropDragHandle.TOP,
                                                    CropDragHandle.BOTTOM,
                                                )
                                                var wn = (r - l).coerceAtLeast(minNormW)
                                                var hn = wn / normRatio
                                                if (anchorTop && t + hn > 1f) {
                                                    hn = 1f - t
                                                    wn = hn * normRatio
                                                } else if (!anchorTop && b - hn < 0f) {
                                                    hn = b
                                                    wn = hn * normRatio
                                                }
                                                if (anchorLeft && l + wn > 1f) {
                                                    wn = 1f - l
                                                    hn = wn / normRatio
                                                } else if (!anchorLeft && r - wn < 0f) {
                                                    wn = r
                                                    hn = wn / normRatio
                                                }
                                                if (anchorLeft) r = (l + wn).coerceAtMost(1f) else l = (r - wn).coerceAtLeast(0f)
                                                if (anchorTop) b = (t + hn).coerceAtMost(1f) else t = (b - hn).coerceAtLeast(0f)
                                            }
                                        }
                                        cropRect = CropNormalizedRect(l, t, r, b)
                                    }
                                }
                            },
                    ) {
                        if (dispW <= 0f || dispH <= 0f) return@Canvas
                        val cx0 = imgLeft + cropRect.left * dispW
                        val cy0 = imgTop + cropRect.top * dispH
                        val cx1 = imgLeft + cropRect.right * dispW
                        val cy1 = imgTop + cropRect.bottom * dispH
                        val cw = (cx1 - cx0).coerceAtLeast(1f)
                        val ch = (cy1 - cy0).coerceAtLeast(1f)

                        val scrim = Color.Black.copy(alpha = 0.62f)
                        // Top, Bottom, Left, Right dim masks
                        if (cy0 > imgTop) {
                            drawRect(scrim, Offset(imgLeft, imgTop), Size(dispW, cy0 - imgTop))
                        }
                        if (cy1 < imgTop + dispH) {
                            drawRect(scrim, Offset(imgLeft, cy1), Size(dispW, imgTop + dispH - cy1))
                        }
                        if (cx0 > imgLeft) {
                            drawRect(scrim, Offset(imgLeft, cy0), Size(cx0 - imgLeft, ch))
                        }
                        if (cx1 < imgLeft + dispW) {
                            drawRect(scrim, Offset(cx1, cy0), Size(imgLeft + dispW - cx1, ch))
                        }

                        // Border
                        drawRect(
                            color = Color.White.copy(alpha = 0.92f),
                            topLeft = Offset(cx0, cy0),
                            size = Size(cw, ch),
                            style = Stroke(width = 1.5.dp.toPx()),
                        )

                        // Rule of thirds lines
                        val gridColor = Color.White.copy(alpha = 0.34f)
                        val gridStroke = 0.8.dp.toPx()
                        for (i in 1..2) {
                            val vx = cx0 + cw * (i / 3f)
                            drawLine(gridColor, Offset(vx, cy0), Offset(vx, cy1), gridStroke)
                            val hy = cy0 + ch * (i / 3f)
                            drawLine(gridColor, Offset(cx0, hy), Offset(cx1, hy), gridStroke)
                        }

                        // L-shaped corner handles
                        val arm = minOf(20.dp.toPx(), cw * 0.32f, ch * 0.32f)
                        val cornerStroke = 3.2.dp.toPx()
                        val cornerColor = Color(0xFF8AB4F8)
                        // TL
                        drawLine(cornerColor, Offset(cx0, cy0), Offset(cx0 + arm, cy0), cornerStroke, StrokeCap.Round)
                        drawLine(cornerColor, Offset(cx0, cy0), Offset(cx0, cy0 + arm), cornerStroke, StrokeCap.Round)
                        // TR
                        drawLine(cornerColor, Offset(cx1, cy0), Offset(cx1 - arm, cy0), cornerStroke, StrokeCap.Round)
                        drawLine(cornerColor, Offset(cx1, cy0), Offset(cx1, cy0 + arm), cornerStroke, StrokeCap.Round)
                        // BL
                        drawLine(cornerColor, Offset(cx0, cy1), Offset(cx0 + arm, cy1), cornerStroke, StrokeCap.Round)
                        drawLine(cornerColor, Offset(cx0, cy1), Offset(cx0, cy1 - arm), cornerStroke, StrokeCap.Round)
                        // BR
                        drawLine(cornerColor, Offset(cx1, cy1), Offset(cx1 - arm, cy1), cornerStroke, StrokeCap.Round)
                        drawLine(cornerColor, Offset(cx1, cy1), Offset(cx1, cy1 - arm), cornerStroke, StrokeCap.Round)
                    }
                }
            }

            // Aspect ratio presets + reset
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                shape = RoundedCornerShape(22.dp),
                color = Color(0xFF101420),
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (faceBoxCoords != null) {
                        Surface(
                            onClick = {
                                val (fx1, fy1, fx2, fy2) = faceBoxCoords
                                val fw = (fx2 - fx1).coerceAtLeast(0.05f)
                                val fh = (fy2 - fy1).coerceAtLeast(0.05f)
                                val nl = (fx1 - fw * 0.55f).coerceIn(0f, 0.85f)
                                val nt = (fy1 - fh * 0.45f).coerceIn(0f, 0.85f)
                                val nr = (fx2 + fw * 0.55f).coerceIn((nl + 0.1f).coerceAtMost(1f), 1f)
                                val nb = (fy2 + fh * 0.85f).coerceIn((nt + 0.1f).coerceAtMost(1f), 1f)
                                aspectKey = "free"
                                rotationQuarters = 0
                                cropRect = CropNormalizedRect(nl, nt, nr, nb)
                            },
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)),
                        ) {
                            Text(
                                "🎯 人脸聚焦",
                                color = Color(0xFF93C5FD),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 13.dp, vertical = 7.dp),
                            )
                        }
                    }
                    aspectOptions.forEach { opt ->
                        val selected = aspectKey == opt.key
                        Surface(
                            onClick = {
                                aspectKey = opt.key
                                applyAspectRatio(opt.ratio)
                            },
                            shape = CircleShape,
                            color = if (selected) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.08f),
                            border = BorderStroke(
                                1.dp,
                                if (selected) Color.Transparent else Color.White.copy(alpha = 0.14f),
                            ),
                        ) {
                            Text(
                                opt.label,
                                color = if (selected) MaterialTheme.colorScheme.onPrimary else Color.White.copy(alpha = 0.88f),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                modifier = Modifier.padding(horizontal = 13.dp, vertical = 7.dp),
                            )
                        }
                    }
                    Surface(
                        onClick = {
                            aspectKey = "free"
                            rotationQuarters = 0
                            cropRect = CropNormalizedRect(0f, 0f, 1f, 1f)
                        },
                        shape = CircleShape,
                        color = Color.White.copy(alpha = 0.08f),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
                    ) {
                        Text(
                            "重置全图",
                            color = Color(0xFFFACC15),
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.padding(horizontal = 13.dp, vertical = 7.dp),
                        )
                    }
                }
            }
        }
    }

    if (showSaveDialog) {
        val isExternal = item.entity.isExternalLink
        AlertDialog(
            onDismissRequest = { if (!saving) showSaveDialog = false },
            title = { Text("保存裁剪结果 (${outW}×${outH})") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Surface(
                        onClick = {
                            if (saving) return@Surface
                            saving = true
                            showSaveDialog = false
                            viewModel.cropImage(
                                mediaId = item.id,
                                rect = cropRect,
                                rotationQuarters = rotationQuarters,
                                saveMode = CropSaveMode.SAVE_AS_NEW,
                            ) { newId ->
                                saving = false
                                if (newId != null) {
                                    onSaved(newId, CropSaveMode.SAVE_AS_NEW)
                                }
                            }
                        },
                        shape = RoundedCornerShape(PicTagTokens.radiusSmall),
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text(
                                "另存为新图片（推荐）",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                "完好保留原图，并自动继承原图的标签、收藏状态与所属收藏夹。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    Surface(
                        onClick = {
                            if (saving || isExternal) return@Surface
                            saving = true
                            showSaveDialog = false
                            viewModel.cropImage(
                                mediaId = item.id,
                                rect = cropRect,
                                rotationQuarters = rotationQuarters,
                                saveMode = CropSaveMode.OVERWRITE,
                            ) { newId ->
                                saving = false
                                if (newId != null) {
                                    onSaved(newId, CropSaveMode.OVERWRITE)
                                }
                            }
                        },
                        shape = RoundedCornerShape(PicTagTokens.radiusSmall),
                        color = if (isExternal) {
                            MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.5f)
                        } else {
                            MaterialTheme.colorScheme.surfaceContainer
                        },
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text(
                                "覆盖当前图片",
                                style = MaterialTheme.typography.titleSmall,
                                color = if (isExternal) {
                                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                if (isExternal) {
                                    "当前图片为「原位零复制外链」，为保护系统相册原图，请使用「另存为新图片」。"
                                } else {
                                    "直接替换为裁剪后的加密图并刷新分辨率与感知哈希，不产生多余副本。"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = !saving, onClick = { showSaveDialog = false }) { Text("取消") }
            },
        )
    }
}
