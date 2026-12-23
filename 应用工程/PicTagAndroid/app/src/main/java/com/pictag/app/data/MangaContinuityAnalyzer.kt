package com.pictag.app.data

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * 第 5 批 · 漫画上下文连贯分析 + 8×8 分块精细差分。
 *
 * 设计原则：
 * - **核心全是纯函数**，只吃 `IntArray`（ARGB）/ 浮点数组，不依赖 Android 图形栈，可在 JVM 单测里逐条钉死阈值；
 * - Android 侧（Bitmap → 像素）用 [MangaContinuityAnalyzer.decode] / [MangaContinuityAnalyzer.edgeProfileOf] 之类的薄封装；
 * - **0 新增模型体积**：全部基于像素投影与已有标签，不引入任何 ONNX。
 *
 * 三组信号互相正交，最终由一个 [MangaContinuityAnalyzer.classifyPair] 统一裁决，
 * 保证「完全重复 / 精细差分 / 漫画连贯」三者严格互斥。
 */
object MangaContinuityAnalyzer {

    // ── 阈值常量（单测直接引用，避免魔法数字漂移） ────────────────────────

    /** 边缘条带高度（原图像素，会先缩放到 [EDGE_TARGET_WIDTH] 宽）。 */
    const val EDGE_STRIP_PX = 16

    /** 边缘条带统一缩放宽度。 */
    const val EDGE_TARGET_WIDTH = 128

    /** 同宽判定：两张图宽度差 ≤ 3%。 */
    const val SAME_WIDTH_TOLERANCE = 0.03f

    /** 上下边缘「连续」判定阈值（1 - 归一化 MSE）。 */
    const val SEAM_CONTINUOUS_THRESHOLD = 0.86f

    /** 分块网格：8×8 = 64 块。 */
    const val BLOCK_GRID = 8
    const val BLOCK_SIDE = 128

    /** 单块「几乎不动」的允许平均差（0..255）。 */
    const val BLOCK_UNCHANGED_DELTA = 6f

    /** 单块「明显变化」的判定差（0..255）。 */
    const val BLOCK_CHANGED_DELTA = 26f

    /** 完全重复：≥95% 块几乎不动。 */
    const val EXACT_UNCHANGED_RATIO = 0.95f

    /** 精细差分：≥55% 块锁死。 */
    const val FINE_LOCKED_RATIO = 0.55f

    /** 精细差分：5%~40% 块出现明显局部变化。 */
    const val FINE_CHANGED_MIN = 0.05f
    const val FINE_CHANGED_MAX = 0.40f

    /** 大面积构图变化：不动块 < 35% → 只可能是漫画/分镜，绝非差分。 */
    const val MANGA_LOCKED_MAX = 0.35f

    /** 单图长条漫硬规则：height / width ≥ 2.2。 */
    const val WEBTOON_ASPECT_THRESHOLD = 2.2f

    /** 漫画概率达标线。 */
    const val MANGA_SCORE_THRESHOLD = 0.55f

    /** 单页漫画概率的各信号权重。 */
    private const val W_GUTTER = 0.34f
    private const val W_TAG = 0.36f
    private const val W_TEXT = 0.18f
    private const val W_ASPECT = 0.12f

    // ── 成对裁决 ────────────────────────────────────────────────────────

    /** 一对图最终的互斥分类。 */
    enum class PairClass {
        /** 视觉查重：几乎一模一样（仅分辨率/压缩差异）。 */
        EXACT_DUPLICATE,

        /** 精细差分：同构图 + 局部换表情/换装/去衣。 */
        FINE_DIFF,

        /** 漫画连贯：上下边缘无缝衔接（被切开的条漫/Webtoon 分片）。 */
        MANGA_CONTINUITY,

        /** 漫画/分镜：大面积构图变化，属于不同页。 */
        MANGA_PAGE,

        /** 无明确关系。 */
        UNRELATED,
    }

    /**
     * 8×8 分块比较结果。
     *
     * @param unchangedRatio 几乎不动的块占比
     * @param changedRatio   明显变化的块占比
     * @param moderateRatio  介于两者之间的块占比
     * @param meanDelta      64 块的平均差（0..255）
     */
    data class BlockDiff(
        val unchangedRatio: Float,
        val changedRatio: Float,
        val moderateRatio: Float,
        val meanDelta: Float,
    )

