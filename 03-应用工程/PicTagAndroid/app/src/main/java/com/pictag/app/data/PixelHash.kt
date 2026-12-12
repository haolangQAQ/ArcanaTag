package com.pictag.app.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.media.ExifInterface
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale

/**
 * 像素哈希状态（写入 `media.pixelHashStatus`）。
 *
 * 只有 [DONE] 的哈希可以参与「精确像素重复组」；其余状态必须显式展示原因，
 * 绝不允许用缩略图哈希或旧内容哈希冒充精确结果。
 */
object PixelHashStatus {
    const val PENDING = 0
    const val RUNNING = 1
    const val DONE = 2
    const val UNSUPPORTED = 3
    const val FAILED = 4

    fun isTerminal(status: Int): Boolean = status == DONE || status == UNSUPPORTED || status == FAILED

    fun label(status: Int): String = when (status) {
        PENDING -> "待计算"
        RUNNING -> "计算中"
        DONE -> "已计算"
        UNSUPPORTED -> "不支持"
        FAILED -> "失败"
        else -> "未知"
    }
}

/** 像素哈希失败/不支持的原因分类（写入 `media.pixelHashError`）。 */
object PixelHashError {
    const val NONE = 0
    const val ANIMATED = 1
    const val VIDEO = 2
    const val UNREADABLE = 3
    const val DECODE_FAILED = 4
    const val OUT_OF_MEMORY = 5
    const val SOURCE_CHANGED = 6
    const val INTERRUPTED = 7

    fun label(code: Int): String = when (code) {
        NONE -> "无"
        ANIMATED -> "动图首帧不能代表整图"
        VIDEO -> "视频抽帧不能代表完整视频"
        UNREADABLE -> "源文件不可读或外链失权"
        DECODE_FAILED -> "解码失败或文件损坏"
        OUT_OF_MEMORY -> "内存不足"
        SOURCE_CHANGED -> "计算期间源内容发生变化"
        INTERRUPTED -> "计算被中断"
        else -> "未知"
    }
}

/**
 * 全分辨率规范化像素哈希（WP3 6.2）。
 *
 * 规范固定且可测试：
 * 1. 读取解密后的原始内容，调用方负责先核对 `contentHash`；
 * 2. 按 EXIF 方向统一旋转/镜像后再哈希；
 * 3. 像素统一为 `ARGB_8888`，字节顺序 A,R,G,B（不合成、不抖动、不做色彩管理）；
 * 4. 哈希输入 = `ALGORITHM_ID + VERSION + 输出宽 + 输出高 + 全部全分辨率像素`；
 * 5. 覆盖全部像素，**不缩放、不使用缩略图**；大图按行带解码，内存有界；
 * 6. 动图/视频不参与（首帧/抽帧不能代表完整内容），标记「不支持」；
 * 7. 损坏、失权、读取中断、OOM 一律标记失败，绝不写入一个看似有效的哈希。
 *
 * 注意：有损重压缩（不同 JPG/WebP 质量）会改变解码像素，不保证得到相同哈希；
 * 只有「无损重封装」「仅元数据变化」等解码像素完全一致的情况才应相同。
 */
object PixelHash {
    /** 算法标识：SHA-256 over normalized ARGB rows。 */
    const val ALGORITHM_ID = 1

    /** 规范化版本；版本变化必须重算，禁止跨版本比较。 */
    const val VERSION = 1

    /** 单个行带的目标内存上限（像素字节）。 */
    private const val BAND_BUDGET_BYTES = 8 * 1024 * 1024

    /** 行带最大高度，避免窄图一次吃掉过多行。 */
    private const val MAX_BAND_ROWS = 512

    sealed class Result {
        data class Ok(val hash: String, val width: Int, val height: Int) : Result()
        data class Unsupported(val error: Int) : Result()
        data class Failed(val error: Int) : Result()
    }

