package com.pictag.app.ui

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.foundation.Image
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.pictag.app.AppLogger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.ShortBuffer
import kotlin.math.tan

/**
 * 3D 景深网格投影的纯数学部分（可单测，不依赖 GL）。
 *
 * 设计要点（对标苹果「空间场景」的做法，而不是裸单步 UV 偏移）：
 * - 把画面切成 [GRID]×[GRID] 的规则三角网格，每个顶点按平滑深度沿 Z 轴隆起；
 * - 用一个**虚拟透视相机**绕画面中心做小角度轨道摆动（±[MAX_ORBIT_DEG]°）；
 * - 因为是连续网格投影，前景整体前移、背景整体后退，**不会出现单步偏移那种
 *   沿前景轮廓撕裂一圈**的错位。
 */
internal object SpatialMeshProjection {

    /** 每边网格段数（顶点数为 (GRID+1)^2）。96 段在手机上足够细腻，顶点计算量也可控。 */
    const val GRID = 96

    /** 轨道摆动的最大角度（度）。苹果空间场景大约就是这个量级，再大就会晕。 */
    const val MAX_ORBIT_DEG = 6f

    /** 边缘安全缩放：刚好盖住透视带来的收缩，不露黑边。 */
    const val EDGE_ZOOM = 1.08f

    /** 深度隆起幅度（世界单位，画面高度 = 1.0）。 */
    const val DEPTH_SCALE = 0.12f

    /** 透视视场角（度）。 */
    const val FOV_DEG = 45f

    /**
     * 相机到画面中心的距离（世界单位）。
     *
     * 由「画面高度 1.0 恰好铺满视口」反解：`0.5 / tan(fov/2)`。
     * 写死 1.45 会让画面只占视口的 83%，四周露黑边。
     */
    val CAMERA_DISTANCE: Float =
        (0.5 / tan(Math.toRadians(FOV_DEG.toDouble() / 2.0))).toFloat()

    /** 顶点总数。 */
    fun vertexCount(grid: Int = GRID): Int = (grid + 1) * (grid + 1)

    /** 索引总数（每格两个三角形）。 */
    fun indexCount(grid: Int = GRID): Int = grid * grid * 6

    /** 归一化倾斜 → 轨道角（度）。 */
    fun orbitDegrees(tilt: Float): Float = tilt.coerceIn(-1f, 1f) * MAX_ORBIT_DEG

    /** 列主序透视矩阵。 */
    fun perspective(fovDeg: Float, aspect: Float, near: Float, far: Float): FloatArray {
        val f = 1f / tan(Math.toRadians(fovDeg.toDouble() / 2.0)).toFloat()
        val a = if (aspect.isFinite() && aspect > 0.0001f) aspect else 1f
        val m = FloatArray(16)
        m[0] = f / a
        m[5] = f
        m[10] = (far + near) / (near - far)
        m[11] = -1f
        m[14] = (2f * far * near) / (near - far)
        return m
    }

    /** 列主序绕 X 轴旋转（度）。 */
    fun rotateX(deg: Float): FloatArray {
        val r = Math.toRadians(deg.toDouble())
        val c = kotlin.math.cos(r).toFloat()
        val s = kotlin.math.sin(r).toFloat()
        return floatArrayOf(
            1f, 0f, 0f, 0f,
            0f, c, s, 0f,
            0f, -s, c, 0f,
            0f, 0f, 0f, 1f,
        )
    }

    /** 列主序绕 Y 轴旋转（度）。 */
    fun rotateY(deg: Float): FloatArray {
        val r = Math.toRadians(deg.toDouble())
        val c = kotlin.math.cos(r).toFloat()
        val s = kotlin.math.sin(r).toFloat()
        return floatArrayOf(
            c, 0f, -s, 0f,
            0f, 1f, 0f, 0f,
            s, 0f, c, 0f,
            0f, 0f, 0f, 1f,
        )
    }

    /** 列主序平移。 */
    fun translate(x: Float, y: Float, z: Float): FloatArray = floatArrayOf(
        1f, 0f, 0f, 0f,
        0f, 1f, 0f, 0f,
        0f, 0f, 1f, 0f,
        x, y, z, 1f,
    )

    /** 列主序矩阵乘法：result = a × b。 */
    fun multiply(a: FloatArray, b: FloatArray): FloatArray {
        val out = FloatArray(16)
        for (col in 0 until 4) {
            for (row in 0 until 4) {
                var sum = 0f
                for (k in 0 until 4) {
                    sum += a[k * 4 + row] * b[col * 4 + k]
                }
                out[col * 4 + row] = sum
            }
        }
        return out
    }