    /** 单页漫画概率构成。 */
    data class MangaScoreParts(
        val gutterScore: Float,
        val tagScore: Float,
        val textScore: Float,
        val aspectScore: Float,
    ) {
        val score: Float
            get() = (
                gutterScore * W_GUTTER +
                    tagScore * W_TAG +
                    textScore * W_TEXT +
                    aspectScore * W_ASPECT
                ).coerceIn(0f, 1f)
    }

    /**
     * **统一互斥裁决**。这是「完全重复 / 精细差分 / 漫画」三者在算法上的唯一出口。
     *
     * 裁决顺序（每一层都排除上一层，天然互斥）：
     * 1. 上下边缘无缝衔接 → [PairClass.MANGA_CONTINUITY]
     * （被切开的条漫即使中间画面完全不同，也必须归为连贯漫画）
     * 2. ≥95% 块不动 + pHash ≤2 → [PairClass.EXACT_DUPLICATE]
     * 3. ≥55% 块锁死 且 5%~40% 块明显变化 → [PairClass.FINE_DIFF]
     * 4. 不动块 < 35%（大面积构图变化）→ [PairClass.MANGA_PAGE]
     * 5. 其余 → [PairClass.UNRELATED]
     */
    fun classifyPair(
        blockDiff: BlockDiff?,
        phashDistance: Int? = null,
        dinoCosine: Float? = null,
        seamContinuous: Boolean = false,
    ): PairClass {
        // 1) 边缘无缝：最高优先级（条漫切片的核心证据）
        if (seamContinuous) return PairClass.MANGA_CONTINUITY

        val diff = blockDiff
        if (diff == null) {
            // 没有像素级证据时退回 pHash 规则，保持老行为可用
            return classifyByPhashOnly(phashDistance, dinoCosine)
        }

        // 2) 完全重复
        if (diff.unchangedRatio >= EXACT_UNCHANGED_RATIO) {
            val phashOk = phashDistance == null || phashDistance <= 2
            val dinoOk = dinoCosine == null || dinoCosine >= 0.985f
            if (phashOk && dinoOk) return PairClass.EXACT_DUPLICATE
            // 块几乎不动但 pHash 偏离：仍然按「精细差分之下的极小变化」处理
        }

        // 3) 精细差分：锁死背景 + 局部明显变化
        val locked = diff.unchangedRatio >= FINE_LOCKED_RATIO
        val localChanged = diff.changedRatio in FINE_CHANGED_MIN..FINE_CHANGED_MAX
        val dinoInBand = dinoCosine == null || dinoCosine in 0.85f..0.985f
        if (locked && localChanged && dinoInBand) {
            // 互斥铁律：命中精细差分的，绝不允许再被当成漫画
            return PairClass.FINE_DIFF
        }

        // 4) 大面积构图变化 → 只能是不同页（漫画/分镜）
        if (diff.unchangedRatio < MANGA_LOCKED_MAX) {
            return PairClass.MANGA_PAGE
        }

        return PairClass.UNRELATED
    }

    /** 没有像素数据时的 pHash 退化裁决。 */
    private fun classifyByPhashOnly(phashDistance: Int?, dinoCosine: Float?): PairClass {
        if (phashDistance == null) return PairClass.UNRELATED
        if (phashDistance <= 2 && (dinoCosine == null || dinoCosine >= 0.985f)) {
            return PairClass.EXACT_DUPLICATE
        }
        if (phashDistance in 3..16 && (dinoCosine == null || dinoCosine in 0.85f..0.985f)) {
            return PairClass.FINE_DIFF
        }
        return PairClass.UNRELATED
    }

    // ── 信号 A：上下边缘无缝衔接 ────────────────────────────────────────

