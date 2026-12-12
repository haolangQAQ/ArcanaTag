package com.pictag.app.data

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import com.pictag.app.AppLogger
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 端侧单目深度估计（Depth Anything V2 Small）。
 *
 * 设计约束（对应第 3 批硬性纪律）：
 * - **只按需推理**：仅在用户主动开启「3D 空间」时调用，导入/批量打标链路绝不触发。
 * - **缓存落 cacheDir**：`context.cacheDir/depth_maps/{mediaId}_d.png`，不写数据库。
 * - **Session 懒加载 + 空闲释放**：60s 无调用自动 close，收到 onTrimMemory 也释放。
 *
 * 深度语义：模型输出为**相对逆深度**（近景数值大、远景数值小），
 * 已用合成探针实测确认，归一化到 [0,255] 后前景=亮、背景=暗。
 */
object DepthEstimator {

    /** 端侧推理输入边长：392 = 14 * 28，满足 ViT patch 对齐，且兼顾速度与精度。 */
    const val INPUT_SIZE: Int = 392

    /** 深度图缓存目录名（放在 cacheDir，系统可自行回收）。 */
    const val CACHE_DIR_NAME: String = "depth_maps"

    /**
     * 深度图缓存版本（写进文件名）。
     *
     * v2：修了「归一化用输入尺寸而不是输出尺寸」的错位 bug，旧缓存里的深度图可能整体是平的，
     * 必须让它自然失效重算——否则已经看过 3D 的图会一直用旧文件，修复等于没生效。
     * v3：平滑从「盒式 radius=2」换成「双边 radius=4」，前景轮廓不再是硬阶跃；
     * 旧缓存的深度图会让网格出现一圈硬折痕，一并失效重算（只动 cacheDir）。
     */
    const val CACHE_VERSION: Int = 3

    /** 缓存上限：100 MB。 */
    const val CACHE_MAX_BYTES: Long = 100L * 1024 * 1024

    /** Session 空闲多少毫秒后自动释放。 */
    const val IDLE_RELEASE_MS: Long = 60_000L

    const val MODEL_ASSET_PATH: String = "models/depth_anything_v2_small_q8.onnx"

    private const val TAG = "DepthEstimator"

    /** 归一化后深度图的标准差低于该值即视为「平值」（0~255 灰阶）。 */
    const val FLAT_DEPTH_STD_DEV: Float = 8f

    private val IMAGENET_MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
    private val IMAGENET_STD = floatArrayOf(0.229f, 0.224f, 0.225f)

