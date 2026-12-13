package com.pictag.app.data

import androidx.compose.runtime.Immutable

enum class TaggingMode {
    FAST,
    HIGH,
    CASCADE,
}

enum class TaggingProfile {
    AUTO,
    FURRY,
    ANIME,
}

enum class TaggingSensitivity(val thresholdDelta: Float, val maxTags: Int) {
    STRICT(thresholdDelta = 0.06f, maxTags = 18),
    BALANCED(thresholdDelta = 0.0f, maxTags = 26),
    RECALL(thresholdDelta = -0.05f, maxTags = 34),
}

enum class TaggingAcceleration {
    CPU,
    NNAPI,
    QNN,
}

enum class ImportStorageMode {
    COPY_ENCRYPTED,
    MOVE_ENCRYPTED,
    LINK_EXTERNAL,
}

enum class ImportMediaCategory {
    IMAGE_STATIC,
    IMAGE_GIF,
    VIDEO,
    OTHER,
}

object MediaFormatClassifier {
    private val videoExtensions = setOf(
        "mp4", "mkv", "webm", "mov", "avi", "m4v", "3gp", "flv", "ts", "mpeg", "mpg",
    )
    private val imageExtensions = setOf(
        "jpg", "jpeg", "png", "webp", "bmp", "heic", "heif", "avif", "dng", "jfif", "ico", "tif", "tiff",
    )

    fun classify(mimeType: String?, fileName: String?): ImportMediaCategory {
        val normMime = mimeType?.lowercase()?.substringBefore(';')?.trim().orEmpty()
        val ext = fileName?.substringAfterLast('.', "")?.lowercase()?.trim().orEmpty()
        if (normMime == "image/gif" || ext == "gif") {
            return ImportMediaCategory.IMAGE_GIF
        }
        if (normMime.startsWith("video/") || ext in videoExtensions) {
            return ImportMediaCategory.VIDEO
        }
        if (normMime == "image/svg+xml") {
            return ImportMediaCategory.OTHER
        }
        if (normMime.startsWith("image/") || ext in imageExtensions) {
            return ImportMediaCategory.IMAGE_STATIC
        }
        return ImportMediaCategory.OTHER
    }
}

/**
 * Per-import (and optionally per-retag) inference choices. Defaults favor
 * multi-domain accuracy without sacrificing responsiveness.
 */
@Immutable
data class TaggingOptions(
    val mode: TaggingMode = TaggingMode.FAST,
    val acceleration: TaggingAcceleration = TaggingAcceleration.CPU,
    val optimizeGraph: Boolean = true,
    val videoKeyframes: Boolean = true,
    val useCache: Boolean = true,
    val moveOriginals: Boolean = false,
    val storageMode: ImportStorageMode = if (moveOriginals) {
        ImportStorageMode.MOVE_ENCRYPTED
    } else {
        ImportStorageMode.COPY_ENCRYPTED
    },
    val compressImages: Boolean = false,
    val profile: TaggingProfile = TaggingProfile.AUTO,
    val sensitivity: TaggingSensitivity = TaggingSensitivity.BALANCED,
    val maxTags: Int = sensitivity.maxTags,
    val includeCharacterTags: Boolean = false,
    val enableFurryJtp: Boolean = true,
    val thresholdOverrides: Map<String, Float> = emptyMap(),
    /** 设备内存档位（GB）：>=16 全量双模型融合；8/12 默认按路由触发。 */
    val memoryTierGb: Int = 8,
    /** 8G/12G 的「串行高精模式」：100% 跑 Camie，跑完立即释放 Session。 */
    val serialHighPrecision: Boolean = false,
    /**
     * 单图手动「精标」标记。
     *
     * 批量打标默认不跑多视野裁剪（一图多跑 2~4 遍 student_pro 是批量最大的耗时来源），
     * 只有用户在单图上主动点精标时才置 true，此时才启用 TTA。
     */
    val manualPrecise: Boolean = false,
    /**
     * 视觉引擎 id（见 [AiEngineRegistry]）。空串 = 默认档（愚者 · 标准视觉）。
     *
     * 输入尺寸、模型资产都由它决定，预处理不能再写死 448。
     */
    val visualEngineId: String = "",
) {
    val clampedMaxTags: Int
        get() = maxTags.coerceIn(1, 34)

    val useHighAccuracy: Boolean
        get() = mode == TaggingMode.HIGH || mode == TaggingMode.CASCADE

    val videoFrameCount: Int
        get() = if (videoKeyframes) 6 else 12
}