    /**
     * 提取一张图「底部」或「顶部」[EDGE_STRIP_PX] 条带的列向颜色轮廓。
     *
     * 返回长度 `EDGE_TARGET_WIDTH * 3` 的数组（R,G,B 交错插值），值域 0..1。
     * 条带先按目标宽度做最近邻缩放到 [EDGE_TARGET_WIDTH] 列，再对每列在条带高度上取均值。
     */
    fun edgeProfile(
        pixels: IntArray,
        width: Int,
        height: Int,
        fromTop: Boolean,
        stripPx: Int = EDGE_STRIP_PX,
        targetWidth: Int = EDGE_TARGET_WIDTH,
    ): FloatArray {
        val out = FloatArray(targetWidth * 3)
        if (width <= 0 || height <= 0 || pixels.size < width * height) return out
        val strip = min(stripPx, height).coerceAtLeast(1)
        val yStart = if (fromTop) 0 else height - strip
        for (col in 0 until targetWidth) {
            val srcX = if (targetWidth == 1) 0 else (col * width / targetWidth).coerceIn(0, width - 1)
            var r = 0f
            var g = 0f
            var b = 0f
            for (dy in 0 until strip) {
                val px = pixels[(yStart + dy) * width + srcX]
                r += ((px ushr 16) and 0xFF) / 255f
                g += ((px ushr 8) and 0xFF) / 255f
                b += (px and 0xFF) / 255f
            }
            out[col * 3] = r / strip
            out[col * 3 + 1] = g / strip
            out[col * 3 + 2] = b / strip
        }
        return out
    }

    /**
     * 两条边缘轮廓的连续度 ∈ [0,1]（1 = 完全一致）。
     * 用归一化 MSE 映射：score = 1 - mse，mse 是 0..1 值域上的均方差。
     */
    fun seamSimilarity(a: FloatArray, b: FloatArray): Float {
        if (a.isEmpty() || a.size != b.size) return 0f
        var sum = 0f
        for (i in a.indices) {
            val d = a[i] - b[i]
            sum += d * d
        }
        val mse = sum / a.size
        return (1f - mse).coerceIn(0f, 1f)
    }

    /**
     * 判断上下边缘是否「无缝衔接」。
     *
     * 除了颜色一致性，还额外放行两种漫画常见情形：
     * - 上下都是**纯白**分镜留白（mean ≥ 0.97 且方差极小）
     * - 上下都是**纯黑**（mean ≤ 0.03）
     * 这样纯白/纯黑的分镜切分也能被识别成连贯条漫，而不是被判成"没关系"。
     */
    fun isSeamContinuous(a: FloatArray, b: FloatArray): Boolean {
        if (a.isEmpty() || a.size != b.size) return false
        val sim = seamSimilarity(a, b)
        if (sim >= SEAM_CONTINUOUS_THRESHOLD) return true
        return (isUniformWhite(a) && isUniformWhite(b)) || (isUniformBlack(a) && isUniformBlack(b))
    }

    /**
     * 纹理连续边缘判定：排除纯白、纯黑和整行纯色留白（例如白底立绘差分的上下白边），
     * 要求边缘本身具备一定的横向色彩起伏且上下吻合。
     */
    fun isTexturedSeamContinuous(a: FloatArray, b: FloatArray): Boolean {
        if (a.isEmpty() || a.size != b.size) return false
        if (isUniformWhite(a) || isUniformWhite(b) || isUniformBlack(a) || isUniformBlack(b)) {
            return false
        }
        if (edgeColorStdDev(a) < 0.035f || edgeColorStdDev(b) < 0.035f) return false
        return seamSimilarity(a, b) >= SEAM_CONTINUOUS_THRESHOLD
    }

    /**
     * 安全条漫接缝裁决：有纹理色彩衔接直接成立；若上下都是纯白/纯黑留白，
     * 则仅当画面主体变化较大（unchangedRatio < MANGA_LOCKED_MAX）时才判为条漫切片，
     * 绝不允许上下白边把背景锁死的精细差分劫持成条漫。
     */
    fun isVerifiedWebtoonSeam(
        bottom: FloatArray,
        top: FloatArray,
        blockDiff: BlockDiff,
    ): Boolean {
        if (isTexturedSeamContinuous(bottom, top)) return true
        return isSeamContinuous(bottom, top) && blockDiff.unchangedRatio < MANGA_LOCKED_MAX
    }

    private fun edgeColorStdDev(v: FloatArray): Float {
        if (v.size < 6) return 0f
        val cols = v.size / 3
        val luma = FloatArray(cols)
        var sum = 0f
        for (c in 0 until cols) {
            val l = 0.299f * v[c * 3] + 0.587f * v[c * 3 + 1] + 0.114f * v[c * 3 + 2]
            luma[c] = l
            sum += l
        }
        val mean = sum / cols
        var sq = 0f
        for (l in luma) {
            val d = l - mean
            sq += d * d
        }
        return sqrt(sq / cols)
    }