    /**
     * 完整 MVP：透视 × 相机后退 × 轨道旋转。
     *
     * @param aspect 显示区宽高比（图像宽/高）
     * @param orbitXDeg 俯仰轨道角
     * @param orbitYDeg 偏航轨道角
     */
    fun mvp(
        aspect: Float,
        orbitXDeg: Float,
        orbitYDeg: Float,
        cameraDistance: Float = CAMERA_DISTANCE,
        fovDeg: Float = FOV_DEG,
    ): FloatArray {
        val proj = perspective(fovDeg, aspect, 0.05f, 20f)
        val cam = translate(0f, 0f, -cameraDistance)
        val rot = multiply(rotateX(orbitXDeg), rotateY(orbitYDeg))
        return multiply(multiply(proj, cam), rot)
    }

    /** 单个顶点投影到 NDC，返回 (x, y, w)；w<=0 表示在相机后面。 */
    fun project(
        u: Float,
        v: Float,
        depth01: Float,
        aspect: Float,
        mvp: FloatArray,
        edgeZoom: Float = EDGE_ZOOM,
        depthScale: Float = DEPTH_SCALE,
    ): FloatArray {
        val x = (u - 0.5f) * aspect * edgeZoom
        val y = (0.5f - v) * edgeZoom
        val z = (depth01.coerceIn(0f, 1f) - 0.5f) * depthScale
        val wx = mvp[0] * x + mvp[4] * y + mvp[8] * z + mvp[12]
        val wy = mvp[1] * x + mvp[5] * y + mvp[9] * z + mvp[13]
        val ww = mvp[3] * x + mvp[7] * y + mvp[11] * z + mvp[15]
        return floatArrayOf(wx, wy, ww)
    }

    /** 顶点在屏幕上的 NDC 坐标（w 已除）。 */
    fun projectNdc(
        u: Float,
        v: Float,
        depth01: Float,
        aspect: Float,
        mvp: FloatArray,
        edgeZoom: Float = EDGE_ZOOM,
        depthScale: Float = DEPTH_SCALE,
    ): Pair<Float, Float> {
        val p = project(u, v, depth01, aspect, mvp, edgeZoom, depthScale)
        val w = if (p[2] > 0.0001f) p[2] else 1f
        return (p[0] / w) to (p[1] / w)
    }
}

/** 送进 GL 的深度场：单通道灰度 + 尺寸（已下采样，纹理上传更便宜）。 */
internal data class SpatialDepthField(
    val gray: ByteArray,
    val width: Int,
    val height: Int,
) {
    fun at(x: Int, y: Int): Float {
        if (width <= 0 || height <= 0) return 0.5f
        val px = x.coerceIn(0, width - 1)
        val py = y.coerceIn(0, height - 1)
        return (gray[py * width + px].toInt() and 0xFF) / 255f
    }

    companion object {
        /** 纹理边长上限：深度图本来就被平滑过，再大只是浪费带宽。 */
        const val MAX_SIDE = 192

        /** 从 ARGB 灰度位图抽单通道并等比下采样。 */
        fun from(bitmap: Bitmap, maxSide: Int = MAX_SIDE): SpatialDepthField? {
            if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return null
            val w = bitmap.width
            val h = bitmap.height
            val scale = minOf(1f, maxSide.toFloat() / maxOf(w, h))
            val outW = (w * scale).toInt().coerceAtLeast(1)
            val outH = (h * scale).toInt().coerceAtLeast(1)
            val src = IntArray(w * h)
            return try {
                bitmap.getPixels(src, 0, w, 0, 0, w, h)
                val out = ByteArray(outW * outH)
                for (y in 0 until outH) {
                    val sy = (y.toLong() * h / outH).toInt().coerceIn(0, h - 1)
                    for (x in 0 until outW) {
                        val sx = (x.toLong() * w / outW).toInt().coerceIn(0, w - 1)
                        out[y * outW + x] = (src[sy * w + sx] and 0xFF).toByte()
                    }
                }
                SpatialDepthField(out, outW, outH)
            } catch (e: Exception) {
                AppLogger.e("Spatial3D", "深度场抽取失败", e)
                null
            }
        }
    }
}

/**
 * 3D 细分位移网格渲染器（OpenGL ES 2.0）。
 *
 * 顶点着色器：按平滑深度沿 Z 轴隆起 + 透视投影；
 * 片段着色器：**直接正常采样原图纹理**（不做任何逐像素 UV 偏移，
 * 所以不会出现「前景边缘错乱撕裂一圈」）。
 */
