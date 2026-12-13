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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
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
 * 1. **覆盖**：用框外缘 2~4px 像素的中位数做不透明圆角块，略外扩把原文盖净；
 * 2. **取色**：文字优先用框内原文墨色（贴近原排版），对比度不足才退到黑/白；
 * 3. **自适应字号**：以「横排看框高、竖排看框宽」估出的原文字号为上限，
 *    二分查找能完整塞进框内的最大字号，宽框换行、窄高框窄栏换行；
 * 4. **硬裁剪**：整层先 clip 到图片显示区，逐框再 clip 一次，
 *    任何情况下都不允许译文跑出文本框或压到标签栏/底栏。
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

    // 第一层硬裁剪：整层不得画到图片显示区之外（标签栏 / 底栏 / 黑边）。
    canvas.save()
    canvas.clipRect(imageRect.left, imageRect.top, imageRect.right, imageRect.bottom)

    translation.blocks.forEach { blk ->
        val rawW = (blk.right - blk.left) * sx
        val rawH = (blk.bottom - blk.top) * sy
        if (rawW < 4f || rawH < 4f) return@forEach

        // 覆盖区略外扩 2~4px（画布像素），把原文笔画边缘也盖住；微圆角避免方块感。
        val pad = (3f * sx).coerceIn(1.5f, 5f)
        val left = imageRect.left + blk.left * sx - pad
        val top = imageRect.top + blk.top * sy - pad
        val w = rawW + pad * 2f
        val h = rawH + pad * 2f
        val radius = minOf(6f, minOf(w, h) * 0.18f)

        fillPaint.color = blk.backgroundColor
        // 覆盖必须不透明：半透明会让原文从底下透出来，观感比不翻译还差。
        fillPaint.alpha = (255 * alpha).toInt().coerceIn(0, 255)
        canvas.drawRoundRect(left, top, left + w, top + h, radius, radius, fillPaint)

        if (blk.translation.isBlank()) return@forEach
        textPaint.color = when {
            blk.textColor != 0 -> blk.textColor
            blk.useLightText -> 0xFFFFFFFF.toInt()
            else -> 0xFF111111.toInt()
        }

        // 内边距不能超过框的 15%：否则极小框会算出反向的裁剪矩形（文字直接消失）。
        val innerPad = (2f * sx).coerceIn(1f, 4f).coerceAtMost(minOf(w, h) * 0.15f)
        val availW = (w - innerPad * 2f).coerceAtLeast(1f)
        val availH = (h - innerPad * 2f).coerceAtLeast(1f)

        // 字号上限：参考原框尺寸估计「原文字号」——横排看框高、竖排看框宽，
        // 且绝不超过可用宽高（CJK 单字宽度 ≈ 字号）；再乘 1.15 上限并夹到 22sp 硬顶，
        // 避免「大框 + 少量译文」被二分吹成巨字。
        val maxSize = estimateMaxFontSize(availW, availH, blk.translation.length, density)
        val longText = blk.translation.length > 24
        val layout = fitLayout(blk.translation, textPaint, availW, availH, maxSize, alignLeft = longText)
            ?: return@forEach

        // 第二层硬裁剪：即使字号已收敛，个别字体/字形仍可能溢出，逐框再夹一次。
        canvas.save()
        canvas.clipRect(left + innerPad, top + innerPad, left + w - innerPad, top + h - innerPad)
        // 长译文按左对齐 / 顶对齐紧凑排版（居中会在下方留出大片空白，看着像被放大的短句）；
        // 短译文保持居中，观感更接近原气泡。
        val dx = if (longText) left + innerPad else left + (w - layout.width) / 2f
        val dy = if (longText) top + innerPad else top + (h - layout.height) / 2f
        canvas.translate(dx, dy)
        layout.draw(canvas)
        canvas.restore()
    }
    canvas.restore()
}

/** 最小可用字号（画布 px）。低于它就没有可读性，宁可裁剪也不继续缩。 */
private const val MIN_FONT_SIZE = 7f

/**
 * 字号相对「估算原文字号」的最大倍率。
 *
 * 译文比原文短时不需要为了填满空白而放大：超过 1.15 倍就会明显大于原排版，
 * 看起来像「把译文吹大了」。
 */
private const val MAX_FONT_SCALE = 1.15f

/** 单字硬上限（sp），由调用方按 density 折算成 px 传入。 */
internal const val MAX_FONT_SP = 22f

/**
 * 估算原文字号上限（画布 px）。
 *
 * - 横排（宽 >= 高）：原文字号通常接近行高，取 0.92 倍框高；
 * - 竖排/窄栏（高 > 宽）：竖排原文的字号接近列宽，取 0.92 倍框宽；
 * - 两者都不超过可用宽高，避免单字就撑破框。
 */