    private fun meanOf(v: FloatArray): Float = if (v.isEmpty()) 0f else v.sum() / v.size

    private fun isUniformWhite(v: FloatArray): Boolean = meanOf(v) >= 0.97f

    private fun isUniformBlack(v: FloatArray): Boolean = meanOf(v) <= 0.03f

    /** 两张图宽度差是否在 3% 以内。 */
    fun sameWidth(widthA: Int, widthB: Int): Boolean {
        if (widthA <= 0 || widthB <= 0) return false
        val diff = abs(widthA - widthB).toFloat() / max(widthA, widthB)
        return diff <= SAME_WIDTH_TOLERANCE
    }

    // ── 信号 B：漫画概率 mangaScore ─────────────────────────────────────

    /**
     * 分镜沟槽占比：统计「贯穿整页的纯白/纯黑横线（或竖线）」比例。
     *
     * 漫画页通常有 1~3 条贯穿整幅的 panel gutter；普通照片几乎为 0。
     * 这里只看横线（竖切条漫更常见横向 gutter），网格采样提速。
     */
    fun gutterRatio(gray: IntArray, width: Int, height: Int): Float {
        if (width <= 0 || height <= 0 || gray.size < width * height) return 0f
        var uniformRows = 0
        var counted = 0
        // 跳过最外 4% 的边缘（可能是图片边框/水印）
        val startY = (height * 0.04f).roundToInt().coerceIn(0, height - 1)
        val endY = (height * 0.96f).roundToInt().coerceIn(startY + 1, height)
        val stepX = max(1, width / 64)
        for (y in startY until endY) {
            counted++
            var allWhite = true
            var allBlack = true
            var x = 0
            while (x < width) {
                val v = gray[y * width + x]
                if (v < 245) allWhite = false
                if (v > 12) allBlack = false
                if (!allWhite && !allBlack) break
                x += stepX
            }
            if (allWhite || allBlack) uniformRows++
        }
        if (counted == 0) return 0f
        // 单页通常 1~4 条沟槽；≥8% 的行是纯白/纯黑就认为「有明显分镜结构」
        return (uniformRows.toFloat() / counted).coerceIn(0f, 1f)
    }

    private val MANGA_TAGS = setOf(
        "comic", "manga", "speech_bubble", "4koma", "monochrome", "greyscale", "grayscale",
        "漫画", "黑白", "条漫", "分镜", "对话气泡",
    )

    /**
     * 单页漫画概率。
     *
     * @param gutterRatio   [gutterRatio] 的输出（0..1）
     * @param tagHits       命中漫画相关标签的数量
     * @param textRatio     c2_text_det 的文字/气泡占比（0..1）
     * @param aspectRatio   height / width
     */
    fun mangaScore(
        gutterRatio: Float,
        tagHits: Int,
        textRatio: Float,
        aspectRatio: Float,
    ): MangaScoreParts {
        // 沟槽：8% 行即满分（线性），过高（>60%）反而可能是纯色图，扣一点
        val gutter = when {
            gutterRatio <= 0f -> 0f
            gutterRatio >= 0.60f -> 0.45f
            else -> (gutterRatio / 0.08f).coerceAtMost(1f) * 0.85f + 0.15f
        }
        val tag = (tagHits / 3f).coerceIn(0f, 1f)
        val text = (textRatio / 0.06f).coerceIn(0f, 1f)
        val aspect = when {
            aspectRatio >= WEBTOON_ASPECT_THRESHOLD -> 1f
            aspectRatio >= 1.45f -> 0.55f
            else -> 0.1f
        }
        return MangaScoreParts(gutter, tag, text, aspect)
    }

    /** 命中漫画相关标签数量。 */
    fun mangaTagHits(tags: Collection<String>): Int {
        if (tags.isEmpty()) return 0
        return tags.count { it.lowercase() in MANGA_TAGS }
    }

    // ── 信号 C：跨页连贯链 ──────────────────────────────────────────────