internal class SpatialMeshRenderer : GLSurfaceView.Renderer {

    @Volatile
    var onFailure: (() -> Unit)? = null

    @Volatile
    private var failed = false

    // ── 输入（Compose 侧写入，GL 线程读取）────────────────────────────
    @Volatile
    private var image: Bitmap? = null

    @Volatile
    private var depth: SpatialDepthField? = null

    @Volatile
    private var imageDirty = false

    @Volatile
    private var depthDirty = false

    @Volatile
    private var orbitX = 0f

    @Volatile
    private var orbitY = 0f

    @Volatile
    private var edgeZoom = SpatialMeshProjection.EDGE_ZOOM

    @Volatile
    private var depthScale = SpatialMeshProjection.DEPTH_SCALE

    // ── GL 资源 ──────────────────────────────────────────────────────
    private var program = 0
    private var aUvLoc = 0
    private var uMvpLoc = 0
    private var uImageLoc = 0
    private var uDepthLoc = 0
    private var uAspectLoc = 0
    private var uZoomLoc = 0
    private var uDepthScaleLoc = 0
    private var imageTex = 0
    private var depthTex = 0
    private var vertexBuffer: FloatBuffer? = null
    private var indexBuffer: ShortBuffer? = null
    private var surfaceW = 1
    private var surfaceH = 1

    fun submit(image: Bitmap, depth: SpatialDepthField, config: SpatialRenderConfig) {
        if (this.image !== image) {
            this.image = image
            imageDirty = true
        }
        if (this.depth !== depth) {
            this.depth = depth
            depthDirty = true
        }
        orbitX = SpatialMeshProjection.orbitDegrees(config.tiltY)
        orbitY = SpatialMeshProjection.orbitDegrees(config.tiltX)
        edgeZoom = config.edgeZoom
        depthScale = config.depthScale
    }

