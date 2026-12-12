package com.pictag.app.ui

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.compose.foundation.Canvas as ComposeCanvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.pictag.app.AppLogger

/**
 * 3D 空间渲染的几何计算。
 *
 * **这是修黑屏的关键**：AGSL 的 `shader.eval(coord)` 接收的是**像素坐标**，
 * 不是 `[0,1]` 归一化 UV；而原图/深度图分辨率不同，画布上还有 `ContentScale.Fit`
 * 的居中留白。必须显式把片元坐标映射到两张图各自的像素坐标，
 * 否则采样全落在图外 → 一片黑。
 *
 * 纯函数，可单测。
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
     * 与着色器里的 `rectUv() * uSize` 完全同式，单测直接钉住这个公式。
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

@Immutable
data class SpatialRenderConfig(
    /** 归一化水平视差量 [-1, 1]。 */
    val tiltX: Float = 0f,
    /** 归一化垂直视差量 [-1, 1]。 */
    val tiltY: Float = 0f,
    /**
     * 视差强度（画布像素）：深度 0 与 1 之间的**最大错位量**。
     *
     * 由调用方按显示区短边计算（短边 × 3.5%），保证不同分辨率下手感一致。
     */
    val parallaxPx: Float = 24f,
    /**
     * 安全放大系数。
     *
     * 现在靠**边缘淡出**（着色器里 `smoothstep(0, 0.08, edge)`）保证不露黑边，
     * 所以这里恒为 1（不放大）。旧版写死 1.06 会让整图被放大 6%，
     * 用户看到的「只是变大了」正是它。
     */
    val edgeZoom: Float = 1f,
)

/**
 * AGSL 着色器。
 *
 * 与上一版的关键差异（上一版采样语法非法 → 编译失败 → 黑屏）：
 * - 采样必须写 `shader.eval(coord)`，坐标是**像素**；
 * - 用 `uRect/uRectSize` 把片元坐标映射到图像显示区，再各自乘 `uImgSize/uDepthSize`
 * 得到原图/深度图的像素坐标；
 * - 循环边界用 `const int`，避免部分 OEM 驱动拒绝动态上界；
 * - 留白区直接返回透明，不再用边缘像素糊满黑边。
 */
private const val AGSL_SOURCE = """
uniform shader imageTex;
uniform shader depthTex;

uniform float2 uRect;
uniform float2 uRectSize;
uniform float2 uImgSize;
uniform float2 uDepthSize;
uniform float2 uTilt;
uniform float  uParallax;
uniform float  uEdgeZoom;

const int STEPS = 4;

float2 rectUv(float2 p) {
    return (p - uRect) / max(uRectSize, float2(1.0, 1.0));
}

half4 sampleImage(float2 p) {
    return imageTex.eval(rectUv(p) * uImgSize);
}

float sampleDepth(float2 p) {
    float2 uv = clamp(rectUv(p), float2(0.0, 0.0), float2(1.0, 1.0));
    return clamp(depthTex.eval(uv * uDepthSize).r, 0.0, 1.0);
}

half4 main(float2 fragCoord) {
    // 留白区（Fit 产生的黑边）不画内容，交给画布底色。
    float2 rawUv = rectUv(fragCoord);
    if (rawUv.x < 0.0 || rawUv.x > 1.0 || rawUv.y < 0.0 || rawUv.y > 1.0) {
        return half4(0.0, 0.0, 0.0, 0.0);
    }

    float2 center = uRect + uRectSize * 0.5;
    float2 p = center + (fragCoord - center) / max(uEdgeZoom, 1.0);

    // 原始相对视差 → 拉伸对比度。Depth Anything V2 的原始值常常挤在 0.4~0.6，
    // 不拉开的话 (depth - 0.5) 只有几个像素的差，肉眼就是"没立体感"。
    float rawDepth = sampleDepth(p);
    float depth = smoothstep(0.12, 0.88, rawDepth);

    // 边缘淡出：越靠图边位移越小，于是**完全不需要整体放大**来遮黑边
    // （旧版固定 1.06 倍放大，正是"看着像单纯放大"的直接原因）。
    float2 uv = clamp(rectUv(p), float2(0.0, 0.0), float2(1.0, 1.0));
    float edge = min(min(uv.x, uv.y), min(1.0 - uv.x, 1.0 - uv.y));
    float fade = smoothstep(0.0, 0.08, edge);

    float2 t = clamp(uTilt, float2(-1.0, -1.0), float2(1.0, 1.0));
    float2 offset = t * (uParallax * fade) * (depth - 0.5) * 2.0;
    float2 q = p + offset;

    half4 best = sampleImage(q);
    float bestDepth = rawDepth;
    float mag = length(t);
    if (mag > 0.002) {
        float2 dir = t / mag;
        // 多步视差：沿倾斜反方向探几步，只有**明显更近**的表面才覆盖，
        // 避免背景把前景轮廓啃掉（disocclusion 的最小代价近似）。
        for (int i = 1; i <= STEPS; i++) {
            float k = float(i) / float(STEPS);
            float2 probe = q - dir * (uParallax * 0.45 * k);
            float d = sampleDepth(probe);
            if (d > bestDepth + 0.06) {
                bestDepth = d;
                best = sampleImage(probe);
            }
        }
    }
    return best;
}
"""

/** 深度字节（单通道）→ ARGB_8888 位图，供 BitmapShader 采样。 */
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
 * `BitmapShader` 不接受 `Bitmap.Config.HARDWARE`：传入后会渲染空白（黑屏）。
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