    private val executor = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "pictag-depth").apply { isDaemon = true }
    }

    // ── 纯函数区（可单测，不依赖 Android 图形栈） ────────────────────────

    /**
     * 计算等比缩放后的输入尺寸：keep_aspect_ratio + ensure_multiple_of=14。
     * 与 Python 侧 prepare_depth_model.preprocess 完全一致。
     */
    fun resolveInputSize(srcWidth: Int, srcHeight: Int, target: Int = INPUT_SIZE): Pair<Int, Int> {
        if (srcWidth <= 0 || srcHeight <= 0) return target to target
        val scale = target.toFloat() / max(srcWidth, srcHeight)
        val w = max(MULTIPLE_OF, (srcWidth * scale / MULTIPLE_OF).roundToInt() * MULTIPLE_OF)
        val h = max(MULTIPLE_OF, (srcHeight * scale / MULTIPLE_OF).roundToInt() * MULTIPLE_OF)
        return w to h
    }

    private const val MULTIPLE_OF = 14

    /**
     * 预处理：RGB、/255、ImageNet 归一化、NCHW。
     *
     * @param pixels ARGB_8888 像素数组（行优先）
     * @return float32 NCHW，长度 = 3 * dstH * dstW
     */
    fun preprocess(
        pixels: IntArray,
        srcWidth: Int,
        srcHeight: Int,
        dstWidth: Int = resolveInputSize(srcWidth, srcHeight).first,
        dstHeight: Int = resolveInputSize(srcWidth, srcHeight).second,
    ): FloatArray {
        val out = FloatArray(3 * dstWidth * dstHeight)
        val plane = dstWidth * dstHeight
        for (y in 0 until dstHeight) {
            // 双线性采样源坐标（与 Python 侧 preprocess 一致）
            val sy = if (dstHeight <= 1) 0f else (y + 0.5f) * srcHeight / dstHeight - 0.5f
            val y0 = kotlin.math.floor(sy).toInt().coerceIn(0, srcHeight - 1)
            val y1 = (y0 + 1).coerceAtMost(srcHeight - 1)
            val fy = (sy - y0).coerceIn(0f, 1f)
            for (x in 0 until dstWidth) {
                val sx = if (dstWidth <= 1) 0f else (x + 0.5f) * srcWidth / dstWidth - 0.5f
                val x0 = kotlin.math.floor(sx).toInt().coerceIn(0, srcWidth - 1)
                val x1 = (x0 + 1).coerceAtMost(srcWidth - 1)
                val fx = (sx - x0).coerceIn(0f, 1f)
                // 注意：这里必须用**源坐标**取像素，不能用目标坐标。
                val p00 = pixels[y0 * srcWidth + x0]
                val p10 = pixels[y0 * srcWidth + x1]
                val p01 = pixels[y1 * srcWidth + x0]
                val p11 = pixels[y1 * srcWidth + x1]
                for (c in 0 until 3) {
                    val shift = 8 * (2 - c) // c=0 -> R, c=1 -> G, c=2 -> B
                    val c00 = ((p00 shr shift) and 0xFF) / 255f
                    val c10 = ((p10 shr shift) and 0xFF) / 255f
                    val c01 = ((p01 shr shift) and 0xFF) / 255f
                    val c11 = ((p11 shr shift) and 0xFF) / 255f
                    val top = c00 + (c10 - c00) * fx
                    val bottom = c01 + (c11 - c01) * fx
                    val v = (top + (bottom - top) * fy - IMAGENET_MEAN[c]) / IMAGENET_STD[c]
                    out[c * plane + y * dstWidth + x] = v
                }
            }
        }
        return out
    }

    /**
     * 深度归一化：2%~98% 分位裁剪后线性映射到 [0,255]。
     *
     * Depth Anything V2 输出为相对**逆深度**（近大远小），
     * 所以这里**不做取反** —— 归一化后前景=亮、背景=暗，着色器直接用亮度当深度权重。
     */
    fun normalizeDepth(raw: FloatArray, width: Int, height: Int): ByteArray {
        require(raw.size >= width * height) { "raw 长度 ${raw.size} 小于 $width*$height" }
        val count = width * height
        val finite = FloatArray(count)
        var finiteCount = 0
        for (i in 0 until count) {
            val v = raw[i]
            if (v.isFinite()) finite[finiteCount++] = v
        }
        if (finiteCount == 0) {
            return ByteArray(count) { 128.toByte() }
        }
        val sorted = finite.copyOf(finiteCount)
        sorted.sort()
        val lo = sorted[((finiteCount - 1) * 0.02f).roundToInt()]
        val hi = sorted[((finiteCount - 1) * 0.98f).roundToInt()]
        val fallback = sorted[finiteCount / 2]
        // 使用 Double 计算跨度与偏差，避免 -Float.MAX_VALUE..+Float.MAX_VALUE 溢出成 Infinity，
        // 同时严格过滤非有限值，彻底消除 NaN.coerceIn(...) -> roundToInt() 异常。
        val pctSpan = hi.toDouble() - lo.toDouble()
        val globalMin = sorted[0].toDouble()
        val globalMax = sorted[finiteCount - 1].toDouble()
        val fullSpan = globalMax - globalMin
        val usePct = pctSpan.isFinite() && pctSpan > 1e-6
        val useFull = !usePct && fullSpan.isFinite() && fullSpan > 1e-6
        val span = when {
            usePct -> pctSpan
            useFull -> fullSpan
            else -> 1.0
        }
        val base = if (usePct) lo.toDouble() else globalMin
        val out = ByteArray(count)
        for (i in out.indices) {
            val rawVal = raw[i]
            val sample = if (rawVal.isFinite()) rawVal else fallback
            val ratio = ((sample.toDouble() - base) / span).toFloat()
            val clamped = if (ratio.isFinite()) ratio.coerceIn(0f, 1f) else 0.5f
            out[i] = (clamped * 255f).roundToInt().coerceIn(0, 255).toByte()
        }
        return out
    }

    /** 深度图统计（诊断 / 单测用）：范围、均值、标准差。 */
    data class DepthStats(
        val min: Int,
        val max: Int,
        val mean: Float,
        val stdDev: Float,
    ) {
        val span: Int get() = max - min
    }

    /**
     * 计算灰度深度图的统计量。
     *
     * **为什么需要它**：Depth Anything V2 输出的是相对视差，若归一化/尺寸错位，
     * 结果会退化成一片接近 128 的平值，着色器再怎么调也只有放大没有立体感。
     * 这里把「方差」显式量出来，日志与单测都能直接钉住「不是平值」。
     */
    fun stats(gray: ByteArray, width: Int = 0, height: Int = 0): DepthStats {
        val count = if (width > 0 && height > 0) {
            minOf(gray.size, width * height)
        } else {
            gray.size
        }
        if (count <= 0) return DepthStats(0, 0, 0f, 0f)
        var minV = 255
        var maxV = 0
        var sum = 0.0
        for (i in 0 until count) {
            val v = gray[i].toInt() and 0xFF
            if (v < minV) minV = v
            if (v > maxV) maxV = v
            sum += v
        }
        val mean = sum / count
        var acc = 0.0
        for (i in 0 until count) {
            val d = (gray[i].toInt() and 0xFF) - mean
            acc += d * d
        }
        return DepthStats(minV, maxV, mean.toFloat(), kotlin.math.sqrt(acc / count).toFloat())
    }

    /**
     * 盒式平滑（可分离，radius=2~3px），抑制前景轮廓硬锯齿导致的视差撕裂。
     * 边界用钳位复制（edge clamp）。
     */    fun smoothDepth(data: ByteArray, width: Int, height: Int, radius: Int = 2): ByteArray {
        if (radius <= 0) return data
        val tmp = IntArray(data.size)
        // 水平方向
        for (y in 0 until height) {
            val row = y * width
            for (x in 0 until width) {
                var sum = 0
                var cnt = 0
                for (k in -radius..radius) {
                    val xx = (x + k).coerceIn(0, width - 1)
                    sum += data[row + xx].toInt() and 0xFF
                    cnt++
                }
                tmp[row + x] = sum / cnt
            }
        }
        // 垂直方向
        val out = ByteArray(data.size)
        for (y in 0 until height) {
            for (x in 0 until width) {
                var sum = 0
                var cnt = 0
                for (k in -radius..radius) {
                    val yy = (y + k).coerceIn(0, height - 1)
                    sum += tmp[yy * width + x]
                    cnt++
                }
                out[y * width + x] = (sum / cnt).coerceIn(0, 255).toByte()
            }
        }
        return out
    }

    /**
     * 双边滤波（可分离近似）：保边平滑，专门用来消除前景轮廓处的**尖锐深度阶跃**。
     *
     * 为什么必须是保边滤波而不是普通高斯：普通模糊会把主体轮廓糊掉，
     * 网格位移时人物边缘会「化开」；双边滤波只在**值相近**的邻域内平均，
     * 轮廓两侧的深度差仍然保留，但阶跃被抹成 3~5px 的缓坡 ——
     * 这正是「耳尖/边缘撕裂一圈」消失的原因。
     *
     * @param radius 半径（3~5px 是实测最舒服的区间）
     * @param rangeSigma 值域标准差（灰度级），越大越接近高斯模糊
     */
    fun smoothDepthBilateral(
        data: ByteArray,
        width: Int,
        height: Int,
        radius: Int = 4,
        rangeSigma: Float = 22f,
    ): ByteArray {
        if (radius <= 0 || width <= 0 || height <= 0 || data.isEmpty()) return data
        val r = radius.coerceIn(1, 8)
        val spatial = FloatArray(r + 1) { i ->
            kotlin.math.exp(-(i * i).toFloat() / (2f * (r / 2f).coerceAtLeast(0.5f) * (r / 2f).coerceAtLeast(0.5f)))
        }
        val rangeDenom = 2f * rangeSigma * rangeSigma
        val tmp = IntArray(data.size)
        // 水平
        for (y in 0 until height) {
            val row = y * width
            for (x in 0 until width) {
                val center = data[row + x].toInt() and 0xFF
                var acc = 0f
                var wsum = 0f
                for (k in -r..r) {
                    val xx = (x + k).coerceIn(0, width - 1)
                    val v = data[row + xx].toInt() and 0xFF
                    val d = (v - center).toFloat()
                    val w = spatial[k.let { if (it < 0) -it else it }] * kotlin.math.exp(-(d * d) / rangeDenom)
                    acc += v * w
                    wsum += w
                }
                tmp[row + x] = (acc / wsum.coerceAtLeast(1e-4f)).toInt().coerceIn(0, 255)
            }
        }
        // 垂直
        val out = ByteArray(data.size)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val center = tmp[y * width + x]
                var acc = 0f
                var wsum = 0f
                for (k in -r..r) {
                    val yy = (y + k).coerceIn(0, height - 1)
                    val v = tmp[yy * width + x]
                    val d = (v - center).toFloat()
                    val w = spatial[k.let { if (it < 0) -it else it }] * kotlin.math.exp(-(d * d) / rangeDenom)
                    acc += v * w
                    wsum += w
                }
                out[y * width + x] = (acc / wsum.coerceAtLeast(1e-4f)).toInt().coerceIn(0, 255).toByte()
            }
        }
        return out
    }

    /**
     * 3D 网格渲染用的深度预处理流水线（唯一入口，生产与单测共用）。
     *
     * 两步：
     * 1. 双边滤波 radius=4：抹平前景轮廓的硬阶跃，同时保住轮廓两侧的深度差；
     * 2. 极轻盒式平滑 radius=1：把上一步留下的缓坡再羽化 1px，
     *    让网格顶点在轮廓处是**连续过渡**而不是折痕。
     *
     * 单步 UV 偏移时代最刺眼的「沿人物耳尖/边缘撕裂一圈」就是硬阶跃造成的。
     */
    fun smoothDepthForParallax(data: ByteArray, width: Int, height: Int): ByteArray {
        val bilateral = smoothDepthBilateral(data, width, height, radius = 4)
        return smoothDepth(bilateral, width, height, radius = 1)
    }

    /**
     * LRU 淘汰：返回需要删除的文件列表（保留最新的 [maxBytes] 容量）。
     * 纯函数，便于单测。
     *
     * @param entries (文件, 最后访问时间戳, 文件字节数)
     */
    fun selectFilesToEvict(
        entries: List<Triple<File, Long, Long>>,
        maxBytes: Long,
    ): List<File> {
        if (entries.isEmpty()) return emptyList()
        // 按最后访问时间从旧到新排
        val sorted = entries.sortedBy { it.second }
        var total = sorted.sumOf { it.third }
        val evict = mutableListOf<File>()
        for ((file, _, size) in sorted) {
            if (total <= maxBytes) break
            evict += file
            total -= size
        }
        return evict
    }

    // ── 运行时区 ─────────────────────────────────────────────────────────

    private class SessionHolder {
        var session: ManagedOrtSession? = null
        var lastUsedAt: Long = 0L
        var releaseTask: ScheduledFuture<*>? = null
    }

    /** 推理输出 + **它自己的** 宽高（DPT 头输出可能与输入尺寸不同，不能拿 dstW/dstH 硬套）。 */
    private class InferenceBox(val data: FloatArray?, val width: Int, val height: Int)

    private val holder = SessionHolder()
    private val stateLock = Any()
    private val initLock = Any()

    @Volatile
    private var appContext: Context? = null

    fun attachContext(context: Context) {
        appContext = context.applicationContext
    }

    private fun cacheDir(context: Context): File =
        File(context.cacheDir, CACHE_DIR_NAME).apply { if (!exists()) mkdirs() }

    fun depthCacheFile(context: Context, mediaId: Long): File =
        File(cacheDir(context), "${mediaId}_d$CACHE_VERSION.png")

    /** 清理全部深度缓存（设置页「清空深度图缓存」）。 */
    fun clearCache(context: Context): Long {
        val dir = cacheDir(context)
        var freed = 0L
        dir.listFiles()?.forEach { f ->
            val size = f.length()
            if (f.delete()) freed += size
        }
        AppLogger.depth("clearCache", "freed=$freed bytes")
        return freed
    }

    /** 缓存占用字节数。 */
    fun cacheSizeBytes(context: Context): Long =
        cacheDir(context).listFiles()?.sumOf { it.length() } ?: 0L

    /** 触发 LRU 淘汰，保证缓存不超过上限。 */
    fun enforceCacheBudget(context: Context) {
        val dir = cacheDir(context)
        val files = dir.listFiles()?.toList() ?: return
        if (files.isEmpty()) return
        val entries = files.map { f -> Triple(f, f.lastModified(), f.length()) }
        val evict = selectFilesToEvict(entries, CACHE_MAX_BYTES)
        var freed = 0L
        evict.forEach { f ->
            val len = f.length()
            if (f.delete()) freed += len
        }
        if (freed > 0) AppLogger.depth("enforceCacheBudget", "evicted=${evict.size} freed=$freed")
    }

    /**
     * 读取缓存的深度图（单通道灰度 PNG），命中时 < 10ms。
     */
    fun loadCachedDepth(context: Context, mediaId: Long): ByteArray? {
        val f = depthCacheFile(context, mediaId)
        if (!f.exists()) return null
        return try {
            val bytes = f.readBytes()
            f.setLastModified(System.currentTimeMillis())
            bytes
        } catch (e: Exception) {
            AppLogger.depth("loadCachedDepth", "read failed: ${e.message}", e)
            null
        }
    }

    /**
     * 端侧推理入口。**只应在用户主动开启 3D 空间时调用。**
     *
     * @return 归一化+平滑后的单通道深度图字节（PNG 编码前的原始灰度），
     * 或 null 表示失败。
     */
    suspend fun estimateDepth(
        context: Context,
        bitmap: Bitmap,
        mediaId: Long,
    ): DepthResult? {
        val started = SystemClock.elapsedRealtime()
        return try {
            val srcW = bitmap.width
            val srcH = bitmap.height
            if (srcW <= 0 || srcH <= 0) return null
            val pixels = IntArray(srcW * srcH)
            bitmap.getPixels(pixels, 0, srcW, 0, 0, srcW, srcH)
            val (dstW, dstH) = resolveInputSize(srcW, srcH)
            val input = preprocess(pixels, srcW, srcH, dstW, dstH)

            val box = runWithManagedSession(context, input, dstW, dstH) ?: return null
            val raw = box.data ?: return null
            // 关键：归一化必须用**输出图自己的**宽高。旧实现固定用输入尺寸（dstW/dstH），
            // 一旦 DPT 头输出与输入不一致，整张深度图就会错行 → 退化成一片平值 → 只剩放大。
            val outW = box.width
            val outH = box.height
            if (raw.any { !it.isFinite() }) {
                AppLogger.w(TAG, "depth output contained non-finite values; sanitizing")
            }

            val normalized = normalizeDepth(raw, outW, outH)
            // 双边滤波 + 羽化：抹平前景轮廓的硬阶跃，但保留轮廓两侧的深度差。
            val smoothed = smoothDepthForParallax(normalized, outW, outH)

            val png = encodeGrayPng(smoothed, outW, outH)
            val file = depthCacheFile(context, mediaId)
            try {
                file.outputStream().use { it.write(png) }
                file.setLastModified(System.currentTimeMillis())
            } catch (e: Exception) {
                AppLogger.depth("estimateDepth", "cache write failed: ${e.message}", e)
            }
            enforceCacheBudget(context)

            val elapsed = SystemClock.elapsedRealtime() - started
            val st = stats(smoothed, outW, outH)
            AppLogger.depth(
                "estimateDepth",
                "mediaId=$mediaId ${outW}x$outH elapsed=${elapsed}ms " +
                    "min=${st.min} max=${st.max} mean=${st.mean.toInt()} std=${st.stdDev.toInt()}",
            )
            if (st.stdDev < FLAT_DEPTH_STD_DEV) {
                // 平值深度 = 没有立体感（着色器只能做整体位移）。宁可留痕也不要静默。
                AppLogger.w(
                    TAG,
                    "深度图近乎平值 std=${st.stdDev}（阈值 $FLAT_DEPTH_STD_DEV），3D 立体感会明显偏弱",
                )
            }
            DepthResult(
                width = outW,
                height = outH,
                grayBytes = smoothed,
                pngBytes = png,
                elapsedMs = elapsed,
            )
        } catch (e: Exception) {
            AppLogger.depth("estimateDepth", "failed: ${e.message}", e)
            null
        }
    }

    private fun runWithManagedSession(
        context: Context,
        input: FloatArray,
        dstW: Int,
        dstH: Int,
    ): InferenceBox? {
        for (attempt in 0..1) {
            val managed = obtainManagedSession(context) ?: return null
            val box = managed.useSession { session, inputName ->
                runInference(session, inputName, input, dstW, dstH)
            }
            if (box != null) {
                synchronized(stateLock) {
                    holder.lastUsedAt = SystemClock.elapsedRealtime()
                    scheduleIdleReleaseLocked()
                }
                return box
            }
        }
        return null
    }

    private fun mapAssetBuffer(context: Context): ByteBuffer? = runCatching {
        context.assets.openFd(MODEL_ASSET_PATH).use { afd ->
            val len = afd.declaredLength
            if (len <= 0L) return@use null
            afd.createInputStream().use { fis ->
                fis.channel.map(FileChannel.MapMode.READ_ONLY, afd.startOffset, len)
            }
        }
    }.getOrNull()

    private fun obtainManagedSession(context: Context): ManagedOrtSession? {
        synchronized(stateLock) {
            holder.session?.takeIf { it.isActive }?.let { active ->
                holder.lastUsedAt = SystemClock.elapsedRealtime()
                holder.releaseTask?.cancel(false)
                holder.releaseTask = null
                return active
            }
        }
        synchronized(initLock) {
            synchronized(stateLock) {
                holder.session?.takeIf { it.isActive }?.let { active ->
                    holder.lastUsedAt = SystemClock.elapsedRealtime()
                    holder.releaseTask?.cancel(false)
                    holder.releaseTask = null
                    return active
                }
            }
            return try {
                val env = OrtEnvironment.getEnvironment()
                val opts = OrtSession.SessionOptions().apply {
                    setIntraOpNumThreads(2)
                    setInterOpNumThreads(1)
                    setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL)
                    setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                    setMemoryPatternOptimization(true)
                    runCatching { addConfigEntry("session.intra_op.allow_spinning", "0") }
                }
                val mapped = mapAssetBuffer(context)
                val session = try {
                    if (mapped != null) {
                        executor.execute {
                            runCatching {
                                File(File(context.cacheDir, "ort_models"), "depth_anything_v2_small_q8.onnx").delete()
                            }
                        }
                        env.createSession(mapped.duplicate(), opts)
                    } else {
                        val modelFile = copyAssetToCache(context)
                        env.createSession(modelFile.absolutePath, opts)
                    }
                } finally {
                    opts.close()
                }
                val inputName = session.inputNames.firstOrNull() ?: "pixel_values"
                val managed = ManagedOrtSession(session, mapped, inputName)
                val stale = synchronized(stateLock) {
                    val prev = holder.session
                    holder.session = managed
                    holder.lastUsedAt = SystemClock.elapsedRealtime()
                    scheduleIdleReleaseLocked()
                    prev
                }
                if (stale != null && stale !== managed) {
                    executor.execute { stale.requestClose() }
                }
                AppLogger.depth("obtainSession", "session ready (mmap=${mapped != null})")
                managed
            } catch (e: Exception) {
                AppLogger.depth("obtainSession", "failed: ${e.message}", e)
                null
            }
        }
    }

    private fun copyAssetToCache(context: Context): File {
        val dir = File(context.cacheDir, "ort_models").apply { if (!exists()) mkdirs() }
        val out = File(dir, "depth_anything_v2_small_q8.onnx")
        if (!out.exists() || out.length() <= 0L) {
            context.assets.open(MODEL_ASSET_PATH).use { input ->
                out.outputStream().use { input.copyTo(it) }
            }
        }
        return out
    }

    private fun scheduleIdleReleaseLocked() {
        holder.releaseTask?.cancel(false)
        holder.releaseTask = executor.schedule({
            val toClose = synchronized(stateLock) {
                val idle = SystemClock.elapsedRealtime() - holder.lastUsedAt
                if (idle >= IDLE_RELEASE_MS) {
                    val cur = holder.session
                    holder.session = null
                    holder.releaseTask = null
                    cur
                } else {
                    null
                }
            }
            if (toClose != null) {
                toClose.requestClose()
                AppLogger.depth("releaseSession", "released")
            }
        }, IDLE_RELEASE_MS, TimeUnit.MILLISECONDS)
    }

    /** 主动非阻塞安全释放（onTrimMemory / 设置页清理）：绝不在主线程阻塞或强关推理中会话。 */
    fun releaseSession() {
        val toClose = synchronized(stateLock) {
            holder.releaseTask?.cancel(false)
            holder.releaseTask = null
            val cur = holder.session
            holder.session = null
            cur
        } ?: return
        executor.execute {
            toClose.requestClose()
            AppLogger.depth("releaseSession", "released")
        }
    }

    private fun runInference(
        session: OrtSession,
        inputName: String,
        input: FloatArray,
        dstW: Int,
        dstH: Int,
    ): InferenceBox? {
        return try {
            val env = OrtEnvironment.getEnvironment()
            val buffer: FloatBuffer = FloatBuffer.wrap(input)
            OnnxTensor.createTensor(env, buffer, longArrayOf(1, 3, dstH.toLong(), dstW.toLong())).use { tensor ->
                session.run(mapOf(inputName to tensor)).use { result ->
                    val out = result.get(0) as? OnnxTensor ?: return null
                    val buf = out.floatBuffer
                    buf.rewind()
                    val flat = FloatArray(buf.remaining())
                    buf.get(flat)
                    // 输出形状 [1, H', W']，H'/W' 可能略小于输入（14 的倍数对齐）
                    val dims = out.info.shape
                    val oh = if (dims.size >= 3) dims[dims.size - 2].toInt() else dstH
                    val ow = if (dims.size >= 3) dims[dims.size - 1].toInt() else dstW
                    if (flat.size < oh * ow) {
                        AppLogger.depth("runInference", "unexpected output size ${flat.size} < ${oh * ow}")
                        return null
                    }
                    InferenceBox(flat.copyOf(oh * ow), ow, oh)
                }
            }
        } catch (e: Exception) {
            AppLogger.depth("runInference", "failed: ${e.message}", e)
            null
        }
    }

    /**
     * 编码单通道灰度 PNG（8-bit，color type 0）。
     * 不依赖任何 Android 图形 API，保证在单元测试里也能跑。
     */
    fun encodeGrayPng(gray: ByteArray, width: Int, height: Int): ByteArray {
        require(gray.size >= width * height) { "gray 长度不足" }
        val raw = ByteArray(height * (width + 1))
        var p = 0
        for (y in 0 until height) {
            raw[p++] = 0 // filter type 0 (None)
            System.arraycopy(gray, y * width, raw, p, width)
            p += width
        }
        val idat = deflate(raw)

        val out = java.io.ByteArrayOutputStream()
        out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        val ihdr = java.io.ByteArrayOutputStream()
        writeInt(ihdr, width)
        writeInt(ihdr, height)
        ihdr.write(8) // bit depth
        ihdr.write(0) // color type: grayscale
        ihdr.write(0) // compression
        ihdr.write(0) // filter
        ihdr.write(0) // interlace
        writeChunk(out, "IHDR", ihdr.toByteArray())
        writeChunk(out, "IDAT", idat)
        writeChunk(out, "IEND", ByteArray(0))
        return out.toByteArray()
    }

    private fun writeInt(s: java.io.ByteArrayOutputStream, v: Int) {
        s.write((v ushr 24) and 0xFF)
        s.write((v ushr 16) and 0xFF)
        s.write((v ushr 8) and 0xFF)
        s.write(v and 0xFF)
    }

    private fun writeChunk(out: java.io.ByteArrayOutputStream, type: String, data: ByteArray) {
        writeInt(out, data.size)
        val typeBytes = type.toByteArray(Charsets.US_ASCII)
        out.write(typeBytes)
        out.write(data)
        val crc = crc32(typeBytes, data)
        writeInt(out, crc)
    }

    private fun crc32(typeBytes: ByteArray, data: ByteArray): Int {
        var crc = 0xFFFFFFFFL.toInt()
        val all = typeBytes + data
        for (b in all) {
            crc = crc xor (b.toInt() and 0xFF)
            repeat(8) {
                crc = if (crc and 1 != 0) (crc ushr 1) xor 0xEDB88320.toInt() else crc ushr 1
            }
        }
        return crc xor 0xFFFFFFFF.toInt()
    }

    private fun deflate(data: ByteArray): ByteArray {
        val bos = java.io.ByteArrayOutputStream()
        val deflater = java.util.zip.Deflater(6)
        try {
            deflater.setInput(data)
            deflater.finish()
            val buf = ByteArray(16 * 1024)
            while (!deflater.finished()) {
                val n = deflater.deflate(buf)
                if (n <= 0) break
                bos.write(buf, 0, n)
            }
        } finally {
            deflater.end()
        }
        return bos.toByteArray()
    }
}

/** 深度推理结果。 */
data class DepthResult(
    val width: Int,
    val height: Int,
    /** 归一化+平滑后的单通道灰度数据（0=远，255=近）。 */
    val grayBytes: ByteArray,
    /** 编码好的单通道 PNG（便于落盘与复用）。 */
    val pngBytes: ByteArray,
    val elapsedMs: Long,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is DepthResult) return false
        return width == other.width && height == other.height &&
            grayBytes.contentEquals(other.grayBytes) && elapsedMs == other.elapsedMs
    }

    override fun hashCode(): Int {
        var result = width
        result = 31 * result + height
        result = 31 * result + grayBytes.contentHashCode()
        result = 31 * result + elapsedMs.hashCode()
        return result
    }
}
