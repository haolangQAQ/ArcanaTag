package com.pictag.app.data

/**
 * P0/提速 —— 打标门控与温控节流策略（纯函数，便于单测钉阈值）。
 *
 * 目的：普通图不跑重模型。NudeNet(640) 和 c2 文字检测各占几十~上百 ms，
 * 全量无条件跑会让「国内中端机」批量打标慢一倍以上。
 */
object TaggingGates {

    /** NudeNet 触发阈值（gate_probs[0] 为 NSFW 门控）。 */
    const val NUde_GATE_MIN: Float = 0.18f

    /** 内容标签触发 NudeNet 的阈值（任一命中即可）。 */
    const val NUDE_TAG_MIN: Float = 0.20f

    /** c2 文字检测触发阈值（gate_probs[1] 为文字/漫画门控）。 */
    const val TEXT_GATE_MIN: Float = 0.25f

    /** 内容标签触发 c2 的阈值。 */
    const val TEXT_TAG_MIN: Float = 0.25f

    private val NUDE_HINT_TAGS = arrayOf("explicit", "questionable", "sensitive")
    private val TEXT_HINT_TAGS = arrayOf("comic", "speech_bubble", "text", "4koma")

    /**
     * 是否需要跑 NudeNet。
     *
     * @param gateProbs student_pro 的 gate 输出（[0]=NSFW 门控）
     * @param scores    已融合的标签分数
     */
    /**
     * LEGACY: the NudeNet model was removed from assets; production tagging no longer calls this gate.
     * Kept for old unit fixtures only.
     */
    @Deprecated("Legacy NudeNet gate; model removed and production has no caller.")
    fun shouldRunNudeNet(gateProbs: FloatArray, scores: Map<String, Float>): Boolean {
        if (gateProbs.getOrNull(0)?.let { it >= NUde_GATE_MIN } == true) return true
        return NUDE_HINT_TAGS.any { (scores[it] ?: 0f) >= NUDE_TAG_MIN }
    }

    /**
     * 是否需要跑 c2 文字检测。
     *
     * @param gateProbs student_pro 的 gate 输出（[1]=文字/漫画门控）
     */
    fun shouldRunTextDetector(gateProbs: FloatArray, scores: Map<String, Float>): Boolean {
        if (gateProbs.getOrNull(1)?.let { it >= TEXT_GATE_MIN } == true) return true
        return TEXT_HINT_TAGS.any { (scores[it] ?: 0f) >= TEXT_TAG_MIN }
    }

    /** 精细档对每张静图取局部，智能档再由全图分数决定，快速档只跑全图。 */
    fun shouldRunMultiCrop(mode: TaggingMode, @Suppress("UNUSED_PARAMETER") manualPrecise: Boolean): Boolean =
        mode != TaggingMode.FAST

    /**
     * 单张图处理失败时，是否应该**就地隔离并继续下一张**。
     *
     * 判据只有一条：取消（[java.util.concurrent.CancellationException]）必须向上传播，
     * 其余 `Throwable` 一律隔离 —— 包括 `OutOfMemoryError` / `StackOverflowError`。
     * 真机「打标失败就闪退」的根因之一，就是只用 `catch (Exception)` 接不住 Error。
     */
    fun shouldIsolateFailure(error: Throwable): Boolean =
        error !is java.util.concurrent.CancellationException
}

/**
 * 命运之轮（Fortuna）侧挂分支的档位门控（纯函数，便于单测钉死行为）。
 *
 * 侧挂适配器吃主干的 4 个中间张量（s2 256×56×56 / s3 512×28×28 / s4 1024×14×14 / pooled 1024），
 * 只有 448 档的 `student_v3_2_2_fortuna_q8.onnx` 把它们挂在 graph output 上：
 * - v1（448，命运之轮 / 标准档）：命运之轮档可用；标准档主干没有中间输出，跳过；
 * - v2.1（384 极速档）：只输出 6 个头，没有 s2/s3/s4/pooled，必须跳过——
 *   否则会拿 384 档的 `sp_64` 顶替，尺寸对不上直接抛异常。
 *
 * 另外两条成本/安全约束：内存档位 < 8G 时侧挂分支只带来延迟不带来收益；
 * 温控进入 SEVERE 起停止一切非必要分支。
 */
object FortunaTierGate {

    /** 低于该内存档位不跑侧挂分支（8G 为当前最低支持档）。 */
    const val MIN_MEMORY_TIER_GB = 8

    /** `TaggingOptions.memoryTierGb` 的"未知"取值：按可用处理，由 ORT 自身的内存压力兜底。 */
    const val UNKNOWN_MEMORY_TIER_GB = 0

    /** 该视觉引擎的主干是否暴露侧挂所需的中间张量。 */
    fun supportsSideAdapter(engineId: String?): Boolean =
        AiEngineRegistry.exposesFortunaTaps(AiEngineRegistry.byId(engineId))