class SpatialDepthRenderer private constructor(
    private val shader: RuntimeShader,
    private val paint: Paint = Paint(Paint.ANTI_ALIAS_FLAG),
) {
    private var imageShader: BitmapShader? = null
    private var depthShader: BitmapShader? = null
    private var imageBitmap: Bitmap? = null
    private var depthBitmap: Bitmap? = null

    private fun bind(image: Bitmap, depth: Bitmap) {
        if (imageBitmap !== image) {
            imageBitmap = image
            val s = BitmapShader(image, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            imageShader = s
            shader.setInputShader("imageTex", s)
        }
        if (depthBitmap !== depth) {
            depthBitmap = depth
            val s = BitmapShader(depth, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            depthShader = s
            shader.setInputShader("depthTex", s)
        }
    }

    /**
     * 绘制一帧。任何异常都返回 false，由调用方回退到原图（绝不黑屏）。
     */
    fun draw(
        canvas: Canvas,
        canvasWidth: Float,
        canvasHeight: Float,
        image: Bitmap,
        depth: Bitmap,
        config: SpatialRenderConfig,
    ): Boolean {
        return try {
            if (canvasWidth <= 0f || canvasHeight <= 0f) return false
            if (image.isRecycled || depth.isRecycled) return false
            if (image.config == Bitmap.Config.HARDWARE || depth.config == Bitmap.Config.HARDWARE) return false
            bind(image, depth)
            val rect = SpatialGeometry.fitRect(canvasWidth, canvasHeight, image.width, image.height)
            shader.setFloatUniform("uRect", rect.left, rect.top)
            shader.setFloatUniform("uRectSize", rect.width, rect.height)
            shader.setFloatUniform("uImgSize", image.width.toFloat(), image.height.toFloat())
            shader.setFloatUniform("uDepthSize", depth.width.toFloat(), depth.height.toFloat())
            shader.setFloatUniform("uTilt", config.tiltX, config.tiltY)
            shader.setFloatUniform("uParallax", config.parallaxPx)
            shader.setFloatUniform("uEdgeZoom", config.edgeZoom.coerceAtLeast(1f))
            paint.shader = shader
            canvas.drawRect(0f, 0f, canvasWidth, canvasHeight, paint)
            true
        } catch (e: Throwable) {
            // 着色器异常（驱动不支持 / uniform 名写错 / 位图被回收）→ 记日志并让调用方回退。
            AppLogger.e("Spatial3D", "AGSL 渲染失败，回退原图", e)
            false
        }
    }

    fun release() {
        imageShader = null
        depthShader = null
        imageBitmap = null
        depthBitmap = null
    }

    companion object {
        /** 多层步进层数（4~6 为佳）。 */
        const val STEPS: Int = 5

        fun create(): SpatialDepthRenderer? {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
            return try {
                SpatialDepthRenderer(RuntimeShader(AGSL_SOURCE))
            } catch (e: Throwable) {
                // 编译失败就是黑屏的头号原因，必须留痕。
                AppLogger.e("Spatial3D", "RuntimeShader 编译失败，3D 空间自动降级为平面", e)
                null
            }
        }
    }
}

@Composable
fun rememberSpatialRenderer(): SpatialDepthRenderer? = remember { SpatialDepthRenderer.create() }

/**
 * 3D 空间图片视图 —— **带强制兜底**。
 *
 * 满足任何一条就退化为普通平面图片，绝不允许黑屏：
 * · API < 33 / RuntimeShader 编译失败
 * · 深度图缺失、已回收、是硬件位图
 * · 绘制过程中抛异常
 */
@Composable
fun SpatialImageView(
    image: ImageBitmap,
    depthBitmap: Bitmap?,
    config: SpatialRenderConfig,
    modifier: Modifier = Modifier,
) {
    val androidImage = remember(image) { image.asAndroidBitmap().ensureSoftwareBitmap() }
    val softwareDepth = remember(depthBitmap) { depthBitmap?.ensureSoftwareBitmap() }
    val renderer = rememberSpatialRenderer()

    val canRender = renderer != null &&
        softwareDepth != null &&
        !softwareDepth.isRecycled &&
        !androidImage.isRecycled

    Box(modifier = modifier) {
        if (canRender) {
            ComposeCanvas(modifier = Modifier.fillMaxSize()) {
                val ok = safeDrawIntoCanvas { canvas ->
                    renderer!!.draw(
                        canvas = canvas,
                        canvasWidth = size.width,
                        canvasHeight = size.height,
                        image = androidImage,
                        depth = softwareDepth!!,
                        config = config,
                    )
                }
                if (!ok) {
                    // 着色器失败：立刻在同一帧画原图，避免出现黑屏。
                    drawImage(
                        image = image,
                        dstSize = IntSize(
                            size.width.toInt().coerceAtLeast(1),
                            size.height.toInt().coerceAtLeast(1),
                        ),
                        dstOffset = IntOffset(0, 0),
                        alpha = 1f,
                        style = Fill,
                    )
                }
            }
        } else {
            Image(
                bitmap = image,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

/** 在 DrawScope 里安全执行原生画布绘制，异常一律返回 false。 */
private inline fun DrawScope.safeDrawIntoCanvas(block: (Canvas) -> Boolean): Boolean = try {
    var result = false
    drawIntoCanvas { canvas ->
        result = block(canvas.nativeCanvas)
    }
    result
} catch (e: Throwable) {
    AppLogger.e("Spatial3D", "画布绘制异常，回退原图", e)
    false
}