    /**
     * 跨页是否可串进同一条漫画链。
     *
     * 满足：同宽/近画幅 +（边缘无缝 **或** 画面构图明显不同但角色/画风标签有交集且
     * DINOv2 余弦落在中等连贯区间 0.45~0.85）。
     */
    fun canChainPages(
        sameWidth: Boolean,
        aspectDiff: Float,
        seamContinuous: Boolean,
        dinoCosine: Float?,
        sharedTagCount: Int,
        blockDiff: BlockDiff? = null,
    ): Boolean {
        if (!sameWidth || aspectDiff > 0.04f) return false
        if (seamContinuous) return true
        // 大面积构图变化：必须有过硬的语义/角色交集，避免把无关图串起来
        val bigChange = blockDiff != null && blockDiff.unchangedRatio < MANGA_LOCKED_MAX
        val dinoMidBand = dinoCosine != null && dinoCosine in 0.45f..0.85f
        return bigChange && dinoMidBand && sharedTagCount >= 2
    }

    // ── 信号 D：单图长条漫 ─────────────────────────────────────────────

    fun isSingleWebtoon(width: Int, height: Int): Boolean {
        if (width <= 0 || height <= 0) return false
        return height.toFloat() / width >= WEBTOON_ASPECT_THRESHOLD
    }

    // ── 8×8 分块 ───────────────────────────────────────────────────────

    /** 双线性缩放到 [BLOCK_SIDE]×[BLOCK_SIDE]，返回 ARGB。 */
    fun resizeToBlockSide(pixels: IntArray, width: Int, height: Int): IntArray {
        val side = BLOCK_SIDE
        val out = IntArray(side * side)
        if (width <= 0 || height <= 0 || pixels.size < width * height) return out
        for (y in 0 until side) {
            val sy = (y + 0.5f) * height / side - 0.5f
            val y0 = sy.toInt().coerceIn(0, height - 1)
            val y1 = (y0 + 1).coerceAtMost(height - 1)
            val fy = (sy - y0).coerceIn(0f, 1f)
            for (x in 0 until side) {
                val sx = (x + 0.5f) * width / side - 0.5f
                val x0 = sx.toInt().coerceIn(0, width - 1)
                val x1 = (x0 + 1).coerceAtMost(width - 1)
                val fx = (sx - x0).coerceIn(0f, 1f)
                val p00 = pixels[y0 * width + x0]
                val p10 = pixels[y0 * width + x1]
                val p01 = pixels[y1 * width + x0]
                val p11 = pixels[y1 * width + x1]
                val r = lerp(lerp(ch(p00, 16), ch(p10, 16), fx), lerp(ch(p01, 16), ch(p11, 16), fx), fy)
                val g = lerp(lerp(ch(p00, 8), ch(p10, 8), fx), lerp(ch(p01, 8), ch(p11, 8), fx), fy)
                val b = lerp(lerp(ch(p00, 0), ch(p10, 0), fx), lerp(ch(p01, 0), ch(p11, 0), fx), fy)
                out[y * side + x] = (0xFF shl 24) or
                    ((r.toInt().coerceIn(0, 255)) shl 16) or
                    ((g.toInt().coerceIn(0, 255)) shl 8) or
                    (b.toInt().coerceIn(0, 255))
            }
        }
        return out
    }

    private fun ch(px: Int, shift: Int): Float = ((px ushr shift) and 0xFF).toFloat()

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t

    /**
     * 对两张已缩放到 [BLOCK_SIDE] 的图做 8×8 分块比较。
     *
     * 每块取平均 RGB，差 = (|ΔR|+|ΔG|+|ΔB|)/3：
     * - < [BLOCK_UNCHANGED_DELTA] → 锁死
     * - > [BLOCK_CHANGED_DELTA]   → 明显变化
     * - 之间 → 轻微变化
     */
    fun compareBlocks(a128: IntArray, b128: IntArray): BlockDiff = verifyFineDiff(a128, b128).blockDiff