    override fun onSurfaceCreated(gl: javax.microedition.khronos.opengles.GL10?, config: javax.microedition.khronos.egl.EGLConfig?) {
        GLES20.glClearColor(0f, 0f, 0f, 0f)
        try {
            program = buildProgram(VERTEX_SHADER, FRAGMENT_SHADER)
            if (program == 0) {
                fail("着色器编译失败")
                return
            }
            aUvLoc = GLES20.glGetAttribLocation(program, "aUv")
            uMvpLoc = GLES20.glGetUniformLocation(program, "uMvp")
            uImageLoc = GLES20.glGetUniformLocation(program, "uImage")
            uDepthLoc = GLES20.glGetUniformLocation(program, "uDepth")
            uAspectLoc = GLES20.glGetUniformLocation(program, "uAspect")
            uZoomLoc = GLES20.glGetUniformLocation(program, "uZoom")
            uDepthScaleLoc = GLES20.glGetUniformLocation(program, "uDepthScale")

            val tex = IntArray(2)
            GLES20.glGenTextures(2, tex, 0)
            imageTex = tex[0]
            depthTex = tex[1]
            listOf(imageTex, depthTex).forEach { id ->
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, id)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            }
            buildMesh()
            imageDirty = true
            depthDirty = true
            failed = false
        } catch (e: Throwable) {
            fail("GL 初始化失败：${e.message}")
        }
    }

    override fun onSurfaceChanged(gl: javax.microedition.khronos.opengles.GL10?, width: Int, height: Int) {
        surfaceW = width.coerceAtLeast(1)
        surfaceH = height.coerceAtLeast(1)
    }

    override fun onDrawFrame(gl: javax.microedition.khronos.opengles.GL10?) {
        GLES20.glViewport(0, 0, surfaceW, surfaceH)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        if (failed || program == 0) return
        val img = image ?: return
        val dep = depth ?: return
        if (img.isRecycled || img.width <= 0 || img.height <= 0) return

        try {
            if (imageDirty) {
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, imageTex)
                GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1)
                GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, img, 0)
                imageDirty = false
            }
            if (depthDirty) {
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, depthTex)
                GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1)
                val buf = ByteBuffer.allocateDirect(dep.gray.size)
                    .order(ByteOrder.nativeOrder())
                    .put(dep.gray)
                buf.position(0)
                GLES20.glTexImage2D(
                    GLES20.GL_TEXTURE_2D, 0, GLES20.GL_LUMINANCE,
                    dep.width, dep.height, 0,
                    GLES20.GL_LUMINANCE, GLES20.GL_UNSIGNED_BYTE, buf,
                )
                depthDirty = false
            }

            // 只画图像显示区（Fit 后居中），黑边留给画布底色。
            val rect = SpatialGeometry.fitRect(
                surfaceW.toFloat(), surfaceH.toFloat(), img.width, img.height,
            )
            val vx = rect.left.toInt().coerceIn(0, surfaceW)
            val vy = (surfaceH - rect.bottom).toInt().coerceIn(0, surfaceH)
            val vw = rect.width.toInt().coerceAtLeast(1)
            val vh = rect.height.toInt().coerceAtLeast(1)
            GLES20.glViewport(vx, vy, vw, vh)

            val aspect = img.width.toFloat() / img.height.toFloat()
            val mvp = SpatialMeshProjection.mvp(aspect, orbitX, orbitY)

            GLES20.glUseProgram(program)
            GLES20.glUniformMatrix4fv(uMvpLoc, 1, false, mvp, 0)
            GLES20.glUniform1f(uAspectLoc, aspect)
            GLES20.glUniform1f(uZoomLoc, edgeZoom)
            GLES20.glUniform1f(uDepthScaleLoc, depthScale)

            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, imageTex)
            GLES20.glUniform1i(uImageLoc, 0)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, depthTex)
            GLES20.glUniform1i(uDepthLoc, 1)

            val vb = vertexBuffer
            val ib = indexBuffer
            if (vb != null && ib != null) {
                vb.position(0)
                GLES20.glVertexAttribPointer(aUvLoc, 2, GLES20.GL_FLOAT, false, 0, vb)
                GLES20.glEnableVertexAttribArray(aUvLoc)
                ib.position(0)
                GLES20.glDrawElements(
                    GLES20.GL_TRIANGLES,
                    SpatialMeshProjection.indexCount(),
                    GLES20.GL_UNSIGNED_SHORT,
                    ib,
                )
                GLES20.glDisableVertexAttribArray(aUvLoc)
            }
        } catch (e: Throwable) {
            fail("GL 绘制失败：${e.message}")
        }
    }

    private fun fail(reason: String) {
        if (failed) return
        failed = true
        AppLogger.e("Spatial3D", "3D 网格渲染不可用，回退原图：$reason")
        onFailure?.invoke()
    }

    private fun buildMesh() {
        val grid = SpatialMeshProjection.GRID
        val verts = FloatArray(SpatialMeshProjection.vertexCount(grid) * 2)
        var i = 0
        for (y in 0..grid) {
            val v = y.toFloat() / grid
            for (x in 0..grid) {
                verts[i++] = x.toFloat() / grid
                verts[i++] = v
            }
        }
        vertexBuffer = ByteBuffer.allocateDirect(verts.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply { put(verts); position(0) }

        val idx = ShortArray(SpatialMeshProjection.indexCount(grid))
        var j = 0
        val stride = grid + 1
        for (y in 0 until grid) {
            for (x in 0 until grid) {
                val tl = (y * stride + x).toShort()
                val tr = (y * stride + x + 1).toShort()
                val bl = ((y + 1) * stride + x).toShort()
                val br = ((y + 1) * stride + x + 1).toShort()
                idx[j++] = tl
                idx[j++] = bl
                idx[j++] = tr
                idx[j++] = tr
                idx[j++] = bl
                idx[j++] = br
            }
        }
        indexBuffer = ByteBuffer.allocateDirect(idx.size * 2)
            .order(ByteOrder.nativeOrder())
            .asShortBuffer()
            .apply { put(idx); position(0) }
    }

    private fun buildProgram(vs: String, fs: String): Int {
        val v = compile(GLES20.GL_VERTEX_SHADER, vs) ?: return 0
        val f = compile(GLES20.GL_FRAGMENT_SHADER, fs) ?: return 0
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, v)
        GLES20.glAttachShader(p, f)
        GLES20.glLinkProgram(p)
        val status = IntArray(1)
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, status, 0)
        GLES20.glDeleteShader(v)
        GLES20.glDeleteShader(f)
        if (status[0] != GLES20.GL_TRUE) {
            AppLogger.e("Spatial3D", "program link 失败：${GLES20.glGetProgramInfoLog(p)}")
            GLES20.glDeleteProgram(p)
            return 0
        }
        return p
    }

    private fun compile(type: Int, src: String): Int? {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, src)
        GLES20.glCompileShader(shader)
        val status = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
        if (status[0] != GLES20.GL_TRUE) {
            AppLogger.e("Spatial3D", "shader 编译失败：${GLES20.glGetShaderInfoLog(shader)}")
            GLES20.glDeleteShader(shader)
            return null
        }
        return shader
    }

    private companion object {
        /** 顶点着色器：深度沿 Z 隆起 + 透视。 */
        const val VERTEX_SHADER = """
            attribute vec2 aUv;
            uniform mat4 uMvp;
            uniform sampler2D uDepth;
            uniform float uAspect;
            uniform float uZoom;
            uniform float uDepthScale;
            varying vec2 vUv;
            void main() {
                vUv = aUv;
                float d = texture2D(uDepth, aUv).r;
                float z = (d - 0.5) * uDepthScale;
                vec3 pos = vec3((aUv.x - 0.5) * uAspect * uZoom, (0.5 - aUv.y) * uZoom, z);
                gl_Position = uMvp * vec4(pos, 1.0);
            }
        """

        /** 片段着色器：正常采样原图（不做逐像素位移）。 */
        const val FRAGMENT_SHADER = """
            precision mediump float;
            uniform sampler2D uImage;
            varying vec2 vUv;
            void main() {
                gl_FragColor = texture2D(uImage, vUv);
            }
        """
    }
}

