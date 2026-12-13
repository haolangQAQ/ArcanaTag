package com.pictag.app.data

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * PP-OCRv4 的纯数学层：预处理、DB 后处理、CTC 解码。
 *
 * 与 `PpOcrEngine`（跑 ONNX）分开，是为了让这几段能在 JVM 单测里用**真实模型输出**校验：
 * 本机的 `onnxruntime-android` 只有 Android ELF，JVM 里无法执行推理，所以金标准由 Python
 * 用同一批模型在合成样例图上生成（`app/src/test/resources/ppocr_golden.json`）。
 *
 * 参数与 RapidOCR 默认值一致：det 阈值 0.3 / box 0.6 / unclip 1.5 / 最小边 3；
 * rec 输入 3×48×320、`(x/255-0.5)/0.5`；CTC blank = 0，其余按 `ppocr_keys_v1.txt` 顺序映射。
 */
object PpOcr {

    const val DET_LIMIT_SIDE = 960
    const val DET_THRESHOLD = 0.3f
    const val BOX_THRESHOLD = 0.6f
    const val UNCLIP_RATIO = 1.5f
    const val MIN_BOX_SIDE = 3

    const val REC_HEIGHT = 48
    const val REC_MAX_WIDTH = 320

    /** ImageNet 归一化常数（det 用）。 */
    private val MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
    private val STD = floatArrayOf(0.229f, 0.224f, 0.225f)