    /** Per block, persist three channel sums and the mean absolute luminance deviation. */
    internal fun describeBlocks(pixels: IntArray): FloatArray {
        val cell = BLOCK_SIDE / BLOCK_GRID
        val values = FloatArray(BLOCK_GRID * BLOCK_GRID * 4)
        val luminance = FloatArray(cell * cell)
        for (block in 0 until BLOCK_GRID * BLOCK_GRID) {
            val left = (block % BLOCK_GRID) * cell
            val top = (block / BLOCK_GRID) * cell
            val offset = block * 4
            var total = 0f
            for (y in 0 until cell) {
                for (x in 0 until cell) {
                    val pixel = pixels[(top + y) * BLOCK_SIDE + left + x]
                    val red = ch(pixel, 16)
                    val green = ch(pixel, 8)
                    val blue = ch(pixel, 0)
                    values[offset] += red
                    values[offset + 1] += green
                    values[offset + 2] += blue
                    val light = 0.299f * red + 0.587f * green + 0.114f * blue
                    luminance[y * cell + x] = light
                    total += light
                }
            }
            val mean = total / luminance.size
            var deviation = 0f
            for (light in luminance) deviation += abs(light - mean)
            values[offset + 3] = deviation / luminance.size
        }
        return values
    }

    /** 精细差分：剔除双方皆为空白纯色的背景块后，对有效绘制块做锁死与局部变化校验。 */
    data class FineDiffCheck(
        val blockDiff: BlockDiff,
        val activeBlockCount: Int,
        val activeLockedRatio: Float,
        val activeChangedRatio: Float,
        val isVerifiedFineDiff: Boolean,
        val isExactDuplicate: Boolean,
    )

    fun toGrayscale(pixels: IntArray): IntArray = IntArray(pixels.size) { i ->
        val px = pixels[i]
        val r = (px ushr 16) and 0xFF
        val g = (px ushr 8) and 0xFF
        val b = px and 0xFF
        (299 * r + 587 * g + 114 * b) / 1000
    }

    /**
     * 前景加权 8×8 精细差分检验：
     * 解决「白底/纯色背景占画面一半以上时，不同角色的两张图因背景块全相等而误判成差分」的问题。
     */
    fun verifyFineDiff(a128: IntArray, b128: IntArray): FineDiffCheck {
        if (a128.size < BLOCK_SIDE * BLOCK_SIDE || b128.size < BLOCK_SIDE * BLOCK_SIDE) {
            return FineDiffCheck(BlockDiff(0f, 0f, 0f, 255f), 0, 0f, 0f, false, false)
        }
        return verifyDescriptors(describeBlocks(a128), describeBlocks(b128))
    }

    /** Compare oriented previews after a small translation. Only used to suggest local edits for review. */
    internal fun localizedPreviewChange(a: IntArray, b: IntArray, width: Int, height: Int): Boolean {
        if (max(width, height) < 384 || min(width, height) < 48 ||
            width > 512 || height > 512 || a.size != width * height || b.size != a.size
        ) return false
        var shift = 0
        var lowestError = Long.MAX_VALUE
        for (dy in -2..2) for (dx in -2..2) {
            val offset = dy * width + dx
            var cost = 0L
            for (y in 3 until height - 3 step 4) for (x in 3 until width - 3 step 4) {
                val i = y * width + x
                cost += min(32, abs(a[i] - b[i + offset]))
            }
            if (cost < lowestError || (cost == lowestError && offset == 0)) {
                shift = offset
                lowestError = cost
            }
        }

        val residuals = IntArray(256)
        var stableEdges = 0
        var samples = 0
        for (y in 3 until height - 3) for (x in 3 until width - 3) {
            val i = y * width + x
            val delta = abs(a[i] - b[i + shift])
            residuals[delta]++
            samples++
            val gradient = abs(a[i] - a[i - 1]) + abs(a[i] - a[i - width])
            if (delta <= 8 && gradient >= 24) stableEdges++
        }
        if (stableEdges < samples / 100) return false
        var cumulative = 0
        val noise = residuals.indices.first { level ->
            cumulative += residuals[level]
            cumulative * 10 >= samples * 9
        }
        if (noise > 12) return false
        val threshold = max(28, 4 * noise)
        val changed = BooleanArray(a.size)
        var total = 0
        for (y in 3 until height - 3) for (x in 3 until width - 3) {
            val i = y * width + x
            if (abs(a[i] - b[i + shift]) >= threshold) {
                changed[i] = true
                total++
            }
        }
        if (total !in 16..samples / 10) return false
        val pending = IntArray(total)
        var largest = 0
        val offsets = intArrayOf(1, -1, width, -width)
        for (start in changed.indices) {
            if (!changed[start]) continue
            var read = 0
            var size = 1
            pending[0] = start
            changed[start] = false
            while (read < size) {
                val current = pending[read++]
                for (delta in offsets) {
                    val next = current + delta
                    if (changed[next]) {
                        changed[next] = false
                        pending[size++] = next
                    }
                }
            }
            largest = max(largest, size)
        }
        return largest >= 16 && largest * 3 >= total
    }