    /** 计算本地文件（已解密）的像素哈希。 */
    fun compute(file: File): Result {
        if (!file.exists() || !file.canRead()) {
            return Result.Failed(PixelHashError.UNREADABLE)
        }
        val gif = runCatching { GifHeaderParser.inspect(file) }.getOrNull()
        if (gif != null && gif.isGif && gif.frameCount > 1) {
            return Result.Unsupported(PixelHashError.ANIMATED)
        }
        val orientation = runCatching {
            ExifInterface(file.absolutePath).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        return computeInternal(
            orientation = orientation,
            openStream = { FileInputStream(file) },
        )
    }

    /**
     * 计算外部链接（content:// 等）的像素哈希。
     *
     * [openStream] 每次调用都必须返回一个**新的**输入流，内部会多次打开
     * （EXIF、边界、分块解码）。
     */
    fun computeFromStream(opener: () -> InputStream?): Result {
        val first = runCatching { opener() }.getOrNull()
            ?: return Result.Failed(PixelHashError.UNREADABLE)
        val gif = runCatching { first.use { GifHeaderParser.inspectStream(it) } }.getOrNull()
        if (gif != null && gif.isGif && gif.frameCount > 1) {
            return Result.Unsupported(PixelHashError.ANIMATED)
        }
        val orientation = runCatching {
            opener()?.use { ExifInterface(it) }?.getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            ) ?: ExifInterface.ORIENTATION_NORMAL
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        return computeInternal(orientation = orientation, openStream = opener)
    }

    private fun computeInternal(
        orientation: Int,
        openStream: () -> InputStream?,
    ): Result {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val opened = runCatching { openStream() }.getOrNull()
            ?: return Result.Failed(PixelHashError.UNREADABLE)
        runCatching { opened.use { BitmapFactory.decodeStream(it, null, bounds) } }
        val srcWidth = bounds.outWidth
        val srcHeight = bounds.outHeight
        if (srcWidth <= 0 || srcHeight <= 0) {
            return Result.Failed(PixelHashError.DECODE_FAILED)
        }

        val decoder = runCatching {
            openStream()?.use { BitmapRegionDecoder.newInstance(it, false) }
        }.getOrNull() ?: return Result.Failed(PixelHashError.DECODE_FAILED)

        return try {
            hashDecoded(decoder, srcWidth, srcHeight, orientation)
        } catch (e: OutOfMemoryError) {
            Result.Failed(PixelHashError.OUT_OF_MEMORY)
        } catch (e: InterruptedException) {
            Result.Failed(PixelHashError.INTERRUPTED)
        } catch (e: Exception) {
            Result.Failed(PixelHashError.DECODE_FAILED)
        } finally {
            runCatching { decoder.recycle() }
        }
    }

    private fun hashDecoded(
        decoder: BitmapRegionDecoder,
        srcWidth: Int,
        srcHeight: Int,
        orientation: Int,
    ): Result {
        val swapped = orientation == ExifInterface.ORIENTATION_ROTATE_90 ||
            orientation == ExifInterface.ORIENTATION_ROTATE_270 ||
            orientation == ExifInterface.ORIENTATION_TRANSPOSE ||
            orientation == ExifInterface.ORIENTATION_TRANSVERSE
        val outWidth = if (swapped) srcHeight else srcWidth
        val outHeight = if (swapped) srcWidth else srcHeight
        if (outWidth <= 0 || outHeight <= 0) {
            return Result.Failed(PixelHashError.DECODE_FAILED)
        }

        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(intBytes(ALGORITHM_ID))
        digest.update(intBytes(VERSION))
        digest.update(intBytes(outWidth))
        digest.update(intBytes(outHeight))

        // 行带高度按源图宽度控制内存：band 字节 ≈ bandRows * 宽度 * 4。
        val bytesPerRow = maxOf(srcWidth, srcHeight).toLong() * 4L
        val bandRows = (BAND_BUDGET_BYTES / bytesPerRow.coerceAtLeast(4L))
            .toInt()
            .coerceIn(1, MAX_BAND_ROWS)

        var y = 0
        while (y < outHeight) {
            if (Thread.currentThread().isInterrupted) {
                return Result.Failed(PixelHashError.INTERRUPTED)
            }
            val rows = minOf(bandRows, outHeight - y)
            val band = when (orientation) {
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL,
                ExifInterface.ORIENTATION_ROTATE_180,
                ExifInterface.ORIENTATION_FLIP_VERTICAL,
                -> decodeHorizontalBand(decoder, srcWidth, srcHeight, orientation, y, rows)
                ExifInterface.ORIENTATION_TRANSPOSE,
                ExifInterface.ORIENTATION_ROTATE_90,
                ExifInterface.ORIENTATION_TRANSVERSE,
                ExifInterface.ORIENTATION_ROTATE_270,
                -> decodeVerticalBand(decoder, srcWidth, srcHeight, orientation, y, rows)
                else -> decodeHorizontalBand(decoder, srcWidth, srcHeight, orientation, y, rows)
            } ?: return Result.Failed(PixelHashError.DECODE_FAILED)

            val buffer = ByteArray(outWidth * 4)
            for (row in 0 until rows) {
                var idx = 0
                val pixels = band[row]
                for (x in 0 until outWidth) {
                    val px = pixels[x]
                    buffer[idx++] = ((px ushr 24) and 0xFF).toByte()
                    buffer[idx++] = ((px ushr 16) and 0xFF).toByte()
                    buffer[idx++] = ((px ushr 8) and 0xFF).toByte()
                    buffer[idx++] = (px and 0xFF).toByte()
                }
                digest.update(buffer)
            }
            y += rows
        }
        val hash = digest.digest().joinToString("") { "%02x".format(Locale.US, it) }
        return Result.Ok(hash = hash, width = outWidth, height = outHeight)
    }

    /**
     * 方向 1/2/3/4：输出行与源行一一对应，按行带解码。
     * 返回的行数组已按输出顺序（自上而下）排列，且已应用 x 方向映射。
     */
    private fun decodeHorizontalBand(
        decoder: BitmapRegionDecoder,
        srcWidth: Int,
        srcHeight: Int,
        orientation: Int,
        outRowStart: Int,
        rows: Int,
    ): Array<IntArray>? {
        val reverseRows = orientation == ExifInterface.ORIENTATION_ROTATE_180 ||
            orientation == ExifInterface.ORIENTATION_FLIP_VERTICAL
        val reverseCols = orientation == ExifInterface.ORIENTATION_FLIP_HORIZONTAL ||
            orientation == ExifInterface.ORIENTATION_ROTATE_180

        val srcStart = if (reverseRows) srcHeight - outRowStart - rows else outRowStart
        val rect = Rect(0, srcStart.coerceAtLeast(0), srcWidth, (srcStart + rows).coerceAtMost(srcHeight))
        if (rect.isEmpty) return null
        val bitmap = runCatching {
            decoder.decodeRegion(rect, BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inSampleSize = 1
            })
        }.getOrNull() ?: return null

        return try {
            val h = bitmap.height
            val w = bitmap.width
            if (w != srcWidth || h != rows) return null
            val raw = IntArray(w * h)
            bitmap.getPixels(raw, 0, w, 0, 0, w, h)
            Array(rows) { outRow ->
                val srcRow = if (reverseRows) h - 1 - outRow else outRow
                val base = srcRow * w
                IntArray(w) { x ->
                    raw[base + if (reverseCols) w - 1 - x else x]
                }
            }
        } finally {
            runCatching { bitmap.recycle() }
        }
    }

