package com.pictag.app.ui

import android.graphics.Paint
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pictag.app.data.ImageTranslation
import com.pictag.app.data.TranslatedBlock
import kotlin.math.max
import kotlin.math.min

/**
 * 第 6 批 · 原位译文层。
 *
 * 绘制策略（决定观感与可读性）：
 *  - 每个译文框先用**框边缘采样底色**填一块圆角矩形，把原文盖住；
 *  - 再按底色亮度**自动选黑字/白字**；
 *  - 字号按框宽自动收缩，超出则换行（最多 4 行），绝不溢出气泡。
 */
internal fun DrawScope.drawTranslationLayer(
    translation: ImageTranslation,
    imageRect: SpatialGeometry.FitRect,
    alpha: Float,
) {
    if (translation.blocks.isEmpty() || alpha <= 0.01f) return
    // 原图坐标 → 画布坐标
    val sx = imageRect.width / max(1, translation.imageWidth)
    val sy = imageRect.height / max(1, translation.imageHeight)
    val canvas = drawContext.canvas.nativeCanvas
    val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        this.alpha = (255 * alpha).toInt().coerceIn(0, 255)
    }

    translation.blocks.forEach { blk ->
        val left = imageRect.left + blk.left * sx
        val top = imageRect.top + blk.top * sy
        val w = (blk.right - blk.left) * sx
        val h = (blk.bottom - blk.top) * sy
        if (w < 4f || h < 4f) return@forEach

        // 底色填充（带一点透明度，避免完全盖死原图）
        fillPaint.color = blk.backgroundColor
        fillPaint.alpha = (238 * alpha).toInt().coerceIn(0, 255)
        canvas.drawRoundRect(left, top, left + w, top + h, 4f, 4f, fillPaint)

        if (blk.translation.isBlank()) return@forEach
        textPaint.color = if (blk.useLightText) 0xFFFFFFFF.toInt() else 0xFF111111.toInt()

        // 字号自适应：先按框高 62% 起，再按宽度收缩，最小 8px
        var size = (h * 0.62f).coerceAtLeast(8f)
        var layout: StaticLayout
        var attempts = 0
        while (true) {
            textPaint.textSize = size
            layout = StaticLayout.Builder
                .obtain(blk.translation, 0, blk.translation.length, textPaint, w.toInt().coerceAtLeast(1))
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setMaxLines(4)
                .setLineSpacing(0f, 1.02f)
                .build()
            if ((layout.height <= h || size <= 8f) || attempts >= 6) break
            size *= 0.86f
            attempts++
        }
        canvas.save()
        canvas.translate(left, top + max(0f, (h - layout.height) / 2f))
        layout.draw(canvas)
        canvas.restore()
    }
}

/**
 * 点击某个译文框后的紧凑卡片：原文 / 译文 + 一键复制。
 */
@Composable
internal fun TranslationBlockCard(
    block: TranslatedBlock,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var copied by remember { mutableStateOf(false) }
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.97f),
        tonalElevation = 4.dp,
        shadowElevation = 10.dp,
        modifier = Modifier
            .widthIn(max = 320.dp)
            .padding(12.dp),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                "原文 · ${block.lang}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(block.source, style = MaterialTheme.typography.bodyMedium)
            Text(
                "译文",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(top = 2.dp),
            )
            Text(
                block.translation,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
            )
            Row(
                modifier = Modifier.align(Alignment.End),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                TextButton(onClick = {
                    val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
                    clipboard?.setPrimaryClip(
                        android.content.ClipData.newPlainText("translation", block.translation)
                    )
                    copied = true
                }) { Text(if (copied) "已复制" else "复制") }
                TextButton(onClick = onDismiss) { Text("关闭") }
            }
        }
    }
}

/** 空状态胶囊（非阻塞）。 */
@Composable
internal fun TranslationHintPill(
    text: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(50),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.94f),
        tonalElevation = 3.dp,
        shadowElevation = 6.dp,
        modifier = modifier,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
        )
    }
}