data class PendingImport(
    val uris: List<android.net.Uri>,
    val itemCount: Int,
    val estimatedBytes: Long,
    val freeBytes: Long,
    val sizeUnknown: Boolean,
    val allowExternalLink: Boolean = true,
    val trashBytes: Long = 0L,
    val imageCount: Int = 0,
    val gifCount: Int = 0,
    val videoCount: Int = 0,
    val otherCount: Int = 0,
    val compressibleImageBytes: Long = 0L,
    val gifBytes: Long = 0L,
    val videoBytes: Long = 0L,
    val otherBytes: Long = 0L,
) {
    val importableCount: Int
        get() = if (imageCount + videoCount + otherCount > 0) imageCount + videoCount else itemCount
}

fun estimateImportOccupiedBytes(
    pending: PendingImport,
    storageMode: ImportStorageMode,
    compressImages: Boolean,
): Long {
    val hasBreakdown = (pending.imageCount + pending.videoCount + pending.otherCount) > 0
    val mediaCount = if (hasBreakdown) (pending.imageCount + pending.videoCount) else pending.itemCount
    val indexAndThumbBytes = mediaCount.toLong() * 56L * 1024L
    if (storageMode == ImportStorageMode.LINK_EXTERNAL) {
        return indexAndThumbBytes
    }
    val mediaSourceBytes = (pending.estimatedBytes - pending.otherBytes).coerceAtLeast(0L)
    if (!compressImages) {
        return mediaSourceBytes + indexAndThumbBytes
    }
    val compressible = if (hasBreakdown) pending.compressibleImageBytes else mediaSourceBytes
    val passthrough = (mediaSourceBytes - compressible).coerceAtLeast(0L)
    return (compressible * 0.42).toLong() + passthrough + indexAndThumbBytes
}