    /** 检测框（原图坐标，右/下为开区间）。 */
    data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int, val score: Float)

    /**
     * det 输入尺寸：最长边不超过 [limit]，宽高各自按 32 取整。
     *
     * 与 RapidOCR 一致：先等比缩到 limit 内，再 `round(side/32)*32`，下限 32。
     */
    fun detInputSize(width: Int, height: Int, limit: Int = DET_LIMIT_SIDE): Pair<Int, Int> {
        if (width <= 0 || height <= 0) return 32 to 32
        val ratio = min(1.0f, limit.toFloat() / max(width, height).toFloat())
        val rw = max(32, (width * ratio / 32f).roundToInt() * 32)
        val rh = max(32, (height * ratio / 32f).roundToInt() * 32)
        return rw to rh
    }

    /** det 预处理：双线性缩放 → /255 → ImageNet 归一 → NCHW(RGB)。 */
    fun detPreprocess(bitmap: Bitmap, targetW: Int, targetH: Int): FloatArray {
        val scaled = Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
        val pixels = IntArray(targetW * targetH)
        scaled.getPixels(pixels, 0, targetW, 0, 0, targetW, targetH)
        if (scaled !== bitmap) scaled.recycle()
        val plane = targetW * targetH
        val out = FloatArray(3 * plane)
        for (i in 0 until plane) {
            val px = pixels[i]
            val r = ((px ushr 16) and 0xFF) / 255f
            val g = ((px ushr 8) and 0xFF) / 255f
            val b = (px and 0xFF) / 255f
            out[i] = (r - MEAN[0]) / STD[0]
            out[plane + i] = (g - MEAN[1]) / STD[1]
            out[plane * 2 + i] = (b - MEAN[2]) / STD[2]
        }
        return out
    }

    /**
     * DB 后处理：阈值 → 连通域 → 均值分过滤 → unclip 扩张 → 映射回原图。
     *
     * 连通域用显式栈的 4 邻域 DFS，扫描顺序（先行后列）与 Python 金标准一致，
     * 保证框的顺序也一致，便于逐项断言。
     */
    fun dbPostprocess(
        prob: FloatArray,
        pw: Int,
        ph: Int,
        srcW: Int,
        srcH: Int,
    ): List<Box> {
        if (prob.size < pw * ph) return emptyList()
        val visited = BooleanArray(pw * ph)
        val boxes = ArrayList<Box>()
        val sx = srcW.toFloat() / pw
        val sy = srcH.toFloat() / ph
        val stack = IntArray(pw * ph)

        for (y0 in 0 until ph) {
            for (x0 in 0 until pw) {
                val startIdx = y0 * pw + x0
                if (prob[startIdx] <= DET_THRESHOLD || visited[startIdx]) continue
                var sp = 0
                stack[sp++] = startIdx
                visited[startIdx] = true
                var minX = x0
                var maxX = x0
                var minY = y0
                var maxY = y0
                var sum = 0.0
                var count = 0
                while (sp > 0) {
                    val cur = stack[--sp]
                    val cy = cur / pw
                    val cx = cur % pw
                    sum += prob[cur]
                    count++
                    if (cx < minX) minX = cx
                    if (cx > maxX) maxX = cx
                    if (cy < minY) minY = cy
                    if (cy > maxY) maxY = cy
                    // 邻居顺序与 Python 侧保持一致
                    if (cy + 1 < ph) sp = pushIf(prob, visited, stack, sp, (cy + 1) * pw + cx)
                    if (cy - 1 >= 0) sp = pushIf(prob, visited, stack, sp, (cy - 1) * pw + cx)
                    if (cx + 1 < pw) sp = pushIf(prob, visited, stack, sp, cy * pw + cx + 1)
                    if (cx - 1 >= 0) sp = pushIf(prob, visited, stack, sp, cy * pw + cx - 1)
                }
                val w = maxX - minX + 1
                val h = maxY - minY + 1
                if (w < MIN_BOX_SIDE || h < MIN_BOX_SIDE) continue
                val score = (sum / count).toFloat()
                if (score < BOX_THRESHOLD) continue
                val d = (w * h) * UNCLIP_RATIO / (2f * (w + h))
                val l = max(0, ((minX - d) * sx).roundToInt())
                val t = max(0, ((minY - d) * sy).roundToInt())
                val r = min(srcW, ((maxX + 1 + d) * sx).roundToInt())
                val b = min(srcH, ((maxY + 1 + d) * sy).roundToInt())
                if (r - l < 2 || b - t < 2) continue
                boxes += Box(l, t, r, b, score)
            }
        }
        return boxes
    }

    private fun pushIf(
        prob: FloatArray,
        visited: BooleanArray,
        stack: IntArray,
        sp: Int,
        idx: Int,
    ): Int {
        if (visited[idx] || prob[idx] <= DET_THRESHOLD) return sp
        visited[idx] = true
        stack[sp] = idx
        return sp + 1
    }

    /** rec 输入宽度：保持宽高比缩到高 48，最宽 320（不足部分补 0）。 */
    fun recInputWidth(width: Int, height: Int): Int {
        if (width <= 0 || height <= 0) return 1
        return max(1, min(REC_MAX_WIDTH, (REC_HEIGHT.toFloat() * width / height).roundToInt()))
    }

    /** rec 预处理：高 48、宽 [contentWidth]、右侧补 0，`(x/255-0.5)/0.5`，NCHW(RGB)。 */
    fun recPreprocess(bitmap: Bitmap): Pair<FloatArray, Int> {
        val contentWidth = recInputWidth(bitmap.width, bitmap.height)
        val scaled = Bitmap.createScaledBitmap(bitmap, contentWidth, REC_HEIGHT, true)
        val pixels = IntArray(contentWidth * REC_HEIGHT)
        scaled.getPixels(pixels, 0, contentWidth, 0, 0, contentWidth, REC_HEIGHT)
        if (scaled !== bitmap) scaled.recycle()
        val plane = REC_HEIGHT * REC_MAX_WIDTH
        val out = FloatArray(3 * plane)
        for (y in 0 until REC_HEIGHT) {
            for (x in 0 until contentWidth) {
                val px = pixels[y * contentWidth + x]
                val base = y * REC_MAX_WIDTH + x
                out[base] = (((px ushr 16) and 0xFF) / 255f - 0.5f) / 0.5f
                out[plane + base] = (((px ushr 8) and 0xFF) / 255f - 0.5f) / 0.5f
                out[plane * 2 + base] = ((px and 0xFF) / 255f - 0.5f) / 0.5f
            }
        }
        return out to contentWidth
    }

    /**
     * CTC 贪心解码：逐帧 argmax → 跳过 blank(0) → 合并相邻重复 → 映射词表。
     *
     * [indices] 是每帧的 argmax 下标；`0` 为 blank，`1..keys.size` 依次对应词表。
     */
    fun ctcDecode(indices: IntArray, keys: List<String>): String {
        val sb = StringBuilder(indices.size)
        var prev = 0
        for (idx in indices) {
            if (idx != 0 && idx != prev) {
                if (idx >= 1 && idx <= keys.size) sb.append(keys[idx - 1])
            }
            prev = idx
        }
        return sb.toString()
    }

    /** 从 [steps]×[classes] 的 logits 取每帧 argmax（便于把 ONNX 输出直接交给 [ctcDecode]）。 */
    fun argmaxPerStep(logits: FloatArray, steps: Int, classes: Int): IntArray {
        val out = IntArray(steps)
        for (t in 0 until steps) {
            var best = 0
            var bestScore = Float.NEGATIVE_INFINITY
            val base = t * classes
            for (c in 0 until classes) {
                val v = logits[base + c]
                if (v > bestScore) {
                    bestScore = v
                    best = c
                }
            }
            out[t] = best
        }
        return out
    }

    /** 词表解析：按行读 `ppocr_keys_v1.txt`，去掉末尾空行。 */
    fun parseKeys(text: String): List<String> {
        val lines = text.split('\n').map { it.removeSuffix("\r") }
        return if (lines.isNotEmpty() && lines.last().isEmpty()) lines.dropLast(1) else lines
    }

    /** 框覆盖的原图面积占比（多框取并集近似：按各自面积求和后截断到 1）。 */
    fun coverage(boxes: List<Box>, srcW: Int, srcH: Int): Float {
        if (srcW <= 0 || srcH <= 0) return 0f
        val total = srcW.toFloat() * srcH
        var sum = 0f
        boxes.forEach { sum += (it.right - it.left).coerceAtLeast(0) * (it.bottom - it.top).coerceAtLeast(0) }
        return (sum / total).coerceIn(0f, 1f)
    }

    /** 框覆盖到的 4×4 网格单元（与原 `cellBoxes` 语义一致）。 */
    fun gridCells(boxes: List<Box>, srcW: Int, srcH: Int, grid: Int = 4): List<Int> {
        if (srcW <= 0 || srcH <= 0) return emptyList()
        val hits = HashSet<Int>()
        boxes.forEach { box ->
            val cx1 = (box.left * grid / srcW).coerceIn(0, grid - 1)
            val cx2 = ((box.right - 1) * grid / srcW).coerceIn(0, grid - 1)
            val cy1 = (box.top * grid / srcH).coerceIn(0, grid - 1)
            val cy2 = ((box.bottom - 1) * grid / srcH).coerceIn(0, grid - 1)
            for (cy in cy1..cy2) for (cx in cx1..cx2) hits += cy * grid + cx
        }
        return hits.sorted()
    }

    /** 供测试判断浮点近似（框坐标必须完全相等，分数允许量化误差）。 */
    fun scoreEquals(a: Float, b: Float, eps: Float = 1e-3f): Boolean = abs(a - b) <= eps
}