/**
 * 承载 3D 网格渲染的 GLSurfaceView。
 *
 * 只在设备支持 GLES 2.0 时创建；着色器/上下文任何一步失败都会回调 [onGlFailure]，
 * 由上层换回普通图片（**绝不黑屏**）。
 */
internal class SpatialMeshGlView(context: Context) : GLSurfaceView(context) {

    private val meshRenderer = SpatialMeshRenderer()

    var onGlFailure: (() -> Unit)? = null

    init {
        // 用 GLSurfaceView 默认的 RGB_888 配置：自定义 RGBA8888 在部分 OEM 上
        // 会抛「No config chosen」并直接崩掉 GL 线程。
        setEGLContextClientVersion(2)
        meshRenderer.onFailure = { onGlFailure?.invoke() }
        setRenderer(meshRenderer)
        renderMode = RENDERMODE_WHEN_DIRTY
    }

    fun submit(image: Bitmap, depth: SpatialDepthField, config: SpatialRenderConfig) {
        meshRenderer.submit(image, depth, config)
        requestRender()
    }

    companion object {
        /** 设备是否支持 GLES 2.0（不支持就根本不创建 GL 视图）。 */
        fun isSupported(context: Context): Boolean = try {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            val info = am?.deviceConfigurationInfo
            info != null && info.reqGlEsVersion >= 0x20000
        } catch (e: Throwable) {
            false
        }
    }
}

/**
 * 3D 空间图片视图（网格版）。
 *
 * 满足任何一条就退化为普通平面图片，绝不允许黑屏：
 * · 设备不支持 GLES 2.0 / GL 初始化或绘制失败
 * · 深度图缺失或无法抽取
 */
@Composable
fun SpatialImageView(
    image: ImageBitmap,
    depthBitmap: Bitmap?,
    config: SpatialRenderConfig,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val androidImage = remember(image) { image.asAndroidBitmap().ensureSoftwareBitmap() }
    val depthField = remember(depthBitmap) { depthBitmap?.let { SpatialDepthField.from(it) } }
    var glFailed by remember(image) { mutableStateOf(false) }
    val glSupported = remember { SpatialMeshGlView.isSupported(context) }
    var glView by remember { mutableStateOf<SpatialMeshGlView?>(null) }
    val lifecycleOwner = LocalLifecycleOwner.current

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> runCatching { glView?.onResume() }
                Lifecycle.Event.ON_PAUSE -> runCatching { glView?.onPause() }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Box(modifier = modifier) {
        if (!glSupported || glFailed || depthField == null) {
            Image(
                bitmap = image,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            AndroidView(
                factory = { ctx ->
                    try {
                        SpatialMeshGlView(ctx).also { view ->
                            view.onGlFailure = { glFailed = true }
                            glView = view
                        }
                    } catch (e: Throwable) {
                        // 连 GLSurfaceView 都建不起来（极老驱动 / 无 GL 上下文）→ 直接回退平面图。
                        AppLogger.e("Spatial3D", "GLSurfaceView 创建失败，回退原图", e)
                        glFailed = true
                        android.view.View(ctx)
                    }
                },
                update = { view ->
                    (view as? SpatialMeshGlView)?.submit(androidImage, depthField, config)
                },
                onRelease = { view ->
                    if (glView === view) glView = null
                    (view as? SpatialMeshGlView)?.let { runCatching { it.onPause() } }
                },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}