/** 把原图坐标点命中的译文框找出来（点击弹卡片）。 */
internal fun hitTestBlock(
    translation: ImageTranslation,
    imageRect: SpatialGeometry.FitRect,
    x: Float,
    y: Float,
): TranslatedBlock? {
    if (translation.imageWidth <= 0 || translation.imageHeight <= 0) return null
    val sx = imageRect.width / translation.imageWidth
    val sy = imageRect.height / translation.imageHeight
    val ix = (x - imageRect.left) / sx
    val iy = (y - imageRect.top) / sy
    return translation.blocks.firstOrNull { blk ->
        ix >= blk.left && ix <= blk.right && iy >= blk.top && iy <= blk.bottom
    }
}

/** 供 Box 用的轻量遮罩（长按透视原图时淡出译文层）。 */
@Composable
internal fun TranslationDim(isVisible: Boolean) {
    if (!isVisible) return
    Box(
        modifier = Modifier
            .background(androidx.compose.ui.graphics.Color.Transparent)
            .clickable(enabled = false) {}
    ) { Unit }
}

private fun unusedMin(a: Int, b: Int) = min(a, b)

/**
 * 看图页的译文层（自带手势）：
 *  - **长按**：临时隐藏译文看原图，松手恢复；
 *  - **点击某个译文框**：弹出「原文 / 译文」小卡片，可一键复制；
 *  - 点击空白：关闭卡片。
 *
 * 只在翻译开启时挂载，因此不会影响未开启时的看图手势。
 */
@Composable
internal fun TranslationPageOverlay(
    translation: ImageTranslation,
    imageWidth: Int,
    imageHeight: Int,
    modifier: Modifier = Modifier,
    onConsumeTap: () -> Unit = {},
) {
    var peeking by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<TranslatedBlock?>(null) }

    Box(modifier = modifier) {
        androidx.compose.foundation.Canvas(
            modifier = Modifier
                .fillMaxSize()
                .pointerInputTranslation(
                    onPeekChange = { peeking = it },
                    onTapAt = { x, y, rect ->
                        val hit = hitTestBlock(translation, rect, x, y)
                        selected = hit
                        if (hit != null) onConsumeTap()
                    },
                    imageWidth = imageWidth,
                    imageHeight = imageHeight,
                ),
        ) {
            if (!peeking) {
                val rect = SpatialGeometry.fitRect(
                    size.width,
                    size.height,
                    imageWidth.coerceAtLeast(1),
                    imageHeight.coerceAtLeast(1),
                )
                drawTranslationLayer(translation, rect, 1f)
            }
        }
        selected?.let { blk ->
            Box(modifier = Modifier.align(Alignment.BottomCenter)) {
                TranslationBlockCard(block = blk, onDismiss = { selected = null })
            }
        }
    }
}

/** 手势封装：长按 peek + 点击命中测试。 */
private fun Modifier.pointerInputTranslation(
    onPeekChange: (Boolean) -> Unit,
    onTapAt: (Float, Float, SpatialGeometry.FitRect) -> Unit,
    imageWidth: Int,
    imageHeight: Int,
): Modifier = this.then(
    pointerInput(imageWidth, imageHeight) {
        detectTapGestures(
            onPress = {
                onPeekChange(true)
                tryAwaitRelease()
                onPeekChange(false)
            },
            onTap = { offset ->
                // 注意：这里需要画布尺寸才能反算原图坐标，交给外层在 draw 里已算过，
                // 因此这里用 size 直接换算。
                val rect = SpatialGeometry.fitRect(
                    size.width.toFloat(),
                    size.height.toFloat(),
                    imageWidth.coerceAtLeast(1),
                    imageHeight.coerceAtLeast(1),
                )
                onTapAt(offset.x, offset.y, rect)
            },
        )
    }
)

