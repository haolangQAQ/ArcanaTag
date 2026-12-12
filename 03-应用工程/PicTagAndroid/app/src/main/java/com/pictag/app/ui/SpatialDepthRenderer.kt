package com.pictag.app.ui

import android.graphics.Bitmap
import android.os.Build
import androidx.compose.runtime.Immutable
import com.pictag.app.AppLogger

/**
 * 3D 空间渲染的几何计算。
 *
 * 画布像素坐标 ↔ 位图像素坐标的换算与 `ContentScale.Fit` 的居中留白完全同式，
 * 译文层与 3D 网格共用这一份（纯函数，可单测）。
 */
object SpatialGeometry {

    data class FitRect(
        val left: Float,
        val top: Float,
        val width: Float,
        val height: Float,
    ) {
        val right: Float get() = left + width
        val bottom: Float get() = top + height
        val centerX: Float get() = left + width / 2f
        val centerY: Float get() = top + height / 2f
    }

    /** 复刻 Compose `ContentScale.Fit`：等比缩放并居中。尺寸非法时退回画布全幅。 */
    fun fitRect(canvasW: Float, canvasH: Float, imageW: Int, imageH: Int): FitRect {
        if (canvasW <= 0f || canvasH <= 0f || imageW <= 0 || imageH <= 0) {
            return FitRect(0f, 0f, canvasW.coerceAtLeast(1f), canvasH.coerceAtLeast(1f))
        }
        val scale = minOf(canvasW / imageW, canvasH / imageH)
        val w = imageW * scale
        val h = imageH * scale
        return FitRect((canvasW - w) / 2f, (canvasH - h) / 2f, w, h)
    }

    /**
     * 画布像素坐标 → 位图像素坐标（0..bitmapW）。
     */
    fun canvasToBitmapPixel(
        x: Float,
        y: Float,
        rect: FitRect,
        bitmapW: Int,
        bitmapH: Int,
    ): Pair<Float, Float> {
        val u = (x - rect.left) / rect.width.coerceAtLeast(1e-3f)
        val v = (y - rect.top) / rect.height.coerceAtLeast(1e-3f)
        return (u * bitmapW) to (v * bitmapH)
    }

    /** 判断画布坐标是否落在图像可见区域内（留白区不采样）。 */
    fun isInsideRect(x: Float, y: Float, rect: FitRect): Boolean =
        x >= rect.left && x <= rect.right && y >= rect.top && y <= rect.bottom
}

/**
 * 3D 网格渲染参数。
 *
 * 与旧版（单步 UV 偏移）的区别：不再有「视差像素量」这种二维位移参数，
 * 位移完全由**深度 + 透视相机轨道角**在 3D 空间里自然产生。
 */
@Immutable
data class SpatialRenderConfig(
    /** 归一化水平倾斜 [-1, 1]（陀螺仪 + 手指拖动叠加）。 */
    val tiltX: Float = 0f,
    /** 归一化垂直倾斜 [-1, 1]。 */
    val tiltY: Float = 0f,
    /**
     * 边缘安全缩放：刚好盖住透视收缩，不露黑边。
     *
     * 1.08 是「深度隆起 ±0.06 + 6° 轨道」下的最小值，再小就会在画面边缘看到底色。
     */
    val edgeZoom: Float = SpatialMeshProjection.EDGE_ZOOM,
    /** 深度隆起幅度（世界单位，画面高度 = 1.0）。 */
    val depthScale: Float = SpatialMeshProjection.DEPTH_SCALE,
)

/** 深度字节（单通道）→ ARGB_8888 位图。 */
fun depthBytesToBitmap(gray: ByteArray, width: Int, height: Int): Bitmap {
    val pixels = IntArray(width * height)
    for (i in pixels.indices) {
        val v = gray[i].toInt() and 0xFF
        pixels[i] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
    }
    return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
}

/** PNG 字节 → 软件 ARGB_8888 深度位图。 */
fun decodeGrayPngToBitmap(bytes: ByteArray): Bitmap? = try {
    android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
} catch (e: Exception) {
    AppLogger.e("Spatial3D", "深度图解码失败", e)
    null
}

/**
 * 硬件位图 → 软件 ARGB_8888。
 *
 * `GLUtils.texImage2D` 不接受 `Bitmap.Config.HARDWARE`：传入后会渲染空白（黑屏）。
 * Compose 某些路径（ImageDecoder / 共享纹理）会给出硬件位图，必须在这里挡住。
 */
fun Bitmap.ensureSoftwareBitmap(): Bitmap {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return this
    if (config != Bitmap.Config.HARDWARE) return this
    return try {
        copy(Bitmap.Config.ARGB_8888, false)
    } catch (e: Exception) {
        AppLogger.e("Spatial3D", "硬件位图转软件位图失败", e)
        this
    }
}
