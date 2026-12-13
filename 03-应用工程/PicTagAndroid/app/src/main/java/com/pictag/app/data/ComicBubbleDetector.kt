package com.pictag.app.data

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import com.pictag.app.AppLogger
import java.nio.FloatBuffer
import java.nio.LongBuffer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 专职漫画气泡与文字区域检测器（Apache-2.0，`ogkalu/comic-text-and-bubble-detector` RT-DETR-v2 INT8）。
 *
 * 输出 3 类：
 * - `0` = `bubble`（气泡外框）
 * - `1` = `text_bubble`（气泡内文字）
 * - `2` = `text_free`（画面散字 / 拟声词）
 */
object ComicBubbleDetector {

    private const val TAG = "ComicDet"
    const val ASSET_PATH = "models/comic_bubble_det_int8.onnx"
    const val INPUT_SIZE = 640
    const val SCORE_THRESHOLD = 0.35f
    const val TEXT_SCORE_THRESHOLD = 0.26f
    const val NMS_IOMIN_THRESHOLD = 0.70f

    const val LABEL_BUBBLE = 0
    const val LABEL_TEXT_BUBBLE = 1
    const val LABEL_TEXT_FREE = 2

    data class Detection(
        val label: Int,
        val box: Rect,
        val score: Float,
        val enclosingBubble: Rect? = null,
    )

    private val lock = Any()
    @Volatile
    private var session: OrtSession? = null

    fun isAvailable(context: Context): Boolean =
        runCatching { context.assets.open(ASSET_PATH).close(); true }.getOrDefault(false)

    private fun ensureAssetFile(context: Context, assetPath: String): String {
        val outFile = java.io.File(context.filesDir, "ort_cache/$assetPath")
        if (outFile.isFile && outFile.length() > 0L) return outFile.absolutePath
        outFile.parentFile?.mkdirs()
        val tmp = java.io.File(outFile.parentFile, "${outFile.name}.tmp")
        context.assets.open(assetPath).use { input ->
            tmp.outputStream().use { output -> input.copyTo(output) }
        }
        if (outFile.exists()) outFile.delete()
        if (!tmp.renameTo(outFile)) {
            tmp.copyTo(outFile, overwrite = true)
            tmp.delete()
        }
        return outFile.absolutePath
    }

