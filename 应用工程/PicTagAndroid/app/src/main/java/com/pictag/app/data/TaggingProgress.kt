package com.pictag.app.data

import com.pictag.app.TransferUiState

/* Do not use a full bar to imply that an active (or failed) job succeeded. */
internal fun activeWorkFraction(value: Float): Float =
    if (value.isFinite()) value.coerceIn(0f, 0.99f) else 0f

internal val TransferUiState.displayFraction: Float?
    get() = fraction.takeIf { progressKnown && it.isFinite() }?.let {
        if (running) activeWorkFraction(it) else it.coerceIn(0f, 1f)
    }

/** Remaining queue snapshot, taken once per batch. Unknown/deferred work suppresses ETA. */
internal data class TagRecognitionWork(
    val images: Int,
    val videos: Int,
    val videoDurationMs: Long,
    val videosWithDuration: Int,
    val waiting: Int,
) {
    val total: Int get() = images + videos
}

/** One estimator per session: never substitute an image duration for a video duration. */
internal class SessionRecognitionEta {
    private var imageSampleMs = 0L
    private var imageSamples = 0
    private var videoSampleMs = 0L
    private var videoSamples = 0
    private var sampledDurationMs = 0L
    private var durationSamples = 0
    private var remaining: TagRecognitionWork? = null

    fun setRemaining(work: TagRecognitionWork?) {
        remaining = work
    }

    fun record(mediaType: String, durationMs: Long?, elapsedMs: Long) {
        if (elapsedMs <= 0L) return
        val duration = durationMs?.takeIf { it > 0L }
        if (mediaType == "video") {
            videoSampleMs += elapsedMs
            videoSamples++
            if (duration != null) {
                sampledDurationMs += duration
                durationSamples++
            }
            remaining = remaining?.let { work ->
                if (work.videos <= 0) null else work.copy(
                    videos = work.videos - 1,
                    videoDurationMs = (work.videoDurationMs - (duration ?: 0L)).coerceAtLeast(0L),
                    videosWithDuration = (work.videosWithDuration - (if (duration != null) 1 else 0)).coerceAtLeast(0),
                )
            }
        } else {
            imageSampleMs += elapsedMs
            imageSamples++
            remaining = remaining?.let { work ->
                if (work.images <= 0) null else work.copy(images = work.images - 1)
            }
        }
    }

    fun estimate(remainingItems: Int): Long? {
        val work = remaining ?: return null
        if (remainingItems <= 0 || work.total != remainingItems || work.waiting > 0) return null
        if (work.images > 0 && imageSamples < 2 || work.videos > 0 && videoSamples < 2) return null
        var millis = 0.0
        if (work.images > 0) millis += imageSampleMs.toDouble() / imageSamples * work.images
        if (work.videos > 0) {
            val scale = if (work.videosWithDuration == work.videos && durationSamples == videoSamples &&
                sampledDurationMs > 0L
            ) {
                ((work.videoDurationMs.toDouble() / work.videos) / (sampledDurationMs.toDouble() / durationSamples))
                    .coerceIn(0.5, 2.0)
            } else 1.0
            millis += videoSampleMs.toDouble() / videoSamples * work.videos * scale
        }
        return millis.toLong().coerceAtLeast(1L)
    }
}

/**
 * #27 单张媒体内部的阶段权重表。
 *
 * 数值含义：**进入该阶段时，这一张已经完成了多少**（0..1）。
 * 表里的顺序必须与 [AutoTagger.tagImage] 的实际执行顺序一致，否则进度会回跳：
 * 历史上 Camie 融合被写成 0.78，却排在 NudeNet 的 0.72 之前，
 * 每次触发高精融合都会把进度条往回拽 6%。
 */
object TaggingStageWeights {
    /** 解码原图。 */
    const val DECODE = 0.02f

    /** 主识别头（student_pro 一次前向读 4 个输出）。 */
    const val MAIN_MODEL = 0.22f

    /** 多视野局部增强（TTA）起点，实际按裁切张数在 [DETAIL_CROPS_START, DETAIL_CROPS_END] 内插值。 */
    const val DETAIL_CROPS_START = 0.35f

    /** 多视野局部增强（TTA）终点。 */
    const val DETAIL_CROPS_END = 0.63f

    /** Camie 高精融合。必须晚于 TTA、早于 NudeNet。 */
    const val CAMIE_FUSION = 0.66f

    /** NudeNet v2 私密分级与身体细节。 */
    const val NUDE_DETECT = 0.74f

    /** C2 文字气泡 / C4 人脸焦点 / C6 画质评分。 */
    const val SIDE_MODELS = 0.88f

    /** 领域标签汇总。 */
    const val FINALIZE = 0.96f

    /** 单张收尾（写库前）。 */
    const val ITEM_DONE = 1.00f

    /** 执行顺序快照，供单测回归“阶段权重必须单调不减”。 */
    val imageSequence: List<Float> = listOf(
        DECODE,
        MAIN_MODEL,
        DETAIL_CROPS_START,
        DETAIL_CROPS_END,
        CAMIE_FUSION,
        NUDE_DETECT,
        SIDE_MODELS,
        FINALIZE,
        ITEM_DONE,
    )