/** 依据设备物理内存分档：>=13.5 GiB 视为 16G 档，>=9.5 GiB 视为 12G 档，其余 8G 档。 */
fun detectMemoryTierGb(context: android.content.Context): Int {
    return try {
        val am = context.getSystemService(android.content.Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        val info = android.app.ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        val gib = info.totalMem / (1024.0 * 1024.0 * 1024.0)
        when {
            gib >= 13.5 -> 16
            gib >= 9.5 -> 12
            else -> 8
        }
    } catch (_: Throwable) {
        8
    }
}

/**
 * 设置页的「性能分级」四项：自动 / 低 / 中 / 高。
 *
 * `AUTO` 不落具体档位，运行时按设备总内存探测；其余三项是用户手动锁定，
 * 会直接覆盖探测值（例如 16G 手机想省电可以手动选「低」）。
 */
enum class PerformanceTier(val key: String, val label: String, val tierGb: Int) {
    AUTO("auto", "自动", 0),
    LOW("low", "低", 8),
    MID("mid", "中", 12),
    HIGH("high", "高", 16),
    ;

    /**
     * 设置页「性能分级」下方的一行副标题。
     *
     * 文案由产品给定，**逐字对齐**：不再暴露内存档位、双模型调用比例这类内部口径，
     * 而是直接说清「这一档用哪个模型组合」。
     *
     * 注意：展示名与**底层加载的模型文件**解耦——低档仍加载 `Arcana-Matto-Lite-v2.1-384-Q8.onnx`，
     * 中档仍加载 `Arcana-Matto-v1-448-Q8.onnx`，只是面向用户统一叫 Lite / 标准版，
     * 避免「低档显示 v2.1、中档显示 v1」这种反直觉的版本号。
     */
    fun description(): String = when (this) {
        AUTO -> "根据设备内存与温控自动匹配最佳模型"
        LOW -> "使用 Arcana-Matto Lite，极致轻量省电，适合快速批量打标"
        MID -> "使用 Arcana-Matto，精度与速度均衡（推荐）"
        HIGH -> "使用 Arcana-Matto + Arcana-Fortuna，启用完整视觉特征解析"
    }

    /** 该档位在设置页展示的模型名（不暴露内部版本号）。 */
    fun displayName(): String = when (this) {
        AUTO -> "自动匹配"
        LOW -> "Arcana-Matto Lite"
        MID -> "Arcana-Matto"
        HIGH -> "Arcana-Matto + Arcana-Fortuna"
    }

    /**
     * 该档位**直接绑定**的视觉引擎。
     *
     * 设置页删掉「本地 AI 引擎」卡片后，档位成为唯一的模型选择入口：
     * 低 → v2.1（384，极速）；中 → v1（448）；高 → v1 + Fortuna 侧挂（448，含中间张量）。
     * 「自动」按内存档位映射；内存未知（0）时取「中」——比 v2.1 更不容易牺牲精度。
     */
    fun visualEngineId(memoryTierGb: Int): String = when (this) {
        HIGH -> AiEngineRegistry.ID_FORTUNA_V1
        MID -> AiEngineRegistry.ID_MATTO_V1
        LOW -> AiEngineRegistry.ID_MATTO_V21
        AUTO -> when {
            memoryTierGb >= 16 -> AiEngineRegistry.ID_FORTUNA_V1
            memoryTierGb >= 12 -> AiEngineRegistry.ID_MATTO_V1
            memoryTierGb <= 0 -> AiEngineRegistry.ID_MATTO_V1
            else -> AiEngineRegistry.ID_MATTO_V21
        }
    }

    /** 实际生效的内存档位（GB）。 */
    fun resolveMemoryTierGb(context: android.content.Context): Int = when (this) {
        AUTO -> detectMemoryTierGb(context)
        else -> tierGb
    }

    companion object {
        /** 设置页展示顺序。 */
        val ordered: List<PerformanceTier> = listOf(AUTO, LOW, MID, HIGH)

        fun fromKey(raw: String?): PerformanceTier =
            ordered.firstOrNull { it.key == raw } ?: AUTO
    }
}

/** 档位短标签，用于「当前设备已自动匹配：高档（适合 16G 及以上内存手机）」。 */
fun memoryTierShortLabel(tierGb: Int): String = when {
    tierGb >= 16 -> "高档（适合 16G 及以上内存手机）"
    tierGb >= 12 -> "中档（适合 12G 内存手机）"
    else -> "低档（适合 8G 内存手机）"
}

/** 从设置里读出真正要用的内存档位；[deviceTierGb] 供单测注入。 */
fun AppSettings.resolveMemoryTierGb(
    context: android.content.Context,
    deviceTierGb: Int = detectMemoryTierGb(context),
): Int {
    val tier = PerformanceTier.fromKey(performanceTier)
    return if (tier == PerformanceTier.AUTO) deviceTierGb else tier.tierGb
}

fun AppSettings.toTaggingOptions(memoryTierGb: Int = 8): TaggingOptions {
    val resolvedSensitivity = runCatching { TaggingSensitivity.valueOf(taggingSensitivity) }
        .getOrDefault(TaggingSensitivity.BALANCED)
    return TaggingOptions(
        mode = runCatching { TaggingMode.valueOf(taggingMode) }
            .getOrDefault(TaggingMode.FAST),
        acceleration = runCatching { TaggingAcceleration.valueOf(taggingAcceleration) }
            .getOrDefault(TaggingAcceleration.CPU),
        optimizeGraph = taggingOptimizeGraph,
        videoKeyframes = taggingVideoKeyframes,
        useCache = true,
        moveOriginals = false,
        profile = runCatching { TaggingProfile.valueOf(taggingProfile) }
            .getOrDefault(TaggingProfile.AUTO),
        sensitivity = resolvedSensitivity,
        maxTags = if (taggingMaxTags in 1..34) taggingMaxTags else resolvedSensitivity.maxTags,
        includeCharacterTags = taggingIncludeCharacters,
        enableFurryJtp = enableFurryJtp,
        thresholdOverrides = tagThresholds,
        memoryTierGb = memoryTierGb,
        serialHighPrecision = serialHighPrecision,
        // 引擎由性能分级直接决定（设置页已无独立引擎选择器）。
        visualEngineId = PerformanceTier.fromKey(performanceTier).visualEngineId(memoryTierGb),
    )
}