    /**
     * 方向 5/6/7/8：输出行对应源列，按「源列带」解码后再转置。
     */
    private fun decodeVerticalBand(
        decoder: BitmapRegionDecoder,
        srcWidth: Int,
        srcHeight: Int,
        orientation: Int,
        outRowStart: Int,
        rows: Int,
    ): Array<IntArray>? {
        // 输出行 → 源列：6/5 为 sx = y；8/7 为 sx = srcWidth-1-y。
        val reverseCols = orientation == ExifInterface.ORIENTATION_ROTATE_270 ||
            orientation == ExifInterface.ORIENTATION_TRANSVERSE
        val srcStart = if (reverseCols) srcWidth - outRowStart - rows else outRowStart
        val rect = Rect(srcStart.coerceAtLeast(0), 0, (srcStart + rows).coerceAtMost(srcWidth), srcHeight)
        if (rect.isEmpty) return null
        val bitmap = runCatching {
            decoder.decodeRegion(rect, BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inSampleSize = 1
            })
        }.getOrNull() ?: return null

        return try {
            val w = bitmap.width
            val h = bitmap.height
            if (h != srcHeight || w != rows) return null
            val raw = IntArray(w * h)
            bitmap.getPixels(raw, 0, w, 0, 0, w, h)
            // 输出宽 = srcHeight；输出行 outRow 的第 x 列取源像素。
            val reverseRows = orientation == ExifInterface.ORIENTATION_ROTATE_90 ||
                orientation == ExifInterface.ORIENTATION_TRANSVERSE
            Array(rows) { outRow ->
                val srcCol = if (reverseCols) w - 1 - outRow else outRow
                IntArray(srcHeight) { x ->
                    val srcRow = if (reverseRows) srcHeight - 1 - x else x
                    raw[srcRow * w + srcCol]
                }
            }
        } finally {
            runCatching { bitmap.recycle() }
        }
    }

    private fun intBytes(value: Int): ByteArray = byteArrayOf(
        ((value ushr 24) and 0xFF).toByte(),
        ((value ushr 16) and 0xFF).toByte(),
        ((value ushr 8) and 0xFF).toByte(),
        (value and 0xFF).toByte(),
    )

    /**
     * 源内容版本：用 `contentHash` 派生的 64 位标记，用来判断"哈希是否还对应当前内容"。
     *
     * 不新增列去存整个 contentHash（它可能为空/被清理），只存一个稳定的派生值：
     * 内容变了 → 派生值变 → 旧像素哈希自动失效。
     */
    fun sourceVersionOf(contentHash: String?): Long {
        if (contentHash.isNullOrBlank()) return 0L
        val hex = contentHash.trim()
        if (hex.length >= 16) {
            val head = hex.substring(0, 16)
            val parsed = runCatching { java.lang.Long.parseUnsignedLong(head, 16) }.getOrNull()
            if (parsed != null) return parsed
        }
        return runCatching {
            val digest = MessageDigest.getInstance("SHA-256").digest(hex.toByteArray())
            var value = 0L
            for (i in 0 until 8) {
                value = (value shl 8) or (digest[i].toLong() and 0xFF)
            }
            value
        }.getOrDefault(0L)
    }
}