    /** 多视野增强第 [index] 张（从 1 开始）对应的单张内权重。 */
    fun detailCrop(index: Int, cropCount: Int): Float {
        if (cropCount <= 0) return DETAIL_CROPS_END
        val step = (DETAIL_CROPS_END - DETAIL_CROPS_START) / cropCount
        return (DETAIL_CROPS_START + step * index.coerceIn(1, cropCount))
            .coerceIn(DETAIL_CROPS_START, DETAIL_CROPS_END)
    }
}

/**
 * 单张媒体的收尾方式。
 *
 * 跳过（打标期间被删除）、已缓存（阶段二/三已有特征）、失败，都必须计入“已完成张数”，
 * 否则进度条会停在原地等一个永远不会到来的回调。
 */
enum class TaggingItemOutcome {
    TAGGED,
    SKIPPED,
    CACHED,
    FAILED,
}

/**
 * #27 批量打标的唯一进度口径：
 *
 * ```
 * fraction = (已完成张数 + 当前张内阶段权重) / 总张数
 * ```
 *
 * - 分母只取本次真正入队的张数，不是图库总数；
 * - 全程单调不减：内部用 high-water 兜底，任何阶段的回退都不会让进度倒退；
 * - 全部收尾后 [finish] 精确返回 1.0。
 *
 * v1.3.0（WP1 4.3）增加「动态发现 → 冻结」两段式：
 * - 导入仍在发现成员时用 [discover] 累加 [totalKnown]，此时 [frozen] 为 false，
 * 界面应显示"已处理 N 项 · 已发现 M 项"，不得伪造全局百分比；
 * - 生产者结束后调用 [freeze] 冻结分母，之后才切确定进度且百分比单调不回退。
 */
class TaggingProgressTracker(totalItems: Int = 0) {
    /** 当前分母；未冻结时会随 [discover] 增长。 */
    var total: Int = totalItems.coerceAtLeast(0)
        private set

    /** 分母是否已冻结（冻结后不再随发现变化）。 */
    var frozen: Boolean = totalItems > 0
        private set

    /** 已发现（或已确定）的成员总数，用于发现阶段的 "已发现 M 项"。 */
    var totalKnown: Int = totalItems.coerceAtLeast(0)
        private set

    /** 已经收尾（成功 / 跳过 / 已缓存 / 失败）的张数。 */
    var completed: Int = 0
        private set

    /** 成功打标张数。 */
    var succeeded: Int = 0
        private set

    /** 失败张数。 */
    var failed: Int = 0
        private set

    /** 明确跳过张数（打标期间被删除 / 已缓存）。 */
    var skipped: Int = 0
        private set

    private var currentItemFraction = 0f
    private var highWater = 0f

    /** 当前进度，恒落在 [0, 1]；未冻结时返回 0（调用方应改用"不确定进度"）。 */
    val fraction: Float
        get() = if (frozen) highWater else 0f

    /** 发现阶段：生产者报告"目前已知多少项"，未冻结时分母同步增长。 */
    fun discover(known: Int) {
        if (known <= 0) return
        totalKnown = maxOf(totalKnown, known)
        if (!frozen) {
            total = maxOf(total, known)
        }
    }

    /** 生产者结束：冻结分母。冻结值不得小于已完成数。 */
    fun freeze(atTotal: Int) {
        if (frozen) return
        total = maxOf(atTotal, completed, totalKnown).coerceAtLeast(0)
        totalKnown = maxOf(totalKnown, total)
        frozen = true
        advance()
    }

    /** 当前这一张走到单张内部权重 [itemFraction]（0..1）。返回单调化后的总进度。 */
    fun onItemProgress(itemFraction: Float): Float {
        currentItemFraction = itemFraction.coerceIn(0f, 1f)
        return advance()
    }

    /** 一张处理结束。四种收尾方式都会推进"已完成张数"，并按结果分别计数。 */
    fun onItemFinished(outcome: TaggingItemOutcome): Float {
        completed = (completed + 1).coerceAtMost(maxOf(total, completed + 1))
        when (outcome) {
            TaggingItemOutcome.TAGGED -> succeeded++
            TaggingItemOutcome.FAILED -> failed++
            TaggingItemOutcome.SKIPPED, TaggingItemOutcome.CACHED -> skipped++
        }
        currentItemFraction = 0f
        return advance()
    }

    /** 全部张数处理完，精确落在 1.0。 */
    fun finish(): Float {
        if (!frozen) {
            total = maxOf(total, completed)
            frozen = total > 0
        }
        completed = total
        currentItemFraction = 0f
        highWater = 1f
        return 1f
    }

    private fun advance(): Float {
        if (frozen && total > 0) {
            val current = ((completed + currentItemFraction) / total).coerceIn(0f, 1f)
            highWater = maxOf(highWater, current)
        }
        return fraction
    }
}