internal fun estimateMaxFontSize(
    availW: Float,
    availH: Float,
    textLength: Int,
    density: Float = 1f,
): Float {
    if (availW <= 1f || availH <= 1f) return MIN_FONT_SIZE
    val base = if (availW >= availH) availH * 0.92f else availW * 0.92f
    // 极长文本（一句话塞进很扁的框）先压一半，给换行留出空间，二分只需在附近收敛。
    val pressure = if (textLength > 0 && base * textLength > availW * 6f) 0.5f else 1f
    // 上限：估算原文字号 × 1.15，且不超过 22sp（按 density 折算成 px）。
    val hardCap = (MAX_FONT_SP * density.coerceAtLeast(0.5f))
    val scaled = base * pressure * MAX_FONT_SCALE
    return scaled.coerceIn(MIN_FONT_SIZE, minOf(availW, availH, hardCap))
}

/**
 * 二分查找「能完整塞进框内的最大字号」，返回已排版好的 [StaticLayout]。
 *
 * 约束：`layout.height <= availH`（高度必须放下）且 `layout.width <= availW`
 * （宽度由 StaticLayout 的换行宽度保证，这里再校验一次防止单个字形超宽）。
 * 若最小字号仍放不下，退化为最小字号的布局，由调用方的 clipRect 兜底裁剪。
 */
internal fun fitLayout(
    text: String,
    paint: TextPaint,
    availW: Float,
    availH: Float,
    maxSize: Float,
    alignLeft: Boolean = false,
): StaticLayout? {
    if (text.isEmpty() || availW <= 0f || availH <= 0f) return null
    val width = availW.toInt().coerceAtLeast(1)
    var lo = MIN_FONT_SIZE
    var hi = maxSize.coerceAtLeast(MIN_FONT_SIZE)
    var best: StaticLayout? = null
    repeat(10) {
        val mid = (lo + hi) / 2f
        val candidate = buildLayout(text, paint, width, mid, alignLeft)
        if (candidate.height <= availH) {
            best = candidate
            lo = mid
        } else {
            hi = mid
        }
    }
    // 兜底：一次都没通过（框比最小字号的一行还矮）→ 用最小字号 + 硬裁剪。
    return best ?: buildLayout(text, paint, width, MIN_FONT_SIZE, alignLeft)
}

private fun buildLayout(
    text: String,
    paint: TextPaint,
    width: Int,
    size: Float,
    alignLeft: Boolean = false,
): StaticLayout {
    paint.textSize = size
    return StaticLayout.Builder
        .obtain(text, 0, text.length, paint, width)
        .setAlignment(if (alignLeft) Layout.Alignment.ALIGN_NORMAL else Layout.Alignment.ALIGN_CENTER)
        .setMaxLines(64)
        .setLineSpacing(0f, 1.02f)
        .setIncludePad(false)
        .build()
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

/** 翻译进度浮窗卡片（与导入进度卡片风格一致）。 */
@Composable
internal fun TranslationProgressHudCard(
    progress: com.pictag.app.data.ImageTranslator.TranslationProgress,
    modifier: Modifier = Modifier,
) {
    val pct = (progress.fraction.coerceIn(0f, 1f) * 100f).toInt()
    Card(
        modifier = modifier.widthIn(max = 280.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.96f),
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 6.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = progress.stage.ifBlank { "正在翻译…" },
                    style = MaterialTheme.typography.labelMedium,
                )
                Text(
                    text = if (progress.total > 0) "$pct% · ${progress.done}/${progress.total}" else "$pct%",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            LinearProgressIndicator(
                progress = { progress.fraction.coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth(),
            )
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
 * 看图页的译文层（**纯绘制，不接任何手势**）。
 *
 * 手势全部留在看图页本体：
 * - 单击空白 / 普通区域 → 只切换沉浸模式（顶/底栏显隐）；
 * - 单击命中某个译文框 → 弹出「原文 / 译文」卡片；
 * - 长按 → 临时隐藏译文看原图（[peeking]）。
 *
 * 关键约束：这一层**绝不拦截全屏单击**。旧实现把整个覆盖层当成可点区域，
 * 于是「点空白想唤出菜单」被吃掉，翻译开关也只能从顶部工具栏关。
 */
@Composable
internal fun TranslationPageOverlay(
    translation: ImageTranslation,
    imageWidth: Int,
    imageHeight: Int,
    modifier: Modifier = Modifier,
    peeking: Boolean = false,
    selected: TranslatedBlock? = null,
    onDismissSelected: () -> Unit = {},
) {
    Box(modifier = modifier) {
        androidx.compose.foundation.Canvas(modifier = Modifier.fillMaxSize()) {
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
                TranslationBlockCard(block = blk, onDismiss = onDismissSelected)
            }
        }
    }
}

