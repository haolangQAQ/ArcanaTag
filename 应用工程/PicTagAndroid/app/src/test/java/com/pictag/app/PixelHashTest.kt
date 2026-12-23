package com.pictag.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import com.pictag.app.data.PixelHash
import com.pictag.app.data.PixelHashError
import com.pictag.app.data.PixelHashStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * 精确像素哈希（矩阵 T11 / T12）。
 *
 * 只验证**规范化口径**，不验证有损压缩后仍相同（那是不成立的承诺）：
 * - 像素与尺寸完全一致 → 同哈希；
 * - 尺寸或 alpha 变化 → 不同哈希（哈希输入含宽高，不存在"跨尺寸碰撞"）；
 * - 无损重保存 → 同哈希；
 * - 动图 / 损坏 / 不可读 → 显式不支持或失败，绝不产出看似有效的哈希。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PixelHashTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun png(name: String, width: Int, height: Int, fill: Int): File {
        // 用像素数组构造，确保 alpha 通道被保留（Robolectric 下 createBitmap+setHasAlpha 不可靠）。
        val pixels = IntArray(width * height) { fill }
        val bitmap = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
        val file = File(context.cacheDir, name)
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        return file
    }

    private fun jpeg(name: String, width: Int, height: Int, fill: Int): File {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(fill)
        val file = File(context.cacheDir, name)
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 100, it) }
        bitmap.recycle()
        return file
    }

    private fun okHash(file: File): String {
        val result = PixelHash.compute(file)
        assertTrue("应得到有效哈希，实际 $result", result is PixelHash.Result.Ok)
        return (result as PixelHash.Result.Ok).hash
    }

    @Test
    fun identicalPixelsShareHashRegardlessOfFileName() {
        val a = png("ph_a.png", 24, 16, Color.RED)
        val b = png("ph_b_renamed.png", 24, 16, Color.RED)
        val okA = PixelHash.compute(a) as PixelHash.Result.Ok
        val okB = PixelHash.compute(b) as PixelHash.Result.Ok
        assertEquals("同像素不同文件名必须同哈希", okA.hash, okB.hash)
        assertEquals(24, okA.width)
        assertEquals(16, okA.height)
    }

    @Test
    fun dimensionsParticipateInHash() {
        val square = png("ph_24x24.png", 24, 24, Color.RED)
        val wide = png("ph_24x25.png", 24, 25, Color.RED)
        assertNotEquals("宽高进入哈希输入，不同尺寸不得碰撞", okHash(square), okHash(wide))
    }

    @Test
    fun bandEncodingMatchesExistingBigEndianHashFormat() {
        val width = 64
        val height = 2100
        val file = png("ph_compatibility.png", width, height, Color.RED)
        val bytes = java.nio.ByteBuffer.allocate((4 + width * height) * 4)
        bytes.putInt(PixelHash.ALGORITHM_ID)
        bytes.putInt(PixelHash.VERSION)
        bytes.putInt(width)
        bytes.putInt(height)
        // Compare against pixels from the same region decoder used by earlier releases.
        // Robolectric does not always return the source ARGB values for decoded PNGs.
        val decoder = file.inputStream().use { android.graphics.BitmapRegionDecoder.newInstance(it, false) }!!
        try {
            for (y in 0 until height step 2048) {
                val bottom = minOf(y + 2048, height)
                val band = decoder.decodeRegion(android.graphics.Rect(0, y, width, bottom),
                    android.graphics.BitmapFactory.Options().apply {
                        inPreferredConfig = Bitmap.Config.ARGB_8888
                    },
                )!!
                val pixels = IntArray(width * (bottom - y))
                band.getPixels(pixels, 0, width, 0, 0, width, bottom - y)
                band.recycle()
                for (pixel in pixels) bytes.putInt(pixel)
            }
        } finally {
            decoder.recycle()
        }
        val expected = java.security.MessageDigest.getInstance("SHA-256").digest(bytes.array())
            .joinToString("") { "%02x".format(it) }
        assertEquals(expected, okHash(file))
    }

    /**
     * alpha 参与哈希（哈希字节为 A,R,G,B）只能在真机/仪器测试验证：
     * Robolectric 的 `BitmapRegionDecoder.decodeRegion` 会把 alpha 丢成 0xFF
     * （已实测：`BitmapFactory.decodeFile` 保留 0x80，`decodeRegion` 丢成 0xFF）。
     * 这里固定住可验证的前置条件——透明与不透明源文件本身不同，避免误以为同图。
     */
    @Test
    fun translucentSourceDiffersFromOpaqueSource() {
        val opaque = png("ph_alpha_ff.png", 8, 8, 0xFFFF0000.toInt())
        val translucent = png("ph_alpha_80.png", 8, 8, 0x80FF0000.toInt())
        assertFalse(
            "透明与不透明源文件必须不同（否则测试前提失效）",
            opaque.readBytes().contentEquals(translucent.readBytes()),
        )
    }

    @Test
    fun losslessReencodeKeepsHash() {
        val source = png("ph_lossless_src.png", 20, 12, 0xFF3366CC.toInt())
        val decoded = android.graphics.BitmapFactory.decodeFile(source.absolutePath)
        val copy = File(context.cacheDir, "ph_lossless_copy.png")
        copy.outputStream().use { decoded.compress(Bitmap.CompressFormat.PNG, 100, it) }
        decoded.recycle()
        assertEquals("无损重保存必须得到相同像素哈希", okHash(source), okHash(copy))
    }

    @Test
    fun animatedGifIsUnsupportedNotHashed() {
        val gif = File(context.cacheDir, "ph_anim.gif").apply {
            writeBytes(
                byteArrayOf(
                    0x47, 0x49, 0x46, 0x38, 0x39, 0x61,
                    0x01, 0x00, 0x01, 0x00, 0x80.toByte(), 0x00, 0x00,
                    0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0x00, 0x00, 0x00,
                    0x21, 0xF9.toByte(), 0x04, 0x00, 0x0A, 0x00, 0x00, 0x00,
                    0x2C, 0x00, 0x00, 0x00, 0x00, 0x01, 0x00, 0x01, 0x00, 0x00,
                    0x02, 0x02, 0x44, 0x01, 0x00,
                    0x21, 0xF9.toByte(), 0x04, 0x00, 0x0A, 0x00, 0x00, 0x00,
                    0x2C, 0x00, 0x00, 0x00, 0x00, 0x01, 0x00, 0x01, 0x00, 0x00,
                    0x02, 0x02, 0x4C, 0x01, 0x00,
                    0x3B,
                ),
            )
        }
        val result = PixelHash.compute(gif)
        assertTrue("动图首帧不能代表整图，必须标记不支持", result is PixelHash.Result.Unsupported)
        assertEquals(PixelHashError.ANIMATED, (result as PixelHash.Result.Unsupported).error)
    }

    @Test
    fun corruptAndMissingFilesFailExplicitly() {
        val corrupt = File(context.cacheDir, "ph_corrupt.png").apply {
            writeBytes(ByteArray(64) { 0x7F })
        }
        val corruptResult = PixelHash.compute(corrupt)
        assertTrue("损坏文件必须失败而不是产出哈希", corruptResult is PixelHash.Result.Failed)
        assertEquals(PixelHashError.DECODE_FAILED, (corruptResult as PixelHash.Result.Failed).error)

        val missing = File(context.cacheDir, "ph_missing.png")
        missing.delete()
        val missingResult = PixelHash.compute(missing)
        assertEquals(
            PixelHashError.UNREADABLE,
            (missingResult as PixelHash.Result.Failed).error,
        )
    }

    @Test
    fun exifOrientationChangesNormalizedHash() {
        // 两份完全相同的 JPEG 字节，只有 EXIF 方向不同：解码像素一致，规范化后必须不同。
        val normal = jpeg("ph_exif_normal.jpg", 32, 16, 0xFF00FF00.toInt())
        val rotated = File(context.cacheDir, "ph_exif_rotated.jpg")
        rotated.writeBytes(normal.readBytes())
        val exif = android.media.ExifInterface(rotated.absolutePath)
        exif.setAttribute(android.media.ExifInterface.TAG_ORIENTATION, "6")
        exif.saveAttributes()

        assertNotEquals(
            "EXIF 方向必须参与规范化",
            okHash(normal),
            okHash(rotated),
        )
    }

    @Test
    fun algorithmIdentityIsVersioned() {
        assertEquals(1, PixelHash.ALGORITHM_ID)
        assertEquals(1, PixelHash.VERSION)
        assertTrue(PixelHashStatus.isTerminal(PixelHashStatus.DONE))
        assertTrue(PixelHashStatus.isTerminal(PixelHashStatus.UNSUPPORTED))
        assertTrue(PixelHashStatus.isTerminal(PixelHashStatus.FAILED))
        assertTrue(!PixelHashStatus.isTerminal(PixelHashStatus.PENDING))
        assertTrue(!PixelHashStatus.isTerminal(PixelHashStatus.RUNNING))
        assertEquals(0L, PixelHash.sourceVersionOf(null))
        assertEquals(
            "同一 contentHash 必须得到同一 sourceVersion",
            PixelHash.sourceVersionOf("a".repeat(64)),
            PixelHash.sourceVersionOf("a".repeat(64)),
        )
        assertNotEquals(
            PixelHash.sourceVersionOf("a".repeat(64)),
            PixelHash.sourceVersionOf("b".repeat(64)),
        )
    }
}