    private fun ensureSession(context: Context): OrtSession {
        session?.let { return it }
        synchronized(lock) {
            session?.let { return it }
            val env = OrtEnvironment.getEnvironment()
            val path = ensureAssetFile(context, ASSET_PATH)
            val opts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(2, 4))
            }
            return env.createSession(path, opts).also { session = it }
        }
    }

    fun release() {
        synchronized(lock) {
            runCatching { session?.close() }
            session = null
        }
    }

    fun detect(context: Context, bitmap: Bitmap): List<Detection> {
        val full = detectSingle(context, bitmap)
        val extra = ArrayList<Detection>()
        if (bitmap.height > bitmap.width * 1.35f && bitmap.height >= 1200) {
            val mid = bitmap.height / 2
            val overlap = (bitmap.height * 0.06f).toInt().coerceAtLeast(32)
            extra += detectRegion(context, bitmap, 0, 0, bitmap.width, (mid + overlap).coerceAtMost(bitmap.height))
            extra += detectRegion(context, bitmap, 0, (mid - overlap).coerceAtLeast(0), bitmap.width, bitmap.height)
        } else if (bitmap.width >= 1200 && bitmap.height >= 1200) {
            val mx = bitmap.width / 2
            val my = bitmap.height / 2
            val ox = (bitmap.width * 0.06f).toInt().coerceAtLeast(32)
            val oy = (bitmap.height * 0.06f).toInt().coerceAtLeast(32)
            extra += detectRegion(context, bitmap, 0, 0, (mx + ox).coerceAtMost(bitmap.width), (my + oy).coerceAtMost(bitmap.height))
            extra += detectRegion(context, bitmap, (mx - ox).coerceAtLeast(0), 0, bitmap.width, (my + oy).coerceAtMost(bitmap.height))
            extra += detectRegion(context, bitmap, 0, (my - oy).coerceAtLeast(0), (mx + ox).coerceAtMost(bitmap.width), bitmap.height)
            extra += detectRegion(context, bitmap, (mx - ox).coerceAtLeast(0), (my - oy).coerceAtLeast(0), bitmap.width, bitmap.height)
        }
        if (extra.isEmpty()) return full
        val combined = full + extra
        val bubbles = nmsByIoMin(combined.filter { it.label == LABEL_BUBBLE })
        val texts = nmsByIoMin(combined.filter { it.label == LABEL_TEXT_BUBBLE || it.label == LABEL_TEXT_FREE })
        val bound = texts.map { td ->
            if (td.label == LABEL_TEXT_BUBBLE) {
                val parent = bubbles.firstOrNull { b -> ioMin(td.box, b.box) >= 0.5f }
                if (parent != null) td.copy(enclosingBubble = parent.box) else td
            } else {
                td
            }
        }
        val orphans = bubbles.filter { b -> texts.none { td -> ioMin(td.box, b.box) >= 0.30f } }
        val finalList = if (bound.isNotEmpty() || orphans.isNotEmpty()) bound + orphans else bubbles
        return finalList.sortedWith(
            compareBy<Detection>({ it.box.top / max(1, bitmap.height / 8) }, { -it.box.centerX() }),
        )
    }

    private fun detectRegion(
        context: Context,
        bitmap: Bitmap,
        x0: Int,
        y0: Int,
        x1: Int,
        y1: Int,
    ): List<Detection> {
        if (x1 - x0 < 64 || y1 - y0 < 64) return emptyList()
        val crop = Bitmap.createBitmap(bitmap, x0, y0, x1 - x0, y1 - y0)
        return try {
            detectSingle(context, crop).map { d ->
                Detection(
                    label = d.label,
                    box = Rect(d.box.left + x0, d.box.top + y0, d.box.right + x0, d.box.bottom + y0),
                    score = d.score,
                    enclosingBubble = d.enclosingBubble?.let {
                        Rect(it.left + x0, it.top + y0, it.right + x0, it.bottom + y0)
                    },
                )
            }
        } finally {
            if (crop !== bitmap) crop.recycle()
        }
    }

    private fun detectSingle(context: Context, bitmap: Bitmap): List<Detection> {
        val sess = ensureSession(context)
        val env = OrtEnvironment.getEnvironment()
        val chw = preprocess(bitmap)
        val imgTensor = OnnxTensor.createTensor(
            env,
            FloatBuffer.wrap(chw),
            longArrayOf(1L, 3L, INPUT_SIZE.toLong(), INPUT_SIZE.toLong()),
        )
        // Python 非正方形 800x400 实测确认 orig_target_sizes 顺序为 [width, height]
        val sizeTensor = OnnxTensor.createTensor(
            env,
            LongBuffer.wrap(longArrayOf(bitmap.width.toLong(), bitmap.height.toLong())),
            longArrayOf(1L, 2L),
        )
        try {
            sess.run(mapOf("images" to imgTensor, "orig_target_sizes" to sizeTensor)).use { res ->
                val labels = (res[0].value as Array<LongArray>)[0]
                val boxes = (res[1].value as Array<Array<FloatArray>>)[0]
                val scores = (res[2].value as Array<FloatArray>)[0]
                return postprocess(labels, boxes, scores, bitmap.width, bitmap.height)
            }
        } catch (e: Throwable) {
            AppLogger.w(TAG, "气泡检测失败: ${e.message}")
            return emptyList()
        } finally {
            runCatching { imgTensor.close() }
            runCatching { sizeTensor.close() }
        }
    }

    internal fun preprocess(bitmap: Bitmap): FloatArray {
        val soft = if (bitmap.config == Bitmap.Config.HARDWARE) {
            bitmap.copy(Bitmap.Config.ARGB_8888, false)
        } else {
            bitmap
        }
        val scaled = if (soft.width == INPUT_SIZE && soft.height == INPUT_SIZE) {
            soft
        } else {
            Bitmap.createScaledBitmap(soft, INPUT_SIZE, INPUT_SIZE, true)
        }
        val pixels = IntArray(INPUT_SIZE * INPUT_SIZE)
        scaled.getPixels(pixels, 0, INPUT_SIZE, 0, 0, INPUT_SIZE, INPUT_SIZE)
        if (scaled !== soft) scaled.recycle()
        if (soft !== bitmap) soft.recycle()
        val plane = INPUT_SIZE * INPUT_SIZE
        val out = FloatArray(3 * plane)
        for (i in 0 until plane) {
            val px = pixels[i]
            out[i] = ((px ushr 16) and 0xFF) / 255f
            out[plane + i] = ((px ushr 8) and 0xFF) / 255f
            out[plane * 2 + i] = (px and 0xFF) / 255f
        }
        return out
    }

    internal fun postprocess(
        labels: LongArray,
        boxes: Array<FloatArray>,
        scores: FloatArray,
        imgW: Int,
        imgH: Int,
    ): List<Detection> {
        val raw = ArrayList<Detection>()
        for (i in scores.indices) {
            val sc = scores[i]
            val lb = labels[i].toInt()
            val minScore = if (lb == LABEL_BUBBLE) SCORE_THRESHOLD else TEXT_SCORE_THRESHOLD
            if (sc < minScore) continue
            val b = boxes[i]
            val x0 = b[0].roundToInt().coerceIn(0, max(0, imgW - 1))
            val y0 = b[1].roundToInt().coerceIn(0, max(0, imgH - 1))
            val x1 = b[2].roundToInt().coerceIn(x0 + 1, max(1, imgW))
            val y1 = b[3].roundToInt().coerceIn(y0 + 1, max(1, imgH))
            if (x1 - x0 < 4 || y1 - y0 < 4) continue
            raw += Detection(lb, Rect(x0, y0, x1, y1), sc)
        }

        val bubbles = nmsByIoMin(raw.filter { it.label == LABEL_BUBBLE })
        val textBoxes = nmsByIoMin(raw.filter { it.label == LABEL_TEXT_BUBBLE || it.label == LABEL_TEXT_FREE })

        val bound = textBoxes.map { td ->
            if (td.label == LABEL_TEXT_BUBBLE) {
                val parent = bubbles.firstOrNull { b -> ioMin(td.box, b.box) >= 0.5f }
                if (parent != null) td.copy(enclosingBubble = parent.box) else td
            } else {
                td
            }
        }
        // 补充未被任何 textBoxes 覆盖的孤立 bubble（避免部分气泡因未检出 text_bubble 而整块丢失）
        val orphanBubbles = bubbles.filter { b ->
            textBoxes.none { td -> ioMin(td.box, b.box) >= 0.30f }
        }
        val finalList = if (bound.isNotEmpty() || orphanBubbles.isNotEmpty()) {
            bound + orphanBubbles
        } else {
            bubbles
        }
        // 漫画阅读顺序：默认从右到左、从上到下
        return finalList.sortedWith(
            compareBy<Detection>({ it.box.top / max(1, imgH / 8) }, { -it.box.centerX() }),
        )
    }

    private fun nmsByIoMin(items: List<Detection>): List<Detection> {
        if (items.size <= 1) return items
        val sorted = items.sortedByDescending { it.score }
        val kept = ArrayList<Detection>(sorted.size)
        for (cand in sorted) {
            if (kept.none { prev -> ioMin(cand.box, prev.box) > NMS_IOMIN_THRESHOLD }) {
                kept += cand
            }
        }
        return kept
    }

    private fun ioMin(a: Rect, b: Rect): Float {
        val ix0 = max(a.left, b.left)
        val iy0 = max(a.top, b.top)
        val ix1 = min(a.right, b.right)
        val iy1 = min(a.bottom, b.bottom)
        if (ix1 <= ix0 || iy1 <= iy0) return 0f
        val inter = (ix1 - ix0).toFloat() * (iy1 - iy0).toFloat()
        val areaA = a.width().toFloat() * a.height().toFloat()
        val areaB = b.width().toFloat() * b.height().toFloat()
        val minArea = min(areaA, areaB).coerceAtLeast(1f)
        return inter / minArea
    }
}
