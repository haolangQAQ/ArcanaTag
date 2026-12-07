package com.pictag.app.data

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
 */
class TaggingProgressTracker(totalItems: Int) {
    val total: Int = totalItems.coerceAtLeast(0)

    /** 已经收尾（成功 / 跳过 / 已缓存 / 失败）的张数。 */
    var completed: Int = 0
        private set

    private var currentItemFraction = 0f
    private var highWater = 0f

    /** 当前进度，恒落在 [0, 1]。 */
    val fraction: Float
        get() = if (total <= 0) {
            0f
        } else {
            ((completed + currentItemFraction) / total).coerceIn(0f, 1f)
        }

    /** 当前这一张走到单张内部权重 [itemFraction]（0..1）。返回单调化后的总进度。 */
    fun onItemProgress(itemFraction: Float): Float {
        currentItemFraction = itemFraction.coerceIn(0f, 1f)
        return advance()
    }

    /** 一张处理结束。四种收尾方式都会推进“已完成张数”。 */
    @Suppress("UNUSED_PARAMETER")
    fun onItemFinished(outcome: TaggingItemOutcome): Float {
        completed = (completed + 1).coerceAtMost(total)
        currentItemFraction = 0f
        return advance()
    }

    /** 全部张数处理完，精确落在 1.0。 */
    fun finish(): Float {
        completed = total
        currentItemFraction = 0f
        highWater = 1f
        return 1f
    }

    private fun advance(): Float {
        highWater = maxOf(highWater, fraction)
        return highWater
    }
}