    /**
     * 本次打标是否应该跑侧挂分支。
     *
     * @param engineId      当前视觉引擎 id
     * @param memoryTierGb  设备内存档位；[UNKNOWN_MEMORY_TIER_GB] 表示未知
     * @param thermalStatus `PowerManager.getCurrentThermalStatus()`
     */
    fun shouldRunSideAdapter(engineId: String?, memoryTierGb: Int, thermalStatus: Int): Boolean {
        if (!supportsSideAdapter(engineId)) return false
        if (memoryTierGb != UNKNOWN_MEMORY_TIER_GB && memoryTierGb < MIN_MEMORY_TIER_GB) return false
        return thermalStatus < ThermalThrottle.STATUS_SEVERE
    }

    /** 跳过原因（诊断页/日志用）；返回 null 表示会跑。 */
    fun skipReason(engineId: String?, memoryTierGb: Int, thermalStatus: Int): String? = when {
        engineId == AiEngineRegistry.ID_MATTO_V21 ->
            "极速档（v2.1 384）不暴露 s2/s3/s4/pooled，侧挂分支跳过"
        !supportsSideAdapter(engineId) ->
            "当前视觉引擎未暴露 14×14 中间张量，侧挂分支跳过"
        memoryTierGb != UNKNOWN_MEMORY_TIER_GB && memoryTierGb < MIN_MEMORY_TIER_GB ->
            "内存档位 ${memoryTierGb}G 低于 ${MIN_MEMORY_TIER_GB}G，侧挂分支跳过"
        thermalStatus >= ThermalThrottle.STATUS_SEVERE ->
            "温控状态 $thermalStatus（≥SEVERE），侧挂分支跳过"
        else -> null
    }
}

/**
 * 温控自适应节流。
 *
 * 依据 Android 标准 `PowerManager.getCurrentThermalStatus()`（API 29+）：
 * 机身进入 MODERATE 及以上时，在两张图之间插入 80~150ms 喘息间隔，
 * 避免撞温控墙被降频/杀后台。
 */
object ThermalThrottle {

    /** 与 PowerManager.THERMAL_STATUS_* 对应的整数值（避免单测依赖 Android 常量）。 */
    const val STATUS_NONE = 0
    const val STATUS_LIGHT = 1
    const val STATUS_MODERATE = 2
    const val STATUS_SEVERE = 3
    const val STATUS_CRITICAL = 4
    const val STATUS_EMERGENCY = 5
    const val STATUS_SHUTDOWN = 6

    /**
     * 根据热状态给出「图间喘息间隔」毫秒数。
     * - < MODERATE：0（不拖慢）
     * - MODERATE：80ms
     * - SEVERE：150ms
     * - CRITICAL 及以上：250ms（继续降速但仍推进，不直接停）
     */
    fun gapMsFor(thermalStatus: Int): Long = when {
        thermalStatus >= STATUS_CRITICAL -> 250L
        thermalStatus >= STATUS_SEVERE -> 150L
        thermalStatus >= STATUS_MODERATE -> 80L
        else -> 0L
    }

    /** 是否应降低并发（热到 SEVERE 起不再并行任何模型）。 */
    fun shouldReduceConcurrency(thermalStatus: Int): Boolean = thermalStatus >= STATUS_SEVERE

    /** 是否应暂停「向量后台补齐」（热或低电量时暂停）。 */
    fun shouldPauseVectorBackfill(thermalStatus: Int, batteryPercent: Int, isCharging: Boolean): Boolean {
        if (thermalStatus >= STATUS_SEVERE) return true
        return !isCharging && batteryPercent in 0..15
    }
}

/**
 * 线程档位：低档(8G)=3，中/高档(12G/16G+)=4。
 * 骁龙/天玑/麒麟统一按物理内存分档，不依赖具体 SoC 型号。
 *
 * 2026-12-10 真机实测（REDMI K90 Max / 16G / student_v3_2_2_q8，warmup=2 runs=8）：
 * CPU_2T=849.9ms、CPU_4T=664.1ms、CPU_6T=674.4ms、CPU_8T=667.6ms、XNNPACK_4T=890.8ms。
 * 结论：纯 CPU 4 线程 P50 最优，XNNPACK 反而慢 34%，因此**禁止**启用 addXnnpack()。
 */
object ThreadTier {

    fun threadsFor(memoryTierGb: Int): Int = when {
        memoryTierGb >= 12 -> 4
        else -> 3
    }

    /** 兜底：拿不到内存档位时按 CPU 核数估算，仍限制在 3~4。 */
    fun threadsForCores(cores: Int): Int = when {
        cores >= 8 -> 4
        else -> 3
    }
}
