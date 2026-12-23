package com.pictag.app.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.media.ExifInterface
import kotlinx.coroutines.CancellationException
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
    private const val MAX_BAND_ROWS = 2048

    sealed class Result {
        data class Ok(val hash: String, val width: Int, val height: Int) : Result()
        data class Unsupported(val error: Int) : Result()
        data class Failed(val error: Int) : Result()
    }

    /** 计算本地文件（已解密）的像素哈希。 */
    fun compute(file: File, checkCancelled: () -> Unit = {}): Result {
        checkCancelled()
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
            checkCancelled = checkCancelled,
        )
    }

    /**
     * 计算外部链接（content:// 等）的像素哈希。
     *
     * [openStream] 每次调用都必须返回一个**新的**输入流，内部会多次打开
     * （EXIF、边界、分块解码）。
     */
    fun computeFromStream(checkCancelled: () -> Unit = {}, opener: () -> InputStream?): Result {
        checkCancelled()
        val first = try {
            opener() ?: return Result.Failed(PixelHashError.UNREADABLE)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return Result.Failed(PixelHashError.UNREADABLE)
        }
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
        return computeInternal(orientation = orientation, openStream = opener, checkCancelled = checkCancelled)
    }

    private fun computeInternal(
        orientation: Int,
        openStream: () -> InputStream?,
        checkCancelled: () -> Unit = {},
    ): Result {
        checkCancelled()
        val decoder = try {
            val input = openStream() ?: return Result.Failed(PixelHashError.UNREADABLE)
            input.use { BitmapRegionDecoder.newInstance(it, false) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: OutOfMemoryError) {
            return Result.Failed(PixelHashError.OUT_OF_MEMORY)
        } catch (_: Exception) {
            return Result.Failed(PixelHashError.DECODE_FAILED)
        } ?: return Result.Failed(PixelHashError.DECODE_FAILED)

        return try {
            hashDecoded(decoder, decoder.width, decoder.height, orientation, checkCancelled)
        } catch (e: CancellationException) {
            throw e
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
        checkCancelled: () -> Unit,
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

        val bandRows = (BAND_BUDGET_BYTES / (outWidth.toLong() * 4))
            .toInt()
            .coerceIn(1, MAX_BAND_ROWS)
        var raw = IntArray(outWidth * minOf(bandRows, outHeight))
        val encodedRow = ByteArray(outWidth * 4)
        val reverseY = if (swapped) {
            orientation == ExifInterface.ORIENTATION_ROTATE_270 ||
                orientation == ExifInterface.ORIENTATION_TRANSVERSE
        } else {
            orientation == ExifInterface.ORIENTATION_FLIP_VERTICAL ||
                orientation == ExifInterface.ORIENTATION_ROTATE_180
        }
        val reverseX = if (swapped) {
            orientation == ExifInterface.ORIENTATION_ROTATE_90 ||
                orientation == ExifInterface.ORIENTATION_TRANSVERSE
        } else {
            orientation == ExifInterface.ORIENTATION_FLIP_HORIZONTAL ||
                orientation == ExifInterface.ORIENTATION_ROTATE_180
        }

        var y = 0
        while (y < outHeight) {
            checkCancelled()
            if (Thread.currentThread().isInterrupted) return Result.Failed(PixelHashError.INTERRUPTED)
            val rows = minOf(bandRows, outHeight - y)
            if (raw.size != rows * outWidth) raw = IntArray(rows * outWidth)
            val start = if (reverseY) outHeight - y - rows else y
            val rect = if (swapped) Rect(start, 0, start + rows, srcHeight) else Rect(0, start, srcWidth, start + rows)
            val bitmap = decoder.decodeRegion(rect, BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inSampleSize = 1
            }) ?: return Result.Failed(PixelHashError.DECODE_FAILED)
            try {
                if (bitmap.width != rect.width() || bitmap.height != rect.height()) {
                    return Result.Failed(PixelHashError.DECODE_FAILED)
                }
                bitmap.getPixels(raw, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            } finally {
                bitmap.recycle()
            }

            for (row in 0 until rows) {
                val bandY = if (reverseY) rows - 1 - row else row
                var byteIndex = 0
                for (x in 0 until outWidth) {
                    val sourceX = if (reverseX) outWidth - 1 - x else x
                    val offset = if (swapped) sourceX * rows + bandY else bandY * outWidth + sourceX
                    val pixel = raw[offset]
                    encodedRow[byteIndex++] = (pixel ushr 24).toByte()
                    encodedRow[byteIndex++] = (pixel ushr 16).toByte()
                    encodedRow[byteIndex++] = (pixel ushr 8).toByte()
                    encodedRow[byteIndex++] = pixel.toByte()
                }
                digest.update(encodedRow)
            }
            y += rows
        }
        val hash = digest.digest().joinToString("") { "%02x".format(Locale.US, it) }
        return Result.Ok(hash = hash, width = outWidth, height = outHeight)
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