    internal fun verifyDescriptors(a: FloatArray, b: FloatArray): FineDiffCheck {
        val cell = BLOCK_SIDE / BLOCK_GRID
        val count = BLOCK_GRID * BLOCK_GRID
        require(a.size == count * 4 && b.size == a.size)
        var unchanged = 0
        var changed = 0
        var totalDelta = 0f
        var activeBlocks = 0
        var activeUnchanged = 0
        var activeChanged = 0
        var activeModerate = 0
        var maxActiveDelta = 0f
        for (i in a.indices step 4) {
            val delta = (abs(a[i] - b[i]) + abs(a[i + 1] - b[i + 1]) +
                abs(a[i + 2] - b[i + 2])) / (3f * cell * cell)
            totalDelta += delta
            when {
                delta < BLOCK_UNCHANGED_DELTA -> unchanged++
                delta > BLOCK_CHANGED_DELTA -> changed++
            }
            if (delta < 10f && a[i + 3] < 10f && b[i + 3] < 10f) continue
            activeBlocks++
            maxActiveDelta = maxOf(maxActiveDelta, delta)
            when {
                delta < BLOCK_UNCHANGED_DELTA -> activeUnchanged++
                delta > BLOCK_CHANGED_DELTA -> activeChanged++
                else -> activeModerate++
            }
        }
        val diff = BlockDiff(
            unchanged.toFloat() / count,
            changed.toFloat() / count,
            (count - unchanged - changed).toFloat() / count,
            totalDelta / count,
        )
        val activeLockedRatio = if (activeBlocks > 0) activeUnchanged.toFloat() / activeBlocks else diff.unchangedRatio
        val activeChangedRatio = if (activeBlocks > 0) activeChanged.toFloat() / activeBlocks else diff.changedRatio
        val activeTouchedRatio = if (activeBlocks > 0) {
            (activeChanged + activeModerate).toFloat() / activeBlocks
        } else {
            diff.changedRatio + diff.moderateRatio
        }
        val isExactDuplicate = diff.unchangedRatio >= EXACT_UNCHANGED_RATIO &&
            diff.changedRatio == 0f &&
            (activeBlocks == 0 || activeLockedRatio >= 0.94f)
        val isVerifiedFineDiff = !isExactDuplicate &&
            activeBlocks >= 4 &&
            diff.unchangedRatio >= 0.45f &&
            activeLockedRatio >= 0.50f &&
            (
                activeChangedRatio in 0.04f..0.48f ||
                    (activeLockedRatio >= 0.72f && activeTouchedRatio in 0.04f..0.45f && maxActiveDelta >= 10f)
                )

        return FineDiffCheck(
            blockDiff = diff,
            activeBlockCount = activeBlocks,
            activeLockedRatio = activeLockedRatio,
            activeChangedRatio = activeChangedRatio,
            isVerifiedFineDiff = isVerifiedFineDiff,
            isExactDuplicate = isExactDuplicate,
        )
    }

    /** 一步到位：从两张原图像素直接得到 8×8 报告。 */
    fun blockDiffOf(
        pixelsA: IntArray,
        widthA: Int,
        heightA: Int,
        pixelsB: IntArray,
        widthB: Int,
        heightB: Int,
    ): BlockDiff = compareBlocks(
        resizeToBlockSide(pixelsA, widthA, heightA),
        resizeToBlockSide(pixelsB, widthB, heightB),
    )

    fun fineDiffOf(
        pixelsA: IntArray,
        widthA: Int,
        heightA: Int,
        pixelsB: IntArray,
        widthB: Int,
        heightB: Int,
    ): FineDiffCheck = verifyFineDiff(
        resizeToBlockSide(pixelsA, widthA, heightA),
        resizeToBlockSide(pixelsB, widthB, heightB),
    )
}
