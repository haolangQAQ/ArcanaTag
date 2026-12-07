package com.pictag.app.ui

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.pictag.app.data.DepthEstimator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 「3D 空间」功能状态：每张图的深度图缓存 + 生成中标记。
 *
 * 冲突保护（第 3 批硬性要求）：
 *  - 图片放大（scale > 1.01f）→ 暂停 3D 着色器
 *  - 差分锁定模式 → 暂停
 *  - 视频 / GIF → 不启用
 */
@Immutable
data class Spatial3DState(
    /** 已生成深度图的 mediaId → 深度位图（ARGB 灰度）。 */
    val depthBitmaps: Map<Long, Bitmap> = emptyMap(),
    /** 正在生成深度图的 mediaId 集合。 */
    val generating: Set<Long> = emptySet(),
    /** 深度图生成失败/不可用的 mediaId 集合。 */
    val failed: Set<Long> = emptySet(),
)

/**
 * 看图页的 3D 空间控制器。
 *
 * **只在用户主动点击「3D 空间」时**才触发深度推理；
 * 导入、批量打标等链路绝不会调用这里。
 */
class Spatial3DController internal constructor(
    private val context: Context,
) {
    private val depthBitmaps = mutableStateMapOf<Long, Bitmap>()
    private val generating = mutableStateMapOf<Long, Boolean>()
    private val failed = mutableStateMapOf<Long, Boolean>()

    val state: Spatial3DState
        get() = Spatial3DState(
            depthBitmaps = depthBitmaps.toMap(),
            generating = generating.filterValues { it }.keys.toSet(),
            failed = failed.filterValues { it }.keys.toSet(),
        )

    fun depthBitmap(mediaId: Long): Bitmap? = depthBitmaps[mediaId]

    fun isGenerating(mediaId: Long): Boolean = generating[mediaId] == true

    fun hasFailed(mediaId: Long): Boolean = failed[mediaId] == true

    /** 深度图是否已就绪（可直接开启 3D 空间）。 */
    fun isReady(mediaId: Long): Boolean = depthBitmaps.containsKey(mediaId)

    /**
     * 为指定图片生成深度图（幂等）。命中缓存时直接复用，< 10ms。
     */
    suspend fun ensureDepth(mediaId: Long, loadImage: suspend () -> Bitmap?) {
        if (depthBitmaps.containsKey(mediaId)) return
        if (generating[mediaId] == true) return
        generating[mediaId] = true
        failed.remove(mediaId)
        try {
            // 1) 先看缓存
            val cached = DepthEstimator.loadCachedDepth(context, mediaId)
            if (cached != null) {
                val bmp = decodeGrayPng(cached)
                if (bmp != null) {
                    depthBitmaps[mediaId] = bmp
                    return
                }
            }
            // 2) 缓存没有 → 推理
            val bitmap = loadImage() ?: run {
                failed[mediaId] = true
                return
            }
            val result = withContext(Dispatchers.Default) {
                DepthEstimator.estimateDepth(context, bitmap, mediaId)
            }
            if (result == null) {
                failed[mediaId] = true
                return
            }
            depthBitmaps[mediaId] = depthBytesToBitmap(result.grayBytes, result.width, result.height)
        } finally {
            generating.remove(mediaId)
        }
    }

    fun release(mediaId: Long) {
        depthBitmaps.remove(mediaId)?.recycle()
    }

    fun releaseAll() {
        depthBitmaps.values.forEach { it.recycle() }
        depthBitmaps.clear()
    }

    private fun decodeGrayPng(bytes: ByteArray): Bitmap? =
        decodeGrayPngToBitmap(bytes)

    companion object {
        fun create(context: Context): Spatial3DController =
            Spatial3DController(context.applicationContext)
    }
}

/**
 * Compose 入口：返回 3D 空间控制器，并在离开时释放深度位图。
 */
@Composable
fun rememberSpatial3DController(): Spatial3DController {
    val context = LocalContext.current
    val controller = remember { Spatial3DController.create(context) }
    androidx.compose.runtime.DisposableEffect(controller) {
        DepthEstimator.attachContext(context)
        onDispose {
            controller.releaseAll()
        }
    }
    return controller
}

/**
 * 生成深度图并在就绪后回调（供看图页显示"正在生成 3D 景深..."提示）。
 */
@Composable
fun rememberSpatialDepthRequest(
    controller: Spatial3DController,
    mediaId: Long?,
    enabled: Boolean,
    loadImage: suspend () -> Bitmap?,
): Boolean {
    var running by remember(mediaId) { mutableStateOf(false) }
    LaunchedEffect(mediaId, enabled) {
        if (!enabled || mediaId == null) return@LaunchedEffect
        running = true
        controller.ensureDepth(mediaId, loadImage)
        running = false
    }
    return running
}
